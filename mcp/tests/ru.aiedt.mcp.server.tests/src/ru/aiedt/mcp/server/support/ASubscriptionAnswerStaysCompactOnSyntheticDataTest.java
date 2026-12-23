/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

/**
 * A synthetic configuration of direct matches answers completely, and the compact rows stay small.
 * The measurement is the UTF-8 size of the fields a caller receives, not a live tools/list weight.
 */
public class ASubscriptionAnswerStaysCompactOnSyntheticDataTest
{
    @Test
    public void twoHundredDirectMatchesStayUnderTwentyKilobytes()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        for (int index = 0; index < 200; index++)
        {
            EventSubscription subscription = MdClassFactory.eINSTANCE.createEventSubscription();
            subscription.setName("BeforeWrite" + index); //$NON-NLS-1$
            subscription.setEvent("BeforeWrite"); //$NON-NLS-1$
            subscription.setHandler("CommonModule.Handlers.BeforeWrite" + index); //$NON-NLS-1$
            TypeDescription source = McoreFactory.eINSTANCE.createTypeDescription();
            Type type = McoreFactory.eINSTANCE.createType();
            type.setName("CatalogObject.Products"); //$NON-NLS-1$
            source.getTypes().add(type);
            subscription.setSource(source);
            configuration.getEventSubscriptions().add(subscription);
        }
        long started = System.nanoTime();
        SubscriptionSourceMatch.Result result = SubscriptionSourceMatch.match(configuration,
            "Catalog", "Products", "BeforeWrite", 200); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        assertTrue(result.complete);
        assertEquals(200, result.matches.size());
        int bytes = 0;
        for (SubscriptionSourceMatch.Match match : result.matches)
        {
            bytes += match.subscription.getBytes(StandardCharsets.UTF_8).length;
            bytes += match.handler.getBytes(StandardCharsets.UTF_8).length;
            bytes += match.reason.getBytes(StandardCharsets.UTF_8).length;
        }
        assertTrue("synthetic answer was " + bytes + " bytes", bytes < 20_000); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("synthetic read took " + elapsedMillis + " ms", elapsedMillis < 2_000L); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
