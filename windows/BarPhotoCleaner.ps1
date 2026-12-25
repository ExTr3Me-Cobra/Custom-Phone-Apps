# Bar Photo Cleaner
# Finds photos that have a white info bar across the top or bottom (the stamp trail
# cameras print: brand, date, time), in a folder and all its subfolders, and lets you
# delete them. Nothing is deleted until you press the Delete button and confirm.
#
# Run it: right-click this file > "Run with PowerShell", or see windows/README.md.

$source = @'
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace BarPhotoCleaner
{
    public class Hit
    {
        public string Path;
        public string Where;
        public long Size;
    }

    public static class Detector
    {
        // Returns null when the photo has no bar, otherwise "Top", "Bottom" or "Top and bottom".
        public static string Detect(string path)
        {
            using (FileStream fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
            using (Image img = Image.FromStream(fs, false, false))
            {
                Bitmap bmp = img as Bitmap;
                if (bmp == null) return null;
                int w = bmp.Width, h = bmp.Height;
                if (w < 200 || h < 150) return null;
                int stripH = h * 18 / 100;
                bool top = HasBar(bmp, w, h, stripH, true);
                bool bottom = HasBar(bmp, w, h, stripH, false);
                if (top && bottom) return "Top and bottom";
                if (top) return "Top";
                if (bottom) return "Bottom";
                return null;
            }
        }

        static bool HasBar(Bitmap bmp, int w, int h, int stripH, bool fromTop)
        {
            Rectangle rect = new Rectangle(0, fromTop ? 0 : h - stripH, w, stripH);
            BitmapData data = bmp.LockBits(rect, ImageLockMode.ReadOnly, PixelFormat.Format24bppRgb);
            byte[] buf;
            int stride;
            try
            {
                stride = Math.Abs(data.Stride);
                buf = new byte[stride * stripH];
                Marshal.Copy(data.Scan0, buf, 0, buf.Length);
            }
            finally
            {
                bmp.UnlockBits(data);
            }

            int step = Math.Max(1, w / 600);
            int samples = (w + step - 1) / step;
            double[] white = new double[stripH];
            int[] dark = new int[stripH];
            for (int i = 0; i < stripH; i++)
            {
                // i counts rows from the edge of the photo inwards
                int row = fromTop ? i : stripH - 1 - i;
                int off = row * stride;
                int wc = 0, dc = 0;
                for (int x = 0; x < w; x += step)
                {
                    int p = off + x * 3;
                    byte b = buf[p], g = buf[p + 1], r = buf[p + 2];
                    if (b >= 245 && g >= 245 && r >= 245) wc++;
                    else if (b < 90 && g < 90 && r < 90) dc++;
                }
                white[i] = (double)wc / samples;
                dark[i] = dc;
            }

            // The bar starts at the very edge...
            int start = 0;
            int maxStart = Math.Max(2, h / 100);
            while (start < stripH && white[start] < 0.6) start++;
            if (start > maxStart) return false;

            // ...is a band of mostly white rows...
            int end = start;
            while (end < stripH && white[end] >= 0.6) end++;
            int barH = end - start;
            if (barH < Math.Max(6, h * 2 / 100) || barH > h * 12 / 100) return false;

            // ...and stops sharply where the real picture begins.
            int after = end + 2;
            int afterLen = Math.Max(4, h * 3 / 100);
            if (after + afterLen > stripH) return false;
            double afterWhite = 0;
            for (int i = after; i < after + afterLen; i++) afterWhite += white[i];
            if (afterWhite / afterLen > 0.3) return false;

            // It is nearly all white, with a little dark text printed on it.
            double barWhite = 0;
            long barDark = 0;
            for (int i = start; i < end; i++) { barWhite += white[i]; barDark += dark[i]; }
            barWhite /= barH;
            double darkFrac = (double)barDark / ((long)barH * samples);
            if (barWhite < 0.8) return false;
            if (darkFrac < 0.002 || darkFrac > 0.3) return false;
            return true;
        }
    }

    public class MainForm : Form
    {
        static readonly string[] Extensions = { ".jpg", ".jpeg", ".png", ".bmp" };

        TextBox txtFolder;
        Button btnBrowse, btnScan, btnAll, btnNone, btnDelete;
        CheckBox chkSub, chkRecycle;
        ProgressBar progress;
        Label lblStatus;
        ListView list;
        PictureBox preview;
        System.Windows.Forms.Timer timer;

        ConcurrentQueue<Hit> found = new ConcurrentQueue<Hit>();
        CancellationTokenSource cancel;
        volatile bool working, workDone, deleting;
        volatile string phase = "";
        int total, done, errors, deleted, failed;
        string firstError;
        bool bulk;
        List<string> removedPaths = new List<string>();

        public MainForm()
        {
            Text = "Bar Photo Cleaner";
            ClientSize = new Size(1134, 680);
            MinimumSize = new Size(820, 480);
            StartPosition = FormStartPosition.CenterScreen;
            Font = new Font("Segoe UI", 9f);

            Panel top = new Panel();
            top.Dock = DockStyle.Top;
            top.Size = new Size(1134, 74);

            Label lbl = new Label();
            lbl.Text = "Folder to search:";
            lbl.SetBounds(10, 14, 105, 20);

            txtFolder = new TextBox();
            txtFolder.SetBounds(118, 11, top.Width - 118 - 210, 23);
            txtFolder.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right;

            btnBrowse = new Button();
            btnBrowse.Text = "Browse...";
            btnBrowse.SetBounds(top.Width - 202, 9, 92, 27);
            btnBrowse.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            btnBrowse.Click += delegate { Browse(); };

            btnScan = new Button();
            btnScan.Text = "Search";
            btnScan.SetBounds(top.Width - 104, 9, 92, 27);
            btnScan.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            btnScan.Click += delegate { if (working) StopWork(); else StartScan(); };

            chkSub = new CheckBox();
            chkSub.Text = "Include subfolders";
            chkSub.Checked = true;
            chkSub.SetBounds(118, 43, 150, 22);

            progress = new ProgressBar();
            progress.SetBounds(275, 45, top.Width - 275 - 12, 18);
            progress.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right;

            top.Controls.AddRange(new Control[] { lbl, txtFolder, btnBrowse, btnScan, chkSub, progress });

            Panel bottom = new Panel();
            bottom.Dock = DockStyle.Bottom;
            bottom.Size = new Size(1134, 78);

            lblStatus = new Label();
            lblStatus.Text = "Pick a folder, then press Search. Nothing is deleted until you press Delete.";
            lblStatus.SetBounds(10, 8, bottom.Width - 20, 20);
            lblStatus.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right;
            lblStatus.AutoEllipsis = true;

            btnAll = new Button();
            btnAll.Text = "Check all";
            btnAll.SetBounds(10, 36, 92, 30);
            btnAll.Click += delegate { SetAll(true); };

            btnNone = new Button();
            btnNone.Text = "Uncheck all";
            btnNone.SetBounds(108, 36, 92, 30);
            btnNone.Click += delegate { SetAll(false); };

            chkRecycle = new CheckBox();
            chkRecycle.Text = "Send to Recycle Bin (so it can be undone)";
            chkRecycle.Checked = true;
            chkRecycle.SetBounds(216, 41, 300, 22);

            btnDelete = new Button();
            btnDelete.Text = "Delete checked photos";
            btnDelete.SetBounds(bottom.Width - 272, 34, 260, 34);
            btnDelete.Anchor = AnchorStyles.Top | AnchorStyles.Right;
            btnDelete.Font = new Font(Font, FontStyle.Bold);
            btnDelete.Enabled = false;
            btnDelete.Click += delegate { StartDelete(); };

            bottom.Controls.AddRange(new Control[] { lblStatus, btnAll, btnNone, chkRecycle, btnDelete });

            SplitContainer split = new SplitContainer();
            split.Dock = DockStyle.Fill;

            list = new ListView();
            list.Dock = DockStyle.Fill;
            list.View = View.Details;
            list.CheckBoxes = true;
            list.FullRowSelect = true;
            list.HideSelection = false;
            list.MultiSelect = false;
            list.Columns.Add("Photo", 170);
            list.Columns.Add("Bar", 70);
            list.Columns.Add("Size", 70, HorizontalAlignment.Right);
            list.Columns.Add("Folder", 320);
            list.ItemChecked += delegate { if (!bulk) UpdateCount(); };
            list.SelectedIndexChanged += delegate { ShowPreview(); };
            list.DoubleClick += delegate { OpenSelected(); };

            preview = new PictureBox();
            preview.Dock = DockStyle.Fill;
            preview.SizeMode = PictureBoxSizeMode.Zoom;
            preview.BackColor = Color.FromArgb(32, 32, 32);

            split.Panel1.Controls.Add(list);
            split.Panel2.Controls.Add(preview);

            Controls.Add(split);
            Controls.Add(top);
            Controls.Add(bottom);
            split.BringToFront();
            split.SplitterDistance = 640;

            timer = new System.Windows.Forms.Timer();
            timer.Interval = 150;
            timer.Tick += delegate { Tick(); };

            FormClosing += delegate { if (cancel != null) cancel.Cancel(); };
        }

        void Browse()
        {
            using (FolderBrowserDialog dlg = new FolderBrowserDialog())
            {
                dlg.Description = "Pick the folder to search for photos with a bar.";
                dlg.ShowNewFolderButton = false;
                if (Directory.Exists(txtFolder.Text)) dlg.SelectedPath = txtFolder.Text;
                if (dlg.ShowDialog(this) == DialogResult.OK) txtFolder.Text = dlg.SelectedPath;
            }
        }

        void SetBusy(bool busy)
        {
            working = busy;
            txtFolder.Enabled = btnBrowse.Enabled = chkSub.Enabled = !busy;
            btnAll.Enabled = btnNone.Enabled = chkRecycle.Enabled = !busy;
            btnScan.Text = busy ? "Stop" : "Search";
            if (busy) btnDelete.Enabled = false; else UpdateCount();
        }

        void StopWork()
        {
            if (cancel != null) cancel.Cancel();
            lblStatus.Text = "Stopping...";
        }

        // ---------- searching ----------

        void StartScan()
        {
            string folder = txtFolder.Text.Trim().Trim('"');
            if (folder.Length == 0) { Browse(); folder = txtFolder.Text.Trim(); if (folder.Length == 0) return; }
            if (!Directory.Exists(folder))
            {
                MessageBox.Show(this, "That folder does not exist:\n" + folder, Text, MessageBoxButtons.OK, MessageBoxIcon.Warning);
                return;
            }

            list.Items.Clear();
            ClearPreview();
            found = new ConcurrentQueue<Hit>();
            total = done = errors = 0;
            firstError = null;
            progress.Value = 0;
            workDone = false;
            deleting = false;
            phase = "Looking for photos...";
            cancel = new CancellationTokenSource();
            SetBusy(true);
            timer.Start();

            bool sub = chkSub.Checked;
            CancellationToken token = cancel.Token;
            Thread t = new Thread(delegate() { ScanWorker(folder, sub, token); });
            t.IsBackground = true;
            t.Start();
        }

        void ScanWorker(string folder, bool sub, CancellationToken token)
        {
            try
            {
                List<string> files = FindPhotos(folder, sub, token);
                total = files.Count;
                phase = "Checking photos";
                ParallelOptions opt = new ParallelOptions();
                opt.CancellationToken = token;
                opt.MaxDegreeOfParallelism = Math.Max(1, Environment.ProcessorCount);
                Parallel.ForEach(files, opt, delegate(string f)
                {
                    try
                    {
                        string where = Detector.Detect(f);
                        if (where != null)
                        {
                            Hit hit = new Hit();
                            hit.Path = f;
                            hit.Where = where;
                            try { hit.Size = new FileInfo(f).Length; } catch { }
                            found.Enqueue(hit);
                        }
                    }
                    catch (Exception ex)
                    {
                        // Not a readable picture: leave it alone.
                        Interlocked.Increment(ref errors);
                        if (firstError == null) firstError = f + ": " + ex.Message;
                    }
                    Interlocked.Increment(ref done);
                });
            }
            catch (OperationCanceledException) { }
            catch (Exception ex) { if (firstError == null) firstError = ex.Message; }
            workDone = true;
        }

        static List<string> FindPhotos(string root, bool sub, CancellationToken token)
        {
            List<string> result = new List<string>();
            Stack<string> dirs = new Stack<string>();
            dirs.Push(root);
            while (dirs.Count > 0)
            {
                token.ThrowIfCancellationRequested();
                string dir = dirs.Pop();
                try
                {
                    foreach (string f in Directory.GetFiles(dir))
                    {
                        string ext = System.IO.Path.GetExtension(f).ToLowerInvariant();
                        if (Array.IndexOf(Extensions, ext) >= 0) result.Add(f);
                    }
                    if (!sub) continue;
                    foreach (string d in Directory.GetDirectories(dir))
                    {
                        string name = System.IO.Path.GetFileName(d);
                        if (name == "$RECYCLE.BIN" || name == "System Volume Information") continue;
                        // skip links to other folders so nothing is visited twice
                        try { if ((File.GetAttributes(d) & FileAttributes.ReparsePoint) != 0) continue; } catch { continue; }
                        dirs.Push(d);
                    }
                }
                catch (UnauthorizedAccessException) { }
                catch (IOException) { }
            }
            result.Sort(StringComparer.OrdinalIgnoreCase);
            return result;
        }

        // ---------- shared progress ----------

        void Tick()
        {
            if (deleting)
            {
                progress.Maximum = Math.Max(1, total);
                progress.Value = Math.Min(done, progress.Maximum);
                lblStatus.Text = "Deleting... " + done + " of " + total;
                if (workDone) FinishDelete();
                return;
            }

            DrainFound();
            if (total > 0)
            {
                progress.Maximum = total;
                progress.Value = Math.Min(done, total);
                lblStatus.Text = phase + ": " + done + " of " + total + "   |   with a bar: " + list.Items.Count;
            }
            else lblStatus.Text = phase;

            if (workDone)
            {
                timer.Stop();
                DrainFound();
                bool stopped = cancel != null && cancel.IsCancellationRequested;
                SetBusy(false);
                string s = (stopped ? "Stopped. " : "Done. ") + "Checked " + done + " photos, " + list.Items.Count + " have a bar.";
                if (errors > 0) s += "  " + errors + " could not be read and were left alone.";
                if (list.Items.Count > 0) s += "  Click one to preview it.";
                lblStatus.Text = s;
            }
        }

        void DrainFound()
        {
            Hit hit;
            if (found.IsEmpty) return;
            bulk = true;
            list.BeginUpdate();
            while (found.TryDequeue(out hit))
            {
                ListViewItem item = new ListViewItem(System.IO.Path.GetFileName(hit.Path));
                item.SubItems.Add(hit.Where);
                item.SubItems.Add(FormatSize(hit.Size));
                item.SubItems.Add(System.IO.Path.GetDirectoryName(hit.Path));
                item.Tag = hit.Path;
                item.Checked = true;
                list.Items.Add(item);
            }
            list.EndUpdate();
            bulk = false;
        }

        static string FormatSize(long bytes)
        {
            if (bytes >= 1048576) return (bytes / 1048576.0).ToString("0.0") + " MB";
            return Math.Max(1, bytes / 1024) + " KB";
        }

        int CheckedCount()
        {
            int n = 0;
            foreach (ListViewItem item in list.Items) if (item.Checked) n++;
            return n;
        }

        void UpdateCount()
        {
            int n = CheckedCount();
            btnDelete.Text = n == 0 ? "Delete checked photos" : "Delete " + n + " checked photo" + (n == 1 ? "" : "s");
            btnDelete.Enabled = n > 0 && !working;
        }

        void SetAll(bool value)
        {
            bulk = true;
            list.BeginUpdate();
            foreach (ListViewItem item in list.Items) item.Checked = value;
            list.EndUpdate();
            bulk = false;
            UpdateCount();
        }

        // ---------- preview ----------

        void ClearPreview()
        {
            Image old = preview.Image;
            preview.Image = null;
            if (old != null) old.Dispose();
        }

        void ShowPreview()
        {
            if (list.SelectedItems.Count == 0) return;
            string path = (string)list.SelectedItems[0].Tag;
            try
            {
                Bitmap small;
                using (FileStream fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
                using (Image img = Image.FromStream(fs, false, false))
                {
                    double scale = Math.Min(1.0, 1200.0 / Math.Max(img.Width, img.Height));
                    small = new Bitmap(img, Math.Max(1, (int)(img.Width * scale)), Math.Max(1, (int)(img.Height * scale)));
                }
                ClearPreview();
                preview.Image = small;
            }
            catch { ClearPreview(); }
        }

        void OpenSelected()
        {
            if (list.SelectedItems.Count == 0) return;
            try { Process.Start((string)list.SelectedItems[0].Tag); } catch { }
        }

        // ---------- deleting ----------

        void StartDelete()
        {
            List<string> paths = new List<string>();
            foreach (ListViewItem item in list.Items) if (item.Checked) paths.Add((string)item.Tag);
            if (paths.Count == 0) return;

            bool recycle = chkRecycle.Checked;
            bool hasBin = true;
            try
            {
                DriveInfo drive = new DriveInfo(System.IO.Path.GetPathRoot(paths[0]));
                hasBin = drive.DriveType == DriveType.Fixed;
            }
            catch { hasBin = false; }

            string msg = "Delete " + paths.Count + " photo" + (paths.Count == 1 ? "" : "s") + "?\n\n";
            if (recycle && hasBin) msg += "They will go to the Recycle Bin.";
            else if (recycle) msg += "This drive (memory card, USB or network) may have no Recycle Bin. " +
                                     "If it has none, the photos are deleted for good and CANNOT be brought back.";
            else msg += "They will be deleted for good and CANNOT be brought back.";
            if (MessageBox.Show(this, msg, Text, MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;

            ClearPreview();
            total = paths.Count;
            done = deleted = failed = 0;
            firstError = null;
            removedPaths = new List<string>();
            progress.Value = 0;
            workDone = false;
            deleting = true;
            cancel = new CancellationTokenSource();
            SetBusy(true);
            timer.Start();

            CancellationToken token = cancel.Token;
            Thread t = new Thread(delegate() { DeleteWorker(paths, recycle, token); });
            t.IsBackground = true;
            try { t.SetApartmentState(ApartmentState.STA); } catch { }
            t.Start();
        }

        void DeleteWorker(List<string> paths, bool recycle, CancellationToken token)
        {
            MethodInfo recycler = null;
            object[] recycleArgs = null;
            if (recycle)
            {
                try
                {
                    Assembly vb = Assembly.Load("Microsoft.VisualBasic, Version=10.0.0.0, Culture=neutral, PublicKeyToken=b03f5f7f11d50a3a");
                    Type fsType = vb.GetType("Microsoft.VisualBasic.FileIO.FileSystem", true);
                    Type ui = vb.GetType("Microsoft.VisualBasic.FileIO.UIOption", true);
                    Type ro = vb.GetType("Microsoft.VisualBasic.FileIO.RecycleOption", true);
                    recycler = fsType.GetMethod("DeleteFile", new Type[] { typeof(string), ui, ro });
                    recycleArgs = new object[] { null, Enum.Parse(ui, "OnlyErrorDialogs"), Enum.Parse(ro, "SendToRecycleBin") };
                    if (recycler == null) throw new MissingMethodException("DeleteFile");
                }
                catch (Exception ex)
                {
                    // Never fall back to deleting for good when the Recycle Bin was asked for.
                    firstError = "The Recycle Bin is not available here (" + ex.Message + "). Nothing was deleted.";
                    failed = paths.Count;
                    workDone = true;
                    return;
                }
            }

            foreach (string path in paths)
            {
                if (token.IsCancellationRequested) break;
                try
                {
                    if (File.Exists(path))
                    {
                        FileAttributes attr = File.GetAttributes(path);
                        if ((attr & FileAttributes.ReadOnly) != 0) File.SetAttributes(path, attr & ~FileAttributes.ReadOnly);
                        if (recycle)
                        {
                            recycleArgs[0] = path;
                            recycler.Invoke(null, recycleArgs);
                        }
                        else File.Delete(path);
                    }
                    if (File.Exists(path)) throw new IOException("still there");
                    lock (removedPaths) removedPaths.Add(path);
                    deleted++;
                }
                catch (Exception ex)
                {
                    Exception inner = ex.InnerException ?? ex;
                    failed++;
                    if (firstError == null) firstError = path + ": " + inner.Message;
                }
                done++;
            }
            workDone = true;
        }

        void FinishDelete()
        {
            timer.Stop();
            deleting = false;
            HashSet<string> gone;
            lock (removedPaths) gone = new HashSet<string>(removedPaths, StringComparer.OrdinalIgnoreCase);
            bulk = true;
            list.BeginUpdate();
            for (int i = list.Items.Count - 1; i >= 0; i--)
                if (gone.Contains((string)list.Items[i].Tag)) list.Items.RemoveAt(i);
            list.EndUpdate();
            bulk = false;
            progress.Value = 0;
            SetBusy(false);
            string s = "Deleted " + deleted + " photo" + (deleted == 1 ? "" : "s") + ".";
            if (failed > 0) s += "  " + failed + " could not be deleted and are still in the list.";
            lblStatus.Text = s;
            if (failed > 0 && firstError != null)
                MessageBox.Show(this, failed + " photo(s) could not be deleted.\n\nFirst problem:\n" + firstError, Text, MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    public static class Program
    {
        [STAThread]
        public static void Main(string[] args)
        {
            if (args.Length > 0 && args[0] == "--check")
            {
                for (int i = 1; i < args.Length; i++)
                {
                    string r;
                    try { r = Detector.Detect(args[i]) ?? "no bar"; } catch (Exception ex) { r = "error: " + ex.Message; }
                    Console.WriteLine(args[i] + " -> " + r);
                }
                return;
            }
            Run();
        }

        public static void Run()
        {
            Application.EnableVisualStyles();
            using (MainForm form = new MainForm())
            {
                Application.Run(form);
            }
        }
    }
}
'@

Add-Type -TypeDefinition $source -ReferencedAssemblies System.Windows.Forms, System.Drawing
[BarPhotoCleaner.Program]::Run()
