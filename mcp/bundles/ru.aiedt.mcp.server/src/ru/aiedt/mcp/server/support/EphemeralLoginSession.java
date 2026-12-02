/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;

/**
 * One ephemeral login run: a relay and two separately owned role processes under one run key.
 * <p>
 * This is the transport half of the controlled ephemeral-session adapter. It owns nothing of
 * Vanessa and writes no profile: the only state it keeps is in memory - two job containments,
 * two retained peer identities and one loopback relay. The manager role is the process the run
 * started and is the only process whose sockets the relay's ingress gate admits; the client
 * role is the only process the upstream gate admits. Every physical reconnect is re-checked
 * against the retained native identities, because the gates sit in the relay itself and run on
 * each accepted and each connected socket.
 * </p>
 * <p>
 * What this class does <b>not</b> prove: that the relay is an isolation boundary. Another local
 * program can still reach the native client port directly unless the operating system restricts
 * it; the gates bind the relay's own two sockets to the run's roles and nothing more. It also
 * does not decide role readiness: a running process is reported as running, never as ready.
 * Readiness is the caller's separate question, answered by its own evidence.
 * </p>
 * <p>
 * The manager command is given the relay port because the port is chosen by the operating
 * system when the relay binds. The manager may start before its peer identity is retained, so
 * the ingress gate refuses early connections and a manager that reconnects is admitted once
 * the identity is in place - a role that cannot retry its connection cannot be served here.
 * </p>
 */
public final class EphemeralLoginSession implements AutoCloseable
{
    /** The only adapter version this build answers to; any other is refused. */
    public static final String ADAPTER_VERSION = "13.ephemeral.1"; //$NON-NLS-1$

    private static final long CLEANUP_CONFIRM_MS = 5000L;

    /** How many times a close retries one tree's native release before reporting it pending. */
    private static final int CLEANUP_ATTEMPTS = 3;

    /** Pause between release retries, milliseconds. */
    private static final long CLEANUP_RETRY_PAUSE_MS = 500L;

    private final String runKey;
    private final OwnedProcessContainment manager;
    private final OwnedProcessContainment client;
    private final WindowsSocketPeer managerPeer;
    private final WindowsSocketPeer clientPeer;
    private final OwnedLoopbackRelay relay;
    private final AtomicBoolean ingressPassed;
    private final AtomicBoolean upstreamPassed;
    private final Object lock = new Object();
    private boolean closed;
    private boolean managerCleanupConfirmed;
    private boolean clientCleanupConfirmed;

    /**
     * Whether a given adapter version is admitted by this build.
     *
     * @param version the version a caller claims
     * @return the refusal sentence, or {@code null} when the version is exactly this build's
     */
    public static String adapterVersionRefusal(String version)
    {
        return ADAPTER_VERSION.equals(version) ? null
            : "Unknown ephemeral adapter version; this run admits only " + ADAPTER_VERSION + "."; //$NON-NLS-1$
    }

    /**
     * Opens one run: starts the client role, binds the relay, then starts the manager role with
     * the relay port.
     *
     * @param runKey the one key this run is reported and closed under
     * @param clientCommand the client role's command; its listener port is the caller's to
     *            arrange and must be the {@code nativePort}
     * @param nativePort the loopback port the client role listens on; the relay's upstream
     *            connects exactly there
     * @param managerCommand given the relay port, returns the manager role's command; the
     *            manager must connect to that port and must retry until it is admitted
     * @return the opened session
     * @throws IOException when a role cannot be started or a peer identity cannot be retained;
     *             whatever was started is stopped again before the exception leaves
     * @throws ContainmentUnavailableException when this machine offers no owned containment
     */
    public static EphemeralLoginSession open(String runKey, List<String> clientCommand,
        int nativePort, IntFunction<List<String>> managerCommand) throws IOException,
        ContainmentUnavailableException
    {
        if (runKey == null || runKey.isBlank())
        {
            throw new IOException("An ephemeral login session needs a run key.");
        }
        if (clientCommand == null || clientCommand.isEmpty() || managerCommand == null)
        {
            throw new IOException("An ephemeral login session needs both role commands.");
        }
        if (nativePort < 1 || nativePort > 65535)
        {
            throw new IOException("The native client port is out of range: " + nativePort);
        }
        OwnedProcessContainment clientTree = null;
        WindowsSocketPeer clientPeer = null;
        OwnedLoopbackRelay relay = null;
        OwnedProcessContainment managerTree = null;
        WindowsSocketPeer managerPeer = null;
        try
        {
            clientTree = OwnedProcessContainments.spawn(clientCommand, null);
            clientPeer = WindowsSocketPeer.retainIn(clientTree,
                ProcessHandle.of(clientTree.pid()).orElseThrow(
                    () -> new IOException("The client role's process identity is unavailable.")));
            final WindowsSocketPeer retainedClient = clientPeer;
            AtomicReference<WindowsSocketPeer> admittedManager = new AtomicReference<>();
            AtomicBoolean ingressPassed = new AtomicBoolean();
            AtomicBoolean upstreamPassed = new AtomicBoolean();
            // The ingress gate admits nothing until the manager's retained identity exists;
            // a manager that retries its connection is admitted from then on.
            OwnedLoopbackRelay.PeerGate ingress = socket -> {
                WindowsSocketPeer peer = admittedManager.get();
                if (peer == null || !peer.permits(socket))
                {
                    return false;
                }
                ingressPassed.set(true);
                return true;
            };
            OwnedLoopbackRelay.PeerGate upstream = socket -> {
                if (!retainedClient.permits(socket))
                {
                    return false;
                }
                upstreamPassed.set(true);
                return true;
            };
            relay = new OwnedLoopbackRelay(nativePort, ingress, upstream);
            managerTree = OwnedProcessContainments.spawn(
                managerCommand.apply(relay.port()), null);
            managerPeer = WindowsSocketPeer.retainIn(managerTree,
                ProcessHandle.of(managerTree.pid()).orElseThrow(
                    () -> new IOException("The manager role's process identity is unavailable.")));
            admittedManager.set(managerPeer);
            return new EphemeralLoginSession(runKey, managerTree, clientTree, managerPeer,
                clientPeer, relay, ingressPassed, upstreamPassed);
        }
        catch (IOException | RuntimeException | ContainmentUnavailableException failure)
        {
            // A failed open must not leave a role running or hide an unproven teardown: the
            // release outcomes travel with the exception, so the caller never assumes an
            // ownership it does not have.
            boolean managerStopped = managerTree != null && stopTree(managerTree);
            boolean clientStopped = clientTree == null || stopTree(clientTree);
            closeQuietly(managerPeer);
            closeQuietly(relay);
            closeQuietly(clientPeer);
            String release = "open failed; release: manager=" //$NON-NLS-1$
                + (managerTree == null ? "not started" : managerStopped ? "stopped" : "UNCONFIRMED") //$NON-NLS-1$ //$NON-NLS-2$
                + ", client=" + (clientTree == null ? "not started" //$NON-NLS-1$
                    : clientStopped ? "stopped" : "UNCONFIRMED") //$NON-NLS-1$ //$NON-NLS-2$
                + "."; //$NON-NLS-1$
            if (failure instanceof IOException io)
            {
                throw new IOException(release + " " + io.getMessage(), io);
            }
            throw new IllegalStateException(release, failure);
        }
    }

    private EphemeralLoginSession(String runKey, OwnedProcessContainment manager,
        OwnedProcessContainment client, WindowsSocketPeer managerPeer, WindowsSocketPeer clientPeer,
        OwnedLoopbackRelay relay, AtomicBoolean ingressPassed, AtomicBoolean upstreamPassed)
    {
        this.runKey = runKey;
        this.manager = manager;
        this.client = client;
        this.managerPeer = managerPeer;
        this.clientPeer = clientPeer;
        this.relay = relay;
        this.ingressPassed = ingressPassed;
        this.upstreamPassed = upstreamPassed;
    }

    /** @return the one run key this session was opened under */
    public String runKey()
    {
        return runKey;
    }

    /** @return the loopback port the manager role connects to */
    public int relayPort()
    {
        return relay.port();
    }

    /** @return the manager role's root process id */
    public long managerPid()
    {
        return manager.pid();
    }

    /** @return the client role's root process id */
    public long clientPid()
    {
        return client.pid();
    }

    /**
     * Whether both ownership gates have admitted a live bridge: a manager socket came in
     * through the ingress gate and the relay's upstream socket belongs to the client role.
     * This is transport evidence only; it does not say a role is ready.
     *
     * @return {@code true} once both gates have passed one connection each
     */
    public boolean rolesBridged()
    {
        return ingressPassed.get() && upstreamPassed.get();
    }

    /**
     * The separate states of the two roles, each from its own containment, plus the cleanup
     * confirmations and the relay's own state. {@code running} names a live process tree only;
     * it is never read as readiness.
     *
     * @return the report line
     */
    public String stateReport()
    {
        synchronized (lock)
        {
            String managerState = closed || !manager.isTreeAlive() ? "stopped" : "running"; //$NON-NLS-1$ //$NON-NLS-2$
            String clientState = closed || !client.isTreeAlive() ? "stopped" : "running"; //$NON-NLS-1$ //$NON-NLS-2$
            String relayState = closed ? "closed" : "listening"; //$NON-NLS-1$ //$NON-NLS-2$
            return "runKey=" + runKey //$NON-NLS-1$
                + " manager=" + managerState //$NON-NLS-1$
                + " managerCleanup=" + (managerCleanupConfirmed ? "confirmed" : "pending") //$NON-NLS-1$ //$NON-NLS-2$
                + " client=" + clientState //$NON-NLS-1$
                + " clientCleanup=" + (clientCleanupConfirmed ? "confirmed" : "pending") //$NON-NLS-1$ //$NON-NLS-2$
                + " relay=" + relayState; //$NON-NLS-1$
        }
    }

    /**
     * Stops the relay, terminates both owned trees and confirms their native release. Failures
     * are recorded in the {@linkplain #stateReport() report} rather than assumed away: an
     * unconfirmed cleanup stays {@code pending} and the caller keeps the evidence. Each tree
     * gets a bounded number of retries, because a close that cannot release a job is a report
     * the caller must see, not a state to silently absorb.
     */
    @Override
    public void close()
    {
        synchronized (lock)
        {
            if (closed)
            {
                return;
            }
            closed = true;
        }
        try
        {
            relay.close();
        }
        catch (RuntimeException failed)
        {
            // The relay is daemon-threaded; a failed close is still a closed gate set.
        }
        managerCleanupConfirmed = releaseTreeWithRetries(manager, "manager"); //$NON-NLS-1$
        clientCleanupConfirmed = releaseTreeWithRetries(client, "client"); //$NON-NLS-1$
        closeQuietly(managerPeer);
        closeQuietly(clientPeer);
    }

    /** One tree, a few bounded retries: confirmed only when the native release answered. */
    private static boolean releaseTreeWithRetries(OwnedProcessContainment tree, String role)
    {
        if (tree == null)
        {
            return false;
        }        for (int attempt = 1; attempt <= CLEANUP_ATTEMPTS; attempt++)
        {
            if (stopTree(tree))
            {
                return true;
            }
            sleepQuietly(CLEANUP_RETRY_PAUSE_MS);
        }
        // No logging call here on purpose: the state report is the run's only evidence
        // channel, and it keeps the unconfirmed release visible to the caller.
        return false;
    }

    private static void sleepQuietly(long ms)
    {
        try
        {
            Thread.sleep(ms);
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** Terminates one tree and confirms the native release, or reports it unconfirmed. */
    private static boolean stopTree(OwnedProcessContainment tree)
    {
        if (tree == null)
        {
            return false;
        }
        try
        {
            boolean terminated = tree.isTreeAlive() ? tree.terminateAndAwait(CLEANUP_CONFIRM_MS)
                : true;
            return terminated && tree.tryClose();
        }
        catch (RuntimeException failed)
        {
            return false;
        }
    }

    private static void closeQuietly(AutoCloseable resource)
    {
        if (resource == null)
        {
            return;
        }
        try
        {
            resource.close();
        }
        catch (Exception failed)
        {
            // A peer handle that cannot be released leaves the report to say so; nothing here
            // turns an unconfirmed release into a confirmed one.
        }
    }
}
