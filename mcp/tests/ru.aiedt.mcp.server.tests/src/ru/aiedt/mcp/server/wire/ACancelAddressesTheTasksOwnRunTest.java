/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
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

import ru.aiedt.mcp.server.RunningToolCall;
import ru.aiedt.mcp.server.support.PendingEnvelope;
import ru.aiedt.mcp.server.support.PendingExecutor;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.TaskDirectory;
import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * Cancelling a task stops the run the task was opened for, not whatever run holds the key now.
 * <p>
 * The key is reused. A run that answered Pending is refused on its worker, the repeat call
 * collects the refusal - and {@code await()} drops the entry before the task settles - and the
 * call after that starts a new run under the same key, with a task of its own. The old task is
 * still {@code working} then, waiting for its own settle. Cancelling it by its id looked the key
 * up in the registry and found the NEW run there: its flag was raised and its entry dropped, so
 * the new run was cancelled by a handle that was never its.
 * </p>
 * <p>
 * The order is forced, not raced. The first body is held at its own exit - the refusal published,
 * the future not yet complete - while the repeat call collects the refusal. The new run starts
 * under a call scope, so it has a cancellation flag that a wrong cancel would raise and this test
 * can see standing clear.
 * </p>
 */
public class ACancelAddressesTheTasksOwnRunTest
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
     * A cancel of the old task leaves the run that took its key alone: its flag, its entry and its
     * answer are untouched, and its task completes with that answer.
     *
     * @throws Exception when the runs cannot be driven through their refusals and answers
     */
    @Test
    public void cancellingTheOldTaskLeavesTheRunThatTookItsKeyAlone() throws Exception
    {
        CountDownLatch letItRefuse = park();
        CountDownLatch letTheFirstBodyLeave = park();
        CountDownLatch firstAtItsExit = new CountDownLatch(1);
        ArgumentValueRefusedException refusal = new ArgumentValueRefusedException("dryRun", "perhaps", //$NON-NLS-1$ //$NON-NLS-2$
            "is not a boolean", "true or false"); //$NON-NLS-1$ //$NON-NLS-2$

        // The first run: Pending, a task, then a refusal published on the entry and the body held
        // at its exit - the same stretch the drop-and-settle test polls in.
        runKey = PendingWorkRegistry.computeRunKey("cancel-own-run", //$NON-NLS-1$
            Long.toString(System.nanoTime()));
        String first = PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", runKey, 1L, () -> { //$NON-NLS-1$
            hold(letItRefuse);
            throw refusal;
        }, null);
        assertTrue(PendingEnvelope.isCandidate(first));
        PendingWorkRegistry.PendingEntry firstEntry = PendingWorkRegistry.GENERIC.get(runKey);
        assertNotNull(firstEntry);
        firstEntry.attachWorkExit(() -> {
            firstAtItsExit.countDown();
            hold(letTheFirstBodyLeave);
        });
        TaskDirectory.Task old = directory.open(runKey, "probe", "probe", new LinkedHashMap<String, String>()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        letItRefuse.countDown();
        assertTrue("the first worker never reached its exit", firstAtItsExit.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$

        // The repeat call collects the refusal. await() drops the first entry before it throws,
        // and the old task has not settled: the first body is still at its exit.
        try
        {
            PendingExecutor.resume(PendingWorkRegistry.GENERIC, "probe", runKey, 1_000L, null); //$NON-NLS-1$
            fail("the repeat call must collect the refusal, not an answer"); //$NON-NLS-1$
        }
        catch (ArgumentValueRefusedException collected)
        {
            assertSame(refusal, collected);
        }
        assertNull(PendingWorkRegistry.GENERIC.get(runKey));
        assertEquals(TaskDirectory.WORKING, old.status);

        // The same call once more is a new run under the same key. Started inside a call, so the
        // run carries a cancellation flag that a wrong cancel would raise.
        CountDownLatch letTheSecondRunFinish = park();
        CountDownLatch secondAtWork = new CountDownLatch(1);
        RunningToolCall call = new RunningToolCall(null, "probe", 27); //$NON-NLS-1$
        String second;
        ToolCallScope.enter(ToolCallScope.create(call));
        try
        {
            second = PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", runKey, 1L, () -> { //$NON-NLS-1$
                secondAtWork.countDown();
                hold(letTheSecondRunFinish);
                return "the second answer"; //$NON-NLS-1$
            }, null);
        }
        finally
        {
            ToolCallScope.exit();
        }
        assertTrue(PendingEnvelope.isCandidate(second));
        PendingWorkRegistry.PendingEntry secondEntry = PendingWorkRegistry.GENERIC.get(runKey);
        assertNotNull(secondEntry);
        assertNotSame("a new run, not the one already collected", firstEntry, secondEntry); //$NON-NLS-1$
        assertTrue("the second worker never began", secondAtWork.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        assertNotNull("the new run carries its call's flag", secondEntry.cancellation); //$NON-NLS-1$

        // The router's step for the second Pending answer: a task of its own.
        TaskDirectory.Task fresh = directory.open(runKey, "probe", "probe", new LinkedHashMap<String, String>()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("a new run is a new task", old.taskId.equals(fresh.taskId)); //$NON-NLS-1$

        // The old task is cancelled by its own id.
        assertTrue(directory.cancel(old.taskId));
        assertEquals(TaskDirectory.CANCELLED, old.status);

        // Nothing of that reaches the new run.
        assertFalse("the cancel of the old task raised the new run's flag; the new task is " //$NON-NLS-1$
            + fresh.status + ", the entry under the key is " + PendingWorkRegistry.GENERIC.get(runKey), //$NON-NLS-1$
            secondEntry.cancellation.isCancelled());
        assertSame("the new run must stay tracked under the key", secondEntry, //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(runKey));
        assertFalse("the new run's future must stay open", secondEntry.future.isDone()); //$NON-NLS-1$
        assertEquals("the new task is still working", TaskDirectory.WORKING, fresh.status); //$NON-NLS-1$

        // Both bodies leave. The first settles the old task, already cancelled; the second answers
        // its own result.
        letTheFirstBodyLeave.countDown();
        letTheSecondRunFinish.countDown();
        awaitTheTaskSettled(fresh.taskId, secondEntry);
        assertEquals("the new task completes with its own answer", TaskDirectory.COMPLETED, fresh.status); //$NON-NLS-1$
        assertEquals("the second answer", fresh.result); //$NON-NLS-1$
        assertNull("an answer goes out as the result, not as a JSON-RPC error", //$NON-NLS-1$
            McpRequestRouter.failureOf(fresh));
        assertEquals(TaskDirectory.CANCELLED, old.status);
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
     * Waits until the task has stopped moving and the registry has stamped the run's answer - two
     * callbacks of one future, in an order the JDK does not promise, so both are waited for rather
     * than one standing for the other. A poll is what settles a task whose entry has left the
     * registry, so waiting through polls holds whichever runs first. A condition wait, not a sleep.
     *
     * @param taskId the task to wait for
     * @param entry the run whose callbacks are running
     * @throws AssertionError when either never came in time
     */
    private void awaitTheTaskSettled(String taskId, PendingWorkRegistry.PendingEntry entry)
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline
            && !(directory.poll(taskId).isTerminal() && entry.cachedResult != null))
        {
            Thread.yield();
        }
        TaskDirectory.Task task = directory.poll(taskId);
        assertNotNull(task);
        assertTrue("the task never settled: status=" + task.status + " message=" + task.statusMessage, //$NON-NLS-1$
            task.isTerminal());
        assertNotNull("the worker never ran the future's completion callbacks", entry.cachedResult); //$NON-NLS-1$
    }
}
