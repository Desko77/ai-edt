/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.swt.widgets.Display;
import org.eclipse.jface.preference.IPreferenceStore;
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
import ru.aiedt.mcp.server.support.ToolRoad;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ToolRoadOutcome;

/**
 * A repeat of {@code edit_metadata} under the same {@code operationId} is the same write, not a
 * second one.
 * <p>
 * A single operation can outlive the call's soft timeout and answer {@code Pending}. Cached under
 * the key, that envelope answered every repeat with the same stale handle; evicted, the repeat
 * reached a facade that treated a finished run as a stale cache, dropped it and wrote again. The
 * run behind the key is the write: a repeat waits while it runs and replays it once it is done,
 * and the one write is the only one.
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

    private ToolRoad road;

    @Before
    public void aRoadAndAPresetThatLetTheWriteThrough()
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
        road = new ToolRoad(new Semaphore(1));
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
     * The run has finished and nobody collected it - the first call answered {@code Pending} and
     * went away. The repeat under the same key replays the run's result; it does not write again.
     */
    @Test
    public void aRepeatAfterTheRunFinishedAnswersItsRealResultWithoutWritingAgain() throws Exception
    {
        Map<String, String> arguments = keyedCall("finished-" + System.nanoTime()); //$NON-NLS-1$
        String runKey = runKeyOf(arguments);
        seedAFinishedRun(runKey, REAL);

        ToolRoadOutcome repeated = callOffTheDisplay(arguments);

        assertEquals("the repeat replays the run that already wrote", REAL, repeated.text()); //$NON-NLS-1$
        assertNull("a replayed run is consumed, as a collected one is", PendingWorkRegistry.UPDATE.get(runKey)); //$NON-NLS-1$
        assertEquals("the store keeps the real result under the key for the next repeat", REAL, //$NON-NLS-1$
            callOffTheDisplay(arguments).text()); //$NON-NLS-1$
    }

    /**
     * The run is still writing when the repeat arrives. The repeat waits for that run instead of
     * starting a second one, and answers with its real result.
     */
    @Test
    public void aRepeatWhileTheRunIsWritingWaitsForItAndAnswersItsRealResult() throws Exception
    {
        Map<String, String> arguments = keyedCall("running-" + System.nanoTime()); //$NON-NLS-1$
        String runKey = runKeyOf(arguments);
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(runKey, () -> {
            writes.incrementAndGet();
            try
            {
                writing.await(20, TimeUnit.SECONDS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
            }
            return REAL;
        });
        entry.workKind = EditMetadataTool.NAME;
        entry.startedBy = EditMetadataTool.NAME;
        runs.add(runKey);

        AtomicReference<ToolRoadOutcome> repeated = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread call = new Thread(() -> {
            try
            {
                repeated.set(road.call(EditMetadataTool.NAME, new LinkedHashMap<String, Object>(arguments), //$NON-NLS-1$
                    "keyed-repeat-test")); //$NON-NLS-1$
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
        assertNull("the repeat waits for the write it repeats", repeated.get()); //$NON-NLS-1$
        assertEquals("one write so far", 1, writes.get()); //$NON-NLS-1$

        writing.countDown();
        call.join(10_000L);
        assertFalse("the repeat has to come back within the join", call.isAlive()); //$NON-NLS-1$
        assertNull("the repeat is not a failure: " + failure.get(), failure.get()); //$NON-NLS-1$
        assertEquals(REAL, repeated.get().text());
        assertEquals("the run the repeat waited for is the only write", 1, writes.get()); //$NON-NLS-1$
    }

    /**
     * A repeat of a run that failed may run again: a failure left nothing behind, which is the
     * allow-retry policy every keyed mutator has.
     */
    @Test
    public void aRepeatAfterTheRunFailedRunsAgain() throws Exception
    {
        Map<String, String> arguments = keyedCall("failed-" + System.nanoTime()); //$NON-NLS-1$
        seedAFinishedRun(runKeyOf(arguments),
            "{\"success\":false,\"error\":\"the form could not be created\"}"); //$NON-NLS-1$

        // The repeat reaches the operation. With no workspace behind the project name it is
        // refused before any write, and its answer is not the failed run's.
        ToolRoadOutcome repeated = callOffTheDisplay(arguments);
        assertFalse("a failed run is replayed rather than run again", REAL.equals(repeated.text())); //$NON-NLS-1$
    }

    /**
     * A batch whose first write the UI thread never starts stops within the start budget, says
     * that nothing was changed, and does not hold the mutation lock for the next writer.
     */
    @Test
    public void aBatchTheUiNeverStartsStopsWithinTheBudgetAndLetsTheNextWriterIn() throws Exception
    {
        Display display = Display.getDefault();
        assumeTrue(display.getThread() == Thread.currentThread());
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("batch", Boolean.TRUE); //$NON-NLS-1$
        arguments.put("operations", //$NON-NLS-1$
            "[{\"operation\":\"create_form\",\"projectName\":\"NoSuchProjectForTheBatchBudget\"," //$NON-NLS-1$
                + "\"ownerFqn\":\"Catalog.NoSuch\"}]"); //$NON-NLS-1$
        arguments.put("timeoutSeconds", Integer.valueOf(10)); //$NON-NLS-1$ //$NON-NLS-2$
        AtomicReference<ToolRoadOutcome> outcome = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        long before = System.currentTimeMillis();
        Thread call = new Thread(() -> {
            try
            {
                outcome.set(road.call(EditMetadataTool.NAME, arguments, "batch-budget-test")); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
        }, "batch-behind-a-hung-ui"); //$NON-NLS-1$
        call.setDaemon(true);
        call.start();
        // This thread owns the display and pumps nothing: the batch's write never starts.
        call.join(10_000L);
        assertFalse("the batch has to stop within the budget, not hang behind the UI", call.isAlive()); //$NON-NLS-1$
        assertNull("the batch answers, it does not throw: " + failure.get(), failure.get()); //$NON-NLS-1$
        assertTrue("the stop came within a few budgets", System.currentTimeMillis() - before < 5_000L); //$NON-NLS-1$

        JsonObject answer = JsonParser.parseString(outcome.get().text()).getAsJsonObject();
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
     * The arguments of one keyed call of a single operation.
     *
     * @param operationId the key the call repeats under
     * @return the arguments, in the shape the road flattens them to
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
     * Calls the facade through the road from a thread that owns no display, the way an MCP
     * request does: on the display thread the facade runs the operation in place and never
     * reaches the pending machinery these tests are about.
     *
     * @param arguments the call's arguments
     * @return what the road answered
     * @throws Exception when the call cannot be driven
     */
    private ToolRoadOutcome callOffTheDisplay(Map<String, String> arguments) throws Exception
    {
        AtomicReference<ToolRoadOutcome> outcome = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread call = new Thread(() -> {
            try
            {
                outcome.set(road.call(EditMetadataTool.NAME, new LinkedHashMap<String, Object>(arguments), //$NON-NLS-1$
                    "keyed-repeat-test")); //$NON-NLS-1$
            }
            catch (Throwable problem)
            {
                failure.set(problem);
            }
        }, "keyed-repeat-off-the-display"); //$NON-NLS-1$
        call.setDaemon(true);
        call.start();
        call.join(20_000L);
        assertFalse("the call has to come back within the join", call.isAlive()); //$NON-NLS-1$
        assertNull("the call answers, it does not throw: " + failure.get(), failure.get()); //$NON-NLS-1$
        return outcome.get();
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
     * @throws Exception when the seeded run cannot be driven
     */
    private void seedAFinishedRun(String runKey, String result) throws Exception
    {
        runs.add(runKey);
        PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(runKey, () -> result);
        entry.workKind = EditMetadataTool.NAME;
        entry.startedBy = EditMetadataTool.NAME;
        assertEquals(result, entry.await(10_000L));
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
}
