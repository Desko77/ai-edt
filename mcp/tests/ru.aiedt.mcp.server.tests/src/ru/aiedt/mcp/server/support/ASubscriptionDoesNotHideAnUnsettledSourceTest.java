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
        add(config, "AnyDocument", "BeforeWrite", set("DocumentObject"));

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(1, result.matchCount());
        assertEquals(0, result.unresolvedCount());
        assertEquals(List.of(new SubscriptionSourceMatch.Reason("commonType", "CatalogObject", List.of())),
            result.matches().get(0).reasons());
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
