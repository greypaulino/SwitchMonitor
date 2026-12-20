using System.Collections.ObjectModel;
using System.Windows.Input;
using SwitchMonitor.Core;
using SwitchMonitor.Core.Vcp;

namespace SwitchMonitor.App.ViewModels;

/// <summary>One row in the controls panel, generated from a <see cref="MonitorFeature"/>.</summary>
public abstract class ControlViewModel(MonitorViewModel owner, MonitorFeature feature) : ObservableObject
{
    protected MonitorViewModel Owner { get; } = owner;
    public MonitorFeature Feature { get; } = feature;
    public string Name => Icons.DisplayName(Feature.Definition, Feature.Name);

    /// <summary>Icon of the setting (Windows icon font).</summary>
    public string Glyph => Icons.ForFeature(Feature.Definition);
    /// <summary>Contrast, sharpness and picture mode: a drawn icon instead of the glyph.</summary>
    public Icons.DrawnIcon? Drawn => Icons.DrawnFor(Feature.Definition);
    public bool HasDrawn => Drawn is not null;
    /// <summary>Red, green and blue rows show a dot of their color instead of a glyph.</summary>
    public System.Windows.Media.Brush? Dot => Icons.DotFor(Feature.Definition) is { } color
        ? new System.Windows.Media.SolidColorBrush(color) : null;
    public bool HasDot => Icons.DotFor(Feature.Definition) is not null;

    private string? note;
    /// <summary>Small hint under the control (read-only reason, last error).</summary>
    public string? Note { get => note; protected set => Set(ref note, value); }

    private bool isEnabled = true;
    private string? lockReason;

    /// <summary>False while another control makes this one meaningless (volume while muted, RGB outside Custom),
    /// or while its value could not be read yet.</summary>
    public bool IsEnabled { get => isEnabled && !isUnread; private set => Set(ref isEnabled, value); }

    private bool isUnread;

    /// <summary>
    /// The value could not be read when the panel loaded (laptop brightness right after sign-in, when Windows has not
    /// started its brightness service yet). The row stays on the panel, dimmed, while the read is retried.
    /// </summary>
    public bool IsUnread
    {
        get => isUnread;
        set
        {
            if (!Set(ref isUnread, value)) return;
            Raise(nameof(IsEnabled));
            Raise(nameof(ToolTipText));
            Raise("ValueText");
            Note = value ? "Could not be read yet" : null;
        }
    }

    public ICommand RetryCommand => new RelayCommand(() => _ = Owner.RetryUnreadAsync());

    /// <summary>Why the control is locked, shown as a tooltip.</summary>
    public string? LockReason { get => lockReason; private set => Set(ref lockReason, value); }

    private bool isShown = true;

    /// <summary>
    /// False while the current mode makes the control meaningless (LG red/green/blue outside the Custom picture modes):
    /// the row is removed instead of dimmed. Temporary locks such as mute only dim.
    /// </summary>
    public bool IsShown { get => isShown; private set => Set(ref isShown, value); }

    /// <summary>Tooltip of the row: why it is locked, or a note about the control.</summary>
    public virtual string? ToolTipText => IsUnread ? Note : LockReason;

    public void SetLock(string? reason, bool hide = false)
    {
        LockReason = reason;
        Raise(nameof(ToolTipText));
        IsEnabled = reason is null;
        IsShown = !(hide && reason is not null);
    }

    /// <summary>The raw value shown now, for rules such as "only in picture mode Custom" (null for sliders).</summary>
    public virtual uint? RawValue => null;

    /// <summary>The monitor itself says the control is not available now (it answers a value far beyond its maximum).</summary>
    public virtual bool ReportedLocked => false;

    /// <summary>The factory-default group that can reset this control, if the monitor offers it.</summary>
    public DefaultsGroup? ResetGroup { get; init; }
    /// <summary>Known default raw value written by the reset button when no factory command covers the control.</summary>
    public uint? ResetValue { get; init; }
    public bool CanReset => ResetGroup is not null || ResetValue is not null;
    public ICommand ResetCommand => new RelayCommand(() => _ = Owner.ResetAsync(this));

    /// <summary>Reads the current value from the monitor (called on a worker thread).</summary>
    public abstract void Load(MonitorDevice device);

    /// <summary>Pushes the loaded value to bindings (called on the UI thread after <see cref="Load"/>).</summary>
    public abstract void Publish();

    /// <summary>Shows a value just applied by a profile, without reading the monitor again (UI thread).</summary>
    public virtual void Show(double? percent, uint? raw) { }
}

/// <summary>Continuous control shown as a 0-100 % slider. Writes are debounced while dragging.</summary>
public sealed class SliderControlViewModel(MonitorViewModel owner, MonitorFeature feature) : ControlViewModel(owner, feature)
{
    private double value;
    private double loaded;
    private bool publishing;
    private CancellationTokenSource? pending;
    private ToggleControlViewModel? mute;

    /// <summary>The mute switch shown as a speaker icon in place of this slider's name (volume only).</summary>
    public ToggleControlViewModel? Mute
    {
        get => mute;
        set
        {
            if (mute is not null) mute.PropertyChanged -= OnMuteChanged;
            mute = value;
            if (mute is not null) mute.PropertyChanged += OnMuteChanged;
            Raise();
            Raise(nameof(HasMute));
            Raise(nameof(SpeakerGlyph));
        }
    }

    public bool HasMute => Mute is not null;

    /// <summary>Segoe MDL2 Assets: E767 = speaker, E74F = muted speaker.</summary>
    public string SpeakerGlyph => Mute?.IsOn == true ? "\uE74F" : "\uE767";

    public ICommand ToggleMuteCommand => new RelayCommand(() => { if (Mute is { } m) m.IsOn = !m.IsOn; });

    private void OnMuteChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(ToggleControlViewModel.IsOn)) Raise(nameof(SpeakerGlyph));
    }

    public double Value
    {
        get => value;
        set
        {
            double rounded = Levels is not null ? Nearest(value)
                : SnapsToSteps ? Math.Round(value / SmallStep) * SmallStep : Math.Round(value);
            if (!Set(ref this.value, Math.Clamp(rounded, 0, 100))) { if (fromSlider) SyncShown(); return; }
            Raise(nameof(ValueText));
            if (fromSlider) SyncShown();
            else GlideShown();
            if (!publishing) { movedHere = Environment.TickCount64; ScheduleWrite(this.value); }
        }
    }

    // ---- What the slider shows: follows the hand at once, glides to values set by anything else ----

    private double shown;
    private bool fromSlider;
    private System.Windows.Threading.DispatcherTimer? glide;
    private double glideFrom, glideTo;
    private DateTime glideStart;

    /// <summary>Glide length for values that change by themselves (profile, shortcut, reading the monitor).</summary>
    private static readonly TimeSpan GlideTime = TimeSpan.FromMilliseconds(260);

    /// <summary>The slider's position: dragging sets the value; a value set elsewhere moves it smoothly.</summary>
    public double Shown
    {
        get => shown;
        set
        {
            fromSlider = true;
            try { Value = value; }
            finally { fromSlider = false; }
        }
    }

    private void SyncShown()
    {
        glide?.Stop();
        shown = value;
        Raise(nameof(Shown));
    }

    private void GlideShown()
    {
        if (System.Windows.Application.Current?.Dispatcher is not { } dispatcher || !dispatcher.CheckAccess() || Math.Abs(shown - value) < 0.5)
        {
            SyncShown();
            return;
        }
        glideFrom = shown;
        glideTo = value;
        glideStart = DateTime.UtcNow;
        glide ??= new System.Windows.Threading.DispatcherTimer(TimeSpan.FromMilliseconds(15), System.Windows.Threading.DispatcherPriority.Render,
            (_, _) => GlideStep(), dispatcher);
        glide.Start();
    }

    private void GlideStep()
    {
        double t = Math.Min(1, (DateTime.UtcNow - glideStart).TotalMilliseconds / GlideTime.TotalMilliseconds);
        double eased = 1 - Math.Pow(1 - t, 3);   // ease-out: quick start, soft landing
        shown = glideFrom + (glideTo - glideFrom) * eased;
        Raise(nameof(Shown));
        if (t >= 1) SyncShown();
    }

    public string ValueText => IsUnread || lockedByMonitor ? "—" : $"{Value:0}%";

    /// <summary>Slider step in percent: 10 for LG sharpness (the monitor takes steps of 10), otherwise 1.</summary>
    public double SmallStep => Feature.Definition.Step is uint step ? step * 100.0 / (Feature.Definition.Maximum ?? 100) : 1;
    public double LargeStep => Math.Max(10, SmallStep);
    public bool SnapsToSteps => Feature.Definition.Step is not null || Levels is not null;

    private IReadOnlyList<uint>? levels;
    private bool levelsRead;

    /// <summary>Laptop brightness: the panel's own levels (6, 12, 18 … 100), as percentages; null otherwise.</summary>
    public IReadOnlyList<uint>? Levels
    {
        get
        {
            if (levelsRead) return levels;
            levelsRead = true;
            // Laptop brightness moves 1 % at a time, like a monitor's (slider, wheel, + and -): the panel itself takes
            // the nearest level it has. Panel levels are no longer used to snap the slider.
            levels = null;
            return levels;
        }
    }

    /// <summary>Tick marks the slider snaps to (the panel levels), empty when it moves freely.</summary>
    public System.Windows.Media.DoubleCollection TickValues => new(Levels?.Select(l => (double)l) ?? []);

    /// <summary>Regular tick spacing; 0 when the panel's own levels are used instead.</summary>
    public double TickStep => Levels is null ? SmallStep : 0;

    private double Nearest(double percent) =>
        Levels is { Count: > 0 } list ? list.OrderBy(l => Math.Abs(l - percent)).ThenByDescending(l => l).First() : percent;

    public override string? ToolTipText => IsUnread ? Note : LockReason ?? (Feature.Definition.WriteOnly
        ? $"The monitor does not report {Name.ToLowerInvariant()}; the slider shows the last value set from this app."
        : null);

    private uint levelTop;
    private bool lockedByMonitor;

    public override bool ReportedLocked => lockedByMonitor;

    public override void Load(MonitorDevice device)
    {
        var raw = device.CurrentValue(Feature.Code);
        uint top = Feature.Definition.Maximum ?? raw.Maximum;
        levelTop = top;
        // A Samsung Odyssey G5 answers 253 (maximum 50 or 10) for brightness, black equalizer and more while its eye saver or
        // motion blur reduction mode is on: not a value, but "locked by the monitor". Shown as unavailable, not as 100 %.
        lockedByMonitor = top > 0 && raw.Current > top && raw.Current >= 240;
        loaded = top == 0 || lockedByMonitor ? 0 : Math.Round(raw.Current * 100.0 / top);
    }

    /// <summary>
    /// A gradual change (profile) just wrote <paramref name="raw"/> to the display: the slider moves with it, smoothly,
    /// and nothing is written back.
    /// </summary>
    public void Follow(uint raw)
    {
        if (levelTop == 0) return;
        if (Math.Abs(Value * levelTop / 100.0 - raw) <= 0.5) return;   // what is shown already is that step
        publishing = true;
        try { Value = raw * 100.0 / levelTop; }
        finally { publishing = false; }
    }

    public override void Publish()
    {
        publishing = true;
        try { Value = loaded; }
        finally { publishing = false; }
    }

    public override void Show(double? percent, uint? raw)
    {
        if (percent is not double p) return;
        loaded = p;
        Publish();
    }

    private long movedHere;
    private int ownerLatest = -1;
    private bool ownerPending;

    /// <summary>A value published by the display's computer. Not while it is being moved here: its answers lag behind the hand.</summary>
    public void FollowOwner(int percent)
    {
        ownerLatest = percent;
        if (IsUnread || ownerPending) return;
        long wait = 2000 - (Environment.TickCount64 - movedHere);
        if (wait <= 0) { if (levelTop == 0 || Math.Abs(percent - Value) * levelTop >= 100) Show(percent, null); }
        else _ = FollowOwnerLaterAsync((int)wait);
    }

    /// <summary>The computer publishes only changes: its last one is shown once the hand has left, never dropped.</summary>
    private async Task FollowOwnerLaterAsync(int wait)
    {
        ownerPending = true;
        await Task.Delay(wait);
        ownerPending = false;
        FollowOwner(ownerLatest);
    }

    /// <summary>Used by brightness shortcuts: moves the slider at once; the write follows the usual short debounce.</summary>
    public void SetTarget(int percent)
    {
        if (IsUnread)
        {
            // Nothing to move from yet: read it first (the shortcut works again once it is read).
            _ = Owner.RetryUnreadAsync();
            return;
        }
        if (Levels is { Count: > 0 } list)
        {
            // Panel levels: one key press = the next level in that direction (a +1 step would snap back).
            if (percent > Value) Value = list.Where(l => l > Value).DefaultIfEmpty(list[^1]).Min();
            else if (percent < Value) Value = list.Where(l => l < Value).DefaultIfEmpty(list[0]).Max();
            return;
        }
        Value = Math.Clamp(percent, 0, 100);
    }

    private void ScheduleWrite(double target)
    {
        pending?.Cancel();
        var cts = pending = new CancellationTokenSource();
        _ = WriteLaterAsync(target, cts.Token);
    }

    private async Task WriteLaterAsync(double target, CancellationToken token)
    {
        try { await Task.Delay(150, token); }
        catch (TaskCanceledException) { return; }
        await Owner.RunByHandAsync($"{Name} {target:0}%", device => device.SetPercent(Feature.Code, target), Feature.Code);
    }
}

public sealed record ChoiceOption(uint Value, string Label)
{
    /// <summary>Icon of the value (picture modes, response time), or null.</summary>
    public string? Glyph { get; init; }
    /// <summary>Color swatch of the value (Warm / Cool), or null.</summary>
    public System.Windows.Media.Brush? Swatch { get; init; }
    public bool HasGlyph => Glyph is not null;
    public bool HasSwatch => Swatch is not null;

    public static ChoiceOption For(FeatureDefinition feature, uint value, string? label = null)
    {
        string text = label ?? feature.DescribeValue(value);
        string plain = feature.DescribeValue(value);
        return new ChoiceOption(value, text)
        {
            Glyph = Icons.ForValue(feature, plain),
            Swatch = Icons.SwatchFor(feature, plain) is { } color ? Frozen(color) : null
        };
    }

    /// <summary>Every value of a choice, in a sensible order (response time: Off, Normal, Fast, Faster).</summary>
    public static IEnumerable<ChoiceOption> AllFor(MonitorFeature feature) =>
        feature.AllowedValues.Select(v => For(feature.Definition, v))
            .Select((option, index) => (option, index))
            .OrderBy(p => Icons.ValueRank(feature.Definition, feature.Definition.DescribeValue(p.option.Value)) ?? p.index)
            .Select(p => p.option);

    private static System.Windows.Media.SolidColorBrush Frozen(System.Windows.Media.Color color)
    {
        var brush = new System.Windows.Media.SolidColorBrush(color);
        brush.Freeze();
        return brush;
    }

    public override string ToString() => Label;
}

/// <summary>Choice or toggle control shown as a drop-down (picture mode, response time, FreeSync...).</summary>
public sealed class ChoiceControlViewModel : ControlViewModel
{
    private ChoiceOption? selected;
    private uint loaded;
    private bool publishing;
    private bool lockedByMonitor;
    private ChoiceOption? shownOnly;   // the "current" line added for a value the list does not have

    /// <summary>The monitor answers a value far outside the list (253): one of its own modes has locked this control.</summary>
    public override bool ReportedLocked => lockedByMonitor;

    public ChoiceControlViewModel(MonitorViewModel owner, MonitorFeature feature) : base(owner, feature)
    {
        Options = new(ChoiceOption.AllFor(feature));
    }

    public ObservableCollection<ChoiceOption> Options { get; }

    public override uint? RawValue => Selected?.Value;

    public ChoiceOption? Selected
    {
        get => selected;
        set
        {
            var previous = selected;
            if (!Set(ref selected, value) || publishing || value is null) return;
            _ = ApplyAsync(value, previous);
        }
    }

    public override void Load(MonitorDevice device) => loaded = device.Read(Feature.Code).Current;

    public override void Show(double? percent, uint? raw)
    {
        if (raw is not uint r) return;
        loaded = r;
        Publish();
    }

    public override void Publish()
    {
        publishing = true;
        try
        {
            if (shownOnly is not null) { Options.Remove(shownOnly); shownOnly = null; }
            var match = Options.FirstOrDefault(o => o.Value == loaded);
            lockedByMonitor = match is null && loaded >= 240;
            if (match is null)
            {
                // The monitor reports a value outside the known list (e.g. a transitional state). Show it, don't offer it.
                // 253 and the like (07/11/2026, Odyssey G5 with its eye saver on) mean "locked by the monitor".
                string label = lockedByMonitor ? "Locked by the monitor" : Feature.Definition.DescribeValue(loaded) + " (current)";
                match = shownOnly = ChoiceOption.For(Feature.Definition, loaded, label);
                Options.Insert(0, match);
            }
            Selected = match;
        }
        finally { publishing = false; }
    }

    private async Task ApplyAsync(ChoiceOption option, ChoiceOption? previous)
    {
        bool ok = await Owner.RunByHandAsync($"{Name}: {option.Label}", device => device.SetChoice(Feature.Code, option.Value), Feature.Code);
        if (!ok && previous is not null)
        {
            publishing = true;
            try { Selected = previous; }
            finally { publishing = false; }
        }
        // A picture mode or preset loads its own brightness, contrast, colors...: show them without "Read again".
        if (ok) Owner.RefreshSoon();
    }
}

/// <summary>Two-option control (FreeSync On/Off, Mute) shown as a switch with ON / OFF beside it.</summary>
public sealed class ToggleControlViewModel(MonitorViewModel owner, MonitorFeature feature, uint onValue, uint offValue)
    : ControlViewModel(owner, feature)
{
    private bool isOn;
    private uint loaded;
    private bool publishing;

    public bool IsOn
    {
        get => isOn;
        set
        {
            bool previous = isOn;
            if (!Set(ref isOn, value)) return;
            Raise(nameof(StateText));
            if (!publishing) _ = ApplyAsync(value, previous);
        }
    }

    public string StateText => IsOn ? "ON" : "OFF";

    public override uint? RawValue => IsOn ? onValue : offValue;

    public override void Load(MonitorDevice device) => loaded = device.Read(Feature.Code).Current;

    public override void Publish()
    {
        publishing = true;
        try { IsOn = loaded == onValue; }
        finally { publishing = false; }
    }

    public override void Show(double? percent, uint? raw)
    {
        if (raw is not uint r) return;
        loaded = r;
        Publish();
    }

    private async Task ApplyAsync(bool on, bool previous)
    {
        uint raw = on ? onValue : offValue;
        bool ok = await Owner.RunByHandAsync($"{Name}: {(on ? "ON" : "OFF")}", device => device.SetChoice(Feature.Code, raw), Feature.Code);
        if (!ok)
        {
            publishing = true;
            try { IsOn = previous; }
            finally { publishing = false; }
        }
        else Owner.RefreshSoon();
    }
}

/// <summary>Control the app can show but not change (unmapped vendor code, or ignored by the monitor).</summary>
public sealed class ReadOnlyControlViewModel : ControlViewModel
{
    private string text = "…";
    private string loaded = "";

    public ReadOnlyControlViewModel(MonitorViewModel owner, MonitorFeature feature) : base(owner, feature)
    {
        Note = feature.Definition.Risk == FeatureRisk.ReadOnly
            ? "This monitor ignores changes to this setting."
            : "Unknown vendor setting. Use learn mode to map it.";
    }

    public string Text { get => text; private set => Set(ref text, value); }

    public override void Load(MonitorDevice device)
    {
        var raw = device.Read(Feature.Code);
        if (Feature.Kind == FeatureKind.Continuous)
        {
            uint top = Feature.Definition.Maximum ?? raw.Maximum;
            loaded = top == 0 ? raw.Current.ToString() : $"{Math.Round(raw.Current * 100.0 / top)}%";
        }
        else loaded = Feature.Definition.DescribeValue(raw.Current);
    }

    public override void Publish() => Text = loaded;
}

/// <summary>What input buttons need from the app: switching with history, shortcuts and the Next input marks.</summary>
public interface IInputCoordinator
{
    Task SwitchInputAsync(MonitorViewModel monitor, int code);
    string ShortcutFor(MonitorViewModel monitor, int code);
    bool IsInCycle(MonitorViewModel monitor, int code);
    void SetInCycle(MonitorViewModel monitor, int code, bool included);
    void InputsLoaded(MonitorViewModel monitor);

    /// <summary>The input this computer is plugged into on <paramref name="monitor"/>, when it has been learned.</summary>
    int? HomeInput(MonitorViewModel monitor);

    /// <summary>Remembers <paramref name="code"/> as the input this computer uses on <paramref name="monitor"/> (only the first time).</summary>
    void LearnHomeInput(MonitorViewModel monitor, int code);
    void ForgetHomeInput(MonitorViewModel monitor);

    /// <summary>
    /// A picture or sound setting was changed by hand (<paramref name="code"/>: which one, when known). A saved profile
    /// stays chosen and shows "custom" until its new values are saved into it or it is chosen again.
    /// </summary>
    void SettingChangedByHand(MonitorViewModel monitor, byte? code = null);

    /// <summary>
    /// A setting that makes the display sync again (FreeSync) was written by hand: after a moment the displays are looked
    /// up again, so the next change of that kind does not use a control the display has stopped accepting writes on.
    /// </summary>
    void ReopenDisplaysAfterResync();
}

/// <summary>One input button (HDMI 1, DisplayPort 1 ...) with its shortcut and its Next input mark.</summary>
public sealed class InputViewModel : ObservableObject
{
    private readonly MonitorViewModel owner;
    private readonly IInputCoordinator coordinator;
    private bool isCurrent;

    public InputViewModel(MonitorViewModel owner, int code, string label, IInputCoordinator coordinator)
    {
        this.owner = owner;
        this.coordinator = coordinator;
        Code = code;
        Label = label;
        SelectCommand = new RelayCommand(() => _ = coordinator.SwitchInputAsync(owner, code));
    }

    public int Code { get; }
    public string Label { get; }
    /// <summary>Outline of the connector (HDMI, DisplayPort, USB-C, VGA, DVI).</summary>
    public System.Windows.Media.Geometry ConnectorShape => Icons.ConnectorShape(Label);
    public bool IsCurrent { get => isCurrent; set => Set(ref isCurrent, value); }
    public ICommand SelectCommand { get; }

    public string Shortcut => coordinator.ShortcutFor(owner, Code);
    /// <summary>The shortcut as keycaps (Ctrl · Alt · 1), empty when there is none.</summary>
    public IReadOnlyList<string> ShortcutKeys => string.IsNullOrEmpty(Shortcut) ? [] : Shortcut.Split('+');

    /// <summary>1.x "connected" box: Next input only visits checked inputs.</summary>
    public bool InCycle
    {
        get => coordinator.IsInCycle(owner, Code);
        set
        {
            coordinator.SetInCycle(owner, Code, value);
            Raise();
        }
    }

    public void Refresh()
    {
        Raise(nameof(Shortcut));
        Raise(nameof(ShortcutKeys));
        Raise(nameof(InCycle));
    }
}
