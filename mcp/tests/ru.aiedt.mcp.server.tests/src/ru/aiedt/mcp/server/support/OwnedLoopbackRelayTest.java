package ru.aiedt.mcp.server.support;

import static org.junit.Assert.*;
import java.net.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class OwnedLoopbackRelayTest
{
    @Test public void refusesEitherUnknownPeerBeforeForwardingServerGreeting() throws Exception
    {
        for (int rejected : new int[] {1, 2})
        {
            AtomicInteger checks = new AtomicInteger();
            try (ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                 OwnedLoopbackRelay relay = new OwnedLoopbackRelay(upstream.getLocalPort(),
                     socket -> checks.incrementAndGet() != rejected,
                     socket -> checks.incrementAndGet() != rejected);
                 Socket caller = new Socket("127.0.0.1", relay.port()))
            {
                caller.setSoTimeout(3000);
                if (rejected == 2) {
                    try (Socket peer = upstream.accept()) { peer.getOutputStream().write(42); }
                }
                assertEquals(-1, caller.getInputStream().read());
                assertEquals(rejected, checks.get());
            }
        }
    }

    @Test public void rechecksBothPeersForEveryConnectionAndBridgesBothDirections() throws Exception
    {
        AtomicInteger checks = new AtomicInteger();
        try (ServerSocket upstream = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
             OwnedLoopbackRelay relay = new OwnedLoopbackRelay(upstream.getLocalPort(),
                 socket -> { checks.incrementAndGet(); return true; },
                 socket -> { checks.incrementAndGet(); return true; }))
        {
            for (int i=0; i<2; i++) {
                try (Socket caller = new Socket("127.0.0.1", relay.port()); Socket peer = upstream.accept()) {
                    caller.setSoTimeout(3000); peer.setSoTimeout(3000);
                    peer.getOutputStream().write(41);
                    assertEquals(41, caller.getInputStream().read());
                    caller.getOutputStream().write(42);
                    assertEquals(42, peer.getInputStream().read());
                }
            }
            assertEquals(4, checks.get());
        }
    }

    @Test public void closeReleasesBlockedAuthorizedSockets() throws Exception
    {
        try (ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             OwnedLoopbackRelay relay = new OwnedLoopbackRelay(upstream.getLocalPort(), socket -> true, socket -> true);
             Socket caller = new Socket("127.0.0.1", relay.port()); Socket peer = upstream.accept()) {
            caller.setSoTimeout(3000); peer.setSoTimeout(3000);
            relay.close();
            assertEquals(-1, caller.getInputStream().read());
            assertEquals(-1, peer.getInputStream().read());
        }
    }

    @Test public void oracleFailureClosesWithoutFallback() throws Exception
    {
        try (ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             OwnedLoopbackRelay relay = new OwnedLoopbackRelay(upstream.getLocalPort(),
                 socket -> { throw new IOException("unknown"); }, socket -> true);
             Socket caller = new Socket("127.0.0.1", relay.port())) {
            caller.setSoTimeout(3000);
            assertEquals(-1, caller.getInputStream().read());
            upstream.setSoTimeout(200);
            try { upstream.accept(); fail("must not connect upstream after ingress refusal"); }
            catch (SocketTimeoutException expected) { }
        }
    }
}
