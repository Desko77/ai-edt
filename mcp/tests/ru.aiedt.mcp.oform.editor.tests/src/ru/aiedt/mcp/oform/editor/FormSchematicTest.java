/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.draw2d.ColorConstants;
import org.eclipse.draw2d.Figure;
import org.eclipse.draw2d.IFigure;
import org.eclipse.draw2d.Label;
import org.eclipse.draw2d.LineBorder;
import org.eclipse.draw2d.MouseEvent;
import org.eclipse.draw2d.geometry.Insets;
import org.eclipse.draw2d.geometry.Rectangle;
import org.eclipse.swt.graphics.Image;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.FormViewState;

/**
 * The schematic's figure tree on a synthetic form: a panel whose pages are known and whose
 * designer put a control where a strip would like to lie, a command bar whose items are a
 * separator named like a button, a button and a submenu. The tree is built the way the editor
 * builds it and driven the way the editor's canvas drives it: a hidden canvas dispatches the
 * presses, and every report the tree makes reaches a recording host and nothing else. There is
 * no session in reach of a press - that is the proof that navigating writes nothing.
 * <p>
 * A strip of a panel never lies over a control, on any page; where a tab per page would not fit
 * or would shrink past reading, one cell steps through the pages, so the last page stays
 * reachable; where nothing fits, nothing is drawn and the controls answer for themselves.
 * </p>
 * <p>
 * Every form here is synthetic. The first, {@code schematic-preview-form-v27.form}, is the
 * ordinary-forms tests' own {@code item-form-v27.form}, composed further with the core
 * bundle's layout editor and nothing else: a label where a strip would like to lie, a submenu
 * on the command bar, and a field bound to a form attribute; the two ids of that submenu are
 * fresh on every composition. The other files are that form with the layout editor's changes
 * applied once - a page added, a box narrowed, a control spread over its panel, the bar
 * emptied - or, for two pages of one name the editor refuses to make, with the page's name
 * replaced in the text. They are read here through the session's own public reading,
 * {@code FormSnapshot.read}; this fragment sees no other package of the core bundle.
 * </p>
 */
public class FormSchematicTest
{
    private static final List<String> PAGE_TITLES = List.of("Общие", "Прочее"); //$NON-NLS-1$ //$NON-NLS-2$

    private static SchematicProbe probe;

    private static FormSnapshot snapshot;

    @BeforeClass
    public static void aHiddenCanvasAndTheSyntheticForm()
    {
        probe = new SchematicProbe();
        snapshot = SchematicProbe.form("schematic-preview-form-v27.form"); //$NON-NLS-1$
    }

    @AfterClass
    public static void theCanvasGoes()
    {
        if (probe != null)
        {
            probe.close();
        }
    }

    /**
     * The strip takes the first row under the panel's left edge that no control lies in, so a
     * press on the control that sits where a strip would like to be reaches the control, and a
     * press on a tab switches the page in the view state alone: no selection, no drag, no page
     * of the form's root, and not one stored coordinate moved.
     */
    @Test
    public void pageTabsAvoidTheControlsAndStillSwitchThePage()
    {
        FormViewState view = new FormViewState();
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(snapshot, view, form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        FormSnapshot.Element panelElement = SchematicProbe.named(snapshot, "Панель1"); //$NON-NLS-1$
        List<Label> tabs = stripCells(panel);
        assertEquals(PAGE_TITLES, tabs.stream().map(Label::getText).toList());
        assertOverNoControl(panel, tabs, panelElement);
        assertTrue("the panel's own name gives way to its pages", captions(panel).isEmpty()); //$NON-NLS-1$
        assertTrue("a panel whose strip is drawn is offered no list", FormSchematic.pagesWithoutRoom(panelElement).isEmpty()); //$NON-NLS-1$

        IFigure under = host.figures.get("20"); //$NON-NLS-1$
        Rectangle box = under.getBounds();
        int x = box.x + box.width / 2;
        int y = box.y + box.height / 2;
        assertSame("the control answers the pointer where it lies", under, //$NON-NLS-1$
            SchematicProbe.root(form).findMouseEventTargetAt(x, y));
        probe.press(x, y);
        assertEquals(List.of("select:ПодВкладками", "release"), host.calls); //$NON-NLS-1$
        assertEquals("Общие", view.page(panelElement.id, panelElement.pages)); //$NON-NLS-1$

        Recording switched = new Recording();
        Figure again = SchematicProbe.form();
        switched.populate(snapshot, view, again);
        probe.show(again);
        Label second = stripCells((Figure) switched.figures.get("15")).get(1); //$NON-NLS-1$
        Rectangle tab = second.getBounds();
        assertSame(second, SchematicProbe.root(again).findMouseEventTargetAt(tab.x + tab.width / 2, tab.y + tab.height / 2));
        probe.press(tab.x + tab.width / 2, tab.y + tab.height / 2);
        assertEquals("nothing but the switch is reported", List.of("page"), switched.calls); //$NON-NLS-1$
        assertEquals("Прочее", view.page(panelElement.id, panelElement.pages)); //$NON-NLS-1$
        assertEquals("a panel's page is not the form's root page", "Основная", view.page("root", snapshot.pages)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull("pressing a tab selects nothing", view.selection()); //$NON-NLS-1$
        assertArrayEquals(new int[] {10, 26, 150, 46}, SchematicProbe.named(snapshot, "ПодВкладками").box); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(10, snapshot.allElements.size());

        Recording redrawn = new Recording();
        Figure after = SchematicProbe.form();
        redrawn.populate(snapshot, view, after);
        probe.show(after);
        List<Label> marked = stripCells((Figure) redrawn.figures.get("15")); //$NON-NLS-1$
        assertFalse(marked.get(0).isOpaque());
        assertTrue("the chosen page is visibly selected", marked.get(1).isOpaque()); //$NON-NLS-1$
        assertSame(ColorConstants.blue, ((LineBorder) marked.get(1).getBorder()).getColor());
        IFigure flag = redrawn.figures.get("16"); //$NON-NLS-1$
        assertTrue("the content is the chosen page's", flag != null && !redrawn.figures.containsKey("20")); //$NON-NLS-1$
        assertOverNoControl((Figure) redrawn.figures.get("15"), marked, panelElement); //$NON-NLS-1$
    }

    /**
     * Where three tabs of their full width fit under the panel's left edge, the last tab lies
     * inside the panel as much as the first, and pressing it shows the last page.
     */
    @Test
    public void aStripThatFitsKeepsItsLastTabInsideThePanel()
    {
        FormSnapshot three = SchematicProbe.form("schematic-three-pages-wide-form-v27.form"); //$NON-NLS-1$
        FormViewState view = new FormViewState();
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(three, view, form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        List<Label> tabs = stripCells(panel);
        assertEquals(List.of("Общие", "Прочее", "Третья"), tabs.stream().map(Label::getText).toList()); //$NON-NLS-1$
        assertOverNoControl(panel, tabs, SchematicProbe.named(three, "Панель1")); //$NON-NLS-1$
        Rectangle inside = panel.getBounds().getShrinked(new Insets(1, 1, 1, 1));
        for (Label tab : tabs)
        {
            assertTrue("every tab lies inside its panel: " + tab.getBounds(), inside.contains(tab.getBounds())); //$NON-NLS-1$
        }
        assertTrue("the tabs are wide enough to read", tabs.get(0).getBounds().width >= FormViewState.PAGE_TAB_MIN_WIDTH); //$NON-NLS-1$

        Rectangle last = tabs.get(2).getBounds();
        probe.press(last.x + last.width / 2, last.y + last.height / 2);
        assertEquals(List.of("page"), host.calls); //$NON-NLS-1$
        assertEquals("Третья", view.page(SchematicProbe.named(three, "Панель1").id, SchematicProbe.named(three, "Панель1").pages)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Three pages in fifty units leave sixteen a tab, past reading: one cell steps through the
     * pages instead. It lies inside the panel and over no control, each press shows the next
     * page, the last page is reached, and after it the first one again.
     */
    @Test
    public void aNarrowPanelStepsThroughItsPagesUpToTheLastOne()
    {
        FormSnapshot three = SchematicProbe.form("schematic-three-pages-narrow-form-v27.form"); //$NON-NLS-1$
        FormSnapshot.Element panelElement = SchematicProbe.named(three, "Панель1"); //$NON-NLS-1$
        FormViewState view = new FormViewState();
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(three, view, form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        List<Label> cells = stripCells(panel);
        assertEquals("one cell steps through the pages", 1, cells.size()); //$NON-NLS-1$
        assertTrue("a panel with the stepping cell is offered no list", FormSchematic.pagesWithoutRoom(panelElement).isEmpty()); //$NON-NLS-1$
        assertTrue("the cell lies inside its panel", panel.getBounds().getShrinked(new Insets(1, 1, 1, 1)).contains(cells.get(0).getBounds())); //$NON-NLS-1$
        assertOverNoControl(panel, cells, panelElement);
        assertEquals("Общие", view.page(panelElement.id, panelElement.pages)); //$NON-NLS-1$

        assertEquals("Прочее", pressTheCell(panel, host, view, panelElement, three)); //$NON-NLS-1$
        assertEquals("Третья", pressTheCell(panel, host, view, panelElement, three)); //$NON-NLS-1$
        assertEquals("and after the last page the first one again", "Общие", pressTheCell(panel, host, view, panelElement, three)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Основная", view.page("root", three.pages)); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(new int[] {10, 26, 150, 46}, SchematicProbe.named(three, "ПодВкладками").box); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A panel a control fills to its edges has no free zone: nothing is drawn over the control,
     * the panel keeps its name, the control answers the pointer where a strip would have lain,
     * and the page still changes through the tree, which reveals the page of the element chosen.
     */
    @Test
    public void aPanelWithoutRoomDrawsNothingOverItsControls()
    {
        FormSnapshot full = SchematicProbe.form("schematic-covered-panel-form-v27.form"); //$NON-NLS-1$
        assertArrayEquals("the fixture's control fills its panel", new int[] {0, 0, 390, 170}, //$NON-NLS-1$ //$NON-NLS-2$
            SchematicProbe.named(full, "ФлагАктивен").box); //$NON-NLS-1$
        FormSnapshot.Element panelElement = SchematicProbe.named(full, "Панель1"); //$NON-NLS-1$
        FormViewState view = new FormViewState();
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(full, view, form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        assertTrue("no strip, no cell: nothing is drawn over a control", stripCells(panel).isEmpty()); //$NON-NLS-1$
        assertEquals(List.of("Панель1"), captions(panel)); //$NON-NLS-1$
        IFigure under = host.figures.get("20"); //$NON-NLS-1$
        Rectangle box = under.getBounds();
        assertSame(under, SchematicProbe.root(form).findMouseEventTargetAt(box.x + box.width / 2, box.y + box.height / 2));

        view.reveal(full.elements, SchematicProbe.named(full, "ФлагАктивен").id); //$NON-NLS-1$
        assertEquals("the tree's own way to a page still works", "Прочее", view.page(panelElement.id, panelElement.pages)); //$NON-NLS-1$

        // the inspector's way: every known page, the empty one among them, and only here
        assertEquals(List.of("Общие", "Прочее", "Третья"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            FormSchematic.pagesWithoutRoom(panelElement).stream().map(page -> page.name).toList()); //$NON-NLS-1$
        assertTrue("an element that is not a panel is offered nothing", //$NON-NLS-1$
            FormSchematic.pagesWithoutRoom(SchematicProbe.named(full, "ПодВкладками")).isEmpty()); //$NON-NLS-1$
    }

    /**
     * A strip offers only pages a reader can tell apart. When the two pages of the panel share a
     * name - case notwithstanding - neither can be chosen, and the panel draws no strip at all
     * rather than tabs that would lead nowhere; its controls are drawn as before.
     */
    @Test
    public void aPanelWhosePagesCannotBeToldApartGetsNoStrip()
    {
        FormSnapshot ambiguous = SchematicProbe.form("schematic-ambiguous-pages-form-v27.form"); //$NON-NLS-1$
        FormSnapshot.Element panelElement = SchematicProbe.named(ambiguous, "Панель1"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the fixture's two pages differ in case only", List.of("Общие", "ОБЩИЕ"), //$NON-NLS-1$ //$NON-NLS-2$
            panelElement.pages.stream().map(page -> page.name).toList());
        assertTrue("neither of them is known", FormViewState.knownPages(panelElement.pages).isEmpty()); //$NON-NLS-1$
        assertTrue("pages that cannot be told apart are offered no list either", FormSchematic.pagesWithoutRoom(panelElement).isEmpty()); //$NON-NLS-1$
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(ambiguous, new FormViewState(), form);
        probe.show(form);
        assertTrue("no strip is added over pages that cannot be told apart", stripCells((Figure) host.figures.get("15")).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("Панель1"), captions((Figure) host.figures.get("15"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the controls of the first page are drawn all the same", host.figures.containsKey("20")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A command bar draws one shape per recorded item, in their order: a separator as a line -
     * even when its name reads like a button's and it carries a caption - a button as a shaped
     * button, a submenu as one button that opens nothing. No bracketed caption is left. A press
     * on a button reaches the bar's own selection and stops there: the schematic runs no action.
     */
    @Test
    public void aCommandBarDrawsItsItemsByKindInTheirRecordedOrder()
    {
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(snapshot, new FormViewState(), form);
        probe.show(form);
        Figure bar = (Figure) host.figures.get("17"); //$NON-NLS-1$
        List<? extends IFigure> items = bar.getChildren();
        assertEquals("one shape per recorded item, and no caption in place of them", 3, items.size()); //$NON-NLS-1$
        assertEquals(List.of("separator", "button", "submenu"), items.stream().map(SchematicProbe::kindOf).toList()); //$NON-NLS-1$
        for (int i = 1; i < items.size(); i++)
        {
            assertTrue("the order is left to right", items.get(i - 1).getBounds().right() <= items.get(i).getBounds().x); //$NON-NLS-1$
        }
        List<String> texts = new ArrayList<>();
        labelsUnder(bar, texts);
        assertEquals(2, texts.size());
        assertEquals("Закрыть", texts.get(0)); //$NON-NLS-1$
        assertTrue("a submenu is one button, marked as one that opens more: " + texts.get(1), //$NON-NLS-1$
            texts.get(1).startsWith("Ещё") && texts.get(1).length() > "Ещё".length()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("a separator is a line, not a button", items.get(0).getBorder() == null && !items.get(0).isOpaque()); //$NON-NLS-1$
        assertTrue(items.get(1).isOpaque() && items.get(1).getBorder() != null);
        assertEquals("a submenu opens nothing: it holds its caption and that is all", 1, items.get(2).getChildren().size()); //$NON-NLS-1$
        Rectangle inside = bar.getBounds().getShrinked(new Insets(1, 1, 1, 1));
        for (IFigure item : items)
        {
            assertTrue("an item stays inside its bar: " + item.getBounds(), inside.contains(item.getBounds())); //$NON-NLS-1$
        }

        Rectangle button = items.get(1).getBounds();
        probe.press(button.x + button.width / 2, button.y + button.height / 2);

        assertEquals(List.of("select:ОсновныеДействияФормы", "release"), host.calls); //$NON-NLS-1$
    }

    /**
     * Whatever has no room in a bar or a panel is cut off at its edge: an item that runs past a
     * narrow bar, and the one cell that steps through the pages of a narrow panel, paint nothing
     * outside.
     */
    @Test
    public void nothingOfACommandBarOrAPageStripIsDrawnOutsideItsPanel()
    {
        FormSnapshot narrow = SchematicProbe.form("schematic-narrow-form-v27.form"); //$NON-NLS-1$
        assertArrayEquals("the fixture's panel is thirty units wide", new int[] {10, 130, 40, 300}, //$NON-NLS-1$ //$NON-NLS-2$
            SchematicProbe.named(narrow, "Панель1").box); //$NON-NLS-1$
        Recording host = new Recording();
        Figure form = SchematicProbe.transparentForm();
        host.populate(narrow, new FormViewState(), form);
        probe.show(form);
        Image image = probe.paint(form);
        try
        {
            assertArrayEquals(new int[] {0, 340, 60, 364}, SchematicProbe.named(narrow, "ОсновныеДействияФормы").box); //$NON-NLS-1$
            int row = 352;
            assertTrue("the bar is drawn where it lies", pixel(image, 30, row) != SchematicProbe.UNPAINTED); //$NON-NLS-1$
            for (int x = 60; x < 100; x++)
            {
                assertEquals("nothing of the bar is painted past its right edge at x=" + x, SchematicProbe.UNPAINTED, pixel(image, x, row)); //$NON-NLS-1$
            }
            Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
            List<Label> cells = stripCells(panel);
            assertEquals("thirty units for two pages take the one cell", 1, cells.size()); //$NON-NLS-1$
            Rectangle cell = cells.get(0).getBounds();
            int strip = cell.y + cell.height / 2;
            assertTrue("the cell is drawn where it lies", pixel(image, cell.x + cell.width / 2, strip) != SchematicProbe.UNPAINTED); //$NON-NLS-1$
            for (int x = panel.getBounds().right() + 1; x < panel.getBounds().right() + 40; x++)
            {
                assertEquals("nothing of the panel is painted past its right edge at x=" + x, SchematicProbe.UNPAINTED, pixel(image, x, strip)); //$NON-NLS-1$
            }
        }
        finally
        {
            image.dispose();
        }
    }

    /** Presses the panel's one cell on a freshly built tree and answers the page the view shows after it. */
    private static String pressTheCell(Figure panel, Recording host, FormViewState view, FormSnapshot.Element panelElement,
        FormSnapshot shown)
    {
        Recording next = new Recording();
        Figure form = SchematicProbe.form();
        next.populate(shown, view, form);
        probe.show(form);
        Rectangle cell = stripCells((Figure) next.figures.get("15")).get(0).getBounds(); //$NON-NLS-1$
        probe.press(cell.x + cell.width / 2, cell.y + cell.height / 2);
        assertEquals("nothing but the switch is reported", List.of("page"), next.calls); //$NON-NLS-1$
        return view.page(panelElement.id, panelElement.pages);
    }

    /** The cells of a panel's strip or pager: the children whose tooltip names a page. */
    private static List<Label> stripCells(Figure panel)
    {
        List<Label> cells = new ArrayList<>();
        for (Object child : panel.getChildren())
        {
            if (child instanceof Label label && SchematicProbe.kindOf(label).startsWith("page")) //$NON-NLS-1$
            {
                cells.add(label);
            }
        }
        return cells;
    }

    /** The caption line a panel draws when no strip takes its place. */
    private static List<String> captions(Figure panel)
    {
        List<String> texts = new ArrayList<>();
        for (Object child : panel.getChildren())
        {
            if (child instanceof Label label && label.getToolTip() == null)
            {
                texts.add(label.getText());
            }
        }
        return texts;
    }

    /** No cell shares area with a control of the panel, on any page, in the coordinates the layout stores. */
    private static void assertOverNoControl(Figure panel, List<Label> cells, FormSnapshot.Element panelElement)
    {
        Rectangle bounds = panel.getBounds();
        Insets insets = panel.getInsets();
        int originX = bounds.x + insets.left;
        int originY = bounds.y + insets.top;
        for (Label cell : cells)
        {
            Rectangle at = cell.getBounds();
            int[] own = new int[] {at.x - originX, at.y - originY, at.width, at.height};
            for (FormSnapshot.Element control : panelElement.children)
            {
                if (control.box == null) { continue; }
                int[] box = FormViewState.bounds(control.box);
                assertFalse("the cell " + at + " lies over " + control.name, //$NON-NLS-1$
                    own[0] < box[0] + box[2] && box[0] < own[0] + own[2] && own[1] < box[1] + box[3] && box[1] < own[1] + own[3]);
            }
        }
    }

    private static int pixel(Image image, int x, int y)
    {
        return image.getImageData().getPixel(x, y);
    }

    private static void labelsUnder(IFigure figure, List<String> texts)
    {
        for (Object child : figure.getChildren())
        {
            if (child instanceof Label label)
            {
                texts.add(label.getText());
            }
            labelsUnder((IFigure) child, texts);
        }
    }

    /** Takes every report the schematic makes and gives nothing back. */
    private static final class Recording implements FormSchematic.Host
    {
        final Map<String, IFigure> figures = new HashMap<>();

        final List<String> calls = new ArrayList<>();

        void populate(FormSnapshot shown, FormViewState view, Figure form)
        {
            figures.clear();
            calls.clear();
            figures.putAll(FormSchematic.populate(shown, view, form, this));
        }

        @Override public void select(FormSnapshot.Element element) { calls.add("select:" + element.name); } //$NON-NLS-1$
        @Override public void press(FormSnapshot.Element element, Figure figure, MouseEvent event) { calls.add("press:" + element.name); } //$NON-NLS-1$
        @Override public void release(MouseEvent event) { calls.add("release"); } //$NON-NLS-1$
        @Override public void drag(MouseEvent event) { calls.add("drag"); } //$NON-NLS-1$
        @Override public void pageSelected() { calls.add("page"); } //$NON-NLS-1$
    }
}
