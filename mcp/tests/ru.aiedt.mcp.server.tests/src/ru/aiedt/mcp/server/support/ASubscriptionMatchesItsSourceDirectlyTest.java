/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

public class ASubscriptionMatchesItsSourceDirectlyTest
{
    @Test
    public void aDirectMatchUsesTheFullAddressAndReportsObjectAndManagerKinds()
    {
        Configuration config = fixture();
        add(config, "Goods", "BeforeWrite", type("CatalogObject.goods"), type("CatalogManager.Goods"));
        add(config, "WrongKind", "BeforeWrite", type("DocumentObject.Goods"));
        add(config, "WrongEvent", "OnWrite", type("CatalogObject.Goods"));

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", "передзаписью", 20, () -> null);
        assertEquals(1, result.matchCount());
        assertTrue(result.unresolved().isEmpty());
        var row = result.matches().get(0);
        assertEquals("EventSubscription.Goods", row.subscription());
        assertEquals("Handlers.DeclaredMethod", row.handler());
        assertEquals(List.of(
            new SubscriptionSourceMatch.Reason("direct", "CatalogObject.goods", List.of()),
            new SubscriptionSourceMatch.Reason("direct", "CatalogManager.Goods", List.of())), row.reasons());
    }

    @Test
    public void aRecordSetMatchesItsRegister()
    {
        Configuration config = fixture();
        var register = MdClassFactory.eINSTANCE.createInformationRegister();
        register.setName("Prices");
        config.getInformationRegisters().add(register);
        add(config, "Prices", "OnWrite", type("InformationRegisterRecordSet.Prices"));
        var result = SubscriptionSourceMatch.match(config, "InformationRegister", "Prices", null, 20, () -> null);
        assertEquals("InformationRegisterRecordSet.Prices", result.matches().get(0).reasons().get(0).sourceType());
    }

    @Test
    public void definedTypeAliasesFollowTheDefinitionAndDoNotConfuseRefsWithObjects()
    {
        Configuration config = fixture();
        define(config, "Inner", type("CatalogRef.Goods"), type("DocumentObject.Goods"), type("CatalogObject.Goods"));
        define(config, "Outer", type("DefinedType.Inner"));
        define(config, "RefOnly", type("CatalogRef.Goods"));
        add(config, "Nested", "BeforeWrite", set("DefinedType.Outer"));
        add(config, "DirectDefinition", "OnWrite", type("DefinedType.Inner"));
        add(config, "NotAnObject", "OnWrite", set("DefinedType.RefOnly"));

        var result = SubscriptionSourceMatch.match(config, "Catalog", "Goods", null, 20, () -> null);
        assertEquals(2, result.matchCount());
        assertTrue(result.unresolved().isEmpty());
        assertEquals(List.of(new SubscriptionSourceMatch.Reason("definedType", "CatalogObject.Goods",
            List.of("DefinedType.Outer", "DefinedType.Inner"))), result.matches().get(0).reasons());
        assertEquals(List.of("DefinedType.Inner"), result.matches().get(1).reasons().get(0).definedTypes());
    }

    static Configuration fixture()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Goods");
        config.getCatalogs().add(catalog);
        var doc = MdClassFactory.eINSTANCE.createDocument();
        doc.setName("Goods");
        config.getDocuments().add(doc);
        return config;
    }

    static TypeItem type(String name)
    {
        var type = McoreFactory.eINSTANCE.createType();
        type.setName(name);
        return type;
    }

    static TypeItem set(String name)
    {
        var set = McoreFactory.eINSTANCE.createTypeSet();
        set.setName(name);
        return set;
    }

    static TypeDescription description(TypeItem... types)
    {
        var description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().addAll(List.of(types));
        return description;
    }

    static void define(Configuration config, String name, TypeItem... types)
    {
        var definition = MdClassFactory.eINSTANCE.createDefinedType();
        definition.setName(name);
        definition.setType(description(types));
        config.getDefinedTypes().add(definition);
    }

    static void add(Configuration config, String name, String event, TypeItem... types)
    {
        var subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName(name);
        subscription.setEvent(event);
        subscription.setHandler("Handlers.DeclaredMethod");
        subscription.setSource(description(types));
        config.getEventSubscriptions().add(subscription);
    }
}
