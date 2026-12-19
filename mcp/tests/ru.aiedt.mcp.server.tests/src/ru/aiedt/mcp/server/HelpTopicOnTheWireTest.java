/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.OperationContract;

/**
 * A help topic reaches the real router, including its argument-vocabulary gate, and comes back as
 * the operation's live contract. The schemas of these two workshops never declared the topic
 * argument before, and the gate is what every call passes before the tool executes.
 */
public class HelpTopicOnTheWireTest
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

    private static String textOf(String body)
    {
        JsonObject document = JsonParser.parseString(body).getAsJsonObject();
        assertFalse("not a JSON-RPC error: " + body, document.has("error")); //$NON-NLS-1$
        JsonObject result = document.getAsJsonObject("result"); //$NON-NLS-1$
        assertFalse("the tool call must not be refused: " + body, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonElement structured = result.get("structuredContent"); //$NON-NLS-1$
        if (structured != null && structured.isJsonObject())
        {
            String fromEnvelope = envelopeText(structured.getAsJsonObject());
            if (fromEnvelope != null)
            {
                return fromEnvelope;
            }
        }
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
            .get("text").getAsString(); //$NON-NLS-1$
        if (!text.stripLeading().startsWith("{")) //$NON-NLS-1$
        {
            return text;
        }
        try
        {
            JsonElement inner = JsonParser.parseString(text);
            if (inner.isJsonObject())
            {
                String fromEnvelope = envelopeText(inner.getAsJsonObject());
                if (fromEnvelope != null)
                {
                    return fromEnvelope;
                }
            }
        }
        catch (RuntimeException notJson)
        {
            // The content block is a summary line rather than the JSON document.
        }
        return text;
    }

    private static String envelopeText(JsonObject envelope)
    {
        for (String key : new String[] {"text", "help", "message", "body"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            JsonElement value = envelope.get(key);
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
            {
                return value.getAsString();
            }
        }
        return null;
    }

    @Test
    public void aHelpTopicCrossesTheRouterAndAnswersWithTheContract() throws Exception
    {
        server = LiveServer.start();
        String[][] calls = {
            {"xdto_workshop", "remove_object_type", "name"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {"external_data_source_workshop", "add_table", "name"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] call : calls)
        {
            String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
                + "\"params\":{\"name\":\"" + call[0] + "\",\"arguments\":{\"operation\":\"help\"," //$NON-NLS-1$
                + "\"topic\":\"" + call[1] + "\"}}}"; //$NON-NLS-1$
            LiveServer.Response answer = server.request("POST", "/mcp", //$NON-NLS-1$ //$NON-NLS-2$
                LiveServer.headers("Authorization", server.bearer()), request); //$NON-NLS-1$
            assertEquals("a help call is a normal tool answer: " + answer.body, 200, answer.code); //$NON-NLS-1$
            JsonObject contract = OperationContract.parseFenced(textOf(answer.body));
            assertNotNull("the help call must answer with the structured contract: " + answer.body, //$NON-NLS-1$
                contract);
            assertEquals(call[1], contract.get("operation").getAsString()); //$NON-NLS-1$
            assertNotNull("the contract must list the operation's arguments: " + answer.body, //$NON-NLS-1$
                OperationContract.argument(contract, call[2])); //$NON-NLS-1$
            assertTrue("a map contract does not claim per-operation requiredness", //$NON-NLS-1$
                !OperationContract.argument(contract, call[2]).has("required")); //$NON-NLS-1$
        }
    }
}
