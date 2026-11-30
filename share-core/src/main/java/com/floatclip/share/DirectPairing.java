package com.floatclip.share;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * One-time pairing for a directly reachable IP path.
 *
 * Trust is established by a human comparing the same short authentication
 * string on both endpoints. An ephemeral P-256 ECDH secret encrypts the new
 * 32-byte relationship token, so a relay/MITM cannot learn that token merely
 * by forwarding the pairing traffic. The pairing socket itself is deliberately
 * separate from DirectTcp, which requires an already trusted token.
 */
public final class DirectPairing {
    private DirectPairing() {}
    public static final int MAGIC=0x46434450; // FCDP
    public static final int VERSION=1,NONCE_BYTES=32,TOKEN_BYTES=32,MAX_PUBLIC_KEY=256;
    private static final byte[] TRANSCRIPT_CONTEXT="FloatClip-Direct-Pair-v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] KEY_CONTEXT="FloatClip-Direct-Pair-Key-v1".getBytes(StandardCharsets.US_ASCII);
    public interface Verify { boolean confirm(String code) throws Exception; }
    public interface Persist { void save(byte[] token) throws Exception; }
    private static final SecureRandom RANDOM=new SecureRandom();

    private static final class Ephemeral {
        final KeyPair pair;final byte[] encoded;
        Ephemeral()throws Exception {KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"),RANDOM);pair=generator.generateKeyPair();encoded=pair.getPublic().getEncoded();if(encoded.length<64||encoded.length>MAX_PUBLIC_KEY)throw new GeneralSecurityException("Unexpected EC public key size");}
    }
    private static byte[] random(int n){byte[] value=new byte[n];RANDOM.nextBytes(value);return value;}
    private static void writeBlob(DataOutputStream out,byte[] value)throws IOException {if(value.length>MAX_PUBLIC_KEY)throw new IOException("Pairing public key too large");out.writeShort(value.length);out.write(value);}
    private static byte[] readBlob(DataInputStream in)throws IOException {int n=in.readUnsignedShort();if(n<64||n>MAX_PUBLIC_KEY)throw new IOException("Invalid pairing public key size");byte[] value=new byte[n];in.readFully(value);return value;}
    private static PublicKey publicKey(byte[] encoded)throws Exception {
        PublicKey key=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
        if(!(key instanceof ECPublicKey ec)||ec.getParams().getCurve().getField().getFieldSize()!=256||ec.getParams().getOrder().bitLength()!=256)throw new GeneralSecurityException("Pairing requires P-256");
        return key;
    }
    private static byte[] shared(PrivateKey local,byte[] remote)throws Exception {KeyAgreement agreement=KeyAgreement.getInstance("ECDH");agreement.init(local);agreement.doPhase(publicKey(remote),true);return agreement.generateSecret();}
    private static byte[] transcript(byte[] clientNonce,byte[] clientKey,byte[] serverNonce,byte[] serverKey)throws Exception {MessageDigest sha=MessageDigest.getInstance("SHA-256");sha.update(TRANSCRIPT_CONTEXT);sha.update(clientNonce);sha.update(clientKey);sha.update(serverNonce);sha.update(serverKey);return sha.digest();}
    private static String fingerprint(byte[] hash){StringBuilder text=new StringBuilder(19);for(int i=0;i<8;i++){if(i>0&&i%2==0)text.append(' ');text.append(String.format(Locale.ROOT,"%02X",hash[i]&255));}return text.toString();}
    private static byte[] hmac(byte[] key,byte[] value)throws Exception {Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(key,"HmacSHA256"));return mac.doFinal(value);}
    private static byte[] key(byte[] shared,byte[] transcript)throws Exception {byte[] prk=hmac(transcript,shared);byte[] input=Arrays.copyOf(KEY_CONTEXT,KEY_CONTEXT.length+1);input[input.length-1]=1;return hmac(prk,input);}
    private static byte[] crypt(int mode,byte[] key,byte[] nonce,byte[] input,byte[] aad)throws Exception {Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(aad);return cipher.doFinal(input);}
    private static int confirmation(InputStream in)throws IOException {int value=in.read();if(value<0)throw new EOFException("Pairing confirmation missing");if(value!=0&&value!=1)throw new IOException("Invalid pairing confirmation");return value;}

    public static byte[] accept(InputStream rawIn,OutputStream rawOut,Verify verify,Persist persist)throws Exception {
        DataInputStream in=new DataInputStream(rawIn);DataOutputStream out=new DataOutputStream(rawOut);
        if(in.readInt()!=MAGIC||in.readUnsignedByte()!=VERSION)throw new IOException("Unsupported direct pairing protocol");
        byte[] clientNonce=new byte[NONCE_BYTES];in.readFully(clientNonce);byte[] clientKey=readBlob(in);
        Ephemeral local=new Ephemeral();byte[] serverNonce=random(NONCE_BYTES);out.writeByte(VERSION);out.write(serverNonce);writeBlob(out,local.encoded);out.flush();
        byte[] transcript=transcript(clientNonce,clientKey,serverNonce,local.encoded),secret=shared(local.pair.getPrivate(),clientKey),sessionKey=key(secret,transcript);Arrays.fill(secret,(byte)0);
        boolean localAccepted=verify.confirm(fingerprint(transcript));out.write(localAccepted?1:0);out.flush();int remoteAccepted=confirmation(in);
        if(!localAccepted||remoteAccepted!=1)throw new IOException("Direct pairing rejected");
        byte[] token=random(TOKEN_BYTES),nonce=random(12),ciphertext=crypt(Cipher.ENCRYPT_MODE,sessionKey,nonce,token,transcript);Arrays.fill(sessionKey,(byte)0);
        out.write(nonce);out.writeShort(ciphertext.length);out.write(ciphertext);out.flush();
        if(confirmation(in)!=1)throw new IOException("Peer did not persist direct pairing");
        try{persist.save(token);}catch(Exception e){out.write(0);out.flush();Arrays.fill(token,(byte)0);throw e;}
        out.write(1);out.flush();return token;
    }

    public static byte[] connect(InputStream rawIn,OutputStream rawOut,Verify verify,Persist persist,Runnable remove)throws Exception {
        DataInputStream in=new DataInputStream(rawIn);DataOutputStream out=new DataOutputStream(rawOut);Ephemeral local=new Ephemeral();byte[] clientNonce=random(NONCE_BYTES);
        out.writeInt(MAGIC);out.writeByte(VERSION);out.write(clientNonce);writeBlob(out,local.encoded);out.flush();
        if(in.readUnsignedByte()!=VERSION)throw new IOException("Unsupported direct pairing protocol");byte[] serverNonce=new byte[NONCE_BYTES];in.readFully(serverNonce);byte[] serverKey=readBlob(in);
        byte[] transcript=transcript(clientNonce,local.encoded,serverNonce,serverKey),secret=shared(local.pair.getPrivate(),serverKey),sessionKey=key(secret,transcript);Arrays.fill(secret,(byte)0);
        boolean localAccepted=verify.confirm(fingerprint(transcript));out.write(localAccepted?1:0);out.flush();int remoteAccepted=confirmation(in);
        if(!localAccepted||remoteAccepted!=1)throw new IOException("Direct pairing rejected");
        byte[] nonce=new byte[12];in.readFully(nonce);int n=in.readUnsignedShort();if(n!=TOKEN_BYTES+16)throw new IOException("Invalid encrypted pairing token");byte[] ciphertext=new byte[n];in.readFully(ciphertext);
        byte[] token=crypt(Cipher.DECRYPT_MODE,sessionKey,nonce,ciphertext,transcript);Arrays.fill(sessionKey,(byte)0);if(token.length!=TOKEN_BYTES)throw new IOException("Invalid pairing token");
        try{persist.save(token);out.write(1);out.flush();}catch(Exception e){out.write(0);out.flush();Arrays.fill(token,(byte)0);throw e;}
        if(confirmation(in)!=1){try{remove.run();}catch(Exception ignored){}Arrays.fill(token,(byte)0);throw new IOException("Peer could not persist direct pairing");}
        return token;
    }
}
