/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;

/**
 * The refusals a rename builds before it previews or writes: a support-locked target keeps its
 * structural supportLock tag, an editing-forbidden reference refuses an older child kind before
 * the preview/apply branch, and a refactoring-service failure is not called an unsupported type.
 */
public class ARenameRefusalNamesTheSupportLockAndServiceFailureTest
{
    private Configuration configuration;

    private Document order;

    private DocumentAttribute amount;

    /**
     * Builds an in-memory configuration with a top-level document and one older child kind.
     */
    @Before
    public void buildModel()
    {
        configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setName("TestConfiguration"); //$NON-NLS-1$

        order = MdClassFactory.eINSTANCE.createDocument();
        order.setName("Order"); //$NON-NLS-1$
        configuration.getDocuments().add(order);

        amount = MdClassFactory.eINSTANCE.createDocumentAttribute();
        amount.setName("Amount"); //$NON-NLS-1$
        order.getAttributes().add(amount);
    }

    /**
     * A target on vendor support is refused before anything is built, for the top-level object and
     * for the older child kind, and the refusal keeps the supportLock line other write paths carry.
     */
    @Test
    public void aSupportLockedTargetIsRefusedWithTheStructuralSupportLockTag()
    {
        ModelEditabilityGuard.useProbeForTest((project, judged) -> {
            ModelEditabilityGuard.Editability answer = new ModelEditabilityGuard.Editability();
            answer.answered = true;
            answer.canEdit = false;
            answer.userMode = "ChangesNotAllowed"; //$NON-NLS-1$
            answer.route = "test"; //$NON-NLS-1$
            return answer;
        });
        try
        {
            String refusal = MetadataObjectRenamer.targetRefusal(null, configuration, order,
                "Document.Order", "Renamed"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull(refusal);
            assertTrue(refusal, refusal.contains("is on vendor support and changes to it are not allowed")); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("Nothing was changed.")); //$NON-NLS-1$
            Map<String, Object> fields = ModelEditabilityGuard.parseSupportLockLine(refusal);
            assertNotNull("the refusal carries the structural supportLock line", fields); //$NON-NLS-1$
            assertEquals(ModelEditabilityGuard.fqnOf(order), fields.get("object")); //$NON-NLS-1$
            assertEquals("ChangesNotAllowed", fields.get("userSupportMode")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("false", fields.get("canEdit")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(ModelEditabilityGuard.NAME, fields.get("guard")); //$NON-NLS-1$
            assertTrue(String.valueOf(fields.get("hint")), //$NON-NLS-1$
                String.valueOf(fields.get("hint")).contains("configuration extension")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("Order", order.getName()); //$NON-NLS-1$ //$NON-NLS-2$

            String childRefusal = MetadataObjectRenamer.targetRefusal(null, configuration, amount,
                "Document.Order.Attribute.Amount", "Renamed"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull("an older child kind is refused too", childRefusal); //$NON-NLS-1$
            Map<String, Object> childFields = ModelEditabilityGuard.parseSupportLockLine(childRefusal);
            assertNotNull("the child refusal carries the tag too", childFields); //$NON-NLS-1$
            assertEquals(ModelEditabilityGuard.fqnOf(amount), childFields.get("object")); //$NON-NLS-1$
            assertEquals("ChangesNotAllowed", childFields.get("userSupportMode")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("Amount", amount.getName()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            ModelEditabilityGuard.useProbeForTest(null);
        }
    }

    /**
     * An EditingForbiddenProblem in the status of a refactoring is refused through the helper that
     * runs before the preview/apply branch, for an older child kind, and is not also listed as an
     * unresolved reference. A repeated report names the object once.
     */
    @Test
    public void anEditingForbiddenProblemRefusesAnOlderKindBeforePreviewOrApply()
    {
        IBmObject stub = namedBmObject("Document.Order.Attribute.Amount"); //$NON-NLS-1$ //$NON-NLS-2$
        RefactoringStatus status = new RefactoringStatus();
        status.addProblem(new EditingForbiddenProblem(stub));
        status.addProblem(new EditingForbiddenProblem(stub));
        IRefactoring refactoring = refactoringReturning(status);

        String refusal = MetadataObjectRenamer.forbiddenEditRefusal(
            "Document.Order.Attribute.Amount", List.of(refactoring)); //$NON-NLS-1$
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("Rename refused: changing 'Document.Order.Attribute.Amount'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Document.Order.Attribute.Amount")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith("Nothing was changed.")); //$NON-NLS-1$

        List<String> forbidden = MetadataObjectRenamer.editingForbiddenObjects(List.of(refactoring));
        assertEquals("the same forbidden object is named once", 1, forbidden.size()); //$NON-NLS-1$
        assertEquals("Document.Order.Attribute.Amount", forbidden.get(0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a forbidden edit is not an unresolved reference", //$NON-NLS-1$
            MetadataObjectRenamer.collectUnresolvedReferences(List.of(refactoring)).isEmpty());
    }

    /**
     * A problem line names a nested metadata object by its full owner-and-child address, so two
     * children of one owner do not read as the same object.
     */
    @Test
    public void aProblemLineNamesANestedObjectByItsFullAddress()
    {
        assertEquals("Document.Order", MetadataObjectRenamer.objectFqn(order)); //$NON-NLS-1$
        assertEquals("Document.Order.Attribute.Amount", //$NON-NLS-1$
            MetadataObjectRenamer.objectFqn(amount));
    }

    /**
     * A refactoring service that fails for any reason other than a missing API is a service
     * failure with the real reason; only a LinkageError is reported as an unsupported child type.
     */
    @Test
    public void aServiceFailureIsDistinguishedFromAnUnsupportedChildType()
    {
        String failed = MetadataObjectRenamer.refactoringBuildRefusal("Form", //$NON-NLS-1$
            "Document.Order.Form.OrderForm", new IllegalStateException("the model is busy")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(failed, failed.contains("EDT refactoring service failed to build the rename")); //$NON-NLS-1$
        assertTrue(failed, failed.contains("the model is busy")); //$NON-NLS-1$
        assertTrue(failed, failed.endsWith("Nothing was changed.")); //$NON-NLS-1$
        assertFalse(failed, failed.contains("Unsupported")); //$NON-NLS-1$

        String wrapped = MetadataObjectRenamer.refactoringBuildRefusal("Form", //$NON-NLS-1$
            "Document.Order.Form.OrderForm", //$NON-NLS-1$
            new InvocationTargetException(new IllegalStateException("the model is busy"))); //$NON-NLS-1$
        assertTrue("the reason behind a wrapper is kept: " + wrapped, //$NON-NLS-1$
            wrapped.contains("EDT refactoring service failed to build the rename")); //$NON-NLS-1$
        assertTrue("the cause message is named: " + wrapped, //$NON-NLS-1$
            wrapped.contains("IllegalStateException: the model is busy")); //$NON-NLS-1$
        assertFalse(wrapped, wrapped.contains("Unsupported")); //$NON-NLS-1$

        String unavailable = MetadataObjectRenamer.refactoringBuildRefusal("Form", //$NON-NLS-1$
            "Document.Order.Form.OrderForm", //$NON-NLS-1$
            new NoSuchMethodError("createMdObjectRenameRefactoring")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.startsWith("Unsupported rename for Form")); //$NON-NLS-1$
        assertTrue(unavailable,
            unavailable.contains("did not provide a rename refactoring for this child type")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.contains("createMdObjectRenameRefactoring")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.contains("Nothing was changed.")); //$NON-NLS-1$
    }

    /**
     * An editing-forbidden refusal returned by the real rename execution path, with confirm=true,
     * never reaches perform: the stub counts calls, so a refusal moved after the preview/apply
     * branch would show up here as one call and an executed answer instead of this refusal.
     */
    @Test
    public void aForbiddenEditRefusalReturnsBeforePerformIsCalled() throws Exception
    {
        final String projectName = "AiEdtMetaFollowupRenameFixture"; //$NON-NLS-1$
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(projectName);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
        project.create(workspace.newProjectDescription(projectName), new NullProgressMonitor());
        project.open(new NullProgressMonitor());

        AtomicInteger performCalls = new AtomicInteger();
        RefactoringStatus status = new RefactoringStatus();
        status.addProblem(new EditingForbiddenProblem(namedBmObject("Document.Order.Attribute.Amount"))); //$NON-NLS-1$
        IRefactoring refactoring = refactoringReturning(status, performCalls);

        IConfigurationProvider configProvider = (IConfigurationProvider)Proxy.newProxyInstance(
            IConfigurationProvider.class.getClassLoader(),
            new Class<?>[] {IConfigurationProvider.class}, (proxy, method, args) -> {
                if ("getConfiguration".equals(method.getName()) && args != null && args.length == 1 //$NON-NLS-1$
                    && args[0] == project)
                {
                    return configuration;
                }
                return objectMethod(proxy, method, args, "synthetic configuration provider"); //$NON-NLS-1$
            });
        IMdRefactoringService refactoringService = (IMdRefactoringService)Proxy.newProxyInstance(
            IMdRefactoringService.class.getClassLoader(),
            new Class<?>[] {IMdRefactoringService.class}, (proxy, method, args) -> {
                if ("createMdObjectRenameRefactoring".equals(method.getName())) //$NON-NLS-1$
                {
                    return List.of(refactoring);
                }
                return objectMethod(proxy, method, args, "synthetic rename refactoring service"); //$NON-NLS-1$
            });

        BundleContext context = FrameworkUtil.getBundle(getClass()).getBundleContext();
        Activator activator = Activator.getDefault();
        Field configTrackerField = Activator.class.getDeclaredField("configurationProviderTracker"); //$NON-NLS-1$
        configTrackerField.setAccessible(true);
        Field serviceTrackerField = Activator.class.getDeclaredField("mdRefactoringServiceTracker"); //$NON-NLS-1$
        serviceTrackerField.setAccessible(true);
        Object previousConfigTracker = configTrackerField.get(activator);
        Object previousServiceTracker = serviceTrackerField.get(activator);
        ServiceTracker<IConfigurationProvider, IConfigurationProvider> configTracker =
            new ServiceTracker<IConfigurationProvider, IConfigurationProvider>(
                context, IConfigurationProvider.class, null)
            {
                @Override
                public IConfigurationProvider getService()
                {
                    return configProvider;
                }
            };
        ServiceTracker<IMdRefactoringService, IMdRefactoringService> serviceTracker =
            new ServiceTracker<IMdRefactoringService, IMdRefactoringService>(
                context, IMdRefactoringService.class, null)
            {
                @Override
                public IMdRefactoringService getService()
                {
                    return refactoringService;
                }
            };
        configTrackerField.set(activator, configTracker);
        serviceTrackerField.set(activator, serviceTracker);
        ModelEditabilityGuard.useProbeForTest((p, judged) -> {
            ModelEditabilityGuard.Editability answer = new ModelEditabilityGuard.Editability();
            answer.answered = true;
            answer.canEdit = true;
            answer.userMode = "ChangesAllowed"; //$NON-NLS-1$
            return answer;
        });
        try
        {
            assertSame("the synthetic configuration provider must be the one the activator returns", //$NON-NLS-1$
                configProvider, Activator.getDefault().getConfigurationProvider());
            assertSame("the synthetic refactoring service must be the one the activator returns", //$NON-NLS-1$
                refactoringService, Activator.getDefault().getMdRefactoringService());

            Method executeInternal = MetadataObjectRenamer.class.getDeclaredMethod("executeInternal", //$NON-NLS-1$
                String.class, String.class, String.class, boolean.class, Set.class, int.class);
            executeInternal.setAccessible(true);
            String result;
            try
            {
                result = (String)executeInternal.invoke(new MetadataObjectRenamer(), projectName,
                    "Document.Order", "Renamed", Boolean.TRUE, Set.of(), Integer.valueOf(20)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (InvocationTargetException failure)
            {
                Throwable cause = failure.getCause();
                if (cause instanceof Error error)
                {
                    throw error;
                }
                if (cause instanceof Exception exception)
                {
                    throw exception;
                }
                throw failure;
            }

            assertTrue("the answer must be the forbidden-edit refusal, got: " + result, //$NON-NLS-1$
                result.startsWith("Error: Rename refused: changing 'Document.Order'")); //$NON-NLS-1$
            assertTrue(result, result.contains("Document.Order.Attribute.Amount")); //$NON-NLS-1$
            assertTrue(result, result.endsWith("Nothing was changed.")); //$NON-NLS-1$
            assertEquals("perform must not run when the refusal is returned before preview/apply", //$NON-NLS-1$
                0, performCalls.get());
        }
        finally
        {
            ModelEditabilityGuard.useProbeForTest(null);
            configTrackerField.set(activator, previousConfigTracker);
            serviceTrackerField.set(activator, previousServiceTracker);
            if (project.exists())
            {
                project.delete(true, true, new NullProgressMonitor());
            }
        }
    }

    /**
     * A named BM object stub whose FQN is the address the problem line should show.
     *
     * @param fqn the BM FQN the stub reports
     * @return the stub
     */
    private static IBmObject namedBmObject(String fqn)
    {
        return (IBmObject)Proxy.newProxyInstance(IBmObject.class.getClassLoader(),
            new Class<?>[] {IBmObject.class}, (proxy, method, args) -> {
                if ("bmGetFqn".equals(method.getName())) //$NON-NLS-1$
                {
                    return fqn;
                }
                if ("bmGetTopObject".equals(method.getName())) //$NON-NLS-1$
                {
                    return proxy;
                }
                if ("bmGetId".equals(method.getName())) //$NON-NLS-1$
                {
                    return Long.valueOf(42L);
                }
                if ("bmGetEngine".equals(method.getName())) //$NON-NLS-1$
                {
                    // EditingForbiddenProblem resolves its object through the engine by the object
                    // id, so the stub engine answers the same object.
                    return Proxy.newProxyInstance(IBmEngine.class.getClassLoader(),
                        new Class<?>[] {IBmEngine.class}, (engine, engineMethod, engineArgs) -> {
                            if ("getObjectById".equals(engineMethod.getName())) //$NON-NLS-1$
                            {
                                return proxy;
                            }
                            if ("toString".equals(engineMethod.getName())) //$NON-NLS-1$
                            {
                                return "stub engine"; //$NON-NLS-1$
                            }
                            return defaultValue(engineMethod.getReturnType());
                        });
                }
                if ("toString".equals(method.getName())) //$NON-NLS-1$
                {
                    return fqn;
                }
                if ("hashCode".equals(method.getName())) //$NON-NLS-1$
                {
                    return System.identityHashCode(proxy);
                }
                if ("equals".equals(method.getName())) //$NON-NLS-1$
                {
                    return proxy == args[0];
                }
                return defaultValue(method.getReturnType());
            });
    }

    /**
     * A refactoring stub with the given status and no items; its perform must never run.
     *
     * @param status the status the stub reports
     * @return the stub
     */
    private static IRefactoring refactoringReturning(RefactoringStatus status)
    {
        AtomicInteger performCalls = new AtomicInteger();
        IRefactoring refactoring = refactoringReturning(status, performCalls);
        return new IRefactoring()
        {
            @Override
            public String getTitle()
            {
                return refactoring.getTitle();
            }

            @Override
            public RefactoringStatus getStatus()
            {
                return refactoring.getStatus();
            }

            @Override
            public Collection<IRefactoringItem> getItems()
            {
                return refactoring.getItems();
            }

            @Override
            public void perform()
            {
                throw new AssertionError("a refused rename must not perform a refactoring"); //$NON-NLS-1$
            }
        };
    }

    /**
     * A refactoring stub with the given status and no items; its perform call is counted.
     *
     * @param status the status the stub reports
     * @param performCalls counter incremented when perform is called
     * @return the stub
     */
    private static IRefactoring refactoringReturning(RefactoringStatus status,
        AtomicInteger performCalls)
    {
        return new IRefactoring()
        {
            @Override
            public String getTitle()
            {
                return "Rename"; //$NON-NLS-1$
            }

            @Override
            public RefactoringStatus getStatus()
            {
                return status;
            }

            @Override
            public Collection<IRefactoringItem> getItems()
            {
                return List.of();
            }

            @Override
            public void perform()
            {
                performCalls.incrementAndGet();
            }
        };
    }

    /**
     * What a proxy answers for the Object methods, or the default for any other unhandled method.
     *
     * @param proxy the proxy
     * @param method the invoked method
     * @param args the arguments
     * @param description what the proxy calls itself
     * @return the answer
     */
    private static Object objectMethod(Object proxy, Method method, Object[] args, String description)
    {
        if ("hashCode".equals(method.getName())) //$NON-NLS-1$
        {
            return Integer.valueOf(System.identityHashCode(proxy));
        }
        if ("equals".equals(method.getName())) //$NON-NLS-1$
        {
            return Boolean.valueOf(proxy == (args == null || args.length == 0 ? null : args[0]));
        }
        if ("toString".equals(method.getName())) //$NON-NLS-1$
        {
            return description;
        }
        return defaultValue(method.getReturnType());
    }

    /**
     * The zero or null answer for a proxy method return type.
     *
     * @param type the method return type
     * @return the default value
     */
    private static Object defaultValue(Class<?> type)
    {
        if (!type.isPrimitive())
        {
            return null;
        }
        if (type == boolean.class)
        {
            return Boolean.FALSE;
        }
        if (type == char.class)
        {
            return Character.valueOf('\0');
        }
        if (type == long.class)
        {
            return Long.valueOf(0L);
        }
        if (type == float.class)
        {
            return Float.valueOf(0f);
        }
        if (type == double.class)
        {
            return Double.valueOf(0d);
        }
        return Integer.valueOf(0);
    }
}
