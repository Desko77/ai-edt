/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A malformed boolean reaches a real HTTP {@code tools/call} as the tool's {@code isError}
 * result, not as a JSON-RPC internal error.
 * <p>
 * The live route runs {@code McpHttpEndpoint.runToolCall} and {@code ToolRoad.admit} before the
 * router; a routing read such as {@code edit_metadata.routesTo} therefore sits outside the router's
 * typed-refusal catch unless routing itself catches it. This test drives the wire rather than
 * calling {@code router.processRequest} directly.
 * </p>
 */
public class AnInvalidBooleanOnTheWireIsTheCallsAnswerTest
{
    private LiveServer server;

    @After
    public void closeTheServer()
    {
        if (server != null)
        {
            server.close();
            server = null;
        }
    }

    /**
     * {@code edit_metadata} with an unusable batch answers HTTP 200 with {@code result.isError}
     * naming the argument and allowed form - no JSON-RPC error envelope and no -32603.
     */
    @Test
    public void anInvalidBatchOnTheWireIsAnErrorResultNotAnInternalError() throws Exception
    {
        server = LiveServer.start();
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"edit_metadata\",\"arguments\":{\"batch\":\"maybe\"}}}"; //$NON-NLS-1$

        LiveServer.Response answer = server.request("POST", "/mcp", //$NON-NLS-1$ //$NON-NLS-2$
            LiveServer.headers("Authorization", server.bearer()), request); //$NON-NLS-1$

        assertEquals("a refused argument is a normal tools/call answer", 200, answer.code); //$NON-NLS-1$
        JsonObject document = JsonParser.parseString(answer.body).getAsJsonObject();
        assertFalse("not a JSON-RPC error: " + answer.body, document.has("error")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = document.getAsJsonObject("result"); //$NON-NLS-1$
        assertTrue("the refusal is marked isError: " + answer.body, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
            .get("text").getAsString(); //$NON-NLS-1$
        assertTrue(text, text.contains("'batch'")); //$NON-NLS-1$
        assertTrue(text, text.contains("'maybe'")); //$NON-NLS-1$
        assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
        assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
        assertFalse(text, text.contains("ArgumentValueRefusedException")); //$NON-NLS-1$
    }
}
