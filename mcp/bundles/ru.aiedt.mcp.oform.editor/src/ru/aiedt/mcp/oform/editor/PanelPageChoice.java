/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;

import ru.aiedt.mcp.oform.session.FormSnapshot;

/**
 * The inspector's way to the pages of a panel the schematic has no room for: a read-only list
 * the keyboard drives. It is offered only for a selected panel with two or more known pages
 * and no strip or cell on the schematic, and takes no room the rest of the time.
 * <p>
 * A choice hands the editor the page's name and nothing else. The editor changes the view
 * state alone, as a tab would: nothing is written, there is no draft and no undo, it is not the
 * Root page selector, and no property edit opens. The list has no session to reach, and an
 * empty page is one of the pages like any other.
 * </p>
 */
final class PanelPageChoice
{
    private final Composite row;

    private final GridData place;

    private final Combo pages;

    private final List<String> names = new ArrayList<>();

    private final Consumer<String> chosen;

    PanelPageChoice(Composite parent, Consumer<String> chosen)
    {
        this.chosen = chosen;
        row = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(2).spacing(4, 0).applyTo(row);
        place = GridDataFactory.fillDefaults().grab(true, false).create();
        row.setLayoutData(place);
        Label label = new Label(row, SWT.NONE);
        label.setText("Panel page:"); //$NON-NLS-1$
        pages = new Combo(row, SWT.READ_ONLY);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(pages);
        pages.setToolTipText("The page of the selected panel to show: the schematic has no room to offer its " //$NON-NLS-1$
            + "pages. Nothing is written."); //$NON-NLS-1$
        pages.addListener(SWT.Selection, event -> {
            int at = pages.getSelectionIndex();
            if (at >= 0 && at < names.size()) { chosen.accept(names.get(at)); }
        });
        offer(List.of(), null);
    }

    /**
     * Offers the pages of a panel in their order with the shown one selected, or hides itself
     * when there are none.
     *
     * @param offered the pages, in their order
     * @param shown the page the view shows, or {@code null}
     */
    void offer(List<FormSnapshot.Page> offered, String shown)
    {
        names.clear();
        List<String> titles = new ArrayList<>();
        int current = -1;
        for (FormSnapshot.Page page : offered)
        {
            names.add(page.name);
            titles.add(FormFigures.text(page.title, page.name));
            if (Objects.equals(page.name, shown)) { current = names.size() - 1; }
        }
        pages.setItems(titles.toArray(new String[0]));
        if (current >= 0) { pages.select(current); } else { pages.deselectAll(); }
        boolean on = !offered.isEmpty();
        if (on != row.getVisible())
        {
            row.setVisible(on);
            place.exclude = !on;
            // the table above and the button below share the room out anew
            row.getParent().layout(true, false);
        }
    }

    /** The list itself, for focus and key travel. */
    Combo list()
    {
        return pages;
    }

    boolean shown()
    {
        return row.getVisible() && !place.exclude;
    }

    List<String> items()
    {
        return List.copyOf(names);
    }

    int selected()
    {
        return pages.getSelectionIndex();
    }

    int style()
    {
        return pages.getStyle();
    }

    org.eclipse.swt.graphics.Rectangle bounds()
    {
        return row.getBounds();
    }
}
