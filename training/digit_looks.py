#!/usr/bin/env python3
"""Digit Looks: what clean print of each digit looks like, for the app's picture-based damaged-digit check
(TrainingCrops.save: a Digit Crop that looks like none of them is "odd-looking"; three troubled or odd-looking
positions = the number line is kept whole).
  python3 -I training/digit_looks.py [--check]
Built from the owner-approved Digit Crops of TRAINING packages only (never photo-exam or final-exam packages):
per digit 8 looks (a mean and 7 refined far-out groups), each 32x32, mean removed, length 1, stored as int8
(app/src/main/assets/digit_looks.bin: 10 x 8 x 1024 bytes). Score of a crop = its best match (cosine) among the looks
of its digit. --check prints how many Digit Crops fall under the app's limit (0.75) per set.
Needs numpy + Pillow (the training venv)."""
import glob, os, sys, zlib
import numpy as np
from PIL import Image
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIMIT = 0.75; LOOKS = 8
def load(f): return 1 - np.asarray(Image.open(f).convert('L'), dtype=np.float32) / 255
def norm(a):
    a = a - a.mean(); n = np.linalg.norm(a); return a / n if n > 0 else a
def items(d):
    out = []
    for f in sorted(glob.glob(os.path.join(ROOT, 'training', d, '*.png'))):
        b = os.path.basename(f)[:-4].split('_')
        if b[-1].isdigit(): out.append((f, b[0], int(b[-1])))
    return out
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from exam_split import is_exam, is_final   # is_exam holds the final-exam packages too (fair-test audit, Dec 23: the own rule here did not)
def main():
    final = set(l.strip() for l in open(os.path.join(ROOT, 'training', 'final_exam.txt')) if l.strip() and not l.startswith('#'))
    real = [x for x in items('real_crops') if x[1] not in final]
    train = [x for x in real if not is_exam(x[1])]
    protos = []
    for d in range(10):
        X = np.stack([norm(load(f)).ravel() for f, _, dd in train if dd == d])
        P = [norm(X.mean(0))]
        for _ in range(LOOKS - 1):
            s = np.max(X @ np.stack(P).T, axis=1); P.append(X[np.argmin(s)])
            A = np.argmax(X @ np.stack(P).T, axis=1); P = [norm(X[A == i].mean(0)) if (A == i).any() else P[i] for i in range(len(P))]
        protos.append(np.stack(P))
    q = np.stack([np.round(p / np.abs(p).max(axis=1, keepdims=True) * 127).astype(np.int8) for p in protos])
    out = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'digit_looks.bin')
    open(out, 'wb').write(q.tobytes())
    print('wrote %s: %d bytes from %d Digit Crops of training packages' % (os.path.relpath(out, ROOT), q.size, len(train)))
    if '--check' in sys.argv:
        Q = q.astype(np.float32); Q /= np.linalg.norm(Q, axis=2, keepdims=True)
        def score(f, d): return float(np.max(Q[d] @ norm(load(f)).ravel()))
        for name, S in (('training packages', train), ('photo-exam packages', [x for x in real if is_exam(x[1]) and not is_final(x[1])]), ('damaged exam', items('real_damaged_test'))):
            by = {}
            for f, t, d in S: by.setdefault(t, []).append(score(f, d) < LIMIT)
            n = sum(len(v) for v in by.values()); odd = sum(sum(v) for v in by.values())
            print('%-20s %5d Digit Crops, odd-looking %3d; labels %3d, with >= 3 odd-looking: %d' % (name, n, odd, len(by), sum(1 for v in by.values() if sum(v) >= 3)))
if __name__ == '__main__': main()
