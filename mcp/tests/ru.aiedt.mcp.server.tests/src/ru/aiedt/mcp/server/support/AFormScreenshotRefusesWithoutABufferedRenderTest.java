/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.junit.Test;

/**
 * What the tool can take a picture of, and what it says when it cannot.
 * <p>
 * The render mode decides the surface: EDT's offscreen buffer, the SWT-drawn canvas and the visible
 * form designer of a natively rendered form all offer one. The last needs the editor on screen, and a
 * refusal has to name the condition that failed together with the two VM options that give EDT a
 * buffer - and the price of buffered mode on Windows, which is a designer that ignores the screen
 * scale.
 * </p>
 */
public class AFormScreenshotRefusesWithoutABufferedRenderTest
{
    /**
     * Every mode maps to the surface a picture comes from; only an unknown mode has none.
     */
    @Test
    public void everyRenderModeOffersASurface()
    {
        assertEquals(EditorImageCapture.PictureSource.OFFSCREEN_BUFFER,
            EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.BUFFERED_NATIVE));
        assertEquals(EditorImageCapture.PictureSource.ON_SCREEN_CANVAS,
            EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.SWT_DRAWN));
        assertEquals("a native-rendered form without a buffer is copied off the screen", //$NON-NLS-1$
            EditorImageCapture.PictureSource.WINDOW_CAPTURE,
            EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.NATIVE_UNBUFFERED));
        assertNull("an unknown mode has no surface", //$NON-NLS-1$
            EditorImageCapture.pictureSourceFor(null));
    }

    /**
     * The refusal names the condition that failed, both VM options and the file they go in, the
     * trailing separator the buffer directory needs, the scale buffered mode costs on Windows, that
     * nothing was changed, and another supported way to photograph a form.
     */
    @Test
    public void theRefusalNamesTheConditionBothOptionsAndTheTrailingSeparator()
    {
        String refusal = EditorImageCapture.windowCaptureRefusal("the EDT window is minimized"); //$NON-NLS-1$

        assertTrue(refusal, refusal.contains("the EDT window is minimized")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("-DnativeFormBufferedLayoutRender=true")); //$NON-NLS-1$
        assertTrue("the buffer directory has to be named too", //$NON-NLS-1$
            refusal.contains("-Djava.io.tmpdir=<dir>\\")); //$NON-NLS-1$
        assertTrue("the trailing separator is not optional", //$NON-NLS-1$
            refusal.contains("trailing separator")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("-vmargs")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("1cedt.ini")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("1cedtc.ini")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("restart")); //$NON-NLS-1$
        assertTrue("the refusal has to say that nothing was changed", //$NON-NLS-1$
            refusal.contains("Nothing was changed")); //$NON-NLS-1$
        assertTrue("buffered mode has a cost and the answer owes it", //$NON-NLS-1$
            refusal.contains("screen scale")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("selects the wrong element")); //$NON-NLS-1$
        assertTrue("a refusal with no way forward is a dead end", //$NON-NLS-1$
            refusal.contains("vanessa")); //$NON-NLS-1$
        assertTrue("the condition has to reach the reader as a whole sentence", //$NON-NLS-1$
            refusal.startsWith("The visible form designer of this form could not be copied off the screen")); //$NON-NLS-1$
    }

    /**
     * A successful capture carries the surface it came from, and a failed one carries none.
     */
    @Test
    public void aCaptureCarriesTheSurfaceItCameFrom()
    {
        ImageData frame = new ImageData(2, 2, 24, new PaletteData(0xFF0000, 0x00FF00, 0x0000FF)); //$NON-NLS-1$
        EditorImageCapture.CaptureResult buffered =
            EditorImageCapture.CaptureResult.success(frame, EditorImageCapture.PictureSource.OFFSCREEN_BUFFER);
        assertTrue(buffered.isSuccess());
        assertNull(buffered.getError());
        assertEquals(EditorImageCapture.PictureSource.OFFSCREEN_BUFFER, buffered.getSource());
        assertEquals(frame, buffered.getImage());

        EditorImageCapture.CaptureResult window =
            EditorImageCapture.CaptureResult.success(frame, EditorImageCapture.PictureSource.WINDOW_CAPTURE);
        assertEquals(EditorImageCapture.PictureSource.WINDOW_CAPTURE, window.getSource());

        EditorImageCapture.CaptureResult failed = EditorImageCapture.CaptureResult.error("{\"success\":false}"); //$NON-NLS-1$
        assertFalse(failed.isSuccess());
        assertNull("a failed capture names no surface", failed.getSource()); //$NON-NLS-1$
        assertNull("a failed capture carries no picture", failed.getImage()); //$NON-NLS-1$
        assertNotNull(failed.getError());
    }
}
