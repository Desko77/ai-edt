/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What was read about EDT's transaction layer at one moment, and the verdict that follows from it.
 * <p>
 * A reading, not a probe: this class never touches EDT. Everything it says comes from the values it
 * was built with, so the verdict can be decided and tested without a running workbench - and a test
 * can hand it a holder, a wait queue or an unreadable registry entry that no live environment would
 * produce on demand.
 * </p>
 * <p>
 * The rule the verdict obeys is that a word must not claim more than the readings say. Three
 * consequences follow, and each is visible in {@link #verdict()}:
 * </p>
 * <ul>
 *   <li>No reading at all, or an entry of the transaction registry that could not be read, never
 *       becomes {@code clear}: a hold could be hiding in the part nobody read.</li>
 *   <li>A wait queue this EDT version does not publish stays <code>null</code> and is reported in
 *       the coverage list. It is never written down as zero, because "nobody is waiting" and
 *       "waiting was not measured" are different answers and only one of them is true.</li>
 *   <li>An age is reported beside the verdict and beside the threshold that judged it, so the word
 *       can be checked against the number instead of being trusted.</li>
 * </ul>
 * <p>
 * The age of a hold is a lower bound produced by measurement: the platform publishes no start time for
 * a transaction, so the probe records when this server first saw that transaction and this report
 * carries the elapsed time since. A caller reads it as "at least this long", never as "exactly".
 * </p>
 */
public final class ModelHoldReport
{
    /**
     * A write transaction held at least this long reads as possibly stuck.
     * <p>
     * Thirty seconds is the soft wait one tool call is granted
     * ({@link PendingExecutor#DEFAULT_SOFT_TIMEOUT_MS}): a hold that outlives it has already swallowed
     * a whole call's patience, which is the point at which a caller should be told rather than keep
     * waiting. It is far below the wait one HTTP request can carry
     * ({@link ResponseDeadline#MAX_WAIT_SECONDS}), so reading the state at this threshold always
     * returns well inside a call.
     * </p>
     */
    public static final long DEFAULT_HOLD_THRESHOLD_MS = 30_000L;

    /**
     * What the readings add up to, in words a caller can act on.
     * <p>
     * The wire names are this server's own: the words another product uses for the same question
     * are deliberately not reused, so a client cannot mistake one vocabulary for the other.
     * </p>
     */
    public enum Verdict
    {
        /** No write transaction was seen, and every entry of the transaction registry was read. */
        CLEAR("clear"), //$NON-NLS-1$

        /** A write transaction is open and every holder seen is younger than the threshold. */
        HELD("held"), //$NON-NLS-1$

        /** Threads are waiting for the model; the answer carries how many and for how long. */
        HELD_WITH_WAITERS("heldWithWaiters"), //$NON-NLS-1$

        /** A write transaction has been held at least as long as the stated threshold. */
        HELD_PAST_THRESHOLD("heldPastThreshold"), //$NON-NLS-1$

        /** The state was not read, or not read in full, so "free" would be a guess. */
        NOT_READ("notRead"); //$NON-NLS-1$

        private final String wire;

        Verdict(String wire)
        {
            this.wire = wire;
        }

        /**
         * @return the stable identifier this verdict is published under
         */
        public String wire()
        {
            return wire;
        }
    }

    /**
     * One thread with a read-write transaction bound to it, as the probe found it.
     * <p>
     * The thread is the identity of a holder because that is how the platform binds a transaction:
     * one transaction per thread, whatever namespaces it goes on to touch.
     * </p>
     */
    public static final class Holder
    {
        /** The name of the thread the transaction is bound to. */
        public final String threadName;

        /** The identifier of that thread. */
        public final long threadId;

        /** How long this server has observed the hold, in milliseconds - a lower bound. */
        public final long observedHoldMs;

        /**
         * @param threadName the owning thread's name
         * @param threadId the owning thread's id
         * @param observedHoldMs how long the hold has been observed
         */
        public Holder(String threadName, long threadId, long observedHoldMs)
        {
            this.threadName = threadName;
            this.threadId = threadId;
            this.observedHoldMs = observedHoldMs;
        }
    }

    private final long thresholdMs;

    private final List<Holder> holders;

    private final Integer waitingThreads;

    private final Long oldestWaitMs;

    private final boolean complete;

    private final String unavailableReason;

    private final List<String> notAvailable;

    private final int boundTransactions;

    private final int readTransactions;

    private final long elapsedMs;

    private ModelHoldReport(Builder builder)
    {
        this.thresholdMs = builder.thresholdMs;
        this.holders = Collections.unmodifiableList(new ArrayList<>(builder.holders));
        this.waitingThreads = builder.waitingThreads;
        this.oldestWaitMs = builder.oldestWaitMs;
        this.complete = builder.complete;
        this.unavailableReason = builder.unavailableReason;
        this.notAvailable = Collections.unmodifiableList(new ArrayList<>(builder.notAvailable));
        this.boundTransactions = builder.boundTransactions;
        this.readTransactions = builder.readTransactions;
        this.elapsedMs = builder.elapsedMs;
    }

    /**
     * @return a builder for one reading
     */
    public static Builder builder()
    {
        return new Builder();
    }

    /**
     * @return why the transaction layer could not be read, or <code>null</code> when it was
     */
    public String unavailableReason()
    {
        return unavailableReason;
    }

    /**
     * @return the write transactions the probe found, never <code>null</code>
     */
    public List<Holder> holders()
    {
        return holders;
    }

    /**
     * @return how many threads were waiting for the model, or <code>null</code> when this EDT
     *         version does not publish that
     */
    public Integer waitingThreads()
    {
        return waitingThreads;
    }

    /**
     * @return how long the oldest waiter has waited, in milliseconds, or <code>null</code> when the
     *         wait queue is not published
     */
    public Long oldestWaitMs()
    {
        return oldestWaitMs;
    }

    /**
     * @return the threshold this reading judges a hold by, in milliseconds
     */
    public long thresholdMs()
    {
        return thresholdMs;
    }

    /**
     * @return what the platform could not answer, one item per line; empty when it answered
     *         everything this tool asks
     */
    public List<String> notAvailable()
    {
        return notAvailable;
    }

    /**
     * @return how many transactions were bound to threads when the registry was read
     */
    public int boundTransactions()
    {
        return boundTransactions;
    }

    /**
     * @return how many of those transactions were read-only
     */
    public int readTransactions()
    {
        return readTransactions;
    }

    /**
     * @return how long the reading took, in milliseconds
     */
    public long elapsedMs()
    {
        return elapsedMs;
    }

    /**
     * The verdict these readings support.
     *
     * @return the verdict, never <code>null</code>
     */
    public Verdict verdict()
    {
        if (unavailableReason != null)
        {
            return Verdict.NOT_READ;
        }
        if (waitingThreads != null && waitingThreads.intValue() > 0)
        {
            // A waiter implies an owner: whoever it waits for is holding the model.
            return Verdict.HELD_WITH_WAITERS;
        }
        if (!holders.isEmpty())
        {
            for (Holder holder : holders)
            {
                if (holder.observedHoldMs >= thresholdMs)
                {
                    return Verdict.HELD_PAST_THRESHOLD;
                }
            }
            return Verdict.HELD;
        }
        // Nothing seen, but part of the registry could not be read. Saying "clear" there would
        // answer a question this reading did not ask.
        return complete ? Verdict.CLEAR : Verdict.NOT_READ;
    }

    /**
     * The sentence behind the verdict: the numbers it was read off, including the threshold and the
     * measured age, so the word can be checked rather than trusted.
     *
     * @return the explanation, never empty
     */
    public String verdictBasis()
    {
        Verdict verdict = verdict();
        switch (verdict)
        {
            case HELD_WITH_WAITERS:
                return waitingThreads().intValue() + " thread(s) are waiting for the model" //$NON-NLS-1$
                    + (oldestWaitMs() == null ? "" : "; the oldest has waited " //$NON-NLS-1$ //$NON-NLS-2$
                        + seconds(oldestWaitMs().longValue()))
                    + ". Write holds seen: " + holders.size() + "."; //$NON-NLS-1$ //$NON-NLS-2$
            case HELD:
                return oneHolderBasis(false);
            case HELD_PAST_THRESHOLD:
                return oneHolderBasis(true);
            case CLEAR:
                return "no write transaction among the " + boundTransactions //$NON-NLS-1$
                    + " transaction(s) bound to threads at the moment of the reading."; //$NON-NLS-1$
            default:
                return notReadBasis();
        }
    }

    /**
     * The sentence for a hold, naming the owner and stating the age beside the threshold.
     *
     * @param pastThreshold whether the verdict is the past-threshold one
     * @return the explanation
     */
    private String oneHolderBasis(boolean pastThreshold)
    {
        Holder oldest = holders.get(0);
        for (Holder holder : holders)
        {
            if (holder.observedHoldMs > oldest.observedHoldMs)
            {
                oldest = holder;
            }
        }
        StringBuilder said = new StringBuilder();
        said.append(holders.size() == 1 ? "one write transaction is open" //$NON-NLS-1$
            : holders.size() + " write transactions are open"); //$NON-NLS-1$
        said.append(", the longest held by thread '").append(oldest.threadName) //$NON-NLS-1$
            .append("' (id ").append(oldest.threadId).append(')'); //$NON-NLS-1$
        said.append("; observed for ").append(seconds(oldest.observedHoldMs)); //$NON-NLS-1$
        said.append(pastThreshold ? ", at or past the " : ", under the ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(seconds(thresholdMs)).append(" threshold."); //$NON-NLS-1$
        return said.toString();
    }

    /**
     * The sentence for a reading that supports no verdict about the model.
     *
     * @return the explanation
     */
    private String notReadBasis()
    {
        if (unavailableReason != null)
        {
            return "the transaction layer was not read: " + unavailableReason; //$NON-NLS-1$
        }
        return "no write transaction was seen in the " + boundTransactions + " bound transaction(s) " //$NON-NLS-1$ //$NON-NLS-2$
            + "that could be read, and part of the registry could not be read, so the model is not " //$NON-NLS-1$
            + "shown to be free."; //$NON-NLS-1$
    }

    /**
     * The reading as a markdown answer: the verdict and its basis first, then the counts, the
     * holders, and the items the running EDT version could not answer.
     *
     * @return the report, never empty
     */
    public String toMarkdown()
    {
        StringBuilder text = new StringBuilder("# Model availability\n\n"); //$NON-NLS-1$
        text.append("**Verdict:** `").append(verdict().wire()).append("` - ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(verdictBasis()).append("\n\n"); //$NON-NLS-1$
        text.append("**Threshold:** ").append(seconds(thresholdMs)) //$NON-NLS-1$
            .append(" (a write hold observed at least this long reads as `") //$NON-NLS-1$
            .append(Verdict.HELD_PAST_THRESHOLD.wire()).append("`)\n\n"); //$NON-NLS-1$

        text.append("| Fact | Reading |\n"); //$NON-NLS-1$
        text.append("|---|---:|\n"); //$NON-NLS-1$
        text.append("| Transactions bound to threads | ").append(boundTransactions) //$NON-NLS-1$
            .append(" |\n"); //$NON-NLS-1$
        text.append("| Write transactions open | ").append(holders.size()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        text.append("| Read transactions open | ").append(readTransactions).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (waitingThreads != null)
        {
            text.append("| Threads waiting for the model | ").append(waitingThreads).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (oldestWaitMs != null)
            {
                text.append("| Oldest wait | ").append(seconds(oldestWaitMs.longValue())) //$NON-NLS-1$
                    .append(" |\n"); //$NON-NLS-1$
            }
        }
        text.append("| Reading took | ").append(elapsedMs).append(" ms |\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (!holders.isEmpty())
        {
            text.append("\n**Held by**\n\n"); //$NON-NLS-1$
            for (Holder holder : holders)
            {
                text.append("- thread `").append(holder.threadName).append("` (id ") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(holder.threadId).append(") - write transaction observed for ") //$NON-NLS-1$
                    .append(seconds(holder.observedHoldMs))
                    .append(" (a lower bound: the platform publishes no transaction start time)\n"); //$NON-NLS-1$
            }
        }

        if (notAvailable.isEmpty())
        {
            text.append("\nEvery fact this tool reads was available on this EDT version.\n"); //$NON-NLS-1$
        }
        else
        {
            text.append("\n**Not available on this EDT version**\n\n"); //$NON-NLS-1$
            for (String item : notAvailable)
            {
                text.append("- ").append(item).append('\n'); //$NON-NLS-1$
            }
        }
        return text.toString();
    }

    /**
     * A duration in seconds with one decimal, written with a full stop whatever the machine's locale
     * is: the answer is read by a person and parsed by an agent, and both expect the same text on
     * every machine.
     *
     * @param millis the duration
     * @return the duration in seconds
     */
    private static String seconds(long millis)
    {
        return String.format(Locale.ROOT, "%.1f s", Double.valueOf(millis / 1000.0)); //$NON-NLS-1$
    }

    /**
     * Collects the parts of one reading. Every part has a safe default, so a test names only what
     * its case is about.
     */
    public static final class Builder
    {
        private long thresholdMs = DEFAULT_HOLD_THRESHOLD_MS;

        private List<Holder> holders = Collections.emptyList();

        private Integer waitingThreads;

        private Long oldestWaitMs;

        private boolean complete = true;

        private String unavailableReason;

        private List<String> notAvailable = Collections.emptyList();

        private int boundTransactions;

        private int readTransactions;

        private long elapsedMs;

        private Builder()
        {
        }

        /**
         * @param millis the threshold a hold is judged by
         * @return this builder
         */
        public Builder threshold(long millis)
        {
            this.thresholdMs = millis;
            return this;
        }

        /**
         * @param found the write transactions the probe found
         * @return this builder
         */
        public Builder holders(List<Holder> found)
        {
            this.holders = found == null ? Collections.emptyList() : found;
            return this;
        }

        /**
         * @param threads how many threads wait for the model, or <code>null</code> when unpublished
         * @param oldestMillis how long the oldest has waited, or <code>null</code> when unpublished
         * @return this builder
         */
        public Builder waiting(Integer threads, Long oldestMillis)
        {
            this.waitingThreads = threads;
            this.oldestWaitMs = oldestMillis;
            return this;
        }

        /**
         * @param every whether every entry of the transaction registry could be read
         * @return this builder
         */
        public Builder complete(boolean every)
        {
            this.complete = every;
            return this;
        }

        /**
         * @param reason why the transaction layer could not be read at all
         * @return this builder
         */
        public Builder unreadable(String reason)
        {
            this.unavailableReason = reason;
            return this;
        }

        /**
         * @param items what the platform could not answer
         * @return this builder
         */
        public Builder notAvailable(List<String> items)
        {
            this.notAvailable = items == null ? Collections.emptyList() : items;
            return this;
        }

        /**
         * @param bound how many transactions were bound to threads
         * @param reads how many of them were read-only
         * @param elapsedMillis how long the reading took
         * @return this builder
         */
        public Builder scan(int bound, int reads, long elapsedMillis)
        {
            this.boundTransactions = bound;
            this.readTransactions = reads;
            this.elapsedMs = elapsedMillis;
            return this;
        }

        /**
         * @return the reading
         */
        public ModelHoldReport build()
        {
            return new ModelHoldReport(this);
        }
    }
}
