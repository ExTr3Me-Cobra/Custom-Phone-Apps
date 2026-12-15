# Runs as SYSTEM (task \LabelRescue\Recover; LRHelper may only start it, DESIGN.md v12). Brings a stuck
# WSL back without the owner. No input but one word in LRHelper's recover_mode.txt and its nonce:
#   "wsl"    = stop every LRBox process, stop the WSL service (killed if it doesn't stop), start it
#              again and check that wsl.exe answers. Changes nothing in LRBox's areas or the seal.
#   "reboot" = restart the PC with a 5-minute warning on screen (`shutdown /a` cancels), only when
#              the SYSTEM-side limits allow it: none in the last 6 hours, at most 3 in 7 days, and no
#              no-auto-reboot.txt in the flags folder (the owner's off switch). The runner starts by
#              itself at boot (Helper task: at startup), so the queue goes on without anyone signing in.
# Writes OK/FAIL + the nonce + time to the SYSTEM-owned flags folder (LRHelper reads it). Not a safety
# check: every job still needs the clean-up, the SYSTEM audit, harden and the seal test as before.
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$Flags = "C:\ProgramData\LabelRescueRunner"
$Wsl = "C:\Program Files\WSL\wsl.exe"
$env:WSL_UTF8 = "1"
$ErrorActionPreference = "Stop"
$mode = (Get-Content "C:\LabelRescueRunner\jobs\recover_mode.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -as [string]
$nonce = ((Get-Content "C:\LabelRescueRunner\jobs\recover_nonce.txt" -ErrorAction SilentlyContinue | Select-Object -First 1) -as [string]) -replace '[^0-9a-f]', ''
$log = "$Flags\recover-log.txt"
function Note($m) { try { "$([DateTime]::UtcNow.ToString('s'))Z $m" | Add-Content $log -Encoding ASCII } catch { } }
function Answer($s) { "$s`nNONCE $nonce`nTIME $([DateTime]::UtcNow.ToString('o'))" | Set-Content "$Flags\recover.txt" -Encoding ASCII; Note "$mode -> $s" }

# wsl.exe --version with a time limit: true when it answers.
function Wsl-Answers {
    try {
        $psi = New-Object System.Diagnostics.ProcessStartInfo $Wsl
        $psi.Arguments = "--version"; $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
        $p = [System.Diagnostics.Process]::Start($psi); [void]$p.StandardOutput.ReadToEndAsync(); [void]$p.StandardError.ReadToEndAsync()
        if (-not $p.WaitForExit(60000)) { try { $p.Kill() } catch { }; return $false }
        $p.ExitCode -eq 0
    } catch { $false }
}

try {
    if ($mode -eq "wsl") {
        $boxSid = (Get-LocalUser LRBox).SID.Value
        Get-CimInstance Win32_Process | ForEach-Object {
            $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
            if ($o.Sid -eq $boxSid) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        }
        # Store WSL's service, or the older built-in one.
        $svc = @("WslService", "LxssManager") | Where-Object { Get-Service $_ -ErrorAction SilentlyContinue } | Select-Object -First 1
        if (-not $svc) { throw "no WSL service found" }
        & sc.exe stop $svc | Out-Null
        $end = (Get-Date).AddSeconds(60)
        while ((Get-Service $svc).Status -ne "Stopped" -and (Get-Date) -lt $end) { Start-Sleep 2 }
        if ((Get-Service $svc).Status -ne "Stopped") {
            # A hung service: end its process (Dec 15: Wsl/Service/WSAETIMEDOUT left it unanswering).
            $id = (Get-CimInstance Win32_Service -Filter "Name='$svc'").ProcessId
            if ($id) { Stop-Process -Id $id -Force -ErrorAction SilentlyContinue }
            $end = (Get-Date).AddSeconds(30)
            while ((Get-Service $svc).Status -ne "Stopped" -and (Get-Date) -lt $end) { Start-Sleep 2 }
        }
        Start-Sleep 5
        & sc.exe start $svc | Out-Null
        $end = (Get-Date).AddSeconds(60)
        while ((Get-Service $svc).Status -ne "Running" -and (Get-Date) -lt $end) { Start-Sleep 2 }
        if (Wsl-Answers) { Answer "OK wsl restarted ($svc)" } else { Answer "FAIL wsl still not answering after a service restart" }
    }
    elseif ($mode -eq "reboot") {
        if (Test-Path "$Flags\no-auto-reboot.txt") { Answer "FAIL automatic PC restart turned off by the owner (no-auto-reboot.txt)"; return }
        $now = [DateTime]::UtcNow
        $past = @(Get-Content "$Flags\reboots.txt" -ErrorAction SilentlyContinue | ForEach-Object {
            try { [DateTime]::Parse($_, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::RoundtripKind).ToUniversalTime() } catch { }
        } | Where-Object { $_ -and ($now - $_).TotalDays -lt 7 })
        if (@($past | Where-Object { ($now - $_).TotalHours -lt 6 }).Count) { Answer "FAIL a PC restart already ran in the last 6 hours"; return }
        if ($past.Count -ge 3) { Answer "FAIL 3 PC restarts in 7 days: the owner must look"; return }
        @($past | ForEach-Object { $_.ToString('o') }) + $now.ToString('o') | Set-Content "$Flags\reboots.txt" -Encoding ASCII
        Answer "OK PC restart in 5 minutes"
        & shutdown.exe /r /t 300 /d p:4:1 /c "Label Rescue runner: WSL is stuck, so the PC restarts in 5 minutes. To cancel: shutdown /a"
    }
    elseif ($mode -eq "check") { Answer "OK ready" }   # the install/CI check: plumbing only, changes nothing
    else { Answer "FAIL unknown mode" }
} catch { Answer ("FAIL " + ($_.Exception.Message -replace '[^\x20-\x7E]', '?')) }
