/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The XML export refuses an output directory whose state before the call cannot be read, and it
 * does so before it creates anything or asks the platform to export.
 * <p>
 * The baseline is what proves that this call, not an earlier one, wrote the directory. When the
 * directory is not there the baseline is simply empty; when the file system cannot give a complete
 * listing, there is no baseline to compare against, so the export must not start. The fixtures are
 * ordinary file system objects in a temporary directory: a name too long for the file system to
 * answer for, and a directory link whose target is absent.
 * </p>
 */
public class ConfigurationXmlExporterPrecheckTest
{
    private Path dir;

    @Before
    public void aScratchDirectory() throws Exception
    {
        dir = Files.createTempDirectory("aiedt-xml-precheck"); //$NON-NLS-1$
    }

    @After
    public void theScratchDirectoryGoes() throws Exception
    {
        Path link = dir.resolve("export-out").resolve("dangling"); //$NON-NLS-1$ //$NON-NLS-2$
        Files.deleteIfExists(link);
        if (!Files.exists(dir))
        {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir))
        {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (Exception ignored)
                {
                    // best effort cleanup
                }
            });
        }
    }

    private String exportTo(String outputPath)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "aiedt-tests-no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputPath", outputPath); //$NON-NLS-1$
        return new ConfigurationXmlExporter().execute(params);
    }

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    @Test
    public void anUnreadableBaselineRefusesBeforeAnythingIsCreatedOrExported() throws Exception
    {
        // A path component longer than the file system allows: the name cannot be stat'ed, and the
        // same reason keeps it from being created. The snapshot is unreadable, not absent.
        Path output = dir.resolve("x".repeat(300)); //$NON-NLS-1$

        String answer = exportTo(output.toString());
        JsonObject result = json(answer);

        assertFalse("nothing was exported: " + answer, result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the refusal names the output path: " + answer, //$NON-NLS-1$
            result.has("invalidOutputPath") && result.get("invalidOutputPath").getAsBoolean()); //$NON-NLS-1$
        String error = result.get("error").getAsString();
        assertTrue("the reason says the state before the export was not read: " + answer, //$NON-NLS-1$
            error.contains("was not started") && error.contains("before the export could not be read")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the export never asks the platform: " + answer, //$NON-NLS-1$
            result.has("cliApiNotFound")); //$NON-NLS-1$
        assertFalse("the directory creation never failed on its own: " + answer, //$NON-NLS-1$
            error.contains("Cannot create outputPath")); //$NON-NLS-1$
        try (Stream<Path> entries = Files.list(dir))
        {
            assertEquals("the refused call created nothing in the scratch directory", 0L, entries.count()); //$NON-NLS-1$
        }
    }

    @Test
    public void anExistingDirectoryWithAnUnreadableEntryIsRefusedBeforeThePlatformIsAsked() throws Exception
    {
        Path output = Files.createDirectory(dir.resolve("export-out")); //$NON-NLS-1$
        Path link = output.resolve("dangling"); //$NON-NLS-1$
        Assume.assumeTrue("this file system could not make a dangling directory link", //$NON-NLS-1$
            danglingDirectoryLink(link, dir.resolve("no-such-target"))); //$NON-NLS-1$

        String answer = exportTo(output.toString());
        JsonObject result = json(answer);

        assertFalse("nothing was exported: " + answer, result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the refusal names the output path: " + answer, //$NON-NLS-1$
            result.has("invalidOutputPath") && result.get("invalidOutputPath").getAsBoolean()); //$NON-NLS-1$
        String error = result.get("error").getAsString();
        assertTrue("the reason says the state before the export was not read: " + answer, //$NON-NLS-1$
            error.contains("was not started") && error.contains("before the export could not be read")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the export never asks the platform: " + answer, //$NON-NLS-1$
            result.has("cliApiNotFound")); //$NON-NLS-1$
        assertFalse("the export never reports a platform failure: " + answer, //$NON-NLS-1$
            answer.contains("Export failed")); //$NON-NLS-1$
        try (Stream<Path> entries = Files.list(output))
        {
            assertEquals("only the dangling link is there", 1L, entries.count()); //$NON-NLS-1$
        }
    }

    /**
     * Creates a directory link whose target does not exist, so the entry cannot be read as a
     * directory or as a file. On Windows a junction needs no privilege; elsewhere a symbolic link.
     */
    private static boolean danglingDirectoryLink(Path link, Path target) throws Exception
    {
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Process mklink = new ProcessBuilder("cmd", "/c", "mklink", "/J", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                link.toString(), target.toString()).redirectErrorStream(true).start();
            mklink.getInputStream().readAllBytes();
            return mklink.waitFor(30, TimeUnit.SECONDS) && mklink.exitValue() == 0
                && Files.exists(link, LinkOption.NOFOLLOW_LINKS);
        }
        try
        {
            Files.createSymbolicLink(link, target);
            return Files.isSymbolicLink(link);
        }
        catch (Exception unsupported)
        {
            return false;
        }
    }
}
