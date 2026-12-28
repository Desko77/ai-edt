/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Proof that the export running now created or replaced its output.
 * <p>
 * A file already sitting at the requested path is not proof that the export just wrote it: it may
 * be what a previous call, the user or another program left. The only safe judgement compares the
 * path before the platform call with the path after it. A path that did not exist and now exists,
 * or one whose size or modification time changed, proves a write. A path with the same size and
 * modification time proves nothing and is reported as unverified, never as success.
 * </p>
 * <p>
 * The comparison uses the attributes the file system already keeps. No digest is computed here:
 * hashing a configuration-sized directory on every export would cost more than the evidence is
 * worth, and the export rewrites its files rather than preserving their timestamps. A directory is
 * judged the same way, by the map of relative paths to size and modification time, so a new file
 * or a changed file anywhere under it is evidence and an untouched directory is not.
 * </p>
 */
public final class ExportVerification
{
    /** The value reported when this call created a path that did not exist. */
    public static final String CREATED = "created"; //$NON-NLS-1$

    /** The value reported when this call changed a path that already existed. */
    public static final String OVERWRITTEN = "overwritten"; //$NON-NLS-1$

    /** The value reported when a path is there but shows no sign of this call's write. */
    public static final String UNCHANGED = "unchanged"; //$NON-NLS-1$

    /** The value reported when the requested path does not exist after the call. */
    public static final String MISSING = "missing"; //$NON-NLS-1$

    /** How many changed paths a directory result names. */
    private static final int LIST_LIMIT = 50;

    /**
     * Entries a test makes disappear while a directory is walked, the way a child removed after it
     * was listed fails the walk. {@code null} reads the file system for real.
     */
    static java.util.function.Predicate<Path> vanishedEntryForTest;

    private ExportVerification()
    {
        // static utility
    }

    /** One file's observable state, as the file system reports it. */
    public static final class FileStamp
    {
        /** Size in bytes at the moment of the reading. */
        public final long sizeBytes;

        /** Modification time at the moment of the reading. */
        public final Instant modifiedAt;

        FileStamp(long sizeBytes, Instant modifiedAt)
        {
            this.sizeBytes = sizeBytes;
            this.modifiedAt = modifiedAt;
        }
    }

    /** What the requested path looked like before the export ran. */
    public static final class Before
    {
        Path path;
        boolean exists;
        boolean directory;
        boolean readable = true;
        String readError;
        long sizeBytes;
        Instant modifiedAt;
        Map<String, FileStamp> files = Collections.emptyMap();

        /**
         * Whether the state before the export could be captured. A state that could not be read is
         * no baseline for the comparison.
         *
         * @return {@code false} when no baseline exists
         */
        public boolean isReadable()
        {
            return readable;
        }

        /**
         * Why the state before the export could not be captured.
         *
         * @return the reason, or {@code null} when the snapshot was taken
         */
        public String getReadError()
        {
            return readError;
        }
    }

    /** What the requested path looks like after the export ran, and whether it proves the write. */
    public static final class Result
    {
        /** True only when this call created or changed the requested path. */
        public boolean verified;

        /** One of {@link #CREATED}, {@link #OVERWRITTEN}, {@link #UNCHANGED} or {@link #MISSING}. */
        public String disposition;

        /** The requested path as text. */
        public String path;

        /** Size of the product in bytes; for a directory, the sum of its files. */
        public long sizeBytes;

        /** Modification time of the product as ISO-8601 text; for a directory, the newest file. */
        public String modifiedAt;

        /** Number of files in the product; 1 for a file. */
        public int fileCount;

        /** Number of paths this call created or changed; 1 for a changed file. */
        public int changedFileCount;

        /** Up to {@link #LIST_LIMIT} paths this call created, relative to a directory. */
        public List<String> createdFiles = Collections.emptyList();

        /** Up to {@link #LIST_LIMIT} paths this call overwrote, relative to a directory. */
        public List<String> overwrittenFiles = Collections.emptyList();

        /** Why the write is not proven, or {@code null} when it is. */
        public String reason;
    }

    /**
     * Reads the state of one file before the export runs.
     *
     * @param file the path the export is pointed at; may be {@code null}
     * @return the state, never {@code null}
     */
    public static Before captureFile(Path file)
    {
        Before before = new Before();
        before.path = file;
        before.directory = false;
        if (file == null)
        {
            before.readable = false;
            before.readError = "no file path was given"; //$NON-NLS-1$
            return before;
        }
        try
        {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            before.exists = true;
            before.directory = attributes.isDirectory();
            before.sizeBytes = attributes.size();
            before.modifiedAt = attributes.lastModifiedTime().toInstant();
        }
        catch (java.nio.file.NoSuchFileException absent)
        {
            before.exists = false;
        }
        catch (IOException | RuntimeException e)
        {
            before.readable = false;
            before.readError = "the state before the export could not be read: " + e.getMessage(); //$NON-NLS-1$
            before.exists = Files.exists(file);
        }
        return before;
    }

    /**
     * Reads the state of an output directory before the export runs.
     *
     * @param directory the output directory; it may not exist yet; may be {@code null}
     * @return the state, never {@code null}
     */
    public static Before captureDirectory(Path directory)
    {
        Before before = new Before();
        before.path = directory;
        before.directory = true;
        if (directory == null)
        {
            before.readable = false;
            before.readError = "no output directory path was given"; //$NON-NLS-1$
            return before;
        }
        BasicFileAttributes attributes;
        try
        {
            attributes = Files.readAttributes(directory, BasicFileAttributes.class);
        }
        catch (java.nio.file.NoSuchFileException absent)
        {
            // Only the root's own absence is an empty baseline. A NoSuchFileException raised while
            // walking the entries below means the snapshot could not be completed, not that the
            // directory is not there.
            before.exists = false;
            return before;
        }
        catch (IOException | RuntimeException e)
        {
            before.readable = false;
            before.readError = "the directory state before the export could not be read: " //$NON-NLS-1$
                + e.getMessage();
            return before;
        }
        before.exists = true;
        if (!attributes.isDirectory())
        {
            before.readable = false;
            before.readError = "outputPath is not a directory"; //$NON-NLS-1$
            return before;
        }
        try
        {
            before.files = readFiles(directory);
        }
        catch (IOException | RuntimeException e)
        {
            before.readable = false;
            before.readError = "the directory state before the export could not be read: " //$NON-NLS-1$
                + e.getMessage();
        }
        return before;
    }

    /**
     * Verifies that the export created or overwrote one file.
     *
     * @param file the path the export was pointed at
     * @param before what {@link #captureFile(Path)} saw before the export ran
     * @return the verdict with the path, size and modification time, never {@code null}
     */
    public static Result verifyFile(Path file, Before before)
    {
        Result result = new Result();
        result.path = file == null ? null : file.toString();
        if (before == null || !before.readable)
        {
            result.disposition = MISSING;
            result.reason = before == null ? "the state before the export was not captured" //$NON-NLS-1$
                : before.readError;
            return result;
        }
        BasicFileAttributes after;
        try
        {
            after = Files.readAttributes(file, BasicFileAttributes.class);
        }
        catch (java.nio.file.NoSuchFileException absent)
        {
            result.disposition = MISSING;
            result.reason = "no file exists at " + file; //$NON-NLS-1$
            return result;
        }
        catch (IOException | RuntimeException e)
        {
            result.disposition = MISSING;
            result.reason = "the file at " + file + " could not be read after the export: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage();
            return result;
        }
        if (!after.isRegularFile())
        {
            result.disposition = MISSING;
            result.reason = "the path " + file + " is not a regular file"; //$NON-NLS-1$ //$NON-NLS-2$
            return result;
        }
        result.sizeBytes = after.size();
        result.modifiedAt = after.lastModifiedTime().toInstant().toString();
        result.fileCount = 1;
        if (after.size() == 0L)
        {
            result.disposition = UNCHANGED;
            result.reason = "the file at " + file + " is empty, so no completed write is proven"; //$NON-NLS-1$ //$NON-NLS-2$
            return result;
        }
        if (!before.exists)
        {
            result.verified = true;
            result.disposition = CREATED;
            result.changedFileCount = 1;
            return result;
        }
        Instant modified = after.lastModifiedTime().toInstant();
        boolean changed = before.sizeBytes != after.size()
            || before.modifiedAt == null || !before.modifiedAt.equals(modified);
        if (!changed)
        {
            result.disposition = UNCHANGED;
            result.reason = "the file at " + file + " has the same size (" + after.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " bytes) and modification time (" + result.modifiedAt //$NON-NLS-1$
                + ") as before this call, so it may be what an earlier call left; a new export " //$NON-NLS-1$
                + "was not run to replace it"; //$NON-NLS-1$
            return result;
        }
        result.verified = true;
        result.disposition = OVERWRITTEN;
        result.changedFileCount = 1;
        return result;
    }

    /**
     * Verifies that the export created or changed at least one file in its output directory.
     *
     * @param directory the output directory
     * @param before what {@link #captureDirectory(Path)} saw before the export ran
     * @return the verdict with the path, total size, newest modification time and changed file
     *         names, never {@code null}
     */
    public static Result verifyDirectory(Path directory, Before before)
    {
        Result result = new Result();
        result.path = directory == null ? null : directory.toString();
        if (before == null || !before.readable)
        {
            result.disposition = MISSING;
            result.reason = before == null ? "the state before the export was not captured" //$NON-NLS-1$
                : before.readError;
            return result;
        }
        Map<String, FileStamp> after;
        try
        {
            BasicFileAttributes attributes = Files.readAttributes(directory, BasicFileAttributes.class);
            if (!attributes.isDirectory())
            {
                result.disposition = MISSING;
                result.reason = "the path " + directory + " is not a directory"; //$NON-NLS-1$ //$NON-NLS-2$
                return result;
            }
            after = readFiles(directory);
        }
        catch (java.nio.file.NoSuchFileException absent)
        {
            result.disposition = MISSING;
            result.reason = "no output directory exists at " + directory; //$NON-NLS-1$
            return result;
        }
        catch (IOException | RuntimeException e)
        {
            result.disposition = MISSING;
            result.reason = "the output directory " + directory + " could not be read after the export: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage();
            return result;
        }
        List<String> created = new ArrayList<>();
        List<String> overwritten = new ArrayList<>();
        long totalBytes = 0L;
        Instant newest = null;
        for (Map.Entry<String, FileStamp> entry : after.entrySet())
        {
            FileStamp stamp = entry.getValue();
            totalBytes += stamp.sizeBytes;
            if (newest == null || stamp.modifiedAt.isAfter(newest))
            {
                newest = stamp.modifiedAt;
            }
            FileStamp old = before.files.get(entry.getKey());
            if (old == null)
            {
                created.add(entry.getKey());
            }
            else if (old.sizeBytes != stamp.sizeBytes || !old.modifiedAt.equals(stamp.modifiedAt))
            {
                overwritten.add(entry.getKey());
            }
        }
        result.sizeBytes = totalBytes;
        result.fileCount = after.size();
        result.modifiedAt = newest == null ? null : newest.toString();
        result.changedFileCount = created.size() + overwritten.size();
        result.createdFiles = head(created);
        result.overwrittenFiles = head(overwritten);
        if (result.changedFileCount == 0)
        {
            result.disposition = UNCHANGED;
            result.reason = "no file under " + directory + " was created or changed by this call " //$NON-NLS-1$ //$NON-NLS-2$
                + "(" + after.size() + " file(s), total " + totalBytes + " bytes); the contents may be " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "what an earlier export left; a new export was not run to replace it"; //$NON-NLS-1$
            return result;
        }
        result.verified = true;
        result.disposition = !before.exists || before.files.isEmpty() ? CREATED : OVERWRITTEN;
        return result;
    }

    /**
     * Reads every regular file under a directory, keyed by its forward-slash relative path.
     *
     * @param directory the directory
     * @return the map in walk order
     * @throws IOException when the tree cannot be listed
     */
    static Map<String, FileStamp> readFiles(Path directory) throws IOException
    {
        Map<String, FileStamp> files = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(directory))
        {
            walk.forEach(path -> {
                try
                {
                    if (vanishedEntryForTest != null && vanishedEntryForTest.test(path))
                    {
                        // A child removed after the walk listed it raises the same exception
                        // Files.readAttributes raises for a path that is no longer there.
                        throw new java.nio.file.NoSuchFileException(path.toString());
                    }
                    BasicFileAttributes attributes =
                        Files.readAttributes(path, BasicFileAttributes.class);
                    if (attributes.isRegularFile())
                    {
                        files.put(directory.relativize(path).toString().replace('\\', '/'),
                            new FileStamp(attributes.size(),
                                attributes.lastModifiedTime().toInstant()));
                    }
                }
                catch (IOException | RuntimeException e)
                {
                    throw new FileWalkFailure(e);
                }
            });
        }
        catch (FileWalkFailure failure)
        {
            if (failure.getCause() instanceof IOException)
            {
                throw (IOException)failure.getCause();
            }
            throw new IOException(failure.getCause());
        }
        return files;
    }

    private static List<String> head(List<String> names)
    {
        if (names.isEmpty())
        {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(
            names.subList(0, Math.min(names.size(), LIST_LIMIT))));
    }

    /** Carries a runtime failure out of the stream walk. */
    private static final class FileWalkFailure extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        FileWalkFailure(Throwable cause)
        {
            super(cause);
        }
    }
}
