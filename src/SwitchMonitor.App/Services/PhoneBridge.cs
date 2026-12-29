using System.Collections.ObjectModel;
using System.Net.Sockets;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Windows.Input;
using System.Windows.Threading;
using SwitchMonitor.App.ViewModels;
using SwitchMonitor.Core.Diagnostics;
using SwitchMonitor.Core.Remote;

namespace SwitchMonitor.App.Services;

/// <summary>A paired phone as Settings lists it.</summary>
public sealed record PhoneRow(string Id, string Name, string Detail, ICommand RemoveCommand);

/// <summary>
/// The phone side of the app (Settings > Phone): turns the phone server on or off, shows the pairing code and the paired
/// phones, and gives the phone the brightness panel — every display's brightness, link, profiles, picture modes,
/// inputs and the main display — through the same model the sun panel uses. Changes are sent to the phone as they
/// happen (checked a few times a second while a phone is connected).
/// </summary>
public sealed class PhoneBridge : ObservableObject, IRemoteHost, IDisposable
{
    private readonly MainViewModel main;
    private readonly SunPanelViewModel panel;
    private readonly ICoreLog log;
    private readonly Dispatcher dispatcher;
    private readonly PhoneStore store;
    private readonly RemoteServer server;
    private readonly DispatcherTimer push;
    private readonly DispatcherTimer codeClock;
    private string lastState = "";
    private string? code;
    private string? problem;

    public PhoneBridge(MainViewModel main, SunPanelViewModel panel, ICoreLog log)
    {
        this.main = main;
        this.panel = panel;
        this.log = log;
        dispatcher = Dispatcher.CurrentDispatcher;
        Microsoft.Win32.SystemEvents.SessionSwitch += OnSession;
        store = new PhoneStore();
        Eco = new Ecosystem();
        Task.Run(CheckFirewall);
        Presence = new PresenceViewModel(main, log) { SendLocate = LocateAsync, Phones = ScreenPhones };
        Presence.CurrentBrightness = () => panel.GestureLevel;
        Presence.SetBrightness = panel.SetGesture;
        Presence.SetChain = panel.SetChain;
        server = new RemoteServer(store, this, log, ecosystem: Eco) { Enrolling = AskToAdmit, AllowUnencryptedPage = main.Settings.PhoneWebPage };
        _ = ActiveMedia.PrimeAsync();
        push = new DispatcherTimer(TimeSpan.FromMilliseconds(250), DispatcherPriority.Background, (_, _) => _ = PushIfChangedAsync(), dispatcher);
        codeClock = new DispatcherTimer(TimeSpan.FromSeconds(1), DispatcherPriority.Background, (_, _) => TickCode(), dispatcher);
        PairCommand = new RelayCommand(_ => NewCode(), _ => Enabled);
        CancelCodeCommand = new RelayCommand(_ => { store.CancelCode(); Code = null; });
        store.Changed += () => dispatcher.BeginInvoke(FillPhones);
        server.ComputerPaired += paired => dispatcher.BeginInvoke(() => ComputerPaired?.Invoke(paired));
        server.PairRequested += (who, shown, until) => dispatcher.BeginInvoke(() => PairRequested?.Invoke(who, shown, until));
        server.ComputerForgot += device => dispatcher.BeginInvoke(() => ComputerForgot?.Invoke(device));
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += OnAddressChanged;
        server.ClientsChanged += () => dispatcher.BeginInvoke(() =>
        {
            RaiseWhere();
            DevicesChanged?.Invoke();
            if (server.ConnectedCount > 0)
            {
                push.Start();
                _ = panel.RefreshAsync();   // the panel's rows pick up each display's brightness (read if needed)
            }
            else push.Stop();
            lastState = "";
        });
        FillPhones();
        if (main.Settings.PhoneAccess) TryStart();
    }

    // ---- My devices: the group of computers and phones of one person ----

    /// <summary>This device's place in the ecosystem (its key, its members, the code that lets a new one in).</summary>
    public Ecosystem Eco { get; }

    /// <summary>A device typed this computer's code: asks the person (a pop-up on top) and answers when they decided.</summary>
    private Task<bool> AskToAdmit(EnrollRequest request)
    {
        var done = new TaskCompletionSource<bool>();
        dispatcher.BeginInvoke(() =>
        {
            var window = new EnrollApproveWindow(request.Name, request.Kind, request.Address, request.Verification, request.Pairing);
            window.Closed += (_, _) => done.TrySetResult(window.Allowed);
            window.Show();
        });
        return done.Task;
    }

    // ---- Pairing with other computers (the Devices panel) ----

    /// <summary>The port this computer's server listens on (other computers need it to control this one back).</summary>
    public int ServerPort => server.Port;

    /// <summary>Another computer paired with this one by code and handed over a token to control it back.</summary>
    public event Action<CounterPairing>? ComputerPaired;

    /// <summary>Another computer asked to pair: its name, the code made for it, and when the code stops working.</summary>
    public event Action<string, string, DateTimeOffset>? PairRequested;

    /// <summary>When the code on screen stops working, or null once it was used, cancelled or has expired.</summary>
    public DateTimeOffset? ActiveCodeExpiry() => store.CurrentCode(DateTimeOffset.Now) is null ? null : store.CodeExpires;

    public void CancelPairCode() => store.CancelCode();

    /// <summary>A computer that controls this one asked to be forgotten (it removed this computer).</summary>
    public event Action<string>? ComputerForgot;

    /// <summary>Turns the server on when it is off (pairing a computer needs it, so the other one can answer back). True when running.</summary>
    public bool EnsureOn()
    {
        if (!server.IsRunning) Enabled = true;
        return server.IsRunning;
    }

    /// <summary>The other computer may control this one with <paramref name="token"/> (this computer made it and handed it over).</summary>
    public void AddComputer(string name, string token, string deviceId) =>
        store.AddPaired(name, token, "computer", deviceId, DateTimeOffset.Now);

    /// <summary>Stops a computer from controlling this one.</summary>
    public void ForgetComputer(string deviceId) => store.RemoveByDevice(deviceId);

    // ---- Settings > Phone ----

    /// <summary>A paired phone may be this computer's mouse and keyboard (Settings > Devices).</summary>
    public bool PhoneInput
    {
        get => main.Settings.PhoneInput;
        set
        {
            if (value == main.Settings.PhoneInput) return;
            main.UpdateSettings(main.Settings with { PhoneInput = value }, shortcutsChanged: false);
            Raise();
        }
    }

    /// <summary>A paired phone may open and close programs and turn this computer off (Settings > Devices).</summary>
    public bool PhoneRemote
    {
        get => main.Settings.PhoneRemote;
        set
        {
            if (value == main.Settings.PhoneRemote) return;
            main.UpdateSettings(main.Settings with { PhoneRemote = value }, shortcutsChanged: false);
            Raise();
        }
    }

    public bool Enabled
    {
        get => server.IsRunning;
        set
        {
            if (value == server.IsRunning) return;
            if (value) TryStart();
            else
            {
                server.Stop();
                store.CancelCode();
                Code = null;
                problem = null;
            }
            main.UpdateSettings(main.Settings with { PhoneAccess = server.IsRunning }, shortcutsChanged: false);
            Raise();
            RaiseWhere();
            CommandManager.InvalidateRequerySuggested();
        }
    }

    private void TryStart()
    {
        try
        {
            server.Start();
            keepWifi ??= new KeepWifi(log);
            problem = null;
        }
        catch (SocketException error)
        {
            problem = $"Port {RemoteServer.DefaultPort} is in use by another program.";
            log.Write(LogLevel.Warning, "Phone access could not start.", error);
            main.Report($"Phone: {problem}", false);
        }
        Raise(nameof(Enabled));
        RaiseWhere();
    }

    // The computer's address can change while the app runs (Wi-Fi reconnects, the router hands out another one).
    private void OnAddressChanged(object? sender, EventArgs e) => dispatcher.BeginInvoke(RaiseWhere);
    private void RaiseWhere() { Raise(nameof(Status)); Raise(nameof(PageAddress)); }

    /// <summary>"On · 192.168.1.20 · 1 phone connected", or why it is off.</summary>
    public string Status
    {
        get
        {
            if (problem is not null) return problem;
            if (!server.IsRunning) return "Off. Turn it on to control the displays from a phone on this Wi-Fi.";
            string address = string.Join(", ", LocalNetwork.OwnAddresses().Select(a => a.ToString()));
            string where = address.Length == 0 ? "no home network found" : $"this computer is {address} (port {server.Port})";
            string who = server.ConnectedCount switch
            {
                0 => "no phone connected",
                1 => $"{server.ConnectedPhones[0]} connected",
                int n => $"{n} phones connected"
            };
            return $"On · {where} · {who}.";
        }
    }

    /// <summary>The address to open in a phone's browser (the control page), or null when off.</summary>
    public string? PageAddress => server.IsRunning && LocalNetwork.OwnAddresses().FirstOrDefault() is { } ip ? $"http://{ip}:{server.Port}/" : null;

    public string? Code { get => code; private set { if (Set(ref code, value)) { Raise(nameof(HasCode)); Raise(nameof(CodeHint)); } } }
    public bool HasCode => code is not null;
    public string CodeHint => code is null ? "" : $"Type it in the phone within {Math.Max(0, (int)(store.CodeExpires - DateTimeOffset.Now).TotalSeconds)} s.";

    public ICommand PairCommand { get; }

    // ---- Windows Firewall: reachable on home networks only ----

    private string firewallStatus = "";

    /// <summary>What the firewall rule says now (read when asked: reading needs no permission).</summary>
    public string FirewallStatus { get => firewallStatus; private set { if (firewallStatus == value) return; firewallStatus = value; Raise(); } }

    private ICommand? firewallCommand;
    public ICommand FirewallCommand => firewallCommand ??= new RelayCommand(_ => _ = SetFirewallAsync());

    private bool firewallOn;

    /// <summary>The switch: on while the rule (home networks only) is set; turning it on or off asks Windows for permission.</summary>
    public bool FirewallOn
    {
        get => firewallOn;
        set
        {
            if (value == firewallOn) return;
            _ = value ? SetFirewallAsync() : RemoveFirewallAsync();
        }
    }

    public void CheckFirewall()
    {
        bool set = FirewallRule.IsSet();
        FirewallStatus = set
            ? "Done: other devices can reach this program on home networks only."
            : "Not set: on a public network (a café, a hotel) other devices could try to reach it.";
        if (firewallOn != set) { firewallOn = set; Raise(nameof(FirewallOn)); }
        else Raise(nameof(FirewallOn));   // a refused change puts the switch back
    }

    private async Task RemoveFirewallAsync()
    {
        FirewallStatus = "Waiting for Windows to allow the change…";
        bool ok = await FirewallRule.RemoveAsync();
        CheckFirewall();
        if (!ok && FirewallRule.IsSet()) FirewallStatus = "It was not changed (the permission was refused or Windows could not do it).";
    }

    private async Task SetFirewallAsync()
    {
        FirewallStatus = "Waiting for Windows to allow the change…";
        bool ok = await FirewallRule.SetAsync();
        CheckFirewall();
        if (!ok && !FirewallRule.IsSet()) FirewallStatus = "It was not changed (the permission was refused or Windows could not do it).";
    }
    public ICommand CancelCodeCommand { get; }
    public ObservableCollection<PhoneRow> Phones { get; } = [];
    public bool HasPhones => Phones.Count > 0;

    private void NewCode()
    {
        Code = store.NewCode(DateTimeOffset.Now);
        codeClock.Start();
    }

    private void TickCode()
    {
        if (store.CurrentCode(DateTimeOffset.Now) is null)
        {
            Code = null;
            codeClock.Stop();
            return;
        }
        Raise(nameof(CodeHint));
    }

    private void FillPhones()
    {
        if (code is not null && store.CurrentCode(DateTimeOffset.Now) is null) Code = null;   // used by a phone
        Phones.Clear();
        foreach (var phone in store.Phones.Where(p => !p.IsComputer))   // computers are listed by the Computers service
            Phones.Add(new PhoneRow(phone.Id, phone.Name, $"Paired {phone.PairedAt.LocalDateTime:d}",
                new RelayCommand(_ =>
                {
                    store.Remove(phone.Id);
                    main.Report($"\"{phone.Name}\" can no longer control the displays.", true);
                })));
        Raise(nameof(HasPhones));
        RaiseWhere();
    }

    // ---- What the phone sees ----

    public string ComputerName => Environment.MachineName;

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct PowerStatus { public byte AcLine; public byte BatteryFlag; public byte BatteryPercent; public byte SystemFlag; public int LifeTime; public int FullLifeTime; }

    [System.Runtime.InteropServices.DllImport("kernel32.dll")]
    private static extern bool GetSystemPowerStatus(out PowerStatus status);

    private static readonly Lazy<bool> portable = new(() =>
    {
        try { return GetSystemPowerStatus(out var power) && power.BatteryFlag != 128 && power.BatteryFlag != 255; }   // 128 = no battery
        catch { return false; }
    });

    /// <summary>Whether this is a laptop (it has a battery): the phone draws a laptop or a PC next to the name.</summary>
    public static bool IsPortable => portable.Value;

    public string Page => PhonePage.Html;

    /// <summary>Mouse and keyboard from a paired computer that shares its input (Settings > Devices).</summary>
    public void InputEvent(JsonElement message, string? deviceId)
    {
        // A phone's input, or a phone's input another computer of the group passed on ("phone": true).
        bool fromPhone = deviceId is null || (message.TryGetProperty("phone", out var relayed) && relayed.ValueKind == JsonValueKind.True);
        if (!fromPhone) { main.Share?.OnInput(message, deviceId); return; }
        // The phone may aim at any computer of the group ("target": its device id): this one passes it on.
        if (deviceId is null && message.TryGetProperty("target", out var aim) && aim.GetString() is { Length: > 0 } target && target != Eco.DeviceId)
        {
            if (main.Peers?.ConnectedClient(target) is { } peer && JsonNode.Parse(message.GetRawText()) is JsonObject copy)
            {
                copy.Remove("target");
                copy["phone"] = true;
                _ = peer.SendAsync(copy);
            }
            return;
        }
        if (main.Settings.PhoneInput) main.Share?.OnPhoneInput(message);
    }

    private readonly Dictionary<string, ScreenStreamer> streams = new();
    private readonly System.Collections.Generic.Dictionary<string, DateTime> monitorNoticed = new();

    /// <summary>A phone or tablet shows one of this computer's monitors. Seeing the screen is allowed as much as using the mouse.</summary>
    public void MonitorEvent(string phoneId, string phoneName, JsonElement message)
    {
        string op = message.TryGetProperty("op", out var o) ? o.GetString() ?? "" : "";
        Task<bool> Send(JsonObject reply) => server.SendToPhoneAsync(phoneId, reply);
        lock (streams)
        {
            if (op == "ack")
            {
                if (streams.TryGetValue(phoneId, out var running) && message.TryGetProperty("n", out var n) && n.TryGetInt64(out long picture)) running.Ack(picture);
                return;
            }
            if (streams.Remove(phoneId, out var old)) old.Dispose();
            if (op == "stop") { if (old is not null) monitorNoticed[phoneId] = DateTime.UtcNow; return; }
            if (!main.Settings.PhoneInput)
            {
                _ = Send(new JsonObject { ["type"] = "monitor", ["op"] = "error", ["text"] = $"Allow the phone as mouse and keyboard in SwitchMonitor on {ComputerName} first." });
                return;
            }
            if (op == "list") dispatcher.BeginInvoke(() => _ = Send(new JsonObject { ["type"] = "monitor", ["op"] = "screens", ["screens"] = ScreenStreamer.Screens(ScreenName) }));
            else if (op == "start" && message.TryGetProperty("screen", out var s) && s.GetString() is { } screen)
            {
                int max = message.TryGetProperty("max", out var m) && m.TryGetInt32(out int side) ? side : 1920;
                bool patches = message.TryGetProperty("patches", out var p) && p.ValueKind == JsonValueKind.True;
                streams[phoneId] = new ScreenStreamer(screen, max, patches, Send);
                log.Write(LogLevel.Info, $"\"{phoneName}\" is showing a monitor of this computer.");
                // Said when it begins, not again for each change of screen (nor for going out and back within a few minutes).
                bool already = old is not null || monitorNoticed.TryGetValue(phoneId, out var said) && DateTime.UtcNow - said < TimeSpan.FromMinutes(5);
                monitorNoticed[phoneId] = DateTime.UtcNow;
                if (!already) dispatcher.BeginInvoke(() => main.Notify?.Invoke("SwitchMonitor", $"{phoneName} is showing a monitor of this computer.", () => { }));
            }
        }
    }

    /// <summary>What to call the monitor Windows knows as <paramref name="gdi"/>: its own name, or "Laptop Dell screen" for a laptop's panel.</summary>
    private string? ScreenName(string gdi)
    {
        var monitor = main.Monitors.FirstOrDefault(m => !m.IsRemote && string.Equals(m.GdiName, gdi, StringComparison.OrdinalIgnoreCase));
        if (monitor is null) return null;
        if (!monitor.Device.Identity.IsBuiltIn) return Core.DisplayNames.For(monitor.Device);
        // "Laptop DELL N5050": the maker alone, written as a name.
        var words = (monitor.Device.Identity.Label ?? "").Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (words.Length < 2) return "Laptop screen";
        string maker = words[1].Length > 3 ? words[1][..1].ToUpperInvariant() + words[1][1..].ToLowerInvariant() : words[1];
        return $"Laptop {maker} screen";
    }

    private KeepWifi? keepWifi;
    private readonly PcMouseRecorder recorder = new();
    private (string Phone, long Id)? recording;

    /// <summary>A phone records this computer's mouse: allowed as much as that phone moving it.</summary>
    public void RecordEvent(string phoneId, JsonElement message)
    {
        if (!message.TryGetProperty("id", out var i) || !i.TryGetInt64(out long id)) return;
        bool on = message.TryGetProperty("on", out var o) && o.ValueKind == JsonValueKind.True;
        lock (recorder)
        {
            if (on)
            {
                if (!main.Settings.PhoneInput || main.Share is not { } share) return;
                var (x, y) = share.MarkStart(id);
                recorder.Start(x, y);
                recording = (phoneId, id);
                log.Write(LogLevel.Info, "A paired phone is recording this computer's mouse.");
            }
            else if (recording is { } now && now.Phone == phoneId && now.Id == id)
            {
                recording = null;
                var steps = recorder.Stop() ?? new JsonArray();
                log.Write(LogLevel.Info, $"Mouse recording ended: {steps.Count} steps sent to the phone.");
                _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "recorded", ["id"] = id, ["steps"] = steps });
            }
        }
    }

    public Task<JsonObject> StateAsync() => dispatcher.InvokeAsync(BuildState).Task;

    /// <summary>Another computer reads or writes one of this computer's displays: found here, run on a worker thread.</summary>
    public async Task<JsonObject> DeviceRequestAsync(JsonElement message)
    {
        string key = message.TryGetProperty("device", out var d) ? d.GetString() ?? "" : "";
        var monitor = await dispatcher.InvokeAsync(() => main.Monitors.FirstOrDefault(m => !m.IsRemote && m.Device.Key == key));
        var device = monitor?.Device;
        var answer = await Task.Run(() => DeviceHost.Handle(_ => device, message));
        // Another computer moved this display (the chain, say): this computer's own slider follows what was written.
        if (monitor is not null && (bool?)answer["ok"] == true && message.TryGetProperty("op", out var op) && op.GetString() == "write")
            _ = dispatcher.InvokeAsync(() => monitor.FollowLevel((byte)message.GetProperty("code").GetInt32(), (uint)message.GetProperty("value").GetInt64()));
        return answer;
    }

    private async Task PushIfChangedAsync()
    {
        var state = BuildState();
        string json = state.ToJsonString();
        if (json == lastState) return;
        lastState = json;
        await server.BroadcastAsync(state);
    }

    /// <summary>What the program that plays media is doing (for the phone's mute key).</summary>
    private static JsonObject MediaState()
    {
        var (muted, audible, playing) = ActiveMedia.Snapshot();
        return new JsonObject { ["muted"] = muted, ["audible"] = audible, ["playing"] = playing };
    }

    private JsonObject BuildState()
    {
        var displays = new JsonArray();
        foreach (var row in panel.Rows)   // every display is the same to the phone: this computer's and the other computers'
        {
            if (row.IsOn && !row.IsReady) row.Attach();   // read since the panel was last open
            var inputs = new JsonArray();
            if (row.HasInputs)
                foreach (var input in row.Inputs)
                    inputs.Add(new JsonObject { ["code"] = input.Code, ["label"] = input.Label, ["current"] = input.IsCurrent, ["inCycle"] = input.InCycle });
            displays.Add(new JsonObject
            {
                ["id"] = row.Monitor.Key,
                ["name"] = row.Name,
                ["kind"] = row.Monitor.Device.Identity.IsBuiltIn ? "laptop" : "monitor",
                ["remote"] = row.IsRemote,
                ["on"] = row.IsOn,
                ["ready"] = row.IsReady,
                ["brightness"] = row.IsReady ? row.Percent : (int?)null,
                ["selected"] = row.IsSelected,
                ["main"] = row.IsMain,
                ["preferred"] = row.IsPreferred,
                ["canBeMain"] = row.CanBeMain,
                ["inputs"] = inputs
            });
        }
        var profiles = new JsonArray();
        foreach (var scene in panel.Scenes.Where(s => s.IsShown))
            profiles.Add(new JsonObject
            {
                ["name"] = scene.Name,
                ["color"] = scene.Color,
                ["icon"] = Icons.ProfileIconId(scene.Name, scene.Scene?.Icon),
                ["active"] = scene.IsActive,
                ["custom"] = scene.IsCustom,
                ["modified"] = scene.IsModified
            });
        JsonObject? modes = null;
        if (panel.ShowsModes && panel.PictureMode is { } mode)
        {
            var options = new JsonArray();
            foreach (var option in mode.Options) options.Add(new JsonObject { ["value"] = option.Value, ["label"] = option.Label });
            modes = new JsonObject { ["display"] = panel.ModesDisplayName, ["current"] = mode.Selected?.Value, ["options"] = options };
        }
        return new JsonObject
        {
            ["computer"] = ComputerName,
            ["portable"] = IsPortable,
            // This version passes the group's recordings between its devices and can send a monitor.
            ["relay"] = true,
            ["presence"] = new JsonObject { ["dim"] = main.Settings.PresenceDim, ["pause"] = main.Settings.PresencePause, ["level"] = main.Settings.PresenceDimLevel },
            // The layout of the monitors: a recording of the mouse belongs to it.
            ["screens"] = string.Join(";", System.Windows.Forms.Screen.AllScreens.Select(s => $"{s.Bounds.X},{s.Bounds.Y},{s.Bounds.Width},{s.Bounds.Height}").Order(StringComparer.Ordinal)),
            ["media"] = MediaState(),
            ["devices"] = DeviceHost.Inventory(main.Monitors.Where(m => !m.IsRemote && m.IsControllable && m.IsLoaded && !m.IsUnavailable && m.Device.IsActive).Select(m => m.Device), Core.DisplayNames.For,
                d => main.Monitors.FirstOrDefault(m => ReferenceEquals(m.Device, d)) is { } vm ? main.HomeInput(vm) : null),
            ["linked"] = panel.Linked,
            ["chain"] = main.Settings.LinkBrightness,
            ["chainAt"] = main.Settings.LinkBrightnessAt,
            ["canLink"] = panel.HasSeveral,
            ["displays"] = displays,
            ["profiles"] = profiles,
            ["modes"] = modes,
            ["volume"] = VolumeState(),
            ["volumeFor"] = panel.Rows.FirstOrDefault(r => r.IsSelected)?.Name
        };
    }

    /// <summary>
    /// The computer whose sound the phone's volume slider moves: the one that owns the display selected on the phone (like the picture
    /// modes, the volume follows the selection). Null for a display of this computer.
    /// </summary>
    private PeerClient? VolumeOwner()
    {
        var selected = panel.Rows.FirstOrDefault(r => r.IsSelected);
        if (selected is not { IsRemote: true }) return null;
        string key = selected.Monitor.Key;   // "peer:{device id}|{display}"
        if (!key.StartsWith("peer:", StringComparison.Ordinal)) return null;
        int bar = key.IndexOf('|');
        return main.Peers?.ConnectedClient(bar > 5 ? key[5..bar] : key[5..]);
    }

    private JsonNode? VolumeState()
    {
        if (VolumeOwner() is { } owner) return owner.State?["volume"]?.DeepClone();
        return WindowsVolume.Read() is { } sound ? new JsonObject { ["percent"] = sound.Percent, ["muted"] = sound.Muted } : null;
    }

    // ---- What the phone does ----

    public Task<string?> CommandAsync(string type, JsonElement message) =>
        type is "launch" or "closeapp" or "power" ? RemoteAsync(type, message) : dispatcher.InvokeAsync(() => Run(type, message)).Task;

    private const string RemoteOff = "Turn on \"Phone as remote\" in SwitchMonitor > Settings > Devices on that computer first.";

    /// <summary>The programs a phone may open or close (the Start menu's), with whether each one is running.</summary>
    public async Task<JsonObject> AppsAsync(JsonElement request)
    {
        if (!main.Settings.PhoneRemote) return new JsonObject { ["allowed"] = false, ["apps"] = new JsonArray() };
        var apps = await Automation.InstalledApps.AllAsync();
        var running = System.Diagnostics.Process.GetProcesses().Select(p => p.ProcessName.ToLowerInvariant() + ".exe").ToHashSet();
        // The icons the phone asked for (its favorites): small PNGs, base64.
        var wanted = request.TryGetProperty("icons", out var ids) && ids.ValueKind == JsonValueKind.Array
            ? ids.EnumerateArray().Select(i => i.GetString() ?? "").ToHashSet(StringComparer.OrdinalIgnoreCase) : [];
        var icons = new JsonObject();
        foreach (var app in apps.Where(a => wanted.Contains(a.Exe)))
            if (IconPng(app.Path) is { } png) icons[app.Exe] = png;
        return new JsonObject
        {
            ["allowed"] = true,
            ["apps"] = new JsonArray(apps.Select(a => (JsonNode)new JsonObject { ["id"] = a.Exe, ["name"] = a.Name, ["running"] = running.Contains(a.Exe.ToLowerInvariant()) }).ToArray()),
            ["icons"] = icons
        };
    }

    private static string? IconPng(string path)
    {
        try
        {
            if (AppIcons.IconOf(path) is not System.Windows.Media.Imaging.BitmapSource bitmap) return null;
            var encoder = new System.Windows.Media.Imaging.PngBitmapEncoder();
            encoder.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(bitmap));
            using var stream = new MemoryStream();
            encoder.Save(stream);
            return Convert.ToBase64String(stream.ToArray());
        }
        catch (Exception error) when (error is IOException or NotSupportedException or InvalidOperationException) { return null; }
    }

    // ---- Shared clipboard ----

    /// <summary>The text copied on this computer goes on to the phones that are connected (computers are reached by their own connection).</summary>
    public Task SendToPhonesAsync(JsonObject message) => server.SendToPhonesAsync(message);

    public void ClipboardEvent(JsonElement message, string? deviceId) => main.Clipboard?.OnClip(message);

    /// <summary>A device signed in to this computer's server or left it (a computer that opened after this one shows up here first).</summary>
    public event Action? DevicesChanged;

    public void ProfilesEvent(JsonElement message, string deviceId) => main.ProfileSync?.OnProfiles(message);

    public void ShareEvent(JsonElement message, string deviceId) => main.Share?.OnShare(message, deviceId);

    public void ByeEvent(string deviceId) => main.Peers?.OnBye(deviceId);

    private PhoneMirror? mirror;

    /// <summary>The phones and tablets connected now, whose screen can be asked for.</summary>
    // The name each phone is sold as ("Redmi 14C"), which it says on connecting; its pairing name otherwise.
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, string> marketNames = new();

    public IReadOnlyList<(string Id, string Name)> ScreenPhones() => server.PhonesOnline.Select(p => (p.Id, marketNames.GetValueOrDefault(p.Id, p.Name))).ToArray();

    /// <summary>Asks a phone to show its screen here. Android makes the person accept on the phone; when they do, the window opens by itself.</summary>
    /// <summary>Starts or stops the phone locator's alarm on a phone.</summary>
    public Task<bool> LocateAsync(string phoneId, bool on) =>
        server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "locate", ["on"] = on });

    public async Task OpenScreenAsync(string phoneId, string name)
    {
        if (await WindowsHello.ConfirmAsync(Loc.T("Show the screen of your phone on this computer")) is { } refused)
        {
            log.Write(LogLevel.Info, $"The screen of \"{name}\" was not asked for: {refused}");
            main.Report(Loc.T(refused), false);
            return;
        }
        bool sent = await server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorRequest", ["name"] = ComputerName });
        main.Report(sent ? $"Asked \"{name}\" to share its screen." : $"\"{name}\" is not connected.", sent);
    }

    public void MirrorEvent(string phoneId, string phoneName, JsonElement message)
    {
        if (message.TryGetProperty("type", out var t) && t.GetString() == "mirror")
        {
            _ = dispatcher.InvokeAsync(() => mirror?.Close(phoneId));
            return;
        }
        string? what = message.TryGetProperty("type", out var typeProperty) ? typeProperty.GetString() : null;
        // With Windows locked no phone's screen is shown here.
        if (locked && what is "mirrorFrame" or "mirrorVideo")
        {
            _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" });
            return;
        }
        if (what == "locateStopped") { _ = dispatcher.InvokeAsync(() => Presence.OnLocateStopped(phoneId)); return; }
        if (what == "mirrorCursor")
        {
            string cursor = MirrorFrame.Cursor(message);
            _ = dispatcher.InvokeAsync(() => mirror?.SetCursor(phoneId, cursor));
            return;
        }
        if (what == "mirrorModel")
        {
            if (MirrorFrame.Model(message) is { Length: > 0 } market) marketNames[phoneId] = market;
            return;
        }
        if (what == "mirrorPin")
        {
            int count = message.TryGetProperty("count", out var countProperty) && countProperty.TryGetInt32(out int n) ? n : -1;
            _ = dispatcher.InvokeAsync(() => mirror?.ShowPin(phoneId, count));
            return;
        }
        if (what == "mirrorSwitch")
        {
            string to = message.TryGetProperty("to", out var toProperty) ? toProperty.GetString() ?? "" : "";
            _ = dispatcher.InvokeAsync(() => mirror?.Switching(phoneId, to));
            return;
        }
        if (what == "mirrorNote")
        {
            if (MirrorFrame.Note(message) is { Length: > 0 } note) log.Write(LogLevel.Warning, $"Phone \"{phoneName}\": {note}");
            return;
        }
        if (what == "mirrorAudio")
        {
            if (!MirrorFrame.TryReadAudio(message, out string audioSession, out int rate, out int channels, out byte[] pcm)) return;
            _ = dispatcher.InvokeAsync(() => mirror?.Sound(phoneId, audioSession, rate, channels, pcm));
            return;
        }
        if (message.TryGetProperty("type", out var kind) && kind.GetString() == "mirrorVideo")
        {
            if (!MirrorFrame.TryReadVideo(message, out string videoSession, out long videoId, out bool key, out int w, out int h, out byte[] video)) return;
            bool videoControl = MirrorFrame.Controllable(message);
            string videoLink = MirrorFrame.Link(message);
            int videoFull = MirrorFrame.Full(message);
            string videoName = MirrorFrame.Model(message) is { Length: > 0 } videoModel ? videoModel : phoneName;
            _ = dispatcher.InvokeAsync(() =>
            {
                mirror ??= new PhoneMirror(server, dispatcher, log);
                mirror.NoteLink(phoneId, videoLink);
                mirror.NoteFull(phoneId, videoFull);
                mirror.ShowVideo(phoneId, videoName, videoSession, videoId, key, w, h, video, videoControl);
            });
            return;
        }
        if (!MirrorFrame.TryRead(message, out string session, out long id, out byte[] jpeg)) return;
        bool control = MirrorFrame.Controllable(message);
        string link = MirrorFrame.Link(message);
        string name = MirrorFrame.Model(message) is { Length: > 0 } model ? model : phoneName;
        _ = dispatcher.InvokeAsync(() =>
        {
            mirror ??= new PhoneMirror(server, dispatcher, log);
            mirror.NoteLink(phoneId, link);
            mirror.Show(phoneId, name, session, id, jpeg, control);
        });
    }

    /// <summary>The Presence section of the window.</summary>
    public PresenceViewModel Presence { get; }

    public void PresenceEvent(string phoneId, string phoneName, JsonElement message)
    {
        // The Locator asked from a device: the others that are connected, and making one ring or be quiet.
        if (message.TryGetProperty("ring", out var ring) && ring.ValueKind == JsonValueKind.String)
        {
            string target = ring.GetString() ?? "";
            bool sound = message.TryGetProperty("on", out var s) && s.ValueKind == JsonValueKind.True;
            _ = dispatcher.InvokeAsync(async () =>
            {
                if (target.Length > 0 && target != phoneId) await Presence.RingAsync(target, sound);
                var list = new JsonArray();
                foreach (var (id, name) in ScreenPhones())
                    if (id != phoneId) list.Add(new JsonObject { ["id"] = id, ["name"] = name, ["ringing"] = Presence.IsRinging(id) });
                await server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "ringList", ["devices"] = list });
            });
            return;
        }
        // The settings of this computer's Presence, changed from the app.
        if (message.TryGetProperty("set", out var set) && set.ValueKind == JsonValueKind.True)
        {
            bool? dim = message.TryGetProperty("dim", out var d) && d.ValueKind is JsonValueKind.True or JsonValueKind.False ? d.GetBoolean() : null;
            bool? pause = message.TryGetProperty("pause", out var p) && p.ValueKind is JsonValueKind.True or JsonValueKind.False ? p.GetBoolean() : null;
            int? level = message.TryGetProperty("level", out var l) && l.TryGetInt32(out int number) ? number : null;
            _ = dispatcher.InvokeAsync(() =>
            {
                if (dim is { } wanted) Presence.Dim = wanted;
                if (pause is { } stop) Presence.Pause = stop;
                if (level is { } percent) Presence.DimLevel = percent;
            });
            return;
        }
        if (!message.TryGetProperty("on", out var on) || on.ValueKind is not (JsonValueKind.True or JsonValueKind.False)) return;
        if (!on.GetBoolean())
        {
            _ = dispatcher.InvokeAsync(() => Presence.OnOff(phoneId));
            return;
        }
        if (message.TryGetProperty("here", out var here) && here.ValueKind is JsonValueKind.True or JsonValueKind.False)
        {
            bool seen = here.GetBoolean();
            int away = message.TryGetProperty("away", out var a) && a.TryGetInt32(out int s) ? Math.Clamp(s, 0, 600) : 0;
            // How much of its picture the person fills (per cent); older apps do not say.
            int? fills = message.TryGetProperty("fills", out var f) && f.TryGetInt32(out int size) ? Math.Clamp(size, 0, 100) : null;
            string device = marketNames.GetValueOrDefault(phoneId, phoneName);
            _ = dispatcher.InvokeAsync(() => Presence.OnCamera(phoneId, seen, away, device, fills));
            return;
        }
    }

    // ---- Phones and tablets whose screen brightness is set from here (their video comes from another program) ----

    private readonly Dictionary<string, (ViewModels.MonitorViewModel Monitor, PhoneScreenTransport Transport, int Width, int Height)> screens = [];
    private bool watchingDisplays;

    /// <summary>Devices that switch their brightness sharing on by themselves when they show spacedesk: their size, and whether they were told.</summary>
    private readonly Dictionary<string, (int Width, int Height, bool? Said)> watchers = [];

    /// <summary>Which of these devices is a display of this computer right now (spacedesk).</summary>
    private void PlaceScreens()
    {
        var displays = Core.VirtualDisplays.Spacedesk();
        var taken = new HashSet<string>();
        bool changed = false;
        foreach (var id in screens.Keys.Union(watchers.Keys).ToArray())
        {
            bool shares = screens.TryGetValue(id, out var screen), watches = watchers.TryGetValue(id, out var watcher);
            string? display = Core.VirtualDisplays.Of(displays, shares ? screen.Width : watcher.Width, shares ? screen.Height : watcher.Height, taken);
            if (display is not null) taken.Add(display);
            if (shares)
            {
                changed |= screen.Monitor.AttachedDisplay != display;
                screen.Monitor.AttachedDisplay = display;
            }
            // Said when it changes, and once after each message of the device (to one that is sharing, also a "no":
            // after a restart it must hear that the spacedesk display is gone).
            bool used = display is not null;
            if (watches && watcher.Said != used) Tell(id, used, watcher);
        }
        if (!changed) return;
        // The star may be on this device: its display exists now.
        main.ApplyPreferredMain();
        main.MainDisplayChanged();
    }

    private void Tell(string phoneId, bool used, (int Width, int Height, bool? Said) watcher)
    {
        watchers[phoneId] = (watcher.Width, watcher.Height, used);
        _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "screenUse", ["used"] = used });
    }

    public void ScreenEvent(string phoneId, string phoneName, JsonElement message)
    {
        bool on = message.TryGetProperty("on", out var o) && o.ValueKind == JsonValueKind.True;
        bool auto = message.TryGetProperty("auto", out var a) && a.ValueKind == JsonValueKind.True;
        int percent = message.TryGetProperty("percent", out var p) && p.TryGetInt32(out int value) ? Math.Clamp(value, 0, 100) : 0;
        int width = message.TryGetProperty("w", out var w) && w.TryGetInt32(out int wide) ? wide : 0;
        int height = message.TryGetProperty("h", out var h) && h.TryGetInt32(out int tall) ? tall : 0;
        dispatcher.InvokeAsync(() =>
        {
            if (!watchingDisplays) { watchingDisplays = true; main.DisplaysFound += PlaceScreens; }
            // Told again from scratch on each message: the device forgets it when a connection drops.
            if (auto) watchers[phoneId] = (width, height, null); else watchers.Remove(phoneId);
            if (!on) RemoveScreen(phoneId);
            else if (screens.TryGetValue(phoneId, out var known))
            {
                known.Transport.Told(percent);
                known.Monitor.FollowOwnerBrightness(percent);
            }
            else
            {
                var transport = new PhoneScreenTransport(percent, level =>
                    _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "screenSet", ["percent"] = level }));
                screens[phoneId] = (main.AddRemote(PhoneScreenTransport.Create(phoneId, phoneName, transport)), transport, width, height);
                main.MarkPreferred();
            }
            PlaceScreens();
        });
    }

    public void ScreenGone(string phoneId)
    {
        // A recording of the mouse does not go on for a phone that left.
        lock (recorder) { if (recording is { } now && now.Phone == phoneId) { recording = null; recorder.Stop(); } }
        dispatcher.InvokeAsync(() => { watchers.Remove(phoneId); RemoveScreen(phoneId); mirror?.Lost(phoneId); });
    }

    private void RemoveScreen(string phoneId)
    {
        if (screens.Remove(phoneId, out var screen)) main.RemoveRemote(screen.Monitor);
    }

    public Task ByeAsync() => server.ByeAsync();

    public bool SyncProfiles
    {
        get => main.Settings.SyncProfiles;
        set
        {
            if (value == main.Settings.SyncProfiles) return;
            main.UpdateSettings(main.Settings with { SyncProfiles = value }, shortcutsChanged: false);
            Raise();
            if (value) main.ProfileSync?.Push();
        }
    }

    public void BlobEvent(JsonElement message, string? deviceId) => main.Transfers?.OnBlob(message, deviceId is not null);

    /// <summary>The phones connected now, and a way to send to one of them (files and images).</summary>
    public IReadOnlyList<Core.Remote.PairedPhone> PhonesOnline => server.PhonesOnline;
    public Task<bool> SendToPhoneAsync(string phoneId, JsonObject message) => server.SendToPhoneAsync(phoneId, message);

    /// <summary>A message to every member of the group connected to this computer (phones and computers).</summary>
    public Task SendToMembersAsync(JsonObject message) => server.SendToMembersAsync(message);
    public Task SendToComputersAsync(JsonObject message) => server.SendToComputersAsync(message);
    public Task<bool> SendToComputerAsync(string deviceId, JsonObject message) => server.SendToComputerAsync(deviceId, message);

    /// <summary>The right-click "Send with SwitchMonitor…" of Windows Explorer.</summary>
    public bool ExplorerMenu
    {
        get => main.Settings.ExplorerMenu;
        set
        {
            if (value == main.Settings.ExplorerMenu) return;
            main.UpdateSettings(main.Settings with { ExplorerMenu = value }, shortcutsChanged: false);
            Services.ExplorerMenu.Apply(value, value ? main.Transfers?.Targets().Select(t => (t.Id, t.Name)) : null);
            Raise();
        }
    }

    /// <summary>The web page for phones without the app: not encrypted (a browser cannot do it), so off unless the person turns it on.</summary>
    public bool PhoneWebPage
    {
        get => main.Settings.PhoneWebPage;
        set
        {
            if (value == main.Settings.PhoneWebPage) return;
            main.UpdateSettings(main.Settings with { PhoneWebPage = value }, shortcutsChanged: false);
            server.AllowUnencryptedPage = value;
            Raise();
        }
    }

    public bool SharedClipboard
    {
        get => main.Settings.SharedClipboard;
        set
        {
            if (value == main.Settings.SharedClipboard) return;
            main.UpdateSettings(main.Settings with { SharedClipboard = value }, shortcutsChanged: false);
            Raise();
        }
    }

    /// <summary>Open or close a program, or turn the computer off (needs "Phone as remote"). Off waits 10 s so someone here can cancel it.</summary>
    private async Task<string?> RemoteAsync(string type, JsonElement message)
    {
        if (!main.Settings.PhoneRemote) return RemoteOff;
        string Text(string name) => message.TryGetProperty(name, out var v) ? v.GetString() ?? "" : "";
        try
        {
            switch (type)
            {
                case "launch":
                {
                    var apps = await Automation.InstalledApps.AllAsync();
                    if (apps.FirstOrDefault(a => a.Exe.Equals(Text("id"), StringComparison.OrdinalIgnoreCase)) is not { } app) return "That program is not in the Start menu of this computer.";
                    System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(app.Path) { UseShellExecute = true });
                    return null;
                }
                case "closeapp":
                {
                    // Only a program of this computer's Start menu (the same list the phone shows) can be closed.
                    var known = await Automation.InstalledApps.AllAsync();
                    if (known.FirstOrDefault(a => a.Exe.Equals(Text("id"), StringComparison.OrdinalIgnoreCase)) is not { } listed) return "That program is not in the Start menu of this computer.";
                    string name = System.IO.Path.GetFileNameWithoutExtension(listed.Exe);
                    if (name.Length == 0) return "Unknown program.";
                    int closed = 0;
                    foreach (var process in System.Diagnostics.Process.GetProcessesByName(name))
                        using (process) { try { if (process.CloseMainWindow()) closed++; } catch (InvalidOperationException) { } }
                    return closed > 0 ? null : "That program is not open.";
                }
                default:
                    if (Text("action") == "cancel") { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("shutdown.exe", "/a") { CreateNoWindow = true, UseShellExecute = false }); return null; }
                    if (Text("action") != "shutdown") return "Unknown action.";
                    log.Write(LogLevel.Warning, "A phone asked to turn this computer off: it goes off in 10 s.");
                    System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("shutdown.exe", "/s /t 10 /c \"SwitchMonitor: turned off from a phone. Run shutdown /a to cancel.\"") { CreateNoWindow = true, UseShellExecute = false });
                    return null;
            }
        }
        catch (Exception error) when (error is System.ComponentModel.Win32Exception or InvalidOperationException or System.IO.IOException)
        {
            return "Windows could not do that: " + error.Message;
        }
    }

    private string? Run(string type, JsonElement message)
    {
        SunRow? Row() => message.TryGetProperty("display", out var d) && d.GetString() is { } id
            ? panel.Rows.FirstOrDefault(r => r.Monitor.Key == id) : null;
        int? Int(string name) => message.TryGetProperty(name, out var v) && v.TryGetInt32(out int n) ? n : null;
        bool? Bool(string name) => message.TryGetProperty(name, out var v) && v.ValueKind is JsonValueKind.True or JsonValueKind.False ? v.GetBoolean() : null;

        switch (type)
        {
            case "brightness":
                if (Row() is not { IsReady: true } row) return "That display's brightness cannot be set now.";
                if (Int("value") is not int value) return "Missing brightness value.";
                row.MoveTo(Math.Clamp(value, 0, 100));
                return null;
            case "select":
                if (Row() is not { } chosen) return "Unknown display.";
                if (!panel.PanelOpen) panel.Select(chosen);
                return null;
            case "link":
                if (Bool("on") is not bool on) return "Missing link value.";
                if (panel.HasSeveral && panel.Linked != on) { panel.Linked = on; main.NotifyLinkedByPhone(); }
                else if (main.Settings.LinkBrightness != on) main.SwitchGroupLink(on);
                return null;
            case "profile":
                string? name = message.TryGetProperty("name", out var n) ? n.GetString() : null;
                if (panel.Scenes.FirstOrDefault(s => s.Name == name) is not { } scene) return "Unknown profile.";
                scene.ApplyCommand.Execute(null);
                return null;
            case "media":
            {
                // The media keys of a phone's Remote tab (like a keyboard's): needs the phone to be allowed as mouse and keyboard.
                if (!main.Settings.PhoneInput) return "Turn on \"Phone as mouse and keyboard\" in SwitchMonitor > Settings > Devices on that computer first.";
                string key = message.TryGetProperty("key", out var mk) ? mk.GetString() ?? "" : "";
                int vk = key switch { "playpause" => 0xB3, "next" => 0xB0, "prev" => 0xB1, "stop" => 0xB2, "volup" => 0xAF, "voldown" => 0xAE, "mute" => 0xAD, "seekfwd" or "seekback" => -1, _ => 0 };
                if (vk == 0) return "Unknown media key.";
                // The program that is playing (Brave on YouTube, Spotify…) first; with none, the media keys and the Windows volume.
                _ = Task.Run(async () =>
                {
                    bool handled = key is "volup" or "voldown" or "mute" ? await ActiveMedia.VolumeAsync(key) : await ActiveMedia.CommandAsync(key);
                    if (!handled && vk > 0) main.Share?.Tap(vk);
                });
                return null;
            }
            case "mode":
                if (panel.PictureMode is not { } mode || !panel.ShowsModes) return "Picture modes are available while Custom is in use.";
                if (Int("value") is not int modeValue || mode.Options.FirstOrDefault(o => o.Value == modeValue) is not { } option)
                    return "Unknown picture mode.";
                mode.Selected = option;
                return null;
            case "input":
                if (Row() is not { HasInputs: true } monitor) return "That display has no inputs.";
                if (monitor.Inputs.FirstOrDefault(i => i.Code == Int("code")) is not { } input) return "Unknown input.";
                input.SelectCommand.Execute(null);
                return null;
            case "cycle":
                if (Row() is not { HasInputs: true } cycled) return "That display has no inputs.";
                if (cycled.Inputs.FirstOrDefault(i => i.Code == Int("code")) is not { } stop || Bool("on") is not bool keep) return "Unknown input.";
                stop.InCycle = keep;
                return null;
            case "main":
                if (Row() is not { CanBeMain: true } made) return "That display cannot be the main display now.";
                panel.MakeMain(made);
                return null;
            case "preferred":
                if (Row() is not { IsOn: true } preferred) return "Unknown display.";
                panel.TogglePreferred(preferred);
                return null;
            case "air":
                // A device reading the hand: what it is about to set shows here, on the computer being set.
                Presence.ShowRemoteAir(Bool("off") == true ? null : Int("value"), Bool("sound") == true, Bool("set") == true,
                    message.TryGetProperty("where", out var where) ? where.GetString() : null);
                return null;
            case "volume":
                if (Int("value") is not int level) return "Missing volume value.";
                if (VolumeOwner() is { } volumeOwner) { _ = volumeOwner.SendAsync(new JsonObject { ["type"] = "volume", ["value"] = level }); return null; }
                return WindowsVolume.SetPercent(level) ? null : "No sound output to set.";
            case "mute":
                if (Bool("on") is not bool silent) return "Missing mute value.";
                if (VolumeOwner() is { } muteOwner) { _ = muteOwner.SendAsync(new JsonObject { ["type"] = "mute", ["on"] = silent }); return null; }
                return WindowsVolume.SetMuted(silent) ? null : "No sound output to set.";
            default:
                return $"Unknown command \"{type}\".";
        }
    }

    private volatile bool locked;

    private void OnSession(object sender, Microsoft.Win32.SessionSwitchEventArgs e)
    {
        if (e.Reason == Microsoft.Win32.SessionSwitchReason.SessionUnlock) locked = false;
        if (e.Reason != Microsoft.Win32.SessionSwitchReason.SessionLock) return;
        locked = true;
        dispatcher.InvokeAsync(() => mirror?.StopAll("Windows was locked"));
    }

    public void Dispose()
    {
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged -= OnAddressChanged;
        push.Stop();
        codeClock.Stop();
        Microsoft.Win32.SystemEvents.SessionSwitch -= OnSession;
        mirror?.CloseAll();
        server.Dispose();
        Presence.Dispose();
    }
}
