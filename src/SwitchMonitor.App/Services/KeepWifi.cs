using System.Diagnostics;
using System.Net.NetworkInformation;
using System.Text.RegularExpressions;
using SwitchMonitor.Core.Diagnostics;

namespace SwitchMonitor.App.Services;

/// <summary>
/// A phone or tablet sharing its connection by the cable looks like a new wired network to Windows, which then leaves the Wi-Fi by itself:
/// the other devices of the group, on that Wi-Fi, lose this computer. This brings the Wi-Fi back. A network joined "by hand", as this is,
/// is left alone by Windows. Only right after a cable appears and only to the network this computer was on: a Wi-Fi the person leaves or
/// turns off at any other time stays that way.
/// </summary>
internal sealed class KeepWifi : IDisposable
{
    private readonly ICoreLog log;
    private readonly System.Threading.Timer timer;
    private (string Adapter, string Network)? last;
    private long lastSeen, cableAt, askedSsidAt;
    private bool cable;
    private int tries, busy;

    public KeepWifi(ICoreLog log)
    {
        this.log = log;
        cable = Cable();
        timer = new System.Threading.Timer(_ => Tick(), null, 0, 2000);
    }

    public void Dispose() => timer.Dispose();

    private void Tick()
    {
        if (Interlocked.Exchange(ref busy, 1) != 0) return;
        try
        {
            long now = Environment.TickCount64;
            bool wired = Cable();
            var wifi = Adapters().FirstOrDefault(a => a.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 && a.OperationalStatus == OperationalStatus.Up);
            if (wired && !cable) (cableAt, tries) = (now, 0);
            cable = wired;
            if (wifi is not null)
            {
                lastSeen = now;
                // Which network this is: asked now and then (it costs a process).
                if (last is null || last.Value.Adapter != wifi.Name || now - askedSsidAt > 30_000)
                {
                    askedSsidAt = now;
                    if (Ssid(Netsh("wlan", "show", "interfaces")) is { } name) last = (wifi.Name, name);
                }
                return;
            }
            // The Wi-Fi went away: was it because the cable came?
            if (!wired || last is not { } was || cableAt == 0 || now - cableAt > 30_000 || cableAt - lastSeen > 10_000 || tries >= 3) return;
            tries++;
            Netsh("wlan", "connect", $"name={was.Network}", $"interface={was.Adapter}");
            log.Write(LogLevel.Info, "A device shares its connection by the cable and Windows left the Wi-Fi: connecting it again, so the other devices still reach this computer.");
        }
        catch (Exception e) when (e is NetworkInformationException or InvalidOperationException or System.ComponentModel.Win32Exception) { }
        finally { Interlocked.Exchange(ref busy, 0); }
    }

    private static NetworkInterface[] Adapters() => NetworkInterface.GetAllNetworkInterfaces();

    /// <summary>A phone's cable network is up (Android: "Remote NDIS" or "NCM").</summary>
    private static bool Cable() => Adapters().Any(a => a.OperationalStatus == OperationalStatus.Up &&
        (a.Description.Contains("Remote NDIS", StringComparison.OrdinalIgnoreCase) || a.Description.Contains("UsbNcm", StringComparison.OrdinalIgnoreCase)));

    /// <summary>The "SSID" line of netsh, which is written the same in every language ("BSSID" is another one).</summary>
    private static string? Ssid(string text) => Regex.Match(text, @"^\s*SSID\s*:\s*(.+?)\s*$", RegexOptions.Multiline) is { Success: true } m ? m.Groups[1].Value : null;

    private static string Netsh(params string[] arguments)
    {
        var start = new ProcessStartInfo(System.IO.Path.Combine(Environment.SystemDirectory, "netsh.exe")) { RedirectStandardOutput = true, CreateNoWindow = true, UseShellExecute = false };
        foreach (string argument in arguments) start.ArgumentList.Add(argument);
        using var process = Process.Start(start);
        if (process is null) return "";
        string output = process.StandardOutput.ReadToEnd();
        process.WaitForExit(5000);
        return output;
    }
}
