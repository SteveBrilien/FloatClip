package com.floatclip.linux;

import com.floatclip.share.*;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Multi-peer Linux clipboard engine. Transport admission happens before attach(). */
final class LinuxPeer implements AutoCloseable {
    private static final Set<java.nio.file.attribute.PosixFilePermission> DIR=PosixFilePermissions.fromString("rwx------");
    private final ClipboardBackend clipboard;private final PrivateState state;private final ClipboardSync engine;private final File cache;
    private final String legacyRelation;
    private final ConcurrentHashMap<String,ShareSession> active=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,UUID> imageSending=new ConcurrentHashMap<>();
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private String lastFingerprint;private boolean initialized;private PendingImage pendingImage;private PendingImage restoredPending;
    private static final class PendingImage {
        final UUID id;final long createdAt;final ClipboardBackend.ImageData data;final String fingerprint;final LinkedHashSet<String> peers;
        PendingImage(UUID id,long createdAt,ClipboardBackend.ImageData data,String fingerprint,Collection<String> peers){this.id=id;this.createdAt=createdAt;this.data=data.copy();this.fingerprint=fingerprint;this.peers=new LinkedHashSet<>(peers);}
    }
    LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name)throws Exception {this(clipboard,state,name,state.token());}
    LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name,byte[] token)throws Exception {this(clipboard,state,name,token==null?null:HexFormat.of().formatHex(TransportCrypto.relation(token)));}
    private LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name,String legacyRelation)throws Exception {
        this.clipboard=clipboard;this.state=state;this.legacyRelation=legacyRelation;
        cache=state.root.resolve("cache").toFile();Files.createDirectories(cache.toPath(),PosixFilePermissions.asFileAttribute(DIR));
        if(!Files.getPosixFilePermissions(cache.toPath(),LinkOption.NOFOLLOW_LINKS).equals(DIR))throw new IOException("Cache directory must be private (0700)");
        PrivateState.PendingImage saved=state.pendingImage();if(saved!=null){ClipboardBackend.ImageData image=new ClipboardBackend.ImageData(saved.png,saved.width,saved.height);restoredPending=new PendingImage(saved.id,saved.createdAt,image,imageFingerprint(image),saved.peers);}
        engine=new ClipboardSync(new ClipboardSync.Device(state.identity(),name,"linux"),state,new ClipboardSync.Events(){
            public void send(String peer,ShareWire.Frame frame){writer.execute(()->{ShareSession link=active.get(peer);try{if(link!=null&&!link.isClosed()&&engine().maySend(peer,frame))link.sendSync(frame);}catch(Exception e){if(link!=null)link.close();}});}
            public void history(ClipboardSync.Entry e)throws Exception{state.history(e);}
            public void apply(ClipboardSync.Entry e){writer.execute(()->{synchronized(LinuxPeer.this){try{if(engine().mayApply(e)){clearPendingImage(true);clipboard.writeText(e.text);lastFingerprint=textFingerprint(e.text);initialized=true;}}catch(Exception ignored){System.err.println("Clipboard apply unavailable");}}});}
        });engine.configure(true,true,true,true);
    }
    static LinuxPeer multi(ClipboardBackend clipboard,PrivateState state,String name)throws Exception{return new LinuxPeer(clipboard,state,name,(String)null);}
    private ClipboardSync engine(){return engine;}
    String relation(){if(legacyRelation==null)throw new IllegalStateException("No single legacy relation");return legacyRelation;}
    boolean ready(){return legacyRelation!=null&&ready(legacyRelation);}
    boolean ready(String relation){return connected(relation)&&engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.receive&&p.send);}
    boolean connected(){return legacyRelation!=null&&connected(legacyRelation);}
    boolean connected(String relation){ShareSession s=active.get(relation);return s!=null&&!s.isClosed();}
    int connectedCount(){return (int)active.values().stream().filter(s->!s.isClosed()).count();}
    Set<String> connectedRelations(){return new LinkedHashSet<>(active.keySet());}
    private static String digest(byte[] value)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}
    private static String textFingerprint(String text)throws Exception{return text==null?"empty":"text:"+digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    private static String imageFingerprint(ClipboardBackend.ImageData image)throws Exception{return "image:"+digest(image.png);}
    private boolean mayReceiveImage(String relation){return engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.enabled&&p.send);}
    private boolean maySendImage(String relation){return engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.enabled&&p.receive);}
    private Set<String> imageRecipients(){LinkedHashSet<String> peers=new LinkedHashSet<>();for(var p:engine.peerViews())if(p.enabled&&p.receive)peers.add(p.key);return peers;}

    void attach(DirectTcp.Link direct)throws Exception {
        final String relation=direct.streams.relationHex;if(relation==null||!relation.matches("[a-f0-9]{64}")){direct.close();throw new IOException("Invalid peer relation");}
        AtomicReference<ShareSession> self=new AtomicReference<>();
        ShareSession session=new ShareSession(direct.streams.input,direct.streams.output,direct,cache,new ShareSession.Events(){
            public void text(UUID id,String text,boolean outgoing){}
            public void offered(ShareWire.Offer offer){try{ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta!=null&&offer.size>=33&&offer.size<=ClipboardImageTransfer.MAX_BYTES&&mayReceiveImage(relation))self.get().accept(offer.id);else self.get().reject(offer.id);}catch(Exception e){self.get().close();}}
            public void progress(UUID id,String name,long done,long total,boolean outgoing){}
            public void file(ShareWire.Offer offer,File local,boolean outgoing){
                synchronized(LinuxPeer.this){
                    try{
                        ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta==null)return;
                        if(outgoing){finishImagePeer(relation,meta.id,true);return;}
                        byte[] bytes=Files.readAllBytes(local.toPath());if(bytes.length!=offer.size||!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),offer.hash))throw new IOException("Clipboard image digest mismatch");
                        ClipboardImageTransfer.validatePng(bytes,meta);engine.invalidateApplications();clearPendingImage(true);ClipboardBackend.ImageData image=new ClipboardBackend.ImageData(bytes,meta.width,meta.height);clipboard.writeImage(image);lastFingerprint=imageFingerprint(image);initialized=true;
                    }catch(Exception e){System.err.println("Clipboard image apply unavailable: "+e.getMessage());}
                    finally{if(!outgoing)try{Files.deleteIfExists(local.toPath());}catch(IOException ignored){}}
                }
            }
            public void notice(String message){}
            // Windows persistent Direct sessions publish their file catalog immediately
            // after HELLO. Linux does not expose shared files yet, but the capability must
            // still be negotiated so clipboard sync is not torn down by that harmless frame.
            public void catalog(byte[] data)throws Exception { if(data==null||data.length<2||data.length>ShareWire.MAX_TEXT)throw new IOException("Invalid file catalog"); }
            public void failure(Exception problem){System.err.println("sync-failure relation="+relation.substring(0,12)+" error="+problem.getClass().getSimpleName()+" message="+(problem.getMessage()==null?"":problem.getMessage()));}
            public void rejected(ShareWire.Offer offer){synchronized(LinuxPeer.this){ClipboardImageTransfer.Meta meta=ClipboardImageTransfer.tryParse(offer.name);if(meta!=null)finishImagePeer(relation,meta.id,true);}}
            public void fileFailed(String message){synchronized(LinuxPeer.this){imageSending.remove(relation);deleteImageTemp(relation);}}
            public void closed(){synchronized(LinuxPeer.this){if(active.remove(relation,self.get())){imageSending.remove(relation);deleteImageTemp(relation);engine.disconnected(relation);}}}
            public void sync(ShareWire.Frame f)throws Exception{if(active.get(relation)==self.get()){System.err.println("sync-frame relation="+relation.substring(0,12)+" type="+f.type+" bytes="+f.data.length);engine.accept(relation,f,System.currentTimeMillis());System.err.println("sync-accepted relation="+relation.substring(0,12)+" type="+f.type);synchronized(LinuxPeer.this){trySendImage(relation);}}}
        },true,true);
        self.set(session);
        synchronized(this){
            ShareSession existing=active.get(relation);
            if(existing!=null&&!existing.isClosed()&&existing.hasActiveFile()){session.close();return;}
            active.put(relation,session);
            // A freshly authenticated connection supersedes an idle/stale session for the
            // same trust relation. This is essential when NAT/BondProxy leaves the old TCP
            // stream half-open while a device has already reconnected on a new route.
            if(existing!=null&&existing!=session)existing.close();
            try{engine.connected(relation);session.start();}catch(Exception e){active.remove(relation,session);session.close();throw e;}
        }
    }
    synchronized void sample()throws Exception {
        ClipboardBackend.ImageData image=clipboard.readImage();String text=image==null?clipboard.readText():null;String fingerprint=image!=null?imageFingerprint(image):textFingerprint(text);
        if(!initialized){
            lastFingerprint=fingerprint;initialized=true;
            if(restoredPending!=null&&image!=null&&Objects.equals(restoredPending.fingerprint,fingerprint)){
                if(restoredPending.peers.isEmpty())restoredPending.peers.addAll(imageRecipients());pendingImage=restoredPending;persistPendingImage();trySendImages();
            } else if(restoredPending!=null)state.pendingImage(null);
            restoredPending=null;return;
        }
        if(Objects.equals(fingerprint,lastFingerprint))return;long now=System.currentTimeMillis();
        if(image!=null){
            clearPendingImage(true);ClipboardImageTransfer.Meta meta=new ClipboardImageTransfer.Meta(UUID.randomUUID(),now,image.width,image.height);ClipboardImageTransfer.validatePng(image.png,meta);engine.copied("",now,true);Set<String> recipients=imageRecipients();
            if(!recipients.isEmpty()){pendingImage=new PendingImage(meta.id,now,image,fingerprint,recipients);persistPendingImage();trySendImages();}
        } else {
            clearPendingImage(true);if(text==null||text.isBlank()||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>ClipboardSync.MAX_BYTES)engine.copied("",now,true);else engine.copied(text,now,false);
        }
        lastFingerprint=fingerprint;
    }
    private void persistPendingImage()throws Exception {PendingImage p=pendingImage;state.pendingImage(p==null?null:new PrivateState.PendingImage(p.id,p.createdAt,p.data.width,p.data.height,p.data.png,p.peers));}
    private File imageTemp(String relation){PendingImage p=pendingImage;return new File(cache,"clipboard-"+(p==null?"none":p.id.toString().replace("-",""))+"-"+relation.substring(0,12)+".png");}
    private void deleteImageTemp(String relation){try{Files.deleteIfExists(imageTemp(relation).toPath());}catch(Exception ignored){}}
    private synchronized void trySendImages()throws Exception {for(String relation:new ArrayList<>(active.keySet()))trySendImage(relation);}
    private synchronized void trySendImage(String relation)throws Exception {
        ShareSession session=active.get(relation);PendingImage pending=pendingImage;if(session==null||session.isClosed()||pending==null||!pending.peers.contains(relation)||imageSending.containsKey(relation)||!maySendImage(relation))return;
        File path=imageTemp(relation);Files.write(path.toPath(),pending.data.png,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE);imageSending.put(relation,pending.id);
        try{session.sendFile(path,ClipboardImageTransfer.name(pending.id,pending.createdAt,pending.data.width,pending.data.height));}
        catch(Exception e){imageSending.remove(relation);deleteImageTemp(relation);throw e;}
    }
    private synchronized void finishImagePeer(String relation,UUID id,boolean drop){
        UUID sent=imageSending.remove(relation);deleteImageTemp(relation);PendingImage pending=pendingImage;if(pending==null||!pending.id.equals(id)||(!drop&&sent==null))return;
        if(pending.peers.remove(relation)){try{if(pending.peers.isEmpty()){pendingImage=null;state.pendingImage(null);}else persistPendingImage();}catch(Exception e){System.err.println("Pending image state unavailable");}}
    }
    private synchronized void clearPendingImage(boolean abort){
        Set<String> inFlight=new LinkedHashSet<>(imageSending.keySet());pendingImage=null;restoredPending=null;imageSending.clear();try{state.pendingImage(null);}catch(Exception ignored){}
        for(String relation:inFlight){deleteImageTemp(relation);if(abort){ShareSession session=active.get(relation);if(session!=null)session.close();}}
    }
    void disconnect(){if(legacyRelation!=null)disconnect(legacyRelation);else disconnectAll();}
    void disconnect(String relation){ShareSession s=active.get(relation);if(s!=null)s.close();}
    synchronized void forget(String relation)throws Exception {
        disconnect(relation);imageSending.remove(relation);deleteImageTemp(relation);if(pendingImage!=null&&pendingImage.peers.remove(relation)){if(pendingImage.peers.isEmpty())pendingImage=null;persistPendingImage();}engine.forget(relation);
    }
    void disconnectAll(){for(ShareSession s:new ArrayList<>(active.values()))s.close();}
    void retry()throws Exception{for(String relation:new ArrayList<>(active.keySet())){engine.retry(relation,System.currentTimeMillis());synchronized(this){trySendImage(relation);}}}
    public void close()throws Exception{disconnectAll();writer.shutdownNow();clipboard.close();}
}
