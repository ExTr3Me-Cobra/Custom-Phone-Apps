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
$StopIn = "C:\LabelRescueRunner\jobs\stop.txt"   # "stop" = Claude asked to stop the running job (LRBox may read it)
$SelfTestOut = "C:\LabelRescueRunner\jobs\selftest.txt"   # LRBox has write on this one file (install)
$Live = "C:\LabelRescueRunner\status\live"                # LRBox may write here (install); the dashboard reads it
$env:WSL_UTF8 = "1"

Add-Type @"
using System.Runtime.InteropServices;
public static class LiveMove {
  [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
  static extern bool MoveFileExW(string from, string to, uint flags);
  // MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH: the new copy takes the old one's place in one step.
  public static bool Swap(string from, string to) { return MoveFileExW(from, to, 0x1 | 0x8); }
}
"@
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
function Run-Wsl([string[]]$argv, [int]$timeoutSec = 300, [int]$maxOut = 204800, [IO.Stream]$inStream = $null, [long]$inLen = 0, [scriptblock]$whileRunning = $null, [switch]$noShutdown) {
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
    if ($whileRunning) {   # e.g. the live view, every 2 s until the process ends or the time is up
        $until = [DateTime]::Now.AddSeconds($timeoutSec)
        $poll = $true   # a failed or slow poll stops the polling, nothing else
        while (-not $p.WaitForExit(2000) -and [DateTime]::Now -lt $until) { if ($poll) { try { & $whileRunning } catch { $poll = $false; "POLL OFF: $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII } } }
        $timeoutSec = [Math]::Max(1, [int]($until - [DateTime]::Now).TotalSeconds)
    }
    if (-not $p.WaitForExit($timeoutSec * 1000)) {
        try { $p.Kill() } catch {}
        if (-not $noShutdown) { Wsl-Bounded @("--shutdown") 120 }   # the live poll never stops the VM (review Dec 6)
        throw "wsl timed out: $($argv[-1])"
    }
    [void]$outTask.Wait(10000); [void]$errTask.Wait(10000)
    ,$outMs.ToArray()
}
# The live view (DESIGN.md v10): live.sh's framed output, checked frame by frame; anything off drops
# the whole read. Files go to $Live (LRBox may write there; the owner's dashboard reads it).
function Write-Live([byte[]]$b) {
    $pos = 0; $files = @{}
    while ($true) {
        if ($null -eq $b -or $b.Length -eq 0) { return "nothing read" }
        $nl = [Array]::IndexOf($b, [byte]10, $pos); if ($nl -lt 0 -or $nl - $pos -gt 80) { return "bad frame line at byte $pos of $($b.Length)" }
        $h = [Text.Encoding]::ASCII.GetString($b, $pos, $nl - $pos); $pos = $nl + 1
        if ($h -ceq "END") { break }
        if ($h -cnotmatch '^FILE ([a-z0-9_-]{1,40}\.(txt|ppm)) ([0-9]{1,7})$' -or $files.Count -ge 40) { return "bad header '$($h.Substring(0, [Math]::Min(40, $h.Length)) -replace '[^\x20-\x7E]', '?')'" }
        $name = $Matches[1]; $n = [int]$Matches[3]
        if ($n -gt 1MB -or $pos + $n -gt $b.Length) { return "file $name cut short ($n bytes, $($b.Length - $pos) left)" }
        $d = New-Object byte[] $n; [Array]::Copy($b, $pos, $d, 0, $n); $pos += $n; $files[$name] = $d
    }
    # The short text status for Claude (DESIGN.md v11): live.txt's title/step/progress lines plus the test's
    # own status.txt (ScanWatch), sent to the Helper over the pipe by the job loop below. Text only, no pictures.
    $st = @()
    if ($files.ContainsKey("live.txt")) { $st += @(([Text.Encoding]::ASCII.GetString($files["live.txt"]) -split "`n") | Where-Object { $_ -cmatch '^(title|step|progress)=' } | Select-Object -First 3) }
    if ($files.ContainsKey("sys.txt")) { $st += @(([Text.Encoding]::ASCII.GetString($files["sys.txt"]) -split "`n") | Where-Object { $_ -cmatch '^memory=' } | Select-Object -First 1) }
    if ($files.ContainsKey("status.txt")) { $st += @([Text.Encoding]::ASCII.GetString($files["status.txt"]) -split "`n" | Select-Object -First 30) }
    $script:liveStatus = (($st | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "`n").Trim()
    if ((Get-Item $Live -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "live folder is a link" }
    foreach ($f in @(Get-ChildItem -LiteralPath $Live -Force)) {
        if (($f.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $f.PSIsContainer -or -not $files.ContainsKey($f.Name)) { Remove-LiveEntry $f; $script:liveSeen.Remove($f.Name) }
    }
    # Only files whose bytes changed, each written under a dot-name and swapped in whole (the dashboard
    # never reads half a picture, and unchanged pictures keep their time so its cache holds).
    $sha = [Security.Cryptography.SHA256]::Create(); $skip = $null
    foreach ($k in $files.Keys) {
        $h = [BitConverter]::ToString($sha.ComputeHash($files[$k]))
        if ($script:liveSeen[$k] -eq $h -and (Test-Path -LiteralPath (Join-Path $Live $k))) { continue }
        $dst = Join-Path $Live $k; $tmp = Join-Path $Live ".$k"
        # Swapped in by an atomic rename that replaces the old copy (File.Replace failed on the owner's
        # PC after the first picture: the live view froze on its first message, Dec 6). A file briefly held
        # by something else (a virus scan of the new copy) is tried again on the next poll, never fatal.
        try {
            [IO.File]::WriteAllBytes($tmp, $files[$k])
            $ok = $false
            for ($t = 0; $t -lt 5 -and -not $ok; $t++) { $ok = [LiveMove]::Swap($tmp, $dst); if (-not $ok) { Start-Sleep -Milliseconds 100 } }
            if ($ok) { $script:liveSeen[$k] = $h } else { $skip = "couldn't swap in $k (error $([Runtime.InteropServices.Marshal]::GetLastWin32Error()))"; try { [IO.File]::Delete($tmp) } catch { } }
        } catch { $skip = "couldn't write $($k): $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" }
    }
    $skip
}
$script:liveSeen = @{}
# Removes one entry of the live folder without following it (a junction loses only the link).
function Remove-LiveEntry($f) {
    try {
        if ($f.PSIsContainer) { if ($f.Attributes -band [IO.FileAttributes]::ReparsePoint) { [IO.Directory]::Delete($f.FullName) } else { & cmd.exe /d /c rmdir /s /q "$($f.FullName)" 2>$null | Out-Null } }
        else { [IO.File]::Delete($f.FullName) }
    } catch { }
}
function Clear-Live {
    $script:liveSeen = @{}
    $d = Get-Item -LiteralPath $Live -Force -ErrorAction SilentlyContinue
    if ($d -and -not ($d.Attributes -band [IO.FileAttributes]::ReparsePoint)) { foreach ($f in @(Get-ChildItem -LiteralPath $Live -Force)) { Remove-LiveEntry $f } }
}

# wsl.exe for housekeeping: stderr dropped, never an exception (PS 5.1 + "Stop" + 2> would throw).
# wsl.exe for setup with a time limit (review Dec 14: an unanswering WSL at the box start held this task,
# and the Helper's pipe write with it, for up to 14 h). Stdout lines out, stderr dropped, $LASTEXITCODE set;
# throws when the time is up (the finally below then cleans up with Wsl-Bounded).
function Wsl-Quiet([string[]]$a, [int]$sec = 600) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo $Wsl
    $psi.Arguments = ($a | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } }) -join ' '
    $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
    $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
    $p = [System.Diagnostics.Process]::Start($psi)
    $o = $p.StandardOutput.ReadToEndAsync(); $e = $p.StandardError.ReadToEndAsync()
    if (-not $p.WaitForExit($sec * 1000)) { try { $p.Kill() } catch { }; $global:LASTEXITCODE = 1; throw "wsl $($a[0]) did not answer in $sec s" }
    $p.WaitForExit(); $global:LASTEXITCODE = $p.ExitCode
    if (-not $o.Wait(10000)) { throw "wsl $($a[0]) output did not end" }   # review Dec 14: a child holding stdout
    @($o.Result -split "`r?`n" | Where-Object { $_ -ne "" })
}
# wsl.exe for cleanup with a time limit: a WSL that stopped answering (Dec 14: Windows ran out of socket
# buffers) must not keep this task, and with it every later job, waiting for hours. Never throws.
function Wsl-Bounded([string[]]$a, [int]$sec) {
    try { $p = Start-Process -FilePath $Wsl -ArgumentList $a -NoNewWindow -PassThru; if (-not $p.WaitForExit($sec * 1000)) { try { $p.Kill() } catch { } } } catch { }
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
    # No job waiting = a timeout (install check, normal); any other connect error is kept and noted
    # after the seal line (audit W7), never before it: the installer reads the first line written.
    $noPipe = $null
    try { $c.Connect(5000) } catch { $e = $_.Exception; if ($e.InnerException) { $e = $e.InnerException }; if ($e -isnot [TimeoutException]) { $noPipe = "no job pipe: $($e.Message -replace '[^\x20-\x7E]', '?')" }; $c.Dispose(); $c = $null }
    if ($c) {
        $br = New-Object System.IO.BinaryReader($c); $bw = New-Object System.IO.BinaryWriter($c)
        $bw.Write([int32]0x5842524C); $bw.Flush()
        $hours = [Math]::Max(1, [Math]::Min(12, $br.ReadInt32()))
    }

    Assert-Sealed
    Clear-Live
    Wsl-Quiet @("--shutdown") 120 | Out-Null
    # Distro names have no spaces; anything else is wsl.exe's own wording ("There are no ...").
    $running = @(Wsl-Quiet @("--list", "--running", "--quiet") | ForEach-Object { ($_ -replace "`0", "").Trim() } | Where-Object { $_ -match '^[A-Za-z0-9._-]+$' })
    if ($running.Count) { throw "a WSL VM is still running" }
    Wsl-Quiet @("--unregister", $Box) | Out-Null
    New-Item -ItemType Directory -Force $Dir | Out-Null
    # Faster start (DESIGN.md v10): a copy of the unpacked box disk the installer made from the same
    # pinned image (admin-owned, hash checked), imported in place; else the image itself as before.
    $vhd = "$Install\lr-box.vhdx"; $vhdSum = "$Flags\vhdx.sha256"
    $fast = $false
    if ((Test-Path $vhd) -and (Test-Path $vhdSum) -and -not ((Get-Item $vhd -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        if ((Get-FileHash $vhd -Algorithm SHA256).Hash -ne (Get-Content $vhdSum).Trim()) { throw "box disk changed" }
        Copy-Item -LiteralPath $vhd -Destination "$Dir\ext4.vhdx" -Force
        Wsl-Quiet @("--import-in-place", $Box, "$Dir\ext4.vhdx") 900 | Out-Null
        $fast = -not $LASTEXITCODE
        if (-not $fast) { Wsl-Quiet @("--unregister", $Box) | Out-Null; Remove-Item -LiteralPath "$Dir\ext4.vhdx" -Force -ErrorAction SilentlyContinue }
    }
    if (-not $fast) {
        Wsl-Quiet @("--import", $Box, $Dir, "$Install\lr-rootfs.tar.gz", "--version", "2") 1800 | Out-Null
        if ($LASTEXITCODE) { throw "wsl --import failed" }
    }
    # Root closes what WSL leaves open to the outer layer (interop handler, /run/WSL) before any
    # builder process starts (DESIGN.md v10); every builder process then runs under novsock.
    $h = (Text (Run-Wsl @("-d", $Box, "-u", "root", "--cd", "/", "--exec", "/opt/lr/harden.sh") -timeoutSec 120)).Trim()
    if ($h -ne "HARDENED") { throw "box hardening failed" }
    # Full scan (setuid files) without a job (install verification); per job the image hash covers it.
    $sealArgs = @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/seal-test.sh") + @(if (-not $c) { "full" })
    $seal = (Text (Run-Wsl $sealArgs -timeoutSec 600)).Trim()
    $seal | Set-Content $SelfTestOut -Encoding ASCII
    if ($noPipe) { $noPipe | Add-Content $SelfTestOut -Encoding ASCII }
    if ($seal -ne "SEAL OK") { throw "seal self-test failed" }

    if ($c) {
        if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
        # One or more jobs of the same code version in this box (DESIGN.md v10, owner Dec 6: like the
        # steps of one GitHub job). Each job: hours, bundle, results; hours = 0 ends. receive.sh wipes
        # the job folder and the in-memory folders before each job; the sandbox's processes end with it.
        $first = $true; $first2 = $true
        while ($true) {
            if (-not $first) { $hrs = $br.ReadInt32(); if ($hrs -eq 0) { break }; $hours = [Math]::Max(1, [Math]::Min(12, $hrs)) }
            $first = $false
            $len = $br.ReadInt64()
            if ($len -le 0 -or $len -gt 1500MB) { throw "bad bundle length" }
            Clear-Live
            # The distro may have restarted since the last check (idle stop between jobs): WSL then
            # re-opens what harden.sh closed. Harden and seal-check again before every job (review Dec 6).
            if (-not $first2) {
                if ((Text (Run-Wsl @("-d", $Box, "-u", "root", "--cd", "/", "--exec", "/opt/lr/harden.sh") -timeoutSec 120)).Trim() -ne "HARDENED") { throw "box hardening failed" }
                $seal = (Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/seal-test.sh") -timeoutSec 600)).Trim()
                if ($seal -ne "SEAL OK") { $seal | Set-Content $SelfTestOut -Encoding ASCII; throw "seal self-test failed" }
            }
            $first2 = $false
            $r = Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/receive.sh") -timeoutSec 1200 -inStream $c -inLen $len)
            if ($r -notmatch "^RECEIVED") { throw "receive failed" }
            $script:stopSent = $false; $script:stopTries = 0; $script:liveOff = $false; $script:livePolls = 0; $script:liveFails = 0; $script:liveOk = 0; $script:liveTotal = 0; $script:liveSkips = 0; $script:liveWhy = ""
            $script:liveNext = [DateTime]::Now; $script:liveStart = [DateTime]::Now
            $script:liveStatus = ""; $script:statusSent = ""; $script:statusNext = [DateTime]::Now; $script:statusOff = $false; $script:beatNext = [DateTime]::Now
            [void](Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/sandbox.sh", "/opt/lr/run-job.sh") -timeoutSec ($hours * 3600 + 600) -whileRunning {
                # Stop asked by Claude (the Helper writes "stop" into this file, install grants LRBox read).
                # Its own try (Dec 15): a slow or failed stop.sh (busy box) used to end all polling, the stop with it.
                # Retried on the next polls, at most 10 tries.
                if (-not $script:stopSent -and $script:stopTries -lt 10 -and (Get-Content $StopIn -ErrorAction SilentlyContinue | Select-Object -First 1) -eq "stop") {
                    $script:stopTries++
                    try {
                        $sr = Text (Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/stop.sh") -timeoutSec 60 -noShutdown)
                        if ($sr -match "STOPPING|NO JOB") { $script:stopSent = $true }
                    } catch { "STOP TRY $($script:stopTries) FAILED: $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII }
                }
                # Each live poll starts a new wsl.exe: every 10 s (30 s after the first half hour, 60 s after 2 h or a
                # failed poll), at most 1,000 per job (about 12 h). Dec 14: polling every 2 s for an hour (1,596 wsl.exe starts) ran
                # Windows out of socket buffers (WSAENOBUFS) and broke WSL until a restart.
                if (-not $script:liveOff -and $script:liveTotal -ge 1000) {
                    $script:liveOff = $true
                    "LIVE OFF after $($script:livePolls) polls: poll limit" | Add-Content $SelfTestOut -Encoding ASCII
                }
                if (-not $script:liveOff -and [DateTime]::Now -ge $script:liveNext) {
                    $age = ([DateTime]::Now - $script:liveStart).TotalMinutes
                    $script:liveNext = [DateTime]::Now.AddSeconds($(if ($age -lt 30) { 10 } elseif ($age -lt 120) { 30 } else { 60 }))
                    $script:liveTotal++
                    try {
                        $lb = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/live.sh") -timeoutSec 30 -maxOut 4300000 -noShutdown
                        $why = Write-Live $lb
                        $script:livePolls++
                        $script:liveFails = 0
                        if ($why) { $script:liveSkips++; $script:liveWhy = $why }
                        else { $script:liveOk++ }
                        # Status frame to the Helper (negative length = status, not the result): at most one a minute,
                        # when it changed, and as a heartbeat every 2 min when it did not (Dec 18: the box answered this
                        # poll, so it is alive; silence at the Helper then means the box stopped answering, not "no news").
                        # Its own try: a failure here must not stop the polls (and the stop check).
                        if (-not $script:statusOff -and $script:liveStatus -and ($script:liveStatus -cne $script:statusSent -or [DateTime]::Now -ge $script:beatNext) -and [DateTime]::Now -ge $script:statusNext) {
                            try {
                                $t = $script:liveStatus; if ($t.Length -gt 4096) { $t = $t.Substring(0, 4096) }
                                $sb = [Text.Encoding]::ASCII.GetBytes($t)
                                $bw.Write([int64](-(1 + $sb.Length))); $bw.Write($sb); $bw.Flush()
                                $script:statusSent = $script:liveStatus; $script:statusNext = [DateTime]::Now.AddSeconds(55); $script:beatNext = [DateTime]::Now.AddSeconds(120)
                            } catch { $script:statusOff = $true; "STATUS OFF: $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII }
                        }
                    } catch {
                        # Failed or slow live polls (10 in a row) stop the live view, nothing else; the reason goes
                        # into the job's result (owner, Dec 6: the live view showed nothing and nothing said why).
                        $script:liveFails++
                        $script:liveNext = [DateTime]::Now.AddSeconds(60)
                        if ($script:liveFails -lt 10) { return }
                        $script:liveOff = $true
                        "LIVE OFF after $($script:livePolls) polls: $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII
                    }
                }
            })   # run-job.sh stops itself at the limit; this is a backstop
            "LIVE polls $($script:livePolls), shown $($script:liveOk), dropped $($script:liveSkips)$(if ($script:liveWhy) { " (last: $($script:liveWhy))" })" | Add-Content $SelfTestOut -Encoding ASCII
            $text = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/result.sh") -timeoutSec 120
            $files = Run-Wsl @("-d", $Box, "-u", "builder", "--cd", "/", "--exec", "/opt/lr/novsock", "/opt/lr/files.sh") -timeoutSec 600 -maxOut 268436480
            $bw.Write([int64]$text.Length); $bw.Write($text)
            $bw.Write([int64]$files.Length); $bw.Write($files); $bw.Flush()
            Clear-Live   # owner, Dec 20: the next job's window showed this job's tiles until its bundle arrived
        }
    }
} catch {
    # Added after any "SEAL FAIL <check>" lines, so the reason stays visible.
    "UNSAFE $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" | Add-Content $SelfTestOut -Encoding ASCII
} finally {
    if ($c) { try { $c.Dispose() } catch { } }
    Clear-Live   # photos shown live never stay on the PC after the job
    Wsl-Bounded @("--unregister", $Box) 300
    Wsl-Bounded @("--shutdown") 120
    if (Test-Path $Dir) { Get-ChildItem $Dir -Force | Where-Object { -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) } | Remove-Item -Force -Recurse:$false -ErrorAction SilentlyContinue }
}
