/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import org.eclipse.core.runtime.ILogListener;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.RunningToolCall;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * A cancel holds the key from new runs until the domain's stopper has answered, and when it loses
 * its entry on the way it neither holds the key nor asks the stopper.
 * <p>
 * The key is reused: a refusal collected by {@code await()} drops its entry, and the next call
 * starts another run under the same key. Two windows around the drop used to let a new run take
 * the key. Before the drop, the identity check and the removal are two steps, and a repeat that
 * collected the refusal between them left the removal answering {@code false} while the drop went
 * on: it put the old entry under the key in {@code stopping} and asked the stopper, which found
 * the new run. After the drop, the old body could leave before the stopper was asked, and a new
 * run took the key in that gap. Now a cancel of the key holds it from new runs from its first
 * look until the stopper has answered; a call made under the key meanwhile is refused, and the
 * new run starts once the cancel is over.
 * </p>
 * <p>
 * Both interleavings are forced, not raced, and nothing of the product is replaced. The old body
 * is held after its refusal is published and before it leaves: the worker logs the refusal on the
 * platform log at that point, and a log listener parks it there. The cancel is held inside the
 * drop by a dependent on the entry's own future, which the drop completes first, and after the
 * drop by the registry's own {@code afterEntryDetached} gate. The stopper is a double that records
 * the key it was asked for, what the key held at that moment, and whether a call made from inside
 * it was refused - that is, whether the key was still closed to new runs while it was asked.
 * </p>
 */
public class AStopperIsAskedOnlyWhileTheKeyHoldsTheCancelledRunTest
{
    private static final ArgumentValueRefusedException REFUSAL = new ArgumentValueRefusedException(
        "dryRun", "perhaps", "is not a boolean", "true or false"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    private TaskDirectory directory;

    /** Every latch a thread may be parked on, released in {@link #releaseAll()} whatever happened. */
    private final List<CountDownLatch> parked = new ArrayList<>();

    private final List<String> keysToClean = new ArrayList<>();

    /** The runs held after their refusal, their log listeners to remove afterwards. */
    private final List<Held> heldRuns = new ArrayList<>();

    /** The stopper doubles installed over the declared ones, to put back afterwards. */
    private final List<StopperDouble> doubles = new ArrayList<>();

    /** What the second run under the key waits on before it answers. */
    private CountDownLatch secondFinish;

    @Before
    public void emptyDirectory()
    {
        directory = TaskDirectory.getInstance();
        directory.clear();
        parked.clear();
        keysToClean.clear();
        heldRuns.clear();
        doubles.clear();
        secondFinish = null;
    }

    @After
    public void releaseAll()
    {
        PendingWorkRegistry.afterEntryDetached = null;
        for (CountDownLatch latch : parked)
        {
            latch.countDown();
        }
        for (Held held : heldRuns)
        {
            Activator.getDefault().getLog().removeLogListener(held.listener);
        }
        for (StopperDouble stopper : doubles)
        {
            PendingWorkRegistry.GENERIC.stopsWith(stopper.declared);
        }
        for (String key : keysToClean)
        {
            PendingWorkRegistry.GENERIC.remove(key);
        }
        directory.clear();
    }

    /**
     * A run that would take the key between the cancel's identity check and its removal is refused
     * while the cancel lasts, and the cancel that lost its entry neither holds the key nor asks the
     * stopper.
     *
     * @throws Exception when the runs cannot be driven
     */
    @Test
    public void aRunThatTakesTheKeyBetweenTheCheckAndTheDropIsLeftAlone() throws Exception
    {
        Held held = aRefusedRunHeldAfterItsRefusal("took-key-between-check-and-drop");
        StopperDouble stopper = installStopperDouble();

        // The hold inside the cancel: the drop completes the entry's tracking future before it
        // writes stopping or removes the entry, and a dependent registered last runs first inside
        // that completion. By then the identity check has passed.
        CountDownLatch cancelAtTheCancel = new CountDownLatch(1);
        CountDownLatch letTheCancelGoOn = park();
        held.entry.future.whenComplete((produced, thrown) -> {
            cancelAtTheCancel.countDown();
            hold(letTheCancelGoOn);
        });
        AtomicBoolean cancelled = new AtomicBoolean();
        Thread canceller = new Thread(() -> cancelled.set(directory.cancel(held.task.taskId)),
            "cancel-between-check-and-drop"); //$NON-NLS-1$
        canceller.setDaemon(true);
        canceller.start();
        assertTrue("the cancel never reached its drop", cancelAtTheCancel.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$

        // Meanwhile the repeat call collects the refusal, which drops the entry the cancel has
        // just checked.
        try
        {
            PendingExecutor.resume(PendingWorkRegistry.GENERIC, "probe", held.key, 1_000L, null); //$NON-NLS-1$
            fail("the repeat call must collect the refusal, not an answer"); //$NON-NLS-1$
        }
        catch (ArgumentValueRefusedException collected)
        {
            assertSame(REFUSAL, collected);
        }
        assertNull("await() drops the entry the cancel checked", PendingWorkRegistry.GENERIC.get(held.key)); //$NON-NLS-1$

        // The key is being cancelled: the next call is refused, and nothing starts under it.
        assertRefusedWhileTheKeyIsBeingCancelled(held.key);

        letTheCancelGoOn.countDown();
        canceller.join(10_000L);
        assertFalse("the cancel never returned", canceller.isAlive()); //$NON-NLS-1$
        assertTrue(cancelled.get());
        assertEquals(TaskDirectory.CANCELLED, held.task.status);

        // The cancel lost its entry: no stopper was asked for it, and no hold was left behind.
        assertTrue("the stopper was asked although the cancel lost its entry: asked=" + stopper.asked //$NON-NLS-1$
            + " holder=" + stopper.holder, stopper.asked.isEmpty());

        // The key is free again: the new run takes it, and a repeat finds that run.
        PendingWorkRegistry.PendingEntry secondEntry = startANewRunUnderTheKey(held.key);
        TaskDirectory.Task fresh = directory.open(held.key, "probe", "probe", //$NON-NLS-1$ //$NON-NLS-2$
            new LinkedHashMap<String, String>());
        assertSame("a repeat under the key must find the new run, not be refused for the old one", //$NON-NLS-1$
            secondEntry, PendingWorkRegistry.GENERIC.getOrStart(held.key, () -> "must not run")); //$NON-NLS-1$

        // The new run itself is untouched.
        assertFalse("the cancel raised the new run's flag", secondEntry.cancellation.isCancelled()); //$NON-NLS-1$
        assertSame("the new run must stay tracked under the key", secondEntry, //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(held.key));
        assertFalse("the new run's future must stay open", secondEntry.future.isDone()); //$NON-NLS-1$
        assertEquals(TaskDirectory.WORKING, fresh.status);

        // Both bodies leave: the new run answers its own result.
        held.letTheBodyGoOn.countDown();
        secondFinish.countDown();
        awaitTheTaskSettled(fresh.taskId, secondEntry);
        assertEquals(TaskDirectory.COMPLETED, fresh.status);
        assertEquals("the second answer", fresh.result); //$NON-NLS-1$
    }

    /**
     * A run that would take the key after the cancel's removal but before the stopper is asked is
     * refused while the cancel lasts, so the stopper finds the cancelled run and nothing else. The
     * stopper is still asked, once, and asked before the key is let go: a call made from inside the
     * stopper is refused. The hold from repeats while the old body still executes is asserted on
     * the way: that part is the registry's standing contract and must survive.
     *
     * @throws Exception when the runs cannot be driven
     */
    @Test
    public void aRunThatTakesTheKeyAfterTheDropBeforeTheStopperIsLeftAlone() throws Exception
    {
        Held held = aRefusedRunHeldAfterItsRefusal("took-key-after-the-drop");
        StopperDouble stopper = installStopperDouble();

        // The hold after the drop: the registry's own gate, once the entry has left the map and
        // before the cancel goes on to the stopper.
        CountDownLatch atTheGate = new CountDownLatch(1);
        CountDownLatch letTheGateGoOn = park();
        PendingWorkRegistry.afterEntryDetached = () -> {
            atTheGate.countDown();
            hold(letTheGateGoOn);
        };
        AtomicBoolean cancelled = new AtomicBoolean();
        Thread canceller = new Thread(() -> cancelled.set(directory.cancel(held.task.taskId)),
            "cancel-at-the-gate"); //$NON-NLS-1$
        canceller.setDaemon(true);
        canceller.start();
        assertTrue("the cancel never dropped the entry", atTheGate.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        assertNull("the entry left the key", PendingWorkRegistry.GENERIC.get(held.key)); //$NON-NLS-1$

        // While the old body still executes, the key is held - by the body's hold and by the
        // cancel in progress alike - and a repeat is refused, not started.
        assertARepeatIsRefused(held.key);

        // The old body leaves. The key is still being cancelled, so the next call is refused
        // until the stopper has answered - nothing can take the key in that gap any more.
        held.letTheBodyGoOn.countDown();
        awaitTheBodyLeft(held.entry);
        assertRefusedWhileTheKeyIsBeingCancelled(held.key);

        letTheGateGoOn.countDown();
        canceller.join(10_000L);
        assertFalse("the cancel never returned", canceller.isAlive()); //$NON-NLS-1$
        assertTrue(cancelled.get());
        assertEquals(TaskDirectory.CANCELLED, held.task.status);

        // The stopper was asked, once, as for any cancel - and asked while the key was still
        // closed to new runs: a call made from inside the stopper was refused. So what it found
        // under the key was the cancelled run or nothing, never another run.
        assertEquals("the stopper is asked once for the cancelled key, as usual", 1, stopper.asked.size()); //$NON-NLS-1$
        assertTrue("the key must still be closed to new runs while the stopper is asked: " //$NON-NLS-1$
            + stopper.closedWhenAsked, stopper.closedWhenAsked.contains(Boolean.TRUE)); //$NON-NLS-1$
        for (PendingWorkRegistry.PendingEntry seen : stopper.holder)
        {
            assertTrue("the stopper saw another run under the key: " + stopper.holder, //$NON-NLS-1$
                seen == null || seen == held.entry);
        }

        // The cancel is over: the key is free, and the new run takes it.
        PendingWorkRegistry.PendingEntry secondEntry = startANewRunUnderTheKey(held.key);
        TaskDirectory.Task fresh = directory.open(held.key, "probe", "probe", //$NON-NLS-1$ //$NON-NLS-2$
            new LinkedHashMap<String, String>());
        assertFalse("the stopper reached the new run's flag", secondEntry.cancellation.isCancelled()); //$NON-NLS-1$
        assertSame("the new run must stay tracked under the key", secondEntry, //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(held.key));
        assertFalse("the new run's future must stay open", secondEntry.future.isDone()); //$NON-NLS-1$
        assertEquals(TaskDirectory.WORKING, fresh.status);

        secondFinish.countDown();
        awaitTheTaskSettled(fresh.taskId, secondEntry);
        assertEquals(TaskDirectory.COMPLETED, fresh.status);
        assertEquals("the second answer", fresh.result); //$NON-NLS-1$
    }

    /** A refused run, opened as a task and held after its refusal is published, before it leaves. */
    private static final class Held
    {
        String key;

        PendingWorkRegistry.PendingEntry entry;

        TaskDirectory.Task task;

        /** Counted down when the worker logs its refusal: the refusal is published by then. */
        final CountDownLatch atTheLog = new CountDownLatch(1);

        /** What lets the worker go on from the log to its exit. */
        final CountDownLatch letTheBodyGoOn = new CountDownLatch(1);

        ILogListener listener;
    }

    /**
     * Records every key the stopper is asked for, what that key held at that moment, and whether
     * the key was still closed to new runs then: a call made from inside the stopper must be
     * refused, or the stopper is being asked after the key was let go.
     */
    private static final class StopperDouble implements Function<String, PendingWorkRegistry.StopOutcome>
    {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());

        final List<PendingWorkRegistry.PendingEntry> holder =
            Collections.synchronizedList(new ArrayList<>());

        /** Per ask: whether a call under the key was refused while the stopper was being asked. */
        final List<Boolean> closedWhenAsked = Collections.synchronizedList(new ArrayList<>());

        Function<String, PendingWorkRegistry.StopOutcome> declared;

        @Override
        public PendingWorkRegistry.StopOutcome apply(String key)
        {
            asked.add(key);
            holder.add(PendingWorkRegistry.GENERIC.get(key));
            closedWhenAsked.add(Boolean.valueOf(aCallUnder(key).contains("stillStopping"))); //$NON-NLS-1$
            return PendingWorkRegistry.StopOutcome.STOPPED;
        }
    }

    /**
     * Starts a run that answers Pending, opens its task, lets the worker throw its refusal and
     * parks the worker on the platform log line it writes right after publishing the refusal.
     * <p>
     * By that line the refusal is readable by {@code await()}, and the body has not left: the
     * run still counts as executing. The log is where the registry reports a typed refusal, so
     * the hold sits on the production path and replaces nothing.
     * </p>
     *
     * @param what tells the run's key apart
     * @return the held run
     * @throws Exception when the worker cannot be driven to the line
     */
    private Held aRefusedRunHeldAfterItsRefusal(String what) throws Exception
    {
        assertNotNull("the platform log is what holds the worker after its refusal", //$NON-NLS-1$
            Activator.getDefault());
        CountDownLatch letItRefuse = park();
        Held held = new Held();
        held.key = PendingWorkRegistry.computeRunKey(what, Long.toString(System.nanoTime()));
        keysToClean.add(held.key);
        held.listener = (status, plugin) -> {
            if (String.valueOf(status.getMessage()).contains("runKey=" + held.key)) //$NON-NLS-1$
            {
                held.atTheLog.countDown();
                hold(held.letTheBodyGoOn);
            }
        };
        Activator.getDefault().getLog().addLogListener(held.listener);
        heldRuns.add(held);
        String first = PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", held.key, 1L, () -> { //$NON-NLS-1$
            hold(letItRefuse);
            throw REFUSAL;
        }, null);
        assertTrue(PendingEnvelope.isCandidate(first));
        held.entry = PendingWorkRegistry.GENERIC.get(held.key);
        assertNotNull(held.entry);
        held.task = directory.open(held.key, "probe", "probe", new LinkedHashMap<String, String>()); //$NON-NLS-1$ //$NON-NLS-2$
        letItRefuse.countDown();
        assertTrue("the worker never reached the log line after its refusal", //$NON-NLS-1$
            held.atTheLog.await(10, TimeUnit.SECONDS));
        // Order: the refusal is published and the body is still executing.
        assertTrue("the body must still count as executing after its refusal was logged", //$NON-NLS-1$
            held.entry.workIsRunning());
        return held;
    }

    /** Puts a stopper double over the declared one of the shared read domain. */
    private StopperDouble installStopperDouble()
    {
        StopperDouble stopper = new StopperDouble();
        stopper.declared = PendingWorkRegistry.GENERIC.stopper();
        PendingWorkRegistry.GENERIC.stopsWith(stopper);
        doubles.add(stopper);
        return stopper;
    }

    /**
     * Starts a second run under the key from inside a call, so it carries a cancellation flag, and
     * holds it at its work. Records what releases it in {@link #secondFinish}.
     *
     * @param key the key the first run left
     * @return the new run's entry
     * @throws Exception when the new run cannot be driven
     */
    private PendingWorkRegistry.PendingEntry startANewRunUnderTheKey(String key) throws Exception
    {
        secondFinish = park();
        CountDownLatch finish = secondFinish;
        CountDownLatch atWork = new CountDownLatch(1);
        RunningToolCall call = new RunningToolCall(null, "probe", 28); //$NON-NLS-1$
        String second;
        ToolCallScope.enter(ToolCallScope.create(call));
        try
        {
            second = PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", key, 1L, () -> { //$NON-NLS-1$
                atWork.countDown();
                hold(finish);
                return "the second answer"; //$NON-NLS-1$
            }, null);
        }
        finally
        {
            ToolCallScope.exit();
        }
        assertTrue("the new run must answer Pending, not wait for its body", PendingEnvelope.isCandidate(second)); //$NON-NLS-1$
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.GENERIC.get(key);
        assertNotNull("the new run must be tracked under the key", entry); //$NON-NLS-1$
        assertTrue("the new run never began", atWork.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        assertNotNull("the new run carries its call's flag", entry.cancellation); //$NON-NLS-1$
        return entry;
    }

    /**
     * A call under a key whose cancel is in progress is refused, and nothing starts under it.
     *
     * @param key the key being cancelled
     */
    private static void assertRefusedWhileTheKeyIsBeingCancelled(String key)
    {
        String answer = aCallUnder(key);
        assertTrue("a call under a key being cancelled must be refused, not started: " + answer, //$NON-NLS-1$
            answer.contains("stillStopping")); //$NON-NLS-1$
        assertNull("nothing may start under a key being cancelled", //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(key));
    }

    /**
     * A call under a key held from repeats - by an old body's hold or by a cancel in progress - is
     * refused, and nothing starts under it.
     *
     * @param key the held key
     */
    private static void assertARepeatIsRefused(String key)
    {
        String answer = aCallUnder(key);
        assertTrue("a repeat must be refused while the key is held: " + answer, //$NON-NLS-1$
            answer.contains("stillStopping")); //$NON-NLS-1$
        assertNull("nothing may start under a held key", //$NON-NLS-1$
            PendingWorkRegistry.GENERIC.get(key));
    }

    /** One call under the key, with a body that must never run. */
    private static String aCallUnder(String key)
    {
        return PendingExecutor.start(PendingWorkRegistry.GENERIC, "probe", key, 1L, () -> "must not run", //$NON-NLS-1$
            null);
    }

    /** A latch a thread may park on, released by {@link #releaseAll()} when a test ends early. */
    private CountDownLatch park()
    {
        CountDownLatch latch = new CountDownLatch(1);
        parked.add(latch);
        return latch;
    }

    /** Parks a thread on a latch, for a while bounded so a failed test cannot hang anything. */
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

    /** Waits for a run's body to leave, by its own record rather than by a fixed time. */
    private static void awaitTheBodyLeft(PendingWorkRegistry.PendingEntry entry)
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!entry.workHasLeft() && System.nanoTime() < deadline)
        {
            Thread.yield();
        }
        assertTrue("the old body never left", entry.workHasLeft()); //$NON-NLS-1$
    }

    /**
     * Waits until the task has stopped moving and the registry has stamped the run's answer, by
     * polling the task: a condition wait, not a sleep.
     *
     * @param taskId the task to wait for
     * @param entry the run whose callbacks are running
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
        assertTrue("the task never settled: status=" + task.status, task.isTerminal()); //$NON-NLS-1$
        assertNotNull("the worker never ran the future's completion callbacks", entry.cachedResult); //$NON-NLS-1$
    }
}
