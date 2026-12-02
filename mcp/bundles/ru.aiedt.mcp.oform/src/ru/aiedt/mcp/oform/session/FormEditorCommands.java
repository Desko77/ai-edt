/**
 * AI-EDT Ordinary Forms
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.session;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.aiedt.mcp.oform.session.FormEditingSession.Edit;
import ru.aiedt.mcp.oform.session.FormSnapshot.Element;
import ru.aiedt.mcp.oform.session.FormSnapshot.Page;

/** Translates editor actions by stable ID and explicit page into one guarded layout operation. */
public final class FormEditorCommands
{
    public static final List<String> EDGES = List.of("left", "top", "right", "bottom");
    private static final List<String> ADD_KINDS = List.of("Label", "Field", "Button");
    private static final String[] BOX_KEYS = {"left", "top", "right", "bottom"};

    private FormEditorCommands() { }

    public static List<String> kinds(FormEditingSession session)
    {
        List<String> writable = session.kindsForCreation();
        return ADD_KINDS.stream().filter(writable::contains).toList();
    }

    /** The user's numbers are in parent-relative form units, not scaled pixels. */
    public static int[] box(String... numbers)
    {
        int left = Integer.parseInt(numbers[0].strip());
        int top = Integer.parseInt(numbers[1].strip());
        int width = Integer.parseInt(numbers[2].strip());
        int height = Integer.parseInt(numbers[3].strip());
        if (width < 0 || height < 0) { throw new IllegalArgumentException("Width and height cannot be negative."); }
        return new int[] {left, top, Math.addExact(left, width), Math.addExact(top, height)};
    }

    public static String[] geometryValues(Element element)
    {
        int[] box = element.box;
        return new String[] {Integer.toString(box[0]), Integer.toString(box[1]),
            Long.toString((long)box[2] - box[0]), Long.toString((long)box[3] - box[1])};
    }

    private static boolean validBox(int[] box)
    {
        if (box == null || box.length != 4) { return false; }
        long width = (long)box[2] - box[0];
        long height = (long)box[3] - box[1];
        return width >= 0 && width <= Integer.MAX_VALUE && height >= 0 && height <= Integer.MAX_VALUE;
    }

    private static Map<String, String> boxArguments(int[] box)
    {
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i < BOX_KEYS.length; i++) { args.put(BOX_KEYS[i], Integer.toString(box[i])); }
        return args;
    }

    /** Refuse a missing or ambiguous identity, including ambiguity in the writer's name lookup. */
    public static Element namedTarget(FormSnapshot shown, String id)
    {
        if (id == null || "0".equals(id)) { return null; }
        Element target = null;
        for (Element candidate : shown.allElements)
        {
            if (id.equals(candidate.id))
            {
                if (target != null) { return null; }
                target = candidate;
            }
        }
        if (target == null || target.name == null || target.name.isBlank()) { return null; }
        String name = target.name;
        return shown.allElements.stream().filter(e -> name.equalsIgnoreCase(e.name)).count() == 1 ? target : null;
    }

    /** A null parent ID means the form itself. An unnamed or ambiguous page is never writable. */
    public static List<Page> pages(FormSnapshot shown, String parentId)
    {
        Element parent = namedTarget(shown, parentId);
        List<Page> pages = parentId == null ? shown.pages
            : parent != null && "Panel".equals(parent.kind) ? parent.pages : List.of();
        return pages.stream().filter(p -> p.name != null && !p.name.isBlank()
            && pages.stream().filter(other -> p.name.equalsIgnoreCase(other.name)).count() == 1).toList();
    }

    public static Edit add(FormEditingSession session, FormSnapshot shown, String parentId, String page, String kind,
        String name, String caption, String path, int[] box)
    {
        if (page == null || pages(shown, parentId).stream().noneMatch(p -> page.equals(p.name)))
        {
            return Edit.refused("Choose a named page of the selected destination.");
        }
        if (!kinds(session).contains(kind) || name == null || name.isBlank())
        {
            return Edit.refused("Choose an element kind and enter its name.");
        }
        if (!validBox(box) || box[0] == box[2] || box[1] == box[3])
        {
            return Edit.refused("Width and height must be positive, and the box must fit in the integer range.");
        }
        Map<String, String> args = boxArguments(box);
        args.put("type", kind);
        args.put("name", name.strip());
        args.put("page", page);
        if (parentId != null) { args.put("parent", namedTarget(shown, parentId).name); }
        if (caption != null && !caption.isBlank() && !"Field".equals(kind)) { args.put("caption", caption); }
        if (path != null && !path.isBlank())
        {
            if (!"Field".equals(kind)) { return Edit.refused("Only a field can take a data path here."); }
            // The existing writer resolves the path again against the guarded draft.
            args.put("data", path);
        }
        return session.editFromSnapshot(shown, "add_element", args);
    }

    public static boolean canEditGeometry(Element element)
    {
        if (element == null || element.box == null) { return false; }
        // The layout writer can also update self-relative offsets on these two edges.
        for (String edge : List.of("bottom", "right"))
        {
            FormSnapshot.Anchor anchor = element.anchors.get(edge);
            if (anchor == null || anchor.state() == FormSnapshot.AnchorState.UNREAD
                || (anchor.state() == FormSnapshot.AnchorState.BASE_GEOMETRY && !anchor.editable()))
            {
                return false;
            }
        }
        return true;
    }

    public static Edit geometry(FormEditingSession session, FormSnapshot shown, String id, String... numbers)
    {
        try
        {
            return geometry(session, shown, id, box(numbers));
        }
        catch (IllegalArgumentException | ArithmeticException e)
        {
            return Edit.refused("Enter four integers with nonnegative dimensions and edges within the integer range.");
        }
    }

    public static Edit geometry(FormEditingSession session, FormSnapshot shown, String id, int[] box)
    {
        Element element = namedTarget(shown, id);
        if (!canEditGeometry(element))
        {
            return Edit.refused("The base box or its size anchors could not be read safely.");
        }
        if (!validBox(box)) { return Edit.refused("The box is outside the editable range."); }
        Map<String, String> args = boxArguments(box);
        args.put("property", "box");
        args.put("elementName", element.name);
        return session.editFromSnapshot(shown, "set_property", args);
    }

    public static Edit text(FormEditingSession session, FormSnapshot shown, String id, String property, String value)
    {
        if (id == null && "title".equals(property))
        {
            return session.editFromSnapshot(shown, "set_property", Map.of("property", property, "value", value));
        }
        Element element = namedTarget(shown, id);
        if (element == null || !List.of("caption", "tooltip").contains(property)
            || !element.applicableProperties.contains(property))
        {
            return Edit.refused("This element does not have an editable text property here.");
        }
        return session.editFromSnapshot(shown, "set_property", Map.of("elementName", element.name,
            "property", property, "value", value));
    }

    /** Values accepted by the anchor writer, limited to uniquely named siblings on a known page. */
    public static List<String> anchorTargets(FormSnapshot shown, String id)
    {
        List<String> targets = new ArrayList<>(List.of("form", "none"));
        Element element = namedTarget(shown, id);
        if (element == null || element.page == null) { return targets; }
        List<Element> siblings = siblingsOf(shown.elements, id);
        if (siblings == null) { return targets; }
        for (Element other : siblings)
        {
            if (element != other && element.page.equals(other.page) && namedTarget(shown, other.id) == other)
            {
                for (String edge : EDGES) { targets.add(other.name + "." + edge); }
            }
        }
        return targets;
    }

    private static List<Element> siblingsOf(List<Element> elements, String id)
    {
        for (Element element : elements)
        {
            if (id.equals(element.id)) { return elements; }
            List<Element> nested = siblingsOf(element.children, id);
            if (nested != null) { return nested; }
        }
        return null;
    }

    public static Edit anchor(FormEditingSession session, FormSnapshot shown, String id, String edge, String target,
        String offset)
    {
        Element element = namedTarget(shown, id);
        FormSnapshot.Anchor current = element == null ? null : element.anchors.get(edge);
        if (current == null || !current.editable())
        {
            return Edit.refused("This edge was not read in a form the editor can change safely.");
        }
        if (!anchorTargets(shown, id).contains(target)) { return Edit.refused("Choose a supported anchor target."); }
        int amount;
        try
        {
            amount = "none".equals(target) ? 0 : Integer.parseInt(offset.strip());
        }
        catch (NumberFormatException e)
        {
            return Edit.refused("Enter a whole-number offset.");
        }
        return session.editFromSnapshot(shown, "set_property", Map.of("elementName", element.name,
            "property", "anchor", "edge", edge, "value", target, "offset", Integer.toString(amount)));
    }
}
