"""Live view for the PC runner's dashboard (tools/pc-runner/DESIGN.md v10, item 4).

Writes $LR_OUT/live/live.txt (key=value lines the dashboard reads: title, step, progress, stat.N,
panel.N) and the pictures it names as binary PPM/PGM. Each file is written under a dot-name and
renamed, so the box's live.sh never sends half a file. Does nothing when LR_OUT is not set (normal
runs, GitHub CI). Display only: nothing here feeds back into training.
"""
import os
import numpy as np

try:                                     # freeze record for a hung training job (stall watch, run-job.sh)
    import freeze  # noqa: F401
except Exception:
    pass

_DIR = os.path.join(os.environ["LR_OUT"], "live") if os.environ.get("LR_OUT") else None
_state = {}

GREEN, RED, BLUE, PURPLE, ORANGE, GREY = (34, 197, 94), (239, 68, 68), (59, 130, 246), (167, 139, 250), (245, 158, 11), (100, 110, 125)
BG = (21, 26, 34)


def on():
    return _DIR is not None


_last = {}


def _write(name, data):
    # an unchanged view is not rewritten: the runner's stall watch counts any new file as progress (Dec 17 hang)
    if _last.get(name) == data:
        return
    _last[name] = data
    os.makedirs(_DIR, exist_ok=True)
    tmp = os.path.join(_DIR, "." + name)
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, os.path.join(_DIR, name))


def stall_limit(seconds):
    """This stage's stall limit for the runner's watch (seconds, 120..1800; it can only shorten the job kind's limit)."""
    if on():
        _write("stall.txt", b"%d\n" % seconds)


def image(name, a):
    """a: HxW uint8 (gray) or HxWx3 uint8 (colour), at most 1024 x 1024."""
    if not on():
        return
    a = np.ascontiguousarray(np.clip(a, 0, 255).astype(np.uint8)[:1024, :1024])
    head = b"P5" if a.ndim == 2 else b"P6"
    _write(name, head + b"\n%d %d\n255\n" % (a.shape[1], a.shape[0]) + a.tobytes())


def series(ys, room=150):
    """Numbers as 'n:v,v,...' (n = how many there really were), thinned evenly to fit room characters; the
    dashboard's Animated view draws these curves itself."""
    ys = [float(y) for y in ys]
    n = len(ys)
    for k in range(min(n, 40), 0, -1):
        pick = ys if k >= n else [ys[round(i * (n - 1) / (k - 1))] if k > 1 else ys[-1] for i in range(k)]
        t = f"{n}:" + ",".join(f"{y:.3g}" for y in pick)
        if len(t) <= room:
            return t
    return f"{n}:"


def update(**kv):
    """title=, step=, progress= (0..1), stats=[(label, value, '#hex')], panels=[(file, caption)],
    curves=[(label, '#hex', [numbers])] (at most 4; for the dashboard's Animated view)."""
    if not on():
        return
    stats = kv.pop("stats", None); panels = kv.pop("panels", None); curves = kv.pop("curves", None)
    _state.update({k: v for k, v in kv.items() if v is not None})
    if stats is not None:
        for k in [k for k in _state if k.startswith("stat.")]:
            del _state[k]
        for i, (lab, val, col) in enumerate(stats):
            _state[f"stat.{i}"] = f"{lab}|{val}|{col}"
    if panels is not None:
        for k in [k for k in _state if k.startswith("panel.")]:
            del _state[k]
        for i, (f, cap) in enumerate(panels):
            _state[f"panel.{i}"] = f"{f}|{cap}"
    if curves is not None:
        for k in [k for k in _state if k.startswith("curve.")]:
            del _state[k]
        for i, (lab, col, ys) in enumerate(curves[:4]):
            _state[f"curve.{i}"] = f"{lab}|{col}|" + series(ys)
    lines = []
    for k, v in _state.items():
        v = str(v).replace("\n", " ")[:200]
        lines.append(f"{k}={v}")
    _write("live.txt", ("\n".join(lines) + "\n").encode("ascii", "replace"))


def _line(img, x0, y0, x1, y1, col):
    n = int(max(abs(x1 - x0), abs(y1 - y0))) + 1
    for t in np.linspace(0, 1, n):
        x = int(round(x0 + (x1 - x0) * t)); y = int(round(y0 + (y1 - y0) * t))
        if 0 <= y < img.shape[0] and 0 <= x < img.shape[1]:
            img[max(0, y - 1):y + 1, max(0, x - 1):x + 1] = col


def chart(series, w=480, h=220, lo=None, hi=None, max_x=None):
    """Line chart: series = [(values, colour)]; returns an HxWx3 array (dark background, grid)."""
    img = np.zeros((h, w, 3), np.uint8); img[:] = BG
    vals = [v for s, _ in series for v in s]
    if not vals:
        return img
    lo = min(vals) if lo is None else lo; hi = max(vals) if hi is None else hi
    if hi - lo < 1e-9:
        hi = lo + 1
    n = max_x or max(len(s) for s, _ in series)
    for gy in range(5):
        img[8 + gy * (h - 16) // 4, 8:w - 8] = (40, 48, 60)
    for s, col in series:
        pts = [(8 + (w - 16) * i / max(1, n - 1), h - 8 - (h - 16) * (v - lo) / (hi - lo)) for i, v in enumerate(s)]
        for (a, b), (c, d) in zip(pts, pts[1:]):
            _line(img, a, b, c, d, col)
        for a, b in pts:
            img[max(0, int(b) - 2):int(b) + 3, max(0, int(a) - 2):int(a) + 3] = col
    return img


# 3 x 5 pixel digits (and a few marks) so a wall can show what the model read under each Digit Crop.
_FONT = {
    "0": "111101101101111", "1": "010110010010111", "2": "111001111100111", "3": "111001111001111",
    "4": "101101111001001", "5": "111100111001111", "6": "111100111101111", "7": "111001010010010",
    "8": "111101111101111", "9": "111101111001111", "?": "111001011000010", "-": "000000111000000",
    "/": "001001010100100", " ": "000000000000000",
}


def text(img, x, y, s, col, scale=2):
    """Draws s (digits, '?', '-', '/') at x, y in the 3 x 5 font; returns the width drawn."""
    for i, ch in enumerate(str(s)):
        bits = _FONT.get(ch, _FONT["?"])
        for k, b in enumerate(bits):
            if b == "1":
                yy = y + (k // 3) * scale; xx = x + i * 4 * scale + (k % 3) * scale
                img[max(0, yy):max(0, yy + scale), max(0, xx):max(0, xx + scale)] = col
    return len(str(s)) * 4 * scale


def wall(crops, ok, cols=12, scale=2, pad=3, reads=None, truth=None):
    """Crop wall: crops (N x h x w uint8 or float 0..1), ok = list of True/False/None (frame colour).
    reads (optional): the digit the model read for each Digit Crop, written under it (with the true digit after a
    '/' when it is wrong)."""
    crops = np.asarray(crops)
    if crops.dtype != np.uint8:
        crops = (np.clip(crops, 0, 1) * 255).astype(np.uint8)
    crops = crops.reshape(len(crops), crops.shape[1], crops.shape[2])
    ch, cw = crops.shape[1] * scale, crops.shape[2] * scale
    fs = max(1, scale)   # font scale: 5 rows high
    lab = 0 if reads is None else 5 * fs + 4
    rows = (len(crops) + cols - 1) // cols
    img = np.zeros((rows * (ch + 2 * pad + lab), cols * (cw + 2 * pad), 3), np.uint8); img[:] = BG
    for i, c in enumerate(crops):
        y = (i // cols) * (ch + 2 * pad + lab); x = (i % cols) * (cw + 2 * pad)
        col = GREY if ok[i] is None else (GREEN if ok[i] else RED)
        img[y:y + ch + 2 * pad, x:x + cw + 2 * pad] = col
        img[y + pad:y + pad + ch, x + pad:x + pad + cw] = np.kron(c, np.ones((scale, scale), np.uint8))[..., None]
        if reads is not None:
            s = str(int(reads[i]))
            if truth is not None and ok[i] is False:
                s += "/" + str(int(truth[i]))
            w = len(s) * 4 * fs
            text(img, x + max(0, (cw + 2 * pad - w) // 2), y + ch + 2 * pad + 2, s, col, fs)
    return img


def show(title=None, step=None, panels=None, stats=None, progress=None, curves=None, **kv):
    """A stage view: the panels drawn big (focus=panels), curves beside them when given."""
    update(title=title, step=step, panels=panels, stats=stats, progress=progress, curves=curves if curves is not None else [],
           focus="panels", **kv)


def grid(values, colours, cell=40, pad=4):
    """Grid of coloured squares (e.g. folds x runs); values only pick the colour index."""
    rows = len(values); cols = max(len(r) for r in values)
    img = np.zeros((rows * (cell + pad) + pad, cols * (cell + pad) + pad, 3), np.uint8); img[:] = BG
    for r, row in enumerate(values):
        for c, v in enumerate(row):
            img[pad + r * (cell + pad):pad + r * (cell + pad) + cell, pad + c * (cell + pad):pad + c * (cell + pad) + cell] = colours[v]
    return img


class EpochFeed:
    """Keras callback: training curves, plus a crop wall of fixed validation examples when given."""

    def __init__(self, title, x=None, y=None, epochs=None, step="Training", extra_stats=None, extra_panels=None, pool=None):
        self.title, self.x, self.y, self.epochs, self.step = title, x, y, epochs, step
        self.pool = pool   # (x, y) of practice examples: a fresh handful is read by the model a few times a second
        self._rng = np.random.default_rng(12345)   # its own generator: the training's random state is never touched
        self.extra = extra_stats or (lambda: [])
        self.extra_panels = extra_panels or (lambda model: [])   # called with the model
        self.hist = {"loss": [], "val_loss": [], "acc": [], "val_acc": []}

    def callback(self):
        import tensorflow as tf
        feed = self

        class CB(tf.keras.callbacks.Callback):
            def on_epoch_begin(self, epoch, logs=None):
                feed.cur_epoch = epoch

            def on_train_batch_end(self, batch, logs=None):
                feed.batch_end(self.model, batch, (self.params or {}).get("steps"), logs or {})

            def on_epoch_end(self, epoch, logs=None):
                feed.epoch_end(self.model, epoch, logs or {})
        return CB()

    # Inside each lesson (owner, Dec 18: "the screen literally what the job is doing"): practice batch counter, running
    # score and, every ~15 s, the crop wall re-read by the model as it is right now. Called from the training loop itself,
    # so a hung training still goes quiet for the stall watch (nothing is drawn from a timer).
    cur_epoch, _t_last, _t_wall, _t_prac = 0, 0.0, 0.0, 0.0
    PRACTICE_N, PRACTICE_EVERY = 36, 0.5

    def practice(self, model, now):
        """Practice wall (owner, Dec 18): a fresh handful of the practice examples, each with what the model as it is
        right now reads for it, redrawn every ~0.5 s. Read with training=False: weights and batch statistics untouched."""
        if self.pool is None or now - self._t_prac < self.PRACTICE_EVERY:
            return
        px, py = self.pool
        if px is None or not len(px):
            return
        self._t_prac = now
        idx = np.sort(self._rng.choice(len(px), size=min(self.PRACTICE_N, len(px)), replace=False))
        xb = np.asarray(px[idx], np.float32)
        if xb.ndim == 3:
            xb = xb[..., None]
        p = np.asarray(model(xb, training=False)).argmax(-1)
        yb = np.asarray(py)[idx]
        ok = [bool(a == b) for a, b in zip(p, yb)]
        image("practice.ppm", wall(xb[..., 0], ok, cols=9, scale=3, reads=p, truth=yb))
        self._prac_cap = (f"practice examples the model is learning from, read by it right now: {sum(ok)}/{len(ok)} right "
                          f"(number under each = its read; red = wrong, read/true)")

    def batch_end(self, model, batch, steps, logs):
        import time
        if not on():
            return
        now = time.time()
        if now - self._t_last < (0.5 if self.pool is not None else 2.0):
            return
        self._t_last = now
        self.practice(model, now)
        e = self.cur_epoch
        frac = (batch + 1) / steps if steps else None
        stats = [("Study Pass", f"{e + 1}" + (f" of up to {self.epochs}" if self.epochs else ""), "#e6edf3"),
                 ("Practice batch", f"{batch + 1}" + (f" of {steps}" if steps else ""), "#a78bfa")]
        acc = logs.get("acc", logs.get("accuracy"))
        if acc is not None:
            stats.append(("Practice score (this lesson)", f"{100 * float(acc):.2f}%", "#60a5fa"))
        if logs.get("loss") is not None:
            stats.append(("Practice mistake level", f"{float(logs['loss']):.4f}", "#f59e0b"))
        panels = [(f, c) for f, c in getattr(self, "_panels", [])]
        if self.x is not None and len(self.x) and now - self._t_wall > 15:
            self._t_wall = now
            p = model.predict(self.x, verbose=0).argmax(-1)
            ok = [bool(a == b) for a, b in zip(p, self.y)]
            image("crops.ppm", wall(self.x[..., 0] if self.x.ndim == 4 else self.x, ok, reads=p, truth=self.y))
            self._wall_cap = f"real Digit Crops read by the model right now: {sum(ok)}/{len(ok)} right (red = wrong)"
        if getattr(self, "_wall_cap", None):
            panels = [p for p in panels if p[0] != "crops.ppm"] + [("crops.ppm", self._wall_cap)]
        if getattr(self, "_prac_cap", None):
            panels = [("practice.ppm", self._prac_cap)] + [p for p in panels if p[0] != "practice.ppm"]
        prog = None
        if self.epochs and frac is not None:
            prog = f"{min(1.0, (e + frac) / self.epochs):.3f}"
        curves = [("mistake level, practice", "#3b82f6", self.hist["loss"])]
        if self.hist["val_loss"]:
            curves.append(("mistake level, quiz", "#f59e0b", self.hist["val_loss"]))
        if self.hist["val_acc"]:
            curves.append(("quiz score", "#22c55e", self.hist["val_acc"]))
        curves = [c for c in curves if c[2]]   # nothing to draw before the first lesson ends
        update(curves=curves, epoch=e, epochs=self.epochs or "", title=self.title,
               step=f"{self.step}: lesson {e + 1}" + (f", batch {batch + 1} of {steps}" if steps else ""),
               progress=prog, stats=stats + list(self.extra()), panels=panels,
               focus="panels" if getattr(self, "_prac_cap", None) else "")

    def epoch_end(self, model, epoch, logs):
        if not on():
            return
        for k in self.hist:
            v = logs.get(k, logs.get(k.replace("acc", "accuracy")))
            if v is not None:
                self.hist[k].append(float(v))
        panels = []
        losses = [(self.hist["loss"], BLUE)] + ([(self.hist["val_loss"], ORANGE)] if self.hist["val_loss"] else [])
        image("curve_loss.ppm", chart(losses, max_x=self.epochs)); panels.append(("curve_loss.ppm", "mistake level (lower is better; blue = practice, orange = quiz)"))
        if self.hist["val_acc"]:
            image("curve_acc.ppm", chart([(self.hist["acc"], BLUE), (self.hist["val_acc"], GREEN)], max_x=self.epochs))
            panels.append(("curve_acc.ppm", "score (blue = practice, green = quiz)"))
        stats = [("Study Pass", f"{epoch + 1}" + (f" of up to {self.epochs}" if self.epochs else ""), "#e6edf3")]
        if self.hist["val_acc"]:
            stats.append(("Quiz score", f"{100 * self.hist['val_acc'][-1]:.2f}%", "#22c55e"))
        if self.hist["val_loss"]:
            stats.append(("Mistake level", f"{self.hist['val_loss'][-1]:.4f}", "#f59e0b"))
        if self.x is not None and len(self.x):
            p = model.predict(self.x, verbose=0).argmax(-1)
            ok = [bool(a == b) for a, b in zip(p, self.y)]
            image("crops.ppm", wall(self.x[..., 0] if self.x.ndim == 4 else self.x, ok, reads=p, truth=self.y))
            panels.append(("crops.ppm", f"real Digit Crops: {sum(ok)}/{len(ok)} read right (red = wrong)"))
        curves = [("mistake level, practice", "#3b82f6", self.hist["loss"])]
        if self.hist["val_loss"]:
            curves.append(("mistake level, quiz", "#f59e0b", self.hist["val_loss"]))
        if self.hist["val_acc"]:
            curves.append(("quiz score", "#22c55e", self.hist["val_acc"]))
        self._panels = [p for p in panels if p[0] != "crops.ppm"]
        if self.x is not None and len(self.x):
            self._wall_cap = panels[-1][1]
        update(curves=curves, epoch=epoch + 1, epochs=self.epochs or "", title=self.title, step=f"{self.step}: lesson {epoch + 1}",
               progress=f"{(epoch + 1) / self.epochs:.3f}" if self.epochs else None,
               stats=stats + list(self.extra()),
               panels=([("practice.ppm", self._prac_cap)] if getattr(self, "_prac_cap", None) else []) + panels + list(self.extra_panels(model)),
               focus="panels" if getattr(self, "_prac_cap", None) else "")


# Each Python stage starts on the job kind's own stall limit (a stage before it may have set a shorter one).
if _DIR is not None:
    try:
        stall_limit(1800)
    except OSError:
        pass
