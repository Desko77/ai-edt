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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.support.FakeLaunchConfigurations;

/**
 * The dispatcher of the named-profile launch: the two arguments are declared, and a call that
 * names them is refused before anything is read from the environment or started.
 * <p>
 * The route stays closed until the manager's bounded environment is proven, so every call in this
 * test must end in a refusal. A call that started a process would be the failure this class is
 * here to catch; the fixture carries no connection string and no project, so a call that slipped
 * past the named gate would stop at the legacy infobase refusal rather than launch.
 * </p>
 */
public class NamedProfileLaunchRefusesBeforeItStartsTest
{
    /**
     * Both arguments are in the published schema, so a strict client can build the call.
     */
    @Test
    public void theSchemaDeclaresThePair()
    {
        String schema = new VanessaTool().getInputSchema();
        assertTrue(schema, schema.contains("\"launchConfigurationName\"")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("\"testClientProfile\"")); //$NON-NLS-1$
    }

    /**
     * One argument alone is refused, naming the other one.
     */
    @Test
    public void oneArgumentAloneIsRefused()
    {
        String launchAlone = new VanessaTool().execute(
            Map.of("launchConfigurationName", "Demo thin")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(launchAlone, launchAlone.contains("testClientProfile")); //$NON-NLS-1$

        String profileAlone = new VanessaTool().execute(
            Map.of("testClientProfile", "Smoke thin")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(profileAlone, profileAlone.contains("launchConfigurationName")); //$NON-NLS-1$
    }

    /**
     * A complete named call reaches the missing proof and is refused, before any launch.
     * <p>
     * The launch configuration is supplied by the test: a headless runtime has no EDT
     * runtime-client launch type to select, and the selection itself is weighed in its own test.
     * </p>
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void aCompleteNamedCallIsRefusedBeforeAnyLaunch() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-dispatch"); //$NON-NLS-1$
        try
        {
            Path feature = prepared(dir);
            Map<String, String> call = new LinkedHashMap<>();
            call.put("launchConfigurationName", "Demo thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("testClientProfile", "Smoke thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("featurePath", feature.toAbsolutePath().toString()); //$NON-NLS-1$
            String answer = VanessaTool.namedProfile(call, "Demo thin", "Smoke thin", //$NON-NLS-1$ //$NON-NLS-2$
                namedConfiguration().manager());
            assertTrue(answer, answer.contains("not admitted")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("bounded environment")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("Nothing was started")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    @Test
    public void aLocalAccountCallReachesTheSameHardRefusal() throws IOException
    {
        Path dir = Files.createTempDirectory("va-local-dispatch"); //$NON-NLS-1$
        try
        {
            FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
            // No stored-project access: the approved local account branch has this switch off.
            fakes.add("m-local", "Demo thin", "project-one", "app-one"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            String answer = VanessaTool.namedProfile(Map.of("featurePath", //$NON-NLS-1$
                prepared(dir).toString()), "Demo thin", "Smoke thin", fakes.manager()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(answer, answer.contains("not admitted")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * Through the dispatcher the same complete call is still refused, and it never falls through
     * to the legacy route that would name an infobase.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theDispatcherKeepsTheCompleteCallOutOfTheLegacyRoute() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-dispatch-closed"); //$NON-NLS-1$
        try
        {
            Path feature = prepared(dir);
            Map<String, String> call = new LinkedHashMap<>();
            call.put("launchConfigurationName", "Demo thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("testClientProfile", "Smoke thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("featurePath", feature.toAbsolutePath().toString()); //$NON-NLS-1$
            String answer = new VanessaTool().execute(call);
            assertTrue(answer, answer.contains("Nothing was started")); //$NON-NLS-1$
            assertFalse("the legacy infobase route is not taken", //$NON-NLS-1$
                answer.contains("infobase is not named")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A directory is not the one prepared file the route takes.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void aDirectoryIsRefused() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-directory"); //$NON-NLS-1$
        try
        {
            prepared(dir);
            Map<String, String> call = new LinkedHashMap<>();
            call.put("launchConfigurationName", "Demo thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("testClientProfile", "Smoke thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("featurePath", dir.toAbsolutePath().toString()); //$NON-NLS-1$
            String answer = VanessaTool.namedProfile(call, "Demo thin", "Smoke thin", //$NON-NLS-1$ //$NON-NLS-2$
                namedConfiguration().manager());
            assertTrue(answer, answer.contains("directory")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A runtime-client configuration of the call's name, bound the way the route requires.
     *
     * @return the configurations
     */
    private static FakeLaunchConfigurations namedConfiguration()
    {
        FakeLaunchConfigurations fakes = new FakeLaunchConfigurations();
        fakes.add("m-named", "Demo thin", "project-one", "app-one") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            .usingStoredAccess();
        return fakes;
    }

    /**
     * Writes the prepared fixture.
     *
     * @param dir the fixture directory
     * @return the feature file
     * @throws IOException when the file cannot be written
     */
    private static Path prepared(Path dir) throws IOException
    {
        Path feature = dir.resolve("prepared.feature"); //$NON-NLS-1$
        Files.writeString(feature, "#language: ru\n\nФункционал: prepared\n\nКонтекст:\n" //$NON-NLS-1$
            + "    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n", //$NON-NLS-1$
            StandardCharsets.UTF_8);
        return feature;
    }

    /**
     * Removes a fixture directory.
     *
     * @param dir the directory
     * @throws IOException when the walk itself fails
     */
    private static void deleteRecursively(Path dir) throws IOException
    {
        if (!Files.exists(dir))
        {
            return;
        }
        try (java.util.stream.Stream<Path> paths = Files.walk(dir))
        {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (IOException ignored)
                {
                    // A fixture that cannot be removed is not what the test is about.
                }
            });
        }
    }
}
