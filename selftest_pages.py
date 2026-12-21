"""Made-up player pages for the hidden-window self-test (app.py --selftest-browser).

Everything is served from this PC under four different addresses (two ports, each as "localhost" and as
"127.0.0.1"), which the browser treats as four unrelated sites. The pages imitate the awkward ways real
players load video; none of them is a copy of any real site.

  nested     the player is three frames deep, each frame from another address; the innermost frame is created
             by a script after a delay and its player waits again before it loads anything. The playlist has no
             file ending, is declared as plain text, lists two qualities, a separate sound track and subtitles,
             and is only handed over when asked for from the player's page.
  dash       a blob/MSE player: the page builds the video itself from pieces. Its DASH playlist is reached
             through a redirect, has no file ending and is declared as "octet-stream".
  mp4        a plain <video> whose file is reached through a redirect, has no file ending, and is only handed
             over with the cookie the page set.
  expired    the playlist's address stops working after its first use; a reload gives a new one.
  drmlist    the playlist says the video is copy-protected: must be refused.
  drmplayer  the player sets up protected playback: must be refused.
  mse        a blob/MSE player that never fetches a playlist: must be reported as such, not as "no video".
"""
import http.server
import re
import threading
from pathlib import Path

COOKIE = 'sess=s3cr3t-cookie-value-1234567890'
CODEC = 'video/mp4; codecs="avc1.4d401e"'


def make_media(folder: Path, core) -> None:
    """Eight seconds of test video in every shape the pages need."""
    ff = core.tool('ffmpeg')
    video = ['-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=30:duration=8']
    sound = ['-f', 'lavfi', '-i', 'sine=frequency=440:duration=8']
    x264 = ['-c:v', 'libx264', '-profile:v', 'main', '-level', '3.0', '-g', '60', '-keyint_min', '60', '-sc_threshold', '0',
            '-pix_fmt', 'yuv420p']
    hls = ['-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod']

    def run(*args):
        r = core.run([ff, '-y', '-v', 'error', *args], 240)
        assert r.returncode == 0, (args[-1], r.stderr[-600:])
    for d in ('a', 'n', 'd', 'f'):
        (folder / d).mkdir(parents=True, exist_ok=True)
    # a: one ordinary stream, picture and sound together
    run(*video, *sound, *x264, '-c:a', 'aac', *hls, '-hls_segment_filename', (folder / 'a' / 'p%d.ts').as_posix(), (folder / 'a' / 'media.m3u8').as_posix())
    # n: two qualities without sound, the sound on its own, subtitles
    run(*video, *x264, '-an', *hls, '-hls_segment_filename', (folder / 'n' / 'v360_%d.ts').as_posix(), (folder / 'n' / 'v360.m3u8').as_posix())
    run(*video, '-vf', 'scale=320:180', *x264, '-an', *hls, '-hls_segment_filename', (folder / 'n' / 'v180_%d.ts').as_posix(), (folder / 'n' / 'v180.m3u8').as_posix())
    run(*sound, '-vn', '-c:a', 'aac', *hls, '-hls_segment_filename', (folder / 'n' / 'aud_%d.ts').as_posix(), (folder / 'n' / 'aud.m3u8').as_posix())
    (folder / 'n' / 'sub.vtt').write_text('WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n00:00:01.000 --> 00:00:04.000\nA test subtitle\n\n'
                                          '00:00:05.000 --> 00:00:07.000\nAnd another\n', 'utf-8')
    (folder / 'n' / 'sub.m3u8').write_text('#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:8\n#EXT-X-PLAYLIST-TYPE:VOD\n'
                                           '#EXTINF:8.0,\nsub.vtt\n#EXT-X-ENDLIST\n', 'utf-8')
    # d: DASH (picture is stream 0, sound is stream 1)
    run(*video, *sound, *x264, '-c:a', 'aac', '-f', 'dash', '-seg_duration', '2', '-use_template', '1', '-use_timeline', '0',
        '-init_seg_name', 'init-$RepresentationID$.m4s', '-media_seg_name', 'chunk-$RepresentationID$-$Number%05d$.m4s',
        (folder / 'd' / 'list.mpd').as_posix())
    # f: a plain file
    run(*video, *sound, *x264, '-c:a', 'aac', '-movflags', '+faststart', (folder / 'f' / 'video.mp4').as_posix())


MSE_PLAYER = '''
async function play(withList) {
  if (window.started) return; window.started = 1;
  if (withList) { const t = await (await fetch("/d/go")).text(); document.title = "list " + t.length; }
  const v = document.getElementById("v"); v.muted = true;
  const ms = new MediaSource(); v.src = URL.createObjectURL(ms);
  await new Promise((r) => ms.addEventListener("sourceopen", r, { once: true }));
  const sb = ms.addSourceBuffer('%s');
  const add = (buf) => new Promise((r) => { sb.addEventListener("updateend", r, { once: true }); sb.appendBuffer(buf); });
  await add(await (await fetch("/d/init-0.m4s")).arrayBuffer());
  for (let i = 1; i < 20; i++) {
    const r = await fetch("/d/chunk-0-" + String(i).padStart(5, "0") + ".m4s");
    if (!r.ok) break;
    await add(await r.arrayBuffer());
    if (i === 1) v.play().catch(() => {});
  }
  ms.endOfStream();
}''' % CODEC

TRAP = '<a href="http://ads.invalid/" target="_blank" style="position:absolute;inset:0;opacity:0;z-index:5"></a>'
BOX = '<!doctype html><title>player</title><body style="margin:0;background:#000"><div id="player" style="position:relative;width:800px;height:450px">'


class Pages:
    def __init__(self, folder: Path):
        self.folder = folder
        self.hits: list[tuple] = []     # (path, was it handed over, had the cookie)
        self.tokens = 0
        self.strict_to = None
        self.used: set[str] = set()
        self.servers = [http.server.ThreadingHTTPServer(('127.0.0.1', 0), self._handler()) for _ in range(2)]
        for s in self.servers:
            threading.Thread(target=s.serve_forever, daemon=True).start()
        p1, p2 = (s.server_address[1] for s in self.servers)
        self.site, self.a, self.b, self.c = (f'http://localhost:{p1}', f'http://127.0.0.1:{p1}',
                                             f'http://localhost:{p2}', f'http://127.0.0.1:{p2}')

    def url(self, name: str) -> str:
        # (the cookie page is on a numeric address: Python's cookie handling ignores cookies for the bare name "localhost")
        return f'{self.a if name == "mp4" else self.site}/watch/{name}'

    def frame(self, src: str) -> str:
        return f'<iframe src="{src}" width="800" height="450" frameborder="0" allow="autoplay; encrypted-media"></iframe>'

    def top(self, name: str) -> tuple[str, dict]:
        head = f'<!doctype html><title>Test video {name}</title><body><h1>Test video {name}</h1>'
        if name == 'nested':
            return head + self.frame(f'{self.a}/wrap1'), {}
        if name == 'mp4':
            return head + '<video id="v" src="/f/go" width="640" height="360" autoplay muted playsinline></video>', {'Set-Cookie': COOKIE + '; Path=/'}
        if name == 'drmplayer':
            return head + ('<video id="v" width="640" height="360"></video><script>'
                           'navigator.requestMediaKeySystemAccess("org.w3.clearkey", [{initDataTypes: ["cenc"], '
                           f"videoCapabilities: [{{contentType: '{CODEC}'}}]}}])"
                           '.then((a) => a.createMediaKeys()).then((k) => document.getElementById("v").setMediaKeys(k))'
                           '.then(() => { document.title = "keys set"; }).catch((e) => { document.title = "no keys " + e; });</script>'), {}
        return head + self.frame(f'{self.c}/embed/{name}'), {}

    def embed(self, name: str) -> str:
        video = '<video id="v" width="800" height="450"></video></div>'
        button = '<button class="big-play-button" style="position:absolute;left:350px;top:200px" onclick="go()">Play</button>'
        if name == 'nested':     # the player only appears 2.5 s after its frame loads, and loads its list when played
            return (BOX + TRAP + video + '<script>setTimeout(() => { const b = document.createElement("button");'
                    ' b.className = "big-play-button"; b.textContent = "Play"; b.style.cssText = "position:absolute;left:350px;top:200px";'
                    ' b.onclick = async () => { if (window.s) return; window.s = 1; const t = await (await fetch("/n/master")).text();'
                    ' document.title = "loaded " + t.length; }; document.getElementById("player").appendChild(b); }, 2500);</script>')
        if name in ('dash', 'mse'):
            return BOX + button + video + f'<script>{MSE_PLAYER}\nfunction go() {{ play({str(name == "dash").lower()}); }}</script>'
        if name == 'expired':
            self.tokens += 1
            return (BOX + TRAP + button + video + '<script>async function go(){ if (window.s) return; window.s = 1;'
                    f' const t = await (await fetch("/x/master?t={self.tokens}")).text(); document.title = "loaded " + t.length; }}</script>')
        if name == 'drmlist':
            return (BOX + button + video + '<script>async function go(){ if (window.s) return; window.s = 1;'
                    ' const t = await (await fetch("/p/master")).text(); document.title = "loaded " + t.length; }</script>')
        return BOX + video

    def _handler(self):
        me = self

        class H(http.server.BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'

            def log_message(self, *a):
                pass

            def send(self, code, ctype, body: bytes, extra: dict | None = None):
                self.send_response(code)
                self.send_header('Content-Type', ctype)
                self.send_header('Content-Length', str(len(body)))
                self.send_header('Access-Control-Allow-Origin', '*')
                self.send_header('Cache-Control', 'no-store')
                for k, v in (extra or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                if self.command != 'HEAD':
                    self.wfile.write(body)

            def do_HEAD(self):
                self.do_GET()

            def do_GET(self):
                try:
                    self.answer()
                except (BrokenPipeError, ConnectionError):
                    pass

            def note(self, path, ok):
                me.hits.append((path, ok, COOKIE in (self.headers.get('Cookie') or '')))

            def answer(self):
                path, _, query = self.path.partition('?')
                ref = self.headers.get('Referer') or ''
                f = me.folder
                if path.startswith('/watch/'):
                    body, extra = me.top(path[7:])
                    return self.send(200, 'text/html', body.encode(), extra)
                if path == '/wrap1':
                    return self.send(200, 'text/html', ('<!doctype html><title>wrap 1</title><body style="margin:0">' + me.frame(f'{me.b}/wrap2')).encode())
                if path == '/wrap2':     # its player frame is made by a script, 2.5 s after it loads
                    return self.send(200, 'text/html', (
                        '<!doctype html><title>wrap 2</title><body style="margin:0"><div id="slot"></div><script>setTimeout(() => {'
                        ' const i = document.createElement("iframe"); i.width = 800; i.height = 450; i.frameBorder = 0;'
                        f' i.src = "{me.c}/embed/nested"; document.getElementById("slot").appendChild(i); }}, 2500);</script>').encode())
                if path.startswith('/embed/'):
                    return self.send(200, 'text/html', me.embed(path[7:]).encode())
                # ---- nested: everything only for a request that names the player's page
                if path.startswith('/n/'):
                    name = path[3:]
                    ok = ref.startswith(f'{me.c}/embed/nested')
                    self.note(path, ok)
                    if not ok:
                        return self.send(403, 'text/plain', b'no')
                    if name == 'master':
                        return self.send(200, 'text/plain', (
                            '#EXTM3U\n#EXT-X-VERSION:4\n'
                            '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="aud"\n'
                            '#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="English",LANGUAGE="en",DEFAULT=NO,AUTOSELECT=YES,URI="sub.m3u8"\n'
                            '#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=320x180,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="a",SUBTITLES="s"\nv180\n'
                            '#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="a",SUBTITLES="s"\nv360\n').encode())
                    if name in ('v360', 'v180', 'aud', 'sub.m3u8'):
                        text = (f / 'n' / f'{name.removesuffix(".m3u8")}.m3u8').read_text('utf-8')
                        return self.send(200, 'text/plain', re.sub(r'(\w+_\d+)\.ts', r'\1', text).encode())
                    if name == 'sub.vtt':
                        return self.send(200, 'text/vtt', (f / 'n' / 'sub.vtt').read_bytes())
                    part = f / 'n' / f'{name}.ts'
                    if re.fullmatch(r'\w+_\d+', name) and part.is_file():
                        return self.send(200, 'video/mp2t', part.read_bytes())
                    return self.send(404, 'text/plain', b'gone')
                # ---- dash / mse
                if path == '/d/go':
                    self.note(path, True)
                    return self.send(302, 'text/plain', b'', {'Location': '/d/list'})
                if path.startswith('/d/'):
                    name = path[3:]
                    self.note(path, True)
                    if name == 'list':
                        return self.send(200, 'application/octet-stream', (f / 'd' / 'list.mpd').read_bytes())
                    part = f / 'd' / name
                    if re.fullmatch(r'(init|chunk)-\d(-\d+)?\.m4s', name) and part.is_file():
                        return self.send(200, 'video/mp4', part.read_bytes())
                    return self.send(404, 'text/plain', b'gone')
                # ---- mp4: only with the cookie the page set
                if path == '/f/go':
                    return self.send(302, 'text/plain', b'', {'Location': '/f/video'})
                if path == '/f/video':
                    ok = COOKIE in (self.headers.get('Cookie') or '')
                    self.note(path, ok)
                    if not ok:
                        return self.send(403, 'text/plain', b'no cookie')
                    data = (f / 'f' / 'video.mp4').read_bytes()
                    m = re.match(r'bytes=(\d+)-(\d*)', self.headers.get('Range') or '')
                    if m:
                        start = int(m.group(1))
                        end = min(int(m.group(2)) if m.group(2) else len(data) - 1, len(data) - 1)
                        return self.send(206, 'video/mp4', data[start:end + 1],
                                         {'Content-Range': f'bytes {start}-{end}/{len(data)}', 'Accept-Ranges': 'bytes'})
                    return self.send(200, 'video/mp4', data, {'Accept-Ranges': 'bytes'})
                # ---- expired: an address works once (for the page itself); those handed out after the first refusal, always
                if path.startswith('/x/'):
                    name = path[3:]
                    if name == 'master':
                        token = query.partition('t=')[2]
                        strict = me.strict_to is None or int(token or 0) <= me.strict_to
                        ok = not strict or token not in me.used
                        me.used.add(token)
                        if not ok and me.strict_to is None:
                            me.strict_to = me.tokens     # addresses handed out from now on don't run out
                        self.note(path + '?t=' + token, ok)
                        if not ok:
                            return self.send(403, 'text/plain', b'expired')
                        # (its subtitle list has no file ending, which the downloader can't use: the video must
                        # still be saved, without them)
                        return self.send(200, 'application/vnd.apple.mpegurl',
                                         b'#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="English",LANGUAGE="en",URI="subx"\n'
                                         b'#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,SUBTITLES="s"\nmedia\n')
                    self.note(path, True)
                    if name == 'subx':
                        return self.send(200, 'application/vnd.apple.mpegurl', (f / 'n' / 'sub.m3u8').read_bytes())
                    if name == 'sub.vtt':
                        return self.send(200, 'text/vtt', (f / 'n' / 'sub.vtt').read_bytes())
                    if name == 'media':
                        return self.send(200, 'application/vnd.apple.mpegurl', (f / 'a' / 'media.m3u8').read_bytes())
                    part = f / 'a' / name
                    if re.fullmatch(r'p\d+\.ts', name) and part.is_file():
                        return self.send(200, 'video/mp2t', part.read_bytes())
                    return self.send(404, 'text/plain', b'gone')
                # ---- protected playlist
                if path == '/p/master':
                    self.note(path, True)
                    return self.send(200, 'application/vnd.apple.mpegurl', (
                        b'#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="skd://key",KEYFORMAT="com.apple.streamingkeydelivery",KEYFORMATVERSIONS="1"\n'
                        b'#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360\n/x/media\n'))
                self.send(404, 'text/plain', b'nothing here')
        return H


def expectations() -> list[dict]:
    """What each page must end in. saved: the file's height (and that it has sound); refused: words the error
    must contain; found: a check on the report of what was detected."""
    def first(r):
        return (r.get('links') or [{}])[0]
    return [
        {'name': 'nested', 'saved': 360,
         'found': lambda r: (len(r['frames']) >= 3 and r['players_in_frames'] >= 1 and first(r).get('kind') == 'hls'
                             and first(r).get('master') and first(r).get('qualities') == [180, 360]
                             and first(r).get('audio_tracks') == 1 and first(r).get('subtitle_tracks') == 1
                             and first(r).get('declared') == 'text/plain' and first(r).get('tried') == 'downloaded')},
        {'name': 'dash', 'saved': 360,
         'found': lambda r: (first(r).get('kind') == 'dash' and first(r).get('redirected') and first(r).get('declared') == 'application/octet-stream'
                             and sum(r['stream_pieces'].values()) >= 2 and bool(r['media_source']))},
        {'name': 'mp4', 'saved': 360,
         'found': lambda r: first(r).get('kind') == 'file' and first(r).get('redirected') and first(r).get('needs_cookies')},
        {'name': 'expired', 'saved': 360,
         'found': lambda r: any('HTTP 403' in (x.get('tried') or '') for x in r['links']) and any(x.get('tried') == 'downloaded' for x in r['links'])},
        {'name': 'drmlist', 'refused': 'copy-protected'},
        {'name': 'drmplayer', 'refused': 'copy-protected'},
        {'name': 'mse', 'either': True,
         'found': lambda r: not r['links'] and sum(r['stream_pieces'].values()) >= 2 and bool(r['media_source'])},
    ]
