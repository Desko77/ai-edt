/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.support.ArgumentVocabulary;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.DatabaseUpdater;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseAdminFacadeTool;

/**
 * The extensionOnly request is a declared argument, so the router's vocabulary check lets a call
 * carrying it through instead of refusing it as a name the tool does not accept.
 *
 * <p>A writing tool's unknown argument is refused before the tool runs. An argument missing from
 * the schema would therefore work in the tool and never reach it - the caller would be told the
 * tool does not accept it. The same gap exists in the facade schema the facade caller reads, so
 * both schemas are checked here as well as the real tools/call path through the router.</p>
 */
public class TheExtensionOnlyArgumentReachesTheUpdateTest
{
    /** The argument this test is about. */
    private static final String ARGUMENT = "extensionOnly"; //$NON-NLS-1$

    private McpToolCatalog registry;

    private McpRequestRouter router;

    private IPreferenceStore store;

    private String presetBefore;

    private boolean presetWasDefault;

    /** Registers the real update tool under the preset that blocks nothing. */
    @Before
    public void onlyTheUpdateToolIsCallable()
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        presetWasDefault = store.isDefault(PrefKeys.PREF_TOOL_PRESET);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.ALL_TOOLS.name());
        registry = McpToolCatalog.getInstance();
        registry.clear();
        registry.register(new DatabaseUpdater());
        router = new McpRequestRouter();
    }

    /** Leaves the catalogue and the preset as they were found. */
    @After
    public void theServiceStops()
    {
        registry.clear();
        if (presetWasDefault)
        {
            store.setToDefault(PrefKeys.PREF_TOOL_PRESET);
        }
        else
        {
            store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
        }
    }

    /** Both schemas the update is launched through declare the argument. */
    @Test
    public void bothSchemasDeclareTheArgument()
    {
        String standalone = new DatabaseUpdater().getInputSchema();
        assertTrue(standalone, standalone.contains("\"" + ARGUMENT + "\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String facade = new InfobaseAdminFacadeTool().getInputSchema();
        assertTrue(facade, facade.contains("\"" + ARGUMENT + "\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The vocabulary the router asks reads the call's name as accepted, not ignored. */
    @Test
    public void theVocabularyAcceptsTheArgument()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("update_database", //$NON-NLS-1$
            new DatabaseUpdater(),
            Map.of("projectName", "P", ARGUMENT, "true")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("the reading has to be established for this assertion to mean anything", //$NON-NLS-1$
            reading.established());
        assertTrue(reading.unknown().toString(), reading.unknown().isEmpty());
    }

    /** A real tools/call carrying it reaches the tool, not the router's "does not accept" refusal. */
    @Test
    public void theRouterDoesNotRefuseTheCall()
    {
        JsonObject response = send("update_database", //$NON-NLS-1$
            "{\"projectName\":\"AiEdtNoSuchProjectForExtensionOnly\"," //$NON-NLS-1$
                + "\"" + ARGUMENT + "\":true}"); //$NON-NLS-1$

        assertNotNull("the call is answered as a tool result: " + response, response.get("result")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("text").getAsString(); //$NON-NLS-1$
        assertFalse("the router refused the declared argument: " + text, //$NON-NLS-1$
            text.contains("does not accept")); //$NON-NLS-1$
        assertTrue("the tool itself has to have answered: " + text, //$NON-NLS-1$
            text.contains("AiEdtNoSuchProjectForExtensionOnly")); //$NON-NLS-1$
        assertTrue("the extension-only gate has to have answered, not the readiness check: " + text, //$NON-NLS-1$
            text.contains("was refused before anything was started")); //$NON-NLS-1$
        assertTrue("the missing project is named by the resolver's own wording: " + text, //$NON-NLS-1$
            text.contains("Project not found: 'AiEdtNoSuchProjectForExtensionOnly'")); //$NON-NLS-1$
    }

    private JsonObject send(String tool, String argumentsJson)
    {
        String document = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" //$NON-NLS-1$ //$NON-NLS-2$
            + argumentsJson + "}}"; //$NON-NLS-1$
        return JsonParser.parseString(router.processRequest(document)).getAsJsonObject();
    }
}
