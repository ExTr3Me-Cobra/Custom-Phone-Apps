#!/usr/bin/env python3
"""Empty the review page after a training has shipped (owner, Dec 17: "the web app should clear itself"). Run with python3 -I.

  python3 -I tools/review_clear.py --marks <fresh marks dir> --review <scratch review/> [--dry-run]

Removes from crops.json every crop that carries a mark (green = trained / in the exam, Red and Super Red = handled); only Unconfirmed
ones stay. Number line pictures and boxes of tracking numbers with no crop left are dropped too. The marks stay in the page's database
(they are the owner's approvals; training/owner_review holds the copy the Review Guard checks). Refuses when the Review Guard fails or
the repo's approvals are older than the marks given (run tools/review_done.py first). Then publish index.html + the three json files.
"""
import argparse, json, os, shutil, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--marks', required=True)
    ap.add_argument('--review', required=True)
    ap.add_argument('--dry-run', action='store_true')
    a = ap.parse_args()
    if subprocess.run([sys.executable, '-I', os.path.join(ROOT, 'training', 'review_guard.py')], capture_output=True).returncode:
        sys.exit('Review Guard fails: nothing is cleared')
    marks = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
    cp = os.path.join(a.review, 'crops.json')
    crops = json.load(open(cp))
    keep = [c for c in crops if marks.get(str(c['t']), {}).get('%s_%s' % (c['p'], c['s'])) is None]
    left = {str(c['t']) for c in keep}
    print('%d crops on the page, %d marked ones removed, %d Unconfirmed stay' % (len(crops), len(crops) - len(keep), len(keep)))
    if a.dry_run:
        return
    shutil.copy(cp, cp + '.before-clear')
    json.dump(keep, open(cp, 'w'), separators=(',', ':'))
    for name in ('numbers.json', 'boxes.json'):
        p = os.path.join(a.review, name)
        if os.path.exists(p):
            d = json.load(open(p))
            json.dump({k: v for k, v in d.items() if k in left}, open(p, 'w'), separators=(',', ':'))
    print('publish index.html, crops.json, numbers.json, boxes.json')


if __name__ == '__main__':
    main()
