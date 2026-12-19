/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jface.preference.IPreferenceStore;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import ru.aiedt.mcp.server.settings.McpAuth;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.wire.GsonHolder;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.McpServerMeta;
import ru.aiedt.mcp.server.wire.McpRequestRouter;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.AttributeAdder;
import ru.aiedt.mcp.server.toolkit.ops.AiContextTool;
import ru.aiedt.mcp.server.toolkit.ops.AuditRoleRightsTool;
import ru.aiedt.mcp.server.toolkit.ops.BranchInfobaseTool;
import ru.aiedt.mcp.server.toolkit.ops.BslCodeReviewTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterAddTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterAdminFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterCreateTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterDeleteTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterRemoveTool;
import ru.aiedt.mcp.server.toolkit.ops.TagAdminFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.TagAssignTool;
import ru.aiedt.mcp.server.toolkit.ops.TagCreateTool;
import ru.aiedt.mcp.server.toolkit.ops.TagDeleteTool;
import ru.aiedt.mcp.server.toolkit.ops.TagUnassignTool;
import ru.aiedt.mcp.server.toolkit.ops.TagUpdateTool;
import ru.aiedt.mcp.server.toolkit.ops.ClusterUpdateTool;
import ru.aiedt.mcp.server.toolkit.ops.ProjectCleaner;
import ru.aiedt.mcp.server.toolkit.ops.CodeSearchTool;
import ru.aiedt.mcp.server.toolkit.ops.CodeTemplateTool;
import ru.aiedt.mcp.server.toolkit.ops.CompareConfigurationsTool;
import ru.aiedt.mcp.server.toolkit.ops.SupportRegistryTool;
import ru.aiedt.mcp.server.toolkit.ops.ThreeWayComparisonTool;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseCreator;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseRegistrar;
import ru.aiedt.mcp.server.toolkit.ops.ClientSessionStarter;
import ru.aiedt.mcp.server.toolkit.ops.LaunchConfigCreator;
import ru.aiedt.mcp.server.toolkit.ops.ProjectCreator;
import ru.aiedt.mcp.server.toolkit.ops.DbTablesReader;
import ru.aiedt.mcp.server.toolkit.ops.DcsSearchTool;
import ru.aiedt.mcp.server.toolkit.ops.DcsWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.DebugSessionStarter;
import ru.aiedt.mcp.server.toolkit.ops.DebugStateReader;
import ru.aiedt.mcp.server.toolkit.ops.FindDeadCodeTool;
import ru.aiedt.mcp.server.toolkit.ops.YaxunitDebugRunner;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseRemover;
import ru.aiedt.mcp.server.toolkit.ops.MetadataObjectDeleter;
import ru.aiedt.mcp.server.toolkit.ops.ProjectRemover;
import ru.aiedt.mcp.server.toolkit.ops.DependencyGraphTool;
import ru.aiedt.mcp.server.toolkit.ops.DetectQueryAntiPatternsTool;
import ru.aiedt.mcp.server.toolkit.ops.DiffModuleTool;
import ru.aiedt.mcp.server.toolkit.ops.EventLogTool;
import ru.aiedt.mcp.server.toolkit.ops.EditFormTool;
import ru.aiedt.mcp.server.toolkit.ops.EditMetadataTool;
import ru.aiedt.mcp.server.toolkit.ops.ExpressionEvaluator;
import ru.aiedt.mcp.server.toolkit.ops.CommonPictureExporter;
import ru.aiedt.mcp.server.toolkit.ops.ConfigurationXmlExporter;
import ru.aiedt.mcp.server.toolkit.ops.ExportExtensionTool;
import ru.aiedt.mcp.server.toolkit.ops.ExportObjectTool;
import ru.aiedt.mcp.server.toolkit.ops.ExtensionDiffTool;
import ru.aiedt.mcp.server.toolkit.ops.ExtensionLifecycleTool;
import ru.aiedt.mcp.server.toolkit.ops.ExtensionWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.ExternalDataSourceWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.ExternalObjectWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.MarkerCorrectionTool;
import ru.aiedt.mcp.server.toolkit.ops.ObjectCopier;
import ru.aiedt.mcp.server.toolkit.ops.ReferenceLocator;
import ru.aiedt.mcp.server.toolkit.ops.OutgoingStructuresReader;
import ru.aiedt.mcp.server.toolkit.ops.FindRlsViolationsTool;
import ru.aiedt.mcp.server.toolkit.ops.GenerateEventHandlersTool;
import ru.aiedt.mcp.server.toolkit.ops.GenerateHealthSnapshotTool;
import ru.aiedt.mcp.server.toolkit.ops.ApplicationsReader;
import ru.aiedt.mcp.server.toolkit.ops.RegisteredInfobasesReader;
import ru.aiedt.mcp.server.toolkit.ops.BookmarksReader;
import ru.aiedt.mcp.server.toolkit.ops.CheckDocReader;
import ru.aiedt.mcp.server.toolkit.ops.GetCommandInterfaceTool;
import ru.aiedt.mcp.server.toolkit.ops.ConfigurationInfoReader;
import ru.aiedt.mcp.server.toolkit.ops.ContentAssistReader;
import ru.aiedt.mcp.server.toolkit.ops.EdtVersionReader;
import ru.aiedt.mcp.server.toolkit.ops.FormScreenshotGrabber;
import ru.aiedt.mcp.server.toolkit.ops.GetFormStructureTool;
import ru.aiedt.mcp.server.toolkit.ops.MetadataDetailsReader;
import ru.aiedt.mcp.server.toolkit.ops.MetadataObjectsReader;
import ru.aiedt.mcp.server.toolkit.ops.CallHierarchyReader;
import ru.aiedt.mcp.server.toolkit.ops.ModuleOutlineReader;
import ru.aiedt.mcp.server.toolkit.ops.GetObjectHelpTool;
import ru.aiedt.mcp.server.toolkit.ops.TaggedObjectsReader;
import ru.aiedt.mcp.server.toolkit.ops.PlatformDocReader;
import ru.aiedt.mcp.server.toolkit.ops.ProblemSummaryReader;
import ru.aiedt.mcp.server.toolkit.ops.ProfilingResultsReader;
import ru.aiedt.mcp.server.toolkit.ops.ProjectProblemsReader;
import ru.aiedt.mcp.server.toolkit.ops.GetSubsystemsTool;
import ru.aiedt.mcp.server.toolkit.ops.SymbolInfoReader;
import ru.aiedt.mcp.server.toolkit.ops.McpHistoryReader;
import ru.aiedt.mcp.server.toolkit.ops.SelfStatusTool;
import ru.aiedt.mcp.server.toolkit.ops.SelfUpkeepTool;
import ru.aiedt.mcp.server.toolkit.ops.TagsReader;
import ru.aiedt.mcp.server.toolkit.ops.TasksReader;
import ru.aiedt.mcp.server.toolkit.ops.DebugVariablesReader;
import ru.aiedt.mcp.server.toolkit.ops.DefinitionNavigator;
import ru.aiedt.mcp.server.toolkit.ops.ImpactAnalysisTool;
import ru.aiedt.mcp.server.toolkit.ops.ConfigurationBinaryImporter;
import ru.aiedt.mcp.server.toolkit.ops.ConfigurationXmlImporter;
import ru.aiedt.mcp.server.toolkit.ops.ExternalBinaryUnpacker;
import ru.aiedt.mcp.server.toolkit.ops.InstallExtensionTool;
import ru.aiedt.mcp.server.toolkit.ops.LaunchDebuggerTool;
import ru.aiedt.mcp.server.toolkit.ops.BreakpointsLister;
import ru.aiedt.mcp.server.toolkit.ops.LaunchConfigsLister;
import ru.aiedt.mcp.server.toolkit.ops.ListExtensionsTool;
import ru.aiedt.mcp.server.toolkit.ops.ListInterceptorsTool;
import ru.aiedt.mcp.server.toolkit.ops.ModulesLister;
import ru.aiedt.mcp.server.toolkit.ops.GitTool;
import ru.aiedt.mcp.server.toolkit.ops.GitCommitTool;
import ru.aiedt.mcp.server.toolkit.ops.GitFileRestore;
import ru.aiedt.mcp.server.toolkit.ops.GitCheckoutTool;
import ru.aiedt.mcp.server.toolkit.ops.GitMergePointCreateTool;
import ru.aiedt.mcp.server.toolkit.ops.GitMergePointDeleteTool;
import ru.aiedt.mcp.server.toolkit.ops.ProjectsLister;
import ru.aiedt.mcp.server.toolkit.ops.MxlWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.NaparnikTool;
import ru.aiedt.mcp.server.toolkit.ops.ObjectSummaryTool;
import ru.aiedt.mcp.server.toolkit.ops.ProjectMetricsTool;
import ru.aiedt.mcp.server.toolkit.ops.MethodSourceReader;
import ru.aiedt.mcp.server.toolkit.ops.ModuleSourceReader;
import ru.aiedt.mcp.server.toolkit.ops.BreakpointRemover;
import ru.aiedt.mcp.server.toolkit.ops.BreakpointStateSetter;
import ru.aiedt.mcp.server.toolkit.ops.MetadataObjectRenamer;
import ru.aiedt.mcp.server.toolkit.ops.DialogAnswerer;
import ru.aiedt.mcp.server.toolkit.ops.RestartEdtTool;
import ru.aiedt.mcp.server.toolkit.ops.DebugResumer;
import ru.aiedt.mcp.server.toolkit.ops.DebugPauser;
import ru.aiedt.mcp.server.toolkit.ops.DiskResynchronizer;
import ru.aiedt.mcp.server.toolkit.ops.ObjectsRevalidator;
import ru.aiedt.mcp.server.toolkit.ops.RunToLineTool;
import ru.aiedt.mcp.server.toolkit.ops.YaxunitTestRunner;
import ru.aiedt.mcp.server.toolkit.ops.CodeTextSearcher;
import ru.aiedt.mcp.server.toolkit.ops.SemanticMetadataSearchTool;
import ru.aiedt.mcp.server.toolkit.ops.SensitiveDataScanTool;
import ru.aiedt.mcp.server.toolkit.ops.BreakpointSetter;
import ru.aiedt.mcp.server.toolkit.ops.SetExceptionBreakpointTool;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseCredentialsWriter;
import ru.aiedt.mcp.server.toolkit.ops.DebugVariableWriter;
import ru.aiedt.mcp.server.toolkit.ops.ProfilingStarter;
import ru.aiedt.mcp.server.toolkit.ops.DebugStepper;
import ru.aiedt.mcp.server.toolkit.ops.SyncControlTool;
import ru.aiedt.mcp.server.toolkit.ops.LaunchTerminator;
import ru.aiedt.mcp.server.toolkit.ops.UninstallExtensionTool;
import ru.aiedt.mcp.server.toolkit.ops.DatabaseUpdater;
import ru.aiedt.mcp.server.toolkit.ops.ValidateForExportTool;
import ru.aiedt.mcp.server.toolkit.ops.MethodRemover;
import ru.aiedt.mcp.server.toolkit.ops.ModuleQueryValidator;
import ru.aiedt.mcp.server.toolkit.ops.QueryValidator;
import ru.aiedt.mcp.server.toolkit.ops.VanessaTool;
import ru.aiedt.mcp.server.toolkit.ops.SuspendWaiter;
import ru.aiedt.mcp.server.toolkit.ops.ModuleSourceWriter;
import ru.aiedt.mcp.server.toolkit.ops.XdtoWorkshopTool;
import ru.aiedt.mcp.server.toolkit.ops.YaxunitTestsTool;
import ru.aiedt.mcp.server.toolkit.ops.DiagnosticsFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.ProjectAdminFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.InfobaseAdminFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.ConfigIoFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.InsightsFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.SecurityAuditFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.WorkspaceMarksFacadeTool;
import ru.aiedt.mcp.server.toolkit.ops.DocsLookupFacadeTool;
import ru.aiedt.mcp.server.support.HeapHeadroom;
import ru.aiedt.mcp.server.support.InstanceRegistry;
import ru.aiedt.mcp.server.support.ResponseDeadline;
import ru.aiedt.mcp.server.support.ToolCallScope;
import ru.aiedt.mcp.server.support.ToolRoad;
import ru.aiedt.mcp.server.support.WorkspacePhase;

/**
 * The HTTP endpoint agents connect to, and everything around the protocol layer that is not protocol:
 * sockets, threads, CORS, bearer authentication, SSE framing, and the machinery that lets a user
 * answer a call the agent is still waiting on.
 * <p>
 * There is one of these, created by the {@link Activator} and reachable through it. It can be started
 * and stopped repeatedly - the preference page and the status bar both do so - and starting it while
 * it runs restarts it.
 * </p>
 * <p>
 * A word on the two thread pools. Requests are served by a small fixed pool, and a request is refused
 * with a plain 503 well before that pool's queue could fill: a queue that overflows makes the JDK's
 * server reset the connection, and a client that sees a broken pipe has no idea it should come back
 * later, while a client that sees a 503 does. The open-ended event streams from {@code GET /mcp} get a
 * pool of their own, because a handful of them would otherwise sit in the request pool forever and
 * starve everything else.
 * </p>
 */
public class McpHttpEndpoint
{
    private static final String CONTEXT_MCP = "/mcp"; //$NON-NLS-1$

    private static final String CONTEXT_HEALTH = "/health"; //$NON-NLS-1$

    private static final String METHOD_GET = "GET"; //$NON-NLS-1$

    private static final String METHOD_POST = "POST"; //$NON-NLS-1$

    private static final String METHOD_DELETE = "DELETE"; //$NON-NLS-1$

    private static final String METHOD_OPTIONS = "OPTIONS"; //$NON-NLS-1$

    private static final String HEADER_ORIGIN = "Origin"; //$NON-NLS-1$

    private static final String HEADER_ACCEPT = "Accept"; //$NON-NLS-1$

    private static final String HEADER_AUTHORIZATION = "Authorization"; //$NON-NLS-1$

    private static final String HEADER_CONTENT_TYPE = "Content-Type"; //$NON-NLS-1$

    private static final String HEADER_CACHE_CONTROL = "Cache-Control"; //$NON-NLS-1$

    private static final String HEADER_CONNECTION = "Connection"; //$NON-NLS-1$

    private static final String HEADER_RETRY_AFTER = "Retry-After"; //$NON-NLS-1$

    private static final String HEADER_WWW_AUTHENTICATE = "WWW-Authenticate"; //$NON-NLS-1$

    private static final String HEADER_ALLOW_ORIGIN = "Access-Control-Allow-Origin"; //$NON-NLS-1$

    private static final String HEADER_ALLOW_METHODS = "Access-Control-Allow-Methods"; //$NON-NLS-1$

    private static final String HEADER_ALLOW_HEADERS = "Access-Control-Allow-Headers"; //$NON-NLS-1$

    /** Without this a browser cannot READ the session the handshake hands it, so it has
     * nothing to send back on the next request. */
    private static final String HEADER_EXPOSE_HEADERS = "Access-Control-Expose-Headers"; //$NON-NLS-1$

    private static final String ALLOWED_METHODS = "GET, POST, DELETE, OPTIONS"; //$NON-NLS-1$

    /** MCP-Session-Id is in here because a browser cannot send a header it is not allowed,
     * and without it every call from a web origin reports no client at all. */
    private static final String ALLOWED_HEADERS =
        "Content-Type, Accept, Authorization, MCP-Session-Id"; //$NON-NLS-1$

    private static final String MIME_JSON = "application/json"; //$NON-NLS-1$

    private static final String MIME_EVENT_STREAM = "text/event-stream"; //$NON-NLS-1$

    private static final String NO_CACHE = "no-cache"; //$NON-NLS-1$

    private static final String KEEP_ALIVE = "keep-alive"; //$NON-NLS-1$

    private static final String BEARER_REALM = "Bearer realm=\"mcp\""; //$NON-NLS-1$

    private static final String RETRY_AFTER_SECONDS = "2"; //$NON-NLS-1$

    /** The highest TCP port there is; the search may not walk past it. */
    private static final int MAX_PORT = 65535;

    /** How long a request thread waits for an operator's answer to finish writing before it lets go. */
    private static final long ANSWER_WRITE_GRACE_MS = 5000L;

    private static final int HTTP_OK = 200;

    private static final int HTTP_ACCEPTED = 202;

    private static final int HTTP_NO_CONTENT = 204;

    private static final int HTTP_UNAUTHORIZED = 401;

    private static final int HTTP_FORBIDDEN = 403;

    private static final int HTTP_METHOD_NOT_ALLOWED = 405;

    private static final int HTTP_PAYLOAD_TOO_LARGE = 413;

    private static final int HTTP_INTERNAL_ERROR = 500;

    /**
     * The most a request body may carry. Generous on purpose: a module written through
     * {@code write_module_source} is the largest thing a caller legitimately sends, and a
     * configuration's largest modules are measured in megabytes, not tens of them.
     */
    private static final long MAX_BODY_BYTES = 32L * 1024L * 1024L;

    private static final int BODY_CHUNK_BYTES = 8192;

    private static final int HTTP_UNAVAILABLE = 503;

    /** Answering with no body at all: the JDK sends the headers and nothing else. */
    private static final int NO_BODY = -1;

    /** A zero response length is how the JDK's server is told to stream without a length. */
    private static final int UNBOUNDED_BODY = 0;

    /**
     * A tool call holds its request thread for the tool's whole run (it blocks relaying the result),
     * so a handful of long tools must not consume every thread and leave {@code /health} and quick
     * tools queued behind them. The pool is sized for headroom; the genuinely expensive work is bounded
     * separately by the heavy-tool limiter, and idle threads are reclaimed (core-thread timeout).
     */
    private static final int REQUEST_POOL_SIZE = 24;

    /** At and above this a double stops holding every whole number, so an id read through
     * one may be a neighbour of the id that was sent - 9007199254740993 rounds to this
     * very value, so the boundary itself is already ambiguous. */
    private static final double MAX_EXACT_INTEGER_IN_DOUBLE = 9007199254740992d;

    /** How long a withdrawal waits for the call it named. Seconds: the two requests are
     * sent one after the other, and a call that has not arrived by then is not coming.
     */
    private static final long EARLY_WITHDRAWAL_TTL_MS = 30_000L;

    /** How many such withdrawals are kept at once, so a client cannot fill the heap. */
    private static final int MAX_EARLY_WITHDRAWALS = 256;

    /** A safety net for memory, not a queue anyone should reach: admission control bites first. */
    private static final int REQUEST_QUEUE_CAPACITY = 200;

    /** Beyond this many requests in flight, callers are turned away with a retryable 503. */
    private static final int ADMISSION_LIMIT = 50;

    private static final int SSE_POOL_SIZE = 10;

    private static final long POOL_KEEP_ALIVE_SECONDS = 60L;

    private static final int STOP_GRACE_SECONDS = 1;

    private static final long HEARTBEAT_INTERVAL_MS = 5000L;

    private static final long TOOL_POLL_INTERVAL_MS = 100L;

    private static final long MILLIS_PER_SECOND = 1000L;

    private static final int LOG_PREFIX_LIMIT = 200;

    private static final String TOOL_EXECUTOR_THREAD = "MCP-Tool-Executor"; //$NON-NLS-1$

    private static final String SSE_THREAD_PREFIX = "MCP-SSE-"; //$NON-NLS-1$

    private static final String UNKNOWN_TOOL = "unknown"; //$NON-NLS-1$

    private static final String SSE_HEARTBEAT = ": keep-alive\n\n"; //$NON-NLS-1$

    private static final String MSG_OVERLOADED = "Too many tools running, try again shortly"; //$NON-NLS-1$

    private static final String MSG_SSE_OVERLOADED = "Server overloaded"; //$NON-NLS-1$

    private static final String MSG_SHUTTING_DOWN = "The endpoint is stopping and takes no new calls"; //$NON-NLS-1$

    private static final String MSG_INVALID_ORIGIN = "Invalid Origin"; //$NON-NLS-1$

    private static final String MSG_UNAUTHORIZED = "Unauthorized: send 'Authorization: Bearer <token>'. " //$NON-NLS-1$
        + "The token is on the AI-EDT preference page of this EDT (Window > Preferences > AI-EDT); " //$NON-NLS-1$
        + "'Require bearer token' there turns the requirement off for a server that listens on " //$NON-NLS-1$
        + "localhost only."; //$NON-NLS-1$

    private static final String MSG_NO_SUCH_PATH = "AI-EDT: no such path. The MCP endpoint is POST /mcp " //$NON-NLS-1$
        + "with 'Authorization: Bearer <token>'; the token is on the AI-EDT preference page of this " //$NON-NLS-1$
        + "EDT (Window > Preferences > AI-EDT). GET /health answers without one."; //$NON-NLS-1$

    private static final String CONTEXT_ROOT = "/"; //$NON-NLS-1$

    private static final String MIME_TEXT = "text/plain; charset=utf-8"; //$NON-NLS-1$

    private static final int HTTP_NOT_FOUND = 404;

    private static final String MSG_METHOD_NOT_ALLOWED = "Method not allowed"; //$NON-NLS-1$

    private static final String MSG_INTERNAL_ERROR = "Internal server error"; //$NON-NLS-1$

    private static final String PARAM_NAME = "name"; //$NON-NLS-1$

    private static final String PARAM_PARAMS = "params"; //$NON-NLS-1$

    private static final String PARAM_ID = "id"; //$NON-NLS-1$

    /**
     * One server per bound address. Loopback binds both families (127.0.0.1 and ::1) so a client that
     * resolves "localhost" to IPv6 first does not pay a connect-timeout before falling back. All servers
     * share the same handlers and executor.
     */
    private volatile List<HttpServer> httpServers = Collections.emptyList();

    /**
     * Permits for concurrently running heavy tools. Never replaced - only its capacity is nudged to the
     * preference at each start, so permits still held by tools that outlive a restart are not stranded.
     */
    private final AdjustableSemaphore heavyPermits = new AdjustableSemaphore(PrefKeys.DEFAULT_HEAVY_TOOL_LIMIT);

    /**
     * The road every tool call takes. Built over {@link #heavyPermits} and never replaced, so the
     * permit the road admits a call under is returned to the same limiter across a restart.
     */
    private final ToolRoad toolRoad = new ToolRoad(heavyPermits);

    /** When the endpoint last opened, for the uptime reported by /health. */
    private volatile long serverStartMillis;

    private volatile McpRequestRouter protocolHandler;

    private volatile ThreadPoolExecutor requestPool;

    private volatile ThreadPoolExecutor ssePool;

    private volatile boolean running;

    private volatile int port;

    /**
     * A window held open while the fallback start of {@link #restart(int)} runs, so a test can put a
     * stop beside it and see whether the fallback holds the monitor an ordinary start and stop take.
     * Left <code>null</code> outside tests.
     */
    Runnable fallbackWindowForTest;

    private final AtomicLong requestCount = new AtomicLong();

    /** Raised by the user when no call was in flight to answer; the next tool result carries it. */
    private final AtomicReference<OperatorSignal> pendingSignal = new AtomicReference<>();

    /**
     * Every call in flight, oldest first.
     * <p>
     * A single slot held the last call to arrive, and the request pool runs 24 threads: with two
     * calls in flight the older one became unreachable - a signal meant for the call the operator
     * could see went to whichever started last - and the running-tool indicator, cleared
     * unconditionally when any call finished, read "idle" while the other was still working.
     * </p>
     */
    private final java.util.Queue<RunningToolCall> runningCalls =
        new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * Withdrawals that named no call, kept in case the call is still on its way.
     * <p>
     * The call and the withdrawal arrive on separate requests and separate threads, so
     * a client that withdraws at once can be observed in that order. Without this the
     * withdrawal is forgotten and the call runs to the end with its flag down.
     * </p>
     */
    private final java.util.Map<String, Long> withdrawnBeforeArrival =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Calls that have finished, so a withdrawal that arrives late is told apart from
     * one that arrives early. They look identical at the queue - neither names a call -
     * and treating the late one as early spends it on whatever next reuses the id.
     */
    private final java.util.Map<String, Long> callsAlreadyDone =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Held across deciding what a withdrawal means and across enrolling a call.
     * <p>
     * Without it the two interleave: the withdrawal looks for a call and finds none,
     * the call enrols and looks for a memo and finds none, and then the memo is written
     * - the stop is lost and the note is left for someone else. Nothing else is taken
     * inside it, so it cannot take part in a deadlock.
     * </p>
     */
    private final Object withdrawalLock = new Object();

    /**
     * Opens the endpoint, restarting it if it was already open.
     * <p>
     * The tools are registered before the socket is: the first request may arrive on the next
     * instruction, and it must find a full registry.
     * </p>
     *
     * @param serverPort the first TCP port to try
     * @throws IOException when every port in the span is taken, or no socket can be opened
     */
    public synchronized void start(int serverPort) throws IOException
    {
        startWithin(serverPort, portSpan());
    }

    /**
     * Opens the endpoint, trying a run of consecutive ports from the one asked for.
     * <p>
     * Everything above the loop is done here rather than left to the caller, so that a start which
     * binds nothing still leaves the catalogue full and the token adopted - which is why the
     * fallback in {@link #restart(int)} comes through this method rather than straight to
     * {@link #open(int)}.
     * </p>
     *
     * @param serverPort the first TCP port to try
     * @param span how many consecutive ports from it may be tried; one asks for that port alone,
     *        with no neighbour to move to
     * @throws IOException when every port in the span is taken, or no socket can be opened
     */
    private void startWithin(int serverPort, int span) throws IOException
    {
        if (running)
        {
            stop();
        }

        registerTools();
        // No token, no socket. The token comes from the store, or is created and saved first; a
        // token that answered requests before it was saved would be gone after the next restart.
        String noToken = McpAuth.adoptStoredToken();
        if (noToken != null)
        {
            throw new IOException("MCP server not started: " + noToken); //$NON-NLS-1$
        }
        protocolHandler = new McpRequestRouter();

        configureJdkHttpTimeouts();
        heavyPermits.setLimit(heavyToolLimit());
        // Stamp before the first listener opens, so /health never reports a stale uptime from a prior run.
        serverStartMillis = System.currentTimeMillis();

        // Consecutive ports from the configured one. Seven EDT instances on one machine has already
        // happened here, and each needed its port set by hand in preferences before it would start
        // - a step nobody remembers until a server silently is not there. A span of one restores
        // the old behaviour exactly, for anybody who has written the port into a client config.
        // Computed wide and clamped, because 65535 + 10 is not a port: InetSocketAddress rejects it
        // with an unchecked exception, which would come out of a start() that had already opened
        // listeners on the way there.
        int lastCandidate = (int)Math.min(MAX_PORT, (long)serverPort + span - 1);
        IOException lastFailure = null;
        for (int candidate = serverPort; candidate <= lastCandidate; candidate++)
        {
            try
            {
                open(candidate);
                if (candidate != serverPort)
                {
                    Activator.logInfo("MCP server took port " + candidate + " because " //$NON-NLS-1$ //$NON-NLS-2$
                        + serverPort + " was already in use" //$NON-NLS-1$
                        + (candidate > serverPort + 1 ? ", along with the ports between" : "")); //$NON-NLS-1$ //$NON-NLS-2$
                }
                return;
            }
            catch (IOException taken)
            {
                lastFailure = taken;
            }
        }
        throw new IOException(everyPortTaken(serverPort, lastCandidate - serverPort + 1), lastFailure);
    }

    /**
     * How many consecutive ports may be tried.
     *
     * @return at least one
     */
    private static int portSpan()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_PORT_SPAN;
        }
        return Math.max(1, activator.getPreferenceStore().getInt(PrefKeys.PREF_PORT_SPAN));
    }

    /**
     * Says which ports were tried and, where it can, who has them.
     * <p>
     * The bare message - "could not bind" - is where an hour goes. The instances that announced
     * themselves are on disk, so the answer usually names the neighbour holding the port rather
     * than leaving somebody to find it with a port scanner.
     * </p>
     *
     * @param firstPort the first port tried
     * @param span how many were tried
     * @return the message
     */
    static String everyPortTaken(int firstPort, int span)
    {
        StringBuilder message = new StringBuilder("MCP server could not bind any port in "); //$NON-NLS-1$
        message.append(firstPort).append('-').append(firstPort + span - 1).append('.');
        StringBuilder holders = new StringBuilder();
        for (JsonObject instance : InstanceRegistry.live())
        {
            if (!instance.has("port")) //$NON-NLS-1$
            {
                continue;
            }
            int held = instance.get("port").getAsInt(); //$NON-NLS-1$
            if (held < firstPort || held >= firstPort + span)
            {
                continue;
            }
            holders.append(holders.length() == 0 ? " Held by: " : ", ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(held).append(" - ") //$NON-NLS-1$
                .append(instance.has("title") ? instance.get("title").getAsString() : "an instance"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (holders.length() > 0)
        {
            message.append(holders).append('.');
        }
        message.append(" Widen the span or change the port in preferences."); //$NON-NLS-1$
        return message.toString();
    }

    /**
     * Opens every listener on one candidate port, or leaves nothing behind.
     *
     * @param serverPort the port to try
     * @throws IOException when no address binds on it
     */
    private void open(int serverPort) throws IOException
    {
        port = serverPort;
        List<HttpServer> servers = new ArrayList<>();
        try
        {
            requestPool = createRequestPool();
            ssePool = createSsePool();
            McpHandler mcpHandler = new McpHandler();
            HealthHandler healthHandler = new HealthHandler();
            List<InetSocketAddress> addresses = listenAddresses(serverPort);
            boolean first = true;
            for (InetSocketAddress address : addresses)
            {
                HttpServer server;
                try
                {
                    server = HttpServer.create(address, 0);
                }
                catch (IOException e)
                {
                    Activator.logInfo("MCP server could not bind " //$NON-NLS-1$
                        + address.getAddress().getHostAddress() + ": " + e.getMessage()); //$NON-NLS-1$
                    if (first)
                    {
                        // The first address is the one clients use - 127.0.0.1 for loopback, the
                        // wildcard when bound to every interface. Carrying on because a LATER
                        // family bound would declare the port taken while another process owns the
                        // address every client will actually dial: the two servers would then be
                        // one port apart, and everything would connect to the wrong one.
                        throw e;
                    }
                    // A later family that is not available (no IPv6 stack, say) is skipped: nothing
                    // reaches this server through it that cannot reach it through the first.
                    continue;
                }
                // Registered for cleanup as soon as it exists: create() has already bound the
                // socket, so a throw from any of the three calls below would otherwise leave a
                // listener nobody can close and the port taken by this process for nothing.
                servers.add(server);
                first = false;
                server.createContext(CONTEXT_MCP, mcpHandler);
                server.createContext(CONTEXT_HEALTH, healthHandler);
                // Every other path: a client that walks OAuth discovery after a 401 (a well-known
                // document, a registration endpoint) reads the answer, so it names what is here.
                server.createContext(CONTEXT_ROOT, McpHttpEndpoint::answerNoSuchPath);
                server.setExecutor(requestPool);
                server.start();
                Activator.logInfo("MCP server listening on " //$NON-NLS-1$
                    + address.getAddress().getHostAddress() + ":" + serverPort); //$NON-NLS-1$
            }
            if (servers.isEmpty())
            {
                throw new IOException("MCP server could not bind any address on port " + serverPort); //$NON-NLS-1$
            }
            // Retention is applied when the server comes up and when the store rotates, not on every
            // call: a record's age changes once a day, and reading the file to answer that on each
            // call would cost more than the sweep saves.
            int sweptOut = ru.aiedt.mcp.server.support.HistoryFullText.sweepOld(
                ru.aiedt.mcp.server.settings.HistorySettings.current());
            if (sweptOut > 0)
            {
                Activator.logInfo("history: " + sweptOut + " stored calls past their retention removed"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (RuntimeException | IOException e)
        {
            // Do not leak a half-open endpoint: stop whatever already bound and drop the pools before
            // letting the failure out, so a retry starts from a clean slate rather than hitting a
            // "port in use" from an orphaned listener.
            for (HttpServer started : servers)
            {
                started.stop(0);
            }
            requestPool = shutdown(requestPool);
            ssePool = shutdown(ssePool);
            throw e;
        }
        httpServers = servers;
        running = true;
        // Announced only once a listener is actually up: a record naming a port nothing answers
        // on is worse than no record, because it reads as a server that is refusing. It also has to
        // name the port actually taken rather than the one asked for, which is the whole point of
        // the registry once the port can move.
        InstanceRegistry.announce(serverPort);
    }

    /**
     * Builds the {@code /health} body: the base status and EDT version, plus live server metrics so an
     * operator or a monitor can see load and the current call at a glance. All fields are additive - the
     * original {@code status} and {@code edt_version} keys are unchanged.
     *
     * @return the health JSON
     */
    private String healthJson(boolean trusted)
    {
        JsonObject payload = new JsonObject();
        payload.addProperty("status", "ok"); //$NON-NLS-1$ //$NON-NLS-2$
        payload.addProperty("edt_version", EdtVersionReader.getEdtVersion()); //$NON-NLS-1$
        payload.addProperty("phase", WorkspacePhase.current()); //$NON-NLS-1$
        if (!trusted)
        {
            return GsonHolder.toJson(payload);
        }
        payload.addProperty("ordinaryFormsRegistered", //$NON-NLS-1$
            McpToolCatalog.getInstance().getTool("ordinary_forms") != null); //$NON-NLS-1$
        long started = serverStartMillis;
        payload.addProperty("uptimeSeconds", //$NON-NLS-1$
            started == 0L ? 0L : (System.currentTimeMillis() - started) / MILLIS_PER_SECOND);
        ThreadPoolExecutor pool = requestPool;
        if (pool != null)
        {
            payload.addProperty("queueDepth", pool.getQueue().size()); //$NON-NLS-1$
            payload.addProperty("poolActive", pool.getActiveCount()); //$NON-NLS-1$
            payload.addProperty("poolSize", pool.getMaximumPoolSize()); //$NON-NLS-1$
        }
        ThreadPoolExecutor sse = ssePool;
        if (sse != null)
        {
            payload.addProperty("sseActive", sse.getActiveCount()); //$NON-NLS-1$
        }
        payload.addProperty("heavyAvailable", heavyPermits.availablePermits()); //$NON-NLS-1$
        // Reported so a monitor watching a long run can see the heap filling up, rather than learning
        // of it when the workbench dies and this endpoint stops answering.
        HeapHeadroom.Reading heap = HeapHeadroom.current();
        payload.addProperty("heapHeldMb", heap.getRetainedMegabytes()); //$NON-NLS-1$
        payload.addProperty("heapLiveMb", heap.getLiveMegabytes()); //$NON-NLS-1$
        payload.addProperty("heapCeilingMb", heap.getCeilingMegabytes()); //$NON-NLS-1$
        payload.addProperty("heapFreeMb", heap.getFreeMegabytes()); //$NON-NLS-1$
        payload.addProperty("heapPercent", heap.getPercentUsed()); //$NON-NLS-1$
        payload.addProperty("heapLivePercent", heap.getLivePercent()); //$NON-NLS-1$
        // A modal dialog stops the workbench, and from out here that is indistinguishable from a
        // hung server - the call that raised it never returns and nothing says why. Reported so a
        // monitor, or an agent that stopped getting answers, can tell a question from a hang.
        ru.aiedt.mcp.server.support.ModalDialogWatch.Reading workbench =
            ru.aiedt.mcp.server.support.ModalDialogWatch.current();
        payload.addProperty("uiResponding", workbench.isUiResponding()); //$NON-NLS-1$
        payload.addProperty("blockedByDialog", workbench.isBlocked()); //$NON-NLS-1$
        String dialogNote = workbench.describe();
        if (dialogNote != null)
        {
            payload.addProperty("workbenchNote", dialogNote); //$NON-NLS-1$
        }
        payload.addProperty("heapRefusalPercent", HeapHeadroom.refusalPercent()); //$NON-NLS-1$
        // Which EDT this is. With several running, a port number alone does not say, and an agent
        // that was handed one earlier has no way to notice it now belongs to a different workspace.
        payload.addProperty("instance", InstanceRegistry.selfTitle()); //$NON-NLS-1$
        // The open projects, for the same reason: at two stands on one machine the port answers the
        // question "which project will these calls touch", and an agent asking it never reads a
        // refusal as "the server is down" when the port simply belongs to the other instance.
        JsonArray projects = new JsonArray();
        for (String name : ru.aiedt.mcp.server.support.ProjectResolver.openProjectNames())
        {
            projects.add(name);
        }
        payload.add("projects", projects); //$NON-NLS-1$
        RunningToolCall active = getActiveToolCall();
        if (active != null)
        {
            JsonObject call = new JsonObject();
            call.addProperty("name", active.getToolName()); //$NON-NLS-1$
            call.addProperty("ageSeconds", active.getElapsedSeconds()); //$NON-NLS-1$
            payload.add("activeCall", call); //$NON-NLS-1$
        }
        return GsonHolder.toJson(payload);
    }

    /**
     * Where to listen.
     * <p>
     * Loopback unless told otherwise. The tools behind this endpoint read and write the infobase and
     * the source code, and the bearer token is one long-lived secret - so a socket open to the
     * network hands the workspace to anyone who can route to this machine and has seen the token.
     * Every local client (the MCP config of every workspace) connects to 127.0.0.1, so loopback costs
     * them nothing.
     * </p>
     * <p>
     * Turning {@link PrefKeys#PREF_BIND_ALL_INTERFACES} on opens the socket to the network; the token
     * is demanded there whatever {@link PrefKeys#PREF_AUTH_ENABLED} holds.
     * </p>
     *
     * @param serverPort the TCP port to listen on
     * @return the addresses to bind, in order; never empty
     */
    private static List<InetSocketAddress> listenAddresses(int serverPort)
    {
        if (bindsEveryInterface())
        {
            return Collections.singletonList(new InetSocketAddress(serverPort));
        }
        // Loopback only, but both families: "localhost" resolves to ::1 and 127.0.0.1, and a client
        // that tries the IPv6 one first must not wait out a connect-timeout before falling back.
        List<InetSocketAddress> addresses = new ArrayList<>(2);
        addLoopback(addresses, "127.0.0.1", serverPort); //$NON-NLS-1$
        addLoopback(addresses, "::1", serverPort); //$NON-NLS-1$
        if (addresses.isEmpty())
        {
            addresses.add(new InetSocketAddress(InetAddress.getLoopbackAddress(), serverPort));
        }
        return addresses;
    }

    /**
     * Appends a loopback address for the given literal host, skipping it if the literal cannot be
     * parsed. Whether the family actually binds is decided later by the socket, not here.
     *
     * @param into the list to append to
     * @param host a numeric loopback literal ("127.0.0.1" or "::1")
     * @param serverPort the TCP port
     */
    private static void addLoopback(List<InetSocketAddress> into, String host, int serverPort)
    {
        try
        {
            into.add(new InetSocketAddress(InetAddress.getByName(host), serverPort));
        }
        catch (UnknownHostException e)
        {
            // A numeric literal should always parse; if it somehow does not, skip this family.
        }
    }

    /**
     * Whether the operator asked for a socket open to the network.
     *
     * @return <code>true</code> to bind every interface, <code>false</code> for loopback only
     */
    private static boolean bindsEveryInterface()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_BIND_ALL_INTERFACES;
        }
        IPreferenceStore store = activator.getPreferenceStore();
        if (store == null)
        {
            return PrefKeys.DEFAULT_BIND_ALL_INTERFACES;
        }
        return store.getBoolean(PrefKeys.PREF_BIND_ALL_INTERFACES);
    }

    /**
     * How many heavy tools may run at once, from the preference.
     *
     * @return the limit, always at least 1 (an unset or non-positive preference falls back to the
     *         shipped default)
     */
    private static int heavyToolLimit()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_HEAVY_TOOL_LIMIT;
        }
        IPreferenceStore store = activator.getPreferenceStore();
        if (store == null)
        {
            return PrefKeys.DEFAULT_HEAVY_TOOL_LIMIT;
        }
        int limit = store.getInt(PrefKeys.PREF_HEAVY_TOOL_LIMIT);
        return limit > 0 ? limit : PrefKeys.DEFAULT_HEAVY_TOOL_LIMIT;
    }

    /**
     * Closes the endpoint, giving whatever is in flight a moment to finish.
     */
    public synchronized void stop()
    {
        boolean wasRunning = !httpServers.isEmpty();
        for (HttpServer server : httpServers)
        {
            server.stop(STOP_GRACE_SECONDS);
        }
        httpServers = Collections.emptyList();
        running = false;
        serverStartMillis = 0L;
        // Always drop the pools, even when no server was tracked: a start() that failed partway may
        // have created them before it threw.
        requestPool = shutdown(requestPool);
        ssePool = shutdown(ssePool);
        InstanceRegistry.withdraw();
        if (wasRunning)
        {
            Activator.logInfo("MCP server stopped"); //$NON-NLS-1$
        }
    }

    /**
     * Closes the endpoint and opens it again, possibly on a different port.
     * <p>
     * A restart is a stop and a start, and the port asked for can be held by another program, so the
     * failure would land on a server that is no longer listening at all. When the new port cannot be
     * taken, one attempt is made on the port the server was already on: the caller asked for a move,
     * not for the endpoint to go away, and it has no other port to offer. That attempt names that
     * port alone - the port span belongs to the first start, where a neighbour is a better answer
     * than no server, and not here, where taking a neighbour would leave a server that quietly is
     * not where everything reads it to be. That attempt failing too leaves the endpoint stopped, and
     * the answer names both ports.
     * </p>
     *
     * @param serverPort the TCP port to listen on
     * @throws IOException when neither the port asked for nor the one the server was on can be
     *         opened
     */
    public synchronized void restart(int serverPort) throws IOException
    {
        // Read before stopping: start() writes the field with every port it tries, so after a failure
        // it no longer names the port the server was serving on.
        int previousPort = port;
        stop();
        try
        {
            start(serverPort);
        }
        catch (IOException refused)
        {
            // Nothing to fall back to when the server was never on a port of its own, or was already
            // on the one being asked for: the attempt just refused would be made a second time.
            if (previousPort <= 0 || previousPort == serverPort)
            {
                throw refused;
            }
            try
            {
                // Exactly the port it was on, with no neighbour to fall back to: a walk from there
                // would take the next free port and come back reporting success, leaving the server
                // one port away from where the caller, its own label and every configured client
                // read it, with nothing on screen saying it had moved.
                // The whole restart holds the monitor an ordinary start and stop take (it is
                // reentrant, so the calls above take it again without waiting). A stop that arrives
                // during a restart therefore runs after it, against the listener the restart left,
                // and not in the gap between the refused start and this one.
                synchronized (this)
                {
                    if (fallbackWindowForTest != null)
                    {
                        fallbackWindowForTest.run();
                    }
                    startWithin(previousPort, 1);
                }
            }
            catch (IOException alsoRefused)
            {
                throw new IOException("MCP server could not take port " + serverPort //$NON-NLS-1$
                    + " and could not go back to " + previousPort + ": " //$NON-NLS-1$
                    + alsoRefused.getMessage(), refused);
            }
            Activator.logWarning("MCP server could not take port " + serverPort //$NON-NLS-1$
                + " and stayed on " + previousPort + ": " + refused.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Tells whether the endpoint is open.
     *
     * @return <code>true</code> when the server is listening
     */
    public boolean isRunning()
    {
        return running;
    }

    /**
     * Returns the port the server was last asked to listen on.
     *
     * @return the port
     */
    public int getPort()
    {
        return port;
    }

    /**
     * Returns the road every tool call takes, for the service the activator publishes to other
     * bundles.
     *
     * @return the road, never {@code null}; the same instance for the life of the endpoint
     */
    public ToolRoad getToolRoad()
    {
        return toolRoad;
    }

    /**
     * Returns how many requests have arrived since the plugin started.
     *
     * @return the request count
     */
    public long getRequestCount()
    {
        return requestCount.get();
    }

    /**
     * Counts one more request.
     */
    public void incrementRequestCount()
    {
        requestCount.incrementAndGet();
    }

    /**
     * The call the indicator names and a user signal acts on: the oldest one still running a tool.
     * <p>
     * Oldest rather than newest, and the same call for both, so that the button acts on the call
     * the operator can see. A call that has arrived but whose tool the router has not started yet
     * is skipped - there is nothing to show or to interrupt in it.
     * </p>
     *
     * @return the call, or <code>null</code> when no tool is running
     */
    private RunningToolCall oldestRunningCall()
    {
        for (RunningToolCall call : runningCalls)
        {
            if (call.isRunningATool() && !call.hasResponded())
            {
                return call;
            }
        }
        return null;
    }

    /**
     * Returns the tool that is running.
     *
     * @return the tool name, or <code>null</code> when nothing is running
     */
    public String getCurrentToolName()
    {
        RunningToolCall call = oldestRunningCall();
        return call != null ? call.runningToolName() : null;
    }

    /**
     * How many calls are running a tool right now.
     *
     * @return the count, {@code 0} when the server is idle
     */
    public int runningToolCount()
    {
        int running = 0;
        for (RunningToolCall call : runningCalls)
        {
            if (call.isRunningATool() && !call.hasResponded())
            {
                running++;
            }
        }
        return running;
    }

    /**
     * Finds the call a client's request id names, so a protocol cancellation reaches the call it
     * was sent for rather than whichever started last.
     *
     * @param requestId the JSON-RPC id from the notification; may be <code>null</code>
     * @param sessionId which client is asking, from its session header; may be <code>null</code>
     * @return the call in flight with that id from that client, or <code>null</code>
     */
    public RunningToolCall findCallByRequestId(Object requestId, String sessionId)
    {
        return matchingCall(requestId, sessionId, false);
    }

    /**
     * Finds the call an id names, optionally including one that has already answered.
     * <p>
     * Both sides of the id go through one rule: normalising only the question would make
     * the match depend on a convention held in another method, and a convention held in
     * two places drifts. The session counts too - an id is unique within one client,
     * and clients start counting at one, so two of them have a call numbered 1 the
     * moment both are busy. Absence is a value: a client that names a session cannot
     * reach a call that named none, and two that both name none stay indistinguishable,
     * which no rule here can mend.
     * </p>
     *
     * @param requestId the id to look for
     * @param sessionId the client asking
     * @param includeAnswered whether a call that has already answered counts as found
     * @return the call, or <code>null</code>
     */
    private RunningToolCall matchingCall(Object requestId, String sessionId,
        boolean includeAnswered)
    {
        Object wanted = asRequestId(requestId);
        if (wanted == null)
        {
            return null;
        }
        for (RunningToolCall call : runningCalls)
        {
            if (wanted.equals(asRequestId(call.getRequestId()))
                && java.util.Objects.equals(sessionId, call.getSessionId())
                && (includeAnswered || !call.hasResponded()))
            {
                return call;
            }
        }
        return null;
    }

    /**
     * Records a withdrawal for a call that has not arrived yet.
     * <p>
     * Bounded by age and by count: a client can send these at will, and a map that only
     * ever grows would be a way to fill the heap of the environment this runs inside.
     * </p>
     *
     * @param requestId the id the withdrawal named
     * @param sessionId the client that sent it
     * @param reason what to record on the flag
     * @return the tool that was stopped, or <code>null</code> when no call was in flight
     */
    public String withdrawCall(Object requestId, String sessionId, String reason)
    {
        synchronized (withdrawalLock)
        {
            RunningToolCall call = findCallByRequestId(requestId, sessionId);
            if (call != null)
            {
                call.cancellation().cancel(reason);
                return call.runningToolName();
            }
            if (matchingCall(requestId, sessionId, true) != null)
            {
                // Answered, but still in the queue until its thread tidies up. In that
                // window it is in neither place, and a withdrawal kept as early would
                // be spent on the next call to take this id.
                return null;
            }
            // Work that outlived the call that started it: the request is closed and the run goes
            // on under a runKey, so there is no call to find and the flag is on the entry.
            String stoppedRun = ru.aiedt.mcp.server.support.PendingWorkRegistry
                .withdrawOwnedRun(sessionId, requestId, reason);
            if (stoppedRun != null)
            {
                return stoppedRun;
            }
            String key = withdrawalKey(requestId, sessionId);
            if (key != null && !recentlyFinished(key))
            {
                rememberEarlyWithdrawal(key);
            }
            return null;
        }
    }

    /**
     * Whether a call with this key finished recently enough for a withdrawal naming it
     * to be a late one rather than an early one.
     *
     * @param key the call's key
     * @return <code>true</code> while the record is still inside its window
     */
    private boolean recentlyFinished(String key)
    {
        Long at = callsAlreadyDone.get(key);
        if (at == null)
        {
            return false;
        }
        if (System.currentTimeMillis() - at.longValue() > EARLY_WITHDRAWAL_TTL_MS)
        {
            // Read where it is used, not only swept when something else finishes: an id
            // reused long afterwards would otherwise have its withdrawal thrown away
            // because of a call that ended minutes ago.
            callsAlreadyDone.remove(key);
            return false;
        }
        return true;
    }

    private void rememberEarlyWithdrawal(String key)
    {
        long now = System.currentTimeMillis();
        withdrawnBeforeArrival.values()
            .removeIf(at -> now - at.longValue() > EARLY_WITHDRAWAL_TTL_MS);
        if (withdrawnBeforeArrival.size() >= MAX_EARLY_WITHDRAWALS)
        {
            // Still full after the sweep: a client is sending these faster than they
            // expire. Dropping the new one keeps the map bounded, and the cost is a
            // withdrawal that behaves as it did before this existed.
            return;
        }
        withdrawnBeforeArrival.put(key, Long.valueOf(now));
    }

    /**
     * Raises the flag of a call that was withdrawn before it got here.
     *
     * @param call the call just enrolled
     * @return <code>true</code> when a withdrawal was waiting for it
     */
    private boolean applyEarlyWithdrawal(RunningToolCall call)
    {
        String key = withdrawalKey(call.getRequestId(), call.getSessionId());
        if (key == null)
        {
            return false;
        }
        Long remembered = withdrawnBeforeArrival.remove(key);
        if (remembered == null)
        {
            return false;
        }
        if (System.currentTimeMillis() - remembered.longValue() > EARLY_WITHDRAWAL_TTL_MS)
        {
            // Swept on the way past rather than on a timer: an entry is only reached
            // when a call claims it, and without this check one nobody swept would be
            // spent hours later on whatever had taken the id since.
            return false;
        }
        call.cancellation().cancel("withdrawn by the client"); //$NON-NLS-1$
        return true;
    }

    private static String withdrawalKey(Object requestId, String sessionId)
    {
        Object id = asRequestId(requestId);
        if (id == null)
        {
            return null;
        }
        // The class is part of the key: a string id and a numeric id are different ids,
        // and their text can be identical.
        return (sessionId == null ? "" : sessionId) + "\u0000" //$NON-NLS-1$ //$NON-NLS-2$
            + id.getClass().getName() + "\u0000" + id; //$NON-NLS-1$
    }

    /**
     * Brings an id read from anywhere to the shape {@link #readRequestId} stores.
     * <p>
     * A JSON number arrives as a {@link Double} through a generic parse and as a {@link Long}
     * through the one above, and those two are never equal to each other. Matching a cancellation
     * against a call would then find nothing and say nothing - the flag would simply never rise.
     * The rule lives here, with the calls it has to match, rather than beside each caller.
     * </p>
     *
     * @param raw a string, a number, or anything else
     * @return the id as a {@link String} or a {@link Long}, or <code>null</code> when it is neither.
     *         A string id and a numeric id stay different ids, as JSON-RPC has them
     */
    private static Object asRequestId(Object raw)
    {
        if (raw instanceof String)
        {
            return raw;
        }
        if (raw instanceof Long || raw instanceof Integer || raw instanceof Short
            || raw instanceof Byte || raw instanceof java.math.BigInteger)
        {
            // Exact already. Sending these through double would lose the low bits of
            // anything past 2^53 and make two different ids look like one.
            return Long.valueOf(((Number)raw).longValue());
        }
        if (raw instanceof Number)
        {
            double value = ((Number)raw).doubleValue();
            if (Double.isNaN(value) || Double.isInfinite(value))
            {
                return null;
            }
            if (value != Math.floor(value))
            {
                // A fractional id. JSON-RPC discourages one and this server never makes
                // one up, but it answers with the id it was given, so it has to be able
                // to match it.
                return Double.valueOf(value);
            }
            if (Math.abs(value) >= MAX_EXACT_INTEGER_IN_DOUBLE)
            {
                // Past here a double no longer holds every whole number, so this value
                // may be a neighbour of the id that was actually sent. Naming no call is
                // the safe reading: the work goes on, which is what happens when a
                // withdrawal finds nothing at all.
                return null;
            }
            return Long.valueOf((long)value);
        }
        return null;
    }

    /**
     * Tells whether a tool is running.
     *
     * @return <code>true</code> while a tool is executing
     */
    public boolean isToolExecuting()
    {
        return oldestRunningCall() != null;
    }

    /**
     * Returns how long the running tool has been running.
     *
     * @return whole seconds, or {@code 0} when nothing is running
     */
    public long getToolExecutionSeconds()
    {
        RunningToolCall call = oldestRunningCall();
        return call != null ? call.getRunningSeconds() : 0L;
    }

    /**
     * Leaves a signal for the agent to pick up.
     * <p>
     * There is one place to leave it, and it is read once: the next tool call to finish carries it
     * back, and no other call ever sees it. A second signal left before the first is collected takes
     * its place.
     * </p>
     *
     * @param signal what the user wants the agent to do
     */
    public void setUserSignal(OperatorSignal signal)
    {
        pendingSignal.set(signal);
    }

    /**
     * Collects the signal the user left, if any. Reading it takes it away, so ask once per tool call.
     *
     * @return the signal, or <code>null</code> when there is none
     */
    public OperatorSignal consumeUserSignal()
    {
        return pendingSignal.getAndSet(null);
    }

    /**
     * Answers the call the agent is waiting on with the user's signal, instead of the tool's result.
     * <p>
     * The tool is <em>not</em> stopped. It cannot be: an EDT operation runs to the end whatever
     * happens here, and its result is discarded when it arrives. What this does is free the agent from
     * waiting for it, which is the whole point of the feature and is what the answer says.
     * </p>
     *
     * @param signal what the user wants the agent to do
     * @return {@link RunningToolCall.Delivery#NOT_ARBITRATED} when no call was waiting or it had
     *         already been answered; {@link RunningToolCall.Delivery#DELIVERED} when the agent got
     *         the signal; {@link RunningToolCall.Delivery#DELIVERY_FAILED} when the signal was the
     *         answer and the connection had gone - the agent then hears from nobody, and the signal
     *         must not be kept for a later call
     */
    public synchronized RunningToolCall.Delivery interruptToolCall(OperatorSignal signal)
    {
        // The call the indicator names, so the button acts on the work the operator can see.
        RunningToolCall call = oldestRunningCall();
        if (call == null)
        {
            return RunningToolCall.Delivery.NOT_ARBITRATED;
        }
        // A cancel signal raises the call's cancellation flag so a cooperative loop can bail out at
        // its next checkpoint. Only CANCEL does this - a background/retry/expert signal must leave a
        // useful scan running. Opaque EDT work and not-yet-instrumented loops run to the end anyway;
        // this is a best-effort stop of our own cancellable loops, not a hard kill.
        if (signal != null && signal.getType() == OperatorSignal.SignalType.CANCEL)
        {
            call.cancellation().cancel("cancelled by operator"); //$NON-NLS-1$
        }
        RunningToolCall.Delivery delivery = call.sendSignalResponse(signal);
        if (!delivery.arbitrated())
        {
            return delivery;
        }
        call.markRunning(null);
        clearActiveToolCall(call);
        return delivery;
    }

    /**
     * Enrols a call that has arrived, so a user signal can reach it and the indicator can show it.
     *
     * @param call the call now in flight
     */
    public void setActiveToolCall(RunningToolCall call)
    {
        boolean claimed;
        synchronized (withdrawalLock)
        {
            runningCalls.add(call);
            claimed = applyEarlyWithdrawal(call);
        }
        if (claimed)
        {
            Activator.logInfo("call " + call.getRequestId() //$NON-NLS-1$
                + " was withdrawn before it arrived"); //$NON-NLS-1$
        }
    }

    /**
     * Returns the call a user signal would act on.
     *
     * @return the oldest call still running a tool, or <code>null</code>
     */
    public RunningToolCall getActiveToolCall()
    {
        return oldestRunningCall();
    }

    /**
     * Withdraws a call that has finished.
     * <p>
     * Removal is by identity, so a call finishing takes only its own entry: the calls that started
     * after it keep their place in the queue and the indicator keeps naming the oldest of them.
     * </p>
     *
     * @param call the call that is done
     */
    public void clearActiveToolCall(RunningToolCall call)
    {
        synchronized (withdrawalLock)
        {
            runningCalls.remove(call);
            String key = withdrawalKey(call.getRequestId(), call.getSessionId());
            if (key != null)
            {
                long now = System.currentTimeMillis();
                callsAlreadyDone.values()
                    .removeIf(at -> now - at.longValue() > EARLY_WITHDRAWAL_TTL_MS);
                if (callsAlreadyDone.size() < MAX_EARLY_WITHDRAWALS)
                {
                    callsAlreadyDone.put(key, Long.valueOf(now));
                }
            }
        }
    }

    /**
     * Fills the registry with every tool this server can run.
     * <p>
     * The registry is emptied first, so calling this twice - which is what happens in a normal session,
     * once for the preference pages and once when the server starts - leaves one copy of each tool.
     * </p>
     * <p>
     * Several entries below overlap on purpose and must not be weeded out. {@code YaxunitTestsTool}
     * supersedes the two yaxunit tools either side of it, {@code CodeSearchTool} and
     * {@code LaunchDebuggerTool} are single doors onto the search and debug tools respectively,
     * {@code DiagnosticsFacadeTool}, {@code ProjectAdminFacadeTool}, {@code InfobaseAdminFacadeTool},
     * {@code ConfigIoFacadeTool}, {@code InsightsFacadeTool}, {@code SecurityAuditFacadeTool},
     * {@code WorkspaceMarksFacadeTool} and {@code DocsLookupFacadeTool}
     * are single doors onto the validation/health, project/configuration-administration,
     * infobase/launch-administration, configuration-import/export, configuration-insight,
     * security-audit, workspace-marks and documentation-lookup tools respectively, and
     * {@code EditFormTool} is an older name for what {@code EditMetadataTool} does. All of them stay
     * registered: agents in the field call them by the names they know.
     * </p>
     */
    void registerTools()
    {
        McpToolCatalog registry = McpToolCatalog.getInstance();
        registry.clear();

        for (IMcpTool tool : declareAllTools())
        {
            registry.register(tool);
        }

        Activator.logInfo("Registered " + registry.getToolCount() + " MCP tools"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The fixed set of tools this server registers, in a stable, reviewable order.
     * <p>
     * {@link #registerTools()} walks this list into the registry, so this is the single place a tool
     * is declared. The registry is keyed by name, so the order here is for the reader only and does
     * not affect behaviour; it is kept in the historical order purely so a diff stays legible. Holding
     * the set in one declared place also lets a test reconcile it - no two tools may share a
     * {@code getName()} - without standing the server up.
     * </p>
     *
     * @return a fresh, immutable list of tool instances to register, never <code>null</code>
     */
    static List<IMcpTool> declareAllTools()
    {
        return List.of(
            new EdtVersionReader(),
            new ProjectsLister(),
            new ProjectRemover(),
            new SyncControlTool(),
            new ConfigurationInfoReader(),
            new ProjectCleaner(),
            new ObjectsRevalidator(),
            new DiskResynchronizer(),
            new ProblemSummaryReader(),
            new ProjectProblemsReader(),
            new BookmarksReader(),
            new TasksReader(),
            new CheckDocReader(),
            new ContentAssistReader(),
            new PlatformDocReader(),
            new MetadataObjectsReader(),
            new GetSubsystemsTool(),
            new GetCommandInterfaceTool(),
            new MetadataDetailsReader(),
            new ReferenceLocator(),
            new OutgoingStructuresReader(),
            new TagsReader(),
            new TaggedObjectsReader(),
            new McpHistoryReader(),
            new SelfStatusTool(),
            new SelfUpkeepTool(),
            new ApplicationsReader(),
            new RegisteredInfobasesReader(),
            new EventLogTool(),
            new DatabaseUpdater(),
            new DebugSessionStarter(),
            new LaunchConfigsLister(),
            new ConfigurationXmlExporter(),
            new ConfigurationXmlImporter(),
            new ConfigurationBinaryImporter(),
            new ExternalBinaryUnpacker(),
            new YaxunitTestsTool(),
            new YaxunitTestRunner(),
            new BreakpointSetter(),
            new SetExceptionBreakpointTool(),
            new RunToLineTool(),
            new BreakpointRemover(),
            new BreakpointStateSetter(),
            new BreakpointsLister(),
            new SuspendWaiter(),
            new DebugVariablesReader(),
            new DebugVariableWriter(),
            new DebugStepper(),
            new DebugResumer(),
            new DebugPauser(),
            new LaunchTerminator(),
            new RestartEdtTool(),
            new DialogAnswerer(),
            new BslCodeReviewTool(),
            new VanessaTool(),
            new ExpressionEvaluator(),
            new YaxunitDebugRunner(),
            new DebugStateReader(),
            new ProfilingStarter(),
            new ProfilingResultsReader(),
            new LaunchDebuggerTool(),
            new ModuleSourceReader(),
            new ModuleSourceWriter(),
            new ModuleOutlineReader(),
            new ModulesLister(),
            new GitTool(),
            new GitCommitTool(),
            new GitCheckoutTool(),
            new GitFileRestore(),
            new GitMergePointCreateTool(),
            new GitMergePointDeleteTool(),
            new CodeTextSearcher(),
            new DcsSearchTool(),
            new MethodSourceReader(),
            new CallHierarchyReader(),
            new DefinitionNavigator(),
            new SymbolInfoReader(),
            new CodeSearchTool(),
            new FormScreenshotGrabber(),
            new GetFormStructureTool(),
            new GetObjectHelpTool(),
            new ExportObjectTool(),
            new CommonPictureExporter(),
            new InfobaseCredentialsWriter(),
            new InfobaseCreator(),
            new InfobaseRegistrar(),
            new LaunchConfigCreator(),
            new ClientSessionStarter(),
            new BranchInfobaseTool(),
            new InfobaseRemover(),
            new ListExtensionsTool(),
            new UninstallExtensionTool(),
            new ExportExtensionTool(),
            new InstallExtensionTool(),
            new QueryValidator(),
            new ModuleQueryValidator(),
            new MethodRemover(),
            new DiffModuleTool(),
            new AiContextTool(),
            new MetadataObjectRenamer(),
            new MetadataObjectDeleter(),
            new AttributeAdder(),
            new EditFormTool(),
            new EditMetadataTool(),
            new DcsWorkshopTool(),
            new MxlWorkshopTool(),
            new XdtoWorkshopTool(),
            new ExtensionWorkshopTool(),
            new ExternalObjectWorkshopTool(),
            new MarkerCorrectionTool(),
            new ObjectCopier(),
            new ExternalDataSourceWorkshopTool(),
            new ProjectCreator(),
            new DependencyGraphTool(),
            new DetectQueryAntiPatternsTool(),
            new ProjectMetricsTool(),
            new CompareConfigurationsTool(),
            new ThreeWayComparisonTool(),
            new ValidateForExportTool(),
            new ImpactAnalysisTool(),
            new AuditRoleRightsTool(),
            new FindRlsViolationsTool(),
            new SensitiveDataScanTool(),
            new GenerateEventHandlersTool(),
            new GenerateHealthSnapshotTool(),
            new CodeTemplateTool(),
            new ExtensionLifecycleTool(),
            new NaparnikTool(),
            new ExtensionDiffTool(),
            new ListInterceptorsTool(),
            new FindDeadCodeTool(),
            new ObjectSummaryTool(),
            new DbTablesReader(),
            new SemanticMetadataSearchTool(),
            new DiagnosticsFacadeTool(),
            new ProjectAdminFacadeTool(),
            new InfobaseAdminFacadeTool(),
            new ConfigIoFacadeTool(),
            new InsightsFacadeTool(),
            new SecurityAuditFacadeTool(),
            new SupportRegistryTool(),
            new WorkspaceMarksFacadeTool(),
            new DocsLookupFacadeTool(),
            new ClusterAdminFacadeTool(),
            new ClusterCreateTool(),
            new ClusterUpdateTool(),
            new ClusterDeleteTool(),
            new ClusterAddTool(),
            new ClusterRemoveTool(),
            new TagAdminFacadeTool(),
            new TagCreateTool(),
            new TagUpdateTool(),
            new TagDeleteTool(),
            new TagAssignTool(),
            new TagUnassignTool());
    }

    /**
     * Tells the JDK's HTTP server to be patient.
     * <p>
     * A tool call can sit inside EDT for minutes, and the defaults would cut the request or the
     * response off long before it came back. These are read once, in a static initializer, the first
     * time the JDK's server configuration is loaded - so they are set here, immediately before the
     * first server is created, and setting them any later would do nothing at all.
     * </p>
     * <p>
     * The deadline comes from {@link ResponseDeadline}, which is also where every caller-supplied
     * wait is capped and where the wait-deadline gate reads it. A literal here would be a second
     * copy of the only number both halves have to agree on.
     * </p>
     */
    private static void configureJdkHttpTimeouts()
    {
        System.setProperty("sun.net.httpserver.idleInterval", "300"); //$NON-NLS-1$ //$NON-NLS-2$
        System.setProperty("sun.net.httpserver.maxIdleConnections", "32"); //$NON-NLS-1$ //$NON-NLS-2$
        System.setProperty(ResponseDeadline.MAX_REQUEST_TIME_PROPERTY,
            String.valueOf(ResponseDeadline.SERVER_DEADLINE_SECONDS));
        System.setProperty(ResponseDeadline.MAX_RESPONSE_TIME_PROPERTY,
            String.valueOf(ResponseDeadline.SERVER_DEADLINE_SECONDS));
    }

    /**
     * Builds the pool that serves requests.
     *
     * @return the request pool
     */
    private static ThreadPoolExecutor createRequestPool()
    {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(REQUEST_POOL_SIZE, REQUEST_POOL_SIZE,
            POOL_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS, new LinkedBlockingQueue<>(REQUEST_QUEUE_CAPACITY));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * Builds the pool that carries event streams.
     * <p>
     * It hands off directly rather than queueing, so the eleventh stream is refused at once instead of
     * waiting for a thread that is never coming. The threads are daemons: a stream nobody closed must
     * not keep the workbench alive.
     * </p>
     *
     * @return the SSE pool
     */
    private static ThreadPoolExecutor createSsePool()
    {
        return new ThreadPoolExecutor(0, SSE_POOL_SIZE, POOL_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, SSE_THREAD_PREFIX + System.currentTimeMillis());
                thread.setDaemon(true);
                return thread;
            });
    }

    /**
     * Shuts a pool down.
     *
     * @param pool the pool; may be <code>null</code>
     * @return <code>null</code>, to be assigned back over the field
     */
    private static ThreadPoolExecutor shutdown(ThreadPoolExecutor pool)
    {
        if (pool != null)
        {
            pool.shutdownNow();
        }
        return null;
    }

    /**
     * A semaphore whose total capacity can be changed after construction. The heavy-tool limiter uses
     * one instance for the life of the endpoint: a restart adjusts its capacity to the current
     * preference rather than replacing it, so permits still held by tools that outlive the restart are
     * returned to the same object and the "at most N heavy at once" invariant survives.
     */
    private static final class AdjustableSemaphore
        extends Semaphore
    {
        private static final long serialVersionUID = 1L;

        private int limit;

        AdjustableSemaphore(int permits)
        {
            super(permits);
            this.limit = permits;
        }

        /**
         * Changes the capacity. Raising it frees the extra permits at once; lowering it removes permits
         * as they come back, without disturbing those a tool currently holds.
         *
         * @param newLimit the new capacity, at least 1
         */
        synchronized void setLimit(int newLimit)
        {
            if (newLimit > this.limit)
            {
                release(newLimit - this.limit);
            }
            else if (newLimit < this.limit)
            {
                reducePermits(this.limit - newLimit);
            }
            this.limit = newLimit;
        }
    }

    /**
     * Serves {@code /mcp}: the endpoint itself.
     */
    private final class McpHandler
        implements HttpHandler
    {
        /**
         * Numbers the events this server sends. Clients use it to resume a stream, which this server
         * does not support, so nothing rests on it being gapless.
         */
        private final AtomicLong eventId = new AtomicLong();

        @Override
        public void handle(HttpExchange exchange) throws IOException
        {
            if (METHOD_GET.equals(exchange.getRequestMethod()))
            {
                // Hands the connection to a thread of its own, and must not close it here.
                handleGet(exchange);
                return;
            }
            try
            {
                handleRequest(exchange);
            }
            catch (IOException e)
            {
                // The client hung up. There is nobody left to tell.
                Activator.logInfo("MCP client disconnected: " + e.getMessage()); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                Activator.logError("MCP request failed", e); //$NON-NLS-1$
                try
                {
                    sendBody(exchange, HTTP_INTERNAL_ERROR, JsonUtils.buildJsonRpcError(
                        McpServerMeta.ERROR_INTERNAL, MSG_INTERNAL_ERROR, null));
                }
                catch (IOException failed)
                {
                    Activator.logInfo("Could not report the failure to the client: " //$NON-NLS-1$
                        + failed.getMessage());
                }
            }
            finally
            {
                exchange.close();
            }
        }

        /**
         * Runs a request through the gates and on to whatever answers it.
         *
         * @param exchange the connection
         * @throws IOException when the connection breaks
         */
        private void handleRequest(HttpExchange exchange) throws IOException
        {
            if (!admit(exchange))
            {
                return;
            }
            if (!applyCors(exchange))
            {
                sendBody(exchange, HTTP_FORBIDDEN,
                    JsonUtils.buildJsonRpcError(McpServerMeta.ERROR_INVALID_REQUEST, MSG_INVALID_ORIGIN, null));
                return;
            }

            String method = exchange.getRequestMethod();
            if (METHOD_OPTIONS.equals(method))
            {
                // Never behind the token: a browser does not put an Authorization header on a
                // preflight, so demanding one here would lock out every browser client.
                sendNoBody(exchange, HTTP_NO_CONTENT);
                return;
            }
            if (!authorize(exchange))
            {
                return;
            }
            if (METHOD_POST.equals(method))
            {
                handlePost(exchange);
                return;
            }
            if (METHOD_DELETE.equals(method))
            {
                // MCP ends a session with this. There is no session here to end, so it is accepted and
                // forgotten.
                sendNoBody(exchange, HTTP_OK);
                return;
            }
            sendBody(exchange, HTTP_METHOD_NOT_ALLOWED, JsonUtils.buildSimpleError(MSG_METHOD_NOT_ALLOWED));
        }

        /**
         * Turns a caller away while the server is saturated, before any work is done on their behalf.
         *
         * @param exchange the connection
         * @return <code>true</code> when the request may proceed
         * @throws IOException when the connection breaks
         */
        private boolean admit(HttpExchange exchange) throws IOException
        {
            ThreadPoolExecutor pool = requestPool;
            if (pool == null)
            {
                return true;
            }
            int inFlight = pool.getQueue().size() + pool.getActiveCount();
            if (inFlight <= ADMISSION_LIMIT)
            {
                return true;
            }
            Activator.logInfo("MCP server is saturated (" + inFlight //$NON-NLS-1$
                + " requests in flight); asking the client to come back"); //$NON-NLS-1$
            exchange.getResponseHeaders().add(HEADER_RETRY_AFTER, RETRY_AFTER_SECONDS);
            sendBody(exchange, HTTP_UNAVAILABLE, JsonUtils.buildSimpleError(MSG_OVERLOADED));
            return false;
        }

        /**
         * Answers a JSON-RPC document.
         *
         * @param exchange the connection
         * @throws IOException when the connection breaks
         */
        private void handlePost(HttpExchange exchange) throws IOException
        {
            incrementRequestCount();
            Activator.logInfo("MCP request from " + exchange.getRemoteAddress()); //$NON-NLS-1$

            String body;
            try
            {
                body = readBody(exchange);
            }
            catch (BodyTooLarge tooLarge)
            {
                // A body past the limit is the client's to fix, so it is told - unlike a broken
                // connection, where there is nobody left to tell.
                Activator.logWarning("MCP request refused: " + tooLarge.getMessage()); //$NON-NLS-1$
                sendBody(exchange, HTTP_PAYLOAD_TOO_LARGE, "Payload too large: the request body goes past " //$NON-NLS-1$
                    + tooLarge.limit() + " bytes."); //$NON-NLS-1$
                return;
            }
            catch (IOException e)
            {
                // The request never arrived in full; the client is presumed gone, so nothing is sent
                // back.
                Activator.logInfo("MCP client disconnected while sending its request: " //$NON-NLS-1$
                    + e.getMessage());
                return;
            }
            Activator.logInfo("MCP request: " + redactSecrets(body)); //$NON-NLS-1$

            // Routed by looking for the method name in the raw text rather than by parsing it. The
            // protocol layer parses it properly a moment later; all this decides is which of the two
            // ways of running it is used, and it costs nothing to be wrong.
            boolean toolCall = body.contains(quoted(McpServerMeta.METHOD_TOOLS_CALL));

            // The handshake, on the other hand, is worth being right about: it is the one answer
            // that hands out a session id. A tool call carrying the word "initialize" somewhere in
            // its arguments - a module being written, a search being run - used to be enough to get
            // one, and a session id in an answer to a stateless caller is a claim that there is a
            // session. Excluding tool calls costs nothing and removes the only way that happens in
            // practice.
            boolean initialize = !toolCall && body.contains(quoted(McpServerMeta.METHOD_INITIALIZE));

            String document;
            try
            {
                if (toolCall)
                {
                    // Answered in there, by the tool's result or by the operator, whichever got
                    // to the connection first.
                    runToolCall(exchange, body);
                    return;
                }
                document = protocolHandler.processRequest(body,
                    exchange.getRequestHeaders().getFirst(McpServerMeta.HEADER_SESSION_ID));
            }
            catch (Exception e)
            {
                // A tool threw, or the protocol layer did. Either way the agent gets a JSON-RPC error
                // in a perfectly good HTTP response - it asked a question and this is the answer.
                Activator.logError("MCP request handling failed", e); //$NON-NLS-1$
                // safeMessage, not getMessage: an exception with no message of its own left this
                // null, and the builder turned null into the literal words "Unknown error" - which
                // is what a caller got for a failing searchReplace, replaceLines or
                // read_method_source. The type name is the least this can say.
                deliver(exchange, JsonUtils.buildJsonRpcError(McpServerMeta.ERROR_INTERNAL,
                    TextSuggest.safeMessage(e), null), initialize);
                return;
            }

            if (document == null)
            {
                // A notification: it wanted nothing back.
                Activator.logInfo("MCP notification accepted"); //$NON-NLS-1$
                sendNoBody(exchange, HTTP_ACCEPTED);
                return;
            }
            deliver(exchange, document, initialize);
        }

        /**
         * Runs a tool call on a thread of its own, so that the user can still get at the connection
         * while it runs.
         * <p>
         * This thread waits, looking up every so often to see whether the user has answered the call
         * from the status bar. The tool's thread is never interrupted: EDT operations do not take
         * kindly to it, and a signal is not a cancellation. If the user does answer, the tool goes on
         * running and whatever it eventually returns is dropped on the floor.
         * </p>
         *
         * @param exchange the connection the agent is waiting on
         * @param body the raw request
         * @throws IOException when the refusal of a heavy call cannot be written
         */
        private void runToolCall(HttpExchange exchange, String body) throws IOException
        {
            JsonObject header = asJsonObject(body);
            String toolName = readToolName(header);
            // The road decides whether the call may run: the tool it will actually reach (a facade
            // routes onward, and the tool underneath is what is expensive), the heap gate for a
            // heavy call, and one permit per heavy caller. The refusal texts are the road's, so an
            // agent and a bundle that called the same tool are told the same thing.
            ToolRoad.Admission admission = toolRoad.admit(toolName, readToolArguments(header));
            if (admission.argumentRefusal() != null)
            {
                // A routing read refused a supplied argument before the tool was dispatched.
                // Answer it through the normal protocol layer, so the caller receives the same
                // tools/call result with isError that the router would have shaped for the tool.
                String document = protocolHandler.processRequest(body,
                    exchange.getRequestHeaders().getFirst(McpServerMeta.HEADER_SESSION_ID));
                if (document == null)
                {
                    sendNoBody(exchange, HTTP_ACCEPTED);
                }
                else
                {
                    deliver(exchange, document, false);
                }
                return;
            }
            if (admission.refusal() != null)
            {
                exchange.getResponseHeaders().add(HEADER_RETRY_AFTER, RETRY_AFTER_SECONDS);
                sendBody(exchange, HTTP_UNAVAILABLE, JsonUtils.buildSimpleError(admission.refusal()));
                return;
            }
            // The permit, if taken, is spent by the road: released when the tool truly finishes,
            // handed to the background run when the answer is a Pending envelope.
            ToolRoad.Ticket ticket = admission.ticket();
            RunningToolCall call =
                new RunningToolCall(exchange, toolName, readRequestId(header));
            setActiveToolCall(call);
            boolean workerStarted = false;
            try
            {
                ToolExecution execution = new ToolExecution(body, call, ticket,
                    exchange.getRequestHeaders().getFirst(McpServerMeta.HEADER_SESSION_ID));
                Thread worker = new Thread(execution, TOOL_EXECUTOR_THREAD);
                worker.start();
                workerStarted = true;

                if (!awaitToolOrUser(execution, call))
                {
                    // The server is going down under us. Say nothing and let the connection close;
                    // the record says the agent heard from nobody.
                    call.abandon();
                    return;
                }
                if (call.hasResponded())
                {
                    // The user got there first. Let their write finish before this thread returns
                    // and the handler closes the connection under it.
                    awaitAnswerWritten(call);
                    return;
                }
                String document;
                if (execution.failure != null)
                {
                    // A tool threw. The agent gets a JSON-RPC error in a perfectly good HTTP response
                    // - it asked a question and this is the answer. safeMessage, not getMessage: an
                    // exception with no message of its own would otherwise become the literal words
                    // "Unknown error".
                    Activator.logError("MCP request handling failed", execution.failure); //$NON-NLS-1$
                    document = JsonUtils.buildJsonRpcError(McpServerMeta.ERROR_INTERNAL,
                        TextSuggest.safeMessage(execution.failure), null);
                }
                else
                {
                    document = execution.document;
                }
                // Arbitration and the write are one step inside the call: a signal that wins the
                // connection between the check above and this line is honoured, not written over.
                String answer = document;
                call.answerWithResult(() -> {
                    if (answer == null)
                    {
                        // A notification: it wanted nothing back.
                        sendNoBody(exchange, HTTP_ACCEPTED);
                    }
                    else
                    {
                        deliver(exchange, answer, false);
                    }
                });
            }
            finally
            {
                if (!workerStarted)
                {
                    // Building or starting the worker threw, so the road will never spend the
                    // ticket: do it here to avoid leaking a heavy slot.
                    ticket.release();
                }
                clearActiveToolCall(call);
            }
        }

        /**
         * Waits for the answer that won the arbitration to be written.
         *
         * @param call the call somebody answered
         */
        private void awaitAnswerWritten(RunningToolCall call)
        {
            try
            {
                if (!call.awaitAnswerWritten(ANSWER_WRITE_GRACE_MS))
                {
                    Activator.logWarning("The operator's answer to " + call.getToolName() //$NON-NLS-1$
                        + " was still being written after " + ANSWER_WRITE_GRACE_MS + " ms"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * Waits for the tool to finish, or for the user to answer the agent instead.
         *
         * @param execution the running tool
         * @param call the connection the agent is waiting on
         * @return <code>false</code> when this thread was interrupted and neither happened
         */
        private boolean awaitToolOrUser(ToolExecution execution, RunningToolCall call)
        {
            try
            {
                while (!execution.awaitCompletion(TOOL_POLL_INTERVAL_MS) && !call.hasResponded())
                {
                    // Waiting on the tool, with an eye on the user.
                }
                return true;
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        /**
         * Sends a response document, as JSON or wrapped in a single server-sent event, according to
         * what the client said it would accept.
         *
         * @param exchange the connection
         * @param document the JSON-RPC document
         * @param initialize whether this answers a handshake, which is the only time a session id is
         *            handed out
         * @throws IOException when the connection breaks
         */
        private void deliver(HttpExchange exchange, String document, boolean initialize) throws IOException
        {
            Activator.logInfo("endpoint reply: " + truncate(document)); //$NON-NLS-1$

            Headers headers = exchange.getResponseHeaders();
            if (initialize)
            {
                // Some clients will not proceed without one. Nothing here ever reads it back: this
                // server keeps no session state at all.
                headers.add(McpServerMeta.HEADER_SESSION_ID, UUID.randomUUID().toString());
            }
            if (acceptsEventStream(exchange))
            {
                headers.add(HEADER_CONTENT_TYPE, MIME_EVENT_STREAM);
                headers.add(HEADER_CACHE_CONTROL, NO_CACHE);
                headers.add(HEADER_CONNECTION, KEEP_ALIVE);
                sendBody(exchange, HTTP_OK, event(document));
                return;
            }
            headers.add(HEADER_CONTENT_TYPE, MIME_JSON);
            headers.add(HEADER_CONNECTION, KEEP_ALIVE);
            sendBody(exchange, HTTP_OK, document);
        }

        /**
         * Wraps a document in one server-sent event.
         * <p>
         * One event, a known length, and then the connection closes: this is an envelope, not a
         * stream. It exists because some clients will only speak this content type, not because there
         * is anything more to send - the server never speaks first.
         * </p>
         *
         * @param document the JSON-RPC document
         * @return the event
         */
        private String event(String document)
        {
            return "event: message\nid: " + eventId.incrementAndGet() + "\ndata: " + document + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        /**
         * Answers a {@code GET}: either the open-ended event stream some clients insist on
         * establishing before they will say anything, or a description of the server.
         * <p>
         * The token is checked here, before the origin is - the other way round from every other
         * request. It is an accident of how the stream was bolted on, and both checks still happen, so
         * it stays: putting it right would turn today's 401 into a 403 for somebody.
         * </p>
         *
         * @param exchange the connection
         * @throws IOException when the connection breaks
         */
        private void handleGet(HttpExchange exchange) throws IOException
        {
            if (!authorize(exchange))
            {
                exchange.close();
                return;
            }

            ThreadPoolExecutor pool = ssePool;
            if (pool == null || pool.isShutdown())
            {
                // close() in a finally: the client is already being turned away, and a write that
                // fails here must not also leak the exchange.
                try
                {
                    sendBody(exchange, HTTP_UNAVAILABLE, JsonUtils.buildSimpleError(MSG_SHUTTING_DOWN));
                }
                finally
                {
                    exchange.close();
                }
                return;
            }
            try
            {
                pool.execute(() -> serveGet(exchange));
            }
            catch (RejectedExecutionException e)
            {
                // Every stream is taken. Better to say so than to let the connection hang.
                try
                {
                    sendBody(exchange, HTTP_UNAVAILABLE, JsonUtils.buildSimpleError(MSG_SSE_OVERLOADED));
                }
                finally
                {
                    exchange.close();
                }
            }
        }

        /**
         * Serves a {@code GET} on a thread of the stream pool, which owns the connection from here to
         * the end.
         *
         * @param exchange the connection
         */
        private void serveGet(HttpExchange exchange)
        {
            try
            {
                if (!applyCors(exchange))
                {
                    sendBody(exchange, HTTP_FORBIDDEN, JsonUtils.buildJsonRpcError(
                        McpServerMeta.ERROR_INVALID_REQUEST, MSG_INVALID_ORIGIN, null));
                    return;
                }
                if (acceptsEventStream(exchange))
                {
                    streamHeartbeat(exchange);
                    return;
                }
                sendJson(exchange, HTTP_OK, JsonUtils.buildServerInfo(McpServerMeta.SERVER_NAME,
                    McpServerMeta.PLUGIN_VERSION, EdtVersionReader.getEdtVersion(),
                    McpServerMeta.PROTOCOL_VERSION, McpServerMeta.SUPPORTED_PROTOCOL_VERSIONS));
            }
            catch (IOException e)
            {
                Activator.logInfo("MCP event stream closed: " + e.getMessage()); //$NON-NLS-1$
            }
            catch (RuntimeException e)
            {
                Activator.logError("MCP GET request failed", e); //$NON-NLS-1$
            }
            finally
            {
                exchange.close();
            }
        }

        /**
         * Holds an event stream open, saying nothing.
         * <p>
         * The comment line it writes is ignored by every client; its only job is to keep the connection
         * from being reaped by whatever sits between here and the agent. No MCP message is ever pushed
         * down this stream, because this server has none to push. It ends when the client goes away and
         * the write fails.
         * </p>
         *
         * @param exchange the connection
         * @throws IOException when the client has gone
         */
        private void streamHeartbeat(HttpExchange exchange) throws IOException
        {
            Headers headers = exchange.getResponseHeaders();
            headers.add(HEADER_CONTENT_TYPE, MIME_EVENT_STREAM);
            headers.add(HEADER_CACHE_CONTROL, NO_CACHE);
            headers.add(HEADER_CONNECTION, KEEP_ALIVE);
            exchange.sendResponseHeaders(HTTP_OK, UNBOUNDED_BODY);

            OutputStream out = exchange.getResponseBody();
            byte[] heartbeat = SSE_HEARTBEAT.getBytes(StandardCharsets.UTF_8);
            while (!Thread.currentThread().isInterrupted())
            {
                out.write(heartbeat);
                out.flush();
                try
                {
                    Thread.sleep(HEARTBEAT_INTERVAL_MS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Serves {@code /health}.
     * <p>
     * Behind neither the token nor the origin check as far as liveness goes: monitoring probes and
     * this project's own install scripts poll it, they send no credentials and no origin, and a
     * health endpoint that answers only the authorized is not much of a health endpoint. Without the
     * token the answer is liveness and nothing more - status, phase and the EDT version. The name of
     * the workspace, the tool in flight, the text of a modal dialog and the heap figures are for the
     * holder of the token, and a wrong token is answered exactly like a missing one. The origin is
     * still read, but only to decide whether to echo the CORS headers back - a stranger gets a 200
     * without them, not a 403.
     * </p>
     */
    private final class HealthHandler
        implements HttpHandler
    {
        @Override
        public void handle(HttpExchange exchange) throws IOException
        {
            try
            {
                // CORS first, so a preflight of /health is answered with the headers a browser needs.
                applyCors(exchange);
                if (METHOD_OPTIONS.equals(exchange.getRequestMethod()))
                {
                    sendNoBody(exchange, HTTP_NO_CONTENT);
                    return;
                }
                sendJson(exchange, HTTP_OK, healthJson(!requiresTheToken() || presentsTheToken(exchange)));
            }
            catch (IOException e)
            {
                Activator.logInfo("Health probe disconnected: " + e.getMessage()); //$NON-NLS-1$
            }
            catch (RuntimeException e)
            {
                Activator.logError("Health probe failed", e); //$NON-NLS-1$
            }
            finally
            {
                exchange.close();
            }
        }
    }

    /**
     * The answer given when even describing the error is beyond the JVM. Built once, at class load,
     * because the path that needs it runs when there may be no memory left to build anything.
     */
    private static final Exception STOPPED_WITHOUT_DETAIL =
        new IllegalStateException("The tool was stopped by an error"); //$NON-NLS-1$

    /**
     * Turns whatever stopped a tool into a failure the agent can be told about.
     *
     * @param stopped what came out of the tool
     * @return the failure to report
     */
    private static Exception describeStop(Throwable stopped)
    {
        try
        {
            Activator.logError("MCP tool call stopped by an error", stopped); //$NON-NLS-1$
            return new IllegalStateException("The tool was stopped by " + stopped, stopped); //$NON-NLS-1$
        }
        catch (Throwable cannotDescribe)
        {
            // Logging and describing both need memory, and the commonest reason to be here is that
            // there is none. Say the little that was prepared in advance rather than nothing at all.
            return STOPPED_WITHOUT_DETAIL;
        }
    }

    /**
     * A tool call running on its own thread, and whatever it comes back with.
     */
    private final class ToolExecution
        implements Runnable
    {
        private final String body;

        private final RunningToolCall call;

        /** Which client sent it, so every method the router serves here knows the same. */
        private final String sessionId;

        private final ToolRoad.Ticket ticket;

        private final CountDownLatch finished = new CountDownLatch(1);

        private volatile String document;

        private volatile Exception failure;

        ToolExecution(String body, RunningToolCall call, ToolRoad.Ticket ticket, String sessionId)
        {
            this.body = body;
            this.call = call;
            this.ticket = ticket;
            this.sessionId = sessionId;
        }

        @Override
        public void run()
        {
            try
            {
                // Inside the try so that even if scope setup throws an Error, the finally still runs
                // countDown() - otherwise the waiting request thread would poll forever.
                ToolCallScope scope = ToolCallScope.create(call);
                scope.adoptTicket(ticket);
                ToolCallScope.enter(scope);
                document = protocolHandler.processRequest(body, sessionId);
            }
            catch (Exception e)
            {
                failure = e;
            }
            catch (Throwable stopped)
            {
                // An Error is not an Exception: without this it would leave both the document and the
                // failure empty, and the request thread reads that pair as a notification - so a call
                // the heap killed would be answered "202 Accepted, nothing to say" and the agent would
                // record a success. Recorded as a failure instead, so the agent is told what happened.
                failure = describeStop(stopped);
            }
            finally
            {
                ToolCallScope.exit();
                try
                {
                    // Release the heavy permit (if any) before signalling completion, so a following
                    // heavy call cannot briefly see the slot as still taken. The road spends the
                    // ticket itself when the body answers - a synchronous answer releases it, a
                    // Pending answer hands it to the background run - and a throw after the body
                    // has dispatched work hands it to that work from runBody, before this line. So
                    // this is the safety net for the answers that never reach a body: a refusal
                    // the router answered itself, a document that did not parse. A spent ticket
                    // does nothing here.
                    ticket.release();
                }
                finally
                {
                    finished.countDown();
                }
            }
        }

        /**
         * Waits a little while for the tool to finish.
         *
         * @param millis how long to wait
         * @return <code>true</code> when it has finished
         * @throws InterruptedException when the waiting thread is interrupted
         */
        boolean awaitCompletion(long millis) throws InterruptedException
        {
            return finished.await(millis, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Checks the bearer token.
     * <p>
     * Every request carries one while the token is demanded. A server that has no active token -
     * which cannot be, as the socket does not open without one - answers as if the wrong one was
     * sent.
     * </p>
     *
     * @param exchange the connection
     * @return <code>true</code> when the request may proceed; <code>false</code> when it has been
     *         answered with a 401
     * @throws IOException when the connection breaks
     */
    private static boolean authorize(HttpExchange exchange) throws IOException
    {
        if (!requiresTheToken() || presentsTheToken(exchange))
        {
            return true;
        }
        exchange.getResponseHeaders().add(HEADER_WWW_AUTHENTICATE, BEARER_REALM);
        sendBody(exchange, HTTP_UNAUTHORIZED,
            JsonUtils.buildJsonRpcError(McpServerMeta.ERROR_INVALID_REQUEST, MSG_UNAUTHORIZED, null));
        return false;
    }

    /**
     * Whether a request has to carry the token.
     * <p>
     * The preference decides for a socket on loopback. A socket open to every interface demands
     * the token whatever the preference holds: it is the one thing between the network and the
     * workspace there.
     * </p>
     *
     * @return <code>true</code> when a request without the token is refused
     */
    static boolean requiresTheToken()
    {
        if (bindsEveryInterface())
        {
            return true;
        }
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_AUTH_ENABLED;
        }
        IPreferenceStore store = activator.getPreferenceStore();
        if (store == null)
        {
            return PrefKeys.DEFAULT_AUTH_ENABLED;
        }
        return store.getBoolean(PrefKeys.PREF_AUTH_ENABLED);
    }

    /**
     * Answers a request for a path this server does not serve.
     *
     * @param exchange the connection
     * @throws IOException when the connection breaks
     */
    private static void answerNoSuchPath(HttpExchange exchange) throws IOException
    {
        try
        {
            exchange.getResponseHeaders().add(HEADER_CONTENT_TYPE, MIME_TEXT);
            sendBody(exchange, HTTP_NOT_FOUND, MSG_NO_SUCH_PATH);
        }
        finally
        {
            exchange.close();
        }
    }

    /**
     * Tells whether the request carries the active token.
     *
     * @param exchange the connection
     * @return <code>true</code> when the bearer token equals the active one
     */
    private static boolean presentsTheToken(HttpExchange exchange)
    {
        String expected = McpAuth.activeToken();
        if (expected == null)
        {
            return false;
        }
        String presented = McpAuth.extractBearer(exchange.getRequestHeaders().getFirst(HEADER_AUTHORIZATION));
        return McpAuth.constantTimeEquals(expected, presented);
    }

    /**
     * Decides whether a browser may talk to this server, and tells it so.
     * <p>
     * A request with no origin at all is not a browser and is let straight through: that is every MCP
     * client there is - the agent's own process, an editor, a script.
     * </p>
     *
     * @param exchange the connection
     * @return <code>false</code> when an origin was sent and it is not one this server talks to
     */
    private static boolean applyCors(HttpExchange exchange)
    {
        String origin = exchange.getRequestHeaders().getFirst(HEADER_ORIGIN);
        if (origin == null)
        {
            return true;
        }
        if (!isOriginAllowed(origin))
        {
            return false;
        }
        Headers headers = exchange.getResponseHeaders();
        headers.add(HEADER_ALLOW_ORIGIN, origin);
        headers.add(HEADER_ALLOW_METHODS, ALLOWED_METHODS);
        headers.add(HEADER_ALLOW_HEADERS, ALLOWED_HEADERS);
        headers.add(HEADER_EXPOSE_HEADERS, McpServerMeta.HEADER_SESSION_ID);
        return true;
    }

    /**
     * Tells whether an origin is one of ours.
     *
     * @param origin the origin the browser sent
     * @return <code>true</code> when it may talk to this server
     */
    private static boolean isOriginAllowed(String origin)
    {
        return BrowserOrigin.accepted(origin, allowsNullOrigin());
    }

    /**
     * Whether a page without an origin - one opened from a file - may talk to this server.
     *
     * @return what the preference says; <code>false</code> without a preference store
     */
    private static boolean allowsNullOrigin()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return PrefKeys.DEFAULT_ALLOW_NULL_ORIGIN;
        }
        return activator.getPreferenceStore().getBoolean(PrefKeys.PREF_ALLOW_NULL_ORIGIN);
    }

    /**
     * Tells whether the client asked for an event stream.
     *
     * @param exchange the connection
     * @return <code>true</code> when it will accept one
     */
    private static boolean acceptsEventStream(HttpExchange exchange)
    {
        String accept = exchange.getRequestHeaders().getFirst(HEADER_ACCEPT);
        return accept != null && accept.contains(MIME_EVENT_STREAM);
    }

    /**
     * Reads the request body.
     * <p>
     * Line by line, and the line breaks are dropped: JSON does not care, and the documents that arrive
     * here are JSON. There is no size limit, on purpose - a tool argument can be a whole BSL module.
     * </p>
     *
     * @param exchange the connection
     * @return the body, as one line of text
     * @throws IOException when the request never arrives in full
     */
    private static String readBody(HttpExchange exchange) throws IOException
    {
        return readBody(exchange.getRequestBody(), MAX_BODY_BYTES);
    }

    /**
     * Reads a request body, refusing one that goes past a limit.
     * <p>
     * The limit is on the bytes actually read, not on {@code Content-Length}. A request may arrive
     * without that header, may arrive chunked, and may declare a smaller number than it sends - so
     * the header decides nothing, and a reader that trusts it can still be handed a body of any
     * size. Counting while reading is what a limit has to mean.
     * </p>
     *
     * @param stream the request body
     * @param limit the most bytes that may be read
     * @return the body as text
     * @throws BodyTooLarge when the body goes past the limit
     * @throws IOException when the connection breaks
     */
    static String readBody(InputStream stream, long limit) throws IOException
    {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        byte[] buffer = new byte[BODY_CHUNK_BYTES];
        long total = 0;
        int read = stream.read(buffer);
        while (read >= 0)
        {
            total += read;
            if (total > limit)
            {
                throw new BodyTooLarge(limit);
            }
            collected.write(buffer, 0, read);
            read = stream.read(buffer);
        }
        return new String(collected.toByteArray(), StandardCharsets.UTF_8);
    }

    /** A request body past the limit. Carries the limit so the refusal can name it. */
    static final class BodyTooLarge
        extends IOException
    {
        private static final long serialVersionUID = 1L;

        private final long limit;

        BodyTooLarge(long limit)
        {
            super("the request body goes past " + limit + " bytes"); //$NON-NLS-1$ //$NON-NLS-2$
            this.limit = limit;
        }

        long limit()
        {
            return limit;
        }
    }

    /**
     * Masks the secrets in a request before it is written to the log.
     *
     * @param body the raw request
     * @return the request, with anything secret in it replaced
     */
    static String redactSecrets(String body)
    {
        if (body == null || body.isEmpty())
        {
            return body;
        }
        // Read the document before deciding what is secret in it. Matching the text as it arrived
        // misses a name spelt with an escape - "connection\u0053tring" is the same name once read -
        // and misses a value that is an object rather than a string. Both were found that way.
        try
        {
            com.google.gson.JsonElement parsed = com.google.gson.JsonParser.parseString(body);
            // Re-serialised only when something was replaced, so a request that carries no
            // secret is logged exactly as it arrived - which is what a malformed one is read for.
            return maskSecretsIn(parsed) ? parsed.toString() : body;
        }
        catch (RuntimeException notJson)
        {
            // A body that cannot be read cannot be known, and what cannot be known cannot be
            // masked. Three attempts to mask it by pattern each lost to a shape the pattern had
            // not been taught: a name written as an escape, a value that was an object, and both
            // in a body too broken to parse. Its length and the reason say a request arrived and
            // was refused, which is what this line is read for.
            return "<unparseable request, " + body.length() + " characters, not logged: " //$NON-NLS-1$ //$NON-NLS-2$
                + "what cannot be parsed cannot be masked>"; //$NON-NLS-1$
        }
    }

    /**
     * Replaces the value of every member that must not be logged, wherever it sits.
     *
     * @param element the document or a part of it.
     * @return whether anything was replaced
     */
    private static boolean maskSecretsIn(com.google.gson.JsonElement element)
    {
        boolean masked = false;
        if (element != null && element.isJsonObject())
        {
            com.google.gson.JsonObject object = element.getAsJsonObject();
            for (String name : new java.util.ArrayList<>(object.keySet()))
            {
                if (SECRET_MEMBERS.contains(name.toLowerCase(java.util.Locale.ROOT)))
                {
                    object.addProperty(name, "***"); //$NON-NLS-1$
                    masked = true;
                    continue;
                }
                masked |= maskSecretsIn(object.get(name));
            }
        }
        else if (element != null && element.isJsonArray())
        {
            for (com.google.gson.JsonElement item : element.getAsJsonArray())
            {
                masked |= maskSecretsIn(item);
            }
        }
        return masked;
    }

    /**
     * The member names whose values never reach the log, whatever shape they arrive in.
     * <p>
     * A connection string and a set of scenario-runner parameters are replaced whole rather than in
     * part. Both can carry a password under a name the platform chooses - Pwd, WSP, DBPwd, SPwd, or
     * one of Vanessa's own - and a mask that has to recognise which word is a secret fails the
     * first time another name appears; four appeared while this was being written. What is lost is
     * which infobase a call named; what is gained is that the log cannot carry a password at all.
     * </p>
     */
    private static final java.util.Set<String> SECRET_MEMBERS =
        java.util.Set.of("password", "additionalparameters", "connectionstring", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "vanessaparams", "scenariotext"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Reads the JSON-RPC id out of a request, without insisting that the request make sense.
     * <p>
     * A number comes back as a {@link Long}: it arrives as a floating-point value, and an id echoed
     * back as {@code 7.0} is not the id the client is waiting for.
     * </p>
     *
     * @param request the parsed request; may be <code>null</code>
     * @return the id, as a {@link String} or a {@link Long}, or <code>null</code> when there is none to
     *         be had
     */
    private static Object readRequestId(JsonObject request)
    {
        if (request == null)
        {
            return null;
        }
        JsonElement id = request.get(PARAM_ID);
        if (id == null || !id.isJsonPrimitive())
        {
            return null;
        }
        JsonPrimitive primitive = id.getAsJsonPrimitive();
        if (primitive.isString())
        {
            return primitive.getAsString();
        }
        if (!primitive.isNumber())
        {
            return null;
        }
        // Read from the text the client sent, not through a double: a whole number too
        // big for a double comes back as a neighbour of itself, and the answer would
        // then carry an id the client never used.
        try
        {
            return Long.valueOf(Long.parseLong(primitive.getAsString()));
        }
        catch (NumberFormatException notWhole)
        {
            return asRequestId(Double.valueOf(primitive.getAsDouble()));
        }
    }

    /**
     * The arguments of a tool call, as far as a decision made before the call needs them.
     * <p>
     * Only the primitives: the selector a facade routes by is a string, and nothing decided here
     * looks deeper. A call with no arguments gives an empty map rather than null, because the
     * facades read it without checking.
     * </p>
     *
     * @param request the parsed request
     * @return the arguments, never <code>null</code>
     */
    private static Map<String, String> readToolArguments(JsonObject request)
    {
        Map<String, String> arguments = new LinkedHashMap<>();
        if (request == null)
        {
            return arguments;
        }
        JsonElement params = request.get(PARAM_PARAMS);
        if (params == null || !params.isJsonObject())
        {
            return arguments;
        }
        JsonElement raw = params.getAsJsonObject().get("arguments"); //$NON-NLS-1$
        if (raw == null || !raw.isJsonObject())
        {
            return arguments;
        }
        for (Map.Entry<String, JsonElement> entry : raw.getAsJsonObject().entrySet())
        {
            JsonElement value = entry.getValue();
            if (value != null && value.isJsonPrimitive())
            {
                arguments.put(entry.getKey(), value.getAsString());
            }
        }
        return arguments;
    }

    /**
     * Reads the name of the tool being called, for the user to see in the status bar.
     *
     * @param request the parsed request; may be <code>null</code>
     * @return the tool name, or a stand-in when the request will not give one up
     */
    private static String readToolName(JsonObject request)
    {
        if (request == null)
        {
            return UNKNOWN_TOOL;
        }
        JsonElement params = request.get(PARAM_PARAMS);
        if (params == null || !params.isJsonObject())
        {
            return UNKNOWN_TOOL;
        }
        JsonElement name = params.getAsJsonObject().get(PARAM_NAME);
        if (name == null || !name.isJsonPrimitive())
        {
            return UNKNOWN_TOOL;
        }
        return name.getAsString();
    }

    /**
     * Parses a request far enough to look at it, and no further.
     * <p>
     * Nothing here may abort a request: this reading of the document is only for the status bar's
     * benefit, and the protocol layer will parse it properly - and complain properly - a moment later.
     * </p>
     *
     * @param body the raw request
     * @return the document, or <code>null</code> when it is not one
     */
    private static JsonObject asJsonObject(String body)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not read the header of an MCP tool call: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Sends a JSON document.
     *
     * @param exchange the connection
     * @param status the HTTP status
     * @param body the document
     * @throws IOException when the connection breaks
     */
    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException
    {
        exchange.getResponseHeaders().add(HEADER_CONTENT_TYPE, MIME_JSON);
        sendBody(exchange, status, body);
    }

    /**
     * Sends a body of known length.
     *
     * @param exchange the connection
     * @param status the HTTP status
     * @param body the body
     * @throws IOException when the connection breaks
     */
    private static void sendBody(HttpExchange exchange, int status, String body) throws IOException
    {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody())
        {
            out.write(bytes);
        }
    }

    /**
     * Sends headers and nothing else.
     *
     * @param exchange the connection
     * @param status the HTTP status
     * @throws IOException when the connection breaks
     */
    private static void sendNoBody(HttpExchange exchange, int status) throws IOException
    {
        exchange.sendResponseHeaders(status, NO_BODY);
    }

    /**
     * Quotes a method name, so that it can be looked for in a raw document.
     *
     * @param method the JSON-RPC method name
     * @return the name with its quotes around it
     */
    private static String quoted(String method)
    {
        return "\"" + method + "\""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Cuts a document down to something worth putting in a log.
     *
     * @param text the document; may be <code>null</code>
     * @return its beginning
     */
    private static String truncate(String text)
    {
        if (text == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (text.length() <= LOG_PREFIX_LIMIT)
        {
            return text;
        }
        return text.substring(0, LOG_PREFIX_LIMIT) + "..."; //$NON-NLS-1$
    }
}
