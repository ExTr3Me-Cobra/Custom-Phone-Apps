# Runs as SYSTEM. VERIFY ONLY in LRBox's areas (no file changes there, no impersonation). Writes
# PASS/FAIL + LRHelper's nonce + time to the SYSTEM-owned flag file. Modes (LRHelper's
# audit_mode.txt): "job" = right before a job's box starts (no LRBox process may exist);
# "between" = after BoxReset (LRBox leftovers are killed). LRBox's registry is read offline when
# it isn't loaded (reg load of its NTUSER.DAT/UsrClass.dat under a temporary name, then unloaded).
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$Flags = "C:\ProgramData\LabelRescueRunner"
$env:WSL_UTF8 = "1"
$fail = New-Object System.Collections.Generic.List[string]
$boxSid = (Get-LocalUser LRBox).SID.Value
$mode = (Get-Content "C:\LabelRescueRunner\jobs\audit_mode.txt" -ErrorAction SilentlyContinue | Select-Object -First 1)
$betweenJobs = $mode -ne "job"
$nonce = (Get-Content "C:\LabelRescueRunner\jobs\nonce.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -replace '[^0-9a-f]', ''

# Processes and BITS jobs owned by LRBox.
Get-CimInstance Win32_Process | ForEach-Object {
    $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
    if ($o.Sid -eq $boxSid) {
        if ($betweenJobs) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        else { $fail.Add("LRBox process $($_.Name)") }
    }
}
Get-BitsTransfer -AllUsers -ErrorAction SilentlyContinue | Where-Object { $_.OwnerAccount -like "*\LRBox" } | ForEach-Object { $fail.Add("BITS job"); Remove-BitsTransfer $_ }

# .wslconfig: not a link, admin-owned, expected hash.
$prof = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid).LocalPath
$cfg = Join-Path $prof ".wslconfig"
$item = Get-Item $cfg -Force -ErrorAction SilentlyContinue
if (-not $item -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $fail.Add(".wslconfig missing or a link") }
elseif ((Get-FileHash $cfg -Algorithm SHA256).Hash -ne (Get-Content "$Flags\wslconfig.sha256").Trim()) { $fail.Add(".wslconfig changed") }
if ((Get-Acl $prof).Owner -notmatch "Administrators") { $fail.Add("profile root not admin-owned") }
# LRBox may not write to its profile root (only to the AppData subfolders WSL needs).
foreach ($ace in (Get-Acl $prof).Access) {
    if ($ace.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value -eq $boxSid -and $ace.AccessControlType -eq "Allow" -and
        ($ace.FileSystemRights -band ([Security.AccessControl.FileSystemRights]"Write, Delete, DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership"))) { $fail.Add("LRBox can write its profile root") }
}
$cfgAcl = Get-Acl $cfg -ErrorAction SilentlyContinue
if ($cfgAcl -and $cfgAcl.Owner -notmatch "Administrators") { $fail.Add(".wslconfig not admin-owned") }
# PowerShell user modules (the runner scripts pin PSModulePath, this catches the attempt).
foreach ($p in "Documents\WindowsPowerShell", "Documents\PowerShell") { if (Test-Path (Join-Path $prof $p)) { $fail.Add("$p in LRBox profile") } }
# No box left behind (BoxReset ran before either audit).
if (Get-ChildItem (Join-Path $prof "AppData\Local\lr-box") -Filter *.vhdx -Force -ErrorAction SilentlyContinue) { $fail.Add("leftover box disk") }
# The box image must be the pinned one.
if ((Get-FileHash "C:\Program Files\LabelRescueRunner\lr-rootfs.tar.gz" -Algorithm SHA256).Hash -ne (Get-Content "$Flags\rootfs.sha256").Trim()) { $fail.Add("box image changed") }

# Network seal.
$hv = Get-NetFirewallHyperVVMSetting -Name "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}" -ErrorAction SilentlyContinue
if (-not $hv -or $hv.DefaultOutboundAction -ne "Block" -or $hv.DefaultInboundAction -ne "Block") { $fail.Add("Hyper-V firewall") }
foreach ($n in "LabelRescue block LRBox Inbound", "LabelRescue block LRBox Outbound", "LabelRescue block SMB out") {
    $r = Get-NetFirewallRule -DisplayName $n -ErrorAction SilentlyContinue
    if (-not $r -or $r.Enabled -ne "True") { $fail.Add("firewall rule $n") }
}
if ((Get-Service WebClient -ErrorAction SilentlyContinue).StartType -notin @($null, "Disabled")) { $fail.Add("WebClient enabled") }

# Scheduled tasks run as LRBox other than ours (COM, by principal SID).
$svc = New-Object -ComObject Schedule.Service; $svc.Connect()
function Walk($f) { foreach ($t in $f.GetTasks(1)) { $t }; foreach ($s in $f.GetFolders(0)) { Walk $s } }
foreach ($t in Walk $svc.GetFolder("\")) {
    $uid = ([xml]$t.Xml).Task.Principals.Principal.UserId
    if (($uid -eq $boxSid -or $uid -like "*LRBox") -and $t.Path -notin "\LabelRescue\BoxRun", "\LabelRescue\BoxReset") { $fail.Add("task $($t.Path)") }
}

# LRBox's registry: no extra environment (COR_PROFILER, PSModulePath...), no per-user COM classes,
# no registered WSL distros. Read live if loaded, else offline from its hive files.
function Check-Hive($user, $classes) {
    $envKey = Get-Item "$user\Environment" -ErrorAction SilentlyContinue
    if ($envKey) {
        foreach ($n in $envKey.GetValueNames()) {
            $v = [string]$envKey.GetValue($n, "", "DoNotExpandEnvironmentNames")
            $ok = ($n -in "TEMP", "TMP" -and $v -match '^%USERPROFILE%\\AppData\\Local\\Temp$') -or
                  ($n -eq "Path" -and $v -match '^%USERPROFILE%\\AppData\\Local\\Microsoft\\WindowsApps;?$') -or ($n -eq "OneDrive" -and -not $v)
            if (-not $ok) { $fail.Add("LRBox environment variable $n") }
        }
    }
    foreach ($k in "$user\Software\Classes\CLSID", "$user\Software\Classes\Wow6432Node\CLSID", "$classes\CLSID", "$classes\Wow6432Node\CLSID") {
        if ((Get-ChildItem $k -ErrorAction SilentlyContinue | Measure-Object).Count) { $fail.Add("COM classes in LRBox hive") }
    }
    if ((Get-ChildItem "$user\Software\Microsoft\Windows\CurrentVersion\Lxss" -ErrorAction SilentlyContinue | Measure-Object).Count) { $fail.Add("WSL distro registered for LRBox") }
}
function Reg([string[]]$a) { $o = $ErrorActionPreference; $ErrorActionPreference = "Continue"; & reg.exe @a 2>&1 | Out-Null; $ErrorActionPreference = $o; $LASTEXITCODE }
if (Test-Path "Registry::HKEY_USERS\$boxSid") {
    Check-Hive "Registry::HKEY_USERS\$boxSid" "Registry::HKEY_USERS\${boxSid}_Classes"
} else {
    $nt = Join-Path $prof "NTUSER.DAT"; $uc = Join-Path $prof "AppData\Local\Microsoft\Windows\UsrClass.dat"
    if ((Reg @("load", "HKU\LRBoxAudit", $nt)) -ne 0) { $fail.Add("LRBox hive unreadable") }
    else {
        $haveC = (Test-Path $uc) -and (Reg @("load", "HKU\LRBoxAuditC", $uc)) -eq 0
        try { Check-Hive "Registry::HKEY_USERS\LRBoxAudit" $(if ($haveC) { "Registry::HKEY_USERS\LRBoxAuditC" } else { "Registry::HKEY_USERS\none" }) }
        finally {
            [GC]::Collect(); [GC]::WaitForPendingFinalizers()
            if ($haveC -and (Reg @("unload", "HKU\LRBoxAuditC")) -ne 0) { $fail.Add("LRBox hive not unloaded") }
            if ((Reg @("unload", "HKU\LRBoxAudit")) -ne 0) { $fail.Add("LRBox hive not unloaded") }
        }
    }
}

# WSL version: a change is accepted only from a Microsoft-signed wsl.exe (Store/winget updates).
$wslExe = "C:\Program Files\WSL\wsl.exe"
$ver = (& $wslExe --version | Select-String "WSL" | Select-Object -First 1) -as [string]
if ($ver -ne (Get-Content "$Flags\wsl-version.txt" -ErrorAction SilentlyContinue)) {
    $sig = Get-AuthenticodeSignature $wslExe
    if ($sig.Status -eq "Valid" -and $sig.SignerCertificate.Subject -match 'O=Microsoft Corporation') { $ver | Set-Content "$Flags\wsl-version.txt" }
    else { $fail.Add("WSL changed and isn't Microsoft-signed") }
}

$status = if ($fail.Count -eq 0) { "PASS" } else { "FAIL " + (($fail | Select-Object -Unique | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "; ") }
"$status`nNONCE $nonce`nTIME $([DateTime]::UtcNow.ToString('o'))" | Set-Content "$Flags\audit.txt" -Encoding ASCII
