namespace AudioMirror.Core;

/// <summary>
/// Keeps an output's buffer at its target fill level by speeding playback up or slowing it down
/// by a few parts per million. This cancels the clock difference between the Audio Mirror device and
/// each headset, so a delay set once stays lined up for the whole session.
/// </summary>
public sealed class DriftController
{
    /// <summary>Largest speed change allowed (0.2 %, far beyond real clock differences and inaudible).</summary>
    public const double MaxAdjust = 0.002;

    // Gains, with the error measured in seconds of audio: speed change per second of error
    // (proportional) and per second of error per second (integral). Tuned for a well-damped loop
    // that settles within about 15 seconds.
    private const double Kp = 0.5;
    private const double Ki = 0.08;
    private const double SmoothingSeconds = 0.25;

    private double _smoothed;
    private double _integral;
    private bool _primed;

    /// <summary>Current speed correction: 0 = none, +0.0001 = consume input 100 ppm faster.</summary>
    public double Adjust { get; private set; }

    /// <summary>The smoothed fill level used by the controller (seconds).</summary>
    public double SmoothedFill => _smoothed;

    /// <summary>Estimated clock difference that the integral part has learned.</summary>
    public double LearnedDrift => _integral;

    public void Reset(bool keepLearnedDrift = true)
    {
        _primed = false;
        if (!keepLearnedDrift) _integral = 0;
        Adjust = _integral;
    }

    /// <summary>Moves the smoothed level by a step (used when audio is deliberately added or dropped).</summary>
    public void Shift(double seconds) => _smoothed += seconds;

    /// <param name="fill">Seconds of audio currently buffered.</param>
    /// <param name="target">Seconds of audio that should be buffered.</param>
    /// <param name="dtSeconds">Time since the last update.</param>
    public double Update(double fill, double target, double dtSeconds)
    {
        if (!_primed)
        {
            _smoothed = fill;
            _primed = true;
        }
        else
        {
            double a = 1 - Math.Exp(-dtSeconds / SmoothingSeconds);
            _smoothed += (fill - _smoothed) * a;
        }

        double error = _smoothed - target;
        _integral = Math.Clamp(_integral + Ki * error * dtSeconds, -MaxAdjust, MaxAdjust);
        Adjust = Math.Clamp(Kp * error + _integral, -MaxAdjust, MaxAdjust);
        return Adjust;
    }
}
