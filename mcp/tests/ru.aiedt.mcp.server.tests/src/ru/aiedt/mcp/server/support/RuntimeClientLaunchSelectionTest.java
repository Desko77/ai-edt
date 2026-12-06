/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;

import org.eclipse.debug.core.ILaunchManager;
import org.junit.Test;

/**
 * The one runtime-client launch configuration the named-profile launch starts the manager from.
 * <p>
 * The name has to name exactly one configuration of the runtime-client type, and that
 * configuration has to carry a project, an application and the stored infobase access the design
 * relies on. Nothing here starts a launch or writes a configuration: every outcome is a selection
 * or a fixed refusal, and the refusal is the only thing a caller reads.
 * </p>
 */
public class RuntimeClientLaunchSelectionTest
{
    /** The configuration the tests name. */
    private static final String NAME = "Demo runtime"; //$NON-NLS-1$

    /** The project the selected configuration starts in. */
    private static final String PROJECT = "project-one"; //$NON-NLS-1$

    /** The application it starts. */
    private static final String APPLICATION = "app-one"; //$NON-NLS-1$

    /**
     * A runtime-client configuration of the project and application the tests use.
     *
     * @param fakes the configurations
     * @param memento its address
     * @param name its display name
     * @return the stored configuration
     */
    private static FakeLaunchConfigurations.Configuration runtime(FakeLaunchConfigurations fakes,
        String memento, String name)
    {
        return fakes.add(memento, name, PROJECT, APPLICATION);
    }

    /**
     * A call that names the configuration, with no request project.
     *
     * @param fakes the configurations
     * @param name the name under the launch-configuration argument
     * @return the selection
     */
    private static RuntimeClientLaunchSelection.Selection select(FakeLaunchConfigurations fakes,
        String name)
    {
        return RuntimeClientLaunchSelection.select(fakes.manager(), name, null);
    }

    /**
     * One exact name selects the configuration that carries it.
     */
    @Test
    public void oneExactNameSelectsItsRuntimeClient()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-one", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertTrue(selection.reason(), selection.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.NONE, selection.refusal());
        assertNull(selection.reason());
        assertNotNull(selection.configuration());
        assertEquals(NAME, selection.configuration().getName());
        assertEquals(PROJECT, selection.projectName());
        assertEquals(APPLICATION, selection.applicationId());
    }

    /**
     * No configuration with the name is a different answer from a listing failure, and the
     * selection does not fall back to a configuration with a similar name.
     */
    @Test
    public void aNameWithoutAConfigurationIsNotFound()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        runtime(fakes, "m-copy", NAME + " copy"); //$NON-NLS-1$ //$NON-NLS-2$
        runtime(fakes, "m-case", NAME.toLowerCase(java.util.Locale.ROOT)); //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertFalse(selection.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.NOT_FOUND, selection.refusal());
        assertNull(selection.configuration());
        assertTrue(selection.reason(), selection.reason().contains("exactly the name")); //$NON-NLS-1$
        assertTrue(selection.reason(), selection.reason().contains("Nothing was started")); //$NON-NLS-1$
    }

    /**
     * Two runtime-client configurations that share the name refuse rather than pick the first.
     */
    @Test
    public void twoRuntimeClientsWithOneNameAreRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        runtime(fakes, "m-first", NAME); //$NON-NLS-1$
        runtime(fakes, "m-second", NAME); //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertFalse(selection.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.DUPLICATE, selection.refusal());
        assertNull(selection.configuration());
        assertTrue(selection.reason(), selection.reason().contains("unique")); //$NON-NLS-1$
    }

    /**
     * A configuration of another launch type that carries the name does not answer it, and it
     * does not make a unique runtime client look duplicated.
     */
    @Test
    public void aConfigurationOfAnotherTypeDoesNotAnswerTheName()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration attach = fakes.add("m-attach", NAME, //$NON-NLS-1$
            LaunchConfigAccess.TYPE_REMOTE_RUNTIME);
        attach.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, PROJECT);
        attach.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, APPLICATION);

        RuntimeClientLaunchSelection.Selection alone = select(fakes, NAME);
        assertFalse(alone.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.NOT_FOUND, alone.refusal());

        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-runtime", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);
        RuntimeClientLaunchSelection.Selection together = select(fakes, NAME);
        assertTrue(together.reason(), together.selected());
        assertEquals(PROJECT, together.projectName());
    }

    /**
     * The project, the application and the stored access are required on the matched
     * configuration, and each missing one is named.
     */
    @Test
    public void theBindingIsReadExplicitly()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-one", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);
        RuntimeClientLaunchSelection.Selection noProject = select(fakes, NAME);
        assertFalse(noProject.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.PROJECT_MISSING, noProject.refusal());

        stored.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, PROJECT);
        stored.stored.remove(LaunchConfigAccess.ATTR_APPLICATION_ID);
        RuntimeClientLaunchSelection.Selection noApplication = select(fakes, NAME);
        assertFalse(noApplication.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.APPLICATION_MISSING,
            noApplication.refusal());

        stored.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, APPLICATION);
        stored.stored.remove(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS);
        RuntimeClientLaunchSelection.Selection noStoredAccess = select(fakes, NAME);
        assertFalse(noStoredAccess.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.STORED_ACCESS_NOT_SET,
            noStoredAccess.refusal());
        assertTrue(noStoredAccess.reason(),
            noStoredAccess.reason().contains("stored in the project")); //$NON-NLS-1$

        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);
        assertTrue(select(fakes, NAME).selected());
    }

    /**
     * A listing failure is its own answer: it does not read as zero configurations, and the
     * exception text is not forwarded.
     */
    @Test
    public void aListingFailureIsNotAnEmptyResult()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        runtime(fakes, "m-one", NAME); //$NON-NLS-1$
        fakes.listFailure = "SYNTHETIC-LIST-FAILURE-73"; //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertFalse(selection.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.LISTING_FAILED, selection.refusal());
        assertFalse(selection.reason(), selection.reason().contains("73")); //$NON-NLS-1$
        assertFalse(selection.reason(), selection.reason().contains("could not be read")); //$NON-NLS-1$
    }

    /**
     * Without a launch manager, or without the runtime-client type, the name cannot be matched:
     * both are answers of their own and neither is an empty workspace.
     */
    @Test
    public void anUnavailableLaunchManagerIsNotAnEmptyResult()
    {
        RuntimeClientLaunchSelection.Selection noManager =
            RuntimeClientLaunchSelection.select(null, NAME, null);
        assertFalse(noManager.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.MANAGER_UNAVAILABLE, noManager.refusal());

        ILaunchManager noType = (ILaunchManager)Proxy.newProxyInstance(
            FakeLaunchConfigurations.class.getClassLoader(),
            new Class<?>[] { ILaunchManager.class }, (proxy, method, args) -> {
                if ("getLaunchConfigurationType".equals(method.getName())) //$NON-NLS-1$
                {
                    return null;
                }
                return FakeLaunchConfigurations.defaultValue(method.getReturnType());
            });
        RuntimeClientLaunchSelection.Selection noRuntimeType =
            RuntimeClientLaunchSelection.select(noType, NAME, null);
        assertFalse(noRuntimeType.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.TYPE_UNAVAILABLE,
            noRuntimeType.refusal());
    }

    /**
     * A configuration whose attributes cannot be read is not reported as one that names no
     * project, and the read failure is not quoted.
     */
    @Test
    public void anUnreadableConfigurationIsNotAMissingProject()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-broken", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);
        stored.attributeFailure = "SYNTHETIC-ATTRIBUTE-FAILURE-17"; //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertFalse(selection.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.UNREADABLE, selection.refusal());
        assertFalse(selection.reason(), selection.reason().contains("17")); //$NON-NLS-1$
        assertFalse("a read failure is not a missing project", //$NON-NLS-1$
            selection.reason().contains("names no project")); //$NON-NLS-1$
    }

    /**
     * A request project is accepted only when it is exactly the project of the matched
     * configuration.
     */
    @Test
    public void theRequestedProjectMustMatchExactly()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-one", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);

        RuntimeClientLaunchSelection.Selection other = RuntimeClientLaunchSelection.select(
            fakes.manager(), NAME, "project-two"); //$NON-NLS-1$
        assertFalse(other.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.PROJECT_MISMATCH, other.refusal());
        assertTrue(other.reason(), other.reason().contains("projectName")); //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection same = RuntimeClientLaunchSelection.select(
            fakes.manager(), NAME, PROJECT);
        assertTrue(same.selected());

        RuntimeClientLaunchSelection.Selection empty = RuntimeClientLaunchSelection.select(
            fakes.manager(), NAME, ""); //$NON-NLS-1$
        assertTrue(empty.selected());
    }

    /**
     * A blank name is refused before the launch manager is asked anything.
     */
    @Test
    public void aBlankNameIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        runtime(fakes, "m-one", NAME); //$NON-NLS-1$

        RuntimeClientLaunchSelection.Selection noName = RuntimeClientLaunchSelection.select(
            fakes.manager(), null, null);
        assertFalse(noName.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.NAME_EMPTY, noName.refusal());

        RuntimeClientLaunchSelection.Selection blank = RuntimeClientLaunchSelection.select(
            fakes.manager(), "  ", null); //$NON-NLS-1$
        assertFalse(blank.selected());
        assertEquals(RuntimeClientLaunchSelection.Refusal.NAME_EMPTY, blank.refusal());
    }

    /**
     * The selected configuration is the stored one, not a copy and not a save.
     */
    @Test
    public void selectionDoesNotSaveAWorkingCopy()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration stored = runtime(fakes, "m-one", NAME); //$NON-NLS-1$
        stored.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, Boolean.TRUE);

        RuntimeClientLaunchSelection.Selection selection = select(fakes, NAME);

        assertTrue(selection.selected());
        // A selection reads the stored configuration; only a doSave commits a working copy, and
        // none is made or saved here.
        assertEquals("the selection saves nothing", 0, stored.saves); //$NON-NLS-1$
        assertEquals(NAME, selection.configuration().getName());
        assertEquals(Boolean.TRUE,
            stored.stored.get(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS));
    }
}
