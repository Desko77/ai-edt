/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A platform or resolution refusal stays a refusal: it never reads as a verified export.
 * <p>
 * F48 adds {@code exportVerified} to an export that produced a file this call wrote. A call that
 * never reached a successful write must not lift that flag, and the guarded markdown export must
 * keep its Failed report rather than turning a refusal into an unverified-success report.
 * </p>
 */
public class ExportRefusalTest
{
    @Test
    public void anExtensionExportThatCannotResolveAProjectIsRefused()
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "no-such-project-" + System.nanoTime()); //$NON-NLS-1$
        params.put("extensionName", "YAxUnit"); //$NON-NLS-1$
        params.put("outputPath", absolute("whatever.cfe")); //$NON-NLS-1$

        String answer = new ExportExtensionTool().execute(params);
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();

        assertFalse(answer, json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse("a refused export is not verified", //$NON-NLS-1$
            json.has("exportVerified") && json.get("exportVerified").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void aGuardedDatabaseExportRefusalKeepsItsFailedReport()
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "export_database_configuration"); //$NON-NLS-1$
        params.put("projectName", "no-such-project-" + System.nanoTime()); //$NON-NLS-1$
        params.put("outputPath", absolute("whatever.cf")); //$NON-NLS-1$

        String answer = new ConfigIoFacadeTool().execute(params);

        assertTrue(answer, answer.contains("# export_database_configuration")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**Failed:**")); //$NON-NLS-1$
        assertFalse("a refused export is not reported as verified", //$NON-NLS-1$
            answer.contains("exportVerified: true")); //$NON-NLS-1$
        assertFalse("a refusal is not the unverified-success report", //$NON-NLS-1$
            answer.contains("exportVerified: false")); //$NON-NLS-1$
    }

    private static String absolute(String name)
    {
        try
        {
            Path dir = Files.createTempDirectory("export-refusal"); //$NON-NLS-1$
            dir.toFile().deleteOnExit();
            return dir.resolve(name).toAbsolutePath().toString();
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
