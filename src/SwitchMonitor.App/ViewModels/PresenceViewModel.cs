using System.Runtime.InteropServices;
using System.Windows.Threading;
using SwitchMonitor.Core;
using SwitchMonitor.Core.Vcp;
using SwitchMonitor.Core.Diagnostics;

namespace SwitchMonitor.App.ViewModels;

/// <summary>
/// The Presence section: cameras (this computer's, or a phone or tablet's) say whether someone is at the desk; when nobody
/// is, this computer's displays are dimmed, and they come back with the person. Without news from a camera nothing is ever dimmed.
/// </summary>
public sealed class PresenceViewModel : ObservableObject, IDisposable
{
    private const int StaleSeconds = 100;
    private const int WatchedIdleSeconds = 5;     // a camera is sure and quick: no need to wait that long
    private const byte Brightness = 0x10;

    private readonly MainViewModel main;
    private readonly ICoreLog log;
    private readonly DispatcherTimer clock;
    private readonly Dictionary<MonitorDevice, (uint Before, uint Dimmed)> dimmed = [];
    private readonly SemaphoreSlim writes = new(1, 1);   // dim and restore never interleave
    private DateTime? heard;
    private bool atComputer;    // what the cameras said last
    private bool armed;         // someone was seen at the desk: only then does leaving count
    private bool dimming;       // the displays were asked to dim and not yet to come back
    private CancellationTokenSource fade = new();   // the fade in progress, if any: a new one (or a return) stops it where it is
    private const int FadeOutMs = 2600, FadeInMs = 1100;

    public PresenceViewModel(MainViewModel main, ICoreLog log)
    {
        this.main = main;
        this.log = log;
        webcam = new Services.PcCameraWatch(log, (here, away) =>
            {
                if (Camera) OnCamera(ThisCamera, here, away);
                if (Air || Sound) AirAtDesk(here);
            },
            text => { webcamStatus = Camera ? text : ""; Raise(nameof(CameraStatus)); });
        airWatch = new Services.PcAirWatch(log, ShowAir, text => { airStatus = text; Raise(nameof(AirStatus)); Raise(nameof(SoundStatus)); })
        {
            Level = kind => kind == Services.AirGesture.Kinds.Sound ? Services.WindowsVolume.Read()?.Percent ?? 50 : CurrentBrightness?.Invoke() ?? 50,
            BrightnessOn = () => Air,
            SoundOn = () => Sound,
            Chained = () => main.Settings.LinkBrightness,
            Chain = on => { SetChain?.Invoke(on); island.Chain(on); },
        };
        if (main.Settings.PresenceCamera || Air || Sound) webcam.Start();
        clock = new DispatcherTimer(TimeSpan.FromSeconds(1), DispatcherPriority.Background, (_, _) => Tick(), Dispatcher.CurrentDispatcher);
    }

    /// <summary>Sends the locator's order to a device (set by the phone bridge) and lists the devices with the app online.</summary>
    public Func<string, bool, Task<bool>>? SendLocate { get; init; }
    public Func<IReadOnlyList<(string Id, string Name)>>? Phones { get; init; }

    private readonly HashSet<string> ringing = [];   // the devices that were asked to ring
    private string locatorNote = "";

    /// <summary>One device the Locator can make ring.</summary>
    public sealed record RingDevice(string Id, string Name, string Action, RelayCommand Command);
    public System.Collections.ObjectModel.ObservableCollection<RingDevice> Devices { get; } = [];
    private string devicesShown = "";

    public bool Locator
    {
        get => main.Settings.PresenceLocator;
        set
        {
            if (value == Locator) return;
            main.UpdateSettings(main.Settings with { PresenceLocator = value }, shortcutsChanged: false);
            if (!value) foreach (var id in ringing.ToArray()) _ = RingAsync(id, false);   // switching it off silences them
            Raise();
            RefreshDevices();
        }
    }

    public string LocatorDetail => Loc.T(locatorNote.Length > 0 ? locatorNote : Devices.Count == 0 ? "No device is connected." :
        "Makes a device ring at full volume while its screen brightens and dims, until it is stopped.");

    public bool IsRinging(string id) => ringing.Contains(id);

    public async Task RingAsync(string id, bool on)
    {
        if (SendLocate is null) return;
        if (!on) ringing.Remove(id);
        bool sent = await SendLocate(id, on);
        locatorNote = on && !sent ? "The device did not answer." : "";
        if (on && sent) ringing.Add(id);
        RefreshDevices();
    }

    private void RefreshDevices()
    {
        var online = Locator ? Phones?.Invoke() ?? [] : [];
        string now = string.Join("|", online.Select(d => $"{d.Id}={d.Name}:{ringing.Contains(d.Id)}"));
        if (now != devicesShown)
        {
            devicesShown = now;
            Devices.Clear();
            foreach (var (id, name) in online)
                Devices.Add(new RingDevice(id, name, Loc.T(ringing.Contains(id) ? "Stop" : "Ring"), new RelayCommand(() => _ = RingAsync(id, !ringing.Contains(id)))));
        }
        Raise(nameof(LocatorDetail));
    }

    /// <summary>A device's alarm was stopped on the device itself.</summary>
    public void OnLocateStopped(string phoneId)
    {
        if (ringing.Remove(phoneId)) RefreshDevices();
    }

    private bool Live => heard is { } at && (DateTime.UtcNow - at).TotalSeconds < StaleSeconds;

    public string Status => Loc.T(
        !Watched ? (Camera ? "Waiting for the camera" : "Not watching") :
        atComputer ? "You are at this computer" : "You are away");

    public string Detail => Loc.T(
        Watched ? (dimmed.Count > 0 ? "The displays are dimmed until you come back." : "A camera of yours is watching the desk.") :
        Camera ? "The camera has not looked yet." : "Turn on this computer's camera, or camera presence on a phone or tablet.");

    public bool Dim
    {
        get => main.Settings.PresenceDim;
        set
        {
            if (value == Dim) return;
            main.UpdateSettings(main.Settings with { PresenceDim = value }, shortcutsChanged: false);
            if (!value) Restore();
            Raise();
            Refresh();
        }
    }

    public double DimLevel
    {
        get => main.Settings.PresenceDimLevel;
        set
        {
            int level = (int)Math.Clamp(Math.Round(value), 0, 100);
            if (level == main.Settings.PresenceDimLevel) return;
            main.UpdateSettings(main.Settings with { PresenceDimLevel = level }, shortcutsChanged: false);
            Raise();
            Raise(nameof(DimLevelText));
        }
    }

    public RelayCommand DimDownCommand => new(() => DimLevel = ((int)DimLevel - 10) / 10 * 10);
    public RelayCommand DimUpCommand => new(() => DimLevel = ((int)DimLevel + 10) / 10 * 10);

    public string DimLevelText => $"{main.Settings.PresenceDimLevel}%";

    // ---- A phone or tablet that watches with its camera: it says whether it sees someone, and that counts over the Wi-Fi ----

    private const string ThisCamera = "this computer";
    private readonly Dictionary<string, (DateTime At, bool Here)> cameras = [];   // what each camera watching said last
    private bool Watched => cameras.Values.Any(c => (DateTime.UtcNow - c.At).TotalSeconds < 45);
    private readonly Services.PcCameraWatch webcam;
    private string webcamStatus = "";

    // The phones and tablets watching: who each one is and what it saw last (shown under the switch).
    private readonly Dictionary<string, (string Name, bool Here, int? Percent)> others = [];

    public void OnCamera(string phoneId, bool here, int awaySeconds = 0, string? device = null, int? percent = null)
    {
        var now = DateTime.UtcNow;
        if (device is not null) others[phoneId] = (device, here, percent);
        cameras[phoneId] = (now, here);
        heard = now;
        // Seen by any of them is here.
        bool seen = cameras.Values.Any(c => c.Here && (now - c.At).TotalSeconds < 45);
        if (!seen && atComputer) leftAt = now.AddSeconds(-awaySeconds);
        atComputer = seen;
        if (seen) { armed = true; Back(); }
        Refresh();
        Raise(nameof(CameraStatus));
    }

    /// <summary>This computer's own camera watches the desk, with or without a phone or tablet doing it too.</summary>
    public bool Camera
    {
        get => main.Settings.PresenceCamera;
        set
        {
            if (value == Camera) return;
            main.UpdateSettings(main.Settings with { PresenceCamera = value }, shortcutsChanged: false);
            if (value) webcam.Start();
            else
            {
                if (!Air && !Sound) webcam.Stop();
                cameras.Remove(ThisCamera);
                webcamStatus = "";
                if (!Watched) Lose();
                Raise(nameof(CameraStatus));
            }
            Raise();
            Refresh();
        }
    }

    /// <summary>A line for each camera watching: which device it is, whether it sees someone, and how much of its picture they fill.</summary>
    public string CameraStatus
    {
        get
        {
            string own = webcamStatus.Split('|') is [var text, var percent] ? $"{Loc.T(text)} {percent}%" : Loc.T(webcamStatus);
            var lines = others.Where(o => cameras.TryGetValue(o.Key, out var seen) && (DateTime.UtcNow - seen.At).TotalSeconds < 45)
                .OrderBy(o => o.Value.Name, StringComparer.CurrentCultureIgnoreCase)
                .Select(o => $"{o.Value.Name}: {Loc.T(o.Value.Here ? "Someone is at the desk." : "Nobody near the desk.")}" + (o.Value.Percent is { } p ? $" {p}%" : ""))
                .ToList();
            if (own.Length > 0) lines.Insert(0, $"{Loc.T("This computer")}: {own}");
            return string.Join(Environment.NewLine, lines);
        }
    }

    // ---- Air brightness: a gesture in front of this computer's camera ----

    private readonly Services.PcAirWatch airWatch;
    private string airStatus = "";

    /// <summary>Sets the brightness as a slider move would and says where (set by the phone bridge).</summary>
    public Func<int, string?>? SetBrightness { get; set; }
    private readonly Services.AirIsland island = new();
    public Func<int>? CurrentBrightness { get; set; }
    public Action<bool>? SetChain { get; set; }

    public bool Air
    {
        get => main.Settings.AirBrightness;
        set
        {
            if (value == Air) return;
            main.UpdateSettings(main.Settings with { AirBrightness = value }, shortcutsChanged: false);
            AirChanged(value);
            Raise();
        }
    }

    /// <summary>The volume by hand, the twin of Air brightness.</summary>
    public bool Sound
    {
        get => main.Settings.AirSound;
        set
        {
            if (value == Sound) return;
            main.UpdateSettings(main.Settings with { AirSound = value }, shortcutsChanged: false);
            AirChanged(value);
            Raise();
        }
    }

    // The camera first looks for someone at the desk; the hand is only read while there is.
    private void AirChanged(bool on)
    {
        if (on) webcam.Start();
        else if (!Air && !Sound)
        {
            StopAir();
            airStatus = "";
            if (!Camera) webcam.Stop();
        }
        Raise(nameof(AirStatus));
        Raise(nameof(SoundStatus));
    }

    public string SoundStatus => Loc.T(Sound && airStatus.Length > 0 ? airStatus : "Both palms together like a pyramid, lower one, move the other across your body");

    public string AirStatus => Loc.T(Air && airStatus.Length > 0 ? airStatus : "Fist on your palm, then move the open hand across your body");

    private void AirAtDesk(bool here)
    {
        if (here && !airWatch.On)
        {
            webcam.Borrowed = () => airWatch.Latest;
            airWatch.Start();
        }
        else if (!here && !airWatch.Adjusting)   // hands held up may hide the person: not in the middle of a gesture
        {
            if (airWatch.On) StopAir();
            airStatus = "Paused: nobody at the desk.";
            Raise(nameof(AirStatus));
            Raise(nameof(SoundStatus));
        }
    }

    private void StopAir()
    {
        airWatch.Stop();
        webcam.Borrowed = null;
        island.Hide();
    }

    /// <summary>The same island for a gesture read by another device of the group, which sets the value itself.</summary>
    public void ShowRemoteAir(int? value, bool sound, bool set, string? where)
    {
        if (value is not { } percent) island.Hide();
        else island.Show(Math.Clamp(percent, 0, 100), set ? where ?? "" : null, sound);
    }

    // The island shows what would be set; closing the hand sets it, and a gesture given up takes it away.
    private void ShowAir(Services.AirGesture.Kinds kind, int? value, bool kept)
    {
        bool sound = kind == Services.AirGesture.Kinds.Sound;
        if (value is not { } percent) island.Hide();
        else if (!kept) island.Show(percent, sound: sound, hold: true, chain: sound ? null : main.Settings.LinkBrightness, from: airWatch.From);
        else if (sound)
        {
            if (Services.WindowsVolume.SetPercent(percent)) island.Show(percent, "", sound: true, from: airWatch.From);
            else island.Hide();
        }
        else if (SetBrightness?.Invoke(percent) is { } where) island.Show(percent, where, chain: main.Settings.LinkBrightness, from: airWatch.From);
        else island.Hide();
    }

    // ---- What plays: paused while away, then taken back what played unwatched ----

    private DateTime leftAt = DateTime.UtcNow;
    private Task<IReadOnlyList<Windows.Media.Control.GlobalSystemMediaTransportControlsSession>>? pausing;
    private TimeSpan unwatched;

    public bool Pause
    {
        get => main.Settings.PresencePause;
        set
        {
            if (value == Pause) return;
            main.UpdateSettings(main.Settings with { PresencePause = value }, shortcutsChanged: false);
            Raise();
        }
    }

    private void PauseMedia()
    {
        if (pausing is not null) return;
        // Gone since the camera last saw them, or since their last key or mouse movement: whichever is later.
        var seen = DateTime.UtcNow.AddSeconds(-IdleFor());
        unwatched = DateTime.UtcNow - (leftAt > seen ? leftAt : seen);
        pausing = Services.ActiveMedia.PauseAllAsync();
    }

    /// <summary>The person is here again (seen, or using the computer).</summary>
    private async void Back()
    {
        Restore();
        if (pausing is not { } task) return;
        pausing = null;
        await Services.ActiveMedia.ResumeAsync(await task, unwatched);
    }

    /// <summary>A phone or tablet stopped watching with its camera.</summary>
    public void OnOff(string phoneId)
    {
        others.Remove(phoneId);
        if (!cameras.Remove(phoneId)) return;
        Raise(nameof(CameraStatus));
        if (Watched) return;   // another camera still watches
        Lose();
    }

    private void Lose()
    {
        heard = null;
        armed = false;
        atComputer = false;
        Restore();
        Refresh();
    }

    private void Tick()
    {
        if (Locator) RefreshDevices();
        if (heard is not null && !Live) { Lose(); return; }
        uint idle = IdleFor();
        if ((dimming || pausing is not null) && idle < 2) Back();   // someone is at the keyboard or mouse: no waiting for the next look
        else if (armed && Live && !atComputer && idle >= WatchedIdleSeconds)
        {
            if (Pause) PauseMedia();
            if (!dimming && Dim) DimDisplays();
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct LastInput { public uint Size, Time; }

    [DllImport("user32.dll")]
    private static extern bool GetLastInputInfo(ref LastInput info);

    /// <summary>Seconds since the last key or mouse movement.</summary>
    private static uint IdleFor()
    {
        var info = new LastInput { Size = (uint)Marshal.SizeOf<LastInput>() };
        return GetLastInputInfo(ref info) ? unchecked((uint)Environment.TickCount - info.Time) / 1000 : 0;
    }

    private void Refresh()
    {
        Raise(nameof(Status));
        Raise(nameof(Detail));
        Raise(nameof(CameraStatus));
    }

    // ---- The displays. Written straight to each one: no chain, no profile and no setting learns the dimmed level. ----

    private IEnumerable<MonitorViewModel> Local() => main.Monitors.Where(m =>
        !m.IsRemote && !m.IsPhoneScreen && m.IsControllable && m.IsLoaded && m.Device.IsActive && m.Device.Supports(Brightness));

    private void DimDisplays()
    {
        dimming = true;
        fade.Cancel();
        var stop = fade = new CancellationTokenSource();
        var targets = Local().ToArray();
        int level = main.Settings.PresenceDimLevel;
        _ = Change(() =>
        {
            var moved = new List<(MonitorViewModel, uint)>();
            foreach (var monitor in targets)
            {
                var device = monitor.Device;
                Try(device, () =>
                {
                    var now = device.Read(Brightness);
                    uint low = device.Snap(Brightness, VcpValue.FromPercent(level, now.Maximum));
                    uint before = dimmed.TryGetValue(device, out var known) ? known.Before : now.Current;
                    if (now.Current <= low) return;
                    dimmed[device] = (before, now.Current);
                    // Slowly, along an S curve (slow, quick, slow), so the light goes down without a jump.
                    Ramp(device, now.Current, low, FadeOutMs, stop.Token, v => dimmed[device] = (before, v));
                    moved.Add((monitor, device.Read(Brightness).Current));
                });
            }
            return moved;
        });
    }

    private void Restore()
    {
        dimming = false;
        if (dimmed.Count == 0) { fade.Cancel(); return; }
        fade.Cancel();
        var stop = fade = new CancellationTokenSource();
        var shown = main.Monitors.ToArray();
        _ = Change(() =>
        {
            var moved = new List<(MonitorViewModel, uint)>();
            foreach (var (device, level) in dimmed.ToArray())
            {
                Try(device, () =>
                {
                    // Changed by hand while away: that choice stays.
                    uint current = device.Read(Brightness).Current;
                    if (Math.Abs((long)current - level.Dimmed) > 2) { dimmed.Remove(device); return; }
                    Ramp(device, current, level.Before, FadeInMs, stop.Token, v => dimmed[device] = (level.Before, v));
                    if (stop.IsCancellationRequested) return;   // dimmed again before it finished: it keeps what it has
                    dimmed.Remove(device);
                    if (shown.FirstOrDefault(m => ReferenceEquals(m.Device, device)) is { } monitor) moved.Add((monitor, level.Before));
                });
            }
            return moved;
        });
    }

    /// <summary>Moves a display's brightness from one value to another over [ms], as fast as the display takes the writes, along a smooth S curve.</summary>
    private static void Ramp(MonitorDevice device, uint from, uint to, int ms, CancellationToken stop, Action<uint> wrote)
    {
        var clock = System.Diagnostics.Stopwatch.StartNew();
        uint last = from;
        while (!stop.IsCancellationRequested)
        {
            double t = Math.Min(1.0, clock.ElapsedMilliseconds / (double)ms);
            double eased = t * t * t * (t * (6 * t - 15) + 10);   // smootherstep: no jerk at either end
            uint value = (uint)Math.Round(from + ((double)to - from) * eased);
            if (value != last) { device.Write(Brightness, value); last = value; wrote(value); }
            if (t >= 1.0) break;
        }
    }

    private async Task Change(Func<List<(MonitorViewModel Monitor, uint Raw)>> write)
    {
        await writes.WaitAsync();
        try
        {
            var moved = await Task.Run(write);
            foreach (var (monitor, raw) in moved) monitor.FollowLevel(Brightness, raw);
            Raise(nameof(Detail));
        }
        finally { writes.Release(); }
    }

    private void Try(MonitorDevice device, Action action)
    {
        try { action(); }
        catch (Exception e) { log.Write(LogLevel.Warning, $"Presence: {device.Name}: {e.Message}"); }
    }

    /// <summary>Closing the program leaves the displays as they were.</summary>
    public void Dispose()
    {
        webcam.Dispose();
        airWatch.Dispose();
        island.Hide();
        clock.Stop();
        foreach (var (device, level) in dimmed.ToArray())
            Try(device, () => { if (Math.Abs((long)device.Read(Brightness).Current - level.Dimmed) <= 2) device.Write(Brightness, level.Before); });
        dimmed.Clear();
    }
}
