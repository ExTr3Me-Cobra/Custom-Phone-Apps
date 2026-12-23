"""Checks the anonymized diagnostic export, with made-up data only (no network, no real site, person or video):
- the anonymizer on its own: encoded, escaped and JSON values, addresses, paths, consistency and new
  placeholders for each export;
- a real log made by tests/export_corpus.py (real jobs through the app's own code), exported twice the way
  the app does it: a leak scan of every entry's content and name, the diagnostic lines that must survive,
  the original logs left unchanged, and a file that can't be cleaned left out instead of exported.
Run: python tests/test_anonymize.py"""
import hashlib, json, os, re, subprocess, sys, tempfile, urllib.parse, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
import anonymize  # noqa: E402

ok = []
PH = re.compile(r'\b[a-z]+-[0-9a-f]{6}\b')


def no(needles, text, where=''):
    low = text.lower()
    bad = [n for n in needles if n and n.lower() in low]
    assert not bad, f'{where}: still shows {bad}\n{text[:2000]}'


# ------------------------------------------------------------------ the anonymizer on its own
title = 'Made Up Show – Épisode 3 「星」'
an = anonymize.Anonymizer(names=[title], app_dir=ROOT, extra_users=['Jane Synth'])
text = '\n'.join([
    r'[download] Destination: C:\Users\Jane Synth\Videos\Made Up Show – Épisode 3 「星」.f1080p.mp4',
    r'temp C:\Users\JANESY~1\AppData\Local\Temp\x.part on \\SYNTH-PC-01\share\clip.mp4',
    '{"title":"Made Up Show \\u2013 \\u00c9pisode 3 \\u300c\\u661f\\u300d","url":"https:\\/\\/video.example-synth.net\\/v\\/7"}',
    'GET https%3A%2F%2Fvideo.example-synth.net%2Fwatch%3Fv%3DAbC123xYz9 referer=https://video.example-synth.net/',
    'peer 203.0.113.77 and fe80::1ff:fe23:4567:890a, adapter 02:42:AC:11:00:02, guid 1B4E28BA-2FA1-11D2-883F-0016D3CCA427',
    'mail to jane.synth@example-mail.org, Cookie: sid=Q9w8E7r6T5y4U3i2O1p0',
    'Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl',
    'Sort order given by user: hdr:sdr, res, fps',
    'HTTP Error 404: Not Found; [WinError 32] file in use; took 1234 ms, 52.4 MiB, yt-dlp 2025.06.30',
])
an.discover({'log': text})
out = an.clean(text)
secrets = ['Jane Synth', 'JANESY~1', 'SYNTH-PC-01', 'Made Up Show', 'Épisode', '星', '\\u00c9pisode',
           'example-synth', 'AbC123xYz9', '203.0.113.77', 'fe80::1ff', '02:42:AC:11:00:02', '1B4E28BA',
           'jane.synth', 'example-mail', 'Q9w8E7r6T5y4U3i2O1p0', 'eyJhbGciOiJIUzI1NiJ9']
no(secrets, out, 'unit')
for keep in ('Sort order given by user: hdr:sdr', 'HTTP Error 404', 'WinError 32', '1234 ms', '52.4 MiB',
             'yt-dlp 2025.06.30', 'clip.mp4', 'Destination:'):
    assert keep in out, (keep, out)
ok.append('unit: paths, 8.3 names, UNC, JSON and percent escapes, IPs, MAC, GUID, email, cookie, token hidden')

# the same title is one placeholder, whether met in a path, a file name with format suffix, or JSON-escaped
codes = {an.values[title.lower()]}
assert re.search(re.escape(an.values[title.lower()]) + r'\.f1080p\.mp4', out), out
assert '"title":"' + an.values[title.lower()] + '"' in out, out
ok.append(f'unit: one title, one placeholder ({len(codes)}) in a path, a file name and escaped JSON')

an2 = anonymize.Anonymizer(names=[title], app_dir=ROOT, extra_users=['Jane Synth'])
an2.discover({'log': text})
out2 = an2.clean(text)
shared = set(PH.findall(out)) & set(PH.findall(out2))
assert not shared, shared
ok.append('unit: a second export shares no placeholder with the first')

# structured data: nested keys and values, the key decides what a value is
obj = {'download_folder': r'C:\Users\Jane Synth\Videos', 'proxy': {'https': 'http://jane:pw@203.0.113.77:8080'},
       'recent': [title, {'url': 'https://video.example-synth.net/a'}], 'boost_fps': 60, 'version': '7.2.1'}
cobj = an.clean_obj(obj)
dump = json.dumps(cobj, ensure_ascii=False)
no(secrets + ['jane:pw'], dump, 'clean_obj')
assert cobj['boost_fps'] == 60 and cobj['version'] == '7.2.1', cobj
ok.append('unit: settings cleaned key by key, numbers and versions kept')

names = anonymize.entry_names(['2026-03-04_17.log', '2026-03-04_18.log', 'crash.log', 'Made Up Show.txt'])
assert sorted(names.values()) == ['crash.log', 'log-01.log', 'log-02.log', 'other-01.txt'], names
ok.append('unit: entry names carry no dates or titles')

# ------------------------------------------------------------------ a real log, exported the way the app does it
tmp = Path(tempfile.mkdtemp())
corpus = tmp / 'corpus'
corpus.mkdir()
r = subprocess.run([sys.executable, str(ROOT / 'tests' / 'export_corpus.py'), str(corpus)],
                   capture_output=True, text=True, timeout=900)
assert r.returncode == 0, r.stderr[-3000:]
d = json.loads(r.stdout.strip().splitlines()[-1])
S = d['secrets']
os.environ['LOCALAPPDATA'] = str(Path(d['log_dir']).parent.parent)
import applog  # noqa: E402
assert str(applog.log_dir()) == d['log_dir'], applog.log_dir()


def digest():
    return {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in applog.log_dir().iterdir() if f.is_file()}


before = digest()
assert applog.NAMES_FILE in before, 'the corpus should have noted video names'
zips = [tmp / 'a.zip', tmp / 'b.zip']
for z in zips:
    applog.export(str(z), d['settings'], d['names'])
assert digest() == before, 'the original logs changed'
ok.append(f'export: {len(before)} original log files unchanged, byte for byte')

needles = {S['user'], S['short_user'], S['pc'], S['email'], S['ip'], S['ipv6'], S['session'],
           S['cookie'].split('=')[1], S['bearer'], S['account'], S['video_id'], S['extractor'], S['clipboard'][:20],
           S['mac'], S['guid'], *S['folder_parts'], *S['titles'], *S['hosts'], str(corpus), tmp.name}
for n in list(needles):
    needles |= {json.dumps(n)[1:-1], urllib.parse.quote(n), urllib.parse.quote_plus(n), n.replace('/', '\\/'),
                n.replace('\\', '\\\\')}
needles.discard('')
placeholders = []
for z in zips:
    zf = zipfile.ZipFile(z)
    texts = {}
    for i in zf.infolist():
        no(needles, i.filename, f'{z.name} entry name')
        assert i.date_time == (1980, 1, 1, 0, 0, 0), (i.filename, i.date_time)
        assert not i.comment and not i.extra, i.filename
        t = zf.read(i).decode('utf-8')
        no(needles, t, f'{z.name}:{i.filename}')
        assert not re.search(r'20\d\d-\d\d-\d\d[ _T]\d\d', t), f'{i.filename}: a date and time is left'
        texts[i.filename] = t
    assert not zf.comment
    assert {'ANONYMIZED.txt', 'system-info.txt', 'settings.json'} <= set(texts), list(texts)
    assert any(n.startswith('logs/log-') for n in texts), list(texts)
    assert not any(applog.NAMES_FILE in n for n in texts), list(texts)
    log = '\n'.join(v for k, v in texts.items() if k.startswith('logs/'))
    # what makes the log worth sending must still be there
    for keep in ('T+00:00:0', 'vg.ytdlp', '[download] Destination', '[Merger] Merging formats', 'HTTP Error 404',
                 'WinError 32', 'Traceback (most recent call last)', 'Segmentation fault', 'clipboard', 'Lavf'):
        assert keep in log, f'{keep!r} was lost'
    assert re.search(r'\d+(?:\.\d+)? ?(?:KiB|MiB|bytes|ms)', log), 'sizes or durations were lost'
    for keep in ('App build:', 'Python: 3.', 'yt-dlp: 20', 'ffmpeg version'):
        assert keep in texts['system-info.txt'], (keep, texts['system-info.txt'][:400])
    json.loads(texts['settings.json'])
    # ANONYMIZED.txt shows two fixed examples of the format; the rest are this export's own
    placeholders.append(set(PH.findall('\n'.join(v for k, v in texts.items() if k != 'ANONYMIZED.txt'))))
    print(z.name, 'entries:', sorted(texts), 'placeholders:', len(placeholders[-1]))
ok.append(f'export: leak scan of {len(needles)} made-up values found none, in contents and entry names')
ok.append('export: times, steps, yt-dlp and ffmpeg lines, errors, sizes and versions kept')
assert placeholders[0] and not (placeholders[0] & placeholders[1]), placeholders[0] & placeholders[1]
ok.append(f'export: two exports share none of their {len(placeholders[0])} placeholders')

# a file the anonymizer fails on is left out and said so, never exported as it is
real_clean = anonymize.Anonymizer.clean


def failing(self, t):
    if 'Merging formats' in t:
        raise RuntimeError('synthetic failure')
    return real_clean(self, t)


anonymize.Anonymizer.clean = failing
try:
    applog.export(str(tmp / 'c.zip'), d['settings'], d['names'])
finally:
    anonymize.Anonymizer.clean = real_clean
zf = zipfile.ZipFile(tmp / 'c.zip')
entries = zf.namelist()
log_entries = [n for n in entries if n.startswith('logs/log-')]
assert not log_entries and 'logs/crash.log' in entries and 'settings.json' in entries, entries
report = zf.read('ANONYMIZED.txt').decode()
assert 'could not be made anonymous' in report or 'left out' in report.lower(), report
for n in entries:
    no(needles, zf.read(n).decode('utf-8'), f'c.zip:{n}')
assert digest() == before
ok.append('export: a log the anonymizer fails on is left out and listed, the rest still exported')

# system info: the free space sits before the download folder's path, so it comes through whole
import applog
src = Path(applog.__file__).read_text(encoding='utf-8')
assert "f'Download folder ({free / 2**30:.1f} GB free): {folder}'" in src
a = anonymize.Anonymizer(extra_users=['Sam Person'])
line = 'Download folder (123.9 GB free): C:\\Users\\Sam Person\\Videos\nLibrary: 4 videos'
a.discover({'x': line})
got = a.clean(line)
assert got.startswith('Download folder (123.9 GB free): C:\\Users\\user-') and got.endswith('\\Videos\nLibrary: 4 videos') \
    and 'Sam' not in got, got
ok.append('system info: the download folder line keeps its free space and stays readable')

for line in ok:
    print('ok  ', line)
print('ANONYMIZE TESTS PASSED')
