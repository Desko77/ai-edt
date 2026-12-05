/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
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

import ru.aiedt.mcp.oform.BraceTree;
import ru.aiedt.mcp.oform.layout.LayoutEditor;
import ru.aiedt.mcp.oform.layout.LayoutEditor.Outcome;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.FormViewState;

/**
 * The schematic's figure tree on a synthetic form: a panel whose pages are known, a command bar
 * whose items are a separator named like a button, a button and a submenu, and a control the
 * designer put under the page strip. The tree is built the way the editor builds it and driven
 * the way the editor's canvas drives it: a hidden canvas dispatches the presses, and every
 * report the tree makes reaches a recording host and nothing else. There is no session in reach
 * of a press - that is the proof that navigating writes nothing.
 */
public class FormSchematicTest
{
    private static final String FIXTURE = "fixtures/schematic-preview-form-v27.form"; //$NON-NLS-1$

    private static final List<String> PAGE_TITLES = List.of("Общие", "Прочее"); //$NON-NLS-1$ //$NON-NLS-2$

    private static SchematicProbe probe;

    private static FormSnapshot snapshot;

    @BeforeClass
    public static void aHiddenCanvasAndTheSyntheticForm()
    {
        probe = new SchematicProbe();
        snapshot = SchematicProbe.snapshot(SchematicProbe.fixture(FIXTURE), LayoutNames.NONE);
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
     * The strip of a panel's pages sits above the controls it overlaps, so a tab answers the
     * pointer where a control lies under it. Pressing the tab switches the page in the view
     * state, marks the page as the selected one once redrawn, and reports nothing but the
     * switch: no selection, no drag, no page of the form's root, and not one stored coordinate
     * moved.
     */
    @Test
    public void pageTabsSitAboveTheChildrenAndSwitchThePage()
    {
        FormViewState view = new FormViewState();
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(snapshot, view, form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        FormSnapshot.Element panelElement = SchematicProbe.named(snapshot, "Панель1"); //$NON-NLS-1$
        IFigure under = host.figures.get("20"); //$NON-NLS-1$
        List<Label> tabs = pageTabs(panel);
        assertEquals(PAGE_TITLES, tabs.stream().map(Label::getText).toList());
        assertEquals("the strip is all the panel adds over its caption and its controls", tabs, additions(panel, host)); //$NON-NLS-1$
        assertTrue("the strip is added after the controls it has to stay above", //$NON-NLS-1$
            panel.getChildren().indexOf(tabs.get(0)) > panel.getChildren().indexOf(under));
        Rectangle overlap = under.getBounds().getIntersection(tabs.get(1).getBounds());
        assertFalse("the synthetic form puts a control under the second tab", overlap.isEmpty()); //$NON-NLS-1$
        Rectangle inside = panel.getBounds().getShrinked(new Insets(1, 1, 1, 1));
        for (Label tab : tabs)
        {
            assertTrue("a tab lies inside its panel: " + tab.getBounds(), inside.contains(tab.getBounds())); //$NON-NLS-1$
        }
        int x = overlap.x + overlap.width / 2;
        int y = overlap.y + overlap.height / 2;
        assertSame("the tab, not the control under it, answers the pointer", tabs.get(1), //$NON-NLS-1$
            SchematicProbe.root(form).findMouseEventTargetAt(x, y));

        probe.press(x, y);

        assertEquals("nothing but the switch is reported: no selection, no drag, no release to an element", //$NON-NLS-1$
            List.of("page"), host.calls);
        assertEquals("Прочее", view.page(panelElement.id, panelElement.pages)); //$NON-NLS-1$
        assertEquals("a panel's page is not the form's root page", "Основная", view.page("root", snapshot.pages)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull("pressing a tab selects nothing", view.selection()); //$NON-NLS-1$
        assertArrayEquals(new int[] {10, 26, 150, 46}, SchematicProbe.named(snapshot, "ПодВкладками").box); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(10, snapshot.allElements.size());

        Recording redrawn = new Recording();
        Figure again = SchematicProbe.form();
        redrawn.populate(snapshot, view, again);
        probe.show(again);
        List<Label> after = pageTabs((Figure) redrawn.figures.get("15")); //$NON-NLS-1$
        assertFalse(after.get(0).isOpaque());
        assertTrue("the chosen page is visibly selected", after.get(1).isOpaque()); //$NON-NLS-1$
        assertSame(ColorConstants.blue, ((LineBorder) after.get(1).getBorder()).getColor());
        assertEquals(ColorConstants.button, after.get(1).getBackgroundColor());
        IFigure flag = redrawn.figures.get("16"); //$NON-NLS-1$
        assertTrue("the content is the chosen page's", flag != null && !redrawn.figures.containsKey("20")); //$NON-NLS-1$
        Rectangle flagBox = flag.getBounds();
        assertSame("a control outside the strip still answers the pointer", flag, //$NON-NLS-1$
            SchematicProbe.root(again).findMouseEventTargetAt(flagBox.x + flagBox.width / 2, flagBox.y + flagBox.height / 2));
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
     * A strip offers only pages a reader can tell apart. When the two pages of the panel share a
     * name - case notwithstanding - neither can be chosen, and the panel draws no strip at all
     * rather than tabs that would lead nowhere; its controls are drawn as before.
     */
    @Test
    public void aPanelWhosePagesCannotBeToldApartGetsNoStrip()
    {
        String text = SchematicProbe.fixture(FIXTURE).replace("\"Прочее\"", "\"ОБЩИЕ\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotEquals(SchematicProbe.fixture(FIXTURE), text);
        FormSnapshot ambiguous = SchematicProbe.snapshot(text, LayoutNames.NONE);
        Recording host = new Recording();
        Figure form = SchematicProbe.form();
        host.populate(ambiguous, new FormViewState(), form);
        probe.show(form);
        Figure panel = (Figure) host.figures.get("15"); //$NON-NLS-1$
        assertTrue("no strip is added over pages that cannot be told apart", additions(panel, host).isEmpty()); //$NON-NLS-1$
        assertTrue("the controls of the first page are drawn all the same", host.figures.containsKey("20")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whatever has no room in a bar or a panel is cut off at its edge: an item that runs past a
     * narrow bar, a tab that runs past a narrow panel and the caption of a control under it
     * paint nothing outside.
     */
    @Test
    public void nothingOfACommandBarOrAPageStripIsDrawnOutsideItsPanel()
    {
        LayoutEditor writer = LayoutEditor.over(BraceTree.parse(SchematicProbe.fixture(FIXTURE)), "Catalog", "en"); //$NON-NLS-1$ //$NON-NLS-2$
        Outcome narrowBar = writer.setBox("ОсновныеДействияФормы", 0, 340, 60, 364); //$NON-NLS-1$
        assertTrue(narrowBar.message, narrowBar.done);
        Outcome narrowPanel = writer.setBox("Панель1", 10, 130, 40, 300); //$NON-NLS-1$
        assertTrue(narrowPanel.message, narrowPanel.done);
        FormSnapshot narrow = SchematicProbe.snapshot(writer.text(), LayoutNames.NONE);
        Figure form = SchematicProbe.transparentForm();
        new Recording().populate(narrow, new FormViewState(), form);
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
            assertArrayEquals(new int[] {10, 130, 40, 300}, SchematicProbe.named(narrow, "Панель1").box); //$NON-NLS-1$
            int strip = 168;
            assertTrue("the strip is drawn where it lies", pixel(image, 20, strip) != SchematicProbe.UNPAINTED); //$NON-NLS-1$
            for (int x = 40; x < 80; x++)
            {
                assertEquals("nothing of the panel is painted past its right edge at x=" + x, SchematicProbe.UNPAINTED, pixel(image, x, strip)); //$NON-NLS-1$
            }
        }
        finally
        {
            image.dispose();
        }
    }

    private static int pixel(Image image, int x, int y)
    {
        return image.getImageData().getPixel(x, y);
    }

    /** The children of a panel that are neither its caption nor the figure of one of its elements. */
    private static List<IFigure> additions(Figure panel, Recording host)
    {
        List<? extends IFigure> children = panel.getChildren();
        List<IFigure> additions = new ArrayList<>();
        for (IFigure child : children.subList(1, children.size()))
        {
            if (!host.figures.containsValue(child))
            {
                additions.add(child);
            }
        }
        return additions;
    }

    private static List<Label> pageTabs(Figure panel)
    {
        List<Label> tabs = new ArrayList<>();
        for (Object child : panel.getChildren())
        {
            if (child instanceof Label label && PAGE_TITLES.contains(label.getText()))
            {
                tabs.add(label);
            }
        }
        return tabs;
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
