/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.junit.Test;

import ru.aiedt.mcp.server.support.EditorImageCapture;
import ru.aiedt.mcp.server.support.EditorImageCapture.CaptureResult;
import ru.aiedt.mcp.server.support.EditorImageCapture.PictureSource;

/**
 * A frame of one colour is not a form, and is not handed over as one.
 * <p>
 * A designer that has not been painted yet answers one flat fill, which a caller reads as a picture
 * of an empty form rather than as a picture that failed. The tool therefore takes such a frame once
 * more after a pause, and refuses when it is still flat - the refusal naming the surface and saying
 * that EDT drew nothing on it, in the text and in the structured answer.
 * </p>
 */
public class AFormScreenshotRefusesABlankFrameTest
{
    /** A 24-bit direct palette, the same one every capture reads back as. */
    private static final PaletteData RGB = new PaletteData(0xFF0000, 0x00FF00, 0x0000FF); //$NON-NLS-1$

    /**
     * A flat frame is taken twice, and then refused instead of being returned as the form.
     */
    @Test
    public void aFlatFrameIsTakenOnceMoreAndThenRefused()
    {
        AtomicInteger attempts = new AtomicInteger();
        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            attempts.incrementAndGet();
            return CaptureResult.success(blankFrame(), PictureSource.WINDOW_CAPTURE);
        }, PictureSource.WINDOW_CAPTURE);

        assertFalse(result.isSuccess());
        assertEquals("the frame has to be taken a second time before it is called blank", 2, attempts.get()); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"drawn\":false")); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"renderMode\":\"windowCapture\"")); //$NON-NLS-1$
        assertTrue("the answer has to say EDT drew nothing", //$NON-NLS-1$
            result.getError().contains("EDT did not draw the form")); //$NON-NLS-1$
        assertTrue("the detail has to say so too", //$NON-NLS-1$
            result.getError().contains("\"renderModeDetail\":\"EDT did not draw the form")); //$NON-NLS-1$
    }

    /**
     * A frame that came back with a trickle of paint on it - one element, one border - is a form and is
     * accepted on the first attempt; nothing is taken twice and nothing is refused.
     */
    @Test
    public void aFrameWithSomethingDrawnOnItIsAcceptedAtOnce()
    {
        AtomicInteger attempts = new AtomicInteger();
        ImageData drawn = frameWithOneElement();

        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            attempts.incrementAndGet();
            return CaptureResult.success(drawn, PictureSource.OFFSCREEN_BUFFER);
        }, PictureSource.OFFSCREEN_BUFFER);

        assertTrue(result.isSuccess());
        assertSame(drawn, result.getImage());
        assertEquals(PictureSource.OFFSCREEN_BUFFER, result.getSource());
        assertEquals(1, attempts.get());
    }

    /**
     * A designer that was still settling when the first frame was taken is accepted on the second:
     * the pause is what the second attempt is for.
     */
    @Test
    public void aFrameThatSettlesOnTheSecondAttemptIsAccepted()
    {
        AtomicInteger attempts = new AtomicInteger();
        ImageData settled = frameWithOneElement();

        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            if (attempts.incrementAndGet() == 1)
            {
                return CaptureResult.success(blankFrame(), PictureSource.ON_SCREEN_CANVAS);
            }
            return CaptureResult.success(settled, PictureSource.ON_SCREEN_CANVAS);
        }, PictureSource.ON_SCREEN_CANVAS);

        assertTrue(result.isSuccess());
        assertSame(settled, result.getImage());
        assertEquals(2, attempts.get());
    }

    /**
     * A refusal is not retaken: there is no frame to compare, and the second attempt would only
     * repeat the same refusal.
     */
    @Test
    public void aRefusalIsReturnedWithoutASecondAttempt()
    {
        AtomicInteger attempts = new AtomicInteger();
        String refusal = "{\"success\":false,\"error\":\"the editor tab is not in front\"}"; //$NON-NLS-1$

        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            attempts.incrementAndGet();
            return CaptureResult.error(refusal);
        }, PictureSource.WINDOW_CAPTURE);

        assertFalse(result.isSuccess());
        assertEquals(refusal, result.getError());
        assertEquals(1, attempts.get());
    }

    /**
     * The detector knows a flat fill from a form, and calls no frame a form when there is none.
     */
    @Test
    public void theDetectorKnowsAFlatFillFromAForm()
    {
        assertTrue("a frame of one colour is not a form", //$NON-NLS-1$
            EditorImageCapture.isUniformColour(blankFrame()));
        assertFalse("one element on the canvas is enough to be a form", //$NON-NLS-1$
            EditorImageCapture.isUniformColour(frameWithOneElement()));

        ImageData paintedCorner = filled(8, 8, 0xFFFFFF);
        paintedCorner.setPixel(0, 0, 0x000000);
        assertFalse("the first pixel is the reference, not the whole answer", //$NON-NLS-1$
            EditorImageCapture.isUniformColour(paintedCorner));

        assertFalse("a frame that is not there is not a uniform one either", //$NON-NLS-1$
            EditorImageCapture.isUniformColour(null));
    }

    /**
     * Every surface names itself in the answer, so a caller can tell a blank buffer from a blank
     * screen copy.
     */
    @Test
    public void theBlankAnswerNamesTheSurface()
    {
        assertTrue(FormScreenshotGrabber.blankFrameAnswer(PictureSource.WINDOW_CAPTURE)
            .contains("visible form designer taken from the screen")); //$NON-NLS-1$
        assertTrue(FormScreenshotGrabber.blankFrameAnswer(PictureSource.OFFSCREEN_BUFFER)
            .contains("offscreen buffer")); //$NON-NLS-1$
        assertTrue(FormScreenshotGrabber.blankFrameAnswer(PictureSource.ON_SCREEN_CANVAS)
            .contains("visible WYSIWYG canvas")); //$NON-NLS-1$
    }

    /**
     * @return a frame of one colour, as a designer that has not been painted answers
     */
    private static ImageData blankFrame()
    {
        return filled(8, 8, 0xFFFFFF);
    }

    /**
     * @return a frame with one element drawn on it
     */
    private static ImageData frameWithOneElement()
    {
        ImageData image = filled(8, 8, 0xFFFFFF);
        image.setPixel(3, 3, 0x000000);
        return image;
    }

    /**
     * @param width the frame's width
     * @param height the frame's height
     * @param colour the fill, as RGB
     * @return the frame
     */
    private static ImageData filled(int width, int height, int colour)
    {
        ImageData image = new ImageData(width, height, 24, RGB);
        for (int y = 0; y < height; y++)
        {
            for (int x = 0; x < width; x++)
            {
                image.setPixel(x, y, colour);
            }
        }
        return image;
    }
}
