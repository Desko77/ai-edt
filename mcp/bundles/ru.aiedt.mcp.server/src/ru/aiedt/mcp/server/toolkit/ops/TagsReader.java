/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.labels.MarkerManager;
import ru.aiedt.mcp.server.labels.model.Marker;
import ru.aiedt.mcp.server.labels.model.MarkerStore;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ProjectStateGuard;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;

/**
 * Lists every marker defined in a project: name, color, description and how many objects carry it.
 */
public final class TagsReader implements IMcpTool
{
    public static final String NAME = "get_tags"; //$NON-NLS-1$

    private static final String DESC =
        "Back-compat alias of `workspace_marks` `operation=get_tags`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "List every marker defined in the project. " //$NON-NLS-1$
            + "Markers are custom labels used to organize metadata objects. " //$NON-NLS-1$
            + "Returns each marker's name, color, description, and how many objects carry it."; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return DESC;
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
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
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName parameter is required").toJson(); //$NON-NLS-1$
        }

        String notReadyError = ProjectStateGuard.checkReadyOrError(projectName);
        if (notReadyError != null)
        {
            return ToolResult.error(notReadyError).toJson();
        }

        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }

        try
        {
            return getMarkers(project);
        }
        catch (Exception e)
        {
            Activator.logError("Failed to get markers for project: " + projectName, e); //$NON-NLS-1$
            return ToolResult.error("Could not get markers: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Lists the project's markers, or refuses when its marker file cannot be read.
     * <p>
     * A file that does not parse and one that could not be read both load as an empty storage, so
     * without the check this answered "no markers" for a project whose markers merely could not be
     * read - indistinguishable from a project that defines none.
     * </p>
     * <p>
     * Package-private so a test can drive it with a project of its own: the tool path checks the
     * project state before it gets here, which a scratch workspace project does not pass.
     * </p>
     *
     * @param project the project
     * @return the markdown table, or the refusal
     */
    String getMarkers(IProject project)
    {
        MarkerManager.MarkerRead read = MarkerManager.getInstance().readMarkers(project);
        String refusal = read.refusal();
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        MarkerStore storage = read.storage();
        List<Marker> markers = storage.getTags();
        if (markers.isEmpty())
        {
            return "This project has no markers defined: " + project.getName(); //$NON-NLS-1$
        }

        StringBuilder sb = new StringBuilder();
        sb.append("# Project Markers: ") //$NON-NLS-1$
            .append(MarkdownContainment.data(project.getName())).append("\n\n"); //$NON-NLS-1$
        sb.append("| # | Name | Color | Description | Used By |\n"); //$NON-NLS-1$
        sb.append("|---|------|-------|-------------|--------|\n"); //$NON-NLS-1$
        int index = 1;
        for (Marker marker : markers)
        {
            int objectCount = storage.getObjectsByMarker(marker.getName()).size();
            String description = marker.getDescription();
            if (description == null || description.isEmpty())
            {
                description = "-"; //$NON-NLS-1$
            }
            else
            {
                description = description.replace("|", "\\|"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append("| ").append(index++).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(MarkdownTableHelper.escapeForTable(marker.getName())).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(MarkdownTableHelper.escapeForTable(marker.getColor())).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(MarkdownTableHelper.escapeForTable(description)) //$NON-NLS-1$
                .append(" | ").append(objectCount).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n**Marker count:** " + markers.size()); //$NON-NLS-1$
        return sb.toString();
    }
}
