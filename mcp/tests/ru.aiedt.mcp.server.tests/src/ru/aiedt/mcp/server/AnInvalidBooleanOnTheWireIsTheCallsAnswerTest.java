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

    /**
     * A routing read that refuses its boolean reaches {@code McpHttpEndpoint.runToolCall}'s
     * {@code argumentRefusal} branch: {@code infobase_admin} with {@code start_client} reads
     * {@code updateBeforeLaunch} in {@code routesTo}, before any dispatch. The answer has to be
     * the call's isError result, not a JSON-RPC -32603 internal error.
     */
    @Test
    public void aRoutingReadRefusedInAdmitIsTheCallsErrorResult() throws Exception
    {
        server = LiveServer.start();
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"infobase_admin\",\"arguments\":{\"operation\":\"start_client\"," //$NON-NLS-1$
            + "\"updateBeforeLaunch\":\"maybe\"}}}"; //$NON-NLS-1$

        String text = refusedCallText(request);

        assertTrue(text, text.contains("'updateBeforeLaunch'")); //$NON-NLS-1$
        assertTrue(text, text.contains("'maybe'")); //$NON-NLS-1$
        assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
        assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
        assertFalse(text, text.contains("ArgumentValueRefusedException")); //$NON-NLS-1$
    }

    /**
     * {@code edit_metadata} declares {@code auto_borrow} boolean, so a malformed value is refused
     * by the facade preflight through the real gateway before the operation is queued.
     */
    @Test
    public void aDeclaredAutoBorrowBooleanIsRefusedThroughTheGateway() throws Exception
    {
        server = LiveServer.start();
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"edit_metadata\",\"arguments\":{\"operation\":" //$NON-NLS-1$
            + "\"add_object_attribute\",\"projectName\":\"NoSuchProjectForB3Wire\"," //$NON-NLS-1$
            + "\"ownerFqn\":\"Catalog.NoSuch\",\"name\":\"B3Attribute\",\"type\":\"String\"," //$NON-NLS-1$
            + "\"auto_borrow\":\"maybe\"}}}"; //$NON-NLS-1$

        String text = refusedCallText(request);

        assertTrue(text, text.contains("'auto_borrow'")); //$NON-NLS-1$
        assertTrue(text, text.contains("'maybe'")); //$NON-NLS-1$
        assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
        assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
    }

    /**
     * {@code config_io.skipValidation} goes through the shared boolean extractor, so an unusable
     * value is the call's typed refusal rather than a silent default.
     */
    @Test
    public void anUnreadableSkipValidationIsRefusedThroughTheGateway() throws Exception
    {
        server = LiveServer.start();
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"config_io\",\"arguments\":{\"operation\":" //$NON-NLS-1$
            + "\"export_configuration_to_cf\",\"projectName\":\"NoSuchProjectForB3Wire\"," //$NON-NLS-1$
            + "\"outputPath\":\"no-such-output.cf\",\"skipValidation\":\"maybe\"}}}"; //$NON-NLS-1$

        String text = refusedCallText(request);

        assertTrue(text, text.contains("'skipValidation'")); //$NON-NLS-1$
        assertTrue(text, text.contains("'maybe'")); //$NON-NLS-1$
        assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
    }

    /**
     * Posts one tools/call and returns the text of its isError result, asserting the wire shape
     * that distinguishes it from a JSON-RPC error.
     *
     * @param request the JSON-RPC request
     * @return the refusal text
     * @throws Exception when the request cannot be made
     */
    private String refusedCallText(String request) throws Exception
    {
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
        if (text.trim().startsWith("{")) //$NON-NLS-1$
        {
            JsonObject error = JsonParser.parseString(text).getAsJsonObject();
            if (error.has("error")) //$NON-NLS-1$
            {
                return error.get("error").getAsString(); //$NON-NLS-1$
            }
        }
        return text;
    }
}
