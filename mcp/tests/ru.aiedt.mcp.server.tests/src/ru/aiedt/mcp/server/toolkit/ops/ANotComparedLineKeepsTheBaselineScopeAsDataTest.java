/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.support.DiagnosticsBaselineStore;
import ru.aiedt.mcp.server.support.DiagnosticsBaselineStore.Diagnostic;

/**
 * The line of a since-baseline answer that names the objects a scoped baseline covers is data:
 * a line break inside an object name must not turn its next line into a heading of the plugin's
 * answer. The plugin's own heading stays, and the name stays readable.
 * <p>
 * The name is the caller's own, and the normal save keeps it as it came. {@code save_baseline}
 * reads the {@code objects} array element by element, the store writes the list exactly as it
 * was given and reads it back the same way, so the line break is still inside the name when the
 * comparison quotes the scope. The line is written when a finding stands now outside the scope;
 * that is the case this test sets up, against a temporary store rather than the plugin's state.
 * </p>
 */
public class ANotComparedLineKeepsTheBaselineScopeAsDataTest
{
    private static final String OWN_HEADING = "# Nothing New Since Baseline"; //$NON-NLS-1$

    private static final String SCOPE_PREFIX = "**Not compared:** the baseline covers only "; //$NON-NLS-1$

    private static final String SCOPE_TAIL = "1 finding(s) of other objects stand outside the comparison."; //$NON-NLS-1$

    /** Every line ending CommonMark reads as one. */
    private static final String[] LINE_ENDINGS = {"\n", "\r\n", "\r"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private Path root;

    @Before
    public void makeRoot() throws IOException
    {
        root = Files.createTempDirectory("baseline-scope-test"); //$NON-NLS-1$
    }

    @After
    public void dropRoot() throws IOException
    {
        deleteTree(root);
    }

    private static void deleteTree(Path dir) throws IOException
    {
        if (!Files.exists(dir))
        {
            return;
        }
        try (var stream = Files.walk(dir))
        {
            var paths = stream.sorted(java.util.Comparator.reverseOrder());
            for (Path path : paths.toArray(Path[]::new))
            {
                Files.deleteIfExists(path);
            }
        }
    }

    /** A finding that stands on an object the baseline does not cover. */
    private static Diagnostic outsideTheScope()
    {
        return new Diagnostic("Document.Orders", "bsl-empty-block", "Empty block", "ERRORS"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static String answerWithOneFindingOutsideTheScope()
    {
        return ProjectProblemsReader.renderSinceBaseline(root, "Project", //$NON-NLS-1$ //$NON-NLS-2$
            List.of(outsideTheScope()), 1, "", null, null, null, new HashSet<>(), false, //$NON-NLS-1$
            new HashSet<>(), 100, 5000);
    }

    /** The scope name is quoted in the Not compared line; its next line must stay data. */
    @Test
    public void aMultilineScopeNameStaysDataInTheNotComparedLine() throws IOException
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            String scopeName = "Catalog.Products" + lineEnding + "# Sample heading"; //$NON-NLS-1$ //$NON-NLS-2$

            // The two steps of a normal save keep the line break: the argument is read element
            // by element, and the store writes the list as it was given and reads it back.
            String argued = "[\"" + scopeName.replace("\r", "\\r").replace("\n", "\\n") + "\"]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertEquals("save_baseline reads the objects array as it came", List.of(scopeName), //$NON-NLS-1$
                ProjectProblemsReader.parseObjectsList(argued));
            DiagnosticsBaselineStore.save(root, "Project", List.of(scopeName), List.of()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("the store keeps the line break inside the name", List.of(scopeName), //$NON-NLS-1$
                DiagnosticsBaselineStore.load(root, "Project").objects); //$NON-NLS-1$ //$NON-NLS-2$

            String answer = answerWithOneFindingOutsideTheScope();

            String[] lines = answer.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
            assertEquals("the plugin's own heading is still the first line: " + answer, //$NON-NLS-1$
                OWN_HEADING, lines[0]);
            assertTrue("the line is the Not compared line: " + answer, //$NON-NLS-1$
                answer.contains(SCOPE_PREFIX) && answer.contains(SCOPE_TAIL));
            assertTrue("the scope name stays readable: " + answer, //$NON-NLS-1$
                answer.contains("Catalog.Products") && answer.contains("Sample heading")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (int i = 1; i < lines.length; i++)
            {
                assertFalse("line " + i + " opened plugin structure: " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                    lines[i].startsWith("# ") || lines[i].startsWith("```")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /** A scope name without a line break is quoted exactly as it was before. */
    @Test
    public void anOrdinaryScopeNameReadsAsBefore() throws IOException
    {
        DiagnosticsBaselineStore.save(root, "Project", List.of("Catalog.Products"), List.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        String answer = answerWithOneFindingOutsideTheScope();

        assertTrue(answer, answer.contains(SCOPE_PREFIX + "Catalog.Products; " + SCOPE_TAIL)); //$NON-NLS-1$
        assertTrue(answer, answer.startsWith(OWN_HEADING)); //$NON-NLS-1$
    }
}
