using System.Collections.Concurrent;
using System.IO;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using Path = System.Windows.Shapes.Path;
using System.Windows.Threading;
using SwitchMonitor.Core.Diagnostics;
using SwitchMonitor.Core.Remote;

namespace SwitchMonitor.App.Services;

/// <summary>
/// The windows that show the screens of phones, shaped like a phone and always on top (until minimized), and the mouse on them: a
/// click is a tap, a drag a swipe, a long press a hold, the wheel scrolls a little, the right button is Back. Used on the UI thread
/// only; closing a window tells the phone to stop.
/// </summary>
public sealed class PhoneMirror(RemoteServer server, Dispatcher dispatcher, ICoreLog log)
{
    private sealed class View
    {
        public required string Session { get; init; }
        public required string Name { get; init; }
        public required Window Window { get; init; }
        public required Image Picture { get; init; }
        public required Border Bezel { get; init; }
        public required TextBlock ViewOnly { get; init; }
        public required List<UIElement> Keys { get; init; }
        public required Grid Screen { get; init; }
        public required FrameworkElement TopBar { get; init; }
        public required FrameworkElement BottomBar { get; init; }
        public bool TopShown;
        public bool BottomShown;
        public long TopAt, BottomAt, ProbedAt;   // when each island was last wanted, and the mouse last asked the phone what is under it
        public bool Muted;
        public string Id = "";
        public int SrcW, SrcH;   // the size of the picture the phone sends (what the window is sized from)
        public bool TypedLogged;
        public DispatcherTimer? Idle;
        public Action? UpdateSpeaker;
        public bool Portrait;
        public bool Control;
        public double Scale = 1;
        public string Link = "";
        public Action? UpdateLink;
        public string? SwitchTo;      // the connection being changed to, while the waiting screen is up
        public long SwitchAt;
        public Action<string>? ShowWait;
        public Action<int>? HideWait;
        public Action<int>? ShowPin;
        public DispatcherTimer? LostTimer;
        public bool Leaving, Hidden;
        public bool ScreenOff, ScreenBusy, ScreenChecking;
        public DispatcherTimer? ScreenTimer;
        public Action? UpdateScreenKey;
        public int Frames;
        public long Bytes;
        public DateTime Since = DateTime.UtcNow;
        public Point? Down;
        public long DownAt;
        public double Wheel;          // what the wheel asked for and was not sent yet, as a part of the screen's height
        public long WheelNextAt;
        public DispatcherTimer? WheelTimer;
    }

    private readonly Dictionary<string, View> views = [];

    /// <summary>The phones whose screens are shown now (their names) and a way to bring their windows forward; raised on the window's thread.</summary>
    public static event Action<IReadOnlyList<string>, Action>? ActiveChanged;

    private void Announce() => ActiveChanged?.Invoke(views.Values.Select(v => v.Name).ToArray(), BringAll);

    private void BringAll()
    {
        foreach (var v in views.Values)
        {
            if (v.Window.WindowState == WindowState.Minimized) v.Window.WindowState = WindowState.Normal;
            v.Window.Activate();
        }
    }
    private readonly HashSet<string> closed = [];   // sessions the person closed: their late pictures are not shown again

    private const double Bezel = 7;       // the black frame around the screen, in pixels

    public async void Show(string phoneId, string phoneName, string session, long id, byte[] jpeg, bool control)
    {
        try
        {
            if (closed.Contains(session)) { _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" }); return; }
            BitmapSource? picture = await Task.Run(() => Decode(jpeg));
            if (picture is null || Present(phoneId, phoneName, session, picture, control, jpeg.Length) is null) return;
            _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorAck", ["id"] = id });
        }
        catch (Exception ex) { log.Write(LogLevel.Warning, $"The screen of \"{phoneName}\" could not be shown: {ex.Message}"); }
    }

    /// <summary>Shows a picture in the window of that phone (opening it the first time); null when the person closed it.</summary>
    private View? Present(string phoneId, string phoneName, string session, BitmapSource picture, bool control, int bytes, int srcW = 0, int srcH = 0, bool exact = false)
    {
        if (srcW <= 0) { srcW = picture.PixelWidth; srcH = picture.PixelHeight; }
        if (closed.Contains(session)) { _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" }); return null; }
        if (views.TryGetValue(phoneId, out var view) && view.Session != session) { Close(phoneId); view = null; }
        view ??= Open(phoneId, phoneName, session, picture, srcW, srcH);
        // Pictures made to the very size of the window are shown pixel for pixel.
        RenderOptions.SetBitmapScalingMode(view.Picture, exact ? BitmapScalingMode.NearestNeighbor : BitmapScalingMode.HighQuality);
        view.Picture.Source = picture;
        bool portrait = srcH >= srcW;
        if (srcW != view.SrcW || srcH != view.SrcH || portrait != view.Portrait) { view.SrcW = srcW; view.SrcH = srcH; view.Portrait = portrait; Fit(view); }
        if (control != view.Control) { view.Control = control; ShowControl(view); }
        view.Frames++;
        view.Bytes += bytes;
        return view;
    }

    private static void ShowControl(View view)
    {
        foreach (var key in view.Keys) key.Opacity = view.Control ? 1 : 0.35;
        view.ViewOnly.Visibility = view.Control ? Visibility.Collapsed : Visibility.Visible;
    }

    private RemoteServer Server => server;
    private Dispatcher Disp => dispatcher;
    private ICoreLog Log => log;

    private readonly Dictionary<string, VideoLoop> loops = [];

    /// <summary>The size in screen pixels each phone's window shows its picture at (read by the decoding threads).</summary>
    private static readonly System.Collections.Concurrent.ConcurrentDictionary<string, (int Width, int Height)> Targets = new();

    /// <summary>A piece of H.264 video: decoded in order on a thread of its own, answered once played.</summary>
    public void ShowVideo(string phoneId, string phoneName, string session, long id, bool key, int width, int height, byte[] data, bool control)
    {
        if (closed.Contains(session)) { _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" }); return; }
        if (!loops.TryGetValue(phoneId, out var loop) || loop.Session != session)
        {
            loop?.Dispose();
            loop = new VideoLoop(this, phoneId, phoneName, session);
            loops[phoneId] = loop;
        }
        loop.Add(new VideoLoop.Piece(id, key, width, height, data, control));
    }

    private sealed class VideoLoop : IDisposable
    {
        public readonly record struct Piece(long Id, bool Key, int Width, int Height, byte[] Data, bool Control);

        public string Session { get; }
        private readonly PhoneMirror owner;
        private readonly string phoneId, phoneName;
        private readonly BlockingCollection<Piece> queue = new(64);
        private H264Decoder? decoder;
        private int decoderWidth, decoderHeight;
        private bool failed;
        private long keyAskedAt;
        private H264Decoder.Picture? latest;
        private bool latestExact;
        private readonly byte[][] ring = new byte[3][];
        private int ringAt;
        private byte[] scratch = [];
        private bool latestControl;
        private int latestBytes;
        private int srcWidth, srcHeight;
        private double shrinkMs;
        private int shrinks;
        private int scheduled;
        private int decoded;
        private double decodeMs;
        private WriteableBitmap? bitmap;   // used on the window's thread only

        public VideoLoop(PhoneMirror owner, string phoneId, string phoneName, string session)
        {
            this.owner = owner; this.phoneId = phoneId; this.phoneName = phoneName; Session = session;
            new Thread(Run) { IsBackground = true, Name = "mirror video" }.Start();
        }

        private int lost, most;
        private long statAt = Environment.TickCount64;
        private int statDecoded;
        private double statMs;

        public void Add(Piece piece)
        {
            if (queue.IsAddingCompleted) return;
            if (!queue.TryAdd(piece)) lost++;
            if (queue.Count > most) most = queue.Count;
        }

        public void Dispose() { try { queue.CompleteAdding(); } catch (ObjectDisposedException) { } }

        private void Run()
        {
            foreach (var piece in queue.GetConsumingEnumerable())
            {
                if (failed) continue;
                try { Handle(piece); }
                catch (Exception ex)
                {
                    failed = true;
                    owner.Log.Write(LogLevel.Warning, $"The video of \"{phoneName}\" cannot be played here ({ex.Message}); asking for pictures.");
                    _ = owner.Server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorCodec", ["codec"] = "jpeg" });
                }
            }
            decoder?.Dispose();
            if (decoded > 0) owner.Log.Write(LogLevel.Info, $"Video of \"{phoneName}\": {decoded} pieces decoded, {decodeMs / decoded:0.0} ms each{(shrinks > 0 ? $", {shrinkMs / shrinks:0.0} ms to halve" : "")}.");
        }

        private void Handle(Piece piece)
        {
            if (decoder is null || decoderWidth != piece.Width || decoderHeight != piece.Height)
            {
                if (!piece.Key)
                {
                    // Without the start of a picture there is nothing to follow: ask for one.
                    if (Environment.TickCount64 - keyAskedAt > 500)
                    {
                        keyAskedAt = Environment.TickCount64;
                        _ = owner.Server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorKey" });
                    }
                    _ = owner.Server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorAck", ["id"] = piece.Id });
                    return;
                }
                decoder?.Dispose();
                decoder = new H264Decoder(piece.Width, piece.Height);
                decoderWidth = piece.Width; decoderHeight = piece.Height;
            }
            long began = System.Diagnostics.Stopwatch.GetTimestamp();
            var pictures = decoder.Decode(piece.Data, convert: queue.Count == 0);
            double took = System.Diagnostics.Stopwatch.GetElapsedTime(began).TotalMilliseconds;
            decodeMs += took; statMs += took;
            decoded++; statDecoded++;
            if (Environment.TickCount64 - statAt >= 5000)
            {
                owner.Log.Write(LogLevel.Info, $"Video of \"{phoneName}\": {statDecoded / 5.0:0} pieces a second, {statMs / Math.Max(1, statDecoded):0.0} ms to decode each, up to {most} waiting, {lost} lost (threads: {H264Decoder.ThreadsResult}).");
                statAt = Environment.TickCount64; statDecoded = 0; statMs = 0; most = 0; lost = 0;
            }
            _ = owner.Server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorAck", ["id"] = piece.Id });
            if (pictures.Count == 0) return;
            var shrunk = pictures[^1];
            latestExact = false;
            // Made to the size the window shows it at (by averaging), so the screen does not have to squeeze it unevenly.
            if (Targets.TryGetValue(phoneId, out var target) && target.Width * 2 == shrunk.Width && target.Height * 2 == shrunk.Height)
            {
                int need = target.Width * target.Height * 4;
                if (scratch.Length < need) scratch = new byte[need];
                ringAt = (ringAt + 1) % ring.Length;
                if (ring[ringAt] is null || ring[ringAt].Length != need) ring[ringAt] = new byte[need];
                long shrinkBegan = System.Diagnostics.Stopwatch.GetTimestamp();
                Downscaler.Shrink(shrunk.Pixels, shrunk.Width, shrunk.Height, target.Width, target.Height, ring[ringAt], scratch);
                shrinkMs += System.Diagnostics.Stopwatch.GetElapsedTime(shrinkBegan).TotalMilliseconds;
                shrinks++;
                srcWidth = shrunk.Width; srcHeight = shrunk.Height;
                shrunk = new H264Decoder.Picture(target.Width, target.Height, ring[ringAt]);
                latestExact = true;
            }
            else { srcWidth = shrunk.Width; srcHeight = shrunk.Height; shrunk = new H264Decoder.Picture(shrunk.Width, shrunk.Height, (byte[])shrunk.Pixels.Clone()); }
            latest = shrunk;
            latestControl = piece.Control;
            latestBytes = piece.Data.Length;
            if (Interlocked.Exchange(ref scheduled, 1) == 0) owner.Disp.BeginInvoke(Draw);
        }

        private void Draw()
        {
            Volatile.Write(ref scheduled, 0);
            if (latest is not { } picture) return;
            if (bitmap is null || bitmap.PixelWidth != picture.Width || bitmap.PixelHeight != picture.Height)
            {
                // One pixel of the picture is one pixel of the screen: its resolution is the window's.
                var dpi = owner.views.TryGetValue(phoneId, out var shown) ? VisualTreeHelper.GetDpi(shown.Window) : new DpiScale(1, 1);
                bitmap = new WriteableBitmap(picture.Width, picture.Height, 96 * dpi.DpiScaleX, 96 * dpi.DpiScaleY, PixelFormats.Bgra32, null);
            }
            bitmap.WritePixels(new Int32Rect(0, 0, picture.Width, picture.Height), picture.Pixels, picture.Width * 4, 0);
            owner.Present(phoneId, phoneName, Session, bitmap, latestControl, latestBytes, srcWidth, srcHeight, latestExact);
        }
    }

    private static BitmapSource? Decode(byte[] jpeg)
    {
        try
        {
            using var stream = new MemoryStream(jpeg);
            var header = BitmapDecoder.Create(stream, BitmapCreateOptions.DelayCreation, BitmapCacheOption.None).Frames[0];
            if (header.PixelWidth > 4096 || header.PixelHeight > 4096) return null;
            stream.Position = 0;
            var picture = new BitmapImage();
            picture.BeginInit();
            picture.CacheOption = BitmapCacheOption.OnLoad;
            picture.StreamSource = stream;
            picture.EndInit();
            picture.Freeze();
            return picture;
        }
        catch (Exception e) when (e is NotSupportedException or FileFormatException or IOException or ArgumentException) { return null; }
    }

    private static SolidColorBrush Paint(uint rgb, byte alpha = 255)
    {
        var brush = new SolidColorBrush(Color.FromArgb(alpha, (byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb));
        brush.Freeze();
        return brush;
    }

    private static readonly Brush Light = Paint(0xF2F2F2), Soft = Paint(0xA8A8A8);

    private static Path Shape(string data, double thickness = 1.7) => new()
    {
        Data = Geometry.Parse(data), Stroke = Light, StrokeThickness = thickness, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round,
        StrokeLineJoin = PenLineJoin.Round, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, IsHitTestVisible = false
    };

    /// <summary>The Wi-Fi and USB drawings one over the other, each with its own middle in the middle of a 16 × 14 box.</summary>
    private static Canvas Sign(Path wifi, Path usb)
    {
        var box = new Canvas { Width = 16, Height = 14, IsHitTestVisible = false, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        foreach (var path in new[] { wifi, usb })
        {
            var bounds = path.Data.Bounds;
            Canvas.SetLeft(path, 8 - (bounds.Left + bounds.Width / 2));
            Canvas.SetTop(path, 7 - (bounds.Top + bounds.Height / 2));
            box.Children.Add(path);
        }
        return box;
    }

    /// <summary>A key of an island: an icon that lights up under the mouse (red for the one that closes).</summary>
    private static Border IconButton(UIElement icon, string tip, Brush hover, Action click)
    {
        if (icon is FrameworkElement shape) { shape.HorizontalAlignment = HorizontalAlignment.Center; shape.VerticalAlignment = VerticalAlignment.Center; }
        var key = new Border
        {
            Width = 42, Height = 32, CornerRadius = new CornerRadius(12), Background = Brushes.Transparent, Child = icon,
            ToolTip = Loc.T(tip), Cursor = Cursors.Hand
        };
        key.MouseEnter += (_, _) => key.Background = hover;
        key.MouseLeave += (_, _) => key.Background = Brushes.Transparent;
        key.MouseLeftButtonUp += (_, e) => { click(); e.Handled = true; };
        return key;
    }

    /// <summary>An island: a rounded pill apart from the phone, hidden until it is called.</summary>
    private static Border Island(UIElement child, bool top) => new()
    {
        Child = child, CornerRadius = new CornerRadius(20), Background = Paint(0x1E1E1E, 0xF0), BorderBrush = Paint(0x4A4A4A), BorderThickness = new Thickness(1),
        Padding = new Thickness(6, 3, 6, 3), Margin = new Thickness(0, top ? 0 : IslandGap, 0, top ? IslandGap : 0), Opacity = 0, IsHitTestVisible = false,
        VerticalAlignment = top ? VerticalAlignment.Bottom : VerticalAlignment.Top, RenderTransform = new TranslateTransform(0, top ? IslandRow : -IslandRow),
        Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 12, ShadowDepth = 2, Opacity = 0.45 }
    };

    private View Open(string phoneId, string phoneName, string session, BitmapSource first, int srcW, int srcH)
    {
        var image = new Image { Stretch = Stretch.Fill, Cursor = Cursors.Arrow };
        RenderOptions.SetBitmapScalingMode(image, BitmapScalingMode.HighQuality);
        Window? shell = null;
        View? view = null;

        // The top island (the window: grip to move it, sound, minimize, close) and the bottom one (the phone's keys).
        var grip = new Border
        {
            Width = 26, Height = 32, Background = Brushes.Transparent, Cursor = Cursors.SizeAll, ToolTip = Loc.T("Move"),
            Child = Shape("M0,0 L0.01,0 M6,0 L6.01,0 M0,6 L0.01,6 M6,6 L6.01,6 M0,12 L0.01,12 M6,12 L6.01,12", 3)
        };
        ((Path)grip.Child).Stroke = Soft;
        ((Path)grip.Child).HorizontalAlignment = HorizontalAlignment.Center;
        var viewOnly = new TextBlock { Text = Loc.T("View only"), FontSize = 11, Foreground = Soft, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 8, 0), Visibility = Visibility.Collapsed };

        var speaker = new Grid { Width = 16, Height = 14, IsHitTestVisible = false };
        speaker.Children.Add(Shape("M0,4 L3.5,4 L8,0.5 L8,11.5 L3.5,8 L0,8 Z", 1.5));
        var waves = Shape("M10.5,3.2 Q13.5,6 10.5,8.8", 1.5);
        var slash = Shape("M1,12 L14,0", 1.7);
        ((Path)slash).Stroke = Paint(0xFF6B6B);
        speaker.Children.Add(waves);
        speaker.Children.Add(slash);
        var soundKey = IconButton(speaker, "Sound of the phone", Paint(0xFFFFFF, 0x30), () => { if (view is not null) { view.Muted = !view.Muted; view.UpdateSpeaker?.Invoke(); } });
        var minimize = IconButton(Shape("M0,0 L12,0", 1.8), "Minimize", Paint(0xFFFFFF, 0x30), () => Minimize(shell!));
        var close = IconButton(Shape("M0,0 L11,11 M11,0 L0,11", 1.8), "Close", Paint(0xE5484D), () => Leave(shell!));

        var windowKeys = new StackPanel { Orientation = Orientation.Horizontal };
        DockPanel.SetDock(windowKeys, Dock.Right);
        // Turn the phone on its side (or upright), and keep this window above every other one.
        var rotate = IconButton(Shape("M1,6 h11 a1,1 0 0 1 1,1 v4 a1,1 0 0 1 -1,1 h-11 a1,1 0 0 1 -1,-1 v-4 a1,1 0 0 1 1,-1 z M3,3.4 Q7,0.2 11,3.4 M9.3,1.8 L11.2,3.5 L8.7,4", 1.4), "Rotate", Paint(0xFFFFFF, 0x30),
            () => { if (view is not null) Send(phoneId, new JsonObject { ["op"] = "rotate", ["to"] = view.Portrait ? "landscape" : "portrait" }); });
        Border? pinKey = null;
        void Lit() => pinKey!.Background = shell!.Topmost ? Paint(0xFFFFFF, 0x38) : Brushes.Transparent;
        pinKey = IconButton(Shape("M3.6,0.8 h4.8 M4.6,0.8 v4 L2.4,7.6 h8.2 L8.4,4.8 v-4 M6.5,7.6 v5", 1.4), "Always on top", Paint(0xFFFFFF, 0x30), () => { shell!.Topmost = !shell.Topmost; Lit(); });
        pinKey.MouseLeave += (_, _) => Lit();
        pinKey.Loaded += (_, _) => Lit();
        // The phone's own screen off while it is shown here (through adb, with the cable).
        Border? offKey = null;
        void LitOff() => offKey!.Background = view is { ScreenOff: true } ? Paint(0xFFFFFF, 0x38) : Brushes.Transparent;
        offKey = IconButton(Shape("M3.6,1 h5.8 a1,1 0 0 1 1,1 v10 a1,1 0 0 1 -1,1 h-5.8 a1,1 0 0 1 -1,-1 v-10 a1,1 0 0 1 1,-1 z M0.8,13.6 L12.2,0.4", 1.3), "Phone screen off", Paint(0xFFFFFF, 0x30),
            () => { if (view is not null) ToggleScreen(view); });
        offKey.MouseLeave += (_, _) => LitOff();
        windowKeys.Children.Add(soundKey); windowKeys.Children.Add(offKey); windowKeys.Children.Add(rotate); windowKeys.Children.Add(pinKey);
        foreach (var k in new[] { soundKey, offKey, rotate, pinKey, minimize, close }) k.Width = 36;
        DockPanel.SetDock(grip, Dock.Left);
        var topRow = new DockPanel { LastChildFill = true, Background = Brushes.Transparent };
        // How the phone is connected: a Wi-Fi or a USB sign next to the grip.
        var wifiSign = Shape("M1,4.8 Q8,-1.6 15,4.8 M3.6,7.8 Q8,4 12.4,7.8 M6.2,10.6 Q8,9 9.8,10.6", 1.5);
        var usbSign = Shape("M8,11.2 V2.2 M6.1,4.2 L8,1.3 L9.9,4.2 Z M8,9 L4.4,6.9 V5.4 M4.4,3.6 m-1.1,0 a1.1,1.1 0 1,0 2.2,0 a1.1,1.1 0 1,0 -2.2,0 M8,7.2 L11.8,5 V3.9 M10.6,1.7 h2.4 v2.2 h-2.4 Z M8,12.7 m-1.3,0 a1.3,1.3 0 1,0 2.6,0 a1.3,1.3 0 1,0 -2.6,0", 1.3);
        ((Path)usbSign).Stroke = Paint(0x4ADE80);
        var signs = Sign(wifiSign, usbSign);
        signs.LayoutTransform = new ScaleTransform(1.4, 1.4);
        var connection = new Border { Width = 30, Height = 32, Background = Brushes.Transparent, Child = signs, Visibility = Visibility.Collapsed, Cursor = Cursors.Hand };
        // Ctrl + click: by Wi-Fi it tries the cable again; by the cable it goes to Wi-Fi.
        connection.MouseLeftButtonUp += (_, e) =>
        {
            if (view is null || view.Link.Length == 0 || (Keyboard.Modifiers & ModifierKeys.Control) == 0) return;
            string to = view.Link == "usb" ? "wifi" : "usb";
            BeginSwitch(view, to);
            _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorLink", ["to"] = to });
            e.Handled = true;
        };
        DockPanel.SetDock(connection, Dock.Left);
        topRow.Children.Add(grip); topRow.Children.Add(connection); topRow.Children.Add(windowKeys); topRow.Children.Add(viewOnly);
        // Two islands: the phone and its window on the left, minimize and close apart on the right.
        var closing = new StackPanel { Orientation = Orientation.Horizontal };
        closing.Children.Add(minimize); closing.Children.Add(close);
        static Border Pill(UIElement child) => new()
        {
            Child = child, CornerRadius = new CornerRadius(20), Background = Paint(0x1E1E1E, 0xF0), BorderBrush = Paint(0x4A4A4A), BorderThickness = new Thickness(1),
            Padding = new Thickness(5, 3, 5, 3),
            Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 12, ShadowDepth = 2, Opacity = 0.45 }
        };
        var mainPill = Pill(topRow);
        var closePill = Pill(closing);
        mainPill.HorizontalAlignment = HorizontalAlignment.Left;
        closePill.Margin = new Thickness(8, 0, 0, 0);
        DockPanel.SetDock(closePill, Dock.Right);
        var pills = new DockPanel { LastChildFill = true };
        pills.Children.Add(closePill); pills.Children.Add(mainPill);
        var topBar = Island(pills, top: true);
        topBar.Background = null; topBar.BorderThickness = new Thickness(0); topBar.Padding = new Thickness(0); topBar.Effect = null;
        topBar.Margin = new Thickness(4, 0, 4, IslandGap);

        void Press(string key) { if (view is not null) Send(phoneId, new JsonObject { ["op"] = "key", ["key"] = key }); }
        var back = IconButton(Shape("M8,0 L0,6 L8,12 Z", 1.6), "Back", Paint(0xFFFFFF, 0x30), () => Press("back"));
        var home = IconButton(new System.Windows.Shapes.Ellipse { Width = 13, Height = 13, Stroke = Light, StrokeThickness = 1.7 }, "Home", Paint(0xFFFFFF, 0x30), () => Press("home"));
        var recents = IconButton(new System.Windows.Shapes.Rectangle { Width = 12, Height = 12, RadiusX = 2.5, RadiusY = 2.5, Stroke = Light, StrokeThickness = 1.7 }, "Recent apps", Paint(0xFFFFFF, 0x30), () => Press("recents"));
        foreach (var k in new[] { back, home, recents }) k.Width = 58;
        var phoneKeys = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
        phoneKeys.Children.Add(back); phoneKeys.Children.Add(home); phoneKeys.Children.Add(recents);
        var bottomBar = Island(phoneKeys, top: false);
        bottomBar.HorizontalAlignment = HorizontalAlignment.Center;

        var screen = new Grid { Background = Brushes.Black };
        screen.Children.Add(image);

        // Dots for the PIN of the lock screen, which Android leaves out of the picture: one filled per digit; clicks go through.
        var dots = new StackPanel { Orientation = Orientation.Horizontal };
        var pin = new Border
        {
            Child = dots, Background = Paint(0x1E1E1E, 0xD0), CornerRadius = new CornerRadius(18), Padding = new Thickness(12, 10, 12, 10),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, IsHitTestVisible = false, Visibility = Visibility.Collapsed
        };
        screen.Children.Add(pin);

        // The wait while the connection changes: the sign of the new one, breathing, and what is happening.
        var ripple = new System.Windows.Shapes.Ellipse { Width = 72, Height = 72, Stroke = Paint(0x4ADE80), StrokeThickness = 2, RenderTransformOrigin = new Point(0.5, 0.5), RenderTransform = new ScaleTransform(1, 1) };
        var waitWifi = Shape("M1,4.8 Q8,-1.6 15,4.8 M3.6,7.8 Q8,4 12.4,7.8 M6.2,10.6 Q8,9 9.8,10.6", 1.5);
        var waitUsb = Shape("M8,11.2 V2.2 M6.1,4.2 L8,1.3 L9.9,4.2 Z M8,9 L4.4,6.9 V5.4 M4.4,3.6 m-1.1,0 a1.1,1.1 0 1,0 2.2,0 a1.1,1.1 0 1,0 -2.2,0 M8,7.2 L11.8,5 V3.9 M10.6,1.7 h2.4 v2.2 h-2.4 Z M8,12.7 m-1.3,0 a1.3,1.3 0 1,0 2.6,0 a1.3,1.3 0 1,0 -2.6,0", 1.3);
        waitUsb.Stroke = Paint(0x4ADE80);
        var waitSign = Sign(waitWifi, waitUsb);
        waitSign.LayoutTransform = new ScaleTransform(3, 3);
        var waitIcon = new Grid { Width = 130, Height = 130 };
        waitIcon.Children.Add(ripple); waitIcon.Children.Add(waitSign);
        var waitText = new TextBlock { Foreground = Light, FontSize = 15, TextWrapping = TextWrapping.Wrap, TextAlignment = TextAlignment.Center, Margin = new Thickness(24, 8, 24, 0) };
        var waitBody = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        waitBody.Children.Add(waitIcon); waitBody.Children.Add(waitText);
        var wait = new Border { Background = Paint(0x101010, 0xF5), Child = waitBody, Visibility = Visibility.Collapsed };
        screen.Children.Add(wait);

        // The phone: a black frame with round corners around the screen, whose corners are round too.
        var bezel = new Border
        {
            Background = Paint(0x0A0A0A), BorderBrush = Paint(0x424242), BorderThickness = new Thickness(1), Padding = new Thickness(Bezel),
            Child = screen, Cursor = Cursors.SizeAll, VerticalAlignment = VerticalAlignment.Top
        };

        // Rows: the room of the top island, the phone, the room of the bottom one. The islands are drawn first, so they come out from behind the phone.
        var grid = new Grid();
        grid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(IslandRow) });
        grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        grid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(IslandRow) });
        Grid.SetRow(topBar, 0); Grid.SetRow(bezel, 1); Grid.SetRow(bottomBar, 2);
        grid.Children.Add(topBar); grid.Children.Add(bottomBar); grid.Children.Add(bezel);

        var window = new Window
        {
            Title = phoneName,
            WindowStyle = WindowStyle.None,
            AllowsTransparency = true,
            Background = Brushes.Transparent,
            ResizeMode = ResizeMode.NoResize,
            Topmost = true,           // pinned from the start; the pin of the top island lets it go
            Content = grid,
            Focusable = true,
            WindowStartupLocation = WindowStartupLocation.Manual
        };
        shell = window;
        var keys = new List<UIElement> { back, home, recents };
        view = new View
        {
            Session = session, Name = phoneName, Window = window, Picture = image, Bezel = bezel, ViewOnly = viewOnly, Keys = keys,
            Screen = screen, TopBar = topBar, BottomBar = bottomBar, Portrait = srcH >= srcW, Id = phoneId, SrcW = srcW, SrcH = srcH
        };
        var mine = view;
        mine.UpdateSpeaker = () =>
        {
            slash.Visibility = mine.Muted ? Visibility.Visible : Visibility.Collapsed;
            waves.Opacity = mine.Muted ? 0.35 : 1;
            if (mine.Muted && sounds.Remove(phoneId, out var player)) player.Dispose();
        };
        mine.UpdateSpeaker();
        mine.UpdateScreenKey = LitOff;
        mine.ShowPin = count =>
        {
            if (count < 0) { pin.Visibility = Visibility.Collapsed; dots.Children.Clear(); return; }
            count = Math.Min(count, 16);
            int places = Math.Max(4, count);
            while (dots.Children.Count < places) dots.Children.Add(new System.Windows.Shapes.Ellipse
            {
                Width = 11, Height = 11, Margin = new Thickness(5, 0, 5, 0), Stroke = Light, StrokeThickness = 1.5, Fill = Brushes.Transparent,
                RenderTransformOrigin = new Point(0.5, 0.5), RenderTransform = new ScaleTransform()
            });
            while (dots.Children.Count > places) dots.Children.RemoveAt(dots.Children.Count - 1);
            for (int i = 0; i < places; i++)
            {
                var dot = (System.Windows.Shapes.Ellipse)dots.Children[i];
                bool fill = i < count;
                if (fill && dot.Fill != Light)
                {
                    var pop = new DoubleAnimation(1.6, 1, TimeSpan.FromMilliseconds(180)) { EasingFunction = new CubicEase() };
                    dot.RenderTransform.BeginAnimation(ScaleTransform.ScaleXProperty, pop);
                    dot.RenderTransform.BeginAnimation(ScaleTransform.ScaleYProperty, pop);
                }
                dot.Fill = fill ? Light : Brushes.Transparent;
            }
            pin.Visibility = Visibility.Visible;
        };
        mine.ShowWait = to =>
        {
            waitUsb.Visibility = to == "usb" ? Visibility.Visible : Visibility.Collapsed;
            waitWifi.Visibility = to == "usb" ? Visibility.Collapsed : Visibility.Visible;
            ripple.Stroke = to == "usb" ? Paint(0x4ADE80) : Light;
            waitText.Text = Loc.T(to == "usb" ? "Changing to USB connection" : "Changing to Wi-Fi connection");
            var span = TimeSpan.FromSeconds(1.4);
            var grow = new DoubleAnimation(0.6, 1.7, span) { RepeatBehavior = RepeatBehavior.Forever, EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut } };
            ripple.RenderTransform.BeginAnimation(ScaleTransform.ScaleXProperty, grow);
            ripple.RenderTransform.BeginAnimation(ScaleTransform.ScaleYProperty, grow);
            ripple.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0.8, 0, span) { RepeatBehavior = RepeatBehavior.Forever });
            waitSign.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(1, 0.45, TimeSpan.FromSeconds(0.7)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever });
            wait.Visibility = Visibility.Visible;
            wait.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(1, TimeSpan.FromMilliseconds(220)));
        };
        mine.HideWait = delay =>
        {
            var fade = new DoubleAnimation(0, TimeSpan.FromMilliseconds(550)) { BeginTime = TimeSpan.FromMilliseconds(delay), EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut } };
            fade.Completed += (_, _) =>
            {
                wait.Visibility = Visibility.Collapsed;
                ripple.BeginAnimation(UIElement.OpacityProperty, null);
                waitSign.BeginAnimation(UIElement.OpacityProperty, null);
                ripple.RenderTransform.BeginAnimation(ScaleTransform.ScaleXProperty, null);
                ripple.RenderTransform.BeginAnimation(ScaleTransform.ScaleYProperty, null);
            };
            wait.BeginAnimation(UIElement.OpacityProperty, fade);
        };
        mine.UpdateLink = () =>
        {
            connection.Visibility = mine.Link.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            usbSign.Visibility = mine.Link == "usb" ? Visibility.Visible : Visibility.Collapsed;
            wifiSign.Visibility = mine.Link == "wifi" ? Visibility.Visible : Visibility.Collapsed;
            connection.ToolTip = Loc.T(mine.Link == "usb" ? "USB cable. Ctrl + click: change to Wi-Fi" : "Wi-Fi. Ctrl + click: try the USB cable");
        };
        mine.Link = links.GetValueOrDefault(phoneId, "");
        mine.UpdateLink();

        void Drag(object _, MouseButtonEventArgs e) { if (e.ButtonState == MouseButtonState.Pressed) { try { window.DragMove(); } catch (InvalidOperationException) { } } }
        grip.MouseLeftButtonDown += Drag;
        topRow.MouseLeftButtonDown += (s, e) => { if (e.OriginalSource == topRow) Drag(s, e); };
        bezel.MouseLeftButtonDown += (s, e) => { if (e.OriginalSource == bezel) Drag(s, e); };

        // The islands come out when the mouse goes to the top or bottom edge of the screen, stay at least three seconds, and go back when the mouse is not on them.
        topBar.MouseMove += (_, _) => mine.TopAt = Environment.TickCount64;
        bottomBar.MouseMove += (_, _) => mine.BottomAt = Environment.TickCount64;
        screen.MouseMove += (_, e) =>
        {
            long now = Environment.TickCount64;
            var at = e.GetPosition(screen);
            if (at.Y < 38) { mine.TopAt = now; Slide(mine, top: true, true); }
            if (at.Y > screen.ActualHeight - 38) { mine.BottomAt = now; Slide(mine, top: false, true); }
            // What is under the mouse decides its shape: text, something to press, nothing.
            if (mine.Control && mine.Down is null && now - mine.ProbedAt > 90 && Normalize(mine, e.GetPosition(image)) is { } over)
            {
                mine.ProbedAt = now;
                Send(phoneId, new JsonObject { ["op"] = "probe", ["x"] = over.X, ["y"] = over.Y });
            }
        };
        mine.Idle = new DispatcherTimer(DispatcherPriority.Background) { Interval = TimeSpan.FromMilliseconds(250) };
        mine.Idle.Tick += (_, _) =>
        {
            long now = Environment.TickCount64;
            if (mine.TopShown && !topBar.IsMouseOver && now - mine.TopAt > IslandStay) Slide(mine, top: true, false);
            if (mine.BottomShown && !bottomBar.IsMouseOver && now - mine.BottomAt > IslandStay) Slide(mine, top: false, false);
        };
        mine.Idle.Start();

        image.MouseLeftButtonDown += (_, e) =>
        {
            window.Activate();   // the keyboard goes to the phone from here
            Keyboard.Focus(window);
            var at = Normalize(mine, e.GetPosition(image));
            if (at is null) return;
            mine.Down = at;
            mine.DownAt = Environment.TickCount64;
            image.CaptureMouse();
            e.Handled = true;
        };
        image.MouseLeftButtonUp += (_, e) =>
        {
            image.ReleaseMouseCapture();
            if (mine.Down is not { } from) return;
            mine.Down = null;
            var to = Normalize(mine, e.GetPosition(image), clamp: true)!.Value;
            long ms = Environment.TickCount64 - mine.DownAt;
            bool still = Math.Abs(to.X - from.X) < 0.02 && Math.Abs(to.Y - from.Y) < 0.02;
            if (still) Send(phoneId, new JsonObject { ["op"] = ms >= 500 ? "hold" : "tap", ["x"] = from.X, ["y"] = from.Y });
            else Send(phoneId, new JsonObject { ["op"] = "swipe", ["x"] = from.X, ["y"] = from.Y, ["x2"] = to.X, ["y2"] = to.Y, ["ms"] = Math.Clamp(ms, 60, 1500) });
            e.Handled = true;
        };
        image.MouseRightButtonUp += (_, _) => Press("back");
        window.PreviewMouseWheel += (_, e) =>
        {
            if ((Keyboard.Modifiers & ModifierKeys.Control) != 0)
            {
                // Ctrl + wheel: the phone's size on the desktop.
                mine.Scale = Math.Clamp(mine.Scale * (e.Delta > 0 ? 1.08 : 1 / 1.08), 0.45, 1.5);
                Fit(mine);
                e.Handled = true;
                return;
            }
            // A notch moves a little; the notches that come in quick succession add up into one swipe.
            mine.Wheel = Math.Clamp(mine.Wheel + e.Delta / 120.0 * WheelStep, -0.8, 0.8);
            if (mine.WheelTimer is null)
            {
                mine.WheelTimer = new DispatcherTimer(DispatcherPriority.Input) { Interval = TimeSpan.FromMilliseconds(40) };
                mine.WheelTimer.Tick += (_, _) => FlushWheel(phoneId, mine);
            }
            mine.WheelTimer.Start();
            e.Handled = true;
        };

        // The keyboard of the computer types into the field of the phone that has the cursor.
        void Typed()
        {
            if (mine.TypedLogged) return;
            mine.TypedLogged = true;
            log.Write(LogLevel.Info, $"Typing on the screen of \"{phoneName}\".");
        }
        window.PreviewTextInput += (_, e) =>
        {
            if (!mine.Control || (Keyboard.Modifiers & (ModifierKeys.Control | ModifierKeys.Alt)) != 0) return;
            string text = new(e.Text.Where(c => !char.IsControl(c)).ToArray());
            if (text.Length > 0) { Typed(); Send(phoneId, new JsonObject { ["op"] = "text", ["s"] = text }); }
            e.Handled = true;
        };
        window.PreviewKeyDown += (_, e) =>
        {
            if (!mine.Control) return;
            var key = e.Key == Key.System ? e.SystemKey : e.Key;
            string? edit = null;
            if ((Keyboard.Modifiers & ModifierKeys.Control) != 0)
            {
                switch (key)
                {
                    case Key.A: edit = "all"; break;
                    case Key.C: edit = "copy"; break;
                    case Key.X: edit = "cut"; break;
                    case Key.V:
                        string pasted = ClipboardText();
                        if (pasted.Length > 0) { Typed(); Send(phoneId, new JsonObject { ["op"] = "text", ["s"] = pasted }); }
                        e.Handled = true;
                        return;
                    default:
                        edit = key switch
                        {
                            Key.Back => "backspace", Key.Delete => "delete", Key.Left => "left", Key.Right => "right", Key.Home => "home", Key.End => "end", _ => null
                        };
                        break;
                }
            }
            else
            {
                edit = key switch
                {
                    Key.Back => "backspace", Key.Delete => "delete", Key.Enter or Key.Return => "enter",
                    Key.Left => "left", Key.Right => "right", Key.Home => "home", Key.End => "end", _ => null
                };
                if (key == Key.Escape) { Press("back"); e.Handled = true; return; }
            }
            if (edit is null) return;
            Typed();
            Send(phoneId, new JsonObject { ["op"] = "edit", ["key"] = edit, ["shift"] = (Keyboard.Modifiers & ModifierKeys.Shift) != 0, ["ctrl"] = (Keyboard.Modifiers & ModifierKeys.Control) != 0 });
            e.Handled = true;
        };

        Fit(mine);
        // The first time it opens on the right of the desktop, not in the middle.
        var area = SystemParameters.WorkArea;
        window.Left = area.Right - window.Width - 24;
        window.Top = area.Top + Math.Max(0, (area.Height - window.Height) / 2);
        views[phoneId] = mine;
        WatchAlone();
        Announce();
        ShowControl(mine);
        // The phone's own screen goes dark from the start when the cable (adb) is there; the key brings it back.
        if (links.TryGetValue(phoneId, out string? way) && way == "usb") ToggleScreen(mine);
        window.Closed += (_, _) =>
        {
            mine.WheelTimer?.Stop();
            mine.Idle?.Stop();
            if (mine.ScreenOff) { mine.ScreenOff = false; mine.ScreenTimer?.Stop(); screenControl.TurnOn(); }   // the phone's screen comes back with the window
            if (sounds.Remove(phoneId, out var player)) player.Dispose();
            double seconds = Math.Max(1, (DateTime.UtcNow - mine.Since).TotalSeconds);
            log.Write(LogLevel.Info, $"Screen of \"{phoneName}\" closed: {mine.Frames} pictures in {seconds:0} s, {mine.Bytes / Math.Max(1, mine.Frames) / 1024} KB each.");
            if (views.GetValueOrDefault(phoneId) != mine) return;   // closed by the program, not by the person
            views.Remove(phoneId);
            Announce();
            Targets.TryRemove(phoneId, out _);
            closed.Add(mine.Session);
            if (loops.TryGetValue(phoneId, out var loop) && loop.Session == mine.Session) { loop.Dispose(); loops.Remove(phoneId); }
            _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" });
        };
        log.Write(LogLevel.Info, $"Showing the screen of \"{phoneName}\" ({srcW}×{srcH}).");
        window.StateChanged += (_, _) =>
        {
            // Back from the taskbar: it comes up from below.
            if (window.WindowState == WindowState.Normal && mine.Hidden) { mine.Hidden = false; Glide(window, 0, 90, true, 280); }
        };
        window.Opacity = 0;
        window.Show();
        Glide(window, 90, 0, true, 340);   // comes in from the right, fading in
        return mine;
    }

    private readonly Dictionary<string, string> links = [];
    private readonly PhoneScreenControl screenControl = new(log);

    /// <summary>A line in the place of "View only", for a few seconds.</summary>
    private static void Say(View view, string text)
    {
        string was = view.ViewOnly.Text;
        view.ViewOnly.Text = Loc.T(text);
        view.ViewOnly.Visibility = Visibility.Visible;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
        timer.Tick += (_, _) => { timer.Stop(); view.ViewOnly.Text = was; ShowControl(view); };
        timer.Start();
    }

    /// <summary>The phone's screen off or on again; while off, it is watched: if the phone goes to sleep (its power button), the screen is brought back.</summary>
    private async void ToggleScreen(View view)
    {
        if (view.ScreenBusy) return;
        view.ScreenBusy = true;
        try
        {
            if (!view.ScreenOff)
            {
                string? why = await Task.Run(screenControl.TurnOff);
                if (why is not null) { Say(view, why); return; }
                view.ScreenOff = true;
                view.ScreenTimer?.Stop();
                var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
                timer.Tick += async (_, _) =>
                {
                    if (view.ScreenChecking || !view.ScreenOff) return;
                    view.ScreenChecking = true;
                    try
                    {
                        if (await Task.Run(screenControl.Asleep) && view.ScreenOff)
                        {
                            view.ScreenOff = false;
                            timer.Stop();
                            await Task.Run(screenControl.TurnOn);
                            view.UpdateScreenKey?.Invoke();
                        }
                    }
                    finally { view.ScreenChecking = false; }
                };
                view.ScreenTimer = timer;
                timer.Start();
            }
            else
            {
                view.ScreenOff = false;
                view.ScreenTimer?.Stop();
                await Task.Run(screenControl.TurnOn);
            }
        }
        finally { view.ScreenBusy = false; view.UpdateScreenKey?.Invoke(); }
    }

    /// <summary>How the phone reaches this computer now ("usb" or "wifi"), as it says with each piece of video.</summary>
    private static readonly Dictionary<string, int> fulls = [];

    /// <summary>The phone's own long side, so the window keeps its size when the picture sent is smaller (Wi-Fi).</summary>
    public void NoteFull(string phoneId, int full)
    {
        if (full <= 0 || fulls.TryGetValue(phoneId, out int was) && was == full) return;
        fulls[phoneId] = full;
        if (views.TryGetValue(phoneId, out var view)) Fit(view);
    }

    public void NoteLink(string phoneId, string link)
    {
        if (link.Length == 0) return;
        bool changed = links.GetValueOrDefault(phoneId) != link;
        links[phoneId] = link;
        if (!views.TryGetValue(phoneId, out var view)) return;
        if (changed)
        {
            view.Link = link;
            view.UpdateLink?.Invoke();
            log.Write(LogLevel.Info, $"The screen of \"{view.Name}\" now comes {(link == "usb" ? "by the USB cable" : "by Wi-Fi")}.");
        }
        if (view.SwitchTo is { } to && link == to) EndSwitch(view);
    }

    /// <summary>How many digits are in the lock screen's PIN pad; -1 when it is not up.</summary>
    public void ShowPin(string phoneId, int count)
    {
        if (views.TryGetValue(phoneId, out var view)) view.ShowPin?.Invoke(count);
    }

    /// <summary>The phone says it is about to move to the other connection.</summary>
    public void Switching(string phoneId, string to)
    {
        if (to is "usb" or "wifi" && views.TryGetValue(phoneId, out var view) && view.Link != to) BeginSwitch(view, to);
    }

    private static void BeginSwitch(View view, string to)
    {
        view.SwitchTo = to;
        long at = view.SwitchAt = Environment.TickCount64;
        view.ShowWait?.Invoke(to);
        // Nothing came of it (no cable, say): back to the picture, saying so.
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(35) };
        timer.Tick += (_, _) =>
        {
            timer.Stop();
            if (view.SwitchTo is null || view.SwitchAt != at) return;
            view.SwitchTo = null;
            view.HideWait?.Invoke(0);
            Say(view, "Could not change the connection");
        };
        timer.Start();
    }

    /// <summary>The picture is coming again: the wait fades into it, after being up long enough to be read.</summary>
    private static void EndSwitch(View view)
    {
        view.SwitchTo = null;
        view.HideWait?.Invoke((int)Math.Max(350, 1300 - (Environment.TickCount64 - view.SwitchAt)));
    }

    /// <summary>The phone's connection dropped: it may come back by the other way (cable or Wi-Fi), so the window waits a few seconds before it goes.</summary>
    public void Lost(string phoneId)
    {
        if (!views.TryGetValue(phoneId, out var view)) return;
        long before = view.Frames;
        view.LostTimer?.Stop();
        var timer = new DispatcherTimer(DispatcherPriority.Normal, dispatcher) { Interval = TimeSpan.FromSeconds(view.SwitchTo is null ? 8 : 30) };   // a change of connection takes longer
        timer.Tick += (_, _) =>
        {
            timer.Stop();
            if (views.GetValueOrDefault(phoneId) == view && view.Frames == before) Close(phoneId);
        };
        view.LostTimer = timer;
        timer.Start();
    }

    /// <summary>Moves the window and fades it: in (from [dx],[dy] away) or out (toward them). [done] runs when it ends.</summary>
    private static void Glide(Window w, double dx, double dy, bool show, int ms, Action? done = null)
    {
        double left = w.Left, top = w.Top;
        var span = TimeSpan.FromMilliseconds(ms);
        var ease = new CubicEase { EasingMode = show ? EasingMode.EaseOut : EasingMode.EaseIn };
        if (dx != 0) w.BeginAnimation(Window.LeftProperty, new DoubleAnimation(show ? left + dx : left, show ? left : left + dx, span) { EasingFunction = ease });
        if (dy != 0) w.BeginAnimation(Window.TopProperty, new DoubleAnimation(show ? top + dy : top, show ? top : top + dy, span) { EasingFunction = ease });
        var fade = new DoubleAnimation(show ? 0 : 1, show ? 1 : 0, span) { EasingFunction = ease };
        fade.Completed += (_, _) =>
        {
            w.BeginAnimation(Window.LeftProperty, null);
            w.BeginAnimation(Window.TopProperty, null);
            w.BeginAnimation(UIElement.OpacityProperty, null);
            w.Left = left; w.Top = top; w.Opacity = show ? 1 : 0;
            done?.Invoke();
        };
        w.BeginAnimation(UIElement.OpacityProperty, fade);
    }

    private void Minimize(Window w)
    {
        var view = views.Values.FirstOrDefault(v => v.Window == w);
        if (view is null || view.Leaving || view.Hidden) return;
        Glide(w, 0, 90, false, 200, () => { view.Hidden = true; w.WindowState = WindowState.Minimized; });
    }

    /// <summary>The person closes the window: it leaves to the right, fading out.</summary>
    private void Leave(Window w)
    {
        var view = views.Values.FirstOrDefault(v => v.Window == w);
        if (view is null) { w.Close(); return; }
        if (view.Leaving) return;
        view.Leaving = true;
        Glide(w, 90, 0, false, 220, w.Close);
    }

    private const double IslandRow = 54;     // room above and below the phone for the islands
    private const double IslandGap = 8;      // between an island and the phone
    private const long IslandStay = 3000;    // milliseconds an island stays out without the mouse on it or near its edge

    // Nobody at the keyboard or mouse for this long: the phones stop being shown.
    private static readonly TimeSpan LeftAlone = TimeSpan.FromMinutes(15);
    private DispatcherTimer? aloneTimer;

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct LastInput { public uint Size; public uint Time; }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern bool GetLastInputInfo(ref LastInput info);

    private void WatchAlone()
    {
        if (aloneTimer is not null) return;
        aloneTimer = new DispatcherTimer(DispatcherPriority.Background, dispatcher) { Interval = TimeSpan.FromSeconds(30) };
        aloneTimer.Tick += (_, _) =>
        {
            var info = new LastInput { Size = 8 };
            if (views.Count > 0 && GetLastInputInfo(ref info) && (uint)Environment.TickCount - info.Time >= LeftAlone.TotalMilliseconds)
                StopAll("nobody has used this computer for a while");
        };
        aloneTimer.Start();
    }

    /// <summary>Ends every sharing: the phones are told to stop and the windows go.</summary>
    public void StopAll(string why)
    {
        foreach (var (phoneId, view) in views.ToArray())
        {
            log.Write(LogLevel.Info, $"Screen of \"{view.Name}\" stopped: {why}.");
            closed.Add(view.Session);
            _ = server.SendToPhoneAsync(phoneId, new JsonObject { ["type"] = "mirrorStop" });
            Close(phoneId, animate: false);
        }
    }

    private readonly Dictionary<string, PcmPlayer> sounds = [];

    /// <summary>What the phone is playing: sent to this computer's speakers while the window is open and the sound is on.</summary>
    public void Sound(string phoneId, string session, int rate, int channels, byte[] pcm)
    {
        if (!views.TryGetValue(phoneId, out var view) || view.Session != session || view.Muted) return;
        try
        {
            if (!sounds.TryGetValue(phoneId, out var player) || player.Rate != rate || player.Channels != channels)
            {
                player?.Dispose();
                player = new PcmPlayer(rate, channels);
                sounds[phoneId] = player;
                log.Write(LogLevel.Info, $"Playing the sound of \"{view.Name}\" ({rate} Hz, {(channels == 2 ? "stereo" : "mono")}).");
            }
            player.Write(pcm);
        }
        catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            view.Muted = true;
            view.UpdateSpeaker?.Invoke();
            log.Write(LogLevel.Warning, $"The sound of \"{view.Name}\" cannot be played here: {ex.Message}");
        }
    }

    /// <summary>The shape the phone says the mouse should have on its screen (text, something to press, nothing).</summary>
    public void SetCursor(string phoneId, string kind)
    {
        if (!views.TryGetValue(phoneId, out var view)) return;
        view.Picture.Cursor = kind switch { "text" => Cursors.IBeam, "hand" => Cursors.Hand, _ => Cursors.Arrow };
    }

    private static string ClipboardText()
    {
        try
        {
            string text = Clipboard.ContainsText() ? Clipboard.GetText() : "";
            return text.Length > 5000 ? text[..5000] : text;
        }
        catch (System.Runtime.InteropServices.COMException) { return ""; }
    }

    /// <summary>Brings an island out of the phone or takes it back, sliding.</summary>
    private static void Slide(View view, bool top, bool show)
    {
        if (top ? view.TopShown == show : view.BottomShown == show) return;
        if (top) view.TopShown = show; else view.BottomShown = show;
        var bar = top ? view.TopBar : view.BottomBar;
        double hidden = top ? IslandRow : -IslandRow;   // toward the phone, behind it
        var move = new DoubleAnimation(show ? 0 : hidden, TimeSpan.FromMilliseconds(show ? 220 : 170)) { EasingFunction = new CubicEase { EasingMode = show ? EasingMode.EaseOut : EasingMode.EaseIn } };
        var fade = new DoubleAnimation(show ? 1 : 0, TimeSpan.FromMilliseconds(show ? 200 : 150));
        bar.IsHitTestVisible = show;
        ((TranslateTransform)bar.RenderTransform).BeginAnimation(TranslateTransform.YProperty, move);
        bar.BeginAnimation(UIElement.OpacityProperty, fade);
    }

    /// <summary>What one notch of the wheel moves, as a part of the screen's height.</summary>
    private const double WheelStep = 0.06;

    private void FlushWheel(string phoneId, View view)
    {
        if (Math.Abs(view.Wheel) < 0.004) { view.Wheel = 0; view.WheelTimer?.Stop(); return; }
        long now = Environment.TickCount64;
        if (now < view.WheelNextAt) return;   // the phone is still doing the last one: what came meanwhile adds up
        double move = view.Wheel;
        view.Wheel = 0;
        // Wheel up: the finger goes down. Slow enough that the page does not run on after it.
        long ms = (long)(160 + Math.Abs(move) * 500);
        view.WheelNextAt = now + ms + 60;
        Send(phoneId, new JsonObject { ["op"] = "swipe", ["x"] = 0.5, ["y"] = 0.5 - move / 2, ["x2"] = 0.5, ["y2"] = 0.5 + move / 2, ["ms"] = ms });
    }

    /// <summary>A point of the window as a place on the phone's screen (0 to 1 each way), or null outside the picture.</summary>
    private static Point? Normalize(View view, Point at, bool clamp = false)
    {
        double w = view.Picture.ActualWidth, h = view.Picture.ActualHeight;
        if (w <= 0 || h <= 0) return null;
        double x = at.X / w, y = at.Y / h;
        if (!clamp && (x < 0 || x > 1 || y < 0 || y > 1)) return null;
        return new Point(Math.Clamp(x, 0, 1), Math.Clamp(y, 0, 1));
    }

    private void Send(string phoneId, JsonObject command)
    {
        if (!views.TryGetValue(phoneId, out var view) || !view.Control) return;   // the phone ignores it anyway when it is not allowed
        command["type"] = "mirrorInput";
        _ = server.SendToPhoneAsync(phoneId, command);
    }

    /// <summary>The size of the phone on the desktop: its screen's shape, scaled, with its corners.</summary>
    private static void Fit(View view)
    {
        var area = SystemParameters.WorkArea;
        double ratio = (double)view.SrcW / view.SrcH;
        double frame = 2 * (Bezel + 1);
        double available = area.Height * 0.95 * view.Scale - frame - 2 * IslandRow;
        double most = area.Width * 0.7 * view.Scale;
        // A phone on its side takes the same room as the upright one, turned: its long side is as long as the upright window's height.
        bool land = view.SrcW > view.SrcH;
        double longest = land ? view.SrcW : view.SrcH;
        if (fulls.TryGetValue(view.Id, out int full) && full > longest) longest = full;
        // Sharp text needs the picture shown at a whole fraction of its size (a half, a third): the screen then averages whole pixels
        // instead of skipping some. The biggest such size that fits is used, unless it would leave much of the room empty.
        var dpi = VisualTreeHelper.GetDpi(view.Window);
        double side = available;
        for (int k = 1; k <= 4; k++)
        {
            double whole = longest / k / (land ? dpi.DpiScaleX : dpi.DpiScaleY);
            if (whole > available || (land ? whole : whole * ratio) > most) continue;
            if (whole >= available * 0.72) side = whole;
            break;
        }
        double height = land ? side / ratio : side;
        double width = land ? side : side * ratio;
        if (width > most) { width = most; height = width / ratio; }
        width = Math.Round(width * dpi.DpiScaleX) / dpi.DpiScaleX;
        height = Math.Round(height * dpi.DpiScaleY) / dpi.DpiScaleY;
        Targets[view.Id] = ((int)Math.Round(width * dpi.DpiScaleX), (int)Math.Round(height * dpi.DpiScaleY));   // what the video is made to fit
        view.Picture.SnapsToDevicePixels = true;
        view.Picture.UseLayoutRounding = true;
        view.Screen.Width = width;
        view.Screen.Height = height;
        // Round corners like the phone's: a bit of the screen's width, the frame a little more.
        // A tablet's screen is nearly square and barely rounded: a phone's corners would cut a good part of it away.
        bool tablet = Math.Max(width, height) / Math.Min(width, height) < 1.7;
        double inner = Math.Min(width, height) * (tablet ? 0.025 : 0.09);
        view.Screen.Clip = new RectangleGeometry(new Rect(0, 0, width, height), inner, inner);
        view.Bezel.CornerRadius = new CornerRadius(inner + Bezel);
        double was = view.Window.Width, wasHigh = view.Window.Height;
        view.Window.Width = width + frame;
        view.Window.Height = height + frame + 2 * IslandRow;
        if (view.Window.IsVisible && !double.IsNaN(was))
        {
            view.Window.Left += was - view.Window.Width;   // the right edge stays where it was
            if (!double.IsNaN(wasHigh)) view.Window.Top += (wasHigh - view.Window.Height) / 2;   // and the middle
        }
    }

    /// <summary>The phone stopped, or is gone.</summary>
    public void Close(string phoneId, bool animate = true)
    {
        Targets.TryRemove(phoneId, out _);
        if (!views.Remove(phoneId, out var view)) return;
        Announce();
        view.Idle?.Stop();
        if (sounds.Remove(phoneId, out var player)) player.Dispose();
        if (loops.TryGetValue(phoneId, out var loop) && loop.Session == view.Session) { loop.Dispose(); loops.Remove(phoneId); }
        view.LostTimer?.Stop();
        if (animate && view.Window.IsVisible && view.Window.WindowState == WindowState.Normal && !view.Leaving)
        {
            view.Leaving = true;
            Glide(view.Window, 90, 0, false, 220, view.Window.Close);
        }
        else view.Window.Close();
    }

    public void CloseAll()
    {
        if (!dispatcher.CheckAccess()) { dispatcher.Invoke(CloseAll); return; }
        foreach (string id in views.Keys.ToArray()) Close(id, animate: false);
        foreach (var loop in loops.Values) loop.Dispose();
        loops.Clear();
    }
}
