using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;

namespace SwitchMonitor.App.Services;

/// <summary>One hand in a picture, in its pixels: the palm's centre and size, and whether it is open or a fist.</summary>
public sealed record Hand(float X, float Y, float Size, bool Open, bool Fist, float IndexX = 0, float IndexY = 0, float ThumbX = 0, float ThumbY = 0);

/// <summary>
/// Hands in a picture, with the two MediaPipe models as ONNX (Apache 2.0, github.com/opencv/opencv_zoo): the first finds palms,
/// the second the 21 points of each one, in a square turned so that the fingers point up.
/// </summary>
public sealed class HandFinder : IDisposable
{
    private const int Palm = 192, Crop = 224, Anchors = 2016;
    private readonly InferenceSession palm = Load("palm_detection.onnx"), points = Load("hand_points.onnx");
    // Where each hand was, so it is followed without searching the whole picture again, which costs more than reading it.
    private List<Found> followed = [];
    private long searched;
    /// <summary>Which places (x, y, size) are the hands of the person being read; null: any.</summary>
    public Func<float, float, float, bool>? Mine { get; set; }
    private static readonly (float X, float Y)[] centres = MakeAnchors();

    private static InferenceSession Load(string name)
    {
        using var stream = typeof(HandFinder).Assembly.GetManifestResourceStream(name)!;
        using var bytes = new MemoryStream();
        stream.CopyTo(bytes);
        // Threads that wait without spinning: the same speed here for much less of the processor.
        var options = new SessionOptions { IntraOpNumThreads = Math.Min(2, Environment.ProcessorCount) };
        options.AddSessionConfigEntry("session.intra_op.allow_spinning", "0");
        return new InferenceSession(bytes.ToArray(), options);
    }

    private static (float, float)[] MakeAnchors()
    {
        var all = new List<(float, float)>(Anchors);
        foreach (var (side, each) in new[] { (24, 2), (12, 6) })
            for (int y = 0; y < side; y++)
                for (int x = 0; x < side; x++)
                    for (int n = 0; n < each; n++) all.Add(((x + 0.5f) / side, (y + 0.5f) / side));
        return [.. all];
    }

    /// <summary>
    /// Up to two hands in a BGRA picture, one picture after another of the same camera. While <paramref name="waiting"/> for the
    /// gesture to begin, only two palms close together are read: anything else costs just the search.
    /// </summary>
    public IReadOnlyList<Hand> Find(byte[] bgra, int width, int height, bool waiting = false)
    {
        if (waiting)
        {
            var two = Palms(bgra, width, height);
            float apart = two.Count < 2 ? 0 : MathF.Sqrt((two[0].Cx - two[1].Cx) * (two[0].Cx - two[1].Cx) + (two[0].Cy - two[1].Cy) * (two[0].Cy - two[1].Cy));
            followed = two.Count == 2 && apart < 3.2f * Math.Max(two[0].W, two[1].W) ? two : [];
            searched = Environment.TickCount64;
            if (followed.Count == 0) return [];
        }
        long now = Environment.TickCount64;
        var places = followed.Where(f => Mine?.Invoke(f.Cx, f.Cy, f.W) ?? true).ToList();
        // A new hand is looked for at once when there is none, and now and then while there is one.
        if (places.Count == 0 || (places.Count < 2 && now - searched > 250))
        {
            searched = now;
            places = [.. places, .. Palms(bgra, width, height).Where(p => !places.Any(f => Same(f, p))).Take(2 - places.Count)];
        }
        var hands = new List<Hand>();
        var next = new List<Found>();
        foreach (var place in places)
            if (Points(bgra, width, height, place) is var (hand, again) && !next.Any(n => Same(n, again)))
            {
                hands.Add(hand);
                next.Add(again);
            }
        followed = next;
        return hands;
    }

    private static bool Same(Found a, Found b) => Math.Abs(a.Cx - b.Cx) < (a.W + b.W) / 2 && Math.Abs(a.Cy - b.Cy) < (a.H + b.H) / 2;

    /// <summary>A palm in picture pixels: its box, and where the wrist and the middle finger start.</summary>
    private readonly record struct Found(float Cx, float Cy, float W, float H, float WristX, float WristY, float MiddleX, float MiddleY, float Score);

    private List<Found> Palms(byte[] bgra, int width, int height)
    {
        float side = Math.Max(width, height), left = (side - width) / 2, top = (side - height) / 2;
        var input = new DenseTensor<float>([1, Palm, Palm, 3]);
        var into = input.Buffer.Span;
        for (int y = 0; y < Palm; y++)
            for (int x = 0; x < Palm; x++)
            {
                int px = (int)(x * side / Palm - left), py = (int)(y * side / Palm - top);
                if (px < 0 || py < 0 || px >= width || py >= height) continue;
                int from = (py * width + px) * 4, to = (y * Palm + x) * 3;
                into[to] = bgra[from + 2] / 255f; into[to + 1] = bgra[from + 1] / 255f; into[to + 2] = bgra[from] / 255f;
            }
        using var results = palm.Run([NamedOnnxValue.CreateFromTensor(palm.InputMetadata.Keys.First(), input)]);
        var boxes = results[0].AsTensor<float>().ToArray();
        var scores = results[1].AsTensor<float>().ToArray();
        var all = new List<Found>();
        for (int i = 0; i < Anchors; i++)
        {
            float score = 1f / (1f + MathF.Exp(-scores[i]));
            if (score < 0.4f) continue;
            int at = i * 18;
            var (ax, ay) = centres[i];
            float X(int n) => (boxes[at + n] / Palm + ax) * side - left;
            float Y(int n) => (boxes[at + n] / Palm + ay) * side - top;
            // Seven points follow the box: the wrist is the first, the base of the middle finger the third.
            all.Add(new Found(X(0), Y(1), boxes[at + 2] / Palm * side, boxes[at + 3] / Palm * side, X(4), Y(5), X(8), Y(9), score));
        }
        var kept = new List<Found>();
        // Other people's hands are left out before the two are picked, or they would take the places of the person's own.
        foreach (var next in all.Where(f => Mine?.Invoke(f.Cx, f.Cy, f.W) ?? true).OrderByDescending(f => f.Score))
        {
            if (kept.Any(k => Math.Abs(k.Cx - next.Cx) < (k.W + next.W) / 3 && Math.Abs(k.Cy - next.Cy) < (k.H + next.H) / 3))
                continue;
            kept.Add(next);
            if (kept.Count == 2) break;
        }
        return kept;
    }

    private (Hand, Found)? Points(byte[] bgra, int width, int height, Found found)
    {
        float turn = MathF.PI / 2 - MathF.Atan2(-(found.MiddleY - found.WristY), found.MiddleX - found.WristX);
        float cos = MathF.Cos(turn), sin = MathF.Sin(turn);
        float side = Math.Max(found.W, found.H) * 2.6f;
        // The palm's box, moved toward the fingers to take in the whole hand.
        float cx = found.Cx + 0.5f * found.H * sin, cy = found.Cy - 0.5f * found.H * cos;
        var input = new DenseTensor<float>([1, Crop, Crop, 3]);
        var into = input.Buffer.Span;
        for (int y = 0; y < Crop; y++)
            for (int x = 0; x < Crop; x++)
            {
                float dx = ((x + 0.5f) / Crop - 0.5f) * side, dy = ((y + 0.5f) / Crop - 0.5f) * side;
                int px = (int)(cx + dx * cos - dy * sin), py = (int)(cy + dx * sin + dy * cos);
                if (px < 0 || py < 0 || px >= width || py >= height) continue;
                int from = (py * width + px) * 4, to = (y * Crop + x) * 3;
                into[to] = bgra[from + 2] / 255f; into[to + 1] = bgra[from + 1] / 255f; into[to + 2] = bgra[from] / 255f;
            }
        using var results = points.Run([NamedOnnxValue.CreateFromTensor(points.InputMetadata.Keys.First(), input)]);
        var marks = results[0].AsTensor<float>().ToArray();
        if (results[1].AsTensor<float>().ToArray()[0] < 0.5f) return null;
        var p = new (float X, float Y)[21];
        for (int i = 0; i < 21; i++)
        {
            float dx = (marks[i * 3] / Crop - 0.5f) * side, dy = (marks[i * 3 + 1] / Crop - 0.5f) * side;
            p[i] = (cx + dx * cos - dy * sin, cy + dx * sin + dy * cos);
        }
        float Far(int a, int b) => MathF.Sqrt((p[a].X - p[b].X) * (p[a].X - p[b].X) + (p[a].Y - p[b].Y) * (p[a].Y - p[b].Y));
        // A finger is out when its tip is clearly farther from the wrist than its middle joint. Measured with the depth the
        // model gives too: in a hand seen from the side the fingers come toward the camera and look short in the picture.
        float Deep(int a, int b) { float z = (marks[a * 3 + 2] - marks[b * 3 + 2]) / Crop * side, d = Far(a, b); return MathF.Sqrt(d * d + z * z); }
        int outward = new[] { (8, 6), (12, 10), (16, 14), (20, 18) }.Count(f => Deep(0, f.Item1) > Deep(0, f.Item2) * 1.15f);
        int[] palmPoints = [0, 5, 9, 13, 17];
        var hand = new Hand(palmPoints.Average(i => p[i].X), palmPoints.Average(i => p[i].Y), Math.Max(1f, Far(0, 9)), outward >= 3, outward <= 1, p[8].X, p[8].Y, p[4].X, p[4].Y);
        // Where to read it in the next picture: around the palm and the lower joints, as wide as the palm search would say.
        int[] steady = [0, 1, 2, 3, 5, 6, 9, 10, 13, 14, 17, 18];
        float minU = float.MaxValue, maxU = float.MinValue, minV = float.MaxValue, maxV = float.MinValue;
        float toward = MathF.PI / 2 - MathF.Atan2(-(p[9].Y - p[0].Y), p[9].X - p[0].X), c = MathF.Cos(toward), sn = MathF.Sin(toward);
        foreach (int i in steady)
        {
            float u = p[i].X * c + p[i].Y * sn, v = -p[i].X * sn + p[i].Y * c;
            (minU, maxU, minV, maxV) = (Math.Min(minU, u), Math.Max(maxU, u), Math.Min(minV, v), Math.Max(maxV, v));
        }
        float midU = (minU + maxU) / 2, midV = (minV + maxV) / 2, tall = maxV - minV, span = Math.Max(maxU - minU, tall);
        float x0 = midU * c - midV * sn, y0 = midU * sn + midV * c;
        // Said as a palm box, so that the same enlargement and shift as after a search give the square to read.
        float box = span * 2f / 2.6f, lift = 0.1f * tall - 0.5f * box;
        var again = new Found(x0 + lift * sn, y0 - lift * c, box, box, p[0].X, p[0].Y, p[9].X, p[9].Y, 1f);
        return (hand, again);
    }

    public void Dispose()
    {
        palm.Dispose();
        points.Dispose();
    }
}
