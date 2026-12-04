/**
 * AI-EDT Ordinary Forms
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.session;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Pure, per-editor navigation state and view geometry. Never edits a snapshot or an editing session. */
public final class FormViewState
{
    private final Map<String, String> pages = new HashMap<>();
    private final Set<String> collapsed = new HashSet<>();
    private String selection;

    /** How far a caption line starts from the left and right edges, in form units. */
    private static final int CAPTION_INSET = 3;

    /** The caption line's top margin, so its text does not sit on the box's top edge. */
    private static final int CAPTION_TOP = 2;

    /** The caption line's height; a box shorter than this has to clip the line. */
    private static final int CAPTION_HEIGHT = 22;

    /** The user's unfiltered expansion preference; new nodes start expanded. */
    public boolean expanded(String id) { return !collapsed.contains(id); }

    public void expanded(String id, boolean expanded)
    {
        if (expanded) { collapsed.remove(id); }
        else { collapsed.add(id); }
    }

    /** A search shows the matches and their ancestor branches without changing navigation state. */
    public Set<String> visibleIds(List<FormSnapshot.Element> elements, String search)
    {
        String query = search.strip().toLowerCase(Locale.ROOT);
        Set<String> visible = new HashSet<>();
        collectVisible(elements, query, visible);
        return visible;
    }

    private static boolean collectVisible(List<FormSnapshot.Element> elements, String query, Set<String> visible)
    {
        boolean any = false;
        for (FormSnapshot.Element element : elements)
        {
            boolean descendant = collectVisible(element.children, query, visible);
            if (descendant || query.isEmpty() || containsText(element.name, query) || matchesCaption(element.title, query))
            {
                visible.add(element.id);
                any = true;
            }
        }
        return any;
    }

    private static boolean matchesCaption(Object caption, String query)
    {
        return caption instanceof Map<?, ?> translations ? translations.values().stream().anyMatch(text -> containsText(text, query))
            : containsText(caption, query);
    }

    private static boolean containsText(Object text, String query)
    {
        return text instanceof String words && words.toLowerCase(Locale.ROOT).contains(query);
    }

    /** Parent-relative x/y/width/height, with safe nonzero drawing dimensions. */
    public static int[] bounds(int[] box)
    {
        return new int[] {box[0], box[1], Math.max(1, box[2] - box[0]), Math.max(1, box[3] - box[1])};
    }
    /** Screen bounds for reveal/hit-test clients; scale is applied once after ancestor offsets. */
    public static int[] screenBounds(int[] box, int parentX, int parentY, double scale)
    {
        int[] bounds = bounds(box);
        return new int[] {(int)Math.round((parentX + bounds[0]) * scale),
            (int)Math.round((parentY + bounds[1]) * scale),
            (int)Math.round(bounds[2] * scale), (int)Math.round(bounds[3] * scale)};
    }

    /**
     * Where the schematic caption line sits inside an element's box, in the box's own
     * coordinates: inset 3 units each side and 2 from the top, on a line 22 units high. A box
     * shorter than the line takes the height it leaves, so the caption ends on the box's own
     * edge instead of running past it. Only the box's size is read, so neither the caption text
     * nor the render branch can move the line.
     *
     * @param box left, top, right, bottom of the element
     * @return x, y, width and height of the caption line, inside the box
     */
    public static int[] captionBounds(int[] box)
    {
        int width = Math.max(0, box[2] - box[0]);
        int height = Math.max(0, box[3] - box[1]);
        int inset = Math.min(CAPTION_INSET, width);
        int top = Math.min(CAPTION_TOP, height);
        return new int[] {inset, top, Math.max(0, width - 2 * inset),
            Math.max(0, Math.min(CAPTION_HEIGHT, height - top))};
    }
    /** Whether a point in the parent's coordinate system is inside the box. */
    public static boolean contains(int[] box, int x, int y)
    {
        return x >= box[0] && y >= box[1] && x < box[2] && y < box[3];
    }

    /** A dirty removed session remains visible until its user explicitly closes it. */
    public static boolean closeOnRemoval(boolean dirty) { return !dirty; }
    /** Finds scaled bounds in canvas content coordinates, independent of viewport scroll. */
    public static int[] contentBounds(List<FormSnapshot.Element> elements, String id, double scale)
    {
        return contentBounds(elements, id, scale, 0, 0);
    }
    private static int[] contentBounds(List<FormSnapshot.Element> elements, String id, double scale,
        int parentX, int parentY)
    {
        for (FormSnapshot.Element element : elements)
        {
            if (element.box == null) { continue; }
            if (java.util.Objects.equals(id, element.id)) { return screenBounds(element.box, parentX, parentY, scale); }
            int[] nested = contentBounds(element.children, id, scale,
                parentX + element.box[0], parentY + element.box[1]);
            if (nested != null) { return nested; }
        }
        return null;
    }

    public String selection() { return selection; }
    public void page(String panel, String page) { pages.put(panel, page); }
    public String page(String panel, List<FormSnapshot.Page> available)
    {
        String chosen = pages.get(panel);
        for (FormSnapshot.Page candidate : available)
        {
            if (candidate.name.equals(chosen)) { return chosen; }
        }
        String first = available.isEmpty() ? null : available.get(0).name;
        pages.put(panel, first);
        return first;
    }
    public boolean visible(String panel, List<FormSnapshot.Page> available, String page)
    {
        return page == null || java.util.Objects.equals(page, page(panel, available));
    }
    public void reveal(List<FormSnapshot.Element> elements, String id)
    {
        selection = id != null && find(elements, id, "root", true) ? id : null;
    }
    public void reconcile(List<FormSnapshot.Element> elements)
    {
        if (selection != null && !find(elements, selection, "root", false)) { selection = null; }
    }
    private boolean find(List<FormSnapshot.Element> elements, String id, String parent, boolean revealPage)
    {
        for (FormSnapshot.Element element : elements)
        {
            if (Objects.equals(element.id, id) || find(element.children, id, element.id, revealPage))
            {
                if (revealPage && element.page != null) { pages.put(parent, element.page); }
                return true;
            }
        }
        return false;
    }
}
