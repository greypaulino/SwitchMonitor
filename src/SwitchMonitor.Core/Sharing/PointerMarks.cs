using System.Text.Json;

namespace SwitchMonitor.Core.Sharing;

/// <summary>Where the pointer was when each recording of a phone's mouse began, kept on this computer across restarts.</summary>
public sealed class PointerMarks
{
    private const int Kept = 40;
    private readonly string path;
    private readonly Dictionary<long, double[]> marks = new();

    public PointerMarks(string path)
    {
        this.path = path;
        try
        {
            if (File.Exists(path))
                foreach (var (id, at) in JsonSerializer.Deserialize<Dictionary<long, double[]>>(File.ReadAllText(path)) ?? new())
                    if (at is { Length: 2 }) marks[id] = at;
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException) { }
    }

    public void Set(long id, double x, double y)
    {
        marks[id] = [x, y];
        // The ids are the times the recordings were made: the oldest go first.
        while (marks.Count > Kept) marks.Remove(marks.Keys.Min());
        try { File.WriteAllText(path, JsonSerializer.Serialize(marks)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    public bool TryGet(long id, out (double X, double Y) at)
    {
        bool found = marks.TryGetValue(id, out var p);
        at = found ? (p![0], p[1]) : default;
        return found;
    }
}
