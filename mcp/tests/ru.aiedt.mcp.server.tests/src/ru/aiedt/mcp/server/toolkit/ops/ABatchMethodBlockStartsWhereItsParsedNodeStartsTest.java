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
 * <p>
 * On the current base the control agrees and the annotated method does not: the parsed node starts
 * on {@code &НаСервере}, while the batch block starts on the declaration one line below. The
 * annotated test is therefore the red reproduction of that difference, and the control pins the
 * otherwise equal boundary.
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
