/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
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
        var body = search.search(null, (results, monitor) -> SemanticMetadataSearchTool.readTopLevel(
            recordingModel(cfg), results, monitor), "Sample", "Справочник", 5); //$NON-NLS-1$ //$NON-NLS-2$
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
            var body = search.search(null, (results, monitor) -> { throw new AssertionError(); }, "Sample", null, 5); //$NON-NLS-1$
            assertEquals(1, SemanticMetadataSearchToolTest.count(body));
            assertEquals("operatorCancelled", body.get("stopReason")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    @Test
    public void onlyTheNativeSearchRunsInItsPrivateGroup()
    {
        var setupGroup = new AtomicReference<ThreadGroup>();
        var searchGroup = new AtomicReference<ThreadGroup>();
        ThreadGroup callerGroup = Thread.currentThread().getThreadGroup();
        var outcome = new EdtMetadataSearch.Slot().runPrepared(new EdtMetadataSearch.Monitor(() -> 0L, 1), () -> {
            setupGroup.set(Thread.currentThread().getThreadGroup());
            return () -> searchGroup.set(Thread.currentThread().getThreadGroup());
        });
        assertNull(outcome.failure());
        assertNull(outcome.stopReason());
        assertEquals(callerGroup, setupGroup.get());
        assertTrue(searchGroup.get() != callerGroup);
    }

    @Test(timeout = 5000)
    public void anUnrelatedThreadDoesNotKeepTheSearchSlot()
    {
        var release = new CountDownLatch(1);
        var slot = new EdtMetadataSearch.Slot();
        try
        {
            var first = slot.runPrepared(new EdtMetadataSearch.Monitor(() -> 0L, 1), () -> () -> {
                new Thread(() -> {
                    try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                }).start();
            });
            assertNull(first.stopReason());
            assertNull(slot.run(new EdtMetadataSearch.Monitor(() -> 0L, 1), () -> { }).stopReason());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test(timeout = 5000)
    public void aDeadlineSeenOnlyAfterTheBodyFinishesDoesNotTurnItIntoATimeout()
    {
        var bodyThread = new AtomicReference<Thread>();
        var result = new EdtMetadataSearch.Slot().run(new EdtMetadataSearch.Monitor(() -> {
            Thread worker = bodyThread.get();
            return worker != null && !worker.isAlive() ? 2L : 0L;
        }, 1), () -> bodyThread.set(Thread.currentThread()));
        assertNull(result.stopReason());
        assertNull(result.failure());
    }

    @Test(timeout = 5000)
    public void deadlineDoesNotAdmitAnotherSearchWhileItsWorkerSurvives() throws Exception
    {
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        var slot = new EdtMetadataSearch.Slot();
        var time = new java.util.concurrent.atomic.AtomicLong();
        var monitor = new EdtMetadataSearch.Monitor(time::get, 1);
        try
        {
            var first = slot.runPrepared(monitor, () -> () -> {
                // Use EDT's own kind of pool; the slot must not confuse it with plain threads.
                Executors.newWorkStealingPool(1).submit(() -> {
                    entered.countDown();
                    while (release.getCount() != 0)
                    {
                        try { release.await(); } catch (InterruptedException ignored) { /* deliberately uncooperative */ }
                    }
                    exited.countDown();
                });
                try { assertTrue(entered.await(2, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new AssertionError(ex); }
                time.set(2);
                assertTrue(monitor.isCanceled());
            });
            assertEquals("timeout", first.stopReason()); //$NON-NLS-1$
            assertNull(first.failure());
            assertEquals("edtSearchBusy", slot.run(new EdtMetadataSearch.Monitor(() -> 0L, 1), //$NON-NLS-1$
                () -> { throw new AssertionError(); }).stopReason());
        }
        finally
        {
            release.countDown();
            assertTrue(exited.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    public void wrappedExternalPropertyManagerFailureRefusesWithoutRowsAndReleasesTheSlot()
    {
        var slot = new EdtMetadataSearch.Slot();
        var search = new SemanticMetadataSearchTool((project, patterns, results, monitor) ->
            EdtMetadataSearch.search(slot, monitor, () -> () -> {
                var failure = inactiveManager();
                failure.setStackTrace(new StackTraceElement[] {
                    new StackTraceElement("com._1c.g5.v8.dt.internal.md.ExternalPropertyManagerRegistry", //$NON-NLS-1$
                        "getExternalPropertyManager", "ExternalPropertyManagerRegistry.java", 65)}); //$NON-NLS-1$ //$NON-NLS-2$
                throw new InvocationTargetException(new CoreException(new Status(IStatus.ERROR, "edt", //$NON-NLS-1$
                    "Search failed", new ExecutionException(failure)))); //$NON-NLS-1$
            }));
        var body = search.search(null, (results, monitor) -> { throw new AssertionError(); }, "Sample", null, 5); //$NON-NLS-1$
        var answer = ru.aiedt.mcp.server.wire.GsonHolder.fromJson(SemanticMetadataSearchTool.render(body),
            com.google.gson.JsonObject.class);
        assertEquals(false, answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("edtProjectLoading", answer.get("errorCode").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("error").getAsString().contains("retry in a minute")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.Set.of("success", "errorCode", "error"), answer.keySet()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(slot.run(new EdtMetadataSearch.Monitor(() -> 0L, 1), () -> { }).stopReason());
    }

    @Test
    public void theSameMessageFromAnotherSourceIsNotProjectLoading() throws Exception
    {
        assertEquals("edtSearchFailed", EdtMetadataSearch.search(new EdtMetadataSearch.Slot(), //$NON-NLS-1$
            new EdtMetadataSearch.Monitor(() -> 0L, 1), () -> () -> { throw inactiveManager(); }));
    }

    private static IBmModel recordingModel(Configuration cfg)
    {
        IBmTransaction tx = (IBmTransaction)Proxy.newProxyInstance(IBmTransaction.class.getClassLoader(),
            new Class<?>[] {IBmTransaction.class}, (proxy, method, args) -> {
                assertEquals("getTopObjectByFqn", method.getName()); //$NON-NLS-1$
                assertEquals("Configuration", args[0]); //$NON-NLS-1$
                return cfg;
            });
        return (IBmModel)Proxy.newProxyInstance(IBmModel.class.getClassLoader(), new Class<?>[] {IBmModel.class},
            (proxy, method, args) -> {
                if ("isDisposed".equals(method.getName())) //$NON-NLS-1$
                {
                    return false;
                }
                assertEquals("executeReadonlyTask", method.getName()); //$NON-NLS-1$
                return ((IBmTask<?>)args[0]).execute(tx, new NullProgressMonitor());
            });
    }

    private static IllegalStateException inactiveManager()
    {
        return new IllegalStateException("External property manager associated with model 'test' is not active"); //$NON-NLS-1$
    }
}
