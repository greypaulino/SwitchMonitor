using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using SwitchMonitor.Core.Sharing;

namespace SwitchMonitor.App.Services;

/// <summary>
/// The air mouse in "snap" mode (prototype): the pointer is a small circle that floats in open space and holds on to buttons, fields,
/// links and the like, found with Windows' accessibility. What is held gets a blinking border that lights up on a click. The real pointer
/// (hidden meanwhile) goes along, to the middle of what is held, so clicks land there.
/// </summary>
public sealed class SnapPointer
{
    private const int Dot = 26, Ring = 4;
    private Color accent = Color.FromRgb(0x7F, 0xC8, 0xFF);   // light blue unless the phone picks another
    private IntPtr front;
    private Dictionary<SnapTarget, IntPtr> owners = new();   // the window each target is in
    private HashSet<IntPtr> scannedWindows = [];

    private readonly Dispatcher ui = Application.Current.Dispatcher;
    private readonly Action<int, int> move;
    private readonly SnapMagnet magnet = new();
    private Window? window;
    private Border? frame;
    private DispatcherTimer? watch;
    private IReadOnlyList<SnapTarget> targets = [];
    private volatile bool active;
    private double aimX, aimY;
    private bool down, scanning;
    private int setX, setY;
    private long heard, scanned;

    public SnapPointer(Action<int, int> move) => this.move = move;

    /// <summary>The hand points at this place (screen pixels). Any thread.</summary>
    public void Aim(double x, double y, string? color) => ui.BeginInvoke(() =>
    {
        if (!active) Start();
        Paint(color);
        aimX = x; aimY = y; heard = Environment.TickCount64;
        Apply();
    });

    public void Button(bool pressed)
    {
        if (!active) return;
        ui.BeginInvoke(() =>
        {
            down = pressed;
            heard = Environment.TickCount64;
            if (frame is null) return;
            frame.Background = new SolidColorBrush(Color.FromArgb(pressed ? (byte)110 : (byte)0, accent.R, accent.G, accent.B));
            if (!pressed) scanned = 0;   // a click often changes what is there
        });
    }

    public void Stop() => ui.BeginInvoke(() =>
    {
        if (!active) return;
        active = false;
        watch?.Stop();
        window?.Hide();
        magnet.Drop();
        targets = [];
        CursorHider.Show();
    });

    private void Start()
    {
        if (window is null) Build();
        active = true;
        down = false;
        scanned = 0;
        GetCursorPos(out var at);
        setX = at.X; setY = at.Y;
        CursorHider.Hide();
        window!.Show();
        watch!.Start();
    }

    private void Build()
    {
        frame = new Border { BorderThickness = new Thickness(1.5), BorderBrush = new SolidColorBrush(accent) };
        window = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = Brushes.Transparent, ShowInTaskbar = false,
            ShowActivated = false, Topmost = true, ResizeMode = ResizeMode.NoResize, Width = Dot, Height = Dot, Content = frame,
        };
        var handle = new WindowInteropHelper(window).EnsureHandle();
        // Click-through and never activated: it is only a drawing.
        SetWindowLong(handle, -20, GetWindowLong(handle, -20) | 0x20 | 0x80 | 0x08000000);
        watch = new DispatcherTimer(DispatcherPriority.Normal, ui) { Interval = TimeSpan.FromMilliseconds(120) };
        watch.Tick += (_, _) => Watch();
    }

    private void Paint(string? color)
    {
        if (color is not { Length: 7 } || color[0] != '#' || !uint.TryParse(color.AsSpan(1), System.Globalization.NumberStyles.HexNumber, null, out uint rgb)) return;
        var picked = Color.FromRgb((byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb);
        if (picked == accent) return;
        accent = picked;
        if (frame is not null) frame.BorderBrush = new SolidColorBrush(accent);
    }

    private static IntPtr RootAt(double x, double y) => GetAncestor(WindowFromPoint(new Point2 { X = (int)x, Y = (int)y }), 2 /* GA_ROOT */);

    private void Watch()
    {
        GetCursorPos(out var at);
        // Somebody took a real mouse, or the phone went quiet for a long while: back to the ordinary pointer.
        if (Math.Abs(at.X - setX) > 8 || Math.Abs(at.Y - setY) > 8 || Environment.TickCount64 - heard > 60_000) { Stop(); return; }
        // Another window came to the front: what was found no longer counts.
        IntPtr now = GetForegroundWindow();
        if (now != front) { front = now; Forget(); }
        if (!scanning && !down && Environment.TickCount64 - scanned > 700) Scan();
        Apply();   // a neighbour waiting its turn takes over even with the hand still
    }

    private void Forget()
    {
        targets = [];
        owners.Clear();
        scannedWindows.Clear();
        magnet.Drop();
        scanned = 0;
    }

    private void Apply()
    {
        // While a button is held the pointer follows the hand, so dragging and selecting work.
        SnapTarget? held = down ? magnet.Held : magnet.Aim(aimX, aimY, targets, Environment.TickCount64);
        // Something came over it (a window, a menu): it cannot be held through it.
        if (!down && held is { } covered && (!owners.TryGetValue(covered, out var owner) || RootAt(covered.CenterX, covered.CenterY) != owner)) { Forget(); held = null; }
        // The hand reached a window not looked at yet: look now.
        if (!scannedWindows.Contains(RootAt(aimX, aimY))) scanned = 0;
        double x = !down && held is { } h ? h.CenterX : aimX, y = !down && held is { } v ? v.CenterY : aimY;
        setX = (int)Math.Round(x); setY = (int)Math.Round(y);
        move(setX, setY);
        Draw(down ? null : held);
    }

    private SnapTarget? drawn;
    private bool drawnOnce;

    private void Draw(SnapTarget? held)
    {
        var handle = new WindowInteropHelper(window!).Handle;
        if (held is { } t)
        {
            if (drawn == held) return;
            frame!.CornerRadius = new CornerRadius(6);
            SetWindowPos(handle, -1, t.Left - Ring, t.Top - Ring, t.Right - t.Left + 2 * Ring, t.Bottom - t.Top + 2 * Ring, 0x10);
            frame.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(1, 0.35, TimeSpan.FromMilliseconds(420)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever });
        }
        else
        {
            if (drawn is not null || !drawnOnce)
            {
                frame!.BeginAnimation(UIElement.OpacityProperty, null);
                frame.CornerRadius = new CornerRadius(100);
            }
            int size = (int)(Dot * VisualTreeHelper.GetDpi(window!).DpiScaleX);
            SetWindowPos(handle, -1, setX - size / 2, setY - size / 2, size, size, 0x10);
        }
        drawn = held;
        drawnOnce = true;
    }

    /// <summary>Looks, off the screen's thread, for what can be held in the window the hand points at.</summary>
    private void Scan()
    {
        scanning = true;
        scanned = Environment.TickCount64;
        var at = new Point2 { X = (int)aimX, Y = (int)aimY };
        Task.Run(() =>
        {
            var (found, windows) = Find(at);
            ui.BeginInvoke(() =>
            {
                scanning = false;
                if (!active) return;
                if (found.Count > 0 || windows.Count > 0)
                {
                    owners = found;
                    targets = [.. found.Keys];
                    scannedWindows = windows;
                }
                if (!down) Apply();
            });
        });
    }

    private static readonly System.Windows.Automation.Condition Wanted = new AndCondition(
        new PropertyCondition(AutomationElement.IsOffscreenProperty, false),
        new OrCondition(new[]
        {
            ControlType.Button, ControlType.Edit, ControlType.Hyperlink, ControlType.CheckBox, ControlType.RadioButton, ControlType.ComboBox,
            ControlType.MenuItem, ControlType.TabItem, ControlType.ListItem, ControlType.TreeItem, ControlType.SplitButton, ControlType.Slider,
            ControlType.DataItem, ControlType.HeaderItem,
        }.Select(t => (System.Windows.Automation.Condition)new PropertyCondition(AutomationElement.ControlTypeProperty, t))
         // Anything else that says it can be pressed (some programs draw their buttons as something else).
         .Append(new PropertyCondition(AutomationElement.IsInvokePatternAvailableProperty, true)).ToArray()));

    /// <summary>
    /// What can be held around the hand, in every window showing there, in front or behind: only what is not covered by another one
    /// (Windows says which window is on top at each place).
    /// </summary>
    private static (Dictionary<SnapTarget, IntPtr>, HashSet<IntPtr>) Find(Point2 at)
    {
        var found = new Dictionary<SnapTarget, IntPtr>();
        var windows = new HashSet<IntPtr>();
        foreach (var (dx, dy) in Around)
        {
            IntPtr window = RootAt(at.X + dx, at.Y + dy);
            if (window != IntPtr.Zero && windows.Count < 5 && windows.Add(window)) Look(window, found);
        }
        return (found, windows);
    }

    private static readonly (int, int)[] Around = [(0, 0), (-90, 0), (90, 0), (0, -90), (0, 90), (-70, -70), (70, -70), (-70, 70), (70, 70)];

    private static void Look(IntPtr window, Dictionary<SnapTarget, IntPtr> found)
    {
        try
        {
            var request = new CacheRequest();
            request.Add(AutomationElement.BoundingRectangleProperty);
            using (request.Activate())
                foreach (AutomationElement element in AutomationElement.FromHandle(window).FindAll(TreeScope.Descendants, Wanted))
                {
                    var r = element.Cached.BoundingRectangle;
                    // Too thin to matter, or so big that holding it would hold the whole screen.
                    if (r.IsEmpty || r.Width < 8 || r.Height < 8 || r.Width > 900 || r.Height > 300) continue;
                    var target = new SnapTarget((int)r.Left, (int)r.Top, (int)r.Right, (int)r.Bottom);
                    // The same thing told twice (a link inside its button) would be one more stop for nothing.
                    if (found.Keys.Any(o => Math.Abs(o.Left - target.Left) <= 4 && Math.Abs(o.Top - target.Top) <= 4 && Math.Abs(o.Right - target.Right) <= 4 && Math.Abs(o.Bottom - target.Bottom) <= 4)) continue;
                    if (RootAt(target.CenterX, target.CenterY) == window) found[target] = window;
                }
        }
        catch (Exception e) when (e is ElementNotAvailableException or COMException or InvalidOperationException or TimeoutException) { }
    }

    [StructLayout(LayoutKind.Sequential)] private struct Point2 { public int X, Y; }
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out Point2 point);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(Point2 point);
    [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr window, uint flags);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongW")] private static extern int GetWindowLong(IntPtr window, int index);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongW")] private static extern int SetWindowLong(IntPtr window, int index, int value);
}
