namespace AudioMirror.Core;

/// <summary>A device's audio format, read from the Windows WAVEFORMATEX(TENSIBLE) structure.</summary>
public sealed record SampleFormat(int SampleRate, int Channels, int BitsPerSample, int ValidBits, bool IsFloat, int ChannelMask)
{
    public int BytesPerSample => BitsPerSample / 8;
    public int BlockAlign => BytesPerSample * Channels;

    public bool IsSupported => IsFloat ? BitsPerSample == 32 : BitsPerSample is 16 or 24 or 32;

    public override string ToString() =>
        $"{SampleRate} Hz, {Channels} ch, {(IsFloat ? "float" : "PCM")} {BitsPerSample}-bit";
}

/// <summary>Converts raw device sample bytes to and from interleaved 32-bit float.</summary>
public static unsafe class SampleConverter
{
    public static void ToFloat(SampleFormat f, byte* src, Span<float> dst, int frames)
    {
        int n = frames * f.Channels;
        if (f.IsFloat)
        {
            new ReadOnlySpan<float>(src, n).CopyTo(dst);
            return;
        }
        switch (f.BitsPerSample)
        {
            case 16:
                var s16 = (short*)src;
                for (int i = 0; i < n; i++) dst[i] = s16[i] / 32768f;
                break;
            case 24:
                for (int i = 0; i < n; i++)
                {
                    byte* p = src + i * 3;
                    int v = (p[0] << 8) | (p[1] << 16) | (p[2] << 24);
                    dst[i] = v / 2147483648f;
                }
                break;
            case 32:
                var s32 = (int*)src;
                for (int i = 0; i < n; i++) dst[i] = s32[i] / 2147483648f;
                break;
            default:
                dst[..n].Clear();
                break;
        }
    }

    public static void FromFloat(SampleFormat f, ReadOnlySpan<float> src, byte* dst, int frames)
    {
        int n = frames * f.Channels;
        if (f.IsFloat)
        {
            var d = new Span<float>(dst, n);
            for (int i = 0; i < n; i++) d[i] = Math.Clamp(src[i], -1f, 1f);
            return;
        }
        switch (f.BitsPerSample)
        {
            case 16:
                var d16 = (short*)dst;
                for (int i = 0; i < n; i++) d16[i] = (short)Math.Clamp((int)MathF.Round(src[i] * 32767f), short.MinValue, short.MaxValue);
                break;
            case 24:
                for (int i = 0; i < n; i++)
                {
                    int v = (int)Math.Clamp(Math.Round(src[i] * 8388607.0), -8388608, 8388607);
                    byte* p = dst + i * 3;
                    p[0] = (byte)v; p[1] = (byte)(v >> 8); p[2] = (byte)(v >> 16);
                }
                break;
            case 32:
                var d32 = (int*)dst;
                for (int i = 0; i < n; i++) d32[i] = (int)Math.Clamp(Math.Round(src[i] * 2147483647.0), int.MinValue, int.MaxValue);
                break;
            default:
                new Span<byte>(dst, frames * f.BlockAlign).Clear();
                break;
        }
    }
}
