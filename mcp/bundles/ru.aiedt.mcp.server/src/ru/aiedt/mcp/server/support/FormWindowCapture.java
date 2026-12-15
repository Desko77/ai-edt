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
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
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
 * The rectangle is the other half of the price, and it is where a screen copy goes silently wrong.
 * The two toolkits do not have to report the same numbers for the same place: in one process SWT
 * reports device pixels while {@code java.awt.Robot} reads AWT's user space, and a display at 125 per
 * cent makes those differ by exactly that factor. Neither direction may be assumed, and neither may
 * the comparison that derives it. The numbers are compared on both sides for the displays of this
 * desktop ({@link #deriveConvention}) and that answer is only a first guess: on a live 125-per-cent
 * desktop both toolkits reported the display as 2048 by 1280, so the comparison answered pass-through,
 * and the canvas rectangle was still in device pixels - 466 plus 907 reaches 1373, past a display AWT
 * reports as 1280 high. The old code clipped the height to 814 and photographed the properties panel,
 * the taskbar and the desktop. Clipping was what hid the contradiction.
 * </p>
 * <p>
 * Containment is the rule that replaced it ({@link #capture}). Both conventions are mapped, the
 * derived one first, and a candidate is usable only while its whole rectangle lies inside one AWT
 * display. The first candidate that does is read; the derived one is preferred when both do; when
 * neither does, nothing is read and the refusal names the position, the displays and both rectangles.
 * A rectangle that fits needs no clip, so no clip remains: the part that would have to be dropped is
 * evidence that the mapping is wrong, not a row to remove quietly.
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

    /**
     * How far a display rectangle SWT reports may be from the same rectangle AWT reports before the
     * two are called different, in pixels of the space they are compared in.
     * <p>
     * Not zero: a window manager may round a scaled monitor's size or placement by a pixel, and a
     * comparison that fails on that would answer "neither" for a desktop that is plainly one of the
     * two. Two pixels is far below the factor this distinguishes, which is the whole transform of a
     * scaled display.
     * </p>
     */
    private static final int BOUNDS_TOLERANCE = 2;

    private FormWindowCapture()
    {
        // utility
    }

    /**
     * How this process reports a screen position on the SWT side, against the space AWT reads.
     * <p>
     * Derived, never assumed: {@link #deriveConvention} compares the displays both toolkits report
     * for the same desktop.
     * </p>
     */
    public enum Convention
    {
        /** Both toolkits report the same units, so the rectangle is passed through unchanged. */
        SAME_UNITS("sameUnits"), //$NON-NLS-1$

        /**
         * SWT reports device pixels and AWT reads user space, so the rectangle is divided by the
         * display's own scale before AWT is asked for the pixels.
         */
        SWT_DEVICE_PIXELS("swtDevicePixels"); //$NON-NLS-1$

        private final String tag;

        Convention(String tag)
        {
            this.tag = tag;
        }

        /**
         * @return the name this convention carries in the debug line
         */
        public String getTag()
        {
            return tag;
        }

        /**
         * @return the other convention - what a second attempt reads the canvas rectangle under
         *         when the first produced no picture
         */
        public Convention other()
        {
            return this == SAME_UNITS ? SWT_DEVICE_PIXELS : SAME_UNITS;
        }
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
         * @param x the region's left edge, in the coordinates AWT reads the screen in
         * @param y the region's top edge, in the same coordinates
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
         * @return the region to copy, as the left edge on screen in the units SWT reports
         */
        public int getX()
        {
            return x;
        }

        /**
         * @return the region to copy, as the top edge on screen in the units SWT reports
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
     * Containment decides which mapping of the canvas rectangle is used. Both conventions are mapped
     * into the space AWT reads - the one this process derives first, then the other - and a candidate
     * is usable only while its whole rectangle lies inside one display. That rule is not a preference
     * but the fact that caught the defect this method was fixed for: a live desktop derived
     * pass-through from equal display bounds, and the canvas rectangle was nevertheless in device
     * pixels, so its bottom edge reached 1373 on a display AWT reports as 1280 high. The fitting
     * candidate was the divided one, and the form appeared there. A candidate that does not fit is
     * never clipped to size: the part that would have to go is the evidence that the mapping is
     * wrong, so it is quoted in the debug line and the refusal instead of being dropped.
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

        Convention derived = layout.convention();
        Candidate preferred = candidate(view, layout, derived);
        Candidate alternative = candidate(view, layout, derived.other());
        Candidate chosen = preferred.fits() ? preferred : alternative.fits() ? alternative : null;

        Activator.logDebug(captureTrace(view, preferred, alternative,
            chosen == null ? null : chosen.getConvention()));

        if (chosen == null)
        {
            return Outcome.refused(noDisplayProblem(view, layout, preferred, alternative));
        }
        return read(chosen, grabber);
    }

    /**
     * Copies the visible designer under one interpretation of the canvas rectangle.
     * <p>
     * The convention is passed in rather than derived so that a caller can retake the same canvas
     * under the other one when the frame comes back flat ({@code FormScreenshotGrabber}). Containment
     * still decides whether the rectangle may be read: one that does not lie inside a display is
     * refused there, never clipped and never read from whatever else is at its edges.
     * </p>
     *
     * @param view what the editor offers right now; may be <code>null</code>
     * @param layout the displays as AWT reports them; must not be <code>null</code>
     * @param convention which space SWT's numbers are in; must not be <code>null</code>
     * @param grabber where the pixels come from; must not be <code>null</code>
     * @return the picture, or the reason there is not one; never <code>null</code>
     */
    public static Outcome captureUnder(EditorView view, ScreenLayout layout, Convention convention,
        ScreenGrabber grabber)
    {
        String problem = visibilityProblem(view);
        if (problem != null)
        {
            return Outcome.refused(problem);
        }

        Candidate only = candidate(view, layout, convention);
        Activator.logDebug(captureTrace(view, only, null, only.fits() ? convention : null));

        if (!only.fits())
        {
            return Outcome.refused(noDisplayProblem(view, layout, only));
        }
        return read(only, grabber);
    }

    /**
     * Reads the pixels of a rectangle that lies inside a display, and answers the picture or the
     * reason there is not one.
     *
     * @param chosen the rectangle and the display that holds all of it
     * @param grabber where the pixels come from
     * @return the picture, or the reason there is not one
     */
    private static Outcome read(Candidate chosen, ScreenGrabber grabber)
    {
        AwtRectangle region = chosen.getRectangle();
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
     * The refusal for a canvas whose rectangle fits no display under the conventions that were tried,
     * naming the position, the displays the process reports and each mapped rectangle - the numbers a
     * reader compares against a probe of the same desktop.
     *
     * @param view the rectangle SWT reported
     * @param layout the displays this process reports
     * @param candidates every interpretation that was mapped, none of which fit
     * @return the condition in words
     */
    private static String noDisplayProblem(EditorView view, ScreenLayout layout,
        Candidate... candidates)
    {
        StringBuilder text = new StringBuilder();
        text.append("the form designer sits at ").append(view.getX()).append(',') //$NON-NLS-1$
            .append(view.getY())
            .append(" on screen, a position that is on no display this process reports (") //$NON-NLS-1$
            .append(layout.describeDisplays())
            .append("), and no candidate rectangle lies whole inside one of them - "); //$NON-NLS-1$
        for (int index = 0; index < candidates.length; index++)
        {
            if (index > 0)
            {
                text.append(index == candidates.length - 1 ? ", and " : ", "); //$NON-NLS-1$ //$NON-NLS-2$
            }
            text.append(candidates[index].describeFit());
        }
        text.append(" - so there are no pixels to read there"); //$NON-NLS-1$
        return text.toString();
    }

    /**
     * Maps the canvas rectangle under one convention and says which display holds the whole of it.
     * <p>
     * The display that holds the SWT position supplies the scale: that is the display the canvas is
     * on, and mapping it with another display's scale would put a correctly placed canvas in the wrong
     * place. Only when no display holds that position is the mapper unknown, and then each display is
     * tried in turn - a comparison between the toolkits that cannot be proven also leaves the
     * convention uncertain, and a mapping that lands whole inside a display is stronger evidence than
     * the position test alone. Either way the mapping still has to fit a whole display, so a guess
     * cannot be handed over as a picture.
     * </p>
     *
     * @param view the rectangle SWT reported
     * @param layout the displays of this session
     * @param convention the space the rectangle is read in
     * @return the mapped rectangle with the display that holds it, or the first mapping when none does
     */
    static Candidate candidate(EditorView view, ScreenLayout layout, Convention convention)
    {
        ScreenDevice owner = layout.deviceFor(view.getX(), view.getY(), convention);
        List<ScreenDevice> mappers = new ArrayList<>();
        if (owner != null)
        {
            mappers.add(owner);
        }
        else
        {
            mappers.addAll(layout.devices());
        }

        AwtRectangle first = null;
        for (ScreenDevice mapper : mappers)
        {
            AwtRectangle rectangle = mapper.awtRectangle(view.getX(), view.getY(), view.getWidth(),
                view.getHeight(), convention);
            if (first == null)
            {
                first = rectangle;
            }
            ScreenDevice holder = layout.displayHolding(rectangle);
            if (holder != null)
            {
                return new Candidate(convention, rectangle, holder);
            }
        }

        if (first == null)
        {
            // No display at all: there is nothing to map against, so the SWT numbers are all there is
            // to quote and the candidate cannot fit.
            first = new AwtRectangle(view.getX(), view.getY(), view.getWidth(), view.getHeight());
        }
        return new Candidate(convention, first, null);
    }

    /**
     * One line for the debug trace: the rectangle SWT reported, every candidate the mapping built
     * with its rectangle and whether it fit a display, and the convention that was finally used.
     * <p>
     * Written only when the debug preference is on ({@link Activator#logDebug(String)}), because a
     * screenshot that lands in the wrong place cannot be diagnosed from the picture it produced - the
     * numbers that produced it are what say why. The fit verdict is the half that matters here. The
     * line this one replaced showed only the clipped rectangle, and the defect it failed to explain
     * was a canvas whose bottom edge reached past the display it was read on - an edge the clip had
     * already removed.
     * </p>
     *
     * @param view the rectangle SWT reported
     * @param preferred the candidate built from the derived convention
     * @param alternative the candidate built from the other convention, or <code>null</code> when the
     *            capture was asked for one convention only
     * @param used the convention the pixels were read under, or <code>null</code> when nothing was
     *            read
     * @return the line, in the form a reader can compare against a probe
     */
    static String captureTrace(EditorView view, Candidate preferred, Candidate alternative,
        Convention used)
    {
        StringBuilder text = new StringBuilder("get_form_screenshot window capture: SWT rectangle "); //$NON-NLS-1$
        text.append(described(view.getX(), view.getY(), view.getWidth(), view.getHeight()));
        text.append("; ").append(preferred.describe()); //$NON-NLS-1$
        if (alternative != null)
        {
            text.append("; ").append(alternative.describe()); //$NON-NLS-1$
        }
        text.append("; convention used "); //$NON-NLS-1$
        text.append(used == null
            ? "none, because no candidate fits a display" //$NON-NLS-1$
            : used.getTag());
        return text.toString();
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
     * A rectangle in the coordinates AWT reads: the coordinates the screen copy is asked from.
     */
    public static final class AwtRectangle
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
        public AwtRectangle(int x, int y, int width, int height)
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
     * One interpretation of the canvas rectangle: the rectangle it maps to in the space AWT reads,
     * and the display that holds all of it when one does.
     * <p>
     * A candidate that fits nothing is kept rather than dropped. Its numbers are what the debug line
     * and the refusal quote, and a reader comparing them against a probe of the same desktop sees
     * which mapping ran past which edge - the fact that says the convention was the wrong one.
     * </p>
     */
    public static final class Candidate
    {
        private final Convention convention;

        private final AwtRectangle rectangle;

        private final ScreenDevice display;

        /**
         * @param convention the interpretation the rectangle was mapped under
         * @param rectangle the rectangle it maps to
         * @param display the display holding all of it, or <code>null</code> when none does
         */
        Candidate(Convention convention, AwtRectangle rectangle, ScreenDevice display)
        {
            this.convention = convention;
            this.rectangle = rectangle;
            this.display = display;
        }

        /**
         * @return the interpretation the rectangle was mapped under
         */
        public Convention getConvention()
        {
            return convention;
        }

        /**
         * @return the rectangle in the space AWT reads
         */
        public AwtRectangle getRectangle()
        {
            return rectangle;
        }

        /**
         * @return the display that holds every pixel of the rectangle, or <code>null</code> when none
         *         does
         */
        public ScreenDevice getDisplay()
        {
            return display;
        }

        /**
         * @return whether the whole rectangle lies inside one display, and so may be read
         */
        public boolean fits()
        {
            return display != null;
        }

        /**
         * @return the numbers and the fit verdict, for the debug line
         */
        public String describe()
        {
            return "candidate " + convention.getTag() + ": AWT rectangle " + rectangle.describe() //$NON-NLS-1$ //$NON-NLS-2$
                + (fits() ? " - fits " + display.describe() : " - fits no display"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * @return the numbers and the interpretation, for a refusal
         */
        String describeFit()
        {
            return "under " + convention.getTag() + " it maps to " + rectangle.describe(); //$NON-NLS-1$ //$NON-NLS-2$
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
         * @param pointX the point's horizontal position as SWT reports it
         * @param pointY the point's vertical position as SWT reports it
         * @param convention which space SWT's numbers are in
         * @return whether this display holds the point
         */
        public boolean holdsSwt(int pointX, int pointY, Convention convention)
        {
            if (convention == Convention.SAME_UNITS)
            {
                return holds(pointX, pointY);
            }

            int left = swtOriginX();
            int top = swtOriginY();
            return pointX >= left && pointX < left + swtWidth() && pointY >= top
                && pointY < top + swtHeight();
        }

        /**
         * @param bounds a display as SWT reports it, as {x, y, width, height}
         * @return whether this display's AWT bounds are that rectangle
         */
        boolean matchesAwtBounds(int[] bounds)
        {
            return sameRectangle(bounds, x, y, width, height);
        }

        /**
         * @param bounds a display as SWT reports it, as {x, y, width, height}
         * @return whether this display's bounds, scaled into the device pixels SWT reports, are that
         *         rectangle
         */
        boolean matchesScaledBounds(int[] bounds)
        {
            return sameRectangle(bounds, swtOriginX(), swtOriginY(), swtWidth(), swtHeight());
        }

        /**
         * @return whether this display's transform is the identity
         */
        boolean isUnscaled()
        {
            return scaleX == 1.0 && scaleY == 1.0;
        }

        /**
         * Maps a rectangle this display holds into the coordinates AWT reads.
         * <p>
         * The factor is applied in the direction the comparison established: a display whose SWT
         * bounds are its AWT bounds multiplied by its transform reports device pixels, so the numbers
         * are divided by that transform to land in AWT's user space. Rounded outward, so the copy
         * covers the whole canvas rather than a row or a column short of it: the left and top edges
         * go down, the right and bottom edges go up. Nothing is clipped or corrected here - the
         * caller keeps a rectangle only while the whole of it lies inside a display
         * ({@link #holdsAll}), and refuses it otherwise. Outward rounding can therefore never be used
         * to ask for a pixel the display does not have, and a mapping that landed somewhere else
         * cannot be made to look right by a clip.
         * </p>
         *
         * @param pointX the rectangle's left edge as SWT reported it
         * @param pointY the rectangle's top edge as SWT reported it
         * @param rectangleWidth the rectangle's width
         * @param rectangleHeight the rectangle's height
         * @param convention which space SWT's numbers are in
         * @return the same rectangle in the coordinates AWT reads
         */
        public AwtRectangle awtRectangle(int pointX, int pointY, int rectangleWidth,
            int rectangleHeight, Convention convention)
        {
            if (convention == Convention.SAME_UNITS)
            {
                return new AwtRectangle(pointX, pointY, rectangleWidth, rectangleHeight);
            }

            int originX = swtOriginX();
            int originY = swtOriginY();
            int left = x + (int)Math.floor((pointX - (double)originX) / scaleX);
            int top = y + (int)Math.floor((pointY - (double)originY) / scaleY);
            int right = x + (int)Math.ceil((pointX + (double)rectangleWidth - originX) / scaleX);
            int bottom = y + (int)Math.ceil((pointY + (double)rectangleHeight - originY) / scaleY);

            return new AwtRectangle(left, top, Math.max(0, right - left), Math.max(0, bottom - top));
        }

        /**
         * @param rectangle a rectangle in the coordinates AWT reads
         * @return whether this display holds every pixel of it - a rectangle that runs past an edge
         *         is not on this display as a whole, whatever part of it is
         */
        public boolean holdsAll(AwtRectangle rectangle)
        {
            return rectangle.getWidth() > 0 && rectangle.getHeight() > 0
                && rectangle.getX() >= x && rectangle.getY() >= y
                && rectangle.getX() + rectangle.getWidth() <= x + width
                && rectangle.getY() + rectangle.getHeight() <= y + height;
        }

        /**
         * @return this display's left edge in the device pixels the comparison established SWT
         *         reports, which is its AWT edge multiplied by its own transform
         */
        private int swtOriginX()
        {
            return (int)Math.round(x * scaleX);
        }

        /**
         * @return this display's top edge in the device pixels the comparison established SWT
         *         reports
         */
        private int swtOriginY()
        {
            return (int)Math.round(y * scaleY);
        }

        /**
         * @return this display's width in the device pixels the comparison established SWT reports
         */
        private int swtWidth()
        {
            return (int)Math.round(width * scaleX);
        }

        /**
         * @return this display's height in the device pixels the comparison established SWT reports
         */
        private int swtHeight()
        {
            return (int)Math.round(height * scaleY);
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
     * @param bounds a display as one toolkit reports it, as {x, y, width, height}
     * @param x the left edge to compare with
     * @param y the top edge to compare with
     * @param width the width to compare with
     * @param height the height to compare with
     * @return whether the two rectangles are the same within {@value #BOUNDS_TOLERANCE} pixels
     */
    private static boolean sameRectangle(int[] bounds, int x, int y, int width, int height)
    {
        return Math.abs(bounds[0] - x) <= BOUNDS_TOLERANCE
            && Math.abs(bounds[1] - y) <= BOUNDS_TOLERANCE
            && Math.abs(bounds[2] - width) <= BOUNDS_TOLERANCE
            && Math.abs(bounds[3] - height) <= BOUNDS_TOLERANCE;
    }

    /**
     * The displays of this desktop, and how this process reports screen positions on the SWT side.
     * <p>
     * A seam, like {@link ScreenGrabber}: the mapping and the convention are arithmetic over the
     * displays and are checked by a test against made-up ones, so no test needs a screen.
     * </p>
     */
    public abstract static class ScreenLayout
    {
        /**
         * @param pointX the point's horizontal position as SWT reports it
         * @param pointY the point's vertical position as SWT reports it
         * @param convention which space SWT's numbers are in
         * @return the display that holds the point, or <code>null</code> when none does
         */
        public ScreenDevice deviceFor(int pointX, int pointY, Convention convention)
        {
            for (ScreenDevice device : devices())
            {
                if (device.holdsSwt(pointX, pointY, convention))
                {
                    return device;
                }
            }
            return null;
        }

        /**
         * @param rectangle a rectangle in the coordinates AWT reads
         * @return the display whose bounds hold every pixel of the rectangle, or <code>null</code>
         *         when none does
         */
        public ScreenDevice displayHolding(AwtRectangle rectangle)
        {
            for (ScreenDevice device : devices())
            {
                if (device.holdsAll(rectangle))
                {
                    return device;
                }
            }
            return null;
        }

        /**
         * @return how this process reports screen positions on the SWT side
         */
        public abstract Convention convention();

        /**
         * @return the displays this process reports, each as a reader can compare it against a probe
         *         of the same desktop
         */
        public String describeDisplays()
        {
            List<ScreenDevice> devices = devices();
            if (devices.isEmpty())
            {
                return "no display is reported"; //$NON-NLS-1$
            }

            StringBuilder text = new StringBuilder();
            for (ScreenDevice device : devices)
            {
                if (text.length() > 0)
                {
                    text.append("; "); //$NON-NLS-1$
                }
                text.append(device.describe());
            }
            return text.toString();
        }

        /**
         * @return the displays of this desktop, in AWT's user space
         */
        protected abstract List<ScreenDevice> devices();
    }

    /**
     * Derives how SWT reports screen positions by comparing the displays both toolkits describe.
     * <p>
     * The same display is reported twice for this process: once by SWT and once by AWT. When the two
     * rectangles are the same, the toolkits are in one space and the SWT rectangle is passed through
     * unchanged. When SWT's rectangle is AWT's bounds multiplied by the display's transform, SWT is
     * reporting device pixels and the rectangle is divided to land in AWT's user space. The direction
     * is not read off a manual: it was established on a live 125 per cent desktop, where the
     * multiplied rectangle ran past the bottom of the display AWT reports and came back black while
     * the divided one showed the form designer - pixels AWT has no room for cannot be photographed,
     * so the multiplied rectangle was the wrong side of the factor.
     * </p>
     * <p>
     * The answer is a first guess and not a decision. {@link #capture} tests it by containment and
     * falls back to the other convention when its rectangle does not lie whole inside a display,
     * because the live desktop that produced the measurement above also reported equal display bounds
     * and so derived pass-through for a canvas rectangle that was in device pixels.
     * </p>
     * <p>
     * With no display readable on either side the answer is still needed. A process whose AWT side
     * reports a transform other than 1 is reading a user space that differs from the device pixels
     * SWT reports on the same desktop - the live measurement - so the scaled convention is chosen;
     * with every transform at 1 the two spaces carry the same numbers and pass-through is. Neither
     * choice can be proven there, which is why the caller takes a second frame under the other one.
     * </p>
     *
     * @param swtDisplays the displays as SWT reports them, each as {x, y, width, height}
     * @param awtDevices the displays as AWT reports them
     * @return the convention that takes SWT units into AWT user space
     */
    static Convention deriveConvention(int[][] swtDisplays, List<ScreenDevice> awtDevices)
    {
        int sameUnits = 0;
        int devicePixels = 0;

        for (ScreenDevice device : awtDevices)
        {
            for (int[] display : swtDisplays)
            {
                if (device.matchesAwtBounds(display))
                {
                    sameUnits++;
                }
                else if (device.matchesScaledBounds(display))
                {
                    devicePixels++;
                }
            }
        }

        if (sameUnits != 0 || devicePixels != 0)
        {
            return sameUnits >= devicePixels ? Convention.SAME_UNITS : Convention.SWT_DEVICE_PIXELS;
        }

        for (ScreenDevice device : awtDevices)
        {
            if (!device.isUnscaled())
            {
                return Convention.SWT_DEVICE_PIXELS;
            }
        }
        return Convention.SAME_UNITS;
    }

    /**
     * The displays AWT reports for this session, and the convention derived from what SWT reports
     * beside it.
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
        return new ScreenLayout()
        {
            @Override
            public Convention convention()
            {
                return deriveConvention(swtMonitorBounds(), devices());
            }

            @Override
            protected List<ScreenDevice> devices()
            {
                return awtDevices();
            }
        };
    }

    /**
     * @return the displays of this session as AWT reports them; empty for a headless JVM
     */
    static List<ScreenDevice> awtDevices()
    {
        List<ScreenDevice> devices = new ArrayList<>();
        if (GraphicsEnvironment.isHeadless())
        {
            return devices;
        }

        for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment()
            .getScreenDevices())
        {
            devices.add(ScreenDevice.of(device));
        }
        return devices;
    }

    /**
     * @return the displays of this session as SWT reports them, each as {x, y, width, height};
     *         empty when this call is not on a display thread, which leaves the comparison without
     *         SWT's half
     */
    static int[][] swtMonitorBounds()
    {
        Display display = Display.getCurrent();
        if (display == null || display.isDisposed())
        {
            return new int[0][];
        }

        Monitor[] monitors = display.getMonitors();
        int[][] bounds = new int[monitors.length][];
        for (int index = 0; index < monitors.length; index++)
        {
            Rectangle area = monitors[index].getBounds();
            bounds[index] = new int[] {area.x, area.y, area.width, area.height};
        }
        return bounds;
    }

    /**
     * The screen as this session shows it, in AWT's user space.
     * <p>
     * AWT reads the region it is given in the coordinates its own displays report, so the rectangle
     * it receives is the one {@link ScreenDevice#awtRectangle} produced - never the SWT rectangle
     * itself.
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
     * <p>
     * Row by row, into the row of the destination the row belongs to: SWT's five-argument
     * {@code setPixels} writes the width and one row it is given, so asking it for the whole frame
     * once wrote the first row and left every other row of the picture black - the "black frame with
     * one line" the live check caught, and the reason a 1553 by 1018 screen copy reported one row
     * with any non-zero byte in it. The row is written at offset {@code y * bytesPerLine} by SWT
     * itself, which is what keeps the destination's stride, its byte order and its alpha right
     * rather than re-deriving them here.
     * </p>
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
        int[] row = new int[width];
        for (int y = 0; y < height; y++)
        {
            System.arraycopy(pixels, y * width, row, 0, width);
            image.setPixels(0, y, width, row, 0);
        }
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
