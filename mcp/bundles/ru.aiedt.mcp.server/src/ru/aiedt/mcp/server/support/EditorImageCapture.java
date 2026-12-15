/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * Drives EDT's form editor so that a 1C form can be handed back as a picture.
 * <p>
 * There is no API for this. EDT renders a form in its WYSIWYG editor and keeps the result to itself,
 * so the way to a PNG runs through the editor's internals: open the form, wait for the canvas to
 * exist, and read the picture out of whatever surface EDT drew the form on. Which surface that is
 * decides where the picture has to be read from, and {@link #currentRenderMode()} answers it without
 * changing anything:
 * </p>
 * <ul>
 * <li><b>Buffered native render</b> - EDT draws the form into an offscreen buffer and the render
 * representation hands that image over ({@link #extractFormImageData(Object)}). This is what starting
 * EDT with {@code -DnativeFormBufferedLayoutRender=true} gives, and it is the only mode that yields
 * the whole laid-out form.</li>
 * <li><b>Native render without buffering</b> - the default on Windows. The native visualizer paints
 * the form window itself and EDT keeps no image of it, so the only surface holding the picture is the
 * screen: the visible form designer is copied region by region through
 * {@link FormWindowCapture}, which needs the editor on screen and says which condition failed when it
 * is not.</li>
 * <li><b>SWT-drawn form</b> - with native rendering off, the form is made of SWT controls and the
 * visible canvas can be printed ({@link #captureControlImageData(Object)}) - the visible part of the
 * form, not the whole laid-out one.</li>
 * </ul>
 * <p>
 * Nothing here writes to EDT's render service or to a system property, and that is deliberate: the
 * render mode is fixed when EDT starts, and flipping it in a running IDE relayouts every form the
 * user has open for the rest of the session. A picture is not worth that.
 * </p>
 * <p>
 * Unlike the breakpoint classes, everything here is in packages this bundle imports, so plain
 * {@link Class#forName(String)} reaches it; the reflection is only needed because the fields and
 * methods are private, not because the classes are hidden.
 * </p>
 * <p>
 * All of it runs on the SWT display thread, and it blocks that thread in slices while it waits - it
 * pumps the event queue by hand so the editor can finish building while we stand on its foot. The UI
 * does freeze for a moment. That is the price of the screenshot, and the sleeps are not padding: take
 * them out and the capture comes back empty or half-drawn.
 * </p>
 */
public final class EditorImageCapture
{
    private static final String FORM_EDITOR_CLASS = "com._1c.g5.v8.dt.form.ui.editor.FormEditor"; //$NON-NLS-1$
    private static final String FORM_EDITOR_ID = "com._1c.g5.v8.dt.form.ui.formEditor"; //$NON-NLS-1$

    /** The editor's WYSIWYG tab. The other tabs hold the model tree, which is not what we are after. */
    private static final String FORM_EDITOR_MAIN_PAGE = "editors.form.pages.main"; //$NON-NLS-1$

    private static final String FIELD_WYSIWYG_VIEWER = "wysiwygViewer"; //$NON-NLS-1$
    private static final String FIELD_WYSIWYG_REPRESENTATION = "wysiwygRepresentation"; //$NON-NLS-1$

    private static final String NATIVE_RENDER_SERVICE = "com._1c.g5.v8.dt.form.layout.service.NativeRenderService"; //$NON-NLS-1$

    /** The VM option that makes EDT keep an offscreen buffer of every form it renders. */
    private static final String BUFFERED_RENDER_PROPERTY = "nativeFormBufferedLayoutRender"; //$NON-NLS-1$

    /** The property EDT joins the buffer file name to, without a separator of its own. */
    private static final String BUFFER_DIRECTORY_PROPERTY = "java.io.tmpdir"; //$NON-NLS-1$

    /** The launcher ini that carries EDT's VM arguments on Windows; the block starts at {@code -vmargs}. */
    private static final String LAUNCHER_INI = "1cedt.ini"; //$NON-NLS-1$

    /** The same file for a launcher that carries the other name. */
    private static final String LAUNCHER_INI_ALTERNATE = "1cedtc.ini"; //$NON-NLS-1$

    private static final String FORM_MODEL_CLASS = "com._1c.g5.v8.dt.form.model.Form"; //$NON-NLS-1$
    private static final String FORM_GROUP_CLASS = "com._1c.g5.v8.dt.form.model.FormGroup"; //$NON-NLS-1$
    private static final String FORM_ITEM_CONTAINER_CLASS = "com._1c.g5.v8.dt.form.model.FormItemContainer"; //$NON-NLS-1$
    private static final String PAGE_GROUP_EXT_INFO_CLASS = "com._1c.g5.v8.dt.form.model.PageGroupExtInfo"; //$NON-NLS-1$
    private static final String NAMED_ELEMENT_CLASS = "com._1c.g5.v8.dt.mcore.NamedElement"; //$NON-NLS-1$

    /** The rendered widget that owns the page tabs. Matched by simple name, guarded by package. */
    private static final String TAB_CONTROL_NAME = "TabControl"; //$NON-NLS-1$
    private static final String FORM_PACKAGE = "com._1c.g5.v8.dt.form."; //$NON-NLS-1$

    /** Where the Form model might be hiding, in the order most likely to be the one being rendered. */
    private static final String[] FORM_FIELDS = {"form", "formModel", "model", "rootForm"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final String[] FORM_GETTERS = {"getForm", "getModel", "getRootForm"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final int PAGE_ATTEMPTS = 15;
    private static final long PAGE_INTERVAL_MS = 500;
    private static final int REBUILD_STEPS = 5;
    private static final long REBUILD_INTERVAL_MS = 200;
    private static final int SETTLE_STEPS = 3;
    private static final long SETTLE_INTERVAL_MS = 100;
    private static final int CONTROL_ATTEMPTS = 5;
    private static final long CONTROL_INTERVAL_MS = 200;
    private static final int MAX_PARENT_HOPS = 100;

    /**
     * The share of a frame, in per cent, one colour may cover before the frame is called blank.
     * <p>
     * Chosen from what a form costs the fill it is drawn on and what the failure measured: a real
     * designer spends far more than one per cent of its area on a frame, field borders, captions and
     * text, while the frame this check exists for - a screen copy taken from a rectangle that was not
     * on any display - was 99.89 per cent one colour with a single row of pixels at its edge. One per
     * cent separates those two by a wide margin in both directions.
     * </p>
     */
    public static final int DOMINANT_COLOUR_PERCENT = 99;

    /** How many distinct colours are counted before a frame is taken for a picture and not counted further. */
    private static final int MAX_COLOURS = 4096;

    private EditorImageCapture()
    {
        // utility
    }

    /**
     * How this EDT session draws forms. It decides whether a picture can be taken at all, and it is
     * answered from the render service's own getters - nothing here changes the mode.
     */
    public enum RenderMode
    {
        /** EDT renders the form into an offscreen buffer, and the buffer holds the whole laid-out form. */
        BUFFERED_NATIVE,

        /** EDT renders natively but keeps no buffer, so the visible designer is copied off screen. */
        NATIVE_UNBUFFERED,

        /** The form is drawn by SWT itself, so its visible canvas can be printed. */
        SWT_DRAWN
    }

    /**
     * The surface a picture came from - what the answer names as the render mode of the picture.
     */
    public enum PictureSource
    {
        /** The image EDT rendered into its offscreen buffer: the whole laid-out form. */
        OFFSCREEN_BUFFER("bufferedNative", //$NON-NLS-1$
            "the offscreen buffer EDT renders the whole laid-out form into"), //$NON-NLS-1$

        /** A print of the visible WYSIWYG canvas: the form as far as the canvas shows it. */
        ON_SCREEN_CANVAS("canvas", //$NON-NLS-1$
            "a print of the visible WYSIWYG canvas, drawn by SWT"), //$NON-NLS-1$

        /**
         * A copy of the visible form designer taken off the screen: the form as the window shows it,
         * whatever covers it included.
         */
        WINDOW_CAPTURE("windowCapture", //$NON-NLS-1$
            "a copy of the visible form designer taken from the screen, whose scale follows the " //$NON-NLS-1$
                + "Windows display setting and which includes anything that covered the editor"); //$NON-NLS-1$

        private final String tag;

        private final String detail;

        PictureSource(String tag, String detail)
        {
            this.tag = tag;
            this.detail = detail;
        }

        /**
         * @return the short name the answer and the resource file name carry, never
         *         <code>null</code>
         */
        public String getTag()
        {
            return tag;
        }

        /**
         * @return the surface in words, for the answer that names the render mode
         */
        public String getDetail()
        {
            return detail;
        }
    }

    /**
     * Answers how this EDT session draws forms, without changing the answer.
     * <p>
     * EDT reads the two flags once, when the render service class is initialised, from the
     * {@code nativeFormLayoutRender} and {@code nativeFormBufferedLayoutRender} system properties;
     * after that they are frozen for the session, because they are {@code static final} booleans.
     * This method only asks the service's own getters, so it writes neither a field nor a property.
     * Setting the property from here is deliberately not done either: before the class loads it would
     * decide the render mode of every form in the session, and after the class loads it changes
     * nothing at all.
     * </p>
     * <p>
     * EDT without the render service - or one that refuses the question - is the SWT-drawn case: that
     * is what an installation without native form rendering looks like from here.
     * </p>
     *
     * @return the mode this session runs in, never <code>null</code>
     */
    public static RenderMode currentRenderMode()
    {
        Class<?> service;
        try
        {
            service = Class.forName(NATIVE_RENDER_SERVICE);
        }
        catch (Throwable t)
        {
            // No native form rendering in this installation: SWT draws the form itself.
            return RenderMode.SWT_DRAWN;
        }

        try
        {
            if (!readFlag(service, "isNativeRender")) //$NON-NLS-1$
            {
                return RenderMode.SWT_DRAWN;
            }
            return readFlag(service, "isBufferedRender") //$NON-NLS-1$
                ? RenderMode.BUFFERED_NATIVE : RenderMode.NATIVE_UNBUFFERED;
        }
        catch (Throwable t)
        {
            Activator.logWarning("Could not read EDT's form render mode: " + t.getMessage()); //$NON-NLS-1$
            return RenderMode.SWT_DRAWN;
        }
    }

    /**
     * @param mode how the session draws forms; may be <code>null</code>
     * @return the surface a picture can be taken from in that mode, or <code>null</code> when the
     *         mode is unknown
     */
    public static PictureSource pictureSourceFor(RenderMode mode)
    {
        if (mode == null)
        {
            return null;
        }

        switch (mode)
        {
        case BUFFERED_NATIVE:
            return PictureSource.OFFSCREEN_BUFFER;
        case SWT_DRAWN:
            return PictureSource.ON_SCREEN_CANVAS;
        case NATIVE_UNBUFFERED:
            return PictureSource.WINDOW_CAPTURE;
        default:
            return null;
        }
    }

    /**
     * The refusal for a session whose native visualizer paints the form window and keeps no buffer,
     * when the visible designer cannot be copied off the screen.
     * <p>
     * The answer names the condition that failed - a minimized window, another editor tab in front, a
     * designer with no area - says that nothing was changed to make a picture possible, and names the
     * one supported way to get a picture that does not depend on the screen
     * ({@link #bufferedStartAdvice()}).
     * </p>
     *
     * @param problem the condition that stopped the copy, in words
     * @return the refusal text, ready for a tool result
     */
    public static String windowCaptureRefusal(String problem)
    {
        return "The visible form designer of this form could not be copied off the screen: " + problem //$NON-NLS-1$
            + ". Nothing was changed to make a picture possible. Without a buffer EDT paints the " //$NON-NLS-1$
            + "form straight into its window and keeps no image of it, so the screen is the only " //$NON-NLS-1$
            + "surface there is: bring the form's WYSIWYG tab to the front in a restored, " //$NON-NLS-1$
            + "unobstructed EDT window and call again. " + bufferedStartAdvice() //$NON-NLS-1$
            + " Without either option, vanessa with formToOpen photographs a form of a running 1C " //$NON-NLS-1$
            + "client instead."; //$NON-NLS-1$
    }

    /**
     * The two VM options that give EDT an offscreen buffer of every form it renders, the file they go
     * in, and what turning them on costs on Windows.
     * <p>
     * One text for every refusal that leaves the caller without a picture, because it is the one way
     * forward when the screen cannot be read: the empty-frame refusal and the visibility refusal must
     * not offer different advice. The trailing separator of the buffer directory is not a style
     * choice - EDT joins that directory and the buffer file name without one of its own, so a
     * directory given without it leaves an invalid path and a grey designer. The scale warning
     * belongs here too: buffered mode has a cost of its own on Windows, and a caller who turns it on
     * should meet it in the answer rather than by watching clicks land on the wrong element.
     * </p>
     *
     * @return the way to a picture that does not depend on the screen
     */
    public static String bufferedStartAdvice()
    {
        return "For a picture that does not depend on what is on screen, start EDT in buffered " //$NON-NLS-1$
            + "mode: add both -D" + BUFFERED_RENDER_PROPERTY + "=true and -D" //$NON-NLS-1$ //$NON-NLS-2$
            + BUFFER_DIRECTORY_PROPERTY + "=<dir>\\ with the trailing separator to the VM " //$NON-NLS-1$
            + "arguments after -vmargs in " + LAUNCHER_INI + " beside 1cedt.exe, or in " //$NON-NLS-1$ //$NON-NLS-2$
            + LAUNCHER_INI_ALTERNATE + " for a launcher named 1cedtc, then restart EDT - EDT " //$NON-NLS-1$
            + "joins that directory and the buffer file name without a separator, so a directory " //$NON-NLS-1$
            + "given without the trailing one leaves the buffer path invalid. In buffered mode the " //$NON-NLS-1$
            + "Windows designer ignores the screen scale: elements look enlarged and a click in the " //$NON-NLS-1$
            + "canvas selects the wrong element in the element tree. The mode is fixed for the " //$NON-NLS-1$
            + "session and changes only with a restart."; //$NON-NLS-1$
    }

    /**
     * The refusal for a buffered session whose form representation still held no image.
     *
     * @return the refusal text, ready for a tool result
     */
    public static String missingBufferedImageRefusal()
    {
        return "EDT is in buffered native form render mode but returned no image of this form: its " //$NON-NLS-1$
            + "WYSIWYG representation has nothing to hand over, which usually means the form's " //$NON-NLS-1$
            + "projection model did not build. Call again with refresh=true, or open the form in EDT " //$NON-NLS-1$
            + "and read the error shown on its editor."; //$NON-NLS-1$
    }

    /**
     * The refusal for a form whose SWT canvas could not be printed.
     *
     * @return the refusal text, ready for a tool result
     */
    public static String missingCanvasRefusal()
    {
        return "The WYSIWYG canvas of this form could not be printed: EDT has no drawable canvas for " //$NON-NLS-1$
            + "it right now. Call again once the editor has settled, or pass refresh=true."; //$NON-NLS-1$
    }

    /**
     * Opens a form in EDT's form editor and brings its WYSIWYG page up.
     * <p>
     * An editor that is already open for this form is closed first, without saving, so that the picture
     * is of the form as the model holds it rather than of a stale editor. An open editor holding
     * unsaved changes is not closed: the call is refused instead ({@link #reopenRefusal}).
     * </p>
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param projectName the project holding the form
     * @param formPath the form, as {@code Catalog.Products.Forms.ItemForm} or {@code CommonForm.MyForm}
     * @return <code>null</code> when the form is open, or a ready-to-return JSON error body
     */
    public static String openAndActivateForm(String projectName, String formPath)
    {
        try
        {
            String filePath = MetadataPathMapper.resolveFormFilePath(formPath);
            if (filePath == null)
            {
                return ToolResult
                    .error("Could not resolve form path: " + formPath //$NON-NLS-1$
                        + ". Expected Catalog.Products.Forms.ItemForm or CommonForm.MyForm") //$NON-NLS-1$
                    .toJson();
            }

            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (project == null || !project.exists())
            {
                return ToolResult.error("No such project: " + projectName).toJson(); //$NON-NLS-1$
            }

            IFile formFile = project.getFile(filePath);
            if (!formFile.exists())
            {
                return ToolResult.error("Could not find form file: " + filePath + " in project " + projectName) //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson();
            }

            IWorkbenchPage page = getWorkbenchPage();
            if (page == null)
            {
                return ToolResult.error("There is no active workbench page").toJson(); //$NON-NLS-1$
            }

            IEditorPart open = page.findEditor(new FileEditorInput(formFile));
            String refusal = reopenRefusal(formPath, open != null, open != null && open.isDirty());
            if (refusal != null)
            {
                return ToolResult.error(refusal).toJson();
            }
            if (open != null)
            {
                page.closeEditor(open, false);
            }

            IEditorPart editor = IDE.openEditor(page, formFile, FORM_EDITOR_ID, true);
            if (editor == null)
            {
                return ToolResult.error("Could not open the form editor for: " + formPath).toJson(); //$NON-NLS-1$
            }

            activateMainPage(editor);
            return null;
        }
        catch (Exception e)
        {
            Activator.logError("Opening the form editor failed for " + formPath, e); //$NON-NLS-1$
            return ToolResult.error("Could not open the form editor: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Decides whether the form's open editor may be closed and reopened for the picture.
     * <p>
     * Reopening closes the editor without saving. That is harmless for an editor with nothing
     * unsaved, and would throw away the user's edits for one that has some - so a dirty editor is
     * left alone and the call is refused.
     * </p>
     *
     * @param formPath the form, for the text.
     * @param editorOpen whether an editor for the form is open.
     * @param editorDirty whether that editor holds unsaved changes.
     * @return <code>null</code> when the editor may be reopened, otherwise the refusal
     */
    static String reopenRefusal(String formPath, boolean editorOpen, boolean editorDirty)
    {
        if (!editorOpen || !editorDirty)
        {
            return null;
        }
        return "The editor of " + formPath + " holds unsaved changes. Taking the picture reopens the " //$NON-NLS-1$ //$NON-NLS-2$
            + "editor, which would discard them, so nothing was closed. Save or revert the form in " //$NON-NLS-1$
            + "EDT, then call again."; //$NON-NLS-1$
    }

    /**
     * @return the workbench page to open editors in, falling back to the first window when none is
     *         active; <code>null</code> when the workbench has no page at all. Must run on the UI thread
     */
    public static IWorkbenchPage getWorkbenchPage()
    {
        IWorkbench workbench = PlatformUI.getWorkbench();

        IWorkbenchWindow window = workbench.getActiveWorkbenchWindow();
        if (window == null)
        {
            IWorkbenchWindow[] windows = workbench.getWorkbenchWindows();
            if (windows.length == 0)
            {
                return null;
            }
            window = windows[0];
        }
        return window == null ? null : window.getActivePage();
    }

    /**
     * Waits for the form editor's WYSIWYG page to exist.
     * <p>
     * Polls for up to fifteen half-second turns, pumping the event queue around each wait so the editor
     * can get on with building itself. A page is only accepted once it has a viewer: the page object
     * appears before the canvas does, and capturing then yields nothing.
     * </p>
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @return the editor page, possibly still without a viewer if the wait ran out, or
     *         <code>null</code> when there is no form editor at all
     */
    public static Object waitForFormEditorPage()
    {
        Display display = Display.getCurrent();

        for (int attempt = 0; attempt < PAGE_ATTEMPTS; attempt++)
        {
            processEvents(display);

            try
            {
                Object editorPage = getActiveFormEditorPage();
                if (editorPage != null && ReflectionAccess.getFieldValue(editorPage, FIELD_WYSIWYG_VIEWER) != null)
                {
                    return editorPage;
                }
            }
            catch (Exception e)
            {
                // Still building. Give it another turn.
            }

            sleep(PAGE_INTERVAL_MS);
            processEvents(display);
        }

        try
        {
            // Out of turns. Hand back whatever there is and let the caller decide.
            return getActiveFormEditorPage();
        }
        catch (Exception e)
        {
            Activator.logError("The form editor page never showed up", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * @return EDT's currently active form editor page, or <code>null</code> when the active editor is
     *         not a form editor. Must run on the UI thread
     * @throws Exception if EDT's form editor class is not where it used to be
     */
    public static Object getActiveFormEditorPage() throws Exception
    {
        Class<?> formEditor = Class.forName(FORM_EDITOR_CLASS);
        return formEditor.getMethod("getActiveFormEditorPage").invoke(null); //$NON-NLS-1$
    }

    /**
     * Takes the rendered form straight out of EDT's render representation.
     * <p>
     * The buffered path. With buffered native rendering on, EDT has drawn the form into an offscreen
     * buffer and this asks for that image - the whole laid-out form, not only the part the canvas
     * happens to show. In every other render mode EDT keeps no such image and the answer is
     * <code>null</code>. A re-render is requested first so the image is not one edit out of date, but
     * a re-render that fails is not fatal - a slightly stale picture beats no picture.
     * </p>
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @return the rendered form, or <code>null</code> when EDT has nothing to give - which is a
     *         refusal in the buffered mode and the cue to print the canvas in the SWT-drawn one
     * @throws Exception if the representation refuses the call outright
     */
    public static ImageData extractFormImageData(Object wysiwygViewer) throws Exception
    {
        Object representation = ReflectionAccess.getFieldValue(wysiwygViewer, FIELD_WYSIWYG_REPRESENTATION);
        if (representation == null)
        {
            return null;
        }

        try
        {
            Method rebuild = ReflectionAccess.findMethod(representation.getClass(), "rebuild", boolean.class); //$NON-NLS-1$
            if (rebuild != null)
            {
                rebuild.setAccessible(true);
                rebuild.invoke(representation, Boolean.TRUE);
                settle(REBUILD_STEPS, REBUILD_INTERVAL_MS);
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("Re-rendering the form before capture failed: " + e.getMessage()); //$NON-NLS-1$
        }

        Method getFormImageData = ReflectionAccess.findMethod(representation.getClass(), "getFormImageData"); //$NON-NLS-1$
        if (getFormImageData == null)
        {
            Activator.logWarning("getFormImageData() is no longer on " + representation.getClass().getName()); //$NON-NLS-1$
            return null;
        }

        getFormImageData.setAccessible(true);
        Object image = getFormImageData.invoke(representation);
        if (!(image instanceof ImageData))
        {
            return null;
        }

        ImageData imageData = (ImageData)image;
        return imageData.width > 0 && imageData.height > 0 ? imageData : null;
    }

    /**
     * Makes the form's canvas paint itself into an image.
     * <p>
     * The SWT-drawn path: with native form rendering off, the form is made of SWT controls and this
     * prints the visible canvas. It is what is on screen rather than what was laid out, so it is only
     * as good as the canvas is big - a form scrolled out of view is captured as it looks, cropped. The
     * caller only comes here in the SWT-drawn mode, because a form painted by the native visualizer
     * directly into its window prints as an empty surface. Painted onto white first, because a
     * control that does not paint its own background would otherwise come out on whatever the last
     * image left behind.
     * </p>
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param wysiwygViewer the viewer, from the editor page
     * @return the picture, or <code>null</code> when there is no drawable control to take one of
     * @throws Exception if the viewer will not give up its control
     */
    public static ImageData captureControlImageData(Object wysiwygViewer) throws Exception
    {
        Object result = ReflectionAccess.invokeMethod(wysiwygViewer, "getControl"); //$NON-NLS-1$
        if (!(result instanceof Control))
        {
            return null;
        }

        Control control = (Control)result;
        if (control.isDisposed())
        {
            return null;
        }

        Rectangle bounds = control.getBounds();
        if (bounds.width <= 0 || bounds.height <= 0)
        {
            return null;
        }

        control.update();

        Display display = control.getDisplay();
        Image image = new Image(display, bounds.width, bounds.height);
        GC gc = new GC(image);
        try
        {
            gc.setBackground(display.getSystemColor(SWT.COLOR_WHITE));
            gc.fillRectangle(0, 0, bounds.width, bounds.height);
            control.print(gc);

            // Copies the pixels out, so the image below can go.
            return image.getImageData();
        }
        finally
        {
            gc.dispose();
            image.dispose();
        }
    }

    /**
     * Asks the viewer to redraw, and gives it a moment to. Best effort; must run on the UI thread.
     *
     * @param wysiwygViewer the viewer, from the editor page
     */
    public static void refreshViewer(Object wysiwygViewer)
    {
        try
        {
            ReflectionAccess.invokeMethod(wysiwygViewer, "refresh"); //$NON-NLS-1$
            settle(SETTLE_STEPS, SETTLE_INTERVAL_MS);
        }
        catch (Exception e)
        {
            Activator.logWarning("Refreshing the form viewer failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Encodes a captured form as a PNG.
     *
     * @param imageData the picture
     * @return the PNG, base64 encoded, with no data-URI prefix. The client reads the PNG header itself
     *         to size the image, so this has to be a real PNG
     */
    public static String encodePng(ImageData imageData)
    {
        ImageLoader loader = new ImageLoader();
        loader.data = new ImageData[] {imageData};

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        loader.save(png, SWT.IMAGE_PNG);
        return Base64.getEncoder().encodeToString(png.toByteArray());
    }

    /**
     * Says whether a frame is no picture: one colour covers more than {@value #DOMINANT_COLOUR_PERCENT}
     * per cent of it.
     * <p>
     * A frame that came back before EDT drew the form - a designer still settling, a canvas that has
     * not been painted yet - is one flat fill, and handing it over as a screenshot reads as a picture
     * of an empty form. A flat fill is not the only shape that failure takes: a screen copy taken from
     * the wrong rectangle comes back as one colour with a strip of something else along one edge, and
     * a detector that only asks "is every pixel the same" waves that through as a form. The share is
     * what separates the two. A form has a background, a frame, fields, borders and text, so even a
     * nearly empty designer spends several per cent of its area on something that is not the fill;
     * a surface that leaves under one per cent for everything else carries no form.
     * </p>
     * <p>
     * The boundary is deliberate and is tested: <em>more than</em> the threshold is refused, so a frame
     * whose other pixels are exactly one per cent of it is kept. On a 100-row frame that is a whole row
     * of something other than the fill, which is a picture - a thin one - rather than an empty surface.
     * Each pixel is counted, not sampled: the defect this was written for is a strip along one edge,
     * and a grid of samples can step over a strip.
     * </p>
     *
     * @param imageData the frame; may be <code>null</code>
     * @return whether one colour covers more than the threshold; <code>false</code> for a frame that
     *         is not there, which is a missing picture rather than a blank one
     */
    public static boolean oneColourDominates(ImageData imageData)
    {
        if (imageData == null || imageData.width <= 0 || imageData.height <= 0)
        {
            return false;
        }

        long total = (long)imageData.width * imageData.height;
        Map<Integer, Integer> counts = new HashMap<>();
        int[] row = new int[imageData.width];
        long counted = 0;
        long dominant = 0;

        for (int y = 0; y < imageData.height; y++)
        {
            imageData.getPixels(0, y, imageData.width, row, 0);
            for (int x = 0; x < imageData.width; x++)
            {
                Integer seen = counts.get(Integer.valueOf(row[x]));
                long now = seen == null ? 1 : seen.longValue() + 1;
                counts.put(Integer.valueOf(row[x]), Integer.valueOf((int)now));
                if (now > dominant)
                {
                    dominant = now;
                }
                counted++;

                // Enough other pixels have turned up to be the one per cent that makes it a picture.
                if ((counted - dominant) * 100L >= total)
                {
                    return false;
                }
                if (counts.size() > MAX_COLOURS)
                {
                    // A frame with more colours than this is a picture by any measure this needs.
                    return false;
                }
            }
        }

        return (total - dominant) * 100L < total;
    }

    /**
     * Lets the UI catch up once, for a render that may not have landed when the frame was taken:
     * pumps the event queue and waits a moment, which is where a redraw gets delivered.
     */
    public static void pauseForRender()
    {
        settle(SETTLE_STEPS, SETTLE_INTERVAL_MS);
    }

    /**
     * Brings a named page of a Pages group to the front, so that the screenshot shows it.
     * <p>
     * The route is roundabout because the model and the render are two different worlds: find the page
     * in the form model by name, ask the representation which widget it drew for it, walk up from that
     * widget to the tab control that owns it, and tell the representation to open that tab.
     * </p>
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param editorPage the form editor page
     * @param pageName the page to activate; <code>null</code> or empty means "leave it alone", which
     *            counts as success
     * @return <code>null</code> when the page is showing, or a ready-to-return JSON error body naming
     *         which step of the walk failed
     */
    public static String activatePageInForm(Object editorPage, String pageName)
    {
        if (pageName == null || pageName.isEmpty())
        {
            return null;
        }

        try
        {
            Object viewer = readField(editorPage, FIELD_WYSIWYG_VIEWER);
            if (viewer == null)
            {
                return ToolResult.error("WYSIWYG viewer is not available, so the page cannot be activated").toJson(); //$NON-NLS-1$
            }

            Object representation = readField(viewer, FIELD_WYSIWYG_REPRESENTATION);
            if (representation == null)
            {
                return ToolResult.error("WYSIWYG representation is not available, so the page cannot be activated").toJson(); //$NON-NLS-1$
            }

            Object form = resolveFormModel(representation, viewer, editorPage);
            if (form == null)
            {
                Activator.logWarning("Could not reach the Form model from the editor - the EDT form API has moved"); //$NON-NLS-1$
                return ToolResult.error("Could not resolve the Form model from the editor to activate the page").toJson(); //$NON-NLS-1$
            }

            Object item = findItemNamed(form, pageName);
            if (item == null)
            {
                List<String> pages = collectPageNames(form);
                String hint = pages.isEmpty() ? "the form has no Page elements" : "pages available: " + pages; //$NON-NLS-1$ //$NON-NLS-2$
                return ToolResult.error("Page '" + pageName + "' was not found in the form (" + hint + ")").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }

            Control rendered = findRelatedControl(representation, item);
            if (rendered == null)
            {
                return ToolResult
                    .error("Page '" + pageName + "' is not rendered in WYSIWYG yet (no control found)") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson();
            }

            Control tabControl = findTabControl(rendered);
            if (tabControl == null)
            {
                return ToolResult.error("No TabControl ancestor was found for page '" + pageName //$NON-NLS-1$
                    + "' (the page may not sit inside a Pages group)").toJson(); //$NON-NLS-1$
            }

            Method openTab = findSingleArgMethod(representation.getClass(), "openTab", tabControl); //$NON-NLS-1$
            if (openTab == null)
            {
                return ToolResult
                    .error("No openTab method was found on " + representation.getClass().getSimpleName()) //$NON-NLS-1$
                    .toJson();
            }

            openTab.setAccessible(true);
            openTab.invoke(representation, tabControl);
            settle(SETTLE_STEPS, SETTLE_INTERVAL_MS);
            return null;
        }
        catch (Exception e)
        {
            Activator.logError("Activating page '" + pageName + "' raised an exception", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error("Could not activate page '" + pageName + "': " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Runs the SWT event queue dry.
     * <p>
     * A nested event loop, on the UI thread, on purpose: it is what lets the editor lay itself out while
     * this code is standing on the very thread that would otherwise do it.
     * </p>
     *
     * @param display the display to pump; <code>null</code> or disposed does nothing
     */
    public static void processEvents(Display display)
    {
        if (display == null || display.isDisposed())
        {
            return;
        }

        while (display.readAndDispatch())
        {
            // Keep going until the queue is empty.
        }
    }

    /**
     * Brings the editor's WYSIWYG tab to the front.
     *
     * @param editor the form editor
     */
    private static void activateMainPage(IEditorPart editor)
    {
        try
        {
            if (!Class.forName(FORM_EDITOR_CLASS).isInstance(editor))
            {
                return;
            }

            Method setActivePage = ReflectionAccess.findMethod(editor.getClass(), "setActivePage", String.class); //$NON-NLS-1$
            if (setActivePage == null)
            {
                Activator.logWarning("setActivePage(String) is no longer on " + editor.getClass().getName()); //$NON-NLS-1$
                return;
            }

            setActivePage.setAccessible(true);
            setActivePage.invoke(editor, FORM_EDITOR_MAIN_PAGE);
        }
        catch (Throwable t)
        {
            Activator.logWarning("Activating the WYSIWYG page failed: " + t.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Finds the Form model the editor is showing.
     * <p>
     * Four places are asked, nearest the rendering first: the representation, then the viewer, then the
     * editor, then the editor page. The order is the safeguard. A search that simply hunted the object
     * graph for anything of type Form could turn up a stale one, or one belonging to another editor,
     * and screenshot the wrong form while reporting success.
     * </p>
     *
     * @param representation the render representation
     * @param viewer the WYSIWYG viewer
     * @param editorPage the editor page
     * @return the Form, or <code>null</code> when none of the four is holding one
     */
    private static Object resolveFormModel(Object representation, Object viewer, Object editorPage)
    {
        Class<?> formClass = loadClass(FORM_MODEL_CLASS);
        if (formClass == null)
        {
            return null;
        }

        List<Object> sources = new ArrayList<>();
        sources.add(representation);
        sources.add(viewer);
        sources.add(resolveEditor(editorPage));
        sources.add(editorPage);

        for (Object source : sources)
        {
            if (source == null)
            {
                continue;
            }

            for (String field : FORM_FIELDS)
            {
                Object candidate = readField(source, field);
                if (formClass.isInstance(candidate))
                {
                    return candidate;
                }
            }

            for (String getter : FORM_GETTERS)
            {
                Object candidate = call(source, getter);
                if (formClass.isInstance(candidate))
                {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * @param editorPage the editor page
     * @return the editor it belongs to, or <code>null</code>
     */
    private static Object resolveEditor(Object editorPage)
    {
        Object editor = call(editorPage, "getEditor"); //$NON-NLS-1$
        return editor != null ? editor : readField(editorPage, "editor"); //$NON-NLS-1$
    }

    /**
     * Depth-first search of the form for an item of a given name. An exact match wins; only when
     * there is none is the name compared ignoring case, the way 1C compares identifiers - a caller
     * writing the page name in another case otherwise gets no page at all.
     *
     * @param container the form, or a group inside it
     * @param name the name to find
     * @return the first item so named, or <code>null</code>
     */
    private static Object findItemNamed(Object container, String name)
    {
        Class<?> containerClass = loadClass(FORM_ITEM_CONTAINER_CLASS);
        Class<?> namedClass = loadClass(NAMED_ELEMENT_CLASS);
        if (containerClass == null || namedClass == null)
        {
            return null;
        }
        Object exact = findItemNamed(container, name, containerClass, namedClass, true);
        return exact != null ? exact : findItemNamed(container, name, containerClass, namedClass, false);
    }

    /**
     * Says whether an item's name is the one looked for.
     *
     * @param itemName the item's name; may be <code>null</code>.
     * @param name the name looked for.
     * @param exact <code>true</code> to compare case and all, <code>false</code> to ignore case.
     * @return whether they match
     */
    static boolean nameMatches(Object itemName, String name, boolean exact)
    {
        if (!(itemName instanceof String))
        {
            return false;
        }
        return exact ? name.equals(itemName) : name.equalsIgnoreCase((String)itemName);
    }

    /**
     * @param container the container to search
     * @param name the name to find
     * @param containerClass EDT's FormItemContainer
     * @param namedClass EDT's NamedElement
     * @param exact <code>true</code> to compare case and all, <code>false</code> to ignore case
     * @return the first item so named, or <code>null</code>
     */
    private static Object findItemNamed(Object container, String name, Class<?> containerClass, Class<?> namedClass,
        boolean exact)
    {
        for (Object item : itemsOf(container))
        {
            if (namedClass.isInstance(item) && nameMatches(call(item, "getName"), name, exact)) //$NON-NLS-1$
            {
                return item;
            }

            if (containerClass.isInstance(item))
            {
                Object found = findItemNamed(item, name, containerClass, namedClass, exact);
                if (found != null)
                {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Lists the names of the form's pages, for the error message when the one asked for is not there.
     *
     * @param form the form model
     * @return the page names, in form order; empty when the form has no pages
     */
    private static List<String> collectPageNames(Object form)
    {
        List<String> names = new ArrayList<>();
        try
        {
            Class<?> containerClass = loadClass(FORM_ITEM_CONTAINER_CLASS);
            Class<?> groupClass = loadClass(FORM_GROUP_CLASS);
            if (containerClass == null || groupClass == null)
            {
                return names;
            }
            collectPageNames(form, containerClass, groupClass, loadClass(PAGE_GROUP_EXT_INFO_CLASS), names);
        }
        catch (Exception e)
        {
            Activator.logWarning("Listing the form's pages failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return names;
    }

    /**
     * A page is a group whose extended info says it is one - there is no Page type of its own in the
     * form model.
     *
     * @param container the container to walk
     * @param containerClass EDT's FormItemContainer
     * @param groupClass EDT's FormGroup
     * @param pageExtInfoClass EDT's PageGroupExtInfo, or <code>null</code> when it cannot be loaded, in
     *            which case nothing is a page
     * @param names collects the names found
     */
    private static void collectPageNames(Object container, Class<?> containerClass, Class<?> groupClass,
        Class<?> pageExtInfoClass, List<String> names)
    {
        for (Object item : itemsOf(container))
        {
            if (pageExtInfoClass != null && groupClass.isInstance(item)
                && pageExtInfoClass.isInstance(call(item, "getExtInfo"))) //$NON-NLS-1$
            {
                Object name = call(item, "getName"); //$NON-NLS-1$
                if (name instanceof String && !((String)name).isEmpty())
                {
                    names.add((String)name);
                }
            }

            if (containerClass.isInstance(item))
            {
                collectPageNames(item, containerClass, groupClass, pageExtInfoClass, names);
            }
        }
    }

    /**
     * @param container a FormItemContainer
     * @return its items; empty when it has none or will not say
     */
    private static List<?> itemsOf(Object container)
    {
        Object items = call(container, "getItems"); //$NON-NLS-1$
        return items instanceof List ? (List<?>)items : List.of();
    }

    /**
     * Asks the representation which widget it drew for a model item.
     * <p>
     * Retried, because the answer is no until EDT has drawn it, and it draws on the very thread that is
     * asking - hence the event pumping between tries.
     * </p>
     *
     * @param representation the render representation
     * @param item the form model item
     * @return the widget, or <code>null</code> when it never appeared
     * @throws Exception if the call itself is refused
     */
    private static Control findRelatedControl(Object representation, Object item) throws Exception
    {
        for (int attempt = 0; attempt < CONTROL_ATTEMPTS; attempt++)
        {
            Method getRelatedControl = findSingleArgMethod(representation.getClass(), "getRelatedControl", item); //$NON-NLS-1$
            if (getRelatedControl != null)
            {
                getRelatedControl.setAccessible(true);
                Object control = getRelatedControl.invoke(representation, item);
                if (control instanceof Control)
                {
                    return (Control)control;
                }
            }

            processEvents(Display.getCurrent());
            sleep(CONTROL_INTERVAL_MS);
        }
        return null;
    }

    /**
     * Walks up from a rendered widget to the tab control that owns it.
     * <p>
     * Matched by simple name and by package: {@code TabControl} is a name other bundles use too, and
     * opening a tab on somebody else's widget would fail in a way that takes an afternoon to read.
     * </p>
     *
     * @param control the rendered widget
     * @return the tab control above it, or <code>null</code> when there is none - which means the page
     *         is not inside a Pages group
     */
    private static Control findTabControl(Control control)
    {
        Control current = control;

        for (int hop = 0; hop < MAX_PARENT_HOPS && current != null; hop++)
        {
            Class<?> type = current.getClass();
            if (TAB_CONTROL_NAME.equals(type.getSimpleName()) && type.getName().contains(FORM_PACKAGE))
            {
                return current;
            }

            Control parent = current.getParent();
            if (parent == current)
            {
                break;
            }
            current = parent;
        }
        return null;
    }

    /**
     * Finds the one-argument method that best fits an argument.
     * <p>
     * "Best" means most derived. A class may offer both {@code openTab(Object)} and
     * {@code openTab(TabControl)}, and the general one is liable to accept the call and quietly do
     * nothing with it.
     * </p>
     *
     * @param targetClass the class to search, superclasses included
     * @param methodName the method
     * @param argument the argument it must accept
     * @return the most specific match, or <code>null</code>
     */
    private static Method findSingleArgMethod(Class<?> targetClass, String methodName, Object argument)
    {
        Method best = null;

        for (Class<?> current = targetClass; current != null; current = current.getSuperclass())
        {
            best = mostSpecific(best, current.getDeclaredMethods(), methodName, argument);
        }
        return mostSpecific(best, targetClass.getMethods(), methodName, argument);
    }

    /**
     * @param best the best candidate so far
     * @param candidates the methods to consider
     * @param methodName the method name to match
     * @param argument the argument the method must accept
     * @return the better of the two
     */
    private static Method mostSpecific(Method best, Method[] candidates, String methodName, Object argument)
    {
        Method winner = best;

        for (Method candidate : candidates)
        {
            if (!candidate.getName().equals(methodName))
            {
                continue;
            }

            Class<?>[] parameters = candidate.getParameterTypes();
            if (parameters.length != 1 || !parameters[0].isInstance(argument))
            {
                continue;
            }

            if (winner == null || winner.getParameterTypes()[0].isAssignableFrom(parameters[0]))
            {
                winner = candidate;
            }
        }
        return winner;
    }

    /**
     * @param service the render service class
     * @param methodName a static no-argument boolean getter
     * @return what it answered, or <code>false</code> when it cannot be asked
     */
    private static boolean readFlag(Class<?> service, String methodName) throws Exception
    {
        Object value = service.getMethod(methodName).invoke(null);
        return value instanceof Boolean && ((Boolean)value).booleanValue();
    }

    /**
     * @param target the object to read from; may be <code>null</code>
     * @param fieldName the field, at any level of the hierarchy
     * @return its value, or <code>null</code> when there is no such field or it cannot be read
     */
    private static Object readField(Object target, String fieldName)
    {
        if (target == null)
        {
            return null;
        }

        try
        {
            return ReflectionAccess.getFieldValue(target, fieldName);
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Calls a no-argument method, private ones included.
     *
     * @param target the receiver; may be <code>null</code>
     * @param methodName the method
     * @return what it returned, or <code>null</code> when it is not there or would not run
     */
    private static Object call(Object target, String methodName)
    {
        if (target == null)
        {
            return null;
        }

        try
        {
            Method method = ReflectionAccess.findMethod(target.getClass(), methodName);
            if (method == null)
            {
                method = target.getClass().getMethod(methodName);
            }

            method.setAccessible(true);
            return method.invoke(target);
        }
        catch (Throwable t)
        {
            return null;
        }
    }

    /**
     * @param className the class to load
     * @return it, or <code>null</code> when this EDT does not have it
     */
    private static Class<?> loadClass(String className)
    {
        try
        {
            return Class.forName(className);
        }
        catch (Throwable t)
        {
            return null;
        }
    }

    /**
     * Lets the UI catch up: pump, wait, repeat.
     *
     * @param steps how many turns
     * @param intervalMs how long each turn waits
     */
    private static void settle(int steps, long intervalMs)
    {
        Display display = Display.getCurrent();

        for (int step = 0; step < steps; step++)
        {
            processEvents(display);
            sleep(intervalMs);
        }
    }

    /**
     * @param millis how long to wait; an interruption ends the wait and is remembered on the thread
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

    /**
     * A capture: a frame and the surface it came from, or the reason there is no picture.
     */
    public static class CaptureResult
    {
        private final ImageData image;

        private final PictureSource source;

        private final String error;

        private CaptureResult(ImageData image, PictureSource source, String error)
        {
            this.image = image;
            this.source = source;
            this.error = error;
        }

        /**
         * @param image the picture; must not be <code>null</code>
         * @param source the surface the picture came from; must not be <code>null</code>
         * @return a successful capture
         */
        public static CaptureResult success(ImageData image, PictureSource source)
        {
            return new CaptureResult(image, source, null);
        }

        /**
         * @param errorJson a ready-to-return JSON error body, not a bare message
         * @return a failed capture
         */
        public static CaptureResult error(String errorJson)
        {
            return new CaptureResult(null, null, errorJson);
        }

        /**
         * @return whether there is a picture
         */
        public boolean isSuccess()
        {
            return error == null;
        }

        /**
         * @return the picture, or <code>null</code> when the capture failed
         */
        public ImageData getImage()
        {
            return image;
        }

        /**
         * @return the surface the picture came from, or <code>null</code> when the capture failed
         */
        public PictureSource getSource()
        {
            return source;
        }

        /**
         * @return the JSON error body, or <code>null</code> when the capture worked
         */
        public String getError()
        {
            return error;
        }
    }
}
