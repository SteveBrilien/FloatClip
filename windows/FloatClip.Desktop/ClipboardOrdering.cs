using System.Collections.Generic;
using System.Linq;
using System.Text.Json.Nodes;

namespace FloatClip.Desktop;

public static class ClipboardOrdering
{
    public const string Time="time";
    public const string Importance="importance";
    public static string Normalize(string? value)=>value==Time?Time:Importance;
    public static List<JsonObject> Order(IEnumerable<JsonObject> source,string mode)
    {
        mode=Normalize(mode);
        return (mode==Time
            ?source.OrderByDescending(c=>c["updatedAt"]!.GetValue<long>()).ThenByDescending(c=>c["createdAt"]!.GetValue<long>())
            :source.OrderByDescending(ClipboardVault.IsPinned).ThenByDescending(ClipboardVault.IsLocked).ThenByDescending(c=>c["updatedAt"]!.GetValue<long>()).ThenByDescending(c=>c["createdAt"]!.GetValue<long>())).ToList();
    }
}
