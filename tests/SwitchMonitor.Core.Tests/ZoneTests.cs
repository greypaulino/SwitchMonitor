using SwitchMonitor.Core.Presence;

namespace SwitchMonitor.Core.Tests;

internal static class ZoneTests
{
    // Real readings of the walk of 16/12/2026: in front of the computer (twice), beside the router, at the access point upstairs.
    private static readonly int[] Computer = [-58, -58, -58, -57, -54, -55, -57, -52, -54, -62, -54, -53, -60, -54, -51, -55, -57];
    private static readonly int[] ComputerAgain = [-62, -57, -56, -63, -64, -67, -59, -63, -66, -65, -63, -62, -64, -63, -66];
    private static readonly int[] Router = [-33, -34, -32, -16, -19, -18, -16, -17, -14, -15, -14];
    private static readonly int[] Upstairs = [-22, -24, -35, -31, -38, -40, -32, -34, -29, -28, -33, -38, -30];

    private static IReadOnlyDictionary<string, int> Scan(string ap, int rssi) => new Dictionary<string, int> { [ap] = rssi };

    private static IReadOnlyList<Zone> Learned() =>
    [
        Zones.Learn(null, Zones.Computer, Computer.Select(v => Scan("f4", v)))!,
        Zones.Learn(null, "router", Router.Select(v => Scan("f8", v)))!,
        Zones.Learn(null, "upstairs", Upstairs.Select(v => Scan("29", v)))!
    ];

    [Test]
    public static void WhatWasLearnedSurvivesARestart()
    {
        var saved = new Settings.AppSettings { PresenceZones = Zones.ToJson(Learned()), PresencePhone = "p1", PresenceDim = true, PresenceDimLevel = 25 };
        var back = Settings.AppSettings.Parse(saved.ToJson());
        Assert.Equal(saved.PresenceZones, back.PresenceZones);
        Assert.Equal("p1", back.PresencePhone);
        Assert.True(back.PresenceDim && back.PresenceDimLevel == 25, "dim settings");
    }

    [Test]
    public static void TheSecondVisitToTheComputerIsStillTheComputer()
    {
        var zones = Learned();
        Assert.True(ComputerAgain.All(v => Zones.Match(zones, Scan("f4", v)) == Zones.Computer), "same seat, another moment");
        Assert.True(Router.All(v => Zones.Match(zones, Scan("f8", v)) == "router"), "router");
        Assert.True(Upstairs.All(v => Zones.Match(zones, Scan("29", v)) == "upstairs"), "upstairs");
        Assert.True(Zones.Match(zones, Scan("f4", -20)) is null && Zones.Match(zones, Scan("other", -58)) is null, "somewhere else");
        Assert.Equal(3, Zones.Parse(Zones.ToJson(zones)).Count);
        Assert.True(Zones.Learn(null, "x", [Scan("f4", -50)]) is null, "one scan is too few");
    }

    [Test]
    public static void OneAccessPointMissedByAScanDoesNotMeanAway()
    {
        var both = Enumerable.Range(0, 3).Select(i => (IReadOnlyDictionary<string, int>)new Dictionary<string, int> { ["f4"] = -56 - i, ["f8"] = -58 - i });
        var zone = Zones.Learn(null, Zones.Computer, both)!;
        Assert.Equal(Zones.Computer, Zones.Match([zone], Scan("f4", -57)));
        Assert.True(Zones.Match([zone], Scan("f4", -30)) is null, "much closer to the router");
    }

}
