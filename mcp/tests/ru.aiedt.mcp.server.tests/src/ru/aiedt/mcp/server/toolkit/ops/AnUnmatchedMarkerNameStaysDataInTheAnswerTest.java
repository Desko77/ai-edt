/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.server.labels.MarkerManager;

/**
 * A marker name the project does not hold is listed among the unmatched names of
 * {@code get_objects_by_markers}. The name is the caller's text: a line break inside it must not
 * turn its next line into a heading or a code fence of the plugin's answer. The answer's own
 * headings stay, and the name stays readable.
 * <p>
 * The answer is driven through the reader's own entry with a project of the test, the way the
 * reader's other tests do: the tool path checks the project state first, which a scratch
 * workspace project does not pass. A project without a marker file reads as an empty storage and
 * no refusal, so every name asked for is unmatched.
 * </p>
 * <p>
 * The project carries a name of this run alone and stands in a temporary directory of this run
 * alone. It is claimed as this run's only after it was created, and it is taken out of the
 * workspace only while it still stands where this run put it: a project is never deleted on the
 * strength of its name, and a name that is already taken ends the test without touching what
 * stands under it. Files are removed only under the temporary root of this run, a symbolic link
 * is never followed, and a failure to clean up is reported rather than swallowed.
 * </p>
 */
public class AnUnmatchedMarkerNameStaysDataInTheAnswerTest
{
    /** A name of this run alone: a fixed name would meet a project another run left behind. */
    private static final String PROJECT = "AiEdtUnmatchedMarkerName-" + UUID.randomUUID(); //$NON-NLS-1$

    /** Every line ending CommonMark reads as one. */
    private static final String[] LINE_ENDINGS = {"\n", "\r\n", "\r"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** What the next line of a raw name can open: a heading, or a code fence. */
    private static final String[] STRUCTURE = {"# Sample heading", "```Sample heading"}; //$NON-NLS-1$ //$NON-NLS-2$

    /** The temporary root of this run; {@code null} until it was created. */
    private static Path root;

    /** The directory the project of this run was placed in; {@code null} until it was created. */
    private static Path createdDirectory;

    /** The project of this run; {@code null} until this run created it, which is what makes it ours. */
    private static IProject project;

    /**
     * A temporary project the marker service can read; it holds no marker file.
     *
     * @throws Exception when the workspace refuses the project
     */
    @BeforeClass
    public static void aTemporaryProject() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject handle = workspace.getRoot().getProject(PROJECT);
        if (handle.exists())
        {
            // The name is taken, so what stands under it belongs to someone else: it is left alone.
            throw new IllegalStateException("a project named " + PROJECT //$NON-NLS-1$
                + " already exists in the workspace; this test leaves it alone"); //$NON-NLS-1$
        }
        root = Files.createTempDirectory("aiedt-unmatched-marker-name"); //$NON-NLS-1$
        createdDirectory = root.resolve(PROJECT);
        Files.createDirectories(createdDirectory);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(createdDirectory.toString()));
        handle.create(description, new NullProgressMonitor());
        // Claimed only now: the project stands in the workspace because this run created it.
        project = handle;
        project.open(new NullProgressMonitor());
    }

    /**
     * Takes the project of this run out of the workspace and removes the temporary root, each
     * only for what this run made.
     *
     * @throws Exception when the workspace or the file system refuses
     */
    @AfterClass
    public static void theProjectAndTheRootGo() throws Exception
    {
        MarkerManager.markerReadProbeForTests = null;
        MarkerManager.dispose();
        if (project != null && project.exists())
        {
            // By its location, not its name: a project that no longer stands where this run put
            // it is not deleted. The temporary root stays too in that case, so a project left in
            // the workspace does not end up pointing at a directory that is gone.
            IPath location = project.getLocation();
            if (location == null || !createdDirectory.equals(
                location.toFile().toPath().toAbsolutePath().normalize()))
            {
                throw new IllegalStateException("project " + PROJECT + " stands in " + location //$NON-NLS-1$
                    + " and not in " + createdDirectory + "; it is left in the workspace"); //$NON-NLS-1$
            }
            // The content stays for the file cleanup below; only the workspace entry goes here.
            project.delete(false, true, new NullProgressMonitor());
        }
        dropTempRoot();
    }

    /**
     * Removes the temporary root of this run: its files, then its directories. A symbolic link
     * is removed as itself and never followed, and the first failure ends the walk with its
     * exception. Nothing outside the root is touched.
     *
     * @throws IOException when a file or directory cannot be removed
     */
    private static void dropTempRoot() throws IOException
    {
        if (root == null || !Files.exists(root))
        {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>()
        {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException
            {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                throws IOException
            {
                if (failure != null)
                {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * A fresh service, so no read of another test stands behind this one.
     */
    @Before
    public void aFreshService()
    {
        MarkerManager.markerReadProbeForTests = null;
        MarkerManager.dispose();
    }

    /**
     * Drops the service the test used.
     */
    @After
    public void theServiceStops()
    {
        MarkerManager.markerReadProbeForTests = null;
        MarkerManager.dispose();
    }

    /** The unmatched marker name is written as a list item; its next line must stay data. */
    @Test
    public void aMultilineMarkerNameStaysDataInTheUnmatchedList()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                String answer = new TaggedObjectsReader().getObjectsByMarkers(project,
                    List.of("probe" + lineEnding + structure), 20); //$NON-NLS-1$

                String[] lines = answer.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
                assertEquals("the answer's own heading is still the first line: " + answer, //$NON-NLS-1$
                    "# Metadata Objects Marked in Project: " + PROJECT, lines[0]); //$NON-NLS-1$
                assertTrue("the name is listed as unmatched: " + answer, //$NON-NLS-1$
                    answer.contains("Unmatched marker names")); //$NON-NLS-1$
                assertTrue("the marker name stays readable: " + answer, //$NON-NLS-1$
                    answer.contains("probe") && answer.contains("Sample heading")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                for (int i = 1; i < lines.length; i++)
                {
                    assertFalse("line " + i + " of the answer opened plugin structure: " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                        lines[i].startsWith(structure));
                }
            }
        }
    }

    /** A marker name without a line break is listed exactly as it was before. */
    @Test
    public void anOrdinaryMarkerNameReadsAsBefore()
    {
        String answer = new TaggedObjectsReader().getObjectsByMarkers(project,
            List.of("NeedsReview"), 20); //$NON-NLS-1$

        assertTrue(answer, answer.contains("Unmatched marker names")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\n- NeedsReview\n")); //$NON-NLS-1$
        assertTrue(answer, answer.startsWith("# Metadata Objects Marked in Project: " + PROJECT)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
