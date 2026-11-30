package com.floatclip.share;

import java.net.*;
import java.util.HexFormat;

/** C# SyncChecks hosts the pairing server; this verifies cross-language SAS + token exchange. */
public final class DirectPairInteropClient {
    public static void main(String[] args)throws Exception {
        int port=Integer.parseInt(args[0]);final String[] code={null};final byte[][] saved={null};
        try(Socket socket=new Socket()){
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),port),2000);socket.setSoTimeout(5000);
            byte[] token=DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),value->{code[0]=value;return true;},value->{saved[0]=value.clone();},()->saved[0]=null);
            if(saved[0]==null||!java.util.Arrays.equals(token,saved[0])||code[0]==null)throw new AssertionError("Direct pairing persist mismatch");
            System.out.println("CODE="+code[0]);
            System.out.println("TOKEN="+HexFormat.of().formatHex(token));
            System.out.println("PASS Java DirectPairing -> C# DirectPairing");
        }
    }
}
