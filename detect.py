"""Works out which of the things a page fetched is the video.

recorder.py watches every response the hidden browser window receives (in every frame, at any depth,
from any address) and hands each one to a Net. This module decides what each response is, without
downloading any video to find out:

  * by its address, its declared type, how it was asked for and how big it is;
  * for a small text answer whose type says nothing useful, by reading its first lines (a playlist says
    what it is in its first line whatever the server calls it).

It also reads the playlists it finds: which qualities, sound tracks and subtitles they list, which
per-quality lists belong to which master list, and whether the video is copy-protected (in which case the
app refuses it; nothing here gets around protection).

Nothing in a report or a log line from here contains a cookie or a token: see describe().
"""
import itertools
import re
import threading
import time
from urllib.parse import urljoin, urlparse

import applog

lg = applog.get('detect')

FILE_EXT = re.compile(r'\.(mp4|m4v|webm|mov|flv|mkv|ogv|avi|wmv|3gp)$', re.I)
PIECE_EXT = re.compile(r'\.(ts|m4s|m4f|cmfv|cmfa|aac|m4a)$', re.I)
PIECE_HINT = re.compile(r'(seg|chunk|frag|part)[-_]?\d|[-_/]\d{3,}\.(ts|mp4|m4v)$|range=|bytes=', re.I)
INIT_HINT = re.compile(r'(^|[/_.\-])init([_.\-]|$)|[_.\-]init\.|/init/|header\.(mp4|m4s)$', re.I)
STATIC_EXT = re.compile(r'\.(js|mjs|css|png|jpe?g|gif|svg|webp|avif|ico|woff2?|ttf|otf|eot|json|html?|xml|txt|wasm|map|php|aspx?)$', re.I)
SUB_EXT = re.compile(r'\.(vtt|srt|ass|ttml|dfxp)$', re.I)
MANIFEST_HINT = re.compile(r'm3u8|mpd|playlist|manifest|master|/hls|/dash|stream|index', re.I)
GENERIC_TYPES = ('', 'text/plain', 'application/octet-stream', 'binary/octet-stream', 'application/binary',
                 'application/x-binary', 'application/force-download', 'application/x-download', 'text/x-unknown')
#: the only request headers ever copied from the window onto a download
REPLAY = ('Referer', 'Origin', 'User-Agent', 'Cookie')
MAX_ENTRIES = 4000
MAX_PROBES = 16


def _ctype(value: str) -> str:
    return (value or '').split(';')[0].strip().lower()


def classify(url: str, ctype: str = '', dest: str = '', ranged: bool = False, length: int | None = None) -> str | None:
    """What one response is, from what is known without reading it:
    'hls', 'dash'  a playlist that lists the video's pieces
    'file'         a whole video file
    'piece'        one piece of a stream (what a blob/MSE player fetches), 'init' its start-up piece
    'sub'          a subtitle file
    'maybe'        a small text or untyped answer that could be a playlist: worth reading its first lines
    None           anything else

    dest is the browser's own note of what asked: 'video' (a <video> tag), 'empty' (a script), 'iframe'...
    """
    low = url.split('#')[0]
    path = low.split('?')[0].lower()
    kind = _ctype(ctype)
    if 'mpegurl' in kind or path.endswith(('.m3u8', '.m3u')):
        return 'hls'
    if 'dash+xml' in kind or path.endswith('.mpd'):
        return 'dash'
    if kind in ('text/vtt', 'application/x-subrip', 'application/ttml+xml') or SUB_EXT.search(path):
        return 'sub'
    if dest in ('image', 'script', 'style', 'font', 'document', 'iframe', 'frame', 'manifest', 'worker', 'track'):
        return None
    media = kind.startswith(('video/', 'audio/')) or kind == 'application/mp4'
    if kind == 'video/mp2t' or PIECE_EXT.search(path):
        return 'init' if INIT_HINT.search(path) else 'piece'
    if media or FILE_EXT.search(path):
        if INIT_HINT.search(path):
            return 'init'
        if PIECE_HINT.search(low):
            return 'piece'
        if kind.startswith('audio/'):
            return 'piece' if dest == 'empty' else None
        if dest == 'empty':
            # fetched by a script, not played by a <video> tag: a piece for a blob/MSE player, unless it is
            # clearly a whole file (large, or asked for from its first byte to its end)
            return 'file' if (length or 0) >= 40_000_000 and not ranged else 'piece'
        return 'file'
    if STATIC_EXT.search(path) and not MANIFEST_HINT.search(path):
        return None
    if kind in GENERIC_TYPES or (kind in ('text/html', 'application/json', 'text/xml', 'application/xml')
                                 and MANIFEST_HINT.search(low)):
        if dest in ('', 'empty') and (length is None or length <= 2_000_000):
            return 'maybe'
    return None


# ---------------------------------------------------------------- reading playlists

_ATTR = re.compile(r'([A-Z0-9\-]+)=("[^"]*"|[^,]*)')
PROTECTED_HLS = re.compile(r'SAMPLE-AES|com\.apple\.streamingkeydelivery|urn:uuid:|com\.widevine|com\.microsoft\.playready|skd://', re.I)


def _attrs(line: str) -> dict:
    return {k: v.strip('"') for k, v in _ATTR.findall(line.split(':', 1)[1] if ':' in line else '')}


def read_playlist(text: str, base: str = '') -> dict | None:
    """What a playlist's text says. None if the text isn't a playlist (an error page, a script...).

    {'kind': 'hls', 'master': bool, 'variants': [{'height', 'bandwidth', 'url'}], 'audio': n, 'subs': n,
     'pieces': n, 'live': bool, 'protected': bool, 'children': {addresses of its per-quality lists},
     'segs': {the first video pieces it lists, without what comes after the '?'}}
    {'kind': 'dash', 'variants': [...], 'audio': n, 'subs': n, 'live': bool, 'protected': bool, 'segs': {...}}
    """
    if not isinstance(text, str):
        return None
    head = text.lstrip('\ufeff \t\r\n')
    if head.startswith('#EXTM3U'):
        out = {'kind': 'hls', 'master': False, 'variants': [], 'audio': 0, 'subs': 0, 'pieces': 0,
               'live': True, 'protected': False, 'children': set(), 'segs': set()}
        want = None
        for raw in head.splitlines():
            line = raw.strip()
            if not line:
                continue
            if line.startswith('#EXT-X-STREAM-INF'):
                a = _attrs(line)
                res = a.get('RESOLUTION', '')
                want = {'height': int(res.split('x')[1]) if re.fullmatch(r'\d+x\d+', res) else None,
                        'bandwidth': int(a['BANDWIDTH']) if a.get('BANDWIDTH', '').isdigit() else None}
                out['master'] = True
            elif line.startswith('#EXT-X-MEDIA:'):
                a = _attrs(line)
                kind = a.get('TYPE', '').upper()
                if kind == 'AUDIO':
                    out['audio'] += 1
                elif kind in ('SUBTITLES', 'CLOSED-CAPTIONS'):
                    out['subs'] += 1
                if a.get('URI'):
                    out['children'].add(urljoin(base, a['URI']))
                out['master'] = True
            elif line.startswith('#EXT-X-I-FRAME-STREAM-INF'):
                a = _attrs(line)
                if a.get('URI'):
                    out['children'].add(urljoin(base, a['URI']))
            elif line.startswith(('#EXT-X-KEY', '#EXT-X-SESSION-KEY')):
                a = _attrs(line)
                # AES-128 is ordinary HLS scrambling whose key the playlist itself hands to every player.
                # SAMPLE-AES and the named key systems are copy protection (DRM).
                if a.get('METHOD', '').upper() not in ('NONE', 'AES-128', '') or PROTECTED_HLS.search(line):
                    out['protected'] = True
            elif line.startswith('#EXTINF'):
                out['pieces'] += 1
            elif line.startswith('#EXT-X-ENDLIST'):
                out['live'] = False
            elif not line.startswith('#') and want is not None:
                want['url'] = urljoin(base, line)
                out['children'].add(want['url'])
                out['variants'].append(want)
                want = None
            elif not line.startswith('#') and len(out['segs']) < 40:
                out['segs'].add(urljoin(base, line).split('?')[0])
        if out['master']:
            out['live'] = False  # (not known from a master list)
        return out
    if re.match(r'(<\?xml[^>]*>\s*)?(<!--.*?-->\s*)*<MPD[\s>]', head, re.S):
        out = {'kind': 'dash', 'variants': [], 'audio': 0, 'subs': 0, 'live': 'type="dynamic"' in head[:2000],
               'protected': False, 'children': set(),
               'segs': {m.group(1) or m.group(2) for m in itertools.islice(re.finditer(
                   r'<BaseURL>\s*([^<\s]+)\s*</BaseURL>|\b(?:media|initialization|sourceURL)="([^"]+)"', head), 40)}}
        # Any ContentProtection other than the bare "this is common encryption" note names a DRM system.
        for m in re.finditer(r'<ContentProtection\b[^>]*>', head):
            out['protected'] = True
        for m in re.finditer(r'<AdaptationSet\b([^>]*)>(.*?)</AdaptationSet>', head, re.S):
            a, body = m.group(1), m.group(2)
            what = (re.search(r'(?:contentType|mimeType)="([^"]+)"', a + body[:3000]) or [None, ''])[1].lower()
            reps = re.findall(r'<Representation\b([^>]*)', body)
            if what.startswith('audio'):
                out['audio'] += max(1, len(reps))
            elif what.startswith(('text', 'application/ttml', 'application/mp4')) and 'stpp' in body or what.startswith('text'):
                out['subs'] += 1
            else:
                for r in reps:
                    h = re.search(r'\bheight="(\d+)"', r) or re.search(r'\bheight="(\d+)"', a)
                    b = re.search(r'\bbandwidth="(\d+)"', r)
                    out['variants'].append({'height': int(h.group(1)) if h else None,
                                            'bandwidth': int(b.group(1)) if b else None})
        return out
    return None


# ---------------------------------------------------------------- everything one window fetched

class Entry:
    __slots__ = ('url', 'kind', 'status', 'method', 'ctype', 'length', 'dest', 'ranged', 'headers', 'at',
                 'came_from', 'info', 'probed', 'why')

    def __init__(self, **kw):
        self.info, self.probed, self.came_from, self.why = None, False, None, ''
        for k, v in kw.items():
            setattr(self, k, v)


def describe(url: str, limit: int = 160) -> str:
    """An address that is safe to show: its site and path, never what comes after the '?'."""
    try:
        p = urlparse(url)
        return f'{p.scheme}://{p.netloc}{p.path}'[:limit] + ('?…' if p.query else '')
    except Exception:
        return '(address)'


SUB_WORDS = {'sub', 'subs', 'subbed', 'subtitled', 'softsub', 'hardsub'}
DUB_WORDS = {'dub', 'dubs', 'dubbed'}


def version_marker(url: str) -> str | None:
    """'sub' or 'dub' when a link's own address names the language version it plays: a whole query value
    (t=sub) or a whole word of a path piece (/sub/, /ep1-dub/). None when it names neither, or both. Words
    inside longer ones (a 'subscription' path) never count. One sign among others, never the only one."""
    try:
        p = urlparse(url)
    except Exception:
        return None
    words = set()
    for piece in p.path.lower().split('/'):
        words.update(w for w in re.split(r'[^a-z0-9]+', piece) if w)
    for part in p.query.lower().split('&'):
        v = part.split('=', 1)[1] if '=' in part else ''
        if v:
            words.add(v)
    sub, dub = bool(words & SUB_WORDS), bool(words & DUB_WORDS)
    return 'sub' if sub and not dub else 'dub' if dub and not sub else None


class Net:
    """What one hidden window fetched while a page was open. add() is called from the browser's thread for
    every response; everything else from the job's thread."""

    def __init__(self, tag: str = ''):
        self.tag = tag
        self.lock = threading.Lock()
        self.piece_urls = set()
        self.entries: dict[str, Entry] = {}
        self.redirects: dict[str, str] = {}     # address -> where it sent the browser
        self.pieces: dict[str, int] = {}        # site -> pieces of a stream fetched from it
        self.inits = 0
        self.subs: list[str] = []
        self.sub_headers: dict[str, dict] = {}  # what the player sent for each subtitle file (Referer...)
        self.frames: dict[str, dict] = {}       # filled by recorder.py from what each frame reports
        self.total = 0
        self.last_media = 0.0                   # when a playlist, file or piece was last seen
        self.probes = 0
        self.protected: str | None = None       # why the video counts as copy-protected, once known
        self.tried: dict[str, str] = {}         # address -> how the download attempt ended

    # ---- collecting
    def add(self, url: str, status: int, method: str = 'GET', ctype: str = '', length: int | None = None,
            request: dict | None = None, location: str = '', hint: str = '', page: bool = False):
        """page: noted by the page's own scripts rather than by the window (the same answer may arrive both ways).
        hint: 'hls' or 'dash' when the page saw the answer's text start like that playlist."""
        request = request or {}
        self.total += not page
        if not url.startswith(('http://', 'https://')):
            return None
        if 300 <= status < 400 and location:
            with self.lock:
                if len(self.redirects) < 500:
                    self.redirects[url] = urljoin(url, location)
            return None
        if status not in (200, 206) or method.upper() != 'GET':
            if self.total <= 200 and status >= 400:
                lg.debug('[%s] answer %d: %s was refused (HTTP %d)', self.tag, self.total, describe(url), status)
            return None
        dest = (request.get('Sec-Fetch-Dest') or '').lower()
        ranged = status == 206 or bool(request.get('Range'))
        kind = hint if hint in ('hls', 'dash') else classify(url, ctype, dest, ranged, length)
        if hint or page:
            with self.lock:
                old = self.entries.get(url)
                if old is not None:
                    if old.kind in ('maybe', None) and hint:
                        old.kind = hint
                    return None
            if kind:
                lg.debug('[%s] the page itself fetched %s "%s"%s -> %s', self.tag, describe(url), _ctype(ctype),
                         f' (its text is a {hint.upper()} playlist)' if hint else '', kind)
        elif self.total <= 200 and (kind or dest in ('', 'empty', 'video', 'audio')):
            lg.debug('[%s] answer %d: %s "%s" asked-by=%s%s -> %s', self.tag, self.total, describe(url), _ctype(ctype),
                     dest or '?', ' ranged' if ranged else '', kind)
        if not kind:
            return None
        now = time.monotonic()
        with self.lock:
            if kind in ('piece', 'init'):
                if url in self.piece_urls:
                    return kind
                if len(self.piece_urls) < 3000:
                    self.piece_urls.add(url)
                site = urlparse(url).netloc
                self.pieces[site] = self.pieces.get(site, 0) + 1
                self.inits += kind == 'init'
                self.last_media = now
                return kind
            if kind == 'sub':
                if url not in self.subs and len(self.subs) < 40:
                    self.subs.append(url)
                    self.sub_headers[url] = {k: request[k] for k in REPLAY if (request or {}).get(k)}
                return kind
            if url in self.entries or len(self.entries) >= MAX_ENTRIES:
                return None
            e = Entry(url=url, kind=kind, status=status, method=method, ctype=_ctype(ctype), length=length,
                      dest=dest, ranged=ranged, at=now,
                      headers={k: request[k] for k in REPLAY if request.get(k)})
            for start, end in self.redirects.items():
                if end == url:
                    e.came_from = start
            self.entries[url] = e
            if kind != 'maybe':
                self.last_media = now
        if kind != 'maybe':
            lg.info('[%s] the window fetched a %s: %s%s', self.tag,
                    {'hls': 'playlist (HLS)', 'dash': 'playlist (DASH)', 'file': 'video file'}[kind], describe(url),
                    f' (reached through {describe(e.came_from)})' if e.came_from else '')
        return kind

    # ---- reading the small ones
    def probe(self, fetch, budget: float = 6.0):
        """Reads the playlists found, and the first lines of the answers that might be playlists.
        fetch(url, headers, limit) -> text or None; it must never fetch more than `limit` bytes."""
        end = time.monotonic() + budget
        with self.lock:
            todo = [e for e in self.entries.values() if not e.probed and e.kind in ('hls', 'dash', 'maybe')]
        todo.sort(key=lambda e: (e.kind == 'maybe', not MANIFEST_HINT.search(e.url), e.at))
        for e in todo:
            if time.monotonic() > end:
                break
            if e.kind == 'maybe':
                if self.probes >= MAX_PROBES:
                    e.probed, e.kind, e.why = True, None, 'not looked at (enough others were)'
                    continue
                self.probes += 1
            e.probed = True
            text = None
            try:
                text = fetch(e.url, dict(e.headers), 600_000 if e.kind != 'maybe' else 65_536)
            except Exception as x:  # noqa: BLE001
                e.why = f'could not be read ({type(x).__name__})'
            info = read_playlist(text, e.url) if text else None
            if e.kind == 'maybe':
                if not info:
                    lg.debug('[%s] looked at %s: not a playlist%s', self.tag, describe(e.url),
                             f' ({e.why})' if e.why else f' ({len(text or "")} characters read)')
                    e.kind = None
                    continue
                e.kind = info['kind']
                lg.info('[%s] an answer the server calls "%s" is really a playlist (%s): %s', self.tag,
                        e.ctype or 'nothing', info['kind'].upper(), describe(e.url))
                self.last_media = time.monotonic()
            elif not info:
                if text is not None:
                    e.why = 'its text is not a playlist'
                    if not re.search(r'\.(m3u8?|mpd)$', e.url.split('?')[0], re.I):
                        e.kind = None
                continue
            e.info = info
            if info.get('protected') and not self.protected:
                self.protected = f'the {info["kind"].upper()} playlist says the video is copy-protected'
                lg.warning('[%s] %s: %s', self.tag, self.protected, describe(e.url))

    # ---- what to download
    def links(self) -> list[Entry]:
        """The addresses worth handing to the downloader, best first. Per-quality lists that belong to a
        master list are left out (the master covers them); so are playlists that turned out not to be."""
        with self.lock:
            found = [e for e in self.entries.values() if e.kind in ('hls', 'dash', 'file')]
        children = set()
        for e in found:
            if e.info and e.info.get('children'):
                children |= e.info['children']
        out = [e for e in found if e.url not in children and not (e.info and e.info.get('protected'))]

        def rank(e):
            master = bool(e.info and e.info.get('master'))
            top = max([v.get('height') or 0 for v in (e.info or {}).get('variants', [])] or [0])
            order = {'hls': 0 if master else 2, 'dash': 1, 'file': 3}[e.kind]
            return (order, -top, -(e.length or 0), e.at)
        out.sort(key=rank)
        return out

    def pieces_of(self, urls) -> set:
        """The video pieces the playlists at these addresses list, through their per-quality lists too."""
        out = set()
        with self.lock:
            for u in urls:
                e = self.entries.get(u)
                if not e or not e.info:
                    continue
                out |= e.info.get('segs') or set()
                for c in e.info.get('children') or ():
                    ce = self.entries.get(c)
                    if ce and ce.info:
                        out |= ce.info.get('segs') or set()
        return out

    def same_media(self, url: str, before: set) -> bool:
        """Whether a playlist plays nothing that wasn't already being played from the addresses in `before`:
        it is one of them, everything it points at is among them, or (nearly) all the video pieces it lists were
        listed by them. Judged by what the playlists hold, so a fresh token on the same video doesn't make it new.
        False when it can't be told (not read yet)."""
        if url in before:
            return True
        with self.lock:
            e = self.entries.get(url)
            kids = set(e.info.get('children') or ()) if e and e.info else set()
        if kids and kids <= before:
            return True
        mine = self.pieces_of([url])
        if not mine:
            return False
        return len(mine & self.pieces_of(before)) >= 0.9 * len(mine)

    def audio_choices(self, urls) -> int:
        """The most audio versions any of these playlists offers (0: none said, or not read)."""
        with self.lock:
            return max([(self.entries[u].info or {}).get('audio') or 0 for u in urls if u in self.entries] or [0])

    def quiet_for(self) -> float:
        """Seconds since the window last fetched anything that is video."""
        return time.monotonic() - self.last_media if self.last_media else 1e9

    def streaming(self) -> int:
        return sum(self.pieces.values())

    # ---- telling the user
    def report(self, status: dict | None = None) -> dict:
        """What was looked at and found, for the log and for the reason given when nothing can be saved.
        Addresses are cut at the '?'; cookies and tokens are never in it."""
        status = status or {}
        with self.lock:
            entries = list(self.entries.values())
        links = self.links()
        rows = []
        for e in links[:8]:
            i = e.info or {}
            rows.append({
                'kind': e.kind, 'address': describe(e.url), 'declared': e.ctype or 'nothing',
                'master': bool(i.get('master')), 'qualities': sorted({v['height'] for v in i.get('variants', []) if v.get('height')}),
                'audio_tracks': i.get('audio', 0), 'subtitle_tracks': i.get('subs', 0),
                'asked_from': describe(e.headers.get('Referer', '')) if e.headers.get('Referer') else None,
                'needs_cookies': 'Cookie' in e.headers, 'redirected': bool(e.came_from),
                'tried': self.tried.get(e.url), 'note': e.why or None})
        return {
            'responses_seen': self.total,
            'frames': [{'address': describe(k), **v} for k, v in list(self.frames.items())[:12]],
            'players_in_frames': sum(1 for v in self.frames.values() if v.get('videos')),
            'links': rows,
            'playlists_ruled_out': sum(1 for e in entries if e.probed and e.kind is None),
            'stream_pieces': dict(sorted(self.pieces.items(), key=lambda kv: -kv[1])[:5]),
            'startup_pieces': self.inits,
            'subtitle_files': len(self.subs),
            'blob_player': bool(status.get('blob')) or any(v.get('blob') for v in self.frames.values()),
            'media_source': sorted({str(t) for t in (status.get('mse') or [])}
                                   | {str(t) for v in self.frames.values() for t in (v.get('mse') or [])}),
            'protected': self.protected or ('the player set up protected playback' if status.get('drm') else None),
        }

    def explain(self, status: dict | None = None) -> str:
        """One or two plain sentences on why no direct download was possible."""
        r = self.report(status)
        if r['protected']:
            return f'The video is copy-protected ({r["protected"]}).'
        if r['links']:
            ends = '; '.join(f'{x["kind"].upper()} {x["tried"]}' for x in r['links'] if x.get('tried'))
            return 'The video\'s address was found but the download didn\'t work' + (f' ({ends}).' if ends else '.')
        if r['stream_pieces']:
            n = sum(r['stream_pieces'].values())
            return (f'The player builds the video inside the page from pieces ({n} seen) and no playlist for them '
                    'was fetched, so there is no address to download from.')
        if not r['responses_seen']:
            return 'Nothing the page fetched could be watched.'
        return 'The page fetched no video, playlist or stream pieces.'
