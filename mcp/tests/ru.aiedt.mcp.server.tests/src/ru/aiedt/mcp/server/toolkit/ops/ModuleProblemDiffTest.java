/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class ModuleProblemDiffTest
{
    @Test
    public void fixesAndNewErrorsAreSeparatedFromAnOldErrorThatMoved()
    {
        var before = List.of("header", "bad call", "old only", "end");
        var after = List.of("header", "insert", "bad call", "new only", "end");
        var diff = ModuleProblemDiff.compare(before, after,
            List.of(error(2, "old call"), error(3, "fixed")),
            List.of(error(3, "old call"), error(4, "broken")));

        assertEquals(1, diff.previous());
        assertEquals(1, diff.resolved());
        assertEquals(1, diff.newTotal());
        assertEquals(error(4, "broken"), diff.added().get(0).problem());
        assertFalse(diff.added().get(0).uncertain());
    }

    @Test
    public void insertionAndDeletionWithNoFindingChangesAreNotNewErrors()
    {
        var before = List.of("removed", "header", "bad call", "end");
        var after = List.of("header", "insert1", "insert2", "bad call", "end");
        var diff = ModuleProblemDiff.compare(before, after,
            List.of(error(3, "old call")), List.of(error(4, "old call")));

        assertEquals(1, diff.previous());
        assertEquals(0, diff.resolved());
        assertEquals(0, diff.newTotal());
        assertEquals(0, diff.uncertain());
    }

    @Test
    public void duplicateOnAnInsertedLineIsNewButOldOccurrencesAreNot()
    {
        var before = List.of("first call", "second call");
        var after = List.of("extra call", "first call", "second call");
        var diff = ModuleProblemDiff.compare(before, after,
            List.of(error(1, "same"), error(2, "same")),
            List.of(error(1, "same"), error(2, "same"), error(3, "same")));

        assertEquals(2, diff.previous());
        assertEquals(0, diff.resolved());
        assertEquals(1, diff.newTotal());
        assertEquals(1, diff.added().get(0).problem().line());
        assertFalse(diff.added().get(0).uncertain());
    }

    @Test
    public void duplicateOnIdenticalLinesHasAnUncertainLocation()
    {
        var diff = ModuleProblemDiff.compare(List.of("call", "call"), List.of("call", "call", "call"),
            List.of(error(1, "same"), error(2, "same")),
            List.of(error(1, "same"), error(2, "same"), error(3, "same")));

        assertEquals(2, diff.previous());
        assertEquals(1, diff.newTotal());
        assertTrue(diff.added().get(0).uncertain());
    }

    @Test
    public void aSecondIdenticalFindingOnNewTextIsReportedWithoutLosingTheFirst()
    {
        var before = List.of("header", "first call", "end");
        var after = List.of("header", "first call", "second call", "end");
        var diff = ModuleProblemDiff.compare(before, after,
            List.of(error(2, "same")), List.of(error(2, "same"), error(3, "same")));

        assertEquals(1, diff.previous());
        assertEquals(0, diff.resolved());
        assertEquals(1, diff.newTotal());
        assertEquals(3, diff.added().get(0).problem().line());
        assertFalse(diff.added().get(0).uncertain());
    }

    @Test
    public void aUniqueFindingFarBeyondThePreviewDiffBudgetIsStillMatchedAfterAnInsertedDuplicate()
    {
        List<String> before = new ArrayList<>();
        before.add("original call");
        for (int i = 0; i < 1100; i++)
        {
            before.add("old filler " + i);
        }
        before.add("far unique call");
        List<String> after = new ArrayList<>();
        after.add("new duplicate call");
        after.addAll(before);

        ModuleProblemDiff.Result diff = ModuleProblemDiff.compare(before, after,
            List.of(error(1, "same"), error(1102, "same")),
            List.of(error(1, "same"), error(2, "same"), error(1103, "same")));

        assertEquals(2, diff.previous());
        assertEquals(0, diff.resolved());
        assertEquals(1, diff.newTotal());
        assertEquals(1, diff.added().get(0).problem().line());
        assertFalse(diff.added().get(0).uncertain());
    }

    @Test
    public void responseShowsResolvedAndNewFindingsSeparately()
    {
        var oldFinding = error(2, "old failure");
        var newFinding = error(3, "new failure");
        String response = ModuleProblemDiff.render(List.of("header", "old", "end"),
            List.of("header", "insert", "new", "end"),
            ModuleProblemDiff.Validation.checked(List.of(oldFinding)),
            ModuleProblemDiff.Validation.checked(List.of(newFinding)));

        assertTrue(response, response.contains("validationDiffStatus: checked")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationDiffScope: isolatedModuleBsl")); //$NON-NLS-1$
        assertFalse(response, response.contains("validationDiffReason:")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationPrevious: 0")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationResolved: 1")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationNewTotal: 1")); //$NON-NLS-1$
        assertTrue(response, response.contains("**New module problems (after write):**")); //$NON-NLS-1$
        assertTrue(response, response.contains("**Previous module problems (before write):**")); //$NON-NLS-1$
        assertTrue(response, response.contains("**New module problems (after write):**\n" //$NON-NLS-1$
            + "- ERROR line 3 [test-check]: new failure")); //$NON-NLS-1$
        assertTrue(response, response.contains("**Previous module problems (before write):**\n" //$NON-NLS-1$
            + "- ERROR line 2 (original line 2) [test-check]: old failure")); //$NON-NLS-1$
        assertTrue(response, response.contains("may miss undefined-variable even at zero")); //$NON-NLS-1$
    }

    @Test
    public void checkedReportHasStructuredStatusWithoutAReason()
    {
        ModuleProblemDiff.Report report = ModuleProblemDiff.report(List.of("same"), List.of("same"),
            ModuleProblemDiff.Validation.checked(List.of()), ModuleProblemDiff.Validation.checked(List.of()));

        assertEquals("checked", report.status()); //$NON-NLS-1$
        assertNull(report.reason());
        assertTrue(report.body().contains("validationDiffStatus: checked")); //$NON-NLS-1$
        assertFalse(report.body().contains("validationDiffReason:")); //$NON-NLS-1$
    }

    @Test
    public void notCheckedReportCarriesStructuredReason()
    {
        ModuleProblemDiff.Report report = ModuleProblemDiff.notCheckedReport(List.of("same"),
            "module validation is busy"); //$NON-NLS-1$

        assertEquals("notChecked", report.status()); //$NON-NLS-1$
        assertEquals("module validation is busy", report.reason()); //$NON-NLS-1$
        assertTrue(report.body().contains("validationDiffStatus: notChecked")); //$NON-NLS-1$
    }

    @Test
    public void validationReportCarriesStatusAndReasonWithoutParsingItsBody()
    {
        ModuleProblemDiff.Report checked = ModuleProblemDiff.report(List.of("old"), List.of("new"),
            ModuleProblemDiff.Validation.checked(List.of()), ModuleProblemDiff.Validation.checked(List.of()));
        ModuleProblemDiff.Report notChecked = ModuleProblemDiff.report(List.of("old"), List.of("new"),
            ModuleProblemDiff.Validation.unavailable("validator busy"),
            ModuleProblemDiff.Validation.unavailable("validator busy")); //$NON-NLS-1$

        assertEquals("checked", checked.status()); //$NON-NLS-1$
        assertNull(checked.reason());
        assertEquals("notChecked", notChecked.status()); //$NON-NLS-1$
        assertEquals("validator busy", notChecked.reason()); //$NON-NLS-1$
    }

    @Test
    public void responsePreservesAnExistingFindingAndReportsAnAdditionalDuplicate()
    {
        var old = List.of(error(2, "same"));
        var now = List.of(error(2, "same"), error(3, "same"));
        String response = ModuleProblemDiff.render(List.of("first call", "end"),
            List.of("first call", "second call", "end"), ModuleProblemDiff.Validation.checked(old),
            ModuleProblemDiff.Validation.checked(now));

        assertTrue(response, response.contains("validationPrevious: 1")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationNewTotal: 1")); //$NON-NLS-1$
        assertTrue(response, response.contains("**New module problems (after write):**\n" //$NON-NLS-1$
            + "- ERROR line 2 [test-check]: same")); //$NON-NLS-1$
        assertTrue(response, response.contains("**Previous module problems (before write):**\n" //$NON-NLS-1$
            + "- ERROR line 3 (was line 2) [test-check]: same")); //$NON-NLS-1$
    }

    @Test
    public void previousFindingKeepsItsOriginalLineWhenTheLineMappingIsAmbiguous()
    {
        String response = ModuleProblemDiff.render(List.of("call", "call", "end"),
            List.of("call", "insert", "call", "end"),
            ModuleProblemDiff.Validation.checked(List.of(error(2, "same"))),
            ModuleProblemDiff.Validation.checked(List.of(error(1, "same"), error(3, "same"))));

        assertTrue(response, response.contains("**Previous module problems (before write):**\n" //$NON-NLS-1$
            + "- ERROR line 2 (original line 2) [test-check]: same")); //$NON-NLS-1$
    }

    @Test
    public void unavailableValidationNamesReasonAndDoesNotClaimZeroProblems()
    {
        String response = ModuleProblemDiff.render(List.of("old"), List.of("new"),
            ModuleProblemDiff.Validation.unavailable("validator timed out"),
            ModuleProblemDiff.Validation.unavailable("validator timed out"));

        assertTrue(response, response.contains("validationDiffStatus: notChecked")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationDiffScope: isolatedModuleBsl")); //$NON-NLS-1$
        assertTrue(response, response.contains("validator timed out")); //$NON-NLS-1$
        assertFalse(response, response.contains("validationNewTotal:")); //$NON-NLS-1$
        assertFalse(response, response.contains("Nothing to flag")); //$NON-NLS-1$
    }

    @Test
    public void aMissingSecondPassDoesNotRenderAZeroNewFindingCount()
    {
        String response = ModuleProblemDiff.render(List.of("old"), List.of("new"),
            ModuleProblemDiff.Validation.checked(List.of(error(1, "old failure"))),
            ModuleProblemDiff.Validation.unavailable("three-second validation budget expired"));

        assertTrue(response, response.contains("validationDiffStatus: notChecked")); //$NON-NLS-1$
        assertTrue(response, response.contains("validationDiffScope: isolatedModuleBsl")); //$NON-NLS-1$
        assertTrue(response, response.contains("may miss undefined-variable even at zero")); //$NON-NLS-1$
        assertTrue(response, response.contains("three-second validation budget expired")); //$NON-NLS-1$
        assertFalse(response, response.contains("validationNewTotal:")); //$NON-NLS-1$
        assertFalse(response, response.contains("**New module problems (after write):**")); //$NON-NLS-1$
    }

    @Test
    public void validatorExecutorAllowsOnlyOneConcurrentPass()
    {
        assertEquals(1, ModuleProblemDiff.maximumConcurrentPasses());
    }

    @Test
    public void changedLineWithAnIdenticalFindingIsCountedButItsMatchIsMarkedUncertain()
    {
        var diff = ModuleProblemDiff.compare(List.of("old"), List.of("new"),
            List.of(error(1, "same")), List.of(error(1, "same")));

        assertEquals(1, diff.previous());
        assertEquals(0, diff.newTotal());
        assertEquals(1, diff.uncertain());
    }

    @Test
    public void errorsTakePrecedenceOverWarningsAtTheDisplayLimit()
    {
        var problems = new ArrayList<ModuleProblemDiff.Finding>();
        problems.add(new ModuleProblemDiff.Finding(1, "WARNING", "first line warning", "warn"));
        for (int i = 0; i < ModuleProblemDiff.LIMIT + 2; i++)
        {
            problems.add(error(i + 2, "error " + i));
        }
        var diff = ModuleProblemDiff.compare(List.of(), List.of(), List.of(), problems);

        assertEquals(problems.size(), diff.newTotal());
        assertEquals(ModuleProblemDiff.LIMIT, diff.added().size());
        assertTrue(diff.truncated());
        assertTrue(diff.added().stream().allMatch(row -> "ERROR".equals(row.problem().severity())));
    }

    private static ModuleProblemDiff.Finding error(int line, String message)
    {
        return new ModuleProblemDiff.Finding(line, "ERROR", message, "test-check");
    }
}
