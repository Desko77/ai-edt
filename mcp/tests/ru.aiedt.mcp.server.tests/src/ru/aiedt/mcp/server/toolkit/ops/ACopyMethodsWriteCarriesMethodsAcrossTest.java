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
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * {@code write_module_source(mode=copyMethods)}: named methods move from a source module into the
 * target, and the text travels inside EDT instead of through the caller.
 * <p>
 * A copy is never a blind text splice. The source is read once, every requested name is resolved
 * against that one snapshot, and the call ends before the write when a name is ambiguous in the
 * source, unterminated, or already declared in the target - a module with two methods of one name
 * is rejected by the runtime, and the copy does not overwrite what the target already has. A name
 * the source does not hold is reported and skipped; a call that would copy nothing at all is a
 * refusal, not a success with an empty list. The copy then walks the writer's usual road: preview,
 * syntax check, shrink guard, provider and {@code revisionDigest}.
 * </p>
 */
public class ACopyMethodsWriteCarriesMethodsAcrossTest
{
    private static final String PROJECT = "AiEdtCopyTargetProbe"; //$NON-NLS-1$

    private static final String OTHER_PROJECT = "AiEdtCopySourceProbe"; //$NON-NLS-1$

    private static final String SOURCE = "CommonModules/CopySource/Module.bsl"; //$NON-NLS-1$

    private static final String TARGET = "CommonModules/CopyTarget/Module.bsl"; //$NON-NLS-1$

    /** Two methods with a description and a directive, and a third the tests never ask for. */
    private static final String SOURCE_TEXT = "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Left()\n" // Процедура
        + "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n" // КонецПроцедуры
        + "\n" //$NON-NLS-1$
        + "// Builds the value\n" //$NON-NLS-1$
        + "&\u041d\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435\n" // &НаСервере
        + "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Build()\n" // Процедура
        + "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;\n" // Значение = 1;
        + "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n" // КонецПроцедуры
        + "\n" //$NON-NLS-1$
        + "\u0424\u0443\u043d\u043a\u0446\u0438\u044f Apply(\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435)\n" // Функция
        + "    \u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435;\n" // Возврат
        + "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n"; // КонецФункции

    private static final String TARGET_TEXT =
        "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Existing()\n" // Процедура
            + "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n"; // КонецПроцедуры

    private static Path root;

    private static IProject project;

    private static IProject otherProject;

    @BeforeClass
    public static void projectsWithModules() throws Exception
    {
        root = Files.createTempDirectory("aiedt-copy-methods-probe"); //$NON-NLS-1$
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = createProject(workspace, PROJECT);
        otherProject = createProject(workspace, OTHER_PROJECT);
    }

    @AfterClass
    public static void theProjectsGo() throws Exception
    {
        for (IProject each : Arrays.asList(project, otherProject))
        {
            if (each != null && each.exists())
            {
                each.delete(false, true, new NullProgressMonitor());
            }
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

    private static IProject createProject(IWorkspace workspace, String name) throws Exception
    {
        Path projectDir = root.resolve(name);
        Files.createDirectories(projectDir);
        IProject created = workspace.getRoot().getProject(name);
        IProjectDescription description = workspace.newProjectDescription(name);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        created.create(description, new NullProgressMonitor());
        created.open(new NullProgressMonitor());
        return created;
    }

    /** Every test starts from the two modules as they were. */
    @Before
    public void theModulesAreWrittenFresh() throws Exception
    {
        writeModule(project, SOURCE, SOURCE_TEXT);
        writeModule(project, TARGET, TARGET_TEXT);
        writeModule(otherProject, SOURCE, SOURCE_TEXT);
    }

    private static void writeModule(IProject owner, String path, String text) throws Exception
    {
        IFile file = moduleFile(owner, path);
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        if (file.exists())
        {
            file.setContents(new ByteArrayInputStream(content), true, false, null);
            return;
        }
        IFolder source = owner.getFolder("src"); //$NON-NLS-1$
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

    private static IFile moduleFile(IProject owner, String path)
    {
        return owner.getFile(new org.eclipse.core.runtime.Path("src").append(path)); //$NON-NLS-1$
    }

    private static String targetText() throws Exception
    {
        return new String(
            Files.readAllBytes(moduleFile(project, TARGET).getLocation().toFile().toPath()),
            StandardCharsets.UTF_8);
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

    private static String copy(String methodNames, String... extra)
    {
        Map<String, String> params = args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", TARGET, //$NON-NLS-1$
            "mode", "copyMethods", //$NON-NLS-1$ //$NON-NLS-2$
            "sourceModulePath", SOURCE, //$NON-NLS-1$
            "methodNames", methodNames); //$NON-NLS-1$
        for (int i = 0; i + 1 < extra.length; i += 2)
        {
            params.put(extra[i], extra[i + 1]);
        }
        return new ModuleSourceWriter().execute(params);
    }

    // ---------- what a copy lands ----------

    /** Two named methods arrive, with their description and directive, beside what was there. */
    @Test
    public void twoMethodsAreCopiedIntoTheTarget() throws Exception
    {
        String answer = copy("[\"Build\",\"Apply\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("copiedMethods: \"Build, Apply\"")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Copied methods (2)")); //$NON-NLS-1$
        assertFalse("nothing was missing", answer.contains("missingMethods")); //$NON-NLS-1$
        assertTrue("the field carries the hash of what it wrote", //$NON-NLS-1$
            answer.contains("revisionDigest: ")); //$NON-NLS-1$

        String text = targetText();
        assertTrue(text, text.contains("// Builds the value")); //$NON-NLS-1$
        assertTrue(text, text.contains("&\u041d\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435")); // &НаСервере
        assertTrue(text, text.contains("\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Build()")); // Процедура Build()
        assertTrue(text, text.contains("\u0424\u0443\u043d\u043a\u0446\u0438\u044f Apply(")); // Функция Apply(
        assertTrue("the method that was already there is untouched", //$NON-NLS-1$
            text.contains("\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Existing()")); // Процедура Existing()
        assertFalse("a method nobody asked for does not travel", //$NON-NLS-1$
            text.contains("Left()")); //$NON-NLS-1$
    }

    /** The source module may be in another open project. */
    @Test
    public void theSourceMayBeInAnotherProject() throws Exception
    {
        String answer = new ModuleSourceWriter().execute(args(
            "projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "modulePath", TARGET, //$NON-NLS-1$
            "mode", "copyMethods", //$NON-NLS-1$ //$NON-NLS-2$
            "sourceProjectName", OTHER_PROJECT, //$NON-NLS-1$
            "sourceModulePath", SOURCE, //$NON-NLS-1$
            "methodNames", "[\"Apply\"]")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("copiedMethods: Apply")); //$NON-NLS-1$
        assertTrue(targetText(),
            targetText().contains("\u0424\u0443\u043d\u043a\u0446\u0438\u044f Apply(")); // Функция Apply(
    }

    @Test
    public void aSavedWriteWithoutAReadyModelDoesNotClaimCleanValidation() throws Exception
    {
        String answer = copy("[\"Build\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("validationDiffStatus: notChecked")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("validationDiffScope: isolatedModuleBsl")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("may not include project-level undefined-variable findings")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("revisionDigest: ")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("status: error")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("validationDiffReason:")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("validationDiffReason: three-second validation budget expired") //$NON-NLS-1$
            || answer.contains("validationDiffReason: BSL validator unavailable") //$NON-NLS-1$
            || answer.contains("validationDiffReason: workspace background validation is busy") //$NON-NLS-1$
            || answer.contains("validationDiffReason: module validation is busy") //$NON-NLS-1$
            || answer.contains("validationDiffReason: module text")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**Module validation difference was not checked:**")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("get_project_errors")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("validationNewTotal:")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("Nothing to flag")); //$NON-NLS-1$
        assertTrue(targetText(), targetText().contains("Build()")); //$NON-NLS-1$
    }

    // ---------- what is reported, not copied ----------

    /** A name the source does not hold is listed, and the names it does hold still arrive. */
    @Test
    public void aNameMissingFromTheSourceIsListed() throws Exception
    {
        String answer = copy("[\"Build\",\"NoSuchMethod\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("copiedMethods: Build")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("missingMethods: NoSuchMethod")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Not found in the source module")); //$NON-NLS-1$
        assertTrue(targetText(), targetText().contains("\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Build()")); // Процедура Build()
    }

    /**
     * A copy that finds nothing is a refusal: an empty success would read as "copied nothing, all
     * fine" when the caller asked for methods that are somewhere else.
     */
    @Test
    public void aCopyThatFindsNothingIsRefused() throws Exception
    {
        byte[] before = Files.readAllBytes(moduleFile(project, TARGET).getLocation().toFile().toPath());

        String answer = copy("[\"NoSuchMethod\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("NoSuchMethod")); //$NON-NLS-1$
        assertEquals("nothing was written", Arrays.toString(before), //$NON-NLS-1$
            Arrays.toString(
                Files.readAllBytes(moduleFile(project, TARGET).getLocation().toFile().toPath())));
    }

    // ---------- what refuses before the write ----------

    /**
     * A name the target already declares refuses the whole call: neither it nor its companions are
     * written, and the refusal names the conflict.
     */
    @Test
    public void aNameTheTargetAlreadyDeclaresRefusesTheWholeCall() throws Exception
    {
        // Apply is in the source and now in the target too: that is the conflict a copy refuses.
        writeModule(project, TARGET, TARGET_TEXT
            + "\n\u0424\u0443\u043d\u043a\u0446\u0438\u044f Apply(\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435)\n" // Функция Apply(Значение)
            + "    \u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435;\n" // Возврат Значение;
            + "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n"); // КонецФункции
        byte[] before = Files.readAllBytes(moduleFile(project, TARGET).getLocation().toFile().toPath());

        String answer = copy("[\"Build\",\"Apply\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue("the conflict is named", answer.contains("Apply")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Nothing was written")); //$NON-NLS-1$
        assertEquals("the companion method was not written either", Arrays.toString(before), //$NON-NLS-1$
            Arrays.toString(
                Files.readAllBytes(moduleFile(project, TARGET).getLocation().toFile().toPath())));
    }

    /** One call copies at most the documented number of names, and the refusal states the cap. */
    @Test
    public void moreNamesThanTheCapIsRefused() throws Exception
    {
        StringBuilder names = new StringBuilder("["); //$NON-NLS-1$
        for (int i = 1; i <= ModuleSourceWriter.MAX_COPY_METHODS + 1; i++)
        {
            if (i > 1)
            {
                names.append(',');
            }
            names.append('"').append("Method").append(i).append('"'); //$NON-NLS-1$
        }
        names.append(']');

        String answer = copy(names.toString());

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("at most " + ModuleSourceWriter.MAX_COPY_METHODS)); //$NON-NLS-1$
        assertEquals("the target still holds only its own method", TARGET_TEXT, targetText()); //$NON-NLS-1$
    }

    // ---------- the writer's existing guards ----------

    /** A preview writes nothing, and names the methods it would take. */
    @Test
    public void aPreviewWritesNothing() throws Exception
    {
        String answer = copy("[\"Build\",\"Apply\"]", "dryRun", "true"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(answer, answer.contains("status: preview")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Methods this copy would take (2)")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("copiedMethods: \"Build, Apply\"")); //$NON-NLS-1$
        assertTrue("a preview has no write hash, only the hash it would write", //$NON-NLS-1$
            answer.contains("wouldBeRevisionDigest: ")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("revisionDigest: ")); //$NON-NLS-1$
        assertEquals("the preview wrote nothing", TARGET_TEXT, targetText()); //$NON-NLS-1$
    }

    /** The syntax check judges the copied text like any other write. */
    @Test
    public void anUnbalancedMethodIsRefusedByTheSyntaxCheck() throws Exception
    {
        writeModule(project, SOURCE,
            "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 Broken()\n" // Процедура Broken()
                + "    \u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1;\n" // Значение = 1;
                + "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n"); // КонецФункции

        String answer = copy("[\"Broken\"]"); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue("the answer names the syntax check", answer.contains("syntax")); //$NON-NLS-1$
        assertEquals("nothing was written", TARGET_TEXT, targetText()); //$NON-NLS-1$
    }
}
