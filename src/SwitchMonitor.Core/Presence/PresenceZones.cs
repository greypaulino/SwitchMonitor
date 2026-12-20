using System.Text.Json;

namespace SwitchMonitor.Core.Presence;

/// <summary>How strong one access point is heard (dBm) at a place.</summary>
public sealed record SignalRange(string Ap, int Low, int High);

/// <summary>A place of the home, known by what the phone hears there.</summary>
public sealed record Zone(string Name, IReadOnlyList<SignalRange> Signals);

/// <summary>
/// Places told apart by how strong the phone hears each access point of the home network in one scan. It says where the
/// PHONE is, by zones, not by metres.
/// </summary>
public static class Zones
{
    /// <summary>The name of the zone that matters: the place in front of this computer.</summary>
    public const string Computer = "pc";

    /// <summary>A reading this far outside what was learned still belongs to the place (on average over the access points).</summary>
    public const int Margin = 8;

    private const int FewScans = 2;      // an access point heard once while calibrating is a passing one
    private const int Unheard = Margin;  // what a learned, strong access point that is missing now counts as
    private const int Faint = -75;       // weaker than this, a scan misses it now and then

    /// <summary>The zone with these scans added to what it already had, or null when there are too few.</summary>
    public static Zone? Learn(Zone? known, string name, IEnumerable<IReadOnlyDictionary<string, int>> scans)
    {
        var heard = scans.SelectMany(s => s).GroupBy(s => s.Key).Where(g => g.Count() >= FewScans)
            .Select(g => new SignalRange(g.Key, g.Min(s => s.Value), g.Max(s => s.Value))).ToList();
        if (heard.Count == 0) return null;
        var all = (known?.Signals ?? []).Concat(heard).GroupBy(s => s.Ap)
            .Select(g => new SignalRange(g.Key, g.Min(s => s.Low), g.Max(s => s.High))).ToArray();
        return new Zone(name, all);
    }

    /// <summary>The learned place one scan belongs to, or null (somewhere else).</summary>
    public static string? Match(IEnumerable<Zone> zones, IReadOnlyDictionary<string, int> scan)
    {
        string? best = null;
        double bestDistance = double.MaxValue;
        foreach (var zone in zones)
        {
            double outside = 0, distance = 0;
            int counted = 0;
            bool shared = false;
            foreach (var signal in zone.Signals)
            {
                if (scan.TryGetValue(signal.Ap, out int rssi))
                {
                    shared = true;
                    outside += Math.Max(0, Math.Max(signal.Low - rssi, rssi - signal.High));
                    distance += Math.Abs(rssi - (signal.Low + signal.High) / 2.0);
                }
                else if (signal.High > Faint) { outside += Unheard; distance += Unheard; }
                else continue;
                counted++;
            }
            if (!shared || outside / counted > Margin || distance / counted >= bestDistance) continue;
            best = zone.Name;
            bestDistance = distance / counted;
        }
        return best;
    }

    public static string ToJson(IReadOnlyList<Zone> zones) => JsonSerializer.Serialize(zones);

    public static IReadOnlyList<Zone> Parse(string? json)
    {
        if (string.IsNullOrWhiteSpace(json)) return [];
        try
        {
            return JsonSerializer.Deserialize<List<Zone>>(json)?.Where(z => z is { Name: not null, Signals: not null }).ToArray() ?? [];
        }
        catch (JsonException) { return []; }
    }
}
