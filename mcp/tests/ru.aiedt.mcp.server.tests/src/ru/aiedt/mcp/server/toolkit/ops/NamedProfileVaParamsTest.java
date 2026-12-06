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
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The admission gate of the named-profile launch: the pair of new arguments, the name rule of the
 * saved profile, the arguments that route refuses, and the refusal that keeps the route closed
 * until the manager's environment is proven.
 * <p>
 * None of these checks starts anything. They answer the reason a call cannot go, and the test names
 * the argument each reason is about so a caller can find the sentence that applies.
 * </p>
 */
public class NamedProfileVaParamsTest
{
    /** The step word Vanessa ships as the default start step. */
    private static final String DEFAULT_START_STEP = "Я запускаю сценарий открытия TestClient или подключаю уже существующий"; //$NON-NLS-1$

    /**
     * A complete named-profile call without the feature file.
     *
     * @return the two new arguments
     */
    private static Map<String, String> named()
    {
        Map<String, String> p = new LinkedHashMap<>();
        p.put(NamedProfileVaParams.LAUNCH_CONFIGURATION_ARGUMENT, "Demo thin"); //$NON-NLS-1$
        p.put(NamedProfileVaParams.TEST_CLIENT_PROFILE_ARGUMENT, "Smoke thin"); //$NON-NLS-1$
        return p;
    }

    /**
     * Both new arguments or neither: one alone is refused, naming the missing one.
     */
    @Test
    public void thePairIsBothOrNeither()
    {
        assertNull("neither argument means the legacy route", //$NON-NLS-1$
            NamedProfileVaParams.whyThePairIsNotNamed(null, null));
        assertNull("both arguments open the named route", //$NON-NLS-1$
            NamedProfileVaParams.whyThePairIsNotNamed("Demo thin", "Smoke thin")); //$NON-NLS-1$ //$NON-NLS-2$

        String launchAlone = NamedProfileVaParams.whyThePairIsNotNamed("Demo thin", null); //$NON-NLS-1$
        assertNotNull(launchAlone);
        assertTrue(launchAlone, launchAlone.contains("testClientProfile")); //$NON-NLS-1$
        assertTrue(launchAlone, launchAlone.contains("both")); //$NON-NLS-1$

        String profileAlone = NamedProfileVaParams.whyThePairIsNotNamed(null, "Smoke thin"); //$NON-NLS-1$
        assertNotNull(profileAlone);
        assertTrue(profileAlone, profileAlone.contains("launchConfigurationName")); //$NON-NLS-1$
        assertTrue(profileAlone, profileAlone.contains("both")); //$NON-NLS-1$

        String emptyPair = NamedProfileVaParams.whyThePairIsNotNamed("", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("an empty value is not a name", emptyPair); //$NON-NLS-1$
    }

    /**
     * The profile name is 1 to 200 characters and carries nothing stock would read as syntax.
     */
    @Test
    public void theProfileNameIsStockSafe()
    {
        assertNull(NamedProfileVaParams.whyTheProfileCannotBeNamed("A")); //$NON-NLS-1$
        assertNull(NamedProfileVaParams.whyTheProfileCannotBeNamed("Smoke thin")); //$NON-NLS-1$
        assertNull(NamedProfileVaParams.whyTheProfileCannotBeNamed("Клиент 1")); //$NON-NLS-1$
        assertNull(NamedProfileVaParams.whyTheProfileCannotBeNamed("x".repeat(200))); //$NON-NLS-1$

        assertNotNull("empty", NamedProfileVaParams.whyTheProfileCannotBeNamed("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("null", NamedProfileVaParams.whyTheProfileCannotBeNamed(null)); //$NON-NLS-1$
        assertNotNull("201 characters", //$NON-NLS-1$
            NamedProfileVaParams.whyTheProfileCannotBeNamed("x".repeat(201))); //$NON-NLS-1$
        assertNotNull("leading space", NamedProfileVaParams.whyTheProfileCannotBeNamed(" Smoke")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("trailing space", NamedProfileVaParams.whyTheProfileCannotBeNamed("Smoke ")); //$NON-NLS-1$ //$NON-NLS-2$

        for (String bad : new String[] {"\"", "'", "$", "{", "}", "|", "\\", "\n", "\r"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        {
            String why = NamedProfileVaParams.whyTheProfileCannotBeNamed("Smoke" + bad + "thin"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull("a profile containing " + bad, why); //$NON-NLS-1$
        }

        assertNotNull("the manager's own row is not a saved profile", //$NON-NLS-1$
            NamedProfileVaParams.whyTheProfileCannotBeNamed("Этот клиент")); //$NON-NLS-1$
        assertNotNull("the manager's own row in another case", //$NON-NLS-1$
            NamedProfileVaParams.whyTheProfileCannotBeNamed("этот клиент")); //$NON-NLS-1$
    }

    /**
     * The arguments whose work the saved profile and the saved launch configuration already do.
     */
    @Test
    public void theArgumentsTheSavedProfileAlreadyCoversAreRefused()
    {
        assertNull(NamedProfileVaParams.whyAnArgumentIsRefused(named(), DEFAULT_START_STEP));

        for (String key : new String[] {"connectionString", "infobaseUser", "testClient", "testClientPort"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            Map<String, String> p = named();
            p.put(key, "given"); //$NON-NLS-1$
            String why = NamedProfileVaParams.whyAnArgumentIsRefused(p, DEFAULT_START_STEP);
            assertNotNull(key, why);
            assertTrue(key, why.contains(key));
        }

        Map<String, String> clientOff = named();
        clientOff.put("testClient", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("testClient is not a knob of this route", //$NON-NLS-1$
            NamedProfileVaParams.whyAnArgumentIsRefused(clientOff, DEFAULT_START_STEP));

        Map<String, String> defaultStep = named();
        defaultStep.put("startStep", DEFAULT_START_STEP); //$NON-NLS-1$
        assertNull("the stock default start step is the one this route composes", //$NON-NLS-1$
            NamedProfileVaParams.whyAnArgumentIsRefused(defaultStep, DEFAULT_START_STEP));

        Map<String, String> otherStep = named();
        otherStep.put("startStep", "И я подключаю профиль TestClient \"Other\""); //$NON-NLS-1$ //$NON-NLS-2$
        String stepWhy = NamedProfileVaParams.whyAnArgumentIsRefused(otherStep, DEFAULT_START_STEP);
        assertNotNull(stepWhy);
        assertTrue(stepWhy, stepWhy.contains("startStep")); //$NON-NLS-1$

        Map<String, String> managerOn = named();
        managerOn.put("testManager", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(NamedProfileVaParams.whyAnArgumentIsRefused(managerOn, DEFAULT_START_STEP));

        Map<String, String> managerOff = named();
        managerOff.put("testManager", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        String managerWhy = NamedProfileVaParams.whyAnArgumentIsRefused(managerOff, DEFAULT_START_STEP);
        assertNotNull(managerWhy);
        assertTrue(managerWhy, managerWhy.contains("testManager")); //$NON-NLS-1$

        Map<String, String> managerUnreadable = named();
        managerUnreadable.put("testManager", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a value that is not a boolean is refused", //$NON-NLS-1$
            NamedProfileVaParams.whyAnArgumentIsRefused(managerUnreadable, DEFAULT_START_STEP));
    }

    /**
     * This slice admits one prepared feature file and no composed scenario.
     */
    @Test
    public void theScenarioMustBeOnePreparedFile()
    {
        assertNull(NamedProfileVaParams.whyTheScenarioIsNotOnePreparedFile(false, false, false));

        String text = NamedProfileVaParams.whyTheScenarioIsNotOnePreparedFile(true, false, false);
        assertNotNull(text);
        assertTrue(text, text.contains("featurePath")); //$NON-NLS-1$

        String form = NamedProfileVaParams.whyTheScenarioIsNotOnePreparedFile(false, true, false);
        assertNotNull(form);
        assertTrue(form, form.contains("featurePath")); //$NON-NLS-1$

        String list = NamedProfileVaParams.whyTheScenarioIsNotOnePreparedFile(false, false, true);
        assertNotNull(list);
        assertTrue(list, list.contains("featurePath")); //$NON-NLS-1$
    }

    /**
     * Until the manager's bounded environment is proven, the named route refuses before a launch.
     */
    @Test
    public void theNamedRouteIsNotAdmittedYet()
    {
        String why = NamedProfileVaParams.whyTheNamedLaunchIsNotAdmitted();
        assertNotNull(why);
        assertTrue(why, why.contains("not admitted")); //$NON-NLS-1$
        assertTrue(why, why.contains("bounded environment")); //$NON-NLS-1$
        assertTrue(why, why.contains("Nothing was started")); //$NON-NLS-1$
    }

    /**
     * The feature is one file and carries the literal the stock steps substitute.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theFeatureMustNameOneFileAndCarryTheVariable() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-feature"); //$NON-NLS-1$
        try
        {
            File prepared = prepared(dir);
            assertNull(NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(prepared));

            String directory = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(dir.toFile());
            assertNotNull(directory);
            assertTrue(directory, directory.contains("directory")); //$NON-NLS-1$

            Path plain = dir.resolve("plain.feature"); //$NON-NLS-1$
            Files.writeString(plain, "Функционал: no profile\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            String missing = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(plain.toFile());
            assertNotNull(missing);
            assertTrue(missing, missing.contains("$$TestClientProfile$$")); //$NON-NLS-1$

            String absent = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(
                dir.resolve("absent.feature").toFile()); //$NON-NLS-1$
            assertNotNull(absent);
            assertTrue(absent, absent.contains("not found")); //$NON-NLS-1$

            assertNotNull("a feature must be named", //$NON-NLS-1$
                NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(null));
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The named document names one file, carries the profile and cannot close every client.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theDocumentCarriesNoClientBlockAndCannotCloseEveryClient() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-doc"); //$NON-NLS-1$
        try
        {
            File feature = prepared(dir);
            File junit = dir.resolve("junit.xml").toFile(); //$NON-NLS-1$
            File shots = dir.resolve("shots").toFile(); //$NON-NLS-1$

            JsonObject open = NamedProfileVaParams.build(feature, junit, shots, true, true,
                "Smoke thin", null); //$NON-NLS-1$
            assertFalse(open.has("TestClient")); //$NON-NLS-1$
            assertFalse(open.has("КлиентыТестирования")); //$NON-NLS-1$
            assertFalse(open.toString().contains("datatestclients")); //$NON-NLS-1$
            assertFalse(open.toString().contains("connectionString")); //$NON-NLS-1$
            assertFalse("close-all stays off whatever keepOpen says", //$NON-NLS-1$
                open.get("ЗакрытьTestClientПослеЗапускаСценариев").getAsBoolean()); //$NON-NLS-1$
            assertFalse("keepOpen=true leaves the system running", //$NON-NLS-1$
                open.get("ЗавершитьРаботуСистемы").getAsBoolean()); //$NON-NLS-1$
            assertTrue(open.get("ВыполнитьСценарии").getAsBoolean()); //$NON-NLS-1$
            assertTrue(open.get("ДелатьСкриншотПриВозникновенииОшибки").getAsBoolean()); //$NON-NLS-1$

            JsonObject vars = open.getAsJsonObject("GlobalVars"); //$NON-NLS-1$
            assertNotNull(vars);
            assertEquals(1, vars.size());
            assertEquals("Smoke thin", vars.get("TestClientProfile").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$

            assertEquals(feature.getAbsoluteFile().getParentFile().getAbsolutePath(),
                open.get("КаталогФич").getAsString()); //$NON-NLS-1$
            JsonArray only = open.getAsJsonArray("СписокФичДляВыполнения"); //$NON-NLS-1$
            assertEquals(1, only.size());
            assertEquals(feature.getAbsolutePath(), only.get(0).getAsString());

            JsonObject closed = NamedProfileVaParams.build(feature, junit, shots, false, false,
                "Smoke thin", null); //$NON-NLS-1$
            assertFalse(closed.get("ЗакрытьTestClientПослеЗапускаСценариев").getAsBoolean()); //$NON-NLS-1$
            assertTrue(closed.get("ЗавершитьРаботуСистемы").getAsBoolean()); //$NON-NLS-1$
            assertFalse(closed.get("ДелатьСкриншотПриВозникновенииОшибки").getAsBoolean()); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The passthrough may not carry a setting the named route depends on.
     */
    @Test
    public void theSavedSettingsThatChangeTheRunAreRefused()
    {
        assertNull(NamedProfileVaParams.whyVaParamsIsUnsafe(null));
        assertNull(NamedProfileVaParams.whyVaParamsIsUnsafe(new JsonObject()));

        JsonObject safe = new JsonObject();
        safe.addProperty("ТегиСценариев", "smoke"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(NamedProfileVaParams.whyVaParamsIsUnsafe(safe));

        for (String key : new String[] {
            "GlobalVars", //$NON-NLS-1$
            "Globalvars", //$NON-NLS-1$
            "TestClient", //$NON-NLS-1$
            "КлиентыТестирования", //$NON-NLS-1$
            "datatestclients", //$NON-NLS-1$
            "DisableLoadTestClientsTable", //$NON-NLS-1$
            "NoLoadTestClientsTable", //$NON-NLS-1$
            "DisableUserSettingsLoader", //$NON-NLS-1$
            "DisableLoadConfig", //$NON-NLS-1$
            "NoLoadConfig", //$NON-NLS-1$
            "ЗакрытьTestClientПослеЗапускаСценариев", //$NON-NLS-1$
            "ЗавершитьРаботуСистемы", //$NON-NLS-1$
            "ДополнительныеПараметрыЗапускаКлиентаТестирования", //$NON-NLS-1$
            "КаталогФайловВыводаСлужебныхСообщений", //$NON-NLS-1$
            "ДелатьЛогВыполненияСценариевВЖР", //$NON-NLS-1$
            "ДелатьЛогВыполненияСценариевВТекстовыйФайл", //$NON-NLS-1$
            "ЗаписыватьПеременныеВОтчетАллюр", //$NON-NLS-1$
            "AllureVariables" }) //$NON-NLS-1$
        {
            JsonObject extra = new JsonObject();
            extra.addProperty(key, "given"); //$NON-NLS-1$
            String why = NamedProfileVaParams.whyVaParamsIsUnsafe(extra);
            assertNotNull(key, why);
            assertTrue(key, why.contains(key));
        }
    }

    /**
     * The builder itself will not emit a document the gate would refuse.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theBuilderRefusesAnUnsafePassthrough() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-unsafe"); //$NON-NLS-1$
        try
        {
            File feature = prepared(dir);
            JsonObject extra = new JsonObject();
            extra.addProperty("GlobalVars", "x"); //$NON-NLS-1$ //$NON-NLS-2$
            try
            {
                NamedProfileVaParams.build(feature, dir.resolve("junit.xml").toFile(), //$NON-NLS-1$
                    dir.resolve("shots").toFile(), true, false, "Smoke thin", extra); //$NON-NLS-1$ //$NON-NLS-2$
                fail("the builder wrote a document the named route forbids"); //$NON-NLS-1$
            }
            catch (IllegalArgumentException expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains("GlobalVars")); //$NON-NLS-1$
            }

            JsonObject safe = new JsonObject();
            safe.addProperty("ТегиСценариев", "smoke"); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject doc = NamedProfileVaParams.build(feature, dir.resolve("junit.xml").toFile(), //$NON-NLS-1$
                dir.resolve("shots").toFile(), true, false, "Smoke thin", safe); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("smoke", doc.get("ТегиСценариев").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * Writes the prepared fixture once for the tests that need a feature file.
     *
     * @param dir the fixture directory
     * @return the feature file
     * @throws IOException when the file cannot be written
     */
    private static File prepared(Path dir) throws IOException
    {
        Path feature = dir.resolve("prepared.feature"); //$NON-NLS-1$
        Files.writeString(feature, "#language: ru\n\nФункционал: prepared\n\nКонтекст:\n" //$NON-NLS-1$
            + "    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n", //$NON-NLS-1$
            StandardCharsets.UTF_8);
        return feature.toFile();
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
