#!/usr/bin/env python3
"""Hand recrop of red Digit Crops (owner, Dec 17). Run with python3 -I.

  python3 -I tools/hand_crop.py --cases <file> --review <scratch review/>

cases: "photo|true number|position|left,top,right,bottom" lines, position counted from 0, the box placed BY EYE around the digit on the
full photo (never copied from the Digit Cropper / Digit Locator). Cuts each one the way the app saves a Digit Crop (gradle HandCropTest)
and appends it to the review page's crops.json as a replacement (source rc1..rc9 = first free one for that position; kind exam for damaged
exam labels, else usps), Unconfirmed. The boxes are kept in training/hand_boxes.csv (true boxes for the cropper test cases).
Then: tools/review_numbers.py --check, publish the page.
"""
import argparse, base64, csv, json, os, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cases', required=True)
    ap.add_argument('--review', required=True)
    a = ap.parse_args()
    cases = [l.strip().split('|') for l in open(a.cases) if l.count('|') == 3]
    for ph, t, p, b in cases:
        assert os.path.isfile(ph), ph
        assert 0 <= int(p) < len(t), (t, p)
        l, tp, r, bt = map(int, b.split(','))
        assert r - l >= 4 and bt - tp >= 6, 'box too small: ' + b
    out = tempfile.mkdtemp(prefix='handcrop-')
    env = dict(os.environ, CASES=os.path.abspath(a.cases), OUT=out)
    r = subprocess.run(['./gradlew', ':mltools:test', '--tests', '*HandCropTest*', '-q'], cwd=ROOT, env=env, capture_output=True, text=True)
    if r.returncode:
        sys.exit('gradle failed:\n' + r.stdout[-2000:] + r.stderr[-2000:])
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
            w.writerow(('tracking', 'position', 'photo', 'left', 'top', 'right', 'bottom'))
        for ph, t, p, b in cases:
            p = int(p)
            f = os.path.join(out, '%s_hand_%d_%s.png' % (t, p, t[p]))
            if not os.path.exists(f):
                sys.exit('no crop written for %s position %d' % (t, p))
            src = next(s for s in ('rc%d' % i for i in range(1, 10)) if (t, p, s) not in used)
            used.add((t, p, src))
            data.append({'f': 'hand_%s_%s_%d_%s.png' % (src, t, p, t[p]), 'd': t[p], 't': t, 'p': p, 's': src, 'k': 'exam' if t in exam else 'usps',
                         'hand': 1, 'i': base64.b64encode(open(f, 'rb').read()).decode()})
            w.writerow((t, p, os.path.basename(ph)) + tuple(b.split(',')))
            n += 1
    json.dump(data, open(cp, 'w'), separators=(',', ':'))
    print('%d hand recrops appended to %s (Unconfirmed); run tools/review_numbers.py --check, then publish' % (n, cp))


if __name__ == '__main__':
    main()
