/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.graphics.RGB;
import org.junit.Test;

/**
 * The colors the module tab paints, chosen against the panel the text is drawn on. The palette is
 * a function of that background alone: no display, no preference store, no theme is read or
 * written, so the same panel gets the same colors in every editor and the reader's own theme
 * settings are left as they were.
 */
public class BslPresentationTest
{
    private static final RGB WHITE = new RGB(0xFF, 0xFF, 0xFF); //$NON-NLS-1$

    private static final RGB DARK = new RGB(0x1E, 0x1E, 0x1E); //$NON-NLS-1$

    private static final RGB LIGHT_GREY = new RGB(0xD4, 0xD4, 0xD4); //$NON-NLS-1$

    private static final RGB DARK_GREY = new RGB(0x3C, 0x3C, 0x3C); //$NON-NLS-1$

    /** Every style is readable on a bright panel. */
    @Test
    public void everyStyleIsReadableOnABrightPanel()
    {
        assertReadable(WHITE);
    }

    /** Every style is readable on a dark panel, so the same page is usable in a dark theme. */
    @Test
    public void everyStyleIsReadableOnADarkPanel()
    {
        assertReadable(DARK);
    }

    /** Readability does not depend on the exact shade of the panel. */
    @Test
    public void everyStyleIsReadableOnTheEditorsOwnGreys()
    {
        assertReadable(LIGHT_GREY);
        assertReadable(DARK_GREY);
    }

    /** The four styles stay four: no two of them share a color on either kind of panel. */
    @Test
    public void theFourStylesStayDistinct()
    {
        for (RGB background : new RGB[] { WHITE, DARK, LIGHT_GREY, DARK_GREY })
        {
            List<RGB> colors = new ArrayList<>();
            for (BslLexicalScanner.Kind kind : BslLexicalScanner.Kind.values())
            {
                RGB color = BslPresentation.colorFor(kind, background);
                assertTrue(String.valueOf(color), !colors.contains(color));
                colors.add(color);
            }
            assertEquals(BslLexicalScanner.Kind.values().length, colors.size());
        }
    }

    /** The palette is the background's function: the same panel always gets the same colors. */
    @Test
    public void thePaletteFollowsThePanel()
    {
        for (BslLexicalScanner.Kind kind : BslLexicalScanner.Kind.values())
        {
            assertEquals(BslPresentation.colorFor(kind, WHITE), BslPresentation.colorFor(kind, WHITE));
            assertNotEquals(BslPresentation.colorFor(kind, WHITE), BslPresentation.colorFor(kind, DARK));
        }
    }

    /** A contrast ratio below the readable minimum fails for the named color and background. */
    private static void assertReadable(RGB background)
    {
        for (BslLexicalScanner.Kind kind : BslLexicalScanner.Kind.values())
        {
            RGB color = BslPresentation.colorFor(kind, background);
            double ratio = BslPresentation.contrast(color, background);
            assertTrue(kind + " " + color + " on " + background + " is " + ratio, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                ratio >= 4.5);
        }
    }
}
