/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Path;

import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.ops.BslModuleAccess.ModulePathResolution;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.modules.IModuleSource;

/**
 * Serves a BSL module's text back to the agent, either whole or a chosen line span, with each line
 * carried behind its own number.
 * <p>
 * There is no model here: the text comes from the one line sequence {@link ModuleTextSelection}
 * selects - a registered module provider first, then an open editor's unsaved buffer, then the file
 * on disk. A provider or editor answer names its origin in a note; a disk answer carries none, as
 * before. The tool answers even for a module whose Xtext model is not built. The
 * line-number prefix on every fenced line is what sets this reader apart from the method readers,
 * which fence the raw source untouched; keep it, an agent that asked for a range reads the numbers
 * back to orient itself.
 * </p>
 */
public class ModuleSourceReader
    implements IMcpTool
{
    /** The hard ceiling on how many lines one call will return. */
    private static final int MAX_LINES = 5000;

    @Override
    public String getName()
    {
        return "read_module_source"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Read the source of a BSL module from an EDT project, with line numbers attached. " //$NON-NLS-1$
            + "Reads the whole file or just a line range; capped at 5000 lines per call."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("modulePath", //$NON-NLS-1$
                "Path under src/, e.g. 'CommonModules/MyModule/Module.bsl' or " //$NON-NLS-1$
                    + "'Documents/SalesOrder/ObjectModule.bsl'; a module FQN such as " //$NON-NLS-1$
                    + "'CommonModule.MyModule' / 'Catalog.Products.ManagerModule' also works (required)", true) //$NON-NLS-1$
            .integerProperty("startLine", //$NON-NLS-1$
                "First line to read (1-based, inclusive). Omit to start from the top.") //$NON-NLS-1$
            .integerProperty("endLine", //$NON-NLS-1$
                "Last line to read (1-based, inclusive). Omit to read through the end.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        if (modulePath == null || modulePath.isEmpty())
        {
            return "module-source.md"; //$NON-NLS-1$
        }
        return "source-" + modulePath.replace('/', '-').replace('\\', '-').toLowerCase() + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String modulePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        int startLine = JsonUtils.extractIntArgument(params, "startLine", -1); //$NON-NLS-1$
        int endLine = JsonUtils.extractIntArgument(params, "endLine", -1); //$NON-NLS-1$

        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName parameter is required"; //$NON-NLS-1$
        }
        if (modulePath == null || modulePath.isEmpty())
        {
            return "Error: modulePath parameter is required, e.g. 'CommonModules/MyModule/Module.bsl'"; //$NON-NLS-1$
        }

        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (project == null || !project.exists())
        {
            return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$
        }

        ModulePathResolution resolution = BslModuleAccess.resolveModulePath(project, modulePath);
        if (!resolution.isResolved())
        {
            return resolution.getHint();
        }
        modulePath = resolution.getPath();

        IFile file = project.getFile(new Path("src").append(modulePath)); //$NON-NLS-1$
        ModuleTextSelection selection = ModuleTextSelection.select(project, modulePath, file);
        if (selection.isAbsent())
        {
            // A path that spells the kind rather than its folder is the common near-miss, and the
            // miss is told where the kind's module actually lives.
            String canonical = BslModuleAccess.canonicalModulePathOf(modulePath);
            return "Error: no such file: src/" + MarkdownContainment.data(modulePath) //$NON-NLS-1$
                + ". Expected a path like 'CommonModules/ModuleName/Module.bsl' or " //$NON-NLS-1$
                + "'Documents/DocName/ObjectModule.bsl'" //$NON-NLS-1$
                + (canonical == null //$NON-NLS-1$
                    ? "." : ". The canonical path of this kind is 'src/" //$NON-NLS-1$
                        + MarkdownContainment.data(canonical) + "'."); //$NON-NLS-1$
        }

        List<String> lines;
        try
        {
            lines = selection.lines();
        }
        catch (Exception e)
        {
            return "Error: could not read file: " + e.getMessage(); //$NON-NLS-1$
        }

        String unsavedNote;
        if (selection.isProvider())
        {
            // The text is held by a provider, whether or not a file also exists at the address.
            // What was read is said, so a caller that goes on to write knows where the write
            // lands. The provider's own fields ride along - a form editor holding unsaved changes
            // of the container says so here.
            IModuleSource provided = selection.provider();
            StringBuilder source = new StringBuilder("\n\n**Source:** ") //$NON-NLS-1$
                .append(MarkdownContainment.data(provided.source()))
                .append(provided.containerPath() == null ? "" //$NON-NLS-1$
                    : " - held in src/" + MarkdownContainment.data(provided.containerPath())); //$NON-NLS-1$
            for (Map.Entry<String, String> field : provided.answerFields().entrySet())
            {
                source.append("; ").append(MarkdownContainment.data(field.getKey())) //$NON-NLS-1$
                    .append(": ").append(MarkdownContainment.data(field.getValue())); //$NON-NLS-1$
            }
            source.append("; EDT builds no model of it."); //$NON-NLS-1$
            if (file.exists())
            {
                source.append(" write_module_source and diff_module use the physical file at this address, " //$NON-NLS-1$
                    + "not the provided source."); //$NON-NLS-1$
            }
            else
            {
                source.append(" write_module_source by this address writes to the same place."); //$NON-NLS-1$
            }
            unsavedNote = source.toString();
        }
        else if (selection.isEditor())
        {
            // What an open editor holds, when it holds something the file does not. A read that
            // answered from the file would describe a state the user is no longer looking at, and
            // the next write would be made against it.
            unsavedNote = "\n\n**Unsaved:** this is what the open editor holds; the file on disk still has the " //$NON-NLS-1$
                + "previous text."; //$NON-NLS-1$
        }
        else
        {
            unsavedNote = ""; //$NON-NLS-1$
        }
        int total = lines.size();
        if (total == 0)
        {
            return "## " + MarkdownContainment.data(modulePath) //$NON-NLS-1$
                + "\n\n**Lines:** 0 (file is empty)" + unsavedNote //$NON-NLS-1$
                + "\n\n```bsl\n```\n"; //$NON-NLS-1$
        }

        int from = 1;
        int to = total;
        if (startLine > 0)
        {
            from = Math.max(1, Math.min(startLine, total));
        }
        if (endLine > 0)
        {
            to = Math.max(from, Math.min(endLine, total));
        }
        boolean truncated = false;
        if (to - from + 1 > MAX_LINES)
        {
            to = from + MAX_LINES - 1;
            truncated = true;
        }

        StringBuilder builder = new StringBuilder();
        builder.append("## ").append(MarkdownContainment.data(modulePath)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("**Lines:** ").append(from).append("-").append(to) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" of ").append(total).append(" total"); //$NON-NLS-1$ //$NON-NLS-2$
        if (truncated)
        {
            builder.append(" (truncated to the 5000-line cap)"); //$NON-NLS-1$
        }
        builder.append(unsavedNote);
        builder.append("\n\n```bsl\n"); //$NON-NLS-1$
        for (int i = from - 1; i < to; i++)
        {
            builder.append(String.format("%d: %s\n", i + 1, lines.get(i))); //$NON-NLS-1$
        }
        builder.append("```\n"); //$NON-NLS-1$
        return builder.toString();
    }
}
