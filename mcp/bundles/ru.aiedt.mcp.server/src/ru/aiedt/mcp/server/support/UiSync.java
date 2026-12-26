/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;

/**
 * Runs a piece of work on the SWT UI thread and returns its result, but with two safety rails the raw
 * {@code Display.syncExec} lacks.
 *
 * <p><b>A self-deadlock guard.</b> If the caller is already on the UI thread the work runs inline;
 * posting to the UI thread and then blocking on it would wait on ourselves forever.
 *
 * <p><b>A timeout.</b> A tool call arrives on a background thread and blocks here for the model read it
 * needs. If the UI thread is wedged - a modal dialog is open, another operation is stuck - a plain
 * {@code syncExec} would block that tool forever, and a burst of such calls would exhaust the request
 * pool and take the whole server down with it. Instead this waits a bounded time and then gives up with
 * a {@link UiBusyException}.
 *
 * <p><b>What a given-up call leaves behind.</b> Work the waiter abandoned before it started is marked
 * abandoned, and the queued runnable exits without running it - a write the caller already read as
 * refused must not land on the form a minute later. Work that had already started when the wait ran
 * out cannot be taken back, so the caller waits for its real outcome instead of answering a refusal
 * the write may contradict. An interrupt can still break that wait; what it earns is a
 * {@link UiOutcomeUnknownException}, tagged apart so a caller does not read it as a retryable
 * busy condition - the started work may still apply.
 *
 * <p><b>Writes.</b> A mutator goes through {@link #write} instead, and the difference is what an
 * answer costs. A read the waiter gave up on is a read that can be repeated; a write that started
 * while the caller read "nothing was changed" is a write the caller repeats. So a write is either
 * refused before it starts - and then nothing changed, truly, because the queued runnable is taken
 * out by the same claim a cancel or an operator signal would have lost - or it is waited for to
 * its real outcome, whatever reaches the waiter meanwhile. An interrupt of that wait is noted and
 * handed back, not answered: the write may still be committing, and the caller's locks and keys
 * stay held until it is done. {@link #writeError} shapes either refusal for the JSON tools, and
 * {@link #unknownWriteMessage} is the one wording of an unknown outcome, for every format.
 */
public final class UiSync
{
    /** How long to wait for the UI thread before giving up, when no explicit timeout is given. */
    public static final long DEFAULT_TIMEOUT_MS = 60_000L;

    /** What a write refused by a cancel before its start is told. */
    private static final String REFUSED_BY_CANCEL =
        "The EDT UI write was cancelled before it started; nothing was changed"; //$NON-NLS-1$

    /** What a write refused because a signal answered the call first is told. */
    private static final String REFUSED_BY_SIGNAL =
        "The EDT UI write did not start: an operator signal answered the call before the write " //$NON-NLS-1$
            + "began; nothing was changed"; //$NON-NLS-1$

    private UiSync()
    {
    }

    /**
     * Runs work on the UI thread with the {@link #DEFAULT_TIMEOUT_MS default timeout}.
     *
     * @param <T> the result type
     * @param work the work to run; must not be <code>null</code>
     * @return the work's result
     * @throws UiBusyException if the UI thread does not run the work in time
     */
    public static <T> T call(Supplier<T> work)
    {
        return call(work, DEFAULT_TIMEOUT_MS);
    }

    /**
     * Runs work on the UI thread, waiting at most {@code timeoutMs} for it.
     *
     * @param <T> the result type
     * @param work the work to run; must not be <code>null</code>
     * @param timeoutMs how long to wait for the UI thread, in milliseconds
     * @return the work's result
     * @throws UiBusyException if the UI thread did not start the work in time (the work never
     *             runs), or the wait was interrupted before the work started
     * @throws UiOutcomeUnknownException if the wait was interrupted after the work had started -
     *             the work may still apply, so the outcome is unknown and a blind retry is unsafe
     */
    public static <T> T call(Supplier<T> work, long timeoutMs)
    {
        if (Display.getCurrent() != null)
        {
            return work.get();
        }
        return dispatchRead(work, timeoutMs);
    }

    private static <T> T dispatchRead(Supplier<T> work, long timeoutMs)
    {
        // The UI thread has no scope of its own, and the binding is a ThreadLocal, so work
        // handed over unwrapped would read no cancellation flag and every checkpoint
        // inside it would answer "not cancelled" for the life of the call. The flag travels;
        // the call does not, because this runnable outlives the wait below when the UI is wedged.
        Supplier<T> carried = ToolCallScope.carryCancellation(work);
        Display display = Display.getDefault();
        AtomicReference<T> result = new AtomicReference<>();
        // Throwable, not RuntimeException: an Error the work raises would otherwise escape the
        // catch, the latch would still open, and the caller would read the missing result as a
        // null answer instead of the failure it was.
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        // The border between a runnable the queue may still run and one it may not. The runnable
        // claims the work by PENDING -> STARTED; a waiter that stopped waiting claims it by
        // PENDING -> ABANDONED. Exactly one compareAndSet wins, so work the caller read as
        // refused never starts, while work that did start is waited for below.
        AtomicReference<QueueState> state = new AtomicReference<>(QueueState.PENDING);
        display.asyncExec(() -> {
            if (!state.compareAndSet(QueueState.PENDING, QueueState.STARTED))
            {
                return;
            }
            try
            {
                result.set(carried.get());
            }
            catch (Throwable t)
            {
                failure.set(t);
            }
            finally
            {
                done.countDown();
            }
        });
        boolean finished;
        try
        {
            finished = done.await(timeoutMs, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw abandonedByInterrupt(state);
        }
        if (!finished && state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
        {
            // Nothing was changed: the queue still holds the runnable, but it exits before the
            // work, and the work is what writes.
            throw new UiBusyException("The EDT UI thread did not respond within " + timeoutMs //$NON-NLS-1$
                + " ms (it is busy, or a modal dialog is open); nothing was changed"); //$NON-NLS-1$
        }
        if (!finished)
        {
            // The work is already running, so its effects land whether this caller waits or not.
            // Answering "UI busy, retry" here could double a write the caller retries, so the
            // call stays for the real outcome. An interrupt can still break the wait - it answers
            // the outcome-unknown condition, because by then the work may apply.
            try
            {
                done.await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new UiOutcomeUnknownException("Interrupted while the work was already running on the " //$NON-NLS-1$
                    + "EDT UI thread; it may still apply", "the requested target"); //$NON-NLS-1$
            }
        }
        return valueOrThrow(result.get(), failure.get());
    }

    private static <T> T valueOrThrow(T result, Throwable f)
    {
        if (f instanceof RuntimeException)
        {
            throw (RuntimeException)f;
        }
        if (f instanceof Error)
        {
            throw (Error)f;
        }
        if (f != null)
        {
            // A Supplier declares no checked exception, so one can only arrive smuggled past the
            // compiler; it still belongs to the caller, wrapped so the signature holds.
            throw new RuntimeException(f);
        }
        return result;
    }

    /**
     * Dispatches a write to the UI thread with the {@link #DEFAULT_TIMEOUT_MS default start
     * budget}.
     *
     * @param <T> the result type
     * @param target what the write is about, named in every refusal
     * @param work the write; must not be <code>null</code>
     * @return the write's own result
     * @throws UiBusyException when the UI thread did not start the write in time, the call was
     *             cancelled or answered by a signal before it started, or the wait was interrupted
     *             before it started - nothing was changed in each case
     */
    public static <T> T write(String target, Supplier<T> work)
    {
        return write(target, DEFAULT_TIMEOUT_MS, work);
    }

    /**
     * Dispatches a write to the UI thread, waiting at most {@code startTimeoutMs} for the UI
     * thread to start it and then for as long as the write takes.
     *
     * @param <T> the result type
     * @param target what the write is about, named in every refusal
     * @param startTimeoutMs how long to wait for the UI thread to start the write
     * @param work the write; must not be <code>null</code>
     * @return the write's own result
     * @throws UiBusyException when the write did not start - nothing was changed
     */
    public static <T> T write(String target, long startTimeoutMs, Supplier<T> work)
    {
        return writeOnUi(Display.getCurrent() != null ? Runnable::run : Display.getDefault()::asyncExec,
            target, startTimeoutMs, work);
    }

    // The dispatcher seam lets tests drive both sides of the production start race without EDT.
    static <T> T writeOnUi(java.util.function.Consumer<Runnable> post, String target,
        long startTimeoutMs, Supplier<T> work)
    {
        ToolCallScope scope = ToolCallScope.current();
        ToolCallScope.Cancellation cancellation = scope == null ? null : scope.cancellation();
        ru.aiedt.mcp.server.RunningToolCall runningCall = scope == null ? null : scope.runningCall();
        Supplier<T> carried = ToolCallScope.carryCancellation(work);
        // The same border a read uses: the runnable claims PENDING -> STARTED, a waiter that gives
        // the write up claims PENDING -> ABANDONED, and exactly one of them wins.
        AtomicReference<QueueState> state = new AtomicReference<>(QueueState.PENDING);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        // Why the runnable itself found the write refused, in the caller's words.
        AtomicReference<String> refusal = new AtomicReference<>();
        CountDownLatch startResolved = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        long queuedAt = System.nanoTime();
        Runnable takeOutOfQueue = () -> {
            if (state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
            {
                startResolved.countDown();
                done.countDown();
            }
        };
        Runnable task = () -> {
            String refused = claimTheStart(state, runningCall, cancellation);
            if (refused != null)
            {
                refusal.set(refused);
                takeOutOfQueue.run();
                startResolved.countDown();
                done.countDown();
                return;
            }
            long began = System.nanoTime();
            long queueWaitMs = elapsedMillis(queuedAt);
            startResolved.countDown();
            try
            {
                result.set(carried.get());
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
            finally
            {
                done.countDown();
                ru.aiedt.mcp.server.Activator.logDebug("UI write " + target + ": queueWaitMs=" //$NON-NLS-1$ //$NON-NLS-2$
                    + queueWaitMs + ", executionMs=" + elapsedMillis(began)); //$NON-NLS-1$
            }
        };
        if (cancellation != null)
        {
            cancellation.onCancel(takeOutOfQueue);
        }
        boolean interrupted = Thread.interrupted();
        try
        {
            if (interrupted && state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
            {
                throw interruptedBeforeWrite();
            }
            if (state.get() == QueueState.PENDING)
            {
                try
                {
                    post.accept(task);
                }
                catch (org.eclipse.swt.SWTException unavailable)
                {
                    if (state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
                    {
                        throw new UiBusyException("The EDT UI could not accept the write; nothing was changed"); //$NON-NLS-1$
                    }
                }
            }
            try
            {
                if (!startResolved.await(Math.max(0L, startTimeoutMs - elapsedMillis(queuedAt)),
                    TimeUnit.MILLISECONDS) && state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
                {
                    throw new UiBusyException("The EDT UI thread did not start the write within " //$NON-NLS-1$
                        + startTimeoutMs + " ms (it is busy, or a modal dialog is open); nothing was changed"); //$NON-NLS-1$
                }
            }
            catch (InterruptedException stoppedWaiting)
            {
                interrupted = true;
                if (state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
                {
                    throw interruptedBeforeWrite();
                }
            }
            // A claimed write owns its result. Do not release caller-side mutation locks or tell
            // callers to retry while the original write may still be committing: an interrupt of
            // this wait is noted and handed back, and the wait goes on.
            while (true)
            {
                try
                {
                    done.await();
                    break;
                }
                catch (InterruptedException stoppedWaiting)
                {
                    interrupted = true;
                }
            }
            if (state.get() == QueueState.ABANDONED)
            {
                String why = refusal.get();
                throw new UiBusyException(why != null ? why : REFUSED_BY_CANCEL);
            }
            return valueOrThrow(result.get(), failure.get());
        }
        finally
        {
            if (cancellation != null)
            {
                cancellation.removeCancelListener(takeOutOfQueue);
            }
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The one claim of a write's start, on the UI thread: the queue state and then the call's
     * arbitration, both under the call's cancellation so a cancel that landed first is seen.
     *
     * @param state the queue state of this write
     * @param runningCall the call the write runs under; may be {@code null} outside a call
     * @param cancellation the call's cancellation; may be {@code null}
     * @return {@code null} once the write is claimed and may run, else the refusal in the caller's
     *         words
     */
    private static String claimTheStart(AtomicReference<QueueState> state,
        ru.aiedt.mcp.server.RunningToolCall runningCall, ToolCallScope.Cancellation cancellation)
    {
        AtomicReference<String> refused = new AtomicReference<>(REFUSED_BY_CANCEL);
        java.util.function.BooleanSupplier claim = () -> {
            if (!state.compareAndSet(QueueState.PENDING, QueueState.STARTED))
            {
                return false;
            }
            if (runningCall != null && !runningCall.beginUiWrite())
            {
                refused.set(REFUSED_BY_SIGNAL);
                state.set(QueueState.ABANDONED);
                return false;
            }
            refused.set(null);
            return true;
        };
        boolean claimed = cancellation == null ? claim.getAsBoolean()
            : cancellation.claimUnlessCancelled(claim);
        return claimed ? null : refused.get();
    }

    private static UiBusyException interruptedBeforeWrite()
    {
        return new UiBusyException("Interrupted before the EDT UI write started; nothing was changed"); //$NON-NLS-1$
    }

    private static long elapsedMillis(long sinceNanos)
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sinceNanos);
    }

    /**
     * A write refusal in the JSON shape, with its machine-readable tag. A busy refusal keeps its
     * message and its {@code uiBusy} tag; an unknown outcome carries the {@code outcomeUnknown}
     * tag, names the target as a member of its own, and says what to read.
     *
     * @param exception the refusal a write ended in
     * @param target what the write was about
     * @return the refusal as a tool result
     */
    public static ru.aiedt.mcp.server.wire.ToolResult writeError(UiBusyException exception, String target)
    {
        if (exception instanceof UiOutcomeUnknownException unknown)
        {
            String tag = unknown.tag();
            return ru.aiedt.mcp.server.wire.ToolResult.error(unknownWriteMessage(target))
                .put("tag", tag).put(tag, target); //$NON-NLS-1$
        }
        return ru.aiedt.mcp.server.wire.ToolResult.error(exception.getMessage()).put("tag", exception.tag()); //$NON-NLS-1$
    }

    /**
     * An unavailable result is neither proof of rollback nor permission to repeat a write. The one
     * wording, for JSON, YAML and Markdown alike: the target, a read, and no blind repeat.
     *
     * @param target what the write was about
     * @return the advice
     */
    public static String unknownWriteMessage(String target)
    {
        return "The write outcome is unknown. Re-read " + target + " to check what changed; " //$NON-NLS-1$ //$NON-NLS-2$
            + "do not repeat the write blindly."; //$NON-NLS-1$
    }

    /**
     * Tells a queued runnable from one the waiter stopped waiting for, and a started one from both.
     * <p>
     * The state moves exactly once out of {@code PENDING}, by whichever side wins the
     * compareAndSet: the runnable starting the work, or the waiter giving the work up. The loser
     * reads the winner's state and acts on it - the runnable exits without running, the waiter
     * either answers a refusal that is true (nothing runs) or waits for the outcome.
     * </p>
     */
    private enum QueueState
    {
        /** In the UI thread's queue; the waiter is still waiting for it. */
        PENDING,

        /** Running on the UI thread right now; its effects will land. */
        STARTED,

        /** The waiter gave the work up before it started; the runnable must not run it. */
        ABANDONED
    }

    /**
     * Takes the queued work out of the queue on behalf of an interrupted waiter, and answers the
     * refusal that matches what was actually left behind.
     *
     * @param state the queue state of the call the interrupt broke
     * @return the refusal for the interrupted wait; its kind says whether the work can still apply
     */
    private static UiBusyException abandonedByInterrupt(AtomicReference<QueueState> state)
    {
        if (state.compareAndSet(QueueState.PENDING, QueueState.ABANDONED))
        {
            return new UiBusyException("Interrupted while waiting for the EDT UI thread; " //$NON-NLS-1$
                + "nothing was changed"); //$NON-NLS-1$
        }
        return new UiOutcomeUnknownException("Interrupted while the work was already running on the " //$NON-NLS-1$
            + "EDT UI thread; it may still apply", "the requested target"); //$NON-NLS-1$
    }

    /**
     * Signals that the UI thread was unavailable within the allotted time, or the wait for it was
     * interrupted before the work started - nothing was changed, and a retry is safe.
     * <p>
     * Not final: {@link UiOutcomeUnknownException} extends it, so a catcher written for the busy
     * condition also catches the outcome-unknown one and only has to read {@link #tag()} apart.
     * </p>
     */
    public static class UiBusyException
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        /**
         * The one sentence a busy refusal adds: where the caller can find out whether the model is
         * still held, by whom, and for how long.
         * <p>
         * A busy write tells the caller that the work did not happen, not what to do next - and the
         * two answers it can take, wait or stop the holder, are told apart by one reading of the live
         * transaction state. The refusal carries the address of that reading rather than a retry
         * advice, because a retry is exactly what a caller must not do blindly.
         * </p>
         */
        public static final String MODEL_AVAILABILITY_HINT =
            "Run diagnostics operation=model_availability to see whether a write transaction is " //$NON-NLS-1$
                + "still held, by which thread, and for how long."; //$NON-NLS-1$

        /**
         * @param message what happened; the reading hint is appended to it
         */
        public UiBusyException(String message)
        {
            super(hint(message));
        }

        /**
         * The refusal as the caller sees it: the condition, then the address of the reading that
         * tells a holder apart from a wedged worker.
         *
         * @param message what happened
         * @return the message with the hint, or the message alone when there is none
         */
        private static String hint(String message)
        {
            if (message == null || message.isEmpty())
            {
                return MODEL_AVAILABILITY_HINT;
            }
            return message + " " + MODEL_AVAILABILITY_HINT; //$NON-NLS-1$
        }

        /**
         * @return the machine-readable tag for this condition
         */
        public String tag()
        {
            return ErrorTags.UI_BUSY.wire();
        }
    }

    /**
     * Signals that the wait was broken after the work had already started on the UI thread, so
     * whether the work's effects landed is unknown.
     * <p>
     * A subclass of {@link UiBusyException}, so a catcher written for the busy condition still
     * catches this one; what differs is the tag. {@code uiBusy} reads as "nothing was changed,
     * retry", which a started work may contradict - a retried add/remove would race the write
     * already running or repeat it. This one tags {@code outcomeUnknown}: not retryable, read
     * the target's state first. {@link #write} never raises it - a write is waited for - so it
     * reaches a caller from {@link #call} alone, and {@link #target()} names what to read.
     * </p>
     */
    public static final class UiOutcomeUnknownException
        extends UiBusyException
    {
        private static final long serialVersionUID = 1L;

        /** What no caller named: the advice still says to read, without saying what. */
        private static final String THE_REQUESTED_TARGET = "the requested target"; //$NON-NLS-1$

        private final String target;

        /**
         * @param message what happened
         */
        public UiOutcomeUnknownException(String message)
        {
            this(message, THE_REQUESTED_TARGET);
        }

        /**
         * @param message what happened
         * @param target what the work was about, for the advice that sends the caller to read it
         */
        public UiOutcomeUnknownException(String message, String target)
        {
            super(message);
            this.target = target == null || target.isBlank() ? THE_REQUESTED_TARGET : target;
        }

        /**
         * @return what the work was about
         */
        public String target()
        {
            return target;
        }

        @Override
        public String tag()
        {
            return ErrorTags.OUTCOME_UNKNOWN.wire();
        }
    }
}
