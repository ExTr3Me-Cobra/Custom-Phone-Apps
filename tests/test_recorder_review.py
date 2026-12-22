"""Checks for the hidden-browser recorder's sturdiness fixes, with synthetic data only:
- a recording piece that never arrives: the pieces after it aren't held in memory without end, and the
  recording is kept up to the gap and marked as stopped early;
- every piece arriving out of order still gives the whole file;
- a page that keeps sending the window to other sites ends the look instead of hanging until the timeout;
- a window whose page didn't load is closed (it used to stay open, hidden, until the app was closed);
- the page's log messages are rate-limited, kept on one line and short;
- a redirect to another host carries no cookie or login (subtitle files included);
- the crash file ages out like the other logs.
Everything is served from this machine. Run: python tests/test_recorder_review.py"""
import base64, http.server, os, sys, tempfile, threading, time, types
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

ok = []
n = 0


def session(**kw):
    global n
    n += 1
    s = recorder.Session('https://example.invalid/watch/1', {'id': f'rectest{n}'}, tmp / f'rec{n}',
                         lambda *a: None, lambda: False)
    s.tmp.mkdir(parents=True, exist_ok=True)
    for k, v in kw.items():
        setattr(s, k, v)
    return s


def b64(i):
    return base64.b64encode(bytes([i % 256]) * 2048).decode()


# ------------------------------------------------------------------ pieces out of order
s = session()
order = list(range(20))
order[3], order[9] = order[9], order[3]
for i in order:
    s.chunk(i, b64(i))
assert s.next_seq == 20 and not s.pending and not s.lost
assert s.part.stat().st_size == 20 * 2048
data = s.part.read_bytes()
assert all(data[i * 2048] == i for i in range(20))
ok.append('pieces arriving out of order still make the whole file, in order')

# ------------------------------------------------------------------ a piece that never arrives
s = session()
for i in range(0, 5):
    s.chunk(i, b64(i))
for i in range(6, 6 + recorder.MAX_PENDING + 10):   # piece 5 is lost
    s.chunk(i, b64(i))
assert s.lost and s.finished.is_set(), 'a lost piece must end the recording'
assert len(s.pending) == 0, f'{len(s.pending)} pieces still held in memory'
assert s.part.stat().st_size == 5 * 2048, 'the file ends at the gap'
s.chunk(5, b64(5))   # it turns up late: nothing is written after the gap any more
assert s.part.stat().st_size == 5 * 2048
ok.append(f'a lost piece: no more than {recorder.MAX_PENDING} pieces held, the file ends at the gap')

# record() hands back what was kept, marked as stopped early
calls = []
s.js = lambda code: calls.append(code)
s.status = {'playing': True, 'duration': 60}
s.started = {'ok': True, 'mime': 'video/webm'}
r = s.record()
assert r['partial'] and r['error'] == 'lost', r
assert any('stop(false)' in c for c in calls), 'the page is told to stop recording'
assert 'lost' in recorder.FRIENDLY
ok.append('record() keeps what came before the gap and says it stopped early')

# the page says it's done, but a piece in the middle never came
s2 = session()
for i in (0, 1, 3, 4):
    s2.chunk(i, b64(i))
s2.js = lambda code: None
s2.status = {'playing': True}
s2.started = {'ok': True}
real_clear = s2.finished.clear
s2.finished.clear = lambda: (real_clear(), setattr(s2, 'done', {'chunks': 5}), s2.finished.set())
orig_mono = time.monotonic
skip = [0.0]


def mono():   # the 30 s wait for the last pieces passes at once
    skip[0] += 1.0 if s2.done else 0.0
    return orig_mono() + skip[0]


recorder.time.monotonic = mono
try:
    r = s2.record()
finally:
    recorder.time.monotonic = orig_mono
assert r['partial'] and r['error'] == 'lost', r
assert s2.part.stat().st_size == 2 * 2048
ok.append('a gap the page reports at the end marks the recording as stopped early')

# ------------------------------------------------------------------ redirects to other sites
class FakeWindow:
    def __init__(self, sess, urls):
        self.sess, self.urls, self.loaded_with = sess, list(urls), []
        self.native = None

    def get_current_url(self):
        return self.urls[0]

    def load_url(self, u):
        self.loaded_with.append(u)
        if len(self.urls) > 1:
            self.urls.pop(0)
        threading.Thread(target=self.sess._on_loaded, daemon=True).start()

    def evaluate_js(self, code):
        return None

    def destroy(self):
        self.destroyed = True


s = session()
s._mute = lambda: None
s._watch = lambda: False
# first load is on the page's own site; every load after that ends up on another one
s.window = FakeWindow(s, ['https://media.example.invalid/watch/1'] + ['https://other-site.invalid/ad'] * 50)
s._on_loaded()                      # the page loads on its own site: ready
assert s.ready.is_set() and not s.foreign
s.ready.clear()
s.window.urls.pop(0)
s._on_loaded()                      # then a click-trap sends it away, again and again
assert s.wait(s.ready, 5), 'ready must be set once it gives up'
assert s.foreign and s.redirects == recorder.MAX_REDIRECTS + 1, (s.foreign, s.redirects)
ok.append(f'a page that keeps going to other sites gives up after {recorder.MAX_REDIRECTS} tries, without waiting for the timeout')

# open(): it raises, and BrowserGrabber closes the window
fake_webview = types.ModuleType('webview')
made = []


class Ev:
    def __init__(self):
        self.fns = []

    def __iadd__(self, fn):
        self.fns.append(fn)
        return self


def create_window(title, url, **kw):
    w = types.SimpleNamespace(events=types.SimpleNamespace(loaded=Ev(), closed=Ev()), destroyed=False)
    w.destroy = lambda: setattr(w, 'destroyed', True)
    w.native = None
    made.append(w)
    return w


fake_webview.create_window = create_window
sys.modules['webview'] = fake_webview
orig_init = recorder.Session.__init__


def quick(self, *a, **kw):
    orig_init(self, *a, **kw)
    self.foreign = True          # as if the page went elsewhere every time
    self.ready.set()


recorder.Session.__init__ = quick
try:
    try:
        recorder.BrowserGrabber().open('https://example.invalid/watch/2', {'id': 'opentest'}, tmp / 'open',
                                       lambda *a: None, lambda: False)
        raise AssertionError('open must fail')
    except recorder.RecorderError as e:
        assert e.code == 'load', e.code
finally:
    recorder.Session.__init__ = orig_init
assert made and made[-1].destroyed, 'the hidden window must be closed'

# a cancel while the page loads closes it too
cancel = threading.Event()
threading.Timer(0.3, cancel.set).start()
try:
    recorder.BrowserGrabber().open('https://example.invalid/watch/3', {'id': 'canctest'}, tmp / 'canc',
                                   lambda *a: None, cancel.is_set)
    raise AssertionError('open must be cancelled')
except core.Cancelled:
    pass
assert made[-1].destroyed, 'the hidden window must be closed on cancel'
del sys.modules['webview']
ok.append('the hidden window is closed when its page fails to load or the user cancels')

# ------------------------------------------------------------------ page log messages
records = []


class Grab(applog.logging.Handler):
    def emit(self, rec):
        records.append(rec.getMessage())


h = Grab()
recorder.lg.addHandler(h)
s = session()
api = recorder._PageApi(s)
for i in range(500):
    api.rec_log('info', f'line {i}\nforged entry\r\x1b[31m' + 'x' * 5000)
page = [m for m in records if m.startswith('[page ')]
assert len(page) == recorder.PAGE_LOG_LIMIT, len(page)
assert all('\n' not in m and '\r' not in m and '\x1b' not in m for m in page)
assert all(len(m) < 1100 for m in page)
api.rec_log('evil-level', 'hello')   # a made-up level is written as info, and not before the window ends
s.log_window -= 11
api.rec_log('info', 'after the pause')
assert any('more page messages left out' in m for m in records)
assert records[-1].endswith('after the pause')
recorder.lg.removeHandler(h)
ok.append(f'page log messages: {recorder.PAGE_LOG_LIMIT} per 10 s, one line, at most 1000 characters, the rest counted')

# ------------------------------------------------------------------ redirects drop cookies and logins
seen = {}


class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        seen.setdefault(self.server.server_port, []).append(
            (self.path, self.headers.get('Cookie'), self.headers.get('Authorization')))
        if self.path == '/go-away':
            self.send_response(302)
            self.send_header('Location', f'http://localhost:{other.server_port}/sub.vtt')
            self.end_headers()
            return
        if self.path == '/go-same':
            self.send_response(302)
            self.send_header('Location', f'http://127.0.0.1:{here.server_port}/sub.vtt')
            self.end_headers()
            return
        body = b'WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi.\n'
        self.send_response(200)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


here = http.server.ThreadingHTTPServer(('127.0.0.1', 0), H)
other = http.server.ThreadingHTTPServer(('127.0.0.1', 0), H)
for srv in (here, other):
    threading.Thread(target=srv.serve_forever, daemon=True).start()
os.environ['NO_PROXY'] = os.environ['no_proxy'] = '*'
s = session()
sent = {'Cookie': 'session=synthetic', 'Authorization': 'Bearer synthetic'}
text = s._fetch_text(f'http://127.0.0.1:{here.server_port}/go-away', sent)
assert text and 'Hi.' in text
assert seen[here.server_port][-1][1:] == ('session=synthetic', 'Bearer synthetic')
assert seen[other.server_port][-1] == ('/sub.vtt', None, None), seen[other.server_port]
text = s._fetch_text(f'http://127.0.0.1:{here.server_port}/go-same', sent)
assert seen[here.server_port][-1] == ('/sub.vtt', 'session=synthetic', 'Bearer synthetic')
start = s._read_start(f'http://127.0.0.1:{here.server_port}/go-away', sent, 64)
assert start.startswith('WEBVTT') and seen[other.server_port][-1] == ('/sub.vtt', None, None)
for srv in (here, other):
    srv.shutdown()
ok.append('a redirect to another host carries no cookie or login (subtitle files and playlist checks)')

# ------------------------------------------------------------------ crash file ages out
d = tmp / 'crash'
d.mkdir()
f = d / 'crash.log'
f.write_text('old crash dump\n', encoding='utf-8')
week = time.time() - 7 * 86400
os.utime(f, (week, week))
h = applog.open_crash_file(f)
h.close()
assert 'old crash dump' not in f.read_text(encoding='utf-8'), 'an old file is emptied'
f.write_text('recent crash dump\n', encoding='utf-8')
hour = time.time() - 3600
os.utime(f, (hour, hour))
h = applog.open_crash_file(f)
h.close()
assert 'recent crash dump' in f.read_text(encoding='utf-8') and f.read_text(encoding='utf-8').count('==== started') == 1
assert abs(f.stat().st_mtime - hour) < 2, 'the start line keeps the old time'
ok.append('crash.log: the start line keeps its old time, and an old one is emptied at start')

for line in ok:
    print('ok  -', line)
print(f'PASSED ({len(ok)} checks)')
