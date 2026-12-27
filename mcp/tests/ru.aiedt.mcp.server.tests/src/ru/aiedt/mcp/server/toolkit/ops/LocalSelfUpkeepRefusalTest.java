/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.Test;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * Pins local-upkeep refusals that must happen before any provisioning work. These cases deliberately
 * use no p2 repository or profile: an invalid or incomplete request must be refused at the API
 * boundary.
 */
public class LocalSelfUpkeepRefusalTest
{
    private static final String LOCAL_SOURCE_PREFERENCE = PrefKeys.PREF_UPKEEP_LOCAL_SOURCE;

    @Test
    public void aLocalCheckWithoutAnOperatorSelectionRefusesAndLeavesSavedSiteSettingsUntouched()
    {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        String selectionBefore = store.getString(LOCAL_SOURCE_PREFERENCE);
        String siteBefore = store.getString(PrefKeys.PREF_UPKEEP_SITE_URL);
        boolean allowLocalSiteBefore = store.getBoolean(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE);
        String lastCheckSiteBefore = store.getString(PrefKeys.PREF_UPKEEP_LAST_CHECK_SITE);
        String lastCheckBefore = store.getString(PrefKeys.PREF_UPKEEP_LAST_CHECK_MILLIS);

        store.setValue(LOCAL_SOURCE_PREFERENCE, ""); //$NON-NLS-1$
        try
        {
            String answer = new SelfUpkeepTool().execute(params("check_local")); //$NON-NLS-1$

            assertFalse(answer, answer.contains("\"success\":true")); //$NON-NLS-1$
            assertTrue("the refusal must explain that an operator-selected source is required: " //$NON-NLS-1$
                + answer, answer.toLowerCase(java.util.Locale.ROOT).contains("source")); //$NON-NLS-1$
            assertFalse("check_local must be a recognized action", //$NON-NLS-1$
                answer.contains("Unknown action")); //$NON-NLS-1$
            assertTrue("the local action must not manufacture a source selection", //$NON-NLS-1$
                store.getString(LOCAL_SOURCE_PREFERENCE).isEmpty());
            assertTrue("the saved update site must not be changed", //$NON-NLS-1$
                siteBefore.equals(store.getString(PrefKeys.PREF_UPKEEP_SITE_URL)));
            assertTrue("the saved local-site switch must not be changed", //$NON-NLS-1$
                allowLocalSiteBefore == store.getBoolean(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE));
            assertTrue("the saved-site check address must not be changed", //$NON-NLS-1$
                lastCheckSiteBefore.equals(store.getString(PrefKeys.PREF_UPKEEP_LAST_CHECK_SITE)));
            assertTrue("the saved-site check mark must not be changed", //$NON-NLS-1$
                lastCheckBefore.equals(store.getString(PrefKeys.PREF_UPKEEP_LAST_CHECK_MILLIS)));
        }
        finally
        {
            store.setValue(LOCAL_SOURCE_PREFERENCE, selectionBefore);
        }
    }

    @Test
    public void aLocalInstallWithoutConfirmationRefusesBeforeProvisioning()
    {
        Map<String, String> request = params("install_local"); //$NON-NLS-1$
        request.put("source", "file:/local/repository/"); //$NON-NLS-1$
        request.put("version", "9.9.9.202612312359"); //$NON-NLS-1$
        request.put("offerId", "offer-1"); //$NON-NLS-1$

        String answer = new SelfUpkeepTool().execute(request);

        assertFalse(answer, answer.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("confirm")); //$NON-NLS-1$
    }

    @Test
    public void aLocalInstallWithConfirmationButWithoutTheExactOfferRefusesBeforeProvisioning()
    {
        Map<String, String> request = params("install_local"); //$NON-NLS-1$
        request.put("confirm", "true"); //$NON-NLS-1$
        request.put("source", "file:/local/repository/"); //$NON-NLS-1$
        request.put("version", "9.9.9.202612312359"); //$NON-NLS-1$

        String answer = new SelfUpkeepTool().execute(request);

        assertFalse(answer, answer.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue("an offer identifier is required for one-shot confirmation: " + answer, //$NON-NLS-1$
            answer.toLowerCase(java.util.Locale.ROOT).contains("offer")); //$NON-NLS-1$
    }

    @Test
    public void malformedLocalActionArgumentsAreRefusedByTheArgumentGateway()
    {
        Map<String, String> request = params("install_local"); //$NON-NLS-1$
        request.put("confirm", "true"); //$NON-NLS-1$
        request.put("source", "file://server/share/repository/"); //$NON-NLS-1$
        request.put("version", "not-a-version"); //$NON-NLS-1$
        request.put("offerId", "offer-1"); //$NON-NLS-1$

        String answer;
        try
        {
            answer = new SelfUpkeepTool().execute(request);
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("source") //$NON-NLS-1$
                || refused.getMessage().contains("version")); //$NON-NLS-1$
            return;
        }
        assertFalse(answer, answer.contains("\"success\":true")); //$NON-NLS-1$
        assertFalse("install_local must validate source and version before dispatch", //$NON-NLS-1$
            answer.contains("Unknown action")); //$NON-NLS-1$
        assertTrue("the invalid source or version must be identified: " + answer, //$NON-NLS-1$
            answer.contains("source") || answer.contains("version")); //$NON-NLS-1$
    }

    @Test
    public void theToolSchemaKeepsLocalSourceOutOfTheSelectionArguments()
    {
        String schema = new SelfUpkeepTool().getInputSchema();
        assertTrue(schema, schema.contains("check_local")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("install_local")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("offerId")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("source")); //$NON-NLS-1$
        assertFalse("source is an exact confirmation, not a way to select a directory", //$NON-NLS-1$
            schema.contains("localPath")); //$NON-NLS-1$
    }

    @Test
    public void savedSiteActionsKeepTheirExistingContract()
    {
        SelfUpkeepTool tool = new SelfUpkeepTool();
        String schema = tool.getInputSchema();
        assertTrue(schema, schema.contains("check - ask the saved site")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("install - start a background install")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("version")); //$NON-NLS-1$
    }

    private static Map<String, String> params(String action)
    {
        Map<String, String> result = new HashMap<>();
        result.put("action", action); //$NON-NLS-1$
        return result;
    }
}
