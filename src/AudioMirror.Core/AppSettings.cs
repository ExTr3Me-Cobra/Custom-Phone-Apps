using System.Text.Json;
using System.Text.Json.Serialization;

namespace AudioMirror.Core;

/// <summary>Everything Audio Mirror remembers. Saved as JSON in %AppData%\Audio Mirror\settings.json.</summary>
public sealed class AppSettings
{
    /// <summary>Endpoint id of the virtual output that is used as "Audio Mirror".</summary>
    public string? VirtualDeviceId { get; set; }

    /// <summary>Name given to the virtual output in Windows.</summary>
    public string VirtualDeviceName { get; set; } = "Audio Mirror";

    /// <summary>The outputs picked with the + tiles, in tile order.</summary>
    public List<string> Outputs { get; set; } = new();

    /// <summary>Names last seen for each output (shown while a device is disconnected).</summary>
    public Dictionary<string, string> KnownNames { get; set; } = new();

    /// <summary>Volume for each output (1 = unchanged).</summary>
    public Dictionary<string, double> Volume { get; set; } = new();

    /// <summary>Saved delays per pair or group (see <see cref="OffsetBook"/>).</summary>
    public Dictionary<string, GroupProfile> Groups { get; set; } = new();

    /// <summary>Extra buffering beyond the minimum (milliseconds). Raised automatically on dropouts.</summary>
    public double SafetyMarginMs { get; set; } = 2;

    /// <summary>Lists all outputs in the picker, including Bluetooth "Hands-Free" ones.</summary>
    public bool ShowAllOutputs { get; set; }

    public bool StartWithWindows { get; set; } = true;

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    public static AppSettings Load(string path)
    {
        try
        {
            if (File.Exists(path))
            {
                var s = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(path), JsonOptions);
                if (s is not null) return s.Normalized();
            }
        }
        catch (Exception)
        {
            // A damaged file must not stop the app: keep a copy and start fresh.
            try { File.Copy(path, path + ".broken", overwrite: true); } catch { }
        }
        return new AppSettings();
    }

    public void Save(string path)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        string tmp = path + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(this, JsonOptions));
        File.Move(tmp, path, overwrite: true);
    }

    private AppSettings Normalized()
    {
        Outputs ??= new();
        KnownNames ??= new();
        Volume ??= new();
        Groups ??= new();
        if (string.IsNullOrWhiteSpace(VirtualDeviceName)) VirtualDeviceName = "Audio Mirror";
        Outputs = Outputs.Where(o => !string.IsNullOrWhiteSpace(o))
            .Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        SafetyMarginMs = Math.Clamp(SafetyMarginMs, 0, 50);
        return this;
    }
}
