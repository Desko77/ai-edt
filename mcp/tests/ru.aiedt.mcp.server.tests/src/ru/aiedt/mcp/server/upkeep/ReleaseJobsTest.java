/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import ru.aiedt.mcp.server.upkeep.ReleaseOffer.State;

/**
 * Covers the background job shared by the status bar and the Updates section: one manual operation
 * at a time, and the exact approved version reaches the installer.
 */
public class ReleaseJobsTest
{
    private static final URI SITE = URI.create("https://example.org/aiedt/"); //$NON-NLS-1$
    private static final Version INSTALLED = Version.create("3.1.0.202608011200"); //$NON-NLS-1$
    private static final Version OFFERED = Version.create("3.2.0.202609011200"); //$NON-NLS-1$
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void aSecondManualOperationDoesNotStartWhileOneIsRunning() throws Exception
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger checks = new AtomicInteger();
        ReleaseJobs.Operations operations = new ReleaseJobs.Operations()
        {
            @Override
            public ReleaseOffer check(ReleaseSweep ignored, IProgressMonitor monitor)
            {
                checks.incrementAndGet();
                entered.countDown();
                try
                {
                    release.await(10, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return ReleaseOffer.upToDate(SITE, INSTALLED, NOW);
            }

            @Override
            public ReleaseOffer install(ReleaseSweep ignored, Version approved,
                IProgressMonitor monitor)
            {
                return ignored.ledger().current();
            }
        };
        ReleaseJobs jobs = new ReleaseJobs(sweep, operations);

        try
        {
            assertEquals(ReleaseJobs.Launch.STARTED, jobs.check(result -> finished.countDown()));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertTrue(jobs.isBusy());
            assertEquals(ReleaseJobs.Kind.CHECK, jobs.activeKind());
            assertEquals(ReleaseJobs.Launch.BUSY,
                jobs.check(result -> finished.countDown()));
            assertEquals(1, checks.get());
        }
        finally
        {
            release.countDown();
        }

        assertTrue(finished.await(10, TimeUnit.SECONDS));
        assertFalse(jobs.isBusy());
    }

    @Test
    public void installingUsesTheExactVersionTheUserApproved() throws Exception
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        sweep.ledger().publish(ReleaseOffer.available(SITE, INSTALLED, OFFERED, NOW));
        AtomicReference<Version> approvedSeen = new AtomicReference<>();
        AtomicReference<ReleaseOffer> resultSeen = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        ReleaseJobs.Operations operations = new ReleaseJobs.Operations()
        {
            @Override
            public ReleaseOffer check(ReleaseSweep ignored, IProgressMonitor monitor)
            {
                return ignored.ledger().current();
            }

            @Override
            public ReleaseOffer install(ReleaseSweep ignored, Version approved,
                IProgressMonitor monitor)
            {
                approvedSeen.set(approved);
                return ReleaseOffer.restartPending(SITE, INSTALLED, approved, NOW);
            }
        };
        ReleaseJobs jobs = new ReleaseJobs(sweep, operations);

        assertEquals(ReleaseJobs.Launch.STARTED, jobs.install(OFFERED, result -> {
            resultSeen.set(result);
            finished.countDown();
        }));
        assertTrue(finished.await(10, TimeUnit.SECONDS));

        assertEquals(OFFERED, approvedSeen.get());
        assertNotNull(resultSeen.get());
        assertEquals(State.RESTART_PENDING, resultSeen.get().state());
        assertFalse(jobs.isBusy());
    }

    @Test
    public void installingWithoutAnUpdateOrDuringARestartIsUnavailable()
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        ReleaseJobs jobs = new ReleaseJobs(sweep, null);
        AtomicInteger calls = new AtomicInteger();

        assertEquals(ReleaseJobs.Launch.UNAVAILABLE,
            jobs.install(OFFERED, result -> calls.incrementAndGet()));
        assertFalse(jobs.isBusy());

        sweep.ledger().publish(ReleaseOffer.restartPending(SITE, INSTALLED, OFFERED, NOW));
        assertEquals(ReleaseJobs.Launch.UNAVAILABLE,
            jobs.install(OFFERED, result -> calls.incrementAndGet()));
        assertEquals(ReleaseJobs.Launch.UNAVAILABLE,
            jobs.check(result -> calls.incrementAndGet()));
        assertEquals(0, calls.get());
        assertFalse(jobs.isBusy());
    }

    @Test
    public void aSlotHeldByTheBackgroundWatcherMakesAManualRequestBusy()
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        UpkeepLedger.Lease held = sweep.ledger().begin(UpkeepLedger.Work.CHECK).orElseThrow();
        AtomicInteger calls = new AtomicInteger();
        ReleaseJobs jobs = new ReleaseJobs(sweep, null);
        try
        {
            assertEquals(ReleaseJobs.Launch.BUSY, jobs.check(result -> calls.incrementAndGet()));
            assertEquals(ReleaseJobs.Launch.BUSY,
                jobs.install(OFFERED, result -> calls.incrementAndGet()));
            assertEquals(0, calls.get());
            assertFalse(jobs.isBusy());
        }
        finally
        {
            sweep.ledger().release(held);
        }
    }

    @Test
    public void aCancelledJobMonitorStillFinishesAndReleasesTheSlot() throws Exception
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<ReleaseOffer> seen = new AtomicReference<>();
        ReleaseJobs.Operations operations = new ReleaseJobs.Operations()
        {
            @Override
            public ReleaseOffer check(ReleaseSweep ignored, IProgressMonitor monitor)
            {
                monitor.setCanceled(true);
                return ignored.ledger().current();
            }

            @Override
            public ReleaseOffer install(ReleaseSweep ignored, Version approved,
                IProgressMonitor monitor)
            {
                return ignored.ledger().current();
            }
        };
        ReleaseJobs jobs = new ReleaseJobs(sweep, operations);

        assertEquals(ReleaseJobs.Launch.STARTED, jobs.check(result -> {
            seen.set(result);
            finished.countDown();
        }));
        assertTrue(finished.await(10, TimeUnit.SECONDS));

        assertNotNull(seen.get());
        assertFalse(jobs.isBusy());
    }
}
