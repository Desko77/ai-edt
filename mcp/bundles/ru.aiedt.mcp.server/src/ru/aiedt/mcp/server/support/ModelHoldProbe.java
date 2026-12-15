/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.bm.core.BmPlatform;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;

import ru.aiedt.mcp.server.Activator;

/**
 * Reads EDT's transaction layer without entering it and without disturbing a holder.
 * <p>
 * The question is "is the model free right now, and if not, who holds it". The answer is assembled
 * from the platform's own per-thread transaction registry: one entry per thread that has a
 * transaction bound, with the flag that tells a read from a write. Nothing here begins a
 * transaction, executes a BM task, or takes a model lock, so the call cannot queue behind the
 * holder it is asked about.
 * </p>
 * <p>
 * <b>Why the registry, and not the published per-thread accessor.</b>
 * {@code IBmEngine.getBoundTransaction(Thread)} looks like the right method and is not: for every
 * namespace it answers with a facade object it creates on first demand and stores inside the
 * owner's transaction handle, in a plain {@code HashMap} that only the owning thread writes. Asking
 * a thread that is writing at that moment is therefore a second writer into a structure the
 * platform never expected to have one - a diagnostic that can corrupt what it was asked to explain.
 * The registry itself is a {@code ConcurrentHashMap} read by the platform for exactly this
 * question; iterating it is weakly consistent, safe alongside its owner's writes, and changes
 * nothing. It is reached by name because no public accessor exposes it, and the reach is confined
 * to the two fields below.
 * </p>
 * <p>
 * What the platform does not publish is said in the answer rather than guessed: the lock manager's
 * wait queue (how many threads are waiting, and for how long), the transaction service's counters,
 * and any transaction's start time. Those are listed in {@link ModelHoldReport#notAvailable()} and
 * rendered beside the verdict. The age of a hold is therefore a lower bound, measured by
 * {@link ModelHoldObservations} since this server first saw that transaction.
 * </p>
 * <p>
 * Nothing here waits. The reading is a field read, one weakly consistent iteration over the
 * registry and one flag read per entry, so it answers promptly while EDT is busy; the elapsed time
 * is reported beside the answer so the claim can be checked against a measurement.
 * </p>
 */
public final class ModelHoldProbe
{
    /**
     * The platform implementation's field holding the transaction service. Private in
     * {@code BmPlatformImpl}; absent or renamed is answered as a coverage item, never guessed.
     */
    static final String TRANSACTION_SERVICE_FIELD = "transactionService"; //$NON-NLS-1$

    /** The service's own thread-to-transaction map, a {@code ConcurrentHashMap}. */
    static final String BOUND_TRANSACTIONS_FIELD = "allLocalTransactions"; //$NON-NLS-1$

    /** Everything the running EDT version does not publish about this layer. */
    public static final String WAITING_NOT_PUBLISHED =
        "threads waiting for the model and how long the oldest has waited: this EDT version " //$NON-NLS-1$
            + "publishes no live wait queue - only lock-wait-timeout and deadlock events"; //$NON-NLS-1$

    /** The transaction counters this EDT version does not publish. */
    public static final String COUNTERS_NOT_PUBLISHED =
        "transaction counters (started, committed, rolled back) and the queue length: the " //$NON-NLS-1$
            + "transaction service exposes none"; //$NON-NLS-1$

    /** The start time this EDT version does not publish. */
    public static final String START_TIME_NOT_PUBLISHED =
        "when an active transaction began: no start time is published, so every age here is " //$NON-NLS-1$
            + "measured from the first time this server saw that transaction"; //$NON-NLS-1$

    private static final ModelHoldObservations OBSERVATIONS = new ModelHoldObservations();

    private ModelHoldProbe()
    {
        // static helper
    }

    /**
     * Reads the state.
     *
     * @param thresholdMs the age at which a hold reads as possibly stuck
     * @return the reading, never <code>null</code>
     */
    public static ModelHoldReport read(long thresholdMs)
    {
        long started = System.nanoTime();
        List<String> notAvailable = new ArrayList<>();
        notAvailable.add(WAITING_NOT_PUBLISHED);
        notAvailable.add(COUNTERS_NOT_PUBLISHED);
        notAvailable.add(START_TIME_NOT_PUBLISHED);

        PlatformReading platform = PlatformReading.open(Activator.getDefault());
        if (platform.failure != null)
        {
            return unread(thresholdMs, platform.failure, notAvailable, started);
        }

        Map<?, ?> bound;
        try
        {
            Object service = ReflectionAccess.getFieldValue(platform.platform,
                TRANSACTION_SERVICE_FIELD);
            if (service == null)
            {
                return unread(thresholdMs, "the platform's transaction service was not found by " //$NON-NLS-1$
                    + "name (field '" + TRANSACTION_SERVICE_FIELD + "'), so the running EDT " //$NON-NLS-1$ //$NON-NLS-2$
                    + "version does not have the layout this tool knows how to read", //$NON-NLS-1$
                    notAvailable, started);
            }
            Object registry = ReflectionAccess.getFieldValue(service, BOUND_TRANSACTIONS_FIELD);
            if (!(registry instanceof Map))
            {
                return unread(thresholdMs, "the transaction registry was not found by name " //$NON-NLS-1$
                    + "(field '" + BOUND_TRANSACTIONS_FIELD + "'), so the running EDT version " //$NON-NLS-1$ //$NON-NLS-2$
                    + "does not have the layout this tool knows how to read", notAvailable, started); //$NON-NLS-1$
            }
            bound = (Map<?, ?>)registry;
        }
        catch (Exception refused)
        {
            // Not fatal and not a reason to report anything about the model: the reading refuses
            // to open the field, which is a fact about this EDT build rather than about a hold.
            return unread(thresholdMs, "the transaction registry could not be read: " //$NON-NLS-1$
                + briefly(refused), notAvailable, started);
        }

        List<ModelHoldReport.Holder> holders = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        boolean complete = true;
        int readTransactions = 0;
        int boundTransactions = 0;
        // One weakly consistent pass over a ConcurrentHashMap: an entry that appears or leaves
        // during it is simply seen or not, and nothing is written.
        for (Map.Entry<?, ?> entry : bound.entrySet())
        {
            Object key = entry.getKey();
            Object handle = entry.getValue();
            if (!(key instanceof Thread) || handle == null)
            {
                // An entry this build shapes differently is not a reason to answer about the rest
                // as though it were all there was.
                complete = false;
                notAvailable.add("one bound transaction could not be read: its registry entry is " //$NON-NLS-1$
                    + "not a thread and a transaction"); //$NON-NLS-1$
                continue;
            }
            boundTransactions++;
            Thread thread = (Thread)key;
            Boolean readOnly = readOnly(handle);
            if (readOnly == null)
            {
                complete = false;
                notAvailable.add("one bound transaction could not be read: its read-only flag is " //$NON-NLS-1$
                    + "not published by this EDT version"); //$NON-NLS-1$
                continue;
            }
            if (readOnly.booleanValue())
            {
                readTransactions++;
                continue;
            }
            String ageKey = "thread:" + thread.getId(); //$NON-NLS-1$
            seenKeys.add(ageKey);
            holders.add(new ModelHoldReport.Holder(thread.getName(), thread.getId(),
                OBSERVATIONS.observedMs(ageKey, handle)));
        }
        OBSERVATIONS.retainOnly(seenKeys);

        return ModelHoldReport.builder()
            .threshold(thresholdMs)
            .holders(holders)
            .complete(complete)
            .notAvailable(notAvailable)
            .scan(boundTransactions, readTransactions, elapsedMillis(started))
            .build();
    }

    /**
     * The read-only flag of one bound transaction.
     * <p>
     * Called through the public interface the handle implements, because the handle's own class is
     * package-private and a call through it would be refused as inaccessible. A build whose handle
     * exposes the flag another way answers <code>null</code>, which is reported rather than read as
     * "a write".
     * </p>
     *
     * @param handle the bound transaction
     * @return its read-only flag, or <code>null</code> when this build does not publish one
     */
    private static Boolean readOnly(Object handle)
    {
        for (Class<?> iface : handle.getClass().getInterfaces())
        {
            try
            {
                Method flag = iface.getMethod("isReadOnly"); //$NON-NLS-1$
                Object answer = flag.invoke(handle);
                return answer instanceof Boolean ? (Boolean)answer : null;
            }
            catch (NoSuchMethodException absent)
            {
                // This interface does not carry the flag; the next one may.
                continue;
            }
            catch (ReflectiveOperationException | RuntimeException refused)
            {
                // The flag is there and could not be read. Reported as an unknown fact, never as
                // "not a write": that would invent a hold.
                Activator.logWarning("Could not read a bound transaction's read-only flag: " //$NON-NLS-1$
                    + refused.getMessage());
                return null;
            }
        }
        return null;
    }

    /**
     * @param started a {@link System#nanoTime()} reading
     * @return milliseconds since that reading
     */
    private static long elapsedMillis(long started)
    {
        return (System.nanoTime() - started) / 1_000_000L;
    }

    /**
     * A reading that supports no verdict about the model.
     *
     * @param thresholdMs the threshold the caller asked to judge by
     * @param reason why the state could not be read
     * @param notAvailable what the platform does not publish
     * @param started when the reading began
     * @return the reading, never <code>null</code>
     */
    private static ModelHoldReport unread(long thresholdMs, String reason, List<String> notAvailable,
        long started)
    {
        return ModelHoldReport.builder()
            .threshold(thresholdMs)
            .unreadable(reason)
            .notAvailable(notAvailable)
            .scan(0, 0, elapsedMillis(started))
            .build();
    }

    /**
     * A failure's own words, or its type when it carries none.
     *
     * @param failure the failure
     * @return a description that is never empty
     */
    private static String briefly(Exception failure)
    {
        String message = failure.getMessage();
        return message == null || message.isEmpty() ? failure.getClass().getSimpleName() : message;
    }

    /**
     * The platform, or why it could not be reached.
     * <p>
     * A separate object rather than a chain of locals so the "not reachable" answers are decided in
     * one place, and so the reading above has a single shape to unpack.
     * </p>
     */
    private static final class PlatformReading
    {
        private final BmPlatform platform;

        private final String failure;

        private PlatformReading(BmPlatform platform, String failure)
        {
            this.platform = platform;
            this.failure = failure;
        }

        private static PlatformReading open(Activator activator)
        {
            if (activator == null)
            {
                return new PlatformReading(null, "the plugin is not started"); //$NON-NLS-1$
            }
            try
            {
                IBmModelManager manager = activator.getBmModelManager();
                if (manager == null)
                {
                    return new PlatformReading(null,
                        "the BM model manager service is not reachable"); //$NON-NLS-1$
                }
                BmPlatform platform = manager.getBmPlatform();
                if (platform == null)
                {
                    return new PlatformReading(null, "the BM platform is not running"); //$NON-NLS-1$
                }
                return new PlatformReading(platform, null);
            }
            catch (RuntimeException unreadable)
            {
                // The service answered with a failure instead of a platform, which is a fact about
                // the workbench rather than about the model.
                return new PlatformReading(null,
                    "the BM platform could not be reached: " + briefly(unreadable)); //$NON-NLS-1$
            }
        }
    }
}
