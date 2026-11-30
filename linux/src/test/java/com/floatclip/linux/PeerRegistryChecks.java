package com.floatclip.linux;
import com.floatclip.share.DirectEndpoint;
import java.nio.file.*;import java.nio.file.attribute.PosixFilePermissions;import java.util.*;
public final class PeerRegistryChecks{
 static int checks;static void yes(boolean v){if(!v)throw new AssertionError();checks++;}
 public static void main(String[]a)throws Exception{Path root=Files.createTempDirectory("fc-peers-");Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));try{
  PrivateState state=new PrivateState(root);PeerRegistry r=new PeerRegistry(state);byte[] t1=new byte[32],t2=new byte[32];Arrays.fill(t1,(byte)1);Arrays.fill(t2,(byte)2);
  var ep=DirectEndpoint.parse("p2p|10.7.0.8|24582");String k1=r.put("Windows",t1,ep),k2=r.put("Android",t2,null);yes(r.list().size()==2);yes(r.get(k1).endpoint.encode().equals(ep.encode()));yes(r.get(k2).name.equals("Android"));
  r.endpoint(k2,DirectEndpoint.parse("tailscale|100.64.0.9|24582"));yes(new PeerRegistry(new PrivateState(root)).get(k2).endpoint.label().equals("DIRECT-TAILSCALE"));r.endpoint(k2,null);yes(new PeerRegistry(new PrivateState(root)).get(k2).endpoint==null);
  byte[] disk=Files.readAllBytes(root.resolve("peers.bin"));yes(!new String(disk,java.nio.charset.StandardCharsets.UTF_8).contains("Windows"));yes(!contains(disk,t1));yes(r.remove(k1)&&r.list().size()==1);
  for(int i=3;i<=9;i++){byte[] t=new byte[32];Arrays.fill(t,(byte)i);r.put("Peer "+i,t,null);}yes(r.list().size()==8);byte[] overflow=new byte[32];Arrays.fill(overflow,(byte)10);try{r.put("Overflow",overflow,null);throw new AssertionError();}catch(java.io.IOException expected){checks++;}
  Path legacy=Files.createTempDirectory("fc-legacy-");Files.setPosixFilePermissions(legacy,PosixFilePermissions.fromString("rwx------"));try{PrivateState ls=new PrivateState(legacy);PrivateState.create(legacy.resolve("peer.key"),t1);ls.endpoint(ep);PeerRegistry lr=new PeerRegistry(ls);lr.migrateLegacyIfNeeded();yes(lr.list().size()==1&&lr.list().get(0).endpoint.encode().equals(ep.encode()));}finally{wipe(legacy);}
  System.out.println("PASS peer registry: "+checks+" checks; encrypted multi-peer credentials/endpoints + legacy migration");
 }finally{wipe(root);}}
 static boolean contains(byte[] hay,byte[] needle){outer:for(int i=0;i+needle.length<=hay.length;i++){for(int j=0;j<needle.length;j++)if(hay[i+j]!=needle[j])continue outer;return true;}return false;}
 static void wipe(Path root)throws Exception{try(var w=Files.walk(root)){for(Path p:w.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
}
