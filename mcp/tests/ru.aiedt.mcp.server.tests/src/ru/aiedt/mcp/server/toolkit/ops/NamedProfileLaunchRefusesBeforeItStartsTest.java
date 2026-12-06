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
 * Invalid named arguments are refused before reading preferences, allocating a run, or starting a client.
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
            String answer = withLaunches(namedConfiguration().manager()).execute(call);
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
    static VanessaTool withLaunches(org.eclipse.debug.core.ILaunchManager launches)
    {
        return new VanessaTool(new VanessaTool.NamedRuntime(() -> launches, name -> null,
            () -> null, key -> { throw new AssertionError("Unexpected preference read"); },
            key -> { throw new AssertionError("Unexpected environment read"); },
            () -> { throw new AssertionError("Unexpected output allocation"); }, () -> false,
            (project, binding) -> { throw new AssertionError("Unexpected lease"); },
            (argv, dir, env) -> { throw new AssertionError("Unexpected spawn"); }));
    }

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
