/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.jface.preference.IPreferenceStore;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.McpHistory;
import ru.aiedt.mcp.server.McpHttpEndpoint;
import ru.aiedt.mcp.server.RunningToolCall;
import ru.aiedt.mcp.server.OperatorSignal;
import ru.aiedt.mcp.server.settings.HistorySettings;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.wire.jsonrpc.DiscoverResult;
import ru.aiedt.mcp.server.wire.jsonrpc.InitializeResult;
import ru.aiedt.mcp.server.wire.jsonrpc.JsonRpcRequest;
import ru.aiedt.mcp.server.wire.jsonrpc.JsonRpcResponse;
import ru.aiedt.mcp.server.wire.jsonrpc.TaskResult;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolCallResult;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolsListResult;
import ru.aiedt.mcp.server.toolkit.ops.CheckDocReader;
import ru.aiedt.mcp.server.support.ArgumentVocabulary;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.FailureShape;
import ru.aiedt.mcp.server.support.GenericPending;
import ru.aiedt.mcp.server.support.InstanceRegistry;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.TaskDirectory;
import ru.aiedt.mcp.server.support.ResponseCap;
import ru.aiedt.mcp.server.support.ToolCallScope;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.support.ToolRoad;
import ru.aiedt.mcp.server.support.UiSync;
import ru.aiedt.mcp.server.support.guidance.AgentGuidance;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;

/**
 * Turns a JSON-RPC document into a tool call and the tool's answer back into a JSON-RPC document.
 * <p>
 * The methods recognized are {@code initialize}, {@code notifications/initialized},
 * {@code notifications/cancelled}, {@code tools/list}, {@code tools/call}, {@code ping},
 * {@code prompts/list}, {@code resources/templates/list}, {@code resources/list},
 * {@code resources/read}, {@code server/discover} and the three {@code tasks/*} methods of the task
 * extension - everything else is a method-not-found. Transport
 * concerns (sockets, CORS, authentication, HTTP status, SSE framing) belong to the server that owns
 * this handler; nothing below knows they exist.
 * </p>
 * <p>
 * One instance serves every request, from several threads at once. It holds no request state, and it
 * must stay that way.
 * </p>
 * <p>
 * The handler answers even when it fails: a bad document, an unknown method or a tool that threw all
 * come back as a JSON-RPC document, never as a thrown exception.
 * </p>
 */
public class McpRequestRouter
{
    /** Any well-formed date shape is accepted as a revision, which keeps older clients talking. */
    private static final Pattern MCP_REVISION = Pattern.compile("\\d{4}-\\d{2}-\\d{2}"); //$NON-NLS-1$

    /** Echoed when the client's id cannot be determined; clients tolerate it, a null id would vanish. */
    private static final Object FALLBACK_REQUEST_ID = Integer.valueOf(1);

    private static final String EMBEDDED_URI_PREFIX = "embedded://"; //$NON-NLS-1$

    private static final String MIME_MARKDOWN = "text/markdown"; //$NON-NLS-1$

    private static final String MIME_PNG = "image/png"; //$NON-NLS-1$

    /** Literal, and load bearing: agents key on this token, and the interrupt path emits it too. */
    private static final String SIGNAL_TOKEN = "USER SIGNAL"; //$NON-NLS-1$

    private static final String PARAM_PROTOCOL_VERSION = "protocolVersion"; //$NON-NLS-1$

    private static final String MEMBER_USER_SIGNAL = "userSignal"; //$NON-NLS-1$

    /**
     * The member a reading tool's answer carries when the call named arguments it does not accept.
     * Beside the text block, because a client that reads only {@code structuredContent} has nothing
     * else to learn it from.
     */
    private static final String MEMBER_IGNORED_ARGUMENTS = "ignoredArguments"; //$NON-NLS-1$

    private static final String MEMBER_TYPE = "type"; //$NON-NLS-1$

    private static final String MEMBER_MESSAGE = "message"; //$NON-NLS-1$

    private static final String MSG_INVALID_REQUEST = "Invalid request: JSON-RPC 2.0 expected"; //$NON-NLS-1$

    private static final String MSG_PARSE_ERROR = "Parse error: request body is not valid JSON"; //$NON-NLS-1$

    private static final String MSG_METHOD_NOT_FOUND = "Method not found"; //$NON-NLS-1$

    private static final String EMPTY = ""; //$NON-NLS-1$

    /**
     * How long a discovery answer stays fresh. An hour: what it reports - served revisions,
     * capabilities, identity - changes only when the plugin itself is replaced, and that restarts
     * the server anyway.
     */
    private static final long DISCOVER_TTL_MS = 3_600_000L;

    /**
     * Who may cache it. Private, not public: the answer names the workspace this EDT has open, and
     * a shared cache would hand one developer's workspace name to another.
     */
    private static final String CACHE_SCOPE_PRIVATE = "private"; //$NON-NLS-1$

    /**
     * How long a resource answer stays fresh. Zero: the answer describes what this installation can
     * hand over at this instant, and the server promises no interval in which a repeated call must
     * return the same bytes. The member is still required of a cacheable result, so the answer says
     * zero rather than leaving it out.
     */
    private static final long RESOURCE_TTL_MS = 0L;

    private final McpToolCatalog toolRegistry;

    /**
     * Creates a handler over the tool registry. The registry may still be empty at this point; it is
     * consulted per request, not captured.
     */
    public McpRequestRouter()
    {
        this(McpToolCatalog.getInstance());
    }

    /**
     * Builds a handler over a catalogue of its own, so a test can drive {@code tools/list} with a
     * session preset in force without changing the process environment.
     *
     * @param toolRegistry the registry to read; never <code>null</code>
     */
    McpRequestRouter(McpToolCatalog toolRegistry)
    {
        this.toolRegistry = toolRegistry;
    }

    /**
     * Handles one JSON-RPC document.
     *
     * @param requestBody the raw request body; may be malformed or <code>null</code>
     * @return the response document, or <code>null</code> when the request was a notification and
     *         there is nothing to answer
     */
    public String processRequest(String requestBody)
    {
        return processRequest(requestBody, null);
    }

    /**
     * Handles one JSON-RPC document on behalf of a named client.
     * <p>
     * The session is the client's own name for itself, echoed back after the handshake.
     * It is a string and nothing else - the transport stays where it is. It matters for
     * one method: a withdrawal names a request id, and ids are unique within a client
     * rather than across the server.
     * </p>
     *
     * @param requestBody the raw request body; may be malformed or <code>null</code>
     * @param sessionId the client's session, or <code>null</code> when it named none
     * @return the response document, or <code>null</code> when the request was a notification and
     *         there is nothing to answer
     */
    public String processRequest(String requestBody, String sessionId)
    {
        Object requestId = FALLBACK_REQUEST_ID;
        try
        {
            JsonElement document;
            try
            {
                document = parseDocument(requestBody);
            }
            catch (JsonParseException e)
            {
                Activator.logError("Malformed JSON-RPC request body", e); //$NON-NLS-1$
                return failure(requestId, McpServerMeta.ERROR_PARSE, MSG_PARSE_ERROR);
            }

            JsonRpcRequest request = readRequest(document);
            requestId = resolveRequestId(request);

            if (request == null || !McpServerMeta.JSONRPC_VERSION.equals(request.getJsonrpc()))
            {
                return failure(requestId, McpServerMeta.ERROR_INVALID_REQUEST, MSG_INVALID_REQUEST);
            }

            // Which era this ONE request speaks, decided from the request alone. Nothing is
            // remembered between requests, so a legacy and a modern client may interleave.
            ProtocolEra era = ProtocolEra.of(request);
            String refusal = refuseUnservableRequest(requestId, era);
            if (refusal != null)
            {
                return refusal;
            }

            String method = request.getMethod();
            if (McpServerMeta.METHOD_SERVER_DISCOVER.equals(method))
            {
                // Answered whatever era asked: this is the method a client uses precisely when it
                // does not yet know which era the server belongs to.
                return answer(requestId, buildDiscoverResult(), era);
            }
            if (McpServerMeta.METHOD_INITIALIZE.equals(method))
            {
                return answer(requestId, buildInitializeResult(request), era);
            }
            if (McpServerMeta.METHOD_INITIALIZED.equals(method))
            {
                return null;
            }
            if (McpServerMeta.METHOD_CANCELLED.equals(method))
            {
                withdrawRequest(request, sessionId);
                return null;
            }
            if (McpServerMeta.METHOD_TOOLS_LIST.equals(method))
            {
                return answer(requestId, buildToolsList(), era);
            }
            if (McpServerMeta.METHOD_TOOLS_CALL.equals(method))
            {
                return callTool(request, requestId, era);
            }
            if (McpServerMeta.METHOD_PING.equals(method))
            {
                // The whole of it. A ping asks whether anything is listening, and the answer is
                // that something answered.
                return answer(requestId, new java.util.LinkedHashMap<String, Object>(), era);
            }
            if (McpServerMeta.METHOD_RESOURCES_LIST.equals(method))
            {
                return answer(requestId, buildResourcesList(), era);
            }
            if (McpServerMeta.METHOD_RESOURCES_READ.equals(method))
            {
                return readResource(request, requestId, era);
            }
            if (McpServerMeta.METHOD_RESOURCES_TEMPLATES_LIST.equals(method))
            {
                // Part of the resources capability this server declares. It holds no templates -
                // every resource it returns is named by the call that produced it - so the list is
                // empty, which is an answer; "method not found" would contradict the declaration.
                java.util.Map<String, Object> templates = new CacheableResourceResult();
                templates.put("resourceTemplates", new java.util.ArrayList<>()); //$NON-NLS-1$
                return answer(requestId, templates, era);
            }
            if (McpServerMeta.METHOD_PROMPTS_LIST.equals(method))
            {
                java.util.Map<String, Object> prompts = new java.util.LinkedHashMap<>();
                prompts.put("prompts", new java.util.ArrayList<>()); //$NON-NLS-1$
                return answer(requestId, prompts, era);
            }
            if (McpServerMeta.METHOD_TASKS_GET.equals(method)
                || McpServerMeta.METHOD_TASKS_CANCEL.equals(method)
                || McpServerMeta.METHOD_TASKS_UPDATE.equals(method))
            {
                return handleTask(request, requestId, era, method);
            }
            return failure(requestId, McpServerMeta.ERROR_METHOD_NOT_FOUND, MSG_METHOD_NOT_FOUND);
        }
        catch (Exception e)
        {
            Activator.logError("MCP request handling failed", e); //$NON-NLS-1$
            // A tool's exception message can carry PII (a query that echoed user data, a
            // path with an INN, ...) and would otherwise bypass the redaction applied to
            // normal results.
            String msg = e.getMessage();
            if (piiRedactEnabled() && msg != null)
            {
                msg = ru.aiedt.mcp.server.support.SensitiveTextMasker.redact(msg);
            }
            return failure(requestId, McpServerMeta.ERROR_INTERNAL, msg);
        }
    }

    /**
     * Reads the body as a JSON document, without yet caring what is in it.
     * <p>
     * Splitting this from {@link #readRequest(JsonElement)} is what lets the two failures be told
     * apart: a body that is not JSON at all is a parse error, a body that is fine JSON but not a
     * JSON-RPC request is an invalid request. They carry different codes.
     * </p>
     *
     * @param requestBody the raw body
     * @return the document, or <code>null</code> when the body is empty
     * @throws JsonParseException when the body is not JSON
     */
    private static JsonElement parseDocument(String requestBody)
    {
        if (requestBody == null || requestBody.trim().isEmpty())
        {
            return null;
        }
        return JsonParser.parseString(requestBody);
    }

    /**
     * Reads a parsed document as a JSON-RPC request.
     *
     * @param document the parsed body; may be <code>null</code>
     * @return the request, or <code>null</code> when the document is not a JSON object, or is one
     *         whose members are not the shape a request expects. Neither is a parse error - the JSON
     *         itself was well formed - so both come back as an invalid request.
     */
    private static JsonRpcRequest readRequest(JsonElement document)
    {
        if (document == null || !document.isJsonObject())
        {
            return null;
        }
        try
        {
            return GsonHolder.get().fromJson(document, JsonRpcRequest.class);
        }
        catch (JsonParseException e)
        {
            Activator.logError("JSON-RPC request has a member of the wrong type", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Works out the id to echo.
     * <p>
     * A whole number now arrives as a {@link Long} and needs nothing done to it. The {@link Double}
     * branch survives for the number that is not whole, and for the client that predates the parser
     * settings: an id echoed as {@code 0.0} no longer matches the request it answers.
     * </p>
     * <p>
     * Strings pass through, and a missing id falls back rather than becoming <code>null</code> (a
     * <code>null</code> id would drop the member from the envelope entirely).
     * </p>
     *
     * @param request the parsed request; may be <code>null</code>
     * @return the id to echo, never <code>null</code>
     */
    private static Object resolveRequestId(JsonRpcRequest request)
    {
        Object id = request != null ? request.getId() : null;
        if (id == null)
        {
            return FALLBACK_REQUEST_ID;
        }
        if (id instanceof Double)
        {
            double value = ((Double)id).doubleValue();
            if (value == Math.floor(value) && !Double.isInfinite(value) && value >= Long.MIN_VALUE
                && value <= Long.MAX_VALUE)
            {
                return Long.valueOf((long)value);
            }
        }
        return id;
    }

    /**
     * Serves the three methods of the tasks extension.
     * <p>
     * They exist only in the current revision, so a caller of the older one is told the method does
     * not exist - which is true for it. What is NOT required here is the extension declaration: the
     * task id is itself proof that this server handed the caller a task, and it only does that for
     * a caller that declared. Demanding the declaration again on the poll would refuse a client
     * that is holding a handle this server gave it, which helps nobody.
     * </p>
     *
     * @param request the request.
     * @param requestId the id to echo.
     * @param era the era it speaks.
     * @param method which of the three it is.
     * @return the answer document
     */
    private String handleTask(JsonRpcRequest request, Object requestId, ProtocolEra era, String method)
    {
        if (!era.isModern())
        {
            return failure(requestId, McpServerMeta.ERROR_METHOD_NOT_FOUND, MSG_METHOD_NOT_FOUND);
        }
        String taskId = taskIdOf(request);
        if (taskId == null || taskId.isEmpty())
        {
            return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                "tasks methods need a taskId"); //$NON-NLS-1$
        }
        TaskDirectory directory = TaskDirectory.getInstance();
        if (McpServerMeta.METHOD_TASKS_CANCEL.equals(method))
        {
            if (!directory.cancel(taskId))
            {
                return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                    "Failed to cancel task: no task with id " + taskId); //$NON-NLS-1$
            }
            return answer(requestId, new java.util.LinkedHashMap<String, Object>(), era);
        }
        if (McpServerMeta.METHOD_TASKS_UPDATE.equals(method))
        {
            // Acknowledged and nothing more, because this server never asks a task for input: no
            // run here pauses on a question. The specification says to ignore responses to keys
            // that are not outstanding, and here none ever are. Answering a bare acknowledgement is
            // the honest reading of that; refusing would tell a client it did something wrong.
            if (directory.poll(taskId) == null)
            {
                return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                    "Failed to update task: no task with id " + taskId); //$NON-NLS-1$
            }
            return answer(requestId, new java.util.LinkedHashMap<String, Object>(), era);
        }
        TaskDirectory.Task task = directory.poll(taskId);
        if (task == null)
        {
            return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                "Failed to retrieve task: no task with id " + taskId); //$NON-NLS-1$
        }
        // One reading of the task, under the lock settle and cancel take: read field by field, a
        // poll could find the result not yet there and the status already failed, and answer a
        // terminal task with neither a result nor an error.
        TaskResult state;
        synchronized (task)
        {
            state = TaskResult.state(task, redactIfAsked(task.statusMessage, true),
                finishedResultOf(task), failureOf(task));
        }
        return answer(requestId, state, era);
    }

    /**
     * Reads {@code params.taskId}.
     *
     * @param request the request.
     * @return the id, or null when the request carried none.
     */
    private static String taskIdOf(JsonRpcRequest request)
    {
        if (request == null || request.getParams() == null)
        {
            return null;
        }
        Object id = request.getParams().get("taskId"); //$NON-NLS-1$
        return id instanceof String ? (String)id : null;
    }

    /**
     * Raises the cancellation flag of the call a client has withdrawn.
     * <p>
     * This is the only way the flag rises from off the UI thread. The operator's button runs on the
     * SWT thread, and a scan that reads the EDT model holds that same thread for its whole run, so
     * for those tools the button cannot be pressed while there is anything to stop. A notification
     * arrives on a request thread and is not blocked by any of that.
     * </p>
     * <p>
     * The withdrawn call is still answered. The specification says a receiver should not respond to
     * a cancelled request and that a sender must ignore a response that arrives anyway; over plain
     * HTTP the request is an exchange that has to be closed, and the answer it closes with is the
     * partial result the scan had reached - which is worth more to a caller that changed its mind
     * about waiting than an empty socket.
     * </p>
     *
     * @param request the notification; its params name the id of the request being withdrawn
     * @param sessionId the client that sent it, so the id is matched within that client
     */
    private static void withdrawRequest(JsonRpcRequest request, String sessionId)
    {
        Object named = request != null && request.getParams() != null
            ? request.getParams().get("requestId") : null; //$NON-NLS-1$
        McpHttpEndpoint server = getServer();
        if (server == null)
        {
            return;
        }
        Object why = request != null && request.getParams() != null
            ? request.getParams().get("reason") : null; //$NON-NLS-1$
        String reason = why instanceof String && !((String)why).isEmpty()
            ? (String)why : "withdrawn by the client"; //$NON-NLS-1$
        // One question, answered under the server's own lock. Asked as two - is there a
        // call, and if not remember this - the call could enrol in between, find no
        // memo, and run on while the memo waited for somebody else.
        String stopped = server.withdrawCall(named, sessionId, reason);
        if (stopped == null)
        {
            Activator.logDebug("notifications/cancelled names no call in flight: " + named); //$NON-NLS-1$
            return;
        }
        Activator.logInfo("notifications/cancelled raised the flag on " + stopped //$NON-NLS-1$
            + ": " + reason); //$NON-NLS-1$
    }

    /**
     * Shapes a finished task's answer the way the original call would have shaped it.
     * <p>
     * The same tool, the same arguments, the same shaping: a client that waited must not get a
     * differently-shaped answer from one that did not. When the tool is no longer registered - it
     * was switched off while the work ran - the text is handed over as text rather than dropped.
     * </p>
     *
     * <p>
     * A task that failed on the tool's own refusal still holds the tool's answer, and that answer
     * is what the call would have returned: a result with {@code isError}, not a JSON-RPC error.
     * </p>
     *
     * @param task the finished task.
     * @return the result, or null unless the task completed or the tool refused.
     */
    private Object finishedResultOf(TaskDirectory.Task task)
    {
        boolean answered = TaskDirectory.COMPLETED.equals(task.status)
            || TaskDirectory.FAILED.equals(task.status);
        if (!answered || task.result == null)
        {
            return null;
        }
        IMcpTool tool = task.toolName == null ? null : toolRegistry.getTool(task.toolName);
        String answer = task.result;
        if (tool == null)
        {
            // The tool was switched off while the work ran. The text is still handed over, but it
            // still passes the masker: whether a preference applies must not depend on which tools
            // happen to be enabled when the answer is collected.
            return ToolCallResult.text(redactIfAsked(answer, true));
        }
        boolean maskable = tool.getResponseType() != IMcpTool.ResponseType.IMAGE;
        int responseLimit = effectiveResponseLimit();
        if (responseLimit > 0 && maskable && ResponseCap.exceeds(answer, responseLimit))
        {
            long originalBytes = ResponseCap.byteLength(answer);
            answer = ResponseCap.truncateUtf8(answer, responseLimit);
            return ToolCallResult.text(redactIfAsked(answer, true) + "\n\n[" //$NON-NLS-1$
                + ErrorTags.TRUNCATED.wire() + "=true: the task's result was " + originalBytes //$NON-NLS-1$
                + " bytes; its payload was truncated to " + responseLimit //$NON-NLS-1$
                + " bytes before this notice.]"); //$NON-NLS-1$
        }
        // Masked and capped exactly as a synchronous answer from the same tool would be. Going
        // straight to shaping meant a result collected through a task escaped both - so turning on
        // the masking preference protected every answer except the ones that took the longest, and
        // those are the runs over whole configurations.
        return shapeResult(tool, task.arguments, redactIfAsked(answer, maskable), null,
            isPlainTextMode());
    }

    /**
     * Masks personal data in a tool's own output when the preference asks for it.
     *
     * @param text the tool's answer.
     * @param maskable false for an image blob, where masking would corrupt the payload.
     * @return the text, masked or as it was
     */
    private static String redactIfAsked(String text, boolean maskable)
    {
        if (text == null || !maskable || !piiRedactEnabled())
        {
            return text;
        }
        return ru.aiedt.mcp.server.support.SensitiveTextMasker.redact(text);
    }

    /**
     * Builds the JSON-RPC error a failed task reports.
     * <p>
     * Only a run that produced no answer reports an error. A task that failed on the tool's own
     * refusal answers that refusal as its result, see {@link #finishedResultOf}.
     * </p>
     *
     * @param task the task.
     * @return the error object, or null unless the task failed without an answer.
     */
    static Object failureOf(TaskDirectory.Task task)
    {
        if (!TaskDirectory.FAILED.equals(task.status) || task.result != null)
        {
            return null;
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", McpServerMeta.ERROR_INTERNAL); //$NON-NLS-1$
        error.put("message", task.failure == null ? "The task failed." //$NON-NLS-1$ //$NON-NLS-2$
            : redactIfAsked(task.failure, true));
        return error;
    }

    /**
     * Turns a pending answer into a task, for a caller that said it understands tasks.
     * <p>
     * The pending answer is this server's own construction - one function builds it, for every slow
     * tool - so recognising it is reading a shape we wrote, not guessing at foreign text. The cheap
     * checks come first because this runs on every tool result: a pending answer is small and
     * always carries both marks, so anything large or missing either of them is not one.
     * </p>
     *
     * @param toolName the tool that was called.
     * @param arguments the call's arguments.
     * @param result whatever the tool returned.
     * @return the task, or null when this is an ordinary answer
     */
    private static TaskDirectory.Task asTask(String toolName, Map<String, String> arguments, String result)
    {
        // Recognised by a member producers stamp, not by looking for words in the text. The old
        // pre-check asked whether the answer was shorter than four thousand characters and
        // mentioned "Pending" and "runKey" - two guesses that fail in opposite directions. An
        // envelope that grew past the limit stopped becoming a task, silently, for having got
        // longer; an ordinary answer quoting those words was parsed as one. The mark is written by
        // nothing else, so it rejects everything else without parsing and rejects no envelope at
        // all, however long.
        if (!ru.aiedt.mcp.server.support.PendingEnvelope.isCandidate(result))
        {
            return null;
        }
        JsonElement tree;
        try
        {
            tree = JsonParser.parseString(result);
        }
        catch (JsonParseException malformed)
        {
            return null;
        }
        if (!tree.isJsonObject())
        {
            return null;
        }
        JsonObject body = tree.getAsJsonObject();
        JsonElement status = body.get("status"); //$NON-NLS-1$
        JsonElement runKey = body.get("runKey"); //$NON-NLS-1$
        if (status == null || !status.isJsonPrimitive() || !"Pending".equals(status.getAsString()) //$NON-NLS-1$
            || runKey == null || !runKey.isJsonPrimitive() || runKey.getAsString().isEmpty())
        {
            return null;
        }
        if (PendingWorkRegistry.domainOf(runKey.getAsString()) == null)
        {
            // A pending answer whose key no domain holds. It happens: the YAxUnit runner keeps its
            // own launches in a map of its own and issues keys that mean something only to it. A
            // task over such a key could never be answered - the first poll would have to report
            // that the run had vanished - so the honest thing is to leave the answer alone and let
            // the caller redeem the key the way that tool expects. Checked by asking rather than by
            // listing which tools are which, so a tool added later cannot quietly become a lie.
            return null;
        }
        JsonElement operation = body.get("operation"); //$NON-NLS-1$
        String operationName = operation != null && operation.isJsonPrimitive()
            ? operation.getAsString() : toolName;
        return TaskDirectory.getInstance()
            .open(runKey.getAsString(), operationName, toolName, arguments);
    }

    /**
     * Turns a request this server cannot serve into the answer the specification requires.
     * <p>
     * Two refusals, deliberately kept apart. A version this server does not serve is answered with
     * the versions it DOES serve, so the client can retry on one of them instead of giving up. A
     * modern request missing a required metadata field is invalid params - a different problem with
     * a different fix, and telling the caller the version was wrong would send it to change the one
     * thing that was right.
     * </p>
     *
     * @param requestId the id to echo.
     * @param era what the request turned out to be.
     * @return the refusal document, or null when the request is servable.
     */
    private static String refuseUnservableRequest(Object requestId, ProtocolEra era)
    {
        if (era.getKind() == ProtocolEra.Kind.UNSUPPORTED)
        {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("supported", new ArrayList<>(McpServerMeta.SUPPORTED_PROTOCOL_VERSIONS)); //$NON-NLS-1$
            data.put("requested", era.getRequestedVersion()); //$NON-NLS-1$
            return GsonHolder.toJson(JsonRpcResponse.error(requestId,
                McpServerMeta.ERROR_UNSUPPORTED_PROTOCOL_VERSION,
                "Unsupported protocol version", data)); //$NON-NLS-1$
        }
        if (era.getKind() == ProtocolEra.Kind.MALFORMED)
        {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("missing", era.getMissing()); //$NON-NLS-1$
            return GsonHolder.toJson(JsonRpcResponse.error(requestId,
                McpServerMeta.ERROR_INVALID_PARAMS,
                "A request declaring a protocol version must also carry " //$NON-NLS-1$
                    + String.join(", ", era.getMissing()) + " in params._meta", //$NON-NLS-1$ //$NON-NLS-2$
                data));
        }
        return null;
    }

    /**
     * Names the documents this server can hand over.
     * <p>
     * Two families today. The first is the write-up for each EDT validation check: documents with
     * stable names, read the same way every time and useful to a client that wants to show one to a
     * person. The list is built from the same place {@code get_check_description} reads, so nothing
     * can be listed here that cannot then be fetched. The second is the single route document an
     * agent reads before choosing a tool; it is assembled at read time, so it belongs in the list
     * as one stable address rather than as a page per route.
     * </p>
     *
     * @return the listing, in the shape the specification asks for
     */
    private static Map<String, Object> buildResourcesList()
    {
        List<Map<String, Object>> resources = new ArrayList<>();
        Map<String, Object> guidance = new LinkedHashMap<>();
        guidance.put("uri", McpServerMeta.RESOURCE_GUIDANCE); //$NON-NLS-1$
        guidance.put("name", "agent-guidance"); //$NON-NLS-1$ //$NON-NLS-2$
        guidance.put("description", //$NON-NLS-1$
            "Routes of this AI-EDT build: tasks, entry points, conditions and availability"); //$NON-NLS-1$
        guidance.put("mimeType", "text/markdown"); //$NON-NLS-1$ //$NON-NLS-2$
        resources.add(guidance);
        for (String checkId : CheckDocReader.listDocumentedChecks())
        {
            Map<String, Object> resource = new LinkedHashMap<>();
            resource.put("uri", McpServerMeta.RESOURCE_CHECKS + checkId); //$NON-NLS-1$
            resource.put("name", checkId); //$NON-NLS-1$
            resource.put("description", //$NON-NLS-1$
                "What the EDT check " + checkId + " flags, and how to satisfy it"); //$NON-NLS-1$ //$NON-NLS-2$
            resource.put("mimeType", "text/markdown"); //$NON-NLS-1$ //$NON-NLS-2$
            resources.add(resource);
        }
        Map<String, Object> result = new CacheableResourceResult();
        result.put("resources", resources); //$NON-NLS-1$
        return result;
    }

    /**
     * Hands over one document, named by uri.
     *
     * @param request the read request.
     * @param requestId the id to answer under.
     * @param era which revision this request speaks.
     * @return the response document
     */
    private static String readResource(JsonRpcRequest request, Object requestId, ProtocolEra era)
    {
        Object rawParams = request.getParams();
        String uri = null;
        if (rawParams instanceof Map)
        {
            Object named = ((Map<?, ?>)rawParams).get("uri"); //$NON-NLS-1$
            uri = named == null ? null : String.valueOf(named);
        }
        if (uri == null || uri.isEmpty())
        {
            return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS, "uri is required"); //$NON-NLS-1$
        }
        if (McpServerMeta.RESOURCE_GUIDANCE.equals(uri))
        {
            // Built here rather than cached: availability is a photograph of the registry and the
            // preset at this instant, and a cached one would teach yesterday's gates.
            Map<String, Object> content = new LinkedHashMap<>();
            content.put("uri", uri); //$NON-NLS-1$
            content.put("mimeType", "text/markdown"); //$NON-NLS-1$ //$NON-NLS-2$
            content.put("text", AgentGuidance.document()); //$NON-NLS-1$
            Map<String, Object> result = new CacheableResourceResult();
            result.put("contents", Collections.singletonList(content)); //$NON-NLS-1$
            return answer(requestId, result, era);
        }
        if (!uri.startsWith(McpServerMeta.RESOURCE_CHECKS))
        {
            // Named rather than answered with an empty document: a client that mistyped a uri and
            // got back nothing would read it as a check with no write-up. Both families are named,
            // including when the uri is a deeper path under one of them.
            return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                "No resource is served under " + uri + ". This server serves " //$NON-NLS-1$ //$NON-NLS-2$
                    + McpServerMeta.RESOURCE_CHECKS + "<check id> and " //$NON-NLS-1$
                    + McpServerMeta.RESOURCE_GUIDANCE + "."); //$NON-NLS-1$
        }
        String checkId = uri.substring(McpServerMeta.RESOURCE_CHECKS.length());
        if (!CheckDocReader.hasCheckDocumentation(checkId))
        {
            return failure(requestId, McpServerMeta.ERROR_INVALID_PARAMS,
                "No write-up is packaged for check " + checkId); //$NON-NLS-1$
        }
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("uri", uri); //$NON-NLS-1$
        content.put("mimeType", "text/markdown"); //$NON-NLS-1$ //$NON-NLS-2$
        content.put("text", CheckDocReader.getCheckDescription(checkId)); //$NON-NLS-1$
        Map<String, Object> result = new CacheableResourceResult();
        result.put("contents", Collections.singletonList(content)); //$NON-NLS-1$
        return answer(requestId, result, era);
    }

    /**
     * Builds what {@code server/discover} answers.
     *
     * @return the discovery result
     */
    private static DiscoverResult buildDiscoverResult()
    {
        return new DiscoverResult(new ArrayList<>(McpServerMeta.SUPPORTED_PROTOCOL_VERSIONS),
            AgentGuidance.BRIEF,
            DISCOVER_TTL_MS, CACHE_SCOPE_PRIVATE);
    }

    /**
     * Answers the handshake.
     * <p>
     * A revision the client asks for is granted when this server actually implements it, and
     * otherwise answered with the one it does implement - which is the client's cue to decide
     * whether it can still talk to us. Being shaped like a date is not enough: agreeing to
     * anything that looked like one meant a client asking for a revision nobody has ever
     * published was told we implement it.
     * </p>
     *
     * @param request the initialize request
     * @return the handshake result
     */
    private static InitializeResult buildInitializeResult(JsonRpcRequest request)
    {
        String requested = request.getStringParam(PARAM_PROTOCOL_VERSION);
        String revision = requested != null && MCP_REVISION.matcher(requested).matches()
            && McpServerMeta.HANDSHAKE_PROTOCOL_VERSIONS.contains(requested) ? requested
                : McpServerMeta.PROTOCOL_VERSION;

        return new InitializeResult(revision, McpServerMeta.SERVER_NAME, McpServerMeta.PLUGIN_VERSION,
            McpServerMeta.AUTHOR, InstanceRegistry.selfTitle(), AgentGuidance.BRIEF);
    }

    /**
     * Builds the catalogue of tools a client may call.
     * <p>
     * Disabled tools are left out entirely rather than advertised and then refused. Each schema is
     * parsed into a tree: handed over as a string, it would be a string on the wire too, and clients
     * reject such a tool. A tool whose schema does not parse takes the whole catalogue down with it,
     * which is the loudest and therefore the right way for that bug to surface.
     * </p>
     *
     * @return the catalogue
     */
    private ToolsListResult buildToolsList()
    {
        ToolsListResult catalogue = new ToolsListResult();
        // Sorted by name, because the registry hands them over in the order of a hash map. The
        // catalogue is the same catalogue either way, but a client caching it - or a model whose
        // prompt cache holds it - only benefits when the bytes come out the same each time. The
        // ordering is a property of the wire, so it is imposed here rather than in the registry.
        List<IMcpTool> listed = new ArrayList<>(toolRegistry.getEnabledTools());
        listed.sort(Comparator.comparing(IMcpTool::getName));
        for (IMcpTool tool : listed)
        {
            JsonElement schema = JsonParser.parseString(tool.getInputSchema());
            catalogue.addTool(tool.getName(), tool.getDescription(), schema,
                ToolAnnotations.of(tool, toolRegistry));
        }
        return catalogue;
    }

    /**
     * Runs a tool and shapes its answer.
     *
     * @param request the tools/call request
     * @param requestId the id to echo
     * @param era which revision the caller speaks, so the answer is shaped for it
     * @return the response document
     */
    private String callTool(JsonRpcRequest request, Object requestId, ProtocolEra era)
    {
        String toolName = request.getToolName();
        IMcpTool tool = toolName != null ? toolRegistry.getTool(toolName) : null;
        if (tool == null)
        {
            return failure(requestId, McpServerMeta.ERROR_METHOD_NOT_FOUND, "Tool not found: " + toolName); //$NON-NLS-1$
        }
        if (!toolRegistry.isToolEnabled(toolName))
        {
            // A tool result marked isError, not a JSON-RPC error: the agent reads the instructions in
            // the text and asks the human to act on them, and it does not take a call that did not
            // run for one that succeeded. A facade's closed write door answers the same way.
            return answer(requestId, ToolCallResult.text(disabledToolMessage(toolName)).asFailure(), era);
        }

        Map<String, String> arguments = ToolRoad.flattenArguments(request.getArguments());
        Activator.logInfo("MCP tool call: " + toolName); //$NON-NLS-1$

        // Read the call's names against what this tool accepts BEFORE anything runs. A name the
        // tool does not declare - its schema's, or, for a facade, the named operation's - is either
        // refused here, when the tool can change something, or reported in the answer of a tool
        // that only reads. The vocabulary behind that question lives in one place,
        // support/ArgumentVocabulary; which of the two answers applies is the catalogue's own
        // answer to "does this tool write", asked the same way tools/list asks it.
        ArgumentVocabulary.Reading vocabulary = ArgumentVocabulary.read(toolName, tool, arguments);
        if (!vocabulary.unknown().isEmpty() && ToolAnnotations.writes(tool, toolRegistry))
        {
            // The refusal is the call's answer, not the server failing: shaped by the same shaper
            // as any other result of this tool, so it is isError with the sentence as its text,
            // whatever shape the tool produces. Nothing ran, so there is no history record either.
            return answer(requestId,
                shapeResult(tool, arguments, ToolResult.error(vocabulary.refusal()).toJson(), null,
                    isPlainTextMode()),
                era);
        }

        String result;
        try
        {
            result = execute(tool, arguments);
        }
        catch (UiSync.UiBusyException busy)
        {
            // A read tool timed out waiting on a wedged UI thread. Surface it once, here, as
            // a tagged retryable result - matching the tools that catch this locally - so a
            // propagating UiBusyException reads as "UI busy, retry" rather than a bare internal
            // error. Tools that already tag it locally never reach this.
            result = ToolResult.error(busy.getMessage()).put("tag", busy.tag()).toJson(); //$NON-NLS-1$
        }
        catch (ArgumentValueRefusedException refused)
        {
            // The caller supplied a numeric or boolean argument with a value its type cannot take,
            // and the shared extractor (or the schema-driven check before background dispatch)
            // stopped the tool at its own argument reading - before it did anything. That refusal
            // is the call's answer, not the server failing: a JSON error document, which
            // shapeResult marks isError, carrying the argument, the value as supplied and the form
            // the argument accepts. This is the one place the typed exception becomes an answer;
            // no tool copies the conversion.
            result = ToolResult.error(refused.getMessage()).toJson();
        }
        if (era.declaresExtension(McpServerMeta.EXTENSION_TASKS))
        {
            // Only for a caller that said it understands one. Everybody else keeps the runKey
            // answer they have always had - which still works, and is still the only thing an
            // older client could do anything with.
            TaskDirectory.Task task = asTask(toolName, arguments, result);
            if (task != null)
            {
                // The ignored-name notice is not repeated in a task answer: that caller reads a task
                // record rather than a tool result, and the notice rides in what it polls for.
                return answer(requestId, TaskResult.handle(task), era);
            }
        }
        // Cap an oversized response centrally, before the redact / parse / frame steps below
        // copy it several times over. Images are exempt: a truncated base64 blob is a broken
        // image, not a smaller one. The cap bounds the wire and that downstream amplification;
        // it does not stop a tool from having built the giant string in the first place (that
        // is a per-tool concern via ToolCallScope.responseByteLimit, a follow-up).
        int responseLimit = effectiveResponseLimit();
        if (responseLimit > 0 && tool.getResponseType() != IMcpTool.ResponseType.IMAGE
            && ResponseCap.exceeds(result, responseLimit))
        {
            long originalBytes = ResponseCap.byteLength(result);
            // Reassigning result to the bounded head drops the giant original for collection,
            // and forces a plain-TEXT answer that bypasses the JSON parse / base64 shaping a
            // truncated payload would fail.
            result = ResponseCap.truncateUtf8(result, responseLimit);
            if (piiRedactEnabled())
            {
                result = ru.aiedt.mcp.server.support.SensitiveTextMasker.redact(result);
            }
            OperatorSignal capSignal = consumeUserSignal();
            String notice = "\n\n[" + ErrorTags.TRUNCATED.wire() //$NON-NLS-1$
                + "=true: the response was " + originalBytes //$NON-NLS-1$
                + " bytes; its payload was truncated to " + responseLimit //$NON-NLS-1$
                + " bytes before this notice. Narrow the request (add filters, or an offset/limit) " //$NON-NLS-1$
                + "or call a more specific tool.]"; //$NON-NLS-1$
            return answer(requestId,
                withIgnoredArguments(
                    ToolCallResult.text(withPlainSignal(result + notice, capSignal)), vocabulary),
                era);
        }
        if (piiRedactEnabled() && tool.getResponseType() != IMcpTool.ResponseType.IMAGE)
        {
            // Redact PII from the tool's OWN output (text / JSON / markdown) BEFORE it is
            // wrapped in the response - NOT from the JSON-RPC envelope and NOT from image
            // blobs. redactJson over the whole response would corrupt a matching envelope id
            // and any PII-looking run inside base64.
            result = ru.aiedt.mcp.server.support.SensitiveTextMasker.redact(result);
        }
        OperatorSignal signal = consumeUserSignal();
        boolean plainTextMode = isPlainTextMode();

        return answer(requestId,
            withIgnoredArguments(shapeResult(tool, arguments, result, signal, plainTextMode),
                vocabulary),
            era);
    }

    /**
     * Puts what a reading tool did not accept in front of its answer.
     * <p>
     * The notice goes first, as its own content block, because every shape is otherwise unsafe to
     * touch: a markdown answer may open with front matter, a JSON one is a tree, and an image is
     * base64 - prefixing the text of any of them would corrupt it, while a client that renders
     * content shows the blocks in order, so the first block is the first line. A structured answer
     * also carries the names as a member beside the payload, because a client that reads only
     * {@code structuredContent} would otherwise never learn what was dropped - the same reason the
     * operator signal is folded in there.
     * </p>
     *
     * @param shaped the tool's answer, already shaped
     * @param reading what the call's names were worth against the tool
     * @return the same answer, preceded by the notice when there is one
     */
    private static ToolCallResult withIgnoredArguments(ToolCallResult shaped,
        ArgumentVocabulary.Reading reading)
    {
        if (shaped == null || reading == null || reading.unknown().isEmpty())
        {
            return shaped;
        }
        shaped.getContent().add(0, ToolCallResult.ContentItem.text(reading.notice()));
        Object payload = shaped.getStructuredContent();
        if (payload instanceof JsonObject)
        {
            JsonArray names = new JsonArray();
            for (String name : reading.unknown())
            {
                names.add(name);
            }
            ((JsonObject)payload).add(MEMBER_IGNORED_ARGUMENTS, names);
        }
        return shaped;
    }

    /** Whether 152-FZ PII masking is enabled in the preferences (default off). */
    private static boolean piiRedactEnabled()
    {
        return preferences() != null
            ? preferences().getBoolean(ru.aiedt.mcp.server.settings.PrefKeys.PREF_PII_REDACT_ENABLED)
            : PrefKeys.DEFAULT_PII_REDACT_ENABLED;
    }

    /**
     * The effective response byte cap for this call: a per-call scope override when one was set,
     * otherwise the preference, clamped to the hard ceiling. {@code 0} means capping is off.
     */
    private static int effectiveResponseLimit()
    {
        ToolCallScope scope = ToolCallScope.current();
        long raw;
        if (scope != null && scope.responseByteLimit() != ToolCallScope.UNSET)
        {
            raw = scope.responseByteLimit();
        }
        else
        {
            raw = preferences() != null ? preferences().getInt(PrefKeys.PREF_MAX_RESPONSE_BYTES)
                : PrefKeys.DEFAULT_MAX_RESPONSE_BYTES;
        }
        return ResponseCap.applyCeiling(raw);
    }

    /**
     * The preference store of the running plugin, or <code>null</code> outside a running
     * workbench - the case the defaults above are for, the way {@link #isPlainTextMode()} reads
     * its own.
     *
     * @return the store, or <code>null</code>
     */
    private static IPreferenceStore preferences()
    {
        Activator activator = Activator.getDefault();
        return activator == null ? null : activator.getPreferenceStore();
    }

    /**
     * Executes a tool, announcing it to the status bar for as long as it runs.
     *
     * @param tool the tool to run
     * @param arguments the flattened arguments
     * @return whatever the tool produced
     */
    private static String execute(IMcpTool tool, Map<String, String> arguments)
    {
        // Marked on the CALL, not on the server: a field on the server is one slot, and the next
        // call to finish would clear it while this one is still running - the indicator would then
        // read idle over work in progress.
        ToolCallScope running = ToolCallScope.current();
        RunningToolCall marked = running != null ? running.runningCall() : null;
        if (marked != null)
        {
            marked.markRunning(tool.getName());
        }
        long start = System.currentTimeMillis();
        String result = null;
        boolean success = true;
        String error = null;
        try
        {
            result = runToolBody(tool, arguments);
            return result;
        }
        catch (RuntimeException re)
        {
            // Record the failure for the history buffer, then propagate unchanged.
            success = false;
            error = re.getMessage();
            throw re;
        }
        finally
        {
            if (marked != null)
            {
                marked.markRunning(null);
            }
            HistorySettings history = HistorySettings.current();
            if (history.isEnabled())
            {
                String resultSummary = success ? result
                    : "exception: " + (error != null ? error : "RuntimeException"); //$NON-NLS-1$ //$NON-NLS-2$
                // A tool that returned {success:false} is a logical failure for the stats, even
                // though it did not throw (tools report failure via the result, not an exception).
                boolean logicalSuccess = success && !FailureShape.looksFailed(result);
                McpHistory.ArgsSummary args = McpHistory.summarizeArguments(arguments, history.argChars());
                // Masking and shortening are two different things done in one place, and the store
                // needs the first without the second: a credential must never reach the disk, while
                // a long ordinary argument is exactly what the reader opened the window for.
                McpHistory.ArgsSummary whole = McpHistory.summarizeArguments(arguments, Integer.MAX_VALUE);
                McpHistory.Completion completion = new McpHistory.Completion(tool.getName(), args.text,
                    args.cut, resultSummary, System.currentTimeMillis() - start, logicalSuccess,
                    whole.text, tool.getResponseType() == IMcpTool.ResponseType.IMAGE
                        && !FailureShape.looksFailed(result) && !result.trim().startsWith("{")); //$NON-NLS-1$
                // The record is left by the call, once it is also known who answered the agent -
                // the tool or an operator signal - and whether the answer got through. A tool run
                // with no connection behind it (a test) is recorded here, as unobserved.
                ToolCallScope scope = ToolCallScope.current();
                RunningToolCall call = scope == null ? null : scope.runningCall();
                if (call != null)
                {
                    call.toolFinished(completion);
                }
                else
                {
                    McpHistory.record(completion, McpHistory.Answer.unobserved());
                }
            }
        }
    }

    /**
     * Runs the tool body through the road every call takes: idempotency for an allowlisted
     * mutator, the generic soft-timeout {@code Pending} flow for an allowlisted slow read
     * (see {@link GenericPending}), the tool itself for everything else.
     * <p>
     * The call's heavy-permit ticket travels on the call scope, and the road spends it there: a
     * synchronous answer releases it, a {@code Pending} answer hands it to the registry entry and
     * the permit returns when the background work finishes. See {@link ToolRoad#runBody}.
     *
     * @param tool the resolved tool
     * @param arguments the flattened arguments
     * @return the finished result, or a {@code Pending} JSON with a runKey
     */
    private static String runToolBody(IMcpTool tool, Map<String, String> arguments)
    {
        ToolCallScope scope = ToolCallScope.current();
        return ToolRoad.runBody(tool, arguments, scope == null ? null : scope.ticket());
    }

    /**
     * Marks an answer as a reported failure, leaving it alone otherwise.
     *
     * @param result the answer.
     * @param failed whether the tool reported a failure.
     * @return the same answer.
     */
    private static ToolCallResult mark(ToolCallResult result, boolean failed)
    {
        return failed && result != null ? result.asFailure() : result;
    }

    /**
     * Shapes a tool's answer according to the kind of content it produces.
     *
     * @param tool the tool that ran
     * @param arguments the arguments it ran with, needed to name the resource it produced
     * @param rawResult what it produced
     * @param signal a user signal picked up while it ran, or <code>null</code>
     * @param plainTextMode whether rich shapes must degrade to text
     * @return the tools/call result
     */
    static ToolCallResult shapeResult(IMcpTool tool, Map<String, String> arguments,
        String rawResult, OperatorSignal signal, boolean plainTextMode)
    {
        String result = rawResult != null ? rawResult : EMPTY;
        // Asked once, for every shape. The same reading that has always decided whether a call
        // counted as a failure in the history now also reaches the client, which is where it was
        // needed all along: a tool that refuses reports it in its own body, and a client with only
        // the prose to go by cannot tell a refusal from a result.
        boolean failed = FailureShape.looksFailed(result);

        switch (tool.getResponseType())
        {
        case IMAGE:
            return mark(shapeImage(tool, arguments, result), failed);
        case JSON:
            return mark(shapeStructured(result, signal, plainTextMode), failed);
        case MARKDOWN:
        {
            // The signal rides in the markdown itself, so plain-text mode carries it along.
            String annotated = withMarkdownSignal(result, signal);
            if (failed)
            {
                // A failure answer is a message assembled around a platform or model error, and
                // that message is data. Containing the whole refusal keeps a line of it from
                // opening a heading, a fence or a quote; its leading Error: shape is untouched.
                annotated = MarkdownContainment.data(annotated);
            }
            // A refusal goes as text, never as a resource on its own. A client handed isError with
            // no text block in the content array has nothing to render and says so in its own
            // words, while the message sits unread inside the resource. Measured 2026-08-28: a
            // write_module_source refusal reached Claude Code as the words "Unknown error" with the
            // real sentence - which named the argument and the shape it wanted - never shown. It is
            // why three modes of that tool looked like they threw on a large module: they were
            // refusing, and the refusal was invisible.
            return mark(failed || plainTextMode ? ToolCallResult.text(annotated)
                : ToolCallResult.resource(embeddedUri(tool, arguments), MIME_MARKDOWN, annotated),
                failed);
        }
        case TEXT:
        default:
            return mark(ToolCallResult.text(withPlainSignal(result, signal)), failed);
        }
    }

    /**
     * Shapes the answer of an image tool.
     * <p>
     * An image tool does not always return an image: asked to save the screenshot to disk it returns
     * a confirmation instead, and when it fails it returns an error - both JSON objects. Those are
     * routed to the structured shape, because a client that base64-decoded them would render a broken
     * image. The test is safe: the base64 alphabet has no opening brace, so a real image can never
     * look like a JSON object.
     * </p>
     * <p>
     * Neither plain-text mode nor a user signal applies here: a megabyte of base64 delivered as text
     * would swamp the client, and a signal has nowhere to go inside a binary payload.
     * </p>
     *
     * @param tool the tool that ran
     * @param arguments the arguments it ran with
     * @param result what it produced: base64, or a JSON object
     * @return the tools/call result
     */
    private static ToolCallResult shapeImage(IMcpTool tool, Map<String, String> arguments,
        String result)
    {
        JsonObject payload = asJsonObject(result);
        if (payload != null)
        {
            return ToolCallResult.json(payload, PayloadSummary.of(payload));
        }
        return ToolCallResult.resourceBlob(embeddedUri(tool, arguments), MIME_PNG, result);
    }

    /**
     * Shapes a JSON answer as structured content.
     * <p>
     * The payload is parsed rather than passed on as text, so the client receives a real tree. A tool
     * that declares JSON and produces something that is not JSON fails the call - it is a bug in the
     * tool, and hiding it would only move the confusion downstream.
     * </p>
     *
     * @param result the JSON document the tool produced
     * @param signal a user signal to fold in, or <code>null</code>
     * @param plainTextMode whether the structure must be delivered as text
     * @return the tools/call result
     */
    private static ToolCallResult shapeStructured(String result, OperatorSignal signal,
        boolean plainTextMode)
    {
        JsonElement payload = JsonParser.parseString(result);
        if (signal != null)
        {
            attachSignal(payload, signal);
        }
        // Plain-text mode hands the client text instead of a tree, but the text is still the JSON
        // document: the signal was folded into the payload, so what the client reads still parses.
        return plainTextMode ? ToolCallResult.text(GsonHolder.toJson(payload))
            : ToolCallResult.json(payload, PayloadSummary.of(payload));
    }

    /**
     * Folds a user signal into a structured payload, if there is an object to fold it into.
     * <p>
     * An array or a primitive is passed through untouched, and a signal never fails a call that has
     * already succeeded.
     * </p>
     *
     * @param payload the parsed tool payload
     * @param signal the signal to attach
     */
    private static void attachSignal(JsonElement payload, OperatorSignal signal)
    {
        try
        {
            if (payload == null || !payload.isJsonObject())
            {
                return;
            }
            JsonObject member = new JsonObject();
            member.addProperty(MEMBER_TYPE, signal.getType() != null ? signal.getType().name() : null);
            member.addProperty(MEMBER_MESSAGE, signal.getMessage());
            payload.getAsJsonObject().add(MEMBER_USER_SIGNAL, member);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Could not attach the user signal to a tool result", e); //$NON-NLS-1$
        }
    }

    /**
     * Appends a pending user signal to a text answer.
     *
     * @param text the tool's text
     * @param signal the signal, or <code>null</code>
     * @return the text, with the signal spelled out at the end when there is one
     */
    private static String withPlainSignal(String text, OperatorSignal signal)
    {
        if (signal == null)
        {
            return text;
        }
        return text + "\n\n---\n" + SIGNAL_TOKEN + ": " + signalMessage(signal); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Appends a pending user signal to a markdown answer.
     *
     * @param markdown the tool's markdown
     * @param signal the signal, or <code>null</code>
     * @return the markdown, with the signal spelled out at the end when there is one
     */
    private static String withMarkdownSignal(String markdown, OperatorSignal signal)
    {
        if (signal == null)
        {
            return markdown;
        }
        return markdown + "\n\n---\n**" + SIGNAL_TOKEN + ":** " //$NON-NLS-1$ //$NON-NLS-2$
            + MarkdownContainment.data(signalMessage(signal));
    }

    /**
     * Renders a signal for a human reader.
     *
     * @param signal the signal
     * @return its message, falling back to the kind of signal it is when it carries no message
     */
    private static String signalMessage(OperatorSignal signal)
    {
        String message = signal.getMessage();
        if (message != null && !message.isEmpty())
        {
            return message;
        }
        return signal.getType() != null ? signal.getType().name() : EMPTY;
    }

    /**
     * Names the resource a tool produced.
     *
     * @param tool the tool that ran
     * @param arguments the arguments it ran with; tools derive a meaningful name from them
     * @return the resource URI
     */
    private static String embeddedUri(IMcpTool tool, Map<String, String> arguments)
    {
        return EMBEDDED_URI_PREFIX + tool.getResultFileName(arguments);
    }

    /**
     * Reads a string as a JSON object, if that is what it is.
     *
     * @param value the string to inspect; may be <code>null</code>
     * @return the object, or <code>null</code> when the string is anything else
     */
    private static JsonObject asJsonObject(String value)
    {
        if (value == null)
        {
            return null;
        }
        String candidate = value.trim();
        if (candidate.isEmpty() || candidate.charAt(0) != '{')
        {
            // Cheap gate, and the reason a megabyte of base64 never reaches the parser.
            return null;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(candidate);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        }
        catch (JsonParseException e)
        {
            return null;
        }
    }

    /**
     * Tells the agent that the tool it asked for exists but has been switched off, and what to do
     * about it.
     *
     * @param toolName the tool that was called
     * @return the message to hand back
     */
    private static String disabledToolMessage(String toolName)
    {
        return ToolGate.disabledMessage(toolName);
    }

    /**
     * Reads the plain-text preference, which collapses rich answers into a single text block for
     * clients that render nothing else.
     *
     * @return <code>true</code> when the mode is on; the default when there is no preference store to
     *         ask, which is the case outside a running workbench
     */
    private static boolean isPlainTextMode()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_PLAIN_TEXT_MODE;
        }
        IPreferenceStore preferences = activator.getPreferenceStore();
        if (preferences == null)
        {
            return PrefKeys.DEFAULT_PLAIN_TEXT_MODE;
        }
        return preferences.getBoolean(PrefKeys.PREF_PLAIN_TEXT_MODE);
    }

    /**
     * Takes the signal the user raised while a tool was running, if any. Reading it clears it, so ask
     * once per call.
     *
     * @return the signal, or <code>null</code>
     */
    private static OperatorSignal consumeUserSignal()
    {
        McpHttpEndpoint server = getServer();
        return server != null ? server.consumeUserSignal() : null;
    }

    /**
     * Returns the running server.
     *
     * @return the server, or <code>null</code> when the plugin is not up
     */
    private static McpHttpEndpoint getServer()
    {
        Activator activator = Activator.getDefault();
        return activator != null ? activator.getMcpServer() : null;
    }

    /**
     * Renders a successful response.
     *
     * @param requestId the id to echo
     * @param result the payload
     * @param era which revision the caller speaks
     * @return the response document
     */
    private static String answer(Object requestId, Object result, ProtocolEra era)
    {
        Object body = era.isModern() ? asModernResult(result) : result;
        return GsonHolder.toJson(JsonRpcResponse.success(requestId, body));
    }

    /**
     * Adds what the current revision requires of every result, and only for callers of it.
     * <p>
     * A result gains {@code resultType} and the server's identity in {@code _meta}. Callers of the
     * older revisions get the bytes they got before, unchanged - the specification tells THEM to
     * treat an absent {@code resultType} as complete, and adding fields to an answer somebody has
     * been parsing for a year is a change nobody asked for.
     * </p>
     *
     * @param result the result as its own type builds it.
     * @return the result as a tree, decorated.
     */
    private static JsonElement asModernResult(Object result)
    {
        JsonElement tree = GsonHolder.get().toJsonTree(result);
        if (!tree.isJsonObject())
        {
            return tree;
        }
        JsonObject body = tree.getAsJsonObject();
        if (!body.has(McpServerMeta.RESULT_TYPE))
        {
            body.addProperty(McpServerMeta.RESULT_TYPE, McpServerMeta.RESULT_COMPLETE);
        }
        if (result instanceof CacheableResult)
        {
            CacheableResult cacheable = (CacheableResult)result;
            body.addProperty("ttlMs", cacheable.getTtlMs()); //$NON-NLS-1$
            body.addProperty("cacheScope", cacheable.getCacheScope()); //$NON-NLS-1$
        }
        JsonObject meta = body.has(McpServerMeta.PARAM_META)
            && body.get(McpServerMeta.PARAM_META).isJsonObject()
                ? body.getAsJsonObject(McpServerMeta.PARAM_META) : new JsonObject();
        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", McpServerMeta.SERVER_NAME); //$NON-NLS-1$
        serverInfo.addProperty("version", McpServerMeta.PLUGIN_VERSION); //$NON-NLS-1$
        serverInfo.addProperty("title", //$NON-NLS-1$
            InstanceRegistry.selfTitle());
        meta.add(McpServerMeta.META_SERVER_INFO, serverInfo);
        body.add(McpServerMeta.PARAM_META, meta);
        return body;
    }

    /**
     * Renders a failed response.
     *
     * @param requestId the id to echo
     * @param code one of the {@code McpServerMeta.ERROR_*} codes
     * @param message what went wrong; may be <code>null</code>
     * @return the response document
     */
    private static String failure(Object requestId, int code, String message)
    {
        return GsonHolder.toJson(JsonRpcResponse.error(requestId, code, message));
    }

    /**
     * A resource answer that declares itself cacheable to the 2026-07-28 revision.
     * <p>
     * It is the same map the resource methods already built - extending the map rather than
     * wrapping it keeps the document, its members and their order exactly as they were. The hints
     * are methods and not fields for the reason {@link CacheableResult} is an interface: the
     * serializer writes fields, so a caller of an older revision receives the bytes it has always
     * received, and the modern response layer is what adds {@code ttlMs} and {@code cacheScope}.
     * </p>
     */
    private static final class CacheableResourceResult extends LinkedHashMap<String, Object>
        implements CacheableResult
    {
        private static final long serialVersionUID = 1L;

        @Override
        public long getTtlMs()
        {
            return RESOURCE_TTL_MS;
        }

        @Override
        public String getCacheScope()
        {
            return CACHE_SCOPE_PRIVATE;
        }
    }
}
