using System;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Interop;

namespace AudioMirror.Setup;

/// <summary>
/// Makes sure only one Audio Mirror runs. Opening the app again just brings up the running
/// copy's window (even when the running copy has administrator rights and this one does not).
/// </summary>
public sealed class SingleInstance : IDisposable
{
    private const string MutexName = "Local\\AudioMirror.SingleInstance";
    private const string SignalTitle = "AudioMirror.Signal.Window";
    private static readonly uint ShowMessage = RegisterWindowMessageW("AudioMirror.ShowWindow");

    private readonly Mutex? _mutex;
    private HwndSource? _signal;

    private SingleInstance(Mutex? mutex) => _mutex = mutex;

    public static SingleInstance? TryAcquire()
    {
        try
        {
            var m = new Mutex(true, MutexName, out bool created);
            if (created) return new SingleInstance(m);
            m.Dispose();
            return null;
        }
        catch (UnauthorizedAccessException)
        {
            return null; // held by a copy running with administrator rights
        }
    }

    /// <summary>Asks the copy that is already running to show its window.</summary>
    public static void SignalRunningInstance()
    {
        IntPtr hwnd = FindWindowW(null, SignalTitle);
        if (hwnd != IntPtr.Zero) PostMessageW(hwnd, ShowMessage, IntPtr.Zero, IntPtr.Zero);
    }

    /// <summary>Listens for "show the window" requests from later launches.</summary>
    public void Listen(Action show)
    {
        var p = new HwndSourceParameters(SignalTitle) { Width = 0, Height = 0, WindowStyle = 0 };
        _signal = new HwndSource(p);
        // Allow the message from a copy without administrator rights.
        ChangeWindowMessageFilterEx(_signal.Handle, ShowMessage, 1 /* MSGFLT_ALLOW */, IntPtr.Zero);
        _signal.AddHook((IntPtr h, int msg, IntPtr w, IntPtr l, ref bool handled) =>
        {
            if ((uint)msg == ShowMessage) { show(); handled = true; }
            return IntPtr.Zero;
        });
    }

    public void Dispose()
    {
        _signal?.Dispose();
        try { _mutex?.ReleaseMutex(); } catch (ApplicationException) { }
        _mutex?.Dispose();
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern uint RegisterWindowMessageW(string name);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr FindWindowW(string? cls, string title);

    [DllImport("user32.dll")]
    private static extern bool PostMessageW(IntPtr hwnd, uint msg, IntPtr w, IntPtr l);

    [DllImport("user32.dll")]
    private static extern bool ChangeWindowMessageFilterEx(IntPtr hwnd, uint msg, uint action, IntPtr info);
}
