/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.LaunchConfigAccess;
import ru.aiedt.mcp.server.support.MonopolyLock;
import ru.aiedt.mcp.server.support.OwnedProcessContainment;

/** Exercises the named branch of execute with no EDT, infobase, or native process. */
public class NamedProfileDispatcherTest
{
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String PROFILE = "Fixture TestClient";
    private static final String USER = "synthetic-account";
    private static final String SECRET = "synthetic-secret-marker";
    private static final String RAW = "synthetic-raw-report-marker";
    private static final String LOCK_DIR_PROPERTY = "aiedt.locks.dir";
    private String previousLockDir;

    @Before
    public void isolateClaims() throws Exception
    {
        previousLockDir = System.getProperty(LOCK_DIR_PROPERTY);
        System.setProperty(LOCK_DIR_PROPERTY, temp.newFolder("claims").getAbsolutePath());
    }

    @After
    public void restoreClaimDirectory()
    {
        if (previousLockDir == null) System.clearProperty(LOCK_DIR_PROPERTY);
        else System.setProperty(LOCK_DIR_PROPERTY, previousLockDir);
    }

    @Test
    public void aPassedScenarioIsNotEvidenceOfAnExactPeer() throws Exception
    {
        JsonObject answer = dispatch("passed", false, true);
        assertEquals("started", value(answer, "managerLaunch"));
        assertEquals("unknown", value(answer, "stockSetup"));
        assertEquals("passed", value(answer, "scenario"));
        assertEquals("unknown", value(answer, "exactPeer"));
        assertFalse(answer.has("infobaseRestored"));
    }

    @Test
    public void aStockSetupFailureDoesNotEraseTheLaunchFact() throws Exception
    {
        JsonObject answer = dispatch("failed", true, true);
        assertEquals("started", value(answer, "managerLaunch"));
        assertEquals("setupStepFailed", value(answer, "stockSetup"));
        assertEquals("failed", value(answer, "scenario"));
        assertEquals("unknown", value(answer, "exactPeer"));
    }

    @Test
    public void anUnassignedRootCannotSupplyScenarioEvidence() throws Exception
    {
        JsonObject answer = dispatch("passed", false, false);
        assertEquals("containmentFailed", value(answer, "managerLaunch"));
        assertEquals("unknown", value(answer, "stockSetup"));
        assertEquals("unknown", value(answer, "scenario"));
    }

    @Test
    public void anExitedManagerWithAJobChildStaysPendingUntilCancellationStopsTheJob() throws Exception
    {
        FakeProcess process = new FakeProcess(true, true, true);
        process.rootExited = true;
        JsonObject start = dispatch("passed", false, process, true);
        assertEquals("Pending", value(start, "status"));
        assertFalse(start.has("scenario"));
        String key = value(start, "runKey");
        JsonObject polled = poll(key, false, 1);
        assertEquals("Pending", value(polled, "status"));
        assertFalse(polled.has("blockingWindows"));
        assertFalse(polled.has("scenario"));
        assertEquals(0, process.releases.get());
        JsonObject cancelled = poll(key, true, 2);
        assertEquals("Cancelled", value(cancelled, "status"));
        assertEquals("unknown", value(cancelled, "scenario"));
        assertEquals(1, process.stops.get());
    }

    @Test
    public void failedContainmentReleaseRetainsTheKeyAndWithholdsTheFinalReport() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, false);
        JsonObject pending = dispatch("passed", false, process, false);
        assertEquals("Pending", value(pending, "status"));
        assertEquals("cleanupRequired", value(pending, "phase"));
        assertFalse(pending.has("scenario"));
        assertTrue(pending.get("cleanupRequired").getAsBoolean());
        assertTrue(Files.exists(process.settings));
        process.releasable = true;
        JsonObject finished = poll(value(pending, "runKey"), false, 3);
        assertEquals("passed", value(finished, "scenario"));
        assertFalse(Files.exists(process.settings));
    }

    @Test
    public void nativeFailureDoesNotExposeCommandEnvironmentOrExceptionText() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, true);
        process.failSpawn = true;
        JsonObject answer = dispatch("passed", false, process, false);
        assertFalse(answer.get("success").getAsBoolean());
        assertTrue(value(answer, "error").contains("could not be prepared or started"));
        assertFalse(Files.exists(process.settings));
    }

    @Test
    public void aFailedRestorePublishesTheScenarioAndReleasesTheSlot() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, true);
        process.leaseRestored = false;
        JsonObject answer = dispatch("passed", false, process, false);
        assertEquals("passed", value(answer, "scenario"));
        assertTrue(answer.get("success").getAsBoolean());
        assertRestoreFailed(answer);
        assertEquals(1, process.restoreAttempts.get());
        assertFalse(Files.exists(process.settings));
        assertClaimReleased(process);
        JsonObject next = dispatch("passed", false, true);
        assertEquals("passed", value(next, "scenario"));
        assertFalse(next.has("infobaseRestored"));
    }

    @Test
    public void aSpawnFailureAndFailedRestoreAreBothReportedWithoutRetainingTheRun() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, true);
        process.failSpawn = true;
        process.leaseRestored = false;
        JsonObject answer = dispatch("passed", false, process, false);
        assertTrue(value(answer, "error").contains("could not be prepared or started"));
        assertFalse(answer.get("success").getAsBoolean());
        assertRestoreFailed(answer);
        assertEquals(1, process.restoreAttempts.get());
        assertFalse(Files.exists(process.settings));
        assertClaimReleased(process);
    }

    private static void assertRestoreFailed(JsonObject answer)
    {
        assertFalse(answer.has("runKey"));
        assertFalse(answer.get("infobaseRestored").getAsBoolean());
        assertFalse(answer.get("retryable").getAsBoolean());
        assertEquals("Reconnect the infobase in EDT.", value(answer, "hint"));
    }

    private static void assertClaimReleased(FakeProcess process)
    {
        try (MonopolyLock.Claim next = MonopolyLock.claim(process.claimSubject, "fixture-check"))
        {
            assertTrue("the claim must be available to another operation", next.granted());
            assertTrue("the new claim must be protected", next.held.isStillHeld());
        }
    }

    @Test
    public void missingWindowsLocationRefusesBeforeTheLeaseOrSpawn() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, true);
        process.missingLocation = true;
        JsonObject answer = dispatch("passed", false, process, false);
        assertTrue(value(answer, "error").contains("Required Windows locations"));
        assertEquals(0, process.leases.get());
        assertEquals(null, process.settings);
    }

    @Test
    public void anUnconfirmedInfobaseLeaseDoesNotSpawn() throws Exception
    {
        FakeProcess process = new FakeProcess(true, false, true);
        process.leaseDenied = true;
        JsonObject answer = dispatch("passed", false, process, false);
        assertTrue(value(answer, "error").contains("lease could not be confirmed"));
        assertEquals(1, process.leases.get());
        assertEquals(null, process.settings);
    }

    private static JsonObject poll(String key, boolean cancel, int waitSeconds)
    {
        return JsonParser.parseString(new VanessaTool().execute(Map.of("runKey", key,
            "waitSeconds", String.valueOf(waitSeconds), "cancel", String.valueOf(cancel))))
            .getAsJsonObject();
    }

    private JsonObject dispatch(String status, boolean setupFailed, boolean established) throws Exception
    {
        FakeProcess process = new FakeProcess(established, false, true);
        JsonObject answer = dispatch(status, setupFailed, process, false);
        assertEquals(answer.toString(), 1, process.releases.get());
        return answer;
    }

    private JsonObject dispatch(String status, boolean setupFailed, FakeProcess process, boolean async) throws Exception
    {
        Path dir = temp.newFolder().toPath();
        process.claimSubject = "fixture-vanessa-" + dir.getFileName();
        Path feature = Files.writeString(dir.resolve("prepared.feature"),
            "#language: ru\n\nФункционал: prepared\n\nКонтекст:\n"
                + "    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n");
        File executable = Files.createFile(dir.resolve("fake client.exe")).toFile();
        File epf = Files.createFile(dir.resolve("fake Vanessa.epf")).toFile();
        Path win = Files.createDirectories(dir.resolve("Windows/System32")).getParent();
        AtomicInteger listings = new AtomicInteger();
        ILaunchManager launches = launches(listings);
        IProject project = proxy(IProject.class, Map.of("getName", "fixture-project",
            "getLocation", org.eclipse.core.runtime.Path.fromOSString(dir.toString())));
        IConnectionString address = proxy(IConnectionString.class, Map.of("asConnectionString",
            "File=\"synthetic\";", "getCommandParameter", "F", "asCommandOption", "synthetic"));
        InfobaseReference ib = proxy(InfobaseReference.class, Map.of("getConnectionString", address));
        IInfobaseApplication app = proxy(IInfobaseApplication.class, Map.of("getProject", project,
            "getId", "fixture-app", "getInfobase", ib));
        IApplicationManager apps = proxy(IApplicationManager.class, Map.of("getApplications", List.of(app)));
        File output = Files.createDirectory(dir.resolve("run")).toFile();
        Map<String, String> locations = Map.of("SystemRoot", win.toString(), "APPDATA", dir.toString(),
            "LOCALAPPDATA", dir.toString(), "USERPROFILE", dir.toString());
        Map<String, String> env = Map.of("SystemRoot", win.toString(), "APPDATA", dir.toString(),
            "LOCALAPPDATA", dir.toString(), "USERPROFILE", dir.toString(),
            "PATH", executable.getParent() + ";" + win.resolve("System32"),
            "TEMP", output.getAbsolutePath(), "TMP", output.getAbsolutePath());
        VanessaTool tool = new VanessaTool(new VanessaTool.NamedRuntime(() -> launches, name -> project, () -> apps,
            pref -> switch (pref) {
                case ru.aiedt.mcp.server.settings.PrefKeys.PREF_VANESSA_1C_EXE -> executable.getAbsolutePath();
                case ru.aiedt.mcp.server.settings.PrefKeys.PREF_VANESSA_EPF -> epf.getAbsolutePath();
                default -> throw new AssertionError("Unexpected preference");
            }, variable -> {
                assertTrue("Only fixed locations may be read", locations.containsKey(variable));
                return process.missingLocation && variable.equals("SystemRoot") ? null : locations.get(variable);
            }, () -> output, () -> true,
            (selectedProject, binding) -> {
                assertTrue(selectedProject == project);
                assertTrue(binding.infobase() == ib);
                process.leases.incrementAndGet();
                return VanessaTool.leaseNamedInfobase(process.claimSubject, () -> process.leaseDenied ? null : () -> {
                    assertFalse(process.alive);
                    assertTrue("restoration must run under the claim",
                        MonopolyLock.outstandingHere(process.claimSubject) != null);
                    process.restoreAttempts.incrementAndGet();
                    if (!process.leaseRestored) throw new IllegalStateException(SECRET + RAW);
                    return true;
                });
            },
            (argv, workingDir, environment) -> {
                assertEquals(env, environment);
                assertEquals(executable.getAbsolutePath(), argv.get(0));
                assertTrue(argv.contains("ENTERPRISE"));
                assertTrue(argv.contains("/TESTMANAGER"));
                assertEquals("synthetic", after(argv, "/F"));
                assertEquals(USER, after(argv, "/N"));
                assertEquals(SECRET, after(argv, "/P"));
                assertEquals(epf.getAbsolutePath(), after(argv, "/Execute"));
                Path settings = Path.of(after(argv, "/C").split("VAParams=", 2)[1]);
                assertEquals(workingDir.toPath(), settings.getParent());
                String settingsText = Files.readString(settings).replace("\uFEFF", "");
                assertFalse(settingsText.contains(SECRET));
                JsonObject va = JsonParser.parseString(settingsText).getAsJsonObject();
                assertEquals(feature.toString(), va.getAsJsonArray("СписокФичДляВыполнения").get(0).getAsString());
                assertEquals(PROFILE, va.getAsJsonObject("GlobalVars").get("TestClientProfile").getAsString());
                assertFalse(va.has("TestClient"));
                assertFalse(va.get("ЗакрытьTestClientПослеЗапускаСценариев").getAsBoolean());
                String step = setupFailed ? "{\"name\":\"И я подключаю профиль TestClient \\\"" + PROFILE
                    + "\\\"\",\"status\":\"failed\",\"stage\":\"finished\"}" : "";
                Files.writeString(settings.resolveSibling("fixture-result.json"),
                    "{\"uuid\":\"fixture\",\"status\":\"" + status + "\",\"stop\":1,\"steps\":["
                        + step + "],\"description\":\"" + RAW + "\"}");
                process.settings = settings;
                if (process.failSpawn) throw new java.io.IOException(SECRET + RAW + env);
                return process;
            }));
        String answer = tool.execute(Map.of("launchConfigurationName", "fixture-launch",
            "projectName", "fixture-project", "testClientProfile", PROFILE,
            "featurePath", feature.getFileName().toString(), "async", String.valueOf(async),
            "timeoutSeconds", "1"));
        assertFalse(answer.contains(SECRET));
        assertFalse(answer.contains(RAW));
        assertFalse(answer.contains(dir.toString()));
        assertEquals(answer, 1, listings.get());
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static final class FakeProcess implements OwnedProcessContainment
    {
        final AtomicInteger releases = new AtomicInteger();
        final AtomicInteger stops = new AtomicInteger();
        final AtomicInteger leases = new AtomicInteger();
        final AtomicInteger restoreAttempts = new AtomicInteger();
        final boolean established;
        boolean rootExited;
        boolean missingLocation;
        boolean leaseDenied;
        volatile boolean alive;
        volatile boolean releasable;
        boolean leaseRestored = true;
        String claimSubject;
        boolean failSpawn;
        Path settings;

        FakeProcess(boolean established, boolean alive, boolean releasable)
        {
            this.established = established;
            this.alive = alive;
            this.releasable = releasable;
        }

        @Override public long pid() { return 0; }
        @Override public boolean isTreeAlive() { return alive; }
        @Override public int exitCode() {
            if (alive && !rootExited) throw new AssertionError("root is still running");
            return 0;
        }
        @Override public boolean terminateAndAwait(long waitMs) { stops.incrementAndGet(); alive = false; return true; }
        @Override public boolean established() { return established; }
        @Override public Proof proof() {
            return alive ? Proof.NOT_PROVEN : established ? Proof.JOB_OBJECT_ACTIVE_PROCESSES_ZERO : Proof.ROOT_HANDLE_EXIT;
        }
        @Override public boolean tryClose() { releases.incrementAndGet(); return releasable; }
        @Override public void close() { throw new AssertionError("use checked release"); }
        @Override public String backend() { return "synthetic"; }
    }

    private static String value(JsonObject answer, String key)
    {
        assertTrue(answer.toString(), answer.has(key));
        return answer.get(key).getAsString();
    }

    private static String after(List<String> argv, String option)
    {
        int index = argv.indexOf(option);
        assertTrue("Missing SDK option " + option, index >= 0 && index < argv.size() - 1);
        return argv.get(index + 1);
    }

    private static ILaunchManager launches(AtomicInteger listings)
    {
        Map<String, Object> attributes = Map.of(LaunchConfigAccess.ATTR_PROJECT_NAME, "fixture-project",
            LaunchConfigAccess.ATTR_APPLICATION_ID, "fixture-app",
            LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, false,
            LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS, false,
            LaunchConfigAccess.ATTR_LAUNCH_USER_NAME, USER,
            LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD, SECRET);
        ILaunchConfigurationType type = proxy(ILaunchConfigurationType.class,
            Map.of("getIdentifier", LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID));
        ILaunchConfiguration launch = ILaunchConfiguration.class.cast(Proxy.newProxyInstance(
            NamedProfileDispatcherTest.class.getClassLoader(), new Class<?>[] {ILaunchConfiguration.class},
            (p, m, a) -> switch (m.getName()) {
                case "getName" -> "fixture-launch";
                case "getType" -> type;
                case "isLocal" -> true;
                case "getAttributes" -> attributes;
                case "getAttribute" -> attributes.getOrDefault(a[0], a[1]);
                default -> throw new AssertionError(m.getName());
            }));
        return ILaunchManager.class.cast(Proxy.newProxyInstance(NamedProfileDispatcherTest.class.getClassLoader(),
            new Class<?>[] {ILaunchManager.class}, (p, m, a) -> switch (m.getName()) {
                case "getLaunchConfigurationType" -> type;
                case "getLaunchConfigurations" -> {
                    listings.incrementAndGet();
                    yield new ILaunchConfiguration[] {launch};
                }
                default -> throw new AssertionError(m.getName());
            }));
    }

    private static <T> T proxy(Class<T> type, Map<String, ?> answers)
    {
        return type.cast(Proxy.newProxyInstance(NamedProfileDispatcherTest.class.getClassLoader(),
            new Class<?>[] {type}, (p, m, a) -> {
                assertTrue(m.getName(), answers.containsKey(m.getName()));
                return answers.get(m.getName());
            }));
    }

}
