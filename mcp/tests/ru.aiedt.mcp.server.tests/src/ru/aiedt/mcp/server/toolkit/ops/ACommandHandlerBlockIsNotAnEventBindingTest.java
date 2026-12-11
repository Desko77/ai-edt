/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * A {@code <handlers>} block is not always an event-handler binding.
 * <p>
 * The event-handler check flags a binding without {@code <event>} because the platform dereferences
 * a null event target. But a form extension serializes its COMMAND handlers under the same element
 * name: {@code FormExtensionCommandHandlerContainer.handlers} is a list of {@code CommandHandlerExtension},
 * whose members are {@code <name>} and {@code <callType>} and no event, by design. Those blocks sit
 * inside the command's {@code <action>} and were reported as export-breakers on a healthy extension
 * form. A real event binding never sits inside an action.
 * </p>
 * <p>
 * The shapes below are the ones EDT's own form writer emits - taken from the form templates the
 * EDT installation ships, and from the command block of a managed form in this repository's
 * history - with the extension command container taken from the form model's own feature
 * declaration.
 * </p>
 */
public class ACommandHandlerBlockIsNotAnEventBindingTest
{
    private static final String FILE = "src/Catalogs/A/Forms/F/Form.form"; //$NON-NLS-1$

    /** The way EDT writes a healthy form-level event binding. */
    @Test
    public void aHealthyEventBindingIsNotAFinding()
    {
        String form = "  <handlers>\n" //$NON-NLS-1$
            + "    <event>OnCreateAtServer</event>\n" //$NON-NLS-1$
            + "    <name>OnCreateAtServer</name>\n" //$NON-NLS-1$
            + "  </handlers>\n"; //$NON-NLS-1$

        assertTrue(ValidateForExportTool.formFindings(form, FILE, "Catalog.A.Form.F").toString(), //$NON-NLS-1$
            ValidateForExportTool.formFindings(form, FILE, "Catalog.A.Form.F").isEmpty()); //$NON-NLS-1$
    }

    /** A form extension's command handler is not an event binding and is not flagged. */
    @Test
    public void anExtensionCommandHandlerIsNotAnEventBinding()
    {
        String form = "  <formCommands>\n" //$NON-NLS-1$
            + "    <name>Подтвердить</name>\n" //$NON-NLS-1$
            + "    <action xsi:type=\"form:FormExtensionCommandHandlerContainer\">\n" //$NON-NLS-1$
            + "      <handlers>\n" //$NON-NLS-1$
            + "        <name>Подтвердить</name>\n" //$NON-NLS-1$
            + "        <callType>Before</callType>\n" //$NON-NLS-1$
            + "      </handlers>\n" //$NON-NLS-1$
            + "    </action>\n" //$NON-NLS-1$
            + "  </formCommands>\n"; //$NON-NLS-1$

        assertTrue(ValidateForExportTool.formFindings(form, FILE, "Catalog.A.Form.F").toString(), //$NON-NLS-1$
            ValidateForExportTool.formFindings(form, FILE, "Catalog.A.Form.F").isEmpty()); //$NON-NLS-1$
    }

    /** A real event binding missing its event is still flagged, beside a command handler. */
    @Test
    public void aBindingWithoutAnEventIsStillFlagged()
    {
        String form = "  <formCommands>\n" //$NON-NLS-1$
            + "    <name>Подтвердить</name>\n" //$NON-NLS-1$
            + "    <action xsi:type=\"form:FormExtensionCommandHandlerContainer\">\n" //$NON-NLS-1$
            + "      <handlers>\n" //$NON-NLS-1$
            + "        <name>Подтвердить</name>\n" //$NON-NLS-1$
            + "        <callType>Before</callType>\n" //$NON-NLS-1$
            + "      </handlers>\n" //$NON-NLS-1$
            + "    </action>\n" //$NON-NLS-1$
            + "  </formCommands>\n" //$NON-NLS-1$
            + "  <handlers>\n" //$NON-NLS-1$
            + "    <name>OldHandler</name>\n" //$NON-NLS-1$
            + "  </handlers>\n"; //$NON-NLS-1$

        List<Map<String, Object>> findings = ValidateForExportTool.formFindings(form, FILE, //$NON-NLS-1$
            "Catalog.A.Form.F"); //$NON-NLS-1$

        assertEquals(1, findings.size());
        assertEquals("form-handler-no-event", findings.get(0).get("check")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("src/Catalogs/A/Forms/F/Form.form", findings.get(0).get("file")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A self-closing command action encloses nothing, so a binding after it is still read. */
    @Test
    public void aSelfClosingActionDoesNotSwallowTheNextBinding()
    {
        String form = "  <action xsi:type=\"form:FormCommandHandlerContainer\"/>\n" //$NON-NLS-1$
            + "  <handlers>\n" //$NON-NLS-1$
            + "    <name>OldHandler</name>\n" //$NON-NLS-1$
            + "  </handlers>\n"; //$NON-NLS-1$

        List<Map<String, Object>> findings = ValidateForExportTool.formFindings(form, FILE, null);

        assertEquals(1, findings.size());
        assertEquals("form-handler-no-event", findings.get(0).get("check")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An event written as an empty element is an empty event target, and stays a finding. */
    @Test
    public void anEmptyEventElementIsStillAFinding()
    {
        String form = "  <handlers>\n" //$NON-NLS-1$
            + "    <event/>\n" //$NON-NLS-1$
            + "    <name>Handler</name>\n" //$NON-NLS-1$
            + "  </handlers>\n"; //$NON-NLS-1$

        List<Map<String, Object>> findings = ValidateForExportTool.formFindings(form, FILE, null);

        assertEquals(1, findings.size());
        assertEquals("form-handler-no-event", findings.get(0).get("check")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
