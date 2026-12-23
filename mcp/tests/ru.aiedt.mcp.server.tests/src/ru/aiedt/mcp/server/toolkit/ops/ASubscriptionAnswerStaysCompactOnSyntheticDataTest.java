/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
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
}
