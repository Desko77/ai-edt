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

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.List;

import org.eclipse.debug.core.ILaunchManager;
import org.junit.Test;

/**
 * The saved account of one local runtime-client launch configuration, prepared for the manager.
 * <p>
 * The route admits exactly one local runtime-client configuration with the exact requested name,
 * a project, an application, both authentication switches stored as explicit booleans false, and
 * a saved user name and password of its own. The account is handed to the public SDK builder in
 * memory, which writes the native {@code /N} and {@code /P} options; nothing is started, logged or
 * reported. Every refusal is a fixed sentence that repeats nothing the caller saved - the
 * synthetic credentials and the fixture names below are the values no answer may echo back.
 * </p>
 */
public class RuntimeClientAccountPreparationTest
{
    /** The exact name of the fixture launch configuration. */
    private static final String NAME = "saved-account"; //$NON-NLS-1$

    /** The project the fixture configuration names. */
    private static final String PROJECT = "project-one"; //$NON-NLS-1$

    /** The application the fixture configuration names. */
    private static final String APPLICATION = "app-one"; //$NON-NLS-1$

    /** The synthetic saved user name. */
    private static final String USER = "fixture-user"; //$NON-NLS-1$

    /** The synthetic saved password. */
    private static final String PASSWORD = "fixture-password"; //$NON-NLS-1$

    /** A text no answer may repeat. */
    private static final String MARKER = "caller-value-marker"; //$NON-NLS-1$

    /**
     * One local configuration with both authentication switches false and a complete saved
     * account is prepared, and the SDK writes the native user and password options.
     */
    @Test
    public void aLocalSavedAccountIsPreparedWithNativeUserAndPasswordOptions()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        RuntimeClientAccountPreparation.Preparation preparation = prepare(fakes.manager());

        assertTrue(preparation.reason(), preparation.prepared());
        assertNull(preparation.reason());
        assertEquals(PROJECT, preparation.projectName());
        assertEquals(APPLICATION, preparation.applicationId());

        List<String> command = preparation.command().command();
        int user = command.indexOf("/N"); //$NON-NLS-1$
        assertTrue(command.toString(), user >= 0);
        assertEquals(USER, command.get(user + 1));
        int password = command.indexOf("/P"); //$NON-NLS-1$
        assertTrue(command.toString(), password >= 0);
        assertEquals(PASSWORD, command.get(password + 1));
        int authentication = command.indexOf("/WA"); //$NON-NLS-1$
        assertTrue(command.toString(), authentication >= 0);
        assertEquals("-", command.get(authentication + 1)); //$NON-NLS-1$
    }

    /**
     * The prepared command is built without a runtime installation, so its executable is the
     * SDK's own preparation token rather than a 1C client path: this preparation cannot spawn.
     */
    @Test
    public void thePreparedCommandResolvesNoExecutable()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        List<String> command = prepare(fakes.manager()).command().command();

        assertEquals("ENTERPRISE", command.get(0)); //$NON-NLS-1$
        assertFalse(new File(command.get(0)).isAbsolute());
    }

    /** The validation view trims the account, but the saved strings are handed on unchanged. */
    @Test
    public void theSavedAccountIsHandedOnAsItWasStored()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration configuration = savedAccount(fakes);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME, " " + USER); //$NON-NLS-1$
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD, PASSWORD + " "); //$NON-NLS-1$

        RuntimeClientAccountPreparation.Preparation preparation = prepare(fakes.manager());

        assertTrue(preparation.reason(), preparation.prepared());
        List<String> command = preparation.command().command();
        assertEquals(" " + USER, command.get(command.indexOf("/N") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(PASSWORD + " ", command.get(command.indexOf("/P") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A shared configuration is not the local one this route admits. */
    @Test
    public void aSharedConfigurationIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).shared();

        assertRefused(RuntimeClientAccountPreparation.Refusal.SHARED, prepare(fakes.manager()));
    }

    /** Both authentication switches have to be stored, and stored as explicit false booleans. */
    @Test
    public void aMissingAuthenticationSwitchIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored
            .remove(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS);

        assertRefused(RuntimeClientAccountPreparation.Refusal.AUTHENTICATION_NOT_EXPLICIT,
            prepare(fakes.manager()));
    }

    /** A switch stored as text is not the typed boolean the route needs. */
    @Test
    public void anUntypedAuthenticationSwitchIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored.put(LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS,
            "false"); //$NON-NLS-1$

        assertRefused(RuntimeClientAccountPreparation.Refusal.AUTHENTICATION_NOT_EXPLICIT,
            prepare(fakes.manager()));
    }

    /** A stored-access launch keeps its effective mode in secured storage, so it is refused. */
    @Test
    public void aStoredAccessSwitchIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS,
            Boolean.TRUE);

        assertRefused(RuntimeClientAccountPreparation.Refusal.AUTHENTICATION_NOT_EXPLICIT,
            prepare(fakes.manager()));
    }

    /** The account has to be stored under both attributes, as text. */
    @Test
    public void aMissingOrUntypedAccountIsRefused()
    {
        FakeLaunchConfigurations noUser = new FakeLaunchConfigurations();
        savedAccount(noUser).stored.remove(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME);
        assertRefused(RuntimeClientAccountPreparation.Refusal.ACCOUNT_NOT_SAVED,
            prepare(noUser.manager()));

        FakeLaunchConfigurations noPassword = new FakeLaunchConfigurations();
        savedAccount(noPassword).stored.remove(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD);
        assertRefused(RuntimeClientAccountPreparation.Refusal.ACCOUNT_NOT_SAVED,
            prepare(noPassword.manager()));

        FakeLaunchConfigurations booleanUser = new FakeLaunchConfigurations();
        savedAccount(booleanUser).stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME,
            Boolean.TRUE);
        assertRefused(RuntimeClientAccountPreparation.Refusal.ACCOUNT_NOT_SAVED,
            prepare(booleanUser.manager()));
    }

    /**
     * A blank user name or a whitespace-only password refuses preparation: a 1C user may have
     * no password at all, which EDT stores as an explicit empty string, but a string of spaces
     * is not that and there is no default account to fall back to.
     */
    @Test
    public void aBlankAccountIsRefused()
    {
        FakeLaunchConfigurations blankUser = new FakeLaunchConfigurations();
        savedAccount(blankUser).stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME, "  "); //$NON-NLS-1$
        assertRefused(RuntimeClientAccountPreparation.Refusal.ACCOUNT_INCOMPLETE,
            prepare(blankUser.manager()));

        FakeLaunchConfigurations whitespacePassword = new FakeLaunchConfigurations();
        savedAccount(whitespacePassword).stored
            .put(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD, "  "); //$NON-NLS-1$
        assertRefused(RuntimeClientAccountPreparation.Refusal.ACCOUNT_INCOMPLETE,
            prepare(whitespacePassword.manager()));
    }

    /**
     * A 1C user may legitimately have no password: EDT stores it as an explicit empty string,
     * and that account is prepared and carried into the command as stored.
     */
    @Test
    public void anExplicitEmptyPasswordIsPrepared()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD, ""); //$NON-NLS-1$

        RuntimeClientAccountPreparation.Preparation preparation = prepare(fakes.manager());

        assertTrue(preparation.reason(), preparation.prepared());
        assertEquals(RuntimeClientAccountPreparation.Refusal.NONE, preparation.refusal());
        List<String> command = preparation.command().command();
        assertEquals(USER, command.get(command.indexOf("/N") + 1)); //$NON-NLS-1$
    }

    /** A configuration that names no project cannot be the selected one. */
    @Test
    public void aConfigurationWithoutAProjectIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored.remove(LaunchConfigAccess.ATTR_PROJECT_NAME);

        assertRefused(RuntimeClientAccountPreparation.Refusal.PROJECT_MISSING,
            prepare(fakes.manager()));
    }

    /** A configuration that names no application cannot be the selected one. */
    @Test
    public void aConfigurationWithoutAnApplicationIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).stored.remove(LaunchConfigAccess.ATTR_APPLICATION_ID);

        assertRefused(RuntimeClientAccountPreparation.Refusal.APPLICATION_MISSING,
            prepare(fakes.manager()));
    }

    /** A requested project that is not the configuration's project is a mismatch. */
    @Test
    public void aRequestedProjectThatDiffersIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        assertRefused(RuntimeClientAccountPreparation.Refusal.PROJECT_MISMATCH,
            RuntimeClientAccountPreparation.prepare(fakes.manager(), NAME, "project-other", //$NON-NLS-1$
                null));
    }

    /** A requested application that is not the configuration's application is a mismatch. */
    @Test
    public void aRequestedApplicationThatDiffersIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        assertRefused(RuntimeClientAccountPreparation.Refusal.APPLICATION_MISMATCH,
            RuntimeClientAccountPreparation.prepare(fakes.manager(), NAME, null,
                "app-other")); //$NON-NLS-1$
    }

    /** The name is the one thing a call cannot leave out. */
    @Test
    public void aMissingNameIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        assertRefused(RuntimeClientAccountPreparation.Refusal.NAME_EMPTY,
            RuntimeClientAccountPreparation.prepare(fakes.manager(), null));
        assertRefused(RuntimeClientAccountPreparation.Refusal.NAME_EMPTY,
            RuntimeClientAccountPreparation.prepare(fakes.manager(), " ")); //$NON-NLS-1$
    }

    /** Two runtime-client configurations with one name are ambiguous, not a choice. */
    @Test
    public void twoConfigurationsWithTheNameAreRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);
        savedAccount(fakes);

        assertRefused(RuntimeClientAccountPreparation.Refusal.DUPLICATE,
            prepare(fakes.manager()));
    }

    /** A configuration of another launch type with that name does not count. */
    @Test
    public void aConfigurationOfAnotherLaunchTypeDoesNotCount()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        FakeLaunchConfigurations.Configuration configuration =
            fakes.add(NAME, NAME, "com.example.OtherLaunchType"); //$NON-NLS-1$
        configuration.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, PROJECT);
        configuration.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, APPLICATION);

        assertRefused(RuntimeClientAccountPreparation.Refusal.NOT_FOUND,
            prepare(fakes.manager()));
    }

    /** Without a launch manager nothing can be selected. */
    @Test
    public void anUnavailableLaunchManagerIsRefused()
    {
        assertRefused(RuntimeClientAccountPreparation.Refusal.MANAGER_UNAVAILABLE,
            RuntimeClientAccountPreparation.prepare(null, NAME));
    }

    /** An EDT runtime that does not know the runtime-client type cannot answer the name. */
    @Test
    public void anUnknownRuntimeClientTypeIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);

        assertRefused(RuntimeClientAccountPreparation.Refusal.TYPE_UNAVAILABLE,
            prepare(managerWithoutRuntimeClientType()));
    }

    /** A failed listing is not an empty workspace. */
    @Test
    public void aListingFailureIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes);
        fakes.listFailure = MARKER;

        RuntimeClientAccountPreparation.Preparation preparation = prepare(fakes.manager());

        assertRefused(RuntimeClientAccountPreparation.Refusal.LISTING_FAILED, preparation);
        assertFalse(preparation.reason(), preparation.reason().contains(MARKER));
    }

    /** An unreadable configuration is refused, and its failure text is not repeated. */
    @Test
    public void anUnreadableConfigurationIsRefused()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        savedAccount(fakes).attributeFailure = MARKER;

        RuntimeClientAccountPreparation.Preparation preparation = prepare(fakes.manager());

        assertRefused(RuntimeClientAccountPreparation.Refusal.CONFIGURATION_UNREADABLE,
            preparation);
        assertFalse(preparation.reason(), preparation.reason().contains(MARKER));
    }

    /** The preparation call under test. */
    private static RuntimeClientAccountPreparation.Preparation prepare(ILaunchManager manager)
    {
        return RuntimeClientAccountPreparation.prepare(manager, NAME);
    }

    /** A local runtime-client configuration with a complete saved account. */
    private static FakeLaunchConfigurations.Configuration savedAccount(
        FakeLaunchConfigurations fakes)
    {
        FakeLaunchConfigurations.Configuration configuration =
            fakes.add(NAME, NAME, LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID);
        configuration.stored.put(LaunchConfigAccess.ATTR_PROJECT_NAME, PROJECT);
        configuration.stored.put(LaunchConfigAccess.ATTR_APPLICATION_ID, APPLICATION);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS,
            Boolean.FALSE);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS, Boolean.FALSE);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME, USER);
        configuration.stored.put(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD, PASSWORD);
        return configuration;
    }

    /** A launch manager that does not know the runtime-client type. */
    private static ILaunchManager managerWithoutRuntimeClientType()
    {
        return (ILaunchManager)Proxy.newProxyInstance(
            RuntimeClientAccountPreparationTest.class.getClassLoader(),
            new Class<?>[] { ILaunchManager.class }, (proxy, method, args) ->
                "getLaunchConfigurationType".equals(method.getName()) ? null //$NON-NLS-1$
                    : FakeLaunchConfigurations.defaultValue(method.getReturnType()));
    }

    /**
     * Asserts the preparation was refused for the given reason, prepared nothing, and carries no
     * saved value back in its sentence.
     */
    private static void assertRefused(RuntimeClientAccountPreparation.Refusal expected,
        RuntimeClientAccountPreparation.Preparation preparation)
    {
        assertFalse(preparation.reason(), preparation.prepared());
        assertEquals(expected, preparation.refusal());
        assertNotNull(preparation.reason());
        assertNull(preparation.command());
        assertFalse(preparation.reason(), preparation.reason().contains(USER));
        assertFalse(preparation.reason(), preparation.reason().contains(PASSWORD));
        assertFalse(preparation.reason(), preparation.reason().contains(PROJECT));
        assertFalse(preparation.reason(), preparation.reason().contains(APPLICATION));
    }
}
