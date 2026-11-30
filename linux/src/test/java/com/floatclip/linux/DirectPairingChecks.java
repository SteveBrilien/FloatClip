package com.floatclip.linux;

import com.floatclip.share.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

public final class DirectPairingChecks {
    static int checks;static void yes(boolean v){if(!v)throw new AssertionError("pair check "+checks);checks++;}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("fc-linux-pair-");Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));ExecutorService worker=Executors.newSingleThreadExecutor();
        try {
            PrivateState left=new PrivateState(root.resolve("left")),right=new PrivateState(root.resolve("right"));PeerRegistry lr=new PeerRegistry(left),rr=new PeerRegistry(right);
            AtomicReference<String> lc=new AtomicReference<>(),rc=new AtomicReference<>();AtomicReference<String> lrel=new AtomicReference<>(),rrel=new AtomicReference<>();
            try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())) {
                Future<?> accepted=worker.submit(()->{try(Socket socket=server.accept()){
                    DirectEndpoint ep=socket.getInetAddress().isLoopbackAddress()?null:new DirectEndpoint(socket.getInetAddress(),24582,DirectEndpoint.Path.P2P);
                    DirectPairing.accept(socket.getInputStream(),socket.getOutputStream(),code->{lc.set(code);return true;},token->{lrel.set(lr.put("Windows",token,ep));});return null;}});
                try(Socket socket=new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort())) {
                    DirectEndpoint ep=new DirectEndpoint(InetAddress.getLoopbackAddress(),24582,DirectEndpoint.Path.P2P);
                    DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),code->{rc.set(code);return true;},token->{rrel.set(rr.put("Android",token,ep));},()->{if(rrel.get()!=null)try{rr.remove(rrel.get());}catch(Exception ignored){}});
                }
                accepted.get(3,TimeUnit.SECONDS);
            }
            yes(lc.get()!=null&&lc.get().equals(rc.get()));yes(lrel.get()!=null&&lrel.get().equals(rrel.get()));yes(lr.list().size()==1&&rr.list().size()==1);yes(lr.list().get(0).endpoint==null);yes(rr.list().get(0).endpoint.port==24582);
            byte[] disk=Files.readAllBytes(left.root.resolve("peers.bin"));yes(!new String(disk,java.nio.charset.StandardCharsets.UTF_8).contains("Windows"));
            System.out.println("PASS Linux direct pairing: "+checks+" checks; SAS + encrypted registry + remembered DIRECT-P2P route");
        } finally {worker.shutdownNow();try(var walk=Files.walk(root)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
