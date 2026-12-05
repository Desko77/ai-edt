/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.oform.session.FormSnapshot;

/**
 * The inspector's way to the pages of a panel the schematic has no room for, on an inspector
 * laid out like the editor's on a shell that is never opened. It is a read-only list the
 * keyboard drives, it is offered only when there are pages to offer, and a choice hands the
 * editor a page name and nothing else: no text is typed, no edit is opened, and the control
 * holds no session to write with.
 */
public class PanelPageChoiceTest
{
    private static final String COVERED = "schematic-covered-panel-form-v27.form"; //$NON-NLS-1$

    private static SchematicProbe probe;

    private static Composite inspector;

    private static Table properties;

    private static Button edit;

    private static PanelPageChoice choice;

    private static final List<String> CHOSEN = new ArrayList<>();

    @BeforeClass
    public static void anInspectorOnAHiddenShell()
    {
        probe = new SchematicProbe();
        inspector = new Composite(probe.shell(), SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(inspector);
        inspector.setSize(300, 400);
        properties = new Table(inspector, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(properties);
        choice = new PanelPageChoice(inspector, CHOSEN::add);
        edit = new Button(inspector, SWT.PUSH);
        edit.setText("&Edit property...");
    }

    @AfterClass
    public static void theShellGoes()
    {
        if (probe != null)
        {
            probe.close();
        }
    }

    /** While nothing is offered the choice takes no room: the button follows the table directly. */
    @Test
    public void nothingOfferedTakesNoRoom()
    {
        choice.offer(List.of(), null);
        inspector.layout(true, true);
        assertFalse(choice.shown());
        assertTrue("nothing is drawn for it", choice.bounds().isEmpty()); //$NON-NLS-1$
        int belowTheTable = edit.getBounds().y - (properties.getBounds().y + properties.getBounds().height);
        assertTrue("the button follows the table at the grid's spacing alone: " + belowTheTable, belowTheTable <= 8); //$NON-NLS-1$
    }

    /**
     * Offered, the list names every known page of the panel in its order - the empty one among
     * them - shows the page that is on, and hands a choice over by name, once per choice.
     */
    @Test
    public void thePagesAreOfferedAndAChoiceIsHandedOverByName()
    {
        List<FormSnapshot.Page> pages = SchematicProbe.named(SchematicProbe.form(COVERED), "Панель1").pages; //$NON-NLS-1$
        assertEquals(3, pages.size());
        choice.offer(pages, "Прочее"); //$NON-NLS-1$
        assertTrue(choice.shown());
        assertEquals(List.of("Общие", "Прочее", "Третья"), choice.items()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the page that is on is the one selected", 1, choice.selected()); //$NON-NLS-1$
        inspector.layout(true, true);
        assertFalse(choice.bounds().isEmpty()); //$NON-NLS-1$
        int gap = edit.getBounds().y - (properties.getBounds().y + properties.getBounds().height);
        assertTrue("the button now follows the list: " + gap, gap > choice.bounds().height); //$NON-NLS-1$

        CHOSEN.clear();
        choice.list().select(2);
        choice.list().notifyListeners(SWT.Selection, new Event());
        assertEquals(List.of("Третья"), CHOSEN); //$NON-NLS-1$
        assertEquals("the empty page is among the choices", 2, choice.selected()); //$NON-NLS-1$
        choice.list().select(0);
        choice.list().notifyListeners(SWT.Selection, new Event());
        assertEquals(List.of("Третья", "Общие"), CHOSEN); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The list is read-only and takes the keyboard like any native list. */
    @Test
    public void theListIsReadOnlyAndTakesTheKeyboard()
    {
        choice.offer(SchematicProbe.named(SchematicProbe.form(COVERED), "Панель1").pages, "Общие"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(SWT.READ_ONLY, choice.style() & SWT.READ_ONLY);
        assertEquals("nothing keeps the focus off it", 0, choice.style() & SWT.NO_FOCUS); //$NON-NLS-1$
        assertEquals("the page that is on is selected", 0, choice.selected()); //$NON-NLS-1$
    }

    /** A page the view shows that is not among the offered ones selects nothing, and the list is emptied with the offer. */
    @Test
    public void anUnknownShownPageSelectsNothingAndTheListEmptiesWithTheOffer()
    {
        choice.offer(SchematicProbe.named(SchematicProbe.form(COVERED), "Панель1").pages, "НетТакой"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(-1, choice.selected());
        choice.offer(List.of(), null);
        assertFalse(choice.shown());
        assertTrue(choice.items().isEmpty()); //$NON-NLS-1$
    }
}
