/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ru.aiedt.mcp.server.support.EditorImageCapture.PictureSource;
import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * A form picture says which surface it came from, in the answer a caller actually receives.
 * <p>
 * The wire shapes an image answer as one embedded binary resource, so the resource name is where the
 * surface can ride along without disturbing the picture; the {@code savePath} answer is JSON and
 * carries it as fields. The tool's own description promises both, and names the visibility the screen
 * copy needs, both VM options a buffered picture needs - including the trailing separator of the
 * buffer directory - and what buffered mode costs on Windows.
 * </p>
 */
public class AFormScreenshotNamesItsRenderModeTest
{
    /**
     * The embedded resource is named after the surface: the buffer, the canvas, or the screen copy.
     */
    @Test
    public void theResourceNameNamesTheSurface()
    {
        assertEquals("ItemForm-bufferedNative.png", //$NON-NLS-1$
            FormScreenshotGrabber.pictureFileName("ItemForm", PictureSource.OFFSCREEN_BUFFER)); //$NON-NLS-1$
        assertEquals("ItemForm-canvas.png", //$NON-NLS-1$
            FormScreenshotGrabber.pictureFileName("ItemForm", PictureSource.ON_SCREEN_CANVAS)); //$NON-NLS-1$
        assertEquals("ItemForm-windowCapture.png", //$NON-NLS-1$
            FormScreenshotGrabber.pictureFileName("ItemForm", PictureSource.WINDOW_CAPTURE)); //$NON-NLS-1$
        assertEquals("ItemForm.png", FormScreenshotGrabber.pictureFileName("ItemForm", null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The saved-file answer carries the surface as a comparable tag and as words.
     */
    @Test
    public void theSavedFileAnswerCarriesTheRenderMode()
    {
        ToolResult saved = ToolResult.success().put("savedPath", "shots/ItemForm.png"); //$NON-NLS-1$ //$NON-NLS-2$
        FormScreenshotGrabber.putRenderMode(saved, PictureSource.ON_SCREEN_CANVAS);

        String json = saved.toJson();
        assertTrue(json, json.contains("\"renderMode\":\"canvas\"")); //$NON-NLS-1$
        assertTrue(json, json.contains("\"renderModeDetail\":")); //$NON-NLS-1$
        assertTrue(json, json.contains("visible WYSIWYG canvas")); //$NON-NLS-1$

        ToolResult buffered = ToolResult.success();
        FormScreenshotGrabber.putRenderMode(buffered, PictureSource.OFFSCREEN_BUFFER);
        assertTrue(buffered.toJson(), buffered.toJson().contains("\"renderMode\":\"bufferedNative\"")); //$NON-NLS-1$

        ToolResult onScreen = ToolResult.success();
        FormScreenshotGrabber.putRenderMode(onScreen, PictureSource.WINDOW_CAPTURE);
        assertTrue(onScreen.toJson(), onScreen.toJson().contains("\"renderMode\":\"windowCapture\"")); //$NON-NLS-1$
        assertTrue(onScreen.toJson(), onScreen.toJson().contains("visible form designer")); //$NON-NLS-1$

        ToolResult noSurface = ToolResult.success();
        FormScreenshotGrabber.putRenderMode(noSurface, null);
        assertFalse("a picture that was not taken names no mode", //$NON-NLS-1$
            noSurface.toJson().contains("renderMode")); //$NON-NLS-1$
    }

    /**
     * The tool's description tells the caller what it gets: the surface in the answer, the visibility
     * the screen copy needs, that such a copy can come back empty and is then refused, both VM
     * options, the trailing separator, and the scale buffered mode ignores on Windows.
     */
    @Test
    public void theDescriptionNamesTheSurfaceTheOptionsAndTheirCost()
    {
        String description = new FormScreenshotGrabber().getDescription();

        assertTrue(description, description.contains("render mode")); //$NON-NLS-1$
        assertTrue(description, description.contains("bufferedNative")); //$NON-NLS-1$
        assertTrue(description, description.contains("canvas")); //$NON-NLS-1$
        assertTrue("the screen copy is the default on Windows", //$NON-NLS-1$
            description.contains("windowCapture")); //$NON-NLS-1$
        assertTrue("and it needs the editor on screen", description.contains("visible and unobstructed")); //$NON-NLS-1$
        assertTrue(description, description.contains("-DnativeFormBufferedLayoutRender=true")); //$NON-NLS-1$
        assertTrue(description, description.contains("-Djava.io.tmpdir=<dir>\\")); //$NON-NLS-1$
        assertTrue("the trailing separator is the difference between a picture and a grey designer", //$NON-NLS-1$
            description.contains("trailing separator")); //$NON-NLS-1$
        assertTrue(description, description.contains("screen scale")); //$NON-NLS-1$
        assertTrue(description, description.contains("renderMode")); //$NON-NLS-1$
        assertTrue("a frame that one colour dominates is refused, and the description says so", //$NON-NLS-1$
            description.contains("99 per cent")); //$NON-NLS-1$
        assertTrue("a screen copy that comes back empty is refused, not handed over", //$NON-NLS-1$
            description.contains("comes back empty")); //$NON-NLS-1$
    }

    /**
     * Every surface the capture can name carries a non-empty tag and a non-empty description, so an
     * answer can never say "a picture" without saying where it came from.
     */
    @Test
    public void everyPictureSurfaceHasATag()
    {
        for (PictureSource source : PictureSource.values())
        {
            assertFalse(source.name(), source.getTag().isEmpty());
            assertFalse(source.name(), source.getDetail().isEmpty());
        }
    }
}
