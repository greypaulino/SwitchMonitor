using System.Text.Json;

namespace SwitchMonitor.Core.Remote;

/// <summary>One picture of a phone's screen, as it arrives: checked before anything decodes it.</summary>
public static class MirrorFrame
{
    public const int MaxData = 700_000;   // base64 characters; a whole message is limited to 1 MB

    /// <summary>The phone as people know it ("Redmi 14C"), or empty when it did not say.</summary>
    public static string Model(JsonElement message) =>
        message.TryGetProperty("model", out var m) && m.ValueKind == JsonValueKind.String ? Clean(m.GetString()!) : "";

    private static string Clean(string text)
    {
        var clean = new string(text.Where(c => !char.IsControl(c)).ToArray()).Trim();
        return clean.Length > 48 ? clean[..48] : clean;
    }

    /// <summary>How the phone reaches this computer: "usb" (cable) or "wifi"; empty when it did not say.</summary>
    public static string Link(JsonElement message) =>
        message.TryGetProperty("link", out var l) && l.ValueKind == JsonValueKind.String && l.GetString() is "usb" or "wifi" ? l.GetString()! : "";

    /// <summary>The long side of the phone's own screen (0 when not said): the window is sized from it, whatever the size of the picture.</summary>
    public static int Full(JsonElement message) =>
        message.TryGetProperty("full", out var f) && f.ValueKind == JsonValueKind.Number && f.TryGetInt32(out int n) && n is > 0 and < 10000 ? n : 0;

    /// <summary>Whether the phone lets the computer touch it (the Accessibility service is on).</summary>
    public static bool Controllable(JsonElement message) => message.TryGetProperty("control", out var c) && c.ValueKind == JsonValueKind.True;

    /// <summary>A piece of the phone's sound: 16-bit mono PCM of a sane rate and length.</summary>
    public static bool TryReadAudio(JsonElement message, out string session, out int rate, out int channels, out byte[] pcm)
    {
        session = ""; rate = 0; channels = 1; pcm = [];
        if (message.TryGetProperty("channels", out var c) && !(c.ValueKind == JsonValueKind.Number && c.TryGetInt32(out channels) && channels is 1 or 2)) return false;
        if (channels == 0) channels = 1;
        if (!message.TryGetProperty("session", out var s) || s.ValueKind != JsonValueKind.String || s.GetString() is not { Length: > 0 and <= 64 } id) return false;
        if (!message.TryGetProperty("rate", out var r) || r.ValueKind != JsonValueKind.Number || !r.TryGetInt32(out rate) || rate is < 8000 or > 48000) return false;
        if (!message.TryGetProperty("data", out var d) || d.ValueKind != JsonValueKind.String || d.GetString() is not { Length: > 0 and <= 30_000 } text) return false;
        try { pcm = Convert.FromBase64String(text); } catch (FormatException) { return false; }
        if (pcm.Length % (2 * channels) != 0) return false;
        session = id;
        return true;
    }

    /// <summary>What the phone's cursor should look like on the computer: "text", "hand" or "arrow".</summary>
    public static string Cursor(JsonElement message) =>
        message.TryGetProperty("kind", out var k) && k.ValueKind == JsonValueKind.String && k.GetString() is "text" or "hand" ? k.GetString()! : "arrow";

    /// <summary>A line from the phone about why something did not work, cleaned for the log.</summary>
    public static string Note(JsonElement message) =>
        message.TryGetProperty("text", out var t) && t.ValueKind == JsonValueKind.String ? Clean(t.GetString()!) : "";

    /// <summary>One piece of H.264 video (Annex B, with its start codes), as the phone sends it.</summary>
    public static bool TryReadVideo(JsonElement message, out string session, out long id, out bool key, out int width, out int height, out byte[] data)
    {
        session = "";
        id = 0;
        key = false;
        width = height = 0;
        data = [];
        if (!message.TryGetProperty("session", out var s) || s.ValueKind != JsonValueKind.String) return false;
        if (!message.TryGetProperty("id", out var i) || i.ValueKind != JsonValueKind.Number || !i.TryGetInt64(out id) || id <= 0) return false;
        if (!message.TryGetProperty("w", out var w) || !w.TryGetInt32(out width) || width is < 16 or > 4096) return false;
        if (!message.TryGetProperty("h", out var h) || !h.TryGetInt32(out height) || height is < 16 or > 4096) return false;
        if (!message.TryGetProperty("data", out var d) || d.ValueKind != JsonValueKind.String) return false;
        key = message.TryGetProperty("key", out var k) && k.ValueKind == JsonValueKind.True;
        session = s.GetString()!;
        string text = d.GetString()!;
        if (session.Length is 0 or > 64 || text.Length is 0 or > MaxData) return false;
        var bytes = new byte[text.Length / 4 * 3 + 3];
        if (!Convert.TryFromBase64String(text, bytes, out int length) || length < 5) return false;
        bool startCode = (bytes[0] == 0 && bytes[1] == 0 && bytes[2] == 1) || (bytes[0] == 0 && bytes[1] == 0 && bytes[2] == 0 && bytes[3] == 1);
        if (!startCode) return false;
        data = bytes[..length];
        return true;
    }

    public static bool TryRead(JsonElement message, out string session, out long id, out byte[] jpeg)
    {
        session = "";
        id = 0;
        jpeg = [];
        if (!message.TryGetProperty("session", out var s) || s.ValueKind != JsonValueKind.String) return false;
        if (!message.TryGetProperty("id", out var i) || i.ValueKind != JsonValueKind.Number || !i.TryGetInt64(out id) || id <= 0) return false;
        if (!message.TryGetProperty("data", out var d) || d.ValueKind != JsonValueKind.String) return false;
        session = s.GetString()!;
        string data = d.GetString()!;
        if (session.Length is 0 or > 64 || data.Length is 0 or > MaxData) return false;
        var bytes = new byte[data.Length / 4 * 3 + 3];
        if (!Convert.TryFromBase64String(data, bytes, out int length) || length < 4 || bytes[0] != 0xFF || bytes[1] != 0xD8) return false;
        jpeg = bytes[..length];
        return true;
    }
}
