using System;
using System.Runtime.InteropServices;

namespace AudioMirror.Audio;

/// <summary>Tells the engine straight away when an audio device connects, disconnects or changes.</summary>
[ComVisible(true)]
[ClassInterface(ClassInterfaceType.None)]
internal sealed class DeviceWatcher : IMMNotificationClient, IDisposable
{
    private readonly Action<string> _changed;
    private IMMDeviceEnumerator? _enumerator;

    public DeviceWatcher(Action<string> deviceChanged)
    {
        _changed = deviceChanged;
        _enumerator = Devices.CreateEnumerator();
        _enumerator.RegisterEndpointNotificationCallback(this);
    }

    // Windows calls these on its own threads; they must return quickly, so they only hand the
    // device id to the engine's queue.
    public void OnDeviceStateChanged(string deviceId, uint newState) => _changed(deviceId);
    public void OnDeviceAdded(string deviceId) => _changed(deviceId);
    public void OnDeviceRemoved(string deviceId) => _changed(deviceId);
    public void OnDefaultDeviceChanged(EDataFlow flow, ERole role, string? defaultDeviceId) { }
    public void OnPropertyValueChanged(string deviceId, PropertyKey key) { }

    public void Dispose()
    {
        if (_enumerator is null) return;
        try { _enumerator.UnregisterEndpointNotificationCallback(this); } catch (COMException) { }
        Marshal.ReleaseComObject(_enumerator);
        _enumerator = null;
    }
}
