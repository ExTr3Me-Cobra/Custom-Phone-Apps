# Automatic test of the PC runner's Windows scripts on a GitHub Windows machine (Windows PowerShell
# 5.1, run as administrator). No WSL there, so everything else is tested: the probe (forcing the
# stored-password task way the owner's Windows 11 Home needs), the installer twice (fresh and
# reinstall) in -CiTest mode, the runner accounts doing their real work through their real tasks
# (ci-helper.ps1 / ci-boxrun.ps1), the audit, and the uninstaller twice. Exit 1 if any check fails.
param([Parameter(Mandatory = $true)][string]$Sha)
$ErrorActionPreference = "Stop"
$PSDefaultParameterValues = @{ "*:ErrorAction" = "Stop" }
$W = (Resolve-Path "$PSScriptRoot\..\windows").Path
$Install = "C:\Program Files\LabelRescueRunner"; $State = "C:\LabelRescueRunner"; $Flags = "C:\ProgramData\LabelRescueRunner"
$Files = "Install-Runner.ps1", "Helper.ps1", "BoxRun.ps1", "BoxReset.ps1", "Audit.ps1", "Recover.ps1", "Update-Wsl.ps1", "askpass.sh", "Dashboard.ps1", "LabelRescue.ico"
$DashStart = "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\Label Rescue Runner.lnk"; $DashDesk = "$env:PUBLIC\Desktop\Label Rescue Runner.lnk"
$DashBoot = "$env:ProgramData\Microsoft\Windows\Start Menu\Programs\StartUp\Label Rescue Runner.lnk"
$script:failed = @()
function Check($name, $ok, $detail = "") {
    if ($ok) { Write-Host "PASS  $name" -ForegroundColor Green } else { Write-Host "FAIL  $name $detail" -ForegroundColor Red; $script:failed += $name }
}
function Invoke-PS([string[]]$a) { & powershell.exe -NoProfile -ExecutionPolicy Bypass @a | Out-Host; $LASTEXITCODE }   # output shown, only the exit code returned
function Section($m) { Write-Host ""; Write-Host "===== $m" -ForegroundColor Cyan }
function Wait-Task($path, $name, $sec) {
    $end = (Get-Date).AddSeconds($sec); Start-Sleep 3
    while ((Get-Date) -lt $end -and (Get-ScheduledTask -TaskPath $path -TaskName $name).State -eq "Running") { Start-Sleep 3 }
}
function Gone {
    $left = @()
    foreach ($u in "LRHelper", "LRBox", "LRProbe") { if (Get-LocalUser $u -ErrorAction SilentlyContinue) { $left += "account $u" } }
    foreach ($p in "\LabelRescue\", "\LRProbe\") { if (Get-ScheduledTask -TaskPath $p -ErrorAction SilentlyContinue) { $left += "tasks $p" } }
    if (Test-Path "HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Schedule\TaskCache\Tree\LRBoxPlanted") { $left += "the box's planted task" }
    if (@(Get-NetFirewallRule -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like "LabelRescue *" -or $_.DisplayName -like "LRProbe *" }).Count) { $left += "firewall rules" }
    foreach ($d in $Install, $State, $Flags, "C:\ProgramData\LRProbe", $DashStart, $DashDesk, $DashBoot) { if (Test-Path $d) { $left += $d } }
    # A profile Windows keeps loaded goes at the next restart: it must have its one-time cleanup task.
    foreach ($p in @(Get-CimInstance Win32_UserProfile | Where-Object { (Split-Path $_.LocalPath -Leaf) -match '^LR(Box|Helper|Probe)' })) {
        if (-not (Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName "Profile-$($p.SID)" -ErrorAction SilentlyContinue)) { $left += "profile $($p.LocalPath) without restart cleanup" }
    }
    foreach ($h in "LRBoxAudit", "LRBoxAuditC", "LRProbeHive", "LRProbeHiveC") { if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $h) { $left += "HKU\$h" } }
    $left
}

# Why an account's profile stays loaded (only reported; Sysinternals Handle when the workflow fetched it).
function Who-Holds($user) {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try {
        $u = Get-LocalUser $user -ErrorAction SilentlyContinue; if (-not $u) { return }
        $sid = $u.SID.Value; Write-Host "-- what holds $user's profile ($sid)" -ForegroundColor Yellow
        Get-CimInstance Win32_UserProfile -ErrorAction Continue | Where-Object SID -eq $sid | ForEach-Object { Write-Host "  profile $($_.LocalPath) Loaded=$($_.Loaded) RefCount=$($_.RefCount)" }
        Write-Host "  HKU: $(([Microsoft.Win32.Registry]::Users.GetSubKeyNames() | Where-Object { $_ -like "$sid*" }) -join ', ')"
        Get-CimInstance Win32_Process -ErrorAction Continue | ForEach-Object {
            $o = Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue
            if ($o -and $o.Sid -eq $sid) { Write-Host "  process $($_.Name) $($_.ProcessId) parent $($_.ParentProcessId)" }
        }
        Get-CimInstance Win32_LoggedOnUser -ErrorAction Continue | Where-Object { $_.Antecedent.Name -eq $user } | ForEach-Object { Write-Host "  logon session $($_.Dependent.LogonId)" }
        if ($env:HANDLE_EXE -and (Test-Path $env:HANDLE_EXE)) {
            foreach ($q in $sid, "Users\$user", "\${user}:") { & $env:HANDLE_EXE -accepteula -nobanner -a $q 2>&1 | Select-Object -First 40 | ForEach-Object { Write-Host "  handle [$q]: $_" } }
        }
        foreach ($h in "${sid}_Classes", $sid) { if ([Microsoft.Win32.Registry]::Users.GetSubKeyNames() -contains $h) { Write-Host "  reg unload HKU\${h}: $((& reg.exe unload "HKU\$h" 2>&1 | ForEach-Object { "$_" }) -join ' ') (exit $LASTEXITCODE)" } }
    } catch { Write-Host "  (diagnostics error: $($_.Exception.Message))" } finally { $ErrorActionPreference = $old }
}

Section "Machine"
# Every runner script must parse (Helper.ps1 itself is swapped for ci-helper.ps1 below, so this is its check).
foreach ($f in $Files | Where-Object { $_ -like "*.ps1" }) {
    $errs = $null; [void][Management.Automation.Language.Parser]::ParseFile("$W\$f", [ref]$null, [ref]$errs)
    Check "$f parses" (-not $errs.Count) (($errs | ForEach-Object { "line $($_.Extent.StartLineNumber): $($_.Message)" }) -join '; ')
}
# No runner function may share a name with a built-in command or alias: PowerShell runs the alias
# instead (Dec 6: a "History" function ran Get-History).
foreach ($f in $Files | Where-Object { $_ -like "*.ps1" }) {
    $ast = [Management.Automation.Language.Parser]::ParseFile("$W\$f", [ref]$null, [ref]$null)
    $names = @($ast.FindAll({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] }, $true) | ForEach-Object { $_.Name })
    $clash = @($names | Where-Object { Get-Alias $_ -ErrorAction SilentlyContinue })
    Check "$f function names don't clash with aliases" (-not $clash.Count) ($clash -join ', ')
}
# Outside functions, a plain $x IS $script:X (names ignore case). Dec 16: $script:Waiting (a count) overwrote
# the main loop's $waiting list, and the loop threw "property 'Count' cannot be found" every pass. So no
# top-level variable may share a name with a $script: variable, except ones that are deliberately the same.
$sameOnPurpose = @("today")   # Helper: the loop's $today is the daily count published as $script:Today
foreach ($f in $Files | Where-Object { $_ -like "*.ps1" }) {
    $ast = [Management.Automation.Language.Parser]::ParseFile("$W\$f", [ref]$null, [ref]$null)
    $vars = @($ast.FindAll({ param($n) $n -is [Management.Automation.Language.VariableExpressionAst] }, $true))
    $scriptNames = @($vars | Where-Object { $_.VariablePath.IsScript } | ForEach-Object { ($_.VariablePath.UserPath -replace '^(?i)script:', '').ToLowerInvariant() } | Sort-Object -Unique)
    $hits = @()
    foreach ($v in $vars) {
        if (-not $v.VariablePath.IsUnqualified) { continue }
        $n = $v.VariablePath.UserPath.ToLowerInvariant()
        if ($scriptNames -notcontains $n -or $sameOnPurpose -contains $n) { continue }
        $p = $v.Parent; $inFn = $false
        while ($p) { if ($p -is [Management.Automation.Language.FunctionDefinitionAst]) { $inFn = $true; break }; $p = $p.Parent }
        if (-not $inFn) { $hits += "line $($v.Extent.StartLineNumber): `$$($v.VariablePath.UserPath)" }
    }
    Check "$f top-level variables don't clash with script: variables" (-not $hits.Count) (($hits | Select-Object -Unique) -join '; ')
}
# The C# parts (Add-Type) of every runner script compile (the parse check above can't see inside them),
# in a separate PowerShell so the CI's own types don't clash.
foreach ($f in $Files | Where-Object { $_ -like "*.ps1" }) {
    $ast = [Management.Automation.Language.Parser]::ParseFile("$W\$f", [ref]$null, [ref]$null)
    $i = 0
    foreach ($c in @($ast.FindAll({ param($n) $n -is [Management.Automation.Language.CommandAst] -and $n.GetCommandName() -eq "Add-Type" }, $true))) {
        # Only the plain "Add-Type @"...C#..."@" form (the others name assemblies or members).
        if ($c.CommandElements.Count -ne 2) { continue }
        $el = $c.CommandElements[1]
        if (-not ($el -is [Management.Automation.Language.StringConstantExpressionAst] -or $el -is [Management.Automation.Language.ExpandableStringExpressionAst])) { continue }
        $i++; $src = Join-Path $env:TEMP "lr-addtype-$f-$i.cs"; [IO.File]::WriteAllText($src, $el.Value)
        $rc = Invoke-PS @("-Command", "try { Add-Type -TypeDefinition ([IO.File]::ReadAllText('$src')) -ErrorAction Stop; exit 0 } catch { Write-Host `$_.Exception.Message; exit 1 }")
        Check "$f C# block $i compiles" ($rc -eq 0)
    }
}
# The live view's file swap replaces an existing file (Dec 6: File.Replace froze the live view on its first message).
$bt = $null
foreach ($c in @(([Management.Automation.Language.Parser]::ParseFile("$W\BoxRun.ps1", [ref]$null, [ref]$null)).FindAll({ param($n) $n -is [Management.Automation.Language.ExpandableStringExpressionAst] -or $n -is [Management.Automation.Language.StringConstantExpressionAst] }, $true))) { if ($c.Value -match 'class LiveMove') { $bt = $c.Value } }
if ($bt) {
    $d = Join-Path $env:TEMP "lr-live-swap"; New-Item -ItemType Directory -Force $d | Out-Null
    $src = Join-Path $env:TEMP "lr-livemove.cs"; [IO.File]::WriteAllText($src, $bt)
    $rc = Invoke-PS @("-Command", "Add-Type -TypeDefinition ([IO.File]::ReadAllText('$src')); [IO.File]::WriteAllText('$d\.a','one'); `$a=[LiveMove]::Swap('$d\.a','$d\live.txt'); [IO.File]::WriteAllText('$d\.a','two'); `$b=[LiveMove]::Swap('$d\.a','$d\live.txt'); if (`$a -and `$b -and [IO.File]::ReadAllText('$d\live.txt') -eq 'two' -and -not (Test-Path '$d\.a')) { exit 0 } else { exit 1 }")
    Check "live view file swap replaces the old copy" ($rc -eq 0)
} else { Check "live view file swap present in BoxRun.ps1" $false }
# The CPU ring's reading (Dashboard Read-Vm): a busy process, read the ways the ring can read it.
$busy = Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoProfile", "-Command", "`$e=[DateTime]::Now.AddSeconds(25); while([DateTime]::Now -lt `$e){}") -PassThru -WindowStyle Hidden
Start-Sleep 2
$pcPct = -1; $wmiPct = -1
try {
    $inst = @(([Diagnostics.PerformanceCounterCategory]::new("Process")).GetInstanceNames() | Where-Object {
        try { (New-Object Diagnostics.PerformanceCounter("Process", "ID Process", $_, $true)).RawValue -eq $busy.Id } catch { $false } })
    if ($inst.Count) {
        $pc = New-Object Diagnostics.PerformanceCounter("Process", "% Processor Time", $inst[0], $true)
        [void]$pc.NextValue(); Start-Sleep 3; $pcPct = $pc.NextValue()
    }
} catch { "performance counter error: $($_.Exception.Message)" }
try {
    $q = { @(Get-CimInstance Win32_PerfRawData_PerfProc_Process -Filter "IDProcess = $($busy.Id)") }
    $r1 = & $q; Start-Sleep 3; $r2 = & $q
    if ($r1.Count -and $r2.Count) { $wmiPct = 100 * ([double]$r2[0].PercentProcessorTime - [double]$r1[0].PercentProcessorTime) / ([double]$r2[0].Timestamp_Sys100NS - [double]$r1[0].Timestamp_Sys100NS) }
} catch { "WMI performance data error: $($_.Exception.Message)" }
try { Stop-Process -Id $busy.Id -Force } catch { }
"CPU ring readings of a busy process (% of one thread): performance counter {0:0}, WMI {1:0} (-1 = not available)" -f $pcPct, $wmiPct
Check "CPU ring reading sees a busy process" ($pcPct -gt 30 -or $wmiPct -gt 30) ("counter {0:0}%, WMI {1:0}%" -f $pcPct, $wmiPct)
$os = Get-CimInstance Win32_OperatingSystem
Write-Host "$($os.Caption) $($os.BuildNumber); PowerShell $($PSVersionTable.PSVersion)"
Write-Host "ssh-keygen: $(Test-Path C:\Windows\System32\OpenSSH\ssh-keygen.exe); git: $(Test-Path 'C:\Program Files\Git\cmd\git.exe'); WSL: $(Test-Path 'C:\Program Files\WSL\wsl.exe')"
Write-Host "Firewall: $((Get-NetFirewallProfile | ForEach-Object { "$($_.Name)=$($_.Enabled)" }) -join ' ')"
Set-NetFirewallProfile -All -Enabled True        # the runner needs it on (it refuses otherwise)
$HvId = "{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}"
$hvCmd = [bool](Get-Command New-NetFirewallHyperVVMSetting -ErrorAction SilentlyContinue)
$hvAtStart = $hvCmd -and @(Get-NetFirewallHyperVVMSetting -Name $HvId -ErrorAction SilentlyContinue).Count
Write-Host "WSL Hyper-V firewall: cmdlets $hvCmd, setting there at start: $hvAtStart"

Section "Probe (as the owner runs it, minus WSL; stored-password task)"
$rep = Join-Path $env:RUNNER_TEMP "probe.txt"
[void](Invoke-PS @("-File", "$W\Probe-Wsl.ps1", "-Commit", $Sha, "-NoWsl", "-TaskWay", "password", "-ReportFile", $rep))
$r = @(Get-Content $rep)
Check "probe: background task with stored password" ($r -match '^background task, password \(PowerShell\): ok')
Check "probe: git signing as the account" ((Get-Content $rep -Raw) -match 'box: git-sign ok')
Check "probe: ssh-keygen signing as the account" ((Get-Content $rep -Raw) -match 'box: sign exit=0 sig=True')
Check "probe: registry reported" ($r -match '^registry of a fresh account: ')
Check "probe: RESULT PASS" ($r -match '^RESULT: PASS')
Check "probe: cleaned up" ($r -match '^Cleanup done')
Check "probe: nothing left" (-not @(Gone).Count) (@(Gone) -join '; ')
Who-Holds "LRProbe"

Section "Probe again (a second run on the same PC)"
[void](Invoke-PS @("-File", "$W\Probe-Wsl.ps1", "-Commit", $Sha, "-NoWsl", "-TaskWay", "password", "-ReportFile", $rep))
$r = @(Get-Content $rep)
Check "probe 2: RESULT PASS" ($r -match '^RESULT: PASS')
Check "probe 2: cleaned up" ($r -match '^Cleanup done')
Who-Holds "LRProbe"

function Put-Files {
    # As get-installer.ps1 does: admin-only folder, files written into it.
    New-Item -ItemType Directory -Force $Install | Out-Null
    icacls $Install /setowner "*S-1-5-32-544" | Out-Null
    icacls $Install /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" | Out-Null
    foreach ($f in $Files) { [IO.File]::WriteAllBytes((Join-Path $Install $f), [IO.File]::ReadAllBytes("$W\$f")) }
}
foreach ($round in 1, 2) {
    Section "Install, round $round ($(if ($round -eq 1) { 'fresh' } else { 'reinstall over the first' }))"
    Put-Files
    $e = Invoke-PS @("-File", "$Install\Install-Runner.ps1", "-Commit", $Sha, "-CiTest")
    Check "install $round finished" ($e -eq 0) "exit $e"
    if ($e) { break }
    # The real Helper's git sync (the accounts test below swaps Helper.ps1 out): its functions, taken
    # from the file itself, mirror the public repo into the runner's state folder next to its own
    # jobs/results folders (Dec 6: a mirror named like those folders could never be made).
    $ast = [Management.Automation.Language.Parser]::ParseFile("$W\Helper.ps1", [ref]$null, [ref]$null)
    $defs = ($ast.FindAll({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -in "Log", "Git-Run", "G", "Sync" }, $false) | ForEach-Object { $_.Extent.Text }) -join "`n"
    $vars = ($ast.EndBlock.Statements | Where-Object { $_.Extent.Text -match '^\$(State|Git|GitSafe|Log) ' -or $_.Extent.Text -match '^\$GitSafe = ' } | ForEach-Object { $_.Extent.Text }) -join "`n"
    $syncPs = Join-Path $env:RUNNER_TEMP "sync-test.ps1"
    Set-Content $syncPs ($vars + "`n" + '$script:GitErr = ""' + "`n" + $defs + "`n" + 'try { $d = Sync "mirror" "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps.git"; "SYNC $d"; [void](Sync "mirror" "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps.git"); "SYNC2 ok" } catch { "SYNCFAIL $($_.Exception.Message)" }') -Encoding ASCII
    $sy = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $syncPs 2>&1 | ForEach-Object { "$_" })
    Write-Host "helper sync: $($sy -join ' | ')"
    Check "helper's git sync works (clone, then fetch)" (($sy -contains "SYNC $State\git\mirror") -and ($sy -contains "SYNC2 ok") -and (Test-Path "$State\git\mirror\HEAD")) ($sy -join ' | ')
    Check "runner's own jobs folder untouched" (Test-Path "$State\jobs\selftest.txt")
    # Window pictures and layouts (Dec 20): the Helper's job reader takes the new keys, and only a real,
    # whole PNG leaves the PC (the shots folder is writable by the owner's account).
    $defs3 = ($ast.FindAll({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -in "Read-Job", "Test-Png", "Test-FrameLog" }, $false) | ForEach-Object { $_.Extent.Text }) -join "`n"
    $vars3 = ($ast.EndBlock.Statements | Where-Object { $_.Extent.Text -match '^\$(NoDevice|ModelFiles|Kinds|Tests|PhotoTest|LayoutRx) = ' -or $_.Extent.Text -like 'Add-Type -Namespace LR -Name Crc*' } | ForEach-Object { $_.Extent.Text }) -join "`n"
    $pngPs = Join-Path $env:RUNNER_TEMP "png-test.ps1"
    Set-Content $pngPs ('$ErrorActionPreference = "Stop"; Set-StrictMode -Version 3; Add-Type -AssemblyName System.Drawing' + "`n" + $vars3 + "`n" + $defs3 + "`n" + @'
$bmp = New-Object Drawing.Bitmap 40, 30; $ms = New-Object IO.MemoryStream; $bmp.Save($ms, [Drawing.Imaging.ImageFormat]::Png); $b = $ms.ToArray()
"PNG $(Test-Png $b)"
$t = [byte[]]$b.Clone(); $t[40] = $t[40] -bxor 1; "FLIP $(Test-Png $t)"
"CUT $(Test-Png ([byte[]]$b[0..($b.Length - 5)]))"
"TAIL $(Test-Png ([byte[]]($b + [byte[]](1, 2, 3))))"
$c = "0123456789abcdef0123456789abcdef01234567"
$j = Read-Job ([Text.Encoding]::ASCII.GetBytes('{"id":"a-1","kind":"shot","commit":"' + $c + '","arm":30}')); "ARM $($j.arm)"
$j = Read-Job ([Text.Encoding]::ASCII.GetBytes('{"id":"a-2","kind":"layout","commit":"' + $c + '","layout":"theatre|title:10,20,300,40,30;-hint;"}')); "LAY $($j.layout)"
try { [void](Read-Job ([Text.Encoding]::ASCII.GetBytes('{"id":"a-3","kind":"layout","commit":"' + $c + '","layout":"x|a:1,2,3,4;..\\"}'))); "BADLAY taken" } catch { "BADLAY refused" }
"NAME $('shot-20261220-101010-123-theatre_scans.png' -cmatch $Kinds['shot'].files) $('shot-20261220-101010-123-x.png.exe' -cmatch $Kinds['shot'].files)"
$hd = "time|scene|frames|gap_max_ms|gaps_over_25|over_50|over_100|draw_avg_ms|draw_max_ms|cpu_pct|window_cpu_pct"
$good = "$hd`n14:02:05|theatre_scans|61|33.1|2|0|0|4.2|9.8|97|3.1`n14:02:06|idle|60|17.0|0|0|0|3.0|5.5||`n"
"LOG $(Test-FrameLog ([Text.Encoding]::ASCII.GetBytes($good))) $(Test-FrameLog ([Text.Encoding]::ASCII.GetBytes($good + "9261 2900 John Smith`n"))) $(Test-FrameLog ([Text.Encoding]::ASCII.GetBytes("x$good"))) $('frames-20261221-14.txt' -cmatch $Kinds['shot'].files) $('frames-20261221-14.txt.exe' -cmatch $Kinds['shot'].files)"
'@) -Encoding ASCII
    $pn = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $pngPs 2>&1 | ForEach-Object { "$_" })
    Write-Host "window pictures: $($pn -join ' | ')"
    Check "shot PNG check: whole PNG passes, flipped / cut / padded refused" (($pn -contains "PNG True") -and ($pn -contains "FLIP False") -and ($pn -contains "CUT False") -and ($pn -contains "TAIL False")) ($pn -join ' | ')
    Check "shot and layout jobs read; bad layout refused; shot names; frame log check" (($pn -contains "ARM 30") -and ($pn -contains "LAY theatre|title:10,20,300,40,30;-hint;") -and ($pn -contains "BADLAY refused") -and ($pn -contains "NAME True False") -and ($pn -contains "LOG True False False True False")) ($pn -join ' | ')
    # The live status publish (Dec 15: it threw under strict mode and failed every job): up to the push it must
    # work (signed with the installed key); the push itself fails (public repo, no key) and is only logged.
    # Written here, run by ci-helper.ps1 as LRHelper (only that account may sign with the key), checked below.
    $defs2 = ($ast.FindAll({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -in "Log", "Git-Run", "G", "Sync", "Publish-Status", "Runner-Lines" }, $false) | ForEach-Object { $_.Extent.Text }) -join "`n"
    $vars2 = ($ast.EndBlock.Statements | Where-Object { $_.Extent.Text -match '^\$(State|Git|GitSafe|Log|Owner) ' -or $_.Extent.Text -match '^\$GitSafe = ' -or $_.Extent.Text -match '^\$script:(GitErr|StatusFailJob) = ' } | ForEach-Object { $_.Extent.Text }) -join "`n"
    $stPs = "$State\jobs\status-test.ps1"
    Set-Content $stPs ('$ErrorActionPreference = "Stop"; Set-StrictMode -Version 3; $env:GIT_TERMINAL_PROMPT = "0"' + "`n" + $vars2 + "`n" + '$Log = "' + $State + '\jobs\status-test.log"' + "`n" + $defs2 + "`n" + @'
[void](Sync "results" "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps.git")
$script:Job = [pscustomobject]@{ id = "ci-1"; kind = "photo-test"; test = "ReportCardAllOnTest" }; $script:JobStart = [DateTime]::Now
$script:BoxStatus = ""; $script:BoxStatusAt = $null
try { Publish-Status "running"; $script:BoxStatus = "line 1`nline 2"; $script:BoxStatusAt = [DateTime]::UtcNow; Publish-Status "running"; Publish-Status "done" $true; Remove-Variable -Scope Script StatusFailJob, GitErr; Publish-Status "running"; "STATUS NO THROW" } catch { "STATUS THREW $($_.Exception.Message)" }
Get-Content $Log | ForEach-Object { "LOG $_" }
'@) -Encoding ASCII
    Remove-Item "$State\git" -Recurse -Force -ErrorAction SilentlyContinue
    Check "dashboard shortcuts made" ((Test-Path $DashStart) -and (Test-Path $DashDesk) -and (Test-Path $DashBoot))
    Check "shortcuts use the app's icon" (((New-Object -ComObject WScript.Shell).CreateShortcut($DashDesk).IconLocation -like "*LabelRescue.ico,0") -and (Test-Path "$Install\LabelRescue.ico"))
    Check "sign-in shortcut opens the window minimized" ((New-Object -ComObject WScript.Shell).CreateShortcut($DashBoot).Arguments -like "*Dashboard.ps1`" -Minimized")
    # The window's logic on a made-up running job (the real Helper isn't run in this test).
    [IO.File]::WriteAllLines("$State\status\status.txt", [string[]]@("STATE job", "STAGE In the box", "STAGESTART $((Get-Date).ToString('o'))",
        "TODAY 2", "LIMIT 6", "ENABLED yes", "AUDIT PASS", "AUDITTIME $((Get-Date).ToUniversalTime().ToString('o'))", "UPDATED $((Get-Date).ToString('o'))",
        "JOB ci-1", "KIND core-test", "JOBSTART $((Get-Date).AddMinutes(-3).ToString('o'))"))
    [IO.File]::WriteAllLines("$State\status\history.txt", [string[]]@("$((Get-Date).AddHours(-2).ToString('o'))|$((Get-Date).AddHours(-2).AddMinutes(6).ToString('o'))|ci-0|core-test|done: BUILD SUCCESSFUL"))
    [IO.File]::WriteAllLines("$State\status\log.txt", [string[]]@("line 1", "line 2"))
    Set-Content "$State\jobs\selftest.txt" "SEAL OK" -Encoding ASCII
    $dash = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -STA -File "$Install\Dashboard.ps1" -Check 2>&1 | ForEach-Object { "$_" })
    Write-Host "dashboard: $($dash -join ' | ')"
    Check "dashboard shows the running job" (($dash -contains "TITLE Running: Code check (for bugs)") -and ($dash -contains "STAGE Running the job in the sealed box") -and ($dash -contains "JOBS 1") -and ($dash -contains "LOG 2"))
    Check "dashboard shows the checks" (@($dash | Where-Object { $_ -like "CHECKS Runner: on*Safety audit: OK*Jobs left today: 4 of 6" }).Count -eq 1)
    # Pictures of both views (Classic, Animated) on three made-up live jobs; uploaded as a CI artifact.
    $shots = Join-Path $(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP }) "shots"; New-Item -ItemType Directory -Force $shots | Out-Null
    $liveDir = "$State\status\live"; New-Item -ItemType Directory -Force $liveDir | Out-Null
    $ppm = [byte[]]([Text.Encoding]::ASCII.GetBytes("P6`n8 8`n255`n") + [byte[]](1..192 | ForEach-Object { ($_ * 37) % 256 }))
    # A made-up label for the Label Theatre (240x320 grey): a barcode band, then a row of 22 digit blocks.
    $lw0 = 240; $lh0 = 320; $lab = New-Object byte[] ($lw0 * $lh0)
    for ($yy = 0; $yy -lt $lh0; $yy++) { for ($xx = 0; $xx -lt $lw0; $xx++) {
        $v = 225
        if ($yy -ge 120 -and $yy -lt 170 -and $xx -ge 20 -and $xx -lt 220 -and (($xx * 7) % 5) -lt 2) { $v = 30 }
        if ($yy -ge 222 -and $yy -lt 238 -and $xx -ge 20 -and $xx -lt 218 -and (($xx - 20) % 9) -lt 7 -and ((($xx + $yy) % 4) -lt 3)) { $v = 40 }
        if ($yy -ge 20 -and $yy -lt 26 -and $xx -ge 20 -and $xx -lt 150) { $v = 90 }
        $lab[$yy * $lw0 + $xx] = [byte]$v } }
    $labPpm = [byte[]]([Text.Encoding]::ASCII.GetBytes("P5`n$lw0 $lh0`n255`n") + $lab)
    $s2b = New-Object byte[] (120 * 40); for ($i = 0; $i -lt $s2b.Length; $i++) { $s2b[$i] = [byte]$(if ((($i % 120) * 3) % 7 -lt 3) { 20 } else { 235 }) }
    $s2Ppm = [byte[]]([Text.Encoding]::ASCII.GetBytes("P5`n120 40`n255`n") + $s2b)
    # A made-up wall of Digit Crops (480x240 grey, 15x8 blocks) for the training / final-fit views; the box's sys.txt line.
    $ww = 480; $wh = 240; $wb = New-Object byte[] ($ww * $wh)
    for ($i = 0; $i -lt $wb.Length; $i++) { $xx = $i % $ww; $yy = [Math]::Floor($i / $ww); $wb[$i] = [byte]$(if ((($xx % 32) -gt 8 -and ($xx % 32) -lt 22 -and ($yy % 30) -gt 4 -and ($yy % 30) -lt 24) -and ((($xx * 3 + $yy * 5) % 11) -lt 6)) { 30 } else { 230 }) }
    $wallPpm = [byte[]]([Text.Encoding]::ASCII.GetBytes("P5`n$ww $wh`n255`n") + $wb)
    $sysLine = "memory=18.2 of 31.0 GB free (lowest 17.9), stalled on memory 0%, cpu 87%, io 2%; out 1.2 GB; tmp 0.3 GB; top java 5.1G, python3 2.4G, gradle 0.6G; quiet 12 s"
    $thNum = "9400111899223344556677"
    $thEnd = @("end=1", "num=$thNum", "sure=$((0..21 | ForEach-Object { @(100, 99, 97, 72, 100, 45, 98, 99)[$_ % 8] }) -join ',')",
        (0..21 | ForEach-Object { "box.$_=$([int]((20 + 9 * $_) * 10000 / 240)),6875,$([int]((27 + 9 * $_) * 10000 / 240)),7437|$(if ($_ -eq 13) { 1 } else { 0 })|0" }),
        "bar=833,3750,9166,5312", "top=9400111899223344516677|45", "how=digits + barcode", "result=inlist", "rank=2")
    $thStat = @("scans written: 23 of 64; right 18", "running (2): 0102 s1, 0140 s2", "stages: 0102 s1=Step 2: reading barcodes|62; 0140 s2=Looking for the barcode|3", "hung (cut off): none")
    $thHead = @("id=0102 s1", "name=0102 s1", "img=theatre.ppm|240|320|0", "phase=Step 2: reading barcodes", "pct=62", "secs=14", "frames=5")
    $scen = @(
        @{ Name = "theatre-mid"; Kind = "photo-test"; Sig = ";ReportCardAllOnTest"; Bin = @{ "theatre.ppm" = $labPpm; "step2.ppm" = $s2Ppm }; Files = @{
            "status.txt" = $thStat; "theatre.txt" = @($thHead + "step2=3|2|4|1|3|Sharpen|0|7") } },
        @{ Name = "theatre-end"; Kind = "photo-test"; Sig = ";ReportCardAllOnTest"; Bin = @{ "theatre.ppm" = $labPpm }; Files = @{
            "status.txt" = $thStat; "theatre.txt" = @($thHead + $thEnd) } },
        @{ Name = "reportcard"; Kind = "photo-test"; Sig = ";ReportCardAllOnTest"; Files = @{
            "status.txt" = @("scans written: 23 of 64; right 18", "running (3): 0102 s1, 0140 s2, 0031 s1",
                "stages: 0102 s1=Step 2: reading barcodes|62; 0140 s2=Looking for the barcode|3; 0031 s1=Answer settled|100", "hung (cut off): none") } },
        @{ Name = "train"; Kind = "train"; Sig = ""; Files = @{
            "live.txt" = @("title=Training the Digit Model", "step=Epoch 7 of 20", "progress=0.35", "epoch=7", "epochs=20",
                "stat.0=Train loss|0.142|#4FC3F7", "stat.1=Real Digit Crops right|97.1%|#81C784", "panel.0=p0.ppm|Hardest Digit Crops",
                "curve.0=mistake level, practice|#3b82f6|7:0.9,0.6,0.41,0.3,0.24,0.19,0.142", "curve.1=mistake level, quiz|#f59e0b|7:0.95,0.7,0.5,0.42,0.36,0.33,0.31", "curve.2=quiz score|#22c55e|7:0.80,0.88,0.92,0.94,0.95,0.96,0.971") } },
        @{ Name = "train-practice"; Kind = "train"; Sig = ""; Bin = @{ "practice.ppm" = $wallPpm }; Files = @{
            "stages.txt" = @("stages=Review Guard|Practice Data|Digit Reader Training|Benchmark", "now=3"); "sys.txt" = @($sysLine)
            "live.txt" = @("title=Training the Digit Model", "step=Epoch 7 of 20", "progress=0.35", "epoch=7", "epochs=20", "focus=panels",
                "stat.0=Train loss|0.142|#4FC3F7", "stat.1=Real Digit Crops right|97.1%|#81C784", "panel.0=practice.ppm|Real Digit Crops the model is reading now", "panel.1=p0.ppm|Hardest Digit Crops",
                "curve.0=mistake level, practice|#3b82f6|7:0.9,0.6,0.41,0.3,0.24,0.19,0.142", "curve.1=quiz score|#22c55e|7:0.80,0.88,0.92,0.94,0.95,0.96,0.971") } },
        @{ Name = "post-fit"; Kind = "digits-cv"; Sig = ""; Bin = @{ "judged.ppm" = $wallPpm; "kept.ppm" = $wallPpm }; Files = @{
            "stages.txt" = @("stages=Practice Data|Quiz Round 1|Quiz Round 2|Quiz Round 3|Quiz Round 4|Quiz Round 5|Decision", "now=7")
            "live.txt" = @("title=Final Digit Model", "step=Judging seed 2 of 3 on the damaged exam", "focus=panels", "stat.0=Damaged exam right|231 of 233|#81C784",
                "panel.0=judged.ppm|Damaged exam Digit Crops (red = wrong)", "panel.1=kept.ppm|Best seed so far") } },
        @{ Name = "gradle-build"; Kind = "train"; Sig = ""; Files = @{
            "stages.txt" = @("stages=Review Guard|Practice Data|Digit Reader Training|Benchmark", "now=4"); "sys.txt" = @($sysLine)
            "build.txt" = @("task=:mltools:compileKotlin") } },
        @{ Name = "stage-only"; Kind = "digits-cv"; Sig = ""; Files = @{
            "stages.txt" = @("stages=Practice Data|Quiz Round 1|Quiz Round 2|Quiz Round 3|Quiz Round 4|Quiz Round 5|Decision", "now=2"); "sys.txt" = @($sysLine) } },
        @{ Name = "codecheck"; Kind = "core-test"; Sig = ""; Files = @{
            "tests.txt" = @("tests_done=41", "tests_ok=40", "tests_failed=1", "tests_skipped=0",
                (0..11 | ForEach-Object { "tick.$_=com.labelrescue.core.FusionTest|reads case $_|$(if ($_ -eq 7) { 'FAILED' } else { 'ok' })|$(12 * $_)" })) } })
    foreach ($sc in $scen) {
        Get-ChildItem $liveDir -File -ErrorAction SilentlyContinue | Remove-Item -Force
        foreach ($k in $sc.Files.Keys) { [IO.File]::WriteAllLines("$liveDir\$k", [string[]]@($sc.Files[$k] | ForEach-Object { $_ })) }
        [IO.File]::WriteAllBytes("$liveDir\p0.ppm", $ppm)
        if ($sc.Bin) { foreach ($k in $sc.Bin.Keys) { [IO.File]::WriteAllBytes("$liveDir\$k", $sc.Bin[$k]) } }
        [IO.File]::WriteAllLines("$State\status\status.txt", [string[]]@("STATE job", "STAGE In the box", "STAGESTART $((Get-Date).ToString('o'))",
            "TODAY 2", "LIMIT 6", "ENABLED yes", "AUDIT PASS", "AUDITTIME $((Get-Date).ToUniversalTime().ToString('o'))", "UPDATED $((Get-Date).ToString('o'))",
            "JOB ci-$($sc.Name)", "KIND $($sc.Kind)", "SIG $($sc.Sig)", "JOBSTART $((Get-Date).AddMinutes(-4).ToString('o'))"))
        $out = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -STA -File "$Install\Dashboard.ps1" -Check -Shot "$shots\$($sc.Name)" 2>&1 | ForEach-Object { "$_" })
        Write-Host "dashboard shots $($sc.Name): $(@($out | Where-Object { $_ -like 'SHOT*' }) -join ' | ')"
        Check "dashboard draws $($sc.Name) (Animated + Classic)" ((@($out | Where-Object { $_ -like "SHOT OK*" }).Count -eq 2) -and -not @($out | Where-Object { $_ -like "SHOT FAIL*" }).Count -and (Test-Path "$shots\$($sc.Name)-animated.png") -and (Test-Path "$shots\$($sc.Name)-classic.png"))
    }
    Get-ChildItem $liveDir -File -ErrorAction SilentlyContinue | Remove-Item -Force   # the folder itself stays (made by the install, checked below)
    Get-ChildItem "$State\status" -File | Remove-Item -Force
    $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $mine = @((Get-Acl "$State\status").GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | Where-Object { $_.IdentityReference.Value -eq $me -and $_.AccessControlType -eq "Allow" })
    Check "owner can read the status folder (read only)" ($mine.Count -and -not @($mine | Where-Object { $_.FileSystemRights -band [Security.AccessControl.FileSystemRights]"Write, Delete, ChangePermissions, TakeOwnership" }).Count)
    foreach ($t in "Helper", "BoxRun", "BoxReset", "Audit", "Recover", "WslUpdate") { Check "task $t registered" (Get-ScheduledTask -TaskPath "\LabelRescue\" -TaskName $t -ErrorAction SilentlyContinue) }
    $a = @(Get-Content "$Flags\audit.txt" -ErrorAction SilentlyContinue)
    Write-Host "audit: $($a -join ' | ')"
    # In CI only the WSL-related checks may fail (no WSL, no Hyper-V firewall for WSL).
    $reasons = if ($a.Count -and $a[0] -like "FAIL *") { $a[0].Substring(5) -split '; ' } else { @() }
    $unexpected = @($reasons | Where-Object { $_ -ne "Hyper-V firewall" -and $_ -notlike "audit error:*wsl*" })
    Check "audit ran" ($a.Count -and ($a[0] -eq "PASS" -or $a[0] -like "FAIL *"))
    $bp = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq (Get-LocalUser LRBox).SID.Value).LocalPath
    Write-Host "LRBox profile root: $((& icacls.exe $bp 2>&1 | ForEach-Object { "$_".Trim() } | Where-Object { $_ }) -join ' | ')"
    Check "audit: no unexpected failures" (-not $unexpected.Count) ($unexpected -join '; ')
    $at = @(Get-Content "$Flags\audit-times.txt" -ErrorAction SilentlyContinue); Write-Host "audit steps: $($at -join '; ')"
    Check "audit: step times recorded" ($at.Count -ge 2 -and $at[0] -match '^TOTAL \d+$')
    # The audit's process listing (BoxProcs) against the slow per-process question it replaced, on an account that owns processes here.
    try {
        $src = Get-Content "$PSScriptRoot\..\windows\Audit.ps1" -Raw
        $fn = [regex]::Match($src, '(?s)function BoxProcs \{.*?\r?\n\}').Value
        $me = [Security.Principal.WindowsIdentity]::GetCurrent()
        $boxSid = $me.User.Value; $boxName = $me.Name
        Invoke-Expression $fn
        $fast = @((BoxProcs) | ForEach-Object { $_.Id } | Sort-Object)
        $slow = @(Get-CimInstance Win32_Process | Where-Object { (Invoke-CimMethod -InputObject $_ -MethodName GetOwnerSid -ErrorAction SilentlyContinue).Sid -eq $boxSid } | ForEach-Object { [int]$_.ProcessId } | Sort-Object)
        $alive = @(Get-Process | ForEach-Object { $_.Id })
        $missed = @($slow | Where-Object { $fast -notcontains $_ -and $alive -contains $_ })
        Write-Host "audit process listing: fast $($fast.Count), slow $($slow.Count), missed $($missed -join ',')"
        Check "audit: process listing finds every process the per-process question finds" ($fn -and $slow.Count -ge 2 -and -not $missed.Count) "missed $($missed -join ',')"
    } catch { Check "audit: process listing finds every process the per-process question finds" $false "$_" }
    if ($hvCmd) {
        # As on the owner's PC: the setting wasn't there; the installer must make it, blocking both ways.
        $hv = Get-NetFirewallHyperVVMSetting -Name $HvId -ErrorAction SilentlyContinue
        Check "WSL firewall setting made and blocking" ($hv -and $hv.DefaultInboundAction -eq "Block" -and $hv.DefaultOutboundAction -eq "Block") "$($hv.DefaultInboundAction)/$($hv.DefaultOutboundAction)"
        Check "audit: Hyper-V firewall ok" ($reasons -notcontains "Hyper-V firewall")
        if (-not $hvAtStart) { Check "installer noted it made the setting" ((Get-Content "$Flags\before.txt") -contains "HyperVCreated=1") }
    }

    Section "The runner accounts at work (round $round)"
    Copy-Item "$PSScriptRoot\ci-helper.ps1" "$Install\Helper.ps1" -Force
    Copy-Item "$PSScriptRoot\ci-boxrun.ps1" "$Install\BoxRun.ps1" -Force
    Remove-Item "$State\jobs\ci-helper.txt" -ErrorAction SilentlyContinue
    Set-Content "$State\jobs\selftest.txt" "" -Encoding ASCII
    Enable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null
    Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper"
    $end = (Get-Date).AddSeconds(300)
    while ((Get-Date) -lt $end -and -not ((Get-Content "$State\jobs\ci-helper.txt" -ErrorAction SilentlyContinue) -contains "done")) { Start-Sleep 3 }
    Disable-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" | Out-Null
    Stop-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Helper" -ErrorAction SilentlyContinue
    $h = @(Get-Content "$State\jobs\ci-helper.txt" -ErrorAction SilentlyContinue); $b = @(Get-Content "$State\jobs\selftest.txt" -ErrorAction SilentlyContinue)
    $h + $b | Where-Object { $_ } | ForEach-Object { Write-Host "  | $_" }
    Check "helper ran as LRHelper with its own profile" ($h -match '^user=LRHelper profile=C:\\Users\\LRHelper')
    Check "helper reads both tokens" ($h -contains "token_read=True token_results=True")
    Check "helper signs a result commit" ($h -contains "sign ok")
    $st = @($h | Where-Object { $_ -like "status: *" } | ForEach-Object { $_.Substring(8) })
    Check "status publish never throws" ($st -contains "STATUS NO THROW") ($st -join ' | ')
    # Logged once for the job's three calls, then once more after the test removed its variables (the PC's Dec 15 case).
    Check "status publish gets to the push (fails only there, logged once per job)" (@($st | Where-Object { $_ -like "LOG *status not published*" }).Count -eq 2 -and @($st | Where-Object { $_ -like "LOG *status not published (push)*" }).Count -eq 2) ($st -join ' | ')
    Remove-Item "$State\git", "$State\jobs\status-test.ps1", "$State\jobs\status-test.log" -Recurse -Force -ErrorAction SilentlyContinue
    Check "helper starts BoxRun" ($h -contains "start BoxRun ok")
    Check "pipe identifies LRBox" ($h -contains "pipe identified LRBox")
    Check "helper starts Audit" ($h -contains "start Audit ok")
    Check "helper starts Recover, which answers as SYSTEM" ($h -contains "recover check OK ready") ($h -join ' | ')
    # Owner, Dec 15: the runner must never be able to restart or shut down the PC.
    $noPc = Get-Content "$W\Recover.ps1", "$W\Helper.ps1" -Raw | Select-String -Pattern 'shutdown(\.exe)?\s+/[rsp]|Restart-Computer|Stop-Computer|InitiateSystemShutdown|ExitWindows' -AllMatches
    Check "nothing can restart or shut down the PC" (-not $noPc) ($noPc.Matches.Value -join ', ')
    Check "helper can't change other tasks" ($h -contains "change WslUpdate refused (ok)")
    Check "box ran as LRBox with its own profile" ($b -match '^box user=LRBox profile=C:\\Users\\LRBox')
    Check "box sees its locked .wslconfig" ($b -contains "box wslconfig ok")
    Check "box reads the box image" ($b -contains "box image readable True")
    Check "box can't change its .wslconfig" ($b -contains "box .wslconfig locked (ok)")
    Check "box can't change its profile root permissions" ($b -contains "box can't change its profile root permissions (ok)")
    Check "box can't read the tokens" ($b -contains "box can't read tokens (ok)")
    Check "box can write the live folder" ($b -contains "box can write the live folder (ok)")
    Check "box can't write the helper's status" ($b -contains "box can't write the helper's status (ok)")
    # The attacks it tried: the audit (run now as between jobs) must catch each one that worked.
    Wait-Task "\LabelRescue\" "Audit" 300
    Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Audit"; Wait-Task "\LabelRescue\" "Audit" 300
    $aud = (Get-Content "$Flags\audit.txt" | Select-Object -First 1)
    Write-Host "audit after the box's attacks: $aud"
    Check "box could plant NTUSER.MAN (Modify on its profile root)" ($b -contains "box planted NTUSER.MAN")
    Check "audit catches NTUSER.MAN" ($aud -match 'mandatory profile file NTUSER\.MAN')
    $plantedTask = [bool]($b -match '^box planted task: logon type')
    Write-Host "box's own task: $(($b -match '^box planted task') -join '')"
    if ($plantedTask) { Check "audit catches the box's own task" ($aud -match 'LRBoxPlanted') }
    $bp = (Get-CimInstance Win32_UserProfile | Where-Object SID -eq (Get-LocalUser LRBox).SID.Value).LocalPath
    Remove-Item (Join-Path $bp "NTUSER.MAN") -Force -ErrorAction SilentlyContinue
    if ($plantedTask -and $round -eq 1) {
        # Left for the uninstaller in round 2; removed here in round 1 to check an admin can.
        try { Unregister-ScheduledTask -TaskPath "\" -TaskName "LRBoxPlanted" -Confirm:$false; Write-Host "admin removed the box's task" } catch { Write-Host "admin couldn't remove the box's task: $($_.Exception.Message)" }
    }
    Start-ScheduledTask -TaskPath "\LabelRescue\" -TaskName "Audit"; Wait-Task "\LabelRescue\" "Audit" 300
    $aud = (Get-Content "$Flags\audit.txt" | Select-Object -First 1)
    $rs = if ($aud -like "FAIL *") { $aud.Substring(5) -split '; ' } else { @() }
    $unexpected = @($rs | Where-Object { $_ -ne "Hyper-V firewall" -and $_ -notlike "audit error:*wsl*" -and -not ($round -eq 2 -and $_ -match 'LRBoxPlanted') })
    Check "audit clean again after removing them" (-not $unexpected.Count) ($unexpected -join '; ')
    Wait-Task "\LabelRescue\" "Audit" 300
    foreach ($f in "Helper.ps1", "BoxRun.ps1") { [IO.File]::WriteAllBytes((Join-Path $Install $f), [IO.File]::ReadAllBytes("$W\$f")) }
}

Section "Uninstall"
New-Item -ItemType Directory -Force "$State\results\ci-job" | Out-Null; "JOB ci-job" | Set-Content "$State\results\ci-job\result.txt"   # a result to keep
$wcBefore = (Get-Service WebClient -ErrorAction SilentlyContinue).StartType
$e = Invoke-PS @("-File", "$W\Uninstall-Runner.ps1", "-KeepPrograms")
$left = @(Gone)
Check "uninstall removed everything" (-not $left.Count) ($left -join '; ')
if ($hvCmd -and -not $hvAtStart) {
    $hvEnd = Get-NetFirewallHyperVVMSetting -Name $HvId -ErrorAction SilentlyContinue
    Check "WSL firewall setting the installer made is removed (or not configured)" ((-not @($hvEnd).Count) -or ("$($hvEnd.DefaultInboundAction)" -eq "NotConfigured" -and "$($hvEnd.DefaultOutboundAction)" -eq "NotConfigured")) "in $($hvEnd.DefaultInboundAction), out $($hvEnd.DefaultOutboundAction)"
}
foreach ($u in "LRHelper", "LRBox", "LRProbe") { Who-Holds $u }
Check "results copied to Documents" (Test-Path (Join-Path ([Environment]::GetFolderPath("MyDocuments")) "LabelRescue runner results\ci-job\result.txt"))
Write-Host "WebClient start type: during install $wcBefore, after uninstall $((Get-Service WebClient -ErrorAction SilentlyContinue).StartType)"
# The restart cleanup's own script: run one now (the profile is still loaded, so it must leave it
# and itself alone, without error).
$ct = @(Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -ErrorAction SilentlyContinue)
Check "restart cleanup tasks registered" ($ct.Count -ge 2) "$($ct.Count)"
if ($ct.Count) {
    Start-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName $ct[0].TaskName; Wait-Task "\LabelRescueCleanup\" $ct[0].TaskName 120
    $res = (Get-ScheduledTaskInfo -TaskPath "\LabelRescueCleanup\" -TaskName $ct[0].TaskName).LastTaskResult
    Check "restart cleanup runs cleanly and waits for the restart" ($res -eq 0 -and (Get-ScheduledTask -TaskPath "\LabelRescueCleanup\" -TaskName $ct[0].TaskName -ErrorAction SilentlyContinue)) "result $res"
}
Section "Uninstall again (nothing there)"
$e = Invoke-PS @("-File", "$W\Uninstall-Runner.ps1", "-KeepPrograms")
Check "second uninstall leaves nothing" (-not @(Gone).Count)

Section "Summary"
if ($script:failed.Count) { Write-Host "FAILED: $($script:failed -join '; ')" -ForegroundColor Red; exit 1 }
Write-Host "ALL PASSED" -ForegroundColor Green
