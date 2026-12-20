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
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.server.support.FailureShape;
import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * The regex stack guard also covers pattern compilation and the flexible-whitespace retry, while
 * ordinary short searches, flags, cancellation and partial results keep their contract. The tests
 * put an artificial {@link StackOverflowError} at those two places through package-private seams
 * and never build a pattern or an input meant to exhaust the stack.
 */
public class AGuardedRegexCompilationAndRetryTest
{
    private static final String PROJECT = "AiEdtRegexGuardFollowupProbe"; //$NON-NLS-1$

    private static final String MODULE = "CommonModules/Probe/Module.bsl"; //$NON-NLS-1$

    private static final String TEXT = "Процедура Первая() Экспорт\r\n" //$NON-NLS-1$
        + "\tВозврат 1;\r\n" //$NON-NLS-1$
        + "КонецПроцедуры\r\n"; //$NON-NLS-1$

    private static final String DCS_PATH = "Reports/Probe/Templates/Main/Template.dcs"; //$NON-NLS-1$

    private static final String DCS_TEXT = "<dataSet><query>Товары</query></dataSet>\r\n"; //$NON-NLS-1$

    /** Two ordinary tokens that the literal pass cannot find across the line break. */
    private static final String RETRY_QUERY = "Экспорт Возврат"; //$NON-NLS-1$

    private static Path projectRoot;

    private static IProject project;

    /**
     * Opens a small project with one BSL module and one DCS schema.
     *
     * @throws Exception when the workspace or the files cannot be made
     */
    @BeforeClass
    public static void aProjectWithShortTexts() throws Exception
    {
        projectRoot = Files.createTempDirectory("aiedt-regex-guard-followup"); //$NON-NLS-1$
        Path projectDir = projectRoot.resolve(PROJECT);
        writeFile(projectDir, MODULE, TEXT);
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

    /** A stack overflow while compiling the code-search pattern becomes the ordinary refusal. */
    @Test
    public void aStackOverflowWhileCompilingTheCodeSearchPatternIsRefused()
    {
        String answer = new CodeTextSearcher().execute(
            args("projectName", PROJECT, "query", "Возврат"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            (expression, flags) -> { throw new StackOverflowError("compile probe"); }, //$NON-NLS-1$
            pass -> { });

        assertRefusal(answer);
        assertTrue("the refusal must name the query argument: " + answer, //$NON-NLS-1$
            answer.contains("'query'")); //$NON-NLS-1$
    }

    /** A stack overflow while compiling the DCS pattern becomes the ordinary refusal. */
    @Test
    public void aStackOverflowWhileCompilingTheDcsPatternIsRefused()
    {
        String answer = new DcsSearchTool().execute(
            args("projectName", PROJECT, "query", "Товары"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            (expression, flags) -> { throw new StackOverflowError("compile probe"); }); //$NON-NLS-1$

        assertRefusal(answer);
        assertTrue("the refusal must name the query argument: " + answer, //$NON-NLS-1$
            answer.contains("'query'")); //$NON-NLS-1$
    }

    /**
     * A stack overflow in the flexible-whitespace retry becomes the same refusal, naming the query
     * rather than letting the error escape the tool call.
     */
    @Test
    public void aStackOverflowInTheFlexibleWhitespaceRetryIsRefused()
    {
        String answer = new CodeTextSearcher().execute(
            args("projectName", PROJECT, "query", RETRY_QUERY), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Pattern::compile, pass ->
            {
                if (pass == 2)
                {
                    throw new StackOverflowError("retry probe"); //$NON-NLS-1$
                }
            });

        assertRefusal(answer);
        assertTrue("the refusal must name the query argument: " + answer, //$NON-NLS-1$
            answer.contains("'query'")); //$NON-NLS-1$
    }

    /** The guarded retry still finds its ordinary literal match across a line break. */
    @Test
    public void theFlexibleWhitespaceRetryStillFindsItsLiteralMatch()
    {
        String answer = new CodeTextSearcher().execute(
            args("projectName", PROJECT, "query", RETRY_QUERY)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse("a successful search must not look failed: " + answer, //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertTrue(answer, answer.contains("_No exact match; retried with flexible whitespace")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**At line 1:**")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Процедура Первая() Экспорт")); //$NON-NLS-1$
    }

    /**
     * Cancellation raised before the retry still reaches the guarded retry and produces the
     * cancelled banner instead of an ordinary empty result or a failure.
     */
    @Test
    public void cancellationRaisedBeforeTheRetryStillReportsThePartialSearch()
    {
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        ToolCallScope.enter(ToolCallScope.forCancellation(flag));
        try
        {
            String answer = new CodeTextSearcher().execute(
                args("projectName", PROJECT, "query", RETRY_QUERY), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                Pattern::compile, pass ->
                {
                    if (pass == 2)
                    {
                        flag.cancel("the operator asked to stop"); //$NON-NLS-1$
                    }
                });

            assertTrue("the retry must surface the operator cancellation: " + answer, //$NON-NLS-1$
                answer.contains("_Search cancelled by the operator")); //$NON-NLS-1$
            assertFalse("a cancelled retry must not look like an ordinary failure: " + answer, //$NON-NLS-1$
                FailureShape.looksFailed(answer));
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /** An ordinary short DCS search still finds its hit after the compiler is guarded. */
    @Test
    public void anOrdinaryDcsSearchStillFindsItsMatch()
    {
        String answer = new DcsSearchTool().execute(
            args("projectName", PROJECT, "query", "Товары")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse("a successful DCS search must not look failed: " + answer, //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertTrue(answer, answer.contains("**Total:** 1 hits in 1 schema(s)")); //$NON-NLS-1$
    }

    /** An invalid short regex is still reported as a pattern syntax error, not as a guard failure. */
    @Test
    public void anInvalidPatternStillReportsAPatternSyntaxError()
    {
        String code = new CodeTextSearcher().execute(
            args("projectName", PROJECT, "query", "(", "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

        assertTrue(code, code.startsWith("Error: failed to compile the regex pattern '('")); //$NON-NLS-1$
        String dcs = new DcsSearchTool().execute(
            args("projectName", PROJECT, "query", "(", "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

        assertTrue(dcs, dcs.startsWith("Error: Invalid regex pattern '('")); //$NON-NLS-1$
    }

    private static void assertRefusal(String answer)
    {
        assertTrue("the refusal must open with Error: so the result is isError: " + answer, //$NON-NLS-1$
            answer.startsWith("Error:")); //$NON-NLS-1$
        assertTrue("the refusal must reach the router's failure path", //$NON-NLS-1$
            FailureShape.looksFailed(answer));
        assertFalse("the refusal must not name the exception class: " + answer, //$NON-NLS-1$
            answer.contains("StackOverflowError")); //$NON-NLS-1$
        assertTrue("the refusal must say the stack ran out: " + answer, //$NON-NLS-1$
            answer.contains("ran out of stack")); //$NON-NLS-1$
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
