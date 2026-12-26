/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.BmCommonModuleGuards;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.SubscriptionSourceMatch;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.WatchForCancel;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.ToolResult;

/** Internal delegate of {@code insights}; not registered as a standalone MCP tool. */
final class SubscriptionHandlersTool implements IMcpTool
{
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;
    private static final long SCAN_NANOS = TimeUnit.SECONDS.toNanos(20);

    @Override
    public String getName()
    {
        return "subscription_handlers"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Find declared event subscriptions for one metadata object in the selected project."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Open EDT project; only its configuration is read.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("objectFqn", "Top-level metadata address, e.g. Catalog.Products; English or Russian kind.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("event", "Platform event token or known Russian name; omit for all events.") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("limit", "Maximum entries per list, default 50, capped at 200.") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isBlank())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        String fqn = JsonUtils.extractStringArgument(params, "objectFqn"); //$NON-NLS-1$
        String[] parts = fqn == null ? new String[0] : fqn.strip().split("\\.", -1); //$NON-NLS-1$
        String kind = parts.length == 2 ? MetadataTypeCatalog.toEnglishSingular(parts[0]) : null;
        if (kind == null || parts[1].isBlank())
        {
            return ToolResult.error("objectFqn must be a top-level metadata address, e.g. Catalog.Products").toJson(); //$NON-NLS-1$
        }
        String event = JsonUtils.extractStringArgument(params, "event"); //$NON-NLS-1$
        int askedLimit = JsonUtils.extractIntArgument(params, "limit", DEFAULT_LIMIT); //$NON-NLS-1$
        if (askedLimit < 1)
        {
            return ToolResult.error("limit must be positive").toJson(); //$NON-NLS-1$
        }
        int limit = Math.min(askedLimit, MAX_LIMIT);
        try
        {
            IProject project = ProjectResolver.resolve(projectName.strip());
            if (project == null)
            {
                return ProjectResolver.notFound(projectName.strip()).toJson();
            }
            Activator activator = Activator.getDefault();
            IBmModelManager manager = activator == null ? null : activator.getBmModelManager();
            IBmModel model = manager == null ? null : manager.getModel(project);
            if (model == null)
            {
                return ToolResult.error("BM model is not available for project " + project.getName()).toJson(); //$NON-NLS-1$
            }
            boolean extension = BmCommonModuleGuards.isExtensionProject(project);
            WatchForCancel watch = WatchForCancel.begin();
            long deadline = System.nanoTime() + SCAN_NANOS;
            Supplier<String> stop = () -> watch.raised() ? "cancelled" //$NON-NLS-1$
                : System.nanoTime() - deadline >= 0 ? "timeBudget" : null; //$NON-NLS-1$
            Snapshot snapshot = model.executeReadonlyTask(new AbstractBmTask<Snapshot>("insights.subscription_handlers") //$NON-NLS-1$
            {
                @Override
                public Snapshot execute(IBmTransaction tx, IProgressMonitor monitor)
                {
                    Supplier<String> check = () -> monitor.isCanceled() ? "cancelled" : stop.get(); //$NON-NLS-1$
                    String stopped = check.get();
                    if (stopped != null)
                    {
                        return Snapshot.stopped(kind, parts[1], stopped);
                    }
                    // Read the root of this transaction. The configuration provider can follow the
                    // parent of an external-object project, which would violate project scope here.
                    if (!(tx.getTopObjectByFqn("Configuration") instanceof Configuration configuration)) //$NON-NLS-1$
                    {
                        return null;
                    }
                    return scan(configuration, kind, parts[1], event, limit, check);
                }
            });
            if (snapshot == null)
            {
                return ToolResult.error("Configuration is not available for project " + project.getName()).toJson(); //$NON-NLS-1$
            }
            return answer(project.getName(), extension, limit, snapshot);
        }
        catch (OperationCanceledException cancel)
        {
            return answer(projectName, false, limit, Snapshot.stopped(kind, parts[1], "cancelled")); //$NON-NLS-1$
        }
        catch (RuntimeException failure)
        {
            Activator.logError("Could not read event subscriptions", failure); //$NON-NLS-1$
            return ToolResult.error("Could not read event subscriptions: " + TextSuggest.safeMessage(failure)).toJson(); //$NON-NLS-1$
        }
    }

    static Snapshot scan(Configuration config, String kind, String name, String event, int limit, Supplier<String> check)
    {
        String stopped = check.get();
        if (stopped != null)
        {
            return Snapshot.stopped(kind, name, stopped);
        }
        var object = MetadataTypeCatalog.findObject(config, kind, name);
        stopped = check.get();
        if (stopped != null)
        {
            return Snapshot.stopped(kind, name, stopped);
        }
        return new Snapshot(kind + "." + (object == null ? name : object.getName()), object == null ? null //$NON-NLS-1$
            : SubscriptionSourceMatch.match(config, kind, object.getName(), event, limit, check));
    }

    record Snapshot(String object, SubscriptionSourceMatch.Result result)
    {
        private static Snapshot stopped(String kind, String name, String stopped)
        {
            return new Snapshot(kind + "." + name, //$NON-NLS-1$
                new SubscriptionSourceMatch.Result(List.of(), List.of(), 0, 0, 0, stopped, null));
        }
    }

    static String answer(String project, boolean extension, int limit, Snapshot snapshot)
    {
        var result = snapshot.result();
        if (result == null)
        {
            return ToolResult.error("Metadata object not found: " + snapshot.object()).toJson(); //$NON-NLS-1$
        }
        // Dictionaries are in first-use order. IDs are zero-based; only the shown rows consume them.
        Map<Map<String, String>, Integer> handlers = new LinkedHashMap<>();
        Map<SubscriptionSourceMatch.Reason, Integer> reasons = new LinkedHashMap<>();
        List<Map<String, Object>> matches = new ArrayList<>();
        for (var match : result.matches())
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("subscription", match.subscription()); //$NON-NLS-1$
            if (match.event() != null && !match.event().isBlank())
            {
                row.put("event", match.event()); //$NON-NLS-1$
            }
            if (match.missingEvent())
            {
                row.put("missingEvent", true); //$NON-NLS-1$
            }
            Map<String, String> handler = declaredHandler(match.handler(), match.handlerUnreadable());
            row.put("handler", handlers.computeIfAbsent(handler, key -> handlers.size())); //$NON-NLS-1$
            row.put("reasons", match.reasons().stream().map(reason -> //$NON-NLS-1$
                reasons.computeIfAbsent(reason, key -> reasons.size())).toList());
            if (!match.issues().isEmpty())
            {
                row.put("unreadSource", match.issues()); //$NON-NLS-1$
            }
            if (!match.unsupportedSourceTypes().isEmpty())
            {
                row.put("unsupportedSourceTypes", match.unsupportedSourceTypes()); //$NON-NLS-1$
            }
            matches.add(row);
        }
        var declarations = reasons.keySet().stream().map(reason -> reason.definedTypes().isEmpty()
            ? Map.of("kind", reason.kind(), "sourceType", reason.sourceType()) //$NON-NLS-1$ //$NON-NLS-2$
            : Map.of("kind", reason.kind(), "sourceType", reason.sourceType(), "definedTypes", reason.definedTypes())) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .toList();
        ToolResult answer = ToolResult.success().put("projectName", project).put("objectFqn", snapshot.object()) //$NON-NLS-1$ //$NON-NLS-2$
            .put("limit", limit).put("countsComplete", result.countsComplete()).put("truncated", result.truncated()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("matchCount", result.matchCount()).put("unresolvedCount", result.unresolvedCount()) //$NON-NLS-1$ //$NON-NLS-2$
            .put("partialMatchCount", result.partialMatchCount()).put("handlerVerification", "notChecked") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("handlers", new ArrayList<>(handlers.keySet())).put("reasons", declarations) //$NON-NLS-1$ //$NON-NLS-2$
            .put("matches", matches).put("unresolved", result.unresolved().stream().map(item -> { //$NON-NLS-1$ //$NON-NLS-2$
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("subscription", item.subscription()); //$NON-NLS-1$
                if (item.event() != null && !item.event().isBlank())
                {
                    row.put("event", item.event()); //$NON-NLS-1$
                }
                if (item.missingEvent())
                {
                    row.put("missingEvent", true); //$NON-NLS-1$
                }
                if (!item.issues().isEmpty())
                {
                    row.put("issues", item.issues()); //$NON-NLS-1$
                }
                if (!item.unsupportedSourceTypes().isEmpty())
                {
                    row.put("unsupportedSourceTypes", item.unsupportedSourceTypes()); //$NON-NLS-1$
                }
                return row;
            }).toList());
        if (result.stopped() != null)
        {
            answer.put("stopped", result.stopped()); //$NON-NLS-1$
        }
        if (result.undeclaredEventSuggestions() != null)
        {
            answer.put("eventDeclared", false).put("declaredEvents", result.undeclaredEventSuggestions()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (extension)
        {
            answer.put("baseConfigurationScanned", false); //$NON-NLS-1$
        }
        return answer.toJson();
    }

    private static Map<String, String> declaredHandler(String handler, boolean unreadable)
    {
        if (handler == null || handler.isBlank())
        {
            return Map.of("status", unreadable ? "unreadable" : "missing"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        int dot = handler.lastIndexOf('.');
        if (dot <= 0 || dot == handler.length() - 1)
        {
            return Map.of("declared", handler, "status", "unparsed"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        Map<String, String> declaration = new LinkedHashMap<>();
        declaration.put("module", handler.substring(0, dot)); //$NON-NLS-1$
        declaration.put("method", handler.substring(dot + 1)); //$NON-NLS-1$
        return declaration;
    }
}
