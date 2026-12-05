/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

/** Page and selection state survives replacement snapshots without touching the session. */
public class FormViewStateTest
{
    private static FormSnapshot.Element element(String id, String page, List<FormSnapshot.Page> pages,
        List<FormSnapshot.Element> children)
    {
        return new FormSnapshot.Element("Panel", id, id, null, null, new int[] {10, 20, 90, 100}, page,
            null, null, List.of(), List.of(), pages, List.of(), children);
    }

    @Test
    public void pagesDefaultToFirstAndUnknownPagesAreNotSilentlyShown()
    {
        FormViewState state = new FormViewState();
        List<FormSnapshot.Page> pages = List.of(new FormSnapshot.Page("a", null), new FormSnapshot.Page("b", null));
        assertTrue(state.visible("root", pages, "a"));
        assertFalse(state.visible("root", pages, "b"));
        assertTrue(state.visible("root", pages, null));
        assertFalse(state.visible("root", pages, "missing"));
        state.page("root", "b");
        assertTrue(state.visible("root", pages, "b"));
        assertFalse(state.visible("root", pages, "a"));
        assertEquals("a", state.page("root", List.of(new FormSnapshot.Page("a", null))));
    }

    @Test
    public void filteringMatchesAnyCaptionOrNameAndKeepsSelectionAndSavedExpansion()
    {
        FormViewState state = new FormViewState();
        FormSnapshot.Element hit = new FormSnapshot.Element("Label", "hit", "InternalName",
            java.util.Map.of("en", "Quantity", "ru", "Количество"), null, null, null,
            null, null, List.of(), List.of(), List.of(), List.of(), List.of());
        FormSnapshot.Element other = element("other", "b", List.of(), List.of());
        FormSnapshot.Element parent = element("parent", "a", List.of(), List.of(hit, other));
        List<FormSnapshot.Element> roots = List.of(parent);
        state.reveal(roots, "other");
        state.expanded("parent", false);
        assertEquals(java.util.Set.of("parent", "hit"), state.visibleIds(roots, "  КОЛИЧЕСТВО  "));
        assertEquals(java.util.Set.of("parent", "hit"), state.visibleIds(roots, "internaln"));
        assertEquals("other", state.selection());
        assertEquals(java.util.Set.of("parent", "hit", "other"), state.visibleIds(roots, ""));
        state.reconcile(roots);
        assertEquals("other", state.selection());
        assertFalse(state.expanded("parent"));
    }

    @Test
    public void geometryCannotRewriteAnUnrecognizedOwnSizeSlot() throws Exception
    {
        String text = SessionProbe.fixture("fixtures/item-form-v27.form");
        var writer = ru.aiedt.mcp.oform.layout.LayoutEditor.over(ru.aiedt.mcp.oform.BraceTree.parse(text), "Catalog", "en");
        var added = writer.addElement("Label", "ProbeSize", null, null, new int[] {0, 0, 128, 24}, null, null, null);
        assertTrue(added.message, added.done);
        String ownWidth = "{2," + added.elementId + ",2,128}";
        String before = writer.text();
        String changed = before.replaceFirst("\\{0,\\R" + java.util.regex.Pattern.quote(ownWidth), "{99,\n" + ownWidth);
        assertNotEquals(before, changed);
        var layout = ru.aiedt.mcp.oform.layout.LayoutReader.readForEditor(ru.aiedt.mcp.oform.BraceTree.parse(changed), "Catalog");
        FormSnapshot snapshot = FormSnapshot.of(layout, "27", null);
        var element = FormEditorCommands.namedTarget(snapshot, added.elementId);
        assertEquals(FormSnapshot.AnchorState.BASE_GEOMETRY, element.anchors.get("right").state());
        assertFalse(element.anchors.get("right").editable());
        assertFalse(FormEditorCommands.canEditGeometry(element));
    }

    @Test
    public void nestedBoxesStayParentRelativeAndZoomIsAppliedOnce()
    {
        int[] panel = {100, 80, 400, 280};
        int[] child = {10, 20, 90, 60};
        assertArrayEquals(new int[] {10, 20, 80, 40}, FormViewState.bounds(child));
        assertArrayEquals(new int[] {165, 150, 120, 60}, FormViewState.screenBounds(child, panel[0], panel[1], 1.5));
        assertTrue(FormViewState.contains(child, 15, 25));
        assertFalse(FormViewState.contains(child, 100, 100));
        assertArrayEquals(new int[] {0, 0, 1, 1}, FormViewState.bounds(new int[] {0, 0, -1, -1}));
    }

    /**
     * The live fixture's label "Live text:" is 19 units high, while the schematic caption line
     * is 22: the line ran five units past the bottom edge. It now ends on that edge, and a short
     * caption in an equally short box gets the same placement.
     */
    @Test
    public void aCaptionFitsInsideAShorterLabelBox()
    {
        int[] liveLabel = {8, 58, 79, 77};
        int[] caption = FormViewState.captionBounds(liveLabel);
        assertEquals(3, caption[0]);
        assertEquals(2, caption[1]);
        assertEquals(65, caption[2]);
        assertEquals(17, caption[3]);
        assertEquals(19, caption[1] + caption[3]);
        int[] shortLabel = {8, 8, 37, 27};
        int[] shortCaption = FormViewState.captionBounds(shortLabel);
        assertEquals(23, shortCaption[2]);
        assertEquals(19, shortCaption[1] + shortCaption[3]);
    }

    /** A box tall enough for the whole line keeps it: a 24-unit button still gets 22 units. */
    @Test
    public void aCaptionKeepsItsFullLineWhereTheBoxIsTallEnough()
    {
        int[] button = {8, 109, 128, 133};
        assertArrayEquals(new int[] {3, 2, 114, 22}, FormViewState.captionBounds(button));
        int[] field = {87, 58, 557, 77};
        int[] caption = FormViewState.captionBounds(field);
        assertEquals(2 + 17, caption[1] + caption[3]);
    }

    /** A flat or narrow box clips the caption instead of letting it start outside the box. */
    @Test
    public void aCaptionNeverGrowsPastAFlatOrNarrowBox()
    {
        int[] flat = FormViewState.captionBounds(new int[] {0, 0, 50, 1});
        assertTrue(flat[1] + flat[3] <= 1);
        int[] narrow = FormViewState.captionBounds(new int[] {0, 0, 2, 8});
        assertTrue(narrow[0] + narrow[2] <= 2);
        assertTrue(narrow[1] + narrow[3] <= 8);
    }

    @Test
    public void revealUsesContentCoordinatesNotTheScrolledViewport()
    {
        FormSnapshot.Element child = element("child", null, List.of(), List.of());
        FormSnapshot.Element panel = element("panel", null, List.of(), List.of(child));
        assertArrayEquals(new int[] {30, 60, 120, 120},
            FormViewState.contentBounds(List.of(panel), "child", 1.5));
        assertNull(FormViewState.contentBounds(List.of(panel), "removed", 2));
    }

    @Test
    public void dirtyRemovalKeepsTheTerminalViewerInsteadOfSilentlyClosing()
    {
        assertFalse(FormViewState.closeOnRemoval(true));
        assertTrue(FormViewState.closeOnRemoval(false));
    }

    @Test
    public void revealingANestedSelectionSwitchesEachAncestorPage()
    {
        List<FormSnapshot.Page> pages = List.of(new FormSnapshot.Page("a", null), new FormSnapshot.Page("b", null));
        FormSnapshot.Element child = element("child", "b", List.of(), List.of());
        FormSnapshot.Element panel = element("panel", "b", pages, List.of(child));
        FormViewState state = new FormViewState();
        state.reveal(List.of(panel), "child");
        assertEquals("child", state.selection());
        assertEquals("b", state.page("root", pages));
        assertEquals("b", state.page("panel", pages));
        state.reconcile(List.of(element("child", "a", List.of(), List.of())));
        assertEquals("child", state.selection());
        state.reconcile(List.of());
        assertNull(state.selection());
    }

    /** A strip lists the pages a reader can tell apart, in their order, and nothing else. */
    @Test
    public void knownPagesKeepTheirOrderAndDropTheNamelessAndTheAmbiguous()
    {
        List<FormSnapshot.Page> pages = List.of(new FormSnapshot.Page("Общие", "General"),
            new FormSnapshot.Page(" ", null), new FormSnapshot.Page(null, null),
            new FormSnapshot.Page("Прочее", null), new FormSnapshot.Page("прочее", null),
            new FormSnapshot.Page("Основная", null));
        List<FormSnapshot.Page> known = FormViewState.knownPages(pages);
        assertEquals(List.of("Общие", "Основная"),
            known.stream().map(page -> page.name).toList());
        assertTrue(FormViewState.knownPages(List.of()).isEmpty());
    }

    /**
     * The page strip keeps the place it always had - the row under the caption line - and a tab
     * is as wide as it was while the panel has room; a narrow panel shares its width between the
     * tabs rather than pushing some of them out of sight.
     */
    @Test
    public void pageTabsKeepTheStripAndShareANarrowPanel()
    {
        int[][] wide = FormViewState.pageTabs(new int[] {10, 130, 400, 300}, 2);
        assertArrayEquals(new int[] {0, 24, 90, 26}, wide[0]);
        assertArrayEquals(new int[] {90, 24, 90, 26}, wide[1]);
        int[][] narrow = FormViewState.pageTabs(new int[] {0, 0, 100, 80}, 2);
        assertArrayEquals(new int[] {0, 24, 50, 26}, narrow[0]);
        assertArrayEquals(new int[] {50, 24, 50, 26}, narrow[1]);
        int[][] tiny = FormViewState.pageTabs(new int[] {0, 0, 30, 80}, 2);
        assertArrayEquals(new int[] {0, 24, 24, 26}, tiny[0]);
        assertEquals(FormViewState.PAGE_TAB_MIN_WIDTH, tiny[1][2]);
        assertEquals(0, FormViewState.pageTabs(new int[] {0, 0, 30, 80}, 0).length);
    }

    /**
     * A command bar lays its items out in their recorded order from its left edge, with a margin
     * around them and a gap between neighbours; an item the bar has no room for keeps its place
     * and runs past the right edge, where the drawing cuts it off.
     */
    @Test
    public void aCommandBarLaysItsItemsOutInOrderInsideTheBar()
    {
        assertEquals(24, FormViewState.commandButtonWidth(0));
        assertEquals(24, FormViewState.commandButtonWidth(3));
        assertEquals(40, FormViewState.commandButtonWidth(24));
        int[][] items = FormViewState.commandBar(new int[] {0, 340, 400, 364}, new int[] {9, 40, 24});
        assertArrayEquals(new int[] {2, 2, 9, 20}, items[0]);
        assertArrayEquals(new int[] {13, 2, 40, 20}, items[1]);
        assertArrayEquals(new int[] {55, 2, 24, 20}, items[2]);
        int[][] narrow = FormViewState.commandBar(new int[] {0, 340, 60, 364}, new int[] {9, 40, 24});
        assertArrayEquals("the overflow keeps its place", new int[] {13, 2, 40, 20}, narrow[1]);
        assertArrayEquals(new int[] {2, 2, 9, 1}, FormViewState.commandBar(new int[] {0, 0, 60, 4}, new int[] {9})[0]);
    }
}
