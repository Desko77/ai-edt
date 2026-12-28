/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;

/** Snapshot of one request: bounded result rows with separate counters and deduplication keys. */
final class MetadataSearchResults
{
    static final int MAX_ROWS = 100;
    static final String EDT_SCOPE = "EDT metadata: top-level objects and nested elements"; //$NON-NLS-1$
    static final String FALLBACK_SCOPE = "top-level metadata only (EDT search unavailable)"; //$NON-NLS-1$
    private static final int MAX_IDENTITIES = 100_000;
    private static final int GROUP_FROM = 4;
    private static final int SAMPLE_SIZE = 3;
    private static final int MAX_TEXT = 160;
    private static final Map<String, String> KIND_BY_FEATURE = childFeatures();
    private static final Set<String> DESCRIPTOR_FEATURES = Set.of("forms", "templates"); //$NON-NLS-1$ //$NON-NLS-2$
    private static final Comparator<Hit> ORDER = Comparator.comparing((Hit h) -> h.match().rank())
        .thenComparingInt(h -> h.item().level()).thenComparingInt(h -> h.item().name().length())
        .thenComparing(h -> h.item().fqn()).thenComparing(h -> h.item().name()).thenComparing(h -> h.item().kind(),
            Comparator.nullsFirst(Comparator.naturalOrder()));

    /** Values copied while the model transaction is active; never a model object or handle. */
    record Candidate(String fqn, String owner, String name, String kind, int level,
        List<String> synonyms, String comment, String valueType)
    {
    }

    private record RowData(String fqn, String name, String kind, int level, String valueType, String comment) { }
    private record Hit(RowData item, MetadataSearchQuery.Match match) { }
    private record Key(String fqn, String unresolvedName, String unresolvedKind) { }
    private record GroupKey(String kind, String name) { }

    private static final class GroupStats
    {
        final Set<String> owners = new HashSet<>();
        final TreeSet<String> samples = new TreeSet<>();
        int hits;

        void add(String owner, String fqn)
        {
            hits++;
            owners.add(owner);
            samples.add(fqn);
            if (samples.size() > SAMPLE_SIZE)
            {
                samples.pollLast();
            }
        }

        boolean folded()
        {
            return owners.size() >= GROUP_FROM;
        }
    }

    private final class Bucket
    {
        final Object key;
        final GroupStats stats;
        final TreeSet<Hit> rows = new TreeSet<>(ORDER);

        Bucket(Object key, GroupStats stats)
        {
            this.key = key;
            this.stats = stats;
        }

        void add(Hit hit)
        {
            rows.add(hit);
            int cap = folded() ? 1 : limit;
            while (rows.size() > cap)
            {
                rows.pollLast();
            }
        }

        boolean folded()
        {
            return stats != null && stats.folded();
        }
    }

    private final MetadataSearchQuery query;
    private final String ownerType;
    private final int limit;
    private final int identityLimit;
    private final Set<Key> seen = new HashSet<>();
    private final Map<GroupKey, GroupStats> groups = new HashMap<>();
    private final Map<Object, Bucket> retained = new HashMap<>();
    // Every bucket contributes at least one row even if it later folds. Once a bucket is
    // below `limit` better buckets, none of its current rows can make the final top `limit`.
    private final TreeSet<Bucket> best = new TreeSet<>(Comparator.comparing(b -> b.rows.first(), ORDER));
    private boolean capacity;
    private boolean closed;
    private int unreadable;
    private int ungrouped;
    private int displayedGroups;

    MetadataSearchResults(MetadataSearchQuery query, String ownerType, int limit)
    {
        this(query, ownerType, limit, MAX_IDENTITIES);
    }

    MetadataSearchResults(MetadataSearchQuery query, String ownerType, int limit, int identityLimit)
    {
        this.query = query;
        this.ownerType = ownerType;
        this.limit = Math.max(1, Math.min(MAX_ROWS, limit));
        this.identityLimit = identityLimit;
    }

    void accept(Candidate item)
    {
        if (item == null || !acceptsOwner(item.owner()))
        {
            return;
        }
        var match = query.match(item.name(), item.synonyms(), item.comment());
        if (match != null)
        {
            record(item, match);
        }
    }

    private boolean acceptsOwner(String owner)
    {
        return ownerType == null || owner.startsWith(ownerType + "."); //$NON-NLS-1$
    }

    private synchronized void record(Candidate item, MetadataSearchQuery.Match match)
    {
        if (closed || capacity)
        {
            return;
        }
        Key key = item.level() == 3 ? new Key(item.fqn(), item.name(), item.kind()) : new Key(item.fqn(), null, null);
        if (seen.contains(key))
        {
            return;
        }
        if (seen.size() == identityLimit)
        {
            capacity = true;
            return;
        }
        seen.add(key);
        GroupStats stats = null;
        Object bucketKey = key;
        if (item.level() == 1)
        {
            GroupKey group = new GroupKey(item.kind(), MetadataSearchQuery.fold(item.name()));
            stats = groups.computeIfAbsent(group, ignored -> new GroupStats());
            boolean wasFolded = stats.folded();
            stats.add(item.owner(), item.fqn());
            if (!wasFolded)
            {
                // Count rows before truncation, not individual hits hidden in a folded group.
                displayedGroups += stats.folded() ? 2 - stats.hits : 1;
            }
            bucketKey = group;
        }
        else
        {
            ungrouped++;
        }
        String comment = "comment".equals(match.field()) ? compact(item.comment()) : null; //$NON-NLS-1$
        RowData row = new RowData(item.fqn(), item.name(), item.kind(), item.level(), item.valueType(), comment);
        Hit hit = new Hit(row, new MetadataSearchQuery.Match(match.rank(), match.field(), compact(match.synonym())));
        Bucket bucket = retained.get(bucketKey);
        if (bucket == null)
        {
            if (best.size() == limit && ORDER.compare(hit, best.last().rows.first()) >= 0)
            {
                return;
            }
            bucket = new Bucket(bucketKey, stats);
            retained.put(bucketKey, bucket);
        }
        else
        {
            best.remove(bucket);
        }
        bucket.add(hit);
        best.add(bucket);
        if (best.size() > limit)
        {
            retained.remove(best.pollLast().key);
        }
    }

    synchronized void unreadable()
    {
        if (!closed)
        {
            unreadable++;
        }
    }

    synchronized boolean atCapacity()
    {
        return capacity;
    }

    synchronized int retainedRows()
    {
        return best.stream().mapToInt(b -> b.rows.size()).sum();
    }

    synchronized Map<String, Object> finish(String original, String fallbackReason, String stopReason)
    {
        closed = true;
        List<Hit> hits = best.stream().flatMap(b -> b.rows.stream()).sorted(ORDER).limit(limit).toList();
        List<Map<String, Object>> rows = hits.stream().map(this::render).toList();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("query", original); //$NON-NLS-1$
        answer.put("scope", fallbackReason == null ? EDT_SCOPE : FALLBACK_SCOPE); //$NON-NLS-1$
        if (ownerType != null)
        {
            answer.put("metadataType", ownerType); //$NON-NLS-1$
        }
        if (fallbackReason != null)
        {
            answer.put("fallbackReason", fallbackReason); //$NON-NLS-1$
        }
        answer.put("matchCount", seen.size()); //$NON-NLS-1$
        answer.put("truncated", ungrouped + displayedGroups > rows.size()); //$NON-NLS-1$
        answer.put("incomplete", fallbackReason != null || stopReason != null || capacity || unreadable > 0); //$NON-NLS-1$
        if (stopReason != null || capacity)
        {
            String reason = capacity ? "resultCapacity" : stopReason; //$NON-NLS-1$
            answer.put("stopReason", reason); //$NON-NLS-1$
            if (reason.endsWith("Cancelled")) //$NON-NLS-1$
            {
                answer.put("cancelled", "Search stopped before it could finish."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (unreadable > 0)
        {
            answer.put("unreadableMatches", unreadable); //$NON-NLS-1$
        }
        answer.put("results", rows); //$NON-NLS-1$
        return answer;
    }

    private Map<String, Object> render(Hit hit)
    {
        RowData item = hit.item();
        Map<String, Object> row = new LinkedHashMap<>();
        GroupStats group = item.level() == 1 ? groups.get(new GroupKey(item.kind(), MetadataSearchQuery.fold(item.name()))) : null;
        if (group != null && group.folded())
        {
            row.put("name", item.name()); //$NON-NLS-1$
            row.put("ownerCount", group.owners.size()); //$NON-NLS-1$
            row.put("sampleFqns", List.copyOf(group.samples)); //$NON-NLS-1$
        }
        else
        {
            row.put("fqn", item.fqn()); //$NON-NLS-1$
            if (item.level() == 3)
            {
                row.put("elementName", item.name()); //$NON-NLS-1$
                row.put("elementKind", item.kind()); //$NON-NLS-1$
            }
            if (item.valueType() != null)
            {
                row.put("valueType", item.valueType()); //$NON-NLS-1$
            }
        }
        if (hit.match().synonym() != null)
        {
            row.put("synonym", hit.match().synonym()); //$NON-NLS-1$
        }
        row.put("matchField", hit.match().field()); //$NON-NLS-1$
        row.put("match", hit.match().rank().name().toLowerCase(java.util.Locale.ROOT)); //$NON-NLS-1$
        if (item.comment() != null)
        {
            row.put("comment", item.comment()); //$NON-NLS-1$
        }
        return row;
    }

    /** Maps EMF containment names to the same address kinds that the resolver accepts. */
    private static Map<String, String> childFeatures()
    {
        Map<String, String> map = new HashMap<>();
        for (String kind : BmObjectHelper.childCollectionKinds())
        {
            String suffix = BmObjectHelper.childKindGetter(kind).substring(3);
            map.put(Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1), kind);
        }
        return Map.copyOf(map);
    }

    private static String compact(String text)
    {
        if (text == null || text.length() <= MAX_TEXT)
        {
            return text;
        }
        int end = MAX_TEXT - 3;
        if (Character.isHighSurrogate(text.charAt(end - 1)))
        {
            end--;
        }
        return text.substring(0, end) + "..."; //$NON-NLS-1$
    }

    static Candidate fromModel(EObject matched, EObject top)
    {
        // A synonym hit points to a LocalStringMapEntry, not the named element.
        EObject element = matched;
        if (element.eContainingFeature() == MdClassPackage.Literals.MD_OBJECT__SYNONYM)
        {
            element = element.eContainer();
        }
        if (!MdClassPackage.eINSTANCE.equals(element.eClass().getEPackage()) || name(element) == null)
        {
            return null;
        }
        Deque<EObject> tail = new ArrayDeque<>();
        EObject root = element;
        while (root != top && root.eContainer() != null)
        {
            tail.addFirst(root);
            root = root.eContainer();
        }
        if (!(root instanceof MdObject) || name(root) == null)
        {
            throw new IllegalStateException("No addressable metadata owner for the search match."); //$NON-NLS-1$
        }
        String type = root.eClass().getName();
        if (!"Configuration".equals(type) && !MetadataTypeCatalog.isMetadataTypeName(type)) //$NON-NLS-1$
        {
            return null;
        }
        String owner = type + "." + name(root); //$NON-NLS-1$
        StringBuilder fqn = new StringBuilder(owner);
        String kind = null;
        boolean unresolved = false;
        boolean descriptor = false;
        for (EObject child : tail)
        {
            EStructuralFeature feature = child.eContainingFeature();
            String featureName = feature == null ? "" : feature.getName(); //$NON-NLS-1$
            if ("standardAttributes".equals(featureName) || descriptor) //$NON-NLS-1$
            {
                return null;
            }
            // EDT METADATA may include a form or template declaration even without the area for
            // its contents. Keep the declaration only, and rank it below regular metadata.
            descriptor = DESCRIPTOR_FEATURES.contains(featureName);
            kind = KIND_BY_FEATURE.get(featureName);
            String childName = name(child);
            if (kind == null || childName == null)
            {
                unresolved = true;
            }
            if (!unresolved)
            {
                fqn.append('.').append(kind).append('.').append(childName);
            }
        }
        if (unresolved)
        {
            kind = element instanceof PredefinedItem ? "PredefinedItem" : element.eClass().getName(); //$NON-NLS-1$
        }
        int level = unresolved ? 3 : descriptor ? 2 : tail.isEmpty() ? 0 : 1;
        return candidate(element, fqn.toString(), owner, kind, level);
    }

    static Candidate topLevel(MdObject item)
    {
        String name = name(item);
        if (name == null)
        {
            return null;
        }
        String fqn = item.eClass().getName() + "." + name; //$NON-NLS-1$
        return candidate(item, fqn, fqn, null, 0);
    }

    private static Candidate candidate(EObject element, String fqn, String owner, String kind, int level)
    {
        List<String> synonyms = new ArrayList<>();
        String comment = null;
        if (element instanceof MdObject md)
        {
            // Iterate the EMap entries (not Map.get): BM uses entry objects for localized values.
            md.getSynonym().stream().filter(e -> e.getValue() != null && !e.getValue().isBlank())
                .sorted(Comparator.comparing(e -> !"ru".equalsIgnoreCase(e.getKey()))) //$NON-NLS-1$
                .map(Map.Entry::getValue).distinct().forEach(synonyms::add);
            comment = md.getComment();
        }
        else if (element instanceof PredefinedItem item && item.getDescription() != null && !item.getDescription().isBlank())
        {
            synonyms.add(item.getDescription());
        }
        String valueType = null;
        if (level != 0 && value(element, "type") instanceof TypeDescription type) //$NON-NLS-1$
        {
            List<String> types = type.getTypes().stream().limit(4).map(McoreUtil::getTypeName)
                .filter(name -> name != null && !name.isBlank()).toList();
            if (!types.isEmpty())
            {
                valueType = compact(String.join(", ", types) + (type.getTypes().size() > 4 ? ", ..." : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return new Candidate(fqn, owner, name(element), kind, level, synonyms, comment, valueType);
    }

    private static String name(EObject item)
    {
        return value(item, "name") instanceof String name && !name.isBlank() ? name : null; //$NON-NLS-1$
    }

    private static Object value(EObject element, String name)
    {
        EStructuralFeature feature = element.eClass().getEStructuralFeature(name);
        return feature == null ? null : element.eGet(feature, false);
    }
}
