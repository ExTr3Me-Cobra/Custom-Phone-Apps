#!/usr/bin/env python3
"""Review page: number line pictures and the yellow digit boxes (owner, Dec 17). Run with python3 -I.

  python3 -I tools/review_numbers.py --boxes <OUT>/digit_boxes.txt --review <scratch review/> [--keep t1,t2]
  python3 -I tools/review_numbers.py --review <scratch review/> --check

digit_boxes.txt comes from gradle CropsFromPhotoTest (path|true number|position|l,t,r,b in full-photo pixels|seen or est).
Per tracking number the photo with the most located ("seen") digits is used: the number line is cut from it (all digit boxes
+ 4% width each side, + 0.6 of the line height above and below) into numbers.json, and every digit's box goes into boxes.json
as fractions of that picture: {tracking: {position: [x0, y0, x1, y1, 1 if estimated else 0]}}.
--keep: tracking numbers whose existing picture stays (their boxes are dropped: no yellow box).
--check: every crops.json entry must have a number line picture and pass the digit count / position check (whole true number from
photos.list / ups.list, not a piece of a longer one; valid length and check digit; position inside the number; digit = the character
at that position; file name agrees); exit 1 otherwise. Entries without a box are counted.
"""
import argparse, base64, collections, io, json, os, sys


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--boxes')
    ap.add_argument('--review', required=True)
    ap.add_argument('--keep', default='')
    ap.add_argument('--check', action='store_true')
    ap.add_argument('--truth', nargs='*', default=['/home/user/labelrescue-photos/photos.list', '/home/user/labelrescue-photos/ups.list'],
                    help='files of path|true number lines')
    a = ap.parse_args()
    np_, bp = os.path.join(a.review, 'numbers.json'), os.path.join(a.review, 'boxes.json')
    nums = json.load(open(np_)) if os.path.exists(np_) else {}
    boxes = json.load(open(bp)) if os.path.exists(bp) else {}
    if a.boxes:
        from PIL import Image
        keep = set(filter(None, a.keep.split(',')))
        per = collections.defaultdict(lambda: collections.defaultdict(dict))   # tracking -> photo -> pos -> (box, est)
        for line in open(a.boxes):
            f = line.rstrip('\n').split('|')
            if len(f) != 5:
                continue
            per[f[1]][f[0]][int(f[2])] = (tuple(int(v) for v in f[3].split(',')), f[4] != 'seen')
        n = 0
        for t, photos in sorted(per.items()):
            if t in keep:
                boxes.pop(t, None)
                continue
            path, d = max(photos.items(), key=lambda kv: (sum(not e for _, e in kv[1].values()), len(kv[1])))
            if not os.path.isfile(path):
                continue
            im = Image.open(path).convert('L')
            bx = [b for b, _ in d.values()]
            l, t0, r, b0 = min(b[0] for b in bx), min(b[1] for b in bx), max(b[2] for b in bx), max(b[3] for b in bx)
            px, py = max(8, int((r - l) * 0.04)), max(6, int((b0 - t0) * 0.6))
            L, T, R, B = max(0, l - px), max(0, t0 - py), min(im.width, r + px), min(im.height, b0 + py)
            if R - L < 20 or B - T < 8:
                continue
            cut = im.crop((L, T, R, B))
            if cut.width > 1800:
                cut = cut.resize((1800, max(1, cut.height * 1800 // cut.width)))
            buf = io.BytesIO()
            cut.save(buf, 'JPEG', quality=85)
            nums[t] = base64.b64encode(buf.getvalue()).decode()
            W, H = R - L, B - T
            boxes[t] = {str(p): [round((bb[0] - L) / W, 4), round((bb[1] - T) / H, 4), round((bb[2] - L) / W, 4), round((bb[3] - T) / H, 4), int(e)]
                        for p, (bb, e) in sorted(d.items())}
            n += 1
        json.dump(nums, open(np_, 'w'), separators=(',', ':'))
        json.dump(boxes, open(bp, 'w'), separators=(',', ':'))
        print('%d number line pictures written (%d in numbers.json, %d with boxes)' % (n, len(nums), len(boxes)))
    crops = json.load(open(os.path.join(a.review, 'crops.json')))
    nopic = sorted({str(c['t']) for c in crops if str(c['t']) not in nums})
    nobox = [c for c in crops if str(c['p']) not in boxes.get(str(c['t']), {})]
    print('check: %d crops, %d tracking numbers without a number line picture, %d crops without a yellow box (%d tracking numbers)' % (
        len(crops), len(nopic), len(nobox), len({str(c['t']) for c in nobox})))
    for t in nopic[:30]:
        print('  no picture: ' + t)
    bad = count_problems(crops, a.truth)
    print('digit count / position check: %d problems' % len(bad))
    for b in bad[:40]:
        print('  ' + b)
    if a.check and (nopic or bad):
        sys.exit(1)


def usps_ok(t):
    d = [int(c) for c in t]
    return (10 - (sum(d[-2::-2]) * 3 + sum(d[-3::-2])) % 10) % 10 == d[-1]


def count_problems(crops, truth_files):
    """Every crop: its tracking number is a whole true number (not a 22-digit piece of a 26-digit one), the position is inside it,
    the digit is the one at that position, the file name says the same, and no position appears twice in one source."""
    import re
    known = set()
    for f in truth_files:
        if os.path.exists(f):
            for line in open(f):
                p = line.strip().split('|')
                if len(p) >= 2:
                    known.add(p[1].strip())
    bad, seen, nolist = [], set(), set()
    for c in crops:
        t, p, d, f = str(c['t']), c['p'], str(c['d']), c['f']
        who = '%s %s' % (c.get('s'), f)
        if t.isdigit():
            if len(t) not in (20, 22, 26, 30, 34):
                bad.append('%s: %d digits is not a USPS length' % (who, len(t)))
            elif not usps_ok(t):
                bad.append('%s: check digit of %s does not hold' % (who, t))
        elif not re.fullmatch(r'1Z[0-9A-Z]{16}', t):
            bad.append('%s: %s is neither a USPS number nor a 1Z' % (who, t))
        longer = [k for k in known if k != t and t in k]
        if longer:
            bad.append('%s: %s is a piece of the longer true number %s' % (who, t, longer[0]))
        elif known and t not in known:
            nolist.add(t)
        if not isinstance(p, int) or not 0 <= p < len(t):
            bad.append('%s: position %s outside the %d characters' % (who, p, len(t)))
        elif d.upper() != t[p].upper():
            bad.append('%s: says "%s" but character %d of %s is "%s"' % (who, d, p + 1, t, t[p]))
        m = re.search(r'_(\d+)_(\w)\.png$', f)
        if m and isinstance(p, int) and (int(m.group(1)) != p or (m.group(2).upper() != d.upper() and m.group(2) != 'r')):
            bad.append('%s: file name says position %s "%s", entry says %s "%s"' % (who, m.group(1), m.group(2), p, d))
        k = (t, p, c.get('s'), f)
        if k in seen:
            bad.append('%s: listed twice' % who)
        seen.add(k)
    if nolist:
        print('note: %d tracking numbers have no archived photo (not in photos.list / ups.list): %s' % (len(nolist), ' '.join(sorted(nolist))))
    return bad


if __name__ == '__main__':
    main()
