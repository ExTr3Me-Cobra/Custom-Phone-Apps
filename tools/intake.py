#!/usr/bin/env python3
"""SOP steps 1-3 in one command: unpack, summarise, flag. Run with python3 -I.

  python3 -I tools/intake.py <export folder | part zips...> [--out <folder>] [--repo <Custom-Phone-Apps>]

Zip parts are unzipped into one new folder (--out, default: next to the first zip). Prints only:
README counts, a flags table (one line per problem scan), crops already known, photos.list lines,
DataMatrix Crop names, suggested cases.txt lines. Everything is also written to <export>/intake.txt.
Untrusted data: this script only reads it; it never executes anything from the export.
"""
import shutil
import os, re, sys, zipfile, csv, argparse

SLOW_ANY = 120.0
SLOW_USER = 60.0
SURE = 90



def looks_like_screenshot(path):
    """Phone screens are 19.5:9 or taller (long/short >= 2.0); camera photos are 4:3 or 16:9 (<= 1.78).
    App screenshots must never reach tests or training (owner, Dec 13)."""
    try:
        from PIL import Image
        with Image.open(path) as im:
            w, h = im.size
        return max(w, h) / max(1, min(w, h)) >= 2.0
    except Exception:
        return False

def unpack(paths, out):
    if len(paths) == 1 and os.path.isdir(paths[0]):
        return paths[0]
    out = out or os.path.splitext(paths[0])[0].split('.part')[0] + '-x'
    os.makedirs(out, exist_ok=True)
    for p in sorted(paths):
        with zipfile.ZipFile(p) as z:
            for n in z.namelist():
                t = os.path.realpath(os.path.join(out, n))
                if not t.startswith(os.path.realpath(out) + os.sep):
                    sys.exit('unsafe path in zip: ' + n)
            z.extractall(out)
    return out


def digits(s):
    return re.sub(r'[^0-9A-Z]', '', s or '')


def parse_report(text):
    scans = []
    for block in re.split(r'^=== Scan ', text, flags=re.M)[1:]:
        lines = block.splitlines()
        s = {'id': lines[0].split(' ')[0], 'cands': [], 'raw': block}
        for ln in lines:
            m = re.match(r'app (\d[\d.]*) ', ln)
            if m: s['app'] = m.group(1)
            m = re.search(r'· ([0-9.]+)s$', ln)
            if m and ln.startswith('frames'): s['time'] = float(m.group(1))
            m = re.match(r'  \d+\. ([0-9A-Z ]+?)\s+(\d+)%', ln)
            if m: s['cands'].append((digits(m.group(1)), int(m.group(2))))
            m = re.match(r'answer by frames: .*?\d+: ([0-9A-Z ]+?)\s+(\d+)%\s*$', ln)   # the last (final) one
            if m: s['byframes'] = (digits(m.group(1)), int(m.group(2)))
            m = re.match(r'REAL NUMBER: ([0-9A-Z ]+)', ln)
            if m: s['real'] = digits(m.group(1))
            if ln.startswith('scan path:'): s['path'] = ln.split(':', 1)[1].strip()
            if ln.startswith('UPS:'): s['ups'] = True
            if re.search(r'not possible', ln, re.I): s['notpossible'] = True
            if 'user mode' in ln.lower(): s['user'] = True
        if not s['cands'] and s.get('byframes'):   # confirmed before the result screen: the report has no candidate list
            s['cands'] = [s['byframes']]
        scans.append(s)
    return scans


def flags_for(s):
    f = []
    real, c = s.get('real'), s['cands']
    if not real:
        f.append('no real number')
    elif not c and s.get('path') == 'full decode':
        pass   # a whole barcode read confirmed before the result screen: no candidate list in the report
    elif not c:
        f.append('no candidates' + (' (UPS only)' if s.get('ups') else ''))
    else:
        top, pct = c[0]
        if top != real:
            f.append('WRONG top')
            if pct >= SURE: f.append('CONFIDENT-WRONG %d%%' % pct)
            ranks = [i + 1 for i, (n, _) in enumerate(c) if n == real]
            f.append('true at #%d' % ranks[0] if ranks else 'true NOT ranked')
        elif pct < SURE:
            f.append('right but unsure %d%%' % pct)
    t = s.get('time', 0)
    if t > SLOW_ANY or (s.get('user') and t > SLOW_USER): f.append('SLOW %.0fs' % t)
    if s.get('notpossible'): f.append('"not possible"')
    return f


def known_trackings(repo):
    known = set()
    for p in ('training/real_crops/labels.csv', 'training/real_damaged_test/labels.csv'):
        try:
            with open(os.path.join(repo, p)) as fh:
                for r in csv.DictReader(fh): known.add(r.get('tracking', ''))
        except FileNotFoundError:
            pass
    return known


def log_lines(ex):
    """Every line of the export's text logs (not the Digit Crops), for the checklist below."""
    for root, _, files in os.walk(ex):
        if 'training_crops' in root: continue
        for n in files:
            if n.endswith('.txt') and n != 'intake.txt':
                try:
                    with open(os.path.join(root, n), encoding='utf-8', errors='replace') as fh:
                        yield from fh
                except OSError:
                    pass


def battery_check(ex, p):
    """Battery recorder (owner, Dec 22: "works better at high battery, crashes more when low"): the battery readings in
    crash records against those in the scans' own start / end lines."""
    groups = {'crash records': [], 'scans': []}
    for root, _, files in os.walk(ex):
        if 'training_crops' in root: continue
        for n in files:
            if not n.endswith('.txt') or n == 'intake.txt': continue
            crash = 'crash' in root.lower() or 'crash' in n.lower() or 'hang' in n.lower()
            try:
                with open(os.path.join(root, n), encoding='utf-8', errors='replace') as fh:
                    for line in fh:
                        for m in re.finditer(r'battery (-?\d+)% (charging|not charging)(?:, (-?\d+(?:\.\d+)?) C)?(?:, (\d+) mV)?, power saver (ON|off)', line):
                            groups['crash records' if crash else 'scans'].append(
                                (int(m.group(1)), m.group(2) == 'charging', float(m.group(3)) if m.group(3) else None, m.group(5) == 'ON'))
            except OSError:
                pass
    if not any(groups.values()):
        p('  battery recorder: no battery readings (app older than build 587?)')
        return
    for k, v in groups.items():
        if not v:
            p('  battery, %s: none' % k); continue
        lv = sorted(x[0] for x in v); tp = sorted(x[2] for x in v if x[2] is not None)
        p('  battery, %s: %d readings, level lowest %d%% / median %d%% / highest %d%%, under 30%%: %d, power saver ON: %d, charging: %d%s' % (
            k, len(v), lv[0], lv[len(lv) // 2], lv[-1], sum(x < 30 for x in lv), sum(x[3] for x in v), sum(x[1] for x in v),
            ', warmest %.1f C' % tp[-1] if tp else ''))
    p('  battery: compare the two lines by eye (few crashes = no proof either way; say so to the owner)')


def next_export_checklist(ex, scans, per, p):
    """Audit S2: the "check in the next export" items in one block, with the numbers a script can find."""
    stages, phase1, heat = {}, {}, []
    tm_wait, tm_run, tp_done, tp_wait, tp_fail = [], [], [], [], []
    for line in log_lines(ex):
        if 'text model times (wait for a free copy vs run): ' in line:
            for m in re.finditer(r'waited (\d+(?:\.\d+)?) s, ran (\d+(?:\.\d+)?) s', line):
                tm_wait.append(float(m.group(1))); tm_run.append(float(m.group(2)))
        m = re.search(r'Training pass (?:done|stopped) after (\d+(?:\.\d+)?) s', line)
        if m: tp_done.append(float(m.group(1)))
        m = re.search(r"waited (\d+(?:\.\d+)?) s for older scans' Training Passes", line)
        if m: tp_wait.append(float(m.group(1)))
        if 'training pass failed' in line or 'training pass: out of memory' in line: tp_fail.append(line.strip()[:160])
        if 'stage times (summed over workers): ' in line or 'time by stage (summed over' in line:
            body = line.split(': ', 1)[-1]
            for m in re.finditer(r'([A-Za-z][^,]*?) (\d+(?:\.\d+)?) s\b', body):
                stages[m.group(1).strip()] = stages.get(m.group(1).strip(), 0) + float(m.group(2))
        elif 'phase 1 reader times' in line:
            for m in re.finditer(r'(\d+:\w+) (\d+) ms', line):
                phase1.setdefault(m.group(1), []).append(int(m.group(2)))
        elif re.search(r'\b(heat|thermal)\b', line, re.I) and len(heat) < 3:
            heat.append(line.strip()[:160])
    p('\nNEXT EXPORT CHECKLIST (CLAUDE.md "Check in the next export"; numbers where a script can find them):')
    tot = sum(stages.values())
    if tot:
        top = sorted(stages.items(), key=lambda kv: -kv[1])[:8]
        p('  stage shares (summed over logged scans): ' + ', '.join('%s %.0f%%' % (k, 100 * v / tot) for k, v in top))
    else:
        p('  stage shares: no stage-time lines found')
    if phase1:
        p('  phase 1 reader times, median ms (audit A7): ' + ', '.join(
            '%s %d (n=%d)' % (k, sorted(v)[len(v) // 2], len(v)) for k, v in sorted(phase1.items())))
    else:
        p('  phase 1 reader times: none logged (app older than the A7 log line?)')
    times = sorted(s.get('time', 0) for s in scans if s.get('time'))
    if times:
        p('  scan time median %.1f s, slowest %.1f s (%d scans)' % (times[len(times) // 2], times[-1], len(times)))
    n = sum(len(v) for v in per.values())
    p('  Digit Crops: %d from %d packages (trim: fewer than half of last export\'s count is a warning)' % (n, len(per)))
    p('  heat lines: ' + (' | '.join(heat) if heat else 'none found'))
    battery_check(ex, p)
    if tm_run:
        p('  text model times (audit A5): waited %.1f s vs ran %.1f s in total (%d lines)' % (sum(tm_wait), sum(tm_run), len(tm_run)))
    else:
        p('  text model times: none logged')
    med = lambda v: sorted(v)[len(v) // 2]
    p('  background Training Pass: %d ended (median %.1f s), %d waited for older passes (median %.1f s), %d failed%s' % (
        len(tp_done), med(tp_done) if tp_done else 0, len(tp_wait), med(tp_wait) if tp_wait else 0, len(tp_fail),
        (': ' + ' | '.join(tp_fail[:2])) if tp_fail else ''))
    for name in ('speed_check.txt', 'training_passes.txt'):
        hits = [os.path.join(r, name) for r, _, fs in os.walk(ex) if name in fs]
        p('  %s: %s' % (name, hits[0][len(ex):].lstrip('/') if hits else 'not in export'))
    p('  ups_crops/ present: %s' % ('yes' if any('ups_crops' in r for r, _, _ in os.walk(ex)) else 'no'))
    n = sum(len(fs) for r, _, fs in os.walk(ex) if 'sticker_samples' in r)
    p('  sticker_samples/: %d file(s)%s' % (n, '' if n else '  <-- NONE: every UPS Sticker read in Developer Mode should save one (app 535+); ask the owner if he scanned stickers'))
    # Dual-label sign (owner, Dec 16): a 26-digit USPS number starting 9261 29 = a UPS label. Watched every export.
    def ups_marked(s):
        return bool(s.get('ups')) or re.search(r'sure\s*post|ground\s*saver|mail\s*innovations|(?<![0-9A-Za-z])1Z[0-9A-Z]{6}', s.get('raw', ''), re.I) is not None
    real = [s for s in scans if s.get('real')]
    if not real:  # Export Last Label: no training report, the one scan's own report/<id>.txt instead
        for r, _, fs in os.walk(ex):
            if os.path.basename(r) != 'report': continue
            for f in fs:
                if not f.endswith('.txt'): continue
                raw = open(os.path.join(r, f), errors='replace').read()
                m = re.search(r'^REAL NUMBER: ([0-9 ]+)', raw, re.M)
                if m: real.append({'id': f[:-4], 'real': m.group(1).replace(' ', ''), 'raw': raw,
                                   'ups': re.search(r'^UPS(?: REAL NUMBER)?: 1Z', raw, re.M) is not None})
    start = [s for s in real if len(s['real']) == 26 and s['real'].startswith('926129')]
    no_ups = [s['id'] for s in start if not ups_marked(s)]
    other = [s['id'] + ' ' + s['real'][:6] for s in real if ups_marked(s) and s not in start]
    p('  9261 29 dual-label sign: %d scan(s) with that start, %d of them with a UPS mark in the report%s%s' % (
        len(start), len(start) - len(no_ups),
        ('; NO UPS MARK (look at the photo: rule broken, or UPS side destroyed?): ' + ', '.join(no_ups)) if no_ups else '',
        ('; UPS mark with ANOTHER start (look: rule too narrow?): ' + ', '.join(other)) if other else ''))
    p('  by eye: Digit Cropper Score trend, Early Website Check time + no wrong takes, UPS sticker answers + ups.com page'
      ' detection (web test log), 0139-like labels give Digit Crops')


def archive(ex, repo, scans, p):
    """Audit S3: SOP step 2 copies into the private photo repo (no commit). Numbers only from each scan's own REAL NUMBER."""
    stamp = re.sub(r'.*?(\d{8}-\d{4}).*', r'\1', os.path.basename(ex.rstrip('/')))
    assert re.fullmatch(r'\d{8}-\d{4}', stamp), 'export folder name needs a YYYYMMDD-HHMM stamp: ' + stamp
    byid = {s['id']: s.get('real', '') for s in scans}
    def copy(src, dst):
        if os.path.islink(src) or not os.path.isfile(src): return False
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        if os.path.exists(dst): return False
        shutil.copyfile(src, dst); return True
    n = 0
    for root, dirs, files in os.walk(ex):
        rel = os.path.relpath(root, ex)
        if rel.split(os.sep)[0] in ('report_photos',): dirs[:] = []; continue
        dirs[:] = [d for d in dirs if not os.path.islink(os.path.join(root, d))]
        for f in files:
            if f in ('diagnostic_log.txt', 'intake.txt') and rel == '.': continue
            n += copy(os.path.join(root, f), os.path.join(repo, 'exports', stamp, rel, f))
    p('ARCHIVE: %d export files -> exports/%s/' % (n, stamp))
    plist = os.path.join(repo, 'photos.list')
    have = set(l.split('|')[0] for l in open(plist)) if os.path.exists(plist) else set()
    add = []; nophoto = []
    pdir = os.path.join(ex, 'report_photos')
    if os.path.isdir(pdir):
        for f in sorted(os.listdir(pdir)):
            src = os.path.join(pdir, f)
            if looks_like_screenshot(src): p('  skipped (screen-shaped): ' + f); continue
            rel = 'photos/%s/%s' % (stamp, f)
            copy(src, os.path.join(repo, rel))
            if rel not in have: add.append('%s|%s' % (rel, byid.get(os.path.splitext(f)[0], '')))
    kdir = os.path.join(ex, 'sticker_samples')
    if os.path.isdir(kdir):
        for smp in sorted(os.listdir(kdir)):
            sd = os.path.join(kdir, smp)
            if os.path.islink(sd) or not os.path.isdir(sd): continue
            for root, dirs, files in os.walk(sd):
                dirs[:] = [d for d in dirs if not os.path.islink(os.path.join(root, d))]
                for f in files:
                    copy(os.path.join(root, f), os.path.join(repo, 'stickers', stamp, smp, os.path.relpath(root, sd), f))
            truth = ''
            try:
                for line in open(os.path.join(sd, 'meta.txt')):
                    if line.startswith('truth='): truth = line.strip().split('=', 1)[1]
            except FileNotFoundError:
                pass
            rel = 'stickers/%s/%s/photo.jpg' % (stamp, smp)
            # Listed only when the sticker photo itself was saved (export 20261222-1655: the camera had closed on the live
            # read, every sample held reader_input.jpg only, and 12 lines pointing at a missing photo.jpg were written).
            if not os.path.exists(os.path.join(sd, 'photo.jpg')):
                if truth: nophoto.append(smp)
                continue
            if truth and re.fullmatch(r'1Z[0-9A-Z]{16}', truth) and rel not in have: add.append('%s|%s' % (rel, truth))
    if add:
        with open(plist, 'a') as fh: fh.write('\n'.join(add) + '\n')
    p('  photos.list: %d lines added (%d without a number)' % (len(add), sum(1 for l in add if l.endswith('|'))))
    if nophoto: p('  sticker samples without photo.jpg (reader_input.jpg only; not listed): %d' % len(nophoto))
    sdir = os.path.join(ex, 'scan_crops')
    dm = 0
    if os.path.isdir(sdir):
        for f in sorted(os.listdir(sdir)):
            truth = byid.get(f.split('_')[0])
            if '_datamatrix' in f and truth:
                dm += copy(os.path.join(sdir, f), os.path.join(repo, 'datamatrix', truth + '_' + f.rsplit('_', 1)[-1]))
    p('  Data Matrix Crops: %d -> datamatrix/ (only scans with a REAL NUMBER)' % dm)
    p('  not committed: review, then commit + push the private repo')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('paths', nargs='+')
    ap.add_argument('--out')
    ap.add_argument('--archive', metavar='PRIVATE_REPO', help='SOP step 2: copy into the private photo repo (no commit)')
    ap.add_argument('--repo', default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    a = ap.parse_args()
    ex = unpack(a.paths, a.out)
    out = []
    p = out.append
    p('export: ' + ex)
    try:
        p(''.join(open(os.path.join(ex, 'README.txt')).readlines()[:3]).strip())
    except FileNotFoundError:
        p('README.txt missing')
    rep = os.path.join(ex, 'training_report.txt')
    scans = parse_report(open(rep).read()) if os.path.exists(rep) else []
    right = sum(1 for s in scans if s.get('real') and s['cands'] and s['cands'][0][0] == s['real'])
    p('scans %d, top answer right %d, with real number %d' % (len(scans), right, sum(1 for s in scans if s.get('real'))))
    p('\nFLAGS (scan | app | time | path | flags | real | top):')
    flagged = []
    for s in scans:
        f = flags_for(s)
        if f:
            flagged.append((s, f))
            top = '%s %d%%' % s['cands'][0] if s['cands'] else '-'
            p('  %s | %s | %.1fs | %s | %s | %s | %s' % (s['id'], s.get('app', '?'), s.get('time', 0),
              s.get('path', '?'), '; '.join(f), s.get('real', '?'), top))
    if not flagged: p('  none')

    # Digit Crops: per tracking counts, already-known packages, name/number mismatches
    cdir = os.path.join(ex, 'training_crops')
    known = known_trackings(a.repo)
    per = {}
    bad = []
    if os.path.isdir(cdir):
        for n in os.listdir(cdir):
            m = re.match(r'([0-9A-Z]+)_(\d+)_(\d)\.png$', n)
            if not m:
                if n.endswith('.png'): bad.append(n + ' (name)')
                continue
            t, pos, d = m.group(1), int(m.group(2)), m.group(3)
            per.setdefault(t, []).append(pos)
            if pos >= len(t) or t[pos] != d: bad.append(n + ' (digit != number)')
    p('\nDIGIT CROPS: %d packages, %d crops; %d packages already in repo' % (
        len(per), sum(len(v) for v in per.values()), sum(1 for t in per if t in known)))
    for t, v in sorted(per.items()):
        miss = sorted(set(range(len(t))) - set(v))
        dup = len(v) - len(set(v))
        if dup or (miss and len(miss) < len(t)):
            p('  %s: %d crops, missing positions %s%s' % (t, len(v), miss[:12], ', %d duplicates' % dup if dup else ''))
    for b in bad[:20]: p('  bad: ' + b)

    # photos.list lines (number only from that scan's own REAL NUMBER)
    pdir = os.path.join(ex, 'report_photos')
    byid = {s['id']: s.get('real', '') for s in scans}
    stamp = re.sub(r'.*?(\d{8}-\d{4}).*', r'\1', os.path.basename(ex.rstrip('/')))
    if os.path.isdir(pdir):
        p('\nPHOTOS.LIST lines (photos/<export>/...):')
        for n in sorted(os.listdir(pdir)):
            if looks_like_screenshot(os.path.join(pdir, n)):
                p('  SKIP (screen-shaped, likely an app screenshot; never in photos.list): %s' % n)
                continue
            p('  photos/%s/%s|%s' % (stamp, n, byid.get(os.path.splitext(n)[0], '')))

    sdir = os.path.join(ex, 'scan_crops')
    if os.path.isdir(sdir):
        dm = sorted(n for n in os.listdir(sdir) if '_datamatrix' in n)
        p('\nDATAMATRIX CROPS -> datamatrix/<truth>_<n>.png: %d' % len(dm))
        for n in dm:
            sid = n.split('_')[0]
            p('  %s -> %s' % (n, (byid.get(sid) or '?') + '_' + n.rsplit('_', 1)[-1]))

    # UPS sticker samples (Developer Mode "Collect UPS stickers"): archive to the private repo stickers/<export>/
    kdir = os.path.join(ex, 'sticker_samples')
    if os.path.isdir(kdir):
        rows = []
        for n in sorted(os.listdir(kdir)):
            meta = {}
            try:
                for line in open(os.path.join(kdir, n, 'meta.txt')):
                    if '=' in line:
                        k, v = line.rstrip('\n').split('=', 1); meta[k] = v
            except FileNotFoundError:
                pass
            rows.append((n, meta))
        checked = [m for _, m in rows if m.get('truth')]
        p('\nUPS STICKER SAMPLES -> stickers/%s/: %d (%d checked 1Z); reader right %d, wrong %d, none %d; live right %d, wrong %d' % (
            stamp, len(rows), len(checked),
            sum(1 for m in checked if m.get('reader_right') == 'true'), sum(1 for m in checked if m.get('reader_right') == 'false'),
            sum(1 for m in checked if m.get('reader_answer') == 'none'),
            sum(1 for m in checked if m.get('live_right') == 'true'), sum(1 for m in checked if m.get('live_right') == 'false')))
        for n, m in rows:
            p('  %s | truth %s | reader %s | live %s | crops %s | tags %s | note %s' % (n, m.get('truth') or '?', m.get('reader_answer', '?'),
              m.get('live_answer', '?'), m.get('character_crops', '?'), m.get('tags') or '-', m.get('note') or '-'))
            if m.get('truth') and os.path.exists(os.path.join(kdir, n, 'photo.jpg')): p('    photos.list: stickers/%s/%s/photo.jpg|%s' % (stamp, n, m['truth']))
            elif m.get('truth'): p('    no photo.jpg (the sticker picture is reader_input.jpg): not for photos.list')

    next_export_checklist(ex, scans, per, p)

    p('\nSUGGESTED cases.txt lines (fill in the Barcode Crop file and number-line box):')
    for s, f in flagged:
        if s.get('real') and any(x.startswith(('WRONG', 'true', 'CONFIDENT')) for x in f):
            p('  %s.png | %s | l,t,r,b' % (s['id'], s['real']))
    if a.archive:
        p('')
        archive(ex, a.archive, scans, p)
    text = '\n'.join(out)
    print(text)
    with open(os.path.join(ex, 'intake.txt'), 'w') as fh:
        fh.write(text + '\n')


if __name__ == '__main__':
    main()
