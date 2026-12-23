/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DefinedType;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

/**
 * A source this reader cannot settle stays visible. It is neither a match nor a miss, and a result
 * limit does not hide that fact.
 */
public class ASubscriptionDoesNotHideAnUnsettledSourceTest
{
    @Test
    public void aCommonCatalogTypeMatchesEveryCatalogAndSaysWhy()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        catalog(configuration, "Products"); //$NON-NLS-1$
        catalog(configuration, "Partners"); //$NON-NLS-1$
        TypeSet catalogs = McoreFactory.eINSTANCE.createTypeSet();
        catalogs.setName("CatalogObject"); //$NON-NLS-1$
        catalogs.getTypes().add(type("CatalogObject.Products")); //$NON-NLS-1$
        catalogs.getTypes().add(type("CatalogObject.Partners")); //$NON-NLS-1$
        TypeDescription source = McoreFactory.eINSTANCE.createTypeDescription();
        source.getTypes().add(catalogs);
        subscription(configuration, "BeforeWriteAnyCatalog", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.BeforeWrite", source); //$NON-NLS-1$

        SubscriptionSourceMatch.Result products = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        SubscriptionSourceMatch.Result partners = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Partners", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(products.complete);
        assertEquals("commonType", products.matches.get(0).reason); //$NON-NLS-1$
        assertEquals(List.of("CatalogObject.Products"), products.matches.get(0).matchedTypes); //$NON-NLS-1$
        assertEquals("commonType", partners.matches.get(0).reason); //$NON-NLS-1$
    }

    @Test
    public void anEmptySourceIsUnresolvedRatherThanAMiss()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        subscription(configuration, "BeforeWriteBlank", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.BeforeWrite", //$NON-NLS-1$
            McoreFactory.eINSTANCE.createTypeDescription());

        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(result.complete);
        assertTrue(result.matches.isEmpty());
        assertEquals(List.of("EventSubscription.BeforeWriteBlank"), result.unresolved); //$NON-NLS-1$
    }

    @Test
    public void aTypeSetIsNotTreatedAsADirectMatchOrAMiss()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        TypeDescription source = McoreFactory.eINSTANCE.createTypeDescription();
        TypeSet set = McoreFactory.eINSTANCE.createTypeSet();
        set.setName("DefinedType.AnyRef"); //$NON-NLS-1$
        source.getTypes().add(set);
        subscription(configuration, "BeforeWriteSet", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.BeforeWrite", source); //$NON-NLS-1$

        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse("a TypeSet is not proof of a match or of a miss", result.complete); //$NON-NLS-1$
        assertTrue(result.matches.isEmpty());
        assertEquals(List.of("EventSubscription.BeforeWriteSet"), result.unresolved); //$NON-NLS-1$
    }

    @Test
    public void aDefinedTypeCycleStaysUnresolved()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        DefinedType left = definedType(configuration, "Left"); //$NON-NLS-1$
        DefinedType right = definedType(configuration, "Right"); //$NON-NLS-1$
        left.setType(description(type("DefinedType.Right"))); //$NON-NLS-1$
        right.setType(description(type("DefinedType.Left"))); //$NON-NLS-1$
        subscription(configuration, "BeforeWriteCycle", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.BeforeWrite", description(type("DefinedType.Left"))); //$NON-NLS-1$ //$NON-NLS-2$

        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(result.complete);
        assertTrue(result.matches.isEmpty());
        assertEquals("cycle", result.unresolvedReasons.get("EventSubscription.BeforeWriteCycle")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aLimitDoesNotHideAnUnsettledSourceBeyondIt()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        subscription(configuration, "First", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.First", description(type("CatalogObject.Products"))); //$NON-NLS-1$ //$NON-NLS-2$
        subscription(configuration, "Second", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.Second", description(type("CatalogObject.Products"))); //$NON-NLS-1$ //$NON-NLS-2$
        subscription(configuration, "Unsettled", "BeforeWrite", //$NON-NLS-1$ //$NON-NLS-2$
            "CommonModule.CatalogHandlers.Unsettled", McoreFactory.eINSTANCE.createTypeDescription()); //$NON-NLS-1$

        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 1); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(1, result.matches.size());
        assertFalse("stopping at the limit is not a complete answer", result.complete); //$NON-NLS-1$
        assertTrue("a source beyond the returned match stays visible", //$NON-NLS-1$
            result.unresolved.contains("EventSubscription.Unsettled")); //$NON-NLS-1$
        assertTrue(result.truncated);
    }

    private static void catalog(Configuration configuration, String name)
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        configuration.getCatalogs().add(catalog);
    }

    private static DefinedType definedType(Configuration configuration, String name)
    {
        DefinedType definedType = MdClassFactory.eINSTANCE.createDefinedType();
        definedType.setName(name);
        configuration.getDefinedTypes().add(definedType);
        return definedType;
    }

    private static Type type(String name)
    {
        Type type = McoreFactory.eINSTANCE.createType();
        type.setName(name);
        return type;
    }

    private static TypeDescription description(Type type)
    {
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(type);
        return description;
    }

    private static void subscription(Configuration configuration, String name, String event,
        String handler, TypeDescription source)
    {
        EventSubscription subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName(name);
        subscription.setEvent(event);
        subscription.setHandler(handler);
        subscription.setSource(source);
        configuration.getEventSubscriptions().add(subscription);
    }
}
