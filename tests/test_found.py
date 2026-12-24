"""Checks for the hidden browser's look while the picker waits, with synthetic data only (no real site):
- a page the downloader can't read: the hidden browser (here a stand-in that answers like the real one) finds
  the video's address, and the picker gets the normal list of sizes, not the screen-capture offer;
- downloading from that list uses the address found, at the size picked, with the subtitle files found
  put in as tracks, without opening the page again;
- an address that stopped working by then: the page is opened again and the download still happens;
- nothing found: the screen-capture offer, marked as looked at; a look can be stopped from the picker.
Everything is served from this machine. Run: python tests/test_found.py"""
import functools, http.server, json, os, subprocess, sys, tempfile, threading, time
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

ff = core.tool('ffmpeg')
SECS = 4
site = tmp / 'site'
site.mkdir()
for h in (180, 360):
    subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'testsrc2=s={h * 16 // 9}x{h}:r=25:d={SECS}', '-f', 'lavfi',
                    '-i', f'sine=d={SECS}', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-g', '50',
                    '-c:a', 'aac', '-shortest', '-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod',
                    '-hls_segment_filename', str(site / f'v{h}_%02d.ts'), str(site / f'v{h}.m3u8')], check=True)
(site / 'master.m3u8').write_text('#EXTM3U\n'
                                  '#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180\nv180.m3u8\n'
                                  '#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360\nv360.m3u8\n')
(site / 'page.html').write_text('<html><head><title>Plain page</title></head><body><div id="player"></div></body></html>')
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(Quiet, directory=str(site)))
threading.Thread(target=srv.serve_forever, daemon=True).start()
BASE = f'http://127.0.0.1:{srv.server_address[1]}/'
PAGE = BASE + 'page.html'
GOOD, GONE = BASE + 'master.m3u8', BASE + 'expired/master.m3u8'
SUB = 'WEBVTT\n\n00:00:00.500 --> 00:00:01.500\nHello there.\n'


class FakeSession:
    """Answers like recorder.Session: what the page played, its title and the subtitles its player fetched."""
    def __init__(self, browser, job, tmp_dir, report, cancelled):
        self.b, self.job, self.tmp, self.report, self.cancelled = browser, job, Path(tmp_dir), report, cancelled
        self.page, self.net, self.status = PAGE, None, {}
        self.link_headers = {GOOD: {'Referer': BASE, 'Sec-Fetch-Dest': 'empty'}}
        self.link_kinds = {GOOD: 'hls'}

    def sniff(self):
        self.b.sniffs += 1
        self.report(None, 'Looking for the video on the page.')
        if self.b.mode == 'slow':
            while not self.cancelled():
                time.sleep(0.1)
            raise core.Cancelled()
        self.job['_page_lang'] = {'state': 'selected', 'kind': 'option', 'eng': True, 'dub': 1, 'sub': 1}
        links = {'good': [GOOD], 'expire': [GONE] if self.b.sniffs == 1 else [GOOD], 'none': []}[self.b.mode]
        return links, {'title': 'Synthetic Episode English Sub', 'duration': SECS, 'ua': 'Mozilla/5.0 (test)'}

    def subtitles(self):
        (self.tmp / 'subs').mkdir(parents=True, exist_ok=True)
        f = self.tmp / 'subs' / 'sub0.vtt'
        f.write_text(SUB, encoding='utf-8')
        return [(str(f), 'en', '')]

    def refresh(self):
        return [], {}

    def record(self):
        raise recorder.RecorderError('nothing', 'no recording in this test')

    def close(self):
        self.b.closed += 1


class FakeBrowser:
    def __init__(self, mode):
        self.mode, self.sniffs, self.closed = mode, 0, 0

    def open(self, url, job, tmp_dir, report, cancelled):
        return FakeSession(self, job, tmp_dir, report, cancelled)


def downloader(name, mode):
    lib = core.Library()
    lib.entries.clear()
    lib.settings['folder'] = str(tmp / name)
    (tmp / name).mkdir(parents=True, exist_ok=True)
    events = []
    d = core.Downloader(lib, events.append, 'test')
    d.browser = FakeBrowser(mode)
    return lib, events, d


def look(d):
    said = []
    res = d.inspector.look(PAGE)
    assert res['kind'] == 'record', res
    return d.browser_look(PAGE, res, said.append), said


def run_job(d, choice):
    job = d.add(PAGE, choice)
    end = time.time() + 180
    while job['id'] in d.jobs and time.time() < end:
        time.sleep(0.2)
    assert job['id'] not in d.jobs, 'the job did not finish'
    return job


def probe(path):
    r = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-show_entries', 'stream=codec_type,height:stream_disposition=attached_pic:stream_tags=language',
                        '-of', 'json', str(path)], capture_output=True, text=True)
    return json.loads(r.stdout)['streams']


ok = []
# 1) found: the picker gets sizes; the download uses the address found, at the size picked, with subtitles
lib, events, d = downloader('found', 'good')
res, said = look(d)
assert res['kind'] == 'video' and res.get('found'), res
heights = sorted({o.get('height') for o in res['options'] if o.get('height')})
assert heights == [180, 360], res['options']
assert res['title'] == 'Synthetic Episode English Dub' and res['sub_files'] == 1 and 'dub' in res['language'].lower(), res
assert said and 'hidden browser' in said[0], said
assert d.browser.closed == 1 and PAGE in d.found
ok.append(f'page the downloader can\'t read: the hidden browser found it, picker shows {heights}, "{res["language"]}"')
job = run_job(d, {'kind': 'video', 'height': 180})
assert job['status'] != 'error', job.get('error')
assert d.browser.sniffs == 1, 'the page was opened again'
entries = [e for e in lib.entries if Path(e['path']).exists()]
assert len(entries) == 1, entries
st = probe(entries[0]['path'])
assert [s['height'] for s in st if s['codec_type'] == 'video' and not s.get('disposition', {}).get('attached_pic')] == [180], st
assert [s.get('tags', {}).get('language') for s in st if s['codec_type'] == 'subtitle'] == ['eng'], st
assert Path(entries[0]['path']).stem == 'Synthetic Episode English Dub', entries[0]['path']
assert PAGE not in d.found and not any(p.name.startswith('look') for p in core.temp_dir().glob('look*'))
ok.append('download from the picker used the address found: 180p as picked, English subtitles added, page not reopened')

# 2) the address found stopped working before the download: the page is opened again, and it still works
# (the stand-in hands out an address that doesn't work on its first visit and a working one after)
lib, events, d = downloader('expire', 'expire')
res = d.browser_look(PAGE, {'kind': 'record', 'url': PAGE, 'reason': 'x'})
assert res['kind'] == 'record' and res.get('looked'), res   # an address that can't be read is not offered
d.found[PAGE] = {'at': time.time(), 'links': [GONE], 'headers': {}, 'kinds': {}, 'page': PAGE,
                 'st': {'title': 'Synthetic Episode', 'duration': SECS}, 'subs': [], 'folder': str(tmp / 'gone'),
                 'title': 'Synthetic Episode', 'page_lang': None}
job = run_job(d, {'kind': 'video', 'height': 360})
assert job['status'] != 'error', job.get('error')
assert d.browser.sniffs == 2, d.browser.sniffs
assert len([e for e in lib.entries if Path(e['path']).exists()]) == 1
ok.append('address no longer working: the page was opened again and the video still downloaded')

# 3) nothing found: the screen-capture offer, marked as looked at
lib, events, d = downloader('none', 'none')
res, _ = look(d)
assert res['kind'] == 'record' and res.get('looked') and PAGE not in d.found, res
ok.append('nothing found: the screen-capture offer, saying the hidden browser looked too')

# 4) the picker closed while it looked: the look stops
lib, events, d = downloader('slow', 'slow')
out = {}
t = threading.Thread(target=lambda: out.setdefault('res', look(d)[0]))
t.start()
end = time.time() + 30
while PAGE not in d.looks and time.time() < end:
    time.sleep(0.05)
started = time.time()
d.stop_look(PAGE)
t.join(30)
assert not t.is_alive() and out['res']['kind'] == 'record' and time.time() - started < 5, out
assert d.browser.closed == 1 and PAGE not in d.looks
ok.append('closing the picker stops the look and closes the hidden window')

srv.shutdown()
for line in ok:
    print('ok  ', line)
print('FOUND TESTS PASSED')
