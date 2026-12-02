# DRAFT (not reviewed). Runs as LRBox (S4U task "LabelRescue\BoxRun", started only by LRHelper).
# Holds no secrets. Makes a fresh WSL box from the pinned image, runs the seal self-test, then (if
# LRHelper's pipe offers a job) streams the job bundle in, runs it sealed, and sends back only the
# capped result text. Everything else in the box is thrown away.
$ErrorActionPreference = "Stop"
$Install = "C:\Program Files\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$Pipe    = "LabelRescueRunnerJob"
$Box     = "lr-box"
$Dir     = Join-Path $env:LOCALAPPDATA "lr-box"
$SelfTestOut = "C:\LabelRescueRunner\jobs\selftest.txt"   # LRHelper-owned folder; LRBox gets write on this one file at install

function Run-Wsl([string[]]$argv, [byte[]]$stdin = $null, [int]$timeoutSec = 300, [int]$maxOut = 204800) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo $Wsl
    $psi.Arguments = ($argv | ForEach-Object { if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ } }) -join ' '
    $psi.UseShellExecute = $false; $psi.RedirectStandardInput = $true; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
    $psi.EnvironmentVariables.Clear(); $psi.EnvironmentVariables["SystemRoot"] = $env:SystemRoot
    $p = [System.Diagnostics.Process]::Start($psi)
    if ($stdin) { $p.StandardInput.BaseStream.Write($stdin, 0, $stdin.Length) }
    $p.StandardInput.Close()
    $buf = New-Object byte[] $maxOut; $n = 0
    $task = $p.StandardOutput.BaseStream.ReadAsync($buf, 0, $maxOut)
    if (-not $p.WaitForExit($timeoutSec * 1000)) { try { $p.Kill() } catch {}; & $Wsl --shutdown; throw "wsl timed out: $($argv -join ' ')" }
    if ($task.Wait(5000)) { $n = $task.Result }
    [System.Text.Encoding]::ASCII.GetString($buf, 0, $n)
}

function Assert-Sealed {
    if ($env:USERPROFILE -notlike "C:\Users\LRBox*" -or $env:USERPROFILE -like "*TEMP*") { throw "LRBox has a temporary profile" }
    $want = (Get-Content "$Flags\wslconfig.sha256").Trim()
    $cfg = Join-Path $env:USERPROFILE ".wslconfig"
    if ((Get-Item $cfg -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw ".wslconfig is a link" }
    if ((Get-FileHash $cfg -Algorithm SHA256).Hash -ne $want) { throw ".wslconfig changed" }
    if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled" -and -not $selfTestOnly) { throw "runner not enabled" }
}

$selfTestOnly = $true
$result = "NO JOB"
try {
    Assert-Sealed
    & $Wsl --shutdown
    if ((& $Wsl --list --running --quiet) -match '\S') { throw "a WSL VM is still running" }
    & $Wsl --unregister $Box 2>$null | Out-Null
    New-Item -ItemType Directory -Force $Dir | Out-Null
    & $Wsl --import $Box $Dir "$Install\lr-rootfs.tar.gz" --version 2 | Out-Null
    $seal = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/seal-test.sh") -timeoutSec 120
    $seal | Set-Content $SelfTestOut -Encoding ASCII
    if ($seal.Trim() -ne "SEAL OK") { throw "seal self-test failed" }

    # A job? LRHelper is the pipe server; connect as client at Identification level.
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", $Pipe, [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    try { $c.Connect(3000) } catch { $c = $null }
    if ($c) {
        $selfTestOnly = $false
        $br = New-Object System.IO.BinaryReader($c); $bw = New-Object System.IO.BinaryWriter($c)
        $len = $br.ReadInt64()
        if ($len -le 0 -or $len -gt 3GB) { throw "bad bundle length" }
        $bundle = $br.ReadBytes([int]$len)            # TODO(review): stream in chunks instead of one array for >2 GB
        $r = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/receive.sh") -stdin $bundle -timeoutSec 600
        if ($r -notmatch "^RECEIVED") { throw "receive failed" }
        $bundle = $null; [GC]::Collect()
        [void](Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/sandbox.sh", "/opt/lr/run-job.sh") -timeoutSec 14400)
        $result = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/result.sh") -timeoutSec 60
        $bytes = [System.Text.Encoding]::ASCII.GetBytes($result)
        $bw.Write([int64]$bytes.Length); $bw.Write($bytes); $bw.Flush(); $c.Dispose()
    }
} catch {
    "UNSAFE $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Set-Content $SelfTestOut -Encoding ASCII
} finally {
    & $Wsl --unregister $Box 2>$null | Out-Null
    & $Wsl --shutdown 2>$null
    if (Test-Path $Dir) { Get-ChildItem $Dir -Force | Where-Object { -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) } | Remove-Item -Force -Recurse:$false -ErrorAction SilentlyContinue }
}
