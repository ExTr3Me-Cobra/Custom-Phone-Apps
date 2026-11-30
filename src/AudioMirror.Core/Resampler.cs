namespace AudioMirror.Core;

/// <summary>
/// Variable-ratio resampler using a windowed-sinc filter (32 taps, 512 phases, linear
/// interpolation between phases). It handles both a fixed rate change (for example 48 kHz to
/// 44.1 kHz) and the tiny continuous speed changes used to cancel clock drift.
/// Adds only HalfTaps (16) input frames of delay.
/// </summary>
public sealed class Resampler
{
    public const int HalfTaps = 16;
    private const int Taps = HalfTaps * 2;
    private const int Phases = 512;

    private readonly int _channels;
    private readonly float[] _table; // (Phases + 1) rows of Taps coefficients
    private readonly float[] _coef = new float[Taps];
    private float[] _in;
    private int _frames;  // valid frames in _in
    private double _pos;  // input position (frames into _in) of the next output frame

    /// <param name="nominalStep">Input frames per output frame (input rate / output rate).</param>
    public Resampler(int channels, double nominalStep)
    {
        if (channels <= 0) throw new ArgumentOutOfRangeException(nameof(channels));
        if (nominalStep <= 0) throw new ArgumentOutOfRangeException(nameof(nominalStep));
        _channels = channels;
        NominalStep = nominalStep;
        Step = nominalStep;
        _table = BuildTable(Math.Min(1.0, 1.0 / nominalStep) * 0.97);
        _in = new float[channels * 4096];
        Reset();
    }

    public double NominalStep { get; }

    /// <summary>Current input frames per output frame (nominal step times the drift correction).</summary>
    public double Step { get; set; }

    /// <summary>Input frames held inside the resampler that have not been played yet.</summary>
    public double BufferedInputFrames => Math.Max(0, _frames - HalfTaps - _pos);

    /// <summary>Clears all audio (as if just created).</summary>
    public void Reset()
    {
        _frames = HalfTaps - 1;
        Array.Clear(_in, 0, _frames * _channels);
        _pos = HalfTaps - 1;
    }

    /// <summary>Input frames that must be pushed before <paramref name="outFrames"/> output frames can be made.</summary>
    public int InputFramesNeeded(int outFrames)
    {
        if (outFrames <= 0) return 0;
        long last = (long)Math.Floor(_pos + (outFrames - 1) * Step);
        long needed = last + HalfTaps + 1 - _frames;
        return needed > 0 ? (int)needed : 0;
    }

    public void Push(ReadOnlySpan<float> interleaved)
    {
        int frames = interleaved.Length / _channels;
        EnsureCapacity(_frames + frames);
        interleaved[..(frames * _channels)].CopyTo(_in.AsSpan(_frames * _channels));
        _frames += frames;
    }

    public void PushSilence(int frames)
    {
        EnsureCapacity(_frames + frames);
        _in.AsSpan(_frames * _channels, frames * _channels).Clear();
        _frames += frames;
    }

    /// <summary>Makes up to <paramref name="outFrames"/> frames; returns how many were made.</summary>
    public int Produce(Span<float> output, int outFrames)
    {
        int ch = _channels;
        int made = 0;
        while (made < outFrames)
        {
            int i0 = (int)Math.Floor(_pos);
            if (i0 + HalfTaps >= _frames) break;

            double fp = (_pos - i0) * Phases;
            int p = (int)fp;
            float t = (float)(fp - p);
            int r0 = p * Taps, r1 = r0 + Taps;
            for (int j = 0; j < Taps; j++)
                _coef[j] = _table[r0 + j] + (_table[r1 + j] - _table[r0 + j]) * t;

            int baseFrame = i0 - HalfTaps + 1;
            int o = made * ch;
            for (int c = 0; c < ch; c++)
            {
                float acc = 0;
                int idx = baseFrame * ch + c;
                for (int j = 0; j < Taps; j++, idx += ch)
                    acc += _in[idx] * _coef[j];
                output[o + c] = acc;
            }
            made++;
            _pos += Step;
        }
        Compact();
        return made;
    }

    private void Compact()
    {
        int drop = (int)Math.Floor(_pos) - (HalfTaps - 1);
        if (drop <= 0) return;
        drop = Math.Min(drop, _frames);
        int keep = _frames - drop;
        if (keep > 0) Array.Copy(_in, drop * _channels, _in, 0, keep * _channels);
        _frames = keep;
        _pos -= drop;
    }

    private void EnsureCapacity(int frames)
    {
        if (frames * _channels <= _in.Length) return;
        int newLen = _in.Length;
        while (newLen < frames * _channels) newLen *= 2;
        Array.Resize(ref _in, newLen);
    }

    private static float[] BuildTable(double cutoff)
    {
        var table = new float[(Phases + 1) * Taps];
        for (int p = 0; p <= Phases; p++)
        {
            double f = (double)p / Phases;
            double sum = 0;
            var row = new double[Taps];
            for (int j = 0; j < Taps; j++)
            {
                int k = j - HalfTaps + 1;      // sample offset from floor(position)
                double x = k - f;              // distance from the output position
                double w = Kaiser(x / HalfTaps, 8.0);
                double s = x == 0 ? 1.0 : Math.Sin(Math.PI * cutoff * x) / (Math.PI * cutoff * x);
                row[j] = cutoff * s * w;
                sum += row[j];
            }
            for (int j = 0; j < Taps; j++)
                table[p * Taps + j] = (float)(row[j] / sum);
        }
        return table;
    }

    private static double Kaiser(double x, double beta)
    {
        if (x <= -1 || x >= 1) return 0;
        return BesselI0(beta * Math.Sqrt(1 - x * x)) / BesselI0(beta);
    }

    private static double BesselI0(double x)
    {
        double sum = 1, term = 1, half = x / 2;
        for (int k = 1; k < 50; k++)
        {
            term *= half / k;
            double t2 = term * term;
            sum += t2;
            if (t2 < sum * 1e-17) break;
        }
        return sum;
    }
}
