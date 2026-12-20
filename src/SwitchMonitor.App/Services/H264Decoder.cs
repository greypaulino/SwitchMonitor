using System.Runtime.InteropServices;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Decodes H.264 with the decoder that comes with Windows (Media Foundation), one access unit at a time, into BGRA pictures.
/// No third-party code: the COM interfaces it needs are declared here. Not thread-safe: use it from one thread.
/// </summary>
internal sealed unsafe class H264Decoder : IDisposable
{
    // ---- Media Foundation, only what is used ----

    [ComImport, Guid("2cd2d921-c447-44a7-a13c-4adabfc247e3"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMFAttributes
    {
        [PreserveSig] int GetItem(ref Guid key, IntPtr value);
        [PreserveSig] int GetItemType(ref Guid key, out int type);
        [PreserveSig] int CompareItem(ref Guid key, IntPtr value, out int result);
        [PreserveSig] int Compare(IMFAttributes theirs, int matchType, out int result);
        [PreserveSig] int GetUINT32(ref Guid key, out int value);
        [PreserveSig] int GetUINT64(ref Guid key, out long value);
        [PreserveSig] int GetDouble(ref Guid key, out double value);
        [PreserveSig] int GetGUID(ref Guid key, out Guid value);
        [PreserveSig] int GetStringLength(ref Guid key, out int length);
        [PreserveSig] int GetString(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedString(ref Guid key, out IntPtr value, out int length);
        [PreserveSig] int GetBlobSize(ref Guid key, out int size);
        [PreserveSig] int GetBlob(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedBlob(ref Guid key, out IntPtr buffer, out int size);
        [PreserveSig] int GetUnknown(ref Guid key, ref Guid iid, out IntPtr value);
        [PreserveSig] int SetItem(ref Guid key, IntPtr value);
        [PreserveSig] int DeleteItem(ref Guid key);
        [PreserveSig] int DeleteAllItems();
        [PreserveSig] int SetUINT32(ref Guid key, int value);
        [PreserveSig] int SetUINT64(ref Guid key, long value);
        [PreserveSig] int SetDouble(ref Guid key, double value);
        [PreserveSig] int SetGUID(ref Guid key, ref Guid value);
        [PreserveSig] int SetString(ref Guid key, [MarshalAs(UnmanagedType.LPWStr)] string value);
        [PreserveSig] int SetBlob(ref Guid key, IntPtr buffer, int size);
        [PreserveSig] int SetUnknown(ref Guid key, IntPtr value);
        [PreserveSig] int LockStore();
        [PreserveSig] int UnlockStore();
        [PreserveSig] int GetCount(out int count);
        [PreserveSig] int GetItemByIndex(int index, out Guid key, IntPtr value);
        [PreserveSig] int CopyAllItems(IMFAttributes destination);
    }

    [ComImport, Guid("44ae0fa8-ea31-4109-8d2e-4cae4997c555"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMFMediaType
    {
        // A COM interface of .NET lists ALL its methods, the ones of IMFAttributes first.
        [PreserveSig] int GetItem(ref Guid key, IntPtr value);
        [PreserveSig] int GetItemType(ref Guid key, out int type);
        [PreserveSig] int CompareItem(ref Guid key, IntPtr value, out int result);
        [PreserveSig] int Compare(IMFAttributes theirs, int matchType, out int result);
        [PreserveSig] int GetUINT32(ref Guid key, out int value);
        [PreserveSig] int GetUINT64(ref Guid key, out long value);
        [PreserveSig] int GetDouble(ref Guid key, out double value);
        [PreserveSig] int GetGUID(ref Guid key, out Guid value);
        [PreserveSig] int GetStringLength(ref Guid key, out int length);
        [PreserveSig] int GetString(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedString(ref Guid key, out IntPtr value, out int length);
        [PreserveSig] int GetBlobSize(ref Guid key, out int size);
        [PreserveSig] int GetBlob(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedBlob(ref Guid key, out IntPtr buffer, out int size);
        [PreserveSig] int GetUnknown(ref Guid key, ref Guid iid, out IntPtr value);
        [PreserveSig] int SetItem(ref Guid key, IntPtr value);
        [PreserveSig] int DeleteItem(ref Guid key);
        [PreserveSig] int DeleteAllItems();
        [PreserveSig] int SetUINT32(ref Guid key, int value);
        [PreserveSig] int SetUINT64(ref Guid key, long value);
        [PreserveSig] int SetDouble(ref Guid key, double value);
        [PreserveSig] int SetGUID(ref Guid key, ref Guid value);
        [PreserveSig] int SetString(ref Guid key, [MarshalAs(UnmanagedType.LPWStr)] string value);
        [PreserveSig] int SetBlob(ref Guid key, IntPtr buffer, int size);
        [PreserveSig] int SetUnknown(ref Guid key, IntPtr value);
        [PreserveSig] int LockStore();
        [PreserveSig] int UnlockStore();
        [PreserveSig] int GetCount(out int count);
        [PreserveSig] int GetItemByIndex(int index, out Guid key, IntPtr value);
        [PreserveSig] int CopyAllItems(IMFAttributes destination);
        [PreserveSig] int GetMajorType(out Guid type);
        [PreserveSig] int IsCompressedFormat(out int compressed);
        [PreserveSig] int IsEqual(IMFMediaType other, out int flags);
        [PreserveSig] int GetRepresentation(Guid representation, out IntPtr value);
        [PreserveSig] int FreeRepresentation(Guid representation, IntPtr value);
    }

    [ComImport, Guid("c40a00f2-b93a-4d80-ae8c-5a1c634f58e4"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMFSample
    {
        [PreserveSig] int GetItem(ref Guid key, IntPtr value);
        [PreserveSig] int GetItemType(ref Guid key, out int type);
        [PreserveSig] int CompareItem(ref Guid key, IntPtr value, out int result);
        [PreserveSig] int Compare(IMFAttributes theirs, int matchType, out int result);
        [PreserveSig] int GetUINT32(ref Guid key, out int value);
        [PreserveSig] int GetUINT64(ref Guid key, out long value);
        [PreserveSig] int GetDouble(ref Guid key, out double value);
        [PreserveSig] int GetGUID(ref Guid key, out Guid value);
        [PreserveSig] int GetStringLength(ref Guid key, out int length);
        [PreserveSig] int GetString(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedString(ref Guid key, out IntPtr value, out int length);
        [PreserveSig] int GetBlobSize(ref Guid key, out int size);
        [PreserveSig] int GetBlob(ref Guid key, IntPtr buffer, int size, out int length);
        [PreserveSig] int GetAllocatedBlob(ref Guid key, out IntPtr buffer, out int size);
        [PreserveSig] int GetUnknown(ref Guid key, ref Guid iid, out IntPtr value);
        [PreserveSig] int SetItem(ref Guid key, IntPtr value);
        [PreserveSig] int DeleteItem(ref Guid key);
        [PreserveSig] int DeleteAllItems();
        [PreserveSig] int SetUINT32(ref Guid key, int value);
        [PreserveSig] int SetUINT64(ref Guid key, long value);
        [PreserveSig] int SetDouble(ref Guid key, double value);
        [PreserveSig] int SetGUID(ref Guid key, ref Guid value);
        [PreserveSig] int SetString(ref Guid key, [MarshalAs(UnmanagedType.LPWStr)] string value);
        [PreserveSig] int SetBlob(ref Guid key, IntPtr buffer, int size);
        [PreserveSig] int SetUnknown(ref Guid key, IntPtr value);
        [PreserveSig] int LockStore();
        [PreserveSig] int UnlockStore();
        [PreserveSig] int GetCount(out int count);
        [PreserveSig] int GetItemByIndex(int index, out Guid key, IntPtr value);
        [PreserveSig] int CopyAllItems(IMFAttributes destination);
        [PreserveSig] int GetSampleFlags(out int flags);
        [PreserveSig] int SetSampleFlags(int flags);
        [PreserveSig] int GetSampleTime(out long time);
        [PreserveSig] int SetSampleTime(long time);
        [PreserveSig] int GetSampleDuration(out long duration);
        [PreserveSig] int SetSampleDuration(long duration);
        [PreserveSig] int GetBufferCount(out int count);
        [PreserveSig] int GetBufferByIndex(int index, out IMFMediaBuffer buffer);
        [PreserveSig] int ConvertToContiguousBuffer(out IMFMediaBuffer buffer);
        [PreserveSig] int AddBuffer(IMFMediaBuffer buffer);
        [PreserveSig] int RemoveBufferByIndex(int index);
        [PreserveSig] int RemoveAllBuffers();
        [PreserveSig] int GetTotalLength(out int length);
        [PreserveSig] int CopyToBuffer(IMFMediaBuffer buffer);
    }

    [ComImport, Guid("045fa593-8799-42b8-bc8d-8968c6453507"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMFMediaBuffer
    {
        [PreserveSig] int Lock(out byte* data, out int maxLength, out int currentLength);
        [PreserveSig] int Unlock();
        [PreserveSig] int GetCurrentLength(out int length);
        [PreserveSig] int SetCurrentLength(int length);
        [PreserveSig] int GetMaxLength(out int length);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct OutputStreamInfo { public int Flags; public int Size; public int Alignment; }

    [StructLayout(LayoutKind.Sequential)]
    private struct OutputBuffer { public int Stream; public IntPtr Sample; public int Status; public IntPtr Events; }

    [ComImport, Guid("bf94c121-5b05-4e6f-8000-ba598961414d"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMFTransform
    {
        [PreserveSig] int GetStreamLimits(out int inMin, out int inMax, out int outMin, out int outMax);
        [PreserveSig] int GetStreamCount(out int inputs, out int outputs);
        [PreserveSig] int GetStreamIDs(int inputSize, IntPtr inputs, int outputSize, IntPtr outputs);
        [PreserveSig] int GetInputStreamInfo(int stream, IntPtr info);
        [PreserveSig] int GetOutputStreamInfo(int stream, out OutputStreamInfo info);
        [PreserveSig] int GetAttributes(out IMFAttributes attributes);
        [PreserveSig] int GetInputStreamAttributes(int stream, out IMFAttributes attributes);
        [PreserveSig] int GetOutputStreamAttributes(int stream, out IMFAttributes attributes);
        [PreserveSig] int DeleteInputStream(int stream);
        [PreserveSig] int AddInputStreams(int count, IntPtr streams);
        [PreserveSig] int GetInputAvailableType(int stream, int index, out IMFMediaType type);
        [PreserveSig] int GetOutputAvailableType(int stream, int index, out IMFMediaType type);
        [PreserveSig] int SetInputType(int stream, IMFMediaType type, int flags);
        [PreserveSig] int SetOutputType(int stream, IMFMediaType type, int flags);
        [PreserveSig] int GetInputCurrentType(int stream, out IMFMediaType type);
        [PreserveSig] int GetOutputCurrentType(int stream, out IMFMediaType type);
        [PreserveSig] int GetInputStatus(int stream, out int flags);
        [PreserveSig] int GetOutputStatus(out int flags);
        [PreserveSig] int SetOutputBounds(long lower, long upper);
        [PreserveSig] int ProcessEvent(int stream, IntPtr evt);
        [PreserveSig] int ProcessMessage(int message, IntPtr parameter);
        [PreserveSig] int ProcessInput(int stream, IMFSample sample, int flags);
        [PreserveSig] int ProcessOutput(int flags, int count, ref OutputBuffer buffers, out int status);
    }

    [DllImport("mfplat.dll")] private static extern int MFStartup(int version, int flags);
    [DllImport("mfplat.dll")] private static extern int MFShutdown();
    [DllImport("mfplat.dll")] private static extern int MFCreateMediaType(out IMFMediaType type);
    [DllImport("mfplat.dll")] private static extern int MFCreateSample(out IMFSample sample);
    [DllImport("mfplat.dll")] private static extern int MFCreateMemoryBuffer(int size, out IMFMediaBuffer buffer);

    private static Guid MajorType = new("48eba18e-f8c9-4687-bf11-0a74c9f96a8f");
    private static Guid Subtype = new("f7e34c9a-42e8-4714-b74b-cb29d72c35e5");
    private static Guid FrameSizeKey = new("1652c33d-d6b2-4012-b834-72030849a37d");
    private static Guid FrameRateKey = new("c459a2e8-3d2c-4e44-b132-fee5156c7bb0");
    private static Guid InterlaceKey = new("e2724bb8-e676-4806-b4b2-a8d6efb44ccd");
    private static Guid StrideKey = new("644b4e48-1e02-4516-b0eb-c01ca9d49ac6");
    private static Guid LowLatencyKey = new("9c27891a-ed7a-40e1-88e8-b22727a024ee");
    private static Guid Video = new("73646976-0000-0010-8000-00aa00389b71");
    private static Guid H264 = new("34363248-0000-0010-8000-00aa00389b71");
    private static Guid Nv12 = new("3231564e-0000-0010-8000-00aa00389b71");

    private const int NeedMoreInput = unchecked((int)0xC00D6D72);
    private const int StreamChange = unchecked((int)0xC00D6D61);
    private const int NotAccepting = unchecked((int)0xC00D36B5);

    private static bool started;
    private IMFTransform? transform;
    private bool providesSamples;
    private int bufferSize;
    private int width, height, stride;
    private long clock;
    private bool wantPictures = true;

    /// <summary>The decoder's own settings (ICodecAPI): here, how many threads it may use (it uses one by default, and this computer needs more to keep up with sixty pictures a second).</summary>
    [ComImport, Guid("901db4c7-31ce-41a2-85dc-8fa0bf41b8da"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ICodecApi
    {
        [PreserveSig] int IsSupported(ref Guid api);
        [PreserveSig] int IsModifiable(ref Guid api);
        [PreserveSig] int GetParameterRange(ref Guid api, out object min, out object max, out object step);
        [PreserveSig] int GetParameterValues(ref Guid api, out IntPtr values, out int count);
        [PreserveSig] int GetDefaultValue(ref Guid api, out object value);
        [PreserveSig] int GetValue(ref Guid api, out object value);
        [PreserveSig] int SetValue(ref Guid api, ref object value);
    }

    /// <summary>What came of asking for more threads: 0 = done, otherwise the decoder's answer; -1 = no such setting.</summary>
    public static int ThreadsResult { get; private set; } = -1;

    private static void MoreThreads(object transform)
    {
        try
        {
            var api = (ICodecApi)transform;
            var key = new Guid("9561c3e8-ea9e-4435-9b1e-a93e691894d8");   // CODECAPI_AVDecNumWorkerThreads
            object count = (uint)Math.Clamp(Environment.ProcessorCount, 2, 8);
            ThreadsResult = api.SetValue(ref key, ref count);
        }
        catch (Exception) { ThreadsResult = -2; }
    }
    private byte[]? frame;   // the pixels of the last picture: one buffer is used again and again (a new one for each picture made the memory collector stall the video)

    /// <summary>The pictures come out as BGRA; null while the decoder needs more data. The pixels are valid until the next picture: copy them to keep them.</summary>
    public sealed record Picture(int Width, int Height, byte[] Pixels);

    public static bool Available
    {
        get
        {
            try { using var d = new H264Decoder(64, 64); return true; }
            catch { return false; }
        }
    }

    public H264Decoder(int width, int height)
    {
        if (!started) { Check(MFStartup(0x00020070, 0), "MFStartup"); started = true; }
        transform = (IMFTransform)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("62ce7e72-4c71-4d20-b15d-452831a87d9d"), true)!)!;
        if (transform.GetAttributes(out var attributes) == 0) { attributes.SetUINT32(ref LowLatencyKey, 1); }
        MoreThreads(transform);
        var input = NewType(H264, width, height);
        Check(transform.SetInputType(0, input, 0), "SetInputType");
        ChooseOutput();
        transform.ProcessMessage(0x10000000, IntPtr.Zero);   // begin streaming
        transform.ProcessMessage(0x10000003, IntPtr.Zero);   // start of stream
    }

    private static IMFMediaType NewType(Guid format, int w, int h)
    {
        Check(MFCreateMediaType(out var type), "MFCreateMediaType");
        type.SetGUID(ref MajorType, ref Video);
        type.SetGUID(ref Subtype, ref format);
        type.SetUINT64(ref FrameSizeKey, ((long)w << 32) | (uint)h);
        type.SetUINT64(ref FrameRateKey, (30L << 32) | 1);
        type.SetUINT32(ref InterlaceKey, 2);
        return type;
    }

    /// <summary>Picks NV12 among what the decoder offers, and learns the size of the pictures.</summary>
    private bool ChooseOutput()
    {
        for (int i = 0; ; i++)
        {
            if (transform!.GetOutputAvailableType(0, i, out var type) != 0) return false;
            type.GetGUID(ref Subtype, out var kind);
            if (kind != Nv12) continue;
            if (transform.SetOutputType(0, type, 0) != 0) continue;
            type.GetUINT64(ref FrameSizeKey, out long size);
            width = (int)(size >> 32); height = (int)(size & 0xFFFFFFFF);
            stride = type.GetUINT32(ref StrideKey, out int s) == 0 && s > 0 ? s : width;
            transform.GetOutputStreamInfo(0, out var info);
            providesSamples = (info.Flags & 0x100) != 0;
            bufferSize = Math.Max(info.Size, stride * height * 3 / 2);
            return true;
        }
    }

    /// <summary>Feeds one access unit (Annex B, with its start codes) and returns the pictures that came out.</summary>
    public List<Picture> Decode(ReadOnlySpan<byte> unit, bool convert = true)
    {
        wantPictures = convert;
        var pictures = new List<Picture>();
        if (transform is null) return pictures;
        Check(MFCreateMemoryBuffer(unit.Length, out var buffer), "buffer");
        buffer.Lock(out byte* target, out _, out _);
        unit.CopyTo(new Span<byte>(target, unit.Length));
        buffer.Unlock();
        buffer.SetCurrentLength(unit.Length);
        Check(MFCreateSample(out var sample), "sample");
        sample.AddBuffer(buffer);
        sample.SetSampleTime(clock);
        sample.SetSampleDuration(333_333);
        clock += 333_333;
        int result = transform.ProcessInput(0, sample, 0);
        if (result == NotAccepting) { Drain(pictures); result = transform.ProcessInput(0, sample, 0); }
        Check(result, "ProcessInput");
        Drain(pictures);
        Marshal.ReleaseComObject(sample);
        Marshal.ReleaseComObject(buffer);
        return pictures;
    }

    private void Drain(List<Picture> pictures)
    {
        while (true)
        {
            var output = new OutputBuffer();
            IMFSample? mine = null;
            if (!providesSamples)
            {
                MFCreateSample(out mine);
                MFCreateMemoryBuffer(bufferSize, out var room);
                mine.AddBuffer(room);
                output.Sample = Marshal.GetIUnknownForObject(mine);
            }
            int result = transform!.ProcessOutput(0, 1, ref output, out _);
            try
            {
                if (result == NeedMoreInput) return;
                if (result == StreamChange) { ChooseOutput(); continue; }
                Check(result, "ProcessOutput");
                var got = (IMFSample)Marshal.GetObjectForIUnknown(output.Sample);
                // Pieces that wait behind this one make it a picture nobody will see: it is decoded (the next ones need it) but not turned into pixels.
                if (wantPictures) pictures.Add(Convert(got));
                Marshal.ReleaseComObject(got);
            }
            finally
            {
                if (output.Sample != IntPtr.Zero) Marshal.Release(output.Sample);
                if (mine is not null) Marshal.ReleaseComObject(mine);
            }
        }
    }

    private Picture Convert(IMFSample sample)
    {
        sample.ConvertToContiguousBuffer(out var buffer);
        buffer.Lock(out byte* data, out _, out int length);
        if (frame is null || frame.Length != width * height * 4) frame = new byte[width * height * 4];
        var pixels = frame;
        byte* luma = data, chroma = data + stride * height;
        fixed (byte* output = pixels)
        {
            byte* destination = output;
            Parallel.For(0, height, y =>
            {
                byte* row = destination + (long)y * width * 4;
                byte* yRow = luma + (long)y * stride, uvRow = chroma + (long)(y / 2) * stride;
                for (int x = 0; x < width; x++)
                {
                    // BT.709, limited range, which is what the phone's encoder is asked for.
                    int c = (yRow[x] - 16) * 298;
                    int d = uvRow[x & ~1] - 128, e = uvRow[(x & ~1) + 1] - 128;
                    int r = (c + 459 * e + 128) >> 8, g = (c - 55 * d - 136 * e + 128) >> 8, b = (c + 541 * d + 128) >> 8;
                    row[x * 4] = (byte)Math.Clamp(b, 0, 255);
                    row[x * 4 + 1] = (byte)Math.Clamp(g, 0, 255);
                    row[x * 4 + 2] = (byte)Math.Clamp(r, 0, 255);
                    row[x * 4 + 3] = 255;
                }
            });
        }
        buffer.Unlock();
        Marshal.ReleaseComObject(buffer);
        return new Picture(width, height, pixels);
    }

    private static void Check(int result, string what)
    {
        if (result < 0) throw new InvalidOperationException($"{what} failed (0x{result:X8}).");
    }

    public void Dispose()
    {
        if (transform is null) return;
        Marshal.ReleaseComObject(transform);
        transform = null;
    }
}
