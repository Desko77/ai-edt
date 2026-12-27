/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.swt.widgets.Display;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;
import ru.aiedt.mcp.server.wire.GsonHolder;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.support.UnreadArguments;
import ru.aiedt.mcp.server.support.MetadataMutationLock;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.support.FacadeHelpSearch;
import ru.aiedt.mcp.server.support.OperationContract;
import ru.aiedt.mcp.server.support.ParameterHelp;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.BmCommonFormPostCreate;
import ru.aiedt.mcp.server.support.BmCommonModuleGuards;
import ru.aiedt.mcp.server.support.BmDcsHelper;
import ru.aiedt.mcp.server.support.BmDefinedTypeHelper;
import ru.aiedt.mcp.server.support.BmEventSubscriptionHelper;
import ru.aiedt.mcp.server.support.BmExtensionHelper;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.FailureShape;
import ru.aiedt.mcp.server.support.MutatorIdempotency;
import ru.aiedt.mcp.server.support.MutatorIdempotencyStore;
import ru.aiedt.mcp.server.support.ToolCallScope;
import ru.aiedt.mcp.server.support.UiSync;
import ru.aiedt.mcp.server.support.BmFormGeneratorHelper;
import ru.aiedt.mcp.server.support.BmFormHelper;
import ru.aiedt.mcp.server.support.BmFormResourceHelper;
import ru.aiedt.mcp.server.support.DefaultLanguage;
import ru.aiedt.mcp.server.support.MetadataSynonym;
import ru.aiedt.mcp.server.support.BmHelpHelper;
import ru.aiedt.mcp.server.support.BmCommandInterfaceHelper;
import ru.aiedt.mcp.server.support.BmExportHelper;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.BmRightsHelper;
import ru.aiedt.mcp.server.support.BmSubsystemHelper;
import ru.aiedt.mcp.server.support.BmRouteMapHelper;
import ru.aiedt.mcp.server.support.BmTemplateHelper;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.EventStubGenerator;
import ru.aiedt.mcp.server.support.FormBaseSetup;
import ru.aiedt.mcp.server.support.FormEventRegistry;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;
import ru.aiedt.mcp.server.support.PictureValidator;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.TimeoutArgs;
import ru.aiedt.mcp.server.support.ToolGate;

/**
 * Single-entry constructor for metadata, forms, DCS, templates and extensions
 * - a unified constructor for edit_metadata operations.
 * <p>
 * Design rationale: a single tool with an {@code operation} discriminator
 * keeps the AI surface small (~59 operations behind one schema) and unifies
 * dryRun, batch and help semantics. Each operation routes to a dedicated
 * helper - {@link BmObjectHelper}, {@link BmDcsHelper}, {@link BmTemplateHelper},
 * {@link BmExtensionHelper}, plus the existing {@code BmFormHelper}.
 * <p>
 * Existing focused tools ({@code add_metadata_attribute},
 * {@code rename_metadata_object}, {@code delete_metadata_object},
 * {@code edit_form}) are kept as ergonomic shortcuts.
 * <p>
 * <b>Status (1.33):</b> dispatcher skeleton with the most-used object
 * operations wired (createObject, setObjectProperty, addObjectAttribute,
 * removeObjectAttribute, addTabularSection, removeTabularSection,
 * addTabularSectionAttribute, removeTabularSectionAttribute). DCS / Template /
 * Extension groups return precise "deferred" messages with API-availability
 * diagnostics; operations land in subsequent commits up to 1.39.
 */
public class EditMetadataTool implements IMcpTool
{
    public static final String NAME = "edit_metadata"; //$NON-NLS-1$

    /**
     * Single source of truth: operation name -> {group, help text, handler}.
     * Drives the allowlist (execute / batch existence gate + suggest), the
     * dispatch (op -> handler) and the help catalog, so those three can never
     * drift apart - the recurring "advertised but not dispatched / not
     * documented" bug class this registry was introduced to kill.
     */
    private final Map<String, OpEntry> registry = buildRegistry();

    /** BusinessProcess route-map ops, extracted as the first cluster of the Inc4 god-class split. */
    private final RouteMapOps routeMapOps = new RouteMapOps();
    private final TemplateOps templateOps = new TemplateOps();
    private final RoleOps roleOps = new RoleOps();
    private final CommandInterfaceOps commandInterfaceOps = new CommandInterfaceOps();
    private final PredefinedOps predefinedOps = new PredefinedOps();
    private final ContentOps contentOps = new ContentOps();
    private final ServiceOps serviceOps = new ServiceOps();
    private final ObjectOps objectOps = new ObjectOps();
    private final SpecializedOps specializedOps = new SpecializedOps();
    private final FormEventOps formEventOps = new FormEventOps();

    private final FormAppearanceOps formAppearanceOps = new FormAppearanceOps();
    private final FormCommandInterfaceOps formCommandInterfaceOps = new FormCommandInterfaceOps();
    private final FormCreateOps formCreateOps = new FormCreateOps();
    private final FormExcludedCommandsOps formExcludedCommandsOps = new FormExcludedCommandsOps();
    private final FormItemsOps formItemsOps = new FormItemsOps();
    private final MiscOps miscOps = new MiscOps();

    /** Handler for one operation. */
    @FunctionalInterface
    private interface OpHandler
    {
        String apply(Map<String, String> params);
    }

    /** One registry entry: help group, short help text (may be empty), handler. */
    private static final class OpEntry
    {
        final String group;
        final String help;
        final OpHandler handler;

        OpEntry(String group, String help, OpHandler handler)
        {
            this.group = group;
            this.help = help;
            this.handler = handler;
        }
    }

    /** Help-catalog group order - the only place operation groups are named. */
    private static final String[] OP_GROUP_ORDER = {
        "Objects", "Specialized", "Command interface", "Services HTTP/SOAP", "Forms", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "Templates", "BusinessProcess route map", "Extensions", "DCS", "Common" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    };

    /**
     * Parameters a batch operation takes from the outer call when it does not carry its own.
     * <p>
     * Named in one place because the facade's description promises inheritance, and this list is
     * what the promise means. What identifies WHERE an operation acts belongs here; what says WHAT
     * it writes does not.
     * </p>
     */
    static final String[] SHARED_BATCH_PARAMS = {
        "projectName", "ownerFqn", "formFqn", "dryRun" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    };

    /** The batch entry field naming the earlier operation a failure follows from. */
    static final String CAUSED_BY_OPERATION = "causedByOperation"; //$NON-NLS-1$

    /** The batch entry field marking a failure that follows from an earlier operation. */
    static final String DERIVED_FAILURE = "derivedFailure"; //$NON-NLS-1$

    /** The arguments through which an operation names the object it works on or refers to. */
    private static final String[] OBJECT_ADDRESS_PARAMS = {
        "ownerFqn", "parentFqn", "objectName", "formFqn", "bpFqn", "targetFqn", "objectFqn", "valueFqn" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
    };

    /**
     * The object an operation of a batch creates, when it is one that creates an object.
     *
     * @param operation the normalized operation name
     * @param opParams the operation's arguments
     * @return the created object's FQN ({@code Catalog.X}, {@code Catalog.X.Form.Y}), or
     *         <code>null</code> when the operation creates no object this can name
     */
    static String createdObjectOf(String operation, Map<String, String> opParams)
    {
        String name = JsonUtils.extractStringArgument(opParams, "name"); //$NON-NLS-1$
        if ("create_object".equals(operation)) //$NON-NLS-1$
        {
            String type = JsonUtils.extractStringArgument(opParams, "objectType"); //$NON-NLS-1$
            return type == null || type.isEmpty() || name == null || name.isEmpty() ? null
                : type + "." + name; //$NON-NLS-1$
        }
        if ("create_form".equals(operation)) //$NON-NLS-1$
        {
            String owner = JsonUtils.extractStringArgument(opParams, "ownerFqn"); //$NON-NLS-1$
            String form = JsonUtils.extractStringArgument(opParams, "formName"); //$NON-NLS-1$
            return owner == null || owner.isEmpty() || form == null || form.isEmpty() ? null
                : owner + ".Form." + form; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Which earlier operation of a batch left absent an object this operation addresses.
     *
     * @param opParams the failed operation's arguments
     * @param absent objects earlier operations previewed or failed to create, keyed by
     *            {@link #objectKey}, each with the index of that operation
     * @return the index of that earlier operation, or <code>null</code> when the operation addresses
     *         none of those objects
     */
    static Integer causedBy(Map<String, String> opParams, Map<String, Integer> absent)
    {
        if (absent.isEmpty())
        {
            return null;
        }
        for (String param : OBJECT_ADDRESS_PARAMS)
        {
            String address = JsonUtils.extractStringArgument(opParams, param);
            if (address == null || address.isEmpty())
            {
                continue;
            }
            String key = objectKey(address);
            for (Map.Entry<String, Integer> missing : absent.entrySet())
            {
                if (key.equals(missing.getKey()) || key.startsWith(missing.getKey() + ".")) //$NON-NLS-1$
                {
                    return missing.getValue();
                }
            }
        }
        return null;
    }

    /**
     * Compares FQNs the way the platform does: types in either language, names without regard to
     * case.
     *
     * @param fqn the FQN
     * @return the comparison key
     */
    static String objectKey(String fqn)
    {
        String normalized = MetadataTypeCatalog.normalizeFqn(fqn);
        return (normalized != null ? normalized : fqn).toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The first line of a batch answer when some operations failed.
     *
     * @param failed how many operations failed
     * @param total how many operations the batch had
     * @param preview <code>true</code> when every operation that ran was a preview
     * @return the message, before the list of failures
     */
    static String batchFailureText(int failed, int total, boolean preview)
    {
        String head = failed + " of " + total + " operations failed. "; //$NON-NLS-1$ //$NON-NLS-2$
        if (preview)
        {
            return head + "Nothing was written: every operation ran as a preview (dryRun) in its own " //$NON-NLS-1$
                + "transaction, so an object one operation would create does not exist for the next.\n"; //$NON-NLS-1$
        }
        return head + "Operations are NOT rolled back: the ones that succeeded are already applied.\n"; //$NON-NLS-1$
    }

    /** How many failed operations a batch names in its message before it says how many are left. */
    private static final int FAILURES_NAMED = 5;

    /**
     * The reason one failed batch entry carries.
     * <p>
     * An operation rejected before dispatch puts it in {@code error}; one that ran and refused puts
     * its whole answer in {@code response}, and the reason is that answer's own error member.
     * </p>
     *
     * @param entry the failed entry
     * @return the reason, or a stated absence; never <code>null</code>
     */
    static String reasonOf(Map<String, Object> entry)
    {
        Object direct = entry.get("error"); //$NON-NLS-1$
        if (direct != null && !direct.toString().isEmpty())
        {
            return direct.toString();
        }
        Object response = entry.get("response"); //$NON-NLS-1$
        if (response != null)
        {
            try
            {
                com.google.gson.JsonObject obj =
                    com.google.gson.JsonParser.parseString(response.toString()).getAsJsonObject();
                for (String member : new String[] { "error", "message" }) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    if (obj.has(member) && !obj.get(member).isJsonNull())
                    {
                        String text = obj.get(member).getAsString();
                        if (!text.isEmpty())
                        {
                            return text;
                        }
                    }
                }
            }
            catch (Exception notJson)
            {
                return response.toString();
            }
        }
        return "failed without saying why"; //$NON-NLS-1$
    }

    /**
     * Why each failed operation failed, for the message the batch demotes itself with.
     * <p>
     * The message used to point at batchResults[] instead of carrying this. The array is there, in
     * the structured payload - but the text channel gets a summary, and for a failure that summary
     * is the failure text alone. A caller reading text was therefore sent to an array it had not
     * been given, and the only way left was to reissue the operations one at a time, which is what
     * a batch exists to avoid.
     * </p>
     *
     * @param results one entry per operation, as put into batchResults
     * @return the lines naming the failures; never <code>null</code>
     */
    private static String whyEachFailed(List<Map<String, Object>> results)
    {
        StringBuilder sb = new StringBuilder();
        int named = 0;
        int unnamed = 0;
        for (Map<String, Object> entry : results)
        {
            if (!Boolean.FALSE.equals(entry.get("ok"))) //$NON-NLS-1$
            {
                continue;
            }
            if (Boolean.TRUE.equals(entry.get("skipped"))) //$NON-NLS-1$
            {
                // An operation the batch never reached did not fail; the stop that kept it is
                // said by the message this is appended to.
                continue;
            }
            if (named == FAILURES_NAMED)
            {
                unnamed++;
                continue;
            }
            sb.append("  [").append(entry.get("index")).append("] ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(entry.get("operation")).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(reasonOf(entry));
            if (entry.get(CAUSED_BY_OPERATION) != null)
            {
                sb.append(" (follows from [").append(entry.get(CAUSED_BY_OPERATION)) //$NON-NLS-1$
                    .append("], which did not create what this operation needs)"); //$NON-NLS-1$
            }
            sb.append('\n');
            named++;
        }
        if (unnamed > 0)
        {
            sb.append("  ...and ").append(unnamed) //$NON-NLS-1$
                .append(" more, each in batchResults[].\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Single constructor for metadata, forms, DCS, templates, extensions and reports. Pass operation=<name>; operation=help lists every operation and topic, and topic=parameters carries the full parameter rules. dryRun=true previews a call without applying it. Supports idempotent skip (propertyMismatch), cascade form cleanup (cascadeForms), object commands, form command-interface items, picture validation, batch operations and multi-language synonyms."; //$NON-NLS-1$
    }

    @Override
    public List<String> getGatedWriteNames()
    {
        return List.of(WRITE_DOOR);
    }

    /**
     * Describes every supported argument without executing an operation.
     *
     * @return the complete JSON input schema
     */
    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("operation", "Operation name; 'help' lists operations and topics.", true) //$NON-NLS-1$
            .stringProperty("projectName", "EDT project name (most operations).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("ownerFqn", //$NON-NLS-1$
                "FQN of the owning metadata object.") //$NON-NLS-1$
            .stringProperty("property", "add/remove_object_reference: list-valued; set/clear_object_reference: scalar.") //$NON-NLS-1$ //$NON-NLS-1$
            .stringProperty("valueFqn", "Referenced object FQN for reference and content operations.") //$NON-NLS-1$
            .stringProperty("autoRecord", //$NON-NLS-1$
                "add_exchange_plan_content: per-item auto change registration - Deny (default) or Allow.") //$NON-NLS-1$
            .stringProperty("use", "add_common_attribute_content: Auto (default)/Use/DontUse; schema parameter Auto/Always.") //$NON-NLS-1$
            .stringProperty("expression", //$NON-NLS-1$
                "Schema parameter value expression.") //$NON-NLS-1$
            .booleanProperty("valueListAllowed", //$NON-NLS-1$
                "Schema parameter accepts a value list.") //$NON-NLS-1$
            .booleanProperty("denyIncompleteValues", //$NON-NLS-1$
                "Schema parameter refuses incomplete values.") //$NON-NLS-1$
            .stringProperty("subsystems", //$NON-NLS-1$
                "set_subsystems_order: comma-separated top-level subsystems in the wanted " //$NON-NLS-1$
                    + "leading order.") //$NON-NLS-1$
            .stringProperty("subsystem", //$NON-NLS-1$
                "The subsystem whose command interface or section visibility to change.") //$NON-NLS-1$
            .stringProperty("command", //$NON-NLS-1$
                "The command to place or show: CommonCommand.X or an object command such " //$NON-NLS-1$
                    + "as Catalog.X.Command.Y.") //$NON-NLS-1$
            .stringProperty("group", "create_object_command/set_command_placement/set_command_order: group name, token or CommandGroup.<name>.") //$NON-NLS-1$
            .stringProperty("commands", "set_command_order: JSON command FQNs; set_excluded_commands: JSON names, case-insensitive; empty clears under mode=replace.") //$NON-NLS-1$
            .stringProperty("visible", //$NON-NLS-1$
                "true shows, false hides, for the visibility operations.") //$NON-NLS-1$
            .stringProperty("role", "Visibility operations: optional role FQN; sets that role's value, not the common one.") //$NON-NLS-1$ //$NON-NLS-1$
            .stringProperty("objectType", "English-singular metadata type for createObject.") //$NON-NLS-1$
            .stringProperty("name", //$NON-NLS-1$
                "Name of the new element (createObject / addObjectAttribute / ...).") //$NON-NLS-1$
            .stringProperty("synonym", //$NON-NLS-1$
                "Synonym for a newly created object or field.") //$NON-NLS-1$
            .objectProperty("properties", //$NON-NLS-1$
                "create_object: a JSON object of property name to value, applied in " //$NON-NLS-1$
                    + "the creating transaction.") //$NON-NLS-1$
            .booleanProperty("server", //$NON-NLS-1$
                "create_object CommonModule: the Server context.") //$NON-NLS-1$
            .booleanProperty("externalConnection", //$NON-NLS-1$
                "create_object CommonModule: the External connection context.") //$NON-NLS-1$
            .booleanProperty("clientOrdinaryApplication", //$NON-NLS-1$
                "create_object CommonModule: the Client (ordinary application) context.") //$NON-NLS-1$
            .booleanProperty("serverCall", //$NON-NLS-1$
                "create_object CommonModule: whether server procedures are callable from the client.") //$NON-NLS-1$
            .booleanProperty("global", //$NON-NLS-1$
                "create_object CommonModule: the Global flag. Not an execution context on its own.") //$NON-NLS-1$
            .booleanProperty("privileged", //$NON-NLS-1$
                "create_object CommonModule: privileged mode.") //$NON-NLS-1$
            .stringProperty("propertyName", //$NON-NLS-1$
                "set_object_property: which property to set.") //$NON-NLS-1$
            .stringProperty("propertyValue", "Text/JSON; localized default-language text or language map.") //$NON-NLS-1$
            .stringProperty("listMode", //$NON-NLS-1$
                "List operation: replace (default), add, remove, clear.") //$NON-NLS-1$
            .stringProperty("type", "Attribute-creating ops / set_object_type: String, Number, Date, Boolean, UUID, CatalogRef.X, or comma-separated.") //$NON-NLS-1$
            .booleanProperty("multiLine", //$NON-NLS-1$
                "Multi-line input mode for the attribute (BasicFeature.multiLine). Optional.") //$NON-NLS-1$
            .booleanProperty("auto_borrow", //$NON-NLS-1$
                "add_object_attribute / add_tabular_section_attribute: borrow a missing referenced " //$NON-NLS-1$
                    + "type into an extension (default true).") //$NON-NLS-1$
            .integerProperty("length", "String/BinaryData max length (0 = unlimited, default 0).") //$NON-NLS-1$
            .integerProperty("precision", "Number total digits (default 10).") //$NON-NLS-1$
            .integerProperty("fractionDigits", "Number fraction digits (default 0).") //$NON-NLS-1$
            .booleanProperty("nonNegative", "Number: non-negative only (default false).") //$NON-NLS-1$
            .stringProperty("dateFractions", "Date fractions (default Date).") //$NON-NLS-1$
            .stringProperty("allowedLength", "String length kind (default Variable).") //$NON-NLS-1$
            .stringProperty("fillChecking", //$NON-NLS-1$
                "Fill-check mode for a new field: DontCheck or ShowError.") //$NON-NLS-1$
            .stringProperty("fullTextSearch", "Attribute ops: DontUse | Use (optional).") //$NON-NLS-1$
            .stringProperty("indexing", //$NON-NLS-1$
                "Index mode for a new field: DontIndex, Index or IndexWithAdditionalOrder.") //$NON-NLS-1$
            .stringProperty("toolTip", "Attribute ops: tooltip text (stored under 'ru').") //$NON-NLS-1$
            .stringProperty("comment", "Attribute ops: developer comment.") //$NON-NLS-1$
            .stringProperty("formFqn", "FQN of the form for form operations.") //$NON-NLS-1$
            .stringProperty("itemPath", "set_excluded_commands: form / FormCommandPanelGlobalCommands / Item.<name>.") //$NON-NLS-1$
            .stringProperty("mode", //$NON-NLS-1$
                "set_excluded_commands: replace (default), add or remove; " //$NON-NLS-1$
                    + "add/remove need at least one name in commands.") //$NON-NLS-1$
            .stringProperty("itemNames", //$NON-NLS-1$
                "add_form_appearance_rule: form items to style, comma-separated; omitted = whole form.") //$NON-NLS-1$
            .stringProperty("field", "add/remove_form_appearance_rule: data path the condition reads.") //$NON-NLS-1$
            .integerProperty("index", //$NON-NLS-1$
                "remove_form_appearance_rule: 0-based rule index.") //$NON-NLS-1$
            .booleanProperty("keyParameter", "add_form_parameter: key parameter (default false).") //$NON-NLS-1$
            .stringProperty("formName", //$NON-NLS-1$
                "Form name for createForm.") //$NON-NLS-1$
            .stringProperty("formType", "create_form: ORDINARY or MANAGED (default MANAGED). Legacy purpose values are normalized to MANAGED.") //$NON-NLS-1$
            .stringProperty("layout", //$NON-NLS-1$
                "Form layout for createForm: auto (typed defaults)/empty (manual layout)/standard.") //$NON-NLS-1$
            .stringProperty("purpose", "create_form: ItemForm/ListForm/ChoiceForm/FolderForm/RecordSetForm/RecordForm/Generic.") //$NON-NLS-1$
            .booleanProperty("setAsDefault", //$NON-NLS-1$
                "Set this form as the owner's default form (createForm).") //$NON-NLS-1$
            .stringProperty("templateName", //$NON-NLS-1$
                "Template name.") //$NON-NLS-1$
            .stringProperty("templateType", //$NON-NLS-1$
                "Template type for addTemplate: SpreadsheetDocument/TextDocument/BinaryData/ActiveDocument/GraphicalSchema/DataCompositionSchema/DataCompositionAppearanceTemplate/GeographicalSchema/HTMLDocument/AddIn.") //$NON-NLS-1$
            .stringProperty("content", "TextDocument/HTMLDocument body: filled on create, replaced by set_template_content, read by get_template_content.") //$NON-NLS-1$
            // create_route_map parameters (BusinessProcess Flowchart.scheme).
            .stringProperty("points", //$NON-NLS-1$
                "create_route_map: JSON array of route points, laid out top to bottom.") //$NON-NLS-1$
            .stringProperty("transitions", //$NON-NLS-1$
                "create_route_map: JSON array of transitions.") //$NON-NLS-1$
            .stringProperty("bpFqn", "create/get/remove_route_map: BusinessProcess FQN (alias of ownerFqn).") //$NON-NLS-1$
            .booleanProperty("overwrite", //$NON-NLS-1$
                "create_route_map: replace an existing Flowchart.scheme (default false - refuses to clobber).") //$NON-NLS-1$
            // set_task_addressing parameters (the addressing of a Task, or of the Task a BP owns).
            .stringProperty("addressingRegister", "set_task_addressing: InformationRegister FQN.") //$NON-NLS-1$
            .stringProperty("addressingAttributes", "set_task_addressing: JSON array of {name,type,dimension}.") //$NON-NLS-1$
            .stringProperty("mainAddressingAttribute", "set_task_addressing: the attribute that addresses the task.") //$NON-NLS-1$
            .stringProperty("currentPerformer", "set_task_addressing: SessionParameter FQN of the current performer.") //$NON-NLS-1$
            .stringProperty("tabularSection", "Tabular-section name for TS attribute ops (alias tabularSectionName).") //$NON-NLS-1$
            .stringProperty("tabularSectionName", //$NON-NLS-1$
                "Tabular section name for TS operations.") //$NON-NLS-1$
            .stringProperty("topic", //$NON-NLS-1$
                "Help topic name (use with operation=help).") //$NON-NLS-1$
            // 1.43: create_http_service parameters (composite HTTPService creation).
            .stringProperty("rootURL", //$NON-NLS-1$
                "create_http_service: service root URL (no leading slashes - platform rejects them). Default '<name>'.") //$NON-NLS-1$
            .stringProperty("aliases", //$NON-NLS-1$
                "create_http_service: comma-separated alias paths (optional).") //$NON-NLS-1$
            .booleanProperty("reuseSessions", //$NON-NLS-1$
                "create_http_service: reuse HTTP sessions across requests.") //$NON-NLS-1$
            .integerProperty("sessionMaxAge", //$NON-NLS-1$
                "create_http_service: session max age in seconds (optional).") //$NON-NLS-1$
            .stringProperty("commandParameterType", "create_object_command: parameter type; an unresolvable one fails the call.") //$NON-NLS-1$
            .stringProperty("dataObjectName", "add_data_set with dataSetType=Object: the object read; required there, refused otherwise.") //$NON-NLS-1$
            .stringProperty("conditionType", "add_conditional_appearance / add_appearance: comparison (default Equal); a partial condition is refused.") //$NON-NLS-1$
            .stringProperty("conditionValue", //$NON-NLS-1$
                "add_conditional_appearance / add_appearance: the value the condition compares " //$NON-NLS-1$
                    + "the field against.") //$NON-NLS-1$
            .stringProperty("appearance", "add_conditional_appearance/add_appearance/set_data_set_field_appearance: Name=Value pairs (TextColor, BackColor, BorderColor, Font, Format).") //$NON-NLS-1$
            .stringProperty("urlTemplateName", //$NON-NLS-1$
                "create_http_service: name of the initial URLTemplate. Default 'Template1'.") //$NON-NLS-1$
            .stringProperty("urlTemplate", "create_http_service / add_url_template: URL pattern with leading slash.") //$NON-NLS-1$
            .stringProperty("methodName", //$NON-NLS-1$
                "create_http_service: name of the initial Method. Default 'Get'.") //$NON-NLS-1$
            .stringProperty("httpMethod", "create_http_service/add_url_template_method: HTTP method (default GET); list: topic=parameters.") //$NON-NLS-1$
            .stringProperty("handler", //$NON-NLS-1$
                "Handler: a name for HTTP-service operations, a " //$NON-NLS-1$
                    + "CommonModule.<Module>.<Method> reference for set_event_subscription.") //$NON-NLS-1$
            .stringProperty("source", "set_event_subscription: comma-separated source type FQNs; replaces the source.") //$NON-NLS-1$
            .stringProperty("event", "Platform event (set_event_subscription) or form event; Russian names accepted.") //$NON-NLS-1$ //$NON-NLS-1$
            .booleanProperty("createModule", //$NON-NLS-1$
                "create_http_service: write Module.bsl for the service. Default true.") //$NON-NLS-1$
            .booleanProperty("withHandlerStub", //$NON-NLS-1$
                "create_http_service/create_web_service: insert a stub handler in Module.bsl. Default true.") //$NON-NLS-1$
            .stringProperty("template", //$NON-NLS-1$
                "add_url_template: URL pattern (alias of urlTemplate for older call sites).") //$NON-NLS-1$
            // 1.43: create_web_service parameters
            .stringProperty("namespace", "create_web_service: XML URI namespace.") //$NON-NLS-1$
            .stringProperty("operationName", "create_web_service: initial Operation name (default 'Default'); add_operation_parameter: existing Operation name.") //$NON-NLS-1$
            .booleanProperty("transactional", //$NON-NLS-1$
                "create_web_service Operation.Transactional flag. Default false.") //$NON-NLS-1$
            // 1.43.x audit A6: typed web-service operation parameters + return type.
            .stringProperty("returningValueType", "add_web_service_operation: XDTO return type QName; default the XSD string; HTTP services are untyped.") //$NON-NLS-1$
            .stringProperty("returningValueTypeNs", //$NON-NLS-1$
                "add_web_service_operation: namespace URI for returningValueType when " //$NON-NLS-1$
                    + "given as a bare local name.") //$NON-NLS-1$
            .stringProperty("valueType", "add_operation_parameter: XDTO value type QName; default XSD namespace.") //$NON-NLS-1$
            .stringProperty("valueTypeNs", //$NON-NLS-1$
                "add_operation_parameter: namespace URI for valueType when given as a bare " //$NON-NLS-1$
                    + "local name.") //$NON-NLS-1$
            .stringProperty("transferDirection", //$NON-NLS-1$
                "add_operation_parameter: direction IN/OUT/IN_OUT (default IN; optional).") //$NON-NLS-1$
            .booleanProperty("nillable", "add_operation_parameter: accepts xsi:nil (default false).") //$NON-NLS-1$
            // 1.43.x audit A3: CalculationRegister recalculations.
            .stringProperty("recalculationName", "add_recalculation_dimension: existing Recalculation name.") //$NON-NLS-1$
            .stringProperty("registerDimension", "add_recalculation_dimension: existing CalculationRegister dimension name.") //$NON-NLS-1$
            // 1.43.x audit A3: predefined data items.
            .stringProperty("description", //$NON-NLS-1$
                "add_predefined_item: presentation/description of the predefined item (optional).") //$NON-NLS-1$
            .stringProperty("code", //$NON-NLS-1$
                "add_predefined_item: item code, a number or text by the owner's code type. " //$NON-NLS-1$
                + "Optional.") //$NON-NLS-1$
            .booleanProperty("isFolder", //$NON-NLS-1$
                "add_predefined_item: create as a group/folder (Catalog/ChartOfCharacteristicTypes only).") //$NON-NLS-1$
            // 1.43.x RSV-5.2 Tier 2: ChartOfAccounts predefined-account fields + subconto.
            .stringProperty("accountType", //$NON-NLS-1$
                "add_predefined_item (ChartOfAccounts): Active/Passive/ActivePassive (RU aliases ok). Optional.") //$NON-NLS-1$
            .booleanProperty("offBalance", //$NON-NLS-1$
                "add_predefined_item (ChartOfAccounts): off-balance account. Optional.") //$NON-NLS-1$
            .stringProperty("order", "add_predefined_item: display order; set_command_placement: 0-based position in group.") //$NON-NLS-1$ //$NON-NLS-1$
            .stringProperty("accountName", //$NON-NLS-1$
                "add/remove_predefined_account_subconto: the predefined account name") //$NON-NLS-1$
            .stringProperty("characteristicType", "add/remove_predefined_account_subconto: subconto predefined-item name.") //$NON-NLS-1$
            .booleanProperty("turnover", //$NON-NLS-1$
                "add_predefined_account_subconto: 'turnovers only' flag. Optional.") //$NON-NLS-1$
            // 1.43.1: Extensions group parameters (adopt_object / adopt_objects /
            // adopt_child / adopt_form_item / adopt_module). Previously these
            // were read from params but missing from the schema, so strict MCP
            // clients dropped them.
            .stringProperty("baseProjectName", //$NON-NLS-1$
                "Source configuration project for adopt_* operations (the extension's parent base config).") //$NON-NLS-1$
            .stringProperty("targetFqn", "adopt_*: child to adopt (composed when omitted); set_role_right/restriction: object the right applies to.") //$NON-NLS-1$ //$NON-NLS-1$
            // set_role_right parameters (previously read from params but absent from the
            // schema, so strict MCP clients dropped them and the op was uncallable).
            .stringProperty("rightName", //$NON-NLS-1$
                "Access right on targetFqn - Read, Insert, Update, Delete, View, Edit and others; " //$NON-NLS-1$
                + "Russian names accepted and normalised.") //$NON-NLS-1$ //$NON-NLS-1$
            .booleanProperty("value", //$NON-NLS-1$
                "set_role_right: grant (true) or revoke (false) the right on targetFqn. Default true.") //$NON-NLS-1$
            .booleanProperty("cascadeDependencies", "set_role_right: also grant required rights.") //$NON-NLS-1$
            .stringProperty("condition", "set_restriction_template: RLS template; set_role_restriction: row-level condition; other role content is preserved.") //$NON-NLS-1$ //$NON-NLS-1$
            .stringProperty("objectFqn", "delete_metadata_object / rename_metadata_object: object or child to remove or rename; Type.Name or Type.Name.ChildType.ChildName (Document.Order.Form.OrderForm) including Form, Template and Command. Alias of targetFqn for adopt_*.") //$NON-NLS-1$
            .stringProperty("childKind", //$NON-NLS-1$
                "Child kind for adopt_child: Form/Attribute/TabularSection/Template/Command/Dimension/Resource.") //$NON-NLS-1$
            .stringProperty("containerFqn", //$NON-NLS-1$
                "remove_item, move_item: the form, alias of formFqn.") //$NON-NLS-1$
            // ---- Composition settings, for the operations run by dcs_workshop under an alias ----
            .stringProperty("parentPath", //$NON-NLS-1$
                "add_settings_group: the group to nest the new one inside, as " //$NON-NLS-1$
                    + "dot-separated group names.") //$NON-NLS-1$
            .stringProperty("variantName", "Settings variant to change; with several, name one.") //$NON-NLS-1$
            .stringProperty("userSettingID", "set_settings_parameter: user-setting identifier.") //$NON-NLS-1$
            .booleanProperty("reportAffectedSettings", "remove_data_set / remove_data_set_field / remove_schema_parameter / remove_calculated_field / remove_total_field: list settings still referencing the removed element (default true); false omits the list; settings stay unchanged.") //$NON-NLS-1$
            // ---- Parameters of the operations handed to a standalone tool
            //      (add_metadata_attribute / rename_metadata_object) ----
            .stringProperty("parentFqn", "add_metadata_attribute: the object the attribute is added to.") //$NON-NLS-1$
            .stringProperty("newName", //$NON-NLS-1$
                "rename_metadata_object: the name to give the object.") //$NON-NLS-1$
            .stringProperty("disableIndices", "rename_metadata_object: change numbers to skip with all their places.") //$NON-NLS-1$
            .integerProperty("maxResults", "rename_metadata_object: dry-run list cap (default 20; 0 = no cap).") //$NON-NLS-1$
            .booleanProperty("scanLeftovers", "rename_metadata_object: list plain-text traces left after the rename (default true).") //$NON-NLS-1$
            // ---- Form-operation parameters (add_field / add_button / add_table /
            //      add_decoration / add_dynamic_list_table / set_property / ...) ----
            .stringProperty("itemName", //$NON-NLS-1$
                "Form item name for set_property/add_form_event_handler " //$NON-NLS-1$
                    + "(field/table/button to act on).") //$NON-NLS-1$
            .stringProperty("attributeName", "Form attribute: column owner for add_form_attribute_column, or set_property target.") //$NON-NLS-1$ //$NON-NLS-1$
            .stringProperty("parentAttributeName", "add_form_attribute_column: parent ValueTable attribute (attributeName alias).") //$NON-NLS-1$
            .stringProperty("tableName", //$NON-NLS-1$
                "UI Table name for add_dynamic_list_table.") //$NON-NLS-1$
            .stringProperty("mainTable", "Dynamic-list main table FQN for add_dynamic_list_table.") //$NON-NLS-1$
            .stringProperty("commandName", "Form command: add_command_handler target, or an existing command add_button reuses.") //$NON-NLS-1$
            .stringProperty("title", //$NON-NLS-1$
                "Title / caption for a new form element (field / group / button / table).") //$NON-NLS-1$
            .stringProperty("parentName", "Parent container for add_field/group/button/table/decoration (default: form root).") //$NON-NLS-1$
            .stringProperty("elementType", //$NON-NLS-1$
                "Element subtype for add_field, add_group and add_decoration.") //$NON-NLS-1$
            .stringProperty("dataPath", "Data path binding for add_field / add_table.") //$NON-NLS-1$
            .stringProperty("beforeName", //$NON-NLS-1$
                "For new elements, name one direct sibling in parentName (default: form root); missing/ambiguous siblings refuse in preview and write. Omit to append.") //$NON-NLS-1$
            .stringProperty("standardCommand", "Bind an add_button to a platform stock command.") //$NON-NLS-1$
            .stringProperty("handlerName", //$NON-NLS-1$
                "BSL handler procedure name for add_form_event_handler (default derived " //$NON-NLS-1$
                    + "from the event / item).") //$NON-NLS-1$
            .booleanProperty("writeStub", //$NON-NLS-1$
                "add_form_event_handler / add_command_handler: append the procedure to the form module. Default true.") //$NON-NLS-1$
            .stringProperty("picture", //$NON-NLS-1$
                "Picture reference for add_decoration elementType=Picture (StdPicture.X / " //$NON-NLS-1$
                    + "CommonPicture.X).") //$NON-NLS-1$
            .booleanProperty("hyperlink", //$NON-NLS-1$
                "Render a Label decoration / Label field as a clickable hyperlink. Default false.") //$NON-NLS-1$
            .booleanProperty("autoGenerateColumns", "add_table with dataPath: create a column per attribute.") //$NON-NLS-1$
            .booleanProperty("overwriteModel", "repair_report_schema: replace a differing schema (a backup is written first).") //$NON-NLS-1$
            .booleanProperty("dryRun", //$NON-NLS-1$
                "Preview the operation without applying it. Default false. Existing preset gates still apply.") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "remove_object / delete_metadata_object / rename_metadata_object: carries out the operation " //$NON-NLS-1$
                    + "instead of returning a preview; explicit dryRun=true keeps it a preview. " //$NON-NLS-1$
                    + "rename_metadata_object also previews when confirm is false.") //$NON-NLS-1$
            .booleanProperty("cascadeForms", //$NON-NLS-1$
                "Removing an attribute, tabular section or column: also remove the bound form " //$NON-NLS-1$
                    + "items.") //$NON-NLS-1$
            .booleanProperty("batch", "Run several operations in one call, each in its own transaction; a bad name stops the batch before anything runs.") //$NON-NLS-1$
            .booleanProperty("stopOnError", //$NON-NLS-1$
                "batch only: stop at the first failing operation instead of running the " //$NON-NLS-1$
                    + "rest.") //$NON-NLS-1$
            .stringProperty("runKey", //$NON-NLS-1$
                "Handle to a run already going, from a previous answer that came back " //$NON-NLS-1$
                    + "status=Pending.") //$NON-NLS-1$
            .integerProperty("timeoutSeconds", //$NON-NLS-1$
                "How long to wait before answering status=Pending with a runKey instead of " //$NON-NLS-1$
                    + "the result.") //$NON-NLS-1$
            .stringProperty("operations", //$NON-NLS-1$
                "batch=true payload: a JSON array of operation objects, each " //$NON-NLS-1$
                    + "{\"operation\":<name>, ...that op's own params}.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    /**
     * Polls this facade's own run in the update registry.
     * <p>
     * A batch and every single operation both wait on an entry this facade started. The operation
     * argument does not choose a different starter: {@code rename_metadata_object} is only where
     * the heavy gates look, and that tool does not read the key.
     * </p>
     *
     * @param domain the registry domain the key was found in
     * @param operation the operation argument; unused, a batch names none and every single
     *            operation polls the same way
     * @return {@code edit_metadata} when the key is in the update registry, or {@code null}
     */
    @Override
    public String resumes(String domain, String operation)
    {
        if (!PendingWorkRegistry.UPDATE.domain().equals(domain))
        {
            return null;
        }
        // A batch names no operation; every single operation polls the same entry.
        return NAME;
    }

    /**
     * Where an operation sends the call.
     * <p>
     * Renaming an object walks every reference in the configuration, so it is heavy; a batch may
     * carry any operation at all, including that one, and is treated as heavy without looking
     * inside. Everything else this facade does itself.
     * </p>
     *
     * @param arguments the call arguments
     * @return the tool the call reaches, or <code>null</code> when this facade runs it
     */
    @Override
    public String routesTo(Map<String, String> arguments)
    {
        boolean batch = false;
        try
        {
            batch = JsonUtils.extractBooleanArgument(arguments, "batch", false); //$NON-NLS-1$
        }
        catch (ArgumentValueRefusedException refused)
        {
            // Routing runs before the router's own try/catch. An unusable batch is not "batch":
            // execute() reads it again and answers the typed refusal inside the call's answer.
            batch = false;
        }
        if (batch)
        {
            return "rename_metadata_object"; //$NON-NLS-1$
        }
        String operation = JsonUtils.extractStringArgument(arguments, "operation"); //$NON-NLS-1$
        if (operation == null)
        {
            return null;
        }
        return "rename_metadata_object".equals(JsonUtils.normalizeOperationToken(operation)) //$NON-NLS-1$
            ? "rename_metadata_object" //$NON-NLS-1$
            : null;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        boolean batch = JsonUtils.extractBooleanArgument(params, "batch", false); //$NON-NLS-1$
        if (batch)
        {
            return executeBatchPending(params);
        }

        String operation = JsonUtils.extractStringArgument(params, "operation"); //$NON-NLS-1$
        if (operation == null || operation.isEmpty())
        {
            return ToolResult.error("operation is required. Pass operation=help for the catalog.") //$NON-NLS-1$
                .toJson();
        }
        // Accept camelCase (createObject, setObjectProperty) as well as the
        // canonical snake_case: LLMs frequently emit the camelCase form from the
        // tool description/examples. normalizeOperationToken leaves already
        // snake_case and single-word tokens (help) unchanged.
        String op = JsonUtils.normalizeOperationToken(operation.trim());
        if ("help".equalsIgnoreCase(op)) //$NON-NLS-1$
        {
            return handleHelp(params);
        }

        if (!registry.containsKey(op))
        {
            return ToolResult.error(
                "Unknown operation '" + op + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Call operation=help for the full list. " //$NON-NLS-1$
                    + "Did you mean: " + suggest(op) + "?") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }

        // Read the operation's declared booleans before the preset gate, the UI-thread branch and
        // the pending machinery: a value the operation cannot take must be refused before any
        // write or background dispatch, on the UI-thread path as well.
        refuseBadBooleansBeforeBackground(op, params);
        // Asked before the pending machinery and the mutation lock: a preset-blocked write is
        // refused having done nothing at all, and the refusal needs no workspace read.
        // A call that carries a runKey starts nothing: it collects the answer of an operation that
        // is already running, and an unknown key is answered "not found". It is not asked, so an
        // operation started before the preset changed still hands its result back.
        String presetGate = isResultPoll(params) ? null : presetWriteGate(op,
            JsonUtils.extractBooleanArgument(params, "dryRun", false)); //$NON-NLS-1$
        if (presetGate != null)
        {
            return gatedRejectJson(op, presetGate);
        }

        // On the UI thread already - run it here. Handing the work to a pool thread that then needs
        // this same thread would deadlock, and a caller that is on the UI thread is not an MCP
        // client with a patience to run out.
        if (Display.getCurrent() != null)
        {
            return applyOne(op, params);
        }
        return executeSinglePending(op, params);
    }

    /** Separator between the key and the value in a call identity. */
    private static final char EQUALS = '=';

    /** Separator between one key-value pair and the next in a call identity. */
    private static final char SEPARATOR = ';';

    /**
     * Runs one operation, handing back a runKey if it outlives the caller's patience.
     * <p>
     * On a configuration of some 13 thousand objects a single write can take longer than a client
     * will wait. What was reported is not a slow answer but a wrong one: the client stopped waiting
     * and said the operation had timed out, while the attribute it asked for was already on disk.
     * Nothing the server writes into a response can reach a caller who has stopped reading, so the
     * answer has to arrive earlier - a runKey, with the work still running behind it.
     * </p>
     * <p>
     * The run remembers the {@code operationId} its call was started under. A poll by
     * {@code runKey} alone is that keyed call's: it collects the run through the idempotency
     * store, which keeps the result under the key, so a repeat of the key after the poll has
     * consumed the run replays the result instead of writing again - and a repeat racing the poll
     * waits on it rather than starting a second run. A poll under another {@code operationId} is
     * refused: another key is another write, and this run's result is not its to replay.
     * </p>
     *
     * @param op the normalized operation name, never {@code null}
     * @param params the call parameters, never {@code null}
     * @return the operation result when it finishes in time, a Pending answer otherwise
     */
    private String executeSinglePending(String op, Map<String, String> params)
    {
        long softTimeoutMs = TimeoutArgs.readSeconds(params, 25, 5, 120) * 1000L;
        String providedRunKey = JsonUtils.extractStringArgument(params, "runKey"); //$NON-NLS-1$
        PendingWorkRegistry reg = PendingWorkRegistry.UPDATE;
        reg.pruneExpired();
        String runKey = (providedRunKey != null && !providedRunKey.isEmpty())
            ? providedRunKey
            : PendingWorkRegistry.computeRunKey("edit_metadata", op, callIdentity(params)); //$NON-NLS-1$

        PendingWorkRegistry.PendingEntry entry;
        if (providedRunKey != null && !providedRunKey.isEmpty())
        {
            entry = findPendingEntry(reg, runKey);
            if (entry == null)
            {
                return ToolResult.error("runKey not found - the operation either finished and its " //$NON-NLS-1$
                    + "result was already retrieved, or it expired. Re-issue it without runKey.") //$NON-NLS-1$
                    .toJson();
            }
            if (entry.workKind != null && !"edit_metadata".equals(entry.workKind)) //$NON-NLS-1$
            {
                // The registry is shared, and a key that names an update must not resume one as a
                // metadata call - resuming the wrong work is worse than not finding the key.
                return ToolResult.error("runKey belongs to " + entry.workKind //$NON-NLS-1$
                    + ", not to edit_metadata. Poll it with that tool - resuming it here would " //$NON-NLS-1$
                    + "answer for work this call never started.").toJson(); //$NON-NLS-1$
            }
            // The run remembers the key its call was started under, and a poll answers under it.
            String startedUnder = entry.operationId;
            if (startedUnder != null)
            {
                String mine = operationId();
                if (mine != null && !mine.equals(startedUnder))
                {
                    // Another key is another write. Answering this run under it would make that
                    // write's repeats replay this run's result, so the poll is refused by name.
                    return ToolResult.error("runKey was started under operationId '" + startedUnder //$NON-NLS-1$
                        + "'; polling it under another operationId would answer a different write " //$NON-NLS-1$
                        + "with this one's result. Poll it with that operationId or with none.") //$NON-NLS-1$
                        .toJson();
                }
                if (mine == null)
                {
                    // The poll carries no key, but the run it collects was started under one: the
                    // poll is that keyed call's, through the store. The store keeps the collected
                    // result under the key, so a repeat of it after this poll has consumed the run
                    // replays the result instead of writing again - and a repeat racing this poll
                    // waits on it instead of starting a second run.
                    return MutatorIdempotencyStore.INSTANCE.call(MutatorIdempotency.key(NAME, startedUnder),
                        () -> collect(reg, runKey, entry, op, softTimeoutMs),
                        MutatorIdempotencyStore.DEFAULT_WAITER_TIMEOUT_MS);
                }
            }
        }
        else
        {
            // The same call issued twice in a row is two requests, not one: the second must run
            // against the project as it stands now and answer for itself. Only a poll by runKey
            // replays what an earlier call started - and a call keyed by an operationId, which is
            // the same request sent again. The store that keys it answers a finished run from its
            // own cache; this is for the run it handed back as Pending and then evicted, so a
            // repeat under the same key finds the run finished here and replays it rather than
            // dropping it as a stale cache and writing a second time.
            PendingWorkRegistry.PendingEntry prior = findPendingEntry(reg, runKey);
            if (prior != null && prior.isDone())
            {
                String finished = keyed() ? replayUnlessFailed(prior) : null;
                if (finished != null)
                {
                    reg.remove(runKey, prior);
                    return finished;
                }
                reg.remove(runKey);
            }
            entry = reg.getOrStart(runKey, job -> applyOne(op, params));
            // The registry is shared with update_database: stamped, a status read of either kind
            // cannot name this entry as the other, and a key handed back resumes work of its own
            // kind rather than any entry the key happens to resolve.
            entry.workKind = NAME;
            // The poll arrives as edit_metadata. Stamping the heavy operation instead would let a
            // direct rename_metadata_object, which never reads the key, pass the heavy gates.
            entry.startedBy = NAME;
            // The key the call was started under, for the poll that collects this run: a call
            // under another key derives another runKey, so a coalesced entry always shares it.
            entry.operationId = operationId();
        }

        return collect(reg, runKey, entry, op, softTimeoutMs);
    }

    /** Reads one pending entry; package-private so a test tool can gate the read after it succeeds. */
    PendingWorkRegistry.PendingEntry findPendingEntry(PendingWorkRegistry reg, String runKey)
    {
        return reg.get(runKey);
    }

    /**
     * Waits for the run and collects it, or answers {@code Pending} with its key.
     *
     * @param reg the registry the run lives in
     * @param runKey the run's key
     * @param entry the run
     * @param op the normalized operation name
     * @param softTimeoutMs how long to wait before answering {@code Pending}
     * @return the run's result, or a {@code Pending} JSON with the key
     */
    private static String collect(PendingWorkRegistry reg, String runKey, PendingWorkRegistry.PendingEntry entry,
        String op, long softTimeoutMs)
    {
        String result;
        try
        {
            result = entry.await(softTimeoutMs);
        }
        catch (ArgumentValueRefusedException refused)
        {
            // await() already dropped this entry before throwing the typed refusal.
            throw refused;
        }
        if (result != null)
        {
            // The entry that was awaited, not whatever the key holds now: a repeat that started a
            // new run under the same key in between keeps its tracking.
            reg.remove(runKey, entry);
            return result;
        }
        return ToolResult.success()
            .put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
            .put(ru.aiedt.mcp.server.support.PendingEnvelope.MARK, true)
            .put("operation", op) //$NON-NLS-1$
            .put("runKey", runKey) //$NON-NLS-1$
            .put("elapsedMs", entry.elapsedMs()) //$NON-NLS-1$
            .put("message", "The operation is still running. Re-call edit_metadata with this " //$NON-NLS-1$
                + "runKey to collect its result. It has not been abandoned and it has not " //$NON-NLS-1$
                + "failed: whatever it writes is written whether or not this key is collected.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * The result of a finished run a keyed repeat may answer with, or <code>null</code> when the
     * run has to be made again.
     * <p>
     * A run that succeeded is the write the repeat asks for: its result is the repeat's answer,
     * and nothing is written a second time. A run that failed left nothing behind, and the repeat
     * is the retry the allow-retry policy permits - it runs again.
     * </p>
     *
     * @param prior the finished run, still held by the registry
     * @return its result to replay, or <code>null</code> to run the operation again
     */
    private static String replayUnlessFailed(PendingWorkRegistry.PendingEntry prior)
    {
        String finished = prior.await(1L);
        return finished != null && !FailureShape.looksFailed(finished) ? finished : null;
    }

    /**
     * The client {@code operationId} this call is keyed by, which makes a repeat of it the same
     * write rather than a second one.
     *
     * @return the key, or <code>null</code> when the call carries none
     */
    private static String operationId()
    {
        ToolCallScope scope = ToolCallScope.current();
        return scope == null ? null : scope.operationId();
    }

    /**
     * Whether this call is keyed by a client {@code operationId}.
     *
     * @return whether the call carries a key
     */
    private static boolean keyed()
    {
        String operationId = operationId();
        return operationId != null && !operationId.isBlank();
    }

    /**
     * The parameters that make two calls the same call.
     *
     * @param params the call parameters, never {@code null}
     * @return a stable rendering, never {@code null}
     */
    static String callIdentity(Map<String, String> params)
    {
        StringBuilder sb = new StringBuilder();
        for (String key : new java.util.TreeSet<>(params.keySet()))
        {
            // Neither of these says what is being asked for - one is how long to wait, the other
            // is the handle to a run already going.
            if ("runKey".equals(key) || "timeoutSeconds".equals(key)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            sb.append(key).append(EQUALS).append(params.get(key)).append(SEPARATOR);
        }
        return sb.toString();
    }

    /**
     * Applies one operation on the UI thread, under the mutation lock.
     *
     * @param op the normalized operation name, never {@code null}
     * @param params the call parameters, never {@code null}
     * @return the operation result as JSON, never {@code null}
     */
    private String applyOne(String op, Map<String, String> params)
    {
        // All operations require BM access on the UI thread. Hold the mutation lock across it so a
        // single op cannot slip in between two sub-operations of a concurrent batch (and vice versa),
        // and no longer than the start budget: a UI thread that never takes the write answers busy,
        // the lock is released, and the next writer is not held behind a wedged UI.
        String target = targetFor(op, params);
        MetadataMutationLock.acquire();
        try
        {
            return UiSync.write(target, uiStartBudgetMs, () -> {
                try
                {
                    return dispatch(op, params);
                }
                catch (Exception e)
                {
                    return answerFor(op, e);
                }
            });
        }
        catch (UiSync.UiBusyException refused)
        {
            // Nothing started, so nothing was changed; the tag keeps a busy refusal apart from
            // an unknown outcome, and the message names the operation's target.
            return UiSync.writeError(refused, target).toJson();
        }
        finally
        {
            MetadataMutationLock.release();
        }
    }

    /**
     * How long a write waits for the UI thread to start it, in milliseconds, before the operation
     * answers busy and lets go of the mutation lock. The default is {@link UiSync#DEFAULT_TIMEOUT_MS};
     * tests shorten it.
     */
    static volatile long uiStartBudgetMs = UiSync.DEFAULT_TIMEOUT_MS;

    /**
     * What the write of one operation, or of one entry of a batch, is about - for the refusals
     * that name it: the object or form the operation works on, and the operation.
     *
     * @param op the normalized operation name
     * @param params the operation's arguments
     * @return the target, never blank
     */
    static String targetFor(String op, Map<String, String> params)
    {
        String fqn = params.get("ownerFqn"); //$NON-NLS-1$
        if (fqn == null || fqn.isBlank()) fqn = params.get("objectFqn"); //$NON-NLS-1$
        if (fqn == null || fqn.isBlank()) fqn = params.get("formFqn"); //$NON-NLS-1$
        if (fqn == null || fqn.isBlank()) fqn = params.get("projectName"); //$NON-NLS-1$
        return (fqn == null || fqn.isBlank() ? op : fqn + " (" + op + ")"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The answer to an operation that threw.
     * <p>
     * A guard refusal - {@link MetadataGuards.BlockedGuardException}, thrown directly or wrapped by
     * the model on its way out of a write task - answers with its error, hint and structured tag,
     * the same fields the operation would have answered with had it caught the refusal itself.
     * Anything else is logged and answers with its message.
     * </p>
     *
     * @param op the operation name, never {@code null}
     * @param e what the operation threw, never {@code null}
     * @return the answer as JSON, never {@code null}
     */
    static String answerFor(String op, Exception e)
    {
        MetadataGuards.BlockedGuardException blocked = MetadataGuards.BlockedGuardException.unwrap(e);
        if (blocked != null)
        {
            MetadataGuards.Verdict v = blocked.verdict;
            ToolResult result = ToolResult.error(v.error != null ? v.error : "blocked") //$NON-NLS-1$
                .put("operation", op) //$NON-NLS-1$
                .put("hint", v.hint != null ? v.hint : ""); //$NON-NLS-1$ //$NON-NLS-2$
            if (v.tag != null)
            {
                result.put(v.tag.name, v.tag.data);
            }
            return result.toJson();
        }
        if (e instanceof ArgumentValueRefusedException)
        {
            // A refused argument is the caller's correction to make, not a server error; the same
            // level the background worker uses for this typed refusal.
            Activator.logInfo("edit_metadata refused an argument in operation " + op + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage());
            return ToolResult.error(e.getMessage()).toJson();
        }
        Activator.logError("edit_metadata error in operation " + op, e); //$NON-NLS-1$
        return ToolResult.error(TextSuggest.safeMessage(e)).toJson();
    }

    /**
     * What a batch cannot do, established before any of it runs.
     * <p>
     * Only what can be told without touching the project: an operation this tool does not have, an
     * entry that names no operation, an argument of a name neither the schema nor the operation map
     * knows, and an entry carrying the batch arguments themselves. Everything else - the object is
     * not there, the attribute name is taken - is visible only while running and stays where it
     * was, in {@code batchResults}.
     * </p>
     * <p>
     * The list is complete rather than first-wrong: a caller who fixes one typo and calls again to
     * meet the next has been made to pay twice for one reading.
     * </p>
     *
     * @param ops the parsed operations
     * @return one sentence per entry that cannot run, empty when the batch can be started
     */
    private java.util.List<String> whatCannotBeRun(java.util.List<Map<String, String>> ops)
    {
        java.util.List<String> refusals = new java.util.ArrayList<>();
        java.util.Set<String> declared = declaredArgumentNames();
        boolean namesKnown = OperationParameters.available() && !declared.isEmpty();
        for (int i = 0; i < ops.size(); i++)
        {
            Map<String, String> opParams = ops.get(i);
            String subOp = JsonUtils.normalizeOperationToken(
                JsonUtils.extractStringArgument(opParams, "operation")); //$NON-NLS-1$
            if (subOp == null || subOp.isEmpty())
            {
                refusals.add("[" + i + "] names no operation"); //$NON-NLS-1$ //$NON-NLS-2$
                continue;
            }
            if (!registry.containsKey(subOp))
            {
                refusals.add("[" + i + "] unknown operation '" + subOp + "', did you mean " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + suggest(subOp) + "?"); //$NON-NLS-1$
                continue;
            }
            if (opParams.containsKey("batch") || opParams.containsKey("operations")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                refusals.add("[" + i + "] " + subOp + ": a batch entry cannot carry batch or " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "operations of its own"); //$NON-NLS-1$
            }
            if (!namesKnown)
            {
                continue;
            }
            java.util.Set<String> accepted = new java.util.HashSet<>(declared);
            for (String entry : OperationParameters.of(FACADE_CLASS, subOp))
            {
                accepted.add(OperationParameters.nameOf(entry));
            }
            // An operation the map says nothing about is left alone: silence there is an absence of
            // record, not a statement that the operation takes no arguments.
            if (OperationParameters.of(FACADE_CLASS, subOp).isEmpty())
            {
                continue;
            }
            for (String key : opParams.keySet())
            {
                if (!accepted.contains(key))
                {
                    refusals.add("[" + i + "] " + subOp + ": no argument named '" + key + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                }
            }
        }
        return refusals;
    }

    /** The class name the operation-parameter map keys this facade by. */
    private static final String FACADE_CLASS = "EditMetadataTool"; //$NON-NLS-1$

    /**
     * Refuses a schema-declared boolean argument with an unusable value before the preset gate,
     * the UI-thread branch and the worker pool.
     * <p>
     * The operation handlers run in the background or on the UI thread, where the shared
     * extractor's refusal would be caught by the per-operation error handler instead of reaching
     * the caller as the call's own refusal. Putting this read before the preset gate means a
     * malformed argument is answered first, and before an operation can start on either route.
     * {@code value} is checked only for {@code set_role_right}, where it is boolean; the object
     * and form operations accept the same name as a free-form property value.
     * </p>
     *
     * @param operation the normalized operation name
     * @param params the operation's arguments
     */
    private void refuseBadBooleansBeforeBackground(String operation, Map<String, String> params)
    {
        if (params == null || params.isEmpty())
        {
            return;
        }
        Map<String, String> checked = new LinkedHashMap<>(params);
        if (!"set_role_right".equals(operation)) //$NON-NLS-1$
        {
            checked.remove("value"); //$NON-NLS-1$
        }
        JsonUtils.validateDeclaredBooleanArguments(getInputSchema(), checked);
    }

    /**
     * Refuses the boolean arguments of every batch entry before the batch is handed to the worker
     * pool. The batch is parsed once by the caller for both this pass and the body, so an
     * unreadable batch is reported there and its warning is logged once.
     *
     * @param ops the parsed batch entries
     */
    private void refuseBadBatchBooleansBeforeBackground(List<Map<String, String>> ops)
    {
        for (Map<String, String> opParams : ops)
        {
            String subOp = JsonUtils.normalizeOperationToken(
                JsonUtils.extractStringArgument(opParams, "operation")); //$NON-NLS-1$
            refuseBadBooleansBeforeBackground(subOp, opParams);
        }
    }

    /**
     * Every argument name this facade declares in its own schema.
     *
     * @return the names, or an empty set when the schema cannot be read
     */
    private java.util.Set<String> declaredArgumentNames()
    {
        java.util.Set<String> names = new java.util.HashSet<>();
        try
        {
            com.google.gson.JsonElement parsed =
                com.google.gson.JsonParser.parseString(getInputSchema());
            com.google.gson.JsonElement properties =
                parsed.getAsJsonObject().get("properties"); //$NON-NLS-1$
            if (properties != null && properties.isJsonObject())
            {
                names.addAll(properties.getAsJsonObject().keySet());
            }
        }
        catch (RuntimeException notJson)
        {
            // An unreadable schema switches the name check off rather than refusing every batch.
            Activator.logWarning("the batch check could not read the schema: " + notJson); //$NON-NLS-1$
        }
        return names;
    }

    /**
     * Parks the batch body before it applies anything, when a test has set it.
     * <p>
     * Production leaves it {@code null}. By the time it runs, the entry already carries
     * {@code startedBy}, so a poll can be admitted while the body has not applied an operation.
     * </p>
     */
    static volatile Runnable beforeBatchApply;

    /**
     * Direct entry point kept for callers that hold the raw batch payload, such as the preset
     * tests. Production parses once in {@link #executeBatchPending} and calls the overload below.
     *
     * @param params the call arguments
     * @param job the job entry to report progress on, may be <code>null</code>
     * @return the batch result
     */
    private String executeBatch(Map<String, String> params,
        PendingWorkRegistry.PendingEntry job)
    {
        String operationsRaw = JsonUtils.extractStringArgument(params, "operations"); //$NON-NLS-1$
        if (operationsRaw == null || operationsRaw.isEmpty())
        {
            return ToolResult.error("batch=true requires `operations` parameter").toJson(); //$NON-NLS-1$
        }
        java.util.List<Map<String, String>> ops = null;
        RuntimeException parseFailure = null;
        try
        {
            ops = parseBatchOperations(operationsRaw, params);
        }
        catch (RuntimeException unreadable)
        {
            parseFailure = unreadable;
        }
        return executeBatch(params, job, ops, parseFailure);
    }

    /**
     * Sequential batch mode: applies a list of operations one by one. Each
     * sub-operation runs in its own BM transaction; on per-op failure the
     * batch continues by default and records the failure in {@code batchResults}.
     * With {@code stopOnError=true} it stops at the first failure and marks the
     * remaining operations {@code skipped=true}.
     * <p>
     * <b>Not transactional.</b> Successful ops are committed even when a later op
     * fails; there is no rollback of the batch. {@code stopOnError} only bounds
     * how far it gets, it does not undo what already ran.
     * <p>
     * The {@code operations} parameter is expected as a flat string of
     * lines, each {@code "<operation> key1=value1 key2=value2"}. JSON-array
     * parsing is also accepted: {@code operations=[{"operation":"...", ...}]}.
     */
    private String executeBatch(Map<String, String> params,
        PendingWorkRegistry.PendingEntry job, java.util.List<Map<String, String>> ops,
        RuntimeException parseFailure)
    {
        Runnable pause = beforeBatchApply;
        if (pause != null)
        {
            pause.run();
        }
        if (parseFailure != null)
        {
            if (parseFailure instanceof IllegalArgumentException)
            {
                return ToolResult.error("This batch was not started: " //$NON-NLS-1$
                    + parseFailure.getMessage() + " Nothing was changed in the project.") //$NON-NLS-1$
                    .toJson();
            }
            throw parseFailure;
        }
        if (ops == null || ops.isEmpty())
        {
            return ToolResult.error("batch operations parsed empty - check format").toJson(); //$NON-NLS-1$
        }
        java.util.List<String> unrunnable = whatCannotBeRun(ops);
        if (!unrunnable.isEmpty())
        {
            return ToolResult
                .error("This batch was not started: " + unrunnable.size() //$NON-NLS-1$
                    + " of its " + ops.size() + " operations cannot run as written. Nothing was " //$NON-NLS-1$ //$NON-NLS-2$
                    + "changed in the project. " + String.join("; ", unrunnable)) //$NON-NLS-1$ //$NON-NLS-2$
                .put("notStarted", Integer.valueOf(ops.size())) //$NON-NLS-1$
                .put("refusedBeforeRunning", unrunnable) //$NON-NLS-1$
                .toJson();
        }
        // A preset-blocked write is told before the batch starts, on the same terms as a batch that
        // cannot run as written: reading and previewing entries stay possible, so only the blocked
        // ones are named. dryRun inherits from the outer call exactly as the dispatch below
        // inherits it, and the door is asked once so an allowed batch reads no preset per entry.
        String batchPresetGate = ToolGate.gateWriteDoor(WRITE_DOOR);
        if (batchPresetGate != null)
        {
            boolean outerDryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
            java.util.List<String> presetBlocked = new java.util.ArrayList<>();
            for (int i = 0; i < ops.size(); i++)
            {
                Map<String, String> opParams = ops.get(i);
                String subOp = JsonUtils.normalizeOperationToken(
                    JsonUtils.extractStringArgument(opParams, "operation")); //$NON-NLS-1$
                boolean entryDryRun = opParams.containsKey("dryRun") //$NON-NLS-1$
                    ? JsonUtils.extractBooleanArgument(opParams, "dryRun", false) //$NON-NLS-1$
                    : outerDryRun;
                if (presetWriteGate(subOp, entryDryRun) != null)
                {
                    presetBlocked.add("[" + i + "] " + subOp); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            if (!presetBlocked.isEmpty())
            {
                return ToolResult
                    .error(batchPresetGate + " This batch was not started: " + presetBlocked.size() //$NON-NLS-1$
                        + " of its " + ops.size() + " operations are writes the active preset has " //$NON-NLS-1$ //$NON-NLS-2$
                        + "switched off. Nothing was changed in the project. " //$NON-NLS-1$
                        + String.join("; ", presetBlocked)) //$NON-NLS-1$
                    .put("notStarted", Integer.valueOf(ops.size())) //$NON-NLS-1$
                    .put("presetBlocked", presetBlocked) //$NON-NLS-1$
                    .toJson();
            }
        }
        boolean stopOnError = JsonUtils.extractBooleanArgument(params, "stopOnError", false); //$NON-NLS-1$
        java.util.List<Map<String, Object>> results = new java.util.ArrayList<>();
        Map<String, Integer> absent = new LinkedHashMap<>();
        boolean anyApplied = false;
        int okCount = 0;
        int failCount = 0;
        int stoppedAt = -1;
        // Why the batch stopped before an operation it never reached: the UI thread did not start
        // that operation's write, or the call was cancelled or answered before it could. The
        // operation is not a failure - it did not run - and the batch does not go on queueing the
        // rest behind a UI thread that is not taking writes, holding the mutation lock all the while.
        String stoppedBecause = null;
        // Hold the mutation lock across the whole batch so no other edit applies a change between
        // two of its sub-operations. The lock is reentrant, so this is safe even if the batch runs
        // inside another exclusive section.
        MetadataMutationLock.acquire();
        try
        {
        for (int i = 0; i < ops.size(); i++)
        {
            Map<String, String> opParams = ops.get(i);
            // #4: accept camelCase sub-operations in batch too. The single-op
            // path normalizes at execute(); batch dispatches here directly, so
            // normalize the sub-operation as well.
            String subOp = JsonUtils.normalizeOperationToken(
                JsonUtils.extractStringArgument(opParams, "operation")); //$NON-NLS-1$
            noteProgress(job, i, ops.size(), subOp, okCount, failCount);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", i); //$NON-NLS-1$
            entry.put("operation", subOp); //$NON-NLS-1$
            if (subOp == null || subOp.isEmpty() || !registry.containsKey(subOp))
            {
                entry.put("ok", false); //$NON-NLS-1$
                entry.put("error", "unknown or empty operation"); //$NON-NLS-1$ //$NON-NLS-2$
                failCount++;
                results.add(entry);
                if (stopOnError)
                {
                    stoppedAt = i;
                    break;
                }
                continue;
            }
            // Store the normalized op so downstream dispatch sees snake_case.
            opParams.put("operation", subOp); //$NON-NLS-1$
            // Inherit shared parameters from the outer call when individual ops omit them.
            // formFqn belongs here as much as ownerFqn does: every Forms operation requires it, so
            // without it a batch of them fails whole while the same operations pass one at a time -
            // reported from two workspaces in two days.
            for (String shared : SHARED_BATCH_PARAMS)
            {
                if (!opParams.containsKey(shared) && params.containsKey(shared))
                {
                    opParams.put(shared, params.get(shared));
                }
            }
            try
            {
                // One bounded write per entry: the UI thread has the start budget to take it, and
                // between entries it is free to pump its events. A raw syncExec held the mutation
                // lock for as long as the UI stayed wedged, and every other writer with it.
                String json = UiSync.write(targetFor(subOp, opParams), uiStartBudgetMs, () -> {
                    try
                    {
                        return dispatch(subOp, opParams);
                    }
                    catch (Exception e)
                    {
                        if (e instanceof ArgumentValueRefusedException)
                        {
                            Activator.logInfo("batch op " + subOp //$NON-NLS-1$
                                + " refused an argument: " + e.getMessage()); //$NON-NLS-1$
                        }
                        else
                        {
                            Activator.logError("batch op " + subOp + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
                        }
                        return ToolResult.error(TextSuggest.safeMessage(e)).toJson();
                    }
                });
                entry.put("response", json); //$NON-NLS-1$
                boolean isOk = false;
                try
                {
                    com.google.gson.JsonObject obj = com.google.gson.JsonParser
                        .parseString(json).getAsJsonObject();
                    isOk = obj.has("success") && obj.get("success").getAsBoolean(); //$NON-NLS-1$ //$NON-NLS-2$
                }
                catch (Exception parseEx)
                {
                    // Fallback to naive substring check if response is non-JSON
                    isOk = json != null && json.contains("\"success\":true"); //$NON-NLS-1$
                }
                entry.put("ok", isOk); //$NON-NLS-1$
                boolean preview = JsonUtils.extractBooleanArgument(opParams, "dryRun", false); //$NON-NLS-1$
                anyApplied |= !preview;
                if (isOk)
                {
                    okCount++;
                }
                else
                {
                    failCount++;
                    Integer cause = causedBy(opParams, absent);
                    if (cause != null)
                    {
                        entry.put(DERIVED_FAILURE, Boolean.TRUE);
                        entry.put(CAUSED_BY_OPERATION, cause);
                    }
                }
                String created = createdObjectOf(subOp, opParams);
                if (created != null && (preview || !isOk))
                {
                    absent.putIfAbsent(objectKey(created), Integer.valueOf(i));
                }
            }
            catch (UiSync.UiBusyException busy)
            {
                // This operation's write never started, so nothing it would have changed was
                // changed; the operations before it are committed, as a batch always commits
                // them. The batch stops here rather than paying the same wait for every
                // remaining operation with the mutation lock held.
                stoppedBecause = busy.getMessage();
                stoppedAt = i;
                break;
            }
            catch (Exception e)
            {
                entry.put("ok", false); //$NON-NLS-1$
                entry.put("error", e.getMessage()); //$NON-NLS-1$
                failCount++;
            }
            results.add(entry);
            if (stopOnError && Boolean.FALSE.equals(entry.get("ok"))) //$NON-NLS-1$
            {
                stoppedAt = i;
                break;
            }
        }
        int skippedCount = 0;
        if (stoppedAt >= 0)
        {
            // Record the operations that did not run, so the caller sees exactly where the batch stopped,
            // which ops were skipped, and that earlier successful ops were NOT rolled back.
            // A batch stopped before an operation it never reached skips that operation too: it
            // did not fail, it did not run.
            for (int j = stoppedBecause != null ? stoppedAt : stoppedAt + 1; j < ops.size(); j++)
            {
                Map<String, Object> skipped = new LinkedHashMap<>();
                skipped.put("index", j); //$NON-NLS-1$
                skipped.put("operation", JsonUtils.normalizeOperationToken( //$NON-NLS-1$
                    JsonUtils.extractStringArgument(ops.get(j), "operation"))); //$NON-NLS-1$
                skipped.put("ok", false); //$NON-NLS-1$
                skipped.put("skipped", true); //$NON-NLS-1$
                if (stoppedBecause != null)
                {
                    skipped.put("skippedBecause", stoppedBecause); //$NON-NLS-1$
                }
                results.add(skipped);
                skippedCount++;
            }
        }
        ToolResult batchResult = ToolResult.success()
            .put("batch", true) //$NON-NLS-1$
            .put("ok", okCount) //$NON-NLS-1$
            .put("fail", failCount) //$NON-NLS-1$
            .put("skipped", skippedCount) //$NON-NLS-1$
            .put("stoppedOnError", stoppedAt >= 0 && stoppedBecause == null) //$NON-NLS-1$
            .put("batchResults", results); //$NON-NLS-1$
        // What the batch demotes itself with, when something kept it from being clean: the stop
        // first, then the failures - one sentence for the text channel, as the detail is in the
        // structured members.
        String demotedWith = stoppedBecause == null ? null
            : "The batch stopped before operation " + stoppedAt + " (" //$NON-NLS-1$ //$NON-NLS-2$
                + JsonUtils.normalizeOperationToken(JsonUtils.extractStringArgument(ops.get(stoppedAt), "operation")) //$NON-NLS-1$
                + "): " + stoppedBecause + " " + (stoppedAt == 0 //$NON-NLS-1$
                    ? "No operation of the batch ran." //$NON-NLS-1$
                    : "The " + stoppedAt + " operation(s) before it are committed, because a batch " //$NON-NLS-1$ //$NON-NLS-2$
                        + "commits each operation separately."); //$NON-NLS-1$
        // The batch used to answer success:true whatever happened inside it - including
        // ok:0, fail:6, every single operation rejected. A caller reading the top-level
        // flag was told the edit went through when nothing had. The flag now means what
        // it says: every operation succeeded. The counts and batchResults[] still carry
        // the detail, so a partial run remains fully inspectable - it just no longer
        // passes for a clean one.
        if (failCount > 0)
        {
            String failures = batchFailureText(failCount, okCount + failCount + skippedCount, !anyApplied)
                + whyEachFailed(results);
            demotedWith = demotedWith == null ? failures : demotedWith + " " + whyEachFailed(results); //$NON-NLS-1$
        }
        if (stoppedBecause != null)
        {
            batchResult.put("stoppedBecause", stoppedBecause); //$NON-NLS-1$
        }
        if (demotedWith != null)
        {
            batchResult = batchResult.demote(demotedWith);
        }
        return batchResult.toJson();
        }
        finally
        {
            MetadataMutationLock.release();
        }
    }

    /**
     * Batch entry point with the async Pending mechanism. A batch of many or slow
     * operations can exceed the MCP HTTP timeout; the ops still apply (on a worker
     * thread) but the response - the batchResults - would be lost. So the batch runs
     * async under a runKey and, if it does not finish within the soft timeout
     * (timeoutSeconds, default 25), returns Pending JSON carrying that runKey. A retry
     * with the same runKey (or an identical re-issue - the key is derived from
     * projectName + operations) returns the final batchResults. Mirrors the Pending
     * pattern of update_database / find_references.
     */
    private String executeBatchPending(Map<String, String> params)
    {
        String operationsRaw = JsonUtils.extractStringArgument(params, "operations"); //$NON-NLS-1$
        if (operationsRaw == null || operationsRaw.isEmpty())
        {
            return ToolResult.error("batch=true requires `operations` parameter").toJson(); //$NON-NLS-1$
        }
        String providedRunKey = JsonUtils.extractStringArgument(params, "runKey"); //$NON-NLS-1$
        long softTimeoutMs = TimeoutArgs.readSeconds(params, 25, 5, 120) * 1000L;

        PendingWorkRegistry reg = PendingWorkRegistry.UPDATE;
        reg.pruneExpired();
        String runKey = (providedRunKey != null && !providedRunKey.isEmpty())
            ? providedRunKey
            : batchRunKey(params);

        PendingWorkRegistry.PendingEntry entry;
        if (providedRunKey != null && !providedRunKey.isEmpty())
        {
            // Explicit retry - poll the existing entry, do NOT restart the work.
            entry = reg.get(runKey);
            if (entry == null)
            {
                return ToolResult.error("runKey not found - the batch either completed and its result " //$NON-NLS-1$
                    + "was already retrieved, or it expired. Re-issue the batch without runKey.").toJson(); //$NON-NLS-1$
            }
            if (entry.workKind != null && !NAME.equals(entry.workKind))
            {
                // The registry is shared, and a key that names an update must not be waited on and
                // then removed as a batch. Resuming the wrong work is worse than not finding the key.
                return ToolResult.error("runKey belongs to " + entry.workKind //$NON-NLS-1$
                    + ", not to edit_metadata. Poll it with that tool - resuming it here would " //$NON-NLS-1$
                    + "answer for work this call never started.").toJson(); //$NON-NLS-1$
            }
        }
        else
        {
            // Parse once, here, so the boolean preflight and the worker see the same operations
            // and an unreadable batch is reported once rather than logging its parse warning twice.
            java.util.List<Map<String, String>> parsedOperations = null;
            RuntimeException batchParseFailure = null;
            try
            {
                parsedOperations = parseBatchOperations(operationsRaw, params);
            }
            catch (RuntimeException unreadable)
            {
                batchParseFailure = unreadable;
            }
            if (batchParseFailure == null)
            {
                refuseBadBatchBooleansBeforeBackground(parsedOperations);
            }
            // A fresh (non-runKey) resubmit of an identical batch that already completed but was
            // never retrieved must RE-RUN (project state may have moved on), not replay the stale
            // cached result - mirrors update_database's evict-then-dispatch.
            PendingWorkRegistry.PendingEntry prior = reg.get(runKey);
            if (prior != null && prior.isDone())
            {
                reg.remove(runKey);
            }
            final java.util.List<Map<String, String>> preparedOperations = parsedOperations;
            final RuntimeException preparedParseFailure = batchParseFailure;
            entry = reg.getOrStart(runKey, job -> {
                // Stamped before the body pauses, so a poll can see whose run this is even when
                // the worker entered before getOrStart returned to the caller.
                job.workKind = NAME;
                job.startedBy = NAME;
                return executeBatch(params, job, preparedOperations, preparedParseFailure);
            });
            entry.workKind = NAME;
            // The poll arrives as edit_metadata, including a batch that routes onward only so the
            // heavy gates know a rename may be inside. rename_metadata_object does not read the key.
            entry.startedBy = NAME;
        }

        String result;
        try
        {
            result = entry.await(softTimeoutMs);
        }
        catch (ArgumentValueRefusedException refused)
        {
            // await() already dropped this entry before throwing the typed refusal.
            throw refused;
        }
        if (result != null)
        {
            reg.remove(runKey);
            return result;
        }
        // Still running past the soft timeout - hand back a runKey to poll with.
        ToolResult pending = ToolResult.success()
            .put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
            .put(ru.aiedt.mcp.server.support.PendingEnvelope.MARK, true)
            .put("batch", true) //$NON-NLS-1$
            .put("runKey", runKey) //$NON-NLS-1$
            .put("elapsedMs", entry.elapsedMs()) //$NON-NLS-1$
            .put("message", "Batch still running - ops apply on a worker thread. Re-call edit_metadata " //$NON-NLS-1$
                + "with batch=true and this runKey (same operations) to fetch batchResults. " //$NON-NLS-1$
                + "`progress` says how far it has got; the operations it names as applied are " //$NON-NLS-1$
                + "committed already, because a batch commits each operation separately."); //$NON-NLS-1$
        if (entry.progressNote != null)
        {
            pending.put("progress", entry.progressNote); //$NON-NLS-1$
        }
        return pending.toJson();
    }

    /**
     * The run key of a batch call: everything that decides what the batch does.
     * <p>
     * Every parameter an operation inherits from the outer call ({@link #SHARED_BATCH_PARAMS}) is
     * part of the key, together with the stop policy and the operations themselves. Two batches
     * that differ in any of them are different work and must not share one execution - the same
     * operations against two forms of one object would otherwise receive one form's results.
     * </p>
     *
     * @param params the outer batch call.
     * @return the run key
     */
    static String batchRunKey(Map<String, String> params)
    {
        List<String> parts = new ArrayList<>();
        parts.add("batch"); //$NON-NLS-1$
        for (String name : SHARED_BATCH_PARAMS)
        {
            String value = "dryRun".equals(name) //$NON-NLS-1$
                ? String.valueOf(JsonUtils.extractBooleanArgument(params, name, false))
                : String.valueOf(JsonUtils.extractStringArgument(params, name));
            parts.add(name + '=' + value);
        }
        parts.add("stopOnError=" //$NON-NLS-1$
            + JsonUtils.extractBooleanArgument(params, "stopOnError", false)); //$NON-NLS-1$
        parts.add(String.valueOf(JsonUtils.extractStringArgument(params, "operations"))); //$NON-NLS-1$
        return PendingWorkRegistry.computeRunKey(parts.toArray(new String[0]));
    }

    /**
     * Records how far the batch has got, for whoever is holding its runKey.
     * <p>
     * A batch commits each operation on its own, so a run that is still going has already changed
     * the project. Without this the Pending answer carried only elapsed milliseconds, and a caller
     * whose batch outlived the timeout three times over had no way to learn that four of its six
     * operations were on disk - reported from a configuration of some 13 thousand objects, where
     * every batch outlives the timeout.
     * </p>
     *
     * @param job the entry to publish into; {@code null} when the batch runs outside the registry
     * @param index 0-based position of the operation about to run
     * @param total how many operations the batch holds
     * @param operation the one about to run; may be <code>null</code> for a malformed entry
     * @param okCount how many have succeeded so far
     * @param failCount how many have failed so far
     */
    static void noteProgress(PendingWorkRegistry.PendingEntry job, int index, int total,
        String operation, int okCount, int failCount)
    {
        if (job == null)
        {
            return;
        }
        job.progressNote = index + " of " + total + " done (" + okCount + " applied, " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + failCount + " failed); now running " //$NON-NLS-1$
            + (operation != null && !operation.isEmpty() ? operation : "an unnamed operation"); //$NON-NLS-1$
    }

    /**
     * Parses the {@code operations} parameter into a list of per-op parameter
     * maps. Two formats accepted:
     * <ul>
     *   <li>JSON array: {@code [{"operation":"add_object_attribute","name":"X"}, ...]}</li>
     *   <li>Newline-separated flat lines: {@code addObjectAttribute name=X}</li>
     * </ul>
     */
    private java.util.List<Map<String, String>> parseBatchOperations(String raw,
        Map<String, String> outer)
    {
        java.util.List<Map<String, String>> ops = new java.util.ArrayList<>();
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) //$NON-NLS-1$
        {
            // Best-effort JSON-array parse: split on top-level commas + extract
            // key/value pairs by simple regex. A full JSON parser would tie us
            // to Gson here, which is also fine - but the simple parser keeps
            // the dispatcher self-contained.
            try
            {
                com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(trimmed)
                    .getAsJsonArray();
                for (int i = 0; i < arr.size(); i++)
                {
                    com.google.gson.JsonObject o = arr.get(i).getAsJsonObject();
                    Map<String, String> opParams = new LinkedHashMap<>();
                    for (Map.Entry<String, com.google.gson.JsonElement> entry : o.entrySet())
                    {
                        com.google.gson.JsonElement v = entry.getValue();
                        opParams.put(entry.getKey(),
                            v.isJsonPrimitive() ? v.getAsString() : v.toString());
                    }
                    ops.add(opParams);
                }
                return ops;
            }
            catch (Exception jsonEx)
            {
                Activator.logWarning("batch JSON parse failed: " + jsonEx.getMessage()); //$NON-NLS-1$
            }
        }
        // Line-based fallback: each non-empty line is one operation.
        for (String line : trimmed.split("\\r?\\n")) //$NON-NLS-1$
        {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) //$NON-NLS-1$
            {
                continue;
            }
            ops.add(parseBatchLine(l));
        }
        return ops;
    }

    /**
     * Reads one operation written in the line form: the operation name, then {@code name=value}
     * tokens separated by spaces, each split at its first {@code =}.
     *
     * @param line one non-empty line of the batch.
     * @return the operation's parameters, the name under {@code operation}
     * @throws IllegalArgumentException when a token after the name is not {@code name=value} -
     *     a value with spaces, which the line form cannot carry, would otherwise be cut short and
     *     its tail dropped
     */
    static Map<String, String> parseBatchLine(String line)
    {
        Map<String, String> opParams = new LinkedHashMap<>();
        String[] tokens = line.trim().split("\\s+"); //$NON-NLS-1$
        opParams.put("operation", tokens[0]); //$NON-NLS-1$
        for (int i = 1; i < tokens.length; i++)
        {
            int eq = tokens[i].indexOf('=');
            if (eq <= 0)
            {
                throw new IllegalArgumentException("batch line '" + line + "': '" + tokens[i] //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is not name=value. A value with spaces cannot be written in the line " //$NON-NLS-1$
                    + "form - pass operations as a JSON array."); //$NON-NLS-1$
            }
            opParams.put(tokens[i].substring(0, eq), tokens[i].substring(eq + 1));
        }
        return opParams;
    }

    /**
     * Parses a JSON array of flat objects into a list of string maps - used for
     * structured list-valued properties (choiceParameters {name,value},
     * choiceParameterLinks {name,field}). Non-array / malformed input yields an
     * empty list (the caller reports a clear "requires a JSON array" error).
     */
    static List<Map<String, String>> parseStructArray(String raw)
    {
        List<Map<String, String>> out = new ArrayList<>();
        if (raw == null)
        {
            return out;
        }
        String t = raw.trim();
        if (!t.startsWith("[")) //$NON-NLS-1$
        {
            return out;
        }
        try
        {
            com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(t).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++)
            {
                com.google.gson.JsonObject o = arr.get(i).getAsJsonObject();
                Map<String, String> m = new LinkedHashMap<>();
                for (Map.Entry<String, com.google.gson.JsonElement> e : o.entrySet())
                {
                    com.google.gson.JsonElement v = e.getValue();
                    m.put(e.getKey(), v.isJsonPrimitive() ? v.getAsString() : v.toString());
                }
                out.add(m);
            }
        }
        catch (Exception ex)
        {
            Activator.logWarning("parseStructArray failed: " + ex.getMessage()); //$NON-NLS-1$
        }
        return out;
    }

    /**
     * Top-level element count of a JSON array string, or -1 when {@code raw} is
     * null / not a JSON array / unparseable. Lets callers detect that
     * {@link #parseStructArray} silently dropped non-object elements (parsed size
     * &lt; this) rather than reporting a misleading success.
     */
    static int jsonArrayLength(String raw)
    {
        if (raw == null)
        {
            return -1;
        }
        String t = raw.trim();
        if (!t.startsWith("[")) //$NON-NLS-1$
        {
            return -1;
        }
        try
        {
            return com.google.gson.JsonParser.parseString(t).getAsJsonArray().size();
        }
        catch (Exception ex)
        {
            return -1;
        }
    }

    /**
     * Routes to the helper that owns the operation.
     */
    private String dispatch(String op, Map<String, String> params)
    {
        OpEntry entry = registry.get(op);
        if (entry == null)
        {
            return ToolResult.error("Operation routed but not implemented: " + op).toJson(); //$NON-NLS-1$
        }
        // An argument this operation does not read is refused rather than dropped in silence. A
        // typo in a name and a property the operation does not support used to come back the way a
        // correct call did, so the caller could not tell what had been carried out. Where the
        // parameter map has no entry for an operation nothing is checked - the map states its own
        // gaps, and guessing at them would turn working calls away.
        List<String> unread = UnreadArguments.of("EditMetadataTool", op, params); //$NON-NLS-1$
        if (!unread.isEmpty())
        {
            return ToolResult.error(UnreadArguments.refusal(op, unread,
                UnreadArguments.readBy("EditMetadataTool", op))).toJson(); //$NON-NLS-1$
        }
        return entry.handler.apply(params);
    }

    // -----------------------------------------------------------------------
    // Object operations
    // -----------------------------------------------------------------------





    /**
     * Reads a form attribute's or command's {@code getFunctionalOptions()}
     * collection reflectively (an {@code EList<FunctionalOption>}), returning the
     * raw list or {@code null} when the object has no such getter. In the EDT form
     * model only {@code AbstractFormAttribute} (hence FormAttribute) and
     * {@code FormCommand} carry this feature - visual items (fields, tables,
     * buttons, groups, decorations) never do.
     */
    @SuppressWarnings("rawtypes")
    static void addToRawList(EList content, EObject item)
    {
        content.add(item);
    }

    // ---- J2: FunctionalOption content --------------------------------------
    // FunctionalOption.content is a plain reference list (each entry is the
    // referenced object / attribute directly, serialized as
    // <content>Document.X.Attribute.Y</content>), NOT a wrapper item like
    // ExchangePlan/CommonAttribute content. Targets are commonly attribute-
    // level, so resolution must be child-FQN capable. The option's storage
    // (location) and privilegedGetMode are set with the generic ops
    // (set_object_reference property=location / set_object_property
    // property=privilegedGetMode).

    /**
     * Throws a clear error when {@code value} is not assignable to the
     * {@link org.eclipse.emf.ecore.EReference} named {@code feature} on
     * {@code owner}. No-op when the feature is absent or not an EReference, so
     * callers keep their prior behavior for features this cannot reason about.
     */
    static void assertAssignableToRef(EObject owner, String feature, Object value, String fqn)
    {
        org.eclipse.emf.ecore.EStructuralFeature f = owner.eClass().getEStructuralFeature(feature);
        if (f instanceof org.eclipse.emf.ecore.EReference)
        {
            org.eclipse.emf.ecore.EClass rt = ((org.eclipse.emf.ecore.EReference) f).getEReferenceType();
            if (rt != null && !rt.isInstance(value))
            {
                String vt = (value instanceof EObject) ? ((EObject) value).eClass().getName()
                    : value.getClass().getSimpleName();
                throw new RuntimeException("Referenced object " + fqn + " (type " + vt //$NON-NLS-1$ //$NON-NLS-2$
                    + ") is not assignable to '" + feature + "' (expects " + rt.getName() + ")."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
    }

    /**
     * Proxy-aware membership check for a plain reference list: resolves an
     * as-loaded proxy entry against the freshly-resolved {@code value} before
     * comparing, so idempotency holds regardless of load state.
     */
    @SuppressWarnings("rawtypes")
    static boolean listContainsResolved(EList list, Object value)
    {
        for (Object o : list)
        {
            if (o == value)
            {
                return true;
            }
            if (o instanceof EObject && ((EObject) o).eIsProxy() && value instanceof EObject)
            {
                EObject resolved = org.eclipse.emf.ecore.util.EcoreUtil.resolve((EObject) o, (EObject) value);
                if (resolved == value)
                {
                    return true;
                }
            }
        }
        return false;
    }

    /** Removes the first entry of {@code list} equal to {@code value} (proxy-aware). */
    @SuppressWarnings("rawtypes")
    static void removeResolved(EList list, Object value)
    {
        java.util.Iterator it = list.iterator();
        while (it.hasNext())
        {
            Object o = it.next();
            boolean match = (o == value);
            if (!match && o instanceof EObject && ((EObject) o).eIsProxy() && value instanceof EObject)
            {
                match = org.eclipse.emf.ecore.util.EcoreUtil.resolve((EObject) o, (EObject) value) == value;
            }
            if (match)
            {
                it.remove();
                return;
            }
        }
    }

    // ---- J2b: FunctionalOptions on form items ------------------------------
    // <functionalOptions>FunctionalOption.X</functionalOptions> gates a form
    // item's visibility. In the EDT form model this feature exists ONLY on form
    // ATTRIBUTES (AbstractFormAttribute) and form COMMANDS (FormCommand) - never
    // on visual items (fields, tables, buttons, groups, decorations). It is a
    // multi-valued EReference with no setter, mutated via the live EList exactly
    // like FunctionalOption.content (J2 above).

    static java.lang.reflect.Method findSingleArgSetter(Class<?> clazz, String setterName)
    {
        for (java.lang.reflect.Method m : clazz.getMethods())
        {
            if (m.getName().equals(setterName) && m.getParameterCount() == 1)
            {
                return m;
            }
        }
        return null;
    }

    /**
     * Resolves a scalar-reference target FQN to an object inside a BM
     * transaction. A top-level FQN ({@code Type.Name}) resolves directly via
     * {@code tx.getTopObjectByFqn}. A child FQN
     * ({@code Type.Name.Kind.Child} - e.g.
     * {@code Task.X.AddressingAttribute.Y} for a task's mainAddressingAttribute
     * or {@code InformationRegister.X.Dimension.Y} for an addressingDimension)
     * resolves the top object from the first two segments, then navigates the
     * {@code (kind, name)} tail with {@link BmObjectHelper#resolveChildByPath}.
     * The tail is only attempted when its first kind segment is a recognized
     * child kind, so a plain {@code Type.Name} that simply does not exist still
     * returns {@code null} rather than being mistaken for a child path.
     * A two-segment FQN of a configuration-contained type, such as Language,
     * resolves through {@link #resolveInlineConfigurationChild}.
     *
     * @param tx the active BM transaction
     * @param normFqn the normalized target FQN
     * @return the resolved top-level, child or inline-contained object, or {@code null}
     */
    static Object resolveReferenceTarget(IBmTransaction tx, String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        Object top = tx.getTopObjectByFqn(normFqn);
        if (top != null)
        {
            return top;
        }
        String[] segs = normFqn.split("\\."); //$NON-NLS-1$
        if (segs.length > 2 && (segs.length % 2) == 0 && BmObjectHelper.isChildKind(segs[2]))
        {
            Object parent = tx.getTopObjectByFqn(segs[0] + "." + segs[1]); //$NON-NLS-1$
            if (parent instanceof EObject)
            {
                return BmObjectHelper.resolveChildByPath((EObject)parent, segs, 2);
            }
        }
        if (segs.length == 2)
        {
            return resolveInlineConfigurationChild(tx, segs[0], segs[1]);
        }
        return null;
    }

    /**
     * Resolves a named configuration-contained object in the current transaction.
     * Uses the collection's EReference type to restrict the contained-object
     * iterator and compares metadata names without case sensitivity. Does not
     * scan reference-held kinds or modify objects.
     *
     * @param tx the active BM transaction, read but never written
     * @param typeName the normalized English singular type segment
     * @param objectName the object name segment
     * @return the contained object, or {@code null} when the type has no inline
     *         containment collection, when nothing of it is contained, or when
     *         no contained name matches
     */
    private static Object resolveInlineConfigurationChild(IBmTransaction tx, String typeName, String objectName)
    {
        String referenceName = MetadataTypeCatalog.getConfigReferenceName(typeName);
        if (referenceName == null)
        {
            return null;
        }
        EReference collection = null;
        for (EReference reference : MdClassPackage.eINSTANCE.getConfiguration().getEAllReferences())
        {
            if (reference.isContainment() && referenceName.equalsIgnoreCase(reference.getName()))
            {
                collection = reference;
                break;
            }
        }
        if (collection == null)
        {
            return null;
        }
        Iterator<IBmObject> contained = tx.getContainedObjectIterator(collection.getEReferenceType());
        while (contained.hasNext())
        {
            Object candidate = contained.next();
            if (candidate instanceof MdObject && objectName.equalsIgnoreCase(((MdObject)candidate).getName()))
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Invokes a single-argument setter, translating reflection failures into a
     * RuntimeException carrying a readable cause message (so
     * {@code executeWriteOnObject} surfaces "setX() ... threw: &lt;reason&gt;"
     * instead of a bare null). {@code arg} may be {@code null} to clear a
     * reference; it is always passed as exactly one argument.
     */
    static void invokeSetterClearly(java.lang.reflect.Method setter, Object target,
        Object arg, String property)
    {
        try
        {
            setter.invoke(target, new Object[] { arg });
        }
        catch (java.lang.reflect.InvocationTargetException ite)
        {
            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
            throw new RuntimeException(setter.getName() + "() for property '" + property //$NON-NLS-1$
                + "' threw: " + (cause.getMessage() != null ? cause.getMessage() //$NON-NLS-1$
                    : cause.getClass().getSimpleName()), cause);
        }
        catch (IllegalAccessException iae)
        {
            throw new RuntimeException(setter.getName() + "() not accessible for property '" //$NON-NLS-1$
                + property + "'", iae); //$NON-NLS-1$
        }
    }


    /**
     * Optional per-attribute "common feature" properties that
     * add_object_attribute / add_tabular_section_attribute apply in the same
     * call, so a fully specified attribute costs one round-trip instead of a
     * create plus a setObjectProperty per property. Each maps to a direct EMF
     * setter (or localized EMap) reached through {@link BmObjectHelper#setProperty}:
     * <ul>
     *   <li>fillChecking - FillChecking enum (DontCheck | ShowError)</li>
     *   <li>fullTextSearch - FullTextSearchUsing enum (DontUse | Use)</li>
     *   <li>indexing - Indexing enum (DontIndex | Index | IndexWithAdditionalOrder)</li>
     *   <li>toolTip - localized EMap, stored under "ru"</li>
     *   <li>comment - plain String</li>
     * </ul>
     * fillValue is intentionally excluded: it is an mcore.Value EObject
     * (reference fill values need EmptyRef resolution), not a coercible scalar.
     */
    private static final String[] ATTRIBUTE_FEATURE_PROPERTIES =
        { "fillChecking", "fullTextSearch", "indexing", "toolTip", "comment" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /**
     * Applies the supplied {@link #ATTRIBUTE_FEATURE_PROPERTIES} to an attribute
     * inside the active BM transaction, mirroring how multiLine is applied. A
     * property is touched only when the caller actually provided it. Successful
     * names are collected into {@code applied} (surfaced as an
     * {@code appliedProperties} tag); a setter failure (e.g. an invalid enum
     * literal) is non-fatal - it is logged and recorded in {@code failed}
     * (surfaced as a {@code failedProperties} tag) so the caller is not left
     * with a silent partial success. Used both for a freshly created attribute
     * and, on the idempotent path, for an already-existing one (declarative
     * property reconciliation).
     */
    static void applyAttributeFeatureProperties(EObject attribute,
        Map<String, String> params, String opName,
        List<String> applied, Map<String, String> failed)
    {
        if (attribute == null || params == null)
        {
            return;
        }
        for (String prop : ATTRIBUTE_FEATURE_PROPERTIES)
        {
            if (!params.containsKey(prop))
            {
                continue;
            }
            String value = JsonUtils.extractStringArgument(params, prop);
            if (value == null)
            {
                continue;
            }
            String setErr = BmObjectHelper.setProperty(attribute, prop, value);
            if (setErr == null)
            {
                applied.add(prop);
            }
            else
            {
                failed.put(prop, setErr);
                Activator.logWarning(opName + ": " + prop + "='" + value //$NON-NLS-1$ //$NON-NLS-2$
                    + "' not applied: " + setErr); //$NON-NLS-1$
            }
        }
    }









    // -----------------------------------------------------------------------
    // 1.42 (RSV 4.2 parity): object commands
    // -----------------------------------------------------------------------


    /**
     * 1.42 helper: invokes a setter named {@code setterName} with a single
     * String argument when the supplied value is non-null and the setter
     * exists. Silent no-op for absent setters - callers pass optional fields
     * (synonym, tooltip, picture, commandParameterType) without checking
     * each one against EDT's class hierarchy.
     */
    static void applyOptionalString(MdObject target, String setterName, String value)
    {
        if (value == null || value.isEmpty())
        {
            return;
        }
        try
        {
            target.getClass().getMethod(setterName, String.class).invoke(target, value);
        }
        catch (NoSuchMethodException ignored)
        {
            // Setter not present on this MdObject subclass - leave default.
        }
        catch (Exception e)
        {
            Activator.logWarning(setterName + " on " + target.eClass().getName() //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Generates a synonym from a metadata identifier with the EDT wizard's rule. The rule lives
     * in {@link MetadataSynonym} so the ordinary-forms bundle resolves the same text from the
     * same code.
     *
     * @param name the metadata identifier
     * @return the generated synonym
     */
    static String generateSynonymFromName(String name)
    {
        return MetadataSynonym.generatedFromName(name);
    }

    /**
     * Generates a synonym from a metadata name with the configuration's name prefix removed from
     * the front of the name. Removing a prefix is the only transformation made to the name: the
     * name itself is never changed, and a name that consists of the prefix alone, starts with a
     * different prefix, or is given without a configuration keeps every character it had.
     *
     * @param name the metadata identifier
     * @param configuration the configuration whose {@code namePrefix} applies; may be
     *            <code>null</code>
     * @return the generated synonym
     */
    static String generateSynonymFromName(String name, Configuration configuration)
    {
        return MetadataSynonym.generatedFromName(name, configuration);
    }

    /**
     * Generates a synonym from a metadata name, reading the name prefix from the project's
     * configuration.
     *
     * @param name the metadata identifier
     * @param project the project whose configuration is asked; may be <code>null</code>
     * @return the generated synonym
     */
    static String generateSynonymFromName(String name, IProject project)
    {
        return MetadataSynonym.generatedFromName(name, project);
    }

    /**
     * The name a synonym is generated from: the name with the configuration's own
     * {@code namePrefix} removed when the name starts with it and text remains. Any other prefix -
     * another configuration's, an empty one, none - is kept verbatim.
     *
     * @param name the metadata identifier; may be <code>null</code>
     * @param configuration the configuration holding {@code namePrefix}; may be <code>null</code>
     * @return the name for synonym generation, never changed otherwise
     */
    static String nameWithoutNamePrefix(String name, Configuration configuration)
    {
        return MetadataSynonym.nameWithoutPrefix(name, configuration);
    }

    /**
     * The configuration the project holds, or <code>null</code> when there is no project, no
     * provider or no configuration.
     *
     * @param project the project; may be <code>null</code>
     * @return the configuration, or <code>null</code>
     */
    static Configuration configurationOf(IProject project)
    {
        return MetadataSynonym.configurationOf(project);
    }

    /**
     * Records the synonym outcome (see {@link #applyMdObjectSynonym}) into the
     * result tags of a write-on-object operation so the agent sees what really
     * happened instead of guessing after a best-effort skip. Idempotent: when
     * {@code sr} is {@code null} or {@link SynonymResult#skipped() skipped} this
     * is a no-op (covers the idempotent-existing-attribute case).
     */
    static void addSynonymTags(BmObjectHelper.Result r, SynonymResult sr)
    {
        if (r == null || !r.ok || sr == null)
        {
            return;
        }
        addSynonymTags(r.tags, sr);
    }

    /**
     * Writes the synonym outcome into any answer's tag map. Used by the routes whose result is not
     * a {@link BmObjectHelper.Result} (the DCS helper, the external data source workshop) so the
     * vocabulary stays one: {@code synonym}, {@code synonymApplied}, {@code synonymSource}, or
     * {@code synonymNotSet}.
     *
     * @param tags the answer tag map; nothing is done when it is <code>null</code>
     * @param sr the outcome; nothing is done when it is <code>null</code>
     */
    public static void addSynonymTags(Map<String, Object> tags, SynonymResult sr)
    {
        if (tags == null || sr == null)
        {
            return;
        }
        if (sr.applied)
        {
            tags.put("synonym", sr.value); //$NON-NLS-1$
            tags.put("synonymApplied", true); //$NON-NLS-1$
            if (sr.source != null)
            {
                tags.put("synonymSource", sr.source); //$NON-NLS-1$
            }
        }
        else if (sr.error != null)
        {
            tags.put("synonymApplied", false); //$NON-NLS-1$
            Map<String, Object> reason = new LinkedHashMap<>();
            reason.put("reason", sr.error); //$NON-NLS-1$
            tags.put("synonymNotSet", reason); //$NON-NLS-1$
        }
    }

    /**
     * Writes the synonym outcome into a JSON answer, for the creation routes that build a
     * {@link ToolResult} rather than carrying a tag map.
     *
     * @param result the answer; nothing is done when it is <code>null</code>
     * @param sr the outcome; nothing is done when it is <code>null</code>
     */
    public static void putSynonymTags(ToolResult result, SynonymResult sr)
    {
        if (result == null || sr == null)
        {
            return;
        }
        if (sr.applied)
        {
            result.put("synonym", sr.value).put("synonymApplied", true); //$NON-NLS-1$ //$NON-NLS-2$
            if (sr.source != null)
            {
                result.put("synonymSource", sr.source); //$NON-NLS-1$
            }
        }
        else if (sr.error != null)
        {
            Map<String, Object> reason = new LinkedHashMap<>();
            reason.put("reason", sr.error); //$NON-NLS-1$
            result.put("synonymApplied", false).put("synonymNotSet", reason); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** The source of a synonym the caller stated explicitly (plain text or language map). */
    public static final String SYNONYM_SOURCE_EXPLICIT = MetadataSynonym.SOURCE_EXPLICIT;
    /** The source of a synonym formed from the object's name. */
    public static final String SYNONYM_SOURCE_GENERATED = MetadataSynonym.SOURCE_GENERATED;

    /**
     * Outcome of {@link #applyMdObjectSynonym}: exposes to the caller what
     * actually happened so the tool can surface it to the agent (no silent skip).
     */
    public static final class SynonymResult
    {
        /** {@code true} when {@link MdObject#getSynonym()} accepted the value. */
        public final boolean applied;
        /** Applied value (explicit or auto-generated). {@code null} when skipped or error. */
        public final String value;
        /** Exception summary when the setter failed. {@code null} otherwise. */
        public final String error;
        /**
         * Where an applied synonym came from: {@link #SYNONYM_SOURCE_EXPLICIT} when the caller
         * stated it, {@link #SYNONYM_SOURCE_GENERATED} when it was formed from the name. {@code
         * null} when nothing was applied.
         */
        public final String source;

        private SynonymResult(boolean applied, String value, String error, String source)
        {
            this.applied = applied;
            this.value = value;
            this.error = error;
            this.source = source;
        }
        static SynonymResult skipped() { return new SynonymResult(false, null, null, null); }
        static SynonymResult ok(String value, String source)
        {
            return new SynonymResult(true, value, null, source);
        }
        static SynonymResult error(String error)
        {
            return new SynonymResult(false, null, error, null);
        }
    }

    /**
     * True when {@code mdObject} has no usable synonym (null/empty map, or every
     * localization value blank). Used on idempotent retry paths to decide whether
     * an OMITTED synonym may be auto-generated: a blank existing synonym can be
     * backfilled (picks up fields created by an earlier synonym-less build), but
     * a non-blank one must be preserved so a retry never silently overwrites a
     * manually customized synonym. An explicitly passed synonym is always applied
     * (update intent) regardless of this check.
     */
    static boolean synonymIsBlank(MdObject mdObject)
    {
        if (mdObject == null)
        {
            return true;
        }
        Map<String, String> syn = mdObject.getSynonym().map();
        if (syn == null || syn.isEmpty())
        {
            return true;
        }
        for (String v : syn.values())
        {
            if (v != null && !v.trim().isEmpty())
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The language code a text belongs to when the caller did not name one.
     * <p>
     * The map is keyed by the language CODE, not by the language object's name: where a
     * configuration names its language differently from its code the name produces an entry under a
     * language that does not exist.
     * </p>
     *
     * @param project the project whose configuration is asked.
     * @return the configuration's default language code, or {@code ru} when there is none
     */
    static String defaultLanguageCode(IProject project)
    {
        return ru.aiedt.mcp.server.support.DefaultLanguage.codeFor(project);
    }

    /**
     * Reads a multi-language synonym written as a JSON object, without touching any model.
     *
     * @param json the text, already known to start with an opening and end with a closing brace.
     * @param byLanguage receives language code to text, in the order written; a JSON null is an
     *     empty text.
     * @return <code>null</code> when every entry was read, otherwise why the synonym is refused
     */
    static String readSynonymObject(String json, Map<String, String> byLanguage)
    {
        com.google.gson.JsonObject obj;
        try
        {
            obj = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        }
        catch (RuntimeException notJson)
        {
            return "synonym looks like a JSON object of language codes but is not valid JSON: " //$NON-NLS-1$
                + notJson.getMessage() + ". Nothing was written."; //$NON-NLS-1$
        }
        for (Map.Entry<String, com.google.gson.JsonElement> e : obj.entrySet())
        {
            String code = e.getKey() != null ? e.getKey().trim() : ""; //$NON-NLS-1$
            if (code.isEmpty())
            {
                return "synonym names an empty language code. Nothing was written."; //$NON-NLS-1$
            }
            com.google.gson.JsonElement value = e.getValue();
            if (value.isJsonNull())
            {
                byLanguage.put(code, ""); //$NON-NLS-1$
            }
            else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
            {
                byLanguage.put(code, value.getAsString());
            }
            else
            {
                return "synonym for language '" + code + "' is not a string: " + value //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Nothing was written."; //$NON-NLS-1$
            }
        }
        if (byLanguage.isEmpty())
        {
            return "synonym is an empty JSON object: it names no language. Nothing was written."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Fills the {@code synonym} (EMap&lt;lang,text&gt;) of a freshly created
     * metadata object (attribute, EventSubscription, Catalog, ...): explicit
     * value when supplied, otherwise auto-generated from the name like the EDT
     * wizard. Language is the configuration default, falling back to {@code ru}.
     * Best-effort - a setter failure (e.g. a type that has no synonym) is logged,
     * never fatal. A JSON object of language codes replaces the whole map, and is
     * refused whole - the map untouched - when it is not valid JSON, names no
     * language or holds a value that is not a string. Returns a
     * {@link SynonymResult} so callers can surface the outcome to the agent
     * instead of letting it be silently lost.
     *
     * @param mdObject the object whose synonym is written.
     * @param explicitSynonym the synonym the caller passed, plain text or a JSON object of
     *     language codes; <code>null</code> or empty generates one from the name.
     * @param name the object's name, for the generated synonym.
     * @param project the project, for its default language and name prefix.
     * @return what was written, that nothing was, or why the synonym was refused
     */
    public static SynonymResult applyMdObjectSynonym(MdObject mdObject, String explicitSynonym,
        String name, IProject project)
    {
        return applyMdObjectSynonymToConfiguration(mdObject, explicitSynonym, name,
            configurationOf(project));
    }

    /**
     * Writes the synonym using an already resolved configuration. This is the form the paths that
     * apply a synonym inside a transaction use when they already hold the configuration, and the
     * form that can be exercised on a detached model object without a workspace.
     *
     * @param mdObject the object whose synonym is written.
     * @param explicitSynonym the synonym the caller passed, plain text or a JSON object of
     *     language codes; <code>null</code> or empty generates one from the name.
     * @param name the object's name, for the generated synonym.
     * @param configuration the configuration, for its default language and name prefix; may be
     *     <code>null</code>.
     * @return what was written, that nothing was, or why the synonym was refused
     */
    public static SynonymResult applyMdObjectSynonymToConfiguration(MdObject mdObject,
        String explicitSynonym, String name, Configuration configuration)
    {
        return applyMdObjectSynonymToConfiguration(mdObject, explicitSynonym, name, configuration,
            true);
    }

    /**
     * Same as {@link #applyMdObjectSynonymToConfiguration(MdObject, String, String, Configuration)},
     * with the choice whether the configuration's {@code namePrefix} is removed from the start of
     * the name before generation. The extension root uses the base configuration for its default
     * language while generating from the new extension name without stripping any prefix.
     *
     * @param mdObject the object whose synonym is written.
     * @param explicitSynonym the synonym the caller passed, plain text or a JSON object of
     *     language codes; <code>null</code> or empty generates one from the name.
     * @param name the object's name, for the generated synonym.
     * @param configuration the configuration, for its default language and (when
     *     {@code stripNamePrefix}) name prefix; may be <code>null</code>.
     * @param stripNamePrefix whether the configuration's own namePrefix is removed from the name
     * @return what was written, that nothing was, or why the synonym was refused
     */
    public static SynonymResult applyMdObjectSynonymToConfiguration(MdObject mdObject,
        String explicitSynonym, String name, Configuration configuration, boolean stripNamePrefix)
    {
        String trimmed = (explicitSynonym != null) ? explicitSynonym.trim() : null;
        // Multi-language synonym: a JSON object {"ru":"...","en":"..."} REPLACES the whole synonym
        // map (one entry per language code). It is read whole before the map is touched: a value
        // that is not a string, text that is not JSON, or an object naming no language is refused
        // and the map keeps what it had.
        if (trimmed != null && trimmed.length() > 1
            && trimmed.charAt(0) == '{' && trimmed.charAt(trimmed.length() - 1) == '}')
        {
            Map<String, String> byLanguage = new LinkedHashMap<>();
            String refusal = readSynonymObject(trimmed, byLanguage);
            if (refusal != null)
            {
                return SynonymResult.error(refusal);
            }
            mdObject.getSynonym().clear();
            StringBuilder applied = new StringBuilder();
            for (Map.Entry<String, String> e : byLanguage.entrySet())
            {
                mdObject.getSynonym().put(e.getKey(), e.getValue());
                if (applied.length() > 0)
                {
                    applied.append(", "); //$NON-NLS-1$
                }
                applied.append(MarkdownContainment.data(e.getKey())).append('=')
                    .append(MarkdownContainment.data(e.getValue()));
            }
            return SynonymResult.ok(applied.toString(), SYNONYM_SOURCE_EXPLICIT);
        }
        String synonymValue;
        String source;
        if (trimmed != null && !trimmed.isEmpty())
        {
            synonymValue = trimmed;
            source = SYNONYM_SOURCE_EXPLICIT;
        }
        else
        {
            // Configuration.namePrefix (an extension prefix like "Расш_") is removed from the
            // front of the name before generation when text remains; the name itself is never
            // changed. A caller that generates from a name with the language of another
            // configuration (the extension root) passes false and names no prefix.
            synonymValue = stripNamePrefix ? generateSynonymFromName(name, configuration)
                : generateSynonymFromName(name);
            source = SYNONYM_SOURCE_GENERATED;
        }
        if (synonymValue == null || synonymValue.isEmpty())
        {
            return SynonymResult.skipped();
        }
        // The synonym EMap is keyed by the language CODE (e.g. "ru"), not the
        // language object's name. In configurations where the Language object is
        // named differently from its code (e.g. name "Русский" / code "ru") using
        // getName() produced a dangling synonym under a non-existent language.
        String lang = DefaultLanguage.codeOfDefault(configuration);
        try
        {
            mdObject.getSynonym().put(lang, synonymValue);
            return SynonymResult.ok(synonymValue, source);
        }
        catch (Exception synEx)
        {
            String summary = synEx.getClass().getSimpleName() + ": " //$NON-NLS-1$
                + (synEx.getMessage() != null ? synEx.getMessage() : ""); //$NON-NLS-1$
            Activator.logWarning("synonym not set: " + summary); //$NON-NLS-1$
            return SynonymResult.error(summary);
        }
    }

    // -----------------------------------------------------------------------
    // Specialized operations (1.37)
    // -----------------------------------------------------------------------





    /**
     * Prefix BmFormHelper prepends to an "Error:" preview when a dry run rolls the action back,
     * turning {@code "Error: ..."} into {@code "Dry run - action would FAIL: Error: ... (...)"}. A dry
     * run that predicts failure is an error outcome, not a success, so both this prefix and a bare
     * {@code "Error:"} are treated as failure by {@link #isErrorOutcome} / {@link #stripErrorEnvelope}.
     */
    private static final String DRY_RUN_FAIL_PREFIX = "Dry run - action would FAIL:"; //$NON-NLS-1$

    /**
     * 1.41: variant of {@link #formatFormResult} that recognises the
     * {@code formApiNotFound:} prefix used by BmFormHelper helpers when
     * the EDT factory method is missing, and surfaces it as a structured
     * tag instead of a generic error string.
     */
    static String formatFormResultWithApiTag(String helperResult, String op, String formFqn)
    {
        return formatFormResultWithApiTag(helperResult, op, formFqn, null);
    }

    /**
     * Same as {@link #formatFormResultWithApiTag(String, String, String)}, naming the base-form
     * attributes a successful write borrowed into the extension.
     *
     * @param helperResult the result text of the form operation
     * @param op the operation name for the answer
     * @param formFqn the form FQN for the answer
     * @param adoptedFormAttributes the borrowed attribute names, or null
     * @return the JSON answer
     */
    static String formatFormResultWithApiTag(String helperResult, String op, String formFqn,
        List<String> adoptedFormAttributes)
    {
        return formatFormResultWithApiTag(helperResult, op, formFqn, adoptedFormAttributes, null);
    }

    /**
     * Same as
     * {@link #formatFormResultWithApiTag(String, String, String, List)}, naming the data-path checks
     * that could not be performed.
     *
     * @param helperResult the result text of the form operation
     * @param op the operation name for the answer
     * @param formFqn the form FQN for the answer
     * @param adoptedFormAttributes the borrowed attribute names, or null
     * @param checksNotPerformed the data-path checks the guard could not ask, or null
     * @return the JSON answer
     */
    static String formatFormResultWithApiTag(String helperResult, String op, String formFqn,
        List<String> adoptedFormAttributes, List<String> checksNotPerformed)
    {
        String body = stripErrorEnvelope(helperResult);
        if (body == null)
        {
            return formatFormResult(helperResult, op, formFqn, adoptedFormAttributes, checksNotPerformed);
        }
        int idx = body.indexOf("formApiNotFound:"); //$NON-NLS-1$
        if (idx < 0)
        {
            return formatFormResult(helperResult, op, formFqn, adoptedFormAttributes, checksNotPerformed);
        }
        String missing = body.substring(idx + "formApiNotFound:".length()).trim(); //$NON-NLS-1$
        // 1.41: trim trailing closing parens that come from upstream
        // "(cause: ...)" wrapping so the structured tag stays clean.
        while (missing.endsWith(")") && //$NON-NLS-1$
            missing.length() - missing.replace("(", "").length() //$NON-NLS-1$ //$NON-NLS-2$
                < missing.length() - missing.replace(")", "").length()) //$NON-NLS-1$ //$NON-NLS-2$
        {
            missing = missing.substring(0, missing.length() - 1).trim();
        }
        java.util.Map<String, Object> tag = new java.util.LinkedHashMap<>();
        tag.put("missingFactory", missing); //$NON-NLS-1$
        tag.put("hint", //$NON-NLS-1$
            "EDT 2026.1 does not expose this factory method. Use the EDT GUI " //$NON-NLS-1$
                + "form editor or wait for a later EDT release."); //$NON-NLS-1$
        return ToolResult.error(op + " failed: " + body) //$NON-NLS-1$
            .put("operation", op) //$NON-NLS-1$
            .put("formFqn", formFqn) //$NON-NLS-1$
            .put(ErrorTags.FORM_API_NOT_FOUND.wire(), tag)
            .toJson();
    }


    static String formatFormResult(String helperResult, String op, String formFqn)
    {
        return formatFormResult(helperResult, op, formFqn, null);
    }

    /**
     * Builds the JSON answer of a form operation, naming the base-form attributes a successful
     * write borrowed into an extension.
     * <p>
     * A form element of an extension whose data path starts at a base-form attribute borrows that
     * attribute in the same write. The caller did not ask for it by name, so a successful answer
     * carries {@code adoptedFormAttributes}; the key is absent when nothing was borrowed, and an
     * error answer carries it not at all, because a refused write rolls back.
     * </p>
     *
     * @param helperResult the result text of the form operation; null counts as success
     * @param op the operation name for the answer
     * @param formFqn the form FQN for the answer
     * @param adoptedFormAttributes the borrowed attribute names, or null
     * @return the JSON answer
     */
    static String formatFormResult(String helperResult, String op, String formFqn,
        List<String> adoptedFormAttributes)
    {
        return formatFormResult(helperResult, op, formFqn, adoptedFormAttributes, null);
    }

    /**
     * Same as {@link #formatFormResult(String, String, String, List)}, naming the data-path checks
     * that were not performed.
     * <p>
     * A data-path write on an extension form is verified by checks the runtime answers through EDT
     * services. When one of them cannot be asked, the write still stands - the path is written as if
     * the guard were not there - and that is what the answer has to say: an answer that stays silent
     * about a check that never ran is read as a path that passed it.
     * </p>
     *
     * @param helperResult the result text of the form operation; null counts as success
     * @param op the operation name for the answer
     * @param formFqn the form FQN for the answer
     * @param adoptedFormAttributes the borrowed attribute names, or null
     * @param checksNotPerformed the data-path checks the guard could not ask, or null
     * @return the JSON answer
     */
    static String formatFormResult(String helperResult, String op, String formFqn,
        List<String> adoptedFormAttributes, List<String> checksNotPerformed)
    {
        // Row 42 note: a pending/failed disk flush is appended to helperResult as
        // a plain-text note by BmFormHelper.executeFormOperation, so it flows
        // through the "message" field here (and at every other form-op response
        // builder) with no special handling.
        if (helperResult == null)
        {
            return putNotAsked(putAdopted(ToolResult.success()
                .put("operation", op) //$NON-NLS-1$
                .put("formFqn", formFqn) //$NON-NLS-1$
                .put("message", "ok"), adoptedFormAttributes), checksNotPerformed) //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        if (isErrorOutcome(helperResult))
        {
            ToolResult error = ToolResult.error(op + " failed: " + stripErrorEnvelope(helperResult)) //$NON-NLS-1$
                .put("operation", op) //$NON-NLS-1$
                .put("formFqn", formFqn); //$NON-NLS-1$
            String formErrorCode = FormItemsOps.formRefusalCode(helperResult);
            if (formErrorCode != null)
            {
                error.put("errorCode", formErrorCode); //$NON-NLS-1$
            }
            // A refusal by the support registry carries its tag as a line of the helper's text;
            // here is where that text becomes structured again, so the answer holds the same
            // supportLock field the object path holds.
            Map<String, Object> supportLock = ModelEditabilityGuard.parseSupportLockLine(helperResult);
            if (supportLock != null)
            {
                error.put(ErrorTags.SUPPORT_LOCK.wire(), supportLock);
            }
            return error.toJson();
        }
        return putNotAsked(putAdopted(ToolResult.success()
            .put("operation", op) //$NON-NLS-1$
            .put("formFqn", formFqn) //$NON-NLS-1$
            .put("message", helperResult), adoptedFormAttributes), checksNotPerformed) //$NON-NLS-1$
            .toJson();
    }

    /**
     * Adds {@code adoptedFormAttributes} to an answer when names were borrowed.
     *
     * @param result the answer being built
     * @param adoptedFormAttributes the borrowed base-form attribute names, or null
     * @return the answer with the names, or unchanged when nothing was borrowed
     */
    private static ToolResult putAdopted(ToolResult result, List<String> adoptedFormAttributes)
    {
        if (adoptedFormAttributes == null || adoptedFormAttributes.isEmpty())
        {
            return result;
        }
        return result.put("adoptedFormAttributes", adoptedFormAttributes); //$NON-NLS-1$
    }

    /**
     * Adds {@code dataPathChecksNotPerformed} to an answer when a data-path check could not be
     * asked.
     *
     * @param result the answer being built
     * @param checksNotPerformed the checks the guard could not ask, or null
     * @return the answer with the names, or unchanged when every check ran
     */
    private static ToolResult putNotAsked(ToolResult result, List<String> checksNotPerformed)
    {
        if (checksNotPerformed == null || checksNotPerformed.isEmpty())
        {
            return result;
        }
        return result.put("dataPathChecksNotPerformed", checksNotPerformed); //$NON-NLS-1$
    }

    /**
     * True when the helper result signals failure - either a direct {@code "Error:"} or a dry-run
     * preview that BmFormHelper rewrote as {@code "Dry run - action would FAIL: Error: ..."}. A plain
     * {@code "Dry run: form operation previewed..."} (the success preview) does not match and stays a
     * success.
     */
    private static boolean isErrorOutcome(String s)
    {
        return s != null && (s.startsWith("Error:") || s.startsWith(DRY_RUN_FAIL_PREFIX)); //$NON-NLS-1$
    }

    /**
     * Strips the error envelope - a bare {@code "Error:"} or the dry-run wrapper around it - so the
     * inner body (which may carry {@code formApiNotFound:}) is reachable. Returns {@code null} when the
     * input is not an error outcome.
     */
    private static String stripErrorEnvelope(String s)
    {
        if (s == null)
        {
            return null;
        }
        String body = s;
        boolean error = false;
        if (body.startsWith(DRY_RUN_FAIL_PREFIX))
        {
            body = body.substring(DRY_RUN_FAIL_PREFIX.length()).trim();
            error = true;
        }
        if (body.startsWith("Error:")) //$NON-NLS-1$
        {
            body = body.substring("Error:".length()).trim(); //$NON-NLS-1$
            error = true;
        }
        return error ? body : null;
    }

    @SuppressWarnings("unchecked")
    static EList<MdObject> invokeListGetter(MdObject obj, String methodName)
    {
        try
        {
            java.lang.reflect.Method m = obj.getClass().getMethod(methodName);
            Object v = m.invoke(obj);
            if (v instanceof EList)
            {
                return (EList<MdObject>) v;
            }
        }
        catch (Exception ignored)
        {
            // The receiver is an Object whose shape this helper does not control, so a
            // missing member is an answer, not a failure - the caller reads the null as
            // "this element has no such property".
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Help and utilities
    // -----------------------------------------------------------------------

    private String handleHelp(Map<String, String> params)
    {
        String topic = JsonUtils.extractStringArgument(params, "topic"); //$NON-NLS-1$
        if (topic == null || topic.isEmpty())
        {
            StringBuilder sb = new StringBuilder("# edit_metadata\n\n"); //$NON-NLS-1$
            sb.append("Single constructor across 7 operation groups. ") //$NON-NLS-1$
                .append("Pass `operation=<name>` plus operation-specific arguments. ") //$NON-NLS-1$
                .append("Add `dryRun=true` to preview changes inside a BM transaction.\n\n"); //$NON-NLS-1$

            sb.append(buildOperationCatalogHelp());

            sb.append("\n## Topics\n\n"); //$NON-NLS-1$
            sb.append("- `topic=workflow` - typical createObject -> addObjectAttribute -> Form workflow\n"); //$NON-NLS-1$
            sb.append("- `topic=types` - English-singular metadata type names\n"); //$NON-NLS-1$
            sb.append("- `topic=availability` - which operation groups are wired vs deferred\n"); //$NON-NLS-1$
            sb.append("- `topic=composerWorkflow` - setupSettingsComposerOnForm scenario for reports\n"); //$NON-NLS-1$
            sb.append("- `topic=matrixWorkflow` - matrix-style report scenario (rows x columns)\n"); //$NON-NLS-1$
            sb.append("- `topic=errorTags` - structured error tags reference (1.37)\n"); //$NON-NLS-1$
            sb.append("- `topic=parameters` - the full rules of the parameters whose " //$NON-NLS-1$
                + "schema description is one line\n"); //$NON-NLS-1$
            sb.append("- `topic=<operation>` - the contract of that operation: its arguments with " //$NON-NLS-1$
                + "types and the defaults and allowed values the schema declares. Requiredness " //$NON-NLS-1$
                + "for one operation is not derived; the contract says that the facade schema " //$NON-NLS-1$
                + "requires only `operation`. The rules of a parameter are in `topic=parameters`\n"); //$NON-NLS-1$
            sb.append("\nSource: the operation list comes from the edit_metadata handler registry; " //$NON-NLS-1$
                + "argument contracts come from `edit_metadata.getInputSchema()` and " //$NON-NLS-1$
                + "`schema/operation-parameters.tsv` (derived from the handler source).\n"); //$NON-NLS-1$
            return ToolResult.success().put("help", sb.toString()).toJson(); //$NON-NLS-1$
        }
        switch (topic.toLowerCase())
        {
            case "workflow": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildWorkflowHelp()).toJson(); //$NON-NLS-1$
            case "types": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildTypesHelp()).toJson(); //$NON-NLS-1$
            case "availability": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildAvailabilityHelp()).toJson(); //$NON-NLS-1$
            case "composerworkflow": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildComposerWorkflowHelp()).toJson(); //$NON-NLS-1$
            case "matrixworkflow": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildMatrixWorkflowHelp()).toJson(); //$NON-NLS-1$
            case "errortags": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", buildErrorTagsHelp()).toJson(); //$NON-NLS-1$
            case "parameters": //$NON-NLS-1$
                return ToolResult.success().put("topic", topic) //$NON-NLS-1$
                    .put("text", parametersHelp()).toJson(); //$NON-NLS-1$
            default:
                // An operation name is a topic too, and the most useful one: a caller about to make
                // a call wants the contract of THAT operation - its arguments with types and the
                // defaults and allowed values the schema declares; requiredness for one operation
                // is not derived, and the contract says so - not the hundred the union schema
                // lists for every operation this facade accepts.
                String operation = JsonUtils.normalizeOperationToken(topic);
                if (registry.containsKey(operation))
                {
                    java.util.List<String> parameters = OperationParameters.of("EditMetadataTool", operation); //$NON-NLS-1$
                    java.util.Set<String> own = new java.util.LinkedHashSet<>();
                    for (String entry : OperationParameters.establishedFor("EditMetadataTool", operation)) //$NON-NLS-1$
                    {
                        own.add(OperationParameters.nameOf(entry));
                    }
                    java.util.Set<String> shared = new java.util.LinkedHashSet<>(parameters);
                    shared.removeAll(own);
                    OpEntry entry = registry.get(operation);
                    String text = ru.aiedt.mcp.server.support.ParameterHelp.renderNamed(NAME, //$NON-NLS-1$
                        operation, getInputSchema(), own, shared, java.util.Collections.emptyMap(),
                        "schema/operation-parameters.tsv#EditMetadataTool:" + operation, //$NON-NLS-1$
                        entry == null || entry.help.isEmpty() ? null : entry.help);
                    ToolResult result = ToolResult.success().put("topic", topic) //$NON-NLS-1$
                        .put("operation", operation) //$NON-NLS-1$
                        .put("parameters", parameters) //$NON-NLS-1$
                        .put("text", text); //$NON-NLS-1$
                    com.google.gson.JsonObject contract =
                        ru.aiedt.mcp.server.support.OperationContract.parseFenced(text);
                    if (contract != null)
                    {
                        result.put("contract", contract); //$NON-NLS-1$
                    }
                    return result.toJson();
                }
                java.util.Map<String, String> described = new java.util.LinkedHashMap<>();
                for (java.util.Map.Entry<String, OpEntry> e : registry.entrySet())
                {
                    String note = e.getValue().help;
                    described.put(e.getKey(), note.isEmpty() ? e.getValue().group : note);
                }
                String refusal = "Unknown topic: " + topic //$NON-NLS-1$
                    + ". Available: workflow, types, availability, composerWorkflow, " //$NON-NLS-1$
                    + "matrixWorkflow, errorTags, parameters - or the name of any operation, " //$NON-NLS-1$
                    + "which answers with its contract."
                    + ru.aiedt.mcp.server.support.FacadeHelpSearch.closestMatches(operation,
                        registry.keySet(), described);
                return ToolResult.error(refusal).toJson();
        }
    }

    private String buildComposerWorkflowHelp()
    {
        return "Set up a settings composer on a Report form (the recommended way to expose " //$NON-NLS-1$
            + "DCS settings to end users).\n\n" //$NON-NLS-1$
            + "1. Create the report and its DCS schema:\n" //$NON-NLS-1$
            + "   - edit_metadata operation=createObject objectType=Report name=Sales\n" //$NON-NLS-1$
            + "   - dcs_workshop operation=create_schema objectName=Report.Sales\n" //$NON-NLS-1$
            + "2. Build the schema content (datasets, parameters, calc fields):\n" //$NON-NLS-1$
            + "   - dcs_workshop operation=add_dataset objectName=Report.Sales name=Main \\\n" //$NON-NLS-1$
            + "       queryText=\"VYBRAT * IZ Document.Realizatsiya\"\n" //$NON-NLS-1$
            + "   - dcs_workshop operation=add_calculated_field name=Total expression=\"Sum * Qty\"\n" //$NON-NLS-1$
            + "3. Create the form and wire the composer:\n" //$NON-NLS-1$
            + "   - edit_metadata operation=createForm ownerFqn=Report.Sales formType=Form\n" //$NON-NLS-1$
            + "   - edit_metadata operation=setupSettingsComposerOnForm \\\n" //$NON-NLS-1$
            + "       formFqn=Report.Sales.Forms.Form\n" //$NON-NLS-1$
            + "4. Optionally pre-fill default settings:\n" //$NON-NLS-1$
            + "   - dcs_workshop operation=add_grouping field=Manager groupingType=Items\n" //$NON-NLS-1$
            + "   - dcs_workshop operation=add_filter field=Period comparisonType=Between\n"; //$NON-NLS-1$
    }

    private String buildMatrixWorkflowHelp()
    {
        return "Build a matrix report (rows x columns x values) using DCS structure.\n\n" //$NON-NLS-1$
            + "1. Create the schema and dataset.\n" //$NON-NLS-1$
            + "2. Add a calculated total: dcs_workshop add_total expression=Quantity \\\n" //$NON-NLS-1$
            + "       aggregateFunction=Sum\n" //$NON-NLS-1$
            + "3. Build the structure - one root with a nested table:\n" //$NON-NLS-1$
            + "   - dcs_workshop add_grouping field=Product groupingType=Items\n" //$NON-NLS-1$
            + "   - dcs_workshop add_settings_table field=Period (deferred to 1.37+)\n" //$NON-NLS-1$
            + "4. Apply conditional appearance for highlighting:\n" //$NON-NLS-1$
            + "   - dcs_workshop add_appearance conditionType=Greater conditionValue=1000 \\\n" //$NON-NLS-1$
            + "       appearance=\"BackColor=#FFFF00\"\n" //$NON-NLS-1$
            + "5. Form: setupSettingsComposerOnForm; the matrix renders automatically.\n"; //$NON-NLS-1$
    }

    private String buildErrorTagsHelp()
    {
        return "Structured error tags surfaced in the JSON response (1.37).\n\n" //$NON-NLS-1$
            + "Top-level fields next to `error`:\n" //$NON-NLS-1$
            + "- `supportLock` { object, userSupportMode, canEdit, guard, hint } -\n" //$NON-NLS-1$
            + "    object is on vendor support; use an extension instead. `object` is the address\n" //$NON-NLS-1$
            + "    the guard judged, `userSupportMode` the mode the registry holds,\n" //$NON-NLS-1$
            + "    `guard` = model_editability_guard.\n" //$NON-NLS-1$
            + "- `standardAttributeConflict` { name, conflictsWith, ownerType, source } -\n" //$NON-NLS-1$
            + "    candidate name shadows a platform-standard attribute. Pick another name.\n" //$NON-NLS-1$
            + "- `alreadyExists` { name, ownerFqn, kind } - the child is already present.\n" //$NON-NLS-1$
            + "- `notFound` { name, ownerFqn, kind } - target child does not exist.\n" //$NON-NLS-1$
            + "- `queryValidation` { issues, statistics } - QL/DCS query has parse errors.\n" //$NON-NLS-1$
            + "- `expressionValidation` { issues, statistics } - DCS expression has parse errors.\n" //$NON-NLS-1$
            + "- `fontColorGuard` { appearance, hint } - JSON object/array passed where a string\n" //$NON-NLS-1$
            + "    was expected (use 'Arial,12,bold' / '#RRGGBB' instead).\n" //$NON-NLS-1$
            + "- `settingsVariantRequired` { variants, argument, createWith } - a DCS settings write " //$NON-NLS-1$
            + "    on a schema with two or more settings variants, and the call names no variantName.\n" //$NON-NLS-1$
            + "    Nothing was written; `variants` lists the names to pass and `createWith` the " //$NON-NLS-1$
            + "    operation that makes a new variant (add_settings_variant).\n" //$NON-NLS-1$
            + "- `autoBorrowed` [fqn, ...] - extension auto-borrowed objects (the owner, its tabular " //$NON-NLS-1$
            + "section, and any referenced metadata targets)\n" //$NON-NLS-1$
            + "    (success path).\n" //$NON-NLS-1$
            + "- `settingsWarnings` [ { variant, path, kind, name, comparisonType } ] - a DCS settings\n" //$NON-NLS-1$
            + "    write went through and left a filter item switched on that compares against nothing\n" //$NON-NLS-1$
            + "    (`emptyFilterValue`), or a data parameter holding a standard period with no dates\n" //$NON-NLS-1$
            + "    (`emptyPeriod`). `variant` is the settings variant, or `default` for the schema's own\n" //$NON-NLS-1$
            + "    settings and for a dynamic list. A warning, not a refusal; absent when there is none\n" //$NON-NLS-1$
            + "    (success path).\n\n" //$NON-NLS-1$
            + "AI agent pattern: branch on `response.alreadyExists` etc. instead of parsing\n" //$NON-NLS-1$
            + "the human-readable `error` text.\n"; //$NON-NLS-1$
    }

    private String buildWorkflowHelp()
    {
        return "1. createObject objectType=Catalog name=Products\n" //$NON-NLS-1$
            + "2. addObjectAttribute ownerFqn=Catalog.Products name=Article\n" //$NON-NLS-1$
            + "3. addTabularSection ownerFqn=Catalog.Products name=Specifications\n" //$NON-NLS-1$
            + "4. addTabularSectionAttribute ownerFqn=Catalog.Products tabularSectionName=Specifications name=Quantity\n" //$NON-NLS-1$
            + "5. setObjectProperty ownerFqn=Catalog.Products propertyName=Synonym propertyValue=Products\n"; //$NON-NLS-1$
    }

    private String buildTypesHelp()
    {
        return "Use English-singular type names: Catalog, Document, ChartOfAccounts, " //$NON-NLS-1$
            + "ChartOfCharacteristicTypes, ChartOfCalculationTypes, BusinessProcess, Task, " //$NON-NLS-1$
            + "ExchangePlan, DataProcessor, Report, InformationRegister, AccumulationRegister, " //$NON-NLS-1$
            + "AccountingRegister, CalculationRegister, Enum, CommonModule, CommonForm, " //$NON-NLS-1$
            + "Subsystem, Role, FunctionalOption, DefinedType, EventSubscription. " //$NON-NLS-1$
            + "Russian equivalents auto-resolve via MetadataTypeCatalog."; //$NON-NLS-1$
    }

    private String buildAvailabilityHelp()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("Object group (15): implemented in 1.33, enhanced in 1.40 (propertyMismatch, cascade form cleanup) + 1.43.x A2 (list-valued references / movements, set_object_type) + scalar references (set_object_reference / clear_object_reference).\n"); //$NON-NLS-1$
        sb.append("Specialized group (16): implemented in 1.40 (BmRightsHelper, BmDefinedTypeHelper, BmSubsystemHelper, BmEventSubscriptionHelper) + HTTP/Web service ops + 1.43.x A3 (Task addressing attributes, ChartOfAccounts accounting flags, CalculationRegister recalculations, predefined data items).\n"); //$NON-NLS-1$
        sb.append("Form constructor (19): implemented in 1.40 (replaces edit_form; FormBaseSetup 11 base props for Generic+empty).\n"); //$NON-NLS-1$
        sb.append("Template group (4): implemented in 1.40. Spreadsheet API present? ") //$NON-NLS-1$
            .append(BmTemplateHelper.isAvailable()).append("\n"); //$NON-NLS-1$
        sb.append("Extension group (5): implemented in 1.40. Adopt service present? ") //$NON-NLS-1$
            .append(BmExtensionHelper.isAvailable()).append("\n"); //$NON-NLS-1$
        sb.append("DCS group (27): implemented in 1.40 (replaces dcs_workshop spike). DCS API present? ") //$NON-NLS-1$
            .append(BmDcsHelper.isAvailable()).append("\n"); //$NON-NLS-1$
        sb.append("Rights API present (for setRoleRight)? ") //$NON-NLS-1$
            .append(ru.aiedt.mcp.server.support.BmRightsHelper.isAvailable()).append("\n"); //$NON-NLS-1$
        sb.append("Common group (2): move_item moves a form item between containers; " //$NON-NLS-1$
            + "remove_item removes a form item (formFqn or containerFqn plus name); for a template " //$NON-NLS-1$
            + "or a metadata object it refuses and names the operation that removes from it.\n"); //$NON-NLS-1$
        sb.append("\nDefensive layers (1.40):\n"); //$NON-NLS-1$
        sb.append("- 3.8.1 EventSubscription handler auto-prefix CommonModule.\n"); //$NON-NLS-1$
        sb.append("- 3.8.2 Extension CommonModule guards (privileged, global+server).\n"); //$NON-NLS-1$
        sb.append("- 3.8.3 Generic+empty form 11 base properties scaffold.\n"); //$NON-NLS-1$
        sb.append("- 3.8.4 CommonForm createObject auto-creates inner form.\n"); //$NON-NLS-1$
        return sb.toString();
    }

    static String formatResult(BmObjectHelper.Result r, String op)
    {
        if (r.ok)
        {
            ToolResult result = ToolResult.success()
                .put("operation", op) //$NON-NLS-1$
                .put("ownerFqn", r.fqn) //$NON-NLS-1$
                .put("message", r.message != null ? r.message : "ok"); //$NON-NLS-1$ //$NON-NLS-2$
            applyTags(result, r.tags);
            return result.toJson();
        }
        ToolResult err = ToolResult
            .error(op + " failed: " + (r.error != null ? r.error : "unknown error")) //$NON-NLS-1$ //$NON-NLS-2$
            .put("operation", op) //$NON-NLS-1$
            .put("ownerFqn", r.fqn); //$NON-NLS-1$
        applyTags(err, r.tags);
        return err.toJson();
    }

    /**
     * The answer of a refusal thrown before the write entry ran: the error shape
     * {@link #formatResult} gives a refusal thrown inside the transaction, with the preview tag a
     * preview carries there.
     *
     * @param fqn the owner the refused call named
     * @param dryRun whether the refused call was a preview
     * @param error the refusal text
     * @param op the operation's own name
     * @return the JSON answer
     */
    static String refusedResult(String fqn, boolean dryRun, String error, String op)
    {
        BmObjectHelper.Result r = new BmObjectHelper.Result();
        r.fqn = fqn;
        r.error = error;
        if (dryRun)
        {
            r.tags.put("dryRun", Boolean.TRUE); //$NON-NLS-1$
        }
        return formatResult(r, op);
    }

    static void applyTags(ToolResult result, Map<String, Object> tags)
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

    static String requireNonEmpty(String value, String paramName)
    {
        if (value == null || value.isEmpty())
        {
            return paramName + " is required. "; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    private String suggest(String op)
    {
        // Substring match is the strongest signal (partial name / extra
        // qualifier); otherwise fall back to the closest operation by
        // Levenshtein distance, and suggest nothing for gibberish instead of a
        // random first-by-alphabet entry (which misled agents on a typo).
        String lower = op.toLowerCase();
        String best = null;
        int bestDist = Integer.MAX_VALUE;
        for (String known : registry.keySet())
        {
            String k = known.toLowerCase();
            if (k.contains(lower) || lower.contains(k))
            {
                return known;
            }
            int d = levenshtein(lower, k);
            if (d < bestDist)
            {
                bestDist = d;
                best = known;
            }
        }
        // Only propose when reasonably close (threshold scales with the typed
        // length); otherwise no guess.
        int threshold = Math.max(3, lower.length() / 2);
        return (best != null && bestDist <= threshold) ? best : "(none)"; //$NON-NLS-1$
    }

    /**
     * Levenshtein edit distance (iterative two-row), used by {@link #suggest}
     * to map a mistyped operation name to the closest known one.
     */
    private static int levenshtein(String a, String b)
    {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
        {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++)
            {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    /**
     * Builds the single-source operation registry (op name -> group + help +
     * handler). Registered in the help-catalog group order; each handler is the
     * exact call the former dispatch switch made. Aliases (add_form_command /
     * add_command_handler, set_property / set_form_item_property, remove_item /
     * remove_item_universal) are separate entries sharing one handler. DCS and
     * Extensions are uniform delegates.
     */
    @SuppressWarnings("nls")
    private Map<String, OpEntry> buildRegistry()
    {
        Map<String, OpEntry> m = new LinkedHashMap<>();

        // ---- Objects (20) ----
        reg(m, "create_object", "Objects", "", p -> objectOps.opCreateObject(p));
        reg(m, "set_object_property", "Objects", "", p -> objectOps.opSetObjectProperty(p));
        reg(m, "add_object_attribute", "Objects", "", p -> objectOps.opAddObjectAttribute(p));
        reg(m, "remove_object_attribute", "Objects", "", p -> objectOps.opRemoveObjectAttribute(p));
        reg(m, "add_tabular_section", "Objects", "", p -> objectOps.opAddTabularSection(p));
        reg(m, "remove_tabular_section", "Objects", "", p -> objectOps.opRemoveTabularSection(p));
        reg(m, "add_tabular_section_attribute", "Objects", "", p -> objectOps.opAddTabularSectionAttribute(p));
        reg(m, "remove_tabular_section_attribute", "Objects", "", p -> objectOps.opRemoveTabularSectionAttribute(p));
        reg(m, "add_object_reference", "Objects", "list-valued refs / movements", p -> objectOps.opObjectReference(p, true));
        reg(m, "remove_object_reference", "Objects", "", p -> objectOps.opObjectReference(p, false));
        reg(m, "set_object_reference", "Objects", "scalar ref, e.g. ChartOfAccounts.extDimensionTypes", p -> objectOps.opSetObjectReference(p, true));
        reg(m, "clear_object_reference", "Objects", "", p -> objectOps.opSetObjectReference(p, false));
        reg(m, "set_object_type", "Objects", "Constant / SessionParameter", p -> objectOps.opSetObjectType(p));
        reg(m, "extend_object_type", "Objects", "adds types to an ADOPTED object, marked Extended; set_object_type writes nothing there", p -> objectOps.opExtendObjectType(p));
        reg(m, "remove_object", "Objects", "", p -> objectOps.opRemoveObject(p));
        reg(m, "sync_export", "Objects", "", p -> specializedOps.opSyncExport(p));
        reg(m, "set_help", "Objects", "author Help/<lang>.html + <help> ref; format=html|markdown|text", p -> specializedOps.opSetHelp(p, false));
        reg(m, "remove_help", "Objects", "", p -> specializedOps.opSetHelp(p, true));
        reg(m, "delete_metadata_object", "Objects", "remove an object or a child; Form, Template and Command take the full Type.Name.ChildType.ChildName address; dryRun previews, confirm applies; preset-gated", p -> {
            String gate = ToolGate.gateOrNull("delete_metadata_object");
            return gate != null ? gatedRejectJson("delete_metadata_object", gate) : new MetadataObjectDeleter().execute(p);
        });
        reg(m, "rename_metadata_object", "Objects", "rename a top-level object or a child (Attribute, TabularSection, Dimension, Resource, Form, Template, Command) by Type.Name or Type.Name.ChildType.ChildName; without confirm or with dryRun it previews and writes nothing; preset-gated", p -> {
            String gate = ToolGate.gateOrNull("rename_metadata_object");
            return gate != null ? gatedRejectJson("rename_metadata_object", gate)
                : convertRenamerMarkdownToJson(new MetadataObjectRenamer().execute(p), "rename_metadata_object");
        });
        reg(m, "add_metadata_attribute", "Objects", "delegates to the standalone add_metadata_attribute (preset-gated)", p -> {
            String gate = ToolGate.gateOrNull("add_metadata_attribute");
            return gate != null ? gatedRejectJson("add_metadata_attribute", gate) : new AttributeAdder().execute(p);
        });

        // ---- Specialized (29) ----
        reg(m, "add_register_field", "Specialized", "", p -> specializedOps.opAddRegisterField(p));
        reg(m, "remove_register_field", "Specialized", "", p -> specializedOps.opRemoveRegisterField(p));
        reg(m, "add_enum_value", "Specialized", "", p -> specializedOps.opAddEnumValue(p));
        reg(m, "add_addressing_attribute", "Specialized", "Task", p -> specializedOps.opAddAddressingAttribute(p));
        reg(m, "add_accounting_flag", "Specialized", "ChartOfAccounts", p -> specializedOps.opAddAccountingFlag(p));
        reg(m, "add_ext_dimension_accounting_flag", "Specialized", "ChartOfAccounts", p -> specializedOps.opAddExtDimensionAccountingFlag(p));
        reg(m, "add_predefined_account_subconto", "Specialized", "ChartOfAccounts: subconto types", p -> predefinedOps.opAddPredefinedAccountSubconto(p));
        reg(m, "remove_predefined_account_subconto", "Specialized", "", p -> predefinedOps.opRemovePredefinedAccountSubconto(p));
        reg(m, "add_recalculation", "Specialized", "CalculationRegister", p -> specializedOps.opAddRecalculation(p));
        reg(m, "add_recalculation_dimension", "Specialized", "", p -> specializedOps.opAddRecalculationDimension(p));
        reg(m, "add_predefined_item", "Specialized", "Catalog / ChartOf*", p -> predefinedOps.opAddPredefinedItem(p));
        reg(m, "add_subsystem_content", "Specialized", "Subsystem: object composition (<content>)", p -> contentOps.opAddSubsystemContent(p));
        reg(m, "remove_subsystem_content", "Specialized", "Subsystem: object composition (<content>)", p -> contentOps.opRemoveSubsystemContent(p));
        reg(m, "set_role_right", "Specialized", "", p -> roleOps.opSetRoleRight(p));
        reg(m, "set_defined_type_types", "Specialized", "", p -> specializedOps.opSetDefinedTypeTypes(p));
        reg(m, "set_restriction_template", "Specialized", "Role: named RLS condition template", p -> roleOps.opRestrictionTemplate(p, false));
        reg(m, "remove_restriction_template", "Specialized", "", p -> roleOps.opRestrictionTemplate(p, true));
        reg(m, "set_role_restriction", "Specialized", "Role: per-object per-right RLS condition", p -> roleOps.opRoleRestriction(p, false));
        reg(m, "remove_role_restriction", "Specialized", "", p -> roleOps.opRoleRestriction(p, true));
        reg(m, "add_event_subscription_handler", "Specialized", "BSL stub", p -> specializedOps.opAddEventHandler(p));
        reg(m, "set_event_subscription", "Specialized", "source + event + handler", p -> specializedOps.opSetEventSubscription(p));
        reg(m, "create_object_command", "Specialized", "+group", p -> specializedOps.opCreateObjectCommand(p));
        reg(m, "remove_command", "Specialized", "", p -> specializedOps.opRemoveCommand(p));
        reg(m, "add_exchange_plan_content", "Specialized", "+autoRecord", p -> contentOps.opAddExchangePlanContent(p));
        reg(m, "remove_exchange_plan_content", "Specialized", "", p -> contentOps.opRemoveExchangePlanContent(p));
        reg(m, "add_common_attribute_content", "Specialized", "+use", p -> contentOps.opAddCommonAttributeContent(p));
        reg(m, "remove_common_attribute_content", "Specialized", "", p -> contentOps.opRemoveCommonAttributeContent(p));
        reg(m, "add_functional_option_content", "Specialized", "FunctionalOption object/attribute, or FunctionalOptionsParameter use-list", p -> contentOps.opFunctionalOptionContent(p, true));
        reg(m, "remove_functional_option_content", "Specialized", "", p -> contentOps.opFunctionalOptionContent(p, false));

        // ---- Command interface (5) ----
        reg(m, "set_subsystems_order", "Command interface", "Configuration: order of subsystem sections", p -> commandInterfaceOps.opSetSubsystemsOrder(p));
        reg(m, "set_subsystem_visibility", "Command interface", "Configuration: show/hide a subsystem section; role=<Role FQN> sets one role's per-role view", p -> commandInterfaceOps.opSetSubsystemVisibility(p));
        reg(m, "set_main_section_command_visibility", "Command interface", "Configuration main section: show/hide a command; role=<Role FQN> for per-role", p -> commandInterfaceOps.opSetMainSectionCommandVisibility(p));
        reg(m, "set_subsystem_command_visibility", "Command interface", "subsystem command interface: show/hide a command; role=<Role FQN> for per-role", p -> commandInterfaceOps.opSetSubsystemCommandVisibility(p));
        reg(m, "set_command_placement", "Command interface", "place command into group, optional order", p -> commandInterfaceOps.opSetCommandPlacement(p));
        reg(m, "set_command_order", "Command interface", "batch-reorder commands in one group (commands JSON array)", p -> commandInterfaceOps.opSetCommandOrder(p));

        // ---- Services HTTP/SOAP (9) ----
        reg(m, "create_http_service", "Services HTTP/SOAP", "", p -> serviceOps.opCreateHttpService(p));
        reg(m, "add_url_template", "Services HTTP/SOAP", "", p -> serviceOps.opAddUrlTemplate(p));
        reg(m, "add_url_template_method", "Services HTTP/SOAP", "", p -> serviceOps.opAddUrlTemplateMethod(p));
        reg(m, "remove_url_template", "Services HTTP/SOAP", "", p -> serviceOps.opRemoveUrlTemplate(p));
        reg(m, "remove_url_template_method", "Services HTTP/SOAP", "", p -> serviceOps.opRemoveUrlTemplateMethod(p));
        reg(m, "create_web_service", "Services HTTP/SOAP", "", p -> serviceOps.opCreateWebService(p));
        reg(m, "add_web_service_operation", "Services HTTP/SOAP", "+returningValueType", p -> serviceOps.opAddWebServiceOperation(p));
        reg(m, "remove_web_service_operation", "Services HTTP/SOAP", "", p -> serviceOps.opRemoveWebServiceOperation(p));
        reg(m, "add_operation_parameter", "Services HTTP/SOAP", "typed Web operation parameter", p -> serviceOps.opAddOperationParameter(p));

        // ---- Forms (33) ----
        reg(m, "create_form", "Forms", "", p -> formCreateOps.opCreateForm(p));
        reg(m, "add_form_attribute", "Forms", "", p -> formItemsOps.opAddFormAttribute(p));
        reg(m, "add_form_attribute_column", "Forms", "", p -> formItemsOps.opAddFormAttributeColumn(p));
        reg(m, "add_dynamic_list_table", "Forms", "", p -> formItemsOps.opAddDynamicListTable(p));
        reg(m, "add_field", "Forms", "", p -> formItemsOps.delegateToEditForm("add_field", p));
        reg(m, "add_group", "Forms", "", p -> formItemsOps.delegateToEditForm("add_group", p));
        reg(m, "add_button", "Forms", "", p -> formItemsOps.delegateToEditForm("add_button", p));
        reg(m, "add_table", "Forms", "", p -> formItemsOps.delegateToEditForm("add_table", p));
        reg(m, "add_decoration", "Forms", "", p -> formItemsOps.delegateToEditForm("add_decoration", p));
        reg(m, "add_radio_button", "Forms", "delegates to add_field elementType=RadioButton", p -> formItemsOps.delegateToEditFormAsRadioButton(p));
        reg(m, "set_property", "Forms", "set a form item property", p -> formItemsOps.opSetFormItemProperty(p));
        reg(m, "list_pictures", "Forms", "", p -> formItemsOps.opListPictures(p));
        reg(m, "add_command_handler", "Forms", "", p -> formItemsOps.opAddFormCommand(p));
        reg(m, "add_form_event_handler", "Forms", "", p -> formEventOps.opAddFormEventHandler(p));
        reg(m, "remove_form_event_handler", "Forms", "", p -> formEventOps.opRemoveFormEventHandler(p));
        reg(m, "add_form_parameter", "Forms", "", p -> formItemsOps.opAddFormParameter(p));
        reg(m, "remove_form_parameter", "Forms", "", p -> formItemsOps.opRemoveFormParameter(p));
        reg(m, "add_form_command_interface_item", "Forms", "", p -> formCommandInterfaceOps.opAddFormCommandInterfaceItem(p));
        reg(m, "remove_form_command_interface_item", "Forms", "", p -> formCommandInterfaceOps.opRemoveFormCommandInterfaceItem(p));
        reg(m, "set_form_command_interface_item_property", "Forms", "", p -> formCommandInterfaceOps.opSetFormCommandInterfaceItemProperty(p));
        reg(m, "add_form_item_functional_option", "Forms", "", p -> miscOps.opFormItemFunctionalOption(p, true));
        reg(m, "remove_form_item_functional_option", "Forms", "", p -> miscOps.opFormItemFunctionalOption(p, false));
        reg(m, "setup_settings_composer_on_form", "Forms", "", p -> formItemsOps.opSetupSettingsComposerOnForm(p));
        reg(m, "remove_form_item", "Forms", "", p -> formItemsOps.delegateToEditForm("remove_form_item", p));
        reg(m, "remove_form_attribute", "Forms", "delete a form attribute (+deleteDataItems)", p -> formItemsOps.opRemoveFormAttribute(p));
        reg(m, "add_form_command", "Forms", "alias of add_command_handler", p -> formItemsOps.opAddFormCommand(p));
        reg(m, "remove_form_command", "Forms", "delete a form command (form.getFormCommands), incl. orphans", p -> formItemsOps.opRemoveFormCommand(p));
        reg(m, "set_form_command_property", "Forms", "set a form command display property: title / representation (Auto,Text,Picture,TextPicture) / picture (build-limited)", p -> formItemsOps.opSetFormCommandProperty(p));
        reg(m, "set_form_item_property", "Forms", "alias of set_property", p -> formItemsOps.opSetFormItemProperty(p));
        reg(m, "add_form_appearance_rule", "Forms", "conditional appearance rule: itemNames, condition, appearance", p -> formAppearanceOps.opAddFormAppearanceRule(p));
        reg(m, "list_form_appearance_rules", "Forms", "the form's conditional appearance rules", p -> formAppearanceOps.opListFormAppearanceRules(p));
        reg(m, "remove_form_appearance_rule", "Forms", "remove a rule by index or by the field of its condition", p -> formAppearanceOps.opRemoveFormAppearanceRule(p));
        reg(m, "set_excluded_commands", "Forms", "keep standard commands out of a form object's command interface: itemPath, commands, mode", p -> formExcludedCommandsOps.opSetExcludedCommands(p));

        // ---- Templates (6) ----
        reg(m, "add_template", "Templates", "", p -> templateOps.opAddTemplate(p));
        reg(m, "set_template_content", "Templates", "", p -> templateOps.opSetTemplateContent(p));
        reg(m, "get_template_content", "Templates", "", p -> templateOps.opGetTemplateContent(p));
        reg(m, "set_template_cell", "Templates", "", p -> templateOps.opTemplateCellOp("set_template_cell", p));
        reg(m, "merge_template_cells", "Templates", "", p -> templateOps.opTemplateCellOp("merge_template_cells", p));
        reg(m, "draw_template", "Templates", "", p -> templateOps.opTemplateCellOp("draw_template", p));

        // ---- BusinessProcess route map (4) ----
        reg(m, "create_route_map", "BusinessProcess route map", "", p -> routeMapOps.opCreateRouteMap(p));
        reg(m, "get_route_map", "BusinessProcess route map", "", p -> routeMapOps.opGetRouteMap(p));
        reg(m, "remove_route_map", "BusinessProcess route map", "", p -> routeMapOps.opRemoveRouteMap(p));
        reg(m, "set_task_addressing", "BusinessProcess route map", "", p -> specializedOps.opSetTaskAddressing(p));

        // ---- Extensions (5) - uniform delegate miscOps.opExtensionAdopt(op, params) ----
        for (String adoptOp : Arrays.asList("adopt_object", "adopt_objects", "adopt_child",
            "adopt_form_item", "adopt_module"))
        {
            reg(m, adoptOp, "Extensions", "", p -> miscOps.opExtensionAdopt(adoptOp, p));
        }

        // ---- DCS (51) - uniform delegate to DcsWorkshopTool ----
        for (String dcsOp : Arrays.asList(
            "create_report_schema", "add_data_set", "add_data_set_field",
            "add_schema_parameter", "set_schema_parameter", "remove_schema_parameter",
            "move_schema_parameter", "add_calculated_field", "add_total_field",
            "add_user_field", "remove_data_set", "add_settings_group",
            "add_settings_table", "add_settings_chart", "add_settings_filter",
            "add_settings_filter_group", "add_order", "add_settings_order",
            "add_settings_selected_field", "remove_settings_selected_field",
            "add_settings_variant", "set_settings_parameter", "remove_settings_item",
            "add_conditional_appearance", "remove_conditional_appearance",
            "set_data_set_field_appearance", "set_output_parameter", "repair_report_schema",
            "add_data_set_link", "set_data_set_link_property", "remove_data_set_link",
            "set_data_set_property", "set_data_set_query", "remove_data_set_field",
            "set_calculated_field", "remove_calculated_field", "set_total_field",
            "remove_total_field", "clear_settings_selected_fields", "remove_settings_filter",
            "remove_settings_order", "set_settings_item_user_mode", "remove_settings_variant",
            "clone_settings_variant", "add_query_field", "remove_query_field",
            "add_query_condition", "remove_query_condition", "add_data_source",
            "remove_data_source", "set_data_source_property"))
        {
            reg(m, dcsOp, "DCS", "", p -> miscOps.delegateToDcsWorkshop(dcsOp, p));
        }

        // ---- Common (3) ----
        reg(m, "move_item", "Common", "", p -> miscOps.opMoveItem(p));
        reg(m, "remove_item", "Common", "", p -> miscOps.opRemoveItem(p));
        reg(m, "remove_item_universal", "Common", "alias of remove_item", p -> miscOps.opRemoveItem(p));

        return Collections.unmodifiableMap(m);
    }


    /**
     * The full text of the parameters whose schema description was shortened.
     * <p>
     * Their prose used to sit in the tool schema, where every client pays for it in every session
     * before a single call is made - measured at 12 541 characters across 28 parameters, inside a
     * catalogue of 139 923. It is not gone: every parameter is still declared, with its type and a
     * line saying what it is, so nothing became undiscoverable. What moved is the detail, to here,
     * where it is read by whoever needs it.
     * </p>
     *
     * @return the parameters, each with the text the schema used to carry.
     */
    private static String parametersHelp()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Parameter detail\n\n"); //$NON-NLS-1$
        sb.append("These parameters carry more rules than their one-line schema description " //$NON-NLS-1$
            + "states. Every one of them is still declared in the schema - this is the detail, " //$NON-NLS-1$
            + "not a second list of parameters.\n\n"); //$NON-NLS-1$
        sb.append("### addressingAttributes\n\n"); //$NON-NLS-1$
        sb.append("set_task_addressing: the addressing attributes (реквизиты адресации) the Task must have, as a JSON array of {\"name\":<name>, \"type\"?:<type>, \"dimension\"?:<InformationRegister.X.Dimension.Y or a dimension name of the addressing register>}. names are compared without regard to case. An attribute that is already on the Task is left as it is; one that is missing is created with the type and dimension the entry gives it, which is add_addressing_attribute's work done in the same call. An attribute named with neither type nor dimension and not already there is refused - the tool does not guess a type. An attribute left without a dimension takes the addressing register's dimension of the same name; when the register has none by that name the call is refused with the register's dimensions, because EDT reports an addressing attribute without a dimension as an error. The read-back lists the attribute names the Task holds afterwards.\n\n"); //$NON-NLS-1$
        sb.append("### addressingRegister\n\n"); //$NON-NLS-1$
        sb.append("set_task_addressing: the InformationRegister the Task is addressed in (задача адресуется), as an FQN - InformationRegister.<Name>. It is the register whose dimensions the addressing attributes draw on. One of the four arguments of set_task_addressing; a call naming none of them is refused with the list.\n\n"); //$NON-NLS-1$
        sb.append("### attributeName\n\n"); //$NON-NLS-1$
        sb.append("Form attribute name for add_dynamic_list_table / add_form_attribute_column and for set_property targeting an attribute's extInfo (e.g. a DynamicList's queryText / customQuery). For add_form_attribute_column prefer parentAttributeName; attributeName is accepted as an alias.\n\n"); //$NON-NLS-1$
        sb.append("### autoGenerateColumns\n\n"); //$NON-NLS-1$
        sb.append("add_table with dataPath: auto-create columns for every attribute of the " //$NON-NLS-1$
            + "underlying tabular section / value table. Default false.\n\n"); //$NON-NLS-1$
        sb.append("### batch\n\n"); //$NON-NLS-1$
        sb.append("Run several operations from ONE call. With batch=true the `operations` array runs in order, each op in its own BM transaction; projectName / ownerFqn / formFqn / dryRun are inherited from the outer call when an op omits them. For remove_object / delete_metadata_object, inherited dryRun=true keeps the entry a preview even when that entry carries confirm=true. Later ops may depend on earlier ones (create_object then add_object_attribute to the new object). NOT ATOMIC: each op commits on its own, so a failure partway leaves the earlier ops applied - there is no rollback of the batch. With dryRun each op previews in its own transaction, so an op that needs an object an earlier op would create fails; such a failure, and one that follows from an earlier op that failed to create the object, carries derivedFailure=true and causedByOperation=<index>. Response: batchResults[] (index, operation, ok, response) plus ok / fail counts and stoppedOnError. Use it to author a whole object (attributes + tabular sections + forms) or add many attributes in a single round-trip.\n\n"); //$NON-NLS-1$
        sb.append("Before anything runs, the whole batch is read for what can be told without touching the project: an operation this tool does not have, an entry naming no operation, an argument of a name neither the schema nor the operation map knows, an entry carrying batch or operations of its own. If any of that is found the batch is NOT started, nothing is changed, and the answer lists every such entry by its index in refusedBeforeRunning. What is visible only while running - the object is not there, the name is taken - still comes back per operation in batchResults.\n\n"); //$NON-NLS-1$
        sb.append("### cascadeDependencies\n\n"); //$NON-NLS-1$
        sb.append("set_role_right: when granting (value=true), ALSO grant the rights this one REQUIRES per the platform dependency model (Update->Read, Posting->Read+Update, InteractiveInsert->Insert+View+Edit, ...) so the role stays consistent. Grant-direction only - never revokes, never over-grants (granting Read never implies Update). Auto-added prerequisites are listed in cascadedRights. Default false.\n\n"); //$NON-NLS-1$
        sb.append("### childKind\n\n"); //$NON-NLS-1$
        sb.append("Child kind for adopt_child: Form / Attribute / TabularSection / Template " //$NON-NLS-1$
            + "/ Command / Dimension / Resource. Russian aliases accepted (Форма / " //$NON-NLS-1$
            + "Реквизит / ТабличнаяЧасть / Макет / Команда / Измерение / Ресурс).\n\n"); //$NON-NLS-1$
        sb.append("### commands\n\n"); //$NON-NLS-1$
        sb.append("set_command_order: a JSON array of command FQNs/names in the desired leading order, e.g. [\"CommonCommand.X\", \"Catalog.Y.Command.Z\"]. Reorders these within the group in one transaction; commands already present but not listed keep their relative order after them.\n\n"); //$NON-NLS-1$
        sb.append("### comment\n\n"); //$NON-NLS-1$
        sb.append("addObjectAttribute / addTabularSectionAttribute / addRegisterField: " //$NON-NLS-1$
            + "developer comment. Also the FormParameter comment for add_form_parameter. " //$NON-NLS-1$
            + "Optional.\n\n"); //$NON-NLS-1$
        sb.append("### condition\n\n"); //$NON-NLS-1$
        sb.append("set_restriction_template: the RLS restriction-template condition body (referenced by object RLS via #<templateName>(...)). set_role_restriction: the ROW-LEVEL RLS condition written on targetFqn's <right> (<restrictionByCondition><condition>). Ignored by the remove_* variants. Other role content is preserved.\n\n"); //$NON-NLS-1$
        sb.append("### confirm\n\n"); //$NON-NLS-1$
        sb.append("remove_object / delete_metadata_object / rename_metadata_object: carries out the " //$NON-NLS-1$
            + "operation rather than returning a preview. Call once without confirm, or with " //$NON-NLS-1$
            + "dryRun=true, to see what would be affected. Explicit dryRun=true wins over " //$NON-NLS-1$
            + "confirm=true, including when inherited by a batch entry. rename_metadata_object follows " //$NON-NLS-1$
            + "the same rule: without confirm=true, or with dryRun=true, it returns a dry-run preview " //$NON-NLS-1$
            + "and writes nothing. Both delete_metadata_object and rename_metadata_object accept a " //$NON-NLS-1$
            + "full child address Type.Name.ChildType.ChildName (for example " //$NON-NLS-1$
            + "Document.Order.Form.OrderForm); a child address never acts on the owner. Existing " //$NON-NLS-1$
            + "preset gates still apply to all three operation names. Ignored by every other " //$NON-NLS-1$
            + "operation.\n\n"); //$NON-NLS-1$
        sb.append("### currentPerformer\n\n"); //$NON-NLS-1$
        sb.append("set_task_addressing: the SessionParameter the current performer of the Task comes from (текущий исполнитель), as an FQN - SessionParameter.<Name>. One of the four arguments of set_task_addressing.\n\n"); //$NON-NLS-1$
        sb.append("### containerFqn\n\n"); //$NON-NLS-1$
        sb.append("For remove_item and move_item: the form FQN, accepted as an alias of formFqn. remove_item finds the item named by `name` anywhere on the form, root included, and takes no parent group. For move_item the destination container is parentName (omit it to move the item to the form root) and beforeName places it in front of a named sibling.\n\n"); //$NON-NLS-1$
        sb.append("### content\n\n"); //$NON-NLS-1$
        sb.append("Plain-text content for a TextDocument (Template.txt) or HTMLDocument (Template.htmldoc) template. Used by add_template (fill on create), set_template_content (replace whole content, empty string clears), and returned by get_template_content. For SpreadsheetDocument use mxl_workshop, for DataCompositionSchema use dcs_workshop.\n\n"); //$NON-NLS-1$
        sb.append("### disableIndices\n\n"); //$NON-NLS-1$
        sb.append("rename_metadata_object: numbers of changes to leave out, comma-separated (taken " //$NON-NLS-1$
            + "from the dry run). The preview gives one number to each change the rename may switch " //$NON-NLS-1$
            + "off and repeats it on every place of that change, so a number removes all its places at " //$NON-NLS-1$
            + "once; an empty group takes no number. Text mentions the rename does not change are listed " //$NON-NLS-1$
            + "without a number and cannot be disabled. Only skippable changes may be turned off. " //$NON-NLS-1$
            + "Example: '2,3,5'\n\n"); //$NON-NLS-1$
        sb.append("### elementType\n\n"); //$NON-NLS-1$
        sb.append("Element subtype: add_field (InputField / CheckBox / RadioButton / Label / Image / SpreadSheetDocument / HTMLDocument / TextDocument / FormattedDocument / Calendar / ProgressBar / TrackBar / Period / Planner / PDFDocument / Chart / GanttChart / Dendrogram / Flowchart / GeographicalMap); add_group (UsualGroup / Pages / Page / Column / CommandBar / ButtonGroup / Popup); add_decoration (Label / Picture).\n\n"); //$NON-NLS-1$
        sb.append("### event\n\n"); //$NON-NLS-1$
        sb.append("Event name. set_event_subscription: a platform event (BeforeWrite / OnWrite / BeforeDelete / Filling / Posting / UndoPosting; free string, soft-validated - an unknown value is set with a warning, not rejected). add_form_event_handler / set_form_event_handler: a form event name (OnOpen, BeforeWrite; Russian ПриОткрытии / ПередЗаписью accepted).\n\n"); //$NON-NLS-1$
        sb.append("### fillChecking\n\n"); //$NON-NLS-1$
        sb.append("addObjectAttribute / addTabularSectionAttribute / addRegisterField: fill-check mode. DontCheck | ShowError. Applied in the same call (1 call instead of a follow-up setObjectProperty) where the field kind supports the property; unsupported ones surface in failedProperties. Optional.\n\n"); //$NON-NLS-1$
        sb.append("### formName\n\n"); //$NON-NLS-1$
        sb.append("Form name for createForm. Falls back to `name` when omitted. For a " //$NON-NLS-1$
            + "CommonForm pass ownerFqn=CommonForm.<Name> (or ownerFqn=CommonForm + " //$NON-NLS-1$
            + "formName=<Name>) - it is created as a top-level common form, not attached " //$NON-NLS-1$
            + "to a Forms collection.\n\n"); //$NON-NLS-1$
        sb.append("### formFqn\n\n"); //$NON-NLS-1$
        sb.append("FQN of the form for form operations (e.g. Catalog.Users.Form.ItemForm, " //$NON-NLS-1$
            + "CommonForm.X.Form). Used by add_form_attribute / add_form_parameter / " //$NON-NLS-1$
            + "add_field / ...\n\n"); //$NON-NLS-1$
        sb.append("### group\n\n"); //$NON-NLS-1$
        sb.append("set_command_placement: the target command-interface group. Either a friendly name - Important / Normal / SeeAlso / Create / Reports / Service - a bare or StandardCommandGroup.-prefixed platform token (NavigationPanelImportant / NavigationPanelOrdinary / NavigationPanelSeeAlso / ActionsPanelCreate / ActionsPanelReports / ActionsPanelTools), or a custom group FQN CommandGroup.<name>. set_command_order: same group selection (one group, reordered). create_object_command: the command-interface group of the command it creates. The platform refuses to load a configuration whose command carries no group, so a call naming none writes FormCommandBarImportant. An object command accepts those same names plus the five Form* groups - FormCommandBarImportant / FormCommandBarCreateBasedOn / FormNavigationPanelGoTo / FormNavigationPanelImportant / FormNavigationPanelSeeAlso, friendly aliases CommandBar / BasedOn / GoTo / FormImportant / FormSeeAlso - and a custom group FQN CommandGroup.<name>. A name matching none of them is refused with the accepted names before the project is read, so nothing is written.\n\n"); //$NON-NLS-1$
        sb.append("### namespace\n\n"); //$NON-NLS-1$
        sb.append("create_web_service: XML URI namespace (e.g. " //$NON-NLS-1$
            + "'http://example.com/myservice'). Required - platform rejects empty " //$NON-NLS-1$
            + "namespaces.\n\n"); //$NON-NLS-1$
        sb.append("### listMode\n\n"); //$NON-NLS-1$
        sb.append("set_object_property on a list-shaped property, set_object_type and " //$NON-NLS-1$
            + "set_defined_type_types: replace (default), add, remove, clear. Type carriers " //$NON-NLS-1$
            + "refuse clear because they must keep at least one type. Lists on the configuration root are usePurposes, " //$NON-NLS-1$
            + "requiredMobileApplicationPermissions, " //$NON-NLS-1$
            + "requiredMobileApplicationPermissions8315 and " //$NON-NLS-1$
            + "usedMobileApplicationFunctionalities. Localized text maps accept replace or clear.\n\n"); //$NON-NLS-1$
        sb.append("### mainAddressingAttribute\n\n"); //$NON-NLS-1$
        sb.append("set_task_addressing: which of the Task's addressing attributes is its main one (основной реквизит адресации) - the bare name, or the full child FQN Task.<Task>.AddressingAttribute.<Name>. The attribute must be on the Task afterwards: list it in addressingAttributes to have it created in the same call, or add it first with add_addressing_attribute. set_object_reference can set the same property on its own when the attribute already exists.\n\n"); //$NON-NLS-1$
        sb.append("### isFolder\n\n"); //$NON-NLS-1$
        sb.append("add_predefined_item: create the item as a group/folder (Catalog / " //$NON-NLS-1$
            + "ChartOfCharacteristicTypes only). Default false. Optional.\n\n"); //$NON-NLS-1$
        sb.append("### indexing\n\n"); //$NON-NLS-1$
        sb.append("addObjectAttribute / addTabularSectionAttribute / addRegisterField: index " //$NON-NLS-1$
            + "mode. DontIndex | Index | IndexWithAdditionalOrder. Optional.\n\n"); //$NON-NLS-1$
        sb.append("### objectFqn\n\n"); //$NON-NLS-1$
        sb.append("objectFqn addresses the object to delete or rename. A top-level object is " //$NON-NLS-1$
            + "Type.Name (Catalog.Products); a child is Type.Name.ChildType.ChildName - the owner, " //$NON-NLS-1$
            + "the child type and the child name (Document.Order.Form.OrderForm, " //$NON-NLS-1$
            + "Catalog.Nomenclature.Template.PrintForm, Document.Order.Command.DoSomething, " //$NON-NLS-1$
            + "Document.SalesOrder.Attribute.Amount). rename_metadata_object accepts Attribute, " //$NON-NLS-1$
            + "TabularSection, Dimension, Resource, Form, Template and Command, in English or Russian " //$NON-NLS-1$
            + "spellings; delete_metadata_object accepts its documented child types, including the " //$NON-NLS-1$
            + "nested Form, Template and Command. A child address never renames or deletes the owner: " //$NON-NLS-1$
            + "an address that stops after the child type, or carries an extra trailing segment, is " //$NON-NLS-1$
            + "refused before anything is changed. For adopt_* it is an alias of targetFqn.\n\n"); //$NON-NLS-1$
        sb.append("### operations\n\n"); //$NON-NLS-1$
        sb.append("batch=true payload: a JSON array of operation objects, each {\"operation\":<name>, ...that op's params}. Per-item params override the inherited projectName / ownerFqn / formFqn / dryRun. Numbers may be JSON numbers or strings. Example - a whole Catalog in one call with outer ownerFqn=Catalog.X: [{\"operation\":\"create_object\",\"objectType\":\"Catalog\",\"name\":\"X\"},{\"operation\":\"add_object_attribute\",\"name\":\"Сумма\",\"type\":\"Number\",\"precision\":15,\"fractionDigits\":2,\"fillChecking\":\"ShowError\"},{\"operation\":\"add_tabular_section\",\"name\":\"Строки\"},{\"operation\":\"add_tabular_section_attribute\",\"tabularSectionName\":\"Строки\",\"name\":\"Товар\",\"type\":\"CatalogRef.Номенклатура\"},{\"operation\":\"create_form\",\"purpose\":\"ListForm\",\"formName\":\"ФормаСписка\"}].\n\n"); //$NON-NLS-1$
        sb.append("### order\n\n"); //$NON-NLS-1$
        sb.append("add_predefined_item (ChartOfAccounts): account display order. set_command_placement: 0-based target position within the group (applied to both the CommandsPlacement fragment and, only when given, the separate CommandsOrder overlay); omit to just append/leave the command's position untouched and skip CommandsOrder entirely. Optional.\n\n"); //$NON-NLS-1$
        sb.append("### overwriteModel\n\n"); //$NON-NLS-1$
        sb.append("repair_report_schema: replace a schema the model holds when it differs " //$NON-NLS-1$
            + "from the .dcs; the model's schema is written to a backup beside the file " //$NON-NLS-1$
            + "first. Default false: a differing schema is reported and left alone.\n\n"); //$NON-NLS-1$
        sb.append("### ownerFqn\n\n"); //$NON-NLS-1$
        sb.append("FQN of the owning metadata object for object/attribute/TC operations. For set_object_property / set_object_type / set_object_reference it may address a child element (Type.Name.Kind.Child, e.g. Task.X.AddressingAttribute.Y) to target that child rather than the top-level object. set_command_placement: Configuration (main section) or Subsystem.<name>.\n\n"); //$NON-NLS-1$
        sb.append("### parentPath\n\n"); //$NON-NLS-1$
        sb.append("add_settings_group: the group to nest the new one inside, as " //$NON-NLS-1$
            + "dot-separated group names. Omitted means the root of the structure; an " //$NON-NLS-1$
            + "unnamed group is addressed by its position at its level, as [0].\n\n"); //$NON-NLS-1$
        sb.append("### variantName\n\n"); //$NON-NLS-1$
        sb.append("DCS settings writes through this facade use the same variant selection as " //$NON-NLS-1$
            + "dcs_workshop. A write changes only the selected variant. For " //$NON-NLS-1$
            + "remove_conditional_appearance, target can also name an existing variant. " //$NON-NLS-1$
            + "You can omit the choice when the schema has one variant. A write to an empty " //$NON-NLS-1$
            + "schema can create its first variant. With two or more variants, a write that " //$NON-NLS-1$
            + "selects none changes nothing and lists the names under settingsVariantRequired. " //$NON-NLS-1$
            + "Use add_settings_variant with name and optional presentation to create another.\n\n"); //$NON-NLS-1$
        sb.append("### parentName\n\n"); //$NON-NLS-1$
        sb.append("Parent container name for add_field / add_group / add_button / add_table " //$NON-NLS-1$
            + "/ add_decoration (default: form root). A button targeted at a table is " //$NON-NLS-1$
            + "auto-placed in the table's command bar.\n\n"); //$NON-NLS-1$
        sb.append("### parentFqn\n\n"); //$NON-NLS-1$
        sb.append("add_metadata_attribute: the object the attribute is added to, for example " //$NON-NLS-1$
            + "'Catalog.Products' or 'Document.SalesOrder'. Type names may be given in " //$NON-NLS-1$
            + "Russian. A register field, which carries a kind and a type, is added by " //$NON-NLS-1$
            + "add_register_field instead.\n\n"); //$NON-NLS-1$
        sb.append("### points\n\n"); //$NON-NLS-1$
        sb.append("create_route_map: JSON array of route points, laid out top to bottom. Each object: {\"type\":Start|Action|Condition|Completion|NestedBusinessProcess, \"name\":<unique>, \"title\"?, \"taskDescription\"? (Action/Nested), \"subprocess\"? (Nested = a BusinessProcess FQN), \"location\"?, \"handlers\"?}. Action points auto-carry the linked Task's addressing attributes. Point names are compared without regard to case, so 'Старт' and 'старт' are one point and the second is refused as a duplicate. Points are laid out top to bottom in array order - declare a shared target (e.g. a common Completion) after its sources for cleaner connectors. Needs exactly one Start and at least one Completion.\n\n"); //$NON-NLS-1$
        sb.append("get_route_map answers the same map back: pointCount, transitionCount, points[] (type, name, title, taskDescription, subprocess, location {top,left,bottom,right}, addressingAttributes[] of child FQNs, events[] of {event,handler}) and transitions[] (from, to, title, and branch true|false on a transition out of a Condition). create_route_map takes events[] as it takes handlers, so the answer goes back in as it came. A property the scheme does not carry is left out of a point rather than answered as null, and an event with no handler is not listed - the writer emits every event of a point kind and only the handled ones carry a procedure name.\n\n"); //$NON-NLS-1$
        sb.append("create_route_map answers with written, replaced (true when a Flowchart.scheme was already there and this call replaced it), pointCount, transitionCount, points[] carrying every point's coordinates as written and locationFromCaller, handlers[] of {point,event,handler} for each handler that went into the scheme, and stubsWritten / stubsAlreadyPresent for the handler procedures of the object module. A write that replaced a map is a different thing from a first write, and a caller that may not have meant to replace one has to be told which happened.\n\n"); //$NON-NLS-1$
        sb.append("### location\n\n"); //$NON-NLS-1$
        sb.append("create_route_map, per point: where the point sits on the map, as {\"top\":<px>,\"left\":<px>,\"bottom\":<px>,\"right\":<px>} or {\"x\":<centre>,\"y\":<centre>,\"width\"?,\"height\"?}, the width and height defaulting to the point kind's own box. Give one of the two forms, not both, and give all four corners of the first - an incomplete set is refused rather than completed by guesswork. Omit the argument entirely and the point is laid out by the default order. What was used comes back in the answer's points[] as top / left / bottom / right, with locationFromCaller=true when the coordinates were the caller's rather than the layout's. get_route_map reads the same four figures back out of the scheme, under the point's location.\n\n"); //$NON-NLS-1$
        sb.append("### handlers\n\n"); //$NON-NLS-1$
        sb.append("create_route_map, per point: the handler of the point's events, as an object of event name to handler name {\"before\":\"ОбработкаПеред\"} or as an array of {\"event\":<event>,\"handler\":<handler>}. The event name is the one the point kind declares (Start / Action / Condition / Completion / NestedBusinessProcess each have their own set); an event the kind does not declare is refused with the list it does have, and an empty handler name is refused. A point whose event is given no handler keeps the event with no handler, which is what the editor shows as an unbound event. The names are written into the scheme and come back in the answer's handlers[]. A handler the BusinessProcess object module does not declare yet gets a procedure there with the parameters of its event and an empty body, named in stubsWritten; one already declared is left alone and named in stubsAlreadyPresent; dryRun names the procedures it would write in stubsToWrite. get_route_map reads the handlers back as each point's events[].\n\n"); //$NON-NLS-1$
        sb.append("### properties\n\n"); //$NON-NLS-1$
        sb.append("create_object: a JSON object of property name to value, applied to the " //$NON-NLS-1$
            + "new object in the creating transaction - e.g. " //$NON-NLS-1$
            + "{\"methodName\":\"CommonModule.A.B\",\"use\":false} on a ScheduledJob. A " //$NON-NLS-1$
            + "property the object's type does not have is refused and NOTHING is " //$NON-NLS-1$
            + "created. A property given both here and as its own argument must carry " //$NON-NLS-1$
            + "the same value. Catalog inputByString defaults to Code,Description; Document to Number. " //$NON-NLS-1$
            + "properties.inputByString replaces these fields with a comma-separated list; " //$NON-NLS-1$
            + "every field must resolve. Reference properties are applied after attachment, before commit.\n\n"); //$NON-NLS-1$
        sb.append("### property\n\n"); //$NON-NLS-1$
        sb.append("Reference property name. For add_object_reference / remove_object_reference it is a LIST-valued reference (registerRecords on a Document = its movements, owners on a Catalog, basedOn, baseCalculationTypes on a ChartOfCalculationTypes; also registeredDocuments on a DocumentJournal, and documents / registerRecords on a Sequence - each takes a top-level object FQN in valueFqn). For set_object_reference / clear_object_reference it is a SCALAR reference (e.g. extDimensionTypes on a ChartOfAccounts = a ChartOfCharacteristicTypes; addressing / currentPerformer on a Task; mainAddressingAttribute on a Task = a child AddressingAttribute).\n\n"); //$NON-NLS-1$
        sb.append("### propertyName\n\n"); //$NON-NLS-1$
        sb.append("Property name for set_object_property (scalar values, localized text maps or lists). Localized maps include objectPresentation, extendedObjectPresentation, listPresentation, extendedListPresentation, recordPresentation, extendedRecordPresentation and explanation where the metadata type declares them. Special: propertyName=fillValue builds a type-aware default value from the attribute's own single type: Boolean (true/false), Number, String (refused when longer than the attribute's declared length), Date as YYYY-MM-DD for the Date qualifier / YYYY-MM-DDTHH:MM:SS for DateTime / HH:MM:SS for Time, an enum value by its name (or Enum.X.EnumValue.Y) for an EnumRef type, a predefined item by its name for a reference type that has them, the literal EmptyRef (or ПустаяСсылка) for the type's empty reference, the literal StandardBeginningDate (or НачалоДаты) for the beginning of date; empty or 'Undefined' clears it. A composite type is refused. Special: propertyName=inputByString (on the object, not an attribute) sets the input-by-string fields - propertyValue is a comma-separated list of attribute names (e.g. Code,Description). propertyName=choiceParameters / choiceParameterLinks (on an attribute) take a JSON array: [{\"name\":\"Отбор.ЭтоГруппа\",\"value\":\"false\"}] / [{\"name\":\"Отбор.Владелец\",\"field\":\"Owner\"}]. Child FQNs supported (e.g. Catalog.X.Attribute.Y). Special: an ordinary list-shaped property takes listMode - replace (default), add, remove, clear - and a JSON propertyValue. On the configuration root (ownerFqn=Configuration) those are usePurposes and requiredMobileApplicationPermissions (arrays of literals), requiredMobileApplicationPermissions8315 (array of {permission,use,description}) and usedMobileApplicationFunctionalities (an object naming its inner lists functionality and permissionMessage). A description is a string or an object of language to text. Every element is checked before anything is written, and dryRun answers with wouldWrite in the property's own shape.\n\n"); //$NON-NLS-1$
        sb.append("### propertyValue\n\n"); //$NON-NLS-1$
        sb.append("Property value for set_object_property, encoded as a string. " //$NON-NLS-1$
            + "For a localized presentation or explanation map, plain text writes the default language " //$NON-NLS-1$
            + "and preserves the other languages; a JSON object of language codes replaces the " //$NON-NLS-1$
            + "whole map. Omitted or blank clears it. Empty objects, arrays, blank language keys, " //$NON-NLS-1$
            + "object parsing failures and non-string/non-null values are refused before " //$NON-NLS-1$
            + "any write. JSON null entries become empty strings. listMode accepts replace " //$NON-NLS-1$
            + "(default) or clear; dryRun returns the resulting map in wouldWrite without " //$NON-NLS-1$
            + "changing the model. For an ordinary list-shaped property it is JSON: an array " //$NON-NLS-1$
            + "of literals, an array of objects, or an object naming inner lists.\n\n"); //$NON-NLS-1$
        sb.append("### purpose\n\n"); //$NON-NLS-1$
        sb.append("create_form: form purpose driving the EDT form generator (renderable form with main attribute + default layout). Values: ItemForm/ObjectForm (OBJECT), ListForm (LIST), ChoiceForm (CHOICE), FolderForm (FOLDER), FolderChoiceForm (FOLDER_CHOICE), RecordSetForm (RECORD_SET), RecordForm (RECORD), Generic (GENERIC); RU synonyms accepted. When omitted the purpose is derived from the owner type and the form name (object-owning types -> OBJECT, registers -> RECORD_SET, a 'Список'/'List' name -> LIST, a 'Выбор'/'Choice' name -> CHOICE, DataProcessor/Report and ExternalDataProcessor/ExternalReport -> OBJECT (main form, Объект attr; pass purpose=Generic for a custom empty form), CommonForm -> GENERIC). Optional. Ignored for ORDINARY forms. A managed form without layout=empty is refused when the generator does not deliver (retry with layout=empty).\n\n"); //$NON-NLS-1$
        sb.append("### reuseSessions\n\n"); //$NON-NLS-1$
        sb.append("create_http_service: reuse HTTP sessions across requests. Maps to the " //$NON-NLS-1$
            + "platform SessionReuseMode enum - true -> Use, false -> DontUse; omitted " //$NON-NLS-1$
            + "leaves the platform default (AutoUse is not exposed by this boolean).\n\n"); //$NON-NLS-1$
        sb.append("### returningValueType\n\n"); //$NON-NLS-1$
        sb.append("add_web_service_operation: the XDTO return value type of the operation, as '{nsUri}localName' or as a bare local name combined with returningValueTypeNs. Given no type, the operation is written returning the XSD string type ({http://www.w3.org/2001/XMLSchema}string), and the answer says so under returningValueType (nsUri, localName, applied). The platform refuses to load a configuration whose WebService operation carries an empty return value type. create_web_service writes that same XSD string type on the operation it starts the service with. add_operation_parameter is not affected by the default: a parameter's valueType keeps its own meaning.\n\n"); //$NON-NLS-1$
        sb.append("### returningValueTypeNs\n\n"); //$NON-NLS-1$
        sb.append("add_web_service_operation: namespace URI for returningValueType when " //$NON-NLS-1$
            + "given as a bare local name. Default 'http://www.w3.org/2001/XMLSchema'. " //$NON-NLS-1$
            + "Optional.\n\n"); //$NON-NLS-1$
        sb.append("### rightName\n\n"); //$NON-NLS-1$
        sb.append("set_role_right / set_role_restriction: the access right on targetFqn (Read / Insert / Update / Delete / View / Edit / ...; Russian Чтение / Добавление / Изменение / Удаление / Просмотр / Редактирование accepted - normalized to the platform right name).\n\n"); //$NON-NLS-1$
        sb.append("### role\n\n"); //$NON-NLS-1$
        sb.append("Optional Role FQN (e.g. Role.FullAccess) for set_subsystem_visibility / set_main_section_command_visibility / set_subsystem_command_visibility: sets ONE role's per-role visibility (AdjustableBoolean.getFor()) instead of the common value. Omit to set the common (role-independent) value.\n\n"); //$NON-NLS-1$
        sb.append("### standardCommand\n\n"); //$NON-NLS-1$
        sb.append("Bind an add_button to a platform stock command (PostAndClose / Write / " //$NON-NLS-1$
            + "Refresh / ...). Rejected on DataProcessor / ExternalReport forms.\n\n"); //$NON-NLS-1$
        sb.append("### server\n\n"); //$NON-NLS-1$
        sb.append("create_object CommonModule: the Server context. Defaults to true when no " //$NON-NLS-1$
            + "context is given - the common-module-type check requires one.\n\n"); //$NON-NLS-1$
        sb.append("### scanLeftovers\n\n"); //$NON-NLS-1$
        sb.append("rename_metadata_object: once the rename is confirmed, comb BSL modules " //$NON-NLS-1$
            + "for whole-word plain-text traces of the FORMER name (string literals / " //$NON-NLS-1$
            + "query text / comments) that the semantic refactoring leaves untouched. " //$NON-NLS-1$
            + "Default true; listed as items to review by hand.\n\n"); //$NON-NLS-1$
        sb.append("### runKey\n\n"); //$NON-NLS-1$
        sb.append("Handle to a run already going, from a previous answer that came back " //$NON-NLS-1$
            + "status=Pending. Re-call with it to collect that run's result; the work is " //$NON-NLS-1$
            + "not restarted and nothing is applied twice. Without it a call is a fresh " //$NON-NLS-1$
            + "request.\n\n"); //$NON-NLS-1$
        sb.append("### stopOnError\n\n"); //$NON-NLS-1$
        sb.append("batch only. When true, stop at the first failing operation instead of running the rest; the operations that did not run are listed in batchResults with skipped=true. Already-committed ops are NOT rolled back. Default false (run every op, recording each failure).\n\n"); //$NON-NLS-1$
        sb.append("### subsystem\n\n"); //$NON-NLS-1$
        sb.append("set_subsystem_visibility: the top-level Subsystem FQN/name whose section visibility to set. set_subsystem_command_visibility: the owner Subsystem FQN/name whose command interface to modify. Top-level (Subsystem.X or X), nested (Subsystem.A.Subsystem.B), or bare dotted (A.B) are all accepted; the subsystem must already have a command interface for a hide.\n\n"); //$NON-NLS-1$
        sb.append("### subsystems\n\n"); //$NON-NLS-1$
        sb.append("set_subsystems_order: comma-separated top-level Subsystem FQNs/names in the desired leading order (e.g. Subsystem.Sales,Subsystem.Purchases). Participating subsystems (includeInCommandInterface=true) not listed are appended in configuration order so the written order is complete.\n\n"); //$NON-NLS-1$
        sb.append("### synonym\n\n"); //$NON-NLS-1$
        sb.append("Synonym for a newly created metadata element: create_object, add_object_attribute, add_tabular_section, add_tabular_section_attribute, create_object_command, add_register_field, add_addressing_attribute, add_accounting_flag, add_ext_dimension_accounting_flag, add_recalculation, add_recalculation_dimension, add_enum_value, add_url_template, add_url_template_method, create_web_service, add_web_service_operation, add_operation_parameter, create_http_service, create_form (the managed form), add_template, create_report_schema. When omitted it is generated from the name like the EDT wizard (СуммаДокумента -> 'Сумма документа', АдресЭП -> 'Адрес ЭП', ФормаСписка -> 'Форма списка'). Configuration.namePrefix is removed from the start of the name only when text remains after it (Расш_ФормаСписка -> 'Форма списка'); a prefix of another configuration, an empty one or none leaves the name whole. The object's name is never changed. Explicit synonym is applied only to the element the operation names; nested elements created by create_web_service/create_http_service get their own generated synonym from their names and report operationSynonymSource/urlTemplateSynonymSource/methodSynonymSource; set an explicit one afterwards with set_object_property propertyName=synonym. Answers that report a synonym also report synonymSource: explicit when the caller gave one, generated when formed from the name. MULTI-LANGUAGE: pass a JSON object keyed by language code to set several languages at once - {\"ru\":\"Контрагент\",\"en\":\"Counterparty\"}. The object REPLACES the whole synonym map (one entry per code). A plain string sets the default language only.\n\n"); //$NON-NLS-1$
        sb.append("### targetFqn\n\n"); //$NON-NLS-1$
        sb.append("Full child-FQN for adopt_* operations (alias of objectFqn). Examples: Catalog.Users, Catalog.Users.Form.UserForm, Document.Order.Attribute.Total. When omitted, adopt_child / adopt_form_item compose the FQN from ownerFqn + childKind + name. Also: set_role_right / set_role_restriction - the metadata object the right / RLS condition is set on (e.g. Catalog.Goods).\n\n"); //$NON-NLS-1$
        sb.append("### transitions\n\n"); //$NON-NLS-1$
        sb.append("create_route_map: JSON array of transitions. Each object: " //$NON-NLS-1$
            + "{\"from\":<point name>, \"to\":<point name>, \"branch\"? = true|false " //$NON-NLS-1$
            + "(REQUIRED when 'from' is a Condition; yes/no, да/нет accepted), " //$NON-NLS-1$
            + "\"title\"?}.\n\n"); //$NON-NLS-1$
        sb.append("### toolTip\n\n"); //$NON-NLS-1$
        sb.append("addObjectAttribute / addTabularSectionAttribute / addRegisterField: " //$NON-NLS-1$
            + "tooltip text (localized, stored under 'ru'). Optional.\n\n"); //$NON-NLS-1$
        sb.append("### timeoutSeconds\n\n"); //$NON-NLS-1$
        sb.append("How long to wait before answering status=Pending with a runKey instead of " //$NON-NLS-1$
            + "the result. 5 to 120, default 25. The work continues either way - this " //$NON-NLS-1$
            + "bounds the wait, not the operation.\n\n"); //$NON-NLS-1$
        sb.append("### templateName\n\n"); //$NON-NLS-1$
        sb.append("Template name. For addTemplate: the metadata Template name (falls back to " //$NON-NLS-1$
            + "`name` when omitted). For set_restriction_template / " //$NON-NLS-1$
            + "remove_restriction_template: the RLS restriction-template name (required, " //$NON-NLS-1$
            + "no fallback; matched case-insensitively).\n\n"); //$NON-NLS-1$
        sb.append("### type\n\n"); //$NON-NLS-1$
        sb.append("Type for addObjectAttribute / addTabularSectionAttribute / setObjectType. Primitives: String / Number / Date / Boolean / UUID. References: CatalogRef.X / DocumentRef.X / EnumRef.X / DefinedType.X. Composite: list the types comma-separated in one string, e.g. 'CatalogRef.A,DocumentRef.B' - this works when creating the attribute, so there is no need to create it single-typed and widen it afterwards. TypeDescription qualifiers (length / precision / fractionDigits / nonNegative / dateFractions / allowedLength) are wired as separate parameters. Defaults: Number precision=10 / fractionDigits=0, Date dateFractions=Date, String length=0 (unlimited).\n\n"); //$NON-NLS-1$
        sb.append("### urlTemplate\n\n"); //$NON-NLS-1$
        sb.append("create_http_service / add_url_template: URL pattern with leading slash " //$NON-NLS-1$
            + "(e.g. '/clients/{id}'). Default = '/<urlTemplateName>'. Bare '/' is " //$NON-NLS-1$
            + "rejected by platform validator.\n\n"); //$NON-NLS-1$
        sb.append("### valueFqn\n\n"); //$NON-NLS-1$
        sb.append("FQN of the referenced object. For add_object_reference / remove_object_reference a top-level object (e.g. AccumulationRegister.Sales for registerRecords). For set_object_reference the single target: a top-level object OR a child object (Type.Name.Kind.Child, e.g. Task.X.AddressingAttribute.Y for mainAddressingAttribute); omit for clear_object_reference. Also the content target for add/remove_exchange_plan_content (ownerFqn=ExchangePlan.X), add/remove_common_attribute_content (ownerFqn=CommonAttribute.X), add/remove_functional_option_content (ownerFqn=FunctionalOption.X for the controlled object/attribute e.g. Document.X.Attribute.Y, or ownerFqn=FunctionalOptionsParameter.X for a use-list object e.g. Catalog.Y), and add/remove_subsystem_content (ownerFqn=Subsystem.X; the 'name'/'targetFqn' params are aliases for this value).\n\n"); //$NON-NLS-1$
        sb.append("### valueTypeNs\n\n"); //$NON-NLS-1$
        sb.append("add_operation_parameter: namespace URI for valueType when given as a bare " //$NON-NLS-1$
            + "local name. Default 'http://www.w3.org/2001/XMLSchema'. Optional.\n\n"); //$NON-NLS-1$
        sb.append("### visible\n\n"); //$NON-NLS-1$
        sb.append("set_subsystem_visibility / set_main_section_command_visibility / set_subsystem_command_visibility: true shows, false hides. Sets the common (role-independent) value; true reverts a plain hide-override back to the default. Per-role visibility exceptions are preserved. When `role` is given, sets that one role's per-role value instead of the common one.\n\n"); //$NON-NLS-1$
        sb.append("### httpMethod\n\n"); //$NON-NLS-1$
        sb.append("create_http_service / add_url_template_method: GET, POST, PUT, DELETE, MERGE, PATCH, HEAD, OPTIONS, TRACE, CONNECT, PROPFIND, PROPPATCH, MKCOL, COPY, MOVE, LOCK, UNLOCK or Any. Default GET.\n\n"); //$NON-NLS-1$
        sb.append("### commandParameterType\n\n"); //$NON-NLS-1$
        sb.append("Example: CatalogRef.X.\n\n"); //$NON-NLS-1$
        sb.append("create_object_command: written as a type description; a name that resolves to nothing fails the call instead of landing silently as nothing.\n\n"); //$NON-NLS-1$
        sb.append("### conditionType\n\n"); //$NON-NLS-1$
        sb.append("add_conditional_appearance / add_appearance: the comparison of the filter - Equal by default. A partial condition is refused: conditionValue without field and field without conditionValue land nowhere.\n\n"); //$NON-NLS-1$
        sb.append("### appearance\n\n"); //$NON-NLS-1$
        sb.append("add_conditional_appearance / add_appearance / set_data_set_field_appearance: TextColor, BackColor, BorderColor, Font, Format or their Russian equivalents.\n\n"); //$NON-NLS-1$
        sb.append("### source\n\n"); //$NON-NLS-1$
        sb.append("set_event_subscription: comma-separated source value-type FQNs, e.g. 'DocumentObject.X,InformationRegisterRecordSet.Y,ConstantValueManager.Z,DefinedType.W'. Replaces the subscription source.\n\n"); //$NON-NLS-1$
        sb.append("### valueType\n\n"); //$NON-NLS-1$
        sb.append("add_operation_parameter: XDTO parameter value type as a QName - '{nsUri}localName' or a bare local name with valueTypeNs (default XSD namespace).\n\n"); //$NON-NLS-1$
        sb.append("### registerDimension\n\n"); //$NON-NLS-1$
        sb.append("add_recalculation_dimension: name of an existing CalculationRegister dimension; add it first via add_register_field kind=Dimension.\n\n"); //$NON-NLS-1$
        sb.append("### itemPath\n\n"); //$NON-NLS-1$
        sb.append("set_excluded_commands: the form (empty or Form), FormCommandPanelGlobalCommands, or a form item as Item.<name> or <name>.\n\n"); //$NON-NLS-1$
        sb.append("### reportAffectedSettings\n\n"); //$NON-NLS-1$
        sb.append("remove_data_set, remove_data_set_field, remove_schema_parameter, remove_calculated_field and remove_total_field (the dcs_workshop names are remove_dataset, remove_dataset_field, remove_parameter, remove_calculated_field and remove_total_field). Default true: the answer lists the settings variants that still reference the removed element and leaves them unchanged. false omits the list.\n\n"); //$NON-NLS-1$
        sb.append("### commandName\n\n"); //$NON-NLS-1$
        sb.append("add_button reuses an EXISTING command instead of creating <name>Command.\n\n"); //$NON-NLS-1$
        sb.append("### objectType\n\nEnglish-singular metadata type for createObject, e.g. Catalog, Document.\n\n"); //$NON-NLS-1$
        sb.append("### field\n\nadd/remove_form_appearance_rule: data path the condition reads, e.g. Объект.Флаг.\n\n"); //$NON-NLS-1$
        sb.append("### mainTable\n\nadd_dynamic_list_table: the dynamic list's main table FQN, e.g. Catalog.Users.\n\n"); //$NON-NLS-1$
        sb.append("### dataPath\n\nData path binding for add_field / add_table, e.g. Object.Name.\n\n"); //$NON-NLS-1$
        return sb.toString();
    }

    private static void reg(Map<String, OpEntry> m, String name, String group, String help, OpHandler handler)
    {
        // Fail-fast on a duplicate key so the single-source-of-truth guarantee is
        // self-enforcing: a future copy-paste of an existing op name throws at
        // class-load instead of silently overwriting the earlier registration.
        if (m.containsKey(name))
        {
            throw new IllegalStateException("duplicate operation registration: " + name); //$NON-NLS-1$
        }
        m.put(name, new OpEntry(group, help, handler));
    }

    /**
     * Wraps {@link MetadataObjectRenamer}'s raw response into the JSON envelope edit_metadata itself
     * always returns.
     * <p>
     * {@code rename_metadata_object} is {@code ResponseType.MARKDOWN} - a plain {@code "Error: ..."}
     * string on a validation failure, a YamlFrontMatter-prefixed markdown report otherwise - while
     * edit_metadata's own {@link #getResponseType()} is JSON. Passing the markdown straight through
     * would hand the protocol handler a string it cannot parse as JSON: the same bug class
     * {@code FormItemsOps.convertEditFormMarkdownToJson} exists to avoid for the edit_form delegation,
     * kept here as its own small conversion because {@code delete_metadata_object} and
     * {@code add_metadata_attribute} are already {@code ResponseType.JSON} and need none.
     * </p>
     *
     * @param markdown the raw response from {@link MetadataObjectRenamer#execute}
     * @param op the edit_metadata operation name, echoed back for context
     * @return a JSON string in edit_metadata's own response shape
     */
    private static String convertRenamerMarkdownToJson(String markdown, String op)
    {
        if (markdown == null)
        {
            return ToolResult.error(op + " failed: empty response from the delegated standalone") //$NON-NLS-1$
                .put("operation", op) //$NON-NLS-1$
                .toJson();
        }
        if (markdown.startsWith("Error")) //$NON-NLS-1$
        {
            ToolResult error = ToolResult.error(markdown)
                .put("operation", op); //$NON-NLS-1$
            // A rename refusal that carries the supportLock text line gets the same structured
            // field the form and module write answers already hold.
            Map<String, Object> supportLock = ModelEditabilityGuard.parseSupportLockLine(markdown);
            if (supportLock != null)
            {
                error.put(ErrorTags.SUPPORT_LOCK.wire(), supportLock);
            }
            return error.toJson();
        }
        return ToolResult.success()
            .put("operation", op) //$NON-NLS-1$
            .put("message", markdown) //$NON-NLS-1$
            .toJson();
    }

    /**
     * Wraps a {@link ToolGate} disabled-tool rejection into edit_metadata's JSON envelope.
     * <p>
     * The delegated Objects operations are preset-gated: when the standalone they route to is disabled
     * by the active preset, {@link ToolGate#gateOrNull} hands back plain rejection text. edit_metadata is
     * {@code ResponseType.JSON}, so returning that text unwrapped would crash the protocol handler's
     * {@code JsonParser.parseString} exactly as an unwrapped markdown response would - the reason
     * {@link #convertRenamerMarkdownToJson} exists. Wrapping it here keeps the disabled path a parseable
     * JSON document that still carries the router's own wording.
     * </p>
     *
     * @param op the edit_metadata operation name, echoed back for context
     * @param message the gate's rejection text
     * @return a JSON string in edit_metadata's own response shape
     */
    private static String gatedRejectJson(String op, String message)
    {
        return ToolResult.error(message)
            .put("operation", op) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The capability name the write operations of this facade are preset-gated by. Not a tool:
     * nothing registers it and no group lists it - {@code ToolProfile.writersOutsideWriteGroups()}
     * carries it. Code Review keeps the constructors group on so a review can read what a
     * constructor would produce; this name is how its promise still holds for the writes.
     */
    static final String WRITE_DOOR = "edit_metadata_writes"; //$NON-NLS-1$

    /**
     * The operations of this facade that read and write nothing, so a write-blocking preset lets
     * them run. {@code help} is answered before the registry is consulted; it is listed here so a
     * future routing of it through the same gate stays a read.
     */
    private static final Set<String> READ_OPERATIONS = Set.of(
        "help", //$NON-NLS-1$
        "get_template_content", //$NON-NLS-1$
        "get_route_map", //$NON-NLS-1$
        "list_pictures", //$NON-NLS-1$
        "list_form_appearance_rules"); //$NON-NLS-1$

    /**
     * Whether the call collects the result of an operation started earlier rather than starting
     * one: it names a {@code runKey}.
     *
     * @param params the call arguments
     * @return <code>true</code> when a non-empty {@code runKey} is present
     */
    static boolean isResultPoll(Map<String, String> params)
    {
        String runKey = JsonUtils.extractStringArgument(params, "runKey"); //$NON-NLS-1$
        return runKey != null && !runKey.isEmpty();
    }

    /**
     * The operations whose existing preset gate applies even to a call carrying {@code dryRun}.
     * {@code sync_export} has no preview. {@code remove_object}, {@code delete_metadata_object} and
     * {@code rename_metadata_object} do honor a dry run as a preview without writing - rename also
     * previews when {@code confirm} is omitted - but they deliberately remain here so a
     * write-blocking preset keeps refusing them (previews included), as it refused the operation
     * before. The set decides the gate, not whether the operation itself has a preview.
     */
    static final Set<String> WRITES_WITHOUT_PREVIEW = Set.of(
        "sync_export", //$NON-NLS-1$
        "remove_object", //$NON-NLS-1$
        "delete_metadata_object", //$NON-NLS-1$
        "rename_metadata_object"); //$NON-NLS-1$

    /**
     * Says whether the active preset blocks this operation as a write, before anything runs.
     * <p>
     * A preview ({@code dryRun}) persists nothing, and the four reading operations change nothing at
     * all, so ordinarily neither reaches the preset question. An operation in
     * {@link #WRITES_WITHOUT_PREVIEW} keeps its stricter existing gate even with {@code dryRun};
     * everything else this facade does writes the project, and a preset that promises no writes
     * refuses it by the capability name above - the same decision for the single-operation path and
     * for every entry of a batch.
     * </p>
     *
     * @param op the normalized operation name, never {@code null}
     * @param dryRun whether this call (or batch entry, after inheritance) previews only
     * @return the gate's rejection text, or {@code null} when the operation may run
     */
    static String presetWriteGate(String op, boolean dryRun)
    {
        if (READ_OPERATIONS.contains(op) || dryRun && !WRITES_WITHOUT_PREVIEW.contains(op))
        {
            return null;
        }
        return ToolGate.gateWriteDoor(WRITE_DOOR);
    }

    /** Editorial one-line note per help group (the op list itself is generated). */
    @SuppressWarnings("nls")
    private static String groupNote(String group)
    {
        switch (group)
        {
            case "Objects":
                return "core object + attribute + tabular-section + reference ops";
            case "Specialized":
                return "registers, roles/RLS, subscriptions, content collections, functional options";
            case "Command interface":
                return "configuration + subsystem command interface (read via get_command_interface)";
            case "Services HTTP/SOAP":
                return "HTTP and SOAP web services";
            case "Forms":
                return "managed form structure, attributes, commands, events (replaces edit_form)";
            case "Templates":
                return "template create + content I/O + MXL cell ops";
            case "BusinessProcess route map":
                return "create / read / remove, and the addressing of the linked Task";
            case "Extensions":
                return "adopt (borrow) base-configuration objects into an extension";
            case "DCS":
                return "DataCompositionSchema build + settings (replaces dcs_workshop)";
            case "Common":
                return "universal item routing";
            default:
                return "";
        }
    }

    /** Generates the grouped operation catalog for `help` from the registry. */
    @SuppressWarnings("nls")
    private String buildOperationCatalogHelp()
    {
        StringBuilder sb = new StringBuilder();
        for (String group : OP_GROUP_ORDER)
        {
            java.util.List<Map.Entry<String, OpEntry>> inGroup = new java.util.ArrayList<>();
            for (Map.Entry<String, OpEntry> e : registry.entrySet())
            {
                if (e.getValue().group.equals(group))
                {
                    inGroup.add(e);
                }
            }
            if (inGroup.isEmpty())
            {
                continue;
            }
            sb.append("\n## ").append(group).append(" (").append(inGroup.size()).append(")");
            String note = groupNote(group);
            if (!note.isEmpty())
            {
                sb.append(" - ").append(note);
            }
            sb.append("\n\n");
            for (Map.Entry<String, OpEntry> e : inGroup)
            {
                sb.append("- ").append(MarkdownContainment.data(e.getKey()));
                if (!e.getValue().help.isEmpty())
                {
                    sb.append(" (").append(MarkdownContainment.data(e.getValue().help)).append(")");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

}
