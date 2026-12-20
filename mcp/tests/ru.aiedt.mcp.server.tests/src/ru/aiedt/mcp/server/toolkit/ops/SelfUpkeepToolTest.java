/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolSettingsStore;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer;
import ru.aiedt.mcp.server.upkeep.ReleaseSweep;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * Covers what this tool answers through status, check, install and help, and the two refusals that
 * have to be told apart.
 * <p>
 * A withheld action and a misspelt one are different problems with different fixes, and answering
 * both with "unknown action" would send a caller looking for a typo that is not there. The other
 * thing pinned here is that a status answer is issued without a single network request: the
 * background lookup ships off, and a tool that reached for a site from status would make that
 * promise false.
 * </p>
 */
public class SelfUpkeepToolTest
{
    private static final String FALLBACK = "No action defined for this state."; //$NON-NLS-1$

    @Test
    public void theToolIsNamedForWhatItReportsOn()
    {
        SelfUpkeepTool tool = new SelfUpkeepTool();
        assertEquals("self_upkeep", tool.getName()); //$NON-NLS-1$
        assertEquals(IMcpTool.ResponseType.JSON, tool.getResponseType());
    }

    @Test
    public void aFreshInstallationIsReportedAsDormantWithoutAskingAnyone()
    {
        // The shipped background lookup is off, so status must settle locally even though an
        // update site is already set. If it ever did reach for the network, this test would be
        // the one that hangs.
        String json = new SelfUpkeepTool().execute(params("status")); //$NON-NLS-1$
        assertTrue(json, json.contains("\"state\": \"dormant\"") //$NON-NLS-1$
            || json.contains("\"state\":\"dormant\"")); //$NON-NLS-1$
        assertTrue(json, json.contains("nextStep")); //$NON-NLS-1$
    }

    @Test
    public void statusIsWhatYouGetWithoutAsking()
    {
        String explicit = new SelfUpkeepTool().execute(params("status")); //$NON-NLS-1$
        String implied = new SelfUpkeepTool().execute(new HashMap<>());
        assertEquals(explicit, implied);
    }

    /**
     * {@code runningVersion} is the version of the bundle this class was loaded from, qualifier
     * included. It is not the p2 profile version and must not appear under the profile's names.
     */
    @Test
    public void statusNamesTheLoadedBundleVersionWithoutReplacingTheProfileFields()
    {
        Bundle bundle = FrameworkUtil.getBundle(SelfUpkeepTool.class);
        assertNotNull("the OSGi test runtime must expose the loaded plugin bundle", bundle); //$NON-NLS-1$
        String loaded = bundle.getVersion().toString();
        assertTrue("the loaded bundle version must keep its qualifier: " + loaded, //$NON-NLS-1$
            loaded.indexOf('.') != loaded.lastIndexOf('.') && loaded.lastIndexOf('.') < loaded.length() - 1);

        String json = new SelfUpkeepTool().execute(params("status")); //$NON-NLS-1$
        JsonObject answer = JsonParser.parseString(json).getAsJsonObject();

        assertTrue("status must name the loaded bundle as runningVersion: " + json, //$NON-NLS-1$
            answer.has("runningVersion")); //$NON-NLS-1$
        assertEquals(loaded, answer.get("runningVersion").getAsString()); //$NON-NLS-1$
        // A fresh status is not restart_pending, so the profile's pending name must stay absent.
        // installedVersion may equal the loaded version when the profile and the process match;
        // that equality is not a substitution.
        assertFalse("a dormant status must not publish pendingVersion", //$NON-NLS-1$
            answer.has("pendingVersion")); //$NON-NLS-1$
    }

    @Test
    public void checkingWithoutASavedSiteTouchesNothing()
    {
        // A manual check does not depend on the background switch, but with no saved address there
        // is still nothing to ask and no address to ask it of.
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        String before = store.getString(PrefKeys.PREF_UPKEEP_SITE_URL);
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, ""); //$NON-NLS-1$
        try
        {
            String json = new SelfUpkeepTool().execute(params("check")); //$NON-NLS-1$
            assertTrue(json, json.contains("dormant")); //$NON-NLS-1$
        }
        finally
        {
            store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, before);
        }
    }

    @Test
    public void installWithoutConfirmationIsRefused()
    {
        String json = new SelfUpkeepTool().execute(params("install")); //$NON-NLS-1$
        assertTrue(json, json.contains("needs confirm")); //$NON-NLS-1$
        assertFalse(json, json.contains("Unknown action")); //$NON-NLS-1$
    }

    @Test
    public void onlyAPlainTrueCountsAsConfirmation()
    {
        // Missing, false, and a string that is not a boolean at all must all refuse. Treating any
        // non-empty value as consent is how a caller ends up replacing the IDE's code by accident.
        for (String value : new String[] {"false", "", "0"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Map<String, String> params = params("install"); //$NON-NLS-1$
            params.put("confirm", value); //$NON-NLS-1$
            String json = new SelfUpkeepTool().execute(params);
            assertTrue(value + " was accepted as confirmation: " + json, //$NON-NLS-1$
                json.contains("needs confirm")); //$NON-NLS-1$
        }
        Map<String, String> params = params("install"); //$NON-NLS-1$
        params.put("confirm", "banana"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            new SelfUpkeepTool().execute(params);
            fail("a confirm value outside the boolean spellings must be refused");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("confirm")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
    }

    /**
     * A malformed restart is refused with confirm, before the install can change the profile.
     */
    @Test
    public void anUnreadableRestartIsRefusedBeforeTheInstall()
    {
        ReleaseOffer.State before = ReleaseSweep.get().ledger().current().state();
        Map<String, String> params = params("install"); //$NON-NLS-1$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("restart", "banana"); //$NON-NLS-1$ //$NON-NLS-2$

        try
        {
            new SelfUpkeepTool().execute(params);
            fail("a restart value outside the boolean spellings must be refused before installNow");
        }
        catch (ArgumentValueRefusedException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("restart")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
        }
        assertEquals("the refusal must leave the ledger where it was", //$NON-NLS-1$
            before, ReleaseSweep.get().ledger().current().state());
    }

    @Test
    public void assertionsOnThisResponseMustAccountForJsonEscaping()
    {
        // A reminder in test form. The response is JSON, and '=' arrives escaped as =, so a
        // check for "confirm=true" silently never matches and the test passes for nothing.
        String json = new SelfUpkeepTool().execute(params("install")); //$NON-NLS-1$
        assertFalse(json, json.contains("confirm=true")); //$NON-NLS-1$
        assertTrue(json, json.contains("needs confirm")); //$NON-NLS-1$
    }

    @Test
    public void aConfirmedInstallWithNothingToInstallStillDoesNothing()
    {
        // Confirmation is not a licence to act on a state that offers nothing. In this runtime the
        // ledger is dormant, so the refusal must come before anything is provisioned.
        Map<String, String> params = params("install"); //$NON-NLS-1$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$

        String json = new SelfUpkeepTool().execute(params);
        assertTrue(json, json.contains("nothing to install")); //$NON-NLS-1$
        assertTrue(json, json.contains("dormant")); //$NON-NLS-1$
    }

    @Test
    public void aFailedAttemptIsAnsweredAsAnErrorNotAState()
    {
        // A caller reading only the outcome flag must see the failure: a "check_failed" state
        // string beside a success flag reads as an install that went through.
        ReleaseOffer failed = ReleaseOffer.failed(null, null, "p2 refused the profile change", 1L); //$NON-NLS-1$
        String json = SelfUpkeepTool.report("install", failed); //$NON-NLS-1$
        assertTrue(json, json.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(json, json.contains("check_failed")); //$NON-NLS-1$
        assertTrue(json, json.contains("p2 refused the profile change")); //$NON-NLS-1$
    }

    @Test
    public void aMisspeltActionSaysWhatIsAccepted()
    {
        String json = new SelfUpkeepTool().execute(params("stauts")); //$NON-NLS-1$
        assertTrue(json, json.contains("Unknown action")); //$NON-NLS-1$
        assertTrue(json, json.contains("status")); //$NON-NLS-1$
        assertTrue(json, json.contains("check")); //$NON-NLS-1$
    }

    @Test
    public void helpNamesTheSettingsAndTheTrustBoundary()
    {
        String json = new SelfUpkeepTool().execute(params("help")); //$NON-NLS-1$
        assertTrue(json, json.contains("Update site")); //$NON-NLS-1$
        assertTrue(json, json.contains("https")); //$NON-NLS-1$
        // The one thing that must never be dropped from this text: the address is the whole
        // security boundary, and whoever controls it decides what the IDE would install.
        assertTrue(json, json.contains("Trust")); //$NON-NLS-1$
        assertTrue("the page's install button is named", json.contains("Update Now")); //$NON-NLS-1$
    }

    @Test
    public void theDescriptionHelpAndDormantAdviceNameTheWorkbenchTabOfTheUpdatesSection()
    {
        SelfUpkeepTool tool = new SelfUpkeepTool();
        String help = com.google.gson.JsonParser.parseString(tool.execute(params("help"))) //$NON-NLS-1$
            .getAsJsonObject().get("help").getAsString(); //$NON-NLS-1$
        String advice = SelfUpkeepTool.nextStep(ReleaseOffer.State.DORMANT, true);
        for (String text : new String[] {tool.getDescription(), help, advice})
        {
            assertTrue("the Updates section is named on the Workbench tab: " + text, //$NON-NLS-1$
                text.contains("AI-EDT > Workbench > Updates")); //$NON-NLS-1$
            assertFalse("General is not the tab holding Updates: " + text, //$NON-NLS-1$
                text.contains("General > Updates")); //$NON-NLS-1$
        }
    }

    @Test
    public void theDescriptionNamesTheDeadlinesAndTheTimedOutState()
    {
        String description = new SelfUpkeepTool().getDescription();
        assertTrue(description, description.contains("60")); //$NON-NLS-1$
        assertTrue(description, description.contains("15")); //$NON-NLS-1$
        assertTrue(description, description.contains("timed_out")); //$NON-NLS-1$
    }

    @Test
    public void theDescriptionAndHelpNameTheShippedSiteInsteadOfAnEmptyOne()
    {
        SelfUpkeepTool tool = new SelfUpkeepTool();
        String description = tool.getDescription();
        String help = tool.execute(params("help")); //$NON-NLS-1$
        for (String text : new String[] {description, help})
        {
            assertTrue("the shipped update site is named: " + text, //$NON-NLS-1$
                text.contains(PrefKeys.DEFAULT_UPKEEP_SITE_URL));
            assertFalse("the shipped site is not empty: " + text, //$NON-NLS-1$
                text.contains("empty when shipped")); //$NON-NLS-1$
            assertFalse("the shipped state sets a site: " + text, //$NON-NLS-1$
                text.contains("no site set")); //$NON-NLS-1$
        }
    }

    @Test
    public void theDescriptionHelpAndSchemaStateWhenAManualCheckAsksTheSite()
    {
        SelfUpkeepTool tool = new SelfUpkeepTool();
        for (String text : new String[] {tool.getDescription(), //$NON-NLS-1$
            tool.execute(params("help")), tool.getInputSchema()}) //$NON-NLS-1$
        {
            String lower = text.toLowerCase(java.util.Locale.ROOT);
            assertTrue("a manual check needs an accepted saved address: " + text, //$NON-NLS-1$
                lower.contains("accepted")); //$NON-NLS-1$
            assertTrue("a manual check needs no pending restart: " + text, //$NON-NLS-1$
                lower.contains("restart")); //$NON-NLS-1$
            assertTrue("a manual check ignores the background switch: " + text, //$NON-NLS-1$
                lower.contains("background")); //$NON-NLS-1$
        }
    }

    @Test
    public void theHelpNamesTheLocalSiteOptionByItsLabel()
    {
        String help = new SelfUpkeepTool().execute(params("help")); //$NON-NLS-1$
        assertTrue(help, help.contains("Accept a local directory (file:) as the update site")); //$NON-NLS-1$
    }

    @Test
    public void theDormantAdviceKnowsTheShippedSiteAndBackgroundSwitch()
    {
        String advice = SelfUpkeepTool.nextStep(ReleaseOffer.State.DORMANT, true);
        assertTrue(advice, advice.contains(PrefKeys.DEFAULT_UPKEEP_SITE_URL));
        assertTrue(advice, advice.contains("background")); //$NON-NLS-1$
    }

    @Test
    public void everyStateGetsAdviceOfItsOwn()
    {
        for (ReleaseOffer.State state : ReleaseOffer.State.values())
        {
            String advice = SelfUpkeepTool.nextStep(state, true);
            assertNotNull(state.name(), advice);
            assertFalse("no advice for " + state, advice.isEmpty()); //$NON-NLS-1$
            assertFalse("state " + state + " fell through to the fallback text", //$NON-NLS-1$ //$NON-NLS-2$
                FALLBACK.equals(advice));
        }
    }

    @Test
    public void afterCancelOrTimeoutTheNextStepChecksBeforeInstalling()
    {
        for (ReleaseOffer.State state : new ReleaseOffer.State[] {ReleaseOffer.State.CANCELLED,
            ReleaseOffer.State.TIMED_OUT})
        {
            String advice = SelfUpkeepTool.nextStep(state, true);
            assertTrue(state + ": " + advice, advice.contains("action=check")); //$NON-NLS-1$
            assertTrue(state + ": " + advice, advice.contains("first")); //$NON-NLS-1$
            assertTrue(state + ": " + advice, advice.contains("action=install")); //$NON-NLS-1$
            assertTrue(state + ": " + advice, advice.contains("confirm=true")); //$NON-NLS-1$
            assertTrue(state + ": " + advice, advice.contains("exact version")); //$NON-NLS-1$
            assertTrue(state + ": " + advice, advice.contains("version=<that exact version>")); //$NON-NLS-1$
            assertFalse(state + ": " + advice, //$NON-NLS-1$
                advice.contains("action=check or action=install again"));
        }
    }

    @Test
    public void aCancelledOrTimedOutAttemptIsAnErrorWithItsOwnRecoveryStep()
    {
        ReleaseOffer cancelled = ReleaseOffer.cancelled(null, null, null,
            "The update check was cancelled; nothing was changed.", 1L); //$NON-NLS-1$
        String cancelledJson = SelfUpkeepTool.report("status", cancelled); //$NON-NLS-1$
        assertTrue(cancelledJson, cancelledJson.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(cancelledJson, cancelledJson.contains("cancelled")); //$NON-NLS-1$
        com.google.gson.JsonObject cancelledResult = com.google.gson.JsonParser
            .parseString(cancelledJson).getAsJsonObject();
        assertTrue(cancelledResult.get("nextStep").getAsString(), //$NON-NLS-1$
            cancelledResult.get("nextStep").getAsString().contains("action=check")); //$NON-NLS-1$

        ReleaseOffer timedOut = ReleaseOffer.timedOut(null, null, null,
            "The update check timed out; nothing was changed.", 1L); //$NON-NLS-1$
        String timedOutJson = SelfUpkeepTool.report("status", timedOut); //$NON-NLS-1$
        assertTrue(timedOutJson, timedOutJson.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(timedOutJson, timedOutJson.contains("timed_out")); //$NON-NLS-1$
        com.google.gson.JsonObject timedOutResult = com.google.gson.JsonParser
            .parseString(timedOutJson).getAsJsonObject();
        assertTrue(timedOutResult.get("nextStep").getAsString(), //$NON-NLS-1$
            timedOutResult.get("nextStep").getAsString().contains("action=check")); //$NON-NLS-1$
    }

    /**
     * The named version is a declared argument, and it reaches the facade operation map too so
     * the argument vocabulary gateway accepts the same call through both doors.
     */
    @Test
    public void theExactVersionArgumentPassesTheArgumentGateway()
    {
        Map<String, String> direct = new HashMap<>();
        direct.put("action", "install"); //$NON-NLS-1$ //$NON-NLS-2$
        direct.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        direct.put("version", "3.2.0.202609011200"); //$NON-NLS-1$ //$NON-NLS-2$
        ru.aiedt.mcp.server.support.ArgumentVocabulary.Reading reading =
            ru.aiedt.mcp.server.support.ArgumentVocabulary.read("self_upkeep", //$NON-NLS-1$
                new SelfUpkeepTool(), direct);
        assertTrue(reading.established());
        assertTrue("version must be accepted on the direct run: " + reading.unknown(), //$NON-NLS-1$
            reading.unknown().isEmpty());

        Map<String, String> facade = new HashMap<>(direct);
        facade.put("operation", "self_upkeep"); //$NON-NLS-1$ //$NON-NLS-2$
        ru.aiedt.mcp.server.support.ArgumentVocabulary.Reading throughFacade =
            ru.aiedt.mcp.server.support.ArgumentVocabulary.read("project_admin", //$NON-NLS-1$
                new ProjectAdminFacadeTool(), facade);
        assertTrue(throughFacade.established());
        assertTrue("the facade operation map must accept version: " + throughFacade.unknown(), //$NON-NLS-1$
            throughFacade.unknown().isEmpty());
        assertTrue("the facade operation map must record version", //$NON-NLS-1$
            ru.aiedt.mcp.server.support.OperationParameters
                .of("ProjectAdminFacadeTool", "self_upkeep").contains("version")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void anUnmanagedInstallationIsToldToStopLooking()
    {
        // Whatever the state says, an installation p2 does not manage cannot act on any of it, so
        // the advice must not send the caller off to configure a site that could never be used.
        String advice = SelfUpkeepTool.nextStep(ReleaseOffer.State.UPDATE_AVAILABLE, false);
        assertTrue(advice, advice.contains("p2")); //$NON-NLS-1$
    }

    @Test
    public void theFacadeIsNotAWayPastTheToolBeingSwitchedOff()
    {
        // The catalog decides, and with self_upkeep switched off in the tool settings it says no
        // whatever is registered. That is the branch worth pinning: a preset that switches
        // self_upkeep off must not be bypassable by asking project_admin for the same operation,
        // and without the gate the facade would simply run it.
        Map<String, String> params = new HashMap<>();
        params.put("operation", "self_upkeep"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "status"); //$NON-NLS-1$ //$NON-NLS-2$
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        String presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        String disabledBefore = store.getString(PrefKeys.PREF_DISABLED_TOOLS);
        ToolSettingsStore.getInstance().setDisabledTools(Set.of("self_upkeep")); //$NON-NLS-1$
        try
        {
            String json = new ProjectAdminFacadeTool().execute(params);
            assertTrue(json, json.contains("is disabled and was not executed")); //$NON-NLS-1$
            assertTrue(json, json.contains("self_upkeep")); //$NON-NLS-1$
        }
        finally
        {
            store.setValue(PrefKeys.PREF_DISABLED_TOOLS, disabledBefore);
            store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
        }
    }

    private static Map<String, String> params(String action)
    {
        Map<String, String> params = new HashMap<>();
        params.put("action", action); //$NON-NLS-1$
        return params;
    }
}
