/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * The verdict a reading supports, and the honesty rules around it.
 * <p>
 * No EDT is involved: every case injects the readings a live probe could - or deliberately could
 * not - produce. That is the point of holding the verdict away from the probe, because the states
 * worth checking (a transaction held past the threshold, a wait queue nobody publishes, an entry of
 * the registry that refused to be read) are exactly the ones a running environment will not produce
 * on demand.
 * </p>
 */
public class ModelHoldReportTest
{
    private static final long THRESHOLD_MS = 30_000L;

    /** Two of the facts the running EDT version does not answer, in the shape the probe reports. */
    private static final List<String> COVERAGE = Collections.unmodifiableList(Arrays.asList(
        "threads waiting for the model and how long the oldest has waited: no live wait queue", //$NON-NLS-1$
        "transaction counters (started, committed, rolled back): none are exposed")); //$NON-NLS-1$

    /**
     * A reading of two bound transactions, no waiters known, coverage as the platform reports it.
     *
     * @return the builder to add the case's own facts to
     */
    private static ModelHoldReport.Builder reading()
    {
        return ModelHoldReport.builder()
            .threshold(THRESHOLD_MS)
            .scan(2, 1, 2L)
            .notAvailable(COVERAGE);
    }

    /**
     * @param thread the owning thread's name
     * @param threadId the owning thread's id
     * @param heldMs how long the hold has been observed
     * @return one holder
     */
    private static ModelHoldReport.Holder holder(String thread, long threadId, long heldMs)
    {
        return new ModelHoldReport.Holder(thread, threadId, heldMs);
    }

    /**
     * No write transaction anywhere and a complete reading is the one case that may say "free".
     */
    @Test
    public void nothingHeldAcrossTheWholeRegistryIsClear()
    {
        ModelHoldReport report = reading().build();

        assertEquals(ModelHoldReport.Verdict.CLEAR, report.verdict());
        assertTrue(report.verdictBasis(), report.verdictBasis().contains("no write transaction")); //$NON-NLS-1$
        assertTrue(report.toMarkdown(), report.toMarkdown().contains("`clear`")); //$NON-NLS-1$
    }

    /**
     * A held write names its owner, the measured age and the threshold the age was judged by - a
     * caller must be able to check the word against the number instead of trusting the word.
     */
    @Test
    public void aHeldWriteNamesItsOwnerTheAgeAndTheThreshold()
    {
        ModelHoldReport report = reading()
            .holders(Collections.singletonList(holder("main", 1L, 4_200L))) //$NON-NLS-1$
            .build();

        assertEquals(ModelHoldReport.Verdict.HELD, report.verdict());
        String basis = report.verdictBasis();
        assertTrue(basis, basis.contains("main")); //$NON-NLS-1$
        assertTrue(basis, basis.contains("4.2 s")); //$NON-NLS-1$
        assertTrue("the threshold stands beside the age: " + basis, basis.contains("30.0 s")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(report.toMarkdown(), report.toMarkdown().contains("**Held by**")); //$NON-NLS-1$
        assertTrue(report.toMarkdown(), report.toMarkdown().contains("id 1")); //$NON-NLS-1$
    }

    /**
     * The threshold is a boundary, not an approximation: exactly at it reads as possibly stuck, and
     * one millisecond below it does not.
     */
    @Test
    public void theThresholdIsWhereTheWordChanges()
    {
        ModelHoldReport atThreshold = reading()
            .holders(Collections.singletonList(holder("main", 1L, THRESHOLD_MS))) //$NON-NLS-1$
            .build();
        ModelHoldReport justUnder = reading()
            .holders(Collections.singletonList(holder("main", 1L, THRESHOLD_MS - 1))) //$NON-NLS-1$
            .build();

        assertEquals(ModelHoldReport.Verdict.HELD_PAST_THRESHOLD, atThreshold.verdict());
        assertEquals(ModelHoldReport.Verdict.HELD, justUnder.verdict());
        assertTrue(atThreshold.verdictBasis(),
            atThreshold.verdictBasis().contains("at or past the 30.0 s threshold")); //$NON-NLS-1$
        assertTrue(justUnder.verdictBasis(),
            justUnder.verdictBasis().contains("under the 30.0 s threshold")); //$NON-NLS-1$
    }

    /**
     * The answer states and judges by the threshold it was built with, so a reading taken under a
     * different threshold cannot be read as one built under the default.
     */
    @Test
    public void aStatedThresholdIsTheOneTheAnswerJudgesBy()
    {
        ModelHoldReport report = reading()
            .threshold(5_000L)
            .holders(Collections.singletonList(holder("main", 1L, 6_000L))) //$NON-NLS-1$
            .build();

        assertEquals(ModelHoldReport.Verdict.HELD_PAST_THRESHOLD, report.verdict());
        assertTrue(report.verdictBasis(), report.verdictBasis().contains("5.0 s")); //$NON-NLS-1$
        assertTrue(report.toMarkdown(), report.toMarkdown().contains("**Threshold:** 5.0 s")); //$NON-NLS-1$
    }

    /**
     * When the wait queue is known, the verdict names the waiters and the oldest wait, and that
     * word outranks a plain hold: whoever they wait for is holding the model.
     */
    @Test
    public void knownWaitersLeadTheVerdictWithTheirCountAndOldestWait()
    {
        ModelHoldReport report = reading()
            .holders(Collections.singletonList(holder("main", 1L, 500L))) //$NON-NLS-1$
            .waiting(Integer.valueOf(3), Long.valueOf(12_500L))
            .build();

        assertEquals(ModelHoldReport.Verdict.HELD_WITH_WAITERS, report.verdict());
        assertTrue(report.verdictBasis(), report.verdictBasis().contains("3 thread(s)")); //$NON-NLS-1$
        assertTrue(report.verdictBasis(), report.verdictBasis().contains("12.5 s")); //$NON-NLS-1$
        assertTrue(report.toMarkdown(),
            report.toMarkdown().contains("| Threads waiting for the model | 3 |")); //$NON-NLS-1$
    }

    /**
     * A wait queue this version does not publish must not read as "nobody is waiting": the row is
     * absent and the fact is listed as unavailable instead.
     */
    @Test
    public void anUnmeasuredWaitQueueIsNotWrittenDownAsZero()
    {
        String text = reading()
            .holders(Collections.singletonList(holder("main", 1L, 500L))) //$NON-NLS-1$
            .build()
            .toMarkdown();

        assertFalse("an unpublished queue printed as a count would be a guess: " + text, //$NON-NLS-1$
            text.contains("Threads waiting for the model")); //$NON-NLS-1$
        assertTrue(text, text.contains(COVERAGE.get(0)));
    }

    /**
     * Everything the platform could not answer is listed, under a heading that says what the list
     * means, rather than being left out in silence.
     */
    @Test
    public void whatTheVersionCannotAnswerIsListedInTheAnswer()
    {
        String text = reading().build().toMarkdown();

        assertTrue(text, text.contains("**Not available on this EDT version**")); //$NON-NLS-1$
        for (String item : COVERAGE)
        {
            assertTrue("missing coverage item: " + item, text.contains(item)); //$NON-NLS-1$
        }
    }

    /**
     * A transaction layer that could not be reached at all is not a free model.
     */
    @Test
    public void anUnreadableTransactionLayerIsNotFree()
    {
        ModelHoldReport report = reading().unreadable("the BM platform is not running").build(); //$NON-NLS-1$

        assertEquals(ModelHoldReport.Verdict.NOT_READ, report.verdict());
        assertTrue(report.verdictBasis(),
            report.verdictBasis().contains("the BM platform is not running")); //$NON-NLS-1$
        assertFalse("an unread layer must not be reported as free: " + report.verdictBasis(), //$NON-NLS-1$
            report.verdictBasis().contains("is free")); //$NON-NLS-1$
        assertTrue(report.toMarkdown(), report.toMarkdown().contains("notRead")); //$NON-NLS-1$
    }

    /**
     * A hold could be hiding behind the registry entry that refused to be read, so a partial reading
     * says so instead of claiming the model is free.
     */
    @Test
    public void anEntryThatWasNotReadKeepsTheAnswerFromClaimingFree()
    {
        ModelHoldReport report = reading().complete(false).build();

        assertEquals(ModelHoldReport.Verdict.NOT_READ, report.verdict());
        assertTrue(report.verdictBasis(),
            report.verdictBasis().contains("part of the registry could not be read")); //$NON-NLS-1$
        assertFalse(report.toMarkdown(), report.toMarkdown().contains("`clear`")); //$NON-NLS-1$
    }
}
