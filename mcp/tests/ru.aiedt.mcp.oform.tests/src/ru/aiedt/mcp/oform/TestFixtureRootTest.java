/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.Assume;
import org.junit.Test;

public class TestFixtureRootTest
{
    @Test
    public void releaseFailureRetainsTheRootAndReportsItsPath() throws Exception
    {
        TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-release"); //$NON-NLS-1$
        Path marker = fixture.path().resolve("marker.txt"); //$NON-NLS-1$
        IllegalStateException release = new IllegalStateException("release failed"); //$NON-NLS-1$
        fixture.releaseBeforeDelete(new FailOnce(release));
        try (fixture)
        {
            Files.writeString(marker, "owned"); //$NON-NLS-1$
            try
            {
                fixture.close();
                fail("cleanup swallowed the release failure"); //$NON-NLS-1$
            }
            catch (IOException failure)
            {
                assertEquals("owned", Files.readString(marker)); //$NON-NLS-1$
                assertTrue(failure.getMessage(), failure.getMessage().contains(fixture.path().toString()));
                assertSame(release, failure.getCause());
            }
        }
    }

    @Test
    public void releaseFailureDoesNotReplaceThePrimaryFailure() throws Exception
    {
        TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-suppressed"); //$NON-NLS-1$
        IllegalStateException primary = new IllegalStateException("body failed"); //$NON-NLS-1$
        IOException release = new IOException("release failed"); //$NON-NLS-1$
        fixture.releaseBeforeDelete(new FailOnce(release));
        try (fixture)
        {
            try (TestFixtureRoot failing = fixture)
            {
                throw primary;
            }
            catch (IllegalStateException observed)
            {
                assertSame(primary, observed);
                assertEquals(1, primary.getSuppressed().length);
                assertTrue(primary.getSuppressed()[0].getMessage().contains(fixture.path().toString()));
                assertSame(release, primary.getSuppressed()[0].getCause());
                assertTrue(Files.isDirectory(fixture.path(), LinkOption.NOFOLLOW_LINKS));
            }
        }
    }

    @Test
    public void anEarlySetupFailureRemovesItsOwnRoot() throws Exception
    {
        TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-early"); //$NON-NLS-1$
        IOException primary = new IOException("could not write fixture"); //$NON-NLS-1$
        try (fixture)
        {
            Files.createDirectory(fixture.path().resolve("partial")); //$NON-NLS-1$
            throw primary;
        }
        catch (IOException observed)
        {
            assertSame(primary, observed);
        }
        assertEquals(0, primary.getSuppressed().length);
        assertTrue(Files.notExists(fixture.path(), LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    public void aJunctionOrSymlinkInsideTheRootIsNotFollowed() throws Exception
    {
        TestFixtureRoot outside = TestFixtureRoot.allocate("aiedt-oform-link-target"); //$NON-NLS-1$
        try
        {
            TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-link-holder"); //$NON-NLS-1$
            try
            {
                Path marker = Files.writeString(outside.path().resolve("marker.txt"), "outside"); //$NON-NLS-1$ //$NON-NLS-2$
                link(fixture.path().resolve("linked"), outside.path()); //$NON-NLS-1$
                fixture.close();
                assertEquals("outside", Files.readString(marker)); //$NON-NLS-1$
                assertTrue(Files.notExists(fixture.path(), LinkOption.NOFOLLOW_LINKS));
            }
            finally
            {
                fixture.close();
            }
        }
        finally
        {
            outside.close();
        }
    }

    @Test
    public void aRootReplacedByALinkIsNotFollowed() throws Exception
    {
        TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-replaced"); //$NON-NLS-1$
        TestFixtureRoot outside = TestFixtureRoot.allocate("aiedt-oform-link-target"); //$NON-NLS-1$
        Path saved = outside.path().resolve("original-root"); //$NON-NLS-1$
        Path root = fixture.path();
        try
        {
            Path marker = Files.writeString(outside.path().resolve("marker.txt"), "outside"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.move(root, saved);
            link(root, outside.path());
            // Catch the diagnostic first so RED checks the outside bytes, not just a missing exception.
            IOException failure = null;
            try
            {
                fixture.close();
            }
            catch (IOException expected)
            {
                failure = expected;
            }
            assertTrue("cleanup traversed the replaced root and removed the outside marker", Files.exists(marker)); //$NON-NLS-1$
            assertEquals("outside", Files.readString(marker)); //$NON-NLS-1$
            assertTrue("the replaced root was not reported", failure != null && failure.getMessage().contains(root.toString())); //$NON-NLS-1$
        }
        finally
        {
            if (Files.exists(saved, LinkOption.NOFOLLOW_LINKS))
            {
                // Delete only the link we made, then restore the original allocation for test teardown.
                Files.deleteIfExists(root);
                Files.move(saved, root);
            }
            fixture.close();
            outside.close();
        }
    }

    @Test
    public void aRootReplacedByAnotherDirectoryIsRetained() throws Exception
    {
        TestFixtureRoot fixture = TestFixtureRoot.allocate("aiedt-oform-replaced"); //$NON-NLS-1$
        TestFixtureRoot scratch = TestFixtureRoot.allocate("aiedt-oform-replacement-test"); //$NON-NLS-1$
        Path saved = scratch.path().resolve("original-root"); //$NON-NLS-1$
        Path root = fixture.path();
        Path marker = root.resolve("replacement-marker.txt"); //$NON-NLS-1$
        try
        {
            Files.move(root, saved);
            Files.createDirectory(root);
            Files.writeString(marker, "replacement"); //$NON-NLS-1$
            IOException failure = null;
            try
            {
                fixture.close();
            }
            catch (IOException expected)
            {
                failure = expected;
            }
            assertTrue("cleanup removed a different directory's marker", Files.exists(marker)); //$NON-NLS-1$
            assertEquals("replacement", Files.readString(marker)); //$NON-NLS-1$
            assertTrue("the replaced root was not reported", failure != null && failure.getMessage().contains(root.toString())); //$NON-NLS-1$
        }
        finally
        {
            if (Files.exists(saved, LinkOption.NOFOLLOW_LINKS))
            {
                Files.deleteIfExists(marker);
                Files.deleteIfExists(root);
                Files.move(saved, root);
            }
            fixture.close();
            scratch.close();
        }
    }

    /** Lets the regression retry once it has observed retention after the synthetic failure. */
    private static final class FailOnce implements TestFixtureRoot.Release
    {
        private Exception failure;

        FailOnce(Exception failure)
        {
            this.failure = failure;
        }

        @Override
        public void release() throws Exception
        {
            if (failure != null)
            {
                Exception first = failure;
                failure = null;
                throw first;
            }
        }
    }

    private static void link(Path link, Path target) throws Exception
    {
        if (java.io.File.separatorChar != '\\')
        {
            try
            {
                Files.createSymbolicLink(link, target);
                return;
            }
            catch (IOException | UnsupportedOperationException failure)
            {
                Assume.assumeNoException("symbolic links are unavailable", failure); //$NON-NLS-1$
                return;
            }
        }
        // Force a junction on Windows: Java's NOFOLLOW_LINKS does not classify it as a symlink.
        Process process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(), target.toString()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            .redirectErrorStream(true).start();
        if (!process.waitFor(30, TimeUnit.SECONDS))
        {
            process.destroyForcibly();
            throw new AssertionError("junction creation timed out"); //$NON-NLS-1$
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, process.exitValue());
    }
}
