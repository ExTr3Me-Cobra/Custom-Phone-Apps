namespace AudioMirror.Core;

/// <summary>
/// Everything between the Audio Mirror capture and one output device: a buffer, the added delay,
/// drift correction, sample-rate conversion, channel mapping and volume.
/// The capture thread calls <see cref="Write"/>; the output's render thread calls <see cref="Render"/>.
/// </summary>
public sealed class OutputPipeline
{
    private readonly FrameRing _ring;
    private readonly Resampler _resampler;
    private readonly ChannelMapper _mapper;
    private readonly DriftController _drift = new();
    private readonly SharedTiming _timing;
    private float[] _pull = new float[4096];
    private float[] _mid = new float[4096];

    private int _requestedDelayFrames;
    private int _appliedDelayFrames;
    private float _gain = 1f;
    private bool _playing;
    private long _underruns;
    private long _lastWriteTimeBits = BitConverter.DoubleToInt64Bits(double.NaN);
    private double _lastRenderTime = double.NaN;
    private long _resyncs;

    public OutputPipeline(SharedTiming timing, int inChannels, int outChannels, int outSampleRate,
        int renderChunkFrames)
    {
        _timing = timing;
        InChannels = inChannels;
        OutChannels = outChannels;
        OutSampleRate = outSampleRate;
        RenderChunkFrames = Math.Max(1, renderChunkFrames);
        _ring = new FrameRing(inChannels, timing.InputSampleRate * 4); // 4 s: room for the largest delay
        _resampler = new Resampler(inChannels, (double)timing.InputSampleRate / outSampleRate);
        _mapper = new ChannelMapper(inChannels, outChannels);
    }

    public int InChannels { get; }
    public int OutChannels { get; }
    public int OutSampleRate { get; }

    /// <summary>Output frames the device asks for at a time (its period).</summary>
    public int RenderChunkFrames { get; }

    /// <summary>Largest delay that can be added, in milliseconds.</summary>
    public const double MaxDelayMs = 2000;

    public long Underruns => Interlocked.Read(ref _underruns);
    public long Resyncs => Interlocked.Read(ref _resyncs);
    public bool Playing => Volatile.Read(ref _playing);
    public double DriftPpm => _drift.LearnedDrift * 1e6;

    /// <summary>Added delay (milliseconds). Applied on the next render pass.</summary>
    public double DelayMs
    {
        get => _timing.FramesToMs(Volatile.Read(ref _requestedDelayFrames));
        set => Volatile.Write(ref _requestedDelayFrames,
            _timing.MsToFrames(Math.Clamp(value, 0, MaxDelayMs)));
    }

    public float Gain
    {
        get => Volatile.Read(ref _gain);
        set => Volatile.Write(ref _gain, Math.Clamp(value, 0f, 2f));
    }

    /// <summary>Frames the buffer aims to hold, without the added delay (input frames).</summary>
    public int BaseTargetFrames
    {
        get
        {
            int renderIn = (int)Math.Ceiling(RenderChunkFrames * _resampler.NominalStep);
            return renderIn + _timing.CaptureChunkFrames + _timing.MarginFrames;
        }
    }

    /// <summary>Delay this output adds on top of the devices themselves (milliseconds), excluding the chosen offset.</summary>
    public double BaseLatencyMs => _timing.FramesToMs(BaseTargetFrames);

    /// <summary>Capture thread only. <paramref name="nowSeconds"/> is a steady clock (QPC) in seconds.</summary>
    public void Write(ReadOnlySpan<float> interleavedInput, double nowSeconds)
    {
        _ring.Write(interleavedInput);
        Volatile.Write(ref _lastWriteTimeBits, BitConverter.DoubleToInt64Bits(nowSeconds));
    }

    /// <summary>
    /// Buffered frames as a smooth level. Audio arrives in bursts (one engine period at a time), so
    /// the raw count jumps up and then drains; adding the frames that have "arrived" in real time
    /// since the last burst gives a level that does not depend on when it is looked at. Without
    /// this, the slow beat between the two devices' timing would pull the delay around by several
    /// milliseconds.
    /// </summary>
    private double SmoothFill(double now)
    {
        double fill = _ring.Count + _resampler.BufferedInputFrames;
        double last = BitConverter.Int64BitsToDouble(Volatile.Read(ref _lastWriteTimeBits));
        if (!double.IsNaN(last))
        {
            double since = Math.Clamp(now - last, 0, (double)_timing.CaptureChunkFrames / _timing.InputSampleRate);
            fill += since * _timing.InputSampleRate;
        }
        return fill;
    }

    /// <summary>
    /// Render thread only. Fills <paramref name="output"/> with <paramref name="frames"/> frames of
    /// interleaved float audio in the output's channel layout. Returns true if real audio was made,
    /// false if it had to play silence (priming or an underrun).
    /// <paramref name="nowSeconds"/> is the same steady clock as used for <see cref="Write"/>.
    /// </summary>
    public bool Render(Span<float> output, int frames, double nowSeconds)
    {
        double dtSeconds = double.IsNaN(_lastRenderTime) ? 0.01 : Math.Clamp(nowSeconds - _lastRenderTime, 0, 1);
        _lastRenderTime = nowSeconds;
        int oc = OutChannels, ic = InChannels;
        output[..(frames * oc)].Clear();

        ApplyDelayChange();

        int target = BaseTargetFrames + _appliedDelayFrames;
        double fill = SmoothFill(nowSeconds);

        if (!_playing)
        {
            if (fill < target) return false;
            Volatile.Write(ref _playing, true);
            _drift.Reset(keepLearnedDrift: true);
        }

        // Far too much buffered (for example the device stalled): jump back to the target.
        int tooMuch = Math.Max(_timing.MsToFrames(60), _timing.CaptureChunkFrames * 3);
        if (fill > target + tooMuch)
        {
            int skipped = _ring.Skip((int)(fill - target));
            fill -= skipped;
            _drift.Reset(keepLearnedDrift: true);
            Interlocked.Increment(ref _resyncs);
        }

        double rate = _timing.InputSampleRate;
        double adjust = _drift.Update(fill / rate, target / rate, dtSeconds);
        _resampler.Step = _resampler.NominalStep * (1 + adjust);

        int need = _resampler.InputFramesNeeded(frames);
        if (need > 0)
        {
            EnsureLength(ref _pull, need * ic);
            int got = _ring.Read(_pull, need);
            _resampler.Push(_pull.AsSpan(0, got * ic));
        }

        EnsureLength(ref _mid, frames * ic);
        int made = _resampler.Produce(_mid, frames);
        _mapper.Map(_mid, output, made, Gain);

        if (made < frames)
        {
            // Ran dry. Wait until the buffer is back at its target so the delay stays exact.
            Volatile.Write(ref _playing, false);
            _resampler.Reset();
            if (_timing.SourceActive) Interlocked.Increment(ref _underruns);
            return made > 0;
        }
        return true;
    }

    private void ApplyDelayChange()
    {
        int requested = Volatile.Read(ref _requestedDelayFrames);
        int diff = requested - _appliedDelayFrames;
        if (diff == 0) return;
        if (diff > 0)
        {
            _resampler.PushSilence(diff);
            _drift.Shift((double)diff / _timing.InputSampleRate);
        }
        else
        {
            int skipped = _ring.Skip(-diff);
            _drift.Shift(-(double)skipped / _timing.InputSampleRate);
        }
        _appliedDelayFrames = requested;
    }

    private static void EnsureLength(ref float[] a, int len)
    {
        if (a.Length < len) a = new float[Math.Max(len, a.Length * 2)];
    }
}
