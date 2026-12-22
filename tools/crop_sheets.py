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
  RULED-LINE  a dark row nearly all the way across within the top or bottom 5 rows: a ruled line under / over the
              number line got into the cut (export 20261221-1911: 49 such Digit Crops passed the eye pass, owner marked them Red).
  NO-READER   no reader agreed with the digit (kept by the app only on a barcode-proven number): open each one.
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


def ruled(raw):
    """True when one of the top / bottom 5 rows is dark across 70% of the inked columns' span (dark = nearer the darkest than the lightest pixel)."""
    g = np.asarray(raw, dtype=float)
    if g.ndim != 2 or g.shape[0] < 12: return False
    lo, hi = g.min(), g.max()
    if hi - lo < 60: return False
    dark = g < (lo + hi) / 2
    cols = np.where(dark.any(axis=0))[0]
    if len(cols) < 6: return False
    span = dark[:, cols[0]:cols[-1] + 1]
    h = g.shape[0]
    full = [span[y].mean() >= 0.7 and span[y].sum() >= 0.4 * g.shape[1] for y in range(h)]
    blank = [span[y].sum() == 0 for y in range(h)]
    # a digit's own bar (the top of a 7 / 5, the foot of a 2) hangs on to the digit; a ruled line has clear paper between
    for y in range(h - 5, h):
        if full[y] and any(blank[k] for k in range(max(0, y - 6), y)): return True
    for y in range(5):
        if full[y] and any(blank[k] for k in range(y + 1, min(h, y + 7))): return True
    return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('crops')
    ap.add_argument('out')
    ap.add_argument('--repo', default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument('--scale', type=int, default=4)
    ap.add_argument('--rejects', help='file with Digit Crop names rejected by eye (helper agent + Claude), one per line')
    ap.add_argument('--export', help='export name: appends the Digit Cropper Score to training/cropper_score.csv')
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    per = {}
    for n in os.listdir(a.crops):
        m = re.match(r'([0-9A-Z]+)_(?:[0-9]{8}-[0-9]{6}_)?(\d+)_(\d)\.png$', n)   # phone names, and the desktop cutter's (<truth>_<photo>_<pos>_<digit>)
        if m:
            per.setdefault(m.group(1), []).append((int(m.group(2)), int(m.group(3)), n))
    if not per:
        sys.exit('no Digit Crops found in %s (file names <tracking>_<pos>_<digit>.png): nothing to score' % a.crops)
    T = templates(a.repo, set(per))
    flags = []
    # Digit Crops no reader agreed with (app keeps them only on barcode-proven numbers, agreed_by NONE): each one is
    # opened by eye (right digit? cut on the digit?); they point the eye only and do not count in the Digit Cropper Score.
    lab = os.path.join(a.crops, 'labels.csv')
    if os.path.exists(lab):
        with open(lab) as fh:
            for r in csv.DictReader(fh):
                if (r.get('agreed_by') or '').strip().upper() == 'NONE':
                    flags.append('NO-READER %s (no reader agreed with the digit; barcode-proven number)' % r.get('file'))
    bad = set()  # Digit Crop names the flags point at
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
                flags.append('BLANK     %s' % n); bad.add(n)
            elif ruled(raws[i]):
                flags.append('RULED-LINE %s (a dark row nearly all the way across in the top / bottom rows: a ruled line in the cut)' % n); bad.add(n)
            elif i and items[i - 1][0] == pos - 1 and raws[i].shape == raws[i - 1].shape \
                    and np.abs(raws[i] - raws[i - 1]).mean() < 2:
                flags.append('DUP       %s (same as previous)' % n); bad.add(n)
            elif best != d and score[i][best] > own + 2 * MARGIN and i not in side:
                flags.append('MISMATCH  %s looks like %d' % (n, best)); bad.add(n)
        run = []
        for i in range(len(items) + 1):
            if i < len(items) and i in side and (not run or (side[i] == side[run[-1]]
                                                             and items[i][0] == items[run[-1]][0] + 1)):
                run.append(i); continue
            if len(run) >= 2:
                flags.append('OFF-BY-ONE %s positions %d-%d look cut one slot %s' % (
                    t, items[run[0]][0], items[run[-1]][0], 'left' if side[run[0]] < 0 else 'right'))
                bad.update(items[j][2] for j in run)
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
    total = sum(len(v) for v in per.values())
    rej = set()
    if a.rejects:
        rej = {l.strip() for l in open(a.rejects) if l.strip() and not l.startswith('#')}
    wrong = bad | rej
    score = 100.0 * (total - len(wrong)) / max(total, 1)
    text = '%d sheets in %s\n%d flags\n' % (len(per), a.out, len(flags)) + '\n'.join(flags)
    text += ('\nDigit Cropper Score: %.1f%% right (%d Digit Crops, %d flagged by tool, %d rejected by eye, %d bad in all)%s' % (
        score, total, len(bad), len(rej), len(wrong), '' if a.rejects else ' [no --rejects yet: tool flags only]'))
    if a.export:
        trend = os.path.join(a.repo, 'training', 'cropper_score.csv')
        new = not os.path.exists(trend)
        rows = [] if new else [l for l in open(trend).read().splitlines()[1:] if not l.startswith(a.export + ',')]
        rows.append('%s,%d,%d,%d,%d,%.1f' % (a.export, total, len(bad), len(rej), len(wrong), score))
        with open(trend, 'w') as fh:
            fh.write('export,digit_crops,tool_flagged,eye_rejected,bad,score_pct\n' + '\n'.join(rows) + '\n')
        text += '\nTrend (training/cropper_score.csv):\n' + '\n'.join(rows[-6:])
    print(text)
    with open(os.path.join(a.out, 'flags.txt'), 'w') as fh:
        fh.write(text + '\n')


if __name__ == '__main__':
    main()
