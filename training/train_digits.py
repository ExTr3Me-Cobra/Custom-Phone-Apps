"""Damaged-digit classifier: 32x32 crop -> probabilities for 0-9. Small CNN (~170k params)."""
import argparse
import os

import numpy as np
import tensorflow as tf
from tensorflow import keras

import common
import exam_guard
import livefeed


def build():
    m = keras.Sequential([
        keras.Input((32, 32, 1)),
        keras.layers.Conv2D(16, 3, padding="same", activation="relu"),
        keras.layers.Conv2D(16, 3, padding="same", activation="relu"),
        keras.layers.MaxPooling2D(),
        keras.layers.Conv2D(32, 3, padding="same", activation="relu"),
        keras.layers.Conv2D(32, 3, padding="same", activation="relu"),
        keras.layers.MaxPooling2D(),
        keras.layers.Conv2D(64, 3, padding="same", activation="relu"),
        keras.layers.MaxPooling2D(),
        keras.layers.Flatten(),
        keras.layers.Dropout(0.3),
        keras.layers.Dense(128, activation="relu"),
        keras.layers.Dropout(0.3),
        keras.layers.Dense(10, activation="softmax"),
    ])
    return m


def load_extra(folder):
    """Crops exported from the app (Settings > Export crops): 32x32 PNGs, dark ink on light.
    Returns images, digits, trusted flags (USPS-confirmed numbers) and the label each came from."""
    import csv
    xs, ys, trusted, labels = [], [], [], []
    with open(os.path.join(folder, "labels.csv")) as f:
        for row in csv.DictReader(f):
            p = os.path.join(folder, row["file"])
            if not os.path.exists(p) or not row.get("digit", "").isdigit():
                continue
            png = tf.io.decode_png(tf.io.read_file(p), channels=1).numpy()
            xs.append(1.0 - png.astype(np.float32) / 255)
            ys.append(int(row["digit"]))
            trusted.append(row.get("trusted") == "1")
            labels.append(row.get("tracking") or row["file"].split("_")[0])
    return np.stack(xs), np.array(ys, np.int32), np.array(trusted), labels


def label_skew(crops):
    """One label's tilt in degrees, from all its crops together: the shear that makes the upright
    strokes sharpest (column ink most peaked). 0 unless clearly tilted (>= 3 degrees)."""
    best, best_score = 0.0, -1.0
    h, w = crops.shape[1], crops.shape[2]
    ys = np.arange(h) - h / 2
    for deg in np.arange(-8, 8.5, 1.0):
        t = np.tan(np.radians(deg))
        score = 0.0
        for c in crops:
            cols = np.zeros(w + 16)
            for y in range(h):
                sh = int(round(ys[y] * t)) + 8
                cols[sh:sh + w] += c[y, :, 0] if c.ndim == 3 else c[y]
            score += float((cols ** 2).sum())
        if score > best_score: best, best_score = deg, score
    return best if abs(best) >= 3 else 0.0


def scan_lines(x, labels, per_crop, rng):
    """The most common real damage, on the owner's real crops: dead print-head lines (paper-coloured,
    slightly soft vertical stripes, 1-2 at a time; mostly a third to a half of the digit wide, some
    1-3 px), aimed at the digit, drawn at the label's own tilt."""
    skew = {}
    for l in set(labels):
        idx = [i for i, m in enumerate(labels) if m == l]
        skew[l] = label_skew(x[idx[:26]])
    out = []
    h, w = x.shape[1], x.shape[2]
    for i in range(len(x)):
        t = np.tan(np.radians(skew[labels[i]]))
        for _ in range(per_crop):
            c = x[i].copy()
            # Aim at the digit itself: its inked columns.
            cols = np.where((x[i].reshape(h, w).max(0)) > 0.3)[0]
            lo, hi = (int(cols.min()), int(cols.max()) + 1) if len(cols) else (0, w)
            dw = max(1, hi - lo)
            # At most one thick band (a third to 40% of the digit: thicker ones erased the deciding stroke
            # in the blind eye test), plus thin lines.
            thick = rng.random() < 0.65
            for j in range(rng.integers(1, 3)):
                wd = int(round(dw * rng.uniform(0.3, 0.4))) if (thick and j == 0) else int(rng.integers(1, 4))
                x0 = rng.uniform(lo - wd / 2, hi - wd / 2)
                pure = rng.random() < 0.85
                for y in range(h):
                    cx = x0 + (y - h / 2) * t
                    for xx in range(int(cx) - 1, int(cx) + wd + 1):
                        if 0 <= xx < w:
                            inside = cx <= xx < cx + wd
                            # Dead dots print nothing: pure paper inside (a few lines keep a trace), soft edges.
                            c[y, xx] = c[y, xx] * ((0.0 if pure else 0.15) if inside else 0.6)
            out.append(c)
    return np.stack(out) if out else x[:0]


def shipper(tracking):
    """The shipper behind a USPS number: its Mailer ID (IMpb: channel 2 + service 3, then 9 digits
    if they start with 9, else 6). Same shipper means the same printer, font and layout."""
    t = "".join(c for c in tracking if c.isdigit())
    if len(t) >= 20 and t[:2] in ("92", "93", "94", "95"):
        return t[5:14] if t[5] == "9" else t[5:11]
    return t[:11]


# A shipper's crops together count like at most this many labels, so one shipper scanned over and
# over can't dominate the real data (its extra labels still help, at a lower weight each).
LABELS_PER_SHIPPER = 5


def shipper_weights(labels):
    """Per crop: min(1, LABELS_PER_SHIPPER / labels from the same shipper)."""
    from collections import defaultdict
    per = defaultdict(set)
    for l in labels:
        per[shipper(l)].add(l)
    return np.array([min(1.0, LABELS_PER_SHIPPER / len(per[shipper(l)])) for l in labels], np.float32)


def split_by_label(labels, fraction=0.2):
    """Hold out whole labels (never crops of one label on both sides), deterministically."""
    import zlib
    return np.array([zlib.crc32(l.encode()) % 100 < fraction * 100 for l in labels])


def tflite_accuracy(path, x, y, w=None):
    """Accuracy, weighted by [w] if given (each shipper counts about equally)."""
    if not os.path.exists(path) or len(y) == 0:
        return None
    p = common.tflite_run(path, x)
    ok = (p.argmax(1) == y).astype(np.float32)
    return float(ok.mean() if w is None else (ok * w).sum() / w.sum())


def main():
    exam_guard.check()  # owner: exam Digit Crops are never trained on
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--epochs", type=int, default=12)
    ap.add_argument("--extra", help="folder of real crops exported from the app (labels.csv + PNGs)")
    ap.add_argument("--damaged-test", help="folder of real damaged digits (labels.csv + PNGs): test only, never trained on")
    ap.add_argument("--force", action="store_true", help="replace the model even if it's worse on the held-out real crops")
    ap.add_argument("--export-only", action="store_true", help="re-export the saved Keras model without training")
    a = ap.parse_args()
    import review_guard  # hard check (owner, Dec 17): only owner-approved crops may train
    review_guard.check()
    tf.keras.utils.set_random_seed(1)
    _, xt, yt = common.load_lrd(os.path.join(a.data, "digits_train.lrd"))
    _, xv, yv = common.load_lrd(os.path.join(a.data, "digits_val.lrd"))
    xt = xt.astype(np.float32) / 255; xv = xv.astype(np.float32) / 255
    yt = yt[:, 0].astype(np.int32); yv = yv[:, 0].astype(np.int32)
    real_test = None
    weights = None
    damaged_test = None
    test_labels = set()
    if a.damaged_test and os.path.exists(os.path.join(a.damaged_test, "labels.csv")):
        xd, yd, _, ld = load_extra(a.damaged_test)
        damaged_test = (xd, yd, None)
        test_labels = set(ld)
        print(f"real damaged test digits: {len(yd)} from {len(test_labels)} labels (never trained on)")
    xe = ye = None
    if a.extra:
        xe, ye, te, le = load_extra(a.extra)
        # The damaged test's labels stay out of training entirely.
        # Held-out photo-exam packages never train either (owner, Dec 19): the model tested is the model shipped.
        from exam_split import is_exam
        keep = np.array([l not in test_labels and not is_exam(l) for l in le])
        xe, ye, te, le = xe[keep], ye[keep], te[keep], [l for l, k in zip(le, keep) if k]
        hold = split_by_label(le)
        sw = shipper_weights(le)
        real_test = (xe[hold], ye[hold], sw[hold])
        tr = ~hold
        # Trusted crops (USPS-confirmed, or labeled by an intact barcode) count 3x, the rest once,
        # so a wrongly confirmed label can't outweigh the synthetic data; and each shipper's
        # crops together count like at most LABELS_PER_SHIPPER labels.
        w_real = sw[tr] * np.where(te[tr], 3.0, 1.0)
        # Near-destroyed synthetic digits teach guessing from noise: drop the ones with almost no ink left
        # (under 15% of their digit's median ink).
        ink = xt.reshape(len(xt), -1).sum(1)
        med = np.array([np.median(ink[yt == d]) for d in range(10)])
        keep_syn = ink >= 0.15 * med[yt]
        print(f"synthetic digits: dropped {int((~keep_syn).sum())} near-destroyed of {len(yt)}")
        xt, yt = xt[keep_syn], yt[keep_syn]
        # Dead print-head lines on the owner's real crops (training labels only; held-out labels untouched).
        rng = np.random.default_rng(7)
        tr_labels = [l for l, k in zip(le, tr) if k]
        # Off (0 copies): both tries read fewer real damaged digits (92.4%, 87.0% vs 94.6%). Clean bands
        # don't look like camera-blurred dead lines. Raise SCAN_COPIES only with a more realistic version.
        SCAN_COPIES = 0
        if SCAN_COPIES:
            xs = scan_lines(xe[tr], tr_labels, SCAN_COPIES, rng)
        else:   # off: no scan-line work, empty arrays keep the shapes below
            xs = np.zeros((0,) + xe.shape[1:], xe.dtype)
        ys = np.repeat(ye[tr], SCAN_COPIES)
        print(f"scan-line copies of real crops: {len(ys)}")
        xt = np.concatenate([xt, xe[tr], xs]); yt = np.concatenate([yt, ye[tr], ys])
        weights = np.concatenate([np.ones(int(keep_syn.sum()), np.float32), w_real, np.repeat(w_real, SCAN_COPIES) * 0.5])
        print(f"real crops: {len(ye)} ({int(te.sum())} trusted) from {len({shipper(l) for l in le})} shippers, "
              f"{int(tr.sum())} for training, {int(hold.sum())} held out (whole labels)")
        # Real crops with real-world damage (from :mltools:datasets), minus held-out and test labels.
        dmg = os.path.join(a.data, "digits_realdmg.lrd")
        if os.path.exists(dmg):
            _, xr, yr = common.load_lrd(dmg)
            tracks = open(os.path.join(a.data, "digits_realdmg.tracking.txt")).read().split("\n")
            held = {l for l, h in zip(le, hold) if h}
            ok = np.array([t not in held and t not in test_labels for t in tracks[:len(yr)]])
            xr = xr[ok].astype(np.float32) / 255; yr = yr[ok][:, 0].astype(np.int32)
            xt = np.concatenate([xt, xr]); yt = np.concatenate([yt, yr])
            weights = np.concatenate([weights, np.full(len(yr), 0.5, np.float32)])
            print(f"real crops with real-world damage: {len(yr)} for training (weight 0.5 each)")
    m = build()
    m.compile(optimizer=keras.optimizers.Adam(2e-3), loss="sparse_categorical_crossentropy", metrics=["accuracy"])
    live = None
    if livefeed.on():   # PC runner dashboard: curves + a wall of real crops with the model's reads
        live = livefeed.EpochFeed("Teaching The Digit Reader Model", x=None if xe is None else xe[:96],
                                  y=None if ye is None else ye[:96], epochs=a.epochs, step="Training",
                                  pool=(xt, yt))
    if a.export_only:
        m = keras.models.load_model(common.keras_path(a.out, "digit_classifier"), compile=False)
        m.compile(optimizer="adam", loss="sparse_categorical_crossentropy", metrics=["accuracy"])
    else:
        m.fit(xt, yt, sample_weight=weights, validation_data=(xv, yv), epochs=a.epochs, batch_size=128, verbose=2,
              callbacks=[keras.callbacks.ReduceLROnPlateau(patience=2, factor=0.5), keras.callbacks.EarlyStopping(patience=4, restore_best_weights=True)]
              + ([live.callback()] if live else []))
    loss, acc = m.evaluate(xv, yv, verbose=0)
    # Calibration: mean probability assigned to the true digit.
    p = m.predict(xv, verbose=0)
    true_p = float(np.mean(p[np.arange(len(yv)), yv]))
    os.makedirs(a.out, exist_ok=True)
    # The new model must not be worse than the current one: on the held-out real crops (clean),
    # and on the real damaged digits (never trained on).
    old_path = os.path.join(a.out, "digit_classifier.tflite")
    if (real_test is not None and len(real_test[1]) > 0) or damaged_test is not None:
        tmp = os.path.join(a.out, "digit_classifier.candidate.tflite")
        common.export_tflite(m, tmp, (32, 32, 1))
        reject = None
        if real_test is not None and len(real_test[1]) > 0:
            new_acc = tflite_accuracy(tmp, *real_test)
            old_acc = tflite_accuracy(old_path, *real_test)
            print(f"held-out real crops: new model {new_acc:.3f}, current model {old_acc if old_acc is None else round(old_acc, 3)}")
            # The curated real crops were checked with the current model (a crop is kept only where it
            # reads as its label), so it scores near 100% on them by construction: a new model may
            # trail it by up to 2 points.
            if old_acc is not None and new_acc < old_acc - 0.02:
                reject = "worse on your clean real crops"
        if damaged_test is not None:
            new_d = tflite_accuracy(tmp, *damaged_test)
            old_d = tflite_accuracy(old_path, *damaged_test)
            print(f"real damaged digits: new model {new_d:.3f}, current model {old_d if old_d is None else round(old_d, 3)}")
            if old_d is not None and new_d < old_d:
                reject = reject or "reads fewer real damaged digits"
        # Kept, not deleted: rejected candidates are uploaded as CI artifacts for later comparison.
        os.makedirs("build/candidates", exist_ok=True)
        os.replace(tmp, os.path.join("build/candidates", "digit_classifier.candidate.tflite"))
        if reject and not a.force:
            print(f"New model {reject}; keeping the current model (use --force to override).")
            return
    if not a.export_only:
        common.save_keras(m, a.out, "digit_classifier")
    tfl = os.path.join(a.out, "digit_classifier.tflite")
    size = common.export_tflite(m, tfl, (32, 32, 1))
    common.export_lrw(m, os.path.join(a.out, "digit_classifier.lrw"), meta={"classes": 10})
    if a.extra:   # the file the photo tests read: the same model (training/model_split_check.py)
        common.export_lrw(m, os.path.join(a.out, "digit_classifier_exam.lrw"), meta={"classes": 10})
    common.write_testvec(os.path.join(a.out, "digit_classifier.testvec.json"), tfl, xv[:3])
    common.save_metrics(a.out, "digit_classifier", {"exam_packages_excluded": bool(a.extra), "val_accuracy": round(float(acc), 4), "val_loss": round(float(loss), 4),
                                                   "mean_p_true": round(true_p, 4), "tflite_bytes": size, "params": int(m.count_params())})
    print(f"digit_classifier: val acc {acc:.4f}, {size / 1024:.0f} KiB")


if __name__ == "__main__":
    main()
