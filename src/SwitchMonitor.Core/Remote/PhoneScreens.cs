using SwitchMonitor.Core.Diagnostics;
using SwitchMonitor.Core.Transports;
using SwitchMonitor.Core.Vcp;

namespace SwitchMonitor.Core.Remote;

/// <summary>
/// The screen of a phone or tablet of the home network, as a display with one control: brightness (0 to 100). The video on
/// it is somebody else's business (spacedesk, say). Nothing is asked and waited for: the device tells its level when it
/// changes, and a new level is sent to it.
/// </summary>
public sealed class PhoneScreenTransport(int percent, Action<int> send) : IMonitorTransport
{
    private volatile int level = Math.Clamp(percent, 0, 100);

    public string Id => "phone";
    public bool SupportsWrites => true;
    public bool SnapsToLevels => true;

    /// <summary>The level the device says it has.</summary>
    public void Told(int value) => level = Math.Clamp(value, 0, 100);

    public string? ReadCapabilities() => "(vcp(10))";

    public VcpValue Read(byte code) => code == VcpCode.Brightness
        ? new VcpValue((uint)level, 100) : throw new NotSupportedException("Only brightness.");

    public void Write(byte code, uint value)
    {
        if (code != VcpCode.Brightness) throw new NotSupportedException("Only brightness.");
        level = (int)Math.Min(value, 100);
        send(level);
    }

    public void Dispose() { }

    public static MonitorDevice Create(string phoneId, string name, PhoneScreenTransport transport, ICoreLog? log = null)
    {
        var identity = new MonitorIdentity($"phone:{phoneId}", name, $"phone:{phoneId}", "", null, false, true) { Label = name, RemoteComputer = name };
        return new MonitorDevice(identity, transport, null, log);
    }
}
