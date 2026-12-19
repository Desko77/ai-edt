/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.server.support.FailureShape;

/**
 * A caller's regex that recurses once per character used to end the tool call with a
 * {@link StackOverflowError} escaping the search: the per-file {@code catch (Exception)} did not
 * catch it, and the time budget never ran out because the stack went in milliseconds. The search
 * must refuse the call through its ordinary error answer, naming the argument and the cause, and
 * telling the agent what to change, while an ordinary deep-enough regex on a long line still
 * searches as before.
 */
public class ARegexStackOverflowIsARefusalTest
{
    private static final String PROJECT = "AiEdtRegexStackOverflowProbe"; //$NON-NLS-1$

    private static final String STACK_MODULE = "CommonModules/Stack/Module.bsl"; //$NON-NLS-1$

    /**
     * One line of 50000 {@code a}: {@code (a|a)*$} recurses one group iteration per character.
     * The depth a 1 MB stack holds depends on whether the regex engine is interpreted or
     * JIT-compiled (measured on this JDK: 2000 overflows cold, about 10000 overflows warm), so
     * the line is long enough to overflow the calling thread on the base in either state, and
     * the guarded worker's explicit 1 MB stack after the fix as well.
     */
    private static final String STACK_TEXT = "a".repeat(50000) + "\r\n"; //$NON-NLS-1$

    /** The caller-supplied pattern that recurses once per character. */
    private static final String STACK_PATTERN = "(a|a)*$"; //$NON-NLS-1$

    private static final String LONG_MODULE = "CommonModules/Long/Module.bsl"; //$NON-NLS-1$

    /** A correct complex pattern matches a single line thousands of characters long. */
    private static final String LONG_TEXT = "x".repeat(3000) + " Возврат 42; " //$NON-NLS-1$ //$NON-NLS-2$
        + "y".repeat(3000) + "\r\n"; //$NON-NLS-1$

    private static final String VALID_COMPLEX_PATTERN =
        "\\b(?:Возврат|Return)\\s+(?<value>\\d{1,4})\\b"; //$NON-NLS-1$

    private static final String DCS_PATH = "Reports/Probe/Templates/Main/Template.dcs"; //$NON-NLS-1$

    private static final String DCS_TEXT = "<dataSet><query>" + "a".repeat(50000) //$NON-NLS-1$ //$NON-NLS-2$
        + "</query></dataSet>\r\n"; //$NON-NLS-1$

    private static Path projectRoot;

    private static IProject project;

    /**
     * Opens a project with one module that overflows the stack on the bad pattern, one module with
     * a long ordinary line, and one DCS schema that overflows on the same pattern.
     *
     * @throws Exception when the workspace or the files cannot be made
     */
    @BeforeClass
    public static void aProjectWithTheThreeTexts() throws Exception
    {
        projectRoot = Files.createTempDirectory("aiedt-regex-stack"); //$NON-NLS-1$
        Path projectDir = projectRoot.resolve(PROJECT);
        writeFile(projectDir, STACK_MODULE, STACK_TEXT);
        writeFile(projectDir, LONG_MODULE, LONG_TEXT);
        writeFile(projectDir, DCS_PATH, DCS_TEXT);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        project = workspace.getRoot().getProject(PROJECT);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
    }

    /**
     * Removes the project and the directory under it.
     *
     * @throws Exception when the workspace cannot delete the project
     */
    @AfterClass
    public static void theProjectGoes() throws Exception
    {
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
        if (projectRoot != null)
        {
            try (var walk = Files.walk(projectRoot))
            {
                walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile)
                    .forEach(java.io.File::delete);
            }
            catch (IOException untouched)
            {
                // The temporary directory is the operating system's to clean.
            }
        }
    }

    /**
     * The crashing pattern is refused through the tool's ordinary error answer instead of letting
     * the {@link StackOverflowError} escape the search.
     */
    @Test
    public void aPatternThatExhaustsTheStackIsRefused()
    {
        String answer = search(STACK_PATTERN);

        assertTrue("the refusal must open with Error: so the result is isError: " + answer, //$NON-NLS-1$
            answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue("the refusal must reach the router's failure path", //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertFalse("the refusal must not be an internal report naming the class: " + answer, //$NON-NLS-1$
            answer.contains("StackOverflowError")); //$NON-NLS-1$
        assertTrue("the refusal must name the module where matching ran out of stack: " + answer, //$NON-NLS-1$
            answer.contains(STACK_MODULE));
    }

    /**
     * A valid regex with alternation, a named group, word boundaries and quantifiers still finds
     * its match in a line of more than six thousand characters.
     */
    @Test
    public void aValidComplexPatternStillSearchesTheLongLine()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", VALID_COMPLEX_PATTERN, "isRegex", "true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "outputMode", "count")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("a valid pattern must not be refused: " + answer, //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertTrue("the valid pattern must still find its one hit: " + answer, //$NON-NLS-1$
            answer.contains("**Total hits:** 1 across **1** modules")); //$NON-NLS-1$
    }

    /**
     * The refusal text names the offending argument, the cause and both ways out of it, so the
     * calling agent can fix its call rather than guess.
     */
    @Test
    public void theRefusalNamesTheArgumentAndSaysWhatToDo()
    {
        String answer = search(STACK_PATTERN);

        assertTrue("the refusal must name the regular expression argument: " + answer, //$NON-NLS-1$
            answer.contains("'query'")); //$NON-NLS-1$
        assertTrue("the refusal must say the pattern is too complex or the text is too large: " //$NON-NLS-1$
            + answer, answer.contains("too complex") //$NON-NLS-1$
                && answer.contains("text is too large")); //$NON-NLS-1$
        assertTrue("the refusal must say the stack ran out: " + answer, //$NON-NLS-1$
            answer.contains("ran out of stack")); //$NON-NLS-1$
        assertTrue("the refusal must say to simplify the pattern: " + answer, //$NON-NLS-1$
            answer.contains("Simplify the pattern")); //$NON-NLS-1$
        assertTrue("the refusal must say to narrow the search area: " + answer, //$NON-NLS-1$
            answer.contains("narrow the search area")); //$NON-NLS-1$
        assertTrue("the refusal must name the narrowing arguments: " + answer, //$NON-NLS-1$
            answer.contains("projectName") && answer.contains("metadataType") //$NON-NLS-1$ //$NON-NLS-2$
                && answer.contains("fileMask")); //$NON-NLS-1$
    }

    /**
     * The DCS search runs the same caller-supplied pattern over schema text and must refuse the
     * stack-exhausting one through the same error answer, not record it as an unreadable schema.
     */
    @Test
    public void theDcsSearchRefusesTheSameStackExhaustingPattern()
    {
        String answer = new DcsSearchTool().execute(args("projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", STACK_PATTERN, "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertTrue("the DCS refusal must open with Error: so the result is isError: " + answer, //$NON-NLS-1$
            answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue("the DCS refusal must reach the router's failure path", //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertFalse("the DCS refusal must not name the exception class: " + answer, //$NON-NLS-1$
            answer.contains("StackOverflowError")); //$NON-NLS-1$
        assertTrue("the DCS refusal must name the argument and the schema: " + answer, //$NON-NLS-1$
            answer.contains("'query'") && answer.contains(DCS_PATH)); //$NON-NLS-1$
    }

    private static String search(String pattern)
    {
        return new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", pattern, "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static void writeFile(Path projectDir, String modulePath, String text) throws IOException
    {
        Path moduleFile = projectDir.resolve("src").resolve(modulePath); //$NON-NLS-1$
        Files.createDirectories(moduleFile.getParent());
        Files.write(moduleFile, ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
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
}
