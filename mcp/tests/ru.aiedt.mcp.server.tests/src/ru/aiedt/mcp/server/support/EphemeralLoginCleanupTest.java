/*
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import org.junit.Test;

/**
 * The ownership contract of one ephemeral login run, deterministically.
 * <p>
 * The native steps of an open - spawning a role, retaining its peer identity, binding the
 * relay - are scripted doubles, so a partial start, a failed release and a retry are produced on
 * purpose instead of being hoped for from a real process. Nothing here proves transport or 1C.
 * The contract under test is that no handle and no run-key claim is lost while a release is
 * unconfirmed, that {@code stopped} is written only from the containment's own answer, and
 * that a later {@code close()} can still finish the release.
 * </p>
 */
public class EphemeralLoginCleanupTest
{
    /** A retained identity double that records whether its handle was released. */
    private static final class FakePeer implements EphemeralLoginSession.RetainedPeer
    {
        int closes;

        @Override
        public boolean permits(Socket socket)
        {
            return false;
        }

        @Override
        public void close()
        {
            closes++;
        }
    }

    /** The native steps of an open, scripted: a spawn or a retention may fail at a chosen
     * call, and each spawned tree may be configured before the open continues. The relay is
     * the real loopback listener: its gates admit nothing here, so it moves no bytes. */
    private static final class ScriptedSteps implements EphemeralLoginSession.Steps
    {
        final List<FakeOwnedProcessContainment> spawned = new ArrayList<>();
        final List<FakePeer> peers = new ArrayList<>();
        final AtomicInteger relays = new AtomicInteger();
        int spawnFailureAt = -1;
        int retainFailureAt = -1;
        Consumer<FakeOwnedProcessContainment> configure;

        @Override
        public OwnedProcessContainment spawn(List<String> command) throws IOException
        {
            if (spawned.size() == spawnFailureAt)
            {
                throw new IOException("scripted spawn failure");
            }
            FakeOwnedProcessContainment tree = new FakeOwnedProcessContainment();
            tree.pid = 100L + spawned.size();
            spawned.add(tree);
            if (configure != null)
            {
                configure.accept(tree);
            }
            return tree;
        }

        @Override
        public EphemeralLoginSession.RetainedPeer retainPeer(OwnedProcessContainment tree, long pid)
            throws IOException
        {
            if (peers.size() == retainFailureAt)
            {
                throw new IOException("scripted retention failure");
            }
            FakePeer peer = new FakePeer();
            peers.add(peer);
            return peer;
        }

        @Override
        public OwnedLoopbackRelay relay(int nativePort, OwnedLoopbackRelay.PeerGate ingress,
            OwnedLoopbackRelay.PeerGate upstream) throws IOException
        {
            relays.incrementAndGet();
            return new OwnedLoopbackRelay(nativePort, ingress, upstream);
        }
    }

    private static final IntFunction<List<String>> MANAGER_COMMAND =
        relayPort -> List.of("manager", String.valueOf(relayPort));

    /** The client role is spawned first, so it is {@code spawned.get(0)} with
     * {@code peers.get(0)}; the manager role is second. */
    private static EphemeralLoginSession open(String key, ScriptedSteps steps) throws Exception
    {
        return EphemeralLoginSession.open(key, List.of("client"), 65000, MANAGER_COMMAND, steps);
    }

    /** A release that fails once is retried inside the same close and then confirmed; each
     * role's peer handle goes only after that role's own release is confirmed. */
    @Test
    public void aFailedFirstReleaseIsRetriedAndThePeersFollowTheirTrees() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession session = open("retry-run", steps);
        assertTrue(session.stateReport(), session.stateReport().contains("relay=listening"));
        steps.spawned.get(0).closeFailuresRemaining = 1;
        session.close();
        String report = session.stateReport();
        assertTrue(report, report.contains("clientCleanup=confirmed"));
        assertTrue(report, report.contains("managerCleanup=confirmed"));
        assertTrue("the failed first attempt is retried",
            steps.spawned.get(0).closeAttempts.get() >= 2);
        assertEquals(1, steps.peers.get(0).closes);
        assertEquals(1, steps.peers.get(1).closes);
        assertTrue(report, report.contains("relay=closed"));
        assertFalse(report, report.contains("relay=listening"));
    }

    /** A tree that cannot be released stays {@code running} with its cleanup {@code pending}:
     * neither the close request nor the attempt count may read as stopped or confirmed, and
     * the peer handle is kept because the tree is still owned. */
    @Test
    public void anUnreleasableTreeStaysRunningPendingAndOwned() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession session = open("stuck-run", steps);
        FakeOwnedProcessContainment client = steps.spawned.get(0);
        client.closeSucceeds = false;
        session.close();
        String report = session.stateReport();
        assertTrue(report, report.contains("client=running"));
        assertTrue(report, report.contains("clientCleanup=pending"));
        assertFalse(report, report.contains("clientCleanup=confirmed"));
        assertTrue(report, report.contains("manager=stopped"));
        assertTrue(report, report.contains("managerCleanup=confirmed"));
        assertEquals("an owned tree keeps its identity handle", 0, steps.peers.get(0).closes);
        assertEquals(1, steps.peers.get(1).closes);
        assertTrue("the release was attempted more than once", client.closeAttempts.get() >= 3);
        assertFalse("the run is not released while a tree is retained", session.released());
    }

    /** {@code stopped} is written from the containment's own answer, never from the close
     * request: a root that already exited but whose handle did not release reads stopped with
     * its cleanup still pending, and the handle is kept for the retry. */
    @Test
    public void stoppedComesFromTheContainmentsAnswerNotFromTheCloseRequest() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession session = open("exit-run", steps);
        FakeOwnedProcessContainment client = steps.spawned.get(0);
        client.treeAlive.set(false);
        client.closeSucceeds = false;
        session.close();
        String report = session.stateReport();
        assertTrue(report, report.contains("client=stopped"));
        assertTrue(report, report.contains("clientCleanup=pending"));
        assertEquals("the unreleased handle is kept", 0, steps.peers.get(0).closes);
    }

    /** {@code close()} is a retryable request: a release still pending after one close is
     * picked up by the next, and only the confirmed release drops the peer handle and the run
     * key. */
    @Test
    public void aLaterCloseFinishesAPendingReleaseAndFreesTheRunKey() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession session = open("twice-run", steps);
        FakeOwnedProcessContainment manager = steps.spawned.get(1);
        manager.closeSucceeds = false;
        session.close();
        assertTrue(session.stateReport(), session.stateReport().contains("managerCleanup=pending"));
        assertEquals("a pending release keeps its identity handle", 0, steps.peers.get(1).closes);
        assertOpenRefused("twice-run", steps);
        manager.closeSucceeds = true;
        session.close();
        String report = session.stateReport();
        assertTrue(report, report.contains("managerCleanup=confirmed"));
        assertEquals(1, steps.peers.get(1).closes);
        assertTrue(manager.closeAttempts.get() >= 4);
        assertTrue(session.released());
        EphemeralLoginSession again = open("twice-run", steps);
        again.close();
    }

    /** One run per key: while a run is live a second open under its key is refused before
     * anything is started, and the key is free again once the run is closed and released. */
    @Test
    public void oneRunPerKeyWhileTheRunIsLive() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession session = open("single-run", steps);
        assertOpenRefused("single-run", steps);
        assertEquals("the refused open started nothing", 2, steps.spawned.size());
        session.close();
        assertTrue(session.released());
        EphemeralLoginSession next = open("single-run", steps);
        next.close();
        assertEquals(4, steps.spawned.size());
    }

    /** ABA: a run key released by one run is claimed by the next. A repeated close of the old,
     * already released session must not free the newer run's claim: the claim is removed by its
     * key and its own token, never by the key alone, so a third run under the key stays
     * refused while the second is live. */
    @Test
    public void aRepeatedCloseOfAnOldRunDoesNotFreeANewerRunsClaim() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        EphemeralLoginSession old = open("aba-run", steps);
        old.close();
        assertTrue(old.released());
        EphemeralLoginSession live = open("aba-run", steps);
        old.close();
        old.close();
        assertOpenRefused("aba-run", steps);
        assertEquals("the refused open started nothing", 4, steps.spawned.size());
        assertTrue("the live run is untouched by the old session's retries",
            live.stateReport().contains("relay=listening"));
        live.close();
        EphemeralLoginSession next = open("aba-run", steps);
        next.close();
        assertEquals(6, steps.spawned.size());
    }

    /** A partial start keeps what it could not release. When the manager cannot be spawned
     * and the client's release fails, the exception names the release facts and the retained
     * session holds the client's handle, its peer identity and the run key for a retry - the
     * caller never has to own an ownership it was not given. */
    @Test
    public void aFailedOpenRetainsTheUnreleasedRoleAndItsClaim() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        steps.spawnFailureAt = 1;
        steps.configure = tree -> tree.closeSucceeds = false;
        EphemeralLoginSession.OpenFailure failure = assertOpenFails("open-fail", steps);
        assertTrue(failure.getMessage(), failure.getMessage().contains("manager=not started"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("client=UNCONFIRMED"));
        EphemeralLoginSession retained = failure.retained();
        assertNotNull("an unconfirmed release is retained, not dropped", retained);
        String report = retained.stateReport();
        assertTrue(report, report.contains("clientCleanup=pending"));
        assertTrue(report, report.contains("manager=notStarted"));
        assertTrue(report, report.contains("relay=closed"));
        assertEquals("the client's identity is kept with its tree", 0, steps.peers.get(0).closes);
        assertEquals("the release was attempted", 3, steps.spawned.get(0).closeAttempts.get());
        assertOpenRefused("open-fail", steps);
        assertEquals("the refused open started nothing", 1, steps.spawned.size());
        steps.spawned.get(0).closeSucceeds = true;
        retained.close();
        assertTrue(retained.stateReport(), retained.stateReport().contains("clientCleanup=confirmed"));
        assertEquals(1, steps.peers.get(0).closes);
        assertTrue(retained.released());
        steps.spawnFailureAt = -1;
        EphemeralLoginSession fresh = open("open-fail", steps);
        fresh.close();
    }

    /** When everything that was started is released again, a failed open retains nothing and
     * frees the run key at once: there is nothing left to retry. The manager here was spawned
     * and its identity could not be retained. */
    @Test
    public void aFailedOpenThatReleasedEverythingRetainsNothing() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        steps.retainFailureAt = 1;
        EphemeralLoginSession.OpenFailure failure = assertOpenFails("clean-fail", steps);
        assertTrue(failure.getMessage(), failure.getMessage().contains("manager=stopped"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("client=stopped"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("relay=closed"));
        assertNull(failure.retained());
        assertEquals("the client's identity is released with its tree", 1, steps.peers.get(0).closes);
        steps.retainFailureAt = -1;
        EphemeralLoginSession next = open("clean-fail", steps);
        next.close();
    }

    /** The role pids and the relay port are the run's own answers; a role that was never
     * started has no pid to give, and says so rather than answering another process's. */
    @Test
    public void aRoleThatNeverStartedHasNoPid() throws Exception
    {
        ScriptedSteps steps = new ScriptedSteps();
        steps.spawnFailureAt = 1;
        steps.configure = tree -> tree.closeSucceeds = false;
        EphemeralLoginSession retained = assertOpenFails("no-pid", steps).retained();
        assertNotNull(retained);
        try
        {
            retained.managerPid();
            fail("a role that never started has no pid");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not started"));
        }
        steps.spawned.get(0).closeSucceeds = true;
        retained.close();
    }

    private static EphemeralLoginSession.OpenFailure assertOpenFails(String key, ScriptedSteps steps)
        throws Exception
    {
        try
        {
            open(key, steps);
            fail("open must fail");
            return null;
        }
        catch (EphemeralLoginSession.OpenFailure expected)
        {
            return expected;
        }
    }

    private static void assertOpenRefused(String key, ScriptedSteps steps) throws Exception
    {
        try
        {
            open(key, steps);
            fail("a second run under a live run key must be refused: " + key);
        }
        catch (IOException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("one run per key"));
        }
    }
}
