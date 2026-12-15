/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.McpHistory;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.McpHistoryReader;

/**
 * A supplied numeric argument the server cannot use is refused as the call's own answer, and the
 * tool does not act.
 * <p>
 * Driven through a real read-only tool rather than a stub: {@code get_mcp_history} reads an integer
 * {@code limit} through the shared extractor and has one observable action of its own, {@code clear}.
 * The value used to be dropped and the default applied, so the call reported success while the
 * caller's own number was never used.
 * </p>
 * <p>
 * The action matters as much as the answer. A refusal that arrived after the buffer had been
 * emptied would still read correctly and would still have destroyed what the caller came to read, so
 * the test checks that the seeded record survived.
 * </p>
 */
public class ANumericArgumentRefusalIsTheCallsAnswerTest
{
    /** The tool whose entry the test looks for after a refused call that asked to clear. */
    private static final String SEEDED = "seeded_before_the_call"; //$NON-NLS-1$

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
     * An invalid {@code limit} is refused with the argument, the value and the statement that
     * nothing ran - and the {@code clear} the same call asked for did not happen. Every way a
     * supplied number can be unusable is covered, because each one used to be dropped the same
     * way.
     */
    @Test
    public void anInvalidLimitIsRefusedBeforeTheToolActs()
    {
        String[][] unusable = {
            {"abc", "is not a number"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"2.7", "is not a whole number"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"99999999999", "is outside the range this argument accepts"}}; //$NON-NLS-1$ //$NON-NLS-2$
        for (String[] supplied : unusable)
        {
            JsonObject response = send("{\"limit\":\"" + supplied[0] + "\",\"clear\":\"true\"}"); //$NON-NLS-1$ //$NON-NLS-2$

            assertNull("a refusal is a tool result, not a JSON-RPC error: " + response, //$NON-NLS-1$
                response.get("error")); //$NON-NLS-1$
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
            assertTrue("the refusal is not marked isError: " + result, //$NON-NLS-1$
                result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$

            String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                .get("text").getAsString(); //$NON-NLS-1$
            assertTrue(text, text.contains("'limit'")); //$NON-NLS-1$
            assertTrue(text, text.contains("'" + supplied[0] + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(text, text.contains(supplied[1]));
            assertTrue(text, text.contains("Nothing was executed")); //$NON-NLS-1$
            assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$

            // The tool's action did not happen: clear=true would have emptied the buffer.
            assertTrue("the refused call cleared the history it was told to clear: " + supplied[0], //$NON-NLS-1$
                recordedTools().contains(SEEDED));
        }
    }

    /**
     * A valid value is applied exactly as before: {@code limit} 1 returns one entry out of the three
     * that are buffered, where the default would have returned all three.
     */
    @Test
    public void aValidLimitIsStillApplied()
    {
        McpHistory.record("second_seed", "{}", "{}", 1L, true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        McpHistory.record("third_seed", "{}", "{}", 1L, true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject response = send("{\"limit\":\"1\",\"includeStats\":\"false\"}"); //$NON-NLS-1$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$

        assertNull("a valid limit must not be refused: " + result, result.get("isError")); //$NON-NLS-1$
        JsonObject answer = result.getAsJsonObject("structuredContent"); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        JsonArray entries = answer.getAsJsonArray("history"); //$NON-NLS-1$
        assertEquals("limit 1 must return one entry, not the default 50", 1, entries.size()); //$NON-NLS-1$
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
