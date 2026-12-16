# Removes everything the PC runner's installer (Install-Runner.ps1) and its test (Probe-Wsl.ps1)
# added to this PC, and puts back the Windows settings they changed. Safe to run more than once, and
# on a PC where only the test ran or the install stopped halfway. Run as administrator.
#   - stops and removes the scheduled tasks (\LabelRescue\..., \LRProbe\...)
#   - copies the runner's job results to Documents\LabelRescue runner results (if there are any)
#   - removes the accounts LRHelper, LRBox, LRProbe: their logon rights, profiles (with the box's
#     WSL disk and its locked .wslconfig) and the accounts themselves
#   - removes the firewall rules, puts back the WSL firewall setting and the WebClient service
#   - deletes C:\Program Files\LabelRescueRunner, C:\LabelRescueRunner (including the GitHub keys),
#     C:\ProgramData\LabelRescueRunner, C:\ProgramData\LRProbe
#   - asks before removing Git (only if the installer put it there) and WSL itself
# Usage (Claude gives the exact line):
#   & ([scriptblock]::Create(<this file, fingerprint-checked>))
# -KeepPrograms: don't ask about Git and WSL, keep them (the automatic test uses it).
param([switch]$KeepPrograms)
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host "Run PowerShell as administrator." -ForegroundColor Red; return
}
$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Probe   = "C:\ProgramData\LRProbe"
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$WslHyperVId = "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}"
$Users   = "LRHelper", "LRBox", "LRProbe"
$Rights  = "SeBatchLogonRight", "SeDenyInteractiveLogonRight", "SeDenyRemoteInteractiveLogonRight"
$script:problems = 0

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

function Step($what, [scriptblock]$s) {
    try { $r = & $s; Write-Host "ok    $what$(if ($r) { ": $r" })" }
    catch { $script:problems++; Write-Host "PROBLEM $what : $($_.Exception.Message)" -ForegroundColor Yellow }
}
function Wait-For([scriptblock]$c, [int]$sec) { $end = (Get-Date).AddSeconds($sec); while ((Get-Date) -lt $end) { if (& $c) { return $true }; Start-Sleep 2 }; [bool](& $c) }
function Native($exe, [string[]]$a) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try { & $exe @a 2>&1 | Where-Object { $_ -isnot [Management.Automation.ErrorRecord] } | Out-Null } finally { $ErrorActionPreference = $old }
    $LASTEXITCODE
}
# Deletes a folder without following links inside it; takes ownership first if that's needed.
function Remove-Folder($p) {
    if (-not (Test-Path -LiteralPath $p)) { return "not there" }
    [void](Native "cmd.exe" @("/c", "rmdir", "/s", "/q", $p))
    if (Test-Path -LiteralPath $p) {
        [void](Native "icacls.exe" @($p, "/setowner", "*S-1-5-32-544", "/T", "/C", "/Q"))
        [void](Native "icacls.exe" @($p, "/grant", "*S-1-5-32-544:(OI)(CI)F", "/T", "/C", "/Q"))
        [void](Native "cmd.exe" @("/c", "rmdir", "/s", "/q", $p))
    }
    if (Test-Path -LiteralPath $p) { throw "some files are still in use (restart the PC and run this again)" }
    "removed"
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
function Sid-Of($name) { $u = Get-LocalUser $name -ErrorAction SilentlyContinue; if ($u) { $u.SID.Value } }

Write-Host "Removing the Label Rescue PC runner and its test from this PC" -ForegroundColor Cyan

# Read what the installer saved before anything is deleted.
$before = @{}
if (Test-Path "$Flags\before.txt") { Get-Content "$Flags\before.txt" | ForEach-Object { $k, $v = $_ -split "=", 2; $before[$k] = $v } }
$gitByRunner = Test-Path "$Flags\git-installed-by-runner.txt"

# Windows Update's restart setting back to what it was before the runner (if the runner set it).
$auBefore = if (Test-Path "$Flags\au-before.txt") { (Get-Content "$Flags\au-before.txt" -TotalCount 1).Trim() } else { $null }
# 1. Tasks: turn off and stop, so nothing starts again while this runs.
$ts = New-Object -ComObject Schedule.Service; $ts.Connect()
function Folder-Tasks($path) { try { @($ts.GetFolder($path).GetTasks(1)) } catch { @() } }
Step "stop the runner's tasks" {
    $n = 0
    foreach ($f in "\LabelRescue", "\LRProbe") { foreach ($t in Folder-Tasks $f) { $t.Enabled = $false; try { $t.Stop(0) } catch { }; $n++ } }
    "$n"
}
# The box account's own reset (unregisters its WSL box and shuts its WSL down), if it's installed.
Step "reset the box" {
    $t = Folder-Tasks "\LabelRescue" | Where-Object { $_.Name -eq "BoxReset" }
    if (-not $t) { return "not installed" }
    $t.Enabled = $true; [void]$t.Run($null); Start-Sleep 5
    $end = (Get-Date).AddMinutes(5); while ((Get-Date) -lt $end -and $t.State -eq 4) { Start-Sleep 3 }
    "done"
}
# Anything still running as the runner's accounts.
Step "stop the runner accounts' programs" {
    $sids = @($Users | ForEach-Object { Sid-Of $_ } | Where-Object { $_ }); $n = 0
    if ($sids.Count) {
        Get-CimInstance Win32_Process | ForEach-Object {
            $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
            if ($o -and $o.Sid -in $sids) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $n++ }
        }
    }
    "$n stopped"
}
Step "remove the tasks" {
    $n = 0
    foreach ($f in "\LabelRescue", "\LRProbe") {
        foreach ($t in Folder-Tasks $f) { $ts.GetFolder($f).DeleteTask($t.Name, 0); $n++ }
        if (@($ts.GetFolder("\").GetFolders(0) | Where-Object { "\" + $_.Name -eq $f }).Count) { $ts.GetFolder("\").DeleteFolder($f.TrimStart("\"), 0) }
    }
    foreach ($t in Folder-Tasks "\") { if ($t.Name -eq "LRProbe") { $ts.GetFolder("\").DeleteTask("LRProbe", 0); $n++ } }   # an older test version's task
    # Any other task that runs as a runner account (a box that broke out could have made one).
    $sids = @($Users | ForEach-Object { Sid-Of $_ } | Where-Object { $_ })
    function Walk-Tasks($f) { foreach ($t in $f.GetTasks(1)) { $t }; foreach ($sub in $f.GetFolders(0)) { Walk-Tasks $sub } }
    foreach ($t in @(Walk-Tasks $ts.GetFolder("\"))) {
        $uid = ([xml]$t.Xml).Task.Principals.Principal.UserId
        if ($uid -and ($sids -contains $uid -or $uid -match '(^|\\)LR(Box|Helper|Probe)$')) {
            $folder = Split-Path $t.Path -Parent; if (-not $folder) { $folder = "\" }
            $ts.GetFolder($folder).DeleteTask($t.Name, 0); $n++
        }
    }
    "$n removed"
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
# Hidden tasks are removed when their permissions name a runner account (a box that broke out can
# make one), otherwise reported. Removal goes by exact name: Unregister-ScheduledTask reads names as
# wildcard patterns, so a name with wildcard characters is only reported (it could match yours).
$runnerSids = @($Users | ForEach-Object { Sid-Of $_ } | Where-Object { $_ })
Step "check for hidden tasks" {
    $removed = 0; $unknown = @()
    foreach ($h in @(Find-HiddenTasks $ts)) {
        $sd = $h.Key.GetValue("SD"); $ours = $false
        if ($sd -is [byte[]]) { $raw = New-Object Security.AccessControl.RawSecurityDescriptor($sd, 0); if ($raw.DiscretionaryAcl) { foreach ($ace in $raw.DiscretionaryAcl) { if ($ace -is [Security.AccessControl.KnownAce] -and $runnerSids -contains $ace.SecurityIdentifier.Value) { $ours = $true } } } }
        if ($ours -and $h.Path -notmatch '[\[\]\*\?`]') {
            Unregister-ScheduledTask -TaskPath ($(if ($h.Parent -eq "\") { "\" } else { "$($h.Parent)\" })) -TaskName $h.Name -Confirm:$false; $removed++
        } else { $unknown += $h.Path }
    }
    if ($unknown.Count) { throw "hidden tasks left alone: $($unknown -join ', ') (tell Claude)" }
    "$removed removed"
}

# 2. Registry copies the audit or the test may have left mounted.
Step "unmount registry copies" {
    $n = 0
    foreach ($h in "LRBoxAudit", "LRBoxAuditC", "LRProbeHive", "LRProbeHiveC") {
        for ($i = 0; $i -lt 3 -and [Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $h; $i++) {
            [GC]::Collect(); [GC]::WaitForPendingFinalizers(); [void](Native "reg.exe" @("unload", "HKU\$h")); Start-Sleep 2
        }
        if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $h) { throw "$h is still mounted (restart the PC and run this again)" }
        $n++
    }
    "ok"
}

# 3. Your copy of the job results, before the runner's folders go.
$script:resultsKept = $false
Step "keep your job results" {
    if (-not (Test-Path "$State\results") -or -not @(Get-ChildItem "$State\results" -Force).Count) { $script:resultsKept = $true; return "none" }
    $to = Join-Path ([Environment]::GetFolderPath("MyDocuments")) "LabelRescue runner results"
    New-Item -ItemType Directory -Force $to | Out-Null
    [void](Native "robocopy.exe" @("$State\results", $to, "/E", "/XJ", "/R:1", "/W:1", "/NFL", "/NDL", "/NJH", "/NJS"))
    if ($LASTEXITCODE -ge 8) { throw "copy failed (robocopy $LASTEXITCODE); C:\LabelRescueRunner will be left alone" }
    $script:resultsKept = $true; "copied to $to"
}

# 4. The accounts: rights, then profile (with the box's WSL disk), then the account.
$script:boxProfileLeft = $false   # Dec 16: the audit's registry starting point is kept while the box profile stays
foreach ($name in $Users) {
    $sid = Sid-Of $name
    if (-not $sid) { Write-Host "ok    account ${name}: not there"; continue }
    Step "$name logon rights" { foreach ($r in $Rights) { $e = [LsaRights]::Remove($sid, $r); if ($e -and $e -ne 2) { throw "$r (Windows error $e)" } }; "removed" }
    Step "$name profile" {
        # WSL keeps the box's disk (and so the profile) in use while it runs: stop it first.
        if (@(Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $sid -and $_.Loaded }).Count) {
            Write-Host "      (stopping WSL for a moment; any WSL of your own starts again when you open it)"
            Stop-Service WslService -Force -ErrorAction SilentlyContinue; Start-Sleep 5
            # Dec 16: 5 s was not always enough; the profile then stayed and the next install stopped.
            [void](Wait-For { -not @(Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $sid -and $_.Loaded }).Count } 60)
        }
        if ($name -eq "LRBox") { $script:boxProfileLeft = $true }   # until proven gone below
        $r = Remove-Profile $sid
        if ($name -eq "LRBox") { $script:boxProfileLeft = [bool]@(Get-CimInstance Win32_UserProfile | Where-Object SID -eq $sid).Count }
        $r
    }
    Step "$name account" {
        if (((Test-Path "$ProfileList\$sid") -or (Test-Path "$ProfileList\$sid.bak")) -and -not (Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName "Profile-$sid" -ErrorAction SilentlyContinue)) { throw "kept, because its profile is still there" }
        Remove-LocalUser -SID $sid; "removed"
    }
}

# Runner profiles whose account is already gone (an earlier uninstall or test): the same removal.
function Profile-Refs {   # folder (lower case) -> SID, from Windows' profile list
    $r = @{}
    foreach ($k in @(Get-ChildItem $ProfileList)) {
        $path = [Environment]::ExpandEnvironmentVariables([string]$k.GetValue("ProfileImagePath"))
        if ($path) { $r[$path.ToLowerInvariant()] = $k.PSChildName -replace '\.bak$', '' }
    }
    $r
}
$usersDir = [Environment]::ExpandEnvironmentVariables((Get-ItemProperty $ProfileList).ProfilesDirectory)
$refs = Profile-Refs
foreach ($sid in @($refs.Keys | Where-Object { (Split-Path $_ -Leaf) -match '^lr(box|helper|probe)(\..+)?$' } | ForEach-Object { $refs[$_] } | Select-Object -Unique)) {
    if ($sid -match '^S-1-5-21-\d+-\d+-\d+-\d+$' -and -not (Get-LocalUser -SID $sid -ErrorAction SilentlyContinue)) { Step "old runner profile $sid" { Remove-Profile $sid } }
}
# Runner folders Windows no longer lists as a profile: deleted directly.
$refs = Profile-Refs
foreach ($d in @(Get-ChildItem -LiteralPath $usersDir -Directory -Force | Where-Object { $_.Name -match '^LR(Box|Helper|Probe)(\..+)?$' })) {
    if (-not $refs.ContainsKey($d.FullName.ToLowerInvariant())) { Step "leftover folder $($d.FullName)" { if (-not (Purge-Dir $d.FullName)) { throw "still in use (restart the PC and run this again)" }; "removed" } }
}

# 5. Network settings.
Step "firewall rules" {
    $r = @(Get-NetFirewallRule -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like "LabelRescue *" -or $_.DisplayName -like "LRProbe *" })
    $r | Remove-NetFirewallRule; "$($r.Count) removed"
}
Step "WSL firewall setting" {
    if (-not (Get-Command Set-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue) -or
        -not @(Get-NetFirewallHyperVVMSetting -Name $WslHyperVId -ErrorAction SilentlyContinue).Count) { return "not on this PC" }
    if ($before["HyperVCreated"] -eq "1") {
        # The installer made it (Windows hadn't): remove it, back to how the PC was.
        if (Get-Command Remove-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue) {
            Remove-NetFirewallHyperVVMSetting -Name $WslHyperVId -ErrorAction SilentlyContinue
            if (-not @(Get-NetFirewallHyperVVMSetting -Name $WslHyperVId -ErrorAction SilentlyContinue).Count) { return "removed (the installer had made it)" }
            # Some Windows versions keep it (Server 2025): then back to "not configured", as if never set.
        }
    }
    $in = if ($before["HyperVIn"]) { $before["HyperVIn"] } else { "NotConfigured" }
    $out = if ($before["HyperVOut"]) { $before["HyperVOut"] } else { "NotConfigured" }
    Set-NetFirewallHyperVVMSetting -Name $WslHyperVId -DefaultInboundAction $in -DefaultOutboundAction $out
    "inbound $in, outbound $out"
}
Step "WebClient service" {
    if (-not (Get-Service WebClient -ErrorAction SilentlyContinue)) { return "not on this PC" }
    $t = if ($before["WebClient"]) { $before["WebClient"] } else { "Manual" }
    if ($t -eq "Disabled" -and -not $before["WebClient"]) { $t = "Manual" }
    Set-Service WebClient -StartupType $t; "start type $t"
}

# 6. Folders (the GitHub keys are in C:\LabelRescueRunner\secrets).
if ($script:resultsKept) { Step "C:\LabelRescueRunner" { Remove-Folder $State } }
else { $script:problems++; Write-Host "PROBLEM C:\LabelRescueRunner kept: your results couldn't be copied" -ForegroundColor Yellow }
Step "Windows Update restart setting" {
    if (-not $auBefore) { return "not changed by the runner" }
    $au = "HKLM:\SOFTWARE\Policies\Microsoft\Windows\WindowsUpdate\AU"
    if ($auBefore -eq "none") { Remove-ItemProperty -Path $au -Name NoAutoRebootWithLoggedOnUsers -ErrorAction SilentlyContinue; "removed" }
    else { Set-ItemProperty -Path $au -Name NoAutoRebootWithLoggedOnUsers -Value ([int]$auBefore) -Type DWord; "set back to $auBefore" }
}
Step "C:\Program Files\LabelRescueRunner" { Remove-Folder $Install }
Step "C:\ProgramData\LabelRescueRunner" {
    # The box profile is still there (in use, or removed only at the next restart): its recorded registry starting
    # point stays with it, so a later install can use the profile instead of stopping (Dec 16). Everything else goes.
    if (-not $script:boxProfileLeft -or -not (Test-Path "$Flags\hive-baseline.txt")) { return (Remove-Folder $Flags) }
    foreach ($f in @(Get-ChildItem -LiteralPath $Flags -Force | Where-Object { $_.Name -notlike "hive-baseline.*" })) {
        if ($f.PSIsContainer) { [void](Remove-Folder $f.FullName) } else { Remove-Item -LiteralPath $f.FullName -Force }
    }
    "kept hive-baseline.txt for the box profile that is still there"
}
Step "C:\ProgramData\LRProbe" { Remove-Folder $Probe }
Step "dashboard shortcuts" {
    $n = 0
    foreach ($lnk in "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\Label Rescue Runner.lnk", "$env:PUBLIC\Desktop\Label Rescue Runner.lnk",
                     "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\StartUp\Label Rescue Runner.lnk") {
        if (Test-Path -LiteralPath $lnk) { Remove-Item -LiteralPath $lnk -Force; $n++ }
    }
    "$n removed"
}
Step "leftover temporary folders" {
    $n = 0
    foreach ($d in @(Get-ChildItem "$env:SystemRoot\Temp" -Directory -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^lrp?-[0-9a-f-]{36}$' })) { [void](Remove-Folder $d.FullName); $n++ }
    "$n removed"
}

# 7. Programs installed for the runner: only if you say so.
if (-not $KeepPrograms -and $gitByRunner -and (Get-Command winget -ErrorAction SilentlyContinue)) {
    if ((Read-Host "The installer added Git for Windows. Remove it too? (y/n)") -match '^y') {
        Step "Git for Windows" { [void](Native "winget" @("uninstall", "--id", "Git.Git", "-e", "--silent")); "removed" }
    }
}
if (-not $KeepPrograms -and (Test-Path $Wsl)) {
    if ((Read-Host "Remove WSL too (installed for the runner; say n if you use WSL or Linux apps yourself)? (y/n)") -match '^y') {
        Step "WSL" { [void](Native $Wsl @("--uninstall")); "removed" }
        if ((Read-Host "Also turn off Windows' 'Virtual Machine Platform' (WSL's base; say n if you use Android emulators or other virtual machines)? (y/n)") -match '^y') {
            Step "Virtual Machine Platform" { Disable-WindowsOptionalFeature -Online -FeatureName VirtualMachinePlatform -NoRestart | Out-Null; "off after a restart" }
        }
    }
}

# 8. What's left.
$left = @()
foreach ($name in $Users) { if (Sid-Of $name) { $left += "account $name" } }
foreach ($f in "\LabelRescue", "\LRProbe") { if (@(Folder-Tasks $f).Count) { $left += "tasks in $f" } }
if (@(Get-NetFirewallRule -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like "LabelRescue *" -or $_.DisplayName -like "LRProbe *" }).Count) { $left += "firewall rules" }
foreach ($p in $State, $Install, $Flags, $Probe) { if (Test-Path -LiteralPath $p) { $left += $p } }
# Runner profile folders: each must be gone or waiting for its own restart cleanup.
$refs = Profile-Refs
foreach ($d in @(Get-ChildItem -LiteralPath $usersDir -Directory -Force | Where-Object { $_.Name -match '^LR(Box|Helper|Probe)(\..+)?$' })) {
    $sid = $refs[$d.FullName.ToLowerInvariant()]
    if (-not $sid -or -not (Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName "Profile-$sid" -ErrorAction SilentlyContinue)) { $left += "folder $($d.FullName)" }
}
Write-Host ""
if ($left.Count -or $script:problems) {
    Write-Host "NOT FINISHED. Still there: $(if ($left.Count) { $left -join '; ' } else { 'nothing, but see PROBLEM lines' }). Restart the PC and run the same line again." -ForegroundColor Yellow
} else {
    $later = @(Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -ErrorAction SilentlyContinue).Count
    Write-Host "DONE: everything the runner and its test added is gone$(if ($later) { " (the runner accounts' folders are deleted by themselves at the next restart)" })." -ForegroundColor Green
}
Write-Host "Also: delete the two GitHub keys you made for the runner (GitHub > Settings > Developer settings > Personal access tokens), and tell Claude, who removes the runner's signing key from the repo." -ForegroundColor Cyan
