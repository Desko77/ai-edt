/** AI-EDT Ordinary Form Editor. Copyright (C) 2026 Desko77. AGPL-3.0-or-later. */
package ru.aiedt.mcp.oform.editor;

import org.eclipse.draw2d.ColorConstants;
import org.eclipse.draw2d.Figure;
import org.eclipse.draw2d.Graphics;
import org.eclipse.draw2d.Label;
import org.eclipse.draw2d.LineBorder;
import org.eclipse.draw2d.StackLayout;
import org.eclipse.draw2d.TextUtilities;
import org.eclipse.draw2d.geometry.Rectangle;
import ru.aiedt.mcp.oform.session.FormSnapshot;
import ru.aiedt.mcp.oform.session.FormViewState;
import ru.aiedt.mcp.oform.session.RenderKinds;

/**
 * Snapshot-only schematic figures. They do not run BSL or emulate a platform widget. A field
 * shows the readable name of its binding and nothing when a segment of it stayed an id; the
 * items of a command bar are shapes of their own, by the kind the reader recorded; the pages of
 * a panel are tabs, or one cell stepping through them. Nothing here changes the snapshot it
 * draws, and nothing here decides where a strip goes - {@link FormViewState} does, over the
 * stored coordinates.
 */
final class FormFigures
{
    /** What follows the caption of a command that opens a submenu: one button, and nothing opens. */
    static final String SUBMENU_MARK = " \u25be";

    /** What follows the count of the cell that steps through a panel's pages: press for the next one. */
    static final String NEXT_MARK = " \u25b8";

    private FormFigures() { }

    static Figure create(FormSnapshot.Element element)
    {
        return create(element, true);
    }

    /**
     * @param element the element to draw
     * @param captioned whether to draw the caption line; a panel whose pages take a strip of
     *        their own gives its caption line up to it
     * @return the figure
     */
    static Figure create(FormSnapshot.Element element, boolean captioned)
    {
        Figure figure = new Figure() {
            @Override protected void paintFigure(Graphics g)
            {
                super.paintFigure(g);
                Rectangle b = getBounds().getCopy();
                g.setForegroundColor(ColorConstants.darkGray);
                String branch = element.renderBranch;
                if (RenderKinds.SEPARATOR.equals(branch)) {
                    if (b.width >= b.height) { g.drawLine(b.x, b.y + b.height / 2, b.right(), b.y + b.height / 2); }
                    else { g.drawLine(b.x + b.width / 2, b.y, b.x + b.width / 2, b.bottom()); }
                } else if (RenderKinds.TABLE.equals(branch)) {
                    int x = b.x;
                    for (FormSnapshot.Column column : element.columns) {
                        int width = 90;
                        try { width = Math.max(1, Integer.parseInt(column.width)); }
                        catch (NumberFormatException e) { /* explicitly schematic default */ }
                        g.drawText(text(column.title, column.name), x + 3, b.y + 3);
                        x += width;
                        if (x < b.right()) { g.drawLine(x, b.y, x, b.bottom()); }
                    }
                    for (int y = b.y + 24; y < b.bottom(); y += 24) { g.drawLine(b.x, y, b.right(), y); }
                }
            }
        };
        figure.setLayoutManager(new org.eclipse.draw2d.XYLayout());
        String branch = element.renderBranch;
        if (!RenderKinds.LABEL.equals(branch) && !RenderKinds.SEPARATOR.equals(branch)) {
            figure.setBorder(new LineBorder(ColorConstants.gray));
        }
        figure.setOpaque(!RenderKinds.LABEL.equals(branch) && !RenderKinds.SEPARATOR.equals(branch));
        figure.setBackgroundColor(RenderKinds.BUTTON.equals(branch) ? ColorConstants.button : ColorConstants.white);
        String caption = captioned ? text(element.title, element.name) : null;
        if (RenderKinds.INPUT_FIELD.equals(branch)) { caption = fieldText(element); }
        if (RenderKinds.CHECK_BOX.equals(branch)) { caption = "[ ] " + caption; }
        if (RenderKinds.RADIO_BUTTON.equals(branch)) { caption = "( ) " + caption; }
        if (RenderKinds.PLACEHOLDER.equals(branch)) { caption = element.kind + ": " + element.name + " (placeholder)"; }
        // The items of a bar are shapes of their own, not one caption; a bar that records no
        // item keeps the caption, so it is not a blank frame.
        if (RenderKinds.COMMAND_PANEL.equals(branch) && !element.buttons.isEmpty()) { caption = null; }
        if (caption != null && !RenderKinds.TABLE.equals(branch) && !RenderKinds.SEPARATOR.equals(branch)) {
            Label label = new Label(caption);
            int[] captionBox = FormViewState.captionBounds(element.box);
            figure.add(label, new Rectangle(captionBox[0], captionBox[1], captionBox[2], captionBox[3]));
        }
        if (RenderKinds.COMMAND_PANEL.equals(branch)) { addCommandItems(figure, element); }
        figure.setToolTip(new Label(tooltip(element)));
        return figure;
    }

    /**
     * What a field of input shows: the name of its binding when every segment of the path
     * resolved, and nothing when one stayed an id. A raw uuid is never drawn as content; the
     * tooltip keeps it.
     */
    static String fieldText(FormSnapshot.Element element)
    {
        return element.bindingResolved && element.data != null ? element.data : ""; //$NON-NLS-1$
    }

    static String tooltip(FormSnapshot.Element element)
    {
        if (element.data != null && !element.bindingResolved)
        {
            return element.kind + ": " + element.name + " - binding " + element.data //$NON-NLS-1$ //$NON-NLS-2$
                + " is unresolved: the preview does not name it, so the field stays empty; schematic"; //$NON-NLS-1$
        }
        return element.kind + ": " + element.name + " - schematic; style not read"; //$NON-NLS-1$
    }

    /**
     * The items of a command bar, one shape each, in their recorded order and inside the bar.
     * A separator is a line whatever its name says; a submenu is one button that opens nothing.
     * An item without room keeps its place and is cut off at the bar's edge.
     */
    private static void addCommandItems(Figure bar, FormSnapshot.Element element)
    {
        int count = element.buttons.size();
        int[] widths = new int[count];
        for (int i = 0; i < count; i++)
        {
            FormSnapshot.Button button = element.buttons.get(i);
            widths[i] = FormSnapshot.Button.SEPARATOR.equals(button.kind)
                ? FormViewState.COMMAND_SEPARATOR_WIDTH : FormViewState.commandButtonWidth(textWidth(itemText(button)));
        }
        int[][] places = FormViewState.commandBar(element.box, widths);
        for (int i = 0; i < count; i++)
        {
            FormSnapshot.Button button = element.buttons.get(i);
            Figure item = FormSnapshot.Button.SEPARATOR.equals(button.kind)
                ? barSeparator(button) : barButton(button);
            bar.add(item, new Rectangle(places[i][0], places[i][1], places[i][2], places[i][3]));
        }
    }

    private static String itemText(FormSnapshot.Button button)
    {
        String text = text(button.title, button.name);
        return FormSnapshot.Button.SUBMENU.equals(button.kind) ? text + SUBMENU_MARK : text;
    }

    /** One command of a bar, or a submenu as one button: a schematic shape, it runs nothing. */
    private static Figure barButton(FormSnapshot.Button button)
    {
        Figure shape = new Figure();
        shape.setLayoutManager(new StackLayout());
        shape.setBorder(new LineBorder(ColorConstants.gray));
        shape.setOpaque(true);
        shape.setBackgroundColor(ColorConstants.button);
        shape.add(new Label(itemText(button)));
        shape.setToolTip(new Label(button.kind + " " + button.name + " - schematic; runs nothing")); //$NON-NLS-1$ //$NON-NLS-2$
        return shape;
    }

    /** A separator of a bar: a line across the bar's height, framed by nothing. */
    private static Figure barSeparator(FormSnapshot.Button button)
    {
        Figure line = new Figure() {
            @Override protected void paintFigure(Graphics g)
            {
                super.paintFigure(g);
                Rectangle b = getBounds().getCopy();
                int inset = Math.min(3, Math.max(0, b.height / 4));
                g.setForegroundColor(ColorConstants.darkGray);
                g.drawLine(b.x + b.width / 2, b.y + inset, b.x + b.width / 2, b.bottom() - inset);
            }
        };
        line.setToolTip(new Label(button.kind + " " + button.name + " - schematic")); //$NON-NLS-1$ //$NON-NLS-2$
        return line;
    }

    /**
     * One page of a panel's strip. The chosen page is filled and framed in blue; the others are
     * outlines a control under the strip shows through. The caption is cut to the tab's width.
     *
     * @param caption the page's title, or its name
     * @param width the tab's width
     * @param active whether this is the page the view shows
     * @return the tab
     */
    static Label pageTab(String caption, int width, boolean active)
    {
        Label tab = new Label(fit(caption, width - 8));
        tab.setBorder(active ? new LineBorder(ColorConstants.blue, 2) : new LineBorder(ColorConstants.gray));
        tab.setBackgroundColor(ColorConstants.button);
        tab.setOpaque(active);
        return tab;
    }

    /**
     * The one cell that steps through a panel's pages where a tab per page has no room: it
     * shows which page is on out of how many, and the mark that pressing goes on. The mark is
     * dropped when the cell is too narrow for it.
     *
     * @param current where the shown page stands among the known ones, 0-based, or {@code -1}
     * @param pages how many pages there are
     * @param width the cell's width
     * @return the cell, filled as the chosen one
     */
    static Label pager(int current, int pages, int width)
    {
        String count = (current < 0 ? "-" : Integer.toString(current + 1)) + "/" + pages; //$NON-NLS-1$
        return pageTab(textWidth(count + NEXT_MARK) <= width - 8 ? count + NEXT_MARK : count, width, true);
    }

    /** The text cut to a width with an ellipsis, as far as the default font measures it. */
    private static String fit(String text, int width)
    {
        if (textWidth(text) <= width) { return text; }
        String ellipsis = "\u2026"; //$NON-NLS-1$
        int room = Math.max(0, width - textWidth(ellipsis));
        int kept = TextUtilities.INSTANCE.getLargestSubstringConfinedTo(text, null, room);
        return kept > 0 ? text.substring(0, kept) + ellipsis : ellipsis; //$NON-NLS-1$
    }

    /** The width of a text in the default font; needs a display, as the editor's own thread has. */
    private static int textWidth(String text)
    {
        return TextUtilities.INSTANCE.getStringExtents(text, null).width;
    }

    static String text(Object value, String fallback) { return value == null ? fallback == null ? "" : fallback : String.valueOf(value); }
}
