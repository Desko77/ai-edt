/**
 * AI-EDT - 1C AI tools for EDT - Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/**
 * What the terminal Allure report of one run says about the named-profile selection steps.
 * <p>
 * The pinned writer puts a scenario in {@code <uuid>-result.json} and its {@code Контекст} in
 * {@code <uuid>-container.json}. The container's {@code children} names the scenario's GUID, and
 * its JSON {@code name} is written as {@code Контекст_<scenario name>} - it is not the GUID and is
 * not what links the two files. A step of the scenario body is in the result's {@code steps}; a
 * step of the {@code Контекст} is in the container's {@code befores}. A finished failed scenario
 * with an exact finished failed selection step supplies {@link #SETUP_STEP_FAILED}; the setup is
 * otherwise {@link #UNKNOWN}. Independently, the scenario outcome is failed if any result is a
 * finished failure, passed if at least one result exists and all results finished and passed,
 * and unknown otherwise. Neither observation identifies the connected peer.
 * </p>
 * <p>
 * The read is terminal, bounded and strict. It enumerates the one directory it is given through a
 * stream, refusing a symlink, a non-regular entry, too many entries or too many result and
 * container files before allocating any list of them. Each file is opened without following a
 * link and read within a per-file byte bound and a whole-read budget. The bytes are decoded as
 * strict UTF-8 and walked with a strict {@link JsonReader}: malformed JSON, malformed UTF-8, a
 * second top-level value, a duplicate member name, or a duplicate {@code name}/{@code status}/
 * {@code stage} inside a step is a damaged report, not a fact read last-wins. Every candidate is
 * validated before any failure is claimed, so a damaged or duplicate file that sorts after a
 * proven one turns the answer into {@code unknown} rather than being missed. No name, message,
 * trace, path or value from the report reaches the answer, an exception or a log: the only text
 * this class produces consists of fixed status constants.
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

    /** How many directory entries one read may enumerate before it is not read. */
    static final int DIRECTORY_ENTRY_LIMIT = 4096;

    /** The largest file one read opens. */
    static final long FILE_BYTE_LIMIT = 256L * 1024L;

    /** The most bytes one run directory may make the read open. */
    static final long RUN_BYTE_LIMIT = 2L * 1024L * 1024L;

    /** The tail every scenario result file carries. */
    private static final String RESULT_SUFFIX = "-result.json"; //$NON-NLS-1$

    /** The tail every {@code Контекст} container file carries. */
    private static final String CONTAINER_SUFFIX = "-container.json"; //$NON-NLS-1$

    /** The only scenario status that can carry a failed setup step. */
    private static final String FAILED = "failed"; //$NON-NLS-1$

    /** The status of a passing scenario. */
    private static final String PASSED = "passed"; //$NON-NLS-1$

    /** The only step stage a completed step carries. */
    private static final String FINISHED = "finished"; //$NON-NLS-1$

    /** The step list of a scenario body. */
    private static final String STEPS = "steps"; //$NON-NLS-1$

    /** The step list of a {@code Контекст}. */
    private static final String BEFORES = "befores"; //$NON-NLS-1$

    /** The GUIDs a container belongs to. */
    private static final String CHILDREN = "children"; //$NON-NLS-1$

    /** The GUID of a scenario result. */
    private static final String UUID = "uuid"; //$NON-NLS-1$

    /** The name of a step. */
    private static final String NAME = "name"; //$NON-NLS-1$

    /** The explicit status of a scenario or a step. */
    private static final String STATUS = "status"; //$NON-NLS-1$

    /** The stage of a step. */
    private static final String STAGE = "stage"; //$NON-NLS-1$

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
        return terminal(runDir, testClientProfile).setup();
    }

    /** Fixed independent setup and scenario observations from the same bounded read. */
    record Terminal(String setup, String scenario) { }

    private static final Terminal UNOBSERVED = new Terminal(UNKNOWN, UNKNOWN);

    static Terminal terminal(File runDir, String testClientProfile)
    {
        if (runDir == null || testClientProfile == null || testClientProfile.isEmpty())
        {
            return UNOBSERVED;
        }
        try
        {
            return readBounded(runDir, testClientProfile);
        }
        catch (IOException | RuntimeException notReadable)
        {
            // The fixed value is the whole answer: a name, a message, a trace or a path from the
            // report must not come back out of here, and an exception's text could carry one.
            return UNOBSERVED;
        }
    }

    /**
     * The bounded, all-candidates-first read.
     *
     * @param runDir the run directory.
     * @param profile the profile the feature names.
     * @return the fixed value
     * @throws IOException when a file of the set cannot be read
     */
    private static Terminal readBounded(File runDir, String profile) throws IOException
    {
        Candidates candidates = candidates(runDir);
        if (candidates == null)
        {
            return UNOBSERVED;
        }
        long[] budget = {RUN_BYTE_LIMIT};
        List<Container> containers = new ArrayList<>();
        for (File file : candidates.containers)
        {
            Scanned document = readScanned(file, budget);
            if (document == null)
            {
                return UNOBSERVED;
            }
            containers.add(new Container(file.getName(), document));
        }
        boolean proven = false;
        boolean ambiguousContext = false;
        boolean allPassed = !candidates.results.isEmpty();
        boolean anyFailed = false;
        Set<String> guids = new HashSet<>();
        for (File file : candidates.results)
        {
            Scanned document = readScanned(file, budget);
            if (document == null || document.uuid == null || document.status == null || document.steps == null)
            {
                return UNOBSERVED;
            }
            if (!guids.add(document.uuid))
            {
                // Two results with one GUID make the container attribution ambiguous.
                return UNOBSERVED;
            }
            boolean finishedFailed = document.finished && FAILED.equals(document.status);
            anyFailed |= finishedFailed;
            allPassed &= document.finished && PASSED.equals(document.status);
            if (!finishedFailed || ambiguousContext)
            {
                continue;
            }
            if (hasFailedSetupStep(document.steps, profile))
            {
                proven = true;
                continue;
            }
            Container context = contextOf(document.uuid, containers);
            if (context == Container.AMBIGUOUS)
            {
                ambiguousContext = true;
                continue;
            }
            if (context != null && hasFailedSetupStep(context.befores, profile))
            {
                proven = true;
            }
        }
        String scenario = anyFailed ? FAILED : (allPassed ? PASSED : UNKNOWN);
        return new Terminal(proven && !ambiguousContext ? SETUP_STEP_FAILED : UNKNOWN, scenario);
    }

    /**
     * The container the scenario is linked to: the file named after its GUID and carrying that
     * GUID in {@code children}.
     *
     * @param uuid the scenario result's GUID.
     * @param containers every container of the run.
     * @return the linked container, {@code null} when there is none, or
     *         {@link Container#AMBIGUOUS} when the association cannot be proven
     */
    private static Container contextOf(String uuid, List<Container> containers)
    {
        String expectedName = uuid + CONTAINER_SUFFIX;
        Container named = null;
        for (Container container : containers)
        {
            int carried = container.carried(uuid);
            if (carried > 1)
            {
                return Container.AMBIGUOUS;
            }
            boolean isNamed = expectedName.equals(container.fileName());
            if (isNamed)
            {
                if (named != null)
                {
                    return Container.AMBIGUOUS;
                }
                named = container;
            }
            if (carried == 1 && !isNamed)
            {
                // A file claims the GUID without being named after it: the pinned writer does not
                // do that, so the set cannot be attributed.
                return Container.AMBIGUOUS;
            }
        }
        if (named == null)
        {
            return null;
        }
        if (named.carried(uuid) != 1)
        {
            return Container.AMBIGUOUS;
        }
        return named;
    }

    /**
     * Whether a step list carries one exact finished failed selection step.
     *
     * @param steps the list.
     * @param profile the profile the feature names.
     * @return true when one step matches exactly
     */
    private static boolean hasFailedSetupStep(List<Step> steps, String profile)
    {
        for (Step step : steps)
        {
            if (isFailedSetupStep(step, profile))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether one step is the stock selection step for this profile, explicit and finished.
     *
     * @param step the step.
     * @param profile the profile the feature names.
     * @return true only for one of the two full stock texts with an exact argument
     */
    private static boolean isFailedSetupStep(Step step, String profile)
    {
        if (step.name == null || step.status == null)
        {
            throw new DamagedReport();
        }
        if (!FAILED.equals(step.status) || !FINISHED.equals(step.stage))
        {
            return false;
        }
        for (String argument : new String[] {NamedProfileVaParams.PROFILE_VARIABLE, profile})
        {
            if (step.name.equals(ACTIVATE + argument + "'") //$NON-NLS-1$
                || step.name.equals(CONNECT + argument + "\"")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The result and container files of the run directory, within the enumeration bounds.
     *
     * @param runDir the run directory.
     * @return the two lists sorted by name, or <code>null</code> when the directory or the set is
     *         not one this read may enumerate
     * @throws IOException when the directory cannot be opened
     */
    private static Candidates candidates(File runDir) throws IOException
    {
        Path dir = runDir.toPath();
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
        {
            return null;
        }
        List<File> results = new ArrayList<>();
        List<File> containers = new ArrayList<>();
        int entries = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir))
        {
            for (Path entry : stream)
            {
                entries++;
                if (entries > DIRECTORY_ENTRY_LIMIT)
                {
                    return null;
                }
                String name = entry.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                boolean isResult = lower.endsWith(RESULT_SUFFIX);
                boolean isContainer = lower.endsWith(CONTAINER_SUFFIX);
                if (!isResult && !isContainer)
                {
                    continue;
                }
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))
                {
                    return null;
                }
                if (isResult)
                {
                    if (results.size() >= RESULT_FILE_LIMIT)
                    {
                        return null;
                    }
                    results.add(entry.toFile());
                }
                if (isContainer)
                {
                    if (containers.size() >= CONTAINER_FILE_LIMIT)
                    {
                        return null;
                    }
                    containers.add(entry.toFile());
                }
            }
        }
        results.sort(Comparator.comparing(File::getName));
        containers.sort(Comparator.comparing(File::getName));
        return new Candidates(results, containers);
    }

    /**
     * One file of the run, inside the byte bounds and the whole-read budget.
     *
     * @param file the file.
     * @param budget the bytes the read has left; reduced by what is read.
     * @return the scanned document, or <code>null</code> when the file is too large for the bounds
     * @throws IOException when the file cannot be read or is not well-formed UTF-8/JSON
     */
    private static Scanned readScanned(File file, long[] budget) throws IOException
    {
        long limit = Math.min(FILE_BYTE_LIMIT, budget[0]);
        byte[] bytes = readBytes(file, limit);
        if (bytes == null)
        {
            return null;
        }
        budget[0] -= bytes.length;
        return scan(bytes);
    }

    /**
     * Reads a file whole, up to a byte limit, without following a link.
     *
     * @param file the file.
     * @param limit the most bytes this read accepts.
     * @return the bytes, or <code>null</code> when the file is longer than the limit
     * @throws IOException when the file cannot be opened or read
     */
    private static byte[] readBytes(File file, long limit) throws IOException
    {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        long read = 0;
        try (InputStream stream = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        {
            while (true)
            {
                int now = stream.read(chunk);
                if (now < 0)
                {
                    break;
                }
                read += now;
                if (read > limit)
                {
                    return null;
                }
                collected.write(chunk, 0, now);
            }
        }
        return collected.toByteArray();
    }

    /**
     * Walks one run file with a strict JSON reader and keeps only the members this class reads.
     *
     * @param bytes the file's bytes.
     * @return the scanned document
     * @throws IOException when the bytes are not well-formed UTF-8 or strict JSON
     */
    private static Scanned scan(byte[] bytes) throws IOException
    {
        int offset = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
            && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        JsonReader reader = new JsonReader(new InputStreamReader(
            new ByteArrayInputStream(bytes, offset, bytes.length - offset), decoder));
        reader.setLenient(false);
        Scanned scanned = new Scanned();
        Set<String> seen = new HashSet<>();
        reader.beginObject();
        while (reader.hasNext())
        {
            String member = reader.nextName();
            if (!seen.add(member))
            {
                // The last value would win, and which one it is would be an accident of the
                // writer: an ambiguous document proves nothing.
                throw new DamagedReport();
            }
            if (UUID.equals(member))
            {
                scanned.uuid = string(reader);
            }
            else if (STATUS.equals(member))
            {
                scanned.status = string(reader);
            }
            else if (STOP.equals(member))
            {
                scanned.finished = stop(reader);
            }
            else if (STEPS.equals(member))
            {
                scanned.steps = steps(reader);
            }
            else if (CHILDREN.equals(member))
            {
                scanned.children = strings(reader);
            }
            else if (BEFORES.equals(member))
            {
                scanned.befores = steps(reader);
            }
            else
            {
                reader.skipValue();
            }
        }
        reader.endObject();
        if (reader.peek() != JsonToken.END_DOCUMENT)
        {
            throw new DamagedReport();
        }
        return scanned;
    }

    /**
     * A member that has to be a JSON string.
     *
     * @param reader the reader.
     * @return the string
     * @throws IOException when the member is not a string
     */
    private static String string(JsonReader reader) throws IOException
    {
        if (reader.peek() != JsonToken.STRING)
        {
            throw new DamagedReport();
        }
        return reader.nextString();
    }

    /**
     * The {@code stop} member: when the file's own run ended.
     * <p>
     * The stock writer states an absent end as a JSON null rather than by leaving the member out,
     * so a null is a file that has not ended yet - not a damaged one. A number is the end moment.
     * Any other token is still a report whose data does not have the shape the writer gives it.
     * </p>
     *
     * @param reader the reader.
     * @return true when the member is a number, false when it is a JSON null
     * @throws IOException when the member is neither
     */
    private static boolean stop(JsonReader reader) throws IOException
    {
        if (reader.peek() == JsonToken.NULL)
        {
            reader.nextNull();
            return false;
        }
        return number(reader);
    }

    /**
     * A member that has to be a JSON number.
     *
     * @param reader the reader.
     * @return true when the member was a number
     * @throws IOException when the member is not a number
     */
    private static boolean number(JsonReader reader) throws IOException
    {
        if (reader.peek() != JsonToken.NUMBER)
        {
            throw new DamagedReport();
        }
        reader.nextDouble();
        return true;
    }

    /**
     * A member that has to be an array of strings.
     *
     * @param reader the reader.
     * @return the strings
     * @throws IOException when the member is not an array of strings
     */
    private static List<String> strings(JsonReader reader) throws IOException
    {
        List<String> values = new ArrayList<>();
        reader.beginArray();
        while (reader.hasNext())
        {
            values.add(string(reader));
        }
        reader.endArray();
        return values;
    }

    /**
     * A member that has to be an array of step objects.
     *
     * @param reader the reader.
     * @return the steps
     * @throws IOException when the member is not an array of objects
     */
    private static List<Step> steps(JsonReader reader) throws IOException
    {
        List<Step> steps = new ArrayList<>();
        reader.beginArray();
        while (reader.hasNext())
        {
            steps.add(step(reader));
        }
        reader.endArray();
        return steps;
    }

    /**
     * One step object; only its name, status and stage are read, and each only once.
     *
     * @param reader the reader.
     * @return the step
     * @throws IOException when the value is not an object or a read member is not a string
     */
    private static Step step(JsonReader reader) throws IOException
    {
        Step step = new Step();
        Set<String> seen = new HashSet<>();
        reader.beginObject();
        while (reader.hasNext())
        {
            String member = reader.nextName();
            boolean named = NAME.equals(member);
            boolean stated = STATUS.equals(member);
            boolean staged = STAGE.equals(member);
            if (!named && !stated && !staged)
            {
                reader.skipValue();
                continue;
            }
            if (!seen.add(member))
            {
                throw new DamagedReport();
            }
            if (named)
            {
                step.name = string(reader);
            }
            else if (stated)
            {
                step.status = string(reader);
            }
            else
            {
                step.stage = string(reader);
            }
        }
        reader.endObject();
        return step;
    }

    /**
     * The files of one run that this class reads.
     */
    private static final class Candidates
    {
        final List<File> results;
        final List<File> containers;

        Candidates(List<File> results, List<File> containers)
        {
            this.results = results;
            this.containers = containers;
        }
    }

    /**
     * The members of one run file that this class reads.
     */
    private static final class Scanned
    {
        String uuid;
        String status;
        boolean finished;
        List<Step> steps;
        List<String> children;
        List<Step> befores;
    }

    /**
     * One step's name, status and stage.
     */
    private static final class Step
    {
        String name;
        String status;
        String stage;
    }

    /**
     * One {@code Контекст} container of the run.
     */
    private static final class Container
    {
        /** The container an association cannot be proven to be. */
        static final Container AMBIGUOUS = new Container(null, null, null);

        private final String fileName;
        private final List<String> children;
        private final List<Step> befores;

        private Container(String fileName, List<String> children, List<Step> befores)
        {
            this.fileName = fileName;
            this.children = children;
            this.befores = befores;
        }

        /**
         * A container read from its file.
         *
         * @param fileName the file's base name.
         * @param document the scanned file.
         */
        Container(String fileName, Scanned document)
        {
            if (document.children == null || document.befores == null)
            {
                throw new DamagedReport();
            }
            this.fileName = fileName;
            this.children = document.children;
            this.befores = document.befores;
        }

        /**
         * @return the file's base name
         */
        String fileName()
        {
            return fileName;
        }

        /**
         * How many children are exactly the given GUID.
         *
         * @param uuid the scenario result's GUID.
         * @return the count
         */
        int carried(String uuid)
        {
            int count = 0;
            for (String child : children)
            {
                if (child.equals(uuid))
                {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * A report whose data does not have the shape the pinned writer gives it.
     */
    private static final class DamagedReport extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        DamagedReport()
        {
            super();
        }
    }
}
