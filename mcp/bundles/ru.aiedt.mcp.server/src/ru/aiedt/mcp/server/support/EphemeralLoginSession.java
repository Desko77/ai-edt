/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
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
 * <p>
 * Ownership is never lost on this side. A run key is claimed before anything is started and
 * is released only by a confirmed release of both roles, by the claim's own token: one run per
 * key, and an old run's retry never frees a newer run's claim. Whatever a failed open could
 * not release stays owned by the session the {@link OpenFailure} retains, and {@link #close()}
 * is a retryable request rather than a one-shot. {@code stopped} in the
 * {@linkplain #stateReport() report} is written only from the containment's own answer, never
 * from a close request; an unreleased tree keeps {@code pending} next to its real liveness.
 * </p>
 */
public final class EphemeralLoginSession implements AutoCloseable
{
    /** The only adapter version this build answers to; any other is refused. */
    public static final String ADAPTER_VERSION = "13.ephemeral.1"; //$NON-NLS-1$

    /** How many times one close retries a tree's native release before reporting it pending. */
    private static final int CLEANUP_ATTEMPTS = 3;

    /** Pause between release retries, milliseconds. */
    private static final long CLEANUP_RETRY_PAUSE_MS = 500L;

    /**
     * Run keys with a live or an unreleased run, each mapped to the token of the run that
     * claimed it. The claim is removed by key <b>and</b> token: a key freed by one run and
     * claimed again by the next must not be freed a second time by the old run's retry.
     */
    private static final ConcurrentMap<String, Object> CLAIMED = new ConcurrentHashMap<>();

    /** The token of this run's claim on its run key. */
    private final Object claim;

    /** A retained role identity: the relay gate it answers and the handle it releases. */
    interface RetainedPeer extends OwnedLoopbackRelay.PeerGate, AutoCloseable
    {
        @Override
        void close();
    }

    /**
     * The native steps of one open. Production binds the job containment, the native peer
     * identity and the loopback relay; a test binds doubles, so the partial-start and release
     * contract is proven without a process. Package-private on purpose - it is not a launch
     * seam.
     */
    interface Steps
    {
        /**
         * Starts one role's process tree under an owned containment.
         *
         * @param command the executable first, then its arguments
         * @return the containment that owns the tree
         * @throws IOException when the operating system refuses a step
         * @throws ContainmentUnavailableException when this machine offers no owned containment
         */
        OwnedProcessContainment spawn(List<String> command) throws IOException,
            ContainmentUnavailableException;

        /**
         * Retains the native identity of a started tree's root process.
         *
         * @param tree the containment that owns the process
         * @param pid the root process id
         * @return the retained identity
         * @throws IOException when the identity cannot be retained
         */
        RetainedPeer retainPeer(OwnedProcessContainment tree, long pid) throws IOException;

        /**
         * Binds the loopback relay between the manager's connections and the native port.
         *
         * @param nativePort the port the tested client listens on
         * @param ingress the gate every accepted manager socket must pass
         * @param upstream the gate the relay's own upstream socket must pass
         * @return the bound relay
         * @throws IOException when the relay cannot bind
         */
        OwnedLoopbackRelay relay(int nativePort, OwnedLoopbackRelay.PeerGate ingress,
            OwnedLoopbackRelay.PeerGate upstream) throws IOException;
    }

    /** The production steps: the Windows job containment, its native peer identity, the relay. */
    private static final Steps NATIVE = new Steps()
    {
        @Override
        public OwnedProcessContainment spawn(List<String> command) throws IOException,
            ContainmentUnavailableException
        {
            return OwnedProcessContainments.spawn(command, null);
        }

        @Override
        public RetainedPeer retainPeer(OwnedProcessContainment tree, long pid) throws IOException
        {
            WindowsSocketPeer peer = WindowsSocketPeer.retainIn(tree, ProcessHandle.of(pid)
                .orElseThrow(() -> new IOException("The role's process identity is unavailable."))); //$NON-NLS-1$
            // The native identity is kept as it is. The wrapper only names the two things the
            // session does with it, so a double can stand in its place.
            return new RetainedPeer()
            {
                @Override
                public boolean permits(Socket socket) throws IOException
                {
                    return peer.permits(socket);
                }

                @Override
                public void close()
                {
                    peer.close();
                }
            };
        }

        @Override
        public OwnedLoopbackRelay relay(int nativePort, OwnedLoopbackRelay.PeerGate ingress,
            OwnedLoopbackRelay.PeerGate upstream) throws IOException
        {
            return new OwnedLoopbackRelay(nativePort, ingress, upstream);
        }
    };

    /**
     * An open that failed after something was started. The message carries the release facts of
     * every role and of the relay; {@link #retained()} is the session that still owns whatever
     * could not be released - its trees, their peer identities and the run key - so the caller
     * can retry the release instead of losing the ownership. It is {@code null} when nothing is
     * left.
     */
    public static final class OpenFailure extends IOException
    {
        private static final long serialVersionUID = 1L;

        private final transient EphemeralLoginSession retained;

        OpenFailure(String releaseFacts, EphemeralLoginSession retained, Throwable cause)
        {
            super(releaseFacts, cause);
            this.retained = retained;
        }

        /** @return the session that still owns an unreleased role, or {@code null} */
        public EphemeralLoginSession retained()
        {
            return retained;
        }
    }

    private final String runKey;
    private final OwnedProcessContainment manager;
    private final OwnedProcessContainment client;
    private RetainedPeer managerPeer;
    private RetainedPeer clientPeer;
    private final OwnedLoopbackRelay relay;
    private final AtomicBoolean ingressPassed;
    private final AtomicBoolean upstreamPassed;
    private final Object lock = new Object();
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
     *             whatever was started is released again, and an {@link OpenFailure} retains
     *             what could not be released
     * @throws ContainmentUnavailableException when this machine offers no owned containment
     */
    public static EphemeralLoginSession open(String runKey, List<String> clientCommand,
        int nativePort, IntFunction<List<String>> managerCommand) throws IOException,
        ContainmentUnavailableException
    {
        return open(runKey, clientCommand, nativePort, managerCommand, NATIVE);
    }

    static EphemeralLoginSession open(String runKey, List<String> clientCommand, int nativePort,
        IntFunction<List<String>> managerCommand, Steps steps) throws IOException,
        ContainmentUnavailableException
    {
        String keyRefusal = EphemeralLoginLaunch.runKeyRefusal(runKey);
        if (keyRefusal != null)
        {
            throw new IOException(keyRefusal);
        }
        if (clientCommand == null || clientCommand.isEmpty() || managerCommand == null)
        {
            throw new IOException("An ephemeral login session needs both role commands."); //$NON-NLS-1$
        }
        if (nativePort < 1 || nativePort > 65535)
        {
            throw new IOException("The native client port is out of range: " + nativePort); //$NON-NLS-1$
        }
        Object claim = new Object();
        if (CLAIMED.putIfAbsent(runKey, claim) != null)
        {
            throw new IOException("Run key " + runKey //$NON-NLS-1$
                + " already has a live or unreleased run; one run per key."); //$NON-NLS-1$
        }
        OwnedProcessContainment clientTree = null;
        OwnedProcessContainment managerTree = null;
        RetainedPeer clientPeer = null;
        RetainedPeer managerPeer = null;
        OwnedLoopbackRelay relay = null;
        try
        {
            clientTree = steps.spawn(clientCommand);
            clientPeer = steps.retainPeer(clientTree, clientTree.pid());
            final RetainedPeer retainedClient = clientPeer;
            AtomicReference<RetainedPeer> admittedManager = new AtomicReference<>();
            AtomicBoolean ingressPassed = new AtomicBoolean();
            AtomicBoolean upstreamPassed = new AtomicBoolean();
            // The ingress gate admits nothing until the manager's retained identity exists;
            // a manager that retries its connection is admitted from then on.
            OwnedLoopbackRelay.PeerGate ingress = socket -> {
                RetainedPeer peer = admittedManager.get();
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
            relay = steps.relay(nativePort, ingress, upstream);
            managerTree = steps.spawn(managerCommand.apply(relay.port()));
            managerPeer = steps.retainPeer(managerTree, managerTree.pid());
            admittedManager.set(managerPeer);
            return new EphemeralLoginSession(runKey, claim, managerTree, clientTree, managerPeer,
                clientPeer, relay, ingressPassed, upstreamPassed);
        }
        catch (IOException | RuntimeException | ContainmentUnavailableException failure)
        {
            // Everything that was started is released here, containment first. What is not
            // confirmed is not dropped: it stays owned by the retained session together with
            // the run key, and travels with the exception so the caller can retry the release
            // instead of owning an ownership it was never given.
            EphemeralLoginSession started = new EphemeralLoginSession(runKey, claim, managerTree,
                clientTree, managerPeer, clientPeer, relay, new AtomicBoolean(), new AtomicBoolean());
            synchronized (started.lock)
            {
                started.releaseLocked();
            }
            throw new OpenFailure("open failed; release: " + started.releaseFacts() + ".", //$NON-NLS-1$
                started.released() ? null : started, failure);
        }
    }

    /** The release facts of a failed open, for its exception. Caller holds {@link #lock}. */
    private String releaseFacts()
    {
        return "manager=" + releaseFact(manager, managerCleanupConfirmed) //$NON-NLS-1$
            + ", client=" + releaseFact(client, clientCleanupConfirmed) //$NON-NLS-1$
            + ", relay=" + relayState(); //$NON-NLS-1$
    }

    private static String releaseFact(OwnedProcessContainment tree, boolean cleanupConfirmed)
    {
        if (tree == null)
        {
            return "not started"; //$NON-NLS-1$
        }
        return cleanupConfirmed ? "stopped" : "UNCONFIRMED"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private EphemeralLoginSession(String runKey, Object claim, OwnedProcessContainment manager,
        OwnedProcessContainment client, RetainedPeer managerPeer, RetainedPeer clientPeer,
        OwnedLoopbackRelay relay, AtomicBoolean ingressPassed, AtomicBoolean upstreamPassed)
    {
        this.runKey = runKey;
        this.claim = claim;
        this.manager = manager;
        this.client = client;
        this.managerPeer = managerPeer;
        this.clientPeer = clientPeer;
        this.relay = relay;
        this.ingressPassed = ingressPassed;
        this.upstreamPassed = upstreamPassed;
        // A role that was never started retains nothing: there is nothing to release.
        this.managerCleanupConfirmed = manager == null;
        this.clientCleanupConfirmed = client == null;
    }

    /** @return the one run key this session was opened under */
    public String runKey()
    {
        return runKey;
    }

    /** @return the loopback port the manager role connects to */
    public int relayPort()
    {
        if (relay == null)
        {
            throw new IllegalStateException("This run has no relay."); //$NON-NLS-1$
        }
        return relay.port();
    }

    /** @return the manager role's root process id */
    public long managerPid()
    {
        return pidOf(manager, "manager"); //$NON-NLS-1$
    }

    /** @return the client role's root process id */
    public long clientPid()
    {
        return pidOf(client, "client"); //$NON-NLS-1$
    }

    private static long pidOf(OwnedProcessContainment tree, String role)
    {
        if (tree == null)
        {
            throw new IllegalStateException("The " + role + " role was not started."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return tree.pid();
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
     * it is never read as readiness. {@code stopped} is written only from a confirmed release
     * or from the containment answering that no process is left - never from a close request.
     * Until a release is confirmed the report keeps {@code pending} next to the role's real
     * liveness, so an unreleased tree cannot pose as a released one.
     *
     * @return the report line
     */
    public String stateReport()
    {
        synchronized (lock)
        {
            return "runKey=" + runKey //$NON-NLS-1$
                + " manager=" + roleState(manager, managerCleanupConfirmed) //$NON-NLS-1$
                + " managerCleanup=" + releaseState(manager, managerCleanupConfirmed) //$NON-NLS-1$
                + " client=" + roleState(client, clientCleanupConfirmed) //$NON-NLS-1$
                + " clientCleanup=" + releaseState(client, clientCleanupConfirmed) //$NON-NLS-1$
                + " relay=" + relayState(); //$NON-NLS-1$
        }
    }

    /** One role's state, from the containment's own answer. */
    private static String roleState(OwnedProcessContainment tree, boolean cleanupConfirmed)
    {
        if (tree == null)
        {
            return "notStarted"; //$NON-NLS-1$
        }
        if (cleanupConfirmed)
        {
            return "stopped"; //$NON-NLS-1$
        }
        return tree.isTreeAlive() ? "running" : "stopped"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** One role's release: confirmed when nothing of the role is retained, else pending. */
    private static String releaseState(OwnedProcessContainment tree, boolean cleanupConfirmed)
    {
        return released(tree, cleanupConfirmed) ? "confirmed" : "pending"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The relay's state is the listener's own. */
    private String relayState()
    {
        if (relay == null)
        {
            return "none"; //$NON-NLS-1$
        }
        return relay.isClosed() ? "closed" : "listening"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether both roles are released (or were never started) and, with them, their peer
     * identities. It answers for the roles only: the relay's own sockets are the relay's state,
     * reported separately, and nothing here speaks for them. Until both roles are released the
     * run key stays claimed.
     *
     * @return {@code true} once no role of this run is owned
     */
    public boolean released()
    {
        synchronized (lock)
        {
            return rolesReleased();
        }
    }

    /**
     * Stops the relay, releases both owned trees and confirms their native release, in the
     * release-containment-first order this plugin's owned runs use: a tree's own release is
     * confirmed before anything of that role is dropped, so a {@code tryClose()} that answers
     * {@code false} leaves its peer handle in place. Nothing here is assumed away: an
     * unconfirmed release stays {@code pending} in the {@linkplain #stateReport() report}.
     * <p>
     * The call is a retryable request, not a one-shot. A tree whose release is still pending
     * keeps its containment and its peer handle, and a later {@code close()} picks them up
     * again; a confirmed release is never repeated. The run key is freed only when both roles
     * are released. The call holds the session's lock while it releases, so a concurrent
     * {@code stateReport()} waits for the attempt instead of reading a half-published state.
     * </p>
     */
    @Override
    public void close()
    {
        synchronized (lock)
        {
            releaseLocked();
        }
    }

    /** One release attempt over the whole run. Caller holds {@link #lock}. */
    private void releaseLocked()
    {
        // The relay goes first: no new bridge starts while the roles are released, and the
        // report then reads the listener's own closed state.
        if (relay != null)
        {
            relay.close();
        }
        if (!managerCleanupConfirmed)
        {
            managerCleanupConfirmed = releaseWithRetries(manager);
        }
        if (!clientCleanupConfirmed)
        {
            clientCleanupConfirmed = releaseWithRetries(client);
        }
        // The peer handles go only with a confirmed tree release: an unconfirmed one keeps the
        // identity, because the tree is still owned and may still be released.
        if (managerCleanupConfirmed)
        {
            closeQuietly(managerPeer);
            managerPeer = null;
        }
        if (clientCleanupConfirmed)
        {
            closeQuietly(clientPeer);
            clientPeer = null;
        }
        if (rolesReleased())
        {
            // By key and token: a repeated close of this run, after the key was claimed again
            // by a newer one, does not touch the newer run's claim.
            CLAIMED.remove(runKey, claim);
        }
    }

    /** Whether both roles are released (or were never started). Caller holds {@link #lock}. */
    private boolean rolesReleased()
    {
        return released(manager, managerCleanupConfirmed) && released(client, clientCleanupConfirmed);
    }

    private static boolean released(OwnedProcessContainment tree, boolean cleanupConfirmed)
    {
        return tree == null || cleanupConfirmed;
    }

    /**
     * One tree, a few bounded retries: confirmed only when the native release answered. The
     * checked {@code tryClose()} is the whole release - terminate, await, close the handles -
     * and {@code false} means a handle is still retained.
     */
    private static boolean releaseWithRetries(OwnedProcessContainment tree)
    {
        if (tree == null)
        {
            return false;
        }
        for (int attempt = 1; attempt <= CLEANUP_ATTEMPTS; attempt++)
        {
            try
            {
                if (tree.tryClose())
                {
                    return true;
                }
            }
            catch (RuntimeException failed)
            {
                // A release that throws is not a confirmed one; the next attempt asks again.
            }
            if (attempt < CLEANUP_ATTEMPTS)
            {
                sleepQuietly(CLEANUP_RETRY_PAUSE_MS);
            }
        }
        // No logging call here on purpose: the state report is the run's only evidence channel,
        // and it keeps the unconfirmed release visible to the caller.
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
