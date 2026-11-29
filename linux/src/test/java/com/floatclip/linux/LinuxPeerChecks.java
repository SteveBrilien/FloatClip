package com.floatclip.linux;
import com.floatclip.share.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.security.SecureRandom;

public final class LinuxPeerChecks {
    static int checks;
    static void yes(boolean ok){if(!ok)throw new AssertionError("Linux peer check "+checks);checks++;}
    static void await(BooleanSupplier ok)throws Exception{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!ok.getAsBoolean()&&System.nanoTime()<deadline)Thread.sleep(15);yes(ok.getAsBoolean());}
    static final class MemoryClipboard implements ClipboardBackend {volatile String value;volatile int writes;MemoryClipboard(String initial){value=initial;}public String readText(){return value;}public void writeText(String text){value=text;writes++;}}
    static void link(LinuxPeer a,LinuxPeer b,byte[] token,ExecutorService worker)throws Exception {
        try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            var accept=worker.submit(()->{b.attach(DirectTcp.accept(server.accept(),k->k.equals(b.relation())?token:null,2000));return true;});
            a.attach(DirectTcp.connect((InetSocketAddress)server.getLocalSocketAddress(),token,2000));yes(accept.get(3,TimeUnit.SECONDS));
            await(()->a.ready()&&b.ready());
        }
    }
    static long history(Path p)throws Exception{try(var files=Files.list(p)){return files.filter(f->f.getFileName().toString().startsWith("history-")).count();}}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("floatclip-linux-peer-");ExecutorService worker=Executors.newSingleThreadExecutor();
        try{
            PrivateState sa=new PrivateState(root.resolve("a")),sb=new PrivateState(root.resolve("b"));byte[] token=new byte[32];new SecureRandom().nextBytes(token);PrivateState.create(sa.root.resolve("peer.key"),token);PrivateState.create(sb.root.resolve("peer.key"),token);
            UUID aId=sa.identity(),bId=sb.identity();yes(!aId.equals(bId));yes(aId.equals(new PrivateState(sa.root).identity()));
            MemoryClipboard ca=new MemoryClipboard("pre-existing A"),cb=new MemoryClipboard("pre-existing B");
            try(LinuxPeer a=new LinuxPeer(ca,sa,"Linux A");LinuxPeer b=new LinuxPeer(cb,sb,"Linux B")){
                a.sample();b.sample();link(a,b,token,worker);Thread.sleep(150);yes(ca.writes==0&&cb.writes==0);
                ca.value="Linux → Linux 中文 📋";a.sample();await(()->cb.value.equals(ca.value));b.sample();Thread.sleep(150);yes(ca.writes==0&&cb.writes==1);yes(history(sb.root)==1);
                cb.value="return text";b.sample();await(()->ca.value.equals("return text"));a.sample();Thread.sleep(150);yes(cb.writes==1&&ca.writes==1);yes(history(sa.root)==1);
                // Existing v1 protocol keeps latest offline clipboard; full FIFO is not claimed.
                a.disconnect();await(()->!b.connected());ca.value="offline latest";a.sample();link(a,b,token,worker);await(()->cb.value.equals("offline latest"));b.sample();yes(history(sb.root)==2);
                byte[] encrypted=Files.readAllBytes(sa.root.resolve("sync.bin"));yes(!new String(encrypted,java.nio.charset.StandardCharsets.UTF_8).contains("offline latest"));yes(new PrivateState(sa.root).load()!=null);
            }
            yes(sa.identity().equals(aId)&&sb.identity().equals(bId));
        }finally{worker.shutdownNow();try(var walk=Files.walk(root)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
        System.out.println("PASS Linux peers: "+checks+" checks; encrypted direct text round-trip, no startup leak or echo, offline latest, durable encrypted state");
    }
}
