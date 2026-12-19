#!/usr/bin/env python3
"""Final exam: set aside a share of an export's NEW packages before anything of the export is looked at.

  python3 -I tools/final_exam.py --export <name> [--photos <private repo>] [--dry-run]

Run at intake right after the export's photos are in the private repo's photos.list / ups.list and BEFORE the eye pass,
tools/add_crops.py or any scan of its photos. For every package of photos/<name>/ that is new (no Digit Crop / Character
Crop in the repo, in no earlier export's list lines, not already final): the fixed rule exam_split.final_pick (about 20%)
decides; picked ones are appended to training/final_exam.txt. From then on they are held out of every training, table and
fit and of the everyday Report Card. Never build, tune or debug a tool on a final-exam package; scan them only for a
milestone report (PHOTO_SET=final). Idempotent: a second run adds nothing.
"""
import argparse, csv, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, 'training'))
import exam_split


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--export', required=True)
    ap.add_argument('--photos', default='/home/user/labelrescue-photos')
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    seen, mine = set(), []
    for d in ('real_crops', 'real_damaged_test', 'exam_retired', 'ups_crops'):
        p = os.path.join(ROOT, 'training', d, 'labels.csv')
        if os.path.exists(p):
            seen |= {r.get('tracking', '') for r in csv.DictReader(open(p))}
    pre = 'photos/%s/' % a.export
    for lst in ('photos.list', 'ups.list'):
        p = os.path.join(a.photos, lst)
        for l in (open(p) if os.path.exists(p) else []):
            f = l.strip().split('|')
            if len(f) < 2 or not f[1]:
                continue
            if f[0].startswith(pre):
                mine.append(f[1])
            else:
                seen.add(f[1])
    if not mine:
        sys.exit('no list lines under %s in %s: archive the export first' % (pre, a.photos))
    new = sorted({t for t in mine if t not in seen and not exam_split.is_final(t)})
    pick = [t for t in new if exam_split.final_pick(t)]
    print('export %s: %d packages, %d new, %d picked for the final exam (already final: %d)' % (
        a.export, len(set(mine)), len(new), len(pick), sum(exam_split.is_final(t) for t in set(mine))))
    if pick and not a.dry_run:
        with open(exam_split.FINAL_FILE, 'a') as o:
            o.write('# export %s\n' % a.export + ''.join(t + '\n' for t in pick))
    for t in pick:
        print('  final: %s' % t)


if __name__ == '__main__':
    main()
