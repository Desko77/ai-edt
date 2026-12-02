/*
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

/**
 * The internal launch seam of the ephemeral login adapter.
 * <p>
 * The run directory is minted by the launcher, never named by a caller, and the launch
 * contract is composed from validated parts only. These tests read the contract the way the
 * 1C side parses it: every key once, in a fixed spelling, with nothing that could split a pair
 * or add a key. No credential exists in this contract, and none of these tests involves 1C.
 * </p>
 */
public class EphemeralLoginLaunchTest
{
    /** The run directory is minted under the base with the run key in its name, and the two
     * run files are derived from it with fixed names: the caller names no path. */
    @Test
    public void mintsARunLocalDirectoryAndDerivesBothFilesFromIt() throws IOException
    {
        Path base = Files.createTempDirectory("ephemeral-launch-base-");
        EphemeralLoginLaunch launch = EphemeralLoginLaunch.mint("run-1", null, base);
        Path dir = launch.runDirectory();
        assertTrue(Files.isDirectory(dir));
        assertEquals(base.toRealPath(), dir.toRealPath().getParent());
        assertTrue(dir.getFileName().toString(), dir.getFileName().toString()
            .startsWith("ai-edt-ephemeral-run-1-"));
        assertEquals(dir.resolve("ai-edt-ephemeral-state.json"), launch.stateFile());
        assertEquals(dir.resolve("ai-edt-ephemeral-stop.flag"), launch.stopFile());
        assertEquals("run-1", launch.runKey());
        assertTrue(launch.action().isEmpty());
        EphemeralLoginLaunch second = EphemeralLoginLaunch.mint("run-1", null, base);
        assertNotEquals(dir, second.runDirectory());
    }

    /** The contract carries each fixed key exactly once, in the fixed order the 1C side
     * parses, with the adapter version this build answers to. */
    @Test
    public void theContractCarriesEachFixedKeyOnceInItsFixedOrder() throws IOException
    {
        EphemeralLoginLaunch launch = EphemeralLoginLaunch.mint("run-2", "OpenList:Catalog.Products");
        String contract = launch.contract(50000);
        assertEquals("EphemeralAttach;Port=50000;Key=run-2;Adapter="
            + EphemeralLoginSession.ADAPTER_VERSION + ";RunDir=" + launch.runDirectory()
            + ";Action=OpenList:Catalog.Products", contract);
        for (String key : List.of("Port=", "Key=", "Adapter=", "RunDir=", "Action="))
        {
            assertEquals(key, 1, occurrences(contract, key));
        }
        EphemeralLoginLaunch plain = EphemeralLoginLaunch.mint("run-3", null);
        String withoutAction = plain.contract(1);
        assertEquals("four pairs and no fifth", 4, occurrences(withoutAction, ";"));
        assertFalse(withoutAction, withoutAction.contains("Action="));
        assertTrue(withoutAction, withoutAction.endsWith(";RunDir=" + plain.runDirectory()));
    }

    /** A run key or an action that could split a pair or add a key is refused before anything
     * is minted: no separator, no pairing sign, no space, no quote, no path escape. The refusal
     * names the part, never the refused spelling. */
    @Test
    public void aKeyOrActionThatCouldBreakTheContractIsRefused() throws IOException
    {
        Path base = Files.createTempDirectory("ephemeral-launch-refused-");
        for (String key : List.of("", "a;b", "a=b", "a b", "a..b", ".a", "a.", "a/b", "a\"b",
            "a".repeat(65)))
        {
            assertKeyRefused(key, base);
        }
        assertNotNull(EphemeralLoginLaunch.runKeyRefusal(null));
        for (String action : List.of("", "OpenList:", "OpenList:A", "OpenList:.A.B", "OpenList:A..B",
            "OpenList:A.B;", "OpenList:A\\B", "OpenList:A\"B", "OpenList:A B=B", "OpenList:A% B",
            "Click:Ok", "openlist:A.B", "OpenList:" + "A".repeat(201) + ".B"))
        {
            assertActionRefused(action, base);
        }
        try (var listed = Files.list(base))
        {
            assertEquals("nothing is minted for a refused contract", 0, listed.count());
        }
        assertNotNull(EphemeralLoginLaunch.mint("Run_1-x.y", "OpenList:Справочник.Товары", base));
    }

    /** The relay port is a TCP port with its real ceiling, on this side as on the 1C side. */
    @Test
    public void theContractRefusesAPortOutsideTheTcpRange() throws IOException
    {
        EphemeralLoginLaunch launch = EphemeralLoginLaunch.mint("run-5", null);
        assertTrue(launch.contract(1).contains(";Port=1;"));
        assertTrue(launch.contract(65535).contains(";Port=65535;"));
        for (int port : new int[] { 0, -1, 65536, Integer.MAX_VALUE })
        {
            try
            {
                launch.contract(port);
                fail("port " + port + " is out of range");
            }
            catch (IllegalArgumentException expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains("port"));
            }
        }
    }

    /** The manager command is the caller's base command followed by the contract as the
     * documented launch parameter, spelled the way the plugin's own 1C route spells it. */
    @Test
    public void theManagerCommandCarriesTheContractAsTheLaunchParameter() throws IOException
    {
        EphemeralLoginLaunch launch = EphemeralLoginLaunch.mint("run-6", null);
        List<String> base = List.of("1cv8c.exe", "ENTERPRISE", "/IBConnectionString", "S");
        List<String> command = launch.managerCommand(base, 41000);
        assertEquals(List.of("1cv8c.exe", "ENTERPRISE", "/IBConnectionString", "S", "/C",
            "EphemeralAttach;Port=41000;Key=run-6;Adapter=" + EphemeralLoginSession.ADAPTER_VERSION
                + ";RunDir=" + launch.runDirectory()), command);
        assertEquals("the base command is left as it was", 4, base.size());
        try
        {
            launch.managerCommand(List.of(), 41000);
            fail("a manager without a base command cannot be started");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("base command"));
        }
    }

    /** A stop request creates only the stop flag inside the minted directory and writes
     * nothing into it: the 1C side reads the flag's existence, never its content. */
    @Test
    public void aStopRequestCreatesOnlyTheStopFlag() throws IOException
    {
        EphemeralLoginLaunch launch = EphemeralLoginLaunch.mint("run-7", null);
        assertFalse(Files.exists(launch.stopFile()));
        launch.requestStop();
        assertTrue(Files.exists(launch.stopFile()));
        assertEquals(0L, Files.size(launch.stopFile()));
        assertEquals(launch.runDirectory(), launch.stopFile().getParent());
        assertFalse(Files.exists(launch.stateFile()));
        launch.requestStop();
        assertEquals(0L, Files.size(launch.stopFile()));
    }

    private static void assertKeyRefused(String key, Path base) throws IOException
    {
        try
        {
            EphemeralLoginLaunch.mint(key, null, base);
            fail("the run key must be refused");
        }
        catch (IOException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("run key"));
            if (!key.isEmpty())
            {
                assertFalse(refused.getMessage(), refused.getMessage().contains(key));
            }
        }
    }

    private static void assertActionRefused(String action, Path base) throws IOException
    {
        try
        {
            EphemeralLoginLaunch.mint("run-4", action, base);
            fail("the action must be refused");
        }
        catch (IOException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("action"));
            if (!action.isEmpty())
            {
                assertFalse(refused.getMessage(), refused.getMessage().contains(action));
            }
        }
    }

    private static int occurrences(String text, String part)
    {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length()))
        {
            count++;
        }
        return count;
    }
}
