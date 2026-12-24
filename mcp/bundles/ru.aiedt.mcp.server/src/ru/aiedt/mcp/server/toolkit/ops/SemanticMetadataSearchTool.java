/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.PendingExecutor;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ResponseCap;
import ru.aiedt.mcp.server.support.ToolCallScope;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.ToolResult;

/** EDT-backed lexical search over metadata names, synonyms and comments. */
public class SemanticMetadataSearchTool implements IMcpTool
{
    public static final String NAME = "semantic_metadata_search"; //$NON-NLS-1$
    // Leave time for worker cleanup and serialization before the normal 30 s Pending soft wait.
    private static final long BUDGET_MS = PendingExecutor.DEFAULT_SOFT_TIMEOUT_MS - 5_000L;
    private static final int DEFAULT_LIMIT = 50;

    @FunctionalInterface
    interface NativeSearch
    {
        String run(IProject project, List<String> patterns, MetadataSearchResults results, EdtMetadataSearch.Monitor monitor)
            throws EdtMetadataSearch.Unavailable;
    }

    @FunctionalInterface
    interface TopLevelSearch
    {
        void run(MetadataSearchResults results, EdtMetadataSearch.Monitor monitor);
    }

    private final NativeSearch nativeSearch;

    public SemanticMetadataSearchTool()
    {
        this(EdtMetadataSearch::search);
    }

    SemanticMetadataSearchTool(NativeSearch nativeSearch)
    {
        this.nativeSearch = nativeSearch;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Alias of insights operation=semantic_metadata_search. Find metadata objects and nested elements."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "EDT project name.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("query", "All words in any order; | separates alternatives.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("metadataType", "Owner type (English or Russian).") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("limit", "Maximum rows (default 50, cap 100).") //$NON-NLS-1$ //$NON-NLS-2$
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
        String query = JsonUtils.extractStringArgument(params, "query"); //$NON-NLS-1$
        String metadataType = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        Integer limit = JsonUtils.extractIntegerArgument(params, "limit"); //$NON-NLS-1$
        if (projectName == null || projectName.isBlank() || query == null || query.isBlank())
        {
            return ToolResult.error("projectName and query are required.").toJson(); //$NON-NLS-1$
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        try
        {
            return render(search(project, (results, monitor) -> {
                Activator activator = Activator.getDefault();
                IBmModelManager manager = activator == null ? null : activator.getBmModelManager();
                readTopLevel(manager == null ? null : manager.getModel(project), results, monitor);
            }, query, metadataType, limit != null && limit > 0 ? limit : DEFAULT_LIMIT));
        }
        catch (IllegalArgumentException ex)
        {
            return ToolResult.error(ex.getMessage()).toJson();
        }
    }

    static String render(Map<String, Object> answer)
    {
        Object stop = answer.get("stopReason"); //$NON-NLS-1$
        if ("edtSearchBusy".equals(stop)) //$NON-NLS-1$
        {
            return ToolResult.error("An EDT metadata search is still running. Try again after it stops.") //$NON-NLS-1$
                .put("errorCode", stop).toJson(); //$NON-NLS-1$
        }
        if ("edtProjectLoading".equals(stop)) //$NON-NLS-1$
        {
            return ToolResult.error("EDT's metadata search service is not ready for this project. If EDT is still " //$NON-NLS-1$
                + "loading it, retry in a minute. If the refusal persists, check the project's state.") //$NON-NLS-1$
                .put("errorCode", stop).toJson(); //$NON-NLS-1$
        }
        return fitResponse(answer);
    }

    Map<String, Object> search(IProject project, TopLevelSearch fallback, String original, String metadataType, int limit)
    {
        String ownerType = null;
        if (metadataType != null && !metadataType.isBlank())
        {
            ownerType = MetadataTypeCatalog.toEnglishSingular(metadataType.strip());
            if (ownerType == null)
            {
                throw new IllegalArgumentException("Unknown metadataType: " + metadataType); //$NON-NLS-1$
            }
        }
        var query = MetadataSearchQuery.parse(original);
        var results = new MetadataSearchResults(query, ownerType, limit);
        var monitor = monitor();
        if (monitor.isCanceled())
        {
            return results.finish(original, null, monitor.reason());
        }
        try
        {
            String stop = nativeSearch.run(project, query.nativePatterns(), results, monitor);
            return results.finish(original, null, stop);
        }
        catch (EdtMetadataSearch.Unavailable ex)
        {
            // Do not turn a deadline/withdrawal into a new scan. The same budget covers both paths.
            if (monitor.isCanceled())
            {
                return results.finish(original, null, monitor.reason());
            }
            var topLevel = new MetadataSearchResults(query, ownerType, limit);
            var outcome = EdtMetadataSearch.run(monitor, () -> fallback.run(topLevel, monitor));
            String stop = outcome.stopReason();
            if (outcome.failure() != null && stop == null)
            {
                Activator.logDebug("Top-level metadata scan stopped: " + outcome.failure().getClass().getName()); //$NON-NLS-1$
                stop = "topLevelScanFailed"; //$NON-NLS-1$
            }
            return topLevel.finish(original, ex.getMessage(), stop);
        }
    }

    private static EdtMetadataSearch.Monitor monitor()
    {
        return new EdtMetadataSearch.Monitor(System::nanoTime, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BUDGET_MS));
    }

    static Map<String, Object> searchBody(Configuration cfg, String query, String englishType, int max)
    {
        return fallback(cfg, new MetadataSearchResults(MetadataSearchQuery.parse(query), englishType, max), query,
            "searchApiUnavailable", monitor()); //$NON-NLS-1$
    }

    private static Map<String, Object> fallback(Configuration cfg, MetadataSearchResults results,
        String query, String reason, EdtMetadataSearch.Monitor monitor)
    {
        try
        {
            scanTopLevel(cfg, results, monitor, null);
        }
        catch (OperationCanceledException ex)
        {
            monitor.setCanceled(true);
        }
        catch (RuntimeException | LinkageError ex)
        {
            Activator.logDebug("Top-level metadata scan stopped: " + ex.getClass().getName()); //$NON-NLS-1$
            monitor.stop("topLevelScanFailed"); //$NON-NLS-1$
        }
        return results.finish(query, reason, monitor.reason());
    }

    static void readTopLevel(IBmModel model, MetadataSearchResults results, EdtMetadataSearch.Monitor monitor)
    {
        if (monitor.isCanceled())
        {
            return;
        }
        if (model == null || model.isDisposed())
        {
            monitor.stop("configurationUnavailable"); //$NON-NLS-1$
            return;
        }
        model.executeReadonlyTask(new AbstractBmTask<Void>("insights.semantic_metadata_search") //$NON-NLS-1$
        {
            @Override
            public Void execute(IBmTransaction tx, IProgressMonitor progress)
            {
                // The selected project owns this root; a configuration provider can follow the
                // parent of an external-object project. No BM object leaves this task.
                if (!stopped(monitor, progress))
                {
                    var root = tx.getTopObjectByFqn("Configuration"); //$NON-NLS-1$
                    scanTopLevel(root instanceof Configuration cfg ? cfg : null, results, monitor, progress);
                }
                return null;
            }
        });
    }

    private static boolean stopped(EdtMetadataSearch.Monitor monitor, IProgressMonitor progress)
    {
        if (progress != null && progress.isCanceled())
        {
            monitor.setCanceled(true);
        }
        return monitor.isCanceled();
    }

    private static void scanTopLevel(Configuration cfg, MetadataSearchResults results, EdtMetadataSearch.Monitor monitor,
        IProgressMonitor progress)
    {
        if (cfg == null)
        {
            monitor.stop("configurationUnavailable"); //$NON-NLS-1$
            return;
        }
        for (EReference ref : cfg.eClass().getEAllReferences())
        {
            if (stopped(monitor, progress))
            {
                return;
            }
            if (!(cfg.eGet(ref) instanceof List<?> list))
            {
                continue;
            }
            for (Object item : list)
            {
                if (stopped(monitor, progress))
                {
                    return;
                }
                if (item instanceof MdObject md)
                {
                    results.accept(MetadataSearchResults.topLevel(md));
                    if (results.atCapacity())
                    {
                        monitor.stop("resultCapacity"); //$NON-NLS-1$
                    }
                }
            }
        }
    }

    private static String fitResponse(Map<String, Object> answer)
    {
        ToolCallScope scope = ToolCallScope.current();
        Activator activator = Activator.getDefault();
        int cap = ResponseCap.applyCeiling(scope != null && scope.responseByteLimit() != ToolCallScope.UNSET
            ? scope.responseByteLimit() : activator == null ? PrefKeys.DEFAULT_MAX_RESPONSE_BYTES
                : activator.getPreferenceStore().getInt(PrefKeys.PREF_MAX_RESPONSE_BYTES));
        List<?> rows = (List<?>)answer.get("results"); //$NON-NLS-1$
        for (int end = rows.size(); end >= 0; end--)
        {
            if (end != rows.size())
            {
                answer.put("results", rows.subList(0, end)); //$NON-NLS-1$
                answer.put("truncated", true); //$NON-NLS-1$
            }
            String json = ToolResult.success().put("semanticMetadataSearch", answer).toJson(); //$NON-NLS-1$
            if (!ResponseCap.exceeds(json, cap))
            {
                return json;
            }
        }
        return ToolResult.error("Response byte limit is too small for the metadata search summary.").toJson(); //$NON-NLS-1$
    }
}
