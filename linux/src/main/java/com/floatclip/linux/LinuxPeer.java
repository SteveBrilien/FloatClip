package com.floatclip.linux;

import com.floatclip.share.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** One trusted peer, text-only prototype. No first-pair on the network. */
final class LinuxPeer implements AutoCloseable {
    private final ClipboardBackend clipboard;private final PrivateState state;private final ClipboardSync engine;
    private final String relation;private final File cache;
    private final AtomicReference<ShareSession> active=new AtomicReference<>();
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private String last;private boolean initialized;
    LinuxPeer(ClipboardBackend clipboard,PrivateState state,String name)throws Exception {
        this.clipboard=clipboard;this.state=state;this.relation=HexFormat.of().formatHex(TransportCrypto.relation(state.token()));
        cache=state.root.resolve("cache").toFile();
        engine=new ClipboardSync(new ClipboardSync.Device(state.identity(),name,"linux"),state,new ClipboardSync.Events(){
            public void send(String peer,ShareWire.Frame frame){writer.execute(()->{ShareSession link=active.get();try{if(link!=null&&!link.isClosed()&&engine().maySend(peer,frame))link.sendSync(frame);}catch(Exception e){if(link!=null)link.close();}});}
            public void history(ClipboardSync.Entry e)throws Exception{state.history(e);}
            public void apply(ClipboardSync.Entry e){writer.execute(()->{synchronized(LinuxPeer.this){try{if(engine().mayApply(e)){clipboard.writeText(e.text);last=e.text;initialized=true;}}catch(Exception ignored){System.err.println("Clipboard apply unavailable");}}});}
        });engine.configure(true,true,true,true);
    }
    private ClipboardSync engine(){return engine;}
    String relation(){return relation;}
    boolean ready(){return connected()&&engine.peerViews().stream().anyMatch(p->p.key.equals(relation)&&p.receive&&p.send);}
    boolean connected(){ShareSession s=active.get();return s!=null&&!s.isClosed();}
    void attach(DirectTcp.Link direct)throws Exception {
        if(!relation.equals(direct.streams.relationHex)){direct.close();throw new IOException("Unexpected peer relation");}
        AtomicReference<ShareSession> thisSession=new AtomicReference<>();
        ShareSession session=new ShareSession(direct.streams.input,direct.streams.output,direct,cache,new ShareSession.Events(){
            public void text(UUID id,String text,boolean outgoing){}
            public void offered(ShareWire.Offer offer){try{thisSession.get().reject(offer.id);}catch(Exception e){thisSession.get().close();}}
            public void progress(UUID id,String name,long done,long total,boolean outgoing){}
            public void file(ShareWire.Offer offer,File local,boolean outgoing){}
            public void notice(String message){}
            public void closed(){synchronized(LinuxPeer.this){if(active.compareAndSet(thisSession.get(),null))engine.disconnected(relation);}}
            public void sync(ShareWire.Frame f)throws Exception{if(active.get()==thisSession.get())engine.accept(relation,f,System.currentTimeMillis());}
        },true,false);
        thisSession.set(session);
        synchronized(this){if(!active.compareAndSet(null,session)){session.close();return;}try{engine.connected(relation);session.start();}catch(Exception e){session.close();throw e;}}
    }
    synchronized void sample()throws Exception {
        String text=clipboard.readText();
        if(!initialized){last=text;initialized=true;return;} // never publish pre-existing clipboard on daemon startup
        if(Objects.equals(text,last))return;
        if(text==null||text.isBlank()||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>ClipboardSync.MAX_BYTES)engine.copied("",System.currentTimeMillis(),true);
        else engine.copied(text,System.currentTimeMillis(),false);
        last=text;
    }
    void disconnect(){ShareSession s=active.get();if(s!=null)s.close();}
    void retry()throws Exception{if(connected())engine.retry(relation,System.currentTimeMillis());}
    public void close()throws Exception{disconnect();writer.shutdownNow();clipboard.close();}
}
