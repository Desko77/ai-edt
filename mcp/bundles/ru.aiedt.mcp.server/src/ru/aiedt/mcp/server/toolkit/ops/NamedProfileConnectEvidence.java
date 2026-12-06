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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What the terminal Allure report of one run says about the named-profile selection steps.
 * <p>
 * Vanessa records a scenario in {@code <uuid>-result.json}; a step of its body is in the result's
 * {@code steps}, and a step of its {@code Контекст} is in the {@code befores} of a separate
 * {@code *-container.json} whose {@code children} names the result's GUID and whose name begins
 * with that GUID too. The answer is one of two fixed values and nothing else: a report item with
 * the exact stock step text, the explicit {@code failed} status and an associated finished failed
 * scenario is {@link #SETUP_STEP_FAILED}; everything else is {@link #UNKNOWN}.
 * </p>
 * <p>
 * The read is bounded and terminal by construction. It opens only the result and container files
 * of the one directory it is given, within a file count, a per-file size and a whole-read budget;
 * a file that is not those, an attachment, a text log or the manager's output is not read. A null
 * or unreadable, torn, oversized or ambiguous set gives {@code unknown} rather than a partial
 * answer. No name, message, trace, path or value from the report reaches the answer, an exception
 * or a log: the only text this class produces is one of the two constants.
 * </p>
 */
final class NamedProfileConnectEvidence
{
    /** The fixed value a proven failure of a stock selection step answers. */
    static final String SETUP_STEP_FAILED = "setupStepFailed"; //$NON-NLS-1$

    /** The fixed value every other report answers. */
    static final String UNKNOWN = "unknown"; //$NON-NLS-1$

    /** How many result files one run directory may hold before it is not read. */
    static final int RESULT_FILE_LIMIT = 32;

    /** How many container files one run directory may hold before it is not read. */
    static final int CONTAINER_FILE_LIMIT = 32;

    /** The largest file one read opens. */
    static final long FILE_BYTE_LIMIT = 256L * 1024L;

    /** The most bytes one run directory may make the read open. */
    static final long RUN_BYTE_LIMIT = 2L * 1024L * 1024L;

    /** The tail every scenario result file carries. */
    private static final String RESULT_SUFFIX = "-result.json"; //$NON-NLS-1$

    /** The tail every Контекст container file carries. */
    private static final String CONTAINER_SUFFIX = "-container.json"; //$NON-NLS-1$

    /** The only scenario status that can carry a failed setup step. */
    private static final String FAILED = "failed"; //$NON-NLS-1$

    /** The step list of a scenario body. */
    private static final String STEPS = "steps"; //$NON-NLS-1$

    /** The step list of a Контекст. */
    private static final String BEFORES = "befores"; //$NON-NLS-1$

    /** The GUIDs a container belongs to. */
    private static final String CHILDREN = "children"; //$NON-NLS-1$

    /** The GUID of a scenario result. */
    private static final String UUID = "uuid"; //$NON-NLS-1$

    /** The name of a step or of a container. */
    private static final String NAME = "name"; //$NON-NLS-1$

    /** The explicit status of a step. */
    private static final String STATUS = "status"; //$NON-NLS-1$

    /** The moment a scenario ended; absent while it is still running. */
    private static final String STOP = "stop"; //$NON-NLS-1$

    /** The stock connect step's exact text, up to its argument. */
    private static final String CONNECT =
        "И я подключаю профиль TestClient \""; //$NON-NLS-1$

    /** The stock activation step's exact text, up to its argument. */
    private static final String ACTIVATE =
        "И в таблице клиентов тестирования я активизирую строку '"; //$NON-NLS-1$

    private NamedProfileConnectEvidence()
    {
        // Read through the static entry point.
    }

    /**
     * Reads the terminal evidence of one run.
     *
     * @param runDir the directory of one run; <code>null</code> reads as unknown
     * @param testClientProfile the exact profile the prepared feature names; <code>null</code> or
     *            empty reads as unknown
     * @return {@link #SETUP_STEP_FAILED} or {@link #UNKNOWN}, and nothing else
     */
    static String read(File runDir, String testClientProfile)
    {
        if (runDir == null || testClientProfile == null || testClientProfile.isEmpty())
        {
            return UNKNOWN;
        }
        try
        {
            return readBounded(runDir, testClientProfile);
        }
        catch (IOException | RuntimeException notReadable)
        {
            // The fixed value is the whole answer: a name, a message, a trace or a path from the
            // report must not come back out of here, and an exception's text could carry one.
            return UNKNOWN;
        }
    }

    /**
     * The bounded read itself.
     *
     * @param runDir the run directory.
     * @param profile the profile the feature names.
     * @return the fixed value
     * @throws IOException when a file of the set cannot be read
     */
    private static String readBounded(File runDir, String profile) throws IOException
    {
        File[] results = matching(runDir, RESULT_SUFFIX, RESULT_FILE_LIMIT);
        File[] containers = matching(runDir, CONTAINER_SUFFIX, CONTAINER_FILE_LIMIT);
        if (results == null || containers == null)
        {
            return UNKNOWN;
        }
        long[] budget = {RUN_BYTE_LIMIT};
        List<Context> contexts = new ArrayList<>();
        for (File file : containers)
        {
            JsonObject document = readObject(file, budget);
            if (document == null)
            {
                return UNKNOWN;
            }
            contexts.add(new Context(document));
        }
        for (File file : results)
        {
            JsonObject document = readObject(file, budget);
            if (document == null)
            {
                return UNKNOWN;
            }
            if (!isFinishedFailure(document))
            {
                continue;
            }
            if (hasFailedSetupStep(optionalArray(document, STEPS), profile))
            {
                return SETUP_STEP_FAILED;
            }
            String uuid = optionalString(document, UUID);
            if (uuid == null)
            {
                continue;
            }
            Context context = associatedContext(uuid, contexts);
            if (context == Context.AMBIGUOUS)
            {
                return UNKNOWN;
            }
            if (context != null && hasFailedSetupStep(context.befores(), profile))
            {
                return SETUP_STEP_FAILED;
            }
        }
        return UNKNOWN;
    }

    /**
     * Whether a scenario result is a finished scenario that failed.
     *
     * @param result the result file's object.
     * @return true only for the explicit {@code failed} status with a recorded end
     */
    private static boolean isFinishedFailure(JsonObject result)
    {
        if (!FAILED.equals(optionalString(result, STATUS)))
        {
            return false;
        }
        JsonElement stop = result.get(STOP);
        if (stop == null)
        {
            return false;
        }
        if (!stop.isJsonPrimitive() || !stop.getAsJsonPrimitive().isNumber())
        {
            throw new DamagedReport();
        }
        return true;
    }

    /**
     * Whether a step list carries one exact failed selection step.
     *
     * @param steps the list, or <code>null</code> when the report carries none.
     * @param profile the profile the feature names.
     * @return true when one step matches exactly
     */
    private static boolean hasFailedSetupStep(JsonArray steps, String profile)
    {
        if (steps == null)
        {
            return false;
        }
        for (JsonElement element : steps)
        {
            if (!element.isJsonObject())
            {
                throw new DamagedReport();
            }
            if (isFailedSetupStep(element.getAsJsonObject(), profile))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether one step is the stock selection step for this profile, explicitly failed.
     *
     * @param step the step's object.
     * @param profile the profile the feature names.
     * @return true only for one of the two full stock texts with an exact argument
     */
    private static boolean isFailedSetupStep(JsonObject step, String profile)
    {
        String status = optionalString(step, STATUS);
        String name = optionalString(step, NAME);
        if (status == null || name == null)
        {
            throw new DamagedReport();
        }
        if (!FAILED.equals(status))
        {
            return false;
        }
        for (String argument : new String[] {NamedProfileVaParams.PROFILE_VARIABLE, profile})
        {
            if (name.equals(ACTIVATE + argument + "'") //$NON-NLS-1$
                || name.equals(CONNECT + argument + "\"")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The one container the scenario result is linked to.
     *
     * @param uuid the scenario result's GUID.
     * @param contexts every container of the run.
     * @return the linked container, {@code null} when there is none, or
     *         {@link Context#AMBIGUOUS} when the association cannot be proven
     */
    private static Context associatedContext(String uuid, List<Context> contexts)
    {
        Context found = null;
        for (Context context : contexts)
        {
            boolean named = context.names(uuid);
            boolean carried = context.carries(uuid);
            if (!named && !carried)
            {
                continue;
            }
            if (found != null || !named || !carried)
            {
                return Context.AMBIGUOUS;
            }
            found = context;
        }
        return found;
    }

    /**
     * The files of one suffix in the run directory, within the count bound.
     *
     * @param dir the run directory.
     * @param suffix the file-name tail.
     * @param limit the most such files a read accepts.
     * @return the files sorted by name, or <code>null</code> when the directory or the set is not
     *         one this read may open
     */
    private static File[] matching(File dir, String suffix, int limit)
    {
        if (!dir.isDirectory())
        {
            return null;
        }
        File[] found = dir.listFiles((ignored, name) ->
            name.toLowerCase(Locale.ROOT).endsWith(suffix));
        if (found == null || found.length > limit)
        {
            return null;
        }
        for (File file : found)
        {
            if (!file.isFile())
            {
                return null;
            }
        }
        Arrays.sort(found, Comparator.comparing(File::getName));
        return found;
    }

    /**
     * One JSON object of the run, inside the byte bounds.
     *
     * @param file the file.
     * @param budget the bytes the read has left; reduced by what is read.
     * @return the object, or <code>null</code> when the file is too large, not one JSON object or
     *         changed size while it was read
     * @throws IOException when the file cannot be read
     */
    private static JsonObject readObject(File file, long[] budget) throws IOException
    {
        long size = Files.size(file.toPath());
        if (size > FILE_BYTE_LIMIT || size > budget[0])
        {
            return null;
        }
        byte[] bytes = new byte[(int)size];
        int read = 0;
        try (InputStream stream = Files.newInputStream(file.toPath()))
        {
            while (read < bytes.length)
            {
                int now = stream.read(bytes, read, bytes.length - read);
                if (now < 0)
                {
                    break;
                }
                read += now;
            }
            // A file that shrank or grew between its size and its bytes is not the file that was
            // bounded: reading part of it would answer about a different report.
            if (read != bytes.length || stream.read() != -1)
            {
                return null;
            }
        }
        budget[0] -= size;
        try
        {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (parsed == null || !parsed.isJsonObject())
            {
                return null;
            }
            return parsed.getAsJsonObject();
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
    }

    /**
     * A member that has to be a string when it is there.
     *
     * @param owner the object.
     * @param member the member name.
     * @return the string, or <code>null</code> when the member is absent
     */
    private static String optionalString(JsonObject owner, String member)
    {
        JsonElement value = owner.get(member);
        if (value == null)
        {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
        {
            throw new DamagedReport();
        }
        return value.getAsString();
    }

    /**
     * A member that has to be an array when it is there.
     *
     * @param owner the object.
     * @param member the member name.
     * @return the array, or <code>null</code> when the member is absent
     */
    private static JsonArray optionalArray(JsonObject owner, String member)
    {
        JsonElement value = owner.get(member);
        if (value == null)
        {
            return null;
        }
        if (!value.isJsonArray())
        {
            throw new DamagedReport();
        }
        return value.getAsJsonArray();
    }

    /**
     * A report whose server data does not have the shape its writer gives it.
     */
    private static final class DamagedReport extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        DamagedReport()
        {
            super();
        }
    }

    /**
     * One {@code Контекст} container of the run.
     */
    private static final class Context
    {
        /** The container an association cannot be proven to be. */
        static final Context AMBIGUOUS = new Context();

        private final String name;
        private final JsonArray children;
        private final JsonArray befores;

        private Context()
        {
            this.name = null;
            this.children = null;
            this.befores = null;
        }

        /**
         * A container read from its file.
         *
         * @param container the container's object.
         */
        Context(JsonObject container)
        {
            name = optionalString(container, NAME);
            children = optionalArray(container, CHILDREN);
            befores = optionalArray(container, BEFORES);
            if (children != null)
            {
                for (JsonElement child : children)
                {
                    if (!child.isJsonPrimitive() || !child.getAsJsonPrimitive().isString())
                    {
                        throw new DamagedReport();
                    }
                }
            }
        }

        /**
         * Whether the container's name carries the scenario's GUID.
         *
         * @param uuid the scenario result's GUID.
         * @return true when the name begins with it
         */
        boolean names(String uuid)
        {
            return name != null && name.startsWith(uuid);
        }

        /**
         * Whether the container's {@code children} names the scenario's GUID.
         *
         * @param uuid the scenario result's GUID.
         * @return true when one child is exactly it
         */
        boolean carries(String uuid)
        {
            if (children == null)
            {
                return false;
            }
            for (JsonElement child : children)
            {
                if (uuid.equals(child.getAsString()))
                {
                    return true;
                }
            }
            return false;
        }

        /**
         * @return the {@code Контекст} step list, or <code>null</code> when there is none
         */
        JsonArray befores()
        {
            return befores;
        }
    }
}
