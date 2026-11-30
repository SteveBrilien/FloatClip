package com.floatclip.linux;
import java.net.*;import java.nio.file.*;import java.nio.file.attribute.PosixFilePermissions;import java.util.*;
public final class LinuxHubChecks{
 static int n;static void yes(boolean v){if(!v)throw new AssertionError("hub check "+n);n++;}
 public static void main(String[]a)throws Exception{Path root=Files.createTempDirectory("fc-hub-");Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));try{
  PrivateState s=new PrivateState(root);byte[] t1=new byte[32],t2=new byte[32];Arrays.fill(t1,(byte)1);Arrays.fill(t2,(byte)2);PeerRegistry r=new PeerRegistry(s);r.put("One",t1,null);r.put("Two",t2,null);
  Fake clip=new Fake();try(LinuxHub hub=new LinuxHub(clip,s,"Hub",new InetSocketAddress(InetAddress.getLoopbackAddress(),0))){yes(hub.peerCount()==2);hub.start();Thread.sleep(150);yes(hub.connectedCount()==0);yes(s.identity().equals(new PrivateState(root).identity()));}
  yes(Files.exists(root.resolve("sync.bin")));System.out.println("PASS Linux hub: "+n+" checks; one stable identity/core for registered peers + bounded listener lifecycle");
 }finally{try(var w=Files.walk(root)){for(Path p:w.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
 static final class Fake implements ClipboardBackend{String value="startup";public String readText(){return value;}public ImageData readImage(){return null;}public void writeText(String v){value=v;}public void writeImage(ImageData i){}}
}
