"""Viper Vision's effects that build on what the models found: portrait blur, relight, face
retouch, red eye, edge refining and edge snapping. Plain numpy and OpenCV; same maths and the
same constants as the phone app, written for whole arrays at once so they are quick.
"""
from __future__ import annotations

import math

import cv2
import numpy as np

try:
    from .viper_engine import bilinear, blur2, box_blur, ellipse
except ImportError:        # run as plain files (tests)
    from viper_engine import bilinear, blur2, box_blur, ellipse

LUMA = np.array([0.299, 0.587, 0.114], np.float32)


# ---- portrait blur -----------------------------------------------------------------------------------

def subject_stats(depth: np.ndarray, matte: np.ndarray | None):
    """(subject depth or None, subject centre (x, y) fractions or None, matte kept?)."""
    if matte is None or float((matte >= 128).mean()) < 0.005:
        return None, None, False
    dh, dw = depth.shape
    m = bilinear(matte, dw, dh).astype(np.float32) / 255.0
    sel = m >= 0.5
    if int(sel.sum()) < 8:
        return None, None, True
    ys, xs = np.nonzero(sel)
    return float(np.median(depth[sel])), (float((xs.mean() + 0.5) / dw), float((ys.mean() + 0.5) / dh)), True


def depth_near(depth: np.ndarray, x: float, y: float) -> float:
    dh, dw = depth.shape
    vals = []
    for oy in (-0.01, 0, 0.01):
        for ox in (-0.01, 0, 0.01):
            fx, fy = min(1, max(0, x + ox)), min(1, max(0, y + oy))
            vals.append(float(depth[min(dh - 1, int(fy * dh)), min(dw - 1, int(fx * dw))]))
    return sum(vals) / len(vals)


def _background_depth(depth: np.ndarray, matte: np.ndarray) -> np.ndarray:
    """The depth behind the subject: the subject's area refilled inward from what surrounds it."""
    dh, dw = depth.shape
    m = bilinear(matte, dw, dh).astype(np.float32) / 255.0
    band = max(2, round(max(dw, dh) * 0.025))
    unknown = cv2.dilate((m >= 0.2).astype(np.uint8), ellipse(2 * band + 1)).astype(bool)
    if not unknown.any() or unknown.all():
        return depth
    d = depth.copy()
    known = ~unknown
    for _ in range(dw + dh):
        kf = known.astype(np.float32)
        p_d = np.pad(d * kf, 1)
        p_k = np.pad(kf, 1)
        total = p_d[:-2, 1:-1] + p_d[2:, 1:-1] + p_d[1:-1, :-2] + p_d[1:-1, 2:]
        count = p_k[:-2, 1:-1] + p_k[2:, 1:-1] + p_k[1:-1, :-2] + p_k[1:-1, 2:]
        new = (~known) & (count > 0)
        if not new.any():
            break
        d[new] = total[new] / count[new]
        known = known | new
        if known.all():
            break
    return d


def _disc(kr: float, smooth: bool) -> np.ndarray:
    n = int(math.ceil(kr))
    y, x = np.mgrid[-n:n + 1, -n:n + 1].astype(np.float32)
    d = np.sqrt(x * x + y * y)
    if smooth:
        sigma = max(0.5, kr / 2)
        k = np.where(d <= kr + 0.5, np.exp(-(d * d) / (2 * sigma * sigma)), 0.0)
    else:
        k = np.clip(kr + 0.5 - d, 0, 1)
    return k.astype(np.float32)


def _line(length: float, angle_deg: float) -> np.ndarray:
    taps = max(1, round(length * 2))
    n = int(math.ceil(length)) + 1
    k = np.zeros((2 * n + 1, 2 * n + 1), np.float32)
    dx, dy = math.cos(math.radians(angle_deg)), math.sin(math.radians(angle_deg))
    for t in range(taps + 1):
        along = -length + 2 * length * t / taps
        fx, fy = n + dx * along, n + dy * along
        x0, y0 = int(math.floor(fx)), int(math.floor(fy))
        ax, ay = fx - x0, fy - y0
        for (yy, xx, w) in ((y0, x0, (1 - ax) * (1 - ay)), (y0, x0 + 1, ax * (1 - ay)), (y0 + 1, x0, (1 - ax) * ay), (y0 + 1, x0 + 1, ax * ay)):
            if 0 <= yy < k.shape[0] and 0 <= xx < k.shape[1]:
                k[yy, xx] += w
    return k


def portrait(rgb: np.ndarray, depth: np.ndarray, matte: np.ndarray | None, s: dict) -> np.ndarray:
    """s: type (lens, smooth, motion, zoom), strength, focus_depth, depth_of_field, highlights, angle (degrees),
    keep_subject, focus (x, y)."""
    H, W = rgb.shape[:2]
    kind = str(s.get("type") or "lens").lower()
    max_r = max(W, H) * (0.004 + 0.036 * float(s.get("strength", 0.5)))
    radii, r = [], max_r
    while r >= 1.5 and len(radii) < 8:
        radii.insert(0, r)
        r /= 2
    if not radii:
        return rgb
    keep = bool(s.get("keep_subject")) and matte is not None
    d = _background_depth(depth, matte) if keep else depth
    dfull = cv2.resize(d, (W, H), interpolation=cv2.INTER_LINEAR)
    t = np.clip((np.abs(dfull - float(s.get("focus_depth", 0.5))) - 0.3 * float(s.get("depth_of_field", 0.15))) / 0.35, 0, 1)
    del dfull
    m = None
    if keep:
        m = bilinear(matte, W, H).astype(np.float32) / 255.0
        t *= 1 - m
    t = np.rint(t * 255.0) / 255.0
    blur = (t * max_r).astype(np.float32)
    gamma = 2.2 + 3.0 * float(s.get("highlights", 0.5)) if kind == "lens" else 2.2
    table = (np.arange(256, dtype=np.float32) / 255.0) ** gamma
    light = table[rgb]
    fx, fy = (s.get("focus") or (0.5, 0.5))[:2]
    acc = np.zeros((H, W, 3), np.float32)
    # the sharp picture's share
    w_orig = np.where(blur < 0.35, 1.0, 1.0 - np.clip(blur / radii[0], 0, 1)).astype(np.float32)
    acc += rgb.astype(np.float32) * w_orig[..., None]
    for i, radius in enumerate(radii):
        step = max(2, round(radius / 6))
        sw, sh = math.ceil(W / step), math.ceil(H / step)
        if m is not None:
            k = np.maximum(1e-4, (1 - m) ** 2)
        else:
            k = np.clip(blur / (0.5 * radius), 0.03, 1)
        pre = np.dstack([light * k[..., None], k]).astype(np.float32)
        small = cv2.resize(pre, (sw, sh), interpolation=cv2.INTER_AREA)
        del pre
        kr = radius / step
        if kind in ("lens", "smooth"):
            out = cv2.filter2D(small, -1, _disc(kr, kind == "smooth"), borderType=cv2.BORDER_REPLICATE)
        elif kind == "motion":
            out = cv2.filter2D(small, -1, _line(kr * 1.5, float(s.get("angle", 0.0))), borderType=cv2.BORDER_REPLICATE)
        else:   # zoom: smear along the line from the focus point
            yy, xx = np.mgrid[0:sh, 0:sw].astype(np.float32)
            vx, vy = xx + 0.5 - fx * sw, yy + 0.5 - fy * sh
            dist = np.sqrt(vx * vx + vy * vy)
            ok = dist >= 1e-3
            ux, uy = np.where(ok, vx / np.maximum(dist, 1e-3), 0), np.where(ok, vy / np.maximum(dist, 1e-3), 0)
            length = kr * 1.5 * np.minimum(1.0, dist / (max(sw, sh) * 0.35))
            taps = max(1, round(kr * 1.5 * 2))
            out = np.zeros_like(small)
            for j in range(taps + 1):
                along = -length + 2 * length * j / taps
                out += cv2.remap(small, (xx + ux * along).astype(np.float32), (yy + uy * along).astype(np.float32),
                                 cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        wsum = out[..., 3:4]
        col = np.where(wsum > 1e-9, np.clip(out[..., :3] / np.maximum(wsum, 1e-9), 0, 1), 0.0) ** (1.0 / gamma)
        level = cv2.resize(np.rint(col * 255.0).astype(np.uint8), (W, H), interpolation=cv2.INTER_LINEAR)
        # this level's share: rises from the level below, falls toward the level above
        lo = radii[i - 1] if i > 0 else 0.0
        up = np.clip((blur - lo) / (radius - lo), 0, 1) if i > 0 else np.where(blur < 0.35, 0.0, np.clip(blur / radius, 0, 1))
        if i + 1 < len(radii):
            down = 1.0 - np.clip((blur - radius) / (radii[i + 1] - radius), 0, 1)
        else:
            down = 1.0
        acc += level.astype(np.float32) * (up * down).astype(np.float32)[..., None]
    return np.clip(np.rint(acc), 0, 255).astype(np.uint8)


def depth_picture(depth: np.ndarray, w: int, h: int) -> np.ndarray:
    g = np.rint(cv2.resize(depth, (w, h), interpolation=cv2.INTER_LINEAR) * 255.0).astype(np.uint8)
    return np.dstack([g, g, g])


# ---- relight -----------------------------------------------------------------------------------------

def relight_prepare(preview: np.ndarray, depth: np.ndarray) -> dict:
    """Everything about the scene that does not depend on the controls, at the depth map's size."""
    h, w = depth.shape
    aspect = w / h
    z = box_blur(depth, 2) * 0.5
    p = np.pad(z, 1, mode="edge")
    sx = 0.5 * (p[1:-1, 2:] - p[1:-1, :-2]) / (2.0 / w) / aspect
    sy = 0.5 * (p[2:, 1:-1] - p[:-2, 1:-1]) / (2.0 / h)
    slope = np.sqrt(sx * sx + sy * sy)
    inv = 1.0 / np.sqrt(sx * sx + sy * sy + 1.0)
    nx, ny, nz = -sx * inv, -sy * inv, inv
    grown = cv2.dilate(np.clip((slope - 1.5) / 1.5, 0, 1), np.ones((3, 3), np.uint8))
    k = 1.0 - grown
    nx2, ny2 = nx * k, ny * k
    ln = np.sqrt(nx2 * nx2 + ny2 * ny2 + nz * nz)
    flat = grown > 0
    nx = np.where(flat, nx2 / ln, nx)
    ny = np.where(flat, ny2 / ln, ny)
    nz = np.where(flat, nz / ln, nz)
    middle = float(np.median(z))
    subject = box_blur(np.clip((z - middle) / 0.125, 0, 1), 3)
    # how the scene is lit already
    lum = (bilinear(preview, w, h).astype(np.float32) @ LUMA) / 255.0
    weight = np.where((lum < 0.03) | (lum > 0.97), 0.0, np.clip((z - middle) / 0.125, 0.05, 1)).astype(np.float64)
    broad = np.ones((h, w), np.float32)
    try:
        A = np.stack([np.ones_like(nx), nx, ny, nz], axis=-1).reshape(-1, 4).astype(np.float64)
        wv, y = weight.ravel(), lum.ravel().astype(np.float64)
        Aw = A * wv[:, None]
        c = np.linalg.solve(Aw.T @ A, Aw.T @ y)
        if c[3] < 0:
            c3 = np.linalg.solve(Aw[:, :3].T @ A[:, :3], Aw[:, :3].T @ y)
            c = np.array([c3[0], c3[1], c3[2], 0.0])
        shading = blur_twice_box(((A @ c).reshape(h, w)).astype(np.float32), 2)
        tot = float(weight.sum())
        mean = float((shading * weight).sum() / tot) if tot > 0 else float(shading.mean())
        log_ratio = np.log(np.clip(mean / np.maximum(1e-3, shading), 0.6, 2.2)).astype(np.float32)
        r = max(2, round(max(w, h) * 0.05))
        broad = blur_twice_box(log_ratio, r)
    except np.linalg.LinAlgError:
        pass
    sel = subject > 0.5
    level = float(np.median(broad[sel])) if sel.any() else 0.0
    return {"z": z.astype(np.float32), "nx": nx.astype(np.float32), "ny": ny.astype(np.float32), "nz": nz.astype(np.float32),
            "subject": subject.astype(np.float32), "existing": (broad - level).astype(np.float32)}


def blur_twice_box(a: np.ndarray, r: int) -> np.ndarray:
    return box_blur(box_blur(a, r), r)


def _guided(I: np.ndarray, p: np.ndarray, r: int, eps: float = 2e-3) -> np.ndarray:
    k = (2 * r + 1, 2 * r + 1)
    mean = lambda a: cv2.blur(a, k, borderType=cv2.BORDER_REPLICATE)
    mI, mp = mean(I), mean(p)
    a = (mean(I * p) - mI * mp) / (mean(I * I) - mI * mI + eps)
    b = mp - a * mI
    return mean(a) * I + mean(b)


def lift_face_shadows(rgb: np.ndarray, faces: list, amount: float) -> np.ndarray:
    if amount <= 0 or not faces:
        return rgb
    H, W = rgb.shape[:2]
    out = rgb.astype(np.float32)
    for f in faces:
        parts = f.get("parts")
        if not parts:
            continue
        cx, cy, cw, ch = parts["crop"]
        x0, y0 = int(round(cx * W)), int(round(cy * H))
        x1, y1 = min(W, int(round((cx + cw) * W))), min(H, int(round((cy + ch) * H)))
        if x1 - x0 < 4 or y1 - y0 < 4:
            continue
        labels = cv2.resize(parts["labels"], (x1 - x0, y1 - y0), interpolation=cv2.INTER_NEAREST)
        crop = out[y0:y1, x0:x1]
        skin = np.isin(labels, (1, 10)).astype(np.float32)
        eyes = np.isin(labels, (2, 3, 4, 5)).astype(np.float32)
        lum = crop @ LUMA
        if int(skin.sum()) < 50:
            continue
        lit = float(np.sort(lum[skin > 0])[int(skin.sum() * 0.75)])
        face_size = max(f["box"][2] * W, f["box"][3] * H)
        r = max(3, round(face_size * 0.06))
        near, weight = box_blur(lum * skin, r), box_blur(skin, r)
        nose_y = f["nose"][1] * H - y0
        soft = max(1, round(face_size * 0.012 * 1.5))
        area = blur_twice_box(np.minimum(1.0, skin + 0.7 * eyes), soft)
        rows = np.arange(y1 - y0, dtype=np.float32)[:, None]
        a = area * np.clip((nose_y - rows) / (0.12 * face_size) + 0.6, 0, 1)
        ok = (a > 0.002) & (weight >= 1e-3)
        shade = np.clip(near / np.maximum(weight, 1e-3) / max(lit, 1e-3), 0.35, 1)
        g = np.exp(-np.log(shade) * amount * 0.85 * a)
        k = np.where(ok & (g > 1.0005), g - 1, 0.0)[..., None]
        crop += k * (0.5 * crop + 0.5 * lum[..., None])
    return np.clip(out, 0, 255).astype(np.uint8)


def relight(rgb: np.ndarray, pre: dict, faces: list, s: dict) -> np.ndarray:
    """s: strength, face_shadow, remove (already 0 when it should not act), size, darken, warmth, light (x, y)."""
    strength, remove, darken = float(s.get("strength", 0)), float(s.get("remove", 0)), float(s.get("darken", 0))
    face_shadow, warmth = float(s.get("face_shadow", 0)), float(s.get("warmth", 0))
    if strength <= 0 and remove <= 0 and darken <= 0 and face_shadow <= 0:
        return rgb
    img = lift_face_shadows(rgb, faces, face_shadow)
    H, W = img.shape[:2]
    z = pre["z"]
    h, w = z.shape
    aspect = w / h
    lx, ly = (s.get("light") or (0.3, 0.3))[:2]
    reach = 0.15 + 0.85 * float(s.get("size", 0.5))
    px = ((np.arange(w, dtype=np.float32) + 0.5) / w * aspect)[None, :]
    py = ((np.arange(h, dtype=np.float32) + 0.5) / h)[:, None]
    vx, vy, vz = lx * aspect - px, ly - py, 0.85 - z
    flat = np.sqrt(vx * vx + vy * vy)
    ln = np.maximum(1e-5, np.sqrt(vx * vx + vy * vy + vz * vz))
    facing = np.maximum(0, (pre["nx"] * vx + pre["ny"] * vy + pre["nz"] * vz) / ln)
    shade = (facing * np.exp(-(flat / reach) ** 2) * (0.6 + 0.4 * (z * 2))).astype(np.float32)
    if remove > 0:
        allow = remove * math.log(1.8)
        e = pre["existing"]
        ratio = np.exp(np.sign(e) * np.minimum(np.abs(e), allow) * pre["subject"]).astype(np.float32)
    else:
        ratio = np.ones((h, w), np.float32)
    k = min(1.0, 1600 / max(W, H))
    gw, gh = max(1, round(W * k)), max(1, round(H * k))
    grey = (bilinear(img, gw, gh).astype(np.float32) @ LUMA) / 255.0
    r = max(4, round(max(gw, gh) * 0.012))
    g_shade = _guided(grey, cv2.resize(shade, (gw, gh), interpolation=cv2.INTER_LINEAR), r)
    g_ratio = _guided(grey, cv2.resize(ratio, (gw, gh), interpolation=cv2.INTER_LINEAR), r)
    sh = np.maximum(0, cv2.resize(g_shade, (W, H), interpolation=cv2.INTER_LINEAR))[..., None]
    keep = np.maximum(0.3, cv2.resize(g_ratio, (W, H), interpolation=cv2.INTER_LINEAR))[..., None]
    c = img.astype(np.float32)
    lum = (c @ LUMA)[..., None]
    c = np.where(keep > 1, c + (keep - 1) * (0.5 * c + 0.5 * lum), c * keep)
    ambient = 1 - 0.6 * darken
    tint = np.array([1 + 0.2 * warmth, 1 + 0.04 * warmth, 1 - 0.2 * warmth], np.float32)
    lit = strength * sh
    out = c * (ambient + 1.6 * lit) * (1 + (tint - 1) * lit * 2) + 22 * lit * tint
    return np.clip(out, 0, 255).astype(np.uint8)


# ---- face retouch --------------------------------------------------------------------------------------

def _find_hair(planes, labels, face_size, nose_y, mouth_y):
    px = lambda f: max(1, round(face_size * f))
    r, g, b = planes
    h, w = r.shape
    start = nose_y + 0.3 * (mouth_y - nose_y)
    ramp = max(2.0, face_size * 0.08)
    face = (labels == 1).astype(np.float32)
    inside = blur2(face, px(0.0125))
    rows = np.arange(h, dtype=np.float32)[:, None]
    region = np.where(inside < 0.98, 0.0, np.clip((rows - start) / ramp, 0, 1)).astype(np.float32)
    lum = 0.299 * r + 0.587 * g + 0.114 * b
    wide = px(0.06)
    hair = np.zeros_like(lum)
    for _ in range(3):
        bare = face * (1 - np.minimum(1, hair * 2))
        bw, bl = blur2(bare, wide), blur2(lum * bare, wide)
        hair = np.where((region <= 0) | (bw < 0.05), 0.0, np.clip((bl / np.maximum(bw, 1e-6) - lum - 3) / 18, 0, 1) * region)
    fine = px(0.006)
    mean, square = blur2(lum, fine), blur2(lum * lum, fine)
    texture = blur2(np.clip((np.sqrt(np.maximum(0, square - mean * mean)) - 2) / 6, 0, 1), px(0.02))
    hair = hair * np.minimum(1, texture * 1.5)
    hair = hair * np.minimum(1, blur2(hair, px(0.015)) * 3)
    return blur2(hair.astype(np.float32), px(0.006)), region


def _facial_hair(planes, labels, face_size, nose_y, mouth_y, amount):
    r, g, b = planes
    soft, region = _find_hair(planes, labels, face_size, nose_y, mouth_y)
    skin = np.isin(labels, (1, 14)).astype(np.float32)
    wide = max(3, round(face_size * 0.06))
    # even out the colour of the hair
    stack = np.stack(planes, axis=-1)
    mx, mn = stack.max(axis=-1), stack.min(axis=-1)
    sat = np.where(soft > 0.05, (mx - mn) / np.maximum(1, mx), 0.0)
    k = np.where(soft > 0.05, soft * np.clip((sat - 0.08) / 0.2, 0, 1), 0.0)
    if float(k.sum()) >= 20:
        t = [float((p * k).sum() / k.sum()) for p in planes]
        tl = max(1.0, 0.299 * t[0] + 0.587 * t[1] + 0.114 * t[2])
        t_sat = max(0.05, (max(t) - min(t)) / max(1.0, max(t)))
        strength = abs(amount)
        sel = soft > 0.01
        grey = 1 - np.clip(sat / t_sat, 0, 1)
        kk = np.where(sel, np.minimum(1, strength * soft * (0.55 + 0.45 * grey)), 0.0)
        l = 0.299 * r + 0.587 * g + 0.114 * b
        if amount > 0:
            l = l + (tl - l) * 0.3 * grey
        f = l / tl
        for i, p in enumerate(planes):
            p += (t[i] * f - p) * kk
    if amount > 0:
        near = max(2, round(face_size * 0.025))
        hw = blur2(soft, near)
        for p in planes:
            hc = blur2(p * soft, near)
            v = p * (1 - 0.15 * amount * soft)
            fill = np.where(hw > 0.05, 0.45 * amount * region * (1 - soft) * np.minimum(1, hw * 2), 0.0)
            v = v + (hc / np.maximum(hw, 1e-6) - v) * fill
            p[...] = np.where(region > 0, v, p)
    else:
        bare = skin * (1 - soft)
        bw = blur2(bare, wide)
        for p in planes:
            bc = blur2(p * bare, wide)
            ok = (soft > 0.001) & (bw >= 0.05)
            p += np.where(ok, (bc / np.maximum(bw, 1e-6) - p) * (-amount) * 0.85 * soft, 0.0)


def retouch(rgb: np.ndarray, faces: list, s: dict) -> np.ndarray:
    """s: skin, eyes, teeth, lips (0..1), complexion, beard (-1..1). Every face found is retouched."""
    skin_a, eyes_a, teeth_a, lips_a = (float(s.get(k, 0)) for k in ("skin", "eyes", "teeth", "lips"))
    complexion, beard = float(s.get("complexion", 0)), float(s.get("beard", 0))
    if not any((skin_a > 0, eyes_a > 0, teeth_a > 0, lips_a > 0, complexion != 0, beard != 0)):
        return rgb
    H, W = rgb.shape[:2]
    out = rgb.copy()
    for f in faces:
        parts = f.get("parts")
        if not parts:
            continue
        cx, cy, cw, ch = parts["crop"]
        x0, y0 = int(round(cx * W)), int(round(cy * H))
        x1, y1 = min(W, int(round((cx + cw) * W))), min(H, int(round((cy + ch) * H)))
        if x1 - x0 < 8 or y1 - y0 < 8:
            continue
        labels = cv2.resize(parts["labels"], (x1 - x0, y1 - y0), interpolation=cv2.INTER_NEAREST)
        crop = out[y0:y1, x0:x1].astype(np.float32)
        planes = [np.ascontiguousarray(crop[..., i]) for i in range(3)]
        r, g, b = planes
        face_size = max(f["box"][2] * W, f["box"][3] * H)
        feather = max(1, round(face_size * 0.012))
        nose_y = f["nose"][1] * H - y0
        mouth_y = (f["mouth_right"][1] + f["mouth_left"][1]) / 2 * H - y0
        mask = lambda *cls: np.isin(labels, cls).astype(np.float32)
        if skin_a > 0:
            hard = mask(1, 10, 14)
            hair, region = _find_hair(planes, labels, face_size, nose_y, mouth_y)
            if float(region.sum()) > 0 and float(hair.sum()) / float(region.sum()) > 0.08:
                hard = hard * (1 - np.minimum(1, blur2(hair, max(1, round(face_size * 0.008))) * 2.5))
            m = blur2(hard, feather)
            mid, fine = max(2, round(face_size * 0.018)), max(1, round(face_size * 0.004))
            weight = blur2(hard, mid)
            ok = (m > 0.001) & (weight >= 0.05)
            for p in planes:
                middle, small = blur2(p * hard, mid), blur2(p, fine)
                p -= np.where(ok, (small - middle / np.maximum(weight, 1e-6)) * 0.9 * skin_a * m, 0.0)
        if beard != 0:
            _facial_hair(planes, labels, face_size, nose_y, mouth_y, beard)
        if complexion != 0:
            hair, _ = _find_hair(planes, labels, face_size, nose_y, mouth_y)
            grown = blur2(hair, max(1, round(face_size * 0.008)))
            area = mask(1, 10, 7, 8) * (1 - 0.5 * np.minimum(1, grown * 2.5)) + 0.6 * mask(14)
            m = blur2(area, max(1, round(face_size * 0.03)))
            k = np.where(m > 0.001, m, 0.0)
            red = r - (g + b) / 2
            if complexion > 0:
                r += 8 * complexion * k
                g -= 3 * complexion * k
                b -= 1 * complexion * k
            else:
                t = -complexion * k
                r += (-red * 0.3 + 6) * t
                g += (red * 0.03 + 6) * t
                b += (red * 0.03 + 6) * t
        if eyes_a > 0:
            m = blur2(mask(4, 5), max(1, feather // 2))
            rad = max(1, round(face_size * 0.01))
            for p in planes:
                soft = blur2(p, rad)
                p += np.where(m > 0.001, eyes_a * m * ((255 - p) * 0.18 + (p - soft) * 0.8), 0.0)
        if teeth_a > 0:
            m = blur2(mask(11), max(1, feather // 2))
            stack = np.stack(planes, axis=-1)
            mx, mn = stack.max(axis=-1), stack.min(axis=-1)
            sat = (mx - mn) / np.maximum(1, mx)
            k = np.where(m > 0.001, teeth_a * m * np.clip(1 - sat / 0.55, 0, 1) * np.clip((mx - 80) / 60, 0, 1) * 0.8, 0.0)
            lum = 0.299 * r + 0.587 * g + 0.114 * b
            t = np.minimum(255, lum * 1.1 + 12)
            r += (t - r) * k
            g += (t - g) * k
            b += (np.minimum(255, t + 4) - b) * k
        if lips_a > 0:
            m = blur2(mask(12, 13), max(1, feather // 2))
            m = np.where(m > 0.001, m, 0.0)
            grey = 0.299 * r + 0.587 * g + 0.114 * b
            k = 1 + 0.9 * lips_a
            nr, ng, nb = grey + (r - grey) * k + 10 * lips_a, grey + (g - grey) * k, grey + (b - grey) * k
            r += (nr - r) * m
            g += (ng - g) * m
            b += (nb - b) * m
        out[y0:y1, x0:x1] = np.clip(np.stack(planes, axis=-1), 0, 255).astype(np.uint8)
    return out


# ---- red eye -------------------------------------------------------------------------------------------

def red_eye(rgb: np.ndarray, faces: list) -> tuple[np.ndarray, int]:
    H, W = rgb.shape[:2]
    out = rgb.copy()
    fixed = 0
    for f in faces:
        re = (f["right_eye"][0] * W, f["right_eye"][1] * H)
        le = (f["left_eye"][0] * W, f["left_eye"][1] * H)
        apart = math.hypot(re[0] - le[0], re[1] - le[1])
        if apart < 6:
            continue
        for (ex, ey) in (re, le):
            r = max(3, round(apart * 0.2))
            x0, y0 = max(0, int(round(ex - r))), max(0, int(round(ey - r)))
            x1, y1 = min(W, int(round(ex + r)) + 1), min(H, int(round(ey + r)) + 1)
            if x1 - x0 < 2 or y1 - y0 < 2:
                continue
            win = out[y0:y1, x0:x1].astype(np.float32)
            yy, xx = np.mgrid[y0:y1, x0:x1].astype(np.float32)
            d = np.sqrt((xx + 0.5 - ex) ** 2 + (yy + 0.5 - ey) ** 2) / r
            R, G, B = win[..., 0], win[..., 1], win[..., 2]
            other = np.maximum(G, B)
            # Warm skin and brown eyes can pass the plain "much more red than green or blue" test, so the
            # red also has to be bright, and redder than the skin around this eye.
            ring = (d > 0.8) & (d <= 1.5)
            skin = float(np.median(R[ring] / np.maximum(other[ring], 1.0))) if int(ring.sum()) >= 8 else 1.0
            hit = (d <= 1) & (R > 100) & (R - other > 55) & (R > other * max(1.45, skin * 1.3))
            if int(hit.sum()) < 4:
                continue
            red = np.where(hit, 1 - 0.3 * d, 0.0).astype(np.float32)
            m = blur2(red, max(1, r // 12))
            k = np.where(m > 0.01, np.minimum(1, m * 1.3), 0.0)
            dark = (G + B) / 2 * 0.85
            win[..., 0] = R + (dark - R) * k
            win[..., 1] = G * (1 - 0.08 * k)
            win[..., 2] = B * (1 - 0.08 * k)
            out[y0:y1, x0:x1] = np.clip(win, 0, 255).astype(np.uint8)
            fixed += 1
    return out, fixed


# ---- cut-out edges ---------------------------------------------------------------------------------------

def refine_edges(alpha: np.ndarray, fine_matte_of) -> np.ndarray:
    """alpha: the cut-out so far (uint8). fine_matte_of(x0, y0, x1, y1) -> a careful matte of that part of
    the original (uint8). Inside stays kept, far outside stays removed, and the edge follows the careful matte."""
    hard = (alpha > 127).astype(np.uint8)
    ys, xs = np.nonzero(hard)
    if not len(ys):
        return alpha
    H, W = alpha.shape
    bx0, by0, bx1, by1 = xs.min(), ys.min(), xs.max() + 1, ys.max() + 1
    size = max(bx1 - bx0, by1 - by0)
    pad = size // 10 + 8
    x0, y0, x1, y1 = max(0, bx0 - pad), max(0, by0 - pad), min(W, bx1 + pad), min(H, by1 + pad)
    edges = np.zeros((H, W), np.float32)
    edges[y0:y1, x0:x1] = fine_matte_of(int(x0), int(y0), int(x1), int(y1)).astype(np.float32)
    band = max(3, size * 3 // 100)
    inner = cv2.erode(hard, ellipse(2 * band + 1)).astype(np.float32) * 255.0
    reach = cv2.GaussianBlur(cv2.dilate(hard, ellipse(4 * band + 1)).astype(np.float32), (0, 0), max(0.5, band / 2))
    return np.clip(np.maximum(edges * reach, inner), 0, 255).astype(np.uint8)


def edge_snap(rgb: np.ndarray, painted: np.ndarray, hint: np.ndarray | None, radius: float) -> np.ndarray | None:
    """Tighten a rough painted area to the real edges of what is under it. painted, hint: uint8 masks."""
    H, W = painted.shape
    paint = painted > 127
    ys, xs = np.nonzero(paint)
    if not len(ys):
        return None
    inner, outer = max(2, round(radius * 0.45)), max(3, round(radius * 0.9))
    pad = outer * 2 + 8
    x0, y0 = max(0, xs.min() - pad), max(0, ys.min() - pad)
    x1, y1 = min(W, xs.max() + 1 + pad), min(H, ys.max() + 1 + pad)
    p = paint[y0:y1, x0:x1].astype(np.uint8)
    core = cv2.erode(p, ellipse(2 * inner + 1)).astype(bool)
    reach = cv2.dilate(p, ellipse(2 * outer + 1)).astype(bool)
    labels = np.full(p.shape, cv2.GC_BGD, np.uint8)
    labels[reach] = cv2.GC_PR_BGD
    labels[p.astype(bool)] = cv2.GC_PR_FGD
    if hint is not None:
        labels[(hint[y0:y1, x0:x1] > 127) & reach] = cv2.GC_PR_FGD
    labels[core] = cv2.GC_FGD
    if not ((labels == cv2.GC_FGD) | (labels == cv2.GC_PR_FGD)).any() or not ((labels == cv2.GC_BGD) | (labels == cv2.GC_PR_BGD)).any():
        return None
    try:
        cv2.grabCut(np.ascontiguousarray(rgb[y0:y1, x0:x1]), labels, None, np.zeros((1, 65), np.float64), np.zeros((1, 65), np.float64),
                    4, cv2.GC_INIT_WITH_MASK)
    except cv2.error:
        return None
    fg = ((labels == cv2.GC_FGD) | (labels == cv2.GC_PR_FGD)).astype(np.uint8) * 255
    fg = cv2.morphologyEx(cv2.morphologyEx(fg, cv2.MORPH_OPEN, ellipse(5)), cv2.MORPH_CLOSE, ellipse(5))
    fg = cv2.medianBlur(fg, 5)
    fg[core] = 255
    if not fg.any():
        return None
    out = np.zeros((H, W), np.uint8)
    out[y0:y1, x0:x1] = fg
    return out
