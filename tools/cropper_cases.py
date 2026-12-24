#!/usr/bin/env python3
"""Cropper test cases: the Digit Cropper against boxes placed by hand (training/hand_boxes.csv).

  python3 -I tools/cropper_cases.py --out <new scratch folder> [--photos <private repo>] [--env LR_NO_BOX_LED=1] [--boxes <digit_boxes.txt>]

Every USPS row of training/hand_boxes.csv is a position the tool once cut wrong (the owner marked it Red) and Claude then boxed
by eye; the owner's green mark on the hand recrop makes the box a test case (SOP step 4). This runs the app's cutter
(gradle '*.CropsFromPhotoTest', FORCE=1; never beside another gradle run) on those photos and grades each case:
  RIGHT    the tool's box centre lies inside the hand box and its width is 0.6-1.6x the hand box's
  OFF      a box for that position, but not on the hand box
  MISSING  no box for that position
  CUT BAD  the box is right, but the cut picture is not (Dec 24: 18 of 114 RIGHT boxes gave a Digit Crop with a neighbour's
           sliver, two digits or half a digit): the tool's 32x32 picture is laid over the owner-approved hand recrop of that
           position (best shift and size), and it fails when under 90% of the hand recrop's ink is there (half a digit), under
           85% of its own ink lies on the hand recrop's, or 10% or more of its ink lies left / right of the digit (neighbour)
  A RIGHT case close to those limits carries `look` in cases.txt: Claude opens every one of them (the measure caught 12 of
  the 18 known bad cuts with one false alarm; five more fell in `look`).
A regression score for cropper changes on real damaged / hard positions (the Layout Tool cannot judge those: test audit,
Dec 19). Biased toward former failures by construction: read the change between two runs, not the level. UPS rows (1Z)
are counted only; they wait for the UPS cutter work. --boxes grades an existing digit_boxes.txt without running gradle.
"""
import argparse, csv, glob, os, subprocess, sys


def _ink(im):
    import numpy as np
    a = np.asarray(im.convert('L'), dtype=float) / 255
    lo, hi = np.percentile(a, 2), np.percentile(a, 98)
    if hi - lo < 0.15:
        return np.zeros(a.shape, bool)
    return (hi - a) / (hi - lo) > 0.5


def _dil(m):
    o = m.copy()
    o[1:] |= m[:-1]; o[:-1] |= m[1:]; o[:, 1:] |= m[:, :-1]; o[:, :-1] |= m[:, 1:]
    return o


def picture_grade(tool_png, hand_png):
    """(share of the hand recrop's ink the tool's picture has, share of the tool's ink on the hand recrop's, share of the
    tool's ink left / right of the digit), with the hand recrop laid over the tool's picture at its best shift and size."""
    import numpy as np
    from PIL import Image
    tool, hand = Image.open(tool_png).convert('L').resize((32, 32)), Image.open(hand_png).convert('L').resize((32, 32))
    T = _ink(tool); best = None
    if T.sum() == 0:
        return (0.0, 0.0, 1.0)
    for s in (0.7, 0.8, 0.9, 1.0, 1.1, 1.25, 1.4):
        n = max(8, int(round(32 * s)))
        H0 = _ink(hand.resize((n, n), Image.BILINEAR))
        if H0.sum() == 0:
            continue
        for dx in range(-8, 9):
            for dy in range(-5, 6):
                H = np.zeros((32, 32), bool)
                ox, oy = (32 - n) // 2 + dx, (32 - n) // 2 + dy
                sx0, sy0, ex, ey = max(0, -ox), max(0, -oy), min(n, 32 - ox), min(n, 32 - oy)
                if ex <= sx0 or ey <= sy0:
                    continue
                H[oy + sy0:oy + ey, ox + sx0:ox + ex] = H0[sy0:ey, sx0:ex]
                if H.sum() < 0.9 * H0.sum():
                    continue
                dice = 2 * (T & H).sum() / (T.sum() + H.sum())
                if best is None or dice > best[0]:
                    best = (dice, H)
    if best is None:
        return None
    H = best[1]
    cols = np.where(H.any(0))[0]
    out = T.copy(); out[:, max(0, cols[0] - 1):cols[-1] + 2] = False
    return ((H & _dil(T)).sum() / H.sum(), (T & _dil(H)).sum() / T.sum(), out.sum() / T.sum())

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--out', required=True)
    ap.add_argument('--photos', default='/home/user/labelrescue-photos')
    ap.add_argument('--env', action='append', default=[])
    ap.add_argument('--boxes')
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    cases = [r for r in csv.DictReader(open(os.path.join(ROOT, 'training', 'hand_boxes.csv')))]
    # Final-exam packages (training/final_exam.txt) are never tuned on: their hand boxes are left out of this score.
    fe = set()
    fp = os.path.join(ROOT, 'training', 'final_exam.txt')
    if os.path.exists(fp):
        fe = {l.split('|')[0].split()[0] for l in open(fp) if l.strip() and not l.startswith('#')}
    nfe = sum(r['tracking'] in fe for r in cases)
    cases = [r for r in cases if r['tracking'] not in fe]
    usps = [r for r in cases if not r['tracking'].startswith('1Z')]
    # Turned frames (photo saved sideways, Dec 20): hand boxes and tool boxes are both in the photo's raw pixels, the photo goes
    # goes in with its turns field (the photo as the owner saw it, like the hand box sheet), and an odd turn grades along y (the
    # line runs down the raw photo).
    turns = {(r['photo'], r['tracking']): r['turns'] for r in usps}
    paths = {}
    for l in open(os.path.join(a.photos, 'photos.list')):
        f = l.strip().split('|')
        if len(f) >= 2:
            paths.setdefault((os.path.basename(f[0]), f[1]), f[0])
    lst = os.path.join(a.out, 'cases.list')
    want = sorted({(r['photo'], r['tracking']) for r in usps})
    nolist = [w for w in want if w not in paths]
    with open(lst, 'w') as o:
        for w in want:
            if w in paths:
                o.write('%s|%s%s\n' % (os.path.join(a.photos, paths[w]), w[1], '' if turns[w] == '0' else '|' + turns[w]))
    boxes = a.boxes
    if not boxes:
        env = dict(os.environ, PHOTOS=lst, OUT=os.path.join(a.out, 'cut'), FORCE='1')
        for e in a.env:
            k, v = e.split('=', 1); env[k] = v
        r = subprocess.run(['./gradlew', ':mltools:test', '--tests', '*.CropsFromPhotoTest', '--rerun', '-q'], cwd=ROOT, env=env, capture_output=True, text=True)
        if r.returncode:
            sys.exit('cutter failed:\n' + (r.stdout + r.stderr)[-1500:])
        boxes = os.path.join(a.out, 'cut', 'digit_boxes.txt')
    tool = {}
    for l in open(boxes):
        f = l.strip().split('|')
        if len(f) >= 4:
            tool[(os.path.basename(f[0]), f[1], f[2])] = ([int(v) for v in f[3].split(',')], f[4] if len(f) > 4 else '')
    res = {'RIGHT': 0, 'CUT BAD': 0, 'OFF': 0, 'MISSING': 0}
    looks = nopic = 0; cutdir = os.path.dirname(boxes)
    # Fair-test audit (Dec 23): cases on everyday exam packages and on damaged-exam labels are test material: they are
    # counted apart as an unseen check and are never tuned on one by one; only the training-package line is for tuning.
    sys.path.insert(0, os.path.join(ROOT, 'training'))
    from exam_split import is_exam
    dmg = {x['tracking'] for x in csv.DictReader(open(os.path.join(ROOT, 'training', 'real_damaged_test', 'labels.csv')))}
    held = lambda t: is_exam(t) or t in dmg
    part = {False: dict(res), True: dict(res)}
    rows = []
    for r in usps:
        if (r['photo'], r['tracking']) not in paths:
            continue
        h = [int(r[k]) for k in ('left', 'top', 'right', 'bottom')]
        t = tool.get((r['photo'], r['tracking'], r['position']))
        if t is None:
            g = 'MISSING'
        else:
            b = t[0]; cx, cy = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
            ax = 1 if int(r['turns']) % 2 else 0
            wr = (b[2 + ax] - b[ax]) / max(1, h[2 + ax] - h[ax])
            g = 'RIGHT' if h[0] <= cx <= h[2] and h[1] <= cy <= h[3] and 0.6 <= wr <= 1.6 else 'OFF'
        note = ''
        if g == 'RIGHT':
            # The cut picture itself against the owner-approved hand recrop of this position (same file name in its folder).
            tr, ps = r['tracking'], r['position']
            tp = glob.glob(os.path.join(cutdir, '%s_%s_%s_?.png' % (tr, os.path.splitext(r['photo'])[0], ps)))
            hp = [x for d in ('real_crops', 'real_damaged_test') for x in glob.glob(os.path.join(ROOT, 'training', d, '%s_%s_?.png' % (tr, ps)))]
            pg = picture_grade(tp[0], hp[0]) if tp and hp else None
            if pg is None:
                nopic += 1; note = '|no picture grade'
            else:
                if pg[0] < 0.90 or pg[1] < 0.85 or pg[2] >= 0.10:
                    g = 'CUT BAD'
                elif pg[0] < 0.96 or pg[1] < 0.93 or pg[2] >= 0.03:
                    looks += 1; note = '|look'
                note += '|has %.2f own %.2f side %.2f' % pg
        res[g] += 1; part[held(r['tracking'])][g] += 1
        rows.append('%s|%s|%s|%s|%s%s%s' % (g, r['photo'], r['tracking'], r['position'], '' if t is None else t[1], '|turned' if r['turns'] != '0' else '', note))
    open(os.path.join(a.out, 'cases.txt'), 'w').write('\n'.join(rows) + '\n')
    # The cut itself (digit_cuts.txt, Dec 20): how far its left / right side lies from the hand box's, as a share of the hand box's width.
    cp = os.path.join(os.path.dirname(boxes), 'digit_cuts.txt')
    if os.path.exists(cp):
        cuts = {}
        for l in open(cp):
            f = l.strip().split('|')
            cuts[(os.path.basename(f[0]), f[1], f[2])] = [int(v) for v in f[3].split(',')]
        errs, verr, lines = [], [], []; nocut = 0
        for r in usps:
            c = cuts.get((r['photo'], r['tracking'], r['position']))
            if c is None:
                nocut += 1
                continue
            hb = [int(r[k]) for k in ('left', 'top', 'right', 'bottom')]
            ax = 1 if int(r['turns']) % 2 else 0
            w = max(1, hb[2 + ax] - hb[ax])
            el, er = (c[ax] - hb[ax]) / w, (c[2 + ax] - hb[2 + ax]) / w
            # Top / bottom (Dec 22): as a share of the hand box's height, along the other axis.
            hh = max(1, hb[3 - ax] - hb[1 - ax])
            et, eb = (c[1 - ax] - hb[1 - ax]) / hh, (c[3 - ax] - hb[3 - ax]) / hh
            errs.append(max(abs(el), abs(er))); verr.append(max(abs(et), abs(eb)))
            lines.append('%s|%s|%s|%+.2f|%+.2f|%+.2f|%+.2f' % (r['photo'], r['tracking'], r['position'], el, er, et, eb))
        open(os.path.join(a.out, 'cut_sides.txt'), 'w').write('\n'.join(lines) + '\n')
        if errs:
            print('cases without a cut (not in the two lines below; a change in this count changes what they average over): %d' % nocut)
            print('cut sides against the hand boxes (%d cases): worse side off by more than 15%% of the digit width: %d, more than 25%%: %d, mean %.0f%%'
                  % (len(errs), sum(e > 0.15 for e in errs), sum(e > 0.25 for e in errs), 100 * sum(errs) / len(errs)))
            print('cut top / bottom against the hand boxes: worse end off by more than 15%% of the digit height: %d, more than 25%%: %d, mean %.0f%%'
                  % (sum(e > 0.15 for e in verr), sum(e > 0.25 for e in verr), 100 * sum(verr) / len(verr)))
    n = sum(res.values())
    print('Cropper test cases (hand boxes): %d USPS cases on %d photos (%d on a turned frame); RIGHT %d, CUT BAD %d, OFF %d, MISSING %d%s' % (
        n, len(want) - len(nolist), sum(r['turns'] != '0' for r in usps), res['RIGHT'], res['CUT BAD'], res['OFF'], res['MISSING'], ' [' + ' '.join(a.env) + ']' if a.env else ''))
    for hk, nm in ((False, 'training packages (tune on these)'), (True, 'exam packages + damaged-exam labels (unseen check, never tune on a case)')):
        p = part[hk]; print('  %s: RIGHT %d, CUT BAD %d, OFF %d, MISSING %d' % (nm, p['RIGHT'], p['CUT BAD'], p['OFF'], p['MISSING']))
    print('RIGHT cases to open by eye (`look` in cases.txt, close to the picture limits): %d; RIGHT without a picture grade (no cut picture or no approved hand recrop): %d' % (looks, nopic))
    print('not graded: %d UPS (1Z) cases, %d photos not in photos.list, %d cases of final-exam packages left out' % (len(cases) - len(usps), len(nolist), nfe))
    print('per case: %s' % os.path.join(a.out, 'cases.txt'))


if __name__ == '__main__':
    main()
