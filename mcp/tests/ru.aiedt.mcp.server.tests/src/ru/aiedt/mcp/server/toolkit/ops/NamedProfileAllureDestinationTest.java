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
import java.util.LinkedHashMap;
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
 * plain output directory is used as it stands.
 * </p>
 * <p>
 * The session object reaches that state in two applications, and the order is what the checks here
 * model. Stock first restores what it already has: the stored common settings are saved at main
 * 43396-43406 and restored at 43935-43938 through the exported structure (filled from the form at
 * 45686-45690, applied at 43995-44011), and the defaults structure names both Allure keys inside
 * its group (object module {@code СтруктураОбщихНастроек}, 157-158 and 243-244) and is applied at
 * 43970. Only then does the command-line document run, from main 26500 into
 * {@code ЗапускВРежимеКоманднойСтроки} (43474) and {@code ЗагрузитьНастройкиНаСервере} (43548),
 * and it is the last word on the object. A saved non-empty base therefore survives into the run
 * unless the document clears it, and with a non-empty build name - also a stored setting - stock
 * moves the report one level below the directory the evidence is read from.
 * </p>
 * <p>
 * The named route reads that evidence from the run directory it owns (VanessaTool hands that
 * directory to {@link NamedProfileConnectEvidence}), so the document must leave the object
 * resolving to it whatever was saved before. These checks apply the stored state, apply the real
 * document over it in document order, resolve the destination the way the pinned stock resolves
 * it, and - in the last check - leave the pair of report files where the resolver points. Nothing
 * here starts a client, reads a stored setting of the workstation or opens a project.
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

    /** The base a stored common settings document can leave behind. */
    private static final String SAVED_BASE = "C:\\saved\\allure"; //$NON-NLS-1$

    /** The session attribute the plain Allure directory is kept in. */
    private static final String ATTR_ALLURE = "КаталогВыгрузкиAllure"; //$NON-NLS-1$

    /** The session attribute the build-named base is kept in. */
    private static final String ATTR_BASE = "КаталогВыгрузкиAllureБазовый"; //$NON-NLS-1$

    /** The session attribute the current build name is kept in. */
    private static final String ATTR_BUILD = "ИмяТекущейСборки"; //$NON-NLS-1$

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
     * The document over the defaults resolves to the owned directory: the shape that already worked
     * and must keep working.
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void anEmptyBuildNameLandsInTheOwnedDirectory() throws IOException
    {
        Map<String, String> session = savedSettings(null, null);
        applyDocument(session, document(null, null));

        assertEquals(runDir.getAbsoluteFile(), stockAllureDirectory(session));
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
                Map<String, String> session = savedSettings(null, null);
                applyDocument(session, document(key, name));

                assertEquals(key + " with " + name, runDir.getAbsoluteFile(), //$NON-NLS-1$
                    stockAllureDirectory(session));
            }
        }
    }

    /**
     * A base the stored settings left behind is cleared by the document, so the owned directory
     * wins over the build-named subdirectory stock would otherwise append.
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void aSavedNonEmptyBaseIsClearedByTheDocument() throws IOException
    {
        Map<String, String> session = savedSettings(SAVED_BASE, SAVED_BUILD_NAME);
        applyDocument(session, document(null, null));

        assertEquals(runDir.getAbsoluteFile(), stockAllureDirectory(session));
    }

    /**
     * The document names the plain output directory and clears the base explicitly, which is what
     * the stored state needs to be overridden.
     *
     * @throws IOException when the document cannot be built
     */
    @Test
    public void theDocumentClearsTheBaseAndNamesTheOwnedDirectory() throws IOException
    {
        JsonObject document = document("ИмяСборки", SAVED_BUILD_NAME); //$NON-NLS-1$
        assertEquals("", firstOf(document, "КаталогВыгрузкиAllureБазовый", //$NON-NLS-1$ //$NON-NLS-2$
            "КаталогOutputAllureБазовый")); //$NON-NLS-1$
        assertEquals(runDir.getAbsolutePath(),
            firstOf(document, "КаталогВыгрузкиAllure", "КаталогOutputAllure")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The files a run writes where the resolver points are the evidence the named route reads from
     * the directory it owns, even when the stored settings carried a non-empty base.
     *
     * @throws IOException when the fake report cannot be written
     */
    @Test
    public void theOwnedDestinationIsWhereTheEvidenceIsRead() throws IOException
    {
        Map<String, String> session = savedSettings(SAVED_BASE, SAVED_BUILD_NAME);
        applyDocument(session, document(null, null));
        File destination = stockAllureDirectory(session);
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
     * The session object before the command-line document is applied.
     * <p>
     * The defaults structure names both Allure keys with empty values, and the stored common
     * settings can carry the values a previous session saved; the document is applied over them.
     * </p>
     *
     * @param base the stored base directory, or {@code null}
     * @param buildName the stored build name, or {@code null}
     * @return the attribute values, in the order the document will be applied over them
     */
    private static Map<String, String> savedSettings(String base, String buildName)
    {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(ATTR_ALLURE, ""); //$NON-NLS-1$
        attributes.put(ATTR_BASE, base == null ? "" : base); //$NON-NLS-1$
        attributes.put(ATTR_BUILD, buildName == null ? "" : buildName); //$NON-NLS-1$
        return attributes;
    }

    /**
     * Applies the document to the session object, in document order, the way
     * {@code ЗагрузитьНастройкиНаСервере} assigns each known setting to its attribute.
     *
     * @param attributes the session attributes, changed in place
     * @param document the document
     */
    private static void applyDocument(Map<String, String> attributes, JsonObject document)
    {
        for (Map.Entry<String, JsonElement> entry : document.entrySet())
        {
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            {
                continue;
            }
            String attribute = attributeOf(entry.getKey());
            if (attribute != null)
            {
                attributes.put(attribute, value.getAsString());
            }
        }
    }

    /**
     * The attribute a document key names, or {@code null} for a setting this model does not read.
     *
     * @param key the document key
     * @return the attribute the stock loader assigns it to
     */
    private static String attributeOf(String key)
    {
        String lower = key.toLowerCase(Locale.ROOT);
        if ("allurepathbase".equals(lower) //$NON-NLS-1$
            || "каталогвыгрузкиallureбазовый".equals(lower) //$NON-NLS-1$
            || "каталогoutputallureбазовый".equals(lower)) //$NON-NLS-1$
        {
            return ATTR_BASE;
        }
        if ("allurepath".equals(lower) //$NON-NLS-1$
            || "каталогвыгрузкиallure".equals(lower) //$NON-NLS-1$
            || "каталогoutputallure".equals(lower) //$NON-NLS-1$
            || "каталогutputallure".equals(lower)) //$NON-NLS-1$
        {
            return ATTR_ALLURE;
        }
        if ("имясборки".equals(lower) || "имятекущейсборки".equals(lower) //$NON-NLS-1$ //$NON-NLS-2$
            || "buildname".equals(lower) || "namecurrentbuild".equals(lower)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ATTR_BUILD;
        }
        return null;
    }

    /**
     * The pinned stock resolver of the run's report directory, over the session attributes.
     *
     * @param attributes the session attributes
     * @return the directory stock writes the report into
     */
    private static File stockAllureDirectory(Map<String, String> attributes)
    {
        String base = attributes.get(ATTR_BASE);
        if (base != null && !base.trim().isEmpty())
        {
            return new File(withoutTrailingSeparator(
                slashed(slashed(base)) + directoryNameOf(attributes.get(ATTR_BUILD))));
        }
        return new File(withoutTrailingSeparator(slashed(attributes.get(ATTR_ALLURE))));
    }

    /**
     * The path as the stock Windows {@code File} holds it, with the trailing separator removed.
     * <p>
     * {@code File} drops a trailing separator on Windows only. On a POSIX file system the backslash
     * {@link #slashed(String)} appends is an ordinary character, so the same stock path would name
     * a directory {@code run\} instead of {@code run} and the model would answer a different
     * directory than the one stock answers on Windows. Removing the separator here keeps the
     * modelled destination the same on both file systems.
     * </p>
     *
     * @param path the path stock hands to its {@code File}
     * @return the path without a trailing separator
     */
    private static String withoutTrailingSeparator(String path)
    {
        String trimmed = path;
        while (trimmed.length() > 1 && isSeparator(trimmed.charAt(trimmed.length() - 1)))
        {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * Whether the character is a separator either file system family reads as one.
     *
     * @param c the character
     * @return {@code true} for a backslash or the platform separator
     */
    private static boolean isSeparator(char c)
    {
        return c == '\\' || c == File.separatorChar; //$NON-NLS-1$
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
     * The directory name stock makes of a build name: the first forty characters, the forbidden
     * ones removed and the surrounding spaces trimmed.
     *
     * @param buildName the build name, possibly absent
     * @return the directory name
     */
    private static String directoryNameOf(String buildName)
    {
        String given = buildName == null ? "" : buildName; //$NON-NLS-1$
        String head = given.length() > 40 ? given.substring(0, 40) : given;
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
