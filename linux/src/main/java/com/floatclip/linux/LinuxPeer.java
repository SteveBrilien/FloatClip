package com.floatclip.linux;

import com.floatclip.share.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Trusted Linux peer: text sync plus the existing bounded PNG clipboard-image channel. */
final class LinuxPeer implements AutoCloseable {
    private static final Set<java.nio.file.attribute.PosixFilePermission> DIR=PosixFilePermissions.fromString("rwx------");
    private final ClipboardBackend clipboard;private final PrivateState state;private final ClipboardSync engine;
    private final String relation;private final File cache;
    private final AtomicReference<ShareSession> active=new AtomicReference<>();
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private String lastFingerprint;private boolean initialized;private PendingImage pendingImage;private PendingImage restoredPending;private UUID imageSending;
    private static final class PendingImage {
        final UUID id;final long createdAt;final ClipboardBackend.ImageData data;final String fingerprint;
        PendingImage(UUID id,long createdAt,ClipboardBackend.ImageData data,String fingerprint){this.id=id;this.createdAt=createdAt;this.data=data.copy();this.fingerprint=fingerprint;}
    }
    LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name)throws Exception {this(clipboard,state,name,state.token());}
    LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name,byte[] token)throws Exception {
        if(token==null||token.length!=32)throw new IOException("Trusted peer token must be 32 bytes");
        this.clipboard=clipboard;this.state=state;this.relation=HexFormat.of().formatHex(TransportCrypto.relation(token));
        cache=state.root.resolve("cache").toFile();Files.createDirectories(cache.toPath(),PosixFilePermissions.asFileAttribute(DIR));
        if(!Files.getPosixFilePermissions(cache.toPath(),LinkOption.NOFOLLOW_LINKS).equals(DIR))throw new IOException("Cache directory must be private (0700)");
        PrivateState.PendingImage saved=state.pendingImage();if(saved!=null)restoredPending=new PendingImage(saved.id,saved.createdAt,new ClipboardBackend.ImageData(saved.png,saved.width,saved.height),imageFingerprint(new ClipboardBackend.ImageData(saved.png,saved.width,saved.height)));
        engine=new ClipboardSync(new ClipboardSync.Device(state.identity(),name,"linux"),state,new ClipboardSync.Events(){
            public void send(String peer,ShareWire.Frame frame){writer.execute(()->{ShareSession link=active.get();try{if(link!=null&&!link.isClosed()&&engine().maySend(peer,frame))link.sendSync(frame);}catch(Exception e){if(link!=null)link.close();}});}
            public void history(ClipboardSync.Entry e)throws Exception{state.history(e);}
            public void apply(ClipboardSync.Entry e){writer.execute(()->{synchronized(LinuxPeer.this){try{if(engine().mayApply(e)){clipboard.writeText(e.text);lastFingerprint=textFingerprint(e.text);initialized=true;pendingImage=null;restoredPending=null;state.pendingImage(null);}}catch(Exception ignored){System.err.println("Clipboard apply unavailable");}}});}
        });engine.configure(true,true,true,true);
    }
    private ClipboardSync engine(){return engine;}
    String relation(){return relation;}
    boolean ready(){return connected()&&engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.receive&&p.send);}
    boolean connected(){ShareSession s=active.get();return s!=null&&!s.isClosed();}
    private static String digest(byte[] value)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}
    private static String textFingerprint(String text)throws Exception{return text==null?"empty":"text:"+digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    private static String imageFingerprint(ClipboardBackend.ImageData image)throws Exception{return "image:"+digest(image.png);}
    private boolean mayReceiveImage(){return engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.enabled&&p.send);}
    private boolean maySendImage(){return engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.enabled&&p.receive);}

    void attach(DirectTcp.Link direct)throws Exception {
        if(!relation.equals(direct.streams.relationHex)){direct.close();throw new IOException("Unexpected peer relation");}
        AtomicReference<ShareSession> thisSession=new AtomicReference<>();
        ShareSession session=new ShareSession(direct.streams.input,direct.streams.output,direct,cache,new ShareSession.Events(){
            public void text(UUID id,String text,boolean outgoing){}
            public void offered(ShareWire.Offer offer){
                try{ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta!=null&&offer.size>=33&&offer.size<=ClipboardImageTransfer.MAX_BYTES&&mayReceiveImage())thisSession.get().accept(offer.id);else thisSession.get().reject(offer.id);}catch(Exception e){thisSession.get().close();}
            }
            public void progress(UUID id,String name,long done,long total,boolean outgoing){}
            public void file(ShareWire.Offer offer,File local,boolean outgoing){
                synchronized(LinuxPeer.this){
                    try{
                        ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta==null)return;
                        if(outgoing){if(pendingImage!=null&&pendingImage.id.equals(meta.id)){pendingImage=null;imageSending=null;state.pendingImage(null);}return;}
                        byte[] bytes=Files.readAllBytes(local.toPath());if(bytes.length!=offer.size||!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),offer.hash))throw new IOException("Clipboard image digest mismatch");
                        ClipboardImageTransfer.validatePng(bytes,meta);engine.invalidateApplications();ClipboardBackend.ImageData image=new ClipboardBackend.ImageData(bytes,meta.width,meta.height);clipboard.writeImage(image);lastFingerprint=imageFingerprint(image);initialized=true;pendingImage=null;restoredPending=null;state.pendingImage(null);
                    }catch(Exception e){System.err.println("Clipboard image apply unavailable: "+e.getMessage());}
                    finally{if(!outgoing)try{Files.deleteIfExists(local.toPath());}catch(IOException ignored){}}
                }
            }
            public void notice(String message){}
            public void rejected(ShareWire.Offer offer){synchronized(LinuxPeer.this){ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta!=null&&meta.id.equals(imageSending))imageSending=null;}}
            public void fileFailed(String message){synchronized(LinuxPeer.this){imageSending=null;}}
            public void closed(){synchronized(LinuxPeer.this){if(active.compareAndSet(thisSession.get(),null)){imageSending=null;engine.disconnected(relation);}}}
            public void sync(ShareWire.Frame f)throws Exception{if(active.get()==thisSession.get()){engine.accept(relation,f,System.currentTimeMillis());synchronized(LinuxPeer.this){trySendImage();}}}
        },true,false);
        thisSession.set(session);
        synchronized(this){if(!active.compareAndSet(null,session)){session.close();return;}try{engine.connected(relation);session.start();}catch(Exception e){session.close();throw e;}}
    }
    synchronized void sample()throws Exception {
        ClipboardBackend.ImageData image=clipboard.readImage();String text=image==null?clipboard.readText():null;
        String fingerprint=image!=null?imageFingerprint(image):textFingerprint(text);
        if(!initialized){
            lastFingerprint=fingerprint;initialized=true;
            // Resume only an image that was already queued before restart and is still
            // the actual clipboard head. A changed clipboard cancels stale retry.
            if(restoredPending!=null&&image!=null&&Objects.equals(restoredPending.fingerprint,fingerprint)){pendingImage=restoredPending;trySendImage();}
            else if(restoredPending!=null)state.pendingImage(null);
            restoredPending=null;return;
        } // never publish a new pre-existing clipboard value on daemon startup
        if(Objects.equals(fingerprint,lastFingerprint))return;
        long now=System.currentTimeMillis();
        if(image!=null){
            ClipboardImageTransfer.Meta meta=new ClipboardImageTransfer.Meta(UUID.randomUUID(),now,image.width,image.height);ClipboardImageTransfer.validatePng(image.png,meta);
            engine.copied("",now,true);pendingImage=new PendingImage(meta.id,now,image,fingerprint);state.pendingImage(new PrivateState.PendingImage(meta.id,now,image.width,image.height,image.png));imageSending=null;trySendImage();
        } else {
            pendingImage=null;restoredPending=null;imageSending=null;state.pendingImage(null);
            if(text==null||text.isBlank()||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>ClipboardSync.MAX_BYTES)engine.copied("",now,true);
            else engine.copied(text,now,false);
        }
        lastFingerprint=fingerprint;
    }
    private synchronized void trySendImage()throws Exception {
        ShareSession session=active.get();PendingImage pending=pendingImage;
        if(session==null||session.isClosed()||pending==null||imageSending!=null||!maySendImage())return;
        File path=new File(cache,"clipboard-"+pending.id.toString().replace("-","")+".png");Files.write(path.toPath(),pending.data.png,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE);
        imageSending=pending.id;
        try{session.sendFile(path,ClipboardImageTransfer.name(pending.id,pending.createdAt,pending.data.width,pending.data.height));}
        catch(Exception e){imageSending=null;try{Files.deleteIfExists(path.toPath());}catch(IOException ignored){}throw e;}
    }
    void disconnect(){ShareSession s=active.get();if(s!=null)s.close();}
    void retry()throws Exception{if(connected()){engine.retry(relation,System.currentTimeMillis());synchronized(this){trySendImage();}}}
    public void close()throws Exception{disconnect();writer.shutdownNow();clipboard.close();}
}
