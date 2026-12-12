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
import java.util.List;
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
 * The rectangle is the second half of the same rule, and the direction of its mapping is the defect
 * this class was fixed for. In the live process SWT reported device pixels while {@code Robot} read
 * AWT's user space: the SWT rectangle multiplied by the 125 per cent transform ran past the bottom of
 * the display AWT reports and came back black, and the same rectangle divided by it showed the form
 * designer. The direction is therefore derived by comparing the displays both toolkits report, and
 * checked here display by display - one at 125 per cent, one at 100, one above the primary with
 * negative coordinates, and one canvas that runs past its display.
 * </p>
 * <p>
 * The derivation is only a first guess, and the checks below hold the rule that outranks it:
 * containment. A rectangle is read only while its whole self lies inside one display. The live
 * evidence is here verbatim - a 125 per cent display that both toolkits report as 2048 by 1280, so the
 * derivation answered pass-through, and a canvas at 466 with a height of 907 whose bottom edge
 * reaches 1373. That rectangle is not clipped and not read; the divided candidate fits and is the
 * one handed over. Refusing a rectangle that does not fit is what makes the wrong space visible: a
 * clip turns the evidence into a picture of the panel beside the designer.
 * </p>
 * <p>
 * The conversion from AWT's image to SWT's is held here too, row by row. It used to write the first
 * row of the frame only, which is why a 1553 by 1018 screen copy reported one row with any non-zero
 * byte in it and the rest black. A one-row picture passed that defect unnoticed, so the checks below
 * are pictures in which every row differs from its neighbours and in which the only paint is in the
 * last row.
 * </p>
 */
public class FormWindowCaptureTest
{
    /** A 24-bit direct palette, the same one the screen copy reads back as. */
    private static final PaletteData RGB = new PaletteData(0xFF0000, 0x00FF00, 0x0000FF); //$NON-NLS-1$

    /**
     * A visible designer is copied from the coordinates AWT reads, which for a display at 125 per cent
     * is the SWT rectangle divided by its transform - not multiplied by it.
     */
    @Test
    public void aVisibleDesignerIsCopiedFromTheCoordinatesAwtReads()
    {
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(446, 466, 1242, 907);
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedY = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);
        AtomicInteger askedHeight = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(view,
            layout(FormWindowCapture.Convention.SWT_DEVICE_PIXELS, display(0, 0, 2048, 1280, 1.25)),
            (x, y, width, height) ->
            {
                askedX.set(x);
                askedY.set(y);
                askedWidth.set(width);
                askedHeight.set(height);
                return frame(width, height);
            });

        assertTrue(outcome.isTaken());
        assertNull(outcome.getProblem());
        assertEquals("the left edge is divided by the display's transform", 356, askedX.get()); //$NON-NLS-1$
        assertEquals(372, askedY.get());
        assertEquals("the right edge rounds up, so the copy covers the whole canvas", 995, //$NON-NLS-1$
            askedWidth.get());
        assertEquals(727, askedHeight.get());
        assertEquals(995, outcome.getFrame().width);
        assertEquals(727, outcome.getFrame().height);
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
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1920, 1080, 1.0)),
            (x, y, width, height) ->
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
     * The convention the process reports is derived from what both toolkits say about the same
     * desktop: identical rectangles mean one space, and SWT reporting AWT's bounds scaled by the
     * display's transform means SWT is reporting device pixels. The direction inside that second case
     * - divide, not multiply - is the one the live check established.
     */
    @Test
    public void theConventionIsPassThroughWhenSwtAndAwtAgree()
    {
        assertEquals(FormWindowCapture.Convention.SAME_UNITS,
            FormWindowCapture.deriveConvention(new int[][] {{0, 0, 1920, 1080}}, //$NON-NLS-1$
                List.of(display(0, 0, 1920, 1080, 1.0))));
    }

    /**
     * A display at 125 per cent: AWT reports 2048 by 1280 and a transform of 1.25, SWT the same
     * display as 2560 by 1600. The rectangle SWT gives is in those 2560 pixels, so it is divided.
     */
    @Test
    public void theConventionIsDevicePixelsWhenSwtReportsTheScaledBounds()
    {
        assertEquals(FormWindowCapture.Convention.SWT_DEVICE_PIXELS,
            FormWindowCapture.deriveConvention(new int[][] {{0, 0, 2560, 1600}}, //$NON-NLS-1$
                List.of(display(0, 0, 2048, 1280, 1.25))));
    }

    /**
     * With no display readable on the SWT side the comparison has nothing to compare, and the scale
     * is all that is left: a process whose AWT side reports a transform other than 1 is reading a
     * user space that differs from the device pixels, and one at 1 has the same numbers both ways.
     */
    @Test
    public void theConventionFallsBackToTheScaleWhenSwtReportsNothing()
    {
        assertEquals(FormWindowCapture.Convention.SWT_DEVICE_PIXELS,
            FormWindowCapture.deriveConvention(new int[0][],
                List.of(display(0, 0, 2048, 1280, 1.25))));
        assertEquals(FormWindowCapture.Convention.SAME_UNITS,
            FormWindowCapture.deriveConvention(new int[0][],
                List.of(display(0, 0, 1920, 1080, 1.0))));
    }

    /**
     * A display above the primary reports negative coordinates, and the rectangle is divided around
     * the display's own origin - so the placement AWT reports is carried through and only the offset
     * inside it is scaled.
     */
    @Test
    public void aDisplayAboveThePrimaryMapsItsNegativeCoordinates()
    {
        FormWindowCapture.ScreenDevice above = display(0, -1600, 2048, 1280, 1.25);

        FormWindowCapture.AwtRectangle region = above.awtRectangle(100, -1500, 200, 100,
            FormWindowCapture.Convention.SWT_DEVICE_PIXELS);

        assertEquals(80, region.getX());
        assertEquals(-1200, region.getY());
        assertEquals(160, region.getWidth());
        assertEquals(80, region.getHeight());
    }

    /**
     * Each display supplies its own scale: a desktop of two displays at different settings must not be
     * mapped with one of them, and the display is chosen in the space the convention describes.
     */
    @Test
    public void eachDisplaySuppliesItsOwnScale()
    {
        FormWindowCapture.ScreenDevice primary = display(0, 0, 2048, 1280, 1.0);
        FormWindowCapture.ScreenDevice scaled = display(0, -1600, 2048, 1280, 1.25);
        FormWindowCapture.ScreenLayout layout = layout(FormWindowCapture.Convention.SWT_DEVICE_PIXELS,
            primary, scaled);

        assertEquals("the primary holds the point in device pixels too", primary, //$NON-NLS-1$
            layout.deviceFor(500, 500, FormWindowCapture.Convention.SWT_DEVICE_PIXELS));
        assertEquals("the display above it holds the point only as device pixels", scaled, //$NON-NLS-1$
            layout.deviceFor(500, -1500, FormWindowCapture.Convention.SWT_DEVICE_PIXELS));

        FormWindowCapture.AwtRectangle onThePrimary =
            primary.awtRectangle(500, 500, 100, 100, FormWindowCapture.Convention.SWT_DEVICE_PIXELS);
        FormWindowCapture.AwtRectangle onTheScaled =
            scaled.awtRectangle(500, -1500, 100, 100, FormWindowCapture.Convention.SWT_DEVICE_PIXELS);

        assertEquals("the primary is not scaled", 500, onThePrimary.getX()); //$NON-NLS-1$
        assertEquals(100, onThePrimary.getWidth());
        assertEquals("the display above it is divided by its own 125 per cent", 400, //$NON-NLS-1$
            onTheScaled.getX());
        assertEquals(80, onTheScaled.getWidth());
    }

    /**
     * A canvas whose divided rectangle runs past the bottom of its display is read under the other
     * convention - the exact shape of the live defect. Both toolkits reported the display as 2048 by
     * 1280, so the derivation answered pass-through, while the canvas rectangle was in device pixels:
     * 466 plus 907 reaches 1373, past that 1280. Containment rejects it and the divided rectangle, 356
     * by 372 of 995 by 727, is the one read. It is not the clipped 814-high rectangle the old code
     * asked for, and the picture is the whole divided canvas rather than a rectangle trimmed to fit.
     */
    @Test
    public void aCanvasPastTheDisplayBottomIsReadUnderTheOtherConvention()
    {
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedY = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);
        AtomicInteger askedHeight = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(446, 466, 1242, 907),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 2048, 1280, 1.25)),
            (x, y, width, height) ->
            {
                askedX.set(x);
                askedY.set(y);
                askedWidth.set(width);
                askedHeight.set(height);
                return frame(width, height);
            });

        assertTrue(outcome.getProblem(), outcome.isTaken());
        assertEquals(356, askedX.get());
        assertEquals(372, askedY.get());
        assertEquals(995, askedWidth.get());
        assertEquals("the divided height, not the 814 a clip would have kept", 727, askedHeight.get()); //$NON-NLS-1$
        assertEquals(995, outcome.getFrame().width);
        assertEquals(727, outcome.getFrame().height);
    }

    /**
     * When both rectangles fit, the one the process derived is used: containment decides whether a
     * candidate may be read, not which one is preferred. A pass-through rectangle at 100,100 of 400 by
     * 400 and its divided 80,80 of 320 by 320 both lie inside a 2048 by 1280 display, and the derived
     * convention is pass-through here.
     */
    @Test
    public void whenBothConventionsFitTheDerivedOneIsUsed()
    {
        AtomicInteger askedX = new AtomicInteger(-1);
        AtomicInteger askedWidth = new AtomicInteger(-1);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(100, 100, 400, 400),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 2048, 1280, 1.25)),
            (x, y, width, height) ->
            {
                askedX.set(x);
                askedWidth.set(width);
                return frame(width, height);
            });

        assertTrue(outcome.isTaken());
        assertEquals("the derived convention is preferred when both fit", 100, askedX.get()); //$NON-NLS-1$
        assertEquals(400, askedWidth.get());
    }

    /**
     * A canvas that runs past its display is refused instead of clipped, and nothing is read. The old
     * code kept the 100 by 100 part that was on the display and handed it over as the designer; that
     * clip is exactly what hid a rectangle which had landed in the wrong space. The refusal quotes the
     * whole rectangle so a reader sees the edge that runs past.
     */
    @Test
    public void aCanvasRunningPastItsDisplayIsRefusedInsteadOfClipped()
    {
        AtomicBoolean read = new AtomicBoolean(false);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(900, 700, 200, 200),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 800, 1.0)),
            (x, y, width, height) ->
            {
                read.set(true);
                return frame(width, height);
            });

        assertFalse(outcome.isTaken());
        assertNull(outcome.getFrame());
        assertFalse("a rectangle that would need a clip must not be read", read.get()); //$NON-NLS-1$
        assertTrue(outcome.getProblem(),
            outcome.getProblem().contains("x=900,y=700,width=200,height=200")); //$NON-NLS-1$
    }

    /**
     * A position no display holds is refused, and the screen is not read: SWT and AWT disagree about
     * where the window is, and a rectangle guessed from that disagreement is exactly the black frame
     * this mapping exists to prevent. The refusal names the position and the displays this process
     * reports, evaluated in the coordinates each convention produced.
     */
    @Test
    public void aCanvasNoDisplayHoldsIsRefusedAndNothingIsRead()
    {
        AtomicBoolean read = new AtomicBoolean(false);

        FormWindowCapture.Outcome outcome = FormWindowCapture.capture(
            FormWindowCapture.EditorView.showing(9000, 9000, 200, 100),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 1000, 1.0)),
            (x, y, width, height) ->
            {
                read.set(true);
                return frame(10, 10);
            });

        assertFalse(outcome.isTaken());
        assertNull(outcome.getFrame());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("no display")); //$NON-NLS-1$
        assertTrue("the refusal names the position", outcome.getProblem().contains("9000")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("and the displays the process sees", //$NON-NLS-1$
            outcome.getProblem().contains("Display0 at x=0,y=0,width=1000,height=1000")); //$NON-NLS-1$
        assertTrue("and the convention it was evaluated under", //$NON-NLS-1$
            outcome.getProblem().contains("sameUnits")); //$NON-NLS-1$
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
        FormWindowCapture.ScreenLayout layout =
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 1000, 1.0));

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
            FormWindowCapture.EditorView.showing(0, 0, 100, 100),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 1000, 1.0)),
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
            FormWindowCapture.EditorView.showing(0, 0, 100, 100),
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 1000, 1.0)),
            (x, y, width, height) -> null);

        assertFalse(outcome.isTaken());
        assertTrue(outcome.getProblem(), outcome.getProblem().contains("came back empty")); //$NON-NLS-1$
    }

    /**
     * The debug trace names the SWT rectangle, every candidate with its rectangle and whether it fit a
     * display, and the convention that was used - the numbers a probe of the same desktop can be
     * compared against when a copy lands somewhere else. The fit verdict is what makes the wrong space
     * visible: the line this one replaced showed only the clipped rectangle, so the edge that ran past
     * the display was already gone from it.
     */
    @Test
    public void theDebugTraceNamesEveryCandidateItsVerdictAndTheConventionUsed()
    {
        FormWindowCapture.ScreenLayout layout =
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 2048, 1280, 1.25));
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(446, 466, 1242, 907);
        FormWindowCapture.Candidate preferred =
            FormWindowCapture.candidate(view, layout, FormWindowCapture.Convention.SAME_UNITS);
        FormWindowCapture.Candidate alternative =
            FormWindowCapture.candidate(view, layout, FormWindowCapture.Convention.SWT_DEVICE_PIXELS);

        String trace = FormWindowCapture.captureTrace(view, preferred, alternative,
            FormWindowCapture.Convention.SWT_DEVICE_PIXELS);

        assertTrue(trace, trace.contains("SWT rectangle x=446,y=466,width=1242,height=907")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("candidate sameUnits: AWT rectangle " //$NON-NLS-1$
            + "x=446,y=466,width=1242,height=907 - fits no display")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("candidate swtDevicePixels: AWT rectangle " //$NON-NLS-1$
            + "x=356,y=372,width=995,height=727 - fits Display0 at " //$NON-NLS-1$
            + "x=0,y=0,width=2048,height=1280, scale 1.25x1.25")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("convention used swtDevicePixels")); //$NON-NLS-1$
    }

    /**
     * A trace of a capture that read nothing says so instead of naming a convention that was never
     * used, so a reader cannot mistake a refused copy for a successful one.
     */
    @Test
    public void theDebugTraceSaysWhenNoCandidateFits()
    {
        FormWindowCapture.ScreenLayout layout =
            layout(FormWindowCapture.Convention.SAME_UNITS, display(0, 0, 1000, 1000, 1.0));
        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.showing(9000, 9000, 200, 100);
        FormWindowCapture.Candidate only =
            FormWindowCapture.candidate(view, layout, FormWindowCapture.Convention.SAME_UNITS);

        String trace = FormWindowCapture.captureTrace(view, only, null, null);

        assertTrue(trace, trace.contains("candidate sameUnits: AWT rectangle " //$NON-NLS-1$
            + "x=9000,y=9000,width=200,height=100 - fits no display")); //$NON-NLS-1$
        assertTrue(trace, trace.contains("convention used none")); //$NON-NLS-1$
    }

    /**
     * A two-row AWT copy becomes two rows of SWT pixels. This is the defect the row loop was written
     * for: the row-only {@code setPixels} overload it replaced wrote the first row and left the second
     * black, which a one-row picture could not tell apart from a correct conversion.
     */
    @Test
    public void aTwoRowCopyKeepsBothRows()
    {
        BufferedImage shot = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        shot.setRGB(0, 0, 0xFF0000);
        shot.setRGB(1, 0, 0x00FF00);
        shot.setRGB(0, 1, 0x0000FF);
        shot.setRGB(1, 1, 0xFFFFFF);

        ImageData image = FormWindowCapture.toImageData(shot);

        assertEquals(2, image.width);
        assertEquals(2, image.height);
        assertEquals(0xFF0000, image.getPixel(0, 0));
        assertEquals(0x00FF00, image.getPixel(1, 0));
        assertEquals(0x0000FF, image.getPixel(0, 1));
        assertEquals(0xFFFFFF, image.getPixel(1, 1));
    }

    /**
     * Every row of a taller copy survives pixel for pixel, with no row shifted into another: a row
     * loop that wrote at the wrong stride, or reused the first row's offset, would pass a picture of
     * one colour and fail this one.
     */
    @Test
    public void aCopyWhereEveryRowHasItsOwnColourSurvivesPixelForPixel()
    {
        int width = 5;
        int height = 9;
        BufferedImage shot = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++)
        {
            for (int x = 0; x < width; x++)
            {
                shot.setRGB(x, y, colourAt(x, y));
            }
        }

        ImageData image = FormWindowCapture.toImageData(shot);

        assertEquals(width, image.width);
        assertEquals(height, image.height);
        assertTrue("the copy has to be taller than one row to test the row loop", height > 1); //$NON-NLS-1$
        for (int y = 0; y < height; y++)
        {
            for (int x = 0; x < width; x++)
            {
                assertEquals("row " + y + ", column " + x, colourAt(x, y), image.getPixel(x, y)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /**
     * A frame whose only paint is in its last row survives: that is the shape the defect produced the
     * other way round - one row of the picture reached the file and every row above it was black - and
     * the row a conversion drops is not always the first.
     */
    @Test
    public void aCopyWithPaintOnlyInItsLastRowSurvives()
    {
        int width = 8;
        int height = 20;
        int lastRow = height - 1;
        BufferedImage shot = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++)
        {
            shot.setRGB(x, lastRow, 0x808080 + x);
        }

        ImageData image = FormWindowCapture.toImageData(shot);

        for (int y = 0; y < lastRow; y++)
        {
            for (int x = 0; x < width; x++)
            {
                assertEquals("row " + y + " is not painted", 0x000000, image.getPixel(x, y)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        for (int x = 0; x < width; x++)
        {
            assertEquals("the last row has to reach the picture", 0x808080 + x, //$NON-NLS-1$
                image.getPixel(x, lastRow));
        }
    }

    /**
     * @param x the column
     * @param y the row
     * @return a colour no other column of the same row and no other row shares
     */
    private static int colourAt(int x, int y)
    {
        return ((x * 37 + 1) << 16) | ((y * 53 + 2) << 8) | ((x * 11 + y * 7) & 0xFF);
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
     * @param convention how SWT reports positions on the made-up desktop
     * @param displays the displays of the made-up desktop
     * @return a layout over them, without a screen
     */
    private static FormWindowCapture.ScreenLayout layout(FormWindowCapture.Convention convention,
        FormWindowCapture.ScreenDevice... displays)
    {
        List<FormWindowCapture.ScreenDevice> desktop = List.of(displays);
        return new FormWindowCapture.ScreenLayout()
        {
            @Override
            public FormWindowCapture.Convention convention()
            {
                return convention;
            }

            @Override
            protected List<FormWindowCapture.ScreenDevice> devices()
            {
                return desktop;
            }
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
