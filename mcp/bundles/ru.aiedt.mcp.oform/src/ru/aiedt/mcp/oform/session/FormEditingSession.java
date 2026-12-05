/**
 * AI-EDT Ordinary Forms
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform.session;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.commands.operations.IOperationHistory;
import org.eclipse.core.commands.operations.IUndoContext;
import org.eclipse.core.commands.operations.IUndoableOperation;
import org.eclipse.core.commands.operations.ObjectUndoContext;
import org.eclipse.core.commands.operations.OperationHistoryFactory;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;

import ru.aiedt.mcp.oform.BraceTree;
import ru.aiedt.mcp.oform.BraceTree.ListNode;
import ru.aiedt.mcp.oform.ConfigurationNames;
import ru.aiedt.mcp.oform.LayoutOperations;
import ru.aiedt.mcp.oform.LayoutOperations.Applied;
import ru.aiedt.mcp.oform.LayoutOperations.Target;
import ru.aiedt.mcp.oform.OrdinaryFormFile;
import ru.aiedt.mcp.oform.OrdinaryFormLocator;
import ru.aiedt.mcp.oform.OrdinaryFormModule;
import ru.aiedt.mcp.oform.OwnerModel;
import ru.aiedt.mcp.oform.OwnerModelReader;
import ru.aiedt.mcp.oform.Pacing;
import ru.aiedt.mcp.oform.V8Container;
import ru.aiedt.mcp.oform.layout.ElementKinds;
import ru.aiedt.mcp.oform.layout.FormEvents;
import ru.aiedt.mcp.oform.layout.FormLayout;
import ru.aiedt.mcp.oform.layout.LayoutEditor;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.layout.LayoutReader;
import ru.aiedt.mcp.oform.layout.TypePattern;
import ru.aiedt.mcp.oform.ops.DataPaths;
import ru.aiedt.mcp.oform.ops.OperationSpec;
import ru.aiedt.mcp.oform.ops.OperationsCatalog;

/**
 * One editing session over one {@code Form.oform}, shared by every editor that has the file
 * open ({@link OpenFormSessions} hands it out and counts the editors).
 *
 * <p>The session keeps a <b>baseline</b> - the file's bytes as they were read, with the two
 * texts - and a <b>current</b> state: the layout text and the module text it holds, each
 * {@code null} while no edit has moved it off the baseline. Every state change - an edit, a
 * save, a reconciliation - runs under the file's lock of the registry and over a fresh copy of
 * the tree, so a refusal or a throw leaves the current state exactly as it was, and a save
 * never lands over bytes the session has not seen: the file is compared with the baseline in
 * full first, and what a write left - its bytes, its modification stamp - becomes the next
 * baseline inside the same lock.</p>
 *
 * <p>An edit is the operation's own handler out of {@link OperationsCatalog}, the same one the
 * MCP tool calls - the session only builds the target from its current texts, so the stubs of
 * earlier edits are in the module the next handler reads. A layout version outside the measured
 * set, or a container that will not read, puts the session into read-only: edits and saves are
 * refused until a reconciliation finds a readable container again.</p>
 *
 * <p>A file whose layout text, or whose module text the session itself holds changed, changed
 * outside does not drop the draft: an edit, a gesture, a save and an undo refuse with
 * {@link Reconciliation#CONFLICT} and keep the texts and the history. Only {@link #reconcile()},
 * the explicit discard, drops them and takes the external form. {@link #hasConflict()} answers
 * whether a refresh would meet such a conflict, and changes nothing.</p>
 *
 * <p>Each edit that changes a text is one record of the workspace operation history, on this
 * session's own undo context. Undo and redo run under the same lock and put back only the
 * entries that record touched, including restoring the absence of a module. The history is
 * disposed when the last editor closes, when the layout is reread, and when a foreign module
 * write meets a record that touched the module.</p>
 *
 * <p>A workspace move of the container rebinds this same session to the new file before any
 * notice runs. The identifier, the history, the texts and the editor count stay; the file,
 * the module, the FQN and the delivery owner are recomputed. A removal that is not a move
 * marks the session removed. Later edits, previews, saves and reversals then answer with
 * {@link #REMOVED} and do not write.</p>
 */
public final class FormEditingSession
{
    /** How many operations one session's undo history keeps. */
    public static final int HISTORY_LIMIT = 100;

    /** The line shown when a foreign module write drops a history that touched the module. */
    static final String HISTORY_CLEARED = "история отмены очищена: модуль изменен вне редактора"; //$NON-NLS-1$

    /** The line a conflict refusal shows: the draft is kept until the user discards it. */
    static final String KEPT = "the unsaved changes are kept until an explicit reconciliation discards them"; //$NON-NLS-1$

    /**
     * The refusal when the container was removed and the session is not bound to a file.
     * Reconciliation reports the same literal as its outcome and does not mark the session read-only.
     */
    public static final String REMOVED = "the form was removed; the session is not bound to a file"; //$NON-NLS-1$

    /** The save stopped before its commit point, the container write; a write already started completes. */
    public static final String CANCELLED = "cancelled"; //$NON-NLS-1$

    /** The standard attribute names a data path can name under the form's main attribute. */
    private static final List<String> STANDARD_ATTRIBUTE_NAMES = List.of("Код", "Наименование", "Родитель", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "Владелец", "Номер", "Дата", "Выполнена", "НомерОтправленного", "НомерПринятого", "ТипЗначения", "Период"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    /** The kinds {@code add_element} refuses a data path for. */
    private static final Set<String> KINDS_WITHOUT_DATA = Set.of("TableField", "FieldHtml", "TextDocumentField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "Chart"); //$NON-NLS-1$

    private final String id;

    /** This session's undo context. The history keeps {@link #HISTORY_LIMIT} records of it. */
    private final IUndoContext undoContext;

    /** Every editor of the file that must hear about a state change; copied on write. */
    private final CopyOnWriteArrayList<ChangeListener> changeListeners = new CopyOnWriteArrayList<>();

    /** The reconciliation an undo or redo in progress reached; {@code null} when the baseline held. */
    private Reconciliation reconciledDuringStep;

    /** The container. A retarget writes it after the module, the FQN and the owner kind. */
    private volatile IFile file;

    /** The module at {@link #file}. A retarget writes it before {@link #file}. */
    private volatile OrdinaryFormModule module;

    /** The form's FQN. A retarget writes it before {@link #file}. */
    private volatile String fqn;

    /** The owner's kind: the first segment of a four-part FQN, otherwise {@code null}. */
    private volatile String ownerKind;

    /** Whether the container left the workspace and was not moved. */
    private volatile boolean removed;

    /** A test point between choosing the save's file and taking its workspace rule. */
    private static volatile SaveBarrier saveBarrier;

    /** The file's bytes as the session last saw them written. */
    private byte[] baseBytes;

    /** The modification stamp that went with those bytes. */
    private long baseStamp;

    private String baseForm;

    private String baseModule;

    /** The session's layout text, or {@code null} while no edit moved it off the baseline. */
    private String formText;

    /** Replaced under the file's session lock whenever the draft layout's identity changes. */
    private Object layoutRevision = new Object();

    /** The held module text; {@code null} also represents an absent entry when held. */
    private String moduleText;

    /** Whether moduleText overrides the baseline, including with an absent entry. */
    private boolean moduleHeld;

    private boolean readOnly;

    private String problem;

    FormEditingSession(IFile file)
    {
        this.id = UUID.randomUUID().toString();
        this.undoContext = new ObjectUndoContext(this);
        OperationHistoryFactory.getOperationHistory().setLimit(undoContext, HISTORY_LIMIT);
        bindAddress(file);
        try
        {
            this.baseBytes = readBytes();
            OrdinaryFormFile read = OrdinaryFormFile.of(null, V8Container.read(baseBytes), baseBytes);
            this.baseForm = read.formText();
            this.baseModule = read.moduleText();
            this.baseStamp = file.getModificationStamp();
            if (baseForm == null)
            {
                refuse("the container of " + file.getProjectRelativePath() + " holds no layout entry."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if (!versionMeasured(baseForm))
            {
                refuse("the layout version " + OrdinaryFormFile.formVersionOf(baseForm) //$NON-NLS-1$
                    + " is outside the measured set 25, 26, 27."); //$NON-NLS-1$
            }
        }
        catch (IOException | IllegalArgumentException e)
        {
            this.baseBytes = new byte[0];
            refuse(e.getMessage());
        }
    }

    /** @return the session's identifier, which a write path takes as its initiator */
    public String id()
    {
        return id;
    }

    /**
     * Subscribes one editor to this session's state changes: a successful edit, gesture, undo,
     * redo, save or state-changing reconciliation reaches every editor of the file, so a second
     * view is never left with the snapshot or the dirty flag it had before the first one edited.
     * A receiver must schedule its UI work itself; this call may run on any thread.
     *
     * @param listener the receiver, ignored when {@code null}
     */
    public void addChangeListener(ChangeListener listener)
    {
        if (listener != null)
        {
            changeListeners.addIfAbsent(listener);
        }
    }

    /**
     * Unsubscribes a disposed editor.
     *
     * @param listener the receiver, ignored when {@code null}
     */
    public void removeChangeListener(ChangeListener listener)
    {
        if (listener != null)
        {
            changeListeners.remove(listener);
        }
    }

    /** Tells every editor about a state change; one failing receiver does not stop the others. */
    private void notifyChanged()
    {
        for (ChangeListener listener : changeListeners)
        {
            try
            {
                listener.sessionChanged(this);
            }
            catch (RuntimeException e)
            {
                ru.aiedt.mcp.server.Activator.logError("Ordinary form session notice failed", e); //$NON-NLS-1$
            }
        }
    }

    /** @return the container the session edits */
    public IFile file()
    {
        return file;
    }

    /** @return the form's FQN, or {@code null} when its path is not a form's */
    public String fqn()
    {
        return fqn;
    }

    /** @return whether the session is read-only: no edit and no save while it is */
    public boolean readOnly()
    {
        return readOnly;
    }

    /** @return why the session is read-only, or {@code null} when it is not */
    public String problem()
    {
        return problem;
    }

    /** @return whether the session's texts differ from the baseline */
    public boolean isDirty()
    {
        return formChanged() || moduleChanged();
    }

    /** @return whether the session's layout text differs from the baseline */
    public boolean formChanged()
    {
        return formText != null && !formText.equals(baseForm);
    }

    /** @return whether the session's module text differs from the baseline */
    public boolean moduleChanged()
    {
        return moduleHeld && !Objects.equals(moduleText, baseModule);
    }

    /**
     * The session's module text - what a module page shows. A text the session holds is that
     * text; otherwise the baseline's is. An absent module entry is {@code null}, which is not the
     * same as the present but empty entry {@code ""}.
     *
     * @return the module text, or {@code null} when the container holds no module entry
     */
    public String moduleText()
    {
        return currentModuleText();
    }

    /**
     * The session's layout text, the baseline's while no edit moved it. A view that shows the
     * module needs it to tell a module-only change from one that also moved the layout.
     *
     * @return the layout text
     */
    public String layoutText()
    {
        return currentFormText();
    }

    // ---- the edit --------------------------------------------------------------------------

    /**
     * Applies a layout operation to the session. The handler is the operation's own, from
     * {@link OperationsCatalog}; it runs over a fresh copy of the current tree, so a refusal or a
     * throw leaves the session exactly as it was. A file the session has not seen - a write that
     * landed with no event processed yet - is not edited over: the session reconciles itself and
     * answers with what that found.
     *
     * A container that was removed answers with {@link #REMOVED}. A container that moved is edited
     * on the file the session is bound to now.
     *
     * @param operation the operation's name, one of the writing layout operations
     * @param params the operation's arguments, as the tool takes them
     * @return what the edit did
     */
    public Edit edit(String operation, Map<String, String> params)
    {
        return edit(operation, params, null);
    }

    Edit editFromSnapshot(FormSnapshot shown, String operation, Map<String, String> params)
    {
        if (shown == null || shown.revision == null)
        {
            return Edit.refused("Refresh the editor before editing this form."); //$NON-NLS-1$
        }
        return edit(operation, params, shown.revision);
    }

    private Edit edit(String operation, Map<String, String> params, Object expectedRevision)
    {
        OperationSpec spec = OperationsCatalog.find(operation);
        if (spec == null || spec.kind != OperationSpec.Kind.LAYOUT)
        {
            return Edit.refused(operation + " is not a layout operation of ordinary_forms."); //$NON-NLS-1$
        }
        Edit result = underBinding(() -> Edit.refused(REMOVED), () -> editLocked(spec, params, expectedRevision));
        if (result.done)
        {
            notifyChanged();
        }
        return result;
    }

    /** The edit, with the registry lock of the session's current file already held. */
    private Edit editLocked(OperationSpec spec, Map<String, String> params, Object expectedRevision)
    {
        if (readOnly)
        {
            return Edit.refused(problem);
        }
        if (!baselineHolds())
        {
            if (conflictsLocked())
            {
                return new Edit(false, "the form changed outside the editor: " + KEPT + ".", null, null, //$NON-NLS-1$
                    Reconciliation.CONFLICT);
            }
            Reconciliation reconciliation = reconcileLocked();
            String what = reconciliation.message != null ? reconciliation.message : reconciliation.outcome;
            return new Edit(false, "the form changed outside the editor: " + what, null, null, //$NON-NLS-1$
                reconciliation.outcome);
        }
        if (expectedRevision != null && expectedRevision != layoutRevision)
        {
            return Edit.refused("The form layout changed while this edit was open. Reopen the edit and try again."); //$NON-NLS-1$
        }
        Applied applied;
        try
        {
            applied = LayoutOperations.applyTo(spec, target(), params);
        }
        catch (IOException e)
        {
            return Edit.refused(e.getMessage());
        }
        catch (RuntimeException e)
        {
            return Edit.refused(e.getMessage());
        }
        if (applied.refusedVersion != null || !applied.done)
        {
            return new Edit(false, applied.message, applied.refusedVersion, null, null);
        }
        String beforeForm = currentFormText();
        String beforeModule = currentModuleText();
        Pacing.pauseAt(Pacing.BEFORE_EDIT_FIXATION);
        holdForm(applied.layoutText);
        if (applied.moduleText != null)
        {
            holdModule(applied.moduleText);
        }
        record(beforeForm, beforeModule);
        return new Edit(true, applied.message, null, applied.elementId, null);
    }

    // ---- the module edit --------------------------------------------------------------------

    /**
     * Holds the module text a module page typed, without a layout operation and without an
     * operation-history record: the page's own text history is its undo, and the workspace
     * history stays the layout's. The draft is fixed into the session - the tab switch, the
     * page's view and the save all read it from there - and no file is touched until a save.
     *
     * <p>An empty text is the absence of the entry while the file holds no module, and the
     * present but empty entry while it does, so opening a module-less form and typing nothing
     * creates nothing, and emptying the last text of an absent module goes back to absence. A
     * text equal to the current one is not a change and answers a refusal with no message.</p>
     *
     * <p>A file whose layout text, or whose module text the session itself holds changed, changed
     * outside is not edited over: a module draft the file contradicts is kept and the edit
     * refuses with {@link Reconciliation#CONFLICT}; any other outside change is reconciled first
     * and the edit answers what that found, so an external version is never replaced silently.
     * A container that was removed answers with {@link #REMOVED}; a read-only session refuses
     * with its {@link #problem()}.</p>
     *
     * @param text the module text the page holds; {@code null} is the absence of the entry
     * @return what the edit did
     */
    public Edit editModule(String text)
    {
        Edit result = underBinding(() -> Edit.refused(REMOVED), () -> editModuleLocked(text));
        if (result.done)
        {
            notifyChanged();
        }
        return result;
    }

    /** The module edit, with the registry lock of the session's current file already held. */
    private Edit editModuleLocked(String text)
    {
        if (readOnly)
        {
            return Edit.refused(problem);
        }
        String held = absentIsNoEntry(text);
        if (!baselineHolds())
        {
            if (conflictsLocked())
            {
                return new Edit(false, "the module changed outside the editor: " + KEPT + ".", null, null, //$NON-NLS-1$ //$NON-NLS-2$
                    Reconciliation.CONFLICT);
            }
            Reconciliation reconciliation = reconcileLocked();
            String what = reconciliation.message != null ? reconciliation.message : reconciliation.outcome;
            return new Edit(false, "the form changed outside the editor: " + what, null, null, //$NON-NLS-1$
                reconciliation.outcome);
        }
        if (Objects.equals(held, currentModuleText()))
        {
            return new Edit(false, null, null, null, null);
        }
        Pacing.pauseAt(Pacing.BEFORE_EDIT_FIXATION);
        holdModule(held);
        return new Edit(true, null, null, null, null);
    }

    /**
     * The draft a module page's text stands for. An empty text is the absence of the entry while
     * the file holds no module, and the present but empty entry while it does; anything else is
     * itself. An absent entry stays absent instead of becoming an empty one.
     *
     * @param text the page's text
     * @return the text to hold: {@code null} for the absence of the entry
     */
    private String absentIsNoEntry(String text)
    {
        return text != null && text.isEmpty() && baseModule == null ? null : text;
    }

    /**
     * Undoes the newest record of this session. Nothing moves when the session is read-only or
     * the history has no record to undo. A file the session has not seen is reconciled under the
     * same lock before the record is applied, and the record is not applied when the current
     * text is no longer the one it left.
     *
     * @return whether the record was undone, and the reconciliation when one ran
     */
    public Reversal undo()
    {
        return step(true);
    }

    /**
     * Redoes the newest undone record of this session. Nothing moves when the session is
     * read-only or the history has no record to redo.
     *
     * @return whether the record was redone, and the reconciliation when one ran
     */
    public Reversal redo()
    {
        return step(false);
    }

    /**
     * Applies several layout operations as one change: one baseline check, one fixation and one
     * history record. Each step reads the layout and the module the earlier steps of this gesture
     * produced; the session's texts move only after every step has landed. A refusal or a throw
     * of any step leaves the session exactly as it was, and no record is kept.
     *
     * A container that was removed answers with {@link #REMOVED}. A container that moved is changed
     * on the file the session is bound to now.
     *
     * @param steps the operations, in order; each is one {@link OperationsCatalog} layout operation
     * @return what the last step did, when every step was fixed
     */
    public Edit gesture(List<Step> steps)
    {
        if (steps == null || steps.isEmpty())
        {
            return Edit.refused("a gesture names no operation."); //$NON-NLS-1$
        }
        Edit result = underBinding(() -> Edit.refused(REMOVED), () -> gestureLocked(steps));
        if (result.done)
        {
            notifyChanged();
        }
        return result;
    }

    /** The gesture, with the registry lock of the session's current file already held. */
    private Edit gestureLocked(List<Step> steps)
    {
        if (readOnly)
        {
            return Edit.refused(problem);
        }
        if (!baselineHolds())
        {
            if (conflictsLocked())
            {
                return new Edit(false, "the form changed outside the editor: " + KEPT + ".", null, null, //$NON-NLS-1$
                    Reconciliation.CONFLICT);
            }
            Reconciliation reconciliation = reconcileLocked();
            String what = reconciliation.message != null ? reconciliation.message : reconciliation.outcome;
            return new Edit(false, "the form changed outside the editor: " + what, null, null, //$NON-NLS-1$
                reconciliation.outcome);
        }
        String beforeForm = currentFormText();
        String beforeModule = currentModuleText();
        Applied last = null;
        String formKept = beforeForm;
        String moduleKept = beforeModule;
        boolean moduleWritten = false;
        for (Step step : steps)
        {
            OperationSpec spec = OperationsCatalog.find(step.operation);
            if (spec == null || spec.kind != OperationSpec.Kind.LAYOUT)
            {
                return Edit.refused(step.operation + " is not a layout operation of ordinary_forms."); //$NON-NLS-1$
            }
            Applied applied;
            try
            {
                applied = LayoutOperations.applyTo(spec, targetOver(formKept, moduleKept), step.params);
            }
            catch (IOException | RuntimeException e)
            {
                return Edit.refused(e.getMessage());
            }
            if (applied.refusedVersion != null || !applied.done)
            {
                return new Edit(false, applied.message, applied.refusedVersion, null, null);
            }
            last = applied;
            formKept = applied.layoutText;
            if (applied.moduleText != null)
            {
                moduleKept = applied.moduleText;
                moduleWritten = true;
            }
        }
        if (last == null)
        {
            return Edit.refused("a gesture names no operation."); //$NON-NLS-1$
        }
        Pacing.pauseAt(Pacing.BEFORE_EDIT_FIXATION);
        holdForm(last.layoutText);
        if (moduleWritten)
        {
            holdModule(moduleKept);
        }
        record(beforeForm, beforeModule);
        return new Edit(true, last.message, null, last.elementId, null);
    }

    /** @return this session's undo context */
    public IUndoContext undoContext()
    {
        return undoContext;
    }

    /** @return whether this session has a record to undo */
    boolean canUndo()
    {
        return history().canUndo(undoContext);
    }

    /** @return whether this session has a record to redo */
    boolean canRedo()
    {
        return history().canRedo(undoContext);
    }

    /**
     * The records waiting to be undone, oldest first.
     *
     * @return the records
     */
    LayoutChangeOperation[] undoRecords()
    {
        return records(history().getUndoHistory(undoContext));
    }

    /**
     * The records waiting to be redone, oldest first.
     *
     * @return the records
     */
    LayoutChangeOperation[] redoRecords()
    {
        return records(history().getRedoHistory(undoContext));
    }

    /** The history's records of this context, when every one of them is a layout change. */
    private static LayoutChangeOperation[] records(IUndoableOperation[] operations)
    {
        LayoutChangeOperation[] records = new LayoutChangeOperation[operations.length];
        for (int index = 0; index < operations.length; index++)
        {
            if (!(operations[index] instanceof LayoutChangeOperation record))
            {
                throw new IllegalStateException(operations[index].getClass().getName());
            }
            records[index] = record;
        }
        return records;
    }

    /**
     * Undo or redo under the registry lock, through the operation history. A removed container
     * answers with {@link #REMOVED} before the history is asked, so an empty history is not the
     * answer a removal gets.
     */
    private Reversal step(boolean undoing)
    {
        Reversal result = underBinding(() -> new Reversal(false, REMOVED, null), () -> stepLocked(undoing));
        if (result.done)
        {
            notifyChanged();
        }
        return result;
    }

    /** The undo or redo, with the registry lock of the session's current file already held. */
    private Reversal stepLocked(boolean undoing)
    {
        if (readOnly)
        {
            return new Reversal(false, problem, null);
        }
        IOperationHistory history = history();
        boolean available = undoing ? history.canUndo(undoContext) : history.canRedo(undoContext);
        if (!available)
        {
            return new Reversal(false, null, null);
        }
        reconciledDuringStep = null;
        IStatus status;
        try
        {
            status = undoing ? history.undo(undoContext, new NullProgressMonitor(), null)
                : history.redo(undoContext, new NullProgressMonitor(), null);
        }
        catch (ExecutionException e)
        {
            return new Reversal(false, e.getMessage(), null);
        }
        Reconciliation seen = reconciledDuringStep;
        String outcome = seen == null ? null : seen.outcome;
        if (status.isOK())
        {
            return new Reversal(true, seen == null ? null : seen.message, outcome);
        }
        String message = status.getMessage();
        if ((message == null || message.isEmpty()) && seen != null)
        {
            message = seen.message != null ? seen.message : seen.outcome;
        }
        return new Reversal(false, message, outcome);
    }

    /**
     * What a preview of an operation would do, without fixing anything: the operation runs over
     * a fresh copy of the current tree and the elements it would take away and those it would
     * change are named - the cascade of a removal, the panels a cascade clears.
     *
     * A container that was removed answers with {@link #REMOVED}. Nothing of the session is fixed.
     *
     * @param operation the operation's name
     * @param params the operation's arguments
     * @return the preview; nothing of the session moves
     */
    public Preview preview(String operation, Map<String, String> params)
    {
        OperationSpec spec = OperationsCatalog.find(operation);
        if (spec == null || spec.kind != OperationSpec.Kind.LAYOUT)
        {
            return Preview.refused(operation + " is not a layout operation of ordinary_forms.", null); //$NON-NLS-1$
        }
        return underBinding(() -> Preview.refused(REMOVED, null), () -> previewLocked(spec, params));
    }

    /** The preview, with the registry lock of the session's current file already held. */
    private Preview previewLocked(OperationSpec spec, Map<String, String> params)
    {
        if (readOnly)
        {
            return Preview.refused(problem, null);
        }
        if (!baselineHolds())
        {
            return Preview.refused("the form changed outside the editor; reconcile it first.", null); //$NON-NLS-1$
        }
        FormLayout before = currentLayout();
        Applied applied;
        try
        {
            applied = LayoutOperations.applyTo(spec, target(), params);
        }
        catch (IOException e)
        {
            return Preview.refused(e.getMessage(), null);
        }
        catch (RuntimeException e)
        {
            return Preview.refused(e.getMessage(), null);
        }
        if (applied.refusedVersion != null || !applied.done)
        {
            return Preview.refused(applied.message, applied.refusedVersion);
        }
        FormLayout after = LayoutReader.read(BraceTree.parse(applied.layoutText), ownerKind);
        return changedAgainst(before, after, applied.message);
    }

    /** Names the elements one tree holds that the other does not, and those both hold altered. */
    private static Preview changedAgainst(FormLayout before, FormLayout after, String message)
    {
        Map<String, String> signatures = new LinkedHashMap<>();
        for (FormLayout.Element element : after.allElements())
        {
            signatures.put(element.id, signature(element));
        }
        List<String> removed = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        for (FormLayout.Element element : before.allElements())
        {
            String name = element.name != null ? element.name : element.id;
            String signature = signatures.get(element.id);
            if (signature == null)
            {
                removed.add(name);
            }
            else if (!signature.equals(signature(element)))
            {
                changed.add(name);
            }
        }
        return new Preview(true, message, null, List.copyOf(removed), List.copyOf(changed));
    }

    /** Everything of an element the reading yields, as one comparable string. */
    private static String signature(FormLayout.Element element)
    {
        StringBuilder out = new StringBuilder(element.type);
        out.append('|').append(element.name).append('|').append(element.title).append('|').append(element.tooltip)
            .append('|').append(Arrays.toString(element.box)).append('|').append(element.page).append('|') //$NON-NLS-1$
            .append(element.data).append('|').append(element.valueType);
        for (FormLayout.Handler handler : element.handlers)
        {
            out.append("|h:").append(handler.procedure); //$NON-NLS-1$
        }
        for (FormLayout.Button button : element.buttons)
        {
            out.append("|b:").append(button.name).append(':').append(button.procedure); //$NON-NLS-1$
        }
        for (FormLayout.Page page : element.pages)
        {
            out.append("|p:").append(page.name); //$NON-NLS-1$
        }
        for (FormLayout.Column column : element.columns)
        {
            out.append("|c:").append(column.name).append(':').append(column.width).append(':').append(column.control); //$NON-NLS-1$
        }
        out.append("|d:").append(element.details); //$NON-NLS-1$
        for (FormLayout.Element child : element.children)
        {
            out.append("|[").append(signature(child)).append(']'); //$NON-NLS-1$
        }
        return out.toString();
    }

    // ---- the save --------------------------------------------------------------------------

    /**
     * Saves the session's texts into the container. The file is compared with the baseline in
     * full first - a save never lands over bytes the session has not seen - and what the write
     * left, its bytes and its modification stamp, becomes the next baseline inside the same
     * lock, so no reader can observe the file between the write and the baseline. A file whose
     * layout text, or whose module text the session holds changed, changed outside is refused
     * with {@link Reconciliation#CONFLICT} and the draft stays; {@link #reconcile()} is the
     * explicit discard. Nothing is
     * written and no owner is marked when the session is clean, and the write goes through
     * {@link OrdinaryFormModule#writeEntriesReturning} under the workspace's rule on the file,
     * the rule every other write path takes as well. The rule is chosen before the registry lock.
     * When the container moves after that choice, the save takes the rule of the file the session
     * is bound to now and writes only that file. A removal answers with {@link #REMOVED} and
     * writes nothing. The owner's mark runs after the registry lock is given back, on the module
     * the successful write used.
     *
     * @return what the save did
     */
    public Save save()
    {
        return save(null);
    }

    /**
     * Saves the session's texts into the container. A canceled {@code monitor} stops the save
     * before its commit point - the container write - and answers {@link #CANCELLED} without
     * touching the file; a write that already started completes and is reported written. The
     * editor runs this while the UI dispatches its events, so the save may wait for the
     * workspace's rule without the UI thread waiting for it.
     *
     * @param monitor the monitor whose cancellation stops the save before its commit point, or
     *        {@code null} to never cancel
     * @return what the save did
     */
    public Save save(IProgressMonitor monitor)
    {
        Save done = saveThrough(monitor);
        if (done.written)
        {
            notifyChanged();
        }
        return done;
    }

    /** The save, without the state-change notice. */
    private Save saveThrough(IProgressMonitor monitor)
    {
        while (true)
        {
            if (cancelled(monitor))
            {
                return new Save(false, null, CANCELLED);
            }
            if (removed)
            {
                return new Save(false, null, REMOVED);
            }
            if (readOnly)
            {
                return new Save(false, null, problem);
            }
            OrdinaryFormModule located = module;
            if (located == null)
            {
                return new Save(false, null, "the container does not lie at a form module's address."); //$NON-NLS-1$
            }
            IFile target = file;
            IWorkspace workspace = ResourcesPlugin.getWorkspace();
            IResourceRuleFactory rules = workspace.getRuleFactory();
            Save[] out = new Save[1];
            OrdinaryFormModule[] writing = new OrdinaryFormModule[1];
            boolean[] follow = new boolean[1];
            IWorkspaceRunnable work = ignored -> {
                OpenFormSessions.SessionLock lock = OpenFormSessions.lockOf(target);
                lock.lock();
                try
                {
                    if (cancelled(monitor))
                    {
                        out[0] = new Save(false, null, CANCELLED);
                        return;
                    }
                    if (removed)
                    {
                        out[0] = new Save(false, null, REMOVED);
                        return;
                    }
                    if (file != target || module != located)
                    {
                        follow[0] = true;
                        return;
                    }
                    writing[0] = module;
                    out[0] = saveLocked(monitor);
                }
                catch (IOException e)
                {
                    out[0] = new Save(false, null, e.getMessage());
                }
                finally
                {
                    lock.unlock();
                }
            };
            SaveBarrier barrier = saveBarrier;
            if (barrier != null)
            {
                barrier.beforeRun(target);
            }
            try
            {
                workspace.run(work, rules.modifyRule(target), IResource.NONE,
                    monitor == null ? new NullProgressMonitor() : monitor);
            }
            catch (CoreException e)
            {
                if (cancelled(monitor))
                {
                    return new Save(false, null, CANCELLED);
                }
                if (removed)
                {
                    return new Save(false, null, REMOVED);
                }
                if (file != target)
                {
                    continue;
                }
                return new Save(false, null, e.getMessage());
            }
            if (follow[0])
            {
                continue;
            }
            Save done = out[0];
            if (done == null)
            {
                if (cancelled(monitor))
                {
                    return new Save(false, null, CANCELLED);
                }
                if (removed)
                {
                    return new Save(false, null, REMOVED);
                }
                if (file != target)
                {
                    continue;
                }
                throw new IllegalStateException("the save did not finish"); //$NON-NLS-1$
            }
            if (done.written)
            {
                String delivery = writing[0].afterWrite(true);
                return new Save(true, delivery, done.reconciliation);
            }
            return done;
        }
    }

    private Save saveLocked(IProgressMonitor monitor) throws IOException
    {
        if (cancelled(monitor))
        {
            return new Save(false, null, CANCELLED);
        }
        if (!baselineHolds())
        {
            if (conflictsLocked())
            {
                return new Save(false, null, Reconciliation.CONFLICT);
            }
            Reconciliation reconciliation = reconcileLocked();
            return new Save(false, null, reconciliation.outcome);
        }
        if (!isDirty())
        {
            return new Save(false, null, null);
        }
        String formOut = formChanged() ? formText : null;
        boolean moduleChanged = moduleChanged();
        String moduleOut = moduleChanged ? currentModuleText() : null;
        if (cancelled(monitor))
        {
            return new Save(false, null, CANCELLED);
        }
        OrdinaryFormModule.WriteOutcome outcome = module.writeEntriesReturning(baselineFile(), formOut, moduleOut,
            id(), true, moduleChanged && moduleOut == null);
        if (!outcome.written)
        {
            return new Save(false, null, null);
        }
        baseBytes = outcome.bytes;
        baseStamp = outcome.modificationStamp;
        if (formOut != null)
        {
            baseForm = formOut;
            formText = null;
        }
        if (moduleChanged)
        {
            baseModule = moduleOut;
            moduleText = null;
            moduleHeld = false;
        }
        return new Save(true, null, null);
    }

    // ---- the reconciliation ----------------------------------------------------------------

    /**
     * Settles the session against the file only while that cannot drop a held edit. A file whose
     * layout text, or whose module text the session holds changed, contradicts the draft answers
     * {@link Reconciliation#CONFLICT} and changes nothing; every other answer is exactly what
     * {@link #reconcile()} returns. An editor uses this on a refresh so the check and the
     * reconciliation cannot be separated by an outside write; a user's discard still calls
     * {@link #reconcile()} itself.
     *
     * @return what settling found; {@code CONFLICT} when the draft was kept
     */
    public Reconciliation settle()
    {
        boolean wasReadOnly = readOnly;
        String previousProblem = problem;
        Reconciliation result = underBinding(() -> new Reconciliation(REMOVED, REMOVED), this::settleLocked);
        if (stateChanging(result.outcome) && announces(result.outcome, wasReadOnly, previousProblem))
        {
            notifyChanged();
        }
        return result;
    }

    /**
     * Whether a settling outcome is worth a notice. A read-only answer repeats on every refresh
     * over the same unreadable file; only the first one, or one whose reason changed, is news.
     */
    private boolean announces(String outcome, boolean wasReadOnly, String previousProblem)
    {
        return !Reconciliation.READ_ONLY.equals(outcome) || !wasReadOnly
            || !Objects.equals(previousProblem, problem);
    }

    private Reconciliation settleLocked()
    {
        if (conflictsLocked())
        {
            return new Reconciliation(Reconciliation.CONFLICT, KEPT);
        }
        return reconcileLocked();
    }

    /**
     * Whether the file now holds layout text, or module text the session itself holds changed,
     * that contradicts the session's edits. Reads the file under the registry lock and changes
     * nothing: an editor asks this before a refresh, so a conflict keeps the draft instead of
     * being reconciled away. A removed container answers {@code false}.
     *
     * @return whether a reconciliation would have to discard the held edits
     */
    public boolean hasConflict()
    {
        return underBinding(() -> false, this::conflictsLocked);
    }

    /**
     * Reads the file under the lock and settles the session against what it holds now. This is
     * the explicit discard: over a session that holds edits and a file whose layout changed it
     * drops the edits and takes the external form. Callers that must not discard ask
     * {@link #hasConflict()} first and leave the reconciliation to the user's decision.
     *
     * <table border="1">
     * <caption>the reconciliation</caption>
     * <tr><th>the file against the baseline</th><th>what happens</th></tr>
     * <tr><td>the bytes equal the baseline</td><td>nothing</td></tr>
     * <tr><td>other bytes, both texts equal</td><td>the byte baseline is taken over; the edits stay</td></tr>
     * <tr><td>the layout equal, the module not, the session holds no module edit</td><td>the baseline takes the module; the layout edits stay</td></tr>
     * <tr><td>the layout equal, the module not, the session holds a module edit</td><td>as a changed layout below</td></tr>
     * <tr><td>the layout changed, the session clean</td><td>reread</td></tr>
     * <tr><td>the layout changed, the session holds edits</td><td>the edits are discarded, the form is reread</td></tr>
     * <tr><td>no container, or a version outside the measured set</td><td>read-only; saving is off until a readable container is back</td></tr>
     * </table>
     *
     * A removed container answers with {@link #REMOVED} and is not marked read-only. A moved
     * container is read at the file the session is bound to now.
     *
     * @return what the reconciliation found and did
     */
    public Reconciliation reconcile()
    {
        Reconciliation result = underBinding(() -> new Reconciliation(REMOVED, REMOVED), this::reconcileLocked);
        if (stateChanging(result.outcome))
        {
            notifyChanged();
        }
        return result;
    }

    /** @return whether a reconciliation outcome changed the snapshot, the draft or the read-only state */
    private static boolean stateChanging(String outcome)
    {
        return Reconciliation.REREAD.equals(outcome) || Reconciliation.MODULE_ACCEPTED.equals(outcome)
            || Reconciliation.CHANGES_DISCARDED.equals(outcome) || Reconciliation.READ_ONLY.equals(outcome);
    }

    /**
     * The conflict test behind {@link #hasConflict()}. A layout text other than the baseline
     * conflicts with any held edit; a module text other than the baseline conflicts only with a
     * held module edit, because a layout-only draft is written over the new module without
     * replacing it. A file that does not read as a measured layout is left for
     * {@link #reconcileLocked()} to refuse, so this answers {@code false}.
     *
     * @return whether the file contradicts the held edits
     */
    private boolean conflictsLocked()
    {
        byte[] bytes;
        try
        {
            bytes = readBytes();
        }
        catch (IOException e)
        {
            return false;
        }
        if (Arrays.equals(bytes, baseBytes))
        {
            return false;
        }
        OrdinaryFormFile read;
        try
        {
            read = OrdinaryFormFile.of(null, V8Container.read(bytes), bytes);
        }
        catch (IllegalArgumentException e)
        {
            return false;
        }
        String form = read.formText();
        if (form == null || !versionMeasured(form))
        {
            return false;
        }
        if (!Objects.equals(form, baseForm))
        {
            return isDirty();
        }
        return moduleChanged() && !Objects.equals(read.moduleText(), baseModule);
    }

    private Reconciliation reconcileLocked()
    {
        byte[] bytes;
        try
        {
            bytes = readBytes();
        }
        catch (IOException e)
        {
            return refuse("the container could not be read: " + e.getMessage()); //$NON-NLS-1$
        }
        long stamp = file.getModificationStamp();
        if (Arrays.equals(bytes, baseBytes))
        {
            baseStamp = stamp;
            if (baselineEditable())
            {
                // the baseline is a layout this session can edit, so a file back at it is
                // editable again after a read-only spell over something else
                readOnly = false;
                problem = null;
            }
            return new Reconciliation(Reconciliation.NOTHING, null);
        }
        OrdinaryFormFile read;
        try
        {
            read = OrdinaryFormFile.of(null, V8Container.read(bytes), bytes);
        }
        catch (IllegalArgumentException e)
        {
            return refuse("the file is no longer a form container: " + e.getMessage()); //$NON-NLS-1$
        }
        String form = read.formText();
        if (form == null)
        {
            return refuse("the container holds no layout entry."); //$NON-NLS-1$
        }
        if (!versionMeasured(form))
        {
            return refuse("the layout version " + OrdinaryFormFile.formVersionOf(form) //$NON-NLS-1$
                + " is outside the measured set 25, 26, 27."); //$NON-NLS-1$
        }
        readOnly = false;
        problem = null;
        String module = read.moduleText();
        boolean formSame = Objects.equals(form, baseForm);
        if (formSame && Objects.equals(module, baseModule))
        {
            baseBytes = bytes;
            baseStamp = stamp;
            return new Reconciliation(Reconciliation.REPACKED, null);
        }
        if (formSame && !moduleChanged())
        {
            baseBytes = bytes;
            baseStamp = stamp;
            baseModule = module;
            if (historyTouchesModule())
            {
                disposeHistory();
                return new Reconciliation(Reconciliation.MODULE_ACCEPTED, HISTORY_CLEARED);
            }
            return new Reconciliation(Reconciliation.MODULE_ACCEPTED, null);
        }
        boolean dirty = isDirty();
        baseBytes = bytes;
        baseStamp = stamp;
        layoutRevision = new Object();
        baseForm = form;
        baseModule = module;
        formText = null;
        moduleText = null;
        moduleHeld = false;
        disposeHistory();
        if (dirty)
        {
            return new Reconciliation(Reconciliation.CHANGES_DISCARDED,
                "Форма изменена вне редактора; несохраненные правки отброшены."); //$NON-NLS-1$
        }
        return new Reconciliation(Reconciliation.REREAD, null);
    }

    // ---- the snapshot and the reading ------------------------------------------------------

    /**
     * The session's model as its own types: the elements with their render branch and their
     * kind's applicable properties, the pages, the handlers, the attributes, the unread records.
     * Built afresh from the current layout text; a text that will not read gives a snapshot with
     * its {@code problem}.
     *
     * @return the snapshot
     */
    public FormSnapshot snapshot()
    {
        return underBinding(() -> FormSnapshot.of(null, null, REMOVED), this::snapshotLocked);
    }

    private FormSnapshot snapshotLocked()
    {
        if (readOnly || baseForm == null)
        {
            return FormSnapshot.of(null, null, problem);
        }
        try
        {
            FormLayout layout = LayoutReader.readForEditor(BraceTree.parse(currentFormText()), ownerKind);
            // Names recorded in the layout do not require entering EDT's metadata model.
            layout.resolve(LayoutNames.NONE);
            return FormSnapshot.of(layout, layout.version, null, layoutRevision);
        }
        catch (RuntimeException e)
        {
            return FormSnapshot.of(null, null, e.getMessage());
        }
    }

    /** @return the kinds an editor operation creates, sorted */
    public List<String> kindsForCreation()
    {
        List<String> kinds = new ArrayList<>(ElementKinds.WRITABLE);
        kinds.sort(String::compareTo);
        return kinds;
    }

    /**
     * The events a kind was measured on.
     *
     * @param kind the element kind as the reader names it
     * @return the event names, in the order measured; empty for a kind without measured events
     */
    public List<String> elementEventsOf(String kind)
    {
        return new ArrayList<>(FormEvents.elementEvents(ElementKinds.canonical(kind)).values());
    }

    /** @return the form's own event names, in the order measured */
    public List<String> formEvents()
    {
        return new ArrayList<>(FormEvents.formEvents().values());
    }

    /** @return the event names of the form's main attribute, in the order measured */
    public List<String> mainAttributeEvents()
    {
        return new ArrayList<>(FormEvents.mainAttributeEvents(settingsHolder()).values());
    }

    /**
     * The owner's own words - its attributes, tabular sections, standard attributes and list
     * columns - read the way {@code describe_owner} reads them, as the session's own types for
     * the dialogs of the editor.
     *
     * @return the words; {@code null} when the form has no owner this reads or the model is not
     *         loaded in this environment
     */
    public OwnerWords ownerAttributes()
    {
        String ownerFqn = ownerFqn();
        if (ownerFqn == null || module == null)
        {
            return null;
        }
        String[] parts = ownerFqn.split("\\."); //$NON-NLS-1$
        OwnerModelReader.Read read = OwnerModelReader.read(module.getProject(), parts[0], parts[1], null);
        return read.model == null ? null : OwnerWords.of(read.model);
    }

    /**
     * The data paths a kind of element can show, in words: every form attribute alone, and the
     * main attribute with each standard attribute its owner was measured on. Each path named
     * here is one {@code DataPaths} resolves on this very form - what it does not resolve is not
     * named.
     *
     * @param kind the element kind as the reader names it
     * @return the paths, each with the type of the value it ends at; empty for a kind that shows
     *         no data
     */
    public List<DataPath> dataPathsFor(String kind)
    {
        String canonical = ElementKinds.canonical(kind);
        if (canonical == null || KINDS_WITHOUT_DATA.contains(canonical) || readOnly)
        {
            return List.of();
        }
        FormLayout layout;
        try
        {
            layout = currentLayout();
        }
        catch (RuntimeException e)
        {
            return List.of();
        }
        LayoutNames names = module == null ? LayoutNames.NONE
            : ConfigurationNames.of(module.getProject(), layout.producedTypeUuids());
        layout.resolve(names);
        List<DataPath> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (FormLayout.Attribute attribute : layout.attributes)
        {
            acceptPath(out, seen, layout, names, attribute.name);
            if (attribute.id.equals(layout.mainAttributeId))
            {
                for (String standard : STANDARD_ATTRIBUTE_NAMES)
                {
                    acceptPath(out, seen, layout, names, attribute.name + "." + standard); //$NON-NLS-1$
                }
            }
        }
        return out;
    }

    /** Adds a path when the resolver accepts it on this layout, once. */
    private void acceptPath(List<DataPath> out, Set<String> seen, FormLayout layout, LayoutNames names, String data)
    {
        if (!seen.add(data.toLowerCase(Locale.ROOT)))
        {
            return;
        }
        List<FormLayout.Segment> path = new ArrayList<>();
        ListNode[] patternOut = new ListNode[1];
        if (DataPaths.resolve(layout, names, ownerKind, data, path, patternOut) != null)
        {
            return;
        }
        String valueType = patternOut[0] == null ? null : TypePattern.of(patternOut[0]).describe(names);
        out.add(new DataPath(data, valueType));
    }

    // ---- the plumbing ----------------------------------------------------------------------

    /** The workspace operation history. */
    private static IOperationHistory history()
    {
        return OperationHistoryFactory.getOperationHistory();
    }

    /**
     * Keeps one history record when a fixed edit changed a text. A success that leaves both
     * texts as they were keeps nothing, and a new record clears the redo of this context.
     */
    private void record(String beforeForm, String beforeModule)
    {
        String afterForm = currentFormText();
        String afterModule = currentModuleText();
        boolean formTouched = !Objects.equals(beforeForm, afterForm);
        boolean moduleTouched = !Objects.equals(beforeModule, afterModule);
        if (!formTouched && !moduleTouched)
        {
            return;
        }
        LayoutChangeOperation operation = new LayoutChangeOperation(this, beforeForm, afterForm, formTouched,
            beforeModule, afterModule, moduleTouched);
        operation.addContext(undoContext);
        history().add(operation);
    }

    /**
     * Runs {@code work} while this thread holds the registry lock of the file the session is
     * bound to. A move that changed the file before the lock was taken is retried on the new
     * file and does not run {@code work} on the empty lock. A removal answers with
     * {@code whenRemoved}. A session the registry no longer lists, and that was not removed,
     * still runs {@code work}: that is a released session.
     *
     * <p>When the bound file is already gone and POST_CHANGE has not recorded its destination,
     * refuse this operation immediately. The callback can still retarget the session later;
     * no text or history is discarded and the UI thread never waits for that callback.</p>
     *
     * @param <T> the answer
     * @param whenRemoved the answer when the container was removed
     * @param work the operation; it runs with the lock held
     * @return the answer
     */
    private <T> T underBinding(Supplier<T> whenRemoved, Supplier<T> work)
    {
        while (true)
        {
            if (removed)
            {
                return whenRemoved.get();
            }
            IFile claimed = file;
            OpenFormSessions.SessionLock lock = OpenFormSessions.lockOf(claimed);
            lock.lock();
            boolean missing = false;
            boolean retry = false;
            try
            {
                if (removed)
                {
                    return whenRemoved.get();
                }
                if (file != claimed)
                {
                    retry = true;
                }
                else if (!claimed.exists() && OpenFormSessions.binds(this))
                {
                    missing = true;
                }
                else
                {
                    return work.get();
                }
            }
            finally
            {
                lock.unlock();
            }
            if (missing)
            {
                // POST_CHANGE may need this very UI thread. Never wait for it here.
                return whenRemoved.get();
            }
            else if (!retry)
            {
                return whenRemoved.get();
            }
        }
    }

    /**
     * Points this session at the container the registry has already moved it onto. Called with
     * both file locks and the registry's class lock held. The session object, its history and
     * its texts stay.
     *
     * @param to the container at the new path
     */
    void retarget(IFile to)
    {
        layoutRevision = new Object();
        bindAddress(to);
    }

    /**
     * Records that the container left the workspace without a move. The texts, the history and
     * the editor count stay. Later operations refuse with {@link #REMOVED}.
     */
    void markRemoved()
    {
        removed = true;
    }

    /** @return whether {@link #markRemoved} has run */
    boolean isRemoved()
    {
        return removed;
    }

    /**
     * Points the session at {@code to}. The module, the FQN and the owner kind are written
     * before the file, so a reader that sees the new file also sees the new module.
     *
     * @param to the container
     */
    private void bindAddress(IFile to)
    {
        IProject project = to.getProject();
        String relative = to.getProjectRelativePath().toString().replace('\\', '/');
        OrdinaryFormModule located = OrdinaryFormModule.locate(project, OrdinaryFormModule.moduleAddressOf(relative));
        this.module = located;
        this.fqn = located == null ? fqnOf(to) : located.fqn();
        String[] parts = fqn == null ? new String[0] : fqn.split("\\."); //$NON-NLS-1$
        this.ownerKind = parts.length == 4 ? parts[0] : null;
        this.file = to;
    }

    /**
     * Undo or redo for a history call that does not already hold the registry lock. Follows a
     * move onto the current file and refuses a removal. A caller that already holds the lock
     * uses {@link #revertRecorded} instead, so this wait never runs under that lock.
     *
     * @param operation the record
     * @param undoing {@code true} for undo
     * @return the history status
     */
    IStatus revertGuarded(LayoutChangeOperation operation, boolean undoing)
    {
        return underBinding(() -> LayoutChangeOperation.notDone(IStatus.ERROR, REMOVED),
            () -> revertRecorded(operation, undoing));
    }

    /**
     * Installs the point a test uses to move the container after a save has chosen its file and
     * before that save takes the workspace rule. {@code null} clears it. The first call of a
     * barrier may wait; a later call, including the retry onto the new file, must return.
     *
     * @param barrier the barrier, or {@code null}
     */
    static void setSaveBarrier(SaveBarrier barrier)
    {
        saveBarrier = barrier;
    }

    /**
     * Applies one recorded undo or redo. The caller holds the file's registry lock, and so does
     * the history's own call into the operation. A stale baseline is reconciled first; the
     * record is applied only when every touched entry still holds the text the record expects,
     * and a reconciliation that disposed the history answers with a status the history does not
     * push back onto a stack.
     *
     * @param operation the record
     * @param undoing {@code true} for undo
     * @return {@link Status#OK_STATUS} when the record was applied
     */
    IStatus revertRecorded(LayoutChangeOperation operation, boolean undoing)
    {
        reconciledDuringStep = null;
        if (readOnly)
        {
            return LayoutChangeOperation.notDone(IStatus.ERROR,
                problem != null ? problem : "the session is read-only"); //$NON-NLS-1$
        }
        if (!baselineHolds())
        {
            if (conflictsLocked())
            {
                reconciledDuringStep = new Reconciliation(Reconciliation.CONFLICT, KEPT);
                return LayoutChangeOperation.notDone(IStatus.CANCEL, KEPT);
            }
            reconciledDuringStep = reconcileLocked();
        }
        if (readOnly)
        {
            return LayoutChangeOperation.notDone(IStatus.CANCEL, reversalMessage(reconciledDuringStep));
        }
        // The history removes a record only after undo returns OK. Absence here means the
        // reconciliation disposed the context, and applying the record would put it back.
        if (reconciledDuringStep != null && !historyKeeps(operation))
        {
            return LayoutChangeOperation.notDone(IStatus.CANCEL, reversalMessage(reconciledDuringStep));
        }
        if (!operation.matches(currentFormText(), currentModuleText(), undoing))
        {
            if (reconciledDuringStep != null)
            {
                return LayoutChangeOperation.notDone(IStatus.CANCEL, reversalMessage(reconciledDuringStep));
            }
            String which = undoing ? "undo" : "redo"; //$NON-NLS-1$ //$NON-NLS-2$
            return LayoutChangeOperation.notDone(IStatus.ERROR,
                which + " is not available: the text is not the one this operation left"); //$NON-NLS-1$
        }
        Pacing.pauseAt(Pacing.BEFORE_EDIT_FIXATION);
        operation.apply(undoing);
        return Status.OK_STATUS;
    }

    /** The line a reversal reports for a reconciliation, the outcome when it has no line of its own. */
    private static String reversalMessage(Reconciliation reconciliation)
    {
        if (reconciliation == null)
        {
            return "the session is read-only"; //$NON-NLS-1$
        }
        return reconciliation.message != null ? reconciliation.message : reconciliation.outcome;
    }

    /** Drops this session's undo and redo. Called when the last editor closes and when a reread drops the records. */
    void disposeHistory()
    {
        history().dispose(undoContext, true, true, true);
    }

    /**
     * Whether this record is still on the session's undo or redo. A reconciliation that disposed
     * the context has already removed it; the history itself removes a record only after undo
     * returns OK.
     *
     * @param operation the record an undo or redo is applying
     * @return whether the history still lists the record
     */
    private boolean historyKeeps(LayoutChangeOperation operation)
    {
        return listed(history().getUndoHistory(undoContext), operation)
            || listed(history().getRedoHistory(undoContext), operation);
    }

    /** @return whether the record is one of the operations, by identity */
    private static boolean listed(IUndoableOperation[] operations, LayoutChangeOperation operation)
    {
        for (IUndoableOperation one : operations)
        {
            if (one == operation)
            {
                return true;
            }
        }
        return false;
    }

    /** @return whether any record still on this session's undo or redo changed the module */
    private boolean historyTouchesModule()
    {
        return touchesModule(history().getUndoHistory(undoContext))
            || touchesModule(history().getRedoHistory(undoContext));
    }

    /** @return whether any of the records changed the module */
    private static boolean touchesModule(IUndoableOperation[] operations)
    {
        for (IUndoableOperation operation : operations)
        {
            if (operation instanceof LayoutChangeOperation layout && layout.touchesModule())
            {
                return true;
            }
        }
        return false;
    }

    /** @return the session's layout text, the baseline while no edit holds another */
    String currentFormText()
    {
        return formText == null ? baseForm : formText;
    }

    /** @return the session's module text, the baseline while no edit holds another */
    String currentModuleText()
    {
        return moduleHeld ? moduleText : baseModule;
    }

    /**
     * Holds a layout text. A text equal to the baseline is held as {@code null}, so the session
     * is clean when both texts are back on the baseline.
     *
     * @param text the layout text to hold
     */
    void holdForm(String text)
    {
        if (!Objects.equals(text, currentFormText())) { layoutRevision = new Object(); }
        formText = Objects.equals(text, baseForm) ? null : text;
    }

    /**
     * Holds a module text. A text equal to the baseline is held as {@code null}.
     *
     * @param text the module text to hold
     */
    void holdModule(String text)
    {
        moduleHeld = !Objects.equals(text, baseModule);
        moduleText = moduleHeld ? text : null;
    }

    /**
     * Whether the file still holds the baseline. A file that was rewritten with the very same
     * bytes still holds it; the stamp is taken over then.
     */
    private boolean baselineHolds()
    {
        try
        {
            byte[] bytes = readBytes();
            if (Arrays.equals(bytes, baseBytes))
            {
                baseStamp = file.getModificationStamp();
                return true;
            }
            return false;
        }
        catch (IOException e)
        {
            return false;
        }
    }

    /** The operation's target: the baseline container with the session's texts in. */
    private Target target() throws IOException
    {
        return targetOver(formText == null ? baseForm : formText, currentModuleText());
    }

    /**
     * A target over the given texts, not over whatever the session holds. A gesture feeds each
     * step the texts the earlier steps produced. A {@code null} text leaves that entry of the
     * baseline container as it was read.
     *
     * @param form the layout text the step reads, or {@code null} to keep the baseline layout
     * @param moduleSource the module text the step reads, or {@code null} when it is absent
     * @return the target
     * @throws IOException when the container does not lie at a form module's address
     */
    private Target targetOver(String form, String moduleSource) throws IOException
    {
        if (module == null)
        {
            throw new IOException("the container does not lie at a form module's address."); //$NON-NLS-1$
        }
        OrdinaryFormFile current = baselineFile();
        if (form != null)
        {
            current.setFormText(form);
        }
        if (moduleSource != null)
        {
            current.setModuleText(moduleSource);
        }
        else
        {
            current.removeModule();
        }
        return Target.of(this.module, fqn, current);
    }

    /** The baseline container, its observed texts the write compares the file with. */
    private OrdinaryFormFile baselineFile()
    {
        return OrdinaryFormFile.of(null, V8Container.read(baseBytes), baseBytes);
    }

    /** The current layout as the reader reads it. */
    private FormLayout currentLayout()
    {
        return LayoutReader.read(BraceTree.parse(formText == null ? baseForm : formText), ownerKind);
    }

    private boolean settingsHolder()
    {
        if (readOnly || baseForm == null)
        {
            return false;
        }
        try
        {
            return currentLayout().settingsHolder;
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /** The owner of the form, {@code Type.Object}; a common form has none. */
    private String ownerFqn()
    {
        if (fqn == null)
        {
            return null;
        }
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        return parts.length == 4 ? parts[0] + "." + parts[1] : null; //$NON-NLS-1$
    }

    /**
     * Whether the baseline holds a layout a session can edit. A session opened over a
     * container of an unmeasured version keeps that baseline while the file stands at it, and
     * a reconciliation over unchanged bytes must not read the session back into edit.
     *
     * @return whether the baseline layout opens with a measured version
     */
    private boolean baselineEditable()
    {
        return versionMeasured(baseForm);
    }

    /** @return whether the save's monitor has been canceled */
    private static boolean cancelled(IProgressMonitor monitor)
    {
        return monitor != null && monitor.isCanceled();
    }

    /**
     * @param formText a layout text
     * @return whether it opens with a version the writers are measured on
     */
    private static boolean versionMeasured(String formText)
    {
        String version = OrdinaryFormFile.formVersionOf(formText);
        return version != null && LayoutEditor.SUPPORTED_VERSIONS.contains(version);
    }

    /**
     * Puts the session into read-only and answers the reconciliation outcome that says so.
     *
     * @param why what the file holds that cannot be edited
     * @return the read-only outcome with that reason
     */
    private Reconciliation refuse(String why)
    {
        readOnly = true;
        problem = why;
        return new Reconciliation(Reconciliation.READ_ONLY, why);
    }

    /** The form's FQN by where its file lies, for a container the module locator does not reach. */
    private static String fqnOf(IFile file)
    {
        IPath location = file.getLocation();
        IPath project = file.getProject().getLocation();
        if (location == null || project == null)
        {
            return null;
        }
        try
        {
            return OrdinaryFormLocator.fqnOf(project.append("src").toFile().toPath(), location.toFile().toPath()); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    /** The file's bytes, the workspace copy first and the disk when the workspace has none. */
    private byte[] readBytes() throws IOException
    {
        try (InputStream stream = file.getContents(true))
        {
            return stream.readAllBytes();
        }
        catch (CoreException primary)
        {
            IPath location = file.getLocation();
            java.io.File osFile = location == null ? null : location.toFile();
            if (osFile == null || !osFile.isFile())
            {
                throw new IOException(primary.getMessage(), primary);
            }
            return Files.readAllBytes(osFile.toPath());
        }
    }

    // ---- the answers -----------------------------------------------------------------------

    /**
     * One editor's receiver of this session's state changes. The session calls it after a
     * successful edit, gesture, undo, redo, save or state-changing reconciliation, on the thread
     * that made the change; the receiver schedules its own UI work and unsubscribes when its
     * editor is disposed.
     */
    public interface ChangeListener
    {
        /**
         * The session's texts, baseline, read-only state or history changed.
         *
         * @param session the session
         */
        void sessionChanged(FormEditingSession session);
    }

    /** What an edit did. */
    public static final class Edit
    {
        /** Whether the edit was fixed into the session. */
        public final boolean done;

        /** The handler's outcome when done, the refusal otherwise. */
        public final String message;

        /** The layout version a refusal on the version names; {@code null} otherwise. */
        public final String refusedVersion;

        /** The id of an element the edit created, or {@code null}. */
        public final String elementId;

        /** The outcome the reconciliation reached - one of {@link Reconciliation} constants - when the file had changed; {@code null} otherwise. */
        public final String reconciliation;

        Edit(boolean done, String message, String refusedVersion, String elementId, String reconciliation)
        {
            this.done = done;
            this.message = message;
            this.refusedVersion = refusedVersion;
            this.elementId = elementId;
            this.reconciliation = reconciliation;
        }

        static Edit refused(String message)
        {
            return new Edit(false, message, null, null, null);
        }
    }

    /** What a preview found. */
    public static final class Preview
    {
        /** Whether the operation would run; a refusal names why not. */
        public final boolean done;

        /** The handler's outcome, or the refusal. */
        public final String message;

        /** The layout version a refusal on the version names; {@code null} otherwise. */
        public final String refusedVersion;

        /** The elements the operation would take away, outermost first. */
        public final List<String> removed;

        /** The elements the operation would leave altered. */
        public final List<String> changed;

        Preview(boolean done, String message, String refusedVersion, List<String> removed, List<String> changed)
        {
            this.done = done;
            this.message = message;
            this.refusedVersion = refusedVersion;
            this.removed = removed;
            this.changed = changed;
        }

        static Preview refused(String message, String refusedVersion)
        {
            return new Preview(false, message, refusedVersion, List.of(), List.of());
        }
    }

    /** What a save did. */
    public static final class Save
    {
        /** Whether the container was written. */
        public final boolean written;

        /** The delivery note of the owner's mark, or {@code null} when nothing was written. */
        public final String delivery;

        /**
         * The outcome the reconciliation reached - one of {@link Reconciliation} constants - when
         * the file had changed; {@link FormEditingSession#REMOVED} when the container was removed;
         * {@link FormEditingSession#CANCELLED} when the monitor stopped the save before its commit
         * point, so nothing was written; the refusal otherwise; {@code null} when a clean session
         * wrote nothing.
         */
        public final String reconciliation;

        Save(boolean written, String delivery, String reconciliation)
        {
            this.written = written;
            this.delivery = delivery;
            this.reconciliation = reconciliation;
        }
    }

    /** What a reconciliation found and did. */
    public static final class Reconciliation
    {
        /** The file equals the baseline. */
        public static final String NOTHING = "nothing"; //$NON-NLS-1$

        /** Other bytes, the same texts: the byte baseline was taken over. */
        public static final String REPACKED = "repacked"; //$NON-NLS-1$

        /** The module changed outside and the session held no module edit: the baseline took it. */
        public static final String MODULE_ACCEPTED = "moduleAccepted"; //$NON-NLS-1$

        /** The layout changed outside while the session held edits: they were discarded. */
        public static final String CHANGES_DISCARDED = "changesDiscarded"; //$NON-NLS-1$

        /** The layout changed outside and the session was clean: the form was reread. */
        public static final String REREAD = "reread"; //$NON-NLS-1$

        /** The file holds nothing a session can edit: no container, or a version outside the set. */
        public static final String READ_ONLY = "readOnly"; //$NON-NLS-1$

        /** The file's text contradicts the held edits: they are kept, and only a reconciliation discards them. */
        public static final String CONFLICT = "conflict"; //$NON-NLS-1$

        /** The outcome; one of the constants above, or {@link FormEditingSession#REMOVED}. */
        public final String outcome;

        /** The line the editor shows; {@code null} when there is nothing to show. */
        public final String message;

        Reconciliation(String outcome, String message)
        {
            this.outcome = outcome;
            this.message = message;
        }
    }

    /** A data path a kind of element can show, in words. */
    public static final class DataPath
    {
        /** The path in words, {@code <form attribute>} or {@code <form attribute>.<member>}. */
        public final String path;

        /** The type of the value the path ends at, in words, or {@code null}. */
        public final String valueType;

        DataPath(String path, String valueType)
        {
            this.path = path;
            this.valueType = valueType;
        }
    }

    /** What an undo or a redo did. */
    public static final class Reversal
    {
        /** Whether the record was applied. */
        public final boolean done;

        /** The reconciliation's line, or why the record was not applied; {@code null} when there was nothing to do. */
        public final String message;

        /** The outcome the reconciliation reached, one of {@link Reconciliation}'s constants; {@code null} when none ran. */
        public final String reconciliation;

        Reversal(boolean done, String message, String reconciliation)
        {
            this.done = done;
            this.message = message;
            this.reconciliation = reconciliation;
        }
    }

    /** One operation of a {@link #gesture}. */
    public static final class Step
    {
        /** The operation's name, one of the writing layout operations. */
        public final String operation;

        /** The operation's arguments, as the tool takes them. */
        public final Map<String, String> params;

        /**
         * @param operation the operation's name
         * @param params the operation's arguments
         */
        public Step(String operation, Map<String, String> params)
        {
            this.operation = operation;
            this.params = params;
        }
    }

    /** A test point before a save takes its workspace rule. Production leaves it unset. */
    interface SaveBarrier
    {
        /** @param target the file the save is about to schedule */
        void beforeRun(IFile target);
    }
}
