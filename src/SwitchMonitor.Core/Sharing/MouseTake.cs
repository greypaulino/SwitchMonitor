using System.Text.Json.Nodes;

namespace SwitchMonitor.Core.Sharing;

/// <summary>
/// This computer's mouse written down for a paired phone to keep: each step is {"t": milliseconds, "op": input}. Movement is kept as
/// the place reached from where the recording began ("to"), so playing it back cannot drift.
/// </summary>
public sealed class MouseTake
{
    private const int MaxSteps = 15000, MoveEvery = 16;
    private readonly JsonArray steps = new();
    private readonly int startX, startY;
    private int x, y;
    private long movedAt = -MoveEvery;
    private bool pending;
    private long pendingAt;

    public MouseTake(int startX, int startY) { this.startX = x = startX; this.startY = y = startY; }

    public void Move(long at, int toX, int toY)
    {
        if (toX == x && toY == y) return;
        x = toX; y = toY;
        pending = true; pendingAt = at;
        if (at - movedAt >= MoveEvery) Flush();
    }

    public void Button(long at, string button, bool down)
    {
        Flush();
        Add(at, new JsonObject { ["op"] = "btn", ["b"] = button, ["down"] = down });
    }

    public void Wheel(long at, int delta, bool horizontal)
    {
        Flush();
        Add(at, new JsonObject { ["op"] = "wheel", ["d"] = delta, ["h"] = horizontal });
    }

    public JsonArray Finish()
    {
        Flush();
        return steps;
    }

    private void Flush()
    {
        if (!pending) return;
        pending = false;
        movedAt = pendingAt;
        Add(pendingAt, new JsonObject { ["op"] = "to", ["dx"] = x - startX, ["dy"] = y - startY });
    }

    private void Add(long at, JsonObject op)
    {
        if (steps.Count < MaxSteps) steps.Add(new JsonObject { ["t"] = at, ["op"] = op });
    }
}
