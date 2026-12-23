/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.swt.widgets.Display;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.findrefs.IReferenceFinder;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.Procedure;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;

import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * Holds the call-hierarchy index walk to the thread that asked, and a cancel to the monitor that
 * walk hands the index.
 * <p>
 * The whole answer used to be posted to the SWT UI thread, and {@code findAllReferences} was given
 * a monitor that never reports cancellation. Stopping the call then did not stop the search, and an
 * empty table afterwards read as "nothing calls this method".
 * </p>
 */
@SuppressWarnings("restriction")
public class ACallHierarchyWalkLeavesTheUiThreadTest
{
    /** A previously raised cancel skips the finder and marks the answer incomplete. */
    @Test
    public void aRaisedCancelDoesNotReachTheIndexAndMarksTheAnswer() throws Exception
    {
        IReferenceFinder finder = finder((proxy, args) -> {
            throw new AssertionError("a previously cancelled call reached the index"); //$NON-NLS-1$
        });
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        flag.cancel("operator"); //$NON-NLS-1$
        String rendered = under(flag, () -> collect(finder));
        assertTrue(rendered, rendered.contains("cancelled by the operator")); //$NON-NLS-1$
        assertFalse(rendered, rendered.contains("Nothing calls this method.")); //$NON-NLS-1$
    }

    /**
     * A cancel raised while the index search is inside {@code findAllReferences} is visible to the
     * monitor that search is polling, before the search returns.
     */
    @Test
    public void aCancelRaisedDuringTheSearchIsVisibleToTheMonitor() throws Exception
    {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<IProgressMonitor> monitor = new AtomicReference<>();
        IReferenceFinder finder = finder((proxy, args) -> {
            monitor.set((IProgressMonitor)args[3]);
            inside.countDown();
            if (!release.await(5, TimeUnit.SECONDS))
            {
                throw new AssertionError("the search was not released"); //$NON-NLS-1$
            }
            if (monitor.get().isCanceled())
            {
                throw new OperationCanceledException();
            }
            return null;
        });

        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try
        {
            Future<String> harvest = pool.submit(() -> under(flag, () -> collect(finder)));
            assertTrue(inside.await(5, TimeUnit.SECONDS));
            flag.cancel("operator"); //$NON-NLS-1$
            assertTrue("the monitor the finder is polling did not observe the cancel", //$NON-NLS-1$
                monitor.get().isCanceled());
            release.countDown();
            String rendered = harvest.get(5, TimeUnit.SECONDS);
            assertTrue(rendered, rendered.contains("cancelled by the operator")); //$NON-NLS-1$
            assertFalse(rendered, rendered.contains("Nothing calls this method.")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** A finished search keeps the rows in the order the index reported them, with no cancel note. */
    @Test
    public void aFinishedSearchKeepsTheReportedRowsInOrder() throws Exception
    {
        IReferenceFinder finder = finder((proxy, args) -> {
            assertFalse("a finished search was handed a monitor that already reads cancelled", //$NON-NLS-1$
                ((IProgressMonitor)args[3]).isCanceled());
            @SuppressWarnings("unchecked")
            IAcceptor<IReferenceDescription> acceptor = (IAcceptor<IReferenceDescription>)args[2];
            acceptor.accept(referenceFrom(
                "platform:/resource/P/src/CommonModules/First/Module.bsl#//a")); //$NON-NLS-1$
            acceptor.accept(referenceFrom(
                "platform:/resource/P/src/CommonModules/Second/Module.bsl#//b")); //$NON-NLS-1$
            return null;
        });

        String rendered = collect(finder);

        int first = rendered.indexOf("CommonModules/First/Module.bsl"); //$NON-NLS-1$
        int second = rendered.indexOf("CommonModules/Second/Module.bsl"); //$NON-NLS-1$
        assertTrue(rendered, first >= 0 && second > first);
        assertTrue(rendered, rendered.contains(
            "| # | Module | Enclosing Method | Line | Call Snippet |")); //$NON-NLS-1$
        assertFalse(rendered, rendered.contains("**Incomplete:**")); //$NON-NLS-1$
        assertFalse(rendered, rendered.contains("cancelled by the operator")); //$NON-NLS-1$
    }

    /** An index that throws is still named, and is not rewritten as a cancel. */
    @Test
    public void anIndexFailureStaysAnIndexFailure() throws Exception
    {
        IReferenceFinder finder = finder((proxy, args) -> {
            throw new IllegalStateException("index exploded"); //$NON-NLS-1$
        });

        String rendered = collect(finder);

        assertTrue(rendered, rendered.contains("collecting callers failed")); //$NON-NLS-1$
        assertTrue(rendered, rendered.contains("index exploded")); //$NON-NLS-1$
        assertFalse(rendered, rendered.contains("Nothing calls this method.")); //$NON-NLS-1$
        assertFalse(rendered, rendered.contains("cancelled by the operator")); //$NON-NLS-1$
    }

    /**
     * Separate worker calls can enter the index at the same time.
     */
    @Test
    public void overlappingSearchesBothEnterTheIndex() throws Exception
    {
        CountDownLatch bothInside = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger entered = new AtomicInteger();
        IReferenceFinder finder = finder((proxy, args) -> {
            entered.incrementAndGet();
            bothInside.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
        {
            Future<String> first = pool.submit(() -> collect(finder));
            Future<String> second = pool.submit(() -> collect(finder));
            assertTrue("the two searches did not overlap", bothInside.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            release.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS).contains("Nothing calls this method.")); //$NON-NLS-1$
            assertTrue(second.get(5, TimeUnit.SECONDS).contains("Nothing calls this method.")); //$NON-NLS-1$
            assertTrue(entered.get() >= 2);
        }
        finally
        {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * Callers, callees and a deeper caller walk reach the module read and the index on the thread
     * that asked. Recording the thread around {@code execute} proves nothing: a missing project
     * returns before either read, and the old path posted those reads to the UI thread.
     */
    @Test
    public void bothDirectionsAndADeeperWalkReadOnTheCallingThread() throws Exception
    {
        List<Thread> reads = new CopyOnWriteArrayList<>();
        Probe probe = probe(reads);
        AtomicReference<Thread> worker = new AtomicReference<>();
        onItsOwnThread(() -> {
            worker.set(Thread.currentThread());
            String callers = probe.reader.execute(call("callers", "1")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(callers, callers.contains("CommonModules/Next/Module.bsl")); //$NON-NLS-1$
            assertEquals(1, probe.moduleReads.get());
            assertEquals(1, probe.indexReads.get());

            String callees = probe.reader.execute(call("callees", null)); //$NON-NLS-1$
            assertTrue(callees, callees.contains("| Write |")); //$NON-NLS-1$
            assertEquals(2, probe.moduleReads.get());
            assertEquals(1, probe.indexReads.get());

            String deeper = probe.reader.execute(call("callers", "2")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(deeper, deeper.contains("| 2 | 2 | CommonModules/Last/Module.bsl |")); //$NON-NLS-1$
            assertEquals(4, probe.moduleReads.get());
            assertEquals(3, probe.indexReads.get());
            return deeper;
        });
        assertFalse("a read ran on the UI thread", reads.stream().anyMatch(ACallHierarchyWalkLeavesTheUiThreadTest::onUiThread)); //$NON-NLS-1$
        assertTrue("a read left the thread that asked", //$NON-NLS-1$
            reads.stream().allMatch(thread -> thread == worker.get()));
    }

    /**
     * Level 1 yields two callers. A cancel raised while the first of those modules is loading is
     * visible before that module enters the index and before the second module of the same level
     * is loaded. Checking only between levels still reads the rest of the level.
     */
    @Test
    public void aCancelStopsBeforeTheNextFrontierItemLoadsItsModule() throws Exception
    {
        List<String> loaded = new ArrayList<>();
        AtomicInteger indexReads = new AtomicInteger();
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        CallHierarchyReader reader = new TestReader()
        {
            @Override
            IProject project(String projectName)
            {
                return existingProject(projectName);
            }

            @Override
            Module loadModule(IProject project, String modulePath)
            {
                loaded.add(modulePath);
                if (modulePath.contains("/First/")) //$NON-NLS-1$
                {
                    flag.cancel("operator"); //$NON-NLS-1$
                }
                return moduleNamed("Post", "Before"); //$NON-NLS-1$ //$NON-NLS-2$
            }

            @Override
            IReferenceFinder referenceFinder()
            {
                int entered = indexReads.incrementAndGet();
                return finder((proxy, args) -> {
                    if (entered == 1)
                    {
                        accept(args, referenceFrom(
                            "platform:/resource/Project/src/CommonModules/First/Module.bsl#x")); //$NON-NLS-1$
                        accept(args, referenceFrom(
                            "platform:/resource/Project/src/CommonModules/Second/Module.bsl#y")); //$NON-NLS-1$
                    }
                    return null;
                });
            }

            @Override
            CallerInfo callerOf(URI source, ResourceSet sharedResourceSet)
            {
                String uri = source.toString();
                CallerInfo caller = new CallerInfo();
                if (uri.contains("/First/")) //$NON-NLS-1$
                {
                    caller.modulePath = "CommonModules/First/Module.bsl"; //$NON-NLS-1$
                    caller.callerMethodName = "Post"; //$NON-NLS-1$
                }
                else
                {
                    caller.modulePath = "CommonModules/Second/Module.bsl"; //$NON-NLS-1$
                    caller.callerMethodName = "Before"; //$NON-NLS-1$
                }
                return caller;
            }
        };

        String answer = under(flag, () -> reader.execute(call("callers", "2"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("CommonModules/Billing/Module.bsl", "CommonModules/First/Module.bsl"), loaded); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, indexReads.get());
        assertTrue(answer, answer.contains("cancelled by the operator")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("Nothing calls this method.")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("could not be read")); //$NON-NLS-1$
    }

    /**
     * A transitive walk that already has rows and is then cancelled names the cancel. Calling that
     * an unreadable module is a different fact, and an empty remainder is not "nothing calls this".
     */
    @Test
    public void aCancelledTransitiveWalkNamesTheCancelNotAnUnreadModule() throws Exception
    {
        Class<?> callerType = Class.forName(
            "ru.aiedt.mcp.server.toolkit.ops.CallHierarchyReader$CallerInfo"); //$NON-NLS-1$
        Constructor<?> constructor = callerType.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object caller = constructor.newInstance();
        callerType.getDeclaredField("modulePath").set(caller, "CommonModules/First/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        callerType.getDeclaredField("callerMethodName").set(caller, "Before"); //$NON-NLS-1$ //$NON-NLS-2$
        callerType.getDeclaredField("level").setInt(caller, 1); //$NON-NLS-1$

        Method format = CallHierarchyReader.class.getDeclaredMethod("formatTransitiveOutput", //$NON-NLS-1$
            String.class, String.class, List.class, int.class, int.class, int.class, boolean.class,
            String.class, String.class);
        format.setAccessible(true);
        String answer = (String)format.invoke(new CallHierarchyReader(),
            "CommonModules/Billing/Module.bsl", "Post", List.of(caller), Integer.valueOf(10), //$NON-NLS-1$ //$NON-NLS-2$
            Integer.valueOf(3), Integer.valueOf(1), Boolean.FALSE,
            null, "Error: cancelled by the operator; what is below is what had been found by then, not the whole answer"); //$NON-NLS-1$

        assertTrue(answer, answer.contains("cancelled by the operator")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("CommonModules/First/Module.bsl")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("could not be read")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("Nothing calls this method.")); //$NON-NLS-1$
    }

    @Test
    public void cancellationAndFailureLeaveTheIndexBoundaryBeforeTheNextCall() throws Exception
    {
        List<String> events = new ArrayList<>();
        ThreadLocal<Boolean> active = new ThreadLocal<>();
        AtomicInteger searches = new AtomicInteger();
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        CallHierarchyReader reader = new TestReader()
        {
            @Override
            IProject project(String name)
            {
                return existingProject(name);
            }

            @Override
            Module loadModule(IProject project, String path)
            {
                assertFalse(Boolean.TRUE.equals(active.get()));
                events.add("load"); //$NON-NLS-1$
                return moduleNamed("Post"); //$NON-NLS-1$
            }

            @Override
            void readIndex(IProject project, Runnable work)
            {
                assertFalse(Boolean.TRUE.equals(active.get()));
                active.set(Boolean.TRUE);
                events.add("begin"); //$NON-NLS-1$
                try
                {
                    work.run();
                }
                finally
                {
                    events.add("end"); //$NON-NLS-1$
                    active.remove();
                }
            }

            @Override
            IReferenceFinder referenceFinder()
            {
                return finder((proxy, args) -> {
                    assertTrue("finder ran without its read transaction", Boolean.TRUE.equals(active.get())); //$NON-NLS-1$
                    events.add("search"); //$NON-NLS-1$
                    int search = searches.getAndIncrement();
                    if (search == 0)
                    {
                        accept(args, referenceFrom("platform:/resource/Project/src/CommonModules/Next/Module.bsl#x")); //$NON-NLS-1$
                        flag.cancel("operator"); //$NON-NLS-1$
                        assertTrue(((IProgressMonitor)args[3]).isCanceled());
                        throw new IllegalStateException("wrapped", new OperationCanceledException()); //$NON-NLS-1$
                    }
                    if (search == 1)
                    {
                        throw new IllegalStateException("index exploded"); //$NON-NLS-1$
                    }
                    accept(args, referenceFrom("platform:/resource/Project/src/CommonModules/Next/Module.bsl#x")); //$NON-NLS-1$
                    return null;
                });
            }

            @Override
            CallerInfo callerOf(URI source, ResourceSet sources)
            {
                assertFalse("source details ran inside the index transaction", Boolean.TRUE.equals(active.get())); //$NON-NLS-1$
                events.add("detail"); //$NON-NLS-1$
                CallerInfo caller = new CallerInfo();
                caller.modulePath = BslModuleAccess.extractModulePath(source.path());
                caller.callerMethodName = "Before"; //$NON-NLS-1$
                return caller;
            }
        };
        onItsOwnThread(() -> {
            Map<String, String> params = call("callers", "1"); //$NON-NLS-1$ //$NON-NLS-2$
            String cancelled = under(flag, () -> reader.execute(params));
            assertTrue(cancelled, cancelled.contains("cancelled by the operator")); //$NON-NLS-1$
            assertTrue(cancelled, cancelled.contains("**References found:** 1")); //$NON-NLS-1$
            assertTrue(cancelled, cancelled.contains("| CommonModules/Next/Module.bsl | - | - |")); //$NON-NLS-1$
            assertEquals(List.of("load", "begin", "search", "end"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertFalse(Boolean.TRUE.equals(active.get()));
            events.clear();

            String failed = reader.execute(params);
            assertTrue(failed, failed.contains("collecting callers failed: index exploded")); //$NON-NLS-1$
            assertEquals(List.of("load", "begin", "search", "end"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertFalse(Boolean.TRUE.equals(active.get()));
            events.clear();

            String finished = reader.execute(params);
            assertTrue(finished, finished.contains("| CommonModules/Next/Module.bsl | Before |")); //$NON-NLS-1$
            assertEquals(List.of("load", "begin", "search", "end", "detail"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            assertFalse(Boolean.TRUE.equals(active.get()));
            return finished;
        });
    }

    @Test
    public void cancellationDuringCalleeLoadWinsOverAnUnreadableModule() throws Exception
    {
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        CallHierarchyReader reader = new TestReader()
        {
            @Override
            IProject project(String name)
            {
                return existingProject(name);
            }

            @Override
            Module loadModule(IProject project, String path)
            {
                flag.cancel("operator"); //$NON-NLS-1$
                return null;
            }
        };
        String answer = under(flag, () -> reader.execute(call("callees", null))); //$NON-NLS-1$
        assertTrue(answer, answer.contains("cancelled by the operator")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("This method does not call anything.")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("could not load")); //$NON-NLS-1$
    }

    @Test
    public void cancellationDuringCalleeWalkKeepsTheFoundCallWithoutCountingModules() throws Exception
    {
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        Module fixture = moduleNamed("Post"); //$NON-NLS-1$
        Procedure post = (Procedure)fixture.getMethods().get(0);
        Invocation first = (Invocation)((SimpleStatement)post.getStatements().get(0)).getLeft();
        Invocation later = EcoreUtil.copy(first);
        ((StaticFeatureAccess)later.getMethodAccess()).setName("NeverRead"); //$NON-NLS-1$
        TreeIterator<EObject> calls = EcoreUtil.getAllContents(List.of(first, later));
        TreeIterator<EObject> interrupted = new TreeIterator<>()
        {
            @Override
            public boolean hasNext()
            {
                return calls.hasNext();
            }

            @Override
            public EObject next()
            {
                EObject node = calls.next();
                if (node == first)
                {
                    // The loop has passed its cancellation check for this node, but not the next.
                    flag.cancel("operator"); //$NON-NLS-1$
                }
                return node;
            }

            @Override
            public void prune()
            {
                calls.prune();
            }
        };
        Procedure methodWithCancel = (Procedure)Proxy.newProxyInstance(Procedure.class.getClassLoader(),
            new Class<?>[] {Procedure.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getName" -> post.getName(); //$NON-NLS-1$
                case "eAllContents" -> interrupted; //$NON-NLS-1$
                default -> plain(method);
            });
        Module module = (Module)Proxy.newProxyInstance(Module.class.getClassLoader(),
            new Class<?>[] {Module.class}, (proxy, method, args) -> "allMethods".equals(method.getName()) //$NON-NLS-1$
                ? new BasicEList<>(List.of(methodWithCancel)) : plain(method));
        CallHierarchyReader reader = new TestReader()
        {
            @Override
            Module loadModule(IProject project, String path)
            {
                return module;
            }
        };

        String answer = under(flag, () -> reader.execute(call("callees", null))); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Write |")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("NeverRead")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**Incomplete:** Error: cancelled by the operator")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("cancelled by the operator after")); //$NON-NLS-1$
    }

    private static Probe probe(List<Thread> reads)
    {
        Probe probe = new Probe();
        probe.reader = new TestReader()
        {
            @Override
            IProject project(String projectName)
            {
                return existingProject(projectName);
            }

            @Override
            Module loadModule(IProject project, String modulePath)
            {
                reads.add(Thread.currentThread());
                probe.moduleReads.incrementAndGet();
                return moduleNamed(modulePath.contains("/Next/") ? "Before" : "Post"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }

            @Override
            IReferenceFinder referenceFinder()
            {
                reads.add(Thread.currentThread());
                return finder((proxy, args) -> {
                    reads.add(Thread.currentThread());
                    int entered = probe.indexReads.incrementAndGet();
                    String module = entered == 3 ? "Last" : "Next"; //$NON-NLS-1$ //$NON-NLS-2$
                    accept(args, referenceFrom("platform:/resource/Project/src/CommonModules/" //$NON-NLS-1$
                        + module + "/Module.bsl#x")); //$NON-NLS-1$
                    return null;
                });
            }

            @Override
            CallerInfo callerOf(URI source, ResourceSet sharedResourceSet)
            {
                CallerInfo caller = new CallerInfo();
                caller.modulePath = BslModuleAccess.extractModulePath(source.path());
                caller.callerMethodName = "Before"; //$NON-NLS-1$
                return caller;
            }
        };
        return probe;
    }

    private static IProject existingProject(String projectName)
    {
        return (IProject)Proxy.newProxyInstance(IProject.class.getClassLoader(),
            new Class<?>[] {IProject.class}, (proxy, method, args) -> {
                if ("exists".equals(method.getName())) //$NON-NLS-1$
                {
                    return Boolean.TRUE;
                }
                if ("getName".equals(method.getName())) //$NON-NLS-1$
                {
                    return projectName;
                }
                if ("getFile".equals(method.getName())) //$NON-NLS-1$
                {
                    return Proxy.newProxyInstance(IFile.class.getClassLoader(),
                        new Class<?>[] {IFile.class}, (file, member, values) -> plain(member));
                }
                return plain(method);
            });
    }

    private static Module moduleNamed(String... methodNames)
    {
        BslFactory factory = BslFactory.eINSTANCE;
        Module module = factory.createModule();
        for (String methodName : methodNames)
        {
            com._1c.g5.v8.dt.bsl.model.Procedure method = factory.createProcedure();
            method.setName(methodName);
            module.getMethods().add(method);
        }
        com._1c.g5.v8.dt.bsl.model.Procedure first = (com._1c.g5.v8.dt.bsl.model.Procedure)module.getMethods().get(0);
        com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess called = factory.createStaticFeatureAccess();
        called.setName("Write"); //$NON-NLS-1$
        com._1c.g5.v8.dt.bsl.model.Invocation call = factory.createInvocation();
        call.setMethodAccess(called);
        com._1c.g5.v8.dt.bsl.model.SimpleStatement statement = factory.createSimpleStatement();
        statement.setLeft(call);
        first.getStatements().add(statement);
        return module;
    }

    @SuppressWarnings("unchecked")
    private static void accept(Object[] args, IReferenceDescription reference)
    {
        for (Object arg : args)
        {
            if (arg instanceof IAcceptor)
            {
                ((IAcceptor<IReferenceDescription>)arg).accept(reference);
            }
        }
    }

    private static final class Probe
    {
        CallHierarchyReader reader;

        final AtomicInteger moduleReads = new AtomicInteger();

        final AtomicInteger indexReads = new AtomicInteger();
    }

    private static String collect(IReferenceFinder finder)
    {
        return new TestReader()
        {
            @Override
            IReferenceFinder referenceFinder()
            {
                return finder;
            }

            @Override
            CallerInfo callerOf(URI source, ResourceSet resources)
            {
                CallerInfo caller = new CallerInfo();
                caller.modulePath = BslModuleAccess.extractModulePath(source.path());
                return caller;
            }
        }.execute(call("callers", "1")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static class TestReader extends CallHierarchyReader
    {
        @Override
        IProject project(String name)
        {
            return existingProject(name);
        }

        @Override
        Module loadModule(IProject project, String path)
        {
            return moduleNamed("Post"); //$NON-NLS-1$
        }

        IReferenceFinder referenceFinder()
        {
            return null;
        }

        @Override
        IResourceServiceProvider bslServices()
        {
            return (IResourceServiceProvider)Proxy.newProxyInstance(IResourceServiceProvider.class.getClassLoader(),
                new Class<?>[] {IResourceServiceProvider.class}, (proxy, method, args) ->
                    "get".equals(method.getName()) && args[0] == IReferenceFinder.class //$NON-NLS-1$
                        ? referenceFinder() : plain(method));
        }

        @Override
        void readIndex(IProject project, Runnable work)
        {
            work.run();
        }
    }

    private static Map<String, String> call(String direction, String depth)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "Project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "CommonModules/Billing/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "Post"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", direction); //$NON-NLS-1$
        if (depth != null)
        {
            params.put("depth", depth); //$NON-NLS-1$
        }
        return params;
    }

    private static <T> T under(ToolCallScope.Cancellation flag, Work<T> work) throws Exception
    {
        ToolCallScope.enter(ToolCallScope.forCancellation(flag));
        try
        {
            return work.get();
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    private static String onItsOwnThread(Work<String> work) throws Exception
    {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try
        {
            Display display = Display.getDefault();
            Future<String> result = pool.submit(work::get);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (!result.isDone() && System.nanoTime() < deadline)
            {
                if (!display.readAndDispatch())
                {
                    Thread.yield();
                }
            }
            return result.get(1, TimeUnit.SECONDS);
        }
        finally
        {
            pool.shutdownNow();
        }
    }

    private static boolean onUiThread(Thread thread)
    {
        if (thread == null)
        {
            return false;
        }
        Display display = Display.getDefault();
        return display != null && display.getThread() == thread;
    }

    private static IReferenceFinder finder(FinderBehaviour behaviour)
    {
        return (IReferenceFinder)Proxy.newProxyInstance(IReferenceFinder.class.getClassLoader(),
            new Class<?>[] {IReferenceFinder.class}, (proxy, method, args) -> {
                if ("findAllReferences".equals(method.getName())) //$NON-NLS-1$
                {
                    return behaviour.run(proxy, args);
                }
                return plain(method);
            });
    }

    private static IReferenceDescription referenceFrom(String uri)
    {
        return (IReferenceDescription)Proxy.newProxyInstance(IReferenceDescription.class.getClassLoader(),
            new Class<?>[] {IReferenceDescription.class}, (proxy, method, args) -> {
                if ("getSourceEObjectUri".equals(method.getName())) //$NON-NLS-1$
                {
                    return URI.createURI(uri);
                }
                return plain(method);
            });
    }

    private static Object plain(Method method)
    {
        Class<?> type = method.getReturnType();
        if (!type.isPrimitive())
        {
            return null;
        }
        if (type == boolean.class)
        {
            return Boolean.FALSE;
        }
        if (type == void.class)
        {
            return null;
        }
        if (type == long.class)
        {
            return Long.valueOf(0L);
        }
        return Integer.valueOf(0);
    }

    @FunctionalInterface
    private interface FinderBehaviour
    {
        Object run(Object proxy, Object[] args) throws Exception;
    }

    @FunctionalInterface
    private interface Work<T>
    {
        T get() throws Exception;
    }
}
