/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.google.gson.JsonParser;

public class ASubscriptionAnswerStaysCompactOnSyntheticDataTest
{
    @Test
    public void repeatedHandlersAndReasonsAppearOnceInTheActualJson()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products");
        config.getCatalogs().add(catalog);
        for (int i = 0; i < 200; i++)
        {
            var subscription = MdClassFactory.eINSTANCE.createEventSubscription();
            subscription.setName("Subscription" + i);
            subscription.setEvent(i % 2 == 0 ? "BeforeWrite" : "OnWrite");
            subscription.setHandler("CommonModule.Handlers.DeclaredMethod");
            var source = McoreFactory.eINSTANCE.createTypeDescription();
            var type = McoreFactory.eINSTANCE.createType();
            type.setName("CatalogObject.Products");
            source.getTypes().add(type);
            subscription.setSource(source);
            config.getEventSubscriptions().add(subscription);
        }
        var snapshot = SubscriptionHandlersTool.scan(config, "Catalog", "products", null, 200, () -> null);
        String json = SubscriptionHandlersTool.answer("Demo.Extension", true, 200, snapshot);
        var parsed = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("Catalog.Products", parsed.get("objectFqn").getAsString());
        assertEquals("notChecked", parsed.get("handlerVerification").getAsString());
        assertEquals(false, parsed.get("baseConfigurationScanned").getAsBoolean());
        var handlers = parsed.getAsJsonArray("handlers");
        assertEquals(1, handlers.size());
        assertEquals("CommonModule.Handlers", handlers.get(0).getAsJsonObject().get("module").getAsString());
        assertEquals("DeclaredMethod", handlers.get(0).getAsJsonObject().get("method").getAsString());
        assertEquals(1, parsed.getAsJsonArray("reasons").size());
        var matches = parsed.getAsJsonArray("matches");
        assertEquals(200, matches.size());
        assertEquals(200, parsed.get("matchCount").getAsInt());
        assertEquals("EventSubscription.Subscription199", matches.get(199).getAsJsonObject().get("subscription").getAsString());
        assertEquals(0, matches.get(199).getAsJsonObject().get("handler").getAsInt());
        assertEquals(0, matches.get(199).getAsJsonObject().getAsJsonArray("reasons").get(0).getAsInt());
        assertTrue("actual JSON byte size", json.getBytes(StandardCharsets.UTF_8).length < 22_000);
    }

    @Test
    public void aTypoIsDistinguishedFromAnEventDeclaredForAnotherObject()
    {
        var config = fixture();
        add(config, "OnWrite", "CatalogObject.Other");
        for (int i = 0; i < 12; i++)
        {
            add(config, "Other" + i, "CatalogObject.Other");
        }
        add(config, "BeforeWrite", "CatalogObject.Products");
        var typo = answer(config, "BeforWrite");
        assertEquals(0, typo.get("matchCount").getAsInt());
        assertTrue(typo.has("eventDeclared"));
        assertFalse(typo.get("eventDeclared").getAsBoolean());
        assertEquals(10, typo.getAsJsonArray("declaredEvents").size());
        assertEquals("BeforeWrite", typo.getAsJsonArray("declaredEvents").get(0).getAsString());

        var known = answer(config, "OnWrite");
        assertEquals(0, known.get("matchCount").getAsInt());
        assertFalse(known.has("eventDeclared"));
        assertFalse(known.has("declaredEvents"));
        assertFalse(answer(config, "ПередЗаписью").has("eventDeclared"));
    }

    @Test
    public void aStoppedScanDoesNotClaimThatAnEventIsMissing()
    {
        var config = fixture();
        add(config, "OnWrite", "CatalogObject.Other");
        add(config, "BeforeWrite", "CatalogObject.Products");
        var polls = new java.util.concurrent.atomic.AtomicInteger();
        var snapshot = SubscriptionHandlersTool.scan(config, "Catalog", "Products", "BeforeWrite", 20,
            () -> polls.incrementAndGet() >= 5 ? "cancelled" : null);
        var answer = JsonParser.parseString(SubscriptionHandlersTool.answer("Demo", false, 20, snapshot)).getAsJsonObject();
        assertFalse(answer.get("countsComplete").getAsBoolean());
        assertFalse(answer.has("eventDeclared"));
        assertFalse(answer.has("declaredEvents"));
    }

    @Test
    public void aMissingEventDoesNotMakeAReadSourcePartial()
    {
        var config = fixture();
        add(config, null, "CatalogObject.Products");
        var answer = answer(config, null);
        assertEquals(1, answer.get("matchCount").getAsInt());
        assertEquals(0, answer.get("partialMatchCount").getAsInt());
        var match = answer.getAsJsonArray("matches").get(0).getAsJsonObject();
        assertTrue(match.get("missingEvent").getAsBoolean());
        assertFalse(match.has("unreadSource"));

        var filtered = answer(config, "BeforeWrite");
        assertEquals(0, filtered.get("matchCount").getAsInt());
        var unresolved = filtered.getAsJsonArray("unresolved").get(0).getAsJsonObject();
        assertTrue(unresolved.get("missingEvent").getAsBoolean());
        assertFalse(unresolved.has("issues"));
    }

    @Test
    public void anUnsupportedSourceTypeIsNamedWithoutChangingItsIssueOrCounts()
    {
        var config = fixture();
        add(config, "BeforeWrite", "FutureRecordSet.Sample");
        add(config, "BeforeWrite", "CatalogObject.Products", "CatalogObject.Products.Extra");

        var answer = answer(config, "BeforeWrite");
        assertTrue(answer.get("countsComplete").getAsBoolean());
        assertEquals(1, answer.get("matchCount").getAsInt());
        assertEquals(1, answer.get("unresolvedCount").getAsInt());
        assertEquals(1, answer.get("partialMatchCount").getAsInt());
        var unresolved = answer.getAsJsonArray("unresolved");
        var matches = answer.getAsJsonArray("matches");
        assertEquals(1, unresolved.size());
        assertEquals(1, matches.size());
        var unresolvedRow = unresolved.get(0).getAsJsonObject();
        var matchRow = matches.get(0).getAsJsonObject();
        assertEquals("EventSubscription.S0", unresolvedRow.get("subscription").getAsString());
        assertEquals("EventSubscription.S1", matchRow.get("subscription").getAsString());
        var issues = JsonParser.parseString("[\"unsupportedSourceType\"]");
        assertEquals(issues, unresolvedRow.get("issues"));
        assertEquals(issues, matchRow.get("unreadSource"));
        assertEquals(JsonParser.parseString("[\"FutureRecordSet.Sample\"]"), unresolvedRow.get("unsupportedSourceTypes"));
        assertEquals(JsonParser.parseString("[\"CatalogObject.Products.Extra\"]"),
            matchRow.get("unsupportedSourceTypes"));
    }

    private static com._1c.g5.v8.dt.metadata.mdclass.Configuration fixture()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        for (String name : java.util.List.of("Products", "Other"))
        {
            var catalog = MdClassFactory.eINSTANCE.createCatalog();
            catalog.setName(name);
            config.getCatalogs().add(catalog);
        }
        return config;
    }

    private static void add(com._1c.g5.v8.dt.metadata.mdclass.Configuration config, String event, String... addresses)
    {
        var subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName("S" + config.getEventSubscriptions().size());
        subscription.setEvent(event);
        var source = McoreFactory.eINSTANCE.createTypeDescription();
        for (String address : addresses)
        {
            var type = McoreFactory.eINSTANCE.createType();
            type.setName(address);
            source.getTypes().add(type);
        }
        subscription.setSource(source);
        config.getEventSubscriptions().add(subscription);
    }

    private static com.google.gson.JsonObject answer(com._1c.g5.v8.dt.metadata.mdclass.Configuration config, String event)
    {
        var snapshot = SubscriptionHandlersTool.scan(config, "Catalog", "Products", event, 20, () -> null);
        return JsonParser.parseString(SubscriptionHandlersTool.answer("Demo", false, 20, snapshot)).getAsJsonObject();
    }
}
