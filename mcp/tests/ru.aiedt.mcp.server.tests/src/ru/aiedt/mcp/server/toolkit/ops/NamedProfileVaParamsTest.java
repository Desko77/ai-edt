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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
     * The stock name table of Vanessa Automation 1.2.043.52, main form: every pair the named route
     * depends on. The English name is the one the settings loader reads through
     * {@code ТаблицаИменНоваяСтрока}; the Russian one is the name the document carries. A
     * passthrough may use either spelling, so both are refused for the same setting.
     */
    private static final String[] UNSAFE_STOCK_NAMES = {
        // The saved profile table and the setting loaders that decide where it comes from.
        "GlobalVars", //$NON-NLS-1$
        "TestClient", //$NON-NLS-1$
        "КлиентыТестирования", "testclienttable", //$NON-NLS-1$ //$NON-NLS-2$
        "ДанныеКлиентовТестирования", "datatestclients", //$NON-NLS-1$ //$NON-NLS-2$
        "DisableLoadTestClientsTable", //$NON-NLS-1$
        "NoLoadTestClientsTable", //$NON-NLS-1$
        "DisableUserSettingsLoader", //$NON-NLS-1$
        "DisableLoadConfig", "NoLoadConfig", //$NON-NLS-1$ //$NON-NLS-2$
        // What closes or refuses a client: the named route owns neither.
        "ЗакрытьTestClientПослеЗапускаСценариев", "closetestclient", //$NON-NLS-1$ //$NON-NLS-2$
        "ЗавершитьРаботуСистемы", "vanessashutdown", //$NON-NLS-1$ //$NON-NLS-2$
        "ЗакрыватьКлиентТестированияПринудительно", "forceclosetestclient", //$NON-NLS-1$ //$NON-NLS-2$
        "ТаймаутПередПринудительнымЗакрытиемКлиентаТестирования", //$NON-NLS-1$
        "timeoutbeforeforciblyclosingtestclient", //$NON-NLS-1$
        "РазрешеноЗапускатьТолькоОдинКлиентТестирования", "OnlyOneTestClientAllowedToRun", //$NON-NLS-1$ //$NON-NLS-2$
        // Which scenarios run at all, and from where.
        "ВыполнитьСценарии", "vanessarun", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогФич", "featurepath", //$NON-NLS-1$ //$NON-NLS-2$
        "СписокФичДляВыполнения", "FeaturesToRun", //$NON-NLS-1$ //$NON-NLS-2$
        // The client's command line and launch.
        "ДополнительныеПараметрыЗапускаКлиентаТестирования", //$NON-NLS-1$
        "AdditionalParametersForLaunchingTheTestingClient", //$NON-NLS-1$
        "КаталогФайловВыводаСлужебныхСообщений", "DirectoryFilesOutputServiceMessages", //$NON-NLS-1$ //$NON-NLS-2$
        "ДиапазонПортовTestclient", "testclientports", //$NON-NLS-1$ //$NON-NLS-2$
        "ТаймаутЗапуска1С", "testclienttimeout", //$NON-NLS-1$ //$NON-NLS-2$
        "ТипКлиента", "ClientType", //$NON-NLS-1$ //$NON-NLS-2$
        "ИспользоватьКомпонентуVanessaExt", "useaddin", //$NON-NLS-1$ //$NON-NLS-2$
        // What stock writes, which is what the run is read from.
        "ДелатьЛогВыполненияСценариевВЖР", "logtogr", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьЛогВыполненияСценариевВТекстовыйФайл", "logtotext", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьОтчетВФорматеАллюр", "allurecreatereport", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогOutputAllureБазовый", "allurepathbase", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьСкриншотПриВозникновенииОшибки", "onerrorscreenshot", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогOutputСкриншоты", "outputscreenshot", "КаталогВыгрузкиСкриншотов", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "ИспользоватьВнешнююКомпонентуДляСкриншотов", "useaddinforscreencapture", //$NON-NLS-1$ //$NON-NLS-2$
        "СпособСнятияСкриншотовВнешнейКомпонентой", "screencaptureaddinmethod" }; //$NON-NLS-1$ //$NON-NLS-2$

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
     * The refused testManager value is not echoed: the answer names the argument, not what the
     * caller put in it.
     */
    @Test
    public void theManagerRefusalDoesNotEchoTheValue()
    {
        Map<String, String> p = named();
        p.put("testManager", "SYNTHETIC-MANAGER-VALUE-73"); //$NON-NLS-1$ //$NON-NLS-2$
        String why = NamedProfileVaParams.whyAnArgumentIsRefused(p, DEFAULT_START_STEP);
        assertNotNull(why);
        assertTrue(why, why.contains("testManager")); //$NON-NLS-1$
        assertFalse("the given value is not repeated", //$NON-NLS-1$
            why.contains("SYNTHETIC-MANAGER-VALUE-73")); //$NON-NLS-1$
    }

    /**
     * Every spelling the stock name table gives an unsafe setting is refused, in either case.
     */
    @Test
    public void theStockSpellingsOfTheUnsafeSettingsAreRefused()
    {
        for (String key : UNSAFE_STOCK_NAMES)
        {
            JsonObject extra = new JsonObject();
            extra.addProperty(key, "given"); //$NON-NLS-1$
            String why = NamedProfileVaParams.whyVaParamsIsUnsafe(extra);
            assertNotNull(key, why);
            assertTrue(key, why.contains(key));
        }
        for (String key : new String[] {"ForceCloseTestClient", "ONLYONETESTCLIENTALLOWEDTORUN", //$NON-NLS-1$ //$NON-NLS-2$
            "LogToGR", "VanessaShutdown", "FeaturesTorun"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            JsonObject extra = new JsonObject();
            extra.addProperty(key, "given"); //$NON-NLS-1$
            assertNotNull(key, NamedProfileVaParams.whyVaParamsIsUnsafe(extra));
        }
    }

    /**
     * A setting that changes neither the saved profile, the launch, the feature source nor what
     * stock writes is still an approved passthrough.
     */
    @Test
    public void theApprovedSettingsStayApproved()
    {
        for (String key : new String[] {"ТегиСценариев", "filtertags", "ignoretags"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            JsonObject extra = new JsonObject();
            extra.addProperty(key, "smoke"); //$NON-NLS-1$
            assertNull(key, NamedProfileVaParams.whyVaParamsIsUnsafe(extra));
        }
        JsonObject list = new JsonObject();
        JsonArray tags = new JsonArray();
        tags.add("smoke"); //$NON-NLS-1$
        list.add("filtertags", tags); //$NON-NLS-1$
        assertNull("a list of values stays approved", //$NON-NLS-1$
            NamedProfileVaParams.whyVaParamsIsUnsafe(list));
    }

    /**
     * The named route answers a bad vanessaParams with its own sentence: no parser tail and no key
     * or value of the caller's.
     */
    @Test
    public void theNamedVaParamsRefusalCarriesNoParseTail()
    {
        Map<String, String> p = named();
        p.put("vanessaParams", "{\"SyntheticMarkerTail\": }"); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = new VanessaTool().execute(p); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(answer);
        assertTrue(answer, answer.contains("vanessaParams")); //$NON-NLS-1$
        assertFalse("the parser tail is not forwarded", //$NON-NLS-1$
            answer.contains("SyntheticMarkerTail")); //$NON-NLS-1$
        assertFalse("no parser detail is forwarded", //$NON-NLS-1$
            answer.contains("MalformedJson") || answer.contains("line 1")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The named route does not repeat a provided key, whether it is known or invented.
     */
    @Test
    public void theNamedVaParamsRefusalCarriesNoProvidedKey()
    {
        Map<String, String> p = named();
        p.put("vanessaParams", "{\"SyntheticMarkerPwd\": \"x\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = new VanessaTool().execute(p); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(answer);
        assertTrue(answer, answer.contains("vanessaParams")); //$NON-NLS-1$
        assertFalse("the provided key is not repeated", //$NON-NLS-1$
            answer.contains("SyntheticMarkerPwd")); //$NON-NLS-1$
    }

    /**
     * A recognized stock alias is refused on the named route without being echoed back.
     */
    @Test
    public void theNamedRouteRefusesTheRecognizedAliasWithoutEchoingIt()
    {
        Map<String, String> p = named();
        p.put("vanessaParams", "{\"forceclosetestclient\": true}"); //$NON-NLS-1$ //$NON-NLS-2$
        String answer = new VanessaTool().execute(p); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(answer);
        assertTrue("the refusal is about vanessaParams", answer.contains("vanessaParams")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the key is not repeated", answer.contains("forceclosetestclient")); //$NON-NLS-1$ //$NON-NLS-2$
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
     * Stock loads features by file, so the file has to be one, in either case of the extension.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void theFeatureMustCarryTheFeatureExtension() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-extension"); //$NON-NLS-1$
        try
        {
            Path text = dir.resolve("prepared.txt"); //$NON-NLS-1$
            Files.writeString(text, preparedText(), StandardCharsets.UTF_8);
            String why = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(text.toFile());
            assertNotNull("a .txt file is not a feature", why); //$NON-NLS-1$
            assertTrue(why, why.contains(".feature")); //$NON-NLS-1$

            Path upper = dir.resolve("PREPARED.FEATURE"); //$NON-NLS-1$
            Files.writeString(upper, preparedText(), StandardCharsets.UTF_8);
            assertNull("the extension is read without case", //$NON-NLS-1$
                NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(upper.toFile()));
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The marker search is bounded: a file over the bound is refused instead of read whole.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void theFeatureMarkerSearchStopsAtItsBound() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-bound"); //$NON-NLS-1$
        try
        {
            Path big = dir.resolve("big.feature"); //$NON-NLS-1$
            byte[] padding = new byte[2 * 1024 * 1024];
            Arrays.fill(padding, (byte) 'x');
            try (OutputStream out = Files.newOutputStream(big))
            {
                out.write(padding);
                out.write("$$TestClientProfile$$".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
            }
            String why = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(big.toFile());
            assertNotNull("the bounded search refuses a file over the bound", why); //$NON-NLS-1$
            assertTrue(why, why.contains("larger than")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A marker on the first line does not excuse a file over the bound: the search has to see the
     * end of the file, or one byte past the bound, before it can answer FOUND at all.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void aMarkerFirstFeatureOverTheBoundIsStillRefused() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-bound-first"); //$NON-NLS-1$
        try
        {
            Path big = dir.resolve("marker-first.feature"); //$NON-NLS-1$
            byte[] padding = new byte[(int)NamedProfileVaParams.FEATURE_MAX_BYTES + 1024];
            Arrays.fill(padding, (byte) 'x');
            try (OutputStream out = Files.newOutputStream(big))
            {
                out.write("$$TestClientProfile$$".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
                out.write(padding);
            }
            String why = NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(big.toFile());
            assertNotNull("a marker first does not make an oversized file admissible", why); //$NON-NLS-1$
            assertTrue(why, why.contains("larger than")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * The marker is found when the read boundary splits it: the search carries the tail of one
     * chunk into the next.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void theFeatureMarkerIsFoundAcrossTheReadBoundary() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-chunk"); //$NON-NLS-1$
        try
        {
            byte[] needle = "$$TestClientProfile$$".getBytes(StandardCharsets.UTF_8); //$NON-NLS-1$
            byte[] padding = new byte[NamedProfileVaParams.FEATURE_READ_CHUNK - needle.length / 2];
            Arrays.fill(padding, (byte) 'x');
            Path straddling = dir.resolve("straddling.feature"); //$NON-NLS-1$
            try (OutputStream out = Files.newOutputStream(straddling))
            {
                out.write(padding);
                out.write(needle);
                out.write('\n');
            }
            assertNull("the marker split between two reads is found", //$NON-NLS-1$
                NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(straddling.toFile()));
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A relative feature is bound to the project of the selected launch configuration, not to
     * the process working directory and not to a project the call named on its own.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void aRelativeFeatureIsBoundToTheSelectedProject() throws IOException
    {
        Path project = Files.createTempDirectory("va-named-project"); //$NON-NLS-1$
        try
        {
            File feature = prepared(project);
            NamedProfileVaParams.BoundFeature bound = NamedProfileVaParams.bindFeaturePath(
                "prepared.feature", project.toFile()); //$NON-NLS-1$
            assertTrue(bound.refusal(), bound.bound());
            assertNull(bound.refusal());
            assertEquals(feature.getAbsolutePath(), bound.file().getAbsolutePath());
            assertNull("the bound file passes the marker check", //$NON-NLS-1$
                NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(bound.file()));
        }
        finally
        {
            deleteRecursively(project);
        }
    }

    /**
     * An absolute feature names itself; it is not rebased onto the selected project.
     *
     * @throws IOException when the fixture cannot be written
     */
    @Test
    public void anAbsoluteFeatureNeedsNoSelectedProject() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-absolute"); //$NON-NLS-1$
        try
        {
            File feature = prepared(dir);
            NamedProfileVaParams.BoundFeature bound = NamedProfileVaParams.bindFeaturePath(
                feature.getAbsolutePath(), null);
            assertTrue(bound.refusal(), bound.bound());
            assertEquals(feature.getAbsoluteFile(), bound.file());
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A relative feature with no selected project is refused: the named route has no working
     * directory of its own to fall back to.
     */
    @Test
    public void aRelativeFeatureWithoutTheSelectedProjectIsRefused()
    {
        NamedProfileVaParams.BoundFeature bound = NamedProfileVaParams.bindFeaturePath(
            "prepared.feature", null); //$NON-NLS-1$
        assertFalse(bound.bound());
        assertNull(bound.file());
        assertTrue(bound.refusal(), bound.refusal().contains("relative")); //$NON-NLS-1$
        assertTrue(bound.refusal(), bound.refusal().contains("Nothing was started")); //$NON-NLS-1$
    }

    /**
     * A blank feature path is refused before a project is asked for.
     *
     * @throws IOException when the fixture directory cannot be made
     */
    @Test
    public void aBlankFeaturePathIsRefused() throws IOException
    {
        Path project = Files.createTempDirectory("va-named-blank"); //$NON-NLS-1$
        try
        {
            for (String blank : new String[] {null, "", "  "}) //$NON-NLS-1$ //$NON-NLS-2$
            {
                NamedProfileVaParams.BoundFeature bound = NamedProfileVaParams.bindFeaturePath(
                    blank, project.toFile());
                assertFalse(bound.bound());
                assertNull(bound.file());
                assertTrue(bound.refusal(), bound.refusal().contains("featurePath")); //$NON-NLS-1$
            }
        }
        finally
        {
            deleteRecursively(project);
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
     * Stock restores the saved TestClient table only when the main form is enabled.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theDocumentEnablesTheMainForm() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-main-form"); //$NON-NLS-1$
        try
        {
            JsonObject document = NamedProfileVaParams.build(prepared(dir),
                dir.resolve("junit.xml").toFile(), dir.resolve("shots").toFile(), //$NON-NLS-1$ //$NON-NLS-2$
                false, false, "Smoke thin", null); //$NON-NLS-1$
            assertEquals(new com.google.gson.JsonPrimitive(true), document.get("ShowMainForm")); //$NON-NLS-1$
        }
        finally
        {
            deleteRecursively(dir);
        }
    }

    /**
     * A caller cannot turn off the main form required to restore the saved table.
     */
    @Test
    public void thePassthroughCannotOverrideShowMainForm()
    {
        JsonObject extra = new JsonObject();
        extra.addProperty("ShowMainForm", false); //$NON-NLS-1$
        assertNotNull("ShowMainForm must be refused", NamedProfileVaParams.whyVaParamsIsUnsafe(extra)); //$NON-NLS-1$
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
     * The builder refuses the stock spelling of a setting the named route depends on, not only its
     * Russian name.
     *
     * @throws IOException when the temporary fixture cannot be written
     */
    @Test
    public void theBuilderRefusesARecognizedAlias() throws IOException
    {
        Path dir = Files.createTempDirectory("va-named-builder-alias"); //$NON-NLS-1$
        try
        {
            File feature = prepared(dir);
            for (String alias : new String[] {"forceclosetestclient", "logtogr", //$NON-NLS-1$ //$NON-NLS-2$
                "vanessashutdown", "featurepath", "FeaturesToRun"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                JsonObject extra = new JsonObject();
                extra.addProperty(alias, true);
                try
                {
                    NamedProfileVaParams.build(feature, dir.resolve("junit.xml").toFile(), //$NON-NLS-1$
                        dir.resolve("shots").toFile(), true, false, "Smoke thin", extra); //$NON-NLS-1$ //$NON-NLS-2$
                    fail("the builder wrote a document with " + alias); //$NON-NLS-1$
                }
                catch (IllegalArgumentException expected)
                {
                    assertTrue(expected.getMessage(), expected.getMessage().contains(alias));
                }
            }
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
        Files.writeString(feature, preparedText(), StandardCharsets.UTF_8);
        return feature.toFile();
    }

    /**
     * The prepared feature's text, with the literal the stock steps substitute.
     *
     * @return the text
     */
    private static String preparedText()
    {
        return "#language: ru\n\nФункционал: prepared\n\nКонтекст:\n" //$NON-NLS-1$
            + "    И я подключаю профиль TestClient \"$$TestClientProfile$$\"\n"; //$NON-NLS-1$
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
