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

import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.EditorImageCapture;
import ru.aiedt.mcp.server.support.EditorImageCapture.CaptureResult;
import ru.aiedt.mcp.server.support.EditorImageCapture.PictureSource;
import ru.aiedt.mcp.server.support.FormWindowCapture;

/**
 * A frame one colour dominates is not a form, and is not handed over as one.
 * <p>
 * A designer that has not been painted yet answers one flat fill, which a caller reads as a picture
 * of an empty form rather than as a picture that failed. The tool therefore takes such a frame once
 * more after a pause, and refuses when one colour still dominates it - the refusal naming the surface
 * and saying that it came back empty, in the text and in the structured answer.
 * </p>
 * <p>
 * The threshold is a share and not "every pixel is the same" because of the frame this was fixed for:
 * a screen copy taken from a rectangle that was mostly off the display came back 99.89 per cent black
 * with one row of pixels at its edge, and a check that demanded every pixel be equal called that a
 * picture. The share catches it, the boundary at exactly 99 per cent keeps a frame that still has a
 * whole per cent of something else, and both are checked here.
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
        assertEquals("the frame has to be taken a second time before it is called blank", 2, //$NON-NLS-1$
            attempts.get());
        assertTrue(result.getError(), result.getError().contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"drawn\":false")); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"renderMode\":\"windowCapture\"")); //$NON-NLS-1$
        assertTrue("the answer has to say EDT drew nothing", //$NON-NLS-1$
            result.getError().contains("EDT did not draw the form")); //$NON-NLS-1$
        assertTrue("the answer has to say the surface came back empty", //$NON-NLS-1$
            result.getError().contains("the surface came back empty")); //$NON-NLS-1$
        assertTrue("the detail has to say so too", //$NON-NLS-1$
            result.getError().contains("\"renderModeDetail\":\"EDT did not draw the form")); //$NON-NLS-1$
    }

    /**
     * The frame the defect produced - a mostly black picture with one row of something else along its
     * top edge - is refused, twice over. This is the regression: it used to be handed over as a form.
     */
    @Test
    public void aBlackFrameWithAOneRowBorderIsRefused()
    {
        ImageData defect = blackFrameWithOneRowAtTheTop();
        AtomicInteger attempts = new AtomicInteger();

        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            attempts.incrementAndGet();
            return CaptureResult.success(defect, PictureSource.WINDOW_CAPTURE);
        }, PictureSource.WINDOW_CAPTURE);

        assertFalse("a black frame with a strip at its edge is not a form", result.isSuccess()); //$NON-NLS-1$
        assertEquals(2, attempts.get());
        assertTrue(FormScreenshotGrabber.blankFrameAnswer(PictureSource.WINDOW_CAPTURE)
            .contains("\"drawn\":false")); //$NON-NLS-1$
        assertTrue("the detector has to see the strip as too little to be a picture", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(defect));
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
     * The detector knows a flat fill from a form, and calls no frame a picture when there is none.
     */
    @Test
    public void theDetectorKnowsAFlatFillFromAForm()
    {
        assertTrue("a white frame is one flat fill", EditorImageCapture.oneColourDominates(blankFrame())); //$NON-NLS-1$
        assertTrue("so is a black one", EditorImageCapture.oneColourDominates(filled(64, 64, 0x000000))); //$NON-NLS-1$
        assertFalse("one element on the canvas is enough to be a form", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(frameWithOneElement()));

        ImageData paintedCorner = filled(8, 8, 0xFFFFFF);
        paintedCorner.setPixel(0, 0, 0x000000);
        assertFalse("one pixel in the corner is more than a per cent of an 8 by 8 frame", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(paintedCorner));

        assertFalse("a frame that is not there is a missing picture, not a blank one", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(null));
    }

    /**
     * A frame that looks like a form - a page, a caption bar, a field with a border and text - is a
     * picture, however little of it is painted: the detector asks how much one colour covers, and a
     * real designer spends far more than one per cent of its area on everything else.
     */
    @Test
    public void aFormLikeFrameIsAccepted()
    {
        ImageData form = formLikeFrame();
        AtomicInteger attempts = new AtomicInteger();

        CaptureResult result = FormScreenshotGrabber.retakeWhileBlank(() ->
        {
            attempts.incrementAndGet();
            return CaptureResult.success(form, PictureSource.ON_SCREEN_CANVAS);
        }, PictureSource.ON_SCREEN_CANVAS);

        assertTrue(result.isSuccess());
        assertSame(form, result.getImage());
        assertEquals("a picture is not taken twice", 1, attempts.get()); //$NON-NLS-1$
        assertFalse(EditorImageCapture.oneColourDominates(form));
    }

    /**
     * The boundary behaves as documented: a colour covering exactly the threshold leaves a whole per
     * cent of other pixels, which the detector keeps; a pixel more is refused.
     */
    @Test
    public void theDetectorKeepsAFrameAtTheThresholdAndRefusesOnePastIt()
    {
        assertFalse("exactly one per cent of other pixels is a thin picture, not an empty surface", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(frameWithOtherPixels(100)));
        assertTrue("one pixel less of other content and the fill dominates", //$NON-NLS-1$
            EditorImageCapture.oneColourDominates(frameWithOtherPixels(99)));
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
        assertTrue("the answer has to say one colour and how much of the frame it took", //$NON-NLS-1$
            FormScreenshotGrabber.blankFrameAnswer(PictureSource.OFFSCREEN_BUFFER)
                .contains("more than 99 per cent of the pixels")); //$NON-NLS-1$
    }

    /**
     * A screen copy that comes back flat under the convention this process reports is read once more
     * under the other one: the convention is a comparison of what the two toolkits say, and a
     * comparison that could not be made is a guess. The frame from the other interpretation is handed
     * over when it is a picture.
     */
    @Test
    public void aFlatFrameIsRetakenUnderTheOtherConvention()
    {
        AtomicInteger attempts = new AtomicInteger();
        ImageData settled = frameWithOneElement();

        CaptureResult result = FormScreenshotGrabber.retakeUnderTheOtherConvention(
            FormWindowCapture.Convention.SWT_DEVICE_PIXELS, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(blankFrame(), PictureSource.WINDOW_CAPTURE);
            }, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(settled, PictureSource.WINDOW_CAPTURE);
            }, PictureSource.WINDOW_CAPTURE);

        assertTrue(result.isSuccess());
        assertSame(settled, result.getImage());
        assertEquals("one retake, not a third attempt", 2, attempts.get()); //$NON-NLS-1$
    }

    /**
     * A frame that is a picture under the convention this process reports is handed over at once - the
     * other interpretation is not tried after one has answered.
     */
    @Test
    public void aPictureOnTheFirstConventionIsNotRetaken()
    {
        AtomicInteger attempts = new AtomicInteger();
        ImageData picture = frameWithOneElement();

        CaptureResult result = FormScreenshotGrabber.retakeUnderTheOtherConvention(
            FormWindowCapture.Convention.SAME_UNITS, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(picture, PictureSource.WINDOW_CAPTURE);
            }, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(blankFrame(), PictureSource.WINDOW_CAPTURE);
            }, PictureSource.WINDOW_CAPTURE);

        assertTrue(result.isSuccess());
        assertSame(picture, result.getImage());
        assertEquals("a picture is not retaken under the other convention", 1, attempts.get()); //$NON-NLS-1$
    }

    /**
     * When both interpretations come back flat the answer is the empty-frame refusal, never a success:
     * no frame that failed the detector is handed over. That refusal names the two VM options that
     * give EDT an offscreen buffer, because the E2E case accepts a refusal only when it does.
     */
    @Test
    public void twoFlatConventionsAreTheEmptyFrameRefusalWithTheVmOptions()
    {
        AtomicInteger attempts = new AtomicInteger();

        CaptureResult result = FormScreenshotGrabber.retakeUnderTheOtherConvention(
            FormWindowCapture.Convention.SAME_UNITS, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(blankFrame(), PictureSource.WINDOW_CAPTURE);
            }, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(blankFrame(), PictureSource.WINDOW_CAPTURE);
            }, PictureSource.WINDOW_CAPTURE);

        assertFalse(result.isSuccess());
        assertEquals(2, attempts.get());
        assertTrue(result.getError(), result.getError().contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result.getError(), result.getError().contains("\"drawn\":false")); //$NON-NLS-1$

        String message = errorText(result.getError());
        assertTrue("the refusal has to name the VM option that gives EDT an offscreen buffer", //$NON-NLS-1$
            message.contains("-DnativeFormBufferedLayoutRender=true")); //$NON-NLS-1$
        assertTrue("and the buffer directory with its trailing separator", //$NON-NLS-1$
            message.contains("-Djava.io.tmpdir=<dir>\\")); //$NON-NLS-1$
        assertTrue("and the launcher ini the options go in", message.contains("1cedt.ini")); //$NON-NLS-1$
    }

    /**
     * The empty-frame refusal names both VM options, the trailing separator and the launcher file, so
     * a caller left without a picture has the same way forward the visibility refusal gives. The E2E
     * case failed on exactly this text before.
     */
    @Test
    public void theBlankAnswerNamesBothVmOptionsAndTheirLauncherFile()
    {
        String answer = errorText(FormScreenshotGrabber.blankFrameAnswer(PictureSource.WINDOW_CAPTURE));

        assertTrue(answer, answer.contains("-DnativeFormBufferedLayoutRender=true")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("-Djava.io.tmpdir=<dir>\\")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("trailing separator")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("1cedt.ini")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("1cedtc.ini")); //$NON-NLS-1$
        assertTrue("the refusal has to say the form was not drawn", //$NON-NLS-1$
            answer.contains("EDT did not draw the form")); //$NON-NLS-1$
    }

    /**
     * @param answerJson a JSON answer body
     * @return the message a client reads out of it, with the JSON escaping undone - the option
     *         separators arrive escaped in the body itself
     */
    private static String errorText(String answerJson)
    {
        return JsonParser.parseString(answerJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
    }

    /**
     * A refusal on one attempt is not retaken: there is no frame to compare, and the answer that came
     * back is the honest one. Only a frame the detector rejects sends the capture back for the other
     * interpretation.
     */
    @Test
    public void aRefusalUnderTheDerivedConventionIsNotRetaken()
    {
        AtomicInteger attempts = new AtomicInteger();
        String refusal = "{\"success\":false,\"error\":\"the editor tab is not in front\"}"; //$NON-NLS-1$

        CaptureResult result = FormScreenshotGrabber.retakeUnderTheOtherConvention(
            FormWindowCapture.Convention.SWT_DEVICE_PIXELS, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.error(refusal);
            }, () ->
            {
                attempts.incrementAndGet();
                return CaptureResult.success(frameWithOneElement(), PictureSource.WINDOW_CAPTURE);
            }, PictureSource.WINDOW_CAPTURE);

        assertFalse(result.isSuccess());
        assertEquals(refusal, result.getError());
        assertEquals(1, attempts.get());
    }

    /**
     * @return a frame that looks like a form: a white page, a grey frame, a blue caption bar, a field
     *         with a border and some text in it
     */
    private static ImageData formLikeFrame()
    {
        ImageData image = filled(200, 120, 0xFFFFFF);

        for (int x = 0; x < image.width; x++)
        {
            image.setPixel(x, 0, 0x000000);
            image.setPixel(x, image.height - 1, 0x000000);
        }
        for (int y = 0; y < image.height; y++)
        {
            image.setPixel(0, y, 0x000000);
            image.setPixel(image.width - 1, y, 0x000000);
        }
        for (int y = 2; y < 14; y++)
        {
            for (int x = 2; x < image.width - 2; x++)
            {
                image.setPixel(x, y, 0x2F5496);
            }
        }
        for (int y = 30; y < 60; y++)
        {
            for (int x = 10; x < 190; x++)
            {
                image.setPixel(x, y, y == 30 || y == 59 || x == 10 || x == 189 ? 0x404040 : 0xF5F5F5);
            }
        }
        for (int x = 16; x < 120; x += 6)
        {
            for (int y = 34; y < 38; y++)
            {
                image.setPixel(x, y, 0x000000);
                image.setPixel(x + 1, y, 0x000000);
            }
        }
        return image;
    }

    /**
     * @return a frame of one colour, as a designer that has not been painted answers
     */
    private static ImageData blankFrame()
    {
        return filled(8, 8, 0xFFFFFF);
    }

    /**
     * @return the frame the window capture defect produced: black, with one row of something else at
     *         its top edge
     */
    private static ImageData blackFrameWithOneRowAtTheTop()
    {
        ImageData image = filled(640, 480, 0x000000);
        for (int x = 0; x < image.width; x++)
        {
            image.setPixel(x, 0, 0x808080);
        }
        return image;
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
     * A 100 by 100 frame of one colour with a given number of pixels painted in another.
     *
     * @param other how many pixels carry the other colour; 100 is exactly one per cent of the frame
     * @return the frame
     */
    private static ImageData frameWithOtherPixels(int other)
    {
        ImageData image = filled(100, 100, 0x000000);
        for (int index = 0; index < other; index++)
        {
            image.setPixel(index % image.width, index / image.width, 0xFFFFFF);
        }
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
