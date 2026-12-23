# Runs as LRHelper (S4U task \LabelRescue\Helper, at startup, no time limit). Holds the two GitHub
# tokens and the results signing key; never runs repo code and never runs WSL. Every 30 s: fetch
# jobs; for a new, valid job: export the named commit of the public branch, build the job bundle
# (job.env + src.tar + private data for the kinds that need it), check the audit, hand the bundle to
# LRBox over a locked pipe, validate the returned text and files, and push them signed to the
# results repo (built with git plumbing: nothing from a repo is ever checked out here).
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }   # module commands (tasks, firewall) ignore the line above
Set-StrictMode -Version 3
# Only Windows' own modules (LRBox can't write here, but keep the same rule everywhere).
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
$Install = "C:\Program Files\LabelRescueRunner"
$State   = "C:\LabelRescueRunner"
$Flags   = "C:\ProgramData\LabelRescueRunner"
$Git     = "C:\Program Files\Git\cmd\git.exe"
$Branch  = "claude/label-rescue-app"
$Owner   = "https://github.com/ExTr3Me-Cobra"
$Pipe    = "LabelRescueRunnerJob"
$Log     = "$State\runner.log"
$MaxBundle = 1500MB; $MaxFiles = 256MB; $MaxFile = 64MB
# askpass.sh answers only the exact prompts for our three repo URLs (credential.useHttpPath).
$env:GIT_ASKPASS = "C:/Program Files/LabelRescueRunner/askpass.sh"; $env:GIT_TERMINAL_PROMPT = "0"
$env:GIT_LFS_SKIP_SMUDGE = "1"
# No hooks, no filters (Git for Windows' system config turns Git LFS on: content could name an LFS
# server), https only, no symlinks, checked objects.
$GitSafe = @("-c", "core.hooksPath=NUL", "-c", "core.fsmonitor=false", "-c", "protocol.allow=never", "-c", "protocol.https.allow=always",
             "-c", "fetch.fsckObjects=true", "-c", "transfer.fsckObjects=true", "-c", "core.protectNTFS=true",
             "-c", "core.symlinks=false", "-c", "credential.helper=", "-c", "credential.useHttpPath=true", "-c", "core.autocrlf=false",
             "-c", "filter.lfs.required=false", "-c", "filter.lfs.process=", "-c", "filter.lfs.smudge=", "-c", "filter.lfs.clean=",
             "-c", "core.attributesFile=NUL", "-c", "safe.directory=*")

function Log($m) { "$([DateTime]::Now.ToString('s')) $($m -replace '[^\x20-\x7E]', '?')" | Add-Content $Log }

# Status for the owner's dashboard window ($State\status, readable by the owner, written only here).
# Plain "KEY value" lines; the dashboard only shows them. Never breaks the runner if it fails.
$StatusDir = "$State\status"
$LayoutRx = '^[a-z_]{1,30}\|(-?[a-z0-9_]{1,30}(:-?[0-9]{1,4},-?[0-9]{1,4},[0-9]{1,4},[0-9]{1,4}(,[0-9]{1,2})?)?;){0,80}\z'
$script:Job = $null; $script:JobStart = $null; $script:Stage = "Waiting for jobs"; $script:StageStart = [DateTime]::Now; $script:Today = 0; $script:Summary = ""
$script:BoxStatus = ""; $script:BoxStatusAt = $null   # read by every status publish (the first one runs before any job)
function Status([string]$stage) {
    try {
        if ($stage -and $stage -ne $script:Stage) { $script:Stage = $stage; $script:StageStart = [DateTime]::Now }
        [void][IO.Directory]::CreateDirectory($StatusDir)
        $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
        $on = (Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -eq "enabled"
        $t = @("STATE $(if ($script:Job) { 'job' } else { 'idle' })", "STAGE $script:Stage",
               "STAGESTART $($script:StageStart.ToString('o'))", "TODAY $script:Today", "LIMIT $DailyLimit",
               "ENABLED $(if ($on) { 'yes' } else { 'no' })", "AUDIT $(if ($a.Count) { $a[0] } else { 'none yet' })",
               "AUDITTIME $(if ($a.Count -ge 3) { $a[2] -replace '^TIME ', '' })", "UPDATED $([DateTime]::Now.ToString('o'))")
        if ($script:Job) { $t += @("JOB $($script:Job.id)", "KIND $($script:Job.kind)", "SIG $(Job-Sig $script:Job)", "JOBSTART $($script:JobStart.ToString('o'))") }
        $tmp = "$StatusDir\status.tmp"
        [IO.File]::WriteAllText($tmp, (($t | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "`r`n") + "`r`n", [Text.Encoding]::ASCII)
        Move-Item $tmp "$StatusDir\status.txt" -Force
        $tail = @(Get-Content $Log -Tail 80 -ErrorAction SilentlyContinue)
        [IO.File]::WriteAllLines("$StatusDir\log.tmp", [string[]]$tail, [Text.Encoding]::ASCII)
        Move-Item "$StatusDir\log.tmp" "$StatusDir\log.txt" -Force
    } catch { }
}
# What makes jobs of one kind comparable in time (the dashboard's estimate): its settings.
function Job-Sig($j) { ("{0};{1};{2};{3};{4};{5}" -f ($j.tests -join ','), $j.test, $j.scale, $j.n, $j.runs, $j.epochs) -replace '[^A-Za-z0-9_.,;-]', '' }
function Add-JobHistory([string]$outcome) {
    try {
        $end = [DateTime]::Now
        $line = "$($script:JobStart.ToString('o'))|$($end.ToString('o'))|$($script:Job.id)|$($script:Job.kind)|$(Job-Sig $script:Job)|$($outcome -replace '[^\x20-\x7E]', '?' -replace '\|', '/')"
        Add-Content "$StatusDir\history.txt" $line.Substring(0, [Math]::Min(300, $line.Length)) -Encoding ASCII
    } catch { }
}

# Runs git; returns stdout lines; stderr is kept apart (Windows PowerShell 5.1 turns redirected native
# stderr into errors that "Stop" would throw on): its last lines go in $script:GitErr for the log.
# $script:GitExit holds the exit code.
$script:GitErr = ""
$script:StatusFailJob = $null   # the job whose status push failure was logged (once per job)
function Git-Run([string[]]$a) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    $errs = New-Object Collections.Generic.List[string]
    try { $out = & $Git @GitSafe @a 2>&1 | Where-Object { if ($_ -is [Management.Automation.ErrorRecord]) { $errs.Add("$_"); $false } else { $true } } }
    finally { $ErrorActionPreference = $old }
    $script:GitErr = (@($errs | Where-Object { $_.Trim() } | Select-Object -Last 2) -join ' / ') -replace 'github_pat_\S+', '[key]' -replace '[^\x20-\x7E]', '?'
    if ($script:GitErr.Length -gt 300) { $script:GitErr = $script:GitErr.Substring(0, 300) }
    $script:GitExit = $LASTEXITCODE
    $out
}
function G([string[]]$a) { $o = Git-Run $a; if ($script:GitExit) { throw "git failed: $($a[0..2] -join ' '): $script:GitErr" }; $o }

function Read-GitBlob($repo, $spec, [long]$max) {
    $size = [long]((G @("-C", $repo, "cat-file", "-s", $spec)) | Select-Object -First 1)
    if ($size -gt $max) { throw "blob too big" }
    $psi = New-Object System.Diagnostics.ProcessStartInfo $Git
    $psi.Arguments = (@($GitSafe) + @("-C", "`"$repo`"", "cat-file", "blob", $spec)) -join ' '
    $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $ms = New-Object IO.MemoryStream
    $p.StandardOutput.BaseStream.CopyTo($ms)
    if (-not $p.WaitForExit(60000) -or $p.ExitCode -or $ms.Length -ne $size) { throw "git cat-file failed" }
    ,$ms.ToArray()
}

# Bare mirrors under $State (fetched, never checked out).
function Sync($name, $url) {
    # In their own folder: $State\jobs and $State\results are the runner's own working folders.
    $d = "$State\git\$name"
    if ((Test-Path $d) -and -not (Test-Path "$d\HEAD")) { Remove-Item -LiteralPath $d -Recurse -Force }   # a clone cut short
    if (-not (Test-Path "$d\HEAD")) { G @("clone", "--bare", $url, $d) | Out-Null }
    G @("-C", $d, "fetch", "--prune", "origin", "+refs/heads/*:refs/heads/*") | Out-Null
    $d
}

function Wait-TaskIdle($name, [int]$seconds) {
    $end = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $end) {
        if ((Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $name).State -ne "Running") { return }
        Start-Sleep 5
    }
    throw "task $name still running"
}
function Start-RunnerTask($name) { Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $name }

# --- Job kinds: what is sent, which returned files are kept, time limit ---
# private: none | photos (the photos repo's photos.list) | regions (its regions_real.lrd)
# Returned names: never a Windows device name (CON, NUL, COM1...).
$NoDevice = '(?!(?i:con|prn|aux|nul|com[0-9]|lpt[0-9])\.)'
$ModelFiles = "^$NoDevice[a-z0-9_]{1,40}\.(tflite|lrw|testvec\.json)\z|^(manifest\.json|BENCHMARK\.md|TRAINING\.json)\z"
$Kinds = @{
    "core-test"          = @{ private = "none";    files = '^\z';                                             hours = 1 }
    "phone-like"         = @{ private = "none";    files = '^\z';                                             hours = 3 }
    "bench"              = @{ private = "photos";  files = '^\z';                                             hours = 10 }
    "real-regions"       = @{ private = "photos";  files = '^regions_real\.(lrd|files\.txt)\z';               hours = 3 }
    "photo-test"         = @{ private = "photos";  files = "^$NoDevice[A-Za-z0-9_-]{1,40}\.(txt|csv|json|png)\z"; hours = 8 }
    "digits-cv"          = @{ private = "none";    files = '^(REPORT\.md|decision\.json)\z';                  hours = 12 }
    "train"              = @{ private = "none";    files = $ModelFiles;                                       hours = 12 }
    "train-regions-real" = @{ private = "regions"; files = $ModelFiles;                                       hours = 8 }
    # "Are you awake?": answered by the helper itself between batches, never runs a box (owner, Dec 13).
    "ping"               = @{ private = "none";    files = '^\z';                                             hours = 0 }
    # Window pictures (owner, Dec 20): arms the dashboard's own capture and returns the PNGs it saved in
    # $State\shots (the owner's window; answered between batches like ping, never runs a box).
    "shot"               = @{ private = "none";    files = '^(shot-[0-9]{8}-[0-9]{6}-[0-9]{3}-[a-z_]{1,30}\.png|frames-[0-9]{8}-[0-9]{2}\.txt)\z';  hours = 0 }
    # Layout editor (owner, Dec 20): one scene's block positions for the window; answered like ping.
    "layout"             = @{ private = "none";    files = '^\z';                                             hours = 0 }
}
$Tests = @("digits", "crops", "words", "datamatrix", "barcode", "modes")
# photo-test: any test class name from the commit (DESIGN.md v10: the sealed box is the protection,
# as on GitHub, which also runs whatever tests the branch has); plain letters/digits only.
$PhotoTest = '^[A-Z][A-Za-z0-9]{1,48}Test\z'

function Read-Job($bytes) {
    if ($bytes.Length -gt 4096) { throw "job too big" }
    $text = [Text.Encoding]::ASCII.GetString($bytes)
    $keys = [regex]::Matches($text, '"([^"]*)"\s*:') | ForEach-Object { $_.Groups[1].Value }
    $allowed = "id", "kind", "commit", "tests", "n", "real_every", "recipe", "epochs", "runs", "challenger", "scale", "test", "teach", "arm", "layout"
    if (($keys | Group-Object | Where-Object Count -gt 1) -or ($keys | Where-Object { $_ -cnotin $allowed })) { throw "bad keys" }
    $j = $text | ConvertFrom-Json
    function V($k, $default) { if ($j.PSObject.Properties.Name -contains $k) { $j.$k } else { $default } }
    $id = [string](V "id" ""); if ($id -cnotmatch '^[a-z0-9-]{1,40}\z') { throw "bad id" }
    $kind = [string](V "kind" ""); if (-not $Kinds.ContainsKey($kind)) { throw "bad kind" }
    $commit = [string](V "commit" ""); if ($commit -cnotmatch '^[0-9a-f]{40}\z') { throw "bad commit" }
    $t = @(V "tests" @() | ForEach-Object { [string]$_ }); if ($t | Where-Object { $_ -cnotin $Tests }) { throw "bad tests" }
    $n = [double](V "n" 1.0); if ([double]::IsNaN($n) -or $n -lt 0.05 -or $n -gt 2) { throw "bad n" }
    $re = [int](V "real_every" 3); if ($re -lt 1 -or $re -gt 50) { throw "bad real_every" }
    $recipe = [string](V "recipe" "none"); if ($recipe -cnotin "none", "old", "new", "scan", "sliver", "half", "halfh", "halfv", "ups", "clutter") { throw "bad recipe" }
    $ep = [int](V "epochs" 12); if ($ep -lt 1 -or $ep -gt 60) { throw "bad epochs" }
    $runs = [string](V "runs" "old1,old2,new1"); if ($runs -cnotmatch '^(old|new|scan|sliver|half|halfh|halfv|ups|clutter)[1-9](,(old|new|scan|sliver|half|halfh|halfv|ups|clutter)[1-9]){0,5}\z') { throw "bad runs" }
    $ch = [string](V "challenger" "new1"); if ($ch -cnotmatch '^(old|new|scan|sliver|half|halfh|halfv|ups|clutter)[1-9]\z' -or ($runs -split ',') -cnotcontains $ch) { throw "bad challenger" }
    $sc = [double](V "scale" 1.0); if ([double]::IsNaN($sc) -or $sc -lt 0.05 -or $sc -gt 2) { throw "bad scale" }
    $test = [string](V "test" ""); if ($kind -eq "photo-test" -and $test -cnotmatch $PhotoTest) { throw "bad test" }
    if ($kind -ne "photo-test") { $test = "" }
    # Model Training picks the models to teach (owner, Dec 6); regions-real = the Layout Guess Model on real photos.
    $teach = [string](V "teach" "digits"); if ($teach -cnotmatch '^(digits|regions|restore|regions-real|locator)(,(digits|regions|restore|regions-real|locator)){0,4}\z') { throw "bad teach" }
    # shot: minutes the window keeps saving pictures of itself (0 = stop); layout: "scene|id:x,y,w,h;-id;..."
    $arm = [int](V "arm" 0); if ($arm -lt 0 -or $arm -gt 240) { throw "bad arm" }
    $lay = [string](V "layout" "")
    if ($lay -and $lay -cnotmatch $LayoutRx) { throw "bad layout" }
    if ($kind -eq "layout" -and -not $lay) { throw "bad layout" }
    [pscustomobject]@{ id = $id; kind = $kind; commit = $commit; tests = $t; n = $n; re = $re; recipe = $recipe
                       epochs = $ep; runs = $runs; challenger = $ch; scale = $sc; test = $test; teach = $teach; arm = $arm; layout = $lay }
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

# Only flat regular files whose names match the kind's list (no two differing only in case).
function Read-ReturnedFiles([byte[]]$tar, [string]$allow) {
    $out = [ordered]@{}; $seen = @{}; $pos = 0; $total = 0
    while ($pos + 512 -le $tar.Length -and $out.Count -lt 64) {
        $name = ([Text.Encoding]::ASCII.GetString($tar, $pos, 100) -split "`0")[0]
        if (-not $name) { break }
        $type = $tar[$pos + 156]
        $sizeText = ([Text.Encoding]::ASCII.GetString($tar, $pos + 124, 12) -replace "[`0 ]", "")
        if ($sizeText -cnotmatch '^[0-7]{1,11}\z') { throw "returned files: bad size field" }
        $size = [Convert]::ToInt64($sizeText, 8)
        $name = $name -replace '^\./', ''
        if (($type -ne 48 -and $type -ne 0) -or $name -cnotmatch $allow -or $size -gt $MaxFile -or $pos + 512 + $size -gt $tar.Length -or $seen.ContainsKey($name.ToLowerInvariant())) {
            throw "returned files: '$($name -replace '[^\x20-\x7E]', '?')' not allowed"
        }
        $seen[$name.ToLowerInvariant()] = 1
        $total += $size; if ($total -gt $MaxFiles) { throw "returned files too big" }
        $data = New-Object byte[] $size; [Array]::Copy($tar, $pos + 512, $data, 0, $size)
        $out[$name] = $data
        $pos += 512 + [int64]([Math]::Ceiling($size / 512.0) * 512)
    }
    $out
}

# Asks the SYSTEM audit for a fresh verdict ($mode: job | between) and waits for it.
function Wait-Audit($mode) {
    Wait-TaskIdle "Audit" 600            # a running audit would swallow the start (IgnoreNew)
    $nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
    $mode | Set-Content "$State\jobs\audit_mode.txt"; $nonce | Set-Content "$State\jobs\nonce.txt"
    Start-RunnerTask "Audit"
    $deadline = (Get-Date).AddMinutes(10)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep 5
        $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
        if ($a.Count -ge 3 -and $a[1] -eq "NONCE $nonce") {
            $t = [DateTime]::ParseExact(($a[2] -replace '^TIME ', ''), 'o', [Globalization.CultureInfo]::InvariantCulture,
                                        [Globalization.DateTimeStyles]::RoundtripKind).ToUniversalTime()
            if ([Math]::Abs(([DateTime]::UtcNow - $t).TotalMinutes) -gt 10) { throw "audit: stale" }
            if ($a[0] -ne "PASS") { throw "audit: $($a[0])" }
            return
        }
    }
    throw "audit: no answer"
}

# Cleans the box away with LRBox's own token, then the between-jobs audit (kills leftovers). A BoxRun
# that hangs (Dec 14: WSL stopped answering; every later job then waited an hour and failed its audit)
# is ended by that audit, which stops LRBox's processes, before the clean-up. Throws if the audit fails.
function Clean-Box {
    try { Wait-TaskIdle "BoxRun" 900 } catch {
        Log "BoxRun still running after 15 min: the audit ends LRBox's processes"
        try { Wait-Audit "between" } catch { }
        Wait-TaskIdle "BoxRun" 120
    }
    Start-RunnerTask "BoxReset"; Start-Sleep 5; Wait-TaskIdle "BoxReset" 1800; Wait-Audit "between"
}

# Asks the SYSTEM Recover task (DESIGN.md v12) for "wsl" (restart the WSL service) or "deep" (end every WSL
# process and its VM, then start WSL again; never the PC, owner Dec 15) and returns its answer line
# ("OK ..." / "FAIL ..."). Never throws.
function Invoke-Recover([string]$mode) {
    try {
        Wait-TaskIdle "Recover" 600
        $nonce = -join ((1..16) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
        $mode | Set-Content "$State\jobs\recover_mode.txt"; $nonce | Set-Content "$State\jobs\recover_nonce.txt"
        Start-RunnerTask "Recover"
        $deadline = (Get-Date).AddMinutes(16)   # a deep reset can take ~15 min (audit W3, Dec 16: was 8)
        while ((Get-Date) -lt $deadline) {
            Start-Sleep 5
            $a = @(Get-Content "$Flags\recover.txt" -ErrorAction SilentlyContinue)
            if ($a.Count -ge 2 -and $a[1] -eq "NONCE $nonce") { $r = $a[0] -replace '[^\x20-\x7E]', '?'; Log "recover ${mode}: $r"; $script:LastRecover = "$([DateTime]::UtcNow.ToString('s'))Z $mode $r"; return $r }
        }
        $r = "FAIL no answer"
    } catch { $r = "FAIL " + ($_.Exception.Message -replace '[^\x20-\x7E]', '?') }
    Log "recover ${mode}: $r"; $script:LastRecover = "$([DateTime]::UtcNow.ToString('s'))Z $mode $r"; $r
}

# The held runner repairs itself (owner, Dec 15: "restart it yourself"): WSL service restart, then the
# usual clean-up and the stricter before-job audit, which must both pass as always. After a failed repair
# the next ones use the deep WSL reset. The PC is never restarted (owner, Dec 15): if deep resets keep
# failing, the pings and the status say the owner must restart it. Returns true when the box is fine.
function Repair-Box([string]$why, [string]$mode = "") {
    if (-not $mode) { $mode = if ($script:RepairFails -ge 1) { "deep" } else { "wsl" } }
    Status "Repairing WSL by itself ($mode reset: $why)"
    Log "repair ($mode): $why"
    $r = Invoke-Recover $mode
    try {
        Clean-Box; Wait-Audit "job"
        $script:CleanFails = 0; $script:WslHangs = 0; $script:RepairFails = 0
        Log "repair passed ($r)"; return $true
    } catch {
        $script:RepairFails++
        Log "repair failed ($r): $($_.Exception.Message)"
        return $false
    }
}

# Checks the commit (public branch, at or after the reviewed floor, plain files only) and returns
# its source tar bytes. Shared by every job of a batch (same commit).
function Get-Source([string]$commit) {
    $pub = Sync "mirror" "$Owner/Custom-Phone-Apps.git"
    $floor = (Get-Content "$Flags\floor.txt" -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($floor -cnotmatch '^[0-9a-f]{40}\z') { throw "no floor commit" }
    Git-Run @("-C", $pub, "merge-base", "--is-ancestor", $commit, "refs/heads/$Branch") | Out-Null
    if ($script:GitExit) { throw "commit not on the branch" }
    Git-Run @("-C", $pub, "merge-base", "--is-ancestor", $floor, $commit) | Out-Null
    if ($script:GitExit) { throw "commit older than the reviewed one" }
    $tree = G @("-C", $pub, "ls-tree", "-r", "-z", "-l", $commit)
    $entries = ($tree -join "") -split "`0" | Where-Object { $_ }
    if ($entries.Count -gt 20000) { throw "too many files" }
    foreach ($e in $entries) {
        $meta, $path = $e -split "`t", 2
        $mode = ($meta -split ' ')[0]
        if ($mode -in "120000", "160000") { throw "link or submodule in tree" }
        if ($path -cnotmatch '^[A-Za-z0-9_.@+-]+(/[A-Za-z0-9_.@+-]+)*\z' -or $path.Length -gt 200) { throw "bad path in tree" }
    }
    $srcTar = "$State\jobs\src.tar"
    G @("-C", $pub, "archive", "--format=tar", "-o", $srcTar, $commit) | Out-Null
    $bytes = [IO.File]::ReadAllBytes($srcTar); Remove-Item $srcTar -Force
    ,$bytes
}

# A job's time limit in hours (also its weight when batching, so a batch ends inside BoxRun's limit).
# Report Card photo tests take 5-15 minutes (Dec 6: all-on 6.5 min): 1 h each (the speed test,
# one photo at a time, 2 h), so a whole Report Card (11+ jobs) shares one box, one build and one
# audit (owner, Dec 6); other photo tests keep the kind's 8 h.
function Job-Hours($job) {
    if ($job.kind -eq "photo-test" -and [string]$job.test -ceq "ReportCardSpeedTest") { return 2 }
    if ($job.kind -eq "photo-test" -and [string]$job.test -clike "ReportCard*") { return 1 }
    if ($job.kind -eq "photo-test" -and [string]$job.test -clike "UpsReportCard*") { return 2 }
    return $Kinds[$job.kind].hours
}

# One job's bundle (tar: src.tar, job.env, private data for its kind) in a MemoryStream.
function Pack-Job($job, [byte[]]$src) {
    $kind = $Kinds[$job.kind]
    # Model Training that teaches the Layout Guess Model on real photos gets the real region samples.
    if ($job.kind -eq "train" -and ($job.teach -split ',') -ccontains "regions-real") { $kind = @{ private = "regions"; files = $kind.files; hours = $kind.hours } }
    # Model Training that teaches the Digit Locator gets the owner's photos (Dec 22): its real practice strips and its before / after
    # score come from them. Not together with regions-real (one kind of private data per job).
    if ($job.kind -eq "train" -and ($job.teach -split ',') -ccontains "locator") {
        if (($job.teach -split ',') -ccontains "regions-real") { throw "locator and regions-real cannot be taught in one job" }
        $kind = @{ private = "photos"; files = $kind.files; hours = $kind.hours }
    }
    # Sized up front (growing a large MemoryStream briefly needs twice its size): the code plus room
    # for the private data (the owner's photos are well under 256 MB in all).
    $ms = New-Object IO.MemoryStream ([int]($src.Length + $(if ($kind.private -eq "none") { 16MB } else { 256MB })))
    Add-TarEntry $ms "src.tar" $src
    $sent = 0; $left = 0; $upsNote = ""
    if ($kind.private -ne "none") {
        # The photos repo is mirrored here as plain git objects (DESIGN v9: accepted, the PC's disk).
        $ph = Sync "photos" "$Owner/labelrescue-photos.git"
        if ($kind.private -eq "regions") {
            Add-TarEntry $ms "private/regions/regions_real.lrd" (Read-GitBlob $ph "HEAD:regions/regions_real.lrd" 1GB)
        } else {
            $list = New-Object Text.StringBuilder; $byPath = @{}
            foreach ($l in ((G @("-C", $ph, "show", "HEAD:photos.list")) -split "`n")) {
                $p, $t = $l.Trim() -split '\|', 2
                if (-not $t -or $t -cnotmatch '^([0-9]{20,34}|[A-Z]{2}[0-9]{9}[A-Z]{2})\z' -or $p -cnotmatch '^photos/[A-Za-z0-9_./-]+\.(jpg|jpeg|png)\z' -or $p -like "*..*") { continue }
                try { $bytes = Read-GitBlob $ph "HEAD:$p" 15MB } catch { $left++; continue }
                if ($bytes.Length -lt 4) { $left++; continue }
                $isJpg = $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xD8; $isPng = $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50
                if (-not ($isJpg -or $isPng)) { $left++; continue }
                if ($ms.Length + $bytes.Length -gt $MaxBundle - 1MB) { $left++; continue }
                $sent++; $nm = "{0:D4}" -f $sent
                Add-TarEntry $ms "private/photos/$nm.jpg" $bytes
                [void]$list.Append("$nm|$t`n")
                $byPath[$p] = $nm
            }
            Add-TarEntry $ms "private/photos.list" ([Text.Encoding]::ASCII.GetBytes($list.ToString()))
            # UPS Report Card jobs (UpsReportCard*Test) also get ups.list: photos with an owner-proven 1Z
            # number, as "photos/NNNN.jpg|1Z...|proven" (the test finds it next to the photos folder).
            # A photo already sent above keeps its number; the others are added under new numbers.
            if ($job.kind -eq "photo-test" -and [string]$job.test -clike "UpsReportCard*") {
                $ups = New-Object Text.StringBuilder; $upsN = 0
                foreach ($l in ($(try { G @("-C", $ph, "show", "HEAD:ups.list") } catch { "" }) -split "`n")) {
                    $f = $l.Trim() -split '\|'
                    if ($f.Count -lt 3 -or $f[2] -cne "proven") { continue }
                    $p = $f[0]; $t = $f[1]
                    if ($t -cnotmatch '^1Z[0-9A-Z]{16}\z' -or $p -cnotmatch '^photos/[A-Za-z0-9_./-]+\.(jpg|jpeg|png)\z' -or $p -like "*..*") { continue }
                    if ($byPath.ContainsKey($p)) { $nm = $byPath[$p] } else {
                        try { $bytes = Read-GitBlob $ph "HEAD:$p" 15MB } catch { $left++; continue }
                        if ($bytes.Length -lt 4) { $left++; continue }
                        $isJpg = $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xD8; $isPng = $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50
                        if (-not ($isJpg -or $isPng)) { $left++; continue }
                        if ($ms.Length + $bytes.Length -gt $MaxBundle - 1MB) { $left++; continue }
                        $sent++; $nm = "{0:D4}" -f $sent
                        Add-TarEntry $ms "private/photos/$nm.jpg" $bytes
                        $byPath[$p] = $nm
                    }
                    $upsN++; [void]$ups.Append("photos/$nm.jpg|$t|proven`n")
                }
                Add-TarEntry $ms "private/ups.list" ([Text.Encoding]::ASCII.GetBytes($ups.ToString()))
                $upsNote = "UPS PHOTOS $upsN`n"
            }
        }
    }
    $envText = "LR_KIND=$($job.kind)`nBENCH=$($job.tests -join ',')`nBENCH_N=$($job.n)`nBENCH_REAL_EVERY=$($job.re)`n" +
               "LR_RECIPE=$($job.recipe)`nLR_EPOCHS=$($job.epochs)`nLR_RUNS=$($job.runs)`nLR_CHALLENGER=$($job.challenger)`n" +
               "LR_SCALE=$($job.scale)`nLR_TEST=$($job.test)`nLR_HOURS=$(Job-Hours $job)`nLR_TEACH=$($job.teach)`n"
    if ($envText -cnotmatch '^([A-Z_]+=[A-Za-z0-9_.,-]*\n)+\z') { throw "job.env check" }
    Add-TarEntry $ms "job.env" ([Text.Encoding]::ASCII.GetBytes($envText))
    $ms.Write((New-Object byte[] 1024), 0, 1024)
    if ($ms.Length -gt $MaxBundle) { $ms.Dispose(); throw "bundle too big" }
    @{ Ms = $ms; Photos = $(if ($kind.private -eq "photos") { "PHOTOS sent $sent, left out $left`n$upsNote" } else { "" }) }
}

# Runs a batch of jobs (same commit, DESIGN.md v10) in one sealed box: each job is recorded,
# published and put in the history on its own. A job that fails before reaching the box is reported
# and the batch goes on; once the box itself fails, the jobs not yet run stay queued for a fresh box.
# $onStart (per job) records it as taken (done.txt, daily count).
function Run-Batch($jobs, [scriptblock]$onStart) {
    if ((Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -ne "enabled") { throw "runner not enabled" }
    # This batch's box text only (BoxRun appends to the file; a failure report must not show the last one's).
    Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
    try { Set-Content "$State\jobs\stop.txt" "" -Encoding ASCII } catch { }   # no stop ask carries over to the next batch
    $script:Job = $jobs[0]; $script:JobStart = [DateTime]::Now
    Status "Getting the code"
    $src = Get-Source $jobs[0].commit
    # The audit after the last box passed and nothing ran since: no second audit before this one.
    # The audit after the last box is reused only while fresh (review Dec 6: a WSL update or other
    # change while idle must be seen before the next job).
    if (-not $script:AuditOk -or ([DateTime]::UtcNow - $script:AuditAt).TotalMinutes -gt 10) {
        Status "Safety audit before the job"
        # A leftover of an earlier box fails this audit: one clean-up, then the same audit again (it must pass).
        # Review Dec 14: a failure here is the PC's, not the job's: "HOLD:" keeps the jobs queued (main loop).
        try {
            try { Wait-Audit "job" } catch { Log "before the job: $($_.Exception.Message); cleaning up once"; Status "Cleaning up a leftover box"; Clean-Box; Status "Safety audit before the job"; Wait-Audit "job" }
        } catch { throw "HOLD: $($_.Exception.Message)" }
    }
    $script:AuditOk = $false
    $boxSid = (Get-LocalUser LRBox).SID
    $sec = New-Object System.IO.Pipes.PipeSecurity
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "Allow")))
    $sec.AddAccessRule((New-Object System.IO.Pipes.PipeAccessRule($boxSid, "ReadWrite", "Allow")))
    $srv = New-Object System.IO.Pipes.NamedPipeServerStream($Pipe, [System.IO.Pipes.PipeDirection]::InOut, 1,
        [System.IO.Pipes.PipeTransmissionMode]::Byte, [System.IO.Pipes.PipeOptions]::Asynchronous, 65536, 65536, $sec)
    $br = $null; $bw = $null; $boxOk = $true; $wslHung = $false; $started = $false
    try {
        foreach ($job in $jobs) {
            if (-not $boxOk) { break }
            $kind = $Kinds[$job.kind]; $script:Job = $job; $script:JobStart = [DateTime]::Now; $script:Summary = ""; $script:BoxStatus = ""; $script:BoxStatusAt = $null
            & $onStart $job
            Log "job $($job.id) ($($job.kind)) start"
            $inBox = $false
            try {
                Status "Packing the job"
                $pk = Pack-Job $job $src
                try {
                    if (-not $br) {
                        # Pipe: created first (single instance), then LRBox's task; the client must be LRBox.
                        Wait-TaskIdle "BoxRun" 1800
                        Status "In the box"   # the dashboard shows the box's own step (starting / running) from selftest.txt
                        Start-RunnerTask "BoxRun"; $started = $true
                        $w = $srv.WaitForConnectionAsync(); if (-not $w.Wait(300000)) { throw "box didn't connect" }
                        $br = New-Object IO.BinaryReader($srv); $bw = New-Object IO.BinaryWriter($srv)
                        # The client must send its hello before it can be identified (ImpersonateNamedPipeClient).
                        if ($br.ReadInt32() -ne 0x5842524C) { throw "bad hello" }
                        if ([PipePeer]::ClientSid($srv.SafePipeHandle.DangerousGetHandle()) -ne $boxSid.Value) { throw "pipe client isn't LRBox" }
                    }
                    $inBox = $true
                    Status "In the box"
                    # Time limit, then the bundle (BoxRun reads the first only after its seal self-test passed).
                    $bw.Write([int32](Job-Hours $job))
                    $bw.Write([int64]$pk.Ms.Length); $bw.Write($pk.Ms.GetBuffer(), 0, [int]$pk.Ms.Length); $bw.Flush()
                } finally { $pk.Ms.Dispose(); [GC]::Collect() }
                # Wait for the result, checking about once a minute whether Claude asked to stop this job
                # (cloud/pcjob.py stop <id>: a cancel/<id> file in the jobs repo). The box ends the job and
                # still returns what it has so far.
                # The box also sends short status frames (negative length, DESIGN.md v11) while the job runs; each
                # is kept as text and published, at most once a minute, to the results repo's signed status branch.
                $lb = New-Object byte[] 8; $next = (Get-Date).AddSeconds(60); $stopped = $false; $stopCheckWarned = $false
                $script:BoxStatus = ""; $script:BoxStatusAt = $null; $pubNext = Get-Date
                # Audit W2 (Dec 16): the wait itself has an end. The box has the job's hour limit plus the watchdog's
                # margin; past that, or 35 min without a status frame once frames were coming (above the box's own longest stall limit, 30 min; frames come when the text changes and, from the Dec 18 BoxRun on, at least every 2 min while the box answers), the box is stuck.
                $resultBy = (Get-Date).AddSeconds([int](Job-Hours $job) * 3600 + 1200)
                while ($true) {
                    $rt = $srv.ReadAsync($lb, 0, 8)
                    while (-not $rt.Wait(5000)) {
                        if ((Get-Date) -gt $resultBy) { throw "no result within the job's time limit + 20 min" }
                        if ($script:BoxStatusAt -and ([DateTime]::UtcNow - $script:BoxStatusAt).TotalMinutes -gt 35) { throw "box silent for 35 min (no status frame)" }
                        if ((Get-Date) -ge $pubNext) { $pubNext = (Get-Date).AddSeconds(60); try { Publish-Status $(if ($stopped) { "stopping (asked by Claude)" } else { "running" }) } catch { } }
                        # A stopped job that doesn't end within 10 min: the box is stuck; end the batch (clean-up and
                        # WSL repair follow).
                        if ($stopped -and ((Get-Date) - $stopAt).TotalMinutes -gt 10) { throw "box did not stop within 10 min" }
                        if ($stopped -or (Get-Date) -lt $next) { continue }
                        $next = (Get-Date).AddSeconds(60)
                        try {
                            $jr2 = Sync "jobs" "$Owner/labelrescue-jobs.git"
                            $asks = @(Git-Run @("-C", $jr2, "ls-tree", "--name-only", "HEAD", "cancel/"))
                            if ($asks -ccontains "cancel/$($job.id)") {
                                "stop" | Set-Content "$State\jobs\stop.txt" -Encoding ASCII; $stopped = $true; $stopAt = Get-Date
                                Log "job $($job.id): stop asked by Claude"; Status "Stopping (asked by Claude)"
                            }
                        } catch { if (-not $stopCheckWarned) { $stopCheckWarned = $true; Log "job $($job.id): stop check failed (pcjob stop would be missed): $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" } }
                    }
                    $got = $rt.Result
                    while ($got -lt 8) { $k = $srv.Read($lb, $got, 8 - $got); if ($k -le 0) { throw "result cut short" }; $got += $k }
                    $len = [BitConverter]::ToInt64($lb, 0)
                    if ($len -ge 0) { break }
                    $n = -($len + 1); if ($n -gt 4096) { throw "bad status length" }
                    $sb = $br.ReadBytes([int]$n); if ($sb.Length -ne $n) { throw "status cut short" }
                    $script:BoxStatus = [Text.Encoding]::ASCII.GetString($sb); $script:BoxStatusAt = [DateTime]::UtcNow
                }
                # The stop was for this job only (Dec 6: it stayed set and stopped the next 3 jobs in the box after 6 s).
                if ($stopped) { try { Set-Content "$State\jobs\stop.txt" "" -Encoding ASCII } catch { } }
                if ($len -gt 204800) { throw "bad result length" }
                $tb = $br.ReadBytes([int]$len); if ($tb.Length -ne $len) { throw "result cut short" }
                $text = [Text.Encoding]::ASCII.GetString($tb)
                $flen = $br.ReadInt64(); if ($flen -lt 0 -or $flen -gt $MaxFiles + 1MB) { throw "bad files length" }
                $fb = $br.ReadBytes([int]$flen); if ($fb.Length -ne $flen) { throw "returned files cut short" }
                $files = Read-ReturnedFiles $fb $kind.files
                $nz = @($text -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ }); $script:Summary = if ($nz.Count) { $nz[-1] } else { "" }
                Status "Checking and sending the results"
                # The live view's own report from BoxRun (polls shown / dropped / why it stopped).
                $liveNote = @(Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue | Where-Object { $_ -clike "LIVE *" } | Select-Object -Last 2) -join "`n"
                if ($liveNote) { $liveNote = ($liveNote -replace '[^\x20-\x7E\n]', '?') + "`n" }
                if ($stopped) { $liveNote = "STOPPED (asked by Claude)`n" + $liveNote }
                # This job's own runner log and the box's steps, so Claude can check each job for runner
                # problems (owner, Dec 6). The runner's own messages only (no photos, no label text).
                try {
                    $since = $script:JobStart.ToString('s')
                    $rl = @(Get-Content $Log -Tail 400 -ErrorAction SilentlyContinue | Where-Object { $_.Length -ge 19 -and $_.Substring(0, 19) -ge $since } | Select-Object -Last 40)
                    $bl = @(Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue | Where-Object { $_ -and $_ -cnotlike "LIVE *" } | Select-Object -Last 20)
                    $diag = (@($rl | ForEach-Object { "RUNNER $_" }) + @($bl | ForEach-Object { "BOX $_" })) -join "`n"
                    if ($diag) { $liveNote += ($diag -replace '[^\x20-\x7E\n]', '?') + "`n" }
                } catch { }
                Publish $job.id "KIND $($job.kind)`nCOMMIT $($job.commit)`n$($pk.Photos)$liveNote" $files $text
                Log "job $($job.id) done"
                try { Publish-Status "done, result published" $true } catch { }   # the live status never fails a job
                $script:WslHangs = 0
                Add-JobHistory "done: $script:Summary"
                # Dec 15: the next job in the same box after a stop failed its re-harden (WSL timed out): a stopped
                # job ends the batch; the rest stay queued for a fresh box after a WSL restart.
                if ($stopped) { $boxOk = $false; $script:BoxBroke = $true }
            } catch {
                # Once anything went to the box, its state is unknown: stop the batch here. Also when the box
                # started but never connected or said hello (review Dec 14: the next jobs all FAILED on the same pipe).
                if ($inBox -or $started) { $boxOk = $false; $script:BoxBroke = $true }
                $why = $_.Exception.Message -replace '[^\x20-\x7E]', '?'
                # Where it failed (Dec 15: a FAILED line without it couldn't be traced): Helper.ps1 line numbers only.
                try { $at = @($_.ScriptStackTrace -split "`n" | ForEach-Object { if ($_ -match 'Helper\.ps1: line (\d+)') { $Matches[1] } }) -join ','; if ($at) { $why += " (Helper.ps1 line $at)" } } catch { }
                Log "job $($job.id) refused or failed: $why"
                Add-JobHistory "FAILED: $why"
                $seal = (Get-Content "$State\jobs\selftest.txt" -Tail 200 -ErrorAction SilentlyContinue) -join "`n"
                # A failed job tells what the runner saw (Dec 17: a hung training came back as one line, the cause was only
                # in this PC's runner.log): the box's last live status and this job's own runner log lines. The runner's own
                # messages and the status text the signed status branch already shows (no photos), printable ASCII, 200 characters a line.
                $diag = ""
                try {
                    if ($script:BoxStatusAt) {
                        $diag += "LAST BOX STATUS (sent $([int]([DateTime]::UtcNow - $script:BoxStatusAt).TotalSeconds) s before this result)`n"
                        $diag += (@($script:BoxStatus -split "`n" | Select-Object -First 40 | ForEach-Object { "BOXSTATUS " + $(if ($_.Length -gt 200) { $_.Substring(0, 200) } else { $_ }) }) -join "`n") + "`n"
                    }
                } catch { }
                try {
                    $since = $script:JobStart.ToString('s')
                    $rl = @(Get-Content $Log -Tail 600 -ErrorAction SilentlyContinue | Where-Object { $_.Length -ge 19 -and $_.Substring(0, 19) -ge $since } | Select-Object -Last 60)
                    $diag += (@($rl | ForEach-Object { "RUNNER $_" }) -join "`n")
                } catch { }
                try { $diag = ($diag -replace '[^\x20-\x7E\n]', '?').TrimEnd("`n") } catch { $diag = "" }
                try { Publish $job.id $(if ($diag) { "FAILED $why`n$diag" } else { "FAILED $why" }) $null "box: $seal" } catch { Log "job $($job.id): result not published: $($_.Exception.Message)" }
                try { Publish-Status "FAILED, result published" $true } catch { }
                # The dead job's last picture must not stay up as if it were running (owner, Dec 17).
                $script:BoxStatus = ""; $script:BoxStatusAt = $null
                # WSL stopped answering inside the box start (BoxRun's Wsl-Quiet): the PC's fault, not the job's.
                if ($seal -match 'UNSAFE wsl \S+ (output )?did not (answer|end)') { $wslHung = $true; $script:WslHangs++ }
            }
        }
        if ($bw -and $boxOk) { try { $bw.Write([int32]0); $bw.Flush() } catch { } }   # no more jobs: the box ends
    } finally { $srv.Dispose() }
    # Review Dec 14: an unanswering WSL passes the audit (wsl --version still answers), so without this
    # each later batch failed the same way. HOLD keeps the rest queued and the runner repairs WSL by itself.
    if ($wslHung) { throw "HOLD: WSL did not answer at the box start" }
}

# The live text status for Claude (DESIGN.md v11): one signed commit with no parent, holding only
# status.txt, force-pushed to the results repo's "status" branch (pcjob.py status checks the signature).
# The Helper's own lines first; the box's text (from the pipe, never from an LRBox file) is printable
# ASCII only, at most 40 lines of 200 characters, each prefixed "| ". Results are read only from main,
# so a status commit can't pass as a result. Never throws: a failed push is logged once per job.
# The runner's own health lines for the live status and the PONG (audit W16/C6, Dec 16). Never throws.
function Runner-Lines {
    try {
        Set-StrictMode -Off
        $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
        $floor = (Get-Content "$Flags\floor.txt" -ErrorAction SilentlyContinue | Select-Object -First 1)
        $on = (Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -eq "enabled"
        $box = "?"; try { $box = (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "BoxRun" -ErrorAction Stop).State } catch { }
        $up = [int]((Get-Date) - (Get-Process -Id $PID).StartTime).TotalMinutes
        @("TODAY $($script:Today) of $DailyLimit", "WAITING $($script:WaitingCount)", "ENABLED $(if ($on) { 'yes' } else { 'no' })",
          "AUDIT $(if ($a.Count) { $a[0] } else { 'none yet' })", "FLOOR $floor", "BOXRUN $box", "HELPER up $up min",
          "HEALTH clean-up fails $($script:CleanFails), repair fails $($script:RepairFails), WSL hangs $($script:WslHangs)",
          "RECOVER $(if ($script:LastRecover) { $script:LastRecover } else { 'none' })")
    } catch { @("HEALTH lines failed: $($_.Exception.Message)") } finally { Set-StrictMode -Version 3 }
}

function Publish-Status([string]$stateText, [bool]$final = $false) {
    $step = "text"
    try {
        $j = $script:Job; $now = [DateTime]::UtcNow
        $t = @("STATUS", "STATE $stateText", "UPDATED $($now.ToString('yyyy-MM-ddTHH:mm:ssZ'))")
        if ($j) {
            $t += @("JOB $($j.id)", "KIND $($j.kind) $($j.test)", "STARTED $($script:JobStart.ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')) ($([int]($now - $script:JobStart.ToUniversalTime()).TotalMinutes) min ago)")
        }
        if ($script:BoxStatusAt) {
            $t += "BOX (sent $([int]($now - $script:BoxStatusAt).TotalSeconds) s ago):"
            $t += @($script:BoxStatus -split "`n" | Select-Object -First 40 | ForEach-Object { $c = $_ -replace '[^\x20-\x7E]', ''; "| " + $c.Substring(0, [Math]::Min(200, $c.Length)) })
        } elseif (-not $final -and $j) { $t += "BOX: nothing sent yet" }
        if (Get-Command Runner-Lines -ErrorAction SilentlyContinue) { $t += Runner-Lines }
        $body = (($t | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join "`n") + "`n"
        $sign = @("-c", "gpg.format=ssh", "-c", "gpg.ssh.program=C:/Windows/System32/OpenSSH/ssh-keygen.exe",
                  "-c", "user.signingkey=$State\secrets\results_ed25519", "-c", "user.name=LabelRescue runner", "-c", "user.email=runner@localhost")
        $step = "mirror"; $r = "$State\git\results"
        if (-not (Test-Path "$r\HEAD")) { $r = Sync "results" "$Owner/labelrescue-results.git" }
        $step = "tree"; $tmp = "$State\jobs\status.tmp"; $idx = "$State\jobs\status.index"
        $env:GIT_INDEX_FILE = $idx
        try {
            if (Test-Path $idx) { Remove-Item $idx -Force }
            [IO.File]::WriteAllBytes($tmp, [Text.Encoding]::ASCII.GetBytes($body))
            $h = (G @("-C", $r, "hash-object", "-w", "--no-filters", $tmp)) | Select-Object -First 1
            G @("-C", $r, "update-index", "--add", "--cacheinfo", "100644,$h,status.txt") | Out-Null
            $tree = (G @("-C", $r, "write-tree")) | Select-Object -First 1
        } finally { Remove-Item Env:\GIT_INDEX_FILE; Remove-Item $tmp, $idx -Force -ErrorAction SilentlyContinue }
        $step = "sign"; $commit = (G (@("-C", $r) + $sign + @("commit-tree", "-S", $tree, "-m", "status"))) | Select-Object -First 1
        $step = "push"
        # A stalled push gives up after ~20 s (this runs inside the wait for the box).
        G @("-C", $r, "-c", "http.lowSpeedLimit=1000", "-c", "http.lowSpeedTime=20", "push", "-q", "-f", "origin", "${commit}:refs/heads/status") | Out-Null
    } catch {
        # Must never throw. Dec 15: under strict mode an unset variable read here failed every job, twice (the
        # second time on the PC only, not in CI), so strict mode is off from here on and every read is guarded.
        Set-StrictMode -Off
        $e = $_
        try {
        try { $jid = ""; $j = Get-Variable -Scope Script -Name Job -ValueOnly -ErrorAction SilentlyContinue; if ($j) { $jid = "$($j.id)" }
              $last = Get-Variable -Scope Script -Name StatusFailJob -ValueOnly -ErrorAction SilentlyContinue
              if ($last -ne $jid) { Set-Variable -Scope Script -Name StatusFailJob -Value $jid -ErrorAction SilentlyContinue
                                    Log "status not published ($step): $($e.Exception.Message) / $(Get-Variable -Scope Script -Name GitErr -ValueOnly -ErrorAction SilentlyContinue)" } } catch { }
        } finally { Set-StrictMode -Version 3 }
    }
}

# Adds results/<id>.txt (+ results/<id>/<files>) to the results repo as one signed commit, built
# with plumbing in the bare mirror (no checkout, so nothing in that repo's content runs here).
# The text ends with a FILE <name> <sha256> line per returned file; pcjob.py accepts exactly those.
# $head is the helper's own lines; $boxText (from the box) is shown with every line prefixed "| ",
# so the box can't write lines that look like the helper's.
function Publish([string]$id, [string]$head, $files, [string]$boxText = "") {
    $lines = @($head.TrimEnd("`n") -split "`n") + @($boxText -split "`n" | Select-Object -First 2000 | ForEach-Object {
        $c = $_ -replace '[^\x20-\x7E]', ''; "| " + $c.Substring(0, [Math]::Min(200, $c.Length))
    })
    $sha = [Security.Cryptography.SHA256]::Create()
    $manifest = @(); if ($files) { foreach ($nm in $files.Keys) { $manifest += "FILE $nm " + (-join ($sha.ComputeHash($files[$nm]) | ForEach-Object { $_.ToString("x2") })) } }
    $body = (@("JOB $id") + $lines + $manifest) -join "`n"
    # The owner's own copy on this PC (C:\LabelRescueRunner\results\<id>), kept even if the push fails.
    # Names were checked already ($id and each kind's file pattern: no folders, no device names).
    $local = Join-Path "$State\results" $id
    [void][IO.Directory]::CreateDirectory($local)
    [IO.File]::WriteAllText((Join-Path $local "result.txt"), ($body -replace "`n", "`r`n") + "`r`n", [Text.Encoding]::ASCII)
    if ($files) { foreach ($nm in $files.Keys) { [IO.File]::WriteAllBytes((Join-Path $local $nm), $files[$nm]) } }
    Push-Result $id $body $files
}

# --- Window pictures and layouts (owner, Dec 20) ---
# The dashboard (the owner's own process) saves PNGs of its window in $State\shots while shotarm.txt says so.
# That folder is writable by the owner, so every file is checked here before it leaves the PC: plain file
# (no link), exact name, <= 3 MB, a real PNG (signature, chunk lengths and CRCs through IEND, nothing after).
$ShotDir = "$State\shots"
Add-Type -Namespace LR -Name Crc -MemberDefinition @'
public static uint Of(byte[] b, int off, int len) {
    uint c = 0xFFFFFFFF;
    for (int i = off; i < off + len; i++) { c ^= b[i]; for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >> 1) ^ 0xEDB88320 : c >> 1; }
    return c ^ 0xFFFFFFFF;
}
'@
# The window's frame log (Dashboard LRPaint.FrameLog): only its header and lines of numbers / scene names leave the PC.
function Test-FrameLog([byte[]]$b) {
    if ($b.Length -lt 10) { return $false }
    foreach ($x in $b) { if ($x -gt 126 -or ($x -lt 32 -and $x -ne 10)) { return $false } }
    $ls = [Text.Encoding]::ASCII.GetString($b).TrimEnd("`n") -split "`n"
    if ($ls[0] -cne "time|scene|frames|gap_max_ms|gaps_over_25|over_50|over_100|draw_avg_ms|draw_max_ms|cpu_pct|window_cpu_pct") { return $false }
    for ($i = 1; $i -lt $ls.Count; $i++) {
        if ($ls[$i] -cnotmatch '^[0-9]{2}:[0-9]{2}:[0-9]{2}\|[a-z_]{1,30}\|[0-9]{1,5}\|[0-9.]{1,9}\|[0-9]{1,5}\|[0-9]{1,5}\|[0-9]{1,5}\|[0-9.]{1,9}\|[0-9.]{1,9}\|-?[0-9]{0,3}\|[0-9.]{0,7}\z') { return $false }
    }
    return $true
}
function Test-Png([byte[]]$b) {
    $sig = 137, 80, 78, 71, 13, 10, 26, 10
    if ($b.Length -lt 57) { return $false }
    for ($i = 0; $i -lt 8; $i++) { if ($b[$i] -ne $sig[$i]) { return $false } }
    $p = 8; $first = $true
    while ($p + 12 -le $b.Length) {
        $len = ([long]$b[$p] -shl 24) -bor ([long]$b[$p + 1] -shl 16) -bor ([long]$b[$p + 2] -shl 8) -bor [long]$b[$p + 3]
        if ($len -gt $b.Length - $p - 12) { return $false }
        $type = [Text.Encoding]::ASCII.GetString($b, $p + 4, 4)
        if ($type -cnotmatch '^[A-Za-z]{4}\z' -or ($first -and $type -cne "IHDR")) { return $false }
        $crc = ([uint32]$b[$p + 8 + $len] -shl 24) -bor ([uint32]$b[$p + 9 + $len] -shl 16) -bor ([uint32]$b[$p + 10 + $len] -shl 8) -bor [uint32]$b[$p + 11 + $len]
        if ([LR.Crc]::Of($b, $p + 4, [int]$len + 4) -ne $crc) { return $false }
        $p += 12 + [int]$len; $first = $false
        if ($type -ceq "IEND") { return ($p -eq $b.Length) }
    }
    $false
}
function Answer-Window($jf) {
    $script:Job = @{ id = $jf.id; kind = $jf.kind }; $script:JobStart = [DateTime]::Now
    try {
        [void][IO.Directory]::CreateDirectory($StatusDir)
        if ($jf.kind -eq "layout") {
            # One line per scene: this job's line replaces that scene's line; "scene|" alone puts the scene back to today's geometry.
            $sc = ($jf.layout -split '\|')[0]; $keep = @()
            if (Test-Path -LiteralPath "$StatusDir\layout.txt") {
                $keep = @(Get-Content -LiteralPath "$StatusDir\layout.txt" -TotalCount 64 | Where-Object { $_ -cmatch $LayoutRx -and ($_ -split '\|')[0] -cne $sc })
            }
            if ($jf.layout -cne "$sc|") { $keep += $jf.layout }
            [IO.File]::WriteAllText("$StatusDir\layout.tmp", (($keep -join "`n") + "`n"), [Text.Encoding]::ASCII)
            Move-Item -LiteralPath "$StatusDir\layout.tmp" "$StatusDir\layout.txt" -Force
            Publish $jf.id "LAYOUT $(($jf.layout -split '\|')[0])`nOK written; the window applies it within 2 s`n" $null ""
            return
        }
        $until = [DateTime]::UtcNow.AddMinutes($jf.arm)
        [IO.File]::WriteAllText("$StatusDir\shotarm.tmp", "until $($until.ToString('o'))", [Text.Encoding]::ASCII)
        Move-Item -LiteralPath "$StatusDir\shotarm.tmp" "$StatusDir\shotarm.txt" -Force
        $files = [ordered]@{}; $total = 0; $left = 0; $bad = 0; $keepNames = @()
        if (Test-Path -LiteralPath $ShotDir) {
            $d = Get-Item -LiteralPath $ShotDir -Force
            if ($d.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "shots folder is a link" }
            foreach ($f in @(Get-ChildItem -LiteralPath $ShotDir -File -Force | Sort-Object Name)) {
                $ok = ($f.Name -cmatch $Kinds["shot"].files) -and -not ($f.Attributes -band [IO.FileAttributes]::ReparsePoint) -and $f.Length -le 3MB
                if ($ok -and ($files.Count -ge 60 -or $total + $f.Length -gt 25MB)) { $left++; continue }
                $b = $null; if ($ok) { try { $b = [IO.File]::ReadAllBytes($f.FullName) } catch { $ok = $false } }
                $isLog = $f.Name.StartsWith("frames-", [StringComparison]::Ordinal)
                # The window's frame log is still being written for the current hour: send a copy, delete it only when done.
                if ($isLog -and $ok -and $f.Name -ceq "frames-$([DateTime]::Now.ToString('yyyyMMdd-HH', [Globalization.CultureInfo]::InvariantCulture)).txt") { $keepNames += $f.Name }
                if ($ok -and $b.Length -eq $f.Length -and $(if ($isLog) { Test-FrameLog $b } else { Test-Png $b })) { $files[$f.Name] = $b; $total += $b.Length }
                elseif ($keepNames -contains $f.Name) { }   # caught mid-write: next time
                else { $bad++; Remove-Item -LiteralPath $f.FullName -Force -ErrorAction SilentlyContinue }
            }
        }
        $head = "SHOTS $($files.Count) LEFT $left DROPPED $bad`nARMED $(if ($jf.arm) { 'until ' + $until.ToString('o') } else { 'no' })`n"
        Publish $jf.id $head $(if ($files.Count) { $files } else { $null }) ""
        foreach ($nm in $files.Keys) { if ($keepNames -notcontains $nm) { Remove-Item -LiteralPath (Join-Path $ShotDir $nm) -Force -ErrorAction SilentlyContinue } }
    } finally { $script:Job = $null }
}

# Pushes one result (its text body and files) as a signed commit; retried 4 times. A result already in the
# repo is left alone (Dec 16, audit W15: a push that landed but reported a failure was retried as "already
# exists" and the job looked lost). Nothing in the repo is ever replaced.
function Push-Result([string]$id, [string]$body, $files) {
    $sign = @("-c", "gpg.format=ssh", "-c", "gpg.ssh.program=C:/Windows/System32/OpenSSH/ssh-keygen.exe",
              "-c", "user.signingkey=$State\secrets\results_ed25519", "-c", "user.name=LabelRescue runner", "-c", "user.email=runner@localhost")
    $tmp = "$State\jobs\blob.tmp"; $idx = "$State\jobs\results.index"
    for ($i = 1; $i -le 4; $i++) {
        $r = Sync "results" "$Owner/labelrescue-results.git"
        $parent = (G @("-C", $r, "rev-parse", "refs/heads/main")) | Select-Object -First 1
        foreach ($p in "results/$id.txt", "results/$id") {
            Git-Run @("-C", $r, "cat-file", "-e", "${parent}:$p") | Out-Null
            if (-not $script:GitExit) { Log "results/$id is already published"; return }
        }
        $env:GIT_INDEX_FILE = $idx
        try {
            if (Test-Path $idx) { Remove-Item $idx -Force }
            G @("-C", $r, "read-tree", $parent) | Out-Null
            $add = [ordered]@{ "results/$id.txt" = [Text.Encoding]::ASCII.GetBytes($body + "`n") }
            if ($files) { foreach ($nm in $files.Keys) { $add["results/$id/$nm"] = $files[$nm] } }
            foreach ($path in $add.Keys) {
                [IO.File]::WriteAllBytes($tmp, $add[$path])
                $h = (G @("-C", $r, "hash-object", "-w", "--no-filters", $tmp)) | Select-Object -First 1
                G @("-C", $r, "update-index", "--add", "--cacheinfo", "100644,$h,$path") | Out-Null
            }
            $tree = (G @("-C", $r, "write-tree")) | Select-Object -First 1
        } finally { Remove-Item Env:\GIT_INDEX_FILE; Remove-Item $tmp, $idx -Force -ErrorAction SilentlyContinue }
        $commit = (G (@("-C", $r) + $sign + @("commit-tree", "-S", $tree, "-p", $parent, "-m", "result $id"))) | Select-Object -First 1
        Git-Run @("-C", $r, "push", "origin", "${commit}:refs/heads/main") | Out-Null
        if (-not $script:GitExit) { return }
        Start-Sleep (15 * $i)
    }
    throw "results push failed"
}

# Audit W1 (Dec 16): a result that could not be pushed (network, GitHub) is kept in $State\results\<id>\result.txt;
# whenever the runner is idle it pushes the ones the repo lacks (last 3 days). Also: a job taken (done.txt)
# whose box never produced a result (Helper restarted mid-job, Publish failed before the local copy) is
# reported FAILED, so no job can vanish without a trace.
function Republish-Pending {
    $r = Sync "results" "$Owner/labelrescue-results.git"
    $have = @(Git-Run @("-C", $r, "ls-tree", "--name-only", "HEAD", "results/"))
    $cut = (Get-Date).AddDays(-3)
    foreach ($d in @(Get-ChildItem "$State\results" -Directory -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -gt $cut })) {
        $id = $d.Name
        if ($id -cnotmatch '^[a-z0-9-]{1,40}$' -or $have -ccontains "results/$id.txt") { continue }
        $rt = Join-Path $d.FullName "result.txt"
        if (-not (Test-Path $rt)) { continue }
        try {
            $body = ([IO.File]::ReadAllText($rt, [Text.Encoding]::ASCII) -replace "`r", "").TrimEnd("`n")
            if ($body -cnotlike "JOB $id`n*" -and $body -cne "JOB $id") { throw "result.txt names another job" }
            $files = [ordered]@{}
            foreach ($f in @(Get-ChildItem $d.FullName -File | Where-Object { $_.Name -cne "result.txt" })) {
                if ($f.Name -cnotmatch '^[A-Za-z0-9_.-]{1,64}$' -or $f.Length -gt $MaxFiles) { throw "odd file $($f.Name)" }
                $files[$f.Name] = [IO.File]::ReadAllBytes($f.FullName)
            }
            if (-not $files.Count) { $files = $null }
            Push-Result $id $body $files
            Log "result $id published late (kept on this PC since $($d.LastWriteTime.ToString('s')))"
        } catch { Log "late publish of ${id}: $($_.Exception.Message -replace '[^\x20-\x7E]', '?')" }
    }
    # Taken jobs of the last two days with no result anywhere: the runner stopped in the middle of them.
    $days = @((Get-Date).ToString('yyyy-MM-dd'), (Get-Date).AddDays(-1).ToString('yyyy-MM-dd'))
    foreach ($l in @(Get-Content $done -ErrorAction SilentlyContinue)) {
        $w = $l -split ' '
        if ($w.Count -lt 2 -or $days -cnotcontains $w[0] -or ($w.Count -ge 3 -and $w[2] -ceq "refused")) { continue }
        $id = $w[1]
        if ($id -cnotmatch '^[a-z0-9-]{1,40}$' -or $have -ccontains "results/$id.txt" -or (Test-Path "$State\results\$id\result.txt")) { continue }
        if ($script:Job -and $script:Job.id -ceq $id) { continue }
        Log "job $id was taken but has no result: reporting it FAILED"
        try { Publish $id "FAILED runner restarted during the job (no result was produced)" $null "" } catch { Log "lost job ${id}: $($_.Exception.Message)" }
    }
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

# --- Main loop: one job at a time, max $DailyLimit a day (a runaway guard; owner raised it from 6, Dec 6), each id once ---
$DailyLimit = 50
$script:AuditOk = $false   # true only right after a passing audit with nothing run since
$script:AuditAt = [DateTime]::MinValue
$script:WslHangs = 0   # box starts in a row where WSL stopped answering (1: held until a repair passes)
$script:CleanFails = 0; $script:CleanTry = [DateTime]::MinValue   # failed box clean-ups in a row, last try
$script:RepairFails = 0; $script:BoxBroke = $false; $script:LastRecover = ""   # self-repair (DESIGN.md v12)
# Not $script:Waiting: PowerShell names ignore case, so that would be the loop's own $waiting list (Dec 16 bug).
$script:WaitingCount = 0; $script:IdleStatusAt = [DateTime]::MinValue
# Order of waiting jobs: small kinds first (photo-test with scale < 1 counts as small).
$Size = @{ "core-test" = 0; "phone-like" = 1; "real-regions" = 3; "photo-test" = 4; "bench" = 5; "digits-cv" = 6; "train-regions-real" = 6; "train" = 7 }
$done = "$State\jobs\done.txt"; if (-not (Test-Path $done)) { New-Item $done | Out-Null }
Log "helper started"
# Results kept on this PC that never reached the repo, and jobs taken with no result at all (audit W1).
try { Republish-Pending } catch { Log "start sweep: $($_.Exception.Message)" }
try { Publish-Status "runner started" } catch { }
# The PC stays awake the whole time the helper runs (owner, Dec 11: a sleeping PC kills a job and
# misses new ones; was: only during jobs + 10 minutes). Only the system-required flag: the screen
# may still turn off. Windows drops the flag by itself when this process ends (task disabled or
# stopped), so no global power setting is changed. Lid close / power button still sleep the PC.
Add-Type -Namespace LR -Name Power -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint f);'
function Keep-Awake([bool]$busy) {
    [void][LR.Power]::SetThreadExecutionState([uint32]0x80000001)   # ES_CONTINUOUS | ES_SYSTEM_REQUIRED, renewed every loop
}
while ($true) {
    try { Keep-Awake $false } catch { }
    try {
        $jr = Sync "jobs" "$Owner/labelrescue-jobs.git"
        $day = (Get-Date).ToString('yyyy-MM-dd')
        # Only started jobs count against the daily limit; "refused" lines (commit rejected before any box
        # ran) only mark their ids as taken (Dec 16: 176 pre-reinstall jobs each burned a slot, one per loop).
        $today = @(Get-Content $done | Where-Object { $_ -like "$day *" -and $_ -notlike "* refused" }).Count
        $script:Today = $today; Status "Waiting for jobs"
        $names = Git-Run @("-C", $jr, "ls-tree", "--name-only", "HEAD", "jobs/")
        # Waiting jobs, small kinds first (owner, Dec 6), then by id (submit order).
        $taken = @{}; foreach ($l in Get-Content $done) { $taken[($l -split ' ')[1]] = 1 }
        $waiting = @(); $pings = @(); $quick = @()
        foreach ($f in $names) {
            if ($f -cnotmatch '^jobs/[a-z0-9-]{1,40}\.json\z') { continue }
            $id = [IO.Path]::GetFileNameWithoutExtension($f)
            if ($taken.ContainsKey($id)) { continue }
            try {
                $jf = Read-Job (Read-GitBlob $jr "HEAD:$f" 4096)
                if ($jf.id -cne $id) { throw "id doesn't match file name" }
            } catch {
                $why = $_.Exception.Message -replace '[^\x20-\x7E]', '?'
                "$day $id refused" | Add-Content $done   # a bad job file spends no daily slot (audit W9)
                Log "job $id refused: $why"; $script:Job = @{ id = $id; kind = "?" }; $script:JobStart = [DateTime]::Now
                Add-JobHistory "FAILED: $why"; try { Publish $id "FAILED $why" $null "" } catch { }
                $script:Job = $null; continue
            }
            if ($jf.kind -eq "ping") { $pings += $id; continue }
            if ($jf.kind -eq "shot" -or $jf.kind -eq "layout") { $quick += $jf; continue }
            $w = if ($Size.ContainsKey($jf.kind)) { $Size[$jf.kind] } else { 9 }
            if ($jf.kind -eq "photo-test" -and $jf.scale -lt 1) { $w = 2 }
            $waiting += [pscustomobject]@{ W = $w; Id = $id; Job = $jf }
        }
        $script:WaitingCount = $waiting.Count
        # Idle: every 10 min a signed status (runner health, audit W16) and the late-publish sweep (W1).
        if (-not $waiting.Count -and ([DateTime]::UtcNow - $script:IdleStatusAt).TotalMinutes -ge 10) {
            $script:IdleStatusAt = [DateTime]::UtcNow
            try { Republish-Pending } catch { Log "idle sweep: $($_.Exception.Message)" }
            try { Publish-Status $(if ($script:RepairFails -ge 3) { "held: WSL can't be repaired by itself" } elseif ($script:CleanFails -ge 2 -or $script:WslHangs -ge 1) { "held: repairing by itself" } else { "idle" }) } catch { }
        }
        # Pings: answered at once with the queue state; "ping <id>" in done.txt (not a day line, so
        # pings never count toward the daily limit).
        # Only the newest ping is answered (no flood); older ones are just marked taken. A ping whose
        # answer fails to publish is not retried: the cloud side times out and pings again.
        foreach ($id in $pings) { "ping $id" | Add-Content $done }
        $pings = @($pings | Sort-Object | Select-Object -Last 1)
        foreach ($id in $pings) {
            $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
            $on = (Get-Content "$Flags\enabled.txt" -ErrorAction SilentlyContinue) -eq "enabled"
            $head = "PONG $([DateTime]::Now.ToString('yyyy-MM-dd HH:mm:ss zzz'))`nWAITING $($waiting.Count)`nTODAY $today of $DailyLimit`n" +
                    "ENABLED $(if ($on) { 'yes' } else { 'no' })`nAUDIT $(if ($a.Count) { $a[0] } else { 'none yet' })`n" +
                    $(try { $at = @(Get-Content "$Flags\audit-times.txt" -ErrorAction Stop | Select-Object -First 20); if ($at.Count) { "AUDIT STEPS MS " + (($at | ForEach-Object { $_ -replace '[^\x20-\x7E]', '?' }) -join '; ') + "`n" } } catch { }) +
                    $(if ($script:RepairFails -ge 3) { "BOX deep WSL resets failed $($script:RepairFails) times: the owner must restart the PC`n" }) +
                    $(if ($script:WslHangs -ge 1) { "BOX WSL stopped answering $($script:WslHangs) times: jobs held, repairing by itself`n" }) +
                    $(if ($script:CleanFails -ge 2) { "BOX clean-up or safety audit failed $($script:CleanFails) times: jobs held, repairing by itself (failed repairs $($script:RepairFails))`n" } else { "" }) +
                    ((Runner-Lines | Where-Object { $_ -notlike "TODAY *" -and $_ -notlike "WAITING *" -and $_ -notlike "ENABLED *" -and $_ -notlike "AUDIT *" -and $_ -notlike "RECOVER *" }) -join "`n") + "`n"
            try { Publish $id $head $null ""; Log "ping $id answered" } catch { Log "ping ${id}: $($_.Exception.Message)" }
        }
        # Window pictures and layouts: each answered in submit order (never runs a box).
        foreach ($jf in @($quick | Sort-Object id)) {
            "$($jf.kind) $($jf.id)" | Add-Content $done
            try { Answer-Window $jf; Log "$($jf.kind) $($jf.id) answered" } catch { Log "$($jf.kind) $($jf.id): $($_.Exception.Message)" }
        }
        # Claude's restart asks (cloud/pcjob.py restart: restart/<id> in the jobs repo, "wsl" or "deep"; same
        # trust as a job). Only the newest one under 2 h old runs; the others are just marked taken.
        $asks = @()
        foreach ($f in @(Git-Run @("-C", $jr, "ls-tree", "--name-only", "HEAD", "restart/"))) {
            if ($f -cnotmatch '^restart/([0-9]{8}-[0-9]{6})-[0-9a-f]{6}\z') { continue }
            $rid = $f.Substring(8)
            if ($taken.ContainsKey($rid)) { continue }
            "restart $rid" | Add-Content $done
            $at = [DateTime]::MinValue
            if ([DateTime]::TryParseExact($Matches[1], 'yyyyMMdd-HHmmss', [Globalization.CultureInfo]::InvariantCulture,
                    [Globalization.DateTimeStyles]'AssumeUniversal,AdjustToUniversal', [ref]$at) -and
                ([DateTime]::UtcNow - $at).TotalHours -lt 2) { $asks += $f }
        }
        foreach ($f in @($asks | Sort-Object | Select-Object -Last 1)) {
            $rid = $f.Substring(8)
            $want = ""; try { $want = [Text.Encoding]::ASCII.GetString((Read-GitBlob $jr "HEAD:$f" 64)).Trim() } catch { }
            $script:Job = @{ id = $rid; kind = "restart" }; $script:JobStart = [DateTime]::Now
            if ($want -ceq "wsl" -or $want -ceq "deep") { $ans = if (Repair-Box "asked by Claude" $want) { "OK repaired, clean-up and audit passed" } else { "FAIL repair: $($script:LastRecover)" } }
            else { $ans = "FAIL unknown restart kind" }
            $script:AuditOk = $false; $script:CleanTry = [DateTime]::UtcNow
            try { Publish $rid "RESTART $($want -replace '[^a-z]', '?')`n$ans`n" $null "" } catch { Log "restart ${rid}: $($_.Exception.Message)" }
            $script:Job = $null; Status "Waiting for jobs"
        }
        # No job is taken while held (each would only fail); the jobs stay queued and the pings say why.
        # Held (the clean-up or audit failed twice, or WSL stopped answering twice): the runner repairs itself
        # (WSL service restart, then clean-up + before-job audit, which must pass); retried every 15 min, the
        # later tries with the deep WSL reset. Never a PC restart. Jobs stay queued meanwhile.
        if (($script:CleanFails -ge 2 -or $script:WslHangs -ge 1) -and ([DateTime]::UtcNow - $script:CleanTry).TotalMinutes -ge 15) {
            [void](Repair-Box "clean-up or audit failed $($script:CleanFails) x, WSL hung $($script:WslHangs) x")
            $script:AuditOk = $false; $script:CleanTry = [DateTime]::UtcNow   # after the try: answers pings between retries
        }
        if ($script:RepairFails -ge 3) { Status "Problem: WSL can't be repaired by itself; please restart the PC (jobs stay queued)" }
        elseif ($script:WslHangs -ge 1) { Status "Problem: WSL stopped answering; repairing by itself (jobs stay queued)" }
        elseif ($script:CleanFails -ge 2) { Status "Problem: the box can't be cleaned up or the safety audit fails; repairing by itself (jobs stay queued)" }
        elseif ($waiting.Count -and $today -lt $DailyLimit) {
            try { Keep-Awake $true } catch { }
            $waiting = @($waiting | Sort-Object W, Id)
            # The first waiting job, plus the others of the same commit (up to 12 jobs in one box).
            $c0 = $waiting[0].Job.commit
            $same = @($waiting | Where-Object { $_.Job.commit -ceq $c0 } | Select-Object -First ([Math]::Min(12, $DailyLimit - $today)) | ForEach-Object { $_.Job })
            # At most 12 job-hours per box, so a batch always ends inside BoxRun's 14-hour task limit
            # (review Dec 6); the first job always goes (no kind has more than 12).
            $batch = @(); $hrs = 0
            foreach ($j in $same) { $h = Job-Hours $j; if ($batch.Count -and $hrs + $h -gt 12) { break }; $batch += $j; $hrs += $h }
            $hold = $false
            try {
                Run-Batch $batch {
                    param($j)
                    "$day $($j.id)" | Add-Content $done; $script:today++; $script:Today = $script:today
                }
            } catch {
                $why = $_.Exception.Message -replace '[^\x20-\x7E]', '?'
                Log "batch refused or failed: $why"
                # Jobs of the batch not yet taken stay queued; the first is recorded as failed so a
                # refused commit can't loop.
                $j0 = $batch[0]
                if ($why -like "HOLD:*") {
                    # The PC failed (leftover box, broken WSL, audit): the job stays queued; no new batch until a
                    # clean-up and audit pass (retried every 15 min; review Dec 14: otherwise one job per loop
                    # was marked FAILED until the queue was empty).
                    $hold = $true; $script:CleanFails = [Math]::Max(2, $script:CleanFails + 1)
                }
                elseif ($why -in "commit not on the branch", "commit older than the reviewed one", "no floor commit") {
                    # The commit itself is refused (checked before any job ran): every waiting job of that commit is
                    # refused at once, and none of them spends a daily slot (Dec 16: 176 stale jobs, one refusal per
                    # loop, spent the whole day's limit before the real queue was reached).
                    $takenNow = @{}; foreach ($l in Get-Content $done) { $takenNow[($l -split ' ')[1]] = 1 }
                    foreach ($w in @($waiting | Where-Object { $_.Job.commit -ceq $j0.commit })) {
                        $jr0 = $w.Job
                        if ($takenNow.ContainsKey($jr0.id)) { continue }
                        "$day $($jr0.id) refused" | Add-Content $done
                        $script:Job = $jr0; $script:JobStart = [DateTime]::Now; Add-JobHistory "FAILED: $why"
                        try { Publish $jr0.id "FAILED $why" $null "" } catch { Log "publish for refused $($jr0.id): $($_.Exception.Message)" }
                    }
                }
                elseif (-not (@(Get-Content $done | Where-Object { ($_ -split ' ')[1] -ceq $j0.id }).Count)) {
                    "$day $($j0.id)" | Add-Content $done
                    $script:Job = $j0; $script:JobStart = [DateTime]::Now; Add-JobHistory "FAILED: $why"
                    try { Publish $j0.id "FAILED $why" $null "" } catch { Log "publish for failed $($j0.id): $($_.Exception.Message)" }
                }
            }
            finally {
                # Clean the box with LRBox's own token, then the between-jobs audit (kills leftovers).
                Status "Cleaning up + safety audit"
                # A box that failed or was stopped: restart WSL first (it also ends LRBox's processes), so the next
                # box doesn't meet a half-broken WSL (Dec 15: WSAETIMEDOUT after a stop, then every box failed).
                if ($script:BoxBroke -or $hold) { $script:BoxBroke = $false; Status "Restarting WSL after a failed or stopped box"; [void](Invoke-Recover "wsl") }
                try { Clean-Box; if (-not $hold) { $script:AuditOk = $true; $script:AuditAt = [DateTime]::UtcNow; $script:CleanFails = 0 } }
                catch { $script:AuditOk = $false; $script:CleanFails++; Log "after the box: $($_.Exception.Message)" }
                $script:Job = $null; Status "Waiting for jobs"
                try { Keep-Awake $true } catch { }
            }
            continue
        }
    } catch { Log "loop: $($_.Exception.Message)"; $script:Job = $null; Status "Problem: $($_.Exception.Message)" }
    Start-Sleep 30
}
