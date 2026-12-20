"""Basilisk 7's engine: the library, the download queue and the file actions.

Nothing here touches the window, so it can be tested on its own. yt-dlp is the copy in ./yt_dlp
(its full source, kept in this branch so it can be edited).
"""
import base64
import io
import json
import os
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path
from urllib.parse import urlparse

import applog

APP = 'Basilisk 7'
OLD_APP = 'Video Grabber'  # the name before build 8: its library, settings and logs are moved over once


def migrate_old_name():
    """Move %APPDATA%\\Video Grabber and %LOCALAPPDATA%\\Video Grabber to the Basilisk 7 names (once)."""
    for var in ('APPDATA', 'LOCALAPPDATA'):
        base = os.environ.get(var)
        if not base:
            continue
        old, new = Path(base) / OLD_APP, Path(base) / APP
        if old.is_dir() and not new.exists():
            try:
                old.rename(new)
            except OSError:
                pass  # in use or no permission: start fresh rather than fail to open


sys.path.insert(0, str(Path(getattr(sys, '_MEIPASS', Path(__file__).resolve().parent))))  # use ./yt_dlp
NO_WINDOW = 0x08000000 if os.name == 'nt' else 0  # keeps ffmpeg from flashing a console window

VIDEO_EXTS = {'.mp4', '.m4v', '.mov', '.mkv', '.webm', '.avi', '.flv', '.ogv', '.ts', '.wmv'}
AUDIO_EXTS = {'.mp3', '.m4a', '.mka', '.opus', '.ogg', '.flac', '.wav', '.aac'}
IMAGE_EXTS = ('*.jpg', '*.jpeg', '*.png', '*.webp', '*.bmp', '*.gif')

# Download choices shown in the quality picker (key -> label).
QUALITIES = {'best': 'Best quality', '2160': '4K', '1440': '1440p', '1080': '1080p', '720': '720p', '480': '480p', 'audio': 'Audio only (MP3)'}
THEMES = ('midnight', 'dark', 'forest', 'violet', 'light')
# Window colour shown before the page paints (must match --bg in ui/style.css).
THEME_BACKGROUNDS = {'midnight': '#111318', 'dark': '#0e0e0e', 'forest': '#1b2a1b', 'violet': '#15121d', 'light': '#f3f5f7'}


def format_options(quality: str) -> dict:
    """yt-dlp options for one of the QUALITIES."""
    if quality == 'audio':
        return {
            'format': 'bestaudio/best',
            'postprocessors': [{'key': 'FFmpegExtractAudio', 'preferredcodec': 'mp3', 'preferredquality': '0'}],
        }
    # Highest resolution up to the cap first; at the same resolution, the most compatible codecs
    # (H.264 + AAC in MP4 plays and shows a thumbnail everywhere in Windows).
    res = 'res' if quality == 'best' else f'res:{int(quality)}'
    # Windows can't play Ogg video out of the box, so only take it when there's nothing else.
    return {'format': 'bv*[ext!=ogv]+ba/b[ext!=ogv]/bv*+ba/b',
            'format_sort': [res, 'vcodec:h264', 'acodec:aac'], 'merge_output_format': 'mp4'}



def resource_dir() -> Path:
    return Path(getattr(sys, '_MEIPASS', Path(__file__).resolve().parent))


def data_dir() -> Path:
    base = os.environ.get('APPDATA') or os.path.join(os.path.expanduser('~'), '.config')
    p = Path(base) / APP
    p.mkdir(parents=True, exist_ok=True)
    return p


def temp_dir() -> Path:
    base = os.environ.get('LOCALAPPDATA') or os.path.join(os.path.expanduser('~'), '.cache')
    p = Path(base) / APP / 'temp'
    p.mkdir(parents=True, exist_ok=True)
    return p


def tool(name: str) -> str:
    """The bundled ffmpeg/ffprobe/deno, or one on PATH when running from source."""
    exe = name + ('.exe' if os.name == 'nt' else '')
    p = resource_dir() / 'bin' / exe
    return str(p) if p.exists() else (shutil.which(name) or name)


def default_folder() -> str:
    home = Path(os.path.expanduser('~'))
    for p in (home / 'Videos', home / 'Downloads', home):
        if p.is_dir():
            return str(p)
    return str(home)


def run(cmd, timeout=600):
    return subprocess.run(cmd, capture_output=True, text=True, encoding='utf-8', errors='replace',
                          timeout=timeout, creationflags=NO_WINDOW)


def clean_name(name: str) -> str:
    """A title that's safe as a Windows file name."""
    name = re.sub(r'[<>:"/\\|?*\x00-\x1f]', '', name).strip().rstrip('.')
    if name.upper() in {'CON', 'PRN', 'AUX', 'NUL', *(f'COM{i}' for i in range(1, 10)), *(f'LPT{i}' for i in range(1, 10))}:
        name = '_' + name
    return name[:180]


# ---------------------------------------------------------------- thumbnails

THUMB_SIZE = (480, 270)


def save_thumb(image_bytes: bytes, entry_id: str) -> tuple[Path, Path] | None:
    """Saves a library-sized copy and a full-size JPEG (for putting in the video file).
    Returns (small, full) or None if the bytes aren't an image."""
    from PIL import Image, ImageOps
    try:
        img = Image.open(io.BytesIO(image_bytes))
        img = ImageOps.exif_transpose(img)
        if img.mode in ('RGBA', 'LA', 'P'):
            img = img.convert('RGBA')
            bg = Image.new('RGB', img.size, (0, 0, 0))
            bg.paste(img, mask=img.split()[-1])
            img = bg
        img = img.convert('RGB')
    except Exception:
        return None
    d = data_dir() / 'thumbs'
    d.mkdir(exist_ok=True)
    full = d / f'{entry_id}.full.jpg'
    big = img.copy()
    big.thumbnail((1920, 1920))
    big.save(full, 'JPEG', quality=92)
    small = d / f'{entry_id}.jpg'
    img.thumbnail(THUMB_SIZE)
    img.save(small, 'JPEG', quality=85)
    return small, full


def frame_from_video(path: str, duration: float | None) -> bytes | None:
    """A still from 10% into the video, for sites with no thumbnail."""
    at = max(0.0, (duration or 10) * 0.1)
    out = temp_dir() / f'frame-{uuid.uuid4().hex}.jpg'
    try:
        run([tool('ffmpeg'), '-y', '-v', 'error', '-ss', f'{at:.2f}', '-i', path, '-frames:v', '1', str(out)], 120)
        return out.read_bytes() if out.exists() and out.stat().st_size else None
    except Exception:
        return None
    finally:
        out.unlink(missing_ok=True)


def probe(path: str) -> dict:
    r = run([tool('ffprobe'), '-v', 'error', '-show_entries',
             'format=duration:stream=index,codec_type:stream_disposition=attached_pic', '-of', 'json', path], 60)
    try:
        return json.loads(r.stdout or '{}')
    except ValueError:
        return {}


def embed_cover(path: str, jpg: str) -> str | None:
    """Puts the picture into the file as its cover (what Windows Explorer shows as its thumbnail).
    Returns None on success, or a short reason it couldn't."""
    p = Path(path)
    ext = p.suffix.lower()
    info = probe(path)
    streams = info.get('streams') or []
    pics = [s['index'] for s in streams if (s.get('disposition') or {}).get('attached_pic')]
    tmp = p.with_name(p.stem + '.vg-tmp' + p.suffix)
    base = [tool('ffmpeg'), '-y', '-v', 'error', '-i', path]
    if ext in ('.mp4', '.m4v', '.mov', '.m4a'):
        videos = [s for s in streams if s.get('codec_type') == 'video' and s['index'] not in pics]
        cmd = base + ['-i', jpg, '-map', '0', '-map', '-0:d?']
        for i in pics:
            cmd += ['-map', f'-0:{i}']
        cmd += ['-map', '1', '-c', 'copy', f'-disposition:v:{len(videos)}', 'attached_pic', '-map_metadata', '0', str(tmp)]
    elif ext in ('.mkv', '.mka'):
        cmd = base + ['-map', '0', '-map', '-0:t?']
        for i in pics:
            cmd += ['-map', f'-0:{i}']
        cmd += ['-c', 'copy', '-attach', jpg, '-metadata:s:t:0', 'mimetype=image/jpeg',
                '-metadata:s:t:0', 'filename=cover.jpg', '-map_metadata', '0', str(tmp)]
    elif ext == '.mp3':
        cmd = base + ['-i', jpg, '-map', '0:a', '-map', '1', '-c', 'copy', '-id3v2_version', '3',
                      '-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)',
                      '-disposition:v', 'attached_pic', '-map_metadata', '0', str(tmp)]
    else:
        return f'{ext or "This"} files can\'t hold a thumbnail, so it only shows here in the library.'
    try:
        r = run(cmd)
        if r.returncode != 0 or not tmp.exists() or tmp.stat().st_size == 0:
            raise RuntimeError(r.stderr.strip().splitlines()[-1] if r.stderr.strip() else 'ffmpeg failed')
        st = p.stat()
        os.replace(tmp, p)
        os.utime(p, (st.st_atime, st.st_mtime))
        return None
    except PermissionError:
        return 'The file is open in another program. Close it and try again.'
    except Exception as e:
        return f'Couldn\'t put the thumbnail in the file ({e}). It still shows here in the library.'
    finally:
        tmp.unlink(missing_ok=True)


# ---------------------------------------------------------------- library

class Library:
    def __init__(self):
        self.file = data_dir() / 'library.json'
        self.lock = threading.RLock()
        self._thumb_cache = {}
        try:
            data = json.loads(self.file.read_text('utf-8'))
        except (OSError, ValueError):
            data = {}
        self.entries: list[dict] = data.get('entries', [])
        self.settings: dict = data.get('settings', {})
        if not self.settings.get('folder') or not Path(self.settings['folder']).is_dir():
            self.settings['folder'] = default_folder()
        if self.settings.get('quality') not in QUALITIES:
            self.settings['quality'] = 'best'
        if self.settings.get('theme') not in THEMES:
            self.settings['theme'] = 'midnight'

    def save(self):
        with self.lock:
            tmp = self.file.with_suffix('.tmp')
            tmp.write_text(json.dumps({'entries': self.entries, 'settings': self.settings}, indent=1), 'utf-8')
            os.replace(tmp, self.file)

    def get(self, entry_id):
        with self.lock:
            return next((e for e in self.entries if e['id'] == entry_id), None)

    def add(self, entry: dict) -> dict:
        """Adds a finished download; the same file downloaded again replaces its old entry."""
        with self.lock:
            norm = os.path.normcase(os.path.abspath(entry['path']))
            old = next((e for e in self.entries if os.path.normcase(os.path.abspath(e['path'])) == norm), None)
            if old:
                self.entries.remove(old)
                if old['id'] != entry['id']:
                    self.drop_thumbs(old['id'])
            self.entries.insert(0, entry)
            self.save()
            return entry

    def drop_thumbs(self, entry_id):
        for n in (f'{entry_id}.jpg', f'{entry_id}.full.jpg'):
            (data_dir() / 'thumbs' / n).unlink(missing_ok=True)
        self._thumb_cache.pop(entry_id, None)

    def thumb_uri(self, entry_id) -> str | None:
        f = data_dir() / 'thumbs' / f'{entry_id}.jpg'
        try:
            mt = f.stat().st_mtime
        except OSError:
            return None
        hit = self._thumb_cache.get(entry_id)
        if hit and hit[0] == mt:
            return hit[1]
        uri = 'data:image/jpeg;base64,' + base64.b64encode(f.read_bytes()).decode()
        self._thumb_cache[entry_id] = (mt, uri)
        return uri

    def view(self, e: dict) -> dict:
        """An entry as the window shows it."""
        p = Path(e['path'])
        exists = p.is_file()
        return {**e, 'name': p.name, 'folder': str(p.parent), 'exists': exists,
                'size': p.stat().st_size if exists else e.get('size'), 'thumb': self.thumb_uri(e['id'])}


# ---------------------------------------------------------------- downloads

lg = applog.get('core')

# yt-dlp errors that mean "this page isn't something yt-dlp understands": try the hidden browser instead.
BROWSER_FALLBACK = re.compile(r'Unsupported URL|No video formats found|Unable to extract|HTTP Error 40[13]|'
                              r'Cloudflare|captcha|not a video|no suitable|Unable to download webpage', re.I)


class Cancelled(Exception):
    pass


class Downloader:
    """Downloads one link at a time, in order, on a background thread.
    emit(event) is called with {'type': 'job', 'job': {...}}, {'type': 'job_done', 'id': ...}
    and {'type': 'added', 'entry': {...}}."""

    browser = None  # set by app.py: a recorder.BrowserGrabber for links yt-dlp can't handle

    def __init__(self, library: Library, emit):
        self.lib = library
        self.emit = emit
        self.jobs: dict[str, dict] = {}
        self.order: list[str] = []
        self.q: queue.Queue = queue.Queue()
        self.lock = threading.Lock()
        threading.Thread(target=self._worker, daemon=True).start()
        # Leftovers from a run that was closed mid-download.
        shutil.rmtree(temp_dir(), ignore_errors=True)

    # ---- called from the window
    def add(self, url: str, quality: str | None = None) -> dict:
        quality = quality if quality in QUALITIES else self.lib.settings.get('quality', 'best')
        job = {'id': uuid.uuid4().hex, 'url': url, 'quality': quality, 'title': url, 'thumb_url': None, 'status': 'queued',
               'percent': 0.0, 'detail': 'Waiting…', 'error': None, 'done_count': 0}
        with self.lock:
            self.jobs[job['id']] = job
            self.order.append(job['id'])
        self._send(job)
        self.q.put(job['id'])
        return job

    def cancel(self, job_id):
        job = self.jobs.get(job_id)
        if not job:
            return
        job['cancel'] = True
        if job['status'] in ('queued', 'error'):
            self._finish(job)

    def retry(self, job_id):
        job = self.jobs.get(job_id)
        if job and job['status'] == 'error':
            self._finish(job)
            self.add(job['url'], job.get('quality'))

    def list(self):
        with self.lock:
            return [self._public(self.jobs[i]) for i in self.order if i in self.jobs]

    # ---- internals
    @staticmethod
    def _public(job):
        return {k: v for k, v in job.items() if not k.startswith('_') and k != 'cancel'}

    def _send(self, job, force=True):
        now = time.monotonic()
        if not force and now - job.get('_last', 0) < 0.15:
            return
        job['_last'] = now
        self.emit({'type': 'job', 'job': self._public(job)})

    def _finish(self, job):
        with self.lock:
            self.jobs.pop(job['id'], None)
            if job['id'] in self.order:
                self.order.remove(job['id'])
        self.emit({'type': 'job_done', 'id': job['id']})

    def _worker(self):
        while True:
            job = self.jobs.get(self.q.get())
            if not job or job.get('cancel'):
                continue
            tmp = temp_dir() / job['id']
            tag = job['id'][:8]
            started = time.monotonic()
            lg.info('[%s] job start: %s (quality %s)', tag, job['url'], job.get('quality'))
            try:
                try:
                    self._download(job, tmp)
                except Exception as e:
                    if job.get('cancel') or isinstance(e, Cancelled) or job['done_count'] or not self.browser \
                            or not BROWSER_FALLBACK.search(str(e)):
                        raise
                    lg.warning('[%s] yt-dlp can\'t handle this page (%s): trying the hidden browser', tag, applog.short(e, 300))
                    self._via_browser(job, tmp)
                if job['status'] != 'error':  # a playlist with some failures keeps its card up until ✕
                    self._finish(job)
                lg.info('[%s] job finished in %.1fs: %s saved, status %s', tag, time.monotonic() - started,
                        job['done_count'], job['status'])
            except Cancelled:
                lg.info('[%s] job cancelled', tag)
                self._finish(job)
            except Exception as e:  # shown on the card, with Retry
                if job.get('cancel'):
                    lg.info('[%s] job cancelled (%s)', tag, applog.short(e))
                    self._finish(job)
                else:
                    lg.error('[%s] job failed: %s', tag, e, exc_info=True)
                    job.update(status='error', error=self._nice_error(str(e)), detail='')
                    self._send(job)
            finally:
                shutil.rmtree(tmp, ignore_errors=True)

    @staticmethod
    def _nice_error(msg: str) -> str:
        msg = re.sub(r'\x1b\[[0-9;]*m', '', msg)
        msg = re.sub(r'^(ERROR:\s*)+', '', msg.strip())
        if 'Unsupported URL' in msg:
            return 'This site isn\'t supported, or the link doesn\'t point to a video.'
        if 'is not a valid URL' in msg:
            return 'That doesn\'t look like a link.'
        if re.search(r'Sign in|logged-in|login|cookies', msg, re.I):
            return 'This video needs you to be signed in to the site. ' + msg
        if 'HTTP Error 404' in msg:
            return 'The video wasn\'t found (it may be private or deleted).'
        return msg[:400]

    def _download(self, job, tmp: Path, url: str | None = None, extra: dict | None = None):
        import yt_dlp
        from yt_dlp.postprocessor.common import PostProcessor
        from yt_dlp.utils import DownloadCancelled

        downloader = self
        errors: list[str] = []

        def check():
            if job.get('cancel'):
                raise DownloadCancelled()

        def on_progress(d):
            check()
            info = d.get('info_dict') or {}
            self._describe(job, info)
            if d['status'] == 'downloading':
                done = d.get('downloaded_bytes') or 0
                total = d.get('total_bytes') or d.get('total_bytes_estimate')
                if not total and d.get('fragment_count'):
                    pct = 100.0 * (d.get('fragment_index') or 0) / d['fragment_count']
                else:
                    pct = 100.0 * done / total if total else 0.0
                parts = []
                if job.get('_two'):  # best video and best audio come down separately, then get joined
                    parts.append('Audio' if info.get('vcodec') == 'none' else 'Video')
                if d.get('speed'):
                    parts.append(f'{human_size(d["speed"])}/s')
                if d.get('eta') is not None:
                    parts.append(f'{human_time(d["eta"])} left')
                if total:
                    parts.append(f'{human_size(done)} of {human_size(total)}')
                job.update(status='downloading', percent=round(min(pct, 100.0), 1), detail=' · '.join(parts))
                self._send(job, force=False)

        def on_pp(d):
            check()
            if d['status'] == 'started' and d.get('postprocessor') not in ('MoveFiles', 'Record', 'Hook'):
                detail = 'Converting to MP3…' if d.get('postprocessor') == 'ExtractAudio' else 'Finishing up…'
                job.update(status='processing', percent=100.0, detail=detail)
                self._send(job)

        class RecordPP(PostProcessor):
            def run(self, info):
                downloader._record(job, info, self._downloader)
                return [], info

        def describe_selected(info):
            self._describe(job, info)
            self._send(job)

        opts = {
            'paths': {'home': self.lib.settings['folder'], 'temp': str(tmp)},
            'outtmpl': {'default': '%(title).150B.%(ext)s'},
            'windowsfilenames': True,
            'noplaylist': True,
            'ignoreerrors': 'only_download',
            'quiet': True, 'noprogress': True, 'verbose': True,
            'logger': applog.YtdlpLog(job['id'], errors),
            'progress_hooks': [on_progress],
            'postprocessor_hooks': [on_pp],
            'ffmpeg_location': tool('ffmpeg'),
            'js_runtimes': {'deno': {'path': tool('deno')}},
        }
        opts.update(format_options(job.get('quality', 'best')))
        opts.update(extra or {})
        job.update(status='downloading', detail='Getting video info…')
        self._send(job)
        with yt_dlp.YoutubeDL(opts) as ydl:
            ydl.add_post_processor(RecordPP(), when='after_move')
            ydl.add_post_processor(_Hook(describe_selected), when='pre_process')
            ydl.extract_info(url or job['url'], download=True)
        if job.get('cancel'):
            raise Cancelled()
        if errors and not job['done_count']:
            raise RuntimeError(errors[-1])
        if errors:
            job.update(status='error', detail='',
                       error=f'{job["done_count"]} downloaded, {len(errors)} failed: {self._nice_error(errors[-1])}')
            self._send(job)

    # ---- pages yt-dlp can't read: play them in a hidden browser window (see recorder.py)
    def _via_browser(self, job, tmp: Path):
        import recorder
        tag = job['id'][:8]
        host = (urlparse(job['url']).hostname or '').removeprefix('www.')
        job.update(status='downloading', percent=0.0, error=None, detail='Opening the page in the background…', _site=host)
        self._send(job)

        def report(pct, detail):
            if pct is not None:
                job['percent'] = round(pct, 1)
            job.update(status='downloading', detail=detail)
            self._send(job, force=False)

        session = self.browser.open(job['url'], job, tmp / 'browser', report, lambda: bool(job.get('cancel')))
        try:
            links, st = session.sniff()
            title = re.sub(r'\s+', ' ', st.get('title') or '').strip() or host or 'Recording'
            job.update(title=title, _title=title)
            self._send(job)
            # 1) A direct link the page loaded: yt-dlp downloads it at full speed and quality.
            if self._try_links(job, tmp, links, st, session.page):
                return
            # 2) Record it as it plays.
            job.update(status='downloading', percent=0.0, detail='Starting the recording…')
            self._send(job)
            result = session.record()
        except recorder.RecorderError as e:
            lg.warning('[%s] browser grab failed: %s', tag, e)
            raise RuntimeError(str(e)) from None
        finally:
            session.close()
        self._finish_recording(job, result)
        if result.get('partial') and result.get('error'):
            job.update(status='error', detail='', error='Saved what was recorded, but: ' + recorder.FRIENDLY.get(
                result['error'], result['error']))
            self._send(job)

    def _try_links(self, job, tmp, links, st, page) -> bool:
        tag = job['id'][:8]
        rank = {'.m3u8': 0, '.mpd': 1}
        links = [u for u in links if u.startswith(('http://', 'https://'))]
        links.sort(key=lambda u: next((v for k, v in rank.items() if k in u.lower()), 2))
        dur = st.get('duration') or 0

        def same_video(info, *, incomplete=False):  # skips ads and previews: their length doesn't match
            d = info.get('duration')
            if dur > 0 and d and abs(d - dur) > max(5, dur * 0.1):
                return f'{d:.0f}s long, the page\'s video is {dur:.0f}s'
            return None

        headers = {'Referer': page}
        if st.get('ua'):
            headers['User-Agent'] = st['ua']
        for i, link in enumerate(links[:4]):
            if job.get('cancel'):
                raise Cancelled()
            lg.info('[%s] trying the direct link %d: %s', tag, i + 1, link[:300])
            try:
                self._download(job, tmp / f'link{i}', url=link, extra={
                    'http_headers': headers, 'match_filter': same_video,
                    'outtmpl': {'default': clean_name(job['_title'])[:150] + '.%(ext)s'}})
            except Cancelled:
                raise
            except Exception as e:
                if job.get('cancel'):
                    raise Cancelled()
                lg.info('[%s] direct link %d didn\'t work: %s', tag, i + 1, applog.short(e, 300))
                continue
            if job['done_count']:
                lg.info('[%s] got it from the direct link, no recording needed', tag)
                return True
        return False

    def _finish_recording(self, job, result: dict):
        """Turns the browser's recording (WebM/MP4 straight from MediaRecorder) into a normal MP4 or MP3."""
        tag = job['id'][:8]
        src = result['path']
        audio = job.get('quality') == 'audio'
        folder = Path(self.lib.settings['folder'])
        folder.mkdir(parents=True, exist_ok=True)
        base = clean_name(job.get('_title') or 'Recording') or 'Recording'
        ext = '.mp3' if audio else '.mp4'
        out = folder / (base + ext)
        n = 2
        while out.exists():
            out = folder / f'{base} ({n}){ext}'
            n += 1
        job.update(status='processing', percent=100.0, detail='Converting to MP3…' if audio else 'Saving the video…')
        self._send(job)
        ff = [tool('ffmpeg'), '-y', '-v', 'error', '-fflags', '+genpts', '-i', src]
        mime = (result.get('mime') or '').lower()
        r = run([tool('ffprobe'), '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name',
                 '-of', 'csv=p=0', src], 120)
        vcodec = (r.stdout or '').strip().lower()
        lg.info('[%s] recording is %s (%s), %s', tag, vcodec or '?', mime, human_size(os.path.getsize(src)))
        attempts = []
        if audio:
            attempts.append(ff + ['-vn', '-c:a', 'libmp3lame', '-q:a', '0', str(out)])
        else:
            if vcodec == 'h264':
                attempts.append(ff + ['-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', str(out)])
            attempts.append(ff + ['-c:v', 'libx264', '-preset', 'veryfast', '-crf', '18', '-pix_fmt', 'yuv420p',
                                  '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', str(out)])
        for cmd in attempts:
            lg.info('[%s] ffmpeg %s', tag, ' '.join(cmd[4:]))
            r = run(cmd, 6 * 3600)
            if r.returncode == 0 and out.exists() and out.stat().st_size > 1024:
                break
            lg.warning('[%s] ffmpeg failed (%s): %s', tag, r.returncode, (r.stderr or '')[-1500:])
            out.unlink(missing_ok=True)
        else:
            raise RuntimeError('The recording couldn\'t be saved as ' + ext[1:].upper() + '.')
        try:
            dur = float(probe(str(out)).get('format', {}).get('duration') or 0) or result.get('duration')
        except (TypeError, ValueError):
            dur = result.get('duration')
        self._record(job, {'filepath': str(out), 'title': job.get('_title'), 'webpage_url': job['url'],
                           'duration': round(dur) if dur else None}, None)

    def _describe(self, job, info):
        title = job.get('_title') or info.get('title') or info.get('fulltitle')
        if title:
            job['title'] = title
        if info.get('thumbnail'):
            job['thumb_url'] = info['thumbnail']
        if info.get('playlist_count') or info.get('n_entries'):
            job['index'] = info.get('playlist_index')
            job['count'] = info.get('n_entries') or info.get('playlist_count')
        job['_two'] = len(info.get('requested_formats') or []) > 1 or job.get('_two', False)

    def _record(self, job, info, ydl):
        path = info.get('filepath') or info.get('_filename')
        if not path or not os.path.exists(path):
            return
        entry = {
            'id': uuid.uuid4().hex,
            'title': job.get('_title') or info.get('title') or Path(path).stem,
            'url': job['url'] if job.get('_title') else (info.get('webpage_url') or job['url']),
            'path': os.path.abspath(path),
            'site': job.get('_site') or info.get('extractor_key') or '',
            'uploader': info.get('uploader') or info.get('channel') or '',
            'duration': info.get('duration'),
            'added': time.strftime('%Y-%m-%d %H:%M'),
            'size': os.path.getsize(path),
        }
        job.update(status='processing', percent=100.0, detail='Adding thumbnail…')
        self._send(job)
        img = None
        if info.get('thumbnail'):
            try:
                img = ydl.urlopen(info['thumbnail']).read()
            except Exception:
                img = None
        saved = save_thumb(img, entry['id']) if img else None
        if not saved:
            frame = frame_from_video(path, info.get('duration'))
            saved = save_thumb(frame, entry['id']) if frame else None
        if saved:
            embed_cover(path, str(saved[1]))
            entry['size'] = os.path.getsize(path)
        self.lib.add(entry)
        lg.info('[%s] saved to library: %s (%s)', job['id'][:8], entry['path'], human_size(entry['size']))
        job['done_count'] += 1
        self.emit({'type': 'added', 'entry': self.lib.view(entry)})


class _Hook:
    """A tiny pre-process post-processor that reports the chosen video's title and thumbnail early."""

    def __new__(cls, fn):
        from yt_dlp.postprocessor.common import PostProcessor

        class HookPP(PostProcessor):
            def run(self, info):
                fn(info)
                return [], info
        return HookPP()


def human_size(n) -> str:
    n = float(n or 0)
    for unit in ('B', 'KB', 'MB', 'GB'):
        if n < 1024 or unit == 'GB':
            return f'{n:.0f} {unit}' if unit in ('B', 'KB') else f'{n:.1f} {unit}'
        n /= 1024
    return f'{n:.1f} TB'


def human_time(s) -> str:
    s = int(s or 0)
    if s >= 3600:
        return f'{s // 3600}:{s % 3600 // 60:02d}:{s % 60:02d}'
    return f'{s // 60}:{s % 60:02d}'
