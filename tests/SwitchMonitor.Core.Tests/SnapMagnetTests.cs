using SwitchMonitor.Core.Sharing;

namespace SwitchMonitor.Core.Tests;

internal static class SnapMagnetTests
{
    private static readonly SnapTarget A = new(100, 100, 140, 130), B = new(150, 100, 190, 130);

    [Test]
    public static void OpenSpaceHoldsNothing() => Assert.Equal<SnapTarget?>(null, new SnapMagnet().Aim(500, 500, [A, B], 0));

    [Test]
    public static void ComingCloseCatchesAndATrembleDoesNotLetGo()
    {
        var magnet = new SnapMagnet();
        Assert.Equal<SnapTarget?>(A, magnet.Aim(80, 115, [A], 0));
        Assert.Equal<SnapTarget?>(A, magnet.Aim(55, 115, [A], 0));
        Assert.Equal<SnapTarget?>(null, magnet.Aim(15, 115, [A], 0));
    }

    [Test]
    public static void ANeighbourWinsOnlyWhenClearlyNearer()
    {
        var magnet = new SnapMagnet();
        magnet.Aim(120, 115, [A, B], 0);
        Assert.Equal<SnapTarget?>(A, magnet.Aim(147, 115, [A, B], 0));
        Assert.Equal<SnapTarget?>(A, magnet.Aim(160, 115, [A, B], 100));
        // Only after staying there a moment.
        Assert.Equal<SnapTarget?>(B, magnet.Aim(160, 115, [A, B], 100 + SnapMagnet.Dwell));
    }

    [Test]
    public static void AFastMovePassesThroughEveryOneInBetween()
    {
        var c = new SnapTarget(200, 100, 240, 130);
        var bar = new SnapTarget(0, 90, 400, 140);
        var magnet = new SnapMagnet();
        magnet.Aim(120, 115, [bar, A, B, c], 0);
        Assert.Equal<SnapTarget?>(B, magnet.Aim(220, 115, [bar, A, B, c], SnapMagnet.Dwell));
        Assert.Equal<SnapTarget?>(c, magnet.Aim(220, 115, [bar, A, B, c], 2 * SnapMagnet.Dwell));
    }

    [Test]
    public static void TheSmallerOfTwoNestedOnesIsTaken()
    {
        var row = new SnapTarget(0, 90, 400, 140);
        Assert.Equal<SnapTarget?>(A, new SnapMagnet().Aim(120, 115, [row, A], 0));
    }
}
