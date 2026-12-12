/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.geom.AffineTransform;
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
 * frame that is one colour apart from a trace at its edge is caught by the caller rather than handed
 * over as a form.
 * </p>
 * <p>
 * The rectangle is the other half of the price, and it is where a screen copy goes silently wrong. SWT
 * reports a control in points, while AWT reads the screen in device pixels, and the two spaces are
 * not the same number scaled everywhere: a display at 125% has its own transform, and a desktop of two
 * such displays has two of them. Passing the SWT rectangle straight to {@code Robot} therefore
 * photographed a region that mostly did not exist - a frame of black with one row of pixels at its
 * edge, reported as a picture. The mapping here is per display: the display whose AWT bounds hold the
 * canvas supplies its own transform, applied to the canvas's offset inside that display, and a canvas
 * that no AWT display holds is refused rather than guessed at ({@link #capture}).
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
         * @param x the region's left edge, in the device pixels AWT reads the screen in
         * @param y the region's top edge, in the same pixels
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
     * <p>
     * The SWT rectangle is mapped to the pixels AWT reads before anything is read: the display that
     * holds the canvas supplies the scale, and the region is that display's own. A canvas no display
     * holds is refused - the two toolkits disagree about where the window is, and a region guessed
     * from their disagreement is exactly the frame of black this mapping exists to prevent.
     * </p>
     *
     * @param view what the editor offers right now; may be <code>null</code>
     * @param layout the displays as AWT reports them; must not be <code>null</code>
     * @param grabber where the pixels come from; must not be <code>null</code>
     * @return the picture, or the reason there is not one; never <code>null</code>
     */
    public static Outcome capture(EditorView view, ScreenLayout layout, ScreenGrabber grabber)
    {
        String problem = visibilityProblem(view);
        if (problem != null)
        {
            return Outcome.refused(problem);
        }

        ScreenDevice device = layout.deviceFor(view.getX(), view.getY());
        if (device == null)
        {
            return Outcome.refused(noDisplayProblem(view));
        }

        PhysicalRectangle region =
            device.physicalRectangle(view.getX(), view.getY(), view.getWidth(), view.getHeight());
        if (region.getWidth() <= 0 || region.getHeight() <= 0)
        {
            return Outcome.refused("the form designer lies outside the display AWT reports for it"); //$NON-NLS-1$
        }

        Activator.logDebug(captureTrace(view, device, region));

        try
        {
            ImageData frame = grabber.grab(region.getX(), region.getY(), region.getWidth(),
                region.getHeight());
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
     * The refusal for a canvas no display holds, naming the position so the disagreement can be read
     * off the answer.
     *
     * @param view the editor the copy was asked for
     * @return the condition in words
     */
    private static String noDisplayProblem(EditorView view)
    {
        return "the form designer sits at " + view.getX() + "," + view.getY() //$NON-NLS-1$ //$NON-NLS-2$
            + " on screen, a position that is on no display this system reports, so there are no " //$NON-NLS-1$
            + "pixels to read there"; //$NON-NLS-1$
    }

    /**
     * One line for the debug trace: both rectangles, the display between them and its scale.
     * <p>
     * Written only when the debug preference is on ({@link Activator#logDebug(String)}), because a
     * screenshot that lands in the wrong place cannot be diagnosed from the picture it produced -
     * the numbers that produced it are what say why. At normal logging level the call costs nothing
     * and writes nothing.
     * </p>
     *
     * @param view the rectangle SWT reported
     * @param device the display chosen for it
     * @param region the rectangle AWT is asked to read
     * @return the line, in the form a reader can compare against a probe
     */
    static String captureTrace(EditorView view, ScreenDevice device, PhysicalRectangle region)
    {
        return "get_form_screenshot window capture: SWT rectangle " //$NON-NLS-1$
            + described(view.getX(), view.getY(), view.getWidth(), view.getHeight())
            + "; device " + device.describe() //$NON-NLS-1$
            + "; physical rectangle " + region.describe(); //$NON-NLS-1$
    }

    /**
     * @param x the rectangle's left edge
     * @param y the rectangle's top edge
     * @param width the rectangle's width
     * @param height the rectangle's height
     * @return the four numbers, labelled
     */
    static String described(int x, int y, int width, int height)
    {
        return "x=" + x + ",y=" + y + ",width=" + width + ",height=" + height; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * A rectangle in the pixels AWT reads: the coordinates the screen copy is asked from.
     */
    public static final class PhysicalRectangle
    {
        private final int x;

        private final int y;

        private final int width;

        private final int height;

        /**
         * @param x the left edge
         * @param y the top edge
         * @param width the width
         * @param height the height
         */
        public PhysicalRectangle(int x, int y, int width, int height)
        {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        /**
         * @return the left edge
         */
        public int getX()
        {
            return x;
        }

        /**
         * @return the top edge
         */
        public int getY()
        {
            return y;
        }

        /**
         * @return the width
         */
        public int getWidth()
        {
            return width;
        }

        /**
         * @return the height
         */
        public int getHeight()
        {
            return height;
        }

        /**
         * @return the four numbers, labelled
         */
        public String describe()
        {
            return described(x, y, width, height);
        }
    }

    /**
     * One display as AWT reports it: where its bounds sit in the AWT desktop, and how that display's
     * user space maps to the pixels it is read in.
     * <p>
     * The scale is the display's own, taken from its default transform, because a desktop may hold
     * displays at different settings - one place's 125% says nothing about another's. The transform
     * AWT reports is local to the display, so it is applied to the offset of the point inside the
     * display's bounds and the bounds' own placement is carried through unchanged.
     * </p>
     */
    public static final class ScreenDevice
    {
        private final String id;

        private final int x;

        private final int y;

        private final int width;

        private final int height;

        private final double scaleX;

        private final double scaleY;

        /**
         * @param id the name the platform gives the display, for the trace
         * @param x the left edge of the display's AWT bounds
         * @param y the top edge of the display's AWT bounds
         * @param width the width of the display's AWT bounds
         * @param height the height of the display's AWT bounds
         * @param scaleX how many device pixels one unit of the display's user space covers
         * @param scaleY the same down the screen
         */
        public ScreenDevice(String id, int x, int y, int width, int height, double scaleX, double scaleY)
        {
            this.id = id;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.scaleX = scaleX > 0 && !Double.isInfinite(scaleX) ? scaleX : 1.0;
            this.scaleY = scaleY > 0 && !Double.isInfinite(scaleY) ? scaleY : 1.0;
        }

        /**
         * Reads a display AWT reports.
         *
         * @param device the display
         * @return its bounds and its scale
         */
        public static ScreenDevice of(GraphicsDevice device)
        {
            GraphicsConfiguration configuration = device.getDefaultConfiguration();
            java.awt.Rectangle bounds = configuration.getBounds();
            AffineTransform transform = configuration.getDefaultTransform();
            return new ScreenDevice(device.getIDstring(), bounds.x, bounds.y, bounds.width,
                bounds.height, transform.getScaleX(), transform.getScaleY());
        }

        /**
         * @param pointX the point's horizontal position in AWT's desktop space
         * @param pointY the point's vertical position in AWT's desktop space
         * @return whether this display's AWT bounds hold the point
         */
        public boolean holds(int pointX, int pointY)
        {
            return pointX >= x && pointX < x + width && pointY >= y && pointY < y + height;
        }

        /**
         * Maps a rectangle this display holds onto the pixels the display is read in.
         * <p>
         * Rounded outward, so the copy covers the whole canvas rather than a row or a column short of
         * it: the left and top edges go down, the right and bottom edges go up. The result is then
         * kept inside the display, which both drops a canvas that runs past its edge instead of
         * reading black and stops the outward rounding from asking for a pixel the display does not
         * have.
         * </p>
         *
         * @param pointX the rectangle's left edge in AWT's desktop space
         * @param pointY the rectangle's top edge in AWT's desktop space
         * @param rectangleWidth the rectangle's width
         * @param rectangleHeight the rectangle's height
         * @return the same rectangle in device pixels
         */
        public PhysicalRectangle physicalRectangle(int pointX, int pointY, int rectangleWidth,
            int rectangleHeight)
        {
            int left = x + (int)Math.floor((pointX - (double)x) * scaleX);
            int top = y + (int)Math.floor((pointY - (double)y) * scaleY);
            int right = x
                + (int)Math.ceil((pointX + (double)rectangleWidth - x) * scaleX);
            int bottom = y
                + (int)Math.ceil((pointY + (double)rectangleHeight - y) * scaleY);

            int displayRight = x + (int)Math.floor(width * scaleX);
            int displayBottom = y + (int)Math.floor(height * scaleY);

            left = Math.max(left, x);
            top = Math.max(top, y);
            right = Math.min(right, displayRight);
            bottom = Math.min(bottom, displayBottom);

            return new PhysicalRectangle(left, top, Math.max(0, right - left),
                Math.max(0, bottom - top));
        }

        /**
         * @return the bounds and the scale, labelled, for the trace
         */
        public String describe()
        {
            return id + " at " + described(x, y, width, height) + ", scale " + scaleX + "x" + scaleY; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * The displays of this desktop, asked which one holds a point.
     * <p>
     * A seam, like {@link ScreenGrabber}: the mapping is arithmetic over the displays and is checked
     * by a test against made-up ones, so no test needs a screen.
     * </p>
     */
    public interface ScreenLayout
    {
        /**
         * @param pointX the point's horizontal position in AWT's desktop space
         * @param pointY the point's vertical position in AWT's desktop space
         * @return the display that holds the point, or <code>null</code> when none does
         */
        ScreenDevice deviceFor(int pointX, int pointY);
    }

    /**
     * The displays AWT reports for this session.
     * <p>
     * Read on every call rather than cached: a capture happens at human pace, and a display added,
     * removed, moved or rescaled between two calls is a real thing this must not answer from an old
     * list. A headless JVM has no displays, which reads as "no display holds the canvas" and is
     * refused with the position named.
     * </p>
     *
     * @return the layout of this session
     */
    public static ScreenLayout screenLayout()
    {
        return (pointX, pointY) ->
        {
            if (GraphicsEnvironment.isHeadless())
            {
                return null;
            }

            for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getScreenDevices())
            {
                ScreenDevice screen = ScreenDevice.of(device);
                if (screen.holds(pointX, pointY))
                {
                    return screen;
                }
            }
            return null;
        };
    }

    /**
     * The screen as this session shows it, in device pixels.
     * <p>
     * AWT reads the region it is given in the pixels of the display, so the rectangle it receives is
     * the one {@link ScreenDevice#physicalRectangle} produced - never the SWT rectangle itself.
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
