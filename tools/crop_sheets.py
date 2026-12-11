#!/usr/bin/env python3
"""Digit Crop review sheets (SOP step 4) + automatic flags. Run with python3 -I.

  python3 -I tools/crop_sheets.py <training_crops folder> <out folder> [--repo <Custom-Phone-Apps>] [--scale 4]

One PNG sheet per label: Digit Crops in position order, sharp pixels (nearest-neighbour), true digit and
position under each. Flags printed (and in <out>/flags.txt), checked by eye before anything is rejected:
  OFF-BY-ONE  a run of 2+ neighbouring crops each matching the digit one slot left/right better than its
              own digit (the Digit Cropper cut one slot off), using per-digit average shapes of the
              repo's real Digit Crops (other packages only).
  MISMATCH    a single crop that matches another digit much better than its own (mis-cut or mis-filed?).
  BLANK/DUP   nearly empty crop, or identical to its neighbour.
Flags only point the eye; a crop is never rejected on a flag alone.
"""
import os, re, sys, csv, argparse
import numpy as np
from PIL import Image, ImageDraw

MARGIN = 0.10   # how much better another digit must match to flag


def load(p):
    a = np.asarray(Image.open(p).convert('L').resize((32, 32)), dtype=np.float32)
    a = a - a.mean()
    n = np.linalg.norm(a)
    return a / n if n > 1e-6 else a


def templates(repo, skip):
    d = os.path.join(repo, 'training', 'real_crops')
    sums, cnt = {}, {}
    with open(os.path.join(d, 'labels.csv')) as fh:
        for r in csv.DictReader(fh):
            if r['tracking'] in skip or not r['digit'].isdigit():
                continue
            p = os.path.join(d, r['file'])
            if not os.path.exists(p):
                continue
            k = int(r['digit'])
            sums[k] = sums.get(k, 0) + load(p)
            cnt[k] = cnt.get(k, 0) + 1
    t = {}
    for k in sums:
        m = sums[k] / cnt[k]
        t[k] = m / (np.linalg.norm(m) or 1)
    return t


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('crops')
    ap.add_argument('out')
    ap.add_argument('--repo', default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument('--scale', type=int, default=4)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    per = {}
    for n in os.listdir(a.crops):
        m = re.match(r'([0-9A-Z]+)_(\d+)_(\d)\.png$', n)
        if m:
            per.setdefault(m.group(1), []).append((int(m.group(2)), int(m.group(3)), n))
    T = templates(a.repo, set(per))
    flags = []
    S = 32 * a.scale
    for t, items in sorted(per.items()):
        items.sort()
        vecs = [load(os.path.join(a.crops, n)) for _, _, n in items]
        raws = [np.asarray(Image.open(os.path.join(a.crops, n)).convert('L'), dtype=np.float32) for _, _, n in items]
        score = [{k: float((v * T[k]).sum()) for k in T} for v in vecs]
        side = {}  # i -> -1/+1 when the crop matches the neighbour slot's digit better
        for i, (pos, d, n) in enumerate(items):
            own = score[i].get(d, 0)
            best = max(score[i], key=score[i].get)
            for s in (-1, 1):
                q = pos + s
                if 0 <= q < len(t) and t[q].isdigit() and int(t[q]) != d \
                        and score[i].get(int(t[q]), 0) > own + MARGIN:
                    side.setdefault(i, s)
            if np.abs(vecs[i]).sum() < 1e-3:
                flags.append('BLANK     %s' % n)
            elif i and items[i - 1][0] == pos - 1 and raws[i].shape == raws[i - 1].shape \
                    and np.abs(raws[i] - raws[i - 1]).mean() < 2:
                flags.append('DUP       %s (same as previous)' % n)
            elif best != d and score[i][best] > own + 2 * MARGIN and i not in side:
                flags.append('MISMATCH  %s looks like %d' % (n, best))
        run = []
        for i in range(len(items) + 1):
            if i < len(items) and i in side and (not run or (side[i] == side[run[-1]]
                                                             and items[i][0] == items[run[-1]][0] + 1)):
                run.append(i); continue
            if len(run) >= 2:
                flags.append('OFF-BY-ONE %s positions %d-%d look cut one slot %s' % (
                    t, items[run[0]][0], items[run[-1]][0], 'left' if side[run[0]] < 0 else 'right'))
            run = [i] if i < len(items) and i in side else []
        # sheet
        cols = min(len(items), 13)
        rows = (len(items) + cols - 1) // cols
        sheet = Image.new('L', (cols * (S + 6) + 6, rows * (S + 22) + 24), 255)
        dr = ImageDraw.Draw(sheet)
        dr.text((6, 4), t, fill=0)
        for i, (pos, d, n) in enumerate(items):
            x, y = 6 + (i % cols) * (S + 6), 22 + (i // cols) * (S + 22)
            im = Image.open(os.path.join(a.crops, n)).convert('L').resize((S, S), Image.NEAREST)
            sheet.paste(im, (x, y))
            dr.text((x + 2, y + S + 3), '%d  p%d' % (d, pos), fill=0)
        sheet.save(os.path.join(a.out, t + '.png'))
    text = '%d sheets in %s\n%d flags\n' % (len(per), a.out, len(flags)) + '\n'.join(flags)
    print(text)
    with open(os.path.join(a.out, 'flags.txt'), 'w') as fh:
        fh.write(text + '\n')


if __name__ == '__main__':
    main()
