using System;
using System.Collections.Generic;
using System.Drawing;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace EmptyFolderFinder
{
    /// <summary>A borderless popup with a blue title strip and a red close box, like the original.</summary>
    internal class PopupForm : Form
    {
        public static readonly Color HeaderBlue = Color.FromArgb(70, 130, 180);

        protected readonly float scale;
        protected readonly Panel Body;
        private readonly Label titleLabel;

        protected int S(int v) => (int)Math.Round(v * scale);

        public PopupForm(string title)
        {
            using (Graphics g = CreateGraphics()) scale = g.DpiX / 96f;
            Text = title;
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterParent;
            ShowInTaskbar = false;
            AutoScaleMode = AutoScaleMode.None;
            Font = new Font("Segoe UI", 10f);
            BackColor = HeaderBlue; // shows as a 1-pixel border around the white body
            Padding = new Padding(1);
            KeyPreview = true;

            var top = new Panel { Dock = DockStyle.Top, Height = S(46), BackColor = HeaderBlue };
            titleLabel = new Label
            {
                Dock = DockStyle.Fill, Text = title, ForeColor = Color.White, Font = new Font("Segoe UI", 11f),
                TextAlign = ContentAlignment.MiddleLeft, Padding = new Padding(S(12), 0, 0, 0),
            };
            var close = new CloseBox { Dock = DockStyle.Right, Width = S(56) };
            close.Click += (s, e) => Close();
            top.Controls.Add(titleLabel);
            top.Controls.Add(close);
            foreach (Control c in new Control[] { top, titleLabel }) c.MouseDown += DragWindow;

            Body = new Panel { Dock = DockStyle.Fill, BackColor = Color.White };
            Controls.Add(Body);
            Controls.Add(top);
        }

        public string Title { get => titleLabel.Text; set { titleLabel.Text = value; Text = value; } }

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ClassStyle |= 0x20000; // drop shadow
                return cp;
            }
        }

        [DllImport("user32.dll")] private static extern bool ReleaseCapture();
        [DllImport("user32.dll")] private static extern IntPtr SendMessage(IntPtr hWnd, int msg, IntPtr wParam, IntPtr lParam);

        private void DragWindow(object sender, MouseEventArgs e)
        {
            if (e.Button != MouseButtons.Left) return;
            ReleaseCapture();
            SendMessage(Handle, 0xA1 /* WM_NCLBUTTONDOWN */, (IntPtr)2 /* HTCAPTION */, IntPtr.Zero);
        }

        private sealed class CloseBox : Control
        {
            private bool hover;

            public CloseBox()
            {
                SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
                SetStyle(ControlStyles.Selectable, false);
                Cursor = Cursors.Hand;
            }

            protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
            protected override void OnMouseLeave(EventArgs e) { hover = false; Invalidate(); base.OnMouseLeave(e); }

            protected override void OnPaint(PaintEventArgs e)
            {
                e.Graphics.Clear(hover ? Color.FromArgb(232, 17, 35) : Color.FromArgb(205, 65, 55));
                e.Graphics.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
                float s = Math.Min(Width, Height) * 0.2f, cx = Width / 2f, cy = Height / 2f;
                using (var pen = new Pen(Color.White, Math.Max(2f, Height / 18f)))
                {
                    e.Graphics.DrawLine(pen, cx - s, cy - s, cx + s, cy + s);
                    e.Graphics.DrawLine(pen, cx - s, cy + s, cx + s, cy - s);
                }
            }
        }
    }

    internal struct ProgressState
    {
        public double Fraction;
        public string Stats;
        public string Current;
    }

    /// <summary>
    /// Shows a progress bar while work runs in the background, and closes itself when the work is
    /// done. Closing it early (Stop, the X, or Esc) asks the work to stop and waits for it.
    /// </summary>
    internal sealed class ProgressDialog : PopupForm
    {
        private readonly Label headline, stats, current;
        private readonly ProgressBar bar;
        private readonly Button stopButton;
        private readonly Timer timer;
        private readonly string stoppingText;
        private Task work;
        private bool finished, stopping;

        public Func<ProgressState> Poll;
        public Action StopRequested;
        public bool WasStopped => stopping;

        public ProgressDialog(string title, string headlineText, string stopText, string stoppingText) : base(title)
        {
            this.stoppingText = stoppingText;
            ClientSize = new Size(S(640), S(290));
            Body.Padding = new Padding(S(28), S(22), S(28), S(18));

            var buttons = new Panel { Dock = DockStyle.Bottom, Height = S(48) };
            stopButton = new FlatPanelButton(Color.FromArgb(225, 225, 225), Color.FromArgb(210, 210, 210))
            {
                Text = stopText, Dock = DockStyle.Right, Width = S(150), Font = new Font("Segoe UI", 10.5f),
            };
            stopButton.Click += (s, e) => RequestStop();
            buttons.Controls.Add(stopButton);

            current = new Label { Dock = DockStyle.Top, Height = S(26), ForeColor = Color.Gray, AutoEllipsis = true };
            stats = new Label { Dock = DockStyle.Top, Height = S(30), ForeColor = Color.FromArgb(60, 60, 60), Padding = new Padding(0, S(6), 0, 0) };
            var barHost = new Panel { Dock = DockStyle.Top, Height = S(38), Padding = new Padding(0, S(6), 0, S(4)) };
            bar = new ProgressBar { Dock = DockStyle.Fill, Style = ProgressBarStyle.Continuous, Maximum = 1000 };
            barHost.Controls.Add(bar);
            headline = new Label
            {
                Dock = DockStyle.Top, Height = S(40), Text = headlineText, Font = new Font("Segoe UI", 14f), ForeColor = Icons.Red,
            };

            Body.Controls.Add(buttons);
            Body.Controls.Add(current);
            Body.Controls.Add(stats);
            Body.Controls.Add(barHost);
            Body.Controls.Add(headline);

            timer = new Timer { Interval = 100 };
            timer.Tick += (s, e) => UpdateProgress(Poll?.Invoke());
        }

        private void UpdateProgress(ProgressState? state)
        {
            if (state == null) return;
            ProgressState p = state.Value;
            int value = (int)Math.Round(Math.Max(0, Math.Min(1, p.Fraction)) * 1000);
            // Never step backwards, and jump straight to the new value (Windows otherwise animates slowly).
            if (value > bar.Value)
            {
                if (value < bar.Maximum) { bar.Value = value + 1; bar.Value = value; }
                else { bar.Value = bar.Maximum; }
            }
            stats.Text = p.Stats ?? "";
            current.Text = p.Current ?? "";
        }

        /// <summary>Shows the popup until <paramref name="task"/> finishes.</summary>
        public void Run(IWin32Window owner, Task task)
        {
            work = task;
            ShowDialog(owner);
        }

        protected override async void OnShown(EventArgs e)
        {
            base.OnShown(e);
            UpdateProgress(Poll?.Invoke());
            timer.Start();
            try { await work; } catch { /* the caller reads the result */ }
            timer.Stop();
            UpdateProgress(Poll?.Invoke());
            finished = true;
            Close();
        }

        private void RequestStop()
        {
            if (stopping || finished) return;
            stopping = true;
            stopButton.Enabled = false;
            stopButton.Text = "Stopping...";
            headline.Text = stoppingText;
            StopRequested?.Invoke();
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            if (!finished)
            {
                e.Cancel = true;
                RequestStop();
            }
            base.OnFormClosing(e);
        }

        protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
        {
            if (keyData == Keys.Escape) { RequestStop(); return true; }
            return base.ProcessCmdKey(ref msg, keyData);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing) timer.Dispose();
            base.Dispose(disposing);
        }
    }

    /// <summary>The "what was found" / "what was deleted" popup: pie, big numbers, a hint, and OK.</summary>
    internal sealed class SummaryDialog : PopupForm
    {
        public SummaryDialog(string title, IList<KeyValuePair<string, string>> numbers, string message, bool allGood) : base(title)
        {
            int columnWidth = S(220);
            int width = Math.Max(S(720), S(200) + columnWidth * numbers.Count + S(20));
            int topHeight = S(200), bandHeight = S(120), bottomHeight = S(84);
            ClientSize = new Size(width, S(46) + topHeight + bandHeight + bottomHeight + 2);

            var top = new Panel { Dock = DockStyle.Top, Height = topHeight };
            var pie = new Panel { Location = new Point(S(32), S(34)), Size = new Size(S(136), S(136)) };
            pie.Paint += (s, e) => Icons.Pie(e.Graphics, new RectangleF(0, 0, pie.Width - 1, pie.Height - 1));
            top.Controls.Add(pie);
            for (int i = 0; i < numbers.Count; i++)
            {
                int x = S(200) + i * columnWidth;
                top.Controls.Add(new Label
                {
                    Text = numbers[i].Key, Location = new Point(x, S(34)), Size = new Size(columnWidth, S(76)),
                    Font = new Font("Segoe UI Semibold", 36f, FontStyle.Bold), ForeColor = Color.FromArgb(55, 55, 55),
                });
                top.Controls.Add(new Label
                {
                    Text = numbers[i].Value, Location = new Point(x + S(4), S(116)), Size = new Size(columnWidth, S(40)),
                    Font = new Font("Segoe UI", 16f), ForeColor = Icons.Red,
                });
            }

            var band = new Panel { Dock = DockStyle.Top, Height = bandHeight, BackColor = Color.FromArgb(240, 247, 255) };
            var mark = new Panel { Location = new Point(S(40), (bandHeight - S(56)) / 2), Size = new Size(S(56), S(56)), BackColor = band.BackColor };
            mark.Paint += (s, e) =>
            {
                var r = new RectangleF(0, 0, mark.Width - 1, mark.Height - 1);
                if (allGood) Icons.Check(e.Graphics, r); else Icons.Warn(e.Graphics, r);
            };
            band.Controls.Add(mark);
            band.Controls.Add(new Label
            {
                Text = message, Location = new Point(S(124), S(8)), Size = new Size(width - S(150), bandHeight - S(16)),
                TextAlign = ContentAlignment.MiddleLeft, Font = new Font("Segoe UI", 12f), ForeColor = Color.FromArgb(40, 40, 40),
                AutoEllipsis = true,
            });

            var bottom = new Panel { Dock = DockStyle.Fill };
            var ok = new FlatPanelButton(Color.FromArgb(225, 225, 225), Color.FromArgb(210, 210, 210))
            {
                Text = "OK", Size = new Size(S(180), S(50)), Font = new Font("Segoe UI", 12f),
                Location = new Point(width - S(180) - S(44), (bottomHeight - S(50)) / 2), DialogResult = DialogResult.OK,
            };
            bottom.Controls.Add(ok);
            AcceptButton = ok;
            CancelButton = ok;

            Body.Controls.Add(bottom);
            Body.Controls.Add(band);
            Body.Controls.Add(top);
            Shown += (s, e) => ok.Focus();
        }
    }
}
