namespace AudioMirror.Core;

/// <summary>
/// Converts between channel layouts (for example stereo source to a mono or 5.1 output).
/// Assumes the standard Windows channel order: FL, FR, FC, LFE, BL/SL, BR/SR, ...
/// </summary>
public sealed class ChannelMapper
{
    private readonly float[] _matrix; // [outCh * inCh]

    public ChannelMapper(int inChannels, int outChannels)
    {
        InChannels = inChannels;
        OutChannels = outChannels;
        _matrix = BuildMatrix(inChannels, outChannels);
        IsIdentity = inChannels == outChannels;
    }

    public int InChannels { get; }
    public int OutChannels { get; }
    public bool IsIdentity { get; }

    public void Map(ReadOnlySpan<float> input, Span<float> output, int frames, float gain = 1f)
    {
        int ic = InChannels, oc = OutChannels;
        if (IsIdentity)
        {
            int n = frames * ic;
            if (gain == 1f) input[..n].CopyTo(output);
            else for (int i = 0; i < n; i++) output[i] = input[i] * gain;
            return;
        }
        for (int f = 0; f < frames; f++)
        {
            int ib = f * ic, ob = f * oc;
            for (int o = 0; o < oc; o++)
            {
                float acc = 0;
                int mb = o * ic;
                for (int i = 0; i < ic; i++) acc += _matrix[mb + i] * input[ib + i];
                output[ob + o] = acc * gain;
            }
        }
    }

    private static float[] BuildMatrix(int ic, int oc)
    {
        var m = new float[oc * ic];
        if (ic == oc)
        {
            for (int i = 0; i < ic; i++) m[i * ic + i] = 1;
            return m;
        }
        if (oc == 1)
        {
            // Everything to mono: average the main channels, skip LFE.
            int count = 0;
            for (int i = 0; i < ic; i++) if (!(ic >= 4 && i == 3)) count++;
            for (int i = 0; i < ic; i++) if (!(ic >= 4 && i == 3)) m[i] = 1f / count;
            return m;
        }
        if (ic == 1)
        {
            // Mono to the front left and right (or the only channel).
            m[0 * ic] = 1;
            m[1 * ic] = 1;
            return m;
        }
        if (oc == 2)
        {
            // Downmix to stereo: L += 0.707 C + 0.707 surround-left, R likewise. LFE dropped.
            const float k = 0.7071f;
            m[0 * ic + 0] = 1;
            m[1 * ic + 1] = 1;
            if (ic >= 3) { m[0 * ic + 2] = k; m[1 * ic + 2] = k; }
            for (int i = 4; i < ic; i++)
            {
                bool left = (i % 2) == 0;
                m[(left ? 0 : 1) * ic + i] = k;
            }
            float norm = 1f / (1 + k + (ic > 4 ? k : 0));
            for (int i = 0; i < m.Length; i++) m[i] *= norm;
            return m;
        }
        // Other cases (for example stereo to 5.1): copy channels that exist on both sides.
        for (int o = 0; o < Math.Min(ic, oc); o++) m[o * ic + o] = 1;
        return m;
    }
}
