#!/usr/bin/env python3
"""Hand truth for the Layout Tool (training/layout_hand_truth.txt): digit boxes checked by eye, box by box. python3 -I.

  1. python3 -I tools/hand_truth_sheets.py --boxes <digit_boxes.txt of '*.CropsFromPhotoTest' FORCE=1> --out <new scratch folder>
       one sheet per photo: the number line, a ruler in whole-photo pixels, every box with its position and the true digit.
       The boxes are only a starting point (the tool's own): nothing counts until an eye has passed it.
  2. Helper agents open every sheet and return lines   <photo> | ok   or   <photo> | <pos>:<x0>-<x1> <pos>:- ... [y:<y0>-<y1>]
       (x from the ruler; "-" = digit not on the paper or only a fragment). Claude opens every changed sheet + ~10% of the ok ones.
       A sloping line: <pos>:<x0>-<x1>,<y0>-<y1> gives that position its own top / bottom.
  3. python3 -I tools/hand_truth_sheets.py --boxes ... --out <same folder> --fixes <file> [--sheets-again]   applies the lines,
       --sheets-again draws the fixed boxes for the second eye pass (folder check/).
  4. python3 -I tools/hand_truth_sheets.py --boxes ... --out <same folder> --fixes <file> --passed <file of photo names> --write
       appends the photos whose second pass was clean to training/layout_hand_truth.txt (never a photo that is already there).
Full photos stay in the scratch folder; only numbers go to the repo.
"""
import argparse, collections, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRUTH = os.path.join(ROOT, 'training', 'layout_hand_truth.txt')


def load(boxes):
    per = collections.OrderedDict()
    for l in open(boxes):
        f = l.rstrip('\n').split('|')
        if len(f) != 5:
            continue
        d = per.setdefault(f[0], {'truth': f[1], 'b': {}})
        d['b'][int(f[2])] = [int(v) for v in f[3].split(',')]
    return per


def apply(per, fixes):
    changed = set()
    for l in open(fixes):
        if '|' not in l or l.startswith('#'):
            continue
        name, rest = [s.strip() for s in l.split('|', 1)]
        key = next((k for k in per if os.path.basename(k) == name), None)
        if key is None:
            sys.exit('fixes: unknown photo ' + name)
        d = per[key]
        ys = None
        named = []
        for tok in rest.split():
            if tok == 'ok':
                continue
            a, v = tok.split(':')
            if a == 'y':
                ys = [int(x) for x in v.split('-')]
                continue
            p = int(a)
            named.append(p)
            if not 0 <= p < len(d['truth']):
                sys.exit('fixes: %s position %d outside the number' % (name, p))
            changed.add(key)
            if v == '-':
                d['b'][p] = None
                continue
            own = None                       # <pos>:<x0>-<x1>,<y0>-<y1> = this position's own top / bottom (a sloping line)
            if ',' in v:
                v, vy = v.split(',')
                own = [int(x) for x in vy.split('-')]
            x0, x1 = [int(x) for x in v.split('-')]
            if own:
                d['b'][p] = [x0, own[0], x1, own[1]]
                named.remove(p)              # a line-wide y: must not overwrite it
                continue
            old = d['b'].get(p) or next((b for b in d['b'].values() if b), None)
            if old is None and ys is None:
                sys.exit('fixes: %s position %d has no box to take top / bottom from: give y:<y0>-<y1>' % (name, p))
            d['b'][p] = [x0, old[1] if old else 0, x1, old[3] if old else 0]
        if ys:
            changed.add(key)
            for p, b in d['b'].items():      # y: the positions named on this line; a line with only y: = every box
                if b and (not named or p in named):
                    b[1], b[3] = ys
    return changed


def sheet(path, d, out):
    from PIL import Image, ImageDraw
    bs = [b for b in d['b'].values() if b]
    if not bs:
        return False
    im = Image.open(path).convert('RGB')
    l, t, r, b = min(x[0] for x in bs), min(x[1] for x in bs), max(x[2] for x in bs), max(x[3] for x in bs)
    w, h = r - l, b - t
    pitch = w / max(1, len(d['truth']))
    L, T, R, B = max(0, int(l - 3 * pitch)), max(0, int(t - 0.8 * h)), min(im.width, int(r + 3 * pitch)), min(im.height, int(b + 0.8 * h))
    z = max(1, min(8, round(2000 / max(1, R - L))))
    cut = im.crop((L, T, R, B)).resize(((R - L) * z, (B - T) * z), Image.LANCZOS)
    top = 58
    o = Image.new('RGB', (cut.width, cut.height + top + 22), (25, 25, 25))
    o.paste(cut, (0, top))
    dr = ImageDraw.Draw(o)
    step = 5 if pitch < 30 else 10
    for x in range((L // step + 1) * step, R, step):
        big = x % (step * 5) == 0
        dr.line([((x - L) * z, top - (12 if big else 5)), ((x - L) * z, top)], fill=(255, 255, 255))
        if big:
            dr.text(((x - L) * z + 2, top - 24), str(x), fill=(255, 255, 255))
    for p in range(len(d['truth'])):
        bx = d['b'].get(p)
        if not bx:
            continue
        c = (0, 255, 0) if p % 2 == 0 else (255, 160, 0)
        dr.rectangle([((bx[0] - L) * z, (bx[1] - T) * z + top), ((bx[2] - L) * z, (bx[3] - T) * z + top)], outline=c)
        dr.text(((bx[0] - L) * z + 2, 2), '%d' % p, fill=c)
        dr.text(((bx[0] - L) * z + 2, 14), '=%s' % d['truth'][p], fill=(255, 255, 0))
    miss = [str(p) for p in range(len(d['truth'])) if not d['b'].get(p)]
    dr.text((4, cut.height + top + 4), '%s  number %s  y %d-%d  no box: %s' % (os.path.basename(path), d['truth'], t, b, ' '.join(miss) or 'none'), fill=(255, 255, 255))
    o.save(out)
    return True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--boxes', required=True)
    ap.add_argument('--out', required=True)
    ap.add_argument('--fixes')
    ap.add_argument('--sheets-again', action='store_true')
    ap.add_argument('--passed')
    ap.add_argument('--write', action='store_true')
    a = ap.parse_args()
    per = load(a.boxes)
    changed = apply(per, a.fixes) if a.fixes else set()
    if not a.fixes or a.sheets_again:
        folder = os.path.join(a.out, 'check' if a.fixes else 'sheets')
        os.makedirs(folder, exist_ok=True)
        n = sum(sheet(k, d, os.path.join(folder, os.path.splitext(os.path.basename(k))[0] + '.png')) for k, d in per.items())
        print('%d sheets in %s (%d photos, %d changed by the fixes)' % (n, folder, len(per), len(changed)))
    if a.write:
        if not a.passed:
            sys.exit('--write needs --passed <file of photo names whose boxes passed the second eye pass>')
        ok = set(open(a.passed).read().split())
        have = {l.split('|')[0].strip() for l in open(TRUTH) if '|' in l and not l.startswith('#')}
        lines = []
        for k, d in per.items():
            name = os.path.basename(k)
            if name not in ok or name in have:
                continue
            lines.append('%s | %s' % (name, ';'.join(','.join(map(str, d['b'][p])) if d['b'].get(p) else '-' for p in range(len(d['truth'])))))
        with open(TRUTH, 'a') as o:
            o.write(''.join(l + '\n' for l in lines))
        print('%d photos appended to training/layout_hand_truth.txt (%d already there or not passed)' % (len(lines), len(per) - len(lines)))


if __name__ == '__main__':
    main()
