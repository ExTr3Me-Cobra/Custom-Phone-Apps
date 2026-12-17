#!/usr/bin/env python3
"""Review page: number line pictures and the yellow digit boxes (owner, Dec 17). Run with python3 -I.

  python3 -I tools/review_numbers.py --boxes <OUT>/digit_boxes.txt --review <scratch review/> [--keep t1,t2]
  python3 -I tools/review_numbers.py --review <scratch review/> --check

digit_boxes.txt comes from gradle CropsFromPhotoTest (path|true number|position|l,t,r,b in full-photo pixels|seen or est).
Per tracking number the photo with the most located ("seen") digits is used: the number line is cut from it (all digit boxes
+ 4% width each side, + 0.6 of the line height above and below) into numbers.json, and every digit's box goes into boxes.json
as fractions of that picture: {tracking: {position: [x0, y0, x1, y1, 1 if estimated else 0]}}.
--keep: tracking numbers whose existing picture stays (their boxes are dropped: no yellow box).
--check: every crops.json entry must have a number line picture (exit 1 otherwise); entries without a box are counted.
"""
import argparse, base64, collections, io, json, os, sys


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--boxes')
    ap.add_argument('--review', required=True)
    ap.add_argument('--keep', default='')
    ap.add_argument('--check', action='store_true')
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
    if a.check and nopic:
        sys.exit(1)


if __name__ == '__main__':
    main()
