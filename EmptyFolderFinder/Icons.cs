using System;
using System.Drawing;
using System.Drawing.Drawing2D;

namespace EmptyFolderFinder
{
    /// <summary>All icons are drawn in code so they stay sharp at any display scaling.</summary>
    internal static class Icons
    {
        public static readonly Color Blue = Color.FromArgb(43, 124, 211);
        public static readonly Color DarkBlue = Color.FromArgb(32, 72, 130);
        public static readonly Color Red = Color.FromArgb(200, 55, 45);
        public static readonly Color Folder = Color.FromArgb(242, 180, 55);
        public static readonly Color FolderDark = Color.FromArgb(214, 146, 30);

        public static GraphicsPath Rounded(RectangleF r, float radius)
        {
            var p = new GraphicsPath();
            float d = Math.Min(radius * 2, Math.Min(r.Width, r.Height));
            if (d <= 0.5f) { p.AddRectangle(r); return p; }
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        private static Pen MakePen(Color c, float w) =>
            new Pen(c, w) { StartCap = LineCap.Round, EndCap = LineCap.Round, LineJoin = LineJoin.Round };

        private static void Magnifier(Graphics g, RectangleF r, Color ring, float w)
        {
            // r: the glass's bounding box; handle goes down-right.
            using (var glass = new SolidBrush(Color.FromArgb(200, 225, 240, 255))) g.FillEllipse(glass, r);
            using (var pen = MakePen(ring, w)) g.DrawEllipse(pen, r);
            float cx = r.X + r.Width / 2, cy = r.Y + r.Height / 2, rad = r.Width / 2;
            var a = new PointF(cx + rad * 0.72f, cy + rad * 0.72f);
            var b = new PointF(cx + rad * 1.55f, cy + rad * 1.55f);
            using (var pen = MakePen(ring, w * 1.6f)) g.DrawLine(pen, a, b);
        }

        public static void FolderShape(Graphics g, RectangleF r)
        {
            float tabW = r.Width * 0.42f, tabH = r.Height * 0.16f;
            using (var back = new SolidBrush(FolderDark))
            using (var tab = Rounded(new RectangleF(r.X, r.Y, tabW, tabH * 2), r.Width * 0.06f))
            {
                g.FillPath(back, tab);
            }
            using (var front = new SolidBrush(Folder))
            using (var body = Rounded(new RectangleF(r.X, r.Y + tabH, r.Width, r.Height - tabH), r.Width * 0.07f))
            {
                g.FillPath(front, body);
            }
        }

        public static void Logo(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            FolderShape(g, new RectangleF(r.X, r.Y + r.Height * 0.12f, r.Width * 0.82f, r.Height * 0.66f));
            float s = r.Width * 0.42f;
            Magnifier(g, new RectangleF(r.Right - s * 1.45f, r.Bottom - s * 1.6f, s, s), DarkBlue, Math.Max(2f, r.Width * 0.06f));
        }

        public static void Scan(Graphics g, RectangleF r, Color c)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float w = Math.Max(1.5f, r.Width * 0.065f);
            var page = new RectangleF(r.X + r.Width * 0.12f, r.Y + r.Height * 0.05f, r.Width * 0.58f, r.Height * 0.78f);
            using (var path = Rounded(page, r.Width * 0.06f))
            using (var pen = MakePen(c, w))
            {
                g.DrawPath(pen, path);
                for (int i = 0; i < 3; i++)
                {
                    float y = page.Y + page.Height * (0.25f + i * 0.17f);
                    g.DrawLine(pen, page.X + page.Width * 0.2f, y, page.X + page.Width * (i == 2 ? 0.45f : 0.75f), y);
                }
            }
            float s = r.Width * 0.38f;
            Magnifier(g, new RectangleF(r.X + r.Width * 0.45f, r.Y + r.Height * 0.42f, s, s), DarkBlue, w);
        }

        public static void Box(Graphics g, RectangleF r, Color c, bool check)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float w = Math.Max(1.5f, r.Width * 0.07f);
            var box = new RectangleF(r.X + r.Width * 0.14f, r.Y + r.Height * 0.14f, r.Width * 0.72f, r.Height * 0.72f);
            using (var path = Rounded(box, r.Width * 0.08f))
            using (var pen = MakePen(c, w))
            {
                g.DrawPath(pen, path);
                if (check)
                {
                    using (var tick = MakePen(c, w * 1.25f))
                        g.DrawLines(tick, new[]
                        {
                            new PointF(box.X + box.Width * 0.22f, box.Y + box.Height * 0.52f),
                            new PointF(box.X + box.Width * 0.43f, box.Y + box.Height * 0.73f),
                            new PointF(box.X + box.Width * 0.80f, box.Y + box.Height * 0.28f),
                        });
                }
            }
        }

        public static void Trash(Graphics g, RectangleF r, Color c)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float w = Math.Max(1.5f, r.Width * 0.065f);
            using (var pen = MakePen(c, w))
            {
                float top = r.Y + r.Height * 0.22f;
                g.DrawLine(pen, r.X + r.Width * 0.14f, top, r.X + r.Width * 0.86f, top);
                g.DrawLines(pen, new[]
                {
                    new PointF(r.X + r.Width * 0.38f, top), new PointF(r.X + r.Width * 0.40f, r.Y + r.Height * 0.10f),
                    new PointF(r.X + r.Width * 0.60f, r.Y + r.Height * 0.10f), new PointF(r.X + r.Width * 0.62f, top),
                });
                g.DrawLines(pen, new[]
                {
                    new PointF(r.X + r.Width * 0.22f, top), new PointF(r.X + r.Width * 0.28f, r.Y + r.Height * 0.90f),
                    new PointF(r.X + r.Width * 0.72f, r.Y + r.Height * 0.90f), new PointF(r.X + r.Width * 0.78f, top),
                });
                for (int i = 0; i < 3; i++)
                {
                    float x = r.X + r.Width * (0.39f + i * 0.11f);
                    g.DrawLine(pen, x, top + r.Height * 0.15f, x, r.Y + r.Height * 0.78f);
                }
            }
        }

        public static void Stop(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var box = new RectangleF(r.X + r.Width * 0.2f, r.Y + r.Height * 0.2f, r.Width * 0.6f, r.Height * 0.6f);
            using (var path = Rounded(box, r.Width * 0.1f))
            using (var b = new SolidBrush(Red))
                g.FillPath(b, path);
        }

        public static void Drop(Graphics g, RectangleF r, Color c)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float w = Math.Max(1.5f, r.Width * 0.06f);
            using (var pen = MakePen(c, w))
            {
                g.DrawLines(pen, new[]
                {
                    new PointF(r.X + r.Width * 0.1f, r.Y + r.Height * 0.55f), new PointF(r.X + r.Width * 0.1f, r.Y + r.Height * 0.9f),
                    new PointF(r.X + r.Width * 0.9f, r.Y + r.Height * 0.9f), new PointF(r.X + r.Width * 0.9f, r.Y + r.Height * 0.55f),
                });
                float cx = r.X + r.Width / 2;
                g.DrawLine(pen, cx, r.Y + r.Height * 0.08f, cx, r.Y + r.Height * 0.66f);
                g.DrawLines(pen, new[]
                {
                    new PointF(cx - r.Width * 0.18f, r.Y + r.Height * 0.48f), new PointF(cx, r.Y + r.Height * 0.66f),
                    new PointF(cx + r.Width * 0.18f, r.Y + r.Height * 0.48f),
                });
            }
        }
    }
}
