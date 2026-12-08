/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.eclipse.draw2d.Figure;
import org.eclipse.draw2d.Label;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.RenderKinds;

/**
 * What a field of the schematic shows: the readable name of its binding when every segment of
 * the path resolved, and nothing at all when one did not. A raw uuid is never drawn as if it
 * were the field's content; the tooltip keeps it, so the unresolved binding stays readable
 * without being written anywhere. Which paths resolve is the core bundle's reading, pinned by
 * its own tests; here the names come from the synthetic form, read through the session's public
 * reading.
 */
public class FormFiguresTest
{
    private static final String ARTICLE = "7a1f0c2e-5b6d-4e8f-9a0b-1c2d3e4f5a6b"; //$NON-NLS-1$

    private static SchematicProbe probe;

    private static FormSnapshot snapshot;

    @BeforeClass
    public static void aHiddenCanvasAndTheSyntheticForm()
    {
        // the buttons of a bar and the tabs of a strip are sized by their text, which needs a display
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

    /** A resolved binding is the field's text; an unresolved one leaves the field empty and keeps the uuid in its tooltip. */
    @Test
    public void aFieldShowsItsResolvedBindingOrStaysEmpty()
    {
        assertEquals("Объект.Наименование", caption(FormFigures.create(SchematicProbe.named(snapshot, "Наименование")))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Активен", caption(FormFigures.create(SchematicProbe.named(snapshot, "ПризнакАктивен")))); //$NON-NLS-1$ //$NON-NLS-2$
        Figure unresolved = FormFigures.create(SchematicProbe.named(snapshot, "Артикул")); //$NON-NLS-1$
        assertEquals("a member named by uuid is not drawn as the field's content", "", caption(unresolved)); //$NON-NLS-1$
        String tip = ((Label) unresolved.getToolTip()).getText();
        assertTrue(tip, tip.toLowerCase(Locale.ROOT).contains("unresolved")); //$NON-NLS-1$
        assertTrue("the tooltip keeps the binding as it is recorded", tip.contains("Объект.uuid:" + ARTICLE)); //$NON-NLS-1$
    }

    /** No field of the form draws a raw uuid, whatever it is bound to. */
    @Test
    public void noFieldDrawsARawUuid()
    {
        int fields = 0;
        for (FormSnapshot.Element element : snapshot.allElements)
        {
            if (RenderKinds.INPUT_FIELD.equals(element.renderBranch))
            {
                fields++;
                assertFalse(element.name + " draws " + caption(FormFigures.create(element)), //$NON-NLS-1$
                    caption(FormFigures.create(element)).contains("uuid:")); //$NON-NLS-1$
            }
        }
        assertEquals(3, fields);
    }

    /** A bar that records no item keeps its caption: it is not left a blank frame. */
    @Test
    public void aBarWithoutRecordedItemsKeepsItsCaption()
    {
        FormSnapshot empty = SchematicProbe.form("schematic-empty-bar-form-v27.form"); //$NON-NLS-1$
        assertTrue("the fixture's bar records no item", SchematicProbe.named(empty, "ОсновныеДействияФормы").buttons.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        Figure bar = FormFigures.create(SchematicProbe.named(empty, "ОсновныеДействияФормы")); //$NON-NLS-1$
        assertEquals(1, bar.getChildren().size());
        assertEquals("the bar's name stands in for the items it does not record", "ОсновныеДействияФормы", caption(bar)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String caption(Figure figure)
    {
        return ((Label) figure.getChildren().get(0)).getText();
    }
}
