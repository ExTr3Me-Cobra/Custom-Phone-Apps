#!/usr/bin/env python3
"""Hand recrop of red Digit Crops (owner, Dec 17). Run with python3 -I.

  python3 -I tools/hand_crop.py --cases <file> --review <scratch review/>

cases: "photo|true number|position|left,top,right,bottom" lines, position counted from 0, the box placed BY EYE around the digit on the
full photo (never copied from the Digit Cropper / Digit Locator); a 5th value = quarter turns clockwise for a photo saved sideways. Cuts each one the way the app saves a Digit Crop (gradle HandCropTest)
and appends it to the review page's crops.json as a replacement (source rc1..rc9 = first free one for that position; kind exam for damaged
exam labels, else usps), Unconfirmed. The boxes are kept in training/hand_boxes.csv (true boxes for the cropper test cases).
Then: tools/review_numbers.py --check, publish the page.

A replacement takes the red one's place (owner, Dec 18: "you never deleted the previous reds that you recropped"): with --marks <downloaded
marks>, every Red entry of a position that now has a replacement (waiting or green) leaves crops.json; it is remembered in
<review>/retired.json (t, p, s, k) so tools/review_done.py still knows the position was red. --prune-only does just that, no cutting.
"""
import argparse, base64, csv, json, os, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def prune(review, marks_dir):
    """Red entries whose position has a replacement leave the page; returns how many."""
    marks = {f[:-5]: json.load(open(os.path.join(marks_dir, f))).get('m', {}) for f in os.listdir(marks_dir) if f.endswith('.json')}
    cp = os.path.join(review, 'crops.json')
    data = json.load(open(cp))
    mk = lambda e: marks.get(str(e['t']), {}).get('%s_%s' % (e['p'], e['s']))
    live = {(str(e['t']), e['p'], e['k']) for e in data
            if (str(e['s']).startswith('rc') or str(e['s']).startswith('up')) and mk(e) in (None, 'g')}
    rp = os.path.join(review, 'retired.json')
    retired = json.load(open(rp)) if os.path.exists(rp) else []
    keep = []
    for e in data:
        if mk(e) == 'r' and (str(e['t']), e['p'], e['k']) in live:
            retired.append({'t': str(e['t']), 'p': e['p'], 's': e['s'], 'k': e['k']})
        else:
            keep.append(e)
    json.dump(retired, open(rp, 'w'), separators=(',', ':'))
    json.dump(keep, open(cp, 'w'), separators=(',', ':'))
    print('%d Red entries with a replacement taken off the page (%d remembered in retired.json)' % (len(data) - len(keep), len(retired)))
    return len(data) - len(keep)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cases')
    ap.add_argument('--review', required=True)
    ap.add_argument('--marks', required=True, help='the page marks as downloaded (ArtifactData list marks, out_dir)')
    ap.add_argument('--prune-only', action='store_true')
    a = ap.parse_args()
    if a.prune_only:
        prune(a.review, a.marks)
        return
    if not a.cases:
        sys.exit('--cases is needed')
    cases = [l.strip().split('|') for l in open(a.cases) if l.count('|') == 3]
    for ph, t, p, b in cases:
        assert os.path.isfile(ph), ph
        assert 0 <= int(p) < len(t), (t, p)
        l, tp, r, bt = [int(x) for x in b.split(',')][:4]
        assert r - l >= 4 and bt - tp >= 6, 'box too small: ' + b
    out = tempfile.mkdtemp(prefix='handcrop-')
    # a 5th box value = quarter turns clockwise that stand the line upright (photo saved sideways: the box is in the photo's raw pixels)
    cut = os.path.join(out, 'cases.txt')
    turned = {}
    with open(cut, 'w') as o:
        for ph, t, p, b in cases:
            v = [int(x) for x in b.split(',')]
            q = v[4] % 4 if len(v) > 4 else 0
            if q:
                from PIL import Image
                if (ph, q) not in turned:
                    im = Image.open(ph).convert('L').rotate(-90 * q, expand=True)
                    turned[(ph, q)] = os.path.join(out, 'turned%d.png' % len(turned))
                    im.save(turned[(ph, q)])
                W, H = Image.open(ph).size
                l, tp, r, bt = v[:4]
                for _ in range(q):
                    l, tp, r, bt, W, H = H - bt, l, H - tp, r, H, W
                o.write('%s|%s|%s|%d,%d,%d,%d\n' % (turned[(ph, q)], t, p, l, tp, r, bt))
            else:
                o.write('%s|%s|%s|%s\n' % (ph, t, p, ','.join(map(str, v[:4]))))
    env = dict(os.environ, CASES=cut, OUT=out)
    r = subprocess.run(['./gradlew', ':mltools:test', '--tests', '*HandCropTest*', '--rerun', '-q'], cwd=ROOT, env=env, capture_output=True, text=True)
    if r.returncode:
        sys.exit('gradle failed:\n' + r.stdout[-2000:] + r.stderr[-2000:])
    kinds = {}
    for e in json.load(open(os.path.join(a.review, 'crops.json'))):
        kinds.setdefault((str(e['t']), e['p']), e['k'])       # a replacement keeps the kind of the entry it replaces
    rp = os.path.join(a.review, 'retired.json')
    for e in (json.load(open(rp)) if os.path.exists(rp) else []):
        kinds.setdefault((str(e['t']), e['p']), e['k'])       # a position that left the page keeps the kind it had there
    # a source key that already carries a mark on the page is never used again: the new entry would show that old mark, not Unconfirmed
    marked = {(f[:-5], k) for f in os.listdir(a.marks) if f.endswith('.json') for k in json.load(open(os.path.join(a.marks, f))).get('m', {})}
    have = {tuple(r) for r in csv.reader(open(os.path.join(ROOT, 'training', 'hand_boxes.csv')))} if os.path.exists(os.path.join(ROOT, 'training', 'hand_boxes.csv')) else set()
    exam = {row['tracking'] for row in csv.DictReader(open(os.path.join(ROOT, 'training', 'real_damaged_test', 'labels.csv')))}
    cp = os.path.join(a.review, 'crops.json')
    data = json.load(open(cp))
    used = {(str(e['t']), e['p'], e['s']) for e in data}
    hb = os.path.join(ROOT, 'training', 'hand_boxes.csv')
    new_file = not os.path.exists(hb)
    n = 0
    with open(hb, 'a', newline='') as o:
        w = csv.writer(o, lineterminator='\n')
        if new_file:
            w.writerow(('tracking', 'position', 'photo', 'left', 'top', 'right', 'bottom', 'turns'))
        for ph, t, p, b in cases:
            p = int(p)
            f = os.path.join(out, '%s_hand_%d_%s.png' % (t, p, t[p]))
            if not os.path.exists(f):
                sys.exit('no crop written for %s position %d' % (t, p))
            src = next(s for s in ('rc%d' % i for i in range(1, 10)) if (t, p, s) not in used and (t, '%d_%s' % (p, s)) not in marked)
            used.add((t, p, src))
            data.append({'f': 'hand_%s_%s_%d_%s.png' % (src, t, p, t[p]), 'd': t[p], 't': t, 'p': p, 's': src, 'k': kinds.get((t, p), 'exam' if t in exam else 'usps'),
                         'hand': 1, 'i': base64.b64encode(open(f, 'rb').read()).decode()})
            row = (t, str(p), os.path.basename(ph)) + tuple((b.split(',') + ['0'])[:5])
            if row not in have:                                # a re-cut from a saved box adds no second row
                w.writerow(row)
            n += 1
    json.dump(data, open(cp, 'w'), separators=(',', ':'))
    prune(a.review, a.marks)
    print('%d hand recrops appended to %s (Unconfirmed); run tools/review_numbers.py --check, then publish' % (n, cp))


if __name__ == '__main__':
    main()
