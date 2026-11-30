namespace AudioMirror.Core;

/// <summary>
/// Lock-free ring of interleaved float audio frames for exactly one writer thread (the capture
/// thread) and one reader thread (an output's render thread).
/// </summary>
public sealed class FrameRing
{
    private readonly float[] _buffer;
    private long _written; // total frames ever written (only the writer changes it)
    private long _read;    // total frames ever read or skipped (only the reader changes it)

    public FrameRing(int channels, int capacityFrames)
    {
        if (channels <= 0) throw new ArgumentOutOfRangeException(nameof(channels));
        if (capacityFrames <= 0) throw new ArgumentOutOfRangeException(nameof(capacityFrames));
        Channels = channels;
        CapacityFrames = capacityFrames;
        _buffer = new float[channels * capacityFrames];
    }

    public int Channels { get; }
    public int CapacityFrames { get; }

    /// <summary>Frames waiting to be read.</summary>
    public int Count => (int)(Volatile.Read(ref _written) - Volatile.Read(ref _read));

    /// <summary>Frames dropped because the ring was full (writer side).</summary>
    public long OverflowFrames { get; private set; }

    /// <summary>Writer only. Returns frames written; frames that do not fit are dropped.</summary>
    public int Write(ReadOnlySpan<float> interleaved)
    {
        int frames = interleaved.Length / Channels;
        int free = CapacityFrames - Count;
        int n = Math.Min(frames, free);
        if (n < frames) OverflowFrames += frames - n;
        if (n <= 0) return 0;

        long w = _written;
        int start = (int)(w % CapacityFrames);
        int first = Math.Min(n, CapacityFrames - start);
        interleaved[..(first * Channels)].CopyTo(_buffer.AsSpan(start * Channels));
        if (n > first)
            interleaved.Slice(first * Channels, (n - first) * Channels).CopyTo(_buffer);
        Volatile.Write(ref _written, w + n);
        return n;
    }

    /// <summary>Writer only. Writes silent frames.</summary>
    public int WriteSilence(int frames)
    {
        int free = CapacityFrames - Count;
        int n = Math.Min(frames, free);
        if (n <= 0) return 0;
        long w = _written;
        int start = (int)(w % CapacityFrames);
        int first = Math.Min(n, CapacityFrames - start);
        _buffer.AsSpan(start * Channels, first * Channels).Clear();
        if (n > first) _buffer.AsSpan(0, (n - first) * Channels).Clear();
        Volatile.Write(ref _written, w + n);
        return n;
    }

    /// <summary>Reader only. Copies up to <paramref name="frames"/> frames; returns frames read.</summary>
    public int Read(Span<float> dest, int frames)
    {
        int n = Math.Min(frames, Count);
        n = Math.Min(n, dest.Length / Channels);
        if (n <= 0) return 0;
        long r = _read;
        int start = (int)(r % CapacityFrames);
        int first = Math.Min(n, CapacityFrames - start);
        _buffer.AsSpan(start * Channels, first * Channels).CopyTo(dest);
        if (n > first)
            _buffer.AsSpan(0, (n - first) * Channels).CopyTo(dest[(first * Channels)..]);
        Volatile.Write(ref _read, r + n);
        return n;
    }

    /// <summary>Reader only. Discards up to <paramref name="frames"/> frames; returns frames discarded.</summary>
    public int Skip(int frames)
    {
        int n = Math.Min(frames, Count);
        if (n <= 0) return 0;
        Volatile.Write(ref _read, _read + n);
        return n;
    }
}
