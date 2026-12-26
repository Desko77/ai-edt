/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.support.BmDcsHelper;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;

/**
 * 1.43+: composite "everything you need to know about this object" snapshot.
 * Aggregates basic metadata properties (name, synonym, comment), attribute /
 * tabular section / form / command / template counts, references count
 * (delegated to {@code find_references} with {@code skipBsl=true} for speed)
 * and validation error count (delegated to {@code get_project_errors}).
 * <p>
 * One call instead of 4-5 separate tool calls. Useful as a first probe
 * before deeper investigation.
 */
public class ObjectSummaryTool implements IMcpTool
{
    public static final String NAME = "object_summary"; //$NON-NLS-1$

    /** Parsed top-level target and any unsupported nested suffix. */
    static final class Target
    {
        final String ownerFqn;

        final String nestedTail;

        Target(String ownerFqn, String nestedTail)
        {
            this.ownerFqn = ownerFqn;
            this.nestedTail = nestedTail;
        }

        boolean isSupported()
        {
            return nestedTail == null;
        }
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `insights` `operation=object_summary`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "One-call snapshot of a metadata object: basic properties, child counts " //$NON-NLS-1$
            + "(attributes / tabular sections / forms / commands / templates), references " //$NON-NLS-1$
            + "count and validation errors count. Useful as a first probe before deeper " //$NON-NLS-1$
            + "investigation. Combines get_metadata_details + find_references + get_project_errors " //$NON-NLS-1$
            + "into a single response."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name. Required.", true) //$NON-NLS-1$
            .stringProperty("objectFqn", //$NON-NLS-1$
                "FQN of the object (e.g. 'Catalog.Products', 'Document.SalesOrder'). " //$NON-NLS-1$
                    + "Russian type names supported.", true) //$NON-NLS-1$
            .booleanProperty("includeReferences", //$NON-NLS-1$
                "Run find_references (skipBsl=true) to count metadata back-references. Default: true.") //$NON-NLS-1$
            .booleanProperty("includeErrors", //$NON-NLS-1$
                "Run get_project_errors to count validation problems. Default: true.") //$NON-NLS-1$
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
        String objectFqn = JsonUtils.extractStringArgument(params, "objectFqn"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty() || objectFqn == null || objectFqn.isEmpty())
        {
            return ToolResult.error("projectName and objectFqn are required.").toJson(); //$NON-NLS-1$
        }
        objectFqn = MetadataTypeCatalog.normalizeFqn(objectFqn);
        Target target = parseTarget(objectFqn);
        if (!target.isSupported())
        {
            return unsupportedNestedTarget(objectFqn, target);
        }
        boolean includeRefs = JsonUtils.extractBooleanArgument(params, "includeReferences", true); //$NON-NLS-1$
        boolean includeErrors = JsonUtils.extractBooleanArgument(params, "includeErrors", true); //$NON-NLS-1$

        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        IConfigurationProvider cp = Activator.getDefault().getConfigurationProvider();
        Configuration cfg = cp != null ? cp.getConfiguration(project) : null;
        if (cfg == null)
        {
            return ToolResult.error("Configuration not loaded for: " + projectName).toJson(); //$NON-NLS-1$
        }
        String[] parts = objectFqn.split("\\.", 2); //$NON-NLS-1$
        if (parts.length != 2 || parts[1].isEmpty())
        {
            return ToolResult.error("Expected two-segment FQN like 'Catalog.Products'.").toJson(); //$NON-NLS-1$
        }
        MdObject obj = MetadataTypeCatalog.findObject(cfg, parts[0], parts[1]);
        if (obj == null)
        {
            return ToolResult.error("No such object: " + objectFqn).toJson(); //$NON-NLS-1$
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("objectFqn", objectFqn); //$NON-NLS-1$
        body.put("projectName", projectName); //$NON-NLS-1$
        body.put("type", parts[0]); //$NON-NLS-1$
        body.put("name", invokeString(obj, "getName")); //$NON-NLS-1$ //$NON-NLS-2$
        body.put("eClass", obj.eClass().getName()); //$NON-NLS-1$
        String synonym = extractSynonym(obj);
        if (synonym != null)
        {
            body.put("synonym", synonym); //$NON-NLS-1$
        }
        String comment = invokeString(obj, "getComment"); //$NON-NLS-1$
        if (comment != null && !comment.isEmpty())
        {
            body.put("comment", comment); //$NON-NLS-1$
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        addCount(counts, obj, "getAttributes", "attributes"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getTabularSections", "tabularSections"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getForms", "forms"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getCommands", "commands"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getTemplates", "templates"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getDimensions", "dimensions"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getResources", "resources"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getUrlTemplates", "urlTemplates"); //$NON-NLS-1$ //$NON-NLS-2$
        addCount(counts, obj, "getOperations", "operations"); //$NON-NLS-1$ //$NON-NLS-2$
        body.put("counts", counts); //$NON-NLS-1$

        // H4: compact DCS schema overview for report-like objects, so a large
        // schema (datasets / settings / 45k-char query) does not flood the
        // snapshot. Only Report / DataProcessor host DCS templates; the helper
        // returns null when the owner has no schema, so the block self-skips.
        if ("Report".equals(parts[0]) || "DataProcessor".equals(parts[0])) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Map<String, Object> dcs = BmDcsHelper.summarizeSchema(project, objectFqn, null);
            if (dcs != null)
            {
                body.put("dcsSchema", dcs); //$NON-NLS-1$
            }
        }

        if (includeRefs)
        {
            // delegateReferenceCount returns -1 when the count is unavailable
            // (delegate not registered / threw); surface that as "unknown" so
            // the agent does not read -1 as a real reference count.
            int refs = delegateReferenceCount(projectName, objectFqn);
            body.put("referenceCount", refs >= 0 ? (Object) refs : "unknown"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (includeErrors)
        {
            int err = delegateErrorCount(projectName, objectFqn);
            body.put("errorCount", err >= 0 ? (Object) err : "unknown"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ToolResult.success().put("objectSummary", body).toJson(); //$NON-NLS-1$
    }

    /**
     * Splits a two-segment object FQN from a nested suffix without dropping the suffix.
     *
     * @param objectFqn the complete caller address
     * @return the owner FQN and, when present, the complete nested suffix
     */
    static Target parseTarget(String objectFqn)
    {
        int firstDot = objectFqn.indexOf('.');
        int secondDot = firstDot < 0 ? -1 : objectFqn.indexOf('.', firstDot + 1);
        String normalizedType = firstDot < 0 ? null
            : MetadataTypeCatalog.toEnglishSingular(objectFqn.substring(0, firstDot));
        if (secondDot < 0 || normalizedType == null)
        {
            return new Target(objectFqn, null);
        }
        return new Target(objectFqn.substring(0, secondDot), objectFqn.substring(secondDot + 1));
    }

    static String unsupportedNestedTarget(String fullAddress, Target target)
    {
        return ToolResult.error("object_summary does not support nested metadata address '" //$NON-NLS-1$
            + fullAddress + "' under owner '" + target.ownerFqn //$NON-NLS-1$
            + "'. Use get_metadata_details with the full address: " + fullAddress).toJson(); //$NON-NLS-1$
    }

    private static void addCount(Map<String, Object> out, MdObject obj, String getter, String key)
    {
        try
        {
            Method m = obj.getClass().getMethod(getter);
            Object v = m.invoke(obj);
            if (v instanceof List)
            {
                out.put(key, ((List<?>) v).size());
            }
        }
        catch (NoSuchMethodException ignored)
        {
            // not all object types expose every collection
        }
        catch (Exception e)
        {
            Activator.logWarning(getter + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Reads a property through a named getter.
     *
     * @param obj the object to read
     * @param getter the getter name
     * @return the text, or {@code null} when no such getter answers
     */
    private static String invokeString(Object obj, String getter)
    {
        try
        {
            Object v = obj.getClass().getMethod(getter).invoke(obj);
            return v != null ? v.toString() : null;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Extracts a usable synonym string from {@code MdObject.getSynonym()}.
     * The synonym is an {@code EMap<String,String>} (language code -> value);
     * we prefer the {@code ru} entry, then any non-empty entry.
     */
    private static String extractSynonym(EObject obj)
    {
        try
        {
            Object syn = obj.getClass().getMethod("getSynonym").invoke(obj); //$NON-NLS-1$
            return ru.aiedt.mcp.server.support.LocalizedStringUtils.text(syn);
        }
        catch (Exception ignored)
        {
            // synonym is optional - silent.
        }
        return null;
    }

    private static int delegateReferenceCount(String projectName, String objectFqn)
    {
        // limit=1 used to be passed here to keep the call cheap, which made the count a floor of
        // one before it was even read. The cap is the server's ordinary one, and a count that did
        // not come out whole is reported as unknown rather than as a number.
        try
        {
            ReferenceLocator.Result found =
                ReferenceLocator.locateFor(projectName, objectFqn, 500, false, true);
            return found.isExact() ? found.count : -1;
        }
        catch (Exception ignored)
        {
            // the search did not run to an answer - the caller prints "unknown"
        }
        return -1;
    }

    /**
     * Counts an object's validation errors by calling {@code get_project_errors}.
     *
     * @param projectName the project the errors are counted in
     * @param objectFqn the object the errors are counted for
     * @return the count, or -1 when the delegate tool is not registered
     */
    private static int delegateErrorCount(String projectName, String objectFqn)
    {
        IMcpTool errs = McpToolCatalog.getInstance().getTool("get_project_errors"); //$NON-NLS-1$
        if (errs == null)
        {
            return -1;
        }
        return errorCountFrom(errs, projectName, objectFqn);
    }

    /**
     * Reads the error count out of a {@code get_project_errors} answer.
     * <p>
     * Package-private with the delegate handed in so the parsing is testable without the live
     * catalogue. Exactly two answers carry a count - {@code No Errors Found} and
     * {@code **Found:** N}. Anything else means the call itself did not produce a count: reading
     * table rows off a failure text yielded zero, which is indistinguishable from a clean object,
     * so an answer without a count is the same unknown (-1) the reference count next to it
     * already uses.
     * </p>
     *
     * @param errs the {@code get_project_errors} tool
     * @param projectName the project the errors are counted in
     * @param objectFqn the object the errors are counted for
     * @return the count, or -1 when the delegate answered nothing that carries one
     */
    static int errorCountFrom(IMcpTool errs, String projectName, String objectFqn)
    {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("projectName", projectName); //$NON-NLS-1$
        p.put("objects", "[\"" + objectFqn + "\"]"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        p.put("limit", "1000"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            String md = errs.execute(p);
            if (md == null)
            {
                return -1;
            }
            // The problems reader heads an empty result "# Nothing Found"; the older wording is
            // kept for an answer that still carries it.
            if (md.contains("No Errors Found") || md.stripLeading().startsWith("# Nothing Found")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return 0;
            }
            Matcher m = Pattern.compile("\\*\\*Found:\\*\\*\\s*(\\d+)").matcher(md); //$NON-NLS-1$
            if (m.find())
            {
                return Integer.parseInt(m.group(1));
            }
            return -1;
        }
        catch (Exception ignored)
        {
            return -1;
        }
    }

    @SuppressWarnings("unused")
    private static List<String> asList(Object listLike)
    {
        if (listLike instanceof List)
        {
            List<String> names = new ArrayList<>();
            for (Object item : (List<?>) listLike)
            {
                String n = invokeString(item, "getName"); //$NON-NLS-1$
                if (n != null)
                {
                    names.add(n);
                }
            }
            return names;
        }
        return null;
    }
}
