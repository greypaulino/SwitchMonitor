using System.Text.Json;
using System.Text.Json.Nodes;
using SwitchMonitor.Core.Hotkeys;

namespace SwitchMonitor.Core.Settings;

/// <summary>App-wide actions that can have global shortcuts.</summary>
public static class HotkeyAction
{
    public const string BrightnessUp = "brightnessUp";
    public const string BrightnessDown = "brightnessDown";
    /// <summary>Version 2's "Next display" shortcut; read and dropped (* in the brightness panel does it now).</summary>
    public const string RetiredNextMonitor = "nextMonitor";
    /// <summary>Opens (or closes) the brightness panel. On the desktop a bare * does it too.</summary>
    public const string BrightnessPanel = "brightnessPanel";
    public const string NextInput = "nextInput";
    public const string OpenWindow = "openWindow";
    /// <summary>Back to Custom (the person's own settings), like the Custom button of the profile row.</summary>
    public const string CustomProfile = "customProfile";

    public static IReadOnlyList<string> All { get; } = [BrightnessUp, BrightnessDown, BrightnessPanel, NextInput, OpenWindow, CustomProfile];

    public static string Describe(string action) => action switch
    {
        BrightnessUp => "Brightness up",
        BrightnessDown => "Brightness down",
        BrightnessPanel => "Brightness panel",
        NextInput => "Next input",
        OpenWindow => "Open window",
        CustomProfile => "Custom",
        _ => action
    };
}

/// <summary>A shortcut that switches one display to one input (v1: Ctrl+Alt+1 = HDMI 1).</summary>
public sealed record InputShortcut(string MonitorKey, int InputCode, HotkeyChord Chord);

/// <summary>
/// User settings for the v2 app, stored in %LOCALAPPDATA%\SwitchMonitor-v2\settings.json.
/// Every action accepts several shortcuts so the numeric keypad and the main keyboard both work, as in 1.x.
/// </summary>
public sealed record AppSettings
{
    /// <summary>3: Ctrl+Alt+* opens the brightness panel; Next display is no longer a shortcut (* in the panel).</summary>
    public const int CurrentVersion = 3;

    /// <summary>The 1.x defaults: keypad keys plus their US main-keyboard equivalents (-, Shift+=, Shift+8).</summary>
    public static IReadOnlyDictionary<string, IReadOnlyList<HotkeyChord>> DefaultHotkeys { get; } =
        new Dictionary<string, IReadOnlyList<HotkeyChord>>
        {
            [HotkeyAction.BrightnessUp] = [HotkeyChord.Parse("Ctrl+Alt+NumpadAdd"), HotkeyChord.Parse("Ctrl+Alt+Shift+Plus")],
            [HotkeyAction.BrightnessDown] = [HotkeyChord.Parse("Ctrl+Alt+NumpadSubtract"), HotkeyChord.Parse("Ctrl+Alt+Minus")],
            [HotkeyAction.BrightnessPanel] = [HotkeyChord.Parse("Ctrl+Alt+NumpadMultiply"), HotkeyChord.Parse("Ctrl+Alt+Shift+8")],
            [HotkeyAction.NextInput] = [HotkeyChord.Parse("Ctrl+Alt+M")],
            [HotkeyAction.OpenWindow] = [HotkeyChord.Parse("Ctrl+Alt+Shift+M")],
            [HotkeyAction.CustomProfile] = []
        };

    public IReadOnlyDictionary<string, IReadOnlyList<HotkeyChord>> Hotkeys { get; init; } = DefaultHotkeys;

    /// <summary>Per-input shortcuts. Empty on first run; the app then assigns Ctrl+Alt+1..9 like 1.x did.</summary>
    public IReadOnlyList<InputShortcut> InputShortcuts { get; init; } = [];

    /// <summary>True once input shortcuts were assigned or edited, so removing all of them is respected.</summary>
    public bool InputShortcutsAssigned { get; init; }

    /// <summary>
    /// Inputs marked as "another computer is connected" per display key. Next input only visits these (1.x "connected" boxes).
    /// A display without an entry cycles through all of its inputs.
    /// </summary>
    public IReadOnlyDictionary<string, IReadOnlyList<int>> CycleInputs { get; init; } = new Dictionary<string, IReadOnlyList<int>>();

    /// <summary>
    /// The input this computer is plugged into, per display key, learned the first time the display answers here. When another
    /// computer hands the display to this one, this input is sent again so the monitor's own menu stops showing the old port.
    /// </summary>
    public IReadOnlyDictionary<string, int> HomeInputs { get; init; } = new Dictionary<string, int>();

    public AppSettings WithHomeInput(string monitorKey, int code) =>
        this with { HomeInputs = new Dictionary<string, int>(HomeInputs) { [monitorKey] = code } };

    public AppSettings WithoutHomeInput(string monitorKey) =>
        this with { HomeInputs = HomeInputs.Where(p => p.Key != monitorKey).ToDictionary(p => p.Key, p => p.Value) };

    /// <summary>Brightness change for one isolated key tap, in percent (1.x: one point).</summary>
    public int BrightnessStep { get; init; } = 1;

    public bool StartMinimized { get; init; }

    /// <summary>Shows the Advanced tab (red/green/blue, black levels) and the advanced rows of the profile editor.</summary>
    public bool ShowAdvanced { get; init; }

    /// <summary>Sun panel: moving one display's brightness moves the others to the same level (1.x chain button).</summary>
    public bool LinkBrightness { get; init; }
    /// <summary>When the chain was last switched (here or on another computer of the group): the newest one wins.</summary>
    public long LinkBrightnessAt { get; init; }

    /// <summary>A paired phone on the home Wi-Fi may control the displays (off until turned on in Settings).</summary>
    public bool PhoneAccess { get; init; }

    /// <summary>Share this computer's mouse and keyboard with the paired computer (off until turned on in Settings).</summary>
    public bool ShareInput { get; init; }

    /// <summary>"en" or "es"; null until chosen (then the language of Windows decides).</summary>
    public string? Language { get; init; }

    /// <summary>The newest feature the welcome tour has shown (0: it never ran, so the whole tour shows).</summary>
    public int WelcomeSeen { get; init; }

    /// <summary>A paired phone may act as this computer's mouse and keyboard (off until the person turns it on).</summary>
    public bool PhoneInput { get; init; }

    /// <summary>A paired phone may open and close programs and turn this computer off (its Remote tab).</summary>
    public bool PhoneRemote { get; init; }

    /// <summary>What is copied here (text) is copied on the other computers of the group and on the phones, and the other way round.</summary>
    public bool SharedClipboard { get; init; }

    /// <summary>Profiles are kept the same on the computers of the group: the newest change of each one wins (shortcuts stay personal).</summary>
    public bool SyncProfiles { get; init; }

    /// <summary>
    /// The map of the shared mouse: where each other computer's screens sit next to this one's, as {"deviceId":[x,y]} (see
    /// <see cref="Sharing.ShareMap"/>). Empty: they sit side by side, automatically.
    /// </summary>
    public string ShareLayout { get; init; } = "";

    /// <summary>Presence: dimming this computer's displays when nobody is at the desk.</summary>
    public bool PresenceDim { get; init; }
    /// <summary>Presence: what plays is paused when the person leaves, and resumes on return from where they left.</summary>
    public bool PresencePause { get; init; }
    /// <summary>Presence: this computer's own camera watches the desk.</summary>
    public bool PresenceCamera { get; init; }
    /// <summary>Air brightness: a gesture seen by this computer's camera sets the brightness.</summary>
    public bool AirBrightness { get; init; }
    public bool AirSound { get; init; }
    /// <summary>Phone locator (in Presence): the Alarm key is available.</summary>
    public bool PresenceLocator { get; init; }
    public int PresenceDimLevel { get; init; } = 10;

    /// <summary>The web page for phones without the app (not encrypted: a browser cannot do it on a plain address). Off unless turned on.</summary>
    public bool PhoneWebPage { get; init; }

    /// <summary>"Send with SwitchMonitor…" in the right-click menu of files in Windows (on unless turned off).</summary>
    public bool ExplorerMenu { get; init; } = true;

    /// <summary>Where the other computer sits, seen from this one: Right, Left, Above or Below.</summary>
    public Sharing.ShareSide ShareSide { get; init; } = Sharing.ShareSide.Right;

    /// <summary>
    /// Key of the preferred main display: whenever it is connected and Windows uses it, it is made the main display
    /// (when it is gone, Windows moves the main display to another one by itself). Null: no preference.
    /// </summary>
    public string? PreferredMain { get; init; }

    public IReadOnlyList<HotkeyChord> For(string action) =>
        Hotkeys.TryGetValue(action, out var chords) ? chords : [];

    public static string DefaultPath => Path.Combine(AppPaths.DataDirectory, "settings.json");

    public static AppSettings LoadOrCreate(string? path = null)
    {
        path ??= DefaultPath;
        if (!File.Exists(path))
        {
            var defaults = new AppSettings();
            defaults.Save(path);
            return defaults;
        }
        var settings = Parse(File.ReadAllText(path), out bool upgraded);
        if (upgraded) settings.Save(path);
        return settings;
    }

    public void Save(string? path = null)
    {
        path ??= DefaultPath;
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        string temporary = path + ".tmp";
        File.WriteAllText(temporary, ToJson());
        File.Move(temporary, path, overwrite: true);
    }

    public static AppSettings Parse(string json) => Parse(json, out _);

    /// <param name="upgraded">True when the file came from an older preview and was converted.</param>
    public static AppSettings Parse(string json, out bool upgraded)
    {
        using var document = JsonDocument.Parse(json, new JsonDocumentOptions
        {
            CommentHandling = JsonCommentHandling.Skip,
            AllowTrailingCommas = true
        });
        var root = document.RootElement;
        int version = root.TryGetProperty("version", out var v) && v.TryGetInt32(out int parsedVersion) ? parsedVersion : 1;
        // Version 1 was written by the first preview with keypad-only shortcuts nobody edited: take the 1.x defaults.
        upgraded = version < CurrentVersion;

        var hotkeys = new Dictionary<string, IReadOnlyList<HotkeyChord>>(DefaultHotkeys);
        if (version >= 2 && root.TryGetProperty("hotkeys", out var hotkeyObject) && hotkeyObject.ValueKind == JsonValueKind.Object)
            foreach (var property in hotkeyObject.EnumerateObject())
            {
                // Version 2 had a Next display shortcut (Ctrl+Alt+* by default). * now does that inside the brightness
                // panel, and Ctrl+Alt+* opens the panel: the old entry is dropped.
                if (property.Name == HotkeyAction.RetiredNextMonitor) continue;
                if (!HotkeyAction.All.Contains(property.Name))
                    throw new FormatException($"settings.json: unknown shortcut action \"{property.Name}\".");
                hotkeys[property.Name] = ParseChords($"hotkeys.{property.Name}", property.Value);
            }
        var inputShortcuts = new List<InputShortcut>();
        if (root.TryGetProperty("inputShortcuts", out var inputs) && inputs.ValueKind == JsonValueKind.Array)
            foreach (var entry in inputs.EnumerateArray())
            {
                string monitor = entry.TryGetProperty("monitor", out var m) && m.GetString() is { Length: > 0 } key
                    ? key : throw new FormatException("settings.json: every input shortcut needs a \"monitor\".");
                int code = entry.TryGetProperty("input", out var i) && i.TryGetInt32(out int c) && c is > 0 and < 256
                    ? c : throw new FormatException("settings.json: every input shortcut needs an \"input\" code.");
                string text = entry.TryGetProperty("hotkey", out var h) ? h.GetString() ?? "" : "";
                if (!HotkeyChord.TryParse(text, out var chord))
                    throw new FormatException($"settings.json: input shortcut \"{text}\" is not valid (example: Ctrl+Alt+1).");
                inputShortcuts.Add(new InputShortcut(monitor, code, chord));
            }

        var cycle = new Dictionary<string, IReadOnlyList<int>>();
        if (root.TryGetProperty("cycleInputs", out var cycleObject) && cycleObject.ValueKind == JsonValueKind.Object)
            foreach (var property in cycleObject.EnumerateObject())
                cycle[property.Name] = property.Value.EnumerateArray()
                    .Select(e => e.TryGetInt32(out int code) ? code : throw new FormatException("settings.json: cycleInputs holds input codes."))
                    .Distinct().ToArray();

        var defaults = new AppSettings();
        int step = version >= 2 && root.TryGetProperty("brightnessStep", out var s) && s.TryGetInt32(out int parsed)
            ? parsed : defaults.BrightnessStep;
        if (step is < 1 or > 50) throw new FormatException("settings.json: brightnessStep must be between 1 and 50.");

        var homeInputs = new Dictionary<string, int>();
        if (root.TryGetProperty("homeInputs", out var homeObject) && homeObject.ValueKind == JsonValueKind.Object)
            foreach (var entry in homeObject.EnumerateObject())
                if (entry.Value.TryGetInt32(out int homeCode)) homeInputs[entry.Name] = homeCode;

        return new AppSettings
        {
            Hotkeys = hotkeys,
            InputShortcuts = inputShortcuts,
            InputShortcutsAssigned = inputShortcuts.Count > 0 ||
                root.TryGetProperty("inputShortcutsAssigned", out var assigned) && assigned.ValueKind == JsonValueKind.True,
            CycleInputs = cycle,
            HomeInputs = homeInputs,
            BrightnessStep = step,
            StartMinimized = root.TryGetProperty("startMinimized", out var min) && min.ValueKind == JsonValueKind.True,
            ShowAdvanced = root.TryGetProperty("showAdvanced", out var adv) && adv.ValueKind == JsonValueKind.True,
            LinkBrightness = root.TryGetProperty("linkBrightness", out var link) && link.ValueKind == JsonValueKind.True,
            LinkBrightnessAt = root.TryGetProperty("linkBrightnessAt", out var linkAt) && linkAt.ValueKind == JsonValueKind.Number && linkAt.TryGetInt64(out long linkStamp) ? linkStamp : 0,
            PhoneAccess = root.TryGetProperty("phoneAccess", out var phone) && phone.ValueKind == JsonValueKind.True,
            Language = root.TryGetProperty("language", out var lang) && lang.ValueKind == JsonValueKind.String && lang.GetString() is "en" or "es" ? lang.GetString() : null,
            PhoneInput = root.TryGetProperty("phoneInput", out var phoneInput) && phoneInput.ValueKind == JsonValueKind.True,
            PhoneRemote = root.TryGetProperty("phoneRemote", out var phoneRemote) && phoneRemote.ValueKind == JsonValueKind.True,
            SharedClipboard = root.TryGetProperty("sharedClipboard", out var sharedClipboard) && sharedClipboard.ValueKind == JsonValueKind.True,
            SyncProfiles = root.TryGetProperty("syncProfiles", out var syncProfiles) && syncProfiles.ValueKind == JsonValueKind.True,
            ShareLayout = root.TryGetProperty("shareLayout", out var shareLayout) && shareLayout.ValueKind == JsonValueKind.String
                && shareLayout.GetString() is { Length: <= 4000 } layoutText ? layoutText : "",
            PresenceDim = root.TryGetProperty("presenceDim", out var presenceDim) && presenceDim.ValueKind == JsonValueKind.True,
            PresencePause = root.TryGetProperty("presencePause", out var presencePause) && presencePause.ValueKind == JsonValueKind.True,
            PresenceCamera = root.TryGetProperty("presenceCamera", out var presenceCamera) && presenceCamera.ValueKind == JsonValueKind.True,
            AirBrightness = root.TryGetProperty("airBrightness", out var airBrightness) && airBrightness.ValueKind == JsonValueKind.True,
            AirSound = root.TryGetProperty("airSound", out var airSound) && airSound.ValueKind == JsonValueKind.True,
            PresenceLocator = root.TryGetProperty("presenceLocator", out var locator) && locator.ValueKind == JsonValueKind.True,
            PresenceDimLevel = root.TryGetProperty("presenceDimLevel", out var dimLevel) && dimLevel.TryGetInt32(out int dimValue) ? Math.Clamp(dimValue, 0, 100) : 10,
            PhoneWebPage = root.TryGetProperty("phoneWebPage", out var webPage) && webPage.ValueKind == JsonValueKind.True,
            ExplorerMenu = !root.TryGetProperty("explorerMenu", out var explorerMenu) || explorerMenu.ValueKind != JsonValueKind.False,
            WelcomeSeen = root.TryGetProperty("welcomeSeen", out var welcome) && welcome.TryGetInt32(out int seenValue) ? Math.Max(0, seenValue) : 0,
            ShareInput = root.TryGetProperty("shareInput", out var share) && share.ValueKind == JsonValueKind.True,
            ShareSide = root.TryGetProperty("shareSide", out var shareSide) && shareSide.ValueKind == JsonValueKind.String
                && Enum.TryParse<Sharing.ShareSide>(shareSide.GetString(), true, out var side) ? side : Sharing.ShareSide.Right,
            PreferredMain = root.TryGetProperty("preferredMain", out var preferred) && preferred.ValueKind == JsonValueKind.String
                && preferred.GetString() is { Length: > 0 } preferredKey ? preferredKey : null
        };
    }

    /// <summary>"Ctrl+Alt+M", ["Ctrl+Alt+NumpadAdd", "Ctrl+Alt+Shift+Plus"], "" or null (disabled).</summary>
    private static IReadOnlyList<HotkeyChord> ParseChords(string where, JsonElement value)
    {
        IEnumerable<string?> texts = value.ValueKind switch
        {
            JsonValueKind.Null => [],
            JsonValueKind.String => [value.GetString()],
            JsonValueKind.Array => value.EnumerateArray().Select(e => e.GetString()),
            _ => throw new FormatException($"settings.json: {where} must be a shortcut or a list of shortcuts.")
        };
        var result = new List<HotkeyChord>();
        foreach (string? text in texts)
        {
            if (string.IsNullOrWhiteSpace(text)) continue;
            if (!HotkeyChord.TryParse(text, out var chord))
                throw new FormatException($"settings.json: {where} \"{text}\" is not a valid shortcut.");
            if (!result.Contains(chord)) result.Add(chord);
        }
        return result;
    }

    public string ToJson()
    {
        var hotkeys = new JsonObject();
        foreach (string action in HotkeyAction.All)
            hotkeys[action] = new JsonArray(For(action).Select(c => (JsonNode)JsonValue.Create(c.ToString())!).ToArray());
        var inputs = new JsonArray(InputShortcuts.Select(i => (JsonNode)new JsonObject
        {
            ["monitor"] = i.MonitorKey,
            ["input"] = i.InputCode,
            ["hotkey"] = i.Chord.ToString()
        }).ToArray());
        var cycle = new JsonObject();
        foreach (var (key, codes) in CycleInputs)
            cycle[key] = new JsonArray(codes.Select(c => (JsonNode)JsonValue.Create(c)!).ToArray());
        var home = new JsonObject();
        foreach (var (key, code) in HomeInputs) home[key] = code;
        var root = new JsonObject
        {
            ["version"] = CurrentVersion,
            ["hotkeys"] = hotkeys,
            ["inputShortcuts"] = inputs,
            ["inputShortcutsAssigned"] = InputShortcutsAssigned || InputShortcuts.Count > 0,
            ["cycleInputs"] = cycle,
            ["homeInputs"] = home,
            ["brightnessStep"] = BrightnessStep,
            ["startMinimized"] = StartMinimized,
            ["showAdvanced"] = ShowAdvanced,
            ["linkBrightness"] = LinkBrightness,
            ["linkBrightnessAt"] = LinkBrightnessAt,
            ["phoneAccess"] = PhoneAccess,
            ["shareInput"] = ShareInput,
            ["welcomeSeen"] = WelcomeSeen,
            ["phoneInput"] = PhoneInput,
            ["phoneRemote"] = PhoneRemote,
            ["sharedClipboard"] = SharedClipboard,
            ["syncProfiles"] = SyncProfiles,
            ["shareLayout"] = ShareLayout,
            ["explorerMenu"] = ExplorerMenu,
            ["phoneWebPage"] = PhoneWebPage,
            ["presenceDim"] = PresenceDim,
            ["presencePause"] = PresencePause,
            ["presenceCamera"] = PresenceCamera,
            ["airBrightness"] = AirBrightness,
            ["airSound"] = AirSound,
            ["presenceLocator"] = PresenceLocator,
            ["presenceDimLevel"] = PresenceDimLevel,
            ["language"] = Language,
            ["shareSide"] = ShareSide.ToString(),
            ["preferredMain"] = PreferredMain
        };
        return root.ToJsonString(new JsonSerializerOptions { WriteIndented = true });
    }

    /// <summary>
    /// First run on a display with inputs and no input shortcuts anywhere: Ctrl+Alt+1..9 in input order, as 1.x did.
    /// Returns null when nothing needs to change.
    /// </summary>
    public AppSettings? WithDefaultInputShortcuts(string monitorKey, IReadOnlyList<int> inputs)
    {
        if (InputShortcutsAssigned || InputShortcuts.Count > 0 || inputs.Count == 0) return null;
        var taken = Hotkeys.Values.SelectMany(c => c).ToHashSet();
        var added = new List<InputShortcut>();
        int slot = 1;
        foreach (int code in inputs)
        {
            if (slot > 9) break;
            var chord = HotkeyChord.Parse($"Ctrl+Alt+{slot++}");
            if (!taken.Contains(chord)) added.Add(new InputShortcut(monitorKey, code, chord));
        }
        return this with { InputShortcuts = added, InputShortcutsAssigned = true };
    }

    /// <summary>Inputs Next input visits on a display: the marked ones (at least two), otherwise all of them.</summary>
    public IReadOnlyList<int> CycleFor(string monitorKey, IReadOnlyList<int> allInputs)
    {
        if (!CycleInputs.TryGetValue(monitorKey, out var marked)) return allInputs;
        var usable = allInputs.Where(marked.Contains).ToArray();
        return usable.Length >= 2 ? usable : allInputs;
    }

    public AppSettings WithCycleInput(string monitorKey, IReadOnlyList<int> allInputs, int code, bool included)
    {
        var current = CycleInputs.TryGetValue(monitorKey, out var marked) ? marked : allInputs;
        var next = included ? current.Append(code).Distinct() : current.Where(c => c != code);
        var map = new Dictionary<string, IReadOnlyList<int>>(CycleInputs)
        {
            [monitorKey] = allInputs.Where(next.Contains).ToArray()
        };
        return this with { CycleInputs = map };
    }

    /// <summary>Every shortcut with a readable owner, for registration and conflict checks.</summary>
    public IEnumerable<(string Owner, HotkeyChord Chord)> AllShortcuts(Func<InputShortcut, string> describeInput)
    {
        foreach (string action in HotkeyAction.All)
            foreach (var chord in For(action))
                yield return (HotkeyAction.Describe(action), chord);
        foreach (var input in InputShortcuts)
            yield return (describeInput(input), input.Chord);
    }

    /// <summary>
    /// Shortcuts used twice across settings and scenes, as readable messages. Input shortcuts of DIFFERENT displays may share a
    /// combination (it acts on the display under the mouse, see <see cref="Hotkeys.ShortcutRouting"/>); the same display twice, or
    /// an input shortcut against any other kind of shortcut, is still a conflict.
    /// </summary>
    public IReadOnlyList<string> FindConflicts(IEnumerable<(string Owner, HotkeyChord? Chord)> others,
        Func<InputShortcut, string>? describeInput = null)
    {
        describeInput ??= i => $"Input {i.InputCode:X2}";
        var all = new List<(string Owner, HotkeyChord Chord, string? Display)>();
        foreach (string action in HotkeyAction.All)
            foreach (var chord in For(action)) all.Add((HotkeyAction.Describe(action), chord, null));
        foreach (var input in InputShortcuts) all.Add((describeInput(input), input.Chord, input.MonitorKey));
        foreach (var (owner, chord) in others)
            if (chord is HotkeyChord c) all.Add((owner, c, null));
        return all.GroupBy(x => x.Chord)
            .Where(g => g.Count() > 1 && !(g.All(x => x.Display is not null) && g.Select(x => x.Display).Distinct().Count() == g.Count()))
            .Select(g => $"{g.Key} is used by {string.Join(" and ", g.Select(x => x.Owner))}.").ToArray();
    }
}
