package com.floatclip.linux;
import com.floatclip.share.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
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
    static final class MemoryClipboard implements ClipboardBackend {
        volatile String value;volatile ImageData image;volatile int textWrites,imageWrites;
        MemoryClipboard(String initial){value=initial;}
        public String readText(){return image==null?value:null;} public ImageData readImage(){return image==null?null:image.copy();}
        public void writeText(String text){image=null;value=text;textWrites++;}
        public void writeImage(ImageData next){value=null;image=next.copy();imageWrites++;}
    }
    static ClipboardBackend.ImageData png(int argb)throws Exception {
        BufferedImage image=new BufferedImage(8,6,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<6;y++)for(int x=0;x<8;x++)image.setRGB(x,y,argb^((x*31+y*17)&0xff));ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return new ClipboardBackend.ImageData(out.toByteArray(),8,6);
    }
    static void link(LinuxPeer a,LinuxPeer b,byte[] token,ExecutorService worker)throws Exception {
        try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            var accept=worker.submit(()->{b.attach(DirectTcp.accept(server.accept(),k->k.equals(b.relation())?token:null,2000));return true;});
            a.attach(DirectTcp.connect((InetSocketAddress)server.getLocalSocketAddress(),token,2000));yes(accept.get(3,TimeUnit.SECONDS));await(()->a.ready()&&b.ready());
        }
    }
    static long history(Path p)throws Exception{try(var files=Files.list(p)){return files.filter(f->f.getFileName().toString().startsWith("history-")).count();}}
    static boolean contains(byte[] haystack,byte[] needle){outer:for(int i=0;i+needle.length<=haystack.length;i++){for(int j=0;j<needle.length;j++)if(haystack[i+j]!=needle[j])continue outer;return true;}return false;}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("floatclip-linux-peer-");ExecutorService worker=Executors.newSingleThreadExecutor();
        try{
            PrivateState sa=new PrivateState(root.resolve("a")),sb=new PrivateState(root.resolve("b"));byte[] token=new byte[32];new SecureRandom().nextBytes(token);PrivateState.create(sa.root.resolve("peer.key"),token);PrivateState.create(sb.root.resolve("peer.key"),token);
            UUID aId=sa.identity(),bId=sb.identity();yes(!aId.equals(bId));yes(aId.equals(new PrivateState(sa.root).identity()));
            MemoryClipboard ca=new MemoryClipboard("pre-existing A"),cb=new MemoryClipboard("pre-existing B");
            try(LinuxPeer a=new LinuxPeer(ca,sa,"Linux A");LinuxPeer b=new LinuxPeer(cb,sb,"Linux B")){
                a.sample();b.sample();link(a,b,token,worker);Thread.sleep(150);yes(ca.textWrites==0&&cb.textWrites==0&&ca.imageWrites==0&&cb.imageWrites==0);
                // A second authenticated path must replace an idle stale session instead of
                // being rejected forever by a half-open NAT/proxy stream.
                link(a,b,token,worker);await(()->a.ready()&&b.ready());yes(a.connectedCount()==1&&b.connectedCount()==1);
                ca.value="Linux → Linux 中文 📋";a.sample();await(()->Objects.equals(cb.value,ca.value));b.sample();Thread.sleep(150);yes(ca.textWrites==0&&cb.textWrites==1);yes(history(sb.root)==1);var receivedRows=sb.historyRows();yes(receivedRows.size()==1&&receivedRows.get(0).sourceName.equals("Linux A"));yes(receivedRows.get(0).text.equals(ca.value)&&receivedRows.get(0).sourcePlatform.equals("linux"));
                cb.value="return text";b.sample();await(()->Objects.equals(ca.value,"return text"));a.sample();Thread.sleep(150);yes(cb.textWrites==1&&ca.textWrites==1);yes(history(sa.root)==1);
                ClipboardBackend.ImageData image=png(0xff336699);ca.image=image;ca.value=null;a.sample();await(()->cb.image!=null&&Arrays.equals(cb.image.png,image.png));yes(cb.imageWrites==1&&cb.textWrites==1);b.sample();Thread.sleep(120);yes(ca.imageWrites==0); // remote apply does not echo
                ClipboardBackend.ImageData reply=png(0xff884422);cb.image=reply;cb.value=null;b.sample();await(()->ca.image!=null&&Arrays.equals(ca.image.png,reply.png));yes(ca.imageWrites==1);a.sample();
                a.disconnect();await(()->!b.connected());ca.value=null;ca.image=png(0xff118855);a.sample();link(a,b,token,worker);await(()->cb.image!=null&&Arrays.equals(cb.image.png,ca.image.png));yes(cb.imageWrites==2); // latest offline image retries
                a.disconnect();await(()->!b.connected());
                ca.image=png(0xffaa2255);a.sample();yes(Files.exists(sa.root.resolve("image-pending.bin")));byte[] pendingEncrypted=Files.readAllBytes(sa.root.resolve("image-pending.bin"));yes(!contains(pendingEncrypted,ca.image.png));
                a.close();
                try(LinuxPeer restarted=new LinuxPeer(ca,sa,"Linux A")){
                    restarted.sample();link(restarted,b,token,worker);await(()->cb.image!=null&&Arrays.equals(cb.image.png,ca.image.png));await(()->!Files.exists(sa.root.resolve("image-pending.bin")));yes(true);
                    restarted.disconnect();await(()->!b.connected());
                    // Startup never queues the current image as a new event. Changing it after
                    // initialization does queue it; changing again while down cancels stale retry.
                    ca.image=png(0xff335577);restarted.sample();yes(Files.exists(sa.root.resolve("image-pending.bin")));
                }
                ca.image=png(0xff557799);
                try(LinuxPeer resumed=new LinuxPeer(ca,sa,"Linux A")){
                    resumed.sample();yes(!Files.exists(sa.root.resolve("image-pending.bin")));
                    ca.image=null;ca.value="offline latest";resumed.sample();link(resumed,b,token,worker);await(()->Objects.equals(cb.value,"offline latest"));b.sample();yes(history(sb.root)==2);
                    byte[] encrypted=Files.readAllBytes(sa.root.resolve("sync.bin"));yes(!new String(encrypted,java.nio.charset.StandardCharsets.UTF_8).contains("offline latest"));yes(new PrivateState(sa.root).load()!=null);
                }
            }
            yes(sa.identity().equals(aId)&&sb.identity().equals(bId));
        }finally{worker.shutdownNow();try(var walk=Files.walk(root)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
        System.out.println("PASS Linux peers: "+checks+" checks; encrypted text+PNG round-trip, no startup leak/echo, offline latest, durable encrypted state");
    }
}
