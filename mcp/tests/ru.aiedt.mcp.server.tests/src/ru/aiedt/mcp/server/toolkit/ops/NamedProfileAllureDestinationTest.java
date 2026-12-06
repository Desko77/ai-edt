/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Where the Allure report of a named-profile run lands.
 * <p>
 * The pinned Vanessa Automation resolves a run's report directory in
 * {@code ОтчетыОЗапускеТестов.ПолучитьКаталогОтчетаAllure} (189-196), and the session then holds
 * that directory as its Allure output (main form 43562-43590). A filled base directory is extended
 * with a subdirectory named after up to 40 sanitized characters of the current build name; the
 * plain output directory is used as it stands. The build name is a setting of the document this
 * route writes, so a saved value or an extra parameter fills it without the route asking
 * (main form 44945-44947 and 44981-44984, the two build settings of the stock name table).
 * </p>
 * <p>
 * The named route reads the terminal evidence from the run directory it owns - VanessaTool hands
 * that directory to {@link NamedProfileConnectEvidence} - so the document must resolve to that
 * same directory whatever the build name says. These checks build the real document, resolve the
 * destination the way the pinned stock resolves it, and - in the last check - leave the pair of
 * report files where the resolver points, so the answer is the reading a run would get, not a key
 * name. Nothing here starts a client, reads a setting of the workstation or opens a project.
 * </p>
 */
public class NamedProfileAllureDestinationTest
{
    /** The profile the prepared feature names. */
    private static final String PROFILE = "Smoke thin"; //$NON-NLS-1$

    /** The GUID the run's scenario result carries. */
    private static final String UUID = "6d0b4a5e-3333-4c2a-8f00-000000000003"; //$NON-NLS-1$

    /** The stock connect step's exact text, up to the argument. */
    private static final String CONNECT = "И я подключаю профиль TestClient \""; //$NON-NLS-1$

    /** The characters stock removes from a build name it reads as a directory name. */
    private static final String STOCK_FORBIDDEN = "@\\/:*?\"<>|+%\u00A0!"; //$NON-NLS-1$

    /** The build name the stock command-line fixtures use. */
    private static final String SAVED_BUILD_NAME = "Сборка 8.3.16 UF"; //$NON-NLS-1$

    /** The root of the temporary fixture. */
    private Path root;

    /** The run directory the named route owns and reads its evidence from. */
    private File runDir;

    /** The one prepared feature the named route admits. */
    private File feature;

    /**
     * A run directory that holds no report yet, and the prepared feature beside it.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Before
    public void makeTheRunDirectory() throws IOException
    {
        root = Files.createTempDirectory("va-named-destination"); //$NON-NLS-1$
        runDir = Files.createDirectory(root.resolve("run")).toFile(); //$NON-NLS-1$
        feature = root.resolve("prepared.feature").toFile(); //$NON-NLS-1$
        Files.writeString(feature.toPath(), "#language: ru\n\nФункционал: prepared\n\n" //$NON-NLS-1$
            + "Контекст:\n    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n", //$NON-NLS-1$
            StandardCharsets.UTF_8);
    }

    /** Removes the fixture and what it holds. */
    @After
    public void removeTheRunDirectory()
    {
        try (java.util.stream.Stream<Path> paths = Files.walk(root))
        {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        catch (IOException ignored)
        {
            // A fixture that cannot be removed is not what the test is about.
        }
    }

    /**
     * A document with no build name resolves to the owned directory: this is the shape that
     * already worked and must keep working.
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void anEmptyBuildNameLandsInTheOwnedDirectory() throws IOException
    {
        assertEquals(runDir.getAbsoluteFile(), stockAllureDirectory(document(null, null)));
    }

    /**
     * A build name from the saved settings or from an extra parameter does not move the report out
     * of the owned directory.
     * <p>
     * Each of the two build settings is tried under the spellings the stock loader resolves, and
     * with the names the pinned stock itself uses: a plain one, one carrying the characters the
     * resolver strips, and one longer than the forty characters it keeps.
     * </p>
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void aSavedOrExtraBuildNameDoesNotMoveTheOwnedDestination() throws IOException
    {
        for (String key : new String[] {"ИмяСборки", "buildname", "ИмяТекущейСборки", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "NameCurrentBuild"}) //$NON-NLS-1$
        {
            for (String name : new String[] {SAVED_BUILD_NAME, "Build/2026:07*12", //$NON-NLS-1$
                "A build name longer than forty characters, which stock cuts."}) //$NON-NLS-1$
            {
                assertEquals(key + " with " + name, runDir.getAbsoluteFile(), //$NON-NLS-1$
                    stockAllureDirectory(document(key, name)));
            }
        }
    }

    /**
     * The document names the plain output directory and no base: a base is what makes stock append
     * the build name.
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void theDocumentDoesNotAskStockForABuildBase() throws IOException
    {
        for (String key : new String[] {"ИмяСборки", "NameCurrentBuild"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            JsonObject document = document(key, SAVED_BUILD_NAME);
            assertNull(key, firstOf(document, "КаталогВыгрузкиAllureБазовый", //$NON-NLS-1$
                "КаталогOutputAllureБазовый")); //$NON-NLS-1$
            assertNotNull(key, firstOf(document, "КаталогВыгрузкиAllure", //$NON-NLS-1$
                "КаталогOutputAllure")); //$NON-NLS-1$
        }
    }

    /**
     * The files a run writes where the resolver points are the evidence the named route reads from
     * the directory it owns.
     *
     * @throws IOException when the fake report cannot be written
     */
    @Test
    public void theOwnedDestinationIsWhereTheEvidenceIsRead() throws IOException
    {
        File destination = stockAllureDirectory(document("ИмяСборки", SAVED_BUILD_NAME)); //$NON-NLS-1$
        assertNotNull(destination);
        Files.createDirectories(destination.toPath());
        writeEvidence(destination);

        // The named route hands the run directory to the reader: VanessaTool.namedTerminal.
        assertEquals(NamedProfileConnectEvidence.SETUP_STEP_FAILED,
            NamedProfileConnectEvidence.read(runDir, PROFILE));
    }

    /**
     * The document the named route writes, with the caller's extra settings applied.
     *
     * @param buildKey the build setting the caller (or a saved value) fills, or {@code null}
     * @param buildName the build name, or {@code null}
     * @return the document
     * @throws IOException when the document cannot be built
     */
    private JsonObject document(String buildKey, String buildName) throws IOException
    {
        JsonObject extra = null;
        if (buildKey != null)
        {
            extra = new JsonObject();
            extra.addProperty(buildKey, buildName);
        }
        return NamedProfileVaParams.build(feature, new File(runDir, "junit.xml"), //$NON-NLS-1$
            new File(runDir, "screenshots"), false, false, PROFILE, extra); //$NON-NLS-1$
    }

    /**
     * The pinned stock resolver of the run's report directory.
     *
     * @param document the settings document the run starts with
     * @return the directory stock writes the report into, or {@code null} when the document names
     *         none
     */
    private static File stockAllureDirectory(JsonObject document)
    {
        String base = firstOf(document, "КаталогВыгрузкиAllureБазовый", //$NON-NLS-1$
            "КаталогOutputAllureБазовый"); //$NON-NLS-1$
        if (base != null && !base.trim().isEmpty())
        {
            return new File(slashed(slashed(base)) + directoryNameOf(buildNameOf(document)));
        }
        String plain = firstOf(document, "КаталогВыгрузкиAllure", "КаталогOutputAllure"); //$NON-NLS-1$ //$NON-NLS-2$
        return plain == null ? null : new File(slashed(plain));
    }

    /**
     * The first of the given keys that the document carries as a string.
     *
     * @param document the document
     * @param keys the spellings, in the order stock reads them
     * @return the value, or {@code null}
     */
    private static String firstOf(JsonObject document, String... keys)
    {
        for (String key : keys)
        {
            JsonElement value = document.get(key);
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
            {
                return value.getAsString();
            }
        }
        return null;
    }

    /**
     * The trailing separator stock puts on a directory it uses as a prefix.
     *
     * @param path the directory
     * @return the directory with a trailing separator
     */
    private static String slashed(String path)
    {
        return path.endsWith("\\") ? path : path + "\\"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The build name the settings loader leaves in the session's own attribute.
     * <p>
     * The loader resolves both build settings the stock name table carries: {@code ИмяСборки}, with
     * its alias {@code buildname}, through the loader's own branch, and {@code ИмяТекущейСборки},
     * with its alias {@code NameCurrentBuild}, through the attribute the loader assigns by name.
     * Both end in the same attribute, so either spelling moves the report under a filled base.
     * </p>
     *
     * @param document the settings document
     * @return the build name, empty when the document names none
     */
    private static String buildNameOf(JsonObject document)
    {
        for (Map.Entry<String, JsonElement> entry : document.entrySet())
        {
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            {
                continue;
            }
            String canonical = canonicalName(entry.getKey().toLowerCase(Locale.ROOT));
            if ("имясборки".equals(canonical) || "имятекущейсборки".equals(canonical)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return value.getAsString();
            }
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * The Russian name of a setting, as the stock name table maps the English one.
     *
     * @param lowerCased the key the document carries, lower-cased
     * @return the Russian name the loader works with
     */
    private static String canonicalName(String lowerCased)
    {
        if ("buildname".equals(lowerCased)) //$NON-NLS-1$
        {
            return "имясборки"; //$NON-NLS-1$
        }
        if ("namecurrentbuild".equals(lowerCased)) //$NON-NLS-1$
        {
            return "имятекущейсборки"; //$NON-NLS-1$
        }
        return lowerCased;
    }

    /**
     * The directory name stock makes of a build name: the first forty characters, the forbidden
     * ones removed and the surrounding spaces trimmed.
     *
     * @param buildName the build name
     * @return the directory name
     */
    private static String directoryNameOf(String buildName)
    {
        String head = buildName.length() > 40 ? buildName.substring(0, 40) : buildName;
        StringBuilder kept = new StringBuilder();
        for (int i = 0; i < head.length(); i++)
        {
            char c = head.charAt(i);
            if (STOCK_FORBIDDEN.indexOf(c) < 0)
            {
                kept.append(c);
            }
        }
        return kept.toString().trim();
    }

    /**
     * A finished failed scenario carrying an explicit failed selection step, and its
     * {@code Контекст}, in the directory the resolver points at.
     *
     * @param directory the directory to write into
     * @throws IOException when a file cannot be written
     */
    private void writeEvidence(File directory) throws IOException
    {
        String step = "{\"name\":\"" + escaped(CONNECT + PROFILE + "\"") //$NON-NLS-1$ //$NON-NLS-2$
            + "\",\"status\":\"failed\",\"stage\":\"finished\"}"; //$NON-NLS-1$
        write(directory, "a-result.json", "{\"uuid\":\"" + UUID + "\",\"name\":\"scenario\"," //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\"status\":\"failed\",\"start\":1,\"stop\":2,\"steps\":[" + step + "]}"); //$NON-NLS-1$ //$NON-NLS-2$
        write(directory, UUID + "-container.json", "{\"uuid\":\"container-own-uuid\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"name\":\"Контекст_Сценарий\",\"children\":[\"" + UUID + "\"],\"befores\":[]}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * One file of the fake run.
     *
     * @param directory the directory to write into
     * @param name the file name
     * @param body the file body
     * @throws IOException when the file cannot be written
     */
    private static void write(File directory, String name, String body) throws IOException
    {
        Files.write(new File(directory, name).toPath(), body.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Text as a JSON string body.
     *
     * @param text the text
     * @return the escaped text
     */
    private static String escaped(String text)
    {
        return text.replace("\\", "\\\\").replace("\"", "\\\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
