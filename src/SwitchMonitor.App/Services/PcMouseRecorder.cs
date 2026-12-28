using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using SwitchMonitor.Core.Sharing;

namespace SwitchMonitor.App.Services;

/// <summary>
/// Watches this computer's own mouse (never the keyboard) while a paired phone records it, and only then. Input that programs
/// inject, the phone's own included, is left out.
/// </summary>
public sealed class PcMouseRecorder
{
    private const int MaxMs = 10 * 60_000;
    private readonly HookProc proc;
    private readonly Stopwatch clock = new();
    private MouseTake? take;
    private Thread? thread;
    private uint threadId;

    public PcMouseRecorder() => proc = Hook;

    /// <summary>Starts from where the pointer is.</summary>
    public void Start(int x, int y)
    {
        Stop();
        var current = new MouseTake(x, y);
        take = current;
        clock.Restart();
        var ready = new ManualResetEventSlim();
        thread = new Thread(() =>
        {
            threadId = GetCurrentThreadId();
            IntPtr hook = SetWindowsHookEx(14, proc, GetModuleHandle(null), 0);
            ready.Set();
            while (GetMessage(out var message, IntPtr.Zero, 0, 0) > 0) { }
            if (hook != IntPtr.Zero) UnhookWindowsHookEx(hook);
        }) { IsBackground = true, Name = "SwitchMonitor mouse record" };
        thread.Start();
        ready.Wait(2000);
    }

    /// <summary>Ends the watch and returns what was recorded, or null when nothing was being recorded.</summary>
    public JsonArray? Stop()
    {
        if (thread is null) return null;
        PostThreadMessage(threadId, 0x0012, IntPtr.Zero, IntPtr.Zero);
        thread.Join(2000);
        thread = null;
        var steps = take?.Finish();
        take = null;
        return steps;
    }

    private IntPtr Hook(int code, IntPtr wParam, IntPtr lParam)
    {
        uint flags = code < 0 ? 0 : (uint)Marshal.ReadInt32(lParam, 12);
        if (code >= 0 && (flags & 0x03) == 0 && take is { } t && clock.ElapsedMilliseconds <= MaxMs)
        {
            long at = clock.ElapsedMilliseconds;
            int data = Marshal.ReadInt32(lParam, 8) >> 16;
            switch ((int)wParam)
            {
                case 0x200:
                    var screen = System.Windows.Forms.SystemInformation.VirtualScreen;
                    t.Move(at, Math.Clamp(Marshal.ReadInt32(lParam, 0), screen.Left, screen.Right - 1), Math.Clamp(Marshal.ReadInt32(lParam, 4), screen.Top, screen.Bottom - 1));
                    break;
                case 0x201: t.Button(at, "l", true); break;
                case 0x202: t.Button(at, "l", false); break;
                case 0x204: t.Button(at, "r", true); break;
                case 0x205: t.Button(at, "r", false); break;
                case 0x207: t.Button(at, "m", true); break;
                case 0x208: t.Button(at, "m", false); break;
                case 0x20A: t.Wheel(at, data, false); break;
                case 0x20B: t.Button(at, data == 1 ? "x1" : "x2", true); break;
                case 0x20C: t.Button(at, data == 1 ? "x1" : "x2", false); break;
                case 0x20E: t.Wheel(at, data, true); break;
            }
        }
        return CallNextHookEx(IntPtr.Zero, code, wParam, lParam);
    }

    private delegate IntPtr HookProc(int code, IntPtr wParam, IntPtr lParam);
    [StructLayout(LayoutKind.Sequential)] private struct Message { public IntPtr Window; public uint Id; public IntPtr W, L; public uint Time; public int X, Y; }
    [DllImport("user32.dll", SetLastError = true)] private static extern IntPtr SetWindowsHookEx(int id, HookProc hook, IntPtr module, uint thread);
    [DllImport("user32.dll")] private static extern bool UnhookWindowsHookEx(IntPtr hook);
    [DllImport("user32.dll")] private static extern IntPtr CallNextHookEx(IntPtr hook, int code, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] private static extern int GetMessage(out Message message, IntPtr window, uint min, uint max);
    [DllImport("user32.dll")] private static extern bool PostThreadMessage(uint thread, uint message, IntPtr wParam, IntPtr lParam);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentThreadId();
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr GetModuleHandle(string? name);
}
