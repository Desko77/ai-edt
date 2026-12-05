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

    /** The height of one page tab where the free area is tall enough, in form units. */
    public static final int PAGE_TAB_HEIGHT = 26;

    /** The width of one page tab while the panel has room for it, in form units. */
    public static final int PAGE_TAB_WIDTH = 90;

    /**
     * The narrowest tab worth a caption, in form units. Below it a tab shows an ellipsis where
     * the page's name should be, and the one cell stepping through the pages is the better offer.
     */
    public static final int PAGE_TAB_MIN_WIDTH = 48;

    /** The shortest tab a caption fits in, in form units. */
    public static final int PAGE_TAB_MIN_HEIGHT = 16;

    /** The narrowest area that still takes the one cell stepping through a panel's pages, in form units. */
    public static final int PAGE_PAGER_MIN_WIDTH = 24;

    /** The shortest area that still takes the one cell stepping through a panel's pages, in form units. */
    public static final int PAGE_PAGER_MIN_HEIGHT = 12;

    /**
     * How far a strip keeps off the panel's edges, in form units: the width of the frame a
     * selected panel draws inside them, so no cell of the strip is ever cut off by that frame.
     */
    public static final int PAGE_STRIP_MARGIN = 2;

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
     * Whether two rectangles share area. Edges that touch or cross outside share none: a cell
     * laid exactly along a control's edge does not lie over it.
     *
     * @param a x, y, width, height of the first
     * @param b x, y, width, height of the second, in the same coordinates
     * @return whether they share area
     */
    public static boolean sharesArea(int[] a, int[] b)
    {
        return a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3];
    }

    /**
     * The largest rectangle inside a box that shares no area with any of the occupant boxes -
     * the free area a panel leaves to something that must not lie over its controls. Only the
     * box's size is read; the occupants and the answer are in the box's own coordinates, the
     * ones the layout stores an element's children in. An occupant outside the box or flat
     * holds no place; one reaching past the box is cut at its edge. Among rectangles of one
     * area the topmost is taken, then the leftmost, then the widest.
     *
     * @param box left, top, right, bottom of the panel
     * @param occupants left, top, right, bottom of what must stay uncovered
     * @return x, y, width and height of the free area, or {@code null} when none is left
     */
    public static int[] freeArea(int[] box, List<int[]> occupants)
    {
        int width = Math.max(0, box[2] - box[0]);
        int height = Math.max(0, box[3] - box[1]);
        if (width <= 0 || height <= 0) { return null; }
        // the free area's edges can only lie on the box's edges or on an occupant's, so the
        // strips between consecutive edges are the units to weigh
        java.util.TreeSet<Integer> xs = new java.util.TreeSet<>(java.util.List.of(0, width));
        java.util.TreeSet<Integer> ys = new java.util.TreeSet<>(java.util.List.of(0, height));
        List<int[]> taken = new java.util.ArrayList<>();
        for (int[] occupant : occupants)
        {
            int left = Math.max(0, occupant[0]);
            int top = Math.max(0, occupant[1]);
            int right = Math.min(width, occupant[2]);
            int bottom = Math.min(height, occupant[3]);
            if (right <= left || bottom <= top) { continue; }
            taken.add(new int[] {left, top, right - left, bottom - top});
            xs.add(left);
            xs.add(right);
            ys.add(top);
            ys.add(bottom);
        }
        Integer[] x = xs.toArray(new Integer[0]);
        Integer[] y = ys.toArray(new Integer[0]);
        int columns = x.length - 1;
        int rows = y.length - 1;
        boolean[][] free = new boolean[rows][columns];
        for (int row = 0; row < rows; row++)
        {
            for (int column = 0; column < columns; column++)
            {
                int[] cell = new int[] {x[column], y[row], x[column + 1] - x[column], y[row + 1] - y[row]};
                free[row][column] = true;
                for (int[] area : taken)
                {
                    if (sharesArea(cell, area)) { free[row][column] = false; break; }
                }
            }
        }
        // every band of rows against every run of columns clear through the whole band: the
        // largest of those rectangles is the free area
        int[] best = null;
        long bestArea = 0;
        for (int top = 0; top < rows; top++)
        {
            boolean[] clear = new boolean[columns];
            java.util.Arrays.fill(clear, true);
            for (int bottom = top; bottom < rows; bottom++)
            {
                for (int column = 0; column < columns; column++) { clear[column] &= free[bottom][column]; }
                int from = -1;
                for (int column = 0; column <= columns; column++)
                {
                    boolean in = column < columns && clear[column];
                    if (in && from < 0) { from = column; }
                    else if (!in && from >= 0)
                    {
                        int[] candidate = new int[] {x[from], y[top], x[column] - x[from], y[bottom + 1] - y[top]};
                        long area = (long) candidate[2] * candidate[3];
                        if (area > bestArea || area == bestArea && earlier(candidate, best))
                        {
                            bestArea = area;
                            best = candidate;
                        }
                        from = -1;
                    }
                }
            }
        }
        return best;
    }

    /** Whether a candidate of the area held is taken in its place: it is as high, or as high and further left, or as high, as left and wider. */
    private static boolean earlier(int[] candidate, int[] held)
    {
        return held == null || candidate[1] < held[1]
            || candidate[1] == held[1] && (candidate[0] < held[0] || candidate[0] == held[0] && candidate[2] > held[2]);
    }

    /**
     * How a panel offers its known pages on the schematic, over no control and never outside
     * the panel - the stored coordinates are read, never moved.
     * <p>
     * The strip keeps {@link #PAGE_STRIP_MARGIN} off the panel's edges, the width of the frame
     * a selected panel draws inside them. A tab per page goes under the left edge, on the first
     * row deep enough that no control lies in it; the tabs share the width out while each keeps
     * a readable one. Where no such row exists, the largest free area takes them. Where even
     * that leaves a tab without a readable width or height, one cell in the free area steps
     * through the pages, so the last page stays reachable. Where no free area can take that
     * cell, nothing is offered.
     * </p>
     *
     * @param box left, top, right, bottom of the panel
     * @param occupants left, top, right, bottom of the panel's controls on every page, as the
     *        layout stores them: relative to the panel's own top-left corner
     * @param pages how many known pages the panel has
     * @return the strip: a cell per page, one cell stepping through them, or nothing
     */
    public static PageStrip pageStrip(int[] box, List<int[]> occupants, int pages)
    {
        if (pages < 2) { return PageStrip.NONE; }
        occupants = held(occupants);
        int left = PAGE_STRIP_MARGIN;
        int top = PAGE_STRIP_MARGIN;
        int width = box[2] - box[0] - 2 * PAGE_STRIP_MARGIN;
        int height = box[3] - box[1] - 2 * PAGE_STRIP_MARGIN;
        if (width <= 0 || height <= 0) { return PageStrip.NONE; }
        int bottom = top + height;
        int tab = Math.min(PAGE_TAB_WIDTH, width / pages);
        if (tab >= PAGE_TAB_MIN_WIDTH)
        {
            for (int at = top; at + PAGE_TAB_MIN_HEIGHT <= bottom; at++)
            {
                int room = freeDepth(occupants, left, left + pages * tab, at, bottom);
                if (room >= PAGE_TAB_MIN_HEIGHT)
                {
                    return new PageStrip(true, false, cells(left, at, tab, Math.min(PAGE_TAB_HEIGHT, room), pages));
                }
            }
        }
        // the free area is weighed inside the margin, from that area's own corner, so the
        // controls are named from the same corner and the answer is moved back
        List<int[]> inside = new java.util.ArrayList<>(occupants.size());
        for (int[] occupant : occupants)
        {
            inside.add(new int[] {occupant[0] - left, occupant[1] - top, occupant[2] - left, occupant[3] - top});
        }
        int[] free = freeArea(new int[] {0, 0, width, height}, inside);
        if (free == null) { return PageStrip.NONE; }
        free[0] += left;
        free[1] += top;
        int pocketTab = Math.min(PAGE_TAB_WIDTH, free[2] / pages);
        int pocketHeight = Math.min(PAGE_TAB_HEIGHT, free[3]);
        if (pocketTab >= PAGE_TAB_MIN_WIDTH && pocketHeight >= PAGE_TAB_MIN_HEIGHT)
        {
            return new PageStrip(true, false, cells(free[0], free[1], pocketTab, pocketHeight, pages));
        }
        if (free[2] >= PAGE_PAGER_MIN_WIDTH && free[3] >= PAGE_PAGER_MIN_HEIGHT)
        {
            return new PageStrip(true, true, new int[][] {{free[0], free[1], Math.min(PAGE_TAB_WIDTH, free[2]), pocketHeight}});
        }
        return PageStrip.NONE;
    }

    /**
     * The area every control holds, as the drawing draws it: a box that is flat or inverted is
     * a unit wide and high from its top-left corner, never nothing.
     */
    private static List<int[]> held(List<int[]> boxes)
    {
        List<int[]> held = new java.util.ArrayList<>(boxes.size());
        for (int[] box : boxes)
        {
            int left = Math.min(box[0], box[2]);
            int top = Math.min(box[1], box[3]);
            held.add(new int[] {left, top, Math.max(left + 1, Math.max(box[0], box[2])), Math.max(top + 1, Math.max(box[1], box[3]))});
        }
        return held;
    }

    /**
     * How far down from a row a band of the panel stays free of its occupants: zero when an
     * occupant lies over the row itself, else the distance to the nearest occupant below or to
     * the band's bottom, whichever is nearer. An occupant beside the band does not count.
     */
    private static int freeDepth(List<int[]> occupants, int left, int right, int top, int bottom)
    {
        int depth = bottom - top;
        for (int[] occupant : occupants)
        {
            if (occupant[0] >= right || occupant[2] <= left) { continue; }
            if (occupant[1] <= top && occupant[3] > top) { return 0; }
            if (occupant[1] > top) { depth = Math.min(depth, occupant[1] - top); }
        }
        return depth;
    }
    private static int[][] cells(int left, int top, int width, int height, int count)
    {
        int[][] cells = new int[count][];
        for (int i = 0; i < count; i++)
        {
            cells[i] = new int[] {left + i * width, top, width, height};
        }
        return cells;
    }

    /**
     * What a panel offers its pages on the schematic. The cells are in the panel's own
     * coordinates, the ones its controls are stored in.
     */
    public static final class PageStrip
    {
        /** Nothing is offered: the panel has no free area for a tab or for the stepping cell. */
        public static final PageStrip NONE = new PageStrip(false, false, new int[0][]);

        /** Whether anything is offered at all. */
        public final boolean shown;

        /** Whether one cell steps through the pages instead of a tab standing for each. */
        public final boolean pager;

        /** x, y, width and height of every cell. */
        public final int[][] cells;

        PageStrip(boolean shown, boolean pager, int[][] cells)
        {
            this.shown = shown;
            this.pager = pager;
            this.cells = cells;
        }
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
