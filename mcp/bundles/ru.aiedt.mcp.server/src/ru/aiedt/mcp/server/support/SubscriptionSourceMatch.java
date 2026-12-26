/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;

import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DefinedType;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;

/** Resolves event subscription source types against one configuration while its BM read is open. */
public final class SubscriptionSourceMatch
{
    // These are the value kinds produced by the top-level metadata types, not every possible
    // concatenation of a metadata kind and a suffix. For example, a register is not an Object.
    private static final Set<String> OBJECTS = Set.of("Catalog", "Document", "ExchangePlan", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "ChartOfCharacteristicTypes", "ChartOfAccounts", "ChartOfCalculationTypes", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "BusinessProcess", "Task", "Report", "DataProcessor"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final Set<String> RECORD_SETS = Set.of("InformationRegister", "AccumulationRegister", //$NON-NLS-1$ //$NON-NLS-2$
        "AccountingRegister", "CalculationRegister", "Sequence"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final Set<String> OTHER_MANAGERS = Set.of("Constant", "DocumentJournal", "Enum", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "FilterCriterion", "SettingsStorage", "ExternalDataSource", "IntegrationService"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final List<String> SUFFIXES = List.of("ValueManager", "RecordManager", "RecordSet", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "Manager", "Object"); //$NON-NLS-1$ //$NON-NLS-2$
    private static final String DEFINED = "DefinedType."; //$NON-NLS-1$
    // Detect cycles separately. Limit pathological acyclic graphs before they can exhaust the stack.
    private static final int MAX_DEFINED_DEPTH = 64;

    private SubscriptionSourceMatch()
    {
    }

    public record Reason(String kind, String sourceType, List<String> definedTypes) { }

    public record Match(String subscription, String event, String handler, List<Reason> reasons,
        List<String> issues, List<String> unsupportedSourceTypes, boolean handlerUnreadable, boolean missingEvent) { }

    public record Unresolved(String subscription, String event, List<String> issues,
        List<String> unsupportedSourceTypes, boolean missingEvent) { }

    public record Result(List<Match> matches, List<Unresolved> unresolved, int matchCount,
        int unresolvedCount, int partialMatchCount, String stopped, List<String> undeclaredEventSuggestions)
    {
        public boolean countsComplete()
        {
            return stopped == null;
        }

        public boolean truncated()
        {
            return matches.size() < matchCount || unresolved.size() < unresolvedCount;
        }
    }

    /**
     * Walks all subscriptions in model order. The limit caps each output list, not the counts.
     * The stop check returns null to continue or a reason to stop; a stopped row is not counted.
     * Only strings and counts leave the transaction.
     */
    public static Result match(Configuration config, String kind, String name, String event, int limit,
        Supplier<String> stop)
    {
        Resolver resolver = new Resolver(config, kind, name, stop);
        String eventFilter = event == null || event.isBlank() ? null : eventKey(event);
        Map<String, String> declaredEvents = new LinkedHashMap<>();
        boolean eventDeclared = false;
        List<Match> matches = new ArrayList<>();
        List<Unresolved> unresolved = new ArrayList<>();
        int matchCount = 0;
        int unresolvedCount = 0;
        int partialMatchCount = 0;
        String stopped = null;
        try
        {
            resolver.check();
            // Check before loading each subscription (the BM list can resolve elements lazily).
            var subscriptions = config.getEventSubscriptions();
            for (int i = 0; i < subscriptions.size(); i++)
            {
                resolver.check();
                String subscription = "EventSubscription[#" + (i + 1) + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                String savedEvent = null;
                boolean missingEvent = false;
                String handler = null;
                Source source = new Source();
                try
                {
                    EventSubscription row = subscriptions.get(i);
                    if (row.getName() != null && !row.getName().isBlank())
                    {
                        subscription = "EventSubscription." + row.getName(); //$NON-NLS-1$
                    }
                    savedEvent = row.getEvent();
                    missingEvent = savedEvent == null || savedEvent.isBlank();
                    if (!missingEvent && eventFilter != null)
                    {
                        String key = eventKey(savedEvent);
                        if (!eventFilter.equals(key))
                        {
                            if (!eventDeclared)
                            {
                                declaredEvents.putIfAbsent(key, savedEvent.strip());
                            }
                            continue;
                        }
                        eventDeclared = true;
                    }
                    resolver.read(row.getSource(), 0, source);
                    if (!source.reasons.isEmpty() && matchCount < limit && (eventFilter == null || !missingEvent))
                    {
                        try
                        {
                            handler = row.getHandler();
                        }
                        catch (OperationCanceledException cancel)
                        {
                            throw cancel;
                        }
                        catch (RuntimeException unreadable)
                        {
                            // Applicability has already been proved. A failed handler read cannot undo it.
                            source.handlerUnreadable = true;
                        }
                    }
                }
                catch (Stopped | OperationCanceledException stopNow)
                {
                    throw stopNow;
                }
                catch (RuntimeException unreadable)
                {
                    source.issues.add("unreadableSource"); //$NON-NLS-1$
                }
                if (!source.reasons.isEmpty() && (eventFilter == null || savedEvent != null && !savedEvent.isBlank()))
                {
                    if (matchCount++ < limit)
                    {
                        matches.add(new Match(subscription, savedEvent, handler, List.copyOf(source.reasons),
                            List.copyOf(source.issues), List.copyOf(source.unsupportedSourceTypes),
                            source.handlerUnreadable, missingEvent));
                    }
                    if (!source.issues.isEmpty())
                    {
                        partialMatchCount++;
                    }
                }
                else if (!source.issues.isEmpty() || missingEvent && !source.reasons.isEmpty())
                {
                    if (unresolvedCount++ < limit)
                    {
                        unresolved.add(new Unresolved(subscription, savedEvent, List.copyOf(source.issues),
                            List.copyOf(source.unsupportedSourceTypes), missingEvent));
                    }
                }
            }
        }
        catch (Stopped stopNow)
        {
            stopped = stopNow.reason;
        }
        catch (OperationCanceledException cancel)
        {
            stopped = "cancelled"; //$NON-NLS-1$
        }
        List<String> suggestions = eventFilter == null || eventDeclared || stopped != null ? null
            : closestEvents(eventFilter, declaredEvents);
        return new Result(List.copyOf(matches), List.copyOf(unresolved), matchCount,
            unresolvedCount, partialMatchCount, stopped, suggestions);
    }

    private static List<String> closestEvents(String requested, Map<String, String> declared)
    {
        // Bound the cost of edit distance even on malformed inputs and keep the original spelling.
        if (requested.length() > 128 || declared.size() > 1000)
        {
            return declared.values().stream().limit(10).toList();
        }
        record Candidate(String name, int distance) { }
        return declared.entrySet().stream()
            .map(entry -> new Candidate(entry.getValue(), entry.getKey().length() > 128 ? Integer.MAX_VALUE
                : TextSuggest.levenshtein(requested, entry.getKey())))
            .sorted(Comparator.comparingInt(Candidate::distance))
            .limit(10).map(Candidate::name).toList();
    }

    private static final class Source
    {
        private final Set<Reason> reasons = new LinkedHashSet<>();
        private final Set<String> issues = new LinkedHashSet<>();
        private final Set<String> unsupportedSourceTypes = new LinkedHashSet<>();
        private boolean handlerUnreadable;
        private int definedDepth;

        private void unsupported(String address)
        {
            issues.add("unsupportedSourceType"); //$NON-NLS-1$
            unsupportedSourceTypes.add(address);
        }

        private void merge(Definition definition)
        {
            reasons.addAll(definition.reasons());
            issues.addAll(definition.issues());
            unsupportedSourceTypes.addAll(definition.unsupportedSourceTypes());
            definedDepth = Math.max(definedDepth, definition.depth());
        }
    }

    /** Outcome local to the definition, excluding the path of any caller. */
    private record Definition(List<Reason> reasons, List<String> issues, List<String> unsupportedSourceTypes,
        int depth) { }

    private static final class Resolver
    {
        private final Configuration config;
        private final String kind;
        private final String name;
        private final Supplier<String> stop;
        private final Map<String, DefinedType> definitions = new HashMap<>();
        // This resolver is local to one call and one target (kind, name).
        private final Map<String, Definition> definitionResults = new HashMap<>();
        private final Set<String> activeDefinitions = new HashSet<>();
        private final Map<String, Boolean> knownOwners = new HashMap<>();

        private Resolver(Configuration config, String kind, String name, Supplier<String> stop)
        {
            this.config = config;
            this.kind = kind;
            this.name = name;
            this.stop = stop;
        }

        private void check()
        {
            String reason = stop.get();
            if (reason != null)
            {
                throw new Stopped(reason);
            }
        }

        private void read(TypeDescription description, int depth, Source result)
        {
            if (description == null || description.eIsProxy() || description.getTypes().isEmpty())
            {
                result.issues.add(depth == 0 ? "emptySource" : "emptyDefinedType"); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            var types = description.getTypes();
            for (int i = 0; i < types.size(); i++)
            {
                check();
                try
                {
                    readItem(types.get(i), depth, result);
                }
                catch (Stopped | OperationCanceledException stopNow)
                {
                    throw stopNow;
                }
                catch (RuntimeException unreadable)
                {
                    result.issues.add("unreadableSourceType"); //$NON-NLS-1$
                }
            }
        }

        private void readItem(TypeItem item, int depth, Source result)
        {
            if (!(item instanceof Type || item instanceof TypeSet))
            {
                result.issues.add("unreadableSourceType"); //$NON-NLS-1$
                return;
            }
            String address = McoreUtil.getTypeName(item);
            if (address == null || address.isBlank())
            {
                result.issues.add("unreadableSourceType"); //$NON-NLS-1$
                return;
            }
            // EDT uses this bare name for record sets of nested recalculations, not top-level objects.
            if ("RecalculationRecordSet".equals(address)) //$NON-NLS-1$
            {
                return;
            }
            int dot = address.indexOf('.');
            if (dot > 0 && address.regionMatches(true, 0, DEFINED, 0, DEFINED.length()))
            {
                readDefined(address.substring(dot + 1), depth, result);
                return;
            }
            String category = dot < 0 ? address : address.substring(0, dot);
            String ownerKind = sourceOwner(category);
            if (ownerKind == null)
            {
                // A reference can be a valid member of a DefinedType, but cannot act as an
                // event source. Do not equate it with the object merely because the owner agrees.
                if (depth != 0 && nonSourceMember(category))
                {
                    return;
                }
                result.unsupported(address);
                return;
            }
            if (dot < 0)
            {
                // The category name denotes the whole value kind in either representation.
                // A TypeSet need not store members, and no project index is needed to match it.
                if (kind.equals(ownerKind))
                {
                    result.reasons.add(new Reason(depth == 0 ? "commonType" : "definedType", //$NON-NLS-1$ //$NON-NLS-2$
                        address, List.of()));
                }
                return;
            }
            if (!(item instanceof Type) || dot == address.length() - 1
                || address.indexOf('.', dot + 1) >= 0)
            {
                result.unsupported(address);
                return;
            }
            String ownerName = address.substring(dot + 1);
            if (kind.equals(ownerKind) && name.equalsIgnoreCase(ownerName))
            {
                result.reasons.add(new Reason(depth == 0 ? "direct" : "definedType", //$NON-NLS-1$ //$NON-NLS-2$
                    address, List.of()));
            }
            else if (!knownOwners.computeIfAbsent(fold(ownerKind + "." + ownerName), //$NON-NLS-1$
                key -> MetadataTypeCatalog.findObject(config, ownerKind, ownerName) != null))
            {
                result.issues.add("missingSourceObject"); //$NON-NLS-1$
            }
        }

        private void readDefined(String alias, int depth, Source result)
        {
            String key = fold(alias);
            if (activeDefinitions.contains(key))
            {
                result.issues.add("definedTypeCycle"); //$NON-NLS-1$
                return;
            }
            if (depth >= MAX_DEFINED_DEPTH)
            {
                result.issues.add("definedTypeDepthLimit"); //$NON-NLS-1$
                return;
            }
            Definition cached = definitionResults.get(key);
            if (cached != null && depth + cached.depth() <= MAX_DEFINED_DEPTH)
            {
                result.merge(cached);
                return;
            }
            if (!definitions.containsKey(key))
            {
                definitions.put(key, (DefinedType)MetadataTypeCatalog.findObject(config, "DefinedType", alias)); //$NON-NLS-1$
            }
            DefinedType type = definitions.get(key);
            if (type == null)
            {
                result.merge(new Definition(List.of(), List.of("missingDefinedType"), List.of(), 1)); //$NON-NLS-1$
                return;
            }
            Source local = new Source();
            activeDefinitions.add(key);
            try
            {
                read(type.getType(), depth + 1, local);
            }
            finally
            {
                activeDefinitions.remove(key);
            }
            String element = DEFINED + type.getName();
            List<Reason> relative = new ArrayList<>();
            for (Reason reason : local.reasons)
            {
                List<String> path = new ArrayList<>(reason.definedTypes().size() + 1);
                path.add(element);
                path.addAll(reason.definedTypes());
                relative.add(new Reason(reason.kind(), reason.sourceType(), List.copyOf(path)));
            }
            var resolved = new Definition(List.copyOf(relative), List.copyOf(local.issues),
                List.copyOf(local.unsupportedSourceTypes), local.definedDepth + 1);
            // A complete acyclic subgraph cannot lead back to an active ancestor: that ancestor
            // already leads here. Cut branches are caller-dependent; failures to read may hide a
            // link, so neither kind of outcome is reused. Depth includes nonmatching paths too.
            if (!local.issues.contains("definedTypeCycle") && !local.issues.contains("definedTypeDepthLimit") //$NON-NLS-1$ //$NON-NLS-2$
                && !local.issues.contains("unreadableSourceType")) //$NON-NLS-1$
            {
                definitionResults.put(key, resolved);
            }
            result.merge(resolved);
        }
    }

    private static String sourceOwner(String category)
    {
        for (String suffix : SUFFIXES)
        {
            if (category.length() <= suffix.length() || !fold(category).endsWith(fold(suffix)))
            {
                continue;
            }
            String owner = MetadataTypeCatalog.toEnglishSingular(category.substring(0, category.length() - suffix.length()));
            if (owner == null)
            {
                return null;
            }
            boolean valid = switch (suffix)
            {
                case "Object" -> OBJECTS.contains(owner); //$NON-NLS-1$
                case "RecordSet" -> RECORD_SETS.contains(owner); //$NON-NLS-1$
                case "ValueManager" -> "Constant".equals(owner); //$NON-NLS-1$ //$NON-NLS-2$
                case "RecordManager" -> "InformationRegister".equals(owner); //$NON-NLS-1$ //$NON-NLS-2$
                case "Manager" -> OBJECTS.contains(owner) || RECORD_SETS.contains(owner) //$NON-NLS-1$
                    || OTHER_MANAGERS.contains(owner);
                default -> false;
            };
            return valid ? owner : null;
        }
        return null;
    }

    private static boolean nonSourceMember(String category)
    {
        String lower = fold(category);
        if (Set.of("string", "number", "boolean", "date", "valuestorage", "uuid", "binarydata", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "anyref", "undefined", "null").contains(lower)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return true;
        }
        for (String suffix : List.of("ref", "selection", "list")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            if (lower.endsWith(suffix) && MetadataTypeCatalog.toEnglishSingular(
                category.substring(0, category.length() - suffix.length())) != null)
            {
                return true;
            }
        }
        return false;
    }

    /** Case-independent token, sharing the object-event aliases the stub generator accepts. */
    public static String eventKey(String event)
    {
        return fold(EventStubGenerator.canonicalEventName(event));
    }

    private static String fold(String name)
    {
        return name.toLowerCase(Locale.ROOT);
    }

    private static final class Stopped extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
        private final String reason;

        private Stopped(String reason)
        {
            this.reason = reason;
        }
    }
}
