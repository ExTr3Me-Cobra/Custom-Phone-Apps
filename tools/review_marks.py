#!/usr/bin/env python3
"""Apply the owner's review-page marks to the repo's Digit Crops.

  python3 -I tools/review_marks.py --marks <folder of marks/<tracking>.json> [--dry-run]

Red (recrop) and Super Red (x = remove entirely) marks: the Digit Crop file and its labels.csv row are removed from training/real_crops
(page sources real / add / new) or training/real_damaged_test (source exam). Green marks change nothing.
Super Red positions are also written to training/never_crop.txt (tracking,position[,kind ups / stk]): tools/add_crops.py never adds them again and
no replacement is cut. Red positions get a new Digit Crop cut from the photos (CropsFromPhotoTest) for the owner to judge.
Run before every retrain; a retrain needs every new Digit Crop judged by the owner first.
"""
import argparse, csv, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FOLDER = {'real': 'real_crops', 'add': 'real_crops', 'new': 'real_crops', 'exam': 'real_damaged_test', 'ups': 'ups_crops', 'stk': 'ups_crops'}
# ups_crops holds two fonts (labels.csv column `source`): mark source `stk` = sticker rows, `ups` = label rows of the same 1Z and position
UPS_SOURCE = {'stk': 'sticker', 'ups': 'label'}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--marks', required=True)
    ap.add_argument('--review', help="the review page's scratch folder (crops.json): needed to write the owner approvals")
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    red = {}
    red_src = {}
    never = set()
    # A Red position whose replacement (hand recrop rc*, upgraded-tool re-cut up*) the owner marked green holds that replacement
    # now (tools/add_replacements.py puts it in the Red one's place, same file name): the old Red mark no longer removes it.
    import re
    replaced = set()
    for fn in sorted(os.listdir(a.marks)):
        if fn.endswith('.json'):
            d = json.load(open(os.path.join(a.marks, fn)))
            for k, v in d.get('m', d).items():
                pos, src = k.split('_', 1)
                if v == 'g' and re.fullmatch(r'(rc|up)\d+', src):
                    replaced.add((fn[:-5], pos))
    for fn in sorted(os.listdir(a.marks)):
        if not fn.endswith('.json'):
            continue
        d = json.load(open(os.path.join(a.marks, fn)))
        for k, v in d.get('m', d).items():
            pos, src = k.split('_', 1)
            if v == 'r' and (fn[:-5], pos) in replaced:
                continue
            if v == 'x' and not k.endswith('!'):   # a UPS source names its kind (sticker / label of one 1Z are separate pictures)
                never.add((fn[:-5], pos, {'sticker': 'stk', 'label': 'ups'}[UPS_SOURCE[src]]) if src in UPS_SOURCE else (fn[:-5], pos))
            if v in ('r', 'x') and src in FOLDER:
                red.setdefault(FOLDER[src], set()).add((fn[:-5], pos))
                if src in UPS_SOURCE:
                    red_src.setdefault((fn[:-5], pos), set()).add(UPS_SOURCE[src])
    for folder, keys in sorted(red.items()):
        path = os.path.join(ROOT, 'training', folder)
        rows = list(csv.reader(open(os.path.join(path, 'labels.csv'))))
        keep, gone = [], []
        for r in rows:
            parts = r[0][:-4].split('_') if r and r[0].endswith('.png') else []
            n = (3, 4) if folder == 'ups_crops' else (3,)       # UPS Character Crop names may carry the photo stamp: t_stamp_p_c
            hit = len(parts) in n and (parts[0], parts[-2]) in keys
            if hit and folder == 'ups_crops' and len(r) > 5:        # only the font the mark was made on
                hit = r[5] in red_src.get((parts[0], parts[-2]), ())
            (gone if hit else keep).append(r)
        found = {(r[0][:-4].split('_')[0], r[0][:-4].split('_')[-2]) for r in gone}
        print('%s: %d red marks, %d Digit Crops removed, %d not in the folder' % (folder, len(keys), len(gone), len(keys - found)))
        if a.dry_run:
            continue
        for r in gone:
            f = os.path.join(path, r[0])
            if os.path.exists(f):
                os.remove(f)
        with open(os.path.join(path, 'labels.csv'), 'w', newline='') as o:
            csv.writer(o, lineterminator='\n').writerows(keep)

    # Archive entries (Current Model / Current Test / approved earlier; <review>/archive.json, tools/review_archive.py) the owner
    # marked Red / Super Red: exactly that file leaves its folder, whatever source its mark key has (rc*, up*, ...).
    ap_ = os.path.join(a.review, 'archive.json') if a.review else ''
    if ap_ and os.path.exists(ap_):
        mk = {fn[:-5]: json.load(open(os.path.join(a.marks, fn))) for fn in os.listdir(a.marks) if fn.endswith('.json')}
        mk = {t: d.get('m', d) for t, d in mk.items()}
        out = {}
        for e in json.load(open(ap_)):
            v = mk.get(str(e['t']), {}).get('%s_%s' % (e['p'], e['s']))
            if v in ('r', 'x'):
                out.setdefault({'usps': 'real_crops', 'exam': 'real_damaged_test', 'ups': 'ups_crops', 'stk': 'ups_crops'}[e['k']], set()).add(e['f'])
                if v == 'x':
                    never.add((str(e['t']), str(e['p']), e['k']) if e['k'] in ('ups', 'stk') else (str(e['t']), str(e['p'])))
        for folder, files in sorted(out.items()):
            path = os.path.join(ROOT, 'training', folder)
            rows = list(csv.reader(open(os.path.join(path, 'labels.csv'))))
            gone = [r for r in rows if r and r[0] in files]
            print('%s: %d archive entries marked Red / Super Red, %d still in the folder -> removed' % (folder, len(files), len(gone)))
            if a.dry_run or not gone:
                continue
            for r in gone:
                if os.path.exists(os.path.join(path, r[0])):
                    os.remove(os.path.join(path, r[0]))
            with open(os.path.join(path, 'labels.csv'), 'w', newline='') as o:
                csv.writer(o, lineterminator='\n').writerows([r for r in rows if not (r and r[0] in files)])

    nc = os.path.join(ROOT, 'training', 'never_crop.txt')
    old = {tuple(l.strip().split(',')) for l in open(nc)} if os.path.exists(nc) else set()
    never = {k for k in never if k[:2] not in old}   # a line without a kind (older ones) already covers every kind
    print('never_crop.txt: %d Super Red positions (%d new)' % (len(old | never), len(never - old)))
    if not a.dry_run and never - old:
        open(nc, 'w').write(''.join(','.join(k) + '\n' for k in sorted(old | never)))

    approve(a)


def approve(a):
    """Owner approvals for the hard check (training/review_guard.py): written here only, from the downloaded marks + the page's crops.json."""
    import hashlib, shutil
    if not a.review:
        print('no --review folder: approvals not updated')
        return
    tr = os.path.join(ROOT, 'training')
    marks = {fn[:-5]: json.load(open(os.path.join(a.marks, fn))) for fn in os.listdir(a.marks) if fn.endswith('.json')}
    marks = {t: d.get('m', d) for t, d in marks.items()}
    # a file is approved when its exact picture (pixel for pixel) is on the page with a green mark, in the kind that belongs to its folder
    import base64, io
    from PIL import Image

    def px(b):
        im = Image.open(io.BytesIO(b)).convert('RGB')
        return hashlib.sha256(repr(im.size).encode() + im.tobytes()).hexdigest()
    page = {}
    for e in json.load(open(os.path.join(a.review, 'crops.json'))):
        folder = {'exam': 'real_damaged_test', 'ups': 'ups_crops', 'stk': 'ups_crops'}.get(e['s'], 'real_crops' if e['s'] in ('real', 'add', 'new') else None)
        # a green hand recrop / upgraded-tool re-cut (source rc* / up*) belongs to the folder of its kind (tools/add_replacements.py)
        if folder is None and __import__('re').fullmatch(r'(rc|up)\d+', str(e['s'])):
            folder = {'usps': 'real_crops', 'exam': 'real_damaged_test', 'ups': 'ups_crops', 'stk': 'ups_crops'}.get(e.get('k'))
        if folder:
            h = px(base64.b64decode(e['i']))
            page.setdefault((folder, h), []).append((str(e['t']), '%s_%s' % (e['p'], e['s'])))
    for folder in ('real_crops', 'real_damaged_test', 'ups_crops'):
        d = os.path.join(tr, folder)
        rows, miss, kept = [], 0, 0
        # An approval given earlier stands after the page was emptied (review_clear.py takes trained crops off the page): the same
        # file (sha256) whose mark is still green in the downloaded marks keeps its row. Dec 19: without this, the first review after
        # a clear dropped all 4,258 earlier approvals.
        before = {}
        prev = os.path.join(d, 'owner_reviewed.csv')
        if os.path.exists(prev):
            for r in list(csv.reader(open(prev)))[1:]:
                if len(r) >= 4:
                    before[r[0]] = r
        for f in sorted(x for x in os.listdir(d) if x.endswith('.png')):
            raw = open(os.path.join(d, f), 'rb').read()
            h = hashlib.sha256(raw).hexdigest()
            hit = [(t, key) for t, key in page.get((folder, px(raw)), []) if f.startswith(t + '_') and marks.get(t, {}).get(key) == 'g']
            old = before.get(f)
            if hit:
                rows.append((f, h, hit[0][0], hit[0][1]))
            elif old and old[1] == h and marks.get(old[2], {}).get(old[3]) == 'g':
                rows.append(tuple(old[:4]))
                kept += 1
            else:
                miss += 1
        print('%s: %d owner-approved (%d of them approved earlier, no longer on the page), %d not approved' % (folder, len(rows), kept, miss))
        if not a.dry_run:
            with open(os.path.join(d, 'owner_reviewed.csv'), 'w', newline='') as o:
                w = csv.writer(o, lineterminator='\n')
                w.writerow(('file', 'sha256', 'tracking', 'key'))
                w.writerows(rows)
    if not a.dry_run:
        out = os.path.join(tr, 'owner_review', 'marks')
        shutil.rmtree(out, ignore_errors=True)
        os.makedirs(out)
        for t, m in marks.items():
            json.dump({'m': m}, open(os.path.join(out, t + '.json'), 'w'), sort_keys=True)


if __name__ == '__main__':
    main()
