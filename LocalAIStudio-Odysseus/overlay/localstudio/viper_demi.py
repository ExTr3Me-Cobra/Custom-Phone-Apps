"""Demi's way into Viper Vision: a list of plain steps, done one after another on one picture.

The picture is either the one open in Viper Vision (every step lands there as an ordinary undo
step) or a picture file in the user's own folder, which is only read: the result becomes a new
download in Medusa's own export folder. Nothing here downloads a model; a step whose model is
missing stops with a line saying which one the user can download in Viper Vision.
"""
from __future__ import annotations

import logging
import math
import re
from pathlib import Path

import numpy as np
from PIL import Image

from . import viper, viper_ai, viper_models, viper_ops, viper_steps
from .viper import ViperError

logger = logging.getLogger(__name__)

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
    "rotate: direction left|right. flip: axis h|v. straighten: angle in degrees; positive turns the picture "
    "clockwise (for upright things that lean LEFT), negative anticlockwise (they lean RIGHT) (-45 to 45).\n"
    "crop: ratio like \"16:9\", \"1:1\", \"4:5\" (centred), or box [left, top, right, bottom].\n"
    "resize: width and/or height in pixels, or max_side, or scale (0.5 = half).\n"
    "text: text, x, y, size (letter height, 0.06 = 6% of the shorter side), color, bold, outline, background.\n"
    "shape: kind (line, arrow, rect, rect_outline, oval, oval_outline, triangle, star), x1, y1, x2, y2, color, width.\n"
    "remove_background: quality fast|best. restore_faces: style natural|heavy. denoise: style natural|smooth. "
    "deblur: kind motion|soft_focus. jpeg_cleanup. low_light. fix_exposure. upscale: size 2x|4x. red_eye.\n"
    "portrait_blur: style lens|smooth|motion|zoom, strength 0-100, keep_subject_sharp true|false, focus [x, y] optional.\n"
    "relight: strength 0-100 (add a soft light), light [x, y] where it comes from, face_shadows 0-100 (lift shadows on faces), "
    "remove_shadows 0-100, darken_background 0-100, warmth.\n"
    "face_retouch: skin, eyes, teeth, lips 0-100; complexion and beard -100 to 100.\n"
    "A THING BY NAME: wherever a step takes a spot, \"find\": \"a few plain words\" (\"red car\", \"man on the left\", "
    "\"dog\") works instead: the editor looks for it in the picture. Use this when the user names a thing and did not point.\n"
    "selective_adjust: target \"subject\", \"background\", [x, y] (the thing at that spot) or find, then the adjust settings; "
    "add \"except\": true to change everything BUT the target (black and white except one thing = ONE step: "
    "find that thing, saturation -100, except true; do not desaturate the whole picture first).\n"
    "keep_only: at [x, y] or find: cut out that thing, the rest becomes see-through.\n"
    "erase: at [x, y] or find: remove that thing and fill the gap (with find, \"all\": true removes every one found). "
    "For find, use one or two plain words for the thing itself (\"rocket\", \"red cup\"), not a description. The answer "
    "says what was used and how sure the editor is: if it is not sure, tell the user. "
    "Or box [left, top, right, bottom].\n"
    "background: color (a name or hex code): puts a plain colour behind the subject (cuts the subject out first if needed).\n"
    "find: find \"words\": changes nothing, only says where that thing is (to check it is there before acting).\n"
    "look: changes nothing, only gives the editor's measurements of the picture as it is now (brightness, sharpness, "
    "noise, what is in it).\n"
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


_pct = viper_steps.percent       # an amount given as 0 to 100: 1 means 1 percent

_WORDS = {"high": "best", "hq": "best", "quality": "best", "accurate": "best", "quick": "fast", "low": "fast",
          "strong": "heavy", "light": "natural", "gentle": "natural", "soft": "soft_focus", "focus": "soft_focus",
          "out_of_focus": "soft_focus", "shake": "motion", "camera_shake": "motion", "movement": "motion"}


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


def _where(box) -> str:
    """A box as words and percent: "left, upper part (about 20 percent from the left, 30 from the top)"."""
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    across = "left" if cx < 0.36 else "right" if cx > 0.64 else "centre"
    down = "top" if cy < 0.36 else "bottom" if cy > 0.64 else "middle"
    size = (box[2] - box[0]) * (box[3] - box[1])
    big = "fills most of the picture" if size > 0.5 else "large" if size > 0.2 else "small" if size < 0.03 else "medium"
    return f"{down} {across}, {big} (centre about {round(cx * 100)} percent from the left, {round(cy * 100)} from the top)"


def _found(s, words: str, every: bool = False) -> list:
    """Boxes of the named thing, surest first."""
    viper_ai._need(["finder"])
    viper_ai._worker.use = ["finder", "sam_enc", "sam_dec", "lama"]
    hits = viper_ai._worker.call("find", viper_ai._preview(s), str(words))
    if not hits:
        raise ViperError(f'Nothing was found that looks like "{str(words)[:60]}". Try other words, or ask the user to point at it.')
    return hits if every else hits[:1]


_said: list = []          # what a step acted on, for the answer Demi gets (she cannot see the picture)
SURE = 0.4                # below this the finder is guessing, and a guess is not acted on


def _mask_named(s, words: str, every: bool = False):
    """The named thing (or every one of them) as a mask the size of the picture."""
    hits = _found(s, words, every)
    if hits[0]["score"] < SURE:
        raise ViperError(f'Nothing was found that clearly looks like "{str(words)[:60]}" (the best guess, a weak one, is '
                         f'{_where(hits[0]["box"])}). Try other words, or ask the user to point at it.')
    hits = [h for h in hits if h["score"] >= SURE]
    viper_ai.prepare(s, "selective", _quiet)
    viper_ai._worker.use = ["finder", "sam_enc", "sam_dec", "lama"]
    st = viper_ai._store(s)
    W, H = s.img.size
    # The box alone: its centre is not always on the thing (a spoon lying across a cup).
    prompts = [([], tuple(h["box"])) for h in hits]
    masks = viper_ai._worker.call("sam_masks", st["sam"], prompts, W, H)
    m = None
    for one_mask, h in zip(masks, hits):
        # The outline can spill onto a neighbour (a spoon leaning on a cup): keep only what lies inside
        # the box the finder drew, with a little slack.
        l, t, r, b = h["box"]
        px, py = (r - l) * 0.06 + 0.005, (b - t) * 0.06 + 0.005
        keep = np.zeros_like(one_mask)
        keep[max(0, int((t - py) * H)):int((b + py) * H) + 1, max(0, int((l - px) * W)):int((r + px) * W) + 1] = 255
        one_mask = np.minimum(one_mask, keep)
        m = one_mask if m is None else np.maximum(m, one_mask)
    if int(m.max()) < 128:
        raise ViperError(f'Nothing was found that looks like "{str(words)[:60]}".')
    sure = "sure" if hits[0]["score"] >= 0.6 else "fairly sure" if hits[0]["score"] >= 0.5 else "NOT sure it is the right thing"
    _said.append(f'for "{str(words)[:60]}" the editor used {"%d things, the first at " % len(hits) if len(hits) > 1 else "the thing at "}'
                 f'{_where(hits[0]["box"])}, covering {round(float((m >= 128).mean()) * 100)} percent of the picture; it is {sure}')
    return m, len(hits)


def _target(s, step: dict, key: str = "at"):
    """The mask a step means: a thing found by name, or the thing at a spot."""
    words = step.get("find")
    spot = step.get(key)
    if spot is None and step.get("x") is not None and step.get("y") is not None:
        spot = [step.get("x"), step.get("y")]
    if isinstance(spot, str) and spot.lower().startswith("find:"):
        spot = spot[5:]
    if isinstance(spot, dict):                          # {"find": "..."} or {"x": .., "y": ..} where a spot was expected
        if spot.get("find") and not words:
            words = spot.get("find")
        elif spot.get("x") is not None and spot.get("y") is not None:
            spot = [spot.get("x"), spot.get("y")]
    if isinstance(spot, str) and spot.strip() and not words:
        words = spot                                   # a name where a spot was expected
    if words:
        return _mask_named(s, words, bool(step.get("all")))
    return _mask_at(s, *_pt(spot, key)), 1


def measure(s: viper.Session) -> str:
    """The picture in plain words, from measurements: light, colour, sharpness, noise, and what is in it."""
    prev = viper_ai._preview(s)
    st = viper_ai._worker.call("stats", prev)
    W, H = s.img.size
    out = []
    b = st["brightness"]
    light = ("very dark" if b < 22 else "dark" if b < 36 else "very bright" if b > 78 else "bright" if b > 66 else "normally lit")
    bits = [light]
    if st["dark"] > 45 and b >= 36:
        bits.append("with large dark areas")
    if st["bright"] > 6:
        bits.append("with blown-out bright areas (%d percent of it)" % round(st["bright"]))
    out.append("Light: " + " ".join(bits) + ".")
    if st["contrast"] < 11:
        out.append("Contrast is low (it looks flat).")
    if st["saturation"] < 6:
        out.append("It has almost no colour (black and white or nearly).")
    elif st["saturation"] > 55:
        out.append("Colours are strong.")
    r, g, bl = st["cast"]
    if max(abs(r), abs(g), abs(bl)) > 14 and st["saturation"] >= 6:
        out.append("Colour leans " + ("warm (orange)" if r > 0 and bl < 0 else "cool (blue)" if bl > 0 and r < 0 else "green" if g > 0 else "magenta") + ".")
    out.append("Sharpness: " + ("blurry" if st["sharpness"] < 10 else "a little soft" if st["sharpness"] < 26 else "sharp") + ".")
    if st["noise"] > 8:
        out.append("It is noisy or grainy." if st["noise"] < 25 else "It is very noisy.")
    elif st["noise"] < 0.2 and s.source_format == "JPEG":
        out.append("Smooth areas are dead flat, which usually means heavy JPEG compression (blocky).")
    elif st["noise"] < 0.2:
        out.append("Its smooth areas are perfectly flat: it looks like a graphic, drawing or screenshot, not a photo "
                   "(photo repair tools such as denoise or jpeg_cleanup would only soften it).")
    if max(W, H) < 900:
        out.append("It is a small picture.")
    tips = []
    if b < 36:
        tips.append("low_light for the darkness (better than adjust alone)")
    elif b > 66 or st["bright"] > 6:
        tips.append("fix_exposure for the washed-out look (then at most one gentle adjust; several stacked adjusts turn it grey)")
    if st["noise"] > 8:
        tips.append("denoise for the grain")
    elif st["noise"] < 0.2 and s.source_format == "JPEG":
        tips.append("jpeg_cleanup for the blockiness")
    if st["sharpness"] < 26:
        tips.append("deblur for the softness (adjust sharpness does little on a blurry picture)")
    if tips:
        out.append("Steps that fit what was measured, if the user asks for that kind of fix: " + "; ".join(tips) + ".")
    if s.img.mode == "RGBA":
        out.append("Parts of it are see-through.")
    if viper_models.usable("finder"):
        try:
            viper_ai._worker.use = ["finder", "sam_enc", "sam_dec"]
            seen = viper_ai._worker.call("inventory", prev)
            if seen:
                out.append("Things the editor recognises: " + "; ".join(f"{o['name']} at {_where(o['box'])}" for o in seen[:8]) + ".")
            else:
                out.append("The editor recognised no everyday thing in it by itself (find can still look for a named thing).")
        except ViperError:
            pass
    if viper_models.usable("ocr"):
        try:
            quads = viper_ai._worker.call("detect_text", prev)
            if quads:
                out.append(f"Writing was found in it ({len(quads)} piece{'s' if len(quads) != 1 else ''}).")
        except ViperError:
            pass
    return " ".join(out)


def one(s: viper.Session, step: dict, report) -> str:
    """Do one step on the session. Returns what was done, in a few words."""
    try:
        step, guessed = viper_steps.tidy(step)
    except viper_steps.StepError as e:
        raise ViperError(str(e)) from None
    _said.extend(guessed)
    do = step["do"]
    img = s.img
    if do == "find":
        if not step.get("find"):
            raise ViperError('find needs the words to look for: {"do": "find", "find": "red car"}.')
        hits = _found(s, step["find"], True)
        return f'Found "{str(step["find"])[:60]}" (nothing changed): ' + "; ".join(_where(h["box"]) for h in hits[:4])
    if do == "look":
        return "Looked (nothing changed): " + measure(s)
    if do == "undo":
        n = 0
        for _ in range(step["steps"]):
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
            given = step.get("angle")
            if not isinstance(given, (int, float)) or abs(float(given)) < 0.05:
                raise ViperError("straighten needs an angle. Positive turns the picture clockwise: use that when upright "
                                 "things lean to the left. Negative turns it anticlockwise: when they lean to the right. If "
                                 "you cannot tell which way it leans, ask the user.")
            out, label = viper_ops.crop(img, None, max(-45.0, min(45.0, float(given)))), "Straighten"
        elif do == "crop":
            box = step.get("box") or (_ratio_box(img, step["ratio"]) if step.get("ratio") else None)
            if not box:
                raise ViperError('crop needs a ratio such as "16:9" or a box [left, top, right, bottom].')
            if box[2] - box[0] > 0.999 and box[3] - box[1] > 0.999:
                raise ViperError("That crop is the whole picture, so nothing changed. The picture already has that shape.")
            out, label = viper_ops.crop(img, box, 0), "Crop"
        else:
            if do == "text" and step.get("find") and step.get("x") is None:
                l, t, r, b = _found(s, step["find"])[0]["box"]          # by a named thing: just above it, or below if there is no room
                step = dict(step, x=(l + r) / 2, y=(t - 0.06 if t > 0.12 else min(0.95, b + 0.06)))
                _said.append(f'the text was put by "{str(step["find"])[:60]}", found at {_where([l, t, r, b])}')
            out = viper_ops.run(img, dict(step, op=do))
            label = viper_ops.LABELS[do]
        if out is img:
            raise ViperError("That step changed nothing" + (": the amounts were all zero. Use whole numbers from -100 to 100." if do == "adjust"
                                                            else ": the picture already has that size." if do == "resize" else "."))
        s.commit(out, label)
        return label.lower()
    if do in ONE_TAP:
        tool = ONE_TAP[do]
        word = str(step.get("size") if do == "upscale" else step.get("style") or "")
        mid = _CHOICE.get(tool, {}).get(_WORDS.get(word, word), "")
        if mid and not viper_models.usable(mid):
            # The one named is not on this PC: the tool's other model does the job, and Demi is told.
            other = next((m for m in _CHOICE[tool].values() if m and viper_models.usable(m)), "")
            _said.append(f'the "{word}" model is not on this PC, so the editor used its other one')
            mid = other
        out, label = viper_ai.run(s, tool, mid, {}, report)
        s.commit(out, label)
        return label
    if do == "portrait_blur":
        info = viper_ai.prepare(s, "portrait", report)
        p = {"type": step["style"], "strength": _pct(step.get("strength"), 0.5),
             "keep_subject": bool(step.get("keep_subject_sharp", True)), "focus_depth": info["focus_depth"], "focus": info["focus"]}
        focus = step.get("focus")
        if not focus and step.get("find"):
            l, t, r, b = _found(s, step["find"])[0]["box"]
            focus = [(l + r) / 2, (t + b) / 2]
            _said.append(f'the focus was set on "{str(step["find"])[:60]}", found at {_where([l, t, r, b])}')
        if focus:
            x, y = _pt(focus, "focus")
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
        if not any(p[k] for k in ("strength", "face_shadow", "remove", "darken")):
            raise ViperError("relight needs at least one amount above 0: strength (add a soft light), face_shadows, "
                             "remove_shadows or darken_background, each 0 to 100. warmth alone does nothing; for colour use adjust.")
        if step.get("light"):
            p["light"] = list(_pt(step["light"], "light"))
        elif step.get("find") and p["strength"]:
            l, t, r, b = _found(s, step["find"])[0]["box"]
            p["light"] = [(l + r) / 2, (t + b) / 2]
            _said.append(f'the light was aimed at "{str(step["find"])[:60]}", found at {_where([l, t, r, b])}')
        out, label = viper_ai.apply(s, "relight", p, {}, report)
    elif do == "face_retouch":
        viper_ai.prepare(s, "face", report)
        p = {k: _pct(step.get(k)) for k in ("skin", "eyes", "teeth", "lips")}
        p.update({k: _pct(step.get(k), 0.0, -1.0) for k in ("complexion", "beard")})
        if not any(p.values()):
            raise ViperError("face_retouch needs at least one amount: skin, eyes, teeth, lips (0 to 100), complexion or beard (-100 to 100).")
        out, label = viper_ai.apply(s, "face", p, {}, report)
    elif do == "selective_adjust":
        vals = _adjust(step)
        if not vals:
            raise ViperError("selective_adjust needs at least one setting, such as saturation.")
        target = step.get("target") or ("" if step.get("find") else "subject")
        if isinstance(target, str) and target.lower() in ("subject", "background", "foreground", "main subject", "the subject", "the background"):
            target = "background" if "background" in target.lower() else "subject"
            sel = _subject(s).astype(np.float32) / 255.0
            if target.lower() == "background":
                sel = 1.0 - sel
        else:
            sel = _target(s, step, "target")[0].astype(np.float32) / 255.0
        if step.get("except"):                             # everything BUT the target
            sel = 1.0 - sel
        rgb, alpha = viper_ai._split(s.img)
        out, label = viper_ai._join(viper_ai._selective(rgb, sel, vals, {}), alpha), "Selective adjust"
    elif do == "keep_only":
        m = _target(s, step)[0]
        rgb, alpha = viper_ai._split(s.img)
        if alpha is not None:
            m = np.rint(alpha.astype(np.float32) * m.astype(np.float32) / 255.0).astype(np.uint8)
        out, label = viper_ai._join(rgb, m), "Cut out"
    elif do == "erase":
        viper_ai._need(["lama"])
        rgb, alpha = viper_ai._split(s.img)
        H, W = rgb.shape[:2]
        if step.get("box"):
            l, t, r, bt = step["box"]
            m = np.zeros((H, W), np.uint8)
            m[int(min(t, bt) * H):max(int(min(t, bt) * H) + 1, int(math.ceil(max(t, bt) * H))),
              int(min(l, r) * W):max(int(min(l, r) * W) + 1, int(math.ceil(max(l, r) * W)))] = 255
        else:
            m = _target(s, step)[0]
            if (step.get("find") or isinstance(step.get("at"), str)) and float((m >= 128).mean()) > 0.3 and not step.get("big"):
                said = _said.pop() if _said else ""
                raise ViperError("Nothing was erased: " + said + ". That is too much of the picture to erase cleanly and it may be "
                                 "the wrong thing. Try other words, ask the user to point at it, or add \"big\": true to the step "
                                 "if the user really means that large thing.")
        if float((m >= 128).mean()) > 0.6:
            raise ViperError("That would erase most of the picture. Pick a smaller thing.")
        viper_ai._focus("blemish")
        out = viper_ai._worker.call("erase" if step.get("box") else "erase_thing", rgb, m.astype(np.float32) / 255.0, report=report)
        out, label = viper_ai._join(out, alpha), "Erase"
    elif do == "background":
        from PIL import ImageColor
        word = str(step.get("color") or step.get("colour") or step.get("fill") or step.get("to") or "white").strip()
        try:
            colour = ImageColor.getrgb(word)[:3]
        except ValueError:
            raise ViperError(f'background needs a colour name or hex code such as "white" or "#1e90ff" (got "{word[:30]}"). '
                             "It can only put a plain colour behind the subject, not another picture.") from None
        rgb, alpha = viper_ai._split(s.img)
        if alpha is None or int(alpha.min()) == 255:             # nothing is see-through yet: cut the subject out first
            alpha = _subject(s)
            _said.append("the background was found automatically (everything that is not the main subject)")
        a = alpha.astype(np.float32)[..., None] / 255.0
        flat = np.rint(rgb.astype(np.float32) * a + np.array(colour, np.float32) * (1.0 - a)).astype(np.uint8)
        out, label = Image.fromarray(flat, "RGB"), "Background colour"
    elif do == "remove_text":
        viper_ai.prepare(s, "removetext", report)
        if step.get("at"):
            q = viper_ai._find_text(s, *_pt(step["at"]))
            quads = [q] if q else []
        else:
            prev = viper_ai._preview(s)
            ph, pw = prev.shape[:2]
            quads = [[[px / pw, py / ph] for px, py in q] for q in viper_ai._worker.call("detect_text", prev)][:60]
            words = str(step.get("find") or "").strip()
            if quads and words and not re.fullmatch(r"(all |the |any |every )*(text|writing|words?|letters?|captions?|lettering|watermarks?)( in it)?", words.lower()):
                # Writing ON a named thing ("the sign"): only the pieces whose centre lies on it.
                l, t, r, b = _found(s, words)[0]["box"]
                quads = [q for q in quads if l <= sum(pt[0] for pt in q) / len(q) <= r and t <= sum(pt[1] for pt in q) / len(q) <= b]
                _said.append(f'only writing on "{words[:60]}" (found at {_where([l, t, r, b])}) was removed')
        if not quads:
            raise ViperError("No writing was found" + (" at that spot." if step.get("at") else " there." if step.get("find") else " in this picture."))
        rgb, alpha = viper_ai._split(s.img)
        out = viper_ai._worker.call("erase_quads", rgb, [viper_ai._grown_quad(q, 0.18) for q in quads], report=report)
        out, label = viper_ai._join(out, alpha), f"Remove text ({len(quads)} found)"
    else:
        raise ViperError(f"Unknown step \"{do or '?'}\".")
    if out.size == s.img.size and out.mode == s.img.mode and out.tobytes() == s.img.tobytes():
        raise ViperError("That step changed nothing: the picture is the same as before it"
                         + (" (the amounts were too small, or only vignette was given, which a selective adjust ignores)." if do == "selective_adjust" else "."))
    keep = viper_ai.keep_after_apply(s, "cutout") if do == "keep_only" else {}
    s.commit(out, label.split(" (")[0])
    s.cache.update(keep)
    return label


def _thumb(img) -> np.ndarray:
    small = img.convert("RGB").resize((256, 256), Image.BILINEAR)
    return np.asarray(small).astype(np.float32)


def snapshot(s: viper.Session):
    """What is needed to say afterwards how much a run of steps changed the picture."""
    with s.lock:
        img = s.img
    alpha = float((np.asarray(img.getchannel("A").resize((64, 64))) < 128).mean()) if img.mode == "RGBA" else 0.0
    return {"rgb": _thumb(img), "size": img.size, "clear": alpha}


def change_report(before: dict, s: viper.Session, moved_parts: bool = False) -> str:
    """Measured, not seen: how the picture differs from before the steps. Demi cannot see the picture, so
    this is how she knows whether an edit did much, little, or too much."""
    after = snapshot(s)
    a, b = before["rgb"], after["rgb"]
    lum = np.array([0.299, 0.587, 0.114], np.float32)
    la, lb = a @ lum, b @ lum
    out = []
    same_shape = abs(before["size"][0] / before["size"][1] - after["size"][0] / after["size"][1]) < 0.01
    if same_shape and not moved_parts:        # after a turn, flip or crop every pixel "changed": that says nothing
        moved = float((np.abs(a - b).max(2) > 10).mean()) * 100
        if moved < 0.4 and after["clear"] - before["clear"] < 0.004:
            out.append("almost nothing in the picture changed (under half a percent of it); if the user expected a visible change, "
                       "say so honestly or try a stronger setting")
        elif moved < 99.5:
            ys, xs = np.nonzero(np.abs(a - b).max(2) > 10)
            if moved < 35 and len(xs):
                out.append(f"{moved:.0f} percent of the picture changed, around {round(float(xs.mean()) / 2.56)} percent from the left, "
                           f"{round(float(ys.mean()) / 2.56)} from the top")
            else:
                out.append(f"{moved:.0f} percent of the picture changed")
    d = float(lb.mean() - la.mean()) / 2.55
    if abs(d) >= 3:
        out.append(f"overall brightness went {'up' if d > 0 else 'down'} from {la.mean() / 2.55:.0f} to {lb.mean() / 2.55:.0f} out of 100")
    sat = lambda x: float(((x.max(2) - x.min(2)) / np.maximum(x.max(2), 1)).mean()) * 100
    sa, sb = sat(a), sat(b)
    if abs(sb - sa) >= 4:
        out.append(f"colour strength went from {sa:.0f} to {sb:.0f} out of 100")
    blown_a, blown_b = float((la > 250).mean()) * 100, float((lb > 250).mean()) * 100
    black_a, black_b = float((la < 5).mean()) * 100, float((lb < 5).mean()) * 100
    if blown_b - blown_a > 4:
        out.append(f"WARNING: {blown_b:.0f} percent of it is now pure white (was {blown_a:.0f}); bright detail was lost, so the step was "
                   "probably too strong: undo and use less")
    if black_b - black_a > 6 and after["clear"] <= before["clear"] + 0.004:
        out.append(f"WARNING: {black_b:.0f} percent of it is now pure black (was {black_a:.0f}); dark detail was lost, so the step was "
                   "probably too strong: undo and use less")
    if after["clear"] - before["clear"] > 0.004:
        out.append(f"{after['clear'] * 100:.0f} percent of it is now see-through")
    if not out:
        return ""
    return " Measured afterwards: " + "; ".join(out) + "."


def run(s: viper.Session, steps, report) -> tuple[list[str], str]:
    """Do the steps in order. Returns (what was done, what was skipped or why it stopped early, or "")."""
    if not isinstance(steps, list) or not steps:
        raise ViperError("Give at least one step. " + STEPS_HELP)
    done: list[str] = []
    notes: list[str] = []
    for i, step in enumerate(steps[:MAX_STEPS]):
        if isinstance(step, str):
            step = {"do": step}
        if not isinstance(step, dict):
            notes.append(f"Step {i + 1} was not understood, so the steps after it were not done.")
            break
        name = step.get("do") or "?"
        del _said[:]
        try:
            done.append(one(s, step, report))
            if _said:
                notes.append(f"In step {i + 1}, " + "; ".join(_said) + ".")
        except (ViperError, viper_ops.OpError) as e:
            msg = str(e)
            if msg.startswith(("No ", "Nothing was found", "Nothing was erased", "There is nothing to undo", "That step changed nothing")):       # nothing to fix is not a failure: carry on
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
        except Exception as e:                      # the steps before it are in the picture: the answer must still say so
            logger.exception("A picture step failed")
            notes.append(f"Step {i + 1} ({name}) failed ({type(e).__name__}) and was not done, and neither were the steps after it.")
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
