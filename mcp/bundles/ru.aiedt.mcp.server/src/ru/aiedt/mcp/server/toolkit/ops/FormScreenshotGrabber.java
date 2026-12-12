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
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.EditorImageCapture;
import ru.aiedt.mcp.server.support.EditorImageCapture.CaptureResult;
import ru.aiedt.mcp.server.support.FormWindowCapture;
import ru.aiedt.mcp.server.support.ReflectionAccess;

/**
 * Hands an agent a picture of a 1C form the way EDT draws it in its WYSIWYG editor.
 * <p>
 * The heavy lifting (opening the editor, reading the pixels out of EDT's render surfaces) lives in
 * {@link EditorImageCapture} and {@link FormWindowCapture}; this tool is the thin front door that reads
 * the request, checks which render mode the session runs in, runs the capture on the SWT thread, and
 * decides whether to return the picture inline or drop it on disk.
 * </p>
 * <p>
 * The tool follows the render mode the user started EDT with and never changes it: the mode is a
 * session-wide setting, and flipping it for one picture would relayout every form the user has open.
 * What it can do therefore depends on the mode, and the answer says which surface the picture came
 * from - the offscreen buffer EDT fills when started with {@code -DnativeFormBufferedLayoutRender=true},
 * the visible WYSIWYG canvas when the form is drawn by SWT, or, when the native visualizer paints the
 * form window and keeps no buffer (the default on Windows), a copy of the visible form designer taken
 * off the screen. A copy of the screen needs the editor to be visible, so a minimized window or
 * another editor tab in front is refused with that condition named, together with the two VM options
 * that give EDT a buffer and the cost of turning them on.
 * </p>
 * <p>
 * A picture can be taken and still be no picture of a form: a frame one colour covers almost all of -
 * what a designer that has not been painted yet answers, and what a screen copy reads when the
 * rectangle was not on the display - is not a form. The tool takes such a frame once more after a pause
 * and, when one colour still dominates it, refuses rather than handing an empty rectangle over as the
 * form. The share rather than "every pixel is the same" is the test, because the screen copy of the
 * defect this tool was fixed for was 99.89 per cent one colour with one row of pixels at its edge.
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
            + "The answer names the surface the picture came from as its render mode, and the " //$NON-NLS-1$
            + "resource name carries it: " //$NON-NLS-1$
            + "ItemForm-windowCapture.png is a copy of the visible form designer taken from the " //$NON-NLS-1$
            + "screen - the default on Windows - so the editor has to be visible and unobstructed " //$NON-NLS-1$
            + "there; ItemForm-bufferedNative.png is the offscreen buffer EDT renders the whole " //$NON-NLS-1$
            + "laid-out form into, which needs both -DnativeFormBufferedLayoutRender=true and " //$NON-NLS-1$
            + "-Djava.io.tmpdir=<dir>\\ with the trailing separator after -vmargs in 1cedt.ini and a " //$NON-NLS-1$
            + "restart (EDT joins that directory and the buffer file name without one, and in " //$NON-NLS-1$
            + "buffered mode the Windows designer ignores the screen scale, so elements look " //$NON-NLS-1$
            + "enlarged and a click in the canvas selects the wrong element); ItemForm-canvas.png is " //$NON-NLS-1$
            + "a print of the visible canvas when SWT draws the form. A frame one colour covers " //$NON-NLS-1$
            + "almost entirely - 99 per cent of it or more - is refused rather than returned as the " //$NON-NLS-1$
            + "form: on some sessions the screen copy comes back empty, and the tool then refuses " //$NON-NLS-1$
            + "instead of handing over a black frame. With savePath the confirmation JSON " //$NON-NLS-1$
            + "carries renderMode and renderModeDetail."; //$NON-NLS-1$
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
     * Names the resource a picture arrives as, so that its name says which surface the picture came
     * from even to a client that only shows the resource.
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

        // The render mode is a session-wide setting that this tool never changes. Asking first
        // decides which surface the picture is read from - and keeps a refusal cheap: no editor is
        // closed or reopened for a picture that cannot be taken.
        EditorImageCapture.PictureSource source =
            EditorImageCapture.pictureSourceFor(EditorImageCapture.currentRenderMode());
        if (source == null)
        {
            return ToolResult.error(
                "EDT did not report how it draws forms in this session, so there is no surface to take a picture from") //$NON-NLS-1$
                .toJson();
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

        String base64 = EditorImageCapture.encodePng(result.getImage());
        if (savePath != null && !savePath.isEmpty())
        {
            return writePngToDisk(base64, savePath, result.getSource());
        }

        return base64;
    }

    /**
     * Runs the capture on the SWT thread. Finds the editor page (opening one when a path was given),
     * optionally flips to a Page, and reads the picture out of the surface the session's render mode
     * offers. A frame of one uniform colour is taken once more and refused when it stays flat - for a
     * screen copy, the second attempt reads the canvas rectangle under the other screen-coordinate
     * convention, because that interpretation is derived rather than given. Any failure comes back as
     * a {@link CaptureResult} carrying a ready-to-return JSON error body.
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

            switch (source)
            {
            case WINDOW_CAPTURE:
                // The screen copy retakes under the other screen-coordinate convention itself, so
                // the blank-frame retake below is not applied on top of it.
                return windowFrame(wysiwygViewer, source);
            case OFFSCREEN_BUFFER:
                return retakeWhileBlank(() -> bufferedFrame(wysiwygViewer, source), source);
            case ON_SCREEN_CANVAS:
            default:
                return retakeWhileBlank(() -> canvasFrame(wysiwygViewer, source), source);
            }
        }
        catch (Exception e)
        {
            Activator.logError("Could not capture form screenshot", e); //$NON-NLS-1$
            return CaptureResult.error(
                ToolResult.error("Could not capture form screenshot: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
    }

    /**
     * One attempt at a frame: the picture, or the answer to return when it could not be taken.
     */
    interface FrameAttempt
    {
        /**
         * @return the frame, or a failed capture carrying its refusal
         */
        CaptureResult take();
    }

    /**
     * Takes a frame, and takes it once more after a pause when one colour covers the surface.
     * <p>
     * A designer that has not been painted yet answers a flat fill - white, grey, or whatever the
     * widget was last filled with - and a caller who receives that as a screenshot reads an empty form
     * rather than a picture that failed. The same is true of a frame that is one colour with a strip
     * of something else along one edge, which is what a screen copy of a region that is mostly off the
     * display comes back as. Hence the second attempt: the pause lets the render land, and a frame
     * that is still dominated by one colour is refused instead of handed over. A screen copy is not
     * retaken here: its second attempt changes the interpretation of the canvas rectangle, which is
     * what {@link #retakeUnderTheOtherConvention} is for.
     * </p>
     *
     * @param frames how to take a frame
     * @param source the surface being read, for the answer
     * @return the frame that shows the form, or the refusal for one that never did
     */
    static CaptureResult retakeWhileBlank(FrameAttempt frames, EditorImageCapture.PictureSource source)
    {
        CaptureResult first = frames.take();
        if (!first.isSuccess() || !EditorImageCapture.oneColourDominates(first.getImage()))
        {
            return first;
        }

        EditorImageCapture.pauseForRender();

        CaptureResult second = frames.take();
        if (!second.isSuccess() || !EditorImageCapture.oneColourDominates(second.getImage()))
        {
            return second;
        }
        return CaptureResult.error(blankFrameAnswer(source));
    }

    /**
     * Takes the screen copy under the convention this process reports, and takes it once more under
     * the other one before calling the surface empty.
     * <p>
     * The convention is derived by comparing what the two toolkits report, and a derivation that
     * cannot be proven is a guess: a wrong guess maps the canvas onto a region of the screen that
     * holds something else, and the frame that comes back is a picture - of the wrong place. The
     * detector is what tells the two apart, and the wrong region it was written for came back as
     * almost one colour. So a frame the detector rejects is retaken under the other interpretation
     * of the same rectangle, and when that is still one colour the answer is the empty-frame refusal.
     * A frame that passes is returned as it is: nothing is retaken once a picture is in hand, and no
     * frame that did not pass the detector is ever handed over.
     * </p>
     *
     * @param derived the screen-coordinate convention this process reports
     * @param onDerived how to take a frame under it
     * @param onOther how to take a frame under the other one
     * @param source the surface being read, for the answer
     * @return the frame from whichever convention produced a picture, or the empty-frame refusal
     */
    static CaptureResult retakeUnderTheOtherConvention(FormWindowCapture.Convention derived,
        FrameAttempt onDerived, FrameAttempt onOther, EditorImageCapture.PictureSource source)
    {
        CaptureResult first = onDerived.take();
        if (!first.isSuccess() || !EditorImageCapture.oneColourDominates(first.getImage()))
        {
            logHandedOverConvention(first.isSuccess() ? derived : null, source);
            return first;
        }

        EditorImageCapture.pauseForRender();

        CaptureResult second = onOther.take();
        if (!second.isSuccess() || !EditorImageCapture.oneColourDominates(second.getImage()))
        {
            logHandedOverConvention(second.isSuccess() ? derived.other() : null, source);
            return second;
        }
        return CaptureResult.error(blankFrameAnswer(source));
    }

    /**
     * Records, at debug level, which interpretation of the canvas rectangle the frame handed over was
     * read under. A frame is only ever handed over after the detector accepted it, so this line names
     * the convention of a picture the caller actually received.
     *
     * @param convention the convention that produced the frame, or <code>null</code> when there is no
     *            frame to name
     * @param source the surface being read
     */
    private static void logHandedOverConvention(FormWindowCapture.Convention convention,
        EditorImageCapture.PictureSource source)
    {
        if (convention != null)
        {
            Activator.logDebug("get_form_screenshot " + source.getTag() //$NON-NLS-1$
                + ": the frame handed over was read under the " + convention.getTag() //$NON-NLS-1$
                + " screen-coordinate convention"); //$NON-NLS-1$
        }
    }

    /**
     * Reads the picture EDT rendered into its offscreen buffer - the whole laid-out form.
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @param source the surface being read
     * @return the capture, or the refusal for a representation that held no image
     */
    private static CaptureResult bufferedFrame(Object wysiwygViewer, EditorImageCapture.PictureSource source)
    {
        try
        {
            ImageData imageData = EditorImageCapture.extractFormImageData(wysiwygViewer);
            if (imageData == null || imageData.width <= 0 || imageData.height <= 0)
            {
                return CaptureResult.error(
                    ToolResult.error(EditorImageCapture.missingBufferedImageRefusal()).toJson());
            }
            return CaptureResult.success(imageData, source);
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
    private static CaptureResult canvasFrame(Object wysiwygViewer, EditorImageCapture.PictureSource source)
    {
        try
        {
            ImageData imageData = EditorImageCapture.captureControlImageData(wysiwygViewer);
            if (imageData == null || imageData.width <= 0 || imageData.height <= 0)
            {
                return CaptureResult.error(ToolResult.error(EditorImageCapture.missingCanvasRefusal()).toJson());
            }
            return CaptureResult.success(imageData, source);
        }
        catch (Exception e)
        {
            Activator.logError("Could not print the WYSIWYG canvas", e); //$NON-NLS-1$
            return CaptureResult.error(
                ToolResult.error("Could not print the WYSIWYG canvas: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
    }

    /**
     * Copies the visible form designer off the screen - the picture a native visualizer leaves behind.
     * <p>
     * The conditions are checked before anything is read: a minimized window or another editor tab in
     * front is refused with that condition named, never silently replaced by a picture of whatever
     * happens to be on screen. The canvas rectangle SWT reports is mapped into the space AWT reads by
     * the convention this process reports, and because that convention is a comparison rather than a
     * promise the frame is taken once more under the other one when one colour dominates the first;
     * a canvas no display holds is refused rather than guessed at in either interpretation.
     * </p>
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @param source the surface being read
     * @return the capture, or the refusal naming the condition that stopped it
     */
    private static CaptureResult windowFrame(Object wysiwygViewer, EditorImageCapture.PictureSource source)
    {
        Object control;
        try
        {
            control = ReflectionAccess.invokeMethod(wysiwygViewer, "getControl"); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Activator.logError("Could not reach the WYSIWYG canvas to copy it", e); //$NON-NLS-1$
            return CaptureResult.error(ToolResult
                .error(EditorImageCapture.windowCaptureRefusal("the WYSIWYG viewer would not give up its canvas")) //$NON-NLS-1$
                .toJson());
        }

        if (!(control instanceof Control))
        {
            return CaptureResult.error(ToolResult
                .error(EditorImageCapture.windowCaptureRefusal("the WYSIWYG viewer holds no canvas to copy")) //$NON-NLS-1$
                .toJson());
        }

        FormWindowCapture.EditorView view = FormWindowCapture.EditorView.of((Control)control);
        FormWindowCapture.ScreenLayout layout = FormWindowCapture.screenLayout();
        FormWindowCapture.ScreenGrabber grabber = FormWindowCapture.screenGrabber();
        FormWindowCapture.Convention derived = layout.convention();

        return retakeUnderTheOtherConvention(derived,
            () -> frameUnder(view, layout, grabber, derived, source),
            () -> frameUnder(view, layout, grabber, derived.other(), source), source);
    }

    /**
     * One screen copy under one interpretation of the canvas rectangle.
     *
     * @param view the rectangle SWT reported
     * @param layout the displays of this session
     * @param grabber where the pixels come from
     * @param convention the space the rectangle is read in
     * @param source the surface being read
     * @return the frame, or the refusal that stopped the copy
     */
    private static CaptureResult frameUnder(FormWindowCapture.EditorView view,
        FormWindowCapture.ScreenLayout layout, FormWindowCapture.ScreenGrabber grabber,
        FormWindowCapture.Convention convention, EditorImageCapture.PictureSource source)
    {
        FormWindowCapture.Outcome outcome =
            FormWindowCapture.capture(view, layout, convention, grabber);
        if (!outcome.isTaken())
        {
            return CaptureResult.error(
                ToolResult.error(EditorImageCapture.windowCaptureRefusal(outcome.getProblem())).toJson());
        }
        return CaptureResult.success(outcome.getFrame(), source);
    }

    /**
     * The answer for a frame one colour came to dominate: EDT drew nothing on that surface, so there
     * is no picture of the form to hand over. The structured answer says so too - {@code success:false},
     * {@code drawn:false}, and a {@code renderModeDetail} that reads as the failure rather than as a
     * description of a picture that was taken.
     * <p>
     * The text names the two VM options that give EDT an offscreen buffer, for the same reason the
     * visibility refusal does: a surface that stays empty is refused only when nothing on the screen
     * could be read, and a caller left without a picture needs the one way to a picture that does not
     * depend on the screen.
     * </p>
     *
     * @param source the surface that came back empty
     * @return the JSON answer
     */
    static String blankFrameAnswer(EditorImageCapture.PictureSource source)
    {
        ToolResult answer = ToolResult.error(
            "EDT did not draw the form: the surface came back empty - more than " //$NON-NLS-1$
                + EditorImageCapture.DOMINANT_COLOUR_PERCENT + " per cent of the pixels of " //$NON-NLS-1$
                + source.getDetail() + " were one colour when the frame was taken, and it was still " //$NON-NLS-1$
                + "dominated by one colour on a second attempt - so the frame is not a picture of " //$NON-NLS-1$
                + "the form and is not handed over. " + EditorImageCapture.bufferedStartAdvice() //$NON-NLS-1$
                + " Call again with refresh=true; if the frame stays empty, open the form in EDT " //$NON-NLS-1$
                + "and read the error shown on its editor."); //$NON-NLS-1$
        answer.put("drawn", false); //$NON-NLS-1$
        putRenderMode(answer, source, "EDT did not draw the form: more than " //$NON-NLS-1$
            + EditorImageCapture.DOMINANT_COLOUR_PERCENT + " per cent of the pixels of " //$NON-NLS-1$
            + source.getDetail() + " were one colour, so no picture of the form could be taken"); //$NON-NLS-1$
        return answer.toJson();
    }

    /**
     * Writes the captured PNG to {@code savePath} (making parent folders) and returns a small JSON
     * confirmation instead of the base64 blob, naming the surface the picture came from. The PNG is
     * decoded first so the reported byte count and dimensions are real. A capture that succeeds but
     * cannot be written is reported as such.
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
        putRenderMode(result, source, source.getDetail());
    }

    /**
     * Adds the render mode with a description of its own, for an answer that has to say what the
     * surface did NOT hold.
     *
     * @param result the answer being built
     * @param source the surface the picture came from
     * @param detail the surface in words
     */
    static void putRenderMode(ToolResult result, EditorImageCapture.PictureSource source, String detail)
    {
        if (source == null)
        {
            return;
        }
        result.put("renderMode", source.getTag()) //$NON-NLS-1$
            .put("renderModeDetail", detail); //$NON-NLS-1$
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
