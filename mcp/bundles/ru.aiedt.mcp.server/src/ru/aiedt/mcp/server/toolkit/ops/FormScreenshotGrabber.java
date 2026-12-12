/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.widgets.Display;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.EditorImageCapture;
import ru.aiedt.mcp.server.support.EditorImageCapture.CaptureResult;
import ru.aiedt.mcp.server.support.ReflectionAccess;

/**
 * Hands an agent a picture of a 1C form the way EDT draws it in its WYSIWYG editor.
 * <p>
 * The heavy lifting (opening the editor, reading the pixels out of EDT's render surfaces) lives in
 * {@link EditorImageCapture}; this tool is the thin front door that reads the request, checks which
 * render mode the session runs in, runs the capture on the SWT thread, and decides whether to return
 * the picture inline or drop it on disk.
 * </p>
 * <p>
 * The tool follows the render mode the user started EDT with and never changes it: the mode is a
 * session-wide setting, and flipping it for one picture would relayout every form the user has open.
 * What it can do therefore depends on the mode, and the answer says which one the picture came from -
 * the offscreen buffer EDT fills when started with {@code -DnativeFormBufferedLayoutRender=true}, or
 * the visible WYSIWYG canvas when the form is drawn by SWT. When the native visualizer paints the
 * form window and keeps no buffer, EDT holds no image at all: the call refuses and names that VM
 * option instead of pretending otherwise.
 * </p>
 * <p>
 * The capture itself runs through {@code Display.syncExec} because EDT will only give an image up on
 * the thread that owns it, and that same thread is the one building the editor - so this tool blocks
 * for as long as the editor takes to settle.
 * </p>
 */
public class FormScreenshotGrabber implements IMcpTool
{
    public static final String NAME = "get_form_screenshot"; //$NON-NLS-1$

    /** Reflection name of the field on EDT's form editor page that holds the WYSIWYG canvas viewer. */
    private static final String FIELD_WYSIWYG_VIEWER = "wysiwygViewer"; //$NON-NLS-1$

    /** How many times to pump the SWT event queue while the freshly opened editor finds its feet. */
    private static final int SETTLE_ATTEMPTS = 5;
    private static final long SETTLE_STEP_MS = 100L;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Grabs a PNG snapshot of the form shown in EDT's WYSIWYG editor. " //$NON-NLS-1$
            + "With a metadata FQN path it opens that form and brings it to the front first; " //$NON-NLS-1$
            + "activePage switches a Page element of the form to the front before the capture. " //$NON-NLS-1$
            + "The answer names the render mode the picture came from: the resource is named " //$NON-NLS-1$
            + "ItemForm-bufferedNative.png for the offscreen buffer EDT rendered the form into, or " //$NON-NLS-1$
            + "ItemForm-canvas.png for a print of the visible WYSIWYG canvas. EDT renders into that " //$NON-NLS-1$
            + "buffer only when it is started with the VM option -DnativeFormBufferedLayoutRender=true; " //$NON-NLS-1$
            + "a native-rendered form without it keeps no image to hand over, so the call is refused " //$NON-NLS-1$
            + "with the option and where it goes. With savePath the confirmation JSON carries renderMode."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "Name of the EDT project. Needed only when formPath is given.") //$NON-NLS-1$
            .stringProperty("formPath", //$NON-NLS-1$
                "Metadata FQN path leading to the form. " //$NON-NLS-1$
                    + "Pattern: 'MetadataType.ObjectName.Forms.FormName' or 'CommonForm.FormName'. " //$NON-NLS-1$
                    + "For instance: 'Catalog.Products.Forms.ItemForm', 'Document.SalesOrder.Forms.DocumentForm', " //$NON-NLS-1$
                    + "'CommonForm.MyForm'. Leave unset to capture whichever form editor is currently active.") //$NON-NLS-1$
            .booleanProperty("refresh", "Forces the WYSIWYG view to redraw before the capture is taken (defaults to false)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("activePage", //$NON-NLS-1$
                "Name of a Page element within the form to switch to before capturing. " //$NON-NLS-1$
                    + "formPath must also be given. The search walks the whole form by element name; " //$NON-NLS-1$
                    + "when several Page elements share that name, the first one found depth-first wins. " //$NON-NLS-1$
                    + "When no matching page exists, the error response lists the pages that are available.") //$NON-NLS-1$
            .stringProperty("savePath", //$NON-NLS-1$
                "Optional absolute path to save the captured PNG to (missing parent folders are " //$NON-NLS-1$
                    + "created automatically). Once set, the tool writes the file to disk and answers with a compact " //$NON-NLS-1$
                    + "JSON object {savedPath, width, height, bytes, renderMode, renderModeDetail} rather than the " //$NON-NLS-1$
                    + "inline image data - handy for keeping a large base64 payload out of the conversation. " //$NON-NLS-1$
                    + "Leaving it unset returns the PNG inline as an embedded image resource, same as before.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.IMAGE;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        return pictureFileName(formBaseName(params),
            EditorImageCapture.pictureSourceFor(EditorImageCapture.currentRenderMode()));
    }

    /**
     * Names the resource a picture arrives as, so that its name says which render mode the picture
     * came from even to a client that only shows the resource.
     *
     * @param formBaseName the form's own name, without an extension
     * @param source the surface the picture came from, or <code>null</code> when there is none
     * @return the file name for the picture
     */
    static String pictureFileName(String formBaseName, EditorImageCapture.PictureSource source)
    {
        if (source == null)
        {
            return formBaseName + ".png"; //$NON-NLS-1$
        }
        return formBaseName + "-" + source.getTag() + ".png"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * @param params the call's arguments
     * @return the form's simple name, or {@code form} when the call named no form
     */
    private static String formBaseName(Map<String, String> params)
    {
        String formPath = params.get("formPath"); //$NON-NLS-1$
        if (formPath != null && !formPath.isEmpty())
        {
            String[] segments = formPath.split("\\."); //$NON-NLS-1$
            if (segments.length > 0)
            {
                return segments[segments.length - 1];
            }
        }
        return "form"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String formPath = JsonUtils.extractStringArgument(params, "formPath"); //$NON-NLS-1$
        boolean refresh = "true".equalsIgnoreCase(JsonUtils.extractStringArgument(params, "refresh")); //$NON-NLS-1$ //$NON-NLS-2$
        String activePage = JsonUtils.extractStringArgument(params, "activePage"); //$NON-NLS-1$
        String savePath = JsonUtils.extractStringArgument(params, "savePath"); //$NON-NLS-1$

        boolean hasFormPath = formPath != null && !formPath.isEmpty();
        if (hasFormPath && (projectName == null || projectName.isEmpty()))
        {
            return ToolResult.error("projectName must be set whenever formPath is provided").toJson(); //$NON-NLS-1$
        }

        if (activePage != null && !activePage.isEmpty() && !hasFormPath)
        {
            return ToolResult.error("activePage cannot be used without formPath").toJson(); //$NON-NLS-1$
        }

        // The render mode is a session-wide setting that this tool never changes. Asking first keeps
        // a refusal cheap: no editor is closed or reopened for a picture that cannot be taken.
        EditorImageCapture.PictureSource source =
            EditorImageCapture.pictureSourceFor(EditorImageCapture.currentRenderMode());
        if (source == null)
        {
            return ToolResult.error(EditorImageCapture.bufferedRenderRefusal()).toJson();
        }

        Display display = Display.getDefault();
        if (display == null || display.isDisposed())
        {
            return ToolResult.error("No display is available").toJson(); //$NON-NLS-1$
        }

        AtomicReference<CaptureResult> captured = new AtomicReference<>();
        display.syncExec(() -> captured.set(capture(projectName, formPath, refresh, activePage, source)));
        CaptureResult result = captured.get();

        if (!result.isSuccess())
        {
            return result.getError();
        }

        if (savePath != null && !savePath.isEmpty())
        {
            return writePngToDisk(result.getBase64Data(), savePath, result.getSource());
        }

        return result.getBase64Data();
    }

    /**
     * Runs the capture on the SWT thread. Finds the editor page (opening one when a path was given),
     * optionally flips to a Page, and reads the picture out of the surface the session's render mode
     * offers. Any failure comes back as a {@link CaptureResult} carrying a ready-to-return JSON error
     * body.
     *
     * @param projectName the project, or {@code null} when capturing the already-active editor
     * @param formPath the form to open, or {@code null} to use the active editor
     * @param refresh whether to ask the viewer to redraw first
     * @param activePage a Page element to bring to the front, or {@code null}
     * @param source the surface the session's render mode offers; never {@code null}
     * @return the capture, or the reason there is not one
     */
    private CaptureResult capture(String projectName, String formPath, boolean refresh, String activePage,
        EditorImageCapture.PictureSource source)
    {
        try
        {
            Object editorPage;

            if (formPath != null && !formPath.isEmpty())
            {
                String openError = EditorImageCapture.openAndActivateForm(projectName, formPath);
                if (openError != null)
                {
                    return CaptureResult.error(openError);
                }

                // The editor builds on this very thread; pump the queue so it can.
                Display display = Display.getCurrent();
                for (int step = 0; step < SETTLE_ATTEMPTS; step++)
                {
                    EditorImageCapture.processEvents(display);
                    sleep(SETTLE_STEP_MS);
                }

                editorPage = EditorImageCapture.waitForFormEditorPage();
                if (editorPage == null)
                {
                    return CaptureResult.error(ToolResult.error(
                        "The form editor opened, but its WYSIWYG page is not ready yet. " //$NON-NLS-1$
                            + "The form might still be loading.").toJson()); //$NON-NLS-1$
                }
            }
            else
            {
                editorPage = EditorImageCapture.getActiveFormEditorPage();
                if (editorPage == null)
                {
                    return CaptureResult.error(ToolResult.error(
                        "Could not find an active form editor page. " //$NON-NLS-1$
                            + "Pass formPath to have the tool open a form automatically.").toJson()); //$NON-NLS-1$
                }
            }

            if (activePage != null && !activePage.isEmpty())
            {
                String pageError = EditorImageCapture.activatePageInForm(editorPage, activePage);
                if (pageError != null)
                {
                    return CaptureResult.error(pageError);
                }
            }

            Object wysiwygViewer = ReflectionAccess.getFieldValue(editorPage, FIELD_WYSIWYG_VIEWER);
            if (wysiwygViewer == null)
            {
                return CaptureResult.error(ToolResult.error("WYSIWYG viewer is unavailable").toJson()); //$NON-NLS-1$
            }

            if (refresh)
            {
                EditorImageCapture.refreshViewer(wysiwygViewer);
            }

            return source == EditorImageCapture.PictureSource.OFFSCREEN_BUFFER
                ? bufferedCapture(wysiwygViewer, source) : canvasCapture(wysiwygViewer, source);
        }
        catch (Exception e)
        {
            Activator.logError("Could not capture form screenshot", e); //$NON-NLS-1$
            return CaptureResult.error(
                ToolResult.error("Could not capture form screenshot: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
    }

    /**
     * Reads the picture EDT rendered into its offscreen buffer - the whole laid-out form.
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @param source the surface being read
     * @return the capture, or the refusal for a representation that held no image
     */
    private CaptureResult bufferedCapture(Object wysiwygViewer, EditorImageCapture.PictureSource source)
    {
        try
        {
            ImageData imageData = EditorImageCapture.extractFormImageData(wysiwygViewer);
            if (imageData == null || imageData.width <= 0 || imageData.height <= 0)
            {
                return CaptureResult.error(
                    ToolResult.error(EditorImageCapture.missingBufferedImageRefusal()).toJson());
            }
            return CaptureResult.success(EditorImageCapture.encodePng(imageData), source);
        }
        catch (Exception e)
        {
            Activator.logError("Could not read the buffered form image", e); //$NON-NLS-1$
            return CaptureResult.error(
                ToolResult.error("Could not read the buffered form image: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
    }

    /**
     * Prints the visible WYSIWYG canvas.
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @param source the surface being read
     * @return the capture, or the refusal for a canvas that could not be printed
     */
    private CaptureResult canvasCapture(Object wysiwygViewer, EditorImageCapture.PictureSource source)
    {
        try
        {
            ImageData imageData = EditorImageCapture.captureControlImageData(wysiwygViewer);
            if (imageData == null || imageData.width <= 0 || imageData.height <= 0)
            {
                return CaptureResult.error(ToolResult.error(EditorImageCapture.missingCanvasRefusal()).toJson());
            }
            return CaptureResult.success(EditorImageCapture.encodePng(imageData), source);
        }
        catch (Exception e)
        {
            Activator.logError("Could not print the WYSIWYG canvas", e); //$NON-NLS-1$
            return CaptureResult.error(
                ToolResult.error("Could not print the WYSIWYG canvas: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
    }

    /**
     * Writes the captured PNG to {@code savePath} (making parent folders) and returns a small JSON
     * confirmation instead of the base64 blob, naming the render mode the picture came from. The PNG
     * is decoded first so the reported byte count and dimensions are real. A capture that succeeds
     * but cannot be written is reported as such.
     *
     * @param base64 the PNG, base64 encoded
     * @param savePath where to write it
     * @param source the surface the picture came from
     * @return a JSON success body with the absolute path, byte size, dimensions and render mode, or a
     *         JSON error
     */
    private String writePngToDisk(String base64, String savePath, EditorImageCapture.PictureSource source)
    {
        try
        {
            byte[] png = Base64.getDecoder().decode(base64);
            Path path = Paths.get(savePath);
            Path parent = path.getParent();
            if (parent != null)
            {
                Files.createDirectories(parent);
            }
            Files.write(path, png);

            ToolResult ok = ToolResult.success()
                .put("savedPath", path.toAbsolutePath().toString()) //$NON-NLS-1$
                .put("bytes", png.length); //$NON-NLS-1$
            int[] dims = readPngDimensions(png);
            if (dims != null)
            {
                ok.put("width", dims[0]).put("height", dims[1]); //$NON-NLS-1$ //$NON-NLS-2$
            }
            putRenderMode(ok, source);
            return ok.put("message", "PNG screenshot saved.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            Activator.logError("Could not write form screenshot to " + savePath, e); //$NON-NLS-1$
            return ToolResult.error("Captured the screenshot but failed to write it to '" + savePath //$NON-NLS-1$
                + "': " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Adds the render mode to a JSON answer: the short tag a client can compare, and the surface in
     * words. Package-private so the answer shape can be checked without a running workbench.
     *
     * @param result the answer being built
     * @param source the surface the picture came from
     */
    static void putRenderMode(ToolResult result, EditorImageCapture.PictureSource source)
    {
        if (source == null)
        {
            return;
        }
        result.put("renderMode", source.getTag()) //$NON-NLS-1$
            .put("renderModeDetail", source.getDetail()); //$NON-NLS-1$
    }

    /**
     * Reads the pixel dimensions out of a PNG's IHDR chunk. The width sits at byte offset 16 and the
     * height at 20 (past the 8-byte signature, the 4-byte chunk length, and the "IHDR" tag), both
     * big-endian. Returns {@code null} for a buffer too short to hold an IHDR or for nonsensical values.
     *
     * @param png the PNG bytes
     * @return {@code {width, height}}, or {@code null}
     */
    private static int[] readPngDimensions(byte[] png)
    {
        if (png == null || png.length < 24)
        {
            return null;
        }
        int width = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16)
            | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
        int height = ((png[20] & 0xFF) << 24) | ((png[21] & 0xFF) << 16)
            | ((png[22] & 0xFF) << 8) | (png[23] & 0xFF);
        if (width <= 0 || height <= 0)
        {
            return null;
        }
        return new int[] {width, height};
    }

    /**
     * Sleeps for a short while, ending early if interrupted and leaving the interruption recorded on
     * the thread. Used between event-queue pumps while the editor settles.
     *
     * @param millis how long to wait
     */
    private static void sleep(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
