/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

import ru.aiedt.mcp.server.support.ToolCallScope;

public class EdtMetadataSearchTest
{
    @Test
    public void missingNativeSearchUsesOnlyTheOwnerWalkAndNamesTheFallback()
    {
        var cfg = MdClassFactory.eINSTANCE.createConfiguration();
        var owner = SemanticMetadataSearchToolTest.catalog(cfg, "SampleOwner"); //$NON-NLS-1$
        var child = MdClassFactory.eINSTANCE.createCatalogAttribute();
        child.setName("SampleChild"); //$NON-NLS-1$
        owner.getAttributes().add(child);
        var search = new SemanticMetadataSearchTool((project, patterns, results, monitor) -> {
            throw new EdtMetadataSearch.Unavailable("noSearchBundle"); //$NON-NLS-1$
        });
        var body = search.search(null, () -> cfg, "Sample", "Справочник", 5); //$NON-NLS-1$ //$NON-NLS-2$
        var rows = SemanticMetadataSearchToolTest.hits(body);
        assertEquals(1, rows.size());
        assertEquals("Catalog.SampleOwner", rows.get(0).get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("noSearchBundle", body.get("fallbackReason")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationKeepsPreviousMatchesAndNeverSwitchesToFallback()
    {
        var flag = new ToolCallScope.Cancellation();
        ToolCallScope.enter(ToolCallScope.forCancellation(flag));
        try
        {
            var search = new SemanticMetadataSearchTool((project, patterns, results, monitor) -> {
                assertEquals(List.of("sample"), patterns); //$NON-NLS-1$
                results.accept(new MetadataSearchResults.Candidate("Catalog.Sample", "Catalog.Sample", //$NON-NLS-1$ //$NON-NLS-2$
                    "Sample", null, 0, List.of(), null, null)); //$NON-NLS-1$
                flag.cancel("test"); //$NON-NLS-1$
                assertTrue(monitor.isCanceled());
                return monitor.reason();
            });
            var body = search.search(null, () -> { throw new AssertionError(); }, "Sample", null, 5); //$NON-NLS-1$
            assertEquals(1, SemanticMetadataSearchToolTest.count(body));
            assertEquals("operatorCancelled", body.get("stopReason")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    @Test(timeout = 5000)
    public void deadlineDoesNotAdmitAnotherSearchWhileItsWorkerSurvives() throws Exception
    {
        var clock = new AtomicLong();
        var release = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        var slot = new EdtMetadataSearch.Slot();
        var monitor = new EdtMetadataSearch.Monitor(clock::get, 1);
        try
        {
            var first = slot.run(monitor, () -> {
                // Simulate EDT returning from its coordinator with work still in its thread group.
                Thread worker = new Thread(() -> {
                    while (release.getCount() != 0)
                    {
                        try { release.await(); } catch (InterruptedException ignored) { /* deliberately uncooperative */ }
                    }
                    exited.countDown();
                });
                worker.start();
                clock.set(2);
            });
            assertEquals("timeout", first.stopReason()); //$NON-NLS-1$
            assertEquals("edtSearchBusy", slot.run(new EdtMetadataSearch.Monitor(System::nanoTime, //$NON-NLS-1$
                System.nanoTime() + TimeUnit.SECONDS.toNanos(2)), () -> { throw new AssertionError(); }).stopReason());
        }
        finally
        {
            release.countDown();
            assertTrue(exited.await(2, TimeUnit.SECONDS));
        }
    }
}
