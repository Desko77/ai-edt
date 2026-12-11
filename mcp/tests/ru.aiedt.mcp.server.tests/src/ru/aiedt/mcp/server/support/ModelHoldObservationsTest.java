/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

/**
 * How long a write transaction has been watched - and the one mistake that matters.
 * <p>
 * The platform publishes no transaction start time, so the age this server reports is measured by
 * watching. The mistake to avoid is carrying a dead transaction's age into the next one on the same
 * thread: that reports a brand-new write as stuck and sends somebody after a hang that is not
 * there. The clock is injected so the age is decided by the test rather than waited for.
 * </p>
 */
public class ModelHoldObservationsTest
{
    private static final String KEY = "thread:1"; //$NON-NLS-1$

    private final AtomicLong now = new AtomicLong(1_000L);

    private final ModelHoldObservations observations = new ModelHoldObservations(now::get);

    /**
     * The first sighting is zero - the age can never be older than the watching - and later
     * sightings grow with the clock.
     */
    @Test
    public void theFirstSightingIsZeroAndTheAgeGrowsWithTheClock()
    {
        Object transaction = new Object();

        assertEquals(0L, observations.observedMs(KEY, transaction));
        now.addAndGet(2_500L);
        assertEquals(2_500L, observations.observedMs(KEY, transaction));
        now.addAndGet(1_000L);
        assertEquals(3_500L, observations.observedMs(KEY, transaction));
    }

    /**
     * A different transaction at the same place is a different hold: its age starts again, even
     * though the key never changed.
     */
    @Test
    public void aNewTransactionOnTheSameThreadStartsFromZero()
    {
        Object first = new Object();
        observations.observedMs(KEY, first);
        now.addAndGet(45_000L);
        assertEquals(45_000L, observations.observedMs(KEY, first));

        Object second = new Object();
        assertEquals(0L, observations.observedMs(KEY, second));
        now.addAndGet(500L);
        assertEquals(500L, observations.observedMs(KEY, second));
    }

    /**
     * A hold that disappeared from one reading is forgotten, so a later transaction with the same
     * key is not aged as if it had been there all along.
     */
    @Test
    public void whatDisappearedStartsFromZeroWhenItComesBack()
    {
        Object transaction = new Object();
        observations.observedMs(KEY, transaction);
        now.addAndGet(20_000L);
        observations.observedMs(KEY, transaction);
        assertEquals(1, observations.size());

        observations.retainOnly(Collections.<String>emptySet());
        assertEquals(0, observations.size());

        Object later = new Object();
        assertEquals(0L, observations.observedMs(KEY, later));
    }

    /**
     * Two places are aged apart: one transaction being seen says nothing about how long another was
     * held.
     */
    @Test
    public void twoPlacesAreAgedApart()
    {
        Object first = new Object();
        Object second = new Object();
        observations.observedMs("thread:1", first); //$NON-NLS-1$
        now.addAndGet(7_000L);
        observations.observedMs("thread:2", second); //$NON-NLS-1$

        assertEquals(7_000L, observations.observedMs("thread:1", first)); //$NON-NLS-1$
        assertEquals(0L, observations.observedMs("thread:2", second)); //$NON-NLS-1$
    }
}
