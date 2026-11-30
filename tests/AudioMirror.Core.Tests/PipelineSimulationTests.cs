using AudioMirror.Core;
using Xunit;
using Xunit.Abstractions;

namespace AudioMirror.Core.Tests;

/// <summary>
/// Simulates Audio Mirror feeding headsets whose clocks run slightly fast or slow, and checks that
/// each headset's delay stays constant, so one offset setting keeps them lined up.
/// </summary>
public class PipelineSimulationTests
{
    private readonly ITestOutputHelper _log;
    public PipelineSimulationTests(ITestOutputHelper log) => _log = log;

    private sealed class SimOutput
    {
        public required OutputPipeline Pipe;
        public required double Ppm;
        public required int Rate;
        public required int Period;
        public double NextTime;
        public readonly List<(double time, double latency)> Latency = new();
        public long UnderrunsAtWarmup = -1;
    }

    private const double SignalHz = 2; // stereo: left = sin, right = cos, so the phase gives the time
    private const int InRate = 48000;

    private static List<SimOutput> Run(double seconds, params (double ppm, int rate, int period, double delayMs)[] outs)
    {
        var timing = new SharedTiming(InRate, marginMs: 2) { SourceActive = true };
        var sims = outs.Select(o => new SimOutput
        {
            Pipe = new OutputPipeline(timing, 2, 2, o.rate, o.period) { DelayMs = o.delayMs },
            Ppm = o.ppm, Rate = o.rate, Period = o.period,
        }).ToList();

        const int captureChunk = 480; // 10 ms packets, like the Windows audio engine
        timing.CaptureChunkFrames = captureChunk;
        long inIndex = 0;
        double nextCapture = captureChunk / (double)InRate;
        var chunk = new float[captureChunk * 2];
        var outBuf = new float[8192];
        double warmup = 20;

        while (true)
        {
            var nextOut = sims.MinBy(s => s.NextTime)!;
            double now = Math.Min(nextCapture, nextOut.NextTime);
            if (now > seconds) break;

            if (nextCapture <= nextOut.NextTime)
            {
                for (int i = 0; i < captureChunk; i++, inIndex++)
                {
                    double ph = 2 * Math.PI * SignalHz * inIndex / InRate;
                    chunk[2 * i] = (float)Math.Sin(ph);
                    chunk[2 * i + 1] = (float)Math.Cos(ph);
                }
                foreach (var s in sims) s.Pipe.Write(chunk, nextCapture);
                nextCapture += captureChunk / (double)InRate;
                continue;
            }

            var o = nextOut;
            double dt = o.Period / (o.Rate * (1 + o.Ppm * 1e-6));
            bool real = o.Pipe.Render(outBuf, o.Period, now);
            if (real && now > 2)
            {
                // Time at which the first frame of this chunk was captured, from its phase.
                double ph = Math.Atan2(outBuf[0], outBuf[1]);
                double tIn = ph / (2 * Math.PI * SignalHz);
                double period = 1 / SignalHz;
                double lat = ((now - tIn) % period + period) % period;
                o.Latency.Add((now, lat * 1000));
            }
            if (now >= warmup && o.UnderrunsAtWarmup < 0) o.UnderrunsAtWarmup = o.Pipe.Underruns;
            o.NextTime += dt;
        }
        return sims;
    }

    private (double min, double max, double mean) Stats(SimOutput s, double from)
    {
        var v = s.Latency.Where(l => l.time >= from).Select(l => l.latency).ToList();
        return (v.Min(), v.Max(), v.Average());
    }

    [Fact]
    public void DelayStaysConstantDespiteClockDrift()
    {
        // Two headsets: one clock 120 ppm fast, one 90 ppm slow (bigger than typical), different
        // sample rates, and the second one delayed by 40 ms.
        var sims = Run(240,
            (ppm: +120, rate: 48000, period: 480, delayMs: 0),
            (ppm: -90, rate: 44100, period: 441, delayMs: 40));

        foreach (var s in sims)
        {
            for (int b = 0; b < 240; b += 10)
            {
                var v = s.Latency.Where(l => l.time >= b && l.time < b + 10).Select(l => l.latency).DefaultIfEmpty(0).ToList();
                _log.WriteLine($"  {s.Ppm:+0;-0} t={b,3}s {v.Min():F2}..{v.Max():F2}");
            }
            var (min, max, mean) = Stats(s, 20);
            _log.WriteLine($"{s.Ppm:+0;-0} ppm: latency {min:F2}..{max:F2} ms (mean {mean:F2}), drift learned {s.Pipe.DriftPpm:F0} ppm, underruns after warm-up {s.Pipe.Underruns - s.UnderrunsAtWarmup}");
            Assert.True(max - min < 1.5, $"latency wandered {max - min:F2} ms");
            Assert.Equal(0, s.Pipe.Underruns - s.UnderrunsAtWarmup);
            Assert.Equal(0, s.Pipe.Resyncs);
            Assert.InRange(s.Pipe.DriftPpm, -s.Ppm - 25, -s.Ppm + 25);
        }

        // The two stay exactly as far apart as the chosen offset (plus each device's own fixed
        // buffering), at the start and at the end.
        double early = Diff(sims, 20, 40), late = Diff(sims, 220, 240);
        _log.WriteLine($"gap early {early:F2} ms, late {late:F2} ms");
        Assert.True(Math.Abs(early - late) < 1.0, $"gap moved from {early:F2} to {late:F2} ms");
        Assert.InRange(early, 38, 43);
    }

    private static double Diff(List<SimOutput> sims, double from, double to)
    {
        double A(SimOutput s) => s.Latency.Where(l => l.time >= from && l.time < to).Average(l => l.latency);
        return A(sims[1]) - A(sims[0]);
    }

    [Fact]
    public void AddedLatencyIsSmall()
    {
        var sims = Run(30, (ppm: 0, rate: 48000, period: 480, delayMs: 0));
        var (_, max, mean) = Stats(sims[0], 10);
        _log.WriteLine($"Audio Mirror's own delay: mean {mean:F2} ms, max {max:F2} ms; estimate {sims[0].Pipe.BaseLatencyMs:F2} ms");
        Assert.True(mean < 25, $"mean {mean:F2} ms");
    }

    [Fact]
    public void ChangingTheDelayTakesEffectImmediately()
    {
        var timing = new SharedTiming(InRate, 2) { SourceActive = true, CaptureChunkFrames = 480 };
        var pipe = new OutputPipeline(timing, 1, 1, 48000, 480);
        var chunk = new float[480];
        var outBuf = new float[480];
        double t = 0;
        for (int i = 0; i < 300; i++) { t += 0.01; pipe.Write(chunk, t); pipe.Render(outBuf, 480, t + 0.004); }
        Assert.True(pipe.Playing);

        pipe.DelayMs = 100;
        t += 0.01; pipe.Write(chunk, t);
        pipe.Render(outBuf, 480, t + 0.004);
        Assert.True(pipe.Playing); // silence inserted, playback carries on 100 ms later
        for (int i = 0; i < 300; i++) { t += 0.01; pipe.Write(chunk, t); pipe.Render(outBuf, 480, t + 0.004); }
        Assert.Equal(0, pipe.Underruns);
    }

    [Fact]
    public void SilenceWhileNothingPlaysIsNotADropout()
    {
        var timing = new SharedTiming(InRate, 2) { SourceActive = true, CaptureChunkFrames = 480 };
        var pipe = new OutputPipeline(timing, 1, 1, 48000, 480);
        var chunk = new float[480];
        var outBuf = new float[480];
        double t = 0;
        for (int i = 0; i < 100; i++) { t += 0.01; pipe.Write(chunk, t); pipe.Render(outBuf, 480, t + 0.004); }
        timing.SourceActive = false;
        for (int i = 0; i < 100; i++) { t += 0.01; pipe.Render(outBuf, 480, t); }
        Assert.Equal(0, pipe.Underruns);
        Assert.False(pipe.Playing);
    }
}
