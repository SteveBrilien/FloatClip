package com.floatclip.linux;

import com.floatclip.share.ClipboardSync;
import com.floatclip.share.ClipboardImageTransfer;
import com.floatclip.share.DirectEndpoint;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** Private Linux user data, atomic replacement, authenticated encryption for clipboard data. */
final class PrivateState implements ClipboardSync.Storage {
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final Set<java.nio.file.attribute.PosixFilePermission> FILE=PosixFilePermissions.fromString("rw-------"), DIR=PosixFilePermissions.fromString("rwx------");
    final Path root;private final byte[] key;
    PrivateState(Path root)throws Exception {
        this.root=root.toAbsolutePath().normalize();
        Files.createDirectories(this.root,PosixFilePermissions.asFileAttribute(DIR));
        if(!Files.isDirectory(this.root,LinkOption.NOFOLLOW_LINKS)||!Files.getPosixFilePermissions(this.root,LinkOption.NOFOLLOW_LINKS).equals(DIR))throw new IOException("State directory must be private (0700)");
        Path keyFile=this.root.resolve("state.key");
        if(!Files.exists(keyFile,LinkOption.NOFOLLOW_LINKS)) {byte[] fresh=new byte[32];RANDOM.nextBytes(fresh);create(keyFile,fresh);}
        key=read(keyFile,32);if(key.length!=32)throw new IOException("Invalid state key");
    }
    static byte[] read(Path path,int limit)throws IOException {
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||!Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS).equals(FILE)||Files.size(path)>limit)throw new IOException("Invalid private state file");
        byte[] bytes=Files.readAllBytes(path);if(bytes.length>limit)throw new IOException("State file too large");return bytes;
    }
    static void create(Path path,byte[] bytes)throws IOException {
        Files.createFile(path,PosixFilePermissions.asFileAttribute(FILE));
        try(FileChannel out=FileChannel.open(path,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){ByteBuffer b=ByteBuffer.wrap(bytes);while(b.hasRemaining())out.write(b);out.force(true);}
    }
    synchronized void writePrivate(Path path,byte[] bytes)throws IOException {atomic(path,bytes);}
    private void atomic(Path dest,byte[] bytes)throws IOException {
        Path tmp=Files.createTempFile(root,".write-",".tmp",PosixFilePermissions.asFileAttribute(FILE));
        try {try(FileChannel out=FileChannel.open(tmp,StandardOpenOption.WRITE)){ByteBuffer b=ByteBuffer.wrap(bytes);while(b.hasRemaining())out.write(b);out.force(true);}
            Files.move(tmp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(FileChannel dir=FileChannel.open(root,StandardOpenOption.READ)){dir.force(true);}
        }finally{Files.deleteIfExists(tmp);}
    }
    byte[] seal(byte[] value,String purpose)throws Exception {
        byte[] nonce=new byte[12];RANDOM.nextBytes(nonce);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(purpose.getBytes(StandardCharsets.US_ASCII));byte[] body=cipher.doFinal(value);return ByteBuffer.allocate(12+body.length).put(nonce).put(body).array();
    }
    byte[] open(byte[] value,String purpose)throws Exception {
        if(value.length<28)throw new IOException("Encrypted state truncated");Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Arrays.copyOf(value,12)));cipher.updateAAD(purpose.getBytes(StandardCharsets.US_ASCII));return cipher.doFinal(value,12,value.length-12);
    }
    synchronized UUID identity()throws IOException {
        Path file=root.resolve("device.id");if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))atomic(file,UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII));return UUID.fromString(new String(read(file,36),StandardCharsets.US_ASCII));
    }
    synchronized byte[] token()throws IOException {byte[] token=read(root.resolve("peer.key"),32);if(token.length!=32)throw new IOException("Expected explicit 32-byte peer credential");return token;}
    synchronized DirectEndpoint endpoint()throws Exception {Path f=root.resolve("endpoint.txt");return Files.exists(f,LinkOption.NOFOLLOW_LINKS)?DirectEndpoint.parse(new String(read(f,160),StandardCharsets.US_ASCII).trim()):null;}
    synchronized void endpoint(DirectEndpoint value)throws IOException {atomic(root.resolve("endpoint.txt"),(value.encode()+"\n").getBytes(StandardCharsets.US_ASCII));}
    static final class PendingImage {
        final UUID id;final long createdAt;final int width,height;final byte[] png;final Set<String> peers;
        PendingImage(UUID id,long createdAt,int width,int height,byte[] png){this(id,createdAt,width,height,png,Set.of());}
        PendingImage(UUID id,long createdAt,int width,int height,byte[] png,Collection<String> peers){this.id=id;this.createdAt=createdAt;this.width=width;this.height=height;this.png=png.clone();this.peers=Collections.unmodifiableSet(new LinkedHashSet<>(peers));}
    }
    private static String relation(String value)throws IOException {String v=value==null?"":value.toLowerCase(Locale.ROOT);if(!v.matches("[a-f0-9]{64}"))throw new IOException("Invalid pending image peer");return v;}
    synchronized PendingImage pendingImage()throws Exception {
        Path f=root.resolve("image-pending.bin");if(!Files.exists(f,LinkOption.NOFOLLOW_LINKS))return null;
        byte[] plain=open(read(f,(int)ClipboardImageTransfer.MAX_BYTES+2048),"image-pending-v1");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))){
            int magic=in.readInt();if(magic!=0x46434931&&magic!=0x46434932)throw new IOException("Pending image version");UUID id=new UUID(in.readLong(),in.readLong());long created=in.readLong();int width=in.readInt(),height=in.readInt();
            Set<String> peers=new LinkedHashSet<>();if(magic==0x46434932){int count=in.readUnsignedByte();if(count>8)throw new IOException("Too many pending image peers");for(int i=0;i<count;i++)if(!peers.add(relation(in.readUTF())))throw new IOException("Duplicate pending image peer");}
            int n=in.readInt();if(n<33||n>ClipboardImageTransfer.MAX_BYTES||in.available()!=n)throw new IOException("Pending image size");byte[] png=in.readNBytes(n);if(in.available()!=0)throw new IOException("Pending image trailing bytes");
            ClipboardImageTransfer.Meta meta=new ClipboardImageTransfer.Meta(id,created,width,height);ClipboardImageTransfer.validatePng(png,meta);return new PendingImage(id,created,width,height,png,peers);
        }
    }
    synchronized void pendingImage(PendingImage pending)throws Exception {
        if(pending==null){Files.deleteIfExists(root.resolve("image-pending.bin"));return;}
        if(pending.peers.size()>8)throw new IOException("Too many pending image peers");
        ClipboardImageTransfer.validatePng(pending.png,new ClipboardImageTransfer.Meta(pending.id,pending.createdAt,pending.width,pending.height));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(pending.png.length+512);try(DataOutputStream out=new DataOutputStream(bytes)){out.writeInt(0x46434932);out.writeLong(pending.id.getMostSignificantBits());out.writeLong(pending.id.getLeastSignificantBits());out.writeLong(pending.createdAt);out.writeInt(pending.width);out.writeInt(pending.height);out.writeByte(pending.peers.size());for(String peer:pending.peers)out.writeUTF(relation(peer));out.writeInt(pending.png.length);out.write(pending.png);}
        atomic(root.resolve("image-pending.bin"),seal(bytes.toByteArray(),"image-pending-v1"));
    }
    public synchronized byte[] load()throws Exception {Path f=root.resolve("sync.bin");return Files.exists(f,LinkOption.NOFOLLOW_LINKS)?open(read(f,1024*1024),"sync-v1"):null;}
    public synchronized void save(byte[] data)throws Exception {if(data.length>1024*1024-28)throw new IOException("Sync state too large");atomic(root.resolve("sync.bin"),seal(data,"sync-v1"));}
    static final class HistoryRow {
        final UUID id,sourceId;final String sourceName,sourcePlatform,text;final long createdAt;
        HistoryRow(UUID id,UUID sourceId,String sourceName,String sourcePlatform,long createdAt,String text){this.id=id;this.sourceId=sourceId;this.sourceName=sourceName;this.sourcePlatform=sourcePlatform;this.createdAt=createdAt;this.text=text;}
    }
    synchronized void history(ClipboardSync.Entry entry)throws Exception {
        String fileName="history-"+entry.id+".bin";Path file=root.resolve(fileName);
        if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS)){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(DataOutputStream out=new DataOutputStream(bytes)){
                out.writeInt(0x46434832);out.writeLong(entry.id.getMostSignificantBits());out.writeLong(entry.id.getLeastSignificantBits());
                out.writeLong(entry.source.id.getMostSignificantBits());out.writeLong(entry.source.id.getLeastSignificantBits());
                out.writeUTF(entry.source.name);out.writeUTF(entry.source.platform);out.writeLong(entry.createdAt);byte[] text=entry.text.getBytes(StandardCharsets.UTF_8);out.writeInt(text.length);out.write(text);
            }
            atomic(file,seal(bytes.toByteArray(),fileName));
        }
        // Bound the history cache; durable core cursor separately suppresses replay.
        try(var stream=Files.list(root)){var history=stream.filter(p->p.getFileName().toString().matches("history-[0-9a-f-]{36}\\.bin")).sorted(Comparator.comparingLong(p->{try{return Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toMillis();}catch(IOException e){return Long.MAX_VALUE;}})).toList();int excess=history.size()-128;for(Path candidate:history){if(excess<=0)break;if(!candidate.equals(file)){Files.deleteIfExists(candidate);excess--;}}}
    }
    synchronized List<HistoryRow> historyRows()throws Exception {
        List<HistoryRow> rows=new ArrayList<>();try(var stream=Files.list(root)){for(Path file:stream.filter(p->p.getFileName().toString().matches("history-[0-9a-f-]{36}\\.bin")).toList()){
            String name=file.getFileName().toString();UUID fallback=UUID.fromString(name.substring(8,name.length()-4));byte[] plain=open(read(file,MAX_HISTORY_FILE),name);
            if(plain.length>=4&&ByteBuffer.wrap(plain,0,4).getInt()==0x46434832){
                try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))){in.readInt();UUID id=new UUID(in.readLong(),in.readLong()),source=new UUID(in.readLong(),in.readLong());String sourceName=in.readUTF(),platform=in.readUTF();long created=in.readLong();int n=in.readInt();if(n<1||n>ClipboardSync.MAX_BYTES||in.available()!=n)throw new IOException("Invalid history row");byte[] text=in.readNBytes(n);rows.add(new HistoryRow(id,source,sourceName,platform,created,new String(text,StandardCharsets.UTF_8)));}
            } else {rows.add(new HistoryRow(fallback,new UUID(0,0),"Unknown","unknown",Files.getLastModifiedTime(file).toMillis(),new String(plain,StandardCharsets.UTF_8)));}
        }}
        rows.sort(Comparator.comparingLong((HistoryRow row)->row.createdAt).reversed());return rows;
    }
    private static final int MAX_HISTORY_FILE=ClipboardSync.MAX_BYTES+1024;
}
