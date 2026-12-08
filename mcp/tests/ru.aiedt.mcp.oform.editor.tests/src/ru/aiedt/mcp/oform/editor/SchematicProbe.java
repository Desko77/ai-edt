/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.eclipse.draw2d.Figure;
import org.eclipse.draw2d.Graphics;
import org.eclipse.draw2d.IFigure;
import org.eclipse.draw2d.Label;
import org.eclipse.draw2d.LightweightSystem;
import org.eclipse.draw2d.SWTGraphics;
import org.eclipse.draw2d.XYLayout;
import org.eclipse.draw2d.geometry.Rectangle;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Shell;

import ru.aiedt.mcp.oform.session.FormSnapshot;

/**
 * A Draw2d canvas no pointer reaches and no window shows: a shell that is created and never
 * opened, a canvas on it, a {@link LightweightSystem} over the canvas, and the canvas' own
 * listeners as the only source of mouse events. What the tests press is what the editor's
 * canvas would dispatch; what they paint goes to an {@link Image}, never to the desktop.
 */
final class SchematicProbe implements AutoCloseable
{
    /** The canvas' size, in pixels; the synthetic form is 483 by 364 form units. */
    static final int WIDTH = 600;

    static final int HEIGHT = 450;

    /** The colour of an unpainted pixel of the paint probe. */
    static final int UNPAINTED = 0xff00ff;

    final Display display;

    private final Shell shell;

    private final Canvas canvas;

    private final LightweightSystem system;

    SchematicProbe()
    {
        display = Display.getDefault();
        shell = new Shell(display, SWT.NONE);
        canvas = new Canvas(shell, SWT.NO_BACKGROUND);
        canvas.setSize(WIDTH, HEIGHT);
        system = new LightweightSystem();
        system.setControl(canvas);
    }

    /** The shell the canvas lies on: created and never opened, for a test that lays out other controls beside it. */
    Shell shell()
    {
        return shell;
    }

    /** Puts a figure tree on the canvas as the editor's canvas would hold it, laid out and validated. */
    Figure show(Figure form)
    {
        system.setContents(form);
        Event resize = new Event();
        resize.widget = canvas;
        canvas.notifyListeners(SWT.Resize, resize);
        form.validate();
        return form;
    }

    /** Presses and releases the left button at a canvas point, through the canvas' own listeners. */
    void press(int x, int y)
    {
        Event event = new Event();
        event.widget = canvas;
        event.x = x;
        event.y = y;
        event.button = 1;
        canvas.notifyListeners(SWT.MouseDown, event);
        canvas.notifyListeners(SWT.MouseUp, event);
    }

    /**
     * Paints a figure tree onto an image that starts unpainted, so a pixel outside every
     * figure's clip tells: whatever drew there was not cut off.
     *
     * @param form the tree
     * @return the image; the caller disposes it
     */
    Image paint(Figure form)
    {
        Image image = new Image(display, new ImageData(WIDTH, HEIGHT, 24, new PaletteData(0xff0000, 0xff00, 0xff)));
        GC gc = new GC(image);
        Color unpainted = new Color(0xff, 0x00, 0xff);
        gc.setBackground(unpainted);
        gc.fillRectangle(0, 0, WIDTH, HEIGHT);
        Graphics graphics = new SWTGraphics(gc);
        form.paint(graphics);
        graphics.dispose();
        gc.dispose();
        unpainted.dispose();
        return image;
    }

    /** The form as the editor frames it: opaque white with a border, laid out by coordinates. */
    static Figure form()
    {
        Figure form = new Figure();
        form.setLayoutManager(new XYLayout());
        form.setBorder(new org.eclipse.draw2d.LineBorder());
        form.setOpaque(true);
        form.setBackgroundColor(org.eclipse.draw2d.ColorConstants.white);
        return form;
    }

    /** A transparent form figure for the paint probe: what no child paints stays unpainted. */
    static Figure transparentForm()
    {
        Figure form = new Figure();
        form.setLayoutManager(new XYLayout());
        return form;
    }

    /** The figure above the form: the root pane the lightweight system holds. */
    static Figure root(Figure form)
    {
        return (Figure) form.getParent();
    }

    static String fixture(String name)
    {
        try (InputStream in = SchematicProbe.class.getResourceAsStream("/ru/aiedt/mcp/oform/editor/" + name)) //$NON-NLS-1$
        {
            if (in == null)
            {
                throw new IOException("no fixture " + name); //$NON-NLS-1$
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
    }

    /** A snapshot of a layout text, read the way the editor's session reads one. */
    static FormSnapshot snapshot(String layoutText)
    {
        return FormSnapshot.read(layoutText, "Catalog"); //$NON-NLS-1$
    }

    /** A snapshot of one of this fragment's fixtures, by its file name under {@code fixtures/}. */
    static FormSnapshot form(String file)
    {
        return snapshot(fixture("fixtures/" + file)); //$NON-NLS-1$
    }

    static FormSnapshot.Element named(FormSnapshot snapshot, String name)
    {
        for (FormSnapshot.Element element : snapshot.allElements)
        {
            if (element.name != null && element.name.equalsIgnoreCase(name))
            {
                return element;
            }
        }
        throw new AssertionError("no element named " + name); //$NON-NLS-1$
    }

    static Rectangle bounds(FormSnapshot.Element element)
    {
        int[] bounds = ru.aiedt.mcp.oform.session.FormViewState.bounds(element.box);
        return new Rectangle(bounds[0], bounds[1], bounds[2], bounds[3]);
    }

    /** The kind a figure's tooltip names it by: the first word of the tooltip. */
    static String kindOf(IFigure figure)
    {
        IFigure tip = figure.getToolTip();
        return tip instanceof Label label ? label.getText().split("\\s+")[0] : ""; //$NON-NLS-1$
    }

    @Override
    public void close()
    {
        if (canvas != null && !canvas.isDisposed())
        {
            canvas.dispose();
        }
        if (shell != null && !shell.isDisposed())
        {
            shell.dispose();
        }
    }
}
