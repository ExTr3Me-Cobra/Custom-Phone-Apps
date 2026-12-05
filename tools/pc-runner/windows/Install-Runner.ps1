# Label Rescue PC test runner installer.
# Run once, as administrator: get-installer.ps1 writes the hash-checked files straight into the
# admin-only install folder and starts this copy there, with the reviewed commit as -Commit.
# Design: tools/pc-runner/DESIGN.md. Creates LRHelper and LRBox, installs the scripts read-only in
# C:\Program Files\LabelRescueRunner, sets the WSL seal (admin-owned .wslconfig, Hyper-V firewall,
# per-account firewall, 445 block, WebClient off), registers the tasks, runs the verification list,
# and enables the runner only if every required check passes. Safe to run again (repairs/updates).
#Requires -RunAsAdministrator
param([Parameter(Mandatory = $true)][string]$Commit)
$ErrorActionPreference = "Stop"
Set-StrictMode -Version 3
$env:WSL_UTF8 = "1"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # Windows' own modules only

$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"          # LRHelper's working state (mirror, secrets, jobs)
$Flags   = "C:\ProgramData\LabelRescueRunner"  # SYSTEM-owned: audit flag, expected hashes and versions
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$Git     = "C:\Program Files\Git\cmd\git.exe"
$RootfsUrl = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/pc-runner-rootfs-161/lr-rootfs.tar.gz"
$RootfsSha = "716052db741b6ea1579c8366536fe831139e04cd74dde887ed6c64a32b554c6b"  # re-pinned at review time
$WslHyperVId = "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}"

function Say($m) { Write-Host "== $m" }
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
foreach ($t in "Helper", "BoxRun", "Audit") {
    Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue | Out-Null
    Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue
}
if (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset" -ErrorAction SilentlyContinue) {
    Task-Start "BoxReset"; Start-Sleep 5
    [void](Wait-Until { (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxReset").State -ne "Running" } 600)
}
foreach ($t in "BoxRun", "Audit") { Enable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue | Out-Null }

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
    [void][IO.Directory]::CreateDirectory($p, $ds)
}
function Check-Tree($p, [string[]]$owners) {
    foreach ($i in @(Get-Item -LiteralPath $p -Force) + @(Get-ChildItem -LiteralPath $p -Recurse -Force)) {
        if ($i.Attributes -band [IO.FileAttributes]::ReparsePoint) { Fail "$($i.FullName) is a link. Delete $p (as administrator) and run the install line again." }
        $o = (Get-Acl -LiteralPath $i.FullName).GetOwner([Security.Principal.SecurityIdentifier]).Value
        if ($o -notin $owners) { Fail "$($i.FullName) belongs to another account. Delete $p (as administrator) and run the install line again." }
    }
}
$oldHelper = (Get-LocalUser LRHelper -ErrorAction SilentlyContinue)
$okState = @($AdminSid, $SystemSid) + $(if ($oldHelper) { @($oldHelper.SID.Value) } else { @() })
if (Test-Path $State) { Say "Checking $State"; Check-Tree $State $okState } else { Locked-Dir $State }
if (Test-Path $Flags) { Check-Tree $Flags @($AdminSid, $SystemSid) } else { Locked-Dir $Flags }

# --- Prerequisites: WSL (reboot if its Windows features were just turned on), Git ---
Say "WSL"
[void](Native "wsl.exe" @("--install", "--no-distribution"))
[void](Native "wsl.exe" @("--update"))
if (-not (Test-Path $Wsl)) { Fail "WSL isn't installed at $Wsl (restart the PC and run the installer again)." }
if ((Native $Wsl @("--status"))) { Fail "WSL needs a restart to finish installing. Restart the PC, then run the same install line again." }
$wslVer = (& $Wsl --version | Select-String "WSL" | Select-Object -First 1) -as [string]
if (-not $wslVer) { Fail "WSL didn't report its version." }
Say "Git"
if (-not (Test-Path $Git)) {
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        [void](Native "winget" @("install", "--id", "Git.Git", "-e", "--silent", "--scope", "machine", "--accept-source-agreements", "--accept-package-agreements"))
    }
    if (-not (Test-Path $Git)) { Fail "Git for Windows isn't installed. Install it from https://git-scm.com/download/win (defaults are fine), then run the installer again." }
}

# --- Accounts ---
Say "Accounts"
function New-Password {
    $b = New-Object byte[] 30; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
    [Convert]::ToBase64String($b) + "aA1!"
}
function New-RunnerUser($name) {
    if (-not (Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) {
        New-LocalUser -Name $name -Password (ConvertTo-SecureString (New-Password) -AsPlainText -Force) -PasswordNeverExpires -UserMayNotChangePassword -Description "Label Rescue runner" | Out-Null
    }
    (Get-LocalUser -Name $name).SID.Value
}
$helperSid = New-RunnerUser "LRHelper"
$boxSid    = New-RunnerUser "LRBox"
# Deny interactive and remote logon; allow batch logon (S4U tasks need it).
$inf = "$Flags\lr-rights.inf"; $sdb = "$Flags\lr.sdb"      # in the locked folder, not %TEMP%
secedit /export /cfg $inf /areas USER_RIGHTS | Out-Null
$cfg = @(Get-Content $inf)
foreach ($right in "SeDenyInteractiveLogonRight", "SeDenyRemoteInteractiveLogonRight", "SeBatchLogonRight") {
    $i = [Array]::FindIndex($cfg, [Predicate[string]]{ param($l) $l -match "^$right\s*=" })
    $have = if ($i -ge 0) { ($cfg[$i] -split '=', 2)[1].Trim() -split ',' | Where-Object { $_ } } else { @() }
    $want = @($have) + @("*$helperSid", "*$boxSid") | Select-Object -Unique
    $line = "$right = $($want -join ',')"
    if ($i -ge 0) { $cfg[$i] = $line } else { $cfg += $line }
}
$cfg | Set-Content $inf -Encoding Unicode
secedit /configure /db $sdb /cfg $inf /areas USER_RIGHTS | Out-Null
Remove-Item $inf, $sdb -Force -ErrorAction SilentlyContinue

# --- Folders and ACLs ---
Say "Folders"
New-Item -ItemType Directory -Force "$State\secrets", "$State\jobs" | Out-Null     # inside the locked folder
foreach ($d in $Install, $State, $Flags) { icacls $d /setowner "*S-1-5-32-544" | Out-Null }
icacls $Flags /setowner "*S-1-5-32-544" /T | Out-Null
icacls "$State\secrets" /setowner "*S-1-5-32-544" /T | Out-Null
foreach ($f in "Helper.ps1", "BoxRun.ps1", "BoxReset.ps1", "Audit.ps1", "Update-Wsl.ps1", "askpass.sh") { if (-not (Test-Path "$Install\$f")) { Fail "$f missing from $Install" } }
icacls $Install /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)RX" "*${boxSid}:(OI)(CI)RX" | Out-Null
icacls $State /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)M" | Out-Null
icacls $Flags /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)RX" "*${boxSid}:(OI)(CI)RX" | Out-Null
# LRBox writes its seal self-test result to this one file and nothing else in LRHelper's state.
Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
icacls "$State\jobs\selftest.txt" /grant "*${boxSid}:(M)" | Out-Null

# --- Box image ---
Say "Box image (about 1 GB)"
$img = "$Install\lr-rootfs.tar.gz"
if (-not (Test-Path $img) -or (Get-FileHash $img -Algorithm SHA256).Hash -ne $RootfsSha.ToUpper()) {
    $ProgressPreference = "SilentlyContinue"
    Invoke-WebRequest -UseBasicParsing $RootfsUrl -OutFile $img
}
if ((Get-FileHash $img -Algorithm SHA256).Hash -ne $RootfsSha.ToUpper()) { Remove-Item $img; Fail "box image hash mismatch" }
icacls $img /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${boxSid}:R" | Out-Null
$RootfsSha.ToUpper() | Set-Content "$Flags\rootfs.sha256"

# --- Tasks (S4U, no stored password, limited) ---
Say "Tasks"
function Register-RunnerTask($name, $user, $script, [TimeSpan]$limit, [switch]$System, $trigger = $null, [switch]$Restart) {
    $action = New-ScheduledTaskAction -Execute "C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$Install\$script`""
    $principal = if ($System) { New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount -RunLevel Highest }
                 else { New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Limited }
    $s = @{ MultipleInstances = "IgnoreNew"; ExecutionTimeLimit = $limit; StartWhenAvailable = $true; AllowStartIfOnBatteries = $true; DontStopIfGoingOnBatteries = $true }
    if ($Restart) { $s.RestartCount = 999; $s.RestartInterval = (New-TimeSpan -Minutes 1) }
    $settings = New-ScheduledTaskSettingsSet @s
    $p = @{ TaskPath = "\LabelRescue\"; TaskName = $name; Action = $action; Principal = $principal; Settings = $settings; Force = $true }
    if ($trigger) { $p.Trigger = $trigger }
    Register-ScheduledTask @p | Out-Null
}
Register-RunnerTask "Helper"    "LRHelper" "Helper.ps1"     ([TimeSpan]::Zero) -trigger (New-ScheduledTaskTrigger -AtStartup) -Restart
Register-RunnerTask "BoxRun"    "LRBox"    "BoxRun.ps1"     (New-TimeSpan -Hours 14)
Register-RunnerTask "BoxReset"  "LRBox"    "BoxReset.ps1"   (New-TimeSpan -Minutes 30)
Register-RunnerTask "Audit"     $null      "Audit.ps1"      (New-TimeSpan -Minutes 10) -System
Register-RunnerTask "WslUpdate" $null      "Update-Wsl.ps1" (New-TimeSpan -Hours 1) -System -trigger (New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At 3am)
Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null      # enabled at the end, only if everything passes
# LRHelper may only start BoxRun, BoxReset and Audit (read + execute on those tasks); LRBox has no rights on any.
$svc = New-Object -ComObject Schedule.Service; $svc.Connect()
foreach ($t in "BoxRun", "BoxReset", "Audit") {
    $svc.GetFolder("\LabelRescue").GetTask($t).SetSecurityDescriptor("D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;GRGX;;;$helperSid)", 0)
}

# --- LRBox profile, admin-owned root, admin-owned .wslconfig ---
Say "Box account profile"
$boxProfile = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid | Select-Object -First 1) | ForEach-Object { $_.LocalPath }
if (-not $boxProfile) {
    Task-Start "BoxReset"          # the first S4U run creates the profile
    [void](Wait-Until { Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid } 120)
    $boxProfile = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid | Select-Object -First 1) | ForEach-Object { $_.LocalPath }
}
if (-not $boxProfile -or $boxProfile -like "*TEMP*") { Fail "LRBox profile wasn't created normally ($boxProfile)" }
$mem = [int][Math]::Floor((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB * 0.6)
$cpu = [Math]::Max(2, (Get-CimInstance Win32_ComputerSystem).NumberOfLogicalProcessors - 2)
$wslconfig = @"
[wsl2]
networkingMode=none
dnsTunneling=false
autoProxy=false
firewall=true
guiApplications=false
nestedVirtualization=false
swap=0
memory=$($mem)GB
processors=$cpu
defaultVhdSize=96GB
"@
$cfgPath = "$boxProfile\.wslconfig"
if (Test-Path $cfgPath) { takeown /f $cfgPath /a | Out-Null; icacls $cfgPath /reset | Out-Null; Remove-Item $cfgPath -Force }
$wslconfig | Set-Content $cfgPath -Encoding ASCII
icacls $cfgPath /setowner "*S-1-5-32-544" | Out-Null
icacls $cfgPath /inheritance:r /grant:r "*S-1-5-32-544:F" "*S-1-5-18:F" "*${boxSid}:R" | Out-Null
icacls $boxProfile /setowner "*S-1-5-32-544" | Out-Null
icacls $boxProfile /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${boxSid}:(RX)" | Out-Null
foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lr-box") {
    New-Item -ItemType Directory -Force "$boxProfile\$sub" | Out-Null
    icacls "$boxProfile\$sub" /grant "*${boxSid}:(OI)(CI)M" | Out-Null
}
(Get-FileHash $cfgPath -Algorithm SHA256).Hash | Set-Content "$Flags\wslconfig.sha256"
Write-Host "Box limits: $mem GB memory, $cpu processors"

# --- Network seal ---
Say "Network seal"
try { Set-NetFirewallHyperVVMSetting -Name $WslHyperVId -DefaultInboundAction Block -DefaultOutboundAction Block }
catch { Fail "this Windows version has no Hyper-V firewall for WSL (install Windows updates, then run the installer again)." }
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
    if (-not (Test-Path "$State\secrets\$($k[0])")) {
        Write-Host "Paste the $($k[1]), then press Enter:"
        $tok = Read-Host -AsSecureString
        $plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($tok))
        if ($plain -notmatch '^github_pat_[A-Za-z0-9_]{20,}$') { Fail "that doesn't look like a fine-grained token (it starts with github_pat_)." }
        $plain | Set-Content "$State\secrets\$($k[0])" -NoNewline -Encoding ASCII
    }
}
if (-not (Test-Path "$State\secrets\results_ed25519")) {
    [void](Native "C:\Windows\System32\OpenSSH\ssh-keygen.exe" @("-q", "-t", "ed25519", "-N", '""', "-C", "labelrescue-runner", "-f", "$State\secrets\results_ed25519"))
    if (-not (Test-Path "$State\secrets\results_ed25519")) { Fail "couldn't make the results signing key." }
}
icacls "$State\secrets" /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" "*${helperSid}:(OI)(CI)R" /T | Out-Null
$env:GIT_ASKPASS = "C:/Program Files/LabelRescueRunner/askpass.sh"; $env:GIT_TERMINAL_PROMPT = "0"
foreach ($r in "labelrescue-jobs", "labelrescue-results", "labelrescue-photos") {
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

Say "Verification: the sealed box (a few minutes: import + seal self-test)"
Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
Task-Start "BoxRun"     # with no job waiting, BoxRun only runs its self-test
[void](Wait-Until { (Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue) -match '\S' } 1200)
$v = @(Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue)
Write-Host ($v -join "`n")
if (-not ($v -contains "SEAL OK")) { Fail "the box failed its seal self-test (see above). The runner is off." }
[void](Wait-Until { (Get-ScheduledTask -TaskName "BoxRun" -TaskPath "\LabelRescue\").State -ne "Running" } 300)

Say "Verification: audit"
$nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
"between" | Set-Content "$State\jobs\audit_mode.txt"; $nonce | Set-Content "$State\jobs\nonce.txt"
Task-Start "Audit"
[void](Wait-Until { (Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue) -contains "NONCE $nonce" } 300)
$a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
if (-not ($a -contains "NONCE $nonce") -or $a[0] -ne "PASS") { Fail "the audit failed: $($a -join ' | '). The runner is off." }

Say "Verification: other"
$bl = Get-BitLockerVolume -MountPoint C: -ErrorAction SilentlyContinue
Write-Host "Drive encryption on C: $(if ($bl) { $bl.ProtectionStatus } else { 'unknown' })"

"enabled" | Set-Content "$Flags\enabled.txt"
Enable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null
Task-Start "Helper"
Write-Host ""
Write-Host "Results signing key (send this line to Claude):"
Write-Host "runner@localhost $((Get-Content "$State\secrets\results_ed25519.pub") -replace ' labelrescue-runner$', '')"
Say "Done. The runner starts with Windows. To stop it: Task Scheduler > LabelRescue > disable Helper."
