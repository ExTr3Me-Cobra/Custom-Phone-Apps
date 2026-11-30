# Creates a root-enumerated device and installs a driver on it (what "devcon install" does).
# Used only by the CI device test. Usage: AddRootDevice.ps1 <inf path> <hardware id>
param([string]$Inf, [string]$HardwareId)
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class RootDevice {
  [StructLayout(LayoutKind.Sequential)] public struct SP_DEVINFO_DATA { public int cbSize; public Guid ClassGuid; public int DevInst; public IntPtr Reserved; }
  [DllImport("setupapi.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool SetupDiGetINFClassW(string inf, out Guid cls, System.Text.StringBuilder name, int size, out int req);
  [DllImport("setupapi.dll", SetLastError=true)] static extern IntPtr SetupDiCreateDeviceInfoList(ref Guid cls, IntPtr hwnd);
  [DllImport("setupapi.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool SetupDiCreateDeviceInfoW(IntPtr set, string name, ref Guid cls, string desc, IntPtr hwnd, int flags, ref SP_DEVINFO_DATA data);
  [DllImport("setupapi.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool SetupDiSetDeviceRegistryPropertyW(IntPtr set, ref SP_DEVINFO_DATA data, int prop, byte[] buf, int size);
  [DllImport("setupapi.dll", SetLastError=true)] static extern bool SetupDiCallClassInstaller(int fn, IntPtr set, ref SP_DEVINFO_DATA data);
  [DllImport("newdev.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool UpdateDriverForPlugAndPlayDevicesW(IntPtr hwnd, string hwid, string inf, int flags, out bool reboot);
  public static string Add(string inf, string hwid) {
    Guid cls; int req; var name = new System.Text.StringBuilder(256);
    if (!SetupDiGetINFClassW(inf, out cls, name, 256, out req)) return "GetINFClass failed " + Marshal.GetLastWin32Error();
    IntPtr set = SetupDiCreateDeviceInfoList(ref cls, IntPtr.Zero);
    var d = new SP_DEVINFO_DATA(); d.cbSize = Marshal.SizeOf(d);
    if (!SetupDiCreateDeviceInfoW(set, name.ToString(), ref cls, null, IntPtr.Zero, 1, ref d)) return "CreateDeviceInfo failed " + Marshal.GetLastWin32Error();
    byte[] ids = System.Text.Encoding.Unicode.GetBytes(hwid + "\0\0");
    if (!SetupDiSetDeviceRegistryPropertyW(set, ref d, 1, ids, ids.Length)) return "Set HardwareID failed " + Marshal.GetLastWin32Error();
    if (!SetupDiCallClassInstaller(0x19, set, ref d)) return "Register failed " + Marshal.GetLastWin32Error();
    bool reboot;
    if (!UpdateDriverForPlugAndPlayDevicesW(IntPtr.Zero, hwid, inf, 1, out reboot)) return "Driver install failed " + Marshal.GetLastWin32Error();
    return "Installed" + (reboot ? " (reboot needed)" : "");
  }
}
"@
Write-Host ([RootDevice]::Add((Resolve-Path $Inf).Path, $HardwareId))
