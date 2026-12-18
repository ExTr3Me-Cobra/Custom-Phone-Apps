#!/usr/bin/env python3
"""Hard check (owner, Dec 17): nothing trains or is examined on a Digit Crop / Character Crop the owner has not marked green.

  python3 -I training/review_guard.py        exit 1 + list when any crop lacks a valid approval

An approval = a row in <folder>/owner_reviewed.csv (file, sha256 of the PNG, tracking, mark key) AND a green mark under that key in
training/owner_review/marks/<tracking>.json (the owner's marks as downloaded from the review page). A crop that was changed after the
approval has another sha256 and counts as unreviewed. Both files are written only by tools/review_marks.py from the review page's marks.
Called by train_digits.py, cv_digits.py and the Review Guard workflow. Never loosen it; ask the owner.
"""
import csv, hashlib, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
FOLDERS = ('real_crops', 'real_damaged_test', 'ups_crops')


def sha(path):
    return hashlib.sha256(open(path, 'rb').read()).hexdigest()


def problems():
    bad, marks = [], {}

    def green(t, key):
        if t not in marks:
            p = os.path.join(HERE, 'owner_review', 'marks', t + '.json')
            marks[t] = json.load(open(p)).get('m', {}) if os.path.exists(p) else {}
        return marks[t].get(key) == 'g'

    for folder in FOLDERS:
        d = os.path.join(HERE, folder)
        if not os.path.isdir(d):
            continue
        ok = {}
        p = os.path.join(d, 'owner_reviewed.csv')
        if os.path.exists(p):
            ok = {r['file']: r for r in csv.DictReader(open(p))}
        files = {f for f in os.listdir(d) if f.endswith('.png')}
        files |= {r['file'] for r in csv.DictReader(open(os.path.join(d, 'labels.csv')))}
        for f in sorted(files):
            r = ok.get(f)
            fp = os.path.join(d, f)
            if not os.path.exists(fp):
                bad.append((folder, f, 'row without a file'))
            elif r is None:
                bad.append((folder, f, 'not reviewed by the owner'))
            elif r['sha256'] != sha(fp):
                bad.append((folder, f, 'changed after the owner reviewed it'))
            elif not green(r['tracking'], r['key']):
                bad.append((folder, f, 'no green mark in the owner\'s marks'))
    return bad


def _live(bad):
    """Runner dashboard only (display, never changes the verdict): which folders were checked, a sample of the
    Digit Crops it checked framed green (approved) or red (not), and the count."""
    if not os.environ.get('LR_OUT'):
        return
    try:
        if HERE not in sys.path:
            sys.path.append(HERE)   # python -I leaves the script's folder off the path
        import livefeed
        import numpy as np
        from PIL import Image
        badset = {(b[0], b[1]) for b in bad}
        items = []
        for folder in FOLDERS:
            d = os.path.join(HERE, folder)
            if os.path.isdir(d):
                items += [(folder, f) for f in sorted(os.listdir(d)) if f.endswith('.png')]
        rng = np.random.default_rng(3)
        pick = [items[i] for i in sorted(rng.choice(len(items), size=min(120, len(items)), replace=False))] if items else []
        pick = [b[:2] for b in bad[:24] if os.path.exists(os.path.join(HERE, b[0], b[1]))] + [p for p in pick if p not in badset][:120 - min(24, len(bad))]
        crops = [np.asarray(Image.open(os.path.join(HERE, fo, f)).convert('L').resize((32, 32))) for fo, f in pick]
        panels = []
        if crops:
            livefeed.image('guard.ppm', livefeed.wall(np.stack(crops), [(fo, f) not in badset for fo, f in pick], cols=15, scale=2))
            panels = [('guard.ppm', 'Digit Crops checked against the owner\'s marks (green = owner-approved, red = not: stops training)')]
        livefeed.show(title='Review Guard: only owner-approved Digit Crops may train',
                      step=('%d Digit Crops without the owner\'s approval: training stops' % len(bad)) if bad else
                           'every Digit Crop is owner-approved: training may start',
                      panels=panels, stats=[('Digit Crops checked', '%d' % len(items), '#e6edf3'),
                                            ('Not approved', '%d' % len(bad), '#ef4444' if bad else '#22c55e')])
    except Exception:
        pass


def check():
    bad = problems()
    _live(bad)
    if bad:
        print('REVIEW GUARD: %d crops without the owner\'s approval; nothing may train. First ones:' % len(bad))
        for b in bad[:20]:
            print('  %s/%s: %s' % b)
        sys.exit(1)
    print('review guard: every crop is owner-approved')


if __name__ == '__main__':
    check()
