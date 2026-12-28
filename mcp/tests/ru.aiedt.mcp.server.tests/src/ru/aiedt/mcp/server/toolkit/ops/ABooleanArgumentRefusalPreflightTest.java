/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.util.HashMap;
import java.util.Map;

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
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * Boolean arguments the background preflight of a write facade reads before it queues work.
 * <p>
 * Each test asserts the typed refusal from the public entry point and that no pending entry was
 * created, so deleting the early preflight - and letting the operation answer from the background
 * handler instead - makes the test fail. The {@code value} exception of {@code edit_metadata} is
 * pinned too: it is boolean only for {@code set_role_right}, not for the object operations.
 * </p>
 */
public class ABooleanArgumentRefusalPreflightTest
{
    private IPreferenceStore store;

    private String presetBefore;

    /**
     * Gives direct facade calls a preset that allows the operation to reach its preflight.
     */
    @Before
    public void useTheCanonicalPreset()
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.CANONICAL.name());
    }

    /**
     * Restores the preference changed for the direct facade calls.
     */
    @After
    public void restoreThePreset()
    {
        store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
    }

    /**
     * An invalid batch is not read as a route to the rename tool; execute refuses it as the call's
     * answer instead of throwing out of routesTo before the router can catch it.
     */
    @Test
    public void anInvalidBatchDoesNotLeakOutOfRoutesTo()
    {
        Map<String, String> arguments = new HashMap<>();
        arguments.put("batch", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull("an unusable batch is not the rename route", //$NON-NLS-1$
            new EditMetadataTool().routesTo(arguments));
        try
        {
            new EditMetadataTool().execute(arguments);
            fail("execute must refuse the same batch inside the router's catch");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("batch")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
    }

    /**
     * An operation-specific boolean is refused before the single operation gets a pending entry.
     */
    @Test
    public void aSingleOperationBooleanIsRefusedBeforeThePendingEntryStarts()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "create_form"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("setAsDefault", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = PendingWorkRegistry.computeRunKey("edit_metadata", "create_form", //$NON-NLS-1$ //$NON-NLS-2$
            EditMetadataTool.callIdentity(params));

        try
        {
            new EditMetadataTool().execute(params);
            fail("a schema-declared boolean must be refused before getOrStart");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("setAsDefault")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
        assertNull("the preflight must leave no pending entry behind", //$NON-NLS-1$
            PendingWorkRegistry.UPDATE.get(runKey));
    }

    /**
     * A batch entry's boolean is refused before the batch gets a pending entry.
     */
    @Test
    public void aBatchEntryBooleanIsRefusedBeforeTheBatchStarts()
    {
        Map<String, String> params = new HashMap<>();
        params.put("batch", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("operations", //$NON-NLS-1$
            "[{\"operation\":\"create_form\",\"setAsDefault\":\"maybe\"}]"); //$NON-NLS-1$
        String runKey = EditMetadataTool.batchRunKey(params);
        try
        {
            try
            {
                new EditMetadataTool().execute(params);
                fail("a batch entry's schema-declared boolean must be refused before getOrStart");
            }
            catch (ArgumentValueRefusedException refused)
            {
                assertTrue(refused.getMessage(), refused.getMessage().contains("setAsDefault")); //$NON-NLS-1$
                assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
            }
            assertNull("the batch preflight must leave no pending entry behind", //$NON-NLS-1$
                PendingWorkRegistry.UPDATE.get(runKey));
        }
        finally
        {
            PendingWorkRegistry.UPDATE.remove(runKey);
        }
    }

    /**
     * The boolean preflight runs before the UI-thread branch. On the display thread the facade
     * would otherwise run the operation in place and turn the refusal into an ordinary error
     * answer; the typed refusal has to leave the call before that branch is chosen.
     */
    @Test
    public void aBooleanIsRefusedOnTheUiThreadBeforeTheOperationStarts()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "create_form"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("setAsDefault", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused = refusedOnUiThread(params);

        assertTrue(refused.getMessage(), refused.getMessage().contains("setAsDefault")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
    }

    /**
     * The boolean preflight answers before the preset gate: a malformed argument is the first
     * thing the caller has to fix, and the same operation with a valid value is refused by the
     * preset instead.
     */
    @Test
    public void aBooleanIsRefusedBeforeThePresetGateCanRefuseTheOperation() throws Exception
    {
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.READ_ONLY.name());
        try
        {
            Map<String, String> params = new HashMap<>();
            params.put("operation", "create_form"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("setAsDefault", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$

            try
            {
                new EditMetadataTool().execute(params);
                fail("the malformed boolean must be refused before the preset gate");
            }
            catch (ArgumentValueRefusedException refused)
            {
                assertTrue(refused.getMessage(), refused.getMessage().contains("setAsDefault")); //$NON-NLS-1$
            }

            params.put("setAsDefault", "true"); //$NON-NLS-1$ //$NON-NLS-2$
            String gated = executeOffTheUiThread(params);
            assertTrue("the fixture must be a write the READ_ONLY preset blocks: " + gated, //$NON-NLS-1$
                gated.contains("switched off by the active tool preset")); //$NON-NLS-1$
        }
        finally
        {
            store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.CANONICAL.name());
        }
    }

    /**
     * {@code auto_borrow} is declared boolean in the facade schema and is refused by the
     * preflight on the UI thread, not only later by the operation.
     */
    @Test
    public void autoBorrowIsDeclaredBooleanAndRefusedBeforeTheOperationStarts()
    {
        JsonObject schema = JsonParser.parseString(new EditMetadataTool().getInputSchema())
            .getAsJsonObject();
        JsonObject property = schema.getAsJsonObject("properties") //$NON-NLS-1$
            .getAsJsonObject("auto_borrow"); //$NON-NLS-1$
        assertNotNull("edit_metadata must declare auto_borrow", property); //$NON-NLS-1$
        assertEquals("boolean", property.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$

        Map<String, String> params = new HashMap<>();
        params.put("operation", "add_object_attribute"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("name", "B3Attribute"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", "String"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("auto_borrow", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused = refusedOnUiThread(params);
        assertTrue(refused.getMessage(), refused.getMessage().contains("auto_borrow")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
    }

    /**
     * {@code config_io.skipValidation} is read through the shared boolean extractor: the old
     * spelling still skips the check, and a value outside the boolean spellings is refused
     * instead of silently keeping validation enabled.
     */
    @Test
    public void configIoReadsSkipValidationThroughTheBooleanExtractor()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "export_configuration_to_cf"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("outputPath", "no-such-output.cf"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("skipValidation", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$

        try
        {
            new ConfigIoFacadeTool().execute(params);
            fail("skipValidation outside the boolean spellings must be refused");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("skipValidation")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
    }

    /**
     * {@code value} stays a free-form value for object operations and is checked only for the
     * operation that reads it as a boolean.
     */
    @Test
    public void valueIsBooleanOnlyForSetRoleRight() throws Exception
    {
        Map<String, String> objectParams = new HashMap<>();
        objectParams.put("operation", "set_object_property"); //$NON-NLS-1$ //$NON-NLS-2$
        objectParams.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        objectParams.put("ownerFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        objectParams.put("propertyName", "title"); //$NON-NLS-1$ //$NON-NLS-2$
        objectParams.put("value", "banana"); //$NON-NLS-1$ //$NON-NLS-2$
        objectParams.put("runKey", "b3-no-such-runkey"); //$NON-NLS-1$ //$NON-NLS-2$

        String answer = executeOffTheUiThread(objectParams);
        assertTrue("value must not be preflighted as a boolean for set_object_property: " + answer, //$NON-NLS-1$
            answer.contains("runKey not found")); //$NON-NLS-1$

        Map<String, String> roleParams = new HashMap<>();
        roleParams.put("operation", "set_role_right"); //$NON-NLS-1$ //$NON-NLS-2$
        roleParams.put("projectName", "NoSuchProjectForB3Preflight"); //$NON-NLS-1$ //$NON-NLS-2$
        roleParams.put("ownerFqn", "Role.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        roleParams.put("targetFqn", "Catalog.NoSuch"); //$NON-NLS-1$ //$NON-NLS-2$
        roleParams.put("rightName", "Read"); //$NON-NLS-1$ //$NON-NLS-2$
        roleParams.put("value", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = PendingWorkRegistry.computeRunKey("edit_metadata", "set_role_right", //$NON-NLS-1$ //$NON-NLS-2$
            EditMetadataTool.callIdentity(roleParams));

        try
        {
            new EditMetadataTool().execute(roleParams);
            fail("set_role_right's value is boolean and must be refused before getOrStart");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("value")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
        assertNull("the set_role_right preflight must leave no pending entry behind", //$NON-NLS-1$
            PendingWorkRegistry.UPDATE.get(runKey));
    }

    /**
     * The update tool reads refreshWorkspace before it can queue or touch the infobase.
     */
    @Test
    public void databaseUpdaterRefusesRefreshWorkspaceBeforeTheUpdateIsQueued()
    {
        try
        {
            new DatabaseUpdater().execute(Map.of("refreshWorkspace", "maybe")); //$NON-NLS-1$ //$NON-NLS-2$
            fail("an unreadable refreshWorkspace must be refused before project resolution");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("refreshWorkspace")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
    }

    /**
     * Runs the facade inside the display thread and returns the typed refusal it must leave
     * behind. Without that refusal the operation ran instead and the answer is printed.
     *
     * @param params the arguments
     * @return the refusal thrown on the UI thread
     */
    private static ArgumentValueRefusedException refusedOnUiThread(Map<String, String> params)
    {
        Display display = Display.getDefault();
        assumeTrue("this test runs the facade on the display thread", //$NON-NLS-1$
            display.getThread() == Thread.currentThread());
        String[] answer = new String[1];
        Throwable[] thrown = new Throwable[1];
        display.syncExec(() -> {
            try
            {
                answer[0] = new EditMetadataTool().execute(params);
            }
            catch (Throwable failure)
            {
                thrown[0] = failure;
            }
        });
        if (thrown[0] == null)
        {
            fail("expected a typed refusal on the UI thread, got: " + answer[0]); //$NON-NLS-1$
        }
        if (!(thrown[0] instanceof ArgumentValueRefusedException))
        {
            throw new AssertionError("expected ArgumentValueRefusedException, got " + thrown[0], //$NON-NLS-1$
                thrown[0]);
        }
        return (ArgumentValueRefusedException)thrown[0];
    }

    /**
     * Runs the facade on a fresh thread, which has no current SWT Display, so a call that reaches
     * the pending lookup is not diverted to the UI-thread branch by another test's display.
     *
     * @param params the arguments
     * @return the tool's answer
     * @throws Exception when the worker thread fails or does not finish
     */
    private static String executeOffTheUiThread(Map<String, String> params) throws Exception
    {
        String[] answer = new String[1];
        Throwable[] failure = new Throwable[1];
        Thread worker = new Thread(() -> {
            try
            {
                answer[0] = new EditMetadataTool().execute(params);
            }
            catch (Throwable thrown)
            {
                failure[0] = thrown;
            }
        }, "b3-preflight-off-ui"); //$NON-NLS-1$
        worker.start();
        worker.join(10_000L);
        if (failure[0] != null)
        {
            throw new AssertionError("the worker thread failed", failure[0]); //$NON-NLS-1$
        }
        assertNotNull("the worker thread must answer", answer[0]); //$NON-NLS-1$
        return answer[0];
    }
}
