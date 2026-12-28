using System.Runtime.InteropServices;

namespace SwitchMonitor.App.Services;

/// <summary>
/// One monitor's picture straight from the graphics card (Windows' "desktop duplication"), several times faster than reading the screen
/// with GDI and with no work at all while nothing changes. The pointer is not in it. Not for a turned monitor, and it needs a WDDM 1.2
/// driver: whoever uses it keeps another way of reading the screen for when it says no.
/// </summary>
internal sealed unsafe class DesktopCopy : IDisposable
{
    private const int WaitTimeout = unchecked((int)0x887A0027);
    private nint device, context, duplication, staging;
    private readonly int width, height;

    private DesktopCopy(nint device, nint context, nint duplication, nint staging, int width, int height) =>
        (this.device, this.context, this.duplication, this.staging, this.width, this.height) = (device, context, duplication, staging, width, height);

    /// <summary>The copier of the monitor Windows calls <paramref name="name"/> ("\\.\DISPLAY1"), or null when it cannot be had.</summary>
    public static DesktopCopy? Open(string name, int width, int height)
    {
        nint factory = 0;
        try
        {
            var factoryId = new Guid("770aae78-f26f-4dba-a829-253c83d1b387");
            if (CreateDXGIFactory1(ref factoryId, out factory) < 0) return null;
            for (uint a = 0; ; a++)
            {
                nint adapter;
                if (((delegate* unmanaged<nint, uint, nint*, int>)Method(factory, 12))(factory, a, &adapter) < 0) return null;
                try
                {
                    for (uint o = 0; ; o++)
                    {
                        nint output;
                        if (((delegate* unmanaged<nint, uint, nint*, int>)Method(adapter, 7))(adapter, o, &output) < 0) break;
                        try
                        {
                            OutputDescription description;
                            if (((delegate* unmanaged<nint, OutputDescription*, int>)Method(output, 7))(output, &description) < 0) continue;
                            if (new string(description.DeviceName) != name) continue;
                            return description.Rotation > 1 ? null : Duplicate(adapter, output, width, height);
                        }
                        finally { Marshal.Release(output); }
                    }
                }
                finally { Marshal.Release(adapter); }
            }
        }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException or COMException or InvalidCastException) { return null; }
        finally { if (factory != 0) Marshal.Release(factory); }
    }

    private static DesktopCopy? Duplicate(nint adapter, nint output, int width, int height)
    {
        nint device = 0, context = 0, output1 = 0, duplication = 0, staging = 0;
        bool made = false;
        try
        {
            int level;
            if (D3D11CreateDevice(adapter, 0, 0, 0x20, 0, 0, 7, &device, &level, &context) < 0) return null;
            var outputId = new Guid("00cddea8-939b-4b83-a340-a685226666cc");
            if (Marshal.QueryInterface(output, in outputId, out output1) < 0) return null;
            if (((delegate* unmanaged<nint, nint, nint*, int>)Method(output1, 22))(output1, device, &duplication) < 0) return null;
            var wanted = new TextureDescription { Width = width, Height = height, MipLevels = 1, ArraySize = 1, Format = 87 /* BGRA */, SampleCount = 1, Usage = 3 /* staging */, CpuAccess = 0x20000 /* read */ };
            if (((delegate* unmanaged<nint, TextureDescription*, nint, nint*, int>)Method(device, 5))(device, &wanted, 0, &staging) < 0) return null;
            made = true;
            return new DesktopCopy(device, context, duplication, staging, width, height);
        }
        finally
        {
            if (output1 != 0) Marshal.Release(output1);
            if (!made)
                foreach (nint thing in new[] { staging, duplication, context, device })
                    if (thing != 0) Marshal.Release(thing);
        }
    }

    /// <summary>
    /// Waits up to <paramref name="wait"/> ms for the monitor to change and, when it did, writes it as 24-bit pixels into
    /// <paramref name="into"/>. False: this copier is of no more use (another resolution, a system prompt, the session locked).
    /// </summary>
    public bool Update(byte* into, int stride, uint wait, out bool changed)
    {
        changed = false;
        FrameInfo info;
        nint resource = 0;
        int result = ((delegate* unmanaged<nint, uint, FrameInfo*, nint*, int>)Method(duplication, 8))(duplication, wait, &info, &resource);
        if (result == WaitTimeout) return true;
        if (result < 0) return false;
        try
        {
            if (info.LastPresentTime == 0) return true;   // only the pointer moved
            var textureId = new Guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c");
            if (Marshal.QueryInterface(resource, in textureId, out nint texture) < 0) return false;
            try
            {
                TextureDescription got;
                ((delegate* unmanaged<nint, TextureDescription*, void>)Method(texture, 10))(texture, &got);
                if (got.Width != width || got.Height != height || got.Format != 87) return false;
                ((delegate* unmanaged<nint, nint, nint, void>)Method(context, 47))(context, staging, texture);
            }
            finally { Marshal.Release(texture); }
            Mapped mapped;
            if (((delegate* unmanaged<nint, nint, uint, int, uint, Mapped*, int>)Method(context, 14))(context, staging, 0, 1 /* read */, 0, &mapped) < 0) return false;
            try
            {
                for (int y = 0; y < height; y++)
                {
                    uint* from = (uint*)((byte*)mapped.Data + (long)y * mapped.RowPitch);
                    byte* to = into + (long)y * stride;
                    int x = 0;
                    // Four pixels of four bytes are written as three words: the fourth byte of each is dropped.
                    for (; x + 4 <= width; x += 4, from += 4, to += 12)
                    {
                        uint a = from[0], b = from[1], c = from[2], d = from[3];
                        ((uint*)to)[0] = (a & 0xFFFFFF) | (b << 24);
                        ((uint*)to)[1] = ((b >> 8) & 0xFFFF) | (c << 16);
                        ((uint*)to)[2] = ((c >> 16) & 0xFF) | (d << 8);
                    }
                    for (; x < width; x++, from++, to += 3) { to[0] = (byte)*from; to[1] = (byte)(*from >> 8); to[2] = (byte)(*from >> 16); }
                }
            }
            finally { ((delegate* unmanaged<nint, nint, uint, void>)Method(context, 15))(context, staging, 0); }
            changed = true;
            return true;
        }
        finally
        {
            if (resource != 0) Marshal.Release(resource);
            ((delegate* unmanaged<nint, int>)Method(duplication, 14))(duplication);
        }
    }

    public void Dispose()
    {
        foreach (nint thing in new[] { staging, duplication, context, device })
            if (thing != 0) Marshal.Release(thing);
        staging = duplication = context = device = 0;
    }

    private static nint Method(nint instance, int index) => (*(nint**)instance)[index];

    [StructLayout(LayoutKind.Sequential)] private struct OutputDescription { public fixed char DeviceName[32]; public int Left, Top, Right, Bottom, Attached, Rotation; public nint Monitor; }
    [StructLayout(LayoutKind.Sequential)] private struct TextureDescription { public int Width, Height, MipLevels, ArraySize, Format, SampleCount, SampleQuality, Usage, Bind, CpuAccess, Misc; }
    [StructLayout(LayoutKind.Sequential)] private struct FrameInfo { public long LastPresentTime, LastMouseTime; public int Accumulated, Coalesced, Protected, PointerX, PointerY, PointerVisible, MetadataSize, PointerShapeSize; }
    [StructLayout(LayoutKind.Sequential)] private struct Mapped { public nint Data; public uint RowPitch, DepthPitch; }

    [DllImport("dxgi.dll")] private static extern int CreateDXGIFactory1(ref Guid id, out nint factory);
    [DllImport("d3d11.dll")] private static extern int D3D11CreateDevice(nint adapter, int driverType, nint software, uint flags, nint levels, uint levelCount, uint sdk, nint* device, int* level, nint* context);
}
