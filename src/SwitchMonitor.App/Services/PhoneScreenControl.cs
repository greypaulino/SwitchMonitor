using System.Diagnostics;
using System.IO;
using SwitchMonitor.Core.Diagnostics;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Darkens the phone's own screen (lowest brightness; really switching it off freezes the picture and the touch) while its picture is still shown here, and brings it back. Only adb (USB debugging, the cable) can set that: Android lets
/// no app do it without the system permission. A fixed set of commands, run only when the person presses the key of the window.
/// While it is off, the phone is kept awake (stay-awake-while-charging) so it does not fall asleep and cut the picture; that setting is put back.
/// </summary>
public sealed class PhoneScreenControl(ICoreLog log)
{
    private string? adb;
    private string? serial;
    private string? stay;   // "stay_on_while_plugged_in" as it was
    private string? level, mode;   // the brightness (0-255) and its mode as they were

    private string? Locate()
    {
        if (adb is not null && File.Exists(adb)) return adb;
        var candidates = new List<string>();
        foreach (string variable in new[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" })
            if (Environment.GetEnvironmentVariable(variable) is { Length: > 0 } root) candidates.Add(Path.Combine(root, "platform-tools", "adb.exe"));
        candidates.Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Android", "Sdk", "platform-tools", "adb.exe"));
        candidates.Add(@"C:\platform-tools\adb.exe");
        foreach (string folder in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries))
            candidates.Add(Path.Combine(folder.Trim('"'), "adb.exe"));
        adb = candidates.FirstOrDefault(File.Exists);
        return adb;
    }

    private string? Run(string arguments, int milliseconds = 5000)
    {
        if (Locate() is not { } exe) return null;
        try
        {
            using var process = Process.Start(new ProcessStartInfo(exe, arguments)
            {
                RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false, CreateNoWindow = true
            });
            if (process is null) return null;
            var output = process.StandardOutput.ReadToEndAsync();
            if (!process.WaitForExit(milliseconds)) { try { process.Kill(true); } catch (InvalidOperationException) { } return null; }
            return output.Result;
        }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException or IOException) { return null; }
    }

    /// <summary>Finds the phone adb talks to; the reason it cannot (for the person to read) otherwise.</summary>
    private string? Pick()
    {
        if (Locate() is null) return "adb not found";
        string? list = Run("devices");
        if (list is null) return "adb does not answer";
        var devices = list.Split('\n').Skip(1).Select(l => l.Trim().Split('\t')).Where(p => p.Length == 2).ToList();
        if (devices.Any(p => p[1] == "device")) { serial = devices.First(p => p[1] == "device")[0]; return null; }
        return devices.Any(p => p[1] == "unauthorized") ? "Allow USB debugging on the phone" : "No phone by adb (USB debugging, cable)";
    }

    private string? Shell(string command, int milliseconds = 5000) => Run($"-s {serial} shell {command}", milliseconds);

    /// <summary>The phone's screen goes off; null when it did, otherwise why not.</summary>
    public string? TurnOff()
    {
        if (Pick() is { } why) { log.Write(LogLevel.Warning, $"Screen off: {why}."); return why; }
        string? kept = Shell("settings get global stay_on_while_plugged_in")?.Trim();
        if (kept is { Length: > 0 } && stay is null) stay = kept;
        Shell("settings put global stay_on_while_plugged_in 7");
        // Truly switching the display off freezes the picture and the touch (nothing is drawn or felt then), so the screen is kept on at its lowest brightness.
        if (level is null)
        {
            level = Shell("settings get system screen_brightness")?.Trim();
            mode = Shell("settings get system screen_brightness_mode")?.Trim();
        }
        Shell("settings put system screen_brightness_mode 0");
        Shell("settings put system screen_brightness 0");
        if (Shell("cmd display set-brightness 0") is null) { log.Write(LogLevel.Warning, "Screen off: the phone did not accept it."); TurnOn(); return "The phone did not accept it"; }
        log.Write(LogLevel.Info, "The phone's screen is dark.");
        return null;
    }

    /// <summary>The phone's screen is on again, and its settings as they were.</summary>
    public void TurnOn()
    {
        if (serial is null && Pick() is not null) return;
        if (int.TryParse(level, out int was))
        {
            Shell($"settings put system screen_brightness {was}");
            Shell($"cmd display set-brightness {(was / 255.0).ToString("0.####", System.Globalization.CultureInfo.InvariantCulture)}");
        }
        if (mode is "0" or "1") Shell($"settings put system screen_brightness_mode {mode}");
        level = null; mode = null;
        Shell("cmd display power-reset 0");
        Shell("input keyevent KEYCODE_WAKEUP");
        if (stay is not null) { Shell($"settings put global stay_on_while_plugged_in {stay}"); stay = null; }
        log.Write(LogLevel.Info, "The phone's screen is on again.");
    }

    /// <summary>Whether the phone went to sleep (its power button was pressed, say).</summary>
    public bool Asleep()
    {
        string? text = Shell("\"dumpsys power | grep mWakefulness=\"");
        return text is not null && text.Contains("mWakefulness=", StringComparison.Ordinal) && !text.Contains("mWakefulness=Awake", StringComparison.Ordinal);
    }
}
