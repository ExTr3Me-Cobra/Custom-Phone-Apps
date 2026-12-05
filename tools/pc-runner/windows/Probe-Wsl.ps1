# Two-minute feasibility test for the PC runner, run once by the owner as administrator BEFORE the
# install. It changes nothing permanent: it makes a temporary account "LRProbe", tests what only
# this PC can answer, then removes the account, its profile, its task, its WSL box and its files.
#   1. WSL runs for a background account with no one logged in (S4U scheduled task).
#   2. ...with that account's profile folder admin-owned and a locked .wslconfig (networking off).
#   3. Inside that box only the loopback network exists.
#   4. The runner's pipe check identifies the other account (Identification-level token).
#   5. Every runner script parses (PowerShell syntax) at the given commit.
#   6. What the runner relies on as that account: wsl.exe with a cleared environment, Windows'
#      ssh-keygen signing with an admin-owned key, starting a task whose ACL allows it (by folder
#      path), the firewall's per-account block, and how Windows PowerShell treats wsl.exe's stderr.
#   7. As that account: git's exact credential prompt runs askpass.sh (no key exists or is sent),
#      and a signed commit made the runner's way (bare repo, commit-tree -S, Windows' ssh-keygen).
#   8. The account's registry, read offline, passes the runner's audit rules on this PC.
# Usage (Claude gives the exact line):
#   & ([scriptblock]::Create((irm <url of this file at a commit>))) -Commit <that commit>
# -NoWsl, -TaskWay and -ReportFile are for the automatic test on GitHub's Windows machines (no WSL
# there); the owner's line passes only -Commit.
param([Parameter(Mandatory = $true)][string]$Commit, [switch]$NoWsl, [string]$TaskWay = "", [string]$ReportFile = "")
$ErrorActionPreference = "Stop"
# Module commands (scheduled tasks, firewall) don't see the line above; this makes their errors stop too.
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host "Run PowerShell as administrator." -ForegroundColor Red; return
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { Write-Host "bad commit" -ForegroundColor Red; return }
$env:WSL_UTF8 = "1"
$D = "C:\ProgramData\LRProbe"
$Wsl = "C:\Program Files\WSL\wsl.exe"
$AlpineUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/x86_64/alpine-minirootfs-3.20.3-x86_64.tar.gz"
$AlpineSha = "D4E6FD67DCF75E40C451560AC7265166C2B72A0F38DDC9AAE756A7DE3D1EFA0C"
$report = New-Object Collections.Generic.List[string]
# Not "R": that is a built-in alias (Invoke-History), and aliases win over functions.
function Report($m) { $report.Add($m); Write-Host $m }

Add-Type @"
using System; using System.Runtime.InteropServices;
public static class ProbePeer {
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool ImpersonateNamedPipeClient(IntPtr h);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool RevertToSelf();
  [DllImport("kernel32.dll")] static extern IntPtr GetCurrentThread();
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenThreadToken(IntPtr t, uint a, bool self, out IntPtr tok);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool GetTokenInformation(IntPtr t, int cls, IntPtr buf, int len, out int got);
  [DllImport("advapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool ConvertSidToStringSid(IntPtr sid, out string s);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  public static string ClientSid(IntPtr p) {
    IntPtr tok = IntPtr.Zero;
    if (!ImpersonateNamedPipeClient(p)) return "impersonate failed " + Marshal.GetLastWin32Error();
    try { if (!OpenThreadToken(GetCurrentThread(), 0x0008, true, out tok)) return "token failed " + Marshal.GetLastWin32Error(); }
    finally { RevertToSelf(); }
    IntPtr buf = Marshal.AllocHGlobal(256);
    try {
      int got; if (!GetTokenInformation(tok, 1, buf, 256, out got)) return "info failed " + Marshal.GetLastWin32Error();
      string s; return ConvertSidToStringSid(Marshal.ReadIntPtr(buf), out s) ? s : "sid failed";
    } finally { Marshal.FreeHGlobal(buf); CloseHandle(tok); }
  }
}
"@

# Account rights (log on as a batch job, deny logon) set through Windows' own LSA calls: no policy
# file to edit, and a refusal comes back as an error code instead of being silently ignored.
Add-Type @"
using System; using System.Runtime.InteropServices; using System.Security.Principal;
public static class LsaRights {
  [StructLayout(LayoutKind.Sequential)] public struct US { public ushort Length; public ushort MaximumLength; public IntPtr Buffer; }
  [StructLayout(LayoutKind.Sequential)] public struct OA { public int Length; public IntPtr RootDirectory; public IntPtr ObjectName; public uint Attributes; public IntPtr SecurityDescriptor; public IntPtr SecurityQualityOfService; }
  [DllImport("advapi32.dll")] static extern uint LsaOpenPolicy(IntPtr system, ref OA attr, uint access, out IntPtr handle);
  [DllImport("advapi32.dll")] static extern uint LsaAddAccountRights(IntPtr h, byte[] sid, US[] rights, uint count);
  [DllImport("advapi32.dll")] static extern uint LsaRemoveAccountRights(IntPtr h, byte[] sid, [MarshalAs(UnmanagedType.U1)] bool all, US[] rights, uint count);
  [DllImport("advapi32.dll")] static extern uint LsaEnumerateAccountRights(IntPtr h, byte[] sid, out IntPtr rights, out uint count);
  [DllImport("advapi32.dll")] static extern uint LsaClose(IntPtr h);
  [DllImport("advapi32.dll")] static extern uint LsaFreeMemory(IntPtr p);
  [DllImport("advapi32.dll")] static extern int LsaNtStatusToWinError(uint s);
  static byte[] Sid(string s) { var i = new SecurityIdentifier(s); var b = new byte[i.BinaryLength]; i.GetBinaryForm(b, 0); return b; }
  static IntPtr Open() {
    var a = new OA(); a.Length = Marshal.SizeOf(typeof(OA)); IntPtr h;
    uint r = LsaOpenPolicy(IntPtr.Zero, ref a, 0x811, out h);   // lookup names, create account, view local
    if (r != 0) throw new System.ComponentModel.Win32Exception(LsaNtStatusToWinError(r));
    return h;
  }
  // Returns the Windows error code (0 = done).
  static int Change(string sid, string right, bool add) {
    IntPtr h = Open(); var u = new US[1];
    u[0].Buffer = Marshal.StringToHGlobalUni(right); u[0].Length = (ushort)(right.Length * 2); u[0].MaximumLength = (ushort)(right.Length * 2 + 2);
    try { return LsaNtStatusToWinError(add ? LsaAddAccountRights(h, Sid(sid), u, 1) : LsaRemoveAccountRights(h, Sid(sid), false, u, 1)); }
    finally { Marshal.FreeHGlobal(u[0].Buffer); LsaClose(h); }
  }
  public static int Add(string sid, string right) { return Change(sid, right, true); }
  public static int Remove(string sid, string right) { return Change(sid, right, false); }
  public static bool Has(string sid, string right) {
    IntPtr h = Open();
    try {
      IntPtr p; uint n; uint r = LsaEnumerateAccountRights(h, Sid(sid), out p, out n);
      if (r == 0xC0000034) return false;    // the account has no rights at all
      if (r != 0) throw new System.ComponentModel.Win32Exception(LsaNtStatusToWinError(r));
      try {
        int sz = Marshal.SizeOf(typeof(US));
        for (int i = 0; i < n; i++) {
          var s = (US)Marshal.PtrToStructure(new IntPtr(p.ToInt64() + i * sz), typeof(US));
          if (Marshal.PtrToStringUni(s.Buffer, s.Length / 2) == right) return true;
        }
        return false;
      } finally { LsaFreeMemory(p); }
    } finally { LsaClose(h); }
  }
}
"@

# Native commands with stderr dropped and no exception (Windows PowerShell 5.1 + "Stop" + a
# redirected stderr would throw); returns the exit code.
function Native($exe, [string[]]$a) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try { & $exe @a 2>&1 | Where-Object { $_ -isnot [Management.Automation.ErrorRecord] } | Out-Null } finally { $ErrorActionPreference = $old }
    $LASTEXITCODE
}
function Try-Step([scriptblock]$s) { try { & $s } catch { Write-Host "cleanup step: $($_.Exception.Message)" } }
# A new folder only Administrators and SYSTEM can touch, created with that ACL in one step. Creating
# returns an existing folder unchanged, so the result is checked: someone who slipped one in first
# would own it (nobody can make Administrators the owner without being one).
function Locked-Dir($p) {
    $ds = New-Object Security.AccessControl.DirectorySecurity; $ds.SetAccessRuleProtection($true, $false)
    foreach ($s in "S-1-5-32-544", "S-1-5-18") { $ds.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier $s), "FullControl", "ContainerInherit, ObjectInherit", "None", "Allow"))) }
    $ds.SetOwner((New-Object Security.Principal.SecurityIdentifier "S-1-5-32-544"))
    if (Test-Path $p) { throw "$p already exists" }
    [void][IO.Directory]::CreateDirectory($p, $ds)
    $i = Get-Item -LiteralPath $p -Force; $a = Get-Acl -LiteralPath $p
    $who = @($a.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object -Unique)
    if (($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $a.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne "S-1-5-32-544" -or
        -not $a.AreAccessRulesProtected -or ($who -join ",") -ne "S-1-5-18,S-1-5-32-544") { throw "$p was tampered with while being created" }
}
# Unloads a registry hive mounted under HKU (handles released first; retried, as Audit.ps1 does).
function Unload-Hive($n) {
    for ($i = 0; $i -lt 3; $i++) {
        if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -notcontains $n) { return $true }
        [GC]::Collect(); [GC]::WaitForPendingFinalizers()
        if ((Native "reg.exe" @("unload", "HKU\$n")) -eq 0) { return $true }
        Start-Sleep 2
    }
    $false
}

# Removes an account's profile: its folder first with rmdir (which removes links inside without
# following them), then Windows' entry. Windows keeps a profile loaded after a stored-password task
# ran as the account (its logon stays open in Windows' login service and the account's registry
# can't be unloaded, even by an administrator: seen on Windows 11 Home and Server); such a profile
# (and the real folder behind a temporary profile, Windows' "<SID>.bak" entry) is removed at the next
# restart instead by a one-time SYSTEM task (by SID, only LR* folders), which then deletes itself
# (or expires after 60 days). The account itself can go right away.
# Deletes a folder without following links in it (rmdir removes links themselves); files the account
# locked even against administrators are deleted with backup rights (robocopy /B, links skipped).
function Purge-Dir($p) {
    [void](Native "cmd.exe" @("/c", "rmdir", "/s", "/q", $p))
    if (Test-Path -LiteralPath $p) {
        $empty = Join-Path $env:TEMP ("lr-empty-" + [guid]::NewGuid()); New-Item -ItemType Directory $empty | Out-Null
        [void](Native "robocopy.exe" @($empty, $p, "/MIR", "/B", "/XJ", "/R:1", "/W:1", "/NFL", "/NDL", "/NJH", "/NJS"))
        Remove-Item $empty -Force
        [void](Native "cmd.exe" @("/c", "rmdir", "/s", "/q", $p))
    }
    -not (Test-Path -LiteralPath $p)
}
$ProfileList = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList"
function Remove-Profile($sid) {
    if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw "unexpected SID $sid" }
    $p = Get-CimInstance Win32_UserProfile | Where-Object SID -eq $sid
    if ($p -and -not $p.Loaded -and (Split-Path $p.LocalPath -Leaf) -match '^LR(Box|Helper|Probe)(\..+)?$') {
        if (Purge-Dir $p.LocalPath) {
            try { Remove-CimInstance $p } catch { }
            if (Test-Path "$ProfileList\$sid") { Remove-Item "$ProfileList\$sid" -Recurse -Force }
        }
    }
    $left = @(foreach ($k in $sid, "$sid.bak") { if (Test-Path "$ProfileList\$k") { $k } })
    if (-not $left.Count) { return "removed" }
    foreach ($k in $left) {
        $leaf = Split-Path ([Environment]::ExpandEnvironmentVariables((Get-ItemProperty "$ProfileList\$k").ProfileImagePath)) -Leaf
        if ($leaf -notmatch '^(LR(Box|Helper|Probe)|TEMP)(\..+)?$') { throw "unexpected profile folder $leaf, left alone" }
    }
    Register-ProfileCleanup $sid
    "removed at the next restart"
}
function Register-ProfileCleanup($sid) {
    $cmd = @'
$L = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList'; $done = $true
if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains '__SID__') { $done = $false }
else {
    foreach ($k in '__SID__', '__SID__.bak') {
        if (-not (Test-Path "$L\$k")) { continue }
        $path = [Environment]::ExpandEnvironmentVariables((Get-ItemProperty "$L\$k").ProfileImagePath); $leaf = Split-Path $path -Leaf
        if ($leaf -match '^LR(Box|Helper|Probe)(\..+)?$') {
            if (Test-Path -LiteralPath $path) { cmd.exe /c rmdir /s /q "$path" }
            if (Test-Path -LiteralPath $path) {   # files locked even against administrators: backup rights, links skipped
                $e = Join-Path $env:TEMP ("lr-empty-" + [guid]::NewGuid()); New-Item -ItemType Directory $e | Out-Null
                robocopy.exe $e "$path" /MIR /B /XJ /R:1 /W:1 /NFL /NDL /NJH /NJS | Out-Null; Remove-Item $e -Force
                cmd.exe /c rmdir /s /q "$path"
            }
            if (Test-Path -LiteralPath $path) { $done = $false; continue }
        } elseif ($leaf -notmatch '^TEMP(\..+)?$') { $done = $false; continue }
        Remove-Item "$L\$k" -Recurse -Force
    }
}
if ($done) {
    Unregister-ScheduledTask -TaskPath '\LabelRescueCleanup\' -TaskName 'Profile-__SID__' -Confirm:$false
    $ts = New-Object -ComObject Schedule.Service; $ts.Connect()
    if (-not @($ts.GetFolder('\LabelRescueCleanup').GetTasks(1)).Count) { $ts.GetFolder('\').DeleteFolder('LabelRescueCleanup', 0) }
}
'@
    $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($cmd.Replace("__SID__", $sid)))
    $act = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand $enc"
    $pr = New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount -RunLevel Highest
    $tr = New-ScheduledTaskTrigger -AtStartup; $tr.EndBoundary = (Get-Date).AddDays(60).ToString("s")
    $set = New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -DeleteExpiredTaskAfter (New-TimeSpan -Days 1)
    Register-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName "Profile-$sid" -Action $act -Trigger $tr -Principal $pr -Settings $set -Force | Out-Null
}
# Tasks hidden on purpose: Windows' task store (TaskCache\Tree) has them but they can't be listed.
# Each unlisted entry is opened directly: "file/path not found" is a stale entry Windows leaves behind
# (a dozen on a fresh server); anything else (access denied, in any language) counts as hidden.
function Find-HiddenTasks($ts) {
    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
    function Walk-T($f) { foreach ($t in $f.GetTasks(1)) { $t }; foreach ($s in $f.GetFolders(0)) { Walk-T $s } }
    foreach ($t in Walk-T $ts.GetFolder("\")) { [void]$seen.Add($t.Path) }
    $tree = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Schedule\TaskCache\Tree"
    $keys = $null
    for ($try = 0; $try -lt 2 -and $null -eq $keys; $try++) { try { $keys = @(Get-ChildItem $tree -Recurse -ErrorAction Stop) } catch { Start-Sleep 2 } }
    if ($null -eq $keys) { throw "couldn't read Windows' task store" }
    foreach ($k in $keys) {
        if ($null -eq $k.GetValue("Id")) { continue }
        $path = "\" + $k.Name.Substring($k.Name.IndexOf("TaskCache\Tree\") + 15)
        if ($seen.Contains($path)) { continue }
        $i = $path.LastIndexOf("\"); $parent = if ($i -gt 0) { $path.Substring(0, $i) } else { "\" }; $name = $path.Substring($i + 1)
        try { [void]$ts.GetFolder($parent).GetTask($name); continue }
        catch { $e = $_.Exception; while ($e.InnerException) { $e = $e.InnerException }; if ($e.HResult -in -2147024894, -2147024893) { continue } }
        [pscustomobject]@{ Path = $path; Parent = $parent; Name = $name; Key = $k }
    }
}
function Cleanup {
    Try-Step { Stop-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main" -ErrorAction SilentlyContinue }
    foreach ($t in "Main", "Child") { Try-Step { Unregister-ScheduledTask -TaskPath "\LRProbe\" -TaskName $t -Confirm:$false -ErrorAction SilentlyContinue } }
    Try-Step { Unregister-ScheduledTask -TaskPath "\" -TaskName "LRProbe" -Confirm:$false -ErrorAction SilentlyContinue }   # older probe versions
    Try-Step { $ts = New-Object -ComObject Schedule.Service; $ts.Connect(); if (@($ts.GetFolder("\").GetFolders(0) | Where-Object Name -eq "LRProbe").Count) { $ts.GetFolder("\").DeleteFolder("LRProbe", 0) } }
    Try-Step { Get-NetFirewallRule -DisplayName "LRProbe block out" -ErrorAction SilentlyContinue | Remove-NetFirewallRule }
    foreach ($n in "LRProbeHive", "LRProbeHiveC") { [void](Unload-Hive $n) }
    $u = Get-LocalUser LRProbe -ErrorAction SilentlyContinue
    if ($u) {
        $sid = $u.SID.Value
        # The batch-logon right first (it would outlive the account).
        Try-Step { [void][LsaRights]::Remove($sid, "SeBatchLogonRight") }
        # The profile can only go once Windows has unloaded it, and WSL's service keeps it loaded (and
        # its files open) while it runs: the account's programs and WSL are stopped first (WSL starts
        # again by itself when needed). Windows deletes the profile as SYSTEM; the account goes after.
        Try-Step {
            Get-CimInstance Win32_Process | ForEach-Object {
                $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
                if ($o -and $o.Sid -eq $sid) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
            }
        }
        if (@(Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $sid -and $_.Loaded }).Count) {
            Try-Step { Stop-Service WslService -Force -ErrorAction SilentlyContinue; Start-Sleep 5 }
        }
        $end = (Get-Date).AddSeconds(30)
        while ((Get-Date) -lt $end -and @(Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $sid -and $_.Loaded }).Count) { Start-Sleep 3 }
        $script:profileGone = $null
        Try-Step { $script:profileGone = Remove-Profile $sid }
        if ($script:profileGone) { Try-Step { Remove-LocalUser LRProbe } }
    }
    # rmdir /s removes links without following them (Remove-Item in Windows PowerShell may not).
    if (Test-Path $D) { [void](Native "cmd.exe" @("/c", "rmdir", "/s", "/q", $D)) }
}
# Exact permissions on a key file: Administrators and SYSTEM full control, the given accounts read,
# owner Administrators, nothing inherited. (Windows' ssh-keygen gives the account that made the key
# its own explicit entry, and refuses a key file any other account can read.) If Windows refuses the
# one-step way, icacls does it; either way the result is checked.
function Set-ExactAcl($path, [string[]]$readers) {
    $want = @("S-1-5-32-544", "S-1-5-18") + @($readers)
    try {
        $a = New-Object Security.AccessControl.FileSecurity; $a.SetAccessRuleProtection($true, $false)
        foreach ($s in "S-1-5-32-544", "S-1-5-18") { $a.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier $s), "FullControl", "Allow"))) }
        foreach ($s in $readers) { $a.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier $s), "Read", "Allow"))) }
        $a.SetOwner((New-Object Security.Principal.SecurityIdentifier "S-1-5-32-544"))
        [IO.File]::SetAccessControl($path, $a)
    } catch {
        Write-Host "  (permissions on $(Split-Path $path -Leaf) set with icacls instead: $($_.Exception.Message))"
        [void](Native "icacls.exe" @($path, "/setowner", "*S-1-5-32-544"))
        [void](Native "icacls.exe" (@($path, "/inheritance:r", "/grant:r", "*S-1-5-32-544:F", "*S-1-5-18:F") + @($readers | ForEach-Object { "*${_}:R" })))
        foreach ($r in (Get-Acl -LiteralPath $path).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
            $s = $r.IdentityReference.Value
            if ($want -notcontains $s) { [void](Native "icacls.exe" @($path, "/remove:g", "*$s")); [void](Native "icacls.exe" @($path, "/remove:d", "*$s")) }
        }
    }
    $acl = Get-Acl -LiteralPath $path
    $bad = @()
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne "S-1-5-32-544") { $bad += "owner" }
    if (-not $acl.AreAccessRulesProtected) { $bad += "inherited" }
    foreach ($r in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        $s = $r.IdentityReference.Value
        if ($r.AccessControlType -ne "Allow" -or $want -notcontains $s) { $bad += "entry $s" }
        elseif ($readers -contains $s -and ($r.FileSystemRights -band [Security.AccessControl.FileSystemRights]"Write, Delete, ChangePermissions, TakeOwnership")) { $bad += "$s can write" }
    }
    if ($bad.Count) { throw "couldn't set exact permissions on ${path}: $($bad -join ', ')" }
}
# What Cleanup couldn't remove (empty when everything is gone).
function Leftovers {
    $l = @()
    $u = Get-LocalUser LRProbe -ErrorAction SilentlyContinue
    if ($u) { $l += "the account LRProbe"; if (@(Get-CimInstance Win32_UserProfile | Where-Object SID -eq $u.SID.Value).Count) { $l += "its profile folder" } }
    if (Get-ScheduledTask -TaskPath "\" -TaskName "LRProbe" -ErrorAction SilentlyContinue) { $l += "the task LRProbe" }
    if (Get-ScheduledTask -TaskPath "\LRProbe\" -ErrorAction SilentlyContinue) { $l += "tasks in \LRProbe" }
    if (Get-NetFirewallRule -DisplayName "LRProbe block out" -ErrorAction SilentlyContinue) { $l += "the firewall rule" }
    foreach ($n in "LRProbeHive", "LRProbeHiveC") { if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $n) { $l += "registry mount $n" } }
    if (Test-Path $D) { $l += $D }
    $l
}

# The same rules as Audit.ps1's Check-Hive, reporting what a fresh background account's registry holds.
function Hive-Report($user, $classes, [bool]$live) {
    $HKU = [Microsoft.Win32.Registry]::Users; $bad = @()
    $k = $HKU.OpenSubKey("$user\Environment")
    if ($k) { foreach ($n in $k.GetValueNames()) {
        $v = [string]$k.GetValue($n, "", [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
        Report "hive: Environment $n = $v"
        $ok = ($n -in "TEMP", "TMP" -and $v -match '^%USERPROFILE%\\AppData\\Local\\Temp$') -or
              ($n -eq "Path" -and $v -match '^%USERPROFILE%\\AppData\\Local\\Microsoft\\WindowsApps;?$') -or ($n -match '^OneDrive(Consumer|Commercial)?$' -and $v -match '^(%USERPROFILE%\\OneDrive)?$')   # Windows gives every new account these
        if (-not $ok) { $bad += "Environment $n" } }; $k.Dispose() }
    foreach ($p in "Software\Microsoft\.NETFramework", "Software\Wow6432Node\Microsoft\.NETFramework", "Software\Microsoft\Windows NT\CurrentVersion\AppCompatFlags\Layers", $(if (-not $live) { "Software\Classes" })) {
        if (-not $p) { continue }   # live, Software\Classes is only a link to the classes hive (as in Audit.ps1)
        $k = $HKU.OpenSubKey("$user\$p"); if ($k) { if ($k.ValueCount -or $k.SubKeyCount) { $bad += $p; Report "hive: $p has $($k.ValueCount) values, subkeys: $($k.GetSubKeyNames() -join ', ')" }; $k.Dispose() }
    }
    if ($classes) { $k = $HKU.OpenSubKey($classes); if ($k) { $names = $k.GetSubKeyNames(); Report "hive: classes keys: $($names -join ', ')"; $bad += @($names | Where-Object { $_ -ne "Local Settings" } | ForEach-Object { "classes $_" }); $k.Dispose() } }
    $k = $HKU.OpenSubKey("$user\Software\Microsoft\Windows\CurrentVersion\Lxss"); if ($k) { if ($k.SubKeyCount) { $bad += "Lxss distros" }; $k.Dispose() }
    $bad
}

$askOk = $false
try {
    Report "Label Rescue PC runner probe, commit $Commit"
    Report "Windows: $((Get-CimInstance Win32_OperatingSystem).Caption) $((Get-CimInstance Win32_OperatingSystem).BuildNumber)"
    $cs = Get-CimInstance Win32_ComputerSystem
    Report "PC: $([Math]::Round($cs.TotalPhysicalMemory / 1GB)) GB memory, $($cs.NumberOfLogicalProcessors) logical processors"
    if ($NoWsl) { Report "WSL: not tested (-NoWsl)" }
    elseif (-not (Test-Path $Wsl)) { Report "RESULT: WSL is not installed. Run 'wsl --install --no-distribution', restart, then run this test again."; return }
    else { Report "WSL: $((& $Wsl --version | Select-String 'WSL' | Select-Object -First 1) -as [string])" }
    $GitExe = "C:\Program Files\Git\cmd\git.exe"
    Report "Git: $(if (Test-Path $GitExe) { 'installed' } else { 'NOT installed (the installer will need it)' })"
    # The runner's per-account blocks only work while Windows Firewall is on.
    $fwOff = @(Get-NetFirewallProfile | Where-Object { $_.Enabled -eq "False" } | ForEach-Object { $_.Name })
    Report "Windows Firewall: $(if ($fwOff.Count) { 'OFF for ' + ($fwOff -join ', ') + ' (the runner needs it on)' } else { 'on' })"
    Report "Hyper-V firewall for WSL: $(if (-not (Get-Command Get-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue)) { 'NOT available' } elseif (@(Get-NetFirewallHyperVVMSetting -Name '{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}' -ErrorAction SilentlyContinue).Count) { 'available' } else { 'available, no WSL setting yet' })"

    # 5. Syntax of every runner script at the commit.
    $base = "https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/$Commit/tools/pc-runner/windows"
    foreach ($f in "Install-Runner.ps1", "Helper.ps1", "BoxRun.ps1", "BoxReset.ps1", "Audit.ps1", "Update-Wsl.ps1", "get-installer.ps1", "Probe-Wsl.ps1", "Uninstall-Runner.ps1") {
        $src = Invoke-RestMethod "$base/$f"; $tokens = $null; $errs = $null
        [void][Management.Automation.Language.Parser]::ParseInput($src, [ref]$tokens, [ref]$errs)
        Report ("syntax ${f}: " + $(if ($errs.Count) { ($errs | ForEach-Object { "line $($_.Extent.StartLineNumber): $($_.Message)" }) -join "; " } else { "ok" }))
    }

    Cleanup
    $left = @(Leftovers)
    if ($left.Count) { Report "RESULT: an earlier test left things that couldn't be removed yet: $($left -join '; '). Restart the PC and run the test again."; return }
    Locked-Dir $D

    $ProgressPreference = "SilentlyContinue"
    if ($NoWsl) { "" | Set-Content "$D\nowsl" }
    else {
        Invoke-WebRequest -UseBasicParsing $AlpineUrl -OutFile "$D\alpine.tar.gz"
        if ((Get-FileHash "$D\alpine.tar.gz" -Algorithm SHA256).Hash -ne $AlpineSha) { Report "RESULT: test image download didn't match its checksum."; return }
    }

    # Temporary account (random password, never shown), allowed to run as a batch job.
    $b = New-Object byte[] 30; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
    $pwPlain = [Convert]::ToBase64String($b) + "aA1!"
    New-LocalUser LRProbe -Password (ConvertTo-SecureString $pwPlain -AsPlainText -Force) -Description "Label Rescue probe (temporary)" | Out-Null
    $sid = (Get-LocalUser LRProbe).SID.Value
    $e = [LsaRights]::Add($sid, "SeBatchLogonRight")
    Report "batch logon right: $(if ($e) { "FAILED, Windows error $e ($((New-Object ComponentModel.Win32Exception $e).Message))" } elseif ([LsaRights]::Has($sid, "SeBatchLogonRight")) { 'granted (ok)' } else { 'NOT granted (no error reported)' })"

    # The signing key (admin-owned, readable by the account) and the prompt-recording askpass.sh.
    New-Item -ItemType Directory -Force "$D\key" | Out-Null
    [void](Native "C:\Windows\System32\OpenSSH\ssh-keygen.exe" @("-q", "-t", "ed25519", "-N", '""', "-f", "$D\key\k"))
    "#!/bin/sh`nprintf '%s\n' `"`$1`" >> C:/ProgramData/LRProbe/askpass.txt`nexit 1`n" | Set-Content "$D\askpass.sh" -Encoding ASCII -NoNewline

    # The account's script (admin-owned, read-only to it); it writes only out.txt and askpass.txt.
    @'
$ErrorActionPreference = "Continue"; $env:WSL_UTF8 = "1"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$o = "C:\ProgramData\LRProbe\out.txt"; function W($m) { Add-Content $o $m }
$wsl = "C:\Program Files\WSL\wsl.exe"; $g = "C:\Program Files\Git\cmd\git.exe"
if (-not (Test-Path "C:\ProgramData\LRProbe\phase2")) {
    W "phase1 profile=$env:USERPROFILE"
    if (Test-Path $g) {
        # Git's credential prompt as this account (askpass.sh only records it; no key exists here).
        $env:GIT_ASKPASS = "C:/ProgramData/LRProbe/askpass.sh"; $env:GIT_TERMINAL_PROMPT = "0"
        & $g -c credential.helper= -c credential.useHttpPath=true -c filter.lfs.process= -c filter.lfs.required=false ls-remote https://github.com/ExTr3Me-Cobra/labelrescue-jobs.git HEAD 2>&1 | Out-Null
        # A signed commit made the runner's way: bare repo, temporary index, commit-tree -S, Windows' ssh-keygen.
        $rp = "$env:TEMP\lrp-repo"; Remove-Item $rp -Recurse -Force -ErrorAction SilentlyContinue
        & $g init -q --bare $rp 2>&1 | Out-Null
        $env:GIT_INDEX_FILE = "$env:TEMP\lrp-idx"
        $t = (& $g -C $rp write-tree 2>$null | Select-Object -First 1)
        $go = @(& $g -C $rp -c gpg.format=ssh -c gpg.ssh.program=C:/Windows/System32/OpenSSH/ssh-keygen.exe -c "user.signingkey=C:\ProgramData\LRProbe\key\k" -c user.name=p -c user.email=p@localhost commit-tree -S $t -m probe 2>&1 |
               ForEach-Object { if ($_ -is [Management.Automation.ErrorRecord]) { $_.Exception.Message } else { "$_" } })
        $c = $go | Where-Object { $_ -match '^[0-9a-f]{40}$' } | Select-Object -Last 1
        $sig = $c -and ((& $g -C $rp cat-file -p "$c" 2>$null) -match '^gpgsig ')
        W "git-sign $(if ($sig) { 'ok' } else { "FAILED $(($go | Where-Object { $_ }) -join ' / ')" })"
        Remove-Item Env:\GIT_INDEX_FILE
    }
    exit
}
W "phase2 profile=$env:USERPROFILE"
$nowsl = Test-Path "C:\ProgramData\LRProbe\nowsl"
if (-not $nowsl) {
$dir = Join-Path $env:USERPROFILE "AppData\Local\lrprobe"; New-Item -ItemType Directory -Force $dir | Out-Null
$r = & $wsl --import lrprobe $dir "C:\ProgramData\LRProbe\alpine.tar.gz" --version 2 2>&1; W "import exit=$LASTEXITCODE $($r -join ' ')"
$r = & $wsl -d lrprobe --exec /bin/sh -c 'echo RUN-OK; for d in /sys/class/net/*; do echo NET-$(basename $d)=$(cat $d/operstate); done; id -u' 2>&1; W "run exit=$LASTEXITCODE $($r -join ' | ')"
# wsl.exe with a cleared environment (as BoxRun runs it).
$psi = New-Object Diagnostics.ProcessStartInfo $wsl; $psi.Arguments = "-d lrprobe --exec /bin/echo CLEAN-OK"; $psi.UseShellExecute = $false
$psi.RedirectStandardOutput = $true; $psi.EnvironmentVariables.Clear(); $psi.EnvironmentVariables["SystemRoot"] = $env:SystemRoot; $psi.EnvironmentVariables["WSL_UTF8"] = "1"
$p = [Diagnostics.Process]::Start($psi); $out = $p.StandardOutput.ReadToEnd(); [void]$p.WaitForExit(60000); W "clean-env $($out.Trim())"
# Windows PowerShell + "Stop" + stderr redirect (the runner scripts avoid it; this records the behaviour).
$ErrorActionPreference = "Stop"; try { & $wsl --unregister no-such-box 2>$null | Out-Null; W "stderr-redirect no-throw" } catch { W "stderr-redirect throws" }; $ErrorActionPreference = "Continue"
}
# Signing with Windows' ssh-keygen and the admin-owned key (in TEMP, as git does).
"probe" | Set-Content "$env:TEMP\lrp-msg.txt"; Remove-Item "$env:TEMP\lrp-msg.txt.sig" -ErrorAction SilentlyContinue
$so = @(& "C:\Windows\System32\OpenSSH\ssh-keygen.exe" -Y sign -n git -f "C:\ProgramData\LRProbe\key\k" "$env:TEMP\lrp-msg.txt" 2>&1 |
       ForEach-Object { if ($_ -is [Management.Automation.ErrorRecord]) { $_.Exception.Message } else { "$_" } })
W "sign exit=$LASTEXITCODE sig=$(Test-Path "$env:TEMP\lrp-msg.txt.sig") $(($so | Where-Object { $_ }) -join ' / ')"
# Starting (and reading) a task in a folder whose ACL lets this account run it.
try { Start-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Child"; W "task-start ok state=$((Get-ScheduledTask -TaskPath '\LRProbe\' -TaskName 'Child').State)" } catch { W "task-start failed $($_.Exception.Message)" }
# The firewall's per-account outbound block (the admin added it for this account).
try { Invoke-WebRequest "https://github.com" -UseBasicParsing -TimeoutSec 15 | Out-Null; W "firewall REACHED github" } catch { W "firewall blocked" }
$c = New-Object System.IO.Pipes.NamedPipeClientStream(".", "LRProbePipe", [IO.Pipes.PipeDirection]::InOut, [IO.Pipes.PipeOptions]::None, [Security.Principal.TokenImpersonationLevel]::Identification)
try { $c.Connect(15000); $w = New-Object IO.BinaryWriter($c); $w.Write([int32]0x5842524C); $w.Flush(); Start-Sleep 3; $c.Dispose(); W "pipe sent" } catch { W "pipe error $($_.Exception.Message)" }
if (-not $nowsl) {
    & $wsl --unregister lrprobe 2>&1 | Out-Null; & $wsl --shutdown 2>&1 | Out-Null
    $l = & $wsl --list --running --quiet 2>&1; W "list-running exit=$LASTEXITCODE [$((($l | ForEach-Object { "$_" -replace "`0", '' }) -join ' / ').Trim())]"
}
W "end"
'@ | Set-Content "$D\inner.ps1" -Encoding ASCII
    Set-Content "$D\out.txt" "" -Encoding ASCII; Set-Content "$D\askpass.txt" "" -Encoding ASCII
    icacls $D /grant "*${sid}:(OI)(CI)RX" | Out-Null
    icacls "$D\key" /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${sid}:(OI)(CI)R" /T | Out-Null
    foreach ($f in "$D\key\k", "$D\key\k.pub") { Set-ExactAcl $f @($sid) }
    icacls "$D\out.txt" /grant "*${sid}:(M)" | Out-Null; icacls "$D\askpass.txt" /grant "*${sid}:(M)" | Out-Null

    # What decides whether background tasks can be made here.
    $pol = Get-ItemProperty "HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System" -ErrorAction SilentlyContinue
    Report "running as: $([Security.Principal.WindowsIdentity]::GetCurrent().Name); EnableLUA=$($pol.EnableLUA) TypeOfAdminApprovalMode=$($pol.TypeOfAdminApprovalMode) (2 = Administrator protection)"
    $av = @(Get-CimInstance -Namespace "root/SecurityCenter2" -ClassName AntiVirusProduct -ErrorAction SilentlyContinue | ForEach-Object { $_.displayName }) -join ", "
    Report "antivirus: $(if ($av) { $av } else { 'none reported' })"
    $lsa = Get-ItemProperty "HKLM:\SYSTEM\CurrentControlSet\Control\Lsa" -ErrorAction SilentlyContinue
    Report "no stored credentials policy (disabledomaincreds): $($lsa.disabledomaincreds)"
    Report "batch logon right still there before the tasks: $([LsaRights]::Has($sid, "SeBatchLogonRight"))"

    # A SYSTEM task first (the one phase 2 starts; registering it shows whether tasks can be made at all).
    $ts = New-Object -ComObject Schedule.Service; $ts.Connect()
    $ca = New-ScheduledTaskAction -Execute "cmd.exe" -Argument "/c echo child> C:\ProgramData\LRProbe\child.txt"
    $sysOk = $false
    try { Register-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Child" -Action $ca -Principal (New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount) -Force | Out-Null; $sysOk = $true; Report "task as SYSTEM: ok" }
    catch { Report "task as SYSTEM: FAILED $($_.Exception.Message) (0x$('{0:X8}' -f $_.Exception.HResult))" }

    # The background account's task, made each of the ways Windows offers until one works (the
    # installer then uses that way). S4U keeps no password; "password" stores the account's password.
    $exe = "C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe"; $arg = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File $D\inner.ps1"
    $action = New-ScheduledTaskAction -Execute $exe -Argument $arg
    $settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
    $ways = [ordered]@{
        "S4U (PowerShell)" = { Register-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main" -Action $action -Settings $settings -Force `
                                   -Principal (New-ScheduledTaskPrincipal -UserId "LRProbe" -LogonType S4U -RunLevel Limited) | Out-Null }
        "S4U (COM)" = {
            $td = $ts.NewTask(0); $td.Principal.UserId = "LRProbe"; $td.Principal.LogonType = 2; $td.Principal.RunLevel = 0
            $td.Settings.ExecutionTimeLimit = "PT10M"; $td.Settings.DisallowStartIfOnBatteries = $false; $td.Settings.StopIfGoingOnBatteries = $false
            $a = $td.Actions.Create(0); $a.Path = $exe; $a.Arguments = $arg
            $f = try { $ts.GetFolder("\LRProbe") } catch { $ts.GetFolder("\").CreateFolder("LRProbe") }
            [void]$f.RegisterTaskDefinition("Main", $td, 6, "LRProbe", $null, 2) }
        "S4U (schtasks)" = {
            # (with a time limit and no keyboard: an earlier run seemed to stop here)
            $psi = New-Object Diagnostics.ProcessStartInfo "$env:SystemRoot\System32\schtasks.exe"
            $psi.Arguments = "/create /tn \LRProbe\Main /tr `"$exe $arg`" /sc once /st 23:59 /ru LRProbe /np /f"
            $psi.UseShellExecute = $false; $psi.RedirectStandardInput = $true; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
            $p = [Diagnostics.Process]::Start($psi); $p.StandardInput.Close()
            $ot = $p.StandardOutput.ReadToEndAsync(); $et = $p.StandardError.ReadToEndAsync()
            if (-not $p.WaitForExit(60000)) { try { $p.Kill() } catch { }; throw "schtasks didn't finish in 60 s" }
            if ($p.ExitCode) { throw "schtasks exit $($p.ExitCode): $($ot.Result) $($et.Result)" } }
        "password (PowerShell)" = { Register-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main" -Action $action -Settings $settings -Force `
                                        -User "LRProbe" -Password $pwPlain -RunLevel Limited | Out-Null }
    }
    $taskWay = $null
    foreach ($w in $ways.Keys) {
        if ($TaskWay -and $w -notlike "$TaskWay*") { continue }
        try { & $ways[$w]; $taskWay = $w; Report "background task, ${w}: ok"; break }
        catch { Report "background task, ${w}: FAILED $($_.Exception.Message -replace '\s+', ' ') (0x$('{0:X8}' -f $_.Exception.HResult))" }
    }
    if (-not $taskWay) { Report "RESULT: Windows refused every way of making the background account's task (see the lines above)."; return }
    if (-not $sysOk) { Report "RESULT: Windows refused a SYSTEM task (the runner's audit needs one; see above)."; return }
    function Wait-Line($pat, $sec) { $end = (Get-Date).AddSeconds($sec); while ((Get-Date) -lt $end) { if ((Get-Content "$D\out.txt") -match $pat) { return $true }; Start-Sleep 2 }; $false }
    function Wait-Idle($sec) { $end = (Get-Date).AddSeconds($sec); while ((Get-Date) -lt $end -and (Get-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main").State -eq "Running") { Start-Sleep 2 } }

    # 1. Phase 1: the background account runs at all, gets a normal profile; git as that account.
    Start-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main"
    if (-not (Wait-Line '^phase1' 120)) { Report "RESULT: the background account's task didn't run (S4U)."; return }
    Wait-Idle 120
    $prof = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $sid).LocalPath
    Report "profile: $prof"
    if (-not $prof -or $prof -like "*TEMP*") { Report "RESULT: the background account got no normal profile."; return }
    if (Test-Path $GitExe) {
        $ask = @(Get-Content "$D\askpass.txt" | Where-Object { $_ })
        Report "git prompt (as the account): $(if ($ask.Count) { "'" + $ask[0] + "'" } else { 'askpass.sh was NOT run' })"
        $askOk = $ask.Count -and $ask[0] -ceq "Username for 'https://github.com/ExTr3Me-Cobra/labelrescue-jobs.git': " -and ((Get-Content "$D\out.txt") -match '^git-sign ok')
    } else { $askOk = $true; Report "git: not tested (no Git yet)" }

    # 2. Lock the profile like the installer does, with networking off.
    "[wsl2]`nnetworkingMode=none`nguiApplications=false`nswap=0`n" | Set-Content "$prof\.wslconfig" -Encoding ASCII
    icacls "$prof\.wslconfig" /setowner "*S-1-5-32-544" | Out-Null
    icacls "$prof\.wslconfig" /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${sid}:R" | Out-Null
    icacls $prof /setowner "*S-1-5-32-544" | Out-Null
    icacls $prof /remove:g "*$sid" | Out-Null      # as the installer: Modify on the profile root, not Full control
    icacls $prof /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${sid}:(OI)(CI)M" | Out-Null
    foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lrprobe") {
        New-Item -ItemType Directory -Force "$prof\$sub" | Out-Null; icacls "$prof\$sub" /grant "*${sid}:(OI)(CI)M" | Out-Null
    }
    # 6. A task the account may start (by folder path), and its firewall block.
    $ts.GetFolder("\LRProbe").GetTask("Child").SetSecurityDescriptor("D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;GRGX;;;$sid)", 0)
    New-NetFirewallRule -DisplayName "LRProbe block out" -Direction Outbound -Action Block -LocalUser "D:(A;;CC;;;$sid)" | Out-Null
    New-Item "$D\phase2" -ItemType File | Out-Null

    # 4. Pipe server (the helper's side), then phase 2.
    $sec = New-Object IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object IO.Pipes.PipeAccessRule((New-Object Security.Principal.SecurityIdentifier $sid), "ReadWrite", "Allow")))
    $srv = New-Object IO.Pipes.NamedPipeServerStream("LRProbePipe", [IO.Pipes.PipeDirection]::InOut, 1, [IO.Pipes.PipeTransmissionMode]::Byte, [IO.Pipes.PipeOptions]::Asynchronous, 4096, 4096, $sec)
    $second = $true; try { (New-Object IO.Pipes.NamedPipeServerStream("LRProbePipe", [IO.Pipes.PipeDirection]::InOut, 1)).Dispose() } catch { $second = $false }
    Report "pipe single instance: $(if ($second) { 'NO (a second copy was allowed)' } else { 'ok' })"
    Start-ScheduledTask -TaskPath "\LRProbe\" -TaskName "Main"
    $wait = $srv.WaitForConnectionAsync()
    if ($wait.Wait(240000)) {
        $br = New-Object IO.BinaryReader($srv)
        $hello = $br.ReadInt32()
        $got = [ProbePeer]::ClientSid($srv.SafePipeHandle.DangerousGetHandle())
        Report "pipe client: $(if ($hello -eq 0x5842524C -and $got -eq $sid) { 'identified as the probe account (ok)' } else { "NOT identified ($got)" })"
    } else { Report "pipe client: never connected" }
    $srv.Dispose()
    [void](Wait-Line '^end' 180)
    Wait-Idle 120
    Get-Content "$D\out.txt" | Where-Object { $_ -match '\S' } | ForEach-Object { Report "box: $_" }
    Report "child task ran: $(Test-Path "$D\child.txt")"
    $out = Get-Content "$D\out.txt" -Raw
    $prof2Ok = ($out -match ('phase2 profile=' + [regex]::Escape($prof) + '\r?\n'))
    # Only lo may be up (WSL's kernel always lists idle bond0/dummy0/sit0/tunl0), and lo must be up.
    # (wsl.exe arguments carry no double quotes: Windows PowerShell 5.1 doesn't escape them.)
    $ifs = @([regex]::Matches($out, 'NET-([A-Za-z0-9._-]+)=([a-z]*)') | ForEach-Object { "$($_.Groups[1].Value)=$($_.Groups[2].Value)" })
    $net = $ifs -join ' '
    $netOk = ($ifs -contains 'lo=unknown' -or $ifs -contains 'lo=up') -and -not @($ifs | Where-Object { $_ -notlike 'lo=*' -and $_ -notlike '*=down' }).Count
    if (-not $NoWsl) { Report "network inside: $(if ($netOk) { 'only loopback up (ok)' } else { "NOT as expected: $net" })" }

    # 8. The account's registry, for information: the runner's audit compares the box account's
    #    registry with what it held when the installer made it (it differs from PC to PC).
    $end = (Get-Date).AddSeconds(120)
    while ((Get-Date) -lt $end -and @(Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $sid -and $_.Loaded }).Count) { Start-Sleep 3 }
    $bad = $null; $HKUn = [Microsoft.Win32.Registry]::Users.GetSubKeyNames()
    if ($HKUn -contains $sid) {
        if ($HKUn -contains "${sid}_Classes") { $bad = @(Hive-Report $sid "${sid}_Classes" $true) } else { Report "registry audit: the account's classes hive isn't loaded" }
        Report "registry: read live (the profile was still loaded)"
    } elseif ((Native "reg.exe" @("load", "HKU\LRProbeHive", "$prof\NTUSER.DAT")) -eq 0) {
        $uc = "$prof\AppData\Local\Microsoft\Windows\UsrClass.dat"
        $haveC = (Test-Path $uc) -and (Native "reg.exe" @("load", "HKU\LRProbeHiveC", $uc)) -eq 0
        try { if ($haveC) { $bad = @(Hive-Report "LRProbeHive" "LRProbeHiveC" $false) } else { Report "registry audit: couldn't load UsrClass.dat (exists: $(Test-Path $uc))" } }
        finally { if (-not (Unload-Hive "LRProbeHiveC") -or -not (Unload-Hive "LRProbeHive")) { Report "registry: a probe mount couldn't be unloaded" } }
    } else { Report "registry audit: couldn't load the account's registry offline" }
    if ($null -ne $bad) {
        Report "registry of a fresh account: $(if (-not $bad.Count) { 'nothing beyond the usual' } else { 'also has ' + ($bad -join '; ') + ' (fine: the audit records each PC''s own starting point)' })"
    }

    # Tasks the runner's audit couldn't open on this PC (it would stop the runner for each).
    $hiddenT = $null
    try { $tsP = New-Object -ComObject Schedule.Service; $tsP.Connect(); $hiddenT = @(Find-HiddenTasks $tsP | ForEach-Object { $_.Path }) } catch { Report "task check error: $($_.Exception.Message)" }
    Report "tasks the audit can't open: $(if ($null -eq $hiddenT) { 'unknown' } elseif (-not $hiddenT.Count) { 'none (ok)' } else { ($hiddenT -join ', ') + ' (the audit would stop the runner; tell Claude)' })"
    $wslOk = $NoWsl -or (($out -match 'import exit=0') -and ($out -match 'RUN-OK') -and $netOk -and ($out -match 'clean-env CLEAN-OK'))
    $ok = $wslOk -and -not $fwOff.Count -and $prof2Ok -and (-not $second) -and (($report -join "`n") -match 'identified as the probe account') -and
          ($out -match 'sign exit=0 sig=True') -and ($out -match 'task-start ok') -and (Test-Path "$D\child.txt") -and
          ($out -match 'firewall blocked') -and $askOk -and ($null -ne $hiddenT) -and -not $hiddenT.Count
    Report "background task way that worked: $taskWay"
    Report ("RESULT: " + $(if ($ok) { "PASS. The PC can host the runner." } else { "FAIL (see the lines above)." }))
} catch {
    Report "RESULT: the test stopped: $($_.Exception.Message)"
} finally {
    try { Cleanup } catch { Report "cleanup error: $($_.Exception.Message)" }
    $left = @(Leftovers)
    if ($left.Count) { Report "CLEANUP INCOMPLETE, still there: $($left -join '; '). Run the test line again later (it cleans up first), or tell Claude." }
    else { Report "Cleanup done (temporary account, tasks, firewall rule and files removed; its profile folder $(if ($script:profileGone -eq 'removed') { 'too' } else { 'at the next restart, by itself' }))." }
    if ($ReportFile) { $report | Set-Content $ReportFile -Encoding UTF8 }
    Write-Host ""
    Write-Host "Copy everything above (or take a screenshot) and send it to Claude." -ForegroundColor Cyan
}
