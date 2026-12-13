# Label Rescue Runner dashboard: a read-only window for the owner (runs as the owner, not elevated).
# It only READS files: $State\status\ (status.txt, log.txt, history.txt; written by LRHelper),
# $State\jobs\selftest.txt (the box's step, written by LRBox) and $State\results\. It starts, stops
# and changes nothing; everything it shows is treated as plain text.
# -Check (Windows test): builds the window, reads the status once and prints what it would show.
# -Minimized: starts minimized on the taskbar (the Startup-folder shortcut at Windows sign-in).
param([switch]$Check, [switch]$Minimized)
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
$live.Add_Paint({ param($s, $e) try { Paint-Live $e.Graphics $s.Width $s.Height } catch { } })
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
$f.Controls.AddRange(@($light, $kindL, $title, $stage, $bar, $time, $live, $rings, $checks, $hl, $list, $ll, $log, $open, $note))

# Right column laid out from the window's real size and font heights (owner's screenshot, Dec 7: at high display
# scaling the fixed positions cut off the button, squeezed the log to one line and clipped the history).
$list.ShowItemToolTips = $true
foreach ($c in @($rings, $checks, $hl, $list, $ll, $log, $open, $note)) { $c.Anchor = "Top, Left" }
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
function Paint-Live($g, $w, $h) {
    $g.Clear($Bg); $g.SmoothingMode = "AntiAlias"; $g.InterpolationMode = "NearestNeighbor"
    $kv = $script:liveKv
    $hf = New-Object Drawing.Font("Segoe UI Semibold", 8.5); $hb = New-Object Drawing.SolidBrush (C "#c5cfdc")
    $tf = New-Object Drawing.Font("Segoe UI", 10); $fb = New-Object Drawing.SolidBrush $Fg; $db = New-Object Drawing.SolidBrush $Dim
    $cb = New-Object Drawing.SolidBrush $Card; $lp = New-Object Drawing.Pen $Line
    $panels = @($kv.Keys | Where-Object { $_ -match '^panel\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] })
    $stats = @($kv.Keys | Where-Object { $_ -match '^stat\.\d+$' } | Sort-Object { [int]($_ -split '\.')[1] })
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

if ($Check) { Refresh; "TITLE $($title.Text)"; "STAGE $($stage.Text)"; "CHECKS $($checks.Text -replace "^CHECKS`n", '' -replace "`n", '     ')"; "RINGS $($script:vm.Cpu) $($script:vm.Mem)"; "LIVE $($script:liveKv.Count)"; "JOBS $($list.Items.Count)"; "LOG $($log.Lines.Count)"; return }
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
$timer.Add_Tick({ try { Refresh } catch { $stage.Text = "Couldn't read the status: $($_.Exception.Message)" } })
$f.Add_Shown({ try { Layout-Right } catch { }; foreach ($c in @($list, $log)) { try { [void][LR.Theme]::SetWindowTheme($c.Handle, "DarkMode_Explorer", $null) } catch { } }; try { Refresh } catch { }; $timer.Start() })
# Application.Run, not ShowDialog: hiding a dialog would end it; this keeps it alive in the tray.
if ($Minimized) { $f.WindowState = [Windows.Forms.FormWindowState]::Minimized }
[Windows.Forms.Application]::Run($f)
$timer.Dispose(); $tray.Dispose()
