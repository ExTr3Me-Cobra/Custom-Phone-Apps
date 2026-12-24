"""Cross-validation of digit-model training recipes on the owner's real crops.

  python training/cv_digits.py --data build/datasets --fold K [--folds 5] --out build/cv

Trains, for fold K: recipe OLD (seed 1 and seed 2: the noise floor) and recipe NEW (seed 1), each on
synthetic digits + the real crops of the other folds, and writes every held-out real crop's
predicted probabilities (plus the always-held-out damaged exam's) to build/cv/fold{K}_{run}.csv,
and the best epoch to build/cv/fold{K}_{run}.json. Models are saved too (kept as CI artifacts).

Folds: whole labels, each shipper spread evenly over the folds. Early stopping never sees the fold
being tested: OLD stops on the synthetic validation set (as it always has), NEW on real crops from a
separate inner split of the training labels.

Recipes:
  OLD: synthetic + real (trusted 3x, per-shipper cap) + real-damage copies (0.5), as train_digits.py.
  NEW: the same data, but the real crops carry 30% of the total training weight (instead of a few %),
       with light augmentation (shift +-2 px, scale +-8%, rotation +-3 deg, blur, contrast), and early
       stopping on real crops. Weights are applied once: trusted x shipper cap, then one scale factor.
"""
import argparse, json, os, sys, zlib
import numpy as np
import tensorflow as tf
from tensorflow import keras

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402
import train_digits as td  # noqa: E402
import exam_guard  # noqa: E402
import livefeed  # noqa: E402

REAL_SHARE = 0.30


def assign_folds(labels, k):
    """Whole labels to folds, each shipper's labels round-robin over the folds (balanced sizes)."""
    by_ship = {}
    for l in sorted(set(labels), key=lambda s: zlib.crc32(s.encode())):
        by_ship.setdefault(td.shipper(l), []).append(l)
    fold, size, i = {}, [0] * k, 0
    for ship in sorted(by_ship, key=lambda s: -len(by_ship[s])):
        for l in by_ship[ship]:
            f = min(range(k), key=lambda j: (size[j], (j - i) % k))
            fold[l] = f; size[f] += 1; i += 1
    return fold


def augment(x):
    x = tf.expand_dims(x, 0)
    s = tf.random.uniform([], 0.92, 1.08); a = tf.random.uniform([], -3.0, 3.0) * np.pi / 180
    dx = tf.random.uniform([], -2.0, 2.0); dy = tf.random.uniform([], -2.0, 2.0)
    c, sn = tf.cos(a) / s, tf.sin(a) / s
    cx = 16.0
    t = [c, -sn, cx - c * cx + sn * cx - dx, sn, c, cx - sn * cx - c * cx - dy, 0.0, 0.0]
    x = tf.raw_ops.ImageProjectiveTransformV3(images=x, transforms=tf.reshape(tf.stack(t), [1, 8]),
                                              output_shape=[32, 32], fill_value=0.0, interpolation="BILINEAR")
    if tf.random.uniform([]) < 0.3:
        k = tf.constant([[1, 2, 1], [2, 4, 2], [1, 2, 1]], tf.float32) / 16.0
        x = tf.nn.conv2d(x, tf.reshape(k, [3, 3, 1, 1]), 1, "SAME")
    x = x * tf.random.uniform([], 0.75, 1.15)
    return tf.clip_by_value(x[0], 0.0, 1.0)


def scan_copies(xr, yr, wr, lr, seed, n=2):
    """Real crops with dead print-head lines (td.scan_lines: at most one thick band, 30-40% of the
    digit, plus thin lines), edges softened like a camera photo, n copies each at half weight."""
    rng = np.random.default_rng(seed)
    out = td.scan_lines(xr, lr, n, rng)
    k = np.array([0.25, 0.5, 0.25], np.float32)
    soft = out.copy()
    for axis in (1, 2):
        soft = np.apply_along_axis(lambda v: np.convolve(v, k, mode="same"), axis, soft)
    out = np.where(rng.random((len(out), 1, 1, 1)) < 0.7, soft, out).astype(np.float32)
    return out, np.repeat(yr, n), np.repeat(wr, n) * 0.5


def sliver_copies(xr, yr, wr, seed, n=1):
    """Real crops with a sliver of a neighbouring digit at the left and/or right edge (Dec 7: on tightly spaced
    labels the neighbour's edge stroke stays in the crop and the model read 3 + left stroke as 8, 5 as 6).
    The sliver is the last (or first) 2-5 inked columns of another random real crop, placed at the edge with
    0-2 px of paper; n copies each at half weight."""
    rng = np.random.default_rng(seed)
    x = xr[..., 0] if xr.ndim == 4 else xr
    ink = x.max(axis=1) > 0.35                       # (N, 32): inked columns
    out = []
    for _ in range(n):
        o = x.copy()
        for i in range(len(o)):
            own = np.flatnonzero(ink[i])
            if len(own) == 0: continue
            sides = [s for s in ("L", "R") if rng.random() < 0.6] or [rng.choice(["L", "R"])]
            for side in sides:
                # Only into the paper beside the digit (never over it): the margin minus a 1 px gap.
                room = own[0] - 1 if side == "L" else 31 - own[-1] - 1
                j = rng.integers(len(x)); cols = np.flatnonzero(ink[j])
                if room < 2 or len(cols) < 6: continue
                w = int(min(rng.integers(2, 6), room))
                src = (x[j][:, cols[-w]:cols[-1] + 1] if side == "L" else x[j][:, cols[0]:cols[0] + w]).copy()
                src[:2] = 0; src[-2:] = 0                       # no specks from the other crop's top/bottom edge
                gap = int(rng.integers(0, max(1, room - w + 1)))
                if side == "L":
                    a0 = own[0] - 1 - gap - src.shape[1]
                    if a0 < 0: src = src[:, -a0:]; a0 = 0
                    if src.shape[1]: o[i][:, a0:a0 + src.shape[1]] = np.maximum(o[i][:, a0:a0 + src.shape[1]], src)
                else:
                    a0 = own[-1] + 2 + gap; e = min(32, a0 + src.shape[1])
                    if e > a0: o[i][:, a0:e] = np.maximum(o[i][:, a0:e], src[:, :e - a0])
        out.append(o)
    out = np.concatenate(out).astype(np.float32)
    if xr.ndim == 4: out = out[..., None]
    return out, np.tile(yr, n), np.tile(wr, n) * 0.5


def half_copies(xr, yr, wr, seed, sides="TBLR"):
    """Real crops with one half of the digit wiped to paper (owner's idea, Dec 19): T / B = top / bottom half gone
    (cut across), L / R = left / right half gone (cut down). The cut sits at 45-55% of the digit's own ink extent,
    its edge 1 px soft; one copy per side in `sides`, each at half weight. Junk filter (docs/intake-sop.md, junk test): a copy
    that keeps under 20% of its original's ink or under 12 inked pixels (blank or nearly blank), or whose original has no
    measurable digit, is left out."""
    rng = np.random.default_rng(seed)
    x = xr[..., 0] if xr.ndim == 4 else xr
    out, keep = [], []
    ink0 = (x > 0.35).reshape(len(x), -1).sum(1)
    for side in sides:
        o = x.copy()
        ok = np.zeros(len(o), bool)
        for i in range(len(o)):
            ink = o[i] > 0.35
            idx = np.flatnonzero(ink.any(axis=1 if side in "TB" else 0))
            if len(idx) < 4: continue
            ok[i] = True
            cut = int(round(idx[0] + (idx[-1] + 1 - idx[0]) * rng.uniform(0.45, 0.55)))
            v = o[i] if side in "TB" else o[i].T          # a view: rows = the axis that is cut
            # wiped to the crop's own paper tone, not to pure white (junk pass, Dec 19: a white block beside grey paper is a
            # cue no real label has)
            paper = float(np.median(o[i][~ink])) if (~ink).any() else 0.0
            if side in "TL":
                v[:cut] = paper; v[cut] = (v[cut] + paper) / 2
            else:
                v[cut + 1:] = paper; v[cut] = (v[cut] + paper) / 2
        left = (o > 0.35).reshape(len(o), -1).sum(1)
        ok &= (left >= 12) & (left >= 0.2 * np.maximum(ink0, 1))
        out.append(o); keep.append(ok)
    out = np.concatenate(out).astype(np.float32); keep = np.concatenate(keep)
    if xr.ndim == 4: out = out[..., None]
    print(f"half copies ({sides}): {int(keep.sum())} made, {int((~keep).sum())} left out by the junk filter", flush=True)
    return out[keep], np.tile(yr, len(sides))[keep], (np.tile(wr, len(sides)) * 0.5)[keep]


CLUTTER_KINDS = ("bar", "speck", "crease", "grain", "edge")


def clutter_copies(xr, yr, wr, seed, kinds=CLUTTER_KINDS, gap=2, return_kind=False):
    """Real crops with a busy background, never on the digit itself (owner's idea, Dec 20): the Red Digit Crops show bars of
    the barcode / box lines at the top or bottom, specks, creases, paper grain and pieces of the printed line above / below.
    Each copy gets 1-2 of: bar (a 1-4 px line along one edge, part or full width), speck (3-12 dots of 1-2 px), crease (one thin
    faint straight line at any angle), grain (noise + soft mottling on the paper), edge (the top or bottom 2-5 ink rows of
    another real crop, like the line above / below). Bars, specks, creases and line pieces stay outside the digit's box + 3 px (a crease that would
    cross it is not drawn); grain stays `gap` px from the ink; the digit's own pixels stay exactly as they were. One copy per crop at half weight. Junk filter (docs/intake-sop.md, junk test): a copy is
    left out when nothing visible could be added (digit fills the crop), when its digit pixels changed, or when the added ink
    (> 0.35) is more than 60% of the digit's own ink (clutter louder than the digit)."""
    rng = np.random.default_rng(seed)
    x = xr[..., 0] if xr.ndim == 4 else xr
    n = len(x)
    ink = x > 0.35
    yy, xx = np.mgrid[0:32, 0:32]
    out = x.copy(); keep = np.zeros(n, bool); used = []
    for i in range(n):
        m = ink[i]
        if m.sum() < 12:
            used.append(""); continue
        near = m.copy()
        for _ in range(gap):                                  # dilate the digit's ink by `gap` px (8-neighbour)
            p = np.pad(near, 1)
            near = p[1:-1, 1:-1] | p[:-2, 1:-1] | p[2:, 1:-1] | p[1:-1, :-2] | p[1:-1, 2:] | p[:-2, :-2] | p[:-2, 2:] | p[2:, :-2] | p[2:, 2:]
        free = ~near
        if free.sum() < 60:
            used.append(""); continue
        paper = float(np.median(x[i][~m]))
        inkv = float(np.percentile(x[i][m], 80))
        layer = np.zeros((32, 32), np.float32)                # added darkness, 0..1 of (ink - paper)
        grain = np.zeros((32, 32), np.float32)                # paper grain: may come up to `gap` px of the ink
        rr, cc = np.flatnonzero(m.any(axis=1)), np.flatnonzero(m.any(axis=0))
        box = np.zeros((32, 32), bool)                        # junk pass, Dec 20: lines / dots next to a stroke read as
        box[max(0, rr[0] - 3):rr[-1] + 4, max(0, cc[0] - 3):cc[-1] + 4] = True   # crossbars, i-dots, 7-tops -> only outside
        outside = ~box                                        # the digit's box + 3 px
        pick = list(rng.choice(kinds, size=min(len(kinds), int(rng.integers(1, 3))), replace=False))
        for k in pick:
            if k == "bar":
                t = int(rng.integers(1, 5)); top = rng.random() < 0.5
                r0 = int(rng.integers(0, 3)) if top else 32 - t - int(rng.integers(0, 3))
                c0 = int(rng.integers(0, 12)) if rng.random() < 0.5 else 0
                c1 = 32 - (int(rng.integers(0, 12)) if rng.random() < 0.5 else 0)
                layer[r0:r0 + t, c0:c1] = np.maximum(layer[r0:r0 + t, c0:c1], rng.uniform(0.6, 1.0))
            elif k == "speck":
                for _ in range(int(rng.integers(3, 13))):
                    r, c, s = int(rng.integers(0, 32)), int(rng.integers(0, 32)), int(rng.integers(1, 3))
                    layer[r:r + s, c:c + s] = np.maximum(layer[r:r + s, c:c + s], rng.uniform(0.4, 1.0))
            elif k == "crease":
                for _ in range(8):                            # a line that would cross the digit's box is not drawn
                    a = rng.uniform(0, np.pi); cx, cy = rng.uniform(0, 32, 2)
                    line = np.clip(1.0 - np.abs((xx - cx) * np.sin(a) - (yy - cy) * np.cos(a)), 0, 1)
                    if not (line[box] > 0).any():
                        layer = np.maximum(layer, line * rng.uniform(0.25, 0.6)); break
            elif k == "grain":
                g = rng.normal(0, rng.uniform(0.04, 0.12), (32, 32))
                lo = rng.normal(0, 1, (5, 5))                 # soft mottling: coarse noise blown up
                lo = np.kron(lo, np.ones((7, 7)))[:32, :32] * rng.uniform(0.03, 0.08)
                grain = np.maximum(grain, np.clip(g + lo, 0, None))
            elif k == "edge":
                j = int(rng.integers(n)); rows = np.flatnonzero(ink[j].any(axis=1))
                if len(rows) < 8: continue
                h = int(rng.integers(2, 6)); top = rng.random() < 0.5
                src = x[j][rows[-h:]] if top else x[j][rows[:h]]          # the bottom of a line above / top of a line below
                src = np.clip((src - float(np.median(x[j][~ink[j]]))) / max(1e-3, float(np.percentile(x[j][ink[j]], 80))), 0, 1)
                dx = int(rng.integers(-3, 4)); src = np.roll(src, dx, axis=1)
                if top: layer[:h] = np.maximum(layer[:h], src)
                else: layer[32 - h:] = np.maximum(layer[32 - h:], src)
        layer = np.maximum(np.where(outside, layer, 0.0), np.where(free, grain, 0.0))
        o = x[i] + layer * (inkv - paper)
        o = np.where(free, np.clip(o, 0, 1), x[i])
        added = int(((o > 0.35) & ~m).sum())
        if float(np.abs(o - x[i]).max()) < 0.05:          # nothing visible was added
            used.append(""); continue
        if not np.array_equal(o[near], x[i][near]) or added > 0.6 * m.sum():
            used.append(""); continue
        out[i] = o; keep[i] = True; used.append("+".join(pick))
    out = out.astype(np.float32)
    if xr.ndim == 4: out = out[..., None]
    print(f"clutter copies: {int(keep.sum())} made, {int((~keep).sum())} left out by the junk filter", flush=True)
    res = (out[keep], yr[keep], wr[keep] * 0.5)
    return res + ([u for u, k in zip(used, keep) if k],) if return_kind else res


UPS = {}


def load_ups(folder):
    """UPS Character Crops the owner checked (training/ups_crops); letters are skipped by load_extra."""
    if folder and os.path.exists(os.path.join(folder, "labels.csv")):
        x, y, _, labels = td.load_extra(folder)
        import exam_split
        pk, dm = exam_split.ups_packages(), exam_split.damaged_labels()
        # Held out by the 1Z AND by the package it was photographed with (Dec 24: by the 1Z alone, UPS digits of photo-exam
        # packages and damaged-exam labels trained the shared reader of Dec 23).
        keep = np.array([not exam_split.ups_held(l, pk, dm) for l in labels], bool)
        x, y, labels = x[keep], y[keep], [l for l, k in zip(labels, keep) if k]
        UPS["x"], UPS["y"], UPS["labels"] = x, y, labels
        print(f"UPS digit crops: {len(y)}")


def recipe_alias():
    """Exception (owner, Dec 19, away from the PC): the runner helper installed on the PC lets only the recipe names it knows
    through (old / new / scan / sliver). While training/recipe_exception.txt exists, a line `sliver=half` in it makes a job sent
    with recipe sliver train recipe half. Delete the file once the PC runs the updated helper (Reinstall-Runner.bat)."""
    p = os.path.join(os.path.dirname(os.path.abspath(__file__)), "recipe_exception.txt")
    out = {}
    if os.path.exists(p):
        for line in open(p):
            line = line.split("#")[0].strip()
            if "=" in line:
                a, b = [v.strip() for v in line.split("=", 1)]
                out[a] = b
    return out


def train(recipe, seed, xs, ys, ws, xr, yr, wr, real_val, syn_val, epochs, fixed=False, lr=None):
    tf.keras.utils.set_random_seed(seed)
    alias = recipe_alias()
    if recipe in alias:
        print(f"RECIPE EXCEPTION (training/recipe_exception.txt): recipe {recipe} trains as recipe {alias[recipe]}", flush=True)
        recipe = alias[recipe]
    if recipe == "real":   # real Digit Crops only: no Synthetic Digits, no Damaged Copies
        xs, ys, ws = xs[:0], ys[:0], ws[:0]
    if recipe == "scan":
        xa, ya, wa = scan_copies(xr, yr, wr, lr, seed)
        xr, yr, wr = np.concatenate([xr, xa]), np.concatenate([yr, ya]), np.concatenate([wr, wa])
    if recipe == "sliver":
        xa, ya, wa = sliver_copies(xr, yr, wr, seed)
        xr, yr, wr = np.concatenate([xr, xa]), np.concatenate([yr, ya]), np.concatenate([wr, wa])
    if recipe in ("half", "halfh", "halfv"):   # OLD + half-wiped copies: both cuts / only across / only down
        xa, ya, wa = half_copies(xr, yr, wr, seed, {"half": "TBLR", "halfh": "TB", "halfv": "LR"}[recipe])
        xr, yr, wr = np.concatenate([xr, xa]), np.concatenate([yr, ya]), np.concatenate([wr, wa])
    if recipe == "clutter":   # OLD + busy-background copies (nothing on the digit itself)
        xa, ya, wa = clutter_copies(xr, yr, wr, seed)
        xr, yr, wr = np.concatenate([xr, xa]), np.concatenate([yr, ya]), np.concatenate([wr, wa])
    if recipe == "ups" and UPS.get("x") is not None:   # OLD + the owner-checked UPS digit crops (this fold's stickers held out)
        keep = UPS.get("train")
        xu, yu = (UPS["x"], UPS["y"]) if keep is None else (UPS["x"][keep], UPS["y"][keep])
        wu = np.full(len(yu), float(wr.mean()) if len(wr) else 1.0, np.float32)
        xr, yr, wr = np.concatenate([xr, xu]), np.concatenate([yr, yu]), np.concatenate([wr, wu])
    if recipe == "new":
        wr = wr * (REAL_SHARE / (1 - REAL_SHARE)) * ws.sum() / max(wr.sum(), 1e-9)
    x = np.concatenate([xs, xr]); y = np.concatenate([ys, yr]); w = np.concatenate([ws, wr]).astype(np.float32)
    real = np.concatenate([np.zeros(len(ys), bool), np.ones(len(yr), bool)])
    if LIVE.get("feed") is not None and LIVE["feed"].pool is None:   # live practice wall: the real Digit Crops it learns from
        LIVE["feed"].pool = (xr, yr) if len(yr) else (x, y)
    ds = tf.data.Dataset.from_tensor_slices((x, y, w, real)).shuffle(len(y), seed=seed, reshuffle_each_iteration=True)
    if recipe in ("new", "real"):
        ds = ds.map(lambda a, b, c, r: (tf.cond(r, lambda: augment(a), lambda: a), b, c), num_parallel_calls=tf.data.AUTOTUNE)
    else:
        ds = ds.map(lambda a, b, c, r: (a, b, c))
    ds = ds.batch(128).prefetch(tf.data.AUTOTUNE)
    m = td.build()
    m.compile(optimizer=keras.optimizers.Adam(2e-3), loss="sparse_categorical_crossentropy", metrics=["accuracy"])
    if fixed:  # the final model: a fixed epoch count from the folds, nothing held out
        cb = [keras.callbacks.ReduceLROnPlateau(monitor="loss", patience=2, factor=0.5)]
        if LIVE.get("feed") is not None:   # Dec 18: the final trainings had no live view (dashboard froze on the generator)
            cb.append(LIVE["feed"].callback())
        m.fit(ds, epochs=epochs, verbose=2, callbacks=cb)
        return m, epochs
    val = real_val if recipe in ("new", "real") else syn_val
    cb = [keras.callbacks.ReduceLROnPlateau(patience=2, factor=0.5),
          keras.callbacks.EarlyStopping(patience=4, restore_best_weights=True)]
    if LIVE.get("feed") is not None:
        cb.append(LIVE["feed"].callback())
    h = m.fit(ds, validation_data=val, epochs=epochs, verbose=2, callbacks=cb)
    best = int(np.argmin(h.history["val_loss"])) + 1
    return m, best


# Owner, Dec 19: the held-out photo-exam packages (exam_split.is_exam) never train anything: not the shipped model, not a
# fold of the recipe decision. The model that is tested is the model that ships (it is also written as
# digit_classifier_exam.lrw, the file the photo tests read). Before: the shipped model trained on them, a twin without them was tested.
EXCLUDE_EXAM = True
TEAM_NAMES = ("digit_classifier_b", "digit_classifier_c")   # Digit Reader Team: the other seeds beside digit_classifier


def team_probs(paths, x):
    """The team's reading: the mean of its members' probabilities (as the app averages them)."""
    return sum(common.tflite_run(q, x) for q in paths) / len(paths)


def load_syn(data):
    """Synthetic Digits (digits_train.lrd) minus near-blank ones."""
    _, xs, ys = common.load_lrd(os.path.join(data, "digits_train.lrd"))
    xs = xs.astype(np.float32) / 255; ys = ys[:, 0].astype(np.int32)
    ink = xs.reshape(len(xs), -1).sum(1); med = np.array([np.median(ink[ys == d]) for d in range(10)])
    keep = ink >= 0.15 * med[ys]
    return xs[keep], ys[keep]


def syn_for(recipe, xs, ys, data_fonts):
    """Recipe "fonts": the OLD recipe on Synthetic Digits drawn only in fonts that match real labels (SYNTH_FONTS)."""
    if recipe != "fonts":
        return xs, ys
    if not data_fonts or not os.path.exists(os.path.join(data_fonts, "digits_train.lrd")):
        sys.exit(f"recipe fonts needs --data-fonts with digits_train.lrd (got {data_fonts})")
    return load_syn(data_fonts)


def load_inputs(data, extra, damaged):
    xs, ys = load_syn(data)
    _, xv, yv = common.load_lrd(os.path.join(data, "digits_val.lrd"))
    xv = xv.astype(np.float32) / 255; yv = yv[:, 0].astype(np.int32)
    xd, yd, _, ld = td.load_extra(damaged)
    xe, ye, te, le = td.load_extra(extra)
    ok = np.array([l not in set(ld) for l in le])
    if EXCLUDE_EXAM:  # no crops from held-out photo-exam packages
        from exam_split import is_exam
        ok &= np.array([not is_exam(l) for l in le])
        print(f"photo-exam packages left out of training: {int(sum(is_exam(l) for l in le))} Digit Crops of {len(set(l for l in le if is_exam(l)))} packages")
    xe, ye, te, le = xe[ok], ye[ok], te[ok], [l for l, k in zip(le, ok) if k]
    files = []
    import csv
    for r in csv.DictReader(open(os.path.join(extra, "labels.csv"))):
        if os.path.exists(os.path.join(extra, r["file"])) and r.get("digit", "").isdigit():
            files.append(r["file"])
    files = [f for f, k in zip(files, ok) if k]
    dmg = None
    p = os.path.join(data, "digits_realdmg.lrd")
    if os.path.exists(p):
        _, xr, yr = common.load_lrd(p)
        tr = open(os.path.join(data, "digits_realdmg.tracking.txt")).read().split("\n")[:len(yr)]
        dmg = (xr.astype(np.float32) / 255, yr[:, 0].astype(np.int32), tr)
    return (xs, ys), (xv, yv), (xe, ye, te, le, files), (xd, yd, ld), dmg


def final(a):
    """The shipped model: the winning recipe on ALL real crops (the exam stays out), fixed epochs."""
    which = "Digit Reader Model"
    from exam_split import is_exam
    if livefeed.on():
        livefeed.show(title=f"Model Training: {which}, recipe {a.final}", step="Loading the real Digit Crops and the practice data",
                      panels=[], stats=[("Stage", "loading", "#a78bfa")], progress="0")
    (xs, ys), (xv, yv), (xe, ye, te, le, files), (xd, yd, ld), dmg = load_inputs(a.data, a.extra, a.damaged)
    if livefeed.on():
        k = np.random.default_rng(7).choice(len(ye), size=min(108, len(ye)), replace=False) if len(ye) else []
        if len(k):
            livefeed.image("loaded.ppm", livefeed.wall(xe[np.sort(k)][..., 0] if xe.ndim == 4 else xe[np.sort(k)], [None] * len(k),
                                                       cols=12, scale=2, reads=ye[np.sort(k)]))
        livefeed.show(title=f"Model Training: {which}, recipe {a.final}", step="Real Digit Crops loaded, starting the first lesson",
                      panels=[("loaded.ppm", f"a sample of the {len(ye)} owner-approved real Digit Crops it will learn from (number = true digit)")],
                      stats=[("Real Digit Crops", f"{len(ye)}", "#22c55e"), ("Made-up digits", f"{len(ys)}", "#60a5fa"),
                             ("Damaged exam digits", f"{len(yd)}", "#f59e0b")])
    if not EXCLUDE_EXAM or any(is_exam(l) for l in le) or set(le) & set(ld):
        sys.exit("final: a photo-exam package or a damaged-exam label is in the training set; nothing trained")
    wr = (td.shipper_weights(le) * np.where(te, 3.0, 1.0)).astype(np.float32)
    xs, ys = syn_for(a.final, xs, ys, a.data_fonts)
    ws = np.ones(len(ys), np.float32)
    if dmg is not None:
        okd = np.array([t not in set(ld) for t in dmg[2]])
        okd &= np.array([not is_exam(t) for t in dmg[2]])   # Damaged Copies of photo-exam packages stay out too
        xs = np.concatenate([xs, dmg[0][okd]]); ys = np.concatenate([ys, dmg[1][okd]])
        ws = np.concatenate([ws, np.full(int(okd.sum()), 0.5, np.float32)])
    # Several seeds (one seed swings the damaged exam by several digits). The kept seed is the one with the lowest
    # made-up-digit validation loss: a training-side measure (test audit, Dec 19). Until then the damaged exam picked the
    # seed, was the gate and the reported score at once, so the reported number was a best-of-3. The exam is now only
    # the gate (strict, unchanged) and an honest score of the one kept model; every seed's exam read is still printed.
    best = None; seeds_done = []
    n_seeds = max(1, a.final_seeds)
    # Seeds side by side (efficiency audit Dec 18): on a big machine every seed trains in its own process at the same
    # time (they share only the read-only data), hands back its weights and its exam reads, and this process judges
    # them in seed order exactly as before. LR_TRAIN_SERIAL=1 or under 8 cores = one after the other (unchanged).
    one = int(os.environ.get("LR_FINAL_SEED", "0")); sdir = os.environ.get("LR_FINAL_DIR", "")
    cores = os.cpu_count() or 1
    side = (one == 0 and n_seeds > 1 and os.environ.get("LR_TRAIN_SERIAL", "0") != "1"
            and (cores >= 8 or os.environ.get("LR_TRAIN_SIDE") == "1"))   # LR_TRAIN_SIDE=1: also on a small machine (tests)
    if side:
        import subprocess, tempfile
        sdir = tempfile.mkdtemp(prefix="final-seeds-")
        per = max(2, cores // (2 * n_seeds))   # the shipped and the photo-exam model train at the same time
        procs = []
        for seed in range(1, n_seeds + 1):
            env = dict(os.environ, LR_FINAL_SEED=str(seed), LR_FINAL_DIR=sdir, LR_TF_THREADS=str(per))
            if seed != 1:
                env["LR_OUT"] = ""   # one seed draws the live view
            procs.append((seed, subprocess.Popen([sys.executable] + sys.argv, env=env)))
        failed = [str(seed) for seed, p in procs if p.wait() != 0]
        if failed:
            sys.exit(f"final: seeds failed: {','.join(failed)}")
    for seed in ([one] if one else range(1, n_seeds + 1)):
        if side:
            m_s = td.build(); m_s.load_weights(os.path.join(sdir, f"seed-{seed}.weights.h5"))
            got = json.load(open(os.path.join(sdir, f"seed-{seed}.json")))
            pd_s = np.array(got["reads"]); ex = got["exam"]; vl = got["val_loss"]
        else:
            if livefeed.on():
                pick = np.arange(min(96, len(yd)))   # damaged exam digits: what the seed is judged on
                LIVE["feed"] = livefeed.EpochFeed(f"Model Training: {which}, recipe {a.final}",
                                                  x=xd[pick], y=yd[pick], epochs=a.epochs, step=f"{which}, seed {seed} of {n_seeds}")
            m_s, _ = train(a.final, seed, xs, ys, ws, xe, ye, wr, None, None, a.epochs, fixed=True, lr=le)
            if livefeed.on():
                livefeed.show(title=f"Model Training: {which}, recipe {a.final}", step=f"Judging seed {seed} of {n_seeds} on the damaged exam",
                              panels=[], stats=[("Seed", f"{seed} of {n_seeds}", "#e6edf3")])
            pd_s = m_s.predict(xd, verbose=0).argmax(1)
            ex = float((pd_s == yd).mean())
            vl = float(m_s.evaluate(xv, yv, verbose=0)[0])
            if one:   # a side-by-side seed: hand the weights and the reads to the judging process, nothing else
                m_s.save_weights(os.path.join(sdir, f"seed-{seed}.weights.h5"))
                json.dump({"reads": [int(v) for v in pd_s], "exam": ex, "val_loss": vl}, open(os.path.join(sdir, f"seed-{seed}.json"), "w"))
                return
        if livefeed.on():
            okd = [bool(v) for v in (pd_s == yd)]
            livefeed.image("judged.ppm", livefeed.wall(xd[..., 0] if xd.ndim == 4 else xd, okd, cols=20, scale=1, pad=2, reads=pd_s, truth=yd))
            if best is None or vl < best[2]:
                livefeed.image("kept.ppm", livefeed.wall(xd[..., 0] if xd.ndim == 4 else xd, okd, cols=20, scale=1, pad=2, reads=pd_s, truth=yd))
            livefeed.show(title=f"Model Training: {which}, recipe {a.final}", step=f"Seed {seed} of {n_seeds} judged",
                          panels=[("judged.ppm", f"seed {seed}: every damaged exam digit read by the new model: {sum(okd)}/{len(okd)} right "
                                                 f"(red = wrong, read/true)")],
                          stats=[("Seed", f"{seed} of {n_seeds}", "#e6edf3"), ("Damaged exam", f"{100 * ex:.1f}%", "#22c55e"),
                                 ("Kept seed so far", f"{100 * (ex if best is None or vl < best[2] else best[1]):.1f}%", "#a78bfa"),
                                 ("Made-up quiz mistake level", f"{vl:.4f}", "#f59e0b")])
        print(f"final seed {seed}: damaged exam {ex:.3f}, synthetic val loss {vl:.4f}")
        if best is None or vl < best[2]:
            best = (m_s, ex, vl, seed)
        seeds_done.append((m_s, ex, vl, seed))
    # Digit Reader Team (Dec 22): every seed ships (the app averages their readings), first member = the seed kept as
    # before (lowest made-up-digit validation loss), the others as digit_classifier_b / _c in the same order. One seed
    # alone reads a half-erased digit one way or the other by luck; the average says "unsure" there.
    seeds_done.sort(key=lambda t: t[2])
    team = seeds_done[:1 + len(TEAM_NAMES)]
    m, exam, _, seed = team[0]
    out = a.models_out
    # Gate (as train_digits.py): never ship a model that reads fewer damaged-exam digits than the current one.
    # Dec 11: run 381 shipped 116/131 against the current 123/131 because this path had no gate.
    tfl = os.path.join(out, "digit_classifier.tflite")
    os.makedirs("build/candidates", exist_ok=True)
    cand = os.path.join("build/candidates", "digit_classifier.candidate.tflite")
    if livefeed.on():
        livefeed.show(title=f"Model Training: {which}, recipe {a.final}", step=f"Packing seed {seed} for the phone and comparing it with the current model",
                      panels=[("kept.ppm", f"seed {seed} (kept): its damaged exam reads (red = wrong, read/true)")],
                      stats=[("Kept seed", f"{seed}", "#e6edf3"), ("Damaged exam (kept seed)", f"{100 * exam:.1f}%", "#22c55e")])
    common.export_tflite(m, cand, (32, 32, 1))
    cands = [cand]
    for (mt, _, _, _), nm in zip(team[1:], TEAM_NAMES):
        cands.append(os.path.join("build/candidates", nm + ".candidate.tflite")); common.export_tflite(mt, cands[-1], (32, 32, 1))
    olds = [tfl] + [q for q in (os.path.join(out, nm + ".tflite") for nm in TEAM_NAMES) if os.path.exists(q)]
    pn = team_probs(cands, xd); po = team_probs(olds, xd) if os.path.exists(tfl) else None
    new_d = float((pn.argmax(1) == yd).mean()); old_d = None if po is None else float((po.argmax(1) == yd).mean())
    new_cw = int(((pn.argmax(1) != yd) & (pn.max(1) >= 0.9)).sum()); old_cw = None if po is None else int(((po.argmax(1) != yd) & (po.max(1) >= 0.9)).sum())
    # Gate (owner, Dec 22: "do what you think is best" on the outside review's finding). Before: fewer damaged-exam digits
    # than the current model by even one = no model, though two equally good trainings differ by ~4 digits by seed alone
    # (an equal model failed about half the time, and every lucky winner raised the bar). Now: the new team may be behind
    # by at most this run's own seed spread (best minus worst single seed, at most 1% of the exam), and it may not make
    # more wrong reads at >= 90% than the current one. The Report Card stays the judge of what ships.
    singles = [int(round(t[1] * len(yd))) for t in seeds_done]
    spread = min(max(singles) - min(singles), max(1, len(yd) // 100)) if len(singles) > 1 else 0
    behind = 0 if old_d is None else int(round((old_d - new_d) * len(yd)))
    gate_ok = old_d is None or (behind <= spread and new_cw <= old_cw)
    print(f"gate: team of {len(cands)}: {int(round(new_d * len(yd)))} of {len(yd)} right, wrong at >= 90%: {new_cw}; current ({len(olds)} model(s)): "
          f"{'none' if old_d is None else int(round(old_d * len(yd)))} right, wrong at >= 90%: {old_cw}; single seeds {singles}, spread allowed {spread}", flush=True)
    if livefeed.on():
        keep = gate_ok or a.force
        livefeed.show(title=f"Model Training: {which}, recipe {a.final}",
                      step="Gate: the new model ships" if keep else "Gate: the current model reads more damaged digits, it stays",
                      stats=[("New model (phone file)", f"{100 * new_d:.1f}%", "#22c55e" if keep else "#ef4444"),
                             ("Current model", "none" if old_d is None else f"{100 * old_d:.1f}%", "#60a5fa"),
                             ("Verdict", "ship" if keep else "keep current", "#22c55e" if keep else "#f59e0b")])
    print(f"damaged exam: new model {new_d:.3f} (seed {seed}), current model {old_d if old_d is None else round(old_d, 3)}")
    if not gate_ok and not a.force:
        print("New model fails the gate (behind the current one by more than the seed spread, or more wrong reads at >= 90%); keeping the current model (candidate in build/candidates, --force to override).")
        return
    common.save_keras(m, out, "digit_classifier")
    size = common.export_tflite(m, tfl, (32, 32, 1))
    common.export_lrw(m, os.path.join(out, "digit_classifier.lrw"), meta={"classes": 10})
    # the photo tests read this file: the same model, byte for byte (training/model_split_check.py proves it)
    common.export_lrw(m, os.path.join(out, "digit_classifier_exam.lrw"), meta={"classes": 10})
    common.write_testvec(os.path.join(out, "digit_classifier.testvec.json"), tfl, xv[:3])
    for nm in TEAM_NAMES:   # a smaller team than before leaves no stale member behind
        for ext in (".tflite", ".lrw", ".testvec.json"):
            if os.path.exists(os.path.join(out, nm + ext)): os.remove(os.path.join(out, nm + ext))
    for (mt, _, _, _), nm in zip(team[1:], TEAM_NAMES):
        common.export_tflite(mt, os.path.join(out, nm + ".tflite"), (32, 32, 1))
        common.export_lrw(mt, os.path.join(out, nm + ".lrw"), meta={"classes": 10})
        common.write_testvec(os.path.join(out, nm + ".testvec.json"), os.path.join(out, nm + ".tflite"), xv[:3])
    # predict, not evaluate: a seed trained side by side is loaded from its weights file and is not compiled (Baby Training, Dec 19)
    acc = float((m.predict(xv, verbose=0).argmax(1) == np.asarray(yv).reshape(-1)).mean())
    common.save_metrics(out, "digit_classifier", {"recipe": recipe_alias().get(a.final, a.final), "epochs": a.epochs, "seed": seed, "team_seeds": [int(t[3]) for t in team], "real_crops": int(len(ye)), "exam_packages_excluded": True,
                        "damaged_exam_acc": round(new_d, 4), "damaged_exam_wrong_at_90": new_cw, "damaged_exam_single_seeds": singles, "val_accuracy": round(float(acc), 4), "tflite_bytes": size,
                        "params": int(m.count_params())})
    print(f"final digit model ({recipe_alias().get(a.final, a.final)}, {a.epochs} epochs, {len(ye)} real crops, no photo-exam packages): damaged exam {new_d:.3f} (team of {len(cands)}), synthetic val {acc:.4f}")


def main():
    exam_guard.check()  # owner: exam Digit Crops are never trained on
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True); ap.add_argument("--fold", type=int, default=-1)
    ap.add_argument("--final", choices=["old", "new", "scan", "sliver", "real", "fonts", "ups", "half", "halfh", "halfv", "clutter"], help="train the shipped model with this recipe instead of a fold")
    ap.add_argument("--models-out", default="models")
    ap.add_argument("--folds", type=int, default=5); ap.add_argument("--out", default="build/cv")
    ap.add_argument("--extra", default="training/real_crops"); ap.add_argument("--damaged", default="training/real_damaged_test")
    ap.add_argument("--epochs", type=int, default=12)
    ap.add_argument("--runs", default="old1,old2,new1", help="runs: <recipe><seed>, recipes old/new/scan/sliver/real/fonts/ups/half/halfh/halfv/clutter")
    ap.add_argument("--ups", default="training/ups_crops", help="UPS digit crops added by recipe ups")
    ap.add_argument("--data-fonts", default="build/datasets_fonts", help="Synthetic Digits in real-label fonts only (recipe fonts)")
    ap.add_argument("--exclude-exam", action="store_true", help="no effect any more: photo-exam packages are always left out (Dec 19)")
    ap.add_argument("--final-seeds", type=int, default=3, help="with --final: seeds to train; the best on the damaged exam is kept")
    ap.add_argument("--force", action="store_true", help="with --final: ship even if worse on the damaged exam than the current model")
    a = ap.parse_args()
    threads = int(os.environ.get("LR_TF_THREADS", "0"))
    if threads > 0:  # set before TensorFlow runs anything
        tf.config.threading.set_intra_op_parallelism_threads(threads)
        tf.config.threading.set_inter_op_parallelism_threads(2)
    import review_guard  # hard check (owner, Dec 17): only owner-approved crops may train
    review_guard.check()
    load_ups(a.ups)
    if a.final:
        return final(a)
    runs = a.runs.split(",")
    runs_all = os.environ.get("LR_CV_RUNS", a.runs).split(",")   # every run of the job (live fold grid)
    # Big machine (the owner's PC): each run of this fold in its own process, side by side, with the
    # cores split between them. Each run keeps its own seed; results are written per run as before.
    # LR_CV_PARALLEL=0 turns it off; machines under 8 cores run one at a time (unchanged).
    cores = os.cpu_count() or 1
    if len(runs) > 1 and cores >= 8 and os.environ.get("LR_CV_PARALLEL", "1") != "0" and a.fold >= 0:
        import subprocess
        per = max(1, cores // len(runs))
        procs = []
        for run in runs:
            args = [sys.executable] + [x for x in sys.argv if not x.startswith("--runs=")]
            if "--runs" in args:
                args[args.index("--runs") + 1] = run
            else:
                args += ["--runs", run]
            env = dict(os.environ, LR_TF_THREADS=str(per), LR_CV_PARALLEL="0",
                       LR_LIVE_SHOW="1" if run == runs[0] else "0", LR_CV_RUNS=a.runs)   # one run draws the live view
            procs.append((run, subprocess.Popen(args, env=env)))
        failed = [run for run, p in procs if p.wait() != 0]
        if failed:
            sys.exit(f"fold {a.fold}: runs failed: {','.join(failed)}")
        return
    os.makedirs(a.out, exist_ok=True)
    (xs, ys), (xv, yv), (xe, ye, te, le, files), (xd, yd, ld), dmg = load_inputs(a.data, a.extra, a.damaged)
    fold = assign_folds(le, a.folds)
    test = np.array([fold[l] == a.fold for l in le])
    # Inner split of the training labels for NEW's early stopping (~12% of them).
    inner = np.array([(not t) and zlib.crc32(("inner" + l).encode()) % 100 < 12 for l, t in zip(le, test)])
    train_r = ~test & ~inner
    sw = td.shipper_weights(le)
    wr = (sw * np.where(te, 3.0, 1.0)).astype(np.float32)
    xr, yr, wrr = xe[train_r], ye[train_r], wr[train_r]
    okd = None
    if dmg is not None:
        from exam_split import is_exam
        held = {l for l, t in zip(le, test | inner) if t} | set(ld)
        okd = np.array([t not in held and not is_exam(t) for t in dmg[2]])

    def syn_set(recipe):   # per recipe: synthetic set (all fonts or matched fonts) + this fold's damaged copies
        sx, sy = syn_for(recipe, xs, ys, a.data_fonts)
        sw = np.ones(len(sy), np.float32)
        if okd is not None:
            sx = np.concatenate([sx, dmg[0][okd]]); sy = np.concatenate([sy, dmg[1][okd]])
            sw = np.concatenate([sw, np.full(int(okd.sum()), 0.5, np.float32)])
        return sx, sy, sw
    real_val = (xe[inner], ye[inner]); syn_val = (xv, yv)
    tr_labels = [l for l, k in zip(le, train_r) if k]
    # UPS digit crops: folded by sticker (1Z number). Recipe ups trains on the other folds' stickers;
    # every run is scored on this fold's stickers (set "ups"), so UPS reading is judged out of fold.
    ups_test = None
    if UPS.get("x") is not None:
        ups_test = np.array([zlib.crc32(("ups" + l).encode()) % a.folds == a.fold for l in UPS["labels"]])
        UPS["train"] = ~ups_test
    for run in runs:
        recipe, seed = run.rstrip("0123456789"), int(run[len(run.rstrip("0123456789")):])
        if livefeed.on() and os.environ.get("LR_LIVE_SHOW", "1") == "1":
            pick = np.where(test)[0][:96]   # this fold's held-out real crops: what the run is judged on
            LIVE["feed"] = livefeed.EpochFeed(f"Training Method Test: Quiz Round {a.fold + 1} of {a.folds}, recipe {run}",
                                              x=xe[pick], y=ye[pick], epochs=a.epochs, step=f"Quiz Round {a.fold + 1}, recipe {run}",
                                              extra_panels=lambda _m: fold_grid(a.out, a.folds, runs_all))
        rx, ry, rw = syn_set(recipe)
        m, best = train(recipe, seed, rx, ry, rw, xr, yr, wrr, real_val, syn_val, a.epochs, lr=tr_labels)
        pt = m.predict(xe[test], verbose=0); pd = m.predict(xd, verbose=0)
        with open(os.path.join(a.out, f"fold{a.fold}_{run}.csv"), "w") as f:
            f.write("set,file,label,shipper,digit," + ",".join(f"p{i}" for i in range(10)) + "\n")
            for i, j in enumerate(np.where(test)[0]):
                f.write(f"cv,{files[j]},{le[j]},{td.shipper(le[j])},{ye[j]}," + ",".join(f"{v:.5f}" for v in pt[i]) + "\n")
            for i in range(len(yd)):
                f.write(f"exam,{i},{ld[i]},{td.shipper(ld[i])},{yd[i]}," + ",".join(f"{v:.5f}" for v in pd[i]) + "\n")
            if ups_test is not None and ups_test.any():
                pu = m.predict(UPS["x"][ups_test], verbose=0)
                for i, j in enumerate(np.where(ups_test)[0]):
                    f.write(f"ups,{j},{UPS['labels'][j]},ups,{UPS['y'][j]}," + ",".join(f"{v:.5f}" for v in pu[i]) + "\n")
        json.dump({"best_epoch": best, "recipe": recipe, "seed": seed, "fold": a.fold,
                   "train_real": int(train_r.sum()), "test_real": int(test.sum())},
                  open(os.path.join(a.out, f"fold{a.fold}_{run}.json"), "w"))
        common.export_tflite(m, os.path.join(a.out, f"fold{a.fold}_{run}.tflite"), (32, 32, 1))
        print(f"fold {a.fold} {run}: best epoch {best}, cv acc {float((pt.argmax(1) == ye[test]).mean()):.4f}, exam acc {float((pd.argmax(1) == yd).mean()):.4f}")


LIVE = {}


def fold_grid(out, folds, runs):
    """Live panel: one square per fold (rows) and run (columns), coloured by out-of-fold accuracy."""
    vals, names = [], []
    cols = [livefeed.GREY, livefeed.RED, livefeed.ORANGE, livefeed.GREEN]
    for f in range(folds):
        row = []
        for r in runs:
            p = os.path.join(out, f"fold{f}_{r}.csv")
            if not os.path.exists(p):
                row.append(0); continue
            ok = n = 0
            for line in open(p).read().split("\n")[1:]:
                c = line.split(",")
                if len(c) > 15 and c[0] == "cv":
                    n += 1; ok += int(np.argmax([float(v) for v in c[5:15]]) == int(c[4]))
            acc = ok / max(1, n)
            row.append(3 if acc >= 0.995 else 2 if acc >= 0.985 else 1)
        vals.append(row)
    livefeed.image("folds.ppm", livefeed.grid(vals, cols))
    return [("folds.ppm", "Quiz Rounds (rows) x recipes " + ", ".join(runs) + ": green >= 99.5% right, orange >= 98.5%, grey = not yet")]


if __name__ == "__main__":
    main()
