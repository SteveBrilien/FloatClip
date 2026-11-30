package com.floatclip.linux;

import com.floatclip.share.*;
import java.net.*;
import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.util.concurrent.*;
import java.security.SecureRandom;

public final class Main {
    private static final int HANDSHAKE_MS=2500;
    private static EndpointProvider provider(PrivateState state,DirectEndpoint fallback){
        String file=System.getenv("FLOATCLIP_ENDPOINT_FILE");
        return file==null||file.isBlank()?EndpointProvider.staticEndpoint(fallback):EndpointProvider.file(Path.of(file),fallback);
    }
    private static DirectEndpoint endpoint(String value,DirectEndpoint.Path path)throws Exception {
        String[] hp=value.split(":",2);if(hp.length!=2)throw new IllegalArgumentException("Use literal-ip:port");
        return new DirectEndpoint(InetAddress.getByName(hp[0]),Integer.parseInt(hp[1]),path);
    }
    private static InetSocketAddress listenAddress(String value)throws Exception {
        String[] hp=value.split(":",2);if(hp.length!=2)throw new IllegalArgumentException("Use literal-ip:port");InetAddress address=InetAddress.getByName(hp[0]);int port=Integer.parseInt(hp[1]);if(address.isMulticastAddress()||port<1024||port>65535)throw new IllegalArgumentException("Invalid listen endpoint");return new InetSocketAddress(address,port);
    }
    private static boolean verifyPairCode(String code)throws Exception {
        System.out.println("FloatClip pairing code: "+code);
        System.out.print("Type yes only after the other device shows the same code: ");System.out.flush();
        String answer;Console console=System.console();if(console!=null)answer=console.readLine();else answer=new BufferedReader(new InputStreamReader(System.in)).readLine();
        return answer!=null&&answer.trim().equalsIgnoreCase("yes");
    }
    private static DirectEndpoint directEndpoint(String address,DirectEndpoint.Path path)throws Exception {return DirectEndpoint.parse(path.name().toLowerCase(java.util.Locale.ROOT)+"|"+address+"|24582");}
    private static int pairPort(){String value=System.getenv("FLOATCLIP_PAIR_PORT");if(value==null||value.isBlank())return 24583;int port=Integer.parseInt(value);if(port<1024||port>65535)throw new IllegalArgumentException("Invalid pairing port");return port;}
    private interface EndpointSink { void remember(DirectEndpoint endpoint)throws Exception; }
    private static void runDaemon(PrivateState state,String name,byte[] token,boolean listen,DirectEndpoint fallback,EndpointProvider routes,EndpointSink sink)throws Exception {
        Path lockPath=state.root.resolve("daemon.lock");if(!Files.exists(lockPath,LinkOption.NOFOLLOW_LINKS))try{PrivateState.create(lockPath,new byte[0]);}catch(FileAlreadyExistsException ignored){}
        PrivateState.read(lockPath,0);
        try(FileChannel lockFile=FileChannel.open(lockPath,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=lockFile.tryLock()){
            if(lock==null)throw new IllegalStateException("Daemon already running for this state directory");
            try(LinuxPeer peer=new LinuxPeer(new X11ClipboardBackend(),state,name,token)){
                ScheduledExecutorService timers=Executors.newScheduledThreadPool(2);
                try(ServerSocket server=listen?new ServerSocket():null){
                    if(server!=null){server.bind(fallback.socket(),4);server.setSoTimeout(1000);}
                    timers.scheduleWithFixedDelay(()->{try{peer.sample();}catch(Exception ignored){}},0,100,TimeUnit.MILLISECONDS);
                    timers.scheduleWithFixedDelay(()->{try{peer.retry();}catch(Exception ignored){}},5,5,TimeUnit.SECONDS);
                    while(!Thread.currentThread().isInterrupted()){
                        if(peer.connected()){Thread.sleep(250);continue;}
                        try{
                            DirectEndpoint candidate=listen?fallback:routes.current();
                            DirectTcp.Link link=listen?DirectTcp.accept(server.accept(),k->k.equals(peer.relation())?token:null,HANDSHAKE_MS):DirectTcp.connect(candidate.socket(),token,HANDSHAKE_MS);
                            try{peer.attach(link);}catch(Exception e){link.close();throw e;}
                            if(!listen)sink.remember(candidate);
                            System.out.println(candidate.label()+" authenticated_handshake_ms="+link.handshakeMillis+" peer="+link.endpoint+" source="+routes.source());
                        }catch(SocketTimeoutException e){/* idle listener */}catch(Exception e){System.err.println("OFFLINE: trusted direct connection unavailable");Thread.sleep(1000);}
                    }
                }finally{timers.shutdownNow();}
            }
        }
    }
    public static void main(String[] args)throws Exception {
        if(args.length==1&&args[0].equals("x11-selftest")){X11SelfTest.run();return;}
        if(args.length==2&&args[0].equals("x11-write-text")){try(X11ClipboardBackend clipboard=new X11ClipboardBackend()){clipboard.writeText(args[1]);Thread.sleep(1500);}System.out.println("written");return;}
        if(args.length==3&&args[0].equals("x11-write-text-hold")){long hold=Long.parseLong(args[2]);if(hold<100||hold>10000)throw new IllegalArgumentException("Hold must be 100..10000 ms");try(X11ClipboardBackend clipboard=new X11ClipboardBackend()){clipboard.writeText(args[1]);Thread.sleep(hold);}System.out.println("written hold_ms="+hold);return;}
        if(args.length==3&&args[0].equals("history-contains")){PrivateState state=new PrivateState(Path.of(args[1]));for(PrivateState.HistoryRow row:state.historyRows())if(row.text.equals(args[2])){System.out.println("MATCH source="+row.sourceName+" platform="+row.sourcePlatform+" id="+row.id);return;}System.out.println("MISS");System.exit(1);return;}
        if(args.length==2&&args[0].equals("init")){
            PrivateState state=new PrivateState(Path.of(args[1]));System.out.println("Initialized private state; device ID: "+state.identity());return;
        }
        if((args.length==4||args.length==5)&&args[0].equals("pair-connect")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);DirectEndpoint.Path path=args.length==5?DirectEndpoint.Path.valueOf(args[4].toUpperCase(java.util.Locale.ROOT)):DirectEndpoint.Path.P2P;DirectEndpoint endpoint=directEndpoint(args[3],path);String[] relation={null};
            try(Socket socket=new Socket()){socket.setTcpNoDelay(true);socket.connect(new InetSocketAddress(endpoint.address,pairPort()),5000);socket.setSoTimeout(75000);byte[] token=DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),Main::verifyPairCode,value->relation[0]=registry.put(args[2],value,endpoint),()->{if(relation[0]!=null)try{registry.remove(relation[0]);}catch(Exception ignored){}});if(relation[0]==null)relation[0]=PeerRegistry.relation(token);}
            System.out.println("paired relation="+relation[0]+" path="+endpoint.label()+" endpoint="+endpoint.socket());return;
        }
        if(args.length==3&&args[0].equals("pair-listen")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);String bind=System.getenv().getOrDefault("FLOATCLIP_PAIR_LISTEN_ENDPOINT","0.0.0.0:"+pairPort());InetSocketAddress at=listenAddress(bind);String[] relation={null};DirectEndpoint[] endpoint={null};
            try(ServerSocket server=new ServerSocket()){server.setReuseAddress(true);server.bind(at,4);System.out.println("waiting for one direct pairing on "+bind);try(Socket socket=server.accept()){socket.setTcpNoDelay(true);socket.setSoTimeout(75000);InetAddress remote=socket.getInetAddress();endpoint[0]=remote.isLoopbackAddress()?null:new DirectEndpoint(remote,24582,DirectEndpoint.Path.P2P);byte[] token=DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),Main::verifyPairCode,value->relation[0]=registry.put(args[2],value,endpoint[0]));if(relation[0]==null)relation[0]=PeerRegistry.relation(token);}}
            System.out.println("paired relation="+relation[0]+(endpoint[0]==null?" path=DIRECT-INBOUND-PROXY endpoint=unset":" path="+endpoint[0].label()+" endpoint="+endpoint[0].socket()));return;
        }
        if(args.length==4&&args[0].equals("peer-generate")){
            PrivateState state=new PrivateState(Path.of(args[1]));byte[] token=new byte[32];new SecureRandom().nextBytes(token);Path output=Path.of(args[3]).toAbsolutePath().normalize();PrivateState.create(output,token);String relation=new PeerRegistry(state).put(args[2],token,null);System.out.println("relation="+relation+" token_file="+output);return;
        }
        if(args.length==4&&args[0].equals("peer-add")){
            PrivateState state=new PrivateState(Path.of(args[1]));byte[] token=PrivateState.read(Path.of(args[3]).toAbsolutePath().normalize(),32);String relation=new PeerRegistry(state).put(args[2],token,null);System.out.println("relation="+relation+" name="+args[2]);return;
        }
        if(args.length==2&&args[0].equals("peer-list")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);registry.migrateLegacyIfNeeded();for(PeerRegistry.Peer peer:registry.list())System.out.println(peer.relation+"\t"+peer.name+"\t"+(peer.endpoint==null?"endpoint=unset":peer.endpoint.label()+" "+peer.endpoint.socket()));return;
        }
        if(args.length==3&&args[0].equals("peer-remove")){PrivateState state=new PrivateState(Path.of(args[1]));System.out.println(new PeerRegistry(state).remove(args[2])?"removed":"not-found");return;}
        if(args.length==5&&args[0].equals("peer-set-endpoint")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint.Path path=DirectEndpoint.Path.valueOf(args[4].toUpperCase(java.util.Locale.ROOT));DirectEndpoint value=endpoint(args[3],path);new PeerRegistry(state).endpoint(args[2],value);System.out.println(value.label()+" "+value.socket());return;
        }
        if(args.length==3&&args[0].equals("peer-clear-endpoint")){PrivateState state=new PrivateState(Path.of(args[1]));new PeerRegistry(state).endpoint(args[2],null);System.out.println("endpoint=unset");return;}
        if(args.length==3&&args[0].equals("probe-peer")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);registry.migrateLegacyIfNeeded();PeerRegistry.Peer peer=registry.get(args[2]);if(peer==null||peer.endpoint==null)throw new java.io.IOException("Trusted peer endpoint missing");
            EndpointProvider routes=provider(state,peer.endpoint);DirectEndpoint candidate=routes.current();try(DirectTcp.Link link=DirectTcp.connect(candidate.socket(),peer.token,HANDSHAKE_MS)){java.util.UUID id=java.util.UUID.randomUUID();long start=System.nanoTime();ShareWire.write(link.streams.output,new ShareWire.Frame(ClipboardSync.PING,id,new byte[0]));ShareWire.Frame reply=ShareWire.read(link.streams.input);long rtt=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);if(reply==null||reply.type!=ClipboardSync.PONG||!reply.id.equals(id)||reply.data.length!=0)throw new java.io.IOException("Invalid probe reply");registry.endpoint(peer.relation,candidate);System.out.println("peer="+peer.name+" path="+candidate.label()+" endpoint="+candidate.socket()+" source="+routes.source()+" authenticated_handshake_ms="+link.handshakeMillis+" rtt_ms="+rtt);}return;
        }
        if(args.length==3&&args[0].equals("hub")){PrivateState state=new PrivateState(Path.of(args[1]));String bind=System.getenv().getOrDefault("FLOATCLIP_LISTEN_ENDPOINT","0.0.0.0:24582");try(LinuxHub hub=new LinuxHub(new X11ClipboardBackend(),state,args[2],listenAddress(bind))){hub.start();System.out.println("hub peers="+hub.peerCount()+" listen="+bind);while(!Thread.currentThread().isInterrupted())Thread.sleep(1000);}return;}
        if(args.length==4&&args[0].equals("connect-peer")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);registry.migrateLegacyIfNeeded();PeerRegistry.Peer peer=registry.get(args[3]);if(peer==null||peer.endpoint==null)throw new java.io.IOException("Trusted peer endpoint missing");runDaemon(state,args[2],peer.token,false,peer.endpoint,provider(state,peer.endpoint),candidate->registry.endpoint(peer.relation,candidate));return;
        }
        if(args.length==5&&args[0].equals("listen-peer")){
            PrivateState state=new PrivateState(Path.of(args[1]));PeerRegistry registry=new PeerRegistry(state);registry.migrateLegacyIfNeeded();PeerRegistry.Peer peer=registry.get(args[3]);if(peer==null)throw new java.io.IOException("Trusted peer missing");DirectEndpoint listenAt=endpoint(args[4],DirectEndpoint.Path.MANUAL);runDaemon(state,args[2],peer.token,true,listenAt,EndpointProvider.staticEndpoint(listenAt),candidate->{});return;
        }
        // Legacy single-peer commands stay supported during migration.
        if(args.length==2&&args[0].equals("generate-peer-key")){
            PrivateState state=new PrivateState(Path.of(args[1]));byte[] token=new byte[32];new SecureRandom().nextBytes(token);PrivateState.create(state.root.resolve("peer.key"),token);System.out.println("Created private peer.key; transfer only through an authenticated private channel.");return;
        }
        if(args.length==5&&args[0].equals("set-endpoint")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint.Path path=DirectEndpoint.Path.valueOf(args[4].toUpperCase(java.util.Locale.ROOT));DirectEndpoint value=endpoint(args[3],path);state.endpoint(value);System.out.println(value.label()+" "+value.socket());return;
        }
        if(args.length==2&&args[0].equals("diagnostics")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint saved=state.endpoint();System.out.println("device_id="+state.identity());
            if(saved==null){System.out.println("path=OFFLINE endpoint=unset");return;}
            EndpointProvider routes=provider(state,saved);DirectEndpoint live;try{live=routes.current();}catch(Exception e){live=saved;System.out.println("route_provider_error="+e.getMessage());}
            System.out.println("path="+live.label()+" endpoint="+live.socket()+" source="+routes.source());return;
        }
        if(args.length==3&&args[0].equals("probe")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint saved=state.endpoint(),value=endpoint(args[2],DirectEndpoint.Path.MANUAL);if(saved!=null&&saved.address.equals(value.address)&&saved.port==value.port)value=new DirectEndpoint(value.address,value.port,saved.path);
            try(DirectTcp.Link link=DirectTcp.connect(value.socket(),state.token(),HANDSHAKE_MS)){java.util.UUID id=java.util.UUID.randomUUID();long start=System.nanoTime();ShareWire.write(link.streams.output,new ShareWire.Frame(ClipboardSync.PING,id,new byte[0]));ShareWire.Frame reply=ShareWire.read(link.streams.input);long rtt=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);if(reply==null||reply.type!=ClipboardSync.PONG||!reply.id.equals(id)||reply.data.length!=0)throw new java.io.IOException("Invalid direct probe reply");System.out.println("path="+value.label()+" endpoint="+value.socket()+" authenticated_handshake_ms="+link.handshakeMillis+" rtt_ms="+rtt);}return;
        }
        if(args.length==4&&(args[0].equals("listen")||args[0].equals("connect"))){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint value=endpoint(args[3],DirectEndpoint.Path.MANUAL),saved=state.endpoint();if(saved!=null&&saved.address.equals(value.address)&&saved.port==value.port)value=new DirectEndpoint(value.address,value.port,saved.path);runDaemon(state,args[2],state.token(),args[0].equals("listen"),value,provider(state,value),state::endpoint);return;
        }
        System.err.println("Usage: x11-selftest | x11-write-text TEXT | x11-write-text-hold TEXT MS | history-contains DIR TEXT | init DIR | pair-connect DIR PEER_NAME IP [P2P|TAILSCALE|LAN|MANUAL] | pair-listen DIR PEER_NAME | hub DIR LOCAL_NAME | peer-generate DIR NAME TOKEN_FILE | peer-add DIR NAME TOKEN_FILE | peer-list DIR | peer-remove DIR RELATION | peer-set-endpoint DIR RELATION IP:PORT LAN|P2P|TAILSCALE|MANUAL | peer-clear-endpoint DIR RELATION | probe-peer DIR RELATION | connect-peer DIR LOCAL_NAME RELATION | listen-peer DIR LOCAL_NAME RELATION IP:PORT | legacy: generate-peer-key/set-endpoint/diagnostics/probe/listen/connect");System.exit(2);
    }
}
