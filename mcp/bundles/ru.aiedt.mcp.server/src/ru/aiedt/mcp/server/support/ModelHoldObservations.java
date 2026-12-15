/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * How long this server has watched each write transaction it has seen.
 * <p>
 * The platform publishes no start time for a transaction, so the only honest age is the time since
 * this server first looked at it. That makes two details matter more than the arithmetic:
 * </p>
 * <ul>
 *   <li>A new transaction on the same thread must start from zero. Keying on the thread alone would
 *       carry the dead transaction's age into the next one and report a fresh write as stuck - the
 *       worst answer this mechanism can give, because it sends a person looking for a hang that is
 *       not there. The transaction object itself is the identity, compared by reference.</li>
 *   <li>The entry must not keep a finished transaction alive. The reference is weak, so a
 *       transaction that has left retains nothing; an identity that can no longer be read is
 *       treated as new, which understates an age but never overstates one.</li>
 * </ul>
 * <p>
 * Reads prune what they no longer see, so the map holds only transactions that were there at the
 * last reading.
 * </p>
 */
public final class ModelHoldObservations
{
    /** What has been seen, and since when. */
    private static final class Seen
    {
        private final WeakReference<Object> transaction;

        private final long firstSeenMillis;

        private Seen(Object transaction, long firstSeenMillis)
        {
            this.transaction = new WeakReference<>(transaction);
            this.firstSeenMillis = firstSeenMillis;
        }
    }

    private final LongSupplier clock;

    private final Map<String, Seen> seen = new HashMap<>();

    /**
     * An observation record reading the system clock.
     */
    public ModelHoldObservations()
    {
        this(System::currentTimeMillis);
    }

    /**
     * An observation record over a named clock.
     *
     * @param clock where the current time comes from; a test supplies its own so an age is decided
     *            rather than waited for
     */
    ModelHoldObservations(LongSupplier clock)
    {
        this.clock = clock;
    }

    /**
     * How long the same transaction has been seen under one key, recording it when it is new.
     *
     * @param key the place and thread the transaction was found at
     * @param transaction the transaction, compared by reference
     * @return the elapsed time, or <code>0</code> the first time this exact transaction is seen
     */
    public synchronized long observedMs(String key, Object transaction)
    {
        long now = clock.getAsLong();
        Seen previous = seen.get(key);
        if (previous == null || previous.transaction.get() != transaction)
        {
            seen.put(key, new Seen(transaction, now));
            return 0L;
        }
        return Math.max(0L, now - previous.firstSeenMillis);
    }

    /**
     * Forgets everything not seen at the reading that just finished.
     *
     * @param keys the keys the last reading saw
     */
    public synchronized void retainOnly(Set<String> keys)
    {
        seen.keySet().retainAll(keys);
    }

    /**
     * @return how many observations are currently held
     */
    synchronized int size()
    {
        return seen.size();
    }
}
