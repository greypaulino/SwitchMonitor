namespace SwitchMonitor.Core.Sharing;

/// <summary>Something on screen the air mouse can hold on to, in pixels.</summary>
public readonly record struct SnapTarget(int Left, int Top, int Right, int Bottom)
{
    public double CenterX => (Left + Right) / 2.0;
    public double CenterY => (Top + Bottom) / 2.0;
    public long Area => (long)(Right - Left) * (Bottom - Top);

    public double DistanceTo(double x, double y)
    {
        double dx = Math.Max(Math.Max(Left - x, 0), x - Right), dy = Math.Max(Math.Max(Top - y, 0), y - Bottom);
        return Math.Sqrt(dx * dx + dy * dy);
    }
}

/// <summary>
/// The magnet of the air mouse. It is given where the hand points; it says what is held. Coming within <see cref="Catch"/> of a target
/// takes it, and it is only let go beyond <see cref="Release"/>, so a trembling hand does not jump in and out. Each one held is kept for
/// at least <see cref="Dwell"/> ms, and going on to a farther one passes through every one in between, one at a time, however fast the
/// hand went. In open space nothing is held and the pointer floats.
/// </summary>
public sealed class SnapMagnet
{
    public const double Catch = 30, Release = 80, Resist = 30, Past = 14;
    public const long Dwell = 130;

    private long since;

    public SnapTarget? Held { get; private set; }

    public SnapTarget? Aim(double x, double y, IReadOnlyList<SnapTarget> targets, long now)
    {
        SnapTarget? nearest = null;
        double best = double.MaxValue;
        foreach (var t in targets)
        {
            double d = t.DistanceTo(x, y);
            // Inside two at once (a button inside a row): the smaller one.
            if (d < best || (d == best && t.Area < nearest!.Value.Area)) { nearest = t; best = d; }
        }
        if (Held is { } held && targets.Contains(held))
        {
            double d = held.DistanceTo(x, y);
            bool stolen = nearest is { } n && n != held && (best + Resist < d || (best == 0 && d > Past) || (best == 0 && d == 0 && n.Area < held.Area));
            if (d <= Release && !stolen) return held;
            // Gone to open space: it floats at once.
            if (best > Catch) return Held = null;
            if (now - since < Dwell) return held;
            return Take(FirstOnTheWay(held, nearest!.Value, x, y, targets), now);
        }
        return best <= Catch ? Take(nearest!.Value, now) : Held = null;
    }

    private SnapTarget Take(SnapTarget target, long now)
    {
        since = now;
        Held = target;
        return target;
    }

    /// <summary>The first target the straight way from the one held to the hand runs into: none in between is skipped.</summary>
    private static SnapTarget FirstOnTheWay(SnapTarget held, SnapTarget end, double x, double y, IReadOnlyList<SnapTarget> targets)
    {
        double fromX = held.CenterX, fromY = held.CenterY;
        double reached = Progress(end);
        var first = end;
        foreach (var t in targets)
        {
            // Not itself, and not something that holds the start too (the row or bar it sits in).
            if (t == held || t.DistanceTo(fromX, fromY) == 0 || !Crosses(t, fromX, fromY, x, y)) continue;
            double at = Progress(t);
            if (at > 0 && at < reached) { reached = at; first = t; }
        }
        return first;

        double Progress(SnapTarget t) => (t.CenterX - fromX) * (x - fromX) + (t.CenterY - fromY) * (y - fromY);
    }

    private static bool Crosses(SnapTarget t, double x0, double y0, double x1, double y1)
    {
        double enter = 0, leave = 1;
        return Clip(x0, x1 - x0, t.Left, t.Right, ref enter, ref leave) && Clip(y0, y1 - y0, t.Top, t.Bottom, ref enter, ref leave);

        static bool Clip(double from, double step, double low, double high, ref double enter, ref double leave)
        {
            if (step == 0) return from >= low && from <= high;
            double a = (low - from) / step, b = (high - from) / step;
            enter = Math.Max(enter, Math.Min(a, b));
            leave = Math.Min(leave, Math.Max(a, b));
            return enter <= leave;
        }
    }

    public void Drop() => Held = null;
}
