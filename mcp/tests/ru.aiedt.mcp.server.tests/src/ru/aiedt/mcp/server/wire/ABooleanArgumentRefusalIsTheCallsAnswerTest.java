/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.McpHistory;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.McpHistoryReader;

/**
 * A supplied boolean argument the server cannot use is refused as the call's own answer, and the
 * tool does not act.
 * <p>
 * Driven through a real tool and the real router: {@code get_mcp_history} reads two booleans
 * through the shared extractor and has one observable action, {@code clear}. A value outside the
 * accepted spellings used to be dropped and the default applied, so the call reported success
 * while the caller's own value was never used - and {@code clear=maybe} left the history intact
 * without saying so.
 * </p>
 */
public class ABooleanArgumentRefusalIsTheCallsAnswerTest
{
    /** The tool whose entry the test looks for after a refused call that asked to clear. */
    private static final String SEEDED = "seeded_before_boolean_call"; //$NON-NLS-1$

    private McpToolCatalog registry;

    private McpRequestRouter router;

    /**
     * Registers the real reader and seeds a record the refused call would have cleared.
     */
    @Before
    public void registerTheHistoryReader()
    {
        registry = McpToolCatalog.getInstance();
        registry.clear();
        registry.register(new McpHistoryReader());
        router = new McpRequestRouter();
        McpHistory.clear();
        McpHistory.record(SEEDED, "{}", "{}", 1L, true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Leaves the shared buffer and the catalogue as they were found.
     */
    @After
    public void clearWhatThisTestWrote()
    {
        McpHistory.clear();
        registry.clear();
    }

    /**
     * An unusable boolean is answered as a tool result marked isError, names the argument and its
     * allowed form, and does not reach the action the same call asked for.
     */
    @Test
    public void anInvalidBooleanIsRefusedWithIsErrorBeforeTheToolActs()
    {
        String[][] unusable = {
            {"includeStats", "maybe"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"clear", "2"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"clear", "on"}}; //$NON-NLS-1$ //$NON-NLS-2$
        for (String[] supplied : unusable)
        {
            JsonObject response = send("{\"" + supplied[0] + "\":\"" + supplied[1] + "\"}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            assertNull("a refusal is a tool result, not a JSON-RPC error: " + response, //$NON-NLS-1$
                response.get("error")); //$NON-NLS-1$
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
            assertTrue("the refusal is not marked isError: " + result, //$NON-NLS-1$
                result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$

            String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                .get("text").getAsString(); //$NON-NLS-1$
            assertTrue(text, text.contains("'" + supplied[0] + "'")); //$NON-NLS-1$
            assertTrue(text, text.contains("'" + supplied[1] + "'")); //$NON-NLS-1$
            assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
            assertTrue(text, text.contains("true")); //$NON-NLS-1$
            assertTrue(text, text.contains("false")); //$NON-NLS-1$
            assertTrue(text, text.contains("yes")); //$NON-NLS-1$
            assertTrue(text, text.contains("no")); //$NON-NLS-1$
            assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
            assertFalse(text, text.contains("ArgumentValueRefusedException")); //$NON-NLS-1$

            // The tool's action did not happen: clear=true would have emptied the buffer.
            assertTrue("the refused call cleared the history it was told to clear: " + supplied[1], //$NON-NLS-1$
                recordedTools().contains(SEEDED));
        }
    }

    /**
     * A valid spelling in another case and with surrounding spaces is still applied as before.
     */
    @Test
    public void aValidBooleanSpellingStillActsThroughTheRouter()
    {
        JsonObject response = send("{\"clear\":\" YES \"}"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$

        assertNull("a valid boolean must not be refused: " + result, result.get("isError")); //$NON-NLS-1$
        JsonObject answer = result.getAsJsonObject("structuredContent"); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("cleared").getAsBoolean()); //$NON-NLS-1$
        assertFalse("clear=true emptied the seeded record", recordedTools().contains(SEEDED)); //$NON-NLS-1$
    }

    /**
     * Sends one tools/call for {@code get_mcp_history} through a fresh router.
     *
     * @param argumentsJson the arguments object
     * @return the response document
     */
    private JsonObject send(String argumentsJson)
    {
        String document = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"" + McpHistoryReader.NAME + "\",\"arguments\":" //$NON-NLS-1$ //$NON-NLS-2$
            + argumentsJson + "}}"; //$NON-NLS-1$
        return JsonParser.parseString(router.processRequest(document)).getAsJsonObject();
    }

    /**
     * @return the tool names the history buffer holds right now
     */
    private static Set<String> recordedTools()
    {
        Set<String> tools = new HashSet<>();
        for (Map<String, Object> call : McpHistory.recent(50))
        {
            tools.add(String.valueOf(call.get("tool"))); //$NON-NLS-1$
        }
        return tools;
    }
}
