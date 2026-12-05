/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/** Owns one freshly allocated directory, never a path supplied by a caller. */
public final class TestFixtureRoot implements AutoCloseable
{
    @FunctionalInterface
    interface Release
    {
        void release() throws Exception;
    }

    private final Path root;
    private final Path marker;
    private final Object fileKey;
    private Release release;
    private boolean closed;

    private TestFixtureRoot(Path root) throws IOException
    {
        this.root = root;
        BasicFileAttributes allocation = attributes(root);
        if (!isPlainDirectory(allocation))
        {
            throw new IOException("Fixture allocation is not an ordinary directory"); //$NON-NLS-1$
        }
        fileKey = allocation.fileKey();
        // Windows BasicFileAttributes can have no fileKey. Keep a unique allocation marker too.
        marker = Files.createFile(root.resolve(".fixture-" + UUID.randomUUID())); //$NON-NLS-1$
    }

    public static TestFixtureRoot allocate(String prefix) throws IOException
    {
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath(); //$NON-NLS-1$
        Path root = Files.createTempDirectory(temp, prefix);
        try
        {
            return new TestFixtureRoot(root);
        }
        catch (IOException | RuntimeException failure)
        {
            throw new IOException("Cannot establish fixture root ownership; retained: " + root, failure); //$NON-NLS-1$
        }
    }

    public Path path()
    {
        return root;
    }

    public Path projectDirectory(String projectName)
    {
        Path path = root.resolve(projectName).normalize();
        if (!root.equals(path.getParent()) || !projectName.equals(path.getFileName().toString()))
        {
            throw new IllegalArgumentException("Not a fixture project name: " + projectName); //$NON-NLS-1$
        }
        return path;
    }

    void releaseBeforeDelete(Release owned)
    {
        if (closed || release != null)
        {
            throw new IllegalStateException("Fixture is closed or already has a release: " + root); //$NON-NLS-1$
        }
        release = owned;
    }

    /** Any uncertainty stops cleanup and names the exact path; it does not start a second deletion path. */
    @Override
    public void close() throws IOException
    {
        if (closed)
        {
            return;
        }
        try
        {
            requireOwnedRoot();
            if (release != null)
            {
                release.release();
                release = null;
                requireOwnedRoot();
            }
            // Keep the marker until all other entries are removed, including on partial failure.
            deleteChildren(root);
            Files.delete(marker);
            Files.delete(root);
            closed = true;
        }
        catch (Exception | AssertionError failure)
        {
            throw new IOException("Could not clean fixture; inspect retained path: " + root, failure); //$NON-NLS-1$
        }
    }

    void requireProjectDirectory(Path directory) throws IOException
    {
        requireOwnedRoot();
        if (!root.equals(directory.getParent()) || !isPlainDirectory(attributes(directory)))
        {
            throw new IOException("Not an ordinary directory in the fixture: " + directory); //$NON-NLS-1$
        }
    }

    private void requireOwnedRoot() throws IOException
    {
        Path parent = root.getParent();
        if (!parent.equals(parent.toRealPath()))
        {
            throw new IOException("Fixture parent no longer resolves to its original location"); //$NON-NLS-1$
        }
        BasicFileAttributes current = attributes(root);
        if (!isPlainDirectory(current) || (fileKey != null && !fileKey.equals(current.fileKey())))
        {
            throw new IOException("Fixture root was replaced"); //$NON-NLS-1$
        }
        BasicFileAttributes token = attributes(marker);
        if (!token.isRegularFile() || token.isSymbolicLink() || token.isOther())
        {
            throw new IOException("Fixture ownership marker was replaced"); //$NON-NLS-1$
        }
    }

    private void deleteChildren(Path directory) throws IOException
    {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory))
        {
            for (Path entry : entries)
            {
                if (!marker.equals(entry))
                {
                    // Read attributes before opening a child. NOFOLLOW classifies Windows junctions
                    // as both directories and 'other', so the directory bit alone is insufficient.
                    if (isPlainDirectory(attributes(entry)))
                    {
                        deleteChildren(entry);
                    }
                    Files.delete(entry);
                }
            }
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException
    {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean isPlainDirectory(BasicFileAttributes attributes)
    {
        return attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther();
    }
}
