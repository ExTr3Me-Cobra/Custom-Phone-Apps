"""Demi's way into Viper Vision: a list of plain steps, done one after another on one picture.

The picture is either the one open in Viper Vision (every step lands there as an ordinary undo
step) or a picture file in the user's own folder, which is only read: the result becomes a new
download in Medusa's own export folder. Nothing here downloads a model; a step whose model is
missing stops with a line saying which one the user can download in Viper Vision.
"""
from __future__ import annotations

import math
import re
from pathlib import Path

import numpy as np

from . import viper, viper_ai, viper_models, viper_ops
from .viper import ViperError

MAX_STEPS = 12
ONE_TAP = {"remove_background": "bg", "restore_faces": "faces", "denoise": "denoise", "deblur": "deblur",
           "jpeg_cleanup": "jpeg", "low_light": "lowlight", "fix_exposure": "exposure", "upscale": "upscale",
           "red_eye": "redeye"}
_CHOICE = {  # the words Demi may use for a model -> the model
    "bg": {"fast": "u2netp", "best": "birefnet"},
    "faces": {"natural": "gfpgan", "heavy": "codeformer"},
    "denoise": {"natural": "scunet_gan", "smooth": "scunet_psnr"},
    "deblur": {"motion": "nafnet", "soft_focus": "fatality"},
    "jpeg": {"best": "fbcnn", "fast": "sbdv"},
    "upscale": {"4x": "", "4x_quick": "esrgan4", "2x": "esrgan2"},      # "" = the best one on this PC
    "lowlight": {"best": "", "fast": "zerodce"},
}
STEPS_HELP = (
    "Steps (each is an object with \"do\" and its settings; positions x, y are fractions of the picture from "
    "0 to 1 (percent such as [72, 30] also works), x from the left, y from the top; amounts are -100 to 100 unless said otherwise):\n"
    "adjust: brightness, exposure, contrast, highlights, shadows, saturation, warmth, tint, sharpness, vignette.\n"
    "rotate: direction left|right. flip: axis h|v. straighten: angle in degrees (-45 to 45).\n"
    "crop: ratio like \"16:9\", \"1:1\", \"4:5\" (centred), or box [left, top, right, bottom].\n"
    "resize: width and/or height in pixels, or max_side, or scale (0.5 = half).\n"
    "text: text, x, y, size (letter height, 0.06 = 6% of the shorter side), color, bold, outline, background.\n"
    "shape: kind (line, arrow, rect, rect_outline, oval, oval_outline, triangle, star, heart...), x1, y1, x2, y2, color, width.\n"
    "remove_background: quality fast|best. restore_faces: style natural|heavy. denoise: style natural|smooth. "
    "deblur: kind motion|soft_focus. jpeg_cleanup. low_light. fix_exposure. upscale: size 2x|4x. red_eye.\n"
    "portrait_blur: style lens|smooth|motion|zoom, strength 0-100, keep_subject_sharp true|false, focus [x, y] optional.\n"
    "relight: strength 0-100 (add a soft light), light [x, y] where it comes from, face_shadows 0-100 (lift shadows on faces), "
    "remove_shadows 0-100, darken_background 0-100, warmth.\n"
    "face_retouch: skin, eyes, teeth, lips 0-100; complexion and beard -100 to 100.\n"
    "selective_adjust: target \"subject\", \"background\" or [x, y] (the thing at that spot), then the adjust settings.\n"
    "keep_only: at [x, y]: cut out the thing at that spot, the rest becomes see-through.\n"
    "erase: at [x, y]: remove the thing at that spot and fill the gap. Or box [left, top, right, bottom].\n"
    "remove_text: every piece of writing found, or only the one at [x, y].\n"
    "undo: steps (how many of the latest steps to take back). revert: back to the picture as it was opened."
)


def _pt(v, name="at"):
    if not (isinstance(v, (list, tuple)) and len(v) == 2):
        raise ViperError(f'"{name}" must be [x, y] with fractions from 0 to 1.')
    try:
        x, y = float(v[0]), float(v[1])
    except (TypeError, ValueError):
        raise ViperError(f'"{name}" must be [x, y] with fractions from 0 to 1.') from None
    if x > 1 or y > 1:
        if x > 100 or y > 100:               # pixels were given: there is no telling what was meant
            raise ViperError(f'"{name}" must be fractions from 0 to 1 (or percent), not pixels.')
        x, y = x / 100.0, y / 100.0          # percent
    return min(1.0, max(0.0, x)), min(1.0, max(0.0, y))


def _pct(v, default=0.0, lo=0.0):
    try:
        n = float(v)
    except (TypeError, ValueError):
        return default
    if abs(n) > 1.0:
        n = n / 100.0
    return min(1.0, max(lo, n))


def _adjust(step: dict) -> dict:
    out = {}
    for k in viper_ops.ADJUST_KEYS:
        if k in step:
            try:
                out[k] = max(-100.0, min(100.0, float(step[k])))
            except (TypeError, ValueError):
                raise ViperError(f"{k} must be a number from -100 to 100.") from None
    return out


def _ratio_box(img, ratio: str):
    m = re.fullmatch(r"\s*(\d+(?:\.\d+)?)\s*[:x/]\s*(\d+(?:\.\d+)?)\s*", str(ratio))
    if not m or float(m.group(1)) <= 0 or float(m.group(2)) <= 0:
        raise ViperError('A crop ratio looks like "16:9".')
    want = float(m.group(1)) / float(m.group(2))
    W, H = img.size
    if W / H > want:
        w = H * want / W
        return [(1 - w) / 2, 0, (1 + w) / 2, 1]
    h = W / want / H
    return [0, (1 - h) / 2, 1, (1 + h) / 2]


def _quiet(*a, **k):
    pass


def _mask_at(s, x, y):
    """The thing at one spot, as a mask the size of the picture."""
    viper_ai.prepare(s, "selective", _quiet)
    st = viper_ai._store(s)
    W, H = s.img.size
    m = viper_ai._worker.call("sam_masks", st["sam"], [([(x, y, True)], None)], W, H)[0]
    if int(m.max()) < 128:
        raise ViperError("Nothing was found at that spot.")
    return m


def _subject(s):
    rgb, _ = viper_ai._split(s.img)
    mid = "birefnet" if viper_models.usable("birefnet") else "u2netp"
    viper_ai._focus("bg", mid)
    prev = viper_ai._preview(s)
    m = viper_ai._worker.call("matte", prev, mid)
    if int(m.max()) < 128:
        raise ViperError("No clear subject was found in this picture.")
    return viper_ai._resize_mask(m, rgb.shape[1], rgb.shape[0])


def one(s: viper.Session, step: dict, report) -> str:
    """Do one step on the session. Returns what was done, in a few words."""
    do = str(step.get("do") or step.get("op") or step.get("tool") or "").strip().lower().replace(" ", "_").replace("-", "_")
    img = s.img
    if do == "undo":
        n = 0
        for _ in range(max(1, min(40, int(step.get("steps") or 1)))):
            if not s.undo:
                break
            s.step_back()
            n += 1
        if not n:
            raise ViperError("There is nothing to undo.")
        return f"took back {n} step{'s' if n != 1 else ''}"
    if do == "revert":
        s.revert()
        return "back to the picture as it was opened"
    if do in ("adjust", "rotate", "flip", "crop", "straighten", "resize", "text", "shape"):
        if do == "adjust":
            vals = _adjust(step)
            if not vals:
                raise ViperError("adjust needs at least one setting, such as brightness.")
            out, label = viper_ops.adjust(img, vals), "Adjust"
        elif do == "straighten":
            out, label = viper_ops.crop(img, None, max(-45.0, min(45.0, float(step.get("angle") or 0)))), "Straighten"
        elif do == "crop":
            box = step.get("box") or (_ratio_box(img, step["ratio"]) if step.get("ratio") else None)
            if not box:
                raise ViperError("crop needs a ratio or a box.")
            out, label = viper_ops.crop(img, box, 0), "Crop"
        else:
            out = viper_ops.run(img, dict(step, op=do))
            label = viper_ops.LABELS[do]
        if out is img:
            raise ViperError("That step changed nothing.")
        s.commit(out, label)
        return label.lower()
    if do in ONE_TAP:
        tool = ONE_TAP[do]
        word = str(step.get("quality") or step.get("style") or step.get("kind") or step.get("size") or "").lower().replace(" ", "_")
        out, label = viper_ai.run(s, tool, _CHOICE.get(tool, {}).get(word, ""), {}, report)
        s.commit(out, label)
        return label
    if do == "portrait_blur":
        info = viper_ai.prepare(s, "portrait", report)
        p = {"type": str(step.get("style") or "lens").lower(), "strength": _pct(step.get("strength"), 0.5),
             "keep_subject": bool(step.get("keep_subject_sharp", True)), "focus_depth": info["focus_depth"], "focus": info["focus"]}
        if step.get("focus"):
            x, y = _pt(step["focus"], "focus")
            depth = viper_ai._store(s)["depth"]
            p["focus"] = [x, y]
            p["focus_depth"] = float(depth[min(depth.shape[0] - 1, int(y * depth.shape[0])), min(depth.shape[1] - 1, int(x * depth.shape[1]))])
            p["keep_subject"] = False
        if "angle" in step:
            p["angle"] = step["angle"]
        out, label = viper_ai.apply(s, "portrait", p, {}, report)
    elif do == "relight":
        viper_ai.prepare(s, "relight", report)
        p = {"strength": _pct(step.get("strength")), "face_shadow": _pct(step.get("face_shadows")),
             "remove": _pct(step.get("remove_shadows")), "darken": _pct(step.get("darken_background")),
             "warmth": _pct(step.get("warmth"), 0.0, -1.0)}
        if step.get("light"):
            p["light"] = list(_pt(step["light"], "light"))
        out, label = viper_ai.apply(s, "relight", p, {}, report)
    elif do == "face_retouch":
        viper_ai.prepare(s, "face", report)
        p = {k: _pct(step.get(k)) for k in ("skin", "eyes", "teeth", "lips")}
        p.update({k: _pct(step.get(k), 0.0, -1.0) for k in ("complexion", "beard")})
        out, label = viper_ai.apply(s, "face", p, {}, report)
    elif do == "selective_adjust":
        vals = _adjust(step)
        if not vals:
            raise ViperError("selective_adjust needs at least one setting, such as saturation.")
        target = step.get("target") or "subject"
        if isinstance(target, str) and target.lower() in ("subject", "background"):
            sel = _subject(s).astype(np.float32) / 255.0
            if target.lower() == "background":
                sel = 1.0 - sel
        else:
            sel = _mask_at(s, *_pt(target, "target")).astype(np.float32) / 255.0
        rgb, alpha = viper_ai._split(s.img)
        out, label = viper_ai._join(viper_ai._selective(rgb, sel, vals, {}), alpha), "Selective adjust"
    elif do == "keep_only":
        m = _mask_at(s, *_pt(step.get("at")))
        rgb, alpha = viper_ai._split(s.img)
        if alpha is not None:
            m = np.rint(alpha.astype(np.float32) * m.astype(np.float32) / 255.0).astype(np.uint8)
        out, label = viper_ai._join(rgb, m), "Cut out"
    elif do == "erase":
        viper_ai._need(["lama"])
        rgb, alpha = viper_ai._split(s.img)
        H, W = rgb.shape[:2]
        if step.get("box"):
            b = step["box"]
            if not (isinstance(b, (list, tuple)) and len(b) == 4):
                raise ViperError('"box" must be [left, top, right, bottom] with fractions from 0 to 1.')
            l, t = _pt(b[:2], "box")
            r, bt = _pt(b[2:], "box")
            m = np.zeros((H, W), np.uint8)
            m[int(min(t, bt) * H):max(int(min(t, bt) * H) + 1, int(math.ceil(max(t, bt) * H))),
              int(min(l, r) * W):max(int(min(l, r) * W) + 1, int(math.ceil(max(l, r) * W)))] = 255
        else:
            m = _mask_at(s, *_pt(step.get("at")))
        if float((m >= 128).mean()) > 0.6:
            raise ViperError("That would erase most of the picture. Pick a smaller thing.")
        viper_ai._focus("blemish")
        out = viper_ai._worker.call("erase", rgb, m.astype(np.float32) / 255.0, report=report)
        out, label = viper_ai._join(out, alpha), "Erase"
    elif do == "remove_text":
        viper_ai.prepare(s, "removetext", report)
        if step.get("at"):
            q = viper_ai._find_text(s, *_pt(step["at"]))
            quads = [q] if q else []
        else:
            prev = viper_ai._preview(s)
            ph, pw = prev.shape[:2]
            quads = [[[px / pw, py / ph] for px, py in q] for q in viper_ai._worker.call("detect_text", prev)][:60]
        if not quads:
            raise ViperError("No writing was found" + (" at that spot." if step.get("at") else " in this picture."))
        rgb, alpha = viper_ai._split(s.img)
        out = viper_ai._worker.call("erase_quads", rgb, [viper_ai._grown_quad(q, 0.18) for q in quads], report=report)
        out, label = viper_ai._join(out, alpha), f"Remove text ({len(quads)} found)"
    else:
        raise ViperError(f"Unknown step \"{do or '?'}\".")
    keep = viper_ai.keep_after_apply(s, "cutout") if do == "keep_only" else {}
    s.commit(out, label.split(" (")[0])
    s.cache.update(keep)
    return label


def run(s: viper.Session, steps, report) -> tuple[list[str], str]:
    """Do the steps in order. Returns (what was done, what was skipped or why it stopped early, or "")."""
    if not isinstance(steps, list) or not steps:
        raise ViperError("Give at least one step. " + STEPS_HELP)
    done: list[str] = []
    notes: list[str] = []
    for i, step in enumerate(steps[:MAX_STEPS]):
        if not isinstance(step, dict):
            notes.append(f"Step {i + 1} was not understood, so the steps after it were not done.")
            break
        name = step.get("do") or "?"
        try:
            done.append(one(s, step, report))
        except (ViperError, viper_ops.OpError) as e:
            msg = str(e)
            if msg.startswith(("No ", "Nothing was found")):       # nothing to fix is not a failure: carry on
                notes.append(f"Step {i + 1} ({name}) changed nothing: {msg}")
                continue
            if msg.startswith("Download first:"):
                msg = ("this needs a model that is not on this PC yet (" + msg[len("Download first: "):].rstrip(".")
                       + "). Only the user can download it: Viper Vision, the three dots, AI models.")
            notes.append(f"Step {i + 1} ({name}) was not done, and neither were the steps after it: {msg}")
            break
        except (TypeError, ValueError, KeyError) as e:
            notes.append(f"Step {i + 1} ({name}) was not understood ({e}), so the steps after it were not done.")
            break
    if len(steps) > MAX_STEPS:
        notes.append("Only the first %d steps were looked at." % MAX_STEPS)
    return done, " ".join(notes)


def read_file(raw: str) -> viper.Session:
    """A picture file in the user's own folder, read only, as a picture that belongs to no window."""
    raw = str(raw or "").strip().strip('"')
    home = Path.home().resolve()
    p = Path(raw).expanduser()
    resolved = (p if p.is_absolute() else home / p).resolve()
    try:
        resolved.relative_to(home)
    except ValueError:
        raise ViperError("That file is outside the user's own folder, so it can't be opened.") from None
    try:
        from src.agent_runtime.resources import _control_plane_path
        from src.agent_runtime import path_policy
        if _control_plane_path(str(resolved)) or path_policy._is_sensitive_path(str(resolved)):
            raise ViperError("That file is protected and can't be opened.")
    except ImportError:
        raise ViperError("That file can't be opened right now.") from None
    if not resolved.is_file():
        raise ViperError(f"No file was found at {raw}. Find its full path with glob or ls first.")
    if resolved.stat().st_size > viper.MAX_BYTES:
        raise ViperError("That picture file is too large.")
    img, fmt, exif, icc = viper.decode(resolved.read_bytes())
    return viper.Session(img, viper._clean_name(resolved.name), fmt, exif, icc)
