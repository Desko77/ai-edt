/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.ops.ProjectAdminFacadeTool;
import ru.aiedt.mcp.server.wire.JsonUtils;

/**
 * The argument names a call may carry even though no schema declares them, and the question of
 * which of a call's names the tool it addresses does not accept at all.
 *
 * <p>An argument a tool does not know used to be dropped in silence. The tool ran, the answer said
 * success, and the caller read that success as "my value was applied" - for a reading tool the
 * caller kept a result it believed had been narrowed by a filter that never arrived, and for a
 * writing tool a mistyped field was simply not written. Nothing anywhere said a word, because the
 * flattening the protocol layer does is a map lookup: a name nobody reads and a name nobody sent
 * look the same from inside the tool.</p>
 *
 * <p>So the names a call may carry are worked out before the tool runs, from three sources:</p>
 * <ul>
 *   <li>the tool's own schema - the arguments it advertises;</li>
 *   <li>for a facade, the parameters of the operation the call names, from
 *       {@link OperationParameters}. A facade advertises a union of every operation's arguments
 *       and says in prose which belong to which, so its schema alone is neither the whole truth
 *       nor a lie: the operation the call names is what decides;</li>
 *   <li>the call-level vocabulary below - the keys the server itself understands, and the spellings
 *       a shared reader accepts beside the declared one.</li>
 * </ul>
 *
 * <p>That vocabulary is one list, here, and not a rule scattered over the tools. It has three
 * parts, and each is the reason a name a schema never mentions is still not a mistake:</p>
 *
 * <p><b>Service fields</b> - the call's own controls. They steer dispatch, preview, batching,
 * polling a run, help and the project a facade resolves before it dispatches. A tool never has to
 * declare one, and a client that sends one is steering the call rather than asking the tool for
 * something. They are read by the router and by {@code ToolRoad} before any tool runs, and by the
 * facades on the way down.</p>
 *
 * <p><b>Aliases</b> - another spelling of one argument, accepted by the reader that reads it.
 * {@link TimeoutArgs} reads a wait under four names so a caller written against an older build
 * keeps working, and the argument it reads them for is declared once; the other spellings therefore
 * appear in a call without appearing in the schema, which is exactly what an alias is.</p>
 *
 * <p><b>Unannounced arguments</b> - arguments a tool really reads and does not advertise. They are
 * registered rather than declared because advertising an argument is a separate change with its own
 * contract, and because the point of the list is that it can only shrink: the census fails while one
 * of them is still read, so the day it leaves the code its line leaves this class too.</p>
 *
 * <p>Nothing else is lenient. A name outside those sources is reported: the call is refused
 * before anything runs when the tool writes, and answered with a notice naming the ignored name
 * when it only reads. Which of the two it is, is not this class's question - the server already
 * answers "does this tool write" for the tool catalogue (see
 * {@code wire.ToolAnnotations#writes}), and the router asks it there.</p>
 */
public final class ArgumentVocabulary
{
    /**
     * Keys that belong to the call rather than to the tool: dispatch, preview, batching, polling,
     * help and the project a facade resolves before it hands the call down. Read by the router, by
     * {@code ToolRoad} and by the facades, never by a tool's own argument reading - which is why no
     * schema declares them and why they must not be taken for typos.
     */
    private static final Set<String> SERVICE_FIELDS = Collections.unmodifiableSet(
        new HashSet<>(Arrays.asList("operation", //$NON-NLS-1$
            "action", //$NON-NLS-1$
            "dryRun", //$NON-NLS-1$
            "batch", //$NON-NLS-1$
            "operations", //$NON-NLS-1$
            "stopOnError", //$NON-NLS-1$
            "runKey", //$NON-NLS-1$
            "operationId", //$NON-NLS-1$
            "topic", //$NON-NLS-1$
            "confirm", //$NON-NLS-1$
            "find", //$NON-NLS-1$
            "projectName"))); //$NON-NLS-1$

    /**
     * Other spellings of an argument a reader accepts beside the declared one.
     * <p>
     * A wait is read by {@link TimeoutArgs} under {@code timeoutSeconds} and three legacy names, and
     * a few readers fall back to a second name when the declared one is absent: the step tool reads
     * {@code mode} for its {@code kind}, the problems reader {@code project} for the project name,
     * the marked-objects reader {@code markers} for its tags. Registering them is what keeps a
     * caller written against an older build from being refused a name the server does read.
     * </p>
     */
    private static final Set<String> ALIASES = Collections.unmodifiableSet(
        new HashSet<>(Arrays.asList(TimeoutArgs.CANONICAL,
            "timeoutMs", //$NON-NLS-1$
            "waitSeconds", //$NON-NLS-1$
            "timeout", //$NON-NLS-1$
            "mode", //$NON-NLS-1$
            "project", //$NON-NLS-1$
            "markers"))); //$NON-NLS-1$

    /**
     * Arguments a tool reads and does not advertise.
     * <p>
     * Each is a real argument of the tool beside it - one only a refusal's prose ever told a caller
     * about - so dropping it would turn away calls that work. They are registered rather than added
     * to the schemas because advertising an argument is a separate change with its own contract; the
     * census names them here so the list cannot grow quietly, and the day one of them is declared,
     * the check asks for its line to be removed.
     * </p>
     */
    private static final Set<String> UNANNOUNCED_ARGUMENTS = Collections.unmodifiableSet(
        new HashSet<>(Arrays.asList("applicationId"))); // read by the step tool //$NON-NLS-1$

    /** The operation argument a facade dispatches on. */
    private static final String ARG_OPERATION = "operation"; //$NON-NLS-1$

    /** The action argument the debugger dispatches on. Upkeep actions are schema-declared. */
    private static final String ARG_ACTION = "action"; //$NON-NLS-1$

    /** The schema member that carries a tool's declared arguments. */
    private static final String MEMBER_PROPERTIES = "properties"; //$NON-NLS-1$

    /** Project administration advertises these keys, but only its upkeep operation reads them. */
    private static final Set<String> PROJECT_UPKEEP_KEYS =
        Set.of("source", "offerId", "restart"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private ArgumentVocabulary()
    {
    }

    /**
     * Every name this class accepts on behalf of tools: the service fields, the aliases and the
     * arguments a tool reads without advertising them.
     * <p>
     * For a caller that needs the answer as data - {@link UnreadArguments} asks it per call, and
     * {@code scripts/check-argument-vocabulary.py} weighs every entry against the sources.
     * </p>
     *
     * @return the names, unmodifiable
     */
    public static Set<String> callLevelNames()
    {
        Set<String> names = new LinkedHashSet<>(SERVICE_FIELDS);
        names.addAll(ALIASES);
        names.addAll(UNANNOUNCED_ARGUMENTS);
        return Collections.unmodifiableSet(names);
    }

    /**
     * Whether a name is one the server understands without any schema declaring it.
     *
     * @param name the argument name; may be <code>null</code>
     * @return {@code true} for a service field, a registered alias or an unannounced argument
     */
    public static boolean isCallLevel(String name)
    {
        return name != null && (SERVICE_FIELDS.contains(name) || ALIASES.contains(name)
            || UNANNOUNCED_ARGUMENTS.contains(name));
    }

    /**
     * Reads one call's names against what the tool it addresses accepts.
     *
     * @param toolName the name the caller used, which is what the answer has to name back; may be
     *            <code>null</code>, in which case the tool's own name is used
     * @param tool the tool the call reached
     * @param arguments the flattened arguments; may be <code>null</code>
     * @return the reading; {@link Reading#established()} says whether its answer is knowledge or an
     *         absence of record
     */
    public static Reading read(String toolName, IMcpTool tool, Map<String, String> arguments)
    {
        String named = toolName != null && !toolName.isEmpty() ? toolName
            : tool == null ? null : tool.getName();
        if (tool == null)
        {
            return new Reading(named, null, Collections.emptySet(), false, null);
        }
        Set<String> declared = declaredBy(tool);
        if (declared == null)
        {
            // A schema that does not parse tells nothing about what the tool takes, and refusing
            // every call of that tool over it would be an answer invented here. The catalogue takes
            // the whole server down on an unreadable schema, so this is a narrow safety net.
            return new Reading(named, null, Collections.emptySet(), false, arguments);
        }
        if (tool instanceof ProjectAdminFacadeTool)
        {
            // Only the normalized operation's row may admit these keys, not the schema union.
            declared.removeAll(PROJECT_UPKEEP_KEYS);
        }
        String operation = operationOf(arguments);
        if (operation != null)
        {
            List<String> recorded = recordedFor(tool, operation);
            if (!recorded.isEmpty())
            {
                declared.addAll(recorded);
            }
            else if (isRecordedFacade(tool))
            {
                // A facade the map covers but this operation is not in: the map states its own gaps,
                // and judging the call by the schema union alone would either refuse the arguments
                // the operation really reads or pass the ones it does not. Not recorded is not the
                // same as "takes nothing", so this says nothing.
                return new Reading(named, operation, Collections.emptySet(), false, arguments);
            }
            // A tool that is no facade of the map keeps its own schema as the answer, even when the
            // call names an operation: a plain tool that reads an `operation`-shaped key has no
            // operation vocabulary to consult, and its schema is all there is to go by.
        }
        declared.addAll(callLevelNames());
        return new Reading(named, operation, declared, true, arguments);
    }

    /**
     * The arguments a tool's own schema declares.
     *
     * @param tool the tool
     * @return the names, empty when the schema declares none, or <code>null</code> when it cannot be
     *         read
     */
    private static Set<String> declaredBy(IMcpTool tool)
    {
        try
        {
            JsonElement schema = JsonParser.parseString(tool.getInputSchema());
            if (schema == null || !schema.isJsonObject())
            {
                return new HashSet<>();
            }
            JsonElement properties = schema.getAsJsonObject().get(MEMBER_PROPERTIES);
            if (properties == null || !properties.isJsonObject())
            {
                return new HashSet<>();
            }
            JsonObject declared = properties.getAsJsonObject();
            return new HashSet<>(declared.keySet());
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
    }

    /**
     * The parameters the operation map records for this tool and the operation it names.
     * <p>
     * Walked up the class hierarchy because a write door is a subclass that renames the tool and
     * dispatches through its base: {@code create_tag} is what a client calls, {@code TagAdminFacadeTool}
     * is what the map records the parameters under, and the caller must not lose the operation's
     * vocabulary to that split.
     * </p>
     *
     * @param tool the tool the call reached
     * @param operation the operation the call names, already normalized
     * @return the parameters recorded for it, or an empty list when nothing is recorded
     */
    private static List<String> recordedFor(IMcpTool tool, String operation)
    {
        List<String> found = new ArrayList<>();
        for (Class<?> type = tool.getClass(); type != null && IMcpTool.class.isAssignableFrom(type);
            type = type.getSuperclass())
        {
            found.addAll(OperationParameters.of(type.getSimpleName(), operation));
        }
        return found;
    }

    /**
     * Whether the operation map records any operation of this tool's class or of a class it extends.
     * <p>
     * Tells the two kinds of "not recorded" apart: a facade the map covers and missed one operation
     * - where silence is the honest answer - from a tool that has no operations at all, whose schema
     * is the whole truth even when the call carries an operation-shaped key.
     * </p>
     *
     * @param tool the tool the call reached
     * @return {@code true} when the map knows operations of this family
     */
    private static boolean isRecordedFacade(IMcpTool tool)
    {
        for (Class<?> type = tool.getClass(); type != null && IMcpTool.class.isAssignableFrom(type);
            type = type.getSuperclass())
        {
            if (OperationParameters.recordsFacade(type.getSimpleName()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The operation a call names, in the snake_case form the map and the facades key on.
     *
     * @param arguments the call's arguments; may be <code>null</code>
     * @return the operation, or <code>null</code> when the call names none - which is the right
     *         answer for a tool that has no operations at all
     */
    private static String operationOf(Map<String, String> arguments)
    {
        if (arguments == null || arguments.isEmpty())
        {
            return null;
        }
        String operation = JsonUtils.normalizeOperationToken(
            JsonUtils.extractStringArgument(arguments, ARG_OPERATION));
        if (operation == null || operation.isBlank())
        {
            operation = JsonUtils.normalizeOperationToken(
                JsonUtils.extractStringArgument(arguments, ARG_ACTION));
        }
        return operation == null || operation.isBlank() ? null : operation;
    }

    /**
     * What one call's names are worth against the tool it reached.
     * <p>
     * Answers the names the tool does not accept, and the two sentences a caller can be given about
     * them: a refusal for a writing tool, which has not run, and a notice for a reading one, which
     * has.
     * </p>
     */
    public static final class Reading
    {
        private final String toolName;

        private final String operation;

        private final Set<String> accepted;

        private final boolean established;

        /** The names the tool does not accept, sorted; empty when there are none or nothing is known. */
        private final List<String> unknown;

        private Reading(String toolName, String operation, Set<String> accepted, boolean established,
            Map<String, String> arguments)
        {
            this.toolName = toolName;
            this.operation = operation;
            this.accepted = accepted;
            this.established = established;
            List<String> found = new ArrayList<>();
            if (established && arguments != null)
            {
                for (String name : new TreeSet<>(arguments.keySet()))
                {
                    if (!accepted.contains(name))
                    {
                        found.add(name);
                    }
                }
            }
            this.unknown = Collections.unmodifiableList(found);
        }

        /**
         * Whether this reading is knowledge - the accepted names are complete - or an absence of
         * record, in which case it says nothing about any name.
         *
         * @return {@code true} when the answer can be acted on
         */
        public boolean established()
        {
            return established;
        }

        /**
         * The operation the call named, when it named one the map records.
         *
         * @return the operation, or <code>null</code>
         */
        public String operation()
        {
            return operation;
        }

        /**
         * The names the tool does not accept, sorted.
         *
         * @return the names; empty when there are none, when nothing was supplied, or when the
         *         reading is not established
         */
        public List<String> unknown()
        {
            return unknown;
        }

        /**
         * The nearest declared name to one this tool does not accept.
         *
         * @param name a name from {@link #unknown()}
         * @return the closest declared name, or <code>null</code> when none is close enough to
         *         suggest
         */
        public String suggestionFor(String name)
        {
            return TextSuggest.closest(name, accepted);
        }

        /**
         * The refusal a writing tool's call is answered with, before the tool runs.
         *
         * @return the message; never <code>null</code>, and never empty for a non-empty
         *         {@link #unknown()}
         */
        public String refusal()
        {
            StringBuilder text = new StringBuilder(header()).append(" does not accept "); //$NON-NLS-1$
            text.append(describe(unknown.size() > 1));
            text.append(". Nothing was executed: an argument this tool does not declare would have " //$NON-NLS-1$
                + "been dropped in silence, and the call would have come back looking like a success."); //$NON-NLS-1$
            return text.toString();
        }

        /**
         * The notice a reading tool's answer is preceded with: it ran, with the name left out.
         *
         * @return the message; never <code>null</code>
         */
        public String notice()
        {
            StringBuilder text = new StringBuilder(header()).append(" does not accept "); //$NON-NLS-1$
            text.append(describe(unknown.size() > 1));
            text.append(", so it answered the call without "); //$NON-NLS-1$
            text.append(unknown.size() == 1 ? "that value" : "those values"); //$NON-NLS-1$ //$NON-NLS-2$
            text.append(". The rest of this answer is the tool's own."); //$NON-NLS-1$
            return text.toString();
        }

        /**
         * The tool the call reached, with the operation when it named one.
         *
         * @return the opening of both sentences
         */
        private String header()
        {
            StringBuilder header = new StringBuilder("Tool '").append(toolName).append('\''); //$NON-NLS-1$
            if (operation != null)
            {
                header.append(" (operation '").append(operation).append("')"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return header.toString();
        }

        /**
         * Renders the unknown names, each with the nearest declared one beside it.
         *
         * @param plural whether the sentence speaks of more than one name
         * @return the clause, without the full stop
         */
        private String describe(boolean plural)
        {
            StringBuilder text = new StringBuilder(plural ? "the arguments " : "the argument "); //$NON-NLS-1$ //$NON-NLS-2$
            for (int i = 0; i < unknown.size(); i++)
            {
                if (i > 0)
                {
                    text.append(i + 1 == unknown.size() ? " and " : ", "); //$NON-NLS-1$ //$NON-NLS-2$
                }
                String name = unknown.get(i);
                text.append('\'').append(name).append('\'');
                String suggestion = suggestionFor(name);
                if (suggestion != null)
                {
                    text.append(" (did you mean '").append(suggestion).append("'?)"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            return text.toString();
        }
    }
}
