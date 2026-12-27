#!/usr/bin/env python3
"""Intake step 4, after the eye review: copies an export's accepted Digit Crops into the repo.

  python3 -I tools/add_crops.py <export>/training_crops --rejects FILE [--damaged FILE] [--review DIR] [--dry-run]

--rejects  Digit Crop names rejected by eye, one per line (the file given to crop_sheets.py)
--damaged  tracking numbers whose number line is really damaged, one per line (list ALL of them): about half of those
           labels go to training, the rest to the damaged exam (training/real_damaged_test); a fixed rule on the
           package number decides (exam_split.damaged_trains; owner, Dec 27), never a person, never one crop at a time
--review   the review page's scratch folder: every added Digit Crop is appended to its crops.json
           (source `add` / `exam`, nw:1); republish the page afterwards

Skipped, and listed: packages already in training/real_crops, the damaged exam or exam_retired.
Rows keep the export's own trusted / agreed_by values. Ends with the exam guard.
"""
import argparse
import base64
import csv
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
TRAIN = os.path.join(HERE, '..', 'training')
sys.path.insert(0, TRAIN)
from exam_split import damaged_trains, is_final


def lines(path):
    return {l.strip() for l in open(path) if l.strip() and not l.startswith('#')} if path else set()


def rows(folder):
    p = os.path.join(folder, 'labels.csv')
    return list(csv.DictReader(open(p))) if os.path.exists(p) else []


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('crops')
    ap.add_argument('--rejects', required=True)
    ap.add_argument('--damaged')
    ap.add_argument('--review')
    ap.add_argument('--marks', help='the page marks as downloaded (needed with --review): a new entry must not land on a key that already has a mark')
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    rej, dmg = lines(a.rejects), lines(a.damaged)
    rc, dt, rt = (os.path.join(TRAIN, d) for d in ('real_crops', 'real_damaged_test', 'exam_retired'))
    known = {}
    for name, folder in (('training', rc), ('damaged exam', dt), ('retired exam', rt)):
        for r in rows(folder):
            known.setdefault(r['tracking'], name)
        for f in os.listdir(folder) if os.path.isdir(folder) else []:   # files without a row count too
            if f.endswith('.png'):
                known.setdefault(f.split('_')[0], name)
    export = {r['file']: r for r in rows(a.crops)}
    nc = os.path.join(TRAIN, 'never_crop.txt')
    never = {tuple(l.strip().split(',')) for l in open(nc)} if os.path.exists(nc) else set()
    train, exam, skipped = [], [], {}
    for f in sorted(os.listdir(a.crops)):
        if not f.endswith('.png') or f in rej:
            continue
        t, p, d = f[:-4].split('_')
        if (t, p) in never:   # owner's Super Red: never again
            continue
        if t in known:
            skipped[t] = known[t]
        elif t in dmg and not is_final(t) and not damaged_trains(t):
            exam.append((f, d, t, p))
        else:
            e = export.get(f, {})
            train.append((f, d, e.get('trusted', '1'), e.get('agreed_by', 'OCR'), t))
    fin = {r[4] for r in train if is_final(r[4])}
    if fin:   # final-exam packages sit in real_crops (held out by exam_split.is_exam like exam packages), never in the damaged exam
        print('%d of those labels are final-exam packages (training/final_exam.txt): held out of every training, damaged or not' % len(fin))
    print('%d Digit Crops to training (%d labels), %d to the damaged exam (%d labels), %d rejected by eye' % (
        len(train), len({r[4] for r in train}), len(exam), len({r[2] for r in exam}), len(rej)))
    dt_train = sorted({r[4] for r in train if r[4] in dmg and not is_final(r[4])})
    if dmg:
        print('damaged labels: %d to training%s, %d to the damaged exam' % (len(dt_train), ' (' + ', '.join(dt_train) + ')' if dt_train else '', len({r[2] for r in exam})))
    for t, why in sorted(skipped.items()):
        print('  skipped %s: already in %s' % (t, why))
    # A mark key that already carries a mark is never reused (review page audit, Dec 19): the new entry would show the old mark
    # instead of Unconfirmed, and the old green would approve a picture the owner never saw. Checked before anything is written.
    if a.review:
        if not a.marks:
            sys.exit('--marks <downloaded marks> is needed with --review (ArtifactData list marks, out_dir)')
        marked = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
        clash = ['%s %s_%s' % (t, int(f[:-4].split('_')[1]), src) for src, rows, t_i in (('add', train, 4), ('exam', exam, 2)) for r in rows
                 for f, t in [(r[0], r[t_i])] if '%s_%s' % (int(f[:-4].split('_')[1]), src) in marked.get(t, {})]
        if clash:
            sys.exit('NOTHING ADDED: the page already holds marks for these keys (ask the owner; the old marks must be cleared first):\n  ' + '\n  '.join(clash[:40]))
    if a.dry_run:
        return
    for folder, new in ((rc, train), (dt, exam)):
        for r in new:
            shutil.copy(os.path.join(a.crops, r[0]), os.path.join(folder, r[0]))
        with open(os.path.join(folder, 'labels.csv'), 'a', newline='') as o:
            csv.writer(o, lineterminator='\n').writerows(new)
    if a.review:
        p = os.path.join(a.review, 'crops.json')
        data = json.load(open(p))
        have = {(e['f'], e['s']) for e in data}
        # the page has four fixed kinds (owner, Dec 17): usps, ups, stk, exam; nothing else is shown
        KIND = {'add': 'usps', 'exam': 'exam'}
        assert all(e.get('k') in ('usps', 'ups', 'stk', 'exam') for e in data), 'crops.json entry without a valid kind'
        n = 0
        for src, folder, new in (('add', rc, train), ('exam', dt, exam)):
            for r in new:
                if (r[0], src) in have:
                    continue
                t, pos, d = r[0][:-4].split('_')
                img = base64.b64encode(open(os.path.join(folder, r[0]), 'rb').read()).decode()
                data.append({'f': r[0], 'd': d, 't': t, 'p': int(pos), 's': src, 'k': KIND[src], 'i': img})
                n += 1
        shutil.copy(p, p + '.before-add')
        json.dump(data, open(p, 'w'), separators=(',', ':'))
        print('review page: %d Digit Crops appended to %s (republish it)' % (n, p))
    sys.path.insert(0, TRAIN)
    import exam_guard
    bad = exam_guard.problems()
    print('exam guard: ' + ('OK' if not bad else 'PROBLEMS\n  ' + '\n  '.join(map(str, bad))))
    sys.exit(1 if bad else 0)


if __name__ == '__main__':
    main()
