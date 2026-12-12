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
 * When the visible form designer can be copied off the screen, and from which rectangle.
 * <p>
 * A native-rendered form without a buffer leaves its picture on the screen and nowhere else, so the
 * copy is only honest while the editor is visible. The decision is taken over facts - a canvas, a
 * window, a region - and the pixels arrive through a seam, so both are checked here without a display
 * or an EDT workbench. The rule the refusals exist for: a condition that fails must come back as that
 * condition, never as a picture of whatever else the screen happened to show.
 * </p>
 * <p>
 * The rectangle is the second half of the same rule. SWT reports the canvas in points and AWT reads
 * the screen in the pixels of the display, and a desktop at 125 per cent does not make those the same
 * number: handing the SWT rectangle to AWT photographed a region that mostly did not exist and
 * answered a black frame with one row of pixels at its edge, as a picture. So the mapping is checked
 * here display by display - one at 125 per cent, one at 100, one above the primary with negative
 * coordinates, one canvas that runs past its display, and one no display holds at all.
 * </p>
 */
public class FormWindowCaptureTest
{
    /** A 24-bit direct palette, the same one the screen copy reads back as. */
    private static final PaletteData RGB = new PaletteData(0xFF0000, 0x00FF00, 0x0000FF); //$NON-NLS-1$

    /**
     * A visible designer is copied from the device pixels of the display that holds it - not from the
     * points SWT reported.
     */
    @Test
    public void aVisibleDesignerIsCopiedFromTheDevicePixelsOfItsDisplay()
    {
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(100, 100, 200, 100);
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedY = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);
        AtomicInteger askedHeight = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(view,
            layout(display(0, 0, 2048, 1280, 1.25)), (x, y, width, height) ->
            {
                askedX.set(x);
                askedY.set(y);
                askedWidth.set(width);
                askedHeight.set(height);
                return frame(width, height);
            });

        assertTrue(outcome.isTaken());
        assertNull(outcome.getProblem());
        assertEquals(125, askedX.get());
        assertEquals(125, askedY.get());
        assertEquals("the right edge rounds up, so the copy covers the whole canvas", 250, //$NON-NLS-1$
            askedWidth.get());
        assertEquals(125, askedHeight.get());
        assertEquals(250, outcome.getFrame().width);
        assertEquals(125, outcome.getFrame().height);
    }

    /**
     * A display at 100 per cent maps nothing: the rectangle AWT is asked for is the one SWT reported.
     */
    @Test
    public void aDisplayWithoutScalingIsCopiedUnchanged()
    {
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedY = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);
        AtomicInteger askedHeight = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(120, 80, 640, 480),
            layout(display(0, 0, 1920, 1080, 1.0)), (x, y, width, height) ->
            {
                askedX.set(x);
                askedY.set(y);
                askedWidth.set(width);
                askedHeight.set(height);
                return frame(width, height);
            });

        assertTrue(outcome.isTaken());
        assertEquals(120, askedX.get());
        assertEquals(80, askedY.get());
        assertEquals(640, askedWidth.get());
        assertEquals(480, askedHeight.get());
    }

    /**
     * A display above the primary reports negative coordinates, and its own scale applies to the canvas
     * inside it - the placement AWT reports is carried through, only the offset is scaled.
     */
    @Test
    public void aDisplayAboveThePrimaryMapsItsNegativeCoordinates()
    {
        FormWindowCapture.ScreenDevice above =
            new FormWindowCapture.ScreenDevice("Display1", 0, -1600, 2048, 1280, 1.25, 1.25); //$NON-NLS-1$

        FormWindowCapture.PhysicalRectangle region = above.physicalRectangle(100, -1500, 200, 100);

        assertEquals(125, region.getX());
        assertEquals(-1600 + 125, region.getY());
        assertEquals(250, region.getWidth());
        assertEquals(125, region.getHeight());
    }

    /**
     * Each display supplies its own scale: a desktop of two displays at different settings must not be
     * mapped with one of them.
     */
    @Test
    public void eachDisplaySuppliesItsOwnScale()
    {
        FormWindowCapture.ScreenLayout layout = layout(display(0, 0, 2048, 1280, 1.0),
            new FormWindowCapture.ScreenDevice("Display1", 0, -1600, 2048, 1280, 1.25, 1.25)); //$NON-NLS-1$

        FormWindowCapture.PhysicalRectangle onThePrimary =
            layout.deviceFor(500, 500).physicalRectangle(500, 500, 100, 100);
        FormWindowCapture.PhysicalRectangle onTheScaled =
            layout.deviceFor(500, -1500).physicalRectangle(500, -1500, 100, 100);

        assertEquals("the primary is not scaled", 500, onThePrimary.getX()); //$NON-NLS-1$
        assertEquals(100, onThePrimary.getWidth());
        assertEquals("the display above it is scaled by its own 125 per cent", 625, //$NON-NLS-1$
            onTheScaled.getX());
        assertEquals(125, onTheScaled.getWidth());
    }

    /**
     * A canvas that runs past its display is kept on the display: the outward rounding must not ask
     * for a pixel the display does not have, and the part that is not there is not photographed as
     * black.
     */
    @Test
    public void aCanvasRunningPastItsDisplayIsKeptOnIt()
    {
        FormWindowCapture.ScreenDevice device = display(0, 0, 1000, 800, 1.0);

        FormWindowCapture.PhysicalRectangle region = device.physicalRectangle(900, 700, 200, 200);

        assertEquals(900, region.getX());
        assertEquals(700, region.getY());
        assertEquals(100, region.getWidth());
        assertEquals(100, region.getHeight());
    }

    /**
     * A position no display holds is refused, and the screen is not read: SWT and AWT disagree about
     * where the window is, and a rectangle guessed from that disagreement is exactly the black frame
     * this mapping exists to prevent.
     */
    @Test
    public void aCanvasNoDisplayHoldsIsRefusedAndNothingIsRead()
    {
        AtomicBoolean read = new AtomicBoolean(false);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(9000, 9000, 200, 100), (x, y) -> null, (x, y, width, height) ->
            {
                read.set(true);
                return frame(10, 10);
            });

        assertFalse(outcome.isTaken());
        assertNull(outcome.getFrame());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("no display")); //$NON-NLS-1$
        assertTrue("the refusal names the position", outcome.getProblem().contains("9000")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a refused copy must not read the screen", read.get()); //$NON-NLS-1$
    }

    /**
     * The display's own bounds are what decides which display holds the canvas - the far edge is not
     * part of it.
     */
    @Test
    public void theDisplayBoundsDecideWhichDisplayHoldsTheCanvas()
    {
        FormWindowCapture.ScreenDevice device = display(0, -1600, 2048, 1280, 1.25);

        assertTrue(device.holds(0, -1600));
        assertTrue(device.holds(2047, -321));
        assertFalse(device.holds(2048, -320));
        assertFalse(device.holds(0, -320));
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
        FormWindowCapture.ScreenLayout layout = layout(display(0, 0, 1000, 1000, 1.0));

        assertRefused(null, layout, grabber, "no WYSIWYG canvas"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.withoutCanvas(), layout, grabber, "no WYSIWYG canvas"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.minimized(), layout, grabber, "minimized"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.hidden(), layout, grabber, "not shown"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.behindAnotherTab(), layout, grabber,
            "not the editor tab in front"); //$NON-NLS-1$
        assertRefused(FormWindowCapture.EditorView.withoutArea(), layout, grabber, "no visible area"); //$NON-NLS-1$

        assertFalse("a refused copy must not read the screen", read.get()); //$NON-NLS-1$
    }

    /**
     * A screen copy that fails says why, instead of coming back as a picture of nothing.
     */
    @Test
    public void aFailedCopyCarriesTheReason()
    {
        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(0, 0, 100, 100), layout(display(0, 0, 1000, 1000, 1.0)),
            (x, y, width, height) ->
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
            FormWindowCapture.EditorView.showing(0, 0, 100, 100), layout(display(0, 0, 1000, 1000, 1.0)),
            (x, y, width, height) -> null);

        assertFalse(outcome.isTaken());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("came back empty")); //$NON-NLS-1$
    }

    /**
     * The debug trace names both rectangles, the display between them and its scale - the numbers a
     * probe of the same desktop can be compared against when a copy lands somewhere else.
     */
    @Test
    public void theDebugTraceNamesBothRectanglesAndTheScale()
    {
        FormWindowCapture.ScreenDevice device =
            new FormWindowCapture.ScreenDevice("Display1", 0, -1600, 2048, 1280, 1.25, 1.25); //$NON-NLS-1$
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(100, -1500, 200, 100);

        String trace = FormWindowCapture.captureTrace(view, device,
            device.physicalRectangle(view.getX(), view.getY(), view.getWidth(), view.getHeight()));

        assertTrue(trace, trace.contains("SWT rectangle x=100,y=-1500,width=200,height=100")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("Display1 at x=0,y=-1600,width=2048,height=1280, scale 1.25x1.25")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("physical rectangle x=125,y=-1475,width=250,height=125")); //$NON-NLS-1$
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
     * @param layout the displays to choose from
     * @param grabber a grabber that records whether it was asked for pixels
     * @param expected the condition the refusal has to name
     */
    private static void assertRefused(FormWindowCapture.EditorView view,
        FormWindowCapture.ScreenLayout layout, FormWindowCapture.ScreenGrabber grabber, String expected)
    {
        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(view, layout, grabber);
        assertFalse(expected, outcome.isTaken());
        assertTrue(expected + " but the answer said " + outcome.getProblem(), //$NON-NLS-1$
            outcome.getProblem().contains(expected));
    }

    /**
     * @param displays the displays of the made-up desktop
     * @return a layout that finds the display holding a point
     */
    private static FormWindowCapture.ScreenLayout layout(FormWindowCapture.ScreenDevice... displays)
    {
        return (x, y) ->
        {
            for (FormWindowCapture.ScreenDevice display : displays)
            {
                if (display.holds(x, y))
                {
                    return display;
                }
            }
            return null;
        };
    }

    /**
     * @param x the display's left edge in AWT's desktop space
     * @param y the display's top edge in AWT's desktop space
     * @param width the display's AWT width
     * @param height the display's AWT height
     * @param scale the display's scale, both ways
     * @return the display
     */
    private static FormWindowCapture.ScreenDevice display(int x, int y, int width, int height,
        double scale)
    {
        return new FormWindowCapture.ScreenDevice("Display0", x, y, width, height, scale, scale); //$NON-NLS-1$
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
