/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DefinedType;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;

/**
 * Reads which event subscriptions name a metadata object in their source.
 * <p>
 * A match is reported only when the saved source names the asked type directly. A source that this
 * reader cannot settle is not dropped and is not counted as a miss.
 * </p>
 */
public final class SubscriptionSourceMatch
{
    private SubscriptionSourceMatch()
    {
        // utility
    }

    /**
     * One subscription whose source names the asked type.
     */
    public static final class Match
    {
        /** The subscription, as {@code EventSubscription.<name>}. */
        public final String subscription;

        /** The handler string the subscription declares, unchanged. */
        public final String handler;

        /** Why the source matched: {@code direct} for a type named in the source itself. */
        public final String reason;

        /** The type names in the source that matched, in source order. */
        public final List<String> matchedTypes;

        private Match(String subscription, String handler, String reason, List<String> matchedTypes)
        {
            this.subscription = subscription;
            this.handler = handler;
            this.reason = reason;
            this.matchedTypes = matchedTypes;
        }
    }

    /**
     * The subscriptions that matched and the sources this reader could not settle.
     */
    public static final class Result
    {
        /** True when every source was settled. A limit that stops early makes this false. */
        public final boolean complete;

        /** Matching subscriptions, in configuration order, without duplicates. */
        public final List<Match> matches;

        /** Sources that were not settled. Empty when {@link #complete} is true. */
        public final List<String> unresolved;

        /**
         * Why a source was not settled, keyed by the same name as {@link #unresolved}. A missing key
         * means the source was empty or held a type set whose membership was not proven.
         */
        public final Map<String, String> unresolvedReasons;

        /** True when the match limit stopped the read before every subscription was returned. */
        public final boolean truncated;

        private Result(boolean complete, List<Match> matches, List<String> unresolved,
            Map<String, String> unresolvedReasons, boolean truncated)
        {
            this.complete = complete;
            this.matches = matches;
            this.unresolved = unresolved;
            this.unresolvedReasons = unresolvedReasons;
            this.truncated = truncated;
        }
    }

    /**
     * Matches subscriptions whose saved event token equals {@code event} and whose source names
     * {@code metadataKind + "Object." + objectName} directly.
     *
     * @param configuration the configuration to read; {@code null} is an empty complete result
     * @param metadataKind the canonical metadata kind, such as {@code Catalog}
     * @param objectName the object name
     * @param event the platform event token, compared exactly
     * @param limit the maximum number of matches to return; a non-positive value returns none and
     *            is incomplete when any subscription remains
     * @return the matches and the unsettled sources
     */
    public static Result match(Configuration configuration, String metadataKind, String objectName,
        String event, int limit)
    {
        List<Match> matches = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        Map<String, String> reasons = new LinkedHashMap<>();
        if (configuration == null)
        {
            return new Result(true, List.of(), List.of(), Map.of(), false);
        }
        String wanted = metadataKind + "Object." + objectName; //$NON-NLS-1$
        String common = metadataKind + "Object"; //$NON-NLS-1$
        boolean stopped = false;
        for (EventSubscription subscription : configuration.getEventSubscriptions())
        {
            if (subscription == null || !event.equals(subscription.getEvent()))
            {
                continue;
            }
            Reading reading = read(subscription.getSource(), configuration, wanted, common,
                Collections.newSetFromMap(new IdentityHashMap<>()));
            if (!reading.settled)
            {
                unresolved.add(nameOf(subscription));
                if (reading.reason != null)
                {
                    reasons.put(nameOf(subscription), reading.reason);
                }
            }
            if (reading.matchedTypes.isEmpty())
            {
                continue;
            }
            if (matches.size() >= limit)
            {
                stopped = true;
                continue;
            }
            matches.add(new Match(nameOf(subscription), subscription.getHandler(), reading.reason,
                List.copyOf(reading.matchedTypes)));
        }
        return new Result(unresolved.isEmpty() && !stopped, Collections.unmodifiableList(matches),
            List.copyOf(unresolved), Collections.unmodifiableMap(reasons), stopped);
    }

    private static Reading read(TypeDescription source, Configuration configuration, String wanted,
        String common, Set<DefinedType> seen)
    {
        if (source == null || source.getTypes().isEmpty())
        {
            return Reading.unsettled(null);
        }
        List<String> matched = new ArrayList<>();
        String reason = null;
        boolean settled = true;
        String unsettledReason = null;
        for (TypeItem item : source.getTypes())
        {
            Reading one = readItem(item, configuration, wanted, common, seen);
            if (!one.settled)
            {
                settled = false;
                unsettledReason = one.reason;
            }
            if (!one.matchedTypes.isEmpty())
            {
                matched.addAll(one.matchedTypes);
                reason = one.reason;
            }
        }
        if (!matched.isEmpty())
        {
            return new Reading(true, reason, matched);
        }
        return settled ? new Reading(true, null, List.of()) : Reading.unsettled(unsettledReason);
    }

    private static Reading readItem(TypeItem item, Configuration configuration, String wanted,
        String common, Set<DefinedType> seen)
    {
        if (item instanceof Type)
        {
            String typeName = ((Type)item).getName();
            if (wanted.equals(typeName))
            {
                return new Reading(true, "direct", List.of(typeName)); //$NON-NLS-1$
            }
            if (typeName != null && typeName.startsWith("DefinedType.")) //$NON-NLS-1$
            {
                return readDefinedType(typeName.substring("DefinedType.".length()), configuration, //$NON-NLS-1$
                    wanted, common, seen);
            }
            return new Reading(true, null, List.of());
        }
        if (item instanceof TypeSet)
        {
            TypeSet set = (TypeSet)item;
            if (set.getTypes().isEmpty() && set.getBaseTypes().isEmpty())
            {
                return Reading.unsettled(null);
            }
            List<String> matched = new ArrayList<>();
            for (Type type : set.getTypes())
            {
                if (wanted.equals(type.getName()))
                {
                    matched.add(type.getName());
                }
            }
            for (Type type : set.getBaseTypes())
            {
                if (wanted.equals(type.getName()) && !matched.contains(type.getName()))
                {
                    matched.add(type.getName());
                }
            }
            if (!matched.isEmpty() && common.equals(set.getName()))
            {
                return new Reading(true, "commonType", matched); //$NON-NLS-1$
            }
            return matched.isEmpty() ? new Reading(true, null, List.of())
                : new Reading(true, "typeSet", matched); //$NON-NLS-1$
        }
        return Reading.unsettled(null);
    }

    private static Reading readDefinedType(String name, Configuration configuration, String wanted,
        String common, Set<DefinedType> seen)
    {
        DefinedType defined = null;
        for (DefinedType candidate : configuration.getDefinedTypes())
        {
            if (name.equals(candidate.getName()))
            {
                defined = candidate;
                break;
            }
        }
        if (defined == null)
        {
            return Reading.unsettled("missingDefinedType"); //$NON-NLS-1$
        }
        if (!seen.add(defined))
        {
            return Reading.unsettled("cycle"); //$NON-NLS-1$
        }
        Reading reading = read(defined.getType(), configuration, wanted, common, seen);
        seen.remove(defined);
        return reading.matchedTypes.isEmpty() ? reading
            : new Reading(reading.settled, "definedType", reading.matchedTypes); //$NON-NLS-1$
    }

    private static final class Reading
    {
        private final boolean settled;

        private final String reason;

        private final List<String> matchedTypes;

        private Reading(boolean settled, String reason, List<String> matchedTypes)
        {
            this.settled = settled;
            this.reason = reason;
            this.matchedTypes = matchedTypes;
        }

        private static Reading unsettled(String reason)
        {
            return new Reading(false, reason, List.of());
        }
    }

    private static String nameOf(EventSubscription subscription)
    {
        return "EventSubscription." + subscription.getName(); //$NON-NLS-1$
    }
}
