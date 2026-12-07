/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * What the terminal Allure report of one run says about the two stock selection steps.
 * <p>
 * Vanessa writes a scenario to {@code <uuid>-result.json} and its {@code Контекст} to
 * {@code <uuid>-container.json}; the container's {@code children} names the scenario's GUID, and
 * its JSON {@code name} is written as {@code Контекст_<scenario name>}, not as the GUID. The
 * reader here is given only the directory of one run and the profile name the caller supplied,
 * and it answers exactly one of two fixed values: {@code setupStepFailed} when a finished failed
 * scenario carries an explicit failed selection step whose own {@code stage} is {@code finished},
 * and {@code unknown} for everything else. It reads no attachment, no text log and no process
 * output, and it puts no name, value, message or path from the report into its answer or a log.
 * </p>
 */
public class NamedProfileConnectEvidenceTest
{
    /** The profile the prepared feature names. */
    private static final String PROFILE = "Smoke thin"; //$NON-NLS-1$

    /** The GUID the run's scenario result carries. */
    private static final String UUID = "6d0b4a5e-1111-4c2a-8f00-000000000001"; //$NON-NLS-1$

    /** The GUID of a scenario that is not the one this test reads. */
    private static final String OTHER_UUID = "6d0b4a5e-2222-4c2a-8f00-000000000002"; //$NON-NLS-1$

    /** The stock connect step's fixed text, up to the argument. */
    private static final String CONNECT = "И я подключаю профиль TestClient \""; //$NON-NLS-1$

    /** The stock activation step's fixed text, up to the argument. */
    private static final String ACTIVATE =
        "И в таблице клиентов тестирования я активизирую строку '"; //$NON-NLS-1$

    /** The directory the run's report is written into. */
    private File dir;

    /**
     * A fresh directory, so no result of another test or another run is in reach.
     *
     * @throws IOException when the directory cannot be made
     */
    @Before
    public void makeARunDirectory() throws IOException
    {
        dir = Files.createTempDirectory("va-connect-evidence").toFile(); //$NON-NLS-1$
    }

    /**
     * Removes the run directory and what it holds.
     */
    @After
    public void removeTheRunDirectory()
    {
        try (Stream<java.nio.file.Path> paths = Files.walk(dir.toPath()))
        {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        catch (IOException ignored)
        {
            // A fixture that cannot be removed is not what the test is about.
        }
    }

    /** A failed step of the scenario body is an explicit failure of the setup. */
    @Test
    public void aFailedConnectStepInTheBodyIsSetupStepFailed() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /** The activation step is the other stock step the prepared header carries. */
    @Test
    public void aFailedActivationStepInTheBodyIsSetupStepFailed() throws IOException
    {
        writeResult(UUID, "failed", steps(step(ACTIVATE + PROFILE + "'", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /**
     * The step may be recorded with the variable the feature carries rather than with the
     * substituted name: both are the exact prepared header.
     */
    @Test
    public void theProfileVariableIsAnExactStepName() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + "$$TestClientProfile$$\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /**
     * A failed step of the {@code Контекст} is read from the file the pinned writer names after
     * the scenario's GUID, and its JSON display name is the scenario's, not the GUID.
     */
    @Test
    public void aFailedConnectStepInThePinnedContextIsSetupStepFailed() throws IOException
    {
        writeResult(UUID, "failed", steps(step("Когда я открываю форму", "passed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer(UUID + "-container.json", "Контекст_Открытие формы", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {UUID}, steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /**
     * The JSON display name is not what links a container: a file named otherwise carries no
     * evidence, even when its display name is the GUID.
     */
    @Test
    public void theContextDisplayNameIsNotTheLink() throws IOException
    {
        writeResult(UUID, "failed", steps());
        writeContainer("a-container.json", UUID, new String[] {UUID}, //$NON-NLS-1$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A finished scenario that passed says nothing about the setup. */
    @Test
    public void aPassedReportIsUnknown() throws IOException
    {
        writeResult(UUID, "passed", steps(step(CONNECT + PROFILE + "\"", "passed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    @Test
    public void anEmptyRunDirectoryDoesNotProveAScenarioOutcome()
    {
        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario());
    }

    @Test
    public void aContainerWithoutAResultDoesNotProveAScenarioOutcome() throws IOException
    {
        writeContainer(UUID + "-container.json", "Контекст_Открытие формы", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {UUID}, steps(step(CONNECT + PROFILE + "\"", "failed")), "1000", "2000"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario());
    }

    /** Two finished passing results make the run pass. */
    @Test
    public void twoFinishedPassedResultsReportPassed() throws IOException
    {
        writeResult(UUID, "passed", steps()); //$NON-NLS-1$
        writeResultTo("b-result.json", OTHER_UUID, "passed", steps()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("passed", NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario()); //$NON-NLS-1$
    }

    /** A finished failure makes the run fail even when another scenario passed. */
    @Test
    public void aPassedAndAFailedResultReportFailed() throws IOException
    {
        writeResult(UUID, "passed", steps()); //$NON-NLS-1$
        writeResultTo("b-result.json", OTHER_UUID, "failed", steps()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("failed", NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario()); //$NON-NLS-1$
    }

    /** An unfinished result neither proves failure nor lets the run pass. */
    @Test
    public void aPassedAndAnUnfinishedResultReportUnknown() throws IOException
    {
        writeUnfinishedResult(UUID, steps());
        writeResultTo("b-result.json", OTHER_UUID, "passed", steps()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario());
    }

    /** A scenario report in a status other than the closed failed one is not an observation. */
    @Test
    public void aBrokenReportIsUnknown() throws IOException
    {
        writeResult(UUID, "broken", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A skipped step is not evidence of a failure. */
    @Test
    public void aSkippedStepIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "skipped"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A step that ended broken is not evidence of a failure either. */
    @Test
    public void aBrokenStepIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "broken"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /**
     * The step's own stage has to say it finished: a failed status alone does not, and the
     * scenario's stop does not speak for the step.
     */
    @Test
    public void aStepThatDidNotFinishIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(stepWithStage(
            CONNECT + PROFILE + "\"", "failed", "running"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A step without a recorded stage is not a finished step either. */
    @Test
    public void aStepWithoutAStageIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps("{\"name\":\"" //$NON-NLS-1$
            + esc(CONNECT + PROFILE + "\"") + "\",\"status\":\"failed\"}")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Two stages in one step leave its end ambiguous, so it proves nothing. */
    @Test
    public void aDuplicateStepStageIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps("{\"name\":\"" //$NON-NLS-1$
            + esc(CONNECT + PROFILE + "\"") //$NON-NLS-1$
            + "\",\"status\":\"failed\",\"stage\":\"finished\",\"stage\":\"running\"}")); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Two status members leave the scenario's status ambiguous, so nothing is read. */
    @Test
    public void aDuplicateStatusMemberIsUnknown() throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"status\":\"passed\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"status\":\"failed\",\"stop\":2,\"steps\":[]}"); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Bytes that are not well-formed UTF-8 are not read as text with replacements. */
    @Test
    public void malformedUtf8IsUnknown() throws IOException
    {
        byte[] prefix = ("{\"uuid\":\"" + UUID + "\",\"status\":\"failed\",\"stop\":2," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"steps\":[{\"name\":\"").getBytes(StandardCharsets.UTF_8); //$NON-NLS-1$
        byte[] suffix = ("\",\"status\":\"failed\",\"stage\":\"finished\"}]}") //$NON-NLS-1$
            .getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[prefix.length + 2 + suffix.length];
        System.arraycopy(prefix, 0, body, 0, prefix.length);
        body[prefix.length] = (byte)0xC3;
        body[prefix.length + 1] = (byte)0x28;
        System.arraycopy(suffix, 0, body, prefix.length + 2, suffix.length);
        Files.write(new File(dir, "a-result.json").toPath(), body); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A result with no stop did not finish, so its steps are not read as a result. */
    @Test
    public void anUnfinishedReportIsUnknown() throws IOException
    {
        writeUnfinishedResult(UUID, steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** The status is read as the report wrote it; a capitalised one is not the closed status. */
    @Test
    public void aStatusWrittenInAnotherCaseIsUnknown() throws IOException
    {
        writeResult(UUID, "Failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /**
     * The extended stock step closes other clients of the infobase before it connects. Its text
     * begins with the connect step, so a prefix match would read it as the prepared header.
     */
    @Test
    public void anExtendedStepWithTheSamePrefixIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE //$NON-NLS-1$
            + "\" один на информационную базу", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer(UUID + "-container.json", "Контекст_Открытие формы", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {UUID}, steps(step(CONNECT + PROFILE //$NON-NLS-1$
                + "\" один на информационную базу", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A step that names another profile is not the prepared header either. */
    @Test
    public void aStepOfAnotherProfileIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + "Checkout thin\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** The scenario's own message may quote the step; it is not read as one. */
    @Test
    public void aMessageThatQuotesTheStepIsNotEvidence() throws IOException
    {
        write("a-result.json", resultWithDetails(UUID, "failed", //$NON-NLS-1$ //$NON-NLS-2$
            "Решение остановлено на шаге: " + CONNECT + PROFILE + "\"")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** The scenario name is not a step either, however much it looks like one. */
    @Test
    public void aScenarioNameThatQuotesTheStepIsNotEvidence() throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"name\":\"" //$NON-NLS-1$ //$NON-NLS-2$
            + esc(CONNECT + PROFILE + "\"") + "\",\"status\":\"failed\",\"stop\":2," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"steps\":[]}"); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A container that names another scenario does not belong to this result. */
    @Test
    public void aContainerOfAnotherResultIsNotEvidence() throws IOException
    {
        writeResult(UUID, "failed", steps());
        writeContainer(OTHER_UUID + "-container.json", "Контекст_Другой", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {OTHER_UUID}, steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Two containers that both claim the result leave the context unproven. */
    @Test
    public void twoContainersForOneResultAreUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps());
        writeContainer(UUID + "-container.json", "Контекст_Первый", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {UUID}, steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer("b-container.json", "Контекст_Второй", new String[] {UUID}, //$NON-NLS-1$ //$NON-NLS-2$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A torn report is not read around; the whole read gives up. */
    @Test
    public void aTornJsonFileIsUnknown() throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"status\":\"failed\","); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /**
     * A damaged file that sorts after a proven result still refuses the answer: every bounded
     * candidate is validated before any failure is claimed.
     */
    @Test
    public void aDamagedLaterResultIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        write("z-result.json", "{\"uuid\":\"" + OTHER_UUID + "\",\"status\":\"failed\","); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Two results with the same GUID make the container attribution ambiguous. */
    @Test
    public void duplicateGuidsAcrossResultsAreUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeResultTo("b-result.json", UUID, "passed", steps()); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A result past the byte bound is not read, even when it carries the step. */
    @Test
    public void aResultPastTheByteBoundIsUnknown() throws IOException
    {
        String padding = "x".repeat(300 * 1024); //$NON-NLS-1$
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"status\":\"failed\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"start\":1,\"stop\":2,\"padding\":\"" + padding + "\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"steps\":" + steps(step(CONNECT + PROFILE + "\"", "failed")) + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** More result files than the read is willing to open leave the set unproven. */
    @Test
    public void moreResultsThanTheFileBoundAreUnknown() throws IOException
    {
        for (int i = 0; i < 33; i++)
        {
            write("result-" + i + "-result.json", //$NON-NLS-1$ //$NON-NLS-2$
                "{\"uuid\":\"r" + i + "\",\"status\":\"passed\",\"stop\":2,\"steps\":[]}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A file that is not a result or a container is not opened at all. */
    @Test
    public void anExtraFileBesideTheResultIsIgnored() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        write("attachment.bin", "not a report"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /** A directory whose name looks like a result is not opened as one. */
    @Test
    public void aDirectoryNamedLikeAResultIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        Files.createDirectory(new File(dir, "z-result.json").toPath()); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Neither the profile nor anything else read comes back in the answer. */
    @Test
    public void theAnswerCarriesNoTextFromTheReport() throws IOException
    {
        String profile = "secret-profile-marker-42"; //$NON-NLS-1$
        writeResult(UUID, "failed", steps(step(CONNECT + profile + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = NamedProfileConnectEvidence.read(dir, profile);
        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, answer);
        assertFalse(answer, answer.contains(profile));
    }

    /** Reading writes nothing to the process output, so no report text reaches a log that way. */
    @Test
    public void readingWritesNothing() throws IOException
    {
        writeResult(UUID, "failed", steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8);
        System.setOut(sink);
        System.setErr(sink);
        try
        {
            assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
        }
        finally
        {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        assertEquals("", captured.toString(StandardCharsets.UTF_8)); //$NON-NLS-1$
    }

    /** A directory that is not there has no report to read. */
    @Test
    public void aMissingDirectoryIsUnknown()
    {
        File missing = new File(dir, "not-there"); //$NON-NLS-1$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.read(missing, PROFILE));
        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.read(null, PROFILE));
        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.read(dir, null));
        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.read(dir, "")); //$NON-NLS-1$
    }

    /**
     * The stock writer gives a container it has not closed an explicit JSON null for its end. That
     * is a file without an end, not a damaged one: the finished passing result still passes.
     */
    @Test
    public void aContainerWithoutAnEndDoesNotDamageTheReport() throws IOException
    {
        writeResult(UUID, "passed", steps(step(CONNECT + PROFILE + "\"", "passed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer(UUID + "-container.json", "Контекст_Открытие формы", //$NON-NLS-1$ //$NON-NLS-2$
            new String[] {UUID},
            steps(step(CONNECT + PROFILE + "\"", "passed"), //$NON-NLS-1$ //$NON-NLS-2$
                step(ACTIVATE + PROFILE + "'", "passed")), //$NON-NLS-1$ //$NON-NLS-2$
            "null", "null"); //$NON-NLS-1$ //$NON-NLS-2$

        NamedProfileConnectEvidence.Terminal terminal =
            NamedProfileConnectEvidence.terminal(dir, PROFILE);
        assertEquals(NamedProfileConnectEvidence.UNKNOWN, terminal.setup());
        assertEquals("passed", terminal.scenario()); //$NON-NLS-1$
    }

    /** A result whose end is a JSON null has not finished, so it cannot make the run pass. */
    @Test
    public void aResultWithANullEndIsNotFinished() throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"status\":\"passed\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"start\":1000,\"stop\":null," //$NON-NLS-1$
            + "\"steps\":" + steps(step(CONNECT + PROFILE + "\"", "passed")) + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario());
    }

    /** Only a number or a JSON null is an end; any other token still leaves the report damaged. */
    @Test
    public void aTextEndIsStillDamaged() throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + UUID + "\",\"status\":\"passed\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"start\":1000,\"stop\":\"x\",\"steps\":" + steps() + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN,
            NamedProfileConnectEvidence.terminal(dir, PROFILE).scenario());
    }

    /** The answer for the run's directory and the test's profile. */
    private String value()
    {
        return NamedProfileConnectEvidence.read(dir, PROFILE);
    }

    /** One finished step of a report. */
    private static String step(String name, String status)
    {
        return stepWithStage(name, status, "finished"); //$NON-NLS-1$
    }

    /** One step of a report with an explicit stage. */
    private static String stepWithStage(String name, String status, String stage)
    {
        return "{\"name\":\"" + esc(name) + "\",\"status\":\"" + status //$NON-NLS-1$ //$NON-NLS-2$
            + "\",\"stage\":\"" + stage + "\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"statusDetails\":{\"message\":\"step-detail-marker\"}}"; //$NON-NLS-1$
    }

    /** A step array. */
    private static String steps(String... members)
    {
        return "[" + String.join(",", members) + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A finished result of one scenario, written to the pinned result file name. */
    private void writeResult(String uuid, String status, String steps) throws IOException
    {
        writeResultTo("a-result.json", uuid, status, steps); //$NON-NLS-1$
    }

    /** A finished result of one scenario. */
    private void writeResultTo(String fileName, String uuid, String status, String steps)
        throws IOException
    {
        write(fileName, "{\"uuid\":\"" + uuid + "\",\"name\":\"scenario\"," //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\"status\":\"" + status + "\",\"start\":1000,\"stop\":2000," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"statusDetails\":{\"message\":\"detail-marker\",\"trace\":\"trace-marker\"}," //$NON-NLS-1$
            + "\"steps\":" + steps + "}"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A result that has no stop, so the scenario did not finish. */
    private void writeUnfinishedResult(String uuid, String steps) throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + uuid + "\",\"name\":\"scenario\"," //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\"status\":\"failed\",\"start\":1000,\"steps\":" + steps + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A result whose message carries the text under test. */
    private static String resultWithDetails(String uuid, String status, String message)
    {
        return "{\"uuid\":\"" + uuid + "\",\"name\":\"scenario\",\"status\":\"" + status //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\",\"start\":1,\"stop\":2,\"statusDetails\":{\"message\":\"" + esc(message) //$NON-NLS-1$ //$NON-NLS-2$
            + "\"},\"steps\":[]}"; //$NON-NLS-1$
    }

    /** A {@code Контекст}, written to the pinned file name and linked by its children. */
    private void writeContainer(String fileName, String displayName, String[] children,
        String befores) throws IOException
    {
        writeContainer(fileName, displayName, children, befores, null, null);
    }

    /**
     * A {@code Контекст} whose top-level {@code start} and {@code stop} are written the way the
     * stock writer writes them.
     *
     * @param start the JSON value of the {@code start} member; <code>null</code> leaves it out
     * @param stop the JSON value of the {@code stop} member; <code>null</code> leaves it out
     */
    private void writeContainer(String fileName, String displayName, String[] children,
        String befores, String start, String stop) throws IOException
    {
        StringBuilder linked = new StringBuilder();
        for (int i = 0; i < children.length; i++)
        {
            if (i > 0)
            {
                linked.append(',');
            }
            linked.append('"').append(children[i]).append('"');
        }
        StringBuilder end = new StringBuilder();
        if (start != null)
        {
            end.append(",\"start\":").append(start); //$NON-NLS-1$
        }
        if (stop != null)
        {
            end.append(",\"stop\":").append(stop); //$NON-NLS-1$
        }
        write(fileName, "{\"uuid\":\"container-own-uuid\"" + end + ",\"name\":\"" //$NON-NLS-1$ //$NON-NLS-2$
            + esc(displayName)
            + "\",\"children\":[" + linked + "],\"befores\":" + befores + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** One file of the run directory. */
    private void write(String name, String body) throws IOException
    {
        Files.write(new File(dir, name).toPath(), body.getBytes(StandardCharsets.UTF_8));
    }

    /** Text as a JSON string body. */
    private static String esc(String text)
    {
        return text.replace("\\", "\\\\").replace("\"", "\\\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
