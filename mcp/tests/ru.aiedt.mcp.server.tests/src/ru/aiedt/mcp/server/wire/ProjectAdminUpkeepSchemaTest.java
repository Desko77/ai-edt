/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.ProjectAdminFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.SelfUpkeepTool;

/** Checks the advertised upkeep contract and its refusal paths without provisioning or a restart. */
public class ProjectAdminUpkeepSchemaTest
{
    private IPreferenceStore preferences;
    private String previousPreset;
    private boolean presetWasDefault;
    private McpToolCatalog catalogue;
    private McpRequestRouter router;

    @Before
    public void registerProjectAdminUnderCanonical()
    {
        preferences = Activator.getDefault().getPreferenceStore();
        previousPreset = preferences.getString(PrefKeys.PREF_TOOL_PRESET);
        presetWasDefault = preferences.isDefault(PrefKeys.PREF_TOOL_PRESET);
        preferences.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.CANONICAL.name());
        catalogue = McpToolCatalog.getInstance();
        catalogue.clear();
        catalogue.register(new ProjectAdminFacadeTool());
        catalogue.register(new SelfUpkeepTool());
        router = new McpRequestRouter();
    }

    @After
    public void restorePresetAndClearCatalogue()
    {
        catalogue.clear();
        if (presetWasDefault)
        {
            preferences.setToDefault(PrefKeys.PREF_TOOL_PRESET);
        }
        else
        {
            preferences.setValue(PrefKeys.PREF_TOOL_PRESET, previousPreset);
        }
    }

    @Test
    public void toolsListDeclaresTypedUpkeepFieldsOnProjectAdmin()
    {
        JsonArray tools = send(McpServerMeta.METHOD_TOOLS_LIST, null).getAsJsonArray("tools"); //$NON-NLS-1$
        JsonObject schema = null;
        for (JsonElement entry : tools)
        {
            JsonObject tool = entry.getAsJsonObject();
            String name = tool.get("name").getAsString(); //$NON-NLS-1$
            assertFalse("Canonical hides the standalone self_upkeep", SelfUpkeepTool.NAME.equals(name)); //$NON-NLS-1$
            if (ProjectAdminFacadeTool.NAME.equals(name))
            {
                schema = tool.getAsJsonObject("inputSchema"); //$NON-NLS-1$
            }
        }
        assertNotNull("Canonical must advertise the project_admin schema", schema); //$NON-NLS-1$
        JsonArray required = schema.getAsJsonArray("required"); //$NON-NLS-1$
        assertEquals("Only the facade selector is globally required", 1, required.size()); //$NON-NLS-1$
        assertEquals("operation", required.get(0).getAsString()); //$NON-NLS-1$

        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        List<Map.Entry<String, String>> kinds = List.of(Map.entry("action", "string"), //$NON-NLS-1$ //$NON-NLS-2$
            Map.entry("version", "string"), Map.entry("confirm", "boolean"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Map.entry("source", "string"), Map.entry("offerId", "string"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Map.entry("restart", "boolean")); //$NON-NLS-1$ //$NON-NLS-2$
        for (Map.Entry<String, String> field : kinds)
        {
            String name = field.getKey();
            JsonObject property = properties.getAsJsonObject(name);
            assertNotNull("project_admin must advertise the upkeep argument " + name, property); //$NON-NLS-1$
            assertEquals(name, field.getValue(), property.get("type").getAsString()); //$NON-NLS-1$
        }
    }

    @Test
    public void localInstallWithoutConfirmationReachesTheDelegatesRefusal()
    {
        String text = refusedProjectAdmin(Map.of("operation", "self_upkeep", "action", "install_local", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "confirm", false, "restart", false, "version", "9.9.9", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "file:/unused-test-repository/", "offerId", "not-an-issued-offer")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(text, text.contains("install_local needs confirm=true")); //$NON-NLS-1$
    }

    @Test
    public void upkeepOnlyFieldsAreStillRefusedOnAnotherOperation()
    {
        Map<String, Object> upkeepOnly = Map.of("source", "file:/unused-test-repository/", //$NON-NLS-1$ //$NON-NLS-2$
            "offerId", "not-an-issued-offer", "restart", false); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // No projectName: even a regression in the argument gate cannot remove a project.
        for (Map.Entry<String, Object> field : upkeepOnly.entrySet())
        {
            String text = refusedProjectAdmin(Map.of("operation", "delete_project", //$NON-NLS-1$ //$NON-NLS-2$
                field.getKey(), field.getValue()));
            assertTrue(text, text.contains("does not accept the argument '" + field.getKey() + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(text, text.contains("Nothing was executed")); //$NON-NLS-1$
        }
    }

    private String refusedProjectAdmin(Map<String, Object> arguments)
    {
        JsonObject result = send(McpServerMeta.METHOD_TOOLS_CALL,
            Map.of("name", ProjectAdminFacadeTool.NAME, "arguments", arguments)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.toString(), result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject refusal = JsonParser.parseString(text).getAsJsonObject();
        assertEquals(text, JsonParser.parseString("false"), refusal.get("success")); //$NON-NLS-1$ //$NON-NLS-2$
        return refusal.get("error").getAsString(); //$NON-NLS-1$
    }

    private JsonObject send(String method, Map<String, Object> params)
    {
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        request.addProperty("id", 1); //$NON-NLS-1$
        request.addProperty("method", method); //$NON-NLS-1$
        if (params != null)
        {
            request.add("params", JsonParser.parseString(GsonHolder.toJson(params))); //$NON-NLS-1$
        }
        JsonObject response = JsonParser.parseString(router.processRequest(request.toString()))
            .getAsJsonObject();
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        assertNotNull(response.toString(), result);
        return result;
    }
}
