/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.support.ToolCallScope;

public class OrderedTextSearchWorkersTest
{
    private static final String PROJECT = "AiEdtOrderedSearchProbe";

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
        Assume.assumeTrue(Runtime.getRuntime().availableProcessors() >= 3);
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
        Assume.assumeTrue(Runtime.getRuntime().availableProcessors() >= 3);
        CountDownLatch busy = new CountDownLatch(workers());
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
        Assume.assumeTrue(Runtime.getRuntime().availableProcessors() >= 3);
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

    private static void assertWorkersCanBeReused()
    {
        CountDownLatch reused = new CountDownLatch(workers());
        assertTrue(search(file ->
        {
            reused.countDown();
            await(reused);
            return BslModuleAccess.readFileText(file);
        }).contains("16 hits across 8 modules"));
    }

    private static int workers()
    {
        return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
    }

    private static String search(FileRead read)
    {
        CodeTextSearcher.PassProbe probe = (CodeTextSearcher.PassProbe)Proxy.newProxyInstance(
            CodeTextSearcher.PassProbe.class.getClassLoader(), new Class<?>[] { CodeTextSearcher.PassProbe.class },
            (proxy, method, args) -> switch (method.getName())
            {
                case "readFile" -> read.read((IFile)args[0]);
                case "beforePass" -> null;
                default -> InvocationHandler.invokeDefault(proxy, method, args);
            });
        return new CodeTextSearcher().execute(Map.of("projectName", PROJECT, "query", "Needle",
            "maxResults", "1", "contextLines", "0"), Pattern::compile, probe);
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
    private interface FileRead
    {
        String read(IFile file) throws Exception;
    }
}
