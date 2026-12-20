using System.Runtime.InteropServices;
using System.Windows.Threading;
using SwitchMonitor.Core;
using SwitchMonitor.Core.Vcp;
using SwitchMonitor.Core.Diagnostics;
using SwitchMonitor.Core.Presence;

namespace SwitchMonitor.App.ViewModels;

/// <summary>
/// The Presence section: learns what the phone hears in front of this computer and, when it is carried elsewhere, dims
/// this computer's displays; they come back when it returns. Without news from the phone nothing is ever dimmed.
/// </summary>
public sealed class PresenceViewModel : ObservableObject, IDisposable
{
    private const int CalibrationSeconds = 100;   // the phone scans every 31 s
    private const int StaleSeconds = 100;
    private const int IdleSeconds = 30;           // never dimmed while the computer is being used; about one scan of the phone
    private const byte Brightness = 0x10;

    private readonly MainViewModel main;
    private readonly ICoreLog log;
    private readonly DispatcherTimer clock;
    private readonly List<IReadOnlyDictionary<string, int>> learning = [];
    private readonly Dictionary<MonitorDevice, (uint Before, uint Dimmed)> dimmed = [];
    private readonly SemaphoreSlim writes = new(1, 1);   // dim and restore never interleave
    private Zone? zone;
    private DateTime? heard;
    private string phone = "";
    private string learningPhone = "";
    private int left;           // seconds of calibration left
    private bool atComputer;    // what the last scan said
    private bool armed;         // the phone was seen at the computer: only then does leaving count
    private string note = "";
    private bool dimming;       // the displays were asked to dim and not yet to come back
    private CancellationTokenSource fade = new();   // the fade in progress, if any: a new one (or a return) stops it where it is
    private const int FadeOutMs = 2600, FadeInMs = 1100;

    public PresenceViewModel(MainViewModel main, ICoreLog log)
    {
        this.main = main;
        this.log = log;
        zone = Zones.Parse(main.Settings.PresenceZones).FirstOrDefault(z => z.Name == Zones.Computer);
        CalibrateCommand = new RelayCommand(Calibrate);
        ForgetCommand = new RelayCommand(Forget);
        clock = new DispatcherTimer(TimeSpan.FromSeconds(1), DispatcherPriority.Background, (_, _) => Tick(), Dispatcher.CurrentDispatcher);
    }

    public RelayCommand CalibrateCommand { get; }
    public RelayCommand ForgetCommand { get; }
    public RelayCommand AlarmCommand => alarmCommand ??= new RelayCommand(Alarm);
    private RelayCommand? alarmCommand;

    /// <summary>Sends the locator's order to a phone (set by the phone bridge) and lists the phones online.</summary>
    public Func<string, bool, Task<bool>>? SendLocate { get; init; }
    public Func<IReadOnlyList<string>>? Phones { get; init; }

    private string? ringingPhone;   // the phone that was asked to ring
    private string locatorNote = "";

    public bool Locator
    {
        get => main.Settings.PresenceLocator;
        set
        {
            if (value == Locator) return;
            main.UpdateSettings(main.Settings with { PresenceLocator = value }, shortcutsChanged: false);
            if (!value && ringingPhone is not null) Alarm();   // switching it off silences the phone
            Raise();
            RaiseLocator();
        }
    }

    public bool Ringing => ringingPhone is not null;
    public string AlarmText => Loc.T(Ringing ? "Stop alarm" : "Alarm");
    public string LocatorDetail => Loc.T(locatorNote.Length > 0 ? locatorNote : Ringing ? "The phone is ringing. Stop it here or on the phone." : "Makes the phone ring at full volume while its screen brightens and dims, until it is stopped.");

    private void RaiseLocator()
    {
        Raise(nameof(Ringing));
        Raise(nameof(AlarmText));
        Raise(nameof(LocatorDetail));
        Raise(nameof(CanAlarm));
    }

    public bool CanAlarm => Locator || Ringing;

    private async void Alarm()
    {
        if (ringingPhone is { } ringing)
        {
            ringingPhone = null;
            locatorNote = "";
            RaiseLocator();
            if (SendLocate is not null) await SendLocate(ringing, false);
            return;
        }
        if (!Locator || SendLocate is null) return;
        var online = Phones?.Invoke() ?? [];
        string? target = online.Contains(main.Settings.PresencePhone) ? main.Settings.PresencePhone : online.FirstOrDefault();
        if (target is null) { locatorNote = "No phone is connected."; RaiseLocator(); return; }
        locatorNote = "";
        bool sent = await SendLocate(target, true);
        if (!sent) { locatorNote = "The phone did not answer."; RaiseLocator(); return; }
        ringingPhone = target;
        RaiseLocator();
    }

    /// <summary>The phone's alarm was stopped on the phone itself.</summary>
    public void OnLocateStopped(string phoneId)
    {
        if (ringingPhone != phoneId) return;
        ringingPhone = null;
        RaiseLocator();
    }

    public bool HasZone => zone is not null;
    public bool IsCalibrating => left > 0;
    private bool Live => heard is { } at && (DateTime.UtcNow - at).TotalSeconds < StaleSeconds;

    public string Status => Loc.T(
        IsCalibrating ? "Learning this place" :
        zone is null ? "Not set up yet" :
        !Live ? "Waiting for the phone" :
        atComputer ? "You are at this computer" : "You are away");

    public string Detail => Loc.T(
        IsCalibrating ? $"Stay here with the phone. {left} s left, {learning.Count} readings." :
        note.Length > 0 ? note :
        zone is null ? "Turn on Presence in the phone app's menu, sit where you work and press the button." :
        !Live ? "Open SwitchMonitor on the phone and check that Presence is on." :
        dimmed.Count > 0 ? "The displays are dimmed until you come back." :
        "The phone says where you are about every half minute.");

    public string CalibrateText => Loc.T(IsCalibrating ? "Cancel" : zone is null ? "My computer is here" : "Learn this place again");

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

    public string DimLevelText => $"{main.Settings.PresenceDimLevel}%";

    /// <summary>What a phone heard in one scan (called on the UI thread).</summary>
    public void OnReading(string phoneId, IReadOnlyDictionary<string, int> scan)
    {
        if (IsCalibrating)
        {
            if (learningPhone.Length == 0) learningPhone = phoneId;
            if (phoneId == learningPhone) learning.Add(scan);
            Refresh();
            return;
        }
        if (zone is null) return;
        if (phone.Length == 0) phone = main.Settings.PresencePhone;
        if (phoneId != phone) return;   // only the phone that was calibrated counts
        heard = DateTime.UtcNow;
        note = "";
        atComputer = Zones.Match([zone], scan) == Zones.Computer;
        if (atComputer) { armed = true; Restore(); }
        Refresh();
    }

    /// <summary>The phone turned Presence off.</summary>
    public void OnOff(string phoneId)
    {
        if (phoneId != main.Settings.PresencePhone) return;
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

    private void Calibrate()
    {
        if (IsCalibrating) { left = 0; Refresh(); return; }
        Restore();
        learning.Clear();
        learningPhone = "";
        note = "";
        left = CalibrationSeconds;
        Refresh();
    }

    private void Forget()
    {
        zone = null;
        phone = "";
        left = 0;
        main.UpdateSettings(main.Settings with { PresenceZones = "", PresencePhone = "" }, shortcutsChanged: false);
        Lose();
    }

    private void Finish()
    {
        // Learning again with the same phone widens what is known; another phone starts over.
        var known = learningPhone == main.Settings.PresencePhone ? zone : null;
        if (Zones.Learn(known, Zones.Computer, learning) is not { } learned)
        {
            note = "The phone was not heard enough. Turn on Presence on it and try again.";
            return;
        }
        zone = learned;
        phone = learningPhone;
        main.UpdateSettings(main.Settings with { PresenceZones = Zones.ToJson([learned]), PresencePhone = phone }, shortcutsChanged: false);
        heard = DateTime.UtcNow;
        armed = true;
        atComputer = true;
    }

    private void Tick()
    {
        if (IsCalibrating && --left == 0) { Finish(); Refresh(); return; }
        if (IsCalibrating) { Refresh(); return; }
        if (heard is not null && !Live) { Lose(); return; }
        uint idle = IdleFor();
        if (dimming && idle < 2) Restore();   // someone is at the keyboard or mouse: no waiting for the next scan
        else if (!dimming && Dim && armed && Live && !atComputer && idle >= IdleSeconds) DimDisplays();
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
        Raise(nameof(HasZone));
        Raise(nameof(IsCalibrating));
        Raise(nameof(Status));
        Raise(nameof(Detail));
        Raise(nameof(CalibrateText));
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
        clock.Stop();
        foreach (var (device, level) in dimmed.ToArray())
            Try(device, () => { if (Math.Abs((long)device.Read(Brightness).Current - level.Dimmed) <= 2) device.Write(Brightness, level.Before); });
        dimmed.Clear();
    }
}
