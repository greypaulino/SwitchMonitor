namespace SwitchMonitor.App.Services;

/// <summary>
/// Makes a picture half as big by averaging every 2×2 block of pixels (not by skipping some, which is what makes small text look jagged
/// or soft), then sharpens it a little. BGRA, alpha untouched.
/// </summary>
public static class Downscaler
{
    /// <summary>
    /// Shrinks [source] (sw×sh) to exactly half, dw×dh, into [result], using [scratch] (at least dw*dh*4 bytes). Only the exact half is done here
    /// (it costs about a millisecond); any other ratio is left to the graphics card. False when it is not a half.
    /// </summary>
    public static unsafe bool Shrink(byte[] source, int sw, int sh, int dw, int dh, byte[] result, byte[] scratch, float sharpen = 0.12f)
    {
        if (sw != dw * 2 || sh != dh * 2) return false;
        fixed (byte* s = source)
        fixed (byte* r = result)
        fixed (byte* t = scratch)
        {
            Half(s, sw, dw, dh, t);
            Sharpen(t, r, dw, dh, sharpen);
        }
        return true;
    }

    private static unsafe void Half(byte* s, int sw, int dw, int dh, byte* t)
    {
        int stride = sw * 4;
        for (int y = 0; y < dh; y++)
        {
            byte* a = s + (long)(2 * y) * stride, b = a + stride, o = t + (long)y * dw * 4;
            for (int x = 0; x < dw; x++, a += 8, b += 8, o += 4)
            {
                o[0] = (byte)((a[0] + a[4] + b[0] + b[4] + 2) >> 2);
                o[1] = (byte)((a[1] + a[5] + b[1] + b[5] + 2) >> 2);
                o[2] = (byte)((a[2] + a[6] + b[2] + b[6] + 2) >> 2);
                o[3] = 255;
            }
        }
    }

    /// <summary>Each pixel pushed away from the average of its four neighbours: edges (text) come out crisper.</summary>
    private static unsafe void Sharpen(byte* t, byte* r, int w, int h, float amount)
    {
        int stride = w * 4;
        Buffer.MemoryCopy(t, r, (long)stride * h, (long)stride * h);
        if (amount <= 0 || w < 3 || h < 3) return;
        for (int y = 1; y < h - 1; y++)
        {
            byte* c = t + (long)y * stride + 4, up = c - stride, down = c + stride, o = r + (long)y * stride + 4;
            for (int x = 1; x < w - 1; x++, c += 4, up += 4, down += 4, o += 4)
            {
                for (int k = 0; k < 3; k++)
                {
                    float v = c[k] + amount * (4 * c[k] - up[k] - down[k] - c[k - 4] - c[k + 4]);
                    o[k] = (byte)(v < 0 ? 0 : v > 255 ? 255 : v + 0.5f);
                }
            }
        }
    }
}
