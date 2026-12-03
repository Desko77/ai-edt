/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;

import com.google.gson.JsonObject;

import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ToolGate;
import ru.aiedt.mcp.server.toolkit.ops.MethodRemovalPlans.Outcome;
import ru.aiedt.mcp.server.toolkit.ops.MethodRemovalPlans.Plan;

/**
 * Removes a BSL method from a module, guarded by a preview and a concurrency token.
 * <p>
 * The default call previews: it names the exact span - the method with its unambiguously attached
 * description and annotations, and nothing else - and returns a token tied to the snapshot it was
 * read from. The preview writes nothing. Applying takes the token and re-reads the module: the
 * apply happens only when the module is byte-for-byte the snapshot the preview saw, so an
 * unrelated edit between preview and apply is a refusal, and a span that drifted is caught by the
 * writer's own expected-text net. The deletion itself is carried out by {@code write_module_source}
 * in {@code deleteLines} mode, so every guard that tool holds - the syntax balance check, the
 * editor-buffer refusal, the shrink protection, the provider's own write check - stands over this
 * removal exactly as over any other write.
 * </p>
 * <p>
 * The tool sits in the BSL group the write-blocking presets keep on, because its preview belongs
 * with the readers; its writing half is the writer the deletion goes through, and apply asks
 * {@link ToolGate} about {@code write_module_source} before anything is read - the same line every
 * internal caller of the writer holds, so "Read-only changes nothing" stays true through this
 * tool too.
 * </p>
 */
public class MethodRemover
    implements IMcpTool
{
    public static final String NAME = "remove_method"; //$NON-NLS-1$

    /** How much the writer's answer establishes about the requested edit. */
    enum WriteOutcome
    {
        REFUSED,
        FAILED,
        PREVIEW,
        EXECUTED
    }

    /*
     * Arguments read by ModuleSourceWriter itself, plus this tool's private token. Everything else
     * belongs to the provider extension contract and is passed through for IModuleSource.check.
     */
    private static final Set<String> CORE_WRITER_KEYS = Set.of(
        "projectName", "modulePath", "objectName", "moduleType", "formName", "commandName", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "source", "content", "sourceCode", "code", "text", "oldSource", "methods", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "mode", "lineFrom", "lineTo", "line", "expectedText", "methodName", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "dryRun", "skipSyntaxCheck", "normalizeInvalidCharacters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "validateAfterWrite", "confirmFullReplace", "token"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Removes a BSL method from a module, guarded by a preview and a concurrency " //$NON-NLS-1$
            + "token. The default mode is preview: it names the exact span the deletion would " //$NON-NLS-1$
            + "take (the method with its unambiguously attached description comments and & " //$NON-NLS-1$
            + "directives, ending at the method's own last line) and the " //$NON-NLS-1$
            + "token of the snapshot it was read from, without writing anything. Apply with " //$NON-NLS-1$
            + "mode=apply and that token: the module must still be exactly the snapshot the " //$NON-NLS-1$
            + "preview saw, or nothing is removed. The write itself goes through " //$NON-NLS-1$
            + "write_module_source deleteLines with the span as expectedText, so its syntax, " //$NON-NLS-1$
            + "editor and shrink guards apply. Under a write-blocking preset the preview still " //$NON-NLS-1$
            + "answers while apply is refused before anything is read. A name the module " //$NON-NLS-1$
            + "declares twice is refused as " //$NON-NLS-1$
            + "ambiguous; unrelated comments, neighbors and # directives are preserved."; //$NON-NLS-1$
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
                    + "resolves to its path.", true) //$NON-NLS-1$
            .stringProperty("methodName", "The name of the method to remove", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("mode", //$NON-NLS-1$
                "'preview' (the default) names the span and the token without writing; 'apply' " //$NON-NLS-1$
                    + "deletes the span, and only with the token the preview issued.") //$NON-NLS-1$
            .stringProperty("token", //$NON-NLS-1$
                "The concurrency token the preview returned; required for apply. Any edit to the " //$NON-NLS-1$
                    + "module - anywhere, not only inside the span - makes it stale.") //$NON-NLS-1$
            .booleanProperty("validateAfterWrite", //$NON-NLS-1$
                "Passed through to the write: EDT validation after a successful removal " //$NON-NLS-1$
                    + "(default true).") //$NON-NLS-1$
            .booleanProperty("confirmFullReplace", //$NON-NLS-1$
                "Passed through to the write: has to be true when the method is more than half " //$NON-NLS-1$
                    + "the module, the same shrink guard write_module_source holds. " //$NON-NLS-1$
                    + "Default: false.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        String methodName = JsonUtils.extractStringArgument(params, "methodName"); //$NON-NLS-1$
        String mode = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
        if (mode == null || mode.isEmpty())
        {
            mode = "preview"; //$NON-NLS-1$
        }
        String token = JsonUtils.extractStringArgument(params, "token"); //$NON-NLS-1$
        boolean validateAfterWrite = JsonUtils.extractBooleanArgument(params, "validateAfterWrite", true); //$NON-NLS-1$
        boolean confirmFullReplace = JsonUtils.extractBooleanArgument(params, "confirmFullReplace", false); //$NON-NLS-1$

        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        if (modulePath == null || modulePath.isEmpty())
        {
            return ToolResult.error("modulePath is required").toJson(); //$NON-NLS-1$
        }
        if (methodName == null || methodName.isEmpty())
        {
            return ToolResult.error("methodName is required").toJson(); //$NON-NLS-1$
        }
        if (!"preview".equals(mode) && !"apply".equals(mode)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("mode must be 'preview' or 'apply'").toJson(); //$NON-NLS-1$
        }
        // The preset gate works by tool name, and this tool sits in the reading group the
        // write-blocking presets leave on - a reviewer under such a preset still wants the
        // preview. So the writing MODE is gated on the canonical writer the deletion goes
        // through, before anything is read or written. Without this, "Read-only changes
        // nothing" would stop being true through this tool.
        if ("apply".equals(mode)) //$NON-NLS-1$
        {
            for (String control : List.of("dryRun", "skipSyntaxCheck")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                if (params.containsKey(control))
                {
                    return ToolResult.error("remove_method does not accept the writer control '" //$NON-NLS-1$
                        + control + "'; its preview and syntax-check behavior is fixed. Nothing was removed.") //$NON-NLS-1$
                        .put("status", "refused").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            String forbidden = ToolGate.gateIfPresetDisabled("write_module_source"); //$NON-NLS-1$
            if (forbidden != null)
            {
                return ToolResult.error("mode=apply removes method text, and the active preset " //$NON-NLS-1$
                    + "does not allow writing. " + forbidden).toJson(); //$NON-NLS-1$
            }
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

        Outcome outcome = MethodRemovalPlans.plan(lines, methodName);
        if (!outcome.found())
        {
            return ToolResult.error(outcome.refusal()).put("methodName", methodName).toJson(); //$NON-NLS-1$
        }
        Plan plan = outcome.plan();

        if ("preview".equals(mode)) //$NON-NLS-1$
        {
            JsonObject preview = new JsonObject();
            preview.addProperty("success", true); //$NON-NLS-1$
            preview.addProperty("status", "preview"); //$NON-NLS-1$ //$NON-NLS-2$
            preview.addProperty("modulePath", resolvedPath); //$NON-NLS-1$
            preview.addProperty("methodName", methodName); //$NON-NLS-1$
            preview.addProperty("startLine", plan.startLine); //$NON-NLS-1$
            preview.addProperty("endLine", plan.endLine); //$NON-NLS-1$
            preview.addProperty("linesBefore", lines.size()); //$NON-NLS-1$
            preview.addProperty("spanText", MethodRemovalPlans.spanText(lines, plan)); //$NON-NLS-1$
            preview.addProperty("token", MethodRemovalPlans.snapshotToken(lines)); //$NON-NLS-1$
            preview.addProperty("note", "preview writes nothing; apply with this token deletes " //$NON-NLS-1$
                + "the span only if the module is still this exact snapshot"); //$NON-NLS-1$
            return preview.toString();
        }

        // --- apply ---
        if (token == null || token.isEmpty())
        {
            return ToolResult.error("apply needs the token the preview returned; nothing was " //$NON-NLS-1$
                + "removed").put("methodName", methodName).toJson(); //$NON-NLS-1$
        }
        String current = MethodRemovalPlans.snapshotToken(lines);
        if (!current.equals(token))
        {
            return ToolResult.error("the module has changed since the preview; nothing was " //$NON-NLS-1$
                + "removed. Preview again and apply with the fresh token.") //$NON-NLS-1$
                .put("methodName", methodName).toJson(); //$NON-NLS-1$
        }

        // Core writer behavior is fixed here. Other arguments are provider-owned options: the
        // provider's documented check(before, after, options) extension point still receives them.
        // The expected result is snapshotted before the write: IModuleSource.lines() is allowed to
        // answer with a list the provider itself owns and rewrites in place, so a snapshot taken
        // after the write could describe the edit instead of what preceded it.
        List<String> snapshot = new ArrayList<>(lines);
        Map<String, String> write = writeRequest(params, projectName, resolvedPath, plan,
            MethodRemovalPlans.spanText(lines, plan), validateAfterWrite, confirmFullReplace);
        String applied = new ModuleSourceWriter().execute(write);
        WriteOutcome writeOutcome = classifyWriteAnswer(applied);
        if (writeOutcome == WriteOutcome.REFUSED)
        {
            return applyResult(false, "refused", applied, resolvedPath, methodName, plan, applied) //$NON-NLS-1$
                .toJson();
        }
        if (writeOutcome != WriteOutcome.EXECUTED)
        {
            String error = writeOutcome == WriteOutcome.PREVIEW
                ? "the writer returned a preview instead of an executed removal; the outcome is unconfirmed" //$NON-NLS-1$
                : "the writer did not confirm an executed removal; the module may be unchanged or partially changed"; //$NON-NLS-1$
            return applyResult(false, "unknown", error, resolvedPath, methodName, plan, applied) //$NON-NLS-1$
                .toJson();
        }

        // Only an exact fresh read of the planned post-edit text confirms removal. A writer success
        // alone cannot distinguish a no-op, a wrong edit or a failed readback from the requested edit.
        List<String> remaining;
        try
        {
            remaining = selection.lines();
        }
        catch (Exception e)
        {
            return applyResult(false, "unknown", //$NON-NLS-1$
                "the writer reported an executed removal, but the module could not be read back", //$NON-NLS-1$
                resolvedPath, methodName, plan, applied).toJson();
        }
        if (remaining == null)
        {
            return applyResult(false, "unknown", //$NON-NLS-1$
                "the writer reported an executed removal, but the module read back no text", //$NON-NLS-1$
                resolvedPath, methodName, plan, applied).toJson();
        }
        List<String> expected = new ArrayList<>(snapshot);
        expected.subList(plan.startLine - 1, plan.endLine).clear();
        boolean confirmed = remaining.equals(expected);
        ToolResult result = applyResult(confirmed, confirmed ? "removed" : "unknown", //$NON-NLS-1$ //$NON-NLS-2$
            confirmed ? null
                : "the fresh module text does not match the planned post-removal snapshot", //$NON-NLS-1$
            resolvedPath, methodName, plan, applied);
        result.put("remainingLines", remaining.size()); //$NON-NLS-1$
        // The name is compared whole: after removing Foo, a surviving FooBar must not read as Foo.
        result.put("methodStillThere", remaining.stream() //$NON-NLS-1$
            .anyMatch(line -> declaresMethod(line, methodName)));
        return result.toJson();
    }

    /**
     * Builds the one writer request this tool supports. Unknown keys are not writer controls: they
     * are retained for the provider-owned options contract of {@code IModuleSource.check}.
     */
    static Map<String, String> writeRequest(Map<String, String> params, String projectName,
        String modulePath, Plan plan, String expectedText, boolean validateAfterWrite,
        boolean confirmFullReplace)
    {
        Map<String, String> write = new HashMap<>(params);
        write.keySet().removeAll(CORE_WRITER_KEYS);
        write.put("projectName", projectName); //$NON-NLS-1$
        write.put("modulePath", modulePath); //$NON-NLS-1$
        write.put("mode", ModuleSourceWriter.MODE_DELETE_LINES); //$NON-NLS-1$
        write.put("lineFrom", String.valueOf(plan.startLine)); //$NON-NLS-1$
        write.put("lineTo", String.valueOf(plan.endLine)); //$NON-NLS-1$
        write.put("expectedText", expectedText); //$NON-NLS-1$
        write.put("validateAfterWrite", String.valueOf(validateAfterWrite)); //$NON-NLS-1$
        write.put("confirmFullReplace", String.valueOf(confirmFullReplace)); //$NON-NLS-1$
        return write;
    }

    /** Classifies only the writer's documented contracts; anything else leaves the effect unknown. */
    static WriteOutcome classifyWriteAnswer(String answer)
    {
        if (answer == null || answer.startsWith("Failed while writing the file:")) //$NON-NLS-1$
        {
            return WriteOutcome.FAILED;
        }
        if (answer.startsWith("Error:")) //$NON-NLS-1$
        {
            return WriteOutcome.REFUSED;
        }
        Map<String, String> fields = writerFields(answer);
        if (!ModuleSourceWriter.NAME.equals(fields.get("tool"))) //$NON-NLS-1$
        {
            return WriteOutcome.FAILED;
        }
        String status = fields.get("status"); //$NON-NLS-1$
        if ("error".equals(status)) //$NON-NLS-1$
        {
            return WriteOutcome.REFUSED;
        }
        if ("preview".equals(status)) //$NON-NLS-1$
        {
            return WriteOutcome.PREVIEW;
        }
        if ("success".equals(status) //$NON-NLS-1$
            && ModuleSourceWriter.MODE_DELETE_LINES.equals(fields.get("mode")) //$NON-NLS-1$
            && "passed".equals(fields.get("syntaxCheck"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return WriteOutcome.EXECUTED;
        }
        return WriteOutcome.FAILED;
    }

    /** Reads the simple key/value front matter without accepting status text from the body. */
    private static Map<String, String> writerFields(String answer)
    {
        Map<String, String> fields = new HashMap<>();
        boolean fenced = answer.startsWith("---"); //$NON-NLS-1$
        boolean opened = false;
        for (String line : answer.split("\\R")) //$NON-NLS-1$
        {
            if ("---".equals(line)) //$NON-NLS-1$
            {
                if (fenced && opened)
                {
                    break;
                }
                opened = true;
                continue;
            }
            if (line.isEmpty())
            {
                break;
            }
            int colon = line.indexOf(':');
            if (colon > 0)
            {
                fields.put(line.substring(0, colon), line.substring(colon + 1).trim());
            }
        }
        return fields;
    }

    /** The common apply answer, with refusal and unconfirmed outcomes kept distinct from removal. */
    private static ToolResult applyResult(boolean confirmed, String status, String error,
        String modulePath, String methodName, Plan plan, String writeAnswer)
    {
        return (confirmed ? ToolResult.success() : ToolResult.error(error))
            .put("status", status) //$NON-NLS-1$
            .put("modulePath", modulePath) //$NON-NLS-1$
            .put("methodName", methodName) //$NON-NLS-1$
            .put("startLine", plan.startLine) //$NON-NLS-1$
            .put("endLine", plan.endLine) //$NON-NLS-1$
            .put("writeAnswer", writeAnswer); //$NON-NLS-1$
    }

    /**
     * Whether one remaining line declares a method of exactly this name.
     *
     * @param line the line as the fresh read holds it
     * @param methodName the method that was removed
     * @return true only when a header on the line declares that very name
     */
    private static boolean declaresMethod(String line, String methodName)
    {
        java.util.regex.Matcher matcher = BslModuleAccess.METHOD_START_PATTERN.matcher(line);
        return matcher.find() && matcher.group(1) != null
            && matcher.group(1).equalsIgnoreCase(methodName);
    }
}
