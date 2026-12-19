#!/usr/bin/env python3
"""Typed corrections from the review page (mark keys ending in "!": the character the owner typed for a crop).

  python3 -I tools/typed_corrections.py --marks <downloaded marks>
  python3 -I tools/typed_corrections.py --marks <dir> --settle <tracking> <key> --note "<what the picture shows, by eye>"

For every typed correction: the approved file under that mark key (owner_reviewed.csv) and its label.
  agrees   the typed character is the file's label: nothing to do
  no file  nothing approved under that key any more (Red replaced, removed): nothing to relabel
  OPEN     typed character differs from the label: look at the picture; relabel / re-cut, or settle
A settled one is remembered in training/owner_review/typed_settled.csv (tied to the file's sha256: a new picture
under the key opens it again). tools/review_done.py calls this; an OPEN one means NO TRAINING YET.
"""
import argparse, csv, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FOLDERS = ['real_crops', 'real_damaged_test', 'ups_crops']
SETTLED = os.path.join(ROOT, 'training', 'owner_review', 'typed_settled.csv')


def load_marks(d):
    out = {}
    for f in sorted(os.listdir(d)):
        if f.endswith('.json'):
            out[f[:-5]] = json.load(open(os.path.join(d, f))).get('m', {})
    return out


def approved():
    out = {}
    for fo in FOLDERS:
        p = os.path.join(ROOT, 'training', fo, 'owner_reviewed.csv')
        if os.path.exists(p):
            for r in csv.DictReader(open(p)):
                out.setdefault((r['tracking'], r['key']), []).append((fo, r['file'], r['sha256']))
    return out


def settled():
    if not os.path.exists(SETTLED):
        return {}
    return {(r['tracking'], r['key'], r['typed'], r['sha256']): r['note'] for r in csv.DictReader(open(SETTLED))}


def status(marks):
    """list of (tracking, key, typed, state, detail); state in agrees / no file / settled / OPEN"""
    ap, st, out = approved(), settled(), []
    for t, m in sorted(marks.items()):
        for k, v in sorted(m.items()):
            if not k.endswith('!'):
                continue
            key, v = k[:-1], str(v).strip()
            files = ap.get((t, key), [])
            if not files:
                out.append((t, key, v, 'no file', ''))
            for fo, f, sha in files:
                label = os.path.splitext(f)[0].rsplit('_', 1)[-1]
                if label.upper() == v.upper():
                    out.append((t, key, v, 'agrees', '%s/%s' % (fo, f)))
                elif (t, key, v, sha) in st:
                    out.append((t, key, v, 'settled', '%s/%s: %s' % (fo, f, st[(t, key, v, sha)])))
                else:
                    out.append((t, key, v, 'OPEN', '%s/%s is labelled %s|%s' % (fo, f, label, sha)))
    return out


def main():
    ap_ = argparse.ArgumentParser()
    ap_.add_argument('--marks', required=True)
    ap_.add_argument('--settle', nargs=2, metavar=('TRACKING', 'KEY'))
    ap_.add_argument('--note')
    a = ap_.parse_args()
    rows = status(load_marks(a.marks))
    if a.settle:
        if not a.note:
            sys.exit('--settle needs --note (what the picture shows, checked by eye)')
        hit = [r for r in rows if r[0] == a.settle[0] and r[1] == a.settle[1] and r[3] == 'OPEN']
        if not hit:
            sys.exit('no OPEN typed correction for %s %s' % tuple(a.settle))
        new = not os.path.exists(SETTLED)
        with open(SETTLED, 'a', newline='') as o:
            w = csv.writer(o)
            if new:
                w.writerow(['tracking', 'key', 'typed', 'sha256', 'note'])
            for t, k, v, _, d in hit:
                w.writerow([t, k, v, d.rsplit('|', 1)[1], a.note])
        rows = status(load_marks(a.marks))
    n = sum(r[3] == 'OPEN' for r in rows)
    print('Typed corrections: %d (open: %d)' % (len(rows), n))
    for t, k, v, s, d in rows:
        print('  %-8s %s %s -> %s  %s' % (s, t, k, v, d.split('|')[0]))
    sys.exit(1 if n else 0)


if __name__ == '__main__':
    main()
