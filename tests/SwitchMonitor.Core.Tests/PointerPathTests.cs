using SwitchMonitor.Core.Sharing;

namespace SwitchMonitor.Core.Tests;

internal static class PointerPathTests
{
    [Test]
    public static void EndsExactlyOnTheTargetAfterBendingAwayFromTheStraightLine()
    {
        var path = PointerPath.Organic(0, 0, 1000, 0, 80, new Random(1));
        Assert.Equal(80, path.Count);
        Assert.Equal(1000d, path[^1].X);
        Assert.Equal(0d, path[^1].Y);
        Assert.True(path.Max(p => Math.Abs(p.Y)) > 20, "it bends");
    }

    [Test]
    public static void EveryWayIsDifferent()
    {
        var one = PointerPath.Organic(100, 100, 900, 700, 50, new Random(1));
        var two = PointerPath.Organic(100, 100, 900, 700, 50, new Random(2));
        Assert.True(Enumerable.Range(0, 50).Any(i => Math.Abs(one[i].X - two[i].X) + Math.Abs(one[i].Y - two[i].Y) > 5), "two seeds, two ways");
    }

    [Test]
    public static void StandingOnTheTargetStaysThere()
    {
        var path = PointerPath.Organic(5, 5, 5, 5, 10, new Random(3));
        Assert.True(path.All(p => Math.Abs(p.X - 5) < 2 && Math.Abs(p.Y - 5) < 2), "no wandering");
    }
}

internal static class PointerMarksTests
{
    [Test]
    public static void WhereARecordingBeganSurvivesARestart()
    {
        string path = Path.Combine(Path.GetTempPath(), $"marks-{Guid.NewGuid():N}.json");
        try
        {
            new PointerMarks(path).Set(7, 100, -20);
            Assert.True(new PointerMarks(path).TryGet(7, out var at), "kept");
            Assert.Equal(100d, at.X);
            Assert.Equal(-20d, at.Y);
            Assert.True(!new PointerMarks(path).TryGet(8, out _), "another recording has none");
        }
        finally { File.Delete(path); }
    }
}

internal static class MouseTakeTests
{
    [Test]
    public static void KeepsPlacesFromTheStartAndPutsTheLastPlaceBeforeAClick()
    {
        var take = new MouseTake(500, 300);
        take.Move(0, 510, 300);
        take.Move(5, 520, 310);    // too soon after the last one: held back
        take.Button(8, "l", true);
        var steps = take.Finish();
        Assert.Equal(3, steps.Count);
        Assert.Equal(20, (int)steps[1]!["op"]!["dx"]!);
        Assert.Equal(10, (int)steps[1]!["op"]!["dy"]!);
        Assert.Equal("btn", (string)steps[2]!["op"]!["op"]!);
    }
}
