package com.floatclip.linux;

import com.floatclip.share.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public final class MultiPeerChecks {
    static int checks;static void yes(boolean v){if(!v)throw new AssertionError("multi peer check "+checks);checks++;}
    static void await(BooleanSupplier ok)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);while(!ok.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(15);yes(ok.getAsBoolean());}
    static final class MemoryClipboard implements ClipboardBackend {
        volatile String text;volatile ImageData image;volatile int textWrites,imageWrites;
        MemoryClipboard(String value){text=value;}
        public String readText(){return image==null?text:null;}public ImageData readImage(){return image==null?null:image.copy();}
        public void writeText(String value){image=null;text=value;textWrites++;}public void writeImage(ImageData value){text=null;image=value.copy();imageWrites++;}
    }
    static ClipboardBackend.ImageData png(int seed)throws Exception{BufferedImage b=new BufferedImage(7,5,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<5;y++)for(int x=0;x<7;x++)b.setRGB(x,y,0xff000000|((seed+x*37+y*19)&0xffffff));ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(b,"png",out);return new ClipboardBackend.ImageData(out.toByteArray(),7,5);}
    static String relation(byte[] token)throws Exception{return HexFormat.of().formatHex(TransportCrypto.relation(token));}
    static void link(LinuxPeer multi,LinuxPeer remote,byte[] token,ExecutorService pool)throws Exception {
        String relation=relation(token);try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            Future<Boolean> accepted=pool.submit(()->{remote.attach(DirectTcp.accept(server.accept(),k->k.equals(remote.relation())?token:null,2500));return true;});
            multi.attach(DirectTcp.connect((InetSocketAddress)server.getLocalSocketAddress(),token,2500));yes(accepted.get(4,TimeUnit.SECONDS));await(()->multi.ready(relation)&&remote.ready());
        }
    }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("fc-multi-");ExecutorService pool=Executors.newCachedThreadPool();
        try{
            byte[] tb=new byte[32],tc=new byte[32];new SecureRandom().nextBytes(tb);new SecureRandom().nextBytes(tc);String rb=relation(tb),rc=relation(tc);yes(!rb.equals(rc));
            PrivateState sa=new PrivateState(root.resolve("a")),sb=new PrivateState(root.resolve("b")),sc=new PrivateState(root.resolve("c"));PrivateState.create(sb.root.resolve("peer.key"),tb);PrivateState.create(sc.root.resolve("peer.key"),tc);
            MemoryClipboard ca=new MemoryClipboard("startup A"),cb=new MemoryClipboard("startup B"),cc=new MemoryClipboard("startup C");
            try(LinuxPeer a=LinuxPeer.multi(ca,sa,"Linux A");LinuxPeer b=new LinuxPeer(cb,sb,"Linux B");LinuxPeer c=new LinuxPeer(cc,sc,"Linux C")){
                a.sample();b.sample();c.sample();link(a,b,tb,pool);link(a,c,tc,pool);yes(a.connectedCount()==2);
                ca.text="broadcast text 中文";a.sample();await(()->Objects.equals(cb.text,ca.text));await(()->Objects.equals(cc.text,ca.text));yes(cb.textWrites==1&&cc.textWrites==1);
                var first=png(0x123456);ca.text=null;ca.image=first;a.sample();await(()->cb.image!=null&&Arrays.equals(cb.image.png,first.png));await(()->cc.image!=null&&Arrays.equals(cc.image.png,first.png));await(()->!Files.exists(sa.root.resolve("image-pending.bin")));yes(cb.imageWrites==1&&cc.imageWrites==1);
                a.disconnect(rb);await(()->!b.connected());yes(a.connected(rc));
                var offline=png(0x654321);ca.image=offline;a.sample();await(()->cc.image!=null&&Arrays.equals(cc.image.png,offline.png));yes(Files.exists(sa.root.resolve("image-pending.bin")));PrivateState.PendingImage pending=sa.pendingImage();yes(pending!=null&&pending.peers.equals(Set.of(rb)));
                link(a,b,tb,pool);await(()->cb.image!=null&&Arrays.equals(cb.image.png,offline.png));await(()->!Files.exists(sa.root.resolve("image-pending.bin")));yes(a.connectedCount()==2);
            }
            System.out.println("PASS multi-peer Linux: "+checks+" checks; two concurrent peers, text+PNG fanout, offline recipient retry, per-peer ACK completion");
        }finally{pool.shutdownNow();try(var walk=Files.walk(root)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
