/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Map;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.findrefs.IReferenceFinder;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.toolkit.ops.BslModuleAccess;

/**
 * Holds the caller count of {@link BslCallGraphHelper#countCallers(Method)} to running inside a
 * read-only task of the BM model, and to leaving that task when the search fails.
 * <p>
 * The count asked {@code findAllReferences} with no transaction of its own, where
 * {@code CallHierarchyReader.readIndex} runs its walk inside one. A finder that throws before it
 * exhausts its iterator can leave the transaction it opened implicitly bound to the thread; the
 * read task of the model is what releases it on every exit.
 * </p>
 * <p>
 * The finder and the model are stand-ins. The finder notes the task that was open when it was
 * asked to search, and the transaction that task was given; the model binds that transaction for
 * the run of the task and releases it when the task ends. A search that ran in no task at all is
 * told apart from a task that was entered and not left.
 * </p>
 */
public class ACallerCountSearchRunsInAReadTaskOfTheModelTest
{
    /** The extension the count looks the BSL provider up by in the Xtext registry. */
    private static final String BSL_EXTENSION = "bsl"; //$NON-NLS-1$

    /** The address of a caller the finder reports. */
    private static final String CALLER =
        "platform:/resource/P/src/CommonModules/Other/Module.bsl#//x"; //$NON-NLS-1$

    /** The address of the method whose callers are counted. */
    private static final String COUNTED =
        "platform:/resource/P/src/CommonModules/Probe/Module.bsl#//m"; //$NON-NLS-1$

    private final Map<String, Object> providers =
        IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();

    private boolean providerSwapped;
    private Object previousProvider;

    private Activator activator;
    private Field modelTracker;
    private boolean trackerSwapped;
    private Object previousTracker;

    /** The transaction the model hands every read task. */
    private IBmTransaction transaction;

    /** The transaction bound while a read task runs, {@code null} outside every task. */
    private IBmTransaction bound;

    private int tasksEntered;
    private int tasksExited;

    private IReferenceFinder finder;

    /** What the finder saw when it was asked to search. */
    private int searches;
    private int openTasksAtSearch;
    private IBmTransaction transactionAtSearch;

    /** Puts the finder and the model stand-ins where the count reaches them. */
    @Before
    public void theFinderAndTheModelAreStandIns() throws Exception
    {
        assertEquals("the extension the count looks the provider up by", //$NON-NLS-1$
            BSL_EXTENSION, BslModuleAccess.BSL_LOOKUP_URI.fileExtension());
        activator = Activator.getDefault();
        assertNotNull("the plugin has to be active in the test runtime", activator); //$NON-NLS-1$
        modelTracker = activator.getClass().getDeclaredField("bmModelManagerTracker"); //$NON-NLS-1$
        modelTracker.setAccessible(true);

        transaction = (IBmTransaction)Proxy.newProxyInstance(IBmTransaction.class.getClassLoader(),
            new Class<?>[] {IBmTransaction.class}, (proxy, method, args) ->
                "isReadOnly".equals(method.getName()) ? Boolean.TRUE : plain(method)); //$NON-NLS-1$
        IBmModel model = (IBmModel)Proxy.newProxyInstance(IBmModel.class.getClassLoader(),
            new Class<?>[] {IBmModel.class}, (proxy, method, args) -> {
                if (!"executeReadonlyTask".equals(method.getName())) //$NON-NLS-1$
                {
                    return plain(method);
                }
                // The model binds the task's transaction for the run of the task and releases it
                // on every exit, a failure included.
                IBmTransaction outer = bound;
                bound = transaction;
                tasksEntered++;
                try
                {
                    return ((IBmTask<?>)args[0]).execute(transaction, new NullProgressMonitor());
                }
                finally
                {
                    bound = outer;
                    tasksExited++;
                }
            });
        IBmModelManager manager = (IBmModelManager)Proxy.newProxyInstance(
            IBmModelManager.class.getClassLoader(), new Class<?>[] {IBmModelManager.class},
            (proxy, method, args) -> "getModel".equals(method.getName()) ? model //$NON-NLS-1$
                : plain(method));
        IResourceServiceProvider provider = (IResourceServiceProvider)Proxy.newProxyInstance(
            IResourceServiceProvider.class.getClassLoader(),
            new Class<?>[] {IResourceServiceProvider.class}, (proxy, method, args) -> {
                if ("get".equals(method.getName()) //$NON-NLS-1$
                    && IReferenceFinder.class.equals(args[0]))
                {
                    return finder;
                }
                return plain(method);
            });

        previousProvider = providers.put(BSL_EXTENSION, provider);
        providerSwapped = true;
        previousTracker = modelTracker.get(activator);
        modelTracker.set(activator, new ServiceTracker<IBmModelManager, IBmModelManager>(
            FrameworkUtil.getBundle(getClass()).getBundleContext(), IBmModelManager.class, null)
        {
            @Override
            public IBmModelManager getService()
            {
                return manager;
            }
        });
        trackerSwapped = true;
    }

    /** Puts the BSL provider and the model manager back. */
    @After
    public void theRegistryAndTheActivatorArePutBack() throws Exception
    {
        if (providerSwapped)
        {
            if (previousProvider == null)
            {
                providers.remove(BSL_EXTENSION);
            }
            else
            {
                providers.put(BSL_EXTENSION, previousProvider);
            }
        }
        if (trackerSwapped)
        {
            modelTracker.set(activator, previousTracker);
        }
    }

    /** A search that fails after one reference answers unknown, not the one it counted. */
    @Test
    public void aFailingSearchAnswersUnknownNotItsPartialCount()
    {
        assertEquals(-1, counted(this::reportsOneThenFails));
    }

    /** A search that runs to its end answers the references it reported. */
    @Test
    public void aSearchCountsTheReferencesItReports()
    {
        assertEquals(2, counted(args -> {
            report(args, CALLER);
            report(args, CALLER);
        }));
    }

    /**
     * The read task of the model owns the search: the search runs inside one, on the transaction
     * the model gave it, and the task is left when the search fails.
     */
    @Test
    public void aFailingSearchIsOwnedByTheReadTaskOfTheModel()
    {
        assertEquals(-1, counted(this::reportsOneThenFails));

        assertEquals("findAllReferences ran outside every read task of the BM model", //$NON-NLS-1$
            1, tasksEntered);
        assertEquals("a read task was entered, but the search ran outside it", 1, //$NON-NLS-1$
            openTasksAtSearch);
        assertSame("the search did not run on the transaction the task was given", //$NON-NLS-1$
            transaction, transactionAtSearch);
        assertEquals("the read task was not left after the search failed", 0, //$NON-NLS-1$
            tasksEntered - tasksExited);
    }

    /**
     * Counts the callers of a method through the given search, and checks that the search was
     * reached, so an answer is never read off the real index.
     *
     * @param behaviour what the search does with its arguments
     * @return the count
     */
    private int counted(SearchBehaviour behaviour)
    {
        finder = (IReferenceFinder)Proxy.newProxyInstance(IReferenceFinder.class.getClassLoader(),
            new Class<?>[] {IReferenceFinder.class}, (proxy, method, args) -> {
                if (!"findAllReferences".equals(method.getName())) //$NON-NLS-1$
                {
                    return plain(method);
                }
                searches++;
                openTasksAtSearch = tasksEntered - tasksExited;
                transactionAtSearch = bound;
                behaviour.search(args);
                return null;
            });
        int answer = BslCallGraphHelper.countCallers(countedMethod());
        assertEquals("the finder stand-in was not reached through the bsl provider", //$NON-NLS-1$
            1, searches);
        return answer;
    }

    /** Reports one caller, then dies before the iterator is exhausted. */
    private void reportsOneThenFails(Object[] args)
    {
        report(args, CALLER);
        throw new IllegalStateException("index exploded"); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")
    private static void report(Object[] args, String address)
    {
        ((IAcceptor<IReferenceDescription>)args[2]).accept(referenceFrom(address));
    }

    /**
     * The method whose callers are counted, addressed the way a resolved method of a module is.
     *
     * @return the method
     */
    private static Method countedMethod()
    {
        return (Method)Proxy.newProxyInstance(Method.class.getClassLoader(),
            new Class<?>[] {Method.class, InternalEObject.class}, (proxy, method, args) -> {
                if ("eIsProxy".equals(method.getName())) //$NON-NLS-1$
                {
                    return Boolean.TRUE;
                }
                if ("eProxyURI".equals(method.getName())) //$NON-NLS-1$
                {
                    return URI.createURI(COUNTED);
                }
                return plain(method);
            });
    }

    /**
     * A reference description whose source lives at the given address.
     *
     * @param address the platform URI of the calling module
     * @return the description
     */
    private static IReferenceDescription referenceFrom(String address)
    {
        return (IReferenceDescription)Proxy.newProxyInstance(
            IReferenceDescription.class.getClassLoader(),
            new Class<?>[] {IReferenceDescription.class}, (proxy, method, args) -> {
                if ("getSourceEObjectUri".equals(method.getName())) //$NON-NLS-1$
                {
                    return URI.createURI(address);
                }
                return plain(method);
            });
    }

    /**
     * The answer a proxy gives a method the test does not care about: the zero of its return
     * type, and {@code null} for anything else.
     *
     * @param method the method being called
     * @return its answer
     */
    private static Object plain(java.lang.reflect.Method method)
    {
        Class<?> type = method.getReturnType();
        if (!type.isPrimitive() || type == void.class)
        {
            return null;
        }
        if (type == boolean.class)
        {
            return Boolean.FALSE;
        }
        if (type == long.class)
        {
            return Long.valueOf(0);
        }
        return Integer.valueOf(0);
    }

    /** What a stand-in finder does with the arguments of {@code findAllReferences}. */
    @FunctionalInterface
    private interface SearchBehaviour
    {
        void search(Object[] args);
    }
}
