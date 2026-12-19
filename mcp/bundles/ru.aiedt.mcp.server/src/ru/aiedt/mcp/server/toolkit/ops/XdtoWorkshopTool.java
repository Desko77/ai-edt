/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.ValueType;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.BmXdtoHelper;
import ru.aiedt.mcp.server.support.FacadeHelpSearch;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.support.ParameterHelp;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ToolGate;

/**
 * XDTO package content constructor. Authors the {@code Package.xdto} schema
 * beside an {@code XDTOPackage} metadata object (create the XDTOPackage first
 * with {@code edit_metadata create_object objectType=XDTOPackage}). Content ops
 * write {@code Package.xdto} only when that object already exists; a missing
 * object is refused and no file is created.
 *
 * <p>Operations: add_object_type, add_value_type, add_property,
 * remove_object_type, remove_value_type, remove_property, set_namespace, read.
 * The model is mutated and the file is written via {@link BmXdtoHelper} (the
 * file is the persistence; EDT re-imports it on the next workspace refresh).
 */
public class XdtoWorkshopTool implements IMcpTool
{
    public static final String NAME = "xdto_workshop"; //$NON-NLS-1$

    /**
     * The capability name the write operations of this facade are preset-gated by. Not a tool:
     * nothing registers it and no group lists it - {@code ToolProfile.writersOutsideWriteGroups()}
     * carries it, and a preset that blocks writing disables it, which the gate in {@code execute}
     * asks about before the first action of a writing call.
     */
    static final String WRITE_DOOR = "xdto_workshop_writes"; //$NON-NLS-1$

    private static final Map<String, String> OPS = buildOpsCatalog();

    /** English type prefix an {@code ownerFqn} may carry. */
    private static final String OWNER_PREFIX = "XDTOPackage."; //$NON-NLS-1$

    /** Russian type prefix an {@code ownerFqn} may carry. */
    private static final String OWNER_PREFIX_RU = "\u041f\u0430\u043a\u0435\u0442XDTO."; //$NON-NLS-1$

    /**
     * Whether the project configuration contains the XDTO package a write is about.
     */
    @FunctionalInterface
    interface PackageObjectLookup
    {
        /**
         * Names the package when the configuration does not contain it.
         *
         * @param project the project the write is aimed at
         * @param packageName the package name, already one path segment
         * @return {@code null} when the object is there, otherwise the refusal
         */
        String missing(IProject project, String packageName);
    }

    private static volatile PackageObjectLookup packageObjectLookup = XdtoWorkshopTool::lookupPackageObject;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "XDTO package content constructor. Authors the " //$NON-NLS-1$
            + "Package.xdto schema beside an XDTOPackage. Create the XDTOPackage " //$NON-NLS-1$
            + "first via edit_metadata create_object objectType=XDTOPackage, then " //$NON-NLS-1$
            + "use add_object_type / add_value_type / add_property (+ remove_*, " //$NON-NLS-1$
            + "set_namespace, read). Pass ownerFqn=XDTOPackage.<name> (or " //$NON-NLS-1$
            + "packageName). Property type is a QName: type=<localName> + " //$NON-NLS-1$
            + "typeNamespace (default XSD); upperBound=-1 means unbounded."; //$NON-NLS-1$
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
            .stringProperty("operation", //$NON-NLS-1$
                "add_object_type / add_value_type / add_property / remove_object_type / " //$NON-NLS-1$
                    + "remove_value_type / remove_property / set_namespace / read / help",
                true)
            .stringProperty("topic", "Help topic: an operation name answers with its contract.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("projectName", "Name of the EDT project to work in") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("ownerFqn", //$NON-NLS-1$
                "XDTOPackage.<name> or \u041f\u0430\u043a\u0435\u0442XDTO.<name> (or use packageName)") //$NON-NLS-1$
            .stringProperty("packageName", "XDTOPackage name (alternative to ownerFqn)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("name", //$NON-NLS-1$
                "Name of the object type / value type / property to add or remove") //$NON-NLS-1$
            .stringProperty("objectType", //$NON-NLS-1$
                "add_property/remove_property: owning object type name (omit for a package-level property)") //$NON-NLS-1$
            .stringProperty("type", //$NON-NLS-1$
                "add_property: property type local name (e.g. 'string', 'tFoo')") //$NON-NLS-1$
            .stringProperty("typeNamespace", //$NON-NLS-1$
                "add_property: namespace of type (default XSD)") //$NON-NLS-1$
            .integerProperty("lowerBound", "add_property: min occurrences (0 = optional)") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("upperBound", "add_property: max occurrences (-1 = unbounded)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("form", "add_property: Element (default) / Attribute / Text") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("nillable", "add_property: whether the property accepts xsi:nil") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("variety", "add_value_type: Atomic (default) / List / Union") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("itemType", "add_value_type (List variety): item type local name") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("itemTypeNamespace", "add_value_type: namespace of itemType (default XSD)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("open", "add_object_type: open content model") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("abstract", "add_object_type: abstract type") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("mixed", "add_object_type: mixed content") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("namespace", "set_namespace: target namespace URI of the package") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("elementFormQualified", "set_namespace: elementFormQualified flag") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("attributeFormQualified", "set_namespace: attributeFormQualified flag") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("dryRun", "Preview without writing (default false)") //$NON-NLS-1$ //$NON-NLS-2$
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
            return ToolResult.error("operation is required").toJson(); //$NON-NLS-1$
        }
        if ("help".equalsIgnoreCase(op)) //$NON-NLS-1$
        {
            return handleHelp(params);
        }
        if (!OPS.containsKey(op))
        {
            return ToolResult.error("Unknown operation: " + op //$NON-NLS-1$
                + ". Available: " + String.join(", ", OPS.keySet()) + ", help").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        // A preset that blocks writing is asked before the runtime is probed or the project is
        // read. The read operation and a dryRun preview (which writes nothing) go through; every
        // other operation mutates the package schema.
        if (!"read".equals(op) //$NON-NLS-1$
            && !JsonUtils.extractBooleanArgument(params, "dryRun", false)) //$NON-NLS-1$
        {
            String gate = ToolGate.gateWriteDoor(WRITE_DOOR);
            if (gate != null)
            {
                return ToolResult.error(gate).put("operation", op).toJson(); //$NON-NLS-1$
            }
        }
        if (!BmXdtoHelper.xdtoApiAvailable())
        {
            return apiNotReachable();
        }
        switch (op)
        {
            case "add_object_type": //$NON-NLS-1$
                return opAddObjectType(params);
            case "add_value_type": //$NON-NLS-1$
                return opAddValueType(params);
            case "add_property": //$NON-NLS-1$
                return opAddProperty(params);
            case "remove_object_type": //$NON-NLS-1$
                return opRemoveObjectType(params);
            case "remove_value_type": //$NON-NLS-1$
                return opRemoveValueType(params);
            case "remove_property": //$NON-NLS-1$
                return opRemoveProperty(params);
            case "set_namespace": //$NON-NLS-1$
                return opSetNamespace(params);
            case "read": //$NON-NLS-1$
                return opRead(params);
            default:
                return ToolResult.error("Unhandled op: " + op + ". Allowed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(", ", OPS.keySet()) + ", help.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private String opAddObjectType(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        Boolean open = boolArg(params, "open"); //$NON-NLS-1$
        Boolean isAbstract = boolArg(params, "abstract"); //$NON-NLS-1$
        Boolean mixed = boolArg(params, "mixed"); //$NON-NLS-1$
        String err = mutateExisting(c,
            pkg -> BmXdtoHelper.addObjectType(pkg, name, open, isAbstract, mixed));
        return result(err, "add_object_type", c, "object type '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opAddValueType(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String variety = JsonUtils.extractStringArgument(params, "variety"); //$NON-NLS-1$
        String itemType = JsonUtils.extractStringArgument(params, "itemType"); //$NON-NLS-1$
        String itemTypeNs = JsonUtils.extractStringArgument(params, "itemTypeNamespace"); //$NON-NLS-1$
        String err = mutateExisting(c,
            pkg -> BmXdtoHelper.addValueType(pkg, name, variety, itemType, itemTypeNs));
        return result(err, "add_value_type", c, "value type '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opAddProperty(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String objectType = JsonUtils.extractStringArgument(params, "objectType"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String type = JsonUtils.extractStringArgument(params, "type"); //$NON-NLS-1$
        String typeNs = JsonUtils.extractStringArgument(params, "typeNamespace"); //$NON-NLS-1$
        Integer lower = intArg(params, "lowerBound"); //$NON-NLS-1$
        Integer upper = intArg(params, "upperBound"); //$NON-NLS-1$
        String form = JsonUtils.extractStringArgument(params, "form"); //$NON-NLS-1$
        Boolean nillable = boolArg(params, "nillable"); //$NON-NLS-1$
        String err = mutateExisting(c,
            pkg -> BmXdtoHelper.addProperty(pkg, objectType, name, type, typeNs, lower, upper, form,
                nillable));
        String where = objectType != null && !objectType.isEmpty() ? objectType : "package"; //$NON-NLS-1$
        return result(err, "add_property", c, "property '" + name + "' on " + where); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opRemoveObjectType(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        if (name == null || name.isEmpty())
        {
            return ToolResult.error("name is required").toJson(); //$NON-NLS-1$
        }
        boolean[] removed = { false };
        String err = mutateExisting(c, pkg -> {
            removed[0] = BmXdtoHelper.removeObjectType(pkg, name);
            return removed[0] ? null : BmXdtoHelper.NO_CHANGE;
        });
        return removeResult(err, "remove_object_type", c, removed[0], "object type '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opRemoveValueType(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        if (name == null || name.isEmpty())
        {
            return ToolResult.error("name is required").toJson(); //$NON-NLS-1$
        }
        boolean[] removed = { false };
        String err = mutateExisting(c, pkg -> {
            removed[0] = BmXdtoHelper.removeValueType(pkg, name);
            return removed[0] ? null : BmXdtoHelper.NO_CHANGE;
        });
        return removeResult(err, "remove_value_type", c, removed[0], "value type '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opRemoveProperty(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String objectType = JsonUtils.extractStringArgument(params, "objectType"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        if (name == null || name.isEmpty())
        {
            return ToolResult.error("name is required").toJson(); //$NON-NLS-1$
        }
        boolean[] removed = { false };
        String err = mutateExisting(c, pkg -> {
            removed[0] = BmXdtoHelper.removeProperty(pkg, objectType, name);
            return removed[0] ? null : BmXdtoHelper.NO_CHANGE;
        });
        return removeResult(err, "remove_property", c, removed[0], "property '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private String opSetNamespace(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        String namespace = JsonUtils.extractStringArgument(params, "namespace"); //$NON-NLS-1$
        Boolean elementFq = boolArg(params, "elementFormQualified"); //$NON-NLS-1$
        Boolean attributeFq = boolArg(params, "attributeFormQualified"); //$NON-NLS-1$
        if (namespace == null && elementFq == null && attributeFq == null)
        {
            return ToolResult
                .error("set_namespace requires namespace and/or elementFormQualified/attributeFormQualified") //$NON-NLS-1$
                .toJson();
        }
        String err = mutateExisting(c, pkg -> {
            if (namespace != null)
            {
                pkg.setNsUri(namespace);
            }
            if (elementFq != null)
            {
                pkg.setElementFormQualified(elementFq.booleanValue());
            }
            if (attributeFq != null)
            {
                pkg.setAttributeFormQualified(attributeFq.booleanValue());
            }
            return null;
        });
        StringBuilder note = new StringBuilder();
        if (err == null && namespace != null)
        {
            err = applyNamespaceToMetadataObject(c, namespace, note);
        }
        String what = note.length() == 0 ? "namespace" : "namespace (" + note + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return result(err, "set_namespace", c, what); //$NON-NLS-1$
    }

    /**
     * Writes the namespace onto the package's metadata object as well as into its schema.
     * <p>
     * The value lives in two places that have to agree: {@code targetNamespace} in
     * {@code Package.xdto}, which the schema above carries, and {@code namespace} on the
     * {@code XDTOPackage} object itself. Writing only the schema leaves the object's own attribute
     * empty, EDT keeps reporting that the package has no namespace, and the answer says the namespace
     * was applied - which is true of one file and false of the other. Every package of the
     * demonstration configuration that declares a namespace carries it in both places.
     * </p>
     *
     * @param c the resolved call context
     * @param namespace the namespace URI to write
     * @param note collects anything the caller should be told about an outcome that is still a
     *            success - a preview that would adopt first, or a disk flush that has not confirmed
     * @return <code>null</code> when the object was updated, otherwise what went wrong
     */
    private static String applyNamespaceToMetadataObject(Ctx c, String namespace, StringBuilder note)
    {
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(c.project,
            "XDTOPackage." + c.packageName, c.dryRun, (tx, owner) -> { //$NON-NLS-1$
                String problem = BmObjectHelper.setProperty(owner, "namespace", namespace); //$NON-NLS-1$
                if (problem != null)
                {
                    // Returning it would only make it the message of a successful write. Thrown, it
                    // aborts the transaction and comes back as the failure it is.
                    throw new IllegalStateException(problem);
                }
                return null;
            });
        if (r == null)
        {
            return "the schema was written, but the package object was not reachable"; //$NON-NLS-1$
        }
        if (!r.ok)
        {
            if (c.dryRun && r.tags.containsKey("wouldAutoBorrow")) //$NON-NLS-1$
            {
                // A preview in an extension whose package is still inherited. Nothing was written
                // anywhere - the schema mutation was a preview too - and a real run adopts the
                // package and then writes both. Calling that a failure would condemn an operation
                // that works.
                note.append("a real run would adopt the inherited package first"); //$NON-NLS-1$
                return null;
            }
            return "the schema was written, but the package object kept its own namespace: " //$NON-NLS-1$
                + (r.error == null ? "no reason given" : r.error); //$NON-NLS-1$
        }
        Object exportWarning = r.tags.get("forceExportWarning"); //$NON-NLS-1$
        if (exportWarning != null)
        {
            // The write committed to the model, but the .mdo on disk was not rewritten. The two
            // places the namespace lives are exactly what this operation is here to keep in step, so
            // a success would be a claim about a file that still holds the old value.
            return "the namespace is set in the model, but the package .mdo on disk was not " //$NON-NLS-1$
                + "rewritten (" + exportWarning + "). The file still carries the old value: re-run " //$NON-NLS-1$ //$NON-NLS-2$
                + "the operation, or resync_to_disk the package, before committing or building."; //$NON-NLS-1$
        }
        if (Boolean.TRUE.equals(r.tags.get("diskFlushPending"))) //$NON-NLS-1$
        {
            // Not a failure: the export was accepted, only its confirmation outlasted the wait
            // budget, which a large configuration does routinely. Worth saying so the caller does
            // not read the .mdo a second later and conclude nothing happened.
            note.append("disk flush not confirmed yet; resync_to_disk if the .mdo still shows the " //$NON-NLS-1$
                + "old value"); //$NON-NLS-1$
        }
        return null;
    }

    private String opRead(Map<String, String> params)
    {
        Ctx c = resolve(params);
        if (c.error != null)
        {
            return c.error;
        }
        BmXdtoHelper.SchemaRead read = BmXdtoHelper.readSchema(c.project, c.packageName);
        if (read.loadError() != null)
        {
            return ToolResult.error("read failed: " + read.loadError()) //$NON-NLS-1$
                .put("operation", "read") //$NON-NLS-1$ //$NON-NLS-2$
                .put("packageName", c.packageName) //$NON-NLS-1$
                .toJson();
        }
        if (read.absentOrEmpty() || read.model() == null)
        {
            return ToolResult.success()
                .put("operation", "read") //$NON-NLS-1$ //$NON-NLS-2$
                .put("packageName", c.packageName) //$NON-NLS-1$
                .put("message", "Package.xdto is absent or empty (no schema content yet)") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        Package pkg = read.model();
        StringBuilder sb = new StringBuilder();
        sb.append("namespace: ").append(pkg.getNsUri()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("objectTypes (").append(pkg.getObjects().size()).append("):\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (ObjectType ot : pkg.getObjects())
        {
            sb.append("  - ").append(ot.getName()); //$NON-NLS-1$
            if (!ot.getProperties().isEmpty())
            {
                sb.append(" {"); //$NON-NLS-1$
                boolean first = true;
                for (Property p : ot.getProperties())
                {
                    sb.append(first ? "" : ", ").append(p.getName()) //$NON-NLS-1$ //$NON-NLS-2$
                        .append(": ").append(qnameStr(p.getType())); //$NON-NLS-1$
                    first = false;
                }
                sb.append("}"); //$NON-NLS-1$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
        sb.append("valueTypes (").append(pkg.getTypes().size()).append("):\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (ValueType vt : pkg.getTypes())
        {
            sb.append("  - ").append(vt.getName()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!pkg.getProperties().isEmpty())
        {
            sb.append("package properties (").append(pkg.getProperties().size()).append("):\n"); //$NON-NLS-1$ //$NON-NLS-2$
            for (Property p : pkg.getProperties())
            {
                sb.append("  - ").append(p.getName()).append(": ").append(qnameStr(p.getType())) //$NON-NLS-1$ //$NON-NLS-2$
                    .append("\n"); //$NON-NLS-1$
            }
        }
        return ToolResult.success()
            .put("operation", "read") //$NON-NLS-1$ //$NON-NLS-2$
            .put("packageName", c.packageName) //$NON-NLS-1$
            .put("schema", sb.toString()) //$NON-NLS-1$
            .toJson();
    }

    // ---- helpers ----

    /**
     * The refusal for an EDT runtime the XDTO model API did not come with, naming the call that
     * answers availability.
     * <p>
     * The facade's help ends with an {@code XDTO API: available / UNAVAILABLE} line, so the
     * refusal names that help rather than a topic: this facade has none, its help is one document.
     * The hint carries the call ready to send.
     * </p>
     *
     * @return the refusal as a tool result document
     */
    static String apiNotReachable()
    {
        return ToolResult.error("XDTO model API (com._1c.g5.v8.dt.xdto.model) is not " //$NON-NLS-1$
            + "reachable on this EDT runtime. operation=help answers whether it is.") //$NON-NLS-1$
            .hint(NAME, Map.of("operation", "help")) //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    private static final class Ctx
    {
        IProject project;
        String packageName;
        boolean dryRun;
        String error;
    }

    private Ctx resolve(Map<String, String> params)
    {
        Ctx c = new Ctx();
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String packageName = JsonUtils.extractStringArgument(params, "packageName"); //$NON-NLS-1$
        c.dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        if (packageName == null && ownerFqn != null)
        {
            packageName = packageNameFromOwner(ownerFqn);
            if (packageName == null)
            {
                c.error = ToolResult.error("ownerFqn must be " + OWNER_PREFIX + "<name> or " //$NON-NLS-1$ //$NON-NLS-2$
                    + OWNER_PREFIX_RU + "<name>").toJson(); //$NON-NLS-1$
                return c;
            }
        }
        if (projectName == null || packageName == null || packageName.isEmpty())
        {
            c.error = ToolResult
                .error("projectName and ownerFqn (XDTOPackage.<name>) or packageName are required") //$NON-NLS-1$
                .toJson();
            return c;
        }
        c.project = ProjectResolver.resolve(projectName);
        if (c.project == null)
        {
            c.error = ProjectResolver.notFound(projectName).toJson();
            return c;
        }
        c.packageName = packageName;
        return c;
    }

    /**
     * The package name from an owner address, when the type is an XDTO package.
     *
     * @param ownerFqn the address the caller gave
     * @return the name after {@code XDTOPackage.} or {@code ПакетXDTO.}, or {@code null} when the
     *         type is anything else. An empty name after a valid prefix is an empty string.
     */
    private static String packageNameFromOwner(String ownerFqn)
    {
        String trimmed = ownerFqn.trim();
        String prefix = null;
        if (trimmed.regionMatches(true, 0, OWNER_PREFIX, 0, OWNER_PREFIX.length()))
        {
            prefix = OWNER_PREFIX;
        }
        else if (trimmed.regionMatches(true, 0, OWNER_PREFIX_RU, 0, OWNER_PREFIX_RU.length()))
        {
            prefix = OWNER_PREFIX_RU;
        }
        if (prefix == null)
        {
            return null;
        }
        return trimmed.substring(prefix.length());
    }

    /**
     * Writes the schema of a package the configuration already contains.
     * <p>
     * The name is checked before the object is looked up, and the object is looked up before the
     * file is written. A missing object leaves the disk untouched. {@code set_namespace} uses this
     * same check, so the schema is not written and then discovered to have no package object.
     * </p>
     *
     * @param c the resolved call
     * @param mutator the change to apply to the schema
     * @return {@code null} on success, or the refusal
     */
    private String mutateExisting(Ctx c, Function<Package, String> mutator)
    {
        String refused = BmXdtoHelper.refusePackagePath(c.project, c.packageName);
        if (refused != null)
        {
            return refused;
        }
        String missing = packageObjectLookup.missing(c.project, c.packageName);
        if (missing != null)
        {
            return missing;
        }
        return BmXdtoHelper.mutatePackage(c.project, c.packageName, defaultNs(c.packageName), mutator,
            c.dryRun);
    }

    /**
     * Replaces the configuration lookup. A {@code null} argument restores the real lookup.
     *
     * @param replacement the lookup a test supplies, or {@code null} to restore
     */
    static void usePackageObjectLookupForTest(PackageObjectLookup replacement)
    {
        packageObjectLookup = replacement == null ? XdtoWorkshopTool::lookupPackageObject : replacement;
    }

    /**
     * Whether {@code XDTOPackage.<packageName>} is in the project configuration.
     * <p>
     * The read entry resolves the owner the same way a write does and asks nothing else: no supplier
     * lock and no adoption of an object that is not there yet. A package the configuration does not
     * contain is refused before any schema file is created.
     * </p>
     *
     * @param project the project
     * @param packageName the package name
     * @return {@code null} when the object is there, otherwise why it is not
     */
    private static String lookupPackageObject(IProject project, String packageName)
    {
        String fqn = OWNER_PREFIX + packageName;
        if (Activator.getDefault() == null)
        {
            return "Owner not found: " + fqn; //$NON-NLS-1$
        }
        BmObjectHelper.Result found = BmObjectHelper.executeReadOnObject(project, fqn,
            (tx, owner) -> null);
        if (found != null && found.ok)
        {
            return null;
        }
        if (found != null && found.error != null && !found.error.isEmpty())
        {
            return found.error;
        }
        return "Owner not found: " + fqn; //$NON-NLS-1$
    }

    private static String defaultNs(String packageName)
    {
        return "http://www.example.org/" + packageName; //$NON-NLS-1$
    }

    private String result(String err, String op, Ctx c, String what)
    {
        if (err != null)
        {
            return ToolResult.error(op + " failed: " + err) //$NON-NLS-1$
                .put("operation", op).put("packageName", c.packageName).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ToolResult.success()
            .put("operation", op) //$NON-NLS-1$
            .put("packageName", c.packageName) //$NON-NLS-1$
            .put("dryRun", c.dryRun) //$NON-NLS-1$
            .put("message", (c.dryRun ? "[dryRun] " : "") + what + " applied") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            .toJson();
    }

    private String removeResult(String err, String op, Ctx c, boolean removed, String what)
    {
        if (err != null)
        {
            return ToolResult.error(op + " failed: " + err) //$NON-NLS-1$
                .put("operation", op).put("packageName", c.packageName).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ToolResult r = ToolResult.success()
            .put("operation", op) //$NON-NLS-1$
            .put("packageName", c.packageName) //$NON-NLS-1$
            .put("dryRun", c.dryRun) //$NON-NLS-1$
            .put("message", removed ? what + " removed" : "no " + what + " (idempotent skip)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (!removed)
        {
            r.put("idempotentSkip", what); //$NON-NLS-1$
        }
        return r.toJson();
    }

    private static Boolean boolArg(Map<String, String> params, String key)
    {
        // Use the shared nullable extractor (accepts true/1/yes, false/0/no).
        return JsonUtils.extractBooleanArgumentNullable(params, key);
    }

    private static Integer intArg(Map<String, String> params, String key)
    {
        // Use the shared nullable extractor: Gson stringifies JSON integers via
        // Double.toString(), so a value of 5 arrives as "5.0" and -1 as "-1.0".
        // extractIntegerArgument parses through Double; a naive Integer.valueOf
        // would throw on "5.0" and silently drop lowerBound/upperBound.
        return JsonUtils.extractIntegerArgument(params, key);
    }

    private static String qnameStr(QName q)
    {
        if (q == null || q.getName() == null)
        {
            return "?"; //$NON-NLS-1$
        }
        // Keep the namespace visible so read output is unambiguous and can be
        // mapped back to add_property (type + typeNamespace).
        if (BmXdtoHelper.XSD_NS.equals(q.getNsUri()))
        {
            return "xs:" + q.getName(); //$NON-NLS-1$
        }
        return q.getNsUri() == null || q.getNsUri().isEmpty() ? q.getName()
            : q.getName() + "@" + q.getNsUri(); //$NON-NLS-1$
    }

    private String handleHelp(Map<String, String> params)
    {
        String asked = JsonUtils.extractStringArgument(params, "topic"); //$NON-NLS-1$
        if (asked != null && !asked.isBlank())
        {
            String operation = JsonUtils.normalizeOperationToken(asked);
            if (OPS.containsKey(operation))
            {
                java.util.List<String> parameters =
                    OperationParameters.of("XdtoWorkshopTool", operation); //$NON-NLS-1$
                java.util.Set<String> own = new java.util.LinkedHashSet<>();
                for (String entry : OperationParameters.establishedFor("XdtoWorkshopTool", operation)) //$NON-NLS-1$
                {
                    own.add(OperationParameters.nameOf(entry));
                }
                java.util.Set<String> shared = new java.util.LinkedHashSet<>(parameters);
                shared.removeAll(own);
                String text = ParameterHelp.renderNamed(NAME, operation, getInputSchema(), own,
                    shared, java.util.Collections.emptyMap(),
                    "schema/operation-parameters.tsv#XdtoWorkshopTool:" + operation, null); //$NON-NLS-1$
                return ToolResult.success().put("topic", asked).put("operation", operation) //$NON-NLS-1$ //$NON-NLS-2$
                    .put("parameters", parameters).put("text", text).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ToolResult.error("Unknown topic: " + asked //$NON-NLS-1$
                + FacadeHelpSearch.closestMatches(operation, OPS.keySet(),
                    java.util.Collections.<String, String> emptyMap())
                + "\n\nAvailable: " + String.join(", ", OPS.keySet()) //$NON-NLS-1$ //$NON-NLS-2$
                + ", or operation=help for the catalog.").toJson(); //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder("# xdto_workshop\n\n"); //$NON-NLS-1$
        sb.append("Authors the Package.xdto schema of an XDTOPackage.\n\n"); //$NON-NLS-1$
        sb.append("**Workflow:**\n"); //$NON-NLS-1$
        sb.append("1. edit_metadata create_object objectType=XDTOPackage name=MyPackage\n"); //$NON-NLS-1$
        sb.append("2. xdto_workshop set_namespace ownerFqn=XDTOPackage.MyPackage namespace=http://my/ns\n"); //$NON-NLS-1$
        sb.append("3. xdto_workshop add_object_type ownerFqn=XDTOPackage.MyPackage name=tOrder\n"); //$NON-NLS-1$
        sb.append("4. xdto_workshop add_property ownerFqn=XDTOPackage.MyPackage objectType=tOrder name=Number type=string\n"); //$NON-NLS-1$
        sb.append("5. xdto_workshop add_property ... objectType=tOrder name=Items type=tItem typeNamespace=http://my/ns upperBound=-1\n\n"); //$NON-NLS-1$
        sb.append("**Operations:** add_object_type, add_value_type, add_property, " //$NON-NLS-1$
            + "remove_object_type, remove_value_type, remove_property, set_namespace, read.\n"); //$NON-NLS-1$
        sb.append("Pass operation=help topic=<operation> for that operation's contract.\n"); //$NON-NLS-1$
        sb.append("Property type is a QName (type local name + typeNamespace, default XSD). " //$NON-NLS-1$
            + "upperBound=-1 = unbounded; lowerBound=0 = optional. Omit objectType for a " //$NON-NLS-1$
            + "package-level (global) property.\n"); //$NON-NLS-1$
        sb.append("XDTO API: ").append(BmXdtoHelper.xdtoApiAvailable() //$NON-NLS-1$
            ? "available" : "UNAVAILABLE on this runtime").append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ToolResult.success().put("help", sb.toString()).toJson(); //$NON-NLS-1$
    }

    private static Map<String, String> buildOpsCatalog()
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (String op : Arrays.asList("add_object_type", "add_value_type", "add_property", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "remove_object_type", "remove_value_type", "remove_property", "set_namespace", "read")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            m.put(op, op);
        }
        return Collections.unmodifiableMap(m);
    }
}
