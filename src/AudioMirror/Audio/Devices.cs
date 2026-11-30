using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using AudioMirror.Core;

namespace AudioMirror.Audio;

/// <summary>An audio output as Windows lists it.</summary>
public sealed record EndpointInfo(
    string Id,
    string Name,
    string DeviceDesc,
    string InterfaceName,
    uint State,
    ConnectionKind Kind,
    int FormFactor,
    bool IsHandsFree)
{
    public bool IsActive => (State & DeviceState.Active) != 0;
    public bool IsVirtual => Kind == ConnectionKind.Virtual;

    /// <summary>A shorter name for tiles: "Headphones (WH-1000XM4)" becomes "WH-1000XM4".</summary>
    public string ShortName
    {
        get
        {
            if (!string.IsNullOrWhiteSpace(InterfaceName) &&
                DeviceDesc is "Headphones" or "Headset" or "Speakers" or "Speaker")
                return InterfaceName;
            return Name;
        }
    }
}

/// <summary>Lists, looks up and renames audio outputs. Call from an MTA thread.</summary>
public static class Devices
{
    internal static IMMDeviceEnumerator CreateEnumerator() =>
        (IMMDeviceEnumerator)new MMDeviceEnumeratorComObject();

    public static List<EndpointInfo> ListOutputs(bool includeDisconnected = false)
    {
        var result = new List<EndpointInfo>();
        var en = CreateEnumerator();
        try
        {
            uint mask = includeDisconnected ? DeviceState.Active | DeviceState.Unplugged : DeviceState.Active;
            en.EnumAudioEndpoints(EDataFlow.Render, mask, out var col);
            col.GetCount(out uint n);
            for (uint i = 0; i < n; i++)
            {
                col.Item(i, out var dev);
                try { result.Add(Describe(dev)); }
                catch (COMException) { }
                finally { Marshal.ReleaseComObject(dev); }
            }
            Marshal.ReleaseComObject(col);
        }
        finally { Marshal.ReleaseComObject(en); }
        return result;
    }

    public static EndpointInfo? Find(string id)
    {
        var en = CreateEnumerator();
        try
        {
            en.GetDevice(id, out var dev);
            try { return Describe(dev); }
            finally { Marshal.ReleaseComObject(dev); }
        }
        catch (COMException) { return null; }
        catch (ArgumentException) { return null; }
        finally { Marshal.ReleaseComObject(en); }
    }

    public static string? DefaultOutputId()
    {
        var en = CreateEnumerator();
        try
        {
            en.GetDefaultAudioEndpoint(EDataFlow.Render, ERole.Multimedia, out var dev);
            dev.GetId(out string id);
            Marshal.ReleaseComObject(dev);
            return id;
        }
        catch (COMException) { return null; }
        finally { Marshal.ReleaseComObject(en); }
    }

    internal static EndpointInfo Describe(IMMDevice dev)
    {
        dev.GetId(out string id);
        dev.GetState(out uint state);
        dev.OpenPropertyStore(Native.STGM_READ, out var props);
        try
        {
            string name = GetString(props, PKeys.FriendlyName) ?? "Unknown output";
            string desc = GetString(props, PKeys.DeviceDesc) ?? "";
            string iface = GetString(props, PKeys.InterfaceFriendlyName) ?? "";
            string enumerator = (GetString(props, PKeys.EnumeratorName) ?? "").ToUpperInvariant();
            string instance = (GetString(props, PKeys.InstanceId) ?? "").ToUpperInvariant();
            int formFactor = (int)(GetUInt(props, PKeys.FormFactor) ?? 10);

            var kind = Classify(enumerator, instance, name, formFactor);
            bool handsFree = (kind is ConnectionKind.Bluetooth or ConnectionKind.BluetoothLe) &&
                (name.Contains("Hands-Free", StringComparison.OrdinalIgnoreCase) ||
                 name.Contains("Hands Free", StringComparison.OrdinalIgnoreCase) ||
                 formFactor == 5 /* Headset: the call-quality side of a Bluetooth headset */);
            return new EndpointInfo(id, name, desc, iface, state, kind, formFactor, handsFree);
        }
        finally { Marshal.ReleaseComObject(props); }
    }

    private static ConnectionKind Classify(string enumerator, string instance, string name, int formFactor)
    {
        if (enumerator == "ROOT" || instance.StartsWith("ROOT\\", StringComparison.Ordinal))
            return ConnectionKind.Virtual;
        if (enumerator.StartsWith("BTHLE", StringComparison.Ordinal)) return ConnectionKind.BluetoothLe;
        if (enumerator.StartsWith("BTH", StringComparison.Ordinal)) return ConnectionKind.Bluetooth;
        if (enumerator == "USB") return ConnectionKind.Usb;
        if (formFactor == 9 || name.Contains("HDMI", StringComparison.OrdinalIgnoreCase) ||
            name.Contains("DisplayPort", StringComparison.OrdinalIgnoreCase))
            return ConnectionKind.Hdmi;
        if (enumerator == "HDAUDIO" || enumerator == "PCI") return ConnectionKind.Wired;
        if (name.Contains("Virtual", StringComparison.OrdinalIgnoreCase) || name.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase))
            return ConnectionKind.Virtual;
        return ConnectionKind.Unknown;
    }

    /// <summary>
    /// Gives an output a new name in Windows (what the volume menu shows). Needs administrator
    /// rights. Returns false if Windows refused.
    /// </summary>
    public static bool Rename(string id, string newName, out string? error)
    {
        error = null;
        var en = CreateEnumerator();
        try
        {
            en.GetDevice(id, out var dev);
            try
            {
                dev.OpenPropertyStore(Native.STGM_READWRITE, out var props);
                try
                {
                    SetString(props, PKeys.DeviceDesc, newName);
                    props.Commit();
                }
                finally { Marshal.ReleaseComObject(props); }
            }
            finally { Marshal.ReleaseComObject(dev); }
            return true;
        }
        catch (Exception ex) when (ex is COMException or UnauthorizedAccessException)
        {
            error = ex.Message;
            return false;
        }
        finally { Marshal.ReleaseComObject(en); }
    }

    private static string? GetString(IPropertyStore props, PropertyKey key)
    {
        try
        {
            props.GetValue(ref key, out var v);
            try { return v.AsString(); }
            finally { Native.PropVariantClear(ref v); }
        }
        catch (COMException) { return null; }
    }

    private static uint? GetUInt(IPropertyStore props, PropertyKey key)
    {
        try
        {
            props.GetValue(ref key, out var v);
            try { return v.AsUInt(); }
            finally { Native.PropVariantClear(ref v); }
        }
        catch (COMException) { return null; }
    }

    private static void SetString(IPropertyStore props, PropertyKey key, string value)
    {
        var v = PropVariant.FromString(value);
        try { props.SetValue(ref key, ref v); }
        finally { Native.PropVariantClear(ref v); }
    }
}
