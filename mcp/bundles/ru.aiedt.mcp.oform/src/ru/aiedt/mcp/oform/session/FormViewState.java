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

    /** Where a panel's page strip starts below the panel's top edge, in form units: the row under the caption line. */
    public static final int PAGE_TAB_TOP = 24;

    /** The height of one page tab, in form units. */
    public static final int PAGE_TAB_HEIGHT = 26;

    /** The width of one page tab while the panel has room for it, in form units. */
    public static final int PAGE_TAB_WIDTH = 90;

    /** The width a page tab keeps even in a panel too narrow to share its width out, in form units. */
    public static final int PAGE_TAB_MIN_WIDTH = 24;

    /** The margin a command bar leaves above, below and before its items, in form units. */
    public static final int COMMAND_MARGIN = 2;

    /** The gap between two items of a command bar, in form units. */
    public static final int COMMAND_GAP = 2;

    /** What a command button adds on both sides of its text, in form units. */
    public static final int COMMAND_BUTTON_PADDING = 8;

    /** The narrowest command button, in form units. */
    public static final int COMMAND_BUTTON_MIN_WIDTH = 24;

    /** The place a separator takes between two items of a command bar, in form units. */
    public static final int COMMAND_SEPARATOR_WIDTH = 9;

    /**
     * The pages of a panel a reader can tell apart: named, not blank, and no two of one name -
     * case notwithstanding. A strip lists these and nothing else; a page without a name, or one
     * of two that share it, cannot be chosen and is not offered as if it could.
     *
     * @param pages the pages as the snapshot read them
     * @return the known pages, in their order
     */
    public static List<FormSnapshot.Page> knownPages(List<FormSnapshot.Page> pages)
    {
        List<FormSnapshot.Page> known = new java.util.ArrayList<>();
        for (FormSnapshot.Page page : pages)
        {
            if (page.name != null && !page.name.isBlank()
                && pages.stream().filter(other -> page.name.equalsIgnoreCase(other.name)).count() == 1)
            {
                known.add(page);
            }
        }
        return List.copyOf(known);
    }

    /**
     * Where the tabs of a panel's page strip sit in the panel's box, in the box's own
     * coordinates: one per known page, left to right from the left edge, on the row under the
     * caption line. A tab takes its full width while the box has room and shares the width out
     * when it has not, down to a minimum; past that the tabs run on and the drawing cuts them
     * off. Only the box's size is read.
     *
     * @param box left, top, right, bottom of the panel
     * @param tabs how many known pages the strip lists
     * @return x, y, width and height of every tab
     */
    public static int[][] pageTabs(int[] box, int tabs)
    {
        int[][] out = new int[Math.max(0, tabs)][];
        if (out.length == 0) { return out; }
        int width = Math.max(0, box[2] - box[0]);
        int tab = Math.max(PAGE_TAB_MIN_WIDTH, Math.min(PAGE_TAB_WIDTH, width / out.length));
        for (int i = 0; i < out.length; i++)
        {
            out[i] = new int[] {i * tab, PAGE_TAB_TOP, tab, PAGE_TAB_HEIGHT};
        }
        return out;
    }

    /**
     * The width a command button asks for: its text and the padding on both sides, never less
     * than the minimum.
     *
     * @param textWidth the width of the button's text, in form units
     * @return the width of the button
     */
    public static int commandButtonWidth(int textWidth)
    {
        return Math.max(COMMAND_BUTTON_MIN_WIDTH, Math.max(0, textWidth) + 2 * COMMAND_BUTTON_PADDING);
    }

    /**
     * Where the items of a command bar sit in the bar's box, in the box's own coordinates: left
     * to right in their recorded order, after the bar's margin, with a gap between neighbours
     * and the height the margin leaves. An item the bar has no room for keeps its place and runs
     * past the right edge, where the drawing cuts it off - the order is never changed to make
     * things fit.
     *
     * @param box left, top, right, bottom of the bar
     * @param widths the width each item asks for, in its recorded order
     * @return x, y, width and height of every item
     */
    public static int[][] commandBar(int[] box, int... widths)
    {
        int height = Math.max(1, Math.max(0, box[3] - box[1]) - 2 * COMMAND_MARGIN);
        int x = COMMAND_MARGIN;
        int[][] out = new int[widths.length][];
        for (int i = 0; i < widths.length; i++)
        {
            int width = Math.max(1, widths[i]);
            out[i] = new int[] {x, COMMAND_MARGIN, width, height};
            x += width + COMMAND_GAP;
        }
        return out;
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
