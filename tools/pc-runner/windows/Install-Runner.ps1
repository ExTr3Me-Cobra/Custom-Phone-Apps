# DRAFT (not reviewed yet: do not run before the review). Label Rescue PC test runner installer.
# Run once, as administrator:  powershell -ExecutionPolicy Bypass -NoProfile -File Install-Runner.ps1
# Design: tools/pc-runner/DESIGN.md. Creates LRHelper and LRBox, installs the scripts read-only in
# C:\Program Files\LabelRescueRunner, sets the WSL seal (admin-owned .wslconfig, Hyper-V firewall,
# per-account firewall, 445 block, WebClient off), registers the tasks, runs the verification list,
# and enables the runner only if every required check passes.
#Requires -RunAsAdministrator
$ErrorActionPreference = "Stop"
Set-StrictMode -Version 3

$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"          # LRHelper's working state (mirror, secrets, jobs)
$Flags   = "C:\ProgramData\LabelRescueRunner"  # SYSTEM-owned: audit flag, expected WSL version
$RootfsUrl = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/pc-runner-rootfs-161/lr-rootfs.tar.gz"
$RootfsSha = "716052db741b6ea1579c8366536fe831139e04cd74dde887ed6c64a32b554c6b"  # build run 46934141082 (Canonical signature verified)
$WslHyperVId = "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}"

function Say($m) { Write-Host "== $m" }
function Fail($m) { Write-Host "INSTALL STOPPED: $m" -ForegroundColor Red; exit 1 }
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Write-Host "Installer SHA-256: $((Get-FileHash $MyInvocation.MyCommand.Path -Algorithm SHA256).Hash)"
Write-Host "Compare it with the reviewed value before continuing. Press Enter to go on, Ctrl+C to stop."; [void](Read-Host)

# --- WSL present and current, networkingMode=none supported ---
Say "WSL"
wsl.exe --install --no-distribution 2>$null | Out-Null
wsl.exe --update | Out-Null
$wslVer = (wsl.exe --version | Select-String "WSL" | Select-Object -First 1).ToString()
if (-not $wslVer) { Fail "WSL isn't available on this PC." }

# --- Accounts ---
Say "Accounts"
function New-RunnerUser($name) {
    if (-not (Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) {
        $pw = [System.Web.Security.Membership]::GeneratePassword(40, 8) 2>$null
        if (-not $pw) { $pw = -join ((1..40) | ForEach-Object { [char](Get-Random -Minimum 33 -Maximum 126) }) }
        New-LocalUser -Name $name -Password (ConvertTo-SecureString $pw -AsPlainText -Force) -PasswordNeverExpires -UserMayNotChangePassword -Description "Label Rescue runner" | Out-Null
    }
    (Get-LocalUser -Name $name).SID.Value
}
$helperSid = New-RunnerUser "LRHelper"
$boxSid    = New-RunnerUser "LRBox"
# Deny interactive and remote logon for both.
$inf = "$env:TEMP\lr-rights.inf"
secedit /export /cfg $inf /areas USER_RIGHTS | Out-Null
$cfg = Get-Content $inf
foreach ($right in "SeDenyInteractiveLogonRight", "SeDenyRemoteInteractiveLogonRight") {
    $line = $cfg | Where-Object { $_ -like "$right*" }
    $add = "*$helperSid,*$boxSid"
    if ($line) { $cfg = $cfg -replace [regex]::Escape($line), "$line,$add" } else { $cfg += "$right = $add" }
}
$cfg | Set-Content $inf -Encoding Unicode
secedit /configure /db "$env:TEMP\lr.sdb" /cfg $inf /areas USER_RIGHTS | Out-Null
Remove-Item $inf, "$env:TEMP\lr.sdb" -Force

# --- Folders and ACLs ---
Say "Folders"
New-Item -ItemType Directory -Force $Install, $State, $Flags, "$State\secrets", "$State\mirror", "$State\jobs" | Out-Null
Copy-Item "$here\*.ps1" $Install -Force
icacls $Install /inheritance:r /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${helperSid}:(OI)(CI)RX" "*${boxSid}:(OI)(CI)RX" | Out-Null
icacls $State /inheritance:r /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${helperSid}:(OI)(CI)M" | Out-Null
icacls "$State\secrets" /inheritance:r /grant:r "Administrators:(OI)(CI)F" "*${helperSid}:(OI)(CI)R" | Out-Null
# LRBox writes its seal self-test result to this one file and nothing else in LRHelper's state.
New-Item -ItemType File -Force "$State\jobs\selftest.txt" | Out-Null
icacls "$State\jobs\selftest.txt" /grant "*${boxSid}:(M)" | Out-Null
icacls $Flags /inheritance:r /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${helperSid}:(OI)(CI)R" | Out-Null

# --- Box image ---
Say "Box image"
$img = "$Install\lr-rootfs.tar.gz"
Invoke-WebRequest -UseBasicParsing $RootfsUrl -OutFile $img
if ((Get-FileHash $img -Algorithm SHA256).Hash -ne $RootfsSha.ToUpper()) { Remove-Item $img; Fail "box image hash mismatch" }
icacls $img /inheritance:r /grant:r "Administrators:F" "*${boxSid}:R" | Out-Null

# --- Tasks (S4U, no stored password, limited) ---
Say "Tasks"
function Register-RunnerTask($name, $user, $script, [switch]$System, $trigger) {
    $action = New-ScheduledTaskAction -Execute "powershell.exe" -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$Install\$script`""
    $principal = if ($System) { New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount -RunLevel Highest }
                 else { New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Limited }
    $settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 5) -StartWhenAvailable
    Register-ScheduledTask -TaskName "LabelRescue\$name" -Action $action -Principal $principal -Settings $settings -Trigger $trigger -Force | Out-Null
}
Register-RunnerTask "Helper"   "LRHelper" "Helper.ps1"   -trigger (New-ScheduledTaskTrigger -AtStartup)
Register-RunnerTask "BoxRun"   "LRBox"    "BoxRun.ps1"
Register-RunnerTask "BoxReset" "LRBox"    "BoxReset.ps1"
Register-RunnerTask "Audit"    $null      "Audit.ps1" -System
Register-RunnerTask "WslUpdate" $null     "Update-Wsl.ps1" -System -trigger (New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At 3am)
# LRHelper may only start BoxRun, BoxReset and Audit (read + execute on those tasks); LRBox has no rights on any.
$svc = New-Object -ComObject Schedule.Service; $svc.Connect()
foreach ($t in "BoxRun", "BoxReset", "Audit") {
    $task = $svc.GetFolder("\LabelRescue").GetTask($t)
    $task.SetSecurityDescriptor("D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;GRGX;;;$helperSid)", 0)
}

# --- LRBox profile, admin-owned root, admin-owned .wslconfig ---
Say "Box account profile"
Start-ScheduledTask -TaskName "LabelRescue\BoxReset"; Start-Sleep 20     # first S4U run creates the profile
$boxProfile = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq $boxSid).LocalPath
if (-not $boxProfile -or $boxProfile -like "*TEMP*") { Fail "LRBox profile wasn't created normally ($boxProfile)" }
@"
[wsl2]
networkingMode=none
dnsTunneling=false
autoProxy=false
firewall=true
guiApplications=false
nestedVirtualization=false
swap=0
memory=24GB
processors=24
defaultVhdSize=64GB
"@ | Set-Content "$boxProfile\.wslconfig" -Encoding ASCII
icacls "$boxProfile\.wslconfig" /inheritance:r /setowner Administrators | Out-Null
icacls "$boxProfile\.wslconfig" /grant:r "Administrators:F" "*${boxSid}:R" | Out-Null
icacls $boxProfile /setowner Administrators | Out-Null
icacls $boxProfile /grant:r "Administrators:(OI)(CI)F" "SYSTEM:(OI)(CI)F" "*${boxSid}:(RX)" | Out-Null
foreach ($sub in "AppData", "AppData\Local", "AppData\Local\Temp", "AppData\Local\lr-box") {
    New-Item -ItemType Directory -Force "$boxProfile\$sub" | Out-Null
    icacls "$boxProfile\$sub" /grant "*${boxSid}:(OI)(CI)M" | Out-Null
}
(Get-FileHash "$boxProfile\.wslconfig" -Algorithm SHA256).Hash | Set-Content "$Flags\wslconfig.sha256"

# --- Network seal ---
Say "Network seal"
Set-NetFirewallHyperVVMSetting -Name $WslHyperVId -DefaultInboundAction Block -DefaultOutboundAction Block
foreach ($dir in "Inbound", "Outbound") {
    New-NetFirewallRule -DisplayName "LabelRescue block LRBox $dir" -Direction $dir -Action Block -LocalUser "D:(A;;CC;;;$boxSid)" -ErrorAction SilentlyContinue | Out-Null
}
New-NetFirewallRule -DisplayName "LabelRescue block SMB out" -Direction Outbound -Protocol TCP -RemotePort 139, 445 -Action Block -ErrorAction SilentlyContinue | Out-Null
if (Get-Service WebClient -ErrorAction SilentlyContinue) { Stop-Service WebClient -Force; Set-Service WebClient -StartupType Disabled }
$wslVer | Set-Content "$Flags\wsl-version.txt"

# --- Secrets: relay token (owner pastes once), results signing key ---
Say "GitHub access key"
Write-Host "Paste the fine-grained GitHub token for labelrescue-jobs, labelrescue-results and labelrescue-photos:"
$tok = Read-Host -AsSecureString
[Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($tok)) | Set-Content "$State\secrets\token" -NoNewline
& "C:\Windows\System32\OpenSSH\ssh-keygen.exe" -q -t ed25519 -N '""' -C "labelrescue-runner" -f "$State\secrets\results_ed25519"
icacls "$State\secrets" /inheritance:r /grant:r "Administrators:(OI)(CI)F" "*${helperSid}:(OI)(CI)R" | Out-Null
Write-Host "Results signing key (tell Claude, or it reads it from the results repo):"
Get-Content "$State\secrets\results_ed25519.pub"

# --- Verification list (required checks; the runner stays off if any fails) ---
Say "Verification"
Start-ScheduledTask -TaskName "LabelRescue\BoxRun"     # BoxRun with no job pending runs its self-test mode
Start-Sleep 120
$v = Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue
Write-Host ($v -join "`n")
if (-not ($v -match "^SEAL OK$")) { Fail "the box failed its seal self-test (see above). The runner is off." }
Start-ScheduledTask -TaskName "LabelRescue\Audit"; Start-Sleep 20
if (-not ((Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue) -match "^PASS")) { Fail "the audit failed. The runner is off." }
"enabled" | Set-Content "$Flags\enabled.txt"
Start-ScheduledTask -TaskName "LabelRescue\Helper"
Say "Done. The runner starts with Windows. To stop it: Task Scheduler > LabelRescue > disable Helper."
