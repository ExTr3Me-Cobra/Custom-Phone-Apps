"""Checks for trying a page's other servers when the first one is down, with synthetic data only (no real site):
- the hidden browser's wait (recorder.Session.sniff, on a made-up clock, with a stand-in page that answers like
  ui/recorder.js): a server whose video fails to load, or that shows no video at all, is left for the next
  one; addresses from a server given up on are set aside; when every server fails it gives up in bounded time;
  a page with no server list behaves as before; a server that worked earlier is chosen again;
- the download (core.Downloader, with a stand-in browser): addresses from the first server can't be read or
  downloaded, the next server's address is, and the video arrives; a video that never plays on the first
  server is recorded or downloaded from the next; the picker's look also moves on to the next server.
The page's own server buttons are checked in a real browser by tests/dub_pages/run.js.
Everything is served from this machine. Run: python tests/test_servers.py"""
import functools, http.server, json, os, re, subprocess, sys, tempfile, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
import recorder  # noqa: E402
core.tools_blocked = lambda: None  # (the Windows helper-program check: this test runs on any system)

ok = []


# ------------------------------------------------------------------ the wait, on a made-up clock
class Page:
    """Stands in for ui/recorder.js on a page with several servers. servers[i] is what server i does:
    'error' (the video fails to load), 'blank' (no video appears at all), 'idle' (a video that needs a click),
    or an address (it plays from there)."""
    def __init__(self, servers, start=0, has_list=True):
        self.servers, self.on, self.has_list = servers, start, has_list
        self.tried, self.calls, self.at = set(), [], 0.0

    def js(self, code, now):
        self.calls.append(code.split('(')[0].replace('window.__vg && window.__vg.', ''))
        if 'nextServer' in code:
            if not self.has_list or len(self.servers) < 2:
                return {'state': 'none', 'count': 0 if not self.has_list else len(self.servers)}
            for i in json.loads(re.search(r'nextServer\((.*)\)', code).group(1)):
                self.tried.add(i)
            self.tried.add(self.on)
            nxt = next((i for i in range(len(self.servers)) if i not in self.tried), None)
            if nxt is None:
                return {'state': 'all-tried', 'count': len(self.servers)}
            self.tried.add(nxt)
            self.on, self.at = nxt, now
            return {'state': 'clicked', 'index': nxt, 'count': len(self.servers)}
        if 'pickServer' in code:
            i = int(re.search(r'pickServer\((\d+)\)', code).group(1))
            if i == self.on:
                return {'state': 'already', 'index': i, 'count': len(self.servers)}
            self.on, self.at = i, now
            return {'state': 'clicked', 'index': i, 'count': len(self.servers)}
        what = self.servers[self.on]
        loading = now - self.at < 1     # a newly chosen server takes a moment to load
        st = {'url': 'https://example.invalid/watch/1', 'title': 'Synthetic Episode', 'iframes': [],
              'videos': 0 if what == 'blank' else 1, 'playing': False, 'candidates': [], 'error': 0,
              'lang': {'state': 'none', 'dub': 0, 'sub': 0}}
        if what == 'error' and not loading:
            st['error'] = 4
        elif what.startswith('https://') and not loading:
            st.update(playing=True, candidates=[what], duration=600)
        return st


def sniff(page, job=None):
    clock = [0.0]
    said = []
    s = recorder.Session('https://example.invalid/watch/1', {'id': 'servtest', **(job or {})}, tmp / 'rec',
                         lambda _p, d: said.append(d), lambda: False)
    s.js = lambda code: page.js(code, clock[0])
    s.sleep = lambda secs: clock.__setitem__(0, clock[0] + secs)
    s.net.probe = lambda *a, **k: None
    real = recorder.time.monotonic
    recorder.time.monotonic = lambda: clock[0]
    try:
        found, st = s.sniff()
    finally:
        recorder.time.monotonic = real
    return s, found, clock[0], said


A = 'https://cdn-a.example.invalid/v/master.m3u8'
B = 'https://cdn-b.example.invalid/v/master.m3u8'
C = 'https://cdn-c.example.invalid/v/master.m3u8'

# 1) the first server's video fails to load: the next one is chosen and its address used
p = Page(['error', B])
s, found, took, said = sniff(p)
assert found == [B] and s.job['_server'] == 1 and s.server == 1, (found, s.job)
assert p.calls.count('nextServer') == 1 and took < 15, (p.calls, took)
assert any('server 2 of 2' in d for d in said), said
ok.append(f'video fails to load on server 1: server 2 chosen and its address used ({took:.0f} s)')

# 2) the first server shows no video at all: after the usual wait the next one is tried
p = Page(['blank', 'error', C])
s, found, took, _ = sniff(p)
assert found == [C] and s.job['_server'] == 2 and p.calls.count('nextServer') == 2, (found, p.calls)
assert took < recorder.SNIFF_SECONDS + 20, took
ok.append(f'no video on server 1, a failing one on server 2: server 3 used ({took:.0f} s)')

# 3) a video that is there but just needs a click is not a broken server: no switch (the user is asked to play)
p = Page(['idle', B])
s, found, took, _ = sniff(p)
assert found == [] and 'nextServer' not in p.calls and s.server is None, (found, p.calls)
ok.append('a video waiting for a click is not taken for a broken server')

# 4) every server fails: gives up in bounded time, at most MAX_SERVERS switches
p = Page(['error'] * 7)
s, found, took, _ = sniff(p)
assert found == [] and s.switches == recorder.MAX_SERVERS, (found, s.switches)
assert took < (recorder.MAX_SERVERS + 1) * (recorder.SNIFF_SECONDS + 5), took
ok.append(f'every server failing: {s.switches} others tried, then gave up ({took:.0f} s)')
p = Page(['error', 'error'])
s, found, took, _ = sniff(p)
assert found == [] and s.switches == 1 and took <= recorder.SNIFF_MAX + 5, (found, s.switches, took)
ok.append(f'two servers, both failing: gave up after trying both ({took:.0f} s)')

# 5) a page with no server list: as before, nothing switched
p = Page(['error'], has_list=False)
s, found, took, _ = sniff(p)
assert found == [] and s.switches == 0 and took <= recorder.SNIFF_MAX + 2, (found, took)
ok.append('a page with no server list: nothing to switch to, same wait as before')

# 6) addresses from a server given up on are set aside, even if they show up again later
p = Page([A, B])
s, found, _, _ = sniff(p)
assert found == [A], found
assert s.next_server('its video\'s address could not be read')
found, _ = s.sniff()
assert found == [B] and A in s.stale, (found, s.stale)
ok.append('after a switch the old server\'s address is set aside and the new one used')

# 7) the page opened again (a fresh address, or the download after the picker): the server that worked is
# chosen again, and the default server's address is set aside
p = Page([A, B])
s, found, _, _ = sniff(p, {'_server': 1})
assert found == [B] and 'pickServer' in p.calls and s.server == 1, (found, p.calls)
ok.append('page opened again: the server that worked before is chosen again, the default one\'s address set aside')


# ------------------------------------------------------------------ the download, with a stand-in browser
ff = core.tool('ffmpeg')
SECS = 4
site = tmp / 'site'
site.mkdir()
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'testsrc2=s=320x180:r=25:d={SECS}', '-f', 'lavfi',
                '-i', f'sine=d={SECS}', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-g', '50',
                '-c:a', 'aac', '-shortest', '-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod',
                '-hls_segment_filename', str(site / 'v_%02d.ts'), str(site / 'v.m3u8')], check=True)
(site / 'page.html').write_text('<html><head><title>Plain page</title></head><body><div id="player"></div></body></html>')


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(Quiet, directory=str(site)))
threading.Thread(target=srv.serve_forever, daemon=True).start()
BASE = f'http://127.0.0.1:{srv.server_address[1]}/'
PAGE = BASE + 'page.html'
GOOD, DOWN = BASE + 'v.m3u8', BASE + 'down/v.m3u8'   # the second answers 404, like a server that is down


class FakeSession:
    """Answers like recorder.Session. servers[i]: what server i gives: an address list, or 'no-play'."""
    def __init__(self, b, job, tmp_dir, report, cancelled):
        self.b, self.job, self.report = b, job, report
        self.page, self.net, self.status, self.server = PAGE, None, {}, job.get('_server') or 0
        self.link_headers, self.link_kinds = {}, {}

    def now(self):
        return self.b.servers[self.server]

    def sniff(self):
        self.b.sniffs.append(self.server)
        what = self.now()
        return ([] if what == 'no-play' else list(what)), {'title': 'Synthetic Episode', 'duration': SECS}

    def next_server(self, why):
        self.b.whys.append(why)
        if self.server + 1 >= len(self.b.servers):
            return False
        self.server += 1
        self.job['_server'] = self.server
        return True

    def refresh(self):
        return [], {}

    def subtitles(self):
        return []

    def record(self):
        self.b.records.append(self.server)
        raise recorder.RecorderError('no-play' if self.now() == 'no-play' else 'nothing')

    def close(self):
        self.b.closed += 1


class FakeBrowser:
    def __init__(self, servers):
        self.servers, self.sniffs, self.whys, self.records, self.closed = servers, [], [], [], 0

    def open(self, url, job, tmp_dir, report, cancelled):
        return FakeSession(self, job, tmp_dir, report, cancelled)


def downloader(name, servers):
    lib = core.Library()
    lib.entries.clear()
    lib.settings['folder'] = str(tmp / name)
    (tmp / name).mkdir(parents=True, exist_ok=True)
    d = core.Downloader(lib, lambda e: None, 'test')
    d.browser = FakeBrowser(servers)
    return lib, d


def run_job(d, choice):
    job = d.add(PAGE, choice)
    end = time.time() + 180
    while job['id'] in d.jobs and job['status'] != 'error' and time.time() < end:
        time.sleep(0.2)
    assert job['id'] not in d.jobs or job['status'] == 'error', 'the job did not finish'
    return job


def saved(lib):
    return [e for e in lib.entries if Path(e['path']).exists()]


# 8) download: server 1's address is refused; server 2's works
lib, d = downloader('dl', [[DOWN], [GOOD]])
job = run_job(d, {'kind': 'record'})
assert job['status'] != 'error', job.get('error')
assert d.browser.sniffs == [0, 1] and len(saved(lib)) == 1, (d.browser.sniffs, saved(lib))
assert not d.browser.records, 'recorded although a server worked'
ok.append('download: the first server\'s address was refused, the next server\'s downloaded')

# 9) download: the video never plays on server 1 (not even when the user is asked); server 2 has an address
lib, d = downloader('noplay', ['no-play', [GOOD]])
job = run_job(d, {'kind': 'record'})
assert job['status'] != 'error', job.get('error')
assert d.browser.records == [0] and d.browser.sniffs == [0, 1] and len(saved(lib)) == 1, vars(d.browser)
assert d.browser.whys == ['the video would not play'], d.browser.whys
ok.append('download: no play on the first server, the next server\'s video downloaded')

# 10) every server down: the job fails with the usual message, every server tried once
lib, d = downloader('alldown', [[DOWN], [DOWN], 'no-play'])
job = run_job(d, {'kind': 'record'})
assert job['status'] == 'error' and d.browser.sniffs == [0, 1, 2] and d.browser.records == [2], (job.get('status'), vars(d.browser))
assert not saved(lib)
ok.append('download: every server down: each tried once, then the job fails as before')

# 11) the picker's look: server 1's address can't be read, server 2's can; the download then goes back to
# server 2 if the page has to be opened again
lib, d = downloader('look', [[DOWN], [GOOD]])
res = d.browser_look(PAGE, {'kind': 'record', 'url': PAGE, 'reason': 'x'})
assert res['kind'] == 'video' and res.get('found'), res
assert d.found[PAGE]['server'] == 1 and d.found[PAGE]['links'][0] == GOOD, d.found[PAGE]
assert d.browser.closed == 1
d.found[PAGE]['links'] = [DOWN]   # the address stopped working before the download: the page is opened again
job = run_job(d, {'kind': 'video', 'height': 180})
assert job['status'] != 'error', job.get('error')
assert d.browser.sniffs == [0, 1, 1], d.browser.sniffs   # the second visit starts on server 2
assert len(saved(lib)) == 1
ok.append('picker: the look moved on to server 2; opened again later, the page went straight to server 2')

srv.shutdown()
for line in ok:
    print('ok  ', line)
print('SERVER TESTS PASSED')
