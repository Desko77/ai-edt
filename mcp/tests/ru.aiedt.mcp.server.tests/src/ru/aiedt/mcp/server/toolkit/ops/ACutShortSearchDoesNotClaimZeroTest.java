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
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * A search cut short before it finishes must not answer as a finished empty search, even when
 * no hit was collected. The same holds for a method-name search, which is the text search behind
 * {@code method_references}. A walk that finishes and finds nothing still says nothing matched.
 */
public class ACutShortSearchDoesNotClaimZeroTest
{
    private static final String PROJECT = "AiEdtCutShortSearchProbe"; //$NON-NLS-1$

    private static final String FIRST = "CommonModules/First/Module.bsl"; //$NON-NLS-1$

    private static final String LATER = "CommonModules/Later/Module.bsl"; //$NON-NLS-1$

    /**
     * One hundred {@code a} and no {@code b}. {@code (a+){20}b} is still matching this line after
     * twenty seconds, so a five-second budget ends inside the first module, before the later
     * module that holds the call has been read.
     */
    private static final String RUNAWAY = "a".repeat(100) + "\r\na\ta\r\n"; //$NON-NLS-1$

    private static final String CALL = "Процедура СообщитьПользователю() Экспорт\r\n" //$NON-NLS-1$
        + "\tСообщитьПользователю();\r\n" //$NON-NLS-1$
        + "КонецПроцедуры\r\n"; //$NON-NLS-1$

    private static Path root;

    private static IProject project;

    /**
     * Opens a project whose first module is the line a backtracking pattern cannot finish inside
     * the budget, and whose later module holds the call the walk never reaches.
     *
     * @throws Exception when the workspace or the files cannot be made
     */
    @BeforeClass
    public static void aRunawayModuleThenTheUnreadCall() throws Exception
    {
        root = Files.createTempDirectory("aiedt-cut-short-search"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        write(projectDir, FIRST, RUNAWAY);
        write(projectDir, LATER, CALL);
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
        if (root != null)
        {
            Files.walk(root).sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (IOException ignored)
                {
                    // The temp directory is disposable; a leftover does not change the assertion.
                }
            });
        }
    }

    /**
     * full, compact, count and files all say the scan stopped. None of them may say nothing
     * matched, and none may give a finished total of zero.
     */
    @Test
    public void aCutShortBeforeAnyHitIsNotAFinishedZero()
    {
        for (String mode : new String[] { "full", "count", "files" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertCutShort(mode, false);
        }
        assertCutShort("full", true); //$NON-NLS-1$
    }

    /**
     * The method-name search uses the same scan. A cut before the call is read is not a finished zero.
     */
    @Test
    public void aMethodNameSearchCutShortIsNotAFinishedZero()
    {
        String answer = search(true, "full", false); //$NON-NLS-1$
        assertTrue(answer, answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("CommonModules/First")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("Nothing matched.")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("**Overall:** 0 hits across")); //$NON-NLS-1$
        assertCollectedBeforeTheScanStopped(answer);
    }

    /**
     * The operator stops the walk before any file is read. The cancel banner is not a finished
     * empty search, so the body must not say nothing matched or give a finished total of zero.
     */
    @Test
    public void anOperatorCancelWithNoHitsIsNotAFinishedZero()
    {
        ToolCallScope.Cancellation flag = new ToolCallScope.Cancellation();
        ToolCallScope.enter(ToolCallScope.forCancellation(flag));
        try
        {
            String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
                "query", "СообщитьПользователю", "outputMode", "full"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                java.util.regex.Pattern::compile, pass ->
                {
                    if (pass == 1)
                    {
                        flag.cancel("the operator asked to stop"); //$NON-NLS-1$
                    }
                });
            assertTrue(answer, answer.contains("_Search cancelled by the operator")); //$NON-NLS-1$
            assertNotAFinishedZero(answer);
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /**
     * The exact pass finishes with no hit. The flexible-whitespace retry is still matching when
     * the budget runs out, so the answer must not say the search finished empty.
     */
    @Test
    public void aCutShortFlexibleRetryIsNotAFinishedZero()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", "Сообщить Пользователю", //$NON-NLS-1$ //$NON-NLS-2$
            "outputMode", "full", //$NON-NLS-1$ //$NON-NLS-2$
            "timeoutSeconds", "5"), //$NON-NLS-1$ //$NON-NLS-2$
            (expression, flags) -> expression.contains("\\s+") //$NON-NLS-1$
                ? java.util.regex.Pattern.compile("(a+){20}b") //$NON-NLS-1$
                : java.util.regex.Pattern.compile(expression, flags),
            pass -> {
            });
        assertTrue(answer, answer.contains("flexible-whitespace retry")); //$NON-NLS-1$
        assertNotAFinishedZero(answer);
    }

    /**
     * A {@link CoreException} from the flexible-whitespace walk is a failed walk, not a spent time
     * budget. The answer names that failure and must not tell the caller to raise timeoutSeconds,
     * say nothing matched, or give a finished total of zero.
     */
    @Test
    public void aRetryWalkFailureIsNotASpentBudget()
    {
        String answer = retryWithWalkFailure("src", "the retry walk could not read the module\n# Data heading"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer, answer.contains("the retry walk could not read the module\n\\# Data heading")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("walk failed")); //$NON-NLS-1$
        assertCollectedBeforeTheScanStopped(answer);
        assertFalse(answer, answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("timeoutSeconds")); //$NON-NLS-1$
        assertNotAFinishedZero(answer);
    }

    @Test
    public void aRetryWalkFailureAfterAHitReportsPartialResults()
    {
        String answer = retryWithWalkFailure("src/CommonModules/Later", "the retry walk stopped"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer, answer.contains("**Overall:** 1 hits across 1 modules")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("partial hits")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("walk failed: the retry walk stopped")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
    }

    private static String retryWithWalkFailure(String atPath, String message)
    {
        return new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", "a a", "outputMode", "full"), java.util.regex.Pattern::compile, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            new CodeTextSearcher.PassProbe()
            {
                @Override
                public void beforePass(int pass)
                {
                }

                @Override
                public void beforeVisit(int pass, IResource resource) throws CoreException
                {
                    if (pass == 2 && atPath.equals(resource.getProjectRelativePath().toString()))
                    {
                        throw new CoreException(new Status(IStatus.ERROR, "ru.aiedt.mcp.server", message)); //$NON-NLS-1$
                    }
                }
            });
    }

    /**
     * The retry banner counts files the retry itself scanned. A deadline that expires before the
     * retry opens a file is not the completed first pass's file count.
     */
    @Test
    public void aCutShortRetryCountsTheFilesItScanned()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", "Сообщить Пользователю", "outputMode", "full", "timeoutSeconds", "5"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            java.util.regex.Pattern::compile, new CodeTextSearcher.PassProbe()
            {
                @Override
                public void beforePass(int pass)
                {
                }

                @Override
                public long retryDeadline(long deadline)
                {
                    return System.nanoTime() - 1;
                }
            });
        assertTrue(answer, answer.contains("~0 files scanned so far")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("~2 files scanned so far")); //$NON-NLS-1$
        assertCollectedBeforeTheScanStopped(answer);
        assertFalse(answer, answer.contains("Nothing matched.")); //$NON-NLS-1$
    }

    /**
     * An interrupted retry thread is not a spent time budget. The answer must not say the scan
     * finished empty or advise raising timeoutSeconds.
     */
    @Test
    public void anInterruptedRetryIsNotASpentBudget()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", "Сообщить Пользователю", //$NON-NLS-1$ //$NON-NLS-2$
            "outputMode", "full", //$NON-NLS-1$ //$NON-NLS-2$
            "timeoutSeconds", "5"), //$NON-NLS-1$ //$NON-NLS-2$
            java.util.regex.Pattern::compile, pass ->
            {
                if (pass == 2)
                {
                    Thread.currentThread().interrupt();
                }
            });
        assertTrue(answer, answer.contains("interrupted")); //$NON-NLS-1$
        assertCollectedBeforeTheScanStopped(answer);
        assertFalse(answer, answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("timeoutSeconds")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("Nothing matched.")); //$NON-NLS-1$
        assertFalse(answer,
            answer.contains("**Total hits:** 0 across") || answer.contains("**Overall:** 0 hits across")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A walk that finishes and finds nothing still says so. The cut-short banner is not added to a
     * completed empty search.
     */
    @Test
    public void aFinishedEmptySearchStillSaysNothingMatched()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", "ПроцедураКоторойНет", "outputMode", "full")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(answer, answer.contains("Nothing matched.")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
    }

    private static void assertCutShort(String outputMode, boolean compact)
    {
        String answer = search(false, outputMode, compact);
        assertTrue(outputMode + " compact=" + compact + ": " + answer, //$NON-NLS-1$ //$NON-NLS-2$
            answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertNotAFinishedZero(answer);
        assertTrue(outputMode + " must name the module the walk did not finish: " + answer, //$NON-NLS-1$
            answer.contains("CommonModules/First")); //$NON-NLS-1$
    }

    private static void assertNotAFinishedZero(String answer)
    {
        assertFalse("must not claim a finished empty search: " + answer, //$NON-NLS-1$
            answer.contains("Nothing matched.")); //$NON-NLS-1$
        assertFalse("must not give a finished zero: " + answer, //$NON-NLS-1$
            answer.contains("**Total hits:** 0 across") || answer.contains("**Overall:** 0 hits across")); //$NON-NLS-1$ //$NON-NLS-2$
        assertCollectedBeforeTheScanStopped(answer);
    }

    /** A scan that stopped before any hit must say the zero was collected, not finished. */
    private static void assertCollectedBeforeTheScanStopped(String answer)
    {
        assertTrue("a zero collected before the scan stopped must say so: " + answer, //$NON-NLS-1$
            answer.contains("collected before the scan stopped")); //$NON-NLS-1$
    }

    /**
     * The pattern is still matching the first module when the five-second budget runs out. The
     * later module, which holds the call, is never read, so a collected count of zero is not a
     * finished empty search. A method-name search is the same scan with a whole word.
     */
    private static String search(boolean wholeWord, String outputMode, boolean compact)
    {
        String query = "СообщитьПользователю|(a+){20}b"; //$NON-NLS-1$
        return new CodeTextSearcher().execute(args("projectName", PROJECT, //$NON-NLS-1$
            "query", query, //$NON-NLS-1$
            "isRegex", "true", //$NON-NLS-1$ //$NON-NLS-2$
            "wholeWord", Boolean.toString(wholeWord), //$NON-NLS-1$
            "outputMode", outputMode, //$NON-NLS-1$
            "compact", Boolean.toString(compact), //$NON-NLS-1$
            "timeoutSeconds", "5")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void write(Path projectDir, String modulePath, String text) throws IOException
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
