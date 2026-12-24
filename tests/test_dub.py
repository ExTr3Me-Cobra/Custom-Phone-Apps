"""Checks for choosing an English dub, with synthetic data only (no network, no real site):
- a made-up HLS stream whose audio comes in two languages (the original as default, plus an English dub
  track) is served from this machine and downloaded the normal way: the English track must be the one kept;
- the same stream with only the original language falls back to it without failing;
- the recorder's wait: it holds on while the page switches to its dubbed version, then uses that version's link;
- what the page's own controls said (see tests/dub_pages/run.js for those, in a real browser) turns into
  the job's and the library's "language version", and links found before the dub was chosen are set aside.
Run: python tests/test_dub.py"""
import functools, http.server, os, re, subprocess, sys, tempfile, threading, types
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
import detect  # noqa: E402
import recorder  # noqa: E402

ff = core.tool('ffmpeg')
SECS = 4


# ------------------------------------------------------------------ a synthetic stream with two audio languages
def hls(folder: Path, name: str, args: list[str]):
    subprocess.run([ff, '-v', 'error', '-y', *args, '-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod',
                    '-hls_segment_filename', str(folder / f'{name}_%02d.ts'), str(folder / f'{name}.m3u8')], check=True)


site = tmp / 'site'
site.mkdir()
hls(site, 'video', ['-f', 'lavfi', '-i', f'testsrc2=s=320x180:r=25:d={SECS}', '-c:v', 'libx264', '-preset', 'ultrafast',
                    '-pix_fmt', 'yuv420p', '-g', '50', '-an'])
# the original language is loud, the English dub is quiet: the kept file's volume says which one it got
hls(site, 'audio_orig', ['-f', 'lavfi', '-i', f'sine=f=440:d={SECS}', '-af', 'volume=1.0', '-c:a', 'aac', '-vn'])
hls(site, 'audio_en', ['-f', 'lavfi', '-i', f'sine=f=880:d={SECS}', '-af', 'volume=0.02', '-c:a', 'aac', '-vn'])
MEDIA = {
    'ja': '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Original",LANGUAGE="ja",DEFAULT=YES,AUTOSELECT=YES,URI="audio_orig.m3u8"',
    'en': '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=NO,AUTOSELECT=YES,URI="audio_en.m3u8"',
}
VARIANT = '#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180,CODECS="avc1.64000d,mp4a.40.2",AUDIO="aud"\nvideo.m3u8'
(site / 'dual.m3u8').write_text('\n'.join(['#EXTM3U', MEDIA['ja'], MEDIA['en'], VARIANT, '']))
(site / 'orig_only.m3u8').write_text('\n'.join(['#EXTM3U', MEDIA['ja'], VARIANT, '']))
(site / 'en_first.m3u8').write_text('\n'.join(['#EXTM3U', MEDIA['en'].replace('DEFAULT=NO', 'DEFAULT=YES'),
                                               MEDIA['ja'].replace('DEFAULT=YES', 'DEFAULT=NO'), VARIANT, '']))

handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(site))
handler.log_message = lambda *a: None
http.server.SimpleHTTPRequestHandler.log_message = lambda *a: None
srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), handler)
threading.Thread(target=srv.serve_forever, daemon=True).start()
BASE = f'http://127.0.0.1:{srv.server_address[1]}/'


def volume(path) -> float:
    r = subprocess.run([ff, '-hide_banner', '-i', str(path), '-map', '0:a:0', '-af', 'volumedetect', '-f', 'null', '-'],
                       capture_output=True, text=True)
    return float(re.search(r'mean_volume: (-?[\d.]+) dB', r.stderr).group(1))


def audio_streams(path) -> int:
    r = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-select_streams', 'a', '-show_entries', 'stream=index',
                        '-of', 'csv=p=0', str(path)], capture_output=True, text=True)
    return len(r.stdout.split())


def download(name, page_lang=None, choice=None):
    lib = core.Library()
    lib.entries.clear()
    lib.settings['folder'] = str(tmp / name)
    (tmp / name).mkdir(parents=True, exist_ok=True)
    events = []
    d = core.Downloader(lib, events.append, 'test')
    job = d.add(BASE + 'page/' + name, choice or {'kind': 'video'})
    d.q.get()
    job.update(_title='Sample ' + name)
    job['choice'] = dict(job['choice'])
    if page_lang:
        job['_page_lang'] = page_lang
    d._plan(job, ['download', 'finish'])
    d._phase(job, 'acquisition')
    d._method(job, 'download')
    d._download(job, tmp / ('w_' + name), BASE + name + '.m3u8')
    entries = [e for e in lib.entries if Path(e['path']).exists()]
    assert len(entries) == 1, entries
    return job, entries[0]


ok = []
# 1) alternate audio track: the English dub is not the stream's default, and is still the one kept
job, entry = download('dual')
vol = volume(entry['path'])
assert vol < -25, f'kept the original-language audio (mean volume {vol} dB), not the English track'
assert audio_streams(entry['path']) == 1
assert job['language'] == 'English audio track (of 2 languages)', job.get('language')
assert entry['language'] == job['language'], entry
ok.append(f'alternate English audio track kept ({vol:.1f} dB), shown as "{job["language"]}"')

# 2) only the original language: falls back to it, no failure
job, entry = download('orig_only')
vol = volume(entry['path'])
assert vol > -25, vol
assert job.get('language', '') == '' and entry['language'] == '', job.get('language')
ok.append('original-only stream: default audio kept, nothing claimed')

# 3) the page said a dub was chosen and the stream's audio is that English dub
job, entry = download('en_first', page_lang={'state': 'selected', 'kind': 'option', 'eng': True, 'dub': 1, 'sub': 1})
assert volume(entry['path']) < -25
assert job['language'] == 'English dub (chosen on the page)', job['language']
assert entry['language'] == job['language']
ok.append('page dub choice + English stream audio: "%s"' % job['language'])

# 4) the format settings themselves: English audio first, every former choice still there as a fallback
fo = core.format_options({'kind': 'video', 'height': 1080, 'fps': 25})['format'].split('/')
for i, alt in enumerate(fo):
    if alt.endswith('+ba'):
        assert fo[i - 1] == alt[:-2] + core.EN_AUDIO, (fo[i - 1], alt)
assert fo[-1] == 'b' and core.format_options({'kind': 'audio'})['format'].startswith(core.EN_AUDIO)
ok.append('format settings: English audio before every plain audio choice, defaults kept')

# ------------------------------------------------------------------ what the page said, in words
D = core.describe_language
cases = [
    # dub and sub both offered; the dub chosen on the page
    ({'state': 'selected', 'kind': 'option', 'eng': False, 'dub': 1, 'sub': 1}, '', [], 'Dubbed version (chosen on the page)'),
    ({'state': 'selected', 'kind': 'source', 'eng': True, 'dub': 2, 'sub': 2}, '', [], 'English dub (chosen on the page)'),
    ({'state': 'already', 'kind': 'option', 'eng': True, 'dub': 1, 'sub': 1}, '', [], "English dub (the page's default)"),
    # dub as an alternate audio track in the player
    ({'state': 'selected', 'kind': 'track', 'dub': 0, 'tracks': ['ja', 'en']}, 'en', ['en', 'ja'], 'English audio track (chosen on the page)'),
    # sub only
    ({'state': 'none', 'dub': 0, 'sub': 1}, '', [], 'Default version (no English dub offered)'),
    ({'state': 'none', 'dub': 0, 'sub': 1, 'other': 1}, '', [], 'Default version (dubs only in other languages)'),
    # selection failing
    ({'state': 'failed', 'dub': 1, 'sub': 1}, '', [], "Default version (an English dub was offered, but choosing it didn't work)"),
    # an ordinary page with no language choice at all: nothing said
    ({'state': 'none', 'dub': 0, 'sub': 0}, '', [], ''),
    (None, '', [], ''),
    # the page's dub choice is contradicted by the stream itself: said plainly
    ({'state': 'selected', 'kind': 'option', 'eng': True, 'dub': 1}, 'ja', ['ja', 'en'], 'Default audio: Japanese (no English track)'),
]
for page, audio, offered, want in cases:
    got = D(page, audio, offered)
    assert got == want, (page, audio, offered, got, want)
ok.append(f'{len(cases)} language descriptions')

# ------------------------------------------------------------------ the browser side: merging and links
pl = recorder.page_language({'lang': {'state': 'none', 'dub': 0, 'sub': 1},
                             'frames': {'f1': {'lang': {'state': 'selected', 'kind': 'track', 'dub': 1, 'tracks': ['ja', 'en']}},
                                        'f2': {'lang': None}, 'f3': {}}})
assert pl['state'] == 'selected' and pl['kind'] == 'track' and pl['sub'] == 1 and pl['tracks'] == ['ja', 'en'], pl
assert recorder.page_language({'frames': {}}) is None


def fake_session():
    s = types.SimpleNamespace(tag='test', page='https://example.invalid/show/1', allowed={'example.invalid'}, job={})
    s._new_since_dub = functools.partial(recorder.Session._new_since_dub, s)
    return s


# dub chosen and the player switched source: links from the version shown before are set aside
s = fake_session()
got = recorder.Session._after_dub(s, {'state': 'selected', 'kind': 'source', 'dub': 2, 'sub': 2},
                                  ['https://cdn.example.invalid/sub.m3u8', 'https://cdn.example.invalid/dub.m3u8'],
                                  {'https://cdn.example.invalid/sub.m3u8'}, {'url': 'https://example.invalid/show/1'})
assert got == ['https://cdn.example.invalid/dub.m3u8'] and s.job['_page_lang']['state'] == 'selected', (got, s.job)
# dub chosen, the same address plays it (another audio track): nothing is set aside
s = fake_session()
got = recorder.Session._after_dub(s, {'state': 'selected', 'kind': 'option'}, ['https://cdn.example.invalid/a.m3u8'],
                                  {'https://cdn.example.invalid/a.m3u8'}, {'url': 'https://example.invalid/show/1'})
assert got == ['https://cdn.example.invalid/a.m3u8'] and s.job['_page_lang'].get('same_address')
# the dubbed version is its own page on the same site: a fresh address later comes from that page
s = fake_session()
recorder.Session._after_dub(s, {'state': 'already', 'kind': 'option'}, [], set(), {'url': 'https://example.invalid/show/1-dub'})
assert s.page == 'https://example.invalid/show/1-dub'
# still unconfirmed when the wait ran out: reported as failed, the default version is used
s = fake_session()
got = recorder.Session._after_dub(s, {'state': 'checking', 'dub': 1}, ['https://cdn.example.invalid/a.m3u8'], set(), {})
assert got == ['https://cdn.example.invalid/a.m3u8'] and s.job['_page_lang']['state'] == 'failed'
# nothing said: links untouched, nothing recorded
s = fake_session()
assert recorder.Session._after_dub(s, None, ['x'], set(), {}) == ['x'] and '_page_lang' not in s.job
ok.append('browser side: frame answers merged, stale links set aside, failures fall back')

srv.shutdown()


# ------------------------------------------------------------------ the browser side: Session.sniff's own wait
# A scripted page (what ui/recorder.js answers each round) on a fake clock: no window, no network.
def sniff_with(script):
    clock = [0.0]
    s = recorder.Session('https://example.invalid/show/1', {'id': 'testtest'}, tmp / 'rec', lambda *a: None, lambda: False)
    rounds = []

    def js(code):
        st = script(clock[0])
        rounds.append(clock[0])
        return st
    s.js = js
    s.sleep = lambda secs: clock.__setitem__(0, clock[0] + secs)
    s.net.probe = lambda *a, **k: None
    real = recorder.time.monotonic
    recorder.time.monotonic = lambda: clock[0]
    try:
        found, st = s.sniff()
    finally:
        recorder.time.monotonic = real
    return s, found, clock[0]


SUB, DUB = 'https://cdn.example.invalid/sub/master.m3u8', 'https://cdn.example.invalid/dub/master.m3u8'


def page(t, lang, links):
    return {'url': 'https://example.invalid/show/1', 'playing': True, 'videos': 1, 'candidates': links, 'lang': lang}


# the sub version's link shows up first; the dub is chosen and its own link arrives 4 s later: that one is used
s, found, took = sniff_with(lambda t: page(t, {'state': 'clicking', 'dub': 1, 'sub': 1} if t < 1 else
                                           {'state': 'checking', 'dub': 1, 'sub': 1} if t < 4 else
                                           {'state': 'selected', 'kind': 'source', 'dub': 1, 'sub': 1},
                                           [SUB] if t < 4 else [SUB, DUB]))
assert found == [DUB], found
assert s.job['_page_lang']['state'] == 'selected', s.job
ok.append(f'sniff: waited for the dubbed version ({took:.0f} s), its link used, the earlier one set aside')

# choosing never confirms: after the wait the default version is used, reported as failed
s, found, took = sniff_with(lambda t: page(t, {'state': 'clicking' if t < 1 else 'checking', 'dub': 1, 'sub': 1}, [SUB]))
assert found == [SUB] and s.job['_page_lang']['state'] == 'failed', (found, s.job)
assert recorder.DUB_WAIT <= took <= recorder.DUB_WAIT + 4, took
ok.append(f'sniff: unconfirmed choice gives up after {took:.0f} s and keeps the default version')

# the page reloads into its dubbed version and for a moment says nothing decided: no downgrade
s, found, took = sniff_with(lambda t: page(t, {'state': 'clicking', 'dub': 1, 'sub': 1} if t < 1 else
                                           {'state': 'none', 'dub': 0, 'sub': 0} if t < 3 else
                                           {'state': 'already', 'dub': 1, 'sub': 1},
                                           [] if t < 3 else [DUB]))
assert found == [DUB] and s.job['_page_lang']['state'] == 'selected', (found, s.job)
ok.append('sniff: a reload into the dubbed version counts as chosen')

# no dub offered: no extra waiting at all
s, found, took = sniff_with(lambda t: page(t, {'state': 'none', 'dub': 0, 'sub': 1}, [SUB]))
assert found == [SUB] and took < 5 and s.job['_page_lang']['state'] == 'none', (found, took)
ok.append(f'sniff: sub only, no extra wait ({took:.0f} s)')

# ------------------------------------------------------------------ a "new" link that is the same video again
# Synthetic playlists. The player asks for the version it was already on once more, with a fresh token, right
# after the dub is chosen; the page shows the dub as chosen. Judged by what the playlists list, not by addresses.
C = 'https://cdn.example.invalid/'


def master(token, kids):
    return '#EXTM3U\n' + ''.join(f'#EXT-X-STREAM-INF:BANDWIDTH={900000 + i},RESOLUTION=1280x720\n{k}?tok={token}\n'
                                 for i, k in enumerate(kids))


def media(name, n=6):
    return '#EXTM3U\n#EXT-X-TARGETDURATION:4\n' + ''.join(f'#EXTINF:4,\n{C}{name}/seg{i}.ts?tok=x{i}\n'
                                                          for i in range(n)) + '#EXT-X-ENDLIST\n'


TEXT = {
    C + 'v/master.m3u8?tok=a': master('a', [C + 'v/720.m3u8']),       # before the choice
    C + 'v/720.m3u8?tok=a': media('v720'),
    C + 'v/master.m3u8?tok=b': master('b', [C + 'v/720.m3u8']),       # after it: the same video, a fresh token
    C + 'v/720.m3u8?tok=b': media('v720'),
    C + 'w/master.m3u8?tok=c': master('c', [C + 'w/720.m3u8']),       # the dubbed version's own video
    C + 'w/720.m3u8?tok=c': media('w720'),
}
BEFORE = [C + 'v/master.m3u8?tok=a', C + 'v/720.m3u8?tok=a']
AGAIN = [C + 'v/master.m3u8?tok=b', C + 'v/720.m3u8?tok=b']
DUBBED = [C + 'w/master.m3u8?tok=c', C + 'w/720.m3u8?tok=c']


def sniff_net(script):
    """sniff_with, with the playlists above read for real."""
    clock = [0.0]
    s = recorder.Session('https://example.invalid/show/1', {'id': 'testtest'}, tmp / 'rec', lambda *a: None, lambda: False)
    s.js = lambda code: script(clock[0])
    s.sleep = lambda secs: clock.__setitem__(0, clock[0] + secs)
    real_probe = detect.Net.probe
    s.net.probe = lambda fetch, budget=6.0: real_probe(s.net, lambda u, h, n: TEXT.get(u), budget)
    real = recorder.time.monotonic
    recorder.time.monotonic = lambda: clock[0]
    try:
        found, st = s.sniff()
    finally:
        recorder.time.monotonic = real
    return s, found, clock[0]


def lang_at(t):
    return ({'state': 'clicking', 'dub': 1, 'sub': 1} if t < 1 else
            {'state': 'selected', 'kind': 'option', 'dub': 1, 'sub': 1})


# what the log showed: the same video asked for again, nothing else ever arrives -> not called dubbed
s, found, took = sniff_net(lambda t: page(t, lang_at(t), BEFORE if t < 0.5 else BEFORE + AGAIN))
pl = s.job['_page_lang']
assert pl['state'] == 'unchanged', pl
assert found and all('/v/' in u for u in found), found
assert recorder.DUB_AFTER <= took <= recorder.DUB_AFTER + 4, took
said = core.describe_language(pl, '', [])
assert 'dub' in said.lower() and said.startswith('Default version') and "didn't change" in said, said
ok.append(f'sniff: same video under a fresh address is not taken for the dub; waited {took:.0f} s, said "{said}"')

# the dubbed option only shows its own server list: the same video plays until the app asks the page to choose
# a server from it, and only then does the dubbed version's video arrive
asked = []


def server_page(t):
    if not asked:   # sniff_net's s.js answers every call; the dubServer call is told apart by its code
        return page(t, lang_at(t), BEFORE if t < 0.5 else BEFORE + AGAIN)
    return page(t, lang_at(t), BEFORE + AGAIN + (DUBBED if t >= asked[0] + 2 else []))


def server_js(clock_t, code):
    if 'dubServer' in code:
        asked.append(clock_t)
        return {'state': 'clicked', 'servers': {'clicked': 1}}
    return server_page(clock_t)




def sniff_server():
    clock = [0.0]
    s = recorder.Session('https://example.invalid/show/1', {'id': 'testtest'}, tmp / 'rec', lambda *a: None, lambda: False)
    s.js = lambda code: server_js(clock[0], code)
    s.sleep = lambda secs: clock.__setitem__(0, clock[0] + secs)
    real_probe = detect.Net.probe
    s.net.probe = lambda fetch, budget=6.0: real_probe(s.net, lambda u, h, n: TEXT.get(u), budget)
    real = recorder.time.monotonic
    recorder.time.monotonic = lambda: clock[0]
    try:
        found, st = s.sniff()
    finally:
        recorder.time.monotonic = real
    return s, found, clock[0]


s, found, took = sniff_server()
assert len(asked) == 1 and recorder.DUB_SERVER_AFTER <= asked[0] - 1 <= recorder.DUB_SERVER_AFTER + 1.5, asked
assert found == [DUBBED[0]] and s.job['_page_lang']['state'] == 'selected', (found, s.job['_page_lang'])
ok.append(f'sniff: same video after the dub was chosen -> a dubbed-list server asked for once at {asked[0]:.0f} s, '
          f'its video used ({took:.0f} s)')

# ------------------------------------------------------------------ links that name their version themselves
assert detect.version_marker(C + 'hls/master.m3u8?t=sub&token=x') == 'sub'
assert detect.version_marker(C + 'sub/master.m3u8') == 'sub'
assert detect.version_marker(C + 'show/ep1-dub/index.m3u8') == 'dub'
assert detect.version_marker(C + 'hls/master.m3u8?type=dubbed') == 'dub'
assert detect.version_marker(C + 'subscription/master.m3u8?lang=en') is None
assert detect.version_marker(C + 'sub/master.m3u8?t=dub') is None    # both: no answer
assert detect.version_marker(C + 'hls/subtitles/master.m3u8') is None
ok.append('version_marker: whole words of the address only, both or neither gives no answer')

# What the reported run showed (synthetic addresses): the player starts only once the dub is chosen, so there
# is nothing from before to compare with, and every master it loads names the subtitled version itself. Each
# server in the dubbed list is tried; none loads the dub, so the video is not called dubbed.
for k in ('a1', 'a2', 'b1', 'b2'):
    host = 'one' if k[0] == 'a' else 'two'
    TEXT[f'https://{host}.example.invalid/hls/master.m3u8?t=sub&tok={k}'] = master(k, [f'https://{host}.example.invalid/hls/720.m3u8'])
    TEXT[f'https://{host}.example.invalid/hls/720.m3u8?tok={k}'] = media('s' + host)
TEXT['https://two.example.invalid/hls/master.m3u8?t=dub&tok=d1'] = master('d1', ['https://two.example.invalid/hls/d720.m3u8'])
TEXT['https://two.example.invalid/hls/d720.m3u8?tok=d1'] = media('dtwo')


def tagged(host, t, k):
    return [f'https://{host}.example.invalid/hls/master.m3u8?t={t}&tok={k}',
            f'https://{host}.example.invalid/hls/{"d" if t == "dub" else ""}720.m3u8?tok={k}']


def sniff_js(js):
    clock = [0.0]
    s = recorder.Session('https://example.invalid/show/1', {'id': 'testtest'}, tmp / 'rec', lambda *a: None, lambda: False)
    s.js = lambda code: js(clock[0], code)
    s.sleep = lambda secs: clock.__setitem__(0, clock[0] + secs)
    real_probe = detect.Net.probe
    s.net.probe = lambda fetch, budget=6.0: real_probe(s.net, lambda u, h, n: TEXT.get(u), budget)
    real = recorder.time.monotonic
    recorder.time.monotonic = lambda: clock[0]
    try:
        found, st = s.sniff()
    finally:
        recorder.time.monotonic = real
    return s, found, clock[0]


def tabbed(second):
    """A page whose player starts with the dub click; server 2 of its dubbed list plays `second`."""
    asks = []

    def js(t, code):
        if 'dubServer' in code:
            asks.append(t)
            return {'state': 'clicked', 'servers': {'clicked': 2, 'tries': 2}} if len(asks) == 1 else {'state': 'all-tried'}
        links = [] if t < 1 else tagged('one', 'sub', 'a1') + (tagged('one', 'sub', 'a2') if t > 4 else [])
        if asks:
            links += tagged('two', second, 'b1' if second == 'sub' else 'd1') if t >= asks[0] + 1.5 else []
        return page(t, lang_at(t), links)
    return js, asks


js, asks = tabbed('sub')
s, found, took = sniff_js(js)
pl = s.job['_page_lang']
assert pl['state'] == 'unchanged' and pl.get('marked') == 'sub', pl
assert len(asks) == 2, asks       # server 2 chosen, then nothing left to choose
said = core.describe_language(pl, '', [])
assert said.startswith('Subtitled version') and 'dub' in said, said
ok.append(f'sniff: every master names the subtitled version -> both servers tried, not called dubbed ({took:.0f} s), '
          f'said "{said}"')

js, asks = tabbed('dub')
s, found, took = sniff_js(js)
pl = s.job['_page_lang']
assert pl['state'] == 'selected' and pl.get('marked') == 'dub', pl
assert found and all('t=dub' in u or '?t=' not in u for u in found) and any('t=dub' in u for u in found), found
assert len(asks) == 1, asks
ok.append(f'sniff: the second server of the dubbed list names the dub -> that link used ({took:.0f} s)')

# the dubbed version's own video arrives 5 s after the page shows it chosen: that one is used
s, found, took = sniff_net(lambda t: page(t, lang_at(t), BEFORE if t < 0.5 else BEFORE + AGAIN if t < 6 else
                                          BEFORE + AGAIN + DUBBED))
assert found == [DUBBED[0]] and s.job['_page_lang']['state'] == 'selected', (found, s.job['_page_lang'])
ok.append(f'sniff: a late dubbed video is waited for and used ({took:.0f} s)')

# the dub is another audio version in a new master that shares the video: new, not "the same again"
TEXT[C + 'm/master.m3u8?tok=d'] = (
    '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",URI="' + C + 'm/en.m3u8"\n'
    + master('d', [C + 'v/720.m3u8'])[len('#EXTM3U\n'):])
TEXT[C + 'm/en.m3u8'] = media('en')
TEXT[C + 'v/720.m3u8?tok=d'] = media('v720')
SHARED = [C + 'm/master.m3u8?tok=d', C + 'm/en.m3u8', C + 'v/720.m3u8?tok=d']
s, found, took = sniff_net(lambda t: page(t, lang_at(t), BEFORE if t < 0.5 else BEFORE + SHARED))
assert found == [SHARED[0]] and s.job['_page_lang']['state'] == 'selected', (found, s.job['_page_lang'])
ok.append('sniff: a new master with its own audio, sharing the video, counts as the dub')

# a stream that carries several audio versions itself: the same address plays the dub (no extra wait)
TEXT[C + 't/master.m3u8'] = (
    '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Japanese",LANGUAGE="ja",URI="' + C + 't/ja.m3u8"\n'
    '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",URI="' + C + 't/en.m3u8"\n'
    + master('e', [C + 't/720.m3u8'])[len('#EXTM3U\n'):])
for k in ('t/ja.m3u8', 't/en.m3u8', 't/720.m3u8?tok=e'):
    TEXT[C + k] = media(k.split('/')[1][:2])
TRACKS = [C + 't/master.m3u8', C + 't/ja.m3u8', C + 't/en.m3u8', C + 't/720.m3u8?tok=e']
s, found, took = sniff_net(lambda t: page(t, lang_at(t), TRACKS))
assert found == [TRACKS[0]] and s.job['_page_lang']['state'] == 'selected' and s.job['_page_lang'].get('same_address'), s.job
assert took < recorder.DUB_AFTER, took
ok.append(f'sniff: dub as an audio version of the same stream, kept without waiting ({took:.0f} s)')

T = core.title_for_version
SEL = {'state': 'selected', 'eng': True}
assert T('Example Show Episode 3 English Sub', SEL) == 'Example Show Episode 3 English Dub'
assert T('Example Show - Ep 3 (SUB)', SEL) == 'Example Show - Ep 3 (DUB)'
assert T('Example Show Ep 3 Subbed Online', SEL) == 'Example Show Ep 3 Dubbed Online'
assert T('example show ep 3 subtitled', SEL) == 'example show ep 3 dubbed'
assert T('Example Show Ep 3 English Sub', {'state': 'already'}) == 'Example Show Ep 3 English Sub'
assert T('Example Show Ep 3 English Sub', {'state': 'unchanged', 'marked': 'sub'}) == 'Example Show Ep 3 English Sub'
assert T('Example Show Ep 3 English Sub', {'state': 'failed'}) == 'Example Show Ep 3 English Sub'
assert T('Example Show Ep 3 English Sub', None) == 'Example Show Ep 3 English Sub'
assert T('Example Show Ep 3 English Sub', {'state': 'selected', 'kind': 'track'}) == 'Example Show Ep 3 English Sub'
assert T('Example Show Ep 3 Sub | Dub', SEL) == 'Example Show Ep 3 Sub | Dub'          # names both: left alone
assert T('Subway Stories Ep 3', SEL) == 'Subway Stories Ep 3'                          # inside a longer word
assert T('Sub-Zero Returns Ep 3', SEL) == 'Sub-Zero Returns Ep 3'                      # part of a hyphenated name
assert T('Example Show Ep 3', SEL) == 'Example Show Ep 3'                              # nothing to change
ok.append('title_for_version: "Sub" in the page title becomes "Dub" only when the dub was chosen and loaded')

for line in ok:
    print('ok  ', line)
print('DUB TESTS PASSED')
