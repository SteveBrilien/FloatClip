using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using System.Threading;
using System.Windows;
using FloatClip.Desktop;

static class Program
{
    static int checks;
    static void Check(bool value,string label){if(!value)throw new Exception(label);checks++;}
    static void Release(object? value){if(value!=null&&Marshal.IsComObject(value))try{Marshal.FinalReleaseComObject(value);}catch{}}

    [STAThread]
    static int Main()
    {
        if(!OperatingSystem.IsWindows()){Console.Error.WriteLine("PowerPoint live check is Windows-only");return 2;}
        Type? powerPointType=Type.GetTypeFromProgID("PowerPoint.Application");
        if(powerPointType==null){Console.Error.WriteLine("Microsoft PowerPoint is not installed");return 3;}
        string root=Path.Combine(Path.GetTempPath(),"FloatClip-PowerPointLive-"+Guid.NewGuid().ToString("N"));
        dynamic? ppt=null,presentation=null,slide=null,original=null,pastedRange=null,pasted=null;
        try
        {
            Directory.CreateDirectory(root);
            ppt=Activator.CreateInstance(powerPointType)!;ppt.Visible=-1;
            presentation=ppt.Presentations.Add();slide=presentation.Slides.Add(1,12); // ppLayoutBlank
            original=slide.Shapes.AddShape(1,100f,100f,320f,120f); // msoShapeRectangle / AutoShape
            original.TextFrame.TextRange.Text="FloatClip editable shape";original.Copy();

            IReadOnlyDictionary<string,byte[]> office=new Dictionary<string,byte[]>();
            (byte[] Png,int Width,int Height)? image=null;
            Exception? last=null;
            for(int i=0;i<30&&(office.Count==0||image==null);i++)
            {
                try{var current=Clipboard.GetDataObject();office=OfficeClipboardData.Capture(current);image=ClipboardImages.Read(current);}
                catch(Exception e){last=e;}
                if(office.Count==0||image==null)Thread.Sleep(100);
            }
            Check(office.ContainsKey("Art::GVML ClipFormat"),"PowerPoint exposes an editable GVML stream accepted by FloatClip");
            Check(image!=null,"PowerPoint exposes a PNG/bitmap fallback preview"+(last==null?"":"; last clipboard error: "+last.Message));

            var vault=new ClipboardVault(Path.Combine(root,"Library"));
            var stored=vault.AddImage(image!.Value.Png,image.Value.Width,image.Value.Height,officeFormats:office);
            JsonObject row=stored["entries"]!.AsArray().OfType<JsonObject>().Last(c=>ClipboardVault.Kind(c)=="image"&&c["officeRef"]!=null);
            var restoredOffice=vault.ReadOfficeClipboardFormats(row);byte[] restoredPng=vault.ReadImage(row);
            Check(restoredOffice.ContainsKey("Art::GVML ClipFormat")&&restoredOffice["Art::GVML ClipFormat"].SequenceEqual(office["Art::GVML ClipFormat"]),"encrypted vault round-trip preserves exact editable Office bytes");

            var output=new DataObject();output.SetImage(ClipboardImages.Decode(restoredPng));output.SetData(ClipboardImages.PngFormat,new MemoryStream(restoredPng,false),false);OfficeClipboardData.Restore(output,restoredOffice);Clipboard.SetDataObject(output,true);
            Thread.Sleep(300);
            pastedRange=slide.Shapes.Paste();pasted=pastedRange.Item(1);
            int type=(int)pasted.Type,hasText=(int)pasted.HasTextFrame;string text=hasText!=0?(string)pasted.TextFrame.TextRange.Text:"";
            Check(type==1,"PowerPoint pasted an editable AutoShape rather than a picture/metafile; type="+type);
            Check(hasText!=0&&text=="FloatClip editable shape","PowerPoint preserved editable shape text after FloatClip storage/copy round-trip");
            Check((int)slide.Shapes.Count==2,"round-trip created one additional editable shape");
            Console.WriteLine("PASS PowerPoint live: "+checks+" checks; formats="+string.Join(",",restoredOffice.Keys)+"; pastedType="+type+"; text="+text);
            return 0;
        }
        catch(Exception e){Console.Error.WriteLine("FAIL PowerPoint live after "+checks+" checks: "+e);return 1;}
        finally
        {
            try{if(presentation!=null)presentation.Close();}catch{}
            try{if(ppt!=null)ppt.Quit();}catch{}
            Release(pasted);Release(pastedRange);Release(original);Release(slide);Release(presentation);Release(ppt);
            try{Directory.Delete(root,true);}catch{}
        }
    }
}
