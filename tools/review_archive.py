#!/usr/bin/env python3
"""Review page archive: every owner-approved Digit Crop / Character Crop that is no longer among the page's own entries
(owner, Dec 19: nothing is wiped any more; after a training they move to Current Model / Current Test). Run with python3 -I.

  python3 -I tools/review_archive.py --review <scratch review/> [--marks <downloaded marks>]

Writes <review>/archive.json: one entry per approved file of training/real_crops, real_damaged_test and ups_crops whose mark key
(owner_reviewed.csv: tracking + key) is not an entry of crops.json. Each entry is a normal page entry (f, d, t, p, s, k, i) with the
mark key it was approved under, plus `a`:
  m = Current Model: in training/real_crops when the shipped Digit Reader was trained (the oldest commit that holds the shipped
      models/digit_classifier.tflite; its count must equal models/TRAINING.json real_crops)
  t = Current Test: training/real_damaged_test (never trained on)
  e = 1 on a real_crops entry of a held-out photo-exam package while the shipped model is the Dec 18 one, which trained on
      them: listed under Current Model and Current Test. From the first model trained after Dec 19 (TRAINING.json
      exam_packages_excluded) those entries are a = t only: every entry is in exactly one list.
  w = approved, in no shipped model yet (real_crops added since that training; every UPS Character Crop): shown under Confirmed
A Red / Super Red mark on an archive entry is handled like any other (review_marks.py / review_done.py read archive.json).
"""
import argparse, base64, collections, csv, json, os, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


sys.path.insert(0, os.path.join(ROOT, 'training'))
import exam_split
from exam_split import is_exam


def git(*a):
    return subprocess.run(['git'] + list(a), cwd=ROOT, capture_output=True, text=True, timeout=120).stdout


def trained_blobs():
    """file name -> git blob of training/real_crops at the commit the shipped model was trained from."""
    head = git('rev-parse', 'HEAD:models/digit_classifier.tflite').strip()
    commit = None
    for c in git('log', '--format=%H', '--', 'models/digit_classifier.tflite').split():
        if git('rev-parse', c + ':models/digit_classifier.tflite').strip() == head:
            commit = c                                   # the oldest one wins (a later commit can put the same model back)
    if not commit:
        sys.exit('no commit holds the shipped models/digit_classifier.tflite')
    blobs = {}
    for line in git('ls-tree', '-r', commit, 'training/real_crops').splitlines():
        meta, name = line.split('\t', 1)
        if name.endswith('.png'):
            blobs[os.path.basename(name)] = meta.split()[2]
    meta = json.load(open(os.path.join(ROOT, 'models', 'TRAINING.json'))).get('digit_classifier', {})
    # From the first training after Dec 19 the shipped model leaves the held-out photo-exam packages out (exam_packages_excluded);
    # the Dec 18 model trained on them. Labels of the damaged exam never train.
    split = bool(meta.get('exam_packages_excluded'))
    dmg = set()
    for line in git('show', commit + ':training/real_damaged_test/labels.csv').splitlines()[1:]:
        f = line.split(',')
        if len(f) >= 3:
            dmg.add(f[2])
    trained = {f: b for f, b in blobs.items() if f.split('_')[0] not in dmg and not (split and is_exam(f.split('_')[0]))}
    want = meta.get('real_crops')
    if want is not None and want != len(trained):
        sys.exit('shipped model trained on %s real Digit Crops, commit %s gives %d: cannot tell what is in the Current Model' % (want, commit[:7], len(trained)))
    return trained, commit, split


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--review', required=True)
    ap.add_argument('--marks', default=os.path.join(ROOT, 'training', 'owner_review', 'marks'),
                    help="marks (default: the repo's copy, training/owner_review/marks)")
    a = ap.parse_args()
    marks = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
    page = {(str(c['t']), '%s_%s' % (c['p'], c['s'])) for c in json.load(open(os.path.join(a.review, 'crops.json')))}
    blobs, commit, split = trained_blobs()
    now = {}
    for line in git('ls-files', '-s', 'training/real_crops').splitlines():
        meta, name = line.split('\t', 1)
        now[os.path.basename(name)] = meta.split()[1]
    # Shared Digit Reader (recipe ups, Dec 24): the UPS digit Character Crops in the repo at that commit trained it, unless
    # their package is held out (exam_split.ups_held): those are its UPS test digits. Letters train nothing yet.
    recipe = json.load(open(os.path.join(ROOT, 'models', 'TRAINING.json'))).get('digit_classifier', {}).get('recipe')
    ups_then = {os.path.basename(l.split('\t', 1)[1]) for l in git('ls-tree', '-r', commit, 'training/ups_crops').splitlines()} if recipe == 'ups' else set()
    pk, dm = exam_split.ups_packages(), exam_split.damaged_labels()
    out, seen, n, shared = [], set(), collections.Counter(), 0
    for folder, kind in (('real_crops', 'usps'), ('real_damaged_test', 'exam'), ('ups_crops', None)):
        d = os.path.join(ROOT, 'training', folder)
        rows = {r['file']: r for r in csv.DictReader(open(os.path.join(d, 'labels.csv')))}
        for r in csv.DictReader(open(os.path.join(d, 'owner_reviewed.csv'))):
            f, t, key = r['file'], r['tracking'], r['key']
            if (t, key) in page or f not in rows or not os.path.exists(os.path.join(d, f)):
                continue
            p, s = key.split('_', 1)
            # The same picture saved at two neighbouring positions is approved under one key: each file goes by its own position
            # when that mark is green too. Two photos of one label (UPS) can share a key: a mark on one then counts for both.
            own = '%s_%s' % (f[:-4].split('_')[-2], s)
            if own != key and marks.get(t, {}).get(own) == 'g' and (t, own) not in page:
                key, p = own, own.split('_', 1)[0]
            shared += (t, key) in seen
            seen.add((t, key))
            row = rows[f]
            k = kind or ('stk' if row.get('source') == 'sticker' else 'ups')
            where = 't' if folder == 'real_damaged_test' else 'm' if folder == 'real_crops' and blobs.get(f) and blobs[f] == now.get(f) else 'w'
            if folder == 'ups_crops' and f in ups_then and (row.get('char') or '').isdigit():
                where = 't' if exam_split.ups_held(t, pk, dm) else 'm'
            # a held-out photo-exam package (training/exam_split.py): the model the tests use never trains on it, the shipped one does
            ex = folder == 'real_crops' and is_exam(t)
            if ex and split:
                where, ex = 't', False       # the shipped model never trained on it: Current Test only
            n[(k, where)] += 1
            n[(k, 'e')] += ex
            out.append({'f': f, 'd': row.get('char') or row.get('digit'), 't': t, 'p': int(p), 's': s, 'k': k, 'a': where, **({'e': 1} if ex else {}),
                        'i': base64.b64encode(open(os.path.join(d, f), 'rb').read()).decode()})
    json.dump(out, open(os.path.join(a.review, 'archive.json'), 'w'), separators=(',', ':'))
    name = {'e': 'of these: held-out test packages (also under Current Test)', 'm': 'Current Model', 't': 'Current Test', 'w': 'Confirmed (in no shipped model yet; UPS letters train nothing)'}
    print('archive.json: %d entries (shipped model trained from %s)' % (len(out), commit[:7]))
    for (k, w), c in sorted(n.items(), key=lambda x: (x[0][0], x[0][1] == 'e', x[0][1])):
        print('  %-5s %-36s %d' % (k, name[w], c))
    print('  entries that share a mark key with another one: %d' % shared)
    if True:
        off = [e for e in out if marks.get(e['t'], {}).get('%s_%s' % (e['p'], e['s'])) != 'g']
        print('  not green in the downloaded marks: %d%s' % (len(off), ''.join('\n    %s %s_%s' % (e['t'], e['p'], e['s']) for e in off[:20])))


if __name__ == '__main__':
    main()
