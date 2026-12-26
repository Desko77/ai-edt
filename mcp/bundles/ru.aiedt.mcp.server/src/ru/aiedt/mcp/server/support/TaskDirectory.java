/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Durable handles over the work already running behind {@link PendingWorkRegistry}.
 * <p>
 * Nothing new runs because of this class. A slow tool has always been able to hand back a
 * {@code runKey} and keep working; what was missing was a way for the caller to hold that handle
 * without knowing which tool it came from, which arguments reproduce it, or that re-calling the
 * tool is how you collect the answer. A key that only the issuing tool can redeem is not a handle,
 * it is a coincidence between two calls.
 * </p>
 * <p>
 * So a task is a name for one run: it records which domain owns the key, what the run was, and -
 * once the work finishes - the answer itself, kept here rather than left in the registry. That last
 * part is the substantive difference. The registry consumes a result when it is collected, which is
 * right for a caller that asked once and got its answer; a task is polled repeatedly and its
 * terminal state has to stop changing, so the first poll that finds the work done takes the result
 * out and keeps it until the task expires.
 * </p>
 */
public final class TaskDirectory
{
    /** Status: the work is still running. */
    public static final String WORKING = "working"; //$NON-NLS-1$

    /** Status: the work finished and the answer is here. */
    public static final String COMPLETED = "completed"; //$NON-NLS-1$

    /** Status: the work ended in an error. */
    public static final String FAILED = "failed"; //$NON-NLS-1$

    /** Status: cancellation was asked for and the run was detached. */
    public static final String CANCELLED = "cancelled"; //$NON-NLS-1$

    /**
     * How long a task is answerable for. Thirty minutes, matching the longest life an untouched run
     * has in the registry: a handle that outlives the work it names would answer about nothing.
     */
    public static final long TTL_MS = 30 * 60 * 1000L;

    /**
     * How often a client is asked to poll. Two seconds - long enough that a client polling a
     * ten-minute infobase update is not asking three hundred times a minute, short enough that a
     * run finishing in five seconds is noticed almost at once.
     */
    public static final long POLL_INTERVAL_MS = 2000L;

    private static final TaskDirectory INSTANCE = new TaskDirectory();

    private final ConcurrentHashMap<String, Task> tasks = new ConcurrentHashMap<>();

    private TaskDirectory()
    {
    }

    /**
     * @return the one directory
     */
    public static TaskDirectory getInstance()
    {
        return INSTANCE;
    }

    /**
     * Names a run that is already going.
     * <p>
     * The domain is resolved now rather than later, while the key is certainly still in it. Looking
     * it up on the first poll would work most of the time and lose the run whenever the poll came
     * after the registry had swept it.
     * </p>
     *
     * @param runKey the key the pending machinery issued, never {@code null}
     * @param operation the operation name that appeared in the pending answer
     * @param toolName the tool that was called
     * @param arguments the call's arguments, kept so the answer can be shaped the way the original
     *            call would have shaped it
     * @return the freshly opened task, as it is - not yet asked how the work is getting on
     */
    public Task open(String runKey, String operation, String toolName, Map<String, String> arguments)
    {
        prune();
        // One task per run. Two identical calls coalesce onto ONE entry in the registry, so giving
        // them two tasks made them compete for a single result: whichever polled first took it and
        // the other reported the run had vanished. They are the same run and now they are the same
        // task. A task that already holds an entry holds THAT run: a new entry under the same key
        // is another run - a refusal collected by await() drops its entry, and the repeat call
        // starts a fresh one - and it gets a task of its own, so neither task reports the other's
        // step or answer.
        PendingWorkRegistry registry = PendingWorkRegistry.domainOf(runKey);
        PendingWorkRegistry.PendingEntry current = registry == null ? null : registry.get(runKey);
        for (Task existing : tasks.values())
        {
            if (!existing.isTerminal() && existing.runKey.equals(runKey)
                && (existing.watched == null || existing.watched == current))
            {
                return existing;
            }
        }
        Task task = new Task(runKey, operation, toolName, arguments);
        tasks.put(task.taskId, task);
        task.watchTheWork();
        return task;
    }

    /**
     * Reads the current state of a task, taking the result out of the registry the first time the
     * work is found finished.
     *
     * @param taskId the id handed out by {@link #open}
     * @return the state, or {@code null} when no such task is known
     */
    public Task poll(String taskId)
    {
        prune();
        Task task = taskId == null ? null : tasks.get(taskId);
        if (task == null)
        {
            return null;
        }
        task.refresh();
        return task;
    }

    /**
     * Asks for a task to stop.
     * <p>
     * Cooperative, and that is not a hedge borrowed from the specification - it is what the
     * machinery underneath actually does. Detaching a run stops this server waiting on it and
     * caching its answer; it does not interrupt a 1C Designer process already running. So the task
     * goes to {@code cancelled} and the work may still finish somewhere behind it.
     * </p>
     * <p>
     * One thing is not detached: a run whose write has already started on the EDT UI thread. That
     * write lands or fails on its own, and the task stays {@code working} until its actual outcome
     * is the task's answer - a {@code cancelled} here would tell a caller the write was stopped
     * while it was committing, and the re-issue that follows would double it. The flag is raised
     * all the same, so what reads it stops at its next checkpoint and a batch stops before its
     * next write. Whether the write was ahead of the cancel is decided together with the raising
     * of the flag, in one step with the write's claim of its start.
     * </p>
     *
     * @param taskId the id to cancel
     * @return {@code true} when the task was known, whatever state it was in
     */
    public boolean cancel(String taskId)
    {
        Task task = taskId == null ? null : tasks.get(taskId);
        if (task == null)
        {
            return false;
        }
        task.cancel();
        return true;
    }

    /** @return how many tasks are being tracked, for diagnostics and tests */
    public int size()
    {
        return tasks.size();
    }

    /** Drops every task. For tests. */
    public void clear()
    {
        tasks.clear();
    }

    /**
     * Evicts tasks past their own lifetime, which is at least {@link #TTL_MS} and at least as
     * long as their domain keeps the run.
     */
    public void prune()
    {
        long now = System.currentTimeMillis();
        boolean domainsPruned = false;
        Iterator<Map.Entry<String, Task>> it = tasks.entrySet().iterator();
        while (it.hasNext())
        {
            Task task = it.next().getValue();
            if (now - task.createdAt <= task.lifetimeMs)
            {
                continue;
            }
            if (task.isTerminal())
            {
                if (now - task.lastUpdatedAt <= TTL_MS)
                {
                    // It finished after its nominal lifetime had passed, which the lifetime does
                    // not account for. Dropping it here would destroy a result nobody has had the
                    // chance to collect.
                    continue;
                }
            }
            else
            {
                if (!domainsPruned)
                {
                    // Nothing else prunes a domain when the only caller left is a task poll, and
                    // an entry kept past its own lifetime would keep this task alive forever.
                    for (PendingWorkRegistry domain : PendingWorkRegistry.domains())
                    {
                        domain.pruneExpired();
                    }
                    domainsPruned = true;
                }
                if (PendingWorkRegistry.domainOf(task.runKey) != null || task.waitsForItsWork())
                {
                    // Its run is still tracked, so the handle to it stays whatever the clock says.
                    // A task's lifetime counts from when it opened and a run's age counts from
                    // when it began, so a run that waited before starting outlives its handle.
                    // The same holds for a run whose entry left while its body still executes:
                    // the answer is still on its way to this task through its subscription.
                    continue;
                }
            }
            it.remove();
        }
    }

    /**
     * One named run.
     * <p>
     * Mutable, and deliberately not a snapshot: a caller polls the same task many times and each
     * poll is allowed to move it forward. What may not move is a terminal state - once the answer
     * or the error is here, {@link #refresh()} leaves it alone.
     * </p>
     */
    public static final class Task
    {
        /** The id handed to the client. */
        public final String taskId = UUID.randomUUID().toString();

        /** The pending key this task names. */
        public final String runKey;

        /**
         * The run this task subscribed to, held by the entry and not by the key.
         * <p>
         * A key is reused: a refusal collected by {@code await()} drops its entry, and the repeat
         * call under the same arguments starts another run under the same key. Holding the entry
         * is what lets a poll and a settle read the run the task was opened for - its step, its
         * answer - and no other. {@code null} for a task that found no run to subscribe to.
         * </p>
         */
        volatile PendingWorkRegistry.PendingEntry watched;

        /** The operation name, as the pending answer reported it. */
        public final String operation;

        /** The tool that was called, so its answer can be shaped like any other answer of its. */
        public final String toolName;

        /** The call's arguments, kept for the same reason. */
        public final Map<String, String> arguments;

        /** When the task was opened. */
        public final long createdAt = System.currentTimeMillis();

        /**
         * How long this task is kept.
         * <p>
         * At least {@link TaskDirectory#TTL_MS}, and never less than its domain keeps the run
         * itself: a task dropped while its run is still executing leaves the caller holding a
         * handle to a run it can no longer reach. Fixed when the task opens, because a domain is
         * found by looking the key up among the runs it holds, and that stops answering the moment
         * the run ends.
         * </p>
         */
        public final long lifetimeMs;

        /** When it last moved. */
        public volatile long lastUpdatedAt = System.currentTimeMillis();

        /** One of {@link TaskDirectory#WORKING} and its terminal siblings. */
        public volatile String status = WORKING;

        /** A sentence about the current state, for a human reading the poll. */
        public volatile String statusMessage;

        /**
         * The last step the run announced, kept until the record ends.
         * <p>
         * The live note moves on with the work and a finished run reports nothing, so without this
         * copy the outcome would be all a terminal record says: a caller reading "failed" over a
         * ten-minute update would not learn whether it stopped at the first step or the last.
         * </p>
         */
        public volatile String lastStep;

        /** How much of a text refusal's first line {@link #statusMessage} carries. */
        static final int REFUSAL_LINE_LIMIT = 300;

        /** The tool's own answer, once there is one. */
        public volatile String result;

        /** What went wrong, when something did. */
        public volatile String failure;

        Task(String runKey, String operation, String toolName, Map<String, String> arguments)
        {
            this.runKey = runKey;
            PendingWorkRegistry domain = PendingWorkRegistry.domainOf(runKey);
            this.lifetimeMs = domain == null ? TTL_MS : Math.max(TTL_MS, domain.abandonedTtlMs());
            this.operation = operation;
            this.toolName = toolName;
            this.arguments = arguments == null ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
            this.statusMessage = operation + " is running"; //$NON-NLS-1$
        }

        /** @return whether this task has stopped moving */
        public boolean isTerminal()
        {
            return !WORKING.equals(status);
        }

        /**
         * Asks for this task's own run to stop, and for nothing else.
         * <p>
         * The run is the entry the task subscribed to, not whatever the key holds now. The key is
         * reused - a refusal collected by {@code await()} drops its entry, and the repeat call
         * starts another run under the same key - and a cancel that looked the key up found that
         * other run: raised its flag and took it away. The entry is compared against the key
         * before anything is done to it, so a run that takes the key in between is left alone as
         * well. A task that never found a run asks the key, as it always did.
         * </p>
         */
        synchronized void cancel()
        {
            if (isTerminal())
            {
                return;
            }
            catchUpTheLastStep();
            PendingWorkRegistry registry = watched != null ? watched.owner
                : PendingWorkRegistry.domainOf(runKey);
            PendingWorkRegistry.PendingEntry running = watched != null ? watched
                : (registry != null ? registry.get(runKey) : null);
            // One step decides it: either the write's claim of its start was ahead, and the flag
            // now reaches only what comes after it, or the flag is up first and no write of this
            // run will start. Reading the claim and raising the flag apart left a window between
            // them for a start, and a task cancelled in it reported a write stopped while it was
            // landing.
            if (running != null && running.cancelReportingStartedWrite())
            {
                statusMessage = withTheLastStep("working", CANCEL_ASKED_AFTER_THE_WRITE_STARTED); //$NON-NLS-1$
                lastUpdatedAt = System.currentTimeMillis();
                return;
            }
            PendingWorkRegistry.StopOutcome stopping = registry == null
                ? PendingWorkRegistry.StopOutcome.NOTHING_TO_STOP
                : registry.cancelAndStop(runKey, running);
            statusMessage = withTheLastStep("cancelled", cancellationMessage(stopping, registry)); //$NON-NLS-1$
            status = CANCELLED;
            lastUpdatedAt = System.currentTimeMillis();
        }

    /** What a task says while a cancel is asked for and its write is already running. */
    private static final String CANCEL_ASKED_AFTER_THE_WRITE_STARTED =
        "Cancellation was asked for after the write had already started on the EDT UI thread. " //$NON-NLS-1$
            + "The write may still land or stop at its next checkpoint; the task stays working " //$NON-NLS-1$
            + "until the write's actual outcome, which will be the task's result."; //$NON-NLS-1$

        /**
         * What the caller is told, according to what stopping actually came to.
         * <p>
         * Read from the outcome rather than from whether the domain has a stopper at all: a
         * stopper that asked and was refused is not a stopper that stopped anything, and a caller
         * told otherwise reads the run as done with whatever it was holding.
         * </p>
         *
         * @param stopping what the domain reported.
         * @param registry the domain the run belongs to, or {@code null} when no domain holds the
         *            key; a debug launch keeps belonging to the environment after this server
         *            stopped waiting on it, and the message says so
         * @return the sentence for the caller
         */
        private static String cancellationMessage(PendingWorkRegistry.StopOutcome stopping,
            PendingWorkRegistry registry)
        {
            if (stopping == PendingWorkRegistry.StopOutcome.STOPPED)
            {
                if (registry == PendingWorkRegistry.DEBUG_LAUNCH)
                {
                    // The run's body is done with, but the body only WAITED on the launch: the
                    // launch was handed to the environment before the run existed, and nothing
                    // here can pull it back from a question it is parked on.
                    return "Cancellation was asked for and this server stopped waiting on the " //$NON-NLS-1$
                        + "run. The launch itself belongs to the environment: it may still be " //$NON-NLS-1$
                        + "waiting on a question open in EDT, and answering that question still " //$NON-NLS-1$
                        + "starts the client. Check debug_status before launching this " //$NON-NLS-1$
                        + "application again."; //$NON-NLS-1$
                }
                return "Cancellation was asked for. This server stopped waiting on the run, and " //$NON-NLS-1$
                    + "the domain stopped the work it had started. What that work had already " //$NON-NLS-1$
                    + "written stays written."; //$NON-NLS-1$
            }
            if (stopping == PendingWorkRegistry.StopOutcome.PREVENTED)
            {
                return "Cancellation was asked for before the run launched its platform process, " //$NON-NLS-1$
                    + "so that process was not started and wrote nothing."; //$NON-NLS-1$
            }
            if (stopping == PendingWorkRegistry.StopOutcome.STILL_RUNNING)
            {
                return "Cancellation was asked for and the work was told to stop, but it had " //$NON-NLS-1$
                    + "not stopped. It may still be running and still writing."; //$NON-NLS-1$
            }
            return "Cancellation was asked for and this server stopped waiting on the run. The " //$NON-NLS-1$
                + "work itself may still be finishing: a Designer-mode process cannot be " //$NON-NLS-1$
                + "interrupted once started."; //$NON-NLS-1$
        }

        /**
         * Subscribes to the work, so the answer lands here when the work finishes.
         * <p>
         * The first version took the answer out of the registry on whichever poll first found the
         * work done. Three faults followed from that one decision, and they are worth naming
         * because the fix is one line of design rather than three patches:
         * </p>
         * <ul>
         * <li>the result was CONSUMED, so a second task over the same run - which happens whenever
         * two identical calls coalesce - found nothing and reported the run had vanished;</li>
         * <li>two concurrent polls could both pass the not-yet-terminal check, and the loser
         * overwrote the winner's answer with a failure;</li>
         * <li>the registry drops an uncollected result after five minutes, while the task told the
         * client it had thirty - so a client that believed the TTL got a failure.</li>
         * </ul>
         * <p>
         * Subscribing removes all three: the answer is copied here the moment the work produces it,
         * whoever is or is not polling.
         * </p>
         */
        void watchTheWork()
        {
            PendingWorkRegistry registry = PendingWorkRegistry.domainOf(runKey);
            PendingWorkRegistry.PendingEntry entry = registry == null ? null : registry.get(runKey);
            if (entry == null || entry.future == null)
            {
                // Nothing to subscribe to. The poll path below reports it rather than leaving the
                // task working forever.
                return;
            }
            watched = entry;
            entry.future.whenComplete((produced, thrown) -> settle(produced, thrown));
        }

        /**
         * Records what the work produced, once.
         * <p>
         * An answer that is itself a refusal settles the task as failed rather than completed, read
         * by {@link FailureShape#looksFailed} - the same reading that marks the synchronous answer
         * {@code isError}, so the task fails exactly when the call would have. The registry's worker
         * catches what the body throws and answers it as a refusal document, so without this the
         * exception branch below is the one that almost never fires and a run that died reads as
         * one that finished.
         * </p>
         *
         * @param produced the tool's answer, or {@code null} when the work threw.
         * @param thrown what it threw, or {@code null}.
         */
        synchronized void settle(String produced, Throwable thrown)
        {
            if (isTerminal())
            {
                return;
            }
            catchUpTheLastStep();
            if (produced != null)
            {
                // The answer before the status, and not the other way round: a reader that sees a
                // terminal state must find what it names already there.
                result = produced;
                if (FailureShape.looksFailed(produced))
                {
                    String refused = refusalTextOf(produced);
                    failure = refused;
                    statusMessage = withTheLastStep("failed", refused); //$NON-NLS-1$
                    status = FAILED;
                }
                else
                {
                    statusMessage = operation + " finished"; //$NON-NLS-1$
                    status = COMPLETED;
                }
            }
            else
            {
                failure = thrown == null ? "The run finished without producing a result." //$NON-NLS-1$
                    : "The run failed: " + thrown.getMessage(); //$NON-NLS-1$
                statusMessage = withTheLastStep("failed", failure); //$NON-NLS-1$
                status = FAILED;
            }
            lastUpdatedAt = System.currentTimeMillis();
        }

        /**
         * The refusal an answer carries, when it is one.
         * <p>
         * Asked only of an answer {@link FailureShape#looksFailed} reads as a refusal. A JSON
         * document names it in {@code error}; a text or markdown refusal opens with it. Either way
         * the first non-blank line is taken, cut to {@link #REFUSAL_LINE_LIMIT} characters: the
         * whole refusal is the task's result, and the message only names it.
         * </p>
         *
         * @param produced the run's answer, already read as a refusal.
         * @return the refusal's message
         */
        static String refusalTextOf(String produced)
        {
            JsonElement tree;
            try
            {
                tree = JsonParser.parseString(produced);
            }
            catch (JsonParseException notJson)
            {
                return firstLineOf(produced);
            }
            if (tree.isJsonObject())
            {
                JsonElement error = tree.getAsJsonObject().get("error"); //$NON-NLS-1$
                if (error != null && error.isJsonPrimitive() && !error.getAsString().isBlank())
                {
                    return firstLineOf(error.getAsString());
                }
            }
            return "The run's answer reported failure without a message."; //$NON-NLS-1$
        }

        /**
         * The first non-blank line of a text refusal, cut to {@link #REFUSAL_LINE_LIMIT}.
         *
         * @param produced the refusal text.
         * @return the line
         */
        private static String firstLineOf(String produced)
        {
            for (String line : produced.split("\\R")) //$NON-NLS-1$
            {
                String trimmed = line.strip();
                if (!trimmed.isEmpty())
                {
                    return trimmed.length() <= REFUSAL_LINE_LIMIT ? trimmed
                        : trimmed.substring(0, REFUSAL_LINE_LIMIT) + "..."; //$NON-NLS-1$
                }
            }
            return "The run's answer reported failure without a message."; //$NON-NLS-1$
        }

        /**
         * Takes the run's current note as the last step.
         * <p>
         * A poll copies the note as it goes, but a run can publish a step and end - or be
         * cancelled - before anyone polls. The entry still carries its note at both moments, so
         * the outcome is said with the step the run actually reached, not the one a poll saw.
         * Read off the entry this task subscribed to, never off whatever the key holds now: a
         * repeat under the same key is another run, and its step is not this task's to report. A
         * task that never found a run asks the key, as it always did.
         * </p>
         */
        private void catchUpTheLastStep()
        {
            PendingWorkRegistry.PendingEntry running = watched != null ? watched : theRunHeldUnder(runKey);
            if (running != null && running.progressNote != null)
            {
                lastStep = running.progressNote;
            }
        }

        /** The entry a domain holds under the key now, whichever run it is. */
        private static PendingWorkRegistry.PendingEntry theRunHeldUnder(String key)
        {
            PendingWorkRegistry registry = PendingWorkRegistry.domainOf(key);
            return registry != null ? registry.get(key) : null;
        }

        /**
         * Whether the run this task subscribed to is still executing after its entry left the
         * registry.
         * <p>
         * Read off the future rather than the registry: the entry is the awaiting caller's to
         * drop, and a refusal it collects drops the entry before the worker's answer is ready.
         * The answer still comes through the subscription, so the task has to outlive the drop.
         * </p>
         *
         * @return {@code true} while a subscribed run has not completed its future
         */
        boolean waitsForItsWork()
        {
            return watched != null && watched.future != null && !watched.future.isDone();
        }

        /**
         * The outcome said together with the step the run had announced last.
         * <p>
         * A run without steps - one that never published a note - is told plainly, because "failed
         * at" an invented step would name a place the run never stood.
         * </p>
         *
         * @param outcome {@code failed} or {@code cancelled}.
         * @param text what happened.
         * @return the sentence for {@link #statusMessage}
         */
        private String withTheLastStep(String outcome, String text)
        {
            if (lastStep == null || lastStep.isBlank())
            {
                return text;
            }
            return outcome + " at " + lastStep + ": " + text; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * Reports where the work has got to, without taking anything from it.
         * <p>
         * Read off the run the task subscribed to, not off whatever the key holds now. The entry
         * can leave the registry while its body still executes - a refusal collected by
         * {@code await()} is dropped before the worker's answer settles the future - and the key's
         * absence is not the run's: the answer is still on its way to this task. A poll that took
         * the absence as final failed the task on the generic sentence, and {@link #settle} then
         * found a terminal task and left the refusal unreadable for good.
         * </p>
         */
        synchronized void refresh()
        {
            if (isTerminal())
            {
                return;
            }
            PendingWorkRegistry.PendingEntry running = theRunHeldUnder(runKey);
            if (running != null && (watched == null || running == watched))
            {
                // The run this task holds - or, for a task that never found one, whatever run is
                // under the key, as it always was. Work with steps says where it has got to.
                // Carrying that here is what makes a poll worth issuing: without it every poll of
                // a long run answers the same sentence, and the caller learns only that time has
                // passed. The note is kept apart from the message as well: the message is replaced
                // by the outcome, and the step is what the outcome is then said together with.
                if (running.progressNote != null)
                {
                    lastStep = running.progressNote;
                    statusMessage = running.progressNote;
                    lastUpdatedAt = System.currentTimeMillis();
                }
                return;
            }
            if (watched == null)
            {
                // The run is in no domain and nothing subscribed this task. Either the answer was
                // redeemed by something else - a caller re-issuing the same call with the same
                // arguments produces the same key - or the run was swept for age. Both are worth
                // saying out loud rather than reporting as still working forever.
                failure = "The run behind this task is no longer held by the server. Its result was " //$NON-NLS-1$
                    + "either collected by another call with the same parameters, or the run was " //$NON-NLS-1$
                    + "evicted for age. Start the work again."; //$NON-NLS-1$
                statusMessage = withTheLastStep("failed", failure); //$NON-NLS-1$
                status = FAILED;
                lastUpdatedAt = System.currentTimeMillis();
                return;
            }
            CompletableFuture<String> future = watched.future;
            if (!future.isDone())
            {
                // The entry is gone and the work is still executing. settle is subscribed to the
                // future and will bring the answer; there is nothing to say until it does.
                return;
            }
            // The work is done and settle has run or is running right now. Running it here as well
            // is one idempotent step on the task's own lock, and it closes the gap between the
            // future reporting itself done and its callbacks: a poll never answers working over a
            // run that has finished. Unwrapped the way the callback would hand it over.
            String produced = null;
            Throwable thrown = null;
            try
            {
                produced = future.getNow(null);
            }
            catch (CompletionException wrapped)
            {
                thrown = wrapped.getCause() == null ? wrapped : wrapped.getCause();
            }
            catch (RuntimeException problem)
            {
                thrown = problem;
            }
            settle(produced, thrown);
        }
    }
}
