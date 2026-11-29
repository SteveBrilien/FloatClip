using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace FloatClip.Desktop;

public sealed partial class ClipboardVault
{
    public const int MaximumOfficeClipboardBytes=6*1024*1024;
    public const long MaximumOfficeStorageBytes=64L*1024*1024;
    public static readonly string[] OfficeClipboardFormatNames={
        "Art::GVML ClipFormat","Office Drawing Shape Format",
        "PowerPoint 12.0 Internal Slides","PowerPoint 14.0 Slides Package"
    };
    public static bool IsAllowedOfficeClipboardFormat(string format)=>OfficeClipboardFormatNames.Contains(format,StringComparer.Ordinal);

    sealed record OfficePayload(byte[] Bytes,JsonArray Formats,string Hash);
    string OfficePath(string reference)=>Path.Combine(imageDirectory,NormalizeImageRef(reference)+".office.bin");

    OfficePayload? PrepareOfficeClipboardFormats(IReadOnlyDictionary<string,byte[]>? formats)
    {
        if(formats==null||formats.Count==0)return null;
        var ordered=formats.OrderBy(p=>Array.IndexOf(OfficeClipboardFormatNames,p.Key)).ToArray();long raw=0;
        foreach(var pair in ordered)
        {
            if(!IsAllowedOfficeClipboardFormat(pair.Key))throw new IOException("Office 剪贴板格式不受支持");
            if(pair.Value==null||pair.Value.Length==0)throw new IOException("Office 剪贴板内容为空");
            raw+=pair.Value.Length;if(raw>MaximumOfficeClipboardBytes)throw new IOException("Office 剪贴板元素超过 6 MiB");
        }
        using var stream=new MemoryStream();using(var writer=new BinaryWriter(stream,Encoding.UTF8,true))
        {
            writer.Write(new byte[]{(byte)'F',(byte)'C',(byte)'O',(byte)'1'});writer.Write(ordered.Length);
            foreach(var pair in ordered)
            {
                byte[] name=Encoding.UTF8.GetBytes(pair.Key);if(name.Length is <1 or >128)throw new IOException("Office 剪贴板格式名称无效");
                writer.Write((ushort)name.Length);writer.Write(name);writer.Write(pair.Value.Length);writer.Write(pair.Value);
            }
        }
        byte[] packed=stream.ToArray();if(packed.Length>MaximumOfficeClipboardBytes+1024)throw new IOException("Office 剪贴板元素超过存储上限");
        var names=new JsonArray();foreach(var pair in ordered)names.Add(pair.Key);
        return new OfficePayload(packed,names,Convert.ToHexString(SHA256.HashData(packed)).ToLowerInvariant());
    }

    static IReadOnlyDictionary<string,byte[]> DecodeOfficePayload(byte[] packed,JsonObject entry)
    {
        if(packed.Length is <9 or >MaximumOfficeClipboardBytes+1024)throw new IOException("Office 剪贴板存储大小无效");
        using var stream=new MemoryStream(packed,false);using var reader=new BinaryReader(stream,Encoding.UTF8,false);
        if(!reader.ReadBytes(4).SequenceEqual(new byte[]{(byte)'F',(byte)'C',(byte)'O',(byte)'1'}))throw new IOException("Office 剪贴板存储头无效");
        int count=reader.ReadInt32();if(count<1||count>OfficeClipboardFormatNames.Length)throw new IOException("Office 剪贴板格式数量无效");
        var result=new Dictionary<string,byte[]>(StringComparer.Ordinal);long raw=0;
        for(int i=0;i<count;i++)
        {
            int nameLength=reader.ReadUInt16();if(nameLength is <1 or >128||stream.Length-stream.Position<nameLength+4)throw new IOException("Office 剪贴板格式损坏");
            string name=Encoding.UTF8.GetString(reader.ReadBytes(nameLength));if(!IsAllowedOfficeClipboardFormat(name)||result.ContainsKey(name))throw new IOException("Office 剪贴板格式无效");
            int length=reader.ReadInt32();if(length<=0||length>MaximumOfficeClipboardBytes||stream.Length-stream.Position<length)throw new IOException("Office 剪贴板内容损坏");
            byte[] bytes=reader.ReadBytes(length);raw+=bytes.Length;if(raw>MaximumOfficeClipboardBytes)throw new IOException("Office 剪贴板元素超过 6 MiB");result.Add(name,bytes);
        }
        if(stream.Position!=stream.Length)throw new IOException("Office 剪贴板尾部数据无效");
        var declared=entry["officeFormats"] as JsonArray??throw new IOException("Office 剪贴板格式表缺失");
        var names=result.Keys.ToArray();if(declared.Count!=names.Length||!declared.Select(n=>n?.GetValue<string>()??"").SequenceEqual(names))throw new IOException("Office 剪贴板格式表不一致");
        return result;
    }

    void WriteOfficeBlob(string reference,byte[] packed)
    {
        string destination=OfficePath(reference),temporary=destination+"."+Guid.NewGuid().ToString("N")+".tmp";byte[] cipher=protect(packed);
        try{using(var stream=new FileStream(temporary,FileMode.CreateNew,FileAccess.Write,FileShare.None)){stream.Write(cipher);stream.Flush(true);}File.Move(temporary,destination,true);}
        finally{if(File.Exists(temporary))File.Delete(temporary);}
    }
    void DeleteOfficeBlob(string reference){try{string file=OfficePath(reference);if(File.Exists(file))File.Delete(file);}catch{}}

    byte[] ReadOfficePacked(JsonObject entry)
    {
        string reference=entry["officeRef"]?.GetValue<string>()??throw new IOException("Office 剪贴板引用缺失");
        string expected=entry["officeSha256"]?.GetValue<string>()??throw new IOException("Office 剪贴板校验信息缺失");
        string file=OfficePath(reference);
        if(!File.Exists(file)&&recoveryDirectory!=null)return Locked(()=>File.Exists(file)?DecodeOfficeBlob(file,entry,expected):RestoreMissingOffice(file,entry,expected));
        return DecodeOfficeBlob(file,entry,expected);
    }

    byte[] DecodeOfficeBlob(string file,JsonObject entry,string expected)
    {
        if(!File.Exists(file)||new FileInfo(file).Length>MaximumOfficeClipboardBytes+65536)throw new IOException("Office 剪贴板存储缺失或大小无效");
        byte[] packed;try{packed=unprotect(File.ReadAllBytes(file));}catch{throw new IOException("Office 剪贴板无法解密，请保留本机数据");}
        if(packed.Length!=entry["officeBytes"]!.GetValue<long>()||!CryptographicOperations.FixedTimeEquals(SHA256.HashData(packed),Convert.FromHexString(expected)))throw new IOException("Office 剪贴板校验失败，请保留本机数据");
        _=DecodeOfficePayload(packed,entry);return packed;
    }

    public IReadOnlyDictionary<string,byte[]> ReadOfficeClipboardFormats(JsonObject entry)
    {
        if(entry["officeRef"]==null)return new Dictionary<string,byte[]>(StringComparer.Ordinal);
        return DecodeOfficePayload(ReadOfficePacked(entry),entry);
    }

    static long ValidateOfficeMetadata(JsonObject entry,Dictionary<string,long> sizes,Dictionary<string,string> hashes)
    {
        bool any=entry["officeRef"]!=null||entry["officeSha256"]!=null||entry["officeBytes"]!=null||entry["officeFormats"]!=null;
        if(!any)return 0;
        string imageRef=entry["imageRef"]?.GetValue<string>()??"",reference=entry["officeRef"]?.GetValue<string>()??"",hash=entry["officeSha256"]?.GetValue<string>()??"";long bytes=entry["officeBytes"]?.GetValue<long>()??0;
        if(reference!=imageRef||reference.Length!=32||!System.Text.RegularExpressions.Regex.IsMatch(reference,"^[0-9a-fA-F]{32}$")||hash.Length!=64||!System.Text.RegularExpressions.Regex.IsMatch(hash,"^[0-9a-f]{64}$")||bytes<9||bytes>MaximumOfficeClipboardBytes+1024)throw new IOException("Office 剪贴板记录格式无效");
        var formats=entry["officeFormats"] as JsonArray??throw new IOException("Office 剪贴板格式表缺失");
        var names=formats.Select(n=>n?.GetValue<string>()??"").ToArray();if(names.Length<1||names.Length>OfficeClipboardFormatNames.Length||names.Distinct(StringComparer.Ordinal).Count()!=names.Length||names.Any(n=>!IsAllowedOfficeClipboardFormat(n)))throw new IOException("Office 剪贴板格式表无效");
        string normalized=NormalizeImageRef(reference);if(sizes.TryGetValue(normalized,out long prior)&&(prior!=bytes||hashes[normalized]!=hash))throw new IOException("Office 剪贴板引用信息不一致");sizes[normalized]=bytes;hashes[normalized]=hash;return bytes;
    }
}
