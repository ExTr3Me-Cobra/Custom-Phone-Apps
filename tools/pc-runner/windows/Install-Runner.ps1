# Label Rescue PC test runner installer.
# Run once, as administrator: get-installer.ps1 writes the hash-checked files straight into the
# admin-only install folder and starts this copy there, with the reviewed commit as -Commit.
# Design: tools/pc-runner/DESIGN.md. Creates LRHelper and LRBox, installs the scripts read-only in
# C:\Program Files\LabelRescueRunner, sets the WSL seal (admin-owned .wslconfig, Hyper-V firewall,
# per-account firewall, 445 block, WebClient off), registers the tasks, runs the verification list,
# and enables the runner only if every required check passes. Safe to run again (repairs/updates).
#Requires -RunAsAdministrator
# -CiTest: only for the automatic test on GitHub's Windows machines (no WSL there, no real keys). It
# skips WSL, the box image download, the key prompts and the box check, and leaves the runner off.
# get-installer.ps1 never passes it.
param([Parameter(Mandatory = $true)][string]$Commit, [switch]$CiTest)
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }   # module commands (tasks, firewall) ignore the line above
Set-StrictMode -Version 3
$env:WSL_UTF8 = "1"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # Windows' own modules only

$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"          # LRHelper's working state (mirror, secrets, jobs)
$Flags   = "C:\ProgramData\LabelRescueRunner"  # SYSTEM-owned: audit flag, expected hashes and versions
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$Git     = "C:\Program Files\Git\cmd\git.exe"
$RootfsUrl = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/pc-runner-rootfs-539/lr-rootfs.tar.gz"
$RootfsSha = "92d15e29cd8806406ccb47f6c950f1dfdfeb7032913f2b01fd90752b686bdc7a"  # re-pinned at review time
$WslHyperVId = "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}"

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

# Progress bars (owner, Dec 6): one overall bar over the install's steps, plus a bar for long steps.
$script:StepNo = 0; $script:Steps = 16
function Say($m) {
    $script:StepNo++
    Write-Progress -Id 1 -Activity "Installing the Label Rescue PC runner" -Status "Step $($script:StepNo) of $($script:Steps): $m" -PercentComplete ([Math]::Min(100, 100 * ($script:StepNo - 1) / $script:Steps))
    Write-Host "== $m"
}
function Sub-Progress($what, [int]$pct = -1) {
    if ($what) { Write-Progress -Id 2 -ParentId 1 -Activity $what -Status $(if ($pct -ge 0) { "$pct%" } else { "working (this can take a few minutes)" }) -PercentComplete $(if ($pct -ge 0) { $pct } else { -1 }) }
    else { Write-Progress -Id 2 -ParentId 1 -Activity "done" -Completed }
}
# Download with a progress bar (Invoke-WebRequest's own bar makes a 1 GB download crawl).
function Get-WithProgress($url, $out, $what) {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $req = [Net.WebRequest]::Create($url); $resp = $req.GetResponse()
    $total = $resp.ContentLength; $in = $resp.GetResponseStream(); $fs = [IO.File]::Create($out)
    try {
        $buf = New-Object byte[] 1048576; $done = 0L; $last = [DateTime]::MinValue
        while (($k = $in.Read($buf, 0, $buf.Length)) -gt 0) {
            $fs.Write($buf, 0, $k); $done += $k
            if (([DateTime]::Now - $last).TotalMilliseconds -gt 300) {
                $last = [DateTime]::Now
                $pct = if ($total -gt 0) { [int](100 * $done / $total) } else { -1 }
                Write-Progress -Id 2 -ParentId 1 -Activity $what -Status ("{0:N0} of {1:N0} MB" -f ($done / 1MB), ($total / 1MB)) -PercentComplete $pct
            }
        }
    } finally { $fs.Close(); $in.Close(); $resp.Close(); Sub-Progress $null }
}
# Native commands: stderr dropped, exit code returned (Windows PowerShell 5.1 + "Stop" would throw
# on any stderr line once it is redirected).
function Native($exe, [string[]]$a) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try { & $exe @a 2>&1 | Where-Object { $_ -isnot [Management.Automation.ErrorRecord] } | Out-Null } finally { $ErrorActionPreference = $old }
    $LASTEXITCODE
}
function Task-Start($n) { Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $n }
function Fail($m) { Write-Host "INSTALL STOPPED: $m" -ForegroundColor Red; exit 1 }
function Wait-Until([scriptblock]$ok, [int]$seconds) {
    $end = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $end) { if (& $ok) { return $true }; Start-Sleep 5 }
    $false
}
if ($Commit -notmatch '^[0-9a-f]{40}$') { Fail "no reviewed commit given (start the install with Claude's line)." }
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
if ($here -ne $Install) { Fail "run the installer through get-installer.ps1 (Claude's line), not directly." }
if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -eq "enabled") {
    Say "Runner found: it stays off until this install finishes"
    Remove-Item "$Flags\enabled.txt" -Force
}
# Stop anything running from an earlier install (disabling alone doesn't stop a running task).
foreach ($t in "Helper", "BoxRun", "Audit", "Recover") {
    Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue | Out-Null
    Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue
}
Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset" -ErrorAction SilentlyContinue   # stopped, not disabled: the reinstall runs it below
# ...and any process still running as a runner account (review Dec 6: nothing of LRBox may act on
# its folders while this install, as administrator, works on them).
foreach ($u in "LRHelper", "LRBox") {
    $lu = Get-LocalUser $u -ErrorAction SilentlyContinue   # none on a fresh install (strict mode)
    $sid = if ($lu) { $lu.SID.Value } else { $null }
    if ($sid) { Get-CimInstance Win32_Process | Where-Object { try { (Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction Stop).Sid -eq $sid } catch { $false } } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue } }
}
# An audit stopped mid-check can leave LRBox's hive mounted (BoxReset would then get a temporary profile).
foreach ($n in "LRBoxAudit", "LRBoxAuditC") {
    for ($k = 0; $k -lt 3 -and [Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $n; $k++) {
        [GC]::Collect(); [GC]::WaitForPendingFinalizers(); [void](Native "reg.exe" @("unload", "HKU\$n")); Start-Sleep 2
    }
    if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $n) { Fail "registry mount $n is stuck. Restart the PC and run the install line again." }
}
if (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset" -ErrorAction SilentlyContinue) {
    Task-Start "BoxReset"; Start-Sleep 5
    [void](Wait-Until { (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset").State -ne "Running" } 600)
}
foreach ($t in "BoxRun", "Audit", "Recover") { Enable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue | Out-Null }

# --- Locked folders, made before anything is written in them ---
# Any user can create folders in C:\ and ProgramData, and an object's owner can always change its
# ACL: so these are created with their ACL (Administrators + SYSTEM only, owner Administrators) in
# one step, and folders that already exist are reused only if they and everything in them belong
# to Administrators, SYSTEM (or, in LRHelper's state folder, LRHelper) and hold no links.
$AdminSid = "S-1-5-32-544"; $SystemSid = "S-1-5-18"
function Locked-Dir($p) {
    $ds = New-Object Security.AccessControl.DirectorySecurity
    $ds.SetAccessRuleProtection($true, $false)
    foreach ($sid in $AdminSid, $SystemSid) {
        $ds.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier $sid),
            "FullControl", "ContainerInherit, ObjectInherit", "None", "Allow")))
    }
    $ds.SetOwner((New-Object Security.Principal.SecurityIdentifier $AdminSid))
    if (Test-Path $p) { Fail "$p already exists" }
    [void][IO.Directory]::CreateDirectory($p, $ds)
    # CreateDirectory returns a folder someone slipped in first unchanged: check what we got (nobody
    # but an administrator can make Administrators the owner).
    $i = Get-Item -LiteralPath $p -Force; $a = Get-Acl -LiteralPath $p
    $who = @($a.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object -Unique)
    if (($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $a.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $AdminSid -or
        -not $a.AreAccessRulesProtected -or ($who -join ",") -ne "$SystemSid,$AdminSid") { Fail "$p was tampered with while being created. Run the install line again." }
}
# Walks the tree by hand without entering links (Windows PowerShell's -Recurse follows junctions).
function Check-Tree($p, [string[]]$owners) {
    $check = {
        param($i)
        if ($i.Attributes -band [IO.FileAttributes]::ReparsePoint) { Fail "$($i.FullName) is a link. Delete $p (as administrator) and run the install line again." }
        $o = (Get-Acl -LiteralPath $i.FullName).GetOwner([Security.Principal.SecurityIdentifier]).Value
        if ($o -notin $owners) { Fail "$($i.FullName) belongs to another account. Delete $p (as administrator) and run the install line again." }
    }
    & $check (Get-Item -LiteralPath $p -Force)
    $todo = New-Object Collections.Generic.Stack[string]; $todo.Push($p)
    while ($todo.Count) {
        foreach ($i in @(Get-ChildItem -LiteralPath $todo.Pop() -Force)) {
            & $check $i                                   # links stop the install, so none is entered
            if ($i.PSIsContainer) { $todo.Push($i.FullName) }
        }
    }
}
$oldHelper = (Get-LocalUser LRHelper -ErrorAction SilentlyContinue)
$okState = @($AdminSid, $SystemSid) + $(if ($oldHelper) { @($oldHelper.SID.Value) } else { @() })
# The live folder (the box writes the live view there) is removed whole and made again below with
# its ACL in one step (review Dec 6): never emptied or re-permissioned in place, since LRBox can
# modify it. A link is removed as a link; rmdir /s does not follow junctions inside. Only when the
# folders above it are plain (else Check-Tree below stops the install as before).
$way = @($State, "$State\status" | ForEach-Object { Get-Item -LiteralPath $_ -Force -ErrorAction SilentlyContinue })
$lv = Get-Item -LiteralPath "$State\status\live" -Force -ErrorAction SilentlyContinue
if ($lv -and $way.Count -eq 2 -and -not ($way | Where-Object { ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) -or -not $_.PSIsContainer })) {
    if ($lv.Attributes -band [IO.FileAttributes]::ReparsePoint) { if ($lv.PSIsContainer) { [IO.Directory]::Delete($lv.FullName) } else { [IO.File]::Delete($lv.FullName) } }
    elseif ($lv.PSIsContainer) { & cmd.exe /d /c rmdir /s /q "$($lv.FullName)" 2>$null | Out-Null }
    else { [IO.File]::Delete($lv.FullName) }
    if (Test-Path -LiteralPath "$State\status\live") { Fail "$State\status\live could not be removed. Restart the PC and run the install line again." }
}
# The window pictures folder is writable by the owner (its PNGs belong to the owner's account), so it is
# removed whole the same way and made again below (Dec 20: a leftover picture stopped a reinstall).
$sh = Get-Item -LiteralPath "$State\shots" -Force -ErrorAction SilentlyContinue
if ($sh -and $way.Count -ge 1 -and -not ($way[0].Attributes -band [IO.FileAttributes]::ReparsePoint) -and $way[0].PSIsContainer) {
    if ($sh.Attributes -band [IO.FileAttributes]::ReparsePoint) { if ($sh.PSIsContainer) { [IO.Directory]::Delete($sh.FullName) } else { [IO.File]::Delete($sh.FullName) } }
    elseif ($sh.PSIsContainer) { & cmd.exe /d /c rmdir /s /q "$($sh.FullName)" 2>$null | Out-Null }
    else { [IO.File]::Delete($sh.FullName) }
    if (Test-Path -LiteralPath "$State\shots") { Fail "$State\shots could not be removed. Restart the PC and run the install line again." }
}
if (Test-Path $State) { Say "Checking $State"; Check-Tree $State $okState } else { Locked-Dir $State }
if (Test-Path $Flags) { Check-Tree $Flags @($AdminSid, $SystemSid) } else { Locked-Dir $Flags }

# --- Prerequisites: WSL (reboot if its Windows features were just turned on), Git ---
Say "WSL"
if ($CiTest) { $wslVer = "CI test, no WSL" }
else {
    [void](Native "wsl.exe" @("--install", "--no-distribution"))
    [void](Native "wsl.exe" @("--update"))
    if (-not (Test-Path $Wsl)) { Fail "WSL isn't installed at $Wsl (restart the PC and run the installer again)." }
    if ((Native $Wsl @("--status"))) { Fail "WSL needs a restart to finish installing. Restart the PC, then run the same install line again." }
    $wslVer = (& $Wsl --version | Select-String "WSL" | Select-Object -First 1) -as [string]
    if (-not $wslVer) { Fail "WSL didn't report its version." }
}
Say "Git"
if (-not (Test-Path $Git)) {
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        [void](Native "winget" @("install", "--id", "Git.Git", "-e", "--silent", "--scope", "machine", "--accept-source-agreements", "--accept-package-agreements"))
        if (Test-Path $Git) { "yes" | Set-Content "$Flags\git-installed-by-runner.txt" }   # for Uninstall-Runner.ps1
    }
    if (-not (Test-Path $Git)) { Fail "Git for Windows isn't installed. Install it from https://git-scm.com/download/win (defaults are fine), then run the installer again." }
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

# --- Accounts ---
Say "Accounts"
function New-Password {
    $b = New-Object byte[] 30; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
    [Convert]::ToBase64String($b) + "aA1!"
}
# Each install gives each account a new random password (never shown, never written to disk): the
# tasks store it in Windows' credential store. Windows 11 Home refuses password-less (S4U) tasks for
# other accounts (the owner's probe, Dec 5), so the tasks run with these passwords.
$RunnerPw = @{}
function New-RunnerUser($name) {
    $pw = New-Password; $sec = ConvertTo-SecureString $pw -AsPlainText -Force
    if (-not (Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) {
        New-LocalUser -Name $name -Password $sec -PasswordNeverExpires -UserMayNotChangePassword -Description "Label Rescue runner" | Out-Null
    } else { Set-LocalUser -Name $name -Password $sec -PasswordNeverExpires $true }
    $RunnerPw[$name] = $pw
    (Get-LocalUser -Name $name).SID.Value
}
$helperSid = New-RunnerUser "LRHelper"
$boxSid    = New-RunnerUser "LRBox"
# Deny interactive and remote logon; allow batch logon (S4U tasks need it). Checked afterwards: the
# owner's PC silently ignored the old policy-file way (secedit).
foreach ($s in $helperSid, $boxSid) {
    foreach ($right in "SeDenyInteractiveLogonRight", "SeDenyRemoteInteractiveLogonRight", "SeBatchLogonRight") {
        $e = [LsaRights]::Add($s, $right)
        if ($e -or -not [LsaRights]::Has($s, $right)) { Fail "couldn't give a runner account the right $right (Windows error $e). Is antivirus blocking it?" }
    }
}

# --- Folders and ACLs ---
Say "Folders"
New-Item -ItemType Directory -Force "$State\secrets", "$State\jobs", "$State\results", "$State\status" | Out-Null     # inside the locked folder
foreach ($d in $Install, $State, $Flags) { icacls $d /setowner "*S-1-5-32-544" | Out-Null }
icacls $Flags /setowner "*S-1-5-32-544" /T | Out-Null
icacls "$State\secrets" /setowner "*S-1-5-32-544" /T | Out-Null
foreach ($f in "Helper.ps1", "BoxRun.ps1", "BoxReset.ps1", "Audit.ps1", "Recover.ps1", "Update-Wsl.ps1", "askpass.sh", "Dashboard.ps1", "LabelRescue.ico") { if (-not (Test-Path "$Install\$f")) { Fail "$f missing from $Install" } }
icacls $Install /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)RX" "*${boxSid}:(OI)(CI)RX" | Out-Null
icacls $State /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)M" | Out-Null
icacls $Flags /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)RX" "*${boxSid}:(OI)(CI)RX" | Out-Null
# Every job's result (text + returned files) is also kept in $State\results for the owner: the
# account running this install may read it there without elevating (read only, nothing else).
$ownerSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
icacls "$State\results" /grant "*${ownerSid}:(OI)(CI)RX" | Out-Null
icacls $State /grant "*${ownerSid}:(RX)" | Out-Null      # this folder itself only (to open results)
# The dashboard window (Dashboard.ps1, run as the owner, view only) reads the helper's status folder,
# the box's step (selftest.txt) and the results; it can change none of them.
icacls "$State\status" /grant "*${ownerSid}:(OI)(CI)RX" | Out-Null
icacls "$Install\Dashboard.ps1" /grant "*${ownerSid}:(RX)" | Out-Null
# Window pictures (owner, Dec 20): the dashboard saves PNGs of its own window here while the Helper's
# shotarm.txt says so; the Helper checks each one (plain file, exact name, real PNG) before it publishes it
# to the private results repo, then deletes it. Nothing else of the runner is writable by the owner.
New-Item -ItemType Directory -Force "$State\shots" | Out-Null
if ((Get-Item -LiteralPath "$State\shots" -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { Fail "$State\shots is a link. Delete it and run the install line again." }
icacls "$State\shots" /grant "*${ownerSid}:(OI)(CI)M" | Out-Null
icacls "$Install\LabelRescue.ico" /grant "*${ownerSid}:(R)" | Out-Null   # the shortcuts' and window's icon (the app's icon, owner Dec 20)
# The live view (DESIGN.md v10): BoxRun (LRBox) writes the box's live files here during a job and
# empties it after; the owner's dashboard only reads it (inherited from status).
# Made with its ACL in one step (LRBox modify, the owner read, admins/SYSTEM full), then checked:
# it must be new, plain and admin-owned (Locked-Dir's check; nothing can have changed it in between).
if (Test-Path -LiteralPath "$State\status\live") { Fail "$State\status\live appeared during the install. Run the install line again." }
$ds = New-Object Security.AccessControl.DirectorySecurity; $ds.SetAccessRuleProtection($true, $false)
foreach ($r in @(@($AdminSid, "FullControl"), @($SystemSid, "FullControl"), @($boxSid, "Modify"), @($ownerSid, "ReadAndExecute"))) {
    $ds.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier $r[0]), $r[1], "ContainerInherit, ObjectInherit", "None", "Allow")))
}
$ds.SetOwner((New-Object Security.Principal.SecurityIdentifier $AdminSid))
[void][IO.Directory]::CreateDirectory("$State\status\live", $ds)
$i = Get-Item -LiteralPath "$State\status\live" -Force; $a = Get-Acl -LiteralPath "$State\status\live"
if (($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $a.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $AdminSid -or -not $a.AreAccessRulesProtected -or
    @(Get-ChildItem -LiteralPath "$State\status\live" -Force).Count) { Fail "$State\status\live was tampered with while being created. Run the install line again." }
# LRBox writes its seal self-test result to this one file and nothing else in LRHelper's state.
Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
icacls "$State\jobs\selftest.txt" /grant "*${boxSid}:(M)" | Out-Null
icacls "$State\jobs\selftest.txt" /grant "*${ownerSid}:(R)" | Out-Null
# Stop asks (Claude's "pcjob.py stop"): the Helper writes "stop" here, the box task only reads it.
Set-Content "$State\jobs\stop.txt" "" -Encoding ASCII
icacls "$State\jobs\stop.txt" /grant "*${boxSid}:(R)" | Out-Null
# A runner window left open from an earlier install keeps running the old code (owner, Dec 6: the
# window still showed old titles after an update; closing it only hides it in the tray): close it.
# It is reopened at the end of the install.
$script:dashWasOpen = $false
foreach ($pr in @(Get-CimInstance Win32_Process -Filter "Name='powershell.exe'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -like "*\Dashboard.ps1*" })) {
    $script:dashWasOpen = $true
    try { Stop-Process -Id $pr.ProcessId -Force -ErrorAction Stop } catch { }
}
# Shortcuts to the dashboard: Start menu, desktop, and the Startup folder (owner, Dec 11: the window
# opens by itself, minimized, at every Windows sign-in; the runner itself starts with Windows, signed
# in or not). All users' folders: admin-only, rewritten on every install, removed on uninstall.
$ws = New-Object -ComObject WScript.Shell
$dashStartup = "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\StartUp\Label Rescue Runner.lnk"
foreach ($lnk in "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\Label Rescue Runner.lnk", "$env:PUBLIC\Desktop\Label Rescue Runner.lnk", $dashStartup) {
    $sc = $ws.CreateShortcut($lnk)
    # Windows 11 opens consoles in Windows Terminal, which the dashboard can't hide (owner saw the
    # window, Dec 6): conhost --headless starts PowerShell with no console window at all.
    $sc.TargetPath = "$env:SystemRoot\System32\conhost.exe"
    $sc.Arguments = "--headless `"$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe`" -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -STA -File `"$Install\Dashboard.ps1`"$(if ($lnk -eq $dashStartup) { ' -Minimized' })"
    $sc.IconLocation = "$Install\LabelRescue.ico,0"; $sc.Description = "Label Rescue Runner (view only)"; $sc.WindowStyle = 7   # console starts minimized; the dashboard hides it
    $sc.Save()
}

# --- Box image ---
Say "Box image (about 1 GB)"
$img = "$Install\lr-rootfs.tar.gz"
if ($CiTest) {
    # The real image is too big for the CI test; the progress download is tried on a small runner file instead.
    $t = Join-Path $env:TEMP "lr-dl-test.txt"
    Get-WithProgress "https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/$Commit/tools/pc-runner/windows/askpass.sh" $t "Download test"
    if ((Get-Item $t).Length -lt 10) { Fail "progress download test got nothing" }
    Write-Host "CI test: progress download OK ($((Get-Item $t).Length) bytes)"; Remove-Item $t
    [IO.File]::WriteAllBytes($img, [Text.Encoding]::ASCII.GetBytes("ci test image")); $RootfsSha = (Get-FileHash $img -Algorithm SHA256).Hash
}
if (-not (Test-Path $img) -or (Get-FileHash $img -Algorithm SHA256).Hash -ne $RootfsSha.ToUpper()) {
    Get-WithProgress $RootfsUrl $img "Downloading the box image"
}
Sub-Progress "Checking the box image's fingerprint"
if ((Get-FileHash $img -Algorithm SHA256).Hash -ne $RootfsSha.ToUpper()) { Remove-Item $img; Fail "box image hash mismatch" }
Sub-Progress $null
icacls $img /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${boxSid}:R" | Out-Null
$oldRootfs = (Get-Content "$Flags\rootfs.sha256" -ErrorAction SilentlyContinue | Select-Object -First 1)
$RootfsSha.ToUpper() | Set-Content "$Flags\rootfs.sha256"
# Faster box start (DESIGN.md v10): the same image unpacked once into a box disk, here as
# administrator (imported, never started), exported as a VHDX; BoxRun copies it for each box (hash
# checked) instead of unpacking 1 GB every time. Without it BoxRun unpacks the image as before.
$vhd = "$Install\lr-box.vhdx"
# Quick update (owner, Dec 23: "trim the fat"): the box disk of the last install is kept when the box image is the same one and
# the disk still has the fingerprint recorded then (both files and the record are writable by administrators only). Nothing
# else is trusted from before: accounts, folders, tasks, seal and audit are done again as always.
$keepVhd = $false
if (-not $CiTest -and $oldRootfs -eq $RootfsSha.ToUpper() -and (Test-Path -LiteralPath $vhd) -and (Test-Path "$Flags\vhdx.sha256")) {
    Sub-Progress "Checking the box disk of the last install"
    $i = Get-Item -LiteralPath $vhd -Force
    $keepVhd = (-not ($i.Attributes -band [IO.FileAttributes]::ReparsePoint)) -and
        ((Get-FileHash -LiteralPath $vhd -Algorithm SHA256).Hash -eq (Get-Content "$Flags\vhdx.sha256" | Select-Object -First 1))
    Sub-Progress $null
}
if ($keepVhd) {
    icacls $vhd /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${boxSid}:R" | Out-Null
    Write-Host "Box image unchanged: the box disk of the last install is kept (fingerprint checked)."
} else {
Remove-Item -LiteralPath $vhd, "$Flags\vhdx.sha256" -Force -ErrorAction SilentlyContinue
}
if (-not $CiTest -and -not $keepVhd) {
    $tn = "lr-template-install"; $td = Join-Path $env:TEMP "lr-template-install"
    [void](Native $Wsl @("--unregister", $tn))
    New-Item -ItemType Directory -Force $td | Out-Null
    # The reason is shown if this fails (first install, Dec 6: "Box disk not made" with no reason).
    $why = ""; $okImport = $false; $okExport = $false
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    Sub-Progress "Unpacking the box image into a box disk (step 1 of 2)"
    $m = (& $Wsl --import $tn $td $img --version 2 2>&1 | Out-String) -replace "`0", ""; $okImport = ($LASTEXITCODE -eq 0)
    if (-not $okImport) { $why = "import: " + $m.Trim() }
    else {
        # The first install (Dec 6) failed here with a sharing violation: WSL still held the new
        # disk open. Stop that copy first and retry a few times.
        for ($try = 1; $try -le 4 -and -not $okExport; $try++) {
            Sub-Progress "Saving the box disk (step 2 of 2, try $try)"
            [void](Native $Wsl @("--terminate", $tn))
            # Second install (Dec 6): still a sharing violation after 4 tries. From try 2 WSL is shut down
            # for this account (its VM holds the new disk; the box runs under LRBox's own VM, untouched).
            if ($try -ge 2) { [void](Native $Wsl @("--shutdown")) }
            Start-Sleep -Seconds (3 * $try)
            Remove-Item -LiteralPath $vhd -Force -ErrorAction SilentlyContinue
            $m = (& $Wsl --export $tn $vhd --format vhd 2>&1 | Out-String) -replace "`0", ""; $okExport = ($LASTEXITCODE -eq 0)
            if (-not $okExport) { $m2 = (& $Wsl --export $tn $vhd --vhd 2>&1 | Out-String) -replace "`0", ""; $okExport = ($LASTEXITCODE -eq 0)
                                  if (-not $okExport) { $why = "export: " + $m.Trim() + " / " + $m2.Trim() } }
        }
    }
    Sub-Progress $null
    $ErrorActionPreference = $old
    [void](Native $Wsl @("--unregister", $tn)); Remove-Item -LiteralPath $td -Recurse -Force -ErrorAction SilentlyContinue
    if ($okExport -and (Test-Path $vhd)) {
        icacls $vhd /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${boxSid}:R" | Out-Null
        (Get-FileHash $vhd -Algorithm SHA256).Hash | Set-Content "$Flags\vhdx.sha256"
        Write-Host "Box disk ready (faster box start)."
    } else { Remove-Item -LiteralPath $vhd -Force -ErrorAction SilentlyContinue; Write-Host "Box disk not made: boxes unpack the image each time (slower, same safety). Reason: $($why.Substring(0, [Math]::Min(300, $why.Length)))" }
}

# --- Tasks (runner accounts: stored random password, limited; Audit/WslUpdate: SYSTEM) ---
Say "Tasks"
function Register-RunnerTask($name, $user, $script, [TimeSpan]$limit, [switch]$System, $trigger = $null, [switch]$Restart) {
    $action = New-ScheduledTaskAction -Execute "C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$Install\$script`""
    $s = @{ MultipleInstances = "IgnoreNew"; ExecutionTimeLimit = $limit; StartWhenAvailable = $true; AllowStartIfOnBatteries = $true; DontStopIfGoingOnBatteries = $true }
    if ($Restart) { $s.RestartCount = 999; $s.RestartInterval = (New-TimeSpan -Minutes 1) }
    $settings = New-ScheduledTaskSettingsSet @s
    $p = @{ TaskPath = "\LabelRescue\"; TaskName = $name; Action = $action; Settings = $settings; Force = $true }
    if ($System) { $p.Principal = New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount -RunLevel Highest }
    else { $p.User = $user; $p.Password = $RunnerPw[$user]; $p.RunLevel = "Limited" }
    if ($trigger) { $p.Trigger = $trigger }
    Register-ScheduledTask @p | Out-Null
}
Register-RunnerTask "Helper"    "LRHelper" "Helper.ps1"     ([TimeSpan]::Zero) -trigger (New-ScheduledTaskTrigger -AtStartup) -Restart
# No automatic restart by Windows Update while someone is signed in (owner, Dec 6: a restart kills
# a running job). The earlier value is kept once and put back by Uninstall-Runner.ps1. Windows Home
# may not honour this policy; the runner also keeps the PC awake while it has jobs.
$au = "HKLM:\SOFTWARE\Policies\Microsoft\Windows\WindowsUpdate\AU"
if (-not (Test-Path "$Flags\au-before.txt")) {
    $old = try { Get-ItemPropertyValue -Path $au -Name NoAutoRebootWithLoggedOnUsers -ErrorAction Stop } catch { $null }   # strict mode: no property access on nothing
    "$(if ($null -eq $old) { 'none' } else { [int]$old })" | Set-Content "$Flags\au-before.txt" -Encoding ASCII
}
New-Item -Path $au -Force | Out-Null
Set-ItemProperty -Path $au -Name NoAutoRebootWithLoggedOnUsers -Value 1 -Type DWord
Register-RunnerTask "BoxRun"    "LRBox"    "BoxRun.ps1"     (New-TimeSpan -Hours 14)
Register-RunnerTask "BoxReset"  "LRBox"    "BoxReset.ps1"   (New-TimeSpan -Minutes 30)
Register-RunnerTask "Audit"     $null      "Audit.ps1"      (New-TimeSpan -Minutes 10) -System
Register-RunnerTask "Recover"   $null      "Recover.ps1"    (New-TimeSpan -Minutes 15) -System
Register-RunnerTask "WslUpdate" $null      "Update-Wsl.ps1" (New-TimeSpan -Hours 1) -System -trigger (New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At 3am)
Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null      # enabled at the end, only if everything passes
# LRHelper may only start BoxRun, BoxReset, Audit and Recover (read + execute on those tasks); LRBox has no rights on any.
$svc = New-Object -ComObject Schedule.Service; $svc.Connect()
foreach ($t in "BoxRun", "BoxReset", "Audit", "Recover") {
    $svc.GetFolder("\LabelRescue").GetTask($t).SetSecurityDescriptor("D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;GRGX;;;$helperSid)", 0)
}

# --- LRBox profile, admin-owned root, admin-owned .wslconfig ---
Say "Box account profile"
$boxProfile = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid | Select-Object -First 1) | ForEach-Object { $_.LocalPath }
$freshProfile = -not $boxProfile
function New-BoxProfile {
    Task-Start "BoxReset"          # the first S4U run creates the profile
    [void](Wait-Until { Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid } 120)
    # Let that first run finish before the profile root's permissions change below (Windows test, Dec 6:
    # changing them while the account was still signed in made its next sign-in a temporary profile,
    # C:\Users\TEMP; it depended on timing).
    [void](Wait-Until { (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset").State -ne "Running" } 300)
    [void](Wait-Until { -not (Get-CimInstance Win32_UserProfile | Where-Object { $_.SID -eq $boxSid -and $_.Loaded }) } 60)
    (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid | Select-Object -First 1) | ForEach-Object { $_.LocalPath }
}
if (-not $boxProfile) { $boxProfile = New-BoxProfile }
if (-not $boxProfile -or $boxProfile -like "*TEMP*") { Fail "LRBox profile wasn't created normally ($boxProfile)" }
# The audit compares LRBox's registry with its starting point, recorded by the next audit for a new
# profile (no job has run as LRBox yet). A reinstall keeps the recorded one.
if (-not $freshProfile -and -not (Test-Path "$Flags\hive-baseline.txt") -and -not (Test-Path "$Flags\hive-baseline.pending")) {
    # A profile with no recorded starting point (Dec 16: an uninstall removed C:\ProgramData\LabelRescueRunner but
    # could not remove the box account's profile). The audit must never guess a baseline, so the profile itself is
    # replaced: only when it is provably the box's own and not in use; it is removed, checked gone, and made anew
    # like a first install. Anything else still stops here (the owner uninstalls first).
    Say "Box account profile without a recorded registry starting point: replacing it"
    $stop = "the box account has no recorded registry starting point (left from an older install). Run Uninstall-Runner.ps1, then the install line again."
    $p = Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid | Select-Object -First 1
    $ok = [bool]($p -and -not $p.Loaded -and (Split-Path $p.LocalPath -Leaf) -match '^LRBox(\..+)?$')
    if ($ok) { try { Remove-CimInstance $p -ErrorAction Stop } catch { $ok = $false } }
    $pl = "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList"
    if ($ok -and ((Test-Path -LiteralPath $p.LocalPath) -or (Test-Path "$pl\$($boxSid.Value)") -or (Test-Path "$pl\$($boxSid.Value).bak"))) { $ok = $false }
    if (-not $ok) { Fail $stop }
    $boxProfile = New-BoxProfile
    if (-not $boxProfile -or $boxProfile -like "*TEMP*") { Fail "LRBox profile wasn't created normally ($boxProfile)" }
    $freshProfile = $true
    Say "replaced; the next safety audit records the new profile's registry starting point"
}
if ($freshProfile) { Remove-Item "$Flags\hive-baseline.txt" -Force -ErrorAction SilentlyContinue; "" | Set-Content "$Flags\hive-baseline.pending" }
$mem = [int][Math]::Floor((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB * 0.6)
$cpu = [Math]::Max(2, (Get-CimInstance Win32_ComputerSystem).NumberOfLogicalProcessors - 2)
$wslconfig = @"
[wsl2]
networkingMode=none
dnsTunneling=false
autoProxy=false
firewall=true
guiApplications=false
gpuSupport=false
nestedVirtualization=false
swap=0
memory=$($mem)GB
processors=$cpu
defaultVhdSize=96GB
"@
$cfgPath = "$boxProfile\.wslconfig"
# LRBox could have left a link in the folders it may write (or, before the first install, anywhere
# in its profile): links are removed (never followed) before any grant is made through these paths.
function Remove-IfLink($p) {
    $i = Get-Item -LiteralPath $p -Force -ErrorAction SilentlyContinue
    if ($i -and ($i.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        if ($i.PSIsContainer) { [IO.Directory]::Delete($p, $false) } else { [IO.File]::Delete($p) }   # deletes the link itself
        if (Test-Path -LiteralPath $p) { Fail "couldn't remove the link $p" }
    }
}
Remove-IfLink $cfgPath
if (Test-Path $cfgPath) { takeown /f $cfgPath /a | Out-Null; icacls $cfgPath /reset | Out-Null; Remove-Item $cfgPath -Force }
$wslconfig | Set-Content $cfgPath -Encoding ASCII
Set-ExactAcl $cfgPath @($boxSid)        # admin-owned, read-only to LRBox, nothing inherited (verified)
# Windows needs the account to be able to write its profile root (read-only, it signs the account in
# to a temporary profile instead; seen in the Windows test), so LRBox gets Modify there, never Full
# control: it can add files but not delete or replace files it doesn't own (.wslconfig is admin-owned
# with read access only), change permissions or take ownership. Windows' own Full-control entry goes.
# Skipped when already right (a reinstall), so no grant runs through a tree LRBox has had access to.
function Box-Aces { @((Get-Acl -LiteralPath $boxProfile).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | Where-Object { $_.IdentityReference.Value -eq $boxSid }) }
$rootOk = ((Get-Acl -LiteralPath $boxProfile).GetOwner([Security.Principal.SecurityIdentifier]).Value -eq "S-1-5-32-544") -and @(Box-Aces).Count -eq 1 -and
    (@(Box-Aces)[0].FileSystemRights -eq [Security.AccessControl.FileSystemRights]"Modify, Synchronize") -and -not @(Box-Aces)[0].IsInherited
if (-not $rootOk) {
    icacls $boxProfile /setowner "*S-1-5-32-544" | Out-Null
    icacls $boxProfile /remove:g "*$boxSid" | Out-Null
    icacls $boxProfile /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${boxSid}:(OI)(CI)M" | Out-Null
}
$tooMuch = @(Box-Aces | Where-Object { $_.AccessControlType -eq "Allow" -and
    ($_.FileSystemRights -band [Security.AccessControl.FileSystemRights]"DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership") })
if ($tooMuch.Count -or ((Get-Acl -LiteralPath $boxProfile).GetOwner([Security.Principal.SecurityIdentifier]).Value -ne "S-1-5-32-544")) {
    Fail "couldn't limit LRBox's rights on its profile root (ask Claude)"
}
foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lr-box") {
    Remove-IfLink "$boxProfile\$sub"
    New-Item -ItemType Directory -Force "$boxProfile\$sub" | Out-Null
    if ((Get-Item -LiteralPath "$boxProfile\$sub" -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { Fail "$boxProfile\$sub is a link" }
    icacls "$boxProfile\$sub" /grant "*${boxSid}:(OI)(CI)M" | Out-Null
}
(Get-FileHash $cfgPath -Algorithm SHA256).Hash | Set-Content "$Flags\wslconfig.sha256"
Write-Host "Box limits: $mem GB memory, $cpu processors"

# --- Network seal ---
Say "Network seal"
# The per-account firewall blocks below only work while Windows Firewall is on (the audit checks too).
$fwOff = @(Get-NetFirewallProfile | Where-Object { $_.Enabled -eq "False" } | ForEach-Object { $_.Name })
if ($fwOff.Count) { Fail "Windows Firewall is off ($($fwOff -join ', ')). Turn it on (Settings > Privacy & security > Windows Security > Firewall), then run the install line again." }
function Start-TypeOf($name) { $s = Get-Service $name -ErrorAction SilentlyContinue; if ($s) { "$($s.StartType)" } else { "" } }
$hvThere = (Get-Command Get-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue) -and @(Get-NetFirewallHyperVVMSetting -Name $WslHyperVId -ErrorAction SilentlyContinue).Count
# Some PCs (seen on Windows 11 Home 26300, WSL 3.0.5) never get WSL's Hyper-V firewall setting on their
# own. Windows can still make it: create it here, already blocking, and note that for the uninstaller.
$hvCreated = $false
if (-not $hvThere -and (Get-Command New-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue)) {
    try {
        New-NetFirewallHyperVVMSetting -Name $WslHyperVId -Enabled True -DefaultInboundAction Block -DefaultOutboundAction Block | Out-Null
        $hvThere = [bool]@(Get-NetFirewallHyperVVMSetting -Name $WslHyperVId -ErrorAction SilentlyContinue).Count
        $hvCreated = $hvThere
        if ($hvCreated) { Write-Host "Made Windows' firewall setting for WSL (it wasn't there)." }
    } catch { Write-Host "Couldn't make Windows' firewall setting for WSL: $($_.Exception.Message)" }
}
if ($CiTest -and -not $hvThere) {
    Say "CI test: no Hyper-V firewall for WSL on this Windows"
    if (-not (Test-Path "$Flags\before.txt")) { "WebClient=$(Start-TypeOf WebClient)" | Set-Content "$Flags\before.txt" -Encoding ASCII }
} else { try {
    # Windows-wide settings changed below, saved once (first install) so Uninstall-Runner.ps1 can put them back.
    if (-not (Test-Path "$Flags\before.txt")) {
        $hv = Get-NetFirewallHyperVVMSetting -Name $WslHyperVId
        @("HyperVIn=$(if ($hvCreated) { 'NotConfigured' } else { $hv.DefaultInboundAction })",
          "HyperVOut=$(if ($hvCreated) { 'NotConfigured' } else { $hv.DefaultOutboundAction })",
          "HyperVCreated=$(if ($hvCreated) { 1 } else { 0 })",
          "WebClient=$(Start-TypeOf WebClient)") | Set-Content "$Flags\before.txt" -Encoding ASCII
    }
    Set-NetFirewallHyperVVMSetting -Name $WslHyperVId -Enabled True -DefaultInboundAction Block -DefaultOutboundAction Block
    $hv = Get-NetFirewallHyperVVMSetting -Name $WslHyperVId
    if ($hv.DefaultInboundAction -ne "Block" -or $hv.DefaultOutboundAction -ne "Block") { throw "not blocking" }
}
catch { Fail "Windows' firewall setting for WSL isn't there and couldn't be made ($($_.Exception.Message)). Send this to Claude." } }
foreach ($dir in "Inbound", "Outbound") {
    $n = "LabelRescue block LRBox $dir"
    if (-not (Get-NetFirewallRule -DisplayName $n -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -DisplayName $n -Direction $dir -Action Block -LocalUser "D:(A;;CC;;;$boxSid)" | Out-Null
    }
}
if (-not (Get-NetFirewallRule -DisplayName "LabelRescue block SMB out" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "LabelRescue block SMB out" -Direction Outbound -Protocol TCP -RemotePort 139, 445 -Action Block | Out-Null
}
if (Get-Service WebClient -ErrorAction SilentlyContinue) { Stop-Service WebClient -Force; Set-Service WebClient -StartupType Disabled }
$wslVer | Set-Content "$Flags\wsl-version.txt"

# --- Secrets: two GitHub tokens (owner pastes once each), results signing key ---
# token_read: read-only, labelrescue-jobs + labelrescue-photos. token_results: read/write,
# labelrescue-results only. askpass.sh hands each only to its own repos' exact URLs.
Say "GitHub access keys"
icacls "$State\secrets" /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" | Out-Null
foreach ($k in @(@("token_read", "READ-ONLY key (labelrescue-jobs and labelrescue-photos)"), @("token_results", "RESULTS key (labelrescue-results, read and write)"))) {
    if ($CiTest -and -not (Test-Path "$State\secrets\$($k[0])")) { "github_pat_CITEST_not_a_real_token_0000" | Set-Content "$State\secrets\$($k[0])" -NoNewline -Encoding ASCII }
    if (-not $CiTest -and (Test-Path "$State\secrets\$($k[0])") -and (Get-Content "$State\secrets\$($k[0])" -Raw) -ceq "github_pat_CITEST_not_a_real_token_0000") { Remove-Item "$State\secrets\$($k[0])" -Force }   # a test run's dummy key
    if (-not (Test-Path "$State\secrets\$($k[0])")) {
        Write-Host "Copy the $($k[1]) (Ctrl+C), then press Enter here. (Or paste it here first, then Enter.)"
        $tok = Read-Host -AsSecureString
        $plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($tok)).Trim()
        # Pasting into this hidden prompt fails in some consoles (one character arrives): read the clipboard instead.
        if ($plain -notmatch '^github_pat_[A-Za-z0-9_]{20,}$') {
            $clip = "$(Get-Clipboard -Raw -ErrorAction SilentlyContinue)".Trim()
            if ($clip -match '^github_pat_[A-Za-z0-9_]{20,}$') { $plain = $clip; Write-Host "Took the key from the clipboard." }
        }
        Set-Clipboard -Value " " -ErrorAction SilentlyContinue   # don't leave the key on the clipboard
        if ($plain -notmatch '^github_pat_[A-Za-z0-9_]{20,}$') { Fail "that doesn't look like a fine-grained token (it starts with github_pat_)." }
        $plain | Set-Content "$State\secrets\$($k[0])" -NoNewline -Encoding ASCII
    }
}
if (-not (Test-Path "$State\secrets\results_ed25519")) {
    [void](Native "C:\Windows\System32\OpenSSH\ssh-keygen.exe" @("-q", "-t", "ed25519", "-N", '""', "-C", "labelrescue-runner", "-f", "$State\secrets\results_ed25519"))
    if (-not (Test-Path "$State\secrets\results_ed25519")) { Fail "couldn't make the results signing key." }
}
icacls "$State\secrets" /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)R" /T | Out-Null
foreach ($f in Get-ChildItem "$State\secrets" -File -Force) { Set-ExactAcl $f.FullName @($helperSid) }
$env:GIT_ASKPASS = "C:/Program Files/LabelRescueRunner/askpass.sh"; $env:GIT_TERMINAL_PROMPT = "0"
foreach ($r in "labelrescue-jobs", "labelrescue-results", "labelrescue-photos") {
    if ($CiTest) { break }
    if (Native $Git @("-c", "credential.helper=", "-c", "credential.useHttpPath=true", "ls-remote", "https://github.com/ExTr3Me-Cobra/$r.git", "HEAD")) {
        Fail "the GitHub keys can't open $r (check each token's repositories and 'Contents' permission)."
    }
}
$Commit | Set-Content "$Flags\floor.txt" -Encoding ASCII      # jobs may only use this commit or later ones

# --- Verification list (required checks; the runner stays off if any fails) ---
Say "Verification: pipe"
$p1 = New-Object System.IO.Pipes.NamedPipeServerStream("LabelRescueInstallTest", "InOut", 1)
$second = $true; try { $p2 = New-Object System.IO.Pipes.NamedPipeServerStream("LabelRescueInstallTest", "InOut", 1); $p2.Dispose() } catch { $second = $false }
$p1.Dispose()
if ($second) { Fail "a second copy of a single-instance pipe could be created." }

if ($CiTest) { Say "CI test: no box check" }
elseif ($keepVhd) { Say "Verification: the sealed box is checked by the first job (same box disk as the last install; every box runs the seal self-test before it gets a job)" }
else {
Say "Verification: the sealed box (a few minutes: import + seal self-test)"
Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
Task-Start "BoxRun"     # with no job waiting, BoxRun only runs its self-test
[void](Wait-Until { (Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue) -match '\S' } 1200)
$v = @(Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue)
Write-Host ($v -join "`n")
if (-not ($v -contains "SEAL OK")) { Fail "the box failed its seal self-test (see above). The runner is off." }
[void](Wait-Until { (Get-ScheduledTask -TaskName "BoxRun" -TaskPath "\LabelRescue\").State -ne "Running" } 300)
}

Say "Verification: audit"
# Dec 23: two installs stopped here with a fresh PASS under another nonce: an audit that was already running (asked for by the
# box self-test) swallows the start (the task ignores a new start while it runs) and answers the older question. So: wait until
# the Audit task is idle, then ask; up to three times. Still required below: PASS with exactly this install's nonce.
$nonce = ""
for ($try = 1; $try -le 3; $try++) {
    [void](Wait-Until { (Get-ScheduledTask -TaskName "Audit" -TaskPath "\LabelRescue\").State -ne "Running" } 600)
    $nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
    "between" | Set-Content "$State\jobs\audit_mode.txt"; $nonce | Set-Content "$State\jobs\nonce.txt"
    Task-Start "Audit"; $asked = Get-Date; Start-Sleep 5
    # Three installs of Dec 23 gave up after 5 minutes and asked again while the audit was still working on the question before:
    # every answer then came one question late. The audit is given the time it needs (30 minutes): the wait ends when the answer
    # carries this question, or when the audit task has stopped without one.
    $got = Wait-Until { ((Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue) -contains "NONCE $nonce") -or ((Get-ScheduledTask -TaskName "Audit" -TaskPath "\LabelRescue\").State -ne "Running") } 1800
    Write-Host ("   audit try $try" + ": " + [int]((Get-Date) - $asked).TotalSeconds + " s")
    if ((Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue) -contains "NONCE $nonce") { break }
    Write-Host "   audit answer $try did not carry this install's question (audit task: $((Get-ScheduledTask -TaskName 'Audit' -TaskPath '\LabelRescue\').State)); asking again"
}
$at = @(Get-Content "$Flags\audit-times.txt" -ErrorAction SilentlyContinue)
if ($at.Count) { Write-Host ("   audit steps (ms): " + (($at | Select-Object -First 1), ($at | Select-Object -Skip 1 | Sort-Object { [int](($_ -split ' ')[-1]) } -Descending | Select-Object -First 4) | ForEach-Object { $_ }) -join "; ") }
$a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
if ($CiTest) { Write-Host "CI test: audit said: $($a -join ' | ')" }
elseif (-not ($a -contains "NONCE $nonce") -or $a[0] -ne "PASS") { Fail "the audit failed: $($a -join ' | '). The runner is off." }

Say "Verification: other"
$bl = Get-BitLockerVolume -MountPoint C: -ErrorAction SilentlyContinue
Write-Host "Drive encryption on C: $(if ($bl) { $bl.ProtectionStatus } else { 'unknown' })"

if (-not $CiTest) {
    "enabled" | Set-Content "$Flags\enabled.txt"
    Enable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null
    Task-Start "Helper"
}
Write-Host ""
Write-Host "Results signing key (send this line to Claude):"
Write-Host "runner@localhost $((Get-Content "$State\secrets\results_ed25519.pub") -replace ' labelrescue-runner$', '')"
# Reopen the window as the signed-in user (through Explorer, so it does not run as administrator).
if ($script:dashWasOpen -and -not $CiTest) {
    try { Start-Process -FilePath "$env:SystemRoot\explorer.exe" -ArgumentList "`"$env:ProgramData\Microsoft\Windows\Start Menu\Programs\Label Rescue Runner.lnk`"" } catch { }
}
Say "Done. The runner starts with Windows and keeps the PC awake while it runs; its window opens minimized when you sign in. To watch it: 'Label Rescue Runner' on the desktop or in the Start menu. To stop it: Task Scheduler > LabelRescue > disable Helper."
Write-Progress -Id 1 -Activity "Installing the Label Rescue PC runner" -Completed
