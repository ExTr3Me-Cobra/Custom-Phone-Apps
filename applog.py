"""Basilisk 7's activity log: everything the app does, every error and every crash, in plain text.

One file per hour in %LOCALAPPDATA%\\Basilisk 7\\logs. Anything older than 24 hours is deleted on start-up
and again each hour, so the folder never grows. Export zips the lot (plus system info and settings)
into one file you can send for debugging.
"""
import faulthandler
import functools
import inspect
import json
import logging
import re
import os
import platform
import shutil
import sys
import threading
import time
import traceback
import zipfile
from pathlib import Path

KEEP_SECONDS = 24 * 3600
BUILD = os.environ.get('VG_BUILD', '')  # filled in from build.txt when present
_started = False
_crash_file = None


def log_dir() -> Path:
    base = os.environ.get('LOCALAPPDATA') or os.path.join(os.path.expanduser('~'), '.cache')
    p = Path(base) / 'Basilisk 7' / 'logs'
    p.mkdir(parents=True, exist_ok=True)
    return p


def get(name: str) -> logging.Logger:
    return logging.getLogger('vg.' + name)


def open_crash_file(path: Path, now: float | None = None):
    """Opens the crash file for this run. The start line written in it keeps the file's old modified time,
    so it still ages out with the other logs: only a real crash makes it new. One that's already old is
    emptied first."""
    now = now or time.time()
    try:
        old = path.stat().st_mtime
    except OSError:
        old = None
    stale = old is not None and now - old > KEEP_SECONDS
    f = open(path, 'w' if stale else 'a', encoding='utf-8')
    f.write(f'\n==== started {time.strftime("%Y-%m-%d %H:%M:%S")} pid {os.getpid()} ====\n')
    f.flush()
    if old is not None and not stale:
        try:
            os.utime(path, (old, old))
        except OSError:
            pass
    return f


def purge(now: float | None = None) -> int:
    """Deletes log files last written more than 24 hours ago. Returns how many went."""
    now = now or time.time()
    gone = 0
    for f in log_dir().iterdir():
        try:
            if f.is_file() and now - f.stat().st_mtime > KEEP_SECONDS:
                if f.name == 'crash.log':  # held open by faulthandler: empty it instead
                    if f.stat().st_size and _crash_file and not _crash_file.closed:
                        _crash_file.seek(0)
                        _crash_file.truncate()
                        _crash_file.flush()
                        gone += 1
                    continue
                f.unlink()
                gone += 1
        except OSError:
            pass
    return gone


class HourlyFile(logging.Handler):
    """Writes to logs/YYYY-MM-DD_HH.log, starting a new file each hour and purging old ones when it does."""

    def __init__(self):
        super().__init__(logging.DEBUG)
        self._key = None
        self._f = None

    def _open(self, key):
        if self._f:
            self._f.close()
        self._key = key
        self._f = open(log_dir() / f'{key}.log', 'a', encoding='utf-8', errors='replace')
        purge()

    def emit(self, record):
        try:
            msg = self.format(record)
            key = time.strftime('%Y-%m-%d_%H', time.localtime(record.created))
            with self.lock:
                if key != self._key or self._f is None:
                    self._open(key)
                self._f.write(msg + '\n')
                self._f.flush()
        except Exception:
            self.handleError(record)

    def close(self):
        with self.lock:
            if self._f:
                self._f.close()
                self._f = None
        super().close()


# Nothing that works like a password may end up in the log (it gets exported and sent to people):
# login headers and cookies are blanked, and so is any long or secret-looking value in a link.
_SECRET_HEADER = re.compile(r"""(['"]?\b(?:cookie|set-cookie|authorization|proxy-authorization|x-api-key|x-auth-token|x-csrf-token)\b['"]?\s*[:=]\s*)(['"]?)[^'"\r\n,}]+""", re.I)
_QUERY = re.compile(r'(?<=[?&])([^=&\s\'"<>#]{1,60})=([^&\s\'"<>#]+)')
_SECRET_NAME = re.compile(r'tok|sig|key|auth|hash|hmac|md5|sha|secret|pass|session|sess|sid|policy|expire|^(exp|ip|verify|wmsauth\w*)$', re.I)


def scrub(text: str) -> str:
    """The same text with secrets blanked. Short plain values (a video's id) are left readable."""
    if '=' in text or ':' in text:
        text = _SECRET_HEADER.sub(lambda m: f'{m.group(1)}{m.group(2)}[hidden]', text)
        text = _QUERY.sub(lambda m: f'{m.group(1)}=[hidden]' if (_SECRET_NAME.search(m.group(1)) and m.group(1).lower() != 'viewkey')
                          or len(m.group(2)) > 24 or (len(m.group(1)) <= 2 and len(m.group(2)) >= 8 and m.group(1) != 'v') else m.group(0), text)
    return text


class _Fmt(logging.Formatter):
    def format(self, record):
        return scrub(super().format(record))

    def formatTime(self, record, datefmt=None):
        t = time.localtime(record.created)
        return time.strftime('%Y-%m-%d %H:%M:%S', t) + f'.{int(record.msecs):03d}'


FORMAT = '%(asctime)s %(levelname)-7s [%(threadName)s] %(name)s: %(message)s'


def setup(build: str = '', worker: bool = False, background: bool = False):
    """Starts logging for the whole app. Safe to call twice.
    worker=True is for the FPS Booster's helper process: same log files, no start-up banner."""
    global _started, _crash_file, BUILD
    if _started:
        return
    _started = True
    BUILD = build or BUILD
    h = HourlyFile()
    h.setFormatter(_Fmt(FORMAT))
    root = logging.getLogger()
    root.setLevel(logging.DEBUG)
    root.addHandler(h)
    for noisy in ('urllib3', 'PIL', 'asyncio', 'websockets'):
        logging.getLogger(noisy).setLevel(logging.INFO)
    logging.captureWarnings(True)

    # Crashes Python can't catch (a native crash in WebView2 or .NET) still get a stack dump here.
    try:
        _crash_file = open_crash_file(log_dir() / ('crash-booster.log' if worker else 'crash.log'))
        faulthandler.enable(_crash_file, all_threads=True)
    except Exception:
        logging.getLogger('vg.log').exception('faulthandler unavailable')

    def excepthook(t, v, tb):
        logging.getLogger('vg.crash').critical('Uncaught exception\n%s', ''.join(traceback.format_exception(t, v, tb)))
        if sys.stderr:  # there's a console when the build's checks run
            sys.__excepthook__(t, v, tb)
    sys.excepthook = excepthook

    def thread_hook(args):
        if args.exc_type is SystemExit:
            return
        logging.getLogger('vg.crash').critical(
            'Uncaught exception in thread %s\n%s', getattr(args.thread, 'name', '?'),
            ''.join(traceback.format_exception(args.exc_type, args.exc_value, args.exc_traceback)))
    threading.excepthook = thread_hook

    if worker:
        get('boost').info('booster helper started (pid %s)', os.getpid())
        return
    get('app').info('==== Basilisk 7 starting ====')

    def report():
        for line in system_info().splitlines():
            get('sys').info(line)
    if background:  # asking each tool for its version can take seconds when an antivirus inspects it: not worth a late window
        threading.Thread(target=report, name='system-info', daemon=True).start()
    else:
        report()


def _first_line(cmd) -> str:
    try:
        import subprocess
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=20,
                           creationflags=0x08000000 if os.name == 'nt' else 0)
        return ((r.stdout or r.stderr or '').strip().splitlines() or ['?'])[0][:200]
    except Exception as e:
        return f'unavailable ({e})'


def webview2_version() -> str:
    if os.name != 'nt':
        return 'n/a'
    try:
        import winreg
        key = r'SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}'
        for hive, k in ((winreg.HKEY_LOCAL_MACHINE, key), (winreg.HKEY_CURRENT_USER, key.replace('WOW6432Node\\', ''))):
            try:
                with winreg.OpenKey(hive, k) as h:
                    return winreg.QueryValueEx(h, 'pv')[0]
            except OSError:
                continue
    except Exception:
        pass
    return 'not found'


def system_info() -> str:
    import core
    lines = [
        f'App build: {BUILD or "dev"}',
        f'Frozen exe: {bool(getattr(sys, "frozen", False))}',
        f'Windows: {platform.platform()} ({platform.machine()})',
        f'Python: {sys.version.split()[0]}',
    ]
    try:
        import yt_dlp.version
        lines.append(f'yt-dlp: {yt_dlp.version.__version__}')
    except Exception as e:
        lines.append(f'yt-dlp: failed to import ({e})')
    try:
        import webview
        lines.append(f'pywebview: {getattr(webview, "__version__", "?")}')
    except Exception:
        pass
    lines.append(f'WebView2 runtime: {webview2_version()}')
    lines.append(f'ffmpeg: {_first_line([core.tool("ffmpeg"), "-version"])}')
    lines.append(f'deno: {_first_line([core.tool("deno"), "--version"])}')
    lines.append(f'App folder: {core.resource_dir()}')
    lines.append(f'Data folder: {core.data_dir()}')
    lines.append(f'Log folder: {log_dir()}')
    try:
        lib = json.loads((core.data_dir() / 'library.json').read_text(encoding='utf-8'))
        folder = lib.get('settings', {}).get('folder') or core.default_folder()
        free = shutil.disk_usage(folder).free
        # the path goes last on its line, so the export's path scrubbing doesn't take the free space for part of it
        lines.append(f'Download folder ({free / 2**30:.1f} GB free): {folder}')
        lines.append(f'Library: {len(lib.get("entries", []))} videos')
    except Exception:
        pass
    return '\n'.join(lines)


def recent(max_lines: int = 600) -> str:
    """The newest lines across the log files, oldest first."""
    files = sorted(f for f in log_dir().glob('*.log') if not f.name.startswith('crash'))
    out: list[str] = []
    for f in reversed(files):
        try:
            lines = f.read_text(encoding='utf-8', errors='replace').splitlines()
        except OSError:
            continue
        out = lines + out
        if len(out) >= max_lines:
            break
    cut = []
    for line in out[-max_lines:]:  # a few yt-dlp lines are huge (page dumps): the viewer shows the start, Export has it all
        cut.append(line if len(line) <= 1500 else f'{line[:1500]} … [{len(line) - 1500:,} more characters, see Export]')
    return '\n'.join(cut)


_names: set = set()
NAMES_FILE = 'names.private'


def note_name(*names):
    """Remembers a video's title or file name so an exported log can leave it out. Kept beside the logs
    (never exported itself) and cleared with them."""
    new = []
    for n in names:
        n = str(n or '').strip()
        if len(n) >= 3 and not n.lower().startswith(('http://', 'https://')) and n not in _names:
            _names.add(n)
            new.append(n)
    if new:
        try:
            with open(log_dir() / NAMES_FILE, 'a', encoding='utf-8') as f:
                f.write(''.join(n.replace('\n', ' ') + '\n' for n in new))
        except OSError:
            pass


def hide_names(texts: dict, names) -> dict:
    """The same texts with each video title / file name replaced by "video-1", "video-2"..."""
    known = set(_names)
    try:
        known |= {x.strip() for x in (log_dir() / NAMES_FILE).read_text('utf-8', 'replace').splitlines()}
    except OSError:
        pass
    for n in names or ():
        n = str(n or '').strip()
        if not n.lower().startswith(('http://', 'https://')):
            known.add(n)
    forms = {}
    for i, n in enumerate(sorted(x for x in known if len(x) >= 3), 1):
        # as written, and as it ends up in a file name (characters Windows doesn't allow are dropped or swapped)
        for form in {n, re.sub(r'[\\/:*?"<>|]', '', n).strip(), re.sub(r'[\\/:*?"<>|]', '_', n).strip(),
                     re.sub(r'[\\/:*?"<>|]', ' ', n).strip(), re.sub(r'\s+', ' ', re.sub(r'[\\/:*?"<>|]', ' ', n)).strip()}:
            if len(form) >= 3:
                forms.setdefault(form, f'video-{i}')
    for form in sorted(forms, key=len, reverse=True):
        texts = {k: v.replace(form, forms[form]) for k, v in texts.items()}
    return texts


_URL = re.compile(r'https?://[^\s\'"<>()\[\]{},\\]+', re.I)


def hide_sites(texts: dict) -> dict:
    """The same texts with every web address made anonymous: the site becomes "site-1", "site-2"... (the same
    site gets the same number throughout) and the path keeps only its depth and file ending, so a log still
    shows what kind of thing was fetched from where, without saying which website it was."""
    sites: dict = {}

    def name(host: str) -> str:
        host = host.lower().removeprefix('www.')
        return sites.setdefault(host, f'site-{len(sites) + 1}')

    def swap(m):
        url = m.group(0)
        tail = ''
        while url and url[-1] in '.;:!?\'':
            url, tail = url[:-1], url[-1] + tail
        try:
            from urllib.parse import urlparse
            u = urlparse(url)
            host = u.hostname or ''
        except ValueError:
            return 'https://site-?/' + tail
        if host in ('localhost', '127.0.0.1', '') or host.endswith('.invalid'):
            return m.group(0)
        parts = [x for x in u.path.split('/') if x]
        ext = re.search(r'\.[A-Za-z0-9]{1,5}$', parts[-1]) if parts else None
        path = '/'.join('…' for _ in parts) + (ext.group(0) if ext else '')
        return f'{u.scheme}://{name(host)}/{path}' + ('?…' if u.query else '') + tail

    out = {k: _URL.sub(swap, v) for k, v in texts.items()}
    # the same sites written without "https://", and other parts of them ("ads." + a site already seen)
    parents = {'.'.join(h.split('.')[-2:]) for h in sites if '.' in h and not h.replace('.', '').isdigit()}
    if parents:
        bare = re.compile(r'(?<![\w.-])(?:[\w-]+\.)*(?:' + '|'.join(re.escape(x) for x in sorted(parents, key=len, reverse=True))
                          + r')(?![\w-])', re.I)
        out = {k: bare.sub(lambda m: name(m.group(0)), v) for k, v in out.items()}
    return out


def export(dest: str, settings: dict | None = None, names=()) -> str:
    """Zips every log, the crash dumps, system info and the app settings into dest, made anonymous by
    anonymize.Anonymizer (names: video titles and file names to hide besides those in NAMES_FILE, such as the
    library's). Only the copies in the zip are changed: the logs on this PC are left as they are. A file that
    can't be made anonymous is left out and listed in ANONYMIZED.txt; nothing is written unless it went through
    the anonymizer."""
    import anonymize
    get('log').info('Exporting diagnostics')
    for h in logging.getLogger().handlers:
        h.flush()
    known = set(_names)
    try:
        known |= {x.strip() for x in (log_dir() / NAMES_FILE).read_text('utf-8', 'replace').splitlines()}
    except OSError:
        pass
    known |= {str(n).strip() for n in names or () if n}
    files = {}
    for f in sorted(log_dir().iterdir()):
        if f.is_file() and f.name != NAMES_FILE:
            try:
                files[f.name] = f.read_text('utf-8', 'replace')
            except OSError as e:
                files[f.name] = None
                get('log').warning('Could not read a log file for the export: %s', type(e).__name__)
    entries = {f: 'logs/' + n for f, n in anonymize.entry_names(list(files)).items()}
    texts = {entries[f]: t for f, t in files.items() if t is not None}
    texts['system-info.txt'] = system_info()
    app_dir = Path(sys.executable).parent if getattr(sys, 'frozen', False) else Path(__file__).resolve().parent
    an = anonymize.Anonymizer(sorted(n for n in known if len(n) >= 3), app_dir=app_dir)
    an.discover({**texts, 'settings.json': json.dumps(settings or {}, ensure_ascii=False)})
    out = {}
    for f, t in files.items():
        if t is None:
            an.files_left_out.append((entries[f], 'it could not be read'))
    for name, text in texts.items():
        try:
            out[name] = an.clean(text)
        except Exception as e:      # never write a text the anonymizer didn't finish
            an.files_left_out.append((name, f'it could not be made anonymous ({type(e).__name__})'))
    if settings is not None:
        try:
            out['settings.json'] = json.dumps(an.clean_obj(settings), indent=1, ensure_ascii=False)
        except Exception as e:
            an.files_left_out.append(('settings.json', f'it could not be made anonymous ({type(e).__name__})'))
    order = ['ANONYMIZED.txt', 'system-info.txt', 'settings.json'] + sorted(n for n in out if n.startswith('logs/'))
    out['ANONYMIZED.txt'] = an.report([n for n in order if n in out or n == 'ANONYMIZED.txt'])
    with zipfile.ZipFile(dest, 'w', zipfile.ZIP_DEFLATED) as z:
        for name in order:
            if name in out:
                info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = 0o644 << 16
                z.writestr(info, out[name])
    get('log').info('Diagnostics exported: %d files, %d left out, %d lines left out', len(out),
                    len(an.files_left_out), sum(an.left_out.values()))
    return dest


def clear():
    """Empties the log folder (the current hour's file starts again from blank)."""
    root = logging.getLogger()
    for h in root.handlers:
        if isinstance(h, HourlyFile):
            with h.lock:
                if h._f:
                    h._f.close()
                    h._f = None
                h._key = None
    for f in log_dir().iterdir():
        try:
            if f.name == 'crash.log' and _crash_file and not _crash_file.closed:
                _crash_file.seek(0)
                _crash_file.truncate()
            elif f.is_file():
                f.unlink()
        except OSError:
            pass
    _names.clear()
    get('log').info('Log cleared by the user')


# ---------------------------------------------------------------- call tracing
def short(v, n=160):
    try:
        s = v if isinstance(v, str) else json.dumps(v, default=str)
    except Exception:
        s = repr(v)
    return s if len(s) <= n else s[:n] + f'…(+{len(s) - n})'


def traced(cls, quiet=()):
    """Logs every public method call on cls: arguments, how long it took, and any exception.

    pywebview reads parameter names with inspect.getfullargspec, which honours __signature__, so the
    wrappers keep the originals' signatures and the window still sees the same API.
    """
    lg = get('api')
    for name, fn in list(vars(cls).items()):
        if name.startswith('_') or not inspect.isfunction(fn):
            continue

        def make(fn, name):
            @functools.wraps(fn)
            def wrapper(self, *args, **kw):
                t = time.perf_counter()
                if name not in quiet:
                    lg.debug('→ %s(%s)', name, ', '.join(short(a) for a in args))
                try:
                    r = fn(self, *args, **kw)
                except Exception:
                    lg.error('✗ %s failed after %.0f ms\n%s', name, (time.perf_counter() - t) * 1000, traceback.format_exc())
                    raise
                if name not in quiet:
                    lg.debug('← %s %.0f ms: %s', name, (time.perf_counter() - t) * 1000, short(r, 200))
                return r
            wrapper.__signature__ = inspect.signature(fn)
            return wrapper
        setattr(cls, name, make(fn, name))
    return cls


class YtdlpLog:
    """yt-dlp's logger: keeps everything (verbose), but only one progress line every few seconds."""

    def __init__(self, job_id: str, errors: list):
        self.lg = get('ytdlp')
        self.job = job_id[:8]
        self.errors = errors
        self._last_progress = 0.0
        self.skipped = 0        # pieces of a stream the site never handed over (yt-dlp leaves them out)

    def _count(self, msg):
        if 'Skipping fragment' in msg:
            self.skipped += 1

    def debug(self, msg):
        self._count(msg)
        if msg.startswith('[download]') and '%' in msg:
            now = time.monotonic()
            if now - self._last_progress < 5 and '100%' not in msg:
                return
            self._last_progress = now
        self.lg.debug('[%s] %s', self.job, msg)

    def info(self, msg):
        self._count(msg)
        self.lg.info('[%s] %s', self.job, msg)

    def warning(self, msg):
        self._count(msg)
        self.lg.warning('[%s] %s', self.job, msg)

    def error(self, msg):
        # In verbose mode yt-dlp sends the Python traceback through error() right after the real message.
        # Log it, but don't let it replace the message the user sees.
        if msg.lstrip().startswith(('Traceback', 'File "')) or '\n  File "' in msg:
            self.lg.debug('[%s] traceback:\n%s', self.job, msg)
            return
        self.errors.append(msg)
        self.lg.error('[%s] %s', self.job, msg)
