/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

/**
 * The manager command the named-profile launch prepares through the pinned SDK builder.
 * <p>
 * Preparation builds the argument list and never starts it: the builder's own
 * {@code toProcessBuilder} is where the list is read, and no process, no storage and no infobase
 * is touched. The tests hold the two authentication branches apart, prove that the operating
 * system branch carries no identity, and prove that a missing input is a fixed refusal rather than
 * an anonymous retry.
 * </p>
 */
public class NamedProfileCommandPreparationTest
{
    /** The startup string the run owns; a manager reads the settings file from it. */
    private static final String STARTUP = "VAParams=run-parameters.json"; //$NON-NLS-1$

    /** An identity the test can look for in a command and in a refusal. */
    private static final String USER = "SYNTHETIC-MANAGER-USER-41"; //$NON-NLS-1$

    /** A password the test can look for in a command and in a refusal. */
    private static final String PASSWORD = "SYNTHETIC-MANAGER-PASSWORD-42"; //$NON-NLS-1$

    /**
     * @return a temporary file standing in for the resolved thick-client executable
     * @throws IOException when the fixture cannot be written
     */
    private static Path executable() throws IOException
    {
        return Files.createTempFile("va-named-manager", ".exe"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * @param arguments a prepared command
     * @param sign the access sign the SDK writes beside its option
     * @return true when the command asks for that authentication branch
     */
    private static boolean carriesAccess(List<String> arguments, String sign)
    {
        int at = arguments.indexOf("/WA"); //$NON-NLS-1$
        return at >= 0 && at + 1 < arguments.size() && sign.equals(arguments.get(at + 1));
    }

    /**
     * The operating-system branch passes no user and no password, and the manager options are
     * present in the order the builder writes them.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void anOsAuthenticatedManagerCarriesNoCredentials() throws IOException
    {
        Path exe = executable();
        NamedProfileCommandPreparation.Prepared prepared = NamedProfileCommandPreparation.prepare(
            exe.toFile(), STARTUP, NamedProfileCommandPreparation.Access.OPERATING_SYSTEM, USER,
            PASSWORD);

        assertNull(prepared.refusal());
        assertTrue(prepared.prepared());
        List<String> arguments = prepared.arguments();
        assertEquals(List.of(exe.toFile().getAbsolutePath(), "ENTERPRISE", //$NON-NLS-1$
            "/TESTMANAGER", "/C", STARTUP, "/WA", "+"), arguments); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue("the operating-system branch is requested", //$NON-NLS-1$
            carriesAccess(arguments, "+")); //$NON-NLS-1$
        assertFalse("the operating-system branch names no user", //$NON-NLS-1$
            arguments.contains("/N")); //$NON-NLS-1$
        assertFalse("the operating-system branch carries no password", //$NON-NLS-1$
            arguments.contains("/P")); //$NON-NLS-1$
        assertFalse("no identity is written anywhere", //$NON-NLS-1$
            String.join(" ", arguments).contains(USER)); //$NON-NLS-1$
        assertFalse("no password is written anywhere", //$NON-NLS-1$
            String.join(" ", arguments).contains(PASSWORD)); //$NON-NLS-1$
        assertFalse("the manager is not a test client launch", //$NON-NLS-1$
            arguments.contains("/TESTCLIENT")); //$NON-NLS-1$
    }

    /**
     * The infobase branch carries the explicit identity of the stored access.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void anInfobaseAuthenticatedManagerCarriesTheStoredIdentity() throws IOException
    {
        Path exe = executable();
        NamedProfileCommandPreparation.Prepared prepared = NamedProfileCommandPreparation.prepare(
            exe.toFile(), STARTUP, NamedProfileCommandPreparation.Access.INFOBASE, USER, PASSWORD);

        assertNull(prepared.refusal());
        List<String> arguments = prepared.arguments();
        assertEquals(List.of(exe.toFile().getAbsolutePath(), "ENTERPRISE", //$NON-NLS-1$
            "/TESTMANAGER", "/C", STARTUP, "/WA", "-", "/N", USER, "/P", PASSWORD), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            arguments);
        assertTrue("the infobase branch is requested", carriesAccess(arguments, "-")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the infobase branch does not ask for operating-system auth", //$NON-NLS-1$
            carriesAccess(arguments, "+")); //$NON-NLS-1$
        assertEquals("the startup string follows the option that carries it", //$NON-NLS-1$
            STARTUP, arguments.get(arguments.indexOf("/C") + 1)); //$NON-NLS-1$
    }

    /**
     * An infobase identity has to be explicit: no user is a refusal, never an anonymous start.
     * A stored identity with no password is still an identity.
     */
    @Test
    public void anInfobaseManagerWithoutAUserIsRefused()
    {
        NamedProfileCommandPreparation.Prepared noUser = NamedProfileCommandPreparation.prepare(
            new java.io.File("manager.exe"), STARTUP, //$NON-NLS-1$
            NamedProfileCommandPreparation.Access.INFOBASE, null, PASSWORD);
        assertFalse(noUser.prepared());
        assertNotNull(noUser.refusal());
        assertTrue(noUser.refusal(), noUser.refusal().contains("names no user")); //$NON-NLS-1$
        assertTrue(noUser.refusal(), noUser.refusal().contains("Nothing was started")); //$NON-NLS-1$
        assertTrue(noUser.arguments().isEmpty());
        assertFalse(noUser.refusal(), noUser.refusal().contains(PASSWORD));

        NamedProfileCommandPreparation.Prepared blankUser = NamedProfileCommandPreparation.prepare(
            new java.io.File("manager.exe"), STARTUP, //$NON-NLS-1$
            NamedProfileCommandPreparation.Access.INFOBASE, "  ", PASSWORD); //$NON-NLS-1$
        assertFalse(blankUser.prepared());
        assertTrue(blankUser.arguments().isEmpty());

        NamedProfileCommandPreparation.Prepared noPassword = NamedProfileCommandPreparation.prepare(
            new java.io.File("manager.exe"), STARTUP, //$NON-NLS-1$
            NamedProfileCommandPreparation.Access.INFOBASE, USER, null);
        assertTrue(noPassword.refusal(), noPassword.prepared());
        assertTrue(noPassword.arguments().contains("/N")); //$NON-NLS-1$
        assertTrue(noPassword.arguments().contains(USER));
        assertFalse("an empty password adds no option", //$NON-NLS-1$
            noPassword.arguments().contains("/P")); //$NON-NLS-1$
    }

    /**
     * Every input the preparation owns is required, and a missing one refuses before a command
     * list exists.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void missingInputsAreRefusedBeforeACommandExists() throws IOException
    {
        NamedProfileCommandPreparation.Access access =
            NamedProfileCommandPreparation.Access.OPERATING_SYSTEM;
        List<NamedProfileCommandPreparation.Prepared> refused = List.of(
            NamedProfileCommandPreparation.prepare(null, STARTUP, access, null, null),
            NamedProfileCommandPreparation.prepare(new java.io.File("manager.exe"), null, access, //$NON-NLS-1$
                null, null),
            NamedProfileCommandPreparation.prepare(new java.io.File("manager.exe"), "  ", access, //$NON-NLS-1$ //$NON-NLS-2$
                null, null),
            NamedProfileCommandPreparation.prepare(new java.io.File("manager.exe"), STARTUP, null, //$NON-NLS-1$
                null, null));
        for (NamedProfileCommandPreparation.Prepared prepared : refused)
        {
            assertFalse(prepared.refusal(), prepared.prepared());
            assertNotNull("a refusal always says why", prepared.refusal()); //$NON-NLS-1$
            assertTrue(prepared.refusal(), prepared.refusal().contains("Nothing was started")); //$NON-NLS-1$
            assertTrue("a refusal prepares no arguments", prepared.arguments().isEmpty()); //$NON-NLS-1$
        }
    }

    /**
     * The startup string is the one the run owns: it appears once and only where the option that
     * carries it puts it.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void theOwnedStartupStringIsTheOnlyOneCarried() throws IOException
    {
        Path exe = executable();
        NamedProfileCommandPreparation.Prepared prepared = NamedProfileCommandPreparation.prepare(
            exe.toFile(), STARTUP, NamedProfileCommandPreparation.Access.OPERATING_SYSTEM, null,
            null);

        assertTrue(prepared.prepared());
        List<String> arguments = prepared.arguments();
        assertEquals(1, arguments.stream().filter(STARTUP::equals).count());
        assertEquals(1, arguments.stream().filter("/C"::equals).count()); //$NON-NLS-1$
        assertFalse("an external object is not executed by this launch", //$NON-NLS-1$
            arguments.contains("/Execute")); //$NON-NLS-1$
    }
}
