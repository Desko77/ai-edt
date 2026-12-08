/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.support;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;

public class InfobaseAddressExactReleaseTest
{
    @Test
    public void anAlreadyDisconnectedPairIsNotChanged()
    {
        Sync sync = new Sync(false);
        assertTrue(sync.release().getAsBoolean());
        assertEquals(List.of("isConnected"), sync.calls);
    }

    @Test
    public void onlyTheConfirmedDisconnectIsRestoredOnce()
    {
        Sync sync = new Sync(true);
        BooleanSupplier restore = sync.release();
        assertFalse(sync.connected);
        assertEquals(List.of("isConnected", "disconnectInfobase"), sync.calls);
        assertTrue(restore.getAsBoolean());
        assertTrue(restore.getAsBoolean());
        assertEquals(1L, sync.calls.stream().filter("connectInfobase"::equals).count());
        assertTrue(sync.connected);
    }

    @Test
    public void aConnectedAnswerThatIgnoresTheDisconnectDoesNotRefuseTheRelease()
    {
        Sync sync = new Sync(true);
        sync.projectLevelAnswer = true;
        BooleanSupplier restore = sync.release();
        assertNotNull(restore);
        assertEquals(List.of("isConnected", "disconnectInfobase"), sync.calls);
        assertTrue(restore.getAsBoolean());
        assertEquals(1L, sync.calls.stream().filter("connectInfobase"::equals).count());
        assertTrue(restore.getAsBoolean());
        assertEquals(1L, sync.calls.stream().filter("connectInfobase"::equals).count());
    }

    @Test
    public void anExceptionAfterTheStateChangedDoesNotAuthorizeAReconnect()
    {
        Sync sync = new Sync(true);
        sync.disconnectThrows = true;
        assertNull(sync.release());
        assertEquals(List.of("isConnected", "disconnectInfobase"), sync.calls);
    }

    @Test
    public void anUnavailableConnectionProbeRefusesWithoutChangingAnything()
    {
        Sync sync = new Sync(true);
        sync.probeThrows = true;
        assertNull(sync.release());
        assertEquals(List.of("isConnected"), sync.calls);
    }

    @Test
    public void aFailedRestoreReportsFailureWithoutReplaying()
    {
        Sync sync = new Sync(true);
        BooleanSupplier restore = sync.release();
        sync.connectThrows = true;
        assertFalse(restore.getAsBoolean());
        assertFalse(restore.getAsBoolean());
        assertEquals(1L, sync.calls.stream().filter("connectInfobase"::equals).count());
        sync.connected = true;
        assertFalse(restore.getAsBoolean());
        assertEquals(1L, sync.calls.stream().filter("connectInfobase"::equals).count());
    }

    private static final class Sync
    {
        final IProject project = distinct(IProject.class);
        final InfobaseReference infobase = distinct(InfobaseReference.class);
        final List<String> calls = new ArrayList<>();
        boolean connected;
        boolean projectRecord;
        boolean projectLevelAnswer;
        boolean probeThrows;
        boolean disconnectThrows;
        boolean connectThrows;

        Sync(boolean connected) { this.connected = this.projectRecord = connected; }

        BooleanSupplier release()
        {
            IInfobaseSynchronizationManager manager = (IInfobaseSynchronizationManager) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {IInfobaseSynchronizationManager.class}, (p, m, a) -> {
                    calls.add(m.getName());
                    assertSame(project, a[0]);
                    assertSame(infobase, a[1]);
                    switch (m.getName())
                    {
                        case "isConnected":
                            if (probeThrows) throw new IllegalStateException("synthetic secret");
                            return projectLevelAnswer ? projectRecord : connected;
                        case "disconnectInfobase":
                            connected = false;
                            if (disconnectThrows) throw new IllegalStateException("synthetic secret");
                            return null;
                        case "connectInfobase":
                            if (connectThrows) throw new IllegalStateException("synthetic secret");
                            connected = true;
                            return null;
                        default: throw new AssertionError(m.getName());
                    }
                });
            return InfobaseAddress.releaseExact(project, infobase, manager);
        }

        private static <T> T distinct(Class<T> type)
        {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (p, m, a) -> { throw new AssertionError(m.getName()); }));
        }
    }
}
