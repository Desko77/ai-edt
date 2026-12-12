/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.junit.Test;

/**
 * When the visible form designer can be copied off the screen, and when nothing is copied at all.
 * <p>
 * A native-rendered form without a buffer leaves its picture on the screen and nowhere else, so the
 * copy is only honest while the editor is visible. The decision is taken over facts - a canvas, a
 * window, a region - and the pixels arrive through a seam, so both are checked here without a display
 * or an EDT workbench. The rule the refusals exist for: a condition that fails must come back as that
 * condition, never as a picture of whatever else the screen happened to show.
 * </p>
 */
public class FormWindowCaptureTest
{
    /** A 24-bit direct palette, the same one the screen copy reads back as. */
    private static final PaletteData RGB = new PaletteData(0xFF0000, 0x00FF00, 0x0000FF); //$NON-NLS-1$

    /**
     * A visible designer is copied from exactly the region the canvas occupies on screen.
     */
    @Test
    public void aVisibleDesignerIsCopiedFromItsScreenRectangle()
    {
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(120, 80, 640, 480);
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedY = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);
        AtomicInteger askedHeight = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(view, (x, y, width, height) ->
        {
            askedX.set(x);
            askedY.set(y);
            askedWidth.set(width);
            askedHeight.set(height);
            return frame(640, 480);
        });

        assertTrue(outcome.isTaken());
        assertNull(outcome.getProblem());
        assertEquals(120, askedX.get());
        assertEquals(80, askedY.get());
        assertEquals(640, askedWidth.get());
        assertEquals(480, askedHeight.get());
        assertEquals(640, outcome.getFrame().width);
        assertEquals(480, outcome.getFrame().height);
    }

    /**
     * Every condition that leaves nothing to copy is refused with that condition, and the screen is
     * not read: reading it would photograph something that is not the form.
     */
    @Test
    public void everyMissingConditionIsNamedAndNothingIsRead()
    {
        AtomicBoolean read = new AtomicBoolean(false);
        FormWindowCapture.ScreenGrabber grabber = (x, y, width, height) ->
        {
            read.set(true);
            return frame(10, 10);
        };

        assertRefused(FormWindowCapture.EditorView.withoutCanvas(), grabber, "no WYSIWYG canvas"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.minimized(), grabber, "minimized"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.hidden(), grabber, "not shown"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.behindAnotherTab(), grabber, "not the editor tab in front"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.withoutArea(), grabber, "no visible area"); //$NON-NLS-1$
        assertRefused(null, grabber, "no WYSIWYG canvas"); //$NON-NLS-1$

        assertFalse("a refused copy must not read the screen", read.get()); //$NON-NLS-1$
    }

    /**
     * A screen copy that fails says why, instead of coming back as a picture of nothing.
     */
    @Test
    public void aFailedCopyCarriesTheReason()
    {
        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(0, 0, 100, 100), (x, y, width, height) ->
            {
                throw new IllegalStateException("no screen device"); //$NON-NLS-1$
            });

        assertFalse(outcome.isTaken());
        assertNull(outcome.getFrame());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("no screen device")); //$NON-NLS-1$
    }

    /**
     * A grabber that answers nothing is a refusal as well: there is no picture to hand over.
     */
    @Test
    public void anEmptyCopyIsARefusalNotAPicture()
    {
        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(0, 0, 100, 100), (x, y, width, height) -> null);

        assertFalse(outcome.isTaken());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("came back empty")); //$NON-NLS-1$
    }

    /**
     * The AWT screen copy becomes SWT pixels unchanged - the picture a client receives is the screen
     * region that was asked for, colour for colour.
     */
    @Test
    public void anAwtCopyBecomesSwtPixelsColourForColour()
    {
        BufferedImage shot = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        shot.setRGB(0, 0, 0xFF0000);
        shot.setRGB(1, 0, 0x00FF00);

        ImageData image = FormWindowCapture.toImageData(shot);

        assertEquals(2, image.width);
        assertEquals(1, image.height);
        assertEquals(0xFF0000, image.getPixel(0, 0));
        assertEquals(0x00FF00, image.getPixel(1, 0));
    }

    /**
     * @param view the facts to refuse
     * @param grabber a grabber that records whether it was asked for pixels
     * @param expected the condition the refusal has to name
     */
    private static void assertRefused(FormWindowCapture.EditorView view,
        FormWindowCapture.ScreenGrabber grabber, String expected)
    {
        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(view, grabber);
        assertFalse(expected, outcome.isTaken());
        assertTrue(expected + " but the answer said " + outcome.getProblem(), //$NON-NLS-1$
            outcome.getProblem().contains(expected));
    }

    /**
     * @param width the frame's width
     * @param height the frame's height
     * @return a frame of one colour
     */
    private static ImageData frame(int width, int height)
    {
        ImageData image = new ImageData(width, height, 24, RGB);
        for (int y = 0; y < height; y++)
        {
            for (int x = 0; x < width; x++)
            {
                image.setPixel(x, y, 0x808080);
            }
        }
        return image;
    }
}
