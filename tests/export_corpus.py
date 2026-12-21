"""Makes a real diagnostic log, full of made-up identifying details, for the export tests to anonymize.

Run as its own process (the made-up user's folders must be in the environment before the app loads):
    python tests/export_corpus.py ROOT
It runs real jobs through the app's own code (yt-dlp, ffmpeg, the library, the API call tracer, a crash
dump) against a small local web server reached under made-up site names, then prints, as JSON, every
identifying value it used, for a leak scan of the exported ZIP. Nothing here names a real site, person
or video."""
import functools, http.server, json, os, socket, subprocess, sys, threading, time
from pathlib import Path

ROOT = Path(sys.argv[1]).resolve()
USER = 'Synth Person'
SHORT = 'SYNTHP~1'                      # the 8.3 short form Windows uses in some temp paths
PC = 'SYNTH-DESKTOP-7Q'
HOME = ROOT / 'Users' / USER
FOLDER = HOME / 'OneDrive - Fakecorp Ltd' / 'Videos' / 'Synthetic Saga Collection'
TITLE = 'Synthetic Saga – Épisode 7 「夜の章」'
TITLE2 = 'Quiet Harbour Documentary Part 3'
SITE = 'www.synthflix-example.com'
CDN = 'media7.cdn-synthetic.net'
SECRETS = {
    'user': USER, 'short_user': SHORT, 'pc': PC, 'home': str(HOME), 'folder_parts': ['Fakecorp', 'Synthetic Saga Collection'],
    'titles': [TITLE, TITLE2, 'Épisode 7', '夜の章', 'Quiet Harbour'],
    'hosts': [SITE, CDN, 'synthflix-example', 'cdn-synthetic'],
    'email': 'synth.person@mail-example.org', 'ip': '198.51.100.23', 'ipv6': '2001:db8:85a3::8a2e:370:7334',
    'session': 'a81f3c9e5d7b2046e1f9c3a7b5d8e2f4', 'cookie': 'sid=Zx81kQ0pLm7Rt3Vw9Yb2Nc5Hd4Fg6Jk',
    'bearer': 'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJzeW50aCJ9.c2lnbmF0dXJlc3ludGg', 'account': 'synthperson42',
    'video_id': 'Qx7Lm2Pz9Kd', 'extractor': 'SynthTube', 'clipboard': 'my bank pin is 4821 and the code is 99-ALPHA',
    'mac': '3C:52:82:1F:A4:7E', 'guid': '6F9619FF-8B86-D011-B42D-00C04FC964FF',
}

HOME.mkdir(parents=True, exist_ok=True)
FOLDER.mkdir(parents=True, exist_ok=True)
os.environ.update({'USERNAME': USER, 'COMPUTERNAME': PC, 'USERPROFILE': str(HOME),
                   'APPDATA': str(HOME / 'AppData' / 'Roaming'), 'LOCALAPPDATA': str(HOME / 'AppData' / 'Local'),
                   'NO_PROXY': '*', 'no_proxy': '*'})

# the made-up sites all answer from this machine
_real = socket.getaddrinfo
socket.getaddrinfo = lambda host, *a, **k: _real('127.0.0.1' if host in (SITE, CDN) else host, *a, **k)

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
lg = applog.get('ytdlp')   # the lines below read as yt-dlp output of a job, as they would in a real log

site = ROOT / 'site'
site.mkdir(exist_ok=True)
ff = core.tool('ffmpeg')
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=3', '-f', 'lavfi', '-i', 'sine=d=3',
                '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest',
                '-metadata', f'title={TITLE}', '-metadata', f'comment=Downloaded from https://{SITE}/watch/7',
                '-f', 'hls', '-hls_time', '1', '-hls_playlist_type', 'vod', str(site / 'master.m3u8')], check=True)
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=2', '-c:v', 'libx264',
                '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-metadata', f'title={TITLE2}',
                '-metadata', f'artist={USER}', str(site / 'clip.mp4')], check=True)
(site / 'watch').mkdir(exist_ok=True)
(site / 'watch' / 'index.html').write_text(
    f'<html><head><title>{TITLE}</title></head><body><video controls>'
    f'<source src="http://{CDN}:PORT/master.m3u8?token={SECRETS["session"]}&amp;user={SECRETS["account"]}" '
    'type="application/x-mpegURL"></video></body></html>', 'utf-8')


class H(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *a, **k):
        super().__init__(*a, directory=str(site), **k)

    def log_message(self, *a):
        pass

    def handle(self):
        try:
            super().handle()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def end_headers(self):
        self.send_header('Set-Cookie', SECRETS['cookie'] + '; Path=/')
        super().end_headers()


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), H)
port = srv.server_address[1]
page = site / 'watch' / 'index.html'
page.write_text(page.read_text('utf-8').replace('PORT', str(port)), 'utf-8')
threading.Thread(target=srv.serve_forever, daemon=True).start()

lib = core.Library()
lib.entries.clear()
lib.settings['folder'] = str(FOLDER)
lib.save()
events = []
d = core.Downloader(lib, events.append, 'test')


def run(url, choice, title=None):
    job = d.add(url, choice, title)
    t = time.monotonic()
    while job['id'] in d.jobs and job['status'] != 'error' and time.monotonic() - t < 180:
        time.sleep(0.2)
    return job if job['id'] in d.jobs else dict(job, status='done')


# 1) a page whose player streams from another site (yt-dlp's own page reading, an HLS download)
j1 = run(f'http://{SITE}:{port}/watch/?session={SECRETS["session"]}&ref=home', {'kind': 'video'}, TITLE)
# 2) a direct file under another name
j2 = run(f'http://{CDN}:{port}/clip.mp4?sig=9d8c7b6a5f4e3d2c1b0a9f8e7d6c5b4a', {'kind': 'video'}, TITLE2)
# 3) a link that fails
j3 = run(f'http://{CDN}:{port}/missing/{SECRETS["video_id"]}.m3u8?u={SECRETS["account"]}', {'kind': 'video'})


# the window's calls, through the app's real call tracer
class Api:
    def clipboard(self):
        return SECRETS['clipboard'] + ' ' + SECRETS['email']

    def links(self, text):
        return [text]

    def rename(self, entry_id, title):
        return {'title': title, 'path': str(FOLDER / (title + '.mp4'))}

    def state(self):
        return {'entries': lib.entries, 'settings': lib.settings}


applog.traced(Api, quiet=('state',))
api = Api()
api.clipboard()
api.links(f'https://{SITE}/watch/7 and https://{SITE}/watch/8')
api.rename('abc123', TITLE2 + ' (director\'s cut)')

# what other parts of the app and its tools write that a test machine can't make for real: a site-specific
# extractor, a Windows crash, request headers, a network error, JSON from a page, encoded addresses
win_home = f'C:\\Users\\{USER}'
lines = [
    f'[{SECRETS["extractor"]}] Extracting URL: https://{SITE}/watch/{SECRETS["video_id"]}',
    f'[{SECRETS["extractor"]}] {SECRETS["video_id"]}: Downloading webpage',
    f'[{SECRETS["extractor"]}] {SECRETS["video_id"]}: Downloading m3u8 information',
    f'[info] {SECRETS["video_id"]}: Downloading 1 format(s): 1080p+audio-en',
    f'[debug] Invoking hlsnative downloader on "https%3A%2F%2F{CDN}%2Fhls%2Fmaster.m3u8%3Ftoken%3D{SECRETS["session"]}"',
    f'[download] Destination: {win_home}\\OneDrive - Fakecorp Ltd\\Videos\\Synthetic Saga Collection\\{TITLE}.f1080p.mp4',
    f'[Merger] Merging formats into "C:\\Users\\{SHORT}\\AppData\\Local\\Temp\\{TITLE}.mp4"',
    f'Deleting original file {TITLE}.f1080p.mp4 (pass -k to keep)',
    f"[debug] HTTP headers: {{'User-Agent': 'Mozilla/5.0', 'Referer': 'https://{SITE}/', 'Cookie': '{SECRETS['cookie']}', "
    f"'Authorization': 'Bearer {SECRETS['bearer']}', 'X-Forwarded-For': '{SECRETS['ip']}'}}",
    f'ERROR: [{SECRETS["extractor"]}] {SECRETS["video_id"]}: Unable to download JSON metadata: <urlopen error '
    f'[Errno 111] Connection refused> (caused by connecting to {SECRETS["ip"]}:443 and [{SECRETS["ipv6"]}]:443)',
    f'page data: {{"title":"{json.dumps(TITLE)[1:-1]}","stream":"https:\\/\\/{CDN}\\/v\\/{SECRETS["video_id"]}.m3u8",'
    f'"owner":"{SECRETS["account"]}","contact":"{SECRETS["email"]}","device":"{SECRETS["guid"]}"}}',
    f'adapter {SECRETS["mac"]} on {PC} ({PC.lower()}.local), share \\\\{PC}\\videos',
    f'Exception in thread job:\nTraceback (most recent call last):\n  File "{win_home}\\AppData\\Local\\Programs\\Basilisk 7'
    f'\\_internal\\core.py", line 1201, in _worker\nOSError: [WinError 32] The process cannot access the file because it '
    f'is being used by another process: \'{win_home}\\\\OneDrive - Fakecorp Ltd\\\\Videos\\\\{TITLE}.mp4\'',
    f'ffmpeg said:\nInput #0, mov,mp4,m4a,3gp,3g2,mj2, from \'{win_home}\\Videos\\{TITLE2}.mp4\':\n  Metadata:\n'
    f'    major_brand     : isom\n    title           : {TITLE2}\n    artist          : {USER}\n'
    f'    comment         : https://{SITE}/watch/7\n    encoder         : Lavf60.16.100\n'
    f'  Duration: 00:00:02.00, start: 0.000000, bitrate: 120 kb/s',
    '<!DOCTYPE html><html><head><title>' + TITLE + '</title><script>var cfg={"user":"' + SECRETS['account'] + '"}</script>'
    + '</head><body>' + 'x' * 3000 + '</body></html>',
]
for line in lines:
    lg.info('[deadbeef] %s', line)
lg.info('[deadbeef] a page address written in its encoded forms: %s %s', f'https:\\/\\/{SITE}\\/watch\\/7',
        f'https%3A%2F%2F{SITE}%2Fwatch%2F7')

with open(applog.log_dir() / 'crash.log', 'a', encoding='utf-8') as f:   # a native crash: faulthandler's own dump
    import faulthandler
    f.write(f'Fatal Python error: Segmentation fault\n\nCurrent thread 0x00001a2c (most recent call first):\n'
            f'  File "{win_home}\\AppData\\Local\\Programs\\Basilisk 7\\_internal\\webview\\platforms\\winforms.py", line 512 in run\n')
    f.flush()
    faulthandler.dump_traceback(f)

for h in __import__('logging').getLogger().handlers:
    h.flush()
srv.shutdown()
print(json.dumps({'secrets': SECRETS, 'jobs': [j1['status'], j2['status'], j3['status']],
                  'errors': [j1.get('error'), j2.get('error')], 'settings': lib.settings,
                  'names': [x for e in lib.entries for x in (e.get('title'), Path(str(e.get('path') or '')).stem)],
                  'log_dir': str(applog.log_dir()), 'port': port}))
