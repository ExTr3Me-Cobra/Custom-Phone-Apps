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
# most max bytes; pictures decoded here with whole-row copies (review Dec 6). LRPaint (Dec 20) draws
# the Classic live view and the Animated view in C# (the PowerShell drawing lagged): same pictures,
# same parsing and bound checks; it reads the live files only through LiveRead.
Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @'
using System; using System.Collections; using System.Collections.Generic; using System.Drawing; using System.Drawing.Drawing2D; using System.Drawing.Imaging; using System.Text; using System.Drawing.Text; using System.Globalization; using System.IO; using System.Text.RegularExpressions; using System.Runtime.InteropServices; using Microsoft.Win32.SafeHandles;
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
  public static byte[] Read(string dir, string name, int max) { return Read(dir, name, max, 0L); }
  // since (FILETIME, UTC; 0 = any): a file last written before it is left out (a finished job's leftovers).
  public static byte[] Read(string dir, string name, int max, long since) {
    using (var d = CreateFileW(dir, READ, SHARE, IntPtr.Zero, OPEN, NOLINK | DIR, IntPtr.Zero)) {
      BHFI di; if (d.IsInvalid || !GetFileInformationByHandle(d, out di) || (di.Attr & 0x400) != 0) return null;
      string fd = Final(d); if (fd == null) return null;
      using (var h = CreateFileW(Path.Combine(dir, name), READ, SHARE, IntPtr.Zero, OPEN, NOLINK, IntPtr.Zero)) {
        BHFI fi; if (h.IsInvalid || !GetFileInformationByHandle(h, out fi) || (fi.Attr & 0x410) != 0 || fi.W < since) return null;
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
    // 32bpp premultiplied: the format GDI+ draws fastest (24bpp photos cost ~18 ms a frame on the theatre view, Dec 21).
    var bmp = new Bitmap(w, h, PixelFormat.Format32bppPArgb);
    var data = bmp.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.WriteOnly, PixelFormat.Format32bppPArgb);
    var row = new byte[data.Stride];
    for (int y = 0; y < h; y++) {
      int o = pos + y * w * ch;
      for (int x = 0; x < w; x++) {
        if (ch == 3) { row[4 * x] = b[o + 3 * x + 2]; row[4 * x + 1] = b[o + 3 * x + 1]; row[4 * x + 2] = b[o + 3 * x]; }
        else { byte v = b[o + x]; row[4 * x] = v; row[4 * x + 1] = v; row[4 * x + 2] = v; }
        row[4 * x + 3] = 255;
      }
      Marshal.Copy(row, 0, new IntPtr(data.Scan0.ToInt64() + (long)y * data.Stride), data.Stride);
    }
    bmp.UnlockBits(data); return bmp;
  }
}
// The Animated view and the classic live view, drawn in C# (Dec 20: the PowerShell drawing lagged). A line-by-line
// port of the old Paint-Anim / Paint-Live: same layout, colours, fonts, parsing, caps and checks. Live files are
// untrusted: read only through LiveRead (size-capped, no links), ASCII only, every value bounds-checked.
public class LRPaint {
  class Stage { public string Name, Phase; public int Pct; }
  class ScanInfo { public int Written = -1, Total = -1, Running = 0; public List<string> Hung = new List<string>(); public List<Stage> Stages = new List<Stage>(); }
  class Tick { public string Cls, Name, Res; public DateTime At; }
  class TickInfo { public int Done, Ok, Failed, Skipped; public List<Tick> Ticks = new List<Tick>(); }
  class Curve { public string Label; public Color Col; public int Real; public List<double> Ys; }
  class TheatreIn { public Hashtable Kv; public Bitmap Img, S2; }
  class Show { public string Id; public Hashtable Kv; public DateTime Born; public DateTime? EndAt; public Bitmap Img, ImgSrc, S2, S2Src; public DateTime S2At; }
  class StageInfo { public List<string> Names = new List<string>(); public int Now = 0; public string Task = "", Mem = "", Cpu = "", Quiet = ""; public List<string> Top = new List<string>(); }
  class Build { public string Task; public DateTime At; }
  class Tile { public string Label, Value; public Color Col; }
  class Box { public int K; public double L, T, R, B; public bool Blank; }

  static Color C(string h) { return ColorTranslator.FromHtml(h); }
  static readonly Color Bg = C("#151a22"), CardC = C("#1b212a"), LineC = C("#2c3441"), Fg = C("#e8ecf2"), Dim = C("#8d99aa"), Track = C("#2b3240");
  const RegexOptions IC = RegexOptions.IgnoreCase;
  static readonly StringComparer OIC = StringComparer.OrdinalIgnoreCase;
  static bool Eq(string a, string b) { return string.Equals(a, b, StringComparison.OrdinalIgnoreCase); }
  static string S(Hashtable kv, string k) { if (kv == null) return ""; object o = kv[k]; return o == null ? "" : o.ToString(); }

  // Set by the window each frame / refresh.
  public string TitleText = "", StageText = "", KindText = "", TimeText = "";
  public Color LightColor = Color.Gray;
  public Color Acc = C("#3b82f6");
  public string ViewSt = "none";
  public DateTime? JobT = null;
  public double BarGoal = 0.0, BarTyp = 0.0;
  public string EstText = "";
  public int VmCpu = 0, VmMem = 0;
  public DateTime? FakeNow = null;
  public DateTime? LastFrame = null;
  public DateTime? LiveSince = null;   // UTC: live files older than this belong to an earlier job
  long SinceFt() { return LiveSince.HasValue ? LiveSince.Value.ToFileTimeUtc() : 0L; }
  public Hashtable LiveKv = new Hashtable(StringComparer.OrdinalIgnoreCase);
  // What the last Render drew: "idle", or the views drawn joined by '+' (theatre, scans, ticks, curves, panels, stageview).
  public string Scene = "idle";
  // Layout editor (owner, Dec 20): layout.txt, one line per scene "scene|id:x,y,w,h;-id;" in this view's pixels; '+' in a
  // scene name is written '_'. Ids: idle = light, title, stage, time; job = kind, title, stage, bar, clock, est, tiles,
  // strip, scans, curves, ticks, panels, theatre, stageview. A missing id keeps today's geometry; "-id" hides the block.
  // Optional 5th number on a text block (owner, Dec 21): its font size, same scale as AF() (6-99), e.g. "title:26,42,900,50,30".
  Dictionary<string, double> layFont = new Dictionary<string, double>(StringComparer.Ordinal);
  Dictionary<string, double[]> layBox = new Dictionary<string, double[]>(StringComparer.Ordinal);
  HashSet<string> layGone = new HashSet<string>(StringComparer.Ordinal);
  public string LayoutText = "";
  public void SetLayout(string text) {
    var box = new Dictionary<string, double[]>(StringComparer.Ordinal); var fnt = new Dictionary<string, double>(StringComparer.Ordinal); var gone = new HashSet<string>(StringComparer.Ordinal);
    foreach (var raw in (text ?? "").Split('\n')) {
      var m = Regex.Match(raw.Trim(), @"^([a-z_]{1,30})\|(.*)$"); if (!m.Success) continue;
      string sc = m.Groups[1].Value;
      foreach (var part in m.Groups[2].Value.Split(';')) {
        if (part.Length == 0) continue;
        if (part[0] == '-') { if (Regex.IsMatch(part, @"^-[a-z0-9_]{1,30}$")) gone.Add(sc + "/" + part.Substring(1)); continue; }
        var q = Regex.Match(part, @"^([a-z0-9_]{1,30}):(-?\d{1,4}),(-?\d{1,4}),(\d{1,4}),(\d{1,4})(?:,(\d{1,2}))?$"); if (!q.Success) continue;
        var b = new double[4]; for (int i = 0; i < 4; i++) b[i] = int.Parse(q.Groups[i + 2].Value, CultureInfo.InvariantCulture);
        box[sc + "/" + q.Groups[1].Value] = b;
        if (q.Groups[6].Success) { int fv = int.Parse(q.Groups[6].Value, CultureInfo.InvariantCulture); if (fv >= 6) fnt[sc + "/" + q.Groups[1].Value] = fv; }
      }
    }
    layBox = box; layFont = fnt; layGone = gone; LayoutText = text ?? "";
  }
  string LayKey(string id) { return (Scene ?? "").Replace('+', '_') + "/" + id; }
  bool Moved(string id) { return layBox.ContainsKey(LayKey(id)); }
  // False = hidden. A moved block takes the editor's box.
  bool Lay(string id, ref double x, ref double y, ref double w, ref double h) {
    string k = LayKey(id); if (layGone.Contains(k)) return false;
    double[] b; if (layBox.TryGetValue(k, out b)) { x = b[0]; y = b[1]; w = b[2]; h = b[3]; }
    return true;
  }
  void LTxt(Graphics g, string id, string s, Font fnt, Brush brush, double x, double y, double bw, double th, StringFormat sf) {
    double fp; if (layFont.TryGetValue(LayKey(id), out fp)) fnt = AF(fp, fnt.FontFamily.Name);
    if (Lay(id, ref x, ref y, ref bw, ref th)) Txt(g, s, fnt, brush, x, y, bw, th, sf);
  }

  readonly string liveDir;
  ScanInfo scanInfo; TickInfo tickInfo; StageInfo stageInfo;
  double dt = 0.05;
  Dictionary<string, double> tw; Dictionary<string, KeyValuePair<string, DateTime>> seenAt;
  int tickSeen; List<Tick> tickQ, tickList; DateTime tickNext;
  TheatreIn thIn; Show thShow; List<Build> bldSeen;
  readonly Dictionary<string, KeyValuePair<string, Bitmap>> imgCache = new Dictionary<string, KeyValuePair<string, Bitmap>>(StringComparer.OrdinalIgnoreCase);
  Dictionary<string, Font> fonts = new Dictionary<string, Font>();
  Dictionary<int, SolidBrush> brushes = new Dictionary<int, SolidBrush>();
  readonly List<IDisposable> dropLater = new List<IDisposable>();
  readonly StringFormat sfL, sfR, sfC, sfW;
  static readonly string[] SegNames = { "Barcode", "Printed number", "Barcodes", "Answer" };
  static readonly double[] SegEdge = { 0, 5, 40, 95, 100 };
  Font lvHf, lvTf; SolidBrush lvHb;

  public LRPaint(string liveDir) {
    this.liveDir = liveDir;
    sfL = NewSf(StringAlignment.Near); sfR = NewSf(StringAlignment.Far); sfC = NewSf(StringAlignment.Center);
    sfW = new StringFormat(); sfW.Trimming = StringTrimming.EllipsisWord;
    ResetAnim();
  }

  // --- Frame-to-frame state ---
  public void ResetAnim() {
    tw = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
    seenAt = new Dictionary<string, KeyValuePair<string, DateTime>>(StringComparer.OrdinalIgnoreCase);
    tickSeen = -1; LastFrame = null;
    tickQ = new List<Tick>(); tickList = new List<Tick>(); tickNext = DateTime.MinValue;
    if (thShow != null) DropShow(thShow);
    thShow = null; thIn = null;
    bldSeen = new List<Build>();
  }
  public void ClearFeeds() { scanInfo = null; tickInfo = null; stageInfo = null; }
  public Hashtable EmptyKv() { return new Hashtable(StringComparer.OrdinalIgnoreCase); }
  DateTime NowT() { return FakeNow.HasValue ? FakeNow.Value : DateTime.Now; }
  // Moves a shown number toward its newest value (k = speed per second); new keys start at 0, so they count up.
  double Glide(string key, double goal, double k) {
    double v; if (!tw.TryGetValue(key, out v)) v = 0.0;
    v += (goal - v) * (1 - Math.Exp(-k * dt));
    if (Math.Abs(goal - v) < 0.0004) v = goal;
    tw[key] = v; return v;
  }
  // When a key was first seen (rows slide in, changed tiles flash); returns seconds since.
  double Age(string key, DateTime now, string val) {
    KeyValuePair<string, DateTime> e;
    if (seenAt.TryGetValue(key, out e) && Eq(e.Key, val)) return (now - e.Value).TotalSeconds;
    seenAt[key] = new KeyValuePair<string, DateTime>(val, now); return 0.0;
  }
  // Caches are emptied only between frames (nothing drawn with a disposed brush or font).
  void Housekeep() {
    foreach (var d in dropLater) d.Dispose();
    dropLater.Clear();
    if (fonts.Count > 400) { foreach (var f in fonts.Values) f.Dispose(); fonts = new Dictionary<string, Font>(); }
  }
  Font AF(double px) { return AF(px, "Segoe UI"); }
  Font AF(double px, string fam) {
    string k = fam + "|" + px.ToString("R", CultureInfo.InvariantCulture);
    Font f;
    // Small text a size up (owner, Dec 21: the screen is small and far away): 12 px -> 15.6, 16 -> 18.9, 22 and up unchanged.
    if (!fonts.TryGetValue(k, out f)) { double big = px * (1 + 0.3 * Clamp01((22 - px) / 10.0)); f = new Font(fam, (float)big, FontStyle.Regular, GraphicsUnit.Pixel); fonts[k] = f; }
    return f;
  }
  SolidBrush SB(Color c) {
    int k = c.ToArgb(); SolidBrush b;
    if (!brushes.TryGetValue(k, out b)) {
      if (brushes.Count > 600) { foreach (var o in brushes.Values) dropLater.Add(o); brushes = new Dictionary<int, SolidBrush>(); }
      b = new SolidBrush(c); brushes[k] = b;
    }
    return b;
  }
  static double Clamp01(double v) { return Math.Max(0.0, Math.Min(1.0, v)); }
  static double Ease(double u) { u = Clamp01(u); return u * u * (3 - 2 * u); }
  static int RInt(double v) { return (int)Math.Round(v); }   // PowerShell's [int]: round half to even
  static Color Fade(Color c, double a) { return Color.FromArgb(RInt(255 * Clamp01(a) * c.A / 255), c.R, c.G, c.B); }
  static Color Mix(Color c1, Color c2, double t) { return Color.FromArgb(RInt(c1.R + (c2.R - c1.R) * t), RInt(c1.G + (c2.G - c1.G) * t), RInt(c1.B + (c2.B - c1.B) * t)); }
  static Color SureCol(int s) { return s >= 90 ? C("#22c55e") : s >= 60 ? C("#f59e0b") : C("#ef4444"); }
  static GraphicsPath RoundPath(double x, double y, double rw, double rh, double r) {
    var p = new GraphicsPath();
    r = Math.Max(0.5, Math.Min(r, Math.Min(rw, rh) / 2)); float d = (float)(2 * r);
    p.AddArc((float)x, (float)y, d, d, 180, 90); p.AddArc((float)(x + rw - d), (float)y, d, d, 270, 90);
    p.AddArc((float)(x + rw - d), (float)(y + rh - d), d, d, 0, 90); p.AddArc((float)x, (float)(y + rh - d), d, d, 90, 90);
    p.CloseFigure(); return p;
  }
  static void FillRound(Graphics g, Brush brush, double x, double y, double rw, double rh, double r) {
    if (rw < 1 || rh < 1) return;
    using (var p = RoundPath(x, y, rw, rh, r)) g.FillPath(brush, p);
  }
  static StringFormat NewSf(StringAlignment al) { var s = new StringFormat(); s.Alignment = al; s.LineAlignment = StringAlignment.Near; s.Trimming = StringTrimming.EllipsisCharacter; s.FormatFlags = StringFormatFlags.NoWrap | StringFormatFlags.NoClip; return s; }
  void Txt(Graphics g, string s, Font fnt, Brush brush, double x, double y, double bw, double th) { Txt(g, s, fnt, brush, x, y, bw, th, sfL); }
  static void Txt(Graphics g, string s, Font fnt, Brush brush, double x, double y, double bw, double th, StringFormat sf) {
    if (bw < 4 || string.IsNullOrEmpty(s)) return;
    g.DrawString(s, fnt, brush, new RectangleF((float)x, (float)y, (float)bw, (float)th), sf);
  }
  bool FillRoundT(Graphics g, double x, double y, double w, double h) { FillRound(g, SB(Track), x, y, w, h, 15); return true; }
  void Card(Graphics g, double x, double y, double cw2, double ch2) {
    FillRound(g, SB(CardC), x, y, cw2, ch2, 14);
    using (var p = RoundPath(x, y, cw2, ch2, 14)) using (var pen = new Pen(LineC)) g.DrawPath(pen, p);
  }
  // Tick, cross or dash, drawn (no font needed).
  static void Mark(Graphics g, string res, double x, double y, double sz, double a) {
    Color col = Eq(res, "ok") ? C("#22c55e") : Eq(res, "FAILED") ? C("#ef4444") : Dim;
    using (var pen = new Pen(Fade(col, a), (float)Math.Max(2.0, sz / 7))) {
      pen.StartCap = LineCap.Round; pen.EndCap = LineCap.Round;
      if (Eq(res, "ok")) g.DrawLines(pen, new PointF[] { new PointF((float)(x + sz * 0.15), (float)(y + sz * 0.52)), new PointF((float)(x + sz * 0.42), (float)(y + sz * 0.78)), new PointF((float)(x + sz * 0.88), (float)(y + sz * 0.22)) });
      else if (Eq(res, "FAILED")) { g.DrawLine(pen, (float)(x + sz * 0.2), (float)(y + sz * 0.2), (float)(x + sz * 0.8), (float)(y + sz * 0.8)); g.DrawLine(pen, (float)(x + sz * 0.8), (float)(y + sz * 0.2), (float)(x + sz * 0.2), (float)(y + sz * 0.8)); }
      else g.DrawLine(pen, (float)(x + sz * 0.22), (float)(y + sz * 0.5), (float)(x + sz * 0.78), (float)(y + sz * 0.5));
    }
  }
  static LinearGradientBrush Band(RectangleF r, float angle, Color c0, Color c1, Color c2) {
    var lg = new LinearGradientBrush(r, Color.Transparent, Color.Transparent, angle);
    var cb = new ColorBlend(3); cb.Colors = new Color[] { c0, c1, c2 }; cb.Positions = new float[] { 0f, 0.5f, 1f }; lg.InterpolationColors = cb;
    return lg;
  }
  static void Band(Graphics g, RectangleF r, float angle, Color c0, Color c1, Color c2) { using (var lg = Band(r, angle, c0, c1, c2)) g.FillRectangle(lg, r); }
  // A soft light band sweeping across a filled area (the app's shimmer), clipped to that area.
  static void Shimmer(Graphics g, double x, double y, double sw, double sh, double r, double period, double t, double strength) {
    if (sw < 6 || sh < 2) return;
    double band = Math.Max(24.0, Math.Min(160.0, sw * 0.35)), pos = (t % period) / period;
    double bx2 = x - band + (sw + band) * pos;
    var state = g.Save();
    using (var p = RoundPath(x, y, sw, sh, r)) {
      g.SetClip(p);
      using (var lg = Band(new RectangleF((float)bx2, (float)y, (float)band, (float)sh), 0f, Fade(Color.White, 0), Fade(Color.White, strength), Fade(Color.White, 0)))
        g.FillRectangle(lg, (float)bx2, (float)y, (float)band, (float)sh);
    }
    g.Restore(state);
  }
  // Which of the app's four scan steps a phase line belongs to (same words as the app's LiveScanView).
  static int SegOf(string p, double pct) {
    if (p.Contains("Step 2")) return 2; if (p.Contains("Step 1")) return 1; if (p.Contains("barcode")) return 0;
    if (p.Contains("straightened") || p.Contains("printed number")) return 1; if (p.Contains("Answer settled") || p.Contains("Finishing")) return 3;
    return pct < 5 ? 0 : pct < 40 ? 1 : pct < 95 ? 2 : 3;
  }
  static string Words(string s) { if (s == null) return ""; if (s.Contains(" ")) return s; return Regex.Replace(s, "(?<=[a-z0-9])(?=[A-Z])", " ").Trim(); }
  static string ClsName(string cls) { return Regex.Replace(Regex.Replace(cls, @"^.*\.", "", IC), "Test$", "", IC); }
  // "panel.N" / "stat.N" keys sorted by N (numeric compare on the digits: no overflow).
  static List<string> KeysNum(Hashtable kv, string pattern) {
    var l = new List<string>();
    foreach (object o in kv.Keys) { string k = o as string; if (k != null && Regex.IsMatch(k, pattern, IC)) l.Add(k); }
    var idx = new Dictionary<string, int>(); for (int i = 0; i < l.Count; i++) idx[l[i]] = i;
    l.Sort(delegate(string a, string b) {
      string na = a.Substring(a.IndexOf('.') + 1).TrimStart('0'), nb = b.Substring(b.IndexOf('.') + 1).TrimStart('0');
      int c = na.Length.CompareTo(nb.Length); if (c == 0) c = string.CompareOrdinal(na, nb); if (c == 0) c = idx[a].CompareTo(idx[b]); return c;
    });
    return l;
  }

  // --- Readers (untrusted files: size caps from LiveRead, ASCII only, every value checked) ---
  // Small pictures the job writes (binary PPM, P6 colour or P5 grey, at most 1024x1024), cached by size + time.
  Bitmap ReadPpm(string name) {
    var fi = new FileInfo(Path.Combine(liveDir, name));
    if (!fi.Exists || (LiveSince.HasValue && fi.LastWriteTimeUtc < LiveSince.Value)) return null;
    string key = fi.Length + "|" + fi.LastWriteTimeUtc.Ticks;
    KeyValuePair<string, Bitmap> hit;
    if (imgCache.TryGetValue(name, out hit) && hit.Key == key) return hit.Value;
    byte[] b = LiveRead.Read(liveDir, name, 1048576, SinceFt());
    if (b == null) return null;
    var toks = new List<string>(); int pos = 0; int lim = Math.Min(b.Length, 64);
    while (toks.Count < 4 && pos < lim) {
      while (pos < b.Length && (b[pos] == 32 || b[pos] == 10 || b[pos] == 13 || b[pos] == 9)) pos++;
      int st = pos;
      while (pos < b.Length && !(b[pos] == 32 || b[pos] == 10 || b[pos] == 13 || b[pos] == 9)) pos++;
      toks.Add(Encoding.ASCII.GetString(b, st, pos - st));
    }
    pos++;
    if (toks.Count != 4 || !(toks[0] == "P6" || toks[0] == "P5") || !Eq(toks[3], "255")) return null;
    int w, h;
    if (!int.TryParse(toks[1], out w) || !int.TryParse(toks[2], out h)) return null;
    if (w < 1 || h < 1 || w > 1024 || h > 1024) return null;
    int ch = toks[0] == "P6" ? 3 : 1;
    if (b.Length - pos != w * h * ch) return null;
    Bitmap bmp = LiveRead.Decode(b, pos, w, h, ch);
    if (imgCache.ContainsKey(name) && imgCache[name].Value != null) imgCache[name].Value.Dispose();
    imgCache[name] = new KeyValuePair<string, Bitmap>(key, bmp);
    return bmp;
  }
  // live.txt: key=value lines (key [a-z0-9_.], at most 40 characters; value cut at 200).
  public Hashtable ReadLive() {
    var kv = EmptyKv();
    byte[] b = LiveRead.Read(liveDir, "live.txt", 65536, SinceFt());
    if (b == null) return kv;
    foreach (string line in Regex.Split(Encoding.ASCII.GetString(b), "\r?\n")) {
      if (line.Length == 0) continue;
      int i = line.IndexOf('='); if (i < 0) continue;
      string k = line.Substring(0, i), v = line.Substring(i + 1);
      if (Regex.IsMatch(k, "^[a-z0-9_.]{1,40}$", IC)) kv[k] = v.Substring(0, Math.Min(200, v.Length));
    }
    return kv;
  }
  List<string> ReadLiveText(string name, int max) {
    var l = new List<string>();
    byte[] b = LiveRead.Read(liveDir, name, max, SinceFt());
    if (b == null) return l;
    string s = Regex.Replace(Encoding.ASCII.GetString(b), "[^\\x20-\\x7E\\n]", "");
    foreach (string x in s.Split('\n')) { string y = x.TrimEnd(); if (y.Length > 0) l.Add(y); }
    return l;
  }
  // status.txt of a Report Card job: scans written / running / cut off, and each running scan's step.
  public void ReadScans() {
    var lines = ReadLiveText("status.txt", 16384);
    if (lines.Count == 0) { scanInfo = null; return; }
    var si = new ScanInfo(); Match m;
    foreach (string l in lines) {
      if ((m = Regex.Match(l, @"^scans written: (\d{1,6}) of (\d{1,6})", IC)).Success) { si.Written = int.Parse(m.Groups[1].Value); si.Total = int.Parse(m.Groups[2].Value); }
      else if ((m = Regex.Match(l, @"^running \((\d{1,6})\)", IC)).Success) { si.Running = int.Parse(m.Groups[1].Value); }
      else if ((m = Regex.Match(l, @"^hung \(cut off\): (.+)$", IC)).Success) {
        if (!Eq(m.Groups[1].Value, "none")) { var parts = m.Groups[1].Value.Split(new string[] { ", " }, StringSplitOptions.None); for (int i = 0; i < parts.Length && i < 20; i++) si.Hung.Add(parts[i]); }
      }
      else if ((m = Regex.Match(l, @"^stages: (.+)$", IC)).Success) {
        var parts = m.Groups[1].Value.Split(new string[] { "; " }, StringSplitOptions.None);
        for (int i = 0; i < parts.Length && i < 8; i++) {
          string p = parts[i]; int eq = p.IndexOf('='), vb = p.LastIndexOf('|');
          if (eq < 1 || vb < eq) continue;
          int pc; if (!int.TryParse(p.Substring(vb + 1), out pc)) continue;
          si.Stages.Add(new Stage { Name = p.Substring(0, eq), Phase = p.Substring(eq + 1, vb - eq - 1), Pct = Math.Max(0, Math.Min(100, pc)) });
        }
      }
    }
    scanInfo = si;
  }
  // tests.txt of a core-test job: counts and the newest finished tests.
  public void ReadTicks() {
    var lines = ReadLiveText("tests.txt", 16384);
    if (lines.Count == 0) { tickInfo = null; return; }
    var ti = new TickInfo();
    foreach (string l in lines) {
      int i = l.IndexOf('='); if (i < 0) continue;
      string k = l.Substring(0, i), v = l.Substring(i + 1);
      Match m = Regex.Match(k, "^tests_(done|ok|failed|skipped)$", IC);
      if (m.Success) {
        int n; if (!int.TryParse(v, out n)) continue;
        string w = m.Groups[1].Value.ToLowerInvariant();
        if (w == "done") ti.Done = n; else if (w == "ok") ti.Ok = n; else if (w == "failed") ti.Failed = n; else ti.Skipped = n;
      }
      else if (Regex.IsMatch(k, @"^tick\.\d{1,2}$", IC)) {
        var p = v.Split(new char[] { '|' }, 4);
        if (p.Length >= 3) ti.Ticks.Add(new Tick { Cls = p[0].Substring(0, Math.Min(80, p[0].Length)), Name = p[1].Substring(0, Math.Min(120, p[1].Length)), Res = p[2], At = DateTime.MinValue });
      }
    }
    tickInfo = ti;
  }
  // New finished tests join a queue that lets them out one at a time (smooth, even when many finish at once).
  public void FeedTicks() {
    var ti = tickInfo; if (ti == null) return;
    int cnt = ti.Ticks.Count, nw;
    if (tickSeen < 0) { nw = Math.Min(cnt, 5); for (int i = 0; i < cnt - nw; i++) tickList.Insert(0, ti.Ticks[i]); }
    else nw = Math.Min(cnt, Math.Max(0, ti.Done - tickSeen));
    for (int i = cnt - nw; i < cnt; i++) tickQ.Add(ti.Ticks[i]);
    while (tickQ.Count > 40) tickQ.RemoveAt(0);
    tickSeen = ti.Done;
  }
  // curve.N=label|#rrggbb|realCount:y1,y2,... from live.txt (training jobs).
  List<Curve> ReadCurves(Hashtable kv) {
    var l = new List<Curve>(); if (kv == null) return l;
    var keys = new List<string>();
    foreach (object o in kv.Keys) { string k = o as string; if (k != null && Regex.IsMatch(k, @"^curve\.\d$", IC)) keys.Add(k); }
    keys.Sort(StringComparer.OrdinalIgnoreCase);
    foreach (string k in keys) {
      var p = S(kv, k).Split(new char[] { '|' }, 3);
      if (p.Length < 3 || !Regex.IsMatch(p[1], "^#[0-9a-fA-F]{6}$")) continue;
      Match m = Regex.Match(p[2], @"^(\d{1,7}):(.*)$");
      if (!m.Success) continue;
      var ys = new List<double>();
      foreach (string s in m.Groups[2].Value.Split(',')) {
        double d;
        if (double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out d) && !double.IsNaN(d) && !double.IsInfinity(d)) ys.Add(d);
      }
      if (ys.Count > 0) l.Add(new Curve { Label = p[0], Col = C(p[1]), Real = int.Parse(m.Groups[1].Value), Ys = ys });
    }
    return l;
  }
  // theatre.txt: the scan being shown (id, name, phase, pct, boxes, bar, result ...); theatre.ppm / step2.ppm pictures.
  public void ReadTheatre() {
    var kv = EmptyKv();
    foreach (string l in ReadLiveText("theatre.txt", 16384)) {
      int i = l.IndexOf('=');
      if (i > 0 && i <= 12) { string k = l.Substring(0, i); if (Regex.IsMatch(k, "^[a-z0-9.]+$")) kv[k] = l.Substring(i + 1, Math.Min(200, l.Length - i - 1)); }
    }
    if (S(kv, "id").Length == 0) { thIn = null; return; }
    thIn = new TheatreIn { Kv = kv, Img = ReadPpm("theatre.ppm"), S2 = S(kv, "step2").Length > 0 ? ReadPpm("step2.ppm") : null };
  }
  static void DropShow(Show sh) {
    if (sh.Img != null) { sh.Img.Dispose(); sh.Img = null; }
    if (sh.S2 != null) { sh.S2.Dispose(); sh.S2 = null; }
  }
  // A finished scan stays on screen 5.5 s (its result and the digits flying in) before the next one replaces it.
  void TheatreStep(DateTime now) {
    var inn = thIn; if (inn == null) return;
    var sh = thShow; string id = S(inn.Kv, "id");
    if (sh != null && Eq(sh.Id, id)) sh.Kv = inn.Kv;
    else if (sh == null || !sh.EndAt.HasValue || (now - sh.EndAt.Value).TotalSeconds > 5.5) {
      if (sh != null) DropShow(sh);
      sh = new Show { Id = id, Kv = inn.Kv, Born = now, EndAt = null, S2At = now }; thShow = sh;
    }
    else return;
    if (inn.Img != null && !object.ReferenceEquals(inn.Img, sh.ImgSrc)) { if (sh.Img != null) sh.Img.Dispose(); sh.Img = (Bitmap)inn.Img.Clone(); sh.ImgSrc = inn.Img; }
    if (inn.S2 != null && !object.ReferenceEquals(inn.S2, sh.S2Src)) { if (sh.S2 != null) sh.S2.Dispose(); sh.S2 = (Bitmap)inn.S2.Clone(); sh.S2Src = inn.S2; sh.S2At = now; }
    if (!sh.EndAt.HasValue && S(sh.Kv, "end") == "1") sh.EndAt = now;
  }
  // stages.txt (job steps), build.txt (gradle task), sys.txt (box memory / cpu / top processes).
  public void ReadStageInfo() {
    var si = new StageInfo();
    foreach (string l in ReadLiveText("stages.txt", 2048)) {
      var p = l.Split(new char[] { '=' }, 2); if (p.Length < 2) continue;
      if (Eq(p[0], "stages")) { foreach (string n in p[1].Split('|')) { if (n.Length > 0 && si.Names.Count < 10) si.Names.Add(n.Substring(0, Math.Min(40, n.Length))); } }
      else if (Eq(p[0], "now")) { int v; if (int.TryParse(p[1], out v)) si.Now = v; }
    }
    foreach (string l in ReadLiveText("build.txt", 1024)) { Match m = Regex.Match(l, "^task=(.{1,120})$", IC); if (m.Success) si.Task = m.Groups[1].Value; }
    if (si.Task.Length > 0 && (bldSeen.Count == 0 || !Eq(bldSeen[0].Task, si.Task))) {
      bldSeen.Insert(0, new Build { Task = si.Task, At = NowT() });
      while (bldSeen.Count > 8) bldSeen.RemoveAt(bldSeen.Count - 1);
    }
    foreach (string l in ReadLiveText("sys.txt", 4096)) {
      if (!Regex.IsMatch(l, "^memory=", IC)) continue;
      foreach (string raw in l.Split(';')) {
        string part = raw.Trim(); Match m;
        if ((m = Regex.Match(part, "^memory=(.{1,60}?)(,|$)", IC)).Success) si.Mem = m.Groups[1].Value;
        if ((m = Regex.Match(part, @"cpu (\d{1,3})%", IC)).Success) si.Cpu = m.Groups[1].Value;
        if ((m = Regex.Match(part, "^top (.{1,200})$", IC)).Success) { foreach (string x in m.Groups[1].Value.Split(',')) { string y = x.Trim(); if (y.Length > 0 && si.Top.Count < 6) si.Top.Add(y); } }
        if ((m = Regex.Match(part, @"^quiet (\d{1,7}) s", IC)).Success) si.Quiet = m.Groups[1].Value;
      }
      break;
    }
    stageInfo = (si.Names.Count == 0 && si.Task.Length == 0 && si.Mem.Length == 0) ? null : si;
  }

  // --- Classic live view (also draws the panels inside the Animated view) ---
  public void PaintLive(Graphics g, int w, int h) { PaintLive(g, w, h, null, false); }
  void PaintLive(Graphics g, int w, int h, Hashtable kvIn, bool noClear) {
    if (!noClear) g.Clear(Bg);
    g.SmoothingMode = SmoothingMode.AntiAlias; g.InterpolationMode = InterpolationMode.NearestNeighbor;
    Hashtable kv = kvIn != null ? kvIn : LiveKv;
    bool feeds = kvIn == null && (scanInfo != null || tickInfo != null);
    if (lvHf == null) { lvHf = new Font("Segoe UI Semibold", 10f); lvTf = new Font("Segoe UI", 11.5f); lvHb = new SolidBrush(C("#c5cfdc")); }
    Font hf = lvHf, tf = lvTf; Brush hb = lvHb, db = SB(Dim), cb = SB(CardC);
    using (var lp = new Pen(LineC)) {
      var panels = KeysNum(kv, @"^panel\.\d+$");
      var stats = KeysNum(kv, @"^stat\.\d+$");
      if (panels.Count == 0 && stats.Count == 0 && feeds) { PaintFallback(g, w, h, 0); return; }
      if (panels.Count == 0 && stats.Count == 0) {
        g.FillRectangle(cb, 0, 0, w - 1, 120); g.DrawRectangle(lp, 0, 0, w - 1, 120);
        g.DrawString("LIVE VIEW", hf, hb, 14, 12);
        g.DrawString("Pictures of what the job is doing appear here while it runs (labels being scanned, digit crops and\nthe model's guesses, training curves). They are shown only on this PC and wiped after each job.", tf, db, 14, 40);
        return;
      }
      double y = 0;
      if (stats.Count > 0) {
        double sh = 26 * Math.Ceiling(stats.Count / 2.0) + 40;
        g.FillRectangle(cb, 0f, 0f, (float)(w - 1), (float)sh); g.DrawRectangle(lp, 0f, 0f, (float)(w - 1), (float)sh);
        string st = S(kv, "stats_title");
        g.DrawString((st.Length > 0 ? st : "LIVE").ToUpper(), hf, hb, 14, 10);
        for (int i = 0; i < stats.Count; i++) {
          var p = S(kv, stats[i]).Split(new char[] { '|' }, 3);
          Color col = (p.Length >= 3 && Regex.IsMatch(p[2], "^#[0-9a-fA-F]{6}$", IC)) ? C(p[2]) : Fg;
          float x = 14 + (i % 2) * RInt((w - 28) / 2.0); float yy = (float)(34 + 26 * Math.Floor(i / 2.0));
          g.DrawString(p[0], tf, db, x, yy); g.DrawString(p.Length >= 2 ? p[1] : "", tf, SB(col), x + 190, yy);
        }
        y = sh + 12;
      }
      if (panels.Count == 0 && feeds) { PaintFallback(g, w, h, RInt(y)); return; }
      // Panels: up to 6, two per row when there are more than two; each picture scaled to fit its card.
      int n = Math.Min(6, panels.Count); if (n == 0) return;
      var imgs = new List<Bitmap>();
      for (int i = 0; i < n; i++) { var p = S(kv, panels[i]).Split(new char[] { '|' }, 2); imgs.Add(Regex.IsMatch(p[0], @"^[a-z0-9_-]{1,40}\.ppm$", IC) ? ReadPpm(p[0]) : null); }
      int cols = n <= 2 ? 1 : 2; double best = -1.0;
      for (int c = 1; c <= Math.Min(n, 3); c++) {
        double r = Math.Ceiling(n / (double)c), tw2 = (w - 12.0 * (c - 1)) / c - 24, th2 = (h - y - 12 * (r - 1)) / r - 40;
        if (tw2 < 40 || th2 < 40) continue;
        double area = 0.0;
        foreach (var im in imgs) { if (im != null) { double sc0 = Math.Min(tw2 / im.Width, th2 / im.Height); area += sc0 * sc0 * im.Width * im.Height; } else area += tw2 * th2 * 0.25; }
        if (area > best * 1.05) { best = area; cols = c; }
      }
      double rows = Math.Ceiling(n / (double)cols);
      int cw = RInt((w - 12.0 * (cols - 1)) / cols), chh = RInt((h - y - 12 * (rows - 1)) / rows);
      for (int i = 0; i < n; i++) {
        var p = S(kv, panels[i]).Split(new char[] { '|' }, 2);
        double x = (i % cols) * (cw + 12), yy = y + Math.Floor(i / (double)cols) * (chh + 12);
        g.FillRectangle(cb, (float)x, (float)yy, cw - 1, chh - 1); g.DrawRectangle(lp, (float)x, (float)yy, cw - 1, chh - 1);
        g.DrawString((p.Length >= 2 ? p[1] : "").ToUpper(), hf, hb, (float)(x + 12), (float)(yy + 8));
        if (Regex.IsMatch(p[0], @"^[a-z0-9_-]{1,40}\.ppm$", IC)) {
          Bitmap img = imgs[i];
          if (img != null) {
            double aw = cw - 24, ah = chh - 40, sc = Math.Min(aw / img.Width, ah / img.Height);
            g.InterpolationMode = sc >= 2 ? InterpolationMode.NearestNeighbor : InterpolationMode.HighQualityBicubic;
            g.DrawImage(img, RInt(x + 12 + (aw - img.Width * sc) / 2), RInt(yy + 30 + (ah - img.Height * sc) / 2), RInt(img.Width * sc), RInt(img.Height * sc));
          }
        }
      }
    }
  }
  // Classic view for jobs without pictures or numbers of their own: the scans and tests feeds as plain cards.
  void PaintFallback(Graphics g, int w, int h, int y0) {
    var si = scanInfo; var ti = tickInfo; double y = y0;
    Brush hb = SB(C("#c5cfdc")); Font hf = AF(12, "Segoe UI Semibold"), tf = AF(13.5);
    if (si != null) {
      int n = Math.Min(8, si.Stages.Count); double ch2 = 62 + 30 * Math.Max(1, n) + (si.Hung.Count > 0 ? 26 : 0);
      Card(g, 0, y, w - 1, ch2);
      Txt(g, "SCANS", hf, hb, 14, y + 12, 200, 18);
      Txt(g, "Finished " + Math.Max(0, si.Written) + " of " + Math.Max(0, si.Total) + "   -   running now: " + si.Running, tf, SB(Fg), 14, y + 34, w - 28, 20);
      if (n == 0) Txt(g, "Waiting for the next scan", tf, SB(Dim), 14, y + 62, w - 28, 20);
      double segW = (w * 0.34 - 18) / 4;
      for (int i = 0; i < n; i++) {
        var s = si.Stages[i]; double ry = y + 62 + 30 * i; int seg = SegOf(s.Phase, s.Pct);
        Txt(g, Words(s.Name), tf, SB(Fg), 14, ry, w * 0.30 - 14, 20);
        for (int k = 0; k < 4; k++) {
          double sx = w * 0.30 + k * (segW + 6);
          FillRound(g, SB(Track), sx, ry + 5, segW, 10, 5);
          double fr = k < seg ? 1.0 : k == seg ? Math.Max(0.08, Math.Min(1.0, (s.Pct - SegEdge[k]) / (SegEdge[k + 1] - SegEdge[k]))) : 0;
          if (fr > 0) FillRound(g, SB(Acc), sx, ry + 5, segW * fr, 10, 5);
        }
        Txt(g, s.Pct + "%  " + s.Phase, tf, SB(Dim), w * 0.66, ry, w * 0.34 - 14, 20);
      }
      if (si.Hung.Count > 0) Txt(g, "Cut off (too slow): " + string.Join(", ", si.Hung.ToArray()), tf, SB(C("#f87171")), 14, y + ch2 - 28, w - 28, 20);
      y += ch2 + 12;
    }
    if (ti != null && h - y > 90) {
      double ch2 = h - y - 1;
      Card(g, 0, y, w - 1, ch2);
      Txt(g, "TESTS", hf, hb, 14, y + 12, 200, 18);
      Txt(g, "Passed " + ti.Ok, tf, SB(C("#4ade80")), 14, y + 34, 160, 20);
      Txt(g, "Failed " + ti.Failed, tf, SB(ti.Failed != 0 ? C("#f87171") : Dim), 180, y + 34, 160, 20);
      Txt(g, "Skipped " + ti.Skipped, tf, SB(Dim), 346, y + 34, 160, 20);
      double rows = Math.Min(ti.Ticks.Count, Math.Floor((ch2 - 66) / 26));
      for (int i = 0; i < rows; i++) {
        var tk = ti.Ticks[ti.Ticks.Count - 1 - i]; double ry = y + 64 + 26 * i;
        Mark(g, tk.Res, 14, ry, 18, 1.0);
        Txt(g, Words(tk.Name) + "   (" + Words(ClsName(tk.Cls)) + ")", tf, SB(Fg), 40, ry, w - 54, 20);
      }
    }
  }

  // --- Animated view ---
  void Idle(Graphics g, int w, int h, double t) {
    Color col = LightColor;
    double cx = w / 2.0, cy = Math.Max(150, h * 0.36), br = 0.5 + 0.5 * Math.Sin(t * 1.7);
    double lx = cx - 44, ly = cy - 44, lw0 = 88, lh0 = 88;
    if (Lay("light", ref lx, ref ly, ref lw0, ref lh0)) {
      double lcx = lx + lw0 / 2, lcy = ly + lh0 / 2, lr = Math.Max(4, Math.Min(lw0, lh0) / 2), k = lr / 44.0;
      for (int i = 3; i >= 1; i--) { double r = (44 + i * (14 + 6 * br)) * k; g.FillEllipse(SB(Fade(col, 0.07 + 0.03 * br)), (float)(lcx - r), (float)(lcy - r), (float)(2 * r), (float)(2 * r)); }
      g.FillEllipse(SB(col), (float)(lcx - lr), (float)(lcy - lr), (float)(2 * lr), (float)(2 * lr));
    }
    LTxt(g, "title", TitleText, AF(38, "Segoe UI Semibold"), SB(Fg), 40, cy + 104, w - 80, 52, sfC);
    LTxt(g, "stage", StageText, AF(19), SB(Dim), 40, cy + 160, w - 80, 30, sfC);
    LTxt(g, "time", TimeText, AF(16), SB(Dim), 40, cy + 194, w - 80, 26, sfC);
  }
  double Tiles(Graphics g, double x, double y, double aw, List<Tile> tiles, DateTime now) {
    int n = Math.Min(12, tiles.Count); if (n == 0) return 0;
    int cols = Math.Min(n, 6); double rows = Math.Ceiling(n / (double)cols); double gap = 14, th = 88;
    double cw2 = (aw - gap * (cols - 1)) / cols;
    for (int i = 0; i < n; i++) {
      var tl = tiles[i]; double tx = x + (i % cols) * (cw2 + gap), ty = y + Math.Floor(i / (double)cols) * (th + gap);
      double ago = Age("tile|" + tl.Label, now, tl.Value);
      Card(g, tx, ty, cw2, th);
      if (ago < 1.6) { using (var pen = new Pen(Fade(Acc, 1 - ago / 1.6), 2.5f)) using (var p = RoundPath(tx, ty, cw2, th, 14)) g.DrawPath(pen, p); }
      string tlu = tl.Label.ToUpper(); double tpx = 12.5;   // shrink a long label to fit its tile before cutting it with "..." (Dec 21)
      while (tpx > 9 && g.MeasureString(tlu, AF(tpx, "Segoe UI Semibold")).Width > cw2 - 28) tpx -= 0.5;
      Txt(g, tlu, AF(tpx, "Segoe UI Semibold"), SB(Dim), tx + 16, ty + 14 + (12.5 - tpx) * 0.6, cw2 - 28, 20);
      string val = tl.Value;
      Match m = Regex.Match(val, @"^(-?\d{1,9})(\.\d{1,3})?(.*)$", IC);
      if (m.Success) {
        string num = m.Groups[1].Value + m.Groups[2].Value; int dec = m.Groups[2].Value.Length > 0 ? m.Groups[2].Value.Length - 1 : 0;
        double gv = Glide("tile|" + tl.Label, double.Parse(num, CultureInfo.InvariantCulture), 2.5);
        val = gv.ToString("F" + dec, CultureInfo.InvariantCulture) + m.Groups[3].Value;
      }
      Txt(g, val, AF(28, "Segoe UI Semibold"), SB(tl.Col), tx + 16, ty + 38, cw2 - 28, 40);
    }
    return rows * (th + gap);
  }
  void Scans(Graphics g, double x, double y, double sw, double sh, DateTime now, double t) {
    var si = scanInfo;
    Card(g, x, y, sw, sh);
    Txt(g, "SCANS RUNNING NOW", AF(13, "Segoe UI Semibold"), SB(C("#c5cfdc")), x + 20, y + 16, sw * 0.5, 20);
    if (si.Total > 0) Txt(g, si.Written + " of " + si.Total + " written", AF(13), SB(Dim), x + sw * 0.5, y + 16, sw * 0.5 - 20, 20, sfR);
    double lx = x + 20, lw = sw - 40, bx0 = lx + lw * 0.40, bw0 = lw * 0.60 - 64, gap = 6, segW = (bw0 - 3 * gap) / 4;
    for (int k = 0; k < 4; k++) Txt(g, SegNames[k], AF(11.5), SB(Dim), bx0 + k * (segW + gap), y + 44, segW, 16, sfC);
    double top = y + 70, rowH = 62, foot = si.Hung.Count > 0 ? 30 : 0;
    double max = Math.Max(1, Math.Floor((sh - (top - y) - 12 - foot) / rowH));
    double rowsN = Math.Min(max, si.Stages.Count);
    if (rowsN == 0) {
      double cx = x + sw / 2, cy = top + Math.Max(40, (sh - (top - y) - foot) / 2 - 20);
      for (int k = 0; k < 3; k++) {
        double a = t * 2.4 + k * 2.094, px = cx + 22 * Math.Cos(a), py = cy + 22 * Math.Sin(a);
        g.FillEllipse(SB(Fade(Acc, 0.45 + 0.45 * Math.Sin(t * 3 + k))), (float)(px - 6), (float)(py - 6), 12, 12);
      }
      Txt(g, "Waiting for the next scan", AF(15), SB(Dim), x, cy + 38, sw, 24, sfC);
    }
    for (int i = 0; i < rowsN; i++) {
      var s = si.Stages[i]; double ry = top + i * rowH;
      double ago = Age("row|" + s.Name, now, "row"), a = Math.Min(1.0, ago / 0.45), dx = (1 - a) * 40;
      double pv = Glide("scan|" + s.Name, s.Pct, 1.8);
      int seg = SegOf(s.Phase, pv);
      Txt(g, Words(s.Name), AF(16, "Segoe UI Semibold"), SB(Fade(Fg, a)), lx + dx, ry, lw * 0.40 - 12, 24);
      Txt(g, s.Phase, AF(13), SB(Fade(Dim, a)), lx + dx, ry + 24, lw * 0.40 - 12, 20);
      for (int k = 0; k < 4; k++) {
        double sx = bx0 + k * (segW + gap) + dx, sy = ry + 8;
        FillRound(g, SB(Fade(Track, a)), sx, sy, segW, 14, 7);
        if (k < seg) FillRound(g, SB(Fade(Acc, a)), sx, sy, segW, 14, 7);
        else if (k == seg) {
          double fr = Math.Max(0.08, Math.Min(1.0, (pv - SegEdge[k]) / (SegEdge[k + 1] - SegEdge[k])));
          FillRound(g, SB(Fade(Acc, a)), sx, sy, segW * fr, 14, 7);
          Shimmer(g, sx, sy, segW * fr, 14, 7, 1.4, t, 0.45);
        }
      }
      Txt(g, string.Format("{0}%", (int)Math.Floor(pv)), AF(16, "Segoe UI Semibold"), SB(Fade(Acc, a)), lx + lw - 60, ry + 4, 60, 24, sfR);
    }
    if (si.Hung.Count > 0) Txt(g, "Cut off (too slow): " + string.Join(", ", si.Hung.ToArray()), AF(13), SB(C("#f87171")), x + 20, y + sh - 32, sw - 40, 20);
  }
  void Curves(Graphics g, double x, double y, double cw2, double ch2, List<Curve> curves, double t) {
    Card(g, x, y, cw2, ch2);
    Txt(g, "HOW THE TRAINING IS GOING", AF(13, "Segoe UI Semibold"), SB(C("#c5cfdc")), x + 20, y + 16, cw2 * 0.6, 20);
    int ep, eps; if (!int.TryParse(S(LiveKv, "epoch"), out ep)) ep = 0; if (!int.TryParse(S(LiveKv, "epochs"), out eps)) eps = 0;
    if (ep > 0) Txt(g, "Lesson " + ep + (eps > 0 ? " of " + eps : ""), AF(15, "Segoe UI Semibold"), SB(Acc), x + cw2 * 0.5, y + 14, cw2 * 0.5 - 20, 22, sfR);
    double lgx = x + 20;
    foreach (var cv in curves) {
      g.FillEllipse(SB(cv.Col), (float)lgx, (float)(y + 48), 10, 10);
      double tw2 = g.MeasureString(cv.Label, AF(13)).Width;
      Txt(g, cv.Label, AF(13), SB(Dim), lgx + 16, y + 43, tw2 + 6, 20); lgx += tw2 + 40;
    }
    var loss = new List<Curve>(); var score = new List<Curve>();
    foreach (var cv in curves) { if (cv.Label.IndexOf("score", StringComparison.OrdinalIgnoreCase) >= 0) score.Add(cv); else loss.Add(cv); }
    double py = y + 76, ph = ch2 - 96;
    double xMax = Math.Max(2, eps); foreach (var cv in curves) xMax = Math.Max(xMax, cv.Real);
    var parts = new List<KeyValuePair<List<Curve>, string>>();
    if (loss.Count > 0) parts.Add(new KeyValuePair<List<Curve>, string>(loss, "mistake level"));
    if (score.Count > 0) parts.Add(new KeyValuePair<List<Curve>, string>(score, "quiz score"));
    double gap = 18, hh = (ph - gap * (parts.Count - 1)) / Math.Max(1, parts.Count);
    for (int pi2 = 0; pi2 < parts.Count; pi2++) {
      var set = parts[pi2].Key; double ry = py + pi2 * (hh + gap), rx = x + 64, rw = cw2 - 84, rh = hh - 10;
      double lo = 0.0, hi = 0.0; foreach (var cv in set) foreach (double v in cv.Ys) { hi = Math.Max(hi, v); lo = Math.Min(lo, v); }
      if (parts[pi2].Value == "quiz score" && hi <= 1.0) hi = 1.0; else hi = hi > lo ? hi * 1.08 : lo + 1;
      using (var gp = new Pen(Fade(LineC, 1), 1)) {
        for (int k = 0; k <= 4; k++) {
          double gy = ry + rh * k / 4; g.DrawLine(gp, (float)rx, (float)gy, (float)(rx + rw), (float)gy);
          Txt(g, string.Format("{0:0.##}", hi - (hi - lo) * k / 4), AF(11), SB(Dim), x + 6, gy - 8, 52, 16, sfR);
        }
      }
      foreach (var cv in set) {
        int k2 = cv.Ys.Count; double shown = Glide("curve|" + cv.Label, k2, 1.6);
        var pts = new List<PointF>();
        for (int j = 0; j < k2; j++) {
          double idx = k2 > 1 ? Math.Round(j * (cv.Real - 1) / (double)(k2 - 1)) : cv.Real - 1;
          pts.Add(new PointF((float)(rx + rw * idx / Math.Max(1, xMax - 1)), (float)(ry + rh * (1 - (cv.Ys[j] - lo) / (hi - lo)))));
        }
        double whole = Math.Min(k2, Math.Floor(shown)), frac = shown - whole;
        var draw = new List<PointF>(); for (int j = 0; j < Math.Max(1, whole); j++) draw.Add(pts[j]);
        if (whole >= 1 && whole < k2 && frac > 0) {
          PointF p0 = pts[(int)whole - 1], p1 = pts[(int)whole];
          draw.Add(new PointF((float)(p0.X + (p1.X - p0.X) * frac), (float)(p0.Y + (p1.Y - p0.Y) * frac)));
        }
        PointF[] arr = draw.ToArray(); PointF head = arr[arr.Length - 1];
        if (arr.Length >= 2) {
          var fill = new List<PointF>(arr); fill.Add(new PointF(head.X, (float)(ry + rh))); fill.Add(new PointF(arr[0].X, (float)(ry + rh)));
          g.FillPolygon(SB(Fade(cv.Col, 0.10)), fill.ToArray());
          using (var pen = new Pen(cv.Col, 3)) { pen.LineJoin = LineJoin.Round; g.DrawLines(pen, arr); }
        }
        double pr = 5 + 2.5 * Math.Sin(t * 4); g.FillEllipse(SB(Fade(cv.Col, 0.25)), (float)(head.X - pr * 2), (float)(head.Y - pr * 2), (float)(pr * 4), (float)(pr * 4));
        g.FillEllipse(SB(cv.Col), head.X - 5, head.Y - 5, 10, 10);
        double last = cv.Ys[Math.Max(0, Math.Min(k2, RInt(Math.Ceiling(shown))) - 1)];
        Txt(g, string.Format("{0:0.###}", last), AF(12.5, "Segoe UI Semibold"), SB(cv.Col), Math.Min(head.X + 10, rx + rw - 60), head.Y - 22, 60, 18);
      }
    }
  }
  void Ticks(Graphics g, double x, double y, double aw, double th, DateTime now, double t) {
    var ti = tickInfo;
    Card(g, x, y, aw, th);
    Txt(g, "TESTS", AF(13, "Segoe UI Semibold"), SB(C("#c5cfdc")), x + 20, y + 16, aw - 40, 20);
    string[] cn = { "passed", "failed", "skipped" }; int[] cvv = { ti.Ok, ti.Failed, ti.Skipped }; Color[] cc = { C("#22c55e"), C("#ef4444"), Dim };
    double cw3 = (aw - 40) / 3;
    for (int k = 0; k < 3; k++) {
      int v = (int)Math.Round(Glide("ticks|" + cn[k], cvv[k], 2.5));
      Color col = (k == 1 && v == 0) ? Dim : cc[k];
      Txt(g, v.ToString(CultureInfo.InvariantCulture), AF(34, "Segoe UI Semibold"), SB(col), x + 20 + k * cw3, y + 42, cw3, 44);
      Txt(g, cn[k], AF(12.5), SB(Dim), x + 22 + k * cw3, y + 88, cw3, 18);
    }
    // Let one waiting result out when its turn comes.
    int q = tickQ.Count;
    if (q > 0 && now >= tickNext) {
      var tk0 = tickQ[0]; tickQ.RemoveAt(0); tk0.At = now; tickList.Insert(0, tk0);
      while (tickList.Count > 40) tickList.RemoveAt(tickList.Count - 1);
      tickNext = now.AddSeconds(Math.Max(0.12, Math.Min(0.7, 8.0 / (q + 1))));
    }
    double ly = y + 120, rowH = 34, rows = Math.Max(0, Math.Floor((th - 132) / rowH));
    using (var lpen = new Pen(LineC)) g.DrawLine(lpen, (float)(x + 16), (float)(ly - 6), (float)(x + aw - 16), (float)(ly - 6));
    double off = 0.0;
    if (tickList.Count > 0) { double a0 = (now - tickList[0].At).TotalSeconds; if (a0 < 0.3) off = rowH * (1 - a0 / 0.3); }
    for (int i = 0; i < Math.Min(rows, tickList.Count); i++) {
      var tk = tickList[i]; double ago = (now - tk.At).TotalSeconds;
      double a = i == 0 ? Math.Min(1.0, ago / 0.3) : 1.0;
      a *= 1 - 0.55 * i / Math.Max(1, rows);
      double ry = ly + i * rowH - (i > 0 ? off : 0);
      double dx = i == 0 ? (1 - a) * 50 : 0;
      if (ago < 1.2) FillRound(g, SB(Fade(Acc, 0.18 * (1 - ago / 1.2))), x + 10, ry - 3, aw - 20, rowH - 4, 8);
      Mark(g, tk.Res, x + 18 + dx, ry + 2, 20, a);
      Txt(g, Words(tk.Name), AF(14.5), SB(Fade(Fg, a)), x + 48 + dx, ry + 2, aw * 0.62 - 40, 22);
      Txt(g, Words(ClsName(tk.Cls)), AF(12), SB(Fade(Dim, a)), x + aw * 0.62 + 12, ry + 5, aw * 0.38 - 32, 18, sfR);
    }
    if (tickList.Count == 0) Txt(g, "Tests appear here as they finish", AF(14), SB(Dim), x + 20, ly, aw - 40, 22);
  }
  // --- Label Theatre ---
  static List<int> IntList(string s) {
    var o = new List<int>();
    foreach (var p in s.Split(',')) { int v; if (!int.TryParse(p, out v)) v = 0; o.Add(v); }
    return o;
  }
  double MapX(double n, double dx, double vx, double vs, double iw) { return dx + (n - vx) / vs * iw; }
  void Theatre(Graphics g, double x, double y, double w, double h, DateTime now, double t) {
    var sh = thShow; var kv = sh.Kv; Color ac = Acc;
    Card(g, x, y, w, h);
    double te = sh.EndAt.HasValue ? (now - sh.EndAt.Value).TotalSeconds : -1.0;
    double age = (now - sh.Born).TotalSeconds;
    string phase = S(kv, "phase"); int pct; if (!int.TryParse(S(kv, "pct"), out pct)) pct = 0; int seg = SegOf(phase, pct);
    string res = S(kv, "result"), num = S(kv, "num");
    var sure = IntList(S(kv, "sure"));
    Txt(g, "LABEL BEING SCANNED", AF(13, "Segoe UI Semibold"), SB(C("#c5cfdc")), x + 20, y + 16, w * 0.6, 20);
    double stripH = 84, ix = x + 20, iy = y + 46, ihMax = h - 46 - stripH - 28;
    Bitmap img = sh.Img;
    double asp = img != null ? img.Width / (double)img.Height : 0.75;
    double iw = Math.Min(ihMax * asp, w * 0.52), ih = iw / asp;
    double slide = 1 - Ease(age / 0.6), dx = ix + 70 * slide, dy = iy + (ihMax - ih) / 2, fa = 1 - slide;
    var boxes = new List<Box>();
    for (int k = 0; k < 40; k++) {
      string b = S(kv, "box." + k); if (b.Length == 0) continue;
      var p = b.Split('|'); var ci = IntList(p[0]);
      if (ci.Count != 4) continue;
      double c0 = ci[0] / 10000.0, c1 = ci[1] / 10000.0, c2 = ci[2] / 10000.0, c3 = ci[3] / 10000.0;
      if (c2 <= c0 || c3 <= c1) continue;
      boxes.Add(new Box { K = k, L = c0, T = c1, R = c2, B = c3, Blank = (p.Length >= 2 && p[1] == "1") });
    }
    double vx = 0.0, vy = 0.0, vs = 1.0;
    if (te >= 0 && boxes.Count > 0) {
      double ul = double.MaxValue, ur = double.MinValue, ut = double.MaxValue, ub = double.MinValue;
      foreach (var bx in boxes) { ul = Math.Min(ul, bx.L); ur = Math.Max(ur, bx.R); ut = Math.Min(ut, bx.T); ub = Math.Max(ub, bx.B); }
      double s = Math.Min(1.0, Math.Max(0.4, 1.2 * Math.Max((ur - ul) * asp, (ub - ut)) / Math.Max(asp, 1.0)));
      double sx = Math.Max(0.0, Math.Min(1 - s, (ul + ur) / 2 - s / 2)), sy = Math.Max(0.0, Math.Min(1 - s, (ut + ub) / 2 - s / 2));
      double z = Ease(te / 0.8); vx = sx * z; vy = sy * z; vs = 1 + (s - 1) * z;
    }
    var state = g.Save();
    var clip = RoundPath(dx, dy, iw, ih, 10); g.SetClip(clip);
    if (img != null) {
      g.InterpolationMode = InterpolationMode.HighQualityBilinear;
      var src = new RectangleF((float)(vx * img.Width), (float)(vy * img.Height), (float)(vs * img.Width), (float)(vs * img.Height));
      g.DrawImage(img, new RectangleF((float)dx, (float)dy, (float)iw, (float)ih), src, GraphicsUnit.Pixel);
      g.FillRectangle(SB(Fade(Bg, 1 - 0.82 * fa + (te < 0 ? 0.10 : 0.0))), (float)dx, (float)dy, (float)iw, (float)ih);
    } else { g.FillRectangle(SB(Track), (float)dx, (float)dy, (float)iw, (float)ih); Txt(g, "photo on its way", AF(14), SB(Dim), dx, dy + ih / 2 - 10, iw, 20, sfC); }
    if (te < 0) {
      if (seg == 0 || seg == 2) {
        double ly = dy + ih * (0.5 + 0.46 * Math.Sin(t * 1.9)); Color red = C("#ef4444");
        Band(g, new RectangleF((float)dx, (float)(ly - 14), (float)iw, 28), 90, Fade(red, 0), Fade(red, 0.45), Fade(red, 0));
        using (var pen = new Pen(Fade(C("#fca5a5"), 0.95), 2)) g.DrawLine(pen, (float)dx, (float)ly, (float)(dx + iw), (float)ly);
      } else if (seg == 1) {
        double bxp = dx - 60 + (iw + 120) * ((t % 2.6) / 2.6);
        Band(g, new RectangleF((float)(bxp - 60), (float)dy, 120, (float)ih), 0, Fade(ac, 0), Fade(ac, 0.35), Fade(ac, 0));
        double tick = Math.Floor(t * 3);
        for (int i = 0; i < 9; i++) {
          double hsh = Math.Abs(((tick * 7919 + i * 104729) * 2654435761.0) % 1000003) / 1000003.0;
          double hsh2 = Math.Abs(((tick * 15485863 + i * 32452843.0) * 40503.0) % 999983) / 999983.0;
          double fx = dx + iw * (0.1 + 0.8 * hsh), fy = dy + ih * (0.15 + 0.7 * hsh2), al = 1 - ((t * 3) % 1);
          using (var pen = new Pen(Fade(ac, 0.9 * al), 2)) g.DrawRectangle(pen, (float)fx, (float)fy, (float)(iw * 0.035), (float)(ih * 0.03));
        }
      } else {
        using (var pen = new Pen(Fade(ac, 0.35 + 0.35 * Math.Sin(t * 6)), 6)) g.DrawRectangle(pen, (float)dx, (float)dy, (float)iw, (float)ih);
      }
    } else if (Eq(res, "hung") || Eq(res, "error")) {
      g.FillRectangle(SB(Fade(C("#ef4444"), 0.22 * Ease(te / 0.5))), (float)dx, (float)dy, (float)iw, (float)ih);
    }
    string bar = S(kv, "bar");
    double[] barC = null;
    if (te >= 0) {
      Match bm = Regex.Match(bar, @"^(\d+),(\d+),(\d+),(\d+)", IC);
      int b1, b2, b3, b4;
      // PS threw on a number past int range (no glow that frame); here the glow is skipped.
      if (bm.Success && int.TryParse(bm.Groups[1].Value, out b1) && int.TryParse(bm.Groups[2].Value, out b2) && int.TryParse(bm.Groups[3].Value, out b3) && int.TryParse(bm.Groups[4].Value, out b4)) {
        double l = MapX(b1 / 10000.0, dx, vx, vs, iw), tp = MapX(b2 / 10000.0, dy, vy, vs, ih), r = MapX(b3 / 10000.0, dx, vx, vs, iw), bt = MapX(b4 / 10000.0, dy, vy, vs, ih);
        Color blue = C("#38bdf8"); double al = Ease(te / 0.4) * (0.55 + 0.25 * Math.Sin(t * 5));
        g.FillRectangle(SB(Fade(blue, 0.18 * al)), (float)l, (float)tp, (float)(r - l), (float)(bt - tp));
        using (var pen = new Pen(Fade(blue, al), 3)) g.DrawRectangle(pen, (float)l, (float)tp, (float)(r - l), (float)(bt - tp));
        barC = new double[] { (l + r) / 2, (tp + bt) / 2 };
      }
    }
    g.Restore(state); clip.Dispose();
    // The number strip.
    int n = num.Length;
    string ups = S(kv, "ups"), upsV = ""; var upsA = new List<int>();
    if (ups.Length > 0) { var pp = ups.Split('|'); upsV = pp[0]; if (pp.Length >= 2) upsA = IntList(pp[1]); }
    bool showUps = upsV.Length > 0 && (te < 0 || Eq(res, "ups") || n == 0);
    int sn = (te >= 0 && n > 0 && !Eq(res, "ups")) ? n : showUps ? upsV.Length : 22;
    double sx0 = x + 20, sw = w - 40, sy0 = y + h - stripH, groups = Math.Ceiling(sn / 4.0) - 1;
    double slw = Math.Min(36.0, (sw - 10 * groups) / Math.Max(1, sn)), slh = Math.Min(48.0, slw * 1.45);
    double totW = slw * sn + 10 * groups; sx0 += (sw - totW) / 2;
    string cap = (te >= 0 && Eq(res, "ups")) ? "UPS STICKER NUMBER" : te >= 0 ? "DIGITS GATHERED" : showUps ? "UPS STICKER: WHAT THE READS AGREE ON" : "DIGITS: WAITING FOR THE SCAN TO FINISH";
    Txt(g, cap, AF(11.5, "Segoe UI Semibold"), SB(Dim), x + 20, sy0 - 20, sw, 16, sfC);
    var slots = new List<double>(); Font cf = AF(Math.Max(10.0, slh * 0.62), "Consolas");
    for (int k = 0; k < sn; k++) {
      double qx = sx0 + k * slw + 10 * Math.Floor(k / 4.0);
      slots.Add(qx);
      FillRound(g, SB(Track), qx + 1, sy0, slw - 2, slh, 6);
    }
    if (te < 0 && !showUps) Shimmer(g, sx0, sy0, totW, slh, 6, 1.8, t, 0.18);
    if (showUps) {
      for (int k = 0; k < sn; k++) {
        char ch = upsV[k]; Color col = ch == '.' ? Dim : k < upsA.Count ? SureCol(upsA[k]) : Fg;
        Txt(g, ch == '.' ? "?" : ch.ToString(), cf, SB(col), slots[k], sy0 + slh * 0.12, slw, slh, sfC);
      }
    }
    double waveEnd = 0.0;
    if (te >= 0 && n > 0 && !Eq(res, "ups")) {
      var byK = new Dictionary<int, Box>(); foreach (var bx in boxes) byK[bx.K] = bx;
      double[] from0 = barC != null ? barC : new double[] { dx + iw / 2, dy + ih / 2 };
      for (int k = 0; k < n; k++) {
        int s = k < sure.Count ? sure[k] : 100; Color col = SureCol(s);
        Box bx = byK.ContainsKey(k) ? byK[k] : null; bool blank = bx != null && bx.Blank;
        double pk = 0.55 + 0.05 * k, fk = 1.05 + 0.06 * k, u = (te - fk) / 0.75; waveEnd = fk + 0.75;
        double tx = slots[k], ty = sy0;
        string dg = num[k].ToString();
        if (bx != null) {
          double l = MapX(bx.L, dx, vx, vs, iw), tp = MapX(bx.T, dy, vy, vs, ih), r = MapX(bx.R, dx, vx, vs, iw), bt = MapX(bx.B, dy, vy, vs, ih);
          if (te >= pk && u < 1) {
            double pop = Math.Exp(-(te - pk) * 7), gw = 3 * pop;
            var st2 = g.Save(); g.SetClip(new RectangleF((float)dx, (float)dy, (float)iw, (float)ih));
            if (u > 0) g.FillRectangle(SB(Fade(Bg, 0.6)), (float)l, (float)tp, (float)(r - l), (float)(bt - tp));
            using (var pen = new Pen(Fade(col, 0.6 + 0.4 * pop), (float)(2 + gw))) g.DrawRectangle(pen, (float)(l - gw), (float)(tp - gw), (float)(r - l + 2 * gw), (float)(bt - tp + 2 * gw));
            g.Restore(st2);
          }
          if (u > 0 && u < 1) {
            double e = Ease(u), arc = 70 * Math.Sin(Math.PI * u);
            double fw = (r - l) + (slw - 4 - (r - l)) * e, fh = (bt - tp) + (slh - (bt - tp)) * e;
            double fx = l + (tx + 2 - l) * e, fy = tp + (ty - tp) * e - arc;
            FillRound(g, SB(Fade(col, 0.35)), fx - 4, fy - 4, fw + 8, fh + 8, 6);
            if (img != null) {
              g.InterpolationMode = InterpolationMode.HighQualityBilinear;
              var src = new RectangleF((float)(bx.L * img.Width), (float)(bx.T * img.Height), (float)((bx.R - bx.L) * img.Width), (float)((bx.B - bx.T) * img.Height));
              g.DrawImage(img, new RectangleF((float)fx, (float)fy, (float)fw, (float)fh), src, GraphicsUnit.Pixel);
            }
            if (u > 0.6) Txt(g, dg, cf, SB(Fade(col, (u - 0.6) / 0.4)), fx, fy + fh * 0.12, fw, fh, sfC);
          }
        } else if (u > 0 && u < 1) {
          double e = Ease(u), arc = 50 * Math.Sin(Math.PI * u);
          Txt(g, dg, cf, SB(Fade(col, 0.4 + 0.6 * u)), from0[0] + (tx - from0[0]) * e, from0[1] + (ty - from0[1]) * e - arc + slh * 0.12, slw, slh, sfC);
        }
        if (u >= 1) {
          double land = Math.Exp(-(u - 1) * 6);
          FillRound(g, SB(Fade(col, 0.16 + 0.3 * land)), tx + 1, ty, slw - 2, slh, 6);
          if (blank) {
            using (var pen = new Pen(C("#ef4444"), 3)) {
              double m = slw * 0.25;
              g.DrawLine(pen, (float)(tx + m), (float)(ty + m), (float)(tx + slw - m), (float)(ty + slh - m)); g.DrawLine(pen, (float)(tx + slw - m), (float)(ty + m), (float)(tx + m), (float)(ty + slh - m));
            }
          } else Txt(g, dg, cf, SB(col), tx, ty + slh * 0.12, slw, slh, sfC);
        }
      }
    }
    // Words on the right.
    double cx = dx + iw + 24, cw = x + w - 20 - cx, cy = iy;
    if (cw < 60) return;
    Txt(g, Words(S(kv, "name")), AF(22, "Segoe UI Semibold"), SB(Fade(Fg, fa)), cx, cy, cw, 30);
    string fr = S(kv, "frames"), sc = S(kv, "secs");
    Txt(g, (fr.Length > 0 ? fr + " photos" : "") + (fr.Length > 0 && sc.Length > 0 ? "  -  " : "") + (sc.Length > 0 ? sc + " s" : ""), AF(13), SB(Dim), cx, cy + 32, cw, 18);
    cy += 58;
    if (te < 0) {
      g.DrawString(phase, AF(15), SB(Fg), new RectangleF((float)cx, (float)cy, (float)cw, 42), sfW); cy += 48;
      double gap = 5, segW = (cw - 3 * gap) / 4, pv = Glide("th|" + sh.Id, pct, 2.0);
      for (int k = 0; k < 4; k++) {
        double qx = cx + k * (segW + gap);
        FillRound(g, SB(Track), qx, cy, segW, 10, 5);
        if (k < seg) FillRound(g, SB(ac), qx, cy, segW, 10, 5);
        else if (k == seg) { double f2 = Math.Max(0.08, Clamp01((pv - SegEdge[k]) / (SegEdge[k + 1] - SegEdge[k]))); FillRound(g, SB(ac), qx, cy, segW * f2, 10, 5); Shimmer(g, qx, cy, segW * f2, 10, 5, 1.4, t, 0.45); }
        Txt(g, SegNames[k], AF(11), SB(k == seg ? Fg : Dim), qx, cy + 13, segW, 16, sfC);
      }
      cy += 40;
      var s2 = S(kv, "step2").Split('|');
      if (sh.S2 != null && s2.Length >= 7 && seg >= 2) {
        double flash = Math.Exp(-(now - sh.S2At).TotalSeconds * 4);
        string cap2 = "Photo " + s2[0] + ": barcode area " + s2[1] + " of " + s2[2] + ", cleanup " + s2[3] + " of " + s2[4] + " (" + s2[5] + ")" + (s2[6] == "1" ? ", Data Matrix" : "");
        g.DrawString(cap2, AF(13), SB(Dim), new RectangleF((float)cx, (float)cy, (float)cw, 36), sfW); cy += 40;
        double avail = y + h - stripH - 30 - cy;
        if (avail > 40) {
          Bitmap s2i = sh.S2; double k2 = Math.Min(cw / s2i.Width, avail / s2i.Height);
          double w2 = s2i.Width * k2, h2 = s2i.Height * k2;
          g.InterpolationMode = k2 >= 2 ? InterpolationMode.NearestNeighbor : InterpolationMode.HighQualityBilinear;
          g.DrawImage(s2i, (float)cx, (float)cy, (float)w2, (float)h2);
          using (var pen = new Pen(Fade(C("#ef4444"), 0.35 + 0.65 * flash), (float)(2 + 3 * flash))) g.DrawRectangle(pen, (float)cx, (float)cy, (float)w2, (float)h2);
          double ly = cy + h2 * (0.5 + 0.48 * Math.Sin(t * 3.1));
          using (var pen = new Pen(Fade(C("#fca5a5"), 0.8), 2)) g.DrawLine(pen, (float)cx, (float)ly, (float)(cx + w2), (float)ly);
        }
      } else if (upsV.Length > 0) {
        var rd = ups.Split('|'); Txt(g, "UPS sticker found: " + (rd.Length >= 3 ? rd[2] : "?") + " reads so far", AF(14), SB(C("#f59e0b")), cx, cy, cw, 20);
      }
      return;
    }
    // The verdict, once the digits have landed.
    double vt = te - ((Eq(res, "hung") || Eq(res, "error")) ? 0.3 : Math.Max(1.0, waveEnd - 0.2));
    if (vt < 0) { Txt(g, "Gathering the digits", AF(15), SB(Dim), cx, cy, cw, 22); return; }
    string rk = S(kv, "rank"); string vtxt, vcol;
    switch (res.ToLowerInvariant()) {
      case "right": vtxt = "RIGHT"; vcol = "#22c55e"; break;
      case "inlist": vtxt = "IN THE LIST" + (rk.Length > 0 ? " (#" + rk + ")" : ""); vcol = "#f59e0b"; break;
      case "wrong": vtxt = "WRONG"; vcol = "#ef4444"; break;
      case "ups": vtxt = "UPS STICKER"; vcol = "#a16207"; break;
      case "hung": vtxt = "CUT OFF (TOO SLOW)"; vcol = "#ef4444"; break;
      case "error": vtxt = "STOPPED BY AN ERROR"; vcol = "#ef4444"; break;
      default: vtxt = "DONE"; vcol = "#3b82f6"; break;
    }
    double pop2 = 1 + 0.35 * Math.Exp(-vt * 7) * Math.Cos(vt * 18); Color vc = C(vcol);
    double bw2 = Math.Min(cw, 260.0) * pop2, bh2 = 50 * pop2;
    FillRound(g, SB(Fade(vc, Ease(vt / 0.25))), cx, cy + 25 - bh2 / 2, bw2, bh2, 12);
    Txt(g, vtxt, AF(22 * pop2, "Segoe UI Semibold"), SB(Color.White), cx, cy + 25 - 15 * pop2, bw2, 34 * pop2, sfC);
    if (Eq(res, "right")) {
      for (int i = 0; i < 14; i++) {
        double an = i * 0.4488 + 0.3, d = 30 + 140 * Ease(vt / 0.9), al = 1 - Clamp01(vt / 1.1);
        g.FillEllipse(SB(Fade((i % 2) != 0 ? vc : C("#fde047"), al)), (float)(cx + bw2 / 2 + d * Math.Cos(an) - 4), (float)(cy + 25 + d * 0.6 * Math.Sin(an) - 4), 8, 8);
      }
    }
    cy += 66;
    var top2 = S(kv, "top").Split('|');
    if (top2[0].Length > 0) {
      double ta = Ease((vt - 0.2) / 0.4);
      Txt(g, "Top answer", AF(12), SB(Fade(Dim, ta)), cx, cy, cw, 16);
      Txt(g, top2[0], AF(17, "Consolas"), SB(Fade(Fg, ta)), cx, cy + 16, cw, 24);
      string how = S(kv, "how");
      if (top2.Length >= 2 && top2[1].Length > 0) Txt(g, top2[1] + "% sure" + (how.Length > 0 ? "  -  " + how : ""), AF(12), SB(Fade(Dim, ta)), cx, cy + 42, cw, 18);
    }
  }

  // CPU / memory / GPU rings, top right.
  void Rings(Graphics g, int w) {
    string[] nm = { "CPU", "RAM", "GPU" }; int[] val = { VmCpu, VmMem, 0 }; string[] cl = { "#60a5fa", "#a78bfa", "#4b5563" };
    double r = 21, step = 64, x0 = w - 28 - 3 * step + 10, top = 66;
    for (int i = 0; i < 3; i++) {
      double cx = x0 + i * step + r;
      using (var pt = new Pen(Track, 6)) g.DrawEllipse(pt, (float)(cx - r), (float)top, (float)(2 * r), (float)(2 * r));
      double sweep = 3.6 * Math.Max(0, Math.Min(100, val[i]));
      if (sweep > 0) using (var pv = new Pen(C(cl[i]), 6)) { pv.StartCap = LineCap.Round; pv.EndCap = LineCap.Round; g.DrawArc(pv, (float)(cx - r), (float)top, (float)(2 * r), (float)(2 * r), -90, (float)sweep); }
      string v = i == 2 ? "off" : val[i].ToString(CultureInfo.InvariantCulture) + "%";
      Txt(g, v, AF(12, "Segoe UI Semibold"), SB(Fg), cx - r, top + r - 9, 2 * r, 18, sfC);
      Txt(g, nm[i], AF(11, "Segoe UI Semibold"), SB(Dim), cx - 30, top + 2 * r + 2, 60, 16, sfC);
    }
  }
  double StageStrip(Graphics g, double x, double y, double aw, StageInfo si2, double t) {
    int n = si2.Names.Count; if (n == 0) return 0;
    double gap = 8, cw = (aw - gap * (n - 1)) / n, ch = 30; Color ac = Acc;
    for (int i = 0; i < n; i++) {
      double cx = x + i * (cw + gap); int k = i + 1; Color col;
      if (k < si2.Now) { FillRound(g, SB(Mix(Track, C("#22c55e"), 0.25)), cx, y, cw, ch, 15); col = Fg; Mark(g, "ok", cx + 8, y + 7, 16, 1); }
      else if (k == si2.Now) { FillRound(g, SB(Fade(ac, 0.55 + 0.3 * Math.Sin(t * 3.2))), cx, y, cw, ch, 15); col = Color.White; }
      else { FillRound(g, SB(Track), cx, y, cw, ch, 15); col = Dim; }
      Txt(g, si2.Names[i], AF(12.5, "Segoe UI Semibold"), SB(col), cx + 28, y + 7, cw - 34, 18);
    }
    return ch + 10;
  }
  void StageView(Graphics g, double x, double y, double aw, double ah, StageInfo si2, double t, DateTime now) {
    Color ac = Acc;
    Card(g, x, y, aw, ah);
    string cur = (si2 != null && si2.Now >= 1 && si2.Now <= si2.Names.Count) ? si2.Names[si2.Now - 1] : StageText;
    Txt(g, "NOW", AF(12, "Segoe UI Semibold"), SB(ac), x + 20, y + 16, 200, 18);
    Txt(g, cur, AF(30, "Segoe UI Semibold"), SB(Fg), x + 20, y + 36, aw - 40, 42);
    double ly = y + 92, lw = Math.Floor((aw - 60) * 0.58), rx = x + 40 + lw;
    if (bldSeen.Count > 0) {
      Txt(g, "BUILD STEPS (gradle)", AF(12, "Segoe UI Semibold"), SB(Dim), x + 20, ly, 300, 18);
      double ry = ly + 24;
      for (int i = 0; i < bldSeen.Count && ry < y + ah - 30; i++) {
        var b = bldSeen[i]; int age = Math.Max(0, RInt((now - b.At).TotalSeconds));
        if (i == 0) {
          FillRound(g, SB(Fade(ac, 0.22 + 0.1 * Math.Sin(t * 3))), x + 14, ry - 3, lw, 30, 10);
          Txt(g, b.Task, AF(17, "Consolas"), SB(Fg), x + 24, ry, lw - 90, 24);
          Txt(g, age.ToString(CultureInfo.InvariantCulture) + " s", AF(14), SB(Fg), x + 14, ry + 2, lw - 10, 22, sfR);
          ry += 36;
        } else {
          Txt(g, b.Task, AF(14, "Consolas"), SB(Fade(Dim, 1 - 0.1 * i)), x + 24, ry, lw - 90, 20);
          Mark(g, "ok", x + lw - 30, ry + 2, 14, 1 - 0.1 * i);
          ry += 26;
        }
      }
    } else {
      double ph = (t * 0.35) % 1;
      FillRound(g, SB(Track), x + 20, ly + 10, lw, 10, 5);
      FillRound(g, SB(ac), x + 20 + (lw - 80) * (0.5 - 0.5 * Math.Cos(ph * 2 * Math.PI)), ly + 10, 80, 10, 5);
      Txt(g, StageText, AF(15), SB(Dim), x + 20, ly + 32, lw, 22);
    }
    if (si2 != null && (si2.Mem.Length > 0 || si2.Top.Count > 0)) {
      Txt(g, "IN THE BOX", AF(12, "Segoe UI Semibold"), SB(Dim), rx, ly, 200, 18);
      double ry = ly + 24;
      if (si2.Cpu.Length > 0) { Txt(g, "CPU " + si2.Cpu + "%", AF(18, "Segoe UI Semibold"), SB(Fg), rx, ry, aw - lw - 70, 26); ry += 30; }
      if (si2.Mem.Length > 0) { Txt(g, "Memory " + si2.Mem, AF(14), SB(Fg), rx, ry, aw - lw - 70, 22); ry += 28; }
      foreach (var p in si2.Top) {
        if (ry > y + ah - 50) break;
        Txt(g, p, AF(14, "Consolas"), SB(Dim), rx, ry, aw - lw - 70, 20); ry += 22;
      }
      if (si2.Quiet.Length > 0) {
        int qv; int.TryParse(si2.Quiet, out qv);
        Color qc = qv >= 900 ? C("#f59e0b") : Dim;
        Txt(g, "No new output for " + si2.Quiet + " s", AF(13), SB(qc), rx, y + ah - 34, aw - lw - 70, 20);
      }
    }
  }

  // --- One frame of the Animated view ---
  // Frame meter (owner, Dec 21: is the lag the frame rate or a busy CPU?): frames per second and draw time, bottom right.
  double fpsAvg = 0, drawAvg = 0; System.Diagnostics.Stopwatch drawSw = new System.Diagnostics.Stopwatch();
  public bool ShowMeter = true;
  public void Render(Graphics g, int w, int h) {
    drawSw.Restart();
    var st0 = g.Save();
    try { RenderFrame(g, w, h); } finally { g.Restore(st0); }
    double ms = drawSw.Elapsed.TotalMilliseconds;
    drawAvg = drawAvg <= 0 ? ms : drawAvg * 0.9 + ms * 0.1;
    if (dt > 0) { double f = 1.0 / dt; fpsAvg = fpsAvg <= 0 ? f : fpsAvg * 0.9 + f * 0.1; }
    double gap = gapSw.IsRunning ? gapSw.Elapsed.TotalMilliseconds : 0; gapSw.Restart();
    try { FrameLog(gap, ms); } catch { }
    if (ShowMeter) Txt(g, string.Format(CultureInfo.InvariantCulture, "{0:0} fps  |  draw {1:0.0} ms", fpsAvg, drawAvg), AF(13, "Consolas"), SB(Dim), 0, h - 22, w - 10, 20, sfR);
  }
  // Frame log (owner, Dec 21: see dropped frames and stutter, not only the averages above): one line per second of
  // drawing into <FrameLogDir>\frames-<yyyyMMdd-HH>.txt: frames drawn, longest gap between two frames, gaps over
  // 25 / 50 / 100 ms (at ~60 fps a frame is ~16 ms: over 25 = a dropped frame, over 50 = a visible stutter), draw time
  // average / max, whole-PC CPU % and this window's own CPU %. Only numbers and the scene name; the Helper hands the
  // files to the private results repo on a `shot` job. 48 files (hours) kept at most.
  public string FrameLogDir = null;
  public const string FrameHeader = "time|scene|frames|gap_max_ms|gaps_over_25|over_50|over_100|draw_avg_ms|draw_max_ms|cpu_pct|window_cpu_pct";
  System.Diagnostics.Stopwatch gapSw = new System.Diagnostics.Stopwatch();
  DateTime flSec = DateTime.MinValue, flFlush = DateTime.MinValue; string flHour = null;
  int flN = 0, fl25 = 0, fl50 = 0, fl100 = 0; double flGapMax = 0, flDrawSum = 0, flDrawMax = 0;
  StringBuilder flBuf = new StringBuilder();
  long cpuIdle0 = -1, cpuTot0 = 0; double ownCpu0 = -1; DateTime cpuAt0 = DateTime.MinValue;
  [DllImport("kernel32.dll")] static extern bool GetSystemTimes(out long idle, out long kernel, out long user);
  void FrameLog(double gap, double ms) {
    if (FrameLogDir == null) return;
    DateTime now = DateTime.Now; DateTime sec = new DateTime(now.Ticks - now.Ticks % TimeSpan.TicksPerSecond);
    if (sec != flSec) { FrameLine(now); flSec = sec; flN = 0; fl25 = 0; fl50 = 0; fl100 = 0; flGapMax = 0; flDrawSum = 0; flDrawMax = 0; }
    if (gap > 0 && gap < 2000) {   // a longer gap = the window was hidden / minimized, not a stutter
      if (gap > flGapMax) flGapMax = gap;
      if (gap > 25) fl25++; if (gap > 50) fl50++; if (gap > 100) fl100++;
    }
    flN++; flDrawSum += ms; if (ms > flDrawMax) flDrawMax = ms;
    if (now >= flFlush) { FrameFlush(); flFlush = now.AddSeconds(10); }
  }
  void FrameLine(DateTime now) {
    // CPU since the last line (whole PC from GetSystemTimes; kernel time includes idle time).
    string cpu = "", own = "";
    long idle, kern, user;
    if (GetSystemTimes(out idle, out kern, out user)) {
      long tot = kern + user;
      if (cpuIdle0 >= 0 && tot > cpuTot0) cpu = (100.0 * (1.0 - (double)(idle - cpuIdle0) / (tot - cpuTot0))).ToString("0", CultureInfo.InvariantCulture);
      cpuIdle0 = idle; cpuTot0 = tot;
    }
    double oc; using (var me = System.Diagnostics.Process.GetCurrentProcess()) oc = me.TotalProcessorTime.TotalSeconds;
    if (ownCpu0 >= 0 && now > cpuAt0) own = (100.0 * (oc - ownCpu0) / ((now - cpuAt0).TotalSeconds * Environment.ProcessorCount)).ToString("0.0", CultureInfo.InvariantCulture);
    ownCpu0 = oc; cpuAt0 = now;
    if (flN == 0 || flSec == DateTime.MinValue) return;
    string hour = flSec.ToString("yyyyMMdd-HH", CultureInfo.InvariantCulture);
    if (flHour != null && hour != flHour) FrameFlush();
    flHour = hour;
    string sc = Regex.Replace((Scene ?? "x").Replace('+', '_').ToLowerInvariant(), "[^a-z_]", ""); if (sc.Length == 0) sc = "x"; if (sc.Length > 30) sc = sc.Substring(0, 30);
    flBuf.Append(string.Format(CultureInfo.InvariantCulture, "{0}|{1}|{2}|{3:0.0}|{4}|{5}|{6}|{7:0.0}|{8:0.0}|{9}|{10}\n",
      flSec.ToString("HH:mm:ss", CultureInfo.InvariantCulture), sc, flN, flGapMax, fl25, fl50, fl100, flDrawSum / flN, flDrawMax, cpu, own));
  }
  public void FrameFlush() {
    if (FrameLogDir == null || flBuf.Length == 0 || flHour == null) return;
    try {
      string f = Path.Combine(FrameLogDir, "frames-" + flHour + ".txt");
      bool fresh = !File.Exists(f);
      File.AppendAllText(f, (fresh ? FrameHeader + "\n" : "") + flBuf.ToString(), Encoding.ASCII);
      if (fresh) {
        var all = new List<string>(Directory.GetFiles(FrameLogDir, "frames-*.txt")); all.Sort(StringComparer.Ordinal);
        for (int i = 0; i < all.Count - 48; i++) File.Delete(all[i]);
      }
    } catch { }
    flBuf.Length = 0;
  }
  void RenderFrame(Graphics g, int w, int h) {
    Housekeep();
    DateTime now = NowT();
    dt = LastFrame.HasValue ? Math.Max(0.0, Math.Min(0.25, (now - LastFrame.Value).TotalSeconds)) : 0.05;
    LastFrame = now;
    double t = (now - now.Date).TotalSeconds;
    g.SmoothingMode = SmoothingMode.AntiAlias; g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit; g.Clear(Bg);
    // Scale to fit (owner, Dec 20): the layout is drawn for 1256x820; a smaller window shrinks it whole instead of cutting it off.
    double fitS = Math.Min(1.0, Math.Min(w / 1232.0, h / 796.0));
    if (fitS < 0.999) { g.ScaleTransform((float)fitS, (float)fitS); w = (int)Math.Ceiling(w / fitS); h = (int)Math.Ceiling(h / fitS); }
    Color ac = Acc;
    using (var gp = new GraphicsPath()) {
      gp.AddEllipse((float)(-w * 0.35), (float)(-h * 0.7), (float)(w * 1.1), (float)(h * 1.15));
      using (var pg = new PathGradientBrush(gp)) { pg.CenterColor = Fade(ac, 0.10 + 0.04 * Math.Sin(t * 0.9)); pg.SurroundColors = new Color[] { Fade(ac, 0) }; g.FillPath(pg, gp); }
    }
    Rings(g, w);
    if (!Eq(ViewSt, "job")) { Scene = "idle"; Idle(g, w, h, t); return; }
    double pad = 28, btnRoom = 230;
    LTxt(g, "kind", KindText, AF(14, "Segoe UI Semibold"), SB(ac), pad, 22, w - 2 * pad - btnRoom, 20, sfL);
    LTxt(g, "title", Regex.Replace(TitleText == null ? "" : TitleText, "^Running: ", "", IC), AF(36, "Segoe UI Semibold"), SB(Fg), pad - 2, 42, w - 2 * pad - btnRoom, 50, sfL);
    LTxt(g, "stage", StageText, AF(18), SB(Dim), pad, 94, w - 2 * pad - btnRoom, 28, sfL);
    double bx = pad, by = 136, bw = w - 2 * pad, bh = 30;
    bool barOn = Lay("bar", ref bx, ref by, ref bw, ref bh); bw = Math.Max(bw, 2 * bh);
    double goal = BarGoal;
    if (BarTyp > 0 && JobT.HasValue) goal = Math.Max(goal, Math.Min(0.95, (now - JobT.Value).TotalSeconds / BarTyp));
    if (!barOn) { }
    else if (FillRoundT(g, bx, by, bw, bh) && goal < 0) {
      double ph = (t * 0.45) % 2; double pos = ph < 1 ? ph : 2 - ph; pos = (1 - Math.Cos(pos * Math.PI)) / 2;
      double sw = bw * 0.24;
      var state = g.Save(); var p = RoundPath(bx, by, bw, bh, 15); g.SetClip(p);
      double sx = bx + (bw - sw) * pos;
      Band(g, new RectangleF((float)sx, (float)by, (float)sw, (float)bh), 0, Fade(ac, 0), ac, Fade(ac, 0));
      p.Dispose(); g.Restore(state);
      Txt(g, "no time estimate yet", AF(14), SB(Fg), bx + 14, by + 6, bw - 28, 20, sfR);
    } else {
      double v = Glide("bar", goal, 1.4);
      double fw = Math.Max(bh, bw * v);
      using (var lg = new LinearGradientBrush(new RectangleF((float)bx, (float)by, (float)fw, (float)bh), Mix(ac, Bg, 0.45), ac, 0f)) FillRound(g, lg, bx, by, fw, bh, 15);
      Shimmer(g, bx, by, fw, bh, 15, 2.2, t, 0.28);
      string pt = string.Format("{0}%", (int)Math.Floor(100 * goal));   // the text line's number at once; only the fill glides (Dec 21: 97% beside "100% done")
      if (fw > 90) Txt(g, pt, AF(16, "Segoe UI Semibold"), SB(Color.White), bx, by + 4, fw - 14, 22, sfR);
      else Txt(g, pt, AF(16, "Segoe UI Semibold"), SB(Fg), bx + fw + 10, by + 4, 80, 22);
    }
    TimeSpan el = JobT.HasValue ? now - JobT.Value : TimeSpan.Zero; if (el.Ticks < 0) el = TimeSpan.Zero;
    string clock = string.Format("{0}:{1:00}:{2:00}", (int)Math.Floor(el.TotalHours), el.Minutes, el.Seconds);
    Font cfn = AF(40, "Segoe UI Semibold"); LTxt(g, "clock", clock, cfn, SB(Fg), pad - 2, 176, 300, 54, sfL);
    double cwid = Moved("clock") ? 0 : g.MeasureString(clock, cfn).Width;
    LTxt(g, "est", EstText, AF(16), SB(Dim), pad + cwid + 16, 196, w - 2 * pad - cwid - 16, 24, sfL);
    // Body.
    Hashtable kv = LiveKv; double top = 248;
    var tiles = new List<Tile>();
    foreach (var k in KeysNum(kv, @"^stat\.\d+$")) {
      var p = S(kv, k).Split(new char[] { '|' }, 3);
      tiles.Add(new Tile { Label = p[0], Value = p.Length >= 2 ? p[1] : "", Col = (p.Length >= 3 && Regex.IsMatch(p[2], "^#[0-9a-fA-F]{6}$", IC)) ? C(p[2]) : Fg });
    }
    var si = scanInfo; var ti = tickInfo;
    TheatreStep(now); bool th = si != null && thShow != null;
    if (tiles.Count == 0 && si != null && si.Total > 0 && !th) {
      tiles.Add(new Tile { Label = "Scans finished", Value = Math.Max(0, si.Written) + " of " + si.Total, Col = Fg });
      tiles.Add(new Tile { Label = "Running now", Value = si.Running.ToString(CultureInfo.InvariantCulture), Col = ac });
      tiles.Add(new Tile { Label = "Cut off (too slow)", Value = si.Hung.Count.ToString(CultureInfo.InvariantCulture), Col = si.Hung.Count > 0 ? C("#f87171") : Dim });
    }
    { double tx = pad, ty = top, tw = w - 2 * pad, tq = 0; bool mv = Moved("tiles");
      if (Lay("tiles", ref tx, ref ty, ref tw, ref tq)) { double used = Tiles(g, tx, ty, tw, tiles, now); if (!mv) top += used; } }
    var sg = stageInfo;
    if (sg != null && sg.Names.Count > 0) { double tx = pad, ty = top, tw = w - 2 * pad, tq = 0; bool mv = Moved("strip");
      if (Lay("strip", ref tx, ref ty, ref tw, ref tq)) { double used = StageStrip(g, tx, ty, tw, sg, t); if (!mv) top += used; } }
    top += 2; double bodyH = h - top - 20, bodyW = w - 2 * pad;
    if (bodyH < 80) { Scene = "job"; return; }
    var curves = ReadCurves(kv);
    var panels = new List<string>();
    foreach (var k in KeysNum(kv, @"^panel\.\d+$")) { if (!(curves.Count > 0 && S(kv, k).StartsWith("curve", StringComparison.OrdinalIgnoreCase))) panels.Add(k); }
    bool scanBusy = si != null && (si.Total > 0 || si.Stages.Count > 0);
    bool focus = Eq(S(kv, "focus"), "panels") && panels.Count > 0 && !scanBusy;
    string left, right;
    if (focus) { left = "panels"; right = curves.Count > 0 ? "curves" : ti != null ? "ticks" : ""; }
    else {
      left = scanBusy ? "scans" : curves.Count > 0 ? "curves" : panels.Count > 0 ? "panels" : "";
      right = ti != null ? "ticks" : (panels.Count > 0 && left != "panels") ? "panels" : "";
    }
    double rw = (left.Length > 0 && right.Length > 0) ? Math.Floor(bodyW * 0.38) : right.Length > 0 ? bodyW : 0;
    double lw = left.Length > 0 ? bodyW - rw - (rw != 0 ? 16 : 0) : 0;
    if (left == "scans" && th) {
      double thW = Math.Floor(bodyW * 0.64); right = ""; Scene = "theatre+scans";
      double ax = pad, ay = top, aw = thW, ah = bodyH;
      if (Lay("theatre", ref ax, ref ay, ref aw, ref ah)) Theatre(g, ax, ay, aw, ah, now, t);
      ax = pad + thW + 16; ay = top; aw = bodyW - thW - 16; ah = bodyH;
      if (Lay("scans", ref ax, ref ay, ref aw, ref ah)) Scans(g, ax, ay, aw, ah, now, t);
      return;
    }
    if (left.Length == 0 && right.Length == 0) Scene = "stageview";
    else Scene = left.Length > 0 && right.Length > 0 ? left + "+" + right : left + right;
    { double ax = pad, ay = top, aw = lw, ah = bodyH;
      if (left == "scans" && Lay("scans", ref ax, ref ay, ref aw, ref ah)) Scans(g, ax, ay, aw, ah, now, t);
      else if (left == "curves" && Lay("curves", ref ax, ref ay, ref aw, ref ah)) Curves(g, ax, ay, aw, ah, curves, t);
      ax = w - pad - rw; ay = top; aw = rw; ah = bodyH;
      if (right == "ticks" && Lay("ticks", ref ax, ref ay, ref aw, ref ah)) Ticks(g, ax, ay, aw, ah, now, t);
      if (right == "curves" && Lay("curves", ref ax, ref ay, ref aw, ref ah)) Curves(g, ax, ay, aw, ah, curves, t); }
    if (left == "panels" || right == "panels") {
      double px = left == "panels" ? pad : w - pad - rw, pw = left == "panels" ? lw : rw, py = top, ph2 = bodyH;
      if (!Lay("panels", ref px, ref py, ref pw, ref ph2)) pw = 0;
      var kv2 = new Hashtable(StringComparer.OrdinalIgnoreCase); int lim = left == "panels" ? 6 : 2;
      for (int i = 0; i < panels.Count && i < lim; i++) kv2["panel." + i] = kv[panels[i]];
      if (pw >= 4 && ph2 >= 4) { var state = g.Save(); g.TranslateTransform((float)px, (float)py); g.SetClip(new RectangleF(0, 0, (float)pw, (float)ph2));
      PaintLive(g, RInt(pw), RInt(ph2), kv2, true); g.Restore(state); }
    }
    if (left.Length == 0 && right.Length == 0) { double ax = pad, ay = top, aw = bodyW, ah = bodyH;
      if (Lay("stageview", ref ax, ref ay, ref aw, ref ah)) StageView(g, ax, ay, aw, ah, sg, t, now); }
  }
}
'@
# Hide this script's own console window (the shortcut starts it minimized; this removes it).
if (-not $Check) {
    Add-Type -Namespace LR -Name Con -MemberDefinition '[DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow(); [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int n);'
    $cw = [LR.Con]::GetConsoleWindow(); if ($cw -ne [IntPtr]::Zero) { [void][LR.Con]::ShowWindow($cw, 0) }
}
[Windows.Forms.Application]::EnableVisualStyles()

$State  = "C:\LabelRescueRunner"
$Status = "$State\status"
$script:P = New-Object LRPaint("$Status\live"); $script:twJob = $null; $script:barJob = $null; $script:barHi = -1.0; $script:animErr = $null; $script:liveKv = $script:P.EmptyKv()
# Plain names (owner, Dec 6: easy to understand, simple). The kind ids stay as they are underneath.
# Names that say what the job does (owner, Dec 6). The kind ids stay as they are underneath.
$Names = @{ "core-test" = "Code Check (for bugs)"; "phone-like" = "Quick Check: Scan The Sample Labels"; "bench" = "Report Card (checks if tools and models pass the class)";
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
        $words = $words -creplace '\bUps\b', 'UPS' -creplace '\bUsps\b', 'USPS' -creplace '\bMi\b', 'MI'   # owner, Dec 20: "UPS" not "Ups"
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
$kindL = New-Object Windows.Forms.Label; $kindL.Location = New-Object Drawing.Point(62, 10); $kindL.AutoSize = $true; $kindL.Font = New-Object Drawing.Font("Segoe UI Semibold", 10)
$title = New-Object Windows.Forms.Label; $title.Location = New-Object Drawing.Point(60, 26); $title.AutoSize = $false; $title.AutoEllipsis = $true; $title.Font = New-Object Drawing.Font("Segoe UI Semibold", 17)
# Title and step end before the right-hand column (owner, Dec 6: long names ran under the CPU rings); "..." when too long.
$title.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 100), 34); $title.Anchor = "Top, Left, Right"
$stage = New-Object Windows.Forms.Label; $stage.Location = New-Object Drawing.Point(62, 60); $stage.AutoSize = $false; $stage.AutoEllipsis = $true; $stage.Size = New-Object Drawing.Size(($f.ClientSize.Width - $RightW - 102), 24); $stage.Anchor = "Top, Left, Right"; $stage.Font = New-Object Drawing.Font("Segoe UI", 12); $stage.ForeColor = $Dim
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
$live.Add_Paint({ param($s, $e) try { Push-Paint; if ($script:animOn) { $script:P.Render($e.Graphics, $s.Width, $s.Height) } else { $script:P.PaintLive($e.Graphics, $s.Width, $s.Height) } } catch { $script:animErr = $_.Exception.Message } })
$live.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($live, $true, $null)

# Right column: rings, checks, history, log.
$rx = $f.ClientSize.Width - $RightW - 20
$rings = New-Object Windows.Forms.Panel; $rings.Location = New-Object Drawing.Point($rx, 16); $rings.Size = New-Object Drawing.Size($RightW, 170); $rings.Anchor = "Top, Right"
$rings.Add_Paint({ param($s, $e) try { Paint-Rings $e.Graphics $s.Width $s.Height } catch { } })
$rings.GetType().GetProperty("DoubleBuffered", [Reflection.BindingFlags]"Instance, NonPublic").SetValue($rings, $true, $null)
$checks = New-Object Windows.Forms.Label; $checks.Location = New-Object Drawing.Point($rx, 196); $checks.Size = New-Object Drawing.Size($RightW, 96); $checks.Anchor = "Top, Right"
$checks.BackColor = $Card; $checks.Padding = New-Object Windows.Forms.Padding(12, 10, 8, 6); $checks.Font = New-Object Drawing.Font("Segoe UI", 11)
$hl = New-Object Windows.Forms.Label; $hl.Text = "JOB HISTORY"; $hl.Location = New-Object Drawing.Point($rx, 302); $hl.AutoSize = $true; $hl.Anchor = "Top, Right"
$hl.Font = New-Object Drawing.Font("Segoe UI Semibold", 10.5); $hl.ForeColor = C "#c5cfdc"
$list = New-Object Windows.Forms.ListView; $list.View = "Details"; $list.FullRowSelect = $true; $list.HeaderStyle = "None"; $list.BorderStyle = "None"
$list.BackColor = $Card; $list.ForeColor = $Fg; $list.Location = New-Object Drawing.Point($rx, 324); $list.Size = New-Object Drawing.Size($RightW, 220); $list.Anchor = "Top, Right"
foreach ($c in @(@("Started", 96), @("Job", 120), @("Took", 54), @("Result", 300))) { [void]$list.Columns.Add($c[0], $c[1]) }
$ll = New-Object Windows.Forms.Label; $ll.Text = "RUNNER LOG"; $ll.Location = New-Object Drawing.Point($rx, 554); $ll.AutoSize = $true; $ll.Anchor = "Top, Right"
$ll.Font = New-Object Drawing.Font("Segoe UI Semibold", 10.5); $ll.ForeColor = C "#c5cfdc"
$log = New-Object Windows.Forms.TextBox; $log.Multiline = $true; $log.ReadOnly = $true; $log.ScrollBars = "Vertical"; $log.WordWrap = $false; $log.BorderStyle = "None"
$log.Font = New-Object Drawing.Font("Consolas", 10); $log.BackColor = $Card; $log.ForeColor = C "#9aa6b6"
$log.Location = New-Object Drawing.Point($rx, 576); $log.Size = New-Object Drawing.Size($RightW, ($f.ClientSize.Height - 640)); $log.Anchor = "Top, Bottom, Right"
$open = New-Object Windows.Forms.Button; $open.Text = "Open results folder"; $open.AutoSize = $true; $open.Anchor = "Bottom, Right"
$open.FlatStyle = "Flat"; $open.BackColor = $Track; $open.ForeColor = $Fg; $open.FlatAppearance.BorderColor = $Line
$open.Location = New-Object Drawing.Point($rx, ($f.ClientSize.Height - 50))
$open.Add_Click({ if (Test-Path "$State\results") { Start-Process explorer.exe "`"$State\results`"" } })
$note = New-Object Windows.Forms.Label; $note.AutoSize = $true; $note.Anchor = "Bottom, Right"; $note.ForeColor = $Dim; $note.Font = New-Object Drawing.Font("Segoe UI", 9.5)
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
    $script:P.LastFrame = $null; Layout-Right; $modeB.BringToFront(); $live.Invalidate()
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
# What the C# painter shows from this window: the labels' text, the light, the accent colour and the VM rings.
function Push-Paint {
    $p = $script:P; $p.TitleText = [string]$title.Text; $p.StageText = [string]$stage.Text; $p.KindText = [string]$kindL.Text; $p.TimeText = [string]$time.Text
    $p.LightColor = if ($light.Tag -is [Drawing.Color]) { $light.Tag } else { [Drawing.Color]::Gray }
    $p.Acc = $script:acc; $p.VmCpu = [int]$script:vm.Cpu; $p.VmMem = [int]$script:vm.Mem
}
function Paint-Rings($g, $w, $h) {
    $g.SmoothingMode = "AntiAlias"; $g.Clear($Card)
    $hf = New-Object Drawing.Font("Segoe UI Semibold", 10); $hb = New-Object Drawing.SolidBrush (C "#c5cfdc")
    $g.DrawString("PC USE BY THE RUNNER (VMMEMWSL)", $hf, $hb, 12, 8)
    $items = @(@("CPU", $script:vm.Cpu, "of $($script:cores) threads", "#60a5fa"),
               @("Memory", $script:vm.Mem, ("{0:0.0} of {1:0} GB" -f $script:vm.MemGb, $script:ramGb), "#a78bfa"),
               @("GPU", 0, "off (safety)", "#4b5563"))
    $vf = New-Object Drawing.Font("Segoe UI Semibold", 14); $lf = New-Object Drawing.Font("Segoe UI Semibold", 11); $sf = New-Object Drawing.Font("Segoe UI", 10)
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
    $js0 = if ($st["STATE"] -eq "job") { ParseTime $st["JOBSTART"] } else { $null }
    $script:P.LiveSince = if ($js0) { $js0.ToUniversalTime().AddSeconds(-1) } else { $null }
    $script:liveKv = if ($st["STATE"] -eq "job") { $script:P.ReadLive() } else { $script:P.EmptyKv() }; $script:P.LiveKv = $script:liveKv
    $script:P.ViewSt = "other"; $script:P.ClearFeeds()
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
        if ($jk -ne $script:twJob) { $script:P.ResetAnim(); $script:twJob = $jk }
        $script:P.ReadScans(); $script:P.ReadTheatre(); $script:P.ReadTicks(); $script:P.FeedTicks(); $script:P.ReadStageInfo()
        $stage.Text = $step
        $js = ParseTime $st["JOBSTART"]; $el = if ($js) { $now - $js } else { [TimeSpan]::Zero }
        $t2 = Typical $hist $st["KIND"] $st["SIG"]; $typ = $t2[0]
        $lp = 0.0; $raw = -1.0; $how = $null
        $hasLp = $script:liveKv["progress"] -and [double]::TryParse($script:liveKv["progress"], [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$lp)
        if ($hasLp -and $lp -gt 0) { $raw = [Math]::Max(0.0, [Math]::Min(1.0, [double]$lp)) }
        elseif ($typ -gt 0) { $raw = [Math]::Min(0.95, $el.TotalSeconds / $typ) }
        elseif ($hasLp) { $raw = 0.0 }
        # The bar never goes back within one job (a job's own count starting at 0 after a time guess, Dec 20).
        if ($script:barJob -ne $jk) { $script:barJob = $jk; $script:barHi = -1.0 }
        if ($raw -ge 0) { $script:barHi = [Math]::Max([double]$script:barHi, $raw); $bar.Tag = [double]$script:barHi } else { $bar.Tag = -1.0 }
        $pct = [int][Math]::Floor(100 * [Math]::Max(0.0, [double]$bar.Tag))
        if ($hasLp -and $lp -gt 0) {
            # The job's own count (labels, epochs): time left from its pace so far.
            $time.Text = "Running for $(Span $el)  -  $pct% done (from the job itself)"
            if ($lp -ge 0.03 -and $lp -lt 1) { $time.Text += ", about $(Span ([TimeSpan]::FromSeconds($el.TotalSeconds * (1 - $lp) / $lp))) left at this pace" }
        } elseif ($typ -gt 0) {
            $left = [TimeSpan]::FromSeconds([Math]::Max(0.0, [double]$typ - $el.TotalSeconds))
            $how = if ($t2[1]) { "jobs like this usually take" } else { "this kind varies a lot; rough guess" }
            $time.Text = "Running for $(Span $el)  -  about $pct% done; $how $(Span ([TimeSpan]::FromSeconds($typ)))" + $(if ($left.TotalSeconds -gt 0) { ", about $(Span $left) left" } else { ", taking longer than usual" })
        } elseif ($hasLp) {
            $time.Text = "Running for $(Span $el)  -  starting"
        } else {
            $time.Text = "Running for $(Span $el)  -  first job of this kind: no time estimate yet"
        }
        $script:P.ViewSt = "job"; $script:P.JobT = $js; $script:P.BarGoal = [double]$bar.Tag
        $script:P.BarTyp = if (-not ($hasLp -and $lp -gt 0) -and $typ -gt 0) { [double]$typ } else { 0.0 }
        $script:P.EstText = $time.Text -replace '^Running for .*?  -  ', ''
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
                    Push-Paint; for ($i = 0; $i -lt 90; $i++) { $script:P.FakeNow = $t0.AddMilliseconds(50 * $i); $script:P.Render($gr, 1256, 820) }
                    $gr.Dispose(); $script:P.FakeNow = $null
                } else {
                    $script:animOn = $false; Apply-View
                    $bmp = New-Object Drawing.Bitmap($live.Width, $live.Height); $gr = [Drawing.Graphics]::FromImage($bmp); $gr.Clear($Bg); Push-Paint; $script:P.PaintLive($gr, $live.Width, $live.Height); $gr.Dispose()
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
# Window pictures for the layout editor (owner, Dec 20): while status\shotarm.txt says "until <time>" (written by LRHelper
# on a `shot` job, at most 4 h ahead), the window saves PNGs of itself in $State\shots: one every 20 s, plus a burst of
# 8 at 120 ms every 2 min and when a scene first shows. LRHelper hands them to the private results repo on the next
# `shot` job. At most 300 files / 150 MB are kept. status\layout.txt (layout jobs) moves or hides blocks per scene.
$ShotDir = "$State\shots"
# Frame log next to the pictures (C# LRPaint.FrameLog), only into a real folder, never a link.
try { $d = Get-Item -LiteralPath $ShotDir -Force -ErrorAction Stop; if ($d.PSIsContainer -and -not ($d.Attributes -band [IO.FileAttributes]::ReparsePoint) -and -not $Check) { $script:P.FrameLogDir = $ShotDir } } catch { }
$script:armUntil = [DateTime]::MinValue; $script:layText = $null
$script:shotNext = [DateTime]::MinValue; $script:burstNext = [DateTime]::MinValue; $script:burstLeft = 0; $script:seen = @{}
function Read-Window {
    $u = [DateTime]::MinValue; $b = [LiveRead]::Read($Status, "shotarm.txt", 200)
    if ($b) {
        $m = [regex]::Match([Text.Encoding]::ASCII.GetString($b), '^until (\S+)'); $d = [DateTime]::MinValue
        if ($m.Success -and [DateTime]::TryParse($m.Groups[1].Value, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::RoundtripKind, [ref]$d)) { $u = $d.ToUniversalTime() }
    }
    $cap = [DateTime]::UtcNow.AddHours(4); if ($u -gt $cap) { $u = $cap }
    $script:armUntil = $u
    $b = [LiveRead]::Read($Status, "layout.txt", 65536); $tx = if ($b) { [Text.Encoding]::ASCII.GetString($b) } else { "" }
    if ($tx -cne $script:layText) { $script:layText = $tx; $script:P.SetLayout($tx); $live.Invalidate() }
}
function Save-Shot([string]$sc) {
    $sc = ($sc -replace '\+', '_') -creplace '[^a-z_]', ''; if (-not $sc) { $sc = "x" }; if ($sc.Length -gt 30) { $sc = $sc.Substring(0, 30) }
    $bmp = New-Object Drawing.Bitmap($f.Width, $f.Height)
    try {
        $f.DrawToBitmap($bmp, (New-Object Drawing.Rectangle(0, 0, $bmp.Width, $bmp.Height)))
        $bmp.Save("$ShotDir\shot-$([DateTime]::Now.ToString('yyyyMMdd-HHmmss-fff', [Globalization.CultureInfo]::InvariantCulture))-$sc.png", [Drawing.Imaging.ImageFormat]::Png)
    } finally { $bmp.Dispose() }
    $all = @(Get-ChildItem -LiteralPath $ShotDir -Filter 'shot-*.png' -File | Sort-Object Name)
    $sum = [long](($all | Measure-Object Length -Sum).Sum); $i = 0
    while ($i -lt $all.Count -and ($all.Count - $i -gt 300 -or $sum -gt 150MB)) { $sum -= $all[$i].Length; Remove-Item -LiteralPath $all[$i].FullName -Force; $i++ }
}
$shotTimer = New-Object Windows.Forms.Timer; $shotTimer.Interval = 120
$shotTimer.Add_Tick({
    try {
        $now = [DateTime]::UtcNow
        if ($now -ge $script:armUntil -or -not $f.Visible -or $f.WindowState -eq [Windows.Forms.FormWindowState]::Minimized) { $script:burstLeft = 0; return }
        $d = Get-Item -LiteralPath $ShotDir -Force -ErrorAction Stop
        if (-not $d.PSIsContainer -or ($d.Attributes -band [IO.FileAttributes]::ReparsePoint)) { return }
        $sc = if ($script:animOn) { [string]$script:P.Scene } else { "classic" }
        if (-not $script:seen.ContainsKey($sc)) { $script:seen[$sc] = 1; $script:burstLeft = 8 }
        elseif ($script:burstLeft -eq 0 -and $now -ge $script:burstNext) { $script:burstLeft = 8 }
        if ($script:burstLeft -gt 0) {
            $script:burstLeft--; if ($script:burstLeft -eq 0) { $script:burstNext = $now.AddMinutes(2) }
            $script:shotNext = $now.AddSeconds(20); Save-Shot $sc
        } elseif ($now -ge $script:shotNext) { $script:shotNext = $now.AddSeconds(20); Save-Shot $sc }
    } catch { }
})
$timer = New-Object Windows.Forms.Timer; $timer.Interval = 1500
# Animated view: about 20 pictures a second, only while it is on screen.
$frameTimer = New-Object Windows.Forms.Timer; $frameTimer.Interval = 15   # ~60 frames a second (owner, Dec 21; Windows timers tick at 15.6 ms)
$frameTimer.Add_Tick({ if ($script:animOn -and $f.Visible -and $f.WindowState -ne [Windows.Forms.FormWindowState]::Minimized) { $live.Invalidate() } })
$timer.Add_Tick({ try { Read-Window } catch { }; try { Refresh } catch { $stage.Text = "Couldn't read the status: $($_.Exception.Message)" } })
# Window drawn ahead of busy jobs (owner, Dec 21: animations stutter while the CPU is pinned); the window itself uses little.
if (-not $Check) { try { [Diagnostics.Process]::GetCurrentProcess().PriorityClass = [Diagnostics.ProcessPriorityClass]::AboveNormal } catch { } }
$f.Add_Shown({ try { Apply-View } catch { }; foreach ($c in @($list, $log)) { try { [void][LR.Theme]::SetWindowTheme($c.Handle, "DarkMode_Explorer", $null) } catch { } }; try { Refresh } catch { }; $timer.Start(); $frameTimer.Start(); $shotTimer.Start() })
# Application.Run, not ShowDialog: hiding a dialog would end it; this keeps it alive in the tray.
if ($Minimized) { $f.WindowState = [Windows.Forms.FormWindowState]::Minimized }
[Windows.Forms.Application]::Run($f)
try { $script:P.FrameFlush() } catch { }
$timer.Dispose(); $frameTimer.Dispose(); $shotTimer.Dispose(); $tray.Dispose()
