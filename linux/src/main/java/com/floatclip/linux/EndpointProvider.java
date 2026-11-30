package com.floatclip.linux;

import com.floatclip.share.DirectEndpoint;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Route candidates are mutable inputs. They never carry or replace peer trust. */
interface EndpointProvider {
    DirectEndpoint current() throws Exception;
    String source();

    static EndpointProvider staticEndpoint(DirectEndpoint endpoint){
        return new EndpointProvider(){public DirectEndpoint current(){return endpoint;}public String source(){return "static";}};
    }

    static EndpointProvider file(Path file,DirectEndpoint fallback){return new FileProvider(file,fallback);}

    final class FileProvider implements EndpointProvider {
        private final Path file;private final DirectEndpoint fallback;private volatile DirectEndpoint last;
        FileProvider(Path file,DirectEndpoint fallback){this.file=file.toAbsolutePath().normalize();this.fallback=fallback;this.last=fallback;}
        public String source(){return "file:"+file;}
        public DirectEndpoint current()throws Exception {
            if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return last;
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(file)||Files.size(file)>4096)throw new IOException("Endpoint provider file invalid");
            String text=Files.readString(file,StandardCharsets.UTF_8).trim();
            if(text.isEmpty())return last;
            DirectEndpoint parsed=parse(text);last=parsed;return parsed;
        }
        private static DirectEndpoint parse(String text)throws Exception {
            // Native FloatClip form: p2p|10.1.2.3|24582
            if(text.indexOf('|')>=0)return DirectEndpoint.parse(text);
            // BondProxy-friendly single-line form: endpoint=10.1.2.3:24582 path=p2p state=reachable
            String endpoint=null,path="p2p",state="reachable";
            for(String part:text.split("\\s+")){
                int eq=part.indexOf('=');if(eq<=0)continue;String k=part.substring(0,eq),v=part.substring(eq+1);
                if(k.equals("endpoint"))endpoint=v;else if(k.equals("path"))path=v;else if(k.equals("state"))state=v;
            }
            if(!state.equalsIgnoreCase("reachable"))throw new IOException("Endpoint provider is not reachable");
            if(endpoint==null)throw new IOException("Endpoint provider missing endpoint");
            int colon=endpoint.lastIndexOf(':');if(colon<=0)throw new IOException("Endpoint provider address invalid");
            return DirectEndpoint.parse(path.toLowerCase()+"|"+endpoint.substring(0,colon)+"|"+endpoint.substring(colon+1));
        }
    }
}
