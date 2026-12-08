/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import java.io.IOException;
import java.nio.file.Path;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.QualifiedName;

/** Registers a project inside a test-owned root; Eclipse never deletes its disk content. */
public final class WorkspaceFixture
{
    private static final QualifiedName OWNER = new QualifiedName("ru.aiedt.mcp.oform.tests", "fixtureOwner"); //$NON-NLS-1$ //$NON-NLS-2$

    private final TestFixtureRoot root;
    private final Path directory;
    private final IProject project;
    private boolean created;
    private boolean tagged;

    private WorkspaceFixture(TestFixtureRoot root, Path directory, IProject project)
    {
        this.root = root;
        this.directory = directory;
        this.project = project;
    }

    public static IProject open(TestFixtureRoot root, String name) throws Exception
    {
        Path directory = root.projectDirectory(name);
        root.requireProjectDirectory(directory);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(name);
        WorkspaceFixture claim = new WorkspaceFixture(root, directory, project);
        workspace.run((IWorkspaceRunnable)monitor ->
        {
            if (project.exists())
            {
                // A handle identifies a name, not the project created by this allocation.
                throw new IllegalStateException("Fixture project already exists: " + name); //$NON-NLS-1$
            }
            IProjectDescription description = workspace.newProjectDescription(name);
            description.setLocation(new org.eclipse.core.runtime.Path(directory.toString()));
            // Install the guard before create: if create throws after registering something,
            // there is no verified claim and the root must be retained for inspection.
            root.releaseBeforeDelete(claim::release);
            project.create(description, monitor);
            claim.requireExactLocation();
            claim.created = true;
            project.open(monitor);
            project.setSessionProperty(OWNER, claim);
            claim.tagged = true;
        }, workspace.getRoot(), IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
        return project;
    }

    private void release() throws Exception
    {
        IWorkspace workspace = project.getWorkspace();
        workspace.run((IWorkspaceRunnable)monitor ->
        {
            if (!project.exists())
            {
                return;
            }
            if (!created || (tagged && (!project.isOpen() || project.getSessionProperty(OWNER) != this)))
            {
                throw new IllegalStateException("Cannot prove fixture project ownership: " + project.getName()); //$NON-NLS-1$
            }
            requireExactLocation();
            try
            {
                root.requireProjectDirectory(directory);
            }
            catch (IOException uncertainty)
            {
                throw new IllegalStateException("Fixture project directory changed: " + directory, uncertainty); //$NON-NLS-1$
            }
            project.delete(false, true, monitor);
            if (project.exists())
            {
                throw new IllegalStateException("Fixture project is still registered: " + project.getName()); //$NON-NLS-1$
            }
        }, workspace.getRoot(), IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
    }

    private void requireExactLocation()
    {
        IPath location = project.getLocation();
        if (location == null || !directory.equals(location.toFile().toPath()))
        {
            throw new IllegalStateException("Fixture project does not have the requested location: " + directory); //$NON-NLS-1$
        }
    }
}
