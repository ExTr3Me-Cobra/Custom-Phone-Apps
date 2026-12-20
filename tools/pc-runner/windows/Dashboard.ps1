# Label Rescue Runner dashboard: a read-only window for the owner (runs as the owner, not elevated).
# It only READS files: $State\status\ (status.txt, log.txt, history.txt; written by LRHelper),
# $State\jobs\selftest.txt (the box's step, written by LRBox) and $State\results\. It starts, stops
# and changes nothing; everything it shows is treated as plain text.
# -Check (Windows test): builds the window, reads the status once and prints what it would show.
# -Minimized: starts minimized on the taskbar (the Startup-folder shortcut at Windows sign-in).
param([switch]$Check, [switch]$Minimized, [string]$Shot)
$ErrorActionPreference = "Stop"
$env:PSModulePath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules"
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
# One window only (owner, Dec 6: an old copy in the tray kept popping up over the new one). A second
# start finds the first copy's lock and quits; the installer closes old copies before reopening.
if (-not $Check) {
    $script:one = New-Object System.Threading.Mutex($false, "Local\LabelRescueRunnerWindow")
    $mine = $false
    try { $mine = $script:one.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $mine = $true }
    if (-not $mine) { exit 0 }
}
# Live files are written by the box's account: read them only as plain files that are really inside
# the live folder (no link at the file, none on the way: the handle's final path must be there), at
# most max bytes; pictures decoded here with whole-row copies (review Dec 6).
Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @"
using System; using System.IO; using System.Runtime.InteropServices; using Microsoft.Win32.SafeHandles;
using System.Drawing; using System.Drawing.Imaging; using System.Text;
public static class LiveRead {
  [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
  static extern SafeFileHandle CreateFileW(string n, uint a, uint s, IntPtr sa, uint c, uint f, IntPtr t);
  [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
  static extern uint GetFinalPathNameByHandleW(SafeFileHandle h, StringBuilder b, uint n, uint f);
  [DllImport("kernel32.dll", SetLastError = true)]
  static extern bool GetFileInformationByHandle(SafeFileHandle h, out BHFI i);
  [StructLayout(LayoutKind.Sequential)] struct BHFI { public uint Attr; public long C, A, W; public uint Vol, SizeHi, SizeLo, Links, IdxHi, IdxLo; }
  const uint READ = 0x80000000, SHARE = 7, OPEN = 3, NOLINK = 0x00200000, DIR = 0x02000000;
  static string Final(SafeFileHandle h) { var b = new StringBuilder(1024); uint n = GetFinalPathNameByHandleW(h, b, 1024, 0); return n == 0 || n >= 1024 ? null : b.ToString(); }
  public static byte[] Read(string dir, string name, int max) {
    using (var d = CreateFileW(dir, READ, SHARE, IntPtr.Zero, OPEN, NOLINK | DIR, IntPtr.Zero)) {
      BHFI di; if (d.IsInvalid || !GetFileInformationByHandle(d, out di) || (di.Attr & 0x400) != 0) return null;
      string fd = Final(d); if (fd == null) return null;
      using (var h = CreateFileW(Path.Combine(dir, name), READ, SHARE, IntPtr.Zero, OPEN, NOLINK, IntPtr.Zero)) {
        BHFI fi; if (h.IsInvalid || !GetFileInformationByHandle(h, out fi) || (fi.Attr & 0x410) != 0) return null;
        string ff = Final(h); if (ff == null || !string.Equals(ff, fd.TrimEnd('\\') + "\\" + name, StringComparison.OrdinalIgnoreCase)) return null;
        using (var fs = new FileStream(h, FileAccess.Read)) {
          var buf = new byte[max + 1]; int got = 0, k;
          while (got <= max && (k = fs.Read(buf, got, buf.Length - got)) > 0) got += k;
          if (got > max) return null;
          var r = new byte[got]; Array.Copy(buf, r, got); return r;
        }
      }
    }
  }
  // pixels: binary P6/P5 data at pos, already checked to be exactly w*h*ch bytes.
  public static Bitmap Decode(byte[] b, int pos, int w, int h, int ch) {
    var bmp = new Bitmap(w, h, PixelFormat.Format24bppRgb);
    var data = bmp.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.WriteOnly, PixelFormat.Format24bppRgb);
    var row = new byte[data.Stride];
    for (int y = 0; y < h; y++) {
      int o = pos + y * w * ch;
      for (int x = 0; x < w; x++) {
        if (ch == 3) { row[3 * x] = b[o + 3 * x + 2]; row[3 * x + 1] = b[o + 3 * x + 1]; row[3 * x + 2] = b[o + 3 * x]; }
        else { byte v = b[o + x]; row[3 * x] = v; row[3 * x + 1] = v; row[3 * x + 2] = v; }
      }
      Marshal.Copy(row, 0, new IntPtr(data.Scan0.ToInt64() + (long)y * data.Stride), data.Stride);
    }
    bmp.UnlockBits(data); return bmp;
  }
}
"@
# Hide this script's own console window (the shortcut starts it minimized; this removes it).
if (-not $Check) {
    Add-Type -Namespace LR -Name Con -MemberDefinition '[DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow(); [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int n);'
    $cw = [LR.Con]::GetConsoleWindow(); if ($cw -ne [IntPtr]::Zero) { [void][LR.Con]::ShowWindow($cw, 0) }
}
[Windows.Forms.Application]::EnableVisualStyles()

$State  = "C:\LabelRescueRunner"
$Status = "$State\status"
# Plain names (owner, Dec 6: easy to understand, simple). The kind ids stay as they are underneath.
# Names that say what the job does (owner, Dec 6). The kind ids stay as they are underneath.
$Names = @{ "core-test" = "Code Check (for bugs)"; "phone-like" = "Quick Check: Scan 20 Sample Labels"; "bench" = "Report Card (checks if tools and models pass the class)";
            "real-regions" = "Mark Where The Barcode And Number Are On Your Photos"; "photo-test" = "Scan Your Photos";
            "digits-cv" = "Digit Reader Model Training Method Test"; "train" = "Model Training";
            "train-regions-real" = "Teach The Layout Guess Model" }
# Scan Your Photos: which test (the job's settings say).
$TestNames = @{ "QuickScanTest" = "Quick Phone Simulation (checking if updates broke anything)"; "StageTimingTest" = "Scan Your Photos: How Many Right, And How Long Each Step Takes";
                "FrameValueTest" = "Burst Test (determining how many frames is necessary)";
                "RealCropsTest" = "Check The Digit Crops From Your Photos";
                "ReportCardAllOnTest" = "Report Card: Every Tool As Shipped (the baseline)";
                "ReportCardOffSameLabelDigitMatcherTest" = "Report Card: Same-Label Digit Matcher Off";
                "ReportCardOffDamagedBarcodeSolverTest" = "Report Card: Damaged Barcode Solver Off";
                "ReportCardOffDataMatrixRepairTest" = "Report Card: Data Matrix Repair Off";
                "ReportCardOffFirstTwoDigitFinderTest" = "Report Card: First 2-Digit Finder (from context clues) Off";
                "ReportCardOffShipperDigitPatternsTest" = "Report Card: Shipper Digit Patterns Off";
                "ReportCardOnLearnedBarcodePositionsTest" = "Report Card: Learned Barcode Positions On";
                "ReportCardOnSmudgeCleanerModelTest" = "Report Card: Smudge Cleaner Model On";
                "ReportCardOnLayoutGuessModelTest" = "Report Card: Layout Guess Model On";
                "ReportCardSpeedTest" = "Report Card: Speed (how long each step takes)";
                "ReportCardDigitCropperTest" = "Report Card: Digit Cropper On Your Photos" }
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
function KindName($k, $sig = "") {
    $t = if ($sig) { "$(($sig -split ';')[1])".Trim() } else { "" }
    if ($k -eq "photo-test" -and $t -and $TestNames.ContainsKey($t)) { return $TestNames[$t] }
    if ($k -eq "photo-test" -and $t) {
        # A test without a name on the list: its class name in words (owner, Dec 6: no run-together names).
        $words = ($t -replace 'Test$', '' -creplace '(?<=[a-z0-9])(?=[A-Z])', ' ').Trim()
        if ($words -cmatch '^Report Card (On|Off) (.+)$') { return "Report Card: $($Matches[2]) $($Matches[1])" }
        if ($words -cmatch '^Report Card (.+)$') { return "Report Card: $($Matches[1])" }
        return "Scan Your Photos: $words"
    }
    if ($Names.ContainsKey($k)) { $Names[$k] } else { $k }
}

# --- Window (always dark; the owner's choice, Dec 6) ---
function C([string]$h) { [Drawing.ColorTranslator]::FromHtml($h) }
$Bg = C "#151a22"; $Card = C "#1b212a"; $Line = C "#2c3441"; $Fg = C "#e8ecf2"; $Dim = C "#8d99aa"; $Track = C "#2b3240"
$Accent = @{ "core-test" = "#14b8a6"; "phone-like" = "#3b82f6"; "bench" = "#3b82f6"; "photo-test" = "#3b82f6"; "digits-cv" = "#a78bfa";
             "train" = "#22c55e"; "real-regions" = "#f59e0b"; "train-regions-real" = "#f59e0b" }
$KindGroup = @{ "core-test" = "CHECKING THE APP'S CODE"; "phone-like" = "CHECKING THE SCANNER"; "bench" = "SCORING THE TOOLS"; "photo-test" = "TESTING ON YOUR PHOTOS";
                "digits-cv" = "COMPARING TEACHING METHODS"; "train" = "TEACHING"; "real-regions" = "PREPARING LESSONS"; "train-regions-real" = "TEACHING" }
$script:acc = C "#3b82f6"
$font = New-Object Drawing.Font("Segoe UI", 10)
$f = New-Object Windows.Forms.Form
$f.Text = "Label Rescue Runner"; $f.Size = New-Object Drawing.Size(1280, 880); $f.MinimumSize = New-Object Drawing.Size(980, 680)
try { $f.Icon = New-Object Drawing.Icon (Join-Path $PSScriptRoot "LabelRescue.ico") } catch { }   # the app's icon (owner, Dec 20); tray takes it too
$f.StartPosition = "CenterScreen"; $f.Font = $font; $f.BackColor = $Bg; $f.ForeColor = $Fg
$RightW = 360

$light = New-Object Windows.Forms.Panel; $light.Size = New-Object Drawing.Size(34, 34); $light.Location = New-Object Drawing.Point(18, 24)
$light.Add_Paint({ param($s, $e) $e.Graphics.SmoothingMode = "AntiAlias"; $b = New-Object Drawing.SolidBrush $s.Tag; $e.Graphics.FillEllipse($b, 3, 3, 28, 28); $b.Dispose() })
$light.Tag = [Drawing.Color]::Gray
$light.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($light, $true, $null)   # no white flash on repaint
$kindL = New-Object Windows.Forms.Label; $kindL.Location = New-Object Drawing.Point(62, 10); $kindL.AutoSize = $true; $kindL.Font = New-Object Drawing.Font("Segoe UI Semibold", 8.5)
$title = New-Object Windows.Forms.Label; $title.Location = New-Object Drawing.Point(60, 26); $title.AutoSize = $false; $title.AutoEllipsis = $true; $title.Font = New-Object Drawing.Font("Segoe UI Semibold", 17)
# Title and step end before the right-hand column (owner, Dec 6: long names ran under the CPU rings); "..." when too long.
$title.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 100), 34); $title.Anchor = "Top, Left, Right"
$stage = New-Object Windows.Forms.Label; $stage.Location = New-Object Drawing.Point(62, 60); $stage.AutoSize = $false; $stage.AutoEllipsis = $true; $stage.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 102), 24); $stage.Anchor = "Top, Left, Right"; $stage.Font = New-Object Drawing.Font("Segoe UI", 10.5); $stage.ForeColor = $Dim
# Progress bar drawn by hand (Windows' own bar can't be coloured): Tag = 0..1, or -1 for "no estimate".
$bar = New-Object Windows.Forms.Panel; $bar.Location = New-Object Drawing.Point(20, 92); $bar.Height = 10; $bar.Anchor = "Top, Left, Right"
$bar.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($bar, $true, $null)
$bar.Width = $f.ClientSize.Width - $RightW - 60; $bar.Tag = 0.0
$bar.Add_Paint({ param($s, $e) $g = $e.Graphics; $g.Clear($Track); $v = [double]$s.Tag
    $b = New-Object Drawing.SolidBrush $script:acc
    if ($v -lt 0) { $x = [int](([DateTime]::Now.Millisecond / 1000.0) * $s.Width); $g.FillRectangle($b, $x - 60, 0, 120, $s.Height) }
    else { $g.FillRectangle($b, 0, 0, [int]($s.Width * [Math]::Min(1.0, [double]$v)), $s.Height) }
    $b.Dispose() })
$time = New-Object Windows.Forms.Label; $time.Location = New-Object Drawing.Point(20, 108); $time.AutoSize = $false; $time.AutoEllipsis = $true; $time.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 60), 20); $time.Anchor = "Top, Left, Right"; $time.ForeColor = $Dim

# Live view: drawn from $Status\live (live.txt key=value lines + .ppm pictures the job made).
$live = New-Object Windows.Forms.Panel; $live.Location = New-Object Drawing.Point(20, 136); $live.BackColor = $Bg; $live.Anchor = "Top, Bottom, Left, Right"
$live.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 60), ($f.ClientSize.Height - 156))
$live.Add_Paint({ param($s, $e) try { if ($script:animOn) { Paint-Anim $e.Graphics $s.Width $s.Height } else { Paint-Live $e.Graphics $s.Width $s.Height } } catch { $script:animErr = $_.Exception.Message } })
$live.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($live, $true, $null)

# Right column: rings, checks, history, log.
$rx = $f.ClientSize.Width - $RightW - 20
$rings = New-Object Windows.Forms.Panel; $rings.Location = New-Object Drawing.Point($rx, 16); $rings.Size = New-Object Drawing.Size($RightW, 170); $rings.Anchor = "Top, Right"
$rings.Add_Paint({ param($s, $e) try { Paint-Rings $e.Graphics $s.Width $s.Height } catch { } })
$rings.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($rings, $true, $null)
$checks = New-Object Windows.Forms.Label; $checks.Location = New-Object Drawing.Point($rx, 196); $checks.Size = New-Object Drawing.Size($RightW, 96); $checks.Anchor = "Top, Right"
$checks.BackColor = $Card; $checks.Padding = New-Object Windows.Forms.Padding(12, 10, 8, 6); $checks.Font = New-Object Drawing.Font("Segoe UI", 10)
$hl = New-Object Windows.Forms.Label; $hl.Text = "JOB HISTORY"; $hl.Location = New-Object Drawing.Point($rx, 302); $hl.AutoSize = $true; $hl.Anchor = "Top, Right"
$hl.Font = New-Object Drawing.Font("Segoe UI Semibold", 9); $hl.ForeColor = C "#c5cfdc"
$list = New-Object Windows.Forms.ListView; $list.View = "Details"; $list.FullRowSelect = $true; $list.HeaderStyle = "None"; $list.BorderStyle = "None"
$list.BackColor = $Card; $list.ForeColor = $Fg; $list.Location = New-Object Drawing.Point($rx, 324); $list.Size = New-Object Drawing.Size($RightW, 220); $list.Anchor = "Top, Right"
foreach ($c in @(@("Started", 96), @("Job", 120), @("Took", 54), @("Result", 300))) { [void]$list.Columns.Add($c[0], $c[1]) }
$ll = New-Object Windows.Forms.Label; $ll.Text = "RUNNER LOG"; $ll.Location = New-Object Drawing.Point($rx, 554); $ll.AutoSize = $true; $ll.Anchor = "Top, Right"
$ll.Font = New-Object Drawing.Font("Segoe UI Semibold", 9); $ll.ForeColor = C "#c5cfdc"
$log = New-Object Windows.Forms.TextBox; $log.Multiline = $true; $log.ReadOnly = $true; $log.ScrollBars = "Vertical"; $log.WordWrap = $false; $log.BorderStyle = "None"
$log.Font = New-Object Drawing.Font("Consolas", 8.5); $log.BackColor = $Card; $log.ForeColor = C "#9aa6b6"
$log.Location = New-Object Drawing.Point($rx, 576); $log.Size = New-Object Drawing.Size($RightW, ($f.ClientSize.Height - 640)); $log.Anchor = "Top, Bottom, Right"
$open = New-Object Windows.Forms.Button; $open.Text = "Open results folder"; $open.AutoSize = $true; $open.Anchor = "Bottom, Right"
$open.FlatStyle = "Flat"; $open.BackColor = $Track; $open.ForeColor = $Fg; $open.FlatAppearance.BorderColor = $Line
$open.Location = New-Object Drawing.Point($rx, ($f.ClientSize.Height - 50))
$open.Add_Click({ if (Test-Path "$State\results") { Start-Process explorer.exe "`"$State\results`"" } })
$note = New-Object Windows.Forms.Label; $note.AutoSize = $true; $note.Anchor = "Bottom, Right"; $note.ForeColor = $Dim; $note.Font = New-Object Drawing.Font("Segoe UI", 8)
$note.Location = New-Object Drawing.Point(($rx + 150), ($f.ClientSize.Height - 44)); $note.Text = "View only."
# Classic / Animated switch (owner, Dec 16). The choice is kept per Windows user, outside the runner's folders.
$ViewFile = Join-Path $env:LOCALAPPDATA "LabelRescueRunner\view.txt"
$script:animOn = $false
if (-not $Check) { try { $script:animOn = ((Get-Content -LiteralPath $ViewFile -TotalCount 1 -ErrorAction Stop) -eq "Animated") } catch { } }
$modeB = New-Object Windows.Forms.Button; $modeB.AutoSize = $true; $modeB.FlatStyle = "Flat"; $modeB.BackColor = $Track; $modeB.ForeColor = $Fg
$modeB.FlatAppearance.BorderColor = $Line; $modeB.TabStop = $false; $modeB.Anchor = "Top, Left"
$modeB.Add_Click({ Set-View (-not $script:animOn) })
$f.Controls.AddRange(@($light, $kindL, $title, $stage, $bar, $time, $live, $rings, $checks, $hl, $list, $ll, $log, $open, $note, $modeB))
$Classic = @($light, $kindL, $title, $stage, $bar, $time, $rings, $checks, $hl, $list, $ll, $log, $open, $note)
function Apply-View {
    foreach ($c in $Classic) { $c.Visible = -not $script:animOn }
    $modeB.Text = if ($script:animOn) { "Classic view" } else { "Animated view" }
    $script:lastFrame = $null; Layout-Right; $modeB.BringToFront(); $live.Invalidate()
}
function Set-View([bool]$on) {
    $script:animOn = $on; Apply-View
    try { [void](New-Item -ItemType Directory -Force -Path (Split-Path $ViewFile)); Set-Content -LiteralPath $ViewFile -Value $(if ($on) { "Animated" } else { "Classic" }) -Encoding ASCII } catch { }
}

# Right column laid out from the window's real size and font heights (owner's screenshot, Dec 7: at high display
# scaling the fixed positions cut off the button, squeezed the log to one line and clipped the history).
$list.ShowItemToolTips = $true
foreach ($c in @($rings, $checks, $hl, $list, $ll, $log, $open, $note, $live)) { $c.Anchor = "Top, Left" }
function Layout-Right {
    $W = $f.ClientSize.Width; $H = $f.ClientSize.Height; $x = $W - $RightW - 20
    $rings.SetBounds($x, 16, $RightW, 170); $checks.SetBounds($x, 196, $RightW, 96)
    $open.Location = New-Object Drawing.Point($x, ($H - $open.Height - 12))
    $note.Location = New-Object Drawing.Point(($open.Right + 14), ($open.Top + [int](($open.Height - $note.Height) / 2)))
    $y = 302; $hl.Location = New-Object Drawing.Point($x, $y); $y += $hl.Height + 6
    $avail = $open.Top - 12 - $y - $ll.Height - 16
    $histH = [Math]::Max(100, [int]($avail * 0.55))
    $list.SetBounds($x, $y, $RightW, $histH); $y += $histH + 10
    $ll.Location = New-Object Drawing.Point($x, $y); $y += $ll.Height + 6
    $log.SetBounds($x, $y, $RightW, [Math]::Max(60, $open.Top - 12 - $y))
    # Columns fill the list's width exactly: no sideways scrollbar; the full result shows as a tooltip.
    if ($script:animOn) {
        $live.SetBounds(12, 12, [Math]::Max(100, $W - 24), [Math]::Max(100, $H - 24))
        $modeB.Location = New-Object Drawing.Point(($W - $modeB.Width - 30), 24)
    } else {
        $live.SetBounds(20, 136, [Math]::Max(100, $W - $RightW - 60), [Math]::Max(100, $H - 156))
        $modeB.Location = New-Object Drawing.Point(($open.Right + 10), $open.Top)
        $note.Location = New-Object Drawing.Point(($modeB.Right + 14), ($open.Top + [int](($open.Height - $note.Height) / 2)))
    }
    $cw = $list.ClientSize.Width - 4; $w0 = [int]($cw * 0.25); $w1 = [int]($cw * 0.40); $w2 = [int]($cw * 0.13)
    $list.Columns[0].Width = $w0; $list.Columns[1].Width = $w1; $list.Columns[2].Width = $w2; $list.Columns[3].Width = [Math]::Max(40, $cw - $w0 - $w1 - $w2)
}
# Dark scrollbars on the history and the log (Windows 10 1809+ / 11; ignored elsewhere).
try {
    Add-Type -Namespace LR -Name Theme -MemberDefinition '[DllImport("uxtheme.dll", CharSet = CharSet.Unicode)] public static extern int SetWindowTheme(IntPtr h, string app, string id);'
    $f.Add_HandleCreated({ foreach ($c in @($list, $log)) { try { [void][LR.Theme]::SetWindowTheme($c.Handle, "DarkMode_Explorer", $null) } catch { } } })
} catch { }
$f.Add_Resize({ try { Layout-Right } catch { } })

# --- PC use by the runner's VM (VmmemWSL): CPU and memory from Windows' counters; GPU is off ---
$script:cores = [Environment]::ProcessorCount
$script:ramGb = (Get-CimInstance Win32_ComputerSystem -ErrorAction SilentlyContinue).TotalPhysicalMemory / 1GB
$script:cpuPrev = $null; $script:pcs = $null
# CPU: Windows' raw performance data for the VM process (readable by every user), turned into a
# percentage from two readings (owner, Dec 6: the ring stayed blank/0%; the formatted data reads 0 on
# a single query, and Get-Process gives no times for the VM process to the owner's account, silently).
function Read-Vm {
    $p = @(Get-Process -Name "vmmemWSL", "vmmem" -ErrorAction SilentlyContinue)
    if (-not $p.Count) { $script:cpuPrev = $null; $script:pcs = $null; return @{ Cpu = 0; Mem = 0; MemGb = 0; Up = $false } }
    $mem = 0; foreach ($x in $p) { if ($x.WorkingSet64) { $mem += $x.WorkingSet64 } }
    $cpu = $null; $ticks = $null; $ts = $null
    # 1) Windows' performance counters (the source of its own performance tools), one per VM process;
    # a counter's first reading is 0, the next ones the use since the last (% of one thread).
    try {
        if (-not $script:pcs -or -not $script:pcs.Count) {
            $script:pcs = @(([Diagnostics.PerformanceCounterCategory]::new("Process")).GetInstanceNames() | Where-Object { $_ -match '^vmmem' } |
                ForEach-Object { New-Object Diagnostics.PerformanceCounter("Process", "% Processor Time", $_, $true) })
            foreach ($c in $script:pcs) { [void]$c.NextValue() }
        } else {
            $sum = 0.0; foreach ($c in $script:pcs) { $sum += $c.NextValue() }
            $cpu = [Math]::Min(100, $sum / $script:cores)
        }
    } catch { $script:pcs = $null }
    # 2) The same data through WMI (raw, two readings), 3) the process's own times.
    if ($null -eq $cpu) { try {
        $pd = @(Get-CimInstance Win32_PerfRawData_PerfProc_Process -Filter "Name LIKE 'vmmem%'" -ErrorAction Stop)
        if ($pd.Count) {
            $ticks = [double](($pd | Measure-Object PercentProcessorTime -Sum).Sum)
            $ts = [double]$pd[0].Timestamp_Sys100NS
            if (-not $mem) { $mem = ($pd | Measure-Object WorkingSetPrivate -Sum).Sum }
        }
    } catch { } }
    if ($null -eq $cpu -and $null -eq $ticks) {
        # No performance data: the process's own times, when this account may read them.
        $t = 0.0; $ok = $false
        foreach ($x in $p) { try { $v = $x.TotalProcessorTime; if ($null -ne $v) { $t += $v.Ticks; $ok = $true } } catch { } }
        if ($ok) { $ticks = $t; $ts = [double][DateTime]::UtcNow.Ticks }
    }
    if ($null -ne $ticks) {
        if ($script:cpuPrev) {
            $dt = $ts - $script:cpuPrev[0]
            if ($dt -gt 0) { $cpu = [Math]::Min(100, 100 * ($ticks - $script:cpuPrev[1]) / $dt / $script:cores) }
        }
        $script:cpuPrev = @($ts, $ticks)
    } elseif ($null -eq $cpu) { $script:cpuPrev = $null }
    if ($null -eq $cpu) { $cpu = 0 }
    $gb = $mem / 1GB
    @{ Cpu = [int][Math]::Max(0, $cpu); Mem = [int](100 * $gb / [Math]::Max(1, $script:ramGb)); MemGb = $gb; Up = $true }
}
$script:vm = @{ Cpu = 0; Mem = 0; MemGb = 0; Up = $false }
function Paint-Rings($g, $w, $h) {
    $g.SmoothingMode = "AntiAlias"; $g.Clear($Card)
    $hf = New-Object Drawing.Font("Segoe UI Semibold", 8.5); $hb = New-Object Drawing.SolidBrush (C "#c5cfdc")
    $g.DrawString("PC USE BY THE RUNNER (VMMEMWSL)", $hf, $hb, 12, 8)
    $items = @(@("CPU", $script:vm.Cpu, "of $($script:cores) threads", "#60a5fa"),
               @("Memory", $script:vm.Mem, ("{0:0.0} of {1:0} GB" -f $script:vm.MemGb, $script:ramGb), "#a78bfa"),
               @("GPU", 0, "off (safety)", "#4b5563"))
    $vf = New-Object Drawing.Font("Segoe UI Semibold", 13); $lf = New-Object Drawing.Font("Segoe UI Semibold", 9.5); $sf = New-Object Drawing.Font("Segoe UI", 8)
    $fb = New-Object Drawing.SolidBrush $Fg; $db = New-Object Drawing.SolidBrush $Dim
    $center = New-Object Drawing.StringFormat; $center.Alignment = "Center"; $center.LineAlignment = "Center"
    for ($i = 0; $i -lt 3; $i++) {
        $cx = [int]($w * (2 * $i + 1) / 6); $r = 30; $top = 34
        $pt = New-Object Drawing.Pen($Track, 9); $g.DrawEllipse($pt, $cx - $r, $top, 2 * $r, 2 * $r)
        $pv = New-Object Drawing.Pen((C $items[$i][3]), 9); $pv.StartCap = "Round"; $pv.EndCap = "Round"
        $sweep = 3.6 * [Math]::Max(0, [Math]::Min(100, $items[$i][1])); if ($sweep -gt 0) { $g.DrawArc($pv, $cx - $r, $top, 2 * $r, 2 * $r, -90, $sweep) }
        $g.DrawString("$($items[$i][1])%", $vf, $fb, (New-Object Drawing.RectangleF(($cx - $r), $top, (2 * $r), (2 * $r))), $center)
        $g.DrawString($items[$i][0], $lf, $fb, (New-Object Drawing.RectangleF(($cx - 60), ($top + 2 * $r + 8), 120, 18)), $center)
        $g.DrawString($items[$i][2], $sf, $db, (New-Object Drawing.RectangleF(($cx - 60), ($top + 2 * $r + 26), 120, 16)), $center)
        $pt.Dispose(); $pv.Dispose()
    }
    if (-not $script:vm.Up) { $g.DrawString("box not running", $sf, $db, ($w - 100), 9) }
}

# --- Live view: live.txt (title=, step=, progress=, stat.N=label|value, panel.N=file.ppm|caption) and
# the pictures it names. Pictures: binary PPM (P6) or PGM (P5), at most 1024 x 1024, checked here; a
# bad one is skipped. Nothing else is read (no image libraries, no HTML). ---
$script:imgCache = @{}
function Read-Ppm($name) {
    $fi = Get-Item -LiteralPath "$Status\live\$name" -Force -ErrorAction SilentlyContinue
    if (-not $fi) { return $null }
    $key = "$($fi.Length)|$($fi.LastWriteTimeUtc.Ticks)"
    if ($script:imgCache.ContainsKey($name) -and $script:imgCache[$name][0] -eq $key) { return $script:imgCache[$name][1] }
    $b = [LiveRead]::Read("$Status\live", $name, 1MB); if ($null -eq $b) { return $null }
    $tok = @(); $pos = 0
    while ($tok.Count -lt 4 -and $pos -lt [Math]::Min($b.Length, 64)) {
        while ($pos -lt $b.Length -and ($b[$pos] -eq 32 -or $b[$pos] -eq 10 -or $b[$pos] -eq 13 -or $b[$pos] -eq 9)) { $pos++ }
        $s0 = $pos; while ($pos -lt $b.Length -and -not ($b[$pos] -eq 32 -or $b[$pos] -eq 10 -or $b[$pos] -eq 13 -or $b[$pos] -eq 9)) { $pos++ }
        $tok += [Text.Encoding]::ASCII.GetString($b, $s0, $pos - $s0)
    }
    $pos++
    if ($tok.Count -ne 4 -or ($tok[0] -cne "P6" -and $tok[0] -cne "P5") -or $tok[3] -ne "255") { return $null }
    $wd = 0; $ht = 0
    if (-not [int]::TryParse($tok[1], [ref]$wd) -or -not [int]::TryParse($tok[2], [ref]$ht) -or $wd -lt 1 -or $ht -lt 1 -or $wd -gt 1024 -or $ht -gt 1024) { return $null }
    $ch = if ($tok[0] -ceq "P6") { 3 } else { 1 }
    if ($b.Length - $pos -ne $wd * $ht * $ch) { return $null }
    $bmp = [LiveRead]::Decode($b, $pos, $wd, $ht, $ch)
    if ($script:imgCache.ContainsKey($name)) { $script:imgCache[$name][1].Dispose() }
    $script:imgCache[$name] = @($key, $bmp); $bmp
}
$script:liveKv = @{}
function Read-Live {
    $kv = @{}
    $raw = [LiveRead]::Read("$Status\live", "live.txt", 65536)
    $txt = if ($raw) { [Text.Encoding]::ASCII.GetString($raw) } else { "" }
    foreach ($l in ($txt -split "`r?`n" | Where-Object { $_ })) { $k, $v = $l -split '=', 2; if ($k -match '^[a-z0-9_.]{1,40}$' -and $null -ne $v) { $kv[$k] = $v.Substring(0, [Math]::Min(200, $v.Length)) } }
    $kv
}
function Paint-Live($g, $w, $h, $kvIn = $null, [switch]$NoClear) {
    if (-not $NoClear) { $g.Clear($Bg) }; $g.SmoothingMode = "AntiAlias"; $g.InterpolationMode = "NearestNeighbor"
    $kv = if ($null -ne $kvIn) { $kvIn } else { $script:liveKv }
    $feeds = $null -eq $kvIn -and ($script:scanInfo -or $script:tickInfo)
    $hf = New-Object Drawing.Font("Segoe UI Semibold", 8.5); $hb = New-Object Drawing.SolidBrush (C "#c5cfdc")
    $tf = New-Object Drawing.Font("Segoe UI", 10); $fb = New-Object Drawing.SolidBrush $Fg; $db = New-Object Drawing.SolidBrush $Dim
    $cb = New-Object Drawing.SolidBrush $Card; $lp = New-Object Drawing.Pen $Line
    $panels = @($kv.Keys | Where-Object { $_ -match '^panel\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] })
    $stats = @($kv.Keys | Where-Object { $_ -match '^stat\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] })
    if (-not $panels.Count -and -not $stats.Count -and $feeds) { Paint-Fallback $g $w $h 0; return }
    if (-not $panels.Count -and -not $stats.Count) {
        $g.FillRectangle($cb, 0, 0, $w - 1, 120); $g.DrawRectangle($lp, 0, 0, $w - 1, 120)
        $g.DrawString("LIVE VIEW", $hf, $hb, 14, 12)
        $g.DrawString("Pictures of what the job is doing appear here while it runs (labels being scanned, digit crops and`nthe model's guesses, training curves). They are shown only on this PC and wiped after each job.", $tf, $db, 14, 40)
        return
    }
    $y = 0
    if ($stats.Count) {
        $sh = 26 * [Math]::Ceiling($stats.Count / 2) + 40
        $g.FillRectangle($cb, 0, 0, $w - 1, $sh); $g.DrawRectangle($lp, 0, 0, $w - 1, $sh)
        $g.DrawString(($(if ($kv["stats_title"]) { $kv["stats_title"] } else { "LIVE" })).ToUpper(), $hf, $hb, 14, 10)
        for ($i = 0; $i -lt $stats.Count; $i++) {
            $p = $kv[$stats[$i]] -split '\|', 3; $col = if ($p.Count -ge 3 -and $p[2] -match '^#[0-9a-fA-F]{6}$') { C $p[2] } else { $Fg }
            $sb = New-Object Drawing.SolidBrush $col
            $x = 14 + ($i % 2) * [int](($w - 28) / 2); $yy = 34 + 26 * [Math]::Floor($i / 2)
            $g.DrawString($p[0], $tf, $db, $x, $yy); $g.DrawString($(if ($p.Count -ge 2) { $p[1] } else { "" }), $tf, $sb, ($x + 190), $yy); $sb.Dispose()
        }
        $y = $sh + 12
    }
    if (-not $panels.Count -and $feeds) { Paint-Fallback $g $w $h $y; return }
    # Panels: up to 6, two per row when there are more than two; each picture scaled to fit its card.
    $n = [Math]::Min(6, $panels.Count); if (-not $n) { return }
    # Pictures first, then the column count that shows them biggest (owner, Dec 6: portrait labels were
    # small in full-width cards stacked on top of each other; side by side they get the full height).
    $imgs = New-Object System.Collections.ArrayList   # a list keeps the empty slots (a $null in @(...) would vanish)
    for ($i = 0; $i -lt $n; $i++) { $p = $kv[$panels[$i]] -split '\|', 2; [void]$imgs.Add($(if ($p[0] -match '^[a-z0-9_-]{1,40}\.ppm$') { Read-Ppm $p[0] } else { $null })) }
    $cols = if ($n -le 2) { 1 } else { 2 }; $best = -1.0
    for ($c = 1; $c -le [Math]::Min($n, 3); $c++) {
        $r = [Math]::Ceiling($n / $c); $tw = ($w - 12 * ($c - 1)) / $c - 24; $th = ($h - $y - 12 * ($r - 1)) / $r - 40
        if ($tw -lt 40 -or $th -lt 40) { continue }
        $area = 0.0
        foreach ($im in $imgs) { $sc = if ($im) { [Math]::Min($tw / $im.Width, $th / $im.Height) } else { 0 }; if ($im) { $area += $sc * $sc * $im.Width * $im.Height } else { $area += $tw * $th * 0.25 } }
        if ($area -gt $best * 1.05) { $best = $area; $cols = $c }
    }
    $rows = [Math]::Ceiling($n / $cols)
    $cw = [int](($w - 12 * ($cols - 1)) / $cols); $chh = [int](($h - $y - 12 * ($rows - 1)) / $rows)
    for ($i = 0; $i -lt $n; $i++) {
        $p = $kv[$panels[$i]] -split '\|', 2
        $x = ($i % $cols) * ($cw + 12); $yy = $y + [Math]::Floor($i / $cols) * ($chh + 12)
        $g.FillRectangle($cb, $x, $yy, $cw - 1, $chh - 1); $g.DrawRectangle($lp, $x, $yy, $cw - 1, $chh - 1)
        $g.DrawString(($(if ($p.Count -ge 2) { $p[1] } else { "" })).ToUpper(), $hf, $hb, ($x + 12), ($yy + 8))
        if ($p[0] -match '^[a-z0-9_-]{1,40}\.ppm$') {
            $img = $imgs[$i]
            if ($img) {
                $aw = $cw - 24; $ah = $chh - 40; $sc = [Math]::Min($aw / $img.Width, $ah / $img.Height)
                $g.InterpolationMode = $(if ($sc -ge 2) { "NearestNeighbor" } else { "HighQualityBicubic" })
                $g.DrawImage($img, [int]($x + 12 + ($aw - $img.Width * $sc) / 2), [int]($yy + 30 + ($ah - $img.Height * $sc) / 2), [int]($img.Width * $sc), [int]($img.Height * $sc))
            }
        }
    }
}

# --- Animated view (owner, Dec 16): one big moving picture of the job, drawn from the same live files
# (live.txt, status.txt = scan stages, tests.txt = test ticks). The box writes them every ~10 s; this view
# glides between snapshots so numbers count up, bars fill and curves draw in smoothly. Classic is the view
# above. The button at the top right switches; the choice is kept for this Windows user. Read-only too.
$script:scanInfo = $null; $script:tickInfo = $null; $script:stageInfo = $null; $script:animErr = $null; $script:fakeNow = $null
$script:viewSt = "none"; $script:jobT = $null; $script:estText = ""; $script:barGoal = 0.0; $script:barTyp = 0.0
function Reset-Anim {
    $script:tw = @{}; $script:seenAt = @{}; $script:tickSeen = -1; $script:lastFrame = $null
    $script:tickQ = New-Object System.Collections.ArrayList; $script:tickList = New-Object System.Collections.ArrayList
    $script:tickNext = [DateTime]::MinValue; $script:twJob = $null
    if ($script:thShow) { Drop-Show $script:thShow }; $script:thShow = $null; $script:thIn = $null
    $script:bldSeen = New-Object System.Collections.ArrayList
}
Reset-Anim
function NowT { if ($null -ne $script:fakeNow) { $script:fakeNow } else { [DateTime]::Now } }
# Moves a shown number toward its newest value (k = speed per second); new keys start at 0, so they count up.
function Glide([string]$key, [double]$goal, [double]$k = 3.0) {
    $v = if ($script:tw.ContainsKey($key)) { [double]$script:tw[$key] } else { 0.0 }
    $v += ($goal - $v) * (1 - [Math]::Exp(-$k * $script:dt))
    if ([Math]::Abs($goal - $v) -lt 0.0004) { $v = $goal }
    $script:tw[$key] = $v; $v
}
# When a key was first seen (rows slide in, changed tiles flash); returns seconds since.
function Age([string]$key, $now, [string]$val = "") {
    if ($script:seenAt.ContainsKey($key)) { $e = $script:seenAt[$key]; if ($e[0] -eq $val) { return ($now - $e[1]).TotalSeconds } }
    $script:seenAt[$key] = @($val, $now); 0.0
}
$script:fonts = @{}; $script:brushes = @{}
function AF([double]$px, [string]$fam = "Segoe UI") {
    $k = "$fam|$px"
    if (-not $script:fonts.ContainsKey($k)) { $script:fonts[$k] = New-Object Drawing.Font($fam, [single]$px, [Drawing.FontStyle]::Regular, [Drawing.GraphicsUnit]::Pixel) }
    $script:fonts[$k]
}
function SB([Drawing.Color]$c) {
    $k = $c.ToArgb()
    if (-not $script:brushes.ContainsKey($k)) {
        if ($script:brushes.Count -gt 600) { foreach ($b in $script:brushes.Values) { $b.Dispose() }; $script:brushes = @{} }
        $script:brushes[$k] = New-Object Drawing.SolidBrush $c
    }
    $script:brushes[$k]
}
function Fade([Drawing.Color]$c, [double]$a) { [Drawing.Color]::FromArgb([int](255 * [Math]::Max(0.0, [Math]::Min(1.0, $a)) * $c.A / 255), $c.R, $c.G, $c.B) }
function Mix([Drawing.Color]$c1, [Drawing.Color]$c2, [double]$t) {
    [Drawing.Color]::FromArgb([int]($c1.R + ($c2.R - $c1.R) * $t), [int]($c1.G + ($c2.G - $c1.G) * $t), [int]($c1.B + ($c2.B - $c1.B) * $t))
}
function RoundPath([double]$x, [double]$y, [double]$rw, [double]$rh, [double]$r) {
    $p = New-Object Drawing.Drawing2D.GraphicsPath
    $r = [Math]::Max(0.5, [Math]::Min($r, [Math]::Min($rw, $rh) / 2)); $d = [single](2 * $r)
    $p.AddArc([single]$x, [single]$y, $d, $d, 180, 90); $p.AddArc([single]($x + $rw - $d), [single]$y, $d, $d, 270, 90)
    $p.AddArc([single]($x + $rw - $d), [single]($y + $rh - $d), $d, $d, 0, 90); $p.AddArc([single]$x, [single]($y + $rh - $d), $d, $d, 90, 90)
    $p.CloseFigure(); , $p
}
function FillRound($g, $brush, [double]$x, [double]$y, [double]$rw, [double]$rh, [double]$r) {
    if ($rw -lt 1 -or $rh -lt 1) { return }
    $p = RoundPath $x $y $rw $rh $r; $g.FillPath($brush, $p); $p.Dispose()
}
function NewSf([string]$al) { $s = New-Object Drawing.StringFormat; $s.Alignment = $al; $s.LineAlignment = "Near"; $s.Trimming = "EllipsisCharacter"; $s.FormatFlags = "NoWrap"; , $s }
$script:sfL = NewSf "Near"; $script:sfR = NewSf "Far"; $script:sfC = NewSf "Center"
function Txt($g, [string]$s, $fnt, $brush, [double]$x, [double]$y, [double]$bw, [double]$th, $sf = $script:sfL) {
    if ($bw -lt 4 -or -not $s) { return }
    $g.DrawString($s, $fnt, $brush, (New-Object Drawing.RectangleF([single]$x, [single]$y, [single]$bw, [single]$th)), $sf)
}
function Card($g, [double]$x, [double]$y, [double]$cw2, [double]$ch2) {
    FillRound $g (SB $Card) $x $y $cw2 $ch2 14
    $p = RoundPath $x $y $cw2 $ch2 14; $pen = New-Object Drawing.Pen $Line; $g.DrawPath($pen, $p); $pen.Dispose(); $p.Dispose()
}
# Tick, cross or dash, drawn (no font needed).
function Mark($g, [string]$res, [double]$x, [double]$y, [double]$sz, [double]$a) {
    $col = if ($res -eq "ok") { C "#22c55e" } elseif ($res -eq "FAILED") { C "#ef4444" } else { $Dim }
    $pen = New-Object Drawing.Pen((Fade $col $a), [single]([Math]::Max(2.0, $sz / 7))); $pen.StartCap = "Round"; $pen.EndCap = "Round"
    if ($res -eq "ok") { $g.DrawLines($pen, [Drawing.PointF[]]@((New-Object Drawing.PointF([single]($x + $sz * 0.15), [single]($y + $sz * 0.52))), (New-Object Drawing.PointF([single]($x + $sz * 0.42), [single]($y + $sz * 0.78))), (New-Object Drawing.PointF([single]($x + $sz * 0.88), [single]($y + $sz * 0.22))))) }
    elseif ($res -eq "FAILED") { $g.DrawLine($pen, [single]($x + $sz * 0.2), [single]($y + $sz * 0.2), [single]($x + $sz * 0.8), [single]($y + $sz * 0.8)); $g.DrawLine($pen, [single]($x + $sz * 0.8), [single]($y + $sz * 0.2), [single]($x + $sz * 0.2), [single]($y + $sz * 0.8)) }
    else { $g.DrawLine($pen, [single]($x + $sz * 0.22), [single]($y + $sz * 0.5), [single]($x + $sz * 0.78), [single]($y + $sz * 0.5)) }
    $pen.Dispose()
}
# A soft light band sweeping across a filled area (the app's shimmer), clipped to that area.
function Shimmer($g, [double]$x, [double]$y, [double]$sw, [double]$sh, [double]$r, [double]$period, [double]$t, [double]$strength = 0.30) {
    if ($sw -lt 6 -or $sh -lt 2) { return }
    $band = [Math]::Max(24.0, [Math]::Min(160.0, $sw * 0.35)); $pos = ($t % $period) / $period
    $bx2 = $x - $band + ($sw + $band) * $pos
    $state = $g.Save(); $p = RoundPath $x $y $sw $sh $r; $g.SetClip($p)
    $lg = New-Object Drawing.Drawing2D.LinearGradientBrush((New-Object Drawing.RectangleF([single]$bx2, [single]$y, [single]$band, [single]$sh)), [Drawing.Color]::Transparent, [Drawing.Color]::Transparent, [single]0)
    $cb = New-Object Drawing.Drawing2D.ColorBlend(3); $cb.Colors = [Drawing.Color[]]@((Fade ([Drawing.Color]::White) 0), (Fade ([Drawing.Color]::White) $strength), (Fade ([Drawing.Color]::White) 0)); $cb.Positions = [single[]]@(0, 0.5, 1)
    $lg.InterpolationColors = $cb; $g.FillRectangle($lg, [single]$bx2, [single]$y, [single]$band, [single]$sh)
    $lg.Dispose(); $p.Dispose(); $g.Restore($state)
}
# Which of the app's four scan steps a phase line belongs to (same words as the app's LiveScanView).
$SegNames = @("Barcode", "Printed number", "Barcodes", "Answer"); $SegEdge = @(0, 5, 40, 95, 100)
function SegOf([string]$p, [double]$pct) {
    if ($p.Contains("Step 2")) { return 2 }; if ($p.Contains("Step 1")) { return 1 }; if ($p.Contains("barcode")) { return 0 }
    if ($p.Contains("straightened") -or $p.Contains("printed number")) { return 1 }; if ($p.Contains("Answer settled") -or $p.Contains("Finishing")) { return 3 }
    if ($pct -lt 5) { 0 } elseif ($pct -lt 40) { 1 } elseif ($pct -lt 95) { 2 } else { 3 }
}
function Words([string]$s) { if ($s.Contains(" ")) { $s } else { ($s -creplace '(?<=[a-z0-9])(?=[A-Z])', ' ').Trim() } }

# --- Feeds (plain text, ASCII only, size-capped, read through LiveRead like everything else) ---
function Read-LiveText([string]$name, [int]$max) {
    $raw = [LiveRead]::Read("$Status\live", $name, $max)
    if (-not $raw) { return @() }
    @(([Text.Encoding]::ASCII.GetString($raw) -replace '[^\x20-\x7E\n]', '') -split "`n" | ForEach-Object { $_.TrimEnd() } | Where-Object { $_ })
}
function Read-Scans {
    $ls = @(Read-LiveText "status.txt" 16384)
    if (-not $ls.Count) { return $null }
    $o = @{ Written = -1; Total = -1; Running = 0; Hung = @(); Stages = (New-Object System.Collections.ArrayList) }
    foreach ($l in $ls) {
        if ($l -match '^scans written: (\d{1,6}) of (\d{1,6})') { $o.Written = [int]$Matches[1]; $o.Total = [int]$Matches[2] }
        elseif ($l -match '^running \((\d{1,6})\)') { $o.Running = [int]$Matches[1] }
        elseif ($l -match '^hung \(cut off\): (.+)$') { if ($Matches[1] -ne "none") { $o.Hung = @($Matches[1] -split ', ' | Select-Object -First 20) } }
        elseif ($l -match '^stages: (.+)$') {
            foreach ($part in ($Matches[1] -split '; ' | Select-Object -First 8)) {
                $eq = $part.IndexOf('='); $vb = $part.LastIndexOf('|'); $pc = 0
                if ($eq -lt 1 -or $vb -lt $eq) { continue }
                if (-not [int]::TryParse($part.Substring($vb + 1), [ref]$pc)) { continue }
                [void]$o.Stages.Add(@{ Name = $part.Substring(0, $eq); Phase = $part.Substring($eq + 1, $vb - $eq - 1); Pct = [Math]::Max(0, [Math]::Min(100, $pc)) })
            }
        }
    }
    $o
}
function Read-Ticks {
    $ls = @(Read-LiveText "tests.txt" 16384)
    if (-not $ls.Count) { return $null }
    $o = @{ Done = 0; Ok = 0; Failed = 0; Skipped = 0; Ticks = (New-Object System.Collections.ArrayList) }
    foreach ($l in $ls) {
        $k, $v = $l -split '=', 2
        if ($null -eq $v) { continue }
        $n = 0
        if ($k -match '^tests_(done|ok|failed|skipped)$') { if ([int]::TryParse($v, [ref]$n)) { $o[$Matches[1]] = $n } }
        elseif ($k -match '^tick\.\d{1,2}$') {
            $p = $v -split '\|', 4
            if ($p.Count -ge 3) { [void]$o.Ticks.Add(@{ Cls = $p[0].Substring(0, [Math]::Min(80, $p[0].Length)); Name = $p[1].Substring(0, [Math]::Min(120, $p[1].Length)); Res = $p[2]; At = [DateTime]::MinValue }) }
        }
    }
    $o
}
# New test results queue up and are let out one by one (faster when many wait), so the list keeps ticking
# between the box's ~10 s updates.
function Feed-Ticks($ti) {
    if (-not $ti) { return }
    $cnt = $ti.Ticks.Count
    if ($script:tickSeen -lt 0) {
        $new = [Math]::Min($cnt, 5)
        for ($i = 0; $i -lt $cnt - $new; $i++) { $script:tickList.Insert(0, $ti.Ticks[$i]) }
    } else { $new = [Math]::Min($cnt, [Math]::Max(0, $ti.Done - $script:tickSeen)) }
    for ($i = $cnt - $new; $i -lt $cnt; $i++) { [void]$script:tickQ.Add($ti.Ticks[$i]) }
    while ($script:tickQ.Count -gt 40) { $script:tickQ.RemoveAt(0) }
    $script:tickSeen = $ti.Done
}
function Read-Curves($kv) {
    $out = New-Object System.Collections.ArrayList
    foreach ($k in @($kv.Keys | Where-Object { $_ -match '^curve\.\d$' } | Sort-Object)) {
        $p = $kv[$k] -split '\|', 3
        if ($p.Count -lt 3 -or $p[1] -notmatch '^#[0-9a-fA-F]{6}$' -or $p[2] -notmatch '^(\d{1,7}):(.*)$') { continue }
        $real = [int]$Matches[1]; $ys = New-Object System.Collections.ArrayList; $d = 0.0
        foreach ($s in ($Matches[2] -split ',')) { if ([double]::TryParse($s, [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$d) -and -not [double]::IsNaN($d) -and -not [double]::IsInfinity($d)) { [void]$ys.Add($d) } }
        if ($ys.Count) { [void]$out.Add(@{ Label = $p[0]; Col = (C $p[1]); Real = $real; Ys = $ys }) }
    }
    , $out
}

# --- Animated painters ---
function Anim-Idle($g, [int]$w, [int]$h, [double]$t) {
    $col = if ($light.Tag -is [Drawing.Color]) { $light.Tag } else { [Drawing.Color]::Gray }
    $cx = $w / 2; $cy = [Math]::Max(150, $h * 0.36); $br = 0.5 + 0.5 * [Math]::Sin($t * 1.7)
    for ($i = 3; $i -ge 1; $i--) { $r = 44 + $i * (14 + 6 * $br); $g.FillEllipse((SB (Fade $col (0.07 + 0.03 * $br))), [single]($cx - $r), [single]($cy - $r), [single](2 * $r), [single](2 * $r)) }
    $g.FillEllipse((SB $col), [single]($cx - 44), [single]($cy - 44), 88, 88)
    Txt $g $title.Text (AF 38 "Segoe UI Semibold") (SB $Fg) 40 ($cy + 104) ($w - 80) 52 $script:sfC
    Txt $g $stage.Text (AF 19) (SB $Dim) 40 ($cy + 160) ($w - 80) 30 $script:sfC
    Txt $g $time.Text (AF 16) (SB $Dim) 40 ($cy + 194) ($w - 80) 26 $script:sfC
}
function Anim-Tiles($g, [double]$x, [double]$y, [double]$aw, $tiles, $now) {
    $n = [Math]::Min(12, $tiles.Count); if (-not $n) { return 0 }
    $cols = [Math]::Min($n, 6); $rows = [Math]::Ceiling($n / $cols); $gap = 14; $th = 88
    $cw2 = ($aw - $gap * ($cols - 1)) / $cols
    for ($i = 0; $i -lt $n; $i++) {
        $tl = $tiles[$i]; $tx = $x + ($i % $cols) * ($cw2 + $gap); $ty = $y + [Math]::Floor($i / $cols) * ($th + $gap)
        $ago = Age "tile|$($tl.Label)" $now $tl.Value
        Card $g $tx $ty $cw2 $th
        if ($ago -lt 1.6) {
            $pen = New-Object Drawing.Pen((Fade $script:acc (1 - $ago / 1.6)), 2.5); $p = RoundPath $tx $ty $cw2 $th 14; $g.DrawPath($pen, $p); $p.Dispose(); $pen.Dispose()
        }
        Txt $g $tl.Label.ToUpper() (AF 12.5 "Segoe UI Semibold") (SB $Dim) ($tx + 16) ($ty + 14) ($cw2 - 28) 20
        $val = $tl.Value
        if ($val -match '^(-?\d{1,9})(\.\d{1,3})?(.*)$') {
            $num = $Matches[1] + $Matches[2]; $dec = if ($Matches[2]) { $Matches[2].Length - 1 } else { 0 }; $rest = $Matches[3]
            $gv = Glide "tile|$($tl.Label)" ([double]::Parse($num, [Globalization.CultureInfo]::InvariantCulture)) 2.5
            $val = $gv.ToString("F$dec", [Globalization.CultureInfo]::InvariantCulture) + $rest
        }
        Txt $g $val (AF 28 "Segoe UI Semibold") (SB $tl.Col) ($tx + 16) ($ty + 38) ($cw2 - 28) 40
    }
    $rows * ($th + $gap)
}
function Anim-Scans($g, [double]$x, [double]$y, [double]$sw, [double]$sh, $now, [double]$t) {
    $si = $script:scanInfo
    Card $g $x $y $sw $sh
    Txt $g "SCANS RUNNING NOW" (AF 13 "Segoe UI Semibold") (SB (C "#c5cfdc")) ($x + 20) ($y + 16) ($sw * 0.5) 20
    if ($si.Total -gt 0) { Txt $g "$($si.Written) of $($si.Total) written" (AF 13) (SB $Dim) ($x + $sw * 0.5) ($y + 16) ($sw * 0.5 - 20) 20 $script:sfR }
    $lx = $x + 20; $lw = $sw - 40; $bx0 = $lx + $lw * 0.40; $bw0 = $lw * 0.60 - 64; $gap = 6; $segW = ($bw0 - 3 * $gap) / 4
    for ($k = 0; $k -lt 4; $k++) { Txt $g $SegNames[$k] (AF 11.5) (SB $Dim) ($bx0 + $k * ($segW + $gap)) ($y + 44) $segW 16 $script:sfC }
    $top = $y + 70; $rowH = 62; $foot = if ($si.Hung.Count) { 30 } else { 0 }
    $max = [Math]::Max(1, [Math]::Floor(($sh - ($top - $y) - 12 - $foot) / $rowH))
    $rowsN = [Math]::Min($max, $si.Stages.Count)
    if (-not $rowsN) {
        $cx = $x + $sw / 2; $cy = $top + [Math]::Max(40, ($sh - ($top - $y) - $foot) / 2 - 20)
        for ($k = 0; $k -lt 3; $k++) {
            $a = $t * 2.4 + $k * 2.094; $px = $cx + 22 * [Math]::Cos($a); $py = $cy + 22 * [Math]::Sin($a)
            $g.FillEllipse((SB (Fade $script:acc (0.45 + 0.45 * [Math]::Sin($t * 3 + $k)))), [single]($px - 6), [single]($py - 6), 12, 12)
        }
        Txt $g "Waiting for the next scan" (AF 15) (SB $Dim) $x ($cy + 38) $sw 24 $script:sfC
    }
    for ($i = 0; $i -lt $rowsN; $i++) {
        $s = $si.Stages[$i]; $ry = $top + $i * $rowH
        $ago = Age "row|$($s.Name)" $now "row"; $a = [Math]::Min(1.0, $ago / 0.45); $dx = (1 - $a) * 40
        $pv = Glide "scan|$($s.Name)" $s.Pct 1.8
        $seg = SegOf $s.Phase $pv
        Txt $g (Words $s.Name) (AF 16 "Segoe UI Semibold") (SB (Fade $Fg $a)) ($lx + $dx) $ry ($lw * 0.40 - 12) 24
        Txt $g $s.Phase (AF 13) (SB (Fade $Dim $a)) ($lx + $dx) ($ry + 24) ($lw * 0.40 - 12) 20
        for ($k = 0; $k -lt 4; $k++) {
            $sx = $bx0 + $k * ($segW + $gap) + $dx; $sy = $ry + 8
            FillRound $g (SB (Fade $Track $a)) $sx $sy $segW 14 7
            if ($k -lt $seg) { FillRound $g (SB (Fade $script:acc $a)) $sx $sy $segW 14 7 }
            elseif ($k -eq $seg) {
                $fr = [Math]::Max(0.08, [Math]::Min(1.0, ($pv - $SegEdge[$k]) / ($SegEdge[$k + 1] - $SegEdge[$k])))
                FillRound $g (SB (Fade $script:acc $a)) $sx $sy ($segW * $fr) 14 7
                Shimmer $g $sx $sy ($segW * $fr) 14 7 1.4 $t 0.45
            }
        }
        Txt $g ("{0}%" -f [int][Math]::Floor($pv)) (AF 16 "Segoe UI Semibold") (SB (Fade $script:acc $a)) ($lx + $lw - 60) ($ry + 4) 60 24 $script:sfR
    }
    if ($si.Hung.Count) { Txt $g ("Cut off (too slow): " + ($si.Hung -join ", ")) (AF 13) (SB (C "#f87171")) ($x + 20) ($y + $sh - 32) ($sw - 40) 20 }
}
function Anim-Curves($g, [double]$x, [double]$y, [double]$cw2, [double]$ch2, $curves, [double]$t) {
    Card $g $x $y $cw2 $ch2
    Txt $g "HOW THE TRAINING IS GOING" (AF 13 "Segoe UI Semibold") (SB (C "#c5cfdc")) ($x + 20) ($y + 16) ($cw2 * 0.6) 20
    $ep = 0; $eps = 0; [void][int]::TryParse("$($script:liveKv['epoch'])", [ref]$ep); [void][int]::TryParse("$($script:liveKv['epochs'])", [ref]$eps)
    if ($ep -gt 0) { Txt $g ("Lesson $ep" + $(if ($eps -gt 0) { " of $eps" } else { "" })) (AF 15 "Segoe UI Semibold") (SB $script:acc) ($x + $cw2 * 0.5) ($y + 14) ($cw2 * 0.5 - 20) 22 $script:sfR }
    $lgx = $x + 20
    foreach ($cv in $curves) {
        $g.FillEllipse((SB $cv.Col), [single]$lgx, [single]($y + 48), 10, 10)
        $tw2 = $g.MeasureString($cv.Label, (AF 13)).Width
        Txt $g $cv.Label (AF 13) (SB $Dim) ($lgx + 16) ($y + 43) ($tw2 + 6) 20; $lgx += $tw2 + 40
    }
    $loss = @($curves | Where-Object { $_.Label -notlike "*score*" }); $score = @($curves | Where-Object { $_.Label -like "*score*" })
    $py = $y + 76; $ph = $ch2 - 96
    $xMax = [Math]::Max(2, $eps); foreach ($cv in $curves) { $xMax = [Math]::Max($xMax, $cv.Real) }
    $parts = @(); if ($loss.Count) { $parts += , @($loss, "mistake level") }; if ($score.Count) { $parts += , @($score, "quiz score") }
    $gap = 18; $hh = ($ph - $gap * ($parts.Count - 1)) / [Math]::Max(1, $parts.Count)
    for ($pi2 = 0; $pi2 -lt $parts.Count; $pi2++) {
        $set = $parts[$pi2][0]; $ry = $py + $pi2 * ($hh + $gap); $rx = $x + 64; $rw = $cw2 - 84; $rh = $hh - 10
        $lo = 0.0; $hi = 0.0; foreach ($cv in $set) { foreach ($v in $cv.Ys) { $hi = [Math]::Max($hi, $v); $lo = [Math]::Min($lo, $v) } }
        if ($parts[$pi2][1] -eq "quiz score" -and $hi -le 1.0) { $hi = 1.0 } else { $hi = if ($hi -gt $lo) { $hi * 1.08 } else { $lo + 1 } }
        $gp = New-Object Drawing.Pen((Fade $Line 1), 1)
        for ($k = 0; $k -le 4; $k++) {
            $gy = $ry + $rh * $k / 4; $g.DrawLine($gp, [single]$rx, [single]$gy, [single]($rx + $rw), [single]$gy)
            Txt $g ("{0:0.##}" -f ($hi - ($hi - $lo) * $k / 4)) (AF 11) (SB $Dim) ($x + 6) ($gy - 8) 52 16 $script:sfR
        }
        $gp.Dispose()
        foreach ($cv in $set) {
            $k2 = $cv.Ys.Count; $shown = Glide "curve|$($cv.Label)" $k2 1.6
            $pts = New-Object System.Collections.ArrayList
            for ($j = 0; $j -lt $k2; $j++) {
                $idx = if ($k2 -gt 1) { [Math]::Round($j * ($cv.Real - 1) / ($k2 - 1)) } else { $cv.Real - 1 }
                [void]$pts.Add((New-Object Drawing.PointF([single]($rx + $rw * $idx / [Math]::Max(1, $xMax - 1)), [single]($ry + $rh * (1 - ($cv.Ys[$j] - $lo) / ($hi - $lo))))))
            }
            $whole = [Math]::Min($k2, [Math]::Floor($shown)); $frac = $shown - $whole
            $draw = New-Object System.Collections.ArrayList; for ($j = 0; $j -lt [Math]::Max(1, $whole); $j++) { [void]$draw.Add($pts[$j]) }
            if ($whole -ge 1 -and $whole -lt $k2 -and $frac -gt 0) {
                $p0 = $pts[$whole - 1]; $p1 = $pts[$whole]
                [void]$draw.Add((New-Object Drawing.PointF([single]($p0.X + ($p1.X - $p0.X) * $frac), [single]($p0.Y + ($p1.Y - $p0.Y) * $frac))))
            }
            $arr = [Drawing.PointF[]]$draw.ToArray(); $head = $arr[$arr.Length - 1]
            if ($arr.Length -ge 2) {
                $fillPts = [Drawing.PointF[]]($arr + @((New-Object Drawing.PointF($head.X, [single]($ry + $rh))), (New-Object Drawing.PointF($arr[0].X, [single]($ry + $rh)))))
                $g.FillPolygon((SB (Fade $cv.Col 0.10)), $fillPts)
                $pen = New-Object Drawing.Pen($cv.Col, 3); $pen.LineJoin = "Round"; $g.DrawLines($pen, $arr); $pen.Dispose()
            }
            $pr = 5 + 2.5 * [Math]::Sin($t * 4); $g.FillEllipse((SB (Fade $cv.Col 0.25)), [single]($head.X - $pr * 2), [single]($head.Y - $pr * 2), [single]($pr * 4), [single]($pr * 4))
            $g.FillEllipse((SB $cv.Col), [single]($head.X - 5), [single]($head.Y - 5), 10, 10)
            $last = $cv.Ys[[Math]::Max(0, [Math]::Min($k2, [int][Math]::Ceiling($shown)) - 1)]
            Txt $g ("{0:0.###}" -f $last) (AF 12.5 "Segoe UI Semibold") (SB $cv.Col) ([Math]::Min($head.X + 10, $rx + $rw - 60)) ($head.Y - 22) 60 18
        }
    }
}
function Anim-Ticks($g, [double]$x, [double]$y, [double]$aw, [double]$th, $now, [double]$t) {
    $ti = $script:tickInfo
    Card $g $x $y $aw $th
    Txt $g "TESTS" (AF 13 "Segoe UI Semibold") (SB (C "#c5cfdc")) ($x + 20) ($y + 16) ($aw - 40) 20
    $cols = @(@("passed", $ti.Ok, (C "#22c55e")), @("failed", $ti.Failed, (C "#ef4444")), @("skipped", $ti.Skipped, $Dim))
    $cw3 = ($aw - 40) / 3
    for ($k = 0; $k -lt 3; $k++) {
        $v = [int][Math]::Round((Glide "ticks|$($cols[$k][0])" $cols[$k][1] 2.5))
        $col = if ($k -eq 1 -and $v -eq 0) { $Dim } else { $cols[$k][2] }
        Txt $g "$v" (AF 34 "Segoe UI Semibold") (SB $col) ($x + 20 + $k * $cw3) ($y + 42) $cw3 44
        Txt $g $cols[$k][0] (AF 12.5) (SB $Dim) ($x + 22 + $k * $cw3) ($y + 88) $cw3 18
    }
    # Let one waiting result out when its turn comes.
    $q = $script:tickQ.Count
    if ($q -and $now -ge $script:tickNext) {
        $tk = $script:tickQ[0]; $script:tickQ.RemoveAt(0); $tk.At = $now; $script:tickList.Insert(0, $tk)
        while ($script:tickList.Count -gt 40) { $script:tickList.RemoveAt($script:tickList.Count - 1) }
        $script:tickNext = $now.AddSeconds([Math]::Max(0.12, [Math]::Min(0.7, 8.0 / ($q + 1))))
    }
    $ly = $y + 120; $rowH = 34; $rows = [Math]::Max(0, [Math]::Floor(($th - 132) / $rowH))
    $lpen = New-Object Drawing.Pen $Line; $g.DrawLine($lpen, [single]($x + 16), [single]($ly - 6), [single]($x + $aw - 16), [single]($ly - 6)); $lpen.Dispose()
    $off = 0.0
    if ($script:tickList.Count) { $a0 = ($now - $script:tickList[0].At).TotalSeconds; if ($a0 -lt 0.3) { $off = $rowH * (1 - $a0 / 0.3) } }
    for ($i = 0; $i -lt [Math]::Min($rows, $script:tickList.Count); $i++) {
        $tk = $script:tickList[$i]; $ago = ($now - $tk.At).TotalSeconds
        $a = if ($i -eq 0) { [Math]::Min(1.0, $ago / 0.3) } else { 1.0 }
        $a *= 1 - 0.55 * $i / [Math]::Max(1, $rows)
        $ry = $ly + $i * $rowH - $(if ($i -gt 0) { $off } else { 0 })
        $dx = if ($i -eq 0) { (1 - $a) * 50 } else { 0 }
        if ($ago -lt 1.2) { FillRound $g (SB (Fade $script:acc (0.18 * (1 - $ago / 1.2)))) ($x + 10) ($ry - 3) ($aw - 20) ($rowH - 4) 8 }
        Mark $g $tk.Res ($x + 18 + $dx) ($ry + 2) 20 $a
        Txt $g (Words $tk.Name) (AF 14.5) (SB (Fade $Fg $a)) ($x + 48 + $dx) ($ry + 2) ($aw * 0.62 - 40) 22
        Txt $g (Words ($tk.Cls -replace '^.*\.', '' -replace 'Test$', '')) (AF 12) (SB (Fade $Dim $a)) ($x + $aw * 0.62 + 12) ($ry + 5) ($aw * 0.38 - 32) 18 $script:sfR
    }
    if (-not $script:tickList.Count) { Txt $g "Tests appear here as they finish" (AF 14) (SB $Dim) ($x + 20) $ly ($aw - 40) 22 }
}
# --- Label Theatre (owner, Dec 16): the label a scan is reading, with what the scan is doing drawn over it
# (a barcode sweep, the cleaned barcode area being tried, a band reading the printed number). When the scan
# ends, its Digit Crops light up on the label in a wave, lift off and fly into the number strip, coloured by
# how sure the reader was, then the verdict lands. Files (written by mltools Theatre.kt, display only):
# theatre.txt (text), theatre.ppm (the label photo, small, grey), step2.ppm (the barcode area being tried).
$script:thIn = $null; $script:thShow = $null
$script:sfW = New-Object Drawing.StringFormat; $script:sfW.Trimming = "EllipsisWord"
function Read-Theatre {
    $ls = @(Read-LiveText "theatre.txt" 16384)
    $kv = @{}
    foreach ($l in $ls) {
        $i = $l.IndexOf('=')
        if ($i -gt 0 -and $i -le 12) { $k = $l.Substring(0, $i); if ($k -cmatch '^[a-z0-9.]+$') { $kv[$k] = $l.Substring($i + 1, [Math]::Min(200, $l.Length - $i - 1)) } }
    }
    if (-not $kv["id"]) { $script:thIn = $null; return }
    $script:thIn = @{ Kv = $kv; Img = (Read-Ppm "theatre.ppm"); S2 = $(if ($kv["step2"]) { Read-Ppm "step2.ppm" } else { $null }) }
}
function Drop-Show($sh) { foreach ($k in "Img", "S2") { if ($sh[$k]) { $sh[$k].Dispose(); $sh[$k] = $null } } }
# Which label is on stage: a new one comes on at once unless the last one's Digit Crop wave is still playing.
function Theatre-Step($now) {
    $in = $script:thIn; $sh = $script:thShow
    if (-not $in) { return }
    if ($sh -and $sh.Id -eq $in.Kv["id"]) { $sh.Kv = $in.Kv }
    elseif (-not $sh -or -not $sh.EndAt -or ($now - $sh.EndAt).TotalSeconds -gt 5.5) {
        if ($sh) { Drop-Show $sh }
        $sh = @{ Id = $in.Kv["id"]; Kv = $in.Kv; Born = $now; EndAt = $null; Img = $null; ImgSrc = $null; S2 = $null; S2Src = $null; S2At = $now }
        $script:thShow = $sh
    } else { return }
    if ($in.Img -and -not [object]::ReferenceEquals($in.Img, $sh.ImgSrc)) { if ($sh.Img) { $sh.Img.Dispose() }; $sh.Img = $in.Img.Clone(); $sh.ImgSrc = $in.Img }
    if ($in.S2 -and -not [object]::ReferenceEquals($in.S2, $sh.S2Src)) { if ($sh.S2) { $sh.S2.Dispose() }; $sh.S2 = $in.S2.Clone(); $sh.S2Src = $in.S2; $sh.S2At = $now }
    if (-not $sh.EndAt -and $sh.Kv["end"] -eq "1") { $sh.EndAt = $now }
}
function Clamp01([double]$v) { [Math]::Max(0.0, [Math]::Min(1.0, $v)) }
function Ease([double]$u) { $u = Clamp01 $u; $u * $u * (3 - 2 * $u) }
function SureCol([int]$s) { if ($s -ge 90) { C "#22c55e" } elseif ($s -ge 60) { C "#f59e0b" } else { C "#ef4444" } }
function Anim-Theatre($g, [double]$x, [double]$y, [double]$w, [double]$h, $now, [double]$t) {
    $sh = $script:thShow; $kv = $sh.Kv; $ac = $script:acc
    Card $g $x $y $w $h
    $te = if ($sh.EndAt) { ($now - $sh.EndAt).TotalSeconds } else { -1.0 }
    $age = ($now - $sh.Born).TotalSeconds
    $phase = "$($kv['phase'])"; $pct = 0; [void][int]::TryParse("$($kv['pct'])", [ref]$pct); $seg = SegOf $phase $pct
    $res = "$($kv['result'])"; $num = "$($kv['num'])"
    $sure = @("$($kv['sure'])" -split ',' | ForEach-Object { $v = 0; [void][int]::TryParse($_, [ref]$v); $v })
    Txt $g "LABEL BEING SCANNED" (AF 13 "Segoe UI Semibold") (SB (C "#c5cfdc")) ($x + 20) ($y + 16) ($w * 0.6) 20
    # Layout: label on the left, words on the right, the number strip along the bottom.
    $stripH = 84; $ix = $x + 20; $iy = $y + 46; $ihMax = $h - 46 - $stripH - 28
    $img = $sh.Img
    $asp = if ($img) { $img.Width / [double]$img.Height } else { 0.75 }
    $iw = [Math]::Min($ihMax * $asp, $w * 0.52); $ih = $iw / $asp
    $slide = 1 - (Ease ($age / 0.6)); $dx = $ix + 70 * $slide; $dy = $iy + ($ihMax - $ih) / 2; $fa = 1 - $slide
    # Digit Crop boxes (printed position -> normalised l,t,r,b on the shown photo).
    $boxes = New-Object System.Collections.ArrayList
    for ($k = 0; $k -lt 40; $k++) {
        $b = $kv["box.$k"]; if (-not $b) { continue }
        $p = $b -split '\|'; $c = @($p[0] -split ',' | ForEach-Object { $v = 0; [void][int]::TryParse($_, [ref]$v); $v / 10000.0 })
        if ($c.Count -ne 4 -or $c[2] -le $c[0] -or $c[3] -le $c[1]) { continue }
        [void]$boxes.Add(@{ K = $k; L = $c[0]; T = $c[1]; R = $c[2]; B = $c[3]; Blank = ($p.Count -ge 2 -and $p[1] -eq "1") })
    }
    # The camera: after the scan, it moves in on the number line.
    $vx = 0.0; $vy = 0.0; $vs = 1.0
    if ($te -ge 0 -and $boxes.Count) {
        $ul = ($boxes | ForEach-Object { $_.L } | Measure-Object -Minimum).Minimum; $ur = ($boxes | ForEach-Object { $_.R } | Measure-Object -Maximum).Maximum
        $ut = ($boxes | ForEach-Object { $_.T } | Measure-Object -Minimum).Minimum; $ub = ($boxes | ForEach-Object { $_.B } | Measure-Object -Maximum).Maximum
        $s = [Math]::Min(1.0, [Math]::Max(0.4, 1.2 * [Math]::Max(($ur - $ul) * $asp, ($ub - $ut)) / [Math]::Max($asp, 1.0)))
        $sx = [Math]::Max(0.0, [Math]::Min(1 - $s, ($ul + $ur) / 2 - $s / 2)); $sy = [Math]::Max(0.0, [Math]::Min(1 - $s, ($ut + $ub) / 2 - $s / 2))
        $z = Ease ($te / 0.8); $vx = $sx * $z; $vy = $sy * $z; $vs = 1 + ($s - 1) * $z
    }
    $state = $g.Save()
    $clip = RoundPath $dx $dy $iw $ih 10; $g.SetClip($clip)
    if ($img) {
        $g.InterpolationMode = "HighQualityBilinear"
        $src = New-Object Drawing.RectangleF([single]($vx * $img.Width), [single]($vy * $img.Height), [single]($vs * $img.Width), [single]($vs * $img.Height))
        $g.DrawImage($img, (New-Object Drawing.RectangleF([single]$dx, [single]$dy, [single]$iw, [single]$ih)), $src, [Drawing.GraphicsUnit]::Pixel)
        $g.FillRectangle((SB (Fade $Bg (1 - 0.82 * $fa + $(if ($te -lt 0) { 0.10 } else { 0.0 })))), [single]$dx, [single]$dy, [single]$iw, [single]$ih)
    } else { $g.FillRectangle((SB $Track), [single]$dx, [single]$dy, [single]$iw, [single]$ih); Txt $g "photo on its way" (AF 14) (SB $Dim) $dx ($dy + $ih / 2 - 10) $iw 20 $script:sfC }
    $mapX = { param($n) $dx + ($n - $vx) / $vs * $iw }; $mapY = { param($n) $dy + ($n - $vy) / $vs * $ih }
    if ($te -lt 0) {
        if ($seg -eq 0 -or $seg -eq 2) {
            # Barcode search: a red laser line sweeps up and down the label.
            $ly = $dy + $ih * (0.5 + 0.46 * [Math]::Sin($t * 1.9)); $red = C "#ef4444"
            $lg = New-Object Drawing.Drawing2D.LinearGradientBrush((New-Object Drawing.RectangleF([single]$dx, [single]($ly - 14), [single]$iw, 28)), [Drawing.Color]::Transparent, [Drawing.Color]::Transparent, [single]90)
            $cb = New-Object Drawing.Drawing2D.ColorBlend(3); $cb.Colors = [Drawing.Color[]]@((Fade $red 0), (Fade $red 0.45), (Fade $red 0)); $cb.Positions = [single[]]@(0, 0.5, 1); $lg.InterpolationColors = $cb
            $g.FillRectangle($lg, [single]$dx, [single]($ly - 14), [single]$iw, 28); $lg.Dispose()
            $pen = New-Object Drawing.Pen((Fade (C "#fca5a5") 0.95), 2); $g.DrawLine($pen, [single]$dx, [single]$ly, [single]($dx + $iw), [single]$ly); $pen.Dispose()
        } elseif ($seg -eq 1) {
            # Reading the printed number: a band sweeps across, little boxes flicker where it looks for digits.
            $bxp = $dx - 60 + ($iw + 120) * (($t % 2.6) / 2.6)
            $lg = New-Object Drawing.Drawing2D.LinearGradientBrush((New-Object Drawing.RectangleF([single]($bxp - 60), [single]$dy, 120, [single]$ih)), [Drawing.Color]::Transparent, [Drawing.Color]::Transparent, [single]0)
            $cb = New-Object Drawing.Drawing2D.ColorBlend(3); $cb.Colors = [Drawing.Color[]]@((Fade $ac 0), (Fade $ac 0.35), (Fade $ac 0)); $cb.Positions = [single[]]@(0, 0.5, 1); $lg.InterpolationColors = $cb
            $g.FillRectangle($lg, [single]($bxp - 60), [single]$dy, 120, [single]$ih); $lg.Dispose()
            $tick = [Math]::Floor($t * 3)
            for ($i = 0; $i -lt 9; $i++) {
                $hsh = [Math]::Abs((($tick * 7919 + $i * 104729) * 2654435761) % 1000003) / 1000003.0
                $hsh2 = [Math]::Abs((($tick * 15485863 + $i * 32452843) * 40503) % 999983) / 999983.0
                $fx = $dx + $iw * (0.1 + 0.8 * $hsh); $fy = $dy + $ih * (0.15 + 0.7 * $hsh2); $al = 1 - (($t * 3) % 1)
                $pen = New-Object Drawing.Pen((Fade $ac (0.9 * $al)), 2); $g.DrawRectangle($pen, [single]$fx, [single]$fy, [single]($iw * 0.035), [single]($ih * 0.03)); $pen.Dispose()
            }
        } else {
            $pen = New-Object Drawing.Pen((Fade $ac (0.35 + 0.35 * [Math]::Sin($t * 6))), 6); $g.DrawRectangle($pen, [single]$dx, [single]$dy, [single]$iw, [single]$ih); $pen.Dispose()
        }
    } elseif ($res -eq "hung" -or $res -eq "error") {
        $g.FillRectangle((SB (Fade (C "#ef4444") (0.22 * (Ease ($te / 0.5))))), [single]$dx, [single]$dy, [single]$iw, [single]$ih)
    }
    # Barcode area the answer came from: a blue glow.
    $bar = "$($kv['bar'])"
    $barC = $null
    if ($te -ge 0 -and $bar -match '^(\d+),(\d+),(\d+),(\d+)') {
        $l = & $mapX ([int]$Matches[1] / 10000.0); $tp = & $mapY ([int]$Matches[2] / 10000.0); $r = & $mapX ([int]$Matches[3] / 10000.0); $bt = & $mapY ([int]$Matches[4] / 10000.0)
        $blue = C "#38bdf8"; $al = (Ease ($te / 0.4)) * (0.55 + 0.25 * [Math]::Sin($t * 5))
        $g.FillRectangle((SB (Fade $blue (0.18 * $al))), [single]$l, [single]$tp, [single]($r - $l), [single]($bt - $tp))
        $pen = New-Object Drawing.Pen((Fade $blue $al), 3); $g.DrawRectangle($pen, [single]$l, [single]$tp, [single]($r - $l), [single]($bt - $tp)); $pen.Dispose()
        $barC = @((($l + $r) / 2), (($tp + $bt) / 2))
    }
    $g.Restore($state); $clip.Dispose()
    # The number strip: one slot per printed digit, gaps every four like the label.
    $n = if ($num) { $num.Length } else { 0 }
    $ups = "$($kv['ups'])"; $upsV = ""; $upsA = @()
    if ($ups) { $pp = $ups -split '\|'; $upsV = $pp[0]; if ($pp.Count -ge 2) { $upsA = @($pp[1] -split ',' | ForEach-Object { $v = 0; [void][int]::TryParse($_, [ref]$v); $v }) } }
    $showUps = $upsV -and ($te -lt 0 -or $res -eq "ups" -or -not $n)
    $sn = if ($te -ge 0 -and $n -and -not ($res -eq "ups")) { $n } elseif ($showUps) { $upsV.Length } else { 22 }
    $sx0 = $x + 20; $sw = $w - 40; $sy = $y + $h - $stripH; $groups = [Math]::Ceiling($sn / 4) - 1
    $slw = [Math]::Min(36.0, ($sw - 10 * $groups) / [Math]::Max(1, $sn)); $slh = [Math]::Min(48.0, $slw * 1.45)
    $totW = $slw * $sn + 10 * $groups; $sx0 += ($sw - $totW) / 2
    $cap = if ($te -ge 0 -and $res -eq "ups") { "UPS STICKER NUMBER" } elseif ($te -ge 0) { "DIGITS GATHERED" } elseif ($showUps) { "UPS STICKER: WHAT THE READS AGREE ON" } else { "DIGITS: WAITING FOR THE SCAN TO FINISH" }
    Txt $g $cap (AF 11.5 "Segoe UI Semibold") (SB $Dim) $sx0 ($sy - 20) $totW 16
    $slots = @(); $cf = AF ([Math]::Max(10.0, $slh * 0.62)) "Consolas"
    for ($k = 0; $k -lt $sn; $k++) {
        $qx = $sx0 + $k * $slw + 10 * [Math]::Floor($k / 4)
        $slots += , @($qx, $sy)
        FillRound $g (SB $Track) ($qx + 1) $sy ($slw - 2) $slh 6
    }
    if ($te -lt 0 -and -not $showUps) { Shimmer $g $sx0 $sy $totW $slh 6 1.8 $t 0.18 }
    if ($showUps) {
        for ($k = 0; $k -lt $sn; $k++) {
            $ch = $upsV[$k]; $col = if ($ch -eq '.') { $Dim } elseif ($k -lt $upsA.Count) { SureCol $upsA[$k] } else { $Fg }
            Txt $g "$(if ($ch -eq '.') { '?' } else { $ch })" $cf (SB $col) $slots[$k][0] ($sy + $slh * 0.12) $slw $slh $script:sfC
        }
    }
    $waveEnd = 0.0
    if ($te -ge 0 -and $n -and $res -ne "ups") {
        $byK = @{}; foreach ($bx in $boxes) { $byK[$bx.K] = $bx }
        $from0 = if ($barC) { $barC } else { @(($dx + $iw / 2), ($dy + $ih / 2)) }
        for ($k = 0; $k -lt $n; $k++) {
            $s = if ($k -lt $sure.Count) { $sure[$k] } else { 100 }; $col = SureCol $s
            $bx = $byK[$k]; $blank = $bx -and $bx.Blank
            $pk = 0.55 + 0.05 * $k; $fk = 1.05 + 0.06 * $k; $u = ($te - $fk) / 0.75; $waveEnd = $fk + 0.75
            $tx = $slots[$k][0]; $ty = $slots[$k][1]
            if ($bx) {
                $l = & $mapX $bx.L; $tp = & $mapY $bx.T; $r = & $mapX $bx.R; $bt = & $mapY $bx.B
                if ($te -ge $pk -and $u -lt 1) {
                    # The Digit Crop lights up on the label (a pop), then its place goes dark once it has flown.
                    $pop = [Math]::Exp(-($te - $pk) * 7); $gw = 3 * $pop
                    $state = $g.Save(); $g.SetClip((New-Object Drawing.RectangleF([single]$dx, [single]$dy, [single]$iw, [single]$ih)))
                    if ($u -gt 0) { $g.FillRectangle((SB (Fade $Bg 0.6)), [single]$l, [single]$tp, [single]($r - $l), [single]($bt - $tp)) }
                    $pen = New-Object Drawing.Pen((Fade $col (0.6 + 0.4 * $pop)), [single](2 + $gw)); $g.DrawRectangle($pen, [single]($l - $gw), [single]($tp - $gw), [single]($r - $l + 2 * $gw), [single]($bt - $tp + 2 * $gw)); $pen.Dispose()
                    $g.Restore($state)
                }
                if ($u -gt 0 -and $u -lt 1) {
                    $e = Ease $u; $arc = 70 * [Math]::Sin([Math]::PI * $u)
                    $fw = ($r - $l) + ($slw - 4 - ($r - $l)) * $e; $fh = ($bt - $tp) + ($slh - ($bt - $tp)) * $e
                    $fx = $l + ($tx + 2 - $l) * $e; $fy = $tp + ($ty - $tp) * $e - $arc
                    FillRound $g (SB (Fade $col 0.35)) ($fx - 4) ($fy - 4) ($fw + 8) ($fh + 8) 6
                    if ($img) {
                        $g.InterpolationMode = "HighQualityBilinear"
                        $src = New-Object Drawing.RectangleF([single]($bx.L * $img.Width), [single]($bx.T * $img.Height), [single](($bx.R - $bx.L) * $img.Width), [single](($bx.B - $bx.T) * $img.Height))
                        $g.DrawImage($img, (New-Object Drawing.RectangleF([single]$fx, [single]$fy, [single]$fw, [single]$fh)), $src, [Drawing.GraphicsUnit]::Pixel)
                    }
                    if ($u -gt 0.6) { Txt $g "$($num[$k])" $cf (SB (Fade $col (($u - 0.6) / 0.4))) $fx ($fy + $fh * 0.12) $fw $fh $script:sfC }
                }
            } elseif ($u -gt 0 -and $u -lt 1) {
                # No Digit Crop for this digit (read from a barcode): it flies out of the barcode area.
                $e = Ease $u; $arc = 50 * [Math]::Sin([Math]::PI * $u)
                Txt $g "$($num[$k])" $cf (SB (Fade $col (0.4 + 0.6 * $u))) ($from0[0] + ($tx - $from0[0]) * $e) ($from0[1] + ($ty - $from0[1]) * $e - $arc + $slh * 0.12) $slw $slh $script:sfC
            }
            if ($u -ge 1) {
                $land = [Math]::Exp(-($u - 1) * 6)
                FillRound $g (SB (Fade $col (0.16 + 0.3 * $land))) ($tx + 1) $ty ($slw - 2) $slh 6
                if ($blank) {
                    $pen = New-Object Drawing.Pen((C "#ef4444"), 3); $m = $slw * 0.25
                    $g.DrawLine($pen, [single]($tx + $m), [single]($ty + $m), [single]($tx + $slw - $m), [single]($ty + $slh - $m)); $g.DrawLine($pen, [single]($tx + $slw - $m), [single]($ty + $m), [single]($tx + $m), [single]($ty + $slh - $m)); $pen.Dispose()
                } else { Txt $g "$($num[$k])" $cf (SB $col) $tx ($ty + $slh * 0.12) $slw $slh $script:sfC }
            }
        }
    }
    # Words on the right: which scan, what it does now, the cleaned barcode area being tried, then the verdict.
    $cx = $dx + $iw + 24; $cw = $x + $w - 20 - $cx; $cy = $iy
    if ($cw -lt 60) { return }
    Txt $g (Words "$($kv['name'])") (AF 22 "Segoe UI Semibold") (SB (Fade $Fg $fa)) $cx $cy $cw 30
    $fr = "$($kv['frames'])"; $sc = "$($kv['secs'])"
    Txt $g ("$(if ($fr) { "$fr photos" })$(if ($fr -and $sc) { '  -  ' })$(if ($sc) { "$sc s" })") (AF 13) (SB $Dim) $cx ($cy + 32) $cw 18
    $cy += 58
    if ($te -lt 0) {
        $g.DrawString($phase, (AF 15), (SB $Fg), (New-Object Drawing.RectangleF([single]$cx, [single]$cy, [single]$cw, 42)), $script:sfW); $cy += 48
        $gap = 5; $segW = ($cw - 3 * $gap) / 4; $pv = Glide "th|$($sh.Id)" $pct 2.0
        for ($k = 0; $k -lt 4; $k++) {
            $qx = $cx + $k * ($segW + $gap)
            FillRound $g (SB $Track) $qx $cy $segW 10 5
            if ($k -lt $seg) { FillRound $g (SB $ac) $qx $cy $segW 10 5 }
            elseif ($k -eq $seg) { $f2 = [Math]::Max(0.08, (Clamp01 (($pv - $SegEdge[$k]) / ($SegEdge[$k + 1] - $SegEdge[$k])))); FillRound $g (SB $ac) $qx $cy ($segW * $f2) 10 5; Shimmer $g $qx $cy ($segW * $f2) 10 5 1.4 $t 0.45 }
            Txt $g $SegNames[$k] (AF 11) (SB $(if ($k -eq $seg) { $Fg } else { $Dim })) $qx ($cy + 13) $segW 16 $script:sfC
        }
        $cy += 40
        $s2 = "$($kv['step2'])" -split '\|'
        if ($sh.S2 -and $s2.Count -ge 7 -and $seg -ge 2) {
            $flash = [Math]::Exp(-($now - $sh.S2At).TotalSeconds * 4)
            $cap2 = "Photo $($s2[0]): barcode area $($s2[1]) of $($s2[2]), cleanup $($s2[3]) of $($s2[4]) ($($s2[5]))$(if ($s2[6] -eq '1') { ', Data Matrix' })"
            $g.DrawString($cap2, (AF 13), (SB $Dim), (New-Object Drawing.RectangleF([single]$cx, [single]$cy, [single]$cw, 36)), $script:sfW); $cy += 40
            $avail = $y + $h - $stripH - 30 - $cy
            if ($avail -gt 40) {
                $s2i = $sh.S2; $k2 = [Math]::Min($cw / $s2i.Width, $avail / $s2i.Height)
                $w2 = $s2i.Width * $k2; $h2 = $s2i.Height * $k2
                $g.InterpolationMode = $(if ($k2 -ge 2) { "NearestNeighbor" } else { "HighQualityBilinear" })
                $g.DrawImage($s2i, [single]$cx, [single]$cy, [single]$w2, [single]$h2)
                $pen = New-Object Drawing.Pen((Fade (C "#ef4444") (0.35 + 0.65 * $flash)), [single](2 + 3 * $flash)); $g.DrawRectangle($pen, [single]$cx, [single]$cy, [single]$w2, [single]$h2); $pen.Dispose()
                $ly = $cy + $h2 * (0.5 + 0.48 * [Math]::Sin($t * 3.1))
                $pen = New-Object Drawing.Pen((Fade (C "#fca5a5") 0.8), 2); $g.DrawLine($pen, [single]$cx, [single]$ly, [single]($cx + $w2), [single]$ly); $pen.Dispose()
            }
        } elseif ($upsV) {
            $rd = ($ups -split '\|'); Txt $g "UPS sticker found: $(if ($rd.Count -ge 3) { $rd[2] } else { '?' }) reads so far" (AF 14) (SB (C "#f59e0b")) $cx $cy $cw 20
        }
        return
    }
    # The verdict, once the digits have landed.
    $vt = $te - $(if ($res -eq "hung" -or $res -eq "error") { 0.3 } else { [Math]::Max(1.0, $waveEnd - 0.2) })
    if ($vt -lt 0) { Txt $g "Gathering the digits" (AF 15) (SB $Dim) $cx $cy $cw 22; return }
    $rk = "$($kv['rank'])"
    $vb = switch ($res) {
        "right" { @("RIGHT", "#22c55e") } "inlist" { @("IN THE LIST$(if ($rk) { " (#$rk)" })", "#f59e0b") } "wrong" { @("WRONG", "#ef4444") }
        "ups" { @("UPS STICKER", "#a16207") } "hung" { @("CUT OFF (TOO SLOW)", "#ef4444") } "error" { @("STOPPED BY AN ERROR", "#ef4444") } default { @("DONE", "#3b82f6") }
    }
    $pop = 1 + 0.35 * [Math]::Exp(-$vt * 7) * [Math]::Cos($vt * 18); $vc = C $vb[1]
    $bw2 = [Math]::Min($cw, 260.0) * $pop; $bh2 = 50 * $pop
    FillRound $g (SB (Fade $vc (Ease ($vt / 0.25)))) $cx ($cy + 25 - $bh2 / 2) $bw2 $bh2 12
    Txt $g $vb[0] (AF (22 * $pop) "Segoe UI Semibold") (SB ([Drawing.Color]::White)) $cx ($cy + 25 - 15 * $pop) $bw2 (34 * $pop) $script:sfC
    if ($res -eq "right") {
        for ($i = 0; $i -lt 14; $i++) {
            $an = $i * 0.4488 + 0.3; $d = 30 + 140 * (Ease ($vt / 0.9)); $al = 1 - (Clamp01 ($vt / 1.1))
            $g.FillEllipse((SB (Fade $(if ($i % 2) { $vc } else { C "#fde047" }) $al)), [single]($cx + $bw2 / 2 + $d * [Math]::Cos($an) - 4), [single]($cy + 25 + $d * 0.6 * [Math]::Sin($an) - 4), 8, 8)
        }
    }
    $cy += 66
    $top2 = "$($kv['top'])" -split '\|'
    if ($top2[0]) {
        $ta = Ease (($vt - 0.2) / 0.4)
        Txt $g "Top answer" (AF 12) (SB (Fade $Dim $ta)) $cx $cy $cw 16
        Txt $g $top2[0] (AF 17 "Consolas") (SB (Fade $Fg $ta)) $cx ($cy + 16) $cw 24
        if ($top2.Count -ge 2 -and $top2[1]) { Txt $g "$($top2[1])% sure$(if ($kv['how']) { "  -  $($kv['how'])" })" (AF 12) (SB (Fade $Dim $ta)) $cx ($cy + 42) $cw 18 }
    }
}

# CPU / memory / GPU rings, top right of the Animated view (owner, Dec 18: on every job's screen, whatever its live view).
function Anim-Rings($g, [int]$w) {
    $items = @(@("CPU", $script:vm.Cpu, "#60a5fa"), @("RAM", $script:vm.Mem, "#a78bfa"), @("GPU", 0, "#4b5563"))
    $r = 21; $step = 64; $x0 = $w - 28 - 3 * $step + 10; $top = 66
    for ($i = 0; $i -lt 3; $i++) {
        $cx = $x0 + $i * $step + $r
        $pt = New-Object Drawing.Pen($Track, 6); $g.DrawEllipse($pt, [single]($cx - $r), [single]$top, [single](2 * $r), [single](2 * $r)); $pt.Dispose()
        $sweep = 3.6 * [Math]::Max(0, [Math]::Min(100, $items[$i][1]))
        if ($sweep -gt 0) { $pv = New-Object Drawing.Pen((C $items[$i][2]), 6); $pv.StartCap = "Round"; $pv.EndCap = "Round"; $g.DrawArc($pv, [single]($cx - $r), [single]$top, [single](2 * $r), [single](2 * $r), -90, [single]$sweep); $pv.Dispose() }
        $v = if ($i -eq 2) { "off" } else { "$($items[$i][1])%" }
        Txt $g $v (AF 12 "Segoe UI Semibold") (SB $Fg) ($cx - $r) ($top + $r - 9) (2 * $r) 18 $script:sfC
        Txt $g $items[$i][0] (AF 11 "Segoe UI Semibold") (SB $Dim) ($cx - 30) ($top + 2 * $r + 2) 60 16 $script:sfC
    }
}
# Stage strip + stage view (Dec 18): the job's steps (live/stages.txt), the gradle task running now (live/build.txt) and
# the box's own numbers (live/sys.txt: memory, CPU, the biggest processes, quiet time). Display only; every file is
# read size-capped as plain ASCII like the rest of live/.
function Read-StageInfo {
    $o = @{ Names = @(); Now = 0; Task = ""; Mem = ""; Cpu = ""; Top = @(); Quiet = "" }
    foreach ($l in @(Read-LiveText "stages.txt" 2048)) {
        $k, $v = $l -split '=', 2
        if ($null -eq $v) { continue }
        if ($k -eq "stages") { $o.Names = @($v -split '\|' | Where-Object { $_ } | Select-Object -First 10 | ForEach-Object { $_.Substring(0, [Math]::Min(40, $_.Length)) }) }
        elseif ($k -eq "now") { $n = 0; if ([int]::TryParse($v, [ref]$n)) { $o.Now = $n } }
    }
    foreach ($l in @(Read-LiveText "build.txt" 1024)) {
        if ($l -match '^task=(.{1,120})$') { $o.Task = $Matches[1] }
    }
    if ($o.Task) {
        if (-not $script:bldSeen.Count -or $script:bldSeen[0].Task -ne $o.Task) {
            $script:bldSeen.Insert(0, @{ Task = $o.Task; At = (NowT) })
            while ($script:bldSeen.Count -gt 8) { $script:bldSeen.RemoveAt($script:bldSeen.Count - 1) }
        }
    }
    foreach ($l in @(Read-LiveText "sys.txt" 4096)) {
        if ($l -notmatch '^memory=') { continue }
        foreach ($part in ($l -split ';')) {
            $p = $part.Trim()
            if ($p -match '^memory=(.{1,60}?)(,|$)') { $o.Mem = $Matches[1] }
            if ($p -match 'cpu (\d{1,3})%') { $o.Cpu = $Matches[1] }
            if ($p -match '^top (.{1,200})$') { $o.Top = @($Matches[1] -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ } | Select-Object -First 6) }
            if ($p -match '^quiet (\d{1,7}) s') { $o.Quiet = $Matches[1] }
        }
        break
    }
    if (-not $o.Names.Count -and -not $o.Task -and -not $o.Mem) { return $null }
    $o
}
# The job's steps as chips: done = tick, the running one pulses in the job's colour, the rest wait dimmed.
function Anim-StageStrip($g, [double]$x, [double]$y, [double]$aw, $si2, [double]$t) {
    $n = $si2.Names.Count; if (-not $n) { return 0 }
    $gap = 8; $cw = ($aw - $gap * ($n - 1)) / $n; $ch = 30; $ac = $script:acc
    for ($i = 0; $i -lt $n; $i++) {
        $cx = $x + $i * ($cw + $gap); $k = $i + 1
        if ($k -lt $si2.Now) { FillRound $g (SB (Mix $Track (C "#22c55e") 0.25)) $cx $y $cw $ch 15; $col = $Fg; Mark $g "ok" ($cx + 8) ($y + 7) 16 1 }
        elseif ($k -eq $si2.Now) { FillRound $g (SB (Fade $ac (0.55 + 0.3 * [Math]::Sin($t * 3.2)))) $cx $y $cw $ch 15; $col = [Drawing.Color]::White }
        else { FillRound $g (SB $Track) $cx $y $cw $ch 15; $col = $Dim }
        Txt $g $si2.Names[$i] (AF 12.5 "Segoe UI Semibold") (SB $col) ($cx + 28) ($y + 7) ($cw - 34) 18
    }
    $ch + 10
}
# A job step with no pictures of its own (gradle starting / compiling, a guard, a decision): what it is doing
# right now in big type, the build tasks as they start, and what the box is busy with.
function Anim-StageView($g, [double]$x, [double]$y, [double]$aw, [double]$ah, $si2, [double]$t, $now) {
    $ac = $script:acc
    Card $g $x $y $aw $ah
    $cur = if ($si2 -and $si2.Now -ge 1 -and $si2.Now -le $si2.Names.Count) { $si2.Names[$si2.Now - 1] } else { $stage.Text }
    Txt $g "NOW" (AF 12 "Segoe UI Semibold") (SB $ac) ($x + 20) ($y + 16) 200 18
    Txt $g $cur (AF 30 "Segoe UI Semibold") (SB $Fg) ($x + 20) ($y + 36) ($aw - 40) 42
    $ly = $y + 92; $lw = [Math]::Floor(($aw - 60) * 0.58); $rx = $x + 40 + $lw
    if ($script:bldSeen.Count) {
        Txt $g "BUILD STEPS (gradle)" (AF 12 "Segoe UI Semibold") (SB $Dim) ($x + 20) $ly 300 18
        $ry = $ly + 24
        for ($i = 0; $i -lt $script:bldSeen.Count -and $ry -lt $y + $ah - 30; $i++) {
            $b = $script:bldSeen[$i]; $age = [Math]::Max(0, [int]($now - $b.At).TotalSeconds)
            if ($i -eq 0) {
                FillRound $g (SB (Fade $ac (0.22 + 0.1 * [Math]::Sin($t * 3)))) ($x + 14) ($ry - 3) $lw 30 10
                Txt $g $b.Task (AF 17 "Consolas") (SB $Fg) ($x + 24) $ry ($lw - 90) 24
                Txt $g "$age s" (AF 14) (SB $Fg) ($x + 14) ($ry + 2) ($lw - 10) 22 $script:sfR
                $ry += 36
            } else {
                Txt $g $b.Task (AF 14 "Consolas") (SB (Fade $Dim (1 - 0.1 * $i))) ($x + 24) $ry ($lw - 90) 20
                Mark $g "ok" ($x + $lw - 30) ($ry + 2) 14 (1 - 0.1 * $i)
                $ry += 26
            }
        }
    } else {
        # No build tasks: the step itself, with a slow scan bar so a frozen window is told apart from a quiet job.
        $ph = ($t * 0.35) % 1
        FillRound $g (SB $Track) ($x + 20) ($ly + 10) $lw 10 5
        FillRound $g (SB $ac) ($x + 20 + ($lw - 80) * (0.5 - 0.5 * [Math]::Cos($ph * 2 * [Math]::PI))) ($ly + 10) 80 10 5
        Txt $g $stage.Text (AF 15) (SB $Dim) ($x + 20) ($ly + 32) $lw 22
    }
    if ($si2 -and ($si2.Mem -or $si2.Top.Count)) {
        Txt $g "IN THE BOX" (AF 12 "Segoe UI Semibold") (SB $Dim) $rx $ly 200 18
        $ry = $ly + 24
        if ($si2.Cpu) { Txt $g "CPU $($si2.Cpu)%" (AF 18 "Segoe UI Semibold") (SB $Fg) $rx $ry ($aw - $lw - 70) 26; $ry += 30 }
        if ($si2.Mem) { Txt $g "Memory $($si2.Mem)" (AF 14) (SB $Fg) $rx $ry ($aw - $lw - 70) 22; $ry += 28 }
        foreach ($p in $si2.Top) {
            if ($ry -gt $y + $ah - 50) { break }
            Txt $g $p (AF 14 "Consolas") (SB $Dim) $rx $ry ($aw - $lw - 70) 20; $ry += 22
        }
        if ($si2.Quiet) {
            $qc = if ([int]$si2.Quiet -ge 900) { C "#f59e0b" } else { $Dim }
            Txt $g "No new output for $($si2.Quiet) s" (AF 13) (SB $qc) $rx ($y + $ah - 34) ($aw - $lw - 70) 20
        }
    }
}
function Paint-Anim($g, [int]$w, [int]$h) {
    $now = NowT
    $script:dt = if ($script:lastFrame) { [Math]::Max(0.0, [Math]::Min(0.25, ($now - $script:lastFrame).TotalSeconds)) } else { 0.05 }
    $script:lastFrame = $now
    $t = ($now - $now.Date).TotalSeconds
    $g.SmoothingMode = "AntiAlias"; $g.TextRenderingHint = "AntiAliasGridFit"; $g.Clear($Bg)
    $ac = $script:acc
    # A slow breathing glow in the job's colour behind everything.
    $gp = New-Object Drawing.Drawing2D.GraphicsPath; $gp.AddEllipse([single](-$w * 0.35), [single](-$h * 0.7), [single]($w * 1.1), [single]($h * 1.15))
    $pg = New-Object Drawing.Drawing2D.PathGradientBrush($gp); $pg.CenterColor = Fade $ac (0.10 + 0.04 * [Math]::Sin($t * 0.9)); $pg.SurroundColors = [Drawing.Color[]]@((Fade $ac 0))
    $g.FillPath($pg, $gp); $pg.Dispose(); $gp.Dispose()
    Anim-Rings $g $w
    if ($script:viewSt -ne "job") { Anim-Idle $g $w $h $t; return }
    $pad = 28; $btnRoom = 230
    Txt $g $kindL.Text (AF 14 "Segoe UI Semibold") (SB $ac) $pad 22 ($w - 2 * $pad - $btnRoom) 20
    Txt $g ($title.Text -replace '^Running: ', '') (AF 36 "Segoe UI Semibold") (SB $Fg) ($pad - 2) 42 ($w - 2 * $pad - $btnRoom) 50
    Txt $g $stage.Text (AF 18) (SB $Dim) $pad 94 ($w - 2 * $pad - $btnRoom) 28
    # The big progress bar: glides to each new value, a shimmer runs across it; no estimate = a sweeping glow.
    $bx = $pad; $by = 136; $bw = $w - 2 * $pad; $bh = 30
    $goal = [double]$script:barGoal
    if ($script:barTyp -gt 0 -and $script:jobT) { $goal = [Math]::Min(0.95, ($now - $script:jobT).TotalSeconds / $script:barTyp) }
    FillRound $g (SB $Track) $bx $by $bw $bh 15
    if ($goal -lt 0) {
        $ph = ($t * 0.45) % 2; $pos = if ($ph -lt 1) { $ph } else { 2 - $ph }; $pos = (1 - [Math]::Cos($pos * [Math]::PI)) / 2
        $sw = $bw * 0.24
        $state = $g.Save(); $p = RoundPath $bx $by $bw $bh 15; $g.SetClip($p)
        $sx = $bx + ($bw - $sw) * $pos
        $lg = New-Object Drawing.Drawing2D.LinearGradientBrush((New-Object Drawing.RectangleF([single]$sx, [single]$by, [single]$sw, [single]$bh)), $ac, $ac, [single]0)
        $cb = New-Object Drawing.Drawing2D.ColorBlend(3); $cb.Colors = [Drawing.Color[]]@((Fade $ac 0), $ac, (Fade $ac 0)); $cb.Positions = [single[]]@(0, 0.5, 1); $lg.InterpolationColors = $cb
        $g.FillRectangle($lg, [single]$sx, [single]$by, [single]$sw, [single]$bh); $lg.Dispose(); $p.Dispose(); $g.Restore($state)
        Txt $g "no time estimate yet" (AF 14) (SB $Fg) ($bx + 14) ($by + 6) ($bw - 28) 20 $script:sfR
    } else {
        $v = Glide "bar" $goal 1.4
        $fw = [Math]::Max($bh, $bw * $v)
        $lg = New-Object Drawing.Drawing2D.LinearGradientBrush((New-Object Drawing.RectangleF([single]$bx, [single]$by, [single]$fw, [single]$bh)), (Mix $ac $Bg 0.45), $ac, [single]0)
        FillRound $g $lg $bx $by $fw $bh 15; $lg.Dispose()
        Shimmer $g $bx $by $fw $bh 15 2.2 $t 0.28
        $pt = "{0}%" -f [int][Math]::Floor(100 * $v)
        if ($fw -gt 90) { Txt $g $pt (AF 16 "Segoe UI Semibold") (SB ([Drawing.Color]::White)) $bx ($by + 4) ($fw - 14) 22 $script:sfR }
        else { Txt $g $pt (AF 16 "Segoe UI Semibold") (SB $Fg) ($bx + $fw + 10) ($by + 4) 80 22 }
    }
    # The live timer: ticks every second; the estimate beside it.
    $el = if ($script:jobT) { $now - $script:jobT } else { [TimeSpan]::Zero }; if ($el.Ticks -lt 0) { $el = [TimeSpan]::Zero }
    $clock = "{0}:{1:00}:{2:00}" -f [int][Math]::Floor($el.TotalHours), $el.Minutes, $el.Seconds
    $cf = AF 40 "Segoe UI Semibold"; Txt $g $clock $cf (SB $Fg) ($pad - 2) 176 300 54
    $cwid = $g.MeasureString($clock, $cf).Width
    Txt $g $script:estText (AF 16) (SB $Dim) ($pad + $cwid + 16) 196 ($w - 2 * $pad - $cwid - 16) 24
    # Body: number tiles, then the job's own moving picture.
    $kv = $script:liveKv; $top = 248
    $tiles = New-Object System.Collections.ArrayList
    foreach ($k in @($kv.Keys | Where-Object { $_ -match '^stat\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] })) {
        $p = $kv[$k] -split '\|', 3
        [void]$tiles.Add(@{ Label = $p[0]; Value = $(if ($p.Count -ge 2) { $p[1] } else { "" }); Col = $(if ($p.Count -ge 3 -and $p[2] -match '^#[0-9a-fA-F]{6}$') { C $p[2] } else { $Fg }) })
    }
    $si = $script:scanInfo; $ti = $script:tickInfo
    Theatre-Step $now; $th = $si -and $script:thShow
    if (-not $tiles.Count -and $si -and $si.Total -gt 0 -and -not $th) {
        [void]$tiles.Add(@{ Label = "Scans finished"; Value = "$([Math]::Max(0, $si.Written)) of $($si.Total)"; Col = $Fg })
        [void]$tiles.Add(@{ Label = "Running now"; Value = "$($si.Running)"; Col = $ac })
        [void]$tiles.Add(@{ Label = "Cut off (too slow)"; Value = "$($si.Hung.Count)"; Col = $(if ($si.Hung.Count) { C "#f87171" } else { $Dim }) })
    }
    $top += Anim-Tiles $g $pad $top ($w - 2 * $pad) $tiles $now
    $sg = $script:stageInfo
    if ($sg -and $sg.Names.Count) { $top += Anim-StageStrip $g $pad $top ($w - 2 * $pad) $sg $t }
    $top += 2; $bodyH = $h - $top - 20; $bodyW = $w - 2 * $pad
    if ($bodyH -lt 80) { return }
    $curves = Read-Curves $kv
    $panels = @($kv.Keys | Where-Object { $_ -match '^panel\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] } | Where-Object { -not ($curves.Count -and $kv[$_] -like "curve*") })
    # focus=panels (training's practice wall, the final fit's exam walls, guards): the job's real pictures get the big
    # left side, its curves (else test ticks) the right.
    $focus = $kv["focus"] -eq "panels" -and $panels.Count -and -not ($si -and ($si.Total -gt 0 -or $si.Stages.Count))
    if ($focus) { $left = "panels"; $right = if ($curves.Count) { "curves" } elseif ($ti) { "ticks" } else { "" } }
    else {
    $left = if ($si -and ($si.Total -gt 0 -or $si.Stages.Count)) { "scans" } elseif ($curves.Count) { "curves" } elseif ($panels.Count) { "panels" } else { "" }
    $right = if ($ti) { "ticks" } elseif ($panels.Count -and $left -ne "panels") { "panels" } else { "" }
    }
    $rw = if ($left -and $right) { [Math]::Floor($bodyW * 0.38) } elseif ($right) { $bodyW } else { 0 }
    $lw = if ($left) { $bodyW - $rw - $(if ($rw) { 16 } else { 0 }) } else { 0 }
    if ($left -eq "scans" -and $th) {
        # A scan job with a label on stage: the Label Theatre on the left, the scan list beside it (no test ticks).
        $thW = [Math]::Floor($bodyW * 0.64); $right = ""
        Anim-Theatre $g $pad $top $thW $bodyH $now $t
        Anim-Scans $g ($pad + $thW + 16) $top ($bodyW - $thW - 16) $bodyH $now $t
    }
    elseif ($left -eq "scans") { Anim-Scans $g $pad $top $lw $bodyH $now $t }
    elseif ($left -eq "curves") { Anim-Curves $g $pad $top $lw $bodyH $curves $t }
    if ($right -eq "ticks") { Anim-Ticks $g ($w - $pad - $rw) $top $rw $bodyH $now $t }
    if ($right -eq "curves") { Anim-Curves $g ($w - $pad - $rw) $top $rw $bodyH $curves $t }
    if ("panels" -in @($left, $right)) {
        $px = if ($left -eq "panels") { $pad } else { $w - $pad - $rw }; $pw = if ($left -eq "panels") { $lw } else { $rw }
        $kv2 = @{}; $i = 0; foreach ($k in ($panels | Select-Object -First $(if ($left -eq "panels") { 6 } else { 2 }))) { $kv2["panel.$i"] = $kv[$k]; $i++ }
        $state = $g.Save(); $g.TranslateTransform([single]$px, [single]$top); $g.SetClip((New-Object Drawing.RectangleF(0, 0, [single]$pw, [single]$bodyH)))
        Paint-Live $g ([int]$pw) ([int]$bodyH) $kv2 -NoClear; $g.Restore($state)
    }
    if (-not $left -and -not $right) { Anim-StageView $g $pad $top $bodyW $bodyH $sg $t $now }
}

# Classic view for jobs without pictures or numbers of their own: the scans and tests feeds as plain cards.
function Paint-Fallback($g, [int]$w, [int]$h, [int]$y0) {
    $si = $script:scanInfo; $ti = $script:tickInfo; $y = $y0
    $hb = SB (C "#c5cfdc"); $hf = AF 12 "Segoe UI Semibold"; $tf = AF 13.5
    if ($si) {
        $n = [Math]::Min(8, $si.Stages.Count); $ch2 = 62 + 30 * [Math]::Max(1, $n) + $(if ($si.Hung.Count) { 26 } else { 0 })
        Card $g 0 $y ($w - 1) $ch2
        Txt $g "SCANS" $hf $hb 14 ($y + 12) 200 18
        Txt $g ("Finished $([Math]::Max(0, $si.Written)) of $([Math]::Max(0, $si.Total))   -   running now: $($si.Running)") $tf (SB $Fg) 14 ($y + 34) ($w - 28) 20
        if (-not $n) { Txt $g "Waiting for the next scan" $tf (SB $Dim) 14 ($y + 62) ($w - 28) 20 }
        $segW = ($w * 0.34 - 18) / 4
        for ($i = 0; $i -lt $n; $i++) {
            $s = $si.Stages[$i]; $ry = $y + 62 + 30 * $i; $seg = SegOf $s.Phase $s.Pct
            Txt $g (Words $s.Name) $tf (SB $Fg) 14 $ry ($w * 0.30 - 14) 20
            for ($k = 0; $k -lt 4; $k++) {
                $sx = $w * 0.30 + $k * ($segW + 6)
                FillRound $g (SB $Track) $sx ($ry + 5) $segW 10 5
                $fr = if ($k -lt $seg) { 1.0 } elseif ($k -eq $seg) { [Math]::Max(0.08, [Math]::Min(1.0, ($s.Pct - $SegEdge[$k]) / ($SegEdge[$k + 1] - $SegEdge[$k]))) } else { 0 }
                if ($fr -gt 0) { FillRound $g (SB $script:acc) $sx ($ry + 5) ($segW * $fr) 10 5 }
            }
            Txt $g ("$($s.Pct)%  $($s.Phase)") $tf (SB $Dim) ($w * 0.66) $ry ($w * 0.34 - 14) 20
        }
        if ($si.Hung.Count) { Txt $g ("Cut off (too slow): " + ($si.Hung -join ", ")) $tf (SB (C "#f87171")) 14 ($y + $ch2 - 28) ($w - 28) 20 }
        $y += $ch2 + 12
    }
    if ($ti -and $h - $y -gt 90) {
        $ch2 = $h - $y - 1
        Card $g 0 $y ($w - 1) $ch2
        Txt $g "TESTS" $hf $hb 14 ($y + 12) 200 18
        Txt $g "Passed $($ti.Ok)" $tf (SB (C "#4ade80")) 14 ($y + 34) 160 20
        Txt $g "Failed $($ti.Failed)" $tf (SB $(if ($ti.Failed) { C "#f87171" } else { $Dim })) 180 ($y + 34) 160 20
        Txt $g "Skipped $($ti.Skipped)" $tf (SB $Dim) 346 ($y + 34) 160 20
        $rows = [Math]::Min($ti.Ticks.Count, [Math]::Floor(($ch2 - 66) / 26))
        for ($i = 0; $i -lt $rows; $i++) {
            $tk = $ti.Ticks[$ti.Ticks.Count - 1 - $i]; $ry = $y + 64 + 26 * $i
            Mark $g $tk.Res 14 $ry 18 1.0
            Txt $g ((Words $tk.Name) + "   (" + (Words ($tk.Cls -replace '^.*\.', '' -replace 'Test$', '')) + ")") $tf (SB $Fg) 40 $ry ($w - 54) 20
        }
    }
}

# Typical time per job kind (median of finished jobs) for the progress bar.
# Jobs with the same settings first (a photo test can take 2 minutes or 4 hours); else the kind's
# median, marked as rough. Returns @(seconds, sameSettings).
function Typical($hist, $kind, $sig) {
    foreach ($same in $true, $false) {
        $d = @($hist | Where-Object { $_.Kind -eq $kind -and $_.Ok -and (-not $same -or ($sig -and $_.Sig -eq $sig)) } | ForEach-Object { $_.Took.TotalSeconds } | Sort-Object)
        if ($d.Count) { return @($d[[int][Math]::Floor($d.Count / 2)], $same) }
    }
    @(0, $false)
}

$script:logText = $null; $script:histKey = $null
function Refresh {
    $st = KeyValues "$Status\status.txt"
    $script:liveKv = if ($st["STATE"] -eq "job") { Read-Live } else { @{} }
    $script:viewSt = "other"; $script:scanInfo = $null; $script:tickInfo = $null; $script:stageInfo = $null
    if ($st["STATE"] -ne "job") { $kindL.Text = ""; $script:acc = C "#3b82f6" }
    try { $script:vm = Read-Vm } catch { }
    $now = [DateTime]::Now
    $hist = @(Lines "$Status\history.txt" | Where-Object { $_ } | ForEach-Object {
        $p = $_ -split '\|', 6
        if ($p.Count -eq 5) { $p = @($p[0], $p[1], $p[2], $p[3], "", $p[4]) }   # lines from before v10: no settings
        if ($p.Count -eq 6) {
            $s = ParseTime $p[0]; $e = ParseTime $p[1]
            if ($s -and $e) { [pscustomobject]@{ Start = $s; Took = $e - $s; Id = $p[2]; Kind = $p[3]; Sig = $p[4]; Result = $p[5]; Ok = $p[5] -like "done*" } }
        }
    })
    $updated = ParseTime $st["UPDATED"]
    $inJob = $st["STATE"] -eq "job"
    if (-not $Check) { Chime-OnFinish $hist; try { Shutdown-Guard $inJob } catch { } }
    $inBox = $inJob -and $st["STAGE"] -eq "In the box"
    $stale = -not $updated -or (-not $inBox -and ($now - $updated).TotalMinutes -gt 3)

    if (-not $st.Count) {
        $light.Tag = [Drawing.Color]::Gray; $title.Text = "No status yet"
        $stage.Text = "The runner hasn't written its status (it starts with Windows; give it a minute)."
        $bar.Tag = 0.0; $time.Text = ""
    } elseif ($st["ENABLED"] -ne "yes") {
        $light.Tag = (C "#ef4444"); $title.Text = "Runner is off"; $stage.Text = "Re-run the installer line to turn it back on."
        $bar.Tag = 0.0; $time.Text = ""
    } elseif ($stale) {
        $light.Tag = (C "#f59e0b"); $title.Text = "Runner not responding"
        $stage.Text = "No update for $(Span ($now - $updated)). After a restart it takes a minute; otherwise check Task Scheduler > LabelRescue > Helper."
        $bar.Tag = 0.0; $time.Text = ""
    } elseif ($inJob) {
        $script:acc = C $(if ($Accent.ContainsKey($st['KIND'])) { $Accent[$st['KIND']] } else { "#3b82f6" })
        $light.Tag = $script:acc; $kindL.ForeColor = $script:acc
        $kindL.Text = $(if ($KindGroup.ContainsKey($st['KIND'])) { $KindGroup[$st['KIND']] } else { "JOB" })
        $title.Text = "Running: $(KindName $st['KIND'] $st['SIG'])"
        $step = $st["STAGE"]
        if ($inBox) {
            $box = @(Lines "$State\jobs\selftest.txt" 8192 | Where-Object { $_ })
            $step = if ($box -contains "SEAL OK") { "Running the job in the sealed box" }
                    elseif (@($box | Where-Object { $_ -like "UNSAFE*" }).Count) { "Box stopped: $(($box | Where-Object { $_ -like 'UNSAFE*' })[0])" }
                    else { "Starting the sealed box (import + seal self-test, a few minutes)" }
        }
        if ($script:liveKv["step"]) { $step = $script:liveKv["step"] }
        $jk = "$($st['JOB'])|$($st['JOBSTART'])"
        if ($jk -ne $script:twJob) { Reset-Anim; $script:twJob = $jk }
        $script:scanInfo = Read-Scans; Read-Theatre; $script:tickInfo = Read-Ticks; Feed-Ticks $script:tickInfo; $script:stageInfo = Read-StageInfo
        $stage.Text = $step
        $js = ParseTime $st["JOBSTART"]; $el = if ($js) { $now - $js } else { [TimeSpan]::Zero }
        $t2 = Typical $hist $st["KIND"] $st["SIG"]; $typ = $t2[0]
        $lp = 0.0
        if ($script:liveKv["progress"] -and [double]::TryParse($script:liveKv["progress"], [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$lp)) {
            # The job's own count (labels, epochs): time left from its pace so far.
            $bar.Tag = [Math]::Max(0.0, [Math]::Min(1.0, [double]$lp)); $time.Text = "Running for $(Span $el)  -  $([int](100 * $bar.Tag))% done (from the job itself)"
            if ($lp -ge 0.03 -and $lp -lt 1) { $time.Text += ", about $(Span ([TimeSpan]::FromSeconds($el.TotalSeconds * (1 - $lp) / $lp))) left at this pace" }
        } elseif ($typ -gt 0) {
            $bar.Tag = [Math]::Min(0.95, $el.TotalSeconds / $typ)
            $left = [TimeSpan]::FromSeconds([Math]::Max(0.0, [double]$typ - $el.TotalSeconds))
            $how = if ($t2[1]) { "jobs like this usually take" } else { "this kind varies a lot; rough guess" }
            $time.Text = "Running for $(Span $el)  -  $how $(Span ([TimeSpan]::FromSeconds($typ)))" + $(if ($left.TotalSeconds -gt 0) { ", about $(Span $left) left" } else { ", taking longer than usual" })
        } else {
            $bar.Tag = -1.0; $time.Text = "Running for $(Span $el)  -  first job of this kind: no time estimate yet"
        }
        $script:viewSt = "job"; $script:jobT = $js; $script:barGoal = [double]$bar.Tag
        $script:barTyp = if (-not $script:liveKv["progress"] -and $typ -gt 0) { [double]$typ } else { 0.0 }
        $script:estText = $time.Text -replace '^Running for .*?  -  ', ''
    } elseif ($st["STAGE"] -like "Problem:*") {
        $light.Tag = (C "#f59e0b"); $title.Text = "Runner has a problem"
        $stage.Text = $st["STAGE"].Substring(9).Trim() + "  (it retries every 30 s)"
        $bar.Tag = 0.0; $time.Text = "Since $(Span ($now - (ParseTime $st['STAGESTART']))) ago"
    } else {
        $last = if ($hist.Count) { $hist[-1] } else { $null }
        if ($last -and -not $last.Ok -and ($now - $last.Start).TotalHours -lt 24) {
            $light.Tag = (C "#ef4444"); $title.Text = "Idle  -  last job failed"
        } elseif ($last) { $light.Tag = (C "#22c55e"); $title.Text = "Idle  -  last job done" }
        else { $light.Tag = [Drawing.Color]::Gray; $title.Text = "Idle" }
        $stage.Text = "Waiting for jobs (checks every 30 s)"
        $bar.Tag = 0.0
        $time.Text = if ($last) { "Last: $(KindName $last.Kind $last.Sig), finished $(Span ($now - $last.Start - $last.Took)) ago" } else { "" }
    }
    if ($light.Tag -ne $script:lastLight) { $script:lastLight = $light.Tag; $light.Invalidate() }; $bar.Invalidate(); $live.Invalidate(); $rings.Invalidate()

    if ($st.Count) {
        $at = ParseTime $st["AUDITTIME"]
        $aud = if ($st["AUDIT"] -eq "PASS") { "Safety audit: OK" } else { "Safety audit: $($st['AUDIT'])" }
        if ($at) { $aud += " ($(Span ($now - $at)) ago)" }
        $leftToday = [Math]::Max(0, [int]$st["LIMIT"] - [int]$st["TODAY"])
        $checks.Text = "CHECKS`nRunner: $(if ($st['ENABLED'] -eq 'yes') { 'on' } else { 'OFF' })`n$aud`nJobs left today: $leftToday of $($st['LIMIT'])"
        $checks.ForeColor = if ($st["AUDIT"] -eq "PASS" -or $st["AUDIT"] -eq "none yet") { $Fg } else { C "#f87171" }
    } else { $checks.Text = "" }

    $key = "$($hist.Count)"
    if ($key -ne $script:histKey) {
        $script:histKey = $key; $list.BeginUpdate(); $list.Items.Clear()
        foreach ($h in ($hist | Select-Object -Last 200 | Sort-Object Start -Descending)) {
            $it = New-Object Windows.Forms.ListViewItem($h.Start.ToString("MMM d  HH:mm"))
            [void]$it.SubItems.Add((KindName $h.Kind $h.Sig)); [void]$it.SubItems.Add((Span $h.Took)); [void]$it.SubItems.Add($h.Result); $it.ToolTipText = "$(KindName $h.Kind $h.Sig)  -  $(Span $h.Took)  -  $($h.Result)"
            $it.ForeColor = if ($h.Ok) { C "#4ade80" } else { C "#f87171" }
            [void]$list.Items.Add($it)
        }
        $list.EndUpdate()
    }

    $lt = @(Lines "$Status\log.txt" | Where-Object { $_ }) -join "`r`n"
    if ($lt -ne $script:logText) { $script:logText = $lt; $log.Text = $lt; $log.SelectionStart = $log.Text.Length; $log.ScrollToCaret() }
}

if ($Check) { Refresh; "TITLE $($title.Text)"; "STAGE $($stage.Text)"; "CHECKS $($checks.Text -replace "^CHECKS`n", '' -replace "`n", '     ')"; "RINGS $($script:vm.Cpu) $($script:vm.Mem)"; "LIVE $($script:liveKv.Count)"; "JOBS $($list.Items.Count)"; "LOG $($log.Lines.Count)"
    if ($Shot) {
        # CI pictures of both views from the fake status files (the Animated one after ~4.5 s of motion).
        foreach ($mode in "animated", "classic") {
            try {
                $script:animErr = $null
                if ($mode -eq "animated") {
                    $bmp = New-Object Drawing.Bitmap(1256, 820); $gr = [Drawing.Graphics]::FromImage($bmp); $t0 = [DateTime]::Now
                    for ($i = 0; $i -lt 90; $i++) { $script:fakeNow = $t0.AddMilliseconds(50 * $i); Paint-Anim $gr 1256 820 }
                    $gr.Dispose(); $script:fakeNow = $null
                } else {
                    $script:animOn = $false; Apply-View
                    $bmp = New-Object Drawing.Bitmap($live.Width, $live.Height); $gr = [Drawing.Graphics]::FromImage($bmp); $gr.Clear($Bg); Paint-Live $gr $live.Width $live.Height; $gr.Dispose()
                }
                if ($script:animErr) { throw $script:animErr }
                $bmp.Save("$Shot-$mode.png", [Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose(); "SHOT OK $Shot-$mode.png"
            } catch { "SHOT FAIL $mode $($_.Exception.Message) $($_.InvocationInfo.ScriptLineNumber)" }
        }
    }
    return }
# A chime when a job finishes (owner, Dec 6): three rising notes when it went well, two falling
# ones when it didn't. Made here as a tiny WAV in memory (no sound files).
function Make-Chime([double[]]$notes) {
    $rate = 22050; $per = [int]($rate * 0.16); $n = $per * $notes.Count + [int]($rate * 0.25)
    $ms = New-Object IO.MemoryStream; $w = New-Object IO.BinaryWriter($ms)
    $w.Write([Text.Encoding]::ASCII.GetBytes("RIFF")); $w.Write([int](36 + 2 * $n)); $w.Write([Text.Encoding]::ASCII.GetBytes("WAVEfmt "))
    $w.Write([int]16); $w.Write([int16]1); $w.Write([int16]1); $w.Write([int]$rate); $w.Write([int](2 * $rate)); $w.Write([int16]2); $w.Write([int16]16)
    $w.Write([Text.Encoding]::ASCII.GetBytes("data")); $w.Write([int](2 * $n))
    for ($i = 0; $i -lt $n; $i++) {
        $v = 0.0
        for ($k = 0; $k -lt $notes.Count; $k++) {
            $t = ($i - $k * $per) / $rate
            if ($t -ge 0) { $v += [Math]::Sin(2 * [Math]::PI * $notes[$k] * $t) * [Math]::Exp(-5 * $t) * 0.22 }
        }
        $w.Write([int16]([Math]::Max(-1.0, [Math]::Min(1.0, [double]$v)) * 32000))
    }
    $w.Flush(); $ms.Position = 0; New-Object Media.SoundPlayer($ms)
}
$script:chimeOk = $null; $script:chimeBad = $null; $script:lastDone = $null
function Chime-OnFinish($hist) {
    $last = @($hist | Sort-Object { $_.Start + $_.Took } | Select-Object -Last 1)
    $key = if ($last.Count) { "$($last[0].Id)|$($last[0].Took)" } else { "" }
    if ($null -ne $script:lastDone -and $key -and $key -ne $script:lastDone) {
        try {
            if (-not $script:chimeOk) { $script:chimeOk = Make-Chime @(784, 988, 1319); $script:chimeBad = Make-Chime @(523, 392) }
            if ($last[0].Ok) { $script:chimeOk.Play() } else { $script:chimeBad.Play() }
        } catch { }
        try { if (-not $f.Visible) { Show-FromTray } } catch { }   # a finished job brings the window back
    }
    $script:lastDone = $key
}
# While a job runs, a shutdown or restart asks first: Windows shows "Label Rescue job running" and
# the owner can still choose to shut down anyway (nothing can truly block a shutdown).
Add-Type -Namespace LR -Name Shut -MemberDefinition '[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern bool ShutdownBlockReasonCreate(IntPtr h, string r); [DllImport("user32.dll")] public static extern bool ShutdownBlockReasonDestroy(IntPtr h);'
$script:blocking = $false
function Shutdown-Guard([bool]$inJob) {
    if ($inJob -and -not $script:blocking) { $script:blocking = [LR.Shut]::ShutdownBlockReasonCreate($f.Handle, "Label Rescue job running: shutting down now stops it") }
    elseif (-not $inJob -and $script:blocking) { [void][LR.Shut]::ShutdownBlockReasonDestroy($f.Handle); $script:blocking = $false }
}
# The X sends the window to the system tray (owner, Dec 6): it keeps watching, chiming and guarding
# shutdowns there, and comes back by itself when a job finishes. "Exit" in the tray menu closes it.
$tray = New-Object Windows.Forms.NotifyIcon
$tray.Icon = [Drawing.Icon]::ExtractAssociatedIcon("$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe")
try { $tray.Icon = $f.Icon } catch { }
$tray.Text = "Label Rescue Runner"
$menu = New-Object Windows.Forms.ContextMenuStrip
[void]$menu.Items.Add("Open", $null, { Show-FromTray })
[void]$menu.Items.Add("Exit (the runner keeps running)", $null, { $script:reallyExit = $true; $tray.Visible = $false; $f.Close() })
$tray.ContextMenuStrip = $menu
$tray.Add_MouseDoubleClick({ Show-FromTray })
$script:reallyExit = $false
function Show-FromTray {
    $f.Show(); $f.WindowState = [Windows.Forms.FormWindowState]::Normal; $tray.Visible = $false
    $f.TopMost = $true; $f.Activate(); $f.TopMost = $false   # in front once, without staying on top
}
$f.Add_FormClosing({
    if ($_.CloseReason -eq [Windows.Forms.CloseReason]::WindowsShutDown) { if ($script:blocking) { $_.Cancel = $true }; return }
    if ($_.CloseReason -eq [Windows.Forms.CloseReason]::UserClosing -and -not $script:reallyExit) {
        $_.Cancel = $true; $f.Hide(); $tray.Visible = $true
        $tray.ShowBalloonTip(3000, "Label Rescue Runner", "Still watching from here. It comes back when a job finishes.", [Windows.Forms.ToolTipIcon]::Info)
    }
})
$timer = New-Object Windows.Forms.Timer; $timer.Interval = 1500
# Animated view: about 20 pictures a second, only while it is on screen.
$frameTimer = New-Object Windows.Forms.Timer; $frameTimer.Interval = 50
$frameTimer.Add_Tick({ if ($script:animOn -and $f.Visible -and $f.WindowState -ne [Windows.Forms.FormWindowState]::Minimized) { $live.Invalidate() } })
$timer.Add_Tick({ try { Refresh } catch { $stage.Text = "Couldn't read the status: $($_.Exception.Message)" } })
$f.Add_Shown({ try { Apply-View } catch { }; foreach ($c in @($list, $log)) { try { [void][LR.Theme]::SetWindowTheme($c.Handle, "DarkMode_Explorer", $null) } catch { } }; try { Refresh } catch { }; $timer.Start(); $frameTimer.Start() })
# Application.Run, not ShowDialog: hiding a dialog would end it; this keeps it alive in the tray.
if ($Minimized) { $f.WindowState = [Windows.Forms.FormWindowState]::Minimized }
[Windows.Forms.Application]::Run($f)
$timer.Dispose(); $frameTimer.Dispose(); $tray.Dispose()
