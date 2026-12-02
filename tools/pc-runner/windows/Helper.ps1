# DRAFT (not reviewed). Runs as LRHelper (S4U task "LabelRescue\Helper", at startup). Holds the
# GitHub token and the results signing key; never runs repo code and never runs WSL. Every 30 s:
# fetch jobs; for a new, valid job: export the named commit of the public branch, build the job
# bundle (job.env + src.tar + photos), check the audit, hand the bundle to LRBox over a locked
# pipe, validate the result text, and push it signed to the results repo.
$ErrorActionPreference = "Stop"
Set-StrictMode -Version 3
$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Git     = "C:\Program Files\Git\cmd\git.exe"
$Branch  = "claude/label-rescue-app"
$Pipe    = "LabelRescueRunnerJob"
$Log     = "$State\runner.log"
$env:GIT_ASKPASS = "$Install\askpass.cmd"; $env:GIT_TERMINAL_PROMPT = "0"
$GitSafe = @("-c", "core.hooksPath=NUL", "-c", "core.fsmonitor=false", "-c", "protocol.file.allow=never",
             "-c", "fetch.fsckObjects=true", "-c", "transfer.fsckObjects=true", "-c", "core.protectNTFS=true",
             "-c", "core.symlinks=false", "-c", "credential.helper=")

function Log($m) { "$([DateTime]::Now.ToString('s')) $($m -replace '[^\x20-\x7E]', '?')" | Add-Content $Log }
function G { param([string[]]$a) & $Git @GitSafe @a; if ($LASTEXITCODE) { throw "git failed: $($a[0..2] -join ' ')" } }

function Read-GitBlob($repo, $spec) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo $Git
    $psi.Arguments = (@($GitSafe) + @("-C", "`"$repo`"", "cat-file", "blob", $spec)) -join ' '
    $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $ms = New-Object IO.MemoryStream
    $p.StandardOutput.BaseStream.CopyTo($ms)
    if (-not $p.WaitForExit(60000) -or $p.ExitCode) { throw "git cat-file failed" }
    ,$ms.ToArray()
}

function Sync($name, $url) {
    $d = "$State\$name"
    if (-not (Test-Path "$d\HEAD")) { G @("clone", "--bare", "--single-branch", $url, $d) }
    else { G @("-C", $d, "fetch", "--prune", "origin", "+refs/heads/*:refs/heads/*") }
    $d
}

# --- Job validation (exact keys, lookup tables, ranges) ---
$Kinds = @{
    "bench"     = @{ task = ":mltools:test"; args = "--rerun --tests *ToolBenchTest*" }
    "core-test" = @{ task = ":core:test";    args = "--rerun" }
}
$Tests = @("digits", "crops", "words", "datamatrix", "barcode", "modes")
function Read-Job($bytes) {
    if ($bytes.Length -gt 4096) { throw "job too big" }
    $text = [Text.Encoding]::ASCII.GetString($bytes)
    $keys = [regex]::Matches($text, '"([^"]*)"\s*:') | ForEach-Object { $_.Groups[1].Value }
    $allowed = "id", "kind", "tests", "commit", "n", "real_every"
    if (($keys | Group-Object | Where-Object Count -gt 1) -or ($keys | Where-Object { $_ -cnotin $allowed })) { throw "bad keys" }
    $j = $text | ConvertFrom-Json
    if ($j.id -cnotmatch '^[a-z0-9-]{1,40}\z') { throw "bad id" }
    if (-not $Kinds.ContainsKey([string]$j.kind)) { throw "bad kind" }
    if ($j.commit -cnotmatch '^[0-9a-f]{40}\z') { throw "bad commit" }
    $t = @($j.tests | ForEach-Object { [string]$_ }); if ($t | Where-Object { $_ -cnotin $Tests }) { throw "bad tests" }
    $n = [double]$j.n; if ($n -lt 0.05 -or $n -gt 2 -or [double]::IsNaN($n)) { throw "bad n" }
    $re = [int]$j.real_every; if ($re -lt 1 -or $re -gt 50) { throw "bad real_every" }
    [pscustomobject]@{ id = $j.id; kind = [string]$j.kind; tests = $t; commit = $j.commit; n = $n; re = $re }
}

# --- Tar writer (ustar; names are ours) ---
function Add-TarEntry([IO.Stream]$s, [string]$name, [byte[]]$data) {
    $h = New-Object byte[] 512
    [Text.Encoding]::ASCII.GetBytes($name).CopyTo($h, 0)
    [Text.Encoding]::ASCII.GetBytes("0000644`0").CopyTo($h, 100)
    [Text.Encoding]::ASCII.GetBytes("0001750`0").CopyTo($h, 108); [Text.Encoding]::ASCII.GetBytes("0001750`0").CopyTo($h, 116)
    [Text.Encoding]::ASCII.GetBytes(([Convert]::ToString($data.Length, 8).PadLeft(11, '0') + "`0")).CopyTo($h, 124)
    [Text.Encoding]::ASCII.GetBytes("00000000000`0").CopyTo($h, 136)
    for ($i = 148; $i -lt 156; $i++) { $h[$i] = 32 }
    $h[156] = 48; [Text.Encoding]::ASCII.GetBytes("ustar`0" + "00").CopyTo($h, 257)
    $sum = 0; foreach ($b in $h) { $sum += $b }
    [Text.Encoding]::ASCII.GetBytes(([Convert]::ToString($sum, 8).PadLeft(6, '0') + "`0 ")).CopyTo($h, 148)
    $s.Write($h, 0, 512); $s.Write($data, 0, $data.Length)
    $pad = (512 - ($data.Length % 512)) % 512; if ($pad) { $s.Write((New-Object byte[] $pad), 0, $pad) }
}

function Run-Job($job) {
    if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
    # Code: only the public branch, the commit must be on it.
    $pub = Sync "mirror" "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps.git"
    & $Git @GitSafe -C $pub merge-base --is-ancestor -- $job.commit "refs/heads/$Branch"; if ($LASTEXITCODE) { throw "commit not on the branch" }
    $tree = & $Git @GitSafe -C $pub ls-tree -r -z -l $job.commit
    $entries = ($tree -join "") -split "`0" | Where-Object { $_ }
    if ($entries.Count -gt 20000) { throw "too many files" }
    foreach ($e in $entries) {
        $meta, $path = $e -split "`t", 2
        $mode = ($meta -split ' ')[0]
        if ($mode -in "120000", "160000") { throw "link or submodule in tree" }
        if ($path -cnotmatch '^[A-Za-z0-9_.@+-]+(/[A-Za-z0-9_.@+-]+)*\z' -or $path.Length -gt 200) { throw "bad path in tree" }
    }
    $srcTar = "$State\jobs\src.tar"
    G @("-C", $pub, "archive", "--format=tar", "-o", $srcTar, $job.commit)
    # Photos (bench only).
    $ms = New-Object IO.MemoryStream
    $env1 = "LR_GRADLE_TASK=$($Kinds[$job.kind].task)`nLR_GRADLE_ARGS=`"$($Kinds[$job.kind].args)`"`nBENCH=$($job.tests -join ',')`nBENCH_N=$($job.n)`nBENCH_REAL_EVERY=$($job.re)`n"
    Add-TarEntry $ms "job.env" ([Text.Encoding]::ASCII.GetBytes($env1))
    Add-TarEntry $ms "src.tar" ([IO.File]::ReadAllBytes($srcTar))
    $list = New-Object Text.StringBuilder
    if ($job.kind -eq "bench") {
        $ph = Sync "photos" "https://github.com/ExTr3Me-Cobra/labelrescue-photos.git"
        $lines = (& $Git @GitSafe -C $ph show "HEAD:photos.list") -split "`n"
        $k = 0
        foreach ($l in $lines) {
            $p, $t = $l.Trim() -split '\|', 2
            if (-not $t -or $t -cnotmatch '^\d{20,34}\z' -or $p -cnotmatch '^photos/[A-Za-z0-9_./-]+\.(jpg|jpeg|png)\z') { continue }
            $bytes = Read-GitBlob $ph "HEAD:$p"     # straight into memory: no plaintext photo on disk
            if ($bytes.Length -gt 15MB -or $bytes.Length -lt 4) { continue }
            $isJpg = $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xD8; $isPng = $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50
            if (-not ($isJpg -or $isPng)) { continue }
            $k++; $nm = "{0:D4}" -f $k
            Add-TarEntry $ms "photos/$nm.jpg" $bytes
            [void]$list.Append("$nm|$t`n")
        }
    }
    Add-TarEntry $ms "photos.list" ([Text.Encoding]::ASCII.GetBytes($list.ToString()))
    $ms.Write((New-Object byte[] 1024), 0, 1024)
    $bundle = $ms.ToArray(); $ms.Dispose()

    # Audit must pass for this job (nonce + fresh time).
    $nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
    $nonce | Set-Content "$State\jobs\nonce.txt"; "job" | Set-Content "$State\jobs\audit_mode.txt"
    Start-ScheduledTask -TaskName "LabelRescue\Audit"; Start-Sleep 25
    $a = Get-Content "$Flags\audit.txt"
    if ($a[0] -ne "PASS" -or $a[1] -ne "NONCE $nonce" -or ([DateTime]::UtcNow - [DateTime]::Parse(($a[2] -replace '^TIME ', ''))).TotalMinutes -gt 5) { throw "audit: $($a[0])" }

    # Pipe: create first (single instance), then start LRBox's task, check the client is LRBox.
    $boxSid = (Get-LocalUser LRBox).SID
    $sec = New-Object System.IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule($boxSid, "ReadWrite", "Allow")))
    $srv = New-Object System.IO.Pipes.NamedPipeServerStream($Pipe, [System.IO.Pipes.PipeDirection]::InOut, 1,
        [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::Asynchronous, 65536, 65536, $sec)
    try {
        Start-ScheduledTask -TaskName "LabelRescue\BoxRun"
        $w = $srv.WaitForConnectionAsync(); if (-not $w.Wait(600000)) { throw "box didn't connect" }
        if ([PipePeer]::ClientSid($srv.SafePipeHandle) -ne $boxSid.Value) { throw "pipe client isn't LRBox" }
        $bw = New-Object IO.BinaryWriter($srv); $br = New-Object IO.BinaryReader($srv)
        $bw.Write([int64]$bundle.Length); $bw.Write($bundle); $bw.Flush(); $bundle = $null
        $len = $br.ReadInt64(); if ($len -lt 0 -or $len -gt 204800) { throw "bad result length" }
        $text = [Text.Encoding]::ASCII.GetString($br.ReadBytes([int]$len))
    } finally { $srv.Dispose() }

    # Only plain printable result lines, capped.
    $out = ($text -split "`n" | Select-Object -First 400 | ForEach-Object { ($_ -replace '[^\x20-\x7E]', '').Substring(0, [Math]::Min(200, ($_ -replace '[^\x20-\x7E]', '').Length)) }) -join "`n"
    $res = Sync "results" "https://github.com/ExTr3Me-Cobra/labelrescue-results.git"
    $wt = "$State\results-wt"; if (-not (Test-Path $wt)) { G @("clone", $res, $wt) } else { G @("-C", $wt, "pull", "--ff-only") }
    New-Item -ItemType Directory -Force "$wt\results" | Out-Null
    "JOB $($job.id)`nCOMMIT $($job.commit)`n$out" | Set-Content "$wt\results\$($job.id).txt" -Encoding ASCII
    G @("-C", $wt, "-c", "gpg.format=ssh", "-c", "user.signingkey=$State\secrets\results_ed25519", "-c", "user.name=LabelRescue runner",
        "-c", "user.email=runner@localhost", "add", "results/$($job.id).txt")
    G @("-C", $wt, "-c", "gpg.format=ssh", "-c", "user.signingkey=$State\secrets\results_ed25519", "-c", "user.name=LabelRescue runner",
        "-c", "user.email=runner@localhost", "commit", "-S", "-m", "result $($job.id)")
    G @("-C", $wt, "push", "origin", "HEAD")
}

Add-Type @"
using System; using System.Runtime.InteropServices; using System.Security.Principal; using Microsoft.Win32.SafeHandles;
public static class PipePeer {
  [DllImport("kernel32.dll", SetLastError=true)] static extern bool GetNamedPipeClientProcessId(SafePipeHandle p, out uint id);
  [DllImport("kernel32.dll", SetLastError=true)] static extern IntPtr OpenProcess(uint a, bool i, uint id);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenProcessToken(IntPtr p, uint a, out IntPtr t);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  public static string ClientSid(SafePipeHandle p) {
    uint pid; if (!GetNamedPipeClientProcessId(p, out pid)) return "";
    IntPtr ph = OpenProcess(0x1000, false, pid); if (ph == IntPtr.Zero) return "";
    IntPtr th; if (!OpenProcessToken(ph, 0x0008, out th)) { CloseHandle(ph); return ""; }
    try { using (var wi = new WindowsIdentity(th)) return wi.User.Value; } finally { CloseHandle(th); CloseHandle(ph); }
  }
}
"@

# --- Main loop: one job at a time, max 6 a day, each id once ---
$done = "$State\jobs\done.txt"; if (-not (Test-Path $done)) { New-Item $done | Out-Null }
while ($true) {
    try {
        $jr = Sync "jobs" "https://github.com/ExTr3Me-Cobra/labelrescue-jobs.git"
        $today = (Get-Content $done | Where-Object { $_ -like "$((Get-Date).ToString('yyyy-MM-dd'))*" }).Count
        $names = & $Git @GitSafe -C $jr ls-tree --name-only HEAD jobs/ 2>$null
        foreach ($f in $names) {
            if ($f -cnotmatch '^jobs/[a-z0-9-]{1,40}\.json\z') { continue }
            $id = [IO.Path]::GetFileNameWithoutExtension($f)
            if (Select-String -Path $done -Pattern " $id`$" -Quiet) { continue }
            if ($today -ge 6) { break }
            "$((Get-Date).ToString('yyyy-MM-dd')) $id" | Add-Content $done; $today++
            try {
                $bytes = [Text.Encoding]::ASCII.GetBytes(((& $Git @GitSafe -C $jr show "HEAD:$f") -join "`n"))
                $job = Read-Job $bytes
                if ($job.id -cne $id) { throw "id doesn't match file name" }
                Log "job $id start"; Run-Job $job; Log "job $id done"
            } catch { Log "job $id refused: $($_.Exception.Message)" }
            finally {
                Start-ScheduledTask -TaskName "LabelRescue\BoxReset"
                "between" | Set-Content "$State\jobs\audit_mode.txt"; Start-ScheduledTask -TaskName "LabelRescue\Audit"
            }
        }
    } catch { Log "loop: $($_.Exception.Message)" }
    Start-Sleep 30
}
