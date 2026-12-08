/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.toolkit.ops.BslQueryTexts.BrokenModule;
import ru.aiedt.mcp.server.toolkit.ops.BslQueryTexts.Recovered;

/**
 * Validates the queries a BSL module holds, from one snapshot of it.
 * <p>
 * The module address is resolved through the same module-source abstraction the module tools use,
 * the source is read once, and each statically recoverable query text is checked independently
 * through the exact path {@code validate_query} checks a single query. Every entry is reported
 * with its place in the module and one of three verdicts - valid, invalid, or notChecked - and a
 * scan that recovered nothing says so instead of passing as a successful validation.
 * </p>
 */
public class ModuleQueryValidator
    implements IMcpTool
{
    public static final String NAME = "validate_module_queries"; //$NON-NLS-1$

    /** The single-query tool every recovered query is checked through. */
    private final QueryValidator validator;

    /** The tool as the server registers it: every query goes to a fresh single-query check. */
    public ModuleQueryValidator()
    {
        this(new QueryValidator());
    }

    /**
     * Package-private for the tests that pin the verdict mapping: a recording validator answers
     * for the queries, so the three verdicts and the per-query independence can be asserted on
     * module text alone.
     *
     * @param validator the single-query validator to check each recovered text through
     */
    ModuleQueryValidator(QueryValidator validator)
    {
        this.validator = validator;
    }

    /** How much of a recovered query text the answer carries; the module is the full text's home. */
    private static final int QUERY_TEXT_LIMIT = 2000;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Validates every query a BSL module holds, from one snapshot of it. Each statically " //$NON-NLS-1$
            + "recoverable query text is checked independently through the same path as " //$NON-NLS-1$
            + "validate_query and reported with its module place and one of three verdicts: " //$NON-NLS-1$
            + "valid, invalid, or notChecked. A query built dynamically in code is reported " //$NON-NLS-1$
            + "notChecked with a reason, never silently dropped, and a scan that recovered no " //$NON-NLS-1$
            + "query texts says so rather than passing as a successful validation. Temporary " //$NON-NLS-1$
            + "tables are not shared between the independent executions."; //$NON-NLS-1$
    }

    @Override
    public IMcpTool.ResponseType getResponseType()
    {
        return IMcpTool.ResponseType.JSON;
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project to work in", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("modulePath", //$NON-NLS-1$
                "Path to the module from the src/ folder, e.g. 'CommonModules/MyModule/Module.bsl'; " //$NON-NLS-1$
                    + "a leading 'src/' is stripped and an FQN such as 'CommonModule.MyModule' " //$NON-NLS-1$
                    + "resolves to its path. Read once per call, so every query in the answer was " //$NON-NLS-1$
                    + "seen in one consistent snapshot.", true) //$NON-NLS-1$
            .stringProperty("methodName", //$NON-NLS-1$
                "Narrow the scan to one named method. An unknown name is refused naming the methods " //$NON-NLS-1$
                    + "the module declares.") //$NON-NLS-1$
            .booleanProperty("dcsMode", //$NON-NLS-1$
                "DCS (Data Composition System) mode for the recovered query texts, the flag " //$NON-NLS-1$
                    + "validate_query takes. Default: false") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        String methodName = JsonUtils.extractStringArgument(params, "methodName"); //$NON-NLS-1$
        boolean dcsMode = JsonUtils.extractBooleanArgument(params, "dcsMode", false); //$NON-NLS-1$

        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        if (modulePath == null || modulePath.isEmpty())
        {
            return ToolResult.error("modulePath is required").toJson(); //$NON-NLS-1$
        }

        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }

        BslModuleAccess.ModulePathResolution resolution =
            BslModuleAccess.resolveModulePath(project, modulePath);
        if (!resolution.isResolved())
        {
            return ToolResult.error(resolution.getHint()).toJson();
        }
        String resolvedPath = resolution.getPath();
        if (resolvedPath.regionMatches(true, 0, "src/", 0, 4)) //$NON-NLS-1$
        {
            resolvedPath = resolvedPath.substring(4);
        }

        IFile file = project.getFile(new Path("src").append(resolvedPath)); //$NON-NLS-1$
        ModuleTextSelection selection = ModuleTextSelection.select(project, resolvedPath, file);
        if (selection.isAbsent())
        {
            return ToolResult.error("no such module: src/" + resolvedPath //$NON-NLS-1$
                + ". Expected a path like 'CommonModules/ModuleName/Module.bsl'.").toJson(); //$NON-NLS-1$
        }

        List<String> lines;
        try
        {
            lines = selection.lines();
        }
        catch (Exception e)
        {
            return ToolResult.error("could not read the module: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }

        List<Recovered> entries;
        try
        {
            entries = BslQueryTexts.scan(lines);
        }
        catch (BrokenModule broken)
        {
            return ToolResult.error("the module cannot be read as module text: " //$NON-NLS-1$
                + broken.getMessage()).toJson();
        }

        if (methodName != null && !methodName.isEmpty())
        {
            List<String> declared = declaredMethods(lines);
            boolean known = false;
            for (String name : declared)
            {
                if (name.equalsIgnoreCase(methodName))
                {
                    known = true;
                    break;
                }
            }
            if (!known)
            {
                return ToolResult.error("the module declares no method '" + methodName //$NON-NLS-1$
                    + "'. Declared methods: " + String.join(", ", declared)).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            List<Recovered> narrowed = new ArrayList<>();
            for (Recovered entry : entries)
            {
                if (entry.methodName != null && entry.methodName.equalsIgnoreCase(methodName))
                {
                    narrowed.add(entry);
                }
            }
            entries = narrowed;
        }

        JsonArray queries = new JsonArray();
        int valid = 0;
        int invalid = 0;
        int notChecked = 0;
        for (Recovered entry : entries)
        {
            JsonObject one = new JsonObject();
            JsonObject place = new JsonObject();
            place.addProperty("startLine", entry.startLine); //$NON-NLS-1$
            place.addProperty("endLine", entry.endLine); //$NON-NLS-1$
            if (entry.methodName != null)
            {
                place.addProperty("methodName", entry.methodName); //$NON-NLS-1$
            }
            one.add("location", place); //$NON-NLS-1$
            if (entry.dynamic)
            {
                one.addProperty("verdict", "notChecked"); //$NON-NLS-1$ //$NON-NLS-2$
                one.addProperty("reason", entry.reason); //$NON-NLS-1$
                notChecked++;
                queries.add(one);
                continue;
            }
            String text = entry.text;
            if (text.length() > QUERY_TEXT_LIMIT)
            {
                one.addProperty("queryTextTruncated", true); //$NON-NLS-1$
                text = text.substring(0, QUERY_TEXT_LIMIT);
            }
            one.addProperty("queryText", text); //$NON-NLS-1$
            JsonObject checked = checkOne(validator, project, entry.text, dcsMode);
            if (checked == null)
            {
                one.addProperty("verdict", "notChecked"); //$NON-NLS-1$ //$NON-NLS-2$
                one.addProperty("reason", "the validator did not answer; nothing was assumed"); //$NON-NLS-1$
                notChecked++;
            }
            else if (checked.has("refused")) //$NON-NLS-1$
            {
                one.addProperty("verdict", "notChecked"); //$NON-NLS-1$ //$NON-NLS-2$
                one.addProperty("reason", checked.get("refused").getAsString()); //$NON-NLS-1$
                notChecked++;
            }
            else
            {
                boolean isValid = checked.has("valid") && checked.get("valid").getAsBoolean(); //$NON-NLS-1$ //$NON-NLS-2$
                one.addProperty("verdict", isValid ? "valid" : "invalid"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                if (checked.has("errorCount")) //$NON-NLS-1$
                {
                    one.addProperty("errorCount", checked.get("errorCount").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (checked.has("warningCount")) //$NON-NLS-1$
                {
                    one.addProperty("warningCount", checked.get("warningCount").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (checked.has("issues")) //$NON-NLS-1$
                {
                    one.add("issues", checked.get("issues")); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (isValid)
                {
                    valid++;
                }
                else
                {
                    invalid++;
                }
            }
            queries.add(one);
        }

        JsonObject result = new JsonObject();
        result.addProperty("success", true); //$NON-NLS-1$
        result.addProperty("modulePath", resolvedPath); //$NON-NLS-1$
        result.addProperty("scannedLines", lines.size()); //$NON-NLS-1$
        if (methodName != null && !methodName.isEmpty())
        {
            result.addProperty("scannedMethodName", methodName); //$NON-NLS-1$
        }
        result.add("queries", queries); //$NON-NLS-1$
        JsonObject counts = new JsonObject();
        counts.addProperty("valid", valid); //$NON-NLS-1$
        counts.addProperty("invalid", invalid); //$NON-NLS-1$
        counts.addProperty("notChecked", notChecked); //$NON-NLS-1$
        result.add("counts", counts); //$NON-NLS-1$
        if (entries.isEmpty())
        {
            // An empty scan is an answer about the scope, not a validation of it. Saying nothing
            // here would let a caller read success as "every query passed".
            result.addProperty("note", //$NON-NLS-1$
                "no statically recoverable query texts in the scanned scope; nothing was checked"); //$NON-NLS-1$
        }
        return result.toString();
    }

    /**
     * Runs one recovered query through the single-query validation path.
     *
     * @param validator the single-query tool
     * @param project the resolved project
     * @param queryText the query as the module's literal reads it
     * @param dcsMode whether to parse it as a data composition query
     * @return the validator's answer object, an object whose {@code refused} carries the
     *         validator's own refusal text, or {@code null} when it did not answer at all
     */
    private static JsonObject checkOne(QueryValidator validator, IProject project,
        String queryText, boolean dcsMode)
    {
        try
        {
            String answer = validator.validateResolved(project, queryText, dcsMode);
            JsonObject parsed = JsonParser.parseString(answer).getAsJsonObject();
            if (parsed.has("success") && !parsed.get("success").getAsBoolean()) //$NON-NLS-1$ //$NON-NLS-2$
            {
                JsonObject refusal = new JsonObject();
                String error = parsed.has("error") ? parsed.get("error").getAsString() //$NON-NLS-1$ //$NON-NLS-2$
                    : "the validator refused this query"; //$NON-NLS-1$
                refusal.addProperty("refused", error); //$NON-NLS-1$
                return refusal;
            }
            return parsed;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * The methods the module declares, for the unknown-method refusal.
     *
     * @param lines the module snapshot
     * @return the declared method names in document order
     */
    private static List<String> declaredMethods(List<String> lines)
    {
        List<String> names = new ArrayList<>();
        try
        {
            for (BslMethodDeclarations.Method method : BslMethodDeclarations.parse(String
                .join("\n", lines))) //$NON-NLS-1$
            {
                names.add(method.name);
            }
        }
        catch (BslMethodDeclarations.ParseFailure broken)
        {
            // The scanner above already failed on a module this broken; an empty list here only
            // words the refusal.
        }
        return names;
    }
}
