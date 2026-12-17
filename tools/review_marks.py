#!/usr/bin/env python3
"""Apply the owner's review-page marks to the repo's Digit Crops.

  python3 -I tools/review_marks.py --marks <folder of marks/<tracking>.json> [--dry-run]

Red (recrop) and Super Red (x = remove entirely) marks: the Digit Crop file and its labels.csv row are removed from training/real_crops
(page sources real / add / new) or training/real_damaged_test (source exam). Green marks change nothing.
Super Red positions are also written to training/never_crop.txt (tracking,position): tools/add_crops.py never adds them again and
no replacement is cut. Red positions get a new Digit Crop cut from the photos (CropsFromPhotoTest) for the owner to judge.
Run before every retrain; a retrain needs every new Digit Crop judged by the owner first.
"""
import argparse, csv, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FOLDER = {'real': 'real_crops', 'add': 'real_crops', 'new': 'real_crops', 'exam': 'real_damaged_test'}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--marks', required=True)
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    red = {}
    never = set()
    for fn in sorted(os.listdir(a.marks)):
        if not fn.endswith('.json'):
            continue
        d = json.load(open(os.path.join(a.marks, fn)))
        for k, v in d.get('m', d).items():
            pos, src = k.split('_', 1)
            if v == 'x' and not k.endswith('!'):
                never.add((fn[:-5], pos))
            if v in ('r', 'x') and src in FOLDER:
                red.setdefault(FOLDER[src], set()).add((fn[:-5], pos))
    for folder, keys in sorted(red.items()):
        path = os.path.join(ROOT, 'training', folder)
        rows = list(csv.reader(open(os.path.join(path, 'labels.csv'))))
        keep, gone = [], []
        for r in rows:
            parts = r[0][:-4].split('_') if r and r[0].endswith('.png') else []
            (gone if len(parts) == 3 and (parts[0], parts[1]) in keys else keep).append(r)
        found = {tuple(r[0][:-4].split('_')[:2]) for r in gone}
        print('%s: %d red marks, %d Digit Crops removed, %d not in the folder' % (folder, len(keys), len(gone), len(keys - found)))
        if a.dry_run:
            continue
        for r in gone:
            f = os.path.join(path, r[0])
            if os.path.exists(f):
                os.remove(f)
        with open(os.path.join(path, 'labels.csv'), 'w', newline='') as o:
            csv.writer(o, lineterminator='\n').writerows(keep)

    nc = os.path.join(ROOT, 'training', 'never_crop.txt')
    old = {tuple(l.strip().split(',')) for l in open(nc)} if os.path.exists(nc) else set()
    print('never_crop.txt: %d Super Red positions (%d new)' % (len(old | never), len(never - old)))
    if not a.dry_run and never - old:
        open(nc, 'w').write(''.join('%s,%s\n' % k for k in sorted(old | never)))


if __name__ == '__main__':
    main()
