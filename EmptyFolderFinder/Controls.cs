using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace EmptyFolderFinder
{
    /// <summary>A flat toolbar button with a drawn icon above its text.</summary>
    internal sealed class ToolButton : Control
    {
        private bool hover, pressed;

        /// <summary>Draws the icon into the given square, in the given color.</summary>
        public Action<Graphics, RectangleF, Color> DrawIcon;
        public int IconSize = 32;

        public ToolButton()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer |
                     ControlStyles.ResizeRedraw | ControlStyles.SupportsTransparentBackColor, true);
            SetStyle(ControlStyles.Selectable, false);
            Cursor = Cursors.Hand;
            BackColor = Color.White;
        }

        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; pressed = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { if (e.Button == MouseButtons.Left) { pressed = true; Invalidate(); } base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { pressed = false; Invalidate(); base.OnMouseUp(e); }
        protected override void OnEnabledChanged(EventArgs e) { Invalidate(); base.OnEnabledChanged(e); }
        protected override void OnTextChanged(EventArgs e) { Invalidate(); base.OnTextChanged(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            g.Clear(BackColor);
            if (Enabled && (hover || pressed))
            {
                using (var path = Icons.Rounded(new RectangleF(1, 1, Width - 3, Height - 3), 4))
                using (var fill = new SolidBrush(pressed ? Color.FromArgb(204, 228, 247) : Color.FromArgb(229, 241, 251)))
                using (var border = new Pen(Color.FromArgb(204, 228, 247)))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.FillPath(fill, path);
                    g.DrawPath(border, path);
                }
            }

            Color ink = Enabled ? Icons.Blue : Color.FromArgb(180, 180, 180);
            Size text = TextRenderer.MeasureText(g, Text, Font);
            int gap = IconSize / 6;
            int top = Math.Max(2, (Height - IconSize - gap - text.Height) / 2);
            var iconRect = new RectangleF((Width - IconSize) / 2f, top, IconSize, IconSize);
            if (Enabled) DrawIcon?.Invoke(g, iconRect, ink);
            else
            {
                // Draw faded when disabled.
                using (var bmp = new Bitmap(IconSize, IconSize))
                {
                    using (var bg = Graphics.FromImage(bmp)) DrawIcon?.Invoke(bg, new RectangleF(0, 0, IconSize, IconSize), ink);
                    ControlPaint.DrawImageDisabled(g, bmp, (int)iconRect.X, (int)iconRect.Y, BackColor);
                }
            }
            TextRenderer.DrawText(g, Text, Font, new Rectangle(0, top + IconSize + gap, Width, text.Height),
                Enabled ? Color.FromArgb(50, 50, 50) : Color.FromArgb(160, 160, 160),
                TextFormatFlags.HorizontalCenter | TextFormatFlags.NoPrefix | TextFormatFlags.EndEllipsis);
        }
    }

    /// <summary>A thin vertical divider for the toolbar.</summary>
    internal sealed class Divider : Control
    {
        public Divider() { SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer, true); }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.Clear(BackColor);
            using (var pen = new Pen(Color.FromArgb(215, 215, 215)))
                e.Graphics.DrawLine(pen, Width / 2, Height / 5, Width / 2, Height * 4 / 5);
        }
    }

    internal sealed class BufferedListView : ListView
    {
        public BufferedListView() { DoubleBuffered = true; }
    }

    /// <summary>A flat button for the Add Path / Clear column.</summary>
    internal sealed class FlatPanelButton : Button
    {
        public FlatPanelButton(Color back, Color hover)
        {
            FlatStyle = FlatStyle.Flat;
            FlatAppearance.BorderSize = 0;
            FlatAppearance.MouseOverBackColor = hover;
            FlatAppearance.MouseDownBackColor = ControlPaint.Dark(hover, 0.05f);
            BackColor = back;
            ForeColor = Color.FromArgb(50, 50, 50);
            Cursor = Cursors.Hand;
            UseVisualStyleBackColor = false;
        }
    }
}
