/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Exercises the task layer over the pending machinery: what a poll reports while work runs, what it
 * reports once the work is done, and the two ways a task ends without an answer.
 */
public class TaskDirectoryTest
{
    private TaskDirectory directory;

    private final java.util.List<String> keysToClean = new java.util.ArrayList<>();

    @Before
    public void emptyDirectory()
    {
        directory = TaskDirectory.getInstance();
        directory.clear();
    }

    @After
    public void releaseRuns()
    {
        for (String key : keysToClean)
        {
            PendingWorkRegistry.GENERIC.remove(key);
            PendingWorkRegistry.UPDATE.remove(key);
        }
        keysToClean.clear();
        directory.clear();
    }

    /** While the work runs, a poll says so and says nothing else. */
    @Test
    public void aPollDuringTheWorkSaysItIsWorking() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("still-going", release); //$NON-NLS-1$

        TaskDirectory.Task task = directory.open(key, "find_references", "find_references", args()); //$NON-NLS-1$ //$NON-NLS-2$

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.WORKING, polled.status);
        assertNull("nothing has finished, so there is nothing to report", polled.result); //$NON-NLS-1$
        assertFalse(polled.isTerminal());
        release.countDown();
    }

    /**
     * The first poll to find the work done takes the answer out and keeps it.
     * <p>
     * The keeping is the point. The registry drops a result when it is collected - right for a
     * caller that asked once - so without this the second poll of a completed task would find
     * nothing where the answer had been.
     * </p>
     */
    @Test
    public void aFinishedTaskKeepsItsAnswerForEveryLaterPoll() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("the answer", release); //$NON-NLS-1$
        release.countDown();
        awaitCompletion(key);

        TaskDirectory.Task task = directory.open(key, "code_review", "code_review", args()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(TaskDirectory.COMPLETED, directory.poll(task.taskId).status);
        assertEquals("the answer", directory.poll(task.taskId).result); //$NON-NLS-1$
        assertEquals("a second poll must report the same finished task", //$NON-NLS-1$
            "the answer", directory.poll(task.taskId).result);
        assertNotNull("the task keeps its own copy and does not consume the run: two tasks over " //$NON-NLS-1$
            + "one run would otherwise compete for a single result", //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(key));
    }

    /**
     * Two tasks over one run both get the answer.
     * <p>
     * Identical calls coalesce onto one entry in the registry. When a task took the answer OUT of
     * the registry, the second task found nothing and reported the run had vanished - so two agents
     * asking the same question got one answer and one lie. They are the same run, so they are now
     * the same task.
     * </p>
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void twoTasksOverOneRunAreOneTask() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("shared", release); //$NON-NLS-1$

        TaskDirectory.Task first = directory.open(key, "code_review", "code_review", args()); //$NON-NLS-1$ //$NON-NLS-2$
        TaskDirectory.Task second = directory.open(key, "code_review", "code_review", args()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("one run is one task", first.taskId, second.taskId); //$NON-NLS-1$
        release.countDown();
        awaitCompletion(key);
        awaitSettled(first.taskId);
        assertEquals("shared", directory.poll(first.taskId).result); //$NON-NLS-1$
        assertEquals("shared", directory.poll(second.taskId).result); //$NON-NLS-1$
    }

    /**
     * The answer lands when the work finishes, not when somebody happens to poll.
     * <p>
     * The registry drops an uncollected result after five minutes while a task advertises thirty.
     * Collecting on poll therefore made the advertised lifetime a promise the server could not
     * keep; subscribing to the work makes it one it does not have to.
     * </p>
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void theAnswerArrivesWithoutBeingPolledFor() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("unpolled", release); //$NON-NLS-1$
        TaskDirectory.Task task = directory.open(key, "find_references", "find_references", args()); //$NON-NLS-1$ //$NON-NLS-2$

        release.countDown();
        awaitCompletion(key);
        for (int attempt = 0; attempt < 100 && !task.isTerminal(); attempt++)
        {
            Thread.sleep(20L);
        }

        assertEquals("the task settled on its own", TaskDirectory.COMPLETED, task.status); //$NON-NLS-1$
        assertEquals("unpolled", task.result); //$NON-NLS-1$
    }

    /**
     * A key no domain holds is reported as failed, with the reason, rather than as working forever.
     * <p>
     * It happens for real: a caller of the older revision that re-issues the same call produces the
     * same key and collects the result, leaving the task holding a name for something that is gone.
     * Reporting {@code working} in that state would have a client polling until the TTL for an
     * answer that will never come.
     * </p>
     */
    @Test
    public void aTaskWhoseRunHasVanishedSaysSoInsteadOfWaitingForever()
    {
        TaskDirectory.Task task =
            directory.open("no-domain-has-this", "export_object", "export_object", args()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        TaskDirectory.Task polled = directory.poll(task.taskId);

        assertEquals(TaskDirectory.FAILED, polled.status);
        assertNotNull(polled.failure);
        assertTrue("the reason should name both ways this happens: " + polled.failure, //$NON-NLS-1$
            polled.failure.contains("collected") && polled.failure.contains("evicted")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Cancelling moves the task to its terminal state; work that began outside a call has no flag to
     * raise, and the message says it may still be running.
     */
    @Test
    public void cancellingIsTerminalAndSaysItIsCooperative() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("never collected", release); //$NON-NLS-1$
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.GENERIC.get(key);
        for (int attempt = 0; attempt < 250 && entry.beganAt == 0; attempt++)
        {
            Thread.sleep(20L);
        }
        assertTrue("the work began", entry.beganAt > 0); //$NON-NLS-1$
        TaskDirectory.Task task = directory.open(key, "update_database", "update_database", args()); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(directory.cancel(task.taskId));

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.CANCELLED, polled.status);
        assertTrue("a cancelled task must not be quietly revived by a later poll", //$NON-NLS-1$
            polled.isTerminal());
        assertTrue("the message should not promise the work stopped: " + polled.statusMessage, //$NON-NLS-1$
            polled.statusMessage.contains("may still be running")); //$NON-NLS-1$
        release.countDown();
    }

    /**
     * A cancel whose domain stopped the run before it launched its platform process says that
     * process was not started, not that the work may still be writing.
     */
    @Test
    public void aCancelThatPreventedTheLaunchSaysNothingWasStarted() throws Exception
    {
        java.util.function.Function<String, PendingWorkRegistry.StopOutcome> declared =
            PendingWorkRegistry.GENERIC.stopper();
        PendingWorkRegistry.GENERIC.stopsWith(runKey -> PendingWorkRegistry.StopOutcome.PREVENTED);
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            String key = start("prevented", release); //$NON-NLS-1$
            TaskDirectory.Task task = directory.open(key, "export_infobase", "export_infobase", args()); //$NON-NLS-1$ //$NON-NLS-2$

            assertTrue(directory.cancel(task.taskId));

            TaskDirectory.Task polled = directory.poll(task.taskId);
            assertEquals(TaskDirectory.CANCELLED, polled.status);
            assertTrue(polled.statusMessage, polled.statusMessage.contains("was not started")); //$NON-NLS-1$
            assertFalse(polled.statusMessage, polled.statusMessage.contains("may still be running")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            PendingWorkRegistry.GENERIC.stopsWith(declared);
        }
    }

    /**
     * A run that answers a refusal document fails the task, and the message names the step it
     * stopped at.
     * <p>
     * The registry's worker catches what a body throws and answers it as a refusal document, and
     * a tool that declines answers one of its own - both used to settle the task as completed,
     * so a caller polling a run that died read "finished" over the refusal it never saw.
     * </p>
     */
    @Test
    public void aRefusalAnswerFailsTheTaskAndNamesTheStepItStoppedAt() throws Exception
    {
        String step = "3 of 5 done (2 applied, 1 failed); now running add_field"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step,
            () -> ru.aiedt.mcp.server.wire.ToolResult.error("the object is not there").toJson(), //$NON-NLS-1$
            release);

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        awaitTheStepIsAnnounced(key);
        directory.poll(task.taskId);
        release.countDown();
        awaitCompletion(key);
        awaitSettled(task.taskId);

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals("a refusal answer is the task's failure, not its completion", //$NON-NLS-1$
            TaskDirectory.FAILED, polled.status);
        assertEquals("the object is not there", polled.failure); //$NON-NLS-1$
        assertTrue("the message must name the step the run stopped at: " + polled.statusMessage, //$NON-NLS-1$
            polled.statusMessage.startsWith("failed at " + step + ":")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A run whose body throws fails the task, and the message names the step it stopped at.
     * <p>
     * The throw reaches the task as the registry's refusal document, so this exercises the same
     * detection through the path a real failure takes: the body raising on the worker thread.
     * </p>
     */
    @Test
    public void aThrownRunFailsTheTaskAndNamesTheStepItStoppedAt() throws Exception
    {
        String step = "1 of 2 done (1 applied, 0 failed); now running set_object_property"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step, () -> {
            throw new IllegalStateException("the platform refused the write"); //$NON-NLS-1$
        }, release);

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        awaitTheStepIsAnnounced(key);
        directory.poll(task.taskId);
        release.countDown();
        awaitCompletion(key);
        awaitSettled(task.taskId);

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.FAILED, polled.status);
        assertTrue("the failure must carry what was thrown: " + polled.failure, //$NON-NLS-1$
            polled.failure.contains("the platform refused the write")); //$NON-NLS-1$
        assertTrue("the message must name the step the run stopped at: " + polled.statusMessage, //$NON-NLS-1$
            polled.statusMessage.startsWith("failed at " + step + ":")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Cancelling names the step the run had announced, beside what stopping came to. */
    @Test
    public void cancellingNamesTheStepTheRunHadAnnounced() throws Exception
    {
        String step = "4 of 9 done (4 applied, 0 failed); now running add_field"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step, () -> "never collected", release); //$NON-NLS-1$

        TaskDirectory.Task task = directory.open(key, "update_database", "update_database", args()); //$NON-NLS-1$ //$NON-NLS-2$
        awaitTheStepIsAnnounced(key);
        directory.poll(task.taskId);

        assertTrue(directory.cancel(task.taskId));

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.CANCELLED, polled.status);
        assertTrue("the message must name the step the run had announced: " //$NON-NLS-1$
            + polled.statusMessage,
            polled.statusMessage.startsWith("cancelled at " + step + ":")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("what stopping came to is still said", //$NON-NLS-1$
            polled.statusMessage.contains("may still be running")); //$NON-NLS-1$
        release.countDown();
    }

    /**
     * A markdown refusal fails the task as a JSON one does, and the message carries its first line.
     * <p>
     * The facades answer markdown, and the synchronous call marks a {@code **Error:**} head as
     * {@code isError}; a task over the same answer must fail with it.
     * </p>
     */
    @Test
    public void aMarkdownRefusalFailsTheTaskWithItsFirstLine() throws Exception
    {
        String step = "2 of 3 done (2 applied, 0 failed); now running add_table"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step,
            () -> "**Error:** Table Items is not on the form.\n\nAvailable: Goods, Services", //$NON-NLS-1$
            release);

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        awaitTheStepIsAnnounced(key);
        directory.poll(task.taskId);
        release.countDown();
        awaitCompletion(key);
        awaitSettled(task.taskId);

        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.FAILED, polled.status);
        assertEquals("failed at " + step + ": **Error:** Table Items is not on the form.", //$NON-NLS-1$ //$NON-NLS-2$
            polled.statusMessage);
        assertNotNull("the refusal stays the task's result, for tasks/result to answer", //$NON-NLS-1$
            polled.result);
    }

    /**
     * A run that announces a step and refuses before anyone polls still names that step.
     * <p>
     * The poll is what copies the note as the run goes; a run that ends first must not lose it.
     * </p>
     */
    @Test
    public void aRefusalBeforeAnyPollStillNamesTheStep() throws Exception
    {
        String step = "1 of 4 done (1 applied, 0 failed); now running add_group"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step,
            () -> ru.aiedt.mcp.server.wire.ToolResult.error("the group exists").toJson(), //$NON-NLS-1$
            release);
        awaitTheStepIsAnnounced(key);

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        release.countDown();
        awaitCompletion(key);
        awaitSettled(task.taskId);

        assertEquals("failed at " + step + ": the group exists", //$NON-NLS-1$ //$NON-NLS-2$
            directory.poll(task.taskId).statusMessage);
    }

    /** Cancelling before any poll names the step the run had announced. */
    @Test
    public void cancellingBeforeAnyPollNamesTheStep() throws Exception
    {
        String step = "2 of 9 done (2 applied, 0 failed); now running add_field"; //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        String key = startStepped(step, () -> "never collected", release); //$NON-NLS-1$
        awaitTheStepIsAnnounced(key);

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(directory.cancel(task.taskId));

        assertTrue("the message must name the step: " + task.statusMessage, //$NON-NLS-1$
            task.statusMessage.startsWith("cancelled at " + step + ":")); //$NON-NLS-1$ //$NON-NLS-2$
        release.countDown();
    }

    /**
     * A cancel that lands before the run's write reached the UI thread is a cancel: the task says
     * so, and the write the caller read as cancelled runs nothing when the display is pumped.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aCancelBeforeTheUiWriteStartedIsCancelledAndNothingIsWritten() throws Exception
    {
        org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getDefault();
        org.junit.Assume.assumeTrue(display.getThread() == Thread.currentThread());
        ru.aiedt.mcp.server.RunningToolCall call =
            new ru.aiedt.mcp.server.RunningToolCall(null, "edit_metadata", 11); //$NON-NLS-1$
        java.util.concurrent.atomic.AtomicBoolean wrote = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<UiSync.UiBusyException> refused =
            new java.util.concurrent.atomic.AtomicReference<>();
        CountDownLatch queued = new CountDownLatch(1);
        String key = startUiWrite(call, wrote, refused, runnable -> {
            display.asyncExec(runnable);
            queued.countDown();
        });

        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        // The worker has posted the write, but this thread owns the display and has pumped nothing.
        assertTrue("the run's write was never queued", queued.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
        assertTrue(directory.cancel(task.taskId));

        assertEquals(TaskDirectory.CANCELLED, directory.poll(task.taskId).status);
        drainTheQueue(display);
        assertFalse("a write cancelled before it started must not land when the queue is pumped", //$NON-NLS-1$
            wrote.get());
        assertNotNull("the run's own answer is the refusal, not a write", eventuallyRefusal(refused)); //$NON-NLS-1$
        assertFalse(refused.get() instanceof UiSync.UiOutcomeUnknownException);
        assertTrue("the refusal must come from cancellation, not an expired start budget", //$NON-NLS-1$
            refused.get().getMessage().contains("cancelled before it started")); //$NON-NLS-1$
    }

    /**
     * A cancel that lands after the run's write started on the UI thread cannot stop anything: the
     * task stays working until the write's actual outcome, and settles with that outcome.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aCancelAfterTheUiWriteStartedKeepsTheTaskWorkingUntilTheRealOutcome() throws Exception
    {
        org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getDefault();
        org.junit.Assume.assumeTrue(display.getThread() == Thread.currentThread());
        ru.aiedt.mcp.server.RunningToolCall call =
            new ru.aiedt.mcp.server.RunningToolCall(null, "edit_metadata", 12); //$NON-NLS-1$
        java.util.concurrent.atomic.AtomicBoolean wrote = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<TaskDirectory.Task> opened = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> statusRightAfterCancel = new java.util.concurrent.atomic.AtomicReference<>();
        String key = PendingWorkRegistry.computeRunKey("ui-write-started", String.valueOf(System.nanoTime())); //$NON-NLS-1$ //$NON-NLS-2$
        keysToClean.add(key);
        ToolCallScope.enter(ToolCallScope.create(call));
        try
        {
            PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(key, () ->
                UiSync.write("Catalog.X.Form.Y", 5_000L, () -> { //$NON-NLS-1$
                    wrote.set(true);
                    // On the UI thread, with the write in progress: the cancel is issued from
                    // inside the write because this thread is the one that owns the display.
                    directory.cancel(opened.get().taskId);
                    statusRightAfterCancel.set(opened.get().status);
                    return "{\"success\":true,\"written\":true}"; //$NON-NLS-1$
                }));
            entry.workKind = "edit_metadata"; //$NON-NLS-1$
            entry.startedBy = "edit_metadata"; //$NON-NLS-1$
        }
        finally
        {
            ToolCallScope.exit();
        }
        TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
        opened.set(task);
        pumpUntilTheRunIsDone(key, display);
        awaitSettled(task.taskId);

        assertEquals("a started write cannot be cancelled: the task keeps working", TaskDirectory.WORKING, //$NON-NLS-1$
            statusRightAfterCancel.get());
        TaskDirectory.Task polled = directory.poll(task.taskId);
        assertEquals(TaskDirectory.COMPLETED, polled.status);
        assertEquals("the task settles with the write's actual outcome", //$NON-NLS-1$
            "{\"success\":true,\"written\":true}", polled.result); //$NON-NLS-1$
        assertTrue(wrote.get());
    }


    /**
     * A cancel and a write's claim of its start are decided one before the other, never both.
     * <p>
     * The claim and the decision both need the call's cancellation flag's monitor. The test holds
     * that monitor while a claim and a cancel start, so neither can decide until it is let go and
     * whichever gets it first is the one that decides. Reading the claim and raising the flag
     * apart left a window between them: a write that claimed in it ran to the end while the task
     * went to {@code cancelled}.
     * </p>
     *
     * @throws Exception when the seeded runs cannot be driven
     */
    @Test
    public void aCancelRacingAWriteStartIsNeverCancelledWithAWriteThatRan() throws Exception
    {
        for (int round = 0; round < 150; round++)
        {
            ru.aiedt.mcp.server.RunningToolCall call =
                new ru.aiedt.mcp.server.RunningToolCall(null, "edit_metadata", 200 + round); //$NON-NLS-1$
            java.util.concurrent.atomic.AtomicBoolean wrote = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicReference<Runnable> posted = new java.util.concurrent.atomic.AtomicReference<>();
            String key = PendingWorkRegistry.computeRunKey("ui-write-race", String.valueOf(System.nanoTime())); //$NON-NLS-1$ //$NON-NLS-2$
            keysToClean.add(key);
            ToolCallScope scope = ToolCallScope.create(call);
            PendingWorkRegistry.PendingEntry entry;
            ToolCallScope.enter(scope);
            try
            {
                entry = PendingWorkRegistry.UPDATE.getOrStart(key, () -> {
                    try
                    {
                        return UiSync.writeOnUi(posted::set, "Catalog.X", 5_000L, () -> { //$NON-NLS-1$
                            wrote.set(true);
                            return "{\"success\":true,\"written\":true}"; //$NON-NLS-1$
                        });
                    }
                    catch (UiSync.UiBusyException busy)
                    {
                        return ru.aiedt.mcp.server.wire.ToolResult.error(busy.getMessage())
                            .put("tag", busy.tag()).toJson(); //$NON-NLS-1$
                    }
                });
                entry.workKind = "edit_metadata"; //$NON-NLS-1$
                entry.startedBy = "edit_metadata"; //$NON-NLS-1$
            }
            finally
            {
                ToolCallScope.exit();
            }
            TaskDirectory.Task task = directory.open(key, "edit_metadata", "edit_metadata", args()); //$NON-NLS-1$ //$NON-NLS-2$
            for (int attempt = 0; attempt < 500 && posted.get() == null; attempt++)
            {
                Thread.sleep(5L);
            }
            assertNotNull("the run's write was never queued", posted.get()); //$NON-NLS-1$

            Thread claim = new Thread(posted.get()::run, "race-claim-" + round); //$NON-NLS-1$
            Thread cancel = new Thread(() -> directory.cancel(task.taskId), "race-cancel-" + round); //$NON-NLS-1$
            claim.setDaemon(true);
            cancel.setDaemon(true);
            synchronized (scope.cancellation())
            {
                claim.start();
                cancel.start();
                Thread.sleep(2L);
            }
            claim.join(10_000L);
            cancel.join(10_000L);
            assertFalse("the claim has to finish within the join", claim.isAlive()); //$NON-NLS-1$
            assertFalse("the cancel has to finish within the join", cancel.isAlive()); //$NON-NLS-1$
            awaitTerminal(task.taskId);

            String status = directory.poll(task.taskId).status;
            if (wrote.get())
            {
                assertFalse("round " + round + ": a write that ran is not answered as cancelled", //$NON-NLS-1$
                    TaskDirectory.CANCELLED.equals(status));
            }
            else
            {
                assertEquals("round " + round + ": a write the cancel beat to the start is a cancel", //$NON-NLS-1$
                    TaskDirectory.CANCELLED, status);
            }
        }
    }
    /** A long JSON refusal is named by its first line, cut to the limit; the result keeps it whole. */
    @Test
    public void aLongJsonRefusalIsCutInTheMessage()
    {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 100; i++)
        {
            text.append("Catalog.Item").append(i).append(' ');
        }
        text.append("\nsecond line");
        String refused = TaskDirectory.Task.refusalTextOf(
            ru.aiedt.mcp.server.wire.ToolResult.error(text.toString()).toJson());

        assertEquals(TaskDirectory.Task.REFUSAL_LINE_LIMIT + 3, refused.length());
        assertTrue(refused.endsWith("...")); //$NON-NLS-1$
        assertFalse(refused.contains("second line")); //$NON-NLS-1$
    }

    /** A report that mentions an error below its head is an answer, and the task completes. */
    @Test
    public void aReportMentioningAnErrorCompletes() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String key = start("## Checks\n\n1 of 4 objects:\n**Error:** in Catalog.Items", release); //$NON-NLS-1$
        release.countDown();
        awaitCompletion(key);

        TaskDirectory.Task task = directory.open(key, "code_review", "code_review", args()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(TaskDirectory.COMPLETED, directory.poll(task.taskId).status);
    }

    /** An id nobody handed out is not a task, and cancelling one is not a success. */
    @Test
    public void anUnknownIdIsNotATask()
    {
        assertNull(directory.poll("made-up")); //$NON-NLS-1$
        assertNull("a null id must not throw", directory.poll(null)); //$NON-NLS-1$
        assertFalse(directory.cancel("made-up")); //$NON-NLS-1$
        assertFalse(directory.cancel(null));
    }

    /** Opening a task does not ask the work how it is getting on - the first poll does that. */
    @Test
    public void openingDoesNotPoll()
    {
        TaskDirectory.Task task = directory.open("anything", "op", "tool", args()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("a freshly opened task starts out working, whatever the run is doing", //$NON-NLS-1$
            TaskDirectory.WORKING, task.status);
        assertEquals(1, directory.size());
    }

    /** Arguments are copied, so a caller reusing its map cannot rewrite a task's history. */
    @Test
    public void argumentsAreCopiedNotBorrowed()
    {
        Map<String, String> mutable = args();
        TaskDirectory.Task task = directory.open("k", "op", "tool", mutable); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        mutable.put("fqn", "something else"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("CommonModule.Whatever", task.arguments.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String start(String produces, CountDownLatch release)
    {
        String key = PendingWorkRegistry.computeRunKey("test", produces, //$NON-NLS-1$
            String.valueOf(System.nanoTime()));
        keysToClean.add(key);
        PendingWorkRegistry.GENERIC.getOrStart(key, () -> {
            try
            {
                release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
            }
            return produces;
        });
        return key;
    }

    /**
     * Starts a run under the call's scope whose body is one UI write.
     *
     * @param call the call the write claims under
     * @param wrote set by the write body when it runs
     * @param refused takes the refusal when the write never started
     * @param post posts the UI runnable and signals that it is queued
     * @return the run's key
     */
    private String startUiWrite(ru.aiedt.mcp.server.RunningToolCall call,
        java.util.concurrent.atomic.AtomicBoolean wrote,
        java.util.concurrent.atomic.AtomicReference<UiSync.UiBusyException> refused,
        java.util.function.Consumer<Runnable> post)
    {
        String key = PendingWorkRegistry.computeRunKey("ui-write-queued", String.valueOf(System.nanoTime())); //$NON-NLS-1$ //$NON-NLS-2$
        keysToClean.add(key);
        ToolCallScope.enter(ToolCallScope.create(call));
        try
        {
            PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(key, () -> {
                try
                {
                    return UiSync.writeOnUi(post, "Catalog.X.Form.Y", 5_000L, () -> { //$NON-NLS-1$
                        wrote.set(true);
                        return "{\"success\":true,\"written\":true}"; //$NON-NLS-1$
                    });
                }
                catch (UiSync.UiBusyException busy)
                {
                    refused.set(busy);
                    return ru.aiedt.mcp.server.wire.ToolResult.error(busy.getMessage())
                        .put("tag", busy.tag()).toJson(); //$NON-NLS-1$
                }
            });
            entry.workKind = "edit_metadata"; //$NON-NLS-1$
            entry.startedBy = "edit_metadata"; //$NON-NLS-1$
        }
        finally
        {
            ToolCallScope.exit();
        }
        return key;
    }

    /** Pumps the display until its queue is empty. */
    private static void drainTheQueue(org.eclipse.swt.widgets.Display display)
    {
        while (display.readAndDispatch())
        {
            // every queued event gets its turn
        }
    }

    /**
     * Pumps the display until the run under the key has finished: the run's write is posted to
     * this thread, and nothing else would ever start it.
     *
     * @param key the run's key
     * @param display the display this thread owns
     * @throws InterruptedException when the wait is cut short
     */
    private static void pumpUntilTheRunIsDone(String key, org.eclipse.swt.widgets.Display display)
        throws InterruptedException
    {
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.get(key);
        assertNotNull(entry);
        for (int attempt = 0; attempt < 500 && !entry.isDone(); attempt++)
        {
            if (!display.readAndDispatch())
            {
                Thread.sleep(20L);
            }
        }
        assertTrue("the write never finished", entry.isDone()); //$NON-NLS-1$
        drainTheQueue(display);
    }

    /**
     * Waits for the run's body to have answered its refusal, on its own thread.
     *
     * @param refused where the body records the refusal
     * @return the refusal, or <code>null</code> when none came in time
     */
    private static UiSync.UiBusyException eventuallyRefusal(
        java.util.concurrent.atomic.AtomicReference<UiSync.UiBusyException> refused)
        throws InterruptedException
    {
        for (int attempt = 0; attempt < 250 && refused.get() == null; attempt++)
        {
            Thread.sleep(20L);
        }
        return refused.get();
    }

    /**
     * Starts a run that announces one step and then answers whatever the body says.
     *
     * @param step the progress note the run publishes before it parks
     * @param body what the run answers once released; may throw, which the registry answers as a
     *            refusal document
     * @param release what the body parks on
     * @return the run's key
     */
    private String startStepped(String step, java.util.function.Supplier<String> body,
        CountDownLatch release)
    {
        String key = PendingWorkRegistry.computeRunKey("stepped", step, //$NON-NLS-1$
            String.valueOf(System.nanoTime()));
        keysToClean.add(key);
        PendingWorkRegistry.GENERIC.getOrStart(key, entry -> {
            entry.progressNote = step;
            try
            {
                release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
            }
            return body.get();
        });
        return key;
    }

    /**
     * Waits until the run has published its note, so a poll issued after it records the step.
     *
     * @param key the run's key
     * @throws InterruptedException when the wait is cut short
     */
    private static void awaitTheStepIsAnnounced(String key) throws InterruptedException
    {
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.GENERIC.get(key);
        assertNotNull(entry);
        for (int attempt = 0; attempt < 250 && entry.progressNote == null; attempt++)
        {
            Thread.sleep(20L);
        }
        assertNotNull("the run never announced its step", entry.progressNote); //$NON-NLS-1$
    }

    private static void awaitCompletion(String key) throws InterruptedException
    {
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.GENERIC.get(key);
        assertNotNull(entry);
        for (int attempt = 0; attempt < 100 && !entry.isDone(); attempt++)
        {
            Thread.sleep(20L);
        }
        assertTrue("the work never finished", entry.isDone()); //$NON-NLS-1$
    }

    /**
     * Waits for a task to have taken the answer, not merely for the work to have finished.
     * <p>
     * The two are different moments. A task settles from the future's {@code whenComplete} callback,
     * which by definition runs AFTER the future reports itself done - so a poll issued between the
     * two sees a task that has not recorded anything yet. Waiting on {@code isDone} alone made this
     * suite fail about once in a long run of green ones.
     * </p>
     * <p>
     * The production order is the other way round and is deliberate: {@code settle} writes the
     * result before the status, so a reader that sees COMPLETED finds the result already there.
     * Nothing here is working around a defect - the test was watching the wrong signal.
     * </p>
     *
     * @param taskId the task to wait for
     * @throws InterruptedException when the wait is cut short
     */
    private void awaitSettled(String taskId) throws InterruptedException
    {
        for (int attempt = 0; attempt < 100; attempt++)
        {
            String status = directory.poll(taskId).status;
            if (TaskDirectory.COMPLETED.equals(status) || TaskDirectory.FAILED.equals(status))
            {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue("the task never recorded what the work produced", false); //$NON-NLS-1$
    }

    /**
     * Waits for a task to have stopped moving, whichever way it stopped.
     *
     * @param taskId the task to wait for
     * @throws InterruptedException when the wait is cut short
     */
    private void awaitTerminal(String taskId) throws InterruptedException
    {
        for (int attempt = 0; attempt < 500; attempt++)
        {
            if (directory.poll(taskId).isTerminal())
            {
                return;
            }
            Thread.sleep(10L);
        }
        assertTrue("the task never stopped moving: " + directory.poll(taskId).statusMessage, false); //$NON-NLS-1$
    }

    private static Map<String, String> args()
    {
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("fqn", "CommonModule.Whatever"); //$NON-NLS-1$ //$NON-NLS-2$
        return arguments;
    }
}
