using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Shapes;
using System.Windows.Threading;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Before the air mouse takes the pointer: the pointer waits in the middle of the monitor, with rings growing around it, and
/// a circle shows where the hand points. When the person has brought the circle onto the pointer, the hand takes over, so
/// it starts from the middle and not from wherever the device happened to be turned.
/// </summary>
public sealed class AirPairing
{
    private const int Box = 380, Dot = 34, Reach = 34;          // in units of 1/96 inch
    private const int HoldMs = 500, QuietMs = 30_000;

    private readonly Dispatcher ui = Application.Current.Dispatcher;
    private Window? rings, ghost;
    private Ellipse? dot;
    private DispatcherTimer? watch;
    private double aimX, aimY;
    private bool aimed;
    private long heard, onSince;
    private volatile bool active;

    /// <summary>Whether the pointer is still the computer's.</summary>
    public bool Active => active;

    /// <summary>Puts the pointer in the middle of a monitor (screen pixels) and waits for the circle to reach it.</summary>
    public void Start(int centreX, int centreY)
    {
        active = true;
        ui.BeginInvoke(() =>
        {
            if (rings is null) Build();
            aimed = false;
            onSince = 0;
            heard = Environment.TickCount64;
            SetCursorPos(centreX, centreY);
            rings!.Show();
            Place(rings, centreX, centreY, Box);
            watch!.Start();
        });
    }

    /// <summary>Where the hand points now (screen pixels). Any thread.</summary>
    public void Aim(double x, double y, string? color) => ui.BeginInvoke(() =>
    {
        if (!active) return;
        (aimX, aimY, aimed, heard) = (x, y, true, Environment.TickCount64);
        if (color is { Length: 7 } && color[0] == '#' && uint.TryParse(color.AsSpan(1), System.Globalization.NumberStyles.HexNumber, null, out uint rgb))
            dot!.Stroke = new SolidColorBrush(Color.FromRgb((byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb));
        ghost!.Show();
        Place(ghost, (int)Math.Round(x), (int)Math.Round(y), Dot);
    });

    public void Stop()
    {
        if (!active) return;
        active = false;
        ui.BeginInvoke(() =>
        {
            watch?.Stop();
            rings?.Hide();
            ghost?.Hide();
        });
    }

    private void Watch()
    {
        long now = Environment.TickCount64;
        if (now - heard > QuietMs) { Stop(); return; }   // the device went away
        if (!aimed || !GetCursorPos(out var at)) return;
        double reach = Reach * VisualTreeHelper.GetDpi(rings!).DpiScaleX;
        if (Math.Abs(at.X - aimX) > reach || Math.Abs(at.Y - aimY) > reach) { onSince = 0; return; }
        if (onSince == 0) onSince = now;
        else if (now - onSince >= HoldMs) Stop();
    }

    private void Build()
    {
        var canvas = new Grid();
        for (int i = 0; i < 3; i++)
        {
            var scale = new ScaleTransform(0.1, 0.1);
            var ring = new Ellipse
            {
                Width = 240, Height = 240, Stroke = new SolidColorBrush(Color.FromRgb(0xF2, 0xF2, 0xF2)), StrokeThickness = 2,
                RenderTransform = scale, RenderTransformOrigin = new Point(0.5, 0.5), Opacity = 0,
            };
            var grow = new DoubleAnimation(0.1, 1, TimeSpan.FromMilliseconds(1800)) { BeginTime = TimeSpan.FromMilliseconds(600 * i), RepeatBehavior = RepeatBehavior.Forever };
            var fade = new DoubleAnimation(0.9, 0, grow.Duration.TimeSpan) { BeginTime = grow.BeginTime, RepeatBehavior = RepeatBehavior.Forever };
            scale.BeginAnimation(ScaleTransform.ScaleXProperty, grow);
            scale.BeginAnimation(ScaleTransform.ScaleYProperty, grow);
            ring.BeginAnimation(UIElement.OpacityProperty, fade);
            canvas.Children.Add(ring);
        }
        canvas.Children.Add(new System.Windows.Controls.Border
        {
            Background = new SolidColorBrush(Color.FromArgb(0xD8, 0x16, 0x16, 0x16)), CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 7, 14, 7),
            HorizontalAlignment = System.Windows.HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 26, 0, 0),
            Child = new TextBlock { Text = Loc.T("Pairing with device"), Foreground = Brushes.White, FontSize = 15, FontWeight = FontWeights.SemiBold },
        });
        rings = Overlay(Box, canvas);
        dot = new Ellipse { Stroke = new SolidColorBrush(Color.FromRgb(0x7F, 0xC8, 0xFF)), StrokeThickness = 3, Fill = new SolidColorBrush(Color.FromArgb(0x30, 0xFF, 0xFF, 0xFF)) };
        ghost = Overlay(Dot, dot);
        watch = new DispatcherTimer(DispatcherPriority.Normal, ui) { Interval = TimeSpan.FromMilliseconds(50) };
        watch.Tick += (_, _) => Watch();
    }

    /// <summary>A drawing over everything that is never activated and that clicks go through.</summary>
    private static Window Overlay(int size, UIElement content)
    {
        var window = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = Brushes.Transparent, ShowInTaskbar = false,
            ShowActivated = false, Topmost = true, ResizeMode = ResizeMode.NoResize, Width = size, Height = size, Content = content,
        };
        var handle = new WindowInteropHelper(window).EnsureHandle();
        SetWindowLong(handle, -20, GetWindowLong(handle, -20) | 0x20 | 0x80 | 0x08000000);
        return window;
    }

    private static void Place(Window window, int x, int y, int size)
    {
        int side = (int)(size * VisualTreeHelper.GetDpi(window).DpiScaleX);
        SetWindowPos(new WindowInteropHelper(window).Handle, -1, x - side / 2, y - side / 2, side, side, 0x10);
    }

    [StructLayout(LayoutKind.Sequential)] private struct CursorPoint { public int X, Y; }
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out CursorPoint point);
    [DllImport("user32.dll")] private static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] private static extern int GetWindowLong(IntPtr window, int index);
    [DllImport("user32.dll")] private static extern int SetWindowLong(IntPtr window, int index, int value);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
}
