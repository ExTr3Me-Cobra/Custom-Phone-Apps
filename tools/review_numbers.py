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

Yellow boxes are verified by eye before they reach the page (owner, Dec 17):
  --sheets DIR     one picture per tracking number whose boxes have no eye OK yet: the number line with every box drawn AROUND
                   its digit and the true digit printed above it. A helper agent opens every sheet (does each box hold exactly one
                   whole digit, and is it the digit printed above?); Claude opens every one it flags and fixes or drops the box.
  --eye-ok FILE    tracking numbers (one per line) whose sheet passed: recorded in boxes_eye.json with a hash of the boxes + picture
                   (any later change to either asks for a new eye pass).
  --drop-box t:p,..  removes single boxes (digit then shows no yellow box); --set-box t:p:x0,y0,x1,y1 sets one by hand (fractions).
  --fix-positions  a source whose Digit Crops show the right digits one or two positions off (a skipped digit upstream) gets its
                   page positions moved to where the digits fit (entry flag pf; files and training labels are untouched). Prints
                   the mark keys that moved: clear those marks on the page so the owner judges them again.
  --snap           every box's top and bottom are moved onto the ink of its own digit in the picture (boxes that sat low / high on a wavy
                   line or ran into the bars); a box whose ink gives no sane height takes its neighbours' line. Voids the eye OK.
  --hand-line t:y0,y1:x0-x1,x0-x1,...   boxes of a whole line by eye: picture pixels, one x range per printed group of digits (4s, the
                   rest in the last group; a 1Z: 2-3-3-2-4-4), each group split evenly. Replaces that tracking number's boxes.
                   --sheet-coords: the numbers are read off a --sheets picture. --drop-box t:* removes a whole line's boxes.
--check also fails on: a box set without a matching eye OK, boxes out of order / overlapping / odd-sized.
"""
import argparse, base64, collections, io, json, os, sys


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--boxes')
    ap.add_argument('--review', required=True)
    ap.add_argument('--keep', default='')
    ap.add_argument('--kind', default='', help="with --boxes: store under '<number>|<kind>' (a 1Z that is on the page as sticker AND label needs one picture per kind; review page audit)")
    ap.add_argument('--check', action='store_true')
    ap.add_argument('--sheets')
    ap.add_argument('--eye-ok')
    ap.add_argument('--drop-box', default='')
    ap.add_argument('--set-box', action='append', default=[])
    ap.add_argument('--fix-positions', action='store_true')
    ap.add_argument('--snap', action='store_true')
    ap.add_argument('--hand-line', action='append', default=[])
    ap.add_argument('--sheet-coords', action='store_true')
    ap.add_argument('--mosaic', default='', help='t1,t2,...: tracking numbers WITHOUT an archived photo: the number line picture is laid out '
                    'from their Digit Crops (training folders + page entries, a page replacement first), grey where none is left; no yellow box')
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
            K = t + '|' + a.kind if a.kind else t
            nums[K] = base64.b64encode(buf.getvalue()).decode()
            W, H = R - L, B - T
            boxes[K] = {str(p): [round((bb[0] - L) / W, 4), round((bb[1] - T) / H, 4), round((bb[2] - L) / W, 4), round((bb[3] - T) / H, 4), int(e)]
                        for p, (bb, e) in sorted(d.items())}
            snap(boxes[K], cut, t)            # the cutter's boxes moved onto each digit's ink (Dec 17)
            n += 1
        json.dump(nums, open(np_, 'w'), separators=(',', ':'))
        json.dump(boxes, open(bp, 'w'), separators=(',', ':'))
        print('%d number line pictures written (%d in numbers.json, %d with boxes)' % (n, len(nums), len(boxes)))
    crops = json.load(open(os.path.join(a.review, 'crops.json')))
    if a.mosaic:
        mosaic(a, nums, boxes, crops, np_, bp)
    ep = os.path.join(a.review, 'boxes_eye.json')
    eye = json.load(open(ep)) if os.path.exists(ep) else {}
    changed = False
    for item in filter(None, a.drop_box.split(',')):
        t, p = item.split(':')
        if p == '*':
            changed |= bool(boxes.pop(t, None))
            continue
        changed |= boxes.get(t, {}).pop(p, None) is not None
    for item in a.set_box:
        t, p, v = item.split(':')
        boxes.setdefault(t, {})[p] = [round(float(x), 4) for x in v.split(',')] + [0]
        changed = True
    for item in a.hand_line:
        t, ys, xs = item.split(':')
        im = pic_gray(nums[t])
        z, top = (max(1, min(4, 1800 // max(1, im.width))), 46) if a.sheet_coords else (1, 0)   # as read off a --sheets picture
        y0, y1 = ((float(v) - top) / z / im.height for v in ys.split(','))
        groups = [tuple(float(v) / z / im.width for v in g.split('-')) for g in xs.split(',')]
        tn = plain(t)
        sizes = [2, 3, 3, 2, 4, 4] if tn.startswith('1Z') else [4] * (len(tn) // 4) + ([len(tn) % 4] if len(tn) % 4 else [])
        if len(groups) != len(sizes):
            sys.exit('%s: %d groups given, the number prints as %d groups' % (t, len(groups), len(sizes)))
        bx, p = {}, 0
        for (g0, g1), n in zip(groups, sizes):
            for i in range(n):
                bx[str(p)] = [round(g0 + (g1 - g0) * i / n, 4), round(y0, 4), round(g0 + (g1 - g0) * (i + 1) / n, 4), round(y1, 4), 0, 1]   # 6th value: set by hand
                p += 1
        boxes[t] = bx
        changed = True
    if a.snap:
        n = sum(snap(boxes[t], pic_gray(nums[t]), plain(t)) for t in sorted(boxes) if t in nums and boxes[t])
        print('snap: %d boxes moved onto their ink' % n)
        changed = True
    if changed:
        json.dump(boxes, open(bp, 'w'), separators=(',', ':'))
    if a.fix_positions:
        moved = fix_positions(crops)
        if moved:
            json.dump(crops, open(os.path.join(a.review, 'crops.json'), 'w'), separators=(',', ':'))
        for m in moved:
            print('position fixed: ' + m)
    if a.eye_ok:
        for t in open(a.eye_ok).read().split():
            if t in boxes and t in nums:
                eye[t] = box_hash(boxes[t], nums[t])
        json.dump(eye, open(ep, 'w'), separators=(',', ':'))
    def kk(c):   # a crop's picture / box key: '<number>|<kind>' when that kind has its own picture
        k = '%s|%s' % (c['t'], c.get('k', ''))
        return k if k in nums else str(c['t'])
    used = {kk(c) for c in crops}
    shared = sorted({str(c['t']) for c in crops if c.get('k') in ('ups', 'stk') and kk(c) == str(c['t'])
                     and any(str(o['t']) == str(c['t']) and o.get('k') in ('ups', 'stk') and o.get('k') != c.get('k') and kk(o) == str(o['t']) for o in crops)})
    noeye = sorted(t for t in boxes if t in used and t in nums and boxes[t] and eye.get(t) != box_hash(boxes[t], nums[t]))
    if a.sheets:
        os.makedirs(a.sheets, exist_ok=True)
        for t in noeye:
            sheet(plain(t), nums[t], boxes[t]).save(os.path.join(a.sheets, t + '.png'))
        print('%d sheets written to %s' % (len(noeye), a.sheets))
    geo = [g for t in sorted(boxes) if t in used for g in box_problems(plain(t), boxes[t])]
    print('yellow boxes: %d tracking numbers without an eye OK, %d geometry problems' % (len(noeye), len(geo)))
    for g in geo[:60]:
        print('  ' + g)
    nopic = sorted({str(c['t']) for c in crops if kk(c) not in nums})
    nobox = [c for c in crops if str(c['p']) not in boxes.get(kk(c), {})]
    print('check: %d crops, %d tracking numbers without a number line picture, %d crops without a yellow box (%d tracking numbers)' % (
        len(crops), len(nopic), len(nobox), len({str(c['t']) for c in nobox})))
    for t in nopic[:30]:
        print('  no picture: ' + t)
    bad = count_problems(crops, a.truth)
    print('digit count / position check: %d problems' % len(bad))
    for b in bad[:40]:
        print('  ' + b)
    for t in shared:
        print('  sticker and label Character Crops share ONE number line picture: %s (cut the sticker one again with --kind stk)' % t)
    if a.check and (nopic or bad or noeye or geo or shared):
        sys.exit(1)


def mosaic(a, nums, boxes, crops, np_, bp):
    from PIL import Image
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    listed = set()
    for f in a.truth:
        if os.path.exists(f):
            listed |= {l.strip().split('|')[-1] for l in open(f) if '|' in l}
    for t in filter(None, a.mosaic.split(',')):
        if t in listed:
            sys.exit('--mosaic %s: this number has an archived photo; cut its picture from the photo (--boxes)' % t)
        tiles = {}
        for c in crops:                                    # page entries; a replacement (rc*) wins over the entry it replaces
            if str(c['t']) == t and (c['p'] not in tiles or str(c['s']).startswith('rc')):
                tiles[c['p']] = Image.open(io.BytesIO(base64.b64decode(c['i']))).convert('L')
        for folder in ('real_crops', 'real_damaged_test'):
            d = os.path.join(root, 'training', folder)
            for f in os.listdir(d):
                q = f[:-4].split('_')
                if q[0] == t and len(q) == 3 and f.endswith('.png') and int(q[1]) not in tiles:
                    tiles[int(q[1])] = Image.open(os.path.join(d, f)).convert('L')
        z = 3
        im = Image.new('L', (len(t) * 32 * z, 32 * z), 128)
        for p, tile in tiles.items():
            im.paste(tile.resize((32 * z, 32 * z), Image.NEAREST), (p * 32 * z, 0))
        buf = io.BytesIO()
        im.save(buf, 'JPEG', quality=90)
        nums[t] = base64.b64encode(buf.getvalue()).decode()
        boxes.pop(t, None)
        print('%s: picture laid out from %d of %d Digit Crops (no photo)' % (t, len(tiles), len(t)))
    json.dump(nums, open(np_, 'w'), separators=(',', ':'))
    json.dump(boxes, open(bp, 'w'), separators=(',', ':'))


def plain(k):
    return k.split('|')[0]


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
        if m and isinstance(p, int) and ((int(m.group(1)) != p and not c.get('pf')) or (m.group(2).upper() != d.upper() and m.group(2) != 'r')):
            bad.append('%s: file name says position %s "%s", entry says %s "%s"' % (who, m.group(1), m.group(2), p, d))
        k = (t, p, c.get('s'), f)
        if k in seen:
            bad.append('%s: listed twice' % who)
        seen.add(k)
    if nolist:
        print('note: %d tracking numbers have no archived photo (not in photos.list / ups.list): %s' % (len(nolist), ' '.join(sorted(nolist))))
    return bad


def pic_gray(pic):
    from PIL import Image
    return Image.open(io.BytesIO(base64.b64decode(pic))).convert('L')


def snap(bx, im, t=''):
    """Top and bottom of every box onto the ink rows of its digit. Returns how many boxes changed."""
    W, H = im.size
    px = im.load()
    runs = {}
    for p, b in bx.items():
        x0, x1 = b[0] * W, b[2] * W
        y0, y1 = b[1] * H, b[3] * H
        h, w = y1 - y0, x1 - x0
        c0, c1 = int(max(0, x0 + 0.12 * w)), int(min(W, x1 - 0.12 * w))
        r0, r1 = int(max(0, y0 - 0.6 * h)), int(min(H, y1 + 0.6 * h))
        if c1 - c0 < 2 or r1 - r0 < 4:
            continue
        vals = sorted(px[c, r] for r in range(r0, r1) for c in range(c0, c1))
        lo, hi = vals[len(vals) // 10], vals[len(vals) * 9 // 10]
        if hi - lo < 40:
            continue
        thr = (lo + hi) / 2
        # A row whose ink also fills the strips at the box's left and right edge is a printed rule or the dark edge of the
        # label under the number, not the digit (eye pass 2: boxes ran down over the rule).
        e = max(2, int(0.08 * w))
        edge = [c for c in list(range(int(x0) - e, int(x0) + e // 2)) + list(range(int(x1) - e // 2, int(x1) + e)) if 0 <= c < W]
        ink = [sum(px[c, r] < thr for c in range(c0, c1)) >= 1 and
               not (edge and sum(px[c, r] < thr for c in edge) >= 0.7 * len(edge)) for r in range(r0, r1)]
        gap, best, start, last = max(1, int(0.08 * h)), None, None, None
        segs = []
        for i, v in enumerate(ink + [False] * (gap + 1)):
            if v:
                if start is None:
                    start = i
                last = i
            elif start is not None and i - last > gap:
                segs.append((r0 + start, r0 + last + 1))
                start = None
        for a0, a1 in segs:
            ov = min(a1, y1) - max(a0, y0)
            if best is None or ov > best[0]:
                best = (ov, a0, a1)
        if best and best[0] > 0:
            runs[p] = (best[1], best[2])
    if not runs:
        return 0
    hs = sorted(b - a for a, b in runs.values())
    m = hs[len(hs) // 2]
    good = {p: r for p, r in runs.items() if 0.85 * m <= r[1] - r[0] <= 1.25 * m}
    if len(good) < 3:
        return 0
    gp = sorted(int(p) for p in good)
    n = 0
    for p, b in bx.items():
        if p in good:
            t0, t1 = good[p]
        else:                                # the line its nearest good neighbours draw
            q = int(p)
            l = max([g for g in gp if g < q], default=None)
            r = min([g for g in gp if g > q], default=None)
            if l is None or r is None:
                t0, t1 = good[str(l if l is not None else r)]
            else:
                f = (q - l) / (r - l)
                t0 = good[str(l)][0] + f * (good[str(r)][0] - good[str(l)][0])
                t1 = good[str(l)][1] + f * (good[str(r)][1] - good[str(l)][1])
        new = [b[0], round(max(0, t0 - 1) / H, 4), b[2], round(min(H, t1 + 1) / H, 4), b[4] if len(b) > 4 else 0] + list(b[5:])
        if abs(new[1] - b[1]) > 0.004 or abs(new[3] - b[3]) > 0.004:
            n += 1
        bx[p] = new
    if any(len(b) > 5 for b in bx.values()):      # a line set by hand keeps its left and right edges
        return n
    return n + snap_x(bx, im, len(bx), t)


def snap_x(bx, im, want, tn=''):
    """Left and right of every box onto the ink columns of its digit (after the tops and bottoms are right). When the line's ink
    splits into exactly as many digits as there are boxes, the boxes take those digits in order; otherwise each box takes the one
    digit-sized piece of ink it overlaps most, and keeps its place when there is none."""
    W, H = im.size
    px = im.load()
    ps = sorted(bx, key=int)
    cx = [((bx[p][0] + bx[p][2]) / 2 * W, bx[p][1] * H, bx[p][3] * H) for p in ps]
    wmed = sorted((bx[p][2] - bx[p][0]) * W for p in ps)[len(ps) // 2]

    def band(x):
        if x <= cx[0][0]:
            return cx[0][1], cx[0][2]
        for (x0, t0, b0), (x1, t1, b1) in zip(cx, cx[1:]):
            if x <= x1:
                f = (x - x0) / max(1e-6, x1 - x0)
                return t0 + f * (t1 - t0), b0 + f * (b1 - b0)
        return cx[-1][1], cx[-1][2]
    xa = int(max(0, min(bx[p][0] for p in ps) * W - 1.5 * wmed))
    xb = int(min(W, max(bx[p][2] for p in ps) * W + 1.5 * wmed))
    cols = {}
    for x in range(xa, xb):
        t, b = band(x)
        cols[x] = [px[x, r] for r in range(int(max(0, t + 1)), int(min(H, b - 1)))]
    vals = sorted(v for c in cols.values() for v in c)
    if len(vals) < 50:
        return 0
    lo, hi = vals[len(vals) // 10], vals[len(vals) * 9 // 10]
    if hi - lo < 40:
        return 0
    thr = (lo + hi) / 2
    segs, start = [], None
    for x in range(xa, xb + 1):
        v = x < xb and sum(q < thr for q in cols[x]) >= 2
        if v and start is None:
            start = x
        elif not v and start is not None:
            segs.append((start, x))
            start = None
    ws = sorted(b - a for a, b in segs if b - a >= 3)
    if not ws:
        return 0
    m = ws[len(ws) * 2 // 3]                     # a digit's ink width (a 1 is narrower, glued digits are wider)
    parts = []
    for a, b in segs:
        if b - a < 0.22 * m:
            continue
        k = max(1, round((b - a) / (1.08 * m))) if b - a > 1.5 * m else 1
        # A W or M is one wide character, not two glued ones (export 20261221-1911: every 1Z label's W box held half the W).
        if k == 2 and b - a < 2.1 * m and any(int(q) < len(tn) and tn[int(q)] in 'WM' and a <= (bx[q][0] + bx[q][2]) / 2 * W <= b for q in ps):
            k = 1
        parts += [(a + (b - a) * i / k, a + (b - a) * (i + 1) / k) for i in range(k)]
    n = 0
    if len(parts) == want:
        take = dict(zip(ps, parts))
    else:
        take, used = {}, {}
        for p in ps:
            b0, b1 = bx[p][0] * W, bx[p][2] * W
            best = max(parts, key=lambda s: min(s[1], b1) - max(s[0], b0), default=None)
            if best and min(best[1], b1) - max(best[0], b0) > 0.4 * (best[1] - best[0]):
                used.setdefault(best, []).append(p)
        for seg, who in used.items():
            if len(who) == 1:
                take[who[0]] = seg
    for p, (a, b) in take.items():
        # A digit with part of its ink gone keeps the cutter's width: the box shows where the digit is, not what is left of it.
        one = int(p) < len(tn) and tn[int(p)] in '1I'
        if b - a < (0.25 if one else 0.8) * m:
            continue
        new0, new1 = round(max(0, a - 1) / W, 4), round(min(W, b + 1) / W, 4)
        if abs(new0 - bx[p][0]) > 0.003 or abs(new1 - bx[p][2]) > 0.003:
            n += 1
        bx[p][0], bx[p][2] = new0, new1
    return n


def box_hash(bx, pic):
    import hashlib
    return hashlib.sha256((json.dumps(bx, sort_keys=True) + pic[:2000] + str(len(pic))).encode()).hexdigest()[:16]


def box_problems(t, bx):
    out, ps = [], sorted(int(p) for p in bx)
    if not ps:
        return out
    ws = sorted(bx[str(p)][2] - bx[str(p)][0] for p in ps)
    med = ws[len(ws) // 2]
    for i, p in enumerate(ps):
        b = bx[str(p)]
        w = b[2] - b[0]
        if not (-0.01 <= b[0] < b[2] <= 1.01 and -0.01 <= b[1] < b[3] <= 1.01):
            out.append('%s position %d: box outside the picture' % (t, p + 1))
        if med > 0 and not (0.2 if p < len(t) and t[p] in '1I' else 0.45) * med <= w <= (2.4 if p < len(t) and t[p] in 'WM' else 1.8) * med:   # W and M are printed about twice as wide (UPS numbers)
            out.append('%s position %d: box %.1f x the usual width' % (t, p + 1, w / med))
        if i + 1 < len(ps):
            n = bx[str(ps[i + 1])]
            if (n[0] + n[2]) <= (b[0] + b[2]):
                out.append('%s position %d: next box is not to the right' % (t, p + 1))
            elif b[2] - n[0] > 0.25 * min(w, n[2] - n[0]):
                out.append('%s positions %d / %d: boxes overlap' % (t, p + 1, ps[i + 1] + 1))
    return out


def sheet(t, pic, bx):
    from PIL import Image, ImageDraw, ImageFont
    im = Image.open(io.BytesIO(base64.b64decode(pic))).convert('RGB')
    z = max(1, min(4, 1800 // max(1, im.width)))
    im = im.resize((im.width * z, im.height * z))
    top = 46
    out = Image.new('RGB', (im.width, im.height + top), (20, 20, 20))
    out.paste(im, (0, top))
    d = ImageDraw.Draw(out)
    try:
        font = ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf', 26)
    except Exception:
        font = ImageFont.load_default()
    for p in sorted(int(q) for q in bx):
        b = bx[str(p)]
        col = (255, 213, 74) if p % 2 == 0 else (60, 220, 255)
        x0, y0, x1, y1 = b[0] * im.width - 2, b[1] * im.height + top - 2, b[2] * im.width + 2, b[3] * im.height + top + 2
        d.rectangle((x0, y0, x1, y1), outline=col, width=2)
        d.text(((x0 + x1) / 2 - 8, 4 if p % 2 == 0 else 14), t[p] if p < len(t) else '?', fill=col, font=font)
    return out


def fix_positions(crops):
    """Per (tracking, source): when a digit does not fit its position, lay the Digit Crops over the true number in order
    (each at most 2 positions away, digits must fit, order kept, least total movement). Only a full fit is applied."""
    sets = collections.defaultdict(list)
    for c in crops:
        sets[(str(c['t']), c.get('s'))].append(c)
    moved = []
    for (t, s), es in sorted(sets.items(), key=lambda kv: (kv[0][0], str(kv[0][1]))):
        if all(isinstance(e['p'], int) and e['p'] < len(t) and t[e['p']].upper() == str(e['d']).upper() for e in es):
            continue
        es.sort(key=lambda e: e['p'])
        if len({e['p'] for e in es}) != len(es):
            continue
        best = {(-1, -1): (0, [])}          # (index, new position) -> (cost, positions)
        for i, e in enumerate(es):
            nxt = {}
            for (j, last), (cost, path) in best.items():
                for q in range(max(last + 1, e['p'] - 2), min(len(t), e['p'] + 3)):
                    if t[q].upper() == str(e['d']).upper():
                        k = (i, q)
                        v = (cost + abs(q - e['p']), path + [q])
                        if k not in nxt or v[0] < nxt[k][0]:
                            nxt[k] = v
            best = nxt
            if not best:
                break
        if not best:
            continue
        cost, path = min(best.values(), key=lambda v: v[0])
        for e, q in zip(es, path):
            if q != e['p']:
                moved.append('%s %s: %s position %d -> %d (mark key %d_%s -> %d_%s)' % (t, s, e['f'], e['p'] + 1, q + 1, e['p'], s, q, s))
                e['p'], e['pf'] = q, 1
    return moved


if __name__ == '__main__':
    main()
