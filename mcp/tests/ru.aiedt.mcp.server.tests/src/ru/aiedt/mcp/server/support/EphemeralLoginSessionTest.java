/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assume;
import org.junit.Test;

/**
 * One run key over two separately owned role processes.
 * <p>
 * The role doubles are plain Java processes this test spawns under its own job containment, so
 * the test proves the transport and ownership contract only: no 1C client, no infobase, no
 * Vanessa artifact is started and no credential is involved. The doubles behave like the real
 * roles would on the loopback: the client double listens on the native port, the manager double
 * connects through the relay port and waits for the echo the client double returns.
 * </p>
 * <p>
 * {@code running} of a process is never read as the role being ready: the manager's readiness
 * is proven separately by the echoed byte it reports, while the containment only answers
 * running. A foreign socket is only proven rejected while both owned roles are still alive and
 * the relay is listening, so an end-of-stream after the roles left cannot pose as a gate.
 * </p>
 * <p>
 * The serving doubles of the cleanup and refusal scenarios hold the line across whatever the
 * relay answers: a refused or dropped connection is followed by the next attempt from the same
 * owned process, and a real byte is echoed before the line is held. The tests wait for that
 * echo, which the manager double reports in a file, because the relay's gate flags are set
 * before any byte moves. The doubles never exit on their own, so the release under test is the
 * owned one. The refusal scenario scripts the relay's refusals on purpose, which proves the
 * retry contract without load.
 * </p>
 */
public class EphemeralLoginSessionTest
{
    /** Only the session's own adapter version is admitted; any other is refused. */
    @Test
    public void rejectsUnknownAdapterVersion()
    {
        assertNull(EphemeralLoginSession.adapterVersionRefusal(EphemeralLoginSession.ADAPTER_VERSION));
        assertNotNull(EphemeralLoginSession.adapterVersionRefusal("0.9"));
        assertNotNull(EphemeralLoginSession.adapterVersionRefusal(null));
    }

    /** A socket from any other process - this JVM - is closed before a byte is forwarded,
     * while both owned roles are still running and the relay is listening, and before the
     * manager's own connection has bridged (the relay's serial accept is busy with an active
     * bridge, so the gate is proven on a listener that is actually free to accept). */
    @Test
    public void rejectsForeignIngressWhileBothOwnedRolesAreAlive() throws Exception
    {
        assumeWindows();
        int nativePort = reserveLoopbackPort();
        Path managerSource = javaSource("ManagerDelayed", MANAGER_DELAYED);
        try (EphemeralLoginSession session = EphemeralLoginSession.open("ingress-run",
            List.of(javaExe(), javaSource("ClientEchoServer", CLIENT_ECHO_SERVER).toString(),
                String.valueOf(nativePort)),
            nativePort,
            relayPort -> List.of(javaExe(), managerSource.toString(), String.valueOf(relayPort))))
        {
            // Wait for both roles to be alive under their containments; the manager delays
            // its own connection, so no bridge exists yet and the accept path is free.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!session.stateReport().contains("manager=running")
                || !session.stateReport().contains("client=running")
                || !session.stateReport().contains("relay=listening"))
            {
                if (System.nanoTime() > deadline)
                {
                    fail("roles not alive before the foreign probe: " + session.stateReport());
                }
                Thread.sleep(100);
            }
            String before = session.stateReport();
            assertTrue("both roles must be alive before the foreign probe: " + before,
                before.contains("manager=running") && before.contains("client=running"));
            try (Socket foreign = new Socket("127.0.0.1", session.relayPort()))
            {
                foreign.setSoTimeout(5000);
                assertEquals("a foreign socket must be closed before a byte moves",
                    -1, foreign.getInputStream().read());
            }
            String after = session.stateReport();
            assertTrue("the refusal must come from the gate, not from the roles leaving: " + after,
                after.contains("manager=running") && after.contains("client=running"));
        }
    }

    /** The relay bridges the two owned roles and the manager's readiness is proven by the echo
     * it reports, not by its process running. */
    @Test
    public void bridgesSeparateOwnedRolesAndProvesManagerReadinessByEcho() throws Exception
    {
        assumeWindows();
        int nativePort = reserveLoopbackPort();
        Path marker = Files.createTempFile("ephemeral-bridge-", ".txt");
        Path managerSource = javaSource("ManagerDouble", MANAGER_DOUBLE);
        try (EphemeralLoginSession session = EphemeralLoginSession.open("bridge-run",
            List.of(javaExe(), javaSource("ClientDouble", CLIENT_DOUBLE).toString(),
                String.valueOf(nativePort)),
            nativePort,
            relayPort -> List.of(javaExe(), managerSource.toString(),
                String.valueOf(relayPort), marker.toString())))
        {
            assertEquals("bridge-run", session.runKey());
            awaitOwnedRolesBridged(session);
            assertTrue("the relay must bridge both owned roles: " + Files.readString(marker),
                "bridged".equals(Files.readString(marker).trim()));
            // The manager proved ready by the echo; right after it, the roles are still running
            // under their containments, and later they stop on their own.
            String whileAlive = session.stateReport();
            assertTrue(whileAlive, whileAlive.contains("manager=running")
                || whileAlive.contains("manager=stopped"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
            while (session.stateReport().contains("running"))
            {
                if (System.nanoTime() > deadline)
                {
                    fail("roles did not stop on their own: " + session.stateReport());
                }
                Thread.sleep(200);
            }
            String report = session.stateReport();
            assertTrue(report, report.contains("manager=stopped"));
            assertTrue(report, report.contains("client=stopped"));
            assertTrue(report, report.contains("bridge-run"));
        }
    }

    /** close() confirms the native cleanup of both owned trees and stops the relay; the report
     * carries the confirmations and the roles' processes are gone. The exchange is proven by
     * the echo the manager double reports, not by the relay's gate flags, and both roles are
     * checked alive right before the close: the release under test is the owned one. */
    @Test
    public void closeConfirmsNativeCleanupOfBothRolesAndStopsTheRelay() throws Exception
    {
        assumeWindows();
        int nativePort = reserveLoopbackPort();
        Path marker = Files.createTempFile("ephemeral-echo-", ".txt");
        Path managerSource = javaSource("ManagerEchoLoop", MANAGER_ECHO_LOOP);
        EphemeralLoginSession session = EphemeralLoginSession.open("close-run",
            List.of(javaExe(), javaSource("ClientEchoServer", CLIENT_ECHO_SERVER).toString(),
                String.valueOf(nativePort)),
            nativePort,
            relayPort -> List.of(javaExe(), managerSource.toString(), String.valueOf(relayPort),
                marker.toString()));
        try
        {
            awaitEchoMarker(marker);
            assertTrue("the exchange went through both ownership gates: " + session.stateReport(),
                session.rolesBridged());
            long managerPid = session.managerPid();
            long clientPid = session.clientPid();
            assertBothRolesAlive(session, managerPid, clientPid);
            int relayPort = session.relayPort();
            session.close();
            String report = session.stateReport();
            assertTrue(report, report.contains("manager=stopped"));
            assertTrue(report, report.contains("client=stopped"));
            assertTrue("both cleanups must be confirmed, not assumed: " + report,
                report.contains("managerCleanup=confirmed"));
            assertTrue(report, report.contains("clientCleanup=confirmed"));
            assertTrue(report, report.contains("relay=closed"));
            assertTrue("both owned trees must be dead after close",
                awaitProcessExit(managerPid, 10) && awaitProcessExit(clientPid, 10));
            assertTrue("the relay must no longer accept connections",
                relayPortRefuses(relayPort));
        }
        finally
        {
            session.close();
            Files.deleteIfExists(marker);
        }
    }

    /** A role that retries its connection is served after the relay's refusal. The ingress
     * gate is wrapped so the first connections are refused on purpose - the native ownership
     * checks behind it stay exactly as they are - and the two owned doubles, the same two
     * processes throughout, exchange a byte anyway. The exchange is proven by the echo the
     * manager double reports, never by the gate flags alone. This is the contract the cleanup
     * scenario rests on when a gate answers late under load, proven here without load: a
     * refusal must not leave a role unbridged. */
    @Test
    public void ownedDoublesBridgeAfterTheRelaysFirstRefusals() throws Exception
    {
        assumeWindows();
        int nativePort = reserveLoopbackPort();
        Path marker = Files.createTempFile("ephemeral-echo-refusal-", ".txt");
        Path clientSource = javaSource("ClientEchoServer", CLIENT_ECHO_SERVER);
        Path managerSource = javaSource("ManagerEchoLoop", MANAGER_ECHO_LOOP);
        AtomicInteger refusals = new AtomicInteger(3);
        EphemeralLoginSession.Steps scripted = new EphemeralLoginSession.Steps()
        {
            @Override
            public OwnedProcessContainment spawn(List<String> command) throws IOException,
                ContainmentUnavailableException
            {
                return OwnedProcessContainments.spawn(command, null);
            }

            @Override
            public EphemeralLoginSession.RetainedPeer retainPeer(OwnedProcessContainment tree,
                long pid) throws IOException
            {
                return retain(tree, pid);
            }

            @Override
            public OwnedLoopbackRelay relay(int port, OwnedLoopbackRelay.PeerGate ingress,
                OwnedLoopbackRelay.PeerGate upstream) throws IOException
            {
                return new OwnedLoopbackRelay(port, socket -> {
                    if (refusals.getAndDecrement() > 0)
                    {
                        return false;
                    }
                    return ingress.permits(socket);
                }, upstream);
            }
        };
        try (EphemeralLoginSession session = EphemeralLoginSession.open("refusal-run",
            List.of(javaExe(), clientSource.toString(), String.valueOf(nativePort)), nativePort,
            relayPort -> List.of(javaExe(), managerSource.toString(), String.valueOf(relayPort),
                marker.toString()),
            scripted))
        {
            awaitEchoMarker(marker);
            assertTrue("every scripted refusal was consumed before the exchange",
                refusals.get() < 0);
            assertTrue("the exchange went through the real ownership gates: "
                + session.stateReport(), session.rolesBridged());
            assertBothRolesAlive(session, session.managerPid(), session.clientPid());
        }
        finally
        {
            Files.deleteIfExists(marker);
        }
    }

    /** Listens on the port named in its first argument, echoes one byte back, and stays a
     * moment so the report can still see the role running after the echo. */
    private static final String CLIENT_DOUBLE =
        "import java.net.*;import java.io.*;"
        + "class ClientDouble{public static void main(String[] a) throws Exception{"
        + "try(ServerSocket s=new ServerSocket(Integer.parseInt(a[0]),2,"
        + "InetAddress.getByName(\"127.0.0.1\"))){"
        + "try(Socket p=s.accept()){p.setSoTimeout(15000);"
        + "int in=p.getInputStream().read();p.getOutputStream().write(in);"
        + "Thread.sleep(2000);}}}}";

    /** Connects to the port named in its first argument until it answers, sends one byte,
     * waits for the echo, writes the outcome to the file named in its second argument and
     * stays a moment so the report can still see the role running after the echo. */
    private static final String MANAGER_DOUBLE =
        "import java.net.*;import java.io.*;import java.nio.file.*;"
        + "class ManagerDouble{public static void main(String[] a) throws Exception{"
        + "int port=Integer.parseInt(a[0]);Path marker=Paths.get(a[1]);"
        + "for(int i=0;i<160;i++){"
        + "try(Socket s=new Socket(\"127.0.0.1\",port)){s.setSoTimeout(15000);"
        + "s.getOutputStream().write(7);int echo=s.getInputStream().read();"
        + "Files.writeString(marker,echo==7?\"bridged\":\"wrong-echo\");"
        + "Thread.sleep(2000);return;}"
        + "catch(IOException e){Thread.sleep(250);}}"
        + "Files.writeString(marker,\"no-connection\");}}";

    /** Listens on the port named in its first argument and serves every connection the relay
     * brings until killed: one byte read, one byte echoed, then the line is held until the
     * relay closes it. A connection the relay drops is followed by the next one, served by
     * the same owned process - the cleanup scenario rests on a real exchange, never on a bare
     * accept that notices nothing. */
    private static final String CLIENT_ECHO_SERVER =
        "import java.net.*;import java.io.*;"
        + "class ClientEchoServer{public static void main(String[] a) throws Exception{"
        + "try(ServerSocket s=new ServerSocket(Integer.parseInt(a[0]),8,"
        + "InetAddress.getByName(\"127.0.0.1\"))){"
        + "while(true){try(Socket p=s.accept()){p.setSoTimeout(60000);"
        + "int in=p.getInputStream().read();"
        + "if(in>=0){p.getOutputStream().write(in);p.getOutputStream().flush();"
        + "while(p.getInputStream().read()>=0){}}"
        + "}catch(IOException dropped){}}}}}";

    /** Connects to the port named in its first argument and stays the same owned process
     * whatever the relay answers: a refused or dropped connection is followed by the next
     * attempt, and a byte is echoed once a connection holds. The echo is written to the file
     * named in the second argument, so a test can wait for the exchange itself - the relay's
     * gate flags are set before any byte moves. Then the line is read until the relay closes
     * it and reconnected after that. It never exits on its own before the run is closed: only
     * the owned release ends it. */
    private static final String MANAGER_ECHO_LOOP =
        "import java.net.*;import java.io.*;import java.nio.file.*;"
        + "class ManagerEchoLoop{public static void main(String[] a) throws Exception{"
        + "int port=Integer.parseInt(a[0]);Path marker=Paths.get(a[1]);"
        + "for(int i=0;i<600;i++){"
        + "try(Socket s=new Socket(\"127.0.0.1\",port)){s.setSoTimeout(60000);"
        + "s.getOutputStream().write(7);s.getOutputStream().flush();"
        + "int echo=s.getInputStream().read();"
        + "if(echo==7){Files.writeString(marker,\"echoed\");"
        + "while(s.getInputStream().read()>=0){"
        + "s.getOutputStream().write(7);s.getOutputStream().flush();}}}"
        + "catch(IOException dropped){}"
        + "Thread.sleep(250);}}}";

    /** Sleeps twenty seconds first, then connects and stays: the foreign-ingress test needs
     * live roles with no bridge yet, because the relay's serial accept is busy while an
     * authorized bridge is active. */
    private static final String MANAGER_DELAYED =
        "import java.net.*;"
        + "class ManagerDelayed{public static void main(String[] a) throws Exception{"
        + "int port=Integer.parseInt(a[0]);Thread.sleep(20000);"
        + "for(int i=0;i<160;i++){"
        + "try(Socket s=new Socket(\"127.0.0.1\",port)){s.setSoTimeout(90000);"
        + "Thread.sleep(90000);return;}"
        + "catch(Exception e){Thread.sleep(250);}}}}";

    /** The manager proves it reached the client through the relay by reporting readiness
     * through its own channel; this waits for the roles to be bridged by the report. */
    private static void awaitOwnedRolesBridged(EphemeralLoginSession session) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline)
        {
            if (session.rolesBridged())
            {
                return;
            }
            Thread.sleep(200);
        }
        fail("the owned roles did not bridge through the relay: " + session.stateReport());
    }

    /** Waits, within the same deadline, for the echo the manager double reports. The relay's
     * gate flags are set before any byte moves, so the marker - not the flags - is what proves
     * the exchange the cleanup scenario rests on. */
    private static void awaitEchoMarker(Path marker) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline)
        {
            if (Files.isReadable(marker) && Files.size(marker) > 0L
                && "echoed".equals(Files.readString(marker).trim()))
            {
                return;
            }
            Thread.sleep(200);
        }
        fail("the owned roles did not exchange a byte through the relay within the deadline: "
            + marker);
    }

    /** Both roles are still their own live processes and say so from their containments. */
    private static void assertBothRolesAlive(EphemeralLoginSession session, long managerPid,
        long clientPid)
    {
        String report = session.stateReport();
        assertTrue("both roles must be running right before the close: " + report,
            report.contains("manager=running") && report.contains("client=running"));
        assertTrue("the manager root must still be alive: " + managerPid,
            ProcessHandle.of(managerPid).map(ProcessHandle::isAlive).orElse(false));
        assertTrue("the client root must still be alive: " + clientPid,
            ProcessHandle.of(clientPid).map(ProcessHandle::isAlive).orElse(false));
    }

    private static boolean relayPortRefuses(int port)
    {
        try (Socket probe = new Socket())
        {
            probe.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1000);
            return false;
        }
        catch (IOException refused)
        {
            return true;
        }
    }

    private static void assumeWindows()
    {
        Assume.assumeTrue(System.getProperty("os.name", "").startsWith("Windows"));
    }

    /** The production retention, as the session's seam takes it: the native identity behind
     * the two things the session does with it. Nothing here is weakened for the test. */
    private static EphemeralLoginSession.RetainedPeer retain(OwnedProcessContainment tree,
        long pid) throws IOException
    {
        WindowsSocketPeer peer = WindowsSocketPeer.retainIn(tree, ProcessHandle.of(pid)
            .orElseThrow(() -> new IOException("The role's process identity is unavailable.")));
        return new EphemeralLoginSession.RetainedPeer()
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

    private static int reserveLoopbackPort() throws IOException
    {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        {
            return probe.getLocalPort();
        }
    }

    private static String javaExe()
    {
        return System.getProperty("java.home") + "/bin/java.exe";
    }

    private static Path javaSource(String className, String source) throws IOException
    {
        Path dir = Files.createTempDirectory("ephemeral-" + className.toLowerCase() + "-");
        Path file = dir.resolve(className + ".java");
        Files.writeString(file, source);
        return file;
    }

    private static boolean awaitProcessExit(long pid, int seconds) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline)
        {
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (!alive)
            {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }
}
