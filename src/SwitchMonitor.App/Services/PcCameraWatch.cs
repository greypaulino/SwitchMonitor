using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SwitchMonitor.Core.Diagnostics;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.MediaProperties;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Presence with this computer's own camera: every few seconds it is opened for a moment and the picture is searched for a
/// person close enough to be sitting here, facing any way. The pictures are looked at here and thrown away.
/// </summary>
public sealed class PcCameraWatch(ICoreLog log, Action<bool, int> report, Action<string> status) : IDisposable
{
    private const int Side = 416;                // what the model takes (YOLOX-Nano, Apache 2.0)
    private const float Sure = 0.4f, Near = 0.12f;
    private const int Misses = 2;
    private CancellationTokenSource? running;
    private InferenceSession? model;
    /// <summary>Set while something else holds the camera: its last picture is taken instead.</summary>
    public Func<(byte[] Pixels, int Width, int Height)?>? Borrowed { get; set; }

    public void Start()
    {
        if (running is not null) return;
        running = new CancellationTokenSource();
        _ = Watch(running.Token);
    }

    public void Stop()
    {
        running?.Cancel();
        running = null;
    }

    public void Dispose() => Stop();

    // Runs on the UI thread between awaits: the callbacks need no dispatching.
    private async Task Watch(CancellationToken stop)
    {
        int missed = 0, dry = 0;   // dry: looks in a row the borrower had no picture
        long seenAt = Environment.TickCount64;
        while (!stop.IsCancellationRequested)
        {
            try
            {
                var picture = Borrowed?.Invoke();
                if (picture is not null || Borrowed is null) dry = 0;
                // Whoever holds the camera may not manage to open it: after a few looks with nothing, look on our own.
                if (picture is null && (Borrowed is null || ++dry >= 3)) picture = await Grab(stop);
                if (stop.IsCancellationRequested) return;
                // Just lent to another, its first picture has not come yet: nothing to say.
                if (picture is null) { if (Borrowed is null || dry >= 3) status("The camera could not be used just now."); }
                else
                {
                    float fills = await Task.Run(() => Largest(picture.Value.Pixels, picture.Value.Width, picture.Value.Height), stop);
                    if (stop.IsCancellationRequested) return;
                    int percent = (int)Math.Min(100, fills * 100);
                    if (fills >= Near)
                    {
                        missed = 0;
                        seenAt = Environment.TickCount64;
                        report(true, 0);
                        status($"Someone is at the desk.|{percent}");
                    }
                    else if (++missed >= Misses)
                    {
                        report(false, (int)((Environment.TickCount64 - seenAt) / 1000));
                        status($"Nobody near the desk.|{percent}");
                    }
                }
            }
            catch (OperationCanceledException) { return; }
            catch (Exception error) when (error is not OutOfMemoryException)
            {
                // Windows may forbid the camera, another program may hold it, or the detector may not load.
                log.Write(LogLevel.Warning, "presence camera", error);
                status("The camera could not be used just now.");
            }
            try { await Task.Delay(missed == 0 ? 4000 : missed < Misses ? 500 : 2000, stop); }
            catch (OperationCanceledException) { return; }
        }
    }

    /// <summary>One picture from the first colour camera, after its exposure had a moment to settle.</summary>
    private static async Task<(byte[] Pixels, int Width, int Height)?> Grab(CancellationToken stop)
    {
        var found = await Cameras.Pick();
        if (found.Group is null) return null;
        using var capture = new MediaCapture();
        await capture.InitializeAsync(new MediaCaptureInitializationSettings
        {
            SourceGroup = found.Group,
            SharingMode = MediaCaptureSharingMode.ExclusiveControl,
            StreamingCaptureMode = StreamingCaptureMode.Video,
            MemoryPreference = MediaCaptureMemoryPreference.Cpu,
        });
        using var reader = await capture.CreateFrameReaderAsync(capture.FrameSources[found.Info.Id], MediaEncodingSubtypes.Bgra8);
        if (await reader.StartAsync() != MediaFrameReaderStartStatus.Success) return null;
        try
        {
            await Task.Delay(900, stop);
            for (int attempt = 0; attempt < 10; attempt++)
            {
                using var frame = reader.TryAcquireLatestFrame();
                if (frame?.VideoMediaFrame?.SoftwareBitmap is { } bitmap)
                {
                    using var bgra = SoftwareBitmap.Convert(bitmap, BitmapPixelFormat.Bgra8);
                    var pixels = new byte[bgra.PixelWidth * bgra.PixelHeight * 4];
                    bgra.CopyToBuffer(pixels.AsBuffer());
                    return (pixels, bgra.PixelWidth, bgra.PixelHeight);
                }
                await Task.Delay(100, stop);
            }
            return null;
        }
        finally { await reader.StopAsync(); }
    }

    private float Largest(byte[] bgra, int width, int height) => Person(model ??= Load(), bgra, width, height).Fills;

    /// <summary>The largest person in the picture: how much of it they fill (0..1) and where their sides are.</summary>
    internal static (float Fills, float Left, float Right) Person(InferenceSession model, byte[] bgra, int width, int height)
    {
        float scale = Math.Min((float)Side / width, (float)Side / height);
        int w = (int)(width * scale), h = (int)(height * scale);
        var input = new DenseTensor<float>([1, 3, Side, Side]);
        input.Buffer.Span.Fill(114f);
        var into = input.Buffer.Span;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
            {
                int from = ((int)(y / scale) * width + (int)(x / scale)) * 4;
                for (int c = 0; c < 3; c++) into[c * Side * Side + y * Side + x] = bgra[from + c];   // blue, green, red
            }
        using var results = model.Run([NamedOnnxValue.CreateFromTensor(model.InputMetadata.Keys.First(), input)]);
        var output = results[0].AsTensor<float>().ToArray();   // rows of 85: box, objectness, 80 classes (the first: person)
        float largest = 0, left = 0, right = 0;
        int row = 0;
        foreach (int stride in new[] { 8, 16, 32 })
            for (int cell = 0; cell < (Side / stride) * (Side / stride); cell++, row += 85)
            {
                if (output[row + 4] * output[row + 5] < Sure) continue;
                float cx = (output[row] + cell % (Side / stride)) * stride, cy = (output[row + 1] + cell / (Side / stride)) * stride;
                float bw = MathF.Exp(output[row + 2]) * stride, bh = MathF.Exp(output[row + 3]) * stride;
                float across = Math.Min(w, cx + bw / 2) - Math.Max(0, cx - bw / 2);
                float down = Math.Min(h, cy + bh / 2) - Math.Max(0, cy - bh / 2);
                if (across > 0 && down > 0 && across * down / (w * h) > largest)
                {
                    largest = across * down / (w * h);
                    left = Math.Max(0, cx - bw / 2) / scale;
                    right = Math.Min(w, cx + bw / 2) / scale;
                }
            }
        return (largest, left, right);
    }

    internal static InferenceSession Load()
    {
        using var stream = typeof(PcCameraWatch).Assembly.GetManifestResourceStream("yolox_nano.onnx")!;
        using var bytes = new MemoryStream();
        stream.CopyTo(bytes);
        var options = new SessionOptions { IntraOpNumThreads = Math.Min(2, Environment.ProcessorCount) };
        options.AddSessionConfigEntry("session.intra_op.allow_spinning", "0");
        return new InferenceSession(bytes.ToArray(), options);
    }
}
