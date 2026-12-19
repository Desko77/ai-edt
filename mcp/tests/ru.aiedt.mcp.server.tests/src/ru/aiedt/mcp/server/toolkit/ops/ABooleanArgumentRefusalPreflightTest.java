/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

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
            new EditMetadataTool().execute(params);
            fail("a batch entry's schema-declared boolean must be refused before getOrStart");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("setAsDefault")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
        finally
        {
            PendingWorkRegistry.UPDATE.remove(runKey);
        }
        assertNull("the batch preflight must leave no pending entry behind", //$NON-NLS-1$
            PendingWorkRegistry.UPDATE.get(runKey));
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
