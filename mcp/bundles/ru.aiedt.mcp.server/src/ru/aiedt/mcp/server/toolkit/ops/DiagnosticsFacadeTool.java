/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.function.Supplier;
import ru.aiedt.mcp.server.support.FacadeHelpSearch;
import ru.aiedt.mcp.server.support.FacadeParameterHelp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.support.DiagnosticsBaselineStore;
import ru.aiedt.mcp.server.support.ModelHoldProbe;
import ru.aiedt.mcp.server.support.ModelHoldReport;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;

/**
 * Unified project-diagnostics facade with six operations.
 *
 * <p>Collapses the validation and health-check tools under one name so an
 * agent has a single door onto "what is wrong with this project":
 * <ul>
 *   <li>{@code get_project_errors} - configuration problems, filtered and
 *       scoped (delegates to {@link ProjectProblemsReader})</li>
 *   <li>{@code get_problem_summary} - problem counts by severity and project
 *       (delegates to {@link ProblemSummaryReader})</li>
 *   <li>{@code revalidate_objects} - revalidate the whole project or named
 *       objects (delegates to {@link ObjectsRevalidator})</li>
 *   <li>{@code clean_project} - clean build plus full revalidation (delegates
 *       to {@link ProjectCleaner})</li>
 *   <li>{@code validate_for_export} - pre-export XDTO/XML source-file scan
 *       (delegates to {@link ValidateForExportTool})</li>
 *   <li>{@code get_check_description} - documentation for one EDT check
 *       (delegates to {@link CheckDocReader})</li>
 *   <li>{@code model_availability} - whether EDT's transaction layer is free right now, who holds
 *       it and for how long (read through {@link ModelHoldProbe}; handled here)</li>
 *   <li>{@code save_baseline} - record the project's current findings as the baseline that
 *       {@code get_project_errors} {@code sinceBaseline=true} subtracts from (handled here)</li>
 *   <li>{@code clear_baseline} - remove the project's recorded baseline (handled here)</li>
 *   <li>{@code help} - built-in topic-driven help</li>
 * </ul>
 *
 * <p>Each operation routes to its standalone tool unchanged - params pass
 * through as-is, and the standalone tools stay registered for back-compat.
 * This facade always answers as MARKDOWN, the safest wrapper: it carries any
 * string body regardless of the routed tool's own native response type. An
 * agent that needs a JSON-typed result (structuredContent) from one of the
 * JSON-response standalones (revalidate_objects, clean_project,
 * validate_for_export) should call that standalone directly - the same
 * tradeoff {@code code_search} accepts for the same reason.
 */
public class DiagnosticsFacadeTool implements IMcpTool
{
    public static final String NAME = "diagnostics"; //$NON-NLS-1$

    private static final Map<String, Supplier<IMcpTool>> DESCRIBED = buildDescribed();

    /**
     * The tool each operation routes to, for describing it rather than running it.
     * <p>
     * A map and not a second switch on the same word: the operation-parameter census reads
     * the widest {@code switch (operation)} in a file as the facade's vocabulary, and two
     * switches of equal width leave which one it reads to the order they sit in. The two
     * lists are held together by {@code scripts/check-facade-routing.py}.
     * </p>
     *
     * @return operation name to the tool it reaches, never <code>null</code>
     */
    static Map<String, Supplier<IMcpTool>> describedOperations()
    {
        return DESCRIBED;
    }

    @Override
    public String routesTo(Map<String, String> arguments)
    {
        String operation = JsonUtils.extractStringArgument(arguments, "operation"); //$NON-NLS-1$
        if (operation == null || operation.isEmpty())
        {
            return null;
        }
        Supplier<IMcpTool> delegate = DESCRIBED.get(JsonUtils.normalizeOperationToken(operation));
        return delegate == null ? null : delegate.get().getName();
    }

    private static Map<String, Supplier<IMcpTool>> buildDescribed()
    {
        Map<String, Supplier<IMcpTool>> m = new LinkedHashMap<>();
        m.put("get_project_errors", ProjectProblemsReader::new); //$NON-NLS-1$
        m.put("get_problem_summary", ProblemSummaryReader::new); //$NON-NLS-1$
        m.put("revalidate_objects", ObjectsRevalidator::new); //$NON-NLS-1$
        m.put("clean_project", ProjectCleaner::new); //$NON-NLS-1$
        m.put("validate_for_export", ValidateForExportTool::new); //$NON-NLS-1$
        m.put("get_check_description", CheckDocReader::new); //$NON-NLS-1$
        return Collections.unmodifiableMap(m);
    }

    private static final Map<String, String> OPS = buildOpsCatalog();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Project validation: errors, problems, revalidation, cleaning, export readiness, " //$NON-NLS-1$
            + "check docs, the live model's transaction state and baseline. Operations: " //$NON-NLS-1$
            + "get_project_errors, get_problem_summary, revalidate_objects, clean_project, " //$NON-NLS-1$
            + "validate_for_export, get_check_description, model_availability, save_baseline, " //$NON-NLS-1$
            + "clear_baseline, help. Pass operation=<name> (snake_case canonical; camelCase like " //$NON-NLS-1$
            + "getProjectErrors is also accepted); call operation=help for the catalog. The " //$NON-NLS-1$
            + "standalone tools remain available for back-compat."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", //$NON-NLS-1$
                "get_project_errors / get_problem_summary / revalidate_objects / clean_project / " //$NON-NLS-1$
                    + "validate_for_export / get_check_description / model_availability / " //$NON-NLS-1$
                    + "save_baseline / clear_baseline / help (snake_case canonical; " //$NON-NLS-1$
                    + "camelCase like getProjectErrors is also accepted). Pass operation=help " //$NON-NLS-1$
                    + "without other params for the operation catalog.", true) //$NON-NLS-1$
            .stringProperty("topic", //$NON-NLS-1$
                "Help topic when operation=help. Without topic - lists all operations with " //$NON-NLS-1$
                    + "one-line summaries.") //$NON-NLS-1$
            .stringProperty("find", FacadeHelpSearch.FIND_DESCRIPTION)
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name. Required for revalidate_objects, validate_for_export, " //$NON-NLS-1$
                    + "save_baseline and clear_baseline; optional for clean_project " //$NON-NLS-1$
                    + "(omitted cleans every project), get_project_errors and get_problem_summary " //$NON-NLS-1$
                    + "(omitted scopes them to the whole workspace).") //$NON-NLS-1$
            .stringProperty("checkId", //$NON-NLS-1$
                "get_check_description: check id (required). get_project_errors: keep only checks " //$NON-NLS-1$
                    + "whose id contains this substring (optional).") //$NON-NLS-1$
            .stringArrayProperty("objects", //$NON-NLS-1$
                "revalidate_objects: FQNs to revalidate (empty/omitted = whole project). " //$NON-NLS-1$
                    + "get_project_errors: keep only these object FQNs.") //$NON-NLS-1$
            .stringProperty("severity", //$NON-NLS-1$
                "get_project_errors severity filter: ERROR (default), WARNING, INFO, ALL, or a " //$NON-NLS-1$
                    + "concrete native level (ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, " //$NON-NLS-1$
                    + "NONE).") //$NON-NLS-1$
            .stringProperty("scope", //$NON-NLS-1$
                "get_project_errors marker scope: session (default) / object / project / all.") //$NON-NLS-1$
            .booleanProperty("compact", //$NON-NLS-1$
                "get_project_errors: grouped per-check / per-location counts instead of one row " //$NON-NLS-1$
                    + "per marker.") //$NON-NLS-1$
            .booleanProperty("extraInfo", //$NON-NLS-1$
                "get_project_errors: add an 'Extra' column with what the check attached to the " //$NON-NLS-1$
                    + "marker beyond its position.") //$NON-NLS-1$
            .booleanProperty("sinceBaseline", //$NON-NLS-1$
                "get_project_errors: answer only findings absent from this project's recorded " //$NON-NLS-1$
                    + "baseline; adds resolvedSinceBaseline; needs projectName.") //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "get_project_errors: cap on results (default 100, max 1000). " //$NON-NLS-1$
                    + "validate_for_export: cap on findings (default 500).") //$NON-NLS-1$
            .stringProperty("checkFilter", //$NON-NLS-1$
                "validate_for_export: keep only findings whose check id contains this " //$NON-NLS-1$
                    + "substring.") //$NON-NLS-1$
            .stringProperty("pathFilter", //$NON-NLS-1$
                "validate_for_export: keep only findings whose file path contains this " //$NON-NLS-1$
                    + "substring.") //$NON-NLS-1$
            .stringProperty("fileFilter", //$NON-NLS-1$
                "get_project_errors: substring filter on the marker's object presentation, " //$NON-NLS-1$
                    + "applied on top of scope.") //$NON-NLS-1$
            .booleanProperty("waitForRefresh", //$NON-NLS-1$
                "get_project_errors: poll EDT up to 3x300ms for freshly-computed markers " //$NON-NLS-1$
                    + "(default true).") //$NON-NLS-1$
            .stringArrayProperty("objectFqns", //$NON-NLS-1$
                "revalidate_objects: FQNs to revalidate - alias of `objects`. Empty/omitted = " //$NON-NLS-1$
                    + "whole project.") //$NON-NLS-1$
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
            return ToolResult.error("operation is required. Allowed: get_project_errors / " //$NON-NLS-1$
                + "get_problem_summary / revalidate_objects / clean_project / " //$NON-NLS-1$
                + "validate_for_export / get_check_description / model_availability / " //$NON-NLS-1$
                + "save_baseline / clear_baseline / help.").toJson(); //$NON-NLS-1$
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
            case "get_project_errors": //$NON-NLS-1$
                return new ProjectProblemsReader().execute(params);
            case "get_problem_summary": //$NON-NLS-1$
                return new ProblemSummaryReader().execute(params);
            case "revalidate_objects": //$NON-NLS-1$
                return new ObjectsRevalidator().execute(params);
            case "clean_project": //$NON-NLS-1$
                return new ProjectCleaner().execute(params);
            case "validate_for_export": //$NON-NLS-1$
                return new ValidateForExportTool().execute(params);
            case "get_check_description": //$NON-NLS-1$
                return new CheckDocReader().execute(params);
            case "model_availability": //$NON-NLS-1$
                return modelAvailability();
            case "save_baseline": //$NON-NLS-1$
                return saveBaseline(params);
            case "clear_baseline": //$NON-NLS-1$
                return clearBaseline(params);
            default:
                return ToolResult.error("Unhandled operation: " + operation + ". Allowed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(" / ", OPS.keySet()) + " / help.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Answers whether EDT's transaction layer is free right now, and who holds it when it is not.
     * <p>
     * The reading itself lives in {@link ModelHoldProbe}, which never opens a transaction and says
     * which facts the running EDT version does not publish. The threshold is the stated default of
     * {@link ModelHoldReport#DEFAULT_HOLD_THRESHOLD_MS}: the answer prints it beside the verdict and
     * beside every age it judged, so a caller can check the word rather than trust it.
     * </p>
     *
     * @return the markdown answer
     */
    private static String modelAvailability()
    {
        return ModelHoldProbe.read(ModelHoldReport.DEFAULT_HOLD_THRESHOLD_MS).toMarkdown();
    }

    /**
     * Records the baseline of one project: its findings at this moment, whole or narrowed to named
     * objects, stored in the plugin's own state area - never inside the project.
     * <p>
     * Only the plugin's own state is written, so the operation stands under every preset: the
     * state records the format of a dump and the run receipts the same way, and none of those has
     * a gate of its own either. What writes into a project - the markers and clusters - is what a
     * read-only preset switches off.
     * </p>
     *
     * @param params the call's arguments
     * @return the markdown answer naming the area, the moment and the recorded counts
     */
    private static String saveBaseline(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isBlank())
        {
            return "# Request Failed\n\nsave_baseline records the baseline of one project - " //$NON-NLS-1$
                + "pass projectName."; //$NON-NLS-1$
        }
        String objectsRaw = JsonUtils.extractStringArgument(params, "objects"); //$NON-NLS-1$
        String objectsRefusal = ProjectProblemsReader.objectsNotArrayRefusal(objectsRaw);
        if (objectsRefusal != null)
        {
            return objectsRefusal;
        }
        List<String> objects = ProjectProblemsReader.parseObjectsList(objectsRaw);
        ProjectProblemsReader.BaselineSnapshot snapshot =
            ProjectProblemsReader.collectBaselineSnapshot(projectName, objects);
        if (snapshot.refusal != null)
        {
            return snapshot.refusal;
        }
        if (snapshot.capped)
        {
            return ProjectProblemsReader.cappedBaselineRefusal(ProjectProblemsReader.BASELINE_COLLECT_CAP);
        }
        java.nio.file.Path dir = DiagnosticsBaselineStore.stateDir();
        if (dir == null)
        {
            return "# Request Failed\n\nThe plugin state location is unavailable, " //$NON-NLS-1$
                + "so no baseline can be written."; //$NON-NLS-1$
        }
        String unresolved = ProjectProblemsReader.unresolvedNotice(projectName, objects);
        DiagnosticsBaselineStore.Baseline saved;
        try
        {
            saved = DiagnosticsBaselineStore.save(dir, projectName, objects, snapshot.diagnostics);
        }
        catch (java.io.IOException failed)
        {
            return "# Request Failed\n\nCould not write the baseline: " //$NON-NLS-1$
                + MarkdownContainment.data(ProjectProblemsReader.failureText(failed));
        }
        StringBuilder builder = new StringBuilder("# Baseline Saved\n\n"); //$NON-NLS-1$
        builder.append("**Project:** ").append(MarkdownContainment.data(projectName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("**Area:** "); //$NON-NLS-1$
        if (saved.objects.isEmpty())
        {
            builder.append("the whole project\n"); //$NON-NLS-1$
        }
        else
        {
            builder.append("objects ").append(MarkdownContainment.data(String.join(", ", saved.objects))) //$NON-NLS-1$ //$NON-NLS-2$
                .append("\n"); //$NON-NLS-1$
        }
        builder.append("**Saved at:** ").append(saved.savedAt).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("**Recorded:** ").append(describeBaselineCounts(saved.diagnostics)) //$NON-NLS-1$
            .append("\n"); //$NON-NLS-1$
        builder.append("\nget_project_errors with sinceBaseline=true and projectName=") //$NON-NLS-1$
            .append(MarkdownContainment.data(projectName)) //$NON-NLS-1$
            .append(" answers only what appears after this moment.\n"); //$NON-NLS-1$
        return unresolved + builder.toString();
    }

    /**
     * Removes the baseline of one project. A project with no baseline is an answer, not an error:
     * the caller asked for absence and absence is what stands.
     *
     * @param params the call's arguments
     * @return the markdown answer
     */
    private static String clearBaseline(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isBlank())
        {
            return "# Request Failed\n\nclear_baseline removes the baseline of one project - " //$NON-NLS-1$
                + "pass projectName."; //$NON-NLS-1$
        }
        java.nio.file.Path dir = DiagnosticsBaselineStore.stateDir();
        if (dir == null)
        {
            return "# Request Failed\n\nThe plugin state location is unavailable, " //$NON-NLS-1$
                + "so no baseline can be removed."; //$NON-NLS-1$
        }
        boolean removed;
        try
        {
            removed = DiagnosticsBaselineStore.clear(dir, projectName);
        }
        catch (java.io.IOException failed)
        {
            return "# Request Failed\n\nCould not remove the baseline: " //$NON-NLS-1$
                + MarkdownContainment.data(ProjectProblemsReader.failureText(failed));
        }
        if (!removed)
        {
            return "# No Baseline\n\nProject '" + MarkdownContainment.data(projectName) + "' has no baseline recorded. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Nothing was removed."; //$NON-NLS-1$
        }
        return "# Baseline Cleared\n\n**Project:** " + MarkdownContainment.data(projectName) //$NON-NLS-1$
            + " - the baseline has been removed.\n"; //$NON-NLS-1$
    }

    /**
     * The counts a saved answer reports: the total and the split by severity.
     *
     * @param diagnostics the collapsed records of the baseline
     * @return the sentence, never <code>null</code>
     */
    private static String describeBaselineCounts(
        List<DiagnosticsBaselineStore.Diagnostic> diagnostics)
    {
        Map<String, Integer> counts = DiagnosticsBaselineStore.countBySeverity(diagnostics);
        int total = 0;
        for (Integer count : counts.values())
        {
            total += count.intValue();
        }
        StringBuilder text = new StringBuilder().append(total).append(" diagnostic(s)"); //$NON-NLS-1$
        if (!counts.isEmpty())
        {
            text.append(" - "); //$NON-NLS-1$
            boolean first = true;
            for (Map.Entry<String, Integer> entry : counts.entrySet())
            {
                if (!first)
                {
                    text.append(", "); //$NON-NLS-1$
                }
                first = false;
                text.append(MarkdownContainment.data(entry.getKey())).append(": ").append(entry.getValue()); //$NON-NLS-1$
            }
        }
        return text.toString();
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
            sb.append("# diagnostics - operations\n\n"); //$NON-NLS-1$
            sb.append("- **get_project_errors** - configuration problems, filtered by " //$NON-NLS-1$
                + "severity / scope / objects.\n"); //$NON-NLS-1$
            sb.append("- **get_problem_summary** - problem counts by severity, overall and " //$NON-NLS-1$
                + "per project.\n"); //$NON-NLS-1$
            sb.append("- **revalidate_objects** - revalidate the whole project or named FQNs.\n"); //$NON-NLS-1$
            sb.append("- **clean_project** - clean build plus full revalidation.\n"); //$NON-NLS-1$
            sb.append("- **validate_for_export** - pre-export scan of .mdo/.form/.dcs/.mxlx " //$NON-NLS-1$
                + "source files for defects get_project_errors cannot see (it validates the " //$NON-NLS-1$
                + "in-memory model, not the exported XDTO).\n"); //$NON-NLS-1$
            sb.append("- **get_check_description** - documentation for one EDT check id.\n"); //$NON-NLS-1$
            sb.append("- **model_availability** - is EDT's transaction layer free right now, which " //$NON-NLS-1$
                + "thread holds a write transaction, and how long it has been observed; names what " //$NON-NLS-1$
                + "the running EDT version cannot answer instead of guessing. Read-only.\n"); //$NON-NLS-1$
            sb.append("- **save_baseline** - record the project's current findings as the " //$NON-NLS-1$
                + "baseline that sinceBaseline=true subtracts from; objects=[...] narrows the " //$NON-NLS-1$
                + "record to those FQNs.\n"); //$NON-NLS-1$
            sb.append("- **clear_baseline** - remove the project's recorded baseline.\n"); //$NON-NLS-1$
            sb.append("- **help** - this catalog. Pass topic=workflow for the operation-picker " //$NON-NLS-1$
                + "guide.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if ("workflow".equals(topic)) //$NON-NLS-1$
        {
            StringBuilder sb = new StringBuilder();
            sb.append("# diagnostics - operation picker\n\n"); //$NON-NLS-1$
            sb.append("| Goal | Operation |\n"); //$NON-NLS-1$
            sb.append("|------|-----------|\n"); //$NON-NLS-1$
            sb.append("| What is broken right now | get_project_errors |\n"); //$NON-NLS-1$
            sb.append("| How many problems, by severity | get_problem_summary |\n"); //$NON-NLS-1$
            sb.append("| Force EDT to recheck an object / the project | revalidate_objects |\n"); //$NON-NLS-1$
            sb.append("| Wipe markers and rebuild from scratch | clean_project |\n"); //$NON-NLS-1$
            sb.append("| Will update_database crash on a hand-edited .mdo/.form | " //$NON-NLS-1$
                + "validate_for_export |\n"); //$NON-NLS-1$
            sb.append("| What does check X mean | get_check_description |\n"); //$NON-NLS-1$
            sb.append("| A write was refused because the model is busy - who holds it | " //$NON-NLS-1$
                + "model_availability |\n"); //$NON-NLS-1$
            sb.append("| Only what appeared since my last check | save_baseline, edit, then " //$NON-NLS-1$
                + "get_project_errors sinceBaseline=true |\n"); //$NON-NLS-1$
            sb.append("| Drop that recorded \"before\" | clear_baseline |\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if ("model_availability".equals(topic)) //$NON-NLS-1$
        {
            // Said here rather than left to the operation map, because the map records "nothing
            // derived" and "takes nothing" alike and answers both as "not recorded". This
            // operation takes no argument of its own by design, and a caller asking what to send
            // has to be told that rather than sent looking for a parameter that does not exist.
            String schemaSource = NAME + ".getInputSchema()"; //$NON-NLS-1$
            String argumentSource = "schema/operation-parameters.tsv#DiagnosticsFacadeTool:model_availability"; //$NON-NLS-1$
            com.google.gson.JsonObject contract = ru.aiedt.mcp.server.support.OperationContract.build(
                NAME, "model_availability", //$NON-NLS-1$
                "Whether EDT's transaction layer is free, who holds it and for how long.", //$NON-NLS-1$
                schema, java.util.Collections.<String> emptyList(), java.util.Collections.<String> emptyList(),
                null, schemaSource, argumentSource);
            String contractBlock = contract == null ? "" //$NON-NLS-1$
                : ru.aiedt.mcp.server.support.OperationContract.fence(contract);
            return "# model_availability - parameters\n\nSource: schema `" + schemaSource //$NON-NLS-1$
                + "`; arguments from " + argumentSource + ".\n\n" + contractBlock + "\n" //$NON-NLS-1$ //$NON-NLS-2$
                + "The operation takes no argument of its own: `operation=model_availability` is " //$NON-NLS-1$
                + "the whole call. It reads the live transaction state and answers a verdict - " //$NON-NLS-1$
                + "`clear`, `held`, `heldWithWaiters`, `heldPastThreshold` or `notRead` - with the " //$NON-NLS-1$
                + "holder's thread name and id, the measured age, the 30-second threshold that " //$NON-NLS-1$
                + "judged it, and the facts this EDT version does not publish.\n"; //$NON-NLS-1$
        }
        return FacadeParameterHelp.answer(topic, DESCRIBED, OPS.keySet(),
            "workflow", "DiagnosticsFacadeTool", schema, buildHelp(null, null, schema)); //$NON-NLS-1$
    }

    private static Map<String, String> buildOpsCatalog()
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (String op : Arrays.asList(
            "get_project_errors", "get_problem_summary", //$NON-NLS-1$ //$NON-NLS-2$
            "revalidate_objects", "clean_project", //$NON-NLS-1$ //$NON-NLS-2$
            "validate_for_export", "get_check_description", //$NON-NLS-1$ //$NON-NLS-2$
            "model_availability", "save_baseline", "clear_baseline")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }
}
