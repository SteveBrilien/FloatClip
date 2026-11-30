using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;

namespace FloatClip.Share;

public enum DirectPath { Lan, P2P, Tailscale, Manual }

/** A route candidate is deliberately separate from the authenticated peer identity. */
public sealed record DirectEndpoint
{
    public IPAddress Address{get;}
    public int Port{get;}
    public DirectPath Path{get;}
    public DirectEndpoint(IPAddress address,int port,DirectPath path)
    {
        if(address==null||address.Equals(IPAddress.Any)||address.Equals(IPAddress.IPv6Any)||IsMulticast(address)||port is <1024 or >65535)
            throw new ArgumentException("Invalid direct endpoint");
        Address=address;Port=port;Path=path;
    }
    static bool IsMulticast(IPAddress address)
    {
        if(address.AddressFamily==AddressFamily.InterNetworkV6)return address.IsIPv6Multicast;
        byte[] b=address.GetAddressBytes();return b.Length==4&&b[0] is >=224 and <=239;
    }
    public IPEndPoint Socket=>new(Address,Port);
    public string Label=>"DIRECT-"+Path.ToString().ToUpperInvariant();
    public string Encode()=>Path.ToString().ToLowerInvariant()+"|"+Address+"|"+Port;
    public static DirectEndpoint Parse(string value)
    {
        if(string.IsNullOrWhiteSpace(value)||value.Length>160)throw new IOException("直连地址无效");
        string[] p=value.Trim().Split('|');
        if(p.Length!=3||!Enum.TryParse<DirectPath>(p[0],true,out var path)||!IPAddress.TryParse(p[1],out var ip)||!int.TryParse(p[2],out int port))throw new IOException("直连地址无效");
        try{return new(ip,port,path);}catch(ArgumentException e){throw new IOException("直连地址无效",e);}
    }
}

/** Trusted TCP transport for already-paired peers. No discovery or first-pair occurs here. */
public static class DirectTcpTransport
{
    public sealed class Link: IDisposable
    {
        readonly TcpClient client;
        readonly TransportCrypto.SecureStream secure;
        public DirectEndpoint Endpoint{get;}
        public long HandshakeMilliseconds{get;}
        public Stream Stream=>secure.Stream;
        public string RelationKey=>secure.RelationKey;
        internal Link(TcpClient client,TransportCrypto.SecureStream secure,DirectEndpoint endpoint,long elapsed){this.client=client;this.secure=secure;Endpoint=endpoint;HandshakeMilliseconds=elapsed;}
        public void Dispose(){try{secure.Stream.Dispose();}finally{client.Dispose();}}
    }
    static void Timeout(int timeoutMs){if(timeoutMs is <100 or >30000)throw new ArgumentOutOfRangeException(nameof(timeoutMs));}
    public static async Task<Link> ConnectAsync(DirectEndpoint endpoint,byte[] token,int timeoutMs,CancellationToken cancellation=default)
    {
        Timeout(timeoutMs);if(token==null||token.Length!=TransportCrypto.TokenBytes)throw new ArgumentException("Invalid trusted credential");
        var client=new TcpClient(endpoint.Address.AddressFamily){NoDelay=true};var clock=Stopwatch.StartNew();
        using var deadline=CancellationTokenSource.CreateLinkedTokenSource(cancellation);deadline.CancelAfter(timeoutMs);
        using var close=deadline.Token.Register(()=>{try{client.Dispose();}catch{}});
        try
        {
            await client.ConnectAsync(endpoint.Address,endpoint.Port,deadline.Token);
            int remaining=Math.Max(100,timeoutMs-(int)clock.ElapsedMilliseconds);var stream=client.GetStream();stream.ReadTimeout=remaining;stream.WriteTimeout=remaining;
            var secure=TransportCrypto.Connect(stream,token);stream.ReadTimeout=180000;stream.WriteTimeout=180000;
            return new(client,secure,endpoint,clock.ElapsedMilliseconds);
        }
        catch(OperationCanceledException)when(!cancellation.IsCancellationRequested){client.Dispose();throw new IOException("直连超时");}
        catch{client.Dispose();throw;}
    }
    public static Link Accept(TcpClient client,Func<string,byte[]?> tokenLookup,int timeoutMs,DirectPath path=DirectPath.Manual)
    {
        Timeout(timeoutMs);client.NoDelay=true;var clock=Stopwatch.StartNew();var stream=client.GetStream();stream.ReadTimeout=timeoutMs;stream.WriteTimeout=timeoutMs;
        try
        {
            var secure=TransportCrypto.Accept(stream,tokenLookup);stream.ReadTimeout=180000;stream.WriteTimeout=180000;
            var remote=(IPEndPoint)client.Client.RemoteEndPoint!;return new(client,secure,new DirectEndpoint(remote.Address,remote.Port,path),clock.ElapsedMilliseconds);
        }
        catch{client.Dispose();throw;}
    }
}
