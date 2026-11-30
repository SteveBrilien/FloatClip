package com.floatclip.probe;

import com.floatclip.share.DirectPairing;
import java.io.IOException;
import java.net.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One-time direct-IP authorization. Human SAS verification is mandatory. */
public final class DirectPairHost implements AutoCloseable {
    public static final int PORT=24583;
    public interface Events {
        boolean pairingAllowed();
        void verify(String code,Consumer<Boolean> answer);
        void paired(byte[] token,String remoteAddress) throws Exception;
        void stopped(String message);
    }
    private final Events events;private final int port;
    private final ExecutorService acceptor=Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,new SynchronousQueue<>());
    private volatile boolean closed;private ServerSocket server;
    public DirectPairHost(Events events){this(events,PORT);}
    public DirectPairHost(Events events,int port){if(port<1024||port>65535)throw new IllegalArgumentException("Invalid pairing port");this.events=events;this.port=port;}

    public synchronized boolean start(){
        if(closed)return false;if(server!=null)return true;
        try{server=new ServerSocket();server.setReuseAddress(true);server.bind(new InetSocketAddress("0.0.0.0",port),4);server.setSoTimeout(1000);acceptor.execute(this::loop);return true;}
        catch(Exception e){closeServer();events.stopped("直连配对暂不可用");return false;}
    }
    private void loop(){
        try{
            while(!closed){
                ServerSocket listener=server;if(listener==null)return;
                try{Socket socket=listener.accept();if(closed){close(socket);return;}try{workers.execute(()->pair(socket));}catch(RejectedExecutionException busy){close(socket);}}
                catch(SocketTimeoutException idle){}
            }
        }catch(Exception e){if(!closed){synchronized(this){closeServer();}events.stopped("直连配对监听已停止");}}
    }
    private void pair(Socket socket){
        try{
            socket.setTcpNoDelay(true);socket.setSoTimeout(75000);
            if(!events.pairingAllowed())throw new IOException("Pairing window closed");
            DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),code->{
                if(!events.pairingAllowed())return false;
                CompletableFuture<Boolean> answer=new CompletableFuture<>();events.verify(code,answer::complete);
                return answer.get(60,TimeUnit.SECONDS)&&events.pairingAllowed();
            },token->{if(!events.pairingAllowed())throw new IOException("Pairing window closed");events.paired(token,socket.getInetAddress().getHostAddress());});
        }catch(Exception ignored){}finally{close(socket);}
    }
    private static void close(Socket socket){try{socket.close();}catch(IOException ignored){}}
    private void closeServer(){ServerSocket s=server;server=null;if(s!=null)try{s.close();}catch(IOException ignored){}}
    @Override public synchronized void close(){if(closed)return;closed=true;closeServer();acceptor.shutdownNow();workers.shutdownNow();}
}
