# Runs as LRBox (S4U task "LabelRescue\BoxRun", started only by LRHelper). Holds no secrets. Makes
# a fresh WSL box from the pinned image, runs the seal self-test, then (if LRHelper's pipe offers a
# job) streams the job bundle in, runs it sealed, and sends back only the capped result text and
# the returned-files tar. Everything else in the box is thrown away.
$ErrorActionPreference = "Stop"
$Install = "C:\Program Files\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$Pipe    = "LabelRescueRunnerJob"
$Box     = "lr-box"
$Dir     = Join-Path $env:LOCALAPPDATA "lr-box"
$SelfTestOut = "C:\LabelRescueRunner\jobs\selftest.txt"   # LRBox has write on this one file (install)
$env:WSL_UTF8 = "1"

# Runs wsl.exe with a clean environment; stdin from a byte array; stdout and stderr both drained
# (stderr thrown away) so neither can fill up and stall it; stdout capped at $maxOut bytes.
function Run-Wsl([string[]]$argv, [byte[]]$stdin = $null, [int]$timeoutSec = 300, [int]$maxOut = 204800) {
    foreach ($a in $argv) { if ($a -notmatch '^[A-Za-z0-9_./=-]+$') { throw "unexpected wsl argument" } }
    $psi = New-Object System.Diagnostics.ProcessStartInfo $Wsl
    $psi.Arguments = $argv -join ' '
    $psi.UseShellExecute = $false; $psi.RedirectStandardInput = $true; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
    $psi.EnvironmentVariables.Clear(); $psi.EnvironmentVariables["SystemRoot"] = $env:SystemRoot; $psi.EnvironmentVariables["WSL_UTF8"] = "1"
    $p = [System.Diagnostics.Process]::Start($psi)
    $outMs = New-Object IO.MemoryStream
    $outTask = [Drain]::Capped($p.StandardOutput.BaseStream, $outMs, $maxOut)
    $errTask = [Drain]::Capped($p.StandardError.BaseStream, $null, 0)
    try {
        if ($stdin) { $p.StandardInput.BaseStream.Write($stdin, 0, $stdin.Length) }
        $p.StandardInput.Close()
    } catch { }
    if (-not $p.WaitForExit($timeoutSec * 1000)) { try { $p.Kill() } catch {}; & $Wsl --shutdown; throw "wsl timed out: $($argv[-1])" }
    [void]$outTask.Wait(10000); [void]$errTask.Wait(10000)
    ,$outMs.ToArray()
}
Add-Type @"
using System.IO; using System.Threading.Tasks;
public static class Drain {
  // Reads src to its end on a worker thread; keeps at most max bytes in dst (null: keeps nothing).
  public static Task Capped(Stream src, MemoryStream dst, long max) {
    return Task.Run(() => {
      var b = new byte[65536]; int n;
      while ((n = src.Read(b, 0, b.Length)) > 0)
        if (dst != null && dst.Length < max) dst.Write(b, 0, (int)System.Math.Min(n, max - dst.Length));
    });
  }
}
"@
function Text([byte[]]$b) { [Text.Encoding]::ASCII.GetString($b) }

function Assert-Sealed {
    if ($env:USERPROFILE -notlike "C:\Users\LRBox*" -or $env:USERPROFILE -like "*TEMP*") { throw "LRBox has a temporary profile" }
    $want = (Get-Content "$Flags\wslconfig.sha256").Trim()
    $cfg = Join-Path $env:USERPROFILE ".wslconfig"
    if ((Get-Item $cfg -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw ".wslconfig is a link" }
    if ((Get-FileHash $cfg -Algorithm SHA256).Hash -ne $want) { throw ".wslconfig changed" }
    if ((Get-FileHash "$Install\lr-rootfs.tar.gz" -Algorithm SHA256).Hash -ne (Get-Content "$Flags\rootfs.sha256").Trim()) { throw "box image changed" }
}

$result = "NO JOB"
try {
    Assert-Sealed
    & $Wsl --shutdown
    if ((& $Wsl --list --running --quiet 2>$null) -match '[A-Za-z0-9]') { throw "a WSL VM is still running" }
    & $Wsl --unregister $Box 2>$null | Out-Null
    New-Item -ItemType Directory -Force $Dir | Out-Null
    & $Wsl --import $Box $Dir "$Install\lr-rootfs.tar.gz" --version 2 | Out-Null
    if ($LASTEXITCODE) { throw "wsl --import failed" }
    $seal = (Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/seal-test.sh") -timeoutSec 300)).Trim()
    $seal | Set-Content $SelfTestOut -Encoding ASCII
    if ($seal -ne "SEAL OK") { throw "seal self-test failed" }

    # A job? LRHelper is the pipe server; connect as client at Identification level.
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", $Pipe, [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    try { $c.Connect(5000) } catch { $c = $null }
    if ($c) {
        if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
        $br = New-Object System.IO.BinaryReader($c); $bw = New-Object System.IO.BinaryWriter($c)
        $bw.Write([int32]0x5842524C); $bw.Flush()            # hello: lets the helper identify this account
        $len = $br.ReadInt64()
        if ($len -le 0 -or $len -gt 1500MB) { throw "bad bundle length" }
        $bundle = $br.ReadBytes([int]$len)
        $r = Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/receive.sh") -stdin $bundle -timeoutSec 1200)
        $bundle = $null; [GC]::Collect()
        if ($r -notmatch "^RECEIVED") { throw "receive failed" }
        [void](Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/sandbox.sh", "/opt/lr/run-job.sh") -timeoutSec 45000)
        $text = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/result.sh") -timeoutSec 120
        $files = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/files.sh") -timeoutSec 600 -maxOut 268436480
        $bw.Write([int64]$text.Length); $bw.Write($text)
        $bw.Write([int64]$files.Length); $bw.Write($files); $bw.Flush(); $c.Dispose()
    }
} catch {
    "UNSAFE $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Set-Content $SelfTestOut -Encoding ASCII
} finally {
    & $Wsl --unregister $Box 2>$null | Out-Null
    & $Wsl --shutdown 2>$null
    if (Test-Path $Dir) { Get-ChildItem $Dir -Force | Where-Object { -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) } | Remove-Item -Force -Recurse:$false -ErrorAction SilentlyContinue }
}
