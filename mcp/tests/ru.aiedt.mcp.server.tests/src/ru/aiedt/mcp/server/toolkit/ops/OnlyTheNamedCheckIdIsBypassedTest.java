/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A caller may let through the findings of the pre-update scan it knows are not its task, and only
 * those: the named check ids are bypassed, every other finding still stops the update, and the
 * answer names what was let through.
 * <p>
 * The reported case was an old {@code form-handler-no-event} finding in a large salary project: the
 * update stopped until the owner said "ignore", because the only override skipped the whole scan.
 * The narrow override is a check id, so what is asserted here is that the narrowness is real - a
 * different id, an unknown id, or a finding outside the read window all still stop the call - and
 * that the bypassed findings reach the answer the owner can be told about.
 * </p>
 */
public class OnlyTheNamedCheckIdIsBypassedTest
{
    private static final String BLOCKING = "mdo-help-page-missing-html"; //$NON-NLS-1$
    private static final String NAMED = "form-handler-no-event"; //$NON-NLS-1$

    private static Map<String, Object> finding(String check, String file, int line)
    {
        Map<String, Object> finding = new LinkedHashMap<>();
        finding.put("file", file); //$NON-NLS-1$
        finding.put("fqn", ""); //$NON-NLS-1$ //$NON-NLS-2$
        finding.put("check", check); //$NON-NLS-1$
        finding.put("severity", "ERROR"); //$NON-NLS-1$ //$NON-NLS-2$
        finding.put("line", Integer.valueOf(line)); //$NON-NLS-1$
        finding.put("message", "test finding"); //$NON-NLS-1$ //$NON-NLS-2$
        return finding;
    }

    private static ValidateForExportTool.ExportScan scan(List<Map<String, Object>> findings)
    {
        return new ValidateForExportTool.ExportScan(findings.size(), 7, findings, false, 25, null);
    }

    private static JsonObject body(String json)
    {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    /** The named check id alone is let through; the other finding still stops the update. */
    @Test
    public void onlyTheNamedCheckIdIsLetThrough()
    {
        DatabaseUpdater.ExportScanOutcome outcome = DatabaseUpdater.classifyScan(
            scan(List.of(finding(NAMED, "src/Catalogs/A/Forms/F/Form.form", 12), //$NON-NLS-1$
                finding(BLOCKING, "src/Catalogs/B/B.mdo", 40))), //$NON-NLS-1$
            List.of(NAMED));

        assertNotNull("a finding the caller did not name still stops the update", outcome.refusal); //$NON-NLS-1$
        JsonObject refusal = body(outcome.refusal);
        assertEquals(1, refusal.get("findingsCount").getAsInt()); //$NON-NLS-1$
        JsonObject blocking = refusal.getAsJsonArray("findings").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertEquals(BLOCKING, blocking.get("check").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the refusal names the finding it did let through", 1, //$NON-NLS-1$
            refusal.get("bypassedCount").getAsInt()); //$NON-NLS-1$
        JsonObject bypassed = refusal.getAsJsonArray("bypassedFindings").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertEquals(NAMED, bypassed.get("check").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("src/Catalogs/A/Forms/F/Form.form", //$NON-NLS-1$
            bypassed.get("file").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(12, bypassed.get("line").getAsInt()); //$NON-NLS-1$
    }

    /** Naming the only failing check id lets the update go ahead, and the finding is reported. */
    @Test
    public void namingTheOnlyFailingCheckLetsTheUpdateThrough()
    {
        DatabaseUpdater.ExportScanOutcome outcome = DatabaseUpdater.classifyScan(
            scan(List.of(finding(NAMED, "src/Catalogs/A/Forms/F/Form.form", 12))), //$NON-NLS-1$
            List.of(NAMED));

        assertNull("the update goes ahead when the only finding is the one named", outcome.refusal); //$NON-NLS-1$
        assertEquals(1, outcome.bypassed.size());
        Map<String, Object> bypassed = outcome.bypassed.get(0);
        assertEquals(NAMED, bypassed.get("check")); //$NON-NLS-1$
        assertEquals("src/Catalogs/A/Forms/F/Form.form", bypassed.get("file")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(12), bypassed.get("line")); //$NON-NLS-1$
    }

    /** A different check id on the list bypasses nothing. */
    @Test
    public void aDifferentCheckIdBypassesNothing()
    {
        DatabaseUpdater.ExportScanOutcome outcome = DatabaseUpdater.classifyScan(
            scan(List.of(finding(NAMED, "src/Catalogs/A/Forms/F/Form.form", 12))), //$NON-NLS-1$
            List.of("mxlx-empty-picture-ref")); //$NON-NLS-1$

        assertNotNull("an id that names no finding here clears nothing", outcome.refusal); //$NON-NLS-1$
        JsonObject refusal = body(outcome.refusal);
        assertEquals(1, refusal.get("findingsCount").getAsInt()); //$NON-NLS-1$
        assertEquals(NAMED, refusal.getAsJsonArray("findings").get(0).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("check").getAsString()); //$NON-NLS-1$
        assertFalse("nothing was bypassed, so no list is claimed", //$NON-NLS-1$
            refusal.has("bypassedFindings")); //$NON-NLS-1$
    }

    /** An id the scan does not know is refused before anything is scanned. */
    @Test
    public void anUnknownCheckIdIsRefused()
    {
        String problem = DatabaseUpdater.unknownCheckIdsProblem(List.of("fom-handler-no-event")); //$NON-NLS-1$
        assertNotNull("a misspelled check id must not be accepted", problem); //$NON-NLS-1$
        assertTrue(problem, problem.contains("'fom-handler-no-event'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refusal has to name an id the scan does know", //$NON-NLS-1$
            problem.contains(NAMED));
        assertTrue("the refusal has to say nothing would have been bypassed", //$NON-NLS-1$
            problem.contains("nothing would have been bypassed")); //$NON-NLS-1$
        assertNull(DatabaseUpdater.unknownCheckIdsProblem(List.of(NAMED)));
        assertNull(DatabaseUpdater.unknownCheckIdsProblem(List.of()));
        assertNull(DatabaseUpdater.unknownCheckIdsProblem(null));
    }

    /** The tool refuses the call itself, before it resolves a project or starts a run. */
    @Test
    public void theToolRefusesAnUnknownIdBeforeTheScan()
    {
        String refused = new DatabaseUpdater().execute(Map.of("projectName", "NoSuchProjectForBypass", //$NON-NLS-1$ //$NON-NLS-2$
            "bypassedCheckIds", "[\"fom-handler-no-event\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refused, refused.contains("does not know")); //$NON-NLS-1$
        assertTrue(refused, refused.contains("fom-handler-no-event")); //$NON-NLS-1$

        String known = new DatabaseUpdater().execute(Map.of("projectName", "NoSuchProjectForBypass", //$NON-NLS-1$ //$NON-NLS-2$
            "bypassedCheckIds", "[\"" + NAMED + "\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("a known check id must not be refused as unknown", //$NON-NLS-1$
            known.contains("does not know")); //$NON-NLS-1$
    }

    /** The refusal names AI-EDT's own scan, both ways past it, and the last-resort skip. */
    @Test
    public void theRefusalNamesTheStaticScanAndBothWays()
    {
        DatabaseUpdater.ExportScanOutcome outcome = DatabaseUpdater.classifyScan(
            scan(List.of(finding(NAMED, "src/Catalogs/A/Forms/F/Form.form", 12))), List.of()); //$NON-NLS-1$
        String text = body(outcome.refusal).get("error").getAsString(); //$NON-NLS-1$

        assertTrue(text, text.contains("AI-EDT's own static pre-export scan")); //$NON-NLS-1$
        assertTrue(text, text.contains("not a verdict of the platform")); //$NON-NLS-1$
        assertTrue(text, text.contains("Fix them")); //$NON-NLS-1$
        assertTrue(text, text.contains("bypassedCheckIds")); //$NON-NLS-1$
        assertTrue(text, text.contains("skipValidation=true is the last resort")); //$NON-NLS-1$
        assertTrue(text, text.contains("the database was NOT updated")); //$NON-NLS-1$
    }

    /** The update's own answer lists what it let through, so the owner can be told. */
    @Test
    public void theAnswerListsTheBypassedFindings()
    {
        String answer = "{\"success\":true,\"updated\":true}"; //$NON-NLS-1$
        String with = DatabaseUpdater.withBypassedFindings(answer,
            List.of(finding(NAMED, "src/Catalogs/A/Forms/F/Form.form", 12))); //$NON-NLS-1$
        JsonObject body = body(with);

        assertTrue("the update's own answer is kept", body.get("success").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, body.get("bypassedCount").getAsInt()); //$NON-NLS-1$
        JsonObject bypassed = body.getAsJsonArray("bypassedFindings").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertEquals(NAMED, bypassed.get("check").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("src/Catalogs/A/Forms/F/Form.form", //$NON-NLS-1$
            bypassed.get("file").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(12, bypassed.get("line").getAsInt()); //$NON-NLS-1$
        assertTrue("the note says where the findings go", body.get("bypassedFindingsNote") //$NON-NLS-1$
            .getAsString().contains("report them to the owner")); //$NON-NLS-1$
        assertEquals("an answer with nothing bypassed is not rewritten", answer, //$NON-NLS-1$
            DatabaseUpdater.withBypassedFindings(answer, List.of()));
    }

    /** A skipped scan still scans nothing: skipValidation keeps its present meaning. */
    @Test
    public void skipValidationStillSkipsTheWholeScan()
    {
        int[] scans = {0};
        DatabaseUpdater.ExportScanRunner runner = (project, ids) -> {
            scans[0]++;
            throw new AssertionError("a skipped scan must not run");
        };
        DatabaseUpdater.ExportScanOutcome outcome = DatabaseUpdater.exportScanBefore(
            "P", true, false, List.of(NAMED), runner); //$NON-NLS-1$

        assertNull("skipping the scan clears nothing and starts nothing", outcome.refusal); //$NON-NLS-1$
        assertEquals("a skipped scan runs no scan", 0, scans[0]); //$NON-NLS-1$
    }

    /** A truncated scan cannot be partitioned by check id, and the update is refused. */
    @Test
    public void aTruncatedScanCannotBeBypassed()
    {
        List<Map<String, Object>> shown = List.of(finding(NAMED, "src/Form.form", 1)); //$NON-NLS-1$
        ValidateForExportTool.ExportScan truncated =
            new ValidateForExportTool.ExportScan(30, 7, shown, true, 25, null);

        DatabaseUpdater.ExportScanOutcome outcome =
            DatabaseUpdater.classifyScan(truncated, List.of(NAMED));

        assertNotNull("a finding outside the window could be one the caller did not name", //$NON-NLS-1$
            outcome.refusal);
        String text = body(outcome.refusal).get("error").getAsString(); //$NON-NLS-1$
        assertTrue(text, text.contains("truncated")); //$NON-NLS-1$
        assertTrue(text, text.contains("bypassedCheckIds cannot be applied")); //$NON-NLS-1$
    }

    /** The run key teaches two orders of the same ids apart as one intention. */
    @Test
    public void theRunKeyTreatsTheSameIdsInAnyOrderAsOneIntent()
    {
        assertEquals("a,b", DatabaseUpdater.bypassKeyOf(List.of("b", "a"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("a,b", DatabaseUpdater.bypassKeyOf(List.of("a", "b"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("", DatabaseUpdater.bypassKeyOf(List.of())); //$NON-NLS-1$
    }
}
