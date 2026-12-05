/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.List;

import ru.aiedt.mcp.oform.session.FormEditorCommands;
import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.FormSnapshot.Element;

/**
 * The rows of the property table for the form or for one selected element: what the snapshot
 * read, and for each row the edit it opens or {@code null} when the row is not editable. Pure
 * over the snapshot - opening an edit is the editor's work, and nothing here changes anything.
 * A binding is shown exactly as the layout records it and marked resolved or unresolved; it
 * opens no edit.
 */
final class InspectorRows
{
    /** One row: the property, the value as the table shows it, and the edit it opens, or {@code null}. */
    record Row(String key, String value, String action) { }

    /** What the Binding row says of a path that reads as names all the way. */
    static final String RESOLVED = "Resolved; the schematic shows it as the field's text."; //$NON-NLS-1$

    /** What the Binding row says of a path with a segment the layout records by id and nothing names. */
    static final String UNRESOLVED = "Unresolved: the layout names a member of this path by its id and the preview " //$NON-NLS-1$
        + "does not read the configuration, so the schematic field is empty. The binding is kept as recorded " //$NON-NLS-1$
        + "and is not changed by the preview."; //$NON-NLS-1$

    private InspectorRows() { }

    /**
     * The rows of the form ({@code element == null}) or of one element.
     *
     * @param snapshot the snapshot the editor shows
     * @param element the selected element, or {@code null} for the form itself
     * @return the rows in table order
     */
    static List<Row> of(FormSnapshot snapshot, Element element)
    {
        List<Row> rows = new ArrayList<>();
        if (element == null)
        {
            rows.add(new Row("Title", shown(snapshot.title), "title")); //$NON-NLS-1$ //$NON-NLS-2$
            rows.add(new Row("Width", shown(snapshot.width), null)); //$NON-NLS-1$
            rows.add(new Row("Height", shown(snapshot.height), null)); //$NON-NLS-1$
            return rows;
        }
        boolean writable = FormEditorCommands.namedTarget(snapshot, element.id) == element;
        add(rows, "Name", element.name); //$NON-NLS-1$
        add(rows, "Kind", element.kind); //$NON-NLS-1$
        add(rows, "Id", element.id); //$NON-NLS-1$
        add(rows, "Render branch", element.renderBranch); //$NON-NLS-1$
        add(rows, "Page", element.page); //$NON-NLS-1$
        add(rows, "Data", element.data); //$NON-NLS-1$
        if (element.data != null)
        {
            // The binding as recorded stays readable above; this says whether it reads as names,
            // and opens nothing: a binding is not changed from the preview.
            rows.add(new Row("Binding", element.bindingResolved ? RESOLVED : UNRESOLVED, null)); //$NON-NLS-1$
        }
        add(rows, "Value type", element.valueType); //$NON-NLS-1$
        String geometry = null;
        if (element.box != null)
        {
            String[] values = FormEditorCommands.geometryValues(element);
            geometry = "Left " + values[0] + ", top " + values[1] + ", width " + values[2] + ", height " + values[3]; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        rows.add(new Row("Base geometry", shown(geometry), //$NON-NLS-1$
            writable && FormEditorCommands.canEditGeometry(element) ? "box" : null)); //$NON-NLS-1$
        for (String edge : FormEditorCommands.EDGES)
        {
            FormSnapshot.Anchor anchor = element.anchors.get(edge);
            rows.add(new Row("Anchor: " + edge, anchorText(anchor), //$NON-NLS-1$
                writable && anchor != null && anchor.editable() ? edge : null));
        }
        for (String property : List.of("caption", "tooltip", "visible", "enabled", "font", "textColor", "backColor", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "borderColor", "readOnly", "alignment", "format", "handlers")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            Object value = "Not measured for this kind"; //$NON-NLS-1$
            String action = null;
            if (element.applicableProperties.contains(property))
            {
                value = "Not read"; //$NON-NLS-1$
                if (property.equals("caption")) { value = element.title; action = "caption"; } //$NON-NLS-1$ //$NON-NLS-2$
                if (property.equals("tooltip")) { value = element.tooltip; action = "tooltip"; } //$NON-NLS-1$ //$NON-NLS-2$
                if (property.equals("handlers")) //$NON-NLS-1$
                {
                    StringBuilder text = new StringBuilder();
                    for (FormSnapshot.Handler h : element.handlers)
                    {
                        text.append(h.event == null ? "Unmeasured event" : h.event).append(": ").append(h.procedure).append("; "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    }
                    value = text.length() == 0 ? "None read" : text; //$NON-NLS-1$
                }
            }
            rows.add(new Row(property, shown(value), writable ? action : null));
        }
        return rows;
    }

    /** The value as the table shows it: what was read, or {@code Not read} for {@code null}. */
    private static String shown(Object value)
    {
        return value == null ? "Not read" : String.valueOf(value); //$NON-NLS-1$
    }

    private static void add(List<Row> rows, String key, Object value)
    {
        rows.add(new Row(key, shown(value), null));
    }

    /** An edge's reading as the table and the anchor dialog show it. */
    static String anchorText(FormSnapshot.Anchor anchor)
    {
        if (anchor == null) { return "Not read"; } //$NON-NLS-1$
        String offset = anchor.offset() != null && anchor.offset() >= 0 ? "+" + anchor.offset() : String.valueOf(anchor.offset()); //$NON-NLS-1$
        return switch (anchor.state())
        {
            case UNREAD -> "Not read"; //$NON-NLS-1$
            case NONE -> "None (explicit)"; //$NON-NLS-1$
            case BASE_GEOMETRY -> "Base geometry (own " + anchor.targetEdge() + offset + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            case BOUND -> anchor.target() + "." + anchor.targetEdge() + offset; //$NON-NLS-1$
        };
    }
}
