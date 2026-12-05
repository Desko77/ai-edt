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
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Assume;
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
        String name = "AiEdtOformProbeRootClash"; //$NON-NLS-1$
        TestFixtureRoot clash = TestFixtureRoot.allocate("aiedt-oform-clash"); //$NON-NLS-1$
        IProject existing = null;
        try
        {
            existing = projectOf(clash.projectDirectory(name), name);
            Set<Path> before = roots();
            try
            {
                SessionProbe.with(name, layout(), module());
                fail("the probe accepted a project name the workspace already holds"); //$NON-NLS-1$
            }
            catch (Exception expected)
            {
                assertTrue("the setup failure is the project clash: " + expected, expected.getMessage() != null); //$NON-NLS-1$
            }
            assertEquals("fixture roots left behind by a failed setup", before, roots()); //$NON-NLS-1$
        }
        finally
        {
            IProject created = existing;
            if (created != null)
            {
                clash.delete(() -> created.delete(true, true, new NullProgressMonitor()));
            }
            else
            {
                clash.delete(null);
            }
        }
    }

    /** A link inside the root is removed as a link: its target keeps its own bytes. */
    @Test
    public void aLinkInsideTheRootIsNotFollowed() throws Exception
    {
        SessionProbe probe = SessionProbe.with("AiEdtOformProbeRootLink", layout(), module()); //$NON-NLS-1$
        Path root = rootOf(probe);
        Path target = Files.createTempDirectory("aiedt-oform-link-target"); //$NON-NLS-1$
        Path kept = target.resolve("kept.txt"); //$NON-NLS-1$
        Files.write(kept, "kept".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        Path link = root.resolve("linked"); //$NON-NLS-1$
        try
        {
            link(link, target);
            probe.dispose();
            assertTrue("the link's target lost its own file", Files.exists(kept)); //$NON-NLS-1$
            assertFalse("the link outlived the root", Files.exists(link, LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$
            assertFalse("the fixture root outlived its test: " + root, Files.exists(root, LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$
        }
        finally
        {
            Files.deleteIfExists(kept);
            Files.deleteIfExists(target);
        }
    }

    /**
     * A release that fails is reported, the root still goes, and an exception already travelling
     * keeps its place: the release failure is attached to it instead of replacing it.
     */
    @Test
    public void aReleaseFailureIsReportedAndTheRootStillGoes() throws Exception
    {
        TestFixtureRoot reported = TestFixtureRoot.allocate("aiedt-oform-release"); //$NON-NLS-1$
        Files.write(reported.path().resolve("content.txt"), new byte[] { 1 }); //$NON-NLS-1$
        try
        {
            reported.delete(() ->
            {
                throw new IllegalStateException("release failed"); //$NON-NLS-1$
            });
            fail("a failed release was swallowed"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertEquals("release failed", expected.getMessage()); //$NON-NLS-1$
        }
        assertFalse("the root survived a failed release", Files.exists(reported.path(), LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$

        TestFixtureRoot travelling = TestFixtureRoot.allocate("aiedt-oform-suppressed"); //$NON-NLS-1$
        Files.write(travelling.path().resolve("content.txt"), new byte[] { 1 }); //$NON-NLS-1$
        IllegalStateException primary = new IllegalStateException("primary"); //$NON-NLS-1$
        travelling.delete(() ->
        {
            throw new IllegalStateException("release failed"); //$NON-NLS-1$
        }, primary);
        assertEquals(1, primary.getSuppressed().length);
        assertEquals(IllegalStateException.class, primary.getSuppressed()[0].getClass());
        assertFalse("the root survived a failing release beside a primary exception", //$NON-NLS-1$
            Files.exists(travelling.path(), LinkOption.NOFOLLOW_LINKS));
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

    /** Creates a link a fixture cannot tell from a directory, on either platform. */
    private static void link(Path link, Path target) throws Exception
    {
        try
        {
            Files.createSymbolicLink(link, target);
            return;
        }
        catch (IOException | UnsupportedOperationException e)
        {
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                Assume.assumeNoException("this platform creates no link for the fixture", e); //$NON-NLS-1$
            }
        }
        Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0)
        {
            throw new AssertionError("the fixture junction was not created: " + output); //$NON-NLS-1$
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
