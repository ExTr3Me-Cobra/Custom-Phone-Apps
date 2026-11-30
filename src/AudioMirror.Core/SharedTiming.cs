namespace AudioMirror.Core;

/// <summary>
/// Timing values shared by every output, so all of them keep the same safety margin.
/// (If only one output's margin grew, the outputs would drift out of line with each other.)
/// </summary>
public sealed class SharedTiming
{
    private int _captureChunkFrames;
    private int _marginFrames;
    private int _sourceActive;

    public SharedTiming(int inputSampleRate, double marginMs)
    {
        InputSampleRate = inputSampleRate;
        _marginFrames = MsToFrames(marginMs);
        _captureChunkFrames = MsToFrames(10); // until the first packets arrive
    }

    public int InputSampleRate { get; }

    /// <summary>Largest recent capture packet (input frames).</summary>
    public int CaptureChunkFrames
    {
        get => Volatile.Read(ref _captureChunkFrames);
        set => Volatile.Write(ref _captureChunkFrames, value);
    }

    /// <summary>Extra safety margin on top of the minimum buffering (input frames).</summary>
    public int MarginFrames
    {
        get => Volatile.Read(ref _marginFrames);
        set => Volatile.Write(ref _marginFrames, value);
    }

    /// <summary>False while nothing is playing into Audio Mirror (underruns then are expected).</summary>
    public bool SourceActive
    {
        get => Volatile.Read(ref _sourceActive) != 0;
        set => Volatile.Write(ref _sourceActive, value ? 1 : 0);
    }

    public int MsToFrames(double ms) => (int)Math.Round(ms * InputSampleRate / 1000.0);
    public double FramesToMs(double frames) => frames * 1000.0 / InputSampleRate;
}
