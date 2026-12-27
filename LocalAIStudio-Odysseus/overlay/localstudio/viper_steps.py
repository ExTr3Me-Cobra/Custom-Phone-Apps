"""Tidy one of Demi's picture steps before it runs.

A local model words the same step many ways: "remove_bg" for remove_background, "temperature" for
warmth, percent where a fraction is meant, "true" as text. Every one of those used to end in an
error, or worse, in a different edit that was then reported as done. tidy() turns what was sent
into the one form the editor understands, and says so when it had to guess.

Pure: no picture, no model. tidy(step) -> (step, notes).
"""
from __future__ import annotations

import json
import math
import re

ADJUST_KEYS = ("brightness", "exposure", "contrast", "highlights", "shadows", "saturation", "warmth", "tint",
               "sharpness", "vignette")
STEPS = ("adjust", "rotate", "flip", "straighten", "crop", "resize", "text", "shape", "remove_background",
         "restore_faces", "denoise", "deblur", "jpeg_cleanup", "low_light", "fix_exposure", "upscale", "red_eye",
         "portrait_blur", "relight", "face_retouch", "selective_adjust", "keep_only", "erase", "find", "look",
         "remove_text", "background", "recolor", "auto_tone", "point_at", "count", "undo", "revert")


class StepError(Exception):
    """A step that cannot be understood, in words for the model."""


_STEP_ALIASES = {
    "remove_bg": "remove_background", "background_removal": "remove_background", "bg_remove": "remove_background",
    "remove_background_ai": "remove_background", "cutout_subject": "remove_background", "transparent_background": "remove_background",
    "enhance": "look", "auto_enhance": "look", "auto": "look", "fix": "look", "improve": "look",
    "describe": "look", "analyze": "look", "analyse": "look", "inspect": "look", "measure": "look", "info": "look",
    "locate": "find", "detect": "find", "where": "find", "search": "find",
    "blur": "portrait_blur", "blur_background": "portrait_blur", "background_blur": "portrait_blur", "bokeh": "portrait_blur",
    "portrait": "portrait_blur", "depth_blur": "portrait_blur",
    "noise_reduction": "denoise", "remove_noise": "denoise", "denoise_ai": "denoise", "reduce_noise": "denoise",
    "unblur": "deblur", "sharpen_ai": "deblur", "remove_blur": "deblur",
    "super_resolution": "upscale", "enlarge": "upscale", "upsample": "upscale", "upscale_2x": "upscale", "upscale_4x": "upscale",
    "fix_faces": "restore_faces", "face_restore": "restore_faces", "enhance_faces": "restore_faces", "restore_face": "restore_faces",
    "retouch": "face_retouch", "smooth_skin": "face_retouch", "beautify": "face_retouch", "retouch_face": "face_retouch",
    "remove": "erase", "remove_object": "erase", "delete": "erase", "inpaint": "erase", "erase_object": "erase",
    "object_removal": "erase", "remove_thing": "erase",
    "remove_watermark": "remove_text", "erase_text": "remove_text", "delete_text": "remove_text",
    "add_text": "text", "caption": "text", "write": "text", "label": "text", "watermark": "text", "write_text": "text",
    "draw": "shape", "draw_shape": "shape", "add_shape": "shape",
    "mirror": "flip", "scale": "resize", "downscale": "resize", "shrink": "resize",
    "isolate": "keep_only", "extract": "keep_only", "cut_out": "keep_only", "cutout": "keep_only", "keep": "keep_only",
    "select": "selective_adjust", "local_adjust": "selective_adjust", "adjust_area": "selective_adjust",
    "adjust_selective": "selective_adjust",
    "lighting": "relight", "light": "relight", "brighten_face": "relight",
    "redeye": "red_eye", "remove_red_eye": "red_eye", "fix_red_eye": "red_eye",
    "dejpeg": "jpeg_cleanup", "deblock": "jpeg_cleanup", "jpeg_fix": "jpeg_cleanup", "compression_cleanup": "jpeg_cleanup",
    "jpeg": "jpeg_cleanup", "remove_artifacts": "jpeg_cleanup",
    "lowlight": "low_light", "night": "low_light", "brighten_dark": "low_light",
    "auto_exposure": "fix_exposure", "exposure_fix": "fix_exposure", "dehaze": "fix_exposure",
    "reset": "revert", "restore_original": "revert", "original": "revert",
    "level": "straighten", "deskew": "straighten",
    "recolour": "recolor", "change_color": "recolor", "change_colour": "recolor", "color_change": "recolor",
    "colour_change": "recolor", "hue": "recolor", "hue_shift": "recolor", "tint_object": "recolor", "repaint": "recolor",
    "auto_levels": "auto_tone", "levels": "auto_tone", "auto_contrast": "auto_tone", "autotone": "auto_tone",
    "auto_enhance": "auto_tone", "punch": "auto_tone", "pop": "auto_tone", "defade": "auto_tone", "dehaze": "auto_tone",
    "normalize": "auto_tone", "normalise": "auto_tone", "auto_fix": "auto_tone", "auto_color": "auto_tone",
    "annotate": "point_at", "arrow_to": "point_at", "point_to": "point_at", "point": "point_at",
    "callout": "point_at",
    "count_objects": "count", "how_many": "count", "count_things": "count", "tally": "count",
    "fill_background": "background", "replace_background": "background", "background_color": "background",
    "background_colour": "background", "set_background": "background", "change_background": "background",
    "new_background": "background", "flatten": "background",
}
# A step that is really "adjust" with one setting: (setting, amount when none is given, sign).
_ADJUST_VERBS = {
    "brighten": ("brightness", 25, 1), "darken": ("brightness", 25, -1), "brightness": ("brightness", 25, 0),
    "contrast": ("contrast", 25, 0), "saturate": ("saturation", 25, 1), "desaturate": ("saturation", 40, -1),
    "saturation": ("saturation", 25, 0), "grayscale": ("saturation", 100, -1), "greyscale": ("saturation", 100, -1),
    "black_and_white": ("saturation", 100, -1), "bw": ("saturation", 100, -1), "monochrome": ("saturation", 100, -1),
    "sharpen": ("sharpness", 40, 1), "sharpness": ("sharpness", 40, 0), "soften": ("sharpness", 40, -1),
    "warm": ("warmth", 25, 1), "warmth": ("warmth", 25, 0), "cool": ("warmth", 25, -1),
    "exposure": ("exposure", 20, 0), "vignette": ("vignette", 40, 0), "color": ("saturation", 25, 0),
    "colour": ("saturation", 25, 0), "highlights": ("highlights", 25, 0), "shadows": ("shadows", 25, 0), "tint": ("tint", 25, 0),
}
_FIXED = {   # a step that is another step with a setting already chosen
    "flip_horizontal": ("flip", {"axis": "h"}), "flip_vertical": ("flip", {"axis": "v"}),
    "rotate_left": ("rotate", {"direction": "left"}), "rotate_right": ("rotate", {"direction": "right"}),
    "rotate_90": ("rotate", {"direction": "right"}), "rotate_180": ("rotate", {"turns": 2}),
    "arrow": ("shape", {"kind": "arrow"}), "rectangle": ("shape", {"kind": "rect"}), "circle": ("shape", {"kind": "oval"}),
    "line": ("shape", {"kind": "line"}),
}
_ADJUST_KEY_ALIASES = {"temperature": "warmth", "temp": "warmth", "sharpen": "sharpness", "clarity": "sharpness",
                       "hue": "tint", "vibrance": "saturation", "light": "brightness", "lightness": "brightness",
                       "gamma": "brightness", "color": "saturation", "colour": "saturation", "vignetting": "vignette"}
_AMOUNT_KEYS = ("amount", "value", "intensity", "level", "strength", "by", "percent")
_FIND_KEYS = ("object", "thing", "name", "what", "query", "item", "label", "words", "phrase")
_NESTED = ("settings", "values", "params", "parameters", "args", "arguments", "options")
_DO_KEYS = ("do", "op", "tool", "action", "step", "operation", "command", "function")
_SHAPE_KINDS = {"circle": "oval", "ellipse": "oval", "rectangle": "rect", "square": "rect", "box": "rect",
                "circle_outline": "oval_outline", "ellipse_outline": "oval_outline", "rectangle_outline": "rect_outline",
                "square_outline": "rect_outline", "box_outline": "rect_outline", "ring": "oval_outline", "frame": "rect_outline"}
_BLUR_STYLES = {"bokeh": "lens", "gaussian": "lens", "background": "lens", "blur": "lens", "default": "lens",
                "depth": "lens", "natural": "lens", "soft": "smooth", "radial": "zoom", "lens": "lens", "smooth": "smooth",
                "motion": "motion", "zoom": "zoom"}


def flag(v) -> bool:
    """True only for a real yes: the text "false" is not one."""
    if isinstance(v, str):
        return v.strip().lower() in ("true", "1", "yes", "on", "y")
    return bool(v)


def number(v):
    """A number from what was sent ("50%", "800px", "5 degrees", " 2x "), or None."""
    if isinstance(v, bool) or v is None:
        return None
    if isinstance(v, (int, float)):
        return float(v) if math.isfinite(v) else None
    m = re.fullmatch(r"\s*([+-]?\d+(?:\.\d+)?)\s*(%|px|pixels?|deg|degrees?|°|x|percent)?\s*", str(v).lower())
    return float(m.group(1)) if m else None


def _listy(v):
    """A list that arrived as text: "[72, 30]", "72, 30", "0.1,0.1,0.9,0.9"."""
    if not isinstance(v, str):
        return v
    t = v.strip()
    if t.startswith("["):
        try:
            return json.loads(t)
        except ValueError:
            return v
    parts = [number(p) for p in re.split(r"[,;\s]+", t.strip("() ")) if p]
    return parts if len(parts) in (2, 4) and all(p is not None for p in parts) else v


def _pair(v):
    """[x, y] as fractions, from fractions or percent, or None."""
    v = _listy(v)
    if isinstance(v, dict) and v.get("x") is not None and v.get("y") is not None:
        v = [v["x"], v["y"]]
    if not (isinstance(v, (list, tuple)) and len(v) == 2):
        return None
    x, y = number(v[0]), number(v[1])
    if x is None or y is None or x < 0 or y < 0:
        return None
    if x > 1 or y > 1 or any(isinstance(p, str) and "%" in p for p in v):
        if x > 100 or y > 100:
            raise StepError("Positions are fractions from 0 to 1 (or percent), not pixels.")
        x, y = x / 100.0, y / 100.0
    return [x, y]


def _box(v):
    """[left, top, right, bottom] as fractions, from a list, text, or a dict; or None."""
    v = _listy(v)
    if isinstance(v, dict):
        if all(v.get(k) is not None for k in ("left", "top", "right", "bottom")):
            v = [v["left"], v["top"], v["right"], v["bottom"]]
        elif all(v.get(k) is not None for k in ("x1", "y1", "x2", "y2")):
            v = [v["x1"], v["y1"], v["x2"], v["y2"]]
        elif all(v.get(k) is not None for k in ("x", "y")) and (v.get("w") or v.get("width")) and (v.get("h") or v.get("height")):
            x, y, w, h = (number(v["x"]), number(v["y"]), number(v.get("w") or v.get("width")), number(v.get("h") or v.get("height")))
            if None in (x, y, w, h):
                return None
            v = [x, y, x + w, y + h]
        else:
            return None
    if not (isinstance(v, (list, tuple)) and len(v) == 4):
        return None
    n = [number(p) for p in v]
    if any(p is None or p < 0 for p in n):
        return None
    if max(n) > 1:                                   # one decision for all four: percent
        if max(n) > 100:
            raise StepError("A box is [left, top, right, bottom] as fractions from 0 to 1 (or percent), not pixels.")
        n = [p / 100.0 for p in n]
    l, t, r, b = n
    return [min(l, r), min(t, b), max(l, r), max(t, b)]


def _name(v) -> str:
    t = re.sub(r"(?<=[a-z])(?=[A-Z])", "_", str(v or "").strip())           # removeBackground -> remove_Background
    return re.sub(r"[\s\-]+", "_", t).lower().strip("_")


def _first(step: dict, keys):
    for k in keys:
        if step.get(k) not in (None, ""):
            return step[k]
    return None


def tidy(step) -> tuple[dict, list[str]]:
    notes: list[str] = []
    if isinstance(step, str):
        step = {"do": step}
    if not isinstance(step, dict):
        raise StepError("A step is an object such as {\"do\": \"denoise\"}.")
    step = dict(step)
    if not any(step.get(k) for k in _DO_KEYS) and len(step) == 1:           # {"denoise": {"style": "natural"}}
        k, v = next(iter(step.items()))
        if _name(k) in STEPS or _name(k) in _STEP_ALIASES or _name(k) in _ADJUST_VERBS or _name(k) in _FIXED:
            step = dict(v) if isinstance(v, dict) else ({"amount": v} if number(v) is not None else {})
            step["do"] = k
    for k in _NESTED:                                                        # {"do": "adjust", "settings": {...}}
        if isinstance(step.get(k), dict):
            inner = step.pop(k)
            step = {**inner, **step}
    raw = ""
    for k in _DO_KEYS:
        if isinstance(step.get(k), str) and step[k].strip():
            raw = step[k]
            break
    if not raw:
        for k in ("name", "type"):
            if _name(step.get(k)) in STEPS or _name(step.get(k)) in _STEP_ALIASES:
                raw = step.pop(k)
                break
    do = _name(raw)
    extra: dict = {}
    if do in _FIXED:
        do, extra = _FIXED[do]
    verb = None
    if do not in STEPS and do in _ADJUST_VERBS:
        verb, do = _ADJUST_VERBS[do], "adjust"
    do = _STEP_ALIASES.get(do, do)
    if do not in STEPS:
        raise StepError(f'Unknown step "{do or "?"}". The steps are: ' + ", ".join(STEPS) + ". If none of them does "
                        "what the user asked, do not substitute one: tell the user it cannot be done here.")
    for k in _DO_KEYS:
        step.pop(k, None)
    step = {**extra, **step, "do": do}

    # a named thing, however it was called
    if do in ("erase", "keep_only", "selective_adjust", "find", "remove_text", "portrait_blur", "relight", "text",
              "recolor", "point_at", "count") and not step.get("find"):
        keys = ("object", "thing", "near", "on") if do == "text" else ("object", "thing", "item", "what", "of", "to") if do == "point_at" \
            else _FIND_KEYS + ("text", "target") if do in ("find", "count") else _FIND_KEYS
        words = _first(step, keys)
        if isinstance(words, str) and words.strip() and do != "text":
            step["find"] = words.strip()
        elif isinstance(words, str) and words.strip():
            step["find"] = words.strip()
    for k in ("all", "except", "big", "again", "bold", "shadow", "keep_subject_sharp", "force"):
        if k in step:
            step[k] = flag(step[k])
    for a, b in (("everything", "all"), ("every", "all"), ("all_matches", "all"), ("invert", "except"), ("inverse", "except"),
                 ("outside", "except"), ("exclude", "except"), ("everything_else", "except")):
        if a in step and b not in step:
            step[b] = flag(step.pop(a))

    # a spot, however it was called
    if do in ("erase", "keep_only", "remove_text", "recolor", "point_at"):
        spot = _first(step, ("at", "position", "pos", "point", "location", "center", "centre", "spot"))
        if spot is None and step.get("x") is not None and step.get("y") is not None:
            spot = [step["x"], step["y"]]
        pair = _pair(spot) if spot is not None else None
        if pair:
            step["at"] = pair
        elif isinstance(spot, str) and spot.strip() and not step.get("find"):
            step["find"] = spot.strip()[5:] if spot.lower().startswith("find:") else spot.strip()
            step.pop("at", None)
        elif isinstance(spot, dict) and spot.get("find") and not step.get("find"):
            step["find"] = str(spot["find"])
            step.pop("at", None)
    box = _first(step, ("box", "rect", "region", "area", "bbox", "bounds"))
    if box is not None and do in ("erase", "crop"):
        got = _box(box)
        if got is None:
            raise StepError('"box" must be [left, top, right, bottom] with fractions from 0 to 1.')
        step["box"] = got

    if do in ("adjust", "selective_adjust"):
        for a, b in _ADJUST_KEY_ALIASES.items():
            if a in step and b not in step and number(step[a]) is not None:
                step[b] = step.pop(a)
        if verb:
            key, default, sign = verb
            if key not in step:
                n = number(_first(step, _AMOUNT_KEYS))
                n = default if n is None else n
                step[key] = (abs(n) * sign) if sign else n
        for k in ADJUST_KEYS:
            if k in step:
                n = number(step[k])
                if n is None:
                    raise StepError(f"{k} must be a number from -100 to 100.")
                if 0 < abs(n) < 1 and n != int(n):           # 0.2 where 20 was meant
                    n *= 100
                step[k] = max(-100.0, min(100.0, n))
        known = set(ADJUST_KEYS) | {"do", "find", "target", "except", "all", "again", "at", "x", "y"} | set(_AMOUNT_KEYS) | set(_FIND_KEYS)
        unknown = [k for k in step if k not in known and number(step[k]) is not None]
        if unknown:
            notes.append("these settings do not exist and were left out: " + ", ".join(sorted(unknown))
                         + " (the settings are " + ", ".join(ADJUST_KEYS) + ")")
        if do == "selective_adjust" and not step.get("target"):
            spot = _first(step, ("at", "position", "point", "spot"))
            if spot is None and step.get("x") is not None and step.get("y") is not None:
                spot = [step["x"], step["y"]]
            if spot is not None:
                step["target"] = _pair(spot) or spot

    elif do == "rotate":
        word = _name(_first(step, ("direction", "angle", "degrees", "turns", "by")) if _first(step, ("direction", "angle", "degrees", "by")) is not None
                     else step.get("turns", "right"))
        n = number(_first(step, ("angle", "degrees", "direction", "by")))
        turns = None
        if word in ("left", "ccw", "counterclockwise", "counter_clockwise", "anticlockwise", "anti_clockwise"):
            turns = 3
        elif word in ("right", "cw", "clockwise"):
            turns = 1
        elif word in ("upside_down", "half", "around"):
            turns = 2
        elif n is not None and n % 90 == 0 and n % 360 != 0:
            turns = int(n % 360) // 90
        elif n is None and number(step.get("turns")) in (1.0, 2.0, 3.0, -1.0):
            turns = int(number(step["turns"])) % 4
        if turns is None:
            if n is not None and abs(n) <= 45:
                raise StepError("rotate turns by quarter turns only (direction left or right). For a few degrees use straighten with that angle.")
            raise StepError('rotate needs "direction": "left" or "right" (a quarter turn each), or "degrees": 180.')
        step = {"do": "rotate", "turns": turns}
    elif do == "flip":
        word = _name(_first(step, ("axis", "direction", "how", "mode")) or "h")
        if word in ("h", "horizontal", "horizontally", "sideways", "mirror", "left_right", "x", "left", "right"):
            step["axis"] = "h"
        elif word in ("v", "vertical", "vertically", "upside_down", "up_down", "y", "top_bottom", "up", "down"):
            step["axis"] = "v"
        else:
            raise StepError('flip needs "axis": "h" (mirror left-right) or "v" (upside down).')
    elif do == "straighten":
        n = number(_first(step, ("angle", "degrees", "by", "amount")))
        if n is not None:
            step["angle"] = n
    elif do == "crop":
        ratio = _first(step, ("ratio", "aspect", "aspect_ratio", "shape", "format"))
        if ratio is not None and not step.get("box"):
            word = _name(ratio)
            named = {"square": "1:1", "portrait": "4:5", "landscape": "3:2", "widescreen": "16:9", "wide": "16:9",
                     "story": "9:16", "vertical": "9:16", "banner": "3:1", "instagram": "1:1"}.get(word)
            n = number(ratio)
            step["ratio"] = named or (f"{n}:1" if n and n > 0 else str(ratio))
    elif do == "resize":
        size = _listy(step.get("size"))
        if isinstance(size, (list, tuple)) and len(size) == 2:
            step["width"], step["height"] = size
        for a, b in (("w", "width"), ("h", "height"), ("long_side", "max_side"), ("longest_side", "max_side"),
                     ("max", "max_side"), ("factor", "scale")):
            if a in step and b not in step:
                step[b] = step.pop(a)
        pct = step.get("percent")
        if pct is None and isinstance(step.get("scale"), str) and "%" in step["scale"]:
            pct = step.pop("scale")
        if number(pct) is not None:
            step["scale"] = number(pct) / 100.0
        for k in ("width", "height", "max_side", "scale"):
            if k in step:
                n = number(step[k])
                if n is None or n <= 0:
                    raise StepError(f"resize: {k} must be a number above 0.")
                step[k] = n
        if number(step.get("scale")) and step["scale"] > 8:      # 50 where 0.5 was meant
            step["scale"] = step["scale"] / 100.0
        if not any(step.get(k) for k in ("width", "height", "max_side", "scale")):
            raise StepError("resize needs width, height, max_side (pixels) or scale (0.5 = half).")
    elif do == "text":
        if not step.get("text"):
            words = _first(step, ("content", "string", "caption", "value", "label", "words", "message"))
            if words is not None:
                step["text"] = str(words)
        spot = _first(step, ("position", "pos", "at", "point", "location", "center", "centre"))
        if isinstance(spot, str) and _pair(spot) is None:
            word = _name(spot)
            where = {"top": [0.5, 0.1], "bottom": [0.5, 0.9], "center": [0.5, 0.5], "centre": [0.5, 0.5], "middle": [0.5, 0.5],
                     "top_left": [0.2, 0.1], "top_right": [0.8, 0.1], "bottom_left": [0.2, 0.9], "bottom_right": [0.8, 0.9],
                     "left": [0.2, 0.5], "right": [0.8, 0.5], "upper_left": [0.2, 0.1], "upper_right": [0.8, 0.1],
                     "lower_left": [0.2, 0.9], "lower_right": [0.8, 0.9], "top_center": [0.5, 0.1], "bottom_center": [0.5, 0.9]}.get(word)
            if where:
                step["x"], step["y"] = where
        elif spot is not None and _pair(spot):
            step["x"], step["y"] = _pair(spot)
        if step.get("x") is not None and step.get("y") is not None:
            got = _pair([step["x"], step["y"]])
            if got:
                step["x"], step["y"] = got
        size = number(_first(step, ("size", "font_size", "fontsize")))
        if size is not None:
            step["size"] = size / 100.0 if size > 1 else size
        col = _first(step, ("color", "colour", "fill", "font_color", "text_color"))
        if col is not None:
            step["color"] = col
        for k, default in (("outline", "#000000"), ("background", "#000000b0")):
            if isinstance(step.get(k), bool) or str(step.get(k)).lower() in ("true", "false", "yes", "no"):
                if flag(step[k]):
                    step[k] = default
                else:
                    step.pop(k)
    elif do == "shape":
        kind = _name(_first(step, ("kind", "shape", "type")) or "rect")
        outline = flag(step.get("outline")) or flag(step.get("hollow")) or (step.get("filled") is not None and not flag(step.get("filled")))
        kind = _SHAPE_KINDS.get(kind, kind)
        if outline and kind in ("rect", "oval", "triangle", "star"):
            kind += "_outline"
        step["kind"] = kind
        a = _pair(_first(step, ("from", "start"))) if _first(step, ("from", "start")) is not None else None
        b = _pair(_first(step, ("to", "end"))) if _first(step, ("to", "end")) is not None else None
        if a and b:
            step["x1"], step["y1"], step["x2"], step["y2"] = a + b
        got = _box(_first(step, ("box", "rect", "bounds"))) if _first(step, ("box", "rect", "bounds")) is not None else None
        if got:
            step["x1"], step["y1"], step["x2"], step["y2"] = got
        four = [number(step.get(k)) for k in ("x1", "y1", "x2", "y2")]
        if all(p is not None for p in four):
            if max(four) > 1:
                if max(four) > 100:
                    raise StepError("Shape positions are fractions from 0 to 1 (or percent), not pixels.")
                four = [p / 100.0 for p in four]
            step["x1"], step["y1"], step["x2"], step["y2"] = four
        w = number(_first(step, ("width", "thickness", "line_width", "stroke")))
        if w is not None:
            step["width"] = w / 100.0 if w >= 0.2 else w
        col = _first(step, ("color", "colour", "fill", "stroke_color"))
        if col is not None:
            step["color"] = col
    elif do == "upscale":
        word = str(_first(step, ("size", "scale", "factor", "by", "quality", "style", "kind")) or "").lower()
        m = re.search(r"\d+", word)
        n = int(m.group(0)) if m else 0
        n = {200: 2, 400: 4}.get(n, n)
        if n == 2:
            step["size"] = "2x"
        elif n == 4 or not n:
            step["size"] = "4x_quick" if "quick" in word or "fast" in word else "4x"
        else:
            raise StepError("upscale makes a picture 2x or 4x larger (size \"2x\" or \"4x\"). For another size, upscale then resize.")
    elif do == "portrait_blur":
        word = _name(_first(step, ("style", "type", "kind", "mode")) or "lens")
        step["style"] = _BLUR_STYLES.get(word, "lens")
        if "strength" not in step and number(_first(step, _AMOUNT_KEYS)) is not None:
            step["strength"] = number(_first(step, _AMOUNT_KEYS))
    elif do == "undo":
        n = _first(step, ("steps", "count", "n", "times", "number"))
        step["steps"] = 40 if str(n).lower() in ("all", "everything") else int(max(1, min(40, number(n) or 1)))
    if do in ("remove_background", "restore_faces", "denoise", "deblur", "jpeg_cleanup", "low_light"):
        word = _first(step, ("quality", "style", "kind", "mode", "type", "model", "method", "level"))
        if word is not None:
            step["style"] = _name(word)
    return step, notes


def percent(v, default=0.0, lo=0.0) -> float:
    """An amount documented as 0 to 100 (or -100 to 100), as a fraction. 1 means 1 percent."""
    n = number(v)
    if n is None:
        return default
    if 0 < abs(n) < 1 and n != int(n):              # 0.5 where 50 was meant
        n *= 100
    return min(1.0, max(lo, n / 100.0))
