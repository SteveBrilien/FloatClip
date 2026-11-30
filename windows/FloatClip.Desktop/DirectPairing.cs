using System;
using System.Buffers.Binary;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace FloatClip.Share;

/** One-time direct-IP pairing. Human SAS verification is mandatory. */
public static class DirectPairing
{
    public const int Magic=0x46434450,Version=1,NonceBytes=32,TokenBytes=32;
    static readonly byte[] TranscriptContext=Encoding.ASCII.GetBytes("FloatClip-Direct-Pair-v1");
    static readonly byte[] KeyContext=Encoding.ASCII.GetBytes("FloatClip-Direct-Pair-Key-v1");
    static void WriteU16(Stream s,int value){Span<byte>b=stackalloc byte[2];BinaryPrimitives.WriteUInt16BigEndian(b,(ushort)value);s.Write(b);}
    static int ReadU16(Stream s){Span<byte>b=stackalloc byte[2];s.ReadExactly(b);return BinaryPrimitives.ReadUInt16BigEndian(b);}
    static void WriteInt(Stream s,int value){Span<byte>b=stackalloc byte[4];BinaryPrimitives.WriteInt32BigEndian(b,value);s.Write(b);}
    static int ReadInt(Stream s){Span<byte>b=stackalloc byte[4];s.ReadExactly(b);return BinaryPrimitives.ReadInt32BigEndian(b);}
    static void Blob(Stream s,byte[] value){if(value.Length is <64 or >256)throw new IOException("直连配对公钥无效");WriteU16(s,value.Length);s.Write(value);}
    static byte[] Blob(Stream s){int n=ReadU16(s);if(n is <64 or >256)throw new IOException("直连配对公钥无效");byte[] b=new byte[n];s.ReadExactly(b);return b;}
    static byte Confirm(Stream s){int v=s.ReadByte();if(v is not(0 or 1))throw new IOException("直连配对确认无效");return (byte)v;}
    static ECDiffieHellman Remote(byte[] spki){var key=ECDiffieHellman.Create();key.ImportSubjectPublicKeyInfo(spki,out int used);if(used!=spki.Length)throw new IOException("直连配对公钥无效");var p=key.ExportParameters(false);if(p.Q.X?.Length!=32||p.Q.Y?.Length!=32)throw new IOException("直连配对必须使用 P-256");return key;}
    static byte[] Transcript(byte[] clientNonce,byte[] clientKey,byte[] serverNonce,byte[] serverKey){using var sha=IncrementalHash.CreateHash(HashAlgorithmName.SHA256);sha.AppendData(TranscriptContext);sha.AppendData(clientNonce);sha.AppendData(clientKey);sha.AppendData(serverNonce);sha.AppendData(serverKey);return sha.GetHashAndReset();}
    static byte[] Hmac(byte[] key,byte[] value){using var h=new HMACSHA256(key);return h.ComputeHash(value);}
    static byte[] SessionKey(byte[] shared,byte[] transcript){byte[] prk=Hmac(transcript,shared);byte[] info=new byte[KeyContext.Length+1];KeyContext.CopyTo(info,0);info[^1]=1;try{return Hmac(prk,info);}finally{CryptographicOperations.ZeroMemory(prk);}}
    static string Fingerprint(byte[] transcript){string raw=Convert.ToHexString(transcript.AsSpan(0,8));return raw[..4]+" "+raw[4..8]+" "+raw[8..12]+" "+raw[12..16];}
    static byte[] Encrypt(byte[] key,byte[] nonce,byte[] plain,byte[] aad){byte[] cipher=new byte[plain.Length],tag=new byte[16],all=new byte[plain.Length+16];using(var aes=new AesGcm(key,16))aes.Encrypt(nonce,plain,cipher,tag,aad);cipher.CopyTo(all,0);tag.CopyTo(all,cipher.Length);return all;}
    static byte[] Decrypt(byte[] key,byte[] nonce,byte[] all,byte[] aad){if(all.Length<16)throw new IOException("直连配对密文无效");byte[] plain=new byte[all.Length-16];using(var aes=new AesGcm(key,16))aes.Decrypt(nonce,all.AsSpan(0,plain.Length),all.AsSpan(plain.Length,16),plain,aad);return plain;}

    public static byte[] Accept(Stream stream,Func<string,bool> verify,Action<byte[]> persist)
    {
        if(ReadInt(stream)!=Magic||stream.ReadByte()!=Version)throw new IOException("不支持的直连配对协议");byte[] clientNonce=new byte[NonceBytes];stream.ReadExactly(clientNonce);byte[] clientKey=Blob(stream);
        using var local=ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);byte[] localKey=local.ExportSubjectPublicKeyInfo(),serverNonce=RandomNumberGenerator.GetBytes(NonceBytes);stream.WriteByte(Version);stream.Write(serverNonce);Blob(stream,localKey);stream.Flush();
        byte[] transcript=Transcript(clientNonce,clientKey,serverNonce,localKey),shared;using(var remote=Remote(clientKey))shared=local.DeriveRawSecretAgreement(remote.PublicKey);byte[] sessionKey=SessionKey(shared,transcript);CryptographicOperations.ZeroMemory(shared);
        bool accepted=verify(Fingerprint(transcript));stream.WriteByte(accepted?(byte)1:(byte)0);stream.Flush();byte remoteAccepted=Confirm(stream);if(!accepted||remoteAccepted!=1){CryptographicOperations.ZeroMemory(sessionKey);throw new IOException("直连配对已拒绝");}
        byte[] token=RandomNumberGenerator.GetBytes(TokenBytes),nonce=RandomNumberGenerator.GetBytes(12),encrypted;try{encrypted=Encrypt(sessionKey,nonce,token,transcript);}finally{CryptographicOperations.ZeroMemory(sessionKey);}stream.Write(nonce);WriteU16(stream,encrypted.Length);stream.Write(encrypted);stream.Flush();
        if(Confirm(stream)!=1){CryptographicOperations.ZeroMemory(token);throw new IOException("对端未保存直连授权");}
        try{persist(token);}catch{stream.WriteByte(0);stream.Flush();CryptographicOperations.ZeroMemory(token);throw;}stream.WriteByte(1);stream.Flush();return token;
    }

    public static byte[] Connect(Stream stream,Func<string,bool> verify,Action<byte[]> persist,Action remove)
    {
        using var local=ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);byte[] localKey=local.ExportSubjectPublicKeyInfo(),clientNonce=RandomNumberGenerator.GetBytes(NonceBytes);
        WriteInt(stream,Magic);stream.WriteByte(Version);stream.Write(clientNonce);Blob(stream,localKey);stream.Flush();
        if(stream.ReadByte()!=Version)throw new IOException("不支持的直连配对协议");byte[] serverNonce=new byte[NonceBytes];stream.ReadExactly(serverNonce);byte[] serverKey=Blob(stream);
        byte[] transcript=Transcript(clientNonce,localKey,serverNonce,serverKey),shared;using(var remote=Remote(serverKey))shared=local.DeriveRawSecretAgreement(remote.PublicKey);byte[] sessionKey=SessionKey(shared,transcript);CryptographicOperations.ZeroMemory(shared);
        bool accepted=verify(Fingerprint(transcript));stream.WriteByte(accepted?(byte)1:(byte)0);stream.Flush();byte remoteAccepted=Confirm(stream);if(!accepted||remoteAccepted!=1)throw new IOException("直连配对已拒绝");
        byte[] nonce=new byte[12];stream.ReadExactly(nonce);int n=ReadU16(stream);if(n!=TokenBytes+16)throw new IOException("直连配对令牌无效");byte[] encrypted=new byte[n];stream.ReadExactly(encrypted);byte[] token;
        try{token=Decrypt(sessionKey,nonce,encrypted,transcript);}finally{CryptographicOperations.ZeroMemory(sessionKey);}if(token.Length!=TokenBytes)throw new IOException("直连配对令牌无效");
        try{persist(token);stream.WriteByte(1);stream.Flush();}catch{stream.WriteByte(0);stream.Flush();CryptographicOperations.ZeroMemory(token);throw;}
        if(Confirm(stream)!=1){try{remove();}catch{}CryptographicOperations.ZeroMemory(token);throw new IOException("对端未能保存直连授权");}return token;
    }
}

public static class DirectPairingTransport
{
    public static async Task PairAsync(IPAddress address,int port,Func<string,bool> verify,Action<byte[]> persist,Action remove,CancellationToken cancellation)
    {
        if(address.Equals(IPAddress.Any)||address.Equals(IPAddress.IPv6Any)||address.IsIPv6Multicast||address.AddressFamily==AddressFamily.InterNetwork&&address.GetAddressBytes()[0] is >=224 and <=239||port is <1024 or >65535)throw new IOException("直连配对地址无效");
        using var client=new TcpClient(address.AddressFamily){NoDelay=true};using var deadline=CancellationTokenSource.CreateLinkedTokenSource(cancellation);deadline.CancelAfter(TimeSpan.FromSeconds(75));
        await client.ConnectAsync(address,port,deadline.Token);using var close=deadline.Token.Register(()=>{try{client.Dispose();}catch{}});var stream=client.GetStream();stream.ReadTimeout=75000;stream.WriteTimeout=75000;
        await Task.Run(()=>DirectPairing.Connect(stream,verify,persist,remove),deadline.Token);
    }
}
