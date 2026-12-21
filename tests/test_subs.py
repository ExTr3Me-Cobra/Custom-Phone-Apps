"""Checks for collecting subtitle files and putting them into the saved video, with synthetic data only:
- subtitle files the player fetched over the network (seen from any frame, the page's own script never
  saw them) are downloaded with the headers the player sent, and turned into WebVTT (SRT too);
- a preview-thumbnail track (cues that name images) is left out, and the same text is kept once;
- each file's language is guessed from its name;
- the collected files end up in a synthetic MP4 as switchable subtitle tracks with those languages.
Everything is served from this machine. Run: python tests/test_subs.py"""
import functools, http.server, json, os, subprocess, sys, tempfile, threading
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

# ------------------------------------------------------------------ the language guess
for name, want in [('https://cdn.example.invalid/s/eng-2.vtt', 'eng'), ('https://cdn.example.invalid/s/en.vtt', 'en'),
                   ('https://cdn.example.invalid/subs/English.vtt', 'en'), ('https://cdn.example.invalid/x/abc_es.srt', 'es'),
                   ('https://cdn.example.invalid/t/en-US.vtt', 'en'), ('https://cdn.example.invalid/t/track1.vtt', 'und'),
                   ('https://cdn.example.invalid/v/thumbnails.vtt', 'und')]:
    assert recorder.sub_lang(name) == want, (name, recorder.sub_lang(name))
assert recorder.sub_lang('', 'Spanish (CC)') == 'es'
ok.append('language guessed from file names and labels, "und" when unknown')

# ------------------------------------------------------------------ files served from this machine
site = tmp / 'site'
site.mkdir()
ENG = 'WEBVTT\n\n00:00:00.500 --> 00:00:01.500\nHello there.\n\n00:00:02.000 --> 00:00:03.000\nSecond line.\n'
SPA_SRT = '1\r\n00:00:00,500 --> 00:00:01,500\r\nHola.\r\n\r\n2\r\n00:00:02,000 --> 00:00:03,000\r\nAdios.\r\n'
THUMBS = ('WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nsprite.jpg#xywh=0,0,160,90\n\n'
          '00:00:02.000 --> 00:00:04.000\nsprite.jpg#xywh=160,0,160,90\n')
(site / 'eng.vtt').write_text(ENG, encoding='utf-8')
(site / 'eng-copy.vtt').write_text(ENG, encoding='utf-8')
(site / 'spanish.srt').write_text(SPA_SRT, encoding='utf-8')
(site / 'thumbs.vtt').write_text(THUMBS, encoding='utf-8')
(site / 'error.vtt').write_text('<html>not found</html>', encoding='utf-8')
seen_referers = {}


class Handler(http.server.SimpleHTTPRequestHandler):
    def do_GET(self):
        seen_referers[self.path] = self.headers.get('Referer')
        # this file is only given to the player's own frame, like a host that checks who asks
        if self.path == '/eng.vtt' and self.headers.get('Referer') != PLAYER:
            self.send_error(403)
            return
        super().do_GET()

    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(Handler, directory=str(site)))
threading.Thread(target=srv.serve_forever, daemon=True).start()
BASE = f'http://127.0.0.1:{srv.server_address[1]}'
PLAYER = BASE + '/player/'

s = recorder.Session('https://example.invalid/show/1', {'id': 'testtest'}, tmp / 'rec', lambda *a: None, lambda: False)
s.js = lambda code: []  # the page's own script sees no tracks: the player lives in another site's frame
for name in ('thumbs.vtt', 'eng.vtt', 'eng-copy.vtt', 'spanish.srt', 'error.vtt'):
    s.net.add(f'{BASE}/{name}', 200, 'GET', 'text/vtt', 300, {'Referer': PLAYER, 'Sec-Fetch-Dest': 'empty'})
assert len(s.net.subs) == 5, s.net.subs
got = s.subtitles()
langs = [core.lang3(g[1]) for g in got]
assert langs == ['eng', 'spa'], got
texts = [Path(g[0]).read_text('utf-8') for g in got]
assert texts[0].startswith('WEBVTT') and 'Hello there.' in texts[0]
assert texts[1].startswith('WEBVTT') and '00:00:00.500 --> 00:00:01.500' in texts[1] and 'Hola.' in texts[1]
assert seen_referers.get('/eng.vtt') == PLAYER, seen_referers
ok.append('network subtitle files fetched with the player\'s own headers; thumbnails, copies and junk left out')

# the page's own script found a track too: it is kept, and the same file from the network is not added twice
s2 = recorder.Session('https://example.invalid/show/1', {'id': 'testtes2'}, tmp / 'rec2', lambda *a: None, lambda: False)
s2.js = lambda code: [{'lang': 'en', 'label': 'English', 'vtt': ENG}]
s2.net.add(f'{BASE}/eng-copy.vtt', 200, 'GET', 'text/vtt', 300, {'Referer': PLAYER})
s2.net.add(f'{BASE}/spanish.srt', 200, 'GET', 'text/vtt', 300, {'Referer': PLAYER})
got2 = s2.subtitles()
assert [(g[1], g[2]) for g in got2] == [('en', 'English'), ('es', '')], got2
ok.append('tracks from the page and from the network merged without repeats')

# ------------------------------------------------------------------ into the saved file
ff = core.tool('ffmpeg')
mp4 = tmp / 'clip.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=4', '-f', 'lavfi', '-i',
                'sine=f=440:d=4', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
                '-shortest', str(mp4)], check=True)
why = core.tidy(str(mp4), {'title': 'Synthetic clip'}, None, got)
assert why is None, why
r = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-show_entries', 'stream=codec_type,codec_name:stream_tags=language',
                    '-of', 'json', str(mp4)], capture_output=True, text=True)
streams = json.loads(r.stdout)['streams']
subs = [(x['codec_name'], x.get('tags', {}).get('language')) for x in streams if x['codec_type'] == 'subtitle']
assert subs == [('mov_text', 'eng'), ('mov_text', 'spa')], streams
ok.append('saved MP4 has the English and Spanish subtitles as switchable tracks')

srv.shutdown()
for line in ok:
    print('ok  ', line)
print('SUBTITLE TESTS PASSED')
