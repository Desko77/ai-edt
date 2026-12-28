/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.widgets.Display;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.support.MetadataMutationLock;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.ToolCallScope;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.wire.McpRequestRouter;

/**
 * A repeat of {@code edit_metadata} under the same {@code operationId} is the same write, not a
 * second one - on the path an MCP request takes.
 * <p>
 * Every call here goes through {@link McpRequestRouter#processRequest}, the way the HTTP endpoint
 * runs it: under the request's own scope, which carries no key, and into the road's body. A single
 * operation can outlive the call's soft timeout and answer {@code Pending}. Cached under the key,
 * that envelope answered every repeat with the same stale handle; evicted, the repeat reached a
 * facade that saw no key on its scope, treated a finished run as a stale cache, dropped it and
 * wrote again. The run behind the key is the write: a repeat waits while it runs and replays it
 * once it is done, the one write is the only one, and a different key is a different call. A
 * client polls with the {@code runKey} alone; that poll is the keyed call's, so the collected
 * result stays under the key for the key's repeat, whether the poll and the repeat arrive in
 * turn or together.
 * </p>
 */
public class AnEditMetadataRepeatUnderTheSameOperationIdTest
{
    /** What the one run answers, in the shape the facade's operations answer in. */
    private static final String REAL = "{\"success\":true,\"message\":\"the real result\"}"; //$NON-NLS-1$

    private IPreferenceStore store;

    private String presetBefore;

    private long budgetBefore;

    private final List<String> added = new ArrayList<>();

    private final List<String> runs = new ArrayList<>();

    private McpRequestRouter router;

    private GatedEditMetadataTool gatedTool;

    @Before
    public void aRouterAndAPresetThatLetTheWriteThrough()
    {
        // Outside OSGi there is no plugin and so no store to set; the catalog's default preset
        // lets the write through there.
        Activator activator = Activator.getDefault();
        if (activator != null)
        {
            store = activator.getPreferenceStore();
            presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
            store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.CANONICAL.name());
        }
        ensure(new EditMetadataTool());
        // A write the UI never starts is refused within this budget; a test that needs the
        // refusal does not wait a minute for it.
        budgetBefore = EditMetadataTool.uiStartBudgetMs;
        EditMetadataTool.uiStartBudgetMs = 300L;
        router = new McpRequestRouter();
    }

    @After
    public void everythingBack()
    {
        if (store != null)
        {
            store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
        }
        EditMetadataTool.uiStartBudgetMs = budgetBefore;
        McpToolCatalog catalog = McpToolCatalog.getInstance();
        for (String name : added)
        {
            catalog.unregister(name);
        }
        for (String runKey : runs)
        {
            PendingWorkRegistry.UPDATE.remove(runKey);
        }
    }

    /**
     * The defect, end to end: a call answers {@code Pending} and goes away, the run finishes, and
     * the repeat under the same key is answered with the run's result instead of a second write.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aCallThatAnsweredPendingIsAnsweredByTheRepeatNotWrittenAgain() throws Exception
    {
        String operationId = "pending-" + System.nanoTime(); //$NON-NLS-1$
        Map<String, String> first = keyedCall(operationId);
        first.put("timeoutSeconds", "5"); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = runKeyOf(keyedCall(operationId));
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        startRun(runKey, operationId, () -> {
            writes.incrementAndGet();
            await(writing);
            return REAL;
        });

        JsonObject pending = JsonParser.parseString(http(first)).getAsJsonObject();
        assertEquals("the run outlived the call's wait", "Pending", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(runKey, pending.get("runKey").getAsString()); //$NON-NLS-1$
        writing.countDown();
        awaitDone(runKey);

        assertEquals("the repeat under the same key replays the run that already wrote", REAL, //$NON-NLS-1$
            http(keyedCall(operationId)));
        assertEquals("the run behind the key is the only write", 1, writes.get()); //$NON-NLS-1$
        assertEquals("and the store keeps that answer for the next repeat", REAL, http(keyedCall(operationId))); //$NON-NLS-1$
    }

    /**
     * The run finished and nobody collected it. A poll by {@code runKey} collects its result, and
     * the repeat under the key after that is answered from the store - never by a second run.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aPollByRunKeyCollectsTheRunAndTheStoreAnswersTheRepeatAfterIt() throws Exception
    {
        String operationId = "polled-" + System.nanoTime(); //$NON-NLS-1$
        Map<String, String> repeat = keyedCall(operationId);
        String runKey = runKeyOf(repeat);
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, operationId, REAL, writes);

        Map<String, String> poll = keyedCall(operationId);
        poll.put("runKey", runKey); //$NON-NLS-1$
        assertEquals("a poll by runKey collects the run's result", REAL, http(poll)); //$NON-NLS-1$
        assertNull("a collected run is consumed", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$
        assertEquals("the repeat under the key answers from the store", REAL, http(repeat)); //$NON-NLS-1$
        assertEquals(1, writes.get());
    }

    /**
     * A real client polls with the {@code runKey} alone. That poll is the keyed call's: the store
     * keeps the collected result under the original key, so the repeat of that key is answered
     * from it - the same result, the one write - and the registry holds nothing afterwards.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aPollByRunKeyAloneCollectsTheRunAndTheOriginalKeyRepeatsItFromTheStore() throws Exception
    {
        String operationId = "keyless-poll-" + System.nanoTime(); //$NON-NLS-1$
        Map<String, String> repeat = keyedCall(operationId);
        String runKey = runKeyOf(repeat);
        int trackedBefore = PendingWorkRegistry.UPDATE.size();
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, operationId, REAL, writes);

        Map<String, String> poll = new LinkedHashMap<>();
        poll.put("operation", "create_form"); //$NON-NLS-1$
        poll.put("projectName", "NoSuchProjectForKeyedRepeat"); //$NON-NLS-1$
        poll.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$
        poll.put("runKey", runKey); //$NON-NLS-1$
        assertEquals("a poll by runKey alone collects the run's result", REAL, http(poll)); //$NON-NLS-1$
        assertNull("the poll consumed the run", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$

        assertEquals("the repeat of the original key replays the collected result, not a new write", REAL, //$NON-NLS-1$
            http(repeat));
        assertEquals("the run behind the key is the only write", 1, writes.get()); //$NON-NLS-1$
        assertEquals("nothing stays tracked", trackedBefore, PendingWorkRegistry.UPDATE.size()); //$NON-NLS-1$
    }

    /**
     * The defect, as a client meets it: the original key answers {@code Pending}, the client polls
     * with the {@code runKey} alone, and a repeat of the original key is answered with the same
     * result - the one write - rather than by a second run.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void theOriginalKeyAnswersPendingThenAKeylessPollAndARepeatGiveTheSameResult() throws Exception
    {
        String operationId = "keyless-pending-" + System.nanoTime(); //$NON-NLS-1$
        Map<String, String> repeat = keyedCall(operationId);
        String runKey = runKeyOf(repeat);
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        startRun(runKey, operationId, () -> {
            writes.incrementAndGet();
            await(writing);
            return REAL;
        });
        Map<String, String> first = keyedCall(operationId);
        first.put("timeoutSeconds", "5"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject pending = JsonParser.parseString(http(first)).getAsJsonObject();
        assertEquals("Pending", pending.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        writing.countDown();
        awaitDone(runKey);
        Map<String, String> poll = new LinkedHashMap<>();
        poll.put("operation", "create_form"); //$NON-NLS-1$
        poll.put("runKey", runKey); //$NON-NLS-1$
        assertEquals(REAL, http(poll));

        assertEquals("the repeat of the original key answers the collected result", REAL, http(repeat)); //$NON-NLS-1$
        assertEquals(1, writes.get());
        assertNull(PendingWorkRegistry.UPDATE.get(runKey));
    }

    /**
     * A poll by {@code runKey} alone and a repeat of the key, arriving together while the run is
     * finished but uncollected: both are answered from the one run, and no second run starts.
     * <p>
     * The test holds the first facade lookup after it has captured the completed entry, then lets
     * the other call reach its result before releasing that lookup. Both HTTP requests therefore
     * overlap before the first can collect/remove; the idempotency store's shared key still decides
     * which call collects and which one replays. The opposite arrival order is checked as well.
     * </p>
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aKeylessPollRacingARepeatOfTheKeyIsAnsweredFromTheOneRun() throws Exception
    {
        McpToolCatalog catalog = McpToolCatalog.getInstance();
        IMcpTool original = catalog.getTool(EditMetadataTool.NAME);
        gatedTool = new GatedEditMetadataTool();
        catalog.unregister(EditMetadataTool.NAME);
        try
        {
            catalog.register(gatedTool);
            assertTrue("the test facade was registered", //$NON-NLS-1$
                catalog.getTool(EditMetadataTool.NAME) == gatedTool);
            assertRaceWithFirstLookup(true);
            assertRaceWithFirstLookup(false);
        }
        finally
        {
            gatedTool.clearGate();
            catalog.unregister(EditMetadataTool.NAME);
            if (original != null)
            {
                catalog.register(original);
            }
        }
    }

    private void assertRaceWithFirstLookup(boolean repeatFirst) throws Exception
    {
        Map<String, String> repeat = keyedCall((repeatFirst ? "repeat-first-" : "poll-first-") //$NON-NLS-1$ //$NON-NLS-2$
            + System.nanoTime());
        String operationId = repeat.get("operationId"); //$NON-NLS-1$
        String runKey = runKeyOf(repeat);
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, operationId, REAL, writes);
        Map<String, String> poll = keylessPoll(runKey);
        gatedTool.gate(runKey);
        AtomicReference<String> polled = new AtomicReference<>();
        AtomicReference<String> repeated = new AtomicReference<>();
        Thread repeatCaller = offTheDisplay("keyed-repeat-owner", () -> { //$NON-NLS-1$
            repeated.set(http(repeat));
            return null;
        });
        Thread pollCaller = offTheDisplay("keyless-poll-duplicate", () -> { //$NON-NLS-1$
            polled.set(http(poll));
            return null;
        });
        Thread first = repeatFirst ? repeatCaller : pollCaller;
        Thread second = repeatFirst ? pollCaller : repeatCaller;
        boolean firstStarted = false;
        boolean secondStarted = false;
        try
        {
            first.start();
            firstStarted = true;
            assertTrue("the first caller captured the finished run before collection", //$NON-NLS-1$
                gatedTool.entryCaptured.await(10, TimeUnit.SECONDS));
            second.start();
            secondStarted = true;
            assertTrue("the second caller looked up the finished entry before collection", //$NON-NLS-1$
                gatedTool.secondLookup.await(10, TimeUnit.SECONDS));
            // Both callers now hold a reference to the same completed entry before either can
            // collect it. Whichever entered the store first owns the result; the other replays it.
            gatedTool.releaseEntry.countDown();
            first.join(30_000L);
            assertFalse("the first caller returned", first.isAlive()); //$NON-NLS-1$
            second.join(30_000L);
            assertFalse("the second caller returned", second.isAlive()); //$NON-NLS-1$
        }
        finally
        {
            gatedTool.releaseEntry.countDown();
            if (firstStarted)
            {
                first.join(30_000L);
            }
            if (secondStarted)
            {
                second.join(30_000L);
            }
        }
        assertTrue("the callers answer, they do not throw: " + backgroundFailures, backgroundFailures.isEmpty()); //$NON-NLS-1$
        assertEquals(REAL, polled.get());
        assertEquals(REAL, repeated.get());
        assertEquals("one write", 1, writes.get()); //$NON-NLS-1$
        assertNull("the run is consumed once", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$
    }

    private static Map<String, String> keylessPoll(String runKey)
    {
        Map<String, String> poll = new LinkedHashMap<>();
        poll.put("operation", "create_form"); //$NON-NLS-1$
        poll.put("projectName", "NoSuchProjectForKeyedRepeat"); //$NON-NLS-1$
        poll.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$
        poll.put("runKey", runKey); //$NON-NLS-1$
        return poll;
    }

    /**
     * A run started by an unkeyed call is polled by its {@code runKey} as before: collected, and
     * nothing is keyed by it.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aPollByRunKeyOfAnUnkeyedRunCollectsItAsBefore() throws Exception
    {
        Map<String, String> plain = keyedCall("");
        plain.remove("operationId"); //$NON-NLS-1$
        String runKey = runKeyOf(plain);
        seedAFinishedRun(runKey, null, REAL, new AtomicInteger());

        Map<String, String> poll = new LinkedHashMap<>(plain);
        poll.put("runKey", runKey); //$NON-NLS-1$
        assertEquals(REAL, http(poll));
        assertNull(PendingWorkRegistry.UPDATE.get(runKey));
    }

    /**
     * The same two callers arriving while the run is still writing: both wait on the one run and
     * are answered from it.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aKeylessPollAndARepeatOfTheKeyWaitingOnARunningRunAreBothAnswered() throws Exception
    {
        Map<String, String> repeat = keyedCall("waiting-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String operationId = repeat.get("operationId"); //$NON-NLS-1$
        String runKey = runKeyOf(repeat);
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        startRun(runKey, operationId, () -> {
            writes.incrementAndGet();
            await(writing);
            return REAL;
        });
        Map<String, String> poll = new LinkedHashMap<>();
        poll.put("operation", "create_form"); //$NON-NLS-1$
        poll.put("runKey", runKey); //$NON-NLS-1$
        AtomicReference<String> polled = new AtomicReference<>();
        AtomicReference<String> repeated = new AtomicReference<>();
        List<Thread> callers = List.of(
            offTheDisplay("keyless-poll-waiting", () -> { //$NON-NLS-1$
                polled.set(http(poll));
                return null;
            }),
            offTheDisplay("keyed-repeat-waiting", () -> { //$NON-NLS-1$
                repeated.set(http(repeat));
                return null;
            }));
        for (Thread caller : callers)
        {
            caller.start();
        }
        // Both are inside the store, one waiting on the run and the other on it, while the run is
        // still held.
        Thread.sleep(400L);
        writing.countDown();
        for (Thread caller : callers)
        {
            caller.join(30_000L);
            assertFalse("the caller has to come back within the join", caller.isAlive()); //$NON-NLS-1$
        }
        assertTrue("the callers answer, they do not throw: " + backgroundFailures, backgroundFailures.isEmpty()); //$NON-NLS-1$

        assertEquals(REAL, polled.get());
        assertEquals(REAL, repeated.get());
        assertEquals("one write", 1, writes.get()); //$NON-NLS-1$
        assertNull("the run is consumed once", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$
    }

    /**
     * A poll under another {@code operationId} does not bind the run to that key: it is refused by
     * name, the other key stays another call, and the original key still replays its run.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aPollUnderAnotherOperationIdDoesNotBindTheRunToIt() throws Exception
    {
        Map<String, String> repeat = keyedCall("owned-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String operationId = repeat.get("operationId"); //$NON-NLS-1$
        String runKey = runKeyOf(repeat);
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, operationId, REAL, writes);

        Map<String, String> foreign = keyedCall("other-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String otherKey = foreign.get("operationId"); //$NON-NLS-1$
        foreign.put("runKey", runKey); //$NON-NLS-1$
        JsonObject refused = JsonParser.parseString(http(foreign)).getAsJsonObject();
        assertFalse(refused.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(refused.get("error").getAsString().contains(operationId)); //$NON-NLS-1$
        assertNotNull("the refused poll left the run where it was", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$

        // The other key on its own is another call, and is not answered with this run's result.
        assertFalse(REAL.equals(http(keyedCall(otherKey))));
        assertEquals("the original key replays its run", REAL, http(repeat)); //$NON-NLS-1$
        assertEquals(1, writes.get());
    }

    /**
     * The store has nothing (it evicted the {@code Pending} envelope) and the registry holds the
     * finished run. The repeat by {@code operationId} alone reaches the facade, which replays the
     * run instead of dropping it as a stale cache and writing again.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aRepeatByOperationIdAloneReplaysTheFinishedRun() throws Exception
    {
        Map<String, String> repeat = keyedCall("replay-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = runKeyOf(repeat);
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, repeat.get("operationId"), REAL, writes); //$NON-NLS-1$

        assertEquals(REAL, http(repeat));
        assertNull("a replayed run is consumed, as a collected one is", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$
        assertEquals(REAL, http(repeat));
        assertEquals("one write", 1, writes.get()); //$NON-NLS-1$
    }

    /**
     * The run is still writing when the repeat arrives. The repeat waits for that run instead of
     * starting a second one, and answers with its real result.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aRepeatWhileTheRunIsWritingWaitsForItAndAnswersItsRealResult() throws Exception
    {
        Map<String, String> repeat = keyedCall("running-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = runKeyOf(repeat);
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        startRun(runKey, repeat.get("operationId"), () -> { //$NON-NLS-1$
            writes.incrementAndGet();
            await(writing);
            return REAL;
        });

        AtomicReference<String> answered = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread call = new Thread(() -> {
            try
            {
                answered.set(http(repeat));
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
        }, "keyed-repeat-while-writing"); //$NON-NLS-1$
        call.setDaemon(true);
        call.start();
        // The repeat is inside the facade, waiting on the run: nothing has answered yet.
        Thread.sleep(300L);
        assertNull("the repeat waits for the write it repeats", answered.get()); //$NON-NLS-1$
        assertEquals("one write so far", 1, writes.get()); //$NON-NLS-1$

        writing.countDown();
        call.join(10_000L);
        assertFalse("the repeat has to come back within the join", call.isAlive()); //$NON-NLS-1$
        assertNull("the repeat is not a failure: " + failure.get(), failure.get()); //$NON-NLS-1$
        assertEquals(REAL, answered.get());
        assertEquals("the run the repeat waited for is the only write", 1, writes.get()); //$NON-NLS-1$
    }

    /**
     * A different {@code operationId} is a different call: it does not replay the first key's run,
     * and the first key's run stays where it is for the first key's repeat.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aDifferentOperationIdIsANewCallNotAReplay() throws Exception
    {
        Map<String, String> underTheFirstKey = keyedCall("first-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = runKeyOf(underTheFirstKey);
        AtomicInteger writes = new AtomicInteger();
        seedAFinishedRun(runKey, underTheFirstKey.get("operationId"), REAL, writes); //$NON-NLS-1$

        // The second key's call reaches the operation. With no workspace behind the project name
        // and no UI taking the write, it is refused before any write, and its answer is not the
        // first key's.
        String other = http(keyedCall("second-" + System.nanoTime())); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a different key does not replay the first key's run", REAL.equals(other)); //$NON-NLS-1$
        assertNotNull("the first key's run is not the second key's to consume", //$NON-NLS-1$
            PendingWorkRegistry.UPDATE.get(runKey));
        assertEquals(REAL, http(underTheFirstKey));
    }

    /**
     * A repeat of a run that failed may run again: a failure left nothing behind, which is the
     * allow-retry policy every keyed mutator has.
     *
     * @throws Exception when the seeded run cannot be driven
     */
    @Test
    public void aRepeatAfterTheRunFailedRunsAgain() throws Exception
    {
        Map<String, String> repeat = keyedCall("failed-" + System.nanoTime()); //$NON-NLS-1$ //$NON-NLS-2$
        seedAFinishedRun(runKeyOf(repeat),
            repeat.get("operationId"), //$NON-NLS-1$
            "{\"success\":false,\"error\":\"the form could not be created\"}", new AtomicInteger()); //$NON-NLS-1$

        assertFalse("a failed run is replayed rather than run again", //$NON-NLS-1$
            REAL.equals(http(repeat)));
    }

    /**
     * A single write the UI thread never starts is refused within the start budget, tagged busy,
     * and does not hold the mutation lock for the next writer.
     *
     * @throws Exception when the call cannot be driven
     */
    @Test
    public void aSingleWriteTheUiNeverStartsAnswersBusyWithinTheBudgetAndLetsTheNextWriterIn()
        throws Exception
    {
        Display display = Display.getDefault();
        assumeTrue(display.getThread() == Thread.currentThread());
        long before = System.currentTimeMillis();
        // This thread owns the display and pumps nothing: the run's write never starts.
        String answer = http(keyedCall("busy-" + System.nanoTime())); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refusal came within a few budgets", System.currentTimeMillis() - before < 5_000L); //$NON-NLS-1$

        JsonObject refused = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(refused.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("uiBusy", refused.get("tag").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refused.get("error").getAsString().contains("nothing was changed")); //$NON-NLS-1$
        assertFalse("the mutation lock is the next writer's, not the refused write's", //$NON-NLS-1$
            MetadataMutationLock.isHeld());
        MetadataMutationLock.acquire();
        MetadataMutationLock.release();
        while (display.readAndDispatch())
        {
            // the abandoned write drains without running
        }
    }

    /**
     * A batch whose first write the UI thread never starts stops within the start budget, says
     * that nothing was changed, and does not hold the mutation lock for the next writer.
     *
     * @throws Exception when the call cannot be driven
     */
    @Test
    public void aBatchTheUiNeverStartsStopsWithinTheBudgetAndLetsTheNextWriterIn() throws Exception
    {
        Display display = Display.getDefault();
        assumeTrue(display.getThread() == Thread.currentThread());
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("batch", "true"); //$NON-NLS-1$
        arguments.put("operations", //$NON-NLS-1$
            "[{\"operation\":\"create_form\",\"projectName\":\"NoSuchProjectForTheBatchBudget\"," //$NON-NLS-1$
                + "\"ownerFqn\":\"Catalog.NoSuch\"}]"); //$NON-NLS-1$
        arguments.put("timeoutSeconds", "10"); //$NON-NLS-1$ //$NON-NLS-2$
        long before = System.currentTimeMillis();
        // This thread owns the display and pumps nothing: the batch's write never starts.
        JsonObject answer = JsonParser.parseString(http(arguments)).getAsJsonObject();
        assertTrue("the stop came within a few budgets", System.currentTimeMillis() - before < 5_000L); //$NON-NLS-1$

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, answer.get("ok").getAsInt()); //$NON-NLS-1$
        assertEquals(0, answer.get("fail").getAsInt()); //$NON-NLS-1$
        assertEquals(1, answer.get("skipped").getAsInt()); //$NON-NLS-1$
        assertTrue(answer.get("stoppedBecause").getAsString().contains("nothing was changed")); //$NON-NLS-1$
        assertFalse("the mutation lock is the next writer's, not the stopped batch's", //$NON-NLS-1$
            MetadataMutationLock.isHeld());
        while (display.readAndDispatch())
        {
            // the abandoned write drains without running
        }
    }

    /**
     * Sends one {@code tools/call} through the real router, the way the endpoint runs a request:
     * under a request scope that carries no key, from a thread that owns no display.
     *
     * @param arguments the call's arguments
     * @return the tool's own answer, as the text the client reads
     * @throws Exception when the call cannot be driven
     */
    private String http(Map<String, String> arguments) throws Exception
    {
        JsonObject args = new JsonObject();
        for (Map.Entry<String, String> argument : arguments.entrySet())
        {
            args.addProperty(argument.getKey(), argument.getValue());
        }
        JsonObject params = new JsonObject();
        params.addProperty("name", EditMetadataTool.NAME); //$NON-NLS-1$
        params.add("arguments", args); //$NON-NLS-1$
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        request.addProperty("id", 1); //$NON-NLS-1$
        request.addProperty("method", "tools/call"); //$NON-NLS-1$ //$NON-NLS-2$
        request.add("params", params); //$NON-NLS-1$
        AtomicReference<String> text = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread call = new Thread(() -> {
            try
            {
                text.set(send(request.toString()));
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
        }, "http-tools-call"); //$NON-NLS-1$
        call.setDaemon(true);
        call.start();
        call.join(60_000L);
        assertFalse("the request has to come back within the join", call.isAlive()); //$NON-NLS-1$
        assertNull("the request answers, it does not throw: " + failure.get(), failure.get()); //$NON-NLS-1$
        return text.get();
    }

    private String send(String document)
    {
        ToolCallScope.enter(ToolCallScope.create(null));
        try
        {
            JsonObject response = JsonParser.parseString(router.processRequest(document)).getAsJsonObject();
            assertNull("a tool answer is a result, not a JSON-RPC error: " + response, //$NON-NLS-1$
                response.get("error")); //$NON-NLS-1$
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
            if (result.has("structuredContent")) //$NON-NLS-1$
            {
                // A JSON tool's answer travels as the structured payload; the text block is its
                // summary for a client that renders nothing else.
                return result.get("structuredContent").toString(); //$NON-NLS-1$
            }
            return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /**
     * The arguments of one keyed call of a single operation.
     *
     * @param operationId the key the call repeats under
     * @return the arguments
     */
    private static Map<String, String> keyedCall(String operationId)
    {
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("operation", "create_form"); //$NON-NLS-1$
        arguments.put("projectName", "NoSuchProjectForKeyedRepeat"); //$NON-NLS-1$
        arguments.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$
        arguments.put("operationId", operationId); //$NON-NLS-1$
        return arguments;
    }

    /**
     * The run key the facade derives for the call, which a repeat under the same key derives too.
     *
     * @param arguments the call's arguments
     * @return the key
     */
    private static String runKeyOf(Map<String, String> arguments)
    {
        return PendingWorkRegistry.computeRunKey(EditMetadataTool.NAME, arguments.get("operation"), //$NON-NLS-1$
            EditMetadataTool.callIdentity(arguments));
    }

    /**
     * Puts a finished, uncollected run under the key: what the registry holds after a call
     * answered {@code Pending} and the run then completed.
     *
     * @param runKey the key
     * @param result what the run answered
     * @param writes counts the body the seeded run ran
     * @throws Exception when the seeded run cannot be driven
     */
    private void seedAFinishedRun(String runKey, String operationId, String result, AtomicInteger writes)
        throws Exception
    {
        PendingWorkRegistry.PendingEntry entry = startRun(runKey, operationId, () -> {
            writes.incrementAndGet();
            return result;
        });
        assertEquals(result, entry.await(10_000L));
    }

    /**
     * Starts a run under the key, stamped as the facade stamps its own.
     *
     * @param runKey the key
     * @param operationId the key the run's call was started under, or {@code null} for an unkeyed call
     * @param body what the run answers
     * @return the entry
     */
    private PendingWorkRegistry.PendingEntry startRun(String runKey, String operationId, Callable<String> body)
    {
        runs.add(runKey);
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(runKey, () -> {
            try
            {
                return body.call();
            }
            catch (RuntimeException problem)
            {
                throw problem;
            }
            catch (Exception problem)
            {
                throw new IllegalStateException(problem);
            }
        });
        entry.workKind = EditMetadataTool.NAME;
        entry.startedBy = EditMetadataTool.NAME;
        entry.operationId = operationId;
        return entry;
    }

    /** Waits until the run under the key has finished. */
    private static void awaitDone(String runKey) throws InterruptedException
    {
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.get(runKey);
        assertNotNull(entry);
        for (int attempt = 0; attempt < 500 && !entry.isDone(); attempt++)
        {
            Thread.sleep(10L);
        }
        assertTrue("the run never finished", entry.isDone()); //$NON-NLS-1$
    }

    /** Waits for a latch, failing rather than hanging when it never opens. */
    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue("the run was never released", latch.await(20, TimeUnit.SECONDS)); //$NON-NLS-1$
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** What a background caller ended in, to fail its test rather than silently lose it. */
    private final List<Throwable> backgroundFailures = Collections.synchronizedList(new ArrayList<>());

    /**
     * A daemon thread, not yet started, that makes one call and records what it ends in.
     *
     * @param name the thread's name
     * @param body the call
     * @return the thread
     */
    private Thread offTheDisplay(String name, Callable<?> body)
    {
        Thread thread = new Thread(() -> {
            try
            {
                body.call();
            }
            catch (Throwable problem)
            {
                backgroundFailures.add(problem);
            }
        }, name);
        thread.setDaemon(true);
        return thread;
    }

    private void ensure(IMcpTool tool)
    {
        McpToolCatalog catalog = McpToolCatalog.getInstance();
        if (catalog.getTool(tool.getName()) == null)
        {
            catalog.register(tool);
            added.add(tool.getName());
        }
    }

    private static final class GatedEditMetadataTool extends EditMetadataTool
    {
        private volatile CountDownLatch entryCaptured = new CountDownLatch(1);

        private volatile CountDownLatch secondLookup = new CountDownLatch(1);

        private volatile CountDownLatch releaseEntry = new CountDownLatch(1);

        private volatile String gatedRunKey;

        private final AtomicInteger lookupCount = new AtomicInteger();

        void gate(String runKey)
        {
            entryCaptured = new CountDownLatch(1);
            secondLookup = new CountDownLatch(1);
            releaseEntry = new CountDownLatch(1);
            gatedRunKey = runKey;
            lookupCount.set(0);
        }

        void clearGate()
        {
            gatedRunKey = null;
            releaseEntry.countDown();
        }

        @Override
        PendingWorkRegistry.PendingEntry findPendingEntry(PendingWorkRegistry reg, String runKey)
        {
            PendingWorkRegistry.PendingEntry entry = super.findPendingEntry(reg, runKey);
            if (entry == null || !runKey.equals(gatedRunKey))
            {
                return entry;
            }
            int lookup = lookupCount.incrementAndGet();
            if (lookup == 1)
            {
                entryCaptured.countDown();
                try
                {
                    if (!releaseEntry.await(10, TimeUnit.SECONDS))
                    {
                        throw new IllegalStateException("test lookup gate was not released"); //$NON-NLS-1$
                    }
                }
                catch (InterruptedException interrupted)
                {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            else if (lookup == 2)
            {
                secondLookup.countDown();
            }
            return entry;
        }
    }
}
