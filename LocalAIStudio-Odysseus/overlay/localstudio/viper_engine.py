"""Viper Vision's AI engine: runs the models. Pictures in, pictures (or masks) out, as numpy arrays.

This runs in Viper Vision's own helper process (viper_worker.py), which has no network at all.
It follows the phone app's processing step for step: same sizes, same normalisation, same tiling.

Speed:
  * On a PC with a graphics card the models run on it (DirectML), each with a fall-back to the
    processor if the card refuses or runs out of memory.
  * Tiles always have the same size, so the graphics card plans a model once and reuses the plan.
  * A loaded model stays loaded while Viper Vision is open.
"""
from __future__ import annotations

import math
import os
import sys
import threading

import cv2
import numpy as np

PATHS: dict[str, str] = {}            # model id -> file, set by the worker when it starts
_sessions: dict[str, object] = {}
_cpu_only: set[str] = set()
_lock = threading.RLock()
_ort = None
STATUS = {"gpu": False, "provider": "CPU", "note": ""}

MEAN = np.array([0.485, 0.456, 0.406], np.float32)
STD = np.array([0.229, 0.224, 0.225], np.float32)


class EngineError(Exception):
    pass


def _onnx():
    global _ort
    if _ort is None:
        try:
            import onnxruntime as ort
        except Exception as e:       # the graphics-card build would not load: use the ordinary one
            gpu = os.environ.get("MEDUSA_VIPER_GPU_DIR")
            if not gpu or gpu not in sys.path:
                raise
            sys.path.remove(gpu)
            for k in [k for k in sys.modules if k == "onnxruntime" or k.startswith("onnxruntime.")]:
                sys.modules.pop(k, None)
            import onnxruntime as ort
            STATUS["note"] = f"The graphics-card build did not load ({str(e)[:80]})"
        try:
            ort.set_default_logger_severity(3)
        except Exception:
            pass
        _ort = ort
        if "DmlExecutionProvider" in ort.get_available_providers() and os.environ.get("MEDUSA_VIPER_CPU") != "1":
            STATUS.update(gpu=True, provider="DirectML")
    return _ort


def _threads() -> int:
    n = os.cpu_count() or 4
    return max(1, min(16, n // 2 if n > 4 else n))


def _make(mid: str, gpu: bool):
    ort = _onnx()
    file = PATHS.get(mid)
    if not file or not os.path.isfile(file):
        raise EngineError(f"A model this tool needs is not downloaded yet ({mid}).")
    so = ort.SessionOptions()
    so.intra_op_num_threads = _threads()
    if file.endswith(".ort") or mid.startswith("scunet"):
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    providers = ["CPUExecutionProvider"]
    if gpu:
        so.enable_mem_pattern = False
        so.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
        providers = ["DmlExecutionProvider", "CPUExecutionProvider"]
    return ort.InferenceSession(file, so, providers=providers)


def session(mid: str):
    with _lock:
        s = _sessions.get(mid)
        if s is None:
            _onnx()
            gpu = STATUS["gpu"] and mid not in _cpu_only
            try:
                s = _make(mid, gpu)
            except EngineError:
                raise
            except Exception:
                if not gpu:
                    raise
                _cpu_only.add(mid)
                s = _make(mid, False)
            _sessions[mid] = s
        return s


def run(mid: str, feeds: dict, outputs=None):
    """Run a model; if the graphics card fails on it, load it on the processor and run it there."""
    s = session(mid)
    try:
        return s.run(outputs, feeds)
    except Exception as e:
        if mid in _cpu_only or not STATUS["gpu"]:
            raise
        with _lock:
            _cpu_only.add(mid)
            _sessions.pop(mid, None)
            STATUS["note"] = f"{mid} runs on the processor (the graphics card refused it: {str(e)[:80]})"
        return session(mid).run(outputs, feeds)


def warm(ids) -> list[str]:
    done = []
    for m in ids:
        try:
            session(m)
            done.append(m)
        except Exception:
            pass
    return done


def unload(keep=()) -> None:
    with _lock:
        gone = [k for k in _sessions if k not in keep]
        for k in gone:
            _sessions.pop(k, None)
    if gone:
        import gc
        gc.collect()


def loaded() -> dict:
    return {"loaded": sorted(_sessions), "provider": STATUS["provider"], "on_processor": sorted(_cpu_only), "note": STATUS["note"]}


# ---- small helpers --------------------------------------------------------------------------------

def fit_side(w: int, h: int, side: int) -> tuple[int, int]:
    k = min(1.0, side / max(w, h))
    return max(1, round(w * k)), max(1, round(h * k))


def resize(a: np.ndarray, w: int, h: int, interp=None) -> np.ndarray:
    if a.shape[1] == w and a.shape[0] == h:
        return a
    if interp is None:
        interp = cv2.INTER_AREA if (w < a.shape[1] and h < a.shape[0]) else cv2.INTER_LINEAR
    return cv2.resize(a, (w, h), interpolation=interp)


def bilinear(a: np.ndarray, w: int, h: int) -> np.ndarray:
    """Plain two-tap resize, as the phone does it (no averaging when shrinking)."""
    return resize(a, w, h, cv2.INTER_LINEAR)


def _nchw(rgb_f: np.ndarray) -> np.ndarray:
    return np.ascontiguousarray(rgb_f.transpose(2, 0, 1)[None])


def box_blur(a: np.ndarray, r: int) -> np.ndarray:
    if r < 1:
        return a.copy()
    return cv2.blur(a, (2 * r + 1, 2 * r + 1), borderType=cv2.BORDER_REPLICATE)


def blur2(a: np.ndarray, r: int) -> np.ndarray:
    """Box blur twice (close to a Gaussian), edges held."""
    if r < 1:
        return a.copy()
    return box_blur(box_blur(a, r), r)


def ellipse(d: int) -> np.ndarray:
    d = max(1, int(d))
    return cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (d, d))


# ---- one-tap tools: denoise, deblur, JPEG cleanup, low light, exposure, upscale ----------------------

ENHANCE = {   # id: (scale, tile, smallest padded side)
    "scunet_gan": (1, 256, 256), "scunet_psnr": (1, 256, 256), "nafnet": (1, 512, 512), "fatality": (1, 512, 8),
    "fbcnn": (1, 512, 8), "sbdv": (1, 512, 8), "zerodce": (1, 512, 8), "overexposure": (1, 512, 8),
    "ultrasharp": (4, 512, 8), "esrgan4": (4, 512, 8), "esrgan2": (2, 512, 8),
    "esrgan4plus": (4, 512, 8), "ultrasharp_full": (4, 256, 64), "retinex": (1, 1024, 64),
}
OVERLAP = 16
STRENGTH = 0.65


def _smooth(n: int) -> np.ndarray:
    x = np.clip(np.arange(n, dtype=np.float32) / max(1, n - 1), 0, 1)
    return x * x * (3 - 2 * x)


def enhance(rgb: np.ndarray, mid: str, report=None) -> np.ndarray:
    """rgb: H x W x 3 uint8. Returns (H*scale) x (W*scale) x 3 uint8."""
    scale, tile, min_side = ENHANCE[mid]
    s = session(mid)
    ins = s.get_inputs()
    main = next(i for i in ins if len(i.shape) == 4)
    half = "float16" in main.type
    dtype = np.float16 if half else np.float32
    extra = {}
    for i in ins:
        if i is not main and [1 if (not isinstance(d, int) or d < 0) else d for d in i.shape] == [1, 1]:
            extra[i.name] = np.full((1, 1), STRENGTH, np.float16 if "float16" in i.type else np.float32)
    H, W = rgb.shape[:2]
    out = np.empty((H * scale, W * scale, 3), np.uint8)
    step = tile - OVERLAP
    cols = 1 if W <= tile else math.ceil((W - OVERLAP) / step)
    rows = 1 if H <= tile else math.ceil((H - OVERLAP) / step)
    single = cols == 1 and rows == 1
    ramp = _smooth(OVERLAP * scale)
    n, total = 0, cols * rows
    for row in range(rows):
        for col in range(cols):
            x0, y0 = col * step, row * step
            x1, y1 = min(x0 + tile, W), min(y0 + tile, H)
            if x1 <= x0 or y1 <= y0:
                continue
            piece = rgb[y0:y1, x0:x1]
            th, tw = piece.shape[:2]
            if single:      # a small picture goes through once, at its own size
                ph, pw = max(min_side, -(-th // 8) * 8), max(min_side, -(-tw // 8) * 8)
            else:           # every tile the same size: the graphics card plans the model once
                ph = pw = tile
            if (ph, pw) != (th, tw):
                piece = np.pad(piece, ((0, ph - th), (0, pw - tw), (0, 0)), mode="edge")
            x = _nchw(piece.astype(np.float32) / 255.0).astype(dtype)
            y = run(mid, {main.name: x, **extra}, [s.get_outputs()[0].name])[0]
            y = np.asarray(y[0], np.float32).transpose(1, 2, 0)[: th * scale, : tw * scale]
            if y.shape[2] == 1:
                y = np.repeat(y, 3, axis=2)
            res = np.clip(y * 255.0, 0, 255).astype(np.uint8)
            oy, ox = y0 * scale, x0 * scale
            dest = out[oy: oy + th * scale, ox: ox + tw * scale]
            if col > 0 or row > 0:
                blend = np.ones(res.shape[:2], np.float32)
                bw = min(len(ramp), res.shape[1])
                bh = min(len(ramp), res.shape[0])
                if col > 0:
                    blend[:, :bw] = np.minimum(blend[:, :bw], ramp[None, :bw])
                if row > 0:
                    blend[:bh, :] = np.minimum(blend[:bh, :], ramp[:bh, None])
                # only the seam strips hold earlier pixels worth mixing with
                if col > 0:
                    strip = dest[:, :bw].astype(np.float32)
                    b = blend[:, :bw, None]
                    res[:, :bw] = (strip * (1 - b) + res[:, :bw].astype(np.float32) * b).astype(np.uint8)
                if row > 0:
                    lo = bw if col > 0 else 0
                    strip = dest[:bh, lo:].astype(np.float32)
                    b = blend[:bh, lo:, None]
                    res[:bh, lo:] = (strip * (1 - b) + res[:bh, lo:].astype(np.float32) * b).astype(np.uint8)
            dest[...] = res
            n += 1
            if report:
                report(n / total, None)
    return out


def upscale_input_limit(w: int, h: int, mid: str) -> int:
    """The longest side the input may have so the enlarged picture stays near 48 megapixels."""
    factor = ENHANCE[mid][0]
    fit = min(1.0, math.sqrt(48_000_000 / (w * h * factor * factor)))
    return max(64, int(max(w, h) * fit))


# ---- background matte --------------------------------------------------------------------------------

def matte(rgb: np.ndarray, mid: str = "u2netp") -> np.ndarray:
    """How much of each pixel belongs to the subject: H x W uint8."""
    H, W = rgb.shape[:2]
    sw, sh = fit_side(W, H, 1024)
    small = bilinear(rgb, sw, sh)
    S = 320 if mid == "u2netp" else 1024
    x = bilinear(small, S, S).astype(np.float32) / 255.0
    s = session(mid)
    if mid == "u2netp" or s.get_inputs()[0].name == "input_image":      # the full-size BiRefNet wants this too
        x = (x - MEAN) / STD
    y = run(mid, {s.get_inputs()[0].name: _nchw(x)}, [s.get_outputs()[0].name])[0]
    m = np.asarray(y, np.float32).reshape(S, S)
    if m.min() < -0.5 or m.max() > 1.5:                 # raw scores rather than 0..1
        m = 1.0 / (1.0 + np.exp(-np.clip(m, -20, 20)))
    a = np.clip(np.rint(m * 255.0), 0, 255).astype(np.uint8)
    a = bilinear(a, sw, sh)
    return bilinear(a, W, H)


# ---- SAM 2.1 ------------------------------------------------------------------------------------------

def sam_encode(rgb: np.ndarray) -> dict:
    x = bilinear(rgb, 1024, 1024).astype(np.float32) / 255.0
    x = (x - MEAN) / STD
    if session("sam_enc").get_inputs()[0].name == "pixel_values":       # the large model, laid out another way
        out = run("sam_enc", {"pixel_values": _nchw(x)}, ["image_embeddings.0", "image_embeddings.1", "image_embeddings.2"])
        return {"high_res_0": np.asarray(out[0], np.float32), "high_res_1": np.asarray(out[1], np.float32),
                "image_embed": np.asarray(out[2], np.float32), "large": True}
    names = ["image_embed", "high_res_0", "high_res_1"]
    out = run("sam_enc", {"image": _nchw(x)}, names)
    return {k: np.asarray(v, np.float32) for k, v in zip(names, out)}


def _sam_run(emb: dict, points, box):
    coords, labels = [], []
    if box is not None:
        l, t, r, b = [min(1.0, max(0.0, float(v))) for v in box]
        coords += [(l * 1024, t * 1024), (r * 1024, b * 1024)]
        labels += [2, 3]
    for (x, y, pos) in points:
        coords.append((min(1.0, max(0.0, float(x))) * 1024, min(1.0, max(0.0, float(y))) * 1024))
        labels.append(1 if pos else 0)
    large = session("sam_dec").get_inputs()[0].name == "input_points"
    if large != bool(emb.get("large")):
        raise EngineError("The selection model changed. Open the tool again.")
    if large:
        feeds = {"image_embeddings.0": emb["high_res_0"], "image_embeddings.1": emb["high_res_1"], "image_embeddings.2": emb["image_embed"],
                 "input_points": np.array([[coords]], np.float32), "input_labels": np.array([[labels]], np.int64),
                 "input_boxes": np.zeros((1, 0, 4), np.float32)}
        iou, masks = run("sam_dec", feeds, ["iou_scores", "pred_masks"])
        masks = np.asarray(masks, np.float32).reshape(-1, 256, 256)
        iou = np.asarray(iou, np.float32).reshape(-1)
        best = int(np.argmax(iou))                     # first the single best answer, then the three it chose from
        return np.concatenate([masks[best:best + 1], masks]), np.concatenate([iou[best:best + 1], iou])
    feeds = {"image_embed": emb["image_embed"], "high_res_0": emb["high_res_0"], "high_res_1": emb["high_res_1"],
             "point_coords": np.array([coords], np.float32), "point_labels": np.array([labels], np.int64)}
    logits, iou = run("sam_dec", feeds, ["mask_logits", "iou"])
    return np.asarray(logits, np.float32).reshape(-1, 256, 256), np.asarray(iou, np.float32).reshape(-1)


def sam_logits(emb: dict, points, box=None) -> np.ndarray:
    """points: [(x, y, positive)] as fractions. box: (l, t, r, b) fractions or None. Returns 256 x 256 scores."""
    if not points and box is None:
        raise EngineError("Nothing is marked yet.")
    logits, iou = _sam_run(emb, points, box)
    if len(points) == 1 and box is None and len(iou) >= 4:
        return logits[1 + int(np.argmax(iou[1:4]))]
    best = logits[0]
    wanted = [(x, y) for x, y, pos in points if pos]
    if box is not None and wanted:
        # With the box, the model sometimes settles on one small part (a face, not the person). The
        # answer that holds more of what was painted wins.
        def held(m):
            return sum(1 for x, y in wanted if m[min(255, int(y * 256)), min(255, int(x * 256))] > 0)
        if held(best) < len(wanted):
            alt, alt_iou = _sam_run(emb, points, None)
            if held(alt[0]) > held(best):
                best = alt[0]
    return best


def sam_mask(logits: np.ndarray, w: int, h: int) -> np.ndarray:
    """Soft mask 0..1 at w x h."""
    up = cv2.resize(logits, (w, h), interpolation=cv2.INTER_LINEAR)
    m = 1.0 / (1.0 + np.exp(-np.clip(up, -20, 20)))
    # faint traces far from the object would be left as see-through specks: drop them, keep soft edges
    return np.clip((m - 0.08) / 0.84, 0, 1).astype(np.float32)


def stroke_prompt(strokes, shown_w: float, aspect: float):
    """Painted strokes -> SAM points and a box. A stroke: {"points": [[x, y]...], "radius": px, "exclude": bool}."""
    pos, neg, box = [], [], None
    for st in strokes:
        pts = st.get("points") or []
        if not pts:
            continue
        n = len(pts)
        pick = pts if n <= 3 else [pts[0], pts[n // 4], pts[n // 2], pts[n * 3 // 4], pts[-1]]
        exclude = bool(st.get("exclude"))
        for p in pick:
            (neg if exclude else pos).append((float(p[0]), float(p[1]), not exclude))
        if not exclude and n > 1:
            rx = float(st.get("radius") or 0) / max(1.0, shown_w)
            ry = rx * aspect
            xs, ys = [p[0] for p in pts], [p[1] for p in pts]
            b = (min(xs) - rx, min(ys) - ry, max(xs) + rx, max(ys) + ry)
            box = b if box is None else (min(box[0], b[0]), min(box[1], b[1]), max(box[2], b[2]), max(box[3], b[3]))
    if box is not None:
        box = tuple(min(1.0, max(0.0, v)) for v in box)
    return pos[-12:] + neg[-12:], box


# ---- depth --------------------------------------------------------------------------------------------

def depth(rgb: np.ndarray) -> np.ndarray:
    """Relative depth, 0 = farthest, 1 = nearest, at the model's own size (long side 518)."""
    H, W = rgb.shape[:2]
    inp = session("depth").get_inputs()[0]
    if inp.shape[2] == 518 and inp.shape[3] == 518:       # the large model takes one fixed size
        w = h = 518
    else:
        k = 518 / max(W, H)
        w = max(14, round(W * k / 14) * 14)
        h = max(14, round(H * k / 14) * 14)
    x = (bilinear(rgb, w, h).astype(np.float32) / 255.0 - MEAN) / STD
    raw = np.asarray(run("depth", {inp.name: _nchw(x)})[0], np.float32).reshape(h, w)
    if w == h and W != H:                                  # back to the picture's own shape
        k = 518 / max(W, H)
        raw = resize(raw, max(14, round(W * k)), max(14, round(H * k)))
    flat = np.sort(raw.ravel())
    n = flat.size
    low, high = flat[int(n * 0.01)], flat[int((n - 1) * 0.99)]
    return np.clip((raw - low) / max(1e-6, high - low), 0, 1).astype(np.float32)


def depth_at(d: np.ndarray, w: int, h: int) -> np.ndarray:
    return cv2.resize(d, (w, h), interpolation=cv2.INTER_LINEAR)


# ---- faces --------------------------------------------------------------------------------------------

_yunet = {}


def detect_faces(rgb: np.ndarray, side: int = 1600) -> list[dict]:
    """Faces as fractions of the picture: box (x, y, w, h), eyes, nose, mouth corners, score.
    "right_eye" is the eye on the left of the picture (the person's right)."""
    H, W = rgb.shape[:2]
    w, h = fit_side(W, H, side)
    bgr = cv2.cvtColor(bilinear(rgb, w, h), cv2.COLOR_RGB2BGR)
    file = PATHS.get("yunet")
    if not file or not os.path.isfile(file):
        raise EngineError("The face finder is missing.")
    det = _yunet.get("d")
    if det is None:
        det = cv2.FaceDetectorYN.create(file, "", (w, h), 0.7, 0.3, 5000)
        _yunet["d"] = det
    det.setInputSize((w, h))
    _, rows = det.detect(bgr)
    faces = []
    for r in (rows if rows is not None else []):
        r = [float(v) for v in r]
        faces.append({"box": [r[0] / w, r[1] / h, r[2] / w, r[3] / h],
                      "right_eye": [r[4] / w, r[5] / h], "left_eye": [r[6] / w, r[7] / h], "nose": [r[8] / w, r[9] / h],
                      "mouth_right": [r[10] / w, r[11] / h], "mouth_left": [r[12] / w, r[13] / h], "score": r[14]})
    faces.sort(key=lambda f: -f["box"][2] * f["box"][3])
    return faces


def parse_face(rgb: np.ndarray, face: dict) -> dict:
    """The parts of one face: crop (fractions) + a 512 x 512 map of labels (1 skin, 2-3 brows, 4-5 eyes,
    6 glasses, 7-9 ears, 10 nose, 11 mouth, 12-13 lips, 14 neck, 16 clothes, 17 hair, 18 hat)."""
    H, W = rgb.shape[:2]
    bx, by, bw, bh = face["box"]
    cx = (bx + bw / 2) * W
    cy = (by + bh / 2 - bh * 0.08) * H
    side = max(bw * W, bh * H) * 1.7
    left = min(max(cx - side / 2, 0), W - 2)
    top = min(max(cy - side / 2, 0), H - 2)
    right = min(max(cx + side / 2, left + 1), W)
    bottom = min(max(cy + side / 2, top + 1), H)
    x0, y0, cw, ch = int(left), int(top), int(right - left), int(bottom - top)
    crop = rgb[y0:y0 + max(1, ch), x0:x0 + max(1, cw)]
    x = (bilinear(crop, 512, 512).astype(np.float32) / 255.0 - MEAN) / STD
    logits = np.asarray(run("bisenet", {"input": _nchw(x)}, ["output"])[0], np.float32)[0]
    labels = np.argmax(logits, axis=0).astype(np.uint8)
    return {"crop": [x0 / W, y0 / H, crop.shape[1] / W, crop.shape[0] / H], "labels": labels}


TEMPLATE = np.array([[192.98138, 239.94708], [318.90277, 240.1936], [256.63416, 314.01935],
                     [201.26117, 371.41043], [313.08905, 371.15118]], np.float64)


def _similarity(src: np.ndarray, dst: np.ndarray) -> np.ndarray:
    ms, md = src.mean(axis=0), dst.mean(axis=0)
    s, d = src - ms, dst - md
    den = (s ** 2).sum()
    if den < 1e-9:
        raise EngineError("A face is too small to restore.")
    a = (s[:, 0] * d[:, 0] + s[:, 1] * d[:, 1]).sum() / den
    b = (s[:, 0] * d[:, 1] - s[:, 1] * d[:, 0]).sum() / den
    return np.array([[a, -b, md[0] - a * ms[0] + b * ms[1]], [b, a, md[1] - b * ms[0] - a * ms[1]]], np.float64)


_FEATHER = None


def _feather() -> np.ndarray:
    global _FEATHER
    if _FEATHER is None:
        y, x = np.mgrid[0:512, 0:512].astype(np.float32)
        dx = (x - 256) / (512 * 0.46)
        dy = (y - 512 * 0.55) / (512 * 0.48)
        fade = np.clip((1 - np.sqrt(dx * dx + dy * dy)) / 0.15, 0, 1)
        edge = np.clip(np.minimum(np.minimum(x, y), np.minimum(511 - x, 511 - y)) / 20, 0, 1)
        _FEATHER = (fade * fade * (3 - 2 * fade) * edge).astype(np.float32)
    return _FEATHER


def restore_faces(rgb: np.ndarray, mid: str = "gfpgan", report=None) -> tuple[np.ndarray, int]:
    """Rebuild every face found. Returns (picture, how many faces)."""
    H, W = rgb.shape[:2]
    faces = detect_faces(rgb, 960)
    out = rgb.copy()
    for i, f in enumerate(faces):
        src = np.array([[f[k][0] * W, f[k][1] * H] for k in ("right_eye", "left_eye", "nose", "mouth_right", "mouth_left")], np.float64)
        M = _similarity(src, TEMPLATE)
        crop = cv2.warpAffine(out, M, (512, 512), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
        x = crop.astype(np.float32) / 255.0
        if mid == "codeformer":
            y = run(mid, {"input": _nchw(x * 2 - 1), "weight": np.array(0.7, np.float64)}, ["output"])[0]
            y = (np.asarray(y, np.float32)[0].transpose(1, 2, 0) + 1) / 2
        else:
            s = session(mid)
            y = np.asarray(run(mid, {s.get_inputs()[0].name: _nchw(x)}, [s.get_outputs()[0].name])[0], np.float32)[0].transpose(1, 2, 0)
            if y.min() < -0.2:                          # a file that answers in -1..1
                y = (y + 1) / 2
        fixed = np.clip(np.rint(y * 255.0), 0, 255).astype(np.uint8)
        inv = cv2.invertAffineTransform(M)
        back = cv2.warpAffine(fixed, inv, (W, H), flags=cv2.INTER_LINEAR)
        a = cv2.warpAffine(_feather(), inv, (W, H), flags=cv2.INTER_LINEAR)[..., None]
        ys, xs = np.where(a[..., 0] > 0)
        if len(ys):
            y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
            region = out[y0:y1, x0:x1].astype(np.float32)
            aa = a[y0:y1, x0:x1]
            out[y0:y1, x0:x1] = np.clip(np.rint(back[y0:y1, x0:x1].astype(np.float32) * aa + region * (1 - aa)), 0, 255).astype(np.uint8)
        if report:
            report((i + 1) / len(faces), None)
    return out, len(faces)


# ---- finding text --------------------------------------------------------------------------------------

def _min_rect(pts: np.ndarray):
    rect = cv2.minAreaRect(pts.astype(np.float32))
    return rect, cv2.boxPoints(rect)


def detect_text(rgb: np.ndarray) -> list[list[list[float]]]:
    """Boxes around text, each four corners in pixels of the picture given."""
    H, W = rgb.shape[:2]
    ratio = 960 / max(W, H) if max(W, H) > 960 else 1.0
    rw = max(32, ((round(W * ratio) + 31) // 32) * 32)
    rh = max(32, ((round(H * ratio) + 31) // 32) * 32)
    bgr = bilinear(rgb, rw, rh)[..., ::-1].astype(np.float32) / 255.0
    x = (bgr - MEAN) / STD
    prob = np.asarray(run("ocr", {"x": _nchw(x)})[0], np.float32).reshape(rh, rw)
    n, lab, stats, _ = cv2.connectedComponentsWithStats((prob > 0.3).astype(np.uint8), connectivity=8)
    order = sorted(range(1, n), key=lambda i: -stats[i, cv2.CC_STAT_AREA])[:1000]
    quads = []
    for i in order:
        if stats[i, cv2.CC_STAT_AREA] < 4:
            continue
        x0, y0, w, h = stats[i, 0], stats[i, 1], stats[i, 2], stats[i, 3]
        ys, xs = np.nonzero(lab[y0:y0 + h, x0:x0 + w] == i)
        pts = np.stack([xs + x0, ys + y0], axis=1)
        hull = cv2.convexHull(pts.astype(np.int32)).reshape(-1, 2)
        if len(hull) < 3:
            continue
        rect, box = _min_rect(hull)
        mask = np.zeros((h + 2, w + 2), np.uint8)
        cv2.fillPoly(mask, [np.rint(box - [x0 - 1, y0 - 1]).astype(np.int32)], 1)
        inner = mask[1:-1, 1:-1].astype(bool)
        if not inner.any() or float(prob[y0:y0 + h, x0:x0 + w][inner].mean()) < 0.6:
            continue
        (cx, cy), (bw, bh), ang = rect
        area, perim = bw * bh, 2 * (bw + bh)
        if perim <= 0:
            continue
        off = area * 1.5 / perim
        grown = cv2.boxPoints(((cx, cy), (bw + 2 * off, bh + 2 * off), ang))
        if min(bw + 2 * off, bh + 2 * off) < 3:
            continue
        grown[:, 0] = np.clip(grown[:, 0], 0, rw - 1) * W / rw
        grown[:, 1] = np.clip(grown[:, 1], 0, rh - 1) * H / rh
        c = grown.mean(axis=0)
        grown = grown[np.argsort(np.arctan2(grown[:, 1] - c[1], grown[:, 0] - c[0]))]
        start = int(np.argmin(grown.sum(axis=1)))
        quads.append(np.roll(grown, -start, axis=0).tolist())
    quads.sort(key=lambda q: (round(min(p[1] for p in q) / 10), min(p[0] for p in q)))
    return quads


# ---- filling in (LaMa) -----------------------------------------------------------------------------------

def _lama(rgb: np.ndarray, mask: np.ndarray, want: str = "output") -> np.ndarray:
    """rgb: h x w x 3 uint8, mask: h x w bool (True = fill). Returns the model's picture, h x w x 3 uint8."""
    h, w = rgb.shape[:2]
    ph, pw = max(32, -(-h // 8) * 8), max(32, -(-w // 8) * 8)
    img, m = rgb, mask.astype(np.float32)
    if (ph, pw) != (h, w):
        img = np.pad(rgb, ((0, ph - h), (0, pw - w), (0, 0)), mode="reflect" if min(h, w) > max(ph - h, pw - w) else "edge")
        m = np.pad(m, ((0, ph - h), (0, pw - w)))
    y = run("lama", {"image": _nchw(img.astype(np.float32) / 255.0), "mask": m[None, None]}, [want])[0]
    return np.clip(np.asarray(y, np.float32)[0].transpose(1, 2, 0), 0, 255).astype(np.uint8)[:h, :w]


def _bbox(mask: np.ndarray):
    ys, xs = np.nonzero(mask)
    if not len(ys):
        return None
    return int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1


def _expand(b, pad: int, W: int, H: int):
    return max(0, b[0] - pad), max(0, b[1] - pad), min(W, b[2] + pad), min(H, b[3] + pad)


def inpaint(rgb: np.ndarray, mask: np.ndarray) -> np.ndarray:
    """Fill the masked part from its surroundings, at the picture's own sharpness."""
    H, W = rgb.shape[:2]
    b = _bbox(mask)
    if b is None:
        return rgb.copy()
    out = rgb.copy()
    r = _expand(b, max(256, b[2] - b[0], b[3] - b[1]), W, H)
    rw, rh = r[2] - r[0], r[3] - r[1]
    if max(rw, rh) <= 1024:
        sub_m = mask[r[1]:r[3], r[0]:r[2]]
        patch = _lama(rgb[r[1]:r[3], r[0]:r[2]], sub_m)
        out[r[1]:r[3], r[0]:r[2]][sub_m] = patch[sub_m]
        return out
    scale = min(1.0, 1024 / max(rw, rh))
    region = rgb[r[1]:r[3], r[0]:r[2]]
    region_m = mask[r[1]:r[3], r[0]:r[2]]
    overview = None
    if int(mask.sum()) > 256 * 256:
        sw, sh = max(1, round(rw * scale)), max(1, round(rh * scale))
        small = _lama(bilinear(region, sw, sh), cv2.resize(region_m.astype(np.uint8), (sw, sh), interpolation=cv2.INTER_NEAREST) > 0, "prediction")
        overview = bilinear(small, rw, rh).astype(np.float32)
    for y in range(b[1], b[3], 768):
        for x in range(b[0], b[2], 768):
            core = (x, y, min(x + 768, b[2]), min(y + 768, b[3]))
            tb = _bbox(mask[core[1]:core[3], core[0]:core[2]])
            if tb is None:
                continue
            tb = (tb[0] + core[0], tb[1] + core[1], tb[2] + core[0], tb[3] + core[1])
            t = _expand(tb, 256 if max(tb[2] - tb[0], tb[3] - tb[1]) < 256 else 128, W, H)
            pred = _lama(rgb[t[1]:t[3], t[0]:t[2]], mask[t[1]:t[3], t[0]:t[2]], "prediction").astype(np.float32)
            if overview is not None:
                tw, th = t[2] - t[0], t[3] - t[1]
                low = bilinear(bilinear(pred, max(1, round(tw * scale)), max(1, round(th * scale))), tw, th)
                ov = overview[t[1] - r[1]:t[3] - r[1], t[0] - r[0]:t[2] - r[0]]
                pred = np.clip(ov + pred - low, 0, 255)
            sel = np.zeros((t[3] - t[1], t[2] - t[0]), bool)
            sel[tb[1] - t[1]:tb[3] - t[1], tb[0] - t[0]:tb[2] - t[0]] = mask[tb[1]:tb[3], tb[0]:tb[2]]
            out[t[1]:t[3], t[0]:t[2]][sel] = pred.astype(np.uint8)[sel]
    return out


def _softened(mask: np.ndarray, width: float) -> np.ndarray:
    """A cheap blur about `width` pixels wide: shrink and grow again. mask: float32 0..1."""
    f = max(1.0, width / 2)
    h, w = mask.shape
    small = bilinear(mask, max(1, int(w / f)), max(1, int(h / f)))
    return bilinear(small, w, h)


def _grown(mask: np.ndarray, by: float) -> np.ndarray:
    binary = (mask >= 0.5).astype(np.float32)
    if by < 1:
        return binary
    return (_softened(binary, 2 * by) >= 24 / 255.0).astype(np.float32)


def _grain_of(rgb: np.ndarray, mask: np.ndarray, r) -> float:
    rng = np.random.default_rng(1)
    w, h = r[2] - r[0], r[3] - r[1]
    if w < 8 or h < 8:
        return 0.0
    xs = rng.integers(r[0] + 2, r[2] - 2, 40000)
    ys = rng.integers(r[1] + 2, r[3] - 2, 40000)
    keep = ~mask[ys, xs]
    xs, ys = xs[keep], ys[keep]
    if len(xs) < 100:
        return 0.0
    luma = rgb.astype(np.float32) @ np.array([0.299, 0.587, 0.114], np.float32)
    d = luma[ys, xs] - (luma[ys - 2, xs] + luma[ys + 2, xs] + luma[ys, xs - 2] + luma[ys, xs + 2]) / 4
    return float(min(12.0, math.sqrt(float(d.var()) / 1.25)))


def fill(rgb: np.ndarray, mask: np.ndarray, size: int = 1024) -> np.ndarray:
    """Fill the masked part. A large area is filled on a smaller copy, sharpened and given the
    picture's own grain, so it does not look smooth next to the rest."""
    H, W = rgb.shape[:2]
    b = _bbox(mask)
    if b is None:
        return rgb.copy()
    r = _expand(b, max(256, b[2] - b[0], b[3] - b[1]), W, H)
    rw, rh = r[2] - r[0], r[3] - r[1]
    if max(rw, rh) <= 1024:
        return inpaint(rgb, mask)
    k = size / max(rw, rh)
    sw, sh = max(1, round(rw * k)), max(1, round(rh * k))
    small = bilinear(rgb[r[1]:r[3], r[0]:r[2]], sw, sh)
    small_m = cv2.resize(mask[r[1]:r[3], r[0]:r[2]].astype(np.uint8), (sw, sh), interpolation=cv2.INTER_NEAREST) > 0
    patch = bilinear(inpaint(small, small_m), rw, rh).astype(np.float32)
    enlargement = max(rw, rh) / max(sw, sh)
    if enlargement > 1.3:
        rad = min(4.0, max(1.0, enlargement / 2))
        blurred = bilinear(bilinear(patch, max(1, int(rw / rad)), max(1, int(rh / rad))), rw, rh)
        patch = patch + 0.6 * (patch - blurred)
    sigma = _grain_of(rgb, mask, r)
    if sigma >= 0.5:
        patch = patch + np.rint(np.random.default_rng(7).standard_normal((rh, rw)).astype(np.float32) * sigma)[..., None]
    out = rgb.copy()
    out[r[1]:r[3], r[0]:r[2]] = np.clip(patch, 0, 255).astype(np.uint8)
    return out


def fill_flat(rgb: np.ndarray, mask: np.ndarray):
    """For something sitting on a plain background (text on paper, a sign, a wall): continue the
    background smoothly across it. Returns None when the surroundings are not plain, where the
    model does better. Nearby ink (other letters) is kept out of the fill so it does not smear in."""
    H, W = rgb.shape[:2]
    b = _bbox(mask)
    if b is None:
        return None
    band = max(4, round(0.15 * min(b[2] - b[0], b[3] - b[1])))
    r = _expand(b, band + 2, W, H)
    sub = rgb[r[1]:r[3], r[0]:r[2]].astype(np.float32)
    m = mask[r[1]:r[3], r[0]:r[2]]
    ring = (cv2.dilate(m.astype(np.uint8), ellipse(2 * band + 1)) > 0) & ~m
    n = int(ring.sum())
    if n < 60:
        return None
    ys, xs = np.nonzero(ring)
    A = np.stack([np.ones(n, np.float32), xs.astype(np.float32), ys.astype(np.float32)], axis=1)
    vals = sub[ring]                                            # n x 3
    # a flat sheet (level plus a gentle slope) fitted to the surroundings, ignoring ink and other outliers
    coef = np.stack([np.median(vals, axis=0), np.zeros(3, np.float32), np.zeros(3, np.float32)])
    inl = np.ones(n, bool)
    for limit in (28.0, 16.0, 14.0):
        res = np.abs(vals - A @ coef).max(axis=1)
        inl = res <= limit
        if int(inl.sum()) < 30:
            return None
        coef = np.linalg.lstsq(A[inl], vals[inl], rcond=None)[0]
    res = vals - A @ coef
    inl = np.abs(res).max(axis=1) <= 14.0
    if float(inl.mean()) < 0.86:       # something else crosses here (writing over a rocket, a face): the model keeps it
        return None
    yy, xx = np.nonzero(m)
    patch = np.stack([np.ones(len(yy), np.float32), xx.astype(np.float32), yy.astype(np.float32)], axis=1) @ coef
    sigma = float(min(6.0, res[inl].std()))
    if sigma >= 0.5:
        patch = patch + np.random.default_rng(7).standard_normal((len(yy), 1)).astype(np.float32) * sigma
    out = rgb.copy()
    view = out[r[1]:r[3], r[0]:r[2]]
    view[yy, xx] = np.clip(patch, 0, 255).astype(np.uint8)
    return out


def erase(rgb: np.ndarray, mask: np.ndarray, grow: float | None = None, plain: bool = False) -> np.ndarray:
    """Remove what the mask covers (float32 0..1, any size) and blend the fill in softly.
    plain: try the plain-background fill first (used for text)."""
    H, W = rgb.shape[:2]
    if mask.shape[:2] != (H, W):
        mask = bilinear(mask.astype(np.float32), W, H)
    mask = mask.astype(np.float32)
    if not (mask >= 0.5).any():
        raise EngineError("Nothing is marked yet.")
    grow = 0.01 * max(W, H) if grow is None else grow
    big = _grown(mask, 2 * grow) > 0.5
    filled = fill_flat(rgb, big) if plain else None
    if filled is None:
        filled = fill(rgb, big)
    soft = np.clip(_softened(_grown(mask, grow), grow), 0, 1)[..., None]
    return np.clip(rgb.astype(np.float32) * (1 - soft) + filled.astype(np.float32) * soft, 0, 255).astype(np.uint8)


def erase_thing(rgb: np.ndarray, mask: np.ndarray) -> np.ndarray:
    """Remove a whole object (found by name or pointed at). Its outline is taken with a wide margin, so no
    rim or soft shadow of it is left for the fill to continue, and the fill runs twice: the second pass
    clears what the first one left of the shape."""
    H, W = rgb.shape[:2]
    if mask.shape[:2] != (H, W):
        mask = bilinear(mask.astype(np.float32), W, H)
    grow = max(4.0, 0.024 * max(W, H))
    b = _bbox(mask >= 0.5)
    if b is not None and float((mask >= 0.5).sum()) < 0.3 * max(1, (b[2] - b[0]) * (b[3] - b[1])):
        # A thin, spread-out thing (a tripod, a fence, a cable): the fill model likes to draw such lines
        # back in. A rough fill from the surroundings first leaves it nothing to continue.
        wide = (_grown(mask.astype(np.float32), grow) > 0.5).astype(np.uint8) * 255
        rgb = cv2.inpaint(np.ascontiguousarray(rgb), wide, 5, cv2.INPAINT_TELEA)
    # On a plain background (a coin on cloth, a bird in the sky) the background is simply continued:
    # among look-alikes the fill model would draw another one in the gap.
    big = _grown(mask.astype(np.float32), 2 * grow) > 0.5
    if fill_flat(rgb, big) is not None:
        return erase(rgb, mask, grow=grow, plain=True)
    once = erase(rgb, mask, grow=grow)
    return erase(once, mask, grow=grow)


def strokes_mask(strokes, w: int, h: int, grow_px: float = 0.0, base: np.ndarray | None = None) -> np.ndarray:
    """Painted strokes as a mask (float32 0..1). A stroke: {"points": [[x, y]...] fractions, "radius":
    fraction of the longer side, "closed": bool, "exclude": bool}."""
    if base is not None:           # strokes go on top of an area that is already marked
        m = np.ascontiguousarray(cv2.resize(base, (w, h), interpolation=cv2.INTER_LINEAR) if base.shape[:2] != (h, w) else base.copy())
    else:
        m = np.zeros((h, w), np.uint8)
    long_side = max(w, h)
    for st in strokes or []:
        pts = st.get("points") or []
        if not pts:
            continue
        val = 0 if st.get("exclude") else 255
        rad = max(0.5, float(st.get("radius") or 0.01) * long_side + grow_px)
        p = np.array([[float(x) * w, float(y) * h] for x, y in pts], np.float32)
        ip = np.rint(p * 16).astype(np.int32)
        if len(p) == 1:
            cv2.circle(m, tuple(ip[0]), int(round(rad * 16)), val, -1, cv2.LINE_AA, 4)
            continue
        if st.get("closed") and len(p) >= 3:
            cv2.fillPoly(m, [ip], val, cv2.LINE_AA, 4)
        cv2.polylines(m, [ip], bool(st.get("closed")), val, max(1, int(round(2 * rad))), cv2.LINE_AA, 4)
        for q in ip:
            cv2.circle(m, tuple(q), int(round(rad * 16)), val, -1, cv2.LINE_AA, 4)
    return m.astype(np.float32) / 255.0


# ---- finding things by name (Grounding DINO) ---------------------------------------------------------------

_vocab: dict | None = None


def _bert_ids(text: str) -> list[int]:
    """The words as the finder's numbers (BERT's lower-case word pieces)."""
    global _vocab
    import unicodedata
    if _vocab is None:
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "models", "bert_vocab.txt")
        with open(path, encoding="utf-8") as f:
            _vocab = {w.rstrip("\n"): i for i, w in enumerate(f)}
    words, cur = [], ""
    for ch in unicodedata.normalize("NFD", text.lower()):
        if unicodedata.category(ch) == "Mn":
            continue
        if ch.isspace():
            if cur:
                words.append(cur)
                cur = ""
        elif not ch.isalnum():
            if cur:
                words.append(cur)
                cur = ""
            words.append(ch)
        else:
            cur += ch
    if cur:
        words.append(cur)
    ids = [_vocab["[CLS]"]]
    for w in words:
        i, piece = 0, []
        while i < len(w):
            j, hit = len(w), None
            while j > i:
                hit = _vocab.get(("##" if i else "") + w[i:j])
                if hit is not None:
                    break
                j -= 1
            if hit is None:
                piece = [_vocab["[UNK]"]]
                break
            piece.append(hit)
            i = j
        ids += piece
    return ids + [_vocab["[SEP]"]]


def _finder(rgb: np.ndarray, ids: list[int]):
    x = (bilinear(rgb, 800, 800).astype(np.float32) / 255.0 - MEAN) / STD
    t = np.array([ids], np.int64)
    logits, boxes = run("finder", {"pixel_values": _nchw(x), "input_ids": t, "token_type_ids": np.zeros_like(t),
                                   "attention_mask": np.ones_like(t), "pixel_mask": np.ones((1, 800, 800), np.int64)},
                        ["logits", "pred_boxes"])
    score = 1.0 / (1.0 + np.exp(-np.clip(np.asarray(logits, np.float32)[0][:, :len(ids)], -20, 20)))
    b = np.asarray(boxes, np.float32)[0]
    ltrb = np.clip(np.stack([b[:, 0] - b[:, 2] / 2, b[:, 1] - b[:, 3] / 2, b[:, 0] + b[:, 2] / 2, b[:, 1] + b[:, 3] / 2], 1), 0, 1)
    return score, ltrb


def _overlap(a, b) -> float:
    w = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    h = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = w * h
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return inter / union if union > 0 else 0.0


def find(rgb: np.ndarray, phrase: str, limit: int = 6, least: float = 0.3) -> list[dict]:
    """Where the named thing is: [{"box": [left, top, right, bottom] as fractions, "score"}], surest first."""
    phrase = " ".join(str(phrase or "").replace(".", " ").split())[:80]
    if not phrase:
        raise EngineError("Say what to look for.")
    ids = _bert_ids(phrase + ".")
    score, boxes = _finder(rgb, ids)
    best = score[:, 1:-1].max(1) if score.shape[1] > 2 else score.max(1)
    out = []
    for i in np.argsort(-best):
        if best[i] < least or len(out) >= limit:
            break
        box = [float(v) for v in boxes[i]]
        if (box[2] - box[0]) * (box[3] - box[1]) < 1e-4 or any(_overlap(box, o["box"]) > 0.6 for o in out):
            continue
        out.append({"box": box, "score": float(best[i])})
    return out


COMMON = ("person", "face", "dog", "cat", "bird", "car", "bicycle", "tree", "flower", "sky", "water", "building", "road",
          "sign", "table", "chair", "food", "cup", "bottle", "phone", "bag", "hat", "glasses", "window", "animal")


def inventory(rgb: np.ndarray, names=COMMON, least: float = 0.32) -> list[dict]:
    """Which of some everyday things are in the picture, and where. One pass for all the names."""
    ids, owner = [_bert_ids("x")[0]], [None]
    sep = _bert_ids("x.")[-2]
    for n in names:
        piece = _bert_ids(n)[1:-1]
        ids += piece + [sep]
        owner += [n] * len(piece) + [None]
    ids.append(_bert_ids("x")[-1])
    owner.append(None)
    score, boxes = _finder(rgb, ids)
    out = []
    for i in np.argsort(-score.max(1)):
        j = int(np.argmax(score[i]))
        s = float(score[i, j])
        if s < least:
            break
        name = owner[j] if j < len(owner) else None
        box = [float(v) for v in boxes[i]]
        if not name or sum(1 for o in out if o["name"] == name) >= 3 or any(_overlap(box, o["box"]) > 0.6 for o in out):
            continue
        out.append({"name": name, "box": box, "score": s})
        if len(out) >= 12:
            break
    return out


def stats(rgb: np.ndarray) -> dict:
    """Plain measurements of a picture, for describing it in words."""
    small = bilinear(rgb, *fit_side(rgb.shape[1], rgb.shape[0], 1024)).astype(np.float32)
    luma = small @ np.array([0.299, 0.587, 0.114], np.float32)
    mx, mn = small.max(2), small.min(2)
    sat = np.where(mx > 0, (mx - mn) / np.maximum(mx, 1), 0)
    lap = cv2.Laplacian(luma, cv2.CV_32F)
    edges = cv2.Sobel(luma, cv2.CV_32F, 1, 0) ** 2 + cv2.Sobel(luma, cv2.CV_32F, 0, 1) ** 2
    flat = edges < np.percentile(edges, 40)                      # the smooth parts, where only noise shows
    noise = float(np.median(np.abs(lap[flat])) / 0.6745) if flat.any() else 0.0
    mean = small.reshape(-1, 3).mean(0)
    return {"brightness": float(luma.mean() / 2.55), "dark": float((luma < 40).mean() * 100), "bright": float((luma > 235).mean() * 100),
            "contrast": float(luma.std() / 2.55), "saturation": float(sat.mean() * 100),
            "sharpness": float(np.percentile(np.abs(lap), 99)), "noise": noise,
            "cast": [float(v - mean.mean()) for v in mean]}
