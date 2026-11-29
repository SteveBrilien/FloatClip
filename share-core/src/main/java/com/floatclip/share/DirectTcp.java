package com.floatclip.share;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicitly selected TCP endpoint. Discovery is not an authentication prerequisite.
 *  Only established, locally trusted credentials are admitted. No LAN-wide scanning
 *  or first-pair credential exchange is performed by this adapter.
 */
public final class DirectTcp {
    private DirectTcp() {}
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r,"floatclip-direct-deadline"); t.setDaemon(true); return t;
    });
    public static final class Link implements Closeable {
        public final TransportCrypto.SecureStreams streams;
        public final InetSocketAddress endpoint;
        /** Time until authenticated handshake, not a network RTT measurement. */
        public final long handshakeMillis;
        private final Socket socket;
        private Link(Socket socket, TransportCrypto.SecureStreams streams,long start) {
            this.socket=socket;this.streams=streams;this.endpoint=(InetSocketAddress)socket.getRemoteSocketAddress();
            this.handshakeMillis=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
        }
        public void close() throws IOException {socket.close();}
    }
    private interface Handshake {TransportCrypto.SecureStreams run() throws Exception;}
    private static Link authenticate(Socket socket,int timeoutMillis,long start,Handshake handshake) throws Exception {
        if(timeoutMillis<100||timeoutMillis>30000){socket.close();throw new IllegalArgumentException("Handshake timeout out of range");}
        AtomicInteger phase=new AtomicInteger(); // 0 handshaking, 1 admitted, 2 timed out
        ScheduledFuture<?> deadline=DEADLINES.schedule(()->{if(phase.compareAndSet(0,2))try{socket.close();}catch(IOException ignored){}},timeoutMillis,TimeUnit.MILLISECONDS);
        try {
            socket.setTcpNoDelay(true);socket.setSoTimeout(timeoutMillis);
            TransportCrypto.SecureStreams streams=handshake.run();
            if(!phase.compareAndSet(0,1))throw new IOException("Direct handshake timed out");
            socket.setSoTimeout(180000);
            return new Link(socket,streams,start);
        } catch(Exception e) {try{socket.close();}catch(IOException ignored){}throw e;}
        finally{deadline.cancel(false);}
    }
    public static Link connect(InetSocketAddress endpoint,byte[] token,int timeoutMillis) throws Exception {
        if(endpoint==null||endpoint.isUnresolved()||endpoint.getPort()==0||endpoint.getAddress().isAnyLocalAddress()||endpoint.getAddress().isMulticastAddress())throw new IllegalArgumentException("Explicit unicast IP endpoint required");
        if(timeoutMillis<100||timeoutMillis>30000||token==null||token.length!=32)throw new IllegalArgumentException("Invalid direct credential or timeout");
        Socket socket=new Socket();long start=System.nanoTime();
        try {socket.connect(endpoint,timeoutMillis);int remaining=timeoutMillis-(int)TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            if(remaining<100)throw new IOException("Direct connect timed out");
            return authenticate(socket,remaining,start,()->TransportCrypto.connect(socket.getInputStream(),socket.getOutputStream(),token));
        }catch(Exception e){try{socket.close();}catch(IOException ignored){}throw e;}
    }
    public static Link accept(Socket socket,TransportCrypto.TokenLookup trusted,int timeoutMillis) throws Exception {
        return authenticate(socket,timeoutMillis,System.nanoTime(),()->TransportCrypto.accept(socket.getInputStream(),socket.getOutputStream(),trusted));
    }
}
