/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.support.PendingEnvelope;
import ru.aiedt.mcp.server.support.PendingExecutor;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.TaskDirectory;

/**
 * A {@code tasks/get} that lands between {@code await()} dropping a refused run and the task's own
 * {@code settle} must not cost the task the refusal the run produced.
 * <p>
 * The window is real. A typed argument refusal thrown on the worker is published on the entry
 * before the worker's answer settles the future, and {@code await()} drops the entry on reading it.
 * Until the future completes and its {@code whenComplete} callbacks run, the entry is in no domain
 * and the task has not settled: a {@code tasks/get} in that stretch reads {@code refresh()}, which
 * takes the key's absence as final and fails the task on the generic "no longer held" sentence.
 * {@code settle} then finds a terminal task and leaves it, so the refusal is never readable through
 * the task again - and the sentence tells a client that moved to tasks to start over a run that
 * did finish, with a refusal the same arguments will produce again.
 * </p>
 * <p>
 * The order is forced, not raced. The worker is held at its own exit - after the refusal is
 * published and before the future completes - while the repeat call collects the refusal and a
 * poll reads the task. The hold is the registry's own exit hook, so it sits on the production
 * path: nothing of the registry, the executor, the directory or the router is replaced.
 * </p>
 */
public class ATasksGetBetweenTheDropAndSettleTest
{
    private TaskDirectory directory;

    private String runKey;

    /** Every latch a worker may be parked on, released in {@link #releaseRuns()} whatever happened. */
    private final List<CountDownLatch> parked = new ArrayList<>();

    @Before
    public void emptyDirectory()
    {
        directory = TaskDirectory.getInstance();
        directory.clear();
        runKey = null;
        parked.clear();
    }

    @After
    public void releaseRuns()
    {
        for (CountDownLatch latch : parked)
        {
            latch.countDown();
        }
        if (runKey != null)
        {
            PendingWorkRegistry.GENERIC.remove(runKey);
        }
        directory.clear();
    }

    /**
     * The refusal a repeat call collects is the task's result when a poll read the task in between.
     * <p>
     * Fails on the current code: the poll in the window fails the task on the generic sentence, and
     * the refusal the registry went on to hold never reaches the task.
     * </p>
     *
     * @throws Exception when the run cannot be driven through its refusal
     */
    @Test
    public void aPollBetweenTheAwaitsDropAndTheSettleKeepsTheRefusalReadable() throws Exception
    {
        CountDownLatch letItRefuse = park();
        CountDownLatch letTheBodyLeave = park();
        CountDownLatch bodyAtItsExit = new CountDownLatch(1);
        ArgumentValueRefusedException refusal = new ArgumentValueRefusedException("dryRun", "perhaps", //$NON-NLS-1$ //$NON-NLS-2$
            "is not a boolean", "true or false"); //$NON-NLS-1$ //$NON-NLS-2$

        // Call 1: the soft wait runs out while the body is still parked, so the call answers
        // Pending - the answer the router turns into a task.
        runKey = PendingWorkRegistry.computeRunKey("drop-and-settle", //$NON-NLS-1$
            Long.toString(System.nanoTime()));
        String first = PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", runKey, 1L, () -> { //$NON-NLS-1$
            hold(letItRefuse);
            throw refusal;
        }, null);
        assertTrue("the first call must answer Pending, not wait for the body", //$NON-NLS-1$
            PendingEnvelope.isCandidate(first));

        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.GENERIC.get(runKey);
        assertNotNull(entry);
        // The hold: the body's own exit. By then the worker has caught the refusal, published it on
        // the entry and built the refusal document, and the future has not completed yet.
        entry.attachWorkExit(() -> {
            bodyAtItsExit.countDown();
            hold(letTheBodyLeave);
        });

        // What the router does with a Pending answer for a caller that understands tasks.
        TaskDirectory.Task task = directory.open(runKey, "probe", "probe", new LinkedHashMap<String, String>()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        letItRefuse.countDown();
        assertTrue("the worker never reached its exit", bodyAtItsExit.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$

        // Order, first half: the refusal is published and the task has not settled.
        assertEquals("nothing has completed the future, so the task still works", //$NON-NLS-1$
            TaskDirectory.WORKING, task.status);
        assertNotNull("the entry is tracked until a caller collects the refusal", //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(runKey));

        // Call 2: the same call again. await() reads the published refusal, drops the entry, and
        // only then throws it to the caller.
        try
        {
            PendingExecutor.resume(PendingWorkRegistry.GENERIC, "probe", runKey, 1_000L, null); //$NON-NLS-1$
            fail("the repeat call must collect the refusal, not an answer"); //$NON-NLS-1$
        }
        catch (ArgumentValueRefusedException collected)
        {
            assertSame(refusal, collected);
        }
        assertNull("await() drops the entry before it throws", PendingWorkRegistry.GENERIC.get(runKey)); //$NON-NLS-1$
        assertNull("no domain holds the key any more", PendingWorkRegistry.domainOf(runKey)); //$NON-NLS-1$
        assertEquals("the body is still at its exit: nothing has settled the task", //$NON-NLS-1$
            TaskDirectory.WORKING, task.status);

        // tasks/get lands in the window.
        TaskDirectory.Task inTheWindow = directory.poll(task.taskId);

        // Let the body leave: the future completes and its callbacks run, settle among them.
        letTheBodyLeave.countDown();
        awaitTheRegistryStampedItsResult(entry);
        assertTrue("the run's answer was the refusal document: " + entry.cachedResult, //$NON-NLS-1$
            entry.cachedResult.contains("dryRun")); //$NON-NLS-1$

        // A refused run fails its task - that part is right.
        TaskDirectory.Task after = directory.poll(task.taskId);
        assertEquals(TaskDirectory.FAILED, after.status);

        // What the run produced must be readable through the task, now that everything has settled.
        assertNotNull("the refusal the run produced must be the task's result. In the window the " //$NON-NLS-1$
            + "poll answered status=" + inTheWindow.status + " failure=" + inTheWindow.failure //$NON-NLS-1$
            + "; after settle the task answers failure=" + after.failure //$NON-NLS-1$
            + "; the registry held the refusal document: " + entry.cachedResult, //$NON-NLS-1$
            after.result);
        assertTrue(after.result, after.result.contains("dryRun")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("a refusal goes out as the result, not as a JSON-RPC error", //$NON-NLS-1$
            McpRequestRouter.failureOf(after));
    }

    /** A latch a worker parks on, released by {@link #releaseRuns()} when a test ends early. */
    private CountDownLatch park()
    {
        CountDownLatch latch = new CountDownLatch(1);
        parked.add(latch);
        return latch;
    }

    /** Parks a worker on a latch, for a while bounded so a failed test cannot hang the pool. */
    private static void hold(CountDownLatch latch)
    {
        try
        {
            latch.await(10, TimeUnit.SECONDS);
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Waits until the registry's own completion callback has stamped the run's answer, which is the
     * last of the future's callbacks to run, so by then the task's {@code settle} has run too.
     * <p>
     * A condition wait, not a sleep: the worker is released and this thread only yields until the
     * stamp is there, up to a bound.
     * </p>
     *
     * @param entry the run whose callbacks are running
     * @throws AssertionError when the stamp never came
     */
    private static void awaitTheRegistryStampedItsResult(PendingWorkRegistry.PendingEntry entry)
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (entry.cachedResult == null && System.nanoTime() < deadline)
        {
            Thread.yield();
        }
        assertNotNull("the worker never ran the future's completion callbacks", entry.cachedResult); //$NON-NLS-1$
    }
}
