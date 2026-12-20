/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.ConfigIoFacadeTool;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolCallResult;

/**
 * A pre-export scan refusal reaches an MCP client as a failed text answer, with its own report
 * markup intact after the router's containment pass.
 */
public class APreExportScanFailureIsAnMcpErrorTest
{
    @Test
    public void theRouterMarksTheRefusalAndKeepsTheReportMarkup()
    {
        String report = ConfigIoFacadeTool.preExportScanRefusal(
            "The project model could not be read."); //$NON-NLS-1$

        ToolCallResult shaped = McpRequestRouter.shapeResult(new ConfigIoFacadeTool(),
            new LinkedHashMap<String, String>(), report, null, false);

        assertEquals(Boolean.TRUE, shaped.getIsError());
        assertEquals("a refusal travels as a text block", 1, shaped.getContent().size()); //$NON-NLS-1$
        assertEquals("text", shaped.getContent().get(0).getType()); //$NON-NLS-1$
        assertEquals("the failed Markdown answer must survive containment unchanged", //$NON-NLS-1$
            report, shaped.getContent().get(0).getText());
        assertTrue(shaped.getContent().get(0).getText().startsWith("**Error:**")); //$NON-NLS-1$
    }
}
