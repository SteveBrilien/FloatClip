package com.floatclip.share;

import java.net.*;
import java.util.UUID;

/** C# SyncChecks starts the server; this verifies the real Java DirectTcp client wire. */
public final class DirectInteropClient {
    public static void main(String[] args)throws Exception {
        int port=Integer.parseInt(args[0]);byte[] token=new byte[32];for(int i=0;i<32;i++)token[i]=(byte)(i+1);
        try(var link=DirectTcp.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),port),token,2000)){
            UUID id=UUID.fromString("11111111-2222-3333-4444-555555555555");
            ShareWire.write(link.streams.output,new ShareWire.Frame(ClipboardSync.PING,id,new byte[0]));
            ShareWire.Frame response=ShareWire.read(link.streams.input);
            if(response==null||response.type!=ClipboardSync.PONG||!response.id.equals(id)||response.data.length!=0)throw new AssertionError("Direct interop reply mismatch");
            System.out.println("PASS Java DirectTcp -> C# DirectTcpTransport");
        }
    }
}
