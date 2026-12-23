/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.SubscriptionSourceMatch;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.support.FacadeHelpSearch;
import ru.aiedt.mcp.server.support.FacadeParameterHelp;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;

/**
 * Unified configuration-insight facade with ten operations.
 *
 * <p>Collapses the analysis and reporting tools under one name:
 * <ul>
 *   <li>{@code project_metrics} - LOC, methods, modules and technical-debt metrics for a
 *       project or subsystem (delegates to {@link ProjectMetricsTool})</li>
 *   <li>{@code dependency_graph} - BFS dependency graph between metadata objects or modules
 *       (delegates to {@link DependencyGraphTool})</li>
 *   <li>{@code compare_configurations} - diff two projects or two Designer-XML exports
 *       (delegates to {@link CompareConfigurationsTool})</li>
 *   <li>{@code compare_three_way} - a project against a new delivery and the delivery both
 *       came from; writes into the project when its intent is not REPORT
 *       (delegates to {@link ThreeWayComparisonTool})</li>
 *   <li>{@code detect_query_anti_patterns} - scan queries for known performance
 *       anti-patterns (delegates to {@link DetectQueryAntiPatternsTool})</li>
 *   <li>{@code generate_health_snapshot} - composite errors+metadata+metrics+anti-patterns
 *       snapshot in one call (delegates to {@link GenerateHealthSnapshotTool})</li>
 *   <li>{@code impact_analysis} - blast-radius analysis before a destructive change
 *       (delegates to {@link ImpactAnalysisTool})</li>
 *   <li>{@code object_summary} - metadata+modules+methods summary for one object
 *       (delegates to {@link ObjectSummaryTool})</li>
 *   <li>{@code describe_db_tables} - the database tables one object turns into and the fields
 *       of each (delegates to {@link DbTablesReader})</li>
 *   <li>{@code semantic_metadata_search} - free-text search over object names, synonyms
 *       and comments (delegates to {@link SemanticMetadataSearchTool})</li>
 *   <li>{@code help} - the catalog, the operation picker, and the parameters of one
 *       operation under {@code topic=<operation>}</li>
 * </ul>
 *
 * <p>Each operation routes to its standalone tool unchanged - params pass through as-is,
 * and the standalone tools stay registered for back-compat. Every absorbed standalone
 * answers as JSON except impact_analysis (MARKDOWN); this facade always answers as
 * MARKDOWN, the safest wrapper: it carries any string body regardless of the routed
 * tool's own native response type. An agent that needs a JSON-typed result
 * (structuredContent) should call the standalone directly - the same tradeoff
 * {@code code_search} and the other facades accept. Every operation reads only, with one
 * exception: {@code compare_three_way} writes into the project when its intent is anything but
 * REPORT, and that path asks {@code ToolGate} before it does.
 */
public class InsightsFacadeTool implements IMcpTool
{
    public static final String NAME = "insights"; //$NON-NLS-1$

    private static final Map<String, String> OPS = buildOpsCatalog();

    private static final Map<String, Supplier<IMcpTool>> DESCRIBED = buildDescribed();

    /**
     * Which combination of scope and selectors is a walk and which is a refusal. The schema
     * keeps one sentence per parameter; {@code operation=help topic=} the operation returns these.
     */
    private static final Map<String, Map<String, String>> NARROWING_RULES = buildNarrowingRules();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Configuration insight and analysis. Every operation reads only, except " //$NON-NLS-1$
            + "compare_three_way with an intent other than REPORT, which writes into the " //$NON-NLS-1$
            + "project and is refused under a preset without write rights."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", //$NON-NLS-1$
                "project_metrics / dependency_graph / compare_configurations / " //$NON-NLS-1$
                    + "compare_three_way / detect_query_anti_patterns / generate_health_snapshot " //$NON-NLS-1$
                    + "/ impact_analysis / object_summary / describe_db_tables / " //$NON-NLS-1$
                    + "semantic_metadata_search / help (snake_case canonical; camelCase like " //$NON-NLS-1$
                    + "projectMetrics also accepted). help topic=<operation> answers what that " //$NON-NLS-1$
                    + "operation takes.", true) //$NON-NLS-1$
            .stringProperty("topic", //$NON-NLS-1$
                "Help topic when operation=help. Without topic - lists all operations with " //$NON-NLS-1$
                    + "one-line summaries.") //$NON-NLS-1$
            .stringProperty("find", FacadeHelpSearch.FIND_DESCRIPTION)
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name; compare_configurations mode=files: the path of the first " //$NON-NLS-1$
                    + "export.") //$NON-NLS-1$
            .stringProperty("objectFqn", //$NON-NLS-1$
                "FQN of the object in question, e.g. 'Catalog.Products'.") //$NON-NLS-1$
            .stringProperty("scope", //$NON-NLS-1$
                "project_metrics: project / subsystem (default project). dependency_graph: " //$NON-NLS-1$
                    + "project / subsystem / object / module. " //$NON-NLS-1$
                    + "detect_query_anti_patterns: project / module / method (default project). " //$NON-NLS-1$
                    + "compare_configurations: project / objectFqn (default project).") //$NON-NLS-1$
            .stringProperty("subsystemName", //$NON-NLS-1$
                "Subsystem name when scope=subsystem (project_metrics, dependency_graph).") //$NON-NLS-1$
            .stringProperty("moduleFqn", //$NON-NLS-1$
                "Module FQN when scope=module (dependency_graph) or scope=module/method " //$NON-NLS-1$
                    + "(detect_query_anti_patterns).") //$NON-NLS-1$
            .stringProperty("methodName", //$NON-NLS-1$
                "detect_query_anti_patterns: method inside moduleFqn.") //$NON-NLS-1$
            .stringProperty("level", //$NON-NLS-1$
                "dependency_graph: node kind - metadata / modules / mixed (default metadata). " //$NON-NLS-1$
                    + "compare_configurations: diff granularity - object / attribute / module " //$NON-NLS-1$
                    + "/ template (default object); attribute needs mode=projects.") //$NON-NLS-1$
            .integerProperty("depth", //$NON-NLS-1$
                "dependency_graph: BFS depth, 1-5 (default 2).") //$NON-NLS-1$
            .stringProperty("direction", //$NON-NLS-1$
                "dependency_graph: in / out / both (default both).") //$NON-NLS-1$
            .stringProperty("edgeKinds", //$NON-NLS-1$
                "dependency_graph: via values to keep, comma-separated or a JSON array; " //$NON-NLS-1$
                    + "omit or an empty list to keep every kind.") //$NON-NLS-1$
            .integerProperty("maxNodes", //$NON-NLS-1$
                "dependency_graph: node cap, default 200, at most 2000.") //$NON-NLS-1$
            .integerProperty("maxEdges", //$NON-NLS-1$
                "dependency_graph: edge cap, default 500, at most 5000.") //$NON-NLS-1$
            .stringProperty("mode", //$NON-NLS-1$
                "compare_configurations: projects / files, required. The answer's failed / " //$NON-NLS-1$
                    + "failedCount name what the comparison could not read.") //$NON-NLS-1$
            .stringProperty("target", //$NON-NLS-1$
                "compare_configurations: mode=projects - the second project's name; " //$NON-NLS-1$
                    + "mode=files - the path to the second export.") //$NON-NLS-1$
            .stringProperty("otherPath", //$NON-NLS-1$
                "compare_three_way: directory holding the configuration to compare against " //$NON-NLS-1$
                    + "(OTHER).") //$NON-NLS-1$
            .booleanProperty("showRenames", //$NON-NLS-1$
                "compare_configurations: detect renames via structural similarity (default " //$NON-NLS-1$
                    + "true).") //$NON-NLS-1$
            .stringProperty("severity_filter", //$NON-NLS-1$
                "detect_query_anti_patterns: info / warning / error / all (default " //$NON-NLS-1$
                    + "warning).") //$NON-NLS-1$
            .stringProperty("rules", //$NON-NLS-1$
                "detect_query_anti_patterns: comma-separated rule names (default all): " //$NON-NLS-1$
                    + "SELECT_STAR, NO_WHERE_ON_LARGE_TABLE, VIRTUAL_TABLE_PARAMS, " //$NON-NLS-1$
                    + "CROSS_JOIN_NO_CONDITION, NESTED_QUERY_DEPTH, SUBQUERY_IN_SELECT, " //$NON-NLS-1$
                    + "QUERY_IN_LOOP.") //$NON-NLS-1$
            .booleanProperty("includeAntiPatterns", //$NON-NLS-1$
                "generate_health_snapshot: include the anti-pattern scan, slower (default " //$NON-NLS-1$
                    + "true).") //$NON-NLS-1$
            .booleanProperty("includeMetrics", //$NON-NLS-1$
                "generate_health_snapshot: include LOC/methods/modules metrics, slower " //$NON-NLS-1$
                    + "(default true).") //$NON-NLS-1$
            .booleanProperty("includeMetadata", //$NON-NLS-1$
                "generate_health_snapshot: include metadata object counts per type (default " //$NON-NLS-1$
                    + "true).") //$NON-NLS-1$
            .booleanProperty("includeErrors", //$NON-NLS-1$
                "generate_health_snapshot: include the errors/warnings summary (default " //$NON-NLS-1$
                    + "true). object_summary: run get_project_errors to count validation " //$NON-NLS-1$
                    + "problems (default true).") //$NON-NLS-1$
            .stringProperty("action", //$NON-NLS-1$
                "impact_analysis: planned action - delete / rename / modify; influences " //$NON-NLS-1$
                    + "the recommendation text only.") //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "impact_analysis: maximum references per category (default 100). " //$NON-NLS-1$
                    + "semantic_metadata_search: maximum results (default 50).") //$NON-NLS-1$
            .booleanProperty("skipBsl", //$NON-NLS-1$
                "impact_analysis: skip BSL code references, metadata back-references only " //$NON-NLS-1$
                    + "(default false).") //$NON-NLS-1$
            .booleanProperty("includeReferences", //$NON-NLS-1$
                "object_summary: run find_references (skipBsl=true) to count metadata " //$NON-NLS-1$
                    + "back-references (default true).") //$NON-NLS-1$
            .booleanProperty("includeFields", //$NON-NLS-1$
                "describe_db_tables: include the fields and virtual-table parameters " //$NON-NLS-1$
                    + "(default true).") //$NON-NLS-1$
            .stringProperty("query", //$NON-NLS-1$
                "semantic_metadata_search: free-text query, matched case-insensitively " //$NON-NLS-1$
                    + "against name, synonym and comment.") //$NON-NLS-1$
            .stringProperty("metadataType", //$NON-NLS-1$
                "semantic_metadata_search: optional filter by type - English singular " //$NON-NLS-1$
                    + "(Catalog, Document) or Russian equivalent.") //$NON-NLS-1$
            .stringProperty("format", //$NON-NLS-1$
                "project_metrics, compare_configurations and detect_query_anti_patterns: " //$NON-NLS-1$
                    + "json (default) or markdown. dependency_graph: json (default) / " //$NON-NLS-1$
                    + "mermaid / plantuml / dot.") //$NON-NLS-1$
            .booleanProperty("includeDebtList", //$NON-NLS-1$
                "project_metrics: include the detailed debt items list with file:line " //$NON-NLS-1$
                    + "(default false).") //$NON-NLS-1$
            .integerProperty("timeoutSeconds", //$NON-NLS-1$
                "project_metrics: timeout cap in seconds (default 60).") //$NON-NLS-1$
            // compare_three_way reads these and the facade did not advertise them, which under the
            // default preset - where the facade is what a client sees - made the merge undiscoverable
            // through the only surface it has. Found by the operation-parameter map, which is what
            // that map is for.
            .stringProperty("ancestorPath", //$NON-NLS-1$
                "compare_three_way: directory holding the delivery both sides came from. Omit for " //$NON-NLS-1$
                    + "a two-sided comparison.") //$NON-NLS-1$
            .stringProperty("parentId", //$NON-NLS-1$
                "compare_three_way: which vendor configuration of the project the " //$NON-NLS-1$
                    + "deliveries are measured against, by id or by name.") //$NON-NLS-1$
            .stringProperty("decisions", //$NON-NLS-1$
                "compare_three_way: what to do with individual objects, as a JSON array of " //$NON-NLS-1$
                    + "{\"object\":\"...\",\"rule\":\"...\"}.") //$NON-NLS-1$
            .stringProperty("decisionsPath", //$NON-NLS-1$
                "compare_three_way: where to write the recorded decisions. Must end in .zip.") //$NON-NLS-1$
            .stringProperty("decisionsFrom", //$NON-NLS-1$
                "compare_three_way: a settings file (.zip) written earlier whose decisions and " //$NON-NLS-1$
                    + "hand-made object correspondences are applied to this comparison.") //$NON-NLS-1$
            .stringProperty("intent", //$NON-NLS-1$
                "compare_three_way: REPORT (default) reads and changes nothing; MERGE applies the " //$NON-NLS-1$
                    + "decisions to the project - IRREVERSIBLE; a restore point of the project files " //$NON-NLS-1$
                    + "is taken first and git restore_merge_point puts them back without rolling " //$NON-NLS-1$
                    + "back the infobase. MERGE_IGNORING_PROBLEMS proceeds past a problem the " //$NON-NLS-1$
                    + "environment called blocking.") //$NON-NLS-1$
            .stringProperty("changedBy", //$NON-NLS-1$
                "compare_three_way: list only objects with this attribution - OURS, VENDOR, BOTH " //$NON-NLS-1$
                    + "or UNKNOWN; the counts always cover everything.") //$NON-NLS-1$
            .stringProperty("type", //$NON-NLS-1$
                "compare_three_way: list only objects of this metadata type (Catalog, Document).") //$NON-NLS-1$
            .booleanProperty("oneSided", //$NON-NLS-1$
                "compare_three_way: true lists only objects present on one side, false only those " //$NON-NLS-1$
                    + "present on both.") //$NON-NLS-1$
            .booleanProperty("mustBeMergedOnly", //$NON-NLS-1$
                "compare_three_way: list only objects the environment says must take part in a " //$NON-NLS-1$
                    + "merge.") //$NON-NLS-1$
            .integerProperty("offset", //$NON-NLS-1$
                "compare_three_way: how many matching objects to skip.") //$NON-NLS-1$
            .integerProperty("sectionsOffset", //$NON-NLS-1$
                "compare_three_way: module pieces to skip in sections.") //$NON-NLS-1$
            .booleanProperty("ignoreOriginMismatch", //$NON-NLS-1$
                "compare_three_way: compare the sides even when they do not identify as " //$NON-NLS-1$
                    + "the same configuration in different versions.") //$NON-NLS-1$
            .stringProperty("report", //$NON-NLS-1$
                "compare_three_way: assemble the answer into one document - the sides, what " //$NON-NLS-1$
                    + "moved and on whose side, what an update overwrites, the conflicts, the " //$NON-NLS-1$
                    + "support state, and what the run did NOT check. summary or full.") //$NON-NLS-1$
            .booleanProperty("methodLevel", //$NON-NLS-1$
                "compare_three_way: look inside modules - a change comes back named by " //$NON-NLS-1$
                    + "the method it is in (CommonModule.X.Module.MethodName) with its own " //$NON-NLS-1$
                    + "attribution, and a decision can be addressed at one method without " //$NON-NLS-1$
                    + "touching its neighbours.") //$NON-NLS-1$
            .booleanProperty("closeSession", //$NON-NLS-1$
                "compare_three_way: close the comparison after answering instead of " //$NON-NLS-1$
                    + "keeping it open for the next page.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String operation = JsonUtils.extractStringArgument(params, "operation"); //$NON-NLS-1$
        if (operation == null || operation.isBlank())
        {
            return ToolResult.error("operation is required. Allowed: project_metrics / " //$NON-NLS-1$
                + "dependency_graph / compare_configurations / compare_three_way / " //$NON-NLS-1$
                + "detect_query_anti_patterns / " //$NON-NLS-1$
                + "generate_health_snapshot / impact_analysis / object_summary / " //$NON-NLS-1$
                + "describe_db_tables / semantic_metadata_search / subscription_handlers / " //$NON-NLS-1$
                + "help.").toJson(); //$NON-NLS-1$
        }
        operation = JsonUtils.normalizeOperationToken(operation);
        if ("help".equals(operation)) //$NON-NLS-1$
        {
            return buildHelp(JsonUtils.extractStringArgument(params, "topic"), //$NON-NLS-1$
                JsonUtils.extractStringArgument(params, "find"), getInputSchema()); //$NON-NLS-1$
        }
        if (!OPS.containsKey(operation))
        {
            return ToolResult.error("Unknown operation '" + operation + "'." //$NON-NLS-1$ //$NON-NLS-2$
                + FacadeHelpSearch.closestMatches(operation, OPS.keySet(),
                    FacadeHelpSearch.describe(buildHelp(null, null, getInputSchema())))
                + "\n\nAllowed: " + String.join(" / ", OPS.keySet()) //$NON-NLS-1$ //$NON-NLS-2$
                + " / help.").toJson(); //$NON-NLS-1$
        }
        // One gate for every operation this facade folds in. Reaching a tool through a facade is
        // still reaching that tool, and a preset that switched it off means it. Keyed on the
        // operation name because that IS the folded tool's name; an operation with no tool of its
        // own is in nobody's disabled set and passes straight through.
        String presetGate = ToolGate.gateIfPresetDisabled(operation);
        if (presetGate != null)
        {
            return ToolResult.error(presetGate).put("operation", operation).toJson(); //$NON-NLS-1$
        }
        switch (operation)
        {
            case "project_metrics": //$NON-NLS-1$
                return new ProjectMetricsTool().execute(params);
            case "dependency_graph": //$NON-NLS-1$
                return new DependencyGraphTool().execute(params);
            case "compare_configurations": //$NON-NLS-1$
                return new CompareConfigurationsTool().execute(params);
            case "compare_three_way": //$NON-NLS-1$
                return new ThreeWayComparisonTool().execute(params);
            case "detect_query_anti_patterns": //$NON-NLS-1$
                return new DetectQueryAntiPatternsTool().execute(params);
            case "generate_health_snapshot": //$NON-NLS-1$
                return new GenerateHealthSnapshotTool().execute(params);
            case "impact_analysis": //$NON-NLS-1$
                return new ImpactAnalysisTool().execute(params);
            case "object_summary": //$NON-NLS-1$
                return new ObjectSummaryTool().execute(params);
            case "describe_db_tables": //$NON-NLS-1$
                return new DbTablesReader().execute(params);
            case "semantic_metadata_search": //$NON-NLS-1$
                return new SemanticMetadataSearchTool().execute(params);
            case "subscription_handlers": //$NON-NLS-1$
                return subscriptionHandlers(params);
            default:
                return ToolResult.error("Unhandled operation: " + operation + ". Allowed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(" / ", OPS.keySet()) + " / help.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Reads subscriptions whose source names the selected object. The facade runs this itself:
     * there is no standalone tool to advertise.
     *
     * @param params the call arguments
     * @return compact JSON; an unsettled source stays visible and is not a zero
     */
    private static String subscriptionHandlers(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isBlank())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        String metadataType = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        String objectFqn = JsonUtils.extractStringArgument(params, "objectFqn"); //$NON-NLS-1$
        String event = JsonUtils.extractStringArgument(params, "methodName"); //$NON-NLS-1$
        if (metadataType == null || metadataType.isBlank() || objectFqn == null
            || objectFqn.isBlank() || event == null || event.isBlank())
        {
            return ToolResult.error("metadataType, objectFqn and methodName are required") //$NON-NLS-1$
                .toJson();
        }
        String objectName = objectFqn.startsWith(metadataType + ".") //$NON-NLS-1$
            ? objectFqn.substring(metadataType.length() + 1) : objectFqn;
        if (objectName.isBlank() || objectName.indexOf('.') >= 0)
        {
            return ToolResult.error("objectFqn must name one " + metadataType + " object") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ToolResult.error("Project not found: " + projectName).toJson(); //$NON-NLS-1$
        }
        com._1c.g5.v8.dt.metadata.mdclass.Configuration configuration = configurationOf(project);
        if (configuration == null)
        {
            return ToolResult.error("Configuration is not available for " + projectName) //$NON-NLS-1$
                .put("complete", Boolean.FALSE).toJson(); //$NON-NLS-1$
        }
        int limit = 50;
        String asked = JsonUtils.extractStringArgument(params, "limit"); //$NON-NLS-1$
        if (asked != null && !asked.isBlank())
        {
            try
            {
                limit = Integer.parseInt(asked.trim());
            }
            catch (NumberFormatException bad)
            {
                return ToolResult.error("limit must be an integer").toJson(); //$NON-NLS-1$
            }
        }
        SubscriptionSourceMatch.Result found = SubscriptionSourceMatch.match(configuration,
            metadataType, objectName, event, limit);
        List<Map<String, Object>> matches = new ArrayList<>();
        for (SubscriptionSourceMatch.Match match : found.matches)
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("subscription", match.subscription); //$NON-NLS-1$
            row.put("handler", match.handler); //$NON-NLS-1$
            row.put("reason", match.reason); //$NON-NLS-1$
            row.put("matchedTypes", match.matchedTypes); //$NON-NLS-1$
            matches.add(row);
        }
        return ToolResult.success()
            .put("complete", Boolean.valueOf(found.complete)) //$NON-NLS-1$
            .put("matches", matches) //$NON-NLS-1$
            .put("unresolved", found.unresolved) //$NON-NLS-1$
            .put("unresolvedReasons", found.unresolvedReasons) //$NON-NLS-1$
            .put("truncated", Boolean.valueOf(found.truncated)) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The project's configuration, or {@code null} when the provider cannot answer.
     *
     * @param project the selected project
     * @return its configuration
     */
    private static com._1c.g5.v8.dt.metadata.mdclass.Configuration configurationOf(IProject project)
    {
        try
        {
            Activator activator = Activator.getDefault();
            return activator == null || activator.getConfigurationProvider() == null ? null
                : activator.getConfigurationProvider().getConfiguration(project);
        }
        catch (Exception unavailable)
        {
            return null;
        }
    }

    /**
     * The tool one operation routes to, for describing it rather than running it.
     * <p>
     * A map and not a second switch on the same word: {@code scripts/check-operation-params.py}
     * takes the widest {@code switch (operation)} in a file as the facade's vocabulary, and two
     * switches of equal width leave which one it reads to the order they happen to sit in.
     * </p>
     * <p>
     * That leaves this list and the dispatch as two places naming the same routing, so
     * {@code AFacadeDescribesTheOperationItRoutesToTest} holds all three together: every operation
     * the catalogue offers resolves here, to a tool whose own name is that operation, and the
     * dispatcher has a case for it rather than falling to its default branch.
     * </p>
     *
     * @param operation a normalized operation token.
     * @return the tool, or <code>null</code> when no operation of that name is dispatched
     */
    static IMcpTool delegateFor(String operation)
    {
        Supplier<IMcpTool> known = DESCRIBED.get(operation);
        return known == null ? null : known.get();
    }

    /**
     * The operations this facade can describe.
     * <p>
     * Read by {@code AFacadeDescribesTheOperationItRoutesToTest} so the list can be compared whole
     * rather than one lookup at a time: asking only about the operations the catalogue names would
     * never notice one described here and offered nowhere.
     * </p>
     *
     * @return the operation names, never <code>null</code>
     */
    static Set<String> describedOperations()
    {
        return DESCRIBED.keySet();
    }

    @Override
    public String routesTo(Map<String, String> arguments)
    {
        String operation = JsonUtils.extractStringArgument(arguments, "operation"); //$NON-NLS-1$
        if (operation == null || operation.isEmpty())
        {
            return null;
        }
        String normalized = JsonUtils.normalizeOperationToken(operation);
        if ("subscription_handlers".equals(normalized)) //$NON-NLS-1$
        {
            // The facade runs this read itself. Naming a delegate would advertise a tool that
            // does not exist.
            return normalized;
        }
        Supplier<IMcpTool> delegate = DESCRIBED.get(normalized);
        return delegate == null ? null : delegate.get().getName();
    }

    private static Map<String, Supplier<IMcpTool>> buildDescribed()
    {
        Map<String, Supplier<IMcpTool>> m = new LinkedHashMap<>();
        m.put("project_metrics", ProjectMetricsTool::new); //$NON-NLS-1$
        m.put("dependency_graph", DependencyGraphTool::new); //$NON-NLS-1$
        m.put("compare_configurations", CompareConfigurationsTool::new); //$NON-NLS-1$
        m.put("compare_three_way", ThreeWayComparisonTool::new); //$NON-NLS-1$
        m.put("detect_query_anti_patterns", DetectQueryAntiPatternsTool::new); //$NON-NLS-1$
        m.put("generate_health_snapshot", GenerateHealthSnapshotTool::new); //$NON-NLS-1$
        m.put("impact_analysis", ImpactAnalysisTool::new); //$NON-NLS-1$
        m.put("object_summary", ObjectSummaryTool::new); //$NON-NLS-1$
        m.put("describe_db_tables", DbTablesReader::new); //$NON-NLS-1$
        m.put("semantic_metadata_search", SemanticMetadataSearchTool::new); //$NON-NLS-1$
        return Collections.unmodifiableMap(m);
    }

    /** Every help topic, in the order the catalog names them: operations, then named topics. */
    private static final List<String> HELP_TOPICS = helpTopics();

    /**
     * The topics {@code find} searches, catalog first by the caller, these after.
     *
     * @return the topic names, never <code>null</code>
     */
    private static List<String> helpTopics()
    {
        List<String> topics = new ArrayList<>(OPS.keySet());
        topics.add("workflow"); //$NON-NLS-1$
        return Collections.unmodifiableList(topics);
    }

    private static String buildHelp(String topic, String find, String schema)
    {
        if (find != null && !find.isBlank())
        {
            return FacadeHelpSearch.search(NAME, find, topic, HELP_TOPICS, OPS.keySet(),
                asked -> buildHelp(asked, null, schema));
        }
        topic = JsonUtils.normalizeOperationToken(topic);
        if (topic == null || topic.isEmpty())
        {
            StringBuilder sb = new StringBuilder();
            sb.append("# insights - operations\n\n"); //$NON-NLS-1$
            sb.append("- **project_metrics** - LOC, methods, modules and technical-debt " //$NON-NLS-1$
                + "metrics for a project or subsystem.\n"); //$NON-NLS-1$
            sb.append("- **dependency_graph** - BFS dependency graph between metadata " //$NON-NLS-1$
                + "objects or modules.\n"); //$NON-NLS-1$
            sb.append("- **compare_configurations** - diff two projects or two " //$NON-NLS-1$
                + "Designer-XML exports.\n"); //$NON-NLS-1$
            sb.append("- **compare_three_way** - an open project against a new delivery and " //$NON-NLS-1$
                + "the delivery both came from, which is what an update on support is. " //$NON-NLS-1$
                + "Reads by default; an intent other than REPORT writes into the project.\n"); //$NON-NLS-1$
            sb.append("- **detect_query_anti_patterns** - scan queries for known " //$NON-NLS-1$
                + "performance anti-patterns.\n"); //$NON-NLS-1$
            sb.append("- **generate_health_snapshot** - composite errors+metadata+" //$NON-NLS-1$
                + "metrics+anti-patterns snapshot in one call.\n"); //$NON-NLS-1$
            sb.append("- **impact_analysis** - blast-radius analysis before a destructive " //$NON-NLS-1$
                + "change (deep find_references plus a severity tier).\n"); //$NON-NLS-1$
            sb.append("- **object_summary** - metadata+modules+methods summary for one " //$NON-NLS-1$
                + "object.\n"); //$NON-NLS-1$
            sb.append("- **describe_db_tables** - the database tables one object turns into " //$NON-NLS-1$
                + "and the fields of each, in both languages.\n"); //$NON-NLS-1$
            sb.append("- **semantic_metadata_search** - free-text search over object " //$NON-NLS-1$
                + "names, synonyms and comments.\n"); //$NON-NLS-1$
            sb.append("- **subscription_handlers** - declared handlers; unsettled is not zero.\n"); //$NON-NLS-1$
            sb.append("- **help** - this catalog. Pass topic=workflow for the " //$NON-NLS-1$
                + "operation-picker guide, or topic=<operation> for that operation's " //$NON-NLS-1$
                + "parameters. The standalone tools behind the operations stay callable.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if ("workflow".equals(topic)) //$NON-NLS-1$
        {
            StringBuilder sb = new StringBuilder();
            sb.append("# insights - operation picker\n\n"); //$NON-NLS-1$
            sb.append("| Goal | Operation |\n"); //$NON-NLS-1$
            sb.append("|------|-----------|\n"); //$NON-NLS-1$
            sb.append("| How big/complex is this project or subsystem | project_metrics |\n"); //$NON-NLS-1$
            sb.append("| What depends on what | dependency_graph |\n"); //$NON-NLS-1$
            sb.append("| What changed between two configurations | " //$NON-NLS-1$
                + "compare_configurations |\n"); //$NON-NLS-1$
            sb.append("| What a new delivery changes in a project on support, and " //$NON-NLS-1$
                + "applying that update | compare_three_way |\n"); //$NON-NLS-1$
            sb.append("| Are there slow-query patterns in the code | " //$NON-NLS-1$
                + "detect_query_anti_patterns |\n"); //$NON-NLS-1$
            sb.append("| One-call overview before starting work on a project | " //$NON-NLS-1$
                + "generate_health_snapshot |\n"); //$NON-NLS-1$
            sb.append("| Is it safe to delete/rename/modify this object | " //$NON-NLS-1$
                + "impact_analysis |\n"); //$NON-NLS-1$
            sb.append("| Everything about one object in one call | object_summary |\n"); //$NON-NLS-1$
            sb.append("| What may I select from this object, and which fields | " //$NON-NLS-1$
                + "describe_db_tables |\n"); //$NON-NLS-1$
            sb.append("| Find an object by what it is, not what it is called | " //$NON-NLS-1$
                + "semantic_metadata_search |\n"); //$NON-NLS-1$
            sb.append("| Subscriptions for one object event | subscription_handlers |\n"); //$NON-NLS-1$
            return sb.toString();
        }
        // The parameters of an operation reached through this facade are the parameters of the tool
        // it routes to, and this facade's own schema does not repeat them. Without this, the detail
        // is reachable only by calling the standalone tool - which a caller who found the operation
        // here has no reason to know exists.
        if ("subscription_handlers".equals(topic)) //$NON-NLS-1$
        {
            return FacadeParameterHelp.fromTheMap(topic, "InsightsFacadeTool", schema, //$NON-NLS-1$
                NARROWING_RULES.get(topic), NAME, null, "Unsettled source is not zero."); //$NON-NLS-1$
        }
        Map<String, String> rules = NARROWING_RULES.get(topic);
        return FacadeParameterHelp.answer(topic, DESCRIBED, OPS.keySet(),
            "workflow", "InsightsFacadeTool", schema, //$NON-NLS-1$ //$NON-NLS-2$
            rules == null ? Collections.emptyMap() : rules, buildHelp(null, null, schema));
    }

    /**
     * The rules a narrowing parameter's one-sentence description no longer carries.
     *
     * @return operation name to parameter name to the rules
     */
    private static Map<String, Map<String, String>> buildNarrowingRules()
    {
        Map<String, Map<String, String>> rules = new LinkedHashMap<>();
        Map<String, String> metrics = new LinkedHashMap<>();
        metrics.put("scope", //$NON-NLS-1$
            "scope=project rejects subsystemName. scope=subsystem requires it. An unknown " //$NON-NLS-1$
                + "subsystem or scope word is refused by name; the project is not scanned."); //$NON-NLS-1$
        metrics.put("subsystemName", //$NON-NLS-1$
            "Required for scope=subsystem. Without scope it selects the subsystem itself. " //$NON-NLS-1$
                + "Nested subsystems are included; the answer names that and the object count. " //$NON-NLS-1$
                + "An unknown subsystem is refused by name."); //$NON-NLS-1$
        rules.put("project_metrics", Collections.unmodifiableMap(metrics)); //$NON-NLS-1$
        Map<String, String> queries = new LinkedHashMap<>();
        queries.put("scope", //$NON-NLS-1$
            "scope=project rejects every selector. scope=module requires moduleFqn and rejects " //$NON-NLS-1$
                + "methodName. scope=method requires both. An unknown module, method or scope " //$NON-NLS-1$
                + "word is refused by name; the project is not scanned."); //$NON-NLS-1$
        queries.put("moduleFqn", //$NON-NLS-1$
            "Required for scope=module and scope=method. Without scope it selects the module " //$NON-NLS-1$
                + "itself. Refused when that module is unknown."); //$NON-NLS-1$
        queries.put("methodName", //$NON-NLS-1$
            "Required for scope=method. Refused without moduleFqn, and when the method is not " //$NON-NLS-1$
                + "in the module. Without scope, moduleFqn plus methodName selects that method."); //$NON-NLS-1$
        rules.put("detect_query_anti_patterns", Collections.unmodifiableMap(queries)); //$NON-NLS-1$
        Map<String, String> graph = new LinkedHashMap<>();
        graph.put("scope", //$NON-NLS-1$
            "Absent, selectors decide the root: objectFqn an object, moduleFqn a module, " //$NON-NLS-1$
                + "subsystemName a subsystem, and nothing the project. Two selectors together " //$NON-NLS-1$
                + "are refused: they name different roots. scope=project rejects every selector. " //$NON-NLS-1$
                + "A scope that disagrees with its selector, or lacks the argument naming its " //$NON-NLS-1$
                + "root, is refused by name."); //$NON-NLS-1$
        graph.put("objectFqn", //$NON-NLS-1$
            "Required for scope=object. Without scope it selects the object itself."); //$NON-NLS-1$
        graph.put("moduleFqn", //$NON-NLS-1$
            "Required for scope=module. Without scope it selects the module itself."); //$NON-NLS-1$
        graph.put("subsystemName", //$NON-NLS-1$
            "Required for scope=subsystem. Without scope it selects the subsystem itself."); //$NON-NLS-1$
        graph.put("edgeKinds", //$NON-NLS-1$
            "On metadata and mixed, both ends must fit the level or the edge is dropped and " //$NON-NLS-1$
                + "not queued; internalEdgesDropped counts those edges. A root outside the level " //$NON-NLS-1$
                + "is no node; the answer names it in internalRootsDropped. Metadata keeps " //$NON-NLS-1$
                + "metadata objects. Mixed keeps metadata objects and BSL modules, so a module " //$NON-NLS-1$
                + "end stays on mixed and drops on metadata. Same from, to and via become one " //$NON-NLS-1$
                + "edge; count is written above 1, and maxEdges counts after that merge. Named " //$NON-NLS-1$
                + "via values stay; another kind is not queued alone, while a target reached by " //$NON-NLS-1$
                + "a kept kind stays. The answer repeats edgeKinds, edgesDroppedByKind and " //$NON-NLS-1$
                + "unmatchedKinds. An unseen named kind is not a refusal. Omit the argument, or " //$NON-NLS-1$
                + "pass an empty list, to keep every kind; the answer writes no edgeKinds field " //$NON-NLS-1$
                + "for it. On level=modules a non-empty argument is not applied and the answer " //$NON-NLS-1$
                + "says notApplied; calls edges merge the same way. Other operations do not read " //$NON-NLS-1$
                + "it."); //$NON-NLS-1$
        rules.put("dependency_graph", Collections.unmodifiableMap(graph)); //$NON-NLS-1$
        Map<String, String> comparison = new LinkedHashMap<>();
        comparison.put("projectName", //$NON-NLS-1$
            "mode=projects: first open project; target names the second. mode=files: path of " //$NON-NLS-1$
                + "the first export, a module or template file or an export directory; target " //$NON-NLS-1$
                + "is the second export path."); //$NON-NLS-1$
        comparison.put("target", //$NON-NLS-1$
            "Both sides must be the same kind: two files or two directories. A file on one " //$NON-NLS-1$
                + "side and a directory on the other is refused by name, as is a symbolic link, " //$NON-NLS-1$
                + "which this comparison does not follow."); //$NON-NLS-1$
        comparison.put("mode", //$NON-NLS-1$
            "Required. mode=files answers with failed and failedCount: unreadable files, " //$NON-NLS-1$
                + "directories whose listing failed together with everything under them, and " //$NON-NLS-1$
                + "symbolic links. success:true with failedCount above zero is an incomplete " //$NON-NLS-1$
                + "diff, not a clean one. truncated says the four lists were cut at the entry " //$NON-NLS-1$
                + "cap; addedCount, removedCount, modifiedCount and failedCount carry the totals " //$NON-NLS-1$
                + "found. cancelled says the operator stopped the scan; the answer is what had " //$NON-NLS-1$
                + "been found by then."); //$NON-NLS-1$
        comparison.put("level", //$NON-NLS-1$
            "attribute needs mode=projects. On mode=files with two files, the level must fit " //$NON-NLS-1$
                + "both names. A .mdo with level=module, or a .bsl with level=template, is " //$NON-NLS-1$
                + "refused rather than compared as a file of that kind."); //$NON-NLS-1$
        comparison.put("scope", //$NON-NLS-1$
            "scope=objectFqn narrows a comparison of two export directories and needs " //$NON-NLS-1$
                + "objectFqn. Two files are already as narrow as this comparison gets. The " //$NON-NLS-1$
                + "answer repeats the narrowed name in narrowedTo, in canonical singular " //$NON-NLS-1$
                + "spelling (Catalog.Goods), whatever spelling was passed."); //$NON-NLS-1$
        rules.put("compare_configurations", Collections.unmodifiableMap(comparison)); //$NON-NLS-1$
        Map<String, String> subscriptions = new LinkedHashMap<>();
        subscriptions.put("projectName", //$NON-NLS-1$
            "Selected project only."); //$NON-NLS-1$
        subscriptions.put("metadataType", "Canonical kind, such as Catalog."); //$NON-NLS-1$ //$NON-NLS-2$
        subscriptions.put("objectFqn", "One object: Catalog.Products or its name."); //$NON-NLS-1$ //$NON-NLS-2$
        subscriptions.put("methodName", "Exact platform event token, not a method body."); //$NON-NLS-1$ //$NON-NLS-2$
        subscriptions.put("limit", "Max matches, default 50; unsettled sources stay visible."); //$NON-NLS-1$ //$NON-NLS-2$
        rules.put("subscription_handlers", Collections.unmodifiableMap(subscriptions)); //$NON-NLS-1$
        return Collections.unmodifiableMap(rules);
    }

    private static Map<String, String> buildOpsCatalog()
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (String op : Arrays.asList(
            "project_metrics", "dependency_graph", //$NON-NLS-1$ //$NON-NLS-2$
            "compare_configurations", "compare_three_way", //$NON-NLS-1$ //$NON-NLS-2$
            "detect_query_anti_patterns", //$NON-NLS-1$
            "generate_health_snapshot", "impact_analysis", //$NON-NLS-1$ //$NON-NLS-2$
            "object_summary", "describe_db_tables", //$NON-NLS-1$ //$NON-NLS-2$
            "semantic_metadata_search", "subscription_handlers")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }
}
