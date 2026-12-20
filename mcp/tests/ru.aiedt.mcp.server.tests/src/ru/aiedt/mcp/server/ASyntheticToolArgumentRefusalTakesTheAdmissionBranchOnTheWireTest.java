/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;
import ru.aiedt.mcp.server.wire.JsonUtils;

/**
 * A synthetic tool whose routing read refuses an unusable argument is answered through the HTTP
 * endpoint's {@code admission.argumentRefusal} branch, not through its ordinary worker dispatch.
 * <p>
 * The wire answer alone would not tell the two paths apart: the router catches the same typed
 * refusal when it runs on the worker thread. The probe therefore records the thread and active-call
 * state of every routing read. In the admission branch both reads happen on the request thread
 * before any {@code RunningToolCall} exists; the ordinary path runs the second read on the tool
 * executor with the call marked running. The probe's body is never entered in either path.
 * </p>
 */
public class ASyntheticToolArgumentRefusalTakesTheAdmissionBranchOnTheWireTest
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
     * Sends one tools/call naming the synthetic tool with an unusable boolean. The written answer
     * must be the protocol's normal {@code tools/call} error result with the extractor's own
     * sentence, while the admission branch answers it without starting a tool call or running the
     * body.
     *
     * @throws Exception when the request cannot be made
     */
    @Test
    public void aRoutingArgumentRefusalOnTheWireTakesTheAdmissionBranch() throws Exception
    {
        server = LiveServer.start();
        SyntheticRoutingRefusalProbe probe = new SyntheticRoutingRefusalProbe(server.endpoint());
        McpToolCatalog.getInstance().register(probe);
        String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"" + SyntheticRoutingRefusalProbe.NAME + "\"," //$NON-NLS-1$
            + "\"arguments\":{\"flag\":\"maybe\"}}}"; //$NON-NLS-1$

        LiveServer.Response answer = server.request("POST", "/mcp", //$NON-NLS-1$ //$NON-NLS-2$
            LiveServer.headers("Authorization", server.bearer()), request); //$NON-NLS-1$

        assertEquals("a refused argument is a normal HTTP tools/call answer", 200, answer.code); //$NON-NLS-1$
        JsonObject document = JsonParser.parseString(answer.body).getAsJsonObject();
        assertFalse("not a JSON-RPC error envelope: " + answer.body, document.has("error")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = document.getAsJsonObject("result"); //$NON-NLS-1$
        assertNotNull("a tools/call result is present: " + answer.body, result); //$NON-NLS-1$
        assertTrue("the refusal is marked isError: " + answer.body, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$

        String originalMessage = probe.refusalMessage();
        assertNotNull("the routing read refused the argument through the shared extractor", //$NON-NLS-1$
            originalMessage);
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
            .get("text").getAsString(); //$NON-NLS-1$
        assertEquals("the wire carries the extractor's sentence unchanged", originalMessage, //$NON-NLS-1$
            unwrapErrorDocument(text));
        assertTrue(originalMessage, originalMessage.contains("'flag'")); //$NON-NLS-1$
        assertTrue(originalMessage, originalMessage.contains("'maybe'")); //$NON-NLS-1$
        assertTrue(originalMessage, originalMessage.contains("Nothing was executed.")); //$NON-NLS-1$
        assertEquals("the tool body was never called", 0, probe.bodyCalls.get()); //$NON-NLS-1$

        List<RoutingRead> reads = new ArrayList<>(probe.routingReads);
        assertTrue("the routing read runs in admission and again while the answer is shaped", //$NON-NLS-1$
            reads.size() >= 2);
        RoutingRead admissionRead = reads.get(0);
        for (RoutingRead read : reads)
        {
            assertSame("the admission branch shapes the answer on the request thread, not a worker", //$NON-NLS-1$
                admissionRead.thread, read.thread);
            assertNull("a refusal at admission never enters the running-call lifecycle", //$NON-NLS-1$
                read.activeCall);
            assertEquals("a refusal at admission leaves no running tool count", 0, //$NON-NLS-1$
                read.runningCount);
        }
    }

    /**
     * Unwraps the JSON error document a text-shaped refusal may carry, leaving a plain sentence as
     * it is.
     *
     * @param text the content block's text
     * @return the refusal sentence
     */
    private static String unwrapErrorDocument(String text)
    {
        String trimmed = text.trim();
        if (!trimmed.startsWith("{")) //$NON-NLS-1$
        {
            return text;
        }
        JsonObject document = JsonParser.parseString(trimmed).getAsJsonObject();
        return document.has("error") ? document.get("error").getAsString() : text; //$NON-NLS-1$
    }

    /**
     * One {@code routesTo} read: which thread took it, and what the endpoint showed as running at
     * that moment.
     */
    private static final class RoutingRead
    {
        final Thread thread;

        final RunningToolCall activeCall;

        final int runningCount;

        RoutingRead(Thread thread, RunningToolCall activeCall, int runningCount)
        {
            this.thread = thread;
            this.activeCall = activeCall;
            this.runningCount = runningCount;
        }
    }

    /**
     * A synthetic tool that reads its declared boolean through the shared extractor in
     * {@code routesTo}, as a facade's routing read does. The extractor refuses {@code "maybe"} with
     * its standard {@link ArgumentValueRefusedException}; the body records any call and would return
     * a successful result if it were ever reached.
     */
    private static final class SyntheticRoutingRefusalProbe
        implements IMcpTool
    {
        static final String NAME = "synthetic_routing_refusal_probe"; //$NON-NLS-1$

        private final McpHttpEndpoint endpoint;

        final List<RoutingRead> routingReads = new CopyOnWriteArrayList<>();

        final AtomicInteger bodyCalls = new AtomicInteger();

        private volatile ArgumentValueRefusedException refusal;

        SyntheticRoutingRefusalProbe(McpHttpEndpoint endpoint)
        {
            this.endpoint = endpoint;
        }

        @Override
        public String getName()
        {
            return NAME;
        }

        @Override
        public String getDescription()
        {
            return "A synthetic tool whose routing read refuses an unusable argument."; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{\"flag\":{\"type\":\"boolean\"}}}"; //$NON-NLS-1$
        }

        @Override
        public ResponseType getResponseType()
        {
            return ResponseType.JSON;
        }

        @Override
        public String routesTo(Map<String, String> arguments)
        {
            routingReads.add(new RoutingRead(Thread.currentThread(), endpoint.getActiveToolCall(),
                endpoint.runningToolCount()));
            try
            {
                JsonUtils.extractBooleanArgument(arguments, "flag", false); //$NON-NLS-1$
                return null;
            }
            catch (ArgumentValueRefusedException refused)
            {
                refusal = refused;
                throw refused;
            }
        }

        @Override
        public String execute(Map<String, String> params)
        {
            bodyCalls.incrementAndGet();
            return "{\"success\":true}"; //$NON-NLS-1$
        }

        /**
         * @return the refusal thrown by the routing read
         */
        String refusalMessage()
        {
            ArgumentValueRefusedException thrown = refusal;
            return thrown == null ? null : thrown.getMessage();
        }
    }
}
