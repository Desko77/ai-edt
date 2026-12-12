/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;

import ru.aiedt.mcp.server.Activator;

/**
 * The picture a natively rendered form leaves on the screen, and the conditions under which there is
 * one to take.
 * <p>
 * With native form rendering on and no offscreen buffer - the default of a Windows install - EDT's
 * native visualizer paints the form straight into its window and keeps no image of it. The Java-side
 * surfaces are all empty there: {@code Control.print} and {@code GC.copyArea} of the canvas answer a
 * blank surface, and the render representation's {@code getFormImageData()} answers
 * <code>null</code>. The one surface that does hold the picture is the screen, so that is what is
 * copied: the region the visible form designer occupies, as the screen shows it.
 * </p>
 * <p>
 * The price of that copy is stated rather than hidden. It needs the editor to be visible: a
 * minimized window, another editor tab in front, or a designer with no area leaves nothing to copy,
 * and the answer says which of those failed instead of photographing something else. What covers the
 * editor is in the picture as well, and the picture's scale follows the Windows display setting - a
 * screen copy cannot tell a form from a window that hides it, and nothing here pretends it can. A
 * frame of one uniform colour is caught by the caller rather than handed over as a form.
 * </p>
 * <p>
 * Two other routes were weighed and not taken. {@code PrintWindow}/{@code WM_PRINT} asks the window
 * to paint itself into a device context, which would not need the editor on screen - but this bundle
 * owns no Win32 binding: the one window read it has is a PowerShell script written for reading the
 * texts of 1C client dialogs, not a per-pixel path, and a native visualizer that ignores
 * {@code WM_PRINT} answers a black frame, which reads as a picture and is worse than a refusal.
 * {@code Control.print} is the Java route and is already known to answer an empty surface for a form
 * the native visualizer painted. A copy of the screen is the one route that provably returns the
 * pixels the user sees.
 * </p>
 * <p>
 * Which conditions hold is decided from facts alone ({@link EditorView}, {@link #visibilityProblem}),
 * and the pixels arrive through the {@link ScreenGrabber} seam, so both halves are testable without a
 * display or a form editor. Everything that touches SWT must run on the display thread.
 * </p>
 */
public final class FormWindowCapture
{
    /** A 24-bit direct palette: what an RGB screen copy reads back as. */
    private static final PaletteData RGB_PALETTE = new PaletteData(0xFF0000, 0x00FF00, 0x0000FF);

    private FormWindowCapture()
    {
        // utility
    }

    /**
     * Reads the pixels of a screen region.
     * <p>
     * The seam between the decision and the screen: a test supplies the pixels so the decision can be
     * checked headless, and the production implementation reads the screen.
     * </p>
     */
    public interface ScreenGrabber
    {
        /**
         * @param x the region's left edge, in screen coordinates
         * @param y the region's top edge, in screen coordinates
         * @param width the region's width
         * @param height the region's height
         * @return the pixels, never <code>null</code>
         * @throws Exception if the screen cannot be read
         */
        ImageData grab(int x, int y, int width, int height) throws Exception;
    }

    /**
     * What the visible editor offers right now, in the terms the decision needs - no widgets, no
     * display, so it can be built by a test as well as read off a real canvas.
     */
    public static final class EditorView
    {
        private final boolean canvasPresent;

        private final boolean canvasShowing;

        private final boolean windowShowing;

        private final boolean windowMinimized;

        private final int x;

        private final int y;

        private final int width;

        private final int height;

        private EditorView(boolean canvasPresent, boolean canvasShowing, boolean windowShowing,
            boolean windowMinimized, int x, int y, int width, int height)
        {
            this.canvasPresent = canvasPresent;
            this.canvasShowing = canvasShowing;
            this.windowShowing = windowShowing;
            this.windowMinimized = windowMinimized;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        /**
         * Reads the facts off a real canvas.
         *
         * @param canvas the WYSIWYG canvas; may be <code>null</code> or disposed
         * @return the facts, never <code>null</code>
         */
        public static EditorView of(Control canvas)
        {
            if (canvas == null || canvas.isDisposed())
            {
                return withoutCanvas();
            }

            Rectangle bounds = canvas.getBounds();
            Point origin = canvas.toDisplay(0, 0);
            Shell shell = canvas.getShell();
            return new EditorView(true, isShowing(canvas), shell != null && shell.isVisible(),
                shell != null && shell.getMinimized(), origin.x, origin.y, bounds.width, bounds.height);
        }

        /**
         * @param x the canvas's left edge on screen
         * @param y the canvas's top edge on screen
         * @param width the canvas's width
         * @param height the canvas's height
         * @return a designer that is on screen and can be copied
         */
        public static EditorView showing(int x, int y, int width, int height)
        {
            return new EditorView(true, true, true, false, x, y, width, height);
        }

        /**
         * @return the editor of a form that has no WYSIWYG canvas at all
         */
        public static EditorView withoutCanvas()
        {
            return new EditorView(false, false, false, false, 0, 0, 0, 0);
        }

        /**
         * @return the editor of a designer that is not the editor tab in front
         */
        public static EditorView behindAnotherTab()
        {
            return new EditorView(true, false, true, false, 0, 0, 640, 480);
        }

        /**
         * @return the editor of a minimized EDT window
         */
        public static EditorView minimized()
        {
            return new EditorView(true, true, true, true, 0, 0, 640, 480);
        }

        /**
         * @return the editor of an EDT window that is not shown
         */
        public static EditorView hidden()
        {
            return new EditorView(true, true, false, false, 0, 0, 640, 480);
        }

        /**
         * @return the editor of a designer whose visible area is empty
         */
        public static EditorView withoutArea()
        {
            return new EditorView(true, true, true, false, 0, 0, 0, 0);
        }

        /**
         * @return whether there is a WYSIWYG canvas to copy
         */
        public boolean hasCanvas()
        {
            return canvasPresent;
        }

        /**
         * @return whether the canvas, and every control above it, is visible
         */
        public boolean isCanvasShowing()
        {
            return canvasPresent && canvasShowing;
        }

        /**
         * @return whether the window holding the canvas is shown
         */
        public boolean isWindowShowing()
        {
            return windowShowing;
        }

        /**
         * @return whether the window holding the canvas is minimized
         */
        public boolean isWindowMinimized()
        {
            return windowMinimized;
        }

        /**
         * @return the region to copy, as the left edge on screen
         */
        public int getX()
        {
            return x;
        }

        /**
         * @return the region to copy, as the top edge on screen
         */
        public int getY()
        {
            return y;
        }

        /**
         * @return the region's width
         */
        public int getWidth()
        {
            return width;
        }

        /**
         * @return the region's height
         */
        public int getHeight()
        {
            return height;
        }

        /**
         * @param control the control to inspect
         * @return whether the control and every control above it is visible
         */
        private static boolean isShowing(Control control)
        {
            for (Control current = control; current != null && !current.isDisposed(); current = current.getParent())
            {
                if (!current.isVisible())
                {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Says whether a copy of the visible designer can be taken, and which condition failed when it
     * cannot.
     *
     * @param view what the editor offers right now; may be <code>null</code>
     * @return <code>null</code> when the region can be copied, otherwise the failed condition in
     *         words
     */
    public static String visibilityProblem(EditorView view)
    {
        if (view == null || !view.hasCanvas())
        {
            return "there is no WYSIWYG canvas for this form to copy"; //$NON-NLS-1$
        }
        if (view.isWindowMinimized())
        {
            return "the EDT window is minimized"; //$NON-NLS-1$
        }
        if (!view.isWindowShowing())
        {
            return "the EDT window is not shown"; //$NON-NLS-1$
        }
        if (!view.isCanvasShowing())
        {
            return "the form designer is not the editor tab in front"; //$NON-NLS-1$
        }
        if (view.getWidth() <= 0 || view.getHeight() <= 0)
        {
            return "the form designer has no visible area"; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Copies the visible designer into a picture, or refuses with the condition that failed.
     *
     * @param view what the editor offers right now; may be <code>null</code>
     * @param grabber where the pixels come from; must not be <code>null</code>
     * @return the picture, or the reason there is not one; never <code>null</code>
     */
    public static Outcome capture(EditorView view, ScreenGrabber grabber)
    {
        String problem = visibilityProblem(view);
        if (problem != null)
        {
            return Outcome.refused(problem);
        }

        try
        {
            ImageData frame = grabber.grab(view.getX(), view.getY(), view.getWidth(), view.getHeight());
            if (frame == null || frame.width <= 0 || frame.height <= 0)
            {
                return Outcome.refused("the screen copy of the form designer came back empty"); //$NON-NLS-1$
            }
            return Outcome.taken(frame);
        }
        catch (Exception e)
        {
            Activator.logWarning("Copying the form designer off the screen failed: " + e.getMessage()); //$NON-NLS-1$
            return Outcome.refused("the screen copy of the form designer failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * The screen as this session shows it.
     * <p>
     * AWT reads the screen region the form designer occupies. Both SWT and AWT report coordinates in
     * the display's scaled space - one by scaling, the other by the platform's virtualization of a
     * process that is not DPI aware - so the rectangle needs no conversion of its own, and the
     * picture's scale follows the Windows display setting.
     * </p>
     *
     * @return the grabber the tool uses in a live IDE
     */
    public static ScreenGrabber screenGrabber()
    {
        return (x, y, width, height) ->
        {
            if (GraphicsEnvironment.isHeadless())
            {
                throw new IllegalStateException("this JVM is headless, so it cannot read the screen"); //$NON-NLS-1$
            }
            BufferedImage shot = new java.awt.Robot()
                .createScreenCapture(new java.awt.Rectangle(x, y, width, height));
            return toImageData(shot);
        };
    }

    /**
     * Turns an AWT screen copy into the picture SWT saves.
     *
     * @param shot the copy
     * @return the same pixels as SWT image data
     */
    static ImageData toImageData(BufferedImage shot)
    {
        int width = shot.getWidth();
        int height = shot.getHeight();
        int[] pixels = new int[width * height];
        shot.getRGB(0, 0, width, height, pixels, 0, width);

        ImageData image = new ImageData(width, height, 24, RGB_PALETTE);
        image.setPixels(0, 0, width, pixels, 0);
        return image;
    }

    /**
     * What a copy of the visible designer came to: a picture, or the condition that failed.
     */
    public static final class Outcome
    {
        private final ImageData frame;

        private final String problem;

        private Outcome(ImageData frame, String problem)
        {
            this.frame = frame;
            this.problem = problem;
        }

        /**
         * @param frame the copied region
         * @return a copy that worked
         */
        public static Outcome taken(ImageData frame)
        {
            return new Outcome(frame, null);
        }

        /**
         * @param problem the condition that failed, in words
         * @return a copy that was not taken
         */
        public static Outcome refused(String problem)
        {
            return new Outcome(null, problem);
        }

        /**
         * @return whether there is a picture
         */
        public boolean isTaken()
        {
            return problem == null;
        }

        /**
         * @return the picture, or <code>null</code> when the copy was refused
         */
        public ImageData getFrame()
        {
            return frame;
        }

        /**
         * @return the failed condition, or <code>null</code> when there is a picture
         */
        public String getProblem()
        {
            return problem;
        }
    }
}
