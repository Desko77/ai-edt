/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * Generic async work registry that backs the soft-timeout / {@code runKey}
 * "Pending" protocol shared by every long-running MCP tool (a FULL infobase
 * update, an {@code .epf}/{@code .erf} build, a project-wide {@code find_references},
 * an {@code edit_metadata} batch). Such work can run for minutes and would
 * otherwise pin one of the few MCP HTTP-handler threads for the whole duration.
 * <p>
 * This class consolidates three previously copy-pasted registries
 * ({@code PendingUpdateRegistry} / {@code PendingExportRegistry} /
 * {@code PendingReferencesRegistry}) into one parameterized implementation.
 * Each caller keeps a dedicated instance ({@link #UPDATE}, {@link #EXPORT},
 * {@link #REFERENCES}) with its <b>own</b> bounded executor, so a slow update
 * cannot starve exports or reference searches - the isolation the separate
 * classes provided is preserved.
 * <p>
 * runKeys only have to be unique <em>within</em> a domain: every instance owns a
 * separate {@link #entries} map, so two domains that happen to hash to the same
 * string never collide. Callers therefore build their key from their own
 * canonical parameter set via {@link #computeRunKey(String...)}.
 * <p>
 * Lifecycle:
 * <ol>
 *   <li>{@link #getOrStart} - returns or creates the entry, dispatching the work
 *       on a worker thread. Identical params coalesce onto one future.</li>
 *   <li>{@link PendingEntry#await(long)} - blocks up to the soft timeout.</li>
 *   <li>Completed within the window: the caller returns the result and
 *       {@link #remove}s the entry.</li>
 *   <li>Timeout elapses: the caller returns Pending JSON with the runKey; the
 *       entry remains for subsequent retries with {@code runKey}.</li>
 *   <li>{@link #cancel} detaches a runKey (best-effort - see its javadoc).</li>
 *   <li>{@link #pruneExpired} evicts completed-not-retrieved entries (5 min, or
 *       2 min when the result is oversized - see {@link #MAX_CACHED_RESULT_CHARS})
 *       and abandoned entries (30 min).</li>
 * </ol>
 */
public final class PendingWorkRegistry
{
    /** Async backend for {@code update_database} and {@code edit_metadata} batch. */
    public static final PendingWorkRegistry UPDATE =
        new PendingWorkRegistry("update_database", "update-db-async"); //$NON-NLS-1$ //$NON-NLS-2$

    /** Async backend for {@code export_object} .epf/.erf builds. */
    public static final PendingWorkRegistry EXPORT =
        new PendingWorkRegistry("export_object", "export-object-async"); //$NON-NLS-1$ //$NON-NLS-2$

    /** Async backend for {@code find_references} project-wide searches. */
    public static final PendingWorkRegistry REFERENCES =
        new PendingWorkRegistry("find_references", "find-references-async"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Async backend for {@code import_configuration_from_binary} staging runs.
     * <p>
     * Its own instance rather than {@link #GENERIC}, which is reserved for reads: this one creates
     * an infobase and a project. Coalescing two identical calls is right here - the second would
     * only fail on the taken project name - but a completed entry is dropped before a fresh submit
     * rather than replayed, because the workspace may have moved on since.
     * </p>
     */
    public static final PendingWorkRegistry IMPORT_BINARY = new PendingWorkRegistry(
        "import_configuration_from_binary", "import-binary-async"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Async backend for {@code export_infobase_objects} infobase exports.
     * <p>
     * Not {@link #EXPORT}: that one belongs to {@code export_object}'s .epf/.erf builds. This
     * operation writes files and disconnects EDT from an infobase, so its runKeys are unique per
     * call - two identical calls are two runs, never one coalesced future and never a replayed
     * cached answer.
     * </p>
     */
    public static final PendingWorkRegistry EXPORT_INFOBASE = new PendingWorkRegistry(
        "export_infobase_objects", "export-infobase-async"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * TTL for the scenario domain, whose longest accepted run is an hour.
     * <p>
     * The default would evict a run that is still executing: its entry and its eventual result
     * would go while the client carried on, and a poll would report a missing run over a live one.
     * </p>
     */
    private static final long VANESSA_ABANDONED_TTL_MS = 70 * 60 * 1000L;

    /**
     * How long a snapshot run nobody came back for is kept.
     * <p>
     * A launcher call is given ten minutes before it is abandoned, and a run answered as Pending
     * lives on past that while the client is away. The default thirty minutes would evict a run that
     * is still executing - and for a load that means an infobase being replaced with its entry and
     * result gone, so the poll would report a missing run over a live one.
     * </p>
     */
    private static final long SNAPSHOT_ABANDONED_TTL_MS = 70L * 60L * 1000L;

    /**
     * Async backend for {@code export_database_snapshot} and {@code restore_database_snapshot}.
     * <p>
     * Not {@link #EXPORT_INFOBASE}: that one belongs to the object export. This domain carries two
     * operations, and a load replaces what the infobase holds, so its runKeys are unique per call -
     * two identical calls are two runs, never one coalesced future and never a replayed cached
     * answer. {@code maxPool} is 1, and that ceiling covers the whole domain: snapshots of all
     * infobases, dump and load alike, go in turn in one executor rather than one per infobase, so a
     * snapshot against one base waits for a snapshot already running against another.
     * </p>
     */
    public static final PendingWorkRegistry SNAPSHOT = new PendingWorkRegistry(
        "database_snapshot", "dt-snapshot-async", 1, SNAPSHOT_ABANDONED_TTL_MS); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Scenario runs.
     * <p>
     * Not {@link #GENERIC}: that one is reserved for reads that can be replayed, and a run drives a
     * client against an infobase. One at a time, because two clients playing scenarios into the
     * same base would be reading each other's work.
     * </p>
     */
    public static final PendingWorkRegistry VANESSA = new PendingWorkRegistry(
        "vanessa", "vanessa-async", 1, VANESSA_ABANDONED_TTL_MS); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * How long a question that nobody came back for is kept.
     * <p>
     * The longest accepted question is {@code timeoutSeconds} of 1800. The entry has to outlive
     * that, plus a margin, or a question still running is dropped and a later poll reports it
     * missing.
     * </p>
     */
    private static final long NAPARNIK_ABANDONED_TTL_MS = 40L * 60L * 1000L;

    /**
     * Questions sent to 1C:Naparnik.
     * <p>
     * One at a time, on one thread. The key is unique per question: two identical questions are
     * two runs, and a finished answer is not replayed for a later one.
     * </p>
     */
    public static final PendingWorkRegistry NAPARNIK = new PendingWorkRegistry(
        "naparnik", "naparnik-async", 1, NAPARNIK_ABANDONED_TTL_MS); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Shared async backend for the slow read-only analysis tools that are wrapped
     * generically (see {@code GenericPending}) rather than each hand-rolling their
     * own registry. The runKey embeds the tool name, so distinct tools never
     * collide inside this one instance. Reserved for idempotent, side-effect-free
     * reads - never a mutator, whose cache-replay/coalescing would be unsafe.
     */
    public static final PendingWorkRegistry GENERIC =
        new PendingWorkRegistry("generic_tool", "generic-tool-async", 4); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Async backend for {@code retrieve_database_changes}.
     * <p>
     * Not {@link #GENERIC}: a pull writes the project from the infobase. Not {@link #UPDATE}: that
     * pool is shared with database updates, and a pull waiting on a monopoly the platform will not
     * grant does not return - it must not occupy an update worker. Two identical calls coalesce;
     * a finished result is not replayed. The pool is two threads because each one can be held for
     * as long as the platform call runs.
     * </p>
     */
    public static final PendingWorkRegistry RETRIEVE = new PendingWorkRegistry(
        "retrieve_database_changes", "retrieve-changes-async", 2); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Async backend for a debug launch that outlived its inline wait.
     * <p>
     * A launch is a mutator, so the key is unique per call: two identical launches are two runs,
     * never one coalesced future and never a replayed cached answer. The body of each entry parks
     * on the launch the call handed over - which is what a modal question holds open for as long
     * as nobody answers it - so the pool carries a thread per launch still waiting on a person.
     * </p>
     */
    public static final PendingWorkRegistry DEBUG_LAUNCH = new PendingWorkRegistry(
        "debug_launch", "debug-launch-async", 4); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Extension project creation is a mutation with its own tracked launch boundary.
     * Active work remains owned until it finishes; cancellation never deletes a project.
     */
    public static final PendingWorkRegistry EXTENSION_CREATE = new PendingWorkRegistry(
        "create_extension_project", "extension-create-async", 2); //$NON-NLS-1$ //$NON-NLS-2$

    /** Async backend for a YAXUnit launch held inside an EDT modal dialog. */
    public static final PendingWorkRegistry YAXUNIT_LAUNCH = new PendingWorkRegistry(
        "yaxunit_tests", "yaxunit-launch-async", 2); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * What a cancel reaches in each of the domains that have no process or client of their
     * own to destroy.
     * <p>
     * A cancel through the task interface leaves {@link #cancel} and {@link #cancelAndStop}, and
     * without a stopper the only thing it stopped was this server's waiting. Two kinds of channel
     * are left. The walks read the call's flag at their next boundary, and most of the generic
     * analysis tools and the reference walk report through it. The three writers cross a launch
     * boundary - the blocking platform update, the EDT build of an external object, the Configurator
     * process that imports a binary - where the flag keeps the launch from starting and cannot pull
     * a started one back.
     * </p>
     * <p>
     * Declared here, with the registry that owns the runs, rather than in each tool: a run outlives
     * the call that started it, and the domain has to answer for it whether or not that tool's class
     * has been loaded since.
     * </p>
     */
    static
    {
        EXTENSION_CREATE.stopsWith(EXTENSION_CREATE::stopAtTheLaunchBoundary);
        GENERIC.stopsWith(GENERIC::stopThroughTheFlag);
        REFERENCES.stopsWith(REFERENCES::stopThroughTheFlag);
        UPDATE.stopsWith(UPDATE::stopAtTheLaunchBoundary);
        EXPORT.stopsWith(EXPORT::stopAtTheLaunchBoundary);
        IMPORT_BINARY.stopsWith(IMPORT_BINARY::stopAtTheLaunchBoundary);
        // The platform pull cannot be pulled back once it has started. Before that boundary the
        // raised flag keeps it from starting.
        RETRIEVE.stopsWith(RETRIEVE::stopAtTheLaunchBoundary);
    }

    /** TTL for completed entries that were never retrieved. 5 minutes. */
    private static final long COMPLETED_TTL_MS = 5 * 60 * 1000L;

    /**
     * Shorter TTL for a completed-not-retrieved entry whose result is oversized
     * (see {@link #MAX_CACHED_RESULT_CHARS}). A large payload - a whole-config
     * XML export, a project-wide reference dump - must not linger in the cache
     * for the full {@link #COMPLETED_TTL_MS}: if the caller has not fetched it
     * within this window it is evicted so it stops pinning the heap. 2 minutes -
     * short enough to bound heap retention, long enough that a caller that issued
     * one poll and briefly stepped away can still collect a large payload.
     */
    private static final long COMPLETED_TTL_OVERSIZED_MS = 2 * 60 * 1000L;

    /**
     * Result size (in {@code char}s) beyond which a completed entry is treated
     * as oversized and evicted on {@link #COMPLETED_TTL_OVERSIZED_MS}. ~4M chars
     * is roughly 8 MB of UTF-16 heap per retained entry - already generous for a
     * tool response; anything larger should be consumed promptly, not cached.
     */
    private static final int MAX_CACHED_RESULT_CHARS = 4 * 1024 * 1024;

    /** Default TTL for never-completed entries (runaway). 30 minutes. */
    private static final long ABANDONED_TTL_MS = 30 * 60 * 1000L;

    private final String domainLabel;

    /**
     * What actually stops this domain's work, when anything can.
     * <p>
     * {@link #cancel} completes the tracking future, which stops work that has not begun and
     * reaches nothing that has. A domain installs one here, so a cancel arriving through the task
     * interface stops the same thing a cancel through the tool would: a domain that owns a process
     * or a client it can stop declares that, and the five domains that own neither declare what
     * the call's flag reaches in them (see the static block below).
     * </p>
     */
    private volatile Function<String, StopOutcome> stopper;

    private volatile OwnedPoll ownedPoll;

    /** Proof supplied by a process owner after preparation leaves this registry. */
    @FunctionalInterface
    public interface OwnedPoll
    {
        boolean matches(String runKey, String starter, Map<String, String> arguments);
    }

    /** Registers a pure, fail-closed ownership check; null removes it. */
    public void ownedPollsWith(OwnedPoll owner)
    {
        ownedPoll = owner;
    }

    /** Returns the current declaration so isolated tests can restore it. */
    public OwnedPoll ownedPoll()
    {
        return ownedPoll;
    }

    /** An expired preparation entry alone never proves a live process poll. */
    public boolean isOwnedLivePoll(String runKey, String starter, Map<String, String> arguments)
    {
        OwnedPoll owner = ownedPoll;
        if (owner == null || runKey == null || starter == null)
        {
            return false;
        }
        try
        {
            return owner.matches(runKey, starter, arguments);
        }
        catch (RuntimeException unavailable)
        {
            return false;
        }
    }

    /** How long a never-completed entry is kept. */
    private final long abandonedTtlMs;

    private final ConcurrentHashMap<String, PendingEntry> entries = new ConcurrentHashMap<>();

    /**
     * Runs that were cancelled or detached while their body was still executing, until the body
     * leaves.
     * <p>
     * A call with the same arguments computes the same runKey. With the entry gone from
     * {@link #entries} it would start a second copy of work the first copy is still doing; a key
     * found here is refused instead (see {@link #getOrStart(String, Function)}).
     * </p>
     */
    private final ConcurrentHashMap<String, PendingEntry> stopping = new ConcurrentHashMap<>();

    /**
     * Keys a {@link #cancelAndStop(String, PendingEntry)} holds from new runs, for the whole of
     * that cancel: from its first look at the key until the domain's stopper has answered.
     * <p>
     * A key is reused, and the stopper is asked by the key. Without the hold, a run that took the
     * key after the cancelled entry left it - while the old body was leaving, or while the stopper
     * was at work - was found by the stopper and stopped in the cancelled run's place. The hold is
     * a count rather than a flag, so that two cancels of one key do not free it under each other,
     * and a map entry rather than a lock: {@link #getOrStart} reads it and refuses, nothing waits
     * on it. Decided in the same two places {@link #stopping} is, and for the same reason.
     * </p>
     */
    private final ConcurrentHashMap<String, Integer> cancelling = new ConcurrentHashMap<>();

    /**
     * How long a cancel through the call's flag waits for the work to leave before it reports the
     * work as still running. Tests shorten it.
     */
    static volatile long flagStopWaitMs = 3000L;

    /**
     * Runs inside a supplier before the body claims its start, when a test has set it.
     * <p>
     * Production leaves it {@code null}. The consumer is handed the entry so the test can cancel
     * that run even when the supplier is still inside {@code computeIfAbsent}. A supplier parked
     * here has been entered and has not yet begun, which is the window in which a cancel must
     * either keep the body from running or keep the permit until the body leaves.
     * </p>
     */
    static volatile java.util.function.Consumer<PendingEntry> beforeWorkClaim;

    /**
     * Runs inside {@link #getOrStart} between the read of {@link #stopping} and the mapping of a
     * new entry, when a test has set it. Production leaves it {@code null}. The pause is the
     * window in which a concurrent drop can take the key after the read and before the mapping,
     * which the mapping itself has to refuse.
     */
    static volatile Runnable beforeCoalesceMapping;

    /**
     * Runs inside {@link #dropEntry} once the entry has left {@link #entries}, when a test has
     * set it. Production leaves it {@code null}. A repeat parked here meets the key mid-handover:
     * the entry is gone and the key belongs to the body that has not left yet.
     */
    static volatile Runnable afterEntryDetached;

    /**
     * Runs inside {@link #pruneExpired} once a never-completed entry has matched the abandoned
     * TTL and before the eviction decides, when a test has set it. Production leaves it
     * {@code null}. The consumer is handed the entry the decision is about, so a test can land a
     * claim of its start exactly in the window the decision has to close.
     */
    static volatile java.util.function.Consumer<PendingEntry> beforeAbandonedEviction;

    private final ExecutorService executor;

    /**
     * @param domainLabel human-readable domain used in error logs (e.g.
     *            {@code "update_database"})
     * @param threadPrefix worker-thread name prefix (e.g. {@code "update-db-async"})
     */
    private PendingWorkRegistry(String domainLabel, String threadPrefix)
    {
        this(domainLabel, threadPrefix, 8);
    }

    /**
     * @param domainLabel human-readable domain used in error logs
     * @param threadPrefix worker-thread name prefix
     * @param maxPool executor ceiling. The shared {@link #GENERIC} domain uses a
     *            tighter bound than the dedicated domains: its background work
     *            keeps running after the heavy permit is released on a Pending
     *            return, so a low ceiling keeps that background load close to the
     *            B2 heavy-tool limit rather than letting it accumulate.
     */
    private PendingWorkRegistry(String domainLabel, String threadPrefix, int maxPool)
    {
        this(domainLabel, threadPrefix, maxPool, ABANDONED_TTL_MS);
    }

    /**
     * @param domainLabel human-readable domain used in error logs
     * @param threadPrefix worker-thread name prefix
     * @param maxPool executor ceiling
     * @param abandonedTtlMs how long a never-completed entry is kept. A domain must keep an entry
     *            longer than its longest run, or a run still executing loses its result.
     */
    private PendingWorkRegistry(String domainLabel, String threadPrefix, int maxPool,
        long abandonedTtlMs)
    {
        this.domainLabel = domainLabel;
        this.abandonedTtlMs = abandonedTtlMs;

        ThreadFactory threadFactory = new ThreadFactory()
        {
            private final AtomicLong counter = new AtomicLong(0);

            @Override
            public Thread newThread(Runnable r)
            {
                Thread t = new Thread(r, threadPrefix + "-" + counter.incrementAndGet()); //$NON-NLS-1$
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            }
        };

        // Bounded executor (corePoolSize=min(2,maxPool), maxPoolSize=maxPool,
        // queue=20) with CallerRunsPolicy - backpressure when the queue saturates
        // instead of unbounded thread growth. One executor PER domain so a slow
        // update cannot starve exports or reference searches.
        //
        // Note: CallerRunsPolicy blocks the submitting thread - the MCP tool-worker
        // (McpHttpEndpoint's per-call MCP-Tool-Executor thread) that dispatched the
        // work, not the HTTP accept loop. Acceptable for the target audience of 1-2
        // concurrent AI clients; under load tests of 100+ overflow tasks it can back up.
        this.executor = new ThreadPoolExecutor(
            Math.min(2, maxPool), maxPool,
            60L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(20),
            threadFactory,
            new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /**
     * Returns the existing entry for the given key, or creates and dispatches a
     * new one when absent. Threadsafe; identical params coalesce onto one future.
     */
    public PendingEntry getOrStart(String runKey, Supplier<String> work)
    {
        return getOrStart(runKey, entry -> work.get());
    }

    /**
     * As {@link #getOrStart(String, Supplier)}, for work that reports its progress.
     * <p>
     * When a call scope is current, the entry it dispatches is also noted on that scope, so the
     * caller's answer can find the run again after the registry's own tracking of it is dropped.
     * </p>
     * <p>
     * A key held by a run whose body has not left - cancelled, detached, or stopped being tracked
     * - refuses the call instead of starting a second copy of the work (see {@link #stopping}).
     * A cancel of the key in progress holds it the same way (see {@link #cancelling}): the stopper
     * that cancel asks by the key must find the cancelled run, and nothing that took its place.
     * The refusal is decided twice: once before the mapping, and once inside it, because a drop
     * can take the key between the two reads and the mapping is where the entry's absence was
     * just observed.
     * </p>
     *
     * @param runKey the coalescing key, never {@code null}
     * @param work the body, handed the entry it runs under so it can set
     *            {@link PendingEntry#progressNote}; never {@code null}
     * @return the entry, whether freshly started or already running
     */
    public PendingEntry getOrStart(String runKey, Function<PendingEntry, String> work)
    {
        PendingEntry stillStopping = stopping.get(runKey);
        if (isBeingCancelled(runKey) || (stillStopping != null && !stillStopping.workHasLeft()))
        {
            return refusedWhileStopping(runKey, stillStopping);
        }
        // Capture the calling (worker) thread's whole call scope and re-enter it on the executor
        // thread for the duration of the work. The scope carries more than the cancellation flag
        // now: it carries the heavy-permit ticket a nested heavy call inherits, and the work runs
        // under the permit its call holds. The call graph - the RunningToolCall and its
        // HttpExchange - stays reachable for the run's duration with it; a run that answers Pending
        // goes on after its exchange is closed, and everything a cancel or a nested call needs has
        // to outlive that exchange with it.
        //
        // On coalesce the first caller's scope wins - a later caller's cancel does not reach the
        // shared work. That is right for a read whose result the later caller still wants; it also
        // means a second caller cannot cancel the first's work.
        ToolCallScope current = ToolCallScope.current();
        ToolCallScope.Cancellation dispatchCancellation = current != null ? current.cancellation() : null;
        ru.aiedt.mcp.server.RunningToolCall starter = current != null ? current.runningCall() : null;
        // A test parks a repeat here, between the read above and the mapping below: the window in
        // which a drop takes the key. Production leaves the gate unset.
        Runnable coalesceGate = beforeCoalesceMapping;
        if (coalesceGate != null)
        {
            coalesceGate.run();
        }
        PendingEntry started = entries.computeIfAbsent(runKey, k ->
        {
            // The key can be taken by a drop that finished after the read above passed with the
            // key free: the absence this mapping was called for is then the drop's doing, and a
            // second copy of work whose first body still executes must not be dispatched under it.
            PendingEntry taken = stopping.get(k);
            if (isBeingCancelled(k) || (taken != null && !taken.workHasLeft()))
            {
                return null;
            }
            PendingEntry entry = new PendingEntry(k);
            entry.owner = PendingWorkRegistry.this;
            // The scope the work runs under, kept where it outlives the request that made it. A
            // run that answers Pending goes on after its exchange is closed, and until the entry
            // held this there was nothing left for a withdrawal to raise.
            entry.scope = current;
            entry.cancellation = dispatchCancellation;
            if (starter != null)
            {
                entry.ownerSession = starter.getSessionId();
                Object requested = starter.getRequestId();
                entry.ownerRequest = requested == null ? null : String.valueOf(requested);
            }
            entry.future = CompletableFuture.supplyAsync(() ->
            {
                // A test parks the supplier here, after it has been entered and before it claims
                // the start: the window a cancel must close. Production leaves the gate unset.
                java.util.function.Consumer<PendingEntry> gate = beforeWorkClaim;
                if (gate != null)
                {
                    gate.accept(entry);
                }
                // The claim and a cancel's "never began" share one lock. Losing it means the body
                // must not run: the permit, if any, was already returned.
                if (!entry.claimWorkStart())
                {
                    return null;
                }
                ToolCallScope previous = ToolCallScope.current();
                if (current != null)
                {
                    ToolCallScope.enter(current);
                }
                try
                {
                    return work.apply(entry);
                }
                catch (Throwable t)
                {
                    ArgumentValueRefusedException refused = argumentRefusal(t);
                    if (refused != null)
                    {
                        // The extractor refused a supplied argument. Keep the typed refusal for
                        // the awaiting caller, and cache the call's own refusal document - never
                        // failedInBackground with the exception class - for a task that settled
                        // on the same worker result.
                        entry.argumentRefusal = refused;
                        Activator.logInfo(domainLabel + " async work refused an argument for runKey=" //$NON-NLS-1$
                            + k + ": " + refused.getMessage()); //$NON-NLS-1$
                        return ru.aiedt.mcp.server.wire.ToolResult.error(refused.getMessage())
                            .put("runKey", k) //$NON-NLS-1$
                            .toJson();
                    }
                    Activator.logError(domainLabel + " async work failed for runKey=" + k, t); //$NON-NLS-1$
                    return failed(t, k);
                }
                finally
                {
                    // Restore whatever was bound before. On a fresh executor thread nothing was, so
                    // exit; but CallerRunsPolicy runs this inline on the submitting tool-worker thread,
                    // whose own scope must survive - re-enter it rather than clearing it.
                    if (current != null)
                    {
                        if (previous != null)
                        {
                            ToolCallScope.enter(previous);
                        }
                        else
                        {
                            ToolCallScope.exit();
                        }
                    }
                    // The signal a transferred permit waits on. The body's own exit, not the
                    // future's completion: a cancel completes the future without reaching work
                    // that is already running, and the permit belongs to the work, not to the
                    // tracking of it.
                    entry.workExited();
                }
            }, executor);
            entry.future.whenComplete((result, throwable) ->
            {
                String cached = result != null ? result : failed(throwable, entry.runKey);
                entry.cachedResult = cached;
                entry.oversized = cached.length() > MAX_CACHED_RESULT_CHARS;
                entry.completedAt = System.currentTimeMillis();
                // The call graph the scope carries - the run record and its exchange - is done
                // with once the run completes. Held here, a completed-not-retrieved entry pinned
                // it until somebody came to collect or the TTL threw it out.
                entry.scope = null;
                // A future cancelled before its task left the queue never runs the body whose
                // exit would return a transferred permit; this is the only door left for that
                // permit, and the lock tells it apart from a body already in flight.
                entry.settleIfWorkNeverBegan();
            });
            return entry;
        });
        if (started == null)
        {
            // The mapping refused: a run whose body has not left took the key while this call was
            // between its two reads.
            return refusedWhileStopping(runKey, stopping.get(runKey));
        }
        if (current != null)
        {
            // The starter keeps a direct reference to the run it started: a permit spent on the
            // answer that names this key must wait on the work's own exit even when the tracking
            // - this map's entry - is dropped while the work still runs.
            current.notePendingEntry(runKey, started);
        }
        return started;
    }

    /**
     * The answer to a call whose key a run that has not left still holds, whether that run was
     * cancelled, detached, or stopped being tracked: nothing is started.
     *
     * @param runKey the key the call asked for
     * @param holding the run that holds it, or {@code null} when its body left while the call was
     *            between its two reads of the stopping map
     * @return a completed entry that ran nothing
     */
    private static PendingEntry refusedWhileStopping(String runKey, PendingEntry holding)
    {
        ru.aiedt.mcp.server.wire.ToolResult refusal = ru.aiedt.mcp.server.wire.ToolResult.error(
            "A run with the same arguments is still executing under this key; nothing was " //$NON-NLS-1$
                + "started. Call again once it has stopped.") //$NON-NLS-1$
            .put("runKey", runKey) //$NON-NLS-1$
            .put("stillStopping", true); //$NON-NLS-1$
        if (holding != null)
        {
            refusal.put("bodyRunningMs", holding.bodyRunningMs()); //$NON-NLS-1$
        }
        return PendingEntry.refused(runKey, refusal.toJson());
    }

    /**
     * Raises the flag of a run started by this session and this request, wherever it is running.
     * <p>
     * The one path that reaches work which outlived the call that started it. A run belongs to
     * whoever started it: a withdrawal naming another session's request raises nothing, because a
     * second caller waiting on the same key wants the result rather than the end of it. There is
     * nowhere in the protocol to say so - a cancellation is a notification, answered with 202 and no
     * body - so what happened is said in the log.
     * </p>
     *
     * <p>
     * It raises the flag and asks no stopper. For Naparnik, the infobase export and the flag-reading
     * walks that is enough - the flag stops their work the same way their stopper would. A Vanessa
     * run reads no flag, so a withdrawal does not stop its client; {@code tasks/cancel} and
     * {@code stopTheClient} are what do.
     * </p>
     *
     * @param sessionId the session the withdrawal came from; a null one owns nothing
     * @param requestId the request it names
     * @param reason what to record as the cause
     * @return the runKey whose flag was raised, or <code>null</code> when nothing matched
     */
    public static String withdrawOwnedRun(String sessionId, Object requestId, String reason)
    {
        if (sessionId == null || requestId == null)
        {
            return null;
        }
        String named = String.valueOf(requestId);
        for (PendingWorkRegistry domain : domains())
        {
            for (Map.Entry<String, PendingEntry> each : domain.entries.entrySet())
            {
                PendingEntry entry = each.getValue();
                if (entry == null || entry.cancellation == null
                    || !sessionId.equals(entry.ownerSession) || !named.equals(entry.ownerRequest))
                {
                    continue;
                }
                entry.cancellation.cancel(reason);
                return each.getKey();
            }
        }
        return null;
    }

    /**
     * Every domain, in a fixed order.
     * <p>
     * A runKey is unique only within its domain, so anything holding a bare key - a task handle
     * handed to a client, for one - has to be able to find which domain issued it. One map lookup
     * per domain settles that, and the alternative (threading the domain through every layer that
     * only ever passes a key) buys nothing.
     * </p>
     * <p>
     * Every registry declared above belongs here. One that is left out still runs its work, and
     * still answers a poll made straight to its tool - but a bare key from it resolves to no
     * domain, so it never becomes a task.
     * </p>
     *
     * @return the registries, in declaration order
     */
    public static List<PendingWorkRegistry> domains()
    {
        return Collections.unmodifiableList(
            Arrays.asList(UPDATE, EXPORT, EXPORT_INFOBASE, SNAPSHOT, REFERENCES, IMPORT_BINARY,
                VANESSA, NAPARNIK, GENERIC, RETRIEVE, DEBUG_LAUNCH, YAXUNIT_LAUNCH, EXTENSION_CREATE));
    }

    /**
     * Finds the domain holding a key.
     *
     * @param runKey the key to look for, may be {@code null}
     * @return the registry that has it, or {@code null} when no domain does
     */
    public static PendingWorkRegistry domainOf(String runKey)
    {
        if (runKey == null || runKey.isEmpty())
        {
            return null;
        }
        for (PendingWorkRegistry registry : domains())
        {
            if (registry.get(runKey) != null)
            {
                return registry;
            }
        }
        return null;
    }

    /**
     * @return the human-readable domain name this registry was built with
     */
    public String domain()
    {
        return domainLabel;
    }

    /**
     * Returns the entry for the given key if present, or {@code null}. Used by
     * {@code retry} mode (the AI explicitly polls a previously-issued runKey).
     */
    public PendingEntry get(String runKey)
    {
        return entries.get(runKey);
    }

    /**
     * Removes an entry once the caller has consumed its result.
     */
    public void remove(String runKey)
    {
        entries.remove(runKey);
    }

    /** Number of tracked entries (running or completed-not-yet-collected), for diagnostics. */
    public int size()
    {
        return entries.size();
    }

    /**
     * Every entry still tracked, running or completed-not-yet-collected, of one kind of work.
     * <p>
     * One registry may carry more than one tool - UPDATE also carries pending
     * {@code edit_metadata} calls - and a read that cannot tell them apart answers questions about
     * one tool with work belonging to another. An entry whose kind was never set counts for every
     * kind, the way an entry without a subject counts for every subject: it cannot be told apart,
     * and hiding it would say less than is known.
     * </p>
     * <p>
     * A snapshot over a live map: an entry may complete or be evicted after the read. That is what
     * a status read reports, not an error.
     * </p>
     *
     * @param kind the kind of work; <code>null</code> or empty lists everything still tracked.
     * @return the entries, never <code>null</code>
     */
    public java.util.List<PendingEntry> trackedOf(String kind)
    {
        java.util.List<PendingEntry> tracked = new java.util.ArrayList<>();
        for (PendingEntry entry : entries.values())
        {
            if (kind == null || kind.isEmpty() || entry.workKind == null || kind.equals(entry.workKind))
            {
                tracked.add(entry);
            }
        }
        return tracked;
    }

    /**
     * Number of entries whose work is still running (not yet completed), for
     * diagnostics. Weakly consistent - a snapshot over a live map, which is fine
     * for a status read. Distinct from {@link #size()}, which also counts
     * completed results not yet collected.
     */
    public int runningCount()
    {
        int running = 0;
        for (PendingEntry entry : entries.values())
        {
            if (!entry.isDone())
            {
                running++;
            }
        }
        return running;
    }

    /**
     * Drops one entry, and only if it is still the one the caller was looking at.
     * <p>
     * Removing by key alone removed whatever was under it, which after a coalescing window is a
     * different run: a caller collecting a finished result deleted the entry a second caller had
     * just started, and that run then executed with nothing tracking it.
     * </p>
     *
     * @param runKey the key.
     * @param entry the entry the caller read; nothing happens when the key holds another.
     * @return whether that entry was the one removed
     */
    public boolean remove(String runKey, PendingEntry entry)
    {
        return runKey != null && entry != null && entries.remove(runKey, entry);
    }

    /**
     * Detaches a runKey: cancels the tracking future and drops the entry.
     * <p>
     * <b>Best-effort only.</b> A structural/FULL {@code update_database} runs
     * against a platform behaviour delegate that wraps a blocking 1C Designer-mode
     * process. {@link CompletableFuture#cancel} IGNORES {@code mayInterruptIfRunning}
     * - it never interrupts the worker thread. So this only detaches the tracking
     * future and stops the server from waiting on / caching the result; it is NOT
     * guaranteed to abort work already in progress (the update may keep running
     * and still commit, holding one executor slot until it returns naturally). Use
     * it to stop tracking a runaway or no-longer-wanted poll, not as a guaranteed
     * rollback.
     * <p>
     * A domain that has declared a stopper through {@link #stopsWith} is the exception: its work
     * is stopped as well, because it owns something it can stop. That is what a cancel arriving
     * as {@code tasks/cancel} goes through. The flag of the call that started the run is raised
     * either way, and what it reaches differs by domain: the walks of the generic analysis tools
     * and the reference walk read it through {@code WatchForCancel} and stop at their next
     * boundary, Naparnik polls it around its question, and the infobase export builds its own
     * {@code cancelled} supplier from it. A Vanessa run reads no flag at all - its client is
     * stopped through {@code stopTheClient}, which is what that domain's stopper is.
     * </p>
     * <p>
     * Until a running body leaves, a call with the same runKey is refused rather than started
     * again.
     *
     * @param runKey the key.
     * @return true if a tracked entry existed and was removed
     */
    public boolean cancel(String runKey)
    {
        return drop(runKey, true);
    }

    /**
     * Detaches a runKey without touching the work.
     * <p>
     * For a caller that has already stopped the work itself. Asking the stopper again would find
     * nothing, and anything the stopper does besides stopping would happen twice.
     * </p>
     *
     * @param runKey the key.
     * @return true if a tracked entry existed and was removed
     */
    public boolean detach(String runKey)
    {
        return drop(runKey, false);
    }

    /**
     * Drops an entry and completes its tracking future.
     *
     * @param runKey the key.
     * @param stopTheWork whether to ask the domain's stopper.
     * @return true if a tracked entry existed and was removed
     */
    private boolean drop(String runKey, boolean stopTheWork)
    {
        PendingEntry entry = entries.get(runKey);
        if (stopTheWork)
        {
            // Before the entry goes, so the flag is in the work's hands. Both halves of a cancel
            // belong together: a domain stopper can only stop what it owns - a client, a spawned
            // process - while the flag is what reaches whatever reads it, and the domains that
            // read it (see the registrations below) are most of them.
            raiseTheFlag(entry);
        }
        boolean known = dropEntry(runKey);
        if (stopTheWork)
        {
            // After the future, so work that has not begun is already stopped by then and the
            // stopper only has to deal with work that has. Asked even for an unknown key: the
            // tool's own cancel removes the entry first, and the client it owns still has to go.
            askTheStopper(runKey);
        }
        return known;
    }

    /**
     * Raises the flag of a run, when it has one and has not already left.
     *
     * @param entry the run, or {@code null} for a key nothing holds
     */
    private static void raiseTheFlag(PendingEntry entry)
    {
        if (entry != null && entry.cancellation != null && !entry.workHasLeft())
        {
            entry.cancellation.cancel(CANCEL_REASON);
        }
    }

    /** The reason a cancel through this registry writes on the call's flag. */
    private static final String CANCEL_REASON = "the run was cancelled"; //$NON-NLS-1$

    /**
     * @param runKey the key.
     * @return whether the key was known
     */
    private boolean dropEntry(String runKey)
    {
        PendingEntry entry = entries.get(runKey);
        if (entry == null)
        {
            return false;
        }
        // What this path always answered: the key was known. Whether the removal won is the
        // entry-naming path's question (see below). And by key the hold under the key is the
        // body's until the body leaves, whether or not the removal won.
        dropHeldEntry(runKey, entry, false);
        return true;
    }

    /**
     * As {@link #dropEntry(String)}, for a caller that names the entry it read rather than the
     * key.
     * <p>
     * A key is reused: a refusal collected by {@code await()} drops its entry, and the repeat call
     * starts another run under the same key. A task cancelling the run it was opened for has to
     * take THAT run away and leave the other one alone. So the entry is compared against the key
     * before anything is done to it, and the removal is by value: a run that takes the key in
     * between is neither dropped nor stopped, and the caller's own entry is the only one whose
     * future is ever touched.
     * </p>
     *
     * @param runKey the key.
     * @param entry the entry the caller read; nothing happens unless the key still holds it
     * @return whether that entry was the one removed
     */
    private boolean dropEntry(String runKey, PendingEntry entry)
    {
        if (entry == null || entries.get(runKey) != entry)
        {
            return false;
        }
        return dropHeldEntry(runKey, entry, true);
    }

    /**
     * Drops an entry the key holds, and completes its tracking future.
     * <p>
     * A body still executing keeps the key held: the run goes into {@link #stopping} BEFORE the
     * entry leaves {@link #entries}, so a repeat that has already passed {@link #getOrStart}'s
     * first read of the stopping map cannot slip between the two writes and come away with a
     * second copy of the work. The hold is laid only when nothing held the key for this entry
     * already - a drop that came first put it there, and it is that drop's to take away.
     * </p>
     * <p>
     * The removal is by value, and when it loses - the entry was collected or dropped by another
     * hand between the identity check and here - what becomes of the hold depends on how the
     * caller named the entry. By key ({@code cancel}, {@code detach},
     * {@link #cancelAndStop(String)}), the hold stays until the body leaves, as it always did: the
     * body still executes, and a repeat must not come away with a second copy of it. By entry (a
     * task cancelling the run it was opened for, see {@link #cancelAndStop(String, PendingEntry)}),
     * the hold this call laid is taken back: the key is no longer this entry's, and the task's own
     * cancel holds the key from new runs for its duration instead (see {@link #cancelling}).
     * Nothing else is touched: another run's hold stays.
     * </p>
     *
     * @param runKey the key, read to hold {@code entry}
     * @param entry the run to drop
     * @param theCallNamedTheEntry whether the caller named the entry rather than the key
     * @return whether this entry was the one removed
     */
    private boolean dropHeldEntry(String runKey, PendingEntry entry, boolean theCallNamedTheEntry)
    {
        if (entry.future != null && !entry.future.isDone())
        {
            entry.future.cancel(true);
        }
        boolean held = false;
        if (entry.workIsRunning())
        {
            PendingEntry detached = entry;
            held = stopping.putIfAbsent(runKey, detached) == null;
            // Runs at once when the body left in between, so the key is never held by a run that
            // is already gone.
            detached.attachWorkExit(() -> stopping.remove(runKey, detached));
        }
        boolean known = entries.remove(runKey, entry);
        if (!known && held && theCallNamedTheEntry)
        {
            // Lost the removal, and the caller named the entry: the key is no longer this
            // entry's, and the hold this call laid on its behalf is taken back. By key the hold
            // stays - the body still executes, and a repeat must not start a second copy of it.
            stopping.remove(runKey, entry);
        }
        // A test parks a repeat call here, after the entry has left the map and while the key
        // belongs to the body that has not left. Production leaves the gate unset.
        Runnable gate = afterEntryDetached;
        if (gate != null)
        {
            gate.run();
        }
        return known;
    }

    /**
     * What stopping a domain's work came to.
     * <p>
     * More than a yes or no, because asking a process to stop and its having stopped are
     * different facts, and a caller told the second when only the first happened will act as
     * though the work is done with whatever it was holding. A platform process that was never
     * launched is a third fact: there was no process to stop, and it wrote nothing.
     * </p>
     */
    public enum StopOutcome
    {
        /** There was nothing running to stop. */
        NOTHING_TO_STOP,
        /** The work is stopped. */
        STOPPED,
        /** It was told to stop and had not stopped. */
        STILL_RUNNING,
        /**
         * The run was stopped before it launched its platform process, so that process never
         * started. The run's own cleanup may still be finishing.
         */
        PREVENTED
    }

    /**
     * Declares what stops this domain's work.
     *
     * @param stopper given a runKey, stops that run's work and reports what that came to.
     */
    public void stopsWith(Function<String, StopOutcome> stopper)
    {
        this.stopper = stopper;
    }

    /**
     * What this domain declares as its stopper, so a caller that replaces it can hand it back.
     * <p>
     * A domain declares its stopper once, and a test that installs one of its own over the
     * declaration has to restore it rather than clear it: the registries are singletons shared by
     * the whole suite, and a cleared one leaves every later test reading a domain that stops
     * nothing.
     * </p>
     *
     * @return what {@link #stopsWith} was last given, or {@code null} when none is declared
     */
    Function<String, StopOutcome> stopper()
    {
        return stopper;
    }

    /**
     * Asks the domain's stopper to stop a run, when the domain has one.
     *
     * @param runKey the key.
     * @return what the stopper reported, or {@link StopOutcome#NOTHING_TO_STOP} when the domain
     *         declares none
     */
    private StopOutcome askTheStopper(String runKey)
    {
        Function<String, StopOutcome> stopsIt = stopper;
        if (stopsIt == null)
        {
            return StopOutcome.NOTHING_TO_STOP;
        }
        StopOutcome outcome = stopsIt.apply(runKey);
        return outcome == null ? StopOutcome.NOTHING_TO_STOP : outcome;
    }

    /**
     * Detaches a runKey, raises the flag of the call that started the run, asks the domain to stop
     * the work, and reports what stopping came to.
     * <p>
     * The flag goes up before the entry does. A run that answered Pending outlives the call that
     * started it, and raising the flag afterwards reaches the entry rather than the work: what a
     * cancel through the task interface can stop beyond the entry - a client, a spawned process -
     * is the domain stopper's business, and the walks that read the flag are this one's.
     * </p>
     * <p>
     * {@link StopOutcome#STOPPED} is answered only when the body has actually left, so the caller
     * reading it as "the work is done" is right to. The key stays held until then: a call with the
     * same arguments computes the same runKey, and a second copy of a run still executing is what
     * this whole path exists to prevent (see {@link #getOrStart(String, Function)}).
     * </p>
     *
     * @param runKey the key.
     * @return {@link StopOutcome#STOPPED} when the run's work is no longer executing,
     *         {@link StopOutcome#PREVENTED} when the domain stopped it before it launched its
     *         platform process, {@link StopOutcome#STILL_RUNNING} when it was told to stop and had
     *         not stopped, and {@link StopOutcome#NOTHING_TO_STOP} when no run was live
     */
    public StopOutcome cancelAndStop(String runKey)
    {
        PendingEntry entry = entries.get(runKey);
        boolean wasRunning = entry != null && !entry.isDone();
        // Before the entry goes: an entry that has left the registry no longer names the work, and
        // the flag is the only channel most of these domains have.
        raiseTheFlag(entry);
        dropEntry(runKey);
        return stopWhatRemains(runKey, entry, wasRunning);
    }

    /**
     * As {@link #cancelAndStop(String)}, for a caller that names the entry it read rather than the
     * key.
     * <p>
     * The flag is raised on that entry, whatever the key holds now: it is the entry's own, and a
     * run that has left the registry can still be reached through nothing else. The entry is then
     * taken from the key only while the key still holds it (see {@link #dropEntry(String,
     * PendingEntry)}). When it does not - the entry was collected, detached or replaced, and the
     * key names another run - that other run is left alone entirely, the stopper included: asked by
     * key, it would find the other run's client or process. Nothing is answered but
     * {@link StopOutcome#NOTHING_TO_STOP}.
     * </p>
     * <p>
     * From the first look at the key until the stopper has answered, the key is held from new runs
     * (see {@link #cancelling}). So the entry the identity check passed is the one the removal
     * takes unless another hand collected it first - and then the hold the drop laid is taken back
     * and no stopper is asked - and the run the stopper finds under the key, if any, is the one
     * that was cancelled. A second look at the key would not do: between it and the stopper the
     * old body may leave and another run take the key while the stopper is at work.
     * </p>
     *
     * @param runKey the key.
     * @param entry the run the caller read and means to stop, or {@code null} when it found none
     * @return what {@link #cancelAndStop(String)} answers for a run that was taken from the key,
     *         and {@link StopOutcome#NOTHING_TO_STOP} when the key held another run or nothing
     */
    public StopOutcome cancelAndStop(String runKey, PendingEntry entry)
    {
        if (entry == null)
        {
            return StopOutcome.NOTHING_TO_STOP;
        }
        // No new run takes the key from here until the stopper has answered: asked by the key,
        // it would find that run and stop it in this entry's place. A count, so a second cancel
        // of the key does not free it under this one.
        beginCancelling(runKey);
        try
        {
            boolean wasRunning = !entry.isDone();
            raiseTheFlag(entry);
            if (!dropEntry(runKey, entry))
            {
                return StopOutcome.NOTHING_TO_STOP;
            }
            return stopWhatRemains(runKey, entry, wasRunning);
        }
        finally
        {
            endCancelling(runKey);
        }
    }

    /** Whether a cancel-and-stop of the key is in progress. */
    private boolean isBeingCancelled(String runKey)
    {
        return cancelling.containsKey(runKey);
    }

    /** Holds the key from new runs for one cancel-and-stop. */
    private void beginCancelling(String runKey)
    {
        cancelling.compute(runKey, (k, holding) -> holding == null ? Integer.valueOf(1) : holding + 1);
    }

    /** Releases the hold one cancel-and-stop laid, once the last of them on the key has ended. */
    private void endCancelling(String runKey)
    {
        cancelling.compute(runKey, (k, holding) -> holding == null || holding <= 1 ? null : holding - 1);
    }

    /**
     * What stopping came to once the entry has left the key: the domain's stopper is asked, and
     * a run that was live is waited on for its body to leave.
     *
     * @param runKey the key the entry was dropped from
     * @param entry the run that was dropped, or {@code null} when the key held nothing
     * @param wasRunning whether that run had not finished when the cancel began
     * @return what the stopper reported, or whether the body left
     */
    private StopOutcome stopWhatRemains(String runKey, PendingEntry entry, boolean wasRunning)
    {
        StopOutcome told = askTheStopper(runKey);
        if (told == StopOutcome.STOPPED)
        {
            return StopOutcome.STOPPED;
        }
        if (told == StopOutcome.PREVENTED)
        {
            // No platform process was launched. The body is still given its wait, so what it
            // opened before the boundary is usually closed by the time the caller reads this.
            if (wasRunning)
            {
                awaitTheRunsExit(entry);
            }
            return StopOutcome.PREVENTED;
        }
        if (!wasRunning)
        {
            // No run was live. What the stopper found under this key - a client, a process - is
            // still its own answer, and NOTHING_TO_STOP is not a better one.
            return told;
        }
        // The flag is up and the key is held. Whether the work left is the only question left.
        return awaitTheRunsExit(entry);
    }

    /**
     * Waits for a run's body to leave, after its flag has been raised, up to {@link #flagStopWaitMs}.
     * <p>
     * A body that had not begun was stopped by the cancelled tracking future alone and has already
     * left. A run started outside a call has no flag, so nothing was raised and it is reported as
     * still running rather than waited on.
     * </p>
     *
     * @param entry the run, already dropped from the registry
     * @return {@link StopOutcome#STOPPED} when the body had left or left within the wait,
     *         {@link StopOutcome#STILL_RUNNING} when it was still executing after it
     */
    private static StopOutcome awaitTheRunsExit(PendingEntry entry)
    {
        if (entry.workHasLeft())
        {
            return StopOutcome.STOPPED;
        }
        if (entry.cancellation == null)
        {
            return StopOutcome.STILL_RUNNING;
        }
        java.util.concurrent.CountDownLatch left = new java.util.concurrent.CountDownLatch(1);
        entry.attachWorkExit(left::countDown);
        try
        {
            return left.await(flagStopWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                ? StopOutcome.STOPPED : StopOutcome.STILL_RUNNING;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return StopOutcome.STILL_RUNNING;
        }
    }

    /**
     * Stops a run in a domain whose work reads the call's flag, and reports it as still running
     * while the body is.
     * <p>
     * The flag is raised and nothing else: the walks that read it through {@code WatchForCancel},
     * and the reference walk that reads it in its own loop, stop at their next boundary, and no
     * thread is interrupted where it stands.
     * </p>
     *
     * @param runKey the key a cancel was asked for
     * @return {@link StopOutcome#STILL_RUNNING} while the body executes, otherwise
     *         {@link StopOutcome#NOTHING_TO_STOP}
     */
    private StopOutcome stopThroughTheFlag(String runKey)
    {
        PendingEntry running = stopping.get(runKey);
        if (running == null || !running.workIsRunning())
        {
            return StopOutcome.NOTHING_TO_STOP;
        }
        raiseTheFlag(running);
        return StopOutcome.STILL_RUNNING;
    }

    /**
     * Stops a run in a domain whose work crosses a launch boundary this side cannot pull it back
     * over, and reports which side of that boundary the cancel found it on.
     * <p>
     * Before the boundary the raised flag keeps the launch from starting: the body reads
     * {@link PendingEntry#claimTheLaunch()} just before it and answers cancelled instead. Past it
     * the work is inside a blocking platform call - a Designer-mode update, an EDT build of an
     * external object, a Configurator process importing a binary - and nothing here can promise
     * that it was killed.
     * </p>
     * <p>
     * Either way the answer while the body is executing is {@link StopOutcome#STILL_RUNNING}:
     * raising the flag only asks, and {@link StopOutcome#STOPPED} is answered by the caller that
     * waited for the body to leave (see {@link #cancelAndStop}), never ahead of the exit. The
     * launch claim and the flag read share one lock, so a body the flag reached before its claim
     * refuses the launch and leaves shortly; a body already past the boundary settles the answer
     * when the platform call returns.
     * </p>
     *
     * @param runKey the key a cancel was asked for
     * @return {@link StopOutcome#STILL_RUNNING} while the body is executing,
     *         {@link StopOutcome#NOTHING_TO_STOP} when no body is
     */
    private StopOutcome stopAtTheLaunchBoundary(String runKey)
    {
        PendingEntry running = stopping.get(runKey);
        if (running == null || !running.workIsRunning())
        {
            return StopOutcome.NOTHING_TO_STOP;
        }
        raiseTheFlag(running);
        return StopOutcome.STILL_RUNNING;
    }

    /**
     * Whether this domain has a run executing or waiting to.
     * <p>
     * Weakly consistent, like the other reads over the live map. A domain that takes one run at a
     * time uses it to refuse a second submission rather than queue it: queued time counts against
     * the entry's own lifetime, so a run accepted behind a long one can expire before it begins.
     * </p>
     *
     * @return whether any entry has not completed
     */
    public boolean isBusy()
    {
        for (PendingEntry entry : entries.values())
        {
            if (entry.completedAt == 0)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The keys of the runs that have not finished.
     * <p>
     * A key belongs to one run and is handed to its caller with the Pending answer. A caller that
     * never received it - it went away while waiting - leaves a run nobody can name, and a domain
     * that takes one run at a time is then held by something unaddressable. This is how a refusal
     * says which key it is refusing on behalf of.
     * </p>
     *
     * @return the unfinished keys, in no particular order; never null
     */
    public List<String> unfinishedKeys()
    {
        List<String> keys = new java.util.ArrayList<>();
        for (Map.Entry<String, PendingEntry> entry : entries.entrySet())
        {
            if (entry.getValue().completedAt == 0)
            {
                keys.add(entry.getKey());
            }
        }
        return keys;
    }

    /**
     * Whether cancelling in this domain stops the work rather than only the waiting.
     * <p>
     * Read off the declared stopper, which is a statement about the domain rather than about one
     * run: {@code GENERIC}, {@code REFERENCES}, {@code UPDATE}, {@code EXPORT} and
     * {@code IMPORT_BINARY} answer true through the flag they raise, and the domains that own a
     * client or a process - {@code VANESSA}, {@code NAPARNIK}, {@code EXPORT_INFOBASE} - through
     * that. It is not a promise that a particular run has stopped: what a cancel came to is
     * {@link #cancelAndStop(String)}'s answer.
     * </p>
     *
     * @return whether a cancel in this domain reaches the work itself
     */
    public boolean stopsItsWork()
    {
        return stopper != null;
    }

    /**
     * @return how long a never-completed entry is kept, in milliseconds
     */
    public long abandonedTtlMs()
    {
        return abandonedTtlMs;
    }

    /**
     * Stops tracking every run still going for one subject, without needing a runKey.
     * <p>
     * A finished result that nobody has collected is LEFT ALONE. It carries the error text of a
     * failed run, and that text is the whole reason a caller comes back for it; dropping it here
     * to make a counter look tidy would destroy the one thing worth keeping.
     * </p>
     * <p>
     * Like {@link #cancel}, this detaches tracking and does not stop the work. The platform call
     * carries on and still holds the infobase; what it holds is readable from
     * {@code MonopolyLock.outstandingHere}.
     * </p>
     * <p>
     * The key goes with the work it named: a run whose body is still executing is held in
     * {@link #stopping} until the body leaves, so a repeat under the same key is refused rather
     * than started as a second writer into the same work.
     * </p>
     *
     * @param subject what the runs are about; nothing happens when it is null or empty.
     * @return how many runs stopped being tracked
     */
    public int stopTrackingFor(String subject)
    {
        if (subject == null || subject.isEmpty())
        {
            return 0;
        }
        int stopped = 0;
        Iterator<Map.Entry<String, PendingEntry>> it = entries.entrySet().iterator();
        while (it.hasNext())
        {
            Map.Entry<String, PendingEntry> tracked = it.next();
            String runKey = tracked.getKey();
            PendingEntry entry = tracked.getValue();
            if (!subject.equals(entry.subject) || entry.completedAt > 0)
            {
                continue;
            }
            if (entry.future == null || entry.future.isDone() || !entry.future.cancel(true))
            {
                // Removed only when the cancellation actually won. A run that finished between
                // the check and the call has a result waiting, and this method promises to keep it.
                continue;
            }
            if (entry.workIsRunning())
            {
                // The platform call carries on, and the key stays with it until its body leaves.
                stopping.put(runKey, entry);
                entry.attachWorkExit(() -> stopping.remove(runKey, entry));
            }
            it.remove();
            stopped++;
        }
        return stopped;
    }

    /**
     * Evicts entries past their TTL.
     * <p>
     * A run whose body is still executing is never evicted, however long it has been going. The
     * abandoned-TTL answers for a run nobody is coming back for - one whose caller left while the
     * work waited to begin - and a run that is executing is not that: its result is what a repeat
     * call collects, and dropping the entry loses that result and lets the repeat start a second
     * copy of work that the first copy is still doing. Work with a duration the server cannot bound
     * (a FULL infobase update, a large metadata batch) reaches this TTL; evicting it there is the
     * defect this guard exists for.
     * </p>
     * <p>
     * The eviction of a run that never began is decided by
     * {@link PendingEntry#settleIfWorkNeverBegan()}: the settle and the supplier's claim of the
     * start are one critical section on the entry's work-life lock, so an entry the settle wins
     * can never run its body, and a claim that landed first keeps the entry tracked. A body still
     * executing, and a body whose exit outran the recording of its result, make the settle lose
     * as well, so neither is evicted.
     * </p>
     */
    public void pruneExpired()
    {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PendingEntry>> it = entries.entrySet().iterator();
        while (it.hasNext())
        {
            Map.Entry<String, PendingEntry> e = it.next();
            PendingEntry entry = e.getValue();
            long completedTtl = entry.oversized ? COMPLETED_TTL_OVERSIZED_MS : COMPLETED_TTL_MS;
            if (entry.completedAt > 0 && now - entry.completedAt > completedTtl)
            {
                it.remove();
            }
            else if (entry.completedAt == 0
                && now - (entry.beganAt > 0 ? entry.beganAt : entry.startedAt) > abandonedTtlMs)
            {
                // A test lands a claim of the start exactly here, in the window between the TTL
                // match and the decision. Production leaves the gate unset.
                java.util.function.Consumer<PendingEntry> gate = beforeAbandonedEviction;
                if (gate != null)
                {
                    gate.accept(entry);
                }
                if (!entry.settleIfWorkNeverBegan())
                {
                    continue;
                }
                if (entry.future != null && !entry.future.isDone())
                {
                    entry.future.cancel(true);
                }
                it.remove();
            }
        }
    }

    /**
     * Computes a stable runKey from the given parts: SHA-256 (64-bit hex prefix)
     * of the parts joined by {@code '|'}. Nulls fold to empty. An identical
     * re-issue coalesces onto the same future. Callers pass their own canonical
     * parameter set (booleans/ints via {@link String#valueOf}); the key only has
     * to be unique within one domain's registry instance.
     */
    public static String computeRunKey(String... parts)
    {
        StringBuilder sb = new StringBuilder();
        for (String p : parts)
        {
            if (sb.length() > 0)
            {
                sb.append('|');
            }
            sb.append(p == null ? "" : p); //$NON-NLS-1$
        }
        return sha256(sb.toString());
    }

    private static String sha256(String input)
    {
        try
        {
            MessageDigest md = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
            byte[] digest = md.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest)
            {
                hex.append(String.format("%02x", b & 0xFF)); //$NON-NLS-1$
            }
            return hex.substring(0, 16); // 64-bit prefix is plenty for our scale
        }
        catch (NoSuchAlgorithmException e)
        {
            // Should never happen on standard JDK
            return Integer.toHexString(input.hashCode());
        }
    }

    /**
     * What a caller gets when the work threw instead of answering.
     * <p>
     * A structured refusal, not the sentence {@code "Error: " + message} this used to return. That
     * sentence was the tool's entire result: nothing downstream could tell a failure from an
     * answer that happened to start with the word, the response carried no {@code success:false}
     * for anything reading the structured channel, and a message-less exception - which is most of
     * them - produced "Error: null".
     * </p>
     * <p>
     * The exception type is named as well as its message, for the same reason it is named
     * everywhere else here: the type is what says where to look when the message says nothing.
     * </p>
     *
     * @param t what was thrown; may be a completion wrapper.
     * @param runKey the run it belonged to, so the answer can be tied back to the request.
     * @return the failure as a tool result
     */
    private static String failed(Throwable t, String runKey)
    {
        Throwable cause = t instanceof java.util.concurrent.CompletionException && t.getCause() != null
            ? t.getCause() : t;
        String message = cause == null ? null : cause.getMessage();
        String named = cause == null ? "the work failed without saying how" //$NON-NLS-1$
            : (message == null || message.isEmpty() ? cause.getClass().getName()
                : cause.getClass().getSimpleName() + ": " + message); //$NON-NLS-1$
        return ru.aiedt.mcp.server.wire.ToolResult.error(named)
            .put("runKey", runKey) //$NON-NLS-1$
            .put("failedInBackground", true) //$NON-NLS-1$
            .toJson();
    }

    /**
     * Finds the typed argument refusal in what a worker threw, unwrapping the completion wrapper.
     *
     * @param t what was thrown; may be <code>null</code>
     * @return the refusal, or <code>null</code> when the failure is of another kind
     */
    private static ArgumentValueRefusedException argumentRefusal(Throwable t)
    {
        Throwable cause = t;
        while (cause != null)
        {
            if (cause instanceof ArgumentValueRefusedException)
            {
                return (ArgumentValueRefusedException)cause;
            }
            cause = cause.getCause();
        }
        return null;
    }

    /**
     * Per-runKey state for the registry.
     */
    public static final class PendingEntry
    {
        public final String runKey;

        /**
         * When the run was submitted, written once at construction.
         * <p>
         * Writable rather than final so a test can backdate it, the way it backdates
         * {@link #beganAt} and {@link #completedAt}: the abandoned-TTL paths are only reachable
         * from a test through an entry that reads as past its TTL, and no clock in the suite runs
         * for half an hour.
         * </p>
         */
        public volatile long startedAt = System.currentTimeMillis();

        /**
         * When the work actually began, or 0 while it is still waiting for a worker.
         * <p>
         * Abandonment means running too long, not waiting too long. Counting from submission made
         * a run that queued behind a long one look abandoned while it was still executing, and
         * pruning it cancels a future that reaches nothing already running - so the work carried
         * on with its entry gone and nobody able to reach it.
         * </p>
         */
        public volatile long beganAt;
        public CompletableFuture<String> future;
        /** Cached result once the future completes. */
        public volatile String cachedResult;

        /**
         * The typed argument refusal the work threw, kept so an awaiting caller meets the call's
         * own refusal - not a {@code failedInBackground} result naming the exception class.
         */
        private volatile ArgumentValueRefusedException argumentRefusal;

        /**
         * The registry this entry belongs to, so an awaited refusal can clear its record.
         * <p>
         * Read as well by a task cancelling the run it was opened for: the entry may have left
         * the registry and the key may name another run, so the domain is asked of the entry.
         * </p>
         */
        PendingWorkRegistry owner;
        /** Set when the cached result exceeds the oversized threshold (short TTL). */
        public volatile boolean oversized;
        public volatile long completedAt;
        /**
         * What the run has finished so far, for a caller that is still waiting.
         * <p>
         * A run that outlives the soft timeout answers Pending, and until this field existed that
         * answer carried the elapsed milliseconds and nothing else: the caller could not tell a run
         * that had applied five of six operations from one that had applied none. Work with steps
         * publishes a line here after each; work without steps leaves it null and the answer is
         * unchanged.
         * </p>
         */
        public volatile String progressNote;

        /**
         * The scope the work runs under, held where it outlives the request that started the run.
         * <p>
         * A run that answers Pending continues after its exchange is closed. The scope is what the
         * work re-enters on the executor thread: its cancellation flag is what a withdrawal raises,
         * and its heavy-permit ticket is what a nested heavy call inside the work inherits. Null
         * when the work was started outside a tool call.
         * </p>
         */
        public volatile ToolCallScope scope;

        /**
         * The name a call must declare, through {@code IMcpTool.resumes}, to poll this run.
         * <p>
         * A live {@code runKey} exempts a call from the heavy-tool gates only when that call
         * declares this name for this entry's domain. The name is whoever actually polls - for a
         * metadata batch that is {@code edit_metadata}, not the heavy operation the batch may
         * carry. A matching route is not a declaration.
         * </p>
         */
        public volatile String startedBy;

        /**
         * Coordinates the work's begin and exit with a permit handed over mid-run, so the permit
         * is returned exactly once whichever of the two arrives first.
         */
        private final Object workLife = new Object();

        private boolean workBegan;

        private boolean workExitSettled;

        private final List<Runnable> onWorkExit = new java.util.ArrayList<>(2);

        /**
         * Whether the work passed the boundary past which this side cannot pull it out.
         * <p>
         * Written by {@link #claimTheLaunch()} once the flag has been read and found clear, read by
         * the domain's stopper. The two happen under this lock, so a cancel that raised the flag
         * after a claim observes the claim; a cancel that raised it before one is observed by the
         * claimant, which then refuses. There is no window in which a body enters the launch after
         * a cancel and the stopper still reports the run as stoppable.
         * </p>
         */
        private final Object launchLife = new Object();

        private boolean launched;

        /**
         * The flag the work watches, held where it outlives the request that started the run.
         * <p>
         * A run that answers Pending continues after its exchange is closed, and the flag belonged
         * to that exchange's call: a withdrawal arriving afterwards found nothing to raise. Null
         * when the work was started outside a tool call.
         * </p>
         */
        public volatile ru.aiedt.mcp.server.support.ToolCallScope.Cancellation cancellation;

        /** The session that started the run; only a withdrawal from it stops the work. */
        public volatile String ownerSession;

        /** The request that started the run, as a withdrawal names it. */
        public volatile String ownerRequest;

        /**
         * What the run is about, for a caller that has no runKey.
         * <p>
         * A refused call never returns one, which left the only exit addressed by something the
         * caller could not obtain. Set by whoever starts the work; null leaves the entry
         * unaddressable this way, exactly as before.
         * </p>
         */
        public volatile String subject;

        /**
         * The kind of work, when two tools share one registry.
         * <p>
         * The UPDATE registry also carries pending {@code edit_metadata} calls, and a key answers
         * the wrong question when it can belong to either: the status read of an update would name
         * a metadata write as an update, and a key handed back would resume work the caller never
         * started. Set by whoever starts the work; null counts as a match for a kind-filtered
         * query, the same way a null subject leaves an entry unaddressable by subject.
         * </p>
         */
        public volatile String workKind;

        /**
         * The client {@code operationId} the call that started the run was keyed by, when it
         * carried one.
         * <p>
         * Written by the starter. A poll by {@code runKey} alone - no key of its own - is answered
         * under this one, so that the result a repeat of the key looks for is where the store keeps
         * it once the poll has consumed the run. A call under another key derives another runKey
         * wherever the key is part of the call identity, so an entry coalesced onto always shares
         * it; {@code null} for a run started by an unkeyed call.
         * </p>
         */
        public volatile String operationId;

        PendingEntry(String runKey)
        {
            this.runKey = runKey;
        }

        /**
         * Waits up to the given milliseconds for the future to complete. Returns
         * the cached result when ready, or {@code null} on timeout.
         */
        public String await(long timeoutMs)
        {
            ArgumentValueRefusedException refused = argumentRefusal;
            if (refused != null)
            {
                throw removeOnRefusal(refused);
            }
            if (cachedResult != null)
            {
                // The worker sets argumentRefusal before its return value settles cachedResult.
                // Re-read it here so a refusal published between the first read and this one is
                // still thrown and its entry dropped, not returned as an ordinary answer.
                refused = argumentRefusal;
                if (refused != null)
                {
                    throw removeOnRefusal(refused);
                }
                return cachedResult;
            }
            try
            {
                String result = future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                refused = argumentRefusal;
                if (refused != null)
                {
                    throw removeOnRefusal(refused);
                }
                return result;
            }
            catch (java.util.concurrent.TimeoutException timeout)
            {
                return null;
            }
            catch (Exception e)
            {
                refused = argumentRefusal(e);
                if (refused != null)
                {
                    argumentRefusal = refused;
                    throw removeOnRefusal(refused);
                }
                // Same shape as a failure raised inside the work. Waiting for it and running it
                // are two ways to meet the same exception, and answering them differently made
                // the caller's handling depend on which one happened to reach it first.
                return failed(e, runKey);
            }
        }

        /**
         * Drops this entry from its registry before a typed argument refusal is thrown to the
         * caller, so the consumed run does not linger as a failed task or a cached failure.
         *
         * @param refused the refusal to throw
         * @return the same refusal
         */
        private ArgumentValueRefusedException removeOnRefusal(ArgumentValueRefusedException refused)
        {
            PendingWorkRegistry owning = owner;
            if (owning != null)
            {
                owning.remove(runKey, this);
            }
            return refused;
        }

        public boolean isDone()
        {
            return cachedResult != null || (future != null && future.isDone());
        }

        /**
         * Whether the body has left the executor, or was settled as never having begun.
         * <p>
         * The tracking future is a different fact. A cancel or a detach completes it while a
         * body that already claimed its start keeps running, so {@link #isDone()} is then true
         * for work that still holds the session. A permit follows this, not the future.
         * </p>
         *
         * @return {@code true} once {@link #workExited()} or {@link #settleIfWorkNeverBegan()}
         *         has settled the run
         */
        boolean workHasLeft()
        {
            synchronized (workLife)
            {
                return workExitSettled;
            }
        }

        /**
         * Whether the body has claimed its start and not yet left.
         *
         * @return {@code true} while the work is executing
         */
        boolean workIsRunning()
        {
            synchronized (workLife)
            {
                return workBegan && !workExitSettled;
            }
        }

        /**
         * Asks to pass the boundary beyond which this run's work cannot be pulled out of, and
         * answers whether it may.
         * <p>
         * Work that spawns a platform process or enters a blocking platform call asks here first,
         * because from inside one of those there is nothing on this side that can stop it. A cancel
         * arriving earlier raised the call's flag, so this answers {@code false} and the body
         * returns a cancelled answer without starting something nothing can stop - which is what
         * makes such a cancel come to a stop rather than to a request the work never answered.
         * </p>
         * <p>
         * A run started outside a tool call has no flag, and answers {@code true}: there is nothing
         * that could have told it to stop.
         * </p>
         *
         * @return {@code true} when the body may enter the launch
         */
        public boolean claimTheLaunch()
        {
            synchronized (launchLife)
            {
                if (cancellation != null && cancellation.isCancelled())
                {
                    return false;
                }
                launched = true;
                return true;
            }
        }

        /**
         * Whether the run passed that boundary and the work it guards is still executing.
         * <p>
         * Read by a domain's stopper: past the boundary the honest answer is that the work was told
         * to stop and had not, and the run's own exit is what settles it later.
         * </p>
         *
         * @return {@code true} while the launch is in progress
         */
        public boolean hasLaunched()
        {
            boolean went;
            // Read under its own lock, then the work's life outside it: the two locks are never
            // held together, so nothing here can deadlock against a work exit.
            synchronized (launchLife)
            {
                went = launched;
            }
            return went && !workHasLeft();
        }

        /**
         * An entry that answers at once and runs nothing: what a call receives when its key is held
         * by a cancelled run that is still stopping. It is not tracked by any registry.
         *
         * @param runKey the key the call asked for
         * @param answer the answer, a tool result
         * @return a completed entry whose work counts as never begun
         */
        static PendingEntry refused(String runKey, String answer)
        {
            PendingEntry entry = new PendingEntry(runKey);
            entry.future = CompletableFuture.completedFuture(answer);
            entry.cachedResult = answer;
            entry.completedAt = System.currentTimeMillis();
            entry.settleIfWorkNeverBegan();
            return entry;
        }

        /**
         * Marks the body as begun, or refuses when a cancel already settled this run.
         * <p>
         * The decision and the mark are one critical section with
         * {@link #settleIfWorkNeverBegan()}. A supplier that loses the race leaves without
         * running, so a permit handed to the entry cannot come back while the body is still
         * alive - the body is not alive.
         * </p>
         *
         * @return {@code false} when the body must not run
         */
        boolean claimWorkStart()
        {
            synchronized (workLife)
            {
                if (workExitSettled)
                {
                    return false;
                }
                beganAt = System.currentTimeMillis();
                workBegan = true;
                return true;
            }
        }

        /**
         * Hands a permit release to the work's own exit.
         * <p>
         * The release runs when the body leaves the executor - in success, in failure, or after a
         * cancel that could not reach it - and never on the tracking future's completion alone,
         * which a cancel moves while the body still runs.
         * </p>
         *
         * @param release what returns the permit; runs immediately when the work already left
         */
        public void attachWorkExit(Runnable release)
        {
            boolean settled;
            synchronized (workLife)
            {
                settled = workExitSettled;
                if (!settled)
                {
                    onWorkExit.add(release);
                }
            }
            if (settled)
            {
                release.run();
            }
        }

        /**
         * The body's exit: settles the work-life door and returns every permit handed to it.
         * <p>
         * Called from the executor body's {@code finally} - the one place that knows the work
         * stopped consuming the session's resources.
         * </p>
         */
        void workExited()
        {
            for (Runnable release : settleWorkExit())
            {
                release.run();
            }
        }

        /**
         * Settles the door for a future that completed without its body ever running, so a permit
         * transferred to a run cancelled before it began does not wait on an exit that never
         * comes.
         * <p>
         * The check and the settlement are the same critical section as {@link #claimWorkStart()}.
         * A supplier that has not claimed yet either observes the settlement and does not run, or
         * claims first and this method leaves the permit for the body's own exit.
         * </p>
         *
         * @return whether this call settled the run as never begun - {@code false} when the body
         *         had claimed its start or the run was settled already
         */
        boolean settleIfWorkNeverBegan()
        {
            List<Runnable> releases = null;
            synchronized (workLife)
            {
                if (workBegan || workExitSettled)
                {
                    return false;
                }
                workExitSettled = true;
                if (!onWorkExit.isEmpty())
                {
                    releases = new java.util.ArrayList<>(onWorkExit);
                    onWorkExit.clear();
                }
            }
            if (releases == null)
            {
                return true;
            }
            for (Runnable release : releases)
            {
                release.run();
            }
            return true;
        }

        /**
         * Whether {@code name} is the starter this run was stamped with.
         * <p>
         * The road asks this only after the call has declared that it resumes that starter. A
         * matching route is not a declaration, and this method does not treat one as such.
         * </p>
         *
         * @param name the starter a call declared, or the tool the road's generic wrapper runs by
         *            its own name; may be {@code null}
         * @return {@code true} when this run was started under that name
         */
        public boolean resumableBy(String name)
        {
            return name != null && name.equals(startedBy);
        }

        /**
         * Raises the flag of the call that started this run and tells whether a write of the run
         * was ahead of it on the EDT UI thread - one step with that write's claim, so a cancel and
         * a start are decided one before the other.
         * <p>
         * Read off the scope the run re-enters and the call it carries: {@code UiSync.write} claims
         * the start on that call under the same flag, and the claim is never released, so a write
         * that claimed is past the point where anything on this side can keep it from landing. A
         * run started outside a call has no flag to raise and nothing that could have claimed; it
         * answers that no write started, and the ordinary cancel applies.
         * </p>
         *
         * @return whether a write of this run had already claimed its start
         */
        public boolean cancelReportingStartedWrite()
        {
            if (this.cancellation == null)
            {
                return false;
            }
            ToolCallScope scope = this.scope;
            ru.aiedt.mcp.server.RunningToolCall call = scope == null ? null : scope.runningCall();
            return this.cancellation.cancelReportingStartedWrite(call, CANCEL_REASON);
        }

        private List<Runnable> settleWorkExit()
        {
            synchronized (workLife)
            {
                if (workExitSettled)
                {
                    return Collections.emptyList();
                }
                workExitSettled = true;
                if (onWorkExit.isEmpty())
                {
                    return Collections.emptyList();
                }
                List<Runnable> toRun = new java.util.ArrayList<>(onWorkExit);
                onWorkExit.clear();
                return toRun;
            }
        }

        public long elapsedMs()
        {
            long end = completedAt > 0 ? completedAt : System.currentTimeMillis();
            return end - startedAt;
        }

        /**
         * How long the body has been executing, for an answer that names it.
         * <p>
         * Distinct from {@link #elapsedMs()}, which counts from the submission: a run queued
         * behind another has elapsed time and no body time, and a caller repeating into a key
         * whose body is holding it is told how long that body has been running.
         * </p>
         *
         * @return milliseconds since the body claimed its start, frozen at completion; 0 while it
         *         has not begun
         */
        public long bodyRunningMs()
        {
            long from = beganAt;
            if (from == 0)
            {
                return 0L;
            }
            long end = completedAt > 0 ? completedAt : System.currentTimeMillis();
            return Math.max(0L, end - from);
        }
    }
}
