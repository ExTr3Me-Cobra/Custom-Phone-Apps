"""Cobra Keys Forge: the PC helper for the Cobra Keys web game.

The game keeps its songs in a private GitHub repository. This program looks in that repository every few
seconds for links a phone has asked for, finds the closest match on YouTube, downloads its sound and puts
the song there. It can also split a song into instruments on the graphics card (Demucs).

Its status page (http://localhost:47707) can be opened on this PC alone: nothing on the home network or the
internet can reach it. Apart from that it has the hub (see "the hub" below): a small message point, also on
this PC alone, that phones can only reach when the owner of this PC opens it with Tailscale Funnel.

Nothing is sent anywhere except to YouTube (to find and fetch the song), Spotify (to read a link) and
GitHub (the song library).

Run:  python forge.py            (the installer sets this up to start with Windows)
      python forge.py --open     (the same, and shows its window; this is the Start menu shortcut)
      python forge.py --selftest  (splits a few seconds of generated sound, to prove the setup works)
"""
import datetime
import email.utils
import hashlib
import hmac
import json
import os
import queue
import random
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import traceback
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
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


def write_file(path: Path, data: bytes):
    """Writes a whole file or nothing: a crash half way never leaves a broken file behind."""
    tmp = path.with_name(path.name + '.' + secrets.token_hex(4) + '.tmp')
    try:
        tmp.write_bytes(data)
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


CONFIG_LOCK = threading.RLock()
_CONFIG_LAST = {}


def config() -> dict:
    with CONFIG_LOCK:
        path = home() / 'config.json'
        doc = None
        for attempt in range(6):                # another program (a virus scanner, a second copy starting) may hold the file a moment
            try:
                doc = json.loads(path.read_text('utf-8'))
                break
            except FileNotFoundError:
                doc = {}
                break
            except ValueError:
                doc = {}
                break
            except OSError:
                time.sleep(0.2)
        if doc is None:                         # it is there but cannot be read just now: never written over (it holds the token)
            return dict(_CONFIG_LAST) if _CONFIG_LAST else {'code': f'{secrets.randbelow(1_000_000):06d}'}
        if not isinstance(doc, dict):
            doc = {}
        if not re.fullmatch(r'\d{6}', str(doc.get('code', ''))):
            doc['code'] = f'{secrets.randbelow(1_000_000):06d}'
            path.write_text(json.dumps(doc), 'utf-8')
        _CONFIG_LAST.clear()
        _CONFIG_LAST.update(doc)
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
MAX_DOWNLOAD = 300_000_000     # and no download bigger than this: ten minutes of sound is a small fraction of it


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
            'duration': info.get('duration'), 'url': url,
            'live': bool(info.get('is_live')) or info.get('live_status') in ('is_live', 'is_upcoming')}


MAX_CLIP_SECONDS = 300      # no clip longer than five minutes
MIN_SECONDS = 10            # nothing shorter than this can be played
TOO_SHORT = 'That video is shorter than 10 seconds.'
CLIP_VIDEO = re.compile(r'/@[\w.-]*/(?:video|photo)/(\d{5,25})/?')
CLIP_SHORT = {'vm.tiktok.com': r'/(\w{5,20})/?', 'vt.tiktok.com': r'/(\w{5,20})/?',
              'www.tiktok.com': r'/t/(\w{5,20})/?', 'tiktok.com': r'/t/(\w{5,20})/?'}


class ClipError(RuntimeError):
    """A clip that is not taken. The message is for the person to read."""


def clip_url(url: str):
    """The plain address of the TikTok a link points at, or None when it isn't a link to one. Share links
    ("vm.tiktok.com/...") stay short here: only TikTok knows where they lead."""
    try:
        u = urllib.parse.urlparse(url.strip())
        host = (u.hostname or '').lower()
    except ValueError:
        return None
    if u.scheme not in ('http', 'https'):
        return None
    if host in ('tiktok.com', 'www.tiktok.com', 'm.tiktok.com'):
        m = CLIP_VIDEO.fullmatch(u.path) or re.fullmatch(r'/v/(\d{5,25})(?:\.html)?/?', u.path)
        if m:
            return 'https://www.tiktok.com/@_/video/' + m.group(1)
    m = re.fullmatch(CLIP_SHORT[host], u.path) if host in CLIP_SHORT else None
    return ('https://www.tiktok.com/t/' if '/t/' in u.path else f'https://{host}/') + m.group(1) if m else None


def link_clip(text: str):
    """The TikTok named somewhere in a piece of shared text, or None."""
    for word in [text.strip()] + re.findall(r'https?://[^\s<>"\']+', text):
        url = clip_url(word) or clip_url('https://' + word if '://' not in word else word)
        if url:
            return url
    return None


def clip_name(info: dict):
    """(title, artist) for a clip: the song it uses when that is known, else what its maker wrote."""
    maker = str(info.get('channel') or info.get('uploader') or '').strip()
    track = str(info.get('track') or '').strip()
    if track and not re.match(r'(?i)(original sound|son original|sonido original|som original|originalton|promoted music)', track):
        artists = info.get('artists') if isinstance(info.get('artists'), list) else []
        return track[:200], (', '.join(str(a) for a in artists if a) or str(info.get('artist') or '') or maker)[:200]
    words = re.sub(r'\s+', ' ', re.sub(r'[#@]\S+', ' ', str(info.get('title') or ''))).strip(' .\u2026-|')
    if not words or 'tiktok' in words.lower():
        words = 'Clip by ' + maker if maker else 'Clip'
    return words[:200], maker[:200]


def look_clip(url: str) -> dict:
    """What a TikTok is: {'title', 'channel', 'duration', 'url'}."""
    import yt_dlp
    with yt_dlp.YoutubeDL(ydl_options()) as ydl:
        if CLIP_VIDEO.fullmatch(urllib.parse.urlparse(url).path) is None:       # a share link: followed one step, and only to one clip
            url = clip_url(str((ydl.extract_info(url, download=False, process=False) or {}).get('url') or '')) or ''
            if CLIP_VIDEO.fullmatch(urllib.parse.urlparse(url).path) is None:
                raise ClipError('That link does not lead to one video.')
        info = ydl.extract_info(url, download=False) or {}
    title, channel = clip_name(info)
    return {'title': title, 'channel': channel, 'duration': info.get('duration'), 'url': url}


def search(title: str, artist: str, seconds: float, say) -> dict:
    """The best matching YouTube result as {'id', 'title', 'channel', 'duration', 'url'}."""
    import yt_dlp
    query = f'{artist} {core_title(title)}'.strip()
    places = [
        ('https://music.youtube.com/search?q=' + urllib.parse.quote(query) + '#songs', True),
        ('ytsearch8:' + query, False),
    ]
    best, best_score, seen = None, -1.0, 0
    ranked = {}                    # every plausible result by its video id, so the game can offer a choice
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
            if s >= 0 and s > ranked.get(cand['id'], (-1.0, None))[0]:
                ranked[cand['id']] = (s, cand)
            if s > best_score:
                best, best_score = cand, s
        if best_score >= 85 and len(ranked) >= 3:      # an excellent match and three to choose from: no need to look further
            break
    if best is None or best_score < 30:
        raise RuntimeError('No good match on YouTube for this song.' if seen else
                           'YouTube search didn\'t answer. Is this PC online?')
    best['url'] = 'https://www.youtube.com/watch?v=' + best['id']
    best['score'] = round(best_score)
    # The best three, the one that is used first.
    order = sorted(ranked.values(), key=lambda pair: (pair[1]['id'] != best['id'], -pair[0]))
    best['sources'] = [source_of(c) for _, c in order[:3]]
    return best


def source_of(cand: dict) -> dict:
    """A YouTube result as the game is told about it."""
    seconds = cand.get('duration')
    return {'video': str(cand.get('id') or ''), 'title': str(cand.get('title') or '')[:200],
            'channel': re.sub(r' - Topic$', '', str(cand.get('channel') or ''))[:200],
            'seconds': seconds if isinstance(seconds, (int, float)) and not isinstance(seconds, bool) else None}


def download(url: str, folder: Path, say, m4a: bool = False, clip: bool = False) -> Path:
    """The sound of a YouTube video, as YouTube stores it (no re-encoding, so nothing is lost).
    m4a: take YouTube's AAC version when there is one, because iPhones cannot play the Opus one.
    clip: a TikTok. What is heard in the video itself, not the bare song that TikTok lists beside it."""
    import yt_dlp

    def hook(d):
        if d.get('status') == 'downloading':
            total = d.get('total_bytes') or d.get('total_bytes_estimate') or 0
            if total:
                say('Downloading the song', d.get('downloaded_bytes', 0) / total)

    wanted = 'bestaudio[ext=m4a][acodec^=mp4a]/bestaudio[ext=m4a]/bestaudio/best' if m4a else \
        'bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio/best'
    if clip:
        wanted = 'best[vcodec!=none][acodec!=none]/bestaudio/best'
    opts = {**ydl_options(), 'format': wanted, 'max_filesize': MAX_DOWNLOAD,
            'outtmpl': str(folder / 'song.%(ext)s'), 'progress_hooks': [hook], 'overwrites': True}
    with yt_dlp.YoutubeDL(opts) as ydl:
        ydl.extract_info(url, download=True)
    files = [p for p in folder.glob('song.*') if p.suffix not in ('.part', '.ytdl')]
    if not files:
        raise RuntimeError('The download finished but left no file.')
    return files[0]


# ------------------------------------------------------------------ reading a Spotify link
#
# Spotify does not hand songs to other programs. What this reads is what Spotify's own "embed" player
# shows the public: each song's title, artist and length. The song itself is then found on YouTube.
# (As the old Android app did it.)

SPOTIFY_LINK = re.compile(r'(?:open\.spotify\.com/(?:intl-[A-Za-z-]+/)?(?:embed/)?|spotify:)(track|playlist|album)[/:]([A-Za-z0-9]{22})')
SPOTIFY_SHORT = re.compile(r'https?://(?:spotify\.link|spotify\.app\.link)/[A-Za-z0-9_-]+')
AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36'
MAX_LINK_SONGS = 50        # an album or playlist gives at most this many songs
MAX_PAGE = 5_000_000       # no Spotify page is anywhere near this big


def spotify_ref(text: str):
    """('track' | 'album' | 'playlist', id) for the Spotify link in a piece of text, or None."""
    m = SPOTIFY_LINK.search(text or '')
    return (m.group(1), m.group(2)) if m else None


def looks_like_spotify(text: str) -> bool:
    return spotify_ref(text) is not None or SPOTIFY_SHORT.search(text or '') is not None


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):      # redirects are followed by hand, one checked step at a time
        return None


def spotify_address_ok(url: str) -> bool:
    """Only Spotify's own addresses are ever fetched, wherever a link or a redirect points."""
    try:
        u = urllib.parse.urlparse(url)
    except ValueError:
        return False
    host = (u.hostname or '').lower()
    return u.scheme == 'https' and u.port in (None, 443) and not u.username and (
        host in ('spotify.link', 'spotify.app.link', 'spotify.com') or host.endswith('.spotify.com'))


def spotify_get(address: str):
    """Fetches a Spotify page. Returns (the address the request ended up at, the page)."""
    url = re.sub(r'^http://', 'https://', address)
    opener = urllib.request.build_opener(_NoRedirect)
    for _ in range(6):
        if not spotify_address_ok(url):
            raise OSError('The link led somewhere that is not Spotify.')
        req = urllib.request.Request(url, headers={'User-Agent': AGENT, 'Accept-Language': 'en'})
        try:
            with opener.open(req, timeout=20) as r:
                return url, r.read(MAX_PAGE).decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            if 300 <= e.code <= 399:
                nxt = e.headers.get('Location')
                if not nxt:
                    raise OSError('Spotify sent an empty redirect.')
                url = urllib.parse.urljoin(url, nxt)
                continue
            raise OSError(f'Spotify answered with error {e.code}.')
    raise OSError('Too many redirects.')


def spotify_resolve(text: str):
    """The song, album or playlist a piece of shared text points at. Short links are followed."""
    ref = spotify_ref(text)
    if ref:
        return ref
    m = SPOTIFY_SHORT.search(text or '')
    if not m:
        return None
    final, body = spotify_get(m.group(0))
    return spotify_ref(final) or spotify_ref(body)


def _text(o: dict, key: str) -> str:
    """A value as text, '' when it is missing (objects and lists count as missing)."""
    v = o.get(key)
    if isinstance(v, str):
        return v
    if isinstance(v, bool) or v is None or isinstance(v, (dict, list)):
        return ''
    return str(v)


def _number(o: dict, key: str) -> int:
    try:
        v = o.get(key)
        return 0 if isinstance(v, bool) or v is None else int(float(v))
    except (TypeError, ValueError, OverflowError):
        return 0


def _find_object(node, test, depth: int = 0):
    """The first object inside some JSON that passes the test, looking at most 12 levels deep."""
    if depth > 12:
        return None
    if isinstance(node, dict):
        if test(node):
            return node
        for v in node.values():
            found = _find_object(v, test, depth + 1)
            if found is not None:
                return found
    elif isinstance(node, list):
        for v in node[:200]:
            found = _find_object(v, test, depth + 1)
            if found is not None:
                return found
    return None


def clean_cover(url):
    """A cover picture's address if it is an https one on Spotify's picture servers, else None."""
    if not isinstance(url, str) or len(url) > 500:
        return None
    try:
        u = urllib.parse.urlparse(url)
        host = (u.hostname or '').lower()
        port = u.port
    except ValueError:
        return None
    ok = host == 'i.scdn.co' or host.endswith('.scdn.co') or host.endswith('.spotifycdn.com')
    return url if u.scheme == 'https' and ok and port in (None, 443) and not u.username and '"' not in url else None


def _spotify_cover(o: dict):
    """The cover picture closest to 300 pixels wide."""
    lists = [(o.get('visualIdentity') or {}).get('image') if isinstance(o.get('visualIdentity'), dict) else None,
             (o.get('coverArt') or {}).get('sources') if isinstance(o.get('coverArt'), dict) else None,
             o.get('images')]
    for pictures in lists:
        if not isinstance(pictures, list):
            continue
        best, best_dist = None, None
        for img in pictures:
            url = clean_cover(img.get('url')) if isinstance(img, dict) else None
            if not url:
                continue
            width = _number(img, 'maxWidth') or _number(img, 'width') or 300
            if best_dist is None or abs(width - 300) < best_dist:
                best, best_dist = url, abs(width - 300)
        if best:
            return best
    return None


def _spotify_track(o: dict, known_id, fallback_cover=None):
    m = re.search(r'spotify:track:([A-Za-z0-9]{22})', _text(o, 'uri'))
    tid = m.group(1) if m else known_id
    title = _text(o, 'title') or _text(o, 'name')
    if not tid or not title:
        return None
    artist = _text(o, 'subtitle')
    if not artist and isinstance(o.get('artists'), list):
        artist = ', '.join(_text(a, 'name') for a in o['artists'] if isinstance(a, dict) and _text(a, 'name'))
    track = {'id': tid, 'title': title, 'artist': artist.replace('\u00a0', ' '), 'durationMs': max(0, _number(o, 'duration'))}
    cover = _spotify_cover(o) or fallback_cover
    if cover:
        track['cover'] = cover
    return track


def parse_embed(html: str, kind: str, ref_id: str) -> list:
    """Pulls the songs out of an embed page as [{'id', 'title', 'artist', 'durationMs'}].
    Written to cope with the page being rearranged."""
    import base64
    roots = []
    for m in re.finditer(r'<script[^>]*>(.*?)</script>', html, re.S):
        body = m.group(1).strip()
        if len(body) < 50:
            continue
        try:
            if body.startswith('{') or body.startswith('['):
                roots.append(json.loads(body))
            elif ' ' not in body and '(' not in body:
                # Some Spotify pages wrap their data in base64.
                text = base64.b64decode(body).decode('utf-8', 'replace')
                if text.startswith('{'):
                    roots.append(json.loads(text))
        except (ValueError, RecursionError):
            pass

    for root in roots:
        holder = _find_object(root, lambda o: isinstance(o.get('trackList'), list))
        if holder is not None:
            shared = _spotify_cover(holder)        # an album's songs share its cover
            out = [t for t in (_spotify_track(o, None, shared) for o in holder['trackList'] if isinstance(o, dict)) if t]
            if out:
                return out
    if kind == 'track':
        def named(o):
            return 'title' in o or 'name' in o
        for root in roots:
            o = _find_object(root, lambda o: 'audioPreview' in o and named(o)) or \
                _find_object(root, lambda o: _text(o, 'uri') == 'spotify:track:' + ref_id and named(o))
            if o is not None:
                t = _spotify_track(o, ref_id)
                if t:
                    return [t]
        # Last resort: the page at least names the song in its title.
        if re.search(r'"audioPreview"\s*:\s*\{[^}]*?"url"\s*:\s*"([^"]+)"', html):
            m = re.search(r'<title>(.*?)</title>', html, re.S)
            return [{'id': ref_id, 'title': (m.group(1).strip() if m else '') or 'Spotify song', 'artist': '', 'durationMs': 0}]
    return []


def spotify_fetch(kind: str, ref_id: str) -> list:
    """The songs of a Spotify track, album or playlist."""
    _, html = spotify_get(f'https://open.spotify.com/embed/{kind}/{ref_id}')
    tracks = parse_embed(html, kind, ref_id)
    if not tracks and kind == 'track':
        # The page changed shape. The title at least comes from Spotify's official link-preview service.
        try:
            url = urllib.parse.quote(f'https://open.spotify.com/track/{ref_id}', safe='')
            o = json.loads(spotify_get('https://open.spotify.com/oembed?url=' + url)[1])
        except (OSError, ValueError):
            return []
        if not isinstance(o, dict):
            return []
        only = {'id': ref_id, 'title': _text(o, 'title') or 'Spotify song', 'artist': '', 'durationMs': 0}
        if clean_cover(o.get('thumbnail_url')):
            only['cover'] = o['thumbnail_url']
        return [only]
    if kind == 'track' and len(tracks) == 1 and not tracks[0].get('cover'):
        # No picture on the page: Spotify's link-preview service has one.
        try:
            url = urllib.parse.quote(f'https://open.spotify.com/track/{ref_id}', safe='')
            o = json.loads(spotify_get('https://open.spotify.com/oembed?url=' + url)[1])
            if isinstance(o, dict) and clean_cover(o.get('thumbnail_url')):
                tracks[0]['cover'] = o['thumbnail_url']
        except Exception:  # noqa: BLE001 - a song without a picture is still a song
            pass
    return tracks


def link_video(text: str):
    """The YouTube video named somewhere in a piece of shared text, or None."""
    for word in [text.strip()] + re.findall(r'https?://[^\s<>"\']+', text):
        video = youtube_id(word) or youtube_id('https://' + word if '://' not in word else word)
        if video:
            return video
    return None


# ------------------------------------------------------------------ splitting into instruments

def run_ffmpeg(args: list):
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    try:
        r = subprocess.run([tool('ffmpeg'), '-v', 'error', '-nostdin', '-y', *args],
                           stdin=subprocess.DEVNULL, capture_output=True, creationflags=flags, timeout=900)
    except subprocess.TimeoutExpired:
        raise RuntimeError('ffmpeg took far too long with this file.')
    if r.returncode != 0:
        raise RuntimeError('ffmpeg: ' + r.stderr.decode('utf-8', 'replace')[-300:])


def load_audio(src: Path, tmp: Path):
    """The whole song as float32 stereo at 44.1 kHz (ffmpeg does the decoding)."""
    import numpy as np
    raw = tmp / 'mix.f32'
    run_ffmpeg(['-i', str(src), '-t', str(MAX_SECONDS + 60), '-vn', '-map', '0:a:0', '-f', 'f32le', '-ac', '2', '-ar', str(RATE), str(raw)])
    data = np.fromfile(raw, dtype='<f4')
    raw.unlink(missing_ok=True)
    if data.size < RATE // 2:
        raise RuntimeError('There is no sound in this file.')
    return np.ascontiguousarray(data[: data.size // 2 * 2].reshape(-1, 2).T)


def silent_share(src: Path) -> float:
    """How much of a song is silence, from 0 to 1: stretches of a second or more that stay under -50 dB. The short
    gaps between notes are music and do not count. The web game measures it the same way (silentShare)."""
    import numpy as np
    raw = src.with_name('listen.f32')
    try:
        run_ffmpeg(['-i', str(src), '-t', str(MAX_SECONDS + 60), '-vn', '-map', '0:a:0', '-f', 'f32le', '-ac', '1', '-ar', '22050', str(raw)])
        data = np.fromfile(raw, dtype='<f4')
    finally:
        raw.unlink(missing_ok=True)
    step = 1102
    n = data.size // step
    if not n:
        return 1.0
    loud = np.sqrt(np.mean(np.square(data[: n * step].reshape(n, step)), axis=1)) >= 0.00316
    edges = np.flatnonzero(np.concatenate(([True], loud, [True])))
    runs = np.diff(edges) - 1                # how many quiet twentieths of a second lie between two loud ones
    return float(runs[runs >= 20].sum()) / n


def refuse_silence(song: Path):
    """A song that is silent, or silent for more than half of it, is not taken."""
    share = silent_share(song)
    if share > 0.99:
        raise RuntimeError('That song is completely silent.')
    if share > 0.5:
        raise RuntimeError(f'More than half of that song is silence ({round(share * 100)}%).')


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

AUDIO_TYPES = {'.m4a': 'audio/mp4', '.mp4': 'audio/mp4', '.aac': 'audio/aac', '.webm': 'audio/webm',
               '.opus': 'audio/ogg', '.ogg': 'audio/ogg', '.mp3': 'audio/mpeg', '.wav': 'audio/wav',
               '.flac': 'audio/flac'}


def audio_type(name: str) -> str:
    """What kind of sound file this is, from the end of its name."""
    return AUDIO_TYPES.get(os.path.splitext(name)[1].lower(), 'application/octet-stream')


def to_m4a(song: Path, folder: Path, say) -> Path:
    """Makes sure a song is AAC in an .m4a file, which every phone's browser can play (iPhones cannot
    play YouTube's Opus). YouTube's own m4a is kept as it is; anything else is converted."""
    if song.suffix.lower() == '.m4a':
        return song
    say('Converting the song so iPhones can play it', None)
    out = folder / 'song.m4a'
    run_ffmpeg(['-i', str(song), '-t', str(MAX_SECONDS + 60), '-vn', '-map', '0:a:0', '-c:a', 'aac', '-b:a', '160k', '-ac', '2',
                '-movflags', '+faststart', str(out)])
    song.unlink(missing_ok=True)
    return out


class Job:
    def __init__(self, key: str, title: str, artist: str, seconds: float, upload: Path | None = None,
                 split: bool = True, video: str | None = None, m4a: bool = False, source: str | None = None,
                 clip: str | None = None):
        self.clip = clip            # a TikTok: its own sound is the song
        self.video = video          # a YouTube video the phone named itself: no search, this one
        self.split = split          # False: the phone only wants the song, not its instruments
        self.m4a = m4a              # True: hand the song back as AAC in an .m4a file (for the web game)
        self.source = source        # where it came from: 'spotify:track:<id>' or 'youtube:<id>'
        self.cover = None           # the song's cover picture on Spotify, when it came from there
        self.id = secrets.token_hex(8)
        self.key, self.title, self.artist, self.seconds, self.upload = key, title, artist, seconds, upload
        self.state = 'waiting'
        self.message = 'Waiting for its turn'
        self.progress = None
        self.error = None
        self.result = None
        self.folder = home() / 'songs' / key
        self.started = time.time()
        self.detail = ''            # what really went wrong, for the diagnostic log

    def say(self, message, progress=None):
        self.message, self.progress = message, progress

    def public(self) -> dict:
        doc = {'id': self.id, 'state': self.state, 'message': self.message, 'progress': self.progress,
               'title': self.title, 'artist': self.artist}
        if self.source:
            doc['source'] = self.source
        if self.cover:
            doc['cover'] = self.cover
        if self.error:
            doc['error'] = self.error
        if self.result:
            doc.update(self.result)
            doc['audioType'] = audio_type(str(self.result.get('song') or ''))
            # The length: of the YouTube video that was fetched if known, else what the phone said.
            try:
                seconds = float((self.result.get('match') or {}).get('duration') or self.seconds or 0)
            except (TypeError, ValueError):
                seconds = 0
            if seconds > 0:
                doc['seconds'] = seconds
                doc['durationMs'] = int(seconds * 1000)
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
    if done and not job.upload and not job.video and not job.clip and not done.get('video'):
        # Kept from before the sources were noted: the song is looked for afresh, so there is a choice of sources.
        done = None
    if done and (job.video or job.clip) and done.get('match'):
        job.title, job.artist = done['match'].get('title') or job.title, done['match'].get('channel') or job.artist
    if done and (done.get('split', True) or not job.split):
        os.utime(job.folder / 'done.json')
        job.result, job.state, job.message = done, 'done', 'Ready'
        return
    job.state = 'working'
    match = None
    video, sources = None, []      # the YouTube video the sound came from, and the best three it was chosen from
    if done:
        # The song is already here from a time the phone didn't want it split: only the split is left.
        song = job.folder / done['song']
        match = done.get('match')
        video, sources = done.get('video'), done.get('sources') or []
    else:
        shutil.rmtree(job.folder, ignore_errors=True)
        job.folder.mkdir(parents=True, exist_ok=True)
        if job.upload:
            song = job.folder / ('song' + job.upload.suffix)
            shutil.move(str(job.upload), song)
        elif job.clip:
            job.say('Looking at the link')
            try:
                found = look_clip(job.clip)
                if 0 < (found.get('duration') or 0) < MIN_SECONDS:
                    raise ClipError(TOO_SHORT)
                if (found.get('duration') or 0) > MAX_CLIP_SECONDS + 1:
                    raise ClipError('That video is longer than 5 minutes.')
                job.title, job.artist = found['title'], found['channel']
                match = {k: found.get(k) for k in ('title', 'channel', 'duration', 'url')}
                job.say('Downloading the song', 0)
                song = download(found['url'], job.folder, job.say, job.m4a, clip=True)
            except ClipError:
                raise
            except Exception as e:  # noqa: BLE001 - the details are for this PC's log, not for the phone
                log('clip failed:', job.clip, '|', str(e)[:300])
                job.detail = str(e)
                raise RuntimeError('That link could not be fetched. It may be private, removed or blocked right now')
        elif job.video:
            job.say('Looking at the YouTube link')
            found = look(job.video)
            if found.get('live'):
                raise RuntimeError('That is a live stream, not a song.')
            if 0 < (found.get('duration') or 0) < MIN_SECONDS:
                raise RuntimeError(TOO_SHORT)
            if (found.get('duration') or 0) > MAX_SECONDS:
                raise RuntimeError('That video is longer than 10 minutes.')
            job.title, job.artist = found['title'], found['channel']
            match = {k: found.get(k) for k in ('title', 'channel', 'duration', 'url')}
            video = job.video
            job.say('Downloading the song', 0)
            song = download(found['url'], job.folder, job.say, job.m4a)
        else:
            if job.seconds > MAX_SECONDS:
                raise RuntimeError('That song is longer than 10 minutes.')
            job.say('Looking for the song on YouTube')
            found = search(job.title, job.artist, job.seconds, job.say)
            log('match:', found['title'], '|', found['channel'], '|', found.get('duration'), 's | score', found['score'])
            match = {k: found.get(k) for k in ('title', 'channel', 'duration', 'url', 'score')}
            video, sources = found.get('id'), found.get('sources') or []
            job.say('Downloading the song', 0)
            song = download(found['url'], job.folder, job.say, job.m4a)
        refuse_silence(song)
        if job.m4a:
            song = to_m4a(song, job.folder, job.say)
    doc = {'song': song.name, 'stems': [], 'split': job.split}
    if job.split:
        doc['stems'] = make_stems(song, job.folder, job.say)
        doc['device'] = SPLITTER.device_name
    if match:
        doc['match'] = match
    if video:
        doc['video'], doc['sources'] = video, sources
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
            job.detail = job.detail or str(e) or type(e).__name__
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
            busy = any(j.folder == folder and j.state in ('waiting', 'working') for j in list(JOBS.values()))
            if not busy and (not marker.exists() or marker.stat().st_mtime < limit):
                shutil.rmtree(folder, ignore_errors=True)
    with JOBS_LOCK:
        for jid in [j for j, job in JOBS.items() if job.state in ('done', 'error') and time.time() - job.started > 6 * 3600]:
            JOBS.pop(jid, None)
        waiting = {str(j.upload) for j in JOBS.values() if j.upload and j.state in ('waiting', 'working')}
    incoming = home() / 'incoming'            # uploads nobody is working on any more
    if incoming.is_dir():
        for f in incoming.iterdir():
            try:
                if str(f) not in waiting and time.time() - f.stat().st_mtime > 3600:
                    f.unlink()
            except OSError:
                pass


JOBS_LOCK = threading.Lock()


def add_job(job: Job) -> Job:
    with JOBS_LOCK:
        for other in JOBS.values():           # the same song asked for twice: one job
            if other.key == job.key and other.state in ('waiting', 'working'):
                return other
        JOBS[job.id] = job
    WAITING.put(job)
    return job


# ------------------------------------------------------------------ links

class LinkError(Exception):
    """A shared link that cannot be turned into songs. The message is for the person to read."""

    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.message, self.status = message, status


def jobs_for_link(text: str, split: bool):
    """A shared Spotify or YouTube link becomes one job per song, each handed back as .m4a.
    Returns (the jobs, how many songs were left out). Raises LinkError when the link is no use."""
    text = str(text)[:2000]
    if looks_like_spotify(text):
        try:
            ref = spotify_resolve(text)
            tracks = spotify_fetch(*ref) if ref else []
        except Exception as e:  # noqa: BLE001 - Spotify is down, changed, or this PC is offline
            log('spotify failed:', str(e)[:200])
            raise LinkError('Spotify did not answer. Try again in a moment.', 502)
        if not ref:
            raise LinkError('That Spotify link is not a song, an album or a playlist.')
        if not tracks:
            raise LinkError('No songs were found at that Spotify link.')
        jobs, skipped = [], 0
        for t in tracks:
            seconds = t['durationMs'] / 1000
            if seconds > MAX_SECONDS or len(jobs) >= MAX_LINK_SONGS:
                skipped += 1            # longer than ten minutes, or more than fifty songs
                continue
            job = Job('yt-' + t['id'] + '-m4a', t['title'][:200], t['artist'][:200], seconds,
                      split=split, m4a=True, source='spotify:track:' + t['id'])
            job.cover = clean_cover(t.get('cover'))
            job = add_job(job)
            job.cover = job.cover or clean_cover(t.get('cover'))      # (the same song may already be on its way)
            jobs.append(job)
        if not jobs:
            raise LinkError('That song is longer than 10 minutes.')
        return jobs, skipped
    video = link_video(text)
    clip = None if video else link_clip(text)
    if clip:
        return [add_job(Job('clip-' + hashlib.sha1(clip.encode()).hexdigest()[:16] + '-m4a', 'Clip', '', 0, split=split,
                            m4a=True, clip=clip))], 0
    if not video:
        raise LinkError('That is not a Spotify or YouTube link.')
    return [add_job(Job('ytv-' + re.sub(r'\W', '_', video) + '-m4a', 'YouTube song', '', 0, split=split, video=video,
                        m4a=True, source='youtube:' + video))], 0


# ------------------------------------------------------------------ the song library on GitHub
#
# The song library is a private GitHub repository. Phones read and write it directly; this PC is never
# reachable from the internet. Instead it looks in the repository every few seconds, like a mailbox:
#
#   requests/<reqid>.json    a phone asks for a link:  {"link": "...", "by": "<name>", "at": <ms>}
#   status/<reqid>.json      this PC says how it is going: {"state": "working" | "done" | "error",
#                            "message": "...", "songs": [{"id", "title", "artist"}], "error": "...", "at": <ms>}
#   songs/<id>/audio.m4a     the sound, and
#   songs/<id>/meta.json     {"id", "title", "artist", "durationMs", "audioType", "added", "by"}
#   songs/<id>/levels.json   written later by a phone; this PC never writes it
#
# A song's id is "web" and the first 16 letters of the SHA-1 of its audio file, so the same file is
# the same song everywhere. This PC only ever calls api.github.com, with the token from the status page.

GITHUB_API = 'https://api.github.com'
DEFAULT_REPO = 'ExTr3Me-Cobra/cobra-keys-library'
BRANCH = 'main'
REQUEST_ID = re.compile(r'[A-Za-z0-9_-]{4,40}')
SONG_ID = re.compile(r'[A-Za-z0-9_-]{4,64}')
MAX_LIBRARY_AUDIO = 40_000_000     # bigger songs are not put in the library
POLL_SECONDS = 1            # "nothing new" costs none of GitHub's hourly allowance. Not faster: GitHub also limits calls a minute, and the phones share this key (see pace)
CONFLICT_PAUSE = 1.5               # GitHub says "someone else just changed the library": wait, try again
STATUS_KEEP_HOURS = 24
MAX_AT_ONCE = 3                    # requests worked on at the same time

LIBRARY = {'ok': None, 'message': 'Not checked yet.', 'at': 0.0}     # shown on the status page
_BOX = {'etag': None, 'repo_ok': None, 'active': set(), 'tries': {}, 'given_up': set(), 'cleaned': 0.0, 'for': None,
        'trouble': None}
_BOX_LOCK = threading.Lock()
_WRITE_LOCK = threading.Lock()     # one change to the library at a time, so this PC does not trip over itself
_WAKE = threading.Event()


def library_config():
    """(repository, token). The token is '' until one is pasted into the status page."""
    lib = config().get('library')
    lib = lib if isinstance(lib, dict) else {}
    repo = lib.get('repo') if isinstance(lib.get('repo'), str) else ''
    token = lib.get('token') if isinstance(lib.get('token'), str) else ''
    if not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}', repo) or '..' in repo:
        repo = DEFAULT_REPO
    return repo, token.strip()


def set_library_token(token: str) -> str:
    """Keeps a new token (or forgets it when empty). Returns '' when done, or what is wrong in plain words."""
    token = ''.join(str(token).split())
    if token and not re.fullmatch(r'[A-Za-z0-9_]{20,255}', token):
        return 'That does not look like a GitHub token. Copy the whole token and paste it again.'
    with CONFIG_LOCK:
        doc = config()
        lib = doc.get('library') if isinstance(doc.get('library'), dict) else {}
        lib['token'] = token
        lib.setdefault('repo', DEFAULT_REPO)
        doc['library'] = lib
        write_file(home() / 'config.json', json.dumps(doc).encode('utf-8'))
    log('library token', 'replaced' if token else 'removed')       # the token itself is never written to the log
    LIBRARY.update(ok=None, message='Checking the new token...' if token else 'No token yet.', at=time.time())
    _WAKE.set()
    return ''


class GitHubError(Exception):
    """GitHub said no, or could not be reached. The message is plain English for the status page."""

    def __init__(self, message: str, wait: float = 0):
        super().__init__(message)
        self.message, self.wait = message, wait


class SongProblem(Exception):
    """One song that cannot go in the library (the rest of a list carries on)."""


def github(method: str, path: str, token: str, body=None, headers=None, timeout: float = 30):
    """One call to api.github.com. Returns (status, headers, body bytes); raises OSError when GitHub
    cannot be reached. Redirects are not followed, so the token is never sent anywhere else."""
    data = None if body is None else json.dumps(body).encode('utf-8')
    req = urllib.request.Request(GITHUB_API + path, data=data, method=method, headers={
        'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'cobra-keys-forge/' + str(VERSION),
        **({'Content-Type': 'application/json'} if data is not None else {}), **(headers or {})})
    try:
        with urllib.request.build_opener(_NoRedirect).open(req, timeout=timeout) as r:
            return r.status, {k.lower(): v for k, v in r.headers.items()}, r.read()
    except urllib.error.HTTPError as e:
        with e:
            return e.code, {k.lower(): v for k, v in e.headers.items()}, e.read(1_000_000)


_LEFT = {'share': 1.0, 'reset': 0.0}     # how much of this hour's allowance GitHub says is left (the phones use the same one), and when it is full again
PACE = ((0.4, 1), (0.2, 3), (0.1, 8), (0.0, 20))     # with at least this share left: look every so many times POLL_SECONDS


def note_left(headers: dict):
    """Every answer from GitHub says how many questions this key has left for the hour."""
    try:
        most, left = float(headers['x-ratelimit-limit']), float(headers['x-ratelimit-remaining'])
        if most > 0 and headers.get('x-ratelimit-resource', 'core') == 'core':
            _LEFT.update(share=left / most, reset=float(headers['x-ratelimit-reset']))
    except (KeyError, TypeError, ValueError):
        pass


def pace() -> float:
    """Seconds until the next look at the library: longer when the hour's allowance runs low, so the phones get what is left."""
    if time.time() >= _LEFT['reset']:
        return POLL_SECONDS
    return POLL_SECONDS * next(times for share, times in PACE if _LEFT['share'] >= share)


def gh(method: str, path: str, body=None, etag=None, timeout: float = 30):
    """A call about the library. Returns (status, headers, the JSON answer or None) for answers this
    program knows what to do with (2xx, 304, 404, 409, 422) and raises GitHubError for the rest."""
    repo, token = library_config()
    if not token:
        raise GitHubError('No token yet.')
    try:
        status, headers, data = github(method, f'/repos/{repo}{path}', token, body,
                                       {'If-None-Match': etag} if etag else None, timeout)
    except GitHubError:
        raise
    except Exception as e:  # noqa: BLE001 - no network, GitHub down, a time-out
        log('github could not be reached:', type(e).__name__)
        raise GitHubError('This PC could not reach GitHub. Is it online? It will keep trying.')
    note_left(headers)
    if status == 401:
        raise GitHubError('GitHub did not accept the token. It may have expired: paste a new one.', 300)
    if status in (403, 429):
        if status == 429 or headers.get('x-ratelimit-remaining') == '0' or headers.get('retry-after'):
            try:
                wait = float(headers.get('retry-after') or 0) or float(headers.get('x-ratelimit-reset') or 0) - time.time()
            except ValueError:
                wait = 0
            raise GitHubError('GitHub asked this PC to slow down. It will try again in a while.', min(max(wait, 60), 3600))
        raise GitHubError('The token is not allowed to change the library. It needs "Contents: Read and write" '
                          'for the library repository.', 300)
    if status >= 500 or 300 <= status < 304 or status in (305, 307, 308):
        raise GitHubError(f'GitHub is having trouble (error {status}). It will try again.')
    try:
        doc = json.loads(data.decode('utf-8')) if data else None
    except ValueError:
        doc = None
    return status, headers, doc


def gh_path(path: str) -> str:
    return '/contents' + ('/' + urllib.parse.quote(path, safe='/') if path else '')


def gh_list(folder: str):
    """The files in a folder of the library as ({name: sha}, etag). {} when there is no such folder."""
    status, headers, doc = gh('GET', gh_path(folder) + '?ref=' + BRANCH)
    if status == 404 or not isinstance(doc, list):
        return {}, None
    return {str(e.get('name')): str(e.get('sha')) for e in doc if isinstance(e, dict) and e.get('type') == 'file'}, \
        headers.get('etag')


def gh_read(path: str):
    """A small file of the library as (its JSON, sha). (None, sha) when it is not JSON; (None, None) when missing."""
    import base64
    status, _, doc = gh('GET', gh_path(path) + '?ref=' + BRANCH)
    if status != 200 or not isinstance(doc, dict):
        return None, None
    try:
        if int(doc.get('size') or 0) > 200_000:
            return None, doc.get('sha')
        return json.loads(base64.b64decode(doc.get('content') or '').decode('utf-8')), doc.get('sha')
    except (ValueError, TypeError):
        return None, doc.get('sha')


def gh_write(path: str, data: bytes, message: str, replace: bool = False, timeout: float = 60, sha=None):
    """Puts a file in the library. Returns False when it was already there and replace is False; otherwise
    the file's new fingerprint (pass it back as sha to replace the file again without asking for it first).
    When someone else changed the library at the same moment (409) it waits a little and tries again."""
    import base64
    body = {'message': message, 'content': base64.b64encode(data).decode('ascii'), 'branch': BRANCH}
    if sha and replace:
        body['sha'] = sha
    with _WRITE_LOCK:
        for attempt in range(5):
            status, _, doc = gh('PUT', gh_path(path), body, timeout=timeout)
            if status in (200, 201):
                new = (doc.get('content') or {}).get('sha') if isinstance(doc, dict) and isinstance(doc.get('content'), dict) else None
                return new or True
            if status == 422 and 'sha' not in body:
                # Most likely GitHub wants the old file's fingerprint, because the file is already there.
                sha = gh_sha(path)
                if not sha:
                    raise GitHubError('GitHub would not save a file (error 422).')
                if not replace:
                    return False
                body['sha'] = sha
                continue
            if status in (409, 422):
                time.sleep(CONFLICT_PAUSE)
                if 'sha' in body:               # the file itself may have changed meanwhile
                    body['sha'] = gh_sha(path)
                    if not body['sha']:
                        del body['sha']
                continue
            if status == 404:
                raise GitHubError('GitHub cannot find the library with this token. Check the token is for that repository.', 300)
            raise GitHubError(f'GitHub would not save a file (error {status}).')
    raise GitHubError('The library kept changing while this PC tried to save. It will try again.')


def gh_sha(path: str):
    """The fingerprint GitHub needs before it lets a file be replaced or removed. None when missing."""
    folder, _, name = path.rpartition('/')
    return gh_list(folder)[0].get(name)


def gh_delete(path: str, sha, message: str):
    with _WRITE_LOCK:
        for attempt in range(5):
            sha = sha or gh_sha(path)
            if not sha:
                return                          # already gone
            status, _, _ = gh('DELETE', gh_path(path), {'message': message, 'sha': sha, 'branch': BRANCH})
            if status in (200, 204, 404):
                return
            if status not in (409, 422):
                raise GitHubError(f'GitHub would not remove a file (error {status}).')
            time.sleep(CONFLICT_PAUSE)
            sha = None
    raise GitHubError('The library kept changing while this PC tried to tidy up. It will try again.')


def now_ms() -> int:
    return int(time.time() * 1000)


def song_id_for(data: bytes) -> str:
    """The library's name for a song: the same sound file is the same song on every device."""
    return 'web' + hashlib.sha1(data).hexdigest()[:16]


def save_to_library(job: Job, by: str, title: str = '', artist: str = '', cover=None) -> dict:
    """Puts one finished download in the library, unless it is there already. title, artist and cover
    stand in for the job's own when given. Returns the song as the status file lists it:
    {'id', 'title', 'artist', 'video', 'sources'} and 'cover' when there is one."""
    file = job.folder / str(job.result['song'])
    if file.suffix.lower() != '.m4a':
        raise SongProblem('it did not come out as an .m4a file')
    if file.stat().st_size > MAX_LIBRARY_AUDIO:
        raise SongProblem('it is too big for the library (over 40 MB)')
    data = file.read_bytes()
    sid = song_id_for(data)
    video = job.result.get('video') if isinstance(job.result.get('video'), str) else None
    sources = job.result.get('sources') if isinstance(job.result.get('sources'), list) else []
    song = {'id': sid, 'title': title or job.title, 'artist': artist or job.artist, 'video': video, 'sources': sources}
    cover = clean_cover(cover) or clean_cover(job.cover)
    if cover:
        song['cover'] = cover
    have = gh_list('songs/' + sid)[0]
    if 'audio.m4a' not in have:
        gh_write(f'songs/{sid}/audio.m4a', data, f'Add {sid}', timeout=600)
    if 'meta.json' not in have:
        meta = {'id': sid, 'title': song['title'], 'artist': song['artist'], 'durationMs': job.public().get('durationMs') or 0,
                'audioType': 'audio/mp4', 'added': now_ms(), 'by': by, 'video': video}
        if cover:
            meta['cover'] = cover
        gh_write(f'songs/{sid}/meta.json', json.dumps(meta).encode('utf-8'), f'Add {sid} details')
    return song


def gh_remove_folder(folder: str, message: str, depth: int = 0) -> int:
    """Removes every file under a folder of the library. Returns how many were removed."""
    status, _, doc = gh('GET', gh_path(folder) + '?ref=' + BRANCH)
    if status != 200 or not isinstance(doc, list):
        return 0
    removed = 0
    for entry in doc:
        name = str(entry.get('name') or '') if isinstance(entry, dict) else ''
        if not name or '/' in name or name in ('.', '..'):
            continue
        if entry.get('type') == 'dir':
            if depth < 3:
                removed += gh_remove_folder(folder + '/' + name, message, depth + 1)
        else:
            gh_delete(folder + '/' + name, entry.get('sha'), message)
            removed += 1
    return removed


def stage_of(job: Job) -> str:
    """A job's progress in a few plain steps (each change of step is written to the library once)."""
    if job.state == 'waiting':
        return 'Waiting for its turn'
    return 'Finding it' if 'ook' in (job.message or '') else 'Downloading'


PREVIEW_ID = re.compile(r'[A-Za-z0-9_-]{4,20}')
PREVIEW_SECONDS = 30


def make_previews(song: dict):
    """A short sample of each other source a song could have come from, kept in the library as
    previews/<video>.m4a, so a phone can hear them before choosing one. (YouTube's own player often
    refuses to play inside the game.) Only the sound, thirty seconds from a little way in. Nothing here
    may fail the request: the song itself is already in the library."""
    have = None
    for src in song.get('sources') or []:
        video = src.get('video') if isinstance(src, dict) else None
        if not isinstance(video, str) or not PREVIEW_ID.fullmatch(video) or video == song.get('video'):
            continue
        folder = None
        try:
            if have is None:
                have = gh_list('previews')[0]
            if video + '.m4a' in have:
                continue
            folder = Path(tempfile.mkdtemp(prefix='preview-', dir=str(home())))
            file = download('https://www.youtube.com/watch?v=' + video, folder, lambda *a: None, m4a=True)
            seconds = src.get('seconds') if isinstance(src.get('seconds'), (int, float)) else 0
            start = max(0, min(seconds * 0.3, seconds - PREVIEW_SECONDS)) if seconds else 0
            out = folder / 'preview.m4a'
            run_ffmpeg(['-ss', str(round(start, 1)), '-t', str(PREVIEW_SECONDS), '-i', str(file), '-vn', '-map', '0:a:0',
                        '-c:a', 'aac', '-b:a', '64k', '-ac', '1', '-movflags', '+faststart', str(out)])
            gh_write(f'previews/{video}.m4a', out.read_bytes(), f'Preview of {video}', replace=True, timeout=120)
        except Exception as e:  # noqa: BLE001 - a preview is a nicety
            log('no preview of', video, type(e).__name__)
        finally:
            if folder:
                shutil.rmtree(folder, ignore_errors=True)


def gh_blob(sha: str, timeout: float = 240):
    """A file of the library by its fingerprint, whatever its size. None when it is not there."""
    import base64
    status, _, doc = gh('GET', f'/git/blobs/{sha}', timeout=timeout)
    if status != 200 or not isinstance(doc, dict) or doc.get('encoding') != 'base64':
        return None
    try:
        return base64.b64decode(doc.get('content') or '')
    except ValueError:
        return None


def handle_stems(reqid: str, doc: dict, tell, finish):
    """An experiment, for Cobra only: splits a song that is already in the library into its instruments and
    puts one small sound file per instrument beside it, as stems/<song>/<instrument>.opus with an index.json.
    The phone listens to each of them to make its levels. The song itself is not touched."""
    def no(why: str):
        return finish('error', why, why)
    song = doc['stems']
    if not SONG_ID.fullmatch(song):
        return no('That request could not be read.')
    if str(doc.get('by') or '').strip().lower() != 'cobra':
        return no('Only Cobra can ask for a song to be split into instruments.')
    log('library request', reqid, 'instruments of', song)
    if 'index.json' in gh_list('stems/' + song)[0]:
        return finish('done', 'The instruments are in your library.')
    files = gh_list('songs/' + song)[0]
    if 'audio.m4a' not in files:
        return no('That song is not in the library.')
    tell('working', 'Getting the song')
    data = gh_blob(files['audio.m4a'])
    if not data or len(data) > MAX_LIBRARY_AUDIO:
        return no('The song could not be read from the library.')
    folder = home() / 'stems' / song
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True, exist_ok=True)
    try:
        src = folder / 'audio.m4a'
        src.write_bytes(data)
        said = {'last': ''}

        def say(message, progress=None):
            # Not every step of the way: each word written to the library is a change to it.
            if message and message != said['last'] and time.time() - said.get('at', 0) > 8:
                said['last'], said['at'] = message, time.time()
                tell('working', message)
        try:
            stems = make_stems(src, folder, say)
        except ImportError:
            return no('The instrument splitter is not installed on this PC. Run the installer again.')
        except RuntimeError as e:
            return no('The song could not be split: ' + str(e)[:200])
        if not stems:
            return no('No instruments could be told apart in this song.')
        tell('working', 'Saving the instruments to your library')
        for stem in stems:
            gh_write(f'stems/{song}/{stem["file"]}', (folder / stem['file']).read_bytes(), f'Instruments of {song}: {stem["name"]}',
                     replace=True, timeout=240)
        # The index goes last: it is what says the instruments are all there.
        gh_write(f'stems/{song}/index.json', json.dumps({'stems': stems, 'model': MODEL, 'at': now_ms()}).encode('utf-8'),
                 f'Instruments of {song}', replace=True)
    finally:
        shutil.rmtree(folder, ignore_errors=True)
    finish('done', 'The instruments are in your library.')


def plain_detail(text: str) -> str:
    """What went wrong, without this PC's folders, internet addresses or keys."""
    text = str(text).replace(str(home()), '~').replace(str(Path.home()), '~')
    text = re.sub(r'gh[a-z]_\w+|github_pat_\w+', '(hidden)', text)
    text = re.sub(r'\b\d{1,3}(?:\.\d{1,3}){3}\b|(?:[0-9a-fA-F]{1,4}:){3,7}[0-9a-fA-F:]*', '(address)', text)
    return re.sub(r'\s+', ' ', text).strip()[:600]


def handle_request(reqid: str, sha):
    """One request from a phone, start to finish. Raises GitHubError when GitHub got in the way
    (the request is then left where it is and tried again)."""
    path = f'status/{reqid}.json'
    songs, known = [], {'sha': None}

    def tell(state: str, message: str, error: str = ''):
        doc = {'state': state, 'message': message, 'songs': songs, 'at': now_ms()}
        if error:
            doc['error'] = error
        if known.get('detail'):                 # never shown in the game: it is there to look into problems with
            doc['detail'] = known['detail']
        new = gh_write(path, json.dumps(doc).encode('utf-8'), f'{reqid}: {state}', replace=True, sha=known['sha'])
        known['sha'] = new if isinstance(new, str) else None

    def finish(state: str, message: str, error: str = ''):
        tell(state, message, error)
        gh_delete(f'requests/{reqid}.json', sha, f'{reqid}: handled')

    doc, sha = gh_read(f'requests/{reqid}.json')
    if sha is None:
        return                                  # the phone took it back
    if isinstance(doc, dict) and isinstance(doc.get('stems'), str):
        return handle_stems(reqid, doc, tell, finish)       # an experiment: a song already in the library, split into its instruments
    link = doc.get('link') if isinstance(doc, dict) else None
    if not isinstance(link, str) or not link.strip():
        return finish('error', 'That request could not be read.', 'That request could not be read.')
    by = re.sub(r'[^\w .-]', '', str(doc.get('by') or ''))[:40]
    # "replaces": this request swaps a song already in the library for another YouTube video of it.
    replaces = doc.get('replaces') if isinstance(doc.get('replaces'), str) and SONG_ID.fullmatch(doc['replaces']) else None
    title = doc['title'].strip()[:200] if replaces and isinstance(doc.get('title'), str) else ''
    artist = doc['artist'].strip()[:200] if replaces and isinstance(doc.get('artist'), str) else ''
    cover = clean_cover(doc.get('cover')) if replaces else None
    log('library request', reqid, 'from', by or 'someone', '(a replacement)' if replaces else '')
    tell('working', 'Finding it')
    if replaces and (looks_like_spotify(link) or not link_video(link)):
        return finish('error', 'A replacement has to be a YouTube link.', 'A replacement has to be a YouTube link.')
    try:
        jobs, skipped = jobs_for_link(link, False)
    except LinkError as e:
        return finish('error', e.message, e.message)

    failed, said = [], 'Finding it'
    deadline = time.time() + 1200 * len(jobs)
    for n, job in enumerate(jobs, 1):
        many = f'Song {n} of {len(jobs)}: ' if len(jobs) > 1 else ''
        while job.state in ('waiting', 'working') and time.time() < deadline:
            # A single song says each step; a list only says which song it is on (every note is a commit).
            saying = many + job.title if many else stage_of(job)
            if saying != said and not (job.state == 'waiting' and not many):
                tell('working', saying)
                said = saying
            time.sleep(0.5)
        if job.state != 'done' or not job.result:
            failed.append(f'{job.title} ({job.error or "it took too long"})')
            if job.detail:
                known['detail'] = (known.get('detail', '') + plain_detail(job.detail) + ' ')[:1500]
            continue
        if not many:
            tell('working', 'Saving to your library')
        try:
            song = save_to_library(job, by, title, artist, cover)
        except SongProblem as e:               # (GitHub trouble is not caught here: the request is tried again later)
            failed.append(f'{job.title} ({e})')
            continue
        if replaces and replaces != song['id']:
            # The new one is safely in the library: now the old one goes, with its levels and all.
            if gh_remove_folder('songs/' + replaces, f'Replace {replaces} with {song["id"]}'):
                song['replaced'] = replaces
        songs.append(song)

    left_out = f' {skipped} more were left out (longer than 10 minutes, or past the first {MAX_LINK_SONGS}).' if skipped else ''
    if not songs:
        why = 'Could not get ' + '; '.join(failed)[:600] + '.'
        return finish('error', why, why)
    if failed:
        return finish('done', f'{len(songs)} of {len(jobs)} songs are in your library. Could not get: '
                      + '; '.join(failed)[:600] + '.' + left_out)
    finish('done', ('Your song is in your library.' if len(jobs) == 1 else f'All {len(songs)} songs are in your library.') + left_out)
    if len(jobs) == 1:                          # one song: samples of its other sources, for the phone's "Listen"
        make_previews(songs[0])


RETRY_AFTER = (30, 120, 600, 1800)     # seconds before a request that GitHub got in the way of is tried again


def _work(reqid: str, sha):
    """Runs one request in its own thread, and notes how it ended."""
    try:
        handle_request(reqid, sha)
        with _BOX_LOCK:
            _BOX['tries'].pop(reqid, None)
            _BOX['trouble'] = None
    except GitHubError as e:
        # GitHub got in the way (no network, a bad token...). The request stays where it is and is tried
        # again later; what was already downloaded is kept, so trying again costs little.
        log('library request', reqid, 'has to wait:', e.message)
        with _BOX_LOCK:
            tries = _BOX['tries'].get(reqid, (0, 0))[0] + 1
            _BOX['tries'][reqid] = (tries, time.time() + RETRY_AFTER[min(tries, len(RETRY_AFTER)) - 1])
            _BOX['trouble'] = (e.message, time.time())
    except Exception as e:  # noqa: BLE001 - nothing a request does may stop the helper
        log('library request', reqid, 'failed:', type(e).__name__)
        traceback.print_exc()
        message = 'Something went wrong on the PC with this request.'
        try:
            doc = {'state': 'error', 'message': message, 'error': message, 'songs': [], 'at': now_ms()}
            gh_write(f'status/{reqid}.json', json.dumps(doc).encode('utf-8'), f'{reqid}: error', replace=True)
            gh_delete(f'requests/{reqid}.json', None, f'{reqid}: handled')
        except Exception:  # noqa: BLE001 - it could not even be said: leave the request alone from now on
            with _BOX_LOCK:
                _BOX['given_up'].add(reqid)
    finally:
        with _BOX_LOCK:
            _BOX['active'].discard(reqid)
            _BOX['etag'] = None                 # look again properly next time
        _WAKE.set()


def clean_old_status():
    """Removes notes about requests that finished more than a day ago."""
    limit = now_ms() - STATUS_KEEP_HOURS * 3600 * 1000
    for name, sha in gh_list('status')[0].items():
        reqid = name[:-5]
        if not name.endswith('.json') or reqid in _BOX['active']:
            continue
        doc, _ = gh_read('status/' + name) if REQUEST_ID.fullmatch(reqid) else (None, None)
        at = doc.get('at') if isinstance(doc, dict) else None
        if isinstance(at, (int, float)) and not isinstance(at, bool) and at < limit:
            gh_delete('status/' + name, sha, f'{reqid}: tidied')
            # The samples of its other sources go with it: the choice was only open for a few minutes.
            previews = None
            for song in doc.get('songs') if isinstance(doc.get('songs'), list) else []:
                for src in (song.get('sources') or []) if isinstance(song, dict) else []:
                    video = src.get('video') if isinstance(src, dict) else None
                    if isinstance(video, str) and PREVIEW_ID.fullmatch(video):
                        previews = gh_list('previews')[0] if previews is None else previews
                        if video + '.m4a' in previews:
                            gh_delete(f'previews/{video}.m4a', previews[video + '.m4a'], f'{reqid}: tidied')


# ------------------------------------------------------------------ deleted means deleted
#
# GitHub keeps every file a library ever had in its history, so a deleted song would live on there. After a
# song is deleted (or swapped for another source) this PC finishes the job: whatever is left of the song goes,
# the copies on this PC go, and the library's history is replaced by a single entry holding what is in it now.
# The players' scores on a deleted song are kept, as numbers only, under plays/<player>/.

_CLEAN = {'on': True, 'next': None, 'seen': None}
CLEAN_AFTER = 60                    # seconds: a phone deletes a song file by file, and is given time to finish


def clean_state() -> dict:
    try:
        doc = json.loads((home() / 'library-songs.json').read_text('utf-8'))
        return doc if isinstance(doc, dict) and isinstance(doc.get('songs'), list) else {}
    except (OSError, ValueError):
        return {}


def clean_state_save(songs):
    path = home() / 'library-songs.json'
    path.with_suffix('.tmp').write_text(json.dumps({'repo': library_config()[0], 'songs': sorted(songs)}), 'utf-8')
    path.with_suffix('.tmp').replace(path)


def clean_look(top: list):
    """Notices that a song has gone since the last look, also one deleted while this PC was off."""
    if not _CLEAN['on'] or _CLEAN['next'] is not None:
        return
    entry = next((e for e in top if isinstance(e, dict) and e.get('name') == 'songs' and e.get('type') == 'dir'), None)
    mark = entry.get('sha') if entry else ''
    if mark == _CLEAN['seen']:
        return
    now = set()
    if entry:
        status, _, doc = gh('GET', f'/git/trees/{mark}?recursive=1')
        if status != 200 or not isinstance(doc, dict) or not isinstance(doc.get('tree'), list) or doc.get('truncated'):
            return
        now = {e['path'].split('/')[0] for e in doc['tree'] if isinstance(e, dict) and str(e.get('path')).endswith('/audio.m4a')}      # no sound: no song
    known = clean_state()
    if known.get('repo') != library_config()[0] or set(known['songs']) - now:       # (the first time ever counts too)
        _CLEAN['next'] = time.time() + CLEAN_AFTER
    elif set(known['songs']) != now:
        clean_state_save(now)
    _CLEAN['seen'] = mark


def clean_library():
    """Removes what is left of songs that are gone, keeping the players' scores, and then the history."""
    with _BOX_LOCK:
        if _BOX['active']:
            return False                        # a song is being added: a little later
    status, _, doc = gh('GET', f'/git/trees/{BRANCH}?recursive=1', timeout=60)
    if status != 200 or not isinstance(doc, dict) or not isinstance(doc.get('tree'), list) or doc.get('truncated'):
        return False
    files = {str(e.get('path')): e.get('sha') for e in doc['tree'] if isinstance(e, dict) and e.get('type') == 'blob'}
    live = {p.split('/')[1] for p in files if p.startswith('songs/') and p.endswith('/audio.m4a') and p.count('/') == 2}
    live = {i for i in live if not i.endswith('-acc') or i[:-4] in live}      # an Accurate copy goes with its song
    gone = 0
    for path, sha in sorted(files.items()):
        part = path.split('/')
        if part[0] not in ('songs', 'scores', 'ghosts', 'stems') or len(part) < 3 or not SONG_ID.fullmatch(part[1]) or part[1] in live:
            continue
        if part[0] == 'scores' and len(part) == 3 and part[2].endswith('.json') and PLAYER.fullmatch(part[2][:-5]):
            keep_at = f'plays/{part[2][:-5]}/deleted-{part[1]}.json'
            if keep_at not in files:
                scores, _ = gh_read(path)
                best = scores.get('best') if isinstance(scores, dict) and isinstance(scores.get('best'), dict) else {}
                # (Scores without the mark are from before everyone started afresh.)
                best = best if (scores.get('era') or 0) >= 2 else {}
                if best:
                    about = gh_read(f'songs/{part[1]}/meta.json')[0] if f'songs/{part[1]}/meta.json' in files else None
                    about = about if isinstance(about, dict) else {}
                    gh_write(keep_at, json.dumps({'song': part[1], 'title': about.get('title') or '', 'artist': about.get('artist') or '',
                                                  'name': scores.get('name') or part[2][:-5], 'best': best, 'levels': scores.get('levels') or '',
                                                  'deleted': now_ms()}).encode('utf-8'), f'Keep the scores of {part[1]}')
        gh_delete(path, sha, f'Delete {part[1]}')
        gone += 1
    if not forget_history():
        return False
    # This PC's own copies: finished songs are only kept so that asking again is quick.
    for name in ('songs', 'stems'):
        folder = home() / name
        for one in list(folder.iterdir()) if folder.is_dir() else []:
            if not any(j.folder == one and j.state in ('waiting', 'working') for j in list(JOBS.values())):
                shutil.rmtree(one, ignore_errors=True)
    clean_state_save(live)
    log('deleted songs are gone for good:', gone, 'leftover files and the old history removed')
    return True


def forget_history() -> bool:
    """Replaces the library's history by one entry holding exactly what is in it now. The swap is only made if
    nothing was saved in the meantime (GitHub compares and swaps in one step), so no phone's score can be lost."""
    _, _, about = gh('GET', '')
    node = about.get('node_id') if isinstance(about, dict) else None
    repo, token = library_config()
    for attempt in range(6):
        with _WRITE_LOCK:
            status, _, ref = gh('GET', f'/git/ref/heads/{BRANCH}')
            head = ref['object']['sha'] if status == 200 and isinstance(ref, dict) else None
            status, _, commit = gh('GET', f'/git/commits/{head}') if head else (0, None, None)
            if status != 200 or not isinstance(commit, dict) or not node:
                return False
            if not commit.get('parents'):
                return True                     # there is no history
            status, _, made = gh('POST', '/git/commits', {'message': 'Cobra Keys library', 'tree': commit['tree']['sha'], 'parents': []})
            if status != 201 or not isinstance(made, dict):
                return False
            status, _, data = github('POST', '/graphql', token, {
                'query': 'mutation($i: UpdateRefsInput!) { updateRefs(input: $i) { clientMutationId } }',
                'variables': {'i': {'repositoryId': node, 'refUpdates': [
                    {'name': f'refs/heads/{BRANCH}', 'beforeOid': head, 'afterOid': made['sha'], 'force': True}]}}})
        try:
            answer = json.loads(data.decode('utf-8'))
        except ValueError:
            answer = {}
        if status == 200 and isinstance(answer, dict) and not answer.get('errors') and (answer.get('data') or {}).get('updateRefs'):
            return True
        log('the history could not be replaced this time:', status, json.dumps(answer.get('errors') if isinstance(answer, dict) else '')[:300])
        time.sleep(CONFLICT_PAUSE)              # someone saved something just then: again, with that in it
    return False


def check_mailbox(threads: bool = True) -> float:
    """Looks in the library once for new requests. Returns how many seconds to wait before the next look.
    Never raises: whatever is wrong is noted for the status page."""
    try:
        repo, token = library_config()
        if not token:
            LIBRARY.update(ok=None, message='No token yet.', at=time.time())
            return POLL_SECONDS
        with _BOX_LOCK:
            if _BOX['for'] != (repo, token):    # a new token or repository: forget what was known
                _BOX.update(etag=None, repo_ok=None, tries={}, given_up=set(), trouble=None)
                _BOX['for'] = (repo, token)
                _PUSH.update(state=None, subs={}, sub_docs={}, subs_tree=None, duels_tree=None, key_ok=False, said={}, invited={}, chals=None, chals_tree=None, names=None, names_tree=None, seen={})
        # One question answers "has anything in the library changed since last time?". While nothing
        # has, GitHub answers "no" for free (it does not count against the hourly allowance).
        status, headers, top = gh('GET', gh_path('') + '?ref=' + BRANCH, etag=_BOX['etag'])
        if status != 304:
            if status != 200 or not isinstance(top, list) or not _BOX['repo_ok']:
                # Is the library there at all, and may this token change it?
                seen, _, about = gh('GET', '')
                if seen != 200:
                    raise GitHubError(f'GitHub cannot find the library "{repo}" with this token. '
                                      'Check the token is for that repository.', 300)
                if isinstance(about, dict) and isinstance(about.get('permissions'), dict) and about['permissions'].get('push') is False:
                    raise GitHubError('The token can read the library but not change it. It needs '
                                      '"Contents: Read and write".', 300)
            top = top if status == 200 and isinstance(top, list) else []
            now = sorted((str(e.get('name')), str(e.get('sha'))) for e in top if isinstance(e, dict))
            if HUB and now != _BOX.get('top'):
                HUB.changed()                   # the phones hear it from here, whoever changed it
            _BOX['top'] = now
            waiting = any(isinstance(e, dict) and e.get('type') == 'dir' and e.get('name') == 'requests' for e in top)
            found = gh_list('requests')[0] if waiting else {}
            with _BOX_LOCK:
                _BOX['repo_ok'], _BOX['etag'] = True, headers.get('etag') if status == 200 else None
            for name, sha in sorted(found.items()):
                reqid = name[:-5]
                if not name.endswith('.json') or not REQUEST_ID.fullmatch(reqid):
                    continue                    # not a request: left alone
                with _BOX_LOCK:
                    if reqid in _BOX['active'] or reqid in _BOX['given_up']:
                        continue
                    if len(_BOX['active']) >= MAX_AT_ONCE or _BOX['tries'].get(reqid, (0, 0))[1] > time.time():
                        _BOX['etag'] = None     # its turn comes later: keep looking properly until then
                        continue
                    _BOX['active'].add(reqid)
                if threads:
                    threading.Thread(target=_work, args=(reqid, sha), daemon=True).start()
                else:
                    _work(reqid, sha)
            try:
                check_push(top)                 # 1v1 invites and ready-ups: the phones are told
            except GitHubError:
                raise
            except Exception as e:  # noqa: BLE001 - notifications must never stop the mailbox
                log('notifications check failed:', type(e).__name__, str(e)[:120])
                _BOX['etag'] = None             # looked at again on the next round
            try:
                clean_look(top)                 # has a song been deleted?
            except GitHubError:
                raise
            except Exception as e:  # noqa: BLE001 - tidying must never stop the mailbox
                log('looking for deleted songs failed:', type(e).__name__, str(e)[:120])
        try:
            send_missed()                       # what was kept from someone who had left after all
            send_held()                         # what waited for a song to end
        except Exception as e:  # noqa: BLE001
            log('held notifications failed:', type(e).__name__, str(e)[:120])
        if _CLEAN['next'] is not None and time.time() >= _CLEAN['next']:
            _CLEAN['next'] = time.time() + 600      # should it not work out: again in ten minutes
            try:
                if clean_library():
                    _CLEAN['next'] = _CLEAN['seen'] = None
            except GitHubError:
                raise
            except Exception as e:  # noqa: BLE001
                log('clearing out deleted songs failed:', type(e).__name__, str(e)[:120])
        if time.time() - _BOX['cleaned'] > 3600:
            _BOX['cleaned'] = time.time()
            clean_old_status()
            tidy()
        LIBRARY.update(ok=True, message='Connected.', at=time.time())
        return pace()
    except GitHubError as e:
        LIBRARY.update(ok=False, message=e.message, at=time.time())
        _BOX['etag'] = None
        return max(e.wait, 30)
    except Exception as e:  # noqa: BLE001 - the mailbox must never stop the helper
        log('library check failed:', type(e).__name__)
        LIBRARY.update(ok=False, message='Something went wrong while checking the library. It will try again.', at=time.time())
        _BOX['etag'] = None
        return 60


# ------------------------------------------------------------------ notifications to the phones
#
# The phones cannot be told anything by the game's page itself (it is only a page, with no server), so this
# PC does it. A phone that allows notifications leaves its address for them in the library, under
# push/subs/<player>/. This PC keeps its own key pair for signing what it sends: the private half never
# leaves this PC, the public half is put in the library (push/key.json) so the phones know whom to accept.
# What is sent: "you were invited to a 1v1" and "the other player is ready". Only things that happen while
# this helper is running are sent: what happened while it was off is not sent later.

PUSH_SITE = 'https://extr3me-cobra.github.io'     # who is sending, as the phone makers ask
DUEL_NAME = re.compile(r'([a-z0-9-]{1,24})\.([a-z0-9-]{1,24})\.([a-z0-9]{6,24})')
PARTY_NAME = re.compile(r'([a-z0-9-]{1,24})\.([a-z0-9-]{1,24})(?:\.([a-z0-9-]{1,24}))?\.([a-z0-9]{6,24})')      # a 1v1v1: the host, and one or two players
FULL_NAME = re.compile(r'([a-z0-9-]{1,24})\.([a-z0-9-]{1,24})\.json')
FULL_AGAIN = 590                    # seconds before a player is told again that the same person found their inbox full
PLAYER = re.compile(r'[a-z0-9-]{1,24}')
_PUSH_KEYS = {}
PHONES_MOST = 5                      # phones told per player
INVITES_A_MINUTE = 6                # invite notifications one player gets in a minute, whoever sends them
READY_AGAIN = 30                    # seconds before the same player's ready-up is announced again
_PUSH = {'state': None, 'subs': {}, 'sub_docs': {}, 'subs_tree': None, 'duels_tree': None, 'key_ok': False, 'said': {}}


def push_keys():
    """This PC's key pair for notifications, made the first time: (where the private key is kept, the public
    key as the phones need it). None when what is needed for notifications is not installed."""
    try:
        import base64
        from cryptography.hazmat.primitives import serialization
        from py_vapid import Vapid01
    except Exception:  # noqa: BLE001 - an older install without it: everything else still works
        return None
    path = home() / 'push-key.pem'
    if _PUSH_KEYS.get('path') == str(path) and path.exists():
        return _PUSH_KEYS['path'], _PUSH_KEYS['public']
    v = None
    if path.exists():
        try:
            v = Vapid01.from_file(str(path))
        except Exception as e:  # noqa: BLE001 - a damaged key file: a new pair is made, and the phones sign up again by themselves
            log('the notification key could not be read, making a new one:', type(e).__name__)
    if v is None:
        v = Vapid01()
        v.generate_keys()
        v.save_key(str(path))
    raw = v.public_key.public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
    _PUSH_KEYS.update(path=str(path), public=base64.urlsafe_b64encode(raw).rstrip(b'=').decode('ascii'))
    return _PUSH_KEYS['path'], _PUSH_KEYS['public']


def gh_dir(folder: str):
    """A folder of the library as ({file: sha}, {folder: sha}). Both empty when there is no such folder."""
    status, _, doc = gh('GET', gh_path(folder) + '?ref=' + BRANCH)
    if status == 404 or not isinstance(doc, list):
        return {}, {}
    rows = [e for e in doc if isinstance(e, dict)]
    return ({str(e.get('name')): str(e.get('sha')) for e in rows if e.get('type') == 'file'},
            {str(e.get('name')): str(e.get('sha')) for e in rows if e.get('type') == 'dir'})


PUSH_HOSTS = ('fcm.googleapis.com', 'updates.push.services.mozilla.com', 'web.push.apple.com')
PUSH_ENDINGS = ('.push.apple.com', '.notify.windows.com', '.push.services.mozilla.com')


def push_address_ok(endpoint) -> bool:
    """A phone's address for notifications is only ever one of the phone makers' own services. Anything else
    in the library (it could be made to point at this PC or the home network) is never sent to."""
    try:
        u = urllib.parse.urlsplit(str(endpoint))
        host = (u.hostname or '').lower()
        return (u.scheme == 'https' and u.port in (None, 443) and not u.username and not u.password
                and (host in PUSH_HOSTS or host.endswith(PUSH_ENDINGS)))
    except ValueError:
        return False


def deliver(sub: dict, payload: dict, key_file: str) -> int:
    """Hands one notification to the phone maker's service for one phone. Returns its answer (201 is "taken")."""
    import requests
    from pywebpush import WebPushException, webpush
    session = requests.Session()
    session.max_redirects = 0                   # the service answers itself: it is never followed anywhere else
    try:
        r = webpush(sub, json.dumps(payload), vapid_private_key=key_file, vapid_claims={'sub': PUSH_SITE},
                    ttl=120, headers={'Urgency': 'high'}, timeout=15, requests_session=session)
        return int(getattr(r, 'status_code', 201) or 201)
    except WebPushException as e:
        return int(getattr(getattr(e, 'response', None), 'status_code', 0) or 0)
    except requests.RequestException:
        return 0
    finally:
        session.close()


def push_to(who: str, title: str, body: str, tag: str, only: str | None = None) -> int:
    """Tells every phone of a player ([only]: just that one). Never raises. Returns how many phones took it."""
    keys = push_keys()
    if not keys:
        return 0
    sent, there = 0, None
    for name, sub in list(_PUSH['subs'].get(who, {}).items()):
        if only is not None and name != only:
            continue
        if own_popup(sub):
            if there is None:
                there = in_game(who)
            if there:                           # they have the game open: it shows its own popup
                _PUSH.setdefault('seen', {})[(who, name, tag)] = {'say': (title, body), 'at': there, 'look': time.time() + 20}
                log('notification for', who, 'not sent: they are in the game')
                continue
        if _PUSH.setdefault('busy', {}).get((who, name), (None, 0))[1] > time.time():     # in the middle of a song: it is told afterwards
            _PUSH.setdefault('held', {})[(who, name, tag)] = (title, body)
            log('notification for', who, 'waits until their song is over')
            continue
        try:
            code = deliver(sub, {'title': title, 'body': body, 'tag': tag, 'open': tag if tag.startswith('money-') else '1v1'}, keys[0])
        except Exception as e:  # noqa: BLE001
            log('a notification could not be sent:', type(e).__name__)
            continue
        if 200 <= code < 300:
            sent += 1
        elif code in (404, 410):                # that phone no longer takes notifications: forget its address
            _PUSH['subs'][who].pop(name, None)
            try:
                gh_delete(f'push/subs/{who}/{name}', None, 'Cobra Keys: a phone stopped taking notifications')
            except GitHubError:
                pass
        else:
            log('a notification was turned away:', code)
    log('notification for', who, '-', title, '- phones told:', sent)
    return sent


HERE_FRESH = 160           # seconds: a phone with the game on screen renews its mark every two minutes


def own_popup(sub) -> bool:
    """An iPhone puts every notification on the screen, even over the open game. Other phones keep it to themselves then (see sw.js),
    and only use it to look at once, so they are still told."""
    host = urllib.parse.urlsplit(str(sub.get('endpoint'))).hostname or ''
    return host.endswith('push.apple.com')


def in_game(who: str):
    """The mark a player's phone keeps while the game is on its screen, the branch online/<player> (see hereBeat in the web app).
    Gives its name while it is fresh, '' when they are not in the game, or it cannot be told. A phone on the hub needs no mark: 'hub'."""
    if HUB and HUB.online(who):
        return 'hub'
    try:
        status, headers, doc = gh('GET', '/git/matching-refs/heads/online/' + who)
        for ref in doc if status == 200 and isinstance(doc, list) else []:
            if ref.get('ref') != 'refs/heads/online/' + who:
                continue
            sha = str(ref['object']['sha'])
            _, headers, note = gh('GET', '/git/commits/' + sha)
            stamp = lambda text: datetime.datetime.strptime(text, '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=datetime.timezone.utc).timestamp()
            try:
                now = email.utils.parsedate_to_datetime(headers.get('date') or headers.get('Date')).timestamp()
            except (TypeError, ValueError, AttributeError):
                now = time.time()
            return sha if now - stamp(note['committer']['date']) < HERE_FRESH else ''
    except Exception as e:  # noqa: BLE001 - when in doubt the phone is told
        log('could not see who is in the game:', type(e).__name__)
    return ''


def send_missed():
    """A phone that is closed the hard way leaves its mark behind for a while. So whoever was taken to be in the game is looked at
    again: a mark renewed or taken away since means they were there, and one that just grew old means they were not, and are told now."""
    seen = _PUSH.setdefault('seen', {})
    for key in [k for k, v in seen.items() if v['look'] <= time.time()]:
        who, name, tag = key
        v = seen[key]
        if v['at'] == 'hub':                    # on the hub a phone says something every few seconds
            seen.pop(key)
            if not HUB or not HUB.heard_since(who, v['look'] - 20):
                _PUSH.setdefault('held', {})[key] = v['say']
            continue
        status, _, doc = gh('GET', '/git/matching-refs/heads/online/' + who)
        mark = next((str(r['object']['sha']) for r in doc if r.get('ref') == 'refs/heads/online/' + who), None) if status == 200 and isinstance(doc, list) else None
        if mark != v['at']:                     # renewed, or left the usual way
            seen.pop(key)
        elif in_game(who):
            v['look'] = time.time() + 20
        else:
            seen.pop(key)
            _PUSH.setdefault('held', {})[key] = v['say']


SONG_MOST = 20 * 60        # no song keeps a phone quiet for longer than this


def read_busy():
    """Which phones are in the middle of a song (push/busy/<player>/<phone>.json: {"for": ms left, "at": when it was said})."""
    old, now = _PUSH.setdefault('busy', {}), {}
    for who in gh_dir('push/busy')[1]:
        if not PLAYER.fullmatch(who):
            continue
        for name, sha in gh_dir('push/busy/' + who)[0].items():
            was = old.get((who, name))
            if was and was[0] == sha:
                now[(who, name)] = was
                continue
            doc = gh_read(f'push/busy/{who}/{name}')[0]
            left = doc.get('for') if isinstance(doc, dict) else 0
            said = doc.get('at') if isinstance(doc, dict) else 0
            left = min(SONG_MOST, left / 1000) if isinstance(left, (int, float)) and left > 0 else 0
            if not isinstance(said, (int, float)) or said / 1000 + left < time.time() - 120:
                left = 0                        # from an earlier day (two minutes: clocks differ a little)
            now[(who, name)] = (sha, time.time() + left if left else 0)
    _PUSH['busy'] = now


def send_held():
    """Notifications that waited for a song to end go out now, unless the 1v1 they are about is gone."""
    held = _PUSH.setdefault('held', {})
    for key in list(held):
        who, name, tag = key
        if _PUSH.setdefault('busy', {}).get((who, name), (None, 0))[1] > time.time():
            continue
        title, body = held.pop(key)
        about = tag[len('duel-'):] if tag.startswith('duel-') else None
        state = _PUSH['state'] or {}
        if about is None or 'duels/' + about in state or 'parties/' + about in state:
            push_to(who, title, body, tag, only=name)


def shown_name(who: str, viewer: str, was) -> str:
    """The name [viewer] sees player [who] by, by what Cobra set last in the game's settings (mod/names.json), as nameFor in the web
    app has it. [was]: the name that came with the invite, for when nothing is set. Phones may have written that one before a change."""
    mod = _PUSH.get('names')
    if isinstance(mod, dict):
        if who == 'cobra':
            seen = mod.get('seen') if isinstance(mod.get('seen'), dict) else {}
            return 'Cobra' if viewer == 'cobra' or seen.get(viewer) == 'Cobra' else 'Theron'
        names = mod.get('names') if isinstance(mod.get('names'), dict) else {}
        if isinstance(names.get(who), str) and names[who].strip():
            return names[who].strip()[:24]
    return str(was or who)[:24]


def read_names(tree):
    """Keeps the names Cobra set at hand. [tree]: the mark of the library's mod folder, None when there is none."""
    if tree == _PUSH.get('names_tree'):
        return
    doc = gh_read('mod/names.json')[0] if tree else None
    _PUSH.update(names=doc if isinstance(doc, dict) else None, names_tree=tree)


def check_push(top: list):
    """Looks at the 1v1s in the library and tells the phones what is new. [top] is the library's top folder."""
    keys = push_keys()
    if not keys:
        return
    folders = {str(e.get('name')): str(e.get('sha')) for e in top if isinstance(e, dict) and e.get('type') == 'dir'}
    if not _PUSH['key_ok']:                     # the phones read this PC's public key from the library
        doc, sha = gh_read('push/key.json')
        if not isinstance(doc, dict) or doc.get('key') != keys[1]:
            gh_write('push/key.json', json.dumps({'key': keys[1]}).encode(), 'Cobra Keys: notification key', replace=True, sha=sha)
        # Tells the phones that this helper sends an iPhone nothing while its game is open (see in_game): they need not say when a song is going.
        if gh_read('push/here.json')[0] is None:
            gh_write('push/here.json', b'{"here": 1}', 'Cobra Keys: the helper knows who is in the game')
        _PUSH['key_ok'] = True
    # Which phones take notifications.
    if 'push' in folders and folders['push'] != _PUSH['subs_tree']:
        subs, docs = {}, {}
        for who in gh_dir('push/subs')[1]:
            if not PLAYER.fullmatch(who):
                continue
            for name, sha in gh_dir('push/subs/' + who)[0].items():
                doc = _PUSH['sub_docs'].get(sha) or gh_read(f'push/subs/{who}/{name}')[0]
                if len(subs.get(who, {})) >= PHONES_MOST:
                    break
                if isinstance(doc, dict) and push_address_ok(doc.get('endpoint')) and isinstance(doc.get('keys'), dict):
                    docs[sha] = doc
                    subs.setdefault(who, {})[name] = {'endpoint': doc['endpoint'], 'keys': {'p256dh': str(doc['keys'].get('p256dh', '')), 'auth': str(doc['keys'].get('auth', ''))}}
        read_busy()
        _PUSH.update(subs=subs, sub_docs=docs, subs_tree=folders['push'])
    read_names(folders.get('mod'))
    check_challenges(folders)
    check_asks(folders.get('asks'))
    # The 1v1s. The first look after starting only notes what is there: nothing from before is announced.
    first = _PUSH['state'] is None
    trees = (folders.get('duels'), folders.get('parties'))
    if not first and trees == _PUSH['duels_tree']:
        return
    old, new = _PUSH['state'] or {}, {}
    clean = True
    found = [(kind, name, tree) for kind in ('duels', 'parties') if kind in folders for name, tree in gh_dir(kind)[1].items()]
    for kind, name, tree in found:
        m = (DUEL_NAME if kind == 'duels' else PARTY_NAME).fullmatch(name)
        if not m:
            continue
        key = kind + '/' + name
        was = old.get(key)
        if was and was['tree'] == tree:
            new[key] = was
            continue
        try:
            now = push_duel(kind, name, [who for who in m.groups()[:-1] if who], tree, was, first)
        except GitHubError:
            clean = False                       # GitHub got in the way: this 1v1 is looked at again next round
            if was:
                new[key] = was
            continue
        except Exception as e:  # noqa: BLE001 - one odd 1v1 in the library never stops the others
            log('a 1v1 could not be read:', type(e).__name__)
            now = {'tree': tree, 'files': {}, 'invite': {}, 'ready': {}}
        if now:
            new[key] = now
    cut = time.time() - 600
    for key in [k for k, at in _PUSH['said'].items() if at < cut]:
        del _PUSH['said'][key]
    _PUSH['invited'] = {who: [t for t in times if t > time.time() - 60] for who, times in _PUSH.get('invited', {}).items()}
    _PUSH.update(state=new, duels_tree=trees if clean else None)
    if not clean:
        _BOX['etag'] = None                     # looked at again on the next round, changed or not


ASK_NAME = re.compile(r'([a-z0-9-]{1,24})\.json')


def check_asks(tree):
    """Players who ask for the money they won (asks/<player>.json: {"dollars", "at"}): Cobra is told, once for each time they ask. What was
    told is kept in a file on this PC, so that a request made while it was off still arrives, and none arrives twice."""
    if tree == _PUSH.get('asks_tree'):
        return
    book = home() / 'asked.json'
    try:
        told = json.loads(book.read_text(encoding='utf-8'))
        told = told if isinstance(told, dict) else {}
    except (OSError, ValueError):
        told = {}
    whole = True
    for name in gh_dir('asks')[0] if tree else {}:
        m = ASK_NAME.fullmatch(name)
        if not m or m.group(1) == 'cobra':
            continue
        try:
            doc = gh_read('asks/' + name)[0]
        except GitHubError:
            whole = False                       # looked at again on the next round
            continue
        at, dollars = (doc.get('at'), doc.get('dollars')) if isinstance(doc, dict) else (None, None)
        if not all(isinstance(v, (int, float)) and not isinstance(v, bool) and 0 < v < 1e15 for v in (at, dollars)) or dollars > 100000:
            continue
        who = m.group(1)
        if told.get(who) == at or at < (time.time() - 3 * 86400) * 1000:
            continue
        told[who] = at                          # remembered before it is sent, so it is never sent twice
        book.write_text(json.dumps(told), encoding='utf-8')
        push_to('cobra', f"{shown_name(who, 'cobra', who.capitalize())} wants their money",
                '$' + (f'{dollars:,.0f}' if dollars == int(dollars) else f'{dollars:,.2f}') + ' won from bounties', 'money-' + who)
    _PUSH['asks_tree'] = tree if whole else '?'
    if not whole:
        _BOX['etag'] = None


def check_challenges(folders: dict):
    """Player Challenges (challenges/<from>.<to>.<id>/challenge.json): the player who got a new one is told, once."""
    tree = folders.get('challenges')
    known = _PUSH.get('chals')                  # None: the first look after starting, which only notes what is there
    if known is not None and tree == _PUSH.get('chals_tree'):
        return
    now, whole = set(), True
    dirs = gh_dir('challenges')[1] if tree else {}
    for name in dirs:
        m = DUEL_NAME.fullmatch(name)
        if not m:
            continue
        if known is None or name in known:
            now.add(name)
            continue
        try:
            doc = gh_read(f'challenges/{name}/challenge.json')[0]
        except GitHubError:
            whole = False                       # looked at again on the next round
            continue
        if not isinstance(doc, dict):
            whole = False                       # its run is there, the challenge itself is on its way
            continue
        now.add(name)
        known.add(name)                         # remembered before it is sent, so it is never sent twice
        frm, to = m.group(1), m.group(2)
        times = _PUSH.setdefault('invited', {}).setdefault(to, [])
        if len([t for t in times if t > time.time() - 60]) >= INVITES_A_MINUTE:
            continue
        times.append(time.time())
        push_to(to, f"{shown_name(frm, to, doc.get('fromName'))} challenged you", '', 'challenge-' + name)
    whole = check_full(dirs.get('full'), known is None) and whole
    _PUSH.update(chals=now, chals_tree=tree if whole else '?')
    if not whole:
        _BOX['etag'] = None


def check_full(tree, first: bool) -> bool:
    """Challenges that found their player's inbox full (challenges/full/<from>.<to>.json): that player is told who tried. False: look again."""
    if tree == _PUSH.get('full_tree'):
        return True
    old = _PUSH.get('full') or {}
    files = gh_dir('challenges/full')[0] if tree else {}
    whole = True
    for name, sha in files.items():
        m = FULL_NAME.fullmatch(name)
        if first or not m or old.get(name) == sha:
            continue
        frm, to = m.group(1), m.group(2)
        if time.time() - _PUSH['said'].get(('full', name), 0) < FULL_AGAIN:
            continue
        try:
            doc = gh_read('challenges/full/' + name)[0]
        except GitHubError:
            files[name] = old.get(name)         # looked at again on the next round
            whole = False
            continue
        doc = doc if isinstance(doc, dict) else {}
        _PUSH['said'][('full', name)] = time.time()
        push_to(to, 'Your challenge inbox is full',
                f"{shown_name(frm, to, doc.get('fromName'))} tried to challenge you", 'full-' + frm)
    _PUSH.update(full=files, full_tree=tree if whole else '?')
    return whole


def push_duel(kind: str, name: str, seats: list, tree: str, was, first: bool):
    """Looks at one 1v1 ([kind] 'duels') or 1v1v1 ('parties') that changed and tells the phones. [seats]: who sent it, then who is invited.
    Returns what is now known of it (None: not a match yet)."""
    path = kind + '/' + name
    files = gh_dir(path)[0]
    if 'invite.json' not in files:
        return None
    now = {'tree': tree, 'files': files, 'invite': (was or {}).get('invite'), 'ready': dict((was or {}).get('ready', {}))}
    if not isinstance(now['invite'], dict):
        doc = gh_read(path + '/invite.json')[0]
        now['invite'] = doc if isinstance(doc, dict) else {}
    inv = now['invite']
    frm, tos = seats[0], seats[1:]
    mode = {'battle': 'Battle ', 'climb': 'Speed Climb '}.get(str(inv.get('mode')), '') + ('Free-For-All' if kind == 'parties' else '1v1')

    def called(who, viewer):                    # in a 1v1v1 each player has their own names for the others
        if kind == 'parties':
            names = inv.get('names') if isinstance(inv.get('names'), dict) else {}
            own = names.get(viewer) if isinstance(names.get(viewer), dict) else {}
            return shown_name(who, viewer, own.get(who))
        return shown_name(who, viewer, inv.get('fromName' if who == frm else 'toName'))

    became = []
    for who in seats:
        sha = files.get(who + '.json')
        if sha == (was or {}).get('files', {}).get(who + '.json'):
            continue
        doc = gh_read(f'{path}/{who}.json')[0] if sha else None
        ready = bool(isinstance(doc, dict) and doc.get('ready'))
        if ready and not now['ready'].get(who):
            became.append(who)
        now['ready'][who] = ready
    if first:
        return now
    if _PUSH['state'] is not None:
        _PUSH['state'][path] = now              # remembered before anything is sent, so nothing is ever sent twice
    if not was:
        for to in tos:
            times = _PUSH.setdefault('invited', {}).setdefault(to, [])
            if len([t for t in times if t > time.time() - 60]) < INVITES_A_MINUTE:
                times.append(time.time())
                push_to(to, f'{called(frm, to)} invited you to a {mode}', '', 'duel-' + name)
    for who in became:
        others = [o for o in seats if o != who and not now['ready'].get(o)]
        if not others or time.time() - _PUSH['said'].get((name, who), 0) < READY_AGAIN:
            continue                            # they are all there already, or it was said a moment ago
        _PUSH['said'][(name, who)] = time.time()
        for other in others:
            push_to(other, f'{called(who, other)} is ready for your {mode}', '', 'duel-' + name)
    return now


# Players without a phone. Twice a day, at times that differ from day to day, each of them has the game open for an hour:
# their mark is kept in the library just as a phone keeps its own (see hereBeat in the web app). They never join a match,
# and are never there while both players of REGULAR_SHY are: they leave when the second one comes, and come back once that has been over for a while.
REGULARS = ('clyde', 'jason')
REGULAR_FOR = 60 * 60                       # how long a visit lasts
REGULAR_HOURS = (9.5, 23.0)                 # a visit begins between these hours of the PC's own clock
REGULAR_APART = 3 * 3600                    # and the two of a day begin at least this far apart
REGULAR_BEAT = 120                          # as often as a phone renews its mark
REGULAR_SHY = ('cobra', 'puffy')
REGULAR_AFTER = 5 * 60                      # how long after those two were last there together
MARK_GONE = 5 * 60                          # a mark older than this counts as gone, on the phones too


def visits(who: str, day: datetime.date) -> list:
    """When a day's two visits begin. Always the same for the same day, so a restart in between changes nothing."""
    dice = random.Random(f'{who} {day.isoformat()}')
    first, last = (int(h * 3600) for h in REGULAR_HOURS)
    a = dice.randint(first, last - REGULAR_APART)
    b = dice.randint(a + REGULAR_APART, last)
    midnight = datetime.datetime.combine(day, datetime.time())
    return [(midnight + datetime.timedelta(seconds=x)).timestamp() for x in (a, b)]


def visiting(who: str, now: float) -> bool:
    day = datetime.datetime.fromtimestamp(now).date()
    return any(at <= now < at + REGULAR_FOR for at in visits(who, day))


def regular_mark(who: str):
    """Puts up a player's mark, or renews it."""
    _, _, tree = gh('POST', '/git/trees', {'tree': [{'path': 'online', 'mode': '100644', 'type': 'blob', 'content': '.'}]})
    status, _, note = gh('POST', '/git/commits', {'message': 'online', 'tree': tree['sha'], 'parents': []})
    if status != 201:
        return False
    status, _, _ = gh('PATCH', '/git/refs/heads/online/' + who, {'sha': note['sha'], 'force': True})
    if status in (404, 409, 422):
        status, _, _ = gh('POST', '/git/refs', {'ref': 'refs/heads/online/' + who, 'sha': note['sha']})
    return status in (200, 201)


HUB = None                              # the running hub, or None (see "the hub" below)
_REGULARS_WAKE = threading.Event()      # one of REGULAR_SHY came or went on the hub: looked at now


def both_there(seen: dict, now: float) -> bool:
    """Whether everyone of REGULAR_SHY has the game open: on the hub, or by a mark at GitHub (a phone on the hub may keep none). [seen] keeps what GitHub said, so asking again costs nothing while nothing changes.
    Raises when it cannot be told."""
    away = [who for who in REGULAR_SHY if not (HUB and HUB.has(who))]
    if not away:
        return True
    status, headers, doc = gh('GET', '/git/matching-refs/heads/online/', etag=seen.get('etag'))
    if status == 200 and isinstance(doc, list):
        seen['etag'] = headers.get('etag') or headers.get('ETag')
        seen['marks'] = {str(r.get('ref'))[len('refs/heads/online/'):]: str(r['object']['sha']) for r in doc}
    elif status != 304:
        raise GitHubError('The online marks could not be read.')
    for who in away:
        sha = seen['marks'].get(who)
        if not sha:
            return False
        dates = seen.setdefault('dates', {})
        if sha not in dates:
            _, _, note = gh('GET', '/git/commits/' + sha)
            made = datetime.datetime.strptime(note['committer']['date'], '%Y-%m-%dT%H:%M:%SZ')
            if len(dates) > 200:
                dates.clear()
            dates[sha] = made.replace(tzinfo=datetime.timezone.utc).timestamp()
        if now - dates[sha] >= MARK_GONE:
            return False
    return True


def regulars_step(on: dict, seen: dict, now: float):
    """[on]: player -> when their mark was last renewed. A mark a stopped helper left behind goes out by itself after five minutes."""
    due = [who for who in REGULARS if visiting(who, now)]
    if due and both_there(seen, now):
        seen['both'] = now
    if now - max(seen.get('both', 0), HUB.both_at if HUB else 0) < REGULAR_AFTER:
        due = []
    try:
        for who in REGULARS:
            if who in due:
                if now - on.get(who, 0) >= REGULAR_BEAT - 5:
                    on[who] = now               # an attempt counts, so trouble does not make it ask again and again
                    regular_mark(who)
            elif who in on:
                gh('DELETE', '/git/refs/heads/online/' + who)
                on.pop(who)
    finally:
        if HUB:                                 # phones on the hub do not look at the marks
            HUB.guests = {who: at for who, at in on.items() if who in due}
            HUB.soon(HUB.tell_who)


def regulars():
    on, seen = {}, {}
    while True:
        try:
            if library_config()[1] and (_LEFT['share'] >= 0.2 or time.time() >= _LEFT['reset']):
                regulars_step(on, seen, time.time())
        except Exception as e:  # noqa: BLE001 - tried again in a moment
            log('online marks:', type(e).__name__)
        _REGULARS_WAKE.wait(5)
        _REGULARS_WAKE.clear()


def mailbox():
    """Looks in the library every few seconds, for as long as the helper runs."""
    while True:
        wait = check_mailbox()
        _WAKE.wait(wait)
        _WAKE.clear()


# ------------------------------------------------------------------ the hub
#
# Phones with the game open can keep a line to this PC, so they hear at once what they would otherwise have to
# keep asking GitHub for: "you were invited", "someone is ready", "something in the library changed", and who is
# online. Nothing else goes through it, and none of it is taken at its word: a message only makes a phone look in
# the library, which stays the one place where an invite is. Without the hub everything works as it always did.
#
# It listens on this PC alone, on a port of its own. The owner opens it to the internet with Tailscale Funnel:
#     tailscale funnel --bg --https=8443 http://127.0.0.1:47717          (open)
#     tailscale funnel --https=8443 off                                  (close)
# This program never runs either: it only asks "tailscale funnel status", and puts the address in the library
# (push/hub.json) while the way is open. Anyone on the internet can then knock, so whoever does not prove within
# seconds that they have the game's key is sent away. The key itself is never sent: the hub gives a number used
# once, and the phone answers with an HMAC made from it and the key. Keys and internet addresses are never logged.
# Everyone has the same key, so the hub knows that a player is one of the group, and takes their word for which one.

HUB_ON = True               # False: no hub at all. The web app has the same switch
HUB_PORT = int(os.environ.get('COBRA_HUB_PORT') or 47717)
HUB_FUNNEL = 8443           # the port Funnel is asked for. 443 may be in use by something else on this PC, and is left alone
HUB_FILE = 'push/hub.json'
HUB_ORIGINS = [PUSH_SITE]
HUB_MESSAGE = 512           # bytes: the longest a message may be
HUB_PHONES = 60             # phones at once, all together
HUB_SAME = 5                # and for one player
HUB_KNOCKING = 20           # connections that have not logged in yet, all together
HUB_KNOCKING_ONE = 4        # and from one address
HUB_TRIES = 20              # logins from one address in a minute that came to nothing, before it is sent away unheard
HUB_LOGIN = 6               # seconds to log in
HUB_IDLE = 40               # seconds without a word (a phone says something every eight)
HUB_BURST, HUB_RATE = 30, 2     # messages one phone may send at once, and a second after that
HUB_ALL_BURST, HUB_ALL_RATE = 200, 40     # the same for everyone together
HUB_LOOK = 5                # seconds between looks at the online marks of phones that are not on the hub


class Bucket:
    """Allows so many at once and so many a second after that."""

    def __init__(self, burst: float, rate: float):
        self.most, self.rate, self.left, self.at = burst, rate, burst, time.monotonic()

    def take(self) -> bool:
        now = time.monotonic()
        self.left, self.at = min(self.most, self.left + (now - self.at) * self.rate), now
        if self.left < 1:
            return False
        self.left -= 1
        return True


def hub_proof(key: str, side: str, first: str, second: str, who: str) -> str:
    """What shows that one has the key, without showing the key. [side]: 'phone' or 'hub', so neither can be sent the other's back."""
    return hmac.new(key.encode(), f'cobra-hub-1|{side}|{first}|{second}|{who}'.encode(), hashlib.sha256).hexdigest()


def hub_message(text):
    """A message from a phone as a dict when it is exactly one of the known kinds, else None."""
    if not isinstance(text, str) or len(text) > HUB_MESSAGE:
        return None
    try:
        doc = json.loads(text)
    except (ValueError, RecursionError):
        return None
    if not isinstance(doc, dict):
        return None
    word = lambda k, shape: isinstance(doc.get(k), str) and re.fullmatch(shape, doc[k])
    mark = type(doc.get('m')) is int and doc['m'] in (0, 1)
    kind, keys = doc.get('t'), set(doc)
    if kind == 'login':
        good = keys == {'t', 'who', 'c', 'mac', 'm'} and word('who', PLAYER) and word('c', r'[0-9a-f]{32}') and word('mac', r'[0-9a-f]{64}') and mark
    elif kind == 'ping':
        good = keys == {'t', 'm'} and mark
    elif kind == 'news' and doc.get('k') == 'lib':
        good = keys == {'t', 'k'}
    elif kind == 'news' and doc.get('k') in ('invite', 'ready'):
        good = keys == {'t', 'k', 'd'} and bool(hub_seats(doc['d']))
    else:
        good = False
    return doc if good else None


def hub_seats(folder) -> list:
    """The players of a match, from the name of its folder in the library."""
    kind, _, name = folder.partition('/') if isinstance(folder, str) else ('', '', '')
    shape = {'duels': DUEL_NAME, 'parties': PARTY_NAME}.get(kind)
    m = shape.fullmatch(name) if shape else None
    return [who for who in m.groups()[:-1] if who] if m else []


class Hub:
    """The listener. Everything about its phones happens in its own thread; the rest of the program talks to it through
    changed(), online() and heard_since()."""

    def __init__(self, port: int = 0):
        self.port, self.loop, self.up, self.stop = port, None, False, None
        self.phones = {}            # connection -> {'who', 'm': it keeps a mark at GitHub as well, 'bucket'}
        self.knocking = {}          # connection -> the address it came from, unreadable
        self.tries, self.salt = {}, secrets.token_bytes(16)
        self.all = Bucket(HUB_ALL_BURST, HUB_ALL_RATE)
        self.heard, self.left = {}, {}      # player -> when they last said something, and when they left
        self.marks, self.marks_at = {}, 0   # player -> when their mark at GitHub was made, and when that was last looked at
        self.guests, self.both_at = {}, 0   # REGULARS who are there -> when that was last renewed; and when REGULAR_SHY were last there together
        self.refused = self.woke = 0
        self.said = None

    # -- asked by the rest of the program
    def online(self, who: str) -> bool:
        """Whether a phone of this player has the game open, and said something in the last seconds."""
        return any(p['who'] == who for p in list(self.phones.values())) and time.time() - self.heard.get(who, 0) < 20

    def has(self, who: str) -> bool:
        return any(p['who'] == who for p in list(self.phones.values()))

    def heard_since(self, who: str, when: float) -> bool:
        return self.heard.get(who, 0) > when

    def changed(self):
        """Something in the library changed: every phone is told."""
        self.soon(lambda: self.tell(list(self.phones), {'t': 'news', 'k': 'lib'}))

    def soon(self, what):
        try:
            if self.up:
                self.loop.call_soon_threadsafe(what)
        except RuntimeError:            # it stopped this moment
            pass

    # -- in its own thread
    def tell(self, phones, doc):
        from websockets.asyncio.server import broadcast
        if phones:
            broadcast(phones, json.dumps(doc, separators=(',', ':')))

    def fresh(self) -> bool:
        """Whether this PC would notice a change in the library within seconds. Only then may phones look less often themselves."""
        return bool(LIBRARY['ok']) and time.time() - (LIBRARY['at'] or 0) < 15

    def far(self):
        """Players with the game open whose phone is not on the hub, by their marks at GitHub. None: it is not known just now."""
        if time.time() - self.marks_at > 30:
            return None
        own = {}
        for p in self.phones.values():
            own[p['who']] = own.get(p['who'], 0) or p['m']
        return sorted(who for who, at in list(self.marks.items())
                      if who not in REGULARS and self.by_mark(who) and not own.get(who))       # (those need nobody's mark)

    def by_mark(self, who: str) -> bool:
        at = self.marks.get(who, 0)
        return time.time() - at < MARK_GONE and at > self.left.get(who, 0)

    def who_message(self) -> dict:
        now = time.time()
        if all(self.has(who) or self.by_mark(who) for who in REGULAR_SHY):
            self.both_at = now                  # the same message that says the second one came takes the others off
        there = {who for who, at in list(self.guests.items()) if now - at < MARK_GONE and now - self.both_at >= REGULAR_AFTER}
        return {'t': 'on', 'who': sorted({p['who'] for p in self.phones.values()} | there), 'far': self.far()}

    def tell_who(self):
        """Tells the phones who is online, when that changed."""
        doc = self.who_message()
        if doc != self.said:
            self.said = doc
            self.tell(list(self.phones), doc)

    def source(self, request) -> str:
        """Where a connection comes from, only to tell a flood from the rest. Kept in memory, and unreadable."""
        import ipaddress
        text = ','.join(request.headers.get_all('X-Forwarded-For')).split(',')[-1].strip()       # Funnel fills this in
        try:
            ip = ipaddress.ip_address(text)
            text = str(ipaddress.ip_network((ip, 64), strict=False)) if ip.version == 6 else str(ip)
        except ValueError:
            text = 'here'
        return hmac.new(self.salt, text.encode(), hashlib.sha256).hexdigest()[:16]

    def knock(self, ws, request):
        """Before a connection is even made: is there room, and does it come from a page of the game?"""
        if request.path != '/':
            return ws.respond(404, '')
        if request.headers.get_all('Origin') not in [[o] for o in HUB_ORIGINS]:
            return ws.respond(403, '')
        src, now = self.source(request), time.monotonic()
        for key in [k for k, times in self.tries.items() if not times or times[-1] < now - 60]:
            del self.tries[key]
        for other in [w for w, (_, at) in self.knocking.items() if w.state.name == 'CLOSED' or at < now - 2 * HUB_LOGIN - 2]:
            del self.knocking[other]            # broke off before it got as far as logging in
        times = self.tries[src] = [t for t in self.tries.get(src, []) if t > now - 60]
        if len(times) >= HUB_TRIES:
            return ws.respond(429, '')
        waiting = [where for where, _ in self.knocking.values()]
        if len(self.phones) + len(waiting) >= HUB_PHONES + HUB_KNOCKING or len(waiting) >= HUB_KNOCKING or waiting.count(src) >= HUB_KNOCKING_ONE or len(self.tries) > 2000:
            return ws.respond(503, '')
        times.append(now)                   # taken back when the login is good
        self.knocking[ws] = (src, now)
        return None

    async def login(self, ws):
        """The player's name when they have the key. Only one try for each connection, and its number is never used again."""
        first = secrets.token_hex(16)
        await ws.send(json.dumps({'t': 'hello', 'v': 1, 'n': first}))
        doc = hub_message(await ws.recv())
        key = library_config()[1]
        if not doc or doc['t'] != 'login' or not key:
            return None
        if not hmac.compare_digest(doc['mac'], hub_proof(key, 'phone', first, doc['c'], doc['who'])):
            return None
        times = self.tries.get(self.knocking.get(ws, ('',))[0])
        if times:
            times.pop()
        await ws.send(json.dumps({'t': 'ok', 'mac': hub_proof(key, 'hub', doc['c'], first, doc['who']), 'fresh': self.fresh()}))
        return doc

    async def phone(self, ws):
        import asyncio
        try:
            try:
                doc = await asyncio.wait_for(self.login(ws), HUB_LOGIN)
            finally:
                self.knocking.pop(ws, None)
            if not doc:
                self.refused += 1
                return await ws.close(4003, 'no')
            who = doc['who']
            if len(self.phones) >= HUB_PHONES:
                return await ws.close(4009, 'full')
            same = [w for w, p in self.phones.items() if p['who'] == who]
            if len(same) >= HUB_SAME:
                return await ws.close(4009, 'full')
            me = self.phones[ws] = {'who': who, 'm': doc['m'], 'bucket': Bucket(HUB_BURST, HUB_RATE)}
            self.heard[who] = time.time()
            self.tell([ws], self.who_message())
            self.tell_who()
            if who in REGULAR_SHY:
                _REGULARS_WAKE.set()
            while True:
                text = await asyncio.wait_for(ws.recv(), HUB_IDLE)
                doc = hub_message(text)
                if not doc or doc['t'] == 'login':
                    return await ws.close(1008, 'not understood')
                if not me['bucket'].take():
                    return await ws.close(1008, 'too much')
                self.heard[who] = time.time()
                if not self.all.take():
                    continue
                if doc['t'] == 'ping':
                    me['m'] = doc['m']
                    self.tell([ws], {'t': 'pong', 'fresh': self.fresh()})
                    continue
                if doc['k'] != 'lib':
                    seats = hub_seats(doc['d'])
                    if who not in seats:
                        return await ws.close(1008, 'not understood')
                    self.tell([w for w, p in self.phones.items() if w is not ws and p['who'] in seats], doc)
                self.wake()
        except (asyncio.TimeoutError, TimeoutError):
            await ws.close(1008, 'too slow')
        except Exception as e:  # noqa: BLE001 - the line broke, or one odd phone: never the others' trouble
            if type(e).__name__ == 'ConnectionClosedOK' and ws in self.phones:
                self.heard[self.phones[ws]['who']] = time.time()       # left the usual way
        finally:
            gone = self.phones.pop(ws, None)
            if gone:
                self.left[gone['who']] = time.time()
                for known in (self.left, self.heard):
                    for old in sorted(known, key=known.get)[:-200]:
                        del known[old]
                self.tell_who()

    def wake(self):
        """This PC looks in the library now, so notifications go out at once. Not while GitHub asked it to wait."""
        if LIBRARY['ok'] and time.monotonic() - self.woke > 0.3:
            self.woke = time.monotonic()
            _WAKE.set()

    async def serve(self):
        import asyncio
        import logging
        from websockets.asyncio.server import serve
        quiet = logging.getLogger('cobra-hub')      # the library would write down addresses
        quiet.addHandler(logging.NullHandler())
        quiet.propagate = False
        quiet.setLevel(logging.CRITICAL + 1)
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        if os.name == 'nt' and hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        else:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(('127.0.0.1', self.port))         # this PC alone
        except OSError:
            sock.close()
            raise
        self.port, self.loop, self.stop = sock.getsockname()[1], asyncio.get_running_loop(), asyncio.Event()
        async with serve(self.phone, sock=sock, process_request=self.knock, origins=HUB_ORIGINS, max_size=HUB_MESSAGE, max_queue=8,
                         compression=None, open_timeout=HUB_LOGIN, ping_interval=None, close_timeout=2, server_header=None, logger=quiet):
            self.up = True
            try:
                while not self.stop.is_set():
                    try:
                        await asyncio.wait_for(self.stop.wait(), 2)
                    except (asyncio.TimeoutError, TimeoutError):
                        self.tell_who()             # marks grow old by themselves
            finally:
                self.up = False

    def run(self):
        """Keeps the hub going for as long as the helper runs."""
        import asyncio
        while True:
            try:
                asyncio.run(self.serve())
                return
            except Exception as e:  # noqa: BLE001 - the helper goes on without it
                log('the hub could not run:', type(e).__name__)
            self.phones.clear()
            self.knocking.clear()
            time.sleep(30)

    def look_marks(self, know: dict):
        """Who has the game open without being on the hub: phones with an older version, or that cannot reach it. Costs nothing while nothing changes."""
        status, headers, doc = gh('GET', '/git/matching-refs/heads/online/', etag=know.get('etag'))
        if status == 200 and isinstance(doc, list):
            marks, dates = {}, {}
            for ref in doc[:60]:
                name, sha = str(ref.get('ref'))[len('refs/heads/online/'):], str((ref.get('object') or {}).get('sha'))
                if not PLAYER.fullmatch(name) or not re.fullmatch(r'[0-9a-f]{40,64}', sha):
                    continue
                at = know.get('dates', {}).get(sha)
                if at is None:
                    if any(p['who'] == name and p['m'] for p in list(self.phones.values())):
                        at = time.time()        # its own phone is on the hub and says it keeps this mark: no need to ask
                    else:
                        _, head, note = gh('GET', '/git/commits/' + sha)
                        at = mark_date(note, head)
                marks[name] = dates[sha] = at
            know.update(etag=headers.get('etag'), dates=dates)
            self.marks = marks
        if status in (200, 304):
            self.marks_at = time.time()
        self.soon(self.tell_who)

    def watch_marks(self):
        know = {}
        while True:
            wait = HUB_LOOK
            try:
                if self.phones:
                    self.look_marks(know)
            except GitHubError as e:
                know.clear()
                wait = max(e.wait, 30)
            except Exception as e:  # noqa: BLE001
                know.clear()
                log('the online marks could not be read:', type(e).__name__)
                wait = 30
            time.sleep(wait)


HUB_STATE = {'words': 'Off.', 'open': False}


def mark_date(note, headers) -> float:
    """When a mark was made, by this PC's clock."""
    made = datetime.datetime.strptime(note['committer']['date'], '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=datetime.timezone.utc).timestamp()
    try:
        return made + time.time() - email.utils.parsedate_to_datetime(headers.get('date') or headers.get('Date')).timestamp()
    except (TypeError, ValueError, AttributeError):
        return made


def tailscale_exe():
    """The tailscale program, or None."""
    at = shutil.which('tailscale')
    if not at and os.name == 'nt':
        at = os.path.join(os.environ.get('ProgramFiles') or r'C:\Program Files', 'Tailscale', 'tailscale.exe')
    return at if at and os.path.isfile(at) else None


HUB_HOST = re.compile(r'[a-z0-9-]{1,63}(?:\.[a-z0-9-]{1,63}){1,4}\.ts\.net')


def hub_target(url, port: int) -> bool:
    return re.fullmatch(r'(?:http://)?(?:127\.0\.0\.1|localhost):' + str(port) + '/?', str(url)) is not None


def funnel_json(doc, port: int) -> str:
    """The name this PC has on the internet when Funnel brings port 8443 to the hub, else ''. From "tailscale funnel status --json"."""
    if not isinstance(doc, dict):
        return ''
    more = doc.get('Foreground')
    for part in [doc, *(more.values() if isinstance(more, dict) else [])]:
        web, allowed = (part.get('Web') or {}, part.get('AllowFunnel') or {}) if isinstance(part, dict) else ({}, {})
        for at, site in web.items():
            host, _, on = str(at).lower().rpartition(':')
            root = ((site or {}).get('Handlers') or {}).get('/') or {}
            if on == str(HUB_FUNNEL) and allowed.get(at) is True and HUB_HOST.fullmatch(host) and hub_target(root.get('Proxy'), port):
                return host
    return ''


def funnel_text(text: str, port: int) -> str:
    """The same from the words of "tailscale funnel status", for a version without --json."""
    host = ''
    for line in str(text).splitlines():
        m = re.match(r'\s*https://([^\s/:]+)(?::(\d+))?/?\s*\((.*)\)', line)
        if m:
            host = m.group(1).lower() if m.group(2) == str(HUB_FUNNEL) and m.group(3).strip().lower() == 'funnel on' and HUB_HOST.fullmatch(m.group(1).lower()) else ''
            continue
        m = re.match(r'\s*\|--\s+/\s+proxy\s+(\S+)', line)
        if m and host and hub_target(m.group(1), port):
            return host
    return ''


def ask_funnel(port: int):
    """Only asks Tailscale how things stand; nothing here changes anything. The name, '' when the way is closed, None when it cannot be told."""
    exe = tailscale_exe()
    if not exe:
        return ''
    for more in (['--json'], []):
        try:
            r = subprocess.run([exe, 'funnel', 'status', *more], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=15,
                               stdin=subprocess.DEVNULL, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        except (OSError, subprocess.SubprocessError):
            return None
        if r.returncode:
            continue
        if not more:
            return funnel_text(r.stdout, port)
        try:
            return funnel_json(json.loads(r.stdout or '{}'), port)
        except ValueError:
            continue
    return None


def publish_hub(host: str):
    """Puts the hub's address in the private library, or takes it away when there is none."""
    doc, sha = gh_read(HUB_FILE)
    if host:
        want = {'v': 1, 'host': host, 'port': HUB_FUNNEL}
        if doc != want:
            gh_write(HUB_FILE, json.dumps(want).encode(), 'Cobra Keys: the hub is open', replace=True, sha=sha)
    elif sha:
        gh_delete(HUB_FILE, sha, 'Cobra Keys: the hub is closed')


def keep_hub():
    """Starts the hub, and keeps its address in the library right."""
    global HUB
    why = '' if HUB_ON else 'Switched off.'
    if not why:
        try:
            import websockets.asyncio.server  # noqa: F401
        except Exception:  # noqa: BLE001 - not installed, or too old
            why = 'Not installed. Run the installer again to get it.'
    if not why:
        HUB = Hub(HUB_PORT)
        threading.Thread(target=HUB.run, daemon=True).start()
        threading.Thread(target=HUB.watch_marks, daemon=True).start()
        time.sleep(2)
    known, unsure = None, 0             # what the library says now: not known yet
    while True:
        host = ''
        if not why and HUB.up:
            host = ask_funnel(HUB.port)
            unsure = unsure + 1 if host is None else 0
            if host is None:            # Tailscale did not answer: a moment's trouble does not send the phones away
                host = known if known and unsure < 4 else ''
        HUB_STATE.update(open=bool(host), words=why or ('It could not start: its port is in use.' if not HUB.up else 'Open for phones.' if host
                                                        else 'Running, but not open to the internet, so phones use GitHub as before.'))
        if host != known and library_config()[1]:
            try:
                publish_hub(host)
                if known is not None or host:
                    log('the hub is', 'open for phones' if host else 'closed')
                known = host
            except GitHubError:
                pass                    # tried again on the next round
            except Exception as e:  # noqa: BLE001
                log('the hub address could not be saved:', type(e).__name__)
        time.sleep(30)


def hub_line() -> str:
    """How the hub stands, for the status page."""
    if HUB is None or not HUB.up or not HUB_STATE['open']:
        return HUB_STATE['words']
    n = len(HUB.phones)
    return f"{HUB_STATE['words']} {n} phone{'' if n == 1 else 's'} connected." + (
        ' Turned away because their key is not the one of this PC: ' + str(HUB.refused) + '.' if HUB.refused else '')


# ------------------------------------------------------------------ talking to the phone

PAGE = """<!doctype html><meta charset=utf-8><title>Cobra Keys Forge</title>
<style>body{font:16px system-ui;background:#0a0f0c;color:#e6f0ea;max-width:640px;margin:40px auto;padding:0 20px}
h1{color:#2ee66b}
.card{background:#121a15;border-radius:14px;padding:14px 18px;margin:10px 0}small{color:#9db5a8}
.good{color:#2ee66b}.bad{color:#f5a547}
input,button{font:inherit;border-radius:8px;border:1px solid #2a3a31;background:#0a0f0c;color:#e6f0ea;padding:6px 10px}</style>
<h1>Cobra Keys Forge</h1><p>This PC finds your songs, splits them into instruments and sends them to the game.</p>%NOTE%
<div class=card><small>This PC: %NAME% &middot; Splitting runs on %DEVICE%</small></div>
<div class=card><small>Song library for the web game (GitHub: %REPO%)</small><br>%LIBRARY%
<form method=post action=/library-token style="margin-top:10px"><input type=password name=token size=28 autocomplete=off
placeholder="Paste a GitHub token here"> <button>Save</button></form>
<small>The token lets this PC put songs in your private library. Make one on GitHub: Settings &gt; Developer settings &gt;
Fine-grained tokens, for that one repository only, with the permission "Contents: Read and write".
Saving an empty box forgets the token.</small></div>
<div class=card><small>Hub for phones</small><br>%HUB%</div>%JOBS%
<p><small>Leave this program running. The game works from anywhere.</small></p>
<script>setInterval(function(){var a=document.activeElement;if(!a||a.tagName!='INPUT')location.reload()},3000)</script>"""


def library_line() -> str:
    """What the status page says about the library. Of the token, only its last four letters are shown."""
    _, token = library_config()
    if not token:
        return '<b class=bad>Not connected: no token yet.</b> Songs asked for from the web game wait until one is pasted below.'
    tail = f'<small>Token ending in {esc(token[-4:])} &middot; last checked {time.strftime("%H:%M:%S", time.localtime(LIBRARY["at"]))}</small>'
    trouble = _BOX['trouble']
    if LIBRARY['ok'] and trouble and time.time() - trouble[1] < 1800:
        return f'<b class=bad>Connected, but a song could not be saved: {esc(trouble[0])}</b><br>{tail}'
    if LIBRARY['ok']:
        return f'<b class=good>Connected.</b> {tail}'
    if LIBRARY['ok'] is None:
        return f'<b>Checking...</b> <small>Token ending in {esc(token[-4:])}</small>'
    return f'<b class=bad>Not working: {esc(LIBRARY["message"])}</b><br>{tail}'


MAX_JSON = 64 * 1024        # far more than any request to /jobs needs
LOOPBACK = ('127.0.0.1', '::1', 'localhost')


WRONG, WRONG_LOCK = {}, threading.Lock()      # wrong codes given, by address: (how many, locked until)


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    server_version = 'CobraKeysForge/' + str(VERSION)
    timeout = 60                    # a connection that says nothing does not hold a thread for ever

    def log_message(self, *args):
        pass

    def send_json(self, doc, status=200):
        body = json.dumps(doc).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def code_ok(self) -> bool:
        """Whether the phone gave the right code. Ten wrong codes from one address and it waits five minutes,
        so the code cannot be found by trying them all."""
        who, given = self.client_address[0], self.headers.get('X-Cobra-Code', '')
        with WRONG_LOCK:
            count, until = WRONG.get(who, (0, 0.0))
            if until > time.time():
                return False
            if secrets.compare_digest(given, config()['code']):
                WRONG.pop(who, None)
                return True
            if given:
                count += 1
                WRONG[who] = (0, time.time() + 300) if count >= 10 else (count, 0.0)
                if len(WRONG) > 500:
                    WRONG.clear()
            return False

    def allowed(self) -> bool:
        if self.code_ok():
            return True
        self.send_json({'error': 'wrong code'}, 401)
        return False

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == '/':
            host = (self.headers.get('Host') or '').lower()
            host = host[1:host.index(']')] if host.startswith('[') and ']' in host else host.rsplit(':', 1)[0]
            if self.client_address[0] not in ('127.0.0.1', '::1') or host not in LOOPBACK or self.headers.get('X-Forwarded-For'):
                return self.send_json({'error': 'open this page on the PC itself'}, 403)      # the page can change the token
            rows = ''.join(
                f'<div class=card><b>{esc(j.title)}</b> <small>{esc(j.artist)}</small><br>{esc(j.message)}'
                f'{"" if j.progress is None else f" ({int(j.progress * 100)}%)"}</div>'
                for j in sorted(JOBS.values(), key=lambda j: -j.started)[:12])
            note = (urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get('note') or [''])[0][:200]
            html = (PAGE.replace('%NAME%', esc(socket.gethostname()))
                    .replace('%DEVICE%', esc(device_guess()))
                    .replace('%NOTE%', f'<div class=card><b class=bad>{esc(note)}</b></div>' if note else '')
                    .replace('%REPO%', esc(library_config()[0])).replace('%LIBRARY%', library_line()).replace('%HUB%', esc(hub_line()))
                    .replace('%JOBS%', rows or '<div class=card><small>No songs asked for yet.</small></div>'))
            body = html.encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if path == '/hello':
            # Answers without the code, so the phone can tell "found the PC, wrong code" from "no PC".
            ok = self.code_ok()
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

    def on_this_pc(self) -> bool:
        """True only for the status page itself, open in a browser on this PC. Checked several ways because
        it guards the library token: the sender is this PC, the address asked for is this PC's own, and the
        request does not come from some other web site through the owner's browser."""
        if self.client_address[0] not in LOOPBACK or self.headers.get('X-Forwarded-For'):
            return False
        host = (self.headers.get('Host') or '').lower()
        host = host[1:host.index(']')] if host.startswith('[') and ']' in host else host.rsplit(':', 1)[0]
        if host not in LOOPBACK:
            return False
        origin = self.headers.get('Origin')
        if origin:
            try:
                if (urllib.parse.urlparse(origin).hostname or '').lower() not in LOOPBACK:
                    return False
            except ValueError:
                return False
        return self.headers.get('Sec-Fetch-Site', 'same-origin') in ('same-origin', 'none')

    def save_token(self):
        """The Save button of the status page. The token is kept and never shown or sent back."""
        if not self.on_this_pc():
            self.close_connection = True
            return self.send_json({'error': 'open this page on the PC itself'}, 403)
        try:
            length = int(self.headers.get('Content-Length') or 0)
        except ValueError:
            length = -1
        if length < 0 or length > 4096:
            self.close_connection = True
            return self.send_json({'error': 'bad size'}, 400)
        form = urllib.parse.parse_qs(self.rfile.read(length).decode('utf-8', 'replace'))
        problem = set_library_token((form.get('token') or [''])[0])
        self.send_response(303)
        self.send_header('Location', '/?note=' + urllib.parse.quote(problem) if problem else '/')
        self.send_header('Content-Length', '0')
        self.end_headers()

    def do_POST(self):
        url = urllib.parse.urlparse(self.path)
        if url.path == '/library-token':
            return self.save_token()
        if url.path == '/show':
            # The Start menu shortcut, when the helper is already running: bring the window up.
            if not self.on_this_pc():
                self.close_connection = True
                return self.send_json({'error': 'open this page on the PC itself'}, 403)
            if self.headers.get('Content-Length') not in (None, '0'):
                self.close_connection = True      # nothing is expected, so nothing is read
            SHOW.set()
            return self.send_json({'ok': True})
        if not self.allowed():
            return
        try:
            length = int(self.headers.get('Content-Length') or 0)
        except ValueError:
            length = -1
        if length < 0:
            self.close_connection = True
            return self.send_json({'error': 'bad size'}, 400)
        if url.path == '/jobs':
            if length > MAX_JSON:
                self.close_connection = True
                return self.send_json({'error': 'bad request'}, 400)
            try:
                doc = json.loads(self.rfile.read(length).decode('utf-8'))
                # "format": "m4a" hands the song back as AAC in an .m4a file (iPhones cannot play Opus).
                # It is kept apart from the plain copy, which stays as it was downloaded.
                m4a = doc.get('format') == 'm4a'
                end = '-m4a' if m4a else ''
                if doc.get('link'):
                    # A shared Spotify or YouTube link: one job per song, always .m4a.
                    try:
                        jobs, skipped = jobs_for_link(doc['link'], doc.get('split') is not False)
                    except LinkError as e:
                        return self.send_json({'error': e.message}, e.status)
                    return self.send_json({'jobs': [j.public() for j in jobs], 'skipped': skipped})
                if doc.get('url'):
                    video = youtube_id(str(doc['url'])[:500])
                    if not video:
                        return self.send_json({'error': 'That is not a link to a YouTube video.'}, 400)
                    return self.send_json(add_job(Job('ytv-' + re.sub(r'\W', '_', video) + end, 'YouTube song', '', 0,
                                                      split=doc.get('split') is not False, video=video, m4a=m4a,
                                                      source='youtube:' + video)).public())
                title, artist = str(doc['title'])[:200], str(doc.get('artist') or '')[:200]
                seconds = float(doc.get('seconds') or 0)
                split = doc.get('split') is not False
            except (ValueError, KeyError, TypeError, AttributeError):
                return self.send_json({'error': 'bad request'}, 400)
            key = re.sub(r'\W', '', str(doc.get('key') or ''))[:40] or \
                hashlib.sha1(f'{title}|{artist}'.encode('utf-8')).hexdigest()[:20]
            return self.send_json(add_job(Job('yt-' + key + end, title, artist, seconds, split=split, m4a=m4a)).public())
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
            try:
                with open(path, 'wb') as f:
                    while left > 0:
                        chunk = self.rfile.read(min(left, 256 * 1024))
                        if not chunk:
                            break
                        f.write(chunk)
                        digest.update(chunk)
                        left -= len(chunk)
            except OSError:                     # the phone went away half way, or the disk is full
                left = left or 1
            if left:
                path.unlink(missing_ok=True)
                self.close_connection = True
                return self.send_json({'error': 'upload cut short'}, 400)
            job = Job('up-' + digest.hexdigest()[:20], title, '', 0, upload=path)
            got = add_job(job)
            if got is not job:                  # the same file is already being worked on: this copy is not needed
                path.unlink(missing_ok=True)
            return self.send_json(got.public())
        self.send_json({'error': 'not found'}, 404)


def esc(text) -> str:
    return (str(text).replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
            .replace('"', '&quot;').replace("'", '&#39;'))


def device_guess() -> str:
    if SPLITTER.model is not None:
        return SPLITTER.device_name
    try:
        import torch
        return torch.cuda.get_device_name(0) if torch.cuda.is_available() and not os.environ.get('COBRA_FORGE_CPU') \
            else 'the processor'
    except Exception:  # noqa: BLE001
        return 'the processor'


# ------------------------------------------------------------------ the icon by the clock, and the window
#
# On Windows the helper is its own little program: an icon among the "hidden icons" next to the clock,
# and a small window that shows what the status page shows. Nothing here is loaded until it is needed,
# so the tests, --selftest and a PC without these parts run as they always did; such a PC simply keeps
# the status page in the browser.

SHOW = threading.Event()          # someone asked to see the window (the icon, the Start menu, POST /show)
RESTART = threading.Event()       # "Restart helper" was chosen
BG, CARD, GREEN, YELLOW, ORANGE, PALE, WHITE = '#0a0f0c', '#121a15', '#2ee66b', '#f5d547', '#f5a547', '#9db5a8', '#e6f0ea'


def helper_state() -> dict:
    """How things stand, for the icon: {'library': 'ok' | 'off' | 'checking' | 'none', 'working': how many songs,
    'kind': 'ok' | 'busy' | 'off', 'words': a few words for the tooltip}."""
    working = sum(1 for j in list(JOBS.values()) if j.state in ('waiting', 'working'))
    _, token = library_config()
    library = 'none' if not token else 'ok' if LIBRARY['ok'] else 'checking' if LIBRARY['ok'] is None else 'off'
    off = library in ('none', 'off')
    if working:
        words = f'working on {working} song{"" if working == 1 else "s"}' + (', library not connected' if off else '')
    else:
        words = 'library not connected' if off else 'checking the library' if library == 'checking' else 'connected'
    return {'library': library, 'working': working, 'kind': 'off' if off else 'busy' if working else 'ok',
            'words': 'Cobra Keys helper: ' + words}


def library_words():
    """The library's state in plain words for the window, and whether that is good news (None: neither)."""
    repo, token = library_config()
    if not token:
        return 'Not connected: no token yet. Paste one below.', False
    tail = f'  (token ending in {token[-4:]})'
    trouble = _BOX['trouble']
    if LIBRARY['ok'] and trouble and time.time() - trouble[1] < 1800:
        return 'Connected, but a song could not be saved: ' + trouble[0] + tail, False
    if LIBRARY['ok']:
        return 'Connected.' + tail, True
    if LIBRARY['ok'] is None:
        return 'Checking...' + tail, None
    return 'Not working: ' + str(LIBRARY['message']) + tail, False


def job_lines(limit: int = 12) -> str:
    """The latest songs and how far along each is, one or two lines per song."""
    lines = []
    for j in sorted(list(JOBS.values()), key=lambda j: -j.started)[:limit]:
        pct = '' if j.progress is None or j.state != 'working' else f' ({int(j.progress * 100)}%)'
        lines.append(f'{j.title}{"  -  " + j.artist if j.artist else ""}\n    {j.message}{pct}')
    return '\n'.join(lines) or 'No songs asked for yet.'


def make_icon(kind: str = 'ok', size: int = 64):
    """The icon, drawn here: a snake in a ring. Green when all is well, orange when the library is not
    connected, with a yellow dot while songs are being fetched."""
    from PIL import Image, ImageDraw
    img = Image.new('RGBA', (64, 64), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    colour = ORANGE if kind == 'off' else GREEN
    d.ellipse((2, 2, 61, 61), fill=BG, outline=colour, width=3)
    d.arc((19, 13, 45, 34), 90, 360, fill=colour, width=7)        # the top bend of the S
    d.arc((19, 28, 45, 49), 270, 180, fill=colour, width=7)       # the bottom bend
    d.ellipse((39, 17, 50, 28), fill=colour)                       # its head
    d.ellipse((44, 20, 47, 23), fill=BG)                           # and eye
    if kind == 'busy':
        d.ellipse((40, 40, 62, 62), fill=YELLOW, outline=BG, width=3)
    return img if size == 64 else img.resize((size, size))


def wants_gui() -> bool:
    """The icon and window are for Windows. COBRA_FORGE_GUI=1 tries them elsewhere; COBRA_FORGE_NO_GUI=1 never."""
    if os.environ.get('COBRA_FORGE_NO_GUI'):
        return False
    return os.name == 'nt' or bool(os.environ.get('COBRA_FORGE_GUI'))


def find_tcl():
    """Python inside its own folder (as the installer sets it up) does not always find the files its
    windows need. They are next to the real Python: point at them."""
    try:
        for base in (os.path.join(sys.base_prefix, 'tcl'), os.path.join(sys.base_prefix, 'lib')):
            if not os.path.isdir(base):
                continue
            for name in sorted(os.listdir(base)):
                folder = os.path.join(base, name)
                if re.match(r'tcl\d', name) and os.path.isfile(os.path.join(folder, 'init.tcl')):
                    os.environ.setdefault('TCL_LIBRARY', folder)
                if re.match(r'tk\d', name) and os.path.isfile(os.path.join(folder, 'tk.tcl')):
                    os.environ.setdefault('TK_LIBRARY', folder)
    except OSError:
        pass


class Window:
    """The helper's window. Everything here runs on the main thread; other threads only raise SHOW or RESTART."""

    def __init__(self, tk, has_tray: bool):
        self.tk, self.has_tray, self.device, self.last_jobs = tk, has_tray, '', None
        root = self.root = tk.Tk()
        root.withdraw()                               # hidden until someone asks to see it
        root.title('Cobra Keys helper')
        root.configure(bg=BG)
        root.geometry('470x600')
        root.minsize(400, 460)
        root.protocol('WM_DELETE_WINDOW', self.hide)  # the X only hides it
        try:
            self.picture = tk.PhotoImage(data=self.icon_png())
            root.iconphoto(True, self.picture)
        except Exception:  # noqa: BLE001 - the window is fine without its own little picture
            pass
        font, small = ('Segoe UI', 10), ('Segoe UI', 9)

        def label(parent, text='', fg=WHITE, f=font, **more):
            w = tk.Label(parent, text=text, fg=fg, bg=parent['bg'], font=f, justify='left', anchor='w', **more)
            w.pack(fill='x')
            return w

        def card():
            frame = tk.Frame(root, bg=CARD, padx=14, pady=10)
            frame.pack(fill='x', padx=14, pady=6)
            return frame

        head = tk.Frame(root, bg=BG, padx=14)
        head.pack(fill='x', pady=(12, 0))
        label(head, 'Cobra Keys helper', GREEN, ('Segoe UI', 16, 'bold'))
        label(head, 'This PC finds your songs and sends them to the game.', PALE, small)

        c = card()
        self.where = label(c, '', PALE, small)

        c = card()
        self.repo = label(c, 'Song library for the web game', PALE, small, wraplength=410)
        self.library = label(c, '', WHITE, ('Segoe UI', 10, 'bold'), wraplength=410)
        row = tk.Frame(c, bg=CARD)
        row.pack(fill='x', pady=(8, 2))
        self.token = tk.Entry(row, show='*', bg=BG, fg=WHITE, insertbackground=WHITE, relief='flat', font=font,
                              highlightthickness=1, highlightbackground='#2a3a31', highlightcolor=GREEN)
        self.token.pack(side='left', fill='x', expand=True, ipady=4)
        self.token.bind('<Return>', lambda event: self.save())
        tk.Button(row, text='Save', command=self.save, bg=GREEN, fg=BG, activebackground=GREEN, activeforeground=BG,
                  relief='flat', font=('Segoe UI', 10, 'bold'), padx=14, cursor='hand2').pack(side='left', padx=(8, 0))
        self.note = label(c, '', YELLOW, small, wraplength=410)
        label(c, 'Paste a GitHub token here and press Save. It lets this PC put songs in your private library. '
                 'Make one on GitHub: Settings > Developer settings > Fine-grained tokens, for that one repository '
                 'only, with the permission "Contents: Read and write".', PALE, small, wraplength=410)

        c = card()
        c.pack_configure(fill='both', expand=True)
        label(c, 'Songs', PALE, small)
        self.jobs = tk.Text(c, bg=CARD, fg=WHITE, font=font, relief='flat', height=6, wrap='word',
                            highlightthickness=0, borderwidth=0, cursor='arrow')
        self.jobs.pack(fill='both', expand=True)
        self.jobs.configure(state='disabled')

        foot = tk.Frame(root, bg=BG, padx=14)
        foot.pack(fill='x', pady=(0, 10))
        label(foot, 'Closing this window only hides it. The helper keeps running: its icon is next to the clock '
                    '(click the small arrow there to see hidden icons).' if has_tray else
                    'Closing this window only tucks it away. The helper keeps running.', PALE, small, wraplength=430)
        threading.Thread(target=self.find_device, daemon=True).start()
        self.refresh()

    @staticmethod
    def icon_png() -> bytes:
        import base64
        import io
        out = io.BytesIO()
        make_icon('ok').save(out, 'PNG')
        return base64.b64encode(out.getvalue())

    def find_device(self):
        self.device = device_guess()                  # can take a few seconds the first time: not on the main thread

    def refresh(self):
        """Fills in the window from how things stand now."""
        where = f'This PC: {socket.gethostname()}'
        self.where.configure(text=where + (f'  -  splitting runs on {self.device}' if self.device else ''))
        self.repo.configure(text=f'Song library for the web game (GitHub: {library_config()[0]})\nHub for phones: {hub_line()}')
        words, good = library_words()
        self.library.configure(text=words, fg=GREEN if good else WHITE if good is None else ORANGE)
        text = job_lines()
        if text != self.last_jobs:                    # only touched when it changed, so it does not flicker
            self.last_jobs = text
            self.jobs.configure(state='normal')
            self.jobs.delete('1.0', 'end')
            self.jobs.insert('1.0', text)
            self.jobs.configure(state='disabled')

    def save(self):
        """The Save button: the same as the status page's. The token is never shown again."""
        token = self.token.get().strip()
        self.token.delete(0, 'end')
        if not token:
            self.note.configure(text='Paste the token into the box first.')
            return
        problem = set_library_token(token)
        self.note.configure(text=problem or 'Saved. Checking it with GitHub...')
        self.refresh()

    def show(self):
        root = self.root
        root.deiconify()
        root.lift()
        try:
            root.attributes('-topmost', True)         # in front of whatever is open, just for a moment
            root.after(300, lambda: root.attributes('-topmost', False))
            root.focus_force()
        except Exception:  # noqa: BLE001
            pass

    def hide(self):
        if self.has_tray:
            self.root.withdraw()
        else:
            self.root.iconify()                       # no icon by the clock to bring it back: keep it on the taskbar


def make_tray():
    """The icon by the clock, or None when this PC cannot have one. Its menu only raises flags; the main
    thread does the work."""
    import pystray
    menu = pystray.Menu(
        pystray.MenuItem('Open Cobra Keys helper', lambda icon, item: SHOW.set(), default=True),
        pystray.MenuItem('Restart helper', lambda icon, item: RESTART.set()))
    icon = pystray.Icon('cobra-keys-forge', make_icon('ok'), 'Cobra Keys helper', menu)
    icon.run_detached()
    return icon


def restart_helper(tray=None):
    """Starts a fresh copy of the helper and ends this one."""
    log('restarting')
    if tray is not None:
        # Take the icon away first, or it would linger until the mouse passes over it. Done on the side
        # and given two seconds at most: the restart must go ahead whatever the icon does.
        def remove():
            try:
                tray.visible = False
                tray.stop()
            except Exception:  # noqa: BLE001
                pass
        side = threading.Thread(target=remove, daemon=True)
        side.start()
        side.join(2)
    flags = getattr(subprocess, 'DETACHED_PROCESS', 0) | getattr(subprocess, 'CREATE_NEW_PROCESS_GROUP', 0)
    try:
        subprocess.Popen([sys.executable, os.path.abspath(__file__), '--after-restart'], creationflags=flags,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, close_fds=True)
    except Exception as e:  # noqa: BLE001 - then at least keep this one running
        log('could not restart:', e)
        return
    os._exit(0)


def foreground():
    """What the main thread does for as long as the helper runs: the icon and the window where there can
    be any, and otherwise only wait (the status page in the browser is then the helper's face)."""
    window = tray = None
    if wants_gui():
        try:
            tray = make_tray()
        except Exception as e:  # noqa: BLE001 - no pystray or Pillow, or no desktop to put an icon on
            log('no icon by the clock:', type(e).__name__, str(e)[:120])
        try:
            find_tcl()
            import tkinter
            window = Window(tkinter, tray is not None)
        except Exception as e:  # noqa: BLE001 - no tkinter, or no desktop
            log('no window, the status page is used instead:', type(e).__name__, str(e)[:120])
    shown = {'kind': None, 'words': None, 'at': 0.0}

    def tick():
        """A few times a second: act on what was asked for, and keep the icon and window up to date."""
        if RESTART.is_set():
            RESTART.clear()
            restart_helper(tray)
        if SHOW.is_set():
            SHOW.clear()
            if window is not None:
                window.show()
            else:
                import webbrowser
                webbrowser.open(f'http://localhost:{PORT}')
        if time.time() - shown['at'] < 1.5:
            return
        shown['at'] = time.time()
        if window is not None:
            window.refresh()
        if tray is not None:
            state = helper_state()
            if state['kind'] != shown['kind']:
                tray.icon = make_icon(state['kind'])
            if state['words'] != shown['words']:
                tray.title = state['words']
            shown['kind'], shown['words'] = state['kind'], state['words']

    def safely():
        try:
            tick()
        except Exception as e:  # noqa: BLE001 - one bad moment must not end the helper
            log('window trouble:', type(e).__name__, str(e)[:200])

    if window is not None:
        def again():
            safely()
            window.root.after(300, again)
        try:
            again()
            window.root.mainloop()
            return                                    # the window was destroyed: nothing more to do here
        except Exception as e:  # noqa: BLE001 - the window broke: carry on without it
            log('the window stopped:', type(e).__name__, str(e)[:200])
            window = None
    while True:
        safely()
        time.sleep(0.3)


def gui_check() -> int:
    """Tried by the installer: can this PC show the window and draw the icon? Prints what it finds."""
    ok = True
    try:
        assert make_icon('busy').size == (64, 64)
        import pystray  # noqa: F401
        print('icon by the clock: ok')
    except Exception as e:  # noqa: BLE001
        ok = False
        print('icon by the clock: not available -', type(e).__name__, str(e)[:200])
    try:
        find_tcl()
        import tkinter
        window = Window(tkinter, True)
        window.show()
        window.root.update()
        window.save()
        window.hide()
        window.root.update()
        window.root.destroy()
        print('window: ok')
    except Exception as e:  # noqa: BLE001
        ok = False
        print('window: not available -', type(e).__name__, str(e)[:200])
    return 0 if ok else 1


def ask_running_helper_to_show() -> bool:
    """The helper is already running: ask that one to bring its window up. True when it said yes."""
    try:
        req = urllib.request.Request(f'http://127.0.0.1:{PORT}/show', data=b'', method='POST')
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=5) as r:
            return 200 <= r.status < 300
    except Exception:  # noqa: BLE001 - an older helper without a window, or something else on the port
        return False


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
        r = subprocess.run([uv, 'pip', 'install', '--python', sys.executable, '-U', 'yt-dlp[default,curl-cffi]'],
                           capture_output=True, stdin=subprocess.DEVNULL, creationflags=flags, timeout=600)
        log('yt-dlp update:', 'ok' if r.returncode == 0 else r.stderr.decode('utf-8', 'replace')[-200:])
        if r.returncode == 0:                   # a failed update is tried again the next time the helper starts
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
    # Notifications: the key pair can be made and can sign.
    try:
        from py_vapid import Vapid01
        keys = push_keys()
        Vapid01.from_file(keys[0]).sign({'sub': PUSH_SITE, 'aud': 'https://example.com'})
        import pywebpush  # noqa: F401
        log('selftest notifications: ready')
    except Exception as e:  # noqa: BLE001
        log('selftest notifications: NOT ready (everything else works) -', type(e).__name__, str(e)[:120])
    return 0 if ok else 1


class Server(ThreadingHTTPServer):
    """The helper's listener. Only one helper can have the port: a second copy fails to start, which is
    how it knows the helper is already running."""
    daemon_threads = True
    # On Windows "reuse address" means two programs may share a port, which is exactly what must not happen.
    allow_reuse_address = os.name != 'nt'

    def server_bind(self):
        if os.name == 'nt' and hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()


def main():
    # Started without a window (at Windows sign-in) there is nowhere to print to.
    for stream in ('stdout', 'stderr'):
        if getattr(sys, stream) is None:
            setattr(sys, stream, open(os.devnull, 'w'))
    if '--selftest' in sys.argv:
        sys.exit(selftest())
    if '--guicheck' in sys.argv:
        sys.exit(gui_check())
    show = '--open' in sys.argv        # the Start menu shortcut: show the window as well
    server = None
    # Straight after "Restart helper" the old copy may need a moment to let go of the port.
    for _ in range(40 if '--after-restart' in sys.argv else 1):
        try:
            server = Server(('127.0.0.1', PORT), Handler)      # this PC alone
            break
        except OSError:
            time.sleep(0.5)
    if server is None:
        # Already running. Windows starts this program every few minutes to make sure it is; that must
        # pass without a trace. Only the Start menu shortcut asks for something: the window.
        if show and not ask_running_helper_to_show():
            import webbrowser
            webbrowser.open(f'http://localhost:{PORT}')
        sys.exit(0)
    tidy()
    threading.Thread(target=worker, daemon=True).start()
    threading.Thread(target=keep_ytdlp_fresh, daemon=True).start()
    threading.Thread(target=mailbox, daemon=True).start()
    threading.Thread(target=keep_hub, daemon=True).start()
    threading.Thread(target=regulars, daemon=True).start()
    threading.Thread(target=server.serve_forever, daemon=True).start()
    log(f'Cobra Keys Forge is running. Status page: http://localhost:{PORT}')
    if show:
        SHOW.set()
    try:
        foreground()                   # the main thread belongs to the icon and the window
    except KeyboardInterrupt:
        pass


def _quiet(fn):
    try:
        fn()
    except Exception as e:  # noqa: BLE001
        log('could not load the splitter yet:', e)


if __name__ == '__main__':
    main()
