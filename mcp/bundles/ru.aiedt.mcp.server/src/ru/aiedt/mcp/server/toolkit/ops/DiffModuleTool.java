/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Path;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.YamlFrontMatter;
import ru.aiedt.mcp.server.support.GitDiffUtils;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.PreviousRevision;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.modules.IModuleSource;
import ru.aiedt.mcp.server.support.modules.ModuleSources;

/**
 * Tool for comparing BSL module with its previous revision.
 * Shows what changed: added/modified/removed methods and line-level diff.
 * Modes: summary (method-level overview), unified (git diff format), methods (per-method diff).
 * Compares against HEAD of the file that holds the module, a module a provider holds without a
 * file of its own against a revision of its container, and names the outcome when there is
 * nothing to compare with.
 */
public class DiffModuleTool implements IMcpTool
{
    public static final String NAME = "diff_module"; //$NON-NLS-1$

    private static final String MODE_SUMMARY = "summary"; //$NON-NLS-1$
    private static final String MODE_UNIFIED = "unified"; //$NON-NLS-1$
    private static final String MODE_METHODS = "methods"; //$NON-NLS-1$

    /** LCS diff threshold - above this, use simple line-by-line comparison */
    private static final int LCS_THRESHOLD = 3000;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Compare BSL module with its previous revision: HEAD of the file that holds it, " + //$NON-NLS-1$
            "else Eclipse's local history. " + //$NON-NLS-1$
            "Shows what changed: added/modified/removed methods and line-by-line diff. " + //$NON-NLS-1$
            "Modes: summary (method-level overview, default), " + //$NON-NLS-1$
            "unified (full diff in unified/git diff format), " + //$NON-NLS-1$
            "methods (individual diff per modified method). " + //$NON-NLS-1$
            "A module held by a provider without a file of its own is compared against a revision " + //$NON-NLS-1$
            "of its container. " + //$NON-NLS-1$
            "When no previous revision can be read - no repository, no commits, an unreadable " + //$NON-NLS-1$
            "local history, or a provider that does not read them - the answer names the outcome " + //$NON-NLS-1$
            "and reports no changes; only a " + //$NON-NLS-1$
            "module the revision does not hold is reported as new. " + //$NON-NLS-1$
            "Specify modulePath or objectName + moduleType."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "Name of the EDT project to work in", true) //$NON-NLS-1$
            .stringProperty("modulePath", //$NON-NLS-1$
                "Path to module from src/ folder, e.g. " + //$NON-NLS-1$
                "'Documents/MyDoc/ObjectModule.bsl' or " + //$NON-NLS-1$
                "'CommonModules/MyModule/Module.bsl'; also accepts a module FQN like " + //$NON-NLS-1$
                "'CommonModule.MyModule' / 'Catalog.Products.ManagerModule'. " + //$NON-NLS-1$
                "Alternatively, supply objectName + moduleType.") //$NON-NLS-1$
            .stringProperty("objectName", //$NON-NLS-1$
                "The complete object name, e.g. 'Document.MyDoc', " + //$NON-NLS-1$
                "'DataProcessor.MyProcessor'. " + //$NON-NLS-1$
                "Russian names are also accepted (e.g. 'Документ.МойДок'). " + //$NON-NLS-1$
                "Alternative to modulePath.") //$NON-NLS-1$
            .stringProperty("moduleType", //$NON-NLS-1$
                "Type of module (paired with objectName): ObjectModule (default), " + //$NON-NLS-1$
                "ManagerModule, FormModule, CommandModule, RecordSetModule.") //$NON-NLS-1$
            .stringProperty("mode", //$NON-NLS-1$
                "Diff mode: 'summary' (method-level overview, default), " + //$NON-NLS-1$
                "'unified' (full diff in unified/git diff format), " + //$NON-NLS-1$
                "'methods' (individual diff per modified method).") //$NON-NLS-1$
            .integerProperty("contextLines", //$NON-NLS-1$
                "Number of context lines around changes for unified mode (default: 3)") //$NON-NLS-1$
            .stringProperty("formName", //$NON-NLS-1$
                "Name of the form, required when moduleType=FormModule " + //$NON-NLS-1$
                "(e.g. 'ItemForm').") //$NON-NLS-1$
            .stringProperty("commandName", //$NON-NLS-1$
                "Name of the command, required when moduleType=CommandModule " + //$NON-NLS-1$
                "(e.g. 'FillByTemplate').") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        if (modulePath != null && !modulePath.isEmpty())
        {
            String safeName = modulePath.replace("/", "-").replace("\\", "-").toLowerCase(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            return "diff-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "diff-module.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // 1. Extract parameters
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        String objectName = JsonUtils.extractStringArgument(params, "objectName"); //$NON-NLS-1$
        String moduleType = JsonUtils.extractStringArgument(params, "moduleType"); //$NON-NLS-1$
        String mode = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
        String formName = JsonUtils.extractStringArgument(params, "formName"); //$NON-NLS-1$
        String commandName = JsonUtils.extractStringArgument(params, "commandName"); //$NON-NLS-1$
        int contextLines = JsonUtils.extractIntArgument(params, "contextLines", 3); //$NON-NLS-1$

        // 2. Reject calls that are missing what they need
        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName is required"; //$NON-NLS-1$
        }

        // Default mode
        if (mode == null || mode.isEmpty())
        {
            mode = MODE_SUMMARY;
        }

        // Validate mode
        if (!MODE_SUMMARY.equals(mode) && !MODE_UNIFIED.equals(mode) && !MODE_METHODS.equals(mode))
        {
            return "Error: invalid mode '" + mode + "'. " + //$NON-NLS-1$ //$NON-NLS-2$
                "Allowed: summary, unified, methods"; //$NON-NLS-1$
        }

        // 3. Resolve modulePath
        if (modulePath == null || modulePath.isEmpty())
        {
            if (objectName == null || objectName.isEmpty())
            {
                return "Error: " + TextSuggest.missingParam("either modulePath or objectName", //$NON-NLS-1$ //$NON-NLS-2$
                    "modulePath='CommonModules/MyModule/Module.bsl' or objectName='Document.MyDoc'"); //$NON-NLS-1$
            }
            String resolved = resolveModulePath(objectName, moduleType, formName, commandName);
            if (resolved.startsWith("Error:")) //$NON-NLS-1$
            {
                return resolved;
            }
            modulePath = resolved;
        }

        // A caller who already passed a path gets it judged here, before the workspace is touched:
        // a traversal attempt has to be refused whether or not the named project happens to exist,
        // and a project error would otherwise be the only thing such a call ever heard back.
        if (modulePath.indexOf('/') >= 0 || modulePath.indexOf('\\') >= 0)
        {
            String unusable = rejectUnusableModulePath(modulePath);
            if (unusable != null)
            {
                return unusable;
            }
        }

        // 4. Validate project (needed for FQN resolution below)
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (project == null || !project.exists())
        {
            return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$
        }

        // Resolve modulePath: accept both a path from src/ and a module FQN (e.g. CommonModule.MyModule).
        // Done before the .bsl check below so an FQN like 'Catalog.Products.ManagerModule' is accepted.
        BslModuleAccess.ModulePathResolution resolution = BslModuleAccess.resolveModulePath(project, modulePath);
        if (!resolution.isResolved())
        {
            return resolution.getHint();
        }
        modulePath = resolution.getPath();

        String unusable = rejectUnusableModulePath(modulePath);
        if (unusable != null)
        {
            return unusable;
        }

        // 5. Resolve the module: a file of its own, or a module a provider holds without one
        IFile file = project.getFile(new Path("src").append(modulePath)); //$NON-NLS-1$
        IModuleSource provided = file.exists() ? null : ModuleSources.locate(project, modulePath);
        if (!file.exists() && provided == null)
        {
            return "Error: File not found: src/" + modulePath; //$NON-NLS-1$
        }

        try
        {
            // 6. Read the current text: from the provider when it holds the module, from the file
            // otherwise. A file is lines with the terminators dropped, joined with a line feed.
            List<String> currentLines = provided != null
                ? provided.lines() : BslModuleAccess.readFileLines(file);
            String currentContent = String.join("\n", currentLines); //$NON-NLS-1$

            // 7. Get the previous revision: HEAD of the file, or of the container when a provider
            // holds the module, else local history. An ordinary file's local history is read as
            // lines too; a provider keeps the container bytes and finds its own lines in them.
            PreviousRevision previous = provided != null
                ? previousOfProvided(project, provided)
                : GitDiffUtils.previousRevision(file, project);

            // 8. Nothing to compare with. A module the revision does not hold is new; every other
            // outcome is named, because reporting it as a new file would invent a fact.
            if (!previous.isFound())
            {
                if (previous.outcome() == PreviousRevision.Outcome.NOT_IN_HEAD)
                {
                    return buildNewFileResponse(projectName, modulePath, provided,
                        currentLines, currentContent);
                }
                return buildNoPreviousResponse(projectName, modulePath, provided, previous,
                    currentLines.size());
            }

            String previousContent = previousText(previous, provided == null);

            // 9. Handle identical content
            if (currentContent.equals(previousContent))
            {
                YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
                    .put("previousRevision", previous.label()) //$NON-NLS-1$
                    .put("mode", mode) //$NON-NLS-1$
                    .put("hasChanges", false); //$NON-NLS-1$

                return fm.wrapContent(
                    "## Module Diff: " + modulePath + "\n\n" + //$NON-NLS-1$ //$NON-NLS-2$
                    "No changes detected. Module is identical to the previous revision (" //$NON-NLS-1$
                        + previous.label() + ").\n"); //$NON-NLS-1$
            }

            // 10. Compute diff based on mode
            String[] previousLines = previousContent.split("\n", -1); //$NON-NLS-1$

            switch (mode)
            {
                case MODE_SUMMARY:
                    return buildSummaryDiff(projectName, modulePath, provided, previous,
                        previousContent, currentContent, previousLines, currentLines);

                case MODE_UNIFIED:
                    return buildUnifiedDiff(projectName, modulePath, provided, previous,
                        previousLines, currentLines.toArray(new String[0]), contextLines);

                case MODE_METHODS:
                    return buildMethodsDiff(projectName, modulePath, provided, previous,
                        previousContent, currentContent, previousLines, currentLines);

                default:
                    return buildSummaryDiff(projectName, modulePath, provided, previous,
                        previousContent, currentContent, previousLines, currentLines);
            }
        }
        catch (Exception e)
        {
            Activator.logError("Diff failed for module: " + modulePath, e); //$NON-NLS-1$
            return "Error: Diff failed: " + e.getMessage(); //$NON-NLS-1$
        }
    }

    /**
     * The previous text the comparison uses.
     * <p>
     * A provider's lines are already the module, decoded by the provider from the container bytes.
     * An ordinary file compared with local history is read as lines joined with a line feed, the
     * same shape as its current text. HEAD of an ordinary file stays the revision's own text.
     * </p>
     *
     * @param previous the revision that was found
     * @param ordinaryFile {@code true} when the module has a file of its own
     * @return the previous text
     */
    private static String previousText(PreviousRevision previous, boolean ordinaryFile)
    {
        if (ordinaryFile && previous.origin() == PreviousRevision.Origin.LOCAL_HISTORY)
        {
            return GitDiffUtils.localHistoryText(previous.bytes());
        }
        return previous.text();
    }

    /**
     * The previous revision of a module a provider holds without a file of its own.
     * <p>
     * HEAD holds the text of the file that carries the module, not the module itself, so the
     * container is read out of its previous revision first and the provider then finds its own
     * module inside those bytes. A provider that does not read previous revisions, one whose
     * module is not in that revision, and one that cannot parse it are three different answers.
     * </p>
     *
     * @param project the containing project
     * @param provided the module source
     * @return the revision and what came of looking for it; never {@code null}
     */
    private static PreviousRevision previousOfProvided(IProject project, IModuleSource provided)
    {
        String container = provided.containerPath();
        if (container == null)
        {
            return PreviousRevision.missing(PreviousRevision.Outcome.NO_CONTAINER, null);
        }
        PreviousRevision ofContainer = GitDiffUtils.previousRevision(
            project.getFile(new Path("src").append(container)), project); //$NON-NLS-1$
        if (!ofContainer.isFound())
        {
            return PreviousRevision.missing(ofContainer.outcome(), "container src/" + container //$NON-NLS-1$
                + (ofContainer.note() == null ? "" : ": " + ofContainer.note())); //$NON-NLS-1$ //$NON-NLS-2$
        }
        try
        {
            List<String> lines = provided.linesIn(ofContainer.bytes());
            if (lines == null)
            {
                return PreviousRevision.missing(PreviousRevision.Outcome.NOT_IN_HEAD,
                    "container src/" + container + " at " + ofContainer.label() //$NON-NLS-1$ //$NON-NLS-2$
                        + " holds no such module"); //$NON-NLS-1$
            }
            return PreviousRevision.found(String.join("\n", lines).getBytes(StandardCharsets.UTF_8), //$NON-NLS-1$
                ofContainer.origin(), "the module as src/" + container + " held it at " //$NON-NLS-1$ //$NON-NLS-2$
                    + ofContainer.label());
        }
        catch (UnsupportedOperationException e)
        {
            return PreviousRevision.missing(PreviousRevision.Outcome.PROVIDER_UNSUPPORTED,
                provided.kind());
        }
        catch (IOException e)
        {
            return PreviousRevision.missing(PreviousRevision.Outcome.READ_ERROR,
                "parsing the previous revision of src/" + container + " failed: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * The fields every answer carries: what was compared, where its text lives, and - when there is
     * one - which revision it was compared with.
     * <p>
     * A provided module answers with the fields every answer about it carries: the interface
     * requires them of any answer naming the module, so the modes here are not a place to leave
     * them out.
     * </p>
     */
    private static YamlFrontMatter frontMatter(String projectName, String modulePath,
        IModuleSource provided)
    {
        YamlFrontMatter fm = YamlFrontMatter.create()
            .put("tool", NAME) //$NON-NLS-1$
            .put("projectName", projectName) //$NON-NLS-1$
            .put("modulePath", modulePath); //$NON-NLS-1$
        if (provided != null)
        {
            fm.put("source", provided.source()); //$NON-NLS-1$
            if (provided.containerPath() != null)
            {
                fm.put("container", provided.containerPath()); //$NON-NLS-1$
            }
            for (Map.Entry<String, String> field : provided.answerFields().entrySet())
            {
                fm.put(field.getKey(), field.getValue());
            }
        }
        return fm;
    }

    // -- = --
    // Module path resolution (same logic as ModuleSourceWriter)
    // -- = --

    /**
     * Refuses a module path this tool cannot work with.
     * <p>
     * Applied twice: to a path the caller supplied, before the workspace is consulted, and again to
     * a path resolved from an FQN.
     * </p>
     *
     * @param path the src-relative module path
     * @return the refusal to hand back, or <code>null</code> when the path is usable
     */
    private static String rejectUnusableModulePath(String path)
    {
        if (path.contains("..")) //$NON-NLS-1$
        {
            return "Error: modulePath must not contain '..'"; //$NON-NLS-1$
        }
        if (!path.endsWith(".bsl")) //$NON-NLS-1$
        {
            return "Error: only .bsl module files can be compared"; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Turns an object plus a module kind into the path of that module under src/.
     */
    private String resolveModulePath(String objectName, String moduleType,
        String formName, String commandName)
    {
        int dotIndex = objectName.indexOf('.');
        if (dotIndex <= 0 || dotIndex >= objectName.length() - 1)
        {
            return "Error: objectName must follow the format 'Type.Name' " + //$NON-NLS-1$
                "for example Document.Invoice or CommonModule.Billing"; //$NON-NLS-1$
        }

        String typePart = objectName.substring(0, dotIndex);
        String namePart = objectName.substring(dotIndex + 1);

        String englishType = MetadataTypeCatalog.toEnglishSingular(typePart);
        if (englishType == null)
        {
            return "Error: unknown metadata type: " + typePart; //$NON-NLS-1$
        }

        String dirName = MetadataTypeCatalog.getDirectoryName(typePart);
        if (dirName == null)
        {
            return "Error: metadata type '" + typePart + "' carries no src folder"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (moduleType == null || moduleType.isEmpty())
        {
            if ("CommonModule".equals(englishType) //$NON-NLS-1$
                || "CommonForm".equals(englishType) //$NON-NLS-1$
                || "WebService".equals(englishType) //$NON-NLS-1$
                || "HTTPService".equals(englishType)) //$NON-NLS-1$
            {
                moduleType = "Module"; //$NON-NLS-1$
            }
            else if ("CommonCommand".equals(englishType)) //$NON-NLS-1$
            {
                moduleType = "CommandModule"; //$NON-NLS-1$
            }
            else
            {
                moduleType = "ObjectModule"; //$NON-NLS-1$
            }
        }

        switch (moduleType)
        {
            case "Module": //$NON-NLS-1$
                return dirName + "/" + namePart + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

            case "ObjectModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/ObjectModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

            case "ManagerModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/ManagerModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

            case "RecordSetModule": //$NON-NLS-1$
                return dirName + "/" + namePart + "/RecordSetModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

            case "FormModule": //$NON-NLS-1$
                if ("CommonForm".equals(englishType)) //$NON-NLS-1$
                {
                    return dirName + "/" + namePart + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (formName == null || formName.isEmpty())
                {
                    return "Error: formName must be provided when moduleType=FormModule"; //$NON-NLS-1$
                }
                return dirName + "/" + namePart + "/Forms/" + formName + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            case "CommandModule": //$NON-NLS-1$
                if ("CommonCommand".equals(englishType)) //$NON-NLS-1$
                {
                    return dirName + "/" + namePart + "/CommandModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (commandName == null || commandName.isEmpty())
                {
                    return "Error: commandName must be provided when moduleType=CommandModule"; //$NON-NLS-1$
                }
                return dirName + "/" + namePart + "/Commands/" + commandName + "/CommandModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            default:
                return "Error: unknown moduleType: " + moduleType + //$NON-NLS-1$
                    ". Allowed: ObjectModule, ManagerModule, FormModule, " + //$NON-NLS-1$
                    "CommandModule, RecordSetModule, Module"; //$NON-NLS-1$
        }
    }

    // -- = --
    // New file response
    // -- = --

    private String buildNewFileResponse(String projectName, String modulePath,
        IModuleSource provided, List<String> currentLines, String currentContent)
    {
        List<MethodInfo> methods = parseMethods(currentContent);

        YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
            .put("isNewFile", true) //$NON-NLS-1$
            .put("currentLines", currentLines.size()) //$NON-NLS-1$
            .put("addedMethodCount", methods.size()); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append("## Module Diff: ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append(provided != null
            ? "Module is new (the container's previous revision holds no such module). " //$NON-NLS-1$
                + "All content is new.\n\n" //$NON-NLS-1$
            : "File is new (no previous version in VCS). All content is new.\n\n"); //$NON-NLS-1$

        if (!methods.isEmpty())
        {
            body.append("### Methods (").append(methods.size()).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            body.append("| Method | Type | Line | Export |\n"); //$NON-NLS-1$
            body.append("|--------|------|------|--------|\n"); //$NON-NLS-1$
            for (MethodInfo mi : methods)
            {
                body.append("| ").append(MarkdownContainment.data(mi.name)) //$NON-NLS-1$
                    .append(" | ").append(mi.type) //$NON-NLS-1$
                    .append(" | ").append(mi.startLine) //$NON-NLS-1$
                    .append(" | ").append(mi.isExport ? "Yes" : "No") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    .append(" |\n"); //$NON-NLS-1$
            }
        }

        return fm.wrapContent(body.toString());
    }

    // -- = --
    // Nothing to compare with
    // -- = --

    /**
     * An answer for a module whose previous revision could not be read: the outcome is named and
     * the answer says there is nothing to compare with.
     * <p>
     * Not a new-file answer: no comparison was made, so the answer neither claims changes nor
     * claims there are none. The current text is still described, so a caller that wanted to know
     * the module's size is not left with nothing.
     * </p>
     *
     * @param projectName the project
     * @param modulePath the src-relative module path
     * @param provided the provider that holds the module, or {@code null} for a file
     * @param previous the revision lookup that found nothing
     * @param currentLineCount how many lines the module has now
     * @return the answer
     */
    private String buildNoPreviousResponse(String projectName, String modulePath,
        IModuleSource provided, PreviousRevision previous, int currentLineCount)
    {
        YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
            .put("outcome", previous.outcome().name()) //$NON-NLS-1$
            .put("currentLines", currentLineCount); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append("## Module Diff: ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append("Nothing to compare with: ").append(previous.explanation()).append(".\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        body.append("No comparison was made; the module is not reported as new. " //$NON-NLS-1$
            + "Its current text is ").append(currentLineCount).append(" lines.\n"); //$NON-NLS-1$ //$NON-NLS-2$
        return fm.wrapContent(body.toString());
    }

    // -- = --
    // Summary diff
    // -- = --

    private String buildSummaryDiff(String projectName, String modulePath,
        IModuleSource provided, PreviousRevision previous,
        String previousContent, String currentContent,
        String[] previousLines, List<String> currentLines)
    {
        List<MethodInfo> oldMethods = parseMethods(previousContent);
        List<MethodInfo> newMethods = parseMethods(currentContent);

        // Added methods: in new but not in old
        List<MethodInfo> addedMethods = new ArrayList<>();
        for (MethodInfo nm : newMethods)
        {
            if (!containsMethod(oldMethods, nm.name))
            {
                addedMethods.add(nm);
            }
        }

        // Removed methods: in old but not in new
        List<MethodInfo> removedMethods = new ArrayList<>();
        for (MethodInfo om : oldMethods)
        {
            if (!containsMethod(newMethods, om.name))
            {
                removedMethods.add(om);
            }
        }

        // Modified methods: in both but body differs
        List<MethodModification> modifiedMethods = new ArrayList<>();
        for (MethodInfo nm : newMethods)
        {
            MethodInfo om = findMethod(oldMethods, nm.name);
            if (om != null && !nm.body.equals(om.body))
            {
                MethodModification mod = new MethodModification();
                mod.name = nm.name;
                mod.type = nm.type;
                mod.currentLine = nm.startLine;
                mod.previousLineCount = om.endLine - om.startLine + 1;
                mod.currentLineCount = nm.endLine - nm.startLine + 1;
                mod.lineDelta = mod.currentLineCount - mod.previousLineCount;
                modifiedMethods.add(mod);
            }
        }

        int unchangedCount = newMethods.size() - addedMethods.size() - modifiedMethods.size();
        boolean hasChanges = !addedMethods.isEmpty() || !removedMethods.isEmpty()
            || !modifiedMethods.isEmpty() || !previousContent.equals(currentContent);

        YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
            .put("previousRevision", previous.label()) //$NON-NLS-1$
            .put("mode", MODE_SUMMARY) //$NON-NLS-1$
            .put("hasChanges", hasChanges) //$NON-NLS-1$
            .put("previousLines", previousLines.length) //$NON-NLS-1$
            .put("currentLines", currentLines.size()) //$NON-NLS-1$
            .put("addedMethodCount", addedMethods.size()) //$NON-NLS-1$
            .put("removedMethodCount", removedMethods.size()) //$NON-NLS-1$
            .put("modifiedMethodCount", modifiedMethods.size()) //$NON-NLS-1$
            .put("unchangedMethodCount", unchangedCount); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append("## Module Diff: ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        // Added methods
        body.append("### Added Methods (").append(addedMethods.size()).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!addedMethods.isEmpty())
        {
            body.append("| Method | Type | Line | Lines |\n"); //$NON-NLS-1$
            body.append("|--------|------|------|-------|\n"); //$NON-NLS-1$
            for (MethodInfo mi : addedMethods)
            {
                body.append("| ").append(MarkdownContainment.data(mi.name)) //$NON-NLS-1$
                    .append(" | ").append(mi.type) //$NON-NLS-1$
                    .append(" | ").append(mi.startLine) //$NON-NLS-1$
                    .append(" | ").append(mi.endLine - mi.startLine + 1) //$NON-NLS-1$
                    .append(" |\n"); //$NON-NLS-1$
            }
            body.append("\n"); //$NON-NLS-1$
        }

        // Modified methods
        body.append("### Modified Methods (").append(modifiedMethods.size()).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!modifiedMethods.isEmpty())
        {
            body.append("| Method | Type | Line | Previous Lines | Current Lines | Delta |\n"); //$NON-NLS-1$
            body.append("|--------|------|------|----------------|---------------|-------|\n"); //$NON-NLS-1$
            for (MethodModification mm : modifiedMethods)
            {
                String delta = mm.lineDelta >= 0
                    ? "+" + mm.lineDelta //$NON-NLS-1$
                    : String.valueOf(mm.lineDelta);
                body.append("| ").append(MarkdownContainment.data(mm.name)) //$NON-NLS-1$
                    .append(" | ").append(mm.type) //$NON-NLS-1$
                    .append(" | ").append(mm.currentLine) //$NON-NLS-1$
                    .append(" | ").append(mm.previousLineCount) //$NON-NLS-1$
                    .append(" | ").append(mm.currentLineCount) //$NON-NLS-1$
                    .append(" | ").append(delta) //$NON-NLS-1$
                    .append(" |\n"); //$NON-NLS-1$
            }
            body.append("\n"); //$NON-NLS-1$
        }

        // Removed methods
        body.append("### Removed Methods (").append(removedMethods.size()).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!removedMethods.isEmpty())
        {
            body.append("| Method | Type | Lines |\n"); //$NON-NLS-1$
            body.append("|--------|------|-------|\n"); //$NON-NLS-1$
            for (MethodInfo mi : removedMethods)
            {
                body.append("| ").append(MarkdownContainment.data(mi.name)) //$NON-NLS-1$
                    .append(" | ").append(mi.type) //$NON-NLS-1$
                    .append(" | ").append(mi.endLine - mi.startLine + 1) //$NON-NLS-1$
                    .append(" |\n"); //$NON-NLS-1$
            }
            body.append("\n"); //$NON-NLS-1$
        }

        body.append("Unchanged methods: ").append(unchangedCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$

        // Check for changes outside methods
        if (addedMethods.isEmpty() && removedMethods.isEmpty() && modifiedMethods.isEmpty()
            && hasChanges)
        {
            body.append("\nChanges detected outside of methods ") //$NON-NLS-1$
                .append("(comments, regions, variable declarations, etc.)\n"); //$NON-NLS-1$
        }

        return fm.wrapContent(body.toString());
    }

    // -- = --
    // Unified diff
    // -- = --

    private String buildUnifiedDiff(String projectName, String modulePath,
        IModuleSource provided, PreviousRevision previous,
        String[] oldLines, String[] newLines, int contextLines)
    {
        List<DiffLine> diffLines = computeDiff(oldLines, newLines);
        List<List<DiffLine>> hunks = groupHunks(diffLines, contextLines);

        // Count total changes
        int totalAdded = 0;
        int totalRemoved = 0;
        for (DiffLine dl : diffLines)
        {
            if (dl.type == DiffLine.Type.ADDED)
            {
                totalAdded++;
            }
            else if (dl.type == DiffLine.Type.REMOVED)
            {
                totalRemoved++;
            }
        }

        boolean hasChanges = totalAdded > 0 || totalRemoved > 0;

        YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
            .put("previousRevision", previous.label()) //$NON-NLS-1$
            .put("mode", MODE_UNIFIED) //$NON-NLS-1$
            .put("hasChanges", hasChanges) //$NON-NLS-1$
            .put("previousLines", oldLines.length) //$NON-NLS-1$
            .put("currentLines", newLines.length) //$NON-NLS-1$
            .put("addedLines", totalAdded) //$NON-NLS-1$
            .put("removedLines", totalRemoved) //$NON-NLS-1$
            .put("hunkCount", hunks.size()); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append("## Module Diff: ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        for (int h = 0; h < hunks.size(); h++)
        {
            List<DiffLine> hunk = hunks.get(h);
            // Determine line ranges
            int oldStart = Integer.MAX_VALUE;
            int oldEnd = 0;
            int newStart = Integer.MAX_VALUE;
            int newEnd = 0;
            for (DiffLine dl : hunk)
            {
                if (dl.oldLineNum > 0)
                {
                    oldStart = Math.min(oldStart, dl.oldLineNum);
                    oldEnd = Math.max(oldEnd, dl.oldLineNum);
                }
                if (dl.newLineNum > 0)
                {
                    newStart = Math.min(newStart, dl.newLineNum);
                    newEnd = Math.max(newEnd, dl.newLineNum);
                }
            }

            body.append("### Hunk ").append(h + 1); //$NON-NLS-1$
            if (oldStart < Integer.MAX_VALUE && newStart < Integer.MAX_VALUE)
            {
                body.append(" (old ").append(oldStart).append("-").append(oldEnd) //$NON-NLS-1$ //$NON-NLS-2$
                    .append(", new ").append(newStart).append("-").append(newEnd).append(")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            StringBuilder hunkCode = new StringBuilder();
            for (DiffLine dl : hunk)
            {
                switch (dl.type)
                {
                    case EQUAL:
                        hunkCode.append(' ').append(dl.text).append('\n');
                        break;
                    case REMOVED:
                        hunkCode.append('-').append(dl.text).append('\n');
                        break;
                    case ADDED:
                        hunkCode.append('+').append(dl.text).append('\n');
                        break;
                }
            }
            body.append("\n\n").append(MarkdownContainment.fence("diff", hunkCode.toString())) //$NON-NLS-1$
                .append('\n');
        }

        return fm.wrapContent(body.toString());
    }

    /**
     * Groups a diff into hunks.
     * <p>
     * Two changes share a hunk when no more than twice {@code contextLines} equal lines stand
     * between them. A hunk is a contiguous run of the diff: every line from {@code contextLines}
     * before its first change to {@code contextLines} after its last one, so the lines between two
     * changes of one hunk are all shown and the hunk's line ranges count exactly its lines.
     * </p>
     *
     * @param diffLines the whole diff, in order
     * @param contextLines how many equal lines to show around a change; a negative value reads as 0,
     *        and a value past the diff's length as that length
     * @return the hunks, in order
     */
    static List<List<DiffLine>> groupHunks(List<DiffLine> diffLines, int contextLines)
    {
        int context = Math.min(Math.max(0, contextLines), diffLines.size());
        List<List<DiffLine>> hunks = new ArrayList<>();
        int start = -1;
        int lastChange = -1;
        for (int i = 0; i < diffLines.size(); i++)
        {
            if (diffLines.get(i).type == DiffLine.Type.EQUAL)
            {
                continue;
            }
            if (start >= 0 && i - lastChange - 1 > context * 2)
            {
                hunks.add(new ArrayList<>(
                    diffLines.subList(start, Math.min(diffLines.size(), lastChange + context + 1))));
                start = -1;
            }
            if (start < 0)
            {
                start = Math.max(0, i - context);
            }
            lastChange = i;
        }
        if (start >= 0)
        {
            hunks.add(new ArrayList<>(
                diffLines.subList(start, Math.min(diffLines.size(), lastChange + context + 1))));
        }
        return hunks;
    }

    // -- = --
    // Methods diff
    // -- = --

    private String buildMethodsDiff(String projectName, String modulePath,
        IModuleSource provided, PreviousRevision previous,
        String previousContent, String currentContent,
        String[] previousLines, List<String> currentLines)
    {
        List<MethodInfo> oldMethods = parseMethods(previousContent);
        List<MethodInfo> newMethods = parseMethods(currentContent);

        List<MethodDiff> diffs = new ArrayList<>();

        // Modified methods
        for (MethodInfo nm : newMethods)
        {
            MethodInfo om = findMethod(oldMethods, nm.name);
            if (om != null && !nm.body.equals(om.body))
            {
                String[] oldBody = om.body.split("\n", -1); //$NON-NLS-1$
                String[] newBody = nm.body.split("\n", -1); //$NON-NLS-1$
                List<DiffLine> bodyDiff = computeDiff(oldBody, newBody);

                MethodDiff md = new MethodDiff();
                md.name = nm.name;
                md.type = nm.type;
                md.status = "modified"; //$NON-NLS-1$
                md.currentLine = nm.startLine;
                md.diffLines = bodyDiff;
                diffs.add(md);
            }
        }

        // Added methods
        for (MethodInfo nm : newMethods)
        {
            if (!containsMethod(oldMethods, nm.name))
            {
                MethodDiff md = new MethodDiff();
                md.name = nm.name;
                md.type = nm.type;
                md.status = "added"; //$NON-NLS-1$
                md.currentLine = nm.startLine;
                md.lineCount = nm.endLine - nm.startLine + 1;
                md.isExport = nm.isExport;
                md.body = nm.body;
                diffs.add(md);
            }
        }

        // Removed methods
        for (MethodInfo om : oldMethods)
        {
            if (!containsMethod(newMethods, om.name))
            {
                MethodDiff md = new MethodDiff();
                md.name = om.name;
                md.type = om.type;
                md.status = "removed"; //$NON-NLS-1$
                md.lineCount = om.endLine - om.startLine + 1;
                md.body = om.body;
                diffs.add(md);
            }
        }

        boolean hasChanges = !diffs.isEmpty() || !previousContent.equals(currentContent);
        YamlFrontMatter fm = frontMatter(projectName, modulePath, provided)
            .put("previousRevision", previous.label()) //$NON-NLS-1$
            .put("mode", MODE_METHODS) //$NON-NLS-1$
            .put("hasChanges", hasChanges) //$NON-NLS-1$
            .put("totalChangedMethods", diffs.size()); //$NON-NLS-1$

        StringBuilder body = new StringBuilder();
        body.append("## Module Diff: ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (diffs.isEmpty() && hasChanges)
        {
            body.append("Changes detected outside of methods ") //$NON-NLS-1$
                .append("(comments, regions, variable declarations, etc.)\n"); //$NON-NLS-1$
        }
        else if (diffs.isEmpty())
        {
            body.append("No method-level changes detected.\n"); //$NON-NLS-1$
        }

        for (MethodDiff md : diffs)
        {
            body.append("### ").append(md.type).append(" ").append(MarkdownContainment.data(md.name)) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" (").append(md.status).append(")\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

            if ("modified".equals(md.status) && md.diffLines != null) //$NON-NLS-1$
            {
                int added = 0;
                int removed = 0;
                StringBuilder methodCode = new StringBuilder();
                for (DiffLine dl : md.diffLines)
                {
                    switch (dl.type)
                    {
                        case EQUAL:
                            methodCode.append(' ').append(dl.text).append('\n');
                            break;
                        case REMOVED:
                            methodCode.append('-').append(dl.text).append('\n');
                            removed++;
                            break;
                        case ADDED:
                            methodCode.append('+').append(dl.text).append('\n');
                            added++;
                            break;
                    }
                }
                body.append(MarkdownContainment.fence("diff", methodCode.toString())).append('\n'); //$NON-NLS-1$
                body.append("Added lines: ").append(added) //$NON-NLS-1$
                    .append(", Removed lines: ").append(removed).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if ("added".equals(md.status)) //$NON-NLS-1$
            {
                body.append("Line: ").append(md.currentLine) //$NON-NLS-1$
                    .append(", Lines: ").append(md.lineCount) //$NON-NLS-1$
                    .append(", Export: ").append(md.isExport ? "Yes" : "No") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    .append("\n\n"); //$NON-NLS-1$
                if (md.body != null)
                {
                    body.append(MarkdownContainment.fence("bsl", md.body)).append('\n'); //$NON-NLS-1$
                }
            }
            else if ("removed".equals(md.status)) //$NON-NLS-1$
            {
                body.append("Lines: ").append(md.lineCount).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                if (md.body != null)
                {
                    body.append(MarkdownContainment.fence("bsl", md.body)).append('\n'); //$NON-NLS-1$
                }
            }
        }

        return fm.wrapContent(body.toString());
    }

    // -- = --
    // Method parsing
    // -- = --

    /**
     * Parses methods from BSL source using regex patterns from BslModuleAccess.
     */
    private List<MethodInfo> parseMethods(String source)
    {
        List<MethodInfo> methods = new ArrayList<>();
        String[] lines = source.split("\n", -1); //$NON-NLS-1$

        MethodInfo current = null;
        StringBuilder bodyBuilder = new StringBuilder();

        for (int i = 0; i < lines.length; i++)
        {
            String line = lines[i];
            Matcher startMatcher = BslModuleAccess.METHOD_START_PATTERN.matcher(line);

            if (startMatcher.find())
            {
                current = new MethodInfo();
                current.name = startMatcher.group(1);
                // Determine type from keyword
                String lowerLine = line.toLowerCase();
                if (lowerLine.contains("function") || lowerLine.contains("\u0444\u0443\u043d\u043a\u0446\u0438\u044f")) //$NON-NLS-1$
                {
                    current.type = "Function"; //$NON-NLS-1$
                }
                else
                {
                    current.type = "Procedure"; //$NON-NLS-1$
                }
                current.startLine = i + 1;
                current.isExport = lowerLine.contains("export") //$NON-NLS-1$
                    || lowerLine.contains("\u044d\u043a\u0441\u043f\u043e\u0440\u0442"); //$NON-NLS-1$
                bodyBuilder = new StringBuilder();
                bodyBuilder.append(line).append("\n"); //$NON-NLS-1$
            }
            else if (current != null)
            {
                bodyBuilder.append(line).append("\n"); //$NON-NLS-1$
                if (BslModuleAccess.METHOD_END_PATTERN.matcher(line).find())
                {
                    current.endLine = i + 1;
                    current.body = bodyBuilder.toString();
                    methods.add(current);
                    current = null;
                }
            }
        }

        return methods;
    }

    // -- = --
    // Diff algorithm
    // -- = --

    /**
     * Computes line-level diff between old and new content.
     * Uses LCS-based algorithm for files under threshold, simple comparison for larger files.
     */
    static List<DiffLine> computeDiff(String[] oldLines, String[] newLines)
    {
        if (oldLines.length > LCS_THRESHOLD && newLines.length > LCS_THRESHOLD)
        {
            return computeSimpleDiff(oldLines, newLines);
        }

        // Standard LCS dynamic programming
        int m = oldLines.length;
        int n = newLines.length;
        int[][] dp = new int[m + 1][n + 1];

        for (int i = 1; i <= m; i++)
        {
            for (int j = 1; j <= n; j++)
            {
                if (oldLines[i - 1].equals(newLines[j - 1]))
                {
                    dp[i][j] = dp[i - 1][j - 1] + 1;
                }
                else
                {
                    dp[i][j] = Math.max(dp[i - 1][j], dp[i][j - 1]);
                }
            }
        }

        // Backtrack to produce diff lines
        List<DiffLine> reversed = new ArrayList<>();
        int i = m;
        int j = n;

        while (i > 0 || j > 0)
        {
            if (i > 0 && j > 0 && oldLines[i - 1].equals(newLines[j - 1]))
            {
                reversed.add(new DiffLine(DiffLine.Type.EQUAL, oldLines[i - 1], i, j));
                i--;
                j--;
            }
            else if (j > 0 && (i == 0 || dp[i][j - 1] >= dp[i - 1][j]))
            {
                reversed.add(new DiffLine(DiffLine.Type.ADDED, newLines[j - 1], -1, j));
                j--;
            }
            else if (i > 0)
            {
                reversed.add(new DiffLine(DiffLine.Type.REMOVED, oldLines[i - 1], i, -1));
                i--;
            }
        }

        // Reverse to get correct order
        List<DiffLine> result = new ArrayList<>(reversed.size());
        for (int k = reversed.size() - 1; k >= 0; k--)
        {
            result.add(reversed.get(k));
        }

        return result;
    }

    /**
     * Simple line-by-line comparison for very large files.
     * Falls back to comparing lines at same positions.
     */
    private static List<DiffLine> computeSimpleDiff(String[] oldLines, String[] newLines)
    {
        List<DiffLine> result = new ArrayList<>();
        int commonLen = Math.min(oldLines.length, newLines.length);

        for (int i = 0; i < commonLen; i++)
        {
            if (oldLines[i].equals(newLines[i]))
            {
                result.add(new DiffLine(DiffLine.Type.EQUAL, oldLines[i], i + 1, i + 1));
            }
            else
            {
                result.add(new DiffLine(DiffLine.Type.REMOVED, oldLines[i], i + 1, -1));
                result.add(new DiffLine(DiffLine.Type.ADDED, newLines[i], -1, i + 1));
            }
        }

        // Remaining old lines
        for (int i = commonLen; i < oldLines.length; i++)
        {
            result.add(new DiffLine(DiffLine.Type.REMOVED, oldLines[i], i + 1, -1));
        }

        // Remaining new lines
        for (int i = commonLen; i < newLines.length; i++)
        {
            result.add(new DiffLine(DiffLine.Type.ADDED, newLines[i], -1, i + 1));
        }

        return result;
    }

    // -- = --
    // Helper methods
    // -- = --

    private boolean containsMethod(List<MethodInfo> methods, String name)
    {
        return findMethod(methods, name) != null;
    }

    private MethodInfo findMethod(List<MethodInfo> methods, String name)
    {
        for (MethodInfo mi : methods)
        {
            if (mi.name.equalsIgnoreCase(name))
            {
                return mi;
            }
        }
        return null;
    }

    // -- = --
    // Inner classes
    // -- = --

    /**
     * Represents a single line in a diff result.
     */
    static class DiffLine
    {
        enum Type
        {
            EQUAL,
            ADDED,
            REMOVED
        }

        Type type;
        String text;
        int oldLineNum; // -1 if ADDED
        int newLineNum; // -1 if REMOVED

        DiffLine(Type type, String text, int oldLineNum, int newLineNum)
        {
            this.type = type;
            this.text = text;
            this.oldLineNum = oldLineNum;
            this.newLineNum = newLineNum;
        }
    }

    /**
     * Parsed method information.
     */
    private static class MethodInfo
    {
        String name;
        String type; // "Procedure" or "Function"
        int startLine;
        int endLine;
        boolean isExport;
        String body;
    }

    /**
     * Method modification info for summary mode.
     */
    private static class MethodModification
    {
        String name;
        String type;
        int currentLine;
        int previousLineCount;
        int currentLineCount;
        int lineDelta;
    }

    /**
     * Per-method diff info for methods mode.
     */
    private static class MethodDiff
    {
        String name;
        String type;
        String status; // "modified", "added", "removed"
        int currentLine;
        int lineCount;
        boolean isExport;
        String body;
        List<DiffLine> diffLines;
    }
}
