"""Checks that Basilisk 7 backs off when a site says it is getting too many requests, with synthetic data only:
- a site that answers "429 Too Many Requests" with a Retry-After is left alone for as long as it asked
  (the wait is read from the real error the downloader gives, from a server on this machine);
- a look asked for during a short cool-down waits it out before asking again, and the site sees the gap;
- a long cool-down is reported to the picker instead of asking the site again;
- links for a cooling site are not looked at ahead of time;
- without a Retry-After the waits grow 30 s, 1, 2, 5, 10 minutes; a success starts them over;
- after a "slow down", streams come in fewer pieces at once; other sites are not affected;
- jobs for one site start a short gap apart, and a cancelled job stops waiting;
- the downloader's own retries pause before trying again, growing, never straight away.
Run: python tests/test_polite.py"""
import http.server, os, sys, tempfile, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
core.tools_blocked = lambda: None  # (the Windows helper-program check: this test runs on any system)

failed = 0


def check(name, ok, got=''):
    global failed
    print(('ok   ' if ok else 'FAIL ') + name + ('' if ok else f'  got: {got}'))
    failed += not ok


# ---- a site on this machine that says "too many requests" to everything
hits: list[float] = []


class Busy(http.server.BaseHTTPRequestHandler):
    def _busy(self):
        hits.append(time.time())
        self.send_response(429, 'Too Many Requests')
        self.send_header('Retry-After', '3')
        self.send_header('Content-Length', '0')
        self.end_headers()

    do_GET = do_HEAD = _busy

    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Busy)
srv.handle_error = lambda *a: None
threading.Thread(target=srv.serve_forever, daemon=True).start()
url = f'http://127.0.0.1:{srv.server_port}/clip.mp4'

core.polite = polite = core.Polite()
ins = core.Inspector()
t0 = time.monotonic()
first = ins.look(url)
took = time.monotonic() - t0
check('a "too many requests" answer is an error for the picker (not a hidden-browser try)', first.get('kind') == 'error', first)
left = polite.cooling(url)
check('the site is left alone for the 3 s it asked (Retry-After read from the real error)', 1.5 < left <= 3.0, left)
check('in plain words, without opening the page in the hidden browser', 'too many requests' in first.get('error', '')
      and first.get('can_record') is False, first)
n_first = len(hits)
check(f'the first look asked the site only a few times ({n_first})', 1 <= n_first <= 4, n_first)
check(f'without hammering: its own retries paused ({took:.1f}s)', n_first == 1 or took >= 0.5, took)

check('a cooling site is not looked at ahead of time', ins.prefetch(url) is False)

before = len(hits)
t0 = time.time()
ins.look(url)
check('a look during a short cool-down waits it out before asking', len(hits) > before and hits[before] - t0 >= left - 0.3,
      [round(h - t0, 2) for h in hits[before:]])

polite.until[polite.host(url)] = time.time() + 120
before = len(hits)
long = ins.look(url)
check('a long cool-down is reported instead of asking the site', len(hits) == before and 'slow down' in long.get('error', ''),
      long)
check('and says for how long', '2 minutes' in long.get('error', '') or '120 seconds' in long.get('error', '')
      or '119 seconds' in long.get('error', ''), long.get('error'))
srv.shutdown()

# ---- the rules
p = core.Polite()
a, b = 'https://video.example.test/watch/1', 'https://other.example.test/v/2'
steps = []
for _ in range(7):
    steps.append(round(p.throttled(a)))
check('without Retry-After the waits grow and stop at 10 minutes', steps == [30, 60, 120, 300, 600, 600, 600], steps)
check('the same site under www. is the same site', p.cooling('https://www.video.example.test/x') > 590)
check('another site is not affected', p.cooling(b) == 0 and p.pieces(b) == core.Polite.PIECES)
check('a site that said slow down gets fewer pieces at once', p.pieces(a) == core.Polite.PIECES_SLOW, p.pieces(a))
p.fine(a)
p.until.clear()
check('a success starts the waits over', round(p.throttled(a)) == 30)
check('a Retry-After longer than the step is honoured', round(core.Polite().throttled(a, 90)) == 90)
check('a silly Retry-After is capped at 15 minutes', round(core.Polite().throttled(a, 10 ** 6)) == 900)
check('only "too many requests" errors start a cool-down',
      not core.Polite().note_error(a, 'HTTP Error 404: Not Found') and core.Polite().note_error(a, 'HTTP Error 429: Too Many Requests'))


class Fake(Exception):
    pass


class Resp:
    headers = {'Retry-After': 'Wed, 21 Oct 2099 07:28:00 GMT'}


inner = Fake('429')
inner.response = Resp()
outer = RuntimeError('wrapped')
outer.__cause__ = inner
check('a Retry-After given as a date is read too', (core._retry_after(outer) or 0) > 10 ** 6)

# jobs a short gap apart; a cancelled one stops waiting
p = core.Polite()
p.GAP = 0.5
t0 = time.monotonic()
p.wait_turn(a)
p.wait_turn(a)
gap = time.monotonic() - t0
check(f'two jobs for one site start a gap apart ({gap:.2f}s)', 0.45 <= gap < 1.0, gap)
t0 = time.monotonic()
p.wait_turn(b)
check('a job for another site does not wait', time.monotonic() - t0 < 0.05)
p.throttled(a, 60)
told = []
t0 = time.monotonic()
ok = p.wait_turn(a, cancelled=lambda: time.monotonic() - t0 > 0.4, tell=told.append)
check('a cancelled job stops waiting', ok is False and time.monotonic() - t0 < 1.0)
check('and was told how long the wait was', told and 55 < told[0] <= 60, told)

# the downloader's own retries
opts = core.ydl_base(None)
fn = opts.get('retry_sleep_functions') or {}
check('retries pause for every kind of request', {'http', 'fragment', 'extractor'} <= set(fn), fn)
pauses = [fn['fragment'](n) for n in range(10)]
check('growing pauses, never straight away, at most 5 s', pauses[0] > 0 and pauses == sorted(pauses) and max(pauses) <= 5, pauses)
check('ten retries take under half a minute in all', sum(pauses) < 30, sum(pauses))
check('words for a wait', core.wait_words(30) == '30 seconds' and core.wait_words(300) == '5 minutes')

print('all passed' if not failed else f'{failed} FAILED')
sys.exit(1 if failed else 0)
