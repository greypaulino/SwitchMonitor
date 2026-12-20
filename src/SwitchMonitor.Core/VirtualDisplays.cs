using System.Runtime.InteropServices;
using SwitchMonitor.Core.Native;

namespace SwitchMonitor.Core;

/// <summary>
/// The displays spacedesk makes out of a phone or tablet. Windows uses them like any other (so the mouse map has them), but
/// there is no monitor behind them to command: what can be set is the brightness of the device itself, through its app.
/// </summary>
public static class VirtualDisplays
{
    public static bool IsSpacedesk(string? adapter) => adapter?.Contains("spacedesk", StringComparison.OrdinalIgnoreCase) == true;

    /// <summary>The spacedesk displays Windows is using now: GDI name and size in pixels.</summary>
    public static IReadOnlyList<(string Name, int Width, int Height)> Spacedesk()
    {
        var found = new List<(string, int, int)>();
        NativeMethods.MonitorEnumProc callback = (monitor, _, _, _) =>
        {
            var info = new NativeMethods.MONITORINFOEX { cbSize = (uint)Marshal.SizeOf<NativeMethods.MONITORINFOEX>() };
            if (NativeMethods.GetMonitorInfo(monitor, ref info) && IsSpacedesk(Diagnostics.BuiltInProbe.Adapter(info.szDevice)))
                found.Add((info.szDevice, info.right - info.left, info.bottom - info.top));
            return true;
        };
        NativeMethods.EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, callback, IntPtr.Zero);
        GC.KeepAlive(callback);
        return found;
    }

    /// <summary>
    /// The display with the size of a device's screen, held either way (that device is showing it), or null.
    /// <paramref name="taken"/>: displays already given to another device.
    /// </summary>
    public static string? Of(IEnumerable<(string Name, int Width, int Height)> displays, int width, int height, ICollection<string>? taken = null) =>
        width <= 0 || height <= 0 ? null : displays.FirstOrDefault(d => taken?.Contains(d.Name) != true
            && ((d.Width == width && d.Height == height) || (d.Width == height && d.Height == width))).Name;
}
