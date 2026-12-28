/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

/**
 * Covers the budget handed to the network layer: once the deadline passes the monitor reports
 * cancellation, while a cancellation that came from the user is not relabelled as a timeout.
 */
public class UpdateDeadlineTest
{
    @Test
    public void aDeadlineTurnsIntoACancellationWhenItExpires()
    {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        UpdateDeadline deadline = new UpdateDeadline(null, 100L, now::get);

        assertFalse(deadline.isCanceled());
        now.set(1_099_999_999L);
        assertFalse(deadline.isCanceled());
        now.set(1_100_000_000L);
        assertTrue(deadline.isCanceled());
        assertTrue(deadline.timedOut());
    }

    @Test
    public void cancellingTheUnderlyingMonitorIsNotReportedAsATimeout()
    {
        NullProgressMonitor parent = new NullProgressMonitor();
        UpdateDeadline deadline = new UpdateDeadline(parent, 100_000L, () -> 0L);

        assertFalse(deadline.isCanceled());
        parent.setCanceled(true);

        assertTrue(deadline.isCanceled());
        assertFalse(deadline.timedOut());
    }
}
