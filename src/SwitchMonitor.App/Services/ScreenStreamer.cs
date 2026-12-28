using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using Rectangle = System.Drawing.Rectangle;
using Size = System.Drawing.Size;
using System.IO;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using Screen = System.Windows.Forms.Screen;

namespace SwitchMonitor.App.Services;

/// <summary>
/// One monitor of this computer, sent picture by picture to a device that shows it (its "External monitor" screen). A virtual monitor,
/// if a display driver adds one, is one more monitor here, so the device becomes an extra screen with nothing else to do.
/// Only what changed is sent, and never more than three pictures ahead of what the device has drawn.
/// </summary>
public sealed class ScreenStreamer : IDisposable
{
    private readonly CancellationTokenSource stop = new();
    private readonly SemaphoreSlim acked = new(0);
    private long sent, drawn;

    /// <summary>The monitors, left to right.</summary>
    public static JsonArray Screens(Func<string, string?> name) => new(Screen.AllScreens.OrderBy(s => s.Bounds.X).ThenBy(s => s.Bounds.Y).Select((s, i) => (JsonNode)new JsonObject
    {
        ["id"] = s.DeviceName, ["name"] = name(s.DeviceName) ?? $"Monitor {i + 1}", ["number"] = i + 1, ["w"] = s.Bounds.Width, ["h"] = s.Bounds.Height, ["main"] = s.Primary
    }).ToArray());

    /// <param name="patches">The device can draw only what changed over the picture it has (older apps cannot).</param>
    public ScreenStreamer(string screen, int maxSide, bool patches, Func<JsonObject, Task<bool>> send) =>
        _ = Task.Run(() => RunAsync(screen, Math.Clamp(maxSide, 640, 2560), patches, send, stop.Token));

    public void Ack(long picture)
    {
        Interlocked.Exchange(ref drawn, picture);
        acked.Release();
    }

    public void Dispose() => stop.Cancel();

    private async Task RunAsync(string id, int maxSide, bool patches, Func<JsonObject, Task<bool>> send, CancellationToken cancel)
    {
        var codec = ImageCodecInfo.GetImageEncoders().First(c => c.FormatID == ImageFormat.Jpeg.Guid);
        long quality = 70, said = Environment.TickCount64;
        int still = 0;
        Picture? now = null, before = null;
        Bitmap? full = null;
        try
        {
            while (!cancel.IsCancellationRequested)
            {
                long started = Environment.TickCount64;
                while (sent - Interlocked.Read(ref drawn) >= 3)
                    if (!await acked.WaitAsync(10_000, cancel)) return;   // the device stopped answering
                var screen = Screen.AllScreens.FirstOrDefault(s => s.DeviceName == id);
                if (screen is null) return;
                var area = screen.Bounds;
                double scale = Math.Min(1.0, maxSide / (double)Math.Max(area.Width, area.Height));
                int w = (int)(area.Width * scale), h = (int)(area.Height * scale);
                if (now is null || now.Width != w || now.Height != h) { now = new Picture(w, h); before = null; }
                Picture spare = before is not null && before.Width == w && before.Height == h ? before : new Picture(w, h);
                if (scale < 1)
                {
                    if (full is null || full.Size != area.Size) { full?.Dispose(); full = new Bitmap(area.Width, area.Height, PixelFormat.Format24bppRgb); }
                    using var whole = new Picture(area.Width, area.Height, full);
                    if (!Grab.Take(id, area, whole.Pixels)) { await Task.Delay(500, cancel); continue; }
                    using var g = Graphics.FromImage(now.Image);
                    g.InterpolationMode = InterpolationMode.Bilinear;
                    g.DrawImage(full, 0, 0, w, h);
                }
                else if (!Grab.Take(id, area, now.Pixels)) { await Task.Delay(500, cancel); continue; }   // locked, or a system prompt

                // Only what changed since the last picture sent is compressed and sent: a still screen costs next to nothing.
                List<Rectangle> changed = before is null ? [new(0, 0, w, h)] : now.Differences(before);
                if (changed.Count > 0 && !patches) changed = [new(0, 0, w, h)];
                if (changed.Count == 0)
                {
                    // Now and then a word even so: a device that is gone ends the capture.
                    if (Environment.TickCount64 - said > 2000)
                    {
                        said = Environment.TickCount64;
                        if (!await send(new JsonObject { ["type"] = "monitor", ["op"] = "still" })) return;
                    }
                    await Task.Delay(++still > 10 ? 80 : 15, cancel);
                    continue;
                }
                still = 0;
                var parts = new List<(Rectangle Box, byte[] Jpeg)>(changed.Count);
                int bytes = 0;
                using (var options = new EncoderParameters(1))
                {
                    options.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
                    foreach (var box in changed)
                    {
                        using var stream = new MemoryStream();
                        using (var cut = now.Cut(box)) cut.Save(stream, codec, options);
                        parts.Add((box, stream.ToArray()));
                        bytes += (int)stream.Length;
                    }
                }
                // A whole message is limited to 1 MB.
                if (bytes > 520_000 && quality > 30) { quality -= 10; continue; }
                var frame = new JsonObject { ["type"] = "monitor", ["op"] = "frame", ["n"] = ++sent };
                if (patches)
                {
                    frame["w"] = w;
                    frame["h"] = h;
                    frame["parts"] = new JsonArray(parts.Select(p => (JsonNode)new JsonObject { ["x"] = p.Box.X, ["y"] = p.Box.Y, ["data"] = Convert.ToBase64String(p.Jpeg) }).ToArray());
                }
                else frame["data"] = Convert.ToBase64String(parts[0].Jpeg);
                if (!await send(frame)) return;
                said = Environment.TickCount64;
                before = now;
                now = spare;
                await Task.Delay((int)Math.Max(1, 30 - (Environment.TickCount64 - started)), cancel);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception e) when (e is ExternalException or ArgumentException or InvalidOperationException or IOException) { await send(new JsonObject { ["type"] = "monitor", ["op"] = "stopped" }); }
        finally { full?.Dispose(); }
    }

    /// <summary>24 bits a pixel in memory that does not move, so GDI+ and the comparison read the same bytes.</summary>
    private sealed unsafe class Picture : IDisposable
    {
        private readonly Bitmap? locked;
        private readonly BitmapData? data;
        public int Width { get; }
        public int Height { get; }
        private int Stride { get; }
        private readonly byte* start;
        private readonly byte[]? own;
        public Bitmap Image { get; }

        public Picture(int width, int height)
        {
            (Width, Height, Stride) = (width, height, (width * 3 + 3) & ~3);
            own = GC.AllocateArray<byte>(Stride * height, pinned: true);
            start = (byte*)Marshal.UnsafeAddrOfPinnedArrayElement(own, 0);
            Image = new Bitmap(width, height, Stride, PixelFormat.Format24bppRgb, (nint)start);
        }

        /// <summary>The pixels of a bitmap that exists, while this lasts.</summary>
        public Picture(int width, int height, Bitmap bitmap)
        {
            (Width, Height, Image, locked) = (width, height, bitmap, bitmap);
            data = bitmap.LockBits(new Rectangle(0, 0, width, height), ImageLockMode.ReadWrite, PixelFormat.Format24bppRgb);
            Stride = data.Stride;
            start = (byte*)data.Scan0;
        }

        public Span<byte> Pixels => new(start, Stride * Height);

        public void Dispose() { if (data is not null) locked!.UnlockBits(data); }

        /// <summary>A part of the picture, without copying it. x is a multiple of 16, so the part starts on a whole 4 bytes.</summary>
        public Bitmap Cut(Rectangle box) => new(box.Width, box.Height, Stride, PixelFormat.Format24bppRgb, (nint)(start + box.Y * Stride + box.X * 3));

        private ReadOnlySpan<byte> Row(int y) => new(start + y * Stride, Width * 3);

        /// <summary>Boxes around what differs: rows that changed close together make one box, so the pointer and the clock do not make a huge one.</summary>
        public List<Rectangle> Differences(Picture other)
        {
            var boxes = new List<Rectangle>();
            int top = -1, bottom = -1, left = Width * 3, right = 0;
            void Close()
            {
                // Edges on multiples of 16, the squares a JPEG is made of.
                int x = left / 3 & ~15, y = top & ~15;
                boxes.Add(Rectangle.FromLTRB(x, y, Math.Min(Width, (right / 3 + 16) & ~15), Math.Min(Height, (bottom + 16) & ~15)));
                (top, left, right) = (-1, Width * 3, 0);
            }
            for (int y = 0; y < Height; y++)
            {
                var a = Row(y);
                var b = other.Row(y);
                int first = a.CommonPrefixLength(b);
                if (first == a.Length) continue;
                if (top >= 0 && y - bottom > 64) Close();
                int last = a.Length - 1;
                while (last >= 64 && a.Slice(last - 63, 64).SequenceEqual(b.Slice(last - 63, 64))) last -= 64;
                while (a[last] == b[last]) last--;
                if (top < 0) top = y;
                bottom = y;
                left = Math.Min(left, first);
                right = Math.Max(right, last);
            }
            if (top >= 0) Close();
            return boxes;
        }
    }

    /// <summary>
    /// The picture of a screen. Read from the graphics card when it can be, else from Windows (slow); two devices showing the same
    /// monitor share one reading.
    /// </summary>
    private sealed class Grab
    {
        private static readonly Dictionary<string, Grab> all = [];
        private nint dc, bits;
        private Size size;
        private long at, retry;
        private DesktopCopy? card;
        private byte[]? clean;   // the card's last picture, without the pointer
        private bool have;

        public static bool Take(string id, Rectangle area, Span<byte> into)
        {
            Grab grab;
            lock (all)
                if (!all.TryGetValue(id, out grab!)) all[id] = grab = new Grab();
            lock (grab) return grab.Read(id, area, into);
        }

        private unsafe bool Read(string id, Rectangle area, Span<byte> into)
        {
            int stride = (area.Width * 3 + 3) & ~3;
            if (size != area.Size)
            {
                nint screenDc = GetDC(0);
                if (dc == 0) dc = CreateCompatibleDC(screenDc);
                var info = new BitmapInfo { Size = 40, Width = area.Width, Height = -area.Height, Planes = 1, Bits = 24 };
                nint section = CreateDIBSection(screenDc, ref info, 0, out bits, 0, 0);
                _ = ReleaseDC(0, screenDc);
                if (section == 0) return false;
                nint previous = SelectObject(dc, section);
                if (size != Size.Empty) DeleteObject(previous);
                (size, at, retry) = (area.Size, 0, 0);
                card?.Dispose();
                card = null;
                clean = GC.AllocateArray<byte>(stride * area.Height, pinned: true);
            }
            if (Environment.TickCount64 - at >= 8)
            {
                if (card is null && Environment.TickCount64 >= retry)
                {
                    card = DesktopCopy.Open(id, area.Width, area.Height);
                    (have, retry) = (false, Environment.TickCount64 + 5000);
                }
                var picture = new Span<byte>((void*)bits, stride * area.Height);
                if (card is not null)
                {
                    bool changed;
                    if (!card.Update((byte*)Marshal.UnsafeAddrOfPinnedArrayElement(clean!, 0), stride, 10, out changed)) { card.Dispose(); card = null; }
                    else have |= changed;
                }
                if (card is not null && have) clean!.CopyTo(picture);
                else
                {
                    nint screenDc = GetDC(0);
                    bool ok = BitBlt(dc, 0, 0, area.Width, area.Height, screenDc, area.X, area.Y, 0x00CC0020);
                    _ = ReleaseDC(0, screenDc);
                    if (!ok) return false;
                }
                DrawPointer(dc, area);
                GdiFlush();
                at = Environment.TickCount64;
            }
            new ReadOnlySpan<byte>((void*)bits, stride * area.Height).CopyTo(into);
            return true;
        }
    }

    private static void DrawPointer(nint dc, Rectangle area)
    {
        var info = new CursorInfo { Size = Marshal.SizeOf<CursorInfo>() };
        if (!GetCursorInfo(ref info) || (info.Flags & 1) == 0 || !area.Contains(info.X, info.Y)) return;
        int x = info.X - area.X, y = info.Y - area.Y;
        if (GetIconInfo(info.Cursor, out var icon))
        {
            x -= icon.HotX;
            y -= icon.HotY;
            if (icon.Mask != IntPtr.Zero) DeleteObject(icon.Mask);
            if (icon.Color != IntPtr.Zero) DeleteObject(icon.Color);
        }
        DrawIconEx(dc, x, y, info.Cursor, 0, 0, 0, IntPtr.Zero, 3);
    }

    [StructLayout(LayoutKind.Sequential)] private struct CursorInfo { public int Size, Flags; public IntPtr Cursor; public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct IconInfo { public int IsIcon, HotX, HotY; public IntPtr Mask, Color; }
    [DllImport("user32.dll")] private static extern bool GetCursorInfo(ref CursorInfo info);
    [DllImport("user32.dll")] private static extern bool GetIconInfo(IntPtr icon, out IconInfo info);
    [DllImport("user32.dll")] private static extern bool DrawIconEx(IntPtr dc, int x, int y, IntPtr icon, int w, int h, int step, IntPtr brush, int flags);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(IntPtr handle);
    [StructLayout(LayoutKind.Sequential)] private struct BitmapInfo { public int Size, Width, Height; public short Planes, Bits; public int Compression, ImageSize, Xppm, Yppm, Used, Important, Color; }
    [DllImport("user32.dll")] private static extern nint GetDC(nint window);
    [DllImport("user32.dll")] private static extern int ReleaseDC(nint window, nint dc);
    [DllImport("gdi32.dll")] private static extern nint CreateCompatibleDC(nint dc);
    [DllImport("gdi32.dll")] private static extern nint CreateDIBSection(nint dc, ref BitmapInfo info, uint usage, out nint bits, nint section, uint offset);
    [DllImport("gdi32.dll")] private static extern nint SelectObject(nint dc, nint thing);
    [DllImport("gdi32.dll")] private static extern bool BitBlt(nint to, int x, int y, int w, int h, nint from, int fromX, int fromY, int operation);
    [DllImport("gdi32.dll")] private static extern bool GdiFlush();
}
