/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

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
 * nests them, the page strip of a panel above the controls it navigates, and the shapes of a
 * command bar inside it. It reads the snapshot and the view state and edits neither - a press on
 * an element or a tab only reaches the {@link Host}, which alone talks to the session.
 * <p>
 * A page of a panel is switched in the view state alone; the form's own root pages are not
 * drawn here at all and stay with the editor's own selector. The stored geometry is never moved
 * for the drawing: the strip and the bar's items are figures laid over the box as it is.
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
            Figure figure = FormFigures.create(element);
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
            // The children go in first, the page strip after them: what is added later lies above
            // in Draw2d and is the first to answer the pointer, so a tab stays reachable where a
            // control's box overlaps the strip.
            add(element.children, element.id, element.pages, figure, view, host, figures);
            addPageStrip(figure, element, view, host);
        }
    }

    /**
     * The navigation strip of a panel with more than one known page, or nothing: the strip is a
     * way to the pages, not an assertion about the tab settings the editor does not read.
     */
    private static void addPageStrip(Figure figure, FormSnapshot.Element element, FormViewState view, Host host)
    {
        List<FormSnapshot.Page> pages = FormViewState.knownPages(element.pages);
        if (pages.size() < 2) { return; }
        int[][] tabs = FormViewState.pageTabs(element.box, pages.size());
        String shown = view.page(element.id, element.pages);
        for (int i = 0; i < pages.size(); i++)
        {
            FormSnapshot.Page page = pages.get(i);
            boolean active = Objects.equals(page.name, shown);
            Label tab = FormFigures.pageTab(FormFigures.text(page.title, page.name), tabs[i][2], active);
            tab.setToolTip(new Label("page " + page.name + " of " + element.name //$NON-NLS-1$ //$NON-NLS-2$
                + " - navigation; the tab settings are not read")); //$NON-NLS-1$
            figure.add(tab, new Rectangle(tabs[i][0], tabs[i][1], tabs[i][2], tabs[i][3]));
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
}
