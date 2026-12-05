# Runs as SYSTEM. VERIFY ONLY: no file changes in LRBox's areas, no
# impersonation, no hive loading. Writes PASS/FAIL + LRHelper's nonce + time to the SYSTEM-owned
# flag file. Kills LRBox processes and cancels LRBox BITS jobs (fixed actions, nothing parsed).
$Flags = "C:\ProgramData\LabelRescueRunner"
$env:WSL_UTF8 = "1"
$fail = New-Object System.Collections.Generic.List[string]
$boxSid = (Get-LocalUser LRBox).SID.Value
$betweenJobs = (Get-Content "C:\LabelRescueRunner\jobs\audit_mode.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -eq "between"
$nonce = (Get-Content "C:\LabelRescueRunner\jobs\nonce.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -replace '[^0-9a-f]', ''

# Processes and BITS jobs owned by LRBox.
Get-CimInstance Win32_Process | ForEach-Object {
    $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
    if ($o.Sid -eq $boxSid -and $betweenJobs) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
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

# LRBox's registry hive, when loaded (during a job): no COM classes, no extra environment.
$hku = "Registry::HKEY_USERS\$boxSid"
if (Test-Path $hku) {
    if ((Get-ChildItem "$hku\Software\Classes" -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) { $fail.Add("COM classes in LRBox hive") }
    $envNames = (Get-Item "$hku\Environment" -ErrorAction SilentlyContinue).Property | Where-Object { $_ -notin "TEMP", "TMP", "Path", "OneDrive" }
    if ($envNames) { $fail.Add("LRBox environment variables") }
}

# WSL version unchanged except through Update-Wsl.ps1.
$ver = (& "C:\Program Files\WSL\wsl.exe" --version | Select-String "WSL" | Select-Object -First 1) -as [string]
if ($ver -ne (Get-Content "$Flags\wsl-version.txt" -ErrorAction SilentlyContinue)) { $fail.Add("WSL version changed") }

$status = if ($fail.Count -eq 0) { "PASS" } else { "FAIL " + (($fail | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "; ") }
"$status`nNONCE $nonce`nTIME $([DateTime]::UtcNow.ToString('o'))" | Set-Content "$Flags\audit.txt" -Encoding ASCII
