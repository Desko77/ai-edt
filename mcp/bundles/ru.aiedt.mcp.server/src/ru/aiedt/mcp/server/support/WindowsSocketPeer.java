package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.net.Socket;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;

/** Internal established-socket oracle. Caller must supply a run-owned process and live ownership
 * witness, never a caller-provided PID. Not proof of isolation from direct native-port clients. */
final class WindowsSocketPeer implements OwnedLoopbackRelay.PeerGate, AutoCloseable
{
    interface Kernel extends Library {
        Pointer OpenProcess(int access, boolean inherit, int pid);
        boolean GetProcessTimes(Pointer process, Pointer created, Pointer exited, Pointer kernel, Pointer user);
        int WaitForSingleObject(Pointer process, int timeout);
        boolean CloseHandle(Pointer process);
    }
    interface Tcp extends Library {
        int GetExtendedTcpTable(Pointer table, IntByReference size, boolean ordered, int family, int kind, int reserved);
    }
    private final Kernel kernel;
    private final Tcp tcp;
    private final long pid;
    private final long created;
    private final BooleanSupplier ownership;
    private Pointer handle;
    private WindowsJobContainment containment;
    /** Retains only a process whose native handle belongs to the exact run job. */
    static WindowsSocketPeer retainIn(OwnedProcessContainment owner, ProcessHandle process) throws IOException
    {
        if (!(owner instanceof WindowsJobContainment)) throw new IOException("Native ownership unavailable.");
        WindowsJobContainment job=(WindowsJobContainment)owner;
        WindowsSocketPeer peer=retainOwned(process,job::established);
        peer.containment=job;
        if (!job.ownsRetainedProcess(peer.handle)) { peer.close(); throw new IOException("Process is not owned by this run."); }
        return peer;
    }
    static WindowsSocketPeer retainOwned(ProcessHandle process, BooleanSupplier ownership) throws IOException
    {
        if (!System.getProperty("os.name", "").startsWith("Windows") || process == null || ownership == null
            || !ownership.getAsBoolean() || !process.isAlive()) throw new IOException("Owned process unavailable.");
        Instant launch = process.info().startInstant().orElseThrow(() -> new IOException("Process identity unavailable."));
        Kernel kernel=Native.load("kernel32", Kernel.class);
        Pointer handle=kernel.OpenProcess(0x1000 | 0x00100000, false, (int)process.pid());
        if (handle == null) throw new IOException("Process identity unavailable.");
        try {
            long created=creation(kernel,handle);
            Instant actual=Instant.ofEpochSecond(Math.floorDiv(created,10000000L)-11644473600L,
                Math.floorMod(created,10000000L)*100L);
            // Windows ProcessHandle exposes millisecond precision; retained native FILETIME remains exact.
            if (actual.toEpochMilli()!=launch.toEpochMilli() || !process.isAlive() || !ownership.getAsBoolean())
                throw new IOException("Process identity changed.");
            return new WindowsSocketPeer(kernel,Native.load("iphlpapi",Tcp.class),handle,process.pid(),created,ownership);
        } catch (IOException | RuntimeException failure) { kernel.CloseHandle(handle); throw failure; }
    }
    private WindowsSocketPeer(Kernel kernel,Tcp tcp,Pointer handle,long pid,long created,BooleanSupplier ownership)
    { this.kernel=kernel;this.tcp=tcp;this.handle=handle;this.pid=pid;this.created=created;this.ownership=ownership; }
    private static long creation(Kernel kernel,Pointer handle) throws IOException {
        Memory a=new Memory(8),b=new Memory(8),c=new Memory(8),d=new Memory(8);
        if (!kernel.GetProcessTimes(handle,a,b,c,d)) throw new IOException("Process identity unavailable.");
        return a.getLong(0);
    }
    @Override public synchronized boolean permits(Socket socket)
    {
        try {
            if (handle==null || (containment!=null && !containment.ownsRetainedProcess(handle))
                || !ownership.getAsBoolean() || kernel.WaitForSingleObject(handle,0)!=258
                || creation(kernel,handle)!=created || socket.isClosed() || !socket.isConnected()
                || !socket.getInetAddress().isLoopbackAddress() || !socket.getLocalAddress().isLoopbackAddress()) return false;
            IntByReference size=new IntByReference();
            if(tcp.GetExtendedTcpTable(null,size,false,2,5,0)!=122 || size.getValue()<4 || size.getValue()>16777216) return false;
            Memory table=new Memory(size.getValue());
            if(tcp.GetExtendedTcpTable(table,size,false,2,5,0)!=0) return false;
            int count=table.getInt(0),matches=0;
            if(count<0 || 4L+count*24L>table.size()) return false;
            byte[] remote=socket.getInetAddress().getAddress(), local=socket.getLocalAddress().getAddress();
            if(remote.length!=4 || local.length!=4) return false;
            for(int i=0;i<count;i++) {
                long base=4L+i*24L;
                if(table.getInt(base)!=5 || !java.util.Arrays.equals(table.getByteArray(base+4,4),remote)
                    || !java.util.Arrays.equals(table.getByteArray(base+12,4),local)
                    || port(table.getInt(base+8))!=socket.getPort() || port(table.getInt(base+16))!=socket.getLocalPort()) continue;
                if(Integer.toUnsignedLong(table.getInt(base+20))!=pid) return false;
                matches++;
            }
            return matches==1 && ownership.getAsBoolean() && kernel.WaitForSingleObject(handle,0)==258;
        } catch(IOException | RuntimeException unknown) { return false; }
    }
    private static int port(int value) { return ((value & 255)<<8) | ((value>>>8)&255); }
    @Override public synchronized void close() { if(handle!=null && kernel.CloseHandle(handle)) handle=null; }
}
