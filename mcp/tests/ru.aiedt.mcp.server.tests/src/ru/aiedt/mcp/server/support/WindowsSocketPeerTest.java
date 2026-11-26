package ru.aiedt.mcp.server.support;
import static org.junit.Assert.*;
import java.net.*;
import org.junit.Test;
import org.junit.Assume;
public class WindowsSocketPeerTest {
 public static void main(String[] args) throws Exception {
  try(ServerSocket server=new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))) {
   System.out.println(server.getLocalPort()); System.out.flush();
   for(int i=0;i<2;i++) try(Socket socket=server.accept()) { socket.getInputStream().read(); }
  }
 }
 @Test public void separateOwnedChildAndReconnectRejectCurrentProcessIdentity() throws Exception {
  Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
   java.nio.file.Path source=java.nio.file.Files.createTempDirectory("relay-child-").resolve("SocketChild.java");
   java.nio.file.Files.writeString(source,"import java.net.*; class SocketChild { public static void main(String[] a) throws Exception { try(ServerSocket s=new ServerSocket(0,2,InetAddress.getByName(\"127.0.0.1\"))){ System.out.println(s.getLocalPort()); System.out.flush(); for(int i=0;i<2;i++) try(Socket p=s.accept()){p.getInputStream().read();} } } }");
   Process child=new ProcessBuilder(System.getProperty("java.home")+"/bin/java.exe",source.toString()).start();
  try {
   int port=Integer.parseInt(new java.io.BufferedReader(new java.io.InputStreamReader(child.getInputStream())).readLine());
   try(WindowsSocketPeer owned=WindowsSocketPeer.retainOwned(child.toHandle(),()->child.isAlive());
       WindowsSocketPeer wrong=WindowsSocketPeer.retainOwned(ProcessHandle.current(),()->true)) {
    for(int i=0;i<2;i++) try(Socket socket=new Socket("127.0.0.1",port)) {
     assertTrue(owned.permits(socket)); assertFalse(wrong.permits(socket));
    }
   }
  } finally { child.destroy(); assertTrue(child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)); }
 }

 @Test public void establishedPeerMatchesRetainedProcessAndRejectsOtherIdentity() throws Exception {
  Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
  try (ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
       Socket caller=new Socket("127.0.0.1",server.getLocalPort()); Socket peer=server.accept();
       WindowsSocketPeer own=WindowsSocketPeer.retainOwned(ProcessHandle.current(), () -> true)) {
   assertTrue(own.permits(caller));
   assertTrue(own.permits(peer));
   own.close();
   assertFalse(own.permits(caller));
  }
 }
}
