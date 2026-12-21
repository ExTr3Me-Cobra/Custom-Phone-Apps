"""Checks for looking at queued links ahead of time (Inspector.prefetch), with synthetic data only:
- a real look at a clip served from this machine, started ahead of time, is reused by the picker's look
  (the site is asked once, and the picker gets the same sizes it would have got);
- a look asked for while the one made ahead of time is still running waits for it instead of asking again;
- at most two looks run ahead at once; one still waiting for its turn is skipped and done right away instead;
- the same link isn't looked at twice ahead of time; a look ahead that failed is simply done again.
Run: python tests/test_prefetch.py"""
import functools, http.server, os, subprocess, sys, tempfile, threading, time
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


# ---- a real look, at a clip served from this machine
site = tmp / 'site'
site.mkdir()
subprocess.run([core.tool('ffmpeg'), '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=2', '-f', 'lavfi',
                '-i', 'sine=d=2', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest',
                str(site / 'clip.mp4')], check=True)
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(Quiet, directory=str(site)))
srv.handle_error = lambda *a: None  # the downloader closes its probe connections early
threading.Thread(target=srv.serve_forever, daemon=True).start()
url = f'http://127.0.0.1:{srv.server_port}/clip.mp4'

plain = core.Inspector().look(url)
check('a plain look finds the clip', plain.get('kind') == 'video' and plain.get('options'), plain)

ins = core.Inspector()
calls = []
real = ins._look
ins._look = lambda u: (calls.append(u), real(u))[1]
check('prefetch starts', ins.prefetch(url) is True)
check('the same link is not looked at twice ahead', ins.prefetch(url) is False)
deadline = time.time() + 60
while not ins.ahead[url][1].done() and time.time() < deadline:
    time.sleep(0.05)
t0 = time.monotonic()
got = ins.look(url)
quick = time.monotonic() - t0
check('the picker\'s look reuses the one made ahead (site asked once)', calls == [url], calls)
check('and answers at once', quick < 0.05, f'{quick:.3f}s')
check('with the same sizes as a plain look', [o['id'] for o in got.get('options', [])] == [o['id'] for o in plain['options']], got)
check('and the download can still reuse what was learned', ins.take(url) is not None)
srv.shutdown()

# ---- the rules, with a stand-in for the site that takes a known time
ins = core.Inspector()
running, peak, started = [0], [0], []
lock = threading.Lock()


def slow(u):
    with lock:
        running[0] += 1
        peak[0] = max(peak[0], running[0])
        started.append(u)
    time.sleep(0.6)
    with lock:
        running[0] -= 1
    if u.endswith('/bad'):
        raise RuntimeError('made-up failure')
    return {'kind': 'video', 'url': u, 'n': started.count(u)}


ins._look = slow
for u in ('https://example.test/a', 'https://example.test/b', 'https://example.test/c'):
    ins.prefetch(u)
time.sleep(0.2)
check('at most two run ahead at once', peak[0] == 2 and len(started) == 2, (peak[0], started))
t0 = time.monotonic()
r = ins.look('https://example.test/c')   # still waiting for a free slot: looked at now instead
check('a look still waiting its turn is done right away', r['n'] == 1 and time.monotonic() - t0 < 0.9, (r, time.monotonic() - t0))
t0 = time.monotonic()
r = ins.look('https://example.test/a')   # running: waited for, not repeated
check('a running look is waited for, not repeated', started.count('https://example.test/a') == 1 and r['n'] == 1, started)
time.sleep(1.0)
check('the skipped look never ran ahead as well', started.count('https://example.test/c') == 1, started)

ins.prefetch('https://example.test/bad')
time.sleep(0.8)
try:
    ins.look('https://example.test/bad')
except RuntimeError:
    pass
check('a look ahead that failed is done again', started.count('https://example.test/bad') == 2, started)

if failed:
    print(f'{failed} PREFETCH TEST(S) FAILED')
    sys.exit(1)
print('PREFETCH TESTS PASSED')
