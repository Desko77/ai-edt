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
import org.junit.Test;

import ru.aiedt.mcp.oform.TestFixtureRoot;
import ru.aiedt.mcp.oform.WorkspaceFixture;

/** Workspace registrations are owned by the probe that created them, not by project name. */
public class AProbeFixtureRootLeavesNothingBehindTest
{
    private static final String PREFIX = "aiedt-oform-session"; //$NON-NLS-1$

    /** The normal teardown removes the root the probe allocated and leaves no other root behind. */
    @Test
    public void aNormalTeardownRemovesItsRoot() throws Exception
    {
        Set<Path> before = roots();
        Path root;
        IProject project;
        try (SessionProbe probe = SessionProbe.with("AiEdtOformProbeRootNormal", layout(), module())) //$NON-NLS-1$
        {
            project = probe.project();
            root = project.getLocation().toFile().toPath().getParent();
            assertTrue(root.toString(), Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS));
        }
        assertFalse("the fixture workspace registration outlived its test", project.exists()); //$NON-NLS-1$
        assertTrue("the fixture root outlived its test: " + root, Files.notExists(root, LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$
        assertEquals("fixture roots left behind", before, roots()); //$NON-NLS-1$
    }

    /**
     * A setup that fails before the probe exists takes its allocated root with it, and the failure
     * the setup raised stays the one the test sees.
     */
    @Test
    public void aSetupFailureLeavesNoRoot() throws Exception
    {
        try (TestFixtureRoot clash = TestFixtureRoot.allocate("aiedt-oform-clash")) //$NON-NLS-1$
        {
            String name = clash.path().getFileName().toString();
            Path directory = Files.createDirectory(clash.projectDirectory(name));
            IProject existing = WorkspaceFixture.open(clash, name);
            Path marker = Files.writeString(directory.resolve("clash-marker.txt"), "original project bytes"); //$NON-NLS-1$ //$NON-NLS-2$
            Set<Path> before = roots();
            String layout = layout();
            try (SessionProbe unexpected = SessionProbe.with(name, layout, module()))
            {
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
