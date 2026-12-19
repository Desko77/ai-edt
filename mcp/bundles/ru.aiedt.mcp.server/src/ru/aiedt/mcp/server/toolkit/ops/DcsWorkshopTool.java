/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.IRuntimeVersionSupport;
import com._1c.g5.v8.dt.platform.version.Version;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.BmDcsHelper;
import ru.aiedt.mcp.server.support.DcsSchemaRestorer;
import ru.aiedt.mcp.server.support.DcsSettingsImpact;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.support.BmDefinedTypeHelper;
import ru.aiedt.mcp.server.support.BmFormHelper;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.FacadeHelpSearch;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.support.ParameterHelp;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.QlValidator;

/**
 * DCS schema constructor — наш {@code edit_metadata} DCS group,
 * как отдельный per-domain tool (см. план 1.35-1.36).
 * <p>
 * <b>1.35:</b> 10 functional operations + help. Auto-validation запросов через
 * существующий {@code com._1c.g5.v8.dt.ql.dcs.resource} парсер. DCS direct save
 * в расширения через {@link ru.aiedt.mcp.server.support.DcsExtensionExportHelper}
 * автоматически после каждой mutation operation.
 * <p>
 * <b>1.36:</b> +17 ops для settings/appearance/variants + expression validation.
 * Обновление: добавить case в dispatch + handler метод.
 */
public class DcsWorkshopTool implements IMcpTool
{
    /** The dataset property whose value is a whole query. */
    private static final String QUERY_PROPERTY = "query"; //$NON-NLS-1$

    /** A link property whose value is a DCS expression. */
    private static final String SOURCE_EXPRESSION = "sourceExpression"; //$NON-NLS-1$

    /** The other one. */
    private static final String DESTINATION_EXPRESSION = "destinationExpression"; //$NON-NLS-1$

    /**
     * The operation that makes a settings variant. Named wherever a caller has to be told how to
     * get a variant that does not exist yet, so the text and the structured tag cannot disagree.
     */
    private static final String ADD_SETTINGS_VARIANT = "add_settings_variant"; //$NON-NLS-1$

    public static final String NAME = "dcs_workshop"; //$NON-NLS-1$

    /**
     * The capability name the write operations of this facade are preset-gated by. Not a tool:
     * nothing registers it and no group lists it - {@code ToolProfile.writersOutsideWriteGroups()}
     * carries it, and a preset that blocks writing disables it, which the gate in {@code execute}
     * asks about before the first action of a writing call.
     */
    static final String WRITE_DOOR = "dcs_workshop_writes"; //$NON-NLS-1$

    /**
     * Says whether the active preset blocks this facade's writes.
     * <p>
     * Every catalogued operation mutates the schema or its settings; a {@code dryRun} preview
     * rolls its transaction back and persists nothing, so it is not a write the preset has an
     * opinion about. Package visibility: the tests hold the decision to the same presets the
     * flow asks.
     * </p>
     *
     * @param dryRun whether the call previews only
     * @return the gate's rejection text, or {@code null} when the operation may run
     */
    static String presetWriteGate(boolean dryRun)
    {
        return dryRun ? null : ToolGate.gateWriteDoor(WRITE_DOOR);
    }

    /**
     * Single source of truth for schema-mutation operations: op name -> handler
     * applied on the DCS schema inside the BM write transaction. dispatch(), the
     * OPS allowlist and applySchemaMutation() all derive from this, so the three
     * levels can never drift apart (the recurring "OPS-listed but undispatched"
     * bug class). Declared before OPS so the field initializer order builds it first.
     */
    private final Map<String, MutationHandler> mutations = buildMutationRegistry();

    /**
     * The operations that act on composition settings rather than on a schema, and so apply to a
     * form's dynamic list as well as to a schema in a template.
     * <p>
     * Every one of these reaches its target through {@code settingsToWorkOn}, which is what
     * makes the second address work without a handler being copied. An operation absent from this
     * set is refused on a list by name; an operation added to the tool that belongs here must be
     * added here too, and {@code DynamicListTakesOnlySettingsOperationsTest} holds the set to the
     * shape of the catalog.
     * </p>
     */
    static final Set<String> SETTINGS_OPS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(
            "add_appearance", "add_chart", "add_filter", "add_filter_group", "add_grouping", "add_order",
            "add_settings_chart", "add_settings_filter_group", "add_settings_order",
            "add_settings_selected_field", "add_settings_table", "add_user_field",
            "clear_settings_selected_fields", "deselect_field", "remove_appearance",
            "remove_conditional_appearance", "remove_settings_filter", "remove_settings_item",
            "remove_settings_order", "remove_settings_selected_field", "remove_user_field",
            "select_field", "set_output_param", "set_output_parameter", "set_param_value",
            "set_settings_item_user_mode", "set_settings_parameter", "set_user_field")));

    /** Advertised operation catalog (allowlist + help + suggest), derived from the registry. */
    private final Map<String, String> OPS = buildOpsCatalog();

    /** One schema-mutation operation, applied on the resolved DCS schema inside the BM tx. */
    @FunctionalInterface
    private interface MutationHandler
    {
        Object apply(Map<String, String> params, EObject schema, IProject project) throws Exception;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "DCS schema constructor for reports / data processors / register macros. Pass operation=<name>; operation=help has the catalog, and topic=parameters the full parameter rules. queryText and expressions are validated before write. A settings write that leaves a filter comparing against nothing, or a standard period with no dates, answers settingsWarnings - a warning, not a refusal. Removing a dataset, field, parameter, calculated field or total lists the settings that still reference it (affectedSettings) and clears nothing. Extension projects save the .dcs file automatically."; //$NON-NLS-1$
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
        rules.put("formFqn", "Pass with attributeName instead of objectName to work on the list's " //$NON-NLS-1$
            + "settings"); //$NON-NLS-1$
        rules.put("templateName", "Default follows the configuration script variant: " //$NON-NLS-1$
            + "ОсновнаяСхемаКомпоновкиДанных (Russian) / MainDataCompositionSchema " //$NON-NLS-1$
            + "(English)"); //$NON-NLS-1$
        rules.put("parentPath", "Omitted means the root of the structure. Space around a step is " //$NON-NLS-1$
            + "ignored, and a step matches a group name ignoring case. A group a name cannot " //$NON-NLS-1$
            + "reach - one with no name, with a dot in it, or one of two with the same name - " //$NON-NLS-1$
            + "is addressed by its position at its level, as [0]."); //$NON-NLS-1$
        rules.put("use", "set_settings_parameter: omitted leaves the flag. Setting value turns " //$NON-NLS-1$
            + "it on. A call that passes neither value, userSettingID nor use changes nothing " //$NON-NLS-1$
            + "and is refused."); //$NON-NLS-1$
        rules.put("variantName", "A settings write changes only the named variant. If the schema has " //$NON-NLS-1$
            + "one variant, you can omit variantName. For an empty schema, the write can create its " //$NON-NLS-1$
            + "first variant. If there are several variants and none is selected, nothing is written: " //$NON-NLS-1$
            + "settingsVariantRequired lists the names. To create another variant, use " //$NON-NLS-1$
            + ADD_SETTINGS_VARIANT + " with name and optional presentation. For " //$NON-NLS-1$
            + "remove_conditional_appearance, target can also name an existing variant. " //$NON-NLS-1$
            + "A dynamic list has no variants and refuses variantName."); //$NON-NLS-1$
        rules.put("field", "Also the SELECT-list field for add_query_field / remove_query_field. " //$NON-NLS-1$
            + "Also the field of a conditional appearance's filter (add_appearance), and the " //$NON-NLS-1$
            + "field-match branch of remove_settings_filter / remove_settings_order " //$NON-NLS-1$
            + "(the alternative to index). A name matches ignoring case."); //$NON-NLS-1$
        rules.put("appearance", "Font='Arial,12,bold', colors='#RRGGBB'. Keys: " //$NON-NLS-1$
            + "TextColor, BackColor, BorderColor, Font, Format or their Russian equivalents."); //$NON-NLS-1$
        rules.put("overwriteModel", "The model's schema is written to a backup beside the file first. " //$NON-NLS-1$
            + "Default false: a differing schema is reported and left alone."); //$NON-NLS-1$
        rules.put("dataObjectName", "Distinct from objectName, which names the owner whose schema is being " //$NON-NLS-1$
            + "edited."); //$NON-NLS-1$
        rules.put("groupName", "For add_total_template, the first of the two that cross."); //$NON-NLS-1$
        rules.put("schemaTemplateName", "Distinct from templateName, which names the configuration template " //$NON-NLS-1$
            + "the schema lives in."); //$NON-NLS-1$
        rules.put("nestedSchemaName", "Without it an operation applies to the schema itself; with it, to the " //$NON-NLS-1$
            + "schema of that name within it."); //$NON-NLS-1$
        rules.put("reportAffectedSettings", "remove_dataset, remove_dataset_field, remove_parameter, " //$NON-NLS-1$
            + "remove_calculated_field, remove_total_field. Default true: the answer lists every " //$NON-NLS-1$
            + "settings variant that still references what was removed (selection, order, filter, " //$NON-NLS-1$
            + "structure, conditional appearance, data parameters) and leaves those settings " //$NON-NLS-1$
            + "unchanged. false omits affectedSettings and affectedCount."); //$NON-NLS-1$
        rules.put("queryText", "add_dataset: multi-statement / UNION is OK. " //$NON-NLS-1$
            + "set_dataset_query replaces the whole query of an existing Query dataset and is " //$NON-NLS-1$
            + "validated like add_dataset."); //$NON-NLS-1$
        rules.put("dataPath", "Default is the expression as given, not the aggregate wrapped " //$NON-NLS-1$
            + "around it."); //$NON-NLS-1$
        rules.put("userSettingID", "So BSL can set the parameter before the report form " //$NON-NLS-1$
            + "opens."); //$NON-NLS-1$
        rules.put("condition", "e.g. 'T.Sum > &MinSum'. add splices it into WHERE/ГДЕ; remove " //$NON-NLS-1$
            + "drops it and the connector beside it."); //$NON-NLS-1$
        rules.put("title", "Also what a nested schema is called on screen."); //$NON-NLS-1$
        rules.put("itemPath", "Each step names a collection with the item in brackets, by " //$NON-NLS-1$
            + "number (Structure[0]) or by name (Filter[Сумма], DataParameters[Период]). A " //$NON-NLS-1$
            + "name matches the item's name, dataPath, field, parameter or filter left value, " //$NON-NLS-1$
            + "ignoring case; several items of one name are refused with their indices."); //$NON-NLS-1$
        rules.put("dataSet", "Distinct from dataSetName, which names an existing dataset."); //$NON-NLS-1$
        return Collections.unmodifiableMap(rules);
    }

    @Override
    public List<String> getGatedWriteNames()
    {
        return List.of(WRITE_DOOR);
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", "Operation name. Use 'help' for catalog.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("projectName", "EDT project name.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("objectName", "Owner FQN (Report.X / DataProcessor.X) or full schema FQN.") //$NON-NLS-1$
            .stringProperty("formFqn", "Form holding a dynamic list (Catalog.X.Form.ListForm).") //$NON-NLS-1$
            .stringProperty("attributeName", "Dynamic-list attribute on formFqn.") //$NON-NLS-1$
            .stringProperty("templateName", "DCS template name (default ОсновнаяСхемаКомпоновкиДанных / MainDataCompositionSchema).") //$NON-NLS-1$
            .stringProperty("synonym", "create_schema: synonym of the new Template. Omitted - generated from the name like the EDT wizard; explicit text is kept as given.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("name", "Name of the new element (parameter / field / etc.).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("dataSetName", "Target dataset for field / calc operations.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("queryText", "add_dataset / set_dataset_query: BSL query text; set replaces the whole dataset query.") //$NON-NLS-1$
            .stringProperty("dataSetType", "Query / Object / Union (default Query).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("expression", "DCS expression for a calculated field / total.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("dataPath", "add_total: data path (default the expression as given).") //$NON-NLS-1$
            .stringProperty("aggregateFunction", "add_total: Sum / Count / Min / Max / Avg.") //$NON-NLS-1$
            .stringProperty("type", "Parameter type (Date, Number, String, ...).") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("length", "String length, 0 = unlimited.") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("precision", "Number: total digits.") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("fractionDigits", "Number: fraction digits.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("nonNegative", "Number: no negatives.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("dateFractions", "Date / DateTime / Time.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("allowedLength", "String: Variable / Fixed.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("direction", "move_parameter: Up / Down; add_order: Asc / Desc (default Asc).") //$NON-NLS-1$
            .integerProperty("newIndex", "move_parameter: target index (0-based).") //$NON-NLS-1$ //$NON-NLS-2$
            // 1.43.x DCS catch-up wave 2: new param keys
            .stringProperty("sourceDataSet", "Dataset-link ops: source dataset.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("destinationDataSet", "Dataset-link ops: destination dataset.") //$NON-NLS-1$
            .stringProperty("sourceExpression", "add_dataset_link: source expression.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("destinationExpression", "add_dataset_link: destination expression.") //$NON-NLS-1$
            .stringProperty("property", "set_*_property: property name.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("value", "set_*: property or parameter value.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("parentPath", "add_grouping: parent group path ('Объект.Статья').") //$NON-NLS-1$
            .stringProperty("variantName", "Settings variant to change. Select one when the schema has several " //$NON-NLS-1$
                + "(settingsVariantRequired); otherwise the only variant is used or created. " //$NON-NLS-1$
                + "For remove_conditional_appearance, target can also name an existing variant. " //$NON-NLS-1$
                + "Not accepted on dynamic lists.") //$NON-NLS-1$
            .stringProperty("userSettingID", "set_settings_parameter: user-setting identifier for BSL.") //$NON-NLS-1$
            .booleanProperty("use", "set_settings_parameter: true = Always, false = Auto.") //$NON-NLS-1$
            .booleanProperty("valueListAllowed", //$NON-NLS-1$
                "Schema parameter accepts a value list.") //$NON-NLS-1$
            .booleanProperty("denyIncompleteValues", //$NON-NLS-1$
                "Schema parameter refuses incomplete values.") //$NON-NLS-1$
            .integerProperty("index", "remove/set settings-item ops: 0-based index.") //$NON-NLS-1$
            .stringProperty("viewMode", "set_settings_item_user_mode: Auto / Normal / QuickAccess / Inaccessible.") //$NON-NLS-1$
            .stringProperty("container", "set_settings_item_user_mode: selection / filter / order.") //$NON-NLS-1$
            .stringProperty("field", "Field path for grouping, order, selection, filter and appearance ops; remove_settings_filter/order match it instead of index.") //$NON-NLS-1$
            .stringProperty("condition", "add_query_condition / remove_query_condition: query condition; add splices it into WHERE, remove drops it and its connector.") //$NON-NLS-1$
            .stringProperty("appearance", "add_appearance / set_data_set_field_appearance: 'Name=Value;Name=Value' - TextColor, BackColor, BorderColor, Font, Format.") //$NON-NLS-1$
            .stringProperty("title", "Presentations for selected/calculated fields, parameters and nested schemas.") //$NON-NLS-1$
            .stringProperty("sourceName", "clone_settings_variant: source variant.") //$NON-NLS-1$
            .stringProperty("newName", "rename_settings_variant: new name.") //$NON-NLS-1$
            .stringProperty("topic", "Help topic name (use with operation=help)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("dryRun", "Preview in a BM transaction (default false).") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("reportAffectedSettings", "remove_dataset / remove_dataset_field / remove_parameter / remove_calculated_field / remove_total_field: list settings still referencing the removed element (default true); false omits it.") //$NON-NLS-1$
            .booleanProperty("overwriteModel", "repair_schema: replace a schema the model holds when it differs from the .dcs (default false).") //$NON-NLS-1$
            .booleanProperty("validate_query", "Validate queryText before write (default true)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("validate_expression", //$NON-NLS-1$
                "Validate expression before write (default true)") //$NON-NLS-1$
            .stringProperty("comparisonType", //$NON-NLS-1$
                "add_filter: comparison kind (default Equal).") //$NON-NLS-1$
            .stringProperty("conditionType", //$NON-NLS-1$
                "add_appearance: condition kind (default Equal).") //$NON-NLS-1$
            .stringProperty("conditionValue", //$NON-NLS-1$
                "add_appearance: condition value.") //$NON-NLS-1$
            .stringProperty("connectionString", "add_data_source: connection string (non-Local types).") //$NON-NLS-1$
            .stringProperty("dataSourceType", //$NON-NLS-1$
                "add_data_source: data source type (default Local).") //$NON-NLS-1$
            .stringProperty("dataSet", "set_data_set_field_appearance: target dataset.") //$NON-NLS-1$
            .stringProperty("groupType", //$NON-NLS-1$
                "add_filter_group: group type (default AndGroup).") //$NON-NLS-1$
            .stringProperty("groupingType", //$NON-NLS-1$
                "add_grouping: grouping type (default Items).") //$NON-NLS-1$
            .stringProperty("itemPath", "remove_settings_item: dot-separated item path; steps name a collection and an item by number (Structure[0]) or by name ([Период]).") //$NON-NLS-1$
            .stringProperty("orderType", //$NON-NLS-1$
                "add_order: Asc / Desc (default Asc; alias of direction).") //$NON-NLS-1$
            .stringProperty("presentation", //$NON-NLS-1$
                "add_variant: settings-variant presentation / title.") //$NON-NLS-1$
            .stringProperty("url", //$NON-NLS-1$
                "add_nested_schema: where the nested schema reads its data from.") //$NON-NLS-1$
            .stringProperty("dataObjectName", "add_dataset / add_union_item with dataSetType=Object: the object read; required there, refused otherwise.") //$NON-NLS-1$
            .stringProperty("groupName", //$NON-NLS-1$
                "add_group_template / remove_group_template: the grouping being drawn.") //$NON-NLS-1$
            .stringProperty("groupName2", //$NON-NLS-1$
                "add_total_template / remove_total_template: the second grouping of the " //$NON-NLS-1$
                    + "crossing.") //$NON-NLS-1$
            .stringProperty("templateType2", //$NON-NLS-1$
                "add_total_template: the area type of the second grouping.") //$NON-NLS-1$
            .booleanProperty("header", //$NON-NLS-1$
                "add_group_template / remove_group_template: the grouping's header rather than " //$NON-NLS-1$
                    + "its body. Default false.") //$NON-NLS-1$
            .stringProperty("templateType", //$NON-NLS-1$
                "add_group_template: Header / Footer / HierarchicalHeader / HierarchicalFooter / " //$NON-NLS-1$
                    + "OverallHeader / OverallFooter.") //$NON-NLS-1$
            .integerProperty("rowIndex", "add_template_cell: 0-based body row (default last).") //$NON-NLS-1$
            .stringProperty("schemaTemplateName", //$NON-NLS-1$
                "The template INSIDE the schema that an operation works on.") //$NON-NLS-1$
            .stringProperty("nestedSchemaName", //$NON-NLS-1$
                "Name of a nested schema to work inside.") //$NON-NLS-1$
            .stringProperty("target", //$NON-NLS-1$
                "remove_conditional_appearance: schema (default) / settings / variant name; with " //$NON-NLS-1$
                    + "several variants one has to be named, here or in variantName.") //$NON-NLS-1$
            .stringProperty("userSettingPresentation", //$NON-NLS-1$
                "add_filter: filter item user presentation.") //$NON-NLS-1$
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
        String op = JsonUtils.extractStringArgument(params, "operation"); //$NON-NLS-1$
        if (op == null || op.isEmpty())
        {
            return ToolResult.error("operation is required. Pass operation=help for catalog.") //$NON-NLS-1$
                .toJson();
        }
        op = op.trim();
        if ("help".equalsIgnoreCase(op)) //$NON-NLS-1$
        {
            return handleHelp(params);
        }
        if (!OPS.containsKey(op))
        {
            return ToolResult.error("Unknown operation '" + op //$NON-NLS-1$
                + "'. Call operation=help for the full list. Did you mean: " + suggest(op) + "?") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }

        // Every catalogued operation writes the schema or the settings (help answered above). A
        // preset that blocks writing is asked before the UI thread is taken and a BM transaction
        // opened; a dryRun preview rolls its transaction back and persists nothing, so it goes
        // through.
        String presetGate = presetWriteGate(
            JsonUtils.extractBooleanArgument(params, "dryRun", false)); //$NON-NLS-1$
        if (presetGate != null)
        {
            return ToolResult.error(presetGate).put("operation", op).toJson(); //$NON-NLS-1$
        }

        AtomicReference<String> resultRef = new AtomicReference<>();
        Display display = PlatformUI.getWorkbench().getDisplay();
        final String finalOp = op;
        display.syncExec(() -> {
            try
            {
                resultRef.set(dispatch(finalOp, params));
            }
            catch (Exception e)
            {
                Activator.logError("dcs_workshop error in operation " + finalOp, e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(TextSuggest.safeMessage(e)).toJson());
            }
        });
        return resultRef.get();
    }

    private String dispatch(String op, Map<String, String> params)
    {
        if ("create_schema".equals(op))
        {
            return opCreateSchema(params);
        }
        if ("repair_schema".equals(op))
        {
            return opRepairSchema(params);
        }
        // Every other advertised op is a schema mutation; the mutation registry is
        // the single source of which ops exist. opSchemaMutation wraps the BM tx and
        // calls applySchemaMutation, which looks the op up in the same registry.
        if (mutations.containsKey(op))
        {
            return opSchemaMutation(op, params);
        }
        return ToolResult.error(BmDcsHelper.deferredMessage(op)).toJson();
    }

    /**
     * Puts the schema the {@code .dcs} holds back into a model that lost it.
     * <p>
     * The file is never written. The model decides the outcome: empty, and the file's schema is
     * attached; the same bytes, and nothing is done; different, and the call is refused unless
     * {@code overwriteModel} is true - then the model's schema is written to a backup beside the
     * file and replaced. The answer names the outcome and whether the model, read back after the
     * commit, serializes to the file.
     * </p>
     *
     * @param params projectName, objectName (owner or full schema FQN), templateName, overwriteModel
     * @return the answer
     */
    private String opRepairSchema(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String objectName = JsonUtils.extractStringArgument(params, "objectName"); //$NON-NLS-1$
        String templateName = JsonUtils.extractStringArgument(params, "templateName"); //$NON-NLS-1$
        boolean overwriteModel = JsonUtils.extractBooleanArgument(params, "overwriteModel", false); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        if (projectName == null || objectName == null)
        {
            return ToolResult.error("projectName and objectName are required").toJson(); //$NON-NLS-1$
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        // The default template name follows the script variant of the configuration; the
        // English constant would miss a Russian one and answer "no file".
        if ((templateName == null || templateName.isEmpty()) && !objectName.contains(".Template")) //$NON-NLS-1$
        {
            templateName = BmDcsHelper.resolveOwnerDcsTemplateName(project, objectName);
        }
        String schemaFqn = BmDcsHelper.buildSchemaFqn(objectName, templateName);
        DcsSchemaRestorer.Result r = DcsSchemaRestorer.restore(
            Activator.getDefault().getBmModelManager(), project, schemaFqn, overwriteModel, dryRun);
        boolean wouldChange = r.outcome == DcsSchemaRestorer.Outcome.RESTORED
            || r.outcome == DcsSchemaRestorer.Outcome.REPLACED;
        boolean changed = wouldChange && !dryRun;
        // A change counts as done when the model, read back, holds it; a preview counts as done
        // when it decided.
        boolean ok = (wouldChange || r.outcome == DcsSchemaRestorer.Outcome.MATCHED) && (dryRun || r.confirmed);
        ToolResult result = (ok ? ToolResult.success() : ToolResult.error(repairMessage(r)))
            .put("operation", "repair_schema") //$NON-NLS-1$ //$NON-NLS-2$
            .put("outcome", r.outcome.name().toLowerCase(java.util.Locale.ROOT)) //$NON-NLS-1$
            .put("schemaFqn", r.schemaFqn) //$NON-NLS-1$
            .put("dryRun", dryRun) //$NON-NLS-1$
            .put("modelChanged", changed) //$NON-NLS-1$
            .put("fileChanged", false) //$NON-NLS-1$
            .put("totalMs", r.totalMs); //$NON-NLS-1$
        if (r.confirmation != null)
        {
            result.put("confirmation", r.confirmation); //$NON-NLS-1$
        }
        if (r.warning != null)
        {
            result.put("warning", r.warning); //$NON-NLS-1$
        }
        if (r.filePath != null)
        {
            result.put("filePath", r.filePath).put("fileBytes", r.fileBytes); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (r.modelBytes >= 0)
        {
            result.put("modelBytes", r.modelBytes); //$NON-NLS-1$
        }
        if (r.firstDifferenceAt >= 0)
        {
            result.put("firstDifferenceAt", r.firstDifferenceAt); //$NON-NLS-1$
        }
        if (r.backupPath != null)
        {
            // In a preview the file was named, not written.
            result.put(dryRun ? "plannedBackupPath" : "backupPath", r.backupPath); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (ok)
        {
            result.put("message", repairMessage(r)); //$NON-NLS-1$
            if (!dryRun)
            {
                result.put("confirmed", r.confirmed); //$NON-NLS-1$
            }
        }
        if (r.fileChangedDuringRepair)
        {
            result.put("fileChangedDuringRepair", true) //$NON-NLS-1$
                .put("fileWarning", changed //$NON-NLS-1$
                    ? "the .dcs changed while the call ran: what was restored is the content it had at " //$NON-NLS-1$
                        + "the start. Repeat the call to restore the current content." //$NON-NLS-1$
                    : "the .dcs changed while the call ran; nothing was changed. Repeat the call to " //$NON-NLS-1$
                        + "decide on the current content."); //$NON-NLS-1$
        }
        return result.toJson();
    }

    private static String repairMessage(DcsSchemaRestorer.Result r)
    {
        if (r.confirmation != null)
        {
            return "the change was committed, and the read-back did not confirm it: " + r.confirmation; //$NON-NLS-1$
        }
        switch (r.outcome)
        {
        case RESTORED:
            return r.dryRun
                ? "preview: the model holds no schema; the schema from the .dcs would be attached" //$NON-NLS-1$
                : "the model held no schema; the schema from the .dcs is attached"; //$NON-NLS-1$
        case MATCHED:
            return "the model already holds the schema the .dcs holds; nothing was changed"; //$NON-NLS-1$
        case REPLACED:
            return r.dryRun
                ? "preview: the model holds a different schema; it would be written to " + r.backupPath //$NON-NLS-1$
                    + " and replaced by the schema from the .dcs" //$NON-NLS-1$
                : "the model held a different schema; it was written to " + r.backupPath //$NON-NLS-1$
                    + " and replaced by the schema from the .dcs"; //$NON-NLS-1$
        case FILE_CHANGED:
            return "the .dcs changed while the call ran; nothing was changed. Repeat the call"; //$NON-NLS-1$
        case REFUSED_MODEL_DIFFERS:
            return "the model holds a different schema (" + r.modelBytes + " bytes against " //$NON-NLS-1$ //$NON-NLS-2$
                + r.fileBytes + " in the file, first difference at byte " + r.firstDifferenceAt //$NON-NLS-1$
                + "). Nothing was changed. Pass overwriteModel=true to replace it; the model's schema " //$NON-NLS-1$
                + "is then written to a backup beside the .dcs first"; //$NON-NLS-1$
        case NO_TEMPLATE:
            return "the template " + r.templateFqn + " is not in the model; declare it before restoring " //$NON-NLS-1$ //$NON-NLS-2$
                + "its schema"; //$NON-NLS-1$
        case NO_FILE:
            return r.error;
        case FAILED:
        default:
            return "repair_schema failed: " + r.error; //$NON-NLS-1$
        }
    }

    private String opCreateSchema(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String objectName = JsonUtils.extractStringArgument(params, "objectName"); //$NON-NLS-1$
        String templateName = JsonUtils.extractStringArgument(params, "templateName"); //$NON-NLS-1$
        String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        if (projectName == null || objectName == null)
        {
            return ToolResult.error("projectName and objectName are required").toJson(); //$NON-NLS-1$
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        BmDcsHelper.Result r = BmDcsHelper.createSchemaOnObject(project, objectName, templateName,
            synonym, dryRun);
        return formatResult(r, "create_schema"); //$NON-NLS-1$
    }

    /**
     * Whether the call is aimed at a form's dynamic list rather than at a schema in a template.
     *
     * @param formFqn the form, when one was given.
     * @param attributeName the dynamic-list attribute, when one was given.
     * @return true when both halves of the list address are present
     */
    static boolean addressesAList(String formFqn, String attributeName)
    {
        return formFqn != null && !formFqn.isEmpty()
            && attributeName != null && !attributeName.isEmpty();
    }

    /**
     * What is wrong with the target the caller named, if anything.
     * <p>
     * There are two ways to name a target and they do not mix: a schema is an object plus a
     * template, a dynamic list is a form plus an attribute. Half an address, or both addresses at
     * once, is answered by saying so - picking one silently would report on a target the caller did
     * not mean.
     * </p>
     *
     * @param projectName the project, needed either way.
     * @param objectName the schema owner, for the schema address.
     * @param formFqn the form, for the list address.
     * @param attributeName the attribute, for the list address.
     * @return the refusal to answer with, or <code>null</code> when the address is usable
     */
    static String addressRefusal(String projectName, String objectName, String formFqn,
        String attributeName)
    {
        boolean hasForm = formFqn != null && !formFqn.isEmpty();
        boolean hasAttribute = attributeName != null && !attributeName.isEmpty();
        if (hasForm != hasAttribute)
        {
            return "A form's dynamic list is addressed by formFqn AND attributeName together; only " //$NON-NLS-1$
                + (hasForm ? "formFqn" : "attributeName") + " was given"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        boolean hasObject = objectName != null && !objectName.isEmpty();
        if (hasForm && hasObject)
        {
            return "objectName addresses a schema and formFqn + attributeName address a form's " //$NON-NLS-1$
                + "dynamic list; pass one or the other, not both"; //$NON-NLS-1$
        }
        if (projectName == null || projectName.isEmpty())
        {
            return "projectName is required"; //$NON-NLS-1$
        }
        if (!hasForm && !hasObject)
        {
            return "projectName and objectName are required, or formFqn and attributeName to work " //$NON-NLS-1$
                + "on a form's dynamic list instead"; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The text an export has to contain for a named element to be in it.
     * <p>
     * The file is XML, so a name is escaped there. Looking for the raw name would report a write as
     * lost because of an ampersand in it, and the write would then be repeated to no purpose.
     * </p>
     *
     * @param name the element name.
     * @return what to look for in the exported file
     */
    private static String asWrittenInTheFile(String name)
    {
        return ">" + name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            .replace("\r", "&#xD;").replace("\n", "&#xA;").replace("\t", "&#x9;") + "<"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
    }

    /**
     * Refuses an address that reads as a path while some name in the collection carries a dot.
     * <p>
     * Both readings are possible then - a dataset actually called {@code A.B}, or {@code B} inside
     * {@code A} - and choosing one silently would write to a target the caller did not mean.
     * </p>
     *
     * @param owner what holds the collection.
     * @param getter the collection.
     * @param path the address as the caller wrote it.
     */
    private void mustNotBeAmbiguous(EObject owner, String getter, String path)
    {
        if (path.indexOf('.') < 0)
        {
            return;
        }
        EList<EObject> all = BmDcsHelper.getEObjectList(owner, getter);
        if (all == null)
        {
            return;
        }
        for (EObject one : all)
        {
            Object named = invokeGetter(one, "getName"); //$NON-NLS-1$
            if (named != null && String.valueOf(named).indexOf('.') >= 0)
            {
                throw new RuntimeException("'" + path + "' could mean a name or a path, because " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'" + named + "' has a dot in it. Rename it, or address the target without " //$NON-NLS-1$ //$NON-NLS-2$
                    + "a path."); //$NON-NLS-1$
            }
        }
    }

    /**
     * The steps of a name that may be a path down a hierarchy.
     * <p>
     * A name is taken whole first by the callers of this method, so this is only reached for a name
     * that is not there as written. Every step must be a name: Java drops a trailing empty segment,
     * so "Outer." would silently become "Outer" and act on the wrong node, and "." would become no
     * steps at all and act on the root.
     * </p>
     *
     * @param path the name as the caller wrote it.
     * @param what the kind of thing being addressed, for the refusal.
     * @return its steps, each non-empty
     */
    private static String[] pathSteps(String path, String what)
    {
        String[] steps = path.split("\\.", -1); //$NON-NLS-1$
        for (String step : steps)
        {
            if (step.isEmpty())
            {
                throw new RuntimeException("'" + path + "' is not a " + what + " name or a path " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "of them - every step between the dots has to name something."); //$NON-NLS-1$
            }
        }
        return steps;
    }

    /**
     * Refuses a new name that carries the character used to separate the steps of a path.
     * <p>
     * Such a name can be written and then never addressed again, because the address would read as
     * a hierarchy rather than as the name.
     * </p>
     *
     * @param name the name asked for.
     * @param what the kind of thing being named, for the refusal.
     */
    private static void mustNotLookLikeAPath(String name, String what)
    {
        if (name.indexOf('.') >= 0)
        {
            throw new RuntimeException("a " + what + " named '" + name + "' could not be " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "addressed afterwards: a dot separates the steps of a path."); //$NON-NLS-1$
        }
    }

    /**
     * The schema an operation is aimed at.
     * <p>
     * Two coordinates reach a schema in a template; a third reaches a schema nested inside it.
     * Without that third one a nested schema could be created and never written into - and a call
     * meant for it would have gone to the schema around it and reported success.
     * </p>
     *
     * @param root the schema the FQN resolved to.
     * @param nestedSchemaName the nested schema to work inside, or <code>null</code> for the root.
     * @return the schema to write to
     */
    private EObject schemaToWorkIn(EObject root, String nestedSchemaName)
    {
        if (nestedSchemaName == null || nestedSchemaName.isEmpty())
        {
            return root;
        }
        // A nested schema may hold one of its own, so the name may be a path down through them:
        // Outer.Inner. A name is taken whole first, so one that contains a dot - written before
        // this refused such names - still addresses itself rather than reading as a hierarchy.
        EObject current = root;
        String[] steps;
        if (BmDcsHelper.findByNameInList(root, "getNestedSchemas", nestedSchemaName) != null) //$NON-NLS-1$
        {
            steps = new String[] {nestedSchemaName};
        }
        else
        {
            mustNotBeAmbiguous(root, "getNestedSchemas", nestedSchemaName); //$NON-NLS-1$
            steps = pathSteps(nestedSchemaName, "nested schema"); //$NON-NLS-1$
        }
        for (String step : steps)
        {
            EObject entry = BmDcsHelper.findByNameInList(current, "getNestedSchemas", step); //$NON-NLS-1$
            if (entry == null)
            {
                throw notFoundTag(step, "nestedSchema"); //$NON-NLS-1$
            }
            Object inner = invokeGetter(entry, "getSchema"); //$NON-NLS-1$
            if (!(inner instanceof EObject))
            {
                // Every nested schema this tool makes gets one; one made elsewhere may not, and
                // writing into the schema around it instead would be worse than saying so.
                throw notFoundTag(step + " (it carries no schema of its own)", //$NON-NLS-1$
                    "nestedSchema"); //$NON-NLS-1$
            }
            current = (EObject)inner;
        }
        return current;
    }

    /**
     * Generic schema-mutation dispatch that runs inside BmDcsHelper.executeWriteOnSchema.
     * Per-op semantics are implemented inline so the BM transaction holds for one op.
     * A removal that was asked for the settings report attaches it here, after the write
     * succeeds; the settings themselves are not part of what the removal changes.
     * <p>
     * Each op resolves the schema {@link EObject} via reflection, mutates the
     * corresponding child collection (DataSets / Parameters / CalculatedFields /
     * ConditionalAppearance / DefaultSettings.Structure / DefaultSettings.Filter),
     * and records a short message in {@link BmDcsHelper.Result#message}. Errors
     * surface as {@link MetadataGuards.BlockedGuardException} with structured tags.
     */
    String opSchemaMutation(String op, Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String objectName = JsonUtils.extractStringArgument(params, "objectName"); //$NON-NLS-1$
        String templateName = JsonUtils.extractStringArgument(params, "templateName"); //$NON-NLS-1$
        String formFqn = JsonUtils.extractStringArgument(params, "formFqn"); //$NON-NLS-1$
        String attributeName = JsonUtils.extractStringArgument(params, "attributeName"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        String nestedForCheck = JsonUtils.extractStringArgument(params, "nestedSchemaName"); //$NON-NLS-1$
        if (addressesAList(formFqn, attributeName)
            && nestedForCheck != null && !nestedForCheck.isEmpty())
        {
            return ToolResult.error("nestedSchemaName addresses a schema inside a schema, and a " //$NON-NLS-1$
                + "form's dynamic list has no schema - drop one of the two").toJson(); //$NON-NLS-1$
        }
        String badAddress = addressRefusal(projectName, objectName, formFqn, attributeName);
        if (badAddress != null)
        {
            return ToolResult.error(badAddress).toJson();
        }
        boolean onAList = addressesAList(formFqn, attributeName);
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        // Pre-flight: validate queryText / expression BEFORE the BM transaction opens. Cheaper
        // than rolling back the model on a parse error, and it avoids running Xtext validation
        // inside the BM tx. It runs for both addresses: a user field written into a list's settings
        // carries an expression exactly as one written into a schema does.
        String preFlightError = preflightValidate(op, params, project);
        if (preFlightError != null)
        {
            return preFlightError;
        }
        if (onAList)
        {
            return applyToDynamicList(op, params, project, formFqn, attributeName, dryRun);
        }
        String nestedSchemaName = JsonUtils.extractStringArgument(params, "nestedSchemaName"); //$NON-NLS-1$
        SettingsWritten written = beginSettingsScope();
        BmDcsHelper.Result r;
        try
        {
            r = runSchemaWrite(project, objectName, templateName, dryRun,
                (tx, schema) -> applySchemaMutation(op, params,
                    schemaToWorkIn(schema, nestedSchemaName), project));
            if (r.ok)
            {
                attachSettingsWarnings(r.tags, written.warnings);
                attachOutputParameterNameCheck(r.tags, written.outputParameterNameNote);
                attachRemovalImpact(r.tags);
            }
        }
        finally
        {
            endSettingsScope(written);
            REMOVAL_IMPACT.remove();
        }
        return formatResult(r, op);
    }

    /**
     * Runs the schema write the mutation dispatch answers for.
     * <p>
     * A test replaces this to crash the write after the mutation has run, which is the outcome the
     * cleanup above has to survive.
     * </p>
     *
     * @param project the project the schema belongs to
     * @param objectName the schema owner, or the full schema FQN
     * @param templateName the template holding the schema, or null to resolve the owner's default
     * @param dryRun whether the write is discarded
     * @param action the mutation, run inside the BM write transaction
     * @return the write outcome
     */
    BmDcsHelper.Result runSchemaWrite(IProject project, String objectName, String templateName,
        boolean dryRun, BmDcsHelper.DcsAction action)
    {
        return BmDcsHelper.executeWriteOnSchema(project, objectName, templateName, dryRun, action);
    }

    /**
     * Runs a settings operation against a form's dynamic list.
     * <p>
     * A dynamic list carries composition settings of the same shape a schema carries, so every
     * settings handler applies to it unchanged once the settings object is in hand. What differs is
     * only how the target is reached: a schema is one top object resolved by FQN, a list's settings
     * hang off a form attribute. Operations that shape a schema itself - datasets, parameters,
     * variants - have nothing to act on here and are refused by name rather than left to fail on a
     * missing collection.
     * </p>
     *
     * @param op the settings operation, spelled as on the schema route.
     * @param params its arguments.
     * @param project the project holding the form.
     * @param formFqn the form.
     * @param attributeName the dynamic-list attribute on it.
     * @param dryRun whether to discard the change.
     * @return the JSON answer
     */
    private String applyToDynamicList(String op, Map<String, String> params, IProject project,
        String formFqn, String attributeName, boolean dryRun)
    {
        if (!SETTINGS_OPS.contains(op))
        {
            return ToolResult.error("'" + op + "' shapes a composition schema, and a dynamic list " //$NON-NLS-1$ //$NON-NLS-2$
                + "has no schema to shape - it has settings only. Operations that work on a list: " //$NON-NLS-1$
                + String.join(", ", SETTINGS_OPS)) //$NON-NLS-1$
                .put("operation", op) //$NON-NLS-1$
                .put(ErrorTags.NOT_APPLICABLE_HERE.wire(), op)
                .toJson();
        }
        BmFormHelper helper = new BmFormHelper();
        if (!helper.init())
        {
            return ToolResult.error("EDT form model unavailable in this runtime").toJson(); //$NON-NLS-1$
        }
        SettingsWritten written = beginSettingsScope();
        String outcome;
        String[] settingsFqn = { null };
        try
        {
            outcome = helper.executeFormOperation(project, formFqn, dryRun, (tx, form) -> {
                Object settings = helper.listSettingsFor(tx, form, attributeName);
                if (settings == null)
                {
                    return "Error: '" + attributeName + "' is not a dynamic-list attribute of " //$NON-NLS-1$ //$NON-NLS-2$
                        + formFqn + ", or its settings could not be created."; //$NON-NLS-1$
                }
                Object applied = applySchemaMutation(op, params, (EObject)settings, project);
                settingsFqn[0] = helper.listSettingsFqn(form, attributeName);
                return applied == null ? "" : applied.toString(); //$NON-NLS-1$
            });
        }
        finally
        {
            endSettingsScope(written);
            REMOVAL_IMPACT.remove();
        }
        String notWritten = null;
        if (!dryRun && settingsFqn[0] != null && (outcome == null || !outcome.startsWith("Error:"))) //$NON-NLS-1$
        {
            // The export of the form writes Form.form only; the settings are a top object of
            // their own, stored in ListSettings.dcss.
            notWritten = BmFormHelper.exportTopObject(project, settingsFqn[0]);
            if (notWritten != null)
            {
                notWritten = settingsFqn[0] + " is changed in the model and not on disk: " + notWritten //$NON-NLS-1$
                    + ". Write it with project_admin resync_to_disk."; //$NON-NLS-1$
            }
        }
        return dynamicListAnswer(op, formFqn, attributeName, outcome, dryRun, written.warnings,
            written.outputParameterNameNote, notWritten);
    }

    /**
     * Builds the answer a settings write on a dynamic list gives.
     * <p>
     * Separated from the call that reaches the settings so the answer can be read without a
     * workspace: whether a preview says it is one is decided here, and a list preview that answers
     * like a write - the settings on the form unchanged while the answer reads as applied - is the
     * defect this guards.
     * </p>
     *
     * @param op the settings operation.
     * @param formFqn the form.
     * @param attributeName the dynamic-list attribute on it.
     * @param outcome what the settings write reported, {@code Error: ...} when it refused.
     * @param dryRun whether the caller asked for a preview.
     * @param warnings what the completeness check found, carried only by a write that landed.
     * @param outputParameterNameNote why an output parameter name went in unchecked, or null when
     *        the name was checked against the platform's set.
     * @param notWritten why the settings did not reach the disk, <code>null</code> when they did or
     *            when nothing was written.
     * @return the JSON answer
     */
    static String dynamicListAnswer(String op, String formFqn, String attributeName, String outcome,
        boolean dryRun, List<Map<String, Object>> warnings, String outputParameterNameNote,
        String notWritten)
    {
        if (outcome != null && outcome.startsWith("Error:")) //$NON-NLS-1$
        {
            ToolResult refused = ToolResult.error(outcome)
                .put("operation", op) //$NON-NLS-1$
                .put("formFqn", formFqn) //$NON-NLS-1$
                .put("attributeName", attributeName); //$NON-NLS-1$
            if (dryRun)
            {
                refused.put("dryRun", Boolean.TRUE); //$NON-NLS-1$
            }
            return refused.toJson();
        }
        ToolResult result = ToolResult.success()
            .put("operation", op) //$NON-NLS-1$
            .put("formFqn", formFqn) //$NON-NLS-1$
            .put("attributeName", attributeName) //$NON-NLS-1$
            .put("message", outcome == null ? "" : outcome); //$NON-NLS-1$ //$NON-NLS-2$
        if (dryRun)
        {
            // A list preview is discarded the same way a schema preview is: the settings on the
            // form hold what they held before the call.
            result.put("dryRun", Boolean.TRUE); //$NON-NLS-1$
        }
        if (notWritten != null)
        {
            result.put("persistWarning", notWritten); //$NON-NLS-1$
        }
        return withOutputParameterNameCheck(withSettingsWarnings(result, warnings),
            outputParameterNameNote).toJson();
    }

    /**
     * Runs Xtext-based validation on the query or expression this call is about to write.
     * <p>
     * <b>What is checked is decided by what the call carries, not by which operation it is.</b>
     * The list of operation names this used to switch on fell behind the operations twice over:
     * {@code set_dataset_property property=query} wrote a whole query through the generic setter
     * and was checked by nothing, and four expression writers - {@code set_calculated_field},
     * {@code set_total_field}, {@code add_user_field}, {@code set_user_field} - were absent from
     * the list because only their {@code add_} counterparts had been added to it. A list of names
     * has to be extended by hand every time an operation is added, and nothing fails when it is
     * not; asking the call what text it carries is right for operations that do not exist yet.
     * </p>
     *
     * @param op the operation being run.
     * @param params its arguments.
     * @param project the project whose model settles the check.
     * @return <code>null</code> on pass, or a JSON error carrying the {@code queryValidation} or
     *         {@code expressionValidation} tag.
     */
    private String preflightValidate(String op, Map<String, String> params, IProject project)
    {
        boolean validateQuery = JsonUtils.extractBooleanArgument(params, "validate_query", true); //$NON-NLS-1$
        boolean validateExpr = JsonUtils.extractBooleanArgument(params, "validate_expression", //$NON-NLS-1$
            true);
        if (validateQuery)
        {
            String queryText = queryThisCallWrites(op, params);
            if (queryText != null && !queryText.isEmpty())
            {
                QlValidator.ValidationResult vr = QlValidator.validateQueryText(project,
                    queryText, true);
                if (vr.unconfirmed)
                {
                    // Not the same as a clean check. Writing here would put text into the schema
                    // that nothing has vouched for. What the check did find still goes back: half
                    // an answer beats a bare reason when the half names the line to fix.
                    return ToolResult.error(op + " not attempted: " + vr.unavailableReason) //$NON-NLS-1$
                        .put("operation", op) //$NON-NLS-1$
                        .put(ErrorTags.QUERY_VALIDATION.wire(), vr.toTagData())
                        .toJson();
                }
                if (vr.hasErrors())
                {
                    return ToolResult
                        .error(op + " failed: the query has " + vr.errorCount //$NON-NLS-1$
                            + " error(s); fix and retry") //$NON-NLS-1$
                        .put("operation", op) //$NON-NLS-1$
                        .put(ErrorTags.QUERY_VALIDATION.wire(), vr.toTagData())
                        .toJson();
                }
            }
        }
        if (validateExpr)
        {
            for (String expression : expressionsThisCallWrites(op, params))
            {
                QlValidator.ValidationResult vr = QlValidator.validateExpression(project,
                    expression);
                if (vr.unconfirmed)
                {
                    return ToolResult.error(op + " not attempted: " + vr.unavailableReason) //$NON-NLS-1$
                        .put("operation", op) //$NON-NLS-1$
                        .put(ErrorTags.EXPRESSION_VALIDATION.wire(), vr.toTagData())
                        .toJson();
                }
                if (vr.hasErrors())
                {
                    return ToolResult
                        .error(op + " failed: expression has " + vr.errorCount //$NON-NLS-1$
                            + " error(s); fix and retry") //$NON-NLS-1$
                        .put("operation", op) //$NON-NLS-1$
                        .put(ErrorTags.EXPRESSION_VALIDATION.wire(), vr.toTagData())
                        .toJson();
                }
            }
        }
        return null;
    }

    /**
     * What an operation writes, and which argument carries it.
     * <p>
     * One schema serves all 63 operations, so a call may carry arguments the operation it names
     * will never look at - a reused argument map is enough. Deciding by argument alone would then
     * refuse an ordinary rename over a stale {@code queryText} beside it. Deciding by operation
     * alone is how this went wrong to begin with. Both, together, is what the handler actually
     * does.
     * </p>
     */
    private enum Written
    {
        /** Neither a query nor an expression. */
        NOTHING,

        /** A query, arriving as {@code queryText}. */
        QUERY_AS_QUERY_TEXT,

        /** A query, arriving as {@code value} - but only when the property named is the query. */
        QUERY_AS_VALUE_OF_THE_QUERY_PROPERTY,

        /** An expression, stored as given. */
        EXPRESSION,

        /** An expression with an aggregate composed into it before it is stored. */
        EXPRESSION_WITH_AN_AGGREGATE,

        /** Two expressions at once - a link joins two datasets and can constrain both ends. */
        EXPRESSIONS_OF_A_LINK,

        /** An expression arriving as {@code value}, when the property named is one of a link's. */
        EXPRESSION_AS_VALUE_OF_A_LINK_PROPERTY
    }

    /**
     * The operations that write a query or an expression, and how.
     * <p>
     * Only the writers are here; everything else answers {@link Written#NOTHING}. That default is
     * safe only because a test reconciles this map against the mutation registry and fails on any
     * operation classified in neither direction - see the test named for what a call writes. An
     * operation added without a decision made about it breaks that test rather than quietly
     * skipping its check, which is exactly how four expression writers and one query writer came
     * to be unchecked here.
     * </p>
     */
    private static final Map<String, Written> WRITES = writesRegistry();

    /**
     * Builds the classification above.
     *
     * @return the writers, by operation name.
     */
    private static Map<String, Written> writesRegistry()
    {
        Map<String, Written> writes = new LinkedHashMap<>();
        writes.put("add_dataset", Written.QUERY_AS_QUERY_TEXT); //$NON-NLS-1$
        writes.put("set_dataset_query", Written.QUERY_AS_QUERY_TEXT); //$NON-NLS-1$
        // A child of a union is a dataset like any other and carries a query of its own.
        writes.put("add_union_item", Written.QUERY_AS_QUERY_TEXT); //$NON-NLS-1$
        writes.put("set_dataset_property", Written.QUERY_AS_VALUE_OF_THE_QUERY_PROPERTY); //$NON-NLS-1$
        writes.put("add_calculated_field", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("set_calculated_field", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("set_total_field", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("add_user_field", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("set_user_field", Written.EXPRESSION); //$NON-NLS-1$
        // Both halves: applyParameterFields writes the expression, and add_parameter reaches it
        // through the same helper set_parameter does.
        writes.put("add_parameter", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("set_parameter", Written.EXPRESSION); //$NON-NLS-1$
        writes.put("add_total", Written.EXPRESSION_WITH_AN_AGGREGATE); //$NON-NLS-1$
        // A link constrains a join between two datasets, and each end can carry an expression.
        // These arrive under their own argument names, which is how they went unnoticed while
        // every other expression writer was being found by searching for the word.
        writes.put("add_dataset_link", Written.EXPRESSIONS_OF_A_LINK); //$NON-NLS-1$
        writes.put("set_dataset_link_property", Written.EXPRESSION_AS_VALUE_OF_A_LINK_PROPERTY); //$NON-NLS-1$
        return writes;
    }

    /**
     * What this operation is classified as writing.
     *
     * @param op the operation being run.
     * @return its classification, never <code>null</code>.
     */
    static String writesForTest(String op)
    {
        return WRITES.getOrDefault(op, Written.NOTHING).name();
    }

    /**
     * The query text this call is about to write, if it writes one.
     *
     * @param op the operation being run.
     * @param params the call's arguments.
     * @return the text, or <code>null</code> when this call writes no query.
     */
    static String queryThisCallWrites(String op, Map<String, String> params)
    {
        switch (WRITES.getOrDefault(op, Written.NOTHING))
        {
        case QUERY_AS_QUERY_TEXT:
            return JsonUtils.extractStringArgument(params, "queryText"); //$NON-NLS-1$
        case QUERY_AS_VALUE_OF_THE_QUERY_PROPERTY:
            // This setter reaches any field by name, and only one of them is the query. A call
            // renaming a dataset carries value too, and checking that as a query would refuse it.
            if (QUERY_PROPERTY.equalsIgnoreCase(
                JsonUtils.extractStringArgument(params, "property"))) //$NON-NLS-1$
            {
                return JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
            }
            return null;
        default:
            return null;
        }
    }

    /**
     * The expressions this call is about to write, as they will be stored.
     * <p>
     * For {@code add_total} that is not the expression as given: an aggregate is composed into the
     * text before it is stored, so checking the argument checked something that was never written.
     * {@code expression=Amount, aggregateFunction=NoSuchFunction} passed while
     * {@code NoSuchFunction(Amount)} went into the schema unchecked.
     * </p>
     * <p>
     * A list rather than one text, because a dataset link can constrain both ends of the join at
     * once and stores an expression for each.
     * </p>
     *
     * @param op the operation being run.
     * @param params the call's arguments.
     * @return the texts, in the order they were found; empty when this call writes none.
     */
    static List<String> expressionsThisCallWrites(String op, Map<String, String> params)
    {
        List<String> written = new ArrayList<>();
        switch (WRITES.getOrDefault(op, Written.NOTHING))
        {
        case EXPRESSION:
            add(written, JsonUtils.extractStringArgument(params, "expression")); //$NON-NLS-1$
            break;
        case EXPRESSION_WITH_AN_AGGREGATE:
            String expression = JsonUtils.extractStringArgument(params, "expression"); //$NON-NLS-1$
            if (expression != null && !expression.isEmpty())
            {
                add(written, totalExpressionOf(expression,
                    JsonUtils.extractStringArgument(params, "aggregateFunction"))); //$NON-NLS-1$
            }
            break;
        case EXPRESSIONS_OF_A_LINK:
            // Both ends, and either may be absent. Checking one and storing two is the shape of
            // defect this whole method exists to close.
            add(written, JsonUtils.extractStringArgument(params, SOURCE_EXPRESSION));
            add(written, JsonUtils.extractStringArgument(params, DESTINATION_EXPRESSION));
            break;
        case EXPRESSION_AS_VALUE_OF_A_LINK_PROPERTY:
            // By the shape of the name, not by a list of them. This setter reaches any property
            // the link has, and the link has more expressions than the two an add_dataset_link
            // call can set - startExpression and linkConditionExpression among them. Naming the
            // ones known today would be one more list to fall behind, which is the whole reason
            // this classification exists.
            String property = JsonUtils.extractStringArgument(params, "property"); //$NON-NLS-1$
            if (property != null && property.toLowerCase().endsWith("expression")) //$NON-NLS-1$
            {
                add(written, JsonUtils.extractStringArgument(params, "value")); //$NON-NLS-1$
            }
            break;
        default:
            break;
        }
        return written;
    }

    /**
     * Adds a text to the list unless there is nothing there.
     *
     * @param texts the list to add to.
     * @param text the text, which may be <code>null</code> or empty.
     */
    private static void add(List<String> texts, String text)
    {
        if (text != null && !text.isEmpty())
        {
            texts.add(text);
        }
    }

    /**
     * Composes what a total field stores from the expression and the aggregate asked for.
     * <p>
     * A total field has no separate aggregate property - only dataPath, expression and groups - so
     * the aggregate is part of the expression text. An expression that already calls something is
     * taken verbatim.
     * </p>
     * <p>
     * One place on purpose: this used to live only inside the write, so the check upstream and the
     * write downstream disagreed about what was going to be stored.
     * </p>
     *
     * @param rawExpression the expression as given.
     * @param aggregateFunction the aggregate to compose in, or <code>null</code>.
     * @return the text that will be stored.
     */
    static String totalExpressionOf(String rawExpression, String aggregateFunction)
    {
        if (aggregateFunction != null && !aggregateFunction.isEmpty()
            && !rawExpression.contains("(")) //$NON-NLS-1$
        {
            return aggregateFunction + "(" + rawExpression + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return rawExpression;
    }

    /**
     * 1.43.x batch 4b: the three heuristic query-editing ops whose edit is a
     * lexical token-splice (flagged via {@code heuristicTextSplice} on success).
     */
    private static boolean isQuerySpliceOp(String op)
    {
        switch (op)
        {
            case "add_query_field": //$NON-NLS-1$
            case "remove_query_field": //$NON-NLS-1$
            case "add_query_condition": //$NON-NLS-1$
            case "remove_query_condition": //$NON-NLS-1$
                return true;
            default:
                return false;
        }
    }

    /**
     * Applies one schema-mutation operation on the resolved DCS schema. Called
     * inside the BM write transaction.
     * <p>
     * A removal that reports affected settings records that report here, on the model as it is
     * before the element is taken out. The report is a read and is not a settings write.
     * </p>
     */
    private Object applySchemaMutation(String op, Map<String, String> params, EObject schema,
        IProject project) throws Exception
    {
        // A retry of the same call computes the report again. A previous call's report must not
        // leak into an operation that does not build one.
        REMOVAL_IMPACT.remove();
        MutationHandler handler = mutations.get(op);
        if (handler == null)
        {
            throw new RuntimeException("Internal: unhandled op '" + op + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Object applied = handler.apply(params, schema, project);
        // What the handler left behind is read here, on the model the write just changed and
        // before the transaction closes: the settings a call writes are named only after they
        // exist, and a check that ran before the write would read the state it came to replace.
        SettingsWritten written = WRITTEN_HERE.get();
        if (written != null)
        {
            checkSettingsWritten(written);
        }
        return applied;
    }

    // -----------------------------------------------------------------------
    // Settings completeness - a warning on write, never a refusal
    // -----------------------------------------------------------------------

    /**
     * The {@code variant} a warning carries when the call wrote the settings of the schema's only
     * variant, or those of a dynamic list.
     */
    private static final String DEFAULT_SETTINGS_VARIANT = "default"; //$NON-NLS-1$

    /** The response field a call carries what the check found in. */
    private static final String SETTINGS_WARNINGS_TAG = "settingsWarnings"; //$NON-NLS-1$

    /** The response field saying an output parameter name went in unchecked. */
    private static final String OUTPUT_NAME_CHECKED_TAG = "outputParameterNameChecked"; //$NON-NLS-1$

    /** The response field carrying why the output parameter name could not be checked. */
    private static final String OUTPUT_NAME_CHECK_NOTE_TAG = "outputParameterNameCheckNote"; //$NON-NLS-1$

    /**
     * The settings objects the current call has written into.
     * <p>
     * A handler is handed the schema and reaches the settings it changes through
     * {@code settingsToWorkOn}, which hands it the settings of the variant the call names, of the
     * schema's only variant, or of a dynamic list; the operation the
     * caller named never says which. So the write path records what it touched, and the check
     * reads the record, rather than the check carrying a list of operation names: such a list
     * falls behind the registry the moment an operation is added or a handler starts touching
     * settings, and the ones it misses report nothing - a silence that reads as a clean answer.
     * </p>
     * <p>
     * One collection per call, held in a {@link ThreadLocal}: the write runs inside the BM
     * transaction, on the thread that opened it, and a call that opens a second collection inside
     * the first keeps the first rather than losing what it already holds.
     * </p>
     */
    private static final ThreadLocal<SettingsWritten> WRITTEN_HERE = new ThreadLocal<>();

    /**
     * The settings a removal found still pointing at what it is about to delete.
     * <p>
     * {@code null} means the call did not build the list ({@code reportAffectedSettings=false},
     * or the operation is not a removal). An empty list means the list was built and nothing
     * matched. The removal reads the settings and does not write them, so this is not recorded
     * through {@link #noteSettingsWritten}.
     * </p>
     */
    private static final ThreadLocal<List<Map<String, Object>>> REMOVAL_IMPACT = new ThreadLocal<>();

    /** What one call wrote into, and what the completeness check found there. */
    private static final class SettingsWritten
    {
        /** The settings objects the call reached, each once, in the order it reached them. */
        private final List<Object> settings = new ArrayList<>();

        /** What to call each of them in the answer, or null to name it after the call. */
        private final List<String> names = new ArrayList<>();

        /** What the check found, replaced on each pass over the settings in hand. */
        private final List<Map<String, Object>> warnings = new ArrayList<>();

        /** Why an output parameter name went in unchecked, or null when the check answered. */
        private String outputParameterNameNote;

        /**
         * Records a settings object the call is about to change.
         *
         * @param target the settings object.
         * @param name what to call it in the answer, or null to name it after the call.
         */
        void note(Object target, String name)
        {
            if (target == null || settings.contains(target))
            {
                return;
            }
            settings.add(target);
            names.add(name);
        }
    }

    /**
     * Opens the settings collection for a call, or returns the one already open.
     *
     * @return the collection this call records into
     */
    private static SettingsWritten beginSettingsScope()
    {
        SettingsWritten open = WRITTEN_HERE.get();
        if (open != null)
        {
            return open;
        }
        SettingsWritten scope = new SettingsWritten();
        WRITTEN_HERE.set(scope);
        return scope;
    }

    /**
     * Closes a settings collection, when it is still the one this call opened.
     *
     * @param scope what {@link #beginSettingsScope()} returned
     */
    private static void endSettingsScope(SettingsWritten scope)
    {
        if (WRITTEN_HERE.get() == scope)
        {
            WRITTEN_HERE.remove();
        }
    }

    /**
     * Records the settings an operation changes, when a call is collecting them.
     *
     * @param settings the settings object the handler works on.
     */
    private static void noteSettingsWritten(Object settings)
    {
        noteSettingsWritten(settings, null);
    }

    /**
     * Records the settings an operation changes under a name of its own.
     *
     * @param settings the settings object the handler works on.
     * @param name what to call it in the answer, or null to name it after the call.
     */
    private static void noteSettingsWritten(Object settings, String name)
    {
        SettingsWritten open = WRITTEN_HERE.get();
        if (open != null)
        {
            open.note(settings, name);
        }
    }

    /**
     * Adds what a call found to the tags of a schema-route answer, when it found anything.
     *
     * @param tags the result tags the answer is built from.
     * @param warnings what the call found, empty when the settings are complete.
     */
    static void attachSettingsWarnings(Map<String, Object> tags, List<Map<String, Object>> warnings)
    {
        if (tags != null && warnings != null && !warnings.isEmpty())
        {
            tags.put(SETTINGS_WARNINGS_TAG, warnings);
        }
    }

    /**
     * Records that an output parameter name is being written with no platform set to check it
     * against, when a call is collecting what it writes.
     *
     * @param note why the set could not be read.
     */
    private static void noteOutputParameterUnchecked(String note)
    {
        SettingsWritten open = WRITTEN_HERE.get();
        if (open != null)
        {
            open.outputParameterNameNote = note;
        }
    }

    /**
     * Adds the outcome of the output parameter name check to the tags of a schema-route answer.
     * <p>
     * Carried only when the name went in unchecked: a checked name says nothing, the way complete
     * settings carry no {@code settingsWarnings}.
     * </p>
     *
     * @param tags the result tags the answer is built from.
     * @param note why the set could not be read, or null when the name was checked.
     */
    static void attachOutputParameterNameCheck(Map<String, Object> tags, String note)
    {
        if (tags != null && note != null)
        {
            tags.put(OUTPUT_NAME_CHECKED_TAG, Boolean.FALSE);
            tags.put(OUTPUT_NAME_CHECK_NOTE_TAG, note);
        }
    }

    /**
     * Adds the outcome of the output parameter name check to a list-route answer.
     *
     * @param result the answer being built.
     * @param note why the set could not be read, or null when the name was checked.
     * @return the same answer, so the caller can finish building it
     */
    static ToolResult withOutputParameterNameCheck(ToolResult result, String note)
    {
        if (note != null)
        {
            result.put(OUTPUT_NAME_CHECKED_TAG, Boolean.FALSE);
            result.put(OUTPUT_NAME_CHECK_NOTE_TAG, note);
        }
        return result;
    }

    /**
     * Adds what a call found to a list-route answer, when it found anything.
     *
     * @param result the answer being built.
     * @param warnings what the call found, empty when the settings are complete.
     * @return the same answer, so the caller can finish building it
     */
    static ToolResult withSettingsWarnings(ToolResult result, List<Map<String, Object>> warnings)
    {
        if (warnings != null && !warnings.isEmpty())
        {
            result.put(SETTINGS_WARNINGS_TAG, warnings);
        }
        return result;
    }

    /**
     * Reads what a call wrote and collects the settings that are switched on and carry nothing to
     * act on.
     * <p>
     * Recomputes the whole list rather than appending to it: the BM write may run its action more
     * than once, and a second pass over an unchanged model has to answer the same thing.
     * </p>
     *
     * @param scope what the call recorded.
     */
    private void checkSettingsWritten(SettingsWritten scope)
    {
        scope.warnings.clear();
        for (int i = 0; i < scope.settings.size(); i++)
        {
            String name = scope.names.get(i);
            // A settings object recorded without a name is the settings of the schema's only
            // variant, or the whole of a dynamic list's: the call named no variant, and the answer
            // says `default` rather than inventing a name the call did not pass.
            scope.warnings.addAll(
                incompleteSettings(scope.settings.get(i), name != null ? name : DEFAULT_SETTINGS_VARIANT));
        }
    }


    /**
     * Names the settings of one variant that are switched on and compare against nothing.
     * <p>
     * Two things are looked for. A filter item whose comparison reads a value and has none: the
     * report is filtered by an empty value, which is not what a caller who asked for a filter
     * meant. And a data parameter holding a standard period with no dates, the period variant left
     * at its default: the report is restricted to a period that is empty at one end or at both.
     * A period spelled as a pair of date parameters is out of scope.
     * </p>
     * <p>
     * An element with {@code use=false} is not reported - a switched-off filter is how a quick
     * filter is prepared for the user to switch on, and it changes nothing until then - and the
     * items of a switched-off filter group are not looked at for the same reason.
     * </p>
     * <p>
     * The whole variant is read, not the element this call wrote: an element that was already
     * empty is exactly as empty as one written now, and the report is wrong either way.
     * </p>
     *
     * @param settings the settings object to read.
     * @param variant what to call it in the answer.
     * @return what was found, empty when the settings are complete.
     */
    private List<Map<String, Object>> incompleteSettings(Object settings, String variant)
    {
        List<Map<String, Object>> found = new ArrayList<>();
        if (!(settings instanceof EObject))
        {
            return found;
        }
        EObject asObject = (EObject)settings;
        Object filter = invokeGetter(asObject, "getFilter"); //$NON-NLS-1$
        if (filter instanceof EObject)
        {
            collectEmptyFilterValues((EObject)filter, "Filter", variant, found); //$NON-NLS-1$
        }
        collectEmptyPeriods(asObject, variant, found);
        return found;
    }

    /**
     * Walks a filter, or a group inside one, and reports the switched-on items that compare
     * against nothing.
     *
     * @param container the filter or group to read.
     * @param path how the container is addressed in the answer, for example {@code Filter}.
     * @param variant the settings variant being read.
     * @param found what to add the findings to.
     */
    private void collectEmptyFilterValues(EObject container, String path, String variant,
        List<Map<String, Object>> found)
    {
        EList<EObject> items = BmDcsHelper.getEObjectList(container, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            return;
        }
        for (int i = 0; i < items.size(); i++)
        {
            EObject item = items.get(i);
            String itemPath = path + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!modelFlag(item, "use")) //$NON-NLS-1$
            {
                continue;
            }
            if (item.eClass().getEStructuralFeature("right") == null) //$NON-NLS-1$
            {
                // A group rather than an item: it holds items of the filter's own, one level down.
                collectEmptyFilterValues(item, itemPath + ".Items", variant, found); //$NON-NLS-1$
                continue;
            }
            String comparisonType = literalOf(invokeGetter(item, "getComparisonType")); //$NON-NLS-1$
            if ("Filled".equalsIgnoreCase(comparisonType) //$NON-NLS-1$
                || "NotFilled".equalsIgnoreCase(comparisonType)) //$NON-NLS-1$
            {
                // The two comparisons that ask whether a field carries anything, and so take no
                // right-hand value at all. Every other comparison reads one.
                continue;
            }
            if (!rightSideIsEmpty(item))
            {
                continue;
            }
            Map<String, Object> warning = new LinkedHashMap<>();
            warning.put("variant", variant); //$NON-NLS-1$
            warning.put("path", itemPath); //$NON-NLS-1$
            warning.put("kind", "emptyFilterValue"); //$NON-NLS-1$ //$NON-NLS-2$
            warning.put("name", String.valueOf(fieldPathOf(invokeGetter(item, "getLeft")))); //$NON-NLS-1$ //$NON-NLS-2$
            warning.put("comparisonType", comparisonType == null ? "" : comparisonType); //$NON-NLS-1$ //$NON-NLS-2$
            found.add(warning);
        }
    }

    /**
     * Reports the data parameters of one settings object that hold an enabled standard period
     * with no dates.
     *
     * @param settings the settings object to read.
     * @param variant the settings variant being read.
     * @param found what to add the findings to.
     */
    private void collectEmptyPeriods(EObject settings, String variant,
        List<Map<String, Object>> found)
    {
        Object container = invokeGetter(settings, "getDataParameters"); //$NON-NLS-1$
        EList<EObject> entries = container instanceof EObject
            ? BmDcsHelper.getEObjectList(container, "getItems") : null; //$NON-NLS-1$
        if (entries == null)
        {
            return;
        }
        for (int i = 0; i < entries.size(); i++)
        {
            EObject entry = entries.get(i);
            if (!modelFlag(entry, "use") || !holdsAnEmptyPeriod(entry)) //$NON-NLS-1$
            {
                continue;
            }
            Object parameter = invokeGetter(entry, "getParameter"); //$NON-NLS-1$
            Object parameterName = parameter != null ? invokeGetter(parameter, "getValue") : null; //$NON-NLS-1$
            Map<String, Object> warning = new LinkedHashMap<>();
            warning.put("variant", variant); //$NON-NLS-1$
            warning.put("path", "DataParameters[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            warning.put("kind", "emptyPeriod"); //$NON-NLS-1$ //$NON-NLS-2$
            warning.put("name", parameterName == null ? "" : parameterName.toString()); //$NON-NLS-1$ //$NON-NLS-2$
            found.add(warning);
        }
    }

    /**
     * Reads one value of a data parameter and answers whether it is a standard period that is
     * restricted to nothing.
     * <p>
     * The period is recognised by the value it carries rather than by the parameter's declared
     * type: a setting whose type the configuration resolves is one the model may not have been
     * told about yet, while the carrier is there as soon as the value is.
     * </p>
     *
     * @param entry a data-parameter value.
     * @return true when one of its values is a standard period with both dates empty
     */
    private boolean holdsAnEmptyPeriod(EObject entry)
    {
        EList<EObject> values = BmDcsHelper.getEObjectList(entry, "getValues"); //$NON-NLS-1$
        if (values == null)
        {
            return false;
        }
        for (EObject value : values)
        {
            if (!"StandardPeriodValue".equals(value.eClass().getName())) //$NON-NLS-1$
            {
                continue;
            }
            Object period = invokeGetter(value, "getValue"); //$NON-NLS-1$
            if (!(period instanceof EObject))
            {
                return true;
            }
            EObject asObject = (EObject)period;
            // The model declares "Custom" as the period variant's default, so a period nobody
            // spelled out is read as one.
            String periodVariant = literalOf(modelValue(asObject, "variant")); //$NON-NLS-1$
            if (periodVariant != null && !"Custom".equalsIgnoreCase(periodVariant)) //$NON-NLS-1$
            {
                return false;
            }
            return isEmptyDate(modelValue(asObject, "startDate")) //$NON-NLS-1$
                && isEmptyDate(modelValue(asObject, "endDate")); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * Reads the right-hand side of a filter item and answers whether it is nothing to compare by.
     *
     * @param item a filter item.
     * @return true when the item was given no value, or every value it was given is undefined, an
     *         empty string or an empty list
     */
    private boolean rightSideIsEmpty(EObject item)
    {
        EList<EObject> right = BmDcsHelper.getEObjectList(item, "getRight"); //$NON-NLS-1$
        if (right == null || right.isEmpty())
        {
            return true;
        }
        for (EObject value : right)
        {
            if (!valueIsEmpty(value))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Answers whether one value on the right-hand side of a filter item compares by nothing.
     *
     * @param value one value of the right-hand side.
     * @return true for an undefined value, an empty string or an empty list
     */
    private boolean valueIsEmpty(EObject value)
    {
        String kind = value.eClass().getName();
        if ("UndefinedValue".equals(kind)) //$NON-NLS-1$
        {
            return true;
        }
        if ("StringValue".equals(kind)) //$NON-NLS-1$
        {
            Object text = invokeGetter(value, "getValue"); //$NON-NLS-1$
            return text == null || text.toString().isEmpty();
        }
        if ("FixedArrayValue".equals(kind)) //$NON-NLS-1$
        {
            EList<EObject> items = BmDcsHelper.getEObjectList(value, "getValues"); //$NON-NLS-1$
            return items == null || items.isEmpty();
        }
        return false;
    }

    /**
     * Reads a property of the model, so a value nobody set answers with the default the model
     * declares rather than with null.
     *
     * @param target the element.
     * @param feature the property name.
     * @return its value, or null when the element has no such property
     */
    private static Object modelValue(EObject target, String feature)
    {
        EStructuralFeature f = target.eClass().getEStructuralFeature(feature);
        return f != null ? target.eGet(f) : null;
    }

    /**
     * Reads a boolean property of the model.
     *
     * @param target the element.
     * @param feature the property name.
     * @return true when it is switched on; a property the element does not have counts as off
     */
    private static boolean modelFlag(EObject target, String feature)
    {
        return Boolean.TRUE.equals(modelValue(target, feature));
    }

    /**
     * Reads the literal of an enum-valued property, the spelling the model and the tool's own
     * arguments share.
     *
     * @param value the property value.
     * @return the literal, or null when there is no such property
     */
    private String literalOf(Object value)
    {
        Object literal = value == null ? null : invokeGetter(value, "getLiteral"); //$NON-NLS-1$
        return literal == null ? null : literal.toString();
    }

    /**
     * Answers whether a date the model holds is empty.
     * <p>
     * A date that was never set is null; the platform's empty date is the first day of year one,
     * which is what a value that was written empty comes back as.
     * </p>
     *
     * @param date the property value.
     * @return true when there is no date behind it
     */
    private boolean isEmptyDate(Object date)
    {
        if (date == null)
        {
            return true;
        }
        Object year = invokeGetter(date, "getYear"); //$NON-NLS-1$
        return !(year instanceof Number) || ((Number)year).intValue() <= 1;
    }

    // -----------------------------------------------------------------------
    // DCS mutation handlers (Phase 5.3)
    // -----------------------------------------------------------------------

    /**
     * A DCS query/object dataset must reference a schema-level dataSource,
     * otherwise the report's schema editor does not render the dataset node
     * (and the settings tree won't build on it). Reuses the first existing
     * dataSource, or creates a default local one ("ИсточникДанных1" / Local).
     * Returns the dataSource name to bind, or {@code null} if unavailable.
     */
    private String ensureDefaultDataSource(EObject schema)
    {
        EList<EObject> sources = BmDcsHelper.getEObjectList(schema, "getDataSources"); //$NON-NLS-1$
        if (sources == null)
        {
            return null;
        }
        for (EObject existing : sources)
        {
            Object nm = invokeGetter(existing, "getName"); //$NON-NLS-1$
            if (nm != null && !nm.toString().isEmpty())
            {
                return nm.toString();
            }
        }
        Object src = BmDcsHelper.createElement("createDataCompositionSchemaDataSource"); //$NON-NLS-1$
        if (src == null)
        {
            return null;
        }
        BmDcsHelper.setProperty(src, "name", "ИсточникДанных1"); //$NON-NLS-1$ //$NON-NLS-2$
        BmDcsHelper.setProperty(src, "dataSourceType", "Local"); //$NON-NLS-1$ //$NON-NLS-2$
        sources.add((EObject) src);
        return "ИсточникДанных1"; //$NON-NLS-1$
    }

    /**
     * 1.43.x batch 5: adds a {@code DataCompositionSchemaDataSource}. Required
     * {@code name}; optional {@code dataSourceType} (default "Local") and
     * {@code connectionString}. Idempotent on name (alreadyExists tag). Closes the
     * "DataSource auto-created only" reconciliation gap - enables multi-source schemas.
     */
    private Object doAddDataSource(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String dsType = orDefault(JsonUtils.extractStringArgument(params, "dataSourceType"), "Local"); //$NON-NLS-1$ //$NON-NLS-2$
        String connStr = JsonUtils.extractStringArgument(params, "connectionString"); //$NON-NLS-1$
        if (BmDcsHelper.findByNameInList(schema, "getDataSources", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "dataSource"); //$NON-NLS-1$
        }
        Object src = BmDcsHelper.createElement("createDataCompositionSchemaDataSource"); //$NON-NLS-1$
        if (src == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionSchemaDataSource not available"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(src, "name", name); //$NON-NLS-1$
        BmDcsHelper.setProperty(src, "dataSourceType", dsType); //$NON-NLS-1$
        if (connStr != null && !connStr.isEmpty())
        {
            BmDcsHelper.setProperty(src, "connectionString", connStr); //$NON-NLS-1$
        }
        EList<EObject> sources = BmDcsHelper.getEObjectList(schema, "getDataSources"); //$NON-NLS-1$
        if (sources == null)
        {
            throw new RuntimeException("Schema.getDataSources() not available"); //$NON-NLS-1$
        }
        sources.add((EObject) src);
        return name + " (type=" + dsType + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x batch 5: removes a data source by name (notFound tag when absent).
     * Surfaces a warning in the message when data sets still reference it by name
     * (those would dangle - repoint them via set_data_set_property).
     */
    private Object doRemoveDataSource(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> sources = BmDcsHelper.getEObjectList(schema, "getDataSources"); //$NON-NLS-1$
        if (sources == null)
        {
            throw new RuntimeException("Schema.getDataSources() not available"); //$NON-NLS-1$
        }
        EObject existing = BmDcsHelper.findByNameInList(schema, "getDataSources", name); //$NON-NLS-1$
        if (existing == null)
        {
            throw notFoundTag(name, "dataSource"); //$NON-NLS-1$
        }
        int referencing = countDataSetsReferencing(schema, name);
        sources.remove(existing);
        return referencing == 0 ? name
            : name + " (WARNING: " + referencing //$NON-NLS-1$
                + " data set(s) still reference it - repoint via set_data_set_property)"; //$NON-NLS-1$
    }

    /**
     * 1.43.x batch 5: updates {@code dataSourceType} and/or {@code connectionString}
     * on an existing data source (notFound tag when absent). Rename is intentionally
     * not supported here - data sets reference the source by name, so a rename would
     * need a cascade; remove + add (then repoint) is the explicit path.
     */
    private Object doSetDataSourceProperty(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EObject existing = BmDcsHelper.findByNameInList(schema, "getDataSources", name); //$NON-NLS-1$
        if (existing == null)
        {
            throw notFoundTag(name, "dataSource"); //$NON-NLS-1$
        }
        List<String> changed = new java.util.ArrayList<>();
        String dsType = JsonUtils.extractStringArgument(params, "dataSourceType"); //$NON-NLS-1$
        if (dsType != null && !dsType.isEmpty())
        {
            BmDcsHelper.setProperty(existing, "dataSourceType", dsType); //$NON-NLS-1$
            changed.add("dataSourceType"); //$NON-NLS-1$
        }
        String connStr = JsonUtils.extractStringArgument(params, "connectionString"); //$NON-NLS-1$
        if (connStr != null && !connStr.isEmpty())
        {
            BmDcsHelper.setProperty(existing, "connectionString", connStr); //$NON-NLS-1$
            changed.add("connectionString"); //$NON-NLS-1$
        }
        if (changed.isEmpty())
        {
            return name + " (no recognised properties passed - pass dataSourceType / connectionString)"; //$NON-NLS-1$
        }
        return name + " (updated: " + changed + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Counts data sets whose {@code dataSource} property equals {@code dataSourceName}. */
    private int countDataSetsReferencing(EObject schema, String dataSourceName)
    {
        EList<EObject> dataSets = BmDcsHelper.getEObjectList(schema, "getDataSets"); //$NON-NLS-1$
        if (dataSets == null)
        {
            return 0;
        }
        int count = 0;
        for (EObject ds : dataSets)
        {
            Object dsName = invokeGetter(ds, "getDataSource"); //$NON-NLS-1$
            if (dsName != null && dataSourceName.equals(dsName.toString()))
            {
                count++;
            }
        }
        return count;
    }

    /**
     * Adds a dataset to the schema.
     * <p>
     * The result names the dataset and the text the exported file has to contain, so a write that
     * lands and is then overwritten can be told apart from one that stuck.
     * </p>
     *
     * @param params name, and optionally queryText, dataSetType and dataObjectName
     * @param schema the schema root
     * @return what was written, including the text the file must carry
     */
    private Object doAddDataSet(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String queryText = JsonUtils.extractStringArgument(params, "queryText"); //$NON-NLS-1$
        String dataSetType = orDefault(JsonUtils.extractStringArgument(params, "dataSetType"), //$NON-NLS-1$
            "Query"); //$NON-NLS-1$
        if (BmDcsHelper.findByNameInList(schema, "getDataSets", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "dataSet"); //$NON-NLS-1$
        }
        String factoryMethod = "createDataCompositionSchemaDataSet" + dataSetType; //$NON-NLS-1$
        Object dataSet = BmDcsHelper.createElement(factoryMethod);
        if (dataSet == null)
        {
            throw new RuntimeException("DcsFactory." + factoryMethod + " not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BmDcsHelper.setProperty(dataSet, "name", name); //$NON-NLS-1$
        if (queryText != null && !queryText.isEmpty())
        {
            BmDcsHelper.setProperty(dataSet, "query", queryText); //$NON-NLS-1$
        }
        // Bind the dataset to a (default local) dataSource so the schema editor
        // renders it. Query/Object datasets carry a dataSource reference; Union
        // datasets don't have the property, so the set is a no-op there.
        String dataSourceName = ensureDefaultDataSource(schema);
        if (dataSourceName != null)
        {
            BmDcsHelper.setProperty(dataSet, "dataSource", dataSourceName); //$NON-NLS-1$
        }
        EList<EObject> dataSets = BmDcsHelper.getEObjectList(schema, "getDataSets"); //$NON-NLS-1$
        if (dataSets == null)
        {
            throw new RuntimeException("Schema.getDataSets() not available"); //$NON-NLS-1$
        }
        dataSets.add((EObject) dataSet);
        requireDataObjectName(params, dataSet, dataSetType);
        return new BmDcsHelper.Wrote(name, asWrittenInTheFile(name), dataSets.size(), "dataSets"); //$NON-NLS-1$
    }

    /**
     * The object an Object dataset reads, on every route that makes one.
     * <p>
     * Two routes create datasets - the schema's own {@code add_dataset} and a union's
     * {@code add_union_item} - and only the union's wrote the name: measured 12.09 on the stand,
     * the root dataset came back with no {@code objectName} in the file at all. A decision held
     * beside one of the two would have left the other exactly as broken, which is why this sits
     * where both call it.
     * </p>
     * <p>
     * The argument is refused on a non-Object dataset: a value that cannot land is not dropped in
     * silence.
     * </p>
     *
     * @param params the call, which may carry {@code dataObjectName}.
     * @param dataSet the dataset just created.
     * @param dataSetType its type, defaulted by the caller already.
     */
    private static void requireDataObjectName(Map<String, String> params, Object dataSet,
        String dataSetType)
    {
        String dataObjectName = JsonUtils.extractStringArgument(params, "dataObjectName"); //$NON-NLS-1$
        if (dataObjectName != null && !dataObjectName.isEmpty())
        {
            if (!"Object".equalsIgnoreCase(dataSetType)) //$NON-NLS-1$
            {
                throw new RuntimeException("dataObjectName names the object an Object dataset " //$NON-NLS-1$
                    + "reads - a " + dataSetType + " dataset has none. Remove it, or set " //$NON-NLS-1$
                    + "dataSetType=Object."); //$NON-NLS-1$
            }
            mustSet(dataSet, "objectName", dataObjectName); //$NON-NLS-1$
        }
        else if ("Object".equalsIgnoreCase(dataSetType)) //$NON-NLS-1$
        {
            // An Object dataset reads a named object, and nothing else names it. Created without
            // one it is a child that can never be finished.
            throw new RuntimeException(
                "an Object dataset reads a named object - pass dataObjectName"); //$NON-NLS-1$
        }
    }

    /**
     * Writes a property and refuses when it did not take.
     * <p>
     * The setter is found by name, so a name the model spells differently reports back that the
     * property is absent. Discarding that answer leaves a call that says it wrote something it did
     * not.
     * </p>
     *
     * @param target what to write to.
     * @param property the property name as the model spells it.
     * @param value the value.
     */
    private static void mustSet(Object target, String property, Object value)
    {
        String failed = BmDcsHelper.setProperty(target, property, value);
        if (failed != null)
        {
            throw new RuntimeException(failed);
        }
    }

    /**
     * Writes an enumeration property, or refuses before the caller adds the element.
     * <p>
     * The setter's answer used to be discarded, so an unknown literal was reported as written and
     * the model kept the enumeration's default. The refusal carries that answer and, when the
     * property is an enumeration, the literals it accepts.
     * </p>
     *
     * @param target the element, not yet added to the model the caller will read back
     * @param property the property name as the model spells it
     * @param value the literal the caller asked for
     */
    private static void mustSetEnum(Object target, String property, Object value)
    {
        String failed = BmDcsHelper.setProperty(target, property, value);
        if (failed == null)
        {
            return;
        }
        String allowed = enumLiterals(target, property);
        if (allowed.isEmpty())
        {
            throw new RuntimeException(failed);
        }
        throw new RuntimeException(failed + ". Allowed: " + allowed); //$NON-NLS-1$
    }

    /**
     * The literals an enumeration property accepts.
     *
     * @param target the element that carries the property
     * @param property the property name as the model spells it
     * @return the literals, comma-separated, or an empty string when the property is not an
     *         enumeration
     */
    private static String enumLiterals(Object target, String property)
    {
        if (target == null || property == null || property.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        String setter = "set" + Character.toUpperCase(property.charAt(0)) //$NON-NLS-1$
            + property.substring(1);
        for (java.lang.reflect.Method method : target.getClass().getMethods())
        {
            if (!setter.equals(method.getName()) || method.getParameterCount() != 1)
            {
                continue;
            }
            Class<?> type = method.getParameterTypes()[0];
            if (!type.isEnum())
            {
                continue;
            }
            Object[] constants = type.getEnumConstants();
            if (constants == null || constants.length == 0)
            {
                return ""; //$NON-NLS-1$
            }
            StringBuilder listed = new StringBuilder();
            for (Object constant : constants)
            {
                if (listed.length() > 0)
                {
                    listed.append(", "); //$NON-NLS-1$
                }
                listed.append(String.valueOf(constant));
            }
            return listed.toString();
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * Adds a nested schema to the schema root.
     * <p>
     * A nested schema is a composition schema of its own, named and addressed from the outer one.
     * It is created empty: what goes inside it is written by the same operations that write the
     * outer schema, aimed at it by name.
     * </p>
     *
     * @param params name, and optionally title and url.
     * @param schema the schema root.
     * @return the name written
     */
    private Object doAddNestedSchema(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String url = JsonUtils.extractStringArgument(params, "url"); //$NON-NLS-1$
        String title = JsonUtils.extractStringArgument(params, "title"); //$NON-NLS-1$
        EList<EObject> nested = BmDcsHelper.getEObjectList(schema, "getNestedSchemas"); //$NON-NLS-1$
        if (nested == null)
        {
            throw new RuntimeException("Schema.getNestedSchemas() not available"); //$NON-NLS-1$
        }
        if (BmDcsHelper.findByNameInList(schema, "getNestedSchemas", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "nestedSchema"); //$NON-NLS-1$
        }
        mustNotLookLikeAPath(name, "nested schema"); //$NON-NLS-1$
        Object entry = BmDcsHelper.createElement("createNestedDataCompositionSchema"); //$NON-NLS-1$
        if (entry == null)
        {
            throw new RuntimeException(
                "DcsFactory.createNestedDataCompositionSchema not available"); //$NON-NLS-1$
        }
        mustSet(entry, "name", name); //$NON-NLS-1$
        if (url != null && !url.isEmpty())
        {
            // The model spells this one URL, and the setter name is built by upper-casing the
            // first letter alone - so "url" would ask for a setter that is not there.
            mustSet(entry, "URL", url); //$NON-NLS-1$
        }
        if (title != null && !title.isEmpty())
        {
            setPresentationProperty(entry, "title", title); //$NON-NLS-1$
            Object written = invokeGetter(entry, "getTitle"); //$NON-NLS-1$
            // The carrier is built even when the text does not go into it, so its presence proves
            // nothing - the text has to come back.
            Object text = written == null ? null : invokeGetter(written, "getValue"); //$NON-NLS-1$
            if (text == null || !title.equals(String.valueOf(text)))
            {
                throw new RuntimeException("the title could not be written"); //$NON-NLS-1$
            }
        }
        // Without a schema of its own the entry names nothing: the outer schema would carry a
        // nested schema that has no datasets and no fields to address, and nestedSchemaName would
        // refuse it afterwards.
        Object inner = BmDcsHelper.createElement("createDataCompositionSchema"); //$NON-NLS-1$
        if (inner == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionSchema not available"); //$NON-NLS-1$
        }
        mustSet(entry, "schema", inner); //$NON-NLS-1$
        nested.add((EObject)entry);
        // What the export must contain for this to have held, and how many the collection came to
        // hold - the write guards read both and refuse a change that did not reach the file.
        return new BmDcsHelper.Wrote(name, asWrittenInTheFile(name), nested.size(),
            "nestedSchemas"); //$NON-NLS-1$
    }

    /**
     * An integer argument, refusing a value that is not one.
     * <p>
     * A malformed value is not an absent value: reading {@code rowIndex=0.5} as "the default" puts
     * the cell in a row the caller did not name and reports success.
     * </p>
     *
     * @param params the arguments.
     * @param key the argument name.
     * @param fallback what an ABSENT argument means.
     * @return the number asked for
     */
    private static int strictInt(Map<String, String> params, String key, int fallback)
    {
        String raw = JsonUtils.extractStringArgument(params, key);
        if (raw == null || raw.trim().isEmpty())
        {
            return fallback;
        }
        try
        {
            return Integer.parseInt(raw.trim());
        }
        catch (NumberFormatException notANumber)
        {
            throw new RuntimeException("'" + key + "' takes a whole number; '" + raw //$NON-NLS-1$ //$NON-NLS-2$
                + "' is not one."); //$NON-NLS-1$
        }
    }

    /**
     * A true-or-false argument, refusing anything else.
     *
     * @param params the arguments.
     * @param key the argument name.
     * @param fallback what an ABSENT argument means.
     * @return what was asked for
     */
    private static boolean strictFlag(Map<String, String> params, String key, boolean fallback)
    {
        String raw = JsonUtils.extractStringArgument(params, key);
        if (raw == null || raw.trim().isEmpty())
        {
            return fallback;
        }
        String value = raw.trim();
        if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return Boolean.parseBoolean(value);
        }
        throw new RuntimeException("'" + key + "' takes true or false; '" + raw //$NON-NLS-1$ //$NON-NLS-2$
            + "' is neither."); //$NON-NLS-1$
    }

    /**
     * What the schema still says is drawn with the named template, or <code>null</code>.
     *
     * @param schema the schema root.
     * @param templateName the template.
     * @return a readable list of what still names it
     */
    private String whatIsStillDrawnWith(EObject schema, String templateName)
    {
        StringBuilder using = new StringBuilder();
        String[][] where = {
            {"getFieldTemplates", "getField"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"getGroupTemplates", "getGroupName"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"getGroupHeaderTemplates", "getGroupName"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"getTotalFieldsTemplates", "getGroupName1"}}; //$NON-NLS-1$ //$NON-NLS-2$
        for (String[] pair : where)
        {
            EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, pair[0]);
            if (bindings == null)
            {
                continue;
            }
            for (EObject binding : bindings)
            {
                // The template was found without regard to case, so a binding naming it in
                // another case still names it. Comparing exactly here let the removal through and
                // left the binding pointing at nothing.
                if (!templateName.equalsIgnoreCase(
                    String.valueOf(invokeGetter(binding, "getTemplate")))) //$NON-NLS-1$
                {
                    continue;
                }
                Object what = invokeGetter(binding, pair[1]);
                if (using.length() > 0)
                {
                    using.append(", "); //$NON-NLS-1$
                }
                using.append(what instanceof EObject ? fieldPathOf(what) : String.valueOf(what));
            }
        }
        return using.length() > 0 ? using.toString() : null;
    }

    /**
     * The area type the model gives a group template that was not told one.
     *
     * @param binding an entry of the collection.
     * @return the default as text, or <code>null</code> when the model names none
     */
    private static String defaultAreaType(EObject binding)
    {
        org.eclipse.emf.ecore.EStructuralFeature feature =
            binding.eClass().getEStructuralFeature("templateType"); //$NON-NLS-1$
        Object fallback = feature == null ? null : feature.getDefaultValue();
        return fallback == null ? null : String.valueOf(fallback);
    }

    /**
     * The binding that says how a grouping is drawn, if there is one of that type.
     *
     * @param bindings the group templates of one collection.
     * @param groupName the grouping.
     * @param templateType the kind of area, or <code>null</code> for the model's default.
     * @return the binding, or <code>null</code>
     */
    private EObject groupTemplateFor(EList<EObject> bindings, String groupName, String templateType)
    {
        for (EObject existing : bindings)
        {
            if (!groupName.equalsIgnoreCase(
                String.valueOf(invokeGetter(existing, "getGroupName")))) //$NON-NLS-1$
            {
                continue;
            }
            Object heldType = invokeGetter(existing, "getTemplateType"); //$NON-NLS-1$
            String held = heldType == null ? null : String.valueOf(heldType);
            // An entry made without an area type does not carry none - it carries whatever the
            // model gives it. So a call that names no type means that same default, and the
            // default is read off the feature rather than assumed to be any particular one.
            String asked = templateType == null || templateType.isEmpty()
                ? defaultAreaType(existing) : templateType;
            if (asked == null)
            {
                // The model offers no default either, so the only entry that can be meant is one
                // carrying nothing.
                if (held == null || held.isEmpty())
                {
                    return existing;
                }
                continue;
            }
            if (held != null && asked.equalsIgnoreCase(held))
            {
                return existing;
            }
        }
        return null;
    }

    /**
     * Adds a named template to the schema, with an empty body.
     * <p>
     * A schema names its templates and then says which field or grouping is drawn with each. The
     * body is filled by add_template_row and add_template_cell.
     * </p>
     *
     * @param params the name.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddSchemaTemplate(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        mustNotLookLikeAPath(name, "template"); //$NON-NLS-1$
        EList<EObject> templates = BmDcsHelper.getEObjectList(schema, "getTemplates"); //$NON-NLS-1$
        if (templates == null)
        {
            throw new RuntimeException("Schema.getTemplates() not available"); //$NON-NLS-1$
        }
        if (BmDcsHelper.findByNameInList(schema, "getTemplates", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "template"); //$NON-NLS-1$
        }
        Object description =
            BmDcsHelper.createElement("createDataCompositionSchemaTemplateDescription"); //$NON-NLS-1$
        if (description == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionSchemaTemplateDescription not available"); //$NON-NLS-1$
        }
        mustSet(description, "name", name); //$NON-NLS-1$
        // A description with no body names a template that draws nothing, and nothing else creates
        // the body afterwards.
        Object body = BmDcsHelper.createElement("createDataCompositionAreaTemplate"); //$NON-NLS-1$
        if (body == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionAreaTemplate not available"); //$NON-NLS-1$
        }
        mustSet(description, "template", body); //$NON-NLS-1$
        templates.add((EObject)description);
        return new BmDcsHelper.Wrote(name, asWrittenInTheFile(name), templates.size(),
            "templates"); //$NON-NLS-1$
    }

    /**
     * Removes a named template.
     * <p>
     * What referred to it by name is left alone: a field template naming a template that is gone
     * reads as a defect of the schema, which is what it is, rather than being silently rewritten.
     * </p>
     *
     * @param params the name.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doRemoveSchemaTemplate(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> templates = BmDcsHelper.getEObjectList(schema, "getTemplates"); //$NON-NLS-1$
        if (templates == null)
        {
            throw new RuntimeException("Schema.getTemplates() not available"); //$NON-NLS-1$
        }
        Object found = BmDcsHelper.findByNameInList(schema, "getTemplates", name); //$NON-NLS-1$
        if (found == null)
        {
            throw notFoundTag(name, "template"); //$NON-NLS-1$
        }
        // A binding holds the name as text, so removing the template would leave the schema drawing
        // a field with something that is not there and nothing would say so. Naming what still uses
        // it beats both breaking the schema and silently rewriting the bindings.
        String stillUsedBy = whatIsStillDrawnWith(schema, name);
        if (stillUsedBy != null)
        {
            throw new RuntimeException("'" + name + "' is still what draws " + stillUsedBy //$NON-NLS-1$ //$NON-NLS-2$
                + ". Take those back first, or they would name a template that is gone."); //$NON-NLS-1$
        }
        templates.remove(found);
        return new BmDcsHelper.Wrote(name, null, templates.size(), "templates"); //$NON-NLS-1$
    }

    /**
     * Adds a row to the body of a named template.
     *
     * @param params schemaTemplateName.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddTemplateRow(Map<String, String> params, EObject schema)
    {
        String templateName = required(params, "schemaTemplateName"); //$NON-NLS-1$
        EList<EObject> rows = templateRowsOf(schema, templateName);
        Object row = BmDcsHelper.createElement("createDataCompositionAreaTemplateTableRow"); //$NON-NLS-1$
        if (row == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionAreaTemplateTableRow not available"); //$NON-NLS-1$
        }
        rows.add((EObject)row);
        return new BmDcsHelper.Wrote("row " + rows.size() + " of " + templateName, null, //$NON-NLS-1$ //$NON-NLS-2$
            rows.size(), "rows of " + templateName); //$NON-NLS-1$
    }

    /**
     * Adds a cell to a row of a named template, and what stands in it.
     * <p>
     * A cell with nothing in it draws a blank, so a field may be given: it becomes what the cell
     * shows.
     * </p>
     *
     * @param params schemaTemplateName, rowIndex and optionally field.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddTemplateCell(Map<String, String> params, EObject schema)
    {
        String templateName = required(params, "schemaTemplateName"); //$NON-NLS-1$
        // A cell shows a field, and expression already means the expression of a calculated field.
        String field = JsonUtils.extractStringArgument(params, "field"); //$NON-NLS-1$
        EList<EObject> rows = templateRowsOf(schema, templateName);
        int rowIndex = strictInt(params, "rowIndex", rows.size() - 1); //$NON-NLS-1$
        if (rowIndex < 0 || rowIndex >= rows.size())
        {
            throw new RuntimeException("'" + templateName + "' has " + rows.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " row(s); add one with add_template_row before putting a cell in it."); //$NON-NLS-1$
        }
        EList<EObject> cells = BmDcsHelper.getEObjectList(rows.get(rowIndex), "getCells"); //$NON-NLS-1$
        if (cells == null)
        {
            throw new RuntimeException("the row does not hold cells in this model"); //$NON-NLS-1$
        }
        Object cell = BmDcsHelper.createElement("createDataCompositionAreaTemplateTableCell"); //$NON-NLS-1$
        if (cell == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionAreaTemplateTableCell not available"); //$NON-NLS-1$
        }
        if (field != null && !field.isEmpty())
        {
            Object item = BmDcsHelper.createElement("createDataCompositionAreaTemplateField"); //$NON-NLS-1$
            if (item == null)
            {
                throw new RuntimeException(
                    "DcsFactory.createDataCompositionAreaTemplateField not available"); //$NON-NLS-1$
            }
            setFieldProperty(item, "value", field); //$NON-NLS-1$
            if (invokeGetter(item, "getValue") == null) //$NON-NLS-1$
            {
                throw new RuntimeException("the field the cell shows could not be written"); //$NON-NLS-1$
            }
            EList<EObject> items = BmDcsHelper.getEObjectList(cell, "getItem"); //$NON-NLS-1$
            if (items == null)
            {
                throw new RuntimeException("the cell does not hold items in this model"); //$NON-NLS-1$
            }
            items.add((EObject)item);
        }
        cells.add((EObject)cell);
        // A cell showing a field puts that field in the file, which is something the guards can
        // look for. An empty cell writes nothing that tells it apart from any other empty cell.
        return new BmDcsHelper.Wrote("cell " + cells.size() + " in row " + rowIndex + " of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + templateName, field != null && !field.isEmpty() ? asWrittenInTheFile(field) : null,
            cells.size(), "cells of row " + rowIndex + " of " + templateName); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Says which named template draws a field.
     *
     * @param params field and schemaTemplateName.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddFieldTemplate(Map<String, String> params, EObject schema)
    {
        String field = required(params, "field"); //$NON-NLS-1$
        String templateName = required(params, "schemaTemplateName"); //$NON-NLS-1$
        mustNameATemplateThatExists(schema, templateName);
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, "getFieldTemplates"); //$NON-NLS-1$
        if (bindings == null)
        {
            throw new RuntimeException("Schema.getFieldTemplates() not available"); //$NON-NLS-1$
        }
        if (fieldTemplateFor(bindings, field) != null)
        {
            throw alreadyExistsTag(field, "fieldTemplate"); //$NON-NLS-1$
        }
        Object binding = BmDcsHelper.createElement("createDataCompositionSchemaFieldTemplate"); //$NON-NLS-1$
        if (binding == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionSchemaFieldTemplate not available"); //$NON-NLS-1$
        }
        setFieldProperty(binding, "field", field); //$NON-NLS-1$
        if (invokeGetter(binding, "getField") == null) //$NON-NLS-1$
        {
            throw new RuntimeException("the field could not be written"); //$NON-NLS-1$
        }
        mustSet(binding, "template", templateName); //$NON-NLS-1$
        bindings.add((EObject)binding);
        return new BmDcsHelper.Wrote(field + " drawn with " + templateName, //$NON-NLS-1$
            asWrittenInTheFile(field), bindings.size(), "fieldTemplates"); //$NON-NLS-1$
    }

    /**
     * Takes back what said a field is drawn with a template.
     *
     * @param params field.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doRemoveFieldTemplate(Map<String, String> params, EObject schema)
    {
        String field = required(params, "field"); //$NON-NLS-1$
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, "getFieldTemplates"); //$NON-NLS-1$
        if (bindings == null)
        {
            throw new RuntimeException("Schema.getFieldTemplates() not available"); //$NON-NLS-1$
        }
        EObject found = fieldTemplateFor(bindings, field);
        if (found == null)
        {
            throw notFoundTag(field, "fieldTemplate"); //$NON-NLS-1$
        }
        bindings.remove(found);
        return new BmDcsHelper.Wrote(field, null, bindings.size(), "fieldTemplates"); //$NON-NLS-1$
    }

    /**
     * Says which template draws the totals where two groupings cross.
     * <p>
     * The entry names both groupings and the area type of each, so all four together are what tell
     * one entry from another - naming only the first would make the totals of a different crossing
     * look like the same entry.
     * </p>
     *
     * @param params groupName, groupName2, templateType, templateType2 and schemaTemplateName.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddTotalTemplate(Map<String, String> params, EObject schema)
    {
        String first = required(params, "groupName"); //$NON-NLS-1$
        String second = required(params, "groupName2"); //$NON-NLS-1$
        String templateName = required(params, "schemaTemplateName"); //$NON-NLS-1$
        String firstType = JsonUtils.extractStringArgument(params, "templateType"); //$NON-NLS-1$
        String secondType = JsonUtils.extractStringArgument(params, "templateType2"); //$NON-NLS-1$
        mustNameATemplateThatExists(schema, templateName);
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, "getTotalFieldsTemplates"); //$NON-NLS-1$
        if (bindings == null)
        {
            throw new RuntimeException("Schema.getTotalFieldsTemplates() not available"); //$NON-NLS-1$
        }
        if (totalTemplateFor(bindings, first, firstType, second, secondType) != null)
        {
            throw alreadyExistsTag(first + " x " + second, "totalTemplate"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Object binding =
            BmDcsHelper.createElement("createDataCompositionSchemaTotalFieldsTemplate"); //$NON-NLS-1$
        if (binding == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionSchemaTotalFieldsTemplate not available"); //$NON-NLS-1$
        }
        mustSet(binding, "groupName1", first); //$NON-NLS-1$
        mustSet(binding, "groupName2", second); //$NON-NLS-1$
        mustSet(binding, "template", templateName); //$NON-NLS-1$
        if (firstType != null && !firstType.isEmpty())
        {
            mustSet(binding, "templateType1", firstType); //$NON-NLS-1$
        }
        if (secondType != null && !secondType.isEmpty())
        {
            mustSet(binding, "templateType2", secondType); //$NON-NLS-1$
        }
        bindings.add((EObject)binding);
        // One substring cannot name a crossing: every entry starting from the same grouping
        // writes this same text. It catches an export that carries nothing of this entry at all,
        // and it does not catch an export that kept another crossing of the same first grouping.
        return new BmDcsHelper.Wrote(first + " x " + second + " drawn with " + templateName, //$NON-NLS-1$ //$NON-NLS-2$
            asWrittenInTheFile(first), bindings.size(), "totalFieldsTemplates"); //$NON-NLS-1$
    }

    /**
     * Takes back what said a crossing of two groupings is drawn with a template.
     *
     * @param params groupName, groupName2 and the two area types.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doRemoveTotalTemplate(Map<String, String> params, EObject schema)
    {
        String first = required(params, "groupName"); //$NON-NLS-1$
        String second = required(params, "groupName2"); //$NON-NLS-1$
        String firstType = JsonUtils.extractStringArgument(params, "templateType"); //$NON-NLS-1$
        String secondType = JsonUtils.extractStringArgument(params, "templateType2"); //$NON-NLS-1$
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, "getTotalFieldsTemplates"); //$NON-NLS-1$
        if (bindings == null)
        {
            throw new RuntimeException("Schema.getTotalFieldsTemplates() not available"); //$NON-NLS-1$
        }
        EObject found = totalTemplateFor(bindings, first, firstType, second, secondType);
        if (found == null)
        {
            throw notFoundTag(first + " x " + second, "totalTemplate"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        bindings.remove(found);
        return new BmDcsHelper.Wrote(first + " x " + second, null, bindings.size(), //$NON-NLS-1$
            "totalFieldsTemplates"); //$NON-NLS-1$
    }

    /**
     * The entry for a crossing of two groupings, if there is one.
     *
     * @param bindings the totals templates of the schema.
     * @param first the first grouping.
     * @param firstType its area type, or <code>null</code> for the model's default.
     * @param second the second grouping.
     * @param secondType its area type, or <code>null</code> for the model's default.
     * @return the entry, or <code>null</code>
     */
    private EObject totalTemplateFor(EList<EObject> bindings, String first, String firstType,
        String second, String secondType)
    {
        for (EObject existing : bindings)
        {
            if (!first.equalsIgnoreCase(String.valueOf(invokeGetter(existing, "getGroupName1"))) //$NON-NLS-1$
                || !second.equalsIgnoreCase(
                    String.valueOf(invokeGetter(existing, "getGroupName2")))) //$NON-NLS-1$
            {
                continue;
            }
            if (sameAreaType(existing, "templateType1", "getTemplateType1", firstType) //$NON-NLS-1$ //$NON-NLS-2$
                && sameAreaType(existing, "templateType2", "getTemplateType2", secondType)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return existing;
            }
        }
        return null;
    }

    /**
     * The spelling the model uses for one of a feature's constants.
     *
     * @param feature the feature the constant belongs to.
     * @param spelling what the caller wrote.
     * @return the model's own spelling, or <code>null</code> when it names no such constant
     */
    private static String canonicalLiteral(org.eclipse.emf.ecore.EStructuralFeature feature,
        String spelling)
    {
        if (feature == null || !(feature.getEType() instanceof org.eclipse.emf.ecore.EEnum))
        {
            return null;
        }
        for (org.eclipse.emf.ecore.EEnumLiteral literal
            : ((org.eclipse.emf.ecore.EEnum)feature.getEType()).getELiterals())
        {
            if (literal.getName().equalsIgnoreCase(spelling)
                || literal.getLiteral().equalsIgnoreCase(spelling))
            {
                return literal.getLiteral();
            }
        }
        return null;
    }

    /**
     * Whether an entry carries the area type a call asked for.
     * <p>
     * A call naming none means the model's default, because an entry made without one carries that
     * rather than nothing.
     * </p>
     *
     * @param entry the entry.
     * @param feature the feature name, for reading its default.
     * @param getter how to read what the entry carries.
     * @param asked what the call named, or <code>null</code>.
     * @return true when they are the same type
     */
    private boolean sameAreaType(EObject entry, String feature, String getter, String asked)
    {
        Object heldType = invokeGetter(entry, getter);
        String held = heldType == null ? null : String.valueOf(heldType);
        org.eclipse.emf.ecore.EStructuralFeature f = entry.eClass().getEStructuralFeature(feature);
        String wanted = asked;
        if (wanted == null || wanted.isEmpty())
        {
            Object fallback = f == null ? null : f.getDefaultValue();
            wanted = fallback == null ? null : String.valueOf(fallback);
        }
        else
        {
            // A caller may spell a constant the way the model declares it (OVERALL_FOOTER) while
            // the model stores it the way it prints it (OverallFooter). Asking the enumeration for
            // the canonical spelling makes both name the same entry; comparing the typed text to
            // the stored text made the second call find nothing and the second add duplicate.
            String canonical = canonicalLiteral(f, wanted);
            if (canonical != null)
            {
                wanted = canonical;
            }
        }
        if (wanted == null)
        {
            return held == null || held.isEmpty();
        }
        return held != null && wanted.equalsIgnoreCase(held);
    }

    /**
     * Says which named template draws a grouping, as its header or as its body.
     *
     * @param params groupName, schemaTemplateName, templateType and header.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doAddGroupTemplate(Map<String, String> params, EObject schema)
    {
        String groupName = required(params, "groupName"); //$NON-NLS-1$
        String templateName = required(params, "schemaTemplateName"); //$NON-NLS-1$
        String templateType = JsonUtils.extractStringArgument(params, "templateType"); //$NON-NLS-1$
        boolean header = strictFlag(params, "header", false); //$NON-NLS-1$
        mustNameATemplateThatExists(schema, templateName);
        String collection = header ? "getGroupHeaderTemplates" : "getGroupTemplates"; //$NON-NLS-1$ //$NON-NLS-2$
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, collection);
        if (bindings == null)
        {
            throw new RuntimeException("Schema." + collection + "() not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // A grouping is drawn differently in its header, its footer and its overall lines, so
        // the entry is the grouping AND the type - not the grouping alone.
        if (groupTemplateFor(bindings, groupName, templateType) != null)
        {
            throw alreadyExistsTag(groupName
                + (templateType != null && !templateType.isEmpty() ? " " + templateType : ""), //$NON-NLS-1$ //$NON-NLS-2$
                "groupTemplate"); //$NON-NLS-1$
        }
        Object binding = BmDcsHelper.createElement("createDataCompositionSchemaGroupTemplate"); //$NON-NLS-1$
        if (binding == null)
        {
            throw new RuntimeException(
                "DcsFactory.createDataCompositionSchemaGroupTemplate not available"); //$NON-NLS-1$
        }
        mustSet(binding, "groupName", groupName); //$NON-NLS-1$
        mustSet(binding, "template", templateName); //$NON-NLS-1$
        if (templateType != null && !templateType.isEmpty())
        {
            mustSet(binding, "templateType", templateType); //$NON-NLS-1$
        }
        bindings.add((EObject)binding);
        return new BmDcsHelper.Wrote(groupName + " drawn with " + templateName, //$NON-NLS-1$
            asWrittenInTheFile(groupName), bindings.size(), collection);
    }

    /**
     * Takes back what said a grouping is drawn with a template.
     *
     * @param params groupName and header.
     * @param schema the schema root.
     * @return what the write guards need to see
     */
    private Object doRemoveGroupTemplate(Map<String, String> params, EObject schema)
    {
        String groupName = required(params, "groupName"); //$NON-NLS-1$
        String templateType = JsonUtils.extractStringArgument(params, "templateType"); //$NON-NLS-1$
        boolean header = strictFlag(params, "header", false); //$NON-NLS-1$
        String collection = header ? "getGroupHeaderTemplates" : "getGroupTemplates"; //$NON-NLS-1$ //$NON-NLS-2$
        EList<EObject> bindings = BmDcsHelper.getEObjectList(schema, collection);
        if (bindings == null)
        {
            throw new RuntimeException("Schema." + collection + "() not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        EObject found = groupTemplateFor(bindings, groupName, templateType);
        if (found == null)
        {
            throw notFoundTag(groupName, "groupTemplate"); //$NON-NLS-1$
        }
        bindings.remove(found);
        return new BmDcsHelper.Wrote(groupName, null, bindings.size(), collection);
    }

    /**
     * The rows of the body of a named template.
     *
     * @param schema the schema root.
     * @param templateName the template.
     * @return its rows, never <code>null</code>
     */
    private EList<EObject> templateRowsOf(EObject schema, String templateName)
    {
        Object description = BmDcsHelper.findByNameInList(schema, "getTemplates", templateName); //$NON-NLS-1$
        if (description == null)
        {
            throw notFoundTag(templateName, "template"); //$NON-NLS-1$
        }
        Object body = invokeGetter(description, "getTemplate"); //$NON-NLS-1$
        if (body == null)
        {
            // An empty body does not survive the file: add_schema_template creates one and the
            // serializer writes <template xsi:nil="true"/>, so the template comes back bodiless and
            // every operation on it was refused. It is created here, where something is about to go
            // into it and it will therefore have content to serialize.
            body = BmDcsHelper.createElement("createDataCompositionAreaTemplate"); //$NON-NLS-1$
            if (body == null)
            {
                throw new RuntimeException(
                    "DcsFactory.createDataCompositionAreaTemplate not available"); //$NON-NLS-1$
            }
            mustSet(description, "template", body); //$NON-NLS-1$
        }
        EList<EObject> rows = BmDcsHelper.getEObjectList(body, "getItems"); //$NON-NLS-1$
        if (rows == null)
        {
            throw new RuntimeException("the body of '" + templateName //$NON-NLS-1$
                + "' does not hold rows in this model."); //$NON-NLS-1$
        }
        return rows;
    }

    /**
     * Refuses a binding that names a template the schema does not have.
     * <p>
     * The binding holds the name as text, so nothing else would notice - the schema would carry a
     * field drawn with a template that is not there.
     * </p>
     *
     * @param schema the schema root.
     * @param templateName the template named.
     */
    private void mustNameATemplateThatExists(EObject schema, String templateName)
    {
        if (BmDcsHelper.findByNameInList(schema, "getTemplates", templateName) == null) //$NON-NLS-1$
        {
            throw notFoundTag(templateName, "template"); //$NON-NLS-1$
        }
    }

    /**
     * The binding that says how a field is drawn, if there is one.
     *
     * @param bindings the field templates of the schema.
     * @param field the field path.
     * @return the binding, or <code>null</code>
     */
    private EObject fieldTemplateFor(EList<EObject> bindings, String field)
    {
        for (EObject existing : bindings)
        {
            // The field is an object, not a string: its own toString names neither the path nor
            // anything stable. fieldPathOf reads the path out of it, which is what every other
            // comparison in this tool uses.
            String held = fieldPathOf(invokeGetter(existing, "getField")); //$NON-NLS-1$
            if (held != null && field.equalsIgnoreCase(held))
            {
                return existing;
            }
        }
        return null;
    }

    /**
     * Removes a nested schema by name.
     *
     * @param params the name.
     * @param schema the schema root.
     * @return the name removed
     */
    private Object doRemoveNestedSchema(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> nested = BmDcsHelper.getEObjectList(schema, "getNestedSchemas"); //$NON-NLS-1$
        if (nested == null)
        {
            throw new RuntimeException("Schema.getNestedSchemas() not available"); //$NON-NLS-1$
        }
        Object found = BmDcsHelper.findByNameInList(schema, "getNestedSchemas", name); //$NON-NLS-1$
        if (found == null)
        {
            throw notFoundTag(name, "nestedSchema"); //$NON-NLS-1$
        }
        nested.remove(found);
        // Nothing has to APPEAR for a removal, so the count is the only thing the guards can check
        // - and without it a removal that did not reach the file reports success.
        return new BmDcsHelper.Wrote(name, null, nested.size(), "nestedSchemas"); //$NON-NLS-1$
    }

    /**
     * Adds a child dataset to a union.
     * <p>
     * A union holds datasets rather than a query of its own, which is why replacing the query of a
     * union is refused and sends the caller here.
     * </p>
     *
     * @param params dataSetName of the union, name of the child, and its type and query.
     * @param schema the schema root.
     * @return what was added, and to what
     */
    private Object doAddUnionItem(Map<String, String> params, EObject schema)
    {
        String unionName = required(params, "dataSetName"); //$NON-NLS-1$
        String name = required(params, "name"); //$NON-NLS-1$
        String queryText = JsonUtils.extractStringArgument(params, "queryText"); //$NON-NLS-1$
        String dataSetType = orDefault(JsonUtils.extractStringArgument(params, "dataSetType"), //$NON-NLS-1$
            "Query"); //$NON-NLS-1$
        EList<EObject> items = unionItemsOf(schema, unionName);
        for (EObject existing : items)
        {
            if (name.equalsIgnoreCase(String.valueOf(invokeGetter(existing, "getName")))) //$NON-NLS-1$
            {
                throw alreadyExistsTag(name, "unionItem"); //$NON-NLS-1$
            }
        }
        mustNotLookLikeAPath(name, "union item"); //$NON-NLS-1$
        String factoryMethod = "createDataCompositionSchemaDataSet" + dataSetType; //$NON-NLS-1$
        Object child = BmDcsHelper.createElement(factoryMethod);
        if (child == null)
        {
            throw new RuntimeException("DcsFactory." + factoryMethod + " not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        mustSet(child, "name", name); //$NON-NLS-1$
        if (queryText != null && !queryText.isEmpty())
        {
            mustSet(child, "query", queryText); //$NON-NLS-1$
        }
        else if ("Query".equalsIgnoreCase(dataSetType)) //$NON-NLS-1$
        {
            // set_dataset_query reaches only the datasets of the schema, so a child left without a
            // query here has no way of ever getting one.
            throw new RuntimeException("a Query dataset inside a union cannot be given its query " //$NON-NLS-1$
                + "afterwards - pass queryText"); //$NON-NLS-1$
        }
        // Its own argument, because objectName already names the report or data processor whose
        // schema is being edited - reusing it would write that FQN into the child.
        requireDataObjectName(params, child, dataSetType);
        String dataSourceName = ensureDefaultDataSource(schema);
        if (dataSourceName != null && !"Union".equalsIgnoreCase(dataSetType)) //$NON-NLS-1$
        {
            // A union has no data source of its own; every other kind needs one, or the schema
            // editor does not render it.
            mustSet(child, "dataSource", dataSourceName); //$NON-NLS-1$
        }
        items.add((EObject)child);
        return new BmDcsHelper.Wrote(name + " in " + unionName, asWrittenInTheFile(name), //$NON-NLS-1$
            items.size(), "items of " + unionName); //$NON-NLS-1$
    }

    /**
     * Removes a child dataset from a union.
     *
     * @param params dataSetName of the union and name of the child.
     * @param schema the schema root.
     * @return what was removed, and from what
     */
    private Object doRemoveUnionItem(Map<String, String> params, EObject schema)
    {
        String unionName = required(params, "dataSetName"); //$NON-NLS-1$
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> items = unionItemsOf(schema, unionName);
        for (EObject existing : items)
        {
            if (name.equalsIgnoreCase(String.valueOf(invokeGetter(existing, "getName")))) //$NON-NLS-1$
            {
                items.remove(existing);
                return new BmDcsHelper.Wrote(name + " from " + unionName, null, items.size(), //$NON-NLS-1$
                    "items of " + unionName); //$NON-NLS-1$
            }
        }
        throw notFoundTag(name, "unionItem"); //$NON-NLS-1$
    }

    /**
     * The child datasets of the named union.
     *
     * @param schema the schema root.
     * @param unionName the dataset that should be a union.
     * @return its children, never <code>null</code>
     */
    private EList<EObject> unionItemsOf(EObject schema, String unionName)
    {
        // A union may hold a union, so the name may be a path down through them: Outer.Inner. A
        // child of a union is not among the datasets of the schema, so without this a union
        // created inside another one could never be filled. The name is taken whole first, so a
        // dataset whose own name contains a dot still addresses itself.
        String[] steps;
        if (BmDcsHelper.findByNameInList(schema, "getDataSets", unionName) != null) //$NON-NLS-1$
        {
            steps = new String[] {unionName};
        }
        else
        {
            mustNotBeAmbiguous(schema, "getDataSets", unionName); //$NON-NLS-1$
            steps = pathSteps(unionName, "dataset"); //$NON-NLS-1$
        }
        Object dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", steps[0]); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(steps[0], "dataSet"); //$NON-NLS-1$
        }
        EList<EObject> items = itemsOfUnion(dataSet, steps[0]);
        for (int i = 1; i < steps.length; i++)
        {
            Object child = null;
            for (EObject candidate : items)
            {
                if (steps[i].equalsIgnoreCase(String.valueOf(invokeGetter(candidate, "getName")))) //$NON-NLS-1$
                {
                    child = candidate;
                    break;
                }
            }
            if (child == null)
            {
                throw notFoundTag(steps[i], "unionItem"); //$NON-NLS-1$
            }
            items = itemsOfUnion(child, steps[i]);
        }
        return items;
    }

    /**
     * The datasets the given one holds, or a refusal naming it.
     *
     * @param dataSet the dataset that should be a union.
     * @param name what it was called in the request.
     * @return its children
     */
    private EList<EObject> itemsOfUnion(Object dataSet, String name)
    {
        EList<EObject> items = BmDcsHelper.getEObjectList(dataSet, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            // Only a union holds datasets. Saying which one was asked for beats a message about a
            // method that is missing, which reads as a defect rather than as the wrong target.
            throw new RuntimeException("'" + name + "' is not a Union dataset - only a Union " //$NON-NLS-1$ //$NON-NLS-2$
                + "holds other datasets. Create it with add_dataset dataSetType=Union."); //$NON-NLS-1$
        }
        return items;
    }

    /**
     * Removes a dataset and the calculated and total fields that read it.
     * <p>
     * The claim does not name text the file must still contain. A presence claim on a deletion
     * makes a successful removal look like a lost write: the file shrinks, and the check that
     * expects it to grow retries a dataset that is already gone.
     * </p>
     *
     * @param params the dataset name, and {@code reportAffectedSettings} (default true) to list
     *            the settings that still reference the dataset's fields
     * @param schema the schema root
     * @return what was removed, and how many datasets remain
     */
    private Object doRemoveDataSet(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> dataSets = BmDcsHelper.getEObjectList(schema, "getDataSets"); //$NON-NLS-1$
        if (dataSets == null)
        {
            throw new RuntimeException("Schema.getDataSets() not available"); //$NON-NLS-1$
        }
        EObject existing = BmDcsHelper.findByNameInList(schema, "getDataSets", name); //$NON-NLS-1$
        if (existing == null)
        {
            // Idempotent: missing dataset is recorded in tags, success returns.
            // The helper Result.tags surfaces notFound via the catch block; we
            // signal the case by throwing and the helper unwraps verdict.
            throw notFoundTag(name, "dataSet"); //$NON-NLS-1$
        }
        List<String> paths = new ArrayList<>();
        addDataSetFieldPaths(existing, paths);
        addCascadedFieldPaths(schema, name, paths);
        // The dataset's own name: a selection of the dataset as a field and a dataset link joined
        // on the dataset are references to it, not only its fields are.
        addFieldPath(null, name, paths);
        recordAffectedSettings(params, schema, paths, Collections.<String>emptyList(),
            Collections.singletonList(name));
        dataSets.remove(existing);
        // Cascade: a field whose expression's first path segment is this dataset.
        int removedCalc = removeFieldsReferencing(schema, "getCalculatedFields", name); //$NON-NLS-1$
        int removedTotal = removeFieldsReferencing(schema, "getTotalFields", name); //$NON-NLS-1$
        String message = name + " (cascade: removed " + removedCalc //$NON-NLS-1$
            + " calculated, " + removedTotal + " total)"; //$NON-NLS-1$ //$NON-NLS-2$
        return new BmDcsHelper.Wrote(message, null, dataSets.size(), "dataSets"); //$NON-NLS-1$
    }

    /**
     * Whether an expression reads a field of the named dataset.
     * <p>
     * A reference is a dotted path, and the dataset is its first segment. Looking for the
     * substring {@code name + "."} also matches a longer name that merely ends in that dataset's
     * name, and it distinguishes case, which no other name lookup here does.
     * </p>
     *
     * @param expression the calculated or total expression, may be empty
     * @param dataSetName the dataset just removed
     * @return <code>true</code> when the expression reads a field of that dataset
     */
    private static boolean expressionReadsDataSet(String expression, String dataSetName)
    {
        if (expression == null || dataSetName == null || dataSetName.isEmpty())
        {
            return false;
        }
        int length = expression.length();
        int i = 0;
        while (i < length)
        {
            if (!isWordChar(expression.charAt(i)))
            {
                i++;
                continue;
            }
            int start = i;
            while (i < length && isWordChar(expression.charAt(i)))
            {
                i++;
            }
            int identLength = i - start;
            if (identLength == dataSetName.length() && i < length && expression.charAt(i) == '.'
                && expression.regionMatches(true, start, dataSetName, 0, identLength))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Drops calculated or total fields whose expression reads the named dataset.
     *
     * @param schema the schema root
     * @param getter {@code getCalculatedFields} or {@code getTotalFields}
     * @param dataSetName the dataset just removed
     * @return how many fields were removed
     */
    private int removeFieldsReferencing(EObject schema, String getter, String dataSetName)
    {
        EList<EObject> list = BmDcsHelper.getEObjectList(schema, getter);
        if (list == null)
        {
            return 0;
        }
        int removed = 0;
        Iterator<EObject> it = list.iterator();
        while (it.hasNext())
        {
            EObject field = it.next();
            try
            {
                java.lang.reflect.Method getExpr = field.getClass().getMethod("getExpression"); //$NON-NLS-1$
                Object expr = getExpr.invoke(field);
                if (expr != null && expressionReadsDataSet(expr.toString(), dataSetName))
                {
                    it.remove();
                    removed++;
                }
            }
            catch (Exception ignored)
            {
                // type does not have getExpression - skip
            }
        }
        return removed;
    }

    /**
     * Records the settings that still reference what this removal is about to delete.
     * <p>
     * {@code reportAffectedSettings} defaults to true. False leaves the report unbuilt, so the
     * answer carries neither {@code affectedSettings} nor {@code affectedCount}. The walk reads
     * the variants that already exist and does not create one.
     * </p>
     *
     * @param params the call
     * @param schema the schema, before the element is removed
     * @param fieldPaths data paths of the element, possibly empty for a parameter
     * @param parameterNames parameter names, possibly empty for a field
     */
    private void recordAffectedSettings(Map<String, String> params, EObject schema,
        List<String> fieldPaths, List<String> parameterNames, List<String> dataSetNames)
    {
        if (!JsonUtils.extractBooleanArgument(params, "reportAffectedSettings", true)) //$NON-NLS-1$
        {
            return;
        }
        REMOVAL_IMPACT.set(DcsSettingsImpact.collect(schema, fieldPaths, parameterNames,
            dataSetNames));
    }

    /**
     * Adds a field path and its dataset-qualified form.
     * <p>
     * Settings store {@code Sales.Amount} for a field whose data path is {@code Amount}, and
     * {@code Sales.Customer.TaxId} for {@code Customer.TaxId}. Both spellings have to be
     * identifiers, or that setting is reported as untouched.
     * </p>
     *
     * @param dataSetName the dataset the field belongs to, or <code>null</code> when the path is
     *            already a schema path
     * @param path the data path or field name
     * @param paths the identifiers being built; a spelling that differs only in case is skipped
     */
    private static void addFieldPath(String dataSetName, String path, List<String> paths)
    {
        if (path == null || path.isEmpty())
        {
            return;
        }
        addUniquePath(paths, path);
        if (dataSetName != null && !dataSetName.isEmpty())
        {
            addUniquePath(paths, dataSetName + "." + path); //$NON-NLS-1$
        }
    }

    /**
     * Appends a path unless the list already holds it, ignoring case.
     *
     * @param paths the identifiers being built
     * @param path the path to add
     */
    private static void addUniquePath(List<String> paths, String path)
    {
        for (String existing : paths)
        {
            if (existing.equalsIgnoreCase(path))
            {
                return;
            }
        }
        paths.add(path);
    }

    /**
     * Reads the data path and the field name off one dataset, calculated or total field.
     *
     * @param dataSetName the dataset, used to qualify the path, or <code>null</code> for a
     *            calculated or total field
     * @param field the field object
     * @param paths the identifiers being built
     */
    private void addFieldPaths(String dataSetName, EObject field, List<String> paths)
    {
        addFieldPath(dataSetName, textOfGetter(invokeGetter(field, "getDataPath")), paths); //$NON-NLS-1$
        addFieldPath(dataSetName, textOfGetter(invokeGetter(field, "getField")), paths); //$NON-NLS-1$
    }

    /**
     * Adds the data path of every field the dataset holds.
     *
     * @param dataSet the dataset about to be removed
     * @param paths the identifiers being built
     */
    private void addDataSetFieldPaths(EObject dataSet, List<String> paths)
    {
        String dataSetName = textOfGetter(invokeGetter(dataSet, "getName")); //$NON-NLS-1$
        EList<EObject> fields = BmDcsHelper.getEObjectList(dataSet, "getFields"); //$NON-NLS-1$
        if (fields == null)
        {
            return;
        }
        for (EObject field : fields)
        {
            addFieldPaths(dataSetName, field, paths);
        }
    }

    /**
     * Adds the data paths of calculated and total fields the dataset removal will cascade.
     * <p>
     * Those fields leave with the dataset, so a setting that names them is affected by this
     * removal even though the field is not one of the dataset's own.
     * </p>
     *
     * @param schema the schema root
     * @param dataSetName the dataset about to be removed
     * @param paths the identifiers being built
     */
    private void addCascadedFieldPaths(EObject schema, String dataSetName, List<String> paths)
    {
        addCascadedFrom(schema, "getCalculatedFields", dataSetName, paths); //$NON-NLS-1$
        addCascadedFrom(schema, "getTotalFields", dataSetName, paths); //$NON-NLS-1$
    }

    /**
     * Adds data paths from one calculated or total collection whose expressions read the dataset.
     *
     * @param schema the schema root
     * @param getter {@code getCalculatedFields} or {@code getTotalFields}
     * @param dataSetName the dataset about to be removed
     * @param paths the identifiers being built
     */
    private void addCascadedFrom(EObject schema, String getter, String dataSetName,
        List<String> paths)
    {
        EList<EObject> list = BmDcsHelper.getEObjectList(schema, getter);
        if (list == null)
        {
            return;
        }
        for (EObject field : list)
        {
            Object expression = invokeGetter(field, "getExpression"); //$NON-NLS-1$
            if (expression != null && expressionReadsDataSet(expression.toString(), dataSetName))
            {
                addFieldPaths(null, field, paths);
            }
        }
    }

    /**
     * Adds an expression when it is itself a field path.
     * <p>
     * Settings name a calculated or total field by its data path, not by its formula. A formula
     * that is a path, such as {@code Sales.Amount}, is also a reference. One with an operator,
     * such as {@code Amount * 2}, is not: matching it would report every setting that names
     * {@code Amount}.
     * </p>
     *
     * @param expression the calculated or total expression
     * @param paths the identifiers being built
     */
    private static void addExpressionPath(String expression, List<String> paths)
    {
        if (expression == null)
        {
            return;
        }
        String trimmed = expression.trim();
        if (isFieldPath(trimmed))
        {
            addFieldPath(null, trimmed, paths);
        }
    }

    /**
     * Whether a calculated or total expression is itself a field path.
     *
     * @param expression the expression text, already trimmed
     * @return <code>true</code> when every character is a letter, a digit, an underscore or a
     *         dot, and at least one letter or digit is present
     */
    private static boolean isFieldPath(String expression)
    {
        if (expression == null || expression.isEmpty())
        {
            return false;
        }
        boolean hasLetterOrDigit = false;
        for (int i = 0; i < expression.length(); i++)
        {
            char c = expression.charAt(i);
            if (c == '.' || c == '_')
            {
                continue;
            }
            if (Character.isLetterOrDigit(c))
            {
                hasLetterOrDigit = true;
                continue;
            }
            return false;
        }
        return hasLetterOrDigit;
    }

    /**
     * The text a getter returned, or <code>null</code>.
     *
     * @param value whatever the getter returned
     * @return the text, or <code>null</code> when there was nothing
     */
    private static String textOfGetter(Object value)
    {
        return value == null ? null : value.toString();
    }

    /**
     * Finds a dataset field by the path it carries.
     *
     * @param dataSet the dataset to search, never {@code null}
     * @param dataPath the path to look for, never {@code null}
     * @return the field carrying that path, or {@code null} when the dataset has none
     */
    private EObject findFieldByDataPath(EObject dataSet, String dataPath)
    {
        EList<EObject> existing = BmDcsHelper.getEObjectList(dataSet, "getFields"); //$NON-NLS-1$
        if (existing == null)
        {
            return null;
        }
        for (EObject f : existing)
        {
            Object dp = invokeGetter(f, "getDataPath"); //$NON-NLS-1$
            if (dp != null && dataPath.equals(dp.toString()))
            {
                return f;
            }
        }
        return null;
    }

    /**
     * Adds a field to a dataset of the schema.
     * <p>
     * {@code title} becomes the field's presentation, {@code type} its value type, and a
     * {@code property} / {@code value} pair is set on the field; {@code property=type} (or
     * {@code valueType}) is read as {@code type}. A property the field does not have, or a type
     * that could not be applied, refuses the call before the field is added to the dataset.
     * </p>
     *
     * @param params name, dataSetName, and optionally title, type, property and value
     * @param schema the schema root
     * @param project the project whose configuration resolves {@code type}, or <code>null</code>
     * @return what was written, including the text the file must carry
     */
    private Object doAddField(Map<String, String> params, EObject schema, IProject project)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        EObject dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        // A dataset field is identified by its dataPath, not by a name: the class has no getName
        // at all. The lookup by name therefore matched nothing and the check never fired, so a
        // repeated call added a second field carrying the same dataPath - measured 31.08, the
        // same name stood twice in the .dcs. A dataset with two identically pathed fields is not
        // valid. The user-field path next door already compares getDataPath.
        if (findFieldByDataPath(dataSet, name) != null)
        {
            throw alreadyExistsTag(name, "field"); //$NON-NLS-1$
        }
        Object field = BmDcsHelper.createElement("createDataCompositionSchemaDataSetField"); //$NON-NLS-1$
        if (field == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionSchemaDataSetField not available"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(field, "dataPath", name); //$NON-NLS-1$
        BmDcsHelper.setProperty(field, "field", name); //$NON-NLS-1$
        applyFieldArguments(field, params, qualifiersOf(params), project);
        EList<EObject> fields = BmDcsHelper.getEObjectList(dataSet, "getFields"); //$NON-NLS-1$
        if (fields == null)
        {
            throw new RuntimeException("DataSet.getFields() not available"); //$NON-NLS-1$
        }
        fields.add((EObject) field);
        // The dataPath is what the serialization carries for THIS field, and it is compared with
        // its delimiters so a longer name that contains it does not answer for it.
        return new BmDcsHelper.Wrote(dataSetName + "." + name, ">" + name + "<", fields.size(), //$NON-NLS-1$ //$NON-NLS-2$
            "dataSet:" + dataSetName); //$NON-NLS-1$
    }

    /**
     * Adds a schema parameter.
     * <p>
     * The result names the parameter and the text the exported file has to contain.
     * </p>
     *
     * @param params name, and optionally type and the other parameter fields
     * @param schema the schema root
     * @param project the project whose configuration resolves {@code type}, or <code>null</code>
     * @return what was written, including the text the file must carry
     */
    private Object doAddParameter(Map<String, String> params, EObject schema, IProject project)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        if (BmDcsHelper.findByNameInList(schema, "getParameters", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "parameter"); //$NON-NLS-1$
        }
        Object parameter = BmDcsHelper.createElement("createDataCompositionSchemaParameter"); //$NON-NLS-1$
        if (parameter == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionSchemaParameter not available"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(parameter, "name", name); //$NON-NLS-1$
        applyParameterFields(parameter, params, qualifiersOf(params), parameterFieldsOf(params), project);
        EList<EObject> parameters = BmDcsHelper.getEObjectList(schema, "getParameters"); //$NON-NLS-1$
        if (parameters == null)
        {
            throw new RuntimeException("Schema.getParameters() not available"); //$NON-NLS-1$
        }
        parameters.add((EObject) parameter);
        return new BmDcsHelper.Wrote(name, asWrittenInTheFile(name), parameters.size(),
            "parameters"); //$NON-NLS-1$
    }

    private Object doSetParameter(Map<String, String> params, EObject schema, IProject project)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EObject parameter = BmDcsHelper.findByNameInList(schema, "getParameters", name); //$NON-NLS-1$
        if (parameter == null)
        {
            throw notFoundTag(name, "parameter"); //$NON-NLS-1$
        }
        // Name change is intentionally ignored (matching conventional behavior).
        applyParameterFields(parameter, params, qualifiersOf(params), parameterFieldsOf(params), project);
        return name + " updated"; //$NON-NLS-1$
    }

    /**
     * Applies the optional arguments of {@code add_parameter} and {@code set_parameter} to a
     * schema parameter.
     * <p>
     * The value {@code use} is resolved first and the value type next: a value, a type or a
     * qualifier that cannot be applied refuses the call before any other field of the parameter
     * is touched. {@code length}, {@code precision} and the other qualifiers belong to the value
     * type; the parameter has no such fields of its own. A field the parameter does not accept
     * refuses the call.
     * </p>
     *
     * @param parameter the parameter to write into
     * @param params the call's arguments
     * @param qualifiers the value-type qualifiers the call names
     * @param fields the other optional fields the call names
     * @param project the project whose configuration resolves {@code type}, or <code>null</code>
     * @throws RuntimeException when {@code use}, the type, a qualifier or a field could not be
     *             applied
     */
    private void applyParameterFields(Object parameter, Map<String, String> params,
        BmDefinedTypeHelper.QualifierOptions qualifiers, ParameterFields fields, IProject project)
    {
        Object use = fields.use == null ? null : parameterUse(parameter, fields.use);
        applyParameterType(parameter, JsonUtils.extractStringArgument(params, "type"), //$NON-NLS-1$
            qualifiers, project);
        // title is a Presentation object (not a String) - build via the core factory.
        setPresentationProperty(parameter, "title", JsonUtils.extractStringArgument(params, "title")); //$NON-NLS-1$ //$NON-NLS-2$
        setParameterField(parameter, "expression", fields.expression); //$NON-NLS-1$
        setParameterField(parameter, "use", use); //$NON-NLS-1$
        setParameterField(parameter, "valueListAllowed", fields.valueListAllowed); //$NON-NLS-1$
        setParameterField(parameter, "denyIncompleteValues", fields.denyIncompleteValues); //$NON-NLS-1$
    }

    /**
     * The optional scalar fields of a schema parameter a call names; each is <code>null</code>
     * when the call does not name it.
     */
    static final class ParameterFields
    {
        /** The expression that computes the parameter value. */
        String expression;

        /** The value of {@code use} as the caller wrote it. */
        String use;

        /** Whether the parameter accepts a list of values. */
        Boolean valueListAllowed;

        /** Whether the parameter refuses incomplete values. */
        Boolean denyIncompleteValues;
    }

    /**
     * Reads the optional scalar fields of a schema parameter a call names.
     *
     * @param params the call's arguments
     * @return the fields, each <code>null</code> when the call does not name it
     */
    static ParameterFields parameterFieldsOf(Map<String, String> params)
    {
        ParameterFields fields = new ParameterFields();
        fields.expression = JsonUtils.extractStringArgument(params, "expression"); //$NON-NLS-1$
        fields.use = JsonUtils.extractStringArgument(params, "use"); //$NON-NLS-1$
        fields.valueListAllowed = JsonUtils.extractBooleanArgumentNullable(params, "valueListAllowed"); //$NON-NLS-1$
        fields.denyIncompleteValues = JsonUtils.extractBooleanArgumentNullable(params, //$NON-NLS-1$
            "denyIncompleteValues"); //$NON-NLS-1$
        return fields;
    }

    /**
     * The literal of the parameter's {@code use} enumeration a caller's value names.
     * <p>
     * {@code true} and {@code Always} (Russian {@code Всегда}) name Always; {@code false} and
     * {@code Auto} ({@code Авто}) name Auto, without regard to case. The literal is taken from the
     * enumeration of the model feature, not built from a string.
     * </p>
     *
     * @param parameter the schema parameter
     * @param value the value the caller passed
     * @return the enumeration literal to set
     * @throws RuntimeException when the value names neither, or the model has no such literal
     */
    static Object parameterUse(Object parameter, String value)
    {
        String wanted;
        String text = value.trim();
        if ("true".equalsIgnoreCase(text) || "Always".equalsIgnoreCase(text) //$NON-NLS-1$ //$NON-NLS-2$
            || "Всегда".equalsIgnoreCase(text)) //$NON-NLS-1$
        {
            wanted = "Always"; //$NON-NLS-1$
        }
        else if ("false".equalsIgnoreCase(text) || "Auto".equalsIgnoreCase(text) //$NON-NLS-1$ //$NON-NLS-2$
            || "Авто".equalsIgnoreCase(text)) //$NON-NLS-1$
        {
            wanted = "Auto"; //$NON-NLS-1$
        }
        else
        {
            throw new RuntimeException("use of a schema parameter is Auto or Always (true = Always, " //$NON-NLS-1$
                + "false = Auto); got '" + value + "'. Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        org.eclipse.emf.ecore.EStructuralFeature feature = parameter instanceof EObject
            ? ((EObject)parameter).eClass().getEStructuralFeature("use") : null; //$NON-NLS-1$
        if (feature != null && feature.getEType() instanceof org.eclipse.emf.ecore.EEnum)
        {
            for (org.eclipse.emf.ecore.EEnumLiteral literal
                : ((org.eclipse.emf.ecore.EEnum)feature.getEType()).getELiterals())
            {
                if (wanted.equalsIgnoreCase(literal.getName()) || wanted.equalsIgnoreCase(literal.getLiteral()))
                {
                    return literal.getInstance();
                }
            }
        }
        throw new RuntimeException("use of a schema parameter was not written: the model has no value " //$NON-NLS-1$
            + wanted + ". Nothing was written."); //$NON-NLS-1$
    }

    /**
     * Writes one optional field of a schema parameter.
     *
     * @param parameter the schema parameter
     * @param property the model property
     * @param value the value, or <code>null</code> to leave the field as it is
     * @throws RuntimeException naming the field when the parameter does not accept the value
     */
    private static void setParameterField(Object parameter, String property, Object value)
    {
        if (value == null)
        {
            return;
        }
        String error = BmDcsHelper.setProperty(parameter, property, value);
        if (error != null)
        {
            throw new RuntimeException("Parameter field '" + property + "' was not written: " + error //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was written."); //$NON-NLS-1$
        }
    }

    /**
     * Reads the value-type qualifiers a call names.
     *
     * @param params the call's arguments
     * @return the qualifiers, each <code>null</code> when the call does not name it
     */
    private static BmDefinedTypeHelper.QualifierOptions qualifiersOf(Map<String, String> params)
    {
        BmDefinedTypeHelper.QualifierOptions q = new BmDefinedTypeHelper.QualifierOptions();
        q.length = JsonUtils.extractIntegerArgument(params, "length"); //$NON-NLS-1$
        q.precision = JsonUtils.extractIntegerArgument(params, "precision"); //$NON-NLS-1$
        q.fractionDigits = JsonUtils.extractIntegerArgument(params, "fractionDigits"); //$NON-NLS-1$
        if (params != null && params.containsKey("nonNegative")) //$NON-NLS-1$
        {
            q.nonNegative = JsonUtils.extractBooleanArgument(params, "nonNegative", false); //$NON-NLS-1$
        }
        q.dateFractions = JsonUtils.extractStringArgument(params, "dateFractions"); //$NON-NLS-1$
        q.allowedLength = JsonUtils.extractStringArgument(params, "allowedLength"); //$NON-NLS-1$
        return q;
    }

    /**
     * Applies the optional arguments of {@code add_field} to a field not yet added to its dataset.
     *
     * @param field the new dataset field
     * @param params the call's arguments
     * @param qualifiers the value-type qualifiers the call names
     * @param project the project whose configuration resolves a type, or <code>null</code>
     * @throws RuntimeException naming the argument when a property is unknown to the field or a
     *             type could not be applied
     */
    private void applyFieldArguments(Object field, Map<String, String> params,
        BmDefinedTypeHelper.QualifierOptions qualifiers, IProject project)
    {
        String title = JsonUtils.extractStringArgument(params, "title"); //$NON-NLS-1$
        if (title != null && !title.isEmpty())
        {
            setPresentationProperty(field, "title", title); //$NON-NLS-1$
        }
        String type = JsonUtils.extractStringArgument(params, "type"); //$NON-NLS-1$
        String property = JsonUtils.extractStringArgument(params, "property"); //$NON-NLS-1$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        if (property != null && !property.isEmpty()
            && ("type".equalsIgnoreCase(property) || "valueType".equalsIgnoreCase(property))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (type == null || type.isEmpty())
            {
                type = value;
            }
            property = null;
        }
        applyParameterType(field, type, qualifiers, project);
        if (type != null && !type.isEmpty())
        {
            if (!hasValueTypes(field))
            {
                throw new RuntimeException("Type '" + type + "' could not be applied to the field" //$NON-NLS-1$ //$NON-NLS-2$
                    + (project == null ? " without a project" : "") //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Nothing was written."); //$NON-NLS-1$
            }
        }
        if (property != null && !property.isEmpty())
        {
            String failed = BmDcsHelper.setProperty(field, property, value);
            if (failed != null)
            {
                throw new RuntimeException("Property '" + property + "' was not applied to the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "field: " + failed + ". Nothing was written."); //$NON-NLS-1$
            }
        }
    }

    /**
     * Whether an object's value type names at least one type.
     *
     * @param typed the object carrying {@code getValueType()}
     * @return <code>true</code> when the value type is set and lists a type
     */
    private boolean hasValueTypes(Object typed)
    {
        Object valueType = invokeGetter(typed, "getValueType"); //$NON-NLS-1$
        if (valueType == null)
        {
            return false;
        }
        Object types = invokeGetter(valueType, "getTypes"); //$NON-NLS-1$
        return types instanceof java.util.Collection && !((java.util.Collection<?>) types).isEmpty();
    }

    /**
     * Sets the {@code valueType} (a TypeDescription) of a schema parameter or a dataset field from
     * a type FQN (Date / Number / String / Boolean / CatalogRef.X / ...) and its qualifiers,
     * reusing the object-attribute typing machinery ({@code setTypesOnDescription}).
     * <p>
     * Does nothing when neither a type nor a qualifier is named. Without a project, primitive
     * types are still applied; a reference type needs the project's configuration.
     * </p>
     *
     * @param typed the parameter or field carrying {@code getValueType()}
     * @param type the requested type or comma-separated composition, or <code>null</code>
     * @param qualifiers the qualifiers the call names
     * @param project the project whose configuration resolves {@code type}, or <code>null</code>
     * @throws RuntimeException naming the type when it was not resolved or not applied, and
     *             naming the qualifier when it applies to none of the requested types or comes
     *             without a type
     */
    private void applyParameterType(Object typed, String type,
        BmDefinedTypeHelper.QualifierOptions qualifiers, IProject project)
    {
        if (type == null || type.isEmpty())
        {
            if (qualifiers.anyRequested())
            {
                throw new RuntimeException("Qualifiers describe the value type and apply only " //$NON-NLS-1$
                    + "together with 'type'. Nothing was written."); //$NON-NLS-1$
            }
            return;
        }
        List<String> ignored = qualifiers.ignoredFor(type);
        if (!ignored.isEmpty())
        {
            throw new RuntimeException("Qualifiers do not apply to type '" + type + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join("; ", ignored) + ". Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Configuration config = null;
        if (project != null)
        {
            IConfigurationProvider cp = Activator.getDefault().getConfigurationProvider();
            config = cp != null ? cp.getConfiguration(project) : null;
            if (config == null)
            {
                throw new RuntimeException("Type '" + type + "' was not applied: the configuration " //$NON-NLS-1$ //$NON-NLS-2$
                    + "of project " + project.getName() + " is not available. Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        Object typeDesc = invokeGetter(typed, "getValueType"); //$NON-NLS-1$
        if (typeDesc == null)
        {
            typeDesc = BmDcsHelper.createMcoreTypeDescription();
            if (typeDesc == null)
            {
                throw new RuntimeException("Type '" + type + "' was not applied: TypeDescription " //$NON-NLS-1$ //$NON-NLS-2$
                    + "factory is not available. Nothing was written."); //$NON-NLS-1$
            }
            BmDcsHelper.setProperty(typed, "valueType", typeDesc); //$NON-NLS-1$
        }
        BmDefinedTypeHelper.TypesResult tr = BmDefinedTypeHelper.setTypesOnDescription(typeDesc,
            project, config, java.util.Collections.singletonList(type), qualifiers,
            typed instanceof EObject ? (EObject) typed : null);
        if (tr == null || tr.error != null)
        {
            throw new RuntimeException("Type '" + type + "' was not applied: " //$NON-NLS-1$ //$NON-NLS-2$
                + (tr == null ? "no result" : tr.error) + ". Nothing was written."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * 1.43.x DCS catch-up: sets a {@code DataCompositionField}-typed property
     * (filter/order/selection/grouping {@code field}). DCS field properties are
     * DataCompositionField value-carriers, not Strings - a String silently fails
     * to persist. Built via the core factory; falls back to a String set when the
     * core factory is unavailable on the runtime.
     */
    private void setFieldProperty(Object target, String property, String fieldPath)
    {
        Object dcField = BmDcsHelper.createDataCompositionField(fieldPath);
        String err = BmDcsHelper.setProperty(target, property, dcField != null ? dcField : fieldPath);
        if (err != null)
        {
            Activator.logWarning("dcs_workshop setField " + property + ": " + err); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * 1.43.x DCS catch-up: extracts the dotted field path from a value stored as a
     * {@code DataCompositionField} (via its {@code getValue()}), falling back to
     * {@code toString()} for legacy String storage. Needed because fields are now
     * stored as DataCompositionField objects - matching a removal request against
     * {@code getField().toString()} would no longer equal the raw path string.
     */
    private String fieldPathOf(Object fieldObj)
    {
        if (fieldObj == null)
        {
            return null;
        }
        Object v = invokeGetter(fieldObj, "getValue"); //$NON-NLS-1$
        return v != null ? v.toString() : fieldObj.toString();
    }

    /**
     * 1.43.x DCS catch-up: sets a {@code Presentation}-typed property
     * ({@code title}/{@code presentation}) via the core factory. No-op for null/empty.
     */
    private void setPresentationProperty(Object target, String property, String text)
    {
        if (text == null || text.isEmpty())
        {
            return;
        }
        Object p = BmDcsHelper.createPresentation(text);
        String err = BmDcsHelper.setProperty(target, property, p != null ? p : text);
        if (err != null)
        {
            Activator.logWarning("dcs_workshop setPresentation " + property + ": " + err); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Removes a schema parameter.
     * <p>
     * When {@code reportAffectedSettings} is omitted or true, the answer lists filters and data
     * parameters that still name it. The settings themselves are left as they are.
     * </p>
     *
     * @param params the parameter name, and {@code reportAffectedSettings} (default true)
     * @param schema the schema root
     * @return the name that was removed
     */
    private Object doRemoveParameter(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> parameters = BmDcsHelper.getEObjectList(schema, "getParameters"); //$NON-NLS-1$
        if (parameters == null)
        {
            throw new RuntimeException("Schema.getParameters() not available"); //$NON-NLS-1$
        }
        EObject existing = BmDcsHelper.findByNameInList(schema, "getParameters", name); //$NON-NLS-1$
        if (existing == null)
        {
            throw notFoundTag(name, "parameter"); //$NON-NLS-1$
        }
        recordAffectedSettings(params, schema, Collections.<String>emptyList(),
            Collections.singletonList(name), Collections.<String>emptyList());
        parameters.remove(existing);
        return name;
    }

    private Object doMoveParameter(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String direction = JsonUtils.extractStringArgument(params, "direction"); //$NON-NLS-1$
        Integer newIndex = extractInteger(params, "newIndex"); //$NON-NLS-1$
        EList<EObject> parameters = BmDcsHelper.getEObjectList(schema, "getParameters"); //$NON-NLS-1$
        if (parameters == null)
        {
            throw new RuntimeException("Schema.getParameters() not available"); //$NON-NLS-1$
        }
        int oldIdx = -1;
        for (int i = 0; i < parameters.size(); i++)
        {
            EObject p = parameters.get(i);
            try
            {
                Object n = p.getClass().getMethod("getName").invoke(p); //$NON-NLS-1$
                if (n != null && name.equalsIgnoreCase(n.toString()))
                {
                    oldIdx = i;
                    break;
                }
            }
            catch (Exception ignored)
            {
                // skip
            }
        }
        if (oldIdx == -1)
        {
            throw notFoundTag(name, "parameter"); //$NON-NLS-1$
        }
        int targetIdx;
        if (newIndex != null)
        {
            targetIdx = newIndex.intValue();
        }
        else if ("Up".equalsIgnoreCase(direction)) //$NON-NLS-1$
        {
            targetIdx = Math.max(0, oldIdx - 1);
        }
        else if ("Down".equalsIgnoreCase(direction)) //$NON-NLS-1$
        {
            targetIdx = Math.min(parameters.size() - 1, oldIdx + 1);
        }
        else
        {
            throw new RuntimeException("Provide direction=Up|Down or newIndex=<int>"); //$NON-NLS-1$
        }
        if (targetIdx < 0 || targetIdx >= parameters.size())
        {
            throw new RuntimeException("newIndex out of range: " + targetIdx); //$NON-NLS-1$
        }
        if (targetIdx != oldIdx)
        {
            parameters.move(targetIdx, oldIdx);
        }
        return name + " moved from " + oldIdx + " to " + targetIdx; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Adds a calculated field.
     * <p>
     * The result names the field and the text the exported file has to contain.
     * </p>
     *
     * @param params name, expression and optionally title
     * @param schema the schema root
     * @return what was written, including the text the file must carry
     */
    private Object doAddCalculatedField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String expression = required(params, "expression"); //$NON-NLS-1$
        if (BmDcsHelper.findByNameInList(schema, "getCalculatedFields", name) != null) //$NON-NLS-1$
        {
            throw alreadyExistsTag(name, "calculatedField"); //$NON-NLS-1$
        }
        Object field = BmDcsHelper.createElement("createDataCompositionSchemaCalculatedField"); //$NON-NLS-1$
        if (field == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionSchemaCalculatedField not available"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(field, "dataPath", name); //$NON-NLS-1$
        BmDcsHelper.setProperty(field, "expression", expression); //$NON-NLS-1$
        setPresentationProperty(field, "title", JsonUtils.extractStringArgument(params, "title")); //$NON-NLS-1$ //$NON-NLS-2$
        EList<EObject> calc = BmDcsHelper.getEObjectList(schema, "getCalculatedFields"); //$NON-NLS-1$
        if (calc == null)
        {
            throw new RuntimeException("Schema.getCalculatedFields() not available"); //$NON-NLS-1$
        }
        calc.add((EObject) field);
        return new BmDcsHelper.Wrote(name, asWrittenInTheFile(name), calc.size(),
            "calculatedFields"); //$NON-NLS-1$
    }

    private Object doAddTotal(Map<String, String> params, EObject schema)
    {
        String rawExpression = required(params, "expression"); //$NON-NLS-1$
        String aggregateFunction = JsonUtils.extractStringArgument(params, "aggregateFunction"); //$NON-NLS-1$
        Object field = BmDcsHelper.createElement("createDataCompositionSchemaTotalField"); //$NON-NLS-1$
        if (field == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionSchemaTotalField not available"); //$NON-NLS-1$
        }
        String expression = totalExpressionOf(rawExpression, aggregateFunction);
        BmDcsHelper.setProperty(field, "expression", expression); //$NON-NLS-1$
        // The path to the data the total runs over: the expression as given, not the aggregate
        // wrapped around it. Measured 12.09 on the stand: taken from `name`, which the caller never
        // passes, so the totalField in the file carried no dataPath at all. An explicit dataPath
        // overrides the default - the caller knows better when the expression is not the path.
        String dataPath = JsonUtils.extractStringArgument(params, "dataPath"); //$NON-NLS-1$
        if (dataPath == null || dataPath.isEmpty())
        {
            dataPath = rawExpression;
        }
        mustSet(field, "dataPath", dataPath); //$NON-NLS-1$
        EList<EObject> totals = BmDcsHelper.getEObjectList(schema, "getTotalFields"); //$NON-NLS-1$
        if (totals == null)
        {
            throw new RuntimeException("Schema.getTotalFields() not available"); //$NON-NLS-1$
        }
        totals.add((EObject) field);
        return "total: " + expression; //$NON-NLS-1$
    }

    /**
     * Adds a conditional-appearance item.
     * <p>
     * When a condition is present, its comparison kind has to be a literal of the comparison
     * enumeration. An unknown kind is refused before the item is added, and the refusal names the
     * literals the enumeration accepts. The model property is {@code comparisonType} even when the
     * caller spelled the argument {@code conditionType}.
     * </p>
     *
     * @param params field, conditionType, conditionValue and appearance, as the operation reads them
     * @param schema the schema root
     * @return what was added
     */
    private Object doAddAppearance(Map<String, String> params, EObject schema)
    {
        String field = JsonUtils.extractStringArgument(params, "field"); //$NON-NLS-1$
        String conditionType = JsonUtils.extractStringArgument(params, "conditionType"); //$NON-NLS-1$
        String conditionValue = JsonUtils.extractStringArgument(params, "conditionValue"); //$NON-NLS-1$
        // Appearance properties are received as a string in 1.37: "Font=Arial,12,bold;TextColor=#FF0000".
        String appearanceSpec = JsonUtils.extractStringArgument(params, "appearance"); //$NON-NLS-1$
        AppearanceItem built = newAppearanceItem(field, conditionType, conditionValue, appearanceSpec);

        Object apSettings = settingsToWorkOn(schema, params);
        if (apSettings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object container = ensureChild(apSettings, "getConditionalAppearance", //$NON-NLS-1$
            "createDataCompositionConditionalAppearance", "conditionalAppearance"); //$NON-NLS-1$ //$NON-NLS-2$
        if (container == null)
        {
            throw new RuntimeException("Could not create ConditionalAppearance container"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(container, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("ConditionalAppearance.getItems() not available"); //$NON-NLS-1$
        }
        items.add((EObject) built.item);
        return built.describe();
    }

    /**
     * One conditional-appearance item built from a call's arguments and not yet placed anywhere.
     */
    static final class AppearanceItem
    {
        /** The model item. */
        final Object item;

        /** The field the condition reads, or <code>null</code> for an item without a condition. */
        final String field;

        /** The comparison kind of the condition. */
        final String conditionType;

        /** The value the condition compares against. */
        final String conditionValue;

        /** The appearance entries the item could not carry, as {@code key=value}. */
        final List<String> skipped;

        /**
         * @param item the model item
         * @param field the condition field, or <code>null</code>
         * @param conditionType the comparison kind
         * @param conditionValue the compared value
         * @param skipped the appearance entries not applied
         */
        AppearanceItem(Object item, String field, String conditionType, String conditionValue,
            List<String> skipped)
        {
            this.item = item;
            this.field = field;
            this.conditionType = conditionType;
            this.conditionValue = conditionValue;
            this.skipped = skipped;
        }

        /**
         * @return the answer text of an added item: the condition, and the entries not applied
         */
        String describe()
        {
            String result = "appearance added" + (field != null //$NON-NLS-1$
                ? " (filter: " + field + " " + conditionType + " " + conditionValue + ")" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                : " (no condition)"); //$NON-NLS-1$
            if (!skipped.isEmpty())
            {
                result = result + " [styleRefNotSupported: " + skipped + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return result;
        }
    }

    /**
     * Builds one conditional-appearance item: the condition {@code field conditionType
     * conditionValue}, the appearance {@code Name=Value;Name=Value}, or both.
     * <p>
     * The parts are checked before anything is built: half a condition, a condition type without a
     * field, and a call with neither a condition nor an appearance are refused. An appearance passed
     * as JSON is refused by the font and color guard. The item is not placed in a container, so the
     * composition schema and a managed form share this one builder.
     * </p>
     *
     * @param fieldArgument the field the condition reads, or <code>null</code>
     * @param conditionType the comparison kind, <code>Equal</code> when omitted
     * @param conditionValue the value compared against, or <code>null</code>
     * @param appearanceSpec the appearance, or <code>null</code>
     * @return the built item
     * @throws RuntimeException naming the missing part, or the comparison literals when the kind is
     *             unknown
     */
    AppearanceItem newAppearanceItem(String fieldArgument, String conditionType, String conditionValue,
        String appearanceSpec)
    {
        String field = fieldArgument;
        if (field != null && field.trim().isEmpty())
        {
            field = null;
        }
        // The font/color guard rejects values that look like JSON objects/arrays
        // (lesson learned: agents often send {"bold": true} which corrupts MXL).
        String appearanceTrim = appearanceSpec != null ? appearanceSpec.trim() : null;
        if (appearanceTrim != null
            && (appearanceTrim.startsWith("{") || appearanceTrim.startsWith("["))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw fontColorGuard(appearanceSpec);
        }

        // The contract of the parts, enforced before anything is made: measured on the stand
        // 12.09, a call with all four parts got an item whose filter had a right side and no left,
        // because the handler never read `field`. A partial condition is refused, because half a
        // condition writes exactly that filter.
        boolean hasAppearance = appearanceTrim != null && !appearanceTrim.isEmpty();
        if (field == null && conditionValue != null)
        {
            throw new RuntimeException("conditionValue without field writes a filter with a right " //$NON-NLS-1$
                + "side and no left - name the field the condition reads."); //$NON-NLS-1$
        }
        if (field != null && conditionValue == null)
        {
            throw new RuntimeException("field without conditionValue writes a filter with a left " //$NON-NLS-1$
                + "side and no right - give the value it compares against."); //$NON-NLS-1$
        }
        if (conditionType != null && !conditionType.isEmpty() && field == null && !hasAppearance)
        {
            throw new RuntimeException("conditionType alone lands nowhere: pass field and " //$NON-NLS-1$
                + "conditionValue with it, or appearance without a condition."); //$NON-NLS-1$
        }
        if (hasAppearance && conditionType != null && !conditionType.isEmpty() && field == null)
        {
            throw new RuntimeException("appearance plus conditionType without field leaves the " //$NON-NLS-1$
                + "comparison type nowhere - name the field, or drop conditionType."); //$NON-NLS-1$
        }
        if (field == null && !hasAppearance)
        {
            throw new RuntimeException("nothing to write: pass field and conditionValue for a " //$NON-NLS-1$
                + "condition, appearance for the styling, or both."); //$NON-NLS-1$
        }
        if (hasAppearance)
        {
            refuseUnknownAppearanceKeys(appearanceTrim);
        }
        String effectiveConditionType = orDefault(conditionType, "Equal"); //$NON-NLS-1$

        Object item = BmDcsHelper.createElement("createDataCompositionConditionalAppearanceItem"); //$NON-NLS-1$
        if (item == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionConditionalAppearanceItem not available"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(item, "useInGrouping", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        BmDcsHelper.setProperty(item, "useInTable", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        BmDcsHelper.setProperty(item, "useInChart", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        if (field != null)
        {
            Object condition = invokeGetter(item, "getFilter"); //$NON-NLS-1$
            if (condition == null)
            {
                // A fresh item carries none; the setter takes the DataCompositionFilter the
                // factory makes, or the filter the caller named has nowhere to live.
                condition = BmDcsHelper.createElement("createDataCompositionFilter"); //$NON-NLS-1$
                if (condition == null)
                {
                    throw new RuntimeException("a filter could not be created for the appearance " //$NON-NLS-1$
                        + "item - the condition would have nowhere to live"); //$NON-NLS-1$
                }
                mustSet(item, "filter", condition); //$NON-NLS-1$
            }
            Object filterItem = BmDcsHelper.createElement("createDataCompositionFilterItem"); //$NON-NLS-1$
            if (filterItem == null)
            {
                throw new RuntimeException("DcsFactory.createDataCompositionFilterItem not available"); //$NON-NLS-1$
            }
            // Both sides of the comparison, or it is the filter from the measurement: right only.
            // The left side is a TYPED field, not a string: setLeft takes an mcore.Value, and a
            // string lands as an argument mismatch that reads as "could not write the filter".
            Object left = BmDcsHelper.createDataCompositionField(field);
            if (left == null)
            {
                throw new RuntimeException("the field '" + field + "' could not be built as a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "typed value - the filter would carry a right with no left"); //$NON-NLS-1$
            }
            mustSet(filterItem, "left", left); //$NON-NLS-1$
            mustSetEnum(filterItem, "comparisonType", effectiveConditionType); //$NON-NLS-1$
            Object rv = BmDcsHelper.createLiteralValue(conditionValue);
            EList<EObject> rightList = BmDcsHelper.getEObjectList(filterItem, "getRight"); //$NON-NLS-1$
            if (rv == null || rightList == null)
            {
                throw new RuntimeException("a literal for the right side could not be built - " //$NON-NLS-1$
                    + "the filter would carry a left with no right"); //$NON-NLS-1$
            }
            rightList.add((EObject) rv);
            EList<EObject> items = BmDcsHelper.getEObjectList(condition, "getItems"); //$NON-NLS-1$
            if (items == null)
            {
                throw new RuntimeException("the filter has no items collection to add to"); //$NON-NLS-1$
            }
            items.add((EObject) filterItem);
        }
        // 1.43.x batch 4b: apply the font/color/format spec to the item's
        // appearance container (DataCompositionAppearance), routing each entry
        // through the appearance-parameter list. Skipped style/system refs are
        // surfaced in the message.
        List<String> skippedAppearance = java.util.Collections.emptyList();
        if (appearanceSpec != null && !appearanceSpec.trim().isEmpty())
        {
            // A fresh item carries no appearance container; without one the spec has nowhere to go.
            Object itemAppearance = ensureChild(item, "getAppearance", //$NON-NLS-1$
                "createDataCompositionAppearance", "appearance"); //$NON-NLS-1$ //$NON-NLS-2$
            if (itemAppearance == null)
            {
                throw new RuntimeException("an appearance could not be created on the item - " //$NON-NLS-1$
                    + "the spec '" + appearanceSpec + "' would be dropped"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            skippedAppearance = applyAppearanceSpec(itemAppearance, appearanceSpec);
            if (field == null && skippedAppearance.size() == parseAppearanceSpec(appearanceSpec).size())
            {
                throw new RuntimeException("none of the appearance entries could be written " //$NON-NLS-1$
                    + skippedAppearance + " - style and system references and non-hex colors are " //$NON-NLS-1$
                    + "not written, and an item without a condition or an appearance changes " //$NON-NLS-1$
                    + "nothing. Nothing was written."); //$NON-NLS-1$
            }
        }
        return new AppearanceItem(item, field, effectiveConditionType, conditionValue, skippedAppearance);
    }

    /**
     * Refuses an appearance that names a property the item cannot carry, or carries no
     * {@code Name=Value} pair at all.
     *
     * @param appearanceSpec the appearance as the caller wrote it, not empty
     * @throws RuntimeException naming the unknown property and the ones accepted
     */
    private static void refuseUnknownAppearanceKeys(String appearanceSpec)
    {
        Map<String, String> entries = parseAppearanceSpec(appearanceSpec);
        if (entries.isEmpty())
        {
            throw new RuntimeException("appearance '" + appearanceSpec + "' carries no Name=Value " //$NON-NLS-1$ //$NON-NLS-2$
                + "pair. Nothing was written."); //$NON-NLS-1$
        }
        for (String key : entries.keySet())
        {
            if (mapAppearanceKey(key) == null)
            {
                throw new RuntimeException("unknown appearance property '" + key + "' - accepted: " //$NON-NLS-1$ //$NON-NLS-2$
                    + "TextColor, BackColor, BorderColor, Font, Format (or ЦветТекста, ЦветФона, " //$NON-NLS-1$
                    + "ЦветГраницы, Шрифт, Формат). Nothing was written."); //$NON-NLS-1$
            }
        }
    }

    /**
     * 1.43.x batch 4b: shared font/color guard - rejects an appearance value
     * that was passed as JSON ({@code {...}} / {@code [...]}) instead of the
     * expected {@code "Name=Value;Name=Value"} string. Reused by
     * {@code add_appearance} and {@code set_data_set_field_appearance}.
     */
    private MetadataGuards.BlockedGuardException fontColorGuard(String appearanceSpec)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("appearance", appearanceSpec); //$NON-NLS-1$
        data.put("hint", //$NON-NLS-1$
            "Pass appearance as 'Name=Value;Name=Value' string. " //$NON-NLS-1$
                + "For Font use 'Arial,12,bold'; for colors '#RRGGBB'."); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            "appearance must be a 'Name=Value;Name=Value' string, not JSON", //$NON-NLS-1$
            "Use 'Arial,12,bold' for Font, '#RRGGBB' for colors.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.FONT_COLOR_GUARD.wire(), data)));
    }

    /**
     * Adds a grouping to the settings structure.
     * <p>
     * {@code groupingType} has to be a literal of the group-type enumeration. An unknown value is
     * refused before the grouping is added, and the refusal carries the setter's reason.
     * {@code parentPath} matches a group name ignoring case.
     * </p>
     *
     * @param params field, and optionally name, groupingType and parentPath
     * @param schema the schema root
     * @return what was added
     */
    private Object doAddGrouping(Map<String, String> params, EObject schema)
    {
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String field = JsonUtils.extractStringArgument(params, "field"); //$NON-NLS-1$
        if (field == null || field.isEmpty())
        {
            throw new RuntimeException("field is required for add_grouping"); //$NON-NLS-1$
        }
        // DataCompositionGroupType literals are Items / Hierarchy / HierarchyOnly.
        // An unknown value is refused rather than stored as the default.
        String groupingType = orDefault(
            JsonUtils.extractStringArgument(params, "groupingType"), "Items"); //$NON-NLS-1$ //$NON-NLS-2$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object group = BmDcsHelper.createElement("createDataCompositionGroup"); //$NON-NLS-1$
        if (group == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionGroup not available"); //$NON-NLS-1$
        }
        if (name != null && !name.isEmpty())
        {
            BmDcsHelper.setProperty(group, "name", name); //$NON-NLS-1$
        }
        // SettingsGroup has groupFields - a structured collection of GroupField.
        // getGroupFields() is null on a freshly created group: create the container
        // (same pattern as add_filter / add_settings_order) so the grouping field is
        // actually written - otherwise the StructureItemGroup is serialized empty.
        Object groupFields = ensureChild(group, "getGroupFields", //$NON-NLS-1$
            "createDataCompositionGroupFields", "groupFields"); //$NON-NLS-1$ //$NON-NLS-2$
        if (groupFields != null)
        {
            Object groupField = BmDcsHelper.createElement("createDataCompositionGroupField"); //$NON-NLS-1$
            if (groupField != null)
            {
                setFieldProperty(groupField, "field", field); //$NON-NLS-1$
                mustSetEnum(groupField, "groupType", groupingType); //$NON-NLS-1$
                EList<EObject> items = BmDcsHelper.getEObjectList(groupFields, "getItems"); //$NON-NLS-1$
                if (items != null)
                {
                    items.add((EObject) groupField);
                }
            }
        }
        // Give the group an Auto order + Auto selection (like the EDT wizard) so its
        // "Сортировка" and "Выбранные поля" tabs show <Авто> instead of being empty.
        addGroupAutoOrderSelection(group);
        String parentPath = JsonUtils.extractStringArgument(params, "parentPath"); //$NON-NLS-1$
        EList<EObject> structureItems = structureToAddTo(settings, parentPath);
        structureItems.add((EObject) group);
        return "grouping by " + field + " (" + groupingType + ")" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (parentPath == null || parentPath.isEmpty() ? "" : " inside " + parentPath); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The structure a new item is added to: the root of the settings, or a group named by a path.
     * <p>
     * Every item used to go to {@code settings.getItems()}, so a second call put a second grouping
     * beside the first instead of inside it and there was no way to build a hierarchy but to move
     * the XML by hand. A step is a group's name; an unnamed group - the detail records the wizard
     * leaves nameless - is addressed by its position at its level as {@code [0]}.
     * </p>
     *
     * @param settings the settings to work in.
     * @param parentPath dot-separated group names, empty or <code>null</code> for the root.
     * @return the list to add to, never <code>null</code>
     */
    private EList<EObject> structureToAddTo(Object settings, String parentPath)
    {
        EList<EObject> level = BmDcsHelper.getEObjectList(settings, "getItems"); //$NON-NLS-1$
        if (level == null)
        {
            throw new RuntimeException("Settings.getItems() not available"); //$NON-NLS-1$
        }
        if (parentPath == null || parentPath.trim().isEmpty())
        {
            return level;
        }
        StringBuilder walked = new StringBuilder();
        // Split keeping the trailing empties: 'Объект.' would otherwise come back as one step and
        // put the grouping inside Объект, which is not what a path ending in a separator says.
        for (String rawStep : parentPath.split("\\.", -1)) //$NON-NLS-1$
        {
            String step = rawStep.trim();
            if (step.isEmpty())
            {
                throw new RuntimeException("parentPath has an empty step: '" + parentPath //$NON-NLS-1$
                    + "'. Steps are group names separated by a dot."); //$NON-NLS-1$
            }
            EObject group = groupAt(level, step, walked.toString());
            EList<EObject> inside = BmDcsHelper.getEObjectList(group, "getItems"); //$NON-NLS-1$
            if (inside == null)
            {
                throw new RuntimeException("'" + step //$NON-NLS-1$
                    + "' holds no structure of its own, so nothing can go inside it"); //$NON-NLS-1$
            }
            if (walked.length() > 0)
            {
                walked.append('.');
            }
            walked.append(step);
            level = inside;
        }
        return level;
    }

    /**
     * One step of a structure path.
     *
     * @param level the items to look in.
     * @param step a group name, matched ignoring case, or a position in brackets.
     * @param walked the path so far, for the refusal to quote.
     * @return the group that step names
     */
    private EObject groupAt(EList<EObject> level, String step, String walked)
    {
        String where = walked.isEmpty() ? "the root" : "'" + walked + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (step.startsWith("[") && step.endsWith("]")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            int index;
            try
            {
                index = Integer.parseInt(step.substring(1, step.length() - 1).trim());
            }
            catch (NumberFormatException e)
            {
                throw new RuntimeException("'" + step + "' is not a position - write it as [0]"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (index < 0 || index >= level.size())
            {
                throw new RuntimeException(where + " holds " + level.size() //$NON-NLS-1$
                    + " item(s), so " + step + " addresses nothing"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return level.get(index);
        }
        List<EObject> matches = new ArrayList<>();
        List<String> present = new ArrayList<>();
        for (int i = 0; i < level.size(); i++)
        {
            EObject candidate = level.get(i);
            Object candidateName = invokeGetter(candidate, "getName"); //$NON-NLS-1$
            String asText = candidateName == null ? "" : String.valueOf(candidateName); //$NON-NLS-1$
            present.add(asText.isEmpty() ? "[" + i + "]" : asText); //$NON-NLS-1$ //$NON-NLS-2$
            if (step.equalsIgnoreCase(asText))
            {
                matches.add(candidate);
            }
        }
        if (matches.isEmpty())
        {
            throw notFoundTag(step + " in " + where + " (available: " + present //$NON-NLS-1$ //$NON-NLS-2$
                + "; an unnamed group is addressed by its position, as [0])", //$NON-NLS-1$
                "settingsStructureItem"); //$NON-NLS-1$
        }
        if (matches.size() > 1)
        {
            throw new RuntimeException(where + " holds " + matches.size() + " groups named '" //$NON-NLS-1$ //$NON-NLS-2$
                + step + "' - address the one you mean by its position, as [0]"); //$NON-NLS-1$
        }
        return matches.get(0);
    }

    /**
     * Adds an Auto order item and an Auto selected-field to a structure group,
     * mirroring the EDT wizard so the group's "Сортировка" / "Выбранные поля" tabs
     * show {@code <Авто>} rather than being empty. Best-effort - skips silently when
     * a factory/getter is unavailable.
     */
    private void addGroupAutoOrderSelection(Object group)
    {
        Object order = ensureChild(group, "getOrder", //$NON-NLS-1$
            "createDataCompositionOrder", "order"); //$NON-NLS-1$ //$NON-NLS-2$
        if (order != null)
        {
            EList<EObject> items = BmDcsHelper.getEObjectList(order, "getItems"); //$NON-NLS-1$
            Object autoOrder = BmDcsHelper.createElement("createDataCompositionAutoOrderItem"); //$NON-NLS-1$
            if (items != null && autoOrder != null && items.isEmpty())
            {
                items.add((EObject) autoOrder);
            }
        }
        Object selection = ensureChild(group, "getSelection", //$NON-NLS-1$
            "createDataCompositionSelectedFields", "selection"); //$NON-NLS-1$ //$NON-NLS-2$
        if (selection != null)
        {
            EList<EObject> items = BmDcsHelper.getEObjectList(selection, "getItems"); //$NON-NLS-1$
            Object autoSel = BmDcsHelper.createElement("createDataCompositionAutoSelectedField"); //$NON-NLS-1$
            if (items != null && autoSel != null && items.isEmpty())
            {
                items.add((EObject) autoSel);
            }
        }
    }

    /**
     * Adds a filter item to the settings.
     * <p>
     * {@code comparisonType} has to be a literal of the comparison enumeration. An unknown kind is
     * refused before the item is added, and the refusal names the literals the enumeration accepts.
     * </p>
     *
     * @param params field, comparisonType, value and the optional presentation fields
     * @param schema the schema root
     * @return what was added
     */
    private Object doAddFilter(Map<String, String> params, EObject schema)
    {
        String field = JsonUtils.extractStringArgument(params, "field"); //$NON-NLS-1$
        if (field == null || field.isEmpty())
        {
            throw new RuntimeException("field is required for add_filter"); //$NON-NLS-1$
        }
        String comparisonType = orDefault(
            JsonUtils.extractStringArgument(params, "comparisonType"), "Equal"); //$NON-NLS-1$ //$NON-NLS-2$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        String userPresentation = JsonUtils.extractStringArgument(params,
            "userSettingPresentation"); //$NON-NLS-1$
        String viewMode = JsonUtils.extractStringArgument(params, "viewMode"); //$NON-NLS-1$

        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object filter = ensureChild(settings, "getFilter", //$NON-NLS-1$
            "createDataCompositionFilter", "filter"); //$NON-NLS-1$ //$NON-NLS-2$
        if (filter == null)
        {
            throw new RuntimeException("Could not create Filter container"); //$NON-NLS-1$
        }
        Object filterItem = BmDcsHelper.createElement("createDataCompositionFilterItem"); //$NON-NLS-1$
        if (filterItem == null)
        {
            throw new RuntimeException("DcsFactory.createDataCompositionFilterItem not available"); //$NON-NLS-1$
        }
        // 1.43.x batch 4a: left is an mcore.Value (a DataCompositionField IS one);
        // setFieldProperty builds the DataCompositionField and setProperty passes the
        // EObject through coerceValue's isInstance check. comparisonType is an enum.
        // right is an EList<Value> (no setter) - append an mcore StringValue literal.
        // The legacy leftValue/rightValue setters do not exist on FilterItem and were
        // silently no-ops.
        setFieldProperty(filterItem, "left", field); //$NON-NLS-1$
        mustSetEnum(filterItem, "comparisonType", comparisonType); //$NON-NLS-1$
        if (value != null)
        {
            Object rv = BmDcsHelper.createLiteralValue(value);
            EList<EObject> rightList = BmDcsHelper.getEObjectList(filterItem, "getRight"); //$NON-NLS-1$
            if (rv != null && rightList != null)
            {
                rightList.add((EObject) rv);
            }
        }
        if (userPresentation != null)
        {
            BmDcsHelper.setProperty(filterItem, "userSettingPresentation", userPresentation); //$NON-NLS-1$
        }
        if (viewMode != null)
        {
            BmDcsHelper.setProperty(filterItem, "viewMode", viewMode); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(filter, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Filter has no items collection"); //$NON-NLS-1$
        }
        items.add((EObject) filterItem);
        return "filter " + field + " " + comparisonType //$NON-NLS-1$ //$NON-NLS-2$
            + (value != null ? " " + value : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // -----------------------------------------------------------------------
    // 1.41: 13 deferred DCS mutation handlers (Phase 4)
    // -----------------------------------------------------------------------

    /**
     * 1.41 / 4d: adds a user-defined calculated field at Schema-level (NOT
     * DefaultSettings). User fields are calculated expressions evaluated
     * at report runtime; they live in Schema.getUserFields() if exposed,
     * with fallback to Schema.getCalculatedFields().
     */
    private Object doAddUserField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String expression = required(params, "expression"); //$NON-NLS-1$
        String title = JsonUtils.extractStringArgument(params, "title"); //$NON-NLS-1$
        // User fields live on DataCompositionSettings.getUserFields() (a
        // DataCompositionUserFields container), NOT on the schema. The element is
        // a DataCompositionUserFieldExpression carrying dataPath + detailExpression
        // (there is no name/expression property on it).
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object userFieldsContainer = ensureChild(settings, "getUserFields", //$NON-NLS-1$
            "createDataCompositionUserFields", "userFields"); //$NON-NLS-1$ //$NON-NLS-2$
        if (userFieldsContainer == null)
        {
            throw factoryMissingTag("Settings.getUserFields / createDataCompositionUserFields"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(userFieldsContainer, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("UserFields.getItems() not available"); //$NON-NLS-1$
        }
        for (EObject existing : items)
        {
            Object dp = invokeGetter(existing, "getDataPath"); //$NON-NLS-1$
            if (dp != null && name.equalsIgnoreCase(dp.toString()))
            {
                throw alreadyExistsTag(name, "userField"); //$NON-NLS-1$
            }
        }
        Object userField = BmDcsHelper.createElement("createDataCompositionUserFieldExpression"); //$NON-NLS-1$
        if (userField == null)
        {
            throw factoryMissingTag("createDataCompositionUserFieldExpression"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(userField, "dataPath", name); //$NON-NLS-1$
        BmDcsHelper.setProperty(userField, "detailExpression", expression); //$NON-NLS-1$
        setPresentationProperty(userField, "title", title); //$NON-NLS-1$
        items.add((EObject) userField);
        return "user field '" + name + "' added"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.41 / 4a: shared implementation for addSettingsTable / addSettingsChart -
     * both append a structure item of the corresponding type to
     * {@code Schema.getDefaultSettings().getStructure().getItems()}.
     * <p>
     * A structure item is created with nothing selected, and a table or a chart with an empty
     * selection outputs nothing. The item therefore takes the schema's resources into its selected
     * fields, and the answer names them - so a caller that gets an empty selection learns it from
     * the answer rather than from the file.
     * </p>
     *
     * @param params the operation arguments; {@code name} is optional
     * @param schema the schema root
     * @param kind {@code "Table"} or {@code "Chart"}
     * @return what was added, together with what was selected
     */
    private Object doAddSettingsStructureItem(Map<String, String> params, EObject schema, String kind)
    {
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object structure = invokeGetter(settings, "getItems"); //$NON-NLS-1$
        if (structure == null)
        {
            throw new RuntimeException("DefaultSettings.getItems() not available"); //$NON-NLS-1$
        }
        // The settings-factory method is createDataCompositionTable / ...Chart
        // (not createSettingsTable). Keep the older guesses as fallbacks.
        String factoryMethod = "createDataComposition" + kind; //$NON-NLS-1$
        Object item = BmDcsHelper.createElement(factoryMethod);
        if (item == null)
        {
            item = BmDcsHelper.createElement("createSettings" + kind); //$NON-NLS-1$
        }
        if (item == null)
        {
            item = BmDcsHelper.createElement("create" + kind + "StructureItem"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (item == null)
        {
            throw factoryMissingTag(factoryMethod + ", createSettings" + kind //$NON-NLS-1$
                + ", create" + kind + "StructureItem"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (name != null && !name.isEmpty())
        {
            BmDcsHelper.setProperty(item, "name", name); //$NON-NLS-1$
        }
        EList<EObject> items = resolveStructureItems(structure);
        items.add((EObject) item);
        return "settings " + kind.toLowerCase() //$NON-NLS-1$
            + (name != null ? " '" + name + "'" : "") + " added; " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + selectResourcesFor(item, schema);
    }

    /**
     * Writes the schema's resources into a structure item's selected fields.
     * <p>
     * A resource is a total field: the schema keeps the aggregate in the total's
     * {@code expression} and the path it runs over in its {@code dataPath}, which is the name a
     * selected field refers to. The field role of a data set field carries no resource flag in this
     * model and the schema holds no resource collection, so the total fields are the only carrier
     * of an aggregate.
     * </p>
     * <p>
     * A selection that already holds items is left alone. A resource named by two totals - one path,
     * two aggregates - is selected once. A schema with no resources is not an error: nothing is
     * selected and the answer says so.
     * </p>
     *
     * @param item the structure item the resources are selected in, a table or a chart
     * @param schema the schema root
     * @return what was selected, for the answer
     */
    private String selectResourcesFor(Object item, EObject schema)
    {
        List<String> resources = resourceFieldNames(schema);
        if (resources.isEmpty())
        {
            return "the schema declares no resources, so no field was selected"; //$NON-NLS-1$
        }
        Object selection = ensureChild(item, "getSelection", //$NON-NLS-1$
            "createDataCompositionSelectedFields", "selection"); //$NON-NLS-1$ //$NON-NLS-2$
        if (selection == null)
        {
            return "the item carries no selection container, so the resources of the schema " //$NON-NLS-1$
                + "were not selected"; //$NON-NLS-1$
        }
        EList<EObject> selected = BmDcsHelper.getEObjectList(selection, "getItems"); //$NON-NLS-1$
        if (selected != null && !selected.isEmpty())
        {
            return "its selected fields were already set (" + selected.size() //$NON-NLS-1$
                + "), so the resources were not written over them"; //$NON-NLS-1$
        }
        for (String resource : resources)
        {
            appendSelectedField(selection, resource, null);
        }
        return "selected fields: " + String.join(", ", resources); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The names the schema's resources are addressed by, in the order the schema declares them.
     * <p>
     * Read off the total fields' data paths. A path two totals share appears once, because a
     * selected field names a path rather than an aggregate. A total with no path carries no name to
     * select and is skipped.
     * </p>
     *
     * @param schema the schema root
     * @return the resource names, empty when the schema declares no resource
     */
    private List<String> resourceFieldNames(EObject schema)
    {
        List<String> names = new ArrayList<>();
        EList<EObject> totals = BmDcsHelper.getEObjectList(schema, "getTotalFields"); //$NON-NLS-1$
        if (totals == null)
        {
            return names;
        }
        for (EObject total : totals)
        {
            Object path = invokeGetter(total, "getDataPath"); //$NON-NLS-1$
            String name = path == null ? null : path.toString().trim();
            if (name == null || name.isEmpty())
            {
                continue;
            }
            boolean known = false;
            for (String seen : names)
            {
                if (seen.equalsIgnoreCase(name))
                {
                    known = true;
                    break;
                }
            }
            if (!known)
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * Appends one selected field to a selection container.
     * <p>
     * The one place a selected field element is built, so the explicit operation and the resource
     * selection of a new table write the same element. The field property is a
     * {@code DataCompositionField} value carrier rather than a string, which
     * {@link #setFieldProperty} builds.
     * </p>
     *
     * @param selection the {@code DataCompositionSelectedFields} the field goes into
     * @param field the data path the selected field names
     * @param title the presentation of the field, or null to leave it out
     */
    private void appendSelectedField(Object selection, String field, String title)
    {
        Object item = BmDcsHelper.createElement("createDataCompositionSelectedField"); //$NON-NLS-1$
        if (item == null)
        {
            item = BmDcsHelper.createElement("createSettingsSelectedField"); //$NON-NLS-1$
        }
        if (item == null)
        {
            throw factoryMissingTag("createDataCompositionSelectedField, createSettingsSelectedField"); //$NON-NLS-1$
        }
        setFieldProperty(item, "field", field); //$NON-NLS-1$
        setPresentationProperty(item, "title", title); //$NON-NLS-1$
        EList<EObject> items = BmDcsHelper.getEObjectList(selection, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Selection.getItems() not available"); //$NON-NLS-1$
        }
        items.add((EObject) item);
    }

    /**
     * 1.41 / 4b: appends an order item to
     * {@code Settings.getOrder().getItems()}. Also backs the {@code add_order}
     * short-name alias (see the dispatch switch above) - that op spells the
     * sort-direction param {@code direction} instead of {@code orderType};
     * both are accepted here so the two op names stay behaviourally identical.
     * An unknown direction is refused before the item is added, and the refusal names the
     * literals the enumeration accepts.
     */
    private Object doAddSettingsOrder(Map<String, String> params, EObject schema)
    {
        String field = required(params, "field"); //$NON-NLS-1$
        String orderType = orDefault(JsonUtils.extractStringArgument(params, "orderType"), //$NON-NLS-1$
            orDefault(JsonUtils.extractStringArgument(params, "direction"), "Asc")); //$NON-NLS-1$ //$NON-NLS-2$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        // The Order sub-container is null on a fresh schema - create it (like
        // add_filter does for the Filter container) instead of failing.
        Object order = ensureChild(settings, "getOrder", //$NON-NLS-1$
            "createDataCompositionOrder", "order"); //$NON-NLS-1$ //$NON-NLS-2$
        if (order == null)
        {
            throw new RuntimeException("Could not create the Order container"); //$NON-NLS-1$
        }
        Object orderItem = BmDcsHelper.createElement("createDataCompositionOrderItem"); //$NON-NLS-1$
        if (orderItem == null)
        {
            orderItem = BmDcsHelper.createElement("createSettingsOrderItem"); //$NON-NLS-1$
        }
        if (orderItem == null)
        {
            throw factoryMissingTag("createDataCompositionOrderItem, createSettingsOrderItem"); //$NON-NLS-1$
        }
        // field is a DataCompositionField value-carrier; orderType is the
        // DataCompositionSortDirection enum (Asc / Desc).
        setFieldProperty(orderItem, "field", field); //$NON-NLS-1$
        mustSetEnum(orderItem, "orderType", orderType); //$NON-NLS-1$
        EList<EObject> items = BmDcsHelper.getEObjectList(order, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Order.getItems() not available"); //$NON-NLS-1$
        }
        items.add((EObject) orderItem);
        return "order by " + field + " (" + orderType + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.41 / 4b: appends a SelectedField to
     * {@code Settings.getSelection().getItems()}.
     *
     * @param params the operation arguments; {@code field} is required, {@code title} optional
     * @param schema the schema root
     * @return what was added
     */
    private Object doAddSettingsSelectedField(Map<String, String> params, EObject schema)
    {
        String field = required(params, "field"); //$NON-NLS-1$
        String title = JsonUtils.extractStringArgument(params, "title"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        // The Selection sub-container is null on a fresh schema - create it.
        Object selection = ensureChild(settings, "getSelection", //$NON-NLS-1$
            "createDataCompositionSelectedFields", "selection"); //$NON-NLS-1$ //$NON-NLS-2$
        if (selection == null)
        {
            throw new RuntimeException("Could not create the Selection container"); //$NON-NLS-1$
        }
        appendSelectedField(selection, field, title);
        return "selected field '" + field + "' added"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.41 / 4b: removes a SelectedField from
     * {@code Settings.getSelection().getItems()} by field name.
     */
    private Object doRemoveSettingsSelectedField(Map<String, String> params, EObject schema)
    {
        String field = required(params, "field"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object selection = invokeGetter(settings, "getSelection"); //$NON-NLS-1$
        if (selection == null)
        {
            throw new RuntimeException("DefaultSettings.getSelection() not available"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(selection, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Selection.getItems() not available"); //$NON-NLS-1$
        }
        EObject toRemove = null;
        for (EObject it : items)
        {
            // Fields are stored as DataCompositionField objects, so match on the
            // extracted path (getValue), not the EObject's toString.
            String fp = fieldPathOf(invokeGetter(it, "getField")); //$NON-NLS-1$
            if (fp != null && field.equalsIgnoreCase(fp))
            {
                toRemove = it;
                break;
            }
        }
        if (toRemove == null)
        {
            throw notFoundTag(field, "selectedField"); //$NON-NLS-1$
        }
        items.remove(toRemove);
        return "selected field '" + field + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.41 / 4a: appends a SettingsVariant to
     * {@code Schema.getVariants().getItems()} (Schema-level, not Settings).
     */
    private Object doAddSettingsVariant(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String presentation = JsonUtils.extractStringArgument(params, "presentation"); //$NON-NLS-1$
        // Variants live directly on Schema.getSettingsVariants() (an
        // EList<SettingsVariant>), NOT a getVariants() container. Each variant
        // carries its own DataCompositionSettings tree.
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        if (variants == null)
        {
            throw new RuntimeException("Schema.getSettingsVariants() not available"); //$NON-NLS-1$
        }
        // Idempotency: silent duplicate variants corrupt the report (UI shows only
        // the first; the second becomes invisible junk uneditable in the editor).
        for (EObject existing : variants)
        {
            Object existingName = invokeGetter(existing, "getName"); //$NON-NLS-1$
            if (existingName != null && name.equalsIgnoreCase(existingName.toString()))
            {
                throw alreadyExistsTag(name, "settingsVariant"); //$NON-NLS-1$
            }
        }
        Object variant = BmDcsHelper.createElement("createSettingsVariant"); //$NON-NLS-1$
        if (variant == null)
        {
            throw factoryMissingTag("createSettingsVariant"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(variant, "name", name); //$NON-NLS-1$
        setPresentationProperty(variant, "presentation", presentation); //$NON-NLS-1$
        // A variant needs its own settings tree, otherwise it opens empty/invalid.
        Object variantSettings = BmDcsHelper.createElement("createDataCompositionSettings"); //$NON-NLS-1$
        if (variantSettings != null)
        {
            BmDcsHelper.setProperty(variant, "settings", variantSettings); //$NON-NLS-1$
            noteSettingsWritten(variantSettings, name);
        }
        variants.add((EObject) variant);
        return "settings variant '" + name + "' added"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A settings entry for a data parameter the schema declares.
     * <p>
     * A {@code SettingsParameterValue} rather than the plain carrier: it is the one that holds a
     * {@code userSettingID}, which is what puts the parameter in front of a user.
     * </p>
     *
     * @param schema the schema whose parameters are the ones that may be set.
     * @param name the parameter to set.
     * @param present the keys already in the settings, for the refusal to name.
     * @return the new entry, not yet added to anything
     */
    private EObject newParameterEntry(EObject schema, String name, List<String> present)
    {
        EList<EObject> schemaParameters = BmDcsHelper.getEObjectList(schema, "getParameters"); //$NON-NLS-1$
        if (schemaParameters == null)
        {
            // A dynamic list's settings are their own top object: there is no schema above them to
            // declare anything, so there is nothing to check the name against. Refusing every name
            // for want of a list would leave the operation unable to set a parameter at all.
            return namedEntry(name);
        }
        List<String> declared = new ArrayList<>();
        for (EObject parameter : schemaParameters)
        {
            Object parameterName = invokeGetter(parameter, "getName"); //$NON-NLS-1$
            if (parameterName != null)
            {
                declared.add(String.valueOf(parameterName));
            }
        }
        // Matched the way an existing entry is matched, which ignores case; the key then takes the
        // spelling the schema declares, so a parameter set by a differently cased name still
        // addresses the one the schema has rather than sitting beside it under another spelling.
        String asDeclared = null;
        for (String candidate : declared)
        {
            if (candidate.equalsIgnoreCase(name))
            {
                asDeclared = candidate;
                break;
            }
        }
        if (asDeclared == null)
        {
            throw notFoundTag(name + " (the settings carry " + present //$NON-NLS-1$
                + "; the schema declares " + declared //$NON-NLS-1$
                + " - add_parameter declares one)", "settingsParameter"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return namedEntry(asDeclared);
    }

    /**
     * A settings entry carrying one parameter name.
     *
     * @param name the name to put on it.
     * @return the entry, not yet added to anything
     */
    private EObject namedEntry(String name)
    {
        Object entry = BmDcsHelper.createElement("createSettingsParameterValue"); //$NON-NLS-1$
        Object key = BmDcsHelper.createElement("createDataCompositionParameter"); //$NON-NLS-1$
        if (entry == null || key == null)
        {
            throw new RuntimeException("A settings parameter value could not be created"); //$NON-NLS-1$
        }
        String keyError = BmDcsHelper.setProperty(key, "value", name); //$NON-NLS-1$
        String entryError = BmDcsHelper.setProperty(entry, "parameter", key); //$NON-NLS-1$
        if (keyError != null || entryError != null)
        {
            throw new RuntimeException("A settings parameter value could not be named '" + name //$NON-NLS-1$
                + "': " + (keyError != null ? keyError : entryError)); //$NON-NLS-1$
        }
        return (EObject)entry;
    }

    /**
     * The settings a settings operation works on: those of the variant the call names, or of the
     * only variant the schema has.
     * <p>
     * One resolution for the whole settings half of the catalog. It used to be two: this method
     * served {@code set_settings_parameter} alone, and every other settings operation reached its
     * settings through a helper that always took the first variant - so a filter, a grouping or a
     * selected field written with a {@code variantName} landed in the first variant whatever the
     * name said, and the answer read as success.
     * </p>
     * <p>
     * Every settings handler reaches its settings through here, which makes this the one place a
     * write has to be recorded in: the operation the caller named says nothing about whether it
     * wrote the schema's only variant or a named one.
     * </p>
     * <p>
     * Only the variant a call names is changed. Without {@code variantName} the schema's only
     * variant is taken, and created when the schema has none; a schema with two or more variants
     * is refused, because which one the call meant is not there to read, and nothing is written.
     * A dynamic list's settings are their own top object with no variants above them, so they are
     * taken as they are and naming a variant there is refused rather than ignored.
     * </p>
     * <p>
     * A variant's settings rather than {@code Schema.getDefaultSettings()}: the schema editor draws
     * settings from variants, so a schema whose settings live only in {@code defaultSettings} opens
     * empty. That is why a variant is created when the schema carries none.
     * </p>
     *
     * @param schema the schema, or a settings container in the case of a dynamic list.
     * @param params the call.
     * @return the settings to work on; <code>null</code> only when the model of this runtime
     *         offers no settings for the schema's own variant, which every caller refuses
     */
    private Object settingsToWorkOn(EObject schema, Map<String, String> params)
    {
        String variantName = JsonUtils.extractStringArgument(params, "variantName"); //$NON-NLS-1$
        if (variantName != null && !variantName.isEmpty())
        {
            return settingsOfNamedVariant(schema, variantName);
        }
        if (alreadyASettingsContainer(schema))
        {
            // Handed the settings themselves rather than a schema to dig them out of. That is how
            // a dynamic list arrives: its settings are their own top object, reached from the form
            // attribute, and there is no schema above them to ask for variants. Every handler
            // funnels through here, so recognising this makes all of them work on a list without
            // one of them being copied.
            noteSettingsWritten(schema);
            return schema;
        }
        return settingsOfTheOnlyVariant(
            BmDcsHelper.getEObjectList(schema, "getSettingsVariants")); //$NON-NLS-1$
    }

    /**
     * The settings of the variant a call names, and of no other.
     * <p>
     * A name the schema does not hold is refused with the names it does hold, unless the schema
     * holds no variant at all - then the named one is created, the way a call that names none gets
     * one made. A dynamic list has no variants above its settings, so a name there is refused
     * rather than ignored.
     * </p>
     *
     * @param schema the schema, or a settings container in the case of a dynamic list.
     * @param variantName the name the call passed.
     * @return the settings of that variant, never <code>null</code>
     */
    private Object settingsOfNamedVariant(EObject schema, String variantName)
    {
        if (alreadyASettingsContainer(schema))
        {
            throw new RuntimeException("variantName names a settings variant, and a dynamic " //$NON-NLS-1$
                + "list has none - its settings are the whole of it. Drop variantName."); //$NON-NLS-1$
        }
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        if (variants == null)
        {
            throw new RuntimeException("Schema.getSettingsVariants() not available"); //$NON-NLS-1$
        }
        EObject variant = BmDcsHelper.findByNameInList(schema, "getSettingsVariants", variantName); //$NON-NLS-1$
        if (variant == null && variants.isEmpty())
        {
            // A schema with no variants at all gets the one that was named, the same way a call
            // without variantName gets one - refusing here while the other path creates a variant
            // would be two answers to one question.
            variant = newSettingsVariant(variants, variantName);
            if (variant == null)
            {
                throw new RuntimeException("The schema has no settings variants and one could " //$NON-NLS-1$
                    + "not be created"); //$NON-NLS-1$
            }
        }
        if (variant == null)
        {
            List<String> available = new ArrayList<>();
            for (EObject candidate : variants)
            {
                Object candidateName = invokeGetter(candidate, "getName"); //$NON-NLS-1$
                if (candidateName != null)
                {
                    available.add(String.valueOf(candidateName));
                }
            }
            throw notFoundTag(variantName + " (available: " + available + ")", //$NON-NLS-1$ //$NON-NLS-2$
                "settingsVariant"); //$NON-NLS-1$
        }
        Object settings = invokeGetter(variant, "getSettings"); //$NON-NLS-1$
        if (settings == null)
        {
            settings = BmDcsHelper.createElement("createDataCompositionSettings"); //$NON-NLS-1$
            if (settings == null || BmDcsHelper.setProperty(variant, "settings", settings) != null) //$NON-NLS-1$
            {
                throw new RuntimeException("Variant '" + variantName //$NON-NLS-1$
                    + "' has no settings and they could not be created"); //$NON-NLS-1$
            }
        }
        // Named in the answer: a finding in this variant is reported under the name the call used.
        noteSettingsWritten(settings, variantName);
        return settings;
    }

    /**
     * The settings of the only variant the schema has, for a call that names none.
     * <p>
     * A schema with no variant gets one, as the EDT wizard makes it. A schema with two or more is
     * refused: the call does not say which one it means, and taking the first would change settings
     * the caller did not name while the answer read as success.
     * </p>
     *
     * @param variants the schema's settings variants, or <code>null</code> when the model offers none
     * @return the settings to work on, or <code>null</code> when the model of this runtime offers none
     */
    private Object settingsOfTheOnlyVariant(EList<EObject> variants)
    {
        if (variants == null)
        {
            return null;
        }
        if (variants.size() > 1)
        {
            throw variantMustBeNamed(variants);
        }
        EObject variant;
        if (variants.isEmpty())
        {
            variant = newSettingsVariant(variants, "Основной"); //$NON-NLS-1$
            if (variant == null)
            {
                return null;
            }
        }
        else
        {
            variant = variants.get(0);
        }
        Object settings = invokeGetter(variant, "getSettings"); //$NON-NLS-1$
        if (settings == null)
        {
            settings = BmDcsHelper.createElement("createDataCompositionSettings"); //$NON-NLS-1$
            if (settings == null)
            {
                return null;
            }
            // A setter that is unavailable (an incompatible runtime) leaves the caller a clear
            // refusal instead of an unattached object.
            if (BmDcsHelper.setProperty(variant, "settings", settings) != null) //$NON-NLS-1$
            {
                return null;
            }
        }
        // Recorded without a name: the call named no variant, and the answer keeps calling these
        // settings `default`, as it always has, rather than inventing a variant name.
        noteSettingsWritten(settings);
        return settings;
    }

    /**
     * Makes a settings variant of that name and appends it to the schema's variants.
     *
     * @param variants the schema's settings variants
     * @param name the name to give it, which is also its presentation
     * @return the variant, or <code>null</code> when the model of this runtime makes none
     */
    private EObject newSettingsVariant(EList<EObject> variants, String name)
    {
        Object variant = BmDcsHelper.createElement("createSettingsVariant"); //$NON-NLS-1$
        if (variant == null)
        {
            return null;
        }
        BmDcsHelper.setProperty(variant, "name", name); //$NON-NLS-1$
        setPresentationProperty(variant, "presentation", name); //$NON-NLS-1$
        variants.add((EObject)variant);
        return (EObject)variant;
    }

    /**
     * Refuses a settings write that does not say which of several variants it means.
     * <p>
     * The refusal's text is the whole notice on its own - which variants there are, that nothing
     * was written, what to pass and how to add a variant. The plain answer is what a caller reads
     * first, and a notice split between a text and a hint reaches only the one path that joins the
     * two. The tag carries the same names for a caller that branches on them.
     * </p>
     *
     * @param variants the schema's settings variants, two or more
     * @return the refusal to throw
     */
    private MetadataGuards.BlockedGuardException variantMustBeNamed(EList<EObject> variants)
    {
        List<String> names = new ArrayList<>();
        for (EObject variant : variants)
        {
            Object name = invokeGetter(variant, "getName"); //$NON-NLS-1$
            // A variant without a name cannot be addressed by one; saying so beats printing null.
            names.add(name == null || name.toString().isEmpty() ? "(unnamed)" : name.toString()); //$NON-NLS-1$
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("variants", names); //$NON-NLS-1$
        data.put("argument", "variantName"); //$NON-NLS-1$ //$NON-NLS-2$
        data.put("createWith", ADD_SETTINGS_VARIANT); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            "the schema has " + variants.size() + " settings variants (" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", names) + "), and no variant was selected, so nothing was " //$NON-NLS-1$ //$NON-NLS-2$
                + "written. Retry with variantName set to one of these names. To create another " //$NON-NLS-1$
                + "variant, first call dcs_workshop operation=" //$NON-NLS-1$
                + ADD_SETTINGS_VARIANT + " with name and optional presentation.", //$NON-NLS-1$
            null,
            new MetadataGuards.ErrorTag(ErrorTags.SETTINGS_VARIANT_REQUIRED.wire(), data)));
    }

    /**
     * Sets a data parameter of the settings variant the call names, or of the schema's only variant.
     * <p>
     * The container and the entry are created when they are not there. An absent container used to
     * be reported as {@code getDataParameters() not available}, which named the wrong thing: the
     * property exists on every settings object and carries nothing until something is put in it.
     * </p>
     * <p>
     * An entry is created only for a parameter the schema declares. Creating one for a name the
     * schema does not know would write a setting nothing reads, and the caller would see success.
     * </p>
     * <p>
     * {@code value}, {@code userSettingID} and {@code use} are each optional, and only the ones
     * the call passes are written. Omitting {@code value} leaves the literals already stored. A
     * call that passes none of the three is refused, because answering that the parameter was set
     * would claim a change that did not happen.
     * </p>
     *
     * @param params name, and any of value, userSettingID, use and variantName
     * @param schema the schema root
     * @return what was written
     */
    private Object doSetSettingsParameter(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        String userSettingID = JsonUtils.extractStringArgument(params, "userSettingID"); //$NON-NLS-1$
        Boolean useFlag = JsonUtils.extractBooleanArgumentNullable(params, "use"); //$NON-NLS-1$
        boolean hasValue = value != null;
        boolean hasId = userSettingID != null && !userSettingID.isEmpty();
        if (!hasValue && !hasId && useFlag == null)
        {
            throw new RuntimeException("nothing to set on '" + name //$NON-NLS-1$
                + "': pass value, userSettingID or use"); //$NON-NLS-1$
        }
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object dataParameters = invokeGetter(settings, "getDataParameters"); //$NON-NLS-1$
        if (dataParameters == null)
        {
            dataParameters = BmDcsHelper.createElement("createDataCompositionDataParameterValues"); //$NON-NLS-1$
            if (dataParameters == null
                || BmDcsHelper.setProperty(settings, "dataParameters", dataParameters) != null) //$NON-NLS-1$
            {
                throw new RuntimeException("The settings carry no data parameters and the " //$NON-NLS-1$
                    + "container could not be created"); //$NON-NLS-1$
            }
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(dataParameters, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("DataParameters.getItems() not available"); //$NON-NLS-1$
        }
        // 1.43.x batch 4a: a DataCompositionParameterValue's key is its getParameter()
        // which is itself a value carrier (getValue() yields the parameter name). The
        // value is an EList<Value> (getValues(), no setter); set it by clearing and
        // appending an mcore StringValue literal. The legacy single "value" setter
        // did not exist on this element.
        EObject found = null;
        java.util.List<String> availableKeys = new java.util.ArrayList<>();
        for (EObject it : items)
        {
            Object p = invokeGetter(it, "getParameter"); //$NON-NLS-1$
            String key = p != null ? String.valueOf(invokeGetter(p, "getValue")) : null; //$NON-NLS-1$
            if (key != null)
            {
                availableKeys.add(key);
            }
            if (key != null && key.equalsIgnoreCase(name))
            {
                found = it;
                break;
            }
        }
        boolean created = found == null;
        if (created)
        {
            found = newParameterEntry(schema, name, availableKeys);
            items.add(found);
        }
        if (hasId)
        {
            String idError = BmDcsHelper.setProperty(found, "userSettingID", userSettingID); //$NON-NLS-1$
            if (idError != null)
            {
                throw new RuntimeException("userSettingID could not be set on '" + name + "': " //$NON-NLS-1$ //$NON-NLS-2$
                    + idError);
            }
        }
        if (hasValue)
        {
            EList<EObject> vals = BmDcsHelper.getEObjectList(found, "getValues"); //$NON-NLS-1$
            if (vals == null)
            {
                throw new RuntimeException("DataParameterValue.getValues() not available"); //$NON-NLS-1$
            }
            vals.clear();
            Object lv = BmDcsHelper.createLiteralValue(value);
            if (lv != null)
            {
                vals.add((EObject) lv);
            }
        }
        if (useFlag != null)
        {
            String useError = BmDcsHelper.setProperty(found, "use", //$NON-NLS-1$
                useFlag.booleanValue() ? "true" : "false"); //$NON-NLS-1$ //$NON-NLS-2$
            if (useError != null)
            {
                throw new RuntimeException("use could not be set on '" + name + "': " + useError); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else if (hasValue)
        {
            // A value write enables the parameter, which is what a caller who passed a value has
            // always got. A call that does not pass a value leaves the flag alone.
            BmDcsHelper.setProperty(found, "use", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasValue)
        {
            return "settings parameter '" + name + (created ? "' added and set" : "' set"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        StringBuilder changed = new StringBuilder();
        if (hasId)
        {
            changed.append("userSettingID"); //$NON-NLS-1$
        }
        if (useFlag != null)
        {
            if (changed.length() > 0)
            {
                changed.append(", "); //$NON-NLS-1$
            }
            changed.append("use"); //$NON-NLS-1$
        }
        return "settings parameter '" + name + "' changed: " + changed; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.41 / 4c: universal cascade-remove operation. {@code itemPath} is a
     * dot-separated path whose steps carry a bracketed key. A step addresses a
     * settings collection with the item to take out of it: the key is either a
     * zero-based number ({@code Structure[0]}, {@code Filter[1]}) or the item's
     * name ({@code DataParameters[Период]}, {@code Selection[Сумма]},
     * {@code Filter[Сумма]}, {@code UserFields[Итог]}), matched ignoring case
     * against the item's name, dataPath, field, parameter, or filter left value -
     * the first of those the item carries. Supported roots:
     * {@code Structure}, {@code Filter}, {@code Order}, {@code Selection},
     * {@code ConditionalAppearance}, {@code DataParameters},
     * {@code UserFields}. Dots inside brackets belong to the name, not to the
     * path, so {@code Filter[ПараметрыДанных.Период]} is one step.
     */
    private Object doRemoveSettingsItem(Map<String, String> params, EObject schema)
    {
        String itemPath = required(params, "itemPath"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        List<String> steps = pathStepsOf(itemPath);
        Object current = settings;
        EList<EObject> parentList = null;
        int parentIndex = -1;
        for (String token : steps)
        {
            int lb = token.indexOf('[');
            int rb = token.lastIndexOf(']');
            String collectionName = lb > 0 ? token.substring(0, lb) : token;
            if (collectionName.isEmpty())
            {
                throw new RuntimeException("itemPath has an empty step: '" + itemPath + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String key = lb > 0 && rb > lb ? token.substring(lb + 1, rb).trim() : ""; //$NON-NLS-1$
            String getterName = "get" + Character.toUpperCase(collectionName.charAt(0)) //$NON-NLS-1$
                + collectionName.substring(1);
            Object collection = invokeGetter(current, getterName);
            if (collection == null)
            {
                throw new RuntimeException("Path segment '" + token //$NON-NLS-1$
                    + "' not resolvable on " + current.getClass().getSimpleName()); //$NON-NLS-1$
            }
            EList<EObject> items = BmDcsHelper.getEObjectList(collection, "getItems"); //$NON-NLS-1$
            if (items == null && collection instanceof EList)
            {
                @SuppressWarnings({ "unchecked", "rawtypes" })
                EList<EObject> coerced = (EList) collection;
                items = coerced;
            }
            if (items == null)
            {
                throw new RuntimeException(getterName + " has no items collection"); //$NON-NLS-1$
            }
            if (key.isEmpty())
            {
                // Walked into a collection root without a specific item -
                // not a removable target by itself
                throw new RuntimeException("Path '" + token //$NON-NLS-1$
                    + "' requires an item number or name to remove a specific entry"); //$NON-NLS-1$
            }
            Integer number = asItemIndex(key);
            int index = number != null ? number.intValue() : indexByName(items, key, getterName);
            if (index < 0 || index >= items.size())
            {
                throw new RuntimeException(getterName + "[" + key //$NON-NLS-1$
                    + "] is not an item position (size=" + items.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            parentList = items;
            parentIndex = index;
            current = items.get(index);
        }
        if (parentList == null || parentIndex < 0)
        {
            throw new RuntimeException("itemPath did not resolve to a removable item"); //$NON-NLS-1$
        }
        // Cascade-remove: removing the EObject from its parent EList; EMF
        // automatically detaches the contained subtree.
        parentList.remove(parentIndex);
        return "settings item at '" + itemPath + "' removed (cascade)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Splits a settings path into its steps, keeping the dots inside brackets.
     *
     * @param path the path as the caller wrote it
     * @return the steps, each a collection name with its bracketed key
     */
    private static List<String> pathStepsOf(String path)
    {
        List<String> steps = new ArrayList<>();
        StringBuilder step = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < path.length(); i++)
        {
            char c = path.charAt(i);
            if (c == '[')
            {
                depth++;
            }
            else if (c == ']')
            {
                depth = Math.max(0, depth - 1);
            }
            if (c == '.' && depth == 0)
            {
                steps.add(step.toString());
                step.setLength(0);
                continue;
            }
            step.append(c);
        }
        steps.add(step.toString());
        return steps;
    }

    /**
     * Reads a bracketed key as a zero-based position.
     *
     * @param key the bracketed key, never empty
     * @return the position, or null when the key does not spell a number
     */
    private static Integer asItemIndex(String key)
    {
        try
        {
            return Integer.valueOf(Integer.parseInt(key));
        }
        catch (NumberFormatException notANumber)
        {
            // A key that is not a number names an item; the lookup matches it by name.
            return null;
        }
    }

    /**
     * Finds the one item whose name answers to the key.
     * <p>
     * Several items of the same name on one level are refused with their positions, so a removal
     * meant for one of them never takes another.
     * </p>
     *
     * @param items the collection to search
     * @param key the name the path asked for
     * @param label what the collection is called in the refusal
     * @return the position of the single item of that name
     */
    private int indexByName(EList<EObject> items, String key, String label)
    {
        List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < items.size(); i++)
        {
            String held = settingsItemName(items.get(i));
            if (held != null && key.equalsIgnoreCase(held))
            {
                matches.add(Integer.valueOf(i));
            }
        }
        if (matches.isEmpty())
        {
            throw new RuntimeException(label + " has no item named '" + key + "' (" //$NON-NLS-1$ //$NON-NLS-2$
                + items.size() + " items)"); //$NON-NLS-1$
        }
        if (matches.size() > 1)
        {
            StringBuilder numbers = new StringBuilder();
            for (Integer match : matches)
            {
                if (numbers.length() > 0)
                {
                    numbers.append(", "); //$NON-NLS-1$
                }
                numbers.append(match);
            }
            throw new RuntimeException(label + " has " + matches.size() + " items named '" + key //$NON-NLS-1$ //$NON-NLS-2$
                + "' (indices " + numbers + "); address one by number"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return matches.get(0).intValue();
    }

    /**
     * The name a settings item answers to.
     *
     * @param item the settings item
     * @return its name, dataPath, field, parameter, or filter left value - the first that is
     *         set, or null when the item carries none of them
     */
    private String settingsItemName(EObject item)
    {
        String name = nonEmptyText(invokeGetter(item, "getName")); //$NON-NLS-1$
        if (name == null)
        {
            name = nonEmptyText(invokeGetter(item, "getDataPath")); //$NON-NLS-1$
        }
        if (name == null)
        {
            name = valueCarrierText(item, "getField"); //$NON-NLS-1$
        }
        if (name == null)
        {
            name = valueCarrierText(item, "getParameter"); //$NON-NLS-1$
        }
        if (name == null)
        {
            name = valueCarrierText(item, "getLeft"); //$NON-NLS-1$
        }
        return name;
    }

    /**
     * The text a value carrier of an item holds.
     *
     * @param target the item that may carry one
     * @param getter the getter of the carrier, such as {@code getField}
     * @return the carrier's value as text, or null when there is nothing
     */
    private String valueCarrierText(Object target, String getter)
    {
        Object carrier = invokeGetter(target, getter);
        return carrier == null ? null : nonEmptyText(invokeGetter(carrier, "getValue")); //$NON-NLS-1$
    }

    /**
     * The text an object reads as, or null when it reads as nothing.
     *
     * @param value the object, possibly null
     * @return its text, or null when it is null or blank
     */
    private static String nonEmptyText(Object value)
    {
        if (value == null)
        {
            return null;
        }
        String text = value.toString();
        return text.isEmpty() ? null : text;
    }

    /**
     * 1.41 / 4d: removes a ConditionalAppearance item by index from the settings that hold it.
     * <p>
     * The {@code target} argument defaults to {@code schema}, and both that and {@code settings}
     * go through the resolution every settings operation makes, which is where
     * {@code add_conditional_appearance} writes its items: a schema has no conditional appearance of
     * its own, the items live on the settings of a variant. So {@code variantName} names the variant
     * here as it does everywhere else, and a schema with several variants refuses a call that names
     * none. Any other value of {@code target} is read as the name of a variant, whose settings carry
     * an appearance too; a variant that is not there is refused by name, before anything is touched.
     * </p>
     * <p>
     * The container is read rather than created. There is nothing to take out of a container that
     * does not exist, and creating one would leave a call that removed nothing with a change to the
     * schema that says otherwise.
     * </p>
     *
     * @param params the call; {@code index} selects the item, {@code target} the settings
     * @param schema the schema.
     * @return a short report naming the index and the target
     */
    private Object doRemoveConditionalAppearance(Map<String, String> params, EObject schema)
    {
        String indexStr = required(params, "index"); //$NON-NLS-1$
        String target = orDefault(JsonUtils.extractStringArgument(params, "target"), "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        int index;
        try
        {
            index = Integer.parseInt(indexStr);
        }
        catch (NumberFormatException e)
        {
            throw new RuntimeException("index must be an integer"); //$NON-NLS-1$
        }
        Object settings = appearanceSettingsFor(schema, target, params);
        Object ca = invokeGetter(settings, "getConditionalAppearance"); //$NON-NLS-1$
        EList<EObject> items = ca == null ? null : BmDcsHelper.getEObjectList(ca, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("nothing to remove: " + target //$NON-NLS-1$
                + " holds no conditional appearance items"); //$NON-NLS-1$
        }
        if (index < 0 || index >= items.size())
        {
            throw new RuntimeException("index out of bounds (size=" + items.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        items.remove(index);
        return "conditional appearance [" + index + "] removed from " + target; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The settings whose conditional appearance a call works on.
     * <p>
     * The same resolution the add path makes, so a removal addresses what an addition wrote:
     * {@code schema} and {@code settings} both mean the variant the call names with
     * {@code variantName}, or the schema's only variant, and any other value of {@code target}
     * names a variant itself. The two spellings of one choice have to agree: a {@code target} that
     * names one variant beside a {@code variantName} that names another is refused, because
     * picking one would report on settings the caller did not mean. A dynamic list has no variants
     * above it, so a variant name there is refused rather than ignored.
     * </p>
     *
     * @param schema the schema, or a settings container in the case of a dynamic list.
     * @param target the value of {@code target}: a settings spelling, or a variant name.
     * @param params the call, which may name a variant.
     * @return the settings to read the appearance from
     */
    private Object appearanceSettingsFor(EObject schema, String target, Map<String, String> params)
    {
        if ("schema".equalsIgnoreCase(target) || "settings".equalsIgnoreCase(target)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Object settings = settingsToWorkOn(schema, params);
            if (settings == null)
            {
                throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
            }
            return settings;
        }
        String variantName = JsonUtils.extractStringArgument(params, "variantName"); //$NON-NLS-1$
        if (variantName != null && !variantName.isEmpty() && !variantName.equalsIgnoreCase(target)) //$NON-NLS-1$
        {
            throw new RuntimeException("target '" + target + "' and variantName '" + variantName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "' name different settings variants - name the one to change."); //$NON-NLS-1$
        }
        if (alreadyASettingsContainer(schema))
        {
            throw new RuntimeException("target '" + target + "' names a settings variant, and a " //$NON-NLS-1$ //$NON-NLS-2$
                + "dynamic list has none - its settings are the whole of it. Use target=settings."); //$NON-NLS-1$
        }
        EObject variant = BmDcsHelper.findByNameInList(schema, "getSettingsVariants", target); //$NON-NLS-1$
        if (variant == null)
        {
            throw notFoundTag(target, "settingsVariant"); //$NON-NLS-1$
        }
        Object settings = invokeGetter(variant, "getSettings"); //$NON-NLS-1$
        if (settings == null)
        {
            throw new RuntimeException("Variant '" + target + "' has no settings"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return settings;
    }

    /**
     * 1.41 / 4d: sets appearance properties (font / color / horizontalAlignment /
     * verticalAlignment / textColor) on a single DataSet field.
     */
    private Object doSetDataSetFieldAppearance(Map<String, String> params, EObject schema)
    {
        String dataSetName = required(params, "dataSet"); //$NON-NLS-1$
        String fieldName = required(params, "field"); //$NON-NLS-1$
        EObject dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        // DataSetField has no getName() - it is identified by its field / dataPath
        // (what add_data_set_field sets), so findByNameInList (getName-based) never
        // matches. Resolve by field / dataPath instead.
        EObject field = null;
        EList<EObject> dsFields = BmDcsHelper.getEObjectList(dataSet, "getFields"); //$NON-NLS-1$
        if (dsFields != null)
        {
            for (EObject f : dsFields)
            {
                Object fv = invokeGetter(f, "getField"); //$NON-NLS-1$
                Object dp = invokeGetter(f, "getDataPath"); //$NON-NLS-1$
                if ((fv != null && fieldName.equalsIgnoreCase(fv.toString()))
                    || (dp != null && fieldName.equalsIgnoreCase(dp.toString())))
                {
                    field = f;
                    break;
                }
            }
        }
        if (field == null)
        {
            throw notFoundTag(fieldName, "dataSetField"); //$NON-NLS-1$
        }
        // The field's Appearance sub-container is null on a fresh field - create it.
        Object appearance = ensureChild(field, "getAppearance", //$NON-NLS-1$
            "createDataCompositionAppearance", "appearance"); //$NON-NLS-1$ //$NON-NLS-2$
        if (appearance == null)
        {
            throw new RuntimeException("Could not create the field's Appearance container"); //$NON-NLS-1$
        }
        // 1.43.x batch 4b: appearance is now a "Name=Value;Name=Value" spec
        // string routed through the appearance-parameter list (the previous
        // setProperty(appearance,"font"/"textColor",...) targeted properties that
        // do not exist on DataCompositionAppearance and silently no-op'd).
        String appearanceSpec = JsonUtils.extractStringArgument(params, "appearance"); //$NON-NLS-1$
        String appearanceTrim = appearanceSpec != null ? appearanceSpec.trim() : null;
        if (appearanceTrim != null
            && (appearanceTrim.startsWith("{") || appearanceTrim.startsWith("["))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw fontColorGuard(appearanceSpec);
        }
        if (appearanceTrim == null || appearanceTrim.isEmpty())
        {
            throw new RuntimeException("appearance is required " //$NON-NLS-1$
                + "('Name=Value;Name=Value', e.g. 'TextColor=#FF0000;Font=Arial,12,bold')"); //$NON-NLS-1$
        }
        List<String> skipped = applyAppearanceSpec(appearance, appearanceSpec);
        int touched = parseAppearanceSpec(appearanceSpec).size() - skipped.size();
        String msg = "dataset field '" + dataSetName + "." + fieldName //$NON-NLS-1$ //$NON-NLS-2$
            + "' appearance updated (" + touched + " properties)"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!skipped.isEmpty())
        {
            msg = msg + " [styleRefNotSupported: " + skipped + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return msg;
    }

    /**
     * Sets one output parameter of the settings variant the call names, or of the schema's only
     * variant, by name.
     * <p>
     * The container is created when the settings do not carry one. A freshly built
     * {@code DataCompositionSettings} leaves {@code outputParameters} unset, and reading the getter
     * used to refuse with {@code getOutputParameters() not available} before a value could be
     * written. An entry the container does not already hold is created, so the name addresses the
     * same parameter whether the container was just created or was already serialized with the
     * entry in it. The entry's key is {@code getParameter().getValue()}; the value is held in
     * {@code getValues()}, which has no setter and is replaced by clearing and appending.
     * </p>
     * <p>
     * {@code value} is required. Without it the call is refused and whatever the parameter already
     * holds is left as it is: clearing the list before noticing that there was nothing to write
     * reported a set that had erased the value.
     * </p>
     * <p>
     * {@code name} has to be one the platform offers, in either spelling; anything else is refused
     * with the closest name and the full list. The check runs before the container is reached, so a
     * refused call writes nothing at all. The entry is keyed by the platform's own spelling of the
     * matched name, and an entry already stored under either spelling is found and updated: both
     * spellings address one parameter, so looking up only the spelling the caller passed would
     * write the parameter twice. A set of names that could not be read at all is a warning, never
     * a refusal: the write goes through unchecked and the answer carries
     * {@code outputParameterNameChecked: false} with the reason, because refusing every name for
     * want of the list would leave the operation unable to set a parameter at all.
     * </p>
     *
     * @param params the call; {@code name} selects the parameter and {@code value} is what it holds
     * @param schema the schema, or a settings container in the case of a dynamic list
     * @param project the project the call works in, or null when it has none
     * @return a short report naming the parameter that was set
     */
    private Object doSetOutputParameter(Map<String, String> params, EObject schema, IProject project)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        if (value == null)
        {
            throw new RuntimeException("nothing to set on '" + name + "': pass value"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Before anything is created: the platform's set of output parameters is what decides
        // whether the name addresses one. An entry is made for whatever name arrives, so a name
        // that is not in the set would be written and read back by nothing.
        OutputParameterSet offered = outputParameterNames(project);
        String[] pair = mustBeKnownOutputParameter(name, offered);
        String writeKey = name;
        List<String> spellings = null;
        if (pair == null)
        {
            noteOutputParameterUnchecked(offered.unavailableNote);
        }
        else
        {
            // The platform's own spelling of the matched name is what the entry is keyed by: the
            // model's parameter lookup is case-sensitive, so the caller's casing would write a
            // key the model does not find.
            writeKey = pair[0].equalsIgnoreCase(name) ? pair[0] : pair[1];
            spellings = Arrays.asList(pair[0], pair[1]);
        }
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object outputParameters = ensureChild(settings, "getOutputParameters", //$NON-NLS-1$
            "createDataCompositionOutputParameterValues", "outputParameters"); //$NON-NLS-1$ //$NON-NLS-2$
        if (outputParameters == null)
        {
            throw factoryMissingTag("createDataCompositionOutputParameterValues"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(outputParameters, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("OutputParameters.getItems() not available"); //$NON-NLS-1$
        }
        EObject found = null;
        for (EObject it : items)
        {
            Object p = invokeGetter(it, "getParameter"); //$NON-NLS-1$
            String key = p != null ? String.valueOf(invokeGetter(p, "getValue")) : null; //$NON-NLS-1$
            if (key != null && namesSameParameter(key, name, spellings))
            {
                found = it;
                break;
            }
        }
        if (found == null)
        {
            found = namedEntry(writeKey);
            items.add(found);
        }
        EList<EObject> vals = BmDcsHelper.getEObjectList(found, "getValues"); //$NON-NLS-1$
        if (vals == null)
        {
            throw new RuntimeException("OutputParameterValue.getValues() not available"); //$NON-NLS-1$
        }
        vals.clear();
        Object lv = BmDcsHelper.createLiteralValue(value);
        if (lv != null)
        {
            vals.add((EObject) lv);
        }
        BmDcsHelper.setProperty(found, "use", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        return "output parameter '" + name + "' set"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether a stored entry's key addresses the parameter a call names.
     * <p>
     * The platform carries every output parameter under two spellings, one per language, and both
     * address the same parameter: a call naming one spelling has to find an entry stored under the
     * other, or the parameter ends up in the settings twice.
     * </p>
     *
     * @param key the key a stored entry carries
     * @param name the name the caller passed
     * @param spellings both spellings of the parameter the name was matched to, or null when the
     *        platform's set could not be read and only the passed name can be matched
     * @return true when the entry is the one the call means
     */
    private static boolean namesSameParameter(String key, String name, List<String> spellings)
    {
        if (key.equalsIgnoreCase(name))
        {
            return true;
        }
        if (spellings != null)
        {
            for (String spelling : spellings)
            {
                if (key.equalsIgnoreCase(spelling))
                {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The platform's data-composition output parameters, the container a call reads the names from.
     */
    private static final String DCS_OUTPUT_PARAMETERS_CLASS =
        "com._1c.g5.v8.dt.dcs.parameters.output.DcsOutputParameters"; //$NON-NLS-1$

    /** The class the output parameter names are read out of. */
    private static final String DCS_AVAILABLE_PARAMETERS_CLASS =
        "com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameters"; //$NON-NLS-1$

    /** The class holding them, in the platform's own order. */
    private static final String DCS_AVAILABLE_COLLECTION_CLASS =
        "com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection"; //$NON-NLS-1$

    /** The class carrying one parameter, one name per language. */
    private static final String DCS_AVAILABLE_PARAMETER_CLASS =
        "com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter"; //$NON-NLS-1$

    /**
     * The bundle the parameter classes are reached through. It carries them and exports both
     * packages, but this plugin imports neither, so its own loader cannot see them: the bundle's
     * loader is the one that reads them.
     */
    private static final String DCS_BUNDLE = "com._1c.g5.v8.dt.dcs"; //$NON-NLS-1$

    /** How many allowed names a refusal lists before it says how many it left out. */
    private static final int ALLOWED_NAMES_SHOWN = 40;

    /**
     * The names {@link #outputParameterNames(IProject)} answers with, each parameter as the pair
     * of spellings the platform carries for it. {@code null} asks the platform. Tests point this
     * at a fixed set and clear it afterwards: the platform's set is built by the platform-version
     * bundles of the EDT installation, and a runtime asked for a version whose bundle it does not
     * carry answers with nothing.
     */
    static volatile List<String[]> outputParameterNamesForTests;

    /**
     * What reading the platform's output parameter set answered.
     * <p>
     * A set that could not be read is not an empty set: the first downgrades the name check to a
     * warning and the second would refuse every name, so the two are carried apart.
     * </p>
     */
    static final class OutputParameterSet
    {
        /** Both spellings of each parameter, in the platform's order; null when the set is unread. */
        final List<String[]> spellings;

        /** Why the set could not be read, for the warning the write then carries; null when read. */
        final String unavailableNote;

        private OutputParameterSet(List<String[]> spellings, String unavailableNote)
        {
            this.spellings = spellings;
            this.unavailableNote = unavailableNote;
        }

        /**
         * A set that was read.
         *
         * @param spellings both spellings of each parameter
         * @return the answer
         */
        static OutputParameterSet known(List<String[]> spellings)
        {
            return new OutputParameterSet(spellings, null);
        }

        /**
         * A set that could not be read.
         *
         * @param note why, as the warning carries it
         * @return the answer
         */
        static OutputParameterSet unavailable(String note)
        {
            return new OutputParameterSet(null, note);
        }
    }

    /**
     * The output parameter names the platform offers, both spellings of each.
     * <p>
     * Read from the platform rather than kept in this file: the set depends on the platform version
     * the project runs on, and the platform adds names from one version onwards, so a list written
     * here answers for the release it was copied from and refuses nothing afterwards.
     * </p>
     *
     * @param project the project the call works in, or null when it has none
     * @return the names for the project's platform version, or why they cannot be read here
     */
    static OutputParameterSet outputParameterNames(IProject project)
    {
        List<String[]> pinned = outputParameterNamesForTests;
        if (pinned != null)
        {
            return pinned.isEmpty()
                ? OutputParameterSet.unavailable("the set of names pinned for the test is empty") //$NON-NLS-1$
                : OutputParameterSet.known(pinned);
        }
        return outputParameterNames(outputParameterVersion(project));
    }

    /**
     * The output parameter names the platform offers for one platform version, both spellings of
     * each.
     * <p>
     * The classes are reached by name - the composition packages holding them are not on this
     * plugin's import list - so the compiler sees none of this and the reflection registry beside
     * {@code scripts/check-edt-api.py} carries the pairing instead.
     * </p>
     *
     * @param version the platform version to read the names for
     * @return the names in the platform's order, or why they cannot be read here
     */
    static OutputParameterSet outputParameterNames(Version version)
    {
        try
        {
            Bundle bundle = Platform.getBundle(DCS_BUNDLE);
            if (bundle == null)
            {
                // A runtime without the composition bundles at all: nothing to read names from.
                return OutputParameterSet.unavailable("the bundle " + DCS_BUNDLE //$NON-NLS-1$
                    + " is not in this runtime"); //$NON-NLS-1$
            }
            Class<?> parametersClass = bundle.loadClass(DCS_AVAILABLE_PARAMETERS_CLASS);
            Class<?> collectionClass = bundle.loadClass(DCS_AVAILABLE_COLLECTION_CLASS);
            Class<?> parameterClass = bundle.loadClass(DCS_AVAILABLE_PARAMETER_CLASS);
            Class<?> creatorClass = bundle.loadClass(DCS_OUTPUT_PARAMETERS_CLASS);
            // The second constructor argument is the language, and the platform does not read it:
            // measured on com._1c.g5.v8.dt.dcs 22.0.2, where createAvailableParameters never loads
            // that argument and every name carries both spellings regardless.
            Object values = creatorClass.getConstructor(Version.class, String.class)
                .newInstance(version, ""); //$NON-NLS-1$
            // The creator keeps what it built in DcsParameterValuesBase.getAvailableParameters().
            Object available = creatorClass.getMethod("getAvailableParameters").invoke(values); //$NON-NLS-1$
            if (available == null)
            {
                return OutputParameterSet.unavailable("the platform built no parameter set"); //$NON-NLS-1$
            }
            Object collection = parametersClass.getMethod("getParameters").invoke(available); //$NON-NLS-1$
            if (collection == null)
            {
                return OutputParameterSet.unavailable("the parameter set carries no collection"); //$NON-NLS-1$
            }
            Method count = collectionClass.getMethod("itemsCount"); //$NON-NLS-1$
            Method itemAt = collectionClass.getMethod("getItemAt", int.class); //$NON-NLS-1$
            // key(int) is the name of one parameter for one language, 0 first and 1 second.
            Method key = parameterClass.getMethod("key", int.class); //$NON-NLS-1$
            int size = ((Integer)count.invoke(collection)).intValue();
            List<String[]> names = new ArrayList<>();
            for (int i = 0; i < size; i++)
            {
                Object item = itemAt.invoke(collection, Integer.valueOf(i));
                if (item == null)
                {
                    continue;
                }
                String first = spellingOf(key.invoke(item, Integer.valueOf(0)));
                String second = spellingOf(key.invoke(item, Integer.valueOf(1)));
                if (first != null)
                {
                    names.add(new String[] { first, second != null ? second : first });
                }
            }
            return names.isEmpty()
                ? OutputParameterSet.unavailable("the platform answered with no output parameters") //$NON-NLS-1$
                : OutputParameterSet.known(names);
        }
        catch (Exception e)
        {
            // Asking for a version whose platform bundle this EDT does not carry stops on
            // IllegalArgumentException "Can't create proxy for unknown name
            // 'DataCompositionAppearanceTemplate'" - the descriptions carry platform types, and the
            // per-version bundles com._1c.g5.v8.dt.platform_v8.3.NN supply them. That is NOT the
            // same answer as an empty set: the caller writes the name unchecked and says so in the
            // answer, rather than refusing every name for want of the list.
            Activator.logWarning("outputParameterNames failed: " + TextSuggest.safeMessage(e)); //$NON-NLS-1$
            return OutputParameterSet.unavailable(
                e.getClass().getSimpleName() + ": " + TextSuggest.safeMessage(e)); //$NON-NLS-1$
        }
    }

    /**
     * One spelling of one parameter, as the platform's {@code key(int)} answers it.
     *
     * @param name what {@code key(int)} returned, possibly null
     * @return the text, or null when the parameter carries no name in that slot
     */
    private static String spellingOf(Object name)
    {
        String text = name == null ? null : String.valueOf(name);
        return text == null || text.isEmpty() ? null : text;
    }

    /**
     * The platform version whose output parameter set applies to a call.
     * <p>
     * The set is version-dependent: the platform's builder adds names only from a given version
     * onwards. The project's own version is read when there is a project.
     * </p>
     *
     * @param project the project the call works in, or null when it has none
     * @return the version to read the names for
     */
    private static Version outputParameterVersion(IProject project)
    {
        if (project != null)
        {
            try
            {
                Activator activator = Activator.getDefault();
                IRuntimeVersionSupport support =
                    activator == null ? null : activator.getRuntimeVersionSupport();
                if (support != null)
                {
                    Version version = support.getRuntimeVersion(project);
                    if (version != null)
                    {
                        return version;
                    }
                }
            }
            catch (Throwable t)
            {
                // A version that cannot be read is not a reason to refuse the call.
                Activator.logWarning("outputParameterVersion failed: " //$NON-NLS-1$
                    + TextSuggest.safeMessage(t));
            }
        }
        return Version.LATEST;
    }

    /**
     * Matches an output parameter name against the set the platform offers.
     * <p>
     * The name is matched ignoring case, against both spellings of every parameter, so a caller
     * may name one in either language. The answer is the matched pair of spellings, so the write
     * is keyed by the platform's own spelling and an entry stored under the other spelling is
     * found. A name nothing matches is refused with the closest name and the ones that are
     * allowed, so the call is corrected rather than guessed at.
     * </p>
     * <p>
     * A set that could not be read refuses nothing: the answer is null and the caller writes the
     * name unchecked, with a warning - a check that cannot answer must not leave the operation
     * unable to set a parameter at all.
     * </p>
     *
     * @param name the name the caller passed
     * @param offered what reading the platform's set answered
     * @return both spellings of the matched parameter, or null when the set could not be read
     * @throws RuntimeException when the name matches nothing in the set that was read
     */
    static String[] mustBeKnownOutputParameter(String name, OutputParameterSet offered)
    {
        if (offered == null || offered.spellings == null || offered.spellings.isEmpty())
        {
            return null;
        }
        for (String[] pair : offered.spellings)
        {
            if (pair[0].equalsIgnoreCase(name) || pair[1].equalsIgnoreCase(name))
            {
                return pair;
            }
        }
        List<String> known = allSpellings(offered.spellings);
        StringBuilder refused = new StringBuilder();
        refused.append("Unknown output parameter '").append(MarkdownContainment.data(name)).append("'."); //$NON-NLS-1$ //$NON-NLS-2$
        String suggestion = TextSuggest.closest(name, known);
        if (suggestion != null)
        {
            refused.append(" Did you mean '").append(suggestion).append("'?"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        refused.append(" Available: ").append(shownNames(known)); //$NON-NLS-1$
        throw new RuntimeException(refused.toString());
    }

    /**
     * Every spelling of every parameter, flattened, for the refusal's list and suggestion.
     *
     * @param spellings both spellings of each parameter
     * @return each spelling once, in the platform's order
     */
    private static List<String> allSpellings(List<String[]> spellings)
    {
        List<String> all = new ArrayList<>();
        for (String[] pair : spellings)
        {
            if (!all.contains(pair[0]))
            {
                all.add(pair[0]);
            }
            if (!all.contains(pair[1]))
            {
                all.add(pair[1]);
            }
        }
        return all;
    }

    /**
     * The allowed names as a refusal lists them, comma-separated and capped the way
     * {@link TextSuggest} caps the lists it formats.
     *
     * @param known the names the platform offers
     * @return the text for the refusal
     */
    private static String shownNames(Collection<String> known)
    {
        List<String> names = new ArrayList<>(known);
        if (names.size() <= ALLOWED_NAMES_SHOWN)
        {
            return String.join(", ", names); //$NON-NLS-1$
        }
        return String.join(", ", names.subList(0, ALLOWED_NAMES_SHOWN)) //$NON-NLS-1$
            + ", ... (+" + (names.size() - ALLOWED_NAMES_SHOWN) + " more)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.41 / 4a: appends a FilterItemGroup container to
     * {@code Settings.getFilter().getItems()}, allowing nested AND/OR groups.
     */
    private Object doAddSettingsFilterGroup(Map<String, String> params, EObject schema)
    {
        String groupType = orDefault(JsonUtils.extractStringArgument(params, "groupType"), //$NON-NLS-1$
            "AndGroup"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object filter = ensureChild(settings, "getFilter", //$NON-NLS-1$
            "createDataCompositionFilter", "filter"); //$NON-NLS-1$ //$NON-NLS-2$
        if (filter == null)
        {
            throw new RuntimeException("Could not create Filter container"); //$NON-NLS-1$
        }
        Object group = BmDcsHelper.createElement("createDataCompositionFilterItemGroup"); //$NON-NLS-1$
        if (group == null)
        {
            group = BmDcsHelper.createElement("createSettingsFilterGroup"); //$NON-NLS-1$
        }
        if (group == null)
        {
            throw factoryMissingTag("createFilterItemGroup, createSettingsFilterGroup"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(group, "groupType", groupType); //$NON-NLS-1$
        EList<EObject> items = BmDcsHelper.getEObjectList(filter, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Filter.getItems() not available"); //$NON-NLS-1$
        }
        items.add((EObject) group);
        return "filter group (" + groupType + ") added"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    // -----------------------------------------------------------------------
    // 1.43.x DCS catch-up wave 2: 14 mutation handlers
    // -----------------------------------------------------------------------

    /**
     * 1.43.x: adds a {@code DataCompositionSchemaDataSetLink} to
     * {@code Schema.getDataSetLinks()}. Links join a source dataset to a
     * destination dataset (master-detail). Idempotent by the
     * {@code sourceDataSet}+{@code destinationDataSet} pair.
     */
    private Object doAddDataSetLink(Map<String, String> params, EObject schema)
    {
        String source = required(params, "sourceDataSet"); //$NON-NLS-1$
        String dest = required(params, "destinationDataSet"); //$NON-NLS-1$
        String sourceExpression = JsonUtils.extractStringArgument(params, "sourceExpression"); //$NON-NLS-1$
        String destinationExpression = JsonUtils.extractStringArgument(params,
            "destinationExpression"); //$NON-NLS-1$
        EList<EObject> links = BmDcsHelper.getEObjectList(schema, "getDataSetLinks"); //$NON-NLS-1$
        if (links == null)
        {
            throw new RuntimeException("Schema.getDataSetLinks() not available"); //$NON-NLS-1$
        }
        if (findDataSetLink(links, source, dest) != null)
        {
            throw alreadyExistsTag(source + "->" + dest, "dataSetLink"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Object link = BmDcsHelper.createElement("createDataCompositionSchemaDataSetLink"); //$NON-NLS-1$
        if (link == null)
        {
            throw factoryMissingTag("createDataCompositionSchemaDataSetLink"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(link, "sourceDataSet", source); //$NON-NLS-1$
        BmDcsHelper.setProperty(link, "destinationDataSet", dest); //$NON-NLS-1$
        if (sourceExpression != null && !sourceExpression.isEmpty())
        {
            BmDcsHelper.setProperty(link, "sourceExpression", sourceExpression); //$NON-NLS-1$
        }
        if (destinationExpression != null && !destinationExpression.isEmpty())
        {
            BmDcsHelper.setProperty(link, "destinationExpression", destinationExpression); //$NON-NLS-1$
        }
        links.add((EObject) link);
        return "dataset link " + source + " -> " + dest + " added"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x: sets a property on an existing dataset link, located by the
     * {@code sourceDataSet}+{@code destinationDataSet} pair.
     * <p>
     * The setter's answer decides the outcome. A property the link does not carry, or a value it
     * refuses, is refused here with the link and the property named, before the schema is written.
     * The properties of a link are sourceDataSet, destinationDataSet, sourceExpression,
     * destinationExpression, parameter, parameterListAllowed, linkConditionExpression, startExpression
     * and required.
     * </p>
     *
     * @param params the call; sourceDataSet and destinationDataSet locate the link, property and
     *            value name what to write
     * @param schema the schema.
     * @return a short report naming the link and the property that was set
     */
    private Object doSetDataSetLinkProperty(Map<String, String> params, EObject schema)
    {
        String source = required(params, "sourceDataSet"); //$NON-NLS-1$
        String dest = required(params, "destinationDataSet"); //$NON-NLS-1$
        String property = required(params, "property"); //$NON-NLS-1$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        EList<EObject> links = BmDcsHelper.getEObjectList(schema, "getDataSetLinks"); //$NON-NLS-1$
        if (links == null)
        {
            throw new RuntimeException("Schema.getDataSetLinks() not available"); //$NON-NLS-1$
        }
        EObject link = findDataSetLink(links, source, dest);
        if (link == null)
        {
            throw notFoundTag(source + "->" + dest, "dataSetLink"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String refused = BmDcsHelper.setProperty(link, property, value);
        if (refused != null)
        {
            throw new RuntimeException("dataset link " + source + " -> " + dest //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " property '" + property + "' was not set: " + refused); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "dataset link " + source + " -> " + dest + " property '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + property + "' set"; //$NON-NLS-1$
    }

    /**
     * 1.43.x: removes a dataset link located by the
     * {@code sourceDataSet}+{@code destinationDataSet} pair.
     */
    private Object doRemoveDataSetLink(Map<String, String> params, EObject schema)
    {
        String source = required(params, "sourceDataSet"); //$NON-NLS-1$
        String dest = required(params, "destinationDataSet"); //$NON-NLS-1$
        EList<EObject> links = BmDcsHelper.getEObjectList(schema, "getDataSetLinks"); //$NON-NLS-1$
        if (links == null)
        {
            throw new RuntimeException("Schema.getDataSetLinks() not available"); //$NON-NLS-1$
        }
        EObject link = findDataSetLink(links, source, dest);
        if (link == null)
        {
            throw notFoundTag(source + "->" + dest, "dataSetLink"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        links.remove(link);
        return "dataset link " + source + " -> " + dest + " removed"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x: locates a dataset link by source + destination dataset names
     * (via {@code getSourceDataSet} / {@code getDestinationDataSet}).
     */
    private EObject findDataSetLink(EList<EObject> links, String source, String dest)
    {
        for (EObject link : links)
        {
            Object s = invokeGetter(link, "getSourceDataSet"); //$NON-NLS-1$
            Object d = invokeGetter(link, "getDestinationDataSet"); //$NON-NLS-1$
            if (s != null && d != null
                && source.equalsIgnoreCase(s.toString())
                && dest.equalsIgnoreCase(d.toString()))
            {
                return link;
            }
        }
        return null;
    }

    /**
     * 1.43.x: sets a property on an existing dataset (located by name in
     * {@code Schema.getDataSets()}). Common props: query, dataSource,
     * objectName, name, autoFillAvailableFields.
     */
    private Object doSetDataSetProperty(Map<String, String> params, EObject schema)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String property = required(params, "property"); //$NON-NLS-1$
        String value = JsonUtils.extractStringArgument(params, "value"); //$NON-NLS-1$
        EObject dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(dataSet, property, value);
        return "dataset '" + dataSetName + "' property '" + property + "' set"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Row 35: replaces the ENTIRE query text of an existing Query dataset
     * (located by name in {@code Schema.getDataSets()}). Unlike the token-splice
     * {@code add_query_field} / {@code add_query_condition} heuristics - which
     * reject multi-statement and UNION queries - this sets the whole {@code query}
     * string, so batch queries (temp tables) and UNION sections are supported.
     * The {@code queryText} is Xtext-validated up front (see
     * {@link #preflightValidate}), identical to {@code add_dataset}. Only Query
     * datasets carry a {@code query} feature; a Union / Object dataset has no
     * {@code setQuery} setter, so {@link BmDcsHelper#setProperty} returns a
     * "not found" message that is surfaced as a clear, purpose-built error.
     */
    private Object doSetDataSetQuery(Map<String, String> params, EObject schema)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String queryText = required(params, "queryText"); //$NON-NLS-1$
        EObject dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        String setErr = BmDcsHelper.setProperty(dataSet, "query", queryText); //$NON-NLS-1$
        if (setErr != null)
        {
            // A Union / Object dataset lacks a `query` setter -> setProperty
            // returns "Property 'query' not found on <class>". Give the caller a
            // reason instead of the raw reflection message.
            throw new RuntimeException("Cannot set query on dataset '" + dataSetName //$NON-NLS-1$
                + "' (" + dataSet.eClass().getName() + "): only a Query dataset carries " //$NON-NLS-1$ //$NON-NLS-2$
                + "a query text. For a Union dataset edit its item datasets; an Object " //$NON-NLS-1$
                + "dataset has no query. [" + setErr + "]"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "dataset '" + dataSetName + "' query replaced (" + queryText.length() //$NON-NLS-1$ //$NON-NLS-2$
            + " chars)"; //$NON-NLS-1$
    }

    /**
     * Removes a field from a dataset, located by field path ({@code getField} /
     * {@code getDataPath}) inside {@code DataSet.getFields()}.
     * <p>
     * When {@code reportAffectedSettings} is omitted or true, the answer lists the settings that
     * still reference the field. Those settings are left as they are.
     * </p>
     *
     * @param params the dataset name, the field name, and {@code reportAffectedSettings} (default
     *            true)
     * @param schema the schema root
     * @return the field that was removed
     */
    private Object doRemoveDataSetField(Map<String, String> params, EObject schema)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String name = required(params, "name"); //$NON-NLS-1$
        EObject dataSet = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (dataSet == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        EList<EObject> fields = BmDcsHelper.getEObjectList(dataSet, "getFields"); //$NON-NLS-1$
        if (fields == null)
        {
            throw new RuntimeException("DataSet.getFields() not available"); //$NON-NLS-1$
        }
        EObject toRemove = null;
        for (EObject f : fields)
        {
            Object fld = invokeGetter(f, "getField"); //$NON-NLS-1$
            if (fld == null)
            {
                fld = invokeGetter(f, "getDataPath"); //$NON-NLS-1$
            }
            if (fld != null && name.equalsIgnoreCase(fld.toString()))
            {
                toRemove = f;
                break;
            }
        }
        if (toRemove == null)
        {
            throw notFoundTag(dataSetName + "." + name, "dataSetField"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<String> paths = new ArrayList<>();
        addFieldPaths(dataSetName, toRemove, paths);
        addFieldPath(dataSetName, name, paths);
        recordAffectedSettings(params, schema, paths, Collections.<String>emptyList(),
            Collections.<String>emptyList());
        fields.remove(toRemove);
        return "dataset field '" + dataSetName + "." + name + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x: updates an existing calculated field (located by {@code dataPath}
     * in {@code Schema.getCalculatedFields()}). Optionally sets expression and
     * title.
     */
    private Object doSetCalculatedField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EObject field = findByDataPath(schema, "getCalculatedFields", name); //$NON-NLS-1$
        if (field == null)
        {
            throw notFoundTag(name, "calculatedField"); //$NON-NLS-1$
        }
        String expression = JsonUtils.extractStringArgument(params, "expression"); //$NON-NLS-1$
        if (expression != null && !expression.isEmpty())
        {
            BmDcsHelper.setProperty(field, "expression", expression); //$NON-NLS-1$
        }
        setPresentationProperty(field, "title", JsonUtils.extractStringArgument(params, "title")); //$NON-NLS-1$ //$NON-NLS-2$
        return "calculated field '" + name + "' updated"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Removes a calculated field by {@code dataPath} from {@code Schema.getCalculatedFields()}.
     * <p>
     * When {@code reportAffectedSettings} is omitted or true, the answer lists the settings that
     * still reference the field's data path. A formula is a reference only when it is itself a
     * field path. The settings are left as they are.
     * </p>
     *
     * @param params the data path, and {@code reportAffectedSettings} (default true)
     * @param schema the schema root
     * @return the field that was removed
     */
    private Object doRemoveCalculatedField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> calc = BmDcsHelper.getEObjectList(schema, "getCalculatedFields"); //$NON-NLS-1$
        if (calc == null)
        {
            throw new RuntimeException("Schema.getCalculatedFields() not available"); //$NON-NLS-1$
        }
        EObject field = findByDataPath(schema, "getCalculatedFields", name); //$NON-NLS-1$
        if (field == null)
        {
            throw notFoundTag(name, "calculatedField"); //$NON-NLS-1$
        }
        List<String> paths = new ArrayList<>();
        addFieldPaths(null, field, paths);
        addExpressionPath(textOfGetter(invokeGetter(field, "getExpression")), paths); //$NON-NLS-1$
        addFieldPath(null, name, paths);
        recordAffectedSettings(params, schema, paths, Collections.<String>emptyList(),
            Collections.<String>emptyList());
        calc.remove(field);
        return "calculated field '" + name + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x: updates an existing total field (located by {@code dataPath} in
     * {@code Schema.getTotalFields()}). Optionally sets a new expression.
     */
    private Object doSetTotalField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EObject field = findByDataPath(schema, "getTotalFields", name); //$NON-NLS-1$
        if (field == null)
        {
            throw notFoundTag(name, "totalField"); //$NON-NLS-1$
        }
        String expression = JsonUtils.extractStringArgument(params, "expression"); //$NON-NLS-1$
        if (expression != null && !expression.isEmpty())
        {
            BmDcsHelper.setProperty(field, "expression", expression); //$NON-NLS-1$
        }
        return "total field '" + name + "' updated"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Removes a total field by {@code dataPath} from {@code Schema.getTotalFields()}.
     * <p>
     * When {@code reportAffectedSettings} is omitted or true, the answer lists the settings that
     * still reference the field's data path. An aggregate expression is not a field path. The
     * settings are left as they are.
     * </p>
     *
     * @param params the data path, and {@code reportAffectedSettings} (default true)
     * @param schema the schema root
     * @return the field that was removed
     */
    private Object doRemoveTotalField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> totals = BmDcsHelper.getEObjectList(schema, "getTotalFields"); //$NON-NLS-1$
        if (totals == null)
        {
            throw new RuntimeException("Schema.getTotalFields() not available"); //$NON-NLS-1$
        }
        EObject field = findByDataPath(schema, "getTotalFields", name); //$NON-NLS-1$
        if (field == null)
        {
            throw notFoundTag(name, "totalField"); //$NON-NLS-1$
        }
        List<String> paths = new ArrayList<>();
        addFieldPaths(null, field, paths);
        addExpressionPath(textOfGetter(invokeGetter(field, "getExpression")), paths); //$NON-NLS-1$
        addFieldPath(null, name, paths);
        recordAffectedSettings(params, schema, paths, Collections.<String>emptyList(),
            Collections.<String>emptyList());
        totals.remove(field);
        return "total field '" + name + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x: locates a calculated/total field by {@code dataPath} in the
     * named schema collection.
     */
    private EObject findByDataPath(EObject schema, String getter, String dataPath)
    {
        EList<EObject> list = BmDcsHelper.getEObjectList(schema, getter);
        if (list == null)
        {
            return null;
        }
        for (EObject field : list)
        {
            Object dp = invokeGetter(field, "getDataPath"); //$NON-NLS-1$
            if (dp != null && dataPath.equalsIgnoreCase(dp.toString()))
            {
                return field;
            }
        }
        return null;
    }

    /**
     * 1.43.x: clears all selected fields from
     * {@code Settings.getSelection().getItems()}.
     */
    private Object doClearSettingsSelectedFields(Map<String, String> params, EObject schema)
    {
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object selection = invokeGetter(settings, "getSelection"); //$NON-NLS-1$
        if (selection == null)
        {
            throw new RuntimeException("DefaultSettings.getSelection() not available"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(selection, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Selection.getItems() not available"); //$NON-NLS-1$
        }
        int cleared = items.size();
        items.clear();
        return cleared + " selected field(s) cleared"; //$NON-NLS-1$
    }

    /**
     * 1.43.x: removes a single filter item from
     * {@code Settings.getFilter().getItems()}, by {@code index} or by
     * {@code field} (matched via {@code getLeft} / {@code getField} path).
     */
    private Object doRemoveSettingsFilter(Map<String, String> params, EObject schema)
    {
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object filter = invokeGetter(settings, "getFilter"); //$NON-NLS-1$
        if (filter == null)
        {
            throw new RuntimeException("DefaultSettings.getFilter() not available"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(filter, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Filter.getItems() not available"); //$NON-NLS-1$
        }
        return removeByIndexOrField(items, params, "filterItem"); //$NON-NLS-1$
    }

    /**
     * 1.43.x: removes a single order item from
     * {@code Settings.getOrder().getItems()}, by {@code index} or by
     * {@code field} (matched via {@code getField} path).
     */
    private Object doRemoveSettingsOrder(Map<String, String> params, EObject schema)
    {
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        Object order = invokeGetter(settings, "getOrder"); //$NON-NLS-1$
        if (order == null)
        {
            throw new RuntimeException("DefaultSettings.getOrder() not available"); //$NON-NLS-1$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(order, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Order.getItems() not available"); //$NON-NLS-1$
        }
        return removeByIndexOrField(items, params, "orderItem"); //$NON-NLS-1$
    }

    /**
     * 1.43.x: shared remove-from-settings-collection logic. Removes by
     * {@code index} (preferred when present) or by {@code field} matched
     * against the item's {@code getLeft} / {@code getField} path. Requires one.
     */
    private Object removeByIndexOrField(EList<EObject> items, Map<String, String> params,
        String kind)
    {
        Integer index = JsonUtils.extractIntegerArgument(params, "index"); //$NON-NLS-1$
        String field = JsonUtils.extractStringArgument(params, "field"); //$NON-NLS-1$
        if (index != null)
        {
            int idx = index.intValue();
            if (idx < 0 || idx >= items.size())
            {
                throw new RuntimeException("index out of range (size=" + items.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            items.remove(idx);
            return kind + " at index " + idx + " removed"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (field != null && !field.isEmpty())
        {
            EObject toRemove = null;
            for (EObject it : items)
            {
                Object fld = invokeGetter(it, "getLeft"); //$NON-NLS-1$
                if (fld == null)
                {
                    fld = invokeGetter(it, "getField"); //$NON-NLS-1$
                }
                String fp = fieldPathOf(fld);
                if (fp != null && field.equalsIgnoreCase(fp))
                {
                    toRemove = it;
                    break;
                }
            }
            if (toRemove == null)
            {
                throw notFoundTag(field, kind);
            }
            items.remove(toRemove);
            return kind + " for field '" + field + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        throw new RuntimeException("Provide index=<int> or field=<path> to remove a " + kind); //$NON-NLS-1$
    }

    /**
     * 1.43.x: sets the {@code viewMode} (Auto / Normal / QuickAccess /
     * Inaccessible) on a settings item, scoped by {@code container}
     * (selection / filter / order) and {@code index}.
     */
    private Object doSetSettingsItemUserMode(Map<String, String> params, EObject schema)
    {
        String container = required(params, "container"); //$NON-NLS-1$
        String viewMode = required(params, "viewMode"); //$NON-NLS-1$
        Integer index = JsonUtils.extractIntegerArgument(params, "index"); //$NON-NLS-1$
        if (index == null)
        {
            throw new RuntimeException("index is required (0-based item index)"); //$NON-NLS-1$
        }
        Object settings = settingsToWorkOn(schema, params);
        if (settings == null)
        {
            throw new RuntimeException("Could not create DefaultSettings on schema"); //$NON-NLS-1$
        }
        String getter;
        switch (container.toLowerCase())
        {
            case "selection": //$NON-NLS-1$
                getter = "getSelection"; //$NON-NLS-1$
                break;
            case "filter": //$NON-NLS-1$
                getter = "getFilter"; //$NON-NLS-1$
                break;
            case "order": //$NON-NLS-1$
                getter = "getOrder"; //$NON-NLS-1$
                break;
            default:
                throw new RuntimeException(
                    "container must be one of: selection, filter, order"); //$NON-NLS-1$
        }
        Object containerObj = invokeGetter(settings, getter);
        if (containerObj == null)
        {
            throw new RuntimeException("DefaultSettings." + getter + "() not available"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(containerObj, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException(container + ".getItems() not available"); //$NON-NLS-1$
        }
        int idx = index.intValue();
        if (idx < 0 || idx >= items.size())
        {
            throw new RuntimeException("index out of range (size=" + items.size() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BmDcsHelper.setProperty(items.get(idx), "viewMode", viewMode); //$NON-NLS-1$
        return container + " item [" + idx + "] viewMode set to " + viewMode; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x: removes a settings variant by name from
     * {@code Schema.getSettingsVariants()}.
     */
    private Object doRemoveSettingsVariant(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        if (variants == null)
        {
            throw new RuntimeException("Schema.getSettingsVariants() not available"); //$NON-NLS-1$
        }
        EObject toRemove = null;
        for (EObject v : variants)
        {
            Object n = invokeGetter(v, "getName"); //$NON-NLS-1$
            if (n != null && name.equalsIgnoreCase(n.toString()))
            {
                toRemove = v;
                break;
            }
        }
        if (toRemove == null)
        {
            throw notFoundTag(name, "settingsVariant"); //$NON-NLS-1$
        }
        variants.remove(toRemove);
        return "settings variant '" + name + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x DCS batch 4a: clones an existing settings variant. Copies the
     * source variant's whole {@code DataCompositionSettings} tree (via
     * {@code EcoreUtil.copy}) into a new variant carrying the supplied
     * {@code name} / {@code presentation}, appended to
     * {@code Schema.getSettingsVariants()}. Idempotent: a duplicate target name
     * surfaces {@code alreadyExists}; a missing source surfaces {@code notFound}.
     */
    private Object doCloneSettingsVariant(Map<String, String> params, EObject schema)
    {
        String sourceName = required(params, "sourceName"); //$NON-NLS-1$
        String name = required(params, "name"); //$NON-NLS-1$
        String presentation = JsonUtils.extractStringArgument(params, "presentation"); //$NON-NLS-1$
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        if (variants == null)
        {
            throw new RuntimeException("Schema.getSettingsVariants() not available"); //$NON-NLS-1$
        }
        EObject src = null;
        for (EObject v : variants)
        {
            Object n = invokeGetter(v, "getName"); //$NON-NLS-1$
            if (n != null && sourceName.equalsIgnoreCase(n.toString()))
            {
                src = v;
            }
            if (n != null && name.equalsIgnoreCase(n.toString()))
            {
                throw alreadyExistsTag(name, "settingsVariant"); //$NON-NLS-1$
            }
        }
        if (src == null)
        {
            throw notFoundTag(sourceName, "settingsVariant"); //$NON-NLS-1$
        }
        Object clone = BmDcsHelper.createElement("createSettingsVariant"); //$NON-NLS-1$
        if (clone == null)
        {
            throw factoryMissingTag("createSettingsVariant"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(clone, "name", name); //$NON-NLS-1$
        setPresentationProperty(clone, "presentation", presentation != null ? presentation : name); //$NON-NLS-1$
        // Deep-copy the source variant's settings tree so the clone opens with the
        // same groupings / filters / order rather than an empty/invalid variant.
        Object copied = org.eclipse.emf.ecore.util.EcoreUtil
            .copy((org.eclipse.emf.ecore.EObject) invokeGetter(src, "getSettings")); //$NON-NLS-1$
        if (copied != null)
        {
            BmDcsHelper.setProperty(clone, "settings", copied); //$NON-NLS-1$
            noteSettingsWritten(copied, name);
        }
        variants.add((EObject) clone);
        return "settings variant '" + name + "' cloned from '" + sourceName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x: renames an existing settings variant (and its presentation when
     * given). Idempotent guards: missing source -> {@code notFound}; the target
     * name already used by another variant -> {@code alreadyExists}.
     */
    private Object doRenameSettingsVariant(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String newName = required(params, "newName"); //$NON-NLS-1$
        String presentation = JsonUtils.extractStringArgument(params, "presentation"); //$NON-NLS-1$
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        if (variants == null)
        {
            throw new RuntimeException("Schema.getSettingsVariants() not available"); //$NON-NLS-1$
        }
        EObject target = null;
        for (EObject v : variants)
        {
            Object n = invokeGetter(v, "getName"); //$NON-NLS-1$
            String vn = n != null ? n.toString() : ""; //$NON-NLS-1$
            if (name.equalsIgnoreCase(vn))
            {
                target = v;
            }
            else if (newName.equalsIgnoreCase(vn))
            {
                throw alreadyExistsTag(newName, "settingsVariant"); //$NON-NLS-1$
            }
        }
        if (target == null)
        {
            throw notFoundTag(name, "settingsVariant"); //$NON-NLS-1$
        }
        BmDcsHelper.setProperty(target, "name", newName); //$NON-NLS-1$
        if (presentation != null && !presentation.isEmpty())
        {
            setPresentationProperty(target, "presentation", presentation); //$NON-NLS-1$
        }
        return "settings variant '" + name + "' renamed to '" + newName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x: removes a user field ({@code DataCompositionUserFieldExpression}) by
     * its dataPath/name from the {@code getUserFields()} of the settings variant the call
     * names, or of the schema's only variant.
     * Read-only access (does not create the container); missing -> {@code notFound}.
     */
    private Object doRemoveUserField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        Object settings = settingsToWorkOn(schema, params);
        Object userFieldsContainer =
            settings != null ? invokeGetter(settings, "getUserFields") : null; //$NON-NLS-1$
        EList<EObject> items = userFieldsContainer != null
            ? BmDcsHelper.getEObjectList(userFieldsContainer, "getItems") : null; //$NON-NLS-1$
        if (items == null || items.isEmpty())
        {
            throw notFoundTag(name, "userField"); //$NON-NLS-1$
        }
        EObject toRemove = null;
        for (EObject existing : items)
        {
            Object dp = invokeGetter(existing, "getDataPath"); //$NON-NLS-1$
            if (dp != null && name.equalsIgnoreCase(dp.toString()))
            {
                toRemove = existing;
                break;
            }
        }
        if (toRemove == null)
        {
            throw notFoundTag(name, "userField"); //$NON-NLS-1$
        }
        items.remove(toRemove);
        return "user field '" + name + "' removed"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x: updates an existing user field's expression and/or title (the
     * symmetric update for add_user_field / remove_user_field). Read-only access
     * to the same variant's user fields; missing -> {@code notFound}.
     */
    private Object doSetUserField(Map<String, String> params, EObject schema)
    {
        String name = required(params, "name"); //$NON-NLS-1$
        String expression = JsonUtils.extractStringArgument(params, "expression"); //$NON-NLS-1$
        String title = JsonUtils.extractStringArgument(params, "title"); //$NON-NLS-1$
        if ((expression == null || expression.isEmpty()) && title == null)
        {
            throw new RuntimeException("set_user_field: pass expression and/or title to update"); //$NON-NLS-1$
        }
        Object settings = settingsToWorkOn(schema, params);
        Object userFieldsContainer =
            settings != null ? invokeGetter(settings, "getUserFields") : null; //$NON-NLS-1$
        EList<EObject> items = userFieldsContainer != null
            ? BmDcsHelper.getEObjectList(userFieldsContainer, "getItems") : null; //$NON-NLS-1$
        if (items == null || items.isEmpty())
        {
            throw notFoundTag(name, "userField"); //$NON-NLS-1$
        }
        EObject target = null;
        for (EObject existing : items)
        {
            Object dp = invokeGetter(existing, "getDataPath"); //$NON-NLS-1$
            if (dp != null && name.equalsIgnoreCase(dp.toString()))
            {
                target = existing;
                break;
            }
        }
        if (target == null)
        {
            throw notFoundTag(name, "userField"); //$NON-NLS-1$
        }
        if (expression != null && !expression.isEmpty())
        {
            BmDcsHelper.setProperty(target, "detailExpression", expression); //$NON-NLS-1$
        }
        if (title != null)
        {
            setPresentationProperty(target, "title", title); //$NON-NLS-1$
        }
        return "user field '" + name + "' updated"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    // -----------------------------------------------------------------------
    // 1.43.x DCS batch 4b: heuristic query editing (text-splice) handlers
    // -----------------------------------------------------------------------

    /**
     * 1.43.x batch 4b: appends a field to the SELECT list of a dataset's query.
     * Inserts {@code ",\n\t<field>"} immediately before the first top-level
     * FROM/ИЗ. The edit is purely lexical (token-splice); the resulting query is
     * mandatorily re-validated via {@link QlValidator} before it is written, and
     * multi-statement / UNION queries are rejected up front.
     */
    private Object doAddQueryField(Map<String, String> params, EObject schema, IProject project)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String field = required(params, "field"); //$NON-NLS-1$
        EObject ds = resolveQueryDataSet(schema, dataSetName);
        String query = currentQuery(ds, dataSetName);
        gateMultiStatement(query);
        boolean english = isEnglishQuery(query);
        int fromIdx = indexOfKeyword(query, english ? "FROM" : "ИЗ"); //$NON-NLS-1$ //$NON-NLS-2$
        if (fromIdx < 0)
        {
            // No FROM clause - append to the end of the (single) SELECT list.
            fromIdx = query.length();
        }
        String spliced = query.substring(0, fromIdx) + ",\n\t" + field + "\n" //$NON-NLS-1$ //$NON-NLS-2$
            + query.substring(fromIdx);
        validateAndSetQuery(ds, dataSetName, spliced, project);
        return "query field '" + field + "' added to dataset '" + dataSetName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x batch 4b: removes a field token (with one adjacent comma) from the
     * SELECT..FROM region of a dataset's query. The match is exact on the field
     * token; a missing field surfaces {@code notFound}. Mandatorily re-validated
     * before write; multi-statement / UNION queries rejected.
     */
    private Object doRemoveQueryField(Map<String, String> params, EObject schema, IProject project)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String field = required(params, "field"); //$NON-NLS-1$
        EObject ds = resolveQueryDataSet(schema, dataSetName);
        String query = currentQuery(ds, dataSetName);
        gateMultiStatement(query);
        boolean english = isEnglishQuery(query);
        int selectIdx = indexOfKeyword(query, english ? "SELECT" : "ВЫБРАТЬ"); //$NON-NLS-1$ //$NON-NLS-2$
        int fromIdx = indexOfKeyword(query, english ? "FROM" : "ИЗ"); //$NON-NLS-1$ //$NON-NLS-2$
        int regionStart = selectIdx >= 0 ? selectIdx : 0;
        int regionEnd = fromIdx >= 0 ? fromIdx : query.length();
        String region = query.substring(regionStart, regionEnd);
        boolean present = indexOfKeyword(region, field) >= 0;
        String newRegion = removeFieldToken(region, field);
        if (newRegion == null)
        {
            if (present)
            {
                // Found but not removable: it is the only field in the SELECT list,
                // and removing it would yield an invalid query. Report the real
                // cause instead of a misleading notFound.
                throw new RuntimeException("Cannot remove '" + field //$NON-NLS-1$
                    + "': it is the only field in the SELECT list. Rewrite the query via " //$NON-NLS-1$
                    + "set_data_set_property property=query."); //$NON-NLS-1$
            }
            throw notFoundTag(field, "queryField"); //$NON-NLS-1$
        }
        String spliced = query.substring(0, regionStart) + newRegion
            + query.substring(regionEnd);
        validateAndSetQuery(ds, dataSetName, spliced, project);
        return "query field '" + field + "' removed from dataset '" + dataSetName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * 1.43.x batch 4b: adds a condition to a dataset's query. When a WHERE/ГДЕ
     * already exists, the condition is appended as {@code "\n\tAND (<cond>)"}
     * right before the first of GROUP BY / ORDER BY / totals (or at end). When no
     * WHERE/ГДЕ exists, a new {@code "\nГДЕ <cond>"} (or {@code WHERE} for English)
     * is inserted after the FROM clause and before any GROUP/ORDER/totals.
     * Mandatorily re-validated before write; multi-statement / UNION rejected.
     */
    private Object doAddQueryCondition(Map<String, String> params, EObject schema, IProject project)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String condition = required(params, "condition"); //$NON-NLS-1$
        EObject ds = resolveQueryDataSet(schema, dataSetName);
        String query = currentQuery(ds, dataSetName);
        gateMultiStatement(query);
        boolean english = isEnglishQuery(query);
        int whereIdx = indexOfKeyword(query, english ? "WHERE" : "ГДЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        // The tail clauses that must stay AFTER the inserted condition.
        int tailIdx = firstTailClause(query, english);
        String spliced;
        if (whereIdx >= 0)
        {
            // Insert "AND (cond)" right before the tail (GROUP/ORDER/totals) or at end.
            int insertAt = tailIdx >= 0 ? tailIdx : query.length();
            spliced = query.substring(0, insertAt) + "\n\tAND (" + condition + ")\n" //$NON-NLS-1$ //$NON-NLS-2$
                + query.substring(insertAt);
        }
        else
        {
            // No WHERE yet: place a fresh WHERE/ГДЕ after FROM, before tail clauses.
            int fromIdx = indexOfKeyword(query, english ? "FROM" : "ИЗ"); //$NON-NLS-1$ //$NON-NLS-2$
            int insertAt;
            if (tailIdx >= 0)
            {
                insertAt = tailIdx;
            }
            else
            {
                insertAt = query.length();
            }
            // Guard: a WHERE must come after FROM. If FROM is missing the query is
            // unusual for a splice - validation below will catch any breakage.
            if (fromIdx >= 0 && insertAt < fromIdx)
            {
                insertAt = query.length();
            }
            String keyword = english ? "WHERE" : "ГДЕ"; //$NON-NLS-1$ //$NON-NLS-2$
            spliced = query.substring(0, insertAt) + "\n" + keyword + " " + condition + "\n" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + query.substring(insertAt);
        }
        validateAndSetQuery(ds, dataSetName, spliced, project);
        return "query condition added to dataset '" + dataSetName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x L1 CRUD-symmetry: removes a condition from a dataset's query
     * WHERE/ГДЕ clause - the inverse of {@link #doAddQueryCondition}. The
     * {@code condition} is matched either parenthesised (the form
     * add_query_condition writes, {@code "AND (cond)"}) or bare, dropped together
     * with one adjacent AND/И connector; the whole WHERE/ГДЕ clause is removed
     * when it held the sole condition. Conservative: an unmatched condition (e.g.
     * whitespace differs) yields {@code notFound} rather than a wrong removal, and
     * the result is MANDATORILY re-validated before write (a bad splice is
     * rejected, never written). Multi-statement / UNION rejected. (Like
     * add_query_condition, a tail-clause keyword - ORDER BY / GROUP BY - inside a
     * subquery can truncate the scanned WHERE region, so the condition is then
     * reported notFound rather than mis-spliced; edit such queries via
     * set_data_set_property property=query.)
     */
    private Object doRemoveQueryCondition(Map<String, String> params, EObject schema, IProject project)
    {
        String dataSetName = required(params, "dataSetName"); //$NON-NLS-1$
        String condition = required(params, "condition"); //$NON-NLS-1$
        EObject ds = resolveQueryDataSet(schema, dataSetName);
        String query = currentQuery(ds, dataSetName);
        gateMultiStatement(query);
        boolean english = isEnglishQuery(query);
        int whereIdx = indexOfKeyword(query, english ? "WHERE" : "ГДЕ"); //$NON-NLS-1$ //$NON-NLS-2$
        if (whereIdx < 0)
        {
            throw notFoundTag(condition, "queryCondition"); //$NON-NLS-1$
        }
        int tailIdx = firstTailClause(query, english);
        int whereEnd = (tailIdx > whereIdx) ? tailIdx : query.length();
        String whereRegion = query.substring(whereIdx, whereEnd);
        String newWhere = removeConditionToken(whereRegion, condition, english);
        if (newWhere == null)
        {
            throw notFoundTag(condition, "queryCondition"); //$NON-NLS-1$
        }
        String spliced = query.substring(0, whereIdx) + newWhere + query.substring(whereEnd);
        validateAndSetQuery(ds, dataSetName, spliced, project);
        return "query condition removed from dataset '" + dataSetName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Removes one condition from a WHERE/ГДЕ region.
     * <p>
     * The condition is matched parenthesised, the form {@code add_query_condition} writes, or
     * bare. What is dropped with it is the connector touching it - AND, И, OR or ИЛИ - and nothing
     * further away. A condition that sits between AND and OR is refused, and the refusal quotes
     * the region, because either connector that survived would change what the clause means. The
     * whole clause is dropped only when the condition was the only one. Returns {@code null} when
     * the condition text is absent. The region must start at the WHERE/ГДЕ keyword.
     * </p>
     *
     * @param whereRegion the region, starting at the keyword
     * @param condition the condition text to drop
     * @param english whether the keyword is WHERE rather than ГДЕ
     * @return the rewritten region, or <code>null</code> when the condition is not there
     */
    private static String removeConditionToken(String whereRegion, String condition, boolean english)
    {
        String kw = english ? "WHERE" : "ГДЕ"; //$NON-NLS-1$ //$NON-NLS-2$
        int kwIdx = indexOfKeyword(whereRegion, kw);
        if (kwIdx < 0)
        {
            return null;
        }
        int bodyStart = kwIdx + kw.length();
        String body = whereRegion.substring(bodyStart);
        String cond = condition.trim();
        // Prefer the parenthesised form add_query_condition writes ("(cond)") -
        // its surrounding "(" / ")" make it inherently word-bounded.
        int at = body.indexOf("(" + cond + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        int matchLen = cond.length() + 2;
        if (at < 0)
        {
            // Bare (non-parenthesised) fallback for hand-written conditions.
            // REQUIRE word boundaries: a bare cond "A>1" must NOT match inside
            // "A>10" - that splice would stay valid SQL, pass re-validation and
            // silently corrupt the query. Fail-closed to notFound otherwise.
            int bare = body.indexOf(cond);
            if (bare >= 0
                && (bare == 0 || !isWordChar(body.charAt(bare - 1)))
                && (bare + cond.length() >= body.length()
                    || !isWordChar(body.charAt(bare + cond.length()))))
            {
                at = bare;
                matchLen = cond.length();
            }
        }
        if (at < 0)
        {
            return null;
        }
        int matchEnd = at + matchLen;
        QueryConnector before = connectorTouching(body, at, true);
        QueryConnector after = connectorTouching(body, matchEnd, false);
        if (before != null && after != null && before.or != after.or)
        {
            throw new RuntimeException(
                "refusing to remove a condition that sits between AND and OR: " //$NON-NLS-1$
                    + whereRegion.trim());
        }
        String newBody;
        if (before != null)
        {
            newBody = body.substring(0, before.start) + body.substring(matchEnd);
        }
        else if (after != null)
        {
            newBody = body.substring(0, at) + body.substring(after.end);
        }
        else
        {
            // Sole condition - drop the entire WHERE/ГДЕ clause.
            return whereRegion.substring(0, kwIdx);
        }
        if (newBody.trim().isEmpty())
        {
            return whereRegion.substring(0, kwIdx);
        }
        return (whereRegion.substring(0, bodyStart) + newBody).trim();
    }

    /**
     * One AND/OR connector in a WHERE body, and whether it is the OR kind.
     */
    private static final class QueryConnector
    {
        /** Index of the connector's first character. */
        final int start;

        /** Index just past the connector. */
        final int end;

        /** Whether the connector is OR or ИЛИ rather than AND or И. */
        final boolean or;

        /**
         * @param start index of the first character
         * @param end index just past the connector
         * @param or whether this is the OR kind
         */
        QueryConnector(int start, int end, boolean or)
        {
            this.start = start;
            this.end = end;
            this.or = or;
        }
    }

    /** Connectors, longest first, so ИЛИ is not read as И. */
    private static final String[] QUERY_CONNECTORS = {"AND", "OR", "ИЛИ", "И"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * The connector touching a condition, with only whitespace between them.
     *
     * @param body the WHERE body, without the keyword
     * @param edge the condition's boundary
     * @param lookBefore <code>true</code> to look to the left of the edge
     * @return the connector, or <code>null</code> when none touches the edge
     */
    private static QueryConnector connectorTouching(String body, int edge, boolean lookBefore)
    {
        if (lookBefore)
        {
            int end = edge;
            while (end > 0 && Character.isWhitespace(body.charAt(end - 1)))
            {
                end--;
            }
            return connectorEndingAt(body, end);
        }
        int start = edge;
        while (start < body.length() && Character.isWhitespace(body.charAt(start)))
        {
            start++;
        }
        return connectorStartingAt(body, start);
    }

    /**
     * A connector whose last character is {@code end}, or <code>null</code>.
     *
     * @param body the WHERE body
     * @param end index just past the candidate
     * @return the connector
     */
    private static QueryConnector connectorEndingAt(String body, int end)
    {
        for (String word : QUERY_CONNECTORS)
        {
            int start = end - word.length();
            if (start >= 0 && connectorAt(body, start, word))
            {
                return new QueryConnector(start, end, isOrConnector(word));
            }
        }
        return null;
    }

    /**
     * A connector whose first character is {@code start}, or <code>null</code>.
     *
     * @param body the WHERE body
     * @param start index of the candidate
     * @return the connector
     */
    private static QueryConnector connectorStartingAt(String body, int start)
    {
        for (String word : QUERY_CONNECTORS)
        {
            if (connectorAt(body, start, word))
            {
                return new QueryConnector(start, start + word.length(), isOrConnector(word));
            }
        }
        return null;
    }

    /**
     * Whether {@code word} stands at {@code start} on a word boundary.
     *
     * @param body the WHERE body
     * @param start index to test
     * @param word the connector, in either case
     * @return <code>true</code> when the word stands there and is not part of a longer word
     */
    private static boolean connectorAt(String body, int start, String word)
    {
        int end = start + word.length();
        if (start < 0 || end > body.length())
        {
            return false;
        }
        if (!body.regionMatches(true, start, word, 0, word.length()))
        {
            return false;
        }
        if (start > 0 && isWordChar(body.charAt(start - 1)))
        {
            return false;
        }
        return end >= body.length() || !isWordChar(body.charAt(end));
    }

    /**
     * Whether a connector word is the OR kind.
     *
     * @param word AND, OR, И or ИЛИ, in either case
     * @return <code>true</code> for OR and ИЛИ
     */
    private static boolean isOrConnector(String word)
    {
        return "OR".equalsIgnoreCase(word) || "ИЛИ".equalsIgnoreCase(word); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * 1.43.x batch 4b: resolves a {@code DataSetQuery} by name; throws
     * {@code notFound} when absent.
     */
    private EObject resolveQueryDataSet(EObject schema, String dataSetName)
    {
        EObject ds = BmDcsHelper.findByNameInList(schema, "getDataSets", dataSetName); //$NON-NLS-1$
        if (ds == null)
        {
            throw notFoundTag(dataSetName, "dataSet"); //$NON-NLS-1$
        }
        return ds;
    }

    /**
     * 1.43.x batch 4b: reads the dataset's {@code getQuery()} text; throws when
     * the dataset has no query (e.g. an Object/Union dataset).
     */
    private String currentQuery(EObject ds, String dataSetName)
    {
        Object q = invokeGetter(ds, "getQuery"); //$NON-NLS-1$
        if (q == null || q.toString().trim().isEmpty())
        {
            throw new RuntimeException("dataset '" + dataSetName //$NON-NLS-1$
                + "' has no query text (heuristic query editing needs a Query dataset)"); //$NON-NLS-1$
        }
        return q.toString();
    }

    /**
     * 1.43.x batch 4b: detects whether a query is written in English keywords
     * (SELECT ...) vs Russian (ВЫБРАТЬ ...). Decides by the first recognised
     * leading keyword; defaults to Russian (the platform default).
     */
    private boolean isEnglishQuery(String query)
    {
        String trimmed = query == null ? "" : query.trim().toUpperCase(); //$NON-NLS-1$
        if (trimmed.startsWith("SELECT")) //$NON-NLS-1$
        {
            return true;
        }
        if (trimmed.startsWith("ВЫБРАТЬ")) //$NON-NLS-1$
        {
            return false;
        }
        // Fall back to whichever keyword set appears - English SELECT presence
        // anywhere is a strong signal; otherwise Russian.
        return indexOfKeyword(query, "SELECT") >= 0 //$NON-NLS-1$
            && indexOfKeyword(query, "ВЫБРАТЬ") < 0; //$NON-NLS-1$
    }

    /**
     * 1.43.x batch 4b: GATE - rejects queries that token-splice cannot safely
     * edit: more than one top-level SELECT/ВЫБРАТЬ, or any ОБЪЕДИНИТЬ / UNION.
     * Throws a {@code multiStatementUnsupported}-tagged block.
     */
    private void gateMultiStatement(String query)
    {
        String upper = query.toUpperCase();
        boolean union = countKeyword(query, "ОБЪЕДИНИТЬ") > 0 //$NON-NLS-1$
            || countKeyword(query, "UNION") > 0; //$NON-NLS-1$
        int selectCount = countKeyword(query, "ВЫБРАТЬ") + countKeyword(query, "SELECT"); //$NON-NLS-1$ //$NON-NLS-2$
        if (union || selectCount > 1)
        {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("selectCount", selectCount); //$NON-NLS-1$
            data.put("hasUnion", union); //$NON-NLS-1$
            throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                "query has multiple SELECT statements or UNION - " //$NON-NLS-1$
                    + "heuristic token-splice is unsafe here", //$NON-NLS-1$
                "Edit the query text directly (set_data_set_property property=query) " //$NON-NLS-1$
                    + "for multi-statement / UNION queries.", //$NON-NLS-1$
                new MetadataGuards.ErrorTag(ErrorTags.MULTI_STATEMENT_UNSUPPORTED.wire(), data)));
        }
        // 'upper' retained for clarity / potential future checks
        if (upper.isEmpty())
        {
            throw new RuntimeException("query is empty"); //$NON-NLS-1$
        }
    }

    /**
     * 1.43.x batch 4b: MANDATORY post-splice validation. Re-validates the
     * spliced query via {@link QlValidator}; on any error the query is NOT
     * written and a {@code queryValidation}-tagged block is thrown. On success
     * the new query is set on the dataset.
     */
    private void validateAndSetQuery(EObject ds, String dataSetName, String newQuery,
        IProject project)
    {
        QlValidator.ValidationResult vr = QlValidator.validateQueryText(project, newQuery, true);
        if (vr.unconfirmed)
        {
            // This one deliberately writes when validation is UNAVAILABLE - an EDT without query
            // support would otherwise block every splice. Unconfirmed is the other thing: checking
            // was possible and did not settle, so the splice waits.
            Map<String, Object> unsettled = vr.toTagData();
            unsettled.put("dataSet", dataSetName); //$NON-NLS-1$
            unsettled.put("attemptedQuery", newQuery); //$NON-NLS-1$
            throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                "the spliced query could not be checked - edit not applied", //$NON-NLS-1$
                vr.unavailableReason,
                new MetadataGuards.ErrorTag(ErrorTags.QUERY_VALIDATION.wire(), unsettled)));
        }
        if (vr.available && vr.hasErrors())
        {
            Map<String, Object> data = vr.toTagData();
            data.put("dataSet", dataSetName); //$NON-NLS-1$
            data.put("attemptedQuery", newQuery); //$NON-NLS-1$
            throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                "spliced query has " + vr.errorCount //$NON-NLS-1$
                    + " validation error(s) - edit not applied", //$NON-NLS-1$
                "The lexical splice produced invalid query text; check field/condition syntax.", //$NON-NLS-1$
                new MetadataGuards.ErrorTag(ErrorTags.QUERY_VALIDATION.wire(), data)));
        }
        String err = BmDcsHelper.setProperty(ds, "query", newQuery); //$NON-NLS-1$
        if (err != null)
        {
            throw new RuntimeException("could not set query on dataset '" //$NON-NLS-1$
                + dataSetName + "': " + err); //$NON-NLS-1$
        }
    }

    /**
     * 1.43.x batch 4b: case-insensitive, word-boundary index of a query keyword.
     * Returns the index of the first standalone occurrence, or {@code -1}.
     * (Word-boundary so {@code ИЗДЕЛИЕ} does not match {@code ИЗ}, and
     * {@code FROMAGE} does not match {@code FROM}.)
     */
    private static int indexOfKeyword(String text, String keyword)
    {
        if (text == null || keyword == null || keyword.isEmpty())
        {
            return -1;
        }
        String upperText = text.toUpperCase();
        String upperKw = keyword.toUpperCase();
        int from = 0;
        while (true)
        {
            int idx = upperText.indexOf(upperKw, from);
            if (idx < 0)
            {
                return -1;
            }
            boolean leftOk = idx == 0 || !isWordChar(upperText.charAt(idx - 1));
            int after = idx + upperKw.length();
            boolean rightOk = after >= upperText.length() || !isWordChar(upperText.charAt(after));
            if (leftOk && rightOk)
            {
                return idx;
            }
            from = idx + 1;
        }
    }

    /**
     * 1.43.x batch 4b: counts standalone (word-boundary) occurrences of a
     * keyword, case-insensitively.
     */
    private static int countKeyword(String text, String keyword)
    {
        if (text == null || keyword == null || keyword.isEmpty())
        {
            return 0;
        }
        String upperText = text.toUpperCase();
        String upperKw = keyword.toUpperCase();
        int count = 0;
        int from = 0;
        while (true)
        {
            int idx = upperText.indexOf(upperKw, from);
            if (idx < 0)
            {
                return count;
            }
            boolean leftOk = idx == 0 || !isWordChar(upperText.charAt(idx - 1));
            int after = idx + upperKw.length();
            boolean rightOk = after >= upperText.length() || !isWordChar(upperText.charAt(after));
            if (leftOk && rightOk)
            {
                count++;
            }
            from = idx + 1;
        }
    }

    /**
     * 1.43.x batch 4b: index of the first "tail clause" keyword (GROUP BY /
     * ORDER BY / totals / their Russian forms) at or after the FROM clause, or
     * {@code -1} when none. A new condition must be spliced BEFORE these.
     */
    private static int firstTailClause(String query, boolean english)
    {
        String[] keywords = english
            ? new String[] { "GROUP BY", "ORDER BY", "TOTALS", "HAVING" } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            : new String[] { "СГРУППИРОВАТЬ ПО", "УПОРЯДОЧИТЬ ПО", "ИТОГИ", "ИМЕЮЩИЕ" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        int best = -1;
        for (String kw : keywords)
        {
            int idx = indexOfKeyword(query, kw);
            if (idx >= 0 && (best < 0 || idx < best))
            {
                best = idx;
            }
        }
        return best;
    }

    /**
     * 1.43.x batch 4b: removes an exact field token (case-insensitive,
     * word-boundary) together with one adjacent comma from a SELECT-list region.
     * Returns the rewritten region, or {@code null} when the field token was not
     * found. Handles the three positions: leading ({@code field, ...}), middle
     * ({@code ..., field, ...}) and trailing ({@code ..., field}).
     */
    private static String removeFieldToken(String region, String field)
    {
        int idx = indexOfKeyword(region, field);
        if (idx < 0)
        {
            return null;
        }
        int end = idx + field.length();
        // Look for a comma after the token (skipping whitespace) -> middle/leading.
        int afterComma = -1;
        for (int i = end; i < region.length(); i++)
        {
            char c = region.charAt(i);
            if (Character.isWhitespace(c))
            {
                continue;
            }
            if (c == ',')
            {
                afterComma = i;
            }
            break;
        }
        if (afterComma >= 0)
        {
            // Remove token and the trailing comma: "field," -> ""
            return region.substring(0, idx) + region.substring(afterComma + 1);
        }
        // No trailing comma: trailing field. Remove the preceding comma instead.
        int beforeComma = -1;
        for (int i = idx - 1; i >= 0; i--)
        {
            char c = region.charAt(i);
            if (Character.isWhitespace(c))
            {
                continue;
            }
            if (c == ',')
            {
                beforeComma = i;
            }
            break;
        }
        if (beforeComma >= 0)
        {
            return region.substring(0, beforeComma) + region.substring(end);
        }
        // Sole field in the SELECT list - removing it would break the query.
        // Leave region unchanged but signal not-removable via null so caller
        // reports notFound rather than silently producing an invalid query.
        return null;
    }

    /**
     * 1.43.x batch 4b: identifier character test for keyword word-boundary
     * detection - letters (incl. Cyrillic via {@link Character#isLetter}),
     * digits and underscore.
     */
    private static boolean isWordChar(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * 1.41: structured "factory not exposed" error for the AI to surface
     * a {@code dcsFactoryMethodNotFound} tag with the tried method names.
     */
    private MetadataGuards.BlockedGuardException factoryMissingTag(String triedMethods)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("triedMethods", triedMethods); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            "dcsFactoryMethodNotFound: " + triedMethods, //$NON-NLS-1$
            "EDT factory does not expose this method - GUI fallback required.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.DCS_FACTORY_METHOD_NOT_FOUND.wire(), data)));
    }

    /**
     * 1.41: walks {@code structure}, returning the items collection regardless
     * of whether it's an EList directly or a wrapper with {@code getItems()}.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    private EList<EObject> resolveStructureItems(Object structure)
    {
        if (structure instanceof EList)
        {
            return (EList) structure;
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(structure, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            throw new RuntimeException("Structure has no items collection"); //$NON-NLS-1$
        }
        return items;
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private Object invokeGetter(Object target, String methodName)
    {
        try
        {
            java.lang.reflect.Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        }
        catch (Exception ignored)
        {
            // The receiver is an Object whose shape this helper does not control, so a
            // missing member is an answer, not a failure - the caller reads the null as
            // "this element has no such property".
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // 1.43.x DCS batch 4b: appearance font/color formatting helpers
    // -----------------------------------------------------------------------

    /**
     * 1.43.x batch 4b: parses an appearance spec string of the form
     * {@code "Name=Value;Name=Value"} into an ordered map. Empty / blank
     * entries are skipped; the first {@code =} splits key from value, so the
     * value may itself contain {@code =}. Returns an empty map for {@code null}
     * / blank input.
     */
    private static Map<String, String> parseAppearanceSpec(String spec)
    {
        Map<String, String> out = new LinkedHashMap<>();
        if (spec == null || spec.trim().isEmpty())
        {
            return out;
        }
        for (String pair : spec.split(";")) //$NON-NLS-1$
        {
            String p = pair.trim();
            if (p.isEmpty())
            {
                continue;
            }
            int eq = p.indexOf('=');
            if (eq <= 0)
            {
                continue;
            }
            String key = p.substring(0, eq).trim();
            String value = p.substring(eq + 1).trim();
            if (!key.isEmpty())
            {
                out.put(key, value);
            }
        }
        return out;
    }

    /**
     * 1.43.x batch 4b: maps an incoming appearance key (English or Russian,
     * case-insensitive) to the Russian {@code DataCompositionParameter.getValue()}
     * key that EDT stores in the appearance parameter list. Returns {@code null}
     * for an unrecognised key.
     */
    private static String mapAppearanceKey(String key)
    {
        if (key == null)
        {
            return null;
        }
        switch (key.trim().toLowerCase())
        {
            case "textcolor": //$NON-NLS-1$
            case "цветтекста": //$NON-NLS-1$
                return "ЦветТекста"; //$NON-NLS-1$
            case "backcolor": //$NON-NLS-1$
            case "цветфона": //$NON-NLS-1$
                return "ЦветФона"; //$NON-NLS-1$
            case "bordercolor": //$NON-NLS-1$
            case "цветграницы": //$NON-NLS-1$
                return "ЦветГраницы"; //$NON-NLS-1$
            case "font": //$NON-NLS-1$
            case "шрифт": //$NON-NLS-1$
                return "Шрифт"; //$NON-NLS-1$
            case "format": //$NON-NLS-1$
            case "формат": //$NON-NLS-1$
                return "Формат"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    /**
     * 1.43.x batch 4b: upserts a single appearance parameter on a
     * {@code DataCompositionAppearance} container (which extends
     * {@code ParameterValues}). Locates the existing
     * {@code DataCompositionParameterValue} whose
     * {@code getParameter().getValue()} equals {@code key} (case-insensitive),
     * or creates one; then marks it used and replaces its values with
     * {@code valueObj} (an mcore Value). A {@code null} {@code valueObj} clears
     * the value (leaving the parameter present but empty). Null-guarded
     * throughout.
     */
    private void upsertAppearanceParam(Object appearanceContainer, String key, Object valueObj)
    {
        if (appearanceContainer == null || key == null)
        {
            return;
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(appearanceContainer, "getItems"); //$NON-NLS-1$
        if (items == null)
        {
            return;
        }
        EObject pv = null;
        for (EObject it : items)
        {
            Object param = invokeGetter(it, "getParameter"); //$NON-NLS-1$
            Object paramKey = param != null ? invokeGetter(param, "getValue") : null; //$NON-NLS-1$
            if (paramKey != null && key.equalsIgnoreCase(paramKey.toString()))
            {
                pv = it;
                break;
            }
        }
        if (pv == null)
        {
            // A SettingsParameterValue, not the plain carrier: round-tripped through the
            // environment on 18.09, the plain carrier survives the first write and loses its
            // appearance when the schema is read back and serialized - the typed one is what
            // the environment itself writes and keeps. The settings parameter above this one is
            // typed the same way.
            Object created = BmDcsHelper.createElement("createSettingsParameterValue"); //$NON-NLS-1$
            if (created == null)
            {
                created = BmDcsHelper.createElement("createDataCompositionParameterValue"); //$NON-NLS-1$
            }
            Object param = BmDcsHelper.createElement("createDataCompositionParameter"); //$NON-NLS-1$
            if (created == null || param == null)
            {
                return;
            }
            BmDcsHelper.setProperty(param, "value", key); //$NON-NLS-1$
            BmDcsHelper.setProperty(created, "parameter", param); //$NON-NLS-1$
            items.add((EObject) created);
            pv = (EObject) created;
        }
        BmDcsHelper.setProperty(pv, "use", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        EList<EObject> vals = BmDcsHelper.getEObjectList(pv, "getValues"); //$NON-NLS-1$
        if (vals != null)
        {
            vals.clear();
            if (valueObj != null)
            {
                vals.add((EObject) valueObj);
            }
        }
    }

    /**
     * 1.43.x batch 4b: applies a parsed appearance spec to a
     * {@code DataCompositionAppearance} container. Each entry is mapped to its
     * Russian parameter key, the value is built by type (color keys -> hex
     * color value; Font -> font value; everything else -> literal string
     * value), and {@link #upsertAppearanceParam} sets it. Style / system
     * references (e.g. {@code "Style.X"} or {@code "sys:..."}, or a color key
     * whose value is not a parseable hex) are skipped and collected into the
     * returned {@code styleRefNotSupported} list rather than throwing. Returns
     * the list of skipped {@code "key=value"} entries (possibly empty).
     */
    private List<String> applyAppearanceSpec(Object appearanceContainer, String appearanceSpec)
    {
        List<String> skipped = new java.util.ArrayList<>();
        Map<String, String> entries = parseAppearanceSpec(appearanceSpec);
        for (Map.Entry<String, String> e : entries.entrySet())
        {
            String russianKey = mapAppearanceKey(e.getKey());
            String value = e.getValue();
            if (russianKey == null)
            {
                skipped.add(e.getKey() + "=" + value); //$NON-NLS-1$
                continue;
            }
            // Style / system references are not buildable as literal values.
            if (isStyleOrSystemRef(value))
            {
                skipped.add(e.getKey() + "=" + value); //$NON-NLS-1$
                continue;
            }
            Object valueObj;
            if ("ЦветТекста".equals(russianKey) || "ЦветФона".equals(russianKey) //$NON-NLS-1$ //$NON-NLS-2$
                || "ЦветГраницы".equals(russianKey)) //$NON-NLS-1$
            {
                valueObj = BmDcsHelper.createColorValueFromHex(value);
                if (valueObj == null)
                {
                    // Non-hex color (e.g. a named/system color) - skip, do not throw.
                    skipped.add(e.getKey() + "=" + value); //$NON-NLS-1$
                    continue;
                }
            }
            else if ("Шрифт".equals(russianKey)) //$NON-NLS-1$
            {
                valueObj = BmDcsHelper.createFontValueFromSpec(value);
                if (valueObj == null)
                {
                    skipped.add(e.getKey() + "=" + value); //$NON-NLS-1$
                    continue;
                }
            }
            else
            {
                // Формат and any other literal-valued key.
                valueObj = BmDcsHelper.createLiteralValue(value);
            }
            upsertAppearanceParam(appearanceContainer, russianKey, valueObj);
        }
        return skipped;
    }

    /**
     * 1.43.x batch 4b: heuristic - a value that refers to a style item or a
     * system value rather than a literal color/font/format. These cannot be
     * built as mcore literal values from a spec string.
     */
    private static boolean isStyleOrSystemRef(String value)
    {
        if (value == null)
        {
            return false;
        }
        String v = value.trim();
        return v.startsWith("Style.") || v.startsWith("sys:") //$NON-NLS-1$ //$NON-NLS-2$
            || v.startsWith("СтильЭлемента.") || v.startsWith("Стиль."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether this object IS the settings, rather than something holding them.
     * <p>
     * Told apart by shape, not by class name: a settings container carries the filter, order and
     * conditional-appearance children the handlers write into, and has no settings variants above
     * it. Asking for the type by name would tie this to one model version.
     * </p>
     *
     * @param candidate what the caller handed in.
     * @return true when the handlers can write into it directly
     */
    private static boolean alreadyASettingsContainer(EObject candidate)
    {
        if (candidate == null)
        {
            return false;
        }
        boolean hasVariants = false;
        boolean hasSettingsChildren = false;
        for (java.lang.reflect.Method m : candidate.getClass().getMethods())
        {
            if (m.getParameterCount() != 0)
            {
                continue;
            }
            String name = m.getName();
            if ("getSettingsVariants".equals(name)) //$NON-NLS-1$
            {
                hasVariants = true;
            }
            else if ("getConditionalAppearance".equals(name) || "getFilter".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                hasSettingsChildren = true;
            }
        }
        return hasSettingsChildren && !hasVariants;
    }

    /**
     * Returns {@code parent.<getterName>()}, lazily creating the child via
     * {@code factoryMethod} and attaching it through {@code property} when null.
     * Single-valued settings containers (Filter / Order / Selection /
     * ConditionalAppearance) start null on a freshly created
     * {@code DataCompositionSettings}. Returns {@code null} only if the factory
     * cannot create the child.
     */
    private Object ensureChild(Object parent, String getterName, String factoryMethod,
        String property)
    {
        Object child = invokeGetter(parent, getterName);
        if (child != null)
        {
            return child;
        }
        child = BmDcsHelper.createElement(factoryMethod);
        if (child == null)
        {
            return null;
        }
        String err = BmDcsHelper.setProperty(parent, property, child);
        if (err != null)
        {
            return null;
        }
        return child;
    }

    private MetadataGuards.BlockedGuardException alreadyExistsTag(String name, String kind)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", name); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            kind + " already exists: " + name, //$NON-NLS-1$
            "Use a different name or remove the existing element first.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
    }

    private MetadataGuards.BlockedGuardException notFoundTag(String name, String kind)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", name); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            kind + " not found: " + name, //$NON-NLS-1$
            "Verify the name and try again.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
    }

    private static String required(Map<String, String> params, String key)
    {
        String value = JsonUtils.extractStringArgument(params, key);
        if (value == null || value.isEmpty())
        {
            throw new RuntimeException(key + " is required"); //$NON-NLS-1$
        }
        return value;
    }

    private static String orDefault(String value, String fallback)
    {
        return value != null && !value.isEmpty() ? value : fallback;
    }

    private static Integer extractInteger(Map<String, String> params, String key)
    {
        String s = JsonUtils.extractStringArgument(params, key);
        if (s == null || s.isEmpty())
        {
            return null;
        }
        try
        {
            return Integer.valueOf(s.trim());
        }
        catch (NumberFormatException nfe)
        {
            return null;
        }
    }

    private String handleHelp(Map<String, String> params)
    {
        String topic = JsonUtils.extractStringArgument(params, "topic"); //$NON-NLS-1$
        if (topic == null || topic.isEmpty())
        {
            StringBuilder sb = new StringBuilder("# dcs_workshop\n\n"); //$NON-NLS-1$
            sb.append("DCS schema constructor. ").append(OPS.size()) //$NON-NLS-1$
                .append(" operations across 4 groups (1.35 + 1.37 + 1.41 + 1.43.x).\n\n"); //$NON-NLS-1$
            sb.append("**Implemented (1.37):**\n"); //$NON-NLS-1$
            sb.append("- create_schema\n"); //$NON-NLS-1$
            sb.append("- add_dataset (auto query validation), remove_dataset (cascades calc fields)\n"); //$NON-NLS-1$
            sb.append("- add_field\n"); //$NON-NLS-1$
            sb.append("- add_parameter / set_parameter / remove_parameter / move_parameter\n"); //$NON-NLS-1$
            sb.append("- add_calculated_field / add_total (auto expression validation)\n"); //$NON-NLS-1$
            sb.append("- add_appearance (font/color guard), add_grouping, add_filter\n\n"); //$NON-NLS-1$
            sb.append("**Settings layer (1.41, dispatch-wired - use these exact names):**\n"); //$NON-NLS-1$
            sb.append("- add_user_field, add_settings_table, add_settings_chart\n"); //$NON-NLS-1$
            sb.append("- add_settings_filter_group, add_settings_order (aka add_order)\n"); //$NON-NLS-1$
            sb.append("- add_settings_selected_field, remove_settings_selected_field\n"); //$NON-NLS-1$
            sb.append("- add_settings_variant, set_settings_parameter, remove_settings_item\n"); //$NON-NLS-1$
            sb.append("- remove_conditional_appearance, set_data_set_field_appearance, set_output_parameter\n\n"); //$NON-NLS-1$
            sb.append("**Catch-up wave 2 (1.43.x, dispatch-wired - use these exact names):**\n"); //$NON-NLS-1$
            sb.append("- add_dataset_link, set_dataset_link_property, remove_dataset_link\n"); //$NON-NLS-1$
            sb.append("- set_dataset_property, remove_dataset_field\n"); //$NON-NLS-1$
            sb.append("- set_calculated_field, remove_calculated_field\n"); //$NON-NLS-1$
            sb.append("- set_total_field, remove_total_field\n"); //$NON-NLS-1$
            sb.append("- clear_settings_selected_fields, remove_settings_filter, remove_settings_order\n"); //$NON-NLS-1$
            sb.append("- set_settings_item_user_mode, remove_settings_variant, clone_settings_variant\n"); //$NON-NLS-1$
            sb.append("- rename_settings_variant, remove_user_field, set_user_field\n\n"); //$NON-NLS-1$
            sb.append("**Removing a schema element.** remove_dataset, remove_dataset_field, " //$NON-NLS-1$
                + "remove_parameter, remove_calculated_field and remove_total_field list every " //$NON-NLS-1$
                + "settings variant that still references what was removed (selection, order, " //$NON-NLS-1$
                + "filter, structure, conditional appearance, data parameters, user fields, " //$NON-NLS-1$
                + "parameter values, and the schema's dataset links, named with variant=schema) " //$NON-NLS-1$
                + "in `affectedSettings`, and leave those settings unchanged. " //$NON-NLS-1$
                + "reportAffectedSettings=false omits the list.\n\n"); //$NON-NLS-1$
            sb.append("**Removing a settings item.** remove_settings_item takes itemPath, a " //$NON-NLS-1$
                + "dot-separated path whose steps name a settings collection and the item to " //$NON-NLS-1$
                + "take out in brackets: by number (Structure[0]) or by name " //$NON-NLS-1$
                + "(Filter[Сумма], DataParameters[Период], UserFields[Итог]). A name matches " //$NON-NLS-1$
                + "the item's name, dataPath, field, parameter, or filter left value, " //$NON-NLS-1$
                + "ignoring case; several items of one name are refused with their indices.\n\n"); //$NON-NLS-1$
            sb.append("**Heuristic query editing (1.43.x batch 4b, dispatch-wired - use these exact names):**\n"); //$NON-NLS-1$
            sb.append("- add_query_field, remove_query_field, add_query_condition, remove_query_condition\n"); //$NON-NLS-1$
            sb.append("  (lexical token-splice of the dataset query; auto-revalidated; "); //$NON-NLS-1$
            sb.append("multi-statement / UNION rejected)\n"); //$NON-NLS-1$
            sb.append("- set_dataset_query (dataSetName + queryText): replaces the WHOLE query of an " //$NON-NLS-1$
                + "existing Query dataset; validated like add_dataset; multi-statement / UNION OK\n\n"); //$NON-NLS-1$
            sb.append("**Compatibility aliases** (same behavior, older names): add_data_source, " //$NON-NLS-1$
                + "remove_data_source, set_data_source_property, add_chart, select_field, " //$NON-NLS-1$
                + "deselect_field, add_variant, set_param_value.\n"); //$NON-NLS-1$
            sb.append("**Templates of the schema.** add_schema_template (name) creates one with " //$NON-NLS-1$
                + "an empty body and remove_schema_template takes it away, refusing while anything " //$NON-NLS-1$
                + "is still drawn with it. add_template_row and add_template_cell " //$NON-NLS-1$
                + "(schemaTemplateName, rowIndex, field) fill the body. add_field_template and " //$NON-NLS-1$
                + "remove_field_template say which template draws a field; add_group_template and " //$NON-NLS-1$
                + "remove_group_template (groupName, templateType, header) say which draws a " //$NON-NLS-1$
                + "grouping - header=true is a collection of its own. schemaTemplateName names the " //$NON-NLS-1$
                + "template INSIDE the schema, not the configuration template holding it.\n\n"); //$NON-NLS-1$
            sb.append("**Schemas inside a schema.** add_nested_schema (name, url, title) and " //$NON-NLS-1$
                + "remove_nested_schema work on the nested schemas of the root; a nested schema is " //$NON-NLS-1$
                + "created with a composition schema of its own. add_union_item and " //$NON-NLS-1$
                + "remove_union_item (dataSetName of the Union, name, dataSetType, queryText) work " //$NON-NLS-1$
                + "on the datasets a Union holds - which is what set_dataset_query on a Union " //$NON-NLS-1$
                + "sends you to.\n\n"); //$NON-NLS-1$
            sb.append("**Settings variants.** Settings writes change only the variant selected with " //$NON-NLS-1$
                + "`variantName`. For `remove_conditional_appearance`, `target` can also name an " //$NON-NLS-1$
                + "existing variant. If both arguments name a variant, they must agree. You can " //$NON-NLS-1$
                + "omit the choice if the schema has only one variant. A write to an empty schema " //$NON-NLS-1$
                + "can create its first variant. With two or more variants, a write that selects " //$NON-NLS-1$
                + "none changes nothing and lists the names under `" //$NON-NLS-1$
                + ErrorTags.SETTINGS_VARIANT_REQUIRED.wire() + "`. To create another variant, use `" //$NON-NLS-1$
                + ADD_SETTINGS_VARIANT + "` with `name` and optional `presentation`. The same " //$NON-NLS-1$
                + "rules apply to DCS settings writes through `edit_metadata`.\n\n"); //$NON-NLS-1$
            sb.append("**A form's dynamic list.** Pass formFqn + attributeName instead of " //$NON-NLS-1$
                + "objectName + templateName and the operation applies to that list's settings: " //$NON-NLS-1$
                + "formFqn=Catalog.X.Form.ListForm, attributeName=List. ") //$NON-NLS-1$
                .append(SETTINGS_OPS.size())
                .append(" operations work this way - the settings half of the catalog. ") //$NON-NLS-1$
                .append("An operation that shapes a schema (datasets, parameters, variants) is " //$NON-NLS-1$
                    + "refused with notApplicableHere.\n"); //$NON-NLS-1$
            sb.append("**The schema and its file.** repair_schema (objectName, templateName, " //$NON-NLS-1$
                + "optional dryRun and overwriteModel) reads the .dcs and puts the schema into the " //$NON-NLS-1$
                + "model when the model holds none: outcome=restored. A schema the model holds is " //$NON-NLS-1$
                + "compared byte for byte with the file: matched, or refused_model_differs with " //$NON-NLS-1$
                + "firstDifferenceAt; overwriteModel=true replaces it after writing the model's " //$NON-NLS-1$
                + "schema to a backup beside the file (backupPath). dryRun=true reports the outcome " //$NON-NLS-1$
                + "and plannedBackupPath without changing anything. The file is never written.\n\n"); //$NON-NLS-1$
            sb.append("**Topics:** workflow, dcsWorkflow, propertyValues, parameters, " //$NON-NLS-1$
                + "examples, errorTags\n"); //$NON-NLS-1$
            sb.append("\nOperations with a per-operation contract (from the operation-parameter map): ") //$NON-NLS-1$
                .append(String.join(", ", OperationParameters.operationsOf("DcsWorkshopTool"))) //$NON-NLS-1$
                .append('\n'); //$NON-NLS-1$
            return ToolResult.success().put("help", sb.toString()).toJson(); //$NON-NLS-1$
        }
        switch (topic.toLowerCase())
        {
            case "workflow": //$NON-NLS-1$
            case "dcsworkflow": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildDcsWorkflowHelp()).toJson(); //$NON-NLS-1$
            case "propertyvalues": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildPropertyValuesHelp()).toJson(); //$NON-NLS-1$
            case "examples": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildExamplesHelp()).toJson(); //$NON-NLS-1$
            case "errortags": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildErrorTagsHelp()).toJson(); //$NON-NLS-1$
            case "parameters": //$NON-NLS-1$
                // Every parameter with the rules its one-sentence description no longer carries.
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", ParameterHelp.renderUnion(NAME, getInputSchema(), PARAMETER_RULES)) //$NON-NLS-1$
                    .toJson();
            default:
                String operation = JsonUtils.normalizeOperationToken(topic);
                if (OPS.containsKey(operation) && !OperationParameters.recordsOperation(
                    "DcsWorkshopTool", operation)) //$NON-NLS-1$
                {
                    return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                        .put("operation", operation) //$NON-NLS-1$
                        .put("text", "No per-operation parameter contract is recorded for `" //$NON-NLS-1$
                            + operation + "`. The facade schema and `topic=parameters` still describe " //$NON-NLS-1$
                            + "the call.").toJson(); //$NON-NLS-1$
                }
                if (OPS.containsKey(operation))
                {
                    java.util.List<String> parameters =
                        OperationParameters.of("DcsWorkshopTool", operation); //$NON-NLS-1$
                    java.util.Set<String> own = new java.util.LinkedHashSet<>();
                    for (String entry : OperationParameters.establishedFor("DcsWorkshopTool", operation)) //$NON-NLS-1$
                    {
                        own.add(OperationParameters.nameOf(entry));
                    }
                    java.util.Set<String> shared = new java.util.LinkedHashSet<>(parameters);
                    shared.removeAll(own);
                    String text = ParameterHelp.renderNamed(NAME, operation, getInputSchema(), own,
                        shared, java.util.Collections.emptyMap(),
                        "schema/operation-parameters.tsv#DcsWorkshopTool:" + operation, null); //$NON-NLS-1$
                    return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                        .put("operation", operation) //$NON-NLS-1$
                        .put("parameters", parameters) //$NON-NLS-1$
                        .put("text", text).toJson(); //$NON-NLS-1$
                }
                java.util.Set<String> known = new java.util.LinkedHashSet<>(OPS.keySet());
                java.util.Collections.addAll(known, "workflow", "dcsWorkflow", "propertyValues", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "parameters", "examples", "errorTags"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                return ToolResult.error("Unknown topic: " + topic //$NON-NLS-1$
                    + FacadeHelpSearch.closestMatches(operation, known,
                        java.util.Collections.<String, String> emptyMap())
                    + "\n\nAvailable: dcsWorkflow, propertyValues, parameters, examples, errorTags, " //$NON-NLS-1$
                    + "or the name of an operation recorded in the operation-parameter map for its " //$NON-NLS-1$
                    + "contract.") //$NON-NLS-1$
                    .toJson();
        }
    }

    private String buildDcsWorkflowHelp()
    {
        return "Step-by-step DCS schema construction.\n\n" //$NON-NLS-1$
            + "1. Create the parent object (Report / DataProcessor):\n" //$NON-NLS-1$
            + "   edit_metadata operation=createObject objectType=Report name=Sales\n\n" //$NON-NLS-1$
            + "2. Create the schema (creates the Template + DCS root):\n" //$NON-NLS-1$
            + "   dcs_workshop operation=create_schema objectName=Report.Sales\n\n" //$NON-NLS-1$
            + "3. Add a dataset with a real query (auto-validated before write):\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_dataset objectName=Report.Sales name=Main \\\n" //$NON-NLS-1$
            + "       queryText=\"VYBRAT T.* IZ Spravochnik.Tovary KAK T " //$NON-NLS-1$
            + "GDE T.Artikul PODOBNO &Artikul\"\n\n" //$NON-NLS-1$
            + "4. Add parameters and calculated fields:\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_parameter name=Period type=Date\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_calculated_field name=Total \\\n" //$NON-NLS-1$
            + "       expression=\"Summa(Tsena * Kolichestvo)\"\n\n" //$NON-NLS-1$
            + "5. Build settings (groupings, filters, appearance). These calls use the only " //$NON-NLS-1$
            + "variant in the new schema. If there are several variants, pass variantName.\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_grouping field=Tovar groupingType=Items\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_filter field=Period comparisonType=Between\n" //$NON-NLS-1$
            + "   dcs_workshop operation=add_appearance conditionType=Greater \\\n" //$NON-NLS-1$
            + "       conditionValue=1000 appearance=\"BackColor=#FFFF00;Font=Arial,11,bold\"\n\n" //$NON-NLS-1$
            + "6. Wire the composer on a form (use edit_metadata):\n" //$NON-NLS-1$
            + "   edit_metadata operation=setupSettingsComposerOnForm \\\n" //$NON-NLS-1$
            + "       formFqn=Report.Sales.Forms.Form\n\n" //$NON-NLS-1$
            + "Direct save to .dcs disk file is automatic for extension projects.\n"; //$NON-NLS-1$
    }

    /**
     * The literals a caller may pass for the enumeration parameters.
     *
     * @return the property-values help topic
     */
    private String buildPropertyValuesHelp()
    {
        return "Allowed values for DCS operation parameters.\n\n" //$NON-NLS-1$
            + "**type** (Parameter.type, Field.valueType):\n" //$NON-NLS-1$
            + "- Date, Number, String, Boolean\n" //$NON-NLS-1$
            + "- Reference types: CatalogRef.X, DocumentRef.X, EnumRef.X,\n" //$NON-NLS-1$
            + "  ChartOfAccountsRef.X, ChartOfCalculationTypesRef.X, ExchangePlanRef.X,\n" //$NON-NLS-1$
            + "  TaskRef.X, BusinessProcessRef.X.\n\n" //$NON-NLS-1$
            + "**aggregateFunction** (add_total):\n" //$NON-NLS-1$
            + "- Sum, Count, CountDistinct, Min, Max, Avg, BeginDate, EndDate, Array.\n\n" //$NON-NLS-1$
            + "**comparisonType** (add_filter, add_appearance condition):\n" //$NON-NLS-1$
            + "- Equal, NotEqual, Greater, GreaterOrEqual, Less, LessOrEqual\n" //$NON-NLS-1$
            + "- InList, NotInList, InHierarchyList, NotInHierarchyList\n" //$NON-NLS-1$
            + "- InHierarchy, NotInHierarchy\n" //$NON-NLS-1$
            + "- Like, NotLike\n" //$NON-NLS-1$
            + "- BeginsWith, NotBeginsWith, Contains, NotContains\n" //$NON-NLS-1$
            + "- Filled, NotFilled\n" //$NON-NLS-1$
            + "- Between, NotBetween.\n" //$NON-NLS-1$
            + "The Russian platform names are accepted too: Равно, НеРавно, Больше, " //$NON-NLS-1$
            + "БольшеИлиРавно, Меньше, МеньшеИлиРавно, ВСписке, НеВСписке, ВИерархии, " //$NON-NLS-1$
            + "НеВИерархии, ВСпискеПоИерархии, НеВСпискеПоИерархии, Содержит, НеСодержит, " //$NON-NLS-1$
            + "Заполнено, НеЗаполнено, НачинаетсяС, НеНачинаетсяС, Подобно, НеПодобно.\n\n" //$NON-NLS-1$
            + "**viewMode** (filter, parameter, selected field):\n" //$NON-NLS-1$
            + "- Auto, Normal, QuickAccess, Inaccessible.\n\n" //$NON-NLS-1$
            + "**groupingType** (add_grouping):\n" //$NON-NLS-1$
            + "- Items\n" //$NON-NLS-1$
            + "- Hierarchy\n" //$NON-NLS-1$
            + "- HierarchyOnly\n\n" //$NON-NLS-1$
            + "**direction / orderType** (add_order / add_settings_order):\n" //$NON-NLS-1$
            + "- Asc (ascending, default), Desc (descending).\n\n" //$NON-NLS-1$
            + "**appearance names** (add_appearance):\n" //$NON-NLS-1$
            + "- Font, TextColor, BackColor, Border, Format, MinimumWidth,\n" //$NON-NLS-1$
            + "  HorizontalAlign, VerticalAlign.\n" //$NON-NLS-1$
            + "Pass values as strings: 'Arial,12,bold' for Font, '#RRGGBB' for colors.\n"; //$NON-NLS-1$
    }

    private String buildExamplesHelp()
    {
        return "Common dcs_workshop call snippets (JSON-style for quick copy).\n\n" //$NON-NLS-1$
            + "Add a dataset with auto-validated query:\n" //$NON-NLS-1$
            + "{\n" //$NON-NLS-1$
            + "  \"operation\": \"add_dataset\",\n" //$NON-NLS-1$
            + "  \"projectName\": \"MyConfig\",\n" //$NON-NLS-1$
            + "  \"objectName\": \"Report.Sales\",\n" //$NON-NLS-1$
            + "  \"name\": \"Main\",\n" //$NON-NLS-1$
            + "  \"queryText\": \"VYBRAT * IZ Document.Realizatsiya\"\n" //$NON-NLS-1$
            + "}\n\n" //$NON-NLS-1$
            + "Update an existing parameter (only listed fields applied):\n" //$NON-NLS-1$
            + "{\n" //$NON-NLS-1$
            + "  \"operation\": \"set_parameter\",\n" //$NON-NLS-1$
            + "  \"objectName\": \"Report.Sales\",\n" //$NON-NLS-1$
            + "  \"name\": \"Period\",\n" //$NON-NLS-1$
            + "  \"title\": \"Period\",\n" //$NON-NLS-1$
            + "  \"use\": \"Always\"\n" //$NON-NLS-1$
            + "}\n\n" //$NON-NLS-1$
            + "Conditional appearance with font/color guard:\n" //$NON-NLS-1$
            + "{\n" //$NON-NLS-1$
            + "  \"operation\": \"add_appearance\",\n" //$NON-NLS-1$
            + "  \"objectName\": \"Report.Sales\",\n" //$NON-NLS-1$
            + "  \"conditionType\": \"Greater\",\n" //$NON-NLS-1$
            + "  \"conditionValue\": \"100000\",\n" //$NON-NLS-1$
            + "  \"appearance\": \"BackColor=#FFFF00;Font=Arial,11,bold\"\n" //$NON-NLS-1$
            + "}\n\n" //$NON-NLS-1$
            + "Filter Between dates in an existing variant named Summary:\n" //$NON-NLS-1$
            + "{\n" //$NON-NLS-1$
            + "  \"operation\": \"add_filter\",\n" //$NON-NLS-1$
            + "  \"objectName\": \"Report.Sales\",\n" //$NON-NLS-1$
            + "  \"variantName\": \"Summary\",\n" //$NON-NLS-1$
            + "  \"field\": \"Period\",\n" //$NON-NLS-1$
            + "  \"comparisonType\": \"Between\",\n" //$NON-NLS-1$
            + "  \"value\": \"BeginOfYear|EndOfYear\"\n" //$NON-NLS-1$
            + "}\n"; //$NON-NLS-1$
    }

    private String buildErrorTagsHelp()
    {
        return "Structured error tags surfaced into the JSON response next to `error`.\n\n" //$NON-NLS-1$
            + "- `notFound` { name, kind } - target child not found.\n" //$NON-NLS-1$
            + "- `alreadyExists` { name, kind } - target child already exists.\n" //$NON-NLS-1$
            + "- `queryValidation` { issues, statistics } - the query text has parse errors\n" //$NON-NLS-1$
            + "    (returned BEFORE the BM transaction opens).\n" //$NON-NLS-1$
            + "- `expressionValidation` { issues, statistics } - DCS expression has errors.\n" //$NON-NLS-1$
            + "- `fontColorGuard` { appearance, hint } - appearance was passed as JSON\n" //$NON-NLS-1$
            + "    instead of 'Name=Value;...' string. Hint shows the expected format.\n" //$NON-NLS-1$
            + "- `" + ErrorTags.SETTINGS_VARIANT_REQUIRED.wire() + "` { variants, argument, createWith } - a " //$NON-NLS-1$ //$NON-NLS-2$
            + "settings write on a schema\n" //$NON-NLS-1$
            + "    with two or more settings variants, and the call names no variantName. Nothing was\n" //$NON-NLS-1$
            + "    written. `variants` lists the names to pass, `argument` is variantName, and\n" //$NON-NLS-1$
            + "    `createWith` names the operation that makes a new variant (" //$NON-NLS-1$
            + ADD_SETTINGS_VARIANT + ").\n" //$NON-NLS-1$
            + "- `multiStatementUnsupported` { selectCount, hasUnion } - query has\n" //$NON-NLS-1$
            + "    multiple SELECT / UNION; heuristic query editing refuses to splice.\n" //$NON-NLS-1$
            + "- `heuristicTextSplice` (success flag, true) - the query edit was a\n" //$NON-NLS-1$
            + "    lexical token-splice (add_query_field / remove_query_field / add_query_condition / remove_query_condition).\n" //$NON-NLS-1$
            + "- `settingsWarnings` (success flag, array) - the write went through, and the settings\n" //$NON-NLS-1$
            + "    it left behind hold places a report cannot work with: a filter item that is switched\n" //$NON-NLS-1$
            + "    on and compares against nothing, or a data parameter holding a standard period with\n" //$NON-NLS-1$
            + "    no dates. Each entry carries `variant` (the settings variant, or `default` for the\n" //$NON-NLS-1$
            + "    schema's own settings and for a dynamic list), `path` to the element, `kind`\n" //$NON-NLS-1$
            + "    (`emptyFilterValue` / `emptyPeriod`), `name` (the filter field or the parameter) and,\n" //$NON-NLS-1$
            + "    for a filter item, `comparisonType`. The check reads the whole variant written into.\n" //$NON-NLS-1$
            + "    Absent when the settings are complete.\n" //$NON-NLS-1$
            + "- `outputParameterNameChecked` false + `outputParameterNameCheckNote` (success\n" //$NON-NLS-1$
            + "    flags) - set_output_parameter wrote the name without the platform's parameter\n" //$NON-NLS-1$
            + "    list to check it against; the note says why the list could not be read. Absent\n" //$NON-NLS-1$
            + "    when the name was checked.\n" //$NON-NLS-1$
            + "- `affectedSettings` (success flag, array) - a removal of a dataset, a dataset " //$NON-NLS-1$
            + "    field, a parameter, a calculated field or a total field. Each entry carries " //$NON-NLS-1$
            + "    `variant`, `section` (selection, order, filter, structure, conditionalAppearance, " //$NON-NLS-1$
            + "    dataParameters), `path` and `item` (the path or parameter name the settings still " //$NON-NLS-1$
            + "    hold). The settings are not cleared.\n" //$NON-NLS-1$
            + "- `affectedCount` (success flag, number) - how many entries `affectedSettings` " //$NON-NLS-1$
            + "    holds. Both are absent when `reportAffectedSettings` is false. An empty list " //$NON-NLS-1$
            + "    means the list was built and nothing matched.\n" //$NON-NLS-1$
            + "- `diskSaveFailed` { error, notFound, filePath } - the .dcs file was not written;\n" //$NON-NLS-1$
            + "    the call is refused.\n" //$NON-NLS-1$
            + "- `ownerExportFailed` { owner, error } - create_schema wrote the template and the\n" //$NON-NLS-1$
            + "    .dcs, but the owner .mdo export failed, so the main schema reference did not reach\n" //$NON-NLS-1$
            + "    disk; the call is refused.\n" //$NON-NLS-1$
            + "- `supportLock` - schema parent is on vendor support; use an extension.\n\n" //$NON-NLS-1$
            + "Pass `validate_query=false` or `validate_expression=false` to bypass\n" //$NON-NLS-1$
            + "pre-flight validation (use only for trusted templating).\n"; //$NON-NLS-1$
    }

    /**
     * Renders what a schema write reports.
     * <p>
     * A preview carries {@code dryRun: true} in both the success and the refusal answer, and a
     * write carries nothing: without it the two are the same answer, and a caller that asked for a
     * preview reads it as a change that landed. The refusal branch carries it too, because a
     * preview that a guard refused still wrote nothing, and that is the part the caller has to
     * know before repeating the call for real.
     * </p>
     *
     * @param r the write result, preview or real
     * @param op the operation name, used in the answer and to flag a lexical query splice
     * @return the answer JSON
     */
    private String formatResult(BmDcsHelper.Result r, String op)
    {
        if (r.ok)
        {
            ToolResult result = ToolResult.success()
                .put("operation", op) //$NON-NLS-1$
                .put("schemaFqn", r.schemaFqn) //$NON-NLS-1$
                .put("message", r.message != null ? r.message : "ok"); //$NON-NLS-1$ //$NON-NLS-2$
            if (r.dryRun)
            {
                result.put("dryRun", Boolean.TRUE); //$NON-NLS-1$
            }
            if (r.directSave != null && r.directSave.ok)
            {
                result.put("directSavePath", r.directSave.filePath) //$NON-NLS-1$
                    .put("directSaveBytes", r.directSave.bytesWritten) //$NON-NLS-1$
                    .put("directSaveMs", r.directSave.totalMs); //$NON-NLS-1$
            }
            // 1.43.x batch 4b: flag that a query edit was a lexical token-splice
            // (caller should treat the result as best-effort and re-inspect the
            // query if a complex layout was involved).
            if (isQuerySpliceOp(op))
            {
                result.put("heuristicTextSplice", Boolean.TRUE); //$NON-NLS-1$
            }
            applyTags(result, r.tags);
            return result.toJson();
        }
        ToolResult err = ToolResult
            .error(op + " failed: " + (r.error != null ? r.error : "unknown error")) //$NON-NLS-1$ //$NON-NLS-2$
            .put("operation", op) //$NON-NLS-1$
            .put("schemaFqn", r.schemaFqn); //$NON-NLS-1$
        if (r.dryRun)
        {
            err.put("dryRun", Boolean.TRUE); //$NON-NLS-1$
        }
        applyTags(err, r.tags);
        return err.toJson();
    }

    private static void applyTags(ToolResult result, Map<String, Object> tags)
    {
        if (result == null || tags == null || tags.isEmpty())
        {
            return;
        }
        for (Map.Entry<String, Object> entry : tags.entrySet())
        {
            result.put(entry.getKey(), entry.getValue());
        }
    }

    private String suggest(String op)
    {
        String lower = op.toLowerCase();
        for (String known : OPS.keySet())
        {
            if (known.toLowerCase().contains(lower) || lower.contains(known.toLowerCase()))
            {
                return known;
            }
        }
        List<String> all = new java.util.ArrayList<>(OPS.keySet());
        Collections.sort(all);
        return all.isEmpty() ? "(none)" : all.get(0); //$NON-NLS-1$
    }

    private Map<String, String> buildOpsCatalog()
    {
        // Derived from the mutation registry (single source) plus the two ops that
        // are not schema mutations (create_schema manages its own tx; repair_schema
        // is deferred). Keeps the allowlist / help / suggest in lockstep with dispatch.
        Map<String, String> m = new LinkedHashMap<>();
        m.put("create_schema", "create_schema"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("repair_schema", "repair_schema"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String op : mutations.keySet())
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }

    @SuppressWarnings("nls")
    /**
     * The operations this tool can run.
     *
     * @return their names, for the test that reconciles them against what each is classified as
     *         writing.
     */
    java.util.Set<String> operationNamesForTest()
    {
        return this.mutations.keySet();
    }

    /**
     * Runs one schema operation against a schema object, for a test that builds one itself.
     * <p>
     * The project is not passed: an operation that needs one - a parameter, whose type is resolved
     * against the configuration - cannot be driven this way, and the operations that shape the
     * schema itself do not need one.
     * </p>
     *
     * @param op the operation name.
     * @param params its arguments.
     * @param schema the schema to write into.
     * @return what the operation reports
     * @throws Exception if the operation refuses
     */
    Object applyToSchemaForTest(String op, Map<String, String> params, EObject schema)
        throws Exception
    {
        // nestedSchemaName is resolved here exactly as the public path resolves it. Taking the
        // schema straight would let a test pass while the addressing it depends on is broken.
        // What this cannot do is validate a query or an expression: that needs a project to
        // resolve names against, and there is none here. A test that writes a malformed query
        // through this therefore sees it written, where the public path would refuse it.
        return applySchemaMutation(op, params,
            schemaToWorkIn(schema, JsonUtils.extractStringArgument(params, "nestedSchemaName")), //$NON-NLS-1$
            null);
    }

    /**
     * Renders one write result the way the answer does, for a test that builds the result itself.
     * <p>
     * A schema write needs a project to run against and there is none outside a workspace, so the
     * result is handed in rather than produced. What is under test is what the answer says about
     * it.
     * </p>
     *
     * @param r the write result, preview or real.
     * @param op the operation name.
     * @return the answer JSON
     */
    String formatResultForTest(BmDcsHelper.Result r, String op)
    {
        return formatResult(r, op);
    }

    /**
     * Runs one schema operation and answers what the completeness check found.
     * <p>
     * The write path is the public one, with the settings collection the public route opens around
     * it; what this adds is the reading. A test that called {@link #applyToSchemaForTest} alone
     * would write into settings no check was collecting, and would pass whether or not the check
     * answered anything.
     * </p>
     *
     * @param op the operation name.
     * @param params its arguments.
     * @param schema the schema to write into.
     * @return what the check found, empty when the settings are complete
     * @throws Exception if the operation refuses
     */
    List<Map<String, Object>> settingsWarningsForTest(String op, Map<String, String> params,
        EObject schema) throws Exception
    {
        SettingsWritten written = beginSettingsScope();
        try
        {
            applyToSchemaForTest(op, params, schema);
            return new ArrayList<>(written.warnings);
        }
        finally
        {
            endSettingsScope(written);
        }
    }

    /**
     * Runs one schema operation and answers why its output parameter name went in unchecked.
     * <p>
     * The write path is the public one, with the settings collection the public route opens around
     * it; what this adds is the reading of the name-check outcome. The answer the route builds from
     * it needs a workspace, so a test reads the record itself.
     * </p>
     *
     * @param op the operation name.
     * @param params its arguments.
     * @param schema the schema to write into.
     * @return why the platform's set could not be read, or null when the name was checked
     * @throws Exception if the operation refuses
     */
    String outputParameterNameNoteForTest(String op, Map<String, String> params, EObject schema)
        throws Exception
    {
        SettingsWritten written = beginSettingsScope();
        try
        {
            applyToSchemaForTest(op, params, schema);
            return written.outputParameterNameNote;
        }
        finally
        {
            endSettingsScope(written);
        }
    }

    /**
     * Copies a removal's settings report onto the answer, when one was built.
     * <p>
     * Absent when the call did not build the list. Present, and possibly empty, when it did.
     * </p>
     *
     * @param tags the answer tags, or <code>null</code>
     */
    static void attachRemovalImpact(Map<String, Object> tags)
    {
        List<Map<String, Object>> found = REMOVAL_IMPACT.get();
        REMOVAL_IMPACT.remove();
        if (tags == null || found == null)
        {
            return;
        }
        tags.put("affectedSettings", found); //$NON-NLS-1$
        tags.put("affectedCount", Integer.valueOf(found.size())); //$NON-NLS-1$
    }

    /**
     * Runs one removal and answers the settings it still referenced.
     * <p>
     * {@code null} means the call did not build the list. An empty list means it did, and nothing
     * matched. The settings are not written by the report.
     * </p>
     *
     * @param op the operation name
     * @param params its arguments
     * @param schema the schema to remove from
     * @return the hits, or <code>null</code> when the list was not built
     * @throws Exception if the operation refuses
     */
    List<Map<String, Object>> removalImpactForTest(String op, Map<String, String> params,
        EObject schema) throws Exception
    {
        try
        {
            applyToSchemaForTest(op, params, schema);
            List<Map<String, Object>> found = REMOVAL_IMPACT.get();
            return found == null ? null : new ArrayList<>(found);
        }
        finally
        {
            REMOVAL_IMPACT.remove();
        }
    }

    /**
     * Builds the schema-mutation registry: op name -> handler applied on the DCS
     * schema inside the BM write transaction. Each handler is the exact call the
     * former applySchemaMutation switch made. Alias pairs (add_chart /
     * add_settings_chart, add_order / add_settings_order, select_field /
     * add_settings_selected_field, ...) are separate entries sharing one handler.
     */
    private Map<String, MutationHandler> buildMutationRegistry()
    {
        Map<String, MutationHandler> m = new LinkedHashMap<>();
        reg(m, "add_dataset", (p, s, pr) -> doAddDataSet(p, s));
        reg(m, "add_nested_schema", (p, s, pr) -> doAddNestedSchema(p, s));
        reg(m, "add_schema_template", (p, s, pr) -> doAddSchemaTemplate(p, s));
        reg(m, "remove_schema_template", (p, s, pr) -> doRemoveSchemaTemplate(p, s));
        reg(m, "add_template_row", (p, s, pr) -> doAddTemplateRow(p, s));
        reg(m, "add_template_cell", (p, s, pr) -> doAddTemplateCell(p, s));
        reg(m, "add_field_template", (p, s, pr) -> doAddFieldTemplate(p, s));
        reg(m, "remove_field_template", (p, s, pr) -> doRemoveFieldTemplate(p, s));
        reg(m, "add_group_template", (p, s, pr) -> doAddGroupTemplate(p, s));
        reg(m, "add_total_template", (p, s, pr) -> doAddTotalTemplate(p, s));
        reg(m, "remove_total_template", (p, s, pr) -> doRemoveTotalTemplate(p, s));
        reg(m, "remove_group_template", (p, s, pr) -> doRemoveGroupTemplate(p, s));
        reg(m, "remove_nested_schema", (p, s, pr) -> doRemoveNestedSchema(p, s));
        reg(m, "add_union_item", (p, s, pr) -> doAddUnionItem(p, s));
        reg(m, "remove_union_item", (p, s, pr) -> doRemoveUnionItem(p, s));
        reg(m, "remove_dataset", (p, s, pr) -> doRemoveDataSet(p, s));
        reg(m, "add_data_source", (p, s, pr) -> doAddDataSource(p, s));
        reg(m, "remove_data_source", (p, s, pr) -> doRemoveDataSource(p, s));
        reg(m, "set_data_source_property", (p, s, pr) -> doSetDataSourceProperty(p, s));
        reg(m, "add_field", (p, s, pr) -> doAddField(p, s, pr));
        reg(m, "add_parameter", (p, s, pr) -> doAddParameter(p, s, pr));
        reg(m, "set_parameter", (p, s, pr) -> doSetParameter(p, s, pr));
        reg(m, "remove_parameter", (p, s, pr) -> doRemoveParameter(p, s));
        reg(m, "move_parameter", (p, s, pr) -> doMoveParameter(p, s));
        reg(m, "add_calculated_field", (p, s, pr) -> doAddCalculatedField(p, s));
        reg(m, "add_total", (p, s, pr) -> doAddTotal(p, s));
        reg(m, "add_appearance", (p, s, pr) -> doAddAppearance(p, s));
        reg(m, "add_grouping", (p, s, pr) -> doAddGrouping(p, s));
        reg(m, "add_filter", (p, s, pr) -> doAddFilter(p, s));
        reg(m, "add_user_field", (p, s, pr) -> doAddUserField(p, s));
        reg(m, "remove_user_field", (p, s, pr) -> doRemoveUserField(p, s));
        reg(m, "set_user_field", (p, s, pr) -> doSetUserField(p, s));
        reg(m, "add_settings_table", (p, s, pr) -> doAddSettingsStructureItem(p, s, "Table"));
        reg(m, "add_chart", (p, s, pr) -> doAddSettingsStructureItem(p, s, "Chart"));
        reg(m, "add_settings_chart", (p, s, pr) -> doAddSettingsStructureItem(p, s, "Chart"));
        reg(m, "add_order", (p, s, pr) -> doAddSettingsOrder(p, s));
        reg(m, "add_settings_order", (p, s, pr) -> doAddSettingsOrder(p, s));
        reg(m, "select_field", (p, s, pr) -> doAddSettingsSelectedField(p, s));
        reg(m, "add_settings_selected_field", (p, s, pr) -> doAddSettingsSelectedField(p, s));
        reg(m, "deselect_field", (p, s, pr) -> doRemoveSettingsSelectedField(p, s));
        reg(m, "remove_settings_selected_field", (p, s, pr) -> doRemoveSettingsSelectedField(p, s));
        reg(m, "add_variant", (p, s, pr) -> doAddSettingsVariant(p, s));
        reg(m, "add_settings_variant", (p, s, pr) -> doAddSettingsVariant(p, s));
        reg(m, "set_param_value", (p, s, pr) -> doSetSettingsParameter(p, s));
        reg(m, "set_settings_parameter", (p, s, pr) -> doSetSettingsParameter(p, s));
        reg(m, "remove_settings_item", (p, s, pr) -> doRemoveSettingsItem(p, s));
        reg(m, "remove_appearance", (p, s, pr) -> doRemoveConditionalAppearance(p, s));
        reg(m, "remove_conditional_appearance", (p, s, pr) -> doRemoveConditionalAppearance(p, s));
        reg(m, "set_field_appearance", (p, s, pr) -> doSetDataSetFieldAppearance(p, s));
        reg(m, "set_data_set_field_appearance", (p, s, pr) -> doSetDataSetFieldAppearance(p, s));
        reg(m, "set_output_param", (p, s, pr) -> doSetOutputParameter(p, s, pr));
        reg(m, "set_output_parameter", (p, s, pr) -> doSetOutputParameter(p, s, pr));
        reg(m, "add_filter_group", (p, s, pr) -> doAddSettingsFilterGroup(p, s));
        reg(m, "add_settings_filter_group", (p, s, pr) -> doAddSettingsFilterGroup(p, s));
        reg(m, "add_dataset_link", (p, s, pr) -> doAddDataSetLink(p, s));
        reg(m, "set_dataset_link_property", (p, s, pr) -> doSetDataSetLinkProperty(p, s));
        reg(m, "remove_dataset_link", (p, s, pr) -> doRemoveDataSetLink(p, s));
        reg(m, "set_dataset_property", (p, s, pr) -> doSetDataSetProperty(p, s));
        reg(m, "set_dataset_query", (p, s, pr) -> doSetDataSetQuery(p, s));
        reg(m, "remove_dataset_field", (p, s, pr) -> doRemoveDataSetField(p, s));
        reg(m, "set_calculated_field", (p, s, pr) -> doSetCalculatedField(p, s));
        reg(m, "remove_calculated_field", (p, s, pr) -> doRemoveCalculatedField(p, s));
        reg(m, "set_total_field", (p, s, pr) -> doSetTotalField(p, s));
        reg(m, "remove_total_field", (p, s, pr) -> doRemoveTotalField(p, s));
        reg(m, "clear_settings_selected_fields", (p, s, pr) -> doClearSettingsSelectedFields(p, s));
        reg(m, "remove_settings_filter", (p, s, pr) -> doRemoveSettingsFilter(p, s));
        reg(m, "remove_settings_order", (p, s, pr) -> doRemoveSettingsOrder(p, s));
        reg(m, "set_settings_item_user_mode", (p, s, pr) -> doSetSettingsItemUserMode(p, s));
        reg(m, "remove_settings_variant", (p, s, pr) -> doRemoveSettingsVariant(p, s));
        reg(m, "clone_settings_variant", (p, s, pr) -> doCloneSettingsVariant(p, s));
        reg(m, "rename_settings_variant", (p, s, pr) -> doRenameSettingsVariant(p, s));
        reg(m, "add_query_field", (p, s, pr) -> doAddQueryField(p, s, pr));
        reg(m, "remove_query_field", (p, s, pr) -> doRemoveQueryField(p, s, pr));
        reg(m, "add_query_condition", (p, s, pr) -> doAddQueryCondition(p, s, pr));
        reg(m, "remove_query_condition", (p, s, pr) -> doRemoveQueryCondition(p, s, pr));
        return Collections.unmodifiableMap(m);
    }

    private static void reg(Map<String, MutationHandler> m, String name, MutationHandler handler)
    {
        // Fail-fast on a duplicate key so the single source stays self-enforcing.
        if (m.containsKey(name))
        {
            throw new IllegalStateException("duplicate DCS mutation registration: " + name); //$NON-NLS-1$
        }
        m.put(name, handler);
    }
}
