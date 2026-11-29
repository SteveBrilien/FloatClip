package com.floatclip.linux;
import com.floatclip.share.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.security.SecureRandom;

public final class DirectTcpChecks {
    static int checks;
    static void check(boolean ok){if(!ok)throw new AssertionError("direct check "+checks);checks++;}
    public static void main(String[] args)throws Exception {
        byte[] token=new byte[32];new SecureRandom().nextBytes(token);
        String relation=HexFormat.of().formatHex(TransportCrypto.relation(token));
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try(ServerSocket listener=new ServerSocket(0,4,InetAddress.getLoopbackAddress())) {
            InetSocketAddress endpoint=(InetSocketAddress)listener.getLocalSocketAddress();
            var server=worker.submit(()->{try(var link=DirectTcp.accept(listener.accept(),k->k.equals(relation)?token:null,2000)){
                ShareWire.Frame frame=ShareWire.read(link.streams.input);
                ShareWire.write(link.streams.output,new ShareWire.Frame(ClipboardSync.PONG,frame.id,frame.data));
                return link.streams.relationHex.equals(relation)&&frame.type==ClipboardSync.PING;
            }});
            try(var client=DirectTcp.connect(endpoint,token,2000)){
                check(client.streams.relationHex.equals(relation));check(client.endpoint.equals(endpoint));
                UUID id=UUID.randomUUID();ShareWire.write(client.streams.output,new ShareWire.Frame(ClipboardSync.PING,id,new byte[0]));
                var response=ShareWire.read(client.streams.input);check(response.type==ClipboardSync.PONG&&response.id.equals(id));
            }
            check(server.get(3,TimeUnit.SECONDS));
            var reject=worker.submit(()->{try(var ignored=DirectTcp.accept(listener.accept(),k->k.equals(relation)?token:null,1000)){return false;}catch(IOException e){return true;}});
            byte[] wrong=token.clone();wrong[0]^=1;
            try(var ignored=DirectTcp.connect(endpoint,wrong,1000)){throw new AssertionError("Unknown token accepted");}catch(IOException e){checks++;}
            check(reject.get(2,TimeUnit.SECONDS));
            var stalled=worker.submit(()->{try(var ignored=DirectTcp.accept(listener.accept(),k->token,300)){return false;}catch(IOException e){return true;}});
            try(Socket silent=new Socket()){silent.connect(endpoint);check(stalled.get(2,TimeUnit.SECONDS));}
            try{DirectTcp.connect(new InetSocketAddress("0.0.0.0",12345),token,1000);throw new AssertionError("Wildcard accepted");}catch(IllegalArgumentException e){checks++;}
            var linux=new ClipboardSync.Device(UUID.randomUUID(),"Orange Pi","linux");check(linux.platform.equals("linux"));
            DirectEndpoint endpointModel=DirectEndpoint.parse("p2p|10.7.0.8|24582");check(endpointModel.label().equals("DIRECT-P2P")&&endpointModel.port==24582&&endpointModel.encode().equals("p2p|10.7.0.8|24582"));
            try{DirectEndpoint.parse("p2p|relay.example.com|24582");throw new AssertionError("DNS endpoint accepted");}catch(IllegalArgumentException e){checks++;}
            try{new ClipboardSync.Device(UUID.randomUUID(),"Invalid","unknown");throw new AssertionError("Unknown platform accepted");}catch(IllegalArgumentException e){checks++;}
        }finally{worker.shutdownNow();}
        System.out.println("PASS direct TCP: "+checks+" checks; no discovery, trusted handshake, unknown-token rejection, deadline, Linux identity");
    }
}
