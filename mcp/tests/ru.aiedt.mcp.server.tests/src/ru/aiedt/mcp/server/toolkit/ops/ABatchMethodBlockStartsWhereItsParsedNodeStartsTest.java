/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;

/**
 * The lines a batch returns are the lines the parsed method node covers.
 * <p>
 * The module is parsed through the BSL language's registered Xtext resource factory, the same
 * headless seam that parses a query without a project, into a real {@link Module} and real
 * {@link Method} nodes. The text then goes through the public {@code read_method_source}
 * {@code methodBatch} route against a plain file on disk. The annotated method is an ordinary
 * server procedure of a managed form; the second method is the control without a pragma.
 * </p>
 */
public class ABatchMethodBlockStartsWhereItsParsedNodeStartsTest
{
    private static final String PROJECT = "AiEdtBatchMethodPragmaProbe"; //$NON-NLS-1$

    private static final String MODULE_PATH = "Forms/BatchPragma/Module.bsl"; //$NON-NLS-1$

    private static final String SERVER_METHOD = "СерверныйМетод"; //$NON-NLS-1$

    private static final String CONTROL_METHOD = "ОбычныйМетод"; //$NON-NLS-1$

    private static final String TEXT = "&НаСервере\n" //$NON-NLS-1$
        + "Процедура СерверныйМетод()\n" //$NON-NLS-1$
        + "\tРезультат = 1;\n" //$NON-NLS-1$
        + "КонецПроцедуры\n" //$NON-NLS-1$
        + "\n" //$NON-NLS-1$
        + "Процедура ОбычныйМетод()\n" //$NON-NLS-1$
        + "\tРезультат = 2;\n" //$NON-NLS-1$
        + "КонецПроцедуры"; //$NON-NLS-1$

    private static final String[] LINES = TEXT.split("\n", -1); //$NON-NLS-1$

    private static Path root;

    private static IProject project;

    /**
     * Creates the plain workspace project and module file the batch route reads.
     *
     * @throws Exception when the project or file cannot be created
     */
    @BeforeClass
    public static void aProjectWithTheOrdinaryModuleOnDisk() throws Exception
    {
        root = Files.createTempDirectory("aiedt-batch-method-pragma"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        Path module = projectDir.resolve("src").resolve(MODULE_PATH); //$NON-NLS-1$
        Files.createDirectories(module.getParent());
        Files.write(module, TEXT.getBytes(StandardCharsets.UTF_8));
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
    }

    /**
     * Removes the project and its temporary directory.
     *
     * @throws Exception when the project or directory cannot be removed
     */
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

    /**
     * The real node includes its standard pragma, so the batch block has to include it too.
     *
     * @throws Exception when the module text cannot be parsed
     */
    @Test
    public void theBatchBlockOfAnAnnotatedMethodStartsAtThePragmaTheNodeStartsAt() throws Exception
    {
        Module module = parse(TEXT);
        Method method = BslModuleAccess.findMethod(module, SERVER_METHOD);
        assertNotNull("the BSL parser produced the annotated method node", method); //$NON-NLS-1$
        int startLine = BslModuleAccess.getStartLine(method);
        int endLine = BslModuleAccess.getEndLine(method);
        assertEquals("the node starts on the &НаСервере line", 1, startLine); //$NON-NLS-1$
        assertEquals("the node ends on КонецПроцедуры", 4, endLine); //$NON-NLS-1$

        String block = batchBlock(batchAnswer(), SERVER_METHOD);
        String[] emitted = block.split("\n", -1); //$NON-NLS-1$
        assertEquals("the batch block starts where the parsed node starts", LINES[startLine - 1], //$NON-NLS-1$
            emitted[0]);
        assertTrue("the batch block keeps the standard execution directive", //$NON-NLS-1$
            block.contains("&НаСервере")); //$NON-NLS-1$
        assertFalse("the batch block is not empty", block.isEmpty()); //$NON-NLS-1$
        assertEquals("the batch block ends where the parsed node ends", endLine, //$NON-NLS-1$
            startLine + emitted.length - 1);
        assertEquals("the whole parsed span is returned", //$NON-NLS-1$
            String.join("\n", java.util.Arrays.copyOfRange(LINES, startLine - 1, endLine)), block); //$NON-NLS-1$
    }

    /** The control without a pragma starts and ends exactly where its parsed node does. */
    @Test
    public void theBatchBlockOfThePlainControlCoversItsParsedNode() throws Exception
    {
        Module module = parse(TEXT);
        Method method = BslModuleAccess.findMethod(module, CONTROL_METHOD);
        assertNotNull("the BSL parser produced the control method node", method); //$NON-NLS-1$
        int startLine = BslModuleAccess.getStartLine(method);
        int endLine = BslModuleAccess.getEndLine(method);
        assertEquals("the control node starts on its declaration", 6, startLine); //$NON-NLS-1$
        assertEquals("the control node ends on КонецПроцедуры", 8, endLine); //$NON-NLS-1$

        String block = batchBlock(batchAnswer(), CONTROL_METHOD);
        String[] emitted = block.split("\n", -1); //$NON-NLS-1$
        assertEquals("the control block starts where its parsed node starts", LINES[startLine - 1], //$NON-NLS-1$
            emitted[0]);
        assertEquals("the control block ends where its parsed node ends", endLine, //$NON-NLS-1$
            startLine + emitted.length - 1);
        assertEquals("the control span is returned whole", //$NON-NLS-1$
            String.join("\n", java.util.Arrays.copyOfRange(LINES, startLine - 1, endLine)), block); //$NON-NLS-1$
    }

    @Test
    public void leadingAndInterleavedCommentsAndWhitespaceKeepTheModelBoundary() throws Exception
    {
        String unrelated = "// Module heading\n\n"; //$NON-NLS-1$
        String prefix = "\t// Leading method comment\n\t&НаКлиенте // &NotAnotherPragma\n\n" //$NON-NLS-1$
            + "\t// Between pragmas\n\t&Перед(\"Обработать\")\n\n\t// After the pragmas\n\n"; //$NON-NLS-1$
        assertModelBlock("Interleaved", unrelated + prefix + RUSSIAN_METHOD, prefix + RUSSIAN_METHOD); //$NON-NLS-1$
    }

    @Test
    public void consecutivePragmasStartAtTheFirstAmpersand() throws Exception
    {
        String expected = "&AtClient &Before(\"Target\")\n&AtServerNoContext\n" + ENGLISH_METHOD; //$NON-NLS-1$
        assertModelBlock("Consecutive", expected, expected); //$NON-NLS-1$
    }

    @Test
    public void aDetachedCommentIsNotLeadingDocumentationEvenForTheFirstMethod() throws Exception
    {
        String expected = "&AtServer\n\n" + ENGLISH_METHOD; //$NON-NLS-1$
        assertModelBlock("First", "// Module heading\n\t\n" + expected, expected); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void interceptionPragmasKeepTheirStringArgumentInBothLanguages() throws Exception
    {
        String[] pragmas = { "&Перед", "&После", "&Вместо", "&ИзменениеИКонтроль", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "&Before", "&After", "&Around", "&ChangeAndValidate" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (int i = 0; i < pragmas.length; i++)
        {
            String expected = pragmas[i] + "(\"Target\")\n" + ENGLISH_METHOD; //$NON-NLS-1$
            assertModelBlock("Interception" + i, expected, expected); //$NON-NLS-1$
        }
    }

    @Test
    public void multilinePragmaMayContainCommentAndPragmaCharactersInItsArgument() throws Exception
    {
        String expected = "&Before\n\t( // before the argument\n\t\"Part // &AtClient \"\"rest\"\"\"\n" //$NON-NLS-1$
            + "\t) // after the argument\n" + ENGLISH_METHOD; //$NON-NLS-1$
        assertModelBlock("Multiline", expected, expected); //$NON-NLS-1$
    }

    @Test
    public void aPragmaOnTheDeclarationLineKeepsThatMethodInTheBatch() throws Exception
    {
        String expected = "&AtServer\n\t&Before(\"Target\") " + ENGLISH_METHOD; //$NON-NLS-1$
        assertModelBlock("Inline", expected, expected); //$NON-NLS-1$
    }

    @Test
    public void aFirstLinePragmaSurvivesTabsCrLfAndByteOrderMark() throws Exception
    {
        String expected = "\t&НаСервере\n\t" + RUSSIAN_METHOD; //$NON-NLS-1$
        assertModelBlock("Bom", "\uFEFF" + expected.replace("\n", "\r\n"), expected); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void adjacentMethodsDoNotSharePragmasOrComments() throws Exception
    {
        String expected = "\t// Current method\n\t&AtServer\n" + ENGLISH_METHOD; //$NON-NLS-1$
        String foreign = "&AtClient\nProcedure Previous()\n\tValue = \"&Before\n" //$NON-NLS-1$
            + "\t|&After\"; // &Around\n\t// &ChangeAndValidate(\"NotAPragma\")\nEndProcedure // &AtClient\n"; //$NON-NLS-1$
        assertModelBlock("Adjacent", foreign + expected, expected); //$NON-NLS-1$
    }

    @Test
    public void preprocessorLinesAreHardBoundariesForTheBatch() throws Exception
    {
        String expected = "// Method comment\n&НаСервере\n" + RUSSIAN_METHOD; //$NON-NLS-1$
        String conditional = "// Outside conditional\n#Если Сервер Тогда\n" + expected + "\n#КонецЕсли"; //$NON-NLS-1$ //$NON-NLS-2$
        String region = "// Outside region\n#Область Example\n" + expected + "\n#КонецОбласти"; //$NON-NLS-1$ //$NON-NLS-2$
        assertModelBlock("Conditional", conditional, expected); //$NON-NLS-1$
        assertModelBlock("Region", region, expected); //$NON-NLS-1$
    }

    @Test
    public void controlledChangesAreNotInterpretedAcrossTheirMarkers() throws Exception
    {
        String path = writeModule("Controlled", "&ИзменениеИКонтроль(\"Target\")\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "#Вставка\n" + RUSSIAN_METHOD + "\n#КонецВставки\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "&НаКлиенте\n#Удаление\n" + ENGLISH_METHOD + "\n#КонецУдаления"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(RUSSIAN_METHOD, batchBlock(batchAnswer(path, "Example", false), "Example")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ENGLISH_METHOD, batchBlock(batchAnswer(path, "ExampleEn", false), "ExampleEn")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anIncompletePragmaDoesNotWidenTheMethodBlock() throws Exception
    {
        String path = writeModule("Incomplete", "&AtClient\n&Before(\"Target\"\n" + ENGLISH_METHOD); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ENGLISH_METHOD, batchBlock(batchAnswer(path, "ExampleEn", false), "ExampleEn")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anInvalidAmpersandLineBeforeAMethodDoesNotWidenItsBlock() throws Exception
    {
        String[] invalidPrefixes = { "&\n", "& 1\n", "&(\n", "& // Incomplete pragma\n", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "&\n\n", "&НаСервере\n&\n" }; //$NON-NLS-1$ //$NON-NLS-2$
        String plain = "Процедура ExampleEn()\nКонецПроцедуры"; //$NON-NLS-1$
        for (int i = 0; i < invalidPrefixes.length; i++)
        {
            String prefix = invalidPrefixes[i];
            // EDT can treat Async as a pragma name across a line break. Batch keeps the declaration.
            assertBatchRejectsAnIncompletePrefix("InvalidAsyncPrefix" + i, prefix, ENGLISH_METHOD); //$NON-NLS-1$
            assertBatchRejectsAnIncompletePrefix("InvalidPlainPrefix" + i, prefix, plain); //$NON-NLS-1$
        }
    }

    private static void assertBatchRejectsAnIncompletePrefix(String fixture, String prefix, String method)
        throws Exception
    {
        String next = "&AtServer\nProcedure Next()\nEndProcedure"; //$NON-NLS-1$
        String text = prefix + method + "\n" + next; //$NON-NLS-1$
        String path = writeModule(fixture, text);
        String answer = new MethodSourceReader().execute(Map.of("projectName", PROJECT, "modulePath", path, //$NON-NLS-1$ //$NON-NLS-2$
            "methodBatch", "[\"ExampleEn\",\"Next\",\"Missing\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(fixture, method, batchBlock(answer, "ExampleEn")); //$NON-NLS-1$
        assertEquals(fixture, next, batchBlock(answer, "Next")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**Methods available** (2):\n\n- ExampleEn\n- Next\n")); //$NON-NLS-1$
    }

    @Test
    public void invalidAmpersandLinesInAMethodBodyDoNotInterruptTheBatch() throws Exception
    {
        String previous = "Procedure Previous()\n\t&\n\t& 1\n\t&(\nEndProcedure"; //$NON-NLS-1$
        String path = writeModule("InvalidInBody", previous + "\n" + ENGLISH_METHOD); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = new MethodSourceReader().execute(Map.of("projectName", PROJECT, "modulePath", path, //$NON-NLS-1$ //$NON-NLS-2$
            "methodBatch", "[\"Previous\",\"ExampleEn\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(previous, batchBlock(answer, "Previous")); //$NON-NLS-1$
        assertEquals(ENGLISH_METHOD, batchBlock(answer, "ExampleEn")); //$NON-NLS-1$
    }

    @Test
    public void inlinePragmaArgumentDoesNotHideTheMethodParametersInParsedDocumentation() throws Exception
    {
        String name = "ExampleEn"; //$NON-NLS-1$
        String text = "// Runs the annotated method.\n// Parameters:\n" //$NON-NLS-1$
            + "// Input - String - The input text.\n// Count - Number - The requested count.\n" //$NON-NLS-1$
            + "&Before(\"Target\") Procedure ExampleEn(Input, Count)\nEndProcedure"; //$NON-NLS-1$
        String parsed = parsedDescription(batchAnswer(writeModule("InlineDoc", text), name, true)); //$NON-NLS-1$
        assertNotNull("the batch returns parsed documentation", parsed); //$NON-NLS-1$
        assertTrue(parsed, parsed.startsWith("Runs the annotated method.\n")); //$NON-NLS-1$
        assertTrue(parsed, parsed.contains("| Input | String | The input text. |")); //$NON-NLS-1$
        assertTrue(parsed, parsed.contains("| Count | Number | The requested count. |")); //$NON-NLS-1$
    }

    @Test
    public void parsedDocumentationUsesTheLeadingCommentOtherwiseKeepsTheOldBatchComment() throws Exception
    {
        String above = "// Above the pragma.\n"; //$NON-NLS-1$
        String between = "// Below the pragma.\n"; //$NON-NLS-1$
        String pragma = "&AtServer\n"; //$NON-NLS-1$
        assertDocumentation("DocAbove", above + pragma, "Above the pragma.", "Above the pragma."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertDocumentation("DocBelow", pragma + between, null, "Below the pragma."); //$NON-NLS-1$ //$NON-NLS-2$
        assertDocumentation("DocBoth", above + pragma + between, "Above the pragma.", "Above the pragma."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertDocumentation("DocNone", pragma, null, null); //$NON-NLS-1$
        assertDocumentation("DocDetached", above + "\n" + pragma, null, null); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final String RUSSIAN_METHOD = "Асинх Процедура Example()\n\tРезультат = 1;\nКонецПроцедуры"; //$NON-NLS-1$

    private static final String ENGLISH_METHOD = "Async Function ExampleEn()\n\tReturn 1;\nEndFunction"; //$NON-NLS-1$

    private static void assertModelBlock(String fixture, String text, String expected) throws Exception
    {
        String name = expected.endsWith("EndFunction") ? "ExampleEn" : "Example"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String path = writeModule(fixture, text);
        String single = renderSingleFromModel(text, path, name, false);
        int codeStart = single.indexOf("```bsl\n") + "```bsl\n".length(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("model-backed single read in " + fixture, expected, //$NON-NLS-1$
            single.substring(codeStart, single.indexOf("\n```", codeStart))); //$NON-NLS-1$
        assertEquals("batch in " + fixture, expected, batchBlock(batchAnswer(path, name, false), name)); //$NON-NLS-1$
    }

    private static void assertDocumentation(String fixture, String prefix, String singleDescription,
        String batchDescription) throws Exception
    {
        String text = prefix + ENGLISH_METHOD;
        String path = writeModule(fixture, text);
        String name = "ExampleEn"; //$NON-NLS-1$
        assertEquals("model-backed single documentation in " + fixture, singleDescription, //$NON-NLS-1$
            parsedDescription(renderSingleFromModel(text, path, name, true)));
        assertEquals("batch documentation in " + fixture, batchDescription, //$NON-NLS-1$
            parsedDescription(batchAnswer(path, name, true)));
    }

    private static String parsedDescription(String answer)
    {
        String header = "## Parsed Documentation\n\n"; //$NON-NLS-1$
        int start = answer.indexOf(header);
        return start < 0 ? null : answer.substring(start + header.length()).strip();
    }

    // No EDT project or UI is needed: the real Xtext node drives the unchanged single-read renderer.
    private static String renderSingleFromModel(String text, String path, String name, boolean includeDoc)
        throws Exception
    {
        String normalized = text.replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (normalized.startsWith("\uFEFF")) //$NON-NLS-1$
        {
            normalized = normalized.substring(1);
        }
        Method method = BslModuleAccess.findMethod(parse(normalized), name);
        assertNotNull("the BSL parser found " + name, method); //$NON-NLS-1$
        var render = MethodSourceReader.class.getDeclaredMethod("renderMethodViaEmf", Method.class, //$NON-NLS-1$
            String.class, String.class, boolean.class, List.class);
        render.setAccessible(true);
        return (String)render.invoke(new MethodSourceReader(), method, path, PROJECT, includeDoc,
            List.of(normalized.split("\n", -1))); //$NON-NLS-1$
    }

    private static String writeModule(String fixture, String text) throws Exception
    {
        String path = "Forms/" + fixture + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
        Path file = root.resolve(PROJECT).resolve("src").resolve(path); //$NON-NLS-1$
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
        return path;
    }

    private static String batchAnswer(String path, String name, boolean includeDoc)
    {
        return new MethodSourceReader().execute(Map.of("projectName", PROJECT, "modulePath", path, //$NON-NLS-1$ //$NON-NLS-2$
            "methodBatch", "[\"" + name + "\"]", "includeDoc", Boolean.toString(includeDoc))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * Parses a module through the BSL language's registered Xtext resource factory, with no project
     * or metadata behind the resource: a real parsed node, not a hand-built EMF mock.
     *
     * @param text the module text
     * @return the parsed module
     * @throws Exception when the resource cannot be loaded
     */
    private static Module parse(String text) throws Exception
    {
        IResourceServiceProvider provider = IResourceServiceProvider.Registry.INSTANCE
            .getResourceServiceProvider(BslModuleAccess.BSL_LOOKUP_URI);
        assertNotNull("the BSL language service provider is registered", provider); //$NON-NLS-1$
        IResourceFactory factory = provider.get(IResourceFactory.class);
        assertNotNull("the BSL resource factory is registered", factory); //$NON-NLS-1$
        ResourceSet set = new ResourceSetImpl();
        Resource resource = factory.createResource(URI.createURI("synthetic://batch-method-parity.bsl")); //$NON-NLS-1$
        set.getResources().add(resource);
        try (InputStream input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
        {
            resource.load(input, null);
        }
        assertTrue("the parse produced no resource errors: " + resource.getErrors(), //$NON-NLS-1$
            resource.getErrors().isEmpty());
        assertFalse("the parsed resource has contents", resource.getContents().isEmpty()); //$NON-NLS-1$
        Object parsed = resource.getContents().get(0);
        assertTrue("the root is a BSL Module, was " + parsed.getClass().getName(), //$NON-NLS-1$
            parsed instanceof Module);
        return (Module)parsed;
    }

    /**
     * Runs the public batch route against the plain file and returns its full response.
     *
     * @return the batch answer
     */
    private static String batchAnswer()
    {
        Map<String, String> args = new HashMap<>();
        args.put("projectName", PROJECT); //$NON-NLS-1$
        args.put("modulePath", MODULE_PATH); //$NON-NLS-1$
        args.put("methodBatch", "[\"" + SERVER_METHOD + "\",\"" + CONTROL_METHOD + "\"]"); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = new MethodSourceReader().execute(args);
        assertFalse(answer, answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("found: 2")); //$NON-NLS-1$
        return answer;
    }

    /**
     * Takes the verbatim BSL block the batch emits for one method.
     *
     * @param answer the batch response
     * @param methodName the method section name
     * @return the code lines without the closing fence
     */
    private static String batchBlock(String answer, String methodName)
    {
        String heading = "## " + methodName + "\n\n```bsl\n"; //$NON-NLS-1$ //$NON-NLS-2$
        int start = answer.indexOf(heading);
        assertTrue("the batch answer has a section for " + methodName + ": " + answer, start >= 0); //$NON-NLS-1$ //$NON-NLS-2$
        start += heading.length();
        int closing = answer.indexOf("\n```", start); //$NON-NLS-1$
        assertTrue("the section for " + methodName + " has a closing fence", closing >= 0); //$NON-NLS-1$ //$NON-NLS-2$
        return answer.substring(start, closing);
    }
}
