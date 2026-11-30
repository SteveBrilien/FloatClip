package com.floatclip.linux;

import com.floatclip.share.DirectEndpoint;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

public final class EndpointProviderChecks {
    static int checks;static void yes(boolean v){if(!v)throw new AssertionError();checks++;}
    public static void main(String[] args)throws Exception{
        Path dir=Files.createTempDirectory("floatclip-endpoint-");Path f=dir.resolve("endpoint.state");
        try{
            var fallback=DirectEndpoint.parse("manual|127.0.0.1|24582");var p=EndpointProvider.file(f,fallback);yes(p.current().equals(fallback));
            Files.writeString(f,"endpoint=10.7.0.8:24582 path=p2p state=reachable\n",StandardCharsets.UTF_8);var a=p.current();yes(a.label().equals("DIRECT-P2P")&&a.address.getHostAddress().equals("10.7.0.8"));
            Files.writeString(f,"tailscale|100.64.0.5|24582\n",StandardCharsets.UTF_8);var b=p.current();yes(b.label().equals("DIRECT-TAILSCALE")&&b.port==24582);
            Files.writeString(f,"endpoint=10.7.0.9:24582 path=p2p state=offline\n",StandardCharsets.UTF_8);try{p.current();throw new AssertionError();}catch(java.io.IOException expected){checks++;}
            Files.delete(f);yes(p.current().equals(b));
            Files.createSymbolicLink(f,dir.resolve("missing"));try{p.current();throw new AssertionError();}catch(java.io.IOException expected){checks++;}
            System.out.println("PASS endpoint provider: "+checks+" checks; dynamic BondProxy/P2P route input without trust coupling");
        }finally{try(var walk=Files.walk(dir)){for(Path x:walk.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(x);}}
    }
}
