# Runs as LRHelper (S4U task "LabelRescue\Helper", at startup, no time limit). Holds the GitHub
# token and the results signing key; never runs repo code and never runs WSL. Every 30 s: fetch
# jobs; for a new, valid job: export the named commit of the public branch, build the job bundle
# (job.env + src.tar + private data for the kinds that need it), check the audit, hand the bundle to
# LRBox over a locked pipe, validate the returned text and files, and push them signed to the
# results repo.
$ErrorActionPreference = "Stop"
Set-StrictMode -Version 3
$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Git     = "C:\Program Files\Git\cmd\git.exe"
$Branch  = "claude/label-rescue-app"
$Owner   = "https://github.com/ExTr3Me-Cobra"
$Pipe    = "LabelRescueRunnerJob"
$Log     = "$State\runner.log"
$MaxBundle = 1500MB; $MaxFiles = 256MB; $MaxFile = 64MB
$env:GIT_ASKPASS = "$Install\askpass.cmd"; $env:GIT_TERMINAL_PROMPT = "0"
$GitSafe = @("-c", "core.hooksPath=NUL", "-c", "core.fsmonitor=false", "-c", "protocol.file.allow=never",
             "-c", "fetch.fsckObjects=true", "-c", "transfer.fsckObjects=true", "-c", "core.protectNTFS=true",
             "-c", "core.symlinks=false", "-c", "credential.helper=", "-c", "core.autocrlf=false")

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
    if (-not (Test-Path "$d\HEAD")) { G @("clone", "--bare", $url, $d) }
    # Always fetch every branch (a fresh clone too: the runner's branch isn't the default one).
    G @("-C", $d, "fetch", "--prune", "origin", "+refs/heads/*:refs/heads/*")
    $d
}

# --- Job kinds: what is sent, which returned files are kept, time limit ---
# private: none | photos (the photos repo's photos.list) | regions (its regions_real.lrd)
$ModelFiles = '^[a-z0-9_]{1,40}\.(tflite|lrw|testvec\.json)\z|^(manifest\.json|BENCHMARK\.md|TRAINING\.json)\z'
$Kinds = @{
    "core-test"          = @{ private = "none";    files = '^\z';                                        hours = 1 }
    "phone-like"         = @{ private = "none";    files = '^\z';                                        hours = 3 }
    "bench"              = @{ private = "photos";  files = '^\z';                                        hours = 10 }
    "real-regions"       = @{ private = "photos";  files = '^regions_real\.(lrd|files\.txt)\z';          hours = 3 }
    "photo-test"         = @{ private = "photos";  files = '^[A-Za-z0-9_-]{1,40}\.(txt|csv|json)\z';     hours = 8 }
    "digits-cv"          = @{ private = "none";    files = '^(REPORT\.md|decision\.json)\z';             hours = 12 }
    "train"              = @{ private = "none";    files = $ModelFiles;                                  hours = 12 }
    "train-regions-real" = @{ private = "regions"; files = $ModelFiles;                                  hours = 8 }
}
$Tests = @("digits", "crops", "words", "datamatrix", "barcode", "modes")
$PhotoTests = @("StageTimingTest", "FrameValueTest", "RealCropsTest")   # photo-test: only these classes

function Read-Job($bytes) {
    if ($bytes.Length -gt 4096) { throw "job too big" }
    $text = [Text.Encoding]::ASCII.GetString($bytes)
    $keys = [regex]::Matches($text, '"([^"]*)"\s*:') | ForEach-Object { $_.Groups[1].Value }
    $allowed = "id", "kind", "commit", "tests", "n", "real_every", "recipe", "epochs", "runs", "challenger", "scale", "test"
    if (($keys | Group-Object | Where-Object Count -gt 1) -or ($keys | Where-Object { $_ -cnotin $allowed })) { throw "bad keys" }
    $j = $text | ConvertFrom-Json
    function V($k, $default) { if ($j.PSObject.Properties.Name -contains $k) { $j.$k } else { $default } }
    $id = [string](V "id" ""); if ($id -cnotmatch '^[a-z0-9-]{1,40}\z') { throw "bad id" }
    $kind = [string](V "kind" ""); if (-not $Kinds.ContainsKey($kind)) { throw "bad kind" }
    $commit = [string](V "commit" ""); if ($commit -cnotmatch '^[0-9a-f]{40}\z') { throw "bad commit" }
    $t = @(V "tests" @() | ForEach-Object { [string]$_ }); if ($t | Where-Object { $_ -cnotin $Tests }) { throw "bad tests" }
    $n = [double](V "n" 1.0); if ([double]::IsNaN($n) -or $n -lt 0.05 -or $n -gt 2) { throw "bad n" }
    $re = [int](V "real_every" 3); if ($re -lt 1 -or $re -gt 50) { throw "bad real_every" }
    $recipe = [string](V "recipe" "none"); if ($recipe -cnotin "none", "old", "new", "scan") { throw "bad recipe" }
    $ep = [int](V "epochs" 12); if ($ep -lt 1 -or $ep -gt 60) { throw "bad epochs" }
    $runs = [string](V "runs" "old1,old2,new1"); if ($runs -cnotmatch '^(old|new|scan)[1-9](,(old|new|scan)[1-9]){0,5}\z') { throw "bad runs" }
    $ch = [string](V "challenger" "new1"); if ($ch -cnotmatch '^(old|new|scan)[1-9]\z' -or ($runs -split ',') -cnotcontains $ch) { throw "bad challenger" }
    $sc = [double](V "scale" 1.0); if ([double]::IsNaN($sc) -or $sc -lt 0.05 -or $sc -gt 2) { throw "bad scale" }
    $test = [string](V "test" ""); if ($kind -eq "photo-test" -and $test -cnotin $PhotoTests) { throw "bad test" }
    if ($kind -ne "photo-test") { $test = "" }
    [pscustomobject]@{ id = $id; kind = $kind; commit = $commit; tests = $t; n = $n; re = $re; recipe = $recipe
                       epochs = $ep; runs = $runs; challenger = $ch; scale = $sc; test = $test }
}

# --- Tar writer (ustar; names are ours) and reader (returned files) ---
function Add-TarEntry([IO.Stream]$s, [string]$name, [byte[]]$data) {
    if ($name.Length -gt 99) { throw "tar name too long" }
    $h = New-Object byte[] 512
    [Text.Encoding]::ASCII.GetBytes($name).CopyTo($h, 0)
    [Text.Encoding]::ASCII.GetBytes("0000644`0").CopyTo($h, 100)
    [Text.Encoding]::ASCII.GetBytes("0001750`0").CopyTo($h, 108); [Text.Encoding]::ASCII.GetBytes("0001750`0").CopyTo($h, 116)
    [Text.Encoding]::ASCII.GetBytes(([Convert]::ToString([int64]$data.Length, 8).PadLeft(11, '0') + "`0")).CopyTo($h, 124)
    [Text.Encoding]::ASCII.GetBytes("00000000000`0").CopyTo($h, 136)
    for ($i = 148; $i -lt 156; $i++) { $h[$i] = 32 }
    $h[156] = 48; [Text.Encoding]::ASCII.GetBytes("ustar`0" + "00").CopyTo($h, 257)
    $sum = 0; foreach ($b in $h) { $sum += $b }
    [Text.Encoding]::ASCII.GetBytes(([Convert]::ToString($sum, 8).PadLeft(6, '0') + "`0 ")).CopyTo($h, 148)
    $s.Write($h, 0, 512); $s.Write($data, 0, $data.Length)
    $pad = (512 - ($data.Length % 512)) % 512; if ($pad) { $s.Write((New-Object byte[] $pad), 0, $pad) }
}

# Only flat regular files whose names match the kind's list; anything else ends the reading.
function Read-ReturnedFiles([byte[]]$tar, [string]$allow) {
    $out = [ordered]@{}; $pos = 0; $total = 0
    while ($pos + 512 -le $tar.Length -and $out.Count -lt 64) {
        $name = ([Text.Encoding]::ASCII.GetString($tar, $pos, 100) -split "`0")[0]
        if (-not $name) { break }
        $type = $tar[$pos + 156]
        $sizeText = ([Text.Encoding]::ASCII.GetString($tar, $pos + 124, 12) -replace "[`0 ]", "")
        if ($sizeText -cnotmatch '^[0-7]{1,11}\z') { throw "returned files: bad size field" }
        $size = [Convert]::ToInt64($sizeText, 8)
        $name = $name -replace '^\./', ''
        if (($type -ne 48 -and $type -ne 0) -or $name -cnotmatch $allow -or $size -gt $MaxFile -or $pos + 512 + $size -gt $tar.Length) {
            throw "returned files: '$($name -replace '[^\x20-\x7E]', '?')' not allowed"
        }
        $total += $size; if ($total -gt $MaxFiles) { throw "returned files too big" }
        $data = New-Object byte[] $size; [Array]::Copy($tar, $pos + 512, $data, 0, $size)
        $out[$name] = $data
        $pos += 512 + [int64]([Math]::Ceiling($size / 512.0) * 512)
    }
    $out
}

function Wait-Audit {
    $nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
    $nonce | Set-Content "$State\jobs\nonce.txt"; "job" | Set-Content "$State\jobs\audit_mode.txt"
    Start-ScheduledTask -TaskName "LabelRescue\Audit"
    $deadline = (Get-Date).AddMinutes(5)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep 5
        $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
        if ($a.Count -ge 3 -and $a[1] -eq "NONCE $nonce") {
            $t = [DateTime]::ParseExact(($a[2] -replace '^TIME ', ''), 'o', [Globalization.CultureInfo]::InvariantCulture,
                                        [Globalization.DateTimeStyles]::RoundtripKind).ToUniversalTime()
            if ([Math]::Abs(([DateTime]::UtcNow - $t).TotalMinutes) -gt 5) { throw "audit: stale" }
            if ($a[0] -ne "PASS") { throw "audit: $($a[0])" }
            return
        }
    }
    throw "audit: no answer"
}

function Run-Job($job) {
    if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
    $kind = $Kinds[$job.kind]
    # Code: only the public branch, the commit must be on it.
    $pub = Sync "mirror" "$Owner/Custom-Phone-Apps.git"
    & $Git @GitSafe -C $pub merge-base --is-ancestor $job.commit "refs/heads/$Branch"; if ($LASTEXITCODE) { throw "commit not on the branch" }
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

    $ms = New-Object IO.MemoryStream
    $envText = "LR_KIND=$($job.kind)`nBENCH=$($job.tests -join ',')`nBENCH_N=$($job.n)`nBENCH_REAL_EVERY=$($job.re)`n" +
               "LR_RECIPE=$($job.recipe)`nLR_EPOCHS=$($job.epochs)`nLR_RUNS=$($job.runs)`nLR_CHALLENGER=$($job.challenger)`n" +
               "LR_SCALE=$($job.scale)`nLR_TEST=$($job.test)`n"
    if ($envText -cnotmatch '^([A-Z_]+=[A-Za-z0-9_.,-]*\n)+\z') { throw "job.env check" }
    Add-TarEntry $ms "job.env" ([Text.Encoding]::ASCII.GetBytes($envText))
    Add-TarEntry $ms "src.tar" ([IO.File]::ReadAllBytes($srcTar))
    Remove-Item $srcTar -Force
    if ($kind.private -ne "none") {
        $ph = Sync "photos" "$Owner/labelrescue-photos.git"
        if ($kind.private -eq "regions") {
            $lrd = Read-GitBlob $ph "HEAD:regions/regions_real.lrd"
            Add-TarEntry $ms "private/regions/regions_real.lrd" $lrd
        } else {
            $list = New-Object Text.StringBuilder; $k = 0
            foreach ($l in ((& $Git @GitSafe -C $ph show "HEAD:photos.list") -split "`n")) {
                $p, $t = $l.Trim() -split '\|', 2
                if (-not $t -or $t -cnotmatch '^([0-9]{20,34}|[A-Z]{2}[0-9]{9}[A-Z]{2})\z' -or $p -cnotmatch '^photos/[A-Za-z0-9_./-]+\.(jpg|jpeg|png)\z' -or $p -like "*..*") { continue }
                $bytes = Read-GitBlob $ph "HEAD:$p"     # straight into memory: no plaintext photo on this disk
                if ($bytes.Length -gt 15MB -or $bytes.Length -lt 4) { continue }
                $isJpg = $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xD8; $isPng = $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50
                if (-not ($isJpg -or $isPng)) { continue }
                if ($ms.Length + $bytes.Length -gt $MaxBundle - 1MB) { break }
                $k++; $nm = "{0:D4}" -f $k
                Add-TarEntry $ms "private/photos/$nm.jpg" $bytes
                [void]$list.Append("$nm|$t`n")
            }
            Add-TarEntry $ms "private/photos.list" ([Text.Encoding]::ASCII.GetBytes($list.ToString()))
        }
    }
    $ms.Write((New-Object byte[] 1024), 0, 1024)
    if ($ms.Length -gt $MaxBundle) { throw "bundle too big" }
    $bundle = $ms.ToArray(); $ms.Dispose()

    Wait-Audit

    # Pipe: create first (single instance), then start LRBox's task, check the client is LRBox.
    $boxSid = (Get-LocalUser LRBox).SID
    $sec = New-Object System.IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule($boxSid, "ReadWrite", "Allow")))
    $srv = New-Object System.IO.Pipes.NamedPipeServerStream($Pipe, [System.IO.Pipes.PipeDirection]::InOut, 1,
        [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::Asynchronous, 65536, 65536, $sec)
    try {
        Start-ScheduledTask -TaskName "LabelRescue\BoxRun"
        $w = $srv.WaitForConnectionAsync(); if (-not $w.Wait(900000)) { throw "box didn't connect" }
        $br = New-Object IO.BinaryReader($srv); $bw = New-Object IO.BinaryWriter($srv)
        # The client must send its hello before it can be identified (ImpersonateNamedPipeClient).
        if ($br.ReadInt32() -ne 0x5842524C) { throw "bad hello" }
        if ([PipePeer]::ClientSid($srv.SafePipeHandle.DangerousGetHandle()) -ne $boxSid.Value) { throw "pipe client isn't LRBox" }
        $bw.Write([int64]$bundle.Length); $bw.Write($bundle); $bw.Flush(); $bundle = $null; [GC]::Collect()
        $len = $br.ReadInt64(); if ($len -lt 0 -or $len -gt 204800) { throw "bad result length" }
        $text = [Text.Encoding]::ASCII.GetString($br.ReadBytes([int]$len))
        $flen = $br.ReadInt64(); if ($flen -lt 0 -or $flen -gt $MaxFiles + 1MB) { throw "bad files length" }
        $files = Read-ReturnedFiles ($br.ReadBytes([int]$flen)) $kind.files
    } finally { $srv.Dispose() }

    Publish $job.id "KIND $($job.kind)`nCOMMIT $($job.commit)`n$text" $files
}

# Writes results/<id>.txt (and results/<id>/<files>) to the results repo, signed, and pushes it.
function Publish([string]$id, [string]$text, $files) {
    # Only plain printable result lines, capped.
    $out = ($text -split "`n" | Select-Object -First 2000 | ForEach-Object { $c = $_ -replace '[^\x20-\x7E]', ''; $c.Substring(0, [Math]::Min(200, $c.Length)) }) -join "`n"
    $wt = "$State\results-wt"
    if (-not (Test-Path "$wt\.git")) { G @("clone", "$Owner/labelrescue-results.git", $wt) }
    G @("-C", $wt, "fetch", "origin"); G @("-C", $wt, "reset", "--hard", "origin/main")
    New-Item -ItemType Directory -Force "$wt\results" | Out-Null
    "JOB $id`n$out" | Set-Content "$wt\results\$id.txt" -Encoding ASCII
    $add = @("results/$id.txt")
    if ($files -and $files.Count) {
        New-Item -ItemType Directory -Force "$wt\results\$id" | Out-Null
        foreach ($nm in $files.Keys) { [IO.File]::WriteAllBytes("$wt\results\$id\$nm", $files[$nm]); $add += "results/$id/$nm" }
    }
    # Windows' own ssh-keygen signs (it accepts the key's Windows permissions); commit.gpgsign keeps
    # the signature when a retry rebases the commit.
    $sign = @("-c", "gpg.format=ssh", "-c", "gpg.ssh.program=C:/Windows/System32/OpenSSH/ssh-keygen.exe", "-c", "commit.gpgsign=true",
              "-c", "user.signingkey=$State\secrets\results_ed25519", "-c", "user.name=LabelRescue runner", "-c", "user.email=runner@localhost")
    G (@("-C", $wt) + $sign + @("add", "--") + $add)
    G (@("-C", $wt) + $sign + @("commit", "-S", "-m", "result $id"))
    for ($i = 1; $i -le 4; $i++) {
        & $Git @GitSafe -C $wt push origin HEAD:main; if (-not $LASTEXITCODE) { return }
        Start-Sleep (15 * $i); G (@("-C", $wt) + $sign + @("pull", "--rebase", "origin", "main"))
    }
    throw "results push failed"
}

Add-Type @"
using System; using System.Runtime.InteropServices;
public static class PipePeer {
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool ImpersonateNamedPipeClient(IntPtr h);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool RevertToSelf();
  [DllImport("kernel32.dll")] static extern IntPtr GetCurrentThread();
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool OpenThreadToken(IntPtr t, uint a, bool self, out IntPtr tok);
  [DllImport("advapi32.dll", SetLastError=true)] static extern bool GetTokenInformation(IntPtr t, int cls, IntPtr buf, int len, out int got);
  [DllImport("advapi32.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern bool ConvertSidToStringSid(IntPtr sid, out string s);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  // The client's user SID, read from its (identification-level) token; "" on any failure.
  public static string ClientSid(IntPtr p) {
    IntPtr tok = IntPtr.Zero;
    if (!ImpersonateNamedPipeClient(p)) return "";
    try { if (!OpenThreadToken(GetCurrentThread(), 0x0008, true, out tok)) return ""; }
    finally { RevertToSelf(); }
    IntPtr buf = Marshal.AllocHGlobal(256);
    try {
      int got; if (!GetTokenInformation(tok, 1, buf, 256, out got)) return "";
      string s; return ConvertSidToStringSid(Marshal.ReadIntPtr(buf), out s) ? s : "";
    } finally { Marshal.FreeHGlobal(buf); CloseHandle(tok); }
  }
}
"@

# --- Main loop: one job at a time, max 6 a day, each id once ---
$done = "$State\jobs\done.txt"; if (-not (Test-Path $done)) { New-Item $done | Out-Null }
Log "helper started"
while ($true) {
    try {
        $jr = Sync "jobs" "$Owner/labelrescue-jobs.git"
        $day = (Get-Date).ToString('yyyy-MM-dd')
        $today = @(Get-Content $done | Where-Object { $_ -like "$day *" }).Count
        $names = & $Git @GitSafe -C $jr ls-tree --name-only HEAD jobs/ 2>$null
        foreach ($f in $names) {
            if ($f -cnotmatch '^jobs/[a-z0-9-]{1,40}\.json\z') { continue }
            $id = [IO.Path]::GetFileNameWithoutExtension($f)
            if (@(Get-Content $done | Where-Object { ($_ -split ' ', 2)[1] -ceq $id }).Count) { continue }
            if ($today -ge 6) { break }
            "$day $id" | Add-Content $done; $today++
            try {
                $bytes = Read-GitBlob $jr "HEAD:$f"
                $job = Read-Job $bytes
                if ($job.id -cne $id) { throw "id doesn't match file name" }
                Log "job $id ($($job.kind)) start"; Run-Job $job; Log "job $id done"
            } catch {
                $why = $_.Exception.Message -replace '[^\x20-\x7E]', '?'
                Log "job $id refused or failed: $why"
                try { Publish $id "FAILED $why" $null } catch { Log "job ${id}: result not published: $($_.Exception.Message)" }
            }
            finally {
                Start-ScheduledTask -TaskName "LabelRescue\BoxReset"; Start-Sleep 60
                "between" | Set-Content "$State\jobs\audit_mode.txt"; Start-ScheduledTask -TaskName "LabelRescue\Audit"
            }
        }
    } catch { Log "loop: $($_.Exception.Message)" }
    Start-Sleep 30
}
