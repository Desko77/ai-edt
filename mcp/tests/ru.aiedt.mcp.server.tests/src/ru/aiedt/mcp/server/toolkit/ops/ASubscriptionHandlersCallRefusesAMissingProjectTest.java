/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * Exercises the facade route and the operation's scan/refusal contract without a live project.
 */
public class ASubscriptionHandlersCallRefusesAMissingProjectTest
{
    @Test
    public void aMissingProjectIsARefusalNotAnEmptyMatchList()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "subscription_handlers"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectFqn", "Справочник.Products"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject answer = JsonParser.parseString(new InsightsFacadeTool().execute(params))
            .getAsJsonObject();

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.get("error").getAsString().contains("no-such-project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.has("matches")); //$NON-NLS-1$
    }

    @Test
    public void aMissingObjectIsNotAnEmptyMatchList()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var doc = MdClassFactory.eINSTANCE.createDocument();
        doc.setName("Products"); //$NON-NLS-1$
        config.getDocuments().add(doc);
        var scan = SubscriptionHandlersTool.scan(config, "Catalog", "Products", null, 50, () -> null); //$NON-NLS-1$ //$NON-NLS-2$
        var answer = JsonParser.parseString(SubscriptionHandlersTool.answer("Demo", false, 50, scan)).getAsJsonObject(); //$NON-NLS-1$
        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.get("error").getAsString().contains("Metadata object not found: Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.has("matches")); //$NON-NLS-1$
    }

    @Test
    public void theFacadeReadsOneSelectedBmModelAndObservesTheOperatorFlag() throws Exception
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products"); //$NON-NLS-1$
        config.getCatalogs().add(catalog);
        var source = McoreFactory.eINSTANCE.createTypeDescription();
        var type = McoreFactory.eINSTANCE.createType();
        type.setName("CatalogObject.Products"); //$NON-NLS-1$
        source.getTypes().add(type);
        var subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName("WriteProducts"); //$NON-NLS-1$
        subscription.setEvent("BeforeWrite"); //$NON-NLS-1$
        subscription.setHandler("CommonModule.Handlers.BeforeWrite"); //$NON-NLS-1$
        subscription.setSource(source);
        config.getEventSubscriptions().add(subscription);

        var monitor = new NullProgressMonitor();
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("F92Test-" + UUID.randomUUID()); //$NON-NLS-1$
        var rootReads = new AtomicInteger();
        var reads = new AtomicInteger();
        IBmTransaction tx = (IBmTransaction)Proxy.newProxyInstance(IBmTransaction.class.getClassLoader(),
            new Class<?>[] {IBmTransaction.class}, (proxy, method, args) -> {
                assertEquals("getTopObjectByFqn", method.getName()); //$NON-NLS-1$
                assertEquals("Configuration", args[0]); //$NON-NLS-1$
                rootReads.incrementAndGet();
                return config;
            });
        var flag = new ToolCallScope.Cancellation();
        IBmModel model = (IBmModel)Proxy.newProxyInstance(IBmModel.class.getClassLoader(),
            new Class<?>[] {IBmModel.class}, (proxy, method, args) -> {
                assertEquals("executeReadonlyTask", method.getName()); //$NON-NLS-1$
                if (reads.incrementAndGet() == 2)
                {
                    flag.cancel("operator"); //$NON-NLS-1$
                }
                return ((IBmTask<?>)args[0]).execute(tx, monitor);
            });
        IBmModelManager manager = (IBmModelManager)Proxy.newProxyInstance(IBmModelManager.class.getClassLoader(),
            new Class<?>[] {IBmModelManager.class}, (proxy, method, args) -> {
                assertEquals("getModel", method.getName()); //$NON-NLS-1$
                assertEquals(project, args[0]);
                return model;
            });
        var activator = ru.aiedt.mcp.server.Activator.getDefault();
        Field modelTracker = activator.getClass().getDeclaredField("bmModelManagerTracker"); //$NON-NLS-1$
        modelTracker.setAccessible(true);
        Object previous = modelTracker.get(activator);
        var context = FrameworkUtil.getBundle(getClass()).getBundleContext();
        project.create(monitor);
        try
        {
            project.open(monitor);
            // Some headless tests leave the Activator with synthetic trackers; do not rely on
            // discovery of newly registered services in a tracker that may not be open.
            modelTracker.set(activator, new ServiceTracker<IBmModelManager, IBmModelManager>(
                context, IBmModelManager.class, null)
            {
                @Override
                public IBmModelManager getService()
                {
                    return manager;
                }
            });
            try
            {
                Map<String, String> arguments = Map.of("operation", "subscription_handlers", //$NON-NLS-1$ //$NON-NLS-2$
                    "projectName", project.getName(), "objectFqn", "Справочник.products", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "event", "ПередЗаписью"); //$NON-NLS-1$ //$NON-NLS-2$
                var facade = new InsightsFacadeTool();
                var answer = JsonParser.parseString(facade.execute(arguments)).getAsJsonObject();
                assertEquals(1, answer.get("matchCount").getAsInt()); //$NON-NLS-1$
                assertEquals("Catalog.Products", answer.get("objectFqn").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$

                ToolCallScope.enter(ToolCallScope.forCancellation(flag));
                try
                {
                    var cancelled = JsonParser.parseString(facade.execute(arguments)).getAsJsonObject();
                    assertEquals("cancelled", cancelled.get("stopped").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                    assertFalse(cancelled.get("countsComplete").getAsBoolean()); //$NON-NLS-1$
                }
                finally
                {
                    ToolCallScope.exit();
                }
                assertEquals(2, reads.get());
                assertEquals(1, rootReads.get());
            }
            finally
            {
                modelTracker.set(activator, previous);
            }
        }
        finally
        {
            project.delete(true, true, monitor);
        }
    }
}
