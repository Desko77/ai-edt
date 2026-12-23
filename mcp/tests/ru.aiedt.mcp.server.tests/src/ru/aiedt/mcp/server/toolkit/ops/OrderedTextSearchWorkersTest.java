/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.ToolCallScope;

public class OrderedTextSearchWorkersTest
{
    private static final String PROJECT = "AiEdtOrderedSearchProbe";

    private static final int WORKERS = 4;

    private final CodeTextSearcher searcher = new CodeTextSearcher(new Semaphore(WORKERS - 1));

    private Path dir;
    private IProject project;
    private final List<String> fileOrder = new ArrayList<>();

    @Before
    public void makeProject() throws Exception
    {
        dir = Files.createTempDirectory("aiedt-ordered-search");
        Files.createDirectory(dir.resolve("src"));
        for (int i = 0; i < 8; i++)
        {
            Files.writeString(dir.resolve("src/Module" + i + ".bsl"), "Needle\nNeedle\n");
        }
        var workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        var description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(dir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        project.getFolder("src").accept(resource ->
        {
            if (resource instanceof IFile)
            {
                fileOrder.add(resource.getName());
            }
            return true;
        });
    }

    @After
    public void removeProject() throws Exception
    {
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
        if (dir != null)
        {
            try (var contents = Files.walk(dir))
            {
                for (Path path : contents.sorted(Comparator.reverseOrder()).toList())
                {
                    Files.delete(path);
                }
            }
        }
    }

    @Test
    public void theFirstResultComesFromWalkOrderNotCompletionOrder()
    {
        CountDownLatch laterRead = new CountDownLatch(1);
        var readers = ConcurrentHashMap.<Thread>newKeySet();
        String answer = search(file ->
        {
            readers.add(Thread.currentThread());
            if (file.getName().equals(fileOrder.get(0)))
            {
                await(laterRead);
            }
            else
            {
                laterRead.countDown();
            }
            return BslModuleAccess.readFileText(file);
        });
        assertTrue("Expected overlapping physical reads", readers.size() > 1);
        assertTrue(answer, answer.contains("16 hits across 8 modules (limited to the first 1)"));
        assertTrue(answer, answer.contains("### " + fileOrder.get(0)));
        assertTrue(answer, answer.contains("At line 1:"));
        assertFalse(answer, answer.contains("### " + fileOrder.get(1)));
        assertTrue("All readers must have stopped before returning", readers.stream().noneMatch(Thread::isAlive));
    }

    @Test
    public void anotherSearchDoesNotWaitForBorrowedWorkersAndTheyAreReturned() throws Exception
    {
        CountDownLatch busy = new CountDownLatch(WORKERS);
        CountDownLatch release = new CountDownLatch(1);
        var first = start(() -> search(file ->
        {
            busy.countDown();
            await(release);
            return BslModuleAccess.readFileText(file);
        }));
        try
        {
            await(busy);
            var readers = ConcurrentHashMap.<Thread>newKeySet();
            String second = search(file ->
            {
                readers.add(Thread.currentThread());
                return BslModuleAccess.readFileText(file);
            });
            assertEquals(1, readers.size());
            assertTrue(second, second.contains("16 hits across 8 modules"));
        }
        finally
        {
            release.countDown();
            assertTrue(first.get(15, TimeUnit.SECONDS).contains("16 hits across 8 modules"));
        }
        assertWorkersCanBeReused();
    }

    @Test
    public void cancellationKeepsAnOrderedPrefixAndDiscardsLaterHits() throws Exception
    {
        CountDownLatch later = new CountDownLatch(1);
        CountDownLatch first = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var readers = ConcurrentHashMap.<Thread>newKeySet();
        var flag = new ToolCallScope.Cancellation();
        var call = start(() ->
        {
            ToolCallScope.enter(ToolCallScope.forCancellation(flag));
            try
            {
                return search(file ->
                {
                    readers.add(Thread.currentThread());
                    if (file.getName().equals(fileOrder.get(0)))
                    {
                        first.countDown();
                        await(release);
                    }
                    else
                    {
                        later.countDown();
                    }
                    return BslModuleAccess.readFileText(file);
                });
            }
            finally
            {
                ToolCallScope.exit();
            }
        });
        try
        {
            await(first);
            await(later);
            flag.cancel("operator stopped test search");
        }
        finally
        {
            release.countDown();
        }
        String answer = call.get(15, TimeUnit.SECONDS);
        assertTrue(answer, answer.contains("cancelled by the operator after scanning 1 file(s)"));
        assertTrue(answer, answer.contains(fileOrder.get(0)));
        assertTrue(answer, answer.contains("0 hits collected before the scan stopped"));
        assertFalse(answer, answer.contains(fileOrder.get(1)));
        assertTrue(readers.stream().noneMatch(Thread::isAlive));
        assertWorkersCanBeReused();
    }

    @Test
    public void aStackOverflowRefusesTheHeadAndReturnsTheWorkers()
    {
        String answer = search(file ->
        {
            if (file.getName().equals(fileOrder.get(0)))
            {
                throw new StackOverflowError("guard boundary probe");
            }
            return BslModuleAccess.readFileText(file);
        });
        assertTrue(answer, answer.startsWith("Error:") && answer.contains("ran out of stack"));
        assertTrue(answer, answer.contains(fileOrder.get(0)));
        assertWorkersCanBeReused();
    }

    @Test
    public void anUnreadableModuleCountsAsAttemptedInATimeoutPrefix()
    {
        String answer = search(Map.of("query", "Needle|(a+){20}b", "isRegex", "true", "timeoutSeconds", "5"),
            at -> { }, file ->
            {
                int index = fileOrder.indexOf(file.getName());
                if (index == 0)
                {
                    throw new IOException("expected unreadable module");
                }
                return index == 1 ? "a".repeat(100) : BslModuleAccess.readFileText(file);
            });
        assertTrue(answer, answer.contains("~2 files scanned so far"));
        assertTrue(answer, answer.contains("1 file(s) were skipped as unreadable"));
        assertTrue(answer, answer.contains(fileOrder.get(1)));
        assertTrue(answer, answer.contains("0 hits collected before the scan stopped"));
    }

    @Test
    public void anEarlierStackOverflowWinsButTheWalkFailureIsLogged()
    {
        CoreException walkFailure = new CoreException(new Status(IStatus.ERROR, "ru.aiedt.mcp.server", "fixture walk failure"));
        AtomicBoolean logged = new AtomicBoolean();
        ILogListener listener = (status, plugin) ->
        {
            if (status.getMessage().contains(walkFailure.getMessage()))
            {
                logged.set(true);
            }
        };
        var log = Activator.getDefault().getLog();
        log.addLogListener(listener);
        try
        {
            AtomicBoolean walkReached = new AtomicBoolean();
            String answer = search(Map.of(), at ->
            {
                if (at.getName().equals(fileOrder.get(2)))
                {
                    walkReached.set(true);
                    throw walkFailure;
                }
            }, file ->
            {
                if (file.getName().equals(fileOrder.get(0)))
                {
                    throw new StackOverflowError("earlier overflowing module");
                }
                return BslModuleAccess.readFileText(file);
            });
            assertTrue("The later walk error must really have occurred", walkReached.get());
            assertTrue(answer, answer.startsWith("Error:") && answer.contains("ran out of stack"));
            assertTrue(answer, answer.contains(fileOrder.get(0)));
            assertFalse(answer, answer.contains(walkFailure.getMessage()));
            assertTrue("The secondary walk failure belongs in the platform log", logged.get());
        }
        finally
        {
            log.removeLogListener(listener);
        }
    }

    @Test
    public void aWalkFailureSurvivesASuccessfulDrain()
    {
        String answer = search(Map.of(), at ->
        {
            if (at.getName().equals(fileOrder.get(2)))
            {
                throw new CoreException(new Status(IStatus.ERROR, "ru.aiedt.mcp.server", "fixture walk failure"));
            }
        }, BslModuleAccess::readFileText);
        assertEquals("Error: the project search failed: fixture walk failure", answer);
    }

    @Test
    public void callerInterruptRetainsMergedHitsAndJoinsTheReaders() throws Exception
    {
        for (Exception readFailure : List.of(new InterruptedException(), new ClosedByInterruptException(),
            new InterruptedIOException(), new CoreException(new Status(IStatus.ERROR, "ru.aiedt.mcp.server",
                "interrupted read", new ClosedByInterruptException()))))
        {
            assertInterruptedPrefix(readFailure);
        }
        assertWorkersCanBeReused();
    }

    private void assertInterruptedPrefix(Exception readFailure) throws Exception
    {
        CountDownLatch prefixMerged = new CountDownLatch(1);
        CountDownLatch headReading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var readers = ConcurrentHashMap.<Thread>newKeySet();
        var caller = new AtomicReference<Thread>();
        var laterReader = new AtomicReference<Thread>();
        var interruptRestored = new AtomicBoolean();
        var headInterrupted = new AtomicBoolean();
        var call = start(() ->
        {
            caller.set(Thread.currentThread());
            String answer = search(Map.of("maxResults", "16"), at ->
            {
                if (at.getName().equals(fileOrder.get(WORKERS)))
                {
                    prefixMerged.countDown();
                }
            }, file ->
            {
                Thread reader = Thread.currentThread();
                readers.add(reader);
                int index = fileOrder.indexOf(file.getName());
                if (index == 1)
                {
                    headReading.countDown();
                    try
                    {
                        await(release);
                    }
                    catch (InterruptedException stopped)
                    {
                        headInterrupted.set(true);
                        throw readFailure;
                    }
                }
                else if (index == 2)
                {
                    laterReader.set(reader);
                    return "Needle\nNeedle\n";
                }
                return BslModuleAccess.readFileText(file);
            });
            interruptRestored.set(Thread.currentThread().isInterrupted());
            return answer;
        });
        String answer;
        try
        {
            await(prefixMerged);
            await(headReading);
            awaitIdle(laterReader);
            caller.get().interrupt();
            try
            {
                answer = call.get(5, TimeUnit.SECONDS);
            }
            catch (TimeoutException timeout)
            {
                throw new AssertionError("Search did not return after the caller was interrupted", timeout);
            }
        }
        finally
        {
            release.countDown();
            call.get(15, TimeUnit.SECONDS);
        }
        assertTrue("The head reader should be interrupted", headInterrupted.get());
        assertTrue("The caller's interrupt flag must be restored", interruptRestored.get());
        assertTrue(answer, answer.contains("results may be incomplete"));
        assertTrue(answer, answer.contains("2 hits across 1 modules"));
        assertTrue(answer, answer.contains("### " + fileOrder.get(0)));
        assertTrue(answer, answer.contains("did not finish module " + fileOrder.get(1)));
        assertFalse(answer, answer.contains(fileOrder.get(2)));
        assertFalse(answer, answer.contains("skipped as unreadable"));
        assertTrue("All readers must have stopped before returning", readers.stream().noneMatch(Thread::isAlive));
    }

    private static void awaitIdle(AtomicReference<Thread> worker) throws InterruptedException
    {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() - until < 0)
        {
            Thread thread = worker.get();
            if (thread != null && thread.getState() == Thread.State.WAITING)
            {
                return;
            }
            Thread.sleep(1);
        }
        throw new AssertionError("The speculative later module did not finish");
    }

    private void assertWorkersCanBeReused()
    {
        CountDownLatch reused = new CountDownLatch(WORKERS);
        assertTrue(search(file ->
        {
            reused.countDown();
            await(reused);
            return BslModuleAccess.readFileText(file);
        }).contains("16 hits across 8 modules"));
    }

    private String search(FileRead read)
    {
        return search(Map.of(), at -> { }, read);
    }

    private String search(Map<String, String> overrides, ResourceVisit visit, FileRead read)
    {
        CodeTextSearcher.PassProbe probe = new CodeTextSearcher.PassProbe()
        {
            @Override
            public void beforePass(int pass)
            {
                // No setup at the pass boundary.
            }

            @Override
            public void beforeVisit(int pass, IResource resource) throws CoreException
            {
                visit.beforeVisit(resource);
            }

            @Override
            public String readFile(IFile file) throws Exception
            {
                return read.read(file);
            }
        };
        Map<String, String> params = new HashMap<>(Map.of("projectName", PROJECT, "query", "Needle",
            "maxResults", "1", "contextLines", "0"));
        params.putAll(overrides);
        return searcher.execute(params, Pattern::compile, probe);
    }

    private static <T> FutureTask<T> start(Callable<T> action)
    {
        FutureTask<T> task = new FutureTask<>(action);
        Thread thread = new Thread(task, "text-search-test-caller");
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private static void await(CountDownLatch latch) throws InterruptedException
    {
        assertTrue("Timed out waiting for fixture coordination", latch.await(10, TimeUnit.SECONDS));
    }

    @FunctionalInterface
    private interface ResourceVisit
    {
        void beforeVisit(IResource resource) throws CoreException;
    }

    @FunctionalInterface
    private interface FileRead
    {
        String read(IFile file) throws Exception;
    }
}
