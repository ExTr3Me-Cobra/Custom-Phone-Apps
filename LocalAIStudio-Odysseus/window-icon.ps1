# Medusa AI Studio - sharp taskbar icon for the app windows.
# (ASCII only on purpose: Windows PowerShell 5.1 misreads non-ASCII characters in scripts without a BOM.)
# An Edge "app" window takes its taskbar icon from the page's small tab icon and stretches it,
# which looks blurry. This gives the window the full-size icon from medusa.ico instead.
# Dot-sourced by START.ps1 and DEMI-LAB.ps1. Every failure here is harmless (the icon just stays as it was).
$script:MedusaIconReady = $false
try {
    Add-Type -Namespace Medusa -Name Win -MemberDefinition @'
[DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
public delegate bool EnumProc(IntPtr h, IntPtr l);
[DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
[DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetClassName(IntPtr h, System.Text.StringBuilder s, int n);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr LoadImage(IntPtr inst, string name, uint type, int cx, int cy, uint flags);
[DllImport("user32.dll")] public static extern IntPtr SendMessage(IntPtr h, uint msg, IntPtr w, IntPtr l);
[DllImport("user32.dll")] public static extern int GetSystemMetrics(int i);
public static System.Collections.Generic.List<IntPtr> Windows(uint[] pids) {
    var found = new System.Collections.Generic.List<IntPtr>();
    EnumWindows(delegate(IntPtr h, IntPtr l) {
        uint pid; GetWindowThreadProcessId(h, out pid);
        if (Array.IndexOf(pids, pid) >= 0 && IsWindowVisible(h)) {
            var s = new System.Text.StringBuilder(64); GetClassName(h, s, 64);
            if (s.ToString().StartsWith("Chrome_WidgetWin")) found.Add(h);
        }
        return true;
    }, IntPtr.Zero);
    return found;
}
'@ -ErrorAction Stop
    $script:MedusaIconReady = $true
} catch {}
$script:MedusaIcons = $null

# $procs: the Edge processes of one app window (from Get-WindowProcs). $icoPath: medusa.ico.
function Set-MedusaWindowIcon($procs, [string]$icoPath) {
    if (-not $script:MedusaIconReady -or -not $procs -or -not (Test-Path -LiteralPath $icoPath)) { return }
    try {
        if (-not $script:MedusaIcons) {
            # IMAGE_ICON = 1, LR_LOADFROMFILE = 0x10. Big icon at twice the system size so the taskbar never has to stretch it.
            $big = [Math]::Max(64, 2 * [Medusa.Win]::GetSystemMetrics(11))
            $small = [Math]::Max(32, 2 * [Medusa.Win]::GetSystemMetrics(49))
            $script:MedusaIcons = @([Medusa.Win]::LoadImage([IntPtr]::Zero, $icoPath, 1, $small, $small, 0x10),
                                    [Medusa.Win]::LoadImage([IntPtr]::Zero, $icoPath, 1, $big, $big, 0x10))
        }
        if ($script:MedusaIcons[1] -eq [IntPtr]::Zero) { return }
        $pids = [uint32[]]@($procs | ForEach-Object { [uint32]$_.ProcessId })
        foreach ($h in [Medusa.Win]::Windows($pids)) {
            # WM_GETICON = 0x7F, WM_SETICON = 0x80; 0 = small, 1 = big. Only set it when Edge has put its own back.
            if ([Medusa.Win]::SendMessage($h, 0x7F, [IntPtr]1, [IntPtr]::Zero) -ne $script:MedusaIcons[1]) {
                [void][Medusa.Win]::SendMessage($h, 0x80, [IntPtr]0, $script:MedusaIcons[0])
                [void][Medusa.Win]::SendMessage($h, 0x80, [IntPtr]1, $script:MedusaIcons[1])
            }
        }
    } catch {}
}
