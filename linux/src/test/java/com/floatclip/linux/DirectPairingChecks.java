package com.floatclip.linux;

import com.floatclip.share.DirectPairing;
import java.io.*;import java.net.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;

public final class DirectPairingChecks {
    static int checks;static void yes(boolean v){if(!v)throw new AssertionError("direct pairing check "+checks);checks++;}
    public static void main(String[] args)throws Exception {
        ExecutorService pool=Executors.newCachedThreadPool();
        try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            AtomicReference<String> serverCode=new AtomicReference<>(),clientCode=new AtomicReference<>();AtomicReference<byte[]> serverSaved=new AtomicReference<>(),clientSaved=new AtomicReference<>();
            Future<byte[]> accepted=pool.submit(()->{try(Socket socket=server.accept()){socket.setSoTimeout(4000);return DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),code->{serverCode.set(code);return true;},token->serverSaved.set(token.clone()));}});
            byte[] connected;try(Socket socket=new Socket()){socket.connect(server.getLocalSocketAddress(),2000);socket.setSoTimeout(4000);connected=DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),code->{clientCode.set(code);return true;},token->clientSaved.set(token.clone()),()->{});}
            byte[] remote=accepted.get(5,TimeUnit.SECONDS);yes(serverCode.get()!=null&&serverCode.get().equals(clientCode.get()));yes(connected.length==32&&Arrays.equals(connected,remote));yes(Arrays.equals(serverSaved.get(),clientSaved.get())&&Arrays.equals(connected,clientSaved.get()));

            AtomicBoolean persisted=new AtomicBoolean();Future<Boolean> rejected=pool.submit(()->{try(Socket socket=server.accept()){socket.setSoTimeout(3000);DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),code->false,token->persisted.set(true));return false;}catch(IOException expected){return true;}});
            try(Socket socket=new Socket()){socket.connect(server.getLocalSocketAddress(),2000);socket.setSoTimeout(3000);try{DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),code->true,token->persisted.set(true),()->{});throw new AssertionError("rejected pairing accepted");}catch(IOException expected){checks++;}}
            yes(rejected.get(4,TimeUnit.SECONDS)&&!persisted.get());

            AtomicBoolean removed=new AtomicBoolean();Future<Boolean> failPersist=pool.submit(()->{try(Socket socket=server.accept()){socket.setSoTimeout(3000);try{DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),code->true,token->{throw new IOException("disk");});return false;}catch(IOException expected){return true;}}});
            try(Socket socket=new Socket()){socket.connect(server.getLocalSocketAddress(),2000);socket.setSoTimeout(3000);try{DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),code->true,token->{},()->removed.set(true));throw new AssertionError("one-sided pairing accepted");}catch(IOException expected){checks++;}}
            yes(failPersist.get(4,TimeUnit.SECONDS)&&removed.get());
        }finally{pool.shutdownNow();}
        System.out.println("PASS direct pairing: "+checks+" checks; P-256 ECDH SAS, encrypted token, rejection and persistence rollback");
    }
}
