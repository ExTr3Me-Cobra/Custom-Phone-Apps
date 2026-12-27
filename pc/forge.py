"""Cobra Keys Forge: the PC helper for the Cobra Keys phone game.

The phone sends a song's title, artist and length. This program finds the closest match on YouTube,
downloads its sound, splits it into instruments on the graphics card (Demucs), and hands the song and
one small sound file per instrument back to the phone, which builds the levels.

The phone can also send a music file of its own to be split.

It listens on the home network only for phones that know this PC's code (shown on the status page,
http://localhost:47707). Nothing is sent anywhere except to YouTube (to find and fetch the song).

Run:  python forge.py            (the installer sets this up to start with Windows)
      python forge.py --open     (the same, and shows the status page; this is the Start menu shortcut)
      python forge.py --selftest  (splits a few seconds of generated sound, to prove the setup works)
"""
import hashlib
import json
import os
import queue
import re
import secrets
import shutil
import socket
import subprocess
import sys
import threading
import time
import traceback
import unicodedata
import urllib.parse
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

VERSION = 1
PORT = 47707
RATE = 44100
MODEL = 'htdemucs_6s'            # drums, bass, other, vocals, guitar, piano
# An instrument quieter than this share of the whole song is treated as not being in it.
QUIET = 0.035
KEEP_DAYS = 14                   # finished songs are kept this long, so asking again is instant


def home() -> Path:
    base = os.environ.get('COBRA_FORGE_HOME') or os.path.join(
        os.environ.get('LOCALAPPDATA') or os.path.expanduser('~/.local/share'), 'Cobra Keys Forge')
    p = Path(base)
    p.mkdir(parents=True, exist_ok=True)
    return p


def tool(name: str) -> str:
    """ffmpeg / deno put next to this program by the installer, or the one on PATH."""
    exe = name + ('.exe' if os.name == 'nt' else '')
    local = home() / 'bin' / exe
    return str(local) if local.is_file() else (shutil.which(name) or name)


def log(*parts):
    line = time.strftime('%H:%M:%S ') + ' '.join(str(p) for p in parts)
    try:
        print(line, flush=True)
    except Exception:
        pass
    try:
        path = home() / 'forge.log'
        if path.exists() and path.stat().st_size > 2_000_000:
            path.replace(home() / 'forge.old.log')
        with open(path, 'a', encoding='utf-8') as f:
            f.write(line + '\n')
    except OSError:
        pass


def config() -> dict:
    path = home() / 'config.json'
    try:
        doc = json.loads(path.read_text('utf-8'))
    except (OSError, ValueError):
        doc = {}
    if not re.fullmatch(r'\d{6}', str(doc.get('code', ''))):
        doc['code'] = f'{secrets.randbelow(1_000_000):06d}'
        path.write_text(json.dumps(doc), 'utf-8')
    return doc


# ------------------------------------------------------------------ finding the song on YouTube

BAD_WORDS = ['live', 'cover', 'karaoke', 'instrumental', 'remix', 'sped up', 'slowed', 'nightcore', '8d',
             'reverb', 'acoustic', 'tribute', 'reaction', 'piano version', 'mashup', 'full album', 'demo',
             'concert', 'bass boosted', 'extended', 'edit', 'parody', 'tutorial', 'lesson']


def plain(text: str) -> str:
    """Lower case, no accents, no punctuation: 'Beyoncé – Halo (Live!)' -> 'beyonce halo live'."""
    text = unicodedata.normalize('NFKD', text or '')
    text = ''.join(c for c in text if not unicodedata.combining(c)).lower().replace('&', ' and ')
    return re.sub(r'\s+', ' ', re.sub(r"[^\w\s]", ' ', text.replace("'", ''))).strip()


def core_title(title: str) -> str:
    """The song's name without '(feat. X)', '- Remastered 2011', '[Radio Edit]' and the like."""
    t = re.sub(r'\s*[\(\[][^\)\]]*(feat|ft\.|with|remaster|version|edit|mono|stereo|bonus|deluxe|from )[^\)\]]*[\)\]]', '',
               title or '', flags=re.I)
    t = re.sub(r'\s+-\s+.*(remaster|version|edit|mono|stereo|bonus|single|from ).*$', '', t, flags=re.I)
    return t.strip() or (title or '')


def score(cand: dict, title: str, artist: str, seconds: float) -> float:
    """How well a YouTube result matches the wanted song. Below 0 means "not this song"."""
    want = plain(core_title(title))
    got = plain(cand.get('title') or '')
    channel = plain(cand.get('channel') or cand.get('uploader') or '')
    words = [w for w in want.split() if w]
    if not words:
        return -1
    found = sum(1 for w in words if re.search(r'\b' + re.escape(w) + r'\b', got)) / len(words)
    if found < 0.6:
        return -1
    total = 30 * found

    names = [plain(a) for a in re.split(r',|&| feat\.? | x ', artist or '') if plain(a)]
    if names:
        if any(n in channel or n in got for n in names):
            total += 20
        else:
            total -= 25                       # right title, someone else's song

    dur = cand.get('duration')
    if seconds and dur:
        off = abs(float(dur) - seconds)
        total += 50 if off <= 2 else 40 if off <= 4 else 25 if off <= 8 else 5 if off <= 15 else -15 if off <= 40 else -60
    full = plain(title)
    for bad in BAD_WORDS:
        if re.search(r'\b' + re.escape(bad) + r'\b', got) and not re.search(r'\b' + re.escape(bad) + r'\b', full):
            total -= 35
    if cand.get('music'):
        total += 10                           # from YouTube Music's "Songs": the record itself, no video intro
    if channel.endswith(' topic'):
        total += 10
    if 'official audio' in got:
        total += 5
    return total


def ydl_options() -> dict:
    return {
        'quiet': True, 'no_warnings': True, 'noprogress': True, 'noplaylist': True,
        'ffmpeg_location': os.path.dirname(tool('ffmpeg')) or None,
        'js_runtimes': {'deno': {'path': tool('deno')}},      # YouTube needs a JavaScript runtime now
        'socket_timeout': 30, 'retries': 5, 'fragment_retries': 5,
    }


MAX_SECONDS = 600      # no song longer than ten minutes


def youtube_id(url: str):
    """The video a YouTube link points at, or None when it isn't a link to one video."""
    try:
        u = urllib.parse.urlparse(url.strip())
    except ValueError:
        return None
    host = (u.hostname or '').lower()
    if u.scheme not in ('http', 'https'):
        return None
    vid = None
    if host == 'youtu.be':
        vid = u.path.strip('/').split('/')[0]
    elif host in ('youtube.com', 'www.youtube.com', 'm.youtube.com', 'music.youtube.com'):
        if u.path == '/watch':
            vid = (urllib.parse.parse_qs(u.query).get('v') or [''])[0]
        else:
            m = re.fullmatch(r'/(?:shorts|live|embed)/([\w-]+)/?', u.path)
            vid = m.group(1) if m else None
    return vid if vid and re.fullmatch(r'[\w-]{6,20}', vid) else None


def look(video: str) -> dict:
    """What a YouTube video is: {'id', 'title', 'channel', 'duration', 'url'}."""
    import yt_dlp
    url = 'https://www.youtube.com/watch?v=' + video
    with yt_dlp.YoutubeDL(ydl_options()) as ydl:
        info = ydl.extract_info(url, download=False) or {}
    title = info.get('track') or info.get('title') or 'YouTube song'
    channel = info.get('artist') or info.get('channel') or info.get('uploader') or ''
    return {'id': video, 'title': str(title)[:200], 'channel': re.sub(r' - Topic$', '', str(channel))[:200],
            'duration': info.get('duration'), 'url': url}


def search(title: str, artist: str, seconds: float, say) -> dict:
    """The best matching YouTube result as {'id', 'title', 'channel', 'duration', 'url'}."""
    import yt_dlp
    query = f'{artist} {core_title(title)}'.strip()
    places = [
        ('https://music.youtube.com/search?q=' + urllib.parse.quote(query) + '#songs', True),
        ('ytsearch8:' + query, False),
    ]
    best, best_score, seen = None, -1.0, 0
    for where, music in places:
        try:
            with yt_dlp.YoutubeDL({**ydl_options(), 'extract_flat': True, 'playlistend': 8}) as ydl:
                info = ydl.extract_info(where, download=False)
        except Exception as e:  # noqa: BLE001 - one search failing is not the end
            log('search failed:', where, str(e)[:200])
            continue
        for entry in (info or {}).get('entries') or []:
            if not entry or not entry.get('id'):
                continue
            if (entry.get('duration') or 0) > MAX_SECONDS:
                continue
            seen += 1
            cand = {'id': entry['id'], 'title': entry.get('title') or '', 'duration': entry.get('duration'),
                    'channel': entry.get('channel') or entry.get('uploader') or '', 'music': music}
            s = score(cand, title, artist, seconds)
            if s > best_score:
                best, best_score = cand, s
        if best_score >= 85:      # an excellent match already: no need to look further
            break
    if best is None or best_score < 30:
        raise RuntimeError('No good match on YouTube for this song.' if seen else
                           'YouTube search didn\'t answer. Is this PC online?')
    best['url'] = 'https://www.youtube.com/watch?v=' + best['id']
    best['score'] = round(best_score)
    return best


def download(url: str, folder: Path, say) -> Path:
    """The sound of a YouTube video, as YouTube stores it (no re-encoding, so nothing is lost)."""
    import yt_dlp

    def hook(d):
        if d.get('status') == 'downloading':
            total = d.get('total_bytes') or d.get('total_bytes_estimate') or 0
            if total:
                say('Downloading the song', d.get('downloaded_bytes', 0) / total)

    opts = {**ydl_options(), 'format': 'bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio/best',
            'outtmpl': str(folder / 'song.%(ext)s'), 'progress_hooks': [hook], 'overwrites': True}
    with yt_dlp.YoutubeDL(opts) as ydl:
        ydl.extract_info(url, download=True)
    files = [p for p in folder.glob('song.*') if p.suffix not in ('.part', '.ytdl')]
    if not files:
        raise RuntimeError('The download finished but left no file.')
    return files[0]


# ------------------------------------------------------------------ splitting into instruments

def run_ffmpeg(args: list):
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    r = subprocess.run([tool('ffmpeg'), '-v', 'error', '-nostdin', '-y', *args],
                       stdin=subprocess.DEVNULL, capture_output=True, creationflags=flags)
    if r.returncode != 0:
        raise RuntimeError('ffmpeg: ' + r.stderr.decode('utf-8', 'replace')[-300:])


def load_audio(src: Path, tmp: Path):
    """The whole song as float32 stereo at 44.1 kHz (ffmpeg does the decoding)."""
    import numpy as np
    raw = tmp / 'mix.f32'
    run_ffmpeg(['-i', str(src), '-vn', '-map', '0:a:0', '-f', 'f32le', '-ac', '2', '-ar', str(RATE), str(raw)])
    data = np.fromfile(raw, dtype='<f4')
    raw.unlink(missing_ok=True)
    if data.size < RATE // 2:
        raise RuntimeError('There is no sound in this file.')
    return np.ascontiguousarray(data[: data.size // 2 * 2].reshape(-1, 2).T)


class Splitter:
    """Demucs, loaded once and kept ready."""

    def __init__(self):
        self.model = None
        self.device = 'cpu'
        self.device_name = 'the processor'
        self.lock = threading.Lock()

    def load(self):
        if self.model is not None:
            return
        import torch
        from demucs.pretrained import get_model
        model = get_model(MODEL)
        model.eval()
        if torch.cuda.is_available() and not os.environ.get('COBRA_FORGE_CPU'):
            self.device, self.device_name = 'cuda', torch.cuda.get_device_name(0)
        self.model = model
        log('splitter ready on', self.device_name)

    def split(self, mix, say) -> dict:
        """mix: float32 array (2, T). Returns {'drums': array (2, T), ...}."""
        import torch
        from demucs.apply import apply_model
        with self.lock:
            self.load()
            wav = torch.from_numpy(mix)
            ref = wav.mean(0)
            mean, std = ref.mean(), ref.std().clamp_min(1e-5)
            wav = (wav - mean) / std

            def go(device):
                with torch.inference_mode():
                    return apply_model(self.model, wav[None], device=device, shifts=0, split=True,
                                       overlap=0.25, progress=False)[0]
            say('Splitting into instruments on ' + self.device_name, None)
            try:
                out = go(self.device)
            except RuntimeError as e:
                if self.device != 'cuda' or 'out of memory' not in str(e).lower():
                    raise
                torch.cuda.empty_cache()       # the graphics card is full: finish on the processor instead
                say('Splitting into instruments on the processor (the graphics card was full)', None)
                out = go('cpu')
            out = (out.cpu() * std + mean).numpy()
            return {name: out[i] for i, name in enumerate(self.model.sources)}


def fake_split(mix) -> dict:
    """Stands in for Demucs when testing the plumbing on a machine without it: splits by pitch only."""
    import numpy as np
    spec = np.fft.rfft(mix, axis=1)
    hz = np.fft.rfftfreq(mix.shape[1], 1 / RATE)
    out = {}
    for name, lo, hi in (('bass', 0, 180), ('other', 180, 3500), ('drums', 3500, 1e9)):
        out[name] = np.fft.irfft(spec * ((hz >= lo) & (hz < hi)), n=mix.shape[1], axis=1).astype('float32')
    out['vocals'] = np.zeros_like(mix)
    return out


SPLITTER = Splitter()


def make_stems(src: Path, folder: Path, say) -> list:
    """Splits a song and writes one small file per instrument. Returns [{'name', 'file', 'level'}]."""
    import numpy as np
    mix = load_audio(src, folder)
    parts = fake_split(mix) if os.environ.get('COBRA_FORGE_FAKE_SPLIT') else SPLITTER.split(mix, say)
    say('Packing the instruments', None)
    whole = float(np.sqrt(np.mean(mix ** 2))) or 1e-9
    stems = []
    for name, audio in parts.items():
        level = float(np.sqrt(np.mean(audio ** 2))) / whole
        if level < QUIET:
            continue
        mono = np.clip(audio.mean(0), -1, 1)
        wav = folder / f'{name}.wav'
        with wave.open(str(wav), 'wb') as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(RATE)
            w.writeframes((mono * 32767.0).round().astype('<i2').tobytes())
        # Small files for the phone to listen to: it only needs to hear where notes start.
        run_ffmpeg(['-i', str(wav), '-c:a', 'libopus', '-b:a', '40k', '-ac', '1', str(folder / f'{name}.opus')])
        wav.unlink()
        stems.append({'name': name, 'file': f'{name}.opus', 'level': round(level, 3)})
    return stems


# ------------------------------------------------------------------ jobs

class Job:
    def __init__(self, key: str, title: str, artist: str, seconds: float, upload: Path | None = None,
                 split: bool = True, video: str | None = None):
        self.video = video          # a YouTube video the phone named itself: no search, this one
        self.split = split          # False: the phone only wants the song, not its instruments
        self.id = secrets.token_hex(8)
        self.key, self.title, self.artist, self.seconds, self.upload = key, title, artist, seconds, upload
        self.state = 'waiting'
        self.message = 'Waiting for its turn'
        self.progress = None
        self.error = None
        self.result = None
        self.folder = home() / 'songs' / key
        self.started = time.time()

    def say(self, message, progress=None):
        self.message, self.progress = message, progress

    def public(self) -> dict:
        doc = {'id': self.id, 'state': self.state, 'message': self.message, 'progress': self.progress,
               'title': self.title, 'artist': self.artist}
        if self.error:
            doc['error'] = self.error
        if self.result:
            doc.update(self.result)
        return doc


JOBS: dict = {}
WAITING: 'queue.Queue[Job]' = queue.Queue()


def cached(folder: Path):
    try:
        doc = json.loads((folder / 'done.json').read_text('utf-8'))
        if all((folder / f).is_file() for f in [doc['song']] + [s['file'] for s in doc['stems']]):
            return doc
    except (OSError, ValueError, KeyError):
        pass
    return None


def run(job: Job):
    done = cached(job.folder)
    if done and job.video and done.get('match'):
        job.title, job.artist = done['match'].get('title') or job.title, done['match'].get('channel') or job.artist
    if done and (done.get('split', True) or not job.split):
        os.utime(job.folder / 'done.json')
        job.result, job.state, job.message = done, 'done', 'Ready'
        return
    job.state = 'working'
    match = None
    if done:
        # The song is already here from a time the phone didn't want it split: only the split is left.
        song = job.folder / done['song']
        match = done.get('match')
    else:
        shutil.rmtree(job.folder, ignore_errors=True)
        job.folder.mkdir(parents=True, exist_ok=True)
        if job.upload:
            song = job.folder / ('song' + job.upload.suffix)
            shutil.move(str(job.upload), song)
        elif job.video:
            job.say('Looking at the YouTube link')
            found = look(job.video)
            if (found.get('duration') or 0) > MAX_SECONDS:
                raise RuntimeError('That video is longer than 10 minutes.')
            job.title, job.artist = found['title'], found['channel']
            match = {k: found.get(k) for k in ('title', 'channel', 'duration', 'url')}
            job.say('Downloading the song', 0)
            song = download(found['url'], job.folder, job.say)
        else:
            if job.seconds > MAX_SECONDS:
                raise RuntimeError('That song is longer than 10 minutes.')
            job.say('Looking for the song on YouTube')
            found = search(job.title, job.artist, job.seconds, job.say)
            log('match:', found['title'], '|', found['channel'], '|', found.get('duration'), 's | score', found['score'])
            match = {k: found.get(k) for k in ('title', 'channel', 'duration', 'url', 'score')}
            job.say('Downloading the song', 0)
            song = download(found['url'], job.folder, job.say)
    doc = {'song': song.name, 'stems': [], 'split': job.split}
    if job.split:
        doc['stems'] = make_stems(song, job.folder, job.say)
        doc['device'] = SPLITTER.device_name
    if match:
        doc['match'] = match
    (job.folder / 'done.json').write_text(json.dumps(doc), 'utf-8')
    job.result, job.state, job.message = doc, 'done', 'Ready'


def worker():
    while True:
        job = WAITING.get()
        try:
            run(job)
            log('done:', job.title, 'in', round(time.time() - job.started), 's')
        except BaseException as e:  # noqa: BLE001 - the phone shows whatever went wrong
            traceback.print_exc()
            text = str(e) or type(e).__name__
            text = re.sub(r'^ERROR: (\[[^\]]+\] )?[\w-]+: ', '', text)
            job.state, job.error, job.message = 'error', text[:300], text[:300]
            log('failed:', job.title, '|', text[:300])
            shutil.rmtree(job.folder, ignore_errors=True)


def tidy():
    """Forgets finished songs after two weeks, and jobs the phone stopped asking about."""
    limit = time.time() - KEEP_DAYS * 86400
    songs = home() / 'songs'
    if songs.is_dir():
        for folder in songs.iterdir():
            marker = folder / 'done.json'
            busy = any(j.folder == folder and j.state in ('waiting', 'working') for j in JOBS.values())
            if not busy and (not marker.exists() or marker.stat().st_mtime < limit):
                shutil.rmtree(folder, ignore_errors=True)
    for jid in [j for j, job in JOBS.items() if job.state in ('done', 'error') and time.time() - job.started > 6 * 3600]:
        JOBS.pop(jid, None)


def add_job(job: Job) -> Job:
    for other in JOBS.values():           # the same song asked for twice: one job
        if other.key == job.key and other.state in ('waiting', 'working'):
            return other
    JOBS[job.id] = job
    WAITING.put(job)
    return job


# ------------------------------------------------------------------ talking to the phone

PAGE = """<!doctype html><meta charset=utf-8><meta http-equiv=refresh content=3><title>Cobra Keys Forge</title>
<style>body{font:16px system-ui;background:#0a0f0c;color:#e6f0ea;max-width:640px;margin:40px auto;padding:0 20px}
h1{color:#2ee66b}.code{font-size:44px;font-weight:700;letter-spacing:6px;color:#f5d547}
.card{background:#121a15;border-radius:14px;padding:14px 18px;margin:10px 0}small{color:#9db5a8}</style>
<h1>Cobra Keys Forge</h1><p>This PC finds your songs, splits them into instruments and sends them to the game.</p>
<div class=card><small>Code for the phone (Cobra Keys &gt; Settings &gt; PC helper)</small><div class=code>%CODE%</div>
<small>This PC: %NAME% &middot; %ADDR% &middot; Splitting runs on %DEVICE%</small></div>%JOBS%
<p><small>Leave this program running. The phone must be on the same Wi-Fi as this PC.</small></p>"""


def lan_address() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(('10.255.255.255', 1))
            return s.getsockname()[0]
    except OSError:
        return '127.0.0.1'


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    server_version = 'CobraKeysForge/' + str(VERSION)

    def log_message(self, *args):
        pass

    def send_json(self, doc, status=200):
        body = json.dumps(doc).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def allowed(self) -> bool:
        if secrets.compare_digest(self.headers.get('X-Cobra-Code', ''), config()['code']):
            return True
        self.send_json({'error': 'wrong code'}, 401)
        return False

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == '/':
            if self.client_address[0] not in ('127.0.0.1', '::1'):
                return self.send_json({'error': 'open this page on the PC itself'}, 403)
            rows = ''.join(
                f'<div class=card><b>{esc(j.title)}</b> <small>{esc(j.artist)}</small><br>{esc(j.message)}'
                f'{"" if j.progress is None else f" ({int(j.progress * 100)}%)"}</div>'
                for j in sorted(JOBS.values(), key=lambda j: -j.started)[:12])
            html = (PAGE.replace('%CODE%', config()['code']).replace('%NAME%', esc(socket.gethostname()))
                    .replace('%ADDR%', f'{lan_address()}:{PORT}').replace('%DEVICE%', esc(device_guess()))
                    .replace('%JOBS%', rows or '<div class=card><small>No songs asked for yet.</small></div>'))
            body = html.encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if path == '/hello':
            # Answers without the code, so the phone can tell "found the PC, wrong code" from "no PC".
            ok = secrets.compare_digest(self.headers.get('X-Cobra-Code', ''), config()['code'])
            return self.send_json({'app': 'cobra-keys-forge', 'version': VERSION, 'name': socket.gethostname(),
                                   'paired': ok, 'device': device_guess() if ok else None})
        if not self.allowed():
            return
        m = re.fullmatch(r'/jobs/(\w+)', path)
        if m:
            job = JOBS.get(m.group(1))
            return self.send_json(job.public()) if job else self.send_json({'error': 'no such job'}, 404)
        m = re.fullmatch(r'/jobs/(\w+)/file/([\w.]+)', path)
        if m:
            job = JOBS.get(m.group(1))
            name = m.group(2)
            if not job or not job.result or name not in [job.result['song']] + [s['file'] for s in job.result['stems']]:
                return self.send_json({'error': 'no such file'}, 404)
            file = job.folder / name
            self.send_response(200)
            self.send_header('Content-Type', 'application/octet-stream')
            self.send_header('Content-Length', str(file.stat().st_size))
            self.end_headers()
            with open(file, 'rb') as f:
                shutil.copyfileobj(f, self.wfile, 256 * 1024)
            return
        self.send_json({'error': 'not found'}, 404)

    def do_POST(self):
        url = urllib.parse.urlparse(self.path)
        if not self.allowed():
            return
        length = int(self.headers.get('Content-Length') or 0)
        if url.path == '/jobs':
            try:
                doc = json.loads(self.rfile.read(length).decode('utf-8'))
                if doc.get('url'):
                    video = youtube_id(str(doc['url'])[:500])
                    if not video:
                        return self.send_json({'error': 'That is not a link to a YouTube video.'}, 400)
                    return self.send_json(add_job(Job('ytv-' + re.sub(r'\W', '_', video), 'YouTube song', '', 0,
                                                      split=doc.get('split') is not False, video=video)).public())
                title, artist = str(doc['title'])[:200], str(doc.get('artist') or '')[:200]
                seconds = float(doc.get('seconds') or 0)
                split = doc.get('split') is not False
            except (ValueError, KeyError):
                return self.send_json({'error': 'bad request'}, 400)
            key = re.sub(r'\W', '', str(doc.get('key') or ''))[:40] or \
                hashlib.sha1(f'{title}|{artist}'.encode('utf-8')).hexdigest()[:20]
            return self.send_json(add_job(Job('yt-' + key, title, artist, seconds, split=split)).public())
        if url.path == '/upload':
            q = urllib.parse.parse_qs(url.query)
            title = (q.get('title') or ['Song'])[0][:200]
            ext = re.sub(r'\W', '', (q.get('ext') or ['audio'])[0])[:6] or 'audio'
            if length <= 0 or length > 400_000_000:
                return self.send_json({'error': 'bad size'}, 400)
            tmp = home() / 'incoming'
            tmp.mkdir(exist_ok=True)
            path = tmp / (secrets.token_hex(8) + '.' + ext)
            digest = hashlib.sha1()
            left = length
            with open(path, 'wb') as f:
                while left > 0:
                    chunk = self.rfile.read(min(left, 256 * 1024))
                    if not chunk:
                        break
                    f.write(chunk)
                    digest.update(chunk)
                    left -= len(chunk)
            if left:
                path.unlink(missing_ok=True)
                return self.send_json({'error': 'upload cut short'}, 400)
            job = Job('up-' + digest.hexdigest()[:20], title, '', 0, upload=path)
            return self.send_json(add_job(job).public())
        self.send_json({'error': 'not found'}, 404)


def esc(text) -> str:
    return str(text).replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')


def device_guess() -> str:
    if SPLITTER.model is not None:
        return SPLITTER.device_name
    try:
        import torch
        return torch.cuda.get_device_name(0) if torch.cuda.is_available() and not os.environ.get('COBRA_FORGE_CPU') \
            else 'the processor'
    except Exception:  # noqa: BLE001
        return 'the processor'


def beacon():
    """Answers the phone's "is there a Cobra Keys PC here?" shout on the home network."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(('', PORT))
    while True:
        try:
            data, sender = s.recvfrom(256)
            if data.startswith(b'COBRA_KEYS_FIND'):
                s.sendto(json.dumps({'app': 'cobra-keys-forge', 'port': PORT, 'name': socket.gethostname()}).encode(), sender)
        except OSError:
            time.sleep(1)


def keep_ytdlp_fresh():
    """YouTube changes often and old yt-dlp versions stop working, so it is updated every few days."""
    stamp = home() / 'ytdlp-updated'
    uv = tool('uv')
    try:
        if stamp.exists() and time.time() - stamp.stat().st_mtime < 3 * 86400:
            return
        if not os.path.isfile(uv):
            return
        flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
        r = subprocess.run([uv, 'pip', 'install', '--python', sys.executable, '-U', 'yt-dlp[default]'],
                           capture_output=True, stdin=subprocess.DEVNULL, creationflags=flags, timeout=600)
        log('yt-dlp update:', 'ok' if r.returncode == 0 else r.stderr.decode('utf-8', 'replace')[-200:])
        stamp.write_text(str(time.time()))
    except Exception as e:  # noqa: BLE001
        log('yt-dlp update failed:', e)


def selftest() -> int:
    """Splits eight seconds of generated sound end to end. Exit code 0 means the setup works."""
    import numpy as np
    folder = home() / 'selftest'
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    t = np.arange(RATE * 8) / RATE
    tone = 0.3 * np.sin(2 * np.pi * 220 * t) * (np.sin(2 * np.pi * 2 * t) > 0)
    click = (np.random.default_rng(1).standard_normal(t.size) * np.exp(-((t * 2) % 1) * 30) * 0.4)
    pcm = (np.clip(tone + click, -1, 1) * 32767).astype('<i2')
    src = folder / 'in.wav'
    with wave.open(str(src), 'wb') as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm.tobytes())
    stems = make_stems(src, folder, lambda m, p=None: log(m))
    log('selftest stems:', stems, 'on', SPLITTER.device_name)
    ok = bool(stems) and all((folder / s['file']).stat().st_size > 1000 for s in stems)
    shutil.rmtree(folder, ignore_errors=True)
    return 0 if ok else 1


def main():
    # Started without a window (at Windows sign-in) there is nowhere to print to.
    for stream in ('stdout', 'stderr'):
        if getattr(sys, stream) is None:
            setattr(sys, stream, open(os.devnull, 'w'))
    if '--selftest' in sys.argv:
        sys.exit(selftest())
    code = config()['code']
    show = '--open' in sys.argv        # the Start menu shortcut: show the status page as well
    try:
        server = ThreadingHTTPServer(('0.0.0.0', PORT), Handler)
    except OSError:
        log('Already running (the port is in use).')
        if show:
            import webbrowser
            webbrowser.open(f'http://localhost:{PORT}')
        sys.exit(0)
    if show:
        import webbrowser
        threading.Timer(1.0, lambda: webbrowser.open(f'http://localhost:{PORT}')).start()
    server.daemon_threads = True
    tidy()
    threading.Thread(target=worker, daemon=True).start()
    threading.Thread(target=beacon, daemon=True).start()
    threading.Thread(target=keep_ytdlp_fresh, daemon=True).start()
    log(f'Cobra Keys Forge is running. Code for the phone: {code}. Status page: http://localhost:{PORT}')
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


def _quiet(fn):
    try:
        fn()
    except Exception as e:  # noqa: BLE001
        log('could not load the splitter yet:', e)


if __name__ == '__main__':
    main()
