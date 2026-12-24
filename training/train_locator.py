"""Digit Locator Model: a 48 x W strip of the number line -> per 2-px column: digit-centre mark, group-gap mark,
digit top edge, digit bottom edge (fractions of the strip height). Fully convolutional, so any strip width runs.
Usage: python3 train_locator.py <datasets dir> <out dir> [epochs] [seed]"""
import os
import sys

import numpy as np
import tensorflow as tf
from tensorflow import keras

import common

H = 48


def build():
    L = keras.layers
    return keras.Sequential([
        keras.Input((H, None, 1)),
        L.Conv2D(12, 3, strides=2, padding="same", activation="relu"),   # 24 x W/2
        L.Conv2D(16, 3, padding="same", activation="relu"),
        L.MaxPooling2D((2, 1)),                                           # 12
        L.Conv2D(24, 3, padding="same", activation="relu"),
        L.Conv2D(24, 3, padding="same", activation="relu"),
        L.MaxPooling2D((2, 1)),                                           # 6
        L.Conv2D(32, 3, padding="same", activation="relu"),
        L.Conv2D(32, 3, padding="same", activation="relu"),
        L.MaxPooling2D((2, 1)),                                           # 3
        L.Conv2D(40, 3, padding="same", activation="relu"),
        L.Conv2D(40, 3, padding="same", activation="relu"),
        L.Conv2D(40, 3, padding="same", activation="relu"),
        L.Conv2D(4, 3, padding="same", activation="sigmoid"),
    ])


def loss(y, p):
    p = tf.reduce_mean(p, axis=1)                      # rows -> one value per column
    p = tf.clip_by_value(p, 1e-6, 1 - 1e-6)
    marks_y, marks_p = y[..., :2], p[..., :2]
    bce = -(2.0 * marks_y * tf.math.log(marks_p) + (1 - marks_y) * tf.math.log(1 - marks_p))
    edge_y, edge_p = y[..., 2:], p[..., 2:]
    taught = tf.cast(edge_y > 0, tf.float32)           # edges are taught only near a digit
    edges = tf.reduce_sum(taught * tf.abs(edge_y - edge_p)) / (tf.reduce_sum(taught) + 1.0)
    return tf.reduce_mean(bce) + 4.0 * edges


def main():
    data, out = sys.argv[1], sys.argv[2]
    epochs = int(sys.argv[3]) if len(sys.argv) > 3 else 12
    seed = int(sys.argv[4]) if len(sys.argv) > 4 else 1    # Dec 24: two unseeded runs differed by 14 exam digits
    keras.utils.set_random_seed(seed)
    _, x, y = common.load_parts(data, "locator_train")
    _, xv, yv = common.load_parts(data, "locator_val")
    extra = [p for p in sorted(os.listdir(data)) if p.startswith("locator_real") and p.endswith(".lrd")]
    for p in extra:                                    # real strips (kept out of the public repo), repeated to count
        _, xr, yr = common.load_lrd(os.path.join(data, p))
        rep = max(1, len(x) // (4 * max(1, len(xr))))
        x = np.concatenate([x] + [xr] * rep); y = np.concatenate([y] + [yr] * rep)
        print(f"{p}: {len(xr)} real strips x {rep}")
    prep = lambda a, b: (tf.cast(a, tf.float32)[..., None] / 255.0 if a.shape[-1] != 1 else tf.cast(a, tf.float32) / 255.0, tf.cast(b, tf.float32) / 255.0)
    ds = tf.data.Dataset.from_tensor_slices((x, y)).shuffle(4096, seed=seed).batch(32).map(prep).prefetch(2)
    dv = tf.data.Dataset.from_tensor_slices((xv, yv)).batch(32).map(prep)
    model = build()
    steps = epochs * (len(x) // 32 + 1)
    model.compile(keras.optimizers.Adam(keras.optimizers.schedules.CosineDecay(2e-3, steps)), loss=loss)
    model.fit(ds, validation_data=dv, epochs=epochs, verbose=2)
    os.makedirs(out, exist_ok=True)
    common.export_lrw(model, os.path.join(out, "digit_locator.lrw"), meta={"kind": "locator", "h": H})
    fixed = keras.Sequential([keras.Input((H, 1280, 1))] + model.layers)     # the phone's copy: DigitLocator.MAX_W wide
    print("tflite bytes", common.export_tflite(fixed, os.path.join(out, "digit_locator.tflite"), (H, 1280, 1)))
    model.save(os.path.join(out, "digit_locator.keras"))
    # Peak check on the validation strips: marked centres vs true ones.
    p = model.predict(xv[:500].astype(np.float32)[..., None] / 255.0 if xv.shape[-1] != 1 else xv[:500].astype(np.float32) / 255.0, verbose=0).mean(axis=1)[..., 0]
    t = yv[:500, :, 0].astype(np.float32) / 255.0
    hit = miss = extra_n = 0
    for pi, ti in zip(p, t):
        tp = [j for j in range(1, len(ti) - 1) if ti[j] > 0.9 and ti[j] >= ti[j - 1] and ti[j] > ti[j + 1]]
        pp = [j for j in range(1, len(pi) - 1) if pi[j] > 0.5 and pi[j] >= pi[j - 1] and pi[j] > pi[j + 1]]
        for j in tp:
            if any(abs(j - q) <= 2 for q in pp): hit += 1
            else: miss += 1
        extra_n += sum(1 for q in pp if not any(abs(j - q) <= 2 for j in tp))
    print(f"val peaks: hit {hit} miss {miss} extra {extra_n} ({100.0 * hit / max(1, hit + miss):.1f}%)")


if __name__ == "__main__":
    main()
