namespace SwitchMonitor.Core.Remote;

public enum PresenceChange { Arrived, Lost }

/// <summary>
/// Reconnection policy: which computers of the group are here. A drop shorter than <see cref="Grace"/> is not a departure (its
/// displays stay, locked, and nothing is announced); after that it is lost, and when it comes back it arrives again. Time is
/// passed in, so the rule can be tested.
/// </summary>
public sealed class PresenceTracker
{
    public static readonly TimeSpan Grace = TimeSpan.FromSeconds(6);

    private sealed class Peer { public string Name = ""; public DateTimeOffset? MissingSince; }
    private readonly Dictionary<string, Peer> present = [];

    /// <summary>Whether this computer counts as here (connected, or gone for less than the grace time).</summary>
    public bool IsPresent(string id) => present.ContainsKey(id);

    /// <summary>The computer said goodbye: it is gone at once, without the grace time. Null when it was not counted as here.</summary>
    public (PresenceChange Change, string Id, string Name)? Leave(string id) =>
        present.Remove(id, out var peer) ? (PresenceChange.Lost, id, peer.Name) : null;

    /// <summary>Its connection was closed (not merely silent): the program ended, so only <see cref="ClosedGrace"/> is waited.</summary>
    public void Closed(string id, DateTimeOffset now)
    {
        if (present.TryGetValue(id, out var peer)) peer.MissingSince ??= now - (Grace - ClosedGrace);
    }

    public static readonly TimeSpan ClosedGrace = TimeSpan.FromSeconds(1);

    /// <summary>Takes what is connected now and returns what changed since the last call.</summary>
    public IReadOnlyList<(PresenceChange Change, string Id, string Name)> Update(IEnumerable<(string Id, string Name)> connected, DateTimeOffset now)
    {
        var changes = new List<(PresenceChange, string, string)>();
        var seen = new HashSet<string>();
        foreach (var (id, name) in connected)
        {
            if (!seen.Add(id)) continue;
            if (present.TryGetValue(id, out var peer)) { peer.Name = name; peer.MissingSince = null; continue; }
            present[id] = new Peer { Name = name };
            changes.Add((PresenceChange.Arrived, id, name));
        }
        foreach (var (id, peer) in present.ToArray())
        {
            if (seen.Contains(id)) continue;
            peer.MissingSince ??= now;
            if (now - peer.MissingSince < Grace) continue;
            present.Remove(id);
            changes.Add((PresenceChange.Lost, id, peer.Name));
        }
        return changes;
    }
}
