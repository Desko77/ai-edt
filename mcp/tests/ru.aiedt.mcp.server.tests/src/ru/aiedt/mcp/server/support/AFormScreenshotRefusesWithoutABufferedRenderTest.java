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

import org.junit.Test;

/**
 * What the tool can take a picture of, and what it says when it cannot.
 * <p>
 * The render mode decides the surface: EDT's offscreen buffer and the SWT-drawn canvas are readable,
 * the native visualizer's unbuffered window is not. A refusal has to name the VM option that gives
 * EDT the buffer at startup, because that option is the only supported way to get one - the tool no
 * longer turns it on in a running IDE.
 * </p>
 */
public class AFormScreenshotRefusesWithoutABufferedRenderTest
{
    /**
     * The two readable modes map to their surface, and the native one without a buffer maps to none -
     * there is nothing in EDT to read, and the tool must not pretend otherwise.
     */
    @Test
    public void onlyTheReadableModesOfferASurface()
    {
        assertEquals(EditorImageCapture.PictureSource.OFFSCREEN_BUFFER,
            EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.BUFFERED_NATIVE));
        assertEquals(EditorImageCapture.PictureSource.ON_SCREEN_CANVAS,
            EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.SWT_DRAWN));
        assertNull(EditorImageCapture.pictureSourceFor(EditorImageCapture.RenderMode.NATIVE_UNBUFFERED));
        assertNull("an unknown mode has no surface either", //$NON-NLS-1$
            EditorImageCapture.pictureSourceFor(null));
    }

    /**
     * The refusal names the VM option and the file the option goes in, states that nothing was
     * changed, and points at the other supported way to photograph a form.
     */
    @Test
    public void theRefusalNamesTheVmOptionAndTheFileItGoesIn()
    {
        String refusal = EditorImageCapture.bufferedRenderRefusal();

        assertTrue(refusal, refusal.contains("-DnativeFormBufferedLayoutRender=true")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("-vmargs")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("1cedt.ini")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("1cedtc.ini")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("restart EDT")); //$NON-NLS-1$
        assertTrue("the refusal has to say that nothing was changed", //$NON-NLS-1$
            refusal.contains("nothing was changed")); //$NON-NLS-1$
        assertTrue("a refusal with no way forward is a dead end", //$NON-NLS-1$
            refusal.contains("vanessa")); //$NON-NLS-1$
    }

    /**
     * A successful capture carries the surface it came from, and a failed one carries none.
     */
    @Test
    public void aCaptureCarriesTheSurfaceItCameFrom()
    {
        EditorImageCapture.CaptureResult buffered =
            EditorImageCapture.CaptureResult.success("cG5n", EditorImageCapture.PictureSource.OFFSCREEN_BUFFER); //$NON-NLS-1$
        assertTrue(buffered.isSuccess());
        assertNull(buffered.getError());
        assertEquals(EditorImageCapture.PictureSource.OFFSCREEN_BUFFER, buffered.getSource());

        EditorImageCapture.CaptureResult canvas =
            EditorImageCapture.CaptureResult.success("cG5n", EditorImageCapture.PictureSource.ON_SCREEN_CANVAS); //$NON-NLS-1$
        assertEquals(EditorImageCapture.PictureSource.ON_SCREEN_CANVAS, canvas.getSource());

        EditorImageCapture.CaptureResult failed = EditorImageCapture.CaptureResult.error("{\"success\":false}"); //$NON-NLS-1$
        assertFalse(failed.isSuccess());
        assertNull("a failed capture names no surface", failed.getSource()); //$NON-NLS-1$
        assertNotNull(failed.getError());
    }
}
