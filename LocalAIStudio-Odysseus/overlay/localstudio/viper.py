"""Viper Vision's engine: the picture being edited, its history, and the saving.

How a picture is handled:
  * The browser sends ONE picture the user picked (or Demi opens one the user named). It is held
    in this process's memory only. Nothing is written to disk while editing.
  * The user's own file is never touched: every edit happens on the copy in memory, and a result
    leaves only as a download the user asks for (or, for Demi, a new file in Medusa's own
    downloads folder).
  * A picture that nobody has used for a while is dropped from memory.

The tools themselves are in viper_ops.py (ordinary edits) and viper_ai.py (the AI tools).
"""
from __future__ import annotations

import io
import os
import re
import secrets
import threading
import time

from PIL import Image, ImageOps

Image.MAX_IMAGE_PIXELS = 120_000_000        # a decompression bomb is refused before it is decoded

MAX_BYTES = 80 * 1024 * 1024                 # the file as picked
MAX_PIXELS = 50_000_000                      # width x height
HISTORY_BYTES = 700 * 1024 * 1024            # undo and redo together, per picture
MAX_STEPS = 40
MAX_SESSIONS = 3
IDLE_SECONDS = 60 * 60
FORMATS = {"JPEG": ("jpg", "image/jpeg"), "PNG": ("png", "image/png"), "WEBP": ("webp", "image/webp")}
OPEN_FORMATS = ("JPEG", "PNG", "WEBP", "GIF", "BMP", "MPO")

_lock = threading.RLock()
_sessions: dict[str, "Session"] = {}


class ViperError(Exception):
    """Something the user can be told in plain words."""


def _bytes(img: Image.Image) -> int:
    return img.width * img.height * len(img.getbands())


class Session:
    def __init__(self, img: Image.Image, name: str, source_format: str, exif: bytes | None, icc: bytes | None):
        self.id = secrets.token_urlsafe(16)
        self.name = name
        self.source_format = source_format
        self.exif = exif
        self.icc = icc
        self.original = img
        self.img = img
        self.version = 0
        self.undo: list[tuple[Image.Image, str]] = []     # (picture before the step, what the step was)
        self.redo: list[tuple[Image.Image, str]] = []
        self.cache: dict = {}                              # per-version working data (depth map, masks, previews)
        self.candidates: dict[str, dict] = {}              # AI results waiting for Keep or Discard
        self.used = time.time()
        self.lock = threading.RLock()

    # ---- history -------------------------------------------------------------------------------
    def _trim(self) -> None:
        while len(self.undo) > MAX_STEPS:
            self.undo.pop(0)
        total = sum(_bytes(i) for i, _ in self.undo) + sum(_bytes(i) for i, _ in self.redo)
        while total > HISTORY_BYTES and len(self.undo) > 1:
            total -= _bytes(self.undo.pop(0)[0])
        while total > HISTORY_BYTES and self.redo:
            total -= _bytes(self.redo.pop(0)[0])

    def commit(self, img: Image.Image, label: str) -> None:
        with self.lock:
            self.undo.append((self.img, label))
            self.redo.clear()
            self._set(img)
            self._trim()

    def _set(self, img: Image.Image) -> None:
        self.img = img
        self.version += 1
        self.cache.clear()
        self.candidates.clear()

    def step_back(self) -> str:
        with self.lock:
            if not self.undo:
                raise ViperError("Nothing to undo.")
            img, label = self.undo.pop()
            self.redo.append((self.img, label))
            self._set(img)
            return label

    def step_forward(self) -> str:
        with self.lock:
            if not self.redo:
                raise ViperError("Nothing to redo.")
            img, label = self.redo.pop()
            self.undo.append((self.img, label))
            self._set(img)
            return label

    def revert(self) -> None:
        with self.lock:
            if self.img is self.original:
                return
            self.commit(self.original, "Revert")

    def info(self) -> dict:
        with self.lock:
            return {
                "sid": self.id, "name": self.name, "w": self.img.width, "h": self.img.height, "v": self.version,
                "alpha": self.img.mode == "RGBA", "undo": len(self.undo), "redo": len(self.redo),
                "undo_label": self.undo[-1][1] if self.undo else "", "redo_label": self.redo[-1][1] if self.redo else "",
                "changed": self.img is not self.original,
                "candidates": [{"key": k, "label": c.get("label", k)} for k, c in self.candidates.items()],
            }


# ---- opening --------------------------------------------------------------------------------------

def _clean_name(name: str) -> str:
    name = os.path.basename(str(name or "").replace("\\", "/")).strip()
    name = re.sub(r"[\x00-\x1f<>:\"/\\|?*]", "_", name)[:120].strip(" .")
    return name or "picture"


def decode(data: bytes) -> tuple[Image.Image, str, bytes | None, bytes | None]:
    """The picture as RGB (or RGBA when it has see-through parts), turned upright."""
    if not data:
        raise ViperError("That file is empty.")
    if len(data) > MAX_BYTES:
        raise ViperError(f"That picture is larger than {MAX_BYTES // (1024 * 1024)} MB.")
    try:
        probe = Image.open(io.BytesIO(data))
        fmt = (probe.format or "").upper()
        if fmt not in OPEN_FORMATS:
            raise ViperError("That file is not a picture this editor can open. Pick a JPG, PNG, WebP, GIF or BMP.")
        if probe.width * probe.height > MAX_PIXELS:
            raise ViperError(f"That picture is too large to edit here ({probe.width} x {probe.height}). "
                             f"The limit is {MAX_PIXELS // 1_000_000} megapixels.")
        exif = probe.info.get("exif")
        icc = probe.info.get("icc_profile") if probe.mode in ("RGB", "RGBA") else None   # a CMYK or grey profile does not fit the RGB result
        try:
            probe.seek(0)                                   # an animation: its first frame
        except Exception:
            pass
        img = ImageOps.exif_transpose(probe) or probe
        img.load()
    except ViperError:
        raise
    except Image.DecompressionBombError:
        raise ViperError("That picture is too large to edit here.")
    except Exception:
        raise ViperError("That picture could not be opened. It may be damaged.")
    if img.mode.startswith("I;16") or img.mode in ("I", "F"):
        # 16-bit grey (scans, astronomy, depth maps): bring the range down to 8 bits, or it opens all white.
        import numpy as np
        a = np.asarray(img).astype(np.float64)
        top = 255.0 if a.max() <= 255 else 65535.0 if a.max() <= 65535 else float(a.max())
        if img.mode == "F" and a.max() <= 1.0:
            top = 1.0
        img = Image.fromarray(np.clip(a / top * 255.0 + 0.5, 0, 255).astype(np.uint8), "L")
    has_alpha = img.mode in ("RGBA", "LA", "PA") or "transparency" in img.info
    if has_alpha:
        img = img.convert("RGBA")
        if img.getextrema()[3][0] == 255:
            img = img.convert("RGB")                        # an alpha channel that is fully solid is dropped
    else:
        img = img.convert("RGB")
    if exif:
        try:                                                # the picture is upright now, so the tag must say so
            ex = Image.Exif()
            ex.load(exif)
            ex.pop(0x0112, None)
            exif = ex.tobytes()
        except Exception:
            exif = None
    return img, ("JPEG" if fmt == "MPO" else fmt), exif, icc


def open_picture(data: bytes, name: str) -> Session:
    img, fmt, exif, icc = decode(data)
    s = Session(img, _clean_name(name), fmt, exif, icc)
    with _lock:
        _sweep()
        while len(_sessions) >= MAX_SESSIONS:
            oldest = min(_sessions.values(), key=lambda x: x.used)
            _sessions.pop(oldest.id, None)
        _sessions[s.id] = s
    return s


def _sweep() -> None:
    now = time.time()
    for sid in [k for k, v in _sessions.items() if now - v.used > IDLE_SECONDS]:
        _sessions.pop(sid, None)


def get(sid: str) -> Session:
    with _lock:
        _sweep()
        s = _sessions.get(str(sid or ""))
        if not s:
            raise ViperError("That picture is no longer open. Add it again.")
        s.used = time.time()
        return s


def latest():
    """The picture used most recently, or None."""
    with _lock:
        _sweep()
        return max(_sessions.values(), key=lambda x: x.used) if _sessions else None


def close(sid: str) -> None:
    with _lock:
        _sessions.pop(str(sid or ""), None)


def close_all() -> None:
    with _lock:
        _sessions.clear()


# ---- showing and saving ----------------------------------------------------------------------------

def fit(img: Image.Image, max_side: int) -> Image.Image:
    if not max_side or max(img.size) <= max_side:
        return img
    k = max_side / max(img.size)
    return img.resize((max(1, round(img.width * k)), max(1, round(img.height * k))), Image.LANCZOS)


def preview_base(s: Session, max_side: int) -> Image.Image:
    """The current picture scaled down for the screen, kept until the picture changes."""
    with s.lock:
        key = ("base", int(max_side))
        if key not in s.cache:
            s.cache[key] = fit(s.img, max_side)
        return s.cache[key]


def encode_view(img: Image.Image) -> tuple[bytes, str]:
    """For the screen: quick, and keeps see-through parts."""
    out = io.BytesIO()
    if img.mode == "RGBA":
        img.save(out, "PNG", compress_level=1)
        return out.getvalue(), "image/png"
    img.convert("RGB").save(out, "JPEG", quality=92, subsampling=0)
    return out.getvalue(), "image/jpeg"


def default_format(s: Session) -> str:
    if s.img.mode == "RGBA":
        return "PNG"
    return s.source_format if s.source_format in FORMATS else ("PNG" if s.source_format in ("GIF", "BMP") else "JPEG")


def export_name(s: Session, fmt: str, suffix: str = "_edited") -> str:
    stem = os.path.splitext(s.name)[0] or "picture"
    return f"{stem}{suffix}.{FORMATS[fmt][0]}"


def export(s: Session, fmt: str = "", quality: int = 95, max_side: int = 0, keep_details: bool = True,
           background: str = "#ffffff") -> tuple[bytes, str, str]:
    """The finished picture as a file. Returns (bytes, file name, type)."""
    with s.lock:
        img = s.img
        exif, icc = (s.exif, s.icc) if keep_details else (None, None)
    fmt = str(fmt or "").upper().replace("JPG", "JPEG") or default_format(s)
    if fmt not in FORMATS:
        raise ViperError("Pick JPG, PNG or WebP.")
    try:
        quality = max(1, min(100, int(float(quality or 95))))
        max_side = max(0, int(float(max_side or 0)))
    except (TypeError, ValueError):
        quality, max_side = 95, 0
    img = fit(img, max_side)
    if fmt == "WEBP" and max(img.size) > 16383:
        raise ViperError("WebP cannot hold a picture with a side over 16,383 pixels. Pick JPG or PNG.")
    if fmt == "JPEG" and max(img.size) > 65535:
        raise ViperError("JPG cannot hold a picture with a side over 65,535 pixels. Pick PNG.")
    kw: dict = {}
    if fmt == "JPEG":
        if img.mode == "RGBA":                              # JPG has no see-through: put a plain colour behind
            from PIL import ImageColor
            try:
                colour = ImageColor.getrgb(background)[:3]
            except Exception:
                colour = (255, 255, 255)
            flat = Image.new("RGB", img.size, colour)
            flat.paste(img, mask=img.getchannel("A"))
            img = flat
        kw = {"quality": quality, "subsampling": 0 if quality >= 90 else 2, "optimize": True}
    elif fmt == "PNG":
        kw = {"compress_level": 6}
    else:
        kw = {"quality": quality, "method": 4, "lossless": quality >= 100}
    if exif:
        kw["exif"] = exif
    if icc:
        kw["icc_profile"] = icc
    out = io.BytesIO()
    try:
        img.save(out, fmt, **kw)
    except Exception:
        out = io.BytesIO()
        kw.pop("exif", None)
        kw.pop("icc_profile", None)
        try:
            img.save(out, fmt, **kw)
        except Exception as e:
            raise ViperError(f"The picture could not be saved as {FORMATS[fmt][0] if fmt in FORMATS else fmt} ({type(e).__name__}). Try another format.") from None
    return out.getvalue(), export_name(s, fmt), FORMATS[fmt][1]
