using System;
using System.Runtime.InteropServices;
using System.Threading;
using AudioMirror.Core;

namespace AudioMirror.Audio;

/// <summary>Plays the mirrored audio on one output device, on its own high-priority thread.</summary>
public sealed class OutputRenderer : IDisposable
{
    private readonly SharedTiming _timing;
    private readonly int _inChannels;
    private readonly Thread _thread;
    private readonly ManualResetEventSlim _opened = new();
    private volatile bool _stop;
    private IntPtr _wakeEvent;
    private Exception? _openError;

    public OutputRenderer(string deviceId, SharedTiming timing, int inChannels)
    {
        DeviceId = deviceId;
        _timing = timing;
        _inChannels = inChannels;
        _thread = new Thread(Run) { IsBackground = true, Name = "Audio Mirror output", Priority = ThreadPriority.Highest };
        _thread.SetApartmentState(ApartmentState.MTA);
    }

    public string DeviceId { get; }

    /// <summary>Set once the stream is open.</summary>
    public OutputPipeline? Pipeline { get; private set; }

    public SampleFormat? Format { get; private set; }
    public double WindowsLatencyMs { get; private set; }
    public bool LowLatencyPeriod { get; private set; }

    /// <summary>True after the stream stopped because the device went away (or failed).</summary>
    public bool Ended { get; private set; }
    public string? EndReason { get; private set; }

    /// <summary>Raised on the render thread when the stream ends by itself.</summary>
    public event Action<OutputRenderer>? EndedUnexpectedly;

    /// <summary>Opens the device and starts playing. Throws if the device cannot be opened.</summary>
    public void Start(Action<OutputPipeline> configure)
    {
        _configure = configure;
        _thread.Start();
        _opened.Wait();
        if (_openError is not null) throw _openError;
    }

    private Action<OutputPipeline>? _configure;

    private unsafe void Run()
    {
        WasapiClient? client = null;
        IAudioRenderClient? render = null;
        try
        {
            try
            {
                client = WasapiClient.Open(DeviceId);
                if (!client.Format.IsSupported)
                    throw new NotSupportedException($"Unsupported output format ({client.Format}).");
                client.InitRender();
                render = client.GetRenderClient();
                Format = client.Format;
                LowLatencyPeriod = client.LowLatencyPeriod;

                // Keep the device's own buffer at two periods: enough to never run dry, no more.
                int period = Math.Max(16, client.PeriodFrames);
                int maxPadding = Math.Min(client.BufferFrames, period * 2);
                WindowsLatencyMs = client.StreamLatencyMs + maxPadding * 1000.0 / client.Format.SampleRate;

                var pipe = new OutputPipeline(_timing, _inChannels, client.Format.Channels, client.Format.SampleRate, period);
                _configure?.Invoke(pipe);
                Pipeline = pipe;
                _wakeEvent = client.Event;
                _maxPadding = maxPadding;
                _client = client;
                _render = render;
            }
            catch (Exception ex)
            {
                _openError = ex;
                _opened.Set();
                return;
            }

            using var mmcss = new ProAudioThread();
            var mixBuf = new float[Math.Max(_maxPadding, 64) * client.Format.Channels];

            // Start with the device buffer full of silence so the first period cannot glitch.
            WriteFrames(Math.Min(_maxPadding, client.BufferFrames), mixBuf, silent: true);
            client.Start();
            _opened.Set();

            while (!_stop)
            {
                uint w = Native.WaitForSingleObject(client.Event, 200);
                if (_stop) break;
                if (w != Native.WAIT_OBJECT_0 && w != Native.WAIT_TIMEOUT) break;

                int padding = (int)client.GetCurrentPadding();
                int frames = _maxPadding - padding;
                if (frames <= 0) continue;
                WriteFrames(frames, mixBuf, silent: false);
            }
        }
        catch (Exception ex)
        {
            EndReason = ex is COMException c && AudClnt.IsDeviceGone(c.HResult) ? "disconnected" : ex.Message;
            Ended = true;
            if (!_stop) EndedUnexpectedly?.Invoke(this);
        }
        finally
        {
            if (render is not null) Marshal.ReleaseComObject(render);
            client?.Dispose();
            _opened.Set();
        }
    }

    private int _maxPadding;
    private WasapiClient? _client;
    private IAudioRenderClient? _render;

    private unsafe void WriteFrames(int frames, float[] mixBuf, bool silent)
    {
        var client = _client!;
        var fmt = client.Format;
        if (mixBuf.Length < frames * fmt.Channels) frames = mixBuf.Length / fmt.Channels;
        _render!.GetBuffer((uint)frames, out IntPtr data);
        if (silent)
        {
            _render.ReleaseBuffer((uint)frames, AudClnt.BufferFlagsSilent);
            return;
        }
        Pipeline!.Render(mixBuf, frames, WasapiClient.Now);
        SampleConverter.FromFloat(fmt, mixBuf, (byte*)data, frames);
        _render.ReleaseBuffer((uint)frames, 0);
    }

    public void Dispose()
    {
        _stop = true;
        if (_wakeEvent != IntPtr.Zero && _thread.IsAlive) Native.SetEvent(_wakeEvent);
        if (_thread.IsAlive && Thread.CurrentThread != _thread) _thread.Join(2000);
        _opened.Dispose();
    }
}

/// <summary>
/// Records everything played to the Audio Mirror output (WASAPI loopback) and hands each packet
/// to the outputs the moment it arrives.
/// </summary>
public sealed class MirrorCapture : IDisposable
{
    private readonly string _deviceId;
    private readonly Thread _thread;
    private readonly ManualResetEventSlim _opened = new();
    private volatile bool _stop;
    private Exception? _openError;
    private IntPtr _wakeEvent;
    private WasapiClient? _keepAlive;

    /// <summary>Outputs to feed. Replaced as a whole (never changed in place) so no locking is needed.</summary>
    private volatile OutputPipeline[] _targets = Array.Empty<OutputPipeline>();

    public MirrorCapture(string deviceId)
    {
        _deviceId = deviceId;
        _thread = new Thread(Run) { IsBackground = true, Name = "Audio Mirror capture", Priority = ThreadPriority.Highest };
        _thread.SetApartmentState(ApartmentState.MTA);
    }

    public SampleFormat? Format { get; private set; }
    public SharedTiming? Timing { get; private set; }
    public int PeriodFrames { get; private set; }
    public bool LowLatencyPeriod { get; private set; }
    public bool Ended { get; private set; }
    public string? EndReason { get; private set; }
    public event Action<MirrorCapture>? EndedUnexpectedly;

    public void SetTargets(OutputPipeline[] targets) => _targets = targets;

    public void Start(double marginMs)
    {
        _marginMs = marginMs;
        _thread.Start();
        _opened.Wait();
        if (_openError is not null) throw _openError;
    }

    private double _marginMs;

    private unsafe void Run()
    {
        WasapiClient? client = null;
        IAudioCaptureClient? capture = null;
        try
        {
            try
            {
                // A silent stream that keeps the Audio Mirror device running at its smallest period.
                try
                {
                    _keepAlive = WasapiClient.Open(_deviceId);
                    _keepAlive.InitKeepAlive();
                    LowLatencyPeriod = _keepAlive.LowLatencyPeriod;
                    var kr = _keepAlive.GetRenderClient();
                    _keepAliveRender = kr;
                    kr.GetBuffer((uint)_keepAlive.BufferFrames, out _);
                    kr.ReleaseBuffer((uint)_keepAlive.BufferFrames, AudClnt.BufferFlagsSilent);
                    _keepAlive.Start();
                }
                catch (COMException)
                {
                    _keepAlive?.Dispose();
                    _keepAlive = null;
                }

                client = WasapiClient.Open(_deviceId);
                if (!client.Format.IsSupported)
                    throw new NotSupportedException($"Unsupported Audio Mirror format ({client.Format}).");
                client.InitLoopback();
                capture = client.GetCaptureClient();
                Format = client.Format;
                PeriodFrames = client.PeriodFrames;
                Timing = new SharedTiming(client.Format.SampleRate, _marginMs)
                {
                    CaptureChunkFrames = Math.Max(1, client.PeriodFrames),
                };
                _wakeEvent = client.Event;
                client.Start();
            }
            catch (Exception ex)
            {
                _openError = ex;
                _opened.Set();
                return;
            }
            _opened.Set();

            using var mmcss = new ProAudioThread();
            var fmt = client.Format;
            var timing = Timing!;
            var buf = new float[fmt.SampleRate * fmt.Channels]; // up to 1 s per packet
            double lastPacket = WasapiClient.Now;
            int largestRecent = 0;
            double largestSince = lastPacket;
            uint waitMs = (uint)Math.Clamp(PeriodFrames * 1000 / fmt.SampleRate / 2, 1, 5);

            while (!_stop)
            {
                // Waits for the next packet; the short timeout also covers systems where
                // loopback events are not signalled.
                Native.WaitForSingleObject(client.Event, waitMs);
                if (_stop) break;
                KeepAliveFeed();

                while (true)
                {
                    capture.GetNextPacketSize(out uint next);
                    if (next == 0) break;
                    int hr = capture.GetBuffer(out IntPtr data, out uint frames, out uint flags, out _, out _);
                    if (hr < 0) Marshal.ThrowExceptionForHR(hr);
                    if (hr != 0) break; // AUDCLNT_S_BUFFER_EMPTY: nothing was handed out
                    if (frames == 0) { capture.ReleaseBuffer(0); break; }

                    int n = (int)Math.Min(frames, (uint)(buf.Length / fmt.Channels));
                    var span = buf.AsSpan(0, n * fmt.Channels);
                    if ((flags & AudClnt.BufferFlagsSilent) != 0) span.Clear();
                    else SampleConverter.ToFloat(fmt, (byte*)data, span, n);
                    capture.ReleaseBuffer(frames);

                    double now = WasapiClient.Now;
                    foreach (var t in _targets) t.Write(span, now);

                    lastPacket = now;
                    timing.SourceActive = true;
                    // Track the largest packet over the last few seconds (sets the minimum buffering).
                    if (n > largestRecent) { largestRecent = n; timing.CaptureChunkFrames = Math.Max(timing.CaptureChunkFrames, n); }
                    if (now - largestSince > 5)
                    {
                        timing.CaptureChunkFrames = Math.Max(largestRecent, PeriodFrames);
                        largestRecent = 0;
                        largestSince = now;
                    }
                }

                if (WasapiClient.Now - lastPacket > 0.1) timing.SourceActive = false;
            }
        }
        catch (Exception ex)
        {
            EndReason = ex is COMException c && AudClnt.IsDeviceGone(c.HResult) ? "disconnected" : ex.Message;
            Ended = true;
            if (!_stop) EndedUnexpectedly?.Invoke(this);
        }
        finally
        {
            if (capture is not null) Marshal.ReleaseComObject(capture);
            client?.Dispose();
            if (_keepAliveRender is not null) { try { Marshal.ReleaseComObject(_keepAliveRender); } catch { } }
            _keepAlive?.Dispose();
            _opened.Set();
        }
    }

    private IAudioRenderClient? _keepAliveRender;

    private void KeepAliveFeed()
    {
        var k = _keepAlive;
        var r = _keepAliveRender;
        if (k is null || r is null) return;
        try
        {
            int free = k.BufferFrames - (int)k.GetCurrentPadding();
            if (free <= 0) return;
            r.GetBuffer((uint)free, out _);
            r.ReleaseBuffer((uint)free, AudClnt.BufferFlagsSilent);
        }
        catch (COMException)
        {
            // The keep-alive stream is only a helper; losing it is not an error.
            _keepAliveRender = null;
        }
    }

    public void Dispose()
    {
        _stop = true;
        if (_wakeEvent != IntPtr.Zero && _thread.IsAlive) Native.SetEvent(_wakeEvent);
        if (_thread.IsAlive && Thread.CurrentThread != _thread) _thread.Join(2000);
        _opened.Dispose();
    }
}
