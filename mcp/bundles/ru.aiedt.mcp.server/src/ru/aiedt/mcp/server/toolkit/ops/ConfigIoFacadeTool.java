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

import org.eclipse.core.resources.IProject;

import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.GateCheck;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.BmInfobaseExtensionHelper;
import ru.aiedt.mcp.server.support.InfobaseObjectsExporter;
import ru.aiedt.mcp.server.support.ProjectResolver;

/**
 * Unified configuration and object import/export facade with four operations.
 *
 * <p>Collapses the file-system round-trip tools under one name: sending a whole
 * configuration or a single object out to files, and pulling a configuration
 * back in.
 * <ul>
 *   <li>{@code export_configuration_to_xml} - export a whole configuration
 *       project to platform Designer-XML files (delegates to
 *       {@link ConfigurationXmlExporter})</li>
 *   <li>{@code import_configuration_from_xml} - import a configuration from
 *       Designer-XML files into a NEW EDT project (delegates to
 *       {@link ConfigurationXmlImporter}; MUTATING, creates a project)</li>
 *   <li>{@code import_configuration_from_binary} - import a {@code .cf} or
 *       {@code .cfe} into a NEW EDT project through a staging infobase
 *       (delegates to {@link ConfigurationBinaryImporter}; MUTATING, creates a
 *       project)</li>
 *   <li>{@code export_object} - build an external data processor / report DT
 *       project into a binary .epf / .erf file (delegates to
 *       {@link ExportObjectTool}; may reply Pending with a runKey)</li>
 *   <li>{@code export_common_picture} - export a CommonPicture's image bytes to
 *       a file (delegates to {@link CommonPictureExporter})</li>
 *   <li>{@code help} - built-in topic-driven help</li>
 * </ul>
 *
 * <p>Each operation routes to its standalone tool unchanged - params pass
 * through as-is, and the standalone tools stay registered for back-compat.
 * This facade always answers as MARKDOWN, the safest wrapper: it carries any
 * string body regardless of the routed tool's own native response type. An
 * agent that needs a JSON-typed result (structuredContent) from one of the
 * JSON-response standalones should call that standalone directly - the same
 * tradeoff {@code code_search}, {@code diagnostics} and {@code infobase_admin}
 * accept.
 */
public class ConfigIoFacadeTool implements IMcpTool
{
    public static final String NAME = "config_io"; //$NON-NLS-1$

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
        String normalized = JsonUtils.normalizeOperationToken(operation);
        if ("export_infobase_objects".equals(normalized) //$NON-NLS-1$
            || "export_configuration_to_cf".equals(normalized) //$NON-NLS-1$
            || "export_database_configuration".equals(normalized) //$NON-NLS-1$
            || "export_database_extension".equals(normalized)) //$NON-NLS-1$
        {
            // None of these operations has a delegate to name: the facade runs them itself,
            // through a Designer spawned against the infobase. Its own name is the answer, so
            // the road weighs the call by it (HeavyTools names all four). DESCRIBED cannot
            // hold them - that map is the delegate catalog the parameter help reads, and
            // these cases dispatch to none.
            return normalized;
        }
        Supplier<IMcpTool> delegate = DESCRIBED.get(normalized);
        return delegate == null ? null : delegate.get().getName();
    }

    /**
     * Polls an export or a binary import, the two operations whose tools read {@code runKey}.
     * <p>
     * The other operations call {@code execute} and start new work, so a live key of either run
     * must not exempt them.
     * </p>
     *
     * @param domain the registry domain the key was found in
     * @param operation the operation argument; may be {@code null}
     * @return the starter name this call polls, or {@code null}
     */
    @Override
    public String resumes(String domain, String operation)
    {
        String normalized = JsonUtils.normalizeOperationToken(operation);
        if (PendingWorkRegistry.EXPORT.domain().equals(domain)
            && "export_object".equals(normalized)) //$NON-NLS-1$
        {
            return ExportObjectTool.NAME;
        }
        if (PendingWorkRegistry.IMPORT_BINARY.domain().equals(domain)
            && "import_configuration_from_binary".equals(normalized)) //$NON-NLS-1$
        {
            return ConfigurationBinaryImporter.NAME;
        }
        if (PendingWorkRegistry.EXPORT_INFOBASE.domain().equals(domain)
            && "export_infobase_objects".equals(normalized)) //$NON-NLS-1$
        {
            // The facade itself is the starter this run was stamped with, because the operation
            // has no standalone tool of its own.
            return NAME;
        }
        return null;
    }

    private static Map<String, Supplier<IMcpTool>> buildDescribed()
    {
        Map<String, Supplier<IMcpTool>> m = new LinkedHashMap<>();
        m.put("export_configuration_to_xml", ConfigurationXmlExporter::new); //$NON-NLS-1$
        m.put("import_configuration_from_xml", ConfigurationXmlImporter::new); //$NON-NLS-1$
        m.put("export_object", ExportObjectTool::new); //$NON-NLS-1$
        m.put("export_common_picture", CommonPictureExporter::new); //$NON-NLS-1$
        m.put("import_configuration_from_binary", ConfigurationBinaryImporter::new); //$NON-NLS-1$
        m.put("unpack_external_binary", ExternalBinaryUnpacker::new); //$NON-NLS-1$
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
        return "Configuration import / export: round-trip the configuration to XML. " //$NON-NLS-1$
            + "import_configuration_from_xml and import_configuration_from_binary mutate " //$NON-NLS-1$
            + "the workspace (each creates a project) and export_object, " //$NON-NLS-1$
            + "import_configuration_from_binary and export_infobase_objects may reply " //$NON-NLS-1$
            + "Pending with a runKey to resume - the facade only routes, it adds no dryRun. " //$NON-NLS-1$
            + "export_configuration_to_cf dumps the infobase's current configuration (run " //$NON-NLS-1$
            + "update_database first to capture project changes); export_infobase_objects " //$NON-NLS-1$
            + "reads the infobase's own configuration and writes the Designer-XML files to " //$NON-NLS-1$
            + "a destination directory; export_database_configuration and " //$NON-NLS-1$
            + "export_database_extension are the guarded .cf/.cfe dumps - they refuse an " //$NON-NLS-1$
            + "occupied outputPath (overwrite=true overrides) and an infobase that does not " //$NON-NLS-1$
            + "hold the project's current configuration (allowOutOfSync=true overrides), so " //$NON-NLS-1$
            + "an old file can never pass as the result."; //$NON-NLS-1$
    }

    /**
     * What each parameter carries beyond the sentence in its schema.
     * <p>
     * Every client holds the schema for the whole conversation, so it says what the parameter is
     * for in one sentence and names the values a caller picks from. The rest - when a value is
     * refused, what it does to what is already there, what a measurement showed - is answered when
     * operation=help topic=parameters asks for it. The two continue each other rather than
     * repeating, so neither can drift out of step with the other.
     * </p>
     */
    private static final Map<String, String> PARAMETER_RULES = buildParameterRules();

    /**
     * Builds the rules map.
     *
     * @return parameter name to the rules its description no longer carries
     */
    private static Map<String, String> buildParameterRules()
    {
        Map<String, String> rules = new LinkedHashMap<>();
        rules.put("operation", "Pass operation=help without other params for the operation catalog."); //$NON-NLS-1$
        rules.put("platform", "Omit for the newest installed."); //$NON-NLS-1$
        rules.put("projectName", "Required for export_configuration_to_xml, export_object and " //$NON-NLS-1$
            + "export_common_picture. For import_configuration_from_xml and " //$NON-NLS-1$
            + "import_configuration_from_binary this is instead the name of the NEW " //$NON-NLS-1$
            + "project to create (required; must not already exist)."); //$NON-NLS-1$
        rules.put("targetPath", "Feed it to import_configuration_from_xml as importPath afterwards."); //$NON-NLS-1$
        rules.put("applicationId", "Optional - the project's default infobase is used when omitted."); //$NON-NLS-1$
        rules.put("skipValidation", "By default the dump is blocked when export-breakers are found (run " //$NON-NLS-1$
            + "validate_for_export for the full list); skip only to dump a " //$NON-NLS-1$
            + "configuration you have already checked."); //$NON-NLS-1$
        rules.put("objectName", "Optional - required only when the project contains more than one " //$NON-NLS-1$
            + "external object."); //$NON-NLS-1$
        rules.put("objects", "Refused before any Designer starts on an empty list, an address the " //$NON-NLS-1$
            + "project's model does not have, or a child kind other than a form; repeats are " //$NON-NLS-1$
            + "collapsed. The existence check runs against the EDT project's model, the export " //$NON-NLS-1$
            + "reads the infobase."); //$NON-NLS-1$
        rules.put("runKey", "Still pass operation - the facade needs it to know which run you are " //$NON-NLS-1$
            + "collecting."); //$NON-NLS-1$
        rules.put("overwrite", "Read only by export_database_configuration and " //$NON-NLS-1$
            + "export_database_extension. Without it an existing file at outputPath is left " //$NON-NLS-1$
            + "untouched and the call refused; with overwrite=true the file is replaced only " //$NON-NLS-1$
            + "after the new dump has been written and verified."); //$NON-NLS-1$
        rules.put("allowOutOfSync", "Read only by export_database_configuration and " //$NON-NLS-1$
            + "export_database_extension. The refused states are NOT_EQUAL (run update_database " //$NON-NLS-1$
            + "first), LOADING (wait for the synchronization) and an unreadable state (connect " //$NON-NLS-1$
            + "the infobase in EDT)."); //$NON-NLS-1$
        return Collections.unmodifiableMap(rules);
    }

    /** Describes all supported arguments without dispatching an operation. */
    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", "export_configuration_to_xml / import_configuration_from_xml / import_configuration_from_binary / export_object / export_common_picture / export_configuration_to_cf / export_infobase_objects / unpack_external_binary / export_database_configuration / export_database_extension / help (snake_case canonical; camelCase like exportObject accepted). topic=<operation>: what that one takes.", true) //$NON-NLS-1$
            .stringProperty("topic", "Help topic when operation=help; without it - all operations with one-line summaries.") //$NON-NLS-1$
            .stringProperty("find", FacadeHelpSearch.FIND_DESCRIPTION)
            .stringProperty("binaryPath", "import_configuration_from_binary: absolute .cf/.cfe path to import (required).") //$NON-NLS-1$
            .stringProperty("platform", "import_configuration_from_binary: staging infobase platform version (e.g. 8.3.24).") //$NON-NLS-1$
            .stringProperty("extensionName", "import_configuration_from_binary, .cfe only: name to load the extension under; if omitted, taken from the file name. export_database_extension: exact extension name to export (required; list_extension shows installed names).") //$NON-NLS-1$
            .stringProperty("baseConfigurationPath", "import_configuration_from_binary, .cfe only: .cf loaded into the staging infobase first, providing the configuration the extension borrows from.") //$NON-NLS-1$
            .stringProperty("keepXmlPath", "import_configuration_from_binary: keep the intermediate Designer-XML here instead of a temporary directory that is deleted.") //$NON-NLS-1$
            .stringProperty("projectName", "EDT project name; for import operations, the NEW project to create - must not exist.") //$NON-NLS-1$
            .stringProperty("outputPath", "Absolute output path, required by every export. export_configuration_to_xml: Designer-XML dump directory (created if missing; existing contents overwritten). export_object: .epf/.erf file path (extension picks the kind, else auto-detected). export_common_picture: FILE path, or DIRECTORY when allVariants=true. export_configuration_to_cf: .cf file path. export_infobase_objects: DIRECTORY path (must be absent or empty). export_database_configuration / export_database_extension: .cf / .cfe file path - existing file refused unless overwrite=true.") //$NON-NLS-1$
            .stringArrayProperty("objects", "export_infobase_objects: required object addresses from the INFOBASE's configuration - a whole top object (Catalog.Банки / Справочник.Банки), a form (Catalog.Банки.Form.ФормаЭлемента) or a common form (CommonForm.Имя).")
            .stringProperty("importPath", "import_configuration_from_xml: absolute path to the directory of Designer-XML files (required).") //$NON-NLS-1$
            .stringProperty("sourcePath", //$NON-NLS-1$
                "unpack_external_binary: absolute path to the .epf or .erf file to convert " //$NON-NLS-1$
                    + "(required).") //$NON-NLS-1$
            .stringProperty("targetPath", //$NON-NLS-1$
                "unpack_external_binary: directory the XML is written into (required).") //$NON-NLS-1$
            .stringProperty("applicationId", "export_configuration_to_cf / export_database_configuration / export_database_extension: infobase application id (from get_applications).") //$NON-NLS-1$
            .booleanProperty("overwrite", "export_database_configuration / export_database_extension: replace an existing file at outputPath (default false - occupied path refused).") //$NON-NLS-1$
            .booleanProperty("allowOutOfSync", "export_database_configuration / export_database_extension: dump while the infobase lacks the project's current configuration (default false - the dump is refused instead of silently missing changes; run update_database first).") //$NON-NLS-1$
            .stringProperty("skipValidation", //$NON-NLS-1$
                "export_configuration_to_cf: pass 'true' to skip the built-in " //$NON-NLS-1$
                    + "validate_for_export guard.") //$NON-NLS-1$
            .stringProperty("baseProjectName", //$NON-NLS-1$
                "Both imports, for an extension: the project of the configuration it extends.") //$NON-NLS-1$
            .stringProperty("xmlVersion", "import_configuration_from_xml: platform XML format version (e.g. 8.3.20); omit to auto-detect.") //$NON-NLS-1$
            .stringProperty("objectName", //$NON-NLS-1$
                "export_object: object name within the project.") //$NON-NLS-1$
            .stringProperty("timeoutSeconds", "export_object: soft timeout in seconds before returning Pending JSON with runKey (default 30, range 5-120, clamped); same for import_configuration_from_binary (staging run) and export_infobase_objects (Designer run).") //$NON-NLS-1$
            .stringProperty("runKey", "export_object, import_configuration_from_binary, export_infobase_objects: resume a Pending run; other params ignored once runKey is supplied.") //$NON-NLS-1$
            .stringProperty("name", "export_common_picture: required CommonPicture name - 'CommonPicture.<Name>' or bare '<Name>'.") //$NON-NLS-1$
            .stringProperty("variant", "export_common_picture, multi-variant only: one DPI tier by manifest entry name (e.g. '200.png'), bare scale ('200') or screenDensity token ('hdpi').") //$NON-NLS-1$
            .booleanProperty("allVariants", "export_common_picture, multi-variant only: extract every zip entry into outputPath as a directory (default false).") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    /**
     * The preset checks {@link #execute} applies to an operation, in the order it applies them.
     * <p>
     * Every operation this facade folds in is keyed on its own name - that IS the folded tool's
     * name - so one check is enough for each. An operation with no tool of its own is in nobody's
     * disabled set and passes. The gated routes are a second check of their own inside their
     * branches and are not part of this list. The method is public because the route guidance reads
     * the same list the call runs, and it lives in another package.
     * </p>
     *
     * @param operation the normalized operation name; may be {@code null}
     * @return the checks, never {@code null}; empty when there is no operation to check
     */
    public static List<GateCheck> gateChecksOf(String operation)
    {
        return operation == null ? Collections.emptyList()
            : Collections.singletonList(GateCheck.preset(operation));
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String operation = JsonUtils.extractStringArgument(params, "operation"); //$NON-NLS-1$
        if (operation == null || operation.isBlank())
        {
            return ToolResult.error("operation is required. Allowed: " //$NON-NLS-1$
                + "export_configuration_to_xml / import_configuration_from_xml / " //$NON-NLS-1$
                + "import_configuration_from_binary / export_object / export_common_picture / " //$NON-NLS-1$
                + "export_configuration_to_cf / export_infobase_objects / " //$NON-NLS-1$
                + "export_database_configuration / export_database_extension / " //$NON-NLS-1$
                + "unpack_external_binary / help.").toJson(); //$NON-NLS-1$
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
        List<GateCheck> gateChecks = gateChecksOf(operation);
        String gateRefusal = GateCheck.firstRefusal(gateChecks);
        if (gateRefusal != null)
        {
            return ToolResult.error(gateRefusal).put("operation", operation).toJson(); //$NON-NLS-1$
        }
        switch (operation)
        {
            case "export_configuration_to_xml": //$NON-NLS-1$
                return new ConfigurationXmlExporter().execute(params);
            case "import_configuration_from_xml": //$NON-NLS-1$
                return new ConfigurationXmlImporter().execute(params);
            case "import_configuration_from_binary": //$NON-NLS-1$
                // Gated rather than called straight, for the same reason as
                // unpack_external_binary: this one starts a Designer and creates an
                // infobase, and a facade delegating in Java never passes the router where a
                // disabled tool is refused.
                return gatedRoute(ConfigurationBinaryImporter.NAME,
                    () -> new ConfigurationBinaryImporter().execute(params));
            case "export_object": //$NON-NLS-1$
                return new ExportObjectTool().execute(params);
            case "export_common_picture": //$NON-NLS-1$
                return new CommonPictureExporter().execute(params);
            case "unpack_external_binary": //$NON-NLS-1$
                // Routed through the gate rather than called straight: a facade delegating in Java
                // never passes McpRequestRouter, which is where a disabled tool is refused. Without
                // this, switching the Applications group off would still let this start a Designer
                // and write files, because config_io itself stays on.
                return gatedRoute(ExternalBinaryUnpacker.NAME,
                    () -> new ExternalBinaryUnpacker().execute(params));
            case "export_configuration_to_cf": //$NON-NLS-1$
                return exportConfigurationCfMarkdown(params);
            case "export_database_configuration": //$NON-NLS-1$
                return exportDatabaseConfigurationMarkdown(params);
            case "export_database_extension": //$NON-NLS-1$
                return exportDatabaseExtensionMarkdown(params);
            case "export_infobase_objects": //$NON-NLS-1$
                // Routed through the gate rather than called straight: this operation writes
                // files and runs a Designer against the infobase, exactly what the applications
                // group's export stands for, and a facade delegating in Java never passes
                // McpRequestRouter - which is where a disabled tool is refused. Keyed on the
                // grouped export's name because the operation has no standalone of its own, and a
                // preset's disabled set may only name grouped tools.
                return gatedRoute("export_configuration_to_xml", //$NON-NLS-1$
                    () -> exportInfobaseObjects(params));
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
            sb.append("# config_io - operations\n\n"); //$NON-NLS-1$
            sb.append("- **export_configuration_to_xml** - export a whole configuration " //$NON-NLS-1$
                + "project to Designer-XML files (DumpConfigToFiles format). Synchronous, " //$NON-NLS-1$
                + "overwrites outputPath.\n"); //$NON-NLS-1$
            sb.append("- **import_configuration_from_xml** - import a configuration from " //$NON-NLS-1$
                + "Designer-XML files into a NEW EDT project. Rejects a pre-existing project " //$NON-NLS-1$
                + "name. MUTATING (creates a project).\n"); //$NON-NLS-1$
            sb.append("- **import_configuration_from_binary** - import a .cf or .cfe into a " //$NON-NLS-1$
                + "NEW EDT project, through a staging infobase that is created and deleted " //$NON-NLS-1$
                + "here. Never touches an existing project's infobase. Runs the thick client " //$NON-NLS-1$
                + "and may reply Pending with a runKey (50 s measured on 157 MB). MUTATING " //$NON-NLS-1$
                + "(creates a project).\n"); //$NON-NLS-1$
            sb.append("- **export_object** - build an external data processor / report DT " //$NON-NLS-1$
                + "project into a binary .epf / .erf file. May reply Pending with a runKey.\n"); //$NON-NLS-1$
            sb.append("- **export_common_picture** - export a CommonPicture's image bytes to " //$NON-NLS-1$
                + "a file.\n"); //$NON-NLS-1$
            sb.append("- **export_configuration_to_cf** - dump the infobase's current MAIN " //$NON-NLS-1$
                + "configuration to a binary .cf file via the 1C thick client (DESIGNER). " //$NON-NLS-1$
                + "Run update_database first to capture the project's latest changes. " //$NON-NLS-1$
                + "validate_for_export then runs automatically and blocks the dump on " //$NON-NLS-1$
                + "dump-breakers (e.g. <help> without its HTML); pass skipValidation=true to " //$NON-NLS-1$
                + "override. Synchronous.\n"); //$NON-NLS-1$
            sb.append("- **export_infobase_objects** - export selected objects of the INFOBASE's " //$NON-NLS-1$
                + "configuration (not the EDT project's) to hierarchical Designer-XML: whole " //$NON-NLS-1$
                + "top objects, forms and common forms, named in objects[]. Edits made in the " //$NON-NLS-1$
                + "Configurator become visible this way. May reply Pending with a runKey.\n"); //$NON-NLS-1$
            sb.append("- **export_database_configuration** - the guarded .cf dump of the " //$NON-NLS-1$
                + "infobase's MAIN configuration: refuses an existing outputPath " //$NON-NLS-1$
                + "(overwrite=true overrides) and an infobase out of sync with the project " //$NON-NLS-1$
                + "(allowOutOfSync=true overrides), so an old file can never pass as the " //$NON-NLS-1$
                + "result. Synchronous.\n"); //$NON-NLS-1$
            sb.append("- **export_database_extension** - the same guarded dump for a named " //$NON-NLS-1$
                + "configuration extension, to a .cfe file (extensionName required). " //$NON-NLS-1$
                + "Synchronous.\n"); //$NON-NLS-1$
            sb.append("- **unpack_external_binary** - turn a binary .epf or .erf into XML " //$NON-NLS-1$
                + "sources. The first of two steps: import the XML afterwards to get a " //$NON-NLS-1$
                + "project.\n"); //$NON-NLS-1$
            sb.append("- **help** - this catalog. Pass topic=workflow for the operation-picker " //$NON-NLS-1$
                + "guide. The standalone tools behind the operations stay callable.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if ("workflow".equals(topic)) //$NON-NLS-1$
        {
            StringBuilder sb = new StringBuilder();
            sb.append("# config_io - operation picker\n\n"); //$NON-NLS-1$
            sb.append("| Goal | Operation |\n"); //$NON-NLS-1$
            sb.append("|------|-----------|\n"); //$NON-NLS-1$
            sb.append("| Dump the whole configuration to XML for VCS / exchange | " //$NON-NLS-1$
                + "export_configuration_to_xml |\n"); //$NON-NLS-1$
            sb.append("| Load a configuration from XML into a brand-new project | " //$NON-NLS-1$
                + "import_configuration_from_xml |\n"); //$NON-NLS-1$
            sb.append("| Somebody sent me the configuration or extension as one .cf/.cfe file | " //$NON-NLS-1$
                + "import_configuration_from_binary |\n"); //$NON-NLS-1$
            sb.append("| Build an external data processor / report into .epf/.erf | " //$NON-NLS-1$
                + "export_object |\n"); //$NON-NLS-1$
            sb.append("| Pull a CommonPicture's image bytes out to a file | " //$NON-NLS-1$
                + "export_common_picture |\n"); //$NON-NLS-1$
            sb.append("| Dump the whole configuration to a binary .cf file | " //$NON-NLS-1$
                + "export_configuration_to_cf (infobase's current config; update_database first) |\n"); //$NON-NLS-1$
            sb.append("| Dump a .cf/.cfe that must provably be this run's product (an old file " //$NON-NLS-1$
                + "must not pass, unsaved changes must not be missed) | " //$NON-NLS-1$
                + "export_database_configuration / export_database_extension |\n"); //$NON-NLS-1$
            sb.append("| Pull a few objects out of the infobase itself (changes made in the " //$NON-NLS-1$
                + "Configurator) | export_infobase_objects |\n"); //$NON-NLS-1$
            return sb.toString();
        }
        return FacadeParameterHelp.answer(topic, DESCRIBED, OPS.keySet(),
            "workflow", "ConfigIoFacadeTool", schema, PARAMETER_RULES, //$NON-NLS-1$
            buildHelp(null, null, schema));
    }

    /**
     * Exports selected objects of the INFOBASE's configuration to Designer-XML, through
     * {@link InfobaseObjectsExporter}. The arguments are read here and handed down as values: the
     * operation's own dispatch runs on a worker of its own domain and answers through the
     * soft-timeout / runKey protocol.
     *
     * @param params the call arguments
     * @return the operation's JSON answer, or its Pending envelope
     */
    private static String exportInfobaseObjects(Map<String, String> params)
    {
        return InfobaseObjectsExporter.dispatchExport(params,
            JsonUtils.extractStringArgument(params, "projectName"), //$NON-NLS-1$
            JsonUtils.extractStringArgument(params, "applicationId"), //$NON-NLS-1$
            JsonUtils.extractArrayArgument(params, "objects"), //$NON-NLS-1$
            JsonUtils.extractStringArgument(params, "outputPath"), //$NON-NLS-1$
            JsonUtils.extractStringArgument(params, "runKey"), //$NON-NLS-1$
            InfobaseObjectsExporter.EDT_ENV, InfobaseObjectsExporter.EDT_IO, NAME);
    }

    /**
     * Runs an operation only when the tool behind it is enabled.
     * <p>
     * A facade that delegates in Java never passes {@code McpRequestRouter}, and the router is where
     * a disabled tool is refused. Only the routes added with this are covered; the older ones here
     * still delegate directly, which is a gap of its own rather than something this introduces.
     * </p>
     *
     * @param op the tool name whose setting decides
     * @param run what to do when it is enabled
     * @return the operation's reply, or the refusal
     */
    private static String gatedRoute(String op, java.util.function.Supplier<String> run)
    {
        String gate = ToolGate.gateOrNull(op);
        return gate != null ? ToolResult.error(gate).put("operation", op).toJson() : run.get(); //$NON-NLS-1$
    }

    private static Map<String, String> buildOpsCatalog()
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (String op : Arrays.asList(
            "export_configuration_to_xml", "import_configuration_from_xml", //$NON-NLS-1$ //$NON-NLS-2$
            "import_configuration_from_binary", //$NON-NLS-1$
            "export_object", "export_common_picture", //$NON-NLS-1$ //$NON-NLS-2$
            "export_configuration_to_cf", "unpack_external_binary", //$NON-NLS-1$ //$NON-NLS-2$
            "export_infobase_objects", "export_database_configuration", //$NON-NLS-1$ //$NON-NLS-2$
            "export_database_extension")) //$NON-NLS-1$
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }

    /**
     * Dumps the project's infobase main configuration to a {@code .cf} file through the
     * 1C thick client and renders the result as the facade's MARKDOWN.
     * <p>
     * The {@code .cf} reflects the infobase's CURRENT configuration; run {@code update_database}
     * first to capture project changes. {@code validate_for_export} then runs automatically and
     * blocks the dump on export-breakers (e.g. a missing help HTML); skipValidation=true overrides.
     *
     * @param params the call arguments (projectName / applicationId / outputPath)
     * @return the MARKDOWN report
     */
    private static String exportConfigurationCfMarkdown(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, "applicationId"); //$NON-NLS-1$
        String outputPath = JsonUtils.extractStringArgument(params, "outputPath"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName is required for export_configuration_to_cf."; //$NON-NLS-1$
        }
        if (outputPath == null || outputPath.isEmpty())
        {
            return "Error: outputPath is required for export_configuration_to_cf (.cf file path)."; //$NON-NLS-1$
        }

        // Pre-export guard: by default block the dump when validate_for_export finds export-breakers
        // (XDTO/XML defects that pass get_project_errors but crash the platform dump). Read-only scan;
        // opt out with skipValidation=true for a configuration already checked.
        boolean skipValidation =
            JsonUtils.extractBooleanArgument(params, "skipValidation", false); //$NON-NLS-1$
        if (!skipValidation)
        {
            IProject project = ProjectResolver.resolve(projectName);
            if (project != null)
            {
                ValidateForExportTool.ExportScan scan =
                    new ValidateForExportTool().scanForExport(project, null, null, 25);
                if (scan.error != null)
                {
                    // A guard that cannot run has not cleared anything. Falling through here would
                    // dump the .cf on the strength of a check that never happened, and the dump is
                    // exactly what these defects crash - so refuse and make the caller say
                    // skipValidation=true if they mean to export unchecked.
                    return preExportScanRefusal(scan.error);
                }
                if (scan.findingsCount > 0)
                {
                    StringBuilder block = new StringBuilder();
                    block.append("# export_configuration_to_cf - blocked by validate_for_export\n\n"); //$NON-NLS-1$
                    block.append("**").append(scan.findingsCount).append(" export-breaker(s) found"); //$NON-NLS-1$ //$NON-NLS-2$
                    if (scan.limited)
                    {
                        block.append(" (first shown: ").append(scan.findings.size()).append(')'); //$NON-NLS-1$
                    }
                    block.append("** - the .cf was NOT dumped. These defects pass get_project_errors " //$NON-NLS-1$
                        + "but crash the platform dump.\n\n"); //$NON-NLS-1$
                    block.append("| file | check | severity | line | message |\n"); //$NON-NLS-1$
                    block.append("|---|---|---|---|---|\n"); //$NON-NLS-1$
                    for (Map<String, Object> finding : scan.findings)
                    {
                        String msg = String.valueOf(finding.get("message")).replace("|", "\\|"); //$NON-NLS-1$ //$NON-NLS-2$
                        block.append("| ").append(MarkdownTableHelper.escapeForTable(String.valueOf(finding.get("file")))) //$NON-NLS-1$ //$NON-NLS-2$
                            .append(" | ").append(MarkdownTableHelper.escapeForTable(String.valueOf(finding.get("check")))) //$NON-NLS-1$ //$NON-NLS-2$
                            .append(" | ").append(MarkdownTableHelper.escapeForTable(String.valueOf(finding.get("severity")))) //$NON-NLS-1$ //$NON-NLS-2$
                            .append(" | ").append(finding.get("line")) //$NON-NLS-1$ //$NON-NLS-2$
                            .append(" | ").append(MarkdownTableHelper.escapeForTable(msg)).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    block.append("\nFix the findings (or run `validate_for_export` for the full list), " //$NON-NLS-1$
                        + "then retry. Pass **skipValidation=true** to dump anyway.\n"); //$NON-NLS-1$
                    return block.toString();
                }
            }
        }

        BmInfobaseExtensionHelper.ExportResult res =
            BmInfobaseExtensionHelper.exportConfigurationCf(projectName, applicationId, outputPath);
        StringBuilder out = new StringBuilder();
        if (!res.ok && res.outputNotProven)
        {
            appendUnverifiedExport(out, "export_configuration_to_cf", res); //$NON-NLS-1$
            return out.toString();
        }
        if (isInvalidOutputPathFailure(res))
        {
            return invalidOutputPathReport("export_configuration_to_cf", res); //$NON-NLS-1$
        }
        out.append("# export_configuration_to_cf\n\n"); //$NON-NLS-1$
        if (res.ok)
        {
            out.append("**Exported:** ").append(MarkdownContainment.data(res.outputPath)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            out.append("- size: ").append(res.sizeBytes).append(" bytes\n"); //$NON-NLS-1$ //$NON-NLS-2$
            appendExportProof(out, res);
            if (res.infobaseName != null && !res.infobaseName.isEmpty())
            {
                out.append("- infobase: ").append(MarkdownContainment.data(res.infobaseName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            out.append("\nThe .cf holds the infobase's CURRENT configuration. Run `update_database` " //$NON-NLS-1$
                + "first to capture the EDT project's latest changes, and `validate_for_export` to " //$NON-NLS-1$
                + "catch export-breakers (e.g. a <help> page without its HTML file) before dumping.\n"); //$NON-NLS-1$
        }
        else
        {
            out.append("**Failed:** ").append(MarkdownContainment.data(res.error)).append("\n"); //$NON-NLS-1$
            if (res.failureKind != null)
            {
                out.append("- failureKind: ").append(res.failureKind).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (res.infobaseName != null && !res.infobaseName.isEmpty())
            {
                out.append("- infobase: ").append(MarkdownContainment.data(res.infobaseName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return out.toString();
    }

    /**
     * Renders the refusal for a pre-export scan that did not complete.
     * <p>
     * The scan diagnostic is data and passes through {@link MarkdownContainment#data(String)}.
     * The report opens with the Markdown error shape so the wire marks it as {@code isError}; on
     * that path the wire contains the whole answer too, so the report itself uses no heading,
     * fence or quote line start for that pass to escape.
     * </p>
     *
     * @param scanError the scan diagnostic, never {@code null} on the refusal path
     * @return the MARKDOWN refusal
     */
    public static String preExportScanRefusal(String scanError)
    {
        return "**Error:** export_configuration_to_cf - the pre-export scan could not complete, " //$NON-NLS-1$
            + "so the .cf was not exported.\n\n" //$NON-NLS-1$
            + "The configuration has not been checked, so nothing vouches for it:\n\n" //$NON-NLS-1$
            + MarkdownContainment.data(scanError) + "\n\n" //$NON-NLS-1$
            + "Run `validate_for_export` to see the failure in full, or pass " //$NON-NLS-1$
            + "**skipValidation=true** to dump without the check.\n"; //$NON-NLS-1$
    }

    /**
     * The guarded .cf dump behind {@code export_database_configuration}: the infobase's
     * MAIN configuration, refused on an occupied outputPath (overwrite=true overrides) and
     * on an infobase out of sync with the project (allowOutOfSync=true overrides).
     *
     * @param params the call arguments (projectName / applicationId / outputPath / overwrite
     *               / allowOutOfSync)
     * @return the MARKDOWN report
     */
    private static String exportDatabaseConfigurationMarkdown(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, "applicationId"); //$NON-NLS-1$
        String outputPath = JsonUtils.extractStringArgument(params, "outputPath"); //$NON-NLS-1$
        boolean overwrite = JsonUtils.extractBooleanArgument(params, "overwrite", false); //$NON-NLS-1$
        boolean allowOutOfSync =
            JsonUtils.extractBooleanArgument(params, "allowOutOfSync", false); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName is required for export_database_configuration."; //$NON-NLS-1$
        }
        if (outputPath == null || outputPath.isEmpty())
        {
            return "Error: outputPath is required for export_database_configuration (.cf file path)."; //$NON-NLS-1$
        }

        BmInfobaseExtensionHelper.ExportResult res = BmInfobaseExtensionHelper
            .exportDatabaseConfiguration(projectName, applicationId, outputPath, overwrite,
                allowOutOfSync);
        return databaseExportMarkdown("export_database_configuration", res); //$NON-NLS-1$
    }

    /**
     * The guarded .cfe dump behind {@code export_database_extension}: one named
     * configuration extension, under the same refusals as
     * {@link #exportDatabaseConfigurationMarkdown(Map)}.
     *
     * @param params the call arguments (projectName / applicationId / extensionName /
     *               outputPath / overwrite / allowOutOfSync)
     * @return the MARKDOWN report
     */
    private static String exportDatabaseExtensionMarkdown(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, "applicationId"); //$NON-NLS-1$
        String extensionName = JsonUtils.extractStringArgument(params, "extensionName"); //$NON-NLS-1$
        String outputPath = JsonUtils.extractStringArgument(params, "outputPath"); //$NON-NLS-1$
        boolean overwrite = JsonUtils.extractBooleanArgument(params, "overwrite", false); //$NON-NLS-1$
        boolean allowOutOfSync =
            JsonUtils.extractBooleanArgument(params, "allowOutOfSync", false); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName is required for export_database_extension."; //$NON-NLS-1$
        }
        if (extensionName == null || extensionName.isEmpty())
        {
            return "Error: extensionName is required for export_database_extension (use " //$NON-NLS-1$
                + "list_extension to see installed names)."; //$NON-NLS-1$
        }
        if (outputPath == null || outputPath.isEmpty())
        {
            return "Error: outputPath is required for export_database_extension (.cfe file path)."; //$NON-NLS-1$
        }

        BmInfobaseExtensionHelper.ExportResult res = BmInfobaseExtensionHelper
            .exportDatabaseExtension(projectName, applicationId, extensionName, outputPath,
                overwrite, allowOutOfSync);
        return databaseExportMarkdown("export_database_extension", res); //$NON-NLS-1$
    }

    /**
     * Renders the guarded .cf/.cfe dump result as the facade's MARKDOWN.
     *
     * @param operation the operation the report is headed with
     * @param res the export result
     * @return the MARKDOWN report
     */
    private static String databaseExportMarkdown(String operation,
        BmInfobaseExtensionHelper.ExportResult res)
    {
        StringBuilder out = new StringBuilder();
        if (!res.ok && res.outputNotProven)
        {
            appendUnverifiedExport(out, operation, res);
            return out.toString();
        }
        if (isInvalidOutputPathFailure(res))
        {
            return invalidOutputPathReport(operation, res);
        }
        out.append("# ").append(operation).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (res.ok)
        {
            out.append("**Exported:** ").append(MarkdownContainment.data(res.outputPath)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            out.append("- size: ").append(res.sizeBytes).append(" bytes\n"); //$NON-NLS-1$ //$NON-NLS-2$
            appendExportProof(out, res);
            if (res.extensionName != null && !res.extensionName.isEmpty())
            {
                out.append("- extension: ").append(MarkdownContainment.data(res.extensionName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (res.infobaseName != null && !res.infobaseName.isEmpty())
            {
                out.append("- infobase: ").append(MarkdownContainment.data(res.infobaseName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            out.append("\nThe file was written by this call and verified before it reached " //$NON-NLS-1$
                + "outputPath: an occupied destination is refused unless overwrite=true, and " //$NON-NLS-1$
                + "a dump that would miss project changes not yet in the infobase is refused " //$NON-NLS-1$
                + "unless allowOutOfSync=true.\n"); //$NON-NLS-1$
        }
        else
        {
            out.append("**Failed:** ").append(MarkdownContainment.data(res.error)).append("\n"); //$NON-NLS-1$
            if (res.failureKind != null)
            {
                out.append("- failureKind: ").append(res.failureKind).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (res.infobaseName != null && !res.infobaseName.isEmpty())
            {
                out.append("- infobase: ").append(MarkdownContainment.data(res.infobaseName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return out.toString();
    }

    /**
     * Whether the export refused its output path before asking the platform to export.
     *
     * @param res the export result
     * @return whether it is the early invalidOutputPath refusal
     */
    private static boolean isInvalidOutputPathFailure(BmInfobaseExtensionHelper.ExportResult res)
    {
        return !res.ok && ErrorTags.INVALID_OUTPUT_PATH.wire().equals(res.failureKind);
    }

    /**
     * Renders the early output-path refusal of a .cf/.cfe export in the wire error shape.
     * <p>
     * The report opens with {@code **Error:**} so the router's failure reading marks the answer as
     * {@code isError} and keeps it as a text block. The operation, the reason and the failure kind
     * stay in it. It carries no heading, fence or quote line start, so the wire containment pass
     * leaves the refusal as written.
     * </p>
     *
     * @param operation the operation the report is headed with
     * @param res the refused export result
     * @return the MARKDOWN refusal
     */
    private static String invalidOutputPathReport(String operation,
        BmInfobaseExtensionHelper.ExportResult res)
    {
        StringBuilder out = new StringBuilder();
        out.append("**Error:** ").append(operation).append(" - ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(MarkdownContainment.data(res.error)).append("\n"); //$NON-NLS-1$
        if (res.failureKind != null)
        {
            out.append("- failureKind: ").append(res.failureKind).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (res.infobaseName != null && !res.infobaseName.isEmpty())
        {
            out.append("- infobase: ").append(MarkdownContainment.data(res.infobaseName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return out.toString();
    }

    /**
     * Adds the proof fields a successful export has to carry: whether this call's write was
     * verified, whether it created or replaced the file, and the file's modification time.
     *
     * @param out the report being built
     * @param res the verified export result
     */
    private static void appendExportProof(StringBuilder out,
        BmInfobaseExtensionHelper.ExportResult res)
    {
        out.append("- exportVerified: ").append(res.exportVerified).append("\n"); //$NON-NLS-1$ //$NON-NLS-1$
        out.append("- exportDisposition: ").append(res.exportDisposition).append("\n"); //$NON-NLS-1$ //$NON-NLS-1$
        if (res.modifiedAt != null)
        {
            out.append("- modifiedAt: ").append(res.modifiedAt).append("\n"); //$NON-NLS-1$ //$NON-NLS-1$
        }
    }

    /**
     * Reports an export whose platform call returned but whose write this call cannot prove.
     * <p>
     * The heading starts with the refusal marker so the wire marks the answer as an error, and
     * the report carries {@code exportVerified: false} with the path, size and modification time
     * it observed. It never says the export succeeded, and it does not run another export.
     * </p>
     *
     * @param out the report being built
     * @param operation the operation name
     * @param res the unverified result
     */
    private static void appendUnverifiedExport(StringBuilder out, String operation,
        BmInfobaseExtensionHelper.ExportResult res)
    {
        out.append("**Error:** ").append(operation) //$NON-NLS-1$
            .append(" returned success, but this call's write to the output was not confirmed.\n\n"); //$NON-NLS-1$
        out.append(MarkdownContainment.data(res.error)).append("\n\n"); //$NON-NLS-1$
        out.append("- exportVerified: false\n"); //$NON-NLS-1$
        out.append("- exportDisposition: ").append(res.exportDisposition).append("\n"); //$NON-NLS-1$
        out.append("- path: ").append(MarkdownContainment.data(res.outputPath)).append("\n"); //$NON-NLS-1$
        if (res.sizeBytes > 0)
        {
            out.append("- sizeBytes: ").append(res.sizeBytes).append("\n"); //$NON-NLS-1$
        }
        if (res.modifiedAt != null)
        {
            out.append("- modifiedAt: ").append(res.modifiedAt).append("\n"); //$NON-NLS-1$
        }
        if (res.failureKind != null)
        {
            out.append("- failureKind: ").append(res.failureKind).append("\n"); //$NON-NLS-1$
        }
        out.append("\nThe file could be what an earlier call left; a new export was not started to " //$NON-NLS-1$
            + "replace it. Check the path and remove or replace the file before exporting again.\n"); //$NON-NLS-1$
    }
}
