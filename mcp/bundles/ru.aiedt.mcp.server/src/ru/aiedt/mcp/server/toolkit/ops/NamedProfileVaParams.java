/**
 * AI-EDT - 1C AI tools for EDT - Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The admission gate of the named-profile launch.
 * <p>
 * The launch takes a test client from a saved Vanessa TestClient profile and starts the test
 * manager from a saved EDT launch configuration, so the two new arguments are admitted together
 * and nothing else of the client block is passed. This class holds the decisions only: no
 * preference, no project and no process is read here, which lets every rule be weighed without an
 * EDT session.
 * </p>
 * <p>
 * The route stays closed while the bounded environment of the manager is unproven. The gate
 * therefore always ends in {@link #whyTheNamedLaunchIsNotAdmitted()}; what the checks before it buy
 * is a refusal that names the argument the caller has to fix, instead of one sentence for every
 * broken call.
 * </p>
 */
final class NamedProfileVaParams
{
    /** The argument naming the saved EDT launch configuration of the manager. */
    static final String LAUNCH_CONFIGURATION_ARGUMENT = "launchConfigurationName"; //$NON-NLS-1$

    /** The argument naming the saved Vanessa TestClient profile of the client. */
    static final String TEST_CLIENT_PROFILE_ARGUMENT = "testClientProfile"; //$NON-NLS-1$

    /** The literal a prepared feature carries to name the profile; stock substitutes it. */
    static final String PROFILE_VARIABLE = "$$TestClientProfile$$"; //$NON-NLS-1$

    /** The key of the {@code GlobalVars} object that holds the profile name. */
    static final String PROFILE_VARIABLE_NAME = "TestClientProfile"; //$NON-NLS-1$

    /** The stock row that describes the manager's own session, not a saved profile. */
    static final String MANAGER_OWN_SESSION = "Этот клиент"; //$NON-NLS-1$

    /** The longest profile name a saved row is asked to carry. */
    private static final int PROFILE_MAX_LENGTH = 200;

    /**
     * The characters stock would read as syntax inside a step argument: a quote closes the
     * argument, a dollar and the braces open a variable or an inline expression, a vertical bar
     * splits a table cell, and a backslash and a line break change the step text itself.
     */
    private static final String FORBIDDEN_IN_PROFILE = "\"'${}|\\\n\r"; //$NON-NLS-1$

    /**
     * The stock setting names a passthrough may not carry.
     * <p>
     * Each one changes what this route relies on: the saved profile table, the client's command
     * line, what stock writes, or the two keys this tool sets itself. The list names the Russian
     * and the English name of the stock table, because the settings loader reads both.
     * </p>
     */
    private static final Set<String> UNSAFE_PASSTHROUGH = lowerCased(
        "GlobalVars", //$NON-NLS-1$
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
        "ДелатьЛогВыполненияСценариевВТекстовыйФайл"); //$NON-NLS-1$

    private NamedProfileVaParams()
    {
    }

    /**
     * Whether a call names the route at all.
     * <p>
     * A key that is present counts as an attempt even when its value is empty: a call that meant to
     * use the named route must not quietly take the legacy one because one value was left blank.
     * </p>
     *
     * @param launchConfigurationName the value under {@link #LAUNCH_CONFIGURATION_ARGUMENT}, or
     *            <code>null</code>
     * @param testClientProfile the value under {@link #TEST_CLIENT_PROFILE_ARGUMENT}, or
     *            <code>null</code>
     * @return true when the call has to be kept out of the legacy route
     */
    static boolean isNamed(String launchConfigurationName, String testClientProfile)
    {
        return launchConfigurationName != null || testClientProfile != null;
    }

    /**
     * Why the pair is not a pair.
     *
     * @param launchConfigurationName the value under {@link #LAUNCH_CONFIGURATION_ARGUMENT}, or
     *            <code>null</code>
     * @param testClientProfile the value under {@link #TEST_CLIENT_PROFILE_ARGUMENT}, or
     *            <code>null</code>
     * @return the refusal, or <code>null</code> when neither argument is present or both are named
     */
    static String whyThePairIsNotNamed(String launchConfigurationName, String testClientProfile)
    {
        if (!isNamed(launchConfigurationName, testClientProfile))
        {
            return null;
        }
        boolean hasLaunch = launchConfigurationName != null
            && !launchConfigurationName.trim().isEmpty();
        boolean hasProfile = testClientProfile != null && !testClientProfile.isEmpty();
        if (!hasLaunch)
        {
            return "The named-profile launch needs both launchConfigurationName and " //$NON-NLS-1$
                + "testClientProfile: launchConfigurationName is missing or empty. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
        }
        if (!hasProfile)
        {
            return "The named-profile launch needs both launchConfigurationName and " //$NON-NLS-1$
                + "testClientProfile: testClientProfile is missing or empty. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Why the profile name cannot be handed to the stock steps as a whole argument.
     * <p>
     * The stock step finds a row by exact name and then by synonym, so the name is taken as text.
     * A quote, a dollar, the braces, a bar or a line break would be read as step syntax instead,
     * and a leading or trailing space would name a row the caller did not mean.
     * </p>
     *
     * @param testClientProfile the name the caller gave.
     * @return the refusal, or <code>null</code> when the name can be used as given
     */
    static String whyTheProfileCannotBeNamed(String testClientProfile)
    {
        if (testClientProfile == null || testClientProfile.isEmpty())
        {
            return "testClientProfile is empty. Name the saved Vanessa TestClient profile the " //$NON-NLS-1$
                + "run should connect."; //$NON-NLS-1$
        }
        if (testClientProfile.length() > PROFILE_MAX_LENGTH)
        {
            return "testClientProfile is " + testClientProfile.length() //$NON-NLS-1$
                + " characters; a saved profile name is 1 to " + PROFILE_MAX_LENGTH + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (testClientProfile.charAt(0) == ' '
            || testClientProfile.charAt(testClientProfile.length() - 1) == ' ')
        {
            return "testClientProfile starts or ends with a space; stock would look for a " //$NON-NLS-1$
                + "different row than the name the caller meant."; //$NON-NLS-1$
        }
        if (MANAGER_OWN_SESSION.equalsIgnoreCase(testClientProfile))
        {
            return "testClientProfile names '" + MANAGER_OWN_SESSION + "', the manager's own " //$NON-NLS-1$ //$NON-NLS-2$
                + "session rather than a saved TestClient profile."; //$NON-NLS-1$
        }
        for (int i = 0; i < testClientProfile.length(); i++)
        {
            char c = testClientProfile.charAt(i);
            if (FORBIDDEN_IN_PROFILE.indexOf(c) >= 0)
            {
                return "testClientProfile contains " + quoted(c) + ", which Vanessa reads as a " //$NON-NLS-1$
                    + "quote, a variable, a table separator or a line break rather than as part " //$NON-NLS-1$
                    + "of the name."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * A character as a sentence can carry it.
     *
     * @param c the character.
     * @return the character quoted, with the control ones named
     */
    private static String quoted(char c)
    {
        if (c == '\n')
        {
            return "a line feed"; //$NON-NLS-1$
        }
        if (c == '\r')
        {
            return "a carriage return"; //$NON-NLS-1$
        }
        return "'" + c + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Why an argument the named route already covers is in the call.
     * <p>
     * The client is the saved profile and the manager is the saved launch configuration, so the
     * legacy arguments that name a client, a port, an infobase or a user would either be ignored or
     * replace one of the two sources. A caller who sees them accepted would read the answer as a
     * run it did not get.
     * </p>
     *
     * @param params the call's arguments.
     * @param defaultStartStep the stock step the legacy route uses when none is named.
     * @return the refusal, or <code>null</code> when no such argument is present
     */
    static String whyAnArgumentIsRefused(Map<String, String> params, String defaultStartStep)
    {
        if (params == null)
        {
            return null;
        }
        for (String key : new String[] {"connectionString", "infobaseUser"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (present(params, key))
            {
                return "'" + key + "' is refused in the named-profile launch: the client comes " //$NON-NLS-1$ //$NON-NLS-2$
                    + "from the saved Vanessa profile, and the manager takes the infobase access " //$NON-NLS-1$
                    + "EDT stores for launchConfigurationName. Nothing was started."; //$NON-NLS-1$
            }
        }
        for (String key : new String[] {"testClient", "testClientPort"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (params.containsKey(key))
            {
                return "'" + key + "' is refused in the named-profile launch: the saved profile " //$NON-NLS-1$ //$NON-NLS-2$
                    + "is the only client, and no TestClient block is written."; //$NON-NLS-1$
            }
        }
        String startStep = params.get("startStep"); //$NON-NLS-1$
        if (startStep != null && !startStep.trim().isEmpty()
            && !startStep.trim().equals(defaultStartStep == null ? null : defaultStartStep.trim()))
        {
            return "startStep is refused in the named-profile launch: the prepared feature " //$NON-NLS-1$
                + "carries the two stock selection steps, and the generic start step is not used."; //$NON-NLS-1$
        }
        String testManager = params.get("testManager"); //$NON-NLS-1$
        if (testManager != null)
        {
            if (!"true".equalsIgnoreCase(testManager.trim())) //$NON-NLS-1$
            {
                return "testManager=" + testManager + " is refused in the named-profile launch: " //$NON-NLS-1$ //$NON-NLS-2$
                    + "the manager is the process that reads the saved profile, so it is always " //$NON-NLS-1$
                    + "started and the argument may only be left out or true."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Whether the call gives a value to an argument.
     *
     * @param params the call's arguments.
     * @param key the argument name.
     * @return true when the value is present and not blank
     */
    private static boolean present(Map<String, String> params, String key)
    {
        String value = params.get(key);
        return value != null && !value.trim().isEmpty();
    }

    /**
     * Why this slice cannot run the scenario the call names.
     * <p>
     * Only a caller's ready feature file is admitted: its bytes are left untouched and the two
     * selection steps are its own. A composed scenario is written by the tool, and that shape is a
     * later part of the design.
     * </p>
     *
     * @param hasText whether scenarioText carries the scenario.
     * @param hasForm whether formToOpen names a form.
     * @param hasList whether the list arguments compose a scenario.
     * @return the refusal, or <code>null</code> when the call names a feature file
     */
    static String whyTheScenarioIsNotOnePreparedFile(boolean hasText, boolean hasForm,
        boolean hasList)
    {
        if (!hasText && !hasForm && !hasList)
        {
            return null;
        }
        return "The named-profile launch takes one prepared .feature file in featurePath. " //$NON-NLS-1$
            + "scenarioText, formToOpen and the composed list arguments are not admitted yet: " //$NON-NLS-1$
            + "the caller's ready file is the only shape whose bytes this route leaves " //$NON-NLS-1$
            + "untouched."; //$NON-NLS-1$
    }

    /**
     * Why the feature cannot supply the profile name to the stock steps.
     * <p>
     * Stock loads every feature under the directory it is given, so a directory would run files
     * the caller did not name. The literal is searched in the bytes and not parsed: the tool needs
     * to know that the caller's own selection header is there, not to understand the scenario.
     * </p>
     *
     * @param featurePath the feature the call named.
     * @return the refusal, or <code>null</code> when the file carries the variable
     */
    static String whyTheFeatureCannotCarryTheProfile(File featurePath)
    {
        if (featurePath == null)
        {
            return "featurePath is not named. The named-profile launch takes one prepared " //$NON-NLS-1$
                + ".feature file whose header selects the profile."; //$NON-NLS-1$
        }
        File file = featurePath.getAbsoluteFile();
        if (file.isDirectory())
        {
            return "featurePath names a directory: stock would load every .feature beside the " //$NON-NLS-1$
                + "named one. Name the one prepared .feature file."; //$NON-NLS-1$
        }
        if (!file.isFile())
        {
            return "featurePath not found: " + file.getAbsolutePath(); //$NON-NLS-1$
        }
        byte[] bytes;
        try
        {
            bytes = Files.readAllBytes(file.toPath());
        }
        catch (IOException unreadable)
        {
            return "featurePath cannot be read: " + file.getName(); //$NON-NLS-1$
        }
        if (!contains(bytes, PROFILE_VARIABLE.getBytes(StandardCharsets.UTF_8)))
        {
            return "featurePath does not contain " + PROFILE_VARIABLE + ": the run would " //$NON-NLS-1$
                + "connect no profile the caller named. Put the literal in the feature, in the " //$NON-NLS-1$
                + "selection header."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Whether a byte sequence occurs in another.
     *
     * @param bytes the searched bytes
     * @param needle the bytes to look for
     * @return true when the sequence occurs at least once
     */
    private static boolean contains(byte[] bytes, byte[] needle)
    {
        if (needle.length == 0 || bytes.length < needle.length)
        {
            return false;
        }
        outer:
        for (int start = 0; start <= bytes.length - needle.length; start++)
        {
            for (int offset = 0; offset < needle.length; offset++)
            {
                if (bytes[start + offset] != needle[offset])
                {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Why the caller's passthrough would change what this route depends on.
     *
     * @param extra the parameters the caller added, or <code>null</code>
     * @return the refusal, or <code>null</code> when every name is safe
     */
    static String whyVaParamsIsUnsafe(JsonObject extra)
    {
        if (extra == null)
        {
            return null;
        }
        for (String key : extra.keySet())
        {
            String lower = key.toLowerCase(Locale.ROOT);
            if (UNSAFE_PASSTHROUGH.contains(lower) || lower.contains("allure") //$NON-NLS-1$
                || lower.contains("аллюр")) //$NON-NLS-1$
            {
                return "'" + key + "' is refused in the named-profile launch: it changes the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "saved profile, the client's command line or what stock writes, which this " //$NON-NLS-1$
                    + "route relies on. Nothing was started."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The {@code VAParams.json} of the named-profile launch.
     * <p>
     * The document names one prepared feature, carries the profile in {@code GlobalVars} and sets
     * the stock end-of-run close off. It has no {@code TestClient} block and no
     * {@code КлиентыТестирования} row: the client is the saved profile, connected by the caller's
     * own stock steps. The builder takes no connection string, login or password, so there is no
     * value it could write into the file.
     * </p>
     *
     * @param featurePath the one prepared feature.
     * @param junitFile where the report this run is read from is written.
     * @param shotsDir where failure screenshots are written.
     * @param screenshots whether to capture one when a step fails.
     * @param keepOpen whether to leave the system running afterwards; the end-of-run close of
     *            test clients stays off either way.
     * @param testClientProfile the saved profile the feature names.
     * @param extra what the caller added, already held to {@link #whyVaParamsIsUnsafe(JsonObject)}.
     * @return the document, ready to be written
     * @throws IllegalArgumentException when the call is not one this builder may describe
     */
    static JsonObject build(File featurePath, File junitFile, File shotsDir, boolean screenshots,
        boolean keepOpen, String testClientProfile, JsonObject extra)
    {
        if (featurePath == null || featurePath.isDirectory() || !featurePath.isFile())
        {
            throw new IllegalArgumentException("featurePath must name one feature file"); //$NON-NLS-1$
        }
        String profileProblem = whyTheProfileCannotBeNamed(testClientProfile);
        if (profileProblem != null)
        {
            throw new IllegalArgumentException(profileProblem);
        }
        String unsafe = whyVaParamsIsUnsafe(extra);
        if (unsafe != null)
        {
            throw new IllegalArgumentException(unsafe);
        }
        JsonObject document = new JsonObject();
        document.addProperty("ВыполнитьСценарии", true); //$NON-NLS-1$
        File directory = featurePath.getAbsoluteFile().getParentFile();
        document.addProperty("КаталогФич", directory != null //$NON-NLS-1$
            ? directory.getAbsolutePath() : featurePath.getAbsolutePath());
        JsonArray only = new JsonArray();
        only.add(featurePath.getAbsolutePath());
        document.add("СписокФичДляВыполнения", only); //$NON-NLS-1$
        document.addProperty("ДелатьОтчетВФорматеАллюр", true); //$NON-NLS-1$
        document.addProperty("КаталогOutputAllureБазовый", //$NON-NLS-1$
            junitFile.getAbsoluteFile().getParentFile().getAbsolutePath());
        document.addProperty("ДелатьСкриншотПриВозникновенииОшибки", screenshots); //$NON-NLS-1$
        document.addProperty("КаталогOutputСкриншоты", shotsDir.getAbsolutePath()); //$NON-NLS-1$
        // Stock's end-of-run close acts on every client connected in the session, and a connected
        // client can be one this run did not start, so it stays off whatever keepOpen says.
        document.addProperty("ЗакрытьTestClientПослеЗапускаСценариев", false); //$NON-NLS-1$
        document.addProperty("ЗавершитьРаботуСистемы", !keepOpen); //$NON-NLS-1$
        JsonObject variables = new JsonObject();
        variables.addProperty(PROFILE_VARIABLE_NAME, testClientProfile);
        document.add("GlobalVars", variables); //$NON-NLS-1$
        if (extra != null)
        {
            for (Map.Entry<String, com.google.gson.JsonElement> entry : extra.entrySet())
            {
                document.add(entry.getKey(), entry.getValue());
            }
        }
        return document;
    }

    /**
     * The given names, lower-cased, as an unmodifiable set.
     *
     * @param names the names.
     * @return them, ready to be compared against a lower-cased name
     */
    private static Set<String> lowerCased(String... names)
    {
        Set<String> set = new java.util.LinkedHashSet<>();
        for (String name : names)
        {
            set.add(name.toLowerCase(Locale.ROOT));
        }
        return java.util.Collections.unmodifiableSet(set);
    }

    /**
     * Why the named route still refuses every launch.
     * <p>
     * The manager inherits the environment of the EDT process, and stock writes that environment
     * to the infobase event log. A bounded environment is not proven from source, so the run is
     * refused before any process exists. This is not a temporary wording: it stays until the
     * admission is established.
     * </p>
     *
     * @return the refusal
     */
    static String whyTheNamedLaunchIsNotAdmitted()
    {
        return "The named-profile launch is not admitted yet: the bounded environment of the " //$NON-NLS-1$
            + "manager is not proven, and the stock safety admission is pending. Nothing was " //$NON-NLS-1$
            + "started. Use the legacy route, without launchConfigurationName and " //$NON-NLS-1$
            + "testClientProfile, or wait for the admission."; //$NON-NLS-1$
    }
}
