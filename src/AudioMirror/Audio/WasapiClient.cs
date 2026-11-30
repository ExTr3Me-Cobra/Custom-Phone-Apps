using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using AudioMirror.Core;

namespace AudioMirror.Audio;

/// <summary>One shared-mode, event-driven WASAPI stream on one endpoint.</summary>
internal sealed class WasapiClient : IDisposable
{
    private readonly IMMDevice _device;
    private readonly IAudioClient3? _c3;
    private readonly IAudioClient? _c1;
    private IntPtr _formatPtr;

    public SampleFormat Format { get; }
    public int PeriodFrames { get; private set; }
    public int BufferFrames { get; private set; }
    public bool LowLatencyPeriod { get; private set; }
    public double StreamLatencyMs { get; private set; }
    public IntPtr Event { get; }

    private WasapiClient(IMMDevice device, object client)
    {
        _device = device;
        _c3 = client as IAudioClient3;
        if (_c3 is null) _c1 = (IAudioClient)client;

        GetMixFormat(out _formatPtr);
        Format = ParseFormat(_formatPtr);
        Event = Native.CreateEventW(IntPtr.Zero, false, false, null);
    }

    public static WasapiClient Open(string deviceId)
    {
        var en = Devices.CreateEnumerator();
        IMMDevice dev;
        try { en.GetDevice(deviceId, out dev); }
        finally { Marshal.ReleaseComObject(en); }

        dev.GetState(out uint state);
        if ((state & DeviceState.Active) == 0)
        {
            Marshal.ReleaseComObject(dev);
            throw new COMException("The device is not connected.", AudClnt.E_DeviceInvalidated);
        }
        var iid = Native.IID_IAudioClient;
        dev.Activate(ref iid, Native.CLSCTX_ALL, IntPtr.Zero, out object client);
        return new WasapiClient(dev, client);
    }

    /// <summary>
    /// Starts an output (render) stream with the smallest period the device allows, so it adds as
    /// little delay as possible.
    /// </summary>
    public void InitRender()
    {
        if (_c3 is not null)
        {
            try
            {
                _c3.GetSharedModeEnginePeriod(_formatPtr, out uint def, out _, out uint min, out _);
                if (min > 0 && min < def)
                {
                    _c3.InitializeSharedAudioStream(AudClnt.StreamFlagsEventCallback, min, _formatPtr, IntPtr.Zero);
                    PeriodFrames = (int)min;
                    LowLatencyPeriod = true;
                    Finish();
                    return;
                }
            }
            catch (COMException ex) when (!AudClnt.IsDeviceGone(ex.HResult))
            {
                // Low-latency period not available on this device: use the standard one below.
            }
        }
        Initialize(AudClnt.StreamFlagsEventCallback | AudClnt.StreamFlagsNoPersist, 0);
        GetDevicePeriod(out long defPeriod, out _);
        PeriodFrames = (int)Math.Round(defPeriod / 1e7 * Format.SampleRate);
        Finish();
    }

    /// <summary>Starts a loopback capture of everything played to this output.</summary>
    public void InitLoopback()
    {
        try
        {
            Initialize(AudClnt.StreamFlagsLoopback | AudClnt.StreamFlagsEventCallback, 1_000_000);
        }
        catch (COMException ex) when (ex.HResult == AudClnt.E_BufferSizeError)
        {
            Initialize(AudClnt.StreamFlagsLoopback | AudClnt.StreamFlagsEventCallback, 0);
        }
        GetDevicePeriod(out long defPeriod, out _);
        PeriodFrames = (int)Math.Round(defPeriod / 1e7 * Format.SampleRate);
        if (_c3 is not null)
        {
            try
            {
                _c3.GetCurrentSharedModeEnginePeriod(out IntPtr f, out uint cur);
                if (f != IntPtr.Zero) Marshal.FreeCoTaskMem(f);
                if (cur > 0) PeriodFrames = (int)cur;
            }
            catch (COMException) { }
        }
        Finish();
    }

    /// <summary>
    /// Opens a silent output stream with the smallest engine period, which makes Windows process
    /// this endpoint in smaller chunks (less delay for the loopback capture) and keeps its audio
    /// running even when nothing is playing (so sound starts instantly, already lined up).
    /// </summary>
    public void InitKeepAlive()
    {
        if (_c3 is not null)
        {
            try
            {
                _c3.GetSharedModeEnginePeriod(_formatPtr, out uint def, out _, out uint min, out _);
                if (min > 0 && min < def)
                {
                    _c3.InitializeSharedAudioStream(AudClnt.StreamFlagsEventCallback, min, _formatPtr, IntPtr.Zero);
                    PeriodFrames = (int)min;
                    LowLatencyPeriod = true;
                    Finish();
                    return;
                }
            }
            catch (COMException ex) when (!AudClnt.IsDeviceGone(ex.HResult)) { }
        }
        Initialize(AudClnt.StreamFlagsEventCallback | AudClnt.StreamFlagsNoPersist, 0);
        GetDevicePeriod(out long defPeriod, out _);
        PeriodFrames = (int)Math.Round(defPeriod / 1e7 * Format.SampleRate);
        Finish();
    }

    private void Finish()
    {
        SetEventHandle(Event);
        GetBufferSize(out uint buf);
        BufferFrames = (int)buf;
        GetStreamLatency(out long lat);
        StreamLatencyMs = lat / 10_000.0;
    }

    public IAudioRenderClient GetRenderClient()
    {
        var iid = Native.IID_IAudioRenderClient;
        GetService(ref iid, out object s);
        return (IAudioRenderClient)s;
    }

    public IAudioCaptureClient GetCaptureClient()
    {
        var iid = Native.IID_IAudioCaptureClient;
        GetService(ref iid, out object s);
        return (IAudioCaptureClient)s;
    }

    public static double Now => Stopwatch.GetTimestamp() / (double)Stopwatch.Frequency;

    // --- Calls that go to whichever interface the device supports ---
    private void Initialize(uint flags, long duration)
    {
        if (_c3 is not null) _c3.Initialize(AudClnt.ShareModeShared, flags, duration, 0, _formatPtr, IntPtr.Zero);
        else _c1!.Initialize(AudClnt.ShareModeShared, flags, duration, 0, _formatPtr, IntPtr.Zero);
    }
    private void GetMixFormat(out IntPtr f) { if (_c3 is not null) _c3.GetMixFormat(out f); else _c1!.GetMixFormat(out f); }
    private void GetDevicePeriod(out long d, out long m) { if (_c3 is not null) _c3.GetDevicePeriod(out d, out m); else _c1!.GetDevicePeriod(out d, out m); }
    private void SetEventHandle(IntPtr h) { if (_c3 is not null) _c3.SetEventHandle(h); else _c1!.SetEventHandle(h); }
    private void GetBufferSize(out uint b) { if (_c3 is not null) _c3.GetBufferSize(out b); else _c1!.GetBufferSize(out b); }
    private void GetStreamLatency(out long l) { if (_c3 is not null) _c3.GetStreamLatency(out l); else _c1!.GetStreamLatency(out l); }
    private void GetService(ref Guid iid, out object s) { if (_c3 is not null) _c3.GetService(ref iid, out s); else _c1!.GetService(ref iid, out s); }
    public uint GetCurrentPadding() { uint p; if (_c3 is not null) _c3.GetCurrentPadding(out p); else _c1!.GetCurrentPadding(out p); return p; }
    public void Start() { if (_c3 is not null) _c3.Start(); else _c1!.Start(); }
    public void Stop() { try { if (_c3 is not null) _c3.Stop(); else _c1!.Stop(); } catch (COMException) { } }

    internal static unsafe SampleFormat ParseFormat(IntPtr p)
    {
        byte* b = (byte*)p;
        ushort tag = *(ushort*)(b + 0);
        int channels = *(ushort*)(b + 2);
        int rate = *(int*)(b + 4);
        int bits = *(ushort*)(b + 14);
        int valid = bits, mask = 0;
        bool isFloat = tag == 3;
        if (tag == 0xFFFE)
        {
            valid = *(ushort*)(b + 18);
            mask = *(int*)(b + 20);
            Guid sub = *(Guid*)(b + 24);
            isFloat = sub == new Guid("00000003-0000-0010-8000-00aa00389b71");
        }
        return new SampleFormat(rate, channels, bits, valid == 0 ? bits : valid, isFloat, mask);
    }

    public void Dispose()
    {
        Stop();
        if (_c3 is not null) Marshal.ReleaseComObject(_c3);
        if (_c1 is not null) Marshal.ReleaseComObject(_c1);
        Marshal.ReleaseComObject(_device);
        if (_formatPtr != IntPtr.Zero) { Marshal.FreeCoTaskMem(_formatPtr); _formatPtr = IntPtr.Zero; }
        if (Event != IntPtr.Zero) Native.CloseHandle(Event);
    }
}

/// <summary>Gives the current thread "Pro Audio" scheduling priority while it lives.</summary>
internal sealed class ProAudioThread : IDisposable
{
    private readonly IntPtr _handle;

    public ProAudioThread()
    {
        uint index = 0;
        _handle = Native.AvSetMmThreadCharacteristicsW("Pro Audio", ref index);
        if (_handle != IntPtr.Zero) Native.AvSetMmThreadPriority(_handle, 1 /* AVRT_PRIORITY_HIGH */);
    }

    public void Dispose()
    {
        if (_handle != IntPtr.Zero) Native.AvRevertMmThreadCharacteristics(_handle);
    }
}
