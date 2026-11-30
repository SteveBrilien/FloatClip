package com.floatclip.linux;

import com.floatclip.share.*;
import java.net.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.*;
import java.security.SecureRandom;

public final class Main {
    private static final int HANDSHAKE_MS=2500;
    private static EndpointProvider provider(PrivateState state,DirectEndpoint fallback){
        String file=System.getenv("FLOATCLIP_ENDPOINT_FILE");
        return file==null||file.isBlank()?EndpointProvider.staticEndpoint(fallback):EndpointProvider.file(Path.of(file),fallback);
    }
    public static void main(String[] args)throws Exception {
        if(args.length==2&&args[0].equals("init")){
            PrivateState state=new PrivateState(Path.of(args[1]));System.out.println("Initialized private state; device ID: "+state.identity());return;
        }
        if(args.length==2&&args[0].equals("generate-peer-key")){
            PrivateState state=new PrivateState(Path.of(args[1]));byte[] token=new byte[32];new SecureRandom().nextBytes(token);PrivateState.create(state.root.resolve("peer.key"),token);System.out.println("Created private peer.key; transfer only through an authenticated private channel.");return;
        }
        if(args.length==5&&args[0].equals("set-endpoint")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint.Path path=DirectEndpoint.Path.valueOf(args[4].toUpperCase(java.util.Locale.ROOT));
            String[] hp=args[3].split(":",2);if(hp.length!=2)throw new IllegalArgumentException("Use literal-ip:port");
            DirectEndpoint endpoint=new DirectEndpoint(InetAddress.getByName(hp[0]),Integer.parseInt(hp[1]),path);state.endpoint(endpoint);System.out.println(endpoint.label()+" "+endpoint.socket());return;
        }
        if(args.length==2&&args[0].equals("diagnostics")){
            PrivateState state=new PrivateState(Path.of(args[1]));DirectEndpoint endpoint=state.endpoint();System.out.println("device_id="+state.identity());
            if(endpoint==null){System.out.println("path=OFFLINE endpoint=unset");return;}
            EndpointProvider routes=provider(state,endpoint);DirectEndpoint live;try{live=routes.current();}catch(Exception e){live=endpoint;System.out.println("route_provider_error="+e.getMessage());}
            System.out.println("path="+live.label()+" endpoint="+live.socket()+" source="+routes.source());return;
        }
        if(args.length==3&&args[0].equals("probe")){
            PrivateState state=new PrivateState(Path.of(args[1]));String[] hp=args[2].split(":",2);if(hp.length!=2)throw new IllegalArgumentException("Use literal-ip:port");
            DirectEndpoint saved=state.endpoint(),endpoint=new DirectEndpoint(InetAddress.getByName(hp[0]),Integer.parseInt(hp[1]),saved!=null&&saved.address.getHostAddress().equals(hp[0])&&saved.port==Integer.parseInt(hp[1])?saved.path:DirectEndpoint.Path.MANUAL);
            try(DirectTcp.Link link=DirectTcp.connect(endpoint.socket(),state.token(),HANDSHAKE_MS)){
                java.util.UUID id=java.util.UUID.randomUUID();long start=System.nanoTime();ShareWire.write(link.streams.output,new ShareWire.Frame(ClipboardSync.PING,id,new byte[0]));ShareWire.Frame reply=ShareWire.read(link.streams.input);long rtt=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
                if(reply==null||reply.type!=ClipboardSync.PONG||!reply.id.equals(id)||reply.data.length!=0)throw new java.io.IOException("Invalid direct probe reply");
                System.out.println("path="+endpoint.label()+" endpoint="+endpoint.socket()+" authenticated_handshake_ms="+link.handshakeMillis+" rtt_ms="+rtt);
            }return;
        }
        if(args.length!=4||!(args[0].equals("listen")||args[0].equals("connect"))){System.err.println("Usage: init DIR | generate-peer-key DIR | set-endpoint DIR NAME IP:PORT LAN|P2P|TAILSCALE|MANUAL | diagnostics DIR | probe DIR IP:PORT | listen|connect DIR NAME IP:PORT");System.exit(2);}
        PrivateState state=new PrivateState(Path.of(args[1]));String[] hp=args[3].split(":",2);if(hp.length!=2)throw new IllegalArgumentException("Use literal-ip:port");
        DirectEndpoint remembered=state.endpoint();DirectEndpoint endpoint;
        if(remembered!=null&&remembered.address.getHostAddress().equals(hp[0])&&remembered.port==Integer.parseInt(hp[1]))endpoint=remembered;
        else endpoint=new DirectEndpoint(InetAddress.getByName(hp[0]),Integer.parseInt(hp[1]),DirectEndpoint.Path.MANUAL);
        EndpointProvider routes=provider(state,endpoint);
        Path lockPath=state.root.resolve("daemon.lock");if(!Files.exists(lockPath,LinkOption.NOFOLLOW_LINKS))try{PrivateState.create(lockPath,new byte[0]);}catch(FileAlreadyExistsException ignored){}
        PrivateState.read(lockPath,0);
        try(FileChannel lockFile=FileChannel.open(lockPath,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=lockFile.tryLock()){
            if(lock==null)throw new IllegalStateException("Daemon already running for this state directory");
            try(LinuxPeer peer=new LinuxPeer(new X11ClipboardBackend(),state,args[2])){
                byte[] token=state.token();boolean listen=args[0].equals("listen");
                ScheduledExecutorService timers=Executors.newScheduledThreadPool(2);
                try(ServerSocket server=listen?new ServerSocket():null){
                    if(server!=null){server.bind(endpoint.socket(),4);server.setSoTimeout(1000);}
                    timers.scheduleWithFixedDelay(()->{try{peer.sample();}catch(Exception ignored){}},0,100,TimeUnit.MILLISECONDS);
                    timers.scheduleWithFixedDelay(()->{try{peer.retry();}catch(Exception ignored){}},5,5,TimeUnit.SECONDS);
                    while(!Thread.currentThread().isInterrupted()){
                        if(peer.connected()){Thread.sleep(250);continue;}
                        try{DirectEndpoint candidate=listen?endpoint:routes.current();DirectTcp.Link link=listen?DirectTcp.accept(server.accept(),k->k.equals(peer.relation())?token:null,HANDSHAKE_MS):DirectTcp.connect(candidate.socket(),token,HANDSHAKE_MS);
                            try{peer.attach(link);}catch(Exception e){link.close();throw e;}state.endpoint(candidate);System.out.println(candidate.label()+" authenticated_handshake_ms="+link.handshakeMillis+" peer="+link.endpoint+" source="+routes.source());
                        }catch(SocketTimeoutException e){/* idle listener */}catch(Exception e){System.err.println("OFFLINE: trusted direct connection unavailable");Thread.sleep(1000);}
                    }
                }finally{timers.shutdownNow();}
            }
        }
    }
}
