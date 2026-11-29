using System;
using System.Collections.Generic;
using System.IO;
using System.Windows;

namespace FloatClip.Desktop;

/**
 * PowerPoint puts an editable DrawingML/package format and one or more raster fallbacks on
 * the clipboard at the same time. Keep only known byte-stream Office formats: never persist
 * arbitrary OLE/COM objects or auto-converted clipboard values.
 */
public static class OfficeClipboardData
{
    static byte[]? ReadBytes(object? value,int remaining)
    {
        if(remaining<=0)return null;
        if(value is byte[] bytes)return bytes.Length<=remaining?(byte[])bytes.Clone():null;
        if(value is not Stream stream)return null;
        long old=0;
        try
        {
            if(stream.CanSeek){old=stream.Position;stream.Position=0;}
            using var output=new MemoryStream();var buffer=new byte[64*1024];int count;
            while((count=stream.Read(buffer,0,Math.Min(buffer.Length,remaining-(int)output.Length)))>0)
            {
                output.Write(buffer,0,count);
                if(output.Length>remaining)return null;
                if(output.Length==remaining&&stream.ReadByte()!=-1)return null;
            }
            return output.ToArray();
        }
        catch{return null;}
        finally{if(stream.CanSeek)try{stream.Position=old;}catch{}}
    }

    public static IReadOnlyDictionary<string,byte[]> Capture(IDataObject? data)
    {
        var result=new Dictionary<string,byte[]>(StringComparer.Ordinal);if(data==null)return result;
        int remaining=ClipboardVault.MaximumOfficeClipboardBytes;
        foreach(string format in ClipboardVault.OfficeClipboardFormatNames)
        {
            try
            {
                if(!data.GetDataPresent(format,false))continue;
                var bytes=ReadBytes(data.GetData(format,false),remaining);
                if(bytes==null||bytes.Length==0)continue;
                result[format]=bytes;remaining-=bytes.Length;
            }
            catch{/* An Office provider may revoke a delayed format while we enumerate it. */}
        }
        return result;
    }

    public static void Restore(DataObject data,IReadOnlyDictionary<string,byte[]> formats)
    {
        foreach(var pair in formats)
        {
            if(!ClipboardVault.IsAllowedOfficeClipboardFormat(pair.Key)||pair.Value.Length==0)continue;
            // PowerPoint's private clipboard formats are HGLOBAL/IStream-compatible byte data.
            // The stream remains owned by the DataObject until SetDataObject copies it to OLE.
            data.SetData(pair.Key,new MemoryStream(pair.Value,false),false);
        }
    }
}
