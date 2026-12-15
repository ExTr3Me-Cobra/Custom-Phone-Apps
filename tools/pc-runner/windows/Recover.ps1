# Runs as SYSTEM (task \LabelRescue\Recover; LRHelper may only start it, DESIGN.md v12). Brings a stuck
# WSL back without the owner. No input but one word in LRHelper's recover_mode.txt and its nonce:
#   "wsl"  = stop every LRBox process, stop the WSL service (killed if it doesn't stop), start it
#            again and check that wsl.exe answers. Changes nothing in LRBox's areas or the seal.
#   "deep" = everything "wsl" does, plus: end every WSL process on the PC (wsl, wslhost, wslrelay,
#            wslservice, wslg), kill WSL's own virtual machine through the Host Compute Service
#            (hcsdiag kill, only machines whose owner is WSL), and restart the Host Compute Service
#            itself when no other (non-WSL) machine or container is running on it.
# Never restarts or shuts down the PC (owner, Dec 15: "I don't want it to be able to restart the PC").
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

# Ends every process LRBox owns.
function Stop-BoxProcs {
    $boxSid = (Get-LocalUser LRBox).SID.Value
    Get-CimInstance Win32_Process | ForEach-Object {
        $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
        if ($o.Sid -eq $boxSid) { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    }
}

# Stops a service; a hung one has its process ended (Dec 15: Wsl/Service/WSAETIMEDOUT left it unanswering).
function Stop-Svc([string]$svc) {
    & sc.exe stop $svc | Out-Null
    $end = (Get-Date).AddSeconds(60)
    while ((Get-Service $svc).Status -ne "Stopped" -and (Get-Date) -lt $end) { Start-Sleep 2 }
    if ((Get-Service $svc).Status -ne "Stopped") {
        $id = (Get-CimInstance Win32_Service -Filter "Name='$svc'").ProcessId
        if ($id) { Stop-Process -Id $id -Force -ErrorAction SilentlyContinue }
        $end = (Get-Date).AddSeconds(30)
        while ((Get-Service $svc).Status -ne "Stopped" -and (Get-Date) -lt $end) { Start-Sleep 2 }
    }
    (Get-Service $svc).Status -eq "Stopped"
}

function Start-Svc([string]$svc) {
    & sc.exe start $svc | Out-Null
    $end = (Get-Date).AddSeconds(60)
    while ((Get-Service $svc).Status -ne "Running" -and (Get-Date) -lt $end) { Start-Sleep 2 }
}

# hcsdiag list -> one entry per compute system: @{ id; text } (the owner name, e.g. WSL, is in text).
function Hcs-List {
    $hcs = "$env:SystemRoot\System32\hcsdiag.exe"
    if (-not (Test-Path $hcs)) { return @() }
    $out = @(& $hcs list 2>$null); $list = @(); $cur = $null
    foreach ($l in $out) {
        if ($l -match '^\s*([0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12})') {
            if ($cur) { $list += $cur }; $cur = @{ id = $Matches[1]; text = $l }
        } elseif ($cur) { $cur.text += " " + $l }
    }
    if ($cur) { $list += $cur }
    $list
}

try {
    $svc = @("WslService", "LxssManager") | Where-Object { Get-Service $_ -ErrorAction SilentlyContinue } | Select-Object -First 1
    if ($mode -eq "wsl") {
        Stop-BoxProcs
        if (-not $svc) { throw "no WSL service found" }
        [void](Stop-Svc $svc)
        Start-Sleep 5; Start-Svc $svc
        if (Wsl-Answers) { Answer "OK wsl restarted ($svc)" } else { Answer "FAIL wsl still not answering after a service restart" }
    }
    elseif ($mode -eq "deep") {
        Stop-BoxProcs
        if (-not $svc) { throw "no WSL service found" }
        $steps = @()
        if (-not (Stop-Svc $svc)) { $steps += "service would not stop" }
        foreach ($n in "wsl", "wslhost", "wslrelay", "wslservice", "wslg") {
            Get-Process -Name $n -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
        }
        $hcs = "$env:SystemRoot\System32\hcsdiag.exe"
        $wslVms = @(Hcs-List | Where-Object { $_.text -match '\bWSL\b' })
        foreach ($v in $wslVms) { & $hcs kill $v.id 2>$null | Out-Null }
        if ($wslVms.Count) { $steps += "killed $($wslVms.Count) WSL machine(s)" }
        Start-Sleep 5
        $left = @(Hcs-List)
        if (@($left | Where-Object { $_.text -match '\bWSL\b' }).Count -or (Get-Process vmmemWSL -ErrorAction SilentlyContinue)) {
            if ($left.Count -eq @($left | Where-Object { $_.text -match '\bWSL\b' }).Count -and (Get-Service vmcompute -ErrorAction SilentlyContinue)) {
                if (Stop-Svc "vmcompute") { $steps += "Host Compute Service restarted" } else { $steps += "Host Compute Service would not stop" }
                Start-Svc "vmcompute"
            } else { $steps += "WSL machine still there; other machines running, so the Host Compute Service was left alone" }
        }
        Start-Sleep 5; Start-Svc $svc
        if (Wsl-Answers) { Answer ("OK deep wsl reset ($svc; " + ($steps -join "; ") + ")") }
        else { Answer ("FAIL wsl still not answering after a deep reset (" + ($steps -join "; ") + "): the owner must restart the PC") }
    }
    elseif ($mode -eq "check") { Answer "OK ready" }   # the install/CI check: plumbing only, changes nothing
    else { Answer "FAIL unknown mode" }
} catch { Answer ("FAIL " + ($_.Exception.Message -replace '[^\x20-\x7E]', '?')) }
