/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import ru.aiedt.mcp.oform.TestFixtureRoot;

/**
 * A fixture root is the directory a test allocates for itself, and it never outlives the test that
 * allocated it: the normal teardown removes it, a setup that failed halfway removes it before the
 * failure is rethrown, and a link placed inside it is removed as a link without touching its
 * target. A cleanup failure is reported rather than swallowed, and never replaces the exception
 * that was already travelling.
 */
public class AProbeFixtureRootLeavesNothingBehindTest
{
    private static final String PREFIX = "aiedt-oform-session"; //$NON-NLS-1$

    /** The normal teardown removes the root the probe allocated and leaves no other root behind. */
    @Test
    public void aNormalTeardownRemovesItsRoot() throws Exception
    {
        Set<Path> before = roots();
        SessionProbe probe = SessionProbe.with("AiEdtOformProbeRootNormal", layout(), module()); //$NON-NLS-1$
        Path root = rootOf(probe);
        try
        {
            assertTrue(root.toString(), Files.exists(root, LinkOption.NOFOLLOW_LINKS));
        }
        finally
        {
            probe.dispose();
        }
        assertFalse("the fixture root outlived its test: " + root, Files.exists(root, LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$
        assertEquals("fixture roots left behind", before, roots()); //$NON-NLS-1$
    }

    /**
     * A setup that fails before the probe exists takes its allocated root with it, and the failure
     * the setup raised stays the one the test sees.
     */
    @Test
    public void aSetupFailureLeavesNoRoot() throws Exception
    {
        TestFixtureRoot clash = TestFixtureRoot.allocate("aiedt-oform-clash"); //$NON-NLS-1$
        String name = clash.path().getFileName().toString();
        Path directory = clash.projectDirectory(name);
        IProject existing = null;
        try
        {
            existing = projectOf(directory, name);
            Path marker = Files.writeString(directory.resolve("clash-marker.txt"), "original project bytes"); //$NON-NLS-1$ //$NON-NLS-2$
            Set<Path> before = roots();
            String layout = layout();
            try
            {
                SessionProbe unexpected = SessionProbe.with(name, layout, module());
                unexpected.dispose();
                fail("the probe accepted a project name the workspace already holds"); //$NON-NLS-1$
            }
            catch (Exception failure)
            {
                assertTrue("the setup failure does not identify the clash: " + failure, //$NON-NLS-1$
                    failure.getMessage() != null && failure.getMessage().contains(name));
            }
            assertEquals("the original marker changed", "original project bytes", Files.readString(marker)); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the original project's workspace registration was deleted", existing.exists()); //$NON-NLS-1$
            assertTrue("the original project was closed", existing.isOpen()); //$NON-NLS-1$
            assertEquals("fixture roots left behind by a failed setup", before, roots()); //$NON-NLS-1$
        }
        finally
        {
            IProject created = existing;
            clash.delete(created == null || !created.exists() ? null
                : () -> created.delete(false, true, new NullProgressMonitor()));
        }
    }

    private static Path rootOf(SessionProbe probe)
    {
        return probe.project().getLocation().toFile().toPath().getParent();
    }

    private static IProject projectOf(Path directory, String name) throws Exception
    {
        Files.createDirectories(directory.resolve("src")); //$NON-NLS-1$
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(name);
        IProjectDescription description = workspace.newProjectDescription(name);
        description.setLocation(new org.eclipse.core.runtime.Path(directory.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        return project;
    }

    /** The roots the ordinary-form probes have allocated in the system temp directory so far. */
    private static Set<Path> roots() throws IOException
    {
        Set<Path> found = new TreeSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(
            Paths.get(System.getProperty("java.io.tmpdir")), PREFIX + "*")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (Path one : stream)
            {
                found.add(one);
            }
        }
        return found;
    }

    private static String layout() throws IOException
    {
        return SessionProbe.fixture("fixtures/item-form-v27.form"); //$NON-NLS-1$
    }

    private static String module()
    {
        return "Процедура ПриОткрытии()\r\nКонецПроцедуры\r\n"; //$NON-NLS-1$
    }
}
