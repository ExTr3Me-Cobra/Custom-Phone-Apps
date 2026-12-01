using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Linq;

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

        /// <summary>The red / orange / green pie on the summary popups.</summary>
        public static void Pie(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float off = r.Width * 0.05f;
            var main = new RectangleF(r.X, r.Y + off, r.Width - off * 2, r.Height - off * 2);
            FillSlice(g, main, 90, 225, Color.FromArgb(232, 60, 50), Color.FromArgb(170, 20, 20));
            var orange = main; orange.Offset(off * 1.4f, -off * 0.6f);
            FillSlice(g, orange, 318, 52, Color.FromArgb(250, 200, 60), Color.FromArgb(220, 140, 20));
            var green = main; green.Offset(off * 1.6f, off * 0.6f);
            FillSlice(g, green, 2, 86, Color.FromArgb(90, 210, 70), Color.FromArgb(30, 150, 40));
        }

        private static void FillSlice(Graphics g, RectangleF r, float start, float sweep, Color light, Color dark)
        {
            using (var b = new LinearGradientBrush(r, light, dark, 45f)) g.FillPie(b, r.X, r.Y, r.Width, r.Height, start, sweep);
            using (var p = new Pen(Color.White, Math.Max(1f, r.Width * 0.012f))) g.DrawPie(p, r.X, r.Y, r.Width, r.Height, start, sweep);
        }

        public static void Check(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var pts = new[]
            {
                new PointF(r.X + r.Width * 0.08f, r.Y + r.Height * 0.55f),
                new PointF(r.X + r.Width * 0.38f, r.Y + r.Height * 0.85f),
                new PointF(r.X + r.Width * 0.92f, r.Y + r.Height * 0.12f),
            };
            using (var shadow = MakePen(Color.FromArgb(40, 0, 0, 0), r.Width * 0.2f))
            {
                var s = pts.Select(p => new PointF(p.X + r.Width * 0.03f, p.Y + r.Width * 0.05f)).ToArray();
                g.DrawLines(shadow, s);
            }
            using (var pen = MakePen(Color.FromArgb(110, 190, 40), r.Width * 0.17f)) g.DrawLines(pen, pts);
        }

        public static void Warn(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            using (var b = new SolidBrush(Color.FromArgb(240, 160, 30)))
                g.FillPolygon(b, new[] { new PointF(r.X + r.Width / 2, r.Y + r.Height * 0.05f), new PointF(r.Right, r.Bottom - r.Height * 0.08f), new PointF(r.X, r.Bottom - r.Height * 0.08f) });
            using (var pen = MakePen(Color.White, r.Width * 0.1f))
            {
                g.DrawLine(pen, r.X + r.Width / 2, r.Y + r.Height * 0.35f, r.X + r.Width / 2, r.Y + r.Height * 0.62f);
                g.DrawLine(pen, r.X + r.Width / 2, r.Y + r.Height * 0.76f, r.X + r.Width / 2, r.Y + r.Height * 0.77f);
            }
        }

        public static void FileShape(Graphics g, RectangleF r)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float w = r.Width * 0.7f, x = r.X + (r.Width - w) / 2, fold = w * 0.32f;
            var pts = new[]
            {
                new PointF(x, r.Y), new PointF(x + w - fold, r.Y), new PointF(x + w, r.Y + fold),
                new PointF(x + w, r.Bottom - 0.5f), new PointF(x, r.Bottom - 0.5f),
            };
            using (var b = new SolidBrush(Color.White)) g.FillPolygon(b, pts);
            using (var p = new Pen(Color.FromArgb(150, 150, 150), Math.Max(1f, r.Width * 0.06f))) g.DrawPolygon(p, pts);
            using (var p = new Pen(Color.FromArgb(150, 150, 150), Math.Max(1f, r.Width * 0.06f)))
                g.DrawLines(p, new[] { new PointF(x + w - fold, r.Y), new PointF(x + w - fold, r.Y + fold), new PointF(x + w, r.Y + fold) });
        }

        public static Bitmap Render(int size, Action<Graphics, RectangleF> draw)
        {
            var bmp = new Bitmap(size, size, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
            using (var g = Graphics.FromImage(bmp))
            {
                g.Clear(Color.Transparent);
                draw(g, new RectangleF(0.5f, 0.5f, size - 1, size - 1));
            }
            return bmp;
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
