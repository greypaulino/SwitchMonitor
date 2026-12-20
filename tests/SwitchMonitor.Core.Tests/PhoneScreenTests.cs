using SwitchMonitor.Core.Remote;

namespace SwitchMonitor.Core.Tests;

internal static class PhoneScreenTests
{
    [Test]
    public static void APhoneScreenIsADisplayWithBrightnessOnly()
    {
        var sent = new List<int>();
        var transport = new PhoneScreenTransport(40, sent.Add);
        using var device = PhoneScreenTransport.Create("p1", "Tablet", transport);
        Assert.True(device.IsControllable && device.Identity.IsRemote, "another device's screen");
        Assert.True(device.Supports(0x10) && !device.Supports(0x12), "brightness and nothing else");
        device.SetPercent(0x10, 70);
        Assert.Equal(70, sent.Single());
        Assert.Equal(70u, device.ReadOnce(0x10).Current);
        transport.Told(25);
        Assert.Equal(25u, device.ReadOnce(0x10).Current);
    }
}

internal static class VirtualDisplayTests
{
    [Test]
    public static void ASpacedeskDisplayIsTheScreenOfItsSizeHeldEitherWay()
    {
        Assert.True(VirtualDisplays.IsSpacedesk("spacedesk Graphics Adapter") && !VirtualDisplays.IsSpacedesk("Intel(R) HD Graphics 3000"), "by adapter");
        (string, int, int)[] displays = [("D3", 1640, 720)];
        Assert.Equal("D3", VirtualDisplays.Of(displays, 720, 1640));
        Assert.Equal("D3", VirtualDisplays.Of(displays, 1640, 720));
        Assert.True(VirtualDisplays.Of(displays, 1080, 2400) is null && VirtualDisplays.Of(displays, 0, 0) is null, "another screen");
        Assert.True(VirtualDisplays.Of(displays, 720, 1640, ["D3"]) is null, "one device per display");
    }
}
