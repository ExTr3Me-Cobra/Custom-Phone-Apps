# Runs as LRBox (S4U task \LabelRescue\BoxRun, started only by LRHelper). Holds no secrets.
# Connects to LRHelper's pipe first (if a job waits), then makes a fresh WSL box from the pinned
# image and runs the seal self-test; only then streams the job bundle in, runs it sealed, and sends
# back the capped result text and the returned-files tar. Everything else in the box is thrown away.
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"   # no user modules
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }   # module commands (tasks, firewall) ignore the line above
$Install = "C:\Program Files\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Wsl     = "C:\Program Files\WSL\wsl.exe"
$Pipe    = "LabelRescueRunnerJob"
$Box     = "lr-box"
$Dir     = Join-Path $env:USERPROFILE "AppData\Local\lr-box"   # USERPROFILE comes from HKLM, not LRBox's hive
$SelfTestOut = "C:\LabelRescueRunner\jobs\selftest.txt"   # LRBox has write on this one file (install)
$env:WSL_UTF8 = "1"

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
  // Copies exactly n bytes from src to dst (the job bundle: pipe -> wsl stdin, never held whole).
  public static void CopyN(Stream src, Stream dst, long n) {
    var b = new byte[1 << 20];
    while (n > 0) {
      int k = src.Read(b, 0, (int)System.Math.Min(b.Length, n));
      if (k <= 0) throw new EndOfStreamException("bundle cut short");
      dst.Write(b, 0, k); n -= k;
    }
  }
}
"@

# Runs wsl.exe with a clean environment; stdin from a stream (n bytes) or nothing; stdout and stderr
# both drained (stderr thrown away) so neither can stall it; stdout capped at $maxOut bytes.
function Run-Wsl([string[]]$argv, [int]$timeoutSec = 300, [int]$maxOut = 204800, [IO.Stream]$inStream = $null, [long]$inLen = 0) {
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
        if ($inStream) { [Drain]::CopyN($inStream, $p.StandardInput.BaseStream, $inLen) }
    } finally { try { $p.StandardInput.Close() } catch { } }
    if (-not $p.WaitForExit($timeoutSec * 1000)) { try { $p.Kill() } catch {}; Wsl-Quiet @("--shutdown") | Out-Null; throw "wsl timed out: $($argv[-1])" }
    [void]$outTask.Wait(10000); [void]$errTask.Wait(10000)
    ,$outMs.ToArray()
}
# wsl.exe for housekeeping: stderr dropped, never an exception (PS 5.1 + "Stop" + 2> would throw).
function Wsl-Quiet([string[]]$a) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try { & $Wsl @a 2>&1 | Where-Object { $_ -isnot [Management.Automation.ErrorRecord] } } finally { $ErrorActionPreference = $old }
}
function Text([byte[]]$b) { [Text.Encoding]::ASCII.GetString($b) }

function Assert-Sealed {
    if ($env:USERPROFILE -notlike "C:\Users\LRBox*" -or $env:USERPROFILE -like "*TEMP*") { throw "LRBox has a temporary profile" }
    $want = (Get-Content "$Flags\wslconfig.sha256").Trim()
    $cfg = Join-Path $env:USERPROFILE ".wslconfig"
    if ((Get-Item $cfg -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw ".wslconfig is a link" }
    if ((Get-FileHash $cfg -Algorithm SHA256).Hash -ne $want) { throw ".wslconfig changed" }
    if ((Get-FileHash "$Install\lr-rootfs.tar.gz" -Algorithm SHA256).Hash -ne (Get-Content "$Flags\rootfs.sha256").Trim()) { throw "box image changed" }
}

$c = $null
try {
    # A job? LRHelper is the pipe server (it starts this task only after creating the pipe);
    # connect at Identification level and say hello so it can check who we are.
    $c = New-Object System.IO.Pipes.NamedPipeClientStream(".", $Pipe, [System.IO.Pipes.PipeDirection]::InOut,
        [System.IO.Pipes.PipeOptions]::None, [System.Security.Principal.TokenImpersonationLevel]::Identification)
    try { $c.Connect(5000) } catch { $c.Dispose(); $c = $null }
    if ($c) {
        $br = New-Object System.IO.BinaryReader($c); $bw = New-Object System.IO.BinaryWriter($c)
        $bw.Write([int32]0x5842524C); $bw.Flush()
        $hours = [Math]::Max(1, [Math]::Min(12, $br.ReadInt32()))
    }

    Assert-Sealed
    Wsl-Quiet @("--shutdown") | Out-Null
    # Distro names have no spaces; anything else is wsl.exe's own wording ("There are no ...").
    $running = @(Wsl-Quiet @("--list", "--running", "--quiet") | ForEach-Object { ($_ -replace "`0", "").Trim() } | Where-Object { $_ -match '^[A-Za-z0-9._-]+$' })
    if ($running.Count) { throw "a WSL VM is still running" }
    Wsl-Quiet @("--unregister", $Box) | Out-Null
    New-Item -ItemType Directory -Force $Dir | Out-Null
    Wsl-Quiet @("--import", $Box, $Dir, "$Install\lr-rootfs.tar.gz", "--version", "2") | Out-Null
    if ($LASTEXITCODE) { throw "wsl --import failed" }
    $seal = (Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/seal-test.sh") -timeoutSec 600)).Trim()
    # Owner-accepted findings (owner's decision, Dec 6 2026; DESIGN.md "Seal findings accepted by the
    # owner"): WSL lets the outer box layer reach the host over vsock and registers its interop handler,
    # with no setting to turn either off. Job code runs inside bubblewrap, where both are checked and
    # stay mandatory ("from sandbox" / "visible in the sandbox"). Only these exact lines are accepted;
    # any other line, or nothing at all, keeps the runner off. To be closed by the outer-layer fix.
    $accepted = @("SEAL FAIL vsock to host", "SEAL FAIL binfmt interop")
    $lines = @($seal -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    $ok = ($seal -eq "SEAL OK") -or ($lines.Count -gt 0 -and -not @($lines | Where-Object { $accepted -notcontains $_ }).Count)
    if ($ok -and $seal -ne "SEAL OK") { $seal = (($lines | ForEach-Object { "$_ (accepted by owner)" }) + "SEAL OK") -join "`n" }
    $seal | Set-Content $SelfTestOut -Encoding ASCII
    if (-not $ok) { throw "seal self-test failed" }

    if ($c) {
        if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
        $len = $br.ReadInt64()
        if ($len -le 0 -or $len -gt 1500MB) { throw "bad bundle length" }
        $r = Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/receive.sh") -timeoutSec 1200 -inStream $c -inLen $len)
        if ($r -notmatch "^RECEIVED") { throw "receive failed" }
        [void](Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/sandbox.sh", "/opt/lr/run-job.sh") -timeoutSec ($hours * 3600))
        $text = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/result.sh") -timeoutSec 120
        $files = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/files.sh") -timeoutSec 600 -maxOut 268436480
        $bw.Write([int64]$text.Length); $bw.Write($text)
        $bw.Write([int64]$files.Length); $bw.Write($files); $bw.Flush()
    }
} catch {
    # Added after any "SEAL FAIL <check>" lines, so the reason stays visible.
    "UNSAFE $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII
} finally {
    if ($c) { try { $c.Dispose() } catch { } }
    Wsl-Quiet @("--unregister", $Box) | Out-Null
    Wsl-Quiet @("--shutdown") | Out-Null
    if (Test-Path $Dir) { Get-ChildItem $Dir -Force | Where-Object { -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) } | Remove-Item -Force -Recurse:$false -ErrorAction SilentlyContinue }
}
