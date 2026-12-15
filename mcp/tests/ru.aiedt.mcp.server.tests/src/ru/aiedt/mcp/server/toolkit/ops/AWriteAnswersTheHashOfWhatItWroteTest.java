/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The value a write answers about the text it wrote, and the guard a later protected edit makes of
 * it.
 * <p>
 * An agent that has just written a module already knows what the module holds; making it read the
 * module back only to prove nothing else touched it is a round trip that can lose a race. The answer
 * therefore carries {@code revisionDigest}, and the next edit can name it as
 * {@code expectedRevisionDigest}: a module that no longer hashes to it refuses the edit before a byte
 * is written, in the same non-destructive way the {@code expectedText} guard refuses a stale line
 * range.
 * </p>
 */
public class AWriteAnswersTheHashOfWhatItWroteTest
{
    private static final String PROJECT = "AiEdtWriteHashProbe"; //$NON-NLS-1$

    private static final String MODULE = "CommonModules/HashProbe/Module.bsl"; //$NON-NLS-1$

    private static final String[] MODULE_LINES = {
        "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()", // Процедура Тест()
        "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", // Значение = 1;
        "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b" // КонецПроцедуры
    };

    private static final String[] WRITTEN_LINES = {
        "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()", // Процедура Тест()
        "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", // Значение = 2;
        "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b" // КонецПроцедуры
    };

    private static Path root;

    private static IProject project;

    @BeforeClass
    public static void aProjectWithAModule() throws Exception
    {
        root = Files.createTempDirectory("aiedt-write-hash-probe"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        Files.createDirectories(projectDir);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        writeModule(MODULE_LINES);
    }

    @AfterClass
    public static void theProjectGoes() throws Exception
    {
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
        if (root != null)
        {
            try (var walk = Files.walk(root))
            {
                walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile)
                    .forEach(java.io.File::delete);
            }
        }
    }

    /** Every test sees the module as it was before any of them wrote. */
    @Before
    public void theModuleIsWrittenFresh() throws Exception
    {
        writeModule(MODULE_LINES);
    }

    private static void writeModule(String[] lines) throws Exception
    {
        IFile file = moduleFile();
        byte[] content = text(lines).getBytes(StandardCharsets.UTF_8);
        if (file.exists())
        {
            file.setContents(new ByteArrayInputStream(content), true, false, null);
        }
        else
        {
            IFolder source = project.getFolder("src"); //$NON-NLS-1$
            if (!source.exists())
            {
                source.create(true, true, null);
            }
            List<IFolder> missing = new ArrayList<>();
            for (IFolder folder = (IFolder)file.getParent(); folder != null && !folder.exists()
                && folder.getParent() instanceof IFolder; folder = (IFolder)folder.getParent())
            {
                missing.add(0, folder);
            }
            for (IFolder folder : missing)
            {
                folder.create(true, true, null);
            }
            file.create(new ByteArrayInputStream(content), true, null);
        }
    }

    private static IFile moduleFile()
    {
        return project.getFile(new org.eclipse.core.runtime.Path("src").append(MODULE)); //$NON-NLS-1$
    }

    private static String text(String[] lines)
    {
        StringBuilder text = new StringBuilder();
        for (String line : lines)
        {
            text.append(line).append('\n');
        }
        return text.toString();
    }

    /**
     * The SHA-256 of the module text, computed here rather than through the tool: a test that asked
     * the tool what its own hash should be would agree with any hash at all.
     *
     * @param lines the module lines, without separators
     * @return the hash as 64 lowercase hexadecimal characters
     */
    private static String sha256(List<String> lines) throws Exception
    {
        byte[] hash = MessageDigest.getInstance("SHA-256") //$NON-NLS-1$
            .digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        return HexFormat.of().formatHex(hash);
    }

    private static Map<String, String> args(String... pairs)
    {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static String replaceValue(String value)
    {
        return new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = " + value + ";")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---------- the field ----------

    /** A write answers the hash of the text it put on disk, of the text and nothing else. */
    @Test
    public void aWriteAnswersTheHashOfTheTextItWrote() throws Exception
    {
        String answer = replaceValue("2"); //$NON-NLS-1$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        String expected = sha256(Arrays.asList(WRITTEN_LINES));
        assertTrue("the answer has to carry the hash of the written text, got: " + answer, //$NON-NLS-1$
            answer.contains("revisionDigest: " + expected)); //$NON-NLS-1$
        assertEquals("the file holds that text", text(WRITTEN_LINES), //$NON-NLS-1$
            new String(Files.readAllBytes(moduleFile().getLocation().toFile().toPath()),
                StandardCharsets.UTF_8));
    }

    /**
     * A preview writes nothing, so it cannot answer the hash of a write; it answers the hash the
     * write would produce, under its own name.
     */
    @Test
    public void aPreviewAnswersTheHashItWouldWrite() throws Exception
    {
        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", //$NON-NLS-1$
            "dryRun", "true")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.contains("wouldBeRevisionDigest: " //$NON-NLS-1$
            + sha256(Arrays.asList(WRITTEN_LINES))));
        assertFalse("a preview did not write, so it has no revisionDigest of its own", //$NON-NLS-1$
            answer.contains("revisionDigest: ")); //$NON-NLS-1$
    }

    // ---------- the guard ----------

    /** The value from an earlier read is enough to protect the edit: no read is needed first. */
    @Test
    public void aProtectedEditWithTheRightHashSucceeds() throws Exception
    {
        String current = sha256(Arrays.asList(MODULE_LINES));
        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", //$NON-NLS-1$
            "expectedRevisionDigest", current)); //$NON-NLS-1$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        assertEquals(text(WRITTEN_LINES),
            new String(Files.readAllBytes(moduleFile().getLocation().toFile().toPath()),
                StandardCharsets.UTF_8));
    }

    /** A hash of some other text refuses the edit, and refuses it before anything is written. */
    @Test
    public void aWrongHashIsRefusedAndNothingIsWritten() throws Exception
    {
        byte[] before = Files.readAllBytes(moduleFile().getLocation().toFile().toPath());
        String stale = sha256(Arrays.asList(WRITTEN_LINES));

        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", //$NON-NLS-1$
            "expectedRevisionDigest", stale)); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("expectedRevisionDigest")); //$NON-NLS-1$
        assertTrue("the refusal names both hashes so a caller can see it is stale", //$NON-NLS-1$
            answer.contains(stale) && answer.contains(sha256(Arrays.asList(MODULE_LINES))));
        assertEquals("the refusal left the file alone", Arrays.toString(before), //$NON-NLS-1$
            Arrays.toString(Files.readAllBytes(moduleFile().getLocation().toFile().toPath())));
    }

    /**
     * The same guard covers a dry run: a preview is refused exactly as the write it previews, so a
     * caller never learns a diff that the real call would not make.
     */
    @Test
    public void aPreviewWithAStaleHashIsRefusedToo() throws Exception
    {
        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", //$NON-NLS-1$
            "expectedRevisionDigest", "0000000000000000000000000000000000000000000000000000000000000000", //$NON-NLS-1$
            "dryRun", "true")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("status: preview")); //$NON-NLS-1$
    }

    /**
     * A hash written by hand for an empty module protects the creation of a module file: the guard
     * compares against what the address holds, which is no line at all.
     */
    @Test
    public void anEmptyModuleHashesToTheHashOfNoLine() throws Exception
    {
        assertEquals(sha256(new ArrayList<>()), ModuleSourceWriter.revisionDigestOf(new ArrayList<>()));
    }
}
