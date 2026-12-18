/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.GenericPending;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.BslCodeReviewTool;
import ru.aiedt.mcp.server.toolkit.ops.FindDeadCodeTool;

/**
 * A background tool refuses a supplied argument it cannot use before its job starts, and the
 * refusal reaches the caller as the call's own {@code isError} answer.
 * <p>
 * A generic-Pending tool runs its whole body on the worker pool. Without a pass before dispatch,
 * the shared extractor's refusal is thrown on that worker thread and the registry turns it into a
 * {@code failedInBackground} result that names the exception class instead of the argument. The
 * probe stands in for {@code find_dead_code}: it is registered under that listed name and declares
 * the real tool's boolean argument, while its body records whether it was ever entered.
 * </p>
 */
public class ABackgroundArgumentRefusalIsTheCallsAnswerTest
{
    private McpToolCatalog registry;

    private McpRequestRouter router;

    /**
     * Prepares an empty catalogue with a fresh router.
     */
    @Before
    public void aFreshCatalogue()
    {
        registry = McpToolCatalog.getInstance();
        registry.clear();
        router = new McpRequestRouter();
    }

    /**
     * Leaves the shared catalogue empty as other tests expect.
     */
    @After
    public void clearTheCatalogue()
    {
        registry.clear();
    }

    /**
     * The background subject is refused by name before its body runs and no run entry is created.
     */
    @Test
    public void aBackgroundToolRefusesAnInvalidBooleanBeforeItsJobStarts()
    {
        DeadCodeProbe probe = new DeadCodeProbe();
        registry.register(probe);
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("projectName", "B3BackgroundProbeBoolean"); //$NON-NLS-1$ //$NON-NLS-2$
        arguments.put("includeFormModules", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = PendingWorkRegistry.computeRunKey(FindDeadCodeTool.NAME,
            GenericPending.canonicalParams(arguments));

        try
        {
            JsonObject response = send(FindDeadCodeTool.NAME, arguments);

            assertNull("a refusal is a tool result, not a JSON-RPC error: " + response, //$NON-NLS-1$
                response.get("error")); //$NON-NLS-1$
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
            assertTrue("the refusal is not marked isError: " + result, //$NON-NLS-1$
                result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
            String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                .get("text").getAsString(); //$NON-NLS-1$
            assertTrue(text, text.contains("'includeFormModules'")); //$NON-NLS-1$
            assertTrue(text, text.contains("'maybe'")); //$NON-NLS-1$
            assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
            assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
            assertFalse(text, text.contains("ArgumentValueRefusedException")); //$NON-NLS-1$
            assertFalse("the background body was entered for a refused argument", probe.ran.get()); //$NON-NLS-1$
            assertNull("no background entry was created for a refused argument", //$NON-NLS-1$
                PendingWorkRegistry.GENERIC.get(runKey));
        }
        finally
        {
            PendingWorkRegistry.GENERIC.remove(runKey);
        }
    }

    /**
     * A valid spelling still reaches the body through the generic-Pending flow.
     */
    @Test
    public void aValidBooleanStillRunsTheBackgroundTool()
    {
        DeadCodeProbe probe = new DeadCodeProbe();
        registry.register(probe);
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("projectName", "B3BackgroundProbeValid"); //$NON-NLS-1$ //$NON-NLS-2$
        arguments.put("includeFormModules", " YES "); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = PendingWorkRegistry.computeRunKey(FindDeadCodeTool.NAME,
            GenericPending.canonicalParams(arguments));

        try
        {
            JsonObject response = send(FindDeadCodeTool.NAME, arguments);
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$

            assertNull("a valid boolean must not be refused: " + result, result.get("isError")); //$NON-NLS-1$
            assertTrue("the background body ran", probe.ran.get()); //$NON-NLS-1$
            assertTrue(result.toString(), result.getAsJsonObject("structuredContent") //$NON-NLS-1$
                .get("includeFormModules").getAsBoolean()); //$NON-NLS-1$
        }
        finally
        {
            PendingWorkRegistry.GENERIC.remove(runKey);
        }
    }

    /**
     * A numeric refusal thrown by work already on the worker pool is still the call's own answer:
     * it comes back as the extractor's refusal, not as a cached {@code failedInBackground} document
     * naming the exception class. {@code code_review} is the real case with no boolean argument.
     */
    @Test
    public void aNumericRefusalFromBackgroundIsNotReportedAsFailedInBackground()
    {
        ReviewProbe probe = new ReviewProbe();
        registry.register(probe);
        Map<String, String> arguments = new LinkedHashMap<>();
        arguments.put("limit", "not-a-number"); //$NON-NLS-1$ //$NON-NLS-2$
        String runKey = PendingWorkRegistry.computeRunKey(BslCodeReviewTool.NAME,
            GenericPending.canonicalParams(arguments));

        try
        {
            JsonObject response = send(BslCodeReviewTool.NAME, arguments);
            JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$

            assertTrue("the refusal is marked isError: " + result, //$NON-NLS-1$
                result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
            String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
                .get("text").getAsString(); //$NON-NLS-1$
            assertTrue(text, text.contains("'limit'")); //$NON-NLS-1$
            assertTrue(text, text.contains("is not a number")); //$NON-NLS-1$
            assertTrue(text, text.contains("Allowed form:")); //$NON-NLS-1$
            assertFalse(text, text.contains("failedInBackground")); //$NON-NLS-1$
            assertFalse(text, text.contains("ArgumentValueRefusedException")); //$NON-NLS-1$
        }
        finally
        {
            PendingWorkRegistry.GENERIC.remove(runKey);
        }
    }

    /**
     * Sends one tools/call through the real router.
     *
     * @param toolName the wire tool name
     * @param arguments the flattened arguments
     * @return the response document
     */
    private JsonObject send(String toolName, Map<String, String> arguments)
    {
        JsonObject args = new JsonObject();
        for (Map.Entry<String, String> argument : arguments.entrySet())
        {
            args.addProperty(argument.getKey(), argument.getValue());
        }
        JsonObject params = new JsonObject();
        params.addProperty("name", toolName); //$NON-NLS-1$
        params.add("arguments", args); //$NON-NLS-1$
        JsonObject request = new JsonObject();
        request.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$
        request.addProperty("id", 1); //$NON-NLS-1$
        request.addProperty("method", "tools/call"); //$NON-NLS-1$ //$NON-NLS-2$
        request.add("params", params); //$NON-NLS-1$
        return JsonParser.parseString(router.processRequest(request.toString())).getAsJsonObject();
    }

    /**
     * A probe occupying the listed {@code find_dead_code} subject with the real boolean schema and
     * a body that records whether it was entered.
     */
    private static final class DeadCodeProbe implements IMcpTool
    {
        final AtomicBoolean ran = new AtomicBoolean();

        @Override
        public String getName()
        {
            return FindDeadCodeTool.NAME;
        }

        @Override
        public String getDescription()
        {
            return "a probe standing in for the dead-code analysis"; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
                + "\"projectName\":{\"type\":\"string\"}," //$NON-NLS-1$
                + "\"includeFormModules\":{\"type\":\"boolean\"}}}"; //$NON-NLS-1$
        }

        @Override
        public ResponseType getResponseType()
        {
            return ResponseType.JSON;
        }

        @Override
        public String execute(Map<String, String> params)
        {
            ran.set(true);
            boolean includeForms = JsonUtils.extractBooleanArgument(params, "includeFormModules", false); //$NON-NLS-1$
            return ToolResult.success().put("includeFormModules", includeForms).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * A probe occupying the listed {@code code_review} subject and reading an integer through the
     * shared extractor on the worker thread.
     */
    private static final class ReviewProbe implements IMcpTool
    {
        @Override
        public String getName()
        {
            return BslCodeReviewTool.NAME;
        }

        @Override
        public String getDescription()
        {
            return "a probe standing in for the code review"; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"integer\"}}}"; //$NON-NLS-1$
        }

        @Override
        public ResponseType getResponseType()
        {
            return ResponseType.JSON;
        }

        @Override
        public String execute(Map<String, String> params)
        {
            int limit = JsonUtils.extractIntArgument(params, "limit", 500); //$NON-NLS-1$
            return ToolResult.success().put("limit", limit).toJson(); //$NON-NLS-1$
        }
    }
}
