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
import ru.aiedt.mcp.server.support.OwnedProcessContainment;

/** Exercises the named branch of execute with no EDT, infobase, or native process. */
public class NamedProfileDispatcherTest
{
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String PROFILE = "Fixture TestClient";
    private static final String USER = "synthetic-account";
    private static final String SECRET = "synthetic-secret-marker";
    private static final String RAW = "synthetic-raw-report-marker";

    @Test
    public void aPassedScenarioIsNotEvidenceOfAnExactPeer() throws Exception
    {
        JsonObject answer = dispatch("passed", false, true);
        assertEquals("started", value(answer, "managerLaunch"));
        assertEquals("unknown", value(answer, "stockSetup"));
        assertEquals("passed", value(answer, "scenario"));
        assertEquals("unknown", value(answer, "exactPeer"));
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

    private JsonObject dispatch(String status, boolean setupFailed, boolean established) throws Exception
    {
        Path dir = temp.getRoot().toPath();
        Path feature = Files.writeString(dir.resolve("prepared.feature"),
            "#language: ru\n\nФункционал: prepared\n\nКонтекст:\n"
                + "    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n");
        File executable = temp.newFile("fake client.exe");
        File epf = temp.newFile("fake Vanessa.epf");
        Map<String, String> env = Map.of("SYNTHETIC_ENV", "fixture only");
        AtomicInteger listings = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        ILaunchManager launches = launches(listings);
        IProject project = proxy(IProject.class, Map.of("getName", "fixture-project",
            "getLocation", org.eclipse.core.runtime.Path.fromOSString(dir.toString())));
        IConnectionString address = proxy(IConnectionString.class, Map.of("asConnectionString",
            "File=\"synthetic\";", "getCommandParameter", "F", "asCommandOption", "synthetic"));
        InfobaseReference ib = proxy(InfobaseReference.class, Map.of("getConnectionString", address));
        IInfobaseApplication app = proxy(IInfobaseApplication.class, Map.of("getProject", project,
            "getId", "fixture-app", "getInfobase", ib));
        IApplicationManager apps = proxy(IApplicationManager.class, Map.of("getApplications", List.of(app)));
        VanessaTool tool = new VanessaTool(new VanessaTool.NamedFixture(launches, project, apps,
            executable, epf, temp.newFolder("run"), env,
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
                return new OwnedProcessContainment() {
                    @Override public long pid() { return 0; }
                    @Override public boolean isTreeAlive() { return false; }
                    @Override public int exitCode() { return 0; }
                    @Override public boolean terminateAndAwait(long waitMs) { throw new AssertionError("already exited"); }
                    @Override public boolean established() { return established; }
                    @Override public Proof proof() { return established ? Proof.JOB_OBJECT_ACTIVE_PROCESSES_ZERO : Proof.ROOT_HANDLE_EXIT; }
                    @Override public boolean tryClose() { releases.incrementAndGet(); return true; }
                    @Override public void close() { throw new AssertionError("use checked release"); }
                    @Override public String backend() { return "synthetic"; }
                };
            }));
        String answer = tool.execute(Map.of("launchConfigurationName", "fixture-launch",
            "projectName", "fixture-project", "testClientProfile", PROFILE,
            "featurePath", feature.getFileName().toString()));
        assertFalse(answer.contains(SECRET));
        assertFalse(answer.contains(RAW));
        assertFalse(answer.contains(dir.toString()));
        assertEquals(answer, 1, listings.get());
        assertEquals(answer, 1, releases.get());
        return JsonParser.parseString(answer).getAsJsonObject();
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
