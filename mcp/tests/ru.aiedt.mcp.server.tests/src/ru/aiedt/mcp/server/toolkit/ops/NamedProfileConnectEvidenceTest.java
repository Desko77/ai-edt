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
 * Vanessa records a scenario in {@code <uuid>-result.json} and its {@code Контекст} in a
 * separate {@code *-container.json} linked to the result by {@code children}. The reader here is
 * given only the directory of one run and the profile name the caller supplied, and it answers
 * exactly one of two fixed values: {@code setupStepFailed} when a finished failed scenario
 * carries an explicit failed selection step, and {@code unknown} for everything else. It reads
 * no attachment, no text log and no process output, and it puts no name, value, message or path
 * from the report into its answer or a log.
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
     * A failed step of the Контекст is read from the container the result is linked to by GUID.
     */
    @Test
    public void aFailedConnectStepInTheLinkedContextIsSetupStepFailed() throws IOException
    {
        writeResult(UUID, "failed", steps(step("Когда я открываю форму", "passed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer("a-container.json", UUID, UUID, //$NON-NLS-1$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED, value());
    }

    /** A finished scenario that passed says nothing about the setup. */
    @Test
    public void aPassedReportIsUnknown() throws IOException
    {
        writeResult(UUID, "passed", steps(step(CONNECT + PROFILE + "\"", "passed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A step that ended broken is not the explicit failed status the answer needs. */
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
        writeContainer("a-container.json", UUID, UUID, //$NON-NLS-1$
            steps(step(CONNECT + PROFILE + "\" один на информационную базу", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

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
        writeContainer("a-container.json", OTHER_UUID, OTHER_UUID, //$NON-NLS-1$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** Two containers that both claim the result leave the context unproven. */
    @Test
    public void twoContainersForOneResultAreUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps());
        writeContainer("a-container.json", UUID, UUID, //$NON-NLS-1$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        writeContainer("b-container.json", UUID + "-second", UUID, //$NON-NLS-1$ //$NON-NLS-2$
            steps(step(CONNECT + PROFILE + "\"", "failed"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(NamedProfileConnectEvidence.UNKNOWN, value());
    }

    /** A container whose name does not carry the result's GUID is not the linked one. */
    @Test
    public void aContainerNamedOtherwiseIsUnknown() throws IOException
    {
        writeResult(UUID, "failed", steps());
        writeContainer("a-container.json", "Контекст", UUID, //$NON-NLS-1$ //$NON-NLS-2$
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

    /** The answer for the run's directory and the test's profile. */
    private String value()
    {
        return NamedProfileConnectEvidence.read(dir, PROFILE);
    }

    /** One step of a report. */
    private static String step(String name, String status)
    {
        return "{\"name\":\"" + esc(name) + "\",\"status\":\"" + status //$NON-NLS-1$ //$NON-NLS-2$
            + "\",\"statusDetails\":{\"message\":\"step-detail-marker\"}}"; //$NON-NLS-1$
    }

    /** A step array. */
    private static String steps(String... members)
    {
        return "[" + String.join(",", members) + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A finished result of one scenario. */
    private void writeResult(String uuid, String status, String steps) throws IOException
    {
        write("a-result.json", "{\"uuid\":\"" + uuid + "\",\"name\":\"scenario\"," //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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

    /** A Контекст of one scenario, linked by its GUID. */
    private void writeContainer(String fileName, String name, String child, String befores)
        throws IOException
    {
        write(fileName, "{\"uuid\":\"container-own-uuid\",\"name\":\"" + esc(name) //$NON-NLS-1$ //$NON-NLS-2$
            + "\",\"children\":[\"" + child + "\"],\"befores\":" + befores + "}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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
