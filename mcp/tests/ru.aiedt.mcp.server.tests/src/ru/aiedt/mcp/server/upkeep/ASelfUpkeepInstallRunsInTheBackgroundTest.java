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
        Map<String, String> params = new HashMap<>();
        params.put("action", "install"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("restart", "false"); //$NON-NLS-1$ //$NON-NLS-2$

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
