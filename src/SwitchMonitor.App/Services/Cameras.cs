using Windows.Media.Capture.Frames;

namespace SwitchMonitor.App.Services;

/// <summary>Which camera is looked through: one that was plugged in, before the computer's own.</summary>
public static class Cameras
{
    public static async Task<(MediaFrameSourceGroup Group, MediaFrameSourceInfo Info)> Pick()
    {
        var groups = await MediaFrameSourceGroup.FindAllAsync();
        return groups.SelectMany(g => g.SourceInfos.Select(i => (Group: g, Info: i)))
            .Where(s => s.Info.SourceKind == MediaFrameSourceKind.Color)
            .OrderBy(s => BuiltIn(s.Group, s.Info))
            .FirstOrDefault();
    }

    /// <summary>A picture no larger than what is looked at: a large one only costs time to copy and to search.</summary>
    public static async Task Lighten(MediaFrameSource source)
    {
        static double Rate(MediaFrameFormat f) => f.FrameRate.Numerator / (double)Math.Max(1u, f.FrameRate.Denominator);
        var best = source.SupportedFormats.Where(f => f.VideoFormat.Width is >= 640 and <= 1280 && Rate(f) >= 15)
            .OrderBy(f => f.VideoFormat.Width * f.VideoFormat.Height).ThenBy(Rate).ThenBy(f => f.Subtype == "NV12" ? 0 : 1).FirstOrDefault();
        if (best is not null) await source.SetFormatAsync(best);
    }

    // Windows does not say it for every webcam: a laptop's own one is also told by its name.
    private static bool BuiltIn(MediaFrameSourceGroup group, MediaFrameSourceInfo info) =>
        info.DeviceInformation?.EnclosureLocation is not null
        || group.DisplayName.Contains("Integrated", StringComparison.OrdinalIgnoreCase)
        || group.DisplayName.Contains("Internal", StringComparison.OrdinalIgnoreCase);
}
