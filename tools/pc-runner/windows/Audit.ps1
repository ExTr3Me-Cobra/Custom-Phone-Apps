# Runs as SYSTEM. VERIFY ONLY in LRBox's areas (no file changes there, no impersonation). Writes
# PASS/FAIL + LRHelper's nonce + time to the SYSTEM-owned flag file. Modes (LRHelper's
# audit_mode.txt): "job" = right before a job's box starts (no LRBox process may exist);
# "between" = after BoxReset (LRBox leftovers are killed). LRBox's registry is read offline when
# it isn't loaded (reg load of its NTUSER.DAT/UsrClass.dat under a temporary name, then unloaded).
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$Flags = "C:\ProgramData\LabelRescueRunner"
$env:WSL_UTF8 = "1"
$fail = New-Object System.Collections.Generic.List[string]
# Fail closed: any error stops the remaining checks and is itself a failure.
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }   # module commands (tasks, firewall) ignore the line above
$sw = [Diagnostics.Stopwatch]::StartNew(); $stepLog = @{ last = [long]0; list = (New-Object System.Collections.Generic.List[string]) }
# Per-step timer (Dec 23: three installs waited minutes for this audit): step name + ms, kept beside the answer.
function T($n) { $ms = $sw.ElapsedMilliseconds; $stepLog.list.Add("$n $($ms - $stepLog.last)"); $stepLog.last = $ms }
try {
$boxSid = (Get-LocalUser LRBox).SID.Value
$mode = (Get-Content "C:\LabelRescueRunner\jobs\audit_mode.txt" -ErrorAction SilentlyContinue | Select-Object -First 1)
$betweenJobs = $mode -ne "job"
$nonce = (Get-Content "C:\LabelRescueRunner\jobs\nonce.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -replace '[^0-9a-f]', ''

# Processes and BITS jobs owned by LRBox.
# Dec 24: asking Windows for each process's owner one by one (GetOwnerSid) took 256 s of a 262 s audit on the owner's PC.
# One listing with the owner's name does the same; only a process whose owner that listing cannot name is still asked singly.
$boxName = (New-Object Security.Principal.SecurityIdentifier $boxSid).Translate([Security.Principal.NTAccount]).Value
function BoxProcs {
    $found = New-Object System.Collections.Generic.List[object]
    foreach ($p in @(Get-Process -IncludeUserName -ErrorAction SilentlyContinue)) {
        if ($p.Id -le 4) { continue }
        if ($p.UserName) { if ($p.UserName -eq $boxName) { $found.Add([pscustomobject]@{ Id = $p.Id; Name = $p.ProcessName }) }; continue }
        $c = Get-CimInstance Win32_Process -Filter "ProcessId=$($p.Id)" -ErrorAction SilentlyContinue
        if ($c) {
            $o = Invoke-CimMethod -InputObject $c -MethodName GetOwnerSid -ErrorAction SilentlyContinue
            if ($o.Sid -eq $boxSid) { $found.Add([pscustomobject]@{ Id = $p.Id; Name = $p.ProcessName }) }
        }
    }
    return ,$found
}
foreach ($p in (BoxProcs)) {
    if ($betweenJobs) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
    else { $fail.Add("LRBox process $($p.Name)") }
}
T "process owners"
if ($betweenJobs) {   # anything still running 30 s after the stop is a failure (WSL's processes take a moment)
    $end = (Get-Date).AddSeconds(30)
    do {
        Start-Sleep 2
        $left = BoxProcs
    } while ($left.Count -and (Get-Date) -lt $end)
    foreach ($p in $left) { $fail.Add("LRBox process $($p.Name) survived") }
}
T "process wait"
Get-BitsTransfer -AllUsers | Where-Object { $_.OwnerAccount -like "*\LRBox" } | ForEach-Object { $fail.Add("BITS job"); Remove-BitsTransfer $_ }

T "bits jobs"
# .wslconfig: not a link, admin-owned, expected hash.
$prof = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid).LocalPath
$cfg = Join-Path $prof ".wslconfig"
$item = Get-Item $cfg -Force -ErrorAction SilentlyContinue
if (-not $item -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $fail.Add(".wslconfig missing or a link") }
elseif ((Get-FileHash $cfg -Algorithm SHA256).Hash -ne (Get-Content "$Flags\wslconfig.sha256").Trim()) { $fail.Add(".wslconfig changed") }
$Admins = "S-1-5-32-544"     # by SID: group names differ by Windows language
if ((Get-Acl $prof).GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $Admins) { $fail.Add("profile root not admin-owned") }
T "wslconfig"
# LRBox has Modify on its profile root (Windows needs it), never more: no deleting others' files,
# changing permissions or taking ownership. Its .wslconfig: read-only to LRBox, nothing inherited.
foreach ($ace in (Get-Acl $prof).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
    if ($ace.IdentityReference.Value -eq $boxSid -and $ace.AccessControlType -eq "Allow" -and
        ($ace.FileSystemRights -band ([Security.AccessControl.FileSystemRights]"DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership"))) { $fail.Add("LRBox has more than Modify on its profile root ($($ace.FileSystemRights -replace ',', ''))") }
}
$cfgAcl = Get-Acl $cfg -ErrorAction SilentlyContinue
if ($cfgAcl -and $cfgAcl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $Admins) { $fail.Add(".wslconfig not admin-owned") }
if ($cfgAcl -and -not $cfgAcl.AreAccessRulesProtected) { $fail.Add(".wslconfig inherits permissions") }
foreach ($ace in @(if ($cfgAcl) { $cfgAcl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) })) {
    $s = $ace.IdentityReference.Value
    if ($s -notin $Admins, "S-1-5-18" -and $ace.AccessControlType -eq "Allow" -and
        ($ace.FileSystemRights -band ([Security.AccessControl.FileSystemRights]"Write, Delete, ChangePermissions, TakeOwnership"))) { $fail.Add(".wslconfig writable by $s") }
}
T "profile rights"
# The profile root's entries (LRBox can add files there): never a mandatory-profile hive (NTUSER.MAN
# would replace NTUSER.DAT at its next logon, out of this audit's sight), and nothing new since the
# starting point (compared with the registry below).
$rootNames = @(Get-ChildItem -LiteralPath $prof -Force | ForEach-Object { $_.Name } | Where-Object { $_ -notmatch '^ntuser\.(dat|ini$)' })   # NTUSER.DAT + logs; ntuser.ini Windows writes at unload
foreach ($n in $rootNames) { if ($n -match '\.man$') { $fail.Add("mandatory profile file $n in LRBox profile") } }
T "profile entries"
# PowerShell user modules (the runner scripts pin PSModulePath, this catches the attempt).
foreach ($p in "Documents\WindowsPowerShell", "Documents\PowerShell") { if (Test-Path (Join-Path $prof $p)) { $fail.Add("$p in LRBox profile") } }
T "modules"
# The AppData folders LRBox may write to must be real folders: a junction there would redirect the
# installer's grants and this audit's hive loading elsewhere.
foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lr-box", "AppData\Local\Microsoft", "AppData\Local\Microsoft\Windows") {
    $i = Get-Item -LiteralPath (Join-Path $prof $sub) -Force -ErrorAction SilentlyContinue
    if ($i -and ($i.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $fail.Add("$sub is a link") }
}
T "appdata"
# No box left behind (BoxReset ran before either audit).
if (Get-ChildItem (Join-Path $prof "AppData\Local\lr-box") -Filter *.vhdx -Force -ErrorAction SilentlyContinue) { $fail.Add("leftover box disk") }
T "box left"
# The box image must be the pinned one.
if ((Get-FileHash "C:\Program Files\LabelRescueRunner\lr-rootfs.tar.gz" -Algorithm SHA256).Hash -ne (Get-Content "$Flags\rootfs.sha256").Trim()) { $fail.Add("box image changed") }

T "box image"
# Network seal.
$hv = if (Get-Command Get-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue) { Get-NetFirewallHyperVVMSetting -Name "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}" -ErrorAction SilentlyContinue }
if (-not $hv -or $hv.DefaultOutboundAction -ne "Block" -or $hv.DefaultInboundAction -ne "Block") { $fail.Add("Hyper-V firewall") }
foreach ($n in "LabelRescue block LRBox Inbound", "LabelRescue block LRBox Outbound", "LabelRescue block SMB out") {
    $r = Get-NetFirewallRule -DisplayName $n -ErrorAction SilentlyContinue
    if (-not $r -or $r.Enabled -ne "True") { $fail.Add("firewall rule $n") }
}
if ((Get-Service WebClient -ErrorAction SilentlyContinue).StartType -notin @($null, "Disabled")) { $fail.Add("WebClient enabled") }
if (@(Get-NetFirewallProfile | Where-Object { $_.Enabled -eq "False" }).Count) { $fail.Add("Windows Firewall off") }

T "network seal"
# Scheduled tasks run as LRBox other than ours (COM, by principal SID).
$svc = New-Object -ComObject Schedule.Service; $svc.Connect()
function Walk($f) { foreach ($t in $f.GetTasks(1)) { $t }; foreach ($s in $f.GetFolders(0)) { Walk $s } }
foreach ($t in Walk $svc.GetFolder("\")) {
    $uid = ([xml]$t.Xml).Task.Principals.Principal.UserId
    if (($uid -eq $boxSid -or $uid -like "*LRBox") -and $t.Path -notin "\LabelRescue\BoxRun", "\LabelRescue\BoxReset") { $fail.Add("task $($t.Path)") }
}
T "tasks"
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
foreach ($h in @(Find-HiddenTasks $svc)) { $fail.Add("task hidden from the audit: $($h.Path -replace '[^\x20-\x7E]', '?')") }

T "hidden tasks"
# LRBox's registry: no extra environment (COR_PROFILER, PSModulePath...), no .NET per-user
# settings, no shims, no per-user COM classes, no registered WSL distros. Read live if loaded, else
# offline from its hive files. Keys are opened and closed explicitly (an open handle would keep an
# offline hive from unloading); a key that exists but can't be read is a failure.
$HKU = [Microsoft.Win32.Registry]::Users
function With-Key($path, [scriptblock]$f) {
    try { $k = $HKU.OpenSubKey($path, $false) } catch { $fail.Add("unreadable: $path"); return }
    if ($k) { try { & $f $k } finally { $k.Dispose() } }
}
# One value as text (binary as hex, lists joined), environment names unexpanded.
function Val($k, $n) {
    $v = $k.GetValue($n, $null, [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
    if ($v -is [byte[]]) { [BitConverter]::ToString($v) } elseif ($v -is [string[]]) { $v -join '|' } else { [string]$v }
}
# Every key and value under a key, as lines ("label\sub\key", "label\sub|value=data").
function Snap-Key($snapPath, $snapLabel, $snapList, [string[]]$snapSkip) {
    With-Key $snapPath { param($k)
        foreach ($n in $k.GetValueNames()) { $snapList.Add("$snapLabel|$n|$($k.GetValueKind($n))=$(Val $k $n)") }
        foreach ($s in $k.GetSubKeyNames()) {
            if ($snapSkip -notcontains $s) { $snapList.Add("$snapLabel\$s"); Snap-Key "$snapPath\$s" "$snapLabel\$s" $snapList @() }
        }
    }
}
# What Windows gives a new account differs by PC (OneDrive, PATH entries, app protocol keys), so the
# environment and per-user classes are compared with the account's own starting point, recorded by
# the first audit after the installer created the profile (before any job could run): anything
# added or changed since is a failure.
function Check-Hive($user, $classes, [bool]$live) {
    $snap = New-Object System.Collections.Generic.List[string]
    Snap-Key "$user\Environment" "env" $snap @()
    Snap-Key "$user\Software\Microsoft\Command Processor" "cmd" $snap @()
    Snap-Key "$user\Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders" "shellfolders" $snap @()
    foreach ($n in $rootNames) { $snap.Add("root|$n") }
    if ($classes) { Snap-Key $classes "classes" $snap @("Local Settings") }
    foreach ($p in "Software\Microsoft\.NETFramework", "Software\Wow6432Node\Microsoft\.NETFramework", "Software\Microsoft\Windows NT\CurrentVersion\AppCompatFlags\Layers") {
        With-Key "$user\$p" { param($k) if ($k.ValueCount -or $k.SubKeyCount) { $fail.Add("LRBox $p not empty") } }
    }
    # Offline, NTUSER's own Software\Classes must be empty (live it is a link to the classes hive).
    if (-not $live) { With-Key "$user\Software\Classes" { param($k) if ($k.SubKeyCount -or $k.ValueCount) { $fail.Add("LRBox Software\Classes not empty") } } }
    With-Key "$user\Software\Microsoft\Windows\CurrentVersion\Lxss" { param($k) if ($k.SubKeyCount) { $fail.Add("WSL distro registered for LRBox") } }
    $bf = "$Flags\hive-baseline.txt"
    if (-not (Test-Path $bf) -and (Test-Path "$Flags\hive-baseline.pending")) {
        [IO.File]::WriteAllLines($bf, [string[]]$snap.ToArray()); Remove-Item "$Flags\hive-baseline.pending" -Force
    }
    if (-not (Test-Path $bf)) { $fail.Add("no recorded starting point for LRBox's registry"); return }
    $base = New-Object 'System.Collections.Generic.HashSet[string]' ([string[]][IO.File]::ReadAllLines($bf), [StringComparer]::Ordinal)
    foreach ($l in $snap) { if (-not $base.Contains($l)) { $fail.Add("LRBox registry added or changed: $(($l -replace '=.*', '') -replace '[^\x20-\x7E]', '?')") } }
}
function Reg([string[]]$a) { $o = $ErrorActionPreference; $ErrorActionPreference = "Continue"; & reg.exe @a 2>&1 | Out-Null; $ErrorActionPreference = $o; $LASTEXITCODE }
function Unload($name) {
    for ($i = 0; $i -lt 3; $i++) { [GC]::Collect(); [GC]::WaitForPendingFinalizers(); if ((Reg @("unload", "HKU\$name")) -eq 0) { return $true }; Start-Sleep 2 }
    $false
}
T "registry setup"
# A temporary mount left by an earlier audit would lock LRBox's hive: unload it first.
foreach ($n in "LRBoxAudit", "LRBoxAuditC") { if ($HKU.GetSubKeyNames() -contains $n -and -not (Unload $n)) { $fail.Add("old $n still loaded") } }
if ($HKU.GetSubKeyNames() -contains $boxSid) {
    if ($HKU.GetSubKeyNames() -notcontains "${boxSid}_Classes") { $fail.Add("LRBox classes hive not loaded") }
    Check-Hive $boxSid $(if ($HKU.GetSubKeyNames() -contains "${boxSid}_Classes") { "${boxSid}_Classes" } else { $null }) $true
} else {
    $nt = Join-Path $prof "NTUSER.DAT"; $uc = Join-Path $prof "AppData\Local\Microsoft\Windows\UsrClass.dat"
    if ((Reg @("load", "HKU\LRBoxAudit", $nt)) -ne 0) { $fail.Add("LRBox hive unreadable") }
    else {
        $haveC = (Test-Path $uc) -and (Reg @("load", "HKU\LRBoxAuditC", $uc)) -eq 0
        if ((Test-Path $uc) -and -not $haveC) { $fail.Add("LRBox classes hive unreadable") }
        try { Check-Hive "LRBoxAudit" $(if ($haveC) { "LRBoxAuditC" } else { $null }) $false }
        finally {
            if ($haveC -and -not (Unload "LRBoxAuditC")) { $fail.Add("LRBox hive not unloaded") }
            if (-not (Unload "LRBoxAudit")) { $fail.Add("LRBox hive not unloaded") }
        }
    }
}

T "registry"
# WSL version: a change is accepted only from a Microsoft-signed wsl.exe (Store/winget updates).
$wslExe = "C:\Program Files\WSL\wsl.exe"
# Bounded (review Dec 14): a broken WSL must fail the audit, not leave it without an answer.
if (-not (Test-Path -LiteralPath $wslExe)) { throw "wsl.exe not found at $wslExe" }
$psi = New-Object System.Diagnostics.ProcessStartInfo $wslExe
$psi.Arguments = "--version"; $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
$psi.StandardOutputEncoding = [Text.Encoding]::UTF8; $psi.EnvironmentVariables["WSL_UTF8"] = "1"
$wp = [System.Diagnostics.Process]::Start($psi); $wo = $wp.StandardOutput.ReadToEndAsync(); [void]$wp.StandardError.ReadToEndAsync()
if (-not $wp.WaitForExit(60000)) { try { $wp.Kill() } catch { }; throw "wsl.exe did not answer (the runner repairs WSL by itself)" }
if (-not $wo.Wait(10000)) { throw "wsl.exe output did not end (the runner repairs WSL by itself)" }
$ver = (($wo.Result -replace "`0", "") -split "`r?`n" | Select-String "WSL" | Select-Object -First 1) -as [string]
if ($ver -ne (Get-Content "$Flags\wsl-version.txt" -ErrorAction SilentlyContinue)) {
    $sig = Get-AuthenticodeSignature $wslExe
    if ($sig.Status -eq "Valid" -and $sig.SignerCertificate.Subject -match 'O=Microsoft Corporation') { $ver | Set-Content "$Flags\wsl-version.txt" }
    else { $fail.Add("WSL changed and isn't Microsoft-signed") }
}
T "wsl version"
} catch { $fail.Add("audit error: $($_.Exception.Message)") }

# The live-view folder LRBox writes during a job (DESIGN.md v10): empty outside a box (review Dec 14: its
# pictures come from the owner's photos and must never outlive a box). BoxRun and BoxReset empty it.
foreach ($f in @(Get-ChildItem "C:\LabelRescueRunner\status\live" -Force -ErrorAction SilentlyContinue)) {
    if ($f.PSIsContainer -or ($f.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $fail.Add("live folder holds $($f.Name)") }
    else { $fail.Add("live folder not emptied") }
}
$status = if ($fail.Count -eq 0) { "PASS" } else { "FAIL " + (($fail | Select-Object -Unique | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "; ") }
"$status`nNONCE $nonce`nTIME $([DateTime]::UtcNow.ToString('o'))" | Set-Content "$Flags\audit.txt" -Encoding ASCII
try { @("TOTAL $($sw.ElapsedMilliseconds)") + @($stepLog.list) | Set-Content "$Flags\audit-times.txt" -Encoding ASCII } catch { }
