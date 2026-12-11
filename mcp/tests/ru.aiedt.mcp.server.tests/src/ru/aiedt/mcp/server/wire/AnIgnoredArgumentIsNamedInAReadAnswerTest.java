/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.McpHistory;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.CodeSearchTool;
import ru.aiedt.mcp.server.toolkit.ops.McpHistoryReader;
import ru.aiedt.mcp.server.toolkit.ops.ModuleSourceWriter;

/**
 * A reading tool still answers when the call carries a name it does not accept, and the answer says
 * so in its first line.
 * <p>
 * Driven through a real reading tool: {@code get_mcp_history} reads its {@code limit} and answers a
 * JSON document, so the test can check both halves - the result the caller came for, and the notice
 * that one of its names was ignored. A refusal here would be the wrong answer: nothing was going to
 * be changed, and the reading is still worth sending back.
 * </p>
 * <p>
 * The lenient cases are checked on the same terms: a facade accepting a parameter only the named
 * operation declares, an alias the shared timeout reader accepts, and a service field the call
 * itself carries - three names no schema of the tool in question mentions, and none of them a
 * mistake.
 * </p>
 */
public class AnIgnoredArgumentIsNamedInAReadAnswerTest
{
    /** A record the answers below are read out of. */
    private static final String SEEDED = "seeded_for_the_reader"; //$NON-NLS-1$

    /** The member a structured answer carries the ignored names under. */
    private static final String MEMBER_IGNORED = "ignoredArguments"; //$NON-NLS-1$

    private McpToolCatalog registry;

    private McpRequestRouter router;

    private IPreferenceStore store;

    private String presetBefore;

    private boolean presetWasDefault;

    /**
     * Registers the real reader and seeds one record.
     * <p>
     * The preset is pinned to the one that blocks nothing, so the writing tool used below answers
     * for itself instead of being switched off by a neighbour's leftover preset.
     * </p>
     */
    @Before
    public void registerTheHistoryReader()
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        presetWasDefault = store.isDefault(PrefKeys.PREF_TOOL_PRESET);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.ALL_TOOLS.name());
        registry = McpToolCatalog.getInstance();
        registry.clear();
        registry.register(new McpHistoryReader());
        router = new McpRequestRouter();
        McpHistory.clear();
        McpHistory.record(SEEDED, "{}", "{}", 1L, true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Leaves the shared buffer, the catalogue and the preset as they were found.
     */
    @After
    public void clearWhatThisTestWrote()
    {
        McpHistory.clear();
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

    /**
     * The call answers its result, and the first content block is the notice naming the ignored
     * name and the declared one it was probably meant to be. The structured payload carries the
     * name too, for a client that reads only that.
     */
    @Test
    public void aReadStillAnswersAndSaysWhatItIgnored()
    {
        JsonObject result = send(McpHistoryReader.NAME, "{\"limt\":\"1\"}").getAsJsonObject("result"); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("a reading tool must not be refused over a name it does not read: " + result, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$

        JsonArray content = result.getAsJsonArray("content"); //$NON-NLS-1$
        String notice = content.get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$
        assertTrue("the notice has to name the tool: " + notice, //$NON-NLS-1$
            notice.contains("'get_mcp_history'")); //$NON-NLS-1$
        assertTrue("the notice has to name the ignored argument: " + notice, //$NON-NLS-1$
            notice.contains("'limt'")); //$NON-NLS-1$
        assertTrue("a name nobody knows needs the nearest one that is declared: " + notice, //$NON-NLS-1$
            notice.contains("did you mean 'limit'")); //$NON-NLS-1$
        assertEquals("the tool's own answer has to be behind the notice, not replaced by it", 2, //$NON-NLS-1$
            content.size());

        JsonObject payload = result.getAsJsonObject("structuredContent"); //$NON-NLS-1$
        assertTrue("the reading itself has to be answered: " + payload, //$NON-NLS-1$
            payload.get("success").getAsBoolean()); //$NON-NLS-1$
        JsonArray ignored = payload.getAsJsonArray("ignoredArguments"); //$NON-NLS-1$
        assertEquals("the payload has to carry the name a structured client would otherwise miss", //$NON-NLS-1$
            1, ignored.size());
        assertEquals("limt", ignored.get(0).getAsString()); //$NON-NLS-1$
        assertEquals("the ignored name must not stop the reading itself", 1, //$NON-NLS-1$
            payload.getAsJsonArray("history").size()); //$NON-NLS-1$
    }

    /**
     * A name the shared timeout reader accepts beside the declared one is not a typo and is not
     * reported: callers written against an older build send it, and the server reads it.
     */
    @Test
    public void aRegisteredAliasIsNotReported()
    {
        JsonObject result = send(McpHistoryReader.NAME,
            "{\"waitSeconds\":\"5\",\"limit\":\"1\"}").getAsJsonObject("result"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNoNotice(result);
        assertTrue("the reading has to be answered: " + result, //$NON-NLS-1$
            result.getAsJsonObject("structuredContent").get("success").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A parameter only the named operation declares is what a facade's call may carry: the schema
     * advertises the union, and the operation the call names is what decides. {@code maxResults} is
     * declared by no facade schema and recorded for {@code text_search}.
     */
    @Test
    public void aParameterOfTheNamedOperationIsAccepted()
    {
        registry.register(new CodeSearchTool());
        JsonObject result = send(CodeSearchTool.NAME,
            "{\"operation\":\"text_search\",\"query\":\"Counterpart\",\"maxResults\":\"5\"}") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("result"); //$NON-NLS-1$

        String text = result.toString();
        assertFalse("a recorded operation parameter must not be called unknown: " + text, //$NON-NLS-1$
            text.contains("does not accept")); //$NON-NLS-1$
        assertFalse("and it must not arrive as an ignored name either: " + text, //$NON-NLS-1$
            text.contains(MEMBER_IGNORED)); //$NON-NLS-1$
    }

    /**
     * A key the call itself carries - here the help topic - is accepted by a writing tool too, and
     * the tool answers its own refusal about the missing project rather than one about the name.
     */
    @Test
    public void aServiceFieldIsNotRefusedEvenByAWriter()
    {
        registry.register(new ModuleSourceWriter());
        JsonObject result = send(ModuleSourceWriter.NAME,
            "{\"modulePath\":\"CommonModules/Probe/Module.bsl\",\"topic\":\"something\"}") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("result"); //$NON-NLS-1$

        String text = result.toString();
        assertFalse("a service field must not be taken for a typo: " + text, //$NON-NLS-1$
            text.contains("does not accept")); //$NON-NLS-1$
        assertTrue("the tool has to answer for itself: " + text, text.contains("projectName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Asserts that an answer carries no notice about ignored names.
     *
     * @param result the tools/call result
     */
    private static void assertNoNotice(JsonObject result)
    {
        assertFalse("nothing here is a name the tool does not accept: " + result, //$NON-NLS-1$
            result.toString().contains("does not accept")); //$NON-NLS-1$
        JsonArray content = result.getAsJsonArray("content"); //$NON-NLS-1$
        assertEquals("an accepted call gets the tool's own answer and nothing before it", 1, //$NON-NLS-1$
            content.size());
    }

    /**
     * Sends one tools/call through the router.
     *
     * @param tool the tool name
     * @param argumentsJson the arguments object
     * @return the response document
     */
    private JsonObject send(String tool, String argumentsJson)
    {
        String document = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" //$NON-NLS-1$ //$NON-NLS-2$
            + argumentsJson + "}}"; //$NON-NLS-1$
        return JsonParser.parseString(router.processRequest(document)).getAsJsonObject();
    }
}
