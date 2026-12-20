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
import re
import threading
import time
from pathlib import Path
from urllib.parse import urlparse

import applog
import core

lg = applog.get('recorder')
OFFSCREEN = (-20000, -20000)
SNIFF_SECONDS = 20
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
}


SEGMENT = re.compile(r'(seg|chunk|frag|init)[-_]?\d|\.m4s|\.ts(\?|$)|range=|bytes=', re.I)
FILE_EXT = re.compile(r'\.(mp4|m4v|webm|mov|flv|mkv)(\?|#|$)', re.I)


def media_kind(url: str, content_type: str = '') -> str | None:
    """What a response the page fetched is, going by its address and its declared type: 'hls' or 'dash'
    (a playlist that lists the video's pieces), 'file' (a whole video file), or None (anything else,
    including the individual pieces of a stream)."""
    low, kind = url.lower().split('#')[0], (content_type or '').lower()
    path = low.split('?')[0]
    if 'mpegurl' in kind or path.endswith('.m3u8'):
        return 'hls'
    if 'dash+xml' in kind or path.endswith('.mpd'):
        return 'dash'
    if 'mp2t' in kind or SEGMENT.search(low):
        return None
    if FILE_EXT.search(low) or kind.startswith('video/'):
        return 'file'
    return None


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
        getattr(lg, level if level in ('debug', 'info', 'warning', 'error') else 'info')('[page %s] %s', self._s.tag, msg)

    def rec_chunk(self, seq, data):
        self._s.chunk(int(seq), data)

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
        self.loads = 0
        self.recording = False
        self.state = None
        self.state_at = 0.0
        self.started = None
        self.done = None
        self.status = {}
        self.part = tmp / 'recording.part'
        self.next_seq = 0
        self.pending: dict[int, bytes] = {}
        self.chunk_lock = threading.Lock()
        self.script = (core.resource_dir() / 'ui' / 'recorder.js').read_text(encoding='utf-8')
        self.muted = False
        # what the whole window fetched, embedded frames included: address -> (kind, headers to ask for it with)
        self.net: dict[str, tuple[str, dict]] = {}
        self.watching = False
        self.reloaded = False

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

    def close(self):
        w, self.window = self.window, None
        self.net.clear()  # what the player asked for is forgotten with the job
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
        """One response the window received, in any frame. Keeps the ones that are a video or a playlist."""
        try:
            req, resp = args.Request, args.Response
            url = str(req.Uri)
            if not url.startswith(('http://', 'https://')) or url in self.net or int(resp.StatusCode) not in (200, 206):
                return
            ctype = str(resp.Headers.GetHeader('Content-Type')) if resp.Headers.Contains('Content-Type') else ''
            kind = media_kind(url, ctype)
            if not kind:
                return
            headers = {}
            for name in core.SAFE_HEADERS:  # never cookies or logins
                if req.Headers.Contains(name):
                    headers[name] = str(req.Headers.GetHeader(name))
            if headers.get('Referer'):
                headers['Referer'] = core.referer_for(url, headers['Referer'])
            self.net[url] = (kind, headers)
            lg.info('[%s] the window fetched a %s: %s (asked for from %s)', self.tag,
                    {'hls': 'playlist', 'dash': 'playlist', 'file': 'video file'}[kind], url[:300], headers.get('Referer', '?')[:200])
        except Exception:
            lg.debug('[%s] could not read a response', self.tag, exc_info=True)

    @property
    def link_headers(self) -> dict:
        return {u: h for u, (_k, h) in list(self.net.items())}

    @property
    def link_kinds(self) -> dict:
        return {u: k for u, (k, _h) in list(self.net.items())}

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

    # ------------------------------------------------------------ step 1: get it playing, collect links
    def sniff(self):
        """Gets the video playing. Returns (direct links found, last status)."""
        found: list[str] = []
        st = {}
        start = time.monotonic()
        rnd = 0
        played_at = None
        went_iframe = False
        seen_at = None
        while time.monotonic() - start < SNIFF_SECONDS:
            self.report(None, 'Looking for the video on the page.' if rnd < 3 else
                        'Trying to start the video without clicking on any ad traps.')
            st = self.js(f'window.__vg && window.__vg.kick({rnd})') or {}
            if not st:
                self.sleep(1)
                continue
            self.status = st
            if st.get('drm'):
                raise RecorderError('drm')
            for u in st.get('candidates') or []:
                if u not in found:
                    found.append(u)
                    lg.info('[%s] found media link: %s', self.tag, u[:300])
            for u in list(self.net):
                if u not in found:
                    found.append(u)
            if self.net and not st.get('videos'):
                # the player is in an embedded frame and its video's address is known: nothing more to wait for
                seen_at = seen_at or time.monotonic()
                if time.monotonic() - seen_at > 3:
                    break
            if not st.get('videos') and st.get('iframes') and rnd >= (8 if self.watching else 3) and not went_iframe and not self.net:
                went_iframe = True
                self.go(st['iframes'][0])
                rnd = 0
                continue
            if st.get('playing'):
                played_at = played_at or time.monotonic()
                if time.monotonic() - played_at > 2:
                    break
            rnd += 1
            self.sleep(1)
        lg.info('[%s] sniff done after %.0fs: playing=%s videos=%s links=%d popups-blocked=%s redirects=%d',
                self.tag, time.monotonic() - start, st.get('playing'), st.get('videos'), len(found),
                st.get('blocked'), self.redirects)
        return found, st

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

    def chunk(self, seq, data):
        raw = base64.b64decode(data)
        with self.chunk_lock:
            self.pending[seq] = raw
            with open(self.part, 'ab') as f:
                while self.next_seq in self.pending:
                    f.write(self.pending.pop(self.next_seq))
                    self.next_seq += 1

    def record(self):
        if not self.status.get('playing'):
            self.ask_user_to_play()
        self.recording = True
        self.finished.clear()
        self.js('window.__vg.record().then(function (r) { window.pywebview.api.rec_started(r); })')
        dur = self.status.get('duration') or 0
        last_change = time.monotonic()
        last_seen = None
        while not self.finished.is_set():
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
        # wait for the last chunks to land
        info = self.done or {'error': 'closed', 'partial': True}
        want = info.get('chunks')
        end = time.monotonic() + 30
        while want is not None and self.next_seq < want and time.monotonic() < end:
            time.sleep(0.2)
        if info.get('error') == 'drm':
            self.part.unlink(missing_ok=True)
            raise RecorderError('drm')
        if not self.part.exists() or self.part.stat().st_size < 1024:
            raise RecorderError(info.get('error') or 'no-video')
        lg.info('[%s] recording saved: %s bytes, %s chunks', self.tag, self.part.stat().st_size, self.next_seq)
        return {'path': str(self.part), 'mime': info.get('mime') or (self.started or {}).get('mime') or '',
                'title': self.status.get('title') or '', 'duration': info.get('duration') or dur,
                'partial': bool(info.get('error')), 'error': info.get('error'), 'page': self.page}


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
            seen.add(hash(text))
            lang = str(it.get('lang') or '')[:12].lower() or 'und'
            f = folder / f'sub{n}.vtt'
            f.write_text(text, encoding='utf-8')
            out.append((str(f), lang, str(it.get('label') or '')[:60]))
        if out:
            lg.info('[%s] collected %d subtitle track(s): %s', self.tag, len(out), ', '.join(o[1] for o in out))
        return out

    def _fetch_text(self, url: str) -> str | None:
        import urllib.request
        if not url.startswith(('http://', 'https://')):
            return None
        try:
            req = urllib.request.Request(url, headers={'Referer': core.referer_for(url, self.page), 'User-Agent': (self.status or {}).get('ua') or 'Mozilla/5.0'})
            with urllib.request.urlopen(req, timeout=15) as r:
                data = r.read(4_000_000)
            return data.decode('utf-8-sig', 'replace')
        except Exception as e:
            lg.debug('[%s] subtitle file %s not fetched: %s', self.tag, url[:200], e)
            return None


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
        s.open()
        return s
