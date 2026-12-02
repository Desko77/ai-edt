package ru.aiedt.mcp.server.support;

import java.io.*;
import java.net.*;
import java.util.Set;
import java.util.concurrent.*;

/** Internal IPv4 loopback transport. Both exact established sockets must pass ownership gates.
 * The gates must bind to retained process identities, not cached destination ports.
 * No protocol bytes or exception messages are logged. Not a public tool or authentication claim.
 */
public final class OwnedLoopbackRelay implements AutoCloseable
{
    @FunctionalInterface public interface PeerGate { boolean permits(Socket established) throws IOException; }
    private final ServerSocket listener;
    private final int destinationPort;
    private final PeerGate ingress;
    private final PeerGate upstream;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newFixedThreadPool(3, task -> {
        Thread thread = new Thread(task, "owned-loopback-relay"); thread.setDaemon(true); return thread;
    });
    private volatile boolean closed;

    public OwnedLoopbackRelay(int destinationPort, PeerGate ingress, PeerGate upstream) throws IOException
    {
        if (destinationPort < 1 || destinationPort > 65535 || ingress == null || upstream == null)
            throw new IllegalArgumentException("A destination port and both ownership gates are required.");
        this.destinationPort = destinationPort; this.ingress = ingress; this.upstream = upstream;
        listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        workers.execute(this::accept);
    }
    public int port() { return listener.getLocalPort(); }
    /** The listener's own closed state, read from the listener itself; the stop request alone is never the answer. */
    public boolean isClosed() { return listener.isClosed(); }
    private void accept()
    {
        while (!closed) {
            try {
                Socket client = listener.accept();
                sockets.add(client);
                bridge(client);
            } catch (IOException | RuntimeException unknown) { /* fail closed, never fallback */ }
        }
    }
    private void bridge(Socket client)
    {
        Socket server = new Socket();
        sockets.add(server);
        try {
            if (closed || !ingress.permits(client)) return;
            server.connect(new InetSocketAddress("127.0.0.1", destinationPort), 2000);
            if (closed || !upstream.permits(server)) return;
            Future<?> reverse = workers.submit(() -> copy(server, client));
            copy(client, server);
            try { reverse.get(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            catch (ExecutionException unknown) { /* no data or diagnostics */ }
        } catch (IOException | RuntimeException unknown) { /* no bytes forwarded on gate failure */ }
        finally { closeSocket(client); closeSocket(server); }
    }
    private static void copy(Socket source, Socket target)
    {
        try {
            source.getInputStream().transferTo(target.getOutputStream());
            target.shutdownOutput();
        } catch (IOException unknown) {
            closeQuietly(source); closeQuietly(target);
        }
    }
    private void closeSocket(Socket socket) { closeQuietly(socket); sockets.remove(socket); }
    private static void closeQuietly(Socket socket) { try { socket.close(); } catch (IOException ignored) { } }
    @Override public void close()
    {
        closed = true;
        try { listener.close(); } catch (IOException ignored) { }
        sockets.forEach(OwnedLoopbackRelay::closeQuietly);
        workers.shutdownNow();
    }
}
