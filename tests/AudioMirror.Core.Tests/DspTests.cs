using AudioMirror.Core;
using Xunit;

namespace AudioMirror.Core.Tests;

public class FrameRingTests
{
    [Fact]
    public void WrapsAroundAndKeepsOrder()
    {
        var ring = new FrameRing(2, 5);
        var buf = new float[20];
        float next = 0, expect = 0;
        for (int round = 0; round < 50; round++)
        {
            int w = round % 4 + 1;
            var chunk = new float[w * 2];
            for (int i = 0; i < chunk.Length; i++) chunk[i] = next++;
            int written = ring.Write(chunk);
            next -= (w - written) * 2; // dropped frames are re-sent next time
            int r = ring.Read(buf, 3);
            for (int i = 0; i < r * 2; i++) Assert.Equal(expect++, buf[i]);
        }
    }

    [Fact]
    public void DropsWhatDoesNotFit()
    {
        var ring = new FrameRing(1, 4);
        Assert.Equal(4, ring.Write(new float[6]));
        Assert.Equal(2, ring.OverflowFrames);
        Assert.Equal(3, ring.Skip(3));
        Assert.Equal(1, ring.Count);
    }
}

public class ResamplerTests
{
    private static (double amplitude, double snrDb) Analyse(float[] x, int start, int count, double freq, double rate)
    {
        // Least-squares fit of a sine at the expected frequency, then compare with what is left over.
        double ss = 0, sc = 0, cc = 0, xs = 0, xc = 0;
        for (int i = start; i < start + count; i++)
        {
            double ph = 2 * Math.PI * freq * i / rate;
            double s = Math.Sin(ph), c = Math.Cos(ph);
            ss += s * s; cc += c * c; sc += s * c; xs += x[i] * s; xc += x[i] * c;
        }
        double det = ss * cc - sc * sc;
        double a = (xs * cc - xc * sc) / det, b = (xc * ss - xs * sc) / det;
        double sig = 0, err = 0;
        for (int i = start; i < start + count; i++)
        {
            double ph = 2 * Math.PI * freq * i / rate;
            double fit = a * Math.Sin(ph) + b * Math.Cos(ph);
            sig += fit * fit;
            err += (x[i] - fit) * (x[i] - fit);
        }
        return (Math.Sqrt(a * a + b * b), 10 * Math.Log10(sig / Math.Max(err, 1e-30)));
    }

    [Theory]
    [InlineData(48000, 44100)]
    [InlineData(44100, 48000)]
    [InlineData(48000, 48000)]
    [InlineData(48000, 96000)]
    public void ConvertsSineCleanly(int inRate, int outRate)
    {
        const double freq = 1000;
        int inFrames = inRate; // one second
        var input = new float[inFrames];
        for (int i = 0; i < inFrames; i++) input[i] = (float)(0.5 * Math.Sin(2 * Math.PI * freq * i / inRate));

        var rs = new Resampler(1, (double)inRate / outRate);
        rs.Push(input);
        var output = new float[outRate + 100];
        int made = rs.Produce(output, output.Length);
        Assert.InRange(made, outRate - 40, outRate + 1);

        var (amp, snr) = Analyse(output, 200, made - 400, freq, outRate);
        Assert.InRange(amp, 0.49, 0.51);
        Assert.True(snr > 70, $"SNR {snr:F1} dB");
    }

    [Fact]
    public void StepChangeAltersConsumptionRate()
    {
        var rs = new Resampler(1, 1.0) { Step = 1.001 };
        rs.Push(new float[100_000]);
        var output = new float[200_000];
        int made = rs.Produce(output, output.Length);
        Assert.InRange(made, 99_850, 99_900); // 100 000 / 1.001 = 99 900, minus filter length
    }
}

public class ChannelMapperTests
{
    [Fact]
    public void MonoToStereoDuplicates()
    {
        var m = new ChannelMapper(1, 2);
        var o = new float[4];
        m.Map(new float[] { 0.25f, -0.5f }, o, 2);
        Assert.Equal(new[] { 0.25f, 0.25f, -0.5f, -0.5f }, o);
    }

    [Fact]
    public void StereoToMonoAverages()
    {
        var m = new ChannelMapper(2, 1);
        var o = new float[1];
        m.Map(new float[] { 1f, 0f }, o, 1);
        Assert.Equal(0.5f, o[0], 5);
    }

    [Fact]
    public void FiveOneToStereoStaysInRange()
    {
        var m = new ChannelMapper(6, 2);
        var o = new float[2];
        m.Map(new float[] { 1, 1, 1, 1, 1, 1 }, o, 1);
        Assert.InRange(o[0], 0.99f, 1.01f);
        Assert.InRange(o[1], 0.99f, 1.01f);
    }

    [Fact]
    public void GainIsApplied()
    {
        var m = new ChannelMapper(2, 2);
        var o = new float[2];
        m.Map(new float[] { 1, -1 }, o, 1, 0.5f);
        Assert.Equal(new[] { 0.5f, -0.5f }, o);
    }
}

public unsafe class SampleConverterTests
{
    [Theory]
    [InlineData(16, false)]
    [InlineData(24, false)]
    [InlineData(32, false)]
    [InlineData(32, true)]
    public void RoundTrips(int bits, bool isFloat)
    {
        var f = new SampleFormat(48000, 2, bits, bits, isFloat, 3);
        float[] src = { 0f, 0.5f, -0.5f, 0.999f, -1f, 0.123f };
        var bytes = new byte[src.Length * bits / 8];
        var back = new float[src.Length];
        fixed (byte* p = bytes)
        {
            SampleConverter.FromFloat(f, src, p, 3);
            SampleConverter.ToFloat(f, p, back, 3);
        }
        for (int i = 0; i < src.Length; i++) Assert.Equal(src[i], back[i], 3);
    }
}
