namespace SwitchMonitor.Core.Sharing;

/// <summary>A way for the pointer from one place to another that is not a straight line at one speed: it bends, a different way
/// every time, starts and ends slowly and trembles a little on the way.</summary>
public static class PointerPath
{
    public static IReadOnlyList<(double X, double Y)> Organic(double fromX, double fromY, double toX, double toY, int steps, Random random)
    {
        steps = Math.Max(steps, 1);
        double dx = toX - fromX, dy = toY - fromY;
        double length = Math.Sqrt(dx * dx + dy * dy);
        double sideX = length > 0 ? -dy / length : 0, sideY = length > 0 ? dx / length : 0;
        // The two bends: a share of the way along the line and some way off to one side of it.
        (double X, double Y) Bend(double along)
        {
            double off = (random.NextDouble() * 0.17 + 0.05) * length * (random.Next(2) == 0 ? -1 : 1);
            return (fromX + dx * along + sideX * off, fromY + dy * along + sideY * off);
        }
        var a = Bend(0.2 + random.NextDouble() * 0.2);
        var b = Bend(0.6 + random.NextDouble() * 0.2);
        var points = new List<(double X, double Y)>(steps);
        for (int i = 1; i < steps; i++)
        {
            double t = (double)i / steps;
            t = t * t * (3 - 2 * t);
            double u = 1 - t;
            double tremble = Math.Sin(Math.PI * t) * 1.5;
            points.Add((u * u * u * fromX + 3 * u * u * t * a.X + 3 * u * t * t * b.X + t * t * t * toX + (random.NextDouble() - 0.5) * tremble,
                u * u * u * fromY + 3 * u * u * t * a.Y + 3 * u * t * t * b.Y + t * t * t * toY + (random.NextDouble() - 0.5) * tremble));
        }
        points.Add((toX, toY));
        return points;
    }
}
