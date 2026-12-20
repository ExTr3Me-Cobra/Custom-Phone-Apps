#!/usr/bin/env python3
"""UPS Character Crops into training/ups_crops and onto the owner's review page (intake SOP step 4; run with python3 -I).

  --stickers DIR   sticker samples (private repo stickers/<export>/ or the export's sticker_samples/): each sample's chars/NN_C.png
                   -> <1Z>_<sample stamp>_<pos>_<char>.png, labels.csv source `sticker`, review page kind `stk` (mark source `stk`).
                   A 1Z with two samples: only the first sample not listed in --skip-samples is taken (one set of marks per 1Z).
  --labels DIR     output folder of gradle UpsCropsFromPhotoTest (<1Z>_<pos>_<char>.png + boxes.txt) -> source `label`, kind `ups`
                   (mark source `ups`).
  --rejects FILE   eye-pass rejects, one per line: "<sample folder or 1Z> <pos>" (pos as in the file name); "<sample> *" = whole sample.
  --review DIR     the review page's scratch folder: entries appended to crops.json.
  --boxes-out FILE for stickers: "picture|1Z|pos|x0,y0,x1,y1|seen" lines (the reader's character boxes on reader_input.jpg / photo.jpg,
                   from reads_turnN.txt) = input of tools/review_numbers.py --boxes (number line pictures + yellow boxes).
  --dry-run        counts only.
Obeys training/never_crop.txt. A 1Z that already has Character Crops of that source in training/ups_crops is skipped and listed.
"""
import argparse, base64, csv, json, os, re, shutil, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UPS = os.path.join(ROOT, 'training', 'ups_crops')
CH = re.compile(r'(\S):([0-9.]+)@(\d+),(\d+),(\d+),(\d+)')


def sticker_boxes(sample, truth):
    """The reader's character boxes of the 1Z print (one line of 18, or the sticker's 14 + bold 4), gray variant: (picture, q, {pos: box})."""
    for fn in sorted(f for f in os.listdir(sample) if re.fullmatch(r'reads_turn\d\.txt', f)):
        q = int(fn[10])
        hm = re.search(r'reader image (\d+)x(\d+)', open(os.path.join(sample, fn), errors='replace').readline())
        size = (int(hm.group(1)), int(hm.group(2))) if hm else None
        lines, on = [], False
        for l in open(os.path.join(sample, fn), errors='replace'):
            if l.startswith('variant '):
                on = l.startswith('variant gray')
            elif on and l.startswith('  line '):
                lines.append([re.search(r'line "(.*)" conf', l).group(1) if re.search(r'line "(.*)" conf', l) else '', []])
            elif on and l.startswith('    chars ') and lines:
                lines[-1][1] = [(m.group(1).upper(), tuple(int(v) for v in m.groups()[2:])) for m in CH.finditer(l[10:])]
        def spell(want, tail_only, miss=0):
            # the line's last len(want) characters, at most `miss` read differently (the truth is proven; a misread character's box is still its box)
            for _, cs in lines:
                s = ''.join(c for c, _ in cs)
                if len(s) < len(want) or (len(s) > len(want) and not tail_only):
                    continue
                if sum(x != y for x, y in zip(s[len(s) - len(want):], want)) <= miss:
                    return [b for _, b in cs[len(cs) - len(want):]]
            return None
        whole = None
        for miss in (0, 1, 2):
            whole = spell(truth, True, miss)
            if not whole:
                head, tail = spell(truth[:14], True, miss), spell(truth[14:], False, min(miss, 1))
                whole = head + tail if head and tail else None
            if whole:
                break
        if whole:
            pic = next((os.path.join(sample, n) for n in ('reader_input.jpg', 'photo.jpg') if os.path.exists(os.path.join(sample, n))), None)
            return pic, q, size, dict(enumerate(whole))
    return None, 0, None, {}


def ink_boxes(im, bx):
    """The reader's character boxes are loose (they overlap and drift): each printed group (the 14, the bold 4, or all 18) is cut again
    at its ink. Dark columns inside the group's extent form runs; when there are exactly as many runs as characters, each run is a
    character's box; otherwise the widest runs are split until the count fits (touching characters). Rows from the group's ink."""
    out = {}
    groups = [list(range(0, 14)), list(range(14, 18))] if bx[14][0] - bx[13][2] > 0.5 * (bx[13][2] - bx[13][0]) else [list(range(18))]
    for g in groups:
        h = max(bx[p][3] - bx[p][1] for p in g)
        x0, x1 = int(max(0, min(bx[p][0] for p in g) - 0.3 * h)), int(min(im.width, max(bx[p][2] for p in g) + 0.3 * h))
        y0, y1 = int(max(0, min(bx[p][1] for p in g) - 0.1 * h)), int(min(im.height, max(bx[p][3] for p in g) + 0.1 * h))
        cut = im.crop((x0, y0, x1, y1))
        px, W, H = cut.load(), cut.width, cut.height
        vals = sorted(px[x, y] for x in range(0, W, 2) for y in range(0, H, 2))
        thr = (vals[len(vals) // 20] + vals[len(vals) * 19 // 20]) / 2
        # rows of the print: the tallest band of rows with ink, without an underline that spans the whole width
        rows = [sum(px[x, y] < thr for x in range(W)) for y in range(H)]
        ok = [0.02 * W < r < 0.8 * W for r in rows]
        best, cur = (0, 0), None
        for y in range(H + 1):
            if y < H and ok[y]:
                cur = y if cur is None else cur
            elif cur is not None:
                if y - cur > best[1] - best[0]:
                    best = (cur, y)
                cur = None
        ry0, ry1 = best if best[1] - best[0] >= 0.3 * h else (0, H)
        col = [sum(px[x, y] < thr for y in range(ry0, ry1)) for x in range(W)]
        runs, cur = [], None
        for x in range(W + 1):
            if x < W and col[x] > 0.06 * (ry1 - ry0):
                cur = x if cur is None else cur
            elif cur is not None:
                if x - cur >= 0.08 * h:
                    runs.append([cur, x])
                cur = None
        while 0 < len(runs) < len(g):          # touching characters: split the widest run in two
            i = max(range(len(runs)), key=lambda k: runs[k][1] - runs[k][0])
            a_, b_ = runs[i]
            m = min(range(a_ + (b_ - a_) // 3, b_ - (b_ - a_) // 3), key=lambda x: col[x]) if b_ - a_ >= 6 else (a_ + b_) // 2
            runs[i:i + 1] = [[a_, m], [m, b_]]
        if len(runs) != len(g):                # more runs than characters (broken print, neighbours): keep the reader's boxes
            for p in g:
                out[p] = bx[p]
            continue
        for p, (a_, b_) in zip(g, runs):
            out[p] = (x0 + a_ - 1, y0 + ry0 - 1, x0 + b_ + 1, y0 + ry1 + 1)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--stickers')
    ap.add_argument('--labels')
    ap.add_argument('--rejects', required=True)
    ap.add_argument('--skip-samples', default='')
    ap.add_argument('--review')
    ap.add_argument('--marks', help='the page marks as downloaded (needed with --review)')
    ap.add_argument('--boxes-out')
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    rej = set()
    for l in open(a.rejects):
        p = l.split('#')[0].split()
        if len(p) >= 2:
            rej.add((p[0], p[1] if p[1] == '*' else '%02d' % int(p[1])))
    nc = os.path.join(ROOT, 'training', 'never_crop.txt')
    never = {tuple(l.strip().split(',')) for l in open(nc)} if os.path.exists(nc) else set()
    rows = list(csv.DictReader(open(os.path.join(UPS, 'labels.csv'))))
    have = {(r['tracking'], r['source']) for r in rows}
    new, boxes, skipped = [], [], []       # new: (src file, name, char, tracking, pos, source, mark source, kind)
    if a.stickers:
        taken, skip = set(), set(filter(None, a.skip_samples.split(',')))
        for d in sorted(os.listdir(a.stickers)):
            c = os.path.join(a.stickers, d, 'chars')
            m = re.fullmatch(r'(\d{8}-\d{6})_(1Z[0-9A-Z]{16})', d)
            if not m or not os.path.isdir(c) or d in skip:
                continue
            stamp, t = m.groups()
            meta = dict(l.strip().split('=', 1) for l in open(os.path.join(a.stickers, d, 'meta.txt')) if '=' in l)
            if meta.get('truth') != t:
                skipped.append('%s: meta truth is not %s' % (d, t)); continue
            if (t, 'sticker') in have or t in taken:
                skipped.append('%s: %s already has sticker Character Crops' % (d, t)); continue
            if (d, '*') in rej:
                skipped.append('%s: whole sample rejected by eye' % d); continue
            taken.add(t)
            pic, q, size, bx = sticker_boxes(os.path.join(a.stickers, d), t)
            for f in sorted(os.listdir(c)):
                fm = re.fullmatch(r'(\d\d)_([0-9A-Z])\.png', f)
                if not fm or (d, fm.group(1)) in rej or (t, str(int(fm.group(1)))) in never or (t, str(int(fm.group(1))), 'stk') in never:
                    continue
                pos = int(fm.group(1))
                assert t[pos] == fm.group(2), '%s/%s: character %d of %s is %s' % (d, f, pos, t, t[pos])
                new.append((os.path.join(c, f), '%s_%s_%d_%s.png' % (t, stamp, pos, t[pos]), t[pos], t, pos, 'sticker', 'stk', 'stk'))
            if pic and bx:
                fx = fy = 1.0
                if a.boxes_out and not a.dry_run:
                    from PIL import Image
                    im = Image.open(pic)
                    if q and size and (im.width, im.height) != size and (im.height, im.width) == size or (q == 2 and False):
                        # reader_input.jpg is normally the picture as the reader saw it; only an unturned one is turned here (clockwise)
                        im = im.rotate(-90 * q, expand=True)
                        pic = os.path.join(os.path.dirname(os.path.abspath(a.boxes_out)), '%s_turn%d.jpg' % (d, q))
                        im.convert('L').save(pic, quality=92)
                    if size:
                        fx, fy = im.width / size[0], im.height / size[1]
                bx = {p: (b[0] * fx, b[1] * fy, b[2] * fx, b[3] * fy) for p, b in bx.items()}
                if a.boxes_out and not a.dry_run:
                    bx = ink_boxes(im.convert('L'), bx)
                boxes += ['%s|%s|%d|%d,%d,%d,%d|seen' % ((pic, t, p) + tuple(b)) for p, b in sorted(bx.items())]
            else:
                skipped.append('%s: no reader boxes for the number line picture' % d)
    if a.labels:
        for f in sorted(os.listdir(a.labels)):
            fm = re.fullmatch(r'(1Z[0-9A-Z]{16})_(?:.+_)?(\d+)_([0-9A-Z])\.png', f)
            if not fm:
                continue
            t, pos, ch = fm.group(1), int(fm.group(2)), fm.group(3)
            if (t, 'label') in have:
                if '%s: already has label Character Crops' % t not in skipped:
                    skipped.append('%s: already has label Character Crops' % t)
                continue
            if (t, '%02d' % pos) in rej or (t, '*') in rej or (t, str(pos)) in never or (t, str(pos), 'ups') in never:
                continue
            assert t[pos] == ch
            new.append((os.path.join(a.labels, f), f, ch, t, pos, 'label', 'ups', 'ups'))
    by = {}
    for n in new:
        by.setdefault(n[5], []).append(n)
    for src, l in sorted(by.items()):
        print('%s: %d UPS Character Crops of %d numbers' % (src, len(l), len({n[3] for n in l})))
    print('%d rejects listed' % len(rej))
    for s in skipped:
        print('  skipped ' + s)
    if a.boxes_out and not a.dry_run:
        open(a.boxes_out, 'w').write('\n'.join(boxes) + '\n')
        print('%d character boxes -> %s' % (len(boxes), a.boxes_out))
    # A mark key that already carries a mark is never reused (review page audit, Dec 19): the new entry would show the old mark
    # instead of Unconfirmed, and the old green would approve a picture the owner never saw. Checked before anything is written.
    if a.review:
        if not a.marks:
            sys.exit('--marks <downloaded marks> is needed with --review (ArtifactData list marks, out_dir)')
        marked = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
        clash = ['%s %s_%s' % (n[3], n[4], n[6]) for n in new if '%s_%s' % (n[4], n[6]) in marked.get(n[3], {})]
        if clash:
            sys.exit('NOTHING ADDED: the page already holds marks for these keys (ask the owner; the old marks must be cleared first):\n  ' + '\n  '.join(clash[:40]))
    if a.dry_run:
        return
    for n in new:
        shutil.copy(n[0], os.path.join(UPS, n[1]))
    with open(os.path.join(UPS, 'labels.csv'), 'a', newline='') as o:
        # file,char,digit,trusted,agreed_by,source,tracking (trusted 1: the 1Z was proven by ups.com / a barcode)
        csv.writer(o, lineterminator='\n').writerows((n[1], n[2], n[2], 1, 'website' if n[5] == 'sticker' else 'barcode', n[5], n[3]) for n in new)
    if a.review:
        p = os.path.join(a.review, 'crops.json')
        data = json.load(open(p))
        seen = {(e['f'], e['s']) for e in data}
        k = 0
        for n in new:
            if (n[1], n[6]) in seen:
                continue
            data.append({'f': n[1], 'd': n[2], 't': n[3], 'p': n[4], 's': n[6], 'k': n[7], 'nw': 1,
                         'i': base64.b64encode(open(os.path.join(UPS, n[1]), 'rb').read()).decode()})
            k += 1
        shutil.copy(p, p + '.before-ups')
        json.dump(data, open(p, 'w'), separators=(',', ':'))
        print('review page: %d UPS Character Crops appended to %s (number line pictures, yellow boxes, then republish)' % (k, p))


if __name__ == '__main__':
    main()
