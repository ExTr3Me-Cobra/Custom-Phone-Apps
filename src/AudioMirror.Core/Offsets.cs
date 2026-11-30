namespace AudioMirror.Core;

/// <summary>The kind of connection an output uses, as far as Windows reports it.</summary>
public enum ConnectionKind
{
    Unknown,
    Bluetooth,
    BluetoothLe,
    Usb,
    Hdmi,
    Wired,
    Virtual,
}

/// <summary>Saved delays for one exact set of outputs (a pair, or a larger group).</summary>
public sealed class GroupProfile
{
    /// <summary>Delay chosen for each device in the group (device id to milliseconds).</summary>
    public Dictionary<string, double> DelayMs { get; set; } = new();

    /// <summary>True once the delays were set by hand (not just the first guess).</summary>
    public bool Adjusted { get; set; }

    public DateTime LastUsedUtc { get; set; }
}

/// <summary>
/// Remembers the delays separately for every pair and every group of outputs you use, and works
/// out which connected device is the fastest (the one that needs time added).
/// </summary>
public sealed class OffsetBook
{
    public OffsetBook(Dictionary<string, GroupProfile>? groups = null)
    {
        Groups = groups ?? new Dictionary<string, GroupProfile>();
    }

    /// <summary>Group key to profile. The key is the sorted device ids joined by '|'.</summary>
    public Dictionary<string, GroupProfile> Groups { get; }

    public static string KeyFor(IEnumerable<string> deviceIds) =>
        string.Join("|", deviceIds.Distinct(StringComparer.OrdinalIgnoreCase)
            .Select(i => i.ToLowerInvariant()).OrderBy(i => i, StringComparer.Ordinal));

    public GroupProfile? Find(IEnumerable<string> deviceIds) =>
        Groups.TryGetValue(KeyFor(deviceIds), out var p) ? p : null;

    /// <summary>
    /// The saved profile for this exact set of outputs. A set used for the first time starts from a
    /// guess made from each device's estimated latency (the slower ones get no delay).
    /// </summary>
    public GroupProfile GetOrCreate(IReadOnlyCollection<string> deviceIds, Func<string, double?> estimateMs)
    {
        string key = KeyFor(deviceIds);
        if (!Groups.TryGetValue(key, out var profile))
        {
            profile = new GroupProfile();
            var estimates = deviceIds.ToDictionary(id => id, estimateMs, StringComparer.OrdinalIgnoreCase);
            double slowest = estimates.Values.Where(v => v.HasValue).Select(v => v!.Value).DefaultIfEmpty(0).Max();
            foreach (var id in deviceIds)
            {
                double? est = estimates[id];
                profile.DelayMs[id] = est.HasValue ? Math.Round(Math.Max(0, slowest - est.Value)) : 0;
            }
            Groups[key] = profile;
        }
        foreach (var id in deviceIds)
            if (!HasDevice(profile, id)) profile.DelayMs[id] = 0;
        profile.LastUsedUtc = DateTime.UtcNow;
        return profile;
    }

    public void SetDelay(IReadOnlyCollection<string> deviceIds, string deviceId, double ms)
    {
        var profile = GetOrCreate(deviceIds, _ => null);
        profile.DelayMs[KeyMatch(profile, deviceId) ?? deviceId] = Math.Clamp(Math.Round(ms), 0, OutputPipeline.MaxDelayMs);
        profile.Adjusted = true;
    }

    public static double DelayOf(GroupProfile profile, string deviceId)
    {
        var k = KeyMatch(profile, deviceId);
        return k is null ? 0 : profile.DelayMs[k];
    }

    /// <summary>
    /// Delays to actually apply to the devices that are connected right now. The smallest one is
    /// taken off all of them, so no device waits longer than it has to (lowest latency), while the
    /// devices stay lined up with each other. If one headset drops out, the others keep the same
    /// alignment between them.
    /// </summary>
    public static Dictionary<string, double> EffectiveDelays(GroupProfile profile, IEnumerable<string> connectedIds)
    {
        var ids = connectedIds.ToList();
        var result = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
        if (ids.Count == 0) return result;
        double min = ids.Min(id => DelayOf(profile, id));
        foreach (var id in ids) result[id] = DelayOf(profile, id) - min;
        return result;
    }

    /// <summary>
    /// The fastest connected device: the one with the most time added. Null when they are all
    /// equal (nothing to line up yet).
    /// </summary>
    public static string? Fastest(GroupProfile profile, IEnumerable<string> connectedIds)
    {
        var eff = EffectiveDelays(profile, connectedIds);
        if (eff.Count < 2) return null;
        var best = eff.OrderByDescending(kv => kv.Value).First();
        return best.Value > 0 ? best.Key : null;
    }

    private static bool HasDevice(GroupProfile p, string id) => KeyMatch(p, id) is not null;

    private static string? KeyMatch(GroupProfile p, string id) =>
        p.DelayMs.Keys.FirstOrDefault(k => string.Equals(k, id, StringComparison.OrdinalIgnoreCase));
}

/// <summary>
/// A rough guess of how late each kind of device plays sound. Windows reports its own part of the
/// delay, but not what happens inside a Bluetooth headset, so typical values are added per kind.
/// The guess only sets the starting point; the delay you choose by ear is what gets saved.
/// </summary>
public static class LatencyEstimate
{
    public static double TypicalDeviceMs(ConnectionKind kind) => kind switch
    {
        ConnectionKind.Bluetooth => 170,
        ConnectionKind.BluetoothLe => 60,
        ConnectionKind.Usb => 10,
        ConnectionKind.Hdmi => 40,
        ConnectionKind.Wired => 5,
        ConnectionKind.Virtual => 0,
        _ => 20,
    };

    /// <summary>Estimated total delay from Audio Mirror to sound (milliseconds).</summary>
    public static double EstimateMs(ConnectionKind kind, double windowsReportedMs) =>
        windowsReportedMs + TypicalDeviceMs(kind);
}
