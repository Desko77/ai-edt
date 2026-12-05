/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.LayoutConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Layout;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.ScrollBar;
import org.eclipse.swt.widgets.Text;

/** Width-dependent layout of the Form tab's chrome, without changing its native controls. */
final class FormChrome extends Layout
{
    private static final String FULL_CUE = "Name or caption"; //$NON-NLS-1$
    private static final String SHORT_CUE = "Find"; //$NON-NLS-1$

    private final Composite frame;
    private final Composite viewport;
    private final ScrollBar bar;
    private final Point gap = LayoutConstants.getSpacing();
    private IntFunction<Plan> reflow;
    private Text search;
    private Plan last;
    private int lastWidth = -1;

    FormChrome(Composite pane)
    {
        // The non-scrolling frame reports height-for-width to the pane's existing grid.
        // The scrollbar belongs only to the chrome, never to the pane, canvas or tree.
        frame = new Composite(pane, SWT.NO_FOCUS);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(frame);
        viewport = new Composite(frame, SWT.H_SCROLL | SWT.NO_FOCUS);
        bar = viewport.getHorizontalBar();
        bar.setVisible(false);
        bar.addListener(SWT.Selection, e -> position(last));
        frame.setLayout(this);

        Display display = pane.getDisplay();
        Listener metricsChanged = e -> {
            if (!frame.isDisposed() && !pane.isDisposed())
            {
                // Revisit the frame even if the new preferred height equals its old height.
                pane.layout(true, true);
            }
        };
        display.addListener(SWT.Settings, metricsChanged);
        frame.addListener(SWT.Dispose, e -> display.removeListener(SWT.Settings, metricsChanged));
    }

    Composite controls() { return viewport; }

    void center(Control[] actions, Label pageLabel, Combo pages, Label zoomLabel, Combo zoom)
    {
        reflow = width -> centerPlan(width, actions, pageLabel, pages, zoomLabel, zoom);
        finish();
    }

    void filter(Label instruction, Text field)
    {
        search = field;
        reflow = width -> filterPlan(width, instruction, field);
        finish();
    }

    private void finish()
    {
        for (Control child : viewport.getChildren())
        {
            child.addListener(SWT.FocusIn, e -> reveal(child));
            // requestLayout coalesces native zoom notifications after the metrics of all
            // siblings have been updated, using SWT's own widget-lifetime layout queue.
            child.addListener(SWT.ZoomChanged, e -> {
                if (!frame.isDisposed()) { frame.requestLayout(); }
            });
        }
    }

    @Override protected Point computeSize(Composite composite, int wHint, int hHint, boolean changed)
    {
        if (reflow == null || viewport.isDisposed()) { return new Point(0, 0); }
        Plan plan = reflow.apply(wHint);
        int height = plan.height + (wHint != SWT.DEFAULT && plan.width > wHint ? bar.getSize().y : 0);
        return new Point(wHint == SWT.DEFAULT ? plan.width : wHint, hHint == SWT.DEFAULT ? height : hHint);
    }

    @Override protected void layout(Composite composite, boolean changed)
    {
        if (reflow == null || viewport.isDisposed()) { return; }
        Rectangle area = frame.getClientArea();
        if (area.width <= 0 || area.height <= 0) { return; }
        Plan plan = reflow.apply(area.width);
        boolean overflow = plan.width > area.width;
        int origin = overflow ? Math.min(bar.getSelection(), plan.width - area.width) : 0;
        viewport.setBounds(area);
        if (bar.getVisible() != overflow) { bar.setVisible(overflow); }
        bar.setValues(origin, 0, plan.width, area.width, 1, area.width);
        if (search != null && !search.isDisposed() && !search.getMessage().equals(plan.cue))
        {
            search.setMessage(plan.cue);
        }
        boolean geometryChanged = lastWidth != area.width || !plan.equals(last);
        last = plan;
        lastWidth = area.width;
        position(plan);
        if (geometryChanged) { reveal(frame.getDisplay().getFocusControl()); }
    }

    private void position(Plan plan)
    {
        if (plan == null || viewport.isDisposed()) { return; }
        int x = bar.getVisible() ? bar.getSelection() : 0;
        Rectangle area = viewport.getClientArea();
        for (Placement slot : plan.placements)
        {
            if (!slot.control.isDisposed())
            {
                Rectangle b = slot.bounds;
                Rectangle target = new Rectangle(area.x + b.x - x, area.y + b.y, b.width, b.height);
                if (!target.equals(slot.control.getBounds())) { slot.control.setBounds(target); }
            }
        }
    }

    private void reveal(Control control)
    {
        if (control == null || control.isDisposed() || control.getParent() != viewport
            || last == null || !bar.getVisible()) { return; }
        int width = viewport.getClientArea().width;
        int origin = bar.getSelection();
        for (Placement slot : last.placements)
        {
            if (slot.control != control) { continue; }
            Rectangle bounds = slot.bounds;
            int next = bounds.width >= width || bounds.x < origin ? bounds.x
                : Math.max(origin, bounds.x + bounds.width - width);
            if (next != origin)
            {
                bar.setSelection(next);
                position(last);
            }
            break;
        }
    }

    private Plan centerPlan(int width, Control[] actions, Label pageLabel, Combo pages, Label zoomLabel, Combo zoom)
    {
        List<Item> buttons = new ArrayList<>();
        for (Control action : actions)
        {
            if (!action.isDisposed()) { buttons.add(item(action)); }
        }
        if (pageLabel.isDisposed() || pages.isDisposed() || zoomLabel.isDisposed() || zoom.isDisposed())
        {
            return new Plan(0, 0, List.of(), null);
        }
        Item pageName = item(pageLabel), pageList = item(pages), zoomName = item(zoomLabel), zoomList = item(zoom);
        List<Item> selectors = List.of(pageName, pageList, zoomName, zoomList);
        int pageMin = minimumPageWidth(pages, zoom, zoomList.width);
        int minimum = Math.max(Math.max(pageName.width, pageMin), Math.max(zoomName.width, zoomList.width));
        for (Item button : buttons) { minimum = Math.max(minimum, button.width); }
        int available = width == SWT.DEFAULT ? Math.max(rowWidth(buttons), rowWidth(selectors)) : Math.max(width, minimum);
        Rows rows = new Rows(available);
        List<Item> row = new ArrayList<>();
        for (Item button : buttons)
        {
            if (!row.isEmpty() && rowWidth(row) + gap.x + button.width > available)
            {
                rows.add(row);
                row.clear();
            }
            row.add(button);
        }
        if (!row.isEmpty()) { rows.add(row); }
        if (rowWidth(selectors) <= available) { rows.add(selectors); }
        else
        {
            rows.pair(pageName, pageList, pageMin);
            rows.pair(zoomName, zoomList, zoomList.width);
        }
        return rows.plan(null);
    }

    private static int minimumPageWidth(Combo pages, Combo zoom, int zoomPreferred)
    {
        // Some SWT ports treat a width hint as the whole control width. Also measure the
        // trim from the same native combo style with a short, known list (Zoom), so the
        // minimum is independent of page titles without estimating the arrow in pixels.
        int zoomGlyphs = measure(zoom, gc -> {
            int widest = 0;
            for (String value : zoom.getItems()) { widest = Math.max(widest, gc.textExtent(value).x); }
            return widest;
        });
        int trim = Math.max(pages.computeSize(0, SWT.DEFAULT, true).x, zoomPreferred - zoomGlyphs);
        return trim + measure(pages, gc -> gc.getFontMetrics().getHeight());
    }

    private Plan filterPlan(int width, Label instruction, Text field)
    {
        if (instruction.isDisposed() || field.isDisposed()) { return new Plan(0, 0, List.of(), ""); } //$NON-NLS-1$
        int word = measure(instruction, gc -> {
            int longest = 0;
            for (String part : instruction.getText().split("\\s+")) //$NON-NLS-1$
            {
                longest = Math.max(longest, gc.textExtent(part, SWT.DRAW_MNEMONIC).x);
            }
            return longest;
        });
        int trim = field.computeTrim(0, 0, 0, 0).width;
        Item label = item(instruction), input = item(field);
        GC gc = new GC(field);
        int editableMinimum;
        int fullCueWidth;
        int shortCueWidth;
        try
        {
            editableMinimum = trim + gc.getFontMetrics().getHeight();
            fullCueWidth = trim + gc.textExtent(FULL_CUE).x;
            shortCueWidth = trim + gc.textExtent(SHORT_CUE).x;
        }
        finally { gc.dispose(); }
        int minimum = Math.max(word, editableMinimum);
        int available = width == SWT.DEFAULT ? Math.max(label.width, input.width) : Math.max(width, minimum);
        int labelWidth = Math.min(available, label.width);
        int labelHeight = labelWidth == label.width ? label.height : instruction.computeSize(labelWidth, SWT.DEFAULT, true).y;
        // Text.computeTrim includes both native search affordances, independent of the
        // current text; only the placeholder changes, so selection and cancel are untouched.
        String cue = available >= fullCueWidth ? FULL_CUE : available >= shortCueWidth ? SHORT_CUE : ""; //$NON-NLS-1$
        Rows rows = new Rows(available);
        rows.add(List.of(new Item(instruction, labelWidth, labelHeight)));
        rows.add(List.of(input.atWidth(available)));
        return rows.plan(cue);
    }

    private static int measure(Control control, ToIntFunction<GC> operation)
    {
        GC gc = new GC(control);
        try { return operation.applyAsInt(gc); }
        finally { gc.dispose(); }
    }

    private static Item item(Control control)
    {
        Point size = control.computeSize(SWT.DEFAULT, SWT.DEFAULT, true);
        return new Item(control, size.x, size.y);
    }

    private int rowWidth(List<Item> items)
    {
        return items.stream().mapToInt(Item::width).sum() + Math.max(0, items.size() - 1) * gap.x;
    }

    private record Item(Control control, int width, int height)
    {
        Item atWidth(int width) { return new Item(control, width, height); }
    }

    private record Placement(Control control, Rectangle bounds) { }

    private record Plan(int width, int height, List<Placement> placements, String cue) { }

    private final class Rows
    {
        final int width;
        final List<Placement> slots = new ArrayList<>();
        int height;

        Rows(int width) { this.width = width; }

        void add(List<Item> row)
        {
            int rowHeight = row.stream().mapToInt(Item::height).max().orElse(0);
            if (!slots.isEmpty()) { height += gap.y; }
            int x = 0;
            for (Item item : row)
            {
                slots.add(new Placement(item.control, new Rectangle(x, height + (rowHeight - item.height) / 2,
                    item.width, item.height)));
                x += item.width + gap.x;
            }
            height += rowHeight;
        }

        void pair(Item name, Item choice, int minimum)
        {
            int remaining = width - name.width - gap.x;
            if (remaining < minimum)
            {
                add(List.of(name));
                add(List.of(choice.atWidth(Math.min(width, choice.width))));
            }
            else { add(List.of(name, choice.atWidth(Math.min(remaining, choice.width)))); }
        }

        Plan plan(String cue) { return new Plan(width, height, slots, cue); }
    }
}
