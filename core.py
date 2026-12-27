"""Basilisk 7's engine: the library, the download queue and the file actions.

Nothing here touches the window, so it can be tested on its own. yt-dlp is the copy in ./yt_dlp
(its full source, kept in this branch so it can be edited).
"""
import base64
import concurrent.futures
import io
import itertools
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

THEMES = ('midnight', 'dark', 'forest', 'violet', 'light')
# Window colour shown before the page paints (must match --bg in ui/style.css).
THEME_BACKGROUNDS = {'midnight': '#111318', 'dark': '#0e0e0e', 'forest': '#1b2a1b', 'violet': '#15121d', 'light': '#f3f5f7'}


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


def efficiency_cores() -> int:
    """On a processor with two kinds of cores (Intel's P and E cores): the set of the slower, efficiency
    cores, as an affinity mask. 0 on any other processor."""
    if os.name != 'nt':
        return 0
    try:
        import ctypes
        k = ctypes.WinDLL('kernel32', use_last_error=True)
        need = ctypes.c_ulong(0)
        k.GetSystemCpuSetInformation(None, 0, ctypes.byref(need), None, 0)
        buf = ctypes.create_string_buffer(need.value)
        if not k.GetSystemCpuSetInformation(buf, need.value, ctypes.byref(need), None, 0):
            return 0
        data, pos, cores = buf.raw[:need.value], 0, []
        while pos + 20 <= len(data):
            size = int.from_bytes(data[pos:pos + 4], 'little')
            if size < 20:
                break
            group = int.from_bytes(data[pos + 12:pos + 14], 'little')
            if group == 0:
                cores.append((data[pos + 14], data[pos + 18]))  # (logical processor, efficiency class)
            pos += size
        classes = {c for _i, c in cores}
        if len(classes) < 2:
            return 0
        low = min(classes)
        mask = 0
        for i, c in cores:
            if c == low and i < 64:
                mask |= 1 << i
        return mask
    except Exception:
        lg.debug('could not read the kinds of processor cores', exc_info=True)
        return 0


def firmware_id() -> str:
    """The PC's BIOS version and date, as Windows reports them ('' elsewhere or if unknown). A BIOS update
    often carries processor fixes, so a crash seen under an older BIOS says little about the new one."""
    if os.name != 'nt':
        return os.environ.get('BASILISK_TEST_FIRMWARE', '')
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r'HARDWARE\DESCRIPTION\System\BIOS') as key:
            parts = []
            for name in ('BIOSVersion', 'BIOSReleaseDate'):
                try:
                    parts.append(str(winreg.QueryValueEx(key, name)[0]).strip())
                except OSError:
                    parts.append('')
        return ' '.join(x for x in parts if x)
    except OSError:
        return ''


def pin(proc, mask: int) -> bool:
    """Keeps a started program on the given processor cores."""
    try:
        import ctypes
        k = ctypes.WinDLL('kernel32', use_last_error=True)
        k.SetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
        return bool(k.SetProcessAffinityMask(int(proc._handle), mask))
    except Exception:
        return False


_TOOLS_OK: set = set()
_TOOLS_LOCK = threading.Lock()


def tools_blocked() -> str | None:
    """None when the app's own helper programs answer. Otherwise what to tell the user: an antivirus that is
    still inspecting (or has blocked) one of them makes every check and download hang without a word."""
    with _TOOLS_LOCK:
        for name, flag in (('ffmpeg', '-version'), ('ffprobe', '-version'), ('deno', '--version')):
            if name in _TOOLS_OK:
                continue
            started = time.monotonic()
            try:
                r = run([tool(name), flag], 25)
                if r.returncode != 0:
                    raise OSError(f'exit code {r.returncode}')
            except Exception as e:  # noqa: BLE001
                why = 'gave no answer in 25 seconds' if isinstance(e, subprocess.TimeoutExpired) else str(e)
                lg.warning('%s.exe can\'t be run: %s', name, why)
                return (f'{name}.exe, one of the app\'s own helper programs, can\'t be run ({why}). An antivirus is '
                        f'probably inspecting or blocking it. Add this folder to its exceptions, then try again: '
                        f'{Path(tool(name)).parent}')
            took = time.monotonic() - started
            if took > 3:
                lg.warning('%s.exe took %.1fs to answer: something on this PC is inspecting it', name, took)
            _TOOLS_OK.add(name)
    return None


def clean_name(name: str) -> str:
    """A title that's safe as a Windows file name."""
    name = re.sub(r'[<>:"/\\|?*\x00-\x1f]', '', name).strip().rstrip('. ')
    if name.split('.')[0].strip().upper() in RESERVED:   # Windows treats "CON.txt" as the device too
        name = '_' + name
    return name[:180].rstrip('. ')


RESERVED = {'CON', 'PRN', 'AUX', 'NUL', *(f'COM{i}' for i in range(1, 10)), *(f'LPT{i}' for i in range(1, 10))}
NAME_BYTES = 140   # a file name's stem, in UTF-8 bytes, leaving room for " (n)" under yt-dlp's 150-byte cut


def fit_name(stem: str, limit: int = NAME_BYTES) -> str:
    """The stem cut to limit UTF-8 bytes on a character boundary, so " (2)" added after it is never cut off
    again (yt-dlp cuts names by bytes: a title in Japanese is a third as many characters)."""
    b = stem.encode('utf-8')
    if len(b) <= limit:
        return stem
    return b[:limit].decode('utf-8', 'ignore').rstrip('. ')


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


def media_size(path: str) -> dict:
    """A video's picture size and frame rate, as the library shows them: {'width', 'height', 'fps'}, each
    None when it can't be read. Empty for a sound file."""
    if Path(path).suffix.lower() not in VIDEO_EXTS:
        return {}
    import boost
    try:
        i = boost.video_info(path)
    except boost.BoostError:   # ffprobe ran and found no picture: nothing to show, and nothing to try again
        return {'width': None, 'height': None, 'fps': None}
    except Exception:  # noqa: BLE001 - ffprobe couldn't run (blocked, timed out): measured another time
        lg.info('could not measure a library file just now', exc_info=True)
        return {}
    return {'width': i['width'] or None, 'height': i['height'] or None,
            'fps': round(float(i['fps']), 3) if i.get('fps') else None}


NUMBERED = re.compile(r'\s\((\d{1,3})\)$')   # "Name (2)": a copy's number (not a year like "(1999)")


def unnumbered(name: str) -> str:
    """The name without a copy's " (2)", so a copy of a copy is " (3)", not " (2) (2)"."""
    return NUMBERED.sub('', str(name or '')).strip() or str(name or '').strip()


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

# The only things copied from the hidden window's own requests onto a download. Cookies, logins and
# every other header stay in the window.
SAFE_HEADERS = ('Referer', 'Origin', 'User-Agent', 'Cookie')


def referer_for(target: str, referer: str) -> str:
    """The "which page asked" line to send to `target`: the page's address without anything after the "?"
    for the page's own site, and nothing but the site's name for any other site (what a browser does)."""
    try:
        r, t = urlparse(referer), urlparse(target)
        if r.scheme not in ('http', 'https') or not r.netloc:
            return ''
        if r.hostname != t.hostname:
            return f'{r.scheme}://{r.netloc}/'
        return f'{r.scheme}://{r.netloc}{r.path or "/"}'
    except Exception:
        return ''


class Library:
    def __init__(self):
        self.file = data_dir() / 'library.json'
        self.lock = threading.RLock()
        self._thumb_cache = {}
        self._backed = False
        data = self._load()
        self.entries: list[dict] = data.get('entries', [])
        self.settings: dict = data.get('settings', {})
        if not self.settings.get('folder') or not Path(self.settings['folder']).is_dir():
            self.settings['folder'] = default_folder()
        self.settings.pop('quality', None)  # replaced by the picker in build 8
        if self.settings.get('theme') not in THEMES:
            self.settings['theme'] = 'midnight'

    def _load(self) -> dict:
        """The saved library. One that can't be read now (held open by a virus scanner or a sync tool) is
        tried again for a few seconds; one that is damaged is kept aside as library.json.bad, and the last
        good copy (library.json.bak) is used, so a bad start never saves an empty library over yours."""
        for n in range(10):
            try:
                text = self.file.read_text('utf-8')
                break
            except FileNotFoundError:
                text = None
                break
            except OSError:
                if n == 9:
                    raise   # better no app than an empty library saved over the real one
                time.sleep(0.5)
        for src, text in ((self.file, text), (self.file.with_suffix('.json.bak'), None)):
            try:
                if text is None:
                    text = src.read_text('utf-8') if src.is_file() else None
                if text is None:
                    continue
                data = json.loads(text)
                if isinstance(data, dict):
                    return data
                raise ValueError('not a library')
            except (OSError, ValueError):
                applog.get('core').warning('%s is damaged: keeping it aside', src.name, exc_info=True)
                if src == self.file:
                    self._backed = True   # the damaged file must never be saved over the last good copy
                    try:
                        shutil.copyfile(src, src.with_suffix('.json.bad'))
                    except OSError:
                        pass
        return {}

    def save(self):
        with self.lock:
            tmp = self.file.with_suffix('.tmp')
            tmp.write_text(json.dumps({'entries': self.entries, 'settings': self.settings}, indent=1), 'utf-8')
            for n in range(20):   # a virus scanner or a sync tool can hold the file for a moment
                try:
                    if n == 0 and self.file.is_file() and not self._backed:
                        shutil.copyfile(self.file, self.file.with_suffix('.json.bak'))   # once a run: the last good copy
                        self._backed = True
                    os.replace(tmp, self.file)
                    return
                except PermissionError:
                    if n == 19:
                        raise
                    time.sleep(0.25)

    def get(self, entry_id):
        with self.lock:
            return next((e for e in self.entries if e['id'] == entry_id), None)

    def add(self, entry: dict) -> dict:
        """Adds a finished download; the same file downloaded again replaces its old entry."""
        with self.lock:
            norm = os.path.normcase(os.path.abspath(entry['path']))
            # an entry with the same id is the same video, updated (after boosting, say)
            for old in [e for e in self.entries
                        if e['id'] == entry['id'] or os.path.normcase(os.path.abspath(e['path'])) == norm]:
                self.entries.remove(old)
                if old['id'] != entry['id']:
                    self.drop_thumbs(old['id'])
            self.entries.insert(0, entry)
            self.save()
            return entry

    def measure_all(self, on_entry=None):
        """Entries saved before the library showed sizes and frame rates get them, measured from the files.
        A file that isn't there is left for later; one that can't be read gets None, so it isn't tried again."""
        with self.lock:
            todo = [dict(e) for e in self.entries if 'height' not in e and Path(e['path']).suffix.lower() in VIDEO_EXTS]
        dirty, last = False, time.monotonic()
        for e in todo:
            if not Path(e['path']).is_file():
                continue
            size = media_size(e['path'])
            if not size:
                continue   # ffprobe couldn't run just now: tried again next time
            with self.lock:
                cur = next((x for x in self.entries if x['id'] == e['id']), None)
                if not cur or 'height' in cur:
                    continue
                cur.update(size)
                dirty = True
                if time.monotonic() - last > 5:   # saved now and then, not once per file
                    self.save()
                    dirty, last = False, time.monotonic()
                view = self.view(cur)
            if on_entry:
                on_entry(view)
        if dirty:
            self.save()
        return len(todo)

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

    def thumb_version(self, entry_id) -> str | None:
        """A short token that changes when the entry's thumbnail does (None: it has none)."""
        try:
            return str(int((data_dir() / 'thumbs' / f'{entry_id}.jpg').stat().st_mtime * 1000))
        except OSError:
            return None

    def thumbs(self, ids) -> dict:
        """The thumbnails of some entries, as pictures the window can show: {id: data uri}."""
        out = {}
        for i in list(ids or [])[:100]:
            if isinstance(i, str):
                uri = self.thumb_uri(i)
                if uri:
                    out[i] = uri
        return out

    def view(self, e: dict) -> dict:
        """An entry as the window shows it. The thumbnail itself isn't in it, only its version: the window
        asks for the pictures of the cards that scroll into sight (a big library would otherwise send
        every picture each time the window opens)."""
        p = Path(e['path'])
        exists = p.is_file()
        return {**e, 'name': p.name, 'folder': str(p.parent), 'exists': exists,
                'size': p.stat().st_size if exists else e.get('size'), 'thumb_v': self.thumb_version(e['id'])}


# ---------------------------------------------------------------- ffmpeg with real progress

lg = applog.get('core')


class Cancelled(Exception):
    pass


def ffmpeg_run(args, duration=None, on_progress=None, cancelled=None, idle_timeout=900):
    """Runs ffmpeg and reports how far it is through `duration` seconds of output (0-100), from ffmpeg's
    own progress feed rather than a guess. Raises RuntimeError with ffmpeg's last words if it fails."""
    import tempfile
    cmd = [tool('ffmpeg'), '-hide_banner', '-nostdin', '-y', '-v', 'error', '-progress', 'pipe:1', '-nostats', *args]
    lg.debug('ffmpeg %s', ' '.join(str(a) for a in args))
    with tempfile.TemporaryFile() as err:
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=err, stdin=subprocess.DEVNULL, text=True,
                                encoding='utf-8', errors='replace', creationflags=NO_WINDOW)
        lines: queue.Queue = queue.Queue()

        def pump():
            try:
                for line in proc.stdout:
                    lines.put(line)
            finally:
                lines.put(None)
        threading.Thread(target=pump, daemon=True).start()
        last = time.monotonic()
        try:
            while True:
                if cancelled and cancelled():
                    raise Cancelled()
                try:
                    line = lines.get(timeout=0.25)
                except queue.Empty:
                    if time.monotonic() - last > idle_timeout:
                        raise RuntimeError('ffmpeg stopped responding') from None
                    continue
                if line is None:
                    break
                last = time.monotonic()
                if on_progress and duration and line.startswith(('out_time_us=', 'out_time_ms=')):
                    v = line.split('=', 1)[1].strip()
                    if v.lstrip('-').isdigit():
                        on_progress(max(0.0, min(99.9, int(v) / 1e6 / duration * 100)))
        except BaseException:
            try:
                proc.kill()
            except OSError:
                pass
            proc.wait()
            raise
        rc = proc.wait()
        err.seek(0)
        text = err.read().decode('utf-8', 'replace').strip()
    if rc != 0:
        raise RuntimeError(text.splitlines()[-1] if text else f'ffmpeg failed (code {rc})')
    if on_progress:
        on_progress(100.0)


# ---------------------------------------------------------------- clean tags

_URL = re.compile(r'(https?://|www\.)\S+', re.I)


def clean_tags(info: dict, title: str | None = None) -> dict:
    """Tidy, complete tags from what the site says about the video or song. No link back to the page."""
    music = bool(info.get('track') or info.get('album'))
    artists = info.get('artists') or info.get('creators')
    artist = info.get('artist') or (', '.join(map(str, artists)) if isinstance(artists, (list, tuple)) and artists else None) \
        or info.get('creator') or info.get('uploader') or info.get('channel')
    date = info.get('release_date') or info.get('upload_date')
    if date and re.fullmatch(r'\d{8}', str(date)):
        date = f'{date[:4]}-{date[4:6]}-{date[6:]}'
    elif info.get('release_year'):
        date = str(info['release_year'])
    genres = info.get('genres') or info.get('categories')
    desc = info.get('description') or ''
    if desc:
        desc = _URL.sub('', str(desc))
        desc = re.sub(r'[ \t]+', ' ', desc)
        desc = re.sub(r'\n\s*\n+', '\n', desc).strip()[:800]
    tags = {
        'title': (info.get('track') if music and info.get('track') else None) or title or info.get('title'),
        'artist': artist,
        'album': info.get('album'),
        'album_artist': info.get('album_artist') or (artist if info.get('album') else None),
        'date': date,
        'genre': info.get('genre') or (genres[0] if isinstance(genres, (list, tuple)) and genres else None),
        'track': info.get('track_number'),
        'description': desc or None,
    }
    return {k: re.sub(r'[\x00-\x08\x0b-\x1f]', '', str(v)).strip() for k, v in tags.items() if v not in (None, '')}


def tidy(path: str, tags: dict | None, cover: str | None = None, subs=(), on_progress=None, cancelled=None) -> str | None:
    """One pass over a finished file: writes clean tags, removes the traces tools leave behind (ffmpeg's
    name and version), puts the thumbnail in as the cover, adds any subtitle files as switchable tracks,
    and moves the index to the front so it starts playing instantly.

    Only labels change: picture and sound are copied bit for bit. The new file is checked before it
    replaces the old one, so a failure leaves the file exactly as it was. Returns None, or why it didn't."""
    reason = None
    for use_subs in ([list(subs), []] if subs else [[]]):
        try:
            reason = _tidy_once(Path(path), tags, cover, use_subs, on_progress, cancelled)
        except Cancelled:
            raise
        except PermissionError:
            reason = 'the file is open in another program'
        except Exception as e:  # noqa: BLE001 - never let tagging break a good download
            reason = str(e) or type(e).__name__
        if reason is None:
            return None
        lg.warning('tidy %s failed%s: %s', path, ' (with subtitles)' if use_subs else '', reason)
    return reason


def sidecars(video) -> list[Path]:
    """The subtitle files saved next to a video: "Name.srt", "Name.eng.srt", "Name.eng.2.srt"."""
    v = Path(video)
    pat = re.compile(re.escape(v.stem) + r'(?:\.[a-z]{2,3}(?:\.\d+)?)?\.srt', re.I)
    try:
        return sorted(f for f in v.parent.iterdir() if pat.fullmatch(f.name) and f.is_file())
    except OSError:
        return []


def write_sidecars(video, subs) -> list[Path]:
    """Saves each subtitle as an .srt file next to the video, for players that don't read the tracks inside
    the file. The English one (or else the first) is "Name.srt", which most players load by themselves;
    the rest are "Name.<language>.srt". A file that's already there is left alone."""
    v = Path(video)
    subs = [(f, lang3(lang)) for f, lang, _name in subs if f and os.path.isfile(f)]
    if not subs:
        return []
    main = next((i for i, (_f, lang) in enumerate(subs) if lang == 'eng'), 0)
    written, seen = [], {}
    for i, (f, lang) in enumerate(subs):
        if i == main:
            name = v.stem + '.srt'
        else:
            seen[lang] = seen.get(lang, 0) + 1
            name = f'{v.stem}.{lang}' + (f'.{seen[lang]}' if seen[lang] > 1 else '') + '.srt'
        dst = v.with_name(name)
        if dst.exists():
            continue
        try:
            r = run([tool('ffmpeg'), '-v', 'error', '-nostdin', '-y', '-i', str(f), '-c:s', 'srt', '-f', 'srt', str(dst)], 120)
            if r.returncode or not dst.is_file() or not dst.stat().st_size:
                raise RuntimeError((r.stderr or '').strip()[-200:] or 'no output')
            written.append(dst)
        except Exception as e:  # noqa: BLE001 - a missing side file never spoils the video
            lg.warning('subtitle file %s not saved: %s', name, e)
            try:
                dst.unlink()
            except OSError:
                pass
    return written


def lang3(code) -> str:
    """A subtitle language as MP4 files store it: the three-letter code ("en-US" -> "eng")."""
    from yt_dlp.utils import ISO639Utils
    base = re.split(r'[-_]', str(code or '').strip().lower())[0]
    if len(base) == 3 and base.isalpha():
        return base
    return ISO639Utils.short2long(base) or 'und'


def _tidy_once(p: Path, tags, cover, subs, on_progress, cancelled) -> str | None:
    ext = p.suffix.lower()
    subs = [(f, lang3(lang), name) for f, lang, name in subs]
    info = probe(str(p))
    streams = info.get('streams') or []
    if not streams:
        return 'the file couldn\'t be read'
    try:
        dur = float(info.get('format', {}).get('duration') or 0)
    except (TypeError, ValueError):
        dur = 0.0
    pics = [s['index'] for s in streams if (s.get('disposition') or {}).get('attached_pic')]
    videos = [s for s in streams if s.get('codec_type') == 'video' and s['index'] not in pics]
    audios = [s for s in streams if s.get('codec_type') == 'audio']
    old_subs = [s for s in streams if s.get('codec_type') == 'subtitle']
    tmp = p.with_name(p.stem + '.b7-tmp' + p.suffix)
    args = ['-i', str(p)]
    out = []
    if ext in ('.mp4', '.m4v', '.mov', '.m4a'):
        if ext == '.m4a':
            subs = []
        for f, _lang, _name in subs:
            args += ['-i', str(f)]
        if cover:
            args += ['-i', cover]
        args += ['-map', '0', '-map', '-0:d?', '-map', '-0:t?']
        for i in pics if cover else ():  # the old cover only goes when there's a new one
            args += ['-map', f'-0:{i}']
        for k in range(len(subs)):
            args += ['-map', f'{1 + k}:0']
        if cover:
            args += ['-map', f'{1 + len(subs)}:0']
        args += ['-c', 'copy']
        if old_subs or subs:
            args += ['-c:s', 'mov_text']
        for k, (_f, lang, name) in enumerate(subs):
            n = len(old_subs) + k
            args += [f'-metadata:s:s:{n}', f'language={lang or "und"}']
            if name:
                args += [f'-metadata:s:s:{n}', f'handler_name={name}', f'-metadata:s:s:{n}', f'title={name}']
        if cover:
            args += [f'-disposition:v:{len(videos)}', 'attached_pic']
        out = ['-movflags', '+faststart']
    elif ext in ('.mkv', '.mka'):
        for f, _lang, _name in subs:
            args += ['-i', str(f)]
        args += ['-map', '0'] + (['-map', '-0:t?'] if cover else [])
        for i in pics if cover else ():
            args += ['-map', f'-0:{i}']
        for k in range(len(subs)):
            args += ['-map', f'{1 + k}:0']
        args += ['-c', 'copy']
        for k, (_f, lang, name) in enumerate(subs):
            n = len(old_subs) + k
            args += [f'-c:s:{n}', 'srt', f'-metadata:s:s:{n}', f'language={lang or "und"}']
            if name:
                args += [f'-metadata:s:s:{n}', f'title={name}']
        if cover:
            args += ['-attach', cover, '-metadata:s:t:0', 'mimetype=image/jpeg', '-metadata:s:t:0', 'filename=cover.jpg']
    elif ext == '.mp3':
        if cover:
            args += ['-i', cover]
        args += ['-map', '0:a'] if cover else ['-map', '0']
        if cover:
            args += ['-map', '1:0']
        args += ['-c', 'copy', '-id3v2_version', '3']
        if cover:
            args += ['-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)', '-disposition:v', 'attached_pic']
    else:
        args += ['-map', '0', '-c', 'copy']
    if tags is None:
        args += ['-map_metadata', '0']
    else:
        # only the file's own tags are wiped: chapter names and each track's language stay
        args += ['-map_metadata:g', '-1', '-metadata:s', 'encoder=']
        # wiping the tags also wipes each track's language and name: put those back
        r = run([tool('ffprobe'), '-v', 'error', '-show_entries', 'stream=index,codec_type:stream_tags=language,title',
                 '-of', 'json', str(p)], 60)
        try:
            tagged = {x['index']: x.get('tags') or {} for x in json.loads(r.stdout or '{}').get('streams') or []}
        except (ValueError, KeyError, TypeError):
            tagged = {}
        counts = {'a': 0, 's': 0}
        for st in streams:
            kind = {'audio': 'a', 'subtitle': 's'}.get(st.get('codec_type'))
            if not kind or ext == '.mp3':
                continue
            n, counts[kind] = counts[kind], counts[kind] + 1
            t = {k.lower(): v for k, v in tagged.get(st['index'], {}).items()}
            if t.get('language') and t['language'] != 'und':
                args += [f'-metadata:s:{kind}:{n}', f'language={t["language"]}']
            if t.get('title'):
                args += [f'-metadata:s:{kind}:{n}', f'title={t["title"]}']
                if kind == 's' and ext != '.mkv':
                    args += [f'-metadata:s:{kind}:{n}', f'handler_name={t["title"]}']
        for k, v in tags.items():
            args += ['-metadata', f'{k}={v}']
    args += out + ['-fflags', '+bitexact', str(tmp)]
    try:
        ffmpeg_run(args, dur, on_progress, cancelled)
        check = probe(str(tmp))
        got = check.get('streams') or []
        got_pics = sum(1 for s in got if (s.get('disposition') or {}).get('attached_pic'))
        got_v = sum(1 for s in got if s.get('codec_type') == 'video') - got_pics
        got_a = sum(1 for s in got if s.get('codec_type') == 'audio')
        try:
            got_dur = float(check.get('format', {}).get('duration') or 0)
        except (TypeError, ValueError):
            got_dur = 0.0
        if got_v < len(videos) or got_a < len(audios) or tmp.stat().st_size < 1024:
            return 'the rewritten file was missing a track'
        if dur and abs(got_dur - dur) > max(1.0, dur * 0.01):
            return f'the rewritten file was {got_dur:.1f}s long, not {dur:.1f}s'
        st = p.stat()
        os.replace(tmp, p)
        os.utime(p, (st.st_atime, st.st_mtime))
        return None
    finally:
        tmp.unlink(missing_ok=True)


# ---------------------------------------------------------------- looking at a link (for the picker)

# yt-dlp errors that mean "this page isn't something yt-dlp understands": the screen-capture fallback can try.
BROWSER_FALLBACK = re.compile(r'Unsupported URL|No video formats found|Unable to extract|HTTP Error 40[13]|'
                              r'Cloudflare|captcha|not a video|no suitable|Unable to download webpage', re.I)
# Errors where opening the page in a browser wouldn't help either.
NO_RECORD = re.compile(r'HTTP Error 404|is not a valid URL|getaddrinfo|Name or service not known|No address associated|'
                       r'timed out|Temporary failure in name resolution|private video|has been removed|DRM', re.I)
PLAYLIST_KINDS = re.compile(r'playlist|tab|channel|user|album|series|season|collection|search|feed|show|podcast', re.I)
PLAYLIST_MSG = ('That link is a whole playlist or channel. Basilisk 7 downloads one video at a time: '
                'open the video you want and paste its link.')
INFO_TTL = 30 * 60
LOOK_MAX = 150  # the longest the hidden browser may look at a page while the picker waits (seconds)
LANGS = {'en': 'English', 'ja': 'Japanese', 'es': 'Spanish', 'fr': 'French', 'de': 'German', 'it': 'Italian',
         'pt': 'Portuguese', 'ru': 'Russian', 'ko': 'Korean', 'zh': 'Chinese', 'ar': 'Arabic', 'hi': 'Hindi',
         'nl': 'Dutch', 'pl': 'Polish', 'tr': 'Turkish', 'sv': 'Swedish', 'no': 'Norwegian', 'da': 'Danish',
         'fi': 'Finnish', 'el': 'Greek', 'he': 'Hebrew', 'iw': 'Hebrew', 'id': 'Indonesian', 'th': 'Thai',
         'vi': 'Vietnamese', 'uk': 'Ukrainian', 'cs': 'Czech', 'hu': 'Hungarian', 'ro': 'Romanian', 'ms': 'Malay',
         'fil': 'Filipino', 'bn': 'Bengali', 'ta': 'Tamil', 'fa': 'Persian', 'bg': 'Bulgarian', 'hr': 'Croatian',
         'sk': 'Slovak', 'sr': 'Serbian', 'ca': 'Catalan', 'la': 'Latin', 'und': 'Unknown language'}


class PlaylistLink(Exception):
    pass


def lang_name(code: str) -> str:
    base = re.split(r'[-_]', code or '')[0].lower()
    name = LANGS.get((code or '').lower()) or LANGS.get(base)
    if not name:
        return code or 'Unknown language'
    region = (code or '')[len(base) + 1:]
    return f'{name} ({region})' if region and region.lower() != 'orig' else name


def nice_error(msg: str) -> str:
    msg = re.sub(r'\x1b\[[0-9;]*m', '', msg or '')
    msg = re.sub(r'^(ERROR:\s*)+', '', msg.strip())
    msg = re.sub(r'^\[[\w:+-]+\]\s*(\S+:\s*)?', '', msg) if msg.startswith('[') else msg
    if 'Unsupported URL' in msg:
        return 'This site isn\'t supported, or the link doesn\'t point to a video.'
    if 'is not a valid URL' in msg:
        return 'That doesn\'t look like a link.'
    if re.search(r'HTTP Error 429|too many requests|rate[- ]?limit', msg, re.I):
        return ('The site says it is getting too many requests, so Basilisk 7 is giving it a rest before asking '
                'again. Try again in a few minutes.')
    if re.search(r'not a bot|captcha', msg, re.I):
        return ('The site wants proof that a person is watching before it shows this video, which usually '
                'passes after a few minutes. Try again shortly.')
    if re.search(r'Sign in|logged-in|login|cookies|members[- ]only|private video', msg, re.I):
        first = re.split(r'\.\s|Use --cookies', msg)[0].strip().rstrip('.')
        return 'This video needs you to be signed in to the site, and Basilisk 7 can\'t sign in' + (
            f' (the site said: {first[:160]}).' if first and 'cookies' not in first.lower() else '.')
    if 'HTTP Error 404' in msg:
        return 'The video wasn\'t found (it may be private or deleted).'
    if re.search(r'getaddrinfo|Name or service not known|Temporary failure in name resolution|No address associated', msg):
        return 'The site couldn\'t be reached. Check the link and your internet connection.'
    return msg[:400] or 'Something went wrong.'


THROTTLED = re.compile(r'HTTP Error 429|too many requests|rate[- ]?limit', re.I)


def _retry_after(e: BaseException | None) -> float | None:
    """Seconds the site asked us to wait (its Retry-After header), dug out of the error chain when it is there."""
    seen = set()
    while e is not None and id(e) not in seen:
        seen.add(id(e))
        headers = getattr(getattr(e, 'response', None), 'headers', None)
        value = headers.get('Retry-After') if headers is not None else None
        if value:
            value = str(value).strip()
            if value.isdigit():
                return float(value)
            try:
                from email.utils import parsedate_to_datetime
                return max(0.0, parsedate_to_datetime(value).timestamp() - time.time())
            except (TypeError, ValueError, IndexError, OverflowError):
                return None
        info = getattr(e, 'exc_info', None)
        e = (getattr(e, 'cause', None) or e.__cause__ or e.__context__
             or (info[1] if isinstance(info, tuple) and len(info) > 1 else None))
    return None


class Polite:
    """Keeps Basilisk 7 a polite visitor, one site at a time (by host name, nothing site-specific):
    - a short gap between one job and the next on the same site, so a long queue isn't fired off at once;
    - when a site says "too many requests", every look, prefetch and download for it waits: as long as the
      site asked, or 30 s, 1, 2, 5 and then 10 minutes as it keeps saying it;
    - after that, the site's streams come in 2 pieces at a time instead of 8 for the next hour."""

    GAP = 3.0
    STEPS = (30, 60, 120, 300, 600)
    MAX_WAIT = 15 * 60
    SLOW_FOR = 60 * 60
    PIECES, PIECES_SLOW = 8, 2

    def __init__(self):
        self.lock = threading.Lock()
        self.until: dict[str, float] = {}     # host -> time its cool-down ends
        self.strikes: dict[str, int] = {}     # host -> times in a row it said slow down
        self.slow: dict[str, float] = {}      # host -> time it last said slow down
        self.last: dict[str, float] = {}      # host -> time the last job for it started

    @staticmethod
    def host(url: str) -> str:
        return (urlparse(str(url or '')).hostname or '').lower().removeprefix('www.')

    def cooling(self, url: str) -> float:
        """Seconds left before this site may be asked again (0 when it may be asked now)."""
        with self.lock:
            return max(0.0, self.until.get(self.host(url), 0.0) - time.time())

    def pieces(self, url: str) -> int:
        with self.lock:
            t = self.slow.get(self.host(url))
        return self.PIECES_SLOW if t and time.time() - t < self.SLOW_FOR else self.PIECES

    def throttled(self, url: str, retry_after: float | None = None) -> float:
        """The site said slow down. Returns how long it is left alone."""
        h = self.host(url)
        if not h:
            return 0.0
        with self.lock:
            n = self.strikes.get(h, 0)
            wait = self.STEPS[min(n, len(self.STEPS) - 1)]
            if retry_after is not None:
                wait = max(wait if n else 0, retry_after)
            wait = max(1.0, min(float(wait), self.MAX_WAIT))
            self.strikes[h] = n + 1
            self.until[h] = max(self.until.get(h, 0.0), time.time() + wait)
            self.slow[h] = time.time()
        lg.warning('[polite] the site said too many requests: leaving it alone for %ds', round(wait))
        return wait

    def note_error(self, url: str, msg: str, e: BaseException | None = None) -> bool:
        """Call with any failure: a "too many requests" one starts the cool-down. True when it did."""
        if not THROTTLED.search(str(msg or '')):
            return False
        self.throttled(url, _retry_after(e))
        return True

    def fine(self, url: str):
        """It worked: the next "slow down" starts from the shortest wait again (pieces stay slow for the hour)."""
        with self.lock:
            self.strikes.pop(self.host(url), None)

    def wait_turn(self, url: str, cancelled=lambda: False, tell=None, gap: bool = True) -> bool:
        """Blocks until this site may be asked: its cool-down is over and, for jobs, the gap since the last
        job for it has passed. tell(seconds) is called while waiting. False if cancelled while waiting."""
        h = self.host(url)
        if not h:
            return True
        told = 0.0
        while True:
            with self.lock:
                now = time.time()
                left = self.until.get(h, 0.0) - now
                if gap:
                    left = max(left, self.last.get(h, 0.0) + self.GAP - now)
                if left <= 0:
                    if gap:
                        self.last[h] = now
                    return True
            if cancelled():
                return False
            if tell and left > self.GAP and now - told >= 1:
                told = now
                tell(left)
            time.sleep(min(0.25, left))


polite = Polite()


def wait_words(s: float) -> str:
    """30 seconds, 2 minutes: how long a wait is, in words."""
    s = max(1, round(s))
    if s < 90:
        return f'{s} second{"s" if s != 1 else ""}'
    m = round(s / 60)
    return f'{m} minutes'


def _backoff(n: int) -> float:
    """yt-dlp's pause before its nth retry of a request: 0.5 s, 1 s, 1.5 s ... up to 5 s, never at once."""
    return min(0.5 * (n + 1), 5.0)


def ydl_base(logger) -> dict:
    """yt-dlp settings shared by looking at a link and downloading it. One video only, never a playlist."""
    return {
        'noplaylist': True, 'playlist_items': '1',
        'quiet': True, 'noprogress': True, 'verbose': True, 'logger': logger,
        'ffmpeg_location': tool('ffmpeg'),
        'js_runtimes': {'deno': {'path': tool('deno')}},
        'windowsfilenames': True,
        'socket_timeout': 30, 'retries': 10, 'fragment_retries': 10, 'file_access_retries': 5,
        'concurrent_fragment_downloads': Polite.PIECES,  # streams in pieces: several pieces at once
        # a failed request is tried again after a growing pause rather than straight away
        'retry_sleep_functions': {'http': _backoff, 'fragment': _backoff, 'extractor': _backoff},
    }


def res_label(f: dict) -> tuple[int, str]:
    """(number to sort by, label): the short side for upright phone video, so 1080x1920 says 1080p."""
    h, w = f.get('height') or 0, f.get('width') or 0
    p = min(h, w) if h and w and h > w else h
    if not p:
        return 0, 'Original quality'
    if p >= 4320:
        return p, f'8K ({p}p)'
    if p >= 2160:
        return p, f'4K ({p}p)'
    return p, f'{p}p'


def _size_of(f: dict, duration) -> int | None:
    s = f.get('filesize') or f.get('filesize_approx')
    if not s and f.get('tbr') and duration:
        s = float(f['tbr']) * 125 * float(duration)
    return int(s) if s else None


def describe_formats(info: dict) -> list[dict]:
    """The picker's choices: one per resolution and frame rate, best first, then audio only."""
    duration = info.get('duration')
    formats = [f for f in info.get('formats') or [] if f.get('ext') != 'mhtml']
    if not formats and info.get('url'):
        formats = [info]
    audio = [f for f in formats if f.get('vcodec') == 'none' and f.get('acodec') != 'none']
    video = [f for f in formats if f.get('vcodec') != 'none' and f not in audio
             and '.' + str(f.get('ext') or '') not in AUDIO_EXTS]
    best_audio = max(audio, key=lambda f: f.get('abr') or f.get('tbr') or 0, default=None)
    audio_size = _size_of(best_audio, duration) if best_audio else None
    groups: dict[tuple, list] = {}
    for f in video:
        fps = f.get('fps')
        groups.setdefault((f.get('height') or 0, round(fps) if fps else None), []).append(f)
    # Some sites list every size twice, once without saying its frame rate (the same video by another
    # route). Those aren't a separate choice: they join the row that does say, or go when there are several.
    for height in {h for h, fps in groups if fps is None}:
        known = [k for k in groups if k[0] == height and k[1] is not None]
        if known:
            unknown = groups.pop((height, None))
            if len(known) == 1:
                groups[known[0]] += unknown
    options = []
    for (height, fps), fs in groups.items():
        sdr = [f for f in fs if str(f.get('dynamic_range') or 'SDR').upper() == 'SDR']
        pool = sdr or fs
        h264 = [f for f in pool if str(f.get('vcodec') or '').startswith(('avc', 'h264'))]
        pick = max(h264 or pool, key=lambda f: f.get('tbr') or f.get('vbr') or f.get('filesize') or 0)
        size = _size_of(pick, duration)
        two = pick.get('acodec') == 'none'
        if size and two and audio_size:
            size += audio_size
        order, label = res_label(pick)
        options.append({'id': f'v{height}-{fps or 0}', 'kind': 'video', 'height': height or None, 'fps': fps,
                        'label': label, 'fps_text': f'{fps} fps' if fps else '', 'size': size, 'hdr': not sdr,
                        'boost': fps is None or fps < 50, 'two': two, '_order': (order, fps or 0, pick.get('tbr') or 0)})
    options.sort(key=lambda o: o['_order'], reverse=True)
    seen, out = set(), []
    for o in options:
        key = (o['label'], o['fps'])
        if key in seen:
            continue
        seen.add(key)
        o.pop('_order')
        out.append(o)
    if formats or audio:
        out.append({'id': 'audio', 'kind': 'audio', 'height': None, 'fps': None, 'label': 'Audio only (MP3)',
                    'fps_text': '', 'size': audio_size, 'hdr': False, 'boost': False, 'two': False})
    return out


def describe_subs(info: dict) -> list[dict]:
    out = []
    for code, fmts in (info.get('subtitles') or {}).items():
        if code == 'live_chat' or not fmts:
            continue
        name = next((f.get('name') for f in fmts if isinstance(f, dict) and f.get('name')), None) or lang_name(code)
        out.append({'code': code, 'name': str(name), 'auto': False})
    autos = info.get('automatic_captions') or {}
    pick = [c for c in autos if c.endswith('-orig')]
    if not pick and info.get('language') in autos:
        pick = [info['language']]
    have = {re.split(r'[-_]', o['code'])[0] for o in out} | {re.split(r'[-_]', c)[0] for c in pick}
    if 'en' in autos and 'en' not in have:
        pick.append('en')
    for code in pick:
        if autos.get(code):
            out.append({'code': code, 'name': lang_name(code) + ' (auto-generated)', 'auto': True})
    out.sort(key=lambda o: (o['auto'], not o['code'].lower().startswith('en'), o['name'].lower()))
    return out


EN_AUDIO = 'ba[language^=en]'   # an English audio track, where a stream offers several languages (a dub)


def format_options(choice: dict) -> dict:
    """yt-dlp's format settings for a picker choice. Exactly that resolution and frame rate when the site
    still has it, otherwise the nearest below. At the same size it avoids HDR (washed out on normal
    screens) and prefers H.264 + AAC, which play and show thumbnails everywhere in Windows. A stream that
    offers its audio in several languages gets its English (dubbed) track; one without it, its own default."""
    if choice.get('kind') == 'audio':
        return {'format': f'{EN_AUDIO}/bestaudio/best'}
    h, fps = choice.get('height'), choice.get('fps')
    ok = '[ext!=ogv]'  # Windows can't play Ogg video out of the box

    def va(v):    # video plus English audio where there is a separate English track, else plus the best audio
        return [f'{v}+{EN_AUDIO}', f'{v}+ba']
    alts = []
    if h:
        if fps:
            f = f'[height={int(h)}][fps>{int(fps) - 2}][fps<{int(fps) + 2}]'
            alts += [*va(f'bv*{f}{ok}'), f'b{f}{ok}']
        alts += [*va(f'bv*[height={int(h)}]{ok}'), f'b[height={int(h)}]{ok}',
                 *va(f'bv*[height<={int(h)}]{ok}'), f'b[height<={int(h)}]{ok}']
    alts += [*va(f'bv*{ok}'), f'b{ok}', *va('bv*'), 'b']
    return {'format': '/'.join(alts), 'format_sort': ['hdr:sdr', 'res', 'fps', 'vcodec:h264', 'acodec:aac'],
            'merge_output_format': 'mp4'}


def audio_language(info: dict) -> tuple[str, list[str]]:
    """The language of the audio yt-dlp picked ('' when the stream doesn't say), and the languages its
    audio is offered in."""
    parts = info.get('requested_formats') or [info]
    sound = [f for f in parts if f.get('vcodec') == 'none'] or [f for f in parts if f.get('acodec') != 'none']
    picked = next((f['language'] for f in sound if f.get('language')), '')
    offered = set()
    for f in info.get('formats') or []:
        code = f.get('language')
        if code and code not in ('und', 'zxx', 'mul', 'mis') and f.get('acodec') != 'none':
            offered.add(code)
    return picked or '', sorted(offered)


def describe_language(page: dict | None, audio: str = '', offered=()) -> str:
    """The language version a job ended up with, in words for its card and library entry. page: what the
    page said (recorder.page_language); audio / offered: audio_language(). '' when there was no choice."""
    def en(code):
        return bool(code) and code.lower().replace('_', '-').split('-')[0] in ('en', 'eng')
    langs = {o.lower().replace('_', '-').split('-')[0] for o in offered}
    several = len(langs) > 1
    page = page or {}
    state = page.get('state')
    if state in ('selected', 'already') and not (audio and not en(audio) and several):
        if page.get('kind') == 'track':
            what = 'English audio track'
        else:
            what = 'English dub' if page.get('eng') or en(audio) else 'Dubbed version'
        return what + (' (chosen on the page)' if state == 'selected' else ' (the page\'s default)')
    if several:
        if en(audio):
            return f'English audio track (of {len(langs)} languages)'
        return f'Default audio: {lang_name(audio) if audio else "language not given"} (no English track)'
    if state in ('selected', 'already'):
        return f'Dubbed version chosen on the page, but its audio is {lang_name(audio)}'
    if state == 'failed':
        return 'Default version (an English dub was offered, but choosing it didn\'t work)'
    if state == 'unchanged' and page.get('marked') == 'sub':
        return 'Subtitled version (the dub was chosen on the page, but only the subtitled video loaded)'
    if state == 'unchanged':
        return 'Default version (the English dub was chosen on the page, but the video didn\'t change)'
    if page.get('dub') or page.get('sub') or page.get('other') or len(page.get('tracks') or []) > 1:
        if page.get('other') and not page.get('dub'):
            return 'Default version (dubs only in other languages)'
        return 'Default version (no English dub offered)'
    return ''


_SUB_WORD = re.compile(r'(?<![A-Za-z0-9])(softsub|hardsub|subtitled|subbed|subs|sub)(?![A-Za-z0-9])(?!-[A-Za-z])', re.I)
_DUB_WORD = re.compile(r'(?<![A-Za-z0-9])(dub|dubs|dubbed)(?![A-Za-z0-9])', re.I)


def title_for_version(title: str, page: dict | None) -> str:
    """The page's title, with the words that name the subtitled version changed to the dub when the dubbed
    version was chosen on the page and confirmed: many pages keep the title they had before ("... Sub").
    Unchanged otherwise, and when the title names both versions or neither."""
    page = page or {}
    if not title or page.get('state') != 'selected' or page.get('kind') == 'track' or page.get('marked') == 'sub':
        return title
    if not _SUB_WORD.search(title) or _DUB_WORD.search(title):
        return title

    def swap(m):
        w = m.group(1)
        new = 'dubbed' if w.lower() in ('subbed', 'subtitled') else 'dub'
        return new.upper() if w.isupper() and len(w) > 1 else new.capitalize() if w[0].isupper() else new
    return _SUB_WORD.sub(swap, title)


def clean_choice(choice) -> dict:
    """A picker choice as the window sent it, with nothing unexpected in it."""
    c = choice if isinstance(choice, dict) else {}
    kind = c.get('kind') if c.get('kind') in ('video', 'audio', 'record') else 'video'
    subs = []
    for s in c.get('subs') or []:
        if isinstance(s, dict) and isinstance(s.get('code'), str) and s['code']:
            subs.append({'code': s['code'][:40], 'auto': bool(s.get('auto'))})

    def num(v):
        try:
            return int(v) if v else None
        except (TypeError, ValueError):
            return None
    video = kind != 'audio'
    return {'kind': kind, 'height': num(c.get('height')), 'fps': num(c.get('fps')),
            'boost': bool(c.get('boost')) and video, 'subs': subs[:20] if kind == 'video' else [],
            'engine': 'fortuna' if c.get('engine') == 'fortuna' else 'rife',
            'upscale': c.get('upscale') if video and c.get('upscale') in ('live', 'anime') else None,
            # 0 when no upscale was asked for, so the job log never shows a size nobody picked
            'upscale_to': (num(c.get('upscale_to')) if num(c.get('upscale_to')) in (1080, 1440) else 2160)
            if video and c.get('upscale') in ('live', 'anime') else 0,
            'whisper': c.get('whisper') if video and c.get('whisper') in ('same', 'english') else None,
            'vocals': bool(c.get('vocals')),
            'two': bool(c.get('two')), 'label': str(c.get('label') or '')[:60]}


class Inspector:
    """Looks at a link without downloading it, so the picker can offer what the site really has.
    What it learns is kept for half an hour and reused by the download, which then starts sooner."""

    PREFETCH_AT_ONCE = 2
    LOOK_WAIT = 20  # a look waits out a site's cool-down this short; a longer one is reported instead

    def __init__(self):
        self.cache: dict[str, tuple[float, dict]] = {}
        self.lock = threading.Lock()
        # Links waiting their turn in the picker are looked at ahead of time: url -> (started, Future)
        self.ahead: dict[str, tuple[float, concurrent.futures.Future]] = {}
        self.ahead_slots = threading.Semaphore(self.PREFETCH_AT_ONCE)

    def prefetch(self, url: str) -> bool:
        """Start looking at a link the picker will show next, in the background, so its sizes are ready when
        its turn comes. Only the downloader's check runs here, never the hidden browser. False when it is
        already known or being looked at."""
        url = str(url or '').strip()
        with self.lock:
            for k in [k for k, (t, _) in self.ahead.items() if time.time() - t > INFO_TTL]:
                del self.ahead[k]
            if not url or url in self.ahead or url in self.cache or polite.cooling(url):
                return False  # (a site that asked us to slow down isn't asked ahead of time)
            fut: concurrent.futures.Future = concurrent.futures.Future()
            self.ahead[url] = (time.time(), fut)

        def run():
            with self.ahead_slots:
                if not fut.set_running_or_notify_cancel():
                    return
                try:
                    if polite.cooling(url):
                        raise RuntimeError('the site asked us to slow down')  # looked at when its turn comes
                    fut.set_result(self._look(url))
                except Exception as e:  # noqa: BLE001 - the picker asks again when its turn comes
                    fut.set_exception(e)
        threading.Thread(target=run, name='prefetch', daemon=True).start()
        return True

    def take(self, url: str) -> dict | None:
        with self.lock:
            hit = self.cache.pop(url, None)
        return hit[1] if hit and time.time() - hit[0] < INFO_TTL else None

    def look(self, url: str) -> dict:
        """What the site has for this link. A look already started ahead of time is waited for, not repeated."""
        with self.lock:
            hit = self.ahead.pop(url, None)
        if hit:
            fut = hit[1]
            if fut.cancel():
                pass  # it hadn't started yet: look now instead of waiting for a free slot
            else:
                try:
                    res = fut.result()
                    lg.info('[look] used the check made ahead of time')
                    return res
                except Exception:  # noqa: BLE001 - look again below
                    pass
        return self._look(url)

    def _look(self, url: str) -> dict:
        import yt_dlp
        errors: list[str] = []
        tag = 'look' + uuid.uuid4().hex[:4]
        opts = {**ydl_base(applog.YtdlpLog(tag, errors)), 'extract_flat': 'in_playlist', 'format': 'bv*+ba/b/b*'}
        started = time.monotonic()
        lg.info('[%s] looking at %s', tag, url)
        blocked = tools_blocked()
        if blocked:
            return {'kind': 'error', 'url': url, 'error': blocked, 'can_record': False}
        left = polite.cooling(url)
        if left > self.LOOK_WAIT:
            lg.info('[%s] the site asked us to slow down: not asking for %ds more', tag, round(left))
            return {'kind': 'error', 'url': url, 'can_record': False, 'error': (
                'The site asked Basilisk 7 to slow down, so it is being left alone for '
                f'{wait_words(left)}. Try this link again after that.')}
        polite.wait_turn(url, gap=False)
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=False)
                for _ in range(3):
                    if not info or info.get('_type', 'video') not in ('playlist', 'multi_video', 'url', 'url_transparent'):
                        break
                    info = self._single(ydl, info)
                if not info:
                    raise RuntimeError('No video formats found')
                clean = ydl.sanitize_info(info)
        except PlaylistLink:
            lg.info('[%s] a playlist link: refused', tag)
            return {'kind': 'error', 'url': url, 'error': PLAYLIST_MSG, 'can_record': False}
        except Exception as e:  # noqa: BLE001 - whatever went wrong, the picker shows it
            msg = errors[-1] if errors else str(e)
            lg.info('[%s] yt-dlp can\'t read this link after %.1fs: %s', tag, time.monotonic() - started, applog.short(msg, 300))
            if polite.note_error(url, msg, e):
                # not a page the hidden browser should open now: that would be asking the same site again
                return {'kind': 'error', 'url': url, 'error': nice_error(msg), 'can_record': False}
            if BROWSER_FALLBACK.search(msg):
                return {'kind': 'record', 'url': url, 'reason': nice_error(msg)}
            return {'kind': 'error', 'url': url, 'error': nice_error(msg), 'can_record': not NO_RECORD.search(msg)}
        polite.fine(url)
        options = describe_formats(clean)
        if not options:
            return {'kind': 'record', 'url': url, 'reason': 'No video was found by the downloader.'}
        with self.lock:
            self.cache[url] = (time.time(), clean)
            for k in [k for k, (t, _) in self.cache.items() if time.time() - t > INFO_TTL]:
                del self.cache[k]
        lg.info('[%s] %s: %d choices, %d subtitle languages, %.1fs', tag, clean.get('extractor_key'),
                len(options), len(describe_subs(clean)), time.monotonic() - started)
        applog.note_name(clean.get('title'))
        return {'kind': 'video', 'url': url, 'title': clean.get('title') or url,
                'uploader': clean.get('uploader') or clean.get('channel') or '',
                'site': clean.get('extractor_key') or '', 'duration': clean.get('duration'),
                'thumb': clean.get('thumbnail'), 'live': bool(clean.get('is_live')),
                'options': options, 'subs': describe_subs(clean), 'default': options[0]['id']}

    @staticmethod
    def _single(ydl, info):
        """A page that turned out to be a list: its one video, or the first on an ordinary page.
        Real playlists and channels are refused."""
        if info.get('_type') in ('url', 'url_transparent'):
            return ydl.extract_info(info['url'], download=False, ie_key=info.get('ie_key'))
        entries = [e for e in itertools.islice(info.get('entries') or [], 2) if e]
        if not entries:
            raise RuntimeError('No video formats found')
        kind = f'{info.get("extractor_key") or ""} {info.get("extractor") or ""}'
        # (only the first entry is ever asked for, so the list's own count says how long it really is)
        many = len(entries) > 1 or (info.get('playlist_count') or 0) > 1
        if many and PLAYLIST_KINDS.search(kind):
            raise PlaylistLink()
        e = entries[0]
        if e.get('formats') or e.get('_type', 'video') == 'video' and e.get('url') and e.get('ext'):
            return e
        target = e.get('url') or e.get('webpage_url')
        if not target:
            raise RuntimeError('No video formats found')
        return ydl.extract_info(target, download=False, ie_key=e.get('ie_key'))


# ---------------------------------------------------------------- downloads

# How a job got its video, as the card and the log say it.
METHODS = {
    'download': 'Download',
    'browser-search': 'Hidden browser: looking for a direct link',
    'browser-link': 'Direct link found by the hidden browser (no screen capture needed)',
    'record': 'Screen capture',
}
PHASES = ('acquisition', 'validation', 'processing', 'finalization')

STEP_ORDER = ('setup', 'open', 'download', 'record', 'save', 'process', 'convert', 'boost', 'subs', 'finish', 'split')
PP_SENTENCES = {
    'Merger': 'Joining the video and audio tracks into one MP4 file.',
    'EmbedSubtitle': 'Adding the subtitles to the file as a track you can switch on and off.',
    'VideoRemuxer': 'Repacking the video as an MP4 file without changing its quality.',
    'VideoConvertor': 'Converting the video to MP4.',
}


class Downloader:
    """Downloads one link at a time, in order, on a background thread.
    emit(event) is called with {'type': 'job', 'job': {...}}, {'type': 'job_done', 'id': ...}
    and {'type': 'added', 'entry': {...}}.

    Every job is a short list of steps (download, join, boost, finish...). The card shows which step
    it's on, a bar for that step filled from real measurements, and one sentence saying what's happening."""

    browser = None  # set by app.py: a recorder.BrowserGrabber for links yt-dlp can't handle

    def __init__(self, library: Library, emit, build: str = ''):
        self.lib = library
        self.emit = emit
        self.build = build
        self.inspector = Inspector()
        self.found: dict[str, dict] = {}       # link -> what the hidden browser found while the picker was open
        self.looks: dict[str, dict] = {}       # link -> a hidden-browser look still running (so it can be stopped)
        self.asks: dict[str, dict] = {}        # job id -> a "that name is taken" question waiting for an answer
        self.can_ask = None                    # set by the window: True while someone can answer a question
        self.jobs: dict[str, dict] = {}
        self.order: list[str] = []
        self.q: queue.Queue = queue.Queue()
        self.lock = threading.Lock()
        self.qlock = threading.Lock()
        # The app has one queue. Only the first Downloader in a process takes back what was noted (tests make
        # several, one after another, and must not pick up each other's unfinished jobs).
        saved = [] if Downloader._claimed else self._load_queue()
        Downloader._claimed = True
        # Leftovers from a run that was closed mid-download (a job that carries on keeps its own folder:
        # its subtitles are there).
        keep = {r['id'] for r in saved if r.get('resume')}
        for f in temp_dir().iterdir():
            if f.name not in keep:
                shutil.rmtree(f, ignore_errors=True) if f.is_dir() else f.unlink(missing_ok=True)
        self.sweep(self.lib.settings.get('folder'))
        self._restore(saved)
        threading.Thread(target=self._worker, daemon=True, name='downloads').start()

    # ---- the queue survives closing the app (or a restart): unfinished jobs come back when it opens
    QUEUE = 'queue.json'
    _claimed = False
    TRIES = 3      # a job that keeps being cut short (or that closes the app itself) isn't brought back forever

    def _load_queue(self) -> list:
        try:
            doc = json.loads((data_dir() / self.QUEUE).read_text('utf-8'))
            return [r for r in doc.get('jobs', []) if isinstance(r, dict) and r.get('id')]
        except (OSError, ValueError, AttributeError):
            return []

    def _save_queue(self):
        """Notes the jobs still to do, so they come back if the app closes before they're done. Finished,
        cancelled and failed jobs aren't kept (a failed one shows its own Retry)."""
        with self.qlock:
            with self.lock:
                jobs = [self.jobs[i] for i in self.order if i in self.jobs]
            rows = []
            for j in jobs:
                if j['status'] == 'error' or j.get('cancel'):
                    continue
                rows.append({'id': j['id'], 'url': j['url'], 'choice': j.get('_asked') or j['choice'],
                             'title': j.get('_title') or j.get('title'), 'thumb_url': j.get('thumb_url'),
                             'edit': j.get('_edit'), 'tries': j.get('_tries', 0), 'resume': j.get('_resume_rec')})
            try:
                t = data_dir() / (self.QUEUE + '.new')
                t.write_text(json.dumps({'jobs': rows}), 'utf-8')
                os.replace(t, data_dir() / self.QUEUE)
            except (OSError, TypeError, ValueError):
                lg.debug('could not note the queue', exc_info=True)

    def _restore(self, saved: list):
        for r in saved:
            tries = int(r.get('tries') or 0) + 1
            name = r.get('title') or r.get('url') or '?'
            if tries > self.TRIES:
                lg.warning('not bringing back a job that was cut short %d times: %s', tries - 1, name)
                continue
            res = r.get('resume')
            try:
                if res:
                    if not os.path.exists(res['path']):
                        lg.info('not carrying on with a job whose video is gone: %s', res['path'])
                        continue
                    job = {'id': r['id'], 'url': r['url'], 'choice': clean_choice(res['choice']), 'title': name,
                           'thumb_url': r.get('thumb_url'), 'status': 'queued', 'percent': 0.0, 'busy': False,
                           'step': 0, 'steps': 0, 'error': None, 'retry': True, 'done_count': 0,
                           'detail': 'Carrying on where it stopped when Basilisk 7 closed.',
                           '_asked': r.get('choice') or res['choice'], '_resume': res, '_tries': tries}
                    with self.lock:
                        self.jobs[job['id']] = job
                        self.order.append(job['id'])
                    self.q.put(job['id'])
                elif r.get('edit'):
                    e = r['edit']
                    entry = self.lib.get(e.get('entry')) or {**e, 'id': e.get('entry'), 'url': r['url']}
                    job = self.edit(entry, r.get('choice'))
                    job['_tries'] = tries
                    job['detail'] = 'Starting again: Basilisk 7 closed before it was done.'
                else:
                    job = self.add(r['url'], r.get('choice'), r.get('title'), r.get('thumb_url'))
                    job['_tries'] = tries
                    job['detail'] = 'Starting again: Basilisk 7 closed before it was done.'
                lg.info('brought back an unfinished job%s: %s', ' (carrying on)' if res else '', name)
            except Exception:  # noqa: BLE001 - a damaged note never stops the app opening
                lg.warning('could not bring back an unfinished job', exc_info=True)
        self._save_queue()

    LEFTOVER = re.compile(r'\.(b7-tmp|vg-tmp|b7-boost|b7-audio|b7-old)(\.[^.]+)$', re.I)

    def sweep(self, folder) -> int:
        """Half-written files a crash or a power cut left in the download folder (they are written beside the
        video, and can be gigabytes). A file set aside to be replaced goes back if its new copy never landed."""
        n = 0
        try:
            files = [f for f in Path(folder).iterdir() if self.LEFTOVER.search(f.name) and f.is_file()]
        except (OSError, TypeError):
            return 0
        for f in files:
            m = self.LEFTOVER.search(f.name)
            try:
                if m.group(1).lower() == 'b7-old':
                    old = f.with_name(f.name[:m.start()] + m.group(2))
                    if not old.exists():
                        os.replace(f, old)
                        continue
                f.unlink()
                n += 1
            except OSError:
                pass
        if n:
            lg.info('removed %d half-written file(s) left in the download folder by an earlier run', n)
        return n

    # ---- called from the window
    def add(self, url: str, choice=None, title: str | None = None, thumb: str | None = None, start=True) -> dict:
        job = {'id': uuid.uuid4().hex, 'url': url, 'choice': clean_choice(choice), 'title': title or url,
               'thumb_url': thumb, 'status': 'queued', 'percent': 0.0, 'busy': False, 'step': 0, 'steps': 0,
               'detail': 'Waiting for the download ahead of it to finish.', 'error': None, 'retry': True,
               'done_count': 0}
        job['_asked'] = dict(job['choice'])   # a retry asks for the same again, whatever had to be dropped this time
        with self.lock:
            self.jobs[job['id']] = job
            self.order.append(job['id'])
        if start:
            self._send(job)
            self._save_queue()           # (noted first: the job may be picked up the moment it's queued)
            self.q.put(job['id'])
        return job

    def edit(self, entry: dict, choice=None) -> dict:
        """Makes a new copy of a video already in the library, with the picker's choice: a bigger picture,
        a higher frame rate, just the sound, subtitles... The original is never changed: the copy is saved
        beside it as "Title (2)" (or (3), (4)... whichever is free) and gets its own library entry."""
        job = self.add(entry.get('url') or '', choice, entry.get('title'), None, start=False)
        job['_edit'] = {'entry': entry['id'], 'path': entry['path'], 'title': entry.get('title') or Path(entry['path']).stem,
                        'site': entry.get('site') or '', 'uploader': entry.get('uploader') or '',
                        'language': entry.get('language') or '', 'method': entry.get('method') or '',
                        'duration': entry.get('duration')}
        job['detail'] = 'Waiting for the job ahead of it to finish.'
        self._send(job)
        self._save_queue()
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
        with self.lock:   # a double click retries once
            job = self.jobs.get(job_id)
            if not job or job['status'] != 'error' or job.get('_retried'):
                return
            job['_retried'] = True
        self._finish(job)
        if job.get('_edit'):
            entry = self.lib.get(job['_edit']['entry']) or {**job['_edit'], 'id': job['_edit']['entry'],
                                                             'url': job['url']}
            self.edit(entry, job.get('_asked') or job.get('choice'))
            return
        self.add(job['url'], job.get('_asked') or job.get('choice'), job.get('_title') or job.get('title'), job.get('thumb_url'))

    def list(self):
        with self.lock:
            return [self._public(self.jobs[i]) for i in self.order if i in self.jobs]

    # ---- internals
    @staticmethod
    def _public(job):
        return {k: v for k, v in job.items() if not k.startswith('_') and k != 'cancel'}

    def _send(self, job, force=True):
        if job['id'] not in self.jobs:   # cancelled (its card is gone): a late update mustn't bring it back
            return
        now = time.monotonic()
        if not force and now - job.get('_last', 0) < 0.1:
            return
        job['_last'] = now
        applog.note_name(job.get('title'), job.get('_title'))   # so an exported log can leave them out
        self.emit({'type': 'job', 'job': self._public(job)})

    def _finish(self, job):
        with self.lock:
            self.jobs.pop(job['id'], None)
            if job['id'] in self.order:
                self.order.remove(job['id'])
        self.emit({'type': 'job_done', 'id': job['id']})
        self._save_queue()

    def _plan(self, job, steps, seen=()):
        had = [s for s in ('setup',) if s in job.get('_seen', [])]
        job['_plan'] = [s for s in STEP_ORDER if s in steps or s in had]
        job['_seen'] = had + list(seen)

    @staticmethod
    def _extras(choice) -> list:
        """The steps a choice adds after the video has landed."""
        return ([] if not (choice['boost'] or choice['upscale']) else ['boost']) + (['subs'] if choice['whisper'] else []) \
            + (['split'] if choice['vocals'] else [])

    def _setup(self, job):
        """One-time downloads for the AI tools this job asked for (see packs.py). A tool whose download
        fails is left out of this job, with a note: the download itself still goes ahead."""
        import packs
        import whisper
        c = job['choice']
        wants = []
        if c['boost'] and c['engine'] == 'fortuna':
            wants.append(('fortuna', ['torch', 'fortuna']))
        if c['upscale']:
            wants.append(('upscale', ['torch', 'up-' + c['upscale']]))
        if c['whisper']:
            wants.append(('whisper', whisper.needed(c['whisper'])))
        if c['vocals']:
            wants.append(('vocals', ['torch', 'vocals']))
        todo = []
        for _feature, names in wants:
            todo += [n for n in names if n not in todo and not packs.have(n)]
        if not todo:
            self._skip(job, 'setup')
            return
        weights = {n: max(1, packs.missing_bytes([n])) for n in todo}
        total, done, failed = sum(weights.values()), 0, {}
        self._step(job, 'setup', 'Getting ready for a one-time download.', None)
        for n in todo:
            def report(pct, sentence, n=n, done=done):
                self._step(job, 'setup', sentence, 100.0 * (done + weights[n] * pct / 100.0) / total, force=False)
            try:
                packs.ensure(n, report, lambda: bool(job.get('cancel')))
            except Cancelled:
                raise
            except Exception as e:  # noqa: BLE001
                lg.warning('[%s] one-time download of %s failed: %s', job['id'][:8], n, e, exc_info=not isinstance(e, packs.PackError))
                failed[n] = str(e).rstrip('.') or type(e).__name__
            done += weights[n]
        for feature, names in wants:
            why = next((failed[n] for n in names if n in failed and n != 'whisper-cuda'), None)
            if not why:
                continue   # (Whisper's NVIDIA engine failing only means Whisper runs on the processor)
            if feature == 'fortuna':
                c['engine'] = 'rife'
                self._note(job, f'the Fortuna FPS Booster couldn\'t be set up, so RIFE was used instead ({why})')
            elif feature == 'upscale':
                c['upscale'] = None
                self._note(job, f'the AI upscaler couldn\'t be set up, so the video keeps its own size ({why})')
            elif feature == 'whisper':
                c['whisper'] = None
                self._note(job, f'Whisper subtitles couldn\'t be set up ({why})')
            else:
                c['vocals'] = False
                self._note(job, f'Split vocals couldn\'t be set up ({why})')

    def _step(self, job, key, sentence, pct: float | None = 0.0, force=True):
        """Moves the card to a step. pct=None means "can't be measured": the bar shows activity instead."""
        plan, seen = job.setdefault('_plan', []), job.setdefault('_seen', [])
        if key not in plan:
            plan.append(key)
            plan.sort(key=STEP_ORDER.index)
        if key not in seen:
            # steps that were planned but turned out not to be needed drop out of the count
            plan[:] = [s for s in plan if s in seen or STEP_ORDER.index(s) >= STEP_ORDER.index(key)]
            seen.append(key)
            force = True
            lg.debug('[%s] step %d of %d (%s): %s', job['id'][:8], plan.index(key) + 1, len(plan), key, sentence)
        job.update(status='downloading', step=plan.index(key) + 1, steps=len(plan), busy=pct is None,
                   percent=0.0 if pct is None else round(max(0.0, min(100.0, pct)), 1), detail=sentence, error=None)
        self._send(job, force)

    def _skip(self, job, key):
        plan = job.get('_plan') or []
        if key in plan and key not in job.get('_seen', []):
            plan.remove(key)

    @staticmethod
    def _note(job, text):
        job.setdefault('_notes', []).append(text)

    def _method(self, job, key):
        """How the video is actually being got. A job asked for as a screen capture often ends up a plain
        download (the hidden browser found the video's own address), and the card and log say so."""
        text = METHODS[key]
        if job.get('method') != text:
            if job.get('method'):
                lg.info('[%s] acquisition method: %s (was: %s)', job['id'][:8], text, job['method'])
            else:
                lg.info('[%s] acquisition method: %s', job['id'][:8], text)
            job['method'] = text
            self._send(job)

    @staticmethod
    def _phase(job, name):
        """Starts timing a phase of the job (acquisition, validation, processing, finalization); the one
        running before it stops. The times are shown on the card and logged when the job ends."""
        now = time.monotonic()
        t = job.setdefault('_phase', {})
        if t.get('name'):
            took = job.setdefault('times', {})
            took[t['name']] = round(took.get(t['name'], 0) + now - t['at'], 1)
        t.update(name=name, at=now)

    # ---- the hidden browser's look, while the picker waits
    def browser_look(self, url: str, res: dict, progress=None) -> dict:
        """The downloader couldn't read this page (res is its "record" answer). The page is opened in the hidden
        browser, the way a download would, to find the video's own address there (choosing the dubbed version
        if the page offers one). When one is found and the downloader can read it, the picker gets its normal
        list of sizes; what was found is kept so the download can start from it. Otherwise res is returned."""
        if not self.browser or res.get('kind') != 'record':
            return res
        res = {**res, 'looked': True}
        import yt_dlp
        import recorder
        look = {'id': 'look' + uuid.uuid4().hex, 'url': url, 'choice': clean_choice(None), 'cancel': False,
                'done_count': 0}
        tag = look['id'][:8]
        started = time.monotonic()
        with self.lock:
            old = self.looks.get(url)
            if old:
                old['cancel'] = True
            self.looks[url] = look
        folder = temp_dir() / look['id']

        def say(text):
            if progress:
                try:
                    progress(text)
                except Exception:
                    pass

        def report(_pct, detail):
            say(detail)

        lg.info('[%s] the downloader can\'t read this page: looking for the video in the hidden browser', tag)
        say('The downloader can\'t read this page, so the hidden browser is looking for the video on it.')
        def readable(links, st, headers, kinds, page, subs, session):
            """The first found address the downloader can read, as the picker's answer; None if none can."""
            for link in [u for u in links if u.startswith(('http://', 'https://'))][:3]:
                if look.get('cancel'):
                    return None
                errors: list[str] = []
                sent = {k: v for k, v in (headers.get(link) or {}).items() if k in SAFE_HEADERS}
                sent['Referer'] = referer_for(link, sent.get('Referer') or page)
                if st.get('ua'):
                    sent.setdefault('User-Agent', st['ua'])
                opts = {**ydl_base(applog.YtdlpLog(tag, errors)), 'http_headers': sent, 'format': 'bv*+ba/b/b*'}
                try:
                    with yt_dlp.YoutubeDL(opts) as ydl:
                        clean = ydl.sanitize_info(ydl.extract_info(link, download=False))
                except Exception as e:  # noqa: BLE001
                    lg.info('[%s] the found link can\'t be read: %s', tag, applog.short(errors[-1] if errors else e, 300))
                    self._mark_tried(session, link, 'could not be read')
                    continue
                d = clean.get('duration')
                dur = st.get('duration') or 0
                if dur > 0 and d and abs(d - dur) > max(5, dur * 0.1):
                    lg.info('[%s] a found link is %.0fs long, the page\'s video is %.0fs: skipped', tag, d, dur)
                    self._mark_tried(session, link, 'is not the page\'s video (wrong length)')
                    continue
                options = describe_formats(clean)
                if not options:
                    self._mark_tried(session, link, 'offered nothing to download')
                    continue
                title = re.sub(r'\s+', ' ', st.get('title') or '').strip() or (urlparse(url).hostname or '').removeprefix('www.') or url
                named = title_for_version(title, look.get('_page_lang'))
                if named != title:
                    lg.info('[%s] the page\'s title names the subtitled version; the dub was chosen and loaded, so the '
                            'name says dub', tag)
                    title = named
                find = {'at': time.time(), 'links': [link] + [u for u in links if u != link], 'headers': headers,
                        'kinds': kinds, 'page': page, 'st': st, 'subs': subs, 'folder': str(folder), 'title': title,
                        'page_lang': look.get('_page_lang'), 'server': look.get('_server')}
                with self.lock:
                    self._drop_found(url)
                    self.found[url] = find
                    for k in [k for k, f in self.found.items() if time.time() - f['at'] > INFO_TTL]:
                        self._drop_found(k)
                lang = describe_language(look.get('_page_lang'), '', [])
                lg.info('[%s] the hidden browser found the video: %d choices, %d subtitle file(s)%s%s, %.1fs', tag,
                        len(options), len(subs), f', {lang}' if lang else '',
                        f', on the page\'s server {look["_server"] + 1}' if look.get('_server') is not None else '',
                        time.monotonic() - started)
                applog.note_name(title)
                return {**res, 'kind': 'video', 'title': title, 'uploader': '', 'site': 'Found by the hidden browser',
                        'duration': clean.get('duration') or dur or None, 'thumb': None, 'live': bool(clean.get('is_live')),
                        'options': options, 'subs': [], 'default': options[0]['id'], 'found': True,
                        'language': lang, 'sub_files': len(subs)}
            return None

        session = None
        try:
            session = self.browser.open(url, look, folder / 'browser', report,
                                        lambda: bool(look.get('cancel')) or time.monotonic() - started > LOOK_MAX)
            links, st = session.sniff()
            while True:
                if links:
                    say('Found the video on the page. Asking it which sizes it has.')
                    try:
                        subs = session.subtitles()
                    except Exception:
                        lg.debug('[%s] no subtitles collected', tag, exc_info=True)
                        subs = []
                    out = readable(links, st, dict(session.link_headers), dict(session.link_kinds), session.page,
                                   subs, session)
                    if out:
                        return out
                    lg.info('[%s] none of the %d link(s) the hidden browser found could be read', tag, len(links))
                    # the page's server may be the problem: its other servers are tried, with the page's own controls
                    if look.get('cancel') or not self._next_server(session, 'its video\'s address could not be read'):
                        break
                    links, st = session.sniff()
                    continue
                lg.info('[%s] the hidden browser found no direct link (%.0fs)', tag, time.monotonic() - started)
                break
        except recorder.RecorderError as e:
            lg.info('[%s] the hidden browser couldn\'t look: %s', tag, e)
        except Exception as e:  # noqa: BLE001 - the picker still offers recording
            if look.get('cancel'):
                lg.info('[%s] the look was stopped', tag)
            else:
                lg.warning('[%s] the hidden browser\'s look failed: %s', tag, applog.short(e, 300), exc_info=True)
        finally:
            if session is not None:
                try:
                    session.close()
                except Exception:
                    pass
            with self.lock:
                if self.looks.get(url) is look:
                    del self.looks[url]
        shutil.rmtree(folder, ignore_errors=True)
        return res

    @staticmethod
    def _mark_tried(session, link, how):
        net = getattr(session, 'net', None)
        if net is not None:
            net.tried[link] = how

    @staticmethod
    def _next_server(session, why) -> bool:
        """The page's next server (recorder.Session.next_server); False where there is none, or no way to ask."""
        step = getattr(session, 'next_server', None)
        return bool(step and step(why))

    def stop_look(self, url: str):
        with self.lock:
            look = self.looks.get(url)
        if look:
            look['cancel'] = True

    def _drop_found(self, url):
        f = self.found.pop(url, None)
        if f:
            shutil.rmtree(f['folder'], ignore_errors=True)

    def _take_found(self, url):
        with self.lock:
            f = self.found.pop(url, None)
        if f and time.time() - f['at'] < INFO_TTL:
            return f
        if f:
            shutil.rmtree(f['folder'], ignore_errors=True)
        return None

    def _via_found(self, job, tmp: Path, find: dict) -> bool:
        """The download of a video the hidden browser found while the picker was open: straight from that
        address, at the size picked. False if the address no longer works (the page is then opened again)."""
        tag = job['id'][:8]
        job.update(title=find['title'], _title=find['title'], _subs=list(find['subs']), _site=urlparse(job['url']).hostname or '')
        if find.get('page_lang'):
            job['_page_lang'] = find['page_lang']
        if find.get('server') is not None:
            job['_server'] = find['server']   # if the page is opened again, the server that worked is chosen
        self._language(job)
        self._send(job)
        lg.info('[%s] using the address the hidden browser found %.0fs ago', tag, time.time() - find['at'])
        try:
            if self._try_links(job, tmp, find['links'], find['st'], find['page'], find['headers'], find['kinds'], {},
                               keep_choice=True):
                return True
        finally:
            shutil.rmtree(find['folder'], ignore_errors=True)
        lg.info('[%s] the found address no longer works: opening the page again', tag)
        return False

    def _worker(self):
        while True:
            job = self.jobs.get(self.q.get())
            if not job or job.get('cancel'):
                continue
            tmp = temp_dir() / job['id']
            tag = job['id'][:8]
            choice = job['choice']
            started = time.monotonic()
            lg.info('[%s] job start: %s (%s)', tag, job['url'], choice)
            try:
                job['choice'] = choice = dict(choice)
                job.pop('times', None)
                job.pop('method', None)
                self._plan(job, ['setup'])
                if not job.get('_edit') and not job.get('_resume'):   # these work on a file on this PC
                    self._wait_turn(job)
                self._setup(job)
                extra = self._extras(choice)
                self._phase(job, 'acquisition')
                if job.get('_resume'):
                    self._carry_on(job)
                elif job.get('_edit'):
                    self._plan(job, ['convert' if choice['kind'] == 'audio' else 'save', 'finish', *extra])
                    self._edit_copy(job)
                elif choice['kind'] == 'record':
                    self._plan(job, ['open', 'record', 'save', 'finish', *extra])
                    self._via_browser(job, tmp)
                else:
                    if choice['kind'] == 'audio':
                        self._plan(job, ['download', 'convert', 'finish', *extra])
                    else:
                        self._plan(job, ['download', 'finish', *extra, *(['process'] if choice['two'] or choice['subs'] else [])])
                    self._method(job, 'download')
                    find = self._take_found(job['url'])
                    try:
                        if find:
                            self._plan(job, ['open', 'download', 'finish', *extra, *(['process'] if choice['subs'] else [])])
                            if not self._via_found(job, tmp, find):
                                if not self.browser:
                                    raise RuntimeError('The address the hidden browser found no longer works.')
                                self._plan(job, ['open', 'record', 'save', 'finish', *extra])
                                self._via_browser(job, tmp)
                        else:
                            self._download(job, tmp)
                    except Exception as e:
                        if find:
                            raise
                        if job.get('cancel') or isinstance(e, Cancelled) or job['done_count'] or not self.browser \
                                or not BROWSER_FALLBACK.search(str(e)) or THROTTLED.search(str(e)):
                            raise
                        lg.warning('[%s] yt-dlp can\'t handle this page (%s): trying the hidden browser', tag, applog.short(e, 300))
                        self._plan(job, ['open', 'record', 'save', 'finish', *extra])
                        self._via_browser(job, tmp)
                if job.get('cancel'):
                    raise Cancelled()
                self._phase(job, None)
                outcome = 'error' if job['status'] == 'error' else 'ok'
                if job.get('_notes') and job['status'] != 'error':
                    outcome = 'ok, with a note'          # the card shows the note the way it shows an error
                    said = '; and '.join(job['_notes'])
                    job.update(status='error', retry=False, detail='', busy=False,
                               note=said[0].upper() + said[1:] + '.',   # the card: a tick, "Saved", then this
                               error='Saved to your library, but ' + said + '.'
                               + (f' ({times_text(job.get("times"))})' if job.get('times') else ''))
                    self._send(job)
                if job['status'] != 'error':
                    if not job.get('_edit'):
                        polite.fine(job['url'])
                    self._finish(job)
                lg.info('[%s] job finished in %.1fs: %s saved, status %s, method: %s, %s', tag, time.monotonic() - started,
                        job['done_count'], outcome, job.get('method') or '?',
                        times_text(job.get('times')))
            except Cancelled:
                lg.info('[%s] job cancelled', tag)
                self._finish(job)
            except Exception as e:  # shown on the card, with Retry
                if job.get('cancel'):
                    lg.info('[%s] job cancelled (%s)', tag, applog.short(e))
                    self._finish(job)
                else:
                    self._phase(job, None)
                    lg.error('[%s] job failed: %s (method: %s, %s)', tag, e, job.get('method') or '?', times_text(job.get('times')),
                             exc_info=True)
                    error = nice_error(str(e))
                    if polite.note_error(job['url'], str(e), e):
                        error = ('The site asked Basilisk 7 to slow down (too many requests), so downloads from it '
                                 f'wait {wait_words(polite.cooling(job["url"]))} first. Retry, or let the queue carry on.')
                    job.update(status='error', retry=True, error=error, detail='', busy=False)
                    self._send(job)
            finally:
                self._settle_aside(job)
                shutil.rmtree(tmp, ignore_errors=True)
                self._save_queue()

    _nice_error = staticmethod(nice_error)

    def _wait_turn(self, job):
        """Waits while the site is cooling down after "too many requests", and leaves a short gap between jobs."""
        def tell(left):
            job.update(detail=f'The site asked to slow down: starting in {wait_words(left)}.', busy=True)
            self._send(job, force=False)
        if not polite.wait_turn(job['url'], lambda: bool(job.get('cancel')), tell):
            raise Cancelled()

    # ---- a file of the same name is already in the folder: ask, never overwrite silently
    NAME_WAIT = 600  # seconds to wait for an answer before keeping both files

    def taken(self, folder: Path, stem: str, audio: bool = False) -> Path | None:
        """The file in folder that already uses this name for the same kind of file (a video for a video, any
        extension; an audio file for an audio file), if there is one. An MP3 and an MP4 of one title can share it."""
        kinds = AUDIO_EXTS if audio else VIDEO_EXTS
        try:
            for f in Path(folder).iterdir():
                if f.is_file() and f.stem.lower() == stem.lower() and f.suffix.lower() in kinds:
                    return f
        except OSError:
            pass
        return None

    def free_name(self, folder: Path, stem: str, audio: bool = False) -> str:
        stem = fit_name(stem)
        n = 2
        while self.taken(folder, f'{stem} ({n})', audio):
            n += 1
        return f'{stem} ({n})'

    def ask_name(self, job, folder: Path, stem: str) -> tuple[str, bool]:
        """Returns (name to save under, replace the file already there?). Asks the window when the name is
        taken. Closing the question, cancelling it or no answer keeps both files (the new one gets " (2)")."""
        folder = Path(folder)
        stem = fit_name(clean_name(stem)) or 'Video'
        audio = job['choice']['kind'] == 'audio'
        replace = False
        while self.taken(folder, stem, audio):
            suggest = self.free_name(folder, stem, audio)
            if not (self.can_ask and self.can_ask()):
                lg.info('[%s] name taken and no window to ask: keeping both files', job['id'][:8])
                stem = suggest
                break
            ask = {'event': threading.Event(), 'answer': None}
            self.asks[job['id']] = ask
            lg.info('[%s] a file with this name is already in the folder: asking for another name', job['id'][:8])
            self.emit({'type': 'name_clash', 'id': job['id'], 'name': stem, 'suggest': suggest,
                       'existing': self.taken(folder, stem, audio).name})
            job.update(detail='A file with this name is already there: waiting for you to pick a name.', busy=True)
            self._send(job)
            end = time.time() + self.NAME_WAIT
            try:
                while not ask['event'].wait(0.5):
                    if job.get('cancel'):
                        raise Cancelled()
                    if time.time() > end:
                        break
            finally:
                self.asks.pop(job['id'], None)
            action, name = ask['answer'] or ('keep', '')
            if action == 'replace':
                lg.info('[%s] name taken: replacing the file already there', job['id'][:8])
                self._set_aside(job, self.taken(folder, stem, audio))
                replace = True
                continue   # the name is free now (checked again in case another file of that kind has it too)
            if action == 'rename' and fit_name(clean_name(name or '')).strip():
                stem = fit_name(clean_name(name))
                continue  # checked again: the new name may be taken too
            lg.info('[%s] name taken: keeping both files', job['id'][:8])
            stem = suggest
        return stem, replace

    ASIDE = '.b7-old'

    def _set_aside(self, job, old: Path | None):
        """Replace: the file already there is renamed out of the way, and deleted only once the new one has
        landed (see _settle_aside). A failed or cancelled download puts it back, so it is never lost."""
        if not old:
            return
        aside = old.with_name(old.stem + self.ASIDE + old.suffix)
        aside.unlink(missing_ok=True)
        os.replace(old, aside)
        job.setdefault('_aside', []).append((str(old), str(aside)))

    def _settle_aside(self, job):
        for old, aside in job.pop('_aside', []):
            try:
                if job.get('done_count'):
                    Path(aside).unlink(missing_ok=True)
                    lg.info('[%s] the replaced file is deleted', job['id'][:8])
                    if not Path(old).exists():   # the new file has another extension: the old entry goes too
                        norm = os.path.normcase(os.path.abspath(old))
                        with self.lib.lock:
                            gone = [e for e in self.lib.entries if os.path.normcase(os.path.abspath(e['path'])) == norm]
                            for e in gone:
                                self.lib.entries.remove(e)
                                self.lib.drop_thumbs(e['id'])
                            if gone:
                                self.lib.save()
                        for e in gone:
                            self.emit({'type': 'removed', 'id': e['id']})
                elif Path(aside).exists() and not Path(old).exists():
                    os.replace(aside, old)
                    lg.info('[%s] nothing new was saved: the file it was to replace is put back', job['id'][:8])
            except OSError:
                lg.warning('[%s] could not tidy the replaced file', job['id'][:8], exc_info=True)

    def answer_name(self, job_id: str, action: str, name: str = '') -> bool:
        ask = self.asks.get(job_id)
        if not ask:
            return False
        ask['answer'] = (action if action in ('rename', 'replace', 'keep') else 'keep', str(name or ''))
        ask['event'].set()
        return True

    def _download(self, job, tmp: Path, url: str | None = None, extra: dict | None = None, choice: dict | None = None):
        import yt_dlp
        from yt_dlp.postprocessor.common import PostProcessor
        from yt_dlp.utils import DownloadCancelled, DownloadError

        downloader = self
        choice = choice or job['choice']
        audio_only = choice['kind'] == 'audio'
        errors: list[str] = []
        seen = {'done': {}}
        tmp.mkdir(parents=True, exist_ok=True)
        cancelled = lambda: bool(job.get('cancel'))  # noqa: E731

        def check():
            if job.get('cancel'):
                raise DownloadCancelled()

        def on_progress(d):
            check()
            info = d.get('info_dict') or {}
            self._describe(job, info)
            fid = str(info.get('format_id') or 'x')
            done = d.get('downloaded_bytes') or 0
            if d['status'] == 'finished':
                seen['done'][fid] = done or d.get('total_bytes') or seen['done'].get(fid, 0)
                return
            if d['status'] != 'downloading':
                return
            total = d.get('total_bytes') or d.get('total_bytes_estimate')
            if not total and d.get('fragment_count') and d.get('fragment_index'):
                total = done * d['fragment_count'] / d['fragment_index']
            parts = info.get('requested_formats') or [info]
            grand, known = 0.0, True
            for f in parts:
                k = str(f.get('format_id') or 'x')
                size = total if k == fid else seen['done'].get(k) or _size_of(f, info.get('duration'))
                if not size:
                    known = False
                grand += size or 0
            before = sum(v for k, v in seen['done'].items() if k != fid)
            if known and grand:
                pct, so_far, whole = 100.0 * (before + done) / grand, before + done, grand
            elif total:
                pct, so_far, whole = 100.0 * done / total, done, total
            else:
                pct, so_far, whole = None, done, None
            if len(parts) > 1:
                what = 'audio track' if info.get('vcodec') == 'none' else 'video track'
            else:
                what = 'audio' if audio_only or info.get('vcodec') == 'none' else 'video'
            if 'video' in what and info.get('height'):
                fps = info.get('fps')
                what += f' ({res_label(info)[1]}{f", {round(fps)} fps" if fps else ""})'
            speed = d.get('speed')
            if whole:
                s = f'Downloading the {what}: {human_size(so_far)} of {human_size(whole)}'
            else:
                s = f'Downloading the {what}: {human_size(so_far)} so far'
            if speed:
                s += f' at {human_size(speed)}/s'
                if whole and whole > so_far:
                    s += f', {human_time((whole - so_far) / speed)} left'
            self._step(job, 'download', s + '.', pct, force=False)

        watch = _Watch(self, job, tmp)

        def on_pp(d):
            check()
            pp = d.get('postprocessor')
            if pp in ('MoveFiles', 'Record', 'Hook', 'Mp3'):
                return
            if d['status'] == 'started':
                sentence = PP_SENTENCES.get(pp) or 'Repairing the downloaded stream so it plays everywhere.'
                info = d.get('info_dict') or {}
                srcs = info.get('__files_to_merge') or [info.get('filepath')]
                expected = sum(os.path.getsize(f) for f in srcs if f and os.path.exists(f))
                watch.start(sentence, expected)
            else:
                watch.stop(done=True)

        class RecordPP(PostProcessor):
            def run(self, info):
                try:
                    downloader._record(job, info, self._downloader)
                except Cancelled:
                    raise DownloadCancelled() from None
                return [], info

        class Mp3PP(PostProcessor):
            """Audio only: converts to MP3 with ffmpeg's own progress feed, so the bar is exact."""

            def run(self, info):
                src = info.get('filepath')
                if not src:
                    return [], info
                # the download has a private name (see AUDIO_TMPL) so it never meets a video already in the folder
                dst = re.sub(r'\.b7-audio\.[^.\\/]+$', '', src)
                dst = (dst if dst != src else os.path.splitext(src)[0]) + '.mp3'
                if src.lower().endswith('.mp3'):
                    if src != dst:
                        os.replace(src, dst)
                        info['filepath'] = dst
                    return [], info
                dur = info.get('duration')
                if not dur:
                    try:
                        dur = float(probe(src).get('format', {}).get('duration') or 0)
                    except (TypeError, ValueError):
                        dur = 0
                sentence = 'Converting the audio to MP3 at the highest quality setting.'
                downloader._step(job, 'convert', sentence, 0.0 if dur else None)
                try:
                    ffmpeg_run(['-i', src, '-vn', '-c:a', 'libmp3lame', '-q:a', '0', '-map_metadata', '-1',
                                '-fflags', '+bitexact', dst], dur,
                               lambda p: downloader._step(job, 'convert', sentence, p, force=False), cancelled)
                except Cancelled:
                    raise DownloadCancelled() from None
                info['filepath'], info['ext'] = dst, 'mp3'
                return [src], info

        def describe_selected(info):
            self._describe(job, info)
            self._send(job)

        def language_selected(info):
            # after format selection: the audio yt-dlp actually picked is known only from here on
            self._language(job, info)
            self._send(job)

        def pick_name(info):
            # runs after the format is chosen and before the file name is made: ask if the name is taken
            if job.get('_name'):
                stem = job['_name']
            else:
                stem = job.get('_title') or info.get('title') or 'Video'
                stem, job['_replace'] = downloader.ask_name(job, Path(downloader.lib.settings['folder']), stem)
                job['_name'] = stem
            info['vg_name'] = stem
            ydl.params['overwrites'] = bool(job.get('_replace'))

        job['_ylog'] = ylog = applog.YtdlpLog(job['id'], errors)
        opts = {
            **ydl_base(ylog),
            'paths': {'home': self.lib.settings['folder'], 'temp': str(tmp)},
            # audio only: the stream is saved under a private name first, since yt-dlp counts a file already at
            # its name as "already downloaded" (a video of the same title would be converted and then deleted)
            'outtmpl': {'default': '%(vg_name).150B.b7-audio.%(ext)s' if audio_only else '%(vg_name).150B.%(ext)s'},
            'overwrites': bool(job.get('_replace')),  # only when you said to replace the file already there
            'concurrent_fragment_downloads': polite.pieces(job['url']),
            'progress_hooks': [on_progress],
            'postprocessor_hooks': [on_pp],
        }
        opts.update(format_options(choice))
        if choice.get('subs') and not audio_only:
            opts.update(writesubtitles=any(not s['auto'] for s in choice['subs']),
                        writeautomaticsub=any(s['auto'] for s in choice['subs']),
                        subtitleslangs=[re.escape(s['code']) for s in choice['subs']],
                        subtitlesformat='srt/vtt/ass/best',
                        postprocessors=[{'key': 'FFmpegEmbedSubtitle', 'already_have_subtitle': False}])
        opts.update(extra or {})
        self._step(job, 'download', 'Getting the video\'s details from the site.', None)
        cached = self.inspector.take(job['url']) if url is None else None
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                ydl.add_post_processor(RecordPP(), when='after_move')
                if audio_only:
                    ydl.add_post_processor(Mp3PP(), when='post_process')
                ydl.add_post_processor(_hook_pp(describe_selected), when='pre_process')
                ydl.add_post_processor(_hook_pp(language_selected), when='before_dl')
                ydl.add_post_processor(_hook_pp(pick_name), when='video')
                if cached:
                    # What the picker already learned about the link: no second trip to the site.
                    # If its addresses have gone stale, yt-dlp fetches the page again by itself.
                    f = tmp / 'info.json'
                    f.write_text(json.dumps(cached), 'utf-8')
                    ydl.download_with_info_file(str(f))
                else:
                    ydl.extract_info(url or job['url'], download=True)
        except DownloadCancelled:
            raise Cancelled() from None
        except DownloadError as e:
            if job.get('cancel'):
                raise Cancelled() from None
            said = errors[-1] if errors else str(e)
            if not job['done_count'] and choice.get('subs') and re.search(r'subtitle', said, re.I):
                # the site refused the subtitles (common with auto-captions): the video matters more
                lg.warning('[%s] subtitles failed (%s): downloading without them', job['id'][:8], applog.short(said, 300))
                watch.stop()
                self._note(job, 'the site wouldn\'t hand over the subtitles, so it has none')
                return self._download(job, tmp, url, extra, {**choice, 'subs': []})
            if not job['done_count']:
                raise RuntimeError(errors[-1] if errors else str(e)) from None
            lg.warning('[%s] error after the file was saved: %s', job['id'][:8], applog.short(e, 300))
        finally:
            watch.stop()
        if job.get('cancel'):
            raise Cancelled()
        if not job['done_count']:
            raise RuntimeError(errors[-1] if errors else 'Nothing was downloaded.')

    # ---- pages yt-dlp can't read: play them in a hidden browser window (see recorder.py)
    def _via_browser(self, job, tmp: Path):
        import recorder
        tag = job['id'][:8]
        host = (urlparse(job['url']).hostname or '').removeprefix('www.')
        job['_site'] = host
        job['_rec_step'] = 'open'
        self._method(job, 'browser-search')
        self._step(job, 'open', 'Opening the page in a hidden browser window.', None)

        def report(pct, detail):
            self._step(job, job['_rec_step'], detail, pct, force=False)

        session = self.browser.open(job['url'], job, tmp / 'browser', report, lambda: bool(job.get('cancel')))
        subs = []
        try:
            links, st = session.sniff()
            title = re.sub(r'\s+', ' ', st.get('title') or '').strip() or host or 'Recording'
            title = title_for_version(title, job.get('_page_lang'))
            job.update(title=title, _title=title)
            self._language(job)
            self._send(job)
            try:
                subs = session.subtitles()
            except Exception:
                lg.debug('[%s] no subtitles collected', tag, exc_info=True)
            job['_subs'] = subs
            # 1) A direct link the page loaded: yt-dlp downloads it at full speed and quality.
            net = getattr(session, 'net', None)
            tried = net.tried if net is not None else {}
            if self._try_links(job, tmp, links, st, session.page, getattr(session, 'link_headers', None),
                               getattr(session, 'link_kinds', None), tried):
                return
            if net is not None and any('HTTP 4' in v for v in tried.values()):
                # refused: most often an address that only works for a short while. One fresh one is asked for.
                links, st = session.refresh()
                if links and self._try_links(job, tmp, links, st, session.page, session.link_headers,
                                             session.link_kinds, tried):
                    return
            # the page's server may be down or refusing: its other servers are tried, with the page's own controls
            while links and self._next_server(session, 'its video\'s address could not be downloaded'):
                links, st = session.sniff()
                if links and self._try_links(job, tmp, links, st, session.page, session.link_headers,
                                             session.link_kinds, tried):
                    return
            if net is not None:
                job['_detect'] = net.report(st)
                lg.info('[%s] no direct download: %s', tag, net.explain(st))
            # 2) Record it as it plays.
            job['_rec_step'] = 'record'
            self._method(job, 'record')
            self._plan(job, ['open', 'record', 'save', 'finish', *self._extras(job['choice'])], seen=['open'])
            self._step(job, 'record', 'Getting the video ready to record from its start.', None)
            while True:
                try:
                    result = session.record()
                    break
                except recorder.RecorderError as e:
                    # it never played: the page's server may be down. Another one is tried before giving up.
                    if e.code != 'no-play' or not self._next_server(session, 'the video would not play'):
                        raise
                    links, st = session.sniff()
                    if links and self._try_links(job, tmp, links, st, session.page, session.link_headers,
                                                 session.link_kinds, tried):
                        return
                    job['_rec_step'] = 'record'
                    self._method(job, 'record')
                    self._step(job, 'record', 'Getting the video ready to record from its start.', None)
            try:
                later = session.subtitles()
                if len(later) >= len(subs):
                    job['_subs'] = later
            except Exception:
                lg.debug('[%s] no subtitles collected after recording', tag, exc_info=True)
        except recorder.RecorderError as e:
            lg.warning('[%s] browser grab failed: %s', tag, e)
            why = ''
            net = getattr(session, 'net', None)
            if net is not None and e.code != 'drm':
                job['_detect'] = net.report(session.status)
                why = ' ' + net.explain(session.status)
                lg.info('[%s] what was found: %s', tag, job['_detect'])
            raise RuntimeError(str(e) + why) from None
        finally:
            try:  # what was found, for the log and the self-test (nothing secret is in it)
                job['_detect'] = session.net.report(session.status)
                lg.info('[%s] detection report: %s', tag, job['_detect'])
            except Exception:
                pass
            session.close()
        self._finish_recording(job, result)
        if result.get('partial') and result.get('error'):
            self._note(job, 'the recording stopped early: ' + recorder.FRIENDLY.get(result['error'], result['error']))
        if result.get('left_out'):
            n = result['left_out']
            self._note(job, f'{n} break{"s" if n > 1 else ""} where the player showed a different video (ads, most '
                            f'likely, {human_time(result.get("left_out_seconds"))} in all) left out of the recording')

    def _try_links(self, job, tmp, links, st, page, link_headers=None, link_kinds=None, tried=None,
                   keep_choice=False) -> bool:
        """Hands the addresses found (already best first) to the downloader, one after another, each asked for
        the way the page's player asked for it. tried: filled with how each attempt ended."""
        tag = job['id'][:8]
        links = [u for u in links if u.startswith(('http://', 'https://'))]
        tried = {} if tried is None else tried
        dur = st.get('duration') or 0

        def same_video(info, *, incomplete=False):  # skips ads and previews: their length doesn't match
            d = info.get('duration')
            if dur > 0 and d and abs(d - dur) > max(5, dur * 0.1):
                return f'{d:.0f}s long, the page\'s video is {dur:.0f}s'
            return None

        headers = {}
        if st.get('ua'):
            headers['User-Agent'] = st['ua']
        choice = {**job['choice'], 'kind': 'audio' if job['choice']['kind'] == 'audio' else 'video', 'subs': []}
        if not keep_choice:  # (a size picked from the picker's list is kept; a recording's choice has none)
            choice.update(height=None, fps=None)
        plan_before, seen_before = list(job.get('_plan') or []), list(job.get('_seen') or [])
        queue, no_subs, i = list(links[:4]), False, -1
        while queue:
            link = queue.pop(0)
            i += 1
            if job.get('cancel'):
                raise Cancelled()
            lg.info('[%s] trying the direct link %d: %s', tag, i + 1, link[:300])
            # Only what the player itself sent for this link: which page asked, the browser's name, and the
            # cookies the browser sent to that same site (the downloader keeps them to that site). Never a
            # login header, and never the page's full address to another site.
            sent = {k: v for k, v in ((link_headers or {}).get(link) or {}).items() if k in SAFE_HEADERS}
            sent['Referer'] = referer_for(link, sent.get('Referer') or page)
            self._plan(job, ['open', 'download', 'process', 'finish', *self._extras(choice),
                             *(['convert'] if choice['kind'] == 'audio' else [])], seen=['open'])
            self._method(job, 'browser-link')
            try:
                self._download(job, tmp / f'link{i}', url=link, choice=choice, extra={
                    'http_headers': {**headers, **sent}, 'match_filter': same_video,
                    'writesubtitles': not no_subs, 'allsubtitles': not no_subs, 'subtitlesformat': 'srt/vtt/ass/best',
                    'postprocessors': [] if choice['kind'] == 'audio' or no_subs else
                    [{'key': 'FFmpegEmbedSubtitle', 'already_have_subtitle': False}]})
            except Cancelled:
                raise
            except Exception as e:
                if job.get('cancel'):
                    raise Cancelled() from None
                if 'Postprocessing' in str(e) and not no_subs:
                    # the video came down but its subtitles couldn't be put in: once more without them
                    lg.info('[%s] direct link %d: the subtitles couldn\'t be added (%s): trying without them', tag, i + 1, applog.short(e, 200))
                    no_subs = True
                    queue.insert(0, link)
                    continue
                lg.info('[%s] direct link %d didn\'t work: %s', tag, i + 1, applog.short(e, 300))
                m = re.search(r'HTTP Error (\d{3})', str(e))
                tried[link] = (f'was refused (HTTP {m.group(1)})' if m else
                               'is not the page\'s video (wrong length)' if 'the page\'s video is' in str(e) else
                               'could not be downloaded')
                continue
            tried[link] = 'downloaded' if job['done_count'] else 'gave nothing'
            no_subs = False
            if job['done_count']:
                lg.info('[%s] got it from the direct link, no recording needed', tag)
                return True
        job['_plan'], job['_seen'] = plan_before, seen_before
        self._method(job, 'browser-search')
        return False

    def _finish_recording(self, job, result: dict):
        """Turns the browser's recording (WebM/MP4 straight from MediaRecorder) into a normal MP4 or MP3."""
        tag = job['id'][:8]
        src = result['path']
        audio = job['choice']['kind'] == 'audio'
        folder = Path(self.lib.settings['folder'])
        folder.mkdir(parents=True, exist_ok=True)
        base = clean_name(job.get('_title') or 'Recording') or 'Recording'
        ext = '.mp3' if audio else '.mp4'
        if not job.get('_name'):
            job['_name'], job['_replace'] = self.ask_name(job, folder, base)
        base = job['_name']
        out = folder / (base + ext)
        if out.exists() and job.get('_replace'):
            out.unlink()
        sentence = 'Converting the recording to MP3.' if audio else 'Saving the recording as an MP4 file.'
        mime = (result.get('mime') or '').lower()
        r = run([tool('ffprobe'), '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name',
                 '-of', 'csv=p=0', src], 120)
        vcodec = (r.stdout or '').strip().lower()
        try:
            dur = float(probe(src).get('format', {}).get('duration') or 0) or float(result.get('duration') or 0)
        except (TypeError, ValueError):
            dur = 0.0
        if dur < 0:
            dur = 0.0
        lg.info('[%s] recording is %s (%s), %s, %.1fs', tag, vcodec or '?', mime, human_size(os.path.getsize(src)), dur)
        self._step(job, 'save', sentence, 0.0 if dur else None)
        base_in = ['-fflags', '+genpts', '-i', src]
        clean = ['-map_metadata', '-1', '-fflags', '+bitexact']
        attempts = []
        if audio:
            attempts.append(base_in + ['-vn', '-c:a', 'libmp3lame', '-q:a', '0', *clean, str(out)])
        else:
            if vcodec == 'h264':  # already the right kind of video: keep it exactly as recorded
                attempts.append(base_in + ['-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', *clean, str(out)])
            attempts.append(base_in + ['-c:v', 'libx264', '-preset', 'veryfast', '-crf', '18', '-pix_fmt', 'yuv420p',
                                       '-bsf:v', 'filter_units=remove_types=6',
                                       '-c:a', 'aac', '-b:a', '192k', *clean, str(out)])
        for args in attempts:
            try:
                ffmpeg_run(args, dur, lambda p: self._step(job, 'save', sentence, p, force=False),
                           lambda: bool(job.get('cancel')), idle_timeout=1800)
                if out.exists() and out.stat().st_size > 1024:
                    break
            except Cancelled:
                out.unlink(missing_ok=True)
                raise
            except Exception as e:
                lg.warning('[%s] ffmpeg failed: %s', tag, applog.short(e, 1500))
            out.unlink(missing_ok=True)
        else:
            raise RuntimeError('The recording couldn\'t be saved as ' + ext[1:].upper() + '.')
        try:
            dur = float(probe(str(out)).get('format', {}).get('duration') or 0) or result.get('duration')
        except (TypeError, ValueError):
            dur = result.get('duration')
        job['_recorded'] = True
        self._record(job, {'filepath': str(out), 'title': job.get('_title'), 'webpage_url': job['url'],
                           'duration': round(dur) if dur and dur > 0 else None}, None)

    def _edit_copy(self, job):
        """An edit: copies the library's video to "Title (n)" beside it (or takes its sound as an MP3), then
        hands the copy to the usual finishing steps, which boost / enlarge it in place, add subtitles and put
        it in the library. The original file is only read."""
        ed = job['_edit']
        tag = job['id'][:8]
        src = Path(ed['path'])
        if not src.is_file():
            raise RuntimeError('The video isn\'t where the library says it is: it was moved, renamed or deleted.')
        audio = job['choice']['kind'] == 'audio'
        folder = src.parent
        base = fit_name(clean_name(unnumbered(src.stem))) or 'Video'
        title = unnumbered(ed['title']) or base
        if not job.get('_name'):
            job['_name'] = self.free_name(folder, base, audio)   # always a new file: "(2)", "(3)"...
        name = job['_name']
        n = NUMBERED.search(name)
        job['_title'] = f'{title} ({n.group(1)})' if n else name
        job['title'] = job['_title']
        job['_site'] = ed['site']
        job['language'] = ed['language']
        job['method'] = 'edit'
        for k in ('full', ''):  # the original's picture, so the copy looks like it in the library
            f = data_dir() / 'thumbs' / f'{ed["entry"]}{"." + k if k else ""}.jpg'
            if f.is_file():
                job['_cover'] = str(f)
                break
        ext = '.mp3' if audio else src.suffix
        out = folder / (name + ext)
        try:
            dur = float(probe(str(src)).get('format', {}).get('duration') or 0) or float(ed.get('duration') or 0)
        except (TypeError, ValueError):
            dur = 0.0
        lg.info('[%s] edit: copying %s (%s) for %s', tag, src.suffix, human_size(src.stat().st_size), job['choice']['label'] or job['choice']['kind'])
        try:
            if audio:
                sentence = 'Taking the sound out of the video as an MP3 file.'
                self._step(job, 'convert', sentence, 0.0 if dur else None)
                ffmpeg_run(['-i', str(src), '-vn', '-c:a', 'libmp3lame', '-q:a', '0', '-map_metadata', '-1',
                            '-fflags', '+bitexact', str(out)], dur or None,
                           lambda p: self._step(job, 'convert', sentence, p, force=False), lambda: bool(job.get('cancel')))
            else:
                sentence = 'Making a copy of the video to work on. The original stays as it is.'
                self._step(job, 'save', sentence, 0.0)
                total = max(1, src.stat().st_size)
                done = 0
                with open(src, 'rb') as fi, open(out, 'xb') as fo:
                    while True:
                        if job.get('cancel'):
                            raise Cancelled()
                        b = fi.read(8 << 20)
                        if not b:
                            break
                        fo.write(b)
                        done += len(b)
                        self._step(job, 'save', sentence, 100.0 * done / total, force=False)
                shutil.copystat(src, out)
        except BaseException:
            out.unlink(missing_ok=True)
            raise
        if not out.is_file() or out.stat().st_size < 1024:
            out.unlink(missing_ok=True)
            raise RuntimeError('The copy couldn\'t be made.')
        job['_recorded'] = False   # the copy is ours to change: boosting replaces it rather than adding another
        self._record(job, {'filepath': str(out), 'title': job['_title'], 'webpage_url': job['url'] or None,
                           'uploader': ed['uploader'], 'duration': round(dur) if dur > 0 else ed.get('duration')}, None)

    def _language(self, job, info: dict | None = None):
        """Records the language version the job got (job['language'], shown on its card and in the library)."""
        audio, offered = audio_language(info) if info else ('', [])
        text = describe_language(job.get('_page_lang'), audio, offered)
        if text and text != job.get('language'):
            lg.info('[%s] language version: %s (audio track: %s; offered: %s)', job['id'][:8], text,
                    audio or '-', ','.join(offered) or '-')
            job['language'] = text

    def _describe(self, job, info):
        title = job.get('_title') or info.get('title') or info.get('fulltitle')
        if title:
            job['title'] = title
        if info.get('thumbnail'):
            job['thumb_url'] = info['thumbnail']

    def _record(self, job, info, ydl):
        """A file has landed in the download folder: check it, boost / enlarge it if asked, write subtitles,
        tag it, add it to the library, split its vocals. From here on the video is yours: cancelling stops
        whatever is running but keeps the file. When slow optional work follows (boosting, Whisper), the file
        goes into the library first, as it is: a failure or a crash in that work never costs the video."""
        path = info.get('filepath') or info.get('_filename')
        if not path or not os.path.exists(path):
            return
        path = os.path.abspath(path)
        c = job['choice']
        tag = job['id'][:8]
        is_video = Path(path).suffix.lower() in VIDEO_EXTS
        self._phase(job, 'validation')
        self._validate(job, info, path, is_video)
        self._phase(job, 'processing')
        slow = is_video and bool(c.get('boost') or c.get('upscale') or c.get('whisper'))
        early = None
        if slow:
            try:
                early = self._to_library(job, info, path, ydl, early=True)
            except Exception:  # noqa: BLE001 - the full save at the end tries again
                lg.warning('[%s] could not add the video to the library before processing it', tag, exc_info=True)
        self._process(job, info, path, ydl, early)

    CARRY = ('_title', '_site', 'method', 'language', '_cover', '_subs', '_notes', 'times', '_recorded', '_skipped')

    def _resumable(self, job, info, early, **at):
        """Notes how far the slow work on a saved video has got, so it can carry on after the app closes."""
        if not early:
            return
        rec = job.get('_resume_rec') or {
            'info': {k: v for k, v in info.items() if v is None or isinstance(v, (str, int, float, bool))},
            'early': early, 'keep': bool(job.get('_recorded')), 'choice': job['choice']}
        rec.update(at)
        rec['job'] = {k: job[k] for k in self.CARRY if k in job}
        job['_resume_rec'] = rec
        self._save_queue()

    def _carry_on(self, job):
        """Picks up a job the app closed in the middle of: the video is already saved, and the boost carries
        on after the pieces it had finished."""
        r = job['_resume']
        tag = job['id'][:8]
        job.update(r.get('job') or {})
        job['_subs'] = [tuple(x) for x in job.get('_subs') or []]
        if not os.path.exists(r['path']):
            raise RuntimeError('The video it was working on is no longer there.')
        lg.info('[%s] carrying on where it stopped (%s): %s', tag, r.get('stage'), r['path'])
        c = job['choice']
        extra = self._extras(c)
        if r.get('stage') != 'boost':
            extra = [x for x in extra if x != 'boost']
        self._plan(job, ['finish', *extra])
        self._phase(job, 'processing')
        self._process(job, r['info'], r['path'], None, r['early'], r)

    def _process(self, job, info, path, ydl, early, resume=None):
        """The slow work after the video is saved: boost / enlarge, Whisper, the full save, Split vocals."""
        c = job['choice']
        tag = job['id'][:8]
        is_video = Path(path).suffix.lower() in VIDEO_EXTS
        copy, suffix = None, ''
        if resume and resume.get('stage') == 'after':
            copy, suffix = resume.get('copy'), resume.get('suffix') or ''
            if copy and not os.path.exists(copy):
                copy, suffix = None, ''
        elif (c.get('boost') or c.get('upscale')) and is_video:
            self._resumable(job, info, early, stage='boost', path=path)
            try:
                path, copy, suffix = self._enhance(job, path, keep=bool(job.get('_recorded')))
            except Cancelled:
                lg.info('[%s] cancelled while boosting: keeping the video as downloaded', tag)
            except Exception as e:  # noqa: BLE001 - optional: never costs the video itself
                lg.warning('[%s] boosting failed unexpectedly: %s', tag, e, exc_info=True)
                self._note(job, f'the video couldn\'t be boosted ({str(e).rstrip(".") or type(e).__name__})')
            if not job.get('cancel'):
                self._resumable(job, info, early, stage='after', path=path, copy=copy, suffix=suffix)
        else:
            self._skip(job, 'boost')
        if c.get('whisper') and is_video and not job.get('cancel'):
            try:
                self._whisper(job, path)
            except Cancelled:
                lg.info('[%s] cancelled during Whisper: keeping the video without those subtitles', tag)
        else:
            self._skip(job, 'subs')
        self._phase(job, 'finalization')
        # with a boosted copy there are two files to finish: the bar fills once across both
        cover = self._to_library(job, info, path, ydl, span=(0.0, 50.0) if copy else (0.0, 100.0), same=early)
        if copy:
            self._to_library(job, info, copy, ydl, suffix=suffix, span=(50.0, 100.0))
        if c.get('vocals') and not job.get('cancel'):
            self._phase(job, 'processing')
            try:
                self._split(job, info, path, cover)
            except Cancelled:
                lg.info('[%s] cancelled while splitting the vocals', tag)
            except Exception as e:  # noqa: BLE001 - the download itself is fine
                lg.warning('[%s] Split vocals failed: %s', tag, e, exc_info=True)
                self._note(job, f'the vocals couldn\'t be split ({str(e).rstrip(".") or type(e).__name__})')
        else:
            self._skip(job, 'split')
        if job.get('cancel'):
            raise Cancelled()

    def _validate(self, job, info, path: str, is_video: bool):
        """A quick look at what arrived, before any slow work: whether the site left pieces of the stream
        out, and whether the file is as long as it should be. Problems are noted, never fatal."""
        tag = job['id'][:8]
        ylog = job.get('_ylog')
        skipped = ylog.skipped if ylog is not None and not job.get('_recorded') else 0
        try:
            fmt = probe(path).get('format') or {}
            have = float(fmt.get('duration') or 0)
        except Exception:  # noqa: BLE001
            have = 0.0
        want = float(info.get('duration') or 0)
        lg.info('[%s] validation: %s, %.1fs long (expected %s), %d stream piece(s) missing', tag,
                human_size(os.path.getsize(path)), have, f'{want:.1f}s' if want else 'unknown', skipped)
        job['_skipped'] = skipped
        if skipped:
            self._note(job, f'the site never sent {skipped} piece{"s" if skipped != 1 else ""} of the video, '
                            'so it may jump or show damaged pictures there')
        elif want > 0 and have > 0 and have < want * 0.97 - 2:
            self._note(job, f'the saved video is {human_time(have)} long, shorter than the {human_time(want)} expected')

    def _enhance(self, job, path: str, keep: bool) -> tuple[str, str | None, str]:
        """Runs the FPS Booster and/or the AI Upscaler on a finished video. A download is replaced by
        the new version; a recording is kept and gets a copy beside it, named for what was done
        ("(60fps)", "(2x)", "(2x 60fps)"). Returns (the video's path, the copy or None, the copy's suffix).
        Problems never lose the file."""
        import boost
        import packs
        c = job['choice']
        tag = job['id'][:8]
        p = Path(path)
        try:
            info = boost.video_info(path)
        except Exception as e:  # noqa: BLE001
            lg.warning('[%s] could not measure the video: %s', tag, e)
            self._skip(job, 'boost')
            self._note(job, 'the video\'s frame rate and size couldn\'t be read, so it wasn\'t boosted')
            return path, None, ''
        fps = info['fps']
        lg.info('[%s] measured %s frames a second at %dx%d', tag, boost.fps_text(fps) if fps else '?', info['width'], info['height'])
        target = c.get('upscale_to') or 2160
        interp, upscale = boost.plan(info, (c['engine'] if c.get('boost') else None), c.get('upscale'), target)
        if c.get('upscale') and not upscale:
            self._note(job, f'the video is already {info["height"]}p, so it wasn\'t upscaled to {boost.size_name(target)}')
        if not interp and not upscale:
            lg.info('[%s] nothing to boost or enlarge', tag)
            self._skip(job, 'boost')
            return path, None, ''
        fortuna = None
        if interp == 'fortuna':
            if packs.have('torch') and packs.have('fortuna'):
                fortuna = {'python': packs.python(), 'script': packs.tool_script('fortuna_server.py'),
                           'weights': str(packs.folder('fortuna')), 'cpu': bool(os.environ.get('BASILISK_RIFE_CPU'))}
            else:
                interp = 'rife'
        upscaler = None
        if upscale and not os.environ.get('BASILISK_RIFE_FAKE'):
            if packs.have('torch') and packs.have('up-' + upscale):
                upscaler = {'python': packs.python(), 'script': packs.tool_script('upscale_server.py'),
                            'model': packs.upscale_model(upscale, info['height']), 'cpu': bool(os.environ.get('BASILISK_RIFE_CPU'))}
            else:
                upscale = None
                self._note(job, 'the AI upscaler isn\'t set up, so the video keeps its own size')
                if not interp:
                    self._skip(job, 'boost')
                    return path, None, ''
        big = boost.size_name(boost.upscale_size(info['width'], info['height'], target)[2]) if upscale else ''
        suffix = ' (' + ' '.join(([big] if upscale else []) + (['60fps'] if interp else [])) + ')'
        # The new video is H.264, which WebM and a few other kinds of file can't hold: those become MKV.
        ext = p.suffix if p.suffix.lower() in ('.mp4', '.m4v', '.mov', '.mkv') else '.mkv'
        final = p.with_suffix(ext)
        prev = (job.get('_resume') or {}).get('out')
        if keep and prev and not os.path.exists(prev):
            out = Path(prev)          # carrying on: the pieces saved so far were made for this name
        elif keep:
            out = p.with_name(f'{p.stem}{suffix}{ext}')
            n = 2
            while out.exists():
                out = p.with_name(f'{p.stem}{suffix} ({n}){ext}')
                n += 1
        else:
            out = p.with_name(f'{p.stem}.b7-boost{ext}')
        try:
            free = shutil.disk_usage(str(p.parent)).free
            if free < p.stat().st_size * (8 if not upscale else 26):  # 2-2.5x the frames, a much bigger picture
                self._skip(job, 'boost')
                self._note(job, 'there wasn\'t enough free disk space to boost or enlarge the video')
                return path, None, ''
        except OSError:
            pass
        self._step(job, 'boost', 'Starting the graphics card.', None)
        if job.get('_resume_rec'):
            job['_resume_rec']['out'] = str(out)
            self._save_queue()

        def go(interp, upscale=upscale, resume=bool(job.get('_resume'))):
            return boost.run(path, str(out), temp_dir() / job['id'] / 'boost',
                             lambda pct, s: self._step(job, 'boost', s, pct, force=False),
                             lambda: bool(job.get('cancel')), build=self.build, interp=interp, upscale=upscale,
                             fortuna=fortuna, target=target, upscaler=upscaler,
                             keep_parts=interp == 'fortuna', resume=resume)
        try:
            try:
                stats = go(interp)
            except boost.BoostError as e:
                if interp != 'fortuna' or job.get('cancel'):
                    raise
                # Fortuna needs a lot of graphics memory: RIFE still gets the job done, carrying on after
                # the part Fortuna already finished instead of starting again
                lg.warning('[%s] Fortuna failed (%s): using RIFE instead', tag, e)
                boost.remove(out)
                stats = go('rife', resume=True)
                done = (stats or {}).get('reused') or 0
                share = f', after the first {round(100 * done / max(1, stats["frames_out"]))}% made with Fortuna' if done else ''
                self._note(job, f'the Fortuna FPS Booster couldn\'t run, so RIFE was used instead{share} ({str(e).rstrip(".")})')
        except Cancelled:
            boost.remove(out)
            boost.drop_parts(out)
            raise
        except Exception as e:  # noqa: BLE001 - the download itself is fine: keep it and say what happened
            boost.remove(out)
            boost.drop_parts(out)
            lg.warning('[%s] boosting failed: %s', tag, e, exc_info=not isinstance(e, boost.BoostError))
            self._note(job, f'the video couldn\'t be boosted ({str(e).rstrip(".") or type(e).__name__})')
            return path, None, ''
        if stats is None:
            return path, None, ''
        if keep:
            return path, str(out), suffix
        for attempt in range(8):  # Windows may still be letting go of the new file
            try:
                os.replace(out, final)
                break
            except OSError as e:
                err = e
                time.sleep(0.5)
        else:
            keepname = p.with_name(f'{p.stem}{suffix}{ext}')
            lg.warning('[%s] could not replace the original (%s): keeping both', tag, err)
            try:
                os.replace(out, keepname)
                return path, str(keepname), suffix
            except OSError:
                boost.remove(out)
                self._note(job, 'the boosted video couldn\'t be saved because the file was in use')
                return path, None, ''
        if final != p:
            boost.remove(p)
        return str(final), None, ''

    def _whisper(self, job, path: str):
        """Writes subtitles from the speech and queues them to go into the file as a switchable track."""
        import whisper
        tag = job['id'][:8]
        self._step(job, 'subs', 'Whisper subtitles: getting ready.', None)
        try:
            res = whisper.make(path, job['choice']['whisper'], temp_dir() / job['id'] / 'whisper',
                               lambda pct, s: self._step(job, 'subs', s, pct, force=False), lambda: bool(job.get('cancel')))
        except Cancelled:
            raise
        except Exception as e:  # noqa: BLE001
            lg.warning('[%s] Whisper failed: %s', tag, e, exc_info=not isinstance(e, whisper.WhisperError))
            self._note(job, f'Whisper couldn\'t write subtitles ({str(e).rstrip(".") or type(e).__name__})')
            return
        if not res:
            self._note(job, 'Whisper found nothing spoken in the video, so no subtitles were added')
            return
        lg.info('[%s] Whisper wrote %d lines on %s', tag, res['cues'], res['device'])
        job['_subs'] = [*(job.get('_subs') or []), (res['file'], res['lang'], res['name'])]

    def _split(self, job, info, path: str, cover: str | None):
        """Split vocals: saves "name (vocals).mp3" and "name (instrumental).mp3" beside the download."""
        import packs
        tag = job['id'][:8]
        tmp = temp_dir() / job['id'] / 'split'
        tmp.mkdir(parents=True, exist_ok=True)
        self._step(job, 'split', 'Split vocals: loading the model.', None)

        def progress(doc):
            if doc.get('stage') == 'split' and doc.get('total'):
                self._step(job, 'split', f'Split vocals: separating part {doc["done"]:,} of {doc["total"]:,} '
                                         f'on {doc.get("device") or "the graphics card"}.',
                           88.0 * doc['done'] / doc['total'], force=False)
        res = packs.run_tool('vocals.py', {'src': path, 'weights': str(packs.path('vocals')), 'vocals': str(tmp / 'vocals.wav'),
                                           'instrumental': str(tmp / 'instrumental.wav'),
                                           'cpu': bool(os.environ.get('BASILISK_RIFE_CPU'))},
                             tmp, progress, lambda: bool(job.get('cancel')))
        lg.info('[%s] vocals split on %s (%.0fs of sound)', tag, res.get('device'), res.get('seconds') or 0)
        p = Path(path)
        made = []
        for k, part in enumerate(('vocals', 'instrumental')):
            out = p.with_name(f'{p.stem} ({part}).mp3')
            n = 2
            while out.exists():
                out = p.with_name(f'{p.stem} ({part}) ({n}).mp3')
                n += 1
            sentence = f'Split vocals: saving the {part} as an MP3 file.'
            lo = 88.0 + 5.0 * k
            try:
                ffmpeg_run(['-i', str(tmp / f'{part}.wav'), '-c:a', 'libmp3lame', '-q:a', '0', '-map_metadata', '-1',
                            '-fflags', '+bitexact', str(out)], res.get('seconds'),
                           lambda pc: self._step(job, 'split', sentence, lo + 5.0 * pc / 100.0, force=False),
                           lambda: bool(job.get('cancel')))
            except BaseException:
                out.unlink(missing_ok=True)
                raise
            made.append((part, out))
        for k, (part, out) in enumerate(made):
            self._to_library(job, info, str(out), None, suffix=f' ({part})', span=(98.0 + k, 99.0 + k), step='split', cover=cover)

    def _to_library(self, job, info, path: str, ydl, suffix: str = '', span=(0.0, 100.0), step='finish',
                    cover: str | None = None, early=False, same: dict | None = None):
        """Tags a finished file and adds it to the library. Returns the cover picture it used (a file).
        early: adds the file as it is (no tags written into it), before slow optional work; returns the entry,
        which the full save at the end passes back as `same` to update in place."""
        tag = job['id'][:8]
        title = (job.get('_title') or info.get('title') or Path(path).stem) + suffix
        entry = {
            'id': same['id'] if same else uuid.uuid4().hex,
            'title': title,
            'url': job['url'] if job.get('_title') else (info.get('webpage_url') or job['url']),
            'path': path,
            'site': job.get('_site') or info.get('extractor_key') or '',
            'uploader': info.get('uploader') or info.get('channel') or '',
            'duration': info.get('duration'),
            'added': time.strftime('%Y-%m-%d %H:%M'),
            'size': os.path.getsize(path),
            'method': job.get('method') or '',
            'language': job.get('language') or '',
            **media_size(path),
        }
        if same:
            entry['added'] = same.get('added') or entry['added']
        lo, hi = span
        if lo <= 0 and not early:
            self._step(job, step, 'Fetching the thumbnail picture.', None)
        if same and same.get('_cover'):
            cover = cover or same['_cover']
        cover = cover or job.get('_cover')  # an edited copy keeps the original's picture
        img = None
        if cover:
            try:
                img = Path(cover).read_bytes()
            except OSError:
                img = None
        if not img and info.get('thumbnail') and ydl is not None:
            try:
                img = ydl.urlopen(info['thumbnail']).read()
            except Exception:
                img = None
        saved = save_thumb(img, entry['id']) if img else None
        if not saved and Path(path).suffix.lower() in VIDEO_EXTS:
            frame = frame_from_video(path, info.get('duration'))
            saved = save_thumb(frame, entry['id']) if frame else None
        if early:
            self.lib.add(entry)
            lg.info('[%s] saved to library before processing: %s (%s)', tag, entry['path'], human_size(entry['size']))
            job['done_count'] += 1
            self.emit({'type': 'added', 'entry': self.lib.view(entry)})
            return {**entry, '_cover': str(saved[1]) if saved else None}
        what = f'the {suffix.strip(" ()")} copy' if suffix else 'the file'
        sentence = f'Writing the title, details and thumbnail into {what}.'
        self._step(job, step, sentence, lo)
        is_video = Path(path).suffix.lower() in VIDEO_EXTS
        reason = tidy(path, clean_tags(info, title), str(saved[1]) if saved else None, (job.get('_subs') or ()) if is_video else (),
                      lambda p: self._step(job, step, sentence, lo + (hi - lo) * p / 100.0, force=False), lambda: False)
        if reason:
            lg.warning('[%s] the file was left as downloaded (tags not written): %s', tag, reason)
        if is_video and job.get('_subs'):
            side = write_sidecars(path, job['_subs'])
            if side:
                lg.info('[%s] %d subtitle file(s) saved next to the video', tag, len(side))
        entry['size'] = os.path.getsize(path)
        if same and os.path.normcase(same['path']) != os.path.normcase(path) and not os.path.exists(same['path']):
            lg.info('[%s] the library entry now points at the processed file', tag)
        self.lib.add(entry)
        lg.info('[%s] saved to library: %s (%s)', tag, entry['path'], human_size(entry['size']))
        if not same:
            job['done_count'] += 1
        self.emit({'type': 'added', 'entry': self.lib.view(entry)})
        return str(saved[1]) if saved else None


class _Watch:
    """Progress for yt-dlp's own ffmpeg steps (joining tracks, adding subtitles), which don't report any:
    the new file's size is compared with the size it will end up, a few times a second."""

    def __init__(self, downloader, job, tmp: Path):
        self.d, self.job, self.tmp = downloader, job, tmp
        self.thread = None
        self.stopper = threading.Event()
        self.sentence = ''

    def start(self, sentence: str, expected: int):
        self.stop()
        self.sentence = sentence
        self.stopper = threading.Event()
        self.d._step(self.job, 'process', sentence, 0.0 if expected else None)
        if not expected:
            return
        stopper = self.stopper

        def loop():
            while not stopper.wait(0.2):
                try:
                    size = max((f.stat().st_size for f in self.tmp.rglob('*.temp.*')), default=0)
                except OSError:
                    continue
                if not stopper.is_set():
                    self.d._step(self.job, 'process', sentence, min(99.0, 100.0 * size / expected), force=False)
        self.thread = threading.Thread(target=loop, daemon=True, name='pp-watch')
        self.thread.start()

    def stop(self, done=False):
        self.stopper.set()
        t, self.thread = self.thread, None
        if t:
            t.join(timeout=2)
        if done and self.sentence:
            self.d._step(self.job, 'process', self.sentence, 100.0)
        self.sentence = ''


def _hook_pp(fn):
    """A tiny post-processor that hands the info to fn and changes nothing."""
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


def times_text(times) -> str:
    """'acquisition 0:04, validation 0:01, processing 1:08:12, finalization 0:09'"""
    times = times or {}
    return ', '.join(f'{k} {human_time(times[k])}' for k in PHASES if k in times) or 'no times'


def human_time(s) -> str:
    s = int(s or 0)
    if s >= 3600:
        return f'{s // 3600}:{s % 3600 // 60:02d}:{s % 60:02d}'
    return f'{s // 60}:{s % 60:02d}'
