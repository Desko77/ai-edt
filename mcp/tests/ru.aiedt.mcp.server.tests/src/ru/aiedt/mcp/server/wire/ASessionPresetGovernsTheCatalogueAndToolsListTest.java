/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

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
import ru.aiedt.mcp.server.settings.ToolSettingsStore;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;

/**
 * The session preset has to govern the catalogue and the {@code tools/list} answer, not only the
 * settings store: a tool the preset disables is gone from the list and refused by the call gate,
 * while a tool it keeps is still advertised. The saved selection stays untouched.
 */
public class ASessionPresetGovernsTheCatalogueAndToolsListTest
{
    private static final String[] TOOL_KEYS =
        {PrefKeys.PREF_DISABLED_TOOLS, PrefKeys.PREF_UNLISTED_TOOLS, PrefKeys.PREF_TOOL_PRESET};

    private IPreferenceStore preferences;

    private final Map<String, String> previousValues = new HashMap<>();

    private final Map<String, Boolean> previousDefaults = new HashMap<>();

    @Before
    public void capturePreferences()
    {
        preferences = Activator.getDefault().getPreferenceStore();
        for (String key : TOOL_KEYS)
        {
            previousValues.put(key, preferences.getString(key));
            previousDefaults.put(key, preferences.isDefault(key));
        }
    }

    @After
    public void restorePreferences()
    {
        for (String key : TOOL_KEYS)
        {
            if (previousDefaults.get(key).booleanValue())
            {
                preferences.setToDefault(key);
            }
            else
            {
                preferences.setValue(key, previousValues.get(key));
            }
        }
    }

    @Test
    public void aSessionPresetFiltersTheCatalogueAndTheToolsListAnswer() throws Exception
    {
        ToolSettingsStore.getInstance().applyPreset(ToolProfile.ALL_TOOLS);
        String hidden = ToolProfile.READ_ONLY.getDisabledTools().iterator().next();
        assertFalse("the fixture needs a disabled tool name", hidden.isEmpty()); //$NON-NLS-1$
        String kept = "read_module_source"; //$NON-NLS-1$
        assertFalse("the fixture needs READ_ONLY to keep the reader", //$NON-NLS-1$
            ToolProfile.READ_ONLY.getDisabledTools().contains(kept));
        assertFalse("the fixture needs ALL_TOOLS to keep the hidden tool", //$NON-NLS-1$
            ToolProfile.ALL_TOOLS.getDisabledTools().contains(hidden));

        ToolSettingsStore session = sessionStore("READ_ONLY"); //$NON-NLS-1$
        McpToolCatalog catalog = newCatalog(session);
        catalog.register(stub(hidden));
        catalog.register(stub(kept));

        assertFalse("the session preset has to close the call gate for a disabled tool",
            catalog.isToolEnabled(hidden));
        assertTrue("a tool the session preset keeps stays callable",
            catalog.isToolEnabled(kept));

        List<String> enabled = new ArrayList<>();
        for (IMcpTool tool : catalog.getEnabledTools())
        {
            enabled.add(tool.getName());
        }
        assertFalse("the disabled tool is not in the advertised catalogue",
            enabled.contains(hidden));
        assertTrue("the kept reader is in the advertised catalogue",
            enabled.contains(kept));

        String answer = new McpRequestRouter(catalog).processRequest(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(answer).getAsJsonObject()
            .getAsJsonObject("result"); //$NON-NLS-1$
        JsonArray tools = result.getAsJsonArray("tools"); //$NON-NLS-1$
        List<String> listed = new ArrayList<>();
        for (JsonElement entry : tools)
        {
            listed.add(entry.getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
        }
        assertFalse("tools/list must not advertise a tool the session preset disables: " + listed,
            listed.contains(hidden));
        assertTrue("tools/list must advertise a tool the session preset keeps: " + listed,
            listed.contains(kept));

        assertEquals("the saved preset is not written by the session preset",
            ToolProfile.ALL_TOOLS.name(), preferences.getString(PrefKeys.PREF_TOOL_PRESET)); //$NON-NLS-1$
        assertEquals(ToolProfile.ALL_TOOLS.getDisabledTools(),
            ToolSettingsStore.getInstance().getSavedDisabledTools());
    }

    private static ToolSettingsStore sessionStore(String value) throws Exception
    {
        Constructor<ToolSettingsStore> constructor = ToolSettingsStore.class
            .getDeclaredConstructor(String.class, Consumer.class);
        constructor.setAccessible(true);
        return constructor.newInstance(value, (Consumer<String>)warning -> {
            // A valid preset produces no warning.
        });
    }

    private static McpToolCatalog newCatalog(ToolSettingsStore settings) throws Exception
    {
        Constructor<McpToolCatalog> constructor = McpToolCatalog.class
            .getDeclaredConstructor(ToolSettingsStore.class);
        constructor.setAccessible(true);
        return constructor.newInstance(settings);
    }

    private static IMcpTool stub(String name)
    {
        return new IMcpTool()
        {
            @Override
            public String getName()
            {
                return name;
            }

            @Override
            public String getDescription()
            {
                return name;
            }

            @Override
            public String getInputSchema()
            {
                return "{\"type\":\"object\",\"properties\":{}}"; //$NON-NLS-1$
            }

            @Override
            public String execute(Map<String, String> params)
            {
                return "{}"; //$NON-NLS-1$
            }
        };
    }
}
