/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * What {@code write_module_source(dryRun=true)} says about the change it would make.
 * <p>
 * The preview used to answer with line counts only, so a replacement that keeps the line count -
 * the commonest edit there is - was invisible. These tests pin the answer to the change itself: a
 * replaced line appears as its own {@code -} and {@code +} line with the number it stands on, a
 * change cut at the documented cap says so and states the real total, and a preview leaves the file
 * exactly as it was.
 * </p>
 */
public class TheDryRunShowsTheExactChangeTest
{
    private static final String PROJECT = "AiEdtDryRunProbe"; //$NON-NLS-1$

    private static final String MODULE = "CommonModules/DryRunProbe/Module.bsl"; //$NON-NLS-1$

    /** The module the preview is asked about; the replacement keeps the line count. */
    private static final String[] MODULE_LINES = {
        "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()", // Процедура Тест()
        "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", // Значение = 1;
        "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b" // КонецПроцедуры
    };

    private static Path root;

    private static IProject project;

    @BeforeClass
    public static void aProjectWithAModule() throws Exception
    {
        root = Files.createTempDirectory("aiedt-dry-run-probe"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        Files.createDirectories(projectDir);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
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

    /** Every test starts from the module as it was, so each one sees the same change. */
    @Before
    public void theModuleIsWrittenFresh() throws Exception
    {
        IFile file = moduleFile();
        if (file.exists())
        {
            file.setContents(new java.io.ByteArrayInputStream(bytes(MODULE_LINES)), true, false, null);
        }
        else
        {
            createFolders(file);
            file.create(new java.io.ByteArrayInputStream(bytes(MODULE_LINES)), true, null);
        }
    }

    @After
    public void theModuleIsWrittenBack() throws Exception
    {
        // The workspace is shared with every other test in this launch; leave the module as found.
        theModuleIsWrittenFresh();
    }

    private static IFile moduleFile()
    {
        return project.getFile(new org.eclipse.core.runtime.Path("src").append(MODULE)); //$NON-NLS-1$
    }

    private static byte[] bytes(String[] lines)
    {
        StringBuilder text = new StringBuilder();
        for (String line : lines)
        {
            text.append(line).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void createFolders(IFile file) throws Exception
    {
        IFolder source = project.getFolder("src"); //$NON-NLS-1$
        if (!source.exists())
        {
            source.create(true, true, null);
        }
        IFolder parent = (IFolder)file.getParent();
        List<IFolder> missing = new ArrayList<>();
        for (IFolder folder = parent; folder != null && !folder.exists()
            && folder.getParent() instanceof IFolder; folder = (IFolder)folder.getParent())
        {
            missing.add(0, folder);
        }
        for (IFolder folder : missing)
        {
            folder.create(true, true, null);
        }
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

    private static List<String> lines(String... values)
    {
        return new ArrayList<>(Arrays.asList(values));
    }

    // ---------- the diff of one change ----------

    /**
     * A replacement that keeps the line count is the case the old preview could not show: the line
     * that leaves and the line that arrives are both printed, each with its own number.
     */
    @Test
    public void aOneLineReplacementShowsBothLinesWithTheirNumbers()
    {
        ModuleSourceWriter.ChangeSummary change = ModuleSourceWriter.summarizeChange(
            lines("\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()",
                "    x = 1;", "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b"),
            lines("\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()",
                "    x = 2;", "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b"));

        assertEquals("one line leaves", 1, change.removed); //$NON-NLS-1$
        assertEquals("one line arrives", 1, change.added); //$NON-NLS-1$
        assertFalse("a change this small is not cut", change.truncated); //$NON-NLS-1$
        assertTrue(change.markdown, change.markdown.contains("- 2:     x = 1;")); //$NON-NLS-1$
        assertTrue(change.markdown, change.markdown.contains("+ 2:     x = 2;")); //$NON-NLS-1$
        assertTrue("the lines around it are shown with their numbers", //$NON-NLS-1$
            change.markdown.contains("  1: \u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0422\u0435\u0441\u0442()"));
        assertTrue("the hunk names the range it covers", //$NON-NLS-1$
            change.markdown.contains("### Hunk 1 (old 1-3, new 1-3)"));
    }

    /** Two changes far apart are two hunks, each with its own range. */
    @Test
    public void everyChangeFarApartGetsItsOwnHunk()
    {
        List<String> before = new ArrayList<>();
        List<String> after = new ArrayList<>();
        for (int i = 1; i <= 40; i++)
        {
            before.add("line " + i); //$NON-NLS-1$
            after.add(i == 3 || i == 30 ? "changed " + i : "line " + i); //$NON-NLS-1$ //$NON-NLS-2$
        }

        ModuleSourceWriter.ChangeSummary change = ModuleSourceWriter.summarizeChange(before, after);

        assertEquals(2, change.removed);
        assertEquals(2, change.added);
        assertFalse(change.truncated);
        assertTrue(change.markdown, change.markdown.contains("### Hunk 1 ")); //$NON-NLS-1$
        assertTrue(change.markdown, change.markdown.contains("### Hunk 2 ")); //$NON-NLS-1$
        assertTrue("the first change is shown where it happens", //$NON-NLS-1$
            change.markdown.contains("- 3: line 3")); //$NON-NLS-1$
        assertTrue("the second change is shown where it happens", //$NON-NLS-1$
            change.markdown.contains("- 30: line 30")); //$NON-NLS-1$
        assertTrue(change.markdown, change.markdown.contains("+ 30: changed 30")); //$NON-NLS-1$
    }

    /**
     * A change above the cap is cut, and the answer says the cap and the real number of changed
     * lines instead of quietly reading as a complete diff.
     */
    @Test
    public void aChangeAboveTheCapIsCutAndSaysSo()
    {
        List<String> before = new ArrayList<>();
        List<String> after = new ArrayList<>();
        for (int i = 1; i <= 100; i++)
        {
            before.add("before " + i); //$NON-NLS-1$
            after.add("after " + i); //$NON-NLS-1$
        }

        ModuleSourceWriter.ChangeSummary change = ModuleSourceWriter.summarizeChange(before, after);

        assertEquals(100, change.removed);
        assertEquals(100, change.added);
        assertTrue("200 changed lines do not fit the cap", change.truncated); //$NON-NLS-1$
        assertTrue(change.markdown, change.markdown.contains(
            "_Diff capped at " + ModuleSourceWriter.MAX_DIFF_CHANGED_LINES + " changed lines: " //$NON-NLS-1$ //$NON-NLS-2$
                + "200 changed in total (100 removed, 100 added)._"));
        int shown = 0;
        for (String line : change.markdown.split("\n")) //$NON-NLS-1$
        {
            if (line.startsWith("- ") || line.startsWith("+ ")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                shown++;
            }
        }
        assertEquals("the cap is the number of changed lines shown", //$NON-NLS-1$
            ModuleSourceWriter.MAX_DIFF_CHANGED_LINES, shown);
        assertFalse("the first changed line is in the cut diff", //$NON-NLS-1$
            change.markdown.contains("- 100: before 100")); //$NON-NLS-1$
    }

    /** Text that would not change has no diff, and says nothing it cannot back. */
    @Test
    public void theSameTextHasNoDiff()
    {
        ModuleSourceWriter.ChangeSummary change = ModuleSourceWriter.summarizeChange(
            lines("a", "b"), lines("a", "b"));

        assertEquals(0, change.removed);
        assertEquals(0, change.added);
        assertFalse(change.truncated);
        assertEquals("", change.markdown); //$NON-NLS-1$
    }

    // ---------- the answer the tool gives ----------

    /**
     * The preview the caller actually receives carries the diff, and the file keeps the text it
     * had: a preview that wrote would make the diff a report of a change already made.
     */
    @Test
    public void thePreviewCarriesTheDiffAndWritesNothing() throws Exception
    {
        byte[] before = Files.readAllBytes(moduleFile().getLocation().toFile().toPath());

        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;", //$NON-NLS-1$
            "dryRun", "true")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.contains("status: preview")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("removedLines: 1")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("addedLines: 1")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("diffCapped: false")); //$NON-NLS-1$
        assertTrue(answer, answer.contains(
            "- 2:     \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;")); //$NON-NLS-1$
        assertTrue(answer, answer.contains(
            "+ 2:     \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2;")); //$NON-NLS-1$
        assertEquals("the preview wrote nothing", Arrays.toString(before), //$NON-NLS-1$
            Arrays.toString(Files.readAllBytes(moduleFile().getLocation().toFile().toPath())));
    }

    /** A preview of a write that would leave the same text says so, plainly. */
    @Test
    public void aPreviewThatWouldChangeNothingSaysSo() throws Exception
    {
        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", MODULE, //$NON-NLS-1$
            "mode", "searchReplace", //$NON-NLS-1$ //$NON-NLS-2$
            "oldSource", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "source", "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;", //$NON-NLS-1$
            "dryRun", "true")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.contains("No line would change")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("### Hunk")); //$NON-NLS-1$
    }
}
