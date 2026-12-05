/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.draw2d.ColorConstants;
import org.eclipse.draw2d.Figure;
import org.eclipse.draw2d.IFigure;
import org.eclipse.draw2d.Label;
import org.eclipse.draw2d.LineBorder;
import org.eclipse.draw2d.MouseEvent;
import org.eclipse.draw2d.MouseListener;
import org.eclipse.draw2d.MouseMotionListener;
import org.eclipse.draw2d.geometry.Rectangle;

import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.FormViewState;

/**
 * The schematic's figure tree over one snapshot: a figure per element, nested as the layout
 * nests them, the pages of a panel offered where they lie over no control, and the shapes of a
 * command bar inside it. It reads the snapshot and the view state and edits neither - a press on
 * an element or a tab only reaches the {@link Host}, which alone talks to the session.
 * <p>
 * A strip never lies over a control of its panel, on any page, and never outside the panel:
 * {@link FormViewState#pageStrip} finds the free area over the stored coordinates, which are
 * not moved. A page of a panel is switched in the view state alone; the form's own root pages
 * are not drawn here at all and stay with the editor's own selector.
 * </p>
 */
final class FormSchematic
{
    /** What the schematic reports to its editor. */
    interface Host
    {
        /** The user pressed an element other than the selected one. */
        void select(FormSnapshot.Element element);

        /** The user pressed the selected element; the editor decides whether a drag starts. */
        void press(FormSnapshot.Element element, Figure figure, MouseEvent event);

        /** The user released the pointer. */
        void release(MouseEvent event);

        /** The pointer moved while pressed. */
        void drag(MouseEvent event);

        /** The user chose a page of a panel; the view state already holds it. */
        void pageSelected();
    }

    private FormSchematic() { }

    /**
     * Adds the figures of every visible element under the form figure.
     *
     * @param snapshot the snapshot to draw
     * @param view the navigation state: which pages are shown and which element is selected
     * @param form the figure of the form
     * @param host the editor
     * @return the figure of every element that was added, by element id
     */
    static Map<String, IFigure> populate(FormSnapshot snapshot, FormViewState view, Figure form, Host host)
    {
        Map<String, IFigure> figures = new HashMap<>();
        add(snapshot.elements, "root", snapshot.pages, form, view, host, figures); //$NON-NLS-1$
        return figures;
    }

    private static void add(List<FormSnapshot.Element> elements, String panel, List<FormSnapshot.Page> pages,
        Figure parent, FormViewState view, Host host, Map<String, IFigure> figures)
    {
        for (FormSnapshot.Element element : elements) {
            if (!view.visible(panel, pages, element.page) || element.box == null) { continue; }
            List<FormSnapshot.Page> known = FormViewState.knownPages(element.pages);
            // a way to the panel's pages that no control lies under; a panel that has one
            // gives its caption line up to it
            FormViewState.PageStrip strip = FormViewState.pageStrip(element.box, occupiedBy(element), known.size());
            Figure figure = FormFigures.create(element, !strip.shown);
            int[] bounds = FormViewState.bounds(element.box);
            parent.add(figure, new Rectangle(bounds[0], bounds[1], bounds[2], bounds[3]));
            figures.put(element.id, figure);
            if (Objects.equals(element.id, view.selection())) { figure.setBorder(new LineBorder(ColorConstants.blue, 2)); }
            figure.addMouseListener(new MouseListener.Stub() {
                @Override public void mousePressed(MouseEvent event) {
                    if (!Objects.equals(element.id, view.selection())) { host.select(element); event.consume(); return; }
                    host.press(element, figure, event); event.consume();
                }
                @Override public void mouseReleased(MouseEvent event) { host.release(event); event.consume(); }
            });
            figure.addMouseMotionListener(new MouseMotionListener.Stub() {
                @Override public void mouseDragged(MouseEvent event) { host.drag(event); event.consume(); }
            });
            add(element.children, element.id, element.pages, figure, view, host, figures);
            addPageStrip(figure, element, known, strip, view, host);
        }
    }

    /**
     * The boxes of an element's direct children on every page, as the layout stores them: what
     * a strip of the element must not lie over. A child without a box is not drawn and holds no
     * place.
     */
    private static List<int[]> occupiedBy(FormSnapshot.Element element)
    {
        List<int[]> boxes = new ArrayList<>();
        for (FormSnapshot.Element child : element.children)
        {
            if (child.box != null) { boxes.add(child.box); }
        }
        return boxes;
    }

    /**
     * The pages the inspector offers for a selected element: the known pages of a panel that has
     * two or more of them and no room on the schematic for any of them - the same verdict the
     * drawing goes by, so the two never offer the same panel twice. Every known page is among
     * them, an empty one like any other. Everything else is offered nothing.
     *
     * @param element the selected element
     * @return the pages, in their order, or an empty list
     */
    static List<FormSnapshot.Page> pagesWithoutRoom(FormSnapshot.Element element)
    {
        if (element.box == null) { return List.of(); }
        List<FormSnapshot.Page> known = FormViewState.knownPages(element.pages);
        if (known.size() < 2 || FormViewState.pageStrip(element.box, occupiedBy(element), known.size()).shown)
        {
            return List.of();
        }
        return known;
    }

    /**
     * The way to a panel's pages: a tab per known page, or where a tab has no room one cell
     * that steps to the next page, or nothing where not even that fits. It is a way to the
     * pages, not an assertion about the tab settings the editor does not read.
     */
    private static void addPageStrip(Figure figure, FormSnapshot.Element element, List<FormSnapshot.Page> known,
        FormViewState.PageStrip strip, FormViewState view, Host host)
    {
        if (!strip.shown) { return; }
        String shown = view.page(element.id, element.pages);
        String mark = " - navigation; the tab settings are not read"; //$NON-NLS-1$
        if (strip.pager)
        {
            int[] cell = strip.cells[0];
            int current = ordinal(known, shown);
            Label pager = FormFigures.pager(current, known.size(), cell[2]);
            pager.setToolTip(new Label("pages of " + element.name + ": " + (current < 0 ? "none" : current + 1) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " of " + known.size() + " shown (" + titles(known) + "); press for the next page" + mark)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            figure.add(pager, new Rectangle(cell[0], cell[1], cell[2], cell[3]));
            pager.addMouseListener(new MouseListener.Stub() {
                @Override public void mousePressed(MouseEvent event) {
                    // The view state alone: the page is not written into the form.
                    int at = ordinal(known, view.page(element.id, element.pages));
                    view.page(element.id, known.get((at + 1) % known.size()).name);
                    host.pageSelected();
                    event.consume();
                }
            });
            return;
        }
        for (int i = 0; i < known.size(); i++)
        {
            FormSnapshot.Page page = known.get(i);
            int[] cell = strip.cells[i];
            Label tab = FormFigures.pageTab(FormFigures.text(page.title, page.name), cell[2],
                Objects.equals(page.name, shown));
            tab.setToolTip(new Label("page " + page.name + " of " + element.name + mark)); //$NON-NLS-1$ //$NON-NLS-2$
            figure.add(tab, new Rectangle(cell[0], cell[1], cell[2], cell[3]));
            tab.addMouseListener(new MouseListener.Stub() {
                @Override public void mousePressed(MouseEvent event) {
                    // The view state alone: the page is not written into the form.
                    view.page(element.id, page.name);
                    host.pageSelected();
                    event.consume();
                }
            });
        }
    }

    /** Where a page stands among the known ones, 0-based, or -1 when it is not one of them. */
    private static int ordinal(List<FormSnapshot.Page> known, String page)
    {
        for (int i = 0; i < known.size(); i++)
        {
            if (Objects.equals(known.get(i).name, page)) { return i; }
        }
        return -1;
    }

    private static String titles(List<FormSnapshot.Page> known)
    {
        StringBuilder titles = new StringBuilder();
        for (FormSnapshot.Page page : known)
        {
            if (titles.length() > 0) { titles.append(", "); } //$NON-NLS-1$
            titles.append(FormFigures.text(page.title, page.name));
        }
        return titles.toString();
    }
}
