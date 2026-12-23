#!/usr/bin/env python3
"""Fits the Sureness Double-Check Model (core/fusion/Sureness.kt) on SurenessDataTest rows.

Usage: python3 -I training/fit_sureness.py sureness-data.csv [more.csv ...]

A small logistic model: P(top answer right | scan-level signals). Rows are scans that did not
decode in full (UPS stops are left out). Judged leave-one-package-out (every scan of a package is
held out together, so burst seeds of the same photo never leak), with the app's rule applied: the
checked percentage is min(ranking's share, model). Reports, for the ranking's share vs the checked
percentage: log-loss, Brier score, calibration by bins, confident-wrong (>= 90%) count, and right
answers pushed below 90% (what the check costs). The exam photos are reported on their own too.
Prints the Kotlin weights for Sureness.W, fitted on the training packages' rows only (owner, Dec 19: test
packages never train anything); the exam rows are reported with exactly those weights.
"""
import csv
import math
import sys

import os
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from exam_split import is_final

NAMES = ["share", "log_margin", "min_digit", "mean_log_digit", "weak_digits", "disagree", "ocr_only",
         "barcode_disagree", "digit_disagree", "checkpoint_agree", "quick", "dead_crossed", "checksum_filled"]
SURE = 0.90


def load(paths):
    rows = []
    for p in paths:
        with open(p, newline="") as f:
            for r in csv.DictReader(f):
                if r["how"] == "ups-stop":
                    continue
                if r.get("set") == "final" or is_final(r["truth"]):   # final-exam packages: in no fit and no everyday report
                    continue
                rows.append(r)
    X = np.array([[float(r[n]) for n in NAMES] for r in rows])
    y = np.array([int(r["right"]) for r in rows])
    groups = np.array([r["truth"] for r in rows])
    exam = np.array([r["set"] == "exam" for r in rows])
    return rows, X, y, groups, exam


def fit(X, y, lam, iters=300):
    """L2 logistic regression (bias not penalised) by Newton's method on standardised features."""
    mu = X.mean(0); sd = X.std(0); sd[sd < 1e-9] = 1.0
    Z = np.hstack([np.ones((len(X), 1)), (X - mu) / sd])
    w = np.zeros(Z.shape[1])
    pen = np.full(Z.shape[1], lam); pen[0] = 0.0
    for _ in range(iters):
        p = 1 / (1 + np.exp(-np.clip(Z @ w, -30, 30)))
        g = Z.T @ (p - y) + pen * w
        H = (Z.T * (p * (1 - p))) @ Z + np.diag(pen + 1e-9)
        step = np.linalg.solve(H, g)
        w -= step
        if np.abs(step).max() < 1e-8:
            break
    # Fold the standardisation into raw-feature weights (what Sureness.kt uses).
    raw = np.empty_like(w)
    raw[1:] = w[1:] / sd
    raw[0] = w[0] - np.sum(w[1:] * mu / sd)
    return raw


def predict(w, X):
    return 1 / (1 + np.exp(-np.clip(w[0] + X @ w[1:], -30, 30)))


def lopo(X, y, groups, lam):
    out = np.zeros(len(y))
    for g in np.unique(groups):
        m = groups == g
        if y[~m].min() == y[~m].max():
            out[m] = y[~m].mean(); continue
        out[m] = predict(fit(X[~m], y[~m], lam), X[m])
    return out


def scores(p, y):
    p = np.clip(p, 1e-6, 1 - 1e-6)
    ll = -np.mean(y * np.log(p) + (1 - y) * np.log(1 - p))
    brier = np.mean((p - y) ** 2)
    sure_wrong = int(np.sum((p >= SURE) & (y == 0)))
    right_low = int(np.sum((p < SURE) & (y == 1)))
    return ll, brier, sure_wrong, right_low


def bins(p, y, edges=(0, .5, .8, .9, .97, 1.0001)):
    out = []
    for a, b in zip(edges, edges[1:]):
        m = (p >= a) & (p < b)
        if m.any():
            out.append(f"{a:.2f}-{min(b, 1):.2f}: {int(m.sum())} scans, said {p[m].mean() * 100:.0f}%, right {y[m].mean() * 100:.0f}%")
    return out


def report(title, share, checked, y):
    print(f"\n{title} ({len(y)} scans, {int((y == 0).sum())} wrong)")
    for name, p in (("ranking's share", share), ("checked (min of share, model)", checked)):
        ll, br, sw, rl = scores(p, y)
        print(f"  {name}: log-loss {ll:.3f}, Brier {br:.3f}, wrong at >= 90%: {sw}, right but below 90%: {rl}")
        for line in bins(p, y):
            print("    " + line)


def main():
    rows, X, y, groups, exam = load(sys.argv[1:])
    if len(y) < 10 or y.min() == y.max():
        sys.exit(f"not enough rows to fit ({len(y)} scans, {int((y == 0).sum())} wrong)")
    share = X[:, 0]
    best = None
    tr0 = ~exam   # lambda is chosen on the training packages only (the exam packages pick nothing)
    for lam in (0.3, 1.0, 3.0, 10.0, 30.0):
        p = np.minimum(share[tr0], lopo(X[tr0], y[tr0], groups[tr0], lam))
        ll = scores(p, y[tr0])[0]
        print(f"lambda {lam}: held-out log-loss on the training packages {ll:.3f}")
        if best is None or ll < best[0]:
            best = (ll, lam)
    _, lam = best
    checked = np.minimum(share, lopo(X, y, groups, lam))
    print(f"chosen lambda {lam} ({len(np.unique(groups))} packages)")
    report("All photos, each package held out", share, checked, y)
    if exam.any():
        report("Exam photos only, each package held out", share[exam], checked[exam], y[exam])
    # Owner, Dec 19: test packages never train anything. The weights that ship are fitted on the training packages only;
    # the exam scans are then a true held-out check of exactly those weights.
    tr = ~exam
    if tr.sum() < 10 or y[tr].min() == y[tr].max():
        sys.exit(f"not enough training-package rows to fit ({int(tr.sum())} scans)")
    w = fit(X[tr], y[tr], lam)
    if exam.any():
        report("Exam photos, read with the weights below (fitted without them)", share[exam], np.minimum(share[exam], predict(w, X[exam])), y[exam])
    print(f"\nWeights fitted on the {int(tr.sum())} scans of training packages (bias, then " + ", ".join(NAMES) + "):")
    print("Sureness.W = doubleArrayOf(" + ", ".join(f"{v:.5f}" for v in w) + ")")
    wrong = [(r["photo"], r["seed"], float(r["share"]), c) for r, c, yy in zip(rows, checked, y) if yy == 0]
    print("\nWrong top answers (photo, seed, share -> checked):")
    for p, s, sh, c in sorted(wrong, key=lambda t: -t[2]):
        print(f"  {p} seed {s}: {sh * 100:.0f}% -> {c * 100:.0f}%")


if __name__ == "__main__":
    main()
