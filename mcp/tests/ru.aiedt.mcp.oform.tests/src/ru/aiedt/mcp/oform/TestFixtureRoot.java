/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * A temporary directory a test allocates for itself and gives back when it ends.
 * <p>
 * The root is created under {@code java.io.tmpdir} with a prefix that names the test, so a
 * directory that outlives its test names the test that left it. Teardown releases whatever the
 * test owns first - the project it created, the session it opened - and only then removes the
 * tree. Nothing outside this root is touched: a symbolic link or a Windows junction found inside
 * it is removed as a link and never followed, so a fixture cannot delete a target it does not own.
 * <p>
 * A cleanup that cannot happen is reported instead of ignored. When no other exception is
 * travelling, the failure is thrown. When one is, the cleanup failure is attached to it as a
 * suppressed error, so the first failure stays the one the report names.
 */
public final class TestFixtureRoot
{
    /** One thing the test owns, released before the root goes. */
    @FunctionalInterface
    public interface Release
    {
        /**
         * Releases that one thing.
         *
         * @throws Exception when it cannot be released
         */
        void release() throws Exception;
    }

    private final Path root;

    private TestFixtureRoot(Path root)
    {
        this.root = root;
    }

    /**
     * Allocates a fresh root for one test.
     *
     * @param prefix the system temp prefix that names the test, {@code aiedt-oform-session} and the like
     * @return the root
     * @throws IOException when the temporary directory cannot be created
     */
    public static TestFixtureRoot allocate(String prefix) throws IOException
    {
        return new TestFixtureRoot(Files.createTempDirectory(prefix));
    }

    /** @return the allocated directory */
    public Path path()
    {
        return root;
    }

    /**
     * The directory a project of this fixture is built in.
     *
     * @param projectName the project's name
     * @return {@code <root>/<projectName>}, not created
     */
    public Path projectDirectory(String projectName)
    {
        return root.resolve(projectName);
    }

    /**
     * Releases what the test owns and removes the root.
     *
     * @param release what the test owns, or {@code null} when it owns nothing
     * @throws Exception the release failure, or the cleanup failure when the release succeeded
     */
    public void delete(Release release) throws Exception
    {
        delete(release, null);
    }

    /**
     * Releases what the test owns and removes the root while another exception is travelling.
     * <p>
     * With a primary exception this method never throws: the release failure and the cleanup
     * failure are attached to the primary as suppressed errors. Without one it behaves as
     * {@link #delete(Release)}.
     *
     * @param release what the test owns, or {@code null} when it owns nothing
     * @param primary the exception already on its way to the report, or {@code null}
     * @throws Exception the first failure, when no primary exception is travelling
     */
    public void delete(Release release, Throwable primary) throws Exception
    {
        Throwable releaseFailure = attempt(release);
        Throwable cleanupFailure = attempt(this::deleteTree);
        if (primary != null)
        {
            suppressed(primary, releaseFailure);
            suppressed(primary, cleanupFailure);
            return;
        }
        if (releaseFailure != null)
        {
            suppressed(releaseFailure, cleanupFailure);
            rethrow(releaseFailure);
        }
        if (cleanupFailure != null)
        {
            rethrow(cleanupFailure);
        }
    }

    /** Removes the tree: every file, every directory, and every link as a link. */
    private void deleteTree() throws IOException
    {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS))
        {
            return;
        }
        List<Throwable> failures = new ArrayList<>();
        Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<Path>()
        {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
            {
                if (directory.equals(root))
                {
                    return FileVisitResult.CONTINUE;
                }
                if (isLink(attributes))
                {
                    remove(directory, failures);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
            {
                remove(file, failures);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure)
            {
                failures.add(failure);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure)
            {
                if (failure != null)
                {
                    failures.add(failure);
                }
                remove(directory, failures);
                return FileVisitResult.CONTINUE;
            }
        });
        if (!failures.isEmpty() || Files.exists(root, LinkOption.NOFOLLOW_LINKS))
        {
            IOException failure = new IOException("the fixture root was not removed: " + root //$NON-NLS-1$
                + " (" + failures.size() + " cleanup failures)"); //$NON-NLS-1$ //$NON-NLS-2$
            for (Throwable one : failures)
            {
                failure.addSuppressed(one);
            }
            throw failure;
        }
    }

    private static boolean isLink(BasicFileAttributes attributes)
    {
        // A Windows junction is neither a symbolic link nor an ordinary directory to this API:
        // it reads as "other" and as a directory at once, and walking into it would delete the
        // bytes of its target.
        return attributes.isSymbolicLink() || attributes.isOther();
    }

    private static void remove(Path path, List<Throwable> failures)
    {
        try
        {
            Files.deleteIfExists(path);
        }
        catch (IOException | RuntimeException failure)
        {
            failures.add(failure);
        }
    }

    private static Throwable attempt(Release release)
    {
        if (release == null)
        {
            return null;
        }
        try
        {
            release.release();
            return null;
        }
        catch (Throwable failure)
        {
            return failure;
        }
    }

    private static void suppressed(Throwable primary, Throwable secondary)
    {
        if (secondary != null && secondary != primary)
        {
            primary.addSuppressed(secondary);
        }
    }

    private static void rethrow(Throwable failure) throws Exception
    {
        if (failure instanceof Exception)
        {
            throw (Exception)failure;
        }
        if (failure instanceof Error)
        {
            throw (Error)failure;
        }
        throw new IllegalStateException(failure);
    }
}
