# Label Rescue Runner dashboard: a read-only window for the owner (runs as the owner, not elevated).
# It only READS files: $State\status\ (status.txt, log.txt, history.txt; written by LRHelper),
# $State\jobs\selftest.txt (the box's step, written by LRBox) and $State\results\. It starts, stops
# and changes nothing; everything it shows is treated as plain text.
# -Check (Windows test): builds the window, reads the status once and prints what it would show.
param([switch]$Check)
$ErrorActionPreference = "Stop"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
# Hide this script's own console window (the shortcut starts it minimized; this removes it).
if (-not $Check) {
    Add-Type -Namespace LR -Name Con -MemberDefinition '[DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow(); [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int n);'
    $cw = [LR.Con]::GetConsoleWindow(); if ($cw -ne [IntPtr]::Zero) { [void][LR.Con]::ShowWindow($cw, 0) }
}
[Windows.Forms.Application]::EnableVisualStyles()

$State  = "C:\LabelRescueRunner"
$Status = "$State\status"
$Names = @{ "core-test" = "Core tests"; "phone-like" = "Phone-like test (20 labels)"; "bench" = "Tool benchmark";
            "real-regions" = "Region samples from your photos"; "photo-test" = "Photo test (timing / frames / crops)";
            "digits-cv" = "Digit model comparison"; "train" = "Digit model training"; "train-regions-real" = "Region model training" }

# Reads a small text file (at most 256 KB) as lines; nothing if missing or busy.
function Lines($path, [int]$max = 262144) {
    try {
        $fs = [IO.File]::Open($path, "Open", "Read", "ReadWrite, Delete")
        try { $n = [int][Math]::Min($fs.Length, $max); $b = New-Object byte[] $n; [void]$fs.Read($b, 0, $n) } finally { $fs.Dispose() }
        @(([Text.Encoding]::ASCII.GetString($b) -replace '[^\x20-\x7E\n]', '') -split "`n" | ForEach-Object { $_.TrimEnd() })
    } catch { @() }
}
function KeyValues($path) {
    $h = @{}; foreach ($l in Lines $path) { $k, $v = $l -split ' ', 2; if ($k) { $h[$k] = "$v" } }; $h
}
function ParseTime($s) { try { [DateTime]::Parse($s, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::RoundtripKind).ToLocalTime() } catch { $null } }
function Span([TimeSpan]$t) {
    if ($t.TotalHours -ge 1) { "{0}h {1:00}m" -f [int][Math]::Floor($t.TotalHours), $t.Minutes }
    elseif ($t.TotalMinutes -ge 1) { "{0}m {1:00}s" -f $t.Minutes, $t.Seconds } else { "{0}s" -f [int]$t.TotalSeconds }
}
function KindName($k) { if ($Names.ContainsKey($k)) { $Names[$k] } else { $k } }

# --- Window ---
$font = New-Object Drawing.Font("Segoe UI", 10)
$f = New-Object Windows.Forms.Form
$f.Text = "Label Rescue Runner"; $f.Size = New-Object Drawing.Size(860, 680); $f.MinimumSize = New-Object Drawing.Size(640, 520)
$f.StartPosition = "CenterScreen"; $f.Font = $font; $f.BackColor = [Drawing.Color]::White

$light = New-Object Windows.Forms.Panel; $light.Size = New-Object Drawing.Size(44, 44); $light.Location = New-Object Drawing.Point(18, 18)
$light.Add_Paint({ param($s, $e) $e.Graphics.SmoothingMode = "AntiAlias"; $b = New-Object Drawing.SolidBrush $s.Tag; $e.Graphics.FillEllipse($b, 2, 2, 38, 38); $b.Dispose() })
$light.Tag = [Drawing.Color]::Gray
$title = New-Object Windows.Forms.Label; $title.Location = New-Object Drawing.Point(74, 14); $title.AutoSize = $true
$title.Font = New-Object Drawing.Font("Segoe UI Semibold", 18)
$stage = New-Object Windows.Forms.Label; $stage.Location = New-Object Drawing.Point(76, 52); $stage.AutoSize = $true
$stage.Font = New-Object Drawing.Font("Segoe UI", 11); $stage.ForeColor = [Drawing.Color]::DimGray
$bar = New-Object Windows.Forms.ProgressBar; $bar.Location = New-Object Drawing.Point(20, 86); $bar.Height = 22; $bar.Anchor = "Top, Left, Right"
$bar.Width = $f.ClientSize.Width - 40; $bar.Maximum = 1000
$time = New-Object Windows.Forms.Label; $time.Location = New-Object Drawing.Point(20, 112); $time.AutoSize = $true; $time.ForeColor = [Drawing.Color]::DimGray

$checks = New-Object Windows.Forms.Label; $checks.Location = New-Object Drawing.Point(20, 140); $checks.AutoSize = $true
$checks.Font = New-Object Drawing.Font("Segoe UI", 10)

$hl = New-Object Windows.Forms.Label; $hl.Text = "Jobs"; $hl.Location = New-Object Drawing.Point(20, 176); $hl.AutoSize = $true
$hl.Font = New-Object Drawing.Font("Segoe UI Semibold", 11)
$list = New-Object Windows.Forms.ListView; $list.View = "Details"; $list.FullRowSelect = $true; $list.GridLines = $true
$list.Location = New-Object Drawing.Point(20, 200); $list.Size = New-Object Drawing.Size(($f.ClientSize.Width - 40), 200); $list.Anchor = "Top, Left, Right"
foreach ($c in @(@("Started", 130), @("Job", 220), @("Took", 80), @("Result", 360))) { [void]$list.Columns.Add($c[0], $c[1]) }

$ll = New-Object Windows.Forms.Label; $ll.Text = "Runner log"; $ll.Location = New-Object Drawing.Point(20, 410); $ll.AutoSize = $true
$ll.Font = New-Object Drawing.Font("Segoe UI Semibold", 11)
$log = New-Object Windows.Forms.TextBox; $log.Multiline = $true; $log.ReadOnly = $true; $log.ScrollBars = "Vertical"; $log.WordWrap = $false
$log.Font = New-Object Drawing.Font("Consolas", 9); $log.BackColor = [Drawing.Color]::FromArgb(248, 248, 248)
$log.Location = New-Object Drawing.Point(20, 434); $log.Size = New-Object Drawing.Size(($f.ClientSize.Width - 40), ($f.ClientSize.Height - 490)); $log.Anchor = "Top, Bottom, Left, Right"

$open = New-Object Windows.Forms.Button; $open.Text = "Open results folder"; $open.AutoSize = $true; $open.Anchor = "Bottom, Left"
$open.Location = New-Object Drawing.Point(20, ($f.ClientSize.Height - 44))
$open.Add_Click({ if (Test-Path "$State\results") { Start-Process explorer.exe "`"$State\results`"" } })
$note = New-Object Windows.Forms.Label; $note.AutoSize = $true; $note.Anchor = "Bottom, Left"; $note.ForeColor = [Drawing.Color]::Gray
$note.Location = New-Object Drawing.Point(190, ($f.ClientSize.Height - 38))
$note.Text = "View only. To stop the runner: Task Scheduler > LabelRescue > disable Helper."
$f.Controls.AddRange(@($light, $title, $stage, $bar, $time, $checks, $hl, $list, $ll, $log, $open, $note))

# Typical time per job kind (median of finished jobs) for the progress bar.
function Typical($hist, $kind) {
    $d = @($hist | Where-Object { $_.Kind -eq $kind -and $_.Ok } | ForEach-Object { $_.Took.TotalSeconds } | Sort-Object)
    if ($d.Count) { $d[[int][Math]::Floor($d.Count / 2)] } else { 0 }
}

$script:logText = $null; $script:histKey = $null
function Refresh {
    $st = KeyValues "$Status\status.txt"
    $now = [DateTime]::Now
    $hist = @(Lines "$Status\history.txt" | Where-Object { $_ } | ForEach-Object {
        $p = $_ -split '\|', 5
        if ($p.Count -eq 5) {
            $s = ParseTime $p[0]; $e = ParseTime $p[1]
            if ($s -and $e) { [pscustomobject]@{ Start = $s; Took = $e - $s; Id = $p[2]; Kind = $p[3]; Result = $p[4]; Ok = $p[4] -like "done*" } }
        }
    })
    $updated = ParseTime $st["UPDATED"]
    $inJob = $st["STATE"] -eq "job"
    $inBox = $inJob -and $st["STAGE"] -eq "In the box"
    $stale = -not $updated -or (-not $inBox -and ($now - $updated).TotalMinutes -gt 3)

    if (-not $st.Count) {
        $light.Tag = [Drawing.Color]::Gray; $title.Text = "No status yet"
        $stage.Text = "The runner hasn't written its status (it starts with Windows; give it a minute)."
        $bar.Style = "Continuous"; $bar.Value = 0; $time.Text = ""
    } elseif ($st["ENABLED"] -ne "yes") {
        $light.Tag = [Drawing.Color]::Firebrick; $title.Text = "Runner is off"; $stage.Text = "Re-run the installer line to turn it back on."
        $bar.Style = "Continuous"; $bar.Value = 0; $time.Text = ""
    } elseif ($stale) {
        $light.Tag = [Drawing.Color]::DarkOrange; $title.Text = "Runner not responding"
        $stage.Text = "No update for $(Span ($now - $updated)). After a restart it takes a minute; otherwise check Task Scheduler > LabelRescue > Helper."
        $bar.Style = "Continuous"; $bar.Value = 0; $time.Text = ""
    } elseif ($inJob) {
        $light.Tag = [Drawing.Color]::DodgerBlue
        $title.Text = "Running: $(KindName $st['KIND'])"
        $step = $st["STAGE"]
        if ($inBox) {
            $box = @(Lines "$State\jobs\selftest.txt" 8192 | Where-Object { $_ })
            $step = if ($box -contains "SEAL OK") { "Running the job in the sealed box" }
                    elseif (@($box | Where-Object { $_ -like "UNSAFE*" }).Count) { "Box stopped: $(($box | Where-Object { $_ -like 'UNSAFE*' })[0])" }
                    else { "Starting the sealed box (import + seal self-test, a few minutes)" }
        }
        $stage.Text = $step
        $js = ParseTime $st["JOBSTART"]; $el = if ($js) { $now - $js } else { [TimeSpan]::Zero }
        $typ = Typical $hist $st["KIND"]
        if ($typ -gt 0) {
            $bar.Style = "Continuous"; $bar.Value = [int][Math]::Min(950, 1000 * $el.TotalSeconds / $typ)
            $left = [TimeSpan]::FromSeconds([Math]::Max(0, $typ - $el.TotalSeconds))
            $time.Text = "Running for $(Span $el)  -  usually takes $(Span ([TimeSpan]::FromSeconds($typ)))" + $(if ($left.TotalSeconds -gt 0) { ", about $(Span $left) left" } else { ", taking longer than usual" })
        } else {
            $bar.Style = "Marquee"; $time.Text = "Running for $(Span $el)  -  first job of this kind: no time estimate yet"
        }
    } elseif ($st["STAGE"] -like "Problem:*") {
        $light.Tag = [Drawing.Color]::DarkOrange; $title.Text = "Runner has a problem"
        $stage.Text = $st["STAGE"].Substring(9).Trim() + "  (it retries every 30 s)"
        $bar.Style = "Continuous"; $bar.Value = 0; $time.Text = "Since $(Span ($now - (ParseTime $st['STAGESTART']))) ago"
    } else {
        $last = if ($hist.Count) { $hist[-1] } else { $null }
        if ($last -and -not $last.Ok -and ($now - $last.Start).TotalHours -lt 24) {
            $light.Tag = [Drawing.Color]::Firebrick; $title.Text = "Idle  -  last job failed"
        } elseif ($last) { $light.Tag = [Drawing.Color]::SeaGreen; $title.Text = "Idle  -  last job done" }
        else { $light.Tag = [Drawing.Color]::Gray; $title.Text = "Idle" }
        $stage.Text = "Waiting for jobs (checks every 30 s)"
        $bar.Style = "Continuous"; $bar.Value = 0
        $time.Text = if ($last) { "Last: $(KindName $last.Kind), finished $(Span ($now - $last.Start - $last.Took)) ago" } else { "" }
    }
    $light.Invalidate()

    if ($st.Count) {
        $at = ParseTime $st["AUDITTIME"]
        $aud = if ($st["AUDIT"] -eq "PASS") { "Safety audit: OK" } else { "Safety audit: $($st['AUDIT'])" }
        if ($at) { $aud += " ($(Span ($now - $at)) ago)" }
        $leftToday = [Math]::Max(0, [int]$st["LIMIT"] - [int]$st["TODAY"])
        $checks.Text = "Runner: $(if ($st['ENABLED'] -eq 'yes') { 'on' } else { 'OFF' })     $aud     Jobs left today: $leftToday of $($st['LIMIT'])"
        $checks.ForeColor = if ($st["AUDIT"] -eq "PASS" -or $st["AUDIT"] -eq "none yet") { [Drawing.Color]::Black } else { [Drawing.Color]::Firebrick }
    } else { $checks.Text = "" }

    $key = "$($hist.Count)"
    if ($key -ne $script:histKey) {
        $script:histKey = $key; $list.BeginUpdate(); $list.Items.Clear()
        foreach ($h in ($hist | Select-Object -Last 200 | Sort-Object Start -Descending)) {
            $it = New-Object Windows.Forms.ListViewItem($h.Start.ToString("MMM d  HH:mm"))
            [void]$it.SubItems.Add((KindName $h.Kind)); [void]$it.SubItems.Add((Span $h.Took)); [void]$it.SubItems.Add($h.Result)
            $it.ForeColor = if ($h.Ok) { [Drawing.Color]::DarkGreen } else { [Drawing.Color]::Firebrick }
            [void]$list.Items.Add($it)
        }
        $list.EndUpdate()
    }

    $lt = @(Lines "$Status\log.txt" | Where-Object { $_ }) -join "`r`n"
    if ($lt -ne $script:logText) { $script:logText = $lt; $log.Text = $lt; $log.SelectionStart = $log.Text.Length; $log.ScrollToCaret() }
}

if ($Check) { Refresh; "TITLE $($title.Text)"; "STAGE $($stage.Text)"; "CHECKS $($checks.Text)"; "JOBS $($list.Items.Count)"; "LOG $($log.Lines.Count)"; return }
$timer = New-Object Windows.Forms.Timer; $timer.Interval = 2000
$timer.Add_Tick({ try { Refresh } catch { $stage.Text = "Couldn't read the status: $($_.Exception.Message)" } })
$f.Add_Shown({ try { Refresh } catch { }; $timer.Start() })
[void]$f.ShowDialog()
$timer.Dispose()
