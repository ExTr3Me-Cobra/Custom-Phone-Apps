#!/usr/bin/env python3
"""Proof of a cropper upgrade for the owner (SOP step 4, "Red = manual recrop, then fix the cropper"). python3 -I.

  python3 -I tools/upgrade_recuts.py --cases <OUT of tools/cropper_cases.py> --review <scratch review/> --marks <downloaded marks> [--dry-run]

Every position the owner once marked Red has a hand box (training/hand_boxes.csv) and is a cropper test case. Once the tool
cuts a case RIGHT (cases.txt of tools/cropper_cases.py, run on the shipped cutter), the tool's own cut of that position goes
on the review page as Unconfirmed (source up1, up2, ... = first free one; caption "cut by the upgraded tool"); the upgrade
counts as working only when the owner marks it green (tools/review_done.py -> tools/add_replacements.py put it in the folder
of its kind). A position that already has a green or waiting up* entry is left alone (shown once per upgrade that changed it:
the same picture is never put up twice). Final-exam packages never appear (cropper_cases.py leaves them out).
"""
import argparse, base64, glob, hashlib, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, 'tools'))
import retired_store


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cases', required=True)
    ap.add_argument('--review', required=True)
    ap.add_argument('--marks', required=True)
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    import csv
    exam = {r['tracking'] for r in csv.DictReader(open(os.path.join(ROOT, 'training', 'real_damaged_test', 'labels.csv')))}
    cp = os.path.join(a.review, 'crops.json')
    data = json.load(open(cp))
    arch = json.load(open(os.path.join(a.review, 'archive.json'))) if os.path.exists(os.path.join(a.review, 'archive.json')) else []
    kinds, seen_pics = {}, set()
    for e in list(data) + list(arch) + list(retired_store.load(a.review)):
        kinds.setdefault((str(e['t']), e['p']), e['k'])
        if e.get('i'):
            seen_pics.add(hashlib.sha256(base64.b64decode(e['i'])).hexdigest())
    used = {(str(e['t']), e['p'], str(e['s'])) for e in list(data) + list(arch)}
    marked = {(f[:-5], k) for f in os.listdir(a.marks) if f.endswith('.json') for k in json.load(open(os.path.join(a.marks, f))).get('m', {})}
    n = same = nocut = nokind = 0
    for l in open(os.path.join(a.cases, 'cases.txt')):
        f = l.rstrip('\n').split('|')
        if len(f) < 4 or f[0] != 'RIGHT':
            continue
        photo, t, p = f[1], f[2], int(f[3])
        stem = os.path.splitext(photo)[0]
        hit = glob.glob(os.path.join(a.cases, 'cut', '%s_%s_%d_%s.png' % (t, stem, p, t[p])))
        if not hit:
            nocut += 1
            continue
        if (t, p) not in kinds:
            nokind += 1                       # never on the page (a hand box made for the Layout Tool only)
            continue
        png = open(hit[0], 'rb').read()
        if hashlib.sha256(png).hexdigest() in seen_pics:
            same += 1                         # this very picture was already shown (or approved)
            continue
        src = next(s for s in ('up%d' % i for i in range(1, 30)) if (t, p, s) not in used and (t, '%d_%s' % (p, s)) not in marked)
        used.add((t, p, src))
        data.append({'f': 'tool_%s_%s_%d_%s.png' % (src, t, p, t[p]), 'd': t[p], 't': t, 'p': p, 's': src,
                     'k': kinds[(t, p)], 'up': 1, 'i': base64.b64encode(png).decode()})
        n += 1
    print('%d tool re-cuts %s (Unconfirmed, source up*); %d already shown as the same picture, %d without a cut file, %d positions never on the page'
          % (n, 'would be appended' if a.dry_run else 'appended to ' + cp, same, nocut, nokind))
    if not a.dry_run and n:
        json.dump(data, open(cp, 'w'), separators=(',', ':'))
        print('next: tools/review_page.py --review <review> --no-cut (READY), then publish')


if __name__ == '__main__':
    main()
