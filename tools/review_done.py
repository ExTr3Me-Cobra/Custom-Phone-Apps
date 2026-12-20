#!/usr/bin/env python3
"""The owner says the review is finished ("done"). Run with python3 -I.

  first: ArtifactData list, collection `marks`, out_dir <dir>
  python3 -I tools/review_done.py --marks <dir>/marks --review <scratch review/> [--dry-run]

Applies the marks (tools/review_marks.py: Red and Super Red out of training / the damaged exam, owner approvals written), then
prints what is left to do: Unconfirmed count per kind, every Red position that needs a HAND recrop (with its photos from
photos.list: a cases file for tools/hand_crop.py is started, boxes to fill in by eye), typed corrections to apply by hand,
green replacements (cropper test cases), and the Review Guard verdict. Training may start only when nothing is Unconfirmed,
no Red is waiting for a recrop and the guard passes.
"""
import csv
import argparse, collections, json, os, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--marks', required=True)
    ap.add_argument('--review', required=True)
    ap.add_argument('--photos', default='/home/user/labelrescue-photos')
    ap.add_argument('--dry-run', action='store_true')
    ap.add_argument('--marks-age-ok', action='store_true', help='the download is older than an hour and the owner has not marked since')
    a = ap.parse_args()
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import marks_age
    marks_age.check(a.marks, a.marks_age_ok)
    cmd = [sys.executable, '-I', os.path.join(ROOT, 'tools', 'review_marks.py'), '--marks', a.marks, '--review', a.review]
    r = subprocess.run(cmd + (['--dry-run'] if a.dry_run else []))
    if r.returncode:
        sys.exit('review_marks.py failed')
    marks = {f[:-5]: json.load(open(os.path.join(a.marks, f))).get('m', {}) for f in os.listdir(a.marks) if f.endswith('.json')}
    crops = json.load(open(os.path.join(a.review, 'crops.json')))
    photos = collections.defaultdict(list)
    for name in ('photos.list', 'ups.list'):
        p = os.path.join(a.photos, name)
        if os.path.exists(p):
            for line in open(p):
                f = line.strip().split('|')
                if len(f) >= 2:
                    photos[f[1]].append(os.path.join(a.photos, f[0]))
    un = collections.Counter()
    state = collections.defaultdict(dict)            # (t, p) -> source -> mark
    for c in crops:
        t, key = str(c['t']), '%s_%s' % (c['p'], c['s'])
        m = marks.get(t, {}).get(key)
        state[(t, c['p'])][c['s']] = m
        if m is None:
            un[c['k']] += 1
    # Archive entries (Current Model / Current Test) the owner marked Red / Super Red count like page entries: a Red needs its hand recrop
    arch = os.path.join(a.review, 'archive.json')
    for c in (json.load(open(arch)) if os.path.exists(arch) else []):
        m = marks.get(str(c['t']), {}).get('%s_%s' % (c['p'], c['s']))
        if m in ('r', 'x'):
            state[(str(c['t']), c['p'])][c['s']] = m
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import retired_store                                 # Red entries a replacement took off the page (tools/hand_crop.py); durable copy in the repo
    for c in retired_store.load(a.review):
        state[(str(c['t']), c['p'])].setdefault(c['s'], 'r')
    # Marks of entries that are no longer on the page (review_clear.py took trained crops off it) still count for their position:
    # a red position whose replacement the owner marked green earlier is done (Dec 19: after a clear, every old red came back
    # as "needs a hand recrop").
    for (t, p), st in list(state.items()):
        for k, v in marks.get(t, {}).items():
            if k.endswith('!') or '_' not in k:
                continue
            pos, src = k.split('_', 1)
            if pos == str(p) and v in ('g', 'r', 'x'):
                st.setdefault(src, v)
    print('\nUnconfirmed: %s' % (', '.join('%s %d' % kv for kv in sorted(un.items())) or 'none'))
    need, tests, typed = [], [], []
    for (t, p), s in sorted(state.items()):
        vals = set(s.values())
        repl = {k: v for k, v in s.items() if k.startswith('rc') or k.startswith('up')}
        if 'x' in vals:
            continue                                 # Super Red: never again
        if 'r' in vals and 'g' not in vals and not any(v is None for v in repl.values()):
            need.append((t, p))                      # red, and no replacement waiting for the owner
        if any(v == 'g' for v in repl.values()) and any(v == 'r' for k, v in s.items() if k not in repl):
            tests.append((t, p))
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import typed_corrections                         # same folder; an OPEN one (typed character != label) holds training
    trows = typed_corrections.status(marks)
    typed = ['%-8s %s %s -> %s  %s' % (s_, t, k, v, d.split('|')[0]) for t, k, v, s_, d in trows]
    topen = sum(r[3] == 'OPEN' for r in trows)
    print('Red positions that need a hand recrop: %d' % len(need))
    cases = os.path.join(a.review, 'hand_cases.txt')
    # boxes already placed by eye (lines not ending in the l,t,r,b placeholder) are kept; --dry-run writes nothing (audit, Dec 19)
    placed = {}
    if os.path.exists(cases):
        for l in open(cases):
            f = l.strip().split('|')
            if len(f) == 4 and f[3] != 'l,t,r,b':
                placed[(f[1], f[2])] = l.strip()
    with open(os.devnull if a.dry_run else cases, 'w') as o:
        for t, p in need:
            ph = photos.get(t, ['<no archived photo>'])
            o.write(placed.get((t, str(p)), '%s|%s|%d|l,t,r,b' % (ph[0], t, p)) + '\n')
            print('  %s position %d (%d photo(s))' % (t, p, len(photos.get(t, []))))
    if need:
        print('  cases started in %s: place each box by eye, then tools/hand_crop.py' % cases)
    print('Green replacements = cropper test cases: %d' % len(tests))
    for t, p in tests:
        print('  %s position %d' % (t, p))
    print('Typed corrections: %d, open: %d (open = look at the picture, then tools/typed_corrections.py --settle or relabel)' % (len(typed), topen))
    for x in typed:
        print('  ' + x)
    g = subprocess.run([sys.executable, '-I', os.path.join(ROOT, 'training', 'review_guard.py')], capture_output=True, text=True)
    print(g.stdout.strip().split('\n')[0])
    ok = not un and not need and not topen and g.returncode == 0
    print('\nTRAINING MAY START' if ok else '\nNO TRAINING YET')
    sys.exit(0 if ok else 2)


if __name__ == '__main__':
    main()
