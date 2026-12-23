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
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

/**
 * A subscription whose source names the asked object type directly is a match, and the reason says
 * so. The handler stays the string the subscription declares.
 */
public class ASubscriptionMatchesItsSourceDirectlyTest
{
    @Test
    public void aDirectSourceMatchNamesTheSubscriptionAndTheReason()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        EventSubscription subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName("BeforeWriteProducts"); //$NON-NLS-1$
        subscription.setEvent("BeforeWrite"); //$NON-NLS-1$
        subscription.setHandler("CommonModule.ProductHandlers.BeforeWrite"); //$NON-NLS-1$
        TypeDescription source = McoreFactory.eINSTANCE.createTypeDescription();
        Type type = McoreFactory.eINSTANCE.createType();
        type.setName("CatalogObject.Products"); //$NON-NLS-1$
        source.getTypes().add(type);
        subscription.setSource(source);
        configuration.getEventSubscriptions().add(subscription);

        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 20); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(result.complete);
        assertEquals(1, result.matches.size());
        SubscriptionSourceMatch.Match match = result.matches.get(0);
        assertEquals("EventSubscription.BeforeWriteProducts", match.subscription); //$NON-NLS-1$
        assertEquals("CommonModule.ProductHandlers.BeforeWrite", match.handler); //$NON-NLS-1$
        assertEquals("direct", match.reason); //$NON-NLS-1$
        assertEquals(List.of("CatalogObject.Products"), match.matchedTypes); //$NON-NLS-1$
        assertTrue(result.unresolved.isEmpty());
    }
}
