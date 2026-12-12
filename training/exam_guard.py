"""Exam guard (owner, Dec 12): the damaged-digit exam (training/real_damaged_test) is never trained on,
before or after the owner reviews it. Training stops with an error if any training folder holds an exam
label (same tracking number) or an exam image (same PNG bytes, whatever its name)."""
import csv
import hashlib
import os
import sys

_HERE = os.path.dirname(os.path.abspath(__file__))
EXAM = os.path.join(_HERE, "real_damaged_test")
# Owner Dec 12: exam Digit Crops too hard for the exam are retired here; still never trained on.
RETIRED = os.path.join(_HERE, "exam_retired")
TRAINING = (os.path.join(_HERE, "real_crops"), os.path.join(_HERE, "ups_crops"))


def _rows(folder):
    p = os.path.join(folder, "labels.csv")
    return list(csv.DictReader(open(p))) if os.path.exists(p) else []


def _sha(folder):
    out = {}
    for f in os.listdir(folder) if os.path.isdir(folder) else []:
        if f.endswith(".png"):
            out[hashlib.sha256(open(os.path.join(folder, f), "rb").read()).hexdigest()] = f
    return out


def problems(exam=EXAM, training=TRAINING):
    rows = _rows(exam)
    if not rows:
        return []
    labels = {r["tracking"] for r in rows if r.get("tracking")}
    images = _sha(exam)
    bad = []
    for folder in training:
        for r in _rows(folder):
            t = r.get("tracking", "")
            if t in labels:
                bad.append(f"{folder}/{r.get('file')}: exam label {t}")
        for h, f in _sha(folder).items():
            if h in images:
                bad.append(f"{folder}/{f}: same image as exam {images[h]}")
    return bad


def check(exam=EXAM, training=TRAINING):
    bad = problems(exam, training) + problems(RETIRED, training)
    if bad:
        sys.exit("EXAM GUARD: exam Digit Crops found in training data (never allowed):\n  " + "\n  ".join(bad[:50]))


if __name__ == "__main__":
    check()
    print("exam guard: training data holds no exam labels or images")
