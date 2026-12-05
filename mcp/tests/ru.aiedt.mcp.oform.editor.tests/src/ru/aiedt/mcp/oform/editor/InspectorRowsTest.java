/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import ru.aiedt.mcp.oform.editor.InspectorRows.Row;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.session.FormSnapshot;

/**
 * The rows of the inspector over the synthetic form. A binding stays inspectable: the row
 * shows the path exactly as the layout recorded it, uuid included, says whether every segment
 * resolved, and opens no edit - the binding is read here, never changed. The other rows keep
 * the values and the edits they had.
 */
public class InspectorRowsTest
{
    private static final String ARTICLE = "Объект.uuid:7a1f0c2e-5b6d-4e8f-9a0b-1c2d3e4f5a6b"; //$NON-NLS-1$

    private static final FormSnapshot SNAPSHOT = SchematicProbe.snapshot(
        SchematicProbe.fixture("fixtures/schematic-preview-form-v27.form"), LayoutNames.NONE); //$NON-NLS-1$

    /** An unresolved binding is kept as recorded, explained, and edits nothing. */
    @Test
    public void anUnresolvedBindingIsKeptAndExplainedWithoutAnEdit()
    {
        List<Row> rows = InspectorRows.of(SNAPSHOT, SchematicProbe.named(SNAPSHOT, "Артикул")); //$NON-NLS-1$
        assertEquals(List.of("Name", "Kind", "Id", "Render branch", "Page", "Data", "Binding", "Value type"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            rows.subList(0, 8).stream().map(Row::key).toList());
        Row data = row(rows, "Data"); //$NON-NLS-1$
        assertEquals("the uuid stays readable", ARTICLE, data.value()); //$NON-NLS-1$
        assertNull(data.action());
        Row binding = row(rows, "Binding"); //$NON-NLS-1$
        assertTrue(binding.value(), binding.value().startsWith("Unresolved")); //$NON-NLS-1$
        assertTrue(binding.value(), binding.value().contains("empty") && binding.value().contains("configuration")); //$NON-NLS-1$
        assertNull("a binding is not an edit of the preview", binding.action()); //$NON-NLS-1$
    }

    /** A resolved binding is marked so, and opens no edit either. */
    @Test
    public void aResolvedBindingIsMarkedResolved()
    {
        for (String name : List.of("Наименование", "ПризнакАктивен")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            List<Row> rows = InspectorRows.of(SNAPSHOT, SchematicProbe.named(SNAPSHOT, name));
            assertTrue(row(rows, "Binding").value(), row(rows, "Binding").value().startsWith("Resolved")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertNull(row(rows, "Binding").action()); //$NON-NLS-1$
        }
        List<Row> named = InspectorRows.of(SNAPSHOT, SchematicProbe.named(SNAPSHOT, "Наименование")); //$NON-NLS-1$
        assertEquals("Объект.Наименование", row(named, "Data").value()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An element that shows no data has its Data row and no Binding row. */
    @Test
    public void anElementWithoutABindingHasNoBindingRow()
    {
        List<Row> rows = InspectorRows.of(SNAPSHOT, SchematicProbe.named(SNAPSHOT, "НадписьНаименование")); //$NON-NLS-1$
        assertEquals("Not read", row(rows, "Data").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(row(rows, "Binding")); //$NON-NLS-1$
    }

    /** The form's rows and an element's other rows keep their values and their edits. */
    @Test
    public void theFormAndTheElementsKeepTheirRows()
    {
        List<Row> form = InspectorRows.of(SNAPSHOT, null);
        assertEquals(List.of("Title", "Width", "Height"), form.stream().map(Row::key).toList()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("title", form.get(0).action()); //$NON-NLS-1$
        assertEquals(String.valueOf(SNAPSHOT.title), form.get(0).value());
        assertNull(form.get(1).action());

        List<Row> button = InspectorRows.of(SNAPSHOT, SchematicProbe.named(SNAPSHOT, "КнопкаЗаписать")); //$NON-NLS-1$
        assertEquals("КнопкаЗаписать", row(button, "Name").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Button", row(button, "Kind").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Not read", row(button, "Data").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(row(button, "Binding")); //$NON-NLS-1$
        assertEquals("caption", row(button, "caption").action()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("tooltip", row(button, "tooltip").action()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Not read", row(button, "visible").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(row(button, "visible").action()); //$NON-NLS-1$
        assertEquals("Not measured for this kind", row(button, "readOnly").value()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Left 10, top 90, width 80, height 23", row(button, "Base geometry").value()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Row row(List<Row> rows, String key)
    {
        for (Row row : rows)
        {
            if (row.key().equals(key))
            {
                return row;
            }
        }
        return null;
    }
}
