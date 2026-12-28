/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.wire.MarkdownContainment;

/**
 * What one operation of a facade takes, answered by the facade's own help.
 * <p>
 * A facade's schema declares the union of every operation's parameters, and says in prose which
 * ones belong to which. Asking about one operation is the question a caller actually has, and until
 * now the only answer was to read the union. The parameters come from the tool the operation routes
 * to, because that tool is what receives them.
 * </p>
 * <p>
 * Only for a facade that hands the call down unchanged. Where a facade rewrites the arguments on the
 * way - {@code code_search} renames five operations' worth - the delegate's schema names what it
 * receives rather than what the caller sends, and rendering it would advertise parameters the facade
 * refuses. Such a facade answers from the operation-parameter map instead, which is derived with the
 * rewrite in view.
 * </p>
 */
public final class FacadeParameterHelp
{
    private FacadeParameterHelp()
    {
    }

    /**
     * The help answer for a topic that may name an operation.
     *
     * @param topic the topic asked for, already normalized; may be <code>null</code>.
     * @param described operation name to the tool it routes to.
     * @param dispatched every operation the facade accepts, described or not.
     * @param namedTopics the facade's own topics, for the refusal - for example "workflow".
     * @return the parameters of that operation, or a refusal naming what can be asked for
     */
    public static String answer(String topic, Map<String, Supplier<IMcpTool>> described,
        Set<String> dispatched, String namedTopics, String facadeClass, String facadeSchema)
    {
        return answer(topic, described, dispatched, namedTopics, facadeClass, facadeSchema,
            java.util.Collections.<String, String> emptyMap(), null);
    }

    /**
     * The same, with the facade's catalog so a refusal can name the closest topics.
     *
     * @param topic the topic asked for, already normalized; may be <code>null</code>.
     * @param described operation name to the tool it routes to.
     * @param dispatched every operation the facade accepts, described or not.
     * @param namedTopics the facade's own topics, for the refusal - for example "workflow".
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @param catalog the facade's answer to help without a topic, for the refusal's nearest
     *            names.
     * @return the parameters of that operation, or a refusal naming what can be asked for
     */
    public static String answer(String topic, Map<String, Supplier<IMcpTool>> described,
        Set<String> dispatched, String namedTopics, String facadeClass, String facadeSchema,
        String catalog)
    {
        return answer(topic, described, dispatched, namedTopics, facadeClass, facadeSchema,
            java.util.Collections.<String, String> emptyMap(), catalog);
    }

    /**
     * The same, with the rules the facade's own descriptions no longer carry.
     * <p>
     * They reach an operation the facade handles itself, rendered from the facade's schema, and an
     * operation that routes to a tool, rendered from that tool's schema. A rule is shown on a
     * parameter the rendered schema actually declares; a name only the facade's own schema has
     * stays with the operations the facade handles itself.
     * </p>
     *
     * @param topic the operation asked about.
     * @param described the operations this facade routes to a tool.
     * @param dispatched every operation it offers.
     * @param namedTopics the topics it offers besides operations.
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @param detail parameter name to the rules its description no longer carries.
     * @return markdown, or a line saying why there is none
     */
    public static String answer(String topic, Map<String, Supplier<IMcpTool>> described,
        Set<String> dispatched, String namedTopics, String facadeClass, String facadeSchema,
        Map<String, String> detail)
    {
        return answer(topic, described, dispatched, namedTopics, facadeClass, facadeSchema,
            detail, null);
    }

    /**
     * The same, with the facade's catalog so a refusal can name the closest topics with what they
     * do.
     *
     * @param topic the operation asked about.
     * @param described the operations this facade routes to a tool.
     * @param dispatched every operation it offers.
     * @param namedTopics the topics it offers besides operations.
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @param detail parameter name to the rules its description no longer carries.
     * @param catalog the facade's answer to help without a topic; <code>null</code> leaves the
     *            refusal without nearest names.
     * @return markdown, or a line saying why there is none
     */
    public static String answer(String topic, Map<String, Supplier<IMcpTool>> described,
        Set<String> dispatched, String namedTopics, String facadeClass, String facadeSchema,
        Map<String, String> detail, String catalog)
    {
        String toolName = wireName(facadeClass, catalog);
        String purpose = FacadeHelpSearch.describe(catalog).get(topic);
        Supplier<IMcpTool> known = topic == null ? null : described.get(topic);
        if (known != null)
        {
            IMcpTool routed = known.get();
            // Rendered under the name the caller used. An operation and the tool behind it usually
            // share a name, and where they do not the caller asked by the operation's. The detail
            // continues a description the schema keeps to one sentence.
            return ParameterHelp.renderOperation(topic, toolName, topic, routed.getName(),
                routed.getInputSchema(),
                detail == null ? java.util.Collections.emptyMap() : detail, purpose);
        }
        if (topic != null && dispatched != null && dispatched.contains(topic))
        {
            // An operation this facade handles itself rather than routing to a tool. Told apart
            // from a topic that names nothing, because a caller reading "unknown" about an
            // operation they just found in the catalog learns the wrong thing.
            return fromTheMap(topic, facadeClass, facadeSchema, detail, toolName, catalog, purpose);
        }
        // String.valueOf keeps an absent topic reading "null", as the builder wrote it before.
        StringBuilder refusal = new StringBuilder("# Unknown topic '") //$NON-NLS-1$
            .append(MarkdownContainment.data(String.valueOf(topic)))
            .append("'."); //$NON-NLS-1$
        if (catalog != null)
        {
            // The nearest names with what they do, before the whole list: a caller who mistyped
            // finds what they meant without scanning the catalog by eye.
            Set<String> candidates = new LinkedHashSet<>();
            for (String named : namedTopics.split(", ")) //$NON-NLS-1$
            {
                if (!named.isEmpty())
                {
                    candidates.add(named);
                }
            }
            if (dispatched != null)
            {
                candidates.addAll(dispatched);
            }
            refusal.append(FacadeHelpSearch.closestMatches(topic, candidates,
                FacadeHelpSearch.describe(catalog)));
        }
        return refusal
            .append("\n\nAvailable: ").append(namedTopics) //$NON-NLS-1$
            .append(", or the name of an operation for its parameters.\n").toString(); //$NON-NLS-1$
    }

    /**
     * What an operation the facade handles itself takes, named by the map and described by the
     * facade's own schema.
     *
     * @param operation the operation asked about.
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @return the parameters, or a line saying they are not recorded
     */
    public static String fromTheMap(String operation, String facadeClass, String facadeSchema)
    {
        return fromTheMap(operation, facadeClass, facadeSchema, java.util.Collections.emptyMap());
    }

    /**
     * The same, with the rules the facade's own descriptions no longer carry.
     *
     * @param operation the operation asked about.
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @param detail parameter name to the rules its description no longer carries.
     * @return the parameters, or a line saying they are not recorded
     */
    public static String fromTheMap(String operation, String facadeClass, String facadeSchema,
        Map<String, String> detail)
    {
        return fromTheMap(operation, facadeClass, facadeSchema, detail, facadeClass,
            "schema/operation-parameters.tsv#" + facadeClass + ":" + operation, null); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The same, with the tool's wire name and its catalog, so the contract names the facade the
     * caller addresses and says what the operation does.
     *
     * @param operation the operation asked about.
     * @param facadeClass the simple name of the facade class, as the map keys it.
     * @param facadeSchema the schema the facade declares.
     * @param detail parameter name to the rules its description no longer carries.
     * @param tool the wire name of the facade
     * @param catalog the facade's catalog, or <code>null</code>
     * @param purpose what the operation does, or <code>null</code>
     * @return the contract as text, or a line saying they are not recorded
     */
    public static String fromTheMap(String operation, String facadeClass, String facadeSchema,
        Map<String, String> detail, String tool, String catalog, String purpose)
    {
        List<String> established = OperationParameters.establishedFor(facadeClass, operation);
        List<String> all = OperationParameters.of(facadeClass, operation);
        if (all.isEmpty())
        {
            // Said, because an empty answer and an unrecorded one read alike and mean opposite
            // things: one says the operation takes nothing, the other that nobody wrote down what
            // it takes.
            return "## " + operation + " - parameters\n\nThe parameters of this operation are " //$NON-NLS-1$ //$NON-NLS-2$
                + "not recorded. The schema this facade declares is what a call is validated " //$NON-NLS-1$
                + "against.\n"; //$NON-NLS-1$
        }
        Set<String> own = new LinkedHashSet<>();
        for (String entry : established)
        {
            own.add(OperationParameters.nameOf(entry));
        }
        Set<String> shared = new LinkedHashSet<>(all);
        shared.removeAll(own);
        String argumentSource = catalog == null
            ? "schema/operation-parameters.tsv#" + facadeClass + ":" + operation //$NON-NLS-1$ //$NON-NLS-2$
            : "schema/operation-parameters.tsv#" + facadeClass + ":" + operation; //$NON-NLS-1$ //$NON-NLS-2$
        return ParameterHelp.renderNamed(tool, operation, facadeSchema, own, shared, detail,
            argumentSource, purpose);
    }

    /**
     * The wire name of the facade a catalog is headed with, or the class name when there is no
     * catalog to read it from.
     *
     * @param facadeClass the simple class name
     * @param catalog the catalog text; may be <code>null</code>
     * @return the wire name, never <code>null</code>
     */
    private static String wireName(String facadeClass, String catalog)
    {
        if (catalog != null)
        {
            String trimmed = catalog.stripLeading();
            if (trimmed.startsWith("# ")) //$NON-NLS-1$
            {
                int start = 2;
                int end = start;
                while (end < trimmed.length() && trimmed.charAt(end) != ' '
                    && trimmed.charAt(end) != '\n' && trimmed.charAt(end) != '\r')
                {
                    end++;
                }
                String candidate = trimmed.substring(start, end);
                if (candidate.matches("[a-z0-9_]+")) //$NON-NLS-1$
                {
                    return candidate;
                }
            }
        }
        return facadeClass;
    }
}
