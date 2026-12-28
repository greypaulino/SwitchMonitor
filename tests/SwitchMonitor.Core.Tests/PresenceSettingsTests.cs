using SwitchMonitor.Core.Settings;

namespace SwitchMonitor.Core.Tests;

internal static class PresenceSettingsTests
{
    [Test]
    public static void DimIsKept()
    {
        var back = AppSettings.Parse(new AppSettings { PresenceDim = true, PresenceDimLevel = 25 }.ToJson());
        Assert.True(back.PresenceDim, "dim");
        Assert.Equal(25, back.PresenceDimLevel);
    }
}
