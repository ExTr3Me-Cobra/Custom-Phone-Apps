"""Viper Vision's AI tools, as Medusa sees them: which models a tool needs, what it remembers
about the open picture, and what it sends to the helper process that runs the models.

The helper (viper_worker.py) is started on first use and stopped when Viper Vision closes, or
when a running tool is cancelled. Stopping it is what frees the graphics card's memory.
"""
from __future__ import annotations

import logging
import math
import os
import pickle
import queue
import struct
import subprocess
import sys
import collections
import threading
import time
from pathlib import Path

import numpy as np
from PIL import Image

from . import viper, viper_models, viper_ops
from . import viper_room

logger = logging.getLogger("localstudio.viper")
HERE = Path(__file__).resolve().parent
PREVIEW = 2048          # the copy the models look at
LIVE = 1080             # the copy the live view is made from
ViperError = viper.ViperError

overview_models = viper_models.overview
delete = viper_models.delete
find_on_pc = viper_models.find_on_pc


def download(ids, report):
    return viper_models.download(ids, report)


# ---- the helper process ------------------------------------------------------------------------------------

class _Crashed(Exception):
    pass


CRASHED = ("The editor's AI helper crashed on this step, twice (the second time on the processor). This is a fault in the "
           "editor, not a missing model, and a smaller or larger picture will not help: do not retry this step and do not "
           "resize the picture. Tell the user this tool failed and that the diagnostic log has the details.")


class _Worker:
    def __init__(self):
        self.proc = None
        self.lock = threading.Lock()
        self.frames: queue.Queue = queue.Queue()
        self.status: dict = {}
        self.use = None                 # the models of the tool in use; the helper lets go of the others
        self.errs = collections.deque(maxlen=30)      # the helper's last error lines, for the diagnostic log
        # Models that run on the processor: those in use when the helper crashed, and, from the start, the
        # ones the graphics-card runtime is known to crash on (seen on an RTX 2070: access violation).
        self.shaky: set = {"finder", "scunet_gan", "scunet_psnr"} if os.name == "nt" else set()

    def _paths(self) -> dict:
        # A model's id leads to the larger file where that one is on this PC.
        return {m: str(viper_models.path(viper_models.real(m))) for m in viper_models._M if viper_models.usable(m)}

    def _start(self) -> None:
        env = dict(os.environ)
        gpu = Path(sys.prefix).parent / "viper-gpu"
        if gpu.is_dir():
            env["MEDUSA_VIPER_GPU_DIR"] = str(gpu)
        kw = {}
        if os.name == "nt":
            kw["creationflags"] = 0x08000000 | 0x00004000        # no console window; below-normal priority, so the
            #                                                      processor's cores are not pushed hard by it
        self.proc = subprocess.Popen([sys.executable, str(HERE / "viper_worker.py")], stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env, **kw)
        self.frames = queue.Queue()
        self.errs = collections.deque(maxlen=30)
        threading.Thread(target=self._pump, args=(self.proc, self.frames), daemon=True).start()
        threading.Thread(target=self._listen, args=(self.proc, self.errs), daemon=True).start()

    @staticmethod
    def _listen(proc, errs) -> None:
        """Keep the helper's last error lines (in memory), so a crash can be explained in the diagnostic log."""
        try:
            for line in proc.stderr:
                errs.append(line.decode("utf-8", "replace").rstrip()[:300])
        except Exception:
            pass

    @staticmethod
    def _pump(proc, frames) -> None:
        try:
            while True:
                head = proc.stdout.read(8)
                if len(head) < 8:
                    break
                (n,) = struct.unpack("<Q", head)
                data = proc.stdout.read(n)
                if len(data) < n:
                    break
                frames.put(pickle.loads(data))
        except Exception:
            pass
        frames.put(None)

    def alive(self) -> bool:
        return self.proc is not None and self.proc.poll() is None

    def stop(self) -> None:
        p, self.proc = self.proc, None
        if p is not None:
            try:
                p.kill()
            except Exception:
                pass

    def call(self, fn: str, *args, report=None, **kw):
        """Run one job in the helper. If the helper crashes (graphics-card trouble, most often), the job is
        tried once more with this tool's models on the processor, where they stay from then on."""
        try:
            return self._call(fn, *args, report=report, **kw)
        except _Crashed:
            used = set(self.use or viper_models._M) - set(viper_room.PINNED)
            if used <= self.shaky:
                raise ViperError(CRASHED)
            self.shaky |= used
            logger.warning("Viper Vision: after the crash, %s now run on the processor. Trying %s again.", ", ".join(sorted(used)), fn)
            try:
                return self._call(fn, *args, report=report, **kw)
            except _Crashed:
                raise ViperError(CRASHED)

    def _call(self, fn: str, *args, report=None, **kw):
        with self.lock:
            if not self.alive():
                self._start()
            data = pickle.dumps({"fn": fn, "args": list(args), "kw": kw, "paths": self._paths(), "use": viper_room.keep_set(self.use, self.status), "cpu": sorted(set(viper_room.on_processor()) | self.shaky)}, protocol=pickle.HIGHEST_PROTOCOL)
            try:
                self.proc.stdin.write(struct.pack("<Q", len(data)))
                self.proc.stdin.write(data)
                self.proc.stdin.flush()
            except Exception:
                self.stop()
                raise ViperError("The AI helper stopped. Try that again.")
            frames = self.frames
            while True:
                try:
                    frame = frames.get(timeout=0.25)
                except queue.Empty:
                    if report:
                        try:
                            report(None, None)                    # lets Cancel through
                        except BaseException:
                            self.stop()
                            raise
                    continue
                if frame is None:
                    code = None
                    try:
                        code = self.proc.wait(timeout=3) if self.proc is not None else None
                    except Exception:
                        pass
                    time.sleep(0.2)                               # let the last error lines arrive
                    logger.error("Viper Vision helper crashed during %s (models in use: %s; exit code %s). Its last lines: %s",
                                 fn, ", ".join(self.use or ["all"]), hex(code & 0xFFFFFFFF) if isinstance(code, int) else code,
                                 " | ".join(list(self.errs)[-12:]) or "(none)")
                    self.stop()
                    raise _Crashed()
                if frame[0] == "progress":
                    if report:
                        try:
                            report(frame[1], frame[2])
                        except BaseException:
                            self.stop()
                            raise
                    continue
                if frame[0] == "ok":
                    self.status = frame[2]
                    return frame[1]
                if frame[2]:
                    raise ViperError(frame[1])
                logger.error("Viper Vision helper: %s failed: %s", fn, frame[1])
                raise ViperError(f"That did not work ({frame[1][:160]}).")


_worker = _Worker()


def unload() -> None:
    """Viper Vision closed: stop the helper, which frees the models' memory."""
    _worker.stop()


def warm(tool: str, ids=None) -> None:
    """Load a tool's models ahead of use, so its first run does not wait for them."""
    want = [m for m in (ids or _all_models(tool)) if viper_models.usable(m) and m != "yunet"]
    if tool in viper_models.TOOLS:
        _focus(tool, next((m for m in want if m in (viper_models.TOOLS[tool].get("choices") or [])), ""))
    if want:
        try:
            _worker.call("warm", want)
        except ViperError:
            pass


def _all_models(tool: str) -> list[str]:
    t = viper_models.TOOLS.get(tool) or {}
    return list(t.get("needs") or []) + list(t.get("extra") or []) + ([viper_models.first_choice(tool)] if t.get("choices") else [])


def _focus(tool: str, choice: str = "") -> None:
    t = viper_models.TOOLS.get(tool) or {}
    ids = list(t.get("needs") or []) + list(t.get("extra") or [])
    if choice:
        ids.append(choice)
    if tool == "portrait":
        ids.append("u2netp")
    _worker.use = ids


def overview() -> dict:
    o = overview_models()
    o["engine"] = dict(_worker.status) if _worker.alive() else {}
    o["running"] = _worker.alive()
    return o


def _need(ids) -> None:
    gone = viper_models.missing(ids)
    if gone:
        raise ViperError("Download first: " + ", ".join(viper_models.name(m) for m in gone) + ".")


# ---- pictures as arrays --------------------------------------------------------------------------------------

def _split(img: Image.Image):
    rgb = np.ascontiguousarray(np.asarray(img.convert("RGB")))
    alpha = np.ascontiguousarray(np.asarray(img.getchannel("A"))) if img.mode == "RGBA" else None
    return rgb, alpha


def _join(rgb: np.ndarray, alpha: np.ndarray | None) -> Image.Image:
    img = Image.fromarray(rgb, "RGB")
    if alpha is not None and int(alpha.min()) < 255:
        if alpha.shape[:2] != rgb.shape[:2]:
            alpha = np.asarray(Image.fromarray(alpha).resize((rgb.shape[1], rgb.shape[0]), Image.BILINEAR))
        img.putalpha(Image.fromarray(alpha, "L"))
    return img


def _store(s: viper.Session) -> dict:
    return s.cache.setdefault("ai", {})


def _preview(s: viper.Session) -> np.ndarray:
    st = _store(s)
    if "preview" not in st:
        st["preview"] = _split(viper.fit(s.img, PREVIEW))[0]
    return st["preview"]


def _small(s: viper.Session, max_side: int):
    """The copy for the live view, and its see-through channel."""
    return _split(viper.preview_base(s, min(max_side or LIVE, LIVE)))


def _resize_mask(m: np.ndarray, w: int, h: int) -> np.ndarray:
    if m.shape[1] == w and m.shape[0] == h:
        return m
    return np.asarray(Image.fromarray(m).resize((w, h), Image.BILINEAR))


def _f(v, lo=0.0, hi=1.0, default=0.0) -> float:
    try:
        x = float(v)
    except (TypeError, ValueError):
        return default
    return default if x != x else max(lo, min(hi, x))


def _strokes(raw, radius_key="radius") -> list[dict]:
    out = []
    for st in (raw or [])[:400]:
        if not isinstance(st, dict):
            continue
        pts = []
        for p in (st.get("points") or [])[:4000]:
            try:
                pts.append([_f(p[0]), _f(p[1])])
            except (TypeError, IndexError):
                continue
        if pts:
            out.append({"points": pts, "radius": _f(st.get(radius_key), 0.0005, 0.5, 0.01), "exclude": bool(st.get("exclude")),
                        "closed": bool(st.get("closed"))})
    return out


# ---- one-tap tools --------------------------------------------------------------------------------------------

def run(s: viper.Session, tool: str, model: str, params: dict, report) -> tuple[Image.Image, str]:
    t = viper_models.TOOLS.get(tool)
    if not t or tool not in ("bg", "faces", "denoise", "deblur", "jpeg", "lowlight", "exposure", "upscale", "redeye"):
        raise ViperError("That tool is not known.")
    choices = t.get("choices") or []
    mid = model if model in choices else viper_models.first_choice(tool)
    _need(viper_models.tool_models(tool, mid))
    _focus(tool, mid)
    with s.lock:
        img = s.img
    rgb, alpha = _split(img)
    label = t["label"]
    if mid:
        label += " · " + viper_models.CHOICE_LABELS[mid].split(" (")[0]
    report(0.0, "Loading the model")
    if tool == "bg":
        m = _worker.call("matte", rgb, mid, report=report)
        if alpha is not None:
            m = np.rint(m.astype(np.float32) * alpha.astype(np.float32) / 255.0).astype(np.uint8)
        if int(m.max()) < 128:
            raise ViperError("No subject was found to keep.")
        return _join(rgb, m), label
    if tool == "faces":
        out, n = _worker.call("restore_faces", rgb, mid, report=report)
        if not n:
            raise ViperError("No faces were found in this picture.")
        return _join(out, alpha), label
    if tool == "redeye":
        faces = _worker.call("faces", _preview(s), False, report=report)
        if not faces:
            raise ViperError("No faces were found in this picture.")
        out, fixed = _worker.call("red_eye", rgb, faces, report=report)
        if not fixed:
            raise ViperError("No red eyes were found.")
        return _join(out, alpha), label
    if tool == "upscale":
        scale = 2 if mid == "esrgan2" else 4
        W, H = img.size
        limit = max(64, int(max(W, H) * min(1.0, math.sqrt(48_000_000 / (W * H * scale * scale)))))
        if max(W, H) > limit:
            rgb = _split(viper.fit(img.convert("RGB"), limit))[0]
    report(0.0, "Working")
    out = _worker.call("enhance", rgb, mid, report=report)
    if alpha is not None and out.shape[:2] != alpha.shape[:2]:
        alpha = _resize_mask(alpha, out.shape[1], out.shape[0])
    return _join(out, alpha), label


# ---- tools with their own controls ----------------------------------------------------------------------------

STUDIO = ("cutout", "blemish", "portrait", "selective", "removetext", "relight", "face")


def prepare(s: viper.Session, tool: str, report) -> dict:
    if tool not in STUDIO:
        raise ViperError("That tool is not known.")
    _need(viper_models.TOOLS[tool].get("needs") or [])
    _focus(tool)
    st = _store(s)
    prev = _preview(s)
    if tool in ("cutout", "selective"):
        if "sam" not in st:
            report(0.2, "Looking at the picture")
            st["sam"] = _worker.call("sam_encode", prev, report=report)
        if tool == "selective":
            st.setdefault("objects", [])
        return {"ready": True, "alpha": s.img.mode == "RGBA", "can_refine": viper_models.usable("birefnet")}
    if tool == "blemish":
        st.pop("blemish_sel", None)
        _worker.call("warm", ["lama"], report=report)
        return {"ready": True, "auto_borders": not viper_models.missing(["sam_enc", "sam_dec"])}
    if tool == "removetext":
        st["picks"] = []
        _worker.call("warm", ["ocr", "lama"], report=report)
        return {"ready": True}
    if tool in ("portrait", "relight") and "depth" not in st:
        report(0.2, "Reading the depth of the picture")
        st["depth"] = _worker.call("depth", prev, report=report)
    if tool == "portrait":
        if st.get("no_subject"):
            mid = float(st["depth"][st["depth"].shape[0] // 2, st["depth"].shape[1] // 2])
            return {"ready": True, "has_subject": False, "focus_depth": mid, "focus": [0.5, 0.5]}
        if st.get("matte") is None:
            report(0.6, "Finding the subject")
            st["matte"] = _worker.call("matte", prev, "birefnet" if viper_models.usable("birefnet") else "u2netp", report=report)
        depth, matte = st["depth"], st["matte"]
        sel_small = _resize_mask(matte, depth.shape[1], depth.shape[0])
        has = float((matte >= 128).mean()) >= 0.005
        subject_depth = centre = None
        if has and int((sel_small >= 128).sum()) >= 8:
            ys, xs = np.nonzero(sel_small >= 128)
            subject_depth = float(np.median(depth[sel_small >= 128]))
            centre = [float((xs.mean() + 0.5) / depth.shape[1]), float((ys.mean() + 0.5) / depth.shape[0])]
        if not has:
            st["matte"] = None
            st["no_subject"] = True
        st["subject_depth"], st["subject_centre"] = subject_depth, centre
        mid = float(depth[depth.shape[0] // 2, depth.shape[1] // 2])
        return {"ready": True, "has_subject": subject_depth is not None,
                "focus_depth": subject_depth if subject_depth is not None else mid, "focus": centre or [0.5, 0.5]}
    if tool in ("relight", "face"):
        if "faces" not in st:
            if not viper_models.missing(["yunet", "bisenet"]):
                report(0.7, "Finding faces")
                st["faces"] = _worker.call("faces", prev, True, report=report)
            else:
                st["faces"] = []
        if tool == "face":
            if not st["faces"]:
                raise ViperError("No faces were found in this picture.")
            return {"ready": True, "faces": [f["box"] for f in st["faces"]]}
        if "relight" not in st:
            report(0.85, "Working out how the picture is lit")
            st["relight"] = _worker.call("relight_prepare", prev, st["depth"], report=report)
        return {"ready": True, "has_faces": bool(st["faces"])}
    return {"ready": True}


def _ready(s: viper.Session, tool: str, *keys) -> dict:
    st = _store(s)
    if any(k not in st for k in keys):
        raise ViperError("Open the tool again: the picture changed.")
    return st


def _portrait_settings(st: dict, p: dict) -> dict:
    return {"type": str(p.get("type") or "lens").lower(), "strength": _f(p.get("strength"), default=0.5),
            "focus_depth": _f(p.get("focus_depth"), default=0.5), "depth_of_field": _f(p.get("depth_of_field"), default=0.15),
            "highlights": _f(p.get("highlights"), default=0.5), "angle": _f(p.get("angle"), 0, 180, 0),
            "keep_subject": bool(p.get("keep_subject")) and st.get("matte") is not None,
            "focus": [_f((p.get("focus") or [0.5, 0.5])[0], default=0.5), _f((p.get("focus") or [0.5, 0.5])[1], default=0.5)]}


def _relight_settings(p: dict) -> dict:
    return {"strength": _f(p.get("strength")), "face_shadow": _f(p.get("face_shadow")), "remove": _f(p.get("remove")),
            "size": _f(p.get("size"), default=0.5), "darken": _f(p.get("darken")), "warmth": _f(p.get("warmth"), -1, 1, 0),
            "light": [_f((p.get("light") or [0.3, 0.3])[0], default=0.3), _f((p.get("light") or [0.3, 0.3])[1], default=0.3)]}


def _retouch_settings(p: dict) -> dict:
    return {"skin": _f(p.get("skin")), "eyes": _f(p.get("eyes")), "teeth": _f(p.get("teeth")), "lips": _f(p.get("lips")),
            "complexion": _f(p.get("complexion"), -1, 1, 0), "beard": _f(p.get("beard"), -1, 1, 0)}


def _sam_prompt(strokes, w: int, h: int):
    """The same rule as the phone: a few points along each stroke, and one box around what was painted."""
    pos, neg, box = [], [], None
    for st in strokes:
        pts = st["points"]
        n = len(pts)
        pick = pts if n <= 3 else [pts[0], pts[n // 4], pts[n // 2], pts[n * 3 // 4], pts[-1]]
        for p in pick:
            (neg if st["exclude"] else pos).append((p[0], p[1], not st["exclude"]))
        if not st["exclude"] and n > 1:
            rx, ry = st["radius"] * max(w, h) / w, st["radius"] * max(w, h) / h
            xs, ys = [p[0] for p in pts], [p[1] for p in pts]
            b = (min(xs) - rx, min(ys) - ry, max(xs) + rx, max(ys) + ry)
            box = b if box is None else (min(box[0], b[0]), min(box[1], b[1]), max(box[2], b[2]), max(box[3], b[3]))
    if box is not None:
        box = tuple(min(1.0, max(0.0, v)) for v in box)
    return pos[-12:] + neg[-12:], box


def _selection(st: dict, w: int, h: int) -> np.ndarray | None:
    objs = st.get("objects") or []
    if not objs:
        return None
    m = objs[0]
    for o in objs[1:]:
        m = np.maximum(m, o)
    return _resize_mask(m, w, h).astype(np.float32) / 255.0


def _selective(rgb: np.ndarray, sel: np.ndarray | None, inside: dict, outside: dict) -> np.ndarray:
    src = rgb.astype(np.float32) / 255.0
    ti = viper_ops.adjust_values({k: v for k, v in (inside or {}).items() if k != "vignette"})
    to = viper_ops.adjust_values({k: v for k, v in (outside or {}).items() if k != "vignette"})
    outs = viper_ops.adjust_array(src, to) if to else src
    if sel is None:
        res = outs
    else:
        ins = viper_ops.adjust_array(src, ti) if ti else src
        res = outs + (ins - outs) * sel[..., None]
    return (np.clip(res, 0, 1) * 255.0 + 0.5).astype(np.uint8)


def _grown_quad(q, by: float):
    cx, cy = sum(p[0] for p in q) / 4, sum(p[1] for p in q) / 4
    d = lambda a, b: math.hypot(a[0] - b[0], a[1] - b[1])
    height = max(1e-4, min(d(q[1], q[0]), d(q[2], q[1])))
    out = []
    for x, y in q:
        n = math.hypot(x - cx, y - cy) or 1.0
        out.append([x + (x - cx) / n * height * by, y + (y - cy) / n * height * by])
    return out


def _in_quad(q, x: float, y: float) -> bool:
    sign = 0
    for i in range(4):
        x1, y1 = q[i]
        x2, y2 = q[(i + 1) % 4]
        c = (x2 - x1) * (y - y1) - (y2 - y1) * (x - x1)
        if abs(c) < 1e-12:
            continue
        if sign == 0:
            sign = 1 if c > 0 else -1
        elif (c > 0) != (sign > 0):
            return False
    return True


def _smallest_at(quads, x: float, y: float):
    best, best_area = None, None
    for quad in quads:
        if _in_quad(_grown_quad(quad, 0.25), x, y):
            d = lambda a, b: math.hypot(a[0] - b[0], a[1] - b[1])
            area = d(quad[1], quad[0]) * d(quad[2], quad[1])
            if best is None or area < best_area:
                best, best_area = quad, area
    return best


def _find_text(s: viper.Session, x: float, y: float):
    prev = _preview(s)
    ph, pw = prev.shape[:2]
    # The whole picture first (once per picture): a line of writing stays in one piece. Small print the
    # wide look misses is found by the close look below.
    st = _store(s)
    if "texts" not in st:
        st["texts"] = [[[px / pw, py / ph] for px, py in q] for q in _worker.call("detect_text", prev)]
    whole = _smallest_at(st["texts"], x, y)
    if whole is not None:
        return whole
    side = max(64, max(pw, ph) // 3)
    cw, ch = min(side, pw), min(side, ph)
    left = min(max(int(x * pw) - cw // 2, 0), pw - cw)
    top = min(max(int(y * ph) - ch // 2, 0), ph - ch)
    crop = prev[top:top + ch, left:left + cw]
    scale = min(3.0, max(1.0, 960 / max(cw, ch)))
    if scale > 1:
        crop = np.asarray(Image.fromarray(crop).resize((round(cw * scale), round(ch * scale)), Image.BILINEAR))
    best, best_area = None, None
    for q in _worker.call("detect_text", np.ascontiguousarray(crop)):
        quad = [[(left + px / scale) / pw, (top + py / scale) / ph] for px, py in q]
        if _in_quad(_grown_quad(quad, 0.25), x, y):
            d = lambda a, b: math.hypot(a[0] - b[0], a[1] - b[1])
            area = d(quad[1], quad[0]) * d(quad[2], quad[1])
            if best is None or area < best_area:
                best, best_area = quad, area
    return best


def live(s: viper.Session, tool: str, params: dict, max_side: int, blobs: dict):
    """A quick look with the current controls. Returns a picture, a mask (grey picture) or facts."""
    if tool in STUDIO:
        _focus(tool)
    if tool == "cutout":
        st = _ready(s, tool, "sam")
        strokes = _strokes(params.get("strokes"))
        if not strokes:
            raise ViperError("Paint over what to keep first.")
        rgb, _ = _small(s, max_side)
        h, w = rgb.shape[:2]
        pts, box = _sam_prompt(strokes, w, h)
        return Image.fromarray(_worker.call("sam_masks", st["sam"], [(pts, box)], w, h)[0], "L")
    if tool == "selective":
        st = _ready(s, tool, "sam", "objects")
        rgb, alpha = _small(s, max_side)
        h, w = rgb.shape[:2]
        tap = params.get("tap")
        if params.get("clear"):
            st["objects"] = []
        elif tap:
            x, y = _f(tap[0]), _f(tap[1])
            keep = [o for o in st["objects"] if o[min(o.shape[0] - 1, int(y * o.shape[0])), min(o.shape[1] - 1, int(x * o.shape[1]))] < 128]
            if len(keep) != len(st["objects"]):
                st["objects"] = keep
            else:
                pw, ph = viper_ops_fit(s.img.size, 1280)
                m = _worker.call("sam_masks", st["sam"], [([(x, y, True)], None)], pw, ph)[0]
                if int(m.max()) >= 128:
                    st["objects"] = (st["objects"] + [m])[-24:]
        sel = _selection(st, w, h)
        out = _selective(rgb, sel, params.get("inside") or {}, params.get("outside") or {})
        if params.get("show_red") and sel is not None:
            k = (sel * 0.5)[..., None]
            out = (out.astype(np.float32) * (1 - k) + np.array([255, 48, 48], np.float32) * k).astype(np.uint8)
        return _Counted(_join(out, alpha), len(st["objects"]))
    if tool == "portrait":
        st = _ready(s, tool, "depth")
        if params.get("query") == "focus":
            x, y = _f((params.get("at") or [0.5, 0.5])[0]), _f((params.get("at") or [0.5, 0.5])[1])
            d = st["depth"]
            vals = [float(d[min(d.shape[0] - 1, int(min(1, max(0, y + oy)) * d.shape[0])), min(d.shape[1] - 1, int(min(1, max(0, x + ox)) * d.shape[1]))])
                    for oy in (-0.01, 0, 0.01) for ox in (-0.01, 0, 0.01)]
            m = st.get("matte")
            on = m is not None and m[min(m.shape[0] - 1, int(y * m.shape[0])), min(m.shape[1] - 1, int(x * m.shape[1]))] >= 128
            on = bool(on) and st.get("subject_depth") is not None
            return {"focus": [x, y], "keep_subject": on, "focus_depth": st["subject_depth"] if on else sum(vals) / len(vals)}
        rgb, alpha = _small(s, max_side)
        if params.get("show_depth"):
            d = st["depth"]
            g = np.asarray(Image.fromarray(np.rint(d * 255.0).astype(np.uint8)).resize((rgb.shape[1], rgb.shape[0]), Image.BILINEAR))
            return Image.fromarray(g, "L")
        return _join(_worker.call("portrait", rgb, st["depth"], st.get("matte"), _portrait_settings(st, params)), alpha)
    if tool == "relight":
        st = _ready(s, tool, "relight")
        rgb, alpha = _small(s, max_side)
        return _join(_worker.call("relight", rgb, st["relight"], st.get("faces") or [], _relight_settings(params)), alpha)
    if tool == "face":
        st = _ready(s, tool, "faces")
        rgb, alpha = _small(s, max_side)
        return _join(_worker.call("retouch", rgb, st["faces"], _retouch_settings(params)), alpha)
    if tool == "removetext":
        st = _ready(s, tool, "picks")
        if params.get("clear"):
            st["picks"] = []
            return {"picks": []}
        tap = params.get("tap")
        note = ""
        if tap:
            x, y = _f(tap[0]), _f(tap[1])
            keep = [q for q in st["picks"] if not _in_quad(_grown_quad(q, 0.25), x, y)]
            if len(keep) != len(st["picks"]):
                st["picks"] = keep
            else:
                found = _find_text(s, x, y)
                if found:
                    st["picks"].append(found)
                else:
                    note = "No text found there. Click right on the text."
        return {"picks": [_grown_quad(q, 0.18) for q in st["picks"]], "note": note}
    if tool == "blemish":
        st = _store(s)
        if params.get("clear"):
            st.pop("blemish_sel", None)
            return {"cleared": True}
        _need(["sam_enc", "sam_dec"])
        strokes = _strokes(params.get("strokes"))
        if not strokes:
            raise ViperError("Paint over what should go first.")
        prev = _preview(s)
        ph, pw = prev.shape[:2]
        groups = _groups(strokes, pw, ph)
        if "sam" not in st:
            st["sam"] = _worker.call("sam_encode", prev)
        masks = _worker.call("auto_borders", prev, st["sam"], groups, float(pw))
        sel = st.get("blemish_sel")
        left = []
        for g, m in zip(groups, masks):
            if m is None:
                left += g
            else:
                sel = m if sel is None else np.maximum(sel, m)
        if left:                       # strokes with no clear edge under them stay as they were painted
            sel = _worker.call("mask_of", left, pw, ph, sel)
        st["blemish_sel"] = sel
        return _Counted(Image.fromarray(sel, "L"), len(left))
    raise ViperError("That tool is not known.")


class _Counted:
    """A picture with one number beside it (how many things are selected)."""

    def __init__(self, img: Image.Image, count: int):
        self.img, self.count = img, count


def viper_ops_fit(size, side: int):
    w, h = size
    k = min(1.0, side / max(w, h))
    return max(1, round(w * k)), max(1, round(h * k))


def _groups(strokes: list[dict], w: int, h: int) -> list[list[dict]]:
    """Strokes that touch each other are handled together."""
    long_side = max(w, h)
    boxes = []
    for st in strokes:
        rx, ry = st["radius"] * long_side / w, st["radius"] * long_side / h
        xs, ys = [p[0] for p in st["points"]], [p[1] for p in st["points"]]
        boxes.append([min(xs) - rx, min(ys) - ry, max(xs) + rx, max(ys) + ry])
    groups: list[tuple[list, list]] = []
    for st, b in zip(strokes, boxes):
        merged, box = [st], list(b)
        rest = []
        for members, gb in groups:
            if not (gb[2] < box[0] or gb[0] > box[2] or gb[3] < box[1] or gb[1] > box[3]):
                merged = members + merged
                box = [min(box[0], gb[0]), min(box[1], gb[1]), max(box[2], gb[2]), max(box[3], gb[3])]
            else:
                rest.append((members, gb))
        groups = rest + [(merged, box)]
    return [g for g, _ in groups if any(not s["exclude"] for s in g)]


def apply(s: viper.Session, tool: str, params: dict, blobs: dict, report) -> tuple[Image.Image, str]:
    """The tool on the full picture."""
    if tool not in STUDIO:
        raise ViperError("That tool is not known.")
    label = viper_models.TOOLS[tool]["label"]
    _focus(tool)
    with s.lock:
        img = s.img
        st = dict(_store(s))
    rgb, alpha = _split(img)
    H, W = rgb.shape[:2]
    report(0.1, "Working on the full picture")
    if tool == "cutout":
        action = str(params.get("action") or "cut")
        if action == "refine":
            _need(["birefnet"])
            if alpha is None:
                raise ViperError("Cut something out first.")
            return _join(rgb, _worker.call("refine", rgb, alpha, "birefnet", report=report)), "Refine edges"
        if "sam" not in st:
            raise ViperError("Open the tool again: the picture changed.")
        strokes = _strokes(params.get("strokes"))
        if not strokes:
            raise ViperError("Paint over what to keep first.")
        pts, box = _sam_prompt(strokes, W, H)
        m = _worker.call("sam_masks", st["sam"], [(pts, box)], W, H, report=report)[0]
        if int(m.max()) < 128:
            raise ViperError("Nothing was found there. Paint a little more of it.")
        if action == "restore":
            if alpha is None:
                raise ViperError("Nothing has been cut out yet.")
            return _join(rgb, np.maximum(alpha, m)), "Bring back"
        new = m if alpha is None else np.rint(alpha.astype(np.float32) * m.astype(np.float32) / 255.0).astype(np.uint8)
        return _join(rgb, new), "Cut out"
    if tool == "selective":
        sel = _selection(st, W, H)
        inside, outside = params.get("inside") or {}, params.get("outside") or {}
        if not viper_ops.adjust_values(inside) and not viper_ops.adjust_values(outside):
            raise ViperError("Move a slider first.")
        if sel is None and viper_ops.adjust_values(inside) and not viper_ops.adjust_values(outside):
            raise ViperError("Click something in the picture to select it first.")
        return _join(_selective(rgb, sel, inside, outside), alpha), label
    if tool == "blemish":
        _need(["lama"])
        strokes = _strokes(params.get("strokes"))
        sel = st.get("blemish_sel")
        if not strokes and sel is None:
            raise ViperError("Paint over what should go first.")
        return _join(_worker.call("erase_marked", rgb, strokes, sel, report=report), alpha), label
    if tool == "removetext":
        _need(["lama"])
        picks = st.get("picks") or []
        if not picks:
            raise ViperError("Click on some text first.")
        return _join(_worker.call("erase_quads", rgb, [_grown_quad(q, 0.18) for q in picks], report=report), alpha), label
    if tool == "portrait":
        if "depth" not in st:
            raise ViperError("Open the tool again: the picture changed.")
        return _join(_worker.call("portrait", rgb, st["depth"], st.get("matte"), _portrait_settings(st, params), report=report), alpha), label
    if tool == "relight":
        if "relight" not in st:
            raise ViperError("Open the tool again: the picture changed.")
        out = _worker.call("relight", rgb, st["relight"], st.get("faces") or [], _relight_settings(params), report=report)
        if out is rgb or np.array_equal(out, rgb):
            raise ViperError("Move a slider first.")
        return _join(out, alpha), label
    if tool == "face":
        if not st.get("faces"):
            raise ViperError("Open the tool again: the picture changed.")
        settings = _retouch_settings(params)
        if not any(settings.values()):
            raise ViperError("Move a slider first.")
        return _join(_worker.call("retouch", rgb, st["faces"], settings, report=report), alpha), label
    raise ViperError("That tool is not known.")


def keep_after_apply(s: viper.Session, tool: str) -> dict:
    """What stays true about the picture after this tool changed it (so it need not be worked out again)."""
    st = s.cache.get("ai") or {}
    if tool == "cutout" and "sam" in st:      # only the see-through channel changed: the colours are the same
        return {"ai": {k: st[k] for k in ("sam", "preview") if k in st}}
    return {}
