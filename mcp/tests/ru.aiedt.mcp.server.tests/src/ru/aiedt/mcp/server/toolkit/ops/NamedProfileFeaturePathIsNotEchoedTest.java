/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.FakeLaunchConfigurations;

/**
 * What the named-profile route says when its one prepared feature is not there.
 * <p>
 * The legacy route answers a not-found {@code featurePath} with the path and the nearest
 * {@code .feature} files beside it. That is a convenience for a caller who typed a path, and the
 * named-profile route may not repeat it: its path is bound to a project the launch configuration
 * names, and the files beside it are the workstation's, not the call's. The named route therefore
 * answers one fixed sentence that carries neither, while the legacy refusal keeps naming them.
 * </p>
 */
public class NamedProfileFeaturePathIsNotEchoedTest
{
    /**
     * The named refusal names no path, no file beside it and no caller value.
     *
     * @throws Exception when the fixture cannot be written or removed
     */
    @Test
    public void theNamedRouteEchoesNeitherThePathNorTheFilesBesideIt() throws Exception
    {
        Path dir = Files.createTempDirectory("va-named-missing-feature"); //$NON-NLS-1$
        try
        {
            Files.write(dir.resolve("neighbour-secret.feature"), new byte[] {1}); //$NON-NLS-1$
            Path missing = dir.resolve("missing-secret.feature"); //$NON-NLS-1$

            Map<String, String> call = new LinkedHashMap<>();
            call.put("launchConfigurationName", "Demo thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("testClientProfile", "Smoke thin"); //$NON-NLS-1$ //$NON-NLS-2$
            call.put("featurePath", missing.toAbsolutePath().toString()); //$NON-NLS-1$
            String answer = refused(
                VanessaTool.namedProfile(call, "Demo thin", "Smoke thin", //$NON-NLS-1$ //$NON-NLS-2$
                    namedConfiguration().manager()));

            assertTrue(answer, answer.contains("featurePath not found")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("Nothing was started")); //$NON-NLS-1$
            assertFalse("the path itself is not echoed: " + answer, //$NON-NLS-1$
                answer.contains(missing.toAbsolutePath().toString()));
            assertFalse("the named file is not echoed: " + answer, //$NON-NLS-1$
                answer.contains(missing.getFileName().toString()));
            assertFalse("the files beside it are not echoed: " + answer, //$NON-NLS-1$
                answer.contains("neighbour-secret.feature")); //$NON-NLS-1$
            assertFalse("the directory is not echoed: " + answer, //$NON-NLS-1$
                answer.contains(dir.getFileName().toString()));
            assertFalse("the profile value is not echoed either: " + answer, //$NON-NLS-1$
                answer.contains("Smoke thin")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The legacy refusal keeps naming the path and the nearest candidates.
     *
     * @throws Exception when the fixture cannot be written or removed
     */
    @Test
    public void theLegacyRefusalStillNamesTheNearestFile() throws Exception
    {
        Path dir = Files.createTempDirectory("va-legacy-missing-feature"); //$NON-NLS-1$
        try
        {
            Files.write(dir.resolve("neighbour-secret.feature"), new byte[] {1}); //$NON-NLS-1$
            Path missing = dir.resolve("missing-secret.feature"); //$NON-NLS-1$

            String answer = refused(VanessaTool.featurePathNotFound(missing.toFile()));

            assertTrue(answer, answer.contains(missing.toAbsolutePath().toString()));
            assertTrue(answer, answer.contains("neighbour-secret.feature")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The error sentence of a refusal document.
     *
     * @param document the refusal as the tool answers it
     * @return the sentence, with the JSON escaping undone
     */
    private static String refused(String document)
    {
        JsonObject body = JsonParser.parseString(document).getAsJsonObject();
        assertFalse("the answer is an error document: " + document, //$NON-NLS-1$
            body.get("success").getAsBoolean()); //$NON-NLS-1$
        return body.get("error").getAsString(); //$NON-NLS-1$
    }

    /**
     * A runtime-client configuration of the call's name, bound the way the named route requires.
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
     * Removes a fixture directory.
     *
     * @param dir the directory
     * @throws Exception when the walk itself fails
     */
    private static void deleteRecursively(Path dir) throws Exception
    {
        if (!Files.exists(dir))
        {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir))
        {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }
}
