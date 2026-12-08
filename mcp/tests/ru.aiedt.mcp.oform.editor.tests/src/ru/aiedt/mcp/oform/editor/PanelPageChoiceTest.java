/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Table;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.oform.session.FormSnapshot;

/**
 * The inspector's way to the pages of a panel the schematic has no room for, on an inspector
 * laid out like the editor's on a shell that is never opened. It is a read-only list the
 * keyboard drives, it is offered only when there are pages to offer, and a choice hands the
 * editor a page name and nothing else: no text is typed, no edit is opened, and the control
 * holds no session to write with.
 * <p>
 * Every test gets inspectors of its own, so no test depends on the order the runner takes the
 * others in. The room the choice takes is read off its neighbours - the height of the table
 * above, the gap to the button below - and measured against a second inspector that never had
 * a choice; never off the choice's own rectangle, because a layout leaves an excluded control
 * the rectangle of its last layout, which then stands for nothing.
 * </p>
 */
public class PanelPageChoiceTest
{
    private static final String COVERED = "schematic-covered-panel-form-v27.form"; //$NON-NLS-1$

    private static SchematicProbe probe;

    private static List<FormSnapshot.Page> pages;

    /** The inspector with the choice, and one without it for reference. */
    private Composite inspector;

    private Table properties;

    private PanelPageChoice choice;

    private Button edit;

    private Composite plain;

    private Table plainTable;

    private Button plainButton;

    private final List<String> chosen = new ArrayList<>();

    @BeforeClass
    public static void aHiddenShellAndThePagesOfACoveredPanel()
    {
        probe = new SchematicProbe();
        pages = SchematicProbe.named(SchematicProbe.form(COVERED), "Панель1").pages; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, pages.size());
    }

    @AfterClass
    public static void theShellGoes()
    {
        if (probe != null)
        {
            probe.close();
        }
    }

    /** Two inspectors laid out like the editor's, fresh for every test: one with the choice, one without. */
    @Before
    public void twoInspectorsLikeTheEditors()
    {
        chosen.clear();
        inspector = new Composite(probe.shell(), SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(inspector);
        inspector.setSize(300, 400);
        properties = new Table(inspector, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(properties);
        choice = new PanelPageChoice(inspector, chosen::add);
        edit = new Button(inspector, SWT.PUSH);
        edit.setText("&Edit property...");
        plain = new Composite(probe.shell(), SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(plain);
        plain.setSize(300, 400);
        plainTable = new Table(plain, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(plainTable);
        plainButton = new Button(plain, SWT.PUSH);
        plainButton.setText("&Edit property...");
        plain.layout(true, true);
        inspector.layout(true, true);
    }

    @After
    public void theInspectorsGo()
    {
        for (Composite composite : new Composite[] {inspector, plain})
        {
            if (composite != null && !composite.isDisposed())
            {
                composite.dispose();
            }
        }
    }

    /** While nothing is offered the choice is out of sight and out of the layout: the inspector measures like one that never had a choice. */
    @Test
    public void nothingOfferedTakesNoRoom()
    {
        int[] reference = room(plain, plainTable, plainButton);
        assertTrue("the reference table takes most of its inspector", reference[0] > 300); //$NON-NLS-1$
        assertOutOfSight();
        assertArrayEquals("nothing offered measures like no choice at all", reference, room(inspector, properties, edit)); //$NON-NLS-1$

        choice.offer(List.of(), null);
        inspector.layout(true, true);

        assertOutOfSight();
        assertArrayEquals("and offering nothing again moves nothing", reference, room(inspector, properties, edit)); //$NON-NLS-1$
    }

    /**
     * Offered, the list takes exactly its own height and one grid spacing between the table
     * and the button: the table gives that much up and the gap grows by the same. It names
     * every known page of the panel in its order - the empty one among them - shows the page
     * that is on, and hands a choice over by name.
     */
    @Test
    public void thePagesAreOfferedAndAChoiceIsHandedOverByName()
    {
        int[] reference = room(plain, plainTable, plainButton);
        choice.offer(pages, "Прочее"); //$NON-NLS-1$
        assertTrue("the list is in sight and in the layout", choice.shown()); //$NON-NLS-1$
        assertEquals(List.of("Общие", "Прочее", "Третья"), choice.items()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the page that is on is the one selected", 1, choice.selected()); //$NON-NLS-1$
        inspector.layout(true, true);

        Composite row = choice.list().getParent();
        assertTrue("the row is in sight and in the layout", row.getVisible() && !((GridData) row.getLayoutData()).exclude); //$NON-NLS-1$
        assertTrue("the list has a height of its own: " + row.getBounds(), row.getBounds().height > 0); //$NON-NLS-1$
        int taken = row.getBounds().height + reference[1];
        int[] withList = room(inspector, properties, edit);
        assertEquals("the table gives the list's height and one spacing up", reference[0] - taken, withList[0]); //$NON-NLS-1$
        assertEquals("the gap to the button grows by as much", reference[1] + taken, withList[1]); //$NON-NLS-1$
        assertEquals("the button keeps its distance from the bottom", reference[2], withList[2]); //$NON-NLS-1$

        choice.list().select(2);
        choice.list().notifyListeners(SWT.Selection, new Event());
        assertEquals(List.of("Третья"), chosen); //$NON-NLS-1$
        assertEquals("the empty page is among the choices", 2, choice.selected()); //$NON-NLS-1$
        choice.list().select(0);
        choice.list().notifyListeners(SWT.Selection, new Event());
        assertEquals(List.of("Третья", "Общие"), chosen); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Shown and then hidden again - what a shared control goes through when one test offers
     * the pages and a later one offers nothing - gives the room back in full: the inspector
     * measures like one that never had a choice, and the row is out of sight and out of the
     * layout. Its own rectangle stays the one of its last layout, which no layout takes from an
     * excluded control; invisible, it stands for nothing, and it is not read here.
     */
    @Test
    public void hiddenAgainReleasesTheRoom()
    {
        int[] reference = room(plain, plainTable, plainButton);
        choice.offer(pages, "Общие"); //$NON-NLS-1$
        inspector.layout(true, true);
        int[] withList = room(inspector, properties, edit);
        assertTrue("the list took room", withList[0] < reference[0] && withList[1] > reference[1]); //$NON-NLS-1$

        choice.offer(List.of(), null);
        inspector.layout(true, true);

        assertArrayEquals("the table is as tall, the button as near, as with no choice at all", reference, //$NON-NLS-1$
            room(inspector, properties, edit));
        assertOutOfSight();
        assertTrue(choice.items().isEmpty()); //$NON-NLS-1$
        assertEquals(-1, choice.selected());
    }

    /** The list is read-only and takes the keyboard like any native list. */
    @Test
    public void theListIsReadOnlyAndTakesTheKeyboard()
    {
        choice.offer(pages, "Общие"); //$NON-NLS-1$
        assertEquals(SWT.READ_ONLY, choice.style() & SWT.READ_ONLY);
        assertEquals("nothing keeps the focus off it", 0, choice.style() & SWT.NO_FOCUS); //$NON-NLS-1$
        assertEquals("the page that is on is selected", 0, choice.selected()); //$NON-NLS-1$
    }

    /** A page the view shows that is not among the offered ones selects nothing. */
    @Test
    public void anUnknownShownPageSelectsNothing()
    {
        choice.offer(pages, "НетТакой"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("pages are offered, whichever one the view shows", choice.shown()); //$NON-NLS-1$
        assertEquals(-1, choice.selected());
    }

    /**
     * The room the neighbours leave: the table's height, the gap from the table's bottom to
     * the button's top, and the button's distance from the inspector's bottom, after a layout.
     * The spacing is whatever the display's DPI makes of the grid's, which is why every
     * measure is taken against the reference inspector and never against a number.
     */
    private static int[] room(Composite composite, Table table, Button button)
    {
        composite.layout(true, true);
        org.eclipse.swt.graphics.Rectangle above = table.getBounds();
        org.eclipse.swt.graphics.Rectangle below = button.getBounds();
        return new int[] {above.height, below.y - (above.y + above.height), composite.getSize().y - (below.y + below.height)};
    }

    /** The row of the choice is invisible and left out of the layout, list and label with it. */
    private void assertOutOfSight()
    {
        assertFalse(choice.shown());
        Composite row = choice.list().getParent();
        assertFalse("the row is not visible", row.getVisible()); //$NON-NLS-1$
        assertTrue("the row is left out of the layout", ((GridData) row.getLayoutData()).exclude); //$NON-NLS-1$
        assertFalse("nothing in it takes the focus", row.isFocusControl() || choice.list().isFocusControl()); //$NON-NLS-1$
    }
}
