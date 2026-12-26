/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ToolRoadOutcome;
import ru.aiedt.mcp.server.toolkit.ToolWhiteboard;

/**
 * The {@code operationId} a call carries reaches the tool's own scope, on every road the body
 * takes.
 * <p>
 * The store keys a mutator by it before the body runs; the body itself learns whether it is a
 * keyed repeat only through {@link ToolCallScope#operationId()}. A facade whose single operation
 * can outlive its call needs that to replay a finished run instead of writing again. The key is
 * bound where every path meets, {@link ToolRoad#runBody}: a call through the road arrives nested
 * under its caller's scope, with or without a permit, and the caller's scope keeps its own key.
 * </p>
 */
public class TheRoadCarriesTheOperationIdToTheWorkTest
{
    private BundleContext context;

    private final java.util.List<ServiceRegistration<?>> registrations = new java.util.ArrayList<>();

    private ToolRoad road;

    private KeyedProbe probe;

    @Before
    public void aRoadAndAProbe()
    {
        context = FrameworkUtil.getBundle(TheRoadCarriesTheOperationIdToTheWorkTest.class)
            .getBundleContext();
        road = new ToolRoad(new Semaphore(1));
        probe = new KeyedProbe("road_operation_id_" + System.nanoTime());
        Hashtable<String, Object> properties = new Hashtable<>();
        properties.put(ToolWhiteboard.HEAVY, Boolean.FALSE);
        properties.put(ToolWhiteboard.WRITES, Boolean.FALSE);
        registrations.add(context.registerService(IMcpTool.class, probe, properties));
        long deadline = System.currentTimeMillis() + 10_000L;
        while (McpToolCatalog.getInstance().getTool(probe.name) == null)
        {
            if (System.currentTimeMillis() > deadline)
            {
                throw new IllegalStateException("the whiteboard never picked up " + probe.name); //$NON-NLS-1$
            }
            sleep(20L);
        }
    }

    @After
    public void theProbeGoes()
    {
        for (ServiceRegistration<?> registration : registrations)
        {
            try
            {
                registration.unregister();
            }
            catch (IllegalStateException alreadyGone)
            {
                // unregistered by the test itself
            }
        }
    }

    /** A top-level call: the tool reads the key off its own scope. */
    @Test
    public void aTopLevelCallHandsItsOperationIdToTheTool()
    {
        ToolRoadOutcome outcome = road.call(probe.name, Map.of("operationId", "op-7"), "key-test"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("ok", outcome.text()); //$NON-NLS-1$
        assertEquals("the tool sees the key its call was keyed by", "op-7", probe.seen.get()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * An MCP request reaches the road nested under the request's scope, holding no permit. The
     * tool still reads the key, and the caller's scope is left as it was.
     */
    @Test
    public void aNestedCallWithoutAPermitHandsItsOperationIdToTheTool()
    {
        ToolCallScope parent = ToolCallScope.create(null);
        ToolCallScope.enter(parent);
        try
        {
            ToolRoadOutcome outcome = road.call(probe.name, Map.of("operationId", "op-8"), "key-test"); //$NON-NLS-1$ //$NON-NLS-2$

            assertEquals("ok", outcome.text()); //$NON-NLS-1$
            assertEquals("op-8", probe.seen.get()); //$NON-NLS-1$
            assertNull("the caller's scope is not rewritten with the callee's key", parent.operationId()); //$NON-NLS-1$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /** A call without a key leaves the tool's scope without one, nested or not. */
    @Test
    public void aCallWithoutAnOperationIdHandsTheToolNone()
    {
        ToolCallScope parent = ToolCallScope.create(null);
        parent.setOperationId("the-caller-s-own"); //$NON-NLS-1$
        ToolCallScope.enter(parent);
        try
        {
            road.call(probe.name, Map.of(), "key-test"); //$NON-NLS-1$

            assertNull("an unkeyed call is not keyed by its caller's key", probe.seen.get()); //$NON-NLS-1$
            assertEquals("the-caller-s-own", parent.operationId()); //$NON-NLS-1$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    private static void sleep(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting", e); //$NON-NLS-1$
        }
    }

    /** A light tool that answers with the operation id its scope carries. */
    private static final class KeyedProbe implements IMcpTool
    {
        final String name;

        final AtomicReference<String> seen = new AtomicReference<>();

        KeyedProbe(String name)
        {
            this.name = name;
        }

        @Override
        public String getName()
        {
            return name;
        }

        @Override
        public String getDescription()
        {
            return "a probe"; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\"}"; //$NON-NLS-1$
        }

        @Override
        public String execute(Map<String, String> params)
        {
            ToolCallScope scope = ToolCallScope.current();
            seen.set(scope == null ? null : scope.operationId());
            return "ok"; //$NON-NLS-1$
        }
    }
}
