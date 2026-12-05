/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.Objects;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.IUndoManager;
import org.eclipse.jface.text.TextViewerUndoManager;
import org.eclipse.jface.text.presentation.IPresentationReconciler;
import org.eclipse.jface.text.source.CompositeRuler;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.jface.text.source.LineNumberRulerColumn;
import org.eclipse.jface.text.source.SourceViewer;
import org.eclipse.jface.text.source.SourceViewerConfiguration;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

/**
 * The module page of the ordinary form editor: the BSL the {@code Form.oform} carries in its
 * {@code module} entry, edited in memory next to the form page.
 *
 * <p>The page owns no writer. Its text is a JFace {@link Document} the editor fixes into the
 * shared {@link ru.aiedt.mcp.oform.session.FormEditingSession} on every real change, so the
 * container is written only by the editor's one guarded save. The document's own
 * {@link TextViewerUndoManager} is the page's undo and redo, driven from this widget's keys: text
 * history never enters or consumes the layout operation history of the form page.</p>
 *
 * <p>A text set from outside - the file changed, the draft was discarded, the session refused
 * the edit - replaces the document and drops its text history, as the document no longer
 * describes what the user typed. Line numbers come from a {@link LineNumberRulerColumn}; the
 * find bar searches the text case-insensitively and wraps once.</p>
 *
 * <p>The page carries the conflict's explicit discard as well: the notice that names it is shown
 * above both tabs, and the action appears here - only while the editor reports a conflict - so
 * the user who meets the conflict while editing the module does not have to find the form page's
 * toolbar. The action only calls back into the editor; the confirmation and the reconciliation
 * stay the editor's.</p>
 *
 * <p>The page is deliberately not an {@code ITextEditor}: EDT's own BSL source editor is built
 * around a workspace {@code IFile} input (its module page materializes such a file), which here
 * would mean a second writer for the same module. This page keeps the module where it lives. Its
 * colors come from {@link BslPresentation}, which paints the four lexical styles over this page's
 * own text and adds no second editor, no file and no step to the document's history.</p>
 */
final class FormModulePage
{
    /** The tab's label. The form and module tabs are the requested visible labels. */
    static final String TITLE = "Модуль"; //$NON-NLS-1$

    /** How many text edits the page's own undo keeps. */
    private static final int UNDO_LIMIT = 200;

    private final Composite control;

    private final SourceViewer viewer;

    private final Document document = new Document();

    private final TextViewerUndoManager undo = new TextViewerUndoManager(UNDO_LIMIT);

    private final Text query;

    private final Label found;

    private final Button undoButton;

    private final Button redoButton;

    private final Button discardButton;

    private final StyledText text;

    /** Called after a change the user made in this page, never after {@link #setText}. */
    private Runnable onEdit = () -> { };

    /** Called by the discard action while the editor reports a conflict. */
    private Runnable onDiscard = () -> { };

    /** Whether the document is being replaced from outside, so its changes are not user edits. */
    private boolean syncing;

    /** Whether the page is inside its own document-change notification. */
    private boolean notifying;

    /**
     * Builds the page's controls.
     *
     * @param parent the tab folder that shows it
     */
    FormModulePage(Composite parent)
    {
        control = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(control);

        Composite bar = new Composite(control, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(5).applyTo(bar);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(bar);
        undoButton = new Button(bar, SWT.PUSH);
        undoButton.setText("&Undo"); //$NON-NLS-1$
        undoButton.addListener(SWT.Selection, ignored -> reverse(ITextOperationTarget.UNDO));
        redoButton = new Button(bar, SWT.PUSH);
        redoButton.setText("&Redo"); //$NON-NLS-1$
        redoButton.addListener(SWT.Selection, ignored -> reverse(ITextOperationTarget.REDO));
        query = new Text(bar, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        query.setMessage("Find in module"); //$NON-NLS-1$
        GridDataFactory.fillDefaults().grab(true, false).applyTo(query);
        query.addListener(SWT.DefaultSelection, ignored -> findNext());
        Button find = new Button(bar, SWT.PUSH);
        find.setText("Find &next"); //$NON-NLS-1$
        find.addListener(SWT.Selection, ignored -> findNext());
        found = new Label(bar, SWT.NONE);
        found.setText(""); //$NON-NLS-1$
        GridDataFactory.fillDefaults().hint(120, SWT.DEFAULT).applyTo(found);

        // The conflict's discard, hidden while there is no conflict: the notice above the tabs
        // names it, so it has to be reachable from this page too. It only asks the editor; the
        // confirmation and the reconciliation are the editor's own. GridLayout keeps a row for a
        // hidden child - only GridData.exclude removes it - so the excluded flag is the reason
        // the control costs no space until a conflict shows it.
        discardButton = new Button(control, SWT.PUSH);
        discardButton.setText("Discard my changes"); //$NON-NLS-1$
        GridData excluded = new GridData();
        excluded.exclude = true;
        discardButton.setLayoutData(excluded);
        discardButton.addListener(SWT.Selection, ignored -> {
            if (discardButton.getEnabled()) { onDiscard.run(); }
        });
        discardButton.setVisible(false);
        discardButton.setEnabled(false);

        CompositeRuler ruler = new CompositeRuler();
        ruler.addDecorator(0, new LineNumberRulerColumn());
        viewer = new SourceViewer(control, ruler, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        viewer.configure(new SourceViewerConfiguration()
        {
            @Override
            public IUndoManager getUndoManager(ISourceViewer sourceViewer)
            {
                return undo;
            }

            @Override
            public IPresentationReconciler getPresentationReconciler(ISourceViewer sourceViewer)
            {
                // Presentation only: the four styles are painted over the text the page already
                // holds. The document, its history and the session's draft are not touched.
                return BslPresentation.reconciler(sourceViewer);
            }
        });
        text = viewer.getTextWidget();
        GridDataFactory.fillDefaults().grab(true, true).applyTo(viewer.getControl());
        viewer.setDocument(document);
        document.addDocumentListener(new IDocumentListener()
        {
            @Override
            public void documentAboutToBeChanged(DocumentEvent event)
            {
                // nothing to do before a change lands
            }

            @Override
            public void documentChanged(DocumentEvent event)
            {
                updateReversalButtons();
                if (!syncing)
                {
                    notifying = true;
                    try
                    {
                        onEdit.run();
                    }
                    finally
                    {
                        notifying = false;
                    }
                }
            }
        });
        text.addKeyListener(new KeyAdapter()
        {
            @Override
            public void keyPressed(KeyEvent event)
            {
                localReversal(event);
            }
        });
        updateReversalButtons();
    }

    /** @return the control the tab shows */
    Composite control()
    {
        return control;
    }

    /** @return the page's text */
    String getText()
    {
        return document.get();
    }

    /** @return the page's document, whose own history is the page's undo and redo */
    Document document()
    {
        return document;
    }

    /**
     * Shows a text. A text the page already shows is left alone, so a refresh after the page's
     * own edit neither moves the caret nor drops the text history. Any other text - the file's,
     * the session's after a discard or a refusal - replaces the document and drops the history
     * that described the replaced text.
     *
     * <p>A refusal reaches this from inside the document listener: the editor fixes the session's
     * kept draft back into the page while the page is still notifying it of the typed change.
     * Replacing the document there would nest one change inside another and leaves the text
     * history with a command it cannot undo - the next Ctrl+Z then opens an error dialog instead.
     * The replacement is therefore scheduled for the next event-loop turn when it arrives from
     * inside the notification; the text, the session draft and the history agree once it lands,
     * and no other caller sees a delay.</p>
     *
     * @param value the text to show; {@code null} shows the empty document
     */
    void setText(String value)
    {
        String next = value == null ? "" : value; //$NON-NLS-1$
        if (Objects.equals(next, document.get()))
        {
            return;
        }
        if (notifying)
        {
            Display display = text.getDisplay();
            if (display != null && !display.isDisposed())
            {
                // The page still shows the text the refused edit produced. If anything else has
                // replaced it by the time the turn comes - a discard, a refresh - that text is
                // the newer truth and this stale draft is dropped instead of written back.
                String typed = document.get();
                display.asyncExec(() -> {
                    if (typed.equals(document.get()))
                    {
                        setTextNow(next);
                    }
                });
                return;
            }
        }
        setTextNow(next);
    }

    /** Replaces the document and drops the history that described the replaced text. */
    private void setTextNow(String next)
    {
        if (text.isDisposed() || Objects.equals(next, document.get()))
        {
            return;
        }
        syncing = true;
        try
        {
            int caret = text.getCaretOffset();
            document.set(next);
            undo.reset();
            text.setCaretOffset(Math.min(caret, next.length()));
        }
        finally
        {
            syncing = false;
        }
        updateReversalButtons();
    }

    /**
     * Makes the text changeable or not. A read-only page still scrolls, selects, copies and
     * searches; it does not change or undo.
     *
     * @param editable whether the user can change the text
     */
    void setEditable(boolean editable)
    {
        if (text.isDisposed())
        {
            return;
        }
        viewer.setEditable(editable);
        updateReversalButtons();
    }

    /** @return whether this page's controls are gone */
    boolean isDisposed()
    {
        return control.isDisposed();
    }

    /** Puts the keyboard focus into the text, so the page is editable from the keyboard at once. */
    void focus()
    {
        if (!text.isDisposed())
        {
            text.setFocus();
        }
    }

    /**
     * Subscribes the receiver of the page's own edits.
     *
     * @param receiver the receiver, or {@code null} for none
     */
    void onEdit(Runnable receiver)
    {
        onEdit = receiver == null ? () -> { } : receiver;
    }

    /**
     * Subscribes the receiver of the discard action: the editor's own discard, so the
     * confirmation and the reconciliation are not repeated here.
     *
     * @param receiver the receiver, or {@code null} for none
     */
    void onDiscard(Runnable receiver)
    {
        onDiscard = receiver == null ? () -> { } : receiver;
    }

    /**
     * Shows or hides the explicit discard. The editor passes its conflict flag, so the action is
     * reachable exactly while the notice that names it is true; without a conflict it takes no
     * space and cannot be clicked. The layout is refreshed because the text below gains a row.
     *
     * @param discarding whether the editor holds a conflict to discard
     */
    void setDiscardable(boolean discarding)
    {
        if (discardButton.isDisposed())
        {
            return;
        }
        discardButton.setEnabled(discarding);
        // GridLayout reserves a row for an invisible child; GridData.exclude is what removes it,
        // so the flag travels with the visibility and is set before the layout runs.
        ((GridData)discardButton.getLayoutData()).exclude = !discarding;
        if (discardButton.getVisible() != discarding)
        {
            discardButton.setVisible(discarding);
            control.layout(true, true);
        }
    }

    /**
     * Undo and redo of the text on this widget's keys. The form page's history is the workbench
     * operation history and is never asked from here, so a text undo does not pop a layout
     * operation and a layout undo does not pop a text edit.
     */
    private void localReversal(KeyEvent event)
    {
        if (!text.getEditable() || (event.stateMask & SWT.MOD1) == 0)
        {
            return;
        }
        if (event.keyCode == 'z' || event.keyCode == 'Z')
        {
            reverse(ITextOperationTarget.UNDO);
            event.doit = false;
        }
        else if (event.keyCode == 'y' || event.keyCode == 'Y')
        {
            reverse(ITextOperationTarget.REDO);
            event.doit = false;
        }
    }

    /**
     * One undo or redo of this page's own text history, the operation its buttons and keys run.
     *
     * @param operation {@link ITextOperationTarget#UNDO} or
     *        {@link ITextOperationTarget#REDO}
     */
    private void reverse(int operation)
    {
        if (text.getEditable() && viewer.canDoOperation(operation))
        {
            viewer.doOperation(operation);
        }
        updateReversalButtons();
    }

    /** Enables the buttons of the text history that has something to undo or redo. */
    private void updateReversalButtons()
    {
        if (undoButton != null && !undoButton.isDisposed())
        {
            undoButton.setEnabled(text.getEditable() && viewer.canDoOperation(ITextOperationTarget.UNDO));
        }
        if (redoButton != null && !redoButton.isDisposed())
        {
            redoButton.setEnabled(text.getEditable() && viewer.canDoOperation(ITextOperationTarget.REDO));
        }
    }

    /** Searches the page's text case-insensitively from the selection, once around the end. */
    private void findNext()
    {
        if (found.isDisposed())
        {
            return;
        }
        String needle = query.getText();
        if (needle.isEmpty())
        {
            found.setText(""); //$NON-NLS-1$
            return;
        }
        String haystack = document.get();
        int start = text.getSelectionRange().x + text.getSelectionRange().y;
        int at = indexOf(haystack, needle, start);
        if (at < 0 && start > 0)
        {
            at = indexOf(haystack, needle, 0);
        }
        if (at < 0)
        {
            found.setText("Not found"); //$NON-NLS-1$
            return;
        }
        text.setSelectionRange(at, needle.length());
        text.showSelection();
        found.setText("Line " + (text.getLineAtOffset(at) + 1)); //$NON-NLS-1$
    }

    /**
     * The first case-insensitive occurrence of {@code needle} at or after {@code from}.
     *
     * @param haystack the text to search
     * @param needle the text to find
     * @param from the first index to try
     * @return the index, or {@code -1} when there is none
     */
    private static int indexOf(String haystack, String needle, int from)
    {
        int last = haystack.length() - needle.length();
        for (int index = Math.max(0, from); index <= last; index++)
        {
            if (haystack.regionMatches(true, index, needle, 0, needle.length()))
            {
                return index;
            }
        }
        return -1;
    }
}
