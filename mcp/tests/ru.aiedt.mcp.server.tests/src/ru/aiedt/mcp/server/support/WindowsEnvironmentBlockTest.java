/*
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;

/**
 * The explicit environment block of the owned spawn: the UTF-16LE serialization, the case-insensitive
 * order a caller cannot choose, the refusals that keep a malformed block away from the native call,
 * and the legacy {@code null} that still means inheritance.
 * <p>
 * No process is started here: the native call is a recording fake, and every name and value is
 * synthetic. The point is what the spawn would hand to {@code CreateProcessW}, not to run a client.
 * </p>
 */
public class WindowsEnvironmentBlockTest
{
    @Test
    public void entriesAreSerializedInCaseInsensitiveOrder()
    {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("Path", "synthetic-path"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("alpha", "synthetic-alpha"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("BETA", "synthetic-beta"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("gamma", "synthetic-gamma"); //$NON-NLS-1$ //$NON-NLS-2$

        byte[] block = WindowsEnvironmentBlock.toBytes(environment);

        assertEquals(Arrays.asList("alpha", "BETA", "gamma", "Path"), namesOf(block)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(Arrays.asList("alpha=synthetic-alpha", "BETA=synthetic-beta", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "gamma=synthetic-gamma", "Path=synthetic-path"), entriesOf(block)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // The insertion order of the caller does not reach the native block.
        Map<String, String> reversed = new LinkedHashMap<>();
        reversed.put("Path", "synthetic-path"); //$NON-NLS-1$ //$NON-NLS-2$
        reversed.put("gamma", "synthetic-gamma"); //$NON-NLS-1$ //$NON-NLS-2$
        reversed.put("BETA", "synthetic-beta"); //$NON-NLS-1$ //$NON-NLS-2$
        reversed.put("alpha", "synthetic-alpha"); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(block, WindowsEnvironmentBlock.toBytes(reversed));
    }

    @Test
    public void anEmptyEnvironmentIsAnExplicitEmptyBlock()
    {
        byte[] block = WindowsEnvironmentBlock.toBytes(Map.of());

        // A Unicode environment block is terminated by four zero bytes: two for the last string
        // and two more for the block. With no strings the terminator is the whole block.
        assertArrayEquals(new byte[] {0, 0, 0, 0}, block);
        assertEquals(0, entriesOf(block).size());
    }

    @Test
    public void namesDifferingOnlyInCaseAreRefused()
    {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("Path", "synthetic-one"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("PATH", "synthetic-two"); //$NON-NLS-1$ //$NON-NLS-2$

        String why = refusalOf(environment);
        assertTrue(why, why.toLowerCase(java.util.Locale.ROOT).contains("case")); //$NON-NLS-1$
    }

    @Test
    public void invalidNamesAndNulAreRefused()
    {
        assertNotNull("an empty name is not a variable", refusalOfNamed("", "synthetic")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a name with '=' cannot be read back", //$NON-NLS-1$
            refusalOfNamed("SYNTHETIC=NAME", "synthetic")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a name with a NUL would end the name early", //$NON-NLS-1$
            refusalOfNamed("SYNTHETIC\0NAME", "synthetic")); //$NON-NLS-1$ //$NON-NLS-2$

        Map<String, String> nulValue = new LinkedHashMap<>();
        nulValue.put("SYNTHETIC_NAME", "before\0after"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a value with a NUL cannot be one string", refusalOf(nulValue)); //$NON-NLS-1$

        Map<String, String> nullValue = new LinkedHashMap<>();
        nullValue.put("SYNTHETIC_NAME", null); //$NON-NLS-1$
        assertNotNull("a null value is not an empty value", refusalOf(nullValue)); //$NON-NLS-1$
    }

    @Test
    public void refusalsDoNotRepeatTheEnvironment()
    {
        // A refusal is a place caller text does not come back from. Values are the secret half,
        // and the key is caller text too, so neither may be echoed.
        String key = "SYNTHETIC_CANARY_KEY"; //$NON-NLS-1$
        String value = "synthetic-canary-value"; //$NON-NLS-1$

        Map<String, String> nullValue = new LinkedHashMap<>();
        nullValue.put(key, null);
        assertRefusalOmits(nullValue, key, value);

        Map<String, String> nulValue = new LinkedHashMap<>();
        nulValue.put(key, value + "\0"); //$NON-NLS-1$
        assertRefusalOmits(nulValue, key, value);

        Map<String, String> nulName = new LinkedHashMap<>();
        nulName.put(key + "\0", value); //$NON-NLS-1$
        assertRefusalOmits(nulName, key, value);

        Map<String, String> equalsName = new LinkedHashMap<>();
        equalsName.put(key + "=", value); //$NON-NLS-1$
        assertRefusalOmits(equalsName, key, value);

        Map<String, String> duplicate = new LinkedHashMap<>();
        duplicate.put(key, value);
        duplicate.put(key.toLowerCase(java.util.Locale.ROOT), value);
        assertRefusalOmits(duplicate, key, value);
    }

    @Test
    public void theSerializedBlockIsBoundedByTheProductCap()
    {
        // A defensive cap of this product, not a CreateProcessW limit: the documented 32,767
        // character limit belongs to CreateProcessA.
        assertEquals(32767, WindowsEnvironmentBlock.MAX_BLOCK_CHARS);

        // "K=" plus the entry NUL plus the final NUL costs four characters around the value.
        String atLimit = "x".repeat(WindowsEnvironmentBlock.MAX_BLOCK_CHARS - 4); //$NON-NLS-1$
        byte[] block = WindowsEnvironmentBlock.toBytes(Map.of("K", atLimit)); //$NON-NLS-1$
        assertEquals(WindowsEnvironmentBlock.MAX_BLOCK_CHARS * 2L, block.length);

        String pastLimit = "x".repeat(WindowsEnvironmentBlock.MAX_BLOCK_CHARS - 3); //$NON-NLS-1$
        String why = refusalOf(Map.of("K", pastLimit)); //$NON-NLS-1$
        assertTrue(why, why.contains(Integer.toString(WindowsEnvironmentBlock.MAX_BLOCK_CHARS)));
    }

    @Test
    public void theLegacySpawnStillInheritsTheEnvironment() throws Exception
    {
        RecordingJobApi api = new RecordingJobApi();
        api.processSignaled = true;
        try (OwnedProcessContainment containment = WindowsJobContainment.spawn(
            List.of("synthetic-client.exe"), null, api)) //$NON-NLS-1$
        {
            assertEquals(1, api.createProcessCalls);
            assertNull("the legacy spawn passes no block, so the child inherits", //$NON-NLS-1$
                api.environment);
        }
    }

    @Test
    public void anExplicitEnvironmentReachesCreateProcessAsUtf16() throws Exception
    {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("BETA", "synthetic-beta"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("alpha", "synthetic-alpha"); //$NON-NLS-1$ //$NON-NLS-2$

        RecordingJobApi api = new RecordingJobApi();
        api.processSignaled = true;
        try (OwnedProcessContainment containment = WindowsJobContainment.spawn(
            List.of("synthetic-client.exe"), null, environment, api)) //$NON-NLS-1$
        {
            assertNotNull("an explicit block is a pointer, not inheritance", api.environment); //$NON-NLS-1$
            assertArrayEquals(WindowsEnvironmentBlock.toBytes(environment), api.environmentBytes);
            assertEquals(Arrays.asList("alpha=synthetic-alpha", "BETA=synthetic-beta"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                entriesOf(api.environmentBytes));
            // Reading the bytes as UTF-16LE is what proves the native encoding.
            assertTrue(new String(api.environmentBytes, StandardCharsets.UTF_16LE) //$NON-NLS-1$
                .startsWith("alpha=synthetic-alpha\0BETA=synthetic-beta\0")); //$NON-NLS-1$
        }
    }

    @Test
    public void anExplicitEmptyEnvironmentIsNotInheritance() throws Exception
    {
        RecordingJobApi api = new RecordingJobApi();
        api.processSignaled = true;
        try (OwnedProcessContainment containment = WindowsJobContainment.spawn(
            List.of("synthetic-client.exe"), null, Map.of(), api)) //$NON-NLS-1$
        {
            assertNotNull("an explicit empty block is still a block", api.environment); //$NON-NLS-1$
            assertArrayEquals(new byte[] {0, 0, 0, 0}, api.environmentBytes);
        }
    }

    @Test
    public void aNullEnvironmentKeepsTheLegacyInheritance() throws Exception
    {
        RecordingJobApi api = new RecordingJobApi();
        api.processSignaled = true;
        try (OwnedProcessContainment containment = WindowsJobContainment.spawn(
            List.of("synthetic-client.exe"), null, (Map<String, String>)null, api)) //$NON-NLS-1$
        {
            assertNull("null means inherit, exactly as before", api.environment); //$NON-NLS-1$
        }
    }

    @Test
    public void anInvalidEnvironmentStartsNothing() throws Exception
    {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("Path", "synthetic-one"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("PATH", "synthetic-two"); //$NON-NLS-1$ //$NON-NLS-2$

        RecordingJobApi api = new RecordingJobApi();
        try
        {
            WindowsJobContainment.spawn(List.of("synthetic-client.exe"), null, environment, api); //$NON-NLS-1$
            fail("a malformed environment must not reach a native call"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().length() > 0);
        }
        assertEquals("no job was created", 0, api.createJobCalls); //$NON-NLS-1$
        assertEquals("no process was created", 0, api.createProcessCalls); //$NON-NLS-1$
    }

    private static String refusalOfNamed(String name, String value)
    {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(name, value);
        return refusalOf(environment);
    }

    private static String refusalOf(Map<String, String> environment)
    {
        try
        {
            WindowsEnvironmentBlock.toBytes(environment);
            return null;
        }
        catch (IllegalArgumentException expected)
        {
            return expected.getMessage();
        }
    }

    private static void assertRefusalOmits(Map<String, String> environment, String... canaries)
    {
        try
        {
            WindowsEnvironmentBlock.toBytes(environment);
            fail("the environment must be refused"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException expected)
        {
            for (String canary : canaries)
            {
                assertFalse("the refusal repeats caller text: " + expected.getMessage(), //$NON-NLS-1$
                    expected.getMessage().contains(canary));
            }
        }
    }

    private static List<String> namesOf(byte[] block)
    {
        List<String> names = new ArrayList<>();
        for (String entry : entriesOf(block))
        {
            int equals = entry.indexOf('=');
            assertTrue("an entry carries a name and a value: " + entry, equals > 0); //$NON-NLS-1$
            names.add(entry.substring(0, equals));
        }
        return names;
    }

    private static List<String> entriesOf(byte[] block)
    {
        assertTrue("the block carries at least its final NUL", //$NON-NLS-1$
            block.length >= 4 && block[block.length - 4] == 0 && block[block.length - 3] == 0
                && block[block.length - 2] == 0 && block[block.length - 1] == 0);
        String text = new String(block, StandardCharsets.UTF_16LE);
        List<String> entries = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < text.length(); index++)
        {
            if (text.charAt(index) == '\0')
            {
                if (index > start)
                {
                    entries.add(text.substring(start, index));
                }
                start = index + 1;
            }
        }
        assertEquals("the last NUL closes the block", text.length(), start); //$NON-NLS-1$
        return entries;
    }

    /** A native API that records the block and starts nothing. */
    private static final class RecordingJobApi implements WindowsJobContainment.WindowsJobApi
    {
        boolean processSignaled;

        int createJobCalls;

        int createProcessCalls;

        Pointer environment;

        byte[] environmentBytes;

        private final Pointer process = new Memory(8);

        @Override
        public Pointer CreateJobObjectW(Pointer lpJobAttributes, WString lpName)
        {
            createJobCalls++;
            return new Memory(8);
        }

        @Override
        public boolean SetInformationJobObject(Pointer hJob, int infoClass, Structure lpInfo,
            int cbInfo)
        {
            return true;
        }

        @Override
        public boolean AssignProcessToJobObject(Pointer hJob, Pointer hProcess)
        {
            return true;
        }

        @Override
        public boolean QueryInformationJobObject(Pointer hJob, int infoClass, Structure lpInfo,
            int cbInfo, IntByReference lpReturnLength)
        {
            WindowsJobContainment.JOBOBJECT_BASIC_ACCOUNTING_INFORMATION accounting =
                (WindowsJobContainment.JOBOBJECT_BASIC_ACCOUNTING_INFORMATION)lpInfo;
            accounting.ActiveProcesses = 0;
            accounting.write();
            return true;
        }

        @Override
        public boolean TerminateJobObject(Pointer hJob, int uExitCode)
        {
            return true;
        }

        @Override
        public boolean CreateProcessW(WString lpApplicationName, Pointer lpCommandLine,
            Pointer lpProcessAttributes, Pointer lpThreadAttributes, boolean bInheritHandles,
            int dwCreationFlags, Pointer lpEnvironment, WString lpCurrentDirectory,
            Structure lpStartupInfo, Structure lpProcessInformation)
        {
            createProcessCalls++;
            environment = lpEnvironment;
            if (lpEnvironment != null)
            {
                environmentBytes = lpEnvironment.getByteArray(0, (int)((Memory)lpEnvironment).size());
            }
            WindowsJobContainment.PROCESS_INFORMATION created =
                (WindowsJobContainment.PROCESS_INFORMATION)lpProcessInformation;
            created.hProcess = process;
            created.hThread = new Memory(8);
            created.dwProcessId = 4242;
            created.dwThreadId = 5678;
            created.write();
            return true;
        }

        @Override
        public int ResumeThread(Pointer hThread)
        {
            return 1;
        }

        @Override
        public boolean TerminateProcess(Pointer hProcess, int uExitCode)
        {
            return true;
        }

        @Override
        public int WaitForSingleObject(Pointer hHandle, int dwMilliseconds)
        {
            return processSignaled ? 0 : 258;
        }

        @Override
        public boolean GetExitCodeProcess(Pointer hProcess, IntByReference lpExitCode)
        {
            lpExitCode.setValue(0);
            return true;
        }

        @Override
        public boolean CloseHandle(Pointer hObject)
        {
            return true;
        }
    }
}
