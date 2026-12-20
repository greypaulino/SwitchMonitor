using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Threading;

namespace SwitchMonitor.App;

/// <summary>
/// One line above the notification area, in the brightness panel's look, for two seconds: the chain was switched on from
/// another device. It takes no focus and no clicks; opening the brightness panel puts it away.
/// </summary>
public partial class ChainNotice : Window
{
    private readonly DispatcherTimer hold = new() { Interval = TimeSpan.FromSeconds(2) };

    public ChainNotice()
    {
        InitializeComponent();
        hold.Tick += (_, _) => { hold.Stop(); Leave(); };
    }

    public void Flash(bool on)
    {
        Words.Text = Loc.T(on ? "Chain mode on" : "Chain mode off");
        Dot.Fill = on ? new SolidColorBrush(Color.FromRgb(0x4C, 0xD9, 0x7B)) : new SolidColorBrush(Color.FromRgb(0x5A, 0x5A, 0x5A));
        bool translucent = Theme.Current.Appearance == Core.Settings.Appearance.Translucent;
        Card.Margin = new Thickness(translucent ? 0 : 8);
        Width = translucent ? 384 : 400;
        double radius = Theme.PanelCornerRadius(translucent);
        Card.CornerRadius = new CornerRadius(radius);
        GlowRect.RadiusX = GlowRect.RadiusY = Math.Max(0, radius - 1);
        hold.Stop();
        BeginAnimation(OpacityProperty, null);
        Opacity = 0;
        bool parked = !IsVisible;
        if (parked) { Left = -32000; Top = -32000; Show(); }   // laid out before it is moved into place: it never flashes elsewhere
        Theme.FitWindow(this, translucent);
        UpdateLayout();
        var area = SystemParameters.WorkArea;
        double inset = translucent ? 12 : 4;
        Left = area.Right - ActualWidth - inset;
        Top = area.Bottom - ActualHeight - inset;
        Theme.RoundWindow(this, radius, translucent);
        hold.Start();
        if (!parked) { Enter(); return; }
        int frames = 2;
        EventHandler? tick = null;
        tick = (_, _) => { if (--frames > 0) return; CompositionTarget.Rendering -= tick; if (IsVisible) Enter(); };
        CompositionTarget.Rendering += tick;
    }

    private void Enter()
    {
        var time = TimeSpan.FromMilliseconds(220);
        var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
        Slide.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(14, 0, time) { EasingFunction = ease });
        BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, time) { EasingFunction = ease });
    }

    private void Leave()
    {
        var time = TimeSpan.FromMilliseconds(320);
        var fade = new DoubleAnimation(Opacity, 0, time);
        fade.Completed += (_, _) => { if (!hold.IsEnabled) Hide(); };
        Slide.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(0, 12, time) { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseIn } });
        BeginAnimation(OpacityProperty, fade);
    }
}
