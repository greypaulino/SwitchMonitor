namespace SwitchMonitor.App.Services;

/// <summary>
/// The two gestures. Brightness: a fist against the other palm starts, then the open hand's place across the body is the number:
/// the middle of the body is 50, the edge on the person's left 0, the one on their right 100. Sound: both palms leaning together
/// like a pyramid start, then one hand is lowered out of the way and the other's place across the body is the number, as above.
/// Either way the number goes in fives, and closing the measured hand keeps it. While brightness is being set, two fists bumped
/// together link every screen (the chain), and two fists held apart unlink them.
/// </summary>
public sealed class AirGesture
{
    /// <summary>The person in the picture: their sides, how wide the picture is, and their face's box.</summary>
    public sealed record Body(float Left, float Right, float Frame, float FaceX, float FaceBottom, float FaceWidth, float FaceHeight, float Tall = 400)
    {
        /// <summary>The faces of whoever else is in the picture.</summary>
        public IReadOnlyList<Face> Others { get; init; } = [];
        /// <summary>The person's own face was not seen this time: this is where it was.</summary>
        public bool Held { get; init; }

        /// <summary>
        /// Whether a hand seen there is this person's: of a size that goes with the face, within their reach, and not nearer
        /// someone else (each distance counted in that face's widths, so whoever is farther from the camera reaches less).
        /// </summary>
        public bool Owns(float x, float y, float size)
        {
            if (size < 0.25f * FaceHeight || size > 1.8f * FaceHeight) return false;
            if (Math.Abs(x - FaceX) > Math.Max(3.5f * FaceWidth, (Right - Left) / 2 + FaceWidth)) return false;
            float mine = Between(x, y, FaceX, FaceBottom - FaceHeight / 2) / FaceWidth;
            return Others.All(o => Between(x, y, o.X, o.Y) / o.Width >= mine);
        }

        /// <summary>Two hands held before the chest: under the chin (or up to <paramref name="above"/> face heights over it), not down where a keyboard is.</summary>
        public bool AtChest(Hand a, Hand b, float above = 0)
        {
            float x = (a.X + b.X) / 2, y = (a.Y + b.Y) / 2;
            return y > FaceBottom - above * FaceHeight && y < FaceBottom + 2.3f * FaceHeight && Math.Abs(x - FaceX) < 2f * FaceWidth;
        }
    }
    /// <summary>A face in the picture: its centre and its box.</summary>
    public readonly record struct Face(float X, float Y, float Width, float Height);

    /// <summary>
    /// Which face is the one being read: the one already followed, unless another is clearly closer to the camera; the closest
    /// when there is none. Null: the one followed is hidden for a moment, so nobody else is taken instead.
    /// </summary>
    public static int? Subject(IReadOnlyList<Face> faces, Body? before, bool fresh)
    {
        if (faces.Count == 0) return null;
        int largest = Enumerable.Range(0, faces.Count).MaxBy(i => faces[i].Width);
        if (before is null) return largest;
        float Away(int i) => Between(faces[i].X, faces[i].Y, before.FaceX, before.FaceBottom - before.FaceHeight / 2);
        int near = Enumerable.Range(0, faces.Count).MinBy(Away);
        if (Away(near) > 1.2f * before.FaceWidth) return fresh ? null : largest;
        return faces[largest].Width > 1.4f * faces[near].Width ? largest : near;
    }

    public enum Phases { Waiting, Adjusting, Kept }
    public enum Kinds { Brightness, Sound }
    public Kinds Kind { get; private set; }
    public bool BrightnessOn { get; set; } = true;
    public bool SoundOn { get; set; } = true;
    /// <summary>Whether the chain is on, and the switch two fists have just asked for (null: none in this picture).</summary>
    public Func<bool> Chained { get; set; } = () => false;
    public bool? ChainAsked { get; private set; }
    private long bumpAt, fistsAt;
    private bool bumping, bumped;   // bumped: these two fists already switched it, so parting them switches nothing back
    /// <summary>Down the picture, for sound: a hand below this is out of the way.</summary>
    public float Bottom { get; private set; }
    private Kinds posed;
    private long aloneAt, posedAt;
    private Body? seenBody;
    public Phases Phase { get; private set; }
    public int Value { get; private set; }
    /// <summary>What there was when the gesture began, for the island to mark.</summary>
    public int From { get; private set; }
    private long since, started, smoothedAt, palmAt, steppedAt, seenAt;
    private Hand? palm, from;
    private bool armed;
    private long openAt;
    private float smooth, speed;
    /// <summary>Across the picture: where 50 is, and how far to 0 or to 100.</summary>
    public float Centre { get; private set; }
    public float Half { get; private set; }
    private readonly List<float> raws = [];
    private readonly List<(long At, int Value)> recent = [];

    private static float Apart(Hand a, Hand b) => MathF.Sqrt((a.X - b.X) * (a.X - b.X) + (a.Y - b.Y) * (a.Y - b.Y));

    private static float Between(float ax, float ay, float bx, float by) => MathF.Sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by));

    /// <summary>Fingers pointing up and meeting at the top, the palms apart below: a pyramid. The thumbs do not matter.</summary>
    public static bool Pyramid(Hand a, Hand b)
    {
        float size = Math.Max(a.Size, b.Size);
        return !a.Fist && !b.Fist && Between(a.IndexX, a.IndexY, b.IndexX, b.IndexY) < 1f * size
            && (a.Y - a.IndexY + b.Y - b.IndexY) / 2 > 0.5f * size && Apart(a, b) > 0.8f * size;
    }

    /// <summary>Which gesture two hands are beginning, if any.</summary>
    public Kinds? Pose(IReadOnlyList<Hand> hands, Body? body)
    {
        if (hands.Count != 2 || body is null) return null;
        if (Pyramid(hands[0], hands[1]) && body.AtChest(hands[0], hands[1], 0.5f)) return SoundOn ? Kinds.Sound : null;
        return BrightnessOn && body.AtChest(hands[0], hands[1]) && hands.Count(h => h.Fist) == 1 && Apart(hands[0], hands[1]) < 1.8f * Math.Max(hands[0].Size, hands[1].Size) ? Kinds.Brightness : null;
    }

    public void See(IReadOnlyList<Hand> hands, long now, Func<Kinds, int> current, Body? body)
    {
        ChainAsked = null;
        if (Phase != Phases.Adjusting)
        {
            if (Phase == Phases.Kept && now - started < 2500) return;
            // A hand against the other is missed in a picture now and then: only a longer gap gives the pose up.
            if (Pose(hands, body) is not { } kind) { if (now - posedAt > 600) since = 0; return; }
            posedAt = now;
            if (since == 0 || kind != posed) { since = now; posed = kind; }
            if (now - since < 400) return;
            Kind = kind;
            seenBody = body;
            bumpAt = 0; bumped = false;
            Phase = Phases.Adjusting; started = now; since = 0; armed = false; smooth = float.NaN; raws.Clear(); recent.Clear(); palmAt = now; seenAt = now; aloneAt = 0;
            From = Math.Clamp(current(kind), 0, 100);
            Value = (int)MathF.Round(From / 5f) * 5;
            // Taken once, as the gesture starts, so the scale holds still.
            float size = Math.Max(1f, Math.Max(hands[0].Size, hands[1].Size));
            Bottom = Math.Min(body!.FaceBottom + 2.6f * body.FaceHeight, body.Tall - size / 2);
            openAt = 0;
            if (kind == Kinds.Sound) palm = from = null;
            else { palm = hands.First(h => !h.Fist); from = hands.First(h => h.Fist); }
            Centre = (body!.Left + body.Right) / 2;
            // Both ends must be places where a whole hand still shows.
            Half = Math.Min((body.Right - body.Left) / 2, Math.Min(Centre, body.Frame - Centre) - (palm?.Size ?? size) / 2);
            Half = Math.Max(Half, 1.5f * size);
            return;
        }
        // Once a hand is being measured it waits for the fist as long as an open hand stays up. A gesture not taken up, or hands
        // gone down to the desk, are given up on: while one is open no other can begin.
        if (hands.Any(h => h.Open && h.Y < Bottom)) seenAt = now;
        if (!armed && now - started > 6_000 || now - seenAt > 10_000) { Phase = Phases.Waiting; since = 0; return; }
        if (Kind == Kinds.Brightness && TwoFists(hands, now)) return;
        if (Kind == Kinds.Sound && !armed)
        {
            // Which hand measures is known when it is the only one left above the waist, or the other one is a fist before the chest.
            var up = hands.Where(h => h.Y < Bottom + h.Size / 2 && !(h.Fist && seenBody!.AtChest(h, h))).ToList();
            if (up.Count != 1 || !up[0].Open) { aloneAt = 0; return; }
            if (aloneAt == 0) aloneAt = now;
            if (now - aloneAt < 300) return;
            armed = true; palm = up[0]; palmAt = now;
        }
        if (palm is not { } last) return;
        // Only a clearly open hand is measured (one closing moves its centre), and not one that jumps: that is another thing seen as a hand.
        var open = hands.Where(h => h.Open && (now - palmAt > 300 || Apart(h, last) < 2f * last.Size)).MinBy(h => Apart(h, last));
        if (open is not null)
        {
            since = 0;
            palm = open;
            palmAt = now;
            if (Kind == Kinds.Brightness && (hands.Count == 1 || Apart(open, from!) > 1.5f * open.Size)) { armed = true; }
            if (!armed) return;
            // Only an open hand moves the number, and one seen open for a moment: a fist read wrong in one picture does not.
            if (openAt == 0) openAt = now;
            if (now - openAt < 90) return;
            // The picture is not a mirror: the person's right is toward the picture's left.
            float place = 50f + (Centre - open.X) / Half * 50f;
            float goal = Math.Clamp(Follow(place, now), 0f, 100f);
            goal = goal < 3 ? 0 : goal > 97 ? 100 : goal;
            // It changes only when the hand really moved.
            if (Math.Abs(goal - Value) >= 3.5f && now - steppedAt >= 60)
            {
                Value += 5 * Math.Sign(goal - Value);
                steppedAt = now;
            }
            recent.Add((now, Value));
            if (recent.Count > 60) recent.RemoveAt(0);
        }
        else if ((openAt = 0) == 0 && armed && recent.Count > 0 && hands.Any(h => h.Fist && Apart(h, last) < 1.2f * last.Size))
        {
            // The palm is now a fist where it was.
            if (since == 0) since = now;
            if (now - since < 500) return;
            // The number from just before the hand began to close.
            int before = recent.FindLastIndex(r => r.At < since - 400);
            if (before >= 0) Value = recent[before].Value;
            Phase = Phases.Kept; started = now; since = 0;
        }
        else since = 0;
    }

    // Two fists are never the number being kept (that is one hand closing): they switch the chain, or nothing.
    private bool TwoFists(IReadOnlyList<Hand> hands, long now)
    {
        if (hands.Count != 2 || !hands[0].Fist || !hands[1].Fist)
        {
            if (hands.Any(h => h.Open) || now - fistsAt > 600) { bumpAt = 0; bumped = false; }
            return false;
        }
        float apart = Apart(hands[0], hands[1]) / Math.Max(1f, Math.Max(hands[0].Size, hands[1].Size));
        if (apart < 0.7f) return false;   // one fist read twice
        fistsAt = now;
        since = 0; recent.Clear();   // nothing to keep until the open hand is measured again
        bool? want = apart < 2.1f ? true : apart > 2.5f ? false : null;
        if (want is not { } on) { bumpAt = 0; return true; }
        if (bumpAt == 0 || on != bumping) { bumpAt = now; bumping = on; }
        // A bump is quick; two fists held apart, a little longer, so hands on their way to a bump say nothing.
        if (!bumped && now - bumpAt >= (on ? 200 : 600)) { ChainAsked = on; bumped = true; }
        return true;
    }

    // One Euro filter over the middle of the last three: firm while the hand is still, quick when it moves.
    private float Follow(float raw, long now)
    {
        raws.Add(raw);
        if (raws.Count > 3) raws.RemoveAt(0);
        float middle = raws.Order().ElementAt(raws.Count / 2);
        if (float.IsNaN(smooth)) { smooth = middle; speed = 0; smoothedAt = now; return smooth; }
        float seconds = Math.Clamp((now - smoothedAt) / 1000f, 0.01f, 0.5f);
        smoothedAt = now;
        float Part(float cutoff) => 1f / (1f + 1f / (2f * MathF.PI * cutoff * seconds));
        speed += ((middle - smooth) / seconds - speed) * Part(1f);
        smooth += (middle - smooth) * Part(0.6f + 0.01f * Math.Abs(speed));
        return smooth;
    }
}
