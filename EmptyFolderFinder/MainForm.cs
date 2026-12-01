using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace EmptyFolderFinder
{
    internal sealed class MainForm : Form
    {
        private readonly float scale;
        private readonly List<string> roots = new List<string>();

        private Label subtitle;
        private ToolButton scanButton, markButton, clearMarkButton, deleteButton;
        private Panel dropZone;
        private ListBox pathList;
        private Button addPathButton, clearPathsButton;
        private TabControl tabs;
        private TabPage filesTab, foldersTab;
        private BufferedListView fileList, folderList;
        private ToolStripStatusLabel statusLabel, markedLabel;
        private ImageList rowIcons;
        private readonly string appTitle;

        private CancellationTokenSource cancel;
        private bool busy, bulkChecking;

        private int S(int v) => (int)Math.Round(v * scale);

        public MainForm(string[] startPaths)
        {
            using (Graphics g = CreateGraphics()) scale = g.DpiX / 96f;

            Version v = typeof(MainForm).Assembly.GetName().Version;
            appTitle = "Empty Folder Finder   (version " + v.Major + "." + v.Minor + "." + v.Build + ")";
            Text = appTitle;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            AutoScaleMode = AutoScaleMode.None;
            Font = new Font("Segoe UI", 10f);
            BackColor = Color.White;
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(S(1120), S(720));
            MinimumSize = new Size(S(820), S(520));
            KeyPreview = true;

            BuildUi();
            UpdateButtons();

            if (startPaths != null && startPaths.Length > 0) Shown += (s, e) => AddPaths(startPaths);
        }

        // ---------------------------------------------------------------- layout

        private void BuildUi()
        {
            int iconSize = S(20);
            rowIcons = new ImageList { ColorDepth = ColorDepth.Depth32Bit, ImageSize = new Size(iconSize, iconSize) };
            rowIcons.Images.Add(Icons.Render(iconSize, (g, r) =>
            {
                g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
                Icons.FolderShape(g, new RectangleF(r.X, r.Y + r.Height * 0.12f, r.Width, r.Height * 0.76f));
            }));
            rowIcons.Images.Add(Icons.Render(iconSize, (g, r) => Icons.FileShape(g, new RectangleF(r.X, r.Y + 1, r.Width, r.Height - 2))));

            // Results (fill) first, then the rows above it, so docking stacks them correctly.
            var tabsHost = new Panel { Dock = DockStyle.Fill, Padding = new Padding(S(14), S(4), S(14), S(10)) };
            tabs = new TabControl { Dock = DockStyle.Fill, Padding = new Point(S(18), S(6)) };
            fileList = MakeList(false);
            folderList = MakeList(true);
            filesTab = new TabPage("Empty Files") { Padding = new Padding(S(6)), UseVisualStyleBackColor = true };
            foldersTab = new TabPage("Empty Folders") { Padding = new Padding(S(6)), UseVisualStyleBackColor = true };
            filesTab.Controls.Add(fileList);
            foldersTab.Controls.Add(folderList);
            tabs.TabPages.Add(filesTab);
            tabs.TabPages.Add(foldersTab);
            tabs.SelectedTab = foldersTab;
            tabs.SelectedIndexChanged += (s, e) => UpdateButtons();
            tabsHost.Controls.Add(tabs);

            Controls.Add(tabsHost);
            Controls.Add(BuildDropRow());
            Controls.Add(BuildHeader());

            var status = new StatusStrip { SizingGrip = true, BackColor = Color.FromArgb(246, 246, 246) };
            statusLabel = new ToolStripStatusLabel("Add a folder, then click Scan Now.") { Spring = true, TextAlign = ContentAlignment.MiddleLeft };
            markedLabel = new ToolStripStatusLabel("") { Padding = new Padding(S(10), 0, S(10), 0) };
            status.Items.AddRange(new ToolStripItem[] { statusLabel, markedLabel });
            Controls.Add(status);
        }

        private Control BuildHeader()
        {
            var header = new Panel { Dock = DockStyle.Top, Height = S(104), Padding = new Padding(S(16), S(10), S(14), S(6)) };

            var logo = new Panel { Dock = DockStyle.Left, Width = S(74) };
            logo.Paint += (s, e) => Icons.Logo(e.Graphics, new RectangleF(S(4), S(12), S(60), S(60)));

            var titles = new Panel { Dock = DockStyle.Fill, Padding = new Padding(S(8), S(10), 0, 0) };
            subtitle = new Label
            {
                Text = "Click on 'Scan Now' to start the search.", Dock = DockStyle.Top, AutoSize = false, Height = S(28),
                ForeColor = Color.FromArgb(90, 90, 90), Font = new Font("Segoe UI", 11f), AutoEllipsis = true,
            };
            var title = new Label
            {
                Text = "Empty Folder Finder", Dock = DockStyle.Top, AutoSize = false, Height = S(42),
                ForeColor = Icons.Red, Font = new Font("Segoe UI", 19f),
            };
            titles.Controls.Add(subtitle);
            titles.Controls.Add(title);

            var bar = new FlowLayoutPanel
            {
                Dock = DockStyle.Right, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false,
                FlowDirection = FlowDirection.LeftToRight, Padding = new Padding(0, S(2), 0, 0),
            };
            scanButton = MakeToolButton("Scan Now", (g, r, c) => Icons.Scan(g, r, c), (s, e) => ScanOrStop());
            markButton = MakeToolButton("Mark All Folders", (g, r, c) => Icons.Box(g, r, c, true), (s, e) => SetAllMarks(true));
            clearMarkButton = MakeToolButton("Clear Mark", (g, r, c) => Icons.Box(g, r, c, false), (s, e) => SetAllMarks(false));
            deleteButton = MakeToolButton("Delete Folders", (g, r, c) => Icons.Trash(g, r, c), (s, e) => DeleteMarked());
            bar.Controls.Add(scanButton);
            bar.Controls.Add(new Divider { Width = S(14), Height = S(84), Margin = Padding.Empty });
            bar.Controls.Add(markButton);
            bar.Controls.Add(clearMarkButton);
            bar.Controls.Add(new Divider { Width = S(14), Height = S(84), Margin = Padding.Empty });
            bar.Controls.Add(deleteButton);

            header.Controls.Add(titles);
            header.Controls.Add(bar);
            header.Controls.Add(logo);
            return header;
        }

        private ToolButton MakeToolButton(string text, Action<Graphics, RectangleF, Color> icon, EventHandler click)
        {
            var b = new ToolButton
            {
                Text = text, DrawIcon = icon, IconSize = S(34), Size = new Size(S(132), S(84)),
                Margin = new Padding(S(2), 0, S(2), 0), Font = new Font("Segoe UI", 10f),
            };
            b.Click += click;
            return b;
        }

        private Control BuildDropRow()
        {
            var row = new Panel { Dock = DockStyle.Top, Height = S(140), Padding = new Padding(S(14), S(4), S(14), S(8)) };

            var side = new Panel { Dock = DockStyle.Right, Width = S(230), Padding = new Padding(S(10), 0, 0, 0) };
            addPathButton = new FlatPanelButton(Color.FromArgb(229, 229, 250), Color.FromArgb(214, 214, 245))
            {
                Text = "Add Path", Dock = DockStyle.Top, Height = S(62), Font = new Font("Segoe UI", 11f),
            };
            addPathButton.Click += (s, e) => AddPaths(FolderPicker.Pick(this));
            var gap = new Panel { Dock = DockStyle.Top, Height = S(8) };
            clearPathsButton = new FlatPanelButton(Color.FromArgb(243, 243, 243), Color.FromArgb(230, 230, 230))
            {
                Text = "Clear", Dock = DockStyle.Top, Height = S(58), Font = new Font("Segoe UI", 11f),
            };
            clearPathsButton.Click += (s, e) => { roots.Clear(); RefreshPathList(); };
            side.Controls.Add(clearPathsButton);
            side.Controls.Add(gap);
            side.Controls.Add(addPathButton);

            dropZone = new Panel { Dock = DockStyle.Fill, BackColor = Color.FromArgb(244, 244, 244), AllowDrop = true, Padding = new Padding(S(10), S(6), S(10), S(6)) };
            dropZone.Paint += PaintDropHint;
            dropZone.Resize += (s, e) => dropZone.Invalidate();
            dropZone.DoubleClick += (s, e) => { if (!busy) AddPaths(FolderPicker.Pick(this)); };

            pathList = new ListBox
            {
                Dock = DockStyle.Fill, BorderStyle = BorderStyle.None, BackColor = dropZone.BackColor, IntegralHeight = false,
                SelectionMode = SelectionMode.MultiExtended, AllowDrop = true, Visible = false, Font = new Font("Segoe UI", 10.5f),
            };
            pathList.KeyDown += (s, e) => { if (e.KeyCode == Keys.Delete) RemoveSelectedPaths(); };
            var pathMenu = new ContextMenuStrip();
            pathMenu.Items.Add("Remove", null, (s, e) => RemoveSelectedPaths());
            pathMenu.Items.Add("Open in File Explorer", null, (s, e) => { if (pathList.SelectedItem is string p) OpenFolder(p); });
            pathMenu.Items.Add("Add another folder...", null, (s, e) => AddPaths(FolderPicker.Pick(this)));
            pathList.ContextMenuStrip = pathMenu;
            dropZone.Controls.Add(pathList);

            foreach (Control c in new Control[] { dropZone, pathList })
            {
                c.DragEnter += OnDragEnter;
                c.DragDrop += OnDragDrop;
            }

            row.Controls.Add(dropZone);
            row.Controls.Add(side);
            return row;
        }

        private void PaintDropHint(object sender, PaintEventArgs e)
        {
            if (roots.Count > 0) return;
            const string hint = "Drag And Drop Folders Here...";
            var font = new Font("Segoe UI", 15f);
            Size text = TextRenderer.MeasureText(e.Graphics, hint, font);
            int icon = S(40), gap = S(12);
            int total = icon + gap + text.Width;
            int x = (dropZone.ClientSize.Width - total) / 2, y = dropZone.ClientSize.Height / 2;
            Icons.Drop(e.Graphics, new RectangleF(x, y - icon / 2f, icon, icon), Icons.Blue);
            TextRenderer.DrawText(e.Graphics, hint, font, new Point(x + icon + gap, y - text.Height / 2), Color.FromArgb(70, 110, 160));
            font.Dispose();
        }

        private BufferedListView MakeList(bool folders)
        {
            var list = new BufferedListView
            {
                Dock = DockStyle.Fill, View = View.Details, CheckBoxes = true, FullRowSelect = true, HideSelection = false,
                BorderStyle = BorderStyle.FixedSingle, Font = new Font("Segoe UI", 10f), ShowItemToolTips = true,
            };
            list.SmallImageList = rowIcons;
            list.Columns.Add("Name", S(260));
            list.Columns.Add("Path", S(500));
            if (folders) list.Columns.Add("Inside", S(170));
            list.Columns.Add("Modified", S(150));
            list.ListViewItemSorter = new HitSorter(folders);
            list.ColumnClick += (s, e) =>
            {
                var sorter = (HitSorter)list.ListViewItemSorter;
                sorter.Toggle(e.Column);
                list.Sort();
            };
            list.ItemChecked += (s, e) => { if (!bulkChecking) UpdateMarkedLabel(); };
            list.DoubleClick += (s, e) => { if (list.FocusedItem != null) ShowInExplorer(PathOf(list.FocusedItem)); };
            list.KeyDown += (s, e) =>
            {
                if (e.Control && e.KeyCode == Keys.A) { foreach (ListViewItem i in list.Items) i.Selected = true; e.Handled = true; }
                else if (e.KeyCode == Keys.Space && list.SelectedItems.Count > 1)
                {
                    bool to = !list.SelectedItems[0].Checked;
                    SetMarks(list, list.SelectedItems.Cast<ListViewItem>(), to);
                    e.Handled = true;
                }
            };

            var menu = new ContextMenuStrip();
            menu.Items.Add("Show in File Explorer", null, (s, e) => { if (list.SelectedItems.Count > 0) ShowInExplorer(PathOf(list.SelectedItems[0])); });
            menu.Items.Add("Copy path", null, (s, e) =>
            {
                var paths = list.SelectedItems.Cast<ListViewItem>().Select(PathOf).ToList();
                if (paths.Count > 0) Clipboard.SetText(string.Join(Environment.NewLine, paths));
            });
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("Mark selected", null, (s, e) => SetMarks(list, list.SelectedItems.Cast<ListViewItem>(), true));
            menu.Items.Add("Unmark selected", null, (s, e) => SetMarks(list, list.SelectedItems.Cast<ListViewItem>(), false));
            menu.Items.Add("Remove from list", null, (s, e) =>
            {
                list.BeginUpdate();
                foreach (ListViewItem i in list.SelectedItems.Cast<ListViewItem>().ToList()) list.Items.Remove(i);
                list.EndUpdate();
                UpdateCounts();
            });
            menu.Opening += (s, e) => { if (list.SelectedItems.Count == 0 || busy) e.Cancel = true; };
            list.ContextMenuStrip = menu;
            return list;
        }

        // ---------------------------------------------------------------- folders to scan

        private void OnDragEnter(object sender, DragEventArgs e)
        {
            e.Effect = !busy && e.Data.GetDataPresent(DataFormats.FileDrop) ? DragDropEffects.Copy : DragDropEffects.None;
        }

        private void OnDragDrop(object sender, DragEventArgs e)
        {
            if (busy) return;
            if (e.Data.GetData(DataFormats.FileDrop) is string[] dropped) BeginInvoke((Action)(() => AddPaths(dropped)));
        }

        private static bool IsInside(string child, string parent)
        {
            if (string.Equals(child, parent, StringComparison.OrdinalIgnoreCase)) return true;
            string prefix = parent.EndsWith("\\") ? parent : parent + "\\";
            return child.StartsWith(prefix, StringComparison.OrdinalIgnoreCase);
        }

        private void AddPaths(IEnumerable<string> paths)
        {
            if (busy || paths == null) return;
            var problems = new List<string>();
            foreach (string raw in paths)
            {
                if (string.IsNullOrWhiteSpace(raw)) continue;
                string p;
                try { p = Safety.Normalize(raw); }
                catch { problems.Add(raw + ": not a valid folder location."); continue; }

                if (File.Exists(p) && !Directory.Exists(p)) { problems.Add(p + ": that's a file. Drop folders instead."); continue; }
                string why = Safety.WhyNotScannable(p);
                if (why != null) { problems.Add(p + ": skipped because " + why + "."); continue; }

                string covering = roots.FirstOrDefault(r => IsInside(p, r));
                if (covering != null) { if (!string.Equals(covering, p, StringComparison.OrdinalIgnoreCase)) problems.Add(p + ": already included in " + covering + "."); continue; }
                roots.RemoveAll(r => IsInside(r, p)); // the new folder covers these
                roots.Add(p);
            }
            RefreshPathList();
            if (problems.Count > 0)
                MessageBox.Show(this, string.Join(Environment.NewLine + Environment.NewLine, problems.Take(15)) +
                    (problems.Count > 15 ? Environment.NewLine + Environment.NewLine + "...and " + (problems.Count - 15) + " more." : ""),
                    "Some folders weren't added", MessageBoxButtons.OK, MessageBoxIcon.Information);
        }

        private void RemoveSelectedPaths()
        {
            if (busy) return;
            foreach (string p in pathList.SelectedItems.Cast<string>().ToList()) roots.Remove(p);
            RefreshPathList();
        }

        private void RefreshPathList()
        {
            pathList.BeginUpdate();
            pathList.Items.Clear();
            foreach (string r in roots.OrderBy(r => r, StringComparer.OrdinalIgnoreCase)) pathList.Items.Add(r);
            pathList.EndUpdate();
            pathList.Visible = roots.Count > 0;
            dropZone.Invalidate();
            UpdateButtons();
        }

        // ---------------------------------------------------------------- scanning

        private async void ScanOrStop()
        {
            if (busy) return;
            if (roots.Count == 0)
            {
                AddPaths(FolderPicker.Pick(this));
                if (roots.Count == 0) return;
            }

            var missing = roots.Where(r => !Directory.Exists(r)).ToList();
            if (missing.Count > 0)
            {
                MessageBox.Show(this, "These folders can't be found any more and were taken off the list:" + Environment.NewLine + Environment.NewLine +
                    string.Join(Environment.NewLine, missing), "Empty Folder Finder", MessageBoxButtons.OK, MessageBoxIcon.Information);
                roots.RemoveAll(missing.Contains);
                RefreshPathList();
                if (roots.Count == 0) return;
            }

            cancel = new CancellationTokenSource();
            var scanner = new Scanner(cancel.Token);
            var list = roots.ToList();
            fileList.Items.Clear();
            folderList.Items.Clear();
            UpdateCounts();
            SetBusy(true);

            var watch = Stopwatch.StartNew();
            Task task = Task.Run(() => scanner.Run(list));
            using (var dialog = new ProgressDialog("Scanning", "Searching for empty folders and files...", "Stop", "Stopping the search..."))
            {
                dialog.StopRequested = () => cancel.Cancel();
                dialog.Poll = () => new ProgressState
                {
                    Fraction = scanner.Progress,
                    Stats = (scanner.Progress * 100).ToString("0") + "%     " + scanner.FoldersScanned.ToString("N0") + " folders and " +
                            scanner.FilesSeen.ToString("N0") + " files checked     " + Clock(watch.Elapsed),
                    Current = scanner.Current,
                };
                HighPriority(true);
                dialog.Run(this, task);
                HighPriority(false);
            }
            watch.Stop();

            bool stopped = false;
            string failure = null;
            try { await task; }
            catch (Exception ex)
            {
                if (cancel.IsCancellationRequested) stopped = true;
                else failure = ex is AggregateException ag ? ag.Flatten().InnerExceptions.First().Message : ex.Message;
            }

            FillLists(scanner);
            SetBusy(false);

            int nFolders = folderList.Items.Count, nFiles = fileList.Items.Count;
            string done = stopped ? "Scan Stopped" : "Scan Completed";
            Text = done + "   |   " + appTitle;
            subtitle.Text = "Empty Files: " + nFiles.ToString("N0") + " And Folders: " + nFolders.ToString("N0") +
                            "     (" + (stopped ? "stopped after " : "took ") + Seconds(watch.Elapsed) + ")";
            var sb = new StringBuilder();
            sb.Append("Searched ").Append(Plural(scanner.FoldersScanned, "folder")).Append(" and ").Append(Plural(scanner.FilesSeen, "file")).Append(".");
            if (scanner.LeftAlone > 0) sb.Append(" Left alone: ").Append(scanner.LeftAlone.ToString("N0")).Append(" hidden, system, linked or protected items.");
            if (scanner.Unreadable > 0) sb.Append(" ").Append(Plural(scanner.Unreadable, "folder")).Append(" couldn't be opened (no permission) and count as not empty.");
            statusLabel.Text = sb.ToString();

            if (nFolders == 0 && nFiles > 0) tabs.SelectedTab = filesTab;
            else if (nFolders > 0) tabs.SelectedTab = foldersTab;

            string message;
            if (failure != null) message = "The search stopped because of an error: " + failure;
            else
            {
                message = stopped ? "You stopped the scan early, so these are what was found so far. " : "";
                message += nFolders + nFiles > 0
                    ? "Next, mark the items you want to delete by ticking their boxes, or use Mark All. Delete works on the tab that's open."
                    : "Nothing to clean up here.";
                if (scanner.Unreadable > 0) message += " " + Plural(scanner.Unreadable, "folder") + " couldn't be opened and were left alone.";
            }
            using (var summary = new SummaryDialog(done, new[]
                   {
                       new KeyValuePair<string, string>(nFiles.ToString("N0"), "Empty Files"),
                       new KeyValuePair<string, string>(nFolders.ToString("N0"), "Empty Folders"),
                   }, message, failure == null))
                summary.ShowDialog(this);
        }

        /// <summary>The Recycle Bin call needs a single-threaded (STA) thread, like the UI's.</summary>
        private static Task RunOnStaThread(Action work)
        {
            var done = new TaskCompletionSource<bool>();
            var thread = new Thread(() =>
            {
                try { work(); done.SetResult(true); }
                catch (Exception ex) { done.SetException(ex); }
            }) { IsBackground = true, Name = "Recycle" };
            thread.SetApartmentState(ApartmentState.STA);
            thread.Start();
            return done.Task;
        }

        private static string Clock(TimeSpan t) => ((int)t.TotalMinutes).ToString() + ":" + t.Seconds.ToString("00");

        private static string Seconds(TimeSpan t) =>
            t.TotalSeconds < 10 ? t.TotalSeconds.ToString("0.0") + " s" : t.TotalSeconds < 120 ? t.TotalSeconds.ToString("0") + " s" : Clock(t) + " min";

        /// <summary>Lets the scan or delete take priority over other programs while it runs.</summary>
        private static void HighPriority(bool on)
        {
            try { Process.GetCurrentProcess().PriorityClass = on ? ProcessPriorityClass.AboveNormal : ProcessPriorityClass.Normal; }
            catch { /* not allowed: keep normal priority */ }
        }

        private void FillLists(Scanner s)
        {
            folderList.BeginUpdate();
            folderList.Items.AddRange(s.Folders.OrderBy(h => h.Path, StringComparer.OrdinalIgnoreCase).Select(h =>
            {
                var item = new ListViewItem(new[]
                {
                    h.Name, WithSlash(h.Parent), h.Nested == 0 ? "Nothing" : Plural(h.Nested, "empty folder"), FormatDate(h.Modified),
                }, 0) { Tag = h, ToolTipText = h.Path };
                return item;
            }).ToArray());
            folderList.EndUpdate();

            fileList.BeginUpdate();
            fileList.Items.AddRange(s.Files.OrderBy(h => h.Path, StringComparer.OrdinalIgnoreCase).Select(h =>
                new ListViewItem(new[] { h.Name, WithSlash(h.Parent), FormatDate(h.Modified) }, 1) { Tag = h, ToolTipText = h.Path }).ToArray());
            fileList.EndUpdate();

            foreach (var l in new[] { fileList, folderList }) ((HitSorter)l.ListViewItemSorter).Reset();
            UpdateCounts();
        }

        // ---------------------------------------------------------------- marking and deleting

        private BufferedListView CurrentList => tabs.SelectedTab == filesTab ? fileList : folderList;
        private bool FoldersShown => tabs.SelectedTab == foldersTab;

        private void SetAllMarks(bool on) => SetMarks(CurrentList, CurrentList.Items.Cast<ListViewItem>(), on);

        private void SetMarks(ListView list, IEnumerable<ListViewItem> items, bool on)
        {
            bulkChecking = true;
            list.BeginUpdate();
            foreach (ListViewItem i in items.ToList()) i.Checked = on;
            list.EndUpdate();
            bulkChecking = false;
            UpdateMarkedLabel();
        }

        private async void DeleteMarked()
        {
            if (busy) return;
            var list = CurrentList;
            bool folders = FoldersShown;
            var items = list.CheckedItems.Cast<ListViewItem>().ToList();
            string what = folders ? "folder" : "file";
            if (items.Count == 0)
            {
                MessageBox.Show(this, "Tick the " + what + "s you want to delete first (or click Mark All).", "Nothing marked",
                    MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }

            string question = "Are you sure you want to delete " + Plural(items.Count, what) + "?";
            if (MessageBox.Show(this, question, folders ? "Delete Folders" : "Delete Files", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes)
                return;

            SetBusy(true);
            var paths = items.Select(PathOf).ToList();
            var outcomes = new Deleter.Outcome?[paths.Count];
            var errors = new List<string>();
            var stop = new CancellationTokenSource();
            bool refusedPermanent = false;
            string current = "";

            bool cancelled;
            using (var dialog = new ProgressDialog("Deleting", "Moving " + Plural(paths.Count, what) + " to the Recycle Bin...", "Cancel", "Finishing the ones already started..."))
            {
                IntPtr owner = dialog.Handle; // any question Windows asks appears over the progress popup

                Task task = RunOnStaThread(() =>
                {
                    // 1. Check every item again with the scan's rules (this only reads, so it runs in parallel).
                    var options = new ParallelOptions { MaxDegreeOfParallelism = Math.Max(4, Math.Min(32, Environment.ProcessorCount * 2)) };
                    var ready = new bool[paths.Count];
                    Parallel.For(0, paths.Count, options, i =>
                    {
                        try { outcomes[i] = folders ? Deleter.VerifyFolder(paths[i]) : Deleter.VerifyFile(paths[i]); }
                        catch (Exception ex) { outcomes[i] = Deleter.Outcome.Failed; lock (errors) errors.Add(paths[i] + ": " + ex.Message); }
                        if (outcomes[i] != null) return;
                        if (paths[i].Length >= Native.MaxRecyclePath)
                        {
                            outcomes[i] = Deleter.Outcome.Failed;
                            lock (errors) errors.Add(paths[i] + ": the path is too long for the Recycle Bin.");
                        }
                        else ready[i] = true;
                    });

                    // 2. Send them to the Recycle Bin in batches (much faster than one at a time).
                    var queue = Enumerable.Range(0, paths.Count).Where(i => ready[i]).ToList();
                    const int batchSize = 100;
                    for (int start = 0; start < queue.Count && !stop.IsCancellationRequested; start += batchSize)
                    {
                        var batch = queue.Skip(start).Take(batchSize).ToList();
                        current = paths[batch[0]];
                        int code = Native.Recycle(batch.Select(i => paths[i]).ToList(), owner, out bool aborted);
                        var left = new List<int>();
                        foreach (int i in batch)
                            if (Deleter.Exists(paths[i])) left.Add(i); else outcomes[i] = Deleter.Outcome.Deleted;
                        if (aborted) { refusedPermanent = true; break; }
                        if (left.Count == 0) continue;

                        // Something in the batch failed: try those one by one to find which.
                        foreach (int i in left)
                        {
                            if (stop.IsCancellationRequested) break;
                            current = paths[i];
                            code = batch.Count == 1 ? code : Native.Recycle(new[] { paths[i] }, owner, out aborted);
                            if (aborted) { refusedPermanent = true; break; }
                            if (!Deleter.Exists(paths[i])) { outcomes[i] = Deleter.Outcome.Deleted; continue; }
                            outcomes[i] = Deleter.Outcome.Failed;
                            lock (errors) errors.Add(paths[i] + ": Windows couldn't move it to the Recycle Bin (it may be in use). Code " + code + ".");
                        }
                        if (refusedPermanent) break;
                    }
                });

                dialog.StopRequested = () => stop.Cancel();
                dialog.Poll = () =>
                {
                    int n = outcomes.Count(o => o != null);
                    return new ProgressState
                    {
                        Fraction = n / (double)paths.Count,
                        Stats = n.ToString("N0") + " of " + paths.Count.ToString("N0") + " done     (" + (n * 100 / paths.Count) + "%)",
                        Current = current,
                    };
                };
                HighPriority(true);
                dialog.Run(this, task);
                HighPriority(false);
                cancelled = dialog.WasStopped;
                try { await task; }
                catch (Exception ex) { lock (errors) errors.Add(ex.Message); }
            }

            list.BeginUpdate();
            for (int i = 0; i < items.Count; i++)
            {
                if (outcomes[i] == Deleter.Outcome.Deleted || outcomes[i] == Deleter.Outcome.Gone) list.Items.Remove(items[i]);
                else if (outcomes[i] == Deleter.Outcome.NoLongerEmpty)
                {
                    items[i].Checked = false;
                    items[i].ForeColor = Color.Gray;
                    items[i].ToolTipText = "Not empty any more, left alone.";
                }
            }
            list.EndUpdate();
            SetBusy(false);
            UpdateCounts();

            int deleted = outcomes.Count(o => o == Deleter.Outcome.Deleted || o == Deleter.Outcome.Gone);
            int changed = outcomes.Count(o => o == Deleter.Outcome.NoLongerEmpty);
            int failed = outcomes.Count(o => o == Deleter.Outcome.Failed);
            int notDone = outcomes.Count(o => o == null);

            var numbers = new List<KeyValuePair<string, string>> { new KeyValuePair<string, string>(deleted.ToString("N0"), "Deleted") };
            if (changed > 0) numbers.Add(new KeyValuePair<string, string>(changed.ToString("N0"), "Left Alone"));
            if (failed > 0) numbers.Add(new KeyValuePair<string, string>(failed.ToString("N0"), "Couldn't Delete"));
            if (notDone > 0) numbers.Add(new KeyValuePair<string, string>(notDone.ToString("N0"), "Cancelled"));

            var sb = new StringBuilder();
            sb.Append(deleted > 0 ? Plural(deleted, "empty " + what) + " moved to the Recycle Bin." : "Nothing was deleted.");
            if (changed > 0) sb.Append(" " + Plural(changed, what) + " had changed since the scan and " + (changed == 1 ? "was" : "were") + " left alone.");
            if (refusedPermanent) sb.Append(" This drive has no Recycle Bin, and you chose not to delete them for good.");
            if (notDone > 0 && !refusedPermanent) sb.Append(" You cancelled before " + Plural(notDone, what) + " " + (notDone == 1 ? "was" : "were") + " done; " + (notDone == 1 ? "it's" : "they're") + " still marked.");
            if (failed > 0) sb.Append(" Some couldn't be deleted (something is using them, or there's no permission). Click OK to see which.");
            else if (!folders && deleted > 0) sb.Append(" Scan again to find folders this left empty.");

            string done = cancelled ? "Delete Cancelled" : "Delete Completed";
            Text = done + "   |   " + appTitle;
            subtitle.Text = "Empty Files: " + fileList.Items.Count.ToString("N0") + " And Folders: " + folderList.Items.Count.ToString("N0");
            statusLabel.Text = sb.ToString();
            using (var summary = new SummaryDialog(done, numbers, sb.ToString(), failed == 0 && errors.Count == 0))
                summary.ShowDialog(this);

            if (errors.Count > 0)
                MessageBox.Show(this, "These couldn't be deleted:" + Environment.NewLine + Environment.NewLine + string.Join(Environment.NewLine, errors.Take(20)) +
                    (errors.Count > 20 ? Environment.NewLine + "...and " + (errors.Count - 20) + " more." : ""),
                    "Some items weren't deleted", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }

        // ---------------------------------------------------------------- state

        private void SetBusy(bool on)
        {
            busy = on;
            UpdateButtons();
        }

        private void UpdateButtons()
        {
            string what = FoldersShown ? "Folders" : "Files";
            markButton.Text = "Mark All " + what;
            deleteButton.Text = "Delete " + what;
            bool hasItems = CurrentList.Items.Count > 0;
            scanButton.Enabled = !busy;
            markButton.Enabled = clearMarkButton.Enabled = deleteButton.Enabled = !busy && hasItems;
            addPathButton.Enabled = clearPathsButton.Enabled = !busy;
            clearPathsButton.Enabled = !busy && roots.Count > 0;
            pathList.Enabled = !busy;
            fileList.Enabled = folderList.Enabled = !busy;
            UpdateMarkedLabel();
        }

        private void UpdateCounts()
        {
            filesTab.Text = fileList.Items.Count > 0 ? "Empty Files (" + fileList.Items.Count.ToString("N0") + ")" : "Empty Files";
            foldersTab.Text = folderList.Items.Count > 0 ? "Empty Folders (" + folderList.Items.Count.ToString("N0") + ")" : "Empty Folders";
            UpdateButtons();
        }

        private void UpdateMarkedLabel()
        {
            int n = CurrentList.CheckedItems.Count;
            markedLabel.Text = n > 0 ? n.ToString("N0") + " marked" : "";
        }

        protected override void OnKeyDown(KeyEventArgs e)
        {
            if (e.KeyCode == Keys.F5) { ScanOrStop(); e.Handled = true; }
            else if (e.KeyCode == Keys.Escape && busy) { cancel?.Cancel(); e.Handled = true; }
            base.OnKeyDown(e);
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            cancel?.Cancel();
            base.OnFormClosing(e);
        }

        // ---------------------------------------------------------------- helpers

        private static string PathOf(ListViewItem item) =>
            item.Tag is FolderHit f ? f.Path : item.Tag is FileHit h ? h.Path : null;

        private static void ShowInExplorer(string path)
        {
            if (path == null) return;
            try { Process.Start("explorer.exe", "/select,\"" + path + "\""); } catch { }
        }

        private static void OpenFolder(string path)
        {
            try { Process.Start("explorer.exe", "\"" + path + "\""); } catch { }
        }

        private static string Plural(long n, string word) => n.ToString("N0") + " " + word + (n == 1 ? "" : "s");

        private static string WithSlash(string p) => p.EndsWith("\\") ? p : p + "\\";

        private static string FormatDate(DateTime d) => d == DateTime.MinValue ? "" : d.ToString("g");

        private sealed class HitSorter : IComparer
        {
            private readonly bool folders;
            private int column = -1;
            private bool descending;

            public HitSorter(bool folders) { this.folders = folders; }

            public void Reset() { column = -1; descending = false; }

            public void Toggle(int c)
            {
                if (c == column) descending = !descending;
                else { column = c; descending = false; }
            }

            public int Compare(object x, object y)
            {
                var a = (ListViewItem)x;
                var b = (ListViewItem)y;
                if (column < 0) return string.Compare(PathOf(a), PathOf(b), StringComparison.OrdinalIgnoreCase);
                int r;
                int dateColumn = folders ? 3 : 2;
                if (column == dateColumn) r = Modified(a).CompareTo(Modified(b));
                else if (folders && column == 2) r = ((FolderHit)a.Tag).Nested.CompareTo(((FolderHit)b.Tag).Nested);
                else r = string.Compare(a.SubItems[column].Text, b.SubItems[column].Text, StringComparison.CurrentCultureIgnoreCase);
                if (r == 0 && column != 1) r = string.Compare(PathOf(a), PathOf(b), StringComparison.OrdinalIgnoreCase);
                return descending ? -r : r;
            }

            private static DateTime Modified(ListViewItem i) =>
                i.Tag is FolderHit f ? f.Modified : i.Tag is FileHit h ? h.Modified : DateTime.MinValue;
        }
    }
}
