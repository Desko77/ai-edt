/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The three outcomes of an export's write proof: a new file, a changed existing file and an
 * existing file nothing touched.
 * <p>
 * The defect F48 is about is an export that reports success because some file is at the requested
 * path. Only a before/after comparison can tell a product of this call from a leftover. These tests
 * exercise that comparison directly on real files and directories, without an infobase: the
 * platform call is simulated by the test writing (or not writing) the path.
 * </p>
 */
public class ExportVerificationTest
{
    private Path dir;

    @Before
    public void aScratchDirectory() throws IOException
    {
        dir = Files.createTempDirectory("export-proof"); //$NON-NLS-1$
    }

    @After
    public void theScratchDirectoryGoes() throws IOException
    {
        if (dir == null || !Files.exists(dir))
        {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(dir))
        {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (IOException ignored)
                {
                    // best effort cleanup
                }
            });
        }
    }

    private Path write(String name, String content) throws IOException
    {
        Path path = dir.resolve(name);
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
        return path;
    }

    @Test
    public void aMissingDirectoryIsAnEmptyBaselineNotAnUnreadableOne()
    {
        Path output = dir.resolve("not-created-yet"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureDirectory(output);

        assertTrue("an absent directory is a readable empty baseline", before.isReadable()); //$NON-NLS-1$
        assertFalse("and it is not there", before.exists); //$NON-NLS-1$
        assertNull("so there is nothing to explain", before.getReadError()); //$NON-NLS-1$
    }

    @Test
    public void aMissingFileIsAReadableEmptyBaselineNotAnUnreadableOne()
    {
        Path output = dir.resolve("not-created-yet.cf"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(output);

        assertTrue("an absent file is a readable empty baseline", before.isReadable()); //$NON-NLS-1$
        assertFalse("and it is not there", before.exists); //$NON-NLS-1$
        assertNull("so there is nothing to explain", before.getReadError()); //$NON-NLS-1$
    }

    @Test
    public void aFileWhoseStateCannotBeReadIsNotAFreeBaseline()
    {
        Path output = dir.resolve("x".repeat(300)); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(output);

        assertFalse("a name the file system refuses is no baseline", before.isReadable()); //$NON-NLS-1$
        assertNotNull("the unreadable snapshot says why", before.getReadError()); //$NON-NLS-1$
    }

    @Test
    public void aDirectoryWhoseTraversalFailsIsUnreadableNotAbsent() throws Exception
    {
        Path output = Files.createDirectory(dir.resolve("xml")); //$NON-NLS-1$
        write("xml/Goods.xml", "<Goods/>"); //$NON-NLS-1$ //$NON-NLS-2$
        ExportVerification.vanishedEntryForTest =
            path -> "Goods.xml".equals(String.valueOf(path.getFileName())); //$NON-NLS-1$
        try
        {
            ExportVerification.Before before = ExportVerification.captureDirectory(output);

            assertFalse("a walk cut short by a vanished child is no baseline", //$NON-NLS-1$
                before.isReadable());
            assertTrue("the root itself was read before the walk", before.exists); //$NON-NLS-1$
            assertNotNull("the failed snapshot says why", before.getReadError()); //$NON-NLS-1$
        }
        finally
        {
            ExportVerification.vanishedEntryForTest = null;
        }
    }

    @Test
    public void aNewFileProvesTheWriteCreatedIt() throws Exception
    {
        Path file = dir.resolve("new.cf"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);

        Files.write(file, "product".getBytes(StandardCharsets.UTF_8));
        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertTrue(result.verified);
        assertEquals(ExportVerification.CREATED, result.disposition);
        assertEquals(file.toString(), result.path);
        assertEquals(7L, result.sizeBytes);
        assertNotNull(result.modifiedAt);
        assertEquals(1, result.changedFileCount);
        assertNull(result.reason);
    }

    @Test
    public void anExistingFileWithNewContentProvesTheWriteOverwroteIt() throws Exception
    {
        Path file = write("old.cf", "old"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);

        Files.write(file, "new product".getBytes(StandardCharsets.UTF_8));
        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertTrue(result.verified);
        assertEquals(ExportVerification.OVERWRITTEN, result.disposition);
        assertEquals(11L, result.sizeBytes);
        assertNotNull(result.modifiedAt);
        assertEquals(1, result.changedFileCount);
    }

    @Test
    public void anExistingFileWithASameSizeWriteAndNewTimeProvesTheOverwrite() throws Exception
    {
        Path file = write("same-size.cf", "aaaa"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);
        FileTime later = FileTime.from(Instant.now().plusSeconds(60));
        Files.setLastModifiedTime(file, later);

        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertTrue("a changed modification time is a sign of a write", result.verified); //$NON-NLS-1$
        assertEquals(ExportVerification.OVERWRITTEN, result.disposition);
        assertEquals(4L, result.sizeBytes);
    }

    @Test
    public void anExistingFileLeftUnchangedIsNotProof() throws Exception
    {
        Path file = write("previous.cf", "earlier run"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);

        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertFalse("presence alone is not an export", result.verified); //$NON-NLS-1$
        assertEquals(ExportVerification.UNCHANGED, result.disposition);
        assertNotNull(result.reason);
        assertTrue(result.reason, result.reason.contains("earlier call")); //$NON-NLS-1$
        assertTrue(result.reason, result.reason.contains("not run")); //$NON-NLS-1$
        assertEquals(11L, result.sizeBytes);
        assertNotNull(result.modifiedAt);
    }

    @Test
    public void aMissingFileIsNotProof() throws Exception
    {
        Path file = dir.resolve("absent.cf"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);

        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertFalse(result.verified);
        assertEquals(ExportVerification.MISSING, result.disposition);
        assertNotNull(result.reason);
    }

    @Test
    public void anEmptyFileDoesNotProveACompletedWrite() throws Exception
    {
        Path file = dir.resolve("empty.cf"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureFile(file);
        Files.createFile(file);

        ExportVerification.Result result = ExportVerification.verifyFile(file, before);

        assertFalse(result.verified);
        assertEquals(ExportVerification.UNCHANGED, result.disposition);
        assertTrue(result.reason, result.reason.contains("empty")); //$NON-NLS-1$
    }

    @Test
    public void aDirectoryWithANewFileProvesTheWriteCreatedIt() throws Exception
    {
        Path output = Files.createDirectory(dir.resolve("xml")); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureDirectory(output);

        write("xml/Configuration.xml", "<Configuration/>"); //$NON-NLS-1$ //$NON-NLS-2$
        ExportVerification.Result result = ExportVerification.verifyDirectory(output, before);

        assertTrue(result.verified);
        assertEquals(ExportVerification.CREATED, result.disposition);
        assertEquals(1, result.fileCount);
        assertEquals(1, result.changedFileCount);
        assertEquals(16L, result.sizeBytes);
        assertEquals(java.util.List.of("Configuration.xml"), result.createdFiles); //$NON-NLS-1$
        assertNotNull(result.modifiedAt);
    }

    @Test
    public void aChangedFileInAnExistingDirectoryProvesTheWriteOverwroteIt() throws Exception
    {
        Path output = Files.createDirectory(dir.resolve("xml")); //$NON-NLS-1$
        Path existing = write("xml/Old.xml", "old"); //$NON-NLS-1$ //$NON-NLS-2$
        ExportVerification.Before before = ExportVerification.captureDirectory(output);

        Files.write(existing, "changed product".getBytes(StandardCharsets.UTF_8));
        ExportVerification.Result result = ExportVerification.verifyDirectory(output, before);

        assertTrue(result.verified);
        assertEquals(ExportVerification.OVERWRITTEN, result.disposition);
        assertEquals(1, result.changedFileCount);
        assertEquals(java.util.List.of("Old.xml"), result.overwrittenFiles); //$NON-NLS-1$
        assertEquals(15L, result.sizeBytes);
    }

    @Test
    public void anUntouchedDirectoryIsNotProof() throws Exception
    {
        Path output = Files.createDirectory(dir.resolve("xml")); //$NON-NLS-1$
        write("xml/Sequence.xml", "<Sequence/>"); //$NON-NLS-1$ //$NON-NLS-2$
        ExportVerification.Before before = ExportVerification.captureDirectory(output);

        ExportVerification.Result result = ExportVerification.verifyDirectory(output, before);

        assertFalse("a directory of leftovers is not this call's export", result.verified); //$NON-NLS-1$
        assertEquals(ExportVerification.UNCHANGED, result.disposition);
        assertNotNull(result.reason);
        assertTrue(result.reason, result.reason.contains("earlier export")); //$NON-NLS-1$
        assertEquals(1, result.fileCount);
        assertEquals(0, result.changedFileCount);
    }

    @Test
    public void aDirectoryCreatedByTheExportProvesIt() throws Exception
    {
        Path output = dir.resolve("fresh-xml"); //$NON-NLS-1$
        ExportVerification.Before before = ExportVerification.captureDirectory(output);

        Files.createDirectories(output);
        write("fresh-xml/Configuration.xml", "<Configuration/>"); //$NON-NLS-1$ //$NON-NLS-2$
        ExportVerification.Result result = ExportVerification.verifyDirectory(output, before);

        assertTrue(result.verified);
        assertEquals(ExportVerification.CREATED, result.disposition);
        assertEquals(1, result.fileCount);
    }
}
