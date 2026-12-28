/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.support.FailureShape;
import ru.aiedt.mcp.server.wire.MarkdownContainment;

/**
 * A pre-export scan that did not complete refuses the .cf export as an error, contains its
 * diagnostic, and keeps the report's own markup readable after the wire contains a failure.
 */
public class APreExportScanFailureIsAnErrorReportTest
{
    private static final String ORDINARY_FAILURE = "The project model could not be read."; //$NON-NLS-1$

    private static String refusalFor(String diagnostic)
    {
        ValidateForExportTool.ExportScan scan = new ValidateForExportTool.ExportScan(-1, 0,
            new ArrayList<Map<String, Object>>(), false, 25, diagnostic);
        return ConfigIoFacadeTool.preExportScanRefusal(scan.error);
    }

    @Test
    public void anUnfinishedScanRefusesInTheWireErrorShape()
    {
        String report = refusalFor(ORDINARY_FAILURE);

        assertTrue(report, report.startsWith("**Error:**")); //$NON-NLS-1$
        assertTrue(report, report.contains("export_configuration_to_cf")); //$NON-NLS-1$
        assertTrue("the caller has to learn that nothing was exported", //$NON-NLS-1$
            report.contains("not exported")); //$NON-NLS-1$
        assertTrue("the MCP router reads this shape as a failure", //$NON-NLS-1$
            FailureShape.looksFailed(report));
    }

    @Test
    public void anOrdinaryDiagnosticIsCarriedVerbatim()
    {
        String report = refusalFor(ORDINARY_FAILURE);

        assertTrue(report, report.contains(ORDINARY_FAILURE)); //$NON-NLS-1$
        assertTrue(report, report.contains("`validate_for_export`")); //$NON-NLS-1$
        assertTrue(report, report.contains("**skipValidation=true**")); //$NON-NLS-1$
    }

    @Test
    public void theDiagnosticIsContainedWithoutBreakingTheReportsOwnMarkup()
    {
        String diagnostic = ORDINARY_FAILURE + "\n# Details are unavailable."; //$NON-NLS-1$
        String report = refusalFor(diagnostic);

        assertTrue("a diagnostic line must not open report structure", //$NON-NLS-1$
            report.contains("\\# Details are unavailable.")); //$NON-NLS-1$
        assertFalse("raw diagnostic heading leaked into the report", //$NON-NLS-1$
            report.contains("\n# Details are unavailable.")); //$NON-NLS-1$
        assertEquals("a failed markdown answer is contained once by the wire", //$NON-NLS-1$
            report, MarkdownContainment.data(report));
    }
}
