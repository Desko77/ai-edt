/**
 * AI-EDT - 1C AI tools for EDT - Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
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
     * The read size of the bounded marker search.
     * <p>
     * The feature is read in chunks and never held whole: the marker is a literal, so a rolling
     * window of the previous chunk plus the next one answers the same question as reading every
     * byte, at a cost the file size no longer drives.
     * </p>
     */
    static final int FEATURE_READ_CHUNK = 8192;

    /**
     * The largest feature the marker search reads.
     * <p>
     * A prepared feature is a handful of scenarios; a file past this size is not the caller's
     * ready feature but something a search should not answer by reading it whole. The bound is
     * checked while reading, so a file that grows after it was stat-ed is refused too.
     * </p>
     */
    static final long FEATURE_MAX_BYTES = 1024L * 1024L;

    /**
     * What the bounded marker search found.
     */
    private enum MarkerSearch
    {
        /** The literal was seen on or before the bound. */
        FOUND,
        /** The whole file was read and the literal was not there. */
        ABSENT,
        /** The read passed the bound before the literal was seen. */
        OVER_BOUND
    }

    /**
     * The characters stock would read as syntax inside a step argument: a quote closes the
     * argument, a dollar and the braces open a variable or an inline expression, a vertical bar
     * splits a table cell, and a backslash and a line break change the step text itself.
     */
    private static final String FORBIDDEN_IN_PROFILE = "\"'${}|\\\n\r"; //$NON-NLS-1$

    /**
     * The stock setting names a passthrough may not carry.
     * <p>
     * Each one changes what this route relies on: the saved profile table, which scenarios run and
     * from where, the client's command line, what stock writes, or how a client or the manager is
     * closed. The names are the pairs of the stock name table of the pinned Vanessa Automation
     * release (main form, {@code ТаблицаИменНоваяСтрока}): the English name the settings loader
     * reads and the Russian name the document carries. A passthrough may use either spelling, so
     * both are here.
     * </p>
     * <p>
     * {@code datatestclients} is the alias of the testing-client data, not of the table itself, so
     * the table's own Russian name is listed beside it. The settings the loader reads without an
     * alias - the two {@code Disable...}/{@code No...} switches and {@code GlobalVars} - are listed
     * by their only name. {@code TestClient} is not a stock setting: it is the block this tool
     * writes for the legacy route, and a named run may not carry it either.
     * </p>
     */
    private static final Set<String> UNSAFE_PASSTHROUGH = lowerCased(
        // The saved profile table and the loaders that decide where it comes from.
        "GlobalVars", //$NON-NLS-1$
        "TestClient", //$NON-NLS-1$
        "КлиентыТестирования", "testclienttable", //$NON-NLS-1$ //$NON-NLS-2$
        "ДанныеКлиентовТестирования", "datatestclients", //$NON-NLS-1$ //$NON-NLS-2$
        "DisableLoadTestClientsTable", //$NON-NLS-1$
        "NoLoadTestClientsTable", //$NON-NLS-1$
        "DisableUserSettingsLoader", //$NON-NLS-1$
        "DisableLoadConfig", "NoLoadConfig", //$NON-NLS-1$ //$NON-NLS-2$
        "ShowMainForm", //$NON-NLS-1$
        // What closes or refuses a client: the named route owns neither.
        "ЗакрытьTestClientПослеЗапускаСценариев", "closetestclient", //$NON-NLS-1$ //$NON-NLS-2$
        "ЗавершитьРаботуСистемы", "vanessashutdown", //$NON-NLS-1$ //$NON-NLS-2$
        "ЗакрыватьКлиентТестированияПринудительно", "forceclosetestclient", //$NON-NLS-1$ //$NON-NLS-2$
        "ТаймаутПередПринудительнымЗакрытиемКлиентаТестирования", //$NON-NLS-1$
        "timeoutbeforeforciblyclosingtestclient", //$NON-NLS-1$
        "РазрешеноЗапускатьТолькоОдинКлиентТестирования", //$NON-NLS-1$
        "OnlyOneTestClientAllowedToRun", //$NON-NLS-1$
        // Which scenarios run at all, and from where. The route names one file of its own.
        "ВыполнитьСценарии", "vanessarun", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогФич", "featurepath", //$NON-NLS-1$ //$NON-NLS-2$
        "СписокФичДляВыполнения", "FeaturesToRun", //$NON-NLS-1$ //$NON-NLS-2$
        // The client's command line and launch.
        "ДополнительныеПараметрыЗапускаКлиентаТестирования", //$NON-NLS-1$
        "AdditionalParametersForLaunchingTheTestingClient", //$NON-NLS-1$
        "КаталогФайловВыводаСлужебныхСообщений", //$NON-NLS-1$
        "DirectoryFilesOutputServiceMessages", //$NON-NLS-1$
        "ДиапазонПортовTestclient", "testclientports", //$NON-NLS-1$ //$NON-NLS-2$
        "ТаймаутЗапуска1С", "testclienttimeout", //$NON-NLS-1$ //$NON-NLS-2$
        "ТипКлиента", "ClientType", //$NON-NLS-1$ //$NON-NLS-2$
        "ИспользоватьКомпонентуVanessaExt", "useaddin", //$NON-NLS-1$ //$NON-NLS-2$
        // What stock writes, which is what this run is read from.
        "ДелатьЛогВыполненияСценариевВЖР", "logtogr", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьЛогВыполненияСценариевВТекстовыйФайл", "logtotext", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьОтчетВФорматеАллюр", "allurecreatereport", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогOutputAllureБазовый", "allurepathbase", //$NON-NLS-1$ //$NON-NLS-2$
        "ДелатьСкриншотПриВозникновенииОшибки", "onerrorscreenshot", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогOutputСкриншоты", "КаталогВыгрузкиСкриншотов", "outputscreenshot", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "ИспользоватьВнешнююКомпонентуДляСкриншотов", "useaddinforscreencapture", //$NON-NLS-1$ //$NON-NLS-2$
        "СпособСнятияСкриншотовВнешнейКомпонентой", "screencaptureaddinmethod"); //$NON-NLS-1$ //$NON-NLS-2$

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
                // The value that was given is not repeated: an answer is a place a caller's text
                // does not come back from.
                return "testManager is refused in the named-profile launch: the manager is the " //$NON-NLS-1$
                    + "process that reads the saved profile, so it is always started and the " //$NON-NLS-1$
                    + "argument may only be left out or true. Nothing was started."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The one sentence the named route answers when {@code vanessaParams} is refused.
     * <p>
     * It names no key and quotes no value. The legacy reader's reason can repeat the caller's own
     * text - the key it refused and the parser's tail - and the named route is a different answer
     * from a different call shape, so it says what class of setting was refused without carrying
     * any of that text into the answer or a log built from it.
     * </p>
     *
     * @return the refusal
     */
    static String whyTheVaParamsWereRefused()
    {
        return "vanessaParams is refused in the named-profile launch: one of the settings it " //$NON-NLS-1$
            + "carries changes the saved profile, the client's command line, the feature the " //$NON-NLS-1$
            + "run plays, the files stock writes or how a client is closed, or it is not one " //$NON-NLS-1$
            + "JSON object of Vanessa settings given as values or lists of them. Nothing was " //$NON-NLS-1$
            + "started."; //$NON-NLS-1$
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
     * The feature file of the named route, bound to the project of the selected configuration.
     */
    static final class BoundFeature
    {
        private final File file;
        private final String refusal;

        private BoundFeature(File file, String refusal)
        {
            this.file = file;
            this.refusal = refusal;
        }

        /**
         * @return true when the path was bound to a file
         */
        boolean bound()
        {
            return refusal == null;
        }

        /**
         * @return the bound file, or {@code null} when the path was refused
         */
        File file()
        {
            return file;
        }

        /**
         * @return the fixed refusal sentence, or {@code null} when the path was bound
         */
        String refusal()
        {
            return refusal;
        }
    }

    /**
     * Binds the feature path to the project of the selected launch configuration.
     * <p>
     * The named route has no working directory of its own: a relative path is resolved against
     * the project the selected configuration starts in, and when that project is not available the
     * path is refused instead of being resolved against the process working directory. An absolute
     * path names itself and needs no project.
     * </p>
     *
     * @param featurePathArg the feature the call named.
     * @param selectedProjectLocation where the selected configuration's project lives, or
     *            <code>null</code> when it is not available.
     * @return the bound file, or the fixed reason it cannot be bound
     */
    static BoundFeature bindFeaturePath(String featurePathArg, File selectedProjectLocation)
    {
        if (featurePathArg == null || featurePathArg.trim().isEmpty())
        {
            return new BoundFeature(null, "featurePath is empty. The named-profile launch takes " //$NON-NLS-1$
                + "one prepared .feature file whose header selects the profile. Nothing was " //$NON-NLS-1$
                + "started."); //$NON-NLS-1$
        }
        String path = featurePathArg.trim();
        File given = new File(path);
        if (given.isAbsolute())
        {
            return new BoundFeature(given.getAbsoluteFile(), null);
        }
        if (selectedProjectLocation == null)
        {
            return new BoundFeature(null, "featurePath is relative and the project of the launch " //$NON-NLS-1$
                + "configuration named by launchConfigurationName is not available to bind it " //$NON-NLS-1$
                + "to. Name the feature by an absolute path or open that project. Nothing was " //$NON-NLS-1$
                + "started."); //$NON-NLS-1$
        }
        return new BoundFeature(new File(selectedProjectLocation, path).getAbsoluteFile(), null);
    }

    /**
     * The one sentence the named route answers when its prepared feature is not there.
     * <p>
     * The legacy refusal names the path and the nearest {@code .feature} files beside it, which
     * helps a caller who typed a path into the legacy route. In this route the path is bound to
     * the project of the selected launch configuration and the files beside it are the
     * workstation's, not the call's, so the answer carries neither and nothing else of the
     * caller's input either.
     * </p>
     *
     * @return the refusal
     */
    static String whyTheFeatureIsNotThere()
    {
        return "featurePath not found: the named-profile launch takes one prepared .feature " //$NON-NLS-1$
            + "file, and no file exists at the path the call named. This route answers without " //$NON-NLS-1$
            + "the path and without the files beside it. Nothing was started."; //$NON-NLS-1$
    }

    /**
     * Why the feature cannot supply the profile name to the stock steps.
     * <p>
     * Stock loads every feature under the directory it is given, so a directory would run files
     * the caller did not name, and it loads by file, so the file has to carry the feature
     * extension. The literal is searched in the bytes and not parsed: the tool needs to know that
     * the caller's own selection header is there, not to understand the scenario. The bytes are
     * read in bounded chunks and left untouched on disk.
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
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".feature")) //$NON-NLS-1$
        {
            return "featurePath does not name a .feature file: stock loads features by the file " //$NON-NLS-1$
                + "it is given, and this route admits only the caller's prepared .feature file."; //$NON-NLS-1$
        }
        byte[] needle = PROFILE_VARIABLE.getBytes(StandardCharsets.UTF_8);
        MarkerSearch search;
        try
        {
            search = searchMarker(file, needle);
        }
        catch (IOException unreadable)
        {
            return "featurePath cannot be read: " + file.getName(); //$NON-NLS-1$
        }
        if (search == MarkerSearch.OVER_BOUND)
        {
            return "featurePath is larger than " + FEATURE_MAX_BYTES //$NON-NLS-1$
                + " bytes; the marker search is bounded and stopped before the whole file was " //$NON-NLS-1$
                + "read. Name the prepared feature."; //$NON-NLS-1$
        }
        if (search == MarkerSearch.ABSENT)
        {
            return "featurePath does not contain " + PROFILE_VARIABLE + ": the run would " //$NON-NLS-1$
                + "connect no profile the caller named. Put the literal in the feature, in the " //$NON-NLS-1$
                + "selection header."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Searches a file for one literal, in bounded chunks, carrying a split match across the
     * boundary.
     * <p>
     * The search reads at most one byte past the bound and never stops at a match: a marker on the
     * first line does not tell whether the file is the caller's prepared feature or a file the
     * bound exists to refuse. FOUND is answered only when the end of the file is reached within
     * the bound; a read that reaches one byte past the bound answers OVER_BOUND, even when the
     * marker was already seen. Memory stays at one chunk plus the carry, whatever the file size.
     * </p>
     *
     * @param file the file to read
     * @param needle the bytes to look for
     * @return what the search found before the bound
     * @throws IOException when the file cannot be read
     */
    private static MarkerSearch searchMarker(File file, byte[] needle) throws IOException
    {
        long budget = FEATURE_MAX_BYTES + 1L;
        long seen = 0;
        boolean found = false;
        byte[] carry = new byte[0];
        try (InputStream stream = Files.newInputStream(file.toPath()))
        {
            byte[] chunk = new byte[FEATURE_READ_CHUNK];
            while (seen < budget)
            {
                int wanted = (int)Math.min(chunk.length, budget - seen);
                int read = stream.read(chunk, 0, wanted);
                if (read == -1)
                {
                    break;
                }
                seen += read;
                byte[] combined = new byte[carry.length + read];
                System.arraycopy(carry, 0, combined, 0, carry.length);
                System.arraycopy(chunk, 0, combined, carry.length, read);
                if (!found && contains(combined, needle))
                {
                    found = true;
                }
                int keep = Math.min(needle.length - 1, combined.length);
                carry = new byte[keep];
                System.arraycopy(combined, combined.length - keep, carry, 0, keep);
            }
        }
        if (seen > FEATURE_MAX_BYTES)
        {
            return MarkerSearch.OVER_BOUND;
        }
        return found ? MarkerSearch.FOUND : MarkerSearch.ABSENT;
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
     * <p>
     * The report is written straight into the directory this run owns, which is the directory the
     * evidence is read from. Stock extends only a filled <em>base</em> directory with a
     * subdirectory named after up to 40 sanitized characters of the current build name
     * ({@code ОтчетыОЗапускеТестов.ПолучитьКаталогОтчетаAllure}, 189-196), and that build name is
     * a setting a saved value or an extra parameter can fill. A base therefore would move the
     * report of such a run one level down and out of reach, and the base itself can be left behind
     * by the settings stock restores before this document is applied: the defaults structure names
     * it with an empty value (object module {@code СтруктураОбщихНастроек}, 157-158 and 243-244),
     * the stored common settings can carry a non-empty one (saved at main 43396-43406, restored at
     * 43935-43938 and applied at 43995-44011), and both run before the command-line document
     * (main 26500 to 43548), which is the last word on the session object. The document therefore
     * clears the base explicitly and names the one plain output directory.
     * </p>
     *
     * @param featurePath the one prepared feature.
     * @param junitFile the report file whose directory is the one output directory of this run.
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
        // Stock Vanessa skips restoring the saved TestClient table in no-form mode.
        document.addProperty("ShowMainForm", true); //$NON-NLS-1$
        document.addProperty("ВыполнитьСценарии", true); //$NON-NLS-1$
        File directory = featurePath.getAbsoluteFile().getParentFile();
        document.addProperty("КаталогФич", directory != null //$NON-NLS-1$
            ? directory.getAbsolutePath() : featurePath.getAbsolutePath());
        JsonArray only = new JsonArray();
        only.add(featurePath.getAbsolutePath());
        document.add("СписокФичДляВыполнения", only); //$NON-NLS-1$
        document.addProperty("ДелатьОтчетВФорматеАллюр", true); //$NON-NLS-1$
        document.addProperty("КаталогВыгрузкиAllure", //$NON-NLS-1$
            junitFile.getAbsoluteFile().getParentFile().getAbsolutePath());
        // Stock restores the stored and default settings before it applies this document (main
        // 43927-44011, object module СтруктураОбщихНастроек 157-158), and this document is applied
        // last (main 26500 to 43548), so an explicit empty base is what keeps a saved non-empty
        // one from making the resolver append the build name.
        document.addProperty("КаталогOutputAllureБазовый", ""); //$NON-NLS-1$ //$NON-NLS-2$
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

}
