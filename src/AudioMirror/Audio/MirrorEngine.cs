using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using AudioMirror.Core;

namespace AudioMirror.Audio;

public enum MirrorState { NeedsSetup, Starting, Running, VirtualDeviceMissing, Error }

public enum OutputState { Playing, Idle, Connecting, Waiting, Failed }

public sealed record OutputStatus(
    string Id,
    string Name,
    ConnectionKind Kind,
    OutputState State,
    string? Detail,
    double DelayMs,
    double AppliedDelayMs,
    bool IsFastest,
    double EstimatedLatencyMs,
    long Underruns,
    double DriftPpm,
    double Volume);

public sealed record EngineStatus(
    MirrorState State,
    string Message,
    IReadOnlyList<OutputStatus> Outputs,
    double AddedLatencyMs,
    bool GroupAdjusted,
    string? FastestId);

/// <summary>
/// Runs Audio Mirror: captures the Audio Mirror output and plays it on every chosen output,
/// reconnecting outputs automatically when they come back. All work happens on one engine thread;
/// the public methods only queue requests, so they are safe to call from the UI.
/// </summary>
public sealed class MirrorEngine : IDisposable
{
    private readonly AppSettings _settings;
    private readonly Action _save;
    private readonly OffsetBook _book;
    private readonly BlockingCollection<Action> _queue = new();
    private readonly Thread _thread;
    private readonly Dictionary<string, OutputRenderer> _renderers = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, EndpointInfo> _info = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, (DateTime next, string reason)> _retry = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, double> _windowsLatency = new(StringComparer.OrdinalIgnoreCase);
    private MirrorCapture? _capture;
    private DateTime _captureRetry = DateTime.MinValue;
    private string _captureError = "";
    private DeviceWatcher? _watcher;
    private bool _dirty;
    private long _lastUnderruns;
    private volatile bool _disposed;

    public MirrorEngine(AppSettings settings, Action save)
    {
        _settings = settings;
        _save = save;
        _book = new OffsetBook(settings.Groups);
        _thread = new Thread(Loop) { IsBackground = true, Name = "Audio Mirror engine" };
        _thread.SetApartmentState(ApartmentState.MTA);
    }

    /// <summary>Raised on the engine thread whenever anything changes.</summary>
    public event Action<EngineStatus>? StatusChanged;

    public EngineStatus? LastStatus { get; private set; }

    public void Start() => _thread.Start();

    // ----- Requests from the UI -----

    public void SetOutputs(IReadOnlyList<string> outputs) => Post(() =>
    {
        _settings.Outputs = outputs.Where(o => !IsVirtual(o))
            .Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        foreach (var id in _settings.Outputs) _retry.Remove(id);
        _dirty = true;
        Reconcile();
    });

    public void SetDelay(string deviceId, double ms) => Post(() =>
    {
        if (_settings.Outputs.Count < 2) return;
        _book.SetDelay(_settings.Outputs, deviceId, ms);
        _dirty = true;
        ApplyDelays();
        Publish();
    });

    /// <summary>Forgets the delays chosen for the current pair or group and starts again from the guess.</summary>
    public void ResetDelays() => Post(() =>
    {
        _settings.Groups.Remove(OffsetBook.KeyFor(_settings.Outputs));
        _dirty = true;
        ApplyDelays();
        Publish();
    });

    public void SetVolume(string deviceId, double volume) => Post(() =>
    {
        _settings.Volume[deviceId] = Math.Clamp(volume, 0, 1);
        _dirty = true;
        ApplyDelays();
        Publish();
    });

    public void SetVirtualDevice(string? deviceId) => Post(() =>
    {
        _settings.VirtualDeviceId = deviceId;
        _settings.Outputs.RemoveAll(o => string.Equals(o, deviceId, StringComparison.OrdinalIgnoreCase));
        _dirty = true;
        StopCapture();
        _captureRetry = DateTime.MinValue;
        Reconcile();
    });

    /// <summary>Runs <paramref name="work"/> on the engine thread (for device lists etc.).</summary>
    public void Invoke(Action work) => Post(work);

    public void Refresh() => Post(Reconcile);

    private void Post(Action a)
    {
        if (_disposed) return;
        try { _queue.Add(a); }
        catch (InvalidOperationException) { } // shutting down
    }

    // ----- Engine thread -----

    private void Loop()
    {
        try { _watcher = new DeviceWatcher(OnDeviceChanged); }
        catch (Exception) { /* without notifications the 1-second check still reconnects devices */ }

        Reconcile();
        var lastTick = DateTime.UtcNow;
        while (!_disposed)
        {
            if (_queue.TryTake(out var work, 250))
            {
                try { work(); }
                catch (Exception ex) { _captureError = ex.Message; }
            }
            if ((DateTime.UtcNow - lastTick).TotalMilliseconds >= 1000)
            {
                lastTick = DateTime.UtcNow;
                try { Tick(); } catch (Exception ex) { _captureError = ex.Message; }
            }
        }
        StopAll();
        _watcher?.Dispose();
        if (_dirty) _save();
    }

    private void OnDeviceChanged(string deviceId) => Post(() =>
    {
        _info.Remove(deviceId);
        _retry.Remove(deviceId);
        if (string.Equals(deviceId, _settings.VirtualDeviceId, StringComparison.OrdinalIgnoreCase))
            _captureRetry = DateTime.MinValue;
        Reconcile();
    });

    private void Tick()
    {
        // A real dropout (not just silence) somewhere: give every output 1 ms more margin, the same
        // for all so they stay lined up. Saved, so the next start uses the margin this PC needs.
        long underruns = _renderers.Values.Sum(r => r.Pipeline?.Underruns ?? 0);
        if (underruns > _lastUnderruns && _capture?.Timing is { } timing && _settings.SafetyMarginMs < 30)
        {
            _settings.SafetyMarginMs = Math.Min(30, _settings.SafetyMarginMs + 1);
            timing.MarginFrames = timing.MsToFrames(_settings.SafetyMarginMs);
            _dirty = true;
        }
        _lastUnderruns = underruns;

        Reconcile();
        if (_dirty)
        {
            _dirty = false;
            try { _save(); } catch (Exception) { _dirty = true; }
        }
    }

    private bool IsVirtual(string id) =>
        string.Equals(id, _settings.VirtualDeviceId, StringComparison.OrdinalIgnoreCase);

    private EndpointInfo? Info(string id)
    {
        if (_info.TryGetValue(id, out var i)) return i;
        i = Devices.Find(id);
        if (i is not null)
        {
            _info[id] = i;
            if (i.IsActive) _settings.KnownNames[id] = i.ShortName;
        }
        return i;
    }

    private void Reconcile()
    {
        if (string.IsNullOrEmpty(_settings.VirtualDeviceId))
        {
            StopAll();
            Publish(MirrorState.NeedsSetup, "Choose the virtual output to use as Audio Mirror.");
            return;
        }

        // 1. The capture of the Audio Mirror output.
        if (_capture is { Ended: true }) StopCapture();
        if (_capture is null)
        {
            if (DateTime.UtcNow < _captureRetry)
            {
                Publish(MirrorState.VirtualDeviceMissing, _captureError);
                return;
            }
            var vi = Info(_settings.VirtualDeviceId);
            if (vi is null || !vi.IsActive)
            {
                _captureError = "The Audio Mirror output is missing or disabled. Check that the virtual audio driver is installed and enabled.";
                _captureRetry = DateTime.UtcNow.AddSeconds(3);
                _info.Remove(_settings.VirtualDeviceId);
                Publish(MirrorState.VirtualDeviceMissing, _captureError);
                return;
            }
            var cap = new MirrorCapture(_settings.VirtualDeviceId);
            try
            {
                cap.Start(_settings.SafetyMarginMs);
                cap.EndedUnexpectedly += _ => Post(Reconcile);
                _capture = cap;
                _captureError = "";
            }
            catch (Exception ex)
            {
                cap.Dispose();
                _captureError = "Could not start Audio Mirror: " + ex.Message;
                _captureRetry = DateTime.UtcNow.AddSeconds(3);
                Publish(MirrorState.Error, _captureError);
                return;
            }
        }

        // 2. The outputs.
        var wanted = new HashSet<string>(_settings.Outputs, StringComparer.OrdinalIgnoreCase);
        foreach (var id in _renderers.Keys.ToList())
        {
            var r = _renderers[id];
            if (!wanted.Contains(id) || r.Ended)
            {
                if (r.Ended) _retry[id] = (DateTime.UtcNow.AddSeconds(1), r.EndReason ?? "disconnected");
                r.Dispose();
                _renderers.Remove(id);
                _info.Remove(id);
            }
        }

        var timing = _capture.Timing!;
        int inChannels = _capture.Format!.Channels;
        foreach (var id in _settings.Outputs)
        {
            if (_renderers.ContainsKey(id)) continue;
            if (_retry.TryGetValue(id, out var rt) && DateTime.UtcNow < rt.next) continue;
            var info = Info(id);
            if (info is null || !info.IsActive)
            {
                _info.Remove(id); // look again next time
                _retry[id] = (DateTime.UtcNow.AddSeconds(1), "not connected");
                continue;
            }
            var r = new OutputRenderer(id, timing, inChannels);
            try
            {
                var startDelays = EffectiveDelays();
                r.Start(p =>
                {
                    p.Gain = (float)VolumeOf(id);
                    p.DelayMs = startDelays.TryGetValue(id, out var d) ? d : 0;
                });
                if (r.Ended) throw new InvalidOperationException(r.EndReason ?? "stopped");
                r.EndedUnexpectedly += _ => Post(Reconcile);
                _renderers[id] = r;
                _windowsLatency[id] = r.WindowsLatencyMs;
                _retry.Remove(id);
            }
            catch (Exception ex)
            {
                r.Dispose();
                _retry[id] = (DateTime.UtcNow.AddSeconds(3), ex.Message);
            }
        }

        _capture.SetTargets(_renderers.Values.Where(r => r.Pipeline is not null).Select(r => r.Pipeline!).ToArray());
        ApplyDelays();
        Publish(MirrorState.Running, _renderers.Count == 0 && _settings.Outputs.Count > 0
            ? "Waiting for the outputs to connect…" : "");
    }

    private double VolumeOf(string id) => _settings.Volume.TryGetValue(id, out var v) ? v : 1.0;

    private double? EstimateMs(string id)
    {
        var info = Info(id);
        if (info is null) return null;
        double win = _windowsLatency.TryGetValue(id, out var w) ? w : 20;
        return LatencyEstimate.EstimateMs(info.Kind, win);
    }

    private GroupProfile? CurrentProfile() =>
        _settings.Outputs.Count >= 2 ? _book.GetOrCreate(_settings.Outputs, EstimateMs) : null;

    /// <summary>
    /// Delays for every chosen output. They are worked out over all chosen outputs, connected or
    /// not, so when one headset drops out the others carry on exactly as they were (no skip or gap),
    /// and the returning headset slots straight back in, lined up.
    /// </summary>
    private Dictionary<string, double> EffectiveDelays()
    {
        var profile = CurrentProfile();
        return profile is null
            ? new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase)
            : OffsetBook.EffectiveDelays(profile, _settings.Outputs);
    }

    private void ApplyDelays()
    {
        var eff = EffectiveDelays();
        foreach (var (id, r) in _renderers)
        {
            if (r.Pipeline is null) continue;
            r.Pipeline.DelayMs = eff.TryGetValue(id, out var d) ? d : 0;
            r.Pipeline.Gain = (float)VolumeOf(id);
        }
    }

    private void Publish(MirrorState? state = null, string? message = null)
    {
        state ??= LastStatus?.State ?? MirrorState.Starting;
        message ??= LastStatus?.Message ?? "";
        var profile = CurrentProfile();
        var eff = EffectiveDelays();
        string? fastest = profile is null ? null : OffsetBook.Fastest(profile, _settings.Outputs);

        var outs = new List<OutputStatus>();
        foreach (var id in _settings.Outputs)
        {
            _info.TryGetValue(id, out var info);
            string name = info?.ShortName ?? (_settings.KnownNames.TryGetValue(id, out var n) ? n : "Unknown output");
            _renderers.TryGetValue(id, out var r);
            OutputState st;
            string? detail = null;
            if (r?.Pipeline is { } p)
                st = !(_capture?.Timing?.SourceActive ?? false) ? OutputState.Idle
                    : p.Playing ? OutputState.Playing : OutputState.Connecting;
            else if (_retry.TryGetValue(id, out var rt) && rt.reason != "not connected" && rt.reason != "disconnected")
            {
                st = OutputState.Failed;
                detail = rt.reason;
            }
            else st = OutputState.Waiting;

            outs.Add(new OutputStatus(
                id, name, info?.Kind ?? ConnectionKind.Unknown, st, detail,
                profile is null ? 0 : OffsetBook.DelayOf(profile, id),
                eff.TryGetValue(id, out var e) ? e : 0,
                string.Equals(fastest, id, StringComparison.OrdinalIgnoreCase),
                EstimateMs(id) ?? 0,
                r?.Pipeline?.Underruns ?? 0,
                r?.Pipeline?.DriftPpm ?? 0,
                VolumeOf(id)));
        }

        double added = _renderers.Values.Where(r => r.Pipeline is not null)
            .Select(r => r.Pipeline!.BaseLatencyMs + r.WindowsLatencyMs).DefaultIfEmpty(0).Min();
        var status = new EngineStatus(state.Value, message, outs, added, profile?.Adjusted ?? false, fastest);
        LastStatus = status;
        try { StatusChanged?.Invoke(status); } catch (Exception) { }
    }

    private void StopCapture()
    {
        // Every output depends on the capture's timing, so they restart with it.
        foreach (var r in _renderers.Values) r.Dispose();
        _renderers.Clear();
        _capture?.Dispose();
        _capture = null;
    }

    private void StopAll() => StopCapture();

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _queue.CompleteAdding();
        if (_thread.IsAlive) _thread.Join(3000);
    }
}
