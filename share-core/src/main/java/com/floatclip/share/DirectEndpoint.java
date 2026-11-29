package com.floatclip.share;

import java.net.*;
import java.util.Locale;

/** A remembered unicast endpoint is transport input, never proof of peer identity. */
public final class DirectEndpoint {
    public enum Path { LAN, P2P, TAILSCALE, MANUAL }
    public final InetAddress address; public final int port; public final Path path;
    public DirectEndpoint(InetAddress address,int port,Path path) {
        if(address==null||address.isAnyLocalAddress()||address.isMulticastAddress()||port<1024||port>65535||path==null)
            throw new IllegalArgumentException("Invalid direct endpoint");
        this.address=address;this.port=port;this.path=path;
    }
    public InetSocketAddress socket(){return new InetSocketAddress(address,port);}
    public String label(){return "DIRECT-"+path.name();}
    public String encode(){return path.name().toLowerCase(Locale.ROOT)+"|"+address.getHostAddress()+"|"+port;}
    public static DirectEndpoint parse(String value)throws UnknownHostException {
        if(value==null||value.length()>160)throw new IllegalArgumentException("Invalid direct endpoint");
        String[] p=value.trim().split("\\|",-1);if(p.length!=3)throw new IllegalArgumentException("Invalid direct endpoint");
        Path path;try{path=Path.valueOf(p[0].toUpperCase(Locale.ROOT));}catch(Exception e){throw new IllegalArgumentException("Unknown direct path");}
        int port;try{port=Integer.parseInt(p[2]);}catch(NumberFormatException e){throw new IllegalArgumentException("Invalid direct port");}
        // Host names are intentionally not accepted here: persisted endpoint identity must not change through DNS.
        if(!p[1].matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")&&!p[1].contains(":"))throw new IllegalArgumentException("Literal IP required");
        return new DirectEndpoint(InetAddress.getByName(p[1]),port,path);
    }
}
