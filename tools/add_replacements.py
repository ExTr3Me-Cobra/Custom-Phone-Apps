#!/usr/bin/env python3
"""Green hand recrops go where the Red one they replace was (owner, Dec 19: "never mix training material and test material"). python3 -I.

  python3 -I tools/add_replacements.py --marks <downloaded marks> --review <scratch review/> [--dry-run]

Every replacement on the review page (source rc* / up*) that the owner marked green is copied into the folder of its kind:
usps -> training/real_crops, exam -> training/real_damaged_test, ups / stk -> training/ups_crops (source label / sticker).
A package stays on its side: a `usps` replacement of a package that is in the damaged exam (or the retired exam), or an `exam`
replacement of a package that is in training, stops the run with nothing written. Obeys never_crop.txt. Then run
tools/review_done.py (review_marks.py writes the owner approvals for them) and the guards.
"""
import argparse, base64, csv, json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRAIN = os.path.join(ROOT, 'training')


def rows(folder):
    p = os.path.join(TRAIN, folder, 'labels.csv')
    return list(csv.DictReader(open(p))) if os.path.exists(p) else []


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--marks', required=True)
    ap.add_argument('--review', required=True)
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    marks = {f[:-5]: json.load(open(os.path.join(a.marks, f))) for f in os.listdir(a.marks) if f.endswith('.json')}
    marks = {t: d.get('m', d) for t, d in marks.items()}
    side = {}
    for folder, name in (('real_crops', 'training'), ('real_damaged_test', 'exam'), ('exam_retired', 'exam')):
        for r in rows(folder):
            side.setdefault(r['tracking'], set()).add(name)
    nc = os.path.join(TRAIN, 'never_crop.txt')
    never = {tuple(l.strip().split(',')) for l in open(nc)} if os.path.exists(nc) else set()
    todo, bad, have = [], [], 0
    for e in json.load(open(os.path.join(a.review, 'crops.json'))):
        s, t, p, k, d = str(e['s']), str(e['t']), str(e['p']), e.get('k'), str(e['d'])
        if not re.fullmatch(r'(rc|up)\d+', s) or marks.get(t, {}).get('%s_%s' % (p, s)) != 'g' or (t, p) in never or (t, p, k) in never:
            continue
        if k == 'usps':
            if 'exam' in side.get(t, ()):
                bad.append('%s position %s: kind usps, but the package is exam material' % (t, p)); continue
            folder, name, row = 'real_crops', '%s_%s_%s.png' % (t, p, d), None
            row = (name, d, '1', 'owner', t)
        elif k == 'exam':
            if 'training' in side.get(t, ()) or 'exam' not in side.get(t, ()):
                bad.append('%s position %s: kind exam, but the package is not (only) in the damaged exam' % (t, p)); continue
            folder, name = 'real_damaged_test', '%s_%s_%s.png' % (t, p, d)
            row = (name, d, t, p)
        elif k in ('ups', 'stk'):
            folder, name = 'ups_crops', '%s_hand_%s_%s.png' % (t, p, d)
            row = (name, d, d, '1', 'owner', 'sticker' if k == 'stk' else 'label', t)
        else:
            bad.append('%s position %s: no kind' % (t, p)); continue
        if os.path.exists(os.path.join(TRAIN, folder, name)) or any(
                f.startswith(t + '_') and f.endswith('_%s_%s.png' % (p, d)) for f in os.listdir(os.path.join(TRAIN, folder)) if k in ('ups', 'stk')):
            have += 1; continue
        todo.append((folder, name, row, base64.b64decode(e['i'])))
    if bad:
        print('STOP, nothing written (training and test material would mix):\n  ' + '\n  '.join(bad)); sys.exit(1)
    by = {}
    for folder, *_ in todo:
        by[folder] = by.get(folder, 0) + 1
    print('green replacements to add: %s; already there: %d' % (', '.join('%s %d' % kv for kv in sorted(by.items())) or 'none', have))
    if a.dry_run:
        return
    for folder, name, row, raw in todo:
        open(os.path.join(TRAIN, folder, name), 'wb').write(raw)
        with open(os.path.join(TRAIN, folder, 'labels.csv'), 'a', newline='') as o:
            csv.writer(o, lineterminator='\n').writerow(row)
    sys.path.insert(0, TRAIN)
    import exam_guard
    probs = exam_guard.problems()
    print('exam guard: ' + ('OK' if not probs else 'PROBLEMS\n  ' + '\n  '.join(map(str, probs))))
    sys.exit(1 if probs else 0)


if __name__ == '__main__':
    main()
