using System.Drawing;
using System.Drawing.Drawing2D;
using Forms = System.Windows.Forms;

namespace SwitchMonitor.App.Services;

/// <summary>A phone in the notification area while a phone's screen is being shown here; a click brings its window forward.</summary>
public sealed class PhoneTrayIcon : IDisposable
{
    private readonly Forms.NotifyIcon icon;
    private readonly Icon picture;
    private Action? bring;

    public PhoneTrayIcon()
    {
        picture = Draw();
        icon = new Forms.NotifyIcon { Icon = picture, Text = "SwitchMonitor phone screen", Visible = false };
        icon.MouseClick += (_, e) => { if (e.Button == Forms.MouseButtons.Left) bring?.Invoke(); };
    }

    public void Set(IReadOnlyList<string> names, Action bringForward)
    {
        bring = bringForward;
        string text = names.Count == 0 ? "" : Loc.T("Phone screen") + ": " + string.Join(", ", names);
        icon.Text = text.Length > 63 ? text[..63] : (text.Length == 0 ? "SwitchMonitor phone screen" : text);
        icon.Visible = names.Count > 0;
    }

    /// <summary>A bold white phone (rounded body, a bar for the speaker), drawn large and scaled down by Windows like the sun.</summary>
    private static Icon Draw()
    {
        int size = Math.Max(32, Forms.SystemInformation.SmallIconSize.Width * 2);
        using var bitmap = new Bitmap(size, size);
        using (var g = Graphics.FromImage(bitmap))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Color.Transparent);
            float w = size * 0.50f, h = size * 0.86f, x = (size - w) / 2, y = (size - h) / 2, r = size * 0.12f;
            using var path = new GraphicsPath();
            path.AddArc(x, y, 2 * r, 2 * r, 180, 90);
            path.AddArc(x + w - 2 * r, y, 2 * r, 2 * r, 270, 90);
            path.AddArc(x + w - 2 * r, y + h - 2 * r, 2 * r, 2 * r, 0, 90);
            path.AddArc(x, y + h - 2 * r, 2 * r, 2 * r, 90, 90);
            path.CloseFigure();
            using var body = new Pen(Color.White, size * 0.09f) { LineJoin = LineJoin.Round };
            g.DrawPath(body, path);
            using var bar = new Pen(Color.White, size * 0.08f) { StartCap = LineCap.Round, EndCap = LineCap.Round };
            g.DrawLine(bar, size * 0.43f, y + h - size * 0.12f, size * 0.57f, y + h - size * 0.12f);
        }
        IntPtr handle = bitmap.GetHicon();
        using var temporary = Icon.FromHandle(handle);
        var copy = (Icon)temporary.Clone();
        DestroyIcon(handle);
        return copy;
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern bool DestroyIcon(IntPtr handle);

    public void Dispose()
    {
        icon.Visible = false;
        icon.Dispose();
        picture.Dispose();
    }
}
