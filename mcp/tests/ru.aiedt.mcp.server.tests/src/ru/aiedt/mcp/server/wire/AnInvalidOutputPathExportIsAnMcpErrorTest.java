/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.support.FailureShape;
import ru.aiedt.mcp.server.toolkit.ops.ConfigIoFacadeTool;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolCallResult;

/**
 * A .cf/.cfe export refused because the state of its output path before the call could not be read
 * reaches an MCP client as a failed answer, with the reason and the failure kind still in it.
 * <p>
 * The refusal is produced by the real facade and shaped by the real router, using an ordinary file
 * system object in a temporary directory: a path component too long for the file system to answer
 * for. The export never asks for a launcher, an infobase or a platform process.
 * </p>
 */
public class AnInvalidOutputPathExportIsAnMcpErrorTest
{
    private static final String REASON_START = "The export was not started"; //$NON-NLS-1$

    private static final String REASON_DETAIL = "before the export could not be read"; //$NON-NLS-1$

    @Test
    public void aConfigurationToCfRefusalWithAnUnreadableBaselineIsAnMcpError() throws Exception
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "export_configuration_to_cf"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "aiedt-tests-no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("skipValidation", "true"); //$NON-NLS-1$ //$NON-NLS-2$

        assertMcpError(params, "export_configuration_to_cf"); //$NON-NLS-1$
    }

    @Test
    public void aGuardedConfigurationRefusalWithAnUnreadableBaselineIsAnMcpError() throws Exception
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "export_database_configuration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "aiedt-tests-no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$

        assertMcpError(params, "export_database_configuration"); //$NON-NLS-1$
    }

    @Test
    public void aGuardedExtensionRefusalWithAnUnreadableBaselineIsAnMcpError() throws Exception
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "export_database_extension"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "aiedt-tests-no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("extensionName", "ProbeExtension"); //$NON-NLS-1$ //$NON-NLS-2$

        assertMcpError(params, "export_database_extension"); //$NON-NLS-1$
    }

    private static void assertMcpError(Map<String, String> params, String operation) throws Exception
    {
        Path dir = Files.createTempDirectory("aiedt-export-refusal"); //$NON-NLS-1$
        try
        {
            Path output = dir.resolve("x".repeat(300)); //$NON-NLS-1$
            params.put("outputPath", output.toString()); //$NON-NLS-1$

            String answer = new ConfigIoFacadeTool().execute(params);

            assertFalse("nothing was exported: " + answer, //$NON-NLS-1$
                answer.contains("exportVerified: true")); //$NON-NLS-1$
            assertTrue("the refusal opens with the wire error shape: " + answer, //$NON-NLS-1$
                answer.startsWith("**Error:**")); //$NON-NLS-1$
            assertTrue("the operation stays named: " + answer, answer.contains(operation)); //$NON-NLS-1$
            assertTrue("the reason stays in the report: " + answer, //$NON-NLS-1$
                answer.contains(REASON_START) && answer.contains(REASON_DETAIL)); //$NON-NLS-1$
            assertTrue("the failure kind stays: " + answer, //$NON-NLS-1$
                answer.contains("- failureKind: invalidOutputPath")); //$NON-NLS-1$
            assertFalse("the error branch does not carry the old Failed line: " + answer, //$NON-NLS-1$
                answer.contains("**Failed:**")); //$NON-NLS-1$
            assertTrue("FailureShape reads the report as a failure", FailureShape.looksFailed(answer)); //$NON-NLS-1$

            ToolCallResult shaped = McpRequestRouter.shapeResult(new ConfigIoFacadeTool(), params,
                answer, null, false);

            assertEquals("the MCP result is marked isError", Boolean.TRUE, shaped.getIsError()); //$NON-NLS-1$
            assertEquals("the refusal is one text block", 1, shaped.getContent().size()); //$NON-NLS-1$
            assertEquals("text", shaped.getContent().get(0).getType()); //$NON-NLS-1$
            assertEquals("the contained error report keeps its text", answer, //$NON-NLS-1$
                shaped.getContent().get(0).getText());
        }
        finally
        {
            Files.deleteIfExists(dir);
        }
    }
}
