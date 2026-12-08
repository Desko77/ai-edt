/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.window.Window;

import ru.aiedt.mcp.oform.session.FormEditingSession.DataPath;
import ru.aiedt.mcp.oform.session.FormEditorCommands;
import ru.aiedt.mcp.oform.session.FormSnapshot.Page;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/** Keyboard-accessible controls shared by the editor's small validated dialogs. */
abstract class FormEditDialog extends TitleAreaDialog
{
    private final String heading;
    private final String message;

    FormEditDialog(Shell parent, String heading, String message)
    {
        super(parent);
        this.heading = heading;
        this.message = message;
    }

    @Override protected boolean isResizable() { return true; }

    @Override protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(heading);
    }

    @Override protected Control createDialogArea(Composite parent)
    {
        Composite area = (Composite)super.createDialogArea(parent);
        setTitle(heading);
        setMessage(message);
        Composite fields = new Composite(area, SWT.NONE);
        GridLayoutFactory.swtDefaults().numColumns(2).applyTo(fields);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(fields);
        createFields(fields);
        return area;
    }

    protected abstract void createFields(Composite fields);

    /** Reads and validates the input. Controls are disposed only after validation succeeds. */
    protected abstract void readFields();

    @Override protected void okPressed()
    {
        try { readFields(); }
        catch (NumberFormatException | ArithmeticException e)
        {
            setErrorMessage("Enter whole numbers with all edges within the integer range.");
            return;
        }
        catch (IllegalArgumentException e)
        {
            setErrorMessage(e.getMessage());
            return;
        }
        super.okPressed();
    }

    record NewElement(String kind, String page, String name, String caption, String data, int[] box) { }

    record NewAnchor(String target, String offset) { }

    static NewElement add(Shell shell, List<String> kinds, List<Page> pages, String activePage,
        String parent, List<DataPath> paths)
    {
        final class Add extends FormEditDialog
        {
            private Combo kind;
            private Combo page;
            private Text name;
            private Text caption;
            private Combo data;
            private Text[] numbers;
            private NewElement entry;

            Add() { super(shell, "Add element", "Destination: " + parent + ". Choose the page and enter the base box in form units."); }

            @Override protected void createFields(Composite fields)
            {
                kind = choice(fields, "&Kind:", kinds.toArray(String[]::new), 0);
                int initial = -1;
                String[] labels = new String[pages.size()];
                for (int i = 0; i < pages.size(); i++)
                {
                    Page candidate = pages.get(i);
                    if (Objects.equals(candidate.name, activePage)) { initial = i; }
                    String title = FormFigures.text(candidate.title, candidate.name);
                    labels[i] = title.equals(candidate.name) ? title : title + " (" + candidate.name + ")";
                }
                page = choice(fields, "&Page:", labels, initial);
                name = text(fields, "&Name:", "");
                caption = text(fields, "&Caption:", "");
                List<String> choices = new ArrayList<>();
                choices.add("(Unbound field)");
                paths.forEach(path -> choices.add(path.path));
                data = choice(fields, "&Data path:", choices.toArray(String[]::new), 0);
                numbers = geometry(fields, new String[] {"8", "8", "120", "24"});
                kind.addListener(SWT.Selection, e -> updateKind());
                updateKind();
            }

            private void updateKind()
            {
                boolean field = "Field".equals(kind.getText());
                caption.setEnabled(!field);
                data.setEnabled(field);
            }

            @Override protected void readFields()
            {
                int pageIndex = page.getSelectionIndex();
                if (pageIndex < 0) { throw new IllegalArgumentException("Choose a destination page."); }
                if (name.getText().isBlank()) { throw new IllegalArgumentException("Enter an element name."); }
                int[] box = FormEditorCommands.box(values(numbers));
                if (box[0] == box[2] || box[1] == box[3])
                {
                    throw new IllegalArgumentException("Width and height must be positive for a new element.");
                }
                int path = data.getSelectionIndex();
                entry = new NewElement(kind.getText(), pages.get(pageIndex).name, name.getText(), caption.getText(),
                    data.isEnabled() && path > 0 ? paths.get(path - 1).path : null, box);
            }
        }
        Add dialog = new Add();
        return dialog.open() == Window.OK ? dialog.entry : null;
    }

    static int[] box(Shell shell, String[] initial)
    {
        final class Geometry extends FormEditDialog
        {
            private Text[] numbers;
            private int[] result;

            Geometry() { super(shell, "Edit base geometry", "Enter parent-relative coordinates and dimensions in form units."); }
            @Override protected void createFields(Composite fields) { numbers = geometry(fields, initial); }
            @Override protected void readFields() { result = FormEditorCommands.box(values(numbers)); }
        }
        Geometry dialog = new Geometry();
        return dialog.open() == Window.OK ? dialog.result : null;
    }

    static NewAnchor anchor(Shell shell, String edge, String current, List<String> targets)
    {
        final class Anchor extends FormEditDialog
        {
            private Combo target;
            private Text offset;
            private NewAnchor result;

            Anchor() { super(shell, "Edit " + edge + " anchor", "Current: " + current + ". Choose a new binding explicitly."); }

            @Override protected void createFields(Composite fields)
            {
                target = choice(fields, "&Target:", targets.toArray(String[]::new), -1);
                offset = text(fields, "&Offset:", "0");
                target.addListener(SWT.Selection, e -> offset.setEnabled(!"none".equals(target.getText())));
            }

            @Override protected void readFields()
            {
                if (target.getSelectionIndex() < 0) { throw new IllegalArgumentException("Choose an anchor target."); }
                int value = "none".equals(target.getText()) ? 0 : Integer.parseInt(offset.getText().strip());
                result = new NewAnchor(target.getText(), Integer.toString(value));
            }
        }
        Anchor dialog = new Anchor();
        return dialog.open() == Window.OK ? dialog.result : null;
    }

    private static Text text(Composite fields, String name, String value)
    {
        new Label(fields, SWT.NONE).setText(name);
        Text text = new Text(fields, SWT.BORDER | SWT.SINGLE);
        text.setText(value);
        GridDataFactory.fillDefaults().grab(true, false).hint(260, SWT.DEFAULT).applyTo(text);
        return text;
    }

    static Combo choice(Composite fields, String name, String[] values, int initial)
    {
        new Label(fields, SWT.NONE).setText(name);
        Combo combo = new Combo(fields, SWT.READ_ONLY);
        combo.setItems(values);
        combo.select(initial);
        GridDataFactory.fillDefaults().grab(true, false).hint(260, SWT.DEFAULT).applyTo(combo);
        return combo;
    }

    static Text[] geometry(Composite fields, String[] values)
    {
        String[] names = {"&Left:", "&Top:", "&Width:", "&Height:"};
        Text[] controls = new Text[names.length];
        for (int i = 0; i < names.length; i++) { controls[i] = text(fields, names[i], values[i]); }
        return controls;
    }

    static String[] values(Text[] controls)
    {
        String[] values = new String[controls.length];
        for (int i = 0; i < controls.length; i++) { values[i] = controls[i].getText(); }
        return values;
    }
}
