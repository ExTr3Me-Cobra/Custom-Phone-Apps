#!/usr/bin/env python3
"""Cropper test cases: the Digit Cropper against boxes placed by hand (training/hand_boxes.csv).

  python3 -I tools/cropper_cases.py --out <new scratch folder> [--photos <private repo>] [--env LR_NO_BOX_LED=1] [--boxes <digit_boxes.txt>]

Every USPS row of training/hand_boxes.csv is a position the tool once cut wrong (the owner marked it Red) and Claude then boxed
by eye; the owner's green mark on the hand recrop makes the box a test case (SOP step 4). This runs the app's cutter
(gradle '*.CropsFromPhotoTest', FORCE=1; never beside another gradle run) on those photos and grades each case:
  RIGHT    the tool's box centre lies inside the hand box and its width is 0.6-1.6x the hand box's
  OFF      a box for that position, but not on the hand box
  MISSING  no box for that position
A regression score for cropper changes on real damaged / hard positions (the Layout Tool cannot judge those: test audit,
Dec 19). Biased toward former failures by construction: read the change between two runs, not the level. UPS rows (1Z)
are counted only; they wait for the UPS cutter work. --boxes grades an existing digit_boxes.txt without running gradle.
"""
import argparse, csv, os, subprocess, sys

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
    res = {'RIGHT': 0, 'OFF': 0, 'MISSING': 0}
    # Fair-test audit (Dec 23): cases on everyday exam packages and on damaged-exam labels are test material: they are
    # counted apart as an unseen check and are never tuned on one by one; only the training-package line is for tuning.
    sys.path.insert(0, os.path.join(ROOT, 'training'))
    from exam_split import is_exam
    dmg = {x['tracking'] for x in csv.DictReader(open(os.path.join(ROOT, 'training', 'real_damaged_test', 'labels.csv')))}
    held = lambda t: is_exam(t) or t in dmg
    part = {False: {'RIGHT': 0, 'OFF': 0, 'MISSING': 0}, True: {'RIGHT': 0, 'OFF': 0, 'MISSING': 0}}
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
        res[g] += 1; part[held(r['tracking'])][g] += 1
        rows.append('%s|%s|%s|%s|%s%s' % (g, r['photo'], r['tracking'], r['position'], '' if t is None else t[1], '|turned' if r['turns'] != '0' else ''))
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
    print('Cropper test cases (hand boxes): %d USPS cases on %d photos (%d on a turned frame); RIGHT %d, OFF %d, MISSING %d%s' % (
        n, len(want) - len(nolist), sum(r['turns'] != '0' for r in usps), res['RIGHT'], res['OFF'], res['MISSING'], ' [' + ' '.join(a.env) + ']' if a.env else ''))
    for hk, nm in ((False, 'training packages (tune on these)'), (True, 'exam packages + damaged-exam labels (unseen check, never tune on a case)')):
        p = part[hk]; print('  %s: RIGHT %d, OFF %d, MISSING %d' % (nm, p['RIGHT'], p['OFF'], p['MISSING']))
    print('not graded: %d UPS (1Z) cases, %d photos not in photos.list, %d cases of final-exam packages left out' % (len(cases) - len(usps), len(nolist), nfe))
    print('per case: %s' % os.path.join(a.out, 'cases.txt'))


if __name__ == '__main__':
    main()
