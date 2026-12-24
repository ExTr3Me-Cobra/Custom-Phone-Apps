"""Records video from pages yt-dlp can't download, by playing them in a hidden browser window.

How it works (see ui/recorder.js for the in-page half):
  1. The page opens in an off-screen WebView2 window: no taskbar button, never takes focus, sound muted.
  2. The page is coaxed into playing: play() is called directly (invisible click-traps only catch real
     mouse clicks), cookie/age banners are accepted, overlays on top of the player are made click-through,
     pop-ups and new tabs are swallowed, and if the page redirects itself to another site the original
     page is loaded again (up to 8 times).
  3. While that happens it collects any direct video links the page loads (.m3u8/.mpd/.mp4…). If yt-dlp can
     download one of those, that's used: faster than real time and full quality.
  4. Otherwise the video is recorded as it plays (real time) with MediaRecorder. The recording pauses
     whenever the video buffers and resumes when it plays again, so the file has no frozen stretches.
  5. If nothing could start the video, the window comes on screen once and asks the user to press play.
Protected (DRM) video is detected and refused: it is never recorded.
"""
import base64
import json
import re
import threading
import time
from pathlib import Path
from urllib.parse import urlparse

import applog
import core
import detect

lg = applog.get('recorder')
OFFSCREEN = (-20000, -20000)
SNIFF_SECONDS = 20          # how long a page with no sign of a player is given
SNIFF_MAX = 50              # how long one that is still setting a player up is given
DUB_WAIT = 12               # how long choosing a page's English dub, while still being checked, may hold up the start
DUB_AFTER = 8               # once the page shows the dub chosen, how long its own video is waited for
DUB_SERVER_AFTER = 3        # ...and after how long of the same video, a server from the dubbed list is chosen
MAX_SERVERS = 4             # how many of a page's other servers are tried when the video won't load or download
SERVER_GRACE = 4            # how long a newly chosen server is given before its errors count

# How decided the page's language-version answer is (ui/recorder.js preferDub), most decided first.
LANG_RANK = {'selected': 5, 'already': 4, 'failed': 3, 'checking': 2, 'clicking': 2, 'none': 1}


def page_language(st: dict) -> dict | None:
    """What the page (the top page or a player in any of its frames) said about its language versions: the
    most decided answer, with the counts of dubbed and subtitled options seen anywhere. None: nothing said."""
    found = []
    if isinstance(st.get('lang'), dict):
        found.append(st['lang'])
    for f in (st.get('frames') or {}).values():
        if isinstance(f, dict) and isinstance(f.get('lang'), dict):
            found.append(f['lang'])
    found = [x for x in found if x.get('state') in LANG_RANK]
    if not found:
        return None
    out = dict(max(found, key=lambda x: LANG_RANK[x['state']]))
    for k in ('dub', 'sub', 'other'):
        out[k] = max(int(x.get(k) or 0) for x in found)
    out['tracks'] = max((list(x.get('tracks') or []) for x in found), key=len)
    return out
CLICK_WAIT_SECONDS = 180
MAX_REDIRECTS = 8

BROWSER_ARGS = ' '.join([
    # pywebview's own arguments (the environment variable replaces them, so they're repeated here)
    '--allow-file-access-from-files',
    '--disable-features=ElasticOverscroll,CalculateNativeWinOcclusion',
    # let pages start video without a click, and keep the off-screen window running at full speed
    '--autoplay-policy=no-user-gesture-required',
    '--disable-background-timer-throttling',
    '--disable-renderer-backgrounding',
    '--disable-backgrounding-occluded-windows',
    '--disable-background-media-suspend',
])

FRIENDLY = {
    'drm': 'This video is copy-protected (DRM), so it can\'t be recorded.',
    'cross-origin': 'This page\'s player doesn\'t allow its video to be captured.',
    'no-video': 'No video was found on that page.',
    'no-play': 'The video never started playing, so nothing was recorded.',
    'stalled': 'The video stopped loading for 2 minutes. What was recorded up to then was kept.',
    'navigated': 'The page reloaded itself in the middle of recording.',
    'closed': 'The recording window was closed.',
    'load': 'The page didn\'t load.',
    'lost': 'Part of the recording never arrived from the page, so it ends at that point.',
    'pieces': 'The recording was made in parts around ad breaks and they would not join, so only the longest part was kept.',
}
MAX_PIECES = 500     # most pieces a recording comes in (one more each ad break left out)
PAGE_LOG_LIMIT = 40  # page messages written per 10 seconds
MAX_PENDING = 64   # pieces held while waiting for a missing one, before it's taken as lost


def careful_opener():
    """A urllib opener whose redirects to another host carry no cookie or login: what the page's player
    sent is meant for the host it asked, not for wherever that host points."""
    import urllib.request

    class Careful(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, hdrs, newurl):
            new = super().redirect_request(req, fp, code, msg, hdrs, newurl)
            if new is not None and urlparse(newurl).hostname != urlparse(req.full_url).hostname:
                for h in ('Cookie', 'Authorization'):
                    new.headers.pop(h, None)
                    new.unredirected_hdrs.pop(h, None)
            return new
    return urllib.request.build_opener(Careful)


def media_kind(url: str, content_type: str = '') -> str | None:
    """'hls', 'dash' or 'file' for a playlist or a whole video file; None for anything else (pieces of a
    stream included). The full rules are in detect.classify."""
    kind = detect.classify(url, content_type)
    return kind if kind in ('hls', 'dash', 'file') else None


class RecorderError(Exception):
    def __init__(self, code, detail=''):
        self.code = code
        super().__init__(FRIENDLY.get(code, code) + (f' ({detail})' if detail else ''))


def site_of(url: str) -> str:
    host = (urlparse(url).hostname or '').lower()
    parts = host.split('.')
    if len(parts) > 2 and len(parts[-1]) == 2 and parts[-2] in ('co', 'com', 'net', 'org', 'ac', 'gov', 'edu'):
        return '.'.join(parts[-3:])
    return '.'.join(parts[-2:])


def install():
    """Called once before webview.start(): browser flags, and no pop-up windows from recorder pages."""
    import os
    os.environ['WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS'] = BROWSER_ARGS
    try:
        from webview.platforms import edgechromium
        original = edgechromium.EdgeChrome.on_new_window_request

        def on_new_window_request(self, sender, args):
            if getattr(self.pywebview_window, '_vg_recorder', False):
                args.set_Handled(True)  # swallow it: no new window, nothing opened in the real browser
                try:
                    lg.info('Blocked a pop-up window to %s', str(args.get_Uri())[:300])
                except Exception:
                    pass
                return
            original(self, sender, args)
        edgechromium.EdgeChrome.on_new_window_request = on_new_window_request
    except Exception:
        lg.exception('Could not install the pop-up blocker')


class _PageApi:
    """What the recorded page's script can call. Only for the recorder: nothing else is exposed."""

    def __init__(self, session):
        self._s = session

    def rec_log(self, level, msg):
        # The page's own scripts can reach this, so what it writes is kept short, on one line, and rate-limited:
        # a page that logs in a loop can't fill the log or slow the app.
        s = self._s
        now = time.monotonic()
        if now - s.log_window >= 10:
            if s.log_dropped:
                lg.info('[page %s] (%d more page messages left out)', s.tag, s.log_dropped)
            s.log_window, s.log_count, s.log_dropped = now, 0, 0
        s.log_count += 1
        if s.log_count > PAGE_LOG_LIMIT:
            s.log_dropped += 1
            return
        text = re.sub(r'[\x00-\x1f\x7f]+', ' ', str(msg))[:1000]
        lvl = level if level in ('debug', 'info', 'warning', 'error') else 'info'
        getattr(lg, lvl)('[page %s] %s', s.tag, text)

    def rec_chunk(self, seq, data, piece=0):
        self._s.chunk(int(seq), data, int(piece or 0))

    def rec_state(self, st):
        self._s.state = st
        self._s.state_at = time.monotonic()

    def rec_started(self, r):
        self._s.started = r
        lg.info('[%s] record() returned %s', self._s.tag, r)

    def rec_done(self, info):
        lg.info('[%s] recording finished: %s', self._s.tag, info)
        self._s.done = info
        self._s.finished.set()


class Session:
    """One page in one hidden window."""

    def __init__(self, url: str, job: dict, tmp: Path, report, cancelled):
        self.url = self.page = url
        self.job, self.tmp, self.report, self.cancelled = job, tmp, report, cancelled
        self.tag = job['id'][:8]
        self.window = None
        self.ready = threading.Event()
        self.finished = threading.Event()
        self.closed = False
        self.allowed: set[str] = set()
        self.redirects = 0
        self.foreign = False
        self.loads = 0
        self.recording = False
        self.state = None
        self.state_at = 0.0
        self.started = None
        self.done = None
        self.status = {}
        self.part = tmp / 'recording.part'
        self.next_seq = 0
        self.pending: dict[int, tuple[int, bytes]] = {}
        self.pieces: list[int] = []         # the pieces the recording came in (more than one: ad breaks left out)
        self.lost = False                   # a piece of the recording never arrived
        self.log_window, self.log_count, self.log_dropped = 0.0, 0, 0
        self.chunk_lock = threading.Lock()
        self.script = (core.resource_dir() / 'ui' / 'recorder.js').read_text(encoding='utf-8')
        self.muted = False
        # what the whole window fetched, embedded frames included: address -> (kind, headers to ask for it with)
        self.net = detect.Net(self.tag)
        self.watching = False
        self.reloaded = False
        # the page's servers (ui/recorder.js nextServer): positions only, never their names
        self.server = None                  # position of the server chosen here (None: the page's default)
        self.servers_tried: list[int] = []  # positions given up on
        self.switches = 0
        self.stale: set[str] = set()        # addresses that came from a server given up on
        self.blamed: set[str] = set()       # frames whose error was already acted on
        self.prefer_server = job.get('_server')   # a server that worked in an earlier look at this page
        self.switched_at = None

    # ------------------------------------------------------------ window
    def open(self):
        import webview
        self.tmp.mkdir(parents=True, exist_ok=True)
        lg.info('[%s] opening %s in the hidden recorder window', self.tag, self.url)
        self.window = webview.create_window(
            'Basilisk 7 – recording', self.url, js_api=_PageApi(self), width=1280, height=760,
            x=OFFSCREEN[0], y=OFFSCREEN[1], focus=False, background_color='#000000')
        self.window._vg_recorder = True
        self.window.events.loaded += self._on_loaded
        self.window.events.closed += self._on_closed
        if not self.wait(self.ready, 60):
            raise RecorderError('load', 'timed out')
        if self.foreign:
            raise RecorderError('load', 'it kept sending the window to other sites')

    def close(self):
        w, self.window = self.window, None
        self.net.sub_headers.clear()
        self.net.entries.clear()  # what the player asked for (cookies included) is forgotten with the job
        if w and not self.closed:
            try:  # the cookies the page left in the hidden window go too: nothing of a site is kept between jobs
                from System import Action
                w.native.Invoke(Action(lambda: w.native.browser.webview.CoreWebView2.CookieManager.DeleteAllCookies()))
            except Exception:
                lg.debug('could not clear the window\'s cookies', exc_info=True)
        if w and not self.closed:
            try:
                w.destroy()
            except Exception:
                lg.debug('destroy failed', exc_info=True)

    def _on_closed(self):
        self.closed = True
        lg.info('[%s] recorder window closed', self.tag)
        self.finished.set()
        self.ready.set()

    def _on_loaded(self):
        w = self.window
        if not w:
            return
        try:
            url = w.get_current_url() or ''
        except Exception:
            url = ''
        self.loads += 1
        site = site_of(url)
        lg.info('[%s] page loaded (%d): %s', self.tag, self.loads, url[:300])
        if not self.allowed and site:
            self.allowed.add(site)  # where the link really lives, after any normal redirects
            self.page = url or self.page
        elif site and site not in self.allowed:
            # A click-trap or script sent the page somewhere else: go back.
            self.redirects += 1
            lg.warning('[%s] page went to another site (%s), redirect %d of %d: going back',
                       self.tag, site, self.redirects, MAX_REDIRECTS)
            if self.recording:
                self.done = {'error': 'navigated', 'partial': True}
                self.finished.set()
                return
            if self.redirects <= MAX_REDIRECTS:
                w.load_url(self.page)
                return
            # it keeps going elsewhere: give up rather than look for (or record) a video on another site
            self.foreign = True
            self.ready.set()
            return
        elif self.recording:
            lg.warning('[%s] page reloaded during recording', self.tag)
            self.done = {'error': 'navigated', 'partial': True}
            self.finished.set()
            return
        self._mute()
        if self._watch() and not self.reloaded and not self.recording:
            # Loaded once more now that the whole window is being watched, so nothing a player in an
            # embedded frame fetches is missed and the helper script is in every frame from the start.
            self.reloaded = True
            lg.debug('[%s] loading the page again with every frame watched', self.tag)
            try:
                # (pywebview's own load_url does nothing when the address is the one already showing)
                w.events.loaded.clear()
                w.events.before_load.clear()
                self._on_ui(lambda: w.native.browser.webview.CoreWebView2.Navigate(self.page))
                return
            except Exception:
                lg.debug('[%s] reload failed: carrying on with this load', self.tag, exc_info=True)
        try:
            w.evaluate_js(self.script)
        except Exception:
            lg.exception('[%s] could not inject the recorder script', self.tag)
        self.ready.set()

    def _on_ui(self, fn):
        from System import Action
        form = self.window.native
        form.Invoke(Action(fn))

    def _watch(self) -> bool:
        """Starts watching everything the window fetches (in every frame) and puts the helper script into
        every frame. True the first time it's switched on. If the browser can't do it, the recorder works
        as it did before: by looking at the top page only."""
        if self.watching:
            return False
        self.watching = True
        done = []
        try:
            def attach():
                core2 = self.window.native.browser.webview.CoreWebView2
                core2.WebResourceResponseReceived += self._on_response
                core2.AddScriptToExecuteOnDocumentCreatedAsync(self.script)
                done.append(True)
            self._on_ui(attach)
        except Exception as e:
            lg.warning('[%s] could not watch what the window fetches (%s): only the top page is looked at', self.tag, e)
        return bool(done)

    def _on_response(self, sender, args):
        """One response the window received, in any frame at any depth. Runs for every response, so it only
        reads the headers; detect.Net decides what the response is."""
        try:
            req, resp = args.Request, args.Response
            url, status = str(req.Uri), int(resp.StatusCode)
            rh, sh = req.Headers, resp.Headers
            request = {}
            for name in ('Referer', 'Origin', 'User-Agent', 'Cookie', 'Sec-Fetch-Dest', 'Range'):
                if rh.Contains(name):
                    request[name] = str(rh.GetHeader(name))
            if request.get('Referer'):
                request['Referer'] = core.referer_for(url, request['Referer'])
            ctype = str(sh.GetHeader('Content-Type')) if sh.Contains('Content-Type') else ''
            length = None
            if sh.Contains('Content-Length'):
                try:
                    length = int(str(sh.GetHeader('Content-Length')))
                except ValueError:
                    pass
            location = str(sh.GetHeader('Location')) if 300 <= status < 400 and sh.Contains('Location') else ''
            self.net.add(url, status, str(req.Method), ctype, length, request, location)
        except Exception:
            lg.debug('[%s] could not read a response', self.tag, exc_info=True)

    @property
    def link_headers(self) -> dict:
        return {e.url: dict(e.headers) for e in self.net.links()}

    @property
    def link_kinds(self) -> dict:
        return {e.url: e.kind for e in self.net.links()}

    def _read_start(self, url: str, headers: dict, limit: int) -> str | None:
        """The first `limit` bytes of a small answer the window already fetched, asked for the way the player
        asked. Used to see whether an untyped answer is a playlist; never used on video."""
        import urllib.request
        req = urllib.request.Request(url, headers={**headers, 'Range': f'bytes=0-{limit - 1}', 'Accept': '*/*'})
        with careful_opener().open(req, timeout=8) as r:
            return r.read(limit).decode('utf-8', 'replace')

    def _mute(self):
        """Mutes the hidden window's speakers. Recording isn't affected: it captures before the speakers."""
        if self.muted:
            return
        try:
            def m():
                self.window.native.browser.webview.CoreWebView2.IsMuted = True
            self._on_ui(m)
            self.muted = True
            lg.debug('[%s] recorder window muted', self.tag)
        except Exception as e:
            lg.warning('[%s] could not mute the recorder window (%s): sound may play while recording', self.tag, e)

    def js(self, code):
        if not self.window or self.closed:
            raise core.Cancelled() if self.cancelled() else RecorderError('closed')
        try:
            return self.window.evaluate_js(code)
        except Exception as e:
            lg.debug('[%s] evaluate_js failed: %s', self.tag, e)
            return None

    def wait(self, event, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self.cancelled():
                raise core.Cancelled()
            if event.wait(0.25):
                return True
        return False

    def sleep(self, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self.cancelled():
                raise core.Cancelled()
            if self.closed:
                raise RecorderError('closed')
            time.sleep(0.1)

    def go(self, url):
        lg.info('[%s] opening the embedded player directly: %s', self.tag, url[:300])
        self.allowed.add(site_of(url))
        self.page = url
        self.ready.clear()
        self.window.load_url(url)
        self.wait(self.ready, 45)

    # ------------------------------------------------------------ servers
    def next_server(self, why: str) -> bool:
        """Chooses the page's next server with its own controls, when the one in use won't play or its
        addresses won't download. Addresses seen so far are set aside (they came from the server given up on).
        False when the page has no other server, all were tried, or the limit is reached."""
        if self.switches >= MAX_SERVERS:
            lg.info('[%s] %s, and %d other servers were already tried', self.tag, why, self.switches)
            return False
        cur = self.server
        r = self.js(f'window.__vg && window.__vg.nextServer({json.dumps(self.servers_tried)})') or {}
        if r.get('state') != 'clicked':
            lg.info('[%s] %s; no other server to try (%s, %s on the page)', self.tag, why, r.get('state') or 'no answer',
                    r.get('count') or 0)
            return False
        i, n = int(r.get('index') or 0), int(r.get('count') or 0)
        self.servers_tried.append(cur if cur is not None else 0)
        self.switches += 1
        self.server = i
        self.job['_server'] = i
        self.stale |= {e.url for e in self.net.links()} | set(self.net.tried)
        self.blamed |= {h for h, f in self.net.frames.items() if f.get('error')}
        self.switched_at = time.monotonic()
        self.status = {}
        lg.info('[%s] %s: switched to the page\'s server %d of %d', self.tag, why, i + 1, n)
        self.report(None, f'That server didn\'t work ({why}), so the page\'s server {i + 1} of {n} is being tried.')
        return True

    def _pick_server(self, rnd: int) -> bool:
        """Goes back to the server that worked in an earlier look at this page (it opens on its default).
        The page is given a few rounds to show its server list."""
        want = self.prefer_server
        if want is None or want == self.server:
            self.prefer_server = None
            return False
        r = self.js(f'window.__vg && window.__vg.pickServer({int(want)})') or {}
        if r.get('state') == 'none' and rnd < 5:
            return False
        self.prefer_server = None
        if r.get('state') == 'clicked':
            lg.info('[%s] chose the page\'s server %d of %s again', self.tag, int(want) + 1, r.get('count'))
            self.server = int(want)
            self.stale |= {e.url for e in self.net.links()}
            self.switched_at = time.monotonic()
            return True
        if r.get('state') == 'already':
            self.server = int(want)
        return False

    def _broken(self, st: dict, now: float) -> bool:
        """The video failed to load (the browser's own media error), on the page or in a player frame."""
        if self.switched_at is not None and now - self.switched_at < SERVER_GRACE:
            return False
        return bool(st.get('error')) or any(f.get('error') for h, f in self.net.frames.items() if h not in self.blamed)

    # ------------------------------------------------------------ step 1: get it playing, collect links
    def sniff(self, fresh: bool = False):
        """Gets the video playing and works out where it comes from. Returns (direct links found, best
        first; last status). It waits for as long as something is still happening (frames appearing, a player
        setting itself up, pieces of a stream arriving) and stops as soon as the answer is known, instead of
        waiting a fixed time. fresh=True: the page was just reloaded to get a new, unexpired address."""
        st = {}
        start = time.monotonic()
        rnd = 0
        played_at = None
        went_iframe = False
        seen_at = None
        active_at = start
        known = (0, 0, 0)
        tried = set(self.net.tried)
        gone = lambda: tried | self.stale          # noqa: E731 - addresses not to hand on
        lang = None
        dub_at = None             # when the page's dubbed version was first chosen
        before_dub: set = set()   # what was fetched by then: it belongs to the version shown before
        chosen_at = None          # when the page first showed the dubbed version as chosen
        server_asks = 0           # how many times the page was asked to choose a server from the dubbed list
        while True:
            now = time.monotonic()
            if now - start > SNIFF_MAX or (now - active_at > SNIFF_SECONDS and now - start > SNIFF_SECONDS):
                # nothing to download and nothing playing: when the page shows no video at all, or the one it
                # shows failed, its server is likely down; another one is tried before giving up
                nothing = (not [e for e in self.net.links() if e.url not in gone()] and not st.get('playing')
                           and not any(f.get('playing') for f in self.net.frames.values()))
                no_video = not st.get('videos') and not any(f.get('videos') for f in self.net.frames.values())
                if nothing and (no_video or self._broken(st, now)) and self.next_server('nothing played'):
                    start = active_at = time.monotonic()
                    rnd, played_at, seen_at = 0, None, None
                    continue
                break
            self.report(None, 'Looking for the video on the page.' if rnd < 3 else
                        'Waiting for the page\'s player to load its video.' if self.net.frames or self.net.streaming() else
                        'Trying to start the video without clicking on any ad traps.')
            st = self.js(f'window.__vg && window.__vg.kick({rnd})') or {}
            if not st:
                self.sleep(1)
                continue
            self.status = st
            if st.get('drm'):
                raise RecorderError('drm')
            for href, f in (st.get('frames') or {}).items():
                if isinstance(f, dict):
                    self.net.frames[str(href)[:300]] = {k: f.get(k) for k in ('depth', 'videos', 'playing', 'blob', 'mse', 'error')}
            for n in st.get('net') or []:          # what the page's own scripts saw themselves fetch, in any frame
                if isinstance(n, dict) and n.get('url'):
                    u = str(n['url'])
                    self.net.add(u, 200, 'GET', str(n.get('type') or ''), int(n.get('len') or 0) or None,
                                 {'Referer': core.referer_for(u, str(n.get('frame') or self.page)),
                                  'User-Agent': str(st.get('ua') or ''), 'Sec-Fetch-Dest': 'empty'},
                                 hint=str(n.get('is') or ''), page=True)
            for u in st.get('candidates') or []:   # what the top page itself names as its video
                self.net.add(str(u), 200, request={'Referer': core.referer_for(str(u), self.page), 'Sec-Fetch-Dest': 'video'})
            # an English dub is chosen on the page before anything is fetched (ui/recorder.js preferDub)
            said = page_language(st)
            if said and not (lang and dub_at is not None and lang['state'] in ('clicking', 'checking')
                             and LANG_RANK[said['state']] < LANG_RANK[lang['state']]):
                lang = said               # (a page reloading after the choice says nothing decided for a moment)
            if lang and lang['state'] in ('clicking', 'checking') and dub_at is None:
                dub_at = now
                with self.net.lock:
                    before_dub = set(self.net.entries)
            if dub_at is not None and lang and lang['state'] == 'already':
                lang = {**lang, 'state': 'selected', 'how': 'the page opened its dubbed version'}
            dub_wait = bool(lang and lang['state'] in ('clicking', 'checking') and now - dub_at < DUB_WAIT)
            dub_wait = dub_wait or self.prefer_server is not None   # (going back to the server that worked)
            self.net.probe(self._read_start, budget=4.0)
            if lang and lang['state'] == 'selected' and dub_at is not None:
                # The page shows the dub chosen. Its video is waited for a little: a player can ask for the
                # version it was already on once more (a fresh address, the same video) before, or instead of, it.
                chosen_at = chosen_at or now
                if now - chosen_at < DUB_AFTER and not self._dub_arrived(
                        [e.url for e in self.net.links() if e.url not in gone()], before_dub, lang):
                    dub_wait = True
                    if 0 <= server_asks < MAX_SERVERS and now - chosen_at >= DUB_SERVER_AFTER:
                        # On many pages the dubbed option only shows its own list of servers; the player
                        # keeps its video until one of them is chosen, and some of them may not carry the dub.
                        # Each untried server in that list is chosen in turn, with the page's own controls.
                        server_asks += 1
                        r = self.js('window.__vg && window.__vg.dubServer ? window.__vg.dubServer() : null') or {}
                        if r.get('state') == 'clicked':
                            chosen_at = now   # each server is given the full wait
                            lg.info('[%s] the dubbed version hasn\'t loaded since the dubbed option was chosen: '
                                    'chose server %d from the list it shows', self.tag,
                                    int((r.get('servers') or {}).get('clicked') or 0))
                        else:
                            server_asks = -1   # nothing (more) to choose
                            lg.info('[%s] the dubbed version hasn\'t loaded since the dubbed option was chosen; no '
                                    'other server beside it to choose (%s)', self.tag, r.get('state') or 'no answer')
            settled = not lang or lang['state'] not in ('clicking', 'checking') or now - (dub_at or now) >= DUB_WAIT
            if self.prefer_server is not None and settled and self._pick_server(rnd):
                start = active_at = time.monotonic()
                rnd, played_at, seen_at = 0, None, None
                self.sleep(1)
                continue
            links = [e for e in self.net.links() if e.url not in gone()]
            if self.net.protected and not links:
                raise RecorderError('drm', self.net.protected)
            # anything new (a frame, a player in one, a link, pieces arriving) keeps the wait going
            mark = (len(self.net.frames) + sum(1 for f in self.net.frames.values() if f.get('videos')),
                    len(self.net.links()), self.net.streaming())
            if mark != known:
                known, active_at = mark, now
            in_frame = any(f.get('playing') for f in self.net.frames.values())
            if (not links and not st.get('playing') and not in_frame and not dub_wait and self._broken(st, now)
                    and self.next_server('the video failed to load')):
                start = active_at = time.monotonic()
                rnd, played_at, seen_at = 0, None, None
                self.sleep(1)
                continue
            if links:
                # the address is known. A moment more lets a master playlist's own lists arrive and be matched.
                seen_at = seen_at or now
                if (fresh or now - seen_at > 2.5) and not dub_wait:
                    break
            elif st.get('playing') or in_frame:
                played_at = played_at or now
                # playing, but from where? A blob/MSE player's playlist normally arrives before its pieces;
                # give a late one a few seconds, then go with what there is (recording).
                if st.get('playing') and now - played_at > (8 if self.net.streaming() or st.get('blob') else 2) and not dub_wait:
                    break
            framed = any(f.get('videos') for f in self.net.frames.values())
            quiet = now - active_at > (10 if framed else 6)   # nothing new for a while
            if (not links and not st.get('videos') and st.get('iframes') and not went_iframe and not fresh
                    and not self.net.streaming() and (quiet if self.watching else rnd >= 3)
                    and (not in_frame or now - (played_at or now) > 6)):
                # The player is in an embedded frame and gave no address to download from. Its video can only
                # be recorded from its own page, so that page is opened in the window instead.
                went_iframe = True
                self.go(st['iframes'][0])
                rnd, played_at, active_at = 0, None, time.monotonic()
                continue
            rnd += 1
            self.sleep(0.5 if fresh else 1)
        found = [e.url for e in self.net.links() if e.url not in gone()]
        found = self._after_dub(lang, found, before_dub, st)
        report = self.net.report(st)
        self.job['_detect'] = report
        lg.info('[%s] sniff done after %.0fs: playing=%s videos=%s links=%d popups-blocked=%s redirects=%d',
                self.tag, time.monotonic() - start, st.get('playing'), st.get('videos'), len(found),
                st.get('blocked'), self.redirects)
        lg.info('[%s] what was found: %s', self.tag, report)
        return found, st

    def _new_since_dub(self, found, before_dub):
        """The links that play something other than what was being played before the dub was chosen. A link
        is not new just for having a new address: one whose playlists list the same video pieces is the same
        version asked for again."""
        net = getattr(self, 'net', None)
        newer = [u for u in found if u not in before_dub]
        if net is None:
            return newer
        same = [u for u in newer if net.same_media(u, before_dub)]
        if same:
            lg.info('[%s] %d link(s) that showed up after the dub was chosen play the same video as before',
                    self.tag, len(same))
        newer = [u for u in newer if u not in same]
        # a player that only starts once the dub is chosen has nothing "before" to compare with; a link whose
        # own address says it is the subtitled version is not the dub, however new it is
        subbed = [u for u in newer if detect.version_marker(u) == 'sub']
        if subbed:
            lg.info('[%s] %d link(s) that showed up after the dub was chosen name the subtitled version in their '
                    'own address', self.tag, len(subbed))
        return [u for u in newer if u not in subbed]

    def _dub_arrived(self, found, before_dub, lang) -> bool:
        """Whether there is any sign yet that the dubbed version is what will be downloaded."""
        if any(detect.version_marker(u) == 'dub' for u in found) or self._new_since_dub(found, before_dub):
            return True
        net = getattr(self, 'net', None)
        return len(lang.get('tracks') or []) > 1 or bool(net and found and net.audio_choices(found) > 1)

    def _after_dub(self, lang, found, before_dub, st):
        """Notes the language version the page ended up on (job['_page_lang']) and, once a dubbed version
        was chosen, sets aside links that belong to the version shown before it. When nothing new turned up
        and the stream has only one audio version, the dub is not claimed: the page said it was chosen, but
        the video didn't change."""
        if not lang:
            return found
        lang = dict(lang)
        if lang['state'] in ('clicking', 'checking'):
            lang.update(state='failed', how='chose the dubbed option but could not confirm the change in time')
        marks = {u: detect.version_marker(u) for u in found}
        if lang['state'] == 'selected' and any(m == 'dub' for m in marks.values()):
            # a link that names the dubbed version in its own address: that one, and links that name nothing
            found = [u for u in found if marks[u] != 'sub']
            lang['marked'] = 'dub'
        elif lang['state'] == 'selected' and found and all(m == 'sub' for m in marks.values()):
            lang.update(state='unchanged', marked='sub', how='the dubbed option shows as chosen, but the video it '
                        'loaded names the subtitled version in its own address')
            lg.warning('[%s] the page shows its dubbed version as chosen, but every link found names the subtitled '
                       'version: not called dubbed', self.tag)
        elif lang['state'] == 'selected' and before_dub:
            newer = self._new_since_dub(found, before_dub)
            net = getattr(self, 'net', None)
            if newer:
                lg.info('[%s] %d link(s) found before the dubbed version was chosen are set aside', self.tag,
                        len(found) - len(newer))
                found = newer
            elif (net is not None and found and not len(lang.get('tracks') or []) > 1
                  and net.audio_choices(found) <= 1 and all(net.pieces_of([u]) for u in found)):
                # read, and one audio version only: the video it plays is the one from before the choice
                lang.update(state='unchanged', how='the dubbed option shows as chosen, but the player kept '
                            'the same video')
                lg.warning('[%s] the page shows its dubbed version as chosen, but no other video arrived: '
                           'keeping the version it was playing, not called dubbed', self.tag)
            else:
                lang['same_address'] = True   # the dubbed version plays from the same address (another audio track)
        if lang['state'] in ('selected', 'already'):
            url = str(st.get('url') or '')
            if url and url != self.page and site_of(url) in self.allowed:
                self.page = url               # a fresh address later comes from the dubbed version's page
        lg.info('[%s] language version: %s (%s); options: %d dubbed, %d subtitled, %d other; audio tracks: %s',
                self.tag, lang['state'], lang.get('how') or '-', lang.get('dub') or 0, lang.get('sub') or 0,
                lang.get('other') or 0, ','.join(lang.get('tracks') or []) or '-')
        sv = lang.get('servers')
        if isinstance(sv, dict):   # counts only: the server step taken when the dubbed option changed nothing
            lg.info('[%s] servers beside the dubbed option: %d dubbed, %d subtitled, %d unmarked, %d in the row '
                    'next to it; player changed by the option itself: %s; server chosen: %s; servers tried: %d', self.tag,
                    int(sv.get('dub') or 0), int(sv.get('sub') or 0), int(sv.get('plain') or 0), int(sv.get('near') or 0),
                    'yes' if sv.get('changed') else 'no', ('number %d' % int(sv['clicked'])) if sv.get('clicked') else 'none',
                    int(sv.get('tries') or 0))
        self.job['_page_lang'] = lang
        return found

    def refresh(self):
        """Loads the page again for a new address when the one found had run out. Returns sniff()'s answer,
        which this time comes the moment a new address is seen."""
        lg.info('[%s] the address had expired: loading the page again for a new one', self.tag)
        self.report(None, 'The video\'s address had expired: asking the page for a new one.')
        self.ready.clear()
        w = self.window
        w.events.loaded.clear()
        w.events.before_load.clear()
        self._on_ui(lambda: w.native.browser.webview.CoreWebView2.Navigate(self.page))
        self.wait(self.ready, 45)
        if self.server is not None:   # the page opens on its default server again
            self.prefer_server, self.server = self.server, None
        return self.sniff(fresh=True)

    # ------------------------------------------------------------ step 2: record in real time
    def ask_user_to_play(self):
        """Brings the window on screen so the user can press play once, then hides it again."""
        import webview
        w = self.window
        lg.info('[%s] asking the user to press play', self.tag)
        try:
            scr = webview.screens[0]
            x, y = max(0, (scr.width - 1280) // 2), max(0, (scr.height - 760) // 2)
        except Exception:
            x, y = 100, 80
        w.set_title('Press play on the video – Basilisk 7 (this window hides itself once it plays)')
        try:
            w.focus = True  # let it take clicks and keyboard (sign-ins) while it's on screen
            self._on_ui(lambda: _set_noactivate(w.native, False))
        except Exception:
            lg.debug('could not make window focusable', exc_info=True)
        w.move(x, y)
        try:
            w.on_top = True
            self._on_ui(lambda: w.native.Activate())
        except Exception:
            pass
        self.report(None, 'Waiting for you to press play in the window that just opened.')
        start = time.monotonic()
        ok = False
        while time.monotonic() - start < CLICK_WAIT_SECONDS:
            st = self.js('window.__vg && window.__vg.guardOnly()') or {}
            if st.get('drm'):
                raise RecorderError('drm')
            if st.get('playing'):
                ok = True
                self.status = st
                break
            self.sleep(1)
        try:
            w.on_top = False
            w.focus = False
            self._on_ui(lambda: _set_noactivate(w.native, True))
        except Exception:
            pass
        w.move(*OFFSCREEN)
        w.set_title('Basilisk 7 – recording')
        if not ok:
            raise RecorderError('no-play')
        lg.info('[%s] the user started the video', self.tag)

    def piece_path(self, piece: int) -> Path:
        return self.part if piece == 0 else self.part.with_name(f'recording.{piece}.part')

    def chunk(self, seq, data, piece=0):
        raw = base64.b64decode(data)
        with self.chunk_lock:
            if self.lost or seq < self.next_seq or not 0 <= piece <= MAX_PIECES:
                return
            self.pending[seq] = (piece, raw)
            while self.next_seq in self.pending:
                n, b = self.pending.pop(self.next_seq)
                if not self.pieces or self.pieces[-1] != n:
                    if n in self.pieces:        # a piece can't be reopened once the next one started
                        self.next_seq += 1
                        continue
                    self.pieces.append(n)
                with open(self.piece_path(n), 'ab') as f:
                    f.write(b)
                self.next_seq += 1
            if len(self.pending) > MAX_PENDING:
                # a piece is missing and the rest pile up in memory: the file can't go on past the gap
                lg.warning('[%s] recording piece %d never arrived: the recording ends there', self.tag, self.next_seq)
                self.lost = True
                self.pending.clear()
                self.finished.set()

    def record(self):
        if not self.status.get('playing'):
            self.ask_user_to_play()
        self.recording = True
        self.finished.clear()
        self.js('window.__vg.record().then(function (r) { window.pywebview.api.rec_started(r); })')
        dur = self.status.get('duration') or 0
        last_change = time.monotonic()
        last_seen = None
        while not self.finished.is_set() and not self.lost:
            if self.cancelled():
                self.js('window.__vg && window.__vg.stop(false)')
                raise core.Cancelled()
            if self.started and not self.started.get('ok'):
                raise RecorderError(self.started.get('error') or 'no-video')
            st = self.state
            if st and st is not last_seen:
                last_seen = st
                last_change = time.monotonic()
                t, d = st.get('time') or 0, st.get('duration') or dur
                d = d if d and d > 0 else 0  # -1 means a live stream
                pct = min(99.9, 100.0 * t / d) if d else None
                size = core.human_size(st.get('bytes'))
                if st.get('state') == 'buffering':
                    detail = f'The video is buffering, so the recording is paused at {core.human_time(t)} until it plays again.'
                elif st.get('state') == 'ad':
                    detail = ('The player is showing something else (an ad break?). It is left out of the recording, '
                              'which goes on when the video is back.')
                elif st.get('state') == 'paused':
                    detail = f'The page paused the video at {core.human_time(t)}: starting it again.'
                elif d:
                    left = core.human_time(max(0, d - t))
                    detail = (f'Recording the page as it plays: {core.human_time(t)} of {core.human_time(d)} '
                              f'({size}), {left} left.')
                else:
                    detail = f'Recording a live stream: {core.human_time(st.get("recorded"))} so far ({size}).'
                self.report(pct, detail)
            elif time.monotonic() - last_change > 150:
                lg.error('[%s] no news from the page for 150s', self.tag)
                self.js('window.__vg && window.__vg.stop(true)')
                self.finished.wait(10)
                break
            self.finished.wait(0.5)
        self.recording = False
        if self.lost and not self.done:
            self.js('window.__vg && window.__vg.stop(false)')   # the page stops recording what can't be kept
        # wait for the last chunks to land
        info = self.done or {'error': 'lost' if self.lost else 'closed', 'partial': True}
        want = info.get('chunks')
        end = time.monotonic() + 30
        while want is not None and self.next_seq < want and time.monotonic() < end and not self.lost:
            time.sleep(0.2)
        with self.chunk_lock:
            if self.lost or (want is not None and self.next_seq < want):
                # what's after the gap can't be joined on: the file ends at it, and says so
                lg.warning('[%s] recording incomplete: %d of %s pieces', self.tag, self.next_seq, want)
                self.lost = True
                self.pending.clear()
                if info.get('error') != 'drm':
                    info = {**info, 'error': info.get('error') or 'lost', 'partial': True}
        if info.get('error') == 'drm':
            for n in self.pieces or [0]:
                self.piece_path(n).unlink(missing_ok=True)
            raise RecorderError('drm')
        if len(self.pieces) > 1 or (self.pieces and self.pieces[0] != 0):
            info = dict(info)
            self._join_pieces(info)
        if not self.part.exists() or self.part.stat().st_size < 1024:
            raise RecorderError(info.get('error') or 'no-video')
        lg.info('[%s] recording saved: %s bytes, %s chunks', self.tag, self.part.stat().st_size, self.next_seq)
        return {'path': str(self.part), 'mime': info.get('mime') or (self.started or {}).get('mime') or '',
                'title': self.status.get('title') or '', 'duration': info.get('duration') or dur,
                'partial': bool(info.get('error')), 'error': info.get('error'), 'page': self.page,
                'left_out': int(info.get('left_out') or 0), 'left_out_seconds': int(info.get('left_out_seconds') or 0)}


    def _join_pieces(self, info):
        """The pieces either side of the ad breaks, made into one recording (copied, not encoded again).
        Each piece starts its clock at nought, so each is given the length its last frame says it has."""
        parts = [self.piece_path(n) for n in self.pieces]
        parts = [f for f in parts if f.exists() and f.stat().st_size >= 1024]
        lg.info('[%s] joining %d pieces of the recording (%s ad break(s) left out, %ss)', self.tag, len(parts),
                info.get('left_out'), info.get('left_out_seconds'))
        if len(parts) < 2:
            if parts and parts[0] != self.part:
                parts[0].replace(self.part)
            return
        ext = '.webm' if 'webm' in (info.get('mime') or '') else '.mp4'
        listing = self.part.with_name('pieces.txt')
        lines = []
        for f in parts:
            rows = core.run([core.tool('ffprobe'), '-v', 'error', '-show_entries', 'packet=pts_time,duration_time',
                             '-of', 'csv=p=0', str(f)], 120).stdout.split()
            last = 0.0
            for row in rows:
                try:
                    t, d = (row.split(',') + ['0'])[:2]
                    last = max(last, float(t) + (float(d) if d not in ('', 'N/A') else 0))
                except ValueError:
                    continue
            lines.append(f"file '{f.as_posix()}'")
            if last > 0:
                lines.append(f'duration {last:.3f}')
        listing.write_text('\n'.join(lines) + '\n', encoding='utf-8')
        out = self.part.with_name('joined' + ext)
        r = core.run([core.tool('ffmpeg'), '-v', 'error', '-nostdin', '-y', '-f', 'concat', '-safe', '0', '-i', str(listing),
                      '-map', '0', '-c', 'copy', str(out)], 1800)
        if r.returncode != 0 or not out.exists() or out.stat().st_size < 1024:
            # the pieces didn't join: the longest one is kept, and the job says the recording is in part
            lg.warning('[%s] the pieces would not join: %s', self.tag, (r.stderr or '')[-400:])
            best = max(parts, key=lambda f: f.stat().st_size)
            if best != self.part:
                best.replace(self.part)
            info['error'] = info.get('error') or 'pieces'
        else:
            out.replace(self.part)
        for f in parts:
            if f != self.part:
                f.unlink(missing_ok=True)
        listing.unlink(missing_ok=True)

    # ------------------------------------------------------------ subtitles
    def subtitles(self) -> list[tuple[str, str, str]]:
        """Subtitle tracks the page's player has: [(file, language code, name)]. Text the player already
        holds is written out; subtitle files it fetched are downloaded (they're small)."""
        items = self.js('window.__vg && window.__vg.subtitles()') or []
        out, seen = [], set()
        folder = self.tmp / 'subs'
        folder.mkdir(parents=True, exist_ok=True)
        for n, it in enumerate(items if isinstance(items, list) else []):
            if not isinstance(it, dict):
                continue
            text = it.get('vtt')
            if not text and it.get('url'):
                text = self._fetch_text(str(it['url']))
            text = _as_vtt(text)
            if not text or hash(text) in seen:
                continue
            if _is_thumbnail_track(text):
                continue
            seen.add(hash(text))
            lang = str(it.get('lang') or '')[:12].lower() or sub_lang(str(it.get('url') or ''), str(it.get('label') or ''))
            f = folder / f'sub{len(out)}.vtt'
            f.write_text(text, encoding='utf-8')
            out.append((str(f), lang, str(it.get('label') or '')[:60]))
        # Subtitle files seen on the network, from any frame: a player inside a frame from another site
        # fetches them where the page's own script can't see its tracks.
        for url in list(getattr(self.net, 'subs', []) or [])[:40]:
            if len(out) >= 12:
                break
            text = _as_vtt(self._fetch_text(url, self.net.sub_headers.get(url)))
            if not text or hash(text) in seen or _is_thumbnail_track(text):
                continue
            seen.add(hash(text))
            lang = sub_lang(url)
            f = folder / f'sub{len(out)}.vtt'
            f.write_text(text, encoding='utf-8')
            out.append((str(f), lang, ''))
        if out:
            lg.info('[%s] collected %d subtitle track(s): %s', self.tag, len(out), ', '.join(o[1] for o in out))
        return out

    def _fetch_text(self, url: str, sent: dict | None = None) -> str | None:
        import urllib.request
        if not url.startswith(('http://', 'https://')):
            return None
        try:
            headers = {'Referer': core.referer_for(url, self.page), 'User-Agent': (self.status or {}).get('ua') or 'Mozilla/5.0'}
            headers.update({k: v for k, v in (sent or {}).items() if v})  # what the player itself sent wins
            req = urllib.request.Request(url, headers=headers)
            with careful_opener().open(req, timeout=15) as r:
                data = r.read(4_000_000)
            return data.decode('utf-8-sig', 'replace')
        except Exception as e:
            lg.debug('[%s] subtitle file %s not fetched: %s', self.tag, url[:200], e)
            return None


_LANG_WORDS = {'english': 'en', 'spanish': 'es', 'espanol': 'es', 'french': 'fr', 'francais': 'fr', 'german': 'de',
               'deutsch': 'de', 'italian': 'it', 'portuguese': 'pt', 'russian': 'ru', 'japanese': 'ja', 'korean': 'ko',
               'chinese': 'zh', 'arabic': 'ar', 'turkish': 'tr', 'indonesian': 'id', 'vietnamese': 'vi', 'thai': 'th',
               'polish': 'pl', 'dutch': 'nl', 'hindi': 'hi'}
_LANG_CODES = {'en', 'eng', 'es', 'spa', 'fr', 'fre', 'fra', 'de', 'ger', 'deu', 'it', 'ita', 'pt', 'por', 'ru', 'rus',
               'ja', 'jpn', 'ko', 'kor', 'zh', 'chi', 'zho', 'ar', 'ara', 'tr', 'tur', 'id', 'ind', 'vi', 'vie', 'th',
               'tha', 'pl', 'pol', 'nl', 'dut', 'nld', 'hi', 'hin'}


def sub_lang(url: str, label: str = '') -> str:
    """A subtitle file's language, guessed from its name or label ("en", "english"); "und" if unknown."""
    import re
    from urllib.parse import unquote, urlsplit
    text = (label + ' ' + unquote(urlsplit(url).path if '://' in url else url)).lower()
    for word, code in _LANG_WORDS.items():
        if re.search(r'(?<![a-z])' + word + r'(?![a-z])', text):
            return code
    for tok in reversed(re.split(r'[^a-z]+', re.sub(r'\.(vtt|srt)$', '', text))):
        if tok in _LANG_CODES:
            return tok
    m = re.search(r'(?<![a-z])([a-z]{2})-[a-z]{2}(?![a-z])', text)
    if m and m.group(1) in _LANG_CODES:
        return m.group(1)
    return 'und'


def _is_thumbnail_track(vtt: str) -> bool:
    """True for a preview-thumbnail track: WebVTT whose cues name images, not words to show."""
    import re
    cues = [ln.strip() for ln in vtt.split('\n') if ln.strip() and '-->' not in ln and not ln.startswith('WEBVTT')
            and not ln.strip().isdigit()]
    if not cues:
        return True
    pics = sum(1 for c in cues if re.search(r'#xywh=|\.(jpe?g|png|webp|gif)(\?|#|$)', c, re.I))
    return pics >= max(1, len(cues) // 2)


def _as_vtt(text) -> str | None:
    """WebVTT text from a WebVTT or SRT file; None if it's neither (an error page, a playlist...)."""
    import re
    if not isinstance(text, str):
        return None
    text = text.replace('\r\n', '\n').replace('\r', '\n').lstrip('\ufeff \n')
    if not re.search(r'\d{1,2}:\d{2}[.,]\d{3}\s*-->\s*(\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{3}', text):
        return None
    if text.startswith('WEBVTT'):
        return text
    # SRT: commas in the times become dots
    text = re.sub(r'(\d{2}:\d{2}:\d{2}),(\d{3})', r'\1.\2', text)
    return 'WEBVTT\n\n' + text


def _set_noactivate(form, on: bool):
    import ctypes
    hwnd = form.Handle.ToInt32()
    st = ctypes.windll.user32.GetWindowLongW(hwnd, -20)
    st = st | 0x08000000 if on else st & ~0x08000000
    ctypes.windll.user32.SetWindowLongW(hwnd, -20, st)


class BrowserGrabber:
    """core.Downloader calls this when yt-dlp gives up on a link."""

    def open(self, url, job, tmp, report, cancelled) -> Session:
        s = Session(url, job, tmp, report, cancelled)
        try:
            s.open()
        except BaseException:
            s.close()   # a page that didn't load, or a cancel while it loaded: its hidden window goes too
            raise
        return s
