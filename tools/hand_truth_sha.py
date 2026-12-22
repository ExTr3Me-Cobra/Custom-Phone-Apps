#!/usr/bin/env python3
"""Photo content hashes for the Layout Tool's hand truth (training/layout_hand_truth_sha.txt).

  python3 -I tools/hand_truth_sha.py [--photos <private repo>] [--check]

On the PC runner the photos are named by card id, so training/layout_hand_truth.txt and training/layout_bad_truth.txt (keyed
by the photo's own name) would not be found there. This writes `name | sha256 of the photo file` for every photo named in
those two files; LayoutToolTest then finds a photo's own name by its content. Run it after every change to either file
(tools/hand_truth_sheets.py --write); --check exits 1 when the file is out of date. A hash says nothing about the photo.
"""
import argparse, hashlib, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--photos', default='/home/user/labelrescue-photos')
    ap.add_argument('--check', action='store_true')
    a = ap.parse_args()
    names = []
    for fn in ('layout_hand_truth.txt', 'layout_bad_truth.txt'):
        p = os.path.join(ROOT, 'training', fn)
        if os.path.exists(p):
            names += [l.split('|')[0].strip() for l in open(p) if l.strip() and not l.startswith('#')]
    paths = {}
    for l in open(os.path.join(a.photos, 'photos.list')):
        f = l.strip().split('|')
        if len(f) >= 2:
            paths.setdefault(os.path.basename(f[0]), f[0])
    out, missing = [], []
    for n in sorted(set(names)):
        if n not in paths:
            missing.append(n); continue
        out.append('%s | %s' % (n, hashlib.sha256(open(os.path.join(a.photos, paths[n]), 'rb').read()).hexdigest()))
    text = '# name | sha256 of the photo file (tools/hand_truth_sha.py; never edit by hand)\n' + '\n'.join(out) + '\n'
    dst = os.path.join(ROOT, 'training', 'layout_hand_truth_sha.txt')
    if a.check:
        if not os.path.exists(dst) or open(dst).read() != text:
            sys.exit('layout_hand_truth_sha.txt is out of date: run tools/hand_truth_sha.py')
        print('layout_hand_truth_sha.txt: up to date (%d photos)' % len(out)); return
    open(dst, 'w').write(text)
    print('%d photos hashed; not in photos.list (no hash, name match only): %d %s' % (len(out), len(missing), ' '.join(missing[:8])))


if __name__ == '__main__':
    main()
