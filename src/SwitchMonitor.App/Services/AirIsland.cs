using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;

namespace SwitchMonitor.App.Services;

/// <summary>
/// The island that comes down from the top of the screen with what Air brightness or Air sound is about to set, in the look of the
/// program's own panels. It never takes the focus and clicks pass through it.
/// </summary>
public sealed class AirIsland
{
    private const double Track = 180, Margin = 14, Halo = 28;
    private static readonly Color Glow = Color.FromRgb(0x5A, 0xC8, 0xFA);
    private Window? window;
    private StackPanel? island;
    private Border? halo;
    private readonly ScaleTransform pop = new(1, 1);
    private Border? fill, mark;   // mark: where the level was before the gesture
    private TextBlock? number, line, icon;
    private DispatcherTimer? gone;
    private readonly TranslateTransform slide = new(0, -90);
    private bool out_;
    // The number and the bar glide to where the hand is instead of jumping there.
    private double shown, target;
    private TimeSpan drawn;
    private bool gliding;
    private bool adjusting;
    // The chain's round island beside the other: it pops in when the chain is on, and crossed out it leaves when switched off.
    private const double Round = 58, Gap = 10;
    private Border? circle;
    private TextBlock? link;
    private System.Windows.Shapes.Line? slash;
    private readonly ScaleTransform grow = new(1, 1);
    private readonly RotateTransform turn = new();
    private bool? linked;   // null: no circle

    /// <summary>The number as the hand moves it; with <paramref name="where"/>, the one just set. With <paramref name="hold"/> it
    /// stays until it is told to go or the number is set.</summary>
    public void Show(int percent, string? where = null, bool sound = false, bool hold = false, bool? chain = null, int? from = null)
    {
        if (window is null) Build();
        if (!out_ || sound) NoChain();
        if (chain == true && linked != true || chain == false && linked == true) Chain(chain.Value);
        mark!.Visibility = from is null ? Visibility.Hidden : Visibility.Visible;
        if (from is { } was) mark.Margin = new Thickness(Math.Clamp(Track * was / 100.0 - mark.Width / 2, -1, Track - mark.Width + 1), -4, 0, -4);
        target = percent;
        if (!out_) shown = percent;
        else Glide(true);
        Draw(shown);
        Lit(where is null);
        string title = Loc.T(sound ? "Volume" : "Brightness");
        line!.Text = string.IsNullOrEmpty(where) ? title : $"{title} · {Loc.T(where)}";
        icon!.Text = sound ? "\uE767" : "\uE706";
        if (!out_)
        {
            out_ = true;
            window!.Show();
            Move(0, 1);
        }
        gone!.Stop();
        gone.Interval = TimeSpan.FromSeconds(where is null ? 2.5 : 1.8);
        if (where is not null || !hold) gone.Start();
    }

    /// <summary>The chain was switched on or off (or asked to stay as it is): the circle says so with a little jump.</summary>
    public void Chain(bool on)
    {
        if (window is null) Build();
        linked = on;
        link!.Foreground = on ? new SolidColorBrush(Glow) : Of("MutedBrush");
        slash!.Visibility = on ? Visibility.Hidden : Visibility.Visible;
        circle!.Visibility = Visibility.Visible;
        circle.BeginAnimation(UIElement.OpacityProperty, null);
        circle.Opacity = 1;
        var spring = new BackEase { EasingMode = EasingMode.EaseOut, Amplitude = 0.7 };
        var rise = new DoubleAnimation(0.3, 1, TimeSpan.FromMilliseconds(460)) { EasingFunction = spring };
        grow.BeginAnimation(ScaleTransform.ScaleXProperty, rise);
        grow.BeginAnimation(ScaleTransform.ScaleYProperty, rise);
        turn.BeginAnimation(RotateTransform.AngleProperty, new DoubleAnimation(on ? -90 : 25, 0, TimeSpan.FromMilliseconds(460)) { EasingFunction = spring });
        if (on) return;
        // Off: seen crossed out for a moment, then it shrinks away.
        var after = TimeSpan.FromMilliseconds(1100);
        var shrink = new DoubleAnimation(1, 0.3, TimeSpan.FromMilliseconds(320)) { BeginTime = after, EasingFunction = new BackEase { EasingMode = EasingMode.EaseIn, Amplitude = 0.6 } };
        var go = new DoubleAnimation(1, 0, TimeSpan.FromMilliseconds(320)) { BeginTime = after };
        go.Completed += (_, _) => { if (linked == false) NoChain(); };
        circle.BeginAnimation(UIElement.OpacityProperty, go);
        rise.Completed += (_, _) =>
        {
            if (linked != false) return;
            grow.BeginAnimation(ScaleTransform.ScaleXProperty, shrink);
            grow.BeginAnimation(ScaleTransform.ScaleYProperty, shrink);
        };
        grow.BeginAnimation(ScaleTransform.ScaleXProperty, rise);
        grow.BeginAnimation(ScaleTransform.ScaleYProperty, rise);
    }

    private void NoChain()
    {
        linked = null;
        if (circle is not null) circle.Visibility = Visibility.Hidden;
    }

    public void Hide()
    {
        gone?.Stop();
        Glide(false);
        adjusting = false;
        halo?.BeginAnimation(UIElement.OpacityProperty, null);   // a light left breathing unseen would keep drawing
        if (!out_) return;
        out_ = false;
        Move(-90, 0);
    }

    private void Draw(double percent)
    {
        number!.Text = $"{Math.Round(target)}%";   // the number jumps; only the bar glides
        fill!.Width = Track * percent / 100.0;
    }

    // While the hand moves it: a light breathing behind and the number in its colour. Once set: white, with a little jump.
    private void Lit(bool on)
    {
        number!.Foreground = on ? new SolidColorBrush(Glow) : Of("TextBrush");
        if (on == adjusting) return;
        adjusting = on;
        halo!.BeginAnimation(UIElement.OpacityProperty, on
            ? new DoubleAnimation(0.6, 1, TimeSpan.FromMilliseconds(800)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever }
            : new DoubleAnimation(0, TimeSpan.FromMilliseconds(350)));
        if (on) return;
        var jump = new DoubleAnimation(1.45, TimeSpan.FromMilliseconds(140)) { AutoReverse = true, EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut } };
        pop.BeginAnimation(ScaleTransform.ScaleXProperty, jump);
        pop.BeginAnimation(ScaleTransform.ScaleYProperty, jump);
    }

    private void Glide(bool on)
    {
        if (gliding == on) return;
        gliding = on;
        if (on) { drawn = TimeSpan.Zero; CompositionTarget.Rendering += Frame; }
        else CompositionTarget.Rendering -= Frame;
    }

    private void Frame(object? sender, EventArgs e)
    {
        var at = ((RenderingEventArgs)e).RenderingTime;
        if (at == drawn) return;
        double seconds = drawn == TimeSpan.Zero ? 1.0 / 60 : Math.Min(0.1, (at - drawn).TotalSeconds);
        drawn = at;
        shown += (target - shown) * (1 - Math.Exp(-seconds / 0.09));
        if (Math.Abs(target - shown) < 0.3) shown = target;
        Draw(shown);
        if (shown == target) Glide(false);
    }

    // Comes down quickly and settles gently; leaves unhurried.
    private void Move(double to, double opacity)
    {
        bool coming = opacity > 0;
        var time = TimeSpan.FromMilliseconds(coming ? 520 : 440);
        IEasingFunction ease = coming ? new QuinticEase { EasingMode = EasingMode.EaseOut } : new CubicEase { EasingMode = EasingMode.EaseInOut };
        slide.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(to, time) { EasingFunction = ease });
        var fade = new DoubleAnimation(opacity, coming ? TimeSpan.FromMilliseconds(300) : time) { EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut } };
        if (opacity == 0) fade.Completed += (_, _) => { if (!out_) window!.Hide(); };
        island!.BeginAnimation(UIElement.OpacityProperty, fade);
    }

    private static Brush Of(string key) => (Brush)Application.Current.FindResource(key);

    private void Build()
    {
        number = new TextBlock { FontSize = 22, FontWeight = FontWeights.SemiBold, Foreground = Of("TextBrush"), Width = 62, TextAlignment = TextAlignment.Right, VerticalAlignment = VerticalAlignment.Center, RenderTransform = pop, RenderTransformOrigin = new Point(0.6, 0.5) };
        line = new TextBlock { FontSize = 12, Foreground = Of("MutedBrush"), Margin = new Thickness(0, 0, 0, 6), MaxWidth = Track, TextTrimming = TextTrimming.CharacterEllipsis };
        fill = new Border { Height = 6, CornerRadius = new CornerRadius(3), Background = Of("TextBrush"), HorizontalAlignment = HorizontalAlignment.Left };
        // A notch across the bar, in the glow's colour with a dark edge: it shows over the filled part and the empty one.
        mark = new Border { Width = 5, Height = 14, CornerRadius = new CornerRadius(2.5), Background = new SolidColorBrush(Glow), BorderBrush = Of("PopupBrush"), BorderThickness = new Thickness(1), HorizontalAlignment = HorizontalAlignment.Left, Visibility = Visibility.Hidden };
        var bar = new Grid { Width = Track, Height = 6, Children = { new Border { CornerRadius = new CornerRadius(3), Background = new SolidColorBrush(Color.FromRgb(0x4A, 0x4A, 0x4A)) }, fill, mark } };
        icon = new TextBlock { FontFamily = new FontFamily("Segoe MDL2 Assets"), FontSize = 20, Foreground = Of("TextBrush"), Margin = new Thickness(0, 0, 14, 0), VerticalAlignment = VerticalAlignment.Center };
        var pill = new Border
        {
            Background = Of("PopupBrush"), BorderBrush = Of("CardEdgeBrush"), BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(30),
            Padding = new Thickness(22, 11, 22, 13),
            Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 14, ShadowDepth = 3, Direction = 270, Opacity = 0.45 },
            Child = new StackPanel { Orientation = Orientation.Horizontal, Children = { icon, new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { line, bar } }, number } },
        };
        halo = new Border
        {
            Background = Of("PopupBrush"), CornerRadius = new CornerRadius(30), Opacity = 0,
            Effect = new System.Windows.Media.Effects.DropShadowEffect { Color = Glow, BlurRadius = Halo, ShadowDepth = 0, Opacity = 1 },
        };
        link = new TextBlock { Text = "\uE71B", FontFamily = icon.FontFamily, FontSize = 22, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, RenderTransform = turn, RenderTransformOrigin = new Point(0.5, 0.5) };
        slash = new System.Windows.Shapes.Line { X1 = 17, Y1 = 17, X2 = 39, Y2 = 39, Stroke = Of("TextBrush"), StrokeThickness = 2, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
        circle = new Border
        {
            Width = Round, Height = Round, CornerRadius = new CornerRadius(Round / 2), Margin = new Thickness(Gap, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center,
            Background = Of("PopupBrush"), BorderBrush = Of("CardEdgeBrush"), BorderThickness = new Thickness(1), Visibility = Visibility.Hidden,
            Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 14, ShadowDepth = 3, Direction = 270, Opacity = 0.45 },
            RenderTransform = grow, RenderTransformOrigin = new Point(0.5, 0.5),
            Child = new Grid { Children = { link, slash } },
        };
        // As much room on the left as the circle takes on the right: the island stays in the middle of the screen.
        island = new StackPanel
        {
            Orientation = Orientation.Horizontal, Margin = new Thickness(Halo, Margin, Halo, Halo), Opacity = 0, RenderTransform = slide,
            Children = { new Border { Width = Round + Gap }, new Grid { Children = { halo, pill } }, circle },
        };
        window = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = Brushes.Transparent, Topmost = true,
            ShowInTaskbar = false, ShowActivated = false, IsHitTestVisible = false, SizeToContent = SizeToContent.WidthAndHeight,
            FontFamily = new FontFamily("Segoe UI"), Content = island,
        };
        window.SourceInitialized += (_, _) =>
        {
            nint handle = new WindowInteropHelper(window).Handle;
            SetWindowLong(handle, -20, GetWindowLong(handle, -20) | 0x08000000 | 0x20 | 0x80);   // no focus, clicks pass, not in Alt+Tab
        };
        window.SizeChanged += (_, _) =>
        {
            var area = SystemParameters.WorkArea;
            window.Left = area.Left + (area.Width - window.ActualWidth) / 2;
            window.Top = area.Top;
        };
        gone = new DispatcherTimer();
        gone.Tick += (_, _) => Hide();
    }

    [System.Runtime.InteropServices.DllImport("user32.dll", EntryPoint = "GetWindowLongW")]
    private static extern int GetWindowLong(nint window, int index);
    [System.Runtime.InteropServices.DllImport("user32.dll", EntryPoint = "SetWindowLongW")]
    private static extern int SetWindowLong(nint window, int index, int value);
}
