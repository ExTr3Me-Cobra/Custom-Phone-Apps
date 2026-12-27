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
    "\"dog\") works instead: the editor looks for it in the picture. Use this when the user names a thing and did not point. "
    "When there are several, say which by place: \"coin top left\", \"tower far left\", \"biggest tree\". For a PART of a person "
    "or thing name the part (\"face\", \"hair\", \"cup handle\"), never \"subject\" or a guessed spot.\n"
    "selective_adjust: target \"subject\", \"background\", [x, y] (the thing at that spot) or find, then the adjust settings; "
    "add \"except\": true to change everything BUT the target (black and white except one thing = ONE step: "
    "find that thing, saturation -100, except true; do not desaturate the whole picture first).\n"
    "keep_only: at [x, y] or find: cut out that thing, the rest becomes see-through.\n"
    "erase: at [x, y] or find: remove that thing and fill the gap (with find, \"all\": true removes every one found). "
    "For find, use one or two plain words for the thing itself (\"rocket\", \"red cup\"), not a description. The answer "
    "says what was used and how sure the editor is: if it is not sure, tell the user. "
    "Or box [left, top, right, bottom].\n"
    "background: color (a name or hex code): puts a plain colour behind the subject (cuts the subject out first if needed).\n"
    "recolor: find (or at [x, y]) and color (a name or hex code): gives that thing another colour, keeping its light and shade "
    "(\"make the red car blue\"). warmth and tint cannot do this.\n"
    "auto_tone: no settings needed: fixes a faded, flat, hazy or washed-out picture from measurements (black point, white "
    "point, midtones, colour strength). Use it instead of guessing adjust numbers; strength 0-100 for less.\n"
    "point_at: find (or at [x, y]), text optional, color: draws an arrow to that thing and writes the label beside it.\n"
    "count: find \"words\": changes nothing, says how many of that thing the editor finds.\n"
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


_WRITING = r"(all |the |any |every )*(text|writing|words?|letters?|lettering|watermarks?|captions?|titles?|headings?|headlines?|subtitles?|labels?)"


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


_POS = (            # where among several: the words, and which one they mean
    ("tl", r"\b(?:top|upper)[\s-]*left\b|\bleft[\s-]*(?:top|upper)\b"),
    ("tr", r"\b(?:top|upper)[\s-]*right\b|\bright[\s-]*(?:top|upper)\b"),
    ("bl", r"\b(?:bottom|lower)[\s-]*left\b|\bleft[\s-]*(?:bottom|lower)\b"),
    ("br", r"\b(?:bottom|lower)[\s-]*right\b|\bright[\s-]*(?:bottom|lower)\b"),
    ("l", r"\bleft[\s-]*most\b|\bleft\b"),
    ("r", r"\bright[\s-]*most\b|\bright\b"),
    ("t", r"\b(?:top|upper|uppermost|highest)\b"),
    ("b", r"\b(?:bottom|lower|lowest)\b"),
    ("c", r"\b(?:middle|centre|center|central)\b"),
    ("big", r"\b(?:biggest|largest)\b"),
    ("small", r"\b(?:smallest|tiniest)\b"),
)
_POS_WORDS = {"tl": "top left", "tr": "top right", "bl": "bottom left", "br": "bottom right", "l": "far left", "r": "far right",
              "t": "top", "b": "bottom", "c": "middle", "big": "biggest of them", "small": "smallest of them"}
_FILLER = r"\b(?:in|on|at|to|of|the|a|an|one|that|which|is|side|corner|edge|part|picture|image|photo|frame|far|very|hand|most|near|from|its)\b"


def _split_pos(words: str) -> tuple[str, str]:
    """"coin in the top left corner" -> ("coin", "tl"). No position word -> (words, "")."""
    w = " " + str(words).lower() + " "
    for key, rx in _POS:
        m = re.search(rx, w)
        if m:
            rest = " ".join(re.sub(_FILLER, " ", w[:m.start()] + " " + w[m.end():]).split())
            return rest, key
    return str(words), ""


def _hits(s, words: str, limit: int = 6, least: float = 0.3) -> list:
    return viper_ai._worker.call("find", viper_ai._preview(s), str(words), limit, least)


def _centre(box):
    return (box[0] + box[2]) / 2, (box[1] + box[3]) / 2


def _area(box) -> float:
    return max(0.0, box[2] - box[0]) * max(0.0, box[3] - box[1])


def _singles(hits: list) -> list:
    """Without the boxes that only hold several of the others (the whole group of coins, not a coin)."""
    out = []
    for h in hits:
        l, t, r, b = h["box"]
        held = sum(1 for o in hits if o is not h and l <= _centre(o["box"])[0] <= r and t <= _centre(o["box"])[1] <= b)
        if held < 2:
            out.append(h)
    return out or hits


def _by_pos(hits: list, pos: str) -> dict:
    corner = {"tl": (0, 0), "tr": (1, 0), "bl": (0, 1), "br": (1, 1), "c": (0.5, 0.5)}
    if pos in corner:
        cx, cy = corner[pos]
        return min(hits, key=lambda h: math.hypot(_centre(h["box"])[0] - cx, _centre(h["box"])[1] - cy))
    key = {"l": lambda h: _centre(h["box"])[0], "r": lambda h: -_centre(h["box"])[0], "t": lambda h: _centre(h["box"])[1],
           "b": lambda h: -_centre(h["box"])[1], "big": lambda h: -_area(h["box"]), "small": lambda h: _area(h["box"])}[pos]
    return min(hits, key=key)


def _part(s, words: str, whole: dict):
    """"cup handle" often comes back as the whole cup. If the last word alone ("handle") is found as a
    clearly smaller thing inside it, that is what was meant."""
    low = str(words).lower()
    if " of " in low:
        head = low.split(" of ", 1)[0]
    else:
        head = (re.findall(r"[a-z][a-z'-]+", low) or [""])[-1]
    head = " ".join(t for t in head.split() if t not in ("the", "a", "an"))
    if not head or head == " ".join(low.split()) or _area(whole["box"]) < 0.02:
        return None
    l, t, r, b = whole["box"]
    best = None
    for c in _hits(s, head, 6, 0.25):
        cx, cy = _centre(c["box"])
        if l <= cx <= r and t <= cy <= b and _area(c["box"]) < 0.45 * _area(whole["box"]) and (best is None or c["score"] > best["score"]):
            best = c
    if best is None:
        return None
    _said.append(f'"{str(words)[:60]}" first came back as the whole thing; the editor took the smaller "{head}" inside it instead')
    return dict(best, score=max(best["score"], SURE))


def _whole_named(s, words: str, m: np.ndarray) -> bool:
    """Do the words name the whole selected thing ("woman", "red car"), or a part of it the editor could
    not single out ("cup handle" that came back as the cup)? Only a whole thing may be erased as "big"."""
    toks = [t for t in re.findall(r"[a-z][a-z'-]+", _split_pos(words)[0].lower()) if t not in ("the", "a", "an")]
    if len(toks) < 2:
        return True
    ys, xs = np.nonzero(m >= 128)
    if not len(xs):
        return False
    H, W = m.shape[:2]
    box = [xs.min() / W, ys.min() / H, (xs.max() + 1) / W, (ys.max() + 1) / H]
    for c in _hits(s, toks[-1], 6, 0.3):
        l, t, r, b = max(box[0], c["box"][0]), max(box[1], c["box"][1]), min(box[2], c["box"][2]), min(box[3], c["box"][3])
        inter = max(0.0, r - l) * max(0.0, b - t)
        if inter / max(1e-6, _area(box) + _area(c["box"]) - inter) > 0.5:
            return True
    return False


def _found(s, words: str, every: bool = False) -> list:
    """Boxes of the named thing, surest first. "the coin top left" picks by place among all the coins."""
    viper_ai._need(["finder"])
    viper_ai._worker.use = ["finder", "sam_enc", "sam_dec", "lama"]
    words = re.sub(r"^\s*(?:find|locate|select)\s+(?:the\s+)?", "", str(words), flags=re.I) or str(words)
    noun, pos = _split_pos(words)
    if pos and noun:
        many = _singles([h for h in _hits(s, noun, 40, 0.3) if h["score"] >= 0.35])
        if len(many) >= 2:
            pick = _by_pos(many, pos)
            _said.append(f'of {len(many)} things that look like "{noun[:40]}", the editor took the one at the {_POS_WORDS[pos]}')
            return [dict(pick, score=max(pick["score"], SURE))]
        if len(many) == 1:
            return many
    hits = _hits(s, words)
    if not hits:
        raise ViperError(f'Nothing was found that looks like "{str(words)[:60]}". Try other words, or ask the user to point at it.')
    part = _part(s, words, hits[0])              # also with "all": a part is one thing
    if part:
        return [part]
    return hits if every else hits[:1]


def _counted(s, words: str) -> list:
    viper_ai._need(["finder"])
    viper_ai._worker.use = ["finder", "sam_enc", "sam_dec", "lama"]
    noun = _split_pos(words)[0] or str(words)
    return _singles([h for h in _hits(s, noun, 60, 0.3) if h["score"] >= 0.35])


def _is_graphic(s) -> bool:
    """A chart, drawing or screenshot: dead-flat smooth areas in a picture that was not saved as JPEG."""
    if s.source_format == "JPEG":
        return False
    try:
        return float(viper_ai._worker.call("stats", viper_ai._preview(s))["noise"]) < 0.2
    except Exception:
        return False


def _auto_tone(rgb: np.ndarray, strength: float = 1.0) -> np.ndarray:
    """Black point, white point, midtones and colour strength set from what is measured in the picture."""
    x = rgb.astype(np.float32) / 255.0
    wts = np.array([0.299, 0.587, 0.114], np.float32)
    luma = x @ wts
    lo, hi = (float(v) for v in np.percentile(luma, [0.5, 99.5]))
    if hi - lo < 0.04:
        raise ViperError("auto_tone did nothing: the picture is one flat tone.")
    y = np.clip((x - lo) / (hi - lo), 0.0, 1.0)
    med = float(np.median(y @ wts))
    gamma = 1.0
    if med > 0.58 or med < 0.4:
        gamma = float(np.clip(math.log(0.5) / math.log(min(0.98, max(0.02, med))), 0.65, 1.6))
        y = y ** gamma
    chroma = float((y.max(2) - y.min(2)).mean())
    boost = 1.0
    if 0.03 < chroma < 0.2:                      # faded colour, but not a black-and-white picture
        boost = min(1.6, 0.22 / chroma)
        grey = (y @ wts)[..., None]
        y = np.clip(grey + (y - grey) * boost, 0.0, 1.0)
    if lo < 0.03 and hi > 0.97 and gamma == 1.0 and boost == 1.0:
        raise ViperError("auto_tone did nothing: this picture already uses the full range from black to white, its midtones "
                         "are balanced and its colour is not faded. For a change of taste use adjust.")
    out = x + (y - x) * float(np.clip(strength, 0.0, 1.0))
    return np.rint(np.clip(out, 0.0, 1.0) * 255.0).astype(np.uint8)


def _recolour(rgb: np.ndarray, sel: np.ndarray, colour) -> np.ndarray:
    """Give the selected thing another colour, keeping its light and shade. Parts of it that have a
    different colour (a badge on a jacket) or none (white straps) are left alone."""
    import cv2
    hsv = cv2.cvtColor(np.ascontiguousarray(rgb), cv2.COLOR_RGB2HSV).astype(np.float32)        # H 0..180, S and V 0..255
    th, ts, tv = (float(v) for v in cv2.cvtColor(np.uint8([[list(colour)]]), cv2.COLOR_RGB2HSV)[0, 0])
    inside = sel > 0.5
    if not inside.any():
        raise ViperError("Nothing was selected to recolour.")
    strong = inside & (hsv[..., 1] > 40) & (hsv[..., 2] > 30)
    grey_thing = int(strong.sum()) < 0.08 * int(inside.sum())
    if grey_thing:
        w = sel.astype(np.float32)
        med_s, med_v = 1.0, float(np.median(hsv[..., 2][inside]))
    else:
        ang = hsv[..., 0][strong] * (math.pi / 90.0)
        dom = (math.degrees(math.atan2(float(np.sin(ang).mean()), float(np.cos(ang).mean()))) % 360.0) / 2.0
        dist = np.abs(hsv[..., 0] - dom)
        dist = np.minimum(dist, 180.0 - dist)
        w = np.clip((40.0 - dist) / 18.0, 0.0, 1.0) * np.clip((hsv[..., 1] - 25.0) / 30.0, 0.0, 1.0) * sel.astype(np.float32)
        med_s, med_v = float(np.median(hsv[..., 1][strong])), float(np.median(hsv[..., 2][strong]))
    new = hsv.copy()
    lift = float(np.clip((tv / 255.0) / max(0.05, med_v / 255.0), 0.4, 1.7)) ** 0.75
    if ts < 30:                                  # to white, grey or black: the colour goes, the light changes
        new[..., 1] = 0.0
    else:
        new[..., 0] = th
        new[..., 1] = np.clip(ts * 0.85 + (hsv[..., 1] - med_s) * 0.6, 0.0, 255.0) if not grey_thing else ts * 0.8
    new[..., 2] = np.clip(hsv[..., 2] * lift, 0.0, 255.0)
    painted = cv2.cvtColor(np.clip(new, 0, 255).astype(np.uint8), cv2.COLOR_HSV2RGB).astype(np.float32)
    w = cv2.GaussianBlur(w, (0, 0), 1.0)[..., None]
    return np.rint(rgb.astype(np.float32) * (1.0 - w) + painted * w).astype(np.uint8)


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
                 f'{_where(hits[0]["box"])}, covering {round(float((m >= 128).mean()) * 100)} percent of the picture; it is {sure}'
                 + (" (a part such as a face sits where the editor found it, not at the centre of the whole person or thing: "
                    "keep this, do not swap it for a spot of your own)" if sure == "sure" and float((m >= 128).mean()) < 0.06 else ""))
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
        tips.append("auto_tone for the washed-out look (it sets black, white and midtones from measurements, which works better "
                    "than guessed adjust amounts); fix_exposure is the AI alternative")
    if st["contrast"] < 11 and not (b > 66 or st["bright"] > 6):
        tips.append("auto_tone for the flat, faded look")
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
    if do == "count":
        if not step.get("find"):
            raise ViperError('count needs the words for the thing to count: {"do": "count", "find": "coin"}.')
        many = _counted(s, step["find"])
        if not many:
            return f'Counted (nothing changed): the editor finds nothing that looks like "{str(step["find"])[:60]}"'
        return (f'Counted (nothing changed): the editor finds {len(many)} thing{"s" if len(many) != 1 else ""} that look like '
                f'"{str(step["find"])[:60]}"' + ("" if len(many) > 4 else ": " + "; ".join(_where(h["box"]) for h in many))
                + ". This is the editor's own count from the picture: say \"I count " + str(len(many)) + "\", and that small, "
                "overlapping or half-hidden ones can be missed")
    if do == "shape" and str(step.get("kind") or "") in ("arrow", "line"):
        same = all(isinstance(step.get(a), (int, float)) and isinstance(step.get(b), (int, float)) and abs(step[a] - step[b]) < 0.01
                   for a, b in (("x1", "x2"), ("y1", "y2")))
        if step.get("find") and step.get("kind") == "arrow":
            do = "point_at"
        elif same:
            raise ViperError("That arrow starts and ends at the same spot, so nothing would show. To point at a named thing use "
                             '{"do": "point_at", "find": "spoon", "text": "spoon"}: the editor finds it and draws the arrow and label.')
    if do == "point_at":
        if step.get("find"):
            hit = _found(s, step["find"])[0]
            if hit["score"] < SURE:
                raise ViperError(f'Nothing was found that clearly looks like "{str(step["find"])[:60]}". Try other words, or ask the user to point at it.')
            box = hit["box"]
            _said.append(f'the arrow points at "{str(step["find"])[:60]}", found at {_where(box)}')
        elif step.get("at"):
            x, y = _pt(step["at"])
            box = [x - 0.01, y - 0.01, x + 0.01, y + 0.01]
        else:
            raise ViperError('point_at needs the thing to point at: "find": "spoon", or "at": [x, y].')
        W, H = img.size
        short = min(W, H)
        cx, cy = _centre(box)
        hw, hh = (box[2] - box[0]) / 2, (box[3] - box[1]) / 2
        length, room = 0.17 * short, 0.09 * short
        best = None
        for dx, dy in ((1, -1), (-1, -1), (1, 1), (-1, 1), (0, -1), (1, 0), (-1, 0), (0, 1)):
            n = math.hypot(dx, dy)
            ux, uy = dx / n, dy / n
            tip = (cx + ux * hw * 0.55, cy + uy * hh * 0.55)
            tail = (tip[0] + ux * length / W, tip[1] + uy * length / H)
            lab = (tail[0] + ux * room / W, tail[1] + uy * room / H)
            ok = (0.06 <= lab[0] <= 0.94 and 0.06 <= lab[1] <= 0.94, 0.02 <= tail[0] <= 0.98 and 0.02 <= tail[1] <= 0.98)
            if best is None or ok > best[0]:
                best = (ok, tip, tail, lab)
            if all(ok):
                break
        _, tip, tail, lab = best
        colour = step.get("color") or step.get("colour") or "#ff3b30"
        out = viper_ops.run(img, {"op": "shape", "kind": "arrow", "x1": tail[0], "y1": tail[1], "x2": tip[0], "y2": tip[1],
                                  "color": colour, "width": step.get("width") or 0.014})
        words = str(step.get("text") or step.get("label") or "").strip()
        if words:
            out = viper_ops.run(out, {"op": "text", "text": words, "x": min(0.92, max(0.08, lab[0])), "y": min(0.94, max(0.06, lab[1])),
                                      "size": step.get("size") or 0.055, "color": colour, "bold": True, "outline": "#ffffff"})
        s.commit(out, "Point at")
        return "arrow" + (" and label" if words else "")
    if do in ("denoise", "jpeg_cleanup", "low_light", "fix_exposure", "deblur", "auto_tone") and not step.get("force") and _is_graphic(s):
        raise ViperError(f"{do} was not run: this picture is a graphic, chart, drawing or screenshot, not a photo, and photo repair "
                         "would only tint or soften it. It has no noise, blur or exposure fault to repair. Do NOT run adjust or any "
                         "other step in its place: stop, tell the user it is a clean graphic with nothing to repair, and ask "
                         'what exactly they want changed. Only if the user insists on this step, add "force": true.')
    if do == "auto_tone":
        rgb, alpha = viper_ai._split(img)
        out = viper_ai._join(_auto_tone(rgb, _pct(step.get("strength"), 1.0)), alpha)
        s.commit(out, "Auto tone")
        return "auto tone"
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
            cw, ch = round((1 - (box[2] - box[0])) * 100), round((1 - (box[3] - box[1])) * 100)
            if step.get("ratio") and max(cw, ch) >= 15:
                _said.append(f"the crop cut away {max(cw, ch)} percent of the picture's {'width (both sides)' if cw >= ch else 'height (top and bottom)'}; "
                             "whatever was there is gone, so tell the user that plainly"
                             + (", and that on a chart or screenshot this cuts into the content" if _is_graphic(s) else ""))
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
            _said.append("\"except\" was set, so everything BUT that thing was changed and the thing itself was left as it "
                         "is (to change the thing itself, leave \"except\" out)")
        rgb, alpha = viper_ai._split(s.img)
        out, label = viper_ai._join(viper_ai._selective(rgb, sel, vals, {}), alpha), "Selective adjust"
    elif do == "keep_only":
        m = _target(s, step)[0]
        rgb, alpha = viper_ai._split(s.img)
        if alpha is not None:
            m = np.rint(alpha.astype(np.float32) * m.astype(np.float32) / 255.0).astype(np.uint8)
        out, label = viper_ai._join(rgb, m), "Cut out"
    elif do == "erase" and re.fullmatch(_WRITING, str(step.get("find") or "").lower().strip()):
        # Writing is taken out by the text remover, which follows the letters; the object eraser would take a guess.
        generic = re.fullmatch(r"(all |the |any |every )*(text|writing|words?|letters?|lettering|watermarks?)", str(step["find"]).lower().strip())
        _said.append("writing is removed with remove_text, so that was used")
        return one(s, {"do": "remove_text"} if generic else {"do": "remove_text", "find": step["find"]}, report)
    elif do == "recolor":
        from PIL import ImageColor
        word = str(step.get("color") or step.get("colour") or step.get("to") or step.get("into") or "").strip()
        try:
            colour = ImageColor.getrgb(word)[:3]
        except ValueError:
            raise ViperError(f'recolor needs "color": a colour name or hex code such as "blue" or "#1e90ff" (got "{word[:30]}").') from None
        target = step.get("target")
        if isinstance(target, str) and target.lower() in ("subject", "main subject", "the subject", "foreground"):
            sel = _subject(s)
        elif step.get("find") or target is not None or step.get("at") is not None:
            sel = _target(s, step, "target" if target is not None else "at")[0]
        else:
            raise ViperError('recolor needs the thing to recolour: "find": "jacket", or "at": [x, y].')
        rgb, alpha = viper_ai._split(s.img)
        out, label = viper_ai._join(_recolour(rgb, sel.astype(np.float32) / 255.0, colour), alpha), "Recolour"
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
            named = str(step.get("find") or (step.get("at") if isinstance(step.get("at"), str) else "") or "")
            big_ok = bool(step.get("big")) and _whole_named(s, named, m)
            if named and float((m >= 128).mean()) > 0.15 and not big_ok:
                said = _said.pop() if _said else ""
                wide = len(re.findall(r"[A-Za-z]+", str(step.get("find") or step.get("at") or ""))) >= 2
                raise ViperError("Nothing was erased: " + said + ". That is too much of the picture to erase cleanly and it may be "
                                 "the wrong thing. " + (
                                     "The words name a part or one of several, and the editor could not single it out: try the "
                                     "part's own word alone, or ask the user to point at it. Do not force it." if wide else
                                     "Try other words, ask the user to point at it, or add \"big\": true to the step if the "
                                     "user really means that large thing."))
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


def change_report(before: dict, s: viper.Session, moved_parts: bool = False, meant_flat: bool = False) -> str:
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
    def lost(now, was):
        """Did the newly clipped part hold detail before? A flat grey that became black (a washed-out
        picture getting its black back) lost nothing."""
        new = now & ~was
        if int(new.sum()) < 40 or la.shape != lb.shape:
            return True
        lo, hi = np.percentile(la[new], [5, 95])
        return float(hi - lo) > 18.0

    if meant_flat:                               # a plain background or a new colour was asked for
        blown_b, black_b = blown_a, black_a
    if blown_b - blown_a > 4 and not lost(lb > 250, la > 250):
        blown_b = blown_a
    if black_b - black_a > 6 and not lost(lb < 5, la < 5):
        black_b = black_a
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
