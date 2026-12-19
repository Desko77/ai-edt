/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.ExtensionCleanup;
import ru.aiedt.mcp.server.support.UnreadArguments;

/**
 * The cleanup facade operations are known to the dispatcher and their arguments pass the real
 * parameter gate built from the generated operation map. The model-touching part is covered by
 * {@code ExtensionCleanupTest} and by the live stand run; a missing argument is refused here
 * before the model is reached.
 */
public class ExtensionCleanupFacadeTest
{
    private static Map<String, String> args(String... pairs)
    {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    public void previewCleanupArgumentsPassTheParameterGate()
    {
        List<String> unread = UnreadArguments.of("ExtensionWorkshopTool", "preview_cleanup", //$NON-NLS-1$ //$NON-NLS-2$
            args("projectName", "MyExt", "baseProjectName", "Base")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(unread.toString(), unread.isEmpty());
    }

    @Test
    public void applyCleanupReadsThePlanDigestThroughTheGate()
    {
        List<String> unread = UnreadArguments.of("ExtensionWorkshopTool", "apply_cleanup", //$NON-NLS-1$ //$NON-NLS-2$
            args("projectName", "MyExt", "baseProjectName", "Base", "expectedPlanDigest", "digest")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertTrue(unread.toString(), unread.isEmpty());
    }

    @Test
    public void anArgumentApplyCleanupDoesNotReadIsRefused()
    {
        List<String> unread = UnreadArguments.of("ExtensionWorkshopTool", "apply_cleanup", //$NON-NLS-1$ //$NON-NLS-2$
            args("projectName", "MyExt", "expectedPlanDigest", "digest", "notACleanupArgument", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertTrue(unread.toString(), unread.contains("notACleanupArgument")); //$NON-NLS-1$
        assertFalse(unread.toString(), unread.contains("expectedPlanDigest")); //$NON-NLS-1$
    }

    @Test
    public void bothOperationsAreKnownAndRefuseBeforeReachingTheModel()
    {
        JsonObject preview = JsonParser.parseString(new ExtensionWorkshopTool()
            .execute(Map.of("operation", "preview_cleanup"))).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(preview.toString(), preview.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse(preview.toString(), preview.get("error").getAsString().contains("Unknown operation")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(preview.toString(), preview.get("error").getAsString().contains("projectName")); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject apply = JsonParser.parseString(new ExtensionWorkshopTool()
            .execute(Map.of("operation", "apply_cleanup"))).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(apply.toString(), apply.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse(apply.toString(), apply.get("error").getAsString().contains("Unknown operation")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cleanupHelpNamesTheUncheckedScopeOfReferencesAndComparison()
    {
        JsonObject help = JsonParser.parseString(new ExtensionWorkshopTool()
            .execute(Map.of("operation", "help", "topic", "preview_cleanup"))).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(help.toString(), help.get("success").getAsBoolean()); //$NON-NLS-1$
        String text = help.get("text").getAsString();
        assertTrue(text, text.contains(ExtensionCleanup.REFERENCE_SCOPE_WARNING));
        assertTrue(text, text.contains(ExtensionCleanup.COMPARISON_SCOPE_WARNING));
    }

    @Test
    public void previewResponseNamesTheUncheckedScopeOfReferencesAndComparison()
    {
        ExtensionCleanup.Plan plan = new ExtensionCleanup.Plan();
        plan.extension = "Ext"; //$NON-NLS-1$
        plan.base = "Base"; //$NON-NLS-1$
        plan.planDigest = "digest"; //$NON-NLS-1$
        plan.candidates.add("Catalog.A"); //$NON-NLS-1$
        plan.warnings.addAll(ExtensionCleanup.planWarnings());
        JsonObject body = JsonParser.parseString(
            ExtensionWorkshopTool.cleanupPreviewJson("Ext", plan)).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(body.toString(), body.get("success").getAsBoolean()); //$NON-NLS-1$
        String warnings = body.get("warnings").toString(); //$NON-NLS-1$
        assertTrue(warnings, warnings.contains(ExtensionCleanup.REFERENCE_SCOPE_WARNING.replace("\"", "\\\""))); //$NON-NLS-1$
        assertTrue(warnings, warnings.contains(ExtensionCleanup.COMPARISON_SCOPE_WARNING.replace("\"", "\\\""))); //$NON-NLS-1$
    }

    @Test
    public void outcomeUnknownIsNotARefusalShapeWithEmptyDeletionLists()
    {
        ExtensionCleanup.Outcome outcome = new ExtensionCleanup.Outcome();
        outcome.status = "outcomeUnknown"; //$NON-NLS-1$
        outcome.reason = "applyOutcomeUnknown"; //$NON-NLS-1$
        outcome.error = "The work may still be running."; //$NON-NLS-1$
        outcome.pointId = "point-1"; //$NON-NLS-1$
        JsonObject body = JsonParser.parseString(
            ExtensionWorkshopTool.cleanupOutcomeJson("Ext", outcome)).getAsJsonObject(); //$NON-NLS-1$
        assertFalse(body.toString(), body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("outcomeUnknown", body.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("point-1", body.get("pointId").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(body.toString(), body.has("deleted")); //$NON-NLS-1$
        assertFalse(body.toString(), body.has("failed")); //$NON-NLS-1$
        assertFalse(body.toString(), body.has("remaining")); //$NON-NLS-1$
    }
}
