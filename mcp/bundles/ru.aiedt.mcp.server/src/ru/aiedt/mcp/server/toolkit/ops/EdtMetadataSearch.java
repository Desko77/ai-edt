/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.TextSearcherCompatibility;
import ru.aiedt.mcp.server.support.WatchForCancel;

/** Optional EDT model search: no UI, no module index and no independent metadata index. */
final class EdtMetadataSearch
{
    private static final String CORE = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
    private static final String PLUGIN = "com._1c.g5.v8.dt.internal.search.core.SearchCorePlugin"; //$NON-NLS-1$
    private static final String DERIVED = "com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider"; //$NON-NLS-1$
    private static final List<String> FIELDS = List.of("LANGUAGE_ELEMENTS", "UI_STRINGS", "COMMENTS"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final List<String> AREAS = List.of("METADATA", "ATTRIBUTES", "TABULAR_SECTIONS", "DIMENSIONS", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "RESOURCES", "VALUES", "COLUMNS", "ADDRESSING_ATTRIBUTES", "COMMANDS"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    private static final long POLL_MS = 25L;
    private static final long GRACE = TimeUnit.MILLISECONDS.toNanos(150);
    private static final Slot EDT = new Slot();

    private EdtMetadataSearch() { }

    static String search(IProject project, List<String> patterns, MetadataSearchResults results, Monitor monitor)
        throws Unavailable
    {
        return search(EDT, monitor, () -> {
            // Bundle activation, service creation and model lookup may start their own workers.
            // Do the preparation outside the group reserved for TextSearcher.
            Api api = new Api(project);
            return () -> api.search(patterns, results, monitor);
        });
    }

    static String search(Slot slot, Monitor monitor, Preparation prepare) throws Unavailable
    {
        Outcome outcome = slot.runPrepared(monitor, prepare);
        if (outcome.stopReason() != null)
        {
            return outcome.stopReason();
        }
        if (outcome.failure() != null)
        {
            Throwable failure = root(outcome.failure());
            if (isProjectLoading(failure))
            {
                return "edtProjectLoading"; //$NON-NLS-1$
            }
            if (failure instanceof Unavailable unavailable)
            {
                throw unavailable;
            }
            Activator.logDebug("EDT metadata search stopped: " + failure.getClass().getName()); //$NON-NLS-1$
            return "edtSearchFailed"; //$NON-NLS-1$
        }
        return null;
    }

    static Outcome run(Monitor monitor, Body body)
    {
        return EDT.run(monitor, body);
    }

    /** The failure behind EDT's own exception transports; shared with the rename preview. */
    static Throwable root(Throwable error)
    {
        // Only unwrap transports used by EDT's search; arbitrary failures are not readiness signals.
        for (int depth = 0; depth < 16; depth++)
        {
            Throwable cause = error instanceof CoreException core ? core.getStatus().getException()
                : error instanceof InvocationTargetException || error instanceof ExecutionException ? error.getCause() : null;
            if (cause == null || cause == error)
            {
                break;
            }
            error = cause;
        }
        return error;
    }

    /** Whether the failure is EDT still loading the project; shared with the rename preview. */
    static boolean isProjectLoading(Throwable failure)
    {
        if (!(failure instanceof IllegalStateException))
        {
            return false;
        }
        String message = failure.getMessage();
        if (message == null || !message.startsWith("External property manager associated with model '") //$NON-NLS-1$
            || !message.endsWith("' is not active")) //$NON-NLS-1$
        {
            return false;
        }
        for (StackTraceElement frame : failure.getStackTrace())
        {
            if (frame.getClassName().startsWith("com._1c.g5.v8.dt.")) //$NON-NLS-1$
            {
                return "com._1c.g5.v8.dt.internal.md.ExternalPropertyManagerRegistry".equals(frame.getClassName()) //$NON-NLS-1$
                    && "getExternalPropertyManager".equals(frame.getMethodName()); //$NON-NLS-1$
            }
        }
        return false;
    }

    static final class Unavailable extends Exception
    {
        private static final long serialVersionUID = 1L;

        Unavailable(String reason)
        {
            super(reason);
        }
    }

    static final class Monitor extends NullProgressMonitor
    {
        private final WatchForCancel watch = WatchForCancel.begin();
        private final LongSupplier clock;
        private final long deadline;
        private final AtomicReference<String> reason = new AtomicReference<>();

        Monitor(LongSupplier clock, long deadline)
        {
            this.clock = clock;
            this.deadline = deadline;
        }

        @Override
        public boolean isCanceled()
        {
            if (watch.raised())
            {
                stop("operatorCancelled"); //$NON-NLS-1$
            }
            else if (clock.getAsLong() - deadline >= 0)
            {
                stop("timeout"); //$NON-NLS-1$
            }
            return reason.get() != null;
        }

        @Override
        public void setCanceled(boolean cancel)
        {
            if (cancel && !isCanceled())
            {
                stop("edtCancelled"); //$NON-NLS-1$
            }
        }

        void stop(String why)
        {
            reason.compareAndSet(null, why);
        }

        String reason()
        {
            return reason.get();
        }
    }

    @FunctionalInterface
    interface Body
    {
        void run() throws ReflectiveOperationException, Unavailable;
    }

    record Outcome(String stopReason, Throwable failure) { }

    @FunctionalInterface
    interface Preparation
    {
        Body prepare() throws ReflectiveOperationException, Unavailable;
    }

    /** Keeps one slot while the current call or one of its native search workers is alive. */
    static final class Slot
    {
        private Run prior;
        private boolean claimed;

        Outcome run(Monitor monitor, Body body)
        {
            return execute(monitor, null, body);
        }

        Outcome runPrepared(Monitor monitor, Preparation prepare)
        {
            return execute(monitor, prepare, null);
        }

        private Outcome execute(Monitor monitor, Preparation prepare, Body body)
        {
            if (monitor.isCanceled())
            {
                return new Outcome(monitor.reason(), null);
            }
            Run run;
            synchronized (this)
            {
                if (claimed || (prior != null && !prior.live().isEmpty()))
                {
                    return new Outcome("edtSearchBusy", null); //$NON-NLS-1$
                }
                prior = run = new Run();
                claimed = true;
            }
            try
            {
                if (prepare != null)
                {
                    AtomicReference<Body> prepared = new AtomicReference<>();
                    run.start(null, () -> prepared.set(prepare.prepare()), monitor);
                    run.await(monitor);
                    if (run.failure.get() != null || monitor.reason() != null || monitor.isCanceled())
                    {
                        return new Outcome(monitor.reason(), run.failure.get());
                    }
                    body = prepared.get();
                }
                run.group = prepare == null ? null : new ThreadGroup("ai-edt-metadata-search"); //$NON-NLS-1$
                run.start(run.group, body, monitor);
                run.await(monitor);
                return new Outcome(monitor.reason(), run.failure.get());
            }
            finally
            {
                synchronized (this)
                {
                    claimed = false;
                    if (run.live().isEmpty())
                    {
                        prior = null;
                    }
                }
                if (run.interrupted)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final class Run
    {
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private ThreadGroup group;
        private Thread coordinator;
        private boolean interrupted;

        void start(ThreadGroup threadGroup, Body body, Monitor monitor)
        {
            coordinator = new Thread(threadGroup, () -> {
                try
                {
                    body.run();
                    if (Thread.currentThread().isInterrupted())
                    {
                        monitor.setCanceled(true);
                    }
                }
                catch (ReflectiveOperationException | Unavailable | RuntimeException | LinkageError ex)
                {
                    if (root(ex) instanceof OperationCanceledException)
                    {
                        monitor.setCanceled(true);
                    }
                    else
                    {
                        failure.set(ex);
                    }
                }
            }, "ai-edt-metadata-search-coordinator", 0, false); //$NON-NLS-1$
            coordinator.setDaemon(true);
            coordinator.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
            coordinator.start();
        }

        void await(Monitor monitor)
        {
            long cancellingSince = 0;
            boolean interruptSent = false;
            for (;;)
            {
                List<Thread> live = live();
                if (live.isEmpty())
                {
                    return;
                }
                if (!coordinator.isAlive() || monitor.isCanceled())
                {
                    long now = System.nanoTime();
                    if (cancellingSince == 0)
                    {
                        cancellingSince = now;
                    }
                    else if (!interruptSent && now - cancellingSince >= GRACE)
                    {
                        if (coordinator.isAlive())
                        {
                            coordinator.interrupt();
                        }
                        for (Thread thread : live)
                        {
                            if (thread instanceof ForkJoinWorkerThread fork && !fork.getPool().isShutdown())
                            {
                                // EDT may bypass shutdown when search unwinds on cancellation.
                                fork.getPool().shutdownNow();
                            }
                        }
                        interruptSent = true;
                    }
                    else if (interruptSent && now - cancellingSince >= 2 * GRACE)
                    {
                        monitor.stop("edtWorkersStillRunning"); //$NON-NLS-1$
                        return;
                    }
                }
                try
                {
                    if (coordinator.isAlive())
                    {
                        coordinator.join(POLL_MS);
                    }
                    else
                    {
                        Thread.sleep(POLL_MS);
                    }
                }
                catch (InterruptedException ex)
                {
                    interrupted = true;
                    monitor.stop("operatorCancelled"); //$NON-NLS-1$
                }
            }
        }

        List<Thread> live()
        {
            List<Thread> live = new ArrayList<>();
            if (coordinator != null && coordinator.isAlive())
            {
                live.add(coordinator);
            }
            if (group != null)
            {
                Thread[] threads = new Thread[Math.max(8, group.activeCount() + 4)];
                int count;
                while ((count = group.enumerate(threads, true)) == threads.length)
                {
                    threads = new Thread[threads.length * 2];
                }
                for (int i = 0; i < count; i++)
                {
                    if (threads[i] instanceof ForkJoinWorkerThread fork && fork.isAlive()
                        && fork.getPool() != ForkJoinPool.commonPool())
                    {
                        live.add(fork);
                    }
                }
            }
            return live;
        }
    }


    private static final class Api
    {
        private final IProject project;
        private final Constructor<?> constructor;
        private final Class<?> scopeType;
        private final Class<?> collectorType;
        private final Class<?> modelMatch;
        private final Method search;
        private final Method getModel;
        private final Method getObjectId;
        private final Method getTopObjectId;
        private final Object scope;
        private final Object manager;
        private final Object indexProvider;
        private final Object registry;
        private final Object host;
        private final Object derived;

        Api(IProject project) throws ReflectiveOperationException, Unavailable
        {
            this.project = project;
            Bundle bundle = Platform.getBundle(CORE);
            if (bundle == null || bundle.getState() == Bundle.UNINSTALLED)
            {
                throw new Unavailable("searchBundleUnavailable"); //$NON-NLS-1$
            }
            try
            {
                Class<?> searcher = bundle.loadClass(CORE + ".TextSearcher"); //$NON-NLS-1$
                scopeType = bundle.loadClass(CORE + ".TextSearchScopeSettings"); //$NON-NLS-1$
                collectorType = bundle.loadClass(CORE + ".ISearchResultCollector"); //$NON-NLS-1$
                Class<?> indexType = bundle.loadClass(CORE + ".text.ITextSearchIndexProvider"); //$NON-NLS-1$
                Class<?> registryType = bundle.loadClass("com._1c.g5.v8.dt.md.IExternalPropertyManagerRegistry"); //$NON-NLS-1$
                Class<?> hostType = bundle.loadClass("com._1c.g5.v8.dt.core.platform.management.IDtHostResourceManager"); //$NON-NLS-1$
                constructor = TextSearcherCompatibility.select(searcher,
                    new Class<?>[] {scopeType, collectorType, IBmModelManager.class, indexType, registryType, hostType},
                    () -> bundle.loadClass(DERIVED));
                search = searcher.getMethod("search", IProgressMonitor.class); //$NON-NLS-1$
                modelMatch = bundle.loadClass(CORE + ".text.TextSearchModelMatch"); //$NON-NLS-1$
                getModel = modelMatch.getMethod("getModel"); //$NON-NLS-1$
                getObjectId = modelMatch.getMethod("getObjectId"); //$NON-NLS-1$
                getTopObjectId = modelMatch.getMethod("getTopObjectId"); //$NON-NLS-1$
                scope = scopeType.getConstructor().newInstance();
                addEnums(bundle, "addSearchFor", "SearchFor", FIELDS); //$NON-NLS-1$ //$NON-NLS-2$
                addEnums(bundle, "addSearchIn", "SearchIn", AREAS); //$NON-NLS-1$ //$NON-NLS-2$
                scopeType.getMethod("addProjects", Collection.class).invoke(scope, List.of(project)); //$NON-NLS-1$
                Class<?> plugin = bundle.loadClass(PLUGIN);
                Object singleton = plugin.getMethod("getDefault").invoke(null); //$NON-NLS-1$
                Method getInjector = plugin.getMethod("getInjector"); //$NON-NLS-1$
                Object injector = singleton == null ? null : getInjector.invoke(singleton);
                if (injector == null)
                {
                    throw new Unavailable("searchInjectorUnavailable"); //$NON-NLS-1$
                }
                Method getInstance = getInjector.getReturnType().getMethod("getInstance", Class.class); //$NON-NLS-1$
                manager = getInstance.invoke(injector, IBmModelManager.class);
                IBmModel model = manager == null ? null : ((IBmModelManager)manager).getModel(project);
                if (model == null || model.isDisposed() || !model.getEngine().isActive())
                {
                    throw new Unavailable("searchModelUnavailable"); //$NON-NLS-1$
                }
                indexProvider = getInstance.invoke(injector, indexType);
                registry = getInstance.invoke(injector, registryType);
                host = getInstance.invoke(injector, hostType);
                derived = constructor.getParameterCount() == 8 && constructor.getParameterTypes()[1] != boolean.class
                    ? getInstance.invoke(injector, constructor.getParameterTypes()[7]) : null;
            }
            catch (ReflectiveOperationException | RuntimeException | LinkageError ex)
            {
                Throwable cause = root(ex);
                if (cause instanceof IllegalStateException failure)
                {
                    // A service that threw is different from an unavailable search API.
                    // Let the caller distinguish the precise readiness failure from other errors.
                    throw failure;
                }
                if (cause instanceof OperationCanceledException cancelled)
                {
                    throw cancelled;
                }
                Activator.logDebug("EDT metadata search setup unavailable: " + cause.getClass().getName()); //$NON-NLS-1$
                throw new Unavailable("searchApiUnavailable"); //$NON-NLS-1$
            }
        }

        private void addEnums(Bundle bundle, String method, String enumName, List<String> names)
            throws ReflectiveOperationException
        {
            Class<?> type = bundle.loadClass(CORE + "." + enumName); //$NON-NLS-1$
            Object values = Array.newInstance(type, names.size());
            for (int i = 0; i < names.size(); i++)
            {
                Array.set(values, i, type.getField(names.get(i)).get(null));
            }
            scopeType.getMethod(method, values.getClass()).invoke(scope, values);
        }

        void search(List<String> patterns, MetadataSearchResults results, Monitor monitor)
            throws ReflectiveOperationException, Unavailable
        {
            Object callback = Proxy.newProxyInstance(collectorType.getClassLoader(), new Class<?>[] {collectorType},
                (proxy, method, args) -> {
                    switch (method.getName())
                    {
                    case "addMatch": //$NON-NLS-1$
                        collect(args[0], results, monitor);
                        return null;
                    case "addMatches": //$NON-NLS-1$
                        for (Object match : (Collection<?>)args[0])
                        {
                            if (monitor.isCanceled())
                            {
                                break;
                            }
                            collect(match, results, monitor);
                        }
                        return null;
                    case "toString": return "Metadata search collector"; //$NON-NLS-1$ //$NON-NLS-2$
                    case "hashCode": return System.identityHashCode(proxy); //$NON-NLS-1$
                    case "equals": return proxy == args[0]; //$NON-NLS-1$
                    default: throw new UnsupportedOperationException(method.getName());
                    }
                });
            for (String pattern : patterns)
            {
                if (monitor.isCanceled())
                {
                    return;
                }
                if (!project.isAccessible())
                {
                    throw new Unavailable("searchProjectUnavailable"); //$NON-NLS-1$
                }
                Object[] values = {pattern, scope, callback, manager, indexProvider, registry, host};
                Object searcher;
                try
                {
                    searcher = constructor.newInstance(TextSearcherCompatibility.arguments(constructor, values, () -> derived));
                }
                catch (ReflectiveOperationException | LinkageError ex)
                {
                    Throwable cause = root(ex);
                    if (cause instanceof IllegalStateException failure)
                    {
                        throw failure;
                    }
                    if (cause instanceof OperationCanceledException cancelled)
                    {
                        throw cancelled;
                    }
                    Activator.logDebug("EDT metadata search constructor failed: " + cause.getClass().getName()); //$NON-NLS-1$
                    throw new Unavailable("searchConstructorUnavailable"); //$NON-NLS-1$
                }
                search.invoke(searcher, monitor);
                if (Thread.currentThread().isInterrupted())
                {
                    monitor.setCanceled(true);
                    return;
                }
            }
        }

        private void collect(Object match, MetadataSearchResults results, Monitor monitor)
        {
            if (monitor.isCanceled() || !modelMatch.isInstance(match))
            {
                return;
            }
            try
            {
                // EDT 12.3, 13 and 14 call the model collector inside ExecuteTextModelSearcher
                // and its BM read task. Never fall back to a nested read transaction here.
                IBmModel model = (IBmModel)getModel.invoke(match);
                IBmTransaction tx = model == null ? null : model.getEngine().getCurrentTransaction();
                if (tx == null || !tx.isReadOnly())
                {
                    results.unreadable();
                    return;
                }
                long id = ((Number)getObjectId.invoke(match)).longValue();
                long topId = ((Number)getTopObjectId.invoke(match)).longValue();
                IBmObject object = tx.getObjectById(id);
                IBmObject top = id == topId ? object : tx.getObjectById(topId);
                if (object == null || top == null)
                {
                    results.unreadable();
                    return;
                }
                results.accept(MetadataSearchResults.fromModel(object, top));
                if (results.atCapacity())
                {
                    monitor.stop("resultCapacity"); //$NON-NLS-1$
                }
            }
            catch (ReflectiveOperationException | RuntimeException | LinkageError ex)
            {
                // A failed model entry is counted instead of terminating EDT's worker task.
                results.unreadable();
            }
        }
    }
}
