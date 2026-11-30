package com.floatclip.linux;

import com.floatclip.share.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Encrypted multi-peer registry. Relation identity is SHA-256(token), never endpoint. */
final class PeerRegistry {
    static final int MAX_PEERS=8;
    static final class Peer {
        final String relation,name;final byte[] token;final DirectEndpoint endpoint;
        Peer(String relation,String name,byte[] token,DirectEndpoint endpoint){this.relation=relation;this.name=name;this.token=token.clone();this.endpoint=endpoint;}
    }
    private final PrivateState state;private final Path file;
    PeerRegistry(PrivateState state){this.state=state;this.file=state.root.resolve("peers.bin");}
    synchronized List<Peer> list()throws Exception{return new ArrayList<>(load().values());}
    synchronized Peer get(String relation)throws Exception{return load().get(normalize(relation));}
    synchronized String put(String name,byte[] token,DirectEndpoint endpoint)throws Exception{
        if(token==null||token.length!=32)throw new IOException("Peer token must be 32 bytes");
        name=cleanName(name);String relation=relation(token);var peers=load();Peer old=peers.get(relation);
        if(old==null&&peers.size()>=MAX_PEERS)throw new IOException("Too many trusted peers");
        if(old!=null&&!MessageDigest.isEqual(old.token,token))throw new IOException("Peer relation collision");
        peers.put(relation,new Peer(relation,name,token,endpoint!=null?endpoint:old==null?null:old.endpoint));save(peers);return relation;
    }
    synchronized void endpoint(String relation,DirectEndpoint endpoint)throws Exception{
        relation=normalize(relation);var peers=load();Peer old=peers.get(relation);if(old==null)throw new IOException("Unknown trusted peer");
        peers.put(relation,new Peer(relation,old.name,old.token,endpoint));save(peers);
    }
    synchronized boolean remove(String relation)throws Exception{var peers=load();boolean removed=peers.remove(normalize(relation))!=null;if(removed)save(peers);return removed;}
    synchronized void migrateLegacyIfNeeded()throws Exception{
        if(Files.exists(file,LinkOption.NOFOLLOW_LINKS))return;Path key=state.root.resolve("peer.key");if(!Files.exists(key,LinkOption.NOFOLLOW_LINKS))return;
        byte[] token=PrivateState.read(key,32);DirectEndpoint endpoint=state.endpoint();put("Legacy peer",token,endpoint);
    }
    private LinkedHashMap<String,Peer> load()throws Exception{
        var out=new LinkedHashMap<String,Peer>();if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return out;
        byte[] plain=state.open(PrivateState.read(file,64*1024),"peers-v1");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))){
            if(in.readInt()!=0x46435031)throw new IOException("Peer registry version");int count=in.readUnsignedByte();if(count>MAX_PEERS)throw new IOException("Too many trusted peers");
            for(int i=0;i<count;i++){
                String relation=normalize(in.readUTF()),name=cleanName(in.readUTF());byte[] token=in.readNBytes(32);if(token.length!=32||!relation(token).equals(relation)||out.containsKey(relation))throw new IOException("Invalid peer registry relation");
                DirectEndpoint endpoint=in.readBoolean()?DirectEndpoint.parse(in.readUTF()):null;out.put(relation,new Peer(relation,name,token,endpoint));
            }
            if(in.available()!=0)throw new IOException("Peer registry trailing bytes");
        }return out;
    }
    private void save(LinkedHashMap<String,Peer> peers)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(DataOutputStream out=new DataOutputStream(bytes)){
            out.writeInt(0x46435031);out.writeByte(peers.size());for(Peer p:peers.values()){out.writeUTF(p.relation);out.writeUTF(p.name);out.write(p.token);out.writeBoolean(p.endpoint!=null);if(p.endpoint!=null)out.writeUTF(p.endpoint.encode());}
        }
        state.writePrivate(file,state.seal(bytes.toByteArray(),"peers-v1"));
    }
    static String relation(byte[] token)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token));}
    static String normalize(String value)throws IOException{String v=value==null?"":value.trim().toLowerCase(Locale.ROOT);if(!v.matches("[a-f0-9]{64}"))throw new IOException("Invalid peer relation");return v;}
    static String cleanName(String value)throws IOException{String v=value==null?"":value.trim();if(v.isEmpty()||v.length()>80||v.chars().anyMatch(Character::isISOControl))throw new IOException("Invalid peer name");return v;}
}
