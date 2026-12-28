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

import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;

/**
 * Unified project and configuration administration facade with nine operations.
 *
 * <p>Collapses the workspace-shape tools under one name: listing, inspecting,
 * creating, deleting, resynchronising and restarting.
 * <ul>
 *   <li>{@code list_projects} - every project in the workspace (delegates to
 *       {@link ProjectsLister})</li>
 *   <li>{@code list_configurations} - EDT launch configurations and their
 *       running state (delegates to {@link LaunchConfigsLister})</li>
 *   <li>{@code get_configuration_properties} - a configuration's top-level
 *       properties (delegates to {@link ConfigurationInfoReader})</li>
 *   <li>{@code create_project} - create a new BASE configuration DT project
 *       (delegates to {@link ProjectCreator}; MUTATING)</li>
 *   <li>{@code delete_project} - remove a project from the workspace
 *       (delegates to {@link ProjectRemover}; DESTRUCTIVE)</li>
 *   <li>{@code resync_to_disk} - force the in-memory BM out to on-disk .mdo
 *       (delegates to {@link DiskResynchronizer}; MUTATING)</li>
 *   <li>{@code restart_edt} - gracefully restart or shut down the host EDT
 *       instance (delegates to {@link RestartEdtTool})</li>
 *   <li>{@code self_upkeep} - whether a newer build of this plugin is published
 *       on the configured update site (delegates to {@link SelfUpkeepTool};
 *       gate-checked, see {@link ToolGate})</li>
 *   <li>{@code list_subsystems} - configuration subsystems as a hierarchy
 *       (delegates to {@link GetSubsystemsTool})</li>
 *   <li>{@code help} - built-in topic-driven help</li>
 * </ul>
 *
 * <p>Each operation routes to its standalone tool unchanged - params pass
 * through as-is, and create_project / delete_project / resync_to_disk /
 * restart_edt keep exactly the behavior their standalone tool has today; the
 * facade adds no dryRun and no extra confirmation step. The standalone tools
 * stay registered for back-compat. This facade always answers as MARKDOWN,
 * the safest wrapper: it carries any string body regardless of the routed
 * tool's own native response type. An agent that needs a JSON-typed result
 * (structuredContent) from one of the JSON-response standalones should call
 * that standalone directly - the same tradeoff {@code code_search} and
 * {@code diagnostics} accept.
 */
public class ProjectAdminFacadeTool implements IMcpTool
{
    public static final String NAME = "project_admin"; //$NON-NLS-1$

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
        m.put("list_projects", ProjectsLister::new); //$NON-NLS-1$
        m.put("list_configurations", LaunchConfigsLister::new); //$NON-NLS-1$
        m.put("get_configuration_properties", ConfigurationInfoReader::new); //$NON-NLS-1$
        m.put("create_project", ProjectCreator::new); //$NON-NLS-1$
        m.put("delete_project", ProjectRemover::new); //$NON-NLS-1$
        m.put("resync_to_disk", DiskResynchronizer::new); //$NON-NLS-1$
        m.put("self_upkeep", SelfUpkeepTool::new); //$NON-NLS-1$
        m.put("restart_edt", RestartEdtTool::new); //$NON-NLS-1$
        m.put("answer_dialog", DialogAnswerer::new); //$NON-NLS-1$
        m.put("list_subsystems", GetSubsystemsTool::new); //$NON-NLS-1$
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
        return "Project and configuration administration: list, inspect, create, delete, " //$NON-NLS-1$
            + "resync, restart, answer dialogs, list subsystems, self-upkeep. create_project, " //$NON-NLS-1$
            + "delete_project and resync_to_disk mutate; restart_edt restarts the host EDT. " //$NON-NLS-1$
            + "Pass operation=<name> (snake_case; camelCase accepted; operation=help for " //$NON-NLS-1$
            + "catalog). The facade routes only - no dryRun. The standalone tools remain for " //$NON-NLS-1$
            + "back-compat."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", //$NON-NLS-1$
                "list_projects / list_configurations / get_configuration_properties / " //$NON-NLS-1$
                    + "create_project / delete_project / resync_to_disk / restart_edt / answer_dialog / " //$NON-NLS-1$
                    + "self_upkeep / list_subsystems / help; snake_case canonical, camelCase " //$NON-NLS-1$
                    + "accepted. operation=help for the catalog.", true) //$NON-NLS-1$
            .stringProperty("button", //$NON-NLS-1$
                "answer_dialog: button to press, as the dialog spells it; case and the " //$NON-NLS-1$
                    + "underlined mnemonic ignored.") //$NON-NLS-1$
            .stringProperty("topic", //$NON-NLS-1$
                "Help topic; without it, one-line summaries.") //$NON-NLS-1$
            .stringProperty("find", FacadeHelpSearch.FIND_DESCRIPTION)
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name. Required: create_project (the new project's name), " //$NON-NLS-1$
                    + "delete_project, resync_to_disk, list_subsystems. Optional filter: " //$NON-NLS-1$
                    + "get_configuration_properties, list_configurations.") //$NON-NLS-1$
            .stringProperty("version", //$NON-NLS-1$
                "create_project: platform runtime version 'major.minor.micro'. Optional - " //$NON-NLS-1$
                    + "defaults to the latest this EDT supports. self_upkeep install/install_local: " //$NON-NLS-1$
                    + "exact offeredVersion from status/check or check_local, respectively.") //$NON-NLS-1$
            .stringProperty("synonym", //$NON-NLS-1$
                "create_project: synonym of the new root Configuration. Omitted - generated from " //$NON-NLS-1$
                    + "the project name, stored under ru until the configuration exists; explicit " //$NON-NLS-1$
                    + "text is kept as given.") //$NON-NLS-1$
            .booleanProperty("deleteContent", //$NON-NLS-1$
                "delete_project: delete the project's files from disk; default false keeps " //$NON-NLS-1$
                    + "files and removes only the workspace entry.") //$NON-NLS-1$
            .stringArrayProperty("objects", //$NON-NLS-1$
                "resync_to_disk: top-object FQNs to force-export to disk (required).") //$NON-NLS-1$
            .stringProperty("action", //$NON-NLS-1$
                "restart_edt: restart (default, relaunching the workspace) or shutdown " //$NON-NLS-1$
                    + "(leaves EDT down). self_upkeep: status (default), check, install, " //$NON-NLS-1$
                    + "check_local, install_local, help.") //$NON-NLS-1$
            .booleanProperty("confirm", "self_upkeep install/install_local: requires true.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("source", "install_local: exact source from check_local, not a selection.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("offerId", "install_local: one-shot offerId from check_local.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("restart", "self_upkeep install/install_local: restart on success (default true).") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("delayMs", //$NON-NLS-1$
                "restart_edt: response-delivery delay; default 1000, max 60000 ms.") //$NON-NLS-1$
            .stringProperty("type", //$NON-NLS-1$
                "list_configurations filter: attach / client / all (default).") //$NON-NLS-1$
            .stringProperty("nameFilter", //$NON-NLS-1$
                "list_subsystems: partial name filter, case-insensitive.") //$NON-NLS-1$
            .booleanProperty("includeContent", //$NON-NLS-1$
                "list_subsystems: include content object FQNs; default false.") //$NON-NLS-1$
            .integerProperty("limit", //$NON-NLS-1$
                "list_subsystems: cap on subsystems across the whole tree; default 500.") //$NON-NLS-1$
            .booleanProperty("refresh", //$NON-NLS-1$
                "resync_to_disk: refresh the workspace after the BM export; default true.") //$NON-NLS-1$
            .integerProperty("waitTimeoutMs", //$NON-NLS-1$
                "resync_to_disk: max wait for the BM export to settle, ms; default 10000.") //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "list_subsystems: synonym language; default first available.") //$NON-NLS-1$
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
            // The same source the help catalog is built from, so what the refusal names and
            // what help describes can never drift into two different lists.
            return ToolResult.error("operation is required. Allowed: " //$NON-NLS-1$
                + String.join(" / ", OPS.keySet()) //$NON-NLS-1$ //$NON-NLS-2$
                + " / help.") //$NON-NLS-1$
                .toJson();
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
            case "list_projects": //$NON-NLS-1$
                return new ProjectsLister().execute(params);
            case "list_configurations": //$NON-NLS-1$
                return new LaunchConfigsLister().execute(params);
            case "get_configuration_properties": //$NON-NLS-1$
                return new ConfigurationInfoReader().execute(params);
            case "create_project": //$NON-NLS-1$
                return new ProjectCreator().execute(params);
            case "delete_project": //$NON-NLS-1$
                return new ProjectRemover().execute(params);
            case "resync_to_disk": //$NON-NLS-1$
                return new DiskResynchronizer().execute(params);
            case "restart_edt": //$NON-NLS-1$
                return new RestartEdtTool().execute(params);
            case "answer_dialog": //$NON-NLS-1$
                return new DialogAnswerer().execute(params);
            case "self_upkeep": //$NON-NLS-1$
            {
                // Gate-checked, unlike the delegations above: self_upkeep is the one operation
                // here whose standalone a preset switches off by name, and without this check
                // the facade would be a way around that switch.
                String refusal = ToolGate.gateOrNull(SelfUpkeepTool.NAME);
                return refusal != null ? ToolResult.error(refusal).toJson()
                    : new SelfUpkeepTool().execute(params);
            }
            case "list_subsystems": //$NON-NLS-1$
                return new GetSubsystemsTool().execute(params);
            default:
                return ToolResult.error("Unhandled operation: " + operation + ". Allowed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(" / ", OPS.keySet()) + " / help.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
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
            sb.append("# project_admin - operations\n\n"); //$NON-NLS-1$
            sb.append("- **list_projects** - every project in the workspace, EDT's and not.\n"); //$NON-NLS-1$
            sb.append("- **list_configurations** - EDT launch configurations and their " //$NON-NLS-1$
                + "running state.\n"); //$NON-NLS-1$
            sb.append("- **get_configuration_properties** - a configuration's top-level " //$NON-NLS-1$
                + "properties.\n"); //$NON-NLS-1$
            sb.append("- **create_project** - create a new BASE configuration DT project. " //$NON-NLS-1$
                + "MUTATING.\n"); //$NON-NLS-1$
            sb.append("- **delete_project** - remove a project from the workspace. " //$NON-NLS-1$
                + "DESTRUCTIVE.\n"); //$NON-NLS-1$
            sb.append("- **resync_to_disk** - force the in-memory BM out to on-disk .mdo. " //$NON-NLS-1$
                + "MUTATING.\n"); //$NON-NLS-1$
            sb.append("- **restart_edt** - gracefully restart or shut down the host EDT " //$NON-NLS-1$
                + "instance.\n"); //$NON-NLS-1$
            sb.append("- **answer_dialog** - press a named button of the modal dialog EDT is " //$NON-NLS-1$
                + "waiting on, so a call blocked behind a question goes on without a person. " //$NON-NLS-1$
                + "Read the dialog first: self_status names its title, message and buttons, and " //$NON-NLS-1$
                + "so does any Pending answer while one is up. Nothing is pressed on its own.\n"); //$NON-NLS-1$
            sb.append("- **self_upkeep** - check or install a published or configured local build.\n"); //$NON-NLS-1$
            sb.append("- **list_subsystems** - configuration subsystems as a hierarchy.\n"); //$NON-NLS-1$
            sb.append("- **help** - this catalog. Pass topic=workflow for the operation-picker " //$NON-NLS-1$
                + "guide.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if ("workflow".equals(topic)) //$NON-NLS-1$
        {
            StringBuilder sb = new StringBuilder();
            sb.append("# project_admin - operation picker\n\n"); //$NON-NLS-1$
            sb.append("| Goal | Operation |\n"); //$NON-NLS-1$
            sb.append("|------|-----------|\n"); //$NON-NLS-1$
            sb.append("| What projects are in this workspace | list_projects |\n"); //$NON-NLS-1$
            sb.append("| What launch configs exist, which are running | " //$NON-NLS-1$
                + "list_configurations |\n"); //$NON-NLS-1$
            sb.append("| Read a configuration's name / synonym / compatibility mode | " //$NON-NLS-1$
                + "get_configuration_properties |\n"); //$NON-NLS-1$
            sb.append("| Start a new base configuration from scratch | create_project |\n"); //$NON-NLS-1$
            sb.append("| Remove a throwaway/test project | delete_project |\n"); //$NON-NLS-1$
            sb.append("| EDT shows an object as valid but disk is stale | resync_to_disk |\n"); //$NON-NLS-1$
            sb.append("| Apply a plugin update / recover a stuck IDE | restart_edt |\n"); //$NON-NLS-1$
            sb.append("| A modal dialog is holding a call | answer_dialog |\n"); //$NON-NLS-1$
            sb.append("| Check or install an AI-EDT build | self_upkeep |\n"); //$NON-NLS-1$
            sb.append("| See the subsystem tree with command-interface flags | " //$NON-NLS-1$
                + "list_subsystems |\n"); //$NON-NLS-1$
            return sb.toString();
        }
        return FacadeParameterHelp.answer(topic, DESCRIBED, OPS.keySet(),
            "workflow", "ProjectAdminFacadeTool", schema, buildHelp(null, null, schema)); //$NON-NLS-1$
    }

    private static Map<String, String> buildOpsCatalog()
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (String op : Arrays.asList(
            "list_projects", "list_configurations", //$NON-NLS-1$ //$NON-NLS-2$
            "get_configuration_properties", "create_project", //$NON-NLS-1$ //$NON-NLS-2$
            "delete_project", "resync_to_disk", //$NON-NLS-1$ //$NON-NLS-2$
            "restart_edt", "answer_dialog", //$NON-NLS-1$ //$NON-NLS-2$
            "self_upkeep", //$NON-NLS-1$
            "list_subsystems")) //$NON-NLS-1$
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }
}
