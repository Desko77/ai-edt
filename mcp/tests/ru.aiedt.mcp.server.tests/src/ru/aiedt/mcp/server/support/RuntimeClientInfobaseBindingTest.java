/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/**
 * The runtime-client launch configuration bound to the infobase reference of its saved application,
 * and the explicit authentication mode of that launch.
 * <p>
 * The pinned EDT launch delegate derives the mode from two launch attributes: the stored-access
 * flag first, and the operating-system-access flag next. The first branch reads the project's
 * secured infobase access settings, so this preparation refuses it instead of prompting for,
 * reading or priming secured storage; the second branch is explicit and is applied here through
 * the SDK's own {@code InfobaseAccess} value and command builder. Every binding is strict: a
 * missing, ambiguous or mismatched project, application or infobase reference is a fixed refusal
 * that repeats nothing the caller gave and prepares nothing.
 * </p>
 */
public class RuntimeClientInfobaseBindingTest
{
    /** A project name the fake configurations carry. */
    private static final String PROJECT = "project-one"; //$NON-NLS-1$

    /** An application id the fake configurations carry. */
    private static final String APPLICATION = "app-one"; //$NON-NLS-1$

    /** The value a fake application's connection string reports. */
    private static final String CONNECTION = "File=\"fixture\";"; //$NON-NLS-1$

    /** A value no answer may repeat. */
    private static final String MARKER = "caller-value-marker"; //$NON-NLS-1$

    /**
     * A stored-access launch whose application resolves is bound with its infobase reference and
     * an explicit mode; nothing of the caller comes back.
     */
    @Test
    public void anExplicitInfobaseLaunchIsBoundToTheSavedApplicationsInfobase()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, false),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), infobase(CONNECTION))));

        assertTrue(binding.reason(), binding.bound());
        assertEquals(RuntimeClientInfobaseBinding.Access.INFOBASE, binding.access());
        assertEquals(PROJECT, binding.projectName());
        assertEquals(APPLICATION, binding.applicationId());
        assertTrue(binding.infobase() != null);
    }

    /** The operating-system branch is explicit too: the delegate defaults it on. */
    @Test
    public void anOperatingSystemLaunchCarriesTheOperatingSystemMode()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), infobase(CONNECTION))));

        assertTrue(binding.reason(), binding.bound());
        assertEquals(RuntimeClientInfobaseBinding.Access.OPERATING_SYSTEM, binding.access());
    }

    /**
     * The stored-access branch puts the effective mode behind the secured settings, so this
     * preparation refuses it rather than reading or priming them.
     */
    @Test
    public void theStoredAccessModeIsRefusedWithoutSecuredStorage()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, true, false),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), infobase(CONNECTION))));

        assertFalse(binding.reason(), binding.bound());
        assertEquals(RuntimeClientInfobaseBinding.Refusal.STORED_ACCESS_MODE_UNPROVEN,
            binding.refusal());
        assertNull(binding.infobase());
        assertTrue(binding.reason(), binding.reason().contains("secured")); //$NON-NLS-1$
    }

    /** A configuration that names no project is refused before the application is looked up. */
    @Test
    public void aConfigurationWithoutAProjectIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration("", APPLICATION, false, null), //$NON-NLS-1$
            project(PROJECT), manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.PROJECT_MISSING, binding.refusal());
        assertNull(binding.infobase());
    }

    /** The project of the configuration has to be open to resolve its applications. */
    @Test
    public void aProjectThatIsNotOpenIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            null, manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.PROJECT_NOT_OPEN, binding.refusal());
    }

    /** A project passed for another configuration is a mismatch, not a fallback. */
    @Test
    public void aProjectThatDiffersFromTheConfigurationsProjectIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project("project-other"), manager()); //$NON-NLS-1$

        assertEquals(RuntimeClientInfobaseBinding.Refusal.PROJECT_MISMATCH, binding.refusal());
    }

    /** A configuration that names no application cannot be bound. */
    @Test
    public void aConfigurationWithoutAnApplicationIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, "", false, null), //$NON-NLS-1$
            project(PROJECT), manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_MISSING, binding.refusal());
    }

    /** Without the application manager nothing can be looked up. */
    @Test
    public void anUnavailableApplicationManagerIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), null);

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_MANAGER_UNAVAILABLE,
            binding.refusal());
    }

    /** A saved application that is not there is a refusal, never a default application. */
    @Test
    public void aMissingSavedApplicationIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application("app-other", project(PROJECT), //$NON-NLS-1$
                infobase(CONNECTION))));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_NOT_FOUND, binding.refusal());
    }

    /** Two saved applications answering one id leave the binding ambiguous. */
    @Test
    public void twoSavedApplicationsWithTheIdAreRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(
                application(APPLICATION, project(PROJECT), infobase(CONNECTION)),
                application(APPLICATION, project(PROJECT), infobase(CONNECTION))));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_AMBIGUOUS,
            binding.refusal());
    }

    /** The saved application has to be an infobase application to carry an infobase reference. */
    @Test
    public void anApplicationThatIsNotAnInfobaseIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(plainApplication(APPLICATION, project(PROJECT))));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_NOT_INFOBASE,
            binding.refusal());
    }

    /** A saved application of another project is a mismatch. */
    @Test
    public void anApplicationOfAnotherProjectIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project("project-other"), //$NON-NLS-1$
                infobase(CONNECTION))));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_MISMATCH,
            binding.refusal());
    }

    /** An infobase application without its infobase reference cannot be bound. */
    @Test
    public void anApplicationWithoutAnInfobaseIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), null)));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.INFOBASE_MISSING, binding.refusal());
    }

    /** A reference without a usable connection string cannot be handed to the SDK. */
    @Test
    public void anInfobaseWithoutAConnectionStringIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), infobase(null))));

        assertEquals(RuntimeClientInfobaseBinding.Refusal.INFOBASE_UNBOUND, binding.refusal());
    }

    /** An empty connection string is no binding either. */
    @Test
    public void anEmptyConnectionStringIsRefused()
    {
        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT), infobase("")))); //$NON-NLS-1$

        assertEquals(RuntimeClientInfobaseBinding.Refusal.INFOBASE_UNBOUND, binding.refusal());
    }

    /** A configuration of another launch type is not the selected runtime client. */
    @Test
    public void aConfigurationOfAnotherLaunchTypeIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration configuration =
            fakes.add("m-other", "other", "com.example.OtherLaunchType"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        configuration.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, PROJECT);
        configuration.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, APPLICATION);

        RuntimeClientInfobaseBinding.Binding binding = bind(configuration.asLaunchConfiguration(),
            project(PROJECT), manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.CONFIGURATION_NOT_RUNTIME_CLIENT,
            binding.refusal());
    }

    /** An unreadable configuration is refused; its failure text is not repeated. */
    @Test
    public void anUnreadableConfigurationIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration configuration =
            fakes.add("m-unreadable", "unreadable", LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID); //$NON-NLS-1$ //$NON-NLS-2$
        configuration.attributeFailure = MARKER;

        RuntimeClientInfobaseBinding.Binding binding = bind(configuration.asLaunchConfiguration(),
            project(PROJECT), manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.CONFIGURATION_UNREADABLE,
            binding.refusal());
        assertFalse(binding.reason(), binding.reason().contains(MARKER));
    }

    /** An application manager that fails is a refusal, not an empty binding. */
    @Test
    public void anUnreadableApplicationSetIsRefused()
    {
        FailingApplications applications = new FailingApplications();

        RuntimeClientInfobaseBinding.Binding binding = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), applications.manager());

        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_UNREADABLE,
            binding.refusal());
        assertFalse(binding.reason(), binding.reason().contains(MARKER));
    }

    /** No refusal repeats a project name, an application id or a connection string. */
    @Test
    public void refusalsRepeatNothingTheCallerGave()
    {
        RuntimeClientInfobaseBinding.Binding missingApplication = bind(
            configuration(PROJECT, MARKER, false, null), project(PROJECT), manager());
        assertEquals(RuntimeClientInfobaseBinding.Refusal.APPLICATION_NOT_FOUND,
            missingApplication.refusal());
        assertFalse(missingApplication.reason(), missingApplication.reason().contains(MARKER));

        RuntimeClientInfobaseBinding.Binding missingProject = bind(
            configuration(MARKER, APPLICATION, false, null), null, manager());
        assertEquals(RuntimeClientInfobaseBinding.Refusal.PROJECT_NOT_OPEN,
            missingProject.refusal());
        assertFalse(missingProject.reason(), missingProject.reason().contains(MARKER));

        RuntimeClientInfobaseBinding.Binding unbound = bind(configuration(PROJECT, APPLICATION, false, null),
            project(PROJECT), manager(application(APPLICATION, project(PROJECT),
                infobase(" ")))); //$NON-NLS-1$
        assertEquals(RuntimeClientInfobaseBinding.Refusal.INFOBASE_UNBOUND, unbound.refusal());
        assertFalse(unbound.reason(), unbound.reason().contains(PROJECT));
        assertFalse(unbound.reason(), unbound.reason().contains(APPLICATION));
    }

    /** The binding call under test. */
    private static RuntimeClientInfobaseBinding.Binding bind(ILaunchConfiguration configuration,
        IProject project, IApplicationManager applications)
    {
        return RuntimeClientInfobaseBinding.bind(configuration, project, applications);
    }

    /** A runtime-client configuration with the given attributes. */
    private static ILaunchConfiguration configuration(String projectName, String applicationId,
        boolean usesStoredAccess, Boolean osAccess)
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration configuration = fakes.add("m-1", "cfg", //$NON-NLS-1$ //$NON-NLS-2$
            LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID);
        configuration.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, projectName);
        configuration.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, applicationId);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS,
            Boolean.valueOf(usesStoredAccess));
        if (osAccess != null)
        {
            configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS, osAccess);
        }
        return configuration.asLaunchConfiguration();
    }

    /** A project with a name. */
    private static IProject project(String name)
    {
        return (IProject)Proxy.newProxyInstance(RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {IProject.class}, (proxy, method, args) ->
                "getName".equals(method.getName()) ? name : defaultValue(method.getReturnType())); //$NON-NLS-1$
    }

    /** An infobase reference whose connection string is the given text; {@code null} for none. */
    private static InfobaseReference infobase(String connection)
    {
        return (InfobaseReference)Proxy.newProxyInstance(
            RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {InfobaseReference.class}, (proxy, method, args) ->
                "getConnectionString".equals(method.getName()) //$NON-NLS-1$
                    ? connection == null ? null : connectionString(connection)
                    : defaultValue(method.getReturnType()));
    }

    /** A connection string that yields the given text. */
    private static IConnectionString connectionString(String connection)
    {
        return (IConnectionString)Proxy.newProxyInstance(
            RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {IConnectionString.class}, (proxy, method, args) ->
            {
                switch (method.getName())
                {
                case "asConnectionString": //$NON-NLS-1$
                    return connection;
                case "asCommandOption": //$NON-NLS-1$
                    return connection;
                case "getCommandParameter": //$NON-NLS-1$
                    return "-IBConnectionString"; //$NON-NLS-1$
                default:
                    return defaultValue(method.getReturnType());
                }
            });
    }

    /** An infobase application of the given id, project and infobase reference. */
    private static IApplication application(String id, IProject project, InfobaseReference infobase)
    {
        return (IApplication)Proxy.newProxyInstance(
            RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {IInfobaseApplication.class}, (proxy, method, args) ->
            {
                switch (method.getName())
                {
                case "getId": //$NON-NLS-1$
                    return id;
                case "getName": //$NON-NLS-1$
                    return id;
                case "getProject": //$NON-NLS-1$
                    return project;
                case "getInfobase": //$NON-NLS-1$
                    return infobase;
                default:
                    return defaultValue(method.getReturnType());
                }
            });
    }

    /** An application that is not an infobase application. */
    private static IApplication plainApplication(String id, IProject project)
    {
        return (IApplication)Proxy.newProxyInstance(
            RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {IApplication.class}, (proxy, method, args) ->
            {
                switch (method.getName())
                {
                case "getId": //$NON-NLS-1$
                    return id;
                case "getName": //$NON-NLS-1$
                    return id;
                case "getProject": //$NON-NLS-1$
                    return project;
                default:
                    return defaultValue(method.getReturnType());
                }
            });
    }

    /** An application manager over the given applications. */
    private static IApplicationManager manager(IApplication... applications)
    {
        List<IApplication> all = List.of(applications);
        return (IApplicationManager)Proxy.newProxyInstance(
            RuntimeClientInfobaseBindingTest.class.getClassLoader(),
            new Class<?>[] {IApplicationManager.class}, (proxy, method, args) ->
            {
                switch (method.getName())
                {
                case "getApplications": //$NON-NLS-1$
                    return new ArrayList<>(all);
                case "getApplication": //$NON-NLS-1$
                    return Optional.empty();
                case "getDefaultApplication": //$NON-NLS-1$
                    return Optional.empty();
                case "getDefaultProject": //$NON-NLS-1$
                    return Optional.empty();
                case "getDefaultUrlAccess": //$NON-NLS-1$
                    return Optional.empty();
                case "getApplicationTypes": //$NON-NLS-1$
                case "getApplicationArtifacts": //$NON-NLS-1$
                case "getUrlAccesses": //$NON-NLS-1$
                    return List.of();
                case "suggestNewApplicationName": //$NON-NLS-1$
                    return ""; //$NON-NLS-1$
                default:
                    return defaultValue(method.getReturnType());
                }
            });
    }

    /** An application manager that fails with a text no answer may repeat. */
    private static final class FailingApplications
    {
        IApplicationManager manager()
        {
            return (IApplicationManager)Proxy.newProxyInstance(
                RuntimeClientInfobaseBindingTest.class.getClassLoader(),
                new Class<?>[] {IApplicationManager.class}, (proxy, method, args) ->
                {
                    if ("getApplications".equals(method.getName())) //$NON-NLS-1$
                    {
                        throw new ApplicationException(MARKER);
                    }
                    return defaultValue(method.getReturnType());
                });
        }
    }

    /** The value a proxy returns for a method the fake does not care about. */
    private static Object defaultValue(Class<?> type)
    {
        if (type.isArray())
        {
            return Array.newInstance(type.getComponentType(), 0);
        }
        if (type == boolean.class)
        {
            return Boolean.FALSE;
        }
        if (type == int.class)
        {
            return Integer.valueOf(0);
        }
        if (type == long.class)
        {
            return Long.valueOf(0L);
        }
        if (type == short.class)
        {
            return Short.valueOf((short)0);
        }
        if (type == byte.class)
        {
            return Byte.valueOf((byte)0);
        }
        if (type == double.class)
        {
            return Double.valueOf(0);
        }
        if (type == float.class)
        {
            return Float.valueOf(0);
        }
        if (type == char.class)
        {
            return Character.valueOf('\0');
        }
        return null;
    }
}


