/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static ru.aiedt.mcp.server.support.ASubscriptionMatchesItsSourceDirectlyTest.*;

import java.util.List;
import java.util.function.Supplier;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

public class ASubscriptionDoesNotHideAnUnsettledSourceTest
{
    @Test
    public void aCommonTypeDoesNotRequireMaterializedMembersAndKeepsItsKind()
    {
        var config = fixture();
        add(config, "AnyCatalog", "BeforeWrite", set("CatalogObject"));
        add(config, "AnyCatalogAsType", "BeforeWrite", type("CatalogObject"));
        add(config, "AnyDocument", "BeforeWrite", type("DocumentObject"));

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(2, result.matchCount());
        assertEquals(0, result.unresolvedCount());
        for (var match : result.matches())
        {
            assertEquals(List.of(new SubscriptionSourceMatch.Reason("commonType", "CatalogObject", List.of())),
                match.reasons());
        }
    }

    @Test
    public void emptyMissingUnknownAndCyclicSourcesAreNotMisses()
    {
        var config = fixture();
        add(config, "Empty", "BeforeWrite");
        add(config, "MissingDefinition", "BeforeWrite", set("DefinedType.Missing"));
        add(config, "UnknownCategory", "BeforeWrite", set("FutureRegisterObject"));
        define(config, "Left", set("DefinedType.Right"));
        define(config, "Right", set("DefinedType.Left"));
        add(config, "Cycle", "BeforeWrite", set("DefinedType.Left"));
        var proxy = type(null);
        ((InternalEObject)proxy).eSetProxyURI(URI.createURI("unknown:/missing"));
        add(config, "Proxy", "BeforeWrite", proxy);

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", "BeforeWrite", 20, () -> null);
        assertEquals(0, result.matchCount());
        assertEquals(5, result.unresolvedCount());
        assertTrue(result.countsComplete());
        assertEquals(List.of("emptySource", "missingDefinedType", "unsupportedSourceType", "definedTypeCycle",
            "unreadableSourceType"), result.unresolved().stream().map(row -> row.issues().get(0)).toList());
    }

    @Test
    public void aRecalculationRecordSetIsNotAnUnsettledSourceForObjects()
    {
        var config = fixture();
        add(config, "RecalculationOnly", "BeforeWrite", set("RecalculationRecordSet"));
        add(config, "ObjectAndRecalculation", "BeforeWrite", type("CatalogObject.Goods"),
            type("DocumentObject.Goods"), type("RecalculationRecordSet"));
        add(config, "Future", "BeforeWrite", set("FutureRecordSet"));

        for (String kind : List.of("Catalog", "Document"))
        {
            var result = SubscriptionSourceMatch.match(config, kind, "Goods", "BeforeWrite", 20, () -> null);
            assertTrue(kind, result.countsComplete());
            assertEquals(kind, 1, result.matchCount());
            assertEquals(kind, 1, result.unresolvedCount());
            assertEquals(kind, 0, result.partialMatchCount());

            var matched = result.matches().get(0);
            assertEquals("EventSubscription.ObjectAndRecalculation", matched.subscription());
            assertTrue(matched.issues().isEmpty());
            assertTrue(matched.unsupportedSourceTypes().isEmpty());

            var unresolved = result.unresolved().get(0);
            assertEquals("EventSubscription.Future", unresolved.subscription());
            assertEquals(List.of("unsupportedSourceType"), unresolved.issues());
            assertEquals(List.of("FutureRecordSet"), unresolved.unsupportedSourceTypes());
        }
    }

    @Test
    public void aProvenMatchWithAnUnreadBranchIsNotDuplicatedInUnresolved()
    {
        var config = fixture();
        add(config, "Partial", "BeforeWrite", type("CatalogObject.Goods"), set("DefinedType.Missing"));

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(1, result.matchCount());
        assertEquals(List.of("missingDefinedType"), result.matches().get(0).issues());
        assertEquals(0, result.unresolvedCount());
        assertEquals(1, result.partialMatchCount());
    }

    @Test
    public void aLimitCutsBothListsButNotTheirCounts()
    {
        var config = fixture();
        add(config, "First", "BeforeWrite", type("CatalogObject.Goods"));
        add(config, "Second", "BeforeWrite", type("CatalogManager.Goods"));
        add(config, "UnreadOne", "BeforeWrite");
        add(config, "UnreadTwo", "BeforeWrite");

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 1, () -> null);
        assertEquals(2, result.matchCount());
        assertEquals(2, result.unresolvedCount());
        assertEquals(List.of("EventSubscription.First"),
            result.matches().stream().map(SubscriptionSourceMatch.Match::subscription).toList());
        assertEquals(List.of("EventSubscription.UnreadOne"),
            result.unresolved().stream().map(SubscriptionSourceMatch.Unresolved::subscription).toList());
        assertTrue(result.truncated());
        assertTrue(result.countsComplete());
    }

    @Test
    public void aSharedDefinitionIsReadOnceAndItsPathIsRebasedForEachCaller()
    {
        var config = fixture();
        define(config, "Shared", type("CatalogObject.Goods"), set("DefinedType.Missing"));
        define(config, "Outer", set("DefinedType.Shared"));
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var definitions = new org.eclipse.emf.common.util.BasicEList<>(config.getDefinedTypes());
        var shared = definitions.get(0);
        definitions.set(0, observing(com._1c.g5.v8.dt.metadata.mdclass.DefinedType.class, (method, args) -> {
            if ("getType".equals(method.getName()))
            {
                reads.incrementAndGet();
            }
            return method.invoke(shared, args);
        }));
        var reading = observing(com._1c.g5.v8.dt.metadata.mdclass.Configuration.class, (method, args) -> {
            if ("eGet".equals(method.getName()) && args[0] == com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage
                .Literals.CONFIGURATION__DEFINED_TYPES)
            {
                return definitions;
            }
            return method.invoke(config, args);
        });
        for (int i = 0; i < 20; i++)
        {
            add(config, "Via" + i, "BeforeWrite", set(i % 2 == 0 ? "DefinedType.Outer" : "DefinedType.Shared"));
        }
        var result = SubscriptionSourceMatch.match(reading, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(1, reads.get());
        assertEquals(20, result.matchCount());
        assertEquals(20, result.partialMatchCount());
        for (int i = 0; i < 20; i++)
        {
            var match = result.matches().get(i);
            List<String> expected = i % 2 == 0 ? List.of("DefinedType.Outer", "DefinedType.Shared")
                : List.of("DefinedType.Shared");
            assertEquals(List.of(new SubscriptionSourceMatch.Reason("definedType", "CatalogObject.Goods", expected)),
                match.reasons());
            assertEquals(List.of("missingDefinedType"), match.issues());
        }
    }

    @Test
    public void aDepthCutNeitherReusesANonFittingResultNorPoisonsLaterCalls()
    {
        var config = fixture();
        define(config, "Leaf", type("CatalogObject.Goods"));
        define(config, "Shared", set("DefinedType.Leaf"));
        for (int i = 62; i >= 0; i--)
        {
            define(config, "Hop" + i, set(i == 62 ? "DefinedType.Shared" : "DefinedType.Hop" + (i + 1)));
        }
        add(config, "CutBeforeCache", "BeforeWrite", set("DefinedType.Hop0"));
        add(config, "Fits", "BeforeWrite", set("DefinedType.Shared"));
        add(config, "CutAfterCache", "BeforeWrite", set("DefinedType.Hop0"));
        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(1, result.matchCount());
        assertEquals("EventSubscription.Fits", result.matches().get(0).subscription());
        assertEquals(2, result.unresolvedCount());
        for (var row : result.unresolved())
        {
            assertEquals(List.of("definedTypeDepthLimit"), row.issues());
        }
    }

    @FunctionalInterface
    private interface ModelRead
    {
        Object read(java.lang.reflect.Method method, Object[] args) throws ReflectiveOperationException;
    }

    private static <T> T observing(Class<T> type, ModelRead read)
    {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
            (proxy, method, args) -> {
                try
                {
                    return read.read(method, args);
                }
                catch (java.lang.reflect.InvocationTargetException failure)
                {
                    throw failure.getCause();
                }
            }));
    }

    @Test
    public void cancellationOrDeadlineInsideATypeDoesNotCountAnUnfinishedRow()
    {
        var config = fixture();
        add(config, "BeforeStop", "BeforeWrite", type("CatalogObject.Goods"));
        define(config, "Nested", type("CatalogObject.Goods"));
        add(config, "Stopped", "BeforeWrite", set("DefinedType.Nested"));
        for (String stop : List.of("cancelled", "timeBudget"))
        {
            var nested = config.getDefinedTypes().get(0).getType().getTypes().get(0);
            var polled = new java.util.concurrent.atomic.AtomicInteger();
            Supplier<String> check = () -> polled.incrementAndGet() >= 5 ? stop : null;
            var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, check);
            assertFalse(result.countsComplete());
            assertEquals(stop, result.stopped());
            assertEquals(1, result.matchCount());
            assertEquals(0, result.unresolvedCount());
            assertEquals("CatalogObject.Goods", nested.getName());
        }
    }
}
