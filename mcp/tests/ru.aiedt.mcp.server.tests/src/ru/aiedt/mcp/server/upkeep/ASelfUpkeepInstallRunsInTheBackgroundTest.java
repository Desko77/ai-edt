/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.SelfUpkeepTool;

/**
 * Covers the self_upkeep install entry point: it starts the same background job the settings page
 * and status bar use and returns at once, instead of holding the MCP exchange for a p2 operation
 * that may wait up to fifteen minutes for a trust prompt.
 */
public class ASelfUpkeepInstallRunsInTheBackgroundTest
{
    private static final URI SITE = URI.create("https://example.org/aiedt/"); //$NON-NLS-1$
    private static final Version INSTALLED = Version.create("3.1.0.202608011200"); //$NON-NLS-1$
    private static final Version OFFERED = Version.create("3.2.0.202609011200"); //$NON-NLS-1$
    private static final Version NEXT = Version.create("3.2.0.202610011200"); //$NON-NLS-1$
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void installStartsABackgroundJobForTheApprovedVersionAndReturnsInstalling()
        throws Exception
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        sweep.ledger().publish(ReleaseOffer.available(SITE, INSTALLED, OFFERED, NOW));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Version> approved = new AtomicReference<>();
        AtomicInteger installs = new AtomicInteger();
        ReleaseJobs.Operations operations = new ReleaseJobs.Operations()
        {
            @Override
            public ReleaseOffer check(ReleaseSweep ignored, IProgressMonitor monitor)
            {
                return ignored.ledger().current();
            }

            @Override
            public ReleaseOffer install(ReleaseSweep ignored, Version version,
                IProgressMonitor monitor)
            {
                installs.incrementAndGet();
                approved.set(version);
                entered.countDown();
                try
                {
                    release.await(10, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                ReleaseOffer after = ReleaseOffer.restartPending(SITE, INSTALLED, version, NOW);
                ignored.ledger().publish(after);
                return after;
            }
        };
        ReleaseJobs jobs = new ReleaseJobs(sweep, operations);
        SelfUpkeepTool tool = toolUsing(sweep, jobs);
        Map<String, String> params = installParams(OFFERED.toString());

        long started = System.nanoTime();
        String json = tool.execute(params);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertTrue("install must return without waiting for the job, took " + elapsedMillis //$NON-NLS-1$
            + " ms: " + json, elapsedMillis < 5_000L);
        assertTrue(json, json.contains("\"state\": \"installing\"") //$NON-NLS-1$
            || json.contains("\"state\":\"installing\"")); //$NON-NLS-1$
        assertTrue("the tool must start the shared job runner", //$NON-NLS-1$
            entered.await(10, TimeUnit.SECONDS));
        assertEquals("the exact offered version is what the job installs", OFFERED, approved.get()); //$NON-NLS-1$
        assertTrue(jobs.isBusy());

        String busy = tool.execute(params);
        assertTrue(busy, busy.contains("\"success\":false") || busy.contains("\"success\": false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(busy, busy.contains("already running")); //$NON-NLS-1$
        assertEquals("a second install while the job runs must not start another job", 1, //$NON-NLS-1$
            installs.get());

        release.countDown();
        long deadline = System.currentTimeMillis() + 10_000L;
        while (jobs.isBusy() && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(20L);
        }
        assertFalse("the install job has to finish", jobs.isBusy()); //$NON-NLS-1$
        String status = tool.execute(Map.of("action", "status")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(status, status.contains("restart_pending")); //$NON-NLS-1$
    }

    /**
     * A stale confirmation names the version the user saw, while the offer has moved on to a newer
     * one before the call arrives. Nothing may be queued for the version the user never approved.
     */
    @Test
    public void aChangedOfferRefusesTheVersionTheUserSawBeforeTheQueue() throws Exception
    {
        ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
        sweep.ledger().publish(ReleaseOffer.available(SITE, INSTALLED, OFFERED, NOW));
        RecordingOperations operations = new RecordingOperations(sweep);
        ReleaseJobs jobs = new ReleaseJobs(sweep, operations);
        SelfUpkeepTool tool = toolUsing(sweep, jobs);
        String seenByUser = OFFERED.toString();
        ReleaseOffer newer = ReleaseOffer.available(SITE, INSTALLED, NEXT, NOW + 1_000L);
        sweep.ledger().publish(newer);

        String json = tool.execute(installParams(seenByUser));

        assertTrue("a stale confirmation has to be refused: " + json, //$NON-NLS-1$
            failed(json));
        assertTrue(json, json.contains(seenByUser));
        assertTrue(json, json.contains(NEXT.toString()));
        assertEquals("a stale confirmation must not reach the installer", 0, //$NON-NLS-1$
            operations.installs.get());
        assertFalse("a stale confirmation must not start a job", jobs.isBusy()); //$NON-NLS-1$
        assertEquals(ReleaseOffer.State.UPDATE_AVAILABLE, sweep.ledger().current().state());
        assertEquals("the newer offer stays on the table", NEXT, sweep.ledger().current().offered()); //$NON-NLS-1$
    }

    /**
     * A missing, malformed or different version is refused before a job is queued. Each case gets a
     * fresh ledger and a recording installer, so no live p2 is involved.
     */
    @Test
    public void aMissingInvalidOrMismatchingVersionIsRefusedBeforeTheQueue() throws Exception
    {
        String[] candidates = {null, "   ", "not-a-version", NEXT.toString()}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String[] labels = {"missing", "blank", "malformed", "mismatch"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (int i = 0; i < candidates.length; i++)
        {
            ReleaseSweep sweep = new ReleaseSweep(() -> new PreferenceStore());
            sweep.ledger().publish(ReleaseOffer.available(SITE, INSTALLED, OFFERED, NOW));
            RecordingOperations operations = new RecordingOperations(sweep);
            ReleaseJobs jobs = new ReleaseJobs(sweep, operations);
            SelfUpkeepTool tool = toolUsing(sweep, jobs);
            Map<String, String> params = installParams(candidates[i]);

            String json = tool.execute(params);

            assertTrue(labels[i] + " version must be refused: " + json, failed(json)); //$NON-NLS-1$
            assertTrue(labels[i] + " must mention the version: " + json, //$NON-NLS-1$
                json.toLowerCase(Locale.ROOT).contains("version")); //$NON-NLS-1$
            assertEquals(labels[i] + " version must not reach the installer", 0, //$NON-NLS-1$
                operations.installs.get());
            assertFalse(labels[i] + " version must not start a job", jobs.isBusy()); //$NON-NLS-1$
            assertEquals(ReleaseOffer.State.UPDATE_AVAILABLE, //$NON-NLS-1$
                sweep.ledger().current().state());
        }
    }

    private static Map<String, String> installParams(String version)
    {
        Map<String, String> params = new HashMap<>();
        params.put("action", "install"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("restart", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        if (version != null)
        {
            params.put("version", version); //$NON-NLS-1$
        }
        return params;
    }

    private static boolean failed(String json)
    {
        return json.contains("\"success\":false") || json.contains("\"success\": false"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Records an install without p2: it publishes the restart-pending answer the way the real
     * operation does.
     */
    private static final class RecordingOperations
        implements ReleaseJobs.Operations
    {
        private final ReleaseSweep sweep;

        private final AtomicInteger installs = new AtomicInteger();

        private RecordingOperations(ReleaseSweep sweep)
        {
            this.sweep = sweep;
        }

        @Override
        public ReleaseOffer check(ReleaseSweep ignored, IProgressMonitor monitor)
        {
            return ignored.ledger().current();
        }

        @Override
        public ReleaseOffer install(ReleaseSweep ignored, Version version, IProgressMonitor monitor)
        {
            installs.incrementAndGet();
            ReleaseOffer after = ReleaseOffer.restartPending(SITE, INSTALLED, version, NOW);
            sweep.ledger().publish(after);
            return after;
        }
    }

    /**
     * The tool's test constructor is package-private in the ops package; this test lives in the
     * upkeep package so it can build the real job runner with recording operations.
     *
     * @param sweep the sweep the tool reads
     * @param jobs the job runner the tool starts through
     * @return the tool
     * @throws Exception when the seam is gone
     */
    private static SelfUpkeepTool toolUsing(ReleaseSweep sweep, ReleaseJobs jobs) throws Exception
    {
        Constructor<SelfUpkeepTool> constructor = SelfUpkeepTool.class
            .getDeclaredConstructor(ReleaseSweep.class, ReleaseJobs.class);
        constructor.setAccessible(true);
        return constructor.newInstance(sweep, jobs);
    }
}
