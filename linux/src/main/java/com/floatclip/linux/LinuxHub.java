package com.floatclip.linux;

import com.floatclip.share.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One clipboard/sync core with multiple authenticated direct sessions. */
final class LinuxHub implements AutoCloseable {
    private final PrivateState state;private final PeerRegistry registry;private final LinuxPeer peer;private final InetSocketAddress bind;
    private final ScheduledExecutorService scheduler=Executors.newScheduledThreadPool(2);
    private final ExecutorService io=Executors.newCachedThreadPool();private final Set<String> connecting=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String,Integer> failures=new ConcurrentHashMap<>();private final ConcurrentHashMap<String,Long> retryAt=new ConcurrentHashMap<>();
    private final AtomicBoolean closed=new AtomicBoolean();private volatile ServerSocket server;
    LinuxHub(ClipboardBackend clipboard,PrivateState state,String name,InetSocketAddress bind)throws Exception {
        this.state=state;this.registry=new PeerRegistry(state);this.peer=LinuxPeer.multi(clipboard,state,name);this.bind=bind;registry.migrateLegacyIfNeeded();
    }
    void start()throws Exception {
        if(closed.get())throw new IllegalStateException("Hub closed");
        server=new ServerSocket();server.setReuseAddress(true);server.bind(bind,16);server.setSoTimeout(1000);
        io.execute(this::acceptLoop);
        scheduler.scheduleWithFixedDelay(()->{try{peer.sample();}catch(Exception ignored){}},0,100,TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(()->{try{reconcile();peer.retry();}catch(Exception ignored){}},0,1,TimeUnit.SECONDS);
    }
    int peerCount()throws Exception{return registry.list().size();}
    int connectedCount(){return peer.connectedCount();}
    private void acceptLoop(){
        while(!closed.get())try{
            Socket socket=server.accept();io.execute(()->admit(socket));
        }catch(SocketTimeoutException ignored){}catch(SocketException e){if(!closed.get())System.err.println("FloatClip listen unavailable: "+e.getMessage());break;}catch(Exception e){if(!closed.get())System.err.println("FloatClip accept unavailable: "+e.getMessage());}
    }
    private void admit(Socket socket){
        try{
            DirectTcp.Link link=DirectTcp.accept(socket,relation->{PeerRegistry.Peer p=registry.get(relation);return p==null?null:p.token;},2500);
            String relation=link.streams.relationHex;PeerRegistry.Peer config=registry.get(relation);if(config==null){link.close();return;}
            peer.attach(link);failures.remove(relation);retryAt.remove(relation);System.out.println("peer="+config.name+" path=DIRECT-INBOUND endpoint="+link.endpoint+" authenticated_handshake_ms="+link.handshakeMillis);
        }catch(Exception e){try{socket.close();}catch(IOException ignored){}}
    }
    private void reconcile()throws Exception {
        if(closed.get())return;List<PeerRegistry.Peer> peers=registry.list();Map<String,PeerRegistry.Peer> desired=new LinkedHashMap<>();for(PeerRegistry.Peer p:peers)desired.put(p.relation,p);
        for(String relation:peer.connectedRelations())if(!desired.containsKey(relation))try{peer.forget(relation);}catch(Exception ignored){}
        long now=System.currentTimeMillis();for(PeerRegistry.Peer config:peers){
            if(config.endpoint==null||peer.connected(config.relation)||connecting.contains(config.relation)||now<retryAt.getOrDefault(config.relation,0L))continue;
            if(connecting.add(config.relation))io.execute(()->connect(config,peers.size()));
        }
    }
    private EndpointProvider provider(PeerRegistry.Peer config,int peerCount){
        String dir=System.getenv("FLOATCLIP_ENDPOINT_DIR");if(dir!=null&&!dir.isBlank())return EndpointProvider.file(Path.of(dir).resolve(config.relation+".endpoint"),config.endpoint);
        String single=System.getenv("FLOATCLIP_ENDPOINT_FILE");if(peerCount==1&&single!=null&&!single.isBlank())return EndpointProvider.file(Path.of(single),config.endpoint);
        return EndpointProvider.staticEndpoint(config.endpoint);
    }
    private void connect(PeerRegistry.Peer initial,int peerCount){
        try{
            PeerRegistry.Peer latest=registry.get(initial.relation);if(latest==null||latest.endpoint==null||peer.connected(initial.relation))return;
            EndpointProvider routes=provider(latest,peerCount);DirectEndpoint endpoint=routes.current();DirectTcp.Link link=DirectTcp.connect(endpoint.socket(),latest.token,2500);
            try{peer.attach(link);}catch(Exception e){link.close();throw e;}registry.endpoint(latest.relation,endpoint);failures.remove(latest.relation);retryAt.remove(latest.relation);
            System.out.println("peer="+latest.name+" "+endpoint.label()+" endpoint="+endpoint.socket()+" authenticated_handshake_ms="+link.handshakeMillis+" source="+routes.source());
        }catch(Exception e){int n=Math.min(6,failures.merge(initial.relation,1,Integer::sum));retryAt.put(initial.relation,System.currentTimeMillis()+Math.min(30000,500L*(1L<<n)));}
        finally{connecting.remove(initial.relation);}
    }
    public void close(){
        if(!closed.compareAndSet(false,true))return;try{if(server!=null)server.close();}catch(IOException ignored){}scheduler.shutdownNow();io.shutdownNow();try{peer.close();}catch(Exception ignored){}
    }
}
