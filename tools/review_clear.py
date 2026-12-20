#!/usr/bin/env python3
"""Empty the review page after a training has shipped (owner, Dec 17: "the web app should clear itself"). Run with python3 -I.

  python3 -I tools/review_clear.py --marks <fresh marks dir> --review <scratch review/> [--dry-run]

Removes from crops.json every crop that carries a mark (green = trained / in the exam, Red and Super Red = handled); only Unconfirmed
ones stay. The green ones are not lost to the owner: tools/review_archive.py (run at the end) puts every approved file that is no longer
a page entry into archive.json = the page's Current Model / Current Test lists (owner, Dec 19). Number line pictures and boxes of tracking numbers with no crop left are dropped too. The marks stay in the page's database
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
    ap.add_argument('--marks-age-ok', action='store_true', help='the download is older than an hour and the owner has not marked since')
    a = ap.parse_args()
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import marks_age
    marks_age.check(a.marks, a.marks_age_ok)
    if subprocess.run([sys.executable, '-I', os.path.join(ROOT, 'training', 'review_guard.py')], capture_output=True).returncode:
        sys.exit('Review Guard fails: nothing is cleared')
    marks = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
    cp = os.path.join(a.review, 'crops.json')
    crops = json.load(open(cp))
    mk = lambda c: marks.get(str(c['t']), {}).get('%s_%s' % (c['p'], c['s']))
    # Dec 18: the clear threw away green hand recrops that were in no folder yet (49 positions had to be cut and reviewed again).
    FOLDER = {'usps': 'real_crops', 'exam': 'real_damaged_test', 'ups': 'ups_crops', 'stk': 'ups_crops'}
    lost = []
    for c in crops:
        if mk(c) != 'g':
            continue
        folder = os.path.join(ROOT, 'training', FOLDER[c['k']])
        t, p = str(c['t']), c['p']
        names = [c['f'], '%s_%d_%s.png' % (t, p, t[p]), '%s_hand_%d_%s.png' % (t, p, t[p])]
        if not any(os.path.exists(os.path.join(folder, n)) for n in names) and not any(
                f.startswith(t + '_') and f.endswith('_%d_%s.png' % (p, t[p])) for f in os.listdir(folder)):
            lost.append('%s position %d (%s, %s)' % (t, p, c['k'], c['s']))
    if lost:
        sys.exit('NOTHING CLEARED: %d green entries are in no training / exam folder yet (tools/add_replacements.py, then review_done.py):\n  ' % len(lost) + '\n  '.join(lost[:40]))
    live = {(str(c['t']), c['p'], c['k']) for c in crops if mk(c) in (None, 'g')}
    # a Red whose position has no replacement (waiting or green) stays on the page: it still needs its hand recrop
    keep = [c for c in crops if mk(c) is None or (mk(c) == 'r' and (str(c['t']), c['p'], c['k']) not in live)]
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
            json.dump({k: v for k, v in d.items() if k.split('|')[0] in left}, open(p, 'w'), separators=(',', ':'))
    # nothing is wiped (owner, Dec 19): what left the page is in the archive (Current Model / Current Test / Confirmed)
    if subprocess.run([sys.executable, '-I', os.path.join(ROOT, 'tools', 'review_archive.py'), '--review', a.review, '--marks', a.marks]).returncode:
        sys.exit('review_archive.py failed: do not publish')
    print('publish index.html, crops.json, numbers.json, boxes.json, archive.json')


if __name__ == '__main__':
    main()
