using System.Runtime.InteropServices;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Plays 16-bit mono sound as it arrives (the sound of a phone being shown), through the Windows wave-out of the system: a few
/// small buffers in turn, and what arrives while they are all busy is dropped, so the sound never falls behind.
/// </summary>
public sealed class PcmPlayer : IDisposable
{
    [StructLayout(LayoutKind.Sequential)]
    private struct WaveFormat { public ushort Tag, Channels; public uint SamplesPerSec, AvgBytesPerSec; public ushort BlockAlign, BitsPerSample, Size; }

    [StructLayout(LayoutKind.Sequential)]
    private struct WaveHeader { public IntPtr Data; public uint Length, Recorded; public IntPtr User; public uint Flags, Loops; public IntPtr Next, Reserved; }

    [DllImport("winmm.dll")] private static extern int waveOutOpen(out IntPtr handle, uint device, ref WaveFormat format, IntPtr callback, IntPtr instance, uint flags);
    [DllImport("winmm.dll")] private static extern int waveOutPrepareHeader(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] private static extern int waveOutUnprepareHeader(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] private static extern int waveOutWrite(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] private static extern int waveOutReset(IntPtr handle);
    [DllImport("winmm.dll")] private static extern int waveOutClose(IntPtr handle);

    private const uint WaveMapper = 0xFFFFFFFF;
    private const uint Done = 0x1;
    private const int Buffers = 8;   // of about 50 ms each
    private const int Capacity = 24000;   // bytes in one buffer: well over what one piece holds

    private readonly object gate = new();
    private readonly IntPtr handle;
    private readonly IntPtr[] headers = new IntPtr[Buffers];
    private readonly IntPtr[] blocks = new IntPtr[Buffers];
    private readonly bool[] queued = new bool[Buffers];
    private readonly int size = Marshal.SizeOf<WaveHeader>();
    private bool closed;

    public int Rate { get; }
    public int Channels { get; }

    public PcmPlayer(int rate, int channels = 1)
    {
        Rate = rate;
        Channels = channels;
        var format = new WaveFormat { Tag = 1, Channels = (ushort)channels, SamplesPerSec = (uint)rate, AvgBytesPerSec = (uint)(rate * 2 * channels), BlockAlign = (ushort)(2 * channels), BitsPerSample = 16, Size = 0 };
        if (waveOutOpen(out handle, WaveMapper, ref format, IntPtr.Zero, IntPtr.Zero, 0) != 0) throw new InvalidOperationException("No sound output.");
        for (int i = 0; i < Buffers; i++)
        {
            blocks[i] = Marshal.AllocHGlobal(Capacity);
            headers[i] = Marshal.AllocHGlobal(size);
        }
    }

    /// <summary>Plays a piece; dropped when every buffer is busy (the sound would only fall behind).</summary>
    public void Write(byte[] pcm)
    {
        if (pcm.Length == 0 || pcm.Length > Capacity) return;
        lock (gate)
        {
            if (closed) return;
            int busy = 0, free = -1;
            for (int i = 0; i < Buffers; i++)
            {
                if (queued[i])
                {
                    var header = Marshal.PtrToStructure<WaveHeader>(headers[i]);
                    if ((header.Flags & Done) != 0) { waveOutUnprepareHeader(handle, headers[i], size); queued[i] = false; }
                }
                if (queued[i]) busy++; else if (free < 0) free = i;
            }
            if (free < 0 || busy >= Buffers - 1) return;
            Marshal.Copy(pcm, 0, blocks[free], pcm.Length);
            Marshal.StructureToPtr(new WaveHeader { Data = blocks[free], Length = (uint)pcm.Length }, headers[free], false);
            if (waveOutPrepareHeader(handle, headers[free], size) != 0) return;
            if (waveOutWrite(handle, headers[free], size) != 0) { waveOutUnprepareHeader(handle, headers[free], size); return; }
            queued[free] = true;
        }
    }

    public void Dispose()
    {
        lock (gate)
        {
            if (closed) return;
            closed = true;
            waveOutReset(handle);
            for (int i = 0; i < Buffers; i++) if (queued[i]) waveOutUnprepareHeader(handle, headers[i], size);
            waveOutClose(handle);
            for (int i = 0; i < Buffers; i++) { Marshal.FreeHGlobal(blocks[i]); Marshal.FreeHGlobal(headers[i]); }
        }
    }
}
