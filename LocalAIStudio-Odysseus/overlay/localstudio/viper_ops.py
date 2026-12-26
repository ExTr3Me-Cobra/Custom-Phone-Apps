"""Viper Vision's ordinary edits: adjust, rotate, flip, straighten, crop, perspective, overlays,
text, shapes and resize. Plain numpy and Pillow, no AI and no network.

Every position is a fraction of the picture (0..1), so the same step gives the same result on the
small copy used for the live view and on the full picture.

The adjust maths follows the phone app step for step (same constants, same order):
brightness, contrast, saturation, exposure, highlights and shadows, warmth and tint, sharpness,
vignette, with the see-through channel put back untouched at the end.
"""
from __future__ import annotations

import io
import math
import os

import numpy as np
from PIL import Image, ImageColor, ImageDraw, ImageFilter, ImageFont

ADJUST_KEYS = ("brightness", "exposure", "contrast", "highlights", "shadows", "saturation", "warmth", "tint",
               "sharpness", "vignette")
SHAPES = ("line", "arrow", "rect", "rect_outline", "oval", "oval_outline", "triangle", "triangle_outline",
          "star", "star_outline")


class OpError(Exception):
    """A step that cannot be done, in words the user can read."""


def _num(v, lo, hi, default=0.0) -> float:
    try:
        f = float(v)
    except (TypeError, ValueError):
        return default
    if f != f:
        return default
    return max(lo, min(hi, f))


def _frac(v, default=0.0) -> float:
    return _num(v, 0.0, 1.0, default)


def _colour(v, default=(0, 0, 0, 255)) -> tuple:
    try:
        c = ImageColor.getrgb(str(v))
        return (c[0], c[1], c[2], c[3] if len(c) > 3 else 255)
    except Exception:
        return default


# ---- adjust ----------------------------------------------------------------------------------------

def adjust_values(vals: dict) -> dict:
    out = {}
    for k in ADJUST_KEYS:
        v = _num((vals or {}).get(k, 0), -100, 100)
        if abs(v) >= 0.5:
            out[k] = v / 100.0
    return out


def adjust_array(rgb: np.ndarray, t: dict) -> np.ndarray:
    """rgb: float32 H x W x 3 in 0..1. t: slider values as -1..1. Returns the same shape, 0..1."""
    a = rgb
    if "brightness" in t:
        a = np.clip(a + t["brightness"] * 0.6, 0, 1)
    if "contrast" in t:
        a = np.clip((a - 0.5) * (1.0 + t["contrast"] * 0.8) + 0.5, 0, 1)
    if "saturation" in t:
        lum = a @ np.array([0.2125, 0.7154, 0.0721], np.float32)
        a = np.clip(lum[..., None] + (a - lum[..., None]) * (1.0 + t["saturation"]), 0, 1)
    if "exposure" in t:
        a = np.clip(a * (2.0 ** (t["exposure"] * 2.0)), 0, 1)
    if "highlights" in t or "shadows" in t:
        sh = max(1.0 + t.get("shadows", 0.0), 1e-4)
        hl = 1.0 + t.get("highlights", 0.0)
        hd = max(2.0 - hl, 1e-4)
        lum = a.sum(axis=2) * 0.3
        shadow = np.clip(np.power(lum, 1.0 / sh) - 0.76 * np.power(lum, 2.0 / sh) - lum, 0, 1)
        inv = np.clip(1.0 - lum, 0, 1)
        highlight = np.clip(1.0 - (np.power(inv, 1.0 / hd) - 0.8 * np.power(inv, 2.0 / hd)) - lum, -1, 0)
        gain = np.where(lum > 1e-6, (lum + shadow + highlight) / np.maximum(lum, 1e-6), 0.0)
        res = a * gain[..., None]
        cl = (lum - 0.5) * 1.5 + 0.5
        white = (cl ** 3) * (min(max(hl, 1.0), 2.0) - 1.0)
        res = res + (1.0 - res) * white[..., None]
        black = ((1.0 - cl) ** 3) * (1.0 - min(max(sh, 0.0), 1.0))
        res = res * (1.0 - black[..., None])
        a = np.clip(res, 0, 1)
    if "warmth" in t or "tint" in t:
        w = t.get("warmth", 0.0)
        temp = 0.798 * w if w > 0 else 0.8 * w
        tint = t.get("tint", 0.0)
        if tint:
            q = a @ np.array([0.114, -0.322, 0.311], np.float32)
            dq = np.clip(q + tint * 0.05226, -0.5226, 0.5226) - q
            a = a + dq[..., None] * np.array([1.0, -1.105, 1.702], np.float32)
        if temp:
            warm = np.array([0.93, 0.54, 0.0], np.float32)
            processed = np.where(a < 0.5, 2.0 * a * warm, 1.0 - 2.0 * (1.0 - a) * (1.0 - warm))
            a = a + (processed - a) * temp
        a = np.clip(a, 0, 1)
    if "sharpness" in t:
        s = t["sharpness"]
        p = np.pad(a, ((1, 1), (1, 1), (0, 0)), mode="edge")
        around = p[:-2, 1:-1] + p[2:, 1:-1] + p[1:-1, :-2] + p[1:-1, 2:]
        if s >= 0:
            a = a * (1.0 + 4.0 * s) - around * s
        else:
            # The phone passes a negative value straight to its sharpen filter, which stops being a
            # blur past a quarter of the way. Here the whole negative half is a growing soft blur.
            k = -s
            a = a * (1.0 - 0.8 * k) + (around / 4.0) * (0.8 * k)
        a = np.clip(a, 0, 1)
    if "vignette" in t:
        v = t["vignette"]
        h, w_ = a.shape[:2]
        start = 0.85 - 0.55 * abs(v)
        ys = (np.arange(h, dtype=np.float32) + 0.5) / h - 0.5
        xs = (np.arange(w_, dtype=np.float32) + 0.5) / w_ - 0.5
        d = np.sqrt(ys[:, None] ** 2 + xs[None, :] ** 2)
        u = np.clip((d - start) / 0.45, 0, 1)
        pct = (u * u * (3.0 - 2.0 * u))[..., None]
        a = a + ((0.0 if v > 0 else 1.0) - a) * pct
    return a.astype(np.float32, copy=False)


def adjust(img: Image.Image, vals: dict, mask: np.ndarray | None = None) -> Image.Image:
    """mask: optional H x W float 0..1; where it is 0 the picture is left as it was."""
    t = adjust_values(vals)
    if not t:
        return img
    alpha = img.getchannel("A") if img.mode == "RGBA" else None
    src = np.asarray(img.convert("RGB"), np.float32) / 255.0
    out = adjust_array(src, t)
    if mask is not None:
        m = np.clip(mask.astype(np.float32), 0, 1)[..., None]
        out = src + (out - src) * m
    res = Image.fromarray((out * 255.0 + 0.5).astype(np.uint8), "RGB")
    if alpha is not None:
        res.putalpha(alpha)
    return res


# ---- turning and cropping --------------------------------------------------------------------------

def rotate_quarter(img: Image.Image, turns: int) -> Image.Image:
    turns = int(turns) % 4
    if turns == 1:
        return img.transpose(Image.ROTATE_270)          # clockwise
    if turns == 2:
        return img.transpose(Image.ROTATE_180)
    if turns == 3:
        return img.transpose(Image.ROTATE_90)
    return img


def flip(img: Image.Image, axis: str) -> Image.Image:
    return img.transpose(Image.FLIP_TOP_BOTTOM if str(axis).lower().startswith("v") else Image.FLIP_LEFT_RIGHT)


def cover_scale(w: float, h: float, angle_deg: float) -> float:
    """How far a turned picture must be enlarged so its own frame shows no empty corner."""
    a = math.radians(abs(angle_deg))
    return math.cos(a) + max(w / h, h / w) * math.sin(a)


def crop(img: Image.Image, box=None, angle: float = 0.0) -> Image.Image:
    """Straighten by angle (degrees, clockwise, -45..45), then keep box = [left, top, right, bottom]
    as fractions of what is left in view."""
    angle = _num(angle, -45, 45)
    W, H = img.size
    if abs(angle) >= 0.05:
        s = cover_scale(W, H, angle)
        turned = img.rotate(-angle, resample=Image.BICUBIC, expand=False)
        vw, vh = W / s, H / s
        x0, y0 = (W - vw) / 2.0, (H - vh) / 2.0
    else:
        turned, vw, vh, x0, y0 = img, float(W), float(H), 0.0, 0.0
    l, t, r, b = (0.0, 0.0, 1.0, 1.0)
    if box:
        try:
            l, t, r, b = (_frac(box[0]), _frac(box[1]), _frac(box[2], 1.0), _frac(box[3], 1.0))
        except (IndexError, TypeError):
            raise OpError("The crop frame is not valid.")
    if r - l < 0.005 or b - t < 0.005:
        raise OpError("The crop frame is too small.")
    px0 = int(round(x0 + l * vw))
    py0 = int(round(y0 + t * vh))
    px1 = int(round(x0 + r * vw))
    py1 = int(round(y0 + b * vh))
    px0, py0 = max(0, min(W - 1, px0)), max(0, min(H - 1, py0))
    px1, py1 = max(px0 + 1, min(W, px1)), max(py0 + 1, min(H, py1))
    if (px0, py0, px1, py1) == (0, 0, W, H) and turned is img:
        return img
    return turned.crop((px0, py0, px1, py1))


def _perspective_coeffs(dst, src):
    """Coefficients for Image.transform: for each output point (dst), where to read in the input (src)."""
    A, B = [], []
    for (x, y), (u, v) in zip(dst, src):
        A.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        A.append([0, 0, 0, x, y, 1, -v * x, -v * y])
        B += [u, v]
    return np.linalg.solve(np.array(A, np.float64), np.array(B, np.float64)).tolist()


def perspective(img: Image.Image, quad) -> Image.Image:
    """quad: four corners as fractions, in order top-left, top-right, bottom-right, bottom-left.
    The result is as wide as the shorter of the top and bottom edges and as tall as the shorter side."""
    try:
        pts = [(_frac(p[0]) * img.width, _frac(p[1]) * img.height) for p in quad]
        if len(pts) != 4:
            raise ValueError
    except Exception:
        raise OpError("Four corners are needed.")
    d = lambda a, b: math.hypot(a[0] - b[0], a[1] - b[1])
    tl, tr, br, bl = pts
    w = int(round(min(d(tl, tr), d(bl, br))))
    h = int(round(min(d(tl, bl), d(tr, br))))
    if w < 8 or h < 8:
        raise OpError("Those corners are too close together.")
    area = 0.0
    for i in range(4):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % 4]
        area += x1 * y2 - x2 * y1
    if abs(area) < 16:
        raise OpError("Those corners do not make a shape.")
    try:
        co = _perspective_coeffs([(0, 0), (w, 0), (w, h), (0, h)], pts)
    except np.linalg.LinAlgError:
        raise OpError("Those corners do not make a shape.")
    return img.transform((w, h), Image.PERSPECTIVE, co, resample=Image.BICUBIC)


def resize(img: Image.Image, width=0, height=0, max_side=0, scale=0) -> Image.Image:
    W, H = img.size
    if scale:
        k = _num(scale, 0.01, 8.0, 1.0)
        nw, nh = W * k, H * k
    elif max_side:
        k = _num(max_side, 8, 16000, max(W, H)) / max(W, H)
        nw, nh = W * k, H * k
    elif width and height:
        nw, nh = _num(width, 1, 16000, W), _num(height, 1, 16000, H)
    elif width:
        nw = _num(width, 1, 16000, W)
        nh = nw * H / W
    elif height:
        nh = _num(height, 1, 16000, H)
        nw = nh * W / H
    else:
        return img
    nw, nh = max(1, int(round(nw))), max(1, int(round(nh)))
    if nw * nh > 100_000_000:
        raise OpError("That size is too large.")
    if (nw, nh) == (W, H):
        return img
    return img.resize((nw, nh), Image.LANCZOS)


# ---- putting things on top ------------------------------------------------------------------------

def overlay(img: Image.Image, layer: Image.Image) -> Image.Image:
    """A see-through layer (the drawing, or the text and layers) laid over the whole picture."""
    layer = layer.convert("RGBA")
    if layer.size != img.size:
        layer = layer.resize(img.size, Image.LANCZOS)
    if img.mode == "RGBA":
        return Image.alpha_composite(img, layer)
    base = img.convert("RGB").copy()
    base.paste(layer, mask=layer.getchannel("A"))
    return base


def overlay_bytes(img: Image.Image, data: bytes) -> Image.Image:
    try:
        layer = Image.open(io.BytesIO(data))
        if (layer.format or "").upper() != "PNG" or layer.width * layer.height > 120_000_000:
            raise ValueError
        layer.load()
    except Exception:
        raise OpError("The drawing could not be read.")
    return overlay(img, layer)


_FONT_FILES = {
    "sans": ("segoeui.ttf", "arial.ttf", "DejaVuSans.ttf", "LiberationSans-Regular.ttf"),
    "sans-bold": ("segoeuib.ttf", "arialbd.ttf", "DejaVuSans-Bold.ttf", "LiberationSans-Bold.ttf"),
    "serif": ("georgia.ttf", "times.ttf", "DejaVuSerif.ttf", "LiberationSerif-Regular.ttf"),
    "serif-bold": ("georgiab.ttf", "timesbd.ttf", "DejaVuSerif-Bold.ttf", "LiberationSerif-Bold.ttf"),
    "mono": ("consola.ttf", "cour.ttf", "DejaVuSansMono.ttf", "LiberationMono-Regular.ttf"),
    "mono-bold": ("consolab.ttf", "courbd.ttf", "DejaVuSansMono-Bold.ttf", "LiberationMono-Bold.ttf"),
}


def _font(kind: str, bold: bool, px: int):
    names = _FONT_FILES.get((kind if kind in ("sans", "serif", "mono") else "sans") + ("-bold" if bold else ""))
    folders = [os.path.join(os.environ.get("WINDIR", r"C:\Windows"), "Fonts"), "/usr/share/fonts/truetype/dejavu",
               "/usr/share/fonts/truetype/liberation", ""]
    for n in names:
        for f in folders:
            try:
                return ImageFont.truetype(os.path.join(f, n) if f else n, px)
            except Exception:
                continue
    try:
        return ImageFont.load_default(px)
    except Exception:
        return ImageFont.load_default()


def _wrap(draw, text: str, font, max_w: float) -> list[str]:
    lines = []
    for para in str(text).replace("\r", "").split("\n"):
        words, cur = para.split(" "), ""
        for wd in words:
            trial = (cur + " " + wd) if cur else wd
            if cur and draw.textlength(trial, font=font) > max_w:
                lines.append(cur)
                cur = wd
            else:
                cur = trial
        lines.append(cur)
    return lines[:200]


def text(img: Image.Image, p: dict) -> Image.Image:
    """Write text on the picture. x, y: where its centre goes (fractions). size: letter height as a
    fraction of the picture's shorter side."""
    content = str(p.get("text") or "").strip()[:2000]
    if not content:
        raise OpError("There is no text to add.")
    W, H = img.size
    short = min(W, H)
    px = max(6, int(round(_num(p.get("size", 0.06), 0.005, 0.8, 0.06) * short)))
    font = _font(str(p.get("font") or "sans").lower(), bool(p.get("bold")), px)
    fill = _colour(p.get("color") or p.get("colour") or "#ffffff", (255, 255, 255, 255))
    outline = _colour(p.get("outline"), None) if p.get("outline") else None
    ow = max(1, int(round(px * _num(p.get("outline_width", 0.06), 0.0, 0.5, 0.06)))) if outline else 0
    bg = _colour(p.get("background"), None) if p.get("background") else None
    align = str(p.get("align") or "center").lower()
    align = align if align in ("left", "center", "right") else "center"
    probe = ImageDraw.Draw(Image.new("RGBA", (4, 4)))
    lines = _wrap(probe, content, font, W * 0.94)
    body = "\n".join(lines)
    spacing = int(px * 0.2)
    box = probe.multiline_textbbox((0, 0), body, font=font, spacing=spacing, align=align, stroke_width=ow)
    box = (math.floor(box[0]), math.floor(box[1]), math.ceil(box[2]), math.ceil(box[3]))
    tw, th = box[2] - box[0], box[3] - box[1]
    pad_x, pad_y = (int(px * 0.4), int(px * 0.3)) if bg else (ow + 2, ow + 2)
    shadow = bool(p.get("shadow"))
    extra = int(px * 0.3) if shadow else 0
    lw, lh = tw + 2 * pad_x + 2 * extra, th + 2 * pad_y + 2 * extra
    layer = Image.new("RGBA", (max(1, lw), max(1, lh)), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    if bg:
        d.rounded_rectangle((extra, extra, lw - extra - 1, lh - extra - 1), radius=int(px * 0.2), fill=bg)
    origin = (extra + pad_x - box[0], extra + pad_y - box[1])
    if shadow:
        sh = Image.new("RGBA", layer.size, (0, 0, 0, 0))
        ImageDraw.Draw(sh).multiline_text((origin[0], origin[1] + max(1, px // 14)), body, font=font, fill=(0, 0, 0, 200),
                                          spacing=spacing, align=align, stroke_width=ow, stroke_fill=(0, 0, 0, 200))
        layer = Image.alpha_composite(sh.filter(ImageFilter.GaussianBlur(max(1.0, px / 10.0))), layer)
        d = ImageDraw.Draw(layer)
    d.multiline_text(origin, body, font=font, fill=fill, spacing=spacing, align=align,
                     stroke_width=ow, stroke_fill=outline or fill)
    opacity = _num(p.get("opacity", 1), 0, 1, 1.0)
    if opacity < 1:
        layer.putalpha(layer.getchannel("A").point(lambda v: int(v * opacity)))
    rot = _num(p.get("rotation", 0), -360, 360)
    if rot:
        layer = layer.rotate(-rot, resample=Image.BICUBIC, expand=True)
    cx, cy = _frac(p.get("x", 0.5), 0.5) * W, _frac(p.get("y", 0.5), 0.5) * H
    full = Image.new("RGBA", img.size, (0, 0, 0, 0))
    full.paste(layer, (int(round(cx - layer.width / 2)), int(round(cy - layer.height / 2))))   # clips at the edges
    return overlay(img, full)


def shape(img: Image.Image, p: dict) -> Image.Image:
    """Draw one shape. Positions are fractions: a line or arrow goes from (x1, y1) to (x2, y2); the
    others fill the box (x1, y1)-(x2, y2). width: line thickness as a fraction of the shorter side."""
    kind = str(p.get("kind") or "rect").lower().replace(" ", "_")
    if kind not in SHAPES:
        raise OpError("Shapes: " + ", ".join(SHAPES) + ".")
    W, H = img.size
    short = min(W, H)
    ss = 2 if W * H <= 16_000_000 else 1                # drawn larger, then scaled down: smooth edges
    col = _colour(p.get("color") or p.get("colour") or "#ff3b30", (255, 59, 48, 255))
    opacity = _num(p.get("opacity", 1), 0, 1, 1.0)
    lw = max(1, int(round(_num(p.get("width", 0.012), 0.001, 0.2, 0.012) * short * ss)))
    x1, y1 = _frac(p.get("x1", 0.25), 0.25) * W * ss, _frac(p.get("y1", 0.25), 0.25) * H * ss
    x2, y2 = _frac(p.get("x2", 0.75), 0.75) * W * ss, _frac(p.get("y2", 0.75), 0.75) * H * ss
    layer = Image.new("RGBA", (W * ss, H * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    if kind in ("line", "arrow"):
        d.line((x1, y1, x2, y2), fill=col, width=lw)
        r = lw / 2.0
        for (cx, cy) in ((x1, y1),) + (() if kind == "arrow" else ((x2, y2),)):
            d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=col)
        if kind == "arrow":
            ang = math.atan2(y2 - y1, x2 - x1)
            head = max(lw * 3.0, 6.0)
            tip = (x2 + math.cos(ang) * head * 0.5, y2 + math.sin(ang) * head * 0.5)
            pts = [tip]
            for da in (math.radians(150), -math.radians(150)):
                pts.append((tip[0] + math.cos(ang + da) * head * 1.6, tip[1] + math.sin(ang + da) * head * 1.6))
            d.polygon(pts, fill=col)
    else:
        l, r_ = sorted((x1, x2))
        t, b = sorted((y1, y2))
        if r_ - l < 2 or b - t < 2:
            raise OpError("That shape is too small.")
        filled = not kind.endswith("_outline")
        base = kind.replace("_outline", "")
        kw = {"fill": col} if filled else {"outline": col, "width": lw}
        if base == "rect":
            radius = _num(p.get("radius", 0), 0, 0.5) * min(r_ - l, b - t)
            d.rounded_rectangle((l, t, r_, b), radius=radius, **kw)
        elif base == "oval":
            d.ellipse((l, t, r_, b), **kw)
        else:
            cx, cy, rx, ry = (l + r_) / 2, (t + b) / 2, (r_ - l) / 2, (b - t) / 2
            if base == "triangle":
                pts = [(cx, t), (r_, b), (l, b)]
            else:
                pts = []
                for i in range(10):
                    rad = 1.0 if i % 2 == 0 else 0.5
                    a = -math.pi / 2 + i * math.pi / 5
                    pts.append((cx + math.cos(a) * rx * rad, cy + math.sin(a) * ry * rad))
            if filled:
                d.polygon(pts, fill=col)
            else:
                d.line(pts + [pts[0], pts[1]], fill=col, width=lw, joint="curve")
    if ss > 1:
        layer = layer.resize((W, H), Image.LANCZOS)
    if opacity < 1:
        layer.putalpha(layer.getchannel("A").point(lambda v: int(v * opacity)))
    return overlay(img, layer)


# ---- the list of steps -----------------------------------------------------------------------------

LABELS = {"adjust": "Adjust", "rotate": "Rotate", "flip": "Flip", "crop": "Crop", "perspective": "Fix perspective",
          "resize": "Resize", "text": "Text", "shape": "Shape", "overlay": "Drawing"}


def run(img: Image.Image, op: dict, blobs: dict | None = None) -> Image.Image:
    """One ordinary step. blobs: files that came with the request (the drawing layer)."""
    name = str((op or {}).get("op") or "")
    if name == "adjust":
        return adjust(img, op.get("values") or op)
    if name == "rotate":
        return rotate_quarter(img, {"left": 3, "right": 1}.get(str(op.get("direction") or "").lower(), op.get("turns", 1)))
    if name == "flip":
        return flip(img, op.get("axis") or "h")
    if name == "crop":
        return crop(img, op.get("box"), op.get("angle", 0))
    if name == "perspective":
        return perspective(img, op.get("quad"))
    if name == "resize":
        return resize(img, op.get("width", 0), op.get("height", 0), op.get("max_side", 0), op.get("scale", 0))
    if name == "text":
        return text(img, op)
    if name == "shape":
        return shape(img, op)
    if name == "overlay":
        data = (blobs or {}).get(str(op.get("blob") or "overlay"))
        if not data:
            raise OpError("The drawing did not arrive.")
        return overlay_bytes(img, data)
    raise OpError(f"Unknown step: {name or '(none)'}.")
