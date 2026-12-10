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

/**
 * Holds a caller's regular expression to the search's own time budget.
 * <p>
 * The budget used to be read only between files. A pattern whose quantifiers backtrack without
 * making progress - {@code (a+){20}b} on a long line of {@code a} that has no {@code b} - spends
 * its time inside a single {@link java.util.regex.Matcher#find()}, so a call that named no other
 * file could run for hours while the clock it was given went unread. The module text is now handed
 * to the matcher through a view that reads the clock, so the match itself stops; the answer has to
 * say so and name the module, or a truncated result would read as a complete one.
 * </p>
 * <p>
 * The same view must not alter what an ordinary pattern finds: the characters, their positions and
 * the order of the hits are whatever they were, and the regex flags (Cyrillic word classes and
 * Cyrillic case folding) are untouched.
 * </p>
 */
public class ARegexCannotOutrunTheSearchBudgetTest
{
    private static final String RUNAWAY_PROJECT = "AiEdtRunawayPatternProbe"; //$NON-NLS-1$

    private static final String RUNAWAY_MODULE = "CommonModules/Runaway/Module.bsl"; //$NON-NLS-1$

    /**
     * One line of a hundred {@code a} and no {@code b} anywhere: {@code (a+){20}b} has 100^20 ways
     * to split that line before it can give up on it. Measured on this JDK it is still matching
     * after twenty seconds, and the recursion depth is bounded by the twenty repetitions, so it
     * does not overflow the stack instead.
     */
    private static final String RUNAWAY_TEXT = "a".repeat(100) + "\r\n"; //$NON-NLS-1$

    private static final String ORDINARY_PROJECT = "AiEdtOrdinaryPatternProbe"; //$NON-NLS-1$

    private static final String ORDINARY_MODULE = "CommonModules/Probe/Module.bsl"; //$NON-NLS-1$

    private static final String ORDINARY_TEXT = "Процедура Первая() Экспорт\r\n" //$NON-NLS-1$
        + "\tВозврат 1;\r\n" //$NON-NLS-1$
        + "КонецПроцедуры\r\n" //$NON-NLS-1$
        + "Функция Вторая() Экспорт\r\n" //$NON-NLS-1$
        + "\tВозврат 2;\r\n" //$NON-NLS-1$
        + "КонецФункции\r\n"; //$NON-NLS-1$

    /** The tool's smallest budget: the schema floor of timeoutSeconds is five seconds. */
    private static final String SMALLEST_BUDGET_SECONDS = "5"; //$NON-NLS-1$

    private static Path runawayRoot;

    private static Path ordinaryRoot;

    private static IProject runawayProject;

    private static IProject ordinaryProject;

    /**
     * Opens two plain projects: one whose only module is the runaway line, and one whose only
     * module is ordinary BSL text. Each has a single module, so a deadline can only run out inside
     * this module's match - there is no other file boundary it could stop at first.
     *
     * @throws Exception when the workspace or the files cannot be made
     */
    @BeforeClass
    public static void twoProjectsWithOneModuleEach() throws Exception
    {
        runawayRoot = Files.createTempDirectory("aiedt-runaway-pattern"); //$NON-NLS-1$
        ordinaryRoot = Files.createTempDirectory("aiedt-ordinary-pattern"); //$NON-NLS-1$
        runawayProject = createProject(RUNAWAY_PROJECT, runawayRoot, RUNAWAY_MODULE, RUNAWAY_TEXT);
        ordinaryProject = createProject(ORDINARY_PROJECT, ordinaryRoot, ORDINARY_MODULE,
            ORDINARY_TEXT);
    }

    /**
     * Removes both projects and the directories under them.
     *
     * @throws Exception when the workspace cannot delete a project
     */
    @AfterClass
    public static void theProjectsGo() throws Exception
    {
        deleteProject(runawayProject);
        deleteProject(ordinaryProject);
        deleteTree(runawayRoot);
        deleteTree(ordinaryRoot);
    }

    /**
     * The runaway pattern is stopped inside the module near the five-second budget, and the answer
     * names that module and calls its hits incomplete.
     * <p>
     * The assertion allows twenty seconds so a loaded machine cannot fail it, and the same pattern
     * finishes nothing in twenty seconds on its own - so returning at all, let alone near five
     * seconds, is the match itself having been interrupted.
     * </p>
     */
    @Test
    public void aPatternThatBacktracksForeverIsStoppedInsideTheModule()
    {
        long started = System.nanoTime();
        String answer = new CodeTextSearcher().execute(args("projectName", RUNAWAY_PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", "(a+){20}b", "isRegex", "true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "timeoutSeconds", SMALLEST_BUDGET_SECONDS)); //$NON-NLS-1$
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        assertTrue("the call must come back near the 5s budget, not run the pattern out; "
                + "it took " + elapsedMillis + "ms. Answer: " + answer,
            elapsedMillis < 20000);
        assertTrue("the answer must carry the cut-short banner: " + answer,
            answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertTrue("the answer must name the module the pattern was matching in: " + answer,
            answer.contains(RUNAWAY_MODULE));
        assertTrue("the answer must say the result is incomplete: " + answer,
            answer.contains("incomplete")); //$NON-NLS-1$
    }

    /** An ordinary regex still finds the same two hits, on the same lines, in the same order. */
    @Test
    public void anOrdinaryRegexFindsTheSameHitsInTheSameOrder()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", ORDINARY_PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", "Возврат \\d", "isRegex", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse("an ordinary pattern must not be reported as cut short: " + answer,
            answer.contains("SCAN CUT SHORT")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("**Overall:** 2 hits across 1 modules")); //$NON-NLS-1$
        assertTrue("both hits must be reported on their own lines: " + answer, //$NON-NLS-1$
            answer.contains("**At line 2:**") && answer.contains("**At line 5:**")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the hits keep the order the scan found them in: " + answer, //$NON-NLS-1$
            answer.indexOf("**At line 2:**") < answer.indexOf("**At line 5:**")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the context must still show the matched line: " + answer, //$NON-NLS-1$
            answer.contains("2: \tВозврат 1;")); //$NON-NLS-1$
    }

    /**
     * Cyrillic word boundaries and Cyrillic case folding still apply: {@code \bвозврат\b} finds the
     * two capitalised {@code Возврат} lines of the same module. Both flags would have to be dropped
     * for this to answer nothing, as it did before the search learnt that 1C source is not ASCII.
     */
    @Test
    public void cyrillicWordClassesAndCaseFoldingAreUnchanged()
    {
        String answer = new CodeTextSearcher().execute(args("projectName", ORDINARY_PROJECT, //$NON-NLS-1$ //$NON-NLS-2$
            "query", "\\bвозврат\\b", "isRegex", "true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "outputMode", "count")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(answer, answer.contains("**Total hits:** 2 across **1** modules")); //$NON-NLS-1$
    }

    private static IProject createProject(String name, Path root, String modulePath, String text)
        throws Exception
    {
        Path projectDir = root.resolve(name);
        Path moduleFile = projectDir.resolve("src").resolve(modulePath); //$NON-NLS-1$
        Files.createDirectories(moduleFile.getParent());
        Files.write(moduleFile, ("﻿" + text).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(name);
        IProjectDescription description = workspace.newProjectDescription(name);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        return project;
    }

    private static void deleteProject(IProject project) throws Exception
    {
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
    }

    private static void deleteTree(Path root)
    {
        if (root == null)
        {
            return;
        }
        try (var walk = Files.walk(root))
        {
            walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile)
                .forEach(java.io.File::delete);
        }
        catch (IOException untouched)
        {
            // The temporary directory is the operating system's to clean.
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
}
