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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What {@link UiSync#write} promises a mutator, driven through its dispatcher seam so both sides
 * of the start race are reached without a display.
 * <p>
 * A write differs from a read in what an answer costs. A read the waiter gave up on is a read
 * that can be repeated; a write that started while the caller read "nothing was changed" is a
 * write the caller repeats. So a write is either refused before it starts - and then nothing
 * changed, truly - or waited for to its real outcome, whatever reaches the waiter meanwhile.
 * </p>
 */
public class UiSyncWriteTest
{
    /** The target every message here has to name. */
    private static final String TARGET = "Catalog.Products.Form.ItemForm.Form"; //$NON-NLS-1$

    /**
     * A write that claimed its start keeps its result through an interrupt of the waiter: the
     * interrupt is noted and restored, the answer is the write's own.
     *
     * @throws Exception if the probe threads cannot be driven
     */
    @Test
    public void aClaimedWriteKeepsItsResultThroughAnInterruptOfTheWaiter() throws Exception
    {
        AtomicReference<Runnable> posted = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptRestored = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            try
            {
                result.set(UiSync.writeOnUi(posted::set, TARGET, 5_000L, () -> {
                    started.countDown();
                    await(release);
                    return "the real outcome"; //$NON-NLS-1$
                }));
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
            finally
            {
                interruptRestored.set(Thread.currentThread().isInterrupted());
            }
        }, "uisync-write-interrupted-waiter"); //$NON-NLS-1$
        writer.setDaemon(true);
        writer.start();
        awaitPosted(posted);
        // The "UI thread" claims the write and holds it.
        Thread ui = new Thread(posted.get()::run, "uisync-write-ui"); //$NON-NLS-1$
        ui.setDaemon(true);
        ui.start();
        assertTrue("the write has to start once the runnable runs", started.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        writer.interrupt();
        release.countDown();
        writer.join(10_000L);
        ui.join(10_000L);
        assertFalse("the waiter has to come back within the join", writer.isAlive()); //$NON-NLS-1$
        assertNull("an interrupt after the start is not a refusal: " + failure.get(), failure.get()); //$NON-NLS-1$
        assertEquals("the waiter reads the write's own outcome", "the real outcome", result.get()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the interrupt belongs to the waiter and is handed back", interruptRestored.get()); //$NON-NLS-1$
    }

    /**
     * A UI thread that never starts the write answers busy within the start budget, says nothing
     * was changed, and the queued runnable runs nothing when it is pumped afterwards.
     */
    @Test
    public void aHungUiAnswersBusyWithinTheStartBudgetAndTheWorkNeverRunsLater()
    {
        AtomicReference<Runnable> posted = new AtomicReference<>();
        AtomicBoolean ran = new AtomicBoolean();
        long before = System.nanoTime();
        try
        {
            UiSync.writeOnUi(posted::set, TARGET, 150L, () -> {
                ran.set(true);
                return "written"; //$NON-NLS-1$
            });
            fail("a UI thread that never started the write has to answer busy"); //$NON-NLS-1$
        }
        catch (UiSync.UiBusyException busy)
        {
            assertFalse("nothing started, so the answer is not the unknown outcome", //$NON-NLS-1$
                busy instanceof UiSync.UiOutcomeUnknownException);
            assertTrue(busy.getMessage(), busy.getMessage().contains("nothing was changed")); //$NON-NLS-1$
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
        assertTrue("the refusal came within the start budget, not after " + elapsedMs + " ms", //$NON-NLS-1$
            elapsedMs < 5_000L);
        assertNotNull("the runnable stays in the queue", posted.get()); //$NON-NLS-1$
        posted.get().run();
        assertFalse("a write the caller read as refused must not land when pumped later", ran.get()); //$NON-NLS-1$
    }

    /**
     * A cancel that lands before the write claims its start takes the queued write out: the waiter
     * is answered busy, and pumping the runnable afterwards runs nothing.
     *
     * @throws Exception if the probe thread cannot be driven
     */
    @Test
    public void aCancelBeforeTheStartTakesTheQueuedWriteOut() throws Exception
    {
        AtomicReference<Runnable> posted = new AtomicReference<>();
        AtomicBoolean ran = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ToolCallScope scope = ToolCallScope.create(null);
        Thread writer = new Thread(() -> {
            ToolCallScope.enter(scope);
            try
            {
                UiSync.writeOnUi(posted::set, TARGET, 5_000L, () -> {
                    ran.set(true);
                    return "written"; //$NON-NLS-1$
                });
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
            finally
            {
                ToolCallScope.exit();
            }
        }, "uisync-write-cancelled-waiter"); //$NON-NLS-1$
        writer.setDaemon(true);
        writer.start();
        awaitPosted(posted);
        scope.cancellation().cancel("cancelled by the test"); //$NON-NLS-1$
        writer.join(10_000L);
        assertFalse("the waiter has to come back within the join", writer.isAlive()); //$NON-NLS-1$
        assertTrue("a cancel before the start is a busy refusal, not " + failure.get(), //$NON-NLS-1$
            failure.get() instanceof UiSync.UiBusyException);
        assertFalse(failure.get() instanceof UiSync.UiOutcomeUnknownException);
        posted.get().run();
        assertFalse("the cancelled write must not run when pumped later", ran.get()); //$NON-NLS-1$
    }

    /**
     * A cancel that lands after the write claimed its start stops nothing: the waiter reads the
     * write's own outcome.
     *
     * @throws Exception if the probe threads cannot be driven
     */
    @Test
    public void aCancelAfterTheStartLeavesTheWaiterWithTheRealOutcome() throws Exception
    {
        AtomicReference<Runnable> posted = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ToolCallScope scope = ToolCallScope.create(null);
        Thread writer = new Thread(() -> {
            ToolCallScope.enter(scope);
            try
            {
                result.set(UiSync.writeOnUi(posted::set, TARGET, 5_000L, () -> {
                    started.countDown();
                    await(release);
                    return "landed"; //$NON-NLS-1$
                }));
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
            finally
            {
                ToolCallScope.exit();
            }
        }, "uisync-write-cancelled-late"); //$NON-NLS-1$
        writer.setDaemon(true);
        writer.start();
        awaitPosted(posted);
        Thread ui = new Thread(posted.get()::run, "uisync-write-ui-late"); //$NON-NLS-1$
        ui.setDaemon(true);
        ui.start();
        assertTrue(started.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        scope.cancellation().cancel("cancelled by the test, too late"); //$NON-NLS-1$
        release.countDown();
        writer.join(10_000L);
        ui.join(10_000L);
        assertFalse(writer.isAlive()); //$NON-NLS-1$
        assertNull("a cancel after the start is not a refusal: " + failure.get(), failure.get()); //$NON-NLS-1$
        assertEquals("landed", result.get()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A busy refusal keeps its tag and its message in the JSON shape. */
    @Test
    public void aBusyRefusalKeepsItsTagAndMessageInJson()
    {
        String json = UiSync.writeError(new UiSync.UiBusyException("The EDT UI thread did not start " //$NON-NLS-1$
            + "the write; nothing was changed"), TARGET).toJson(); //$NON-NLS-1$
        JsonObject answer = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("uiBusy", answer.get("tag").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("error").getAsString().startsWith("The EDT UI thread did not start")); //$NON-NLS-1$
    }

    /**
     * An unknown outcome names the target it is about and sends the caller to read it, in the
     * machine-readable shape the JSON tools answer in.
     */
    @Test
    public void anUnknownOutcomeNamesItsTargetAndSendsTheCallerToReadIt()
    {
        String json = UiSync.writeError(new UiSync.UiOutcomeUnknownException("Interrupted while the work " //$NON-NLS-1$
            + "was already running on the EDT UI thread; it may still apply", TARGET), TARGET).toJson(); //$NON-NLS-1$
        JsonObject answer = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("outcomeUnknown", answer.get("tag").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the target travels as a member of its own", TARGET, //$NON-NLS-1$
            answer.get("outcomeUnknown").getAsString()); //$NON-NLS-1$
        assertEquals(UiSync.unknownWriteMessage(TARGET), answer.get("error").getAsString()); //$NON-NLS-1$
    }

    /** The advice is the same for every format: the target, a read, and no blind repeat. */
    @Test
    public void theAdviceNamesTheTargetAndAdvisesARead()
    {
        String advice = UiSync.unknownWriteMessage(TARGET);
        assertTrue(advice, advice.contains(TARGET)); //$NON-NLS-1$
        assertTrue(advice, advice.contains("Re-read")); //$NON-NLS-1$
        assertTrue(advice, advice.contains("do not repeat the write blindly")); //$NON-NLS-1$
        assertEquals("the requested target", //$NON-NLS-1$
            new UiSync.UiOutcomeUnknownException("x").target()); //$NON-NLS-1$
    }

    /** Waits until the seam has the runnable, failing rather than hanging when it never comes. */
    private static void awaitPosted(AtomicReference<Runnable> posted) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (posted.get() == null)
        {
            assertTrue("the write was never posted", System.currentTimeMillis() < deadline); //$NON-NLS-1$
            Thread.sleep(10L);
        }
    }

    /** Waits for a latch, failing rather than hanging when it never opens. */
    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue("the write was never released", latch.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
