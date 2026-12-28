using System.Runtime.InteropServices.WindowsRuntime;
using SwitchMonitor.Core.Diagnostics;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.MediaProperties;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Air brightness with this computer's camera: it stays open while switched on, and a gesture sets the brightness. The pictures
/// are looked at here and thrown away. Presence, when on, takes its pictures from here, since the camera is taken.
/// </summary>
public sealed class PcAirWatch(ICoreLog log, Action<AirGesture.Kinds, int?, bool> show, Action<string> status) : IDisposable
{
    private CancellationTokenSource? running;
    private volatile Tuple<byte[], int, int>? latest;

    public bool On => running is not null;
    /// <summary>A gesture is under way and waits for the fist.</summary>
    public bool Adjusting { get; private set; }

    /// <summary>The brightness there is now, which the fist's place stands for.</summary>
    public Func<AirGesture.Kinds, int> Level { get; set; } = _ => 50;
    public Func<bool> BrightnessOn { get; set; } = () => true;
    public Func<bool> SoundOn { get; set; } = () => false;
    /// <summary>The chain (linked brightness): whether it is on, and switching it.</summary>
    public Func<bool> Chained { get; set; } = () => false;
    public Action<bool> Chain { get; set; } = _ => { };
    /// <summary>What two fists switched during this gesture, if they did.</summary>
    public bool? Switched { get; private set; }
    /// <summary>What there was before this gesture.</summary>
    public int From { get; private set; }

    /// <summary>The last picture seen, for whoever else needs the camera.</summary>
    public (byte[] Pixels, int Width, int Height)? Latest => latest is { } l ? (l.Item1, l.Item2, l.Item3) : null;

    public void Start()
    {
        if (running is not null) return;
        running = new CancellationTokenSource();
        var stop = running.Token;
        _ = Watch(stop);
    }

    public void Stop()
    {
        running?.Cancel();
        running = null;
        latest = null;
    }

    public void Dispose() => Stop();

    // On the UI thread between awaits: the callbacks need no dispatching.
    private async Task Watch(CancellationToken stop)
    {
        HandFinder? hands = null;
        try
        {
            while (!stop.IsCancellationRequested)
            {
                try
                {
                    hands ??= await Task.Run(() => new HandFinder(), stop);
                    await Look(hands, stop);
                }
                catch (OperationCanceledException) { return; }
                catch (Exception error) when (error is not OutOfMemoryException)
                {
                    // Windows may forbid the camera, another program may hold it, or a model may not load.
                    log.Write(LogLevel.Warning, "air brightness", error);
                }
                latest = null;
                status("The camera could not be used just now.");
                await Task.Delay(5000, stop);
            }
        }
        catch (OperationCanceledException) { }
        finally { hands?.Dispose(); }
    }

    private async Task Look(HandFinder finder, CancellationToken stop)
    {
        var found = await Cameras.Pick();
        if (found.Group is null) return;
        using var capture = new MediaCapture();
        await capture.InitializeAsync(new MediaCaptureInitializationSettings
        {
            SourceGroup = found.Group,
            SharingMode = MediaCaptureSharingMode.ExclusiveControl,
            StreamingCaptureMode = StreamingCaptureMode.Video,
            MemoryPreference = MediaCaptureMemoryPreference.Cpu,
        });
        await Cameras.Lighten(capture.FrameSources[found.Info.Id]);
        using var reader = await capture.CreateFrameReaderAsync(capture.FrameSources[found.Info.Id], MediaEncodingSubtypes.Bgra8);
        if (await reader.StartAsync() != MediaFrameReaderStartStatus.Success) return;
        status("Watching for your hand.");
        var gesture = new AirGesture();
        using var people = await Task.Run(PcCameraWatch.Load);
        var faces = await Windows.Media.FaceAnalysis.FaceDetector.CreateAsync();
        AirGesture.Body? body = null;
        long bodyAt = 0, triedAt = 0;
        long fastAt = -10000, pictureAt = Environment.TickCount64;
        try
        {
            while (!stop.IsCancellationRequested)
            {
                long now = Environment.TickCount64;
                // Three looks a second are enough to see the gesture begin; only then does it go as fast as it can.
                bool waiting = now - fastAt >= 2000;
                await Task.Delay(waiting ? 330 : 10, stop);
                using var frame = reader.TryAcquireLatestFrame();
                if (frame?.VideoMediaFrame?.SoftwareBitmap is not { } bitmap)
                {
                    if (Environment.TickCount64 - pictureAt > 5000) return;   // unplugged, or taken away
                    continue;
                }
                pictureAt = Environment.TickCount64;
                using var bgra = SoftwareBitmap.Convert(bitmap, BitmapPixelFormat.Bgra8);
                int width = bgra.PixelWidth, height = bgra.PixelHeight;
                var pixels = new byte[width * height * 4];
                bgra.CopyToBuffer(pixels.AsBuffer());
                latest = Tuple.Create(pixels, width, height);
                bool adjusting = gesture.Phase == AirGesture.Phases.Adjusting;
                finder.Mine = body is { } one ? one.Owns : null;
                var seen = await Task.Run(() => finder.Find(pixels, width, height, waiting), stop);
                // The body is measured while the gesture is being begun, and kept for as long as it lasts.
                // The face is looked for also before the hands come up, and remembered: in a pose they often hide it.
                if (!adjusting && Environment.TickCount64 - triedAt > (seen.Count == 2 && body is null ? 300 : 2000))
                {
                    triedAt = Environment.TickCount64;
                    var measured = await Measure(faces, people, bgra, pixels, body, Environment.TickCount64 - bodyAt < 4000);
                    if (measured is not null) { body = measured; if (!measured.Held) bodyAt = Environment.TickCount64; }
                    if (Environment.TickCount64 - bodyAt > 15000) body = null;
                }
                gesture.BrightnessOn = BrightnessOn();
                gesture.SoundOn = SoundOn();
                now = Environment.TickCount64;
                var before = gesture.Phase;
                gesture.Chained = Chained;
                gesture.See(seen, now, Level, body);
                From = gesture.From;
                if (before != AirGesture.Phases.Adjusting) Switched = null;
                if (gesture.ChainAsked is { } link) { Switched = link; Chain(link); }
                // The start of a gesture, or the number being moved: a hand merely in view (typing, the mouse) does not count.
                if (gesture.Phase == AirGesture.Phases.Adjusting || gesture.Pose(seen, body) is not null) fastAt = now;
                if (stop.IsCancellationRequested) return;
                Adjusting = gesture.Phase == AirGesture.Phases.Adjusting;
                if (gesture.Phase == AirGesture.Phases.Adjusting) show(gesture.Kind, gesture.Value, false);
                else if (gesture.Phase == AirGesture.Phases.Kept && before != AirGesture.Phases.Kept) show(gesture.Kind, gesture.Value, true);
                else if (before == AirGesture.Phases.Adjusting) show(gesture.Kind, null, false);   // given up
            }
        }
        finally
        {
            // The camera went away halfway: nothing will set the number now.
            if (Adjusting) { Adjusting = false; show(gesture.Kind, null, false); }
            await reader.StopAsync();
        }
    }

    /// <summary>Where the person is: the face says where the chest starts, the whole figure how wide they are. No face, no gesture.</summary>
    internal static async Task<AirGesture.Body?> Measure(Windows.Media.FaceAnalysis.FaceDetector faces, Microsoft.ML.OnnxRuntime.InferenceSession people,
        SoftwareBitmap picture, byte[] pixels, AirGesture.Body? before = null, bool fresh = false)
    {
        int width = picture.PixelWidth, height = picture.PixelHeight;
        using var grey = SoftwareBitmap.Convert(picture, BitmapPixelFormat.Gray8);
        var found = await faces.DetectFacesAsync(grey);
        if (found.Count == 0) return null;
        var faceList = found.Select(f => f.FaceBox).Select(b => new AirGesture.Face(b.X + b.Width / 2f, b.Y + b.Height / 2f, b.Width, b.Height)).ToList();
        if (AirGesture.Subject(faceList, before, fresh) is not { } chosen) return before! with { Others = faceList, Held = true };
        var face = found[chosen].FaceBox;
        var others = faceList.Where((_, i) => i != chosen).ToList();
        float middle = face.X + face.Width / 2f;
        var person = await Task.Run(() => PcCameraWatch.Person(people, pixels, width, height));
        var (left, right) = person.Fills > 0 && person.Left < middle && middle < person.Right ? (person.Left, person.Right) : (middle - 1.5f * face.Width, middle + 1.5f * face.Width);
        return new AirGesture.Body(left, right, width, middle, face.Y + face.Height, face.Width, face.Height, height) { Others = others };
    }
}
