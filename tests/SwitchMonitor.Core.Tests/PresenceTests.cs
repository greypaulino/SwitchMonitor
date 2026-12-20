using SwitchMonitor.Core.Remote;

namespace SwitchMonitor.Core.Tests;

internal static class PresenceTests
{
    private static readonly DateTimeOffset Start = new(2026, 12, 15, 12, 0, 0, TimeSpan.Zero);
    private static readonly (string, string)[] Laptop = [("a", "Laptop")];

    [Test]
    public static void AShortDropIsNotADeparture()
    {
        var tracker = new PresenceTracker();
        Assert.Equal(PresenceChange.Arrived, tracker.Update(Laptop, Start).Single().Change);
        Assert.Equal(0, tracker.Update([], Start.AddSeconds(1)).Count);
        Assert.True(tracker.IsPresent("a"), "still here during the grace time");
        Assert.Equal(0, tracker.Update(Laptop, Start.AddSeconds(4)).Count, "back in time: nothing to announce");
    }

    [Test]
    public static void AGoodbyeIsADepartureAtOnce()
    {
        var tracker = new PresenceTracker();
        tracker.Update(Laptop, Start);
        Assert.Equal(PresenceChange.Lost, tracker.Leave("a")!.Value.Change);
        Assert.True(!tracker.IsPresent("a"), "no grace time after a goodbye");
        Assert.True(tracker.Leave("a") is null, "said twice, lost once");
        Assert.Equal(PresenceChange.Arrived, tracker.Update(Laptop, Start.AddSeconds(8)).Single().Change);
    }

    [Test]
    public static void AClosedConnectionWaitsOnlyAMoment()
    {
        var tracker = new PresenceTracker();
        tracker.Update(Laptop, Start);
        tracker.Closed("a", Start);
        Assert.Equal(0, tracker.Update([], Start.AddMilliseconds(500)).Count);
        Assert.Equal(PresenceChange.Lost, tracker.Update([], Start + PresenceTracker.ClosedGrace).Single().Change);
    }

    [Test]
    public static void ALongAbsenceIsLostAndTheReturnIsAnnounced()
    {
        var tracker = new PresenceTracker();
        tracker.Update(Laptop, Start);
        tracker.Update([], Start.AddSeconds(1));
        var lost = tracker.Update([], Start.AddSeconds(1) + PresenceTracker.Grace).Single();
        Assert.Equal(PresenceChange.Lost, lost.Change);
        Assert.Equal("Laptop", lost.Name);
        Assert.True(!tracker.IsPresent("a"), "gone");
        Assert.Equal(PresenceChange.Arrived, tracker.Update(Laptop, Start.AddHours(3)).Single().Change);
    }
}
