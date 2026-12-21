"""Makes diagnostic texts safe to share publicly.

One Anonymizer is made per export. It first reads every text that goes into the export and collects what
could identify the person, their PC, or what they watched (discover). It then rewrites each text (clean):
every such value becomes a placeholder such as "site-3f9a2c", made up at random for this export, so the same
thing reads the same throughout one archive but can't be matched across two archives. Finally each cleaned
line is checked again (leaks); a line that still holds something identifying is left out and counted, and
a file that can't be processed at all is left out whole. What was replaced and left out is listed in
report(), without the values themselves.

What stays: the app's own lifecycle and step lines, error codes and messages, component and tool names,
versions, settings, sizes, durations, and timing relative to the start of the logs.

Only the exported copies are changed: this module never reads or writes files itself.
"""
from __future__ import annotations

import datetime
import getpass
import html
import ipaddress
import json
import os
import platform
import re
import secrets
import socket
import sys
from collections import Counter
from pathlib import Path
from urllib.parse import quote, quote_plus, unquote, urlsplit

# ---------------------------------------------------------------- what is never treated as private

GENERIC_USERS = {'root', 'user', 'users', 'admin', 'administrator', 'public', 'default', 'default user', 'guest',
                 'all users', 'shared', 'runner', 'ubuntu', 'nobody', 'system', 'localservice', 'networkservice'}
GENERIC_HOSTS = {'localhost', 'localhost.localdomain', 'desktop', 'pc', 'computer', 'ubuntu', 'debian', 'runner',
                 'docker', 'cluster', 'svc', 'kubernetes', 'host', 'gateway'}

# Folder names that say nothing about a person (structure of Windows, macOS, Linux, Python and the app).
_DIRS = """
windows system32 syswow64 winsxs programdata users appdata local locallow roaming
temp tmp programs microsoft edge edgewebview application webview2 _internal logs thumbs videos downloads
desktop documents music pictures movies onedrive home usr bin sbin lib lib64 libexec share opt var etc dev proc run
mnt media srv volumes private library caches cache .cache .config .local site-packages
dist-packages lib-dynload dlls scripts include tools models packs ffmpeg deno yt_dlp extractor postprocessor
downloader networking dependencies utils webview platforms encodings collections json http email urllib asyncio
concurrent importlib logging xml ctypes multiprocessing threading pythonwin pywin32_system32 win32 win32com
torch onnxruntime numpy pil cv2 certifi requests urllib3 websockets brotli mutagen curl_cffi pycryptodomex
crypto cryptodome av ui assets aitools tests whisper boost recorder data temp_dir program
"""
DIR_ALLOW = set(_DIRS.replace('|', ' ').split()) | {'basilisk', 'basilisk7',
    'program files', 'program files (x86)', 'basilisk 7', 'application support', 'default user', 'all users',
    'microsoft edge webview2'}
_DIR_PATTERN_ALLOW = re.compile(r'^(?:python\d*(?:\.\d+)*|\.?[0-9a-f]{32}|[0-9a-f]{8}|\d+\.\d+(?:\.\d+)*|[a-z]:'
                                r'|__pycache__|\.{1,2}|~|v?\d+(?:\.\d+)+[\w.-]*)$', re.I)

CODE_EXT = {'py', 'pyc', 'pyd', 'pyw', 'dll', 'exe', 'so', 'dylib', 'js', 'mjs', 'css', 'html', 'json', 'log',
            'txt', 'ini', 'cfg', 'toml', 'md', 'onnx', 'bin', 'pth', 'iss', 'bat', 'cmd', 'ps1', 'sys', 'zip'}
MEDIA_EXT = {'mp4', 'mkv', 'webm', 'm4a', 'm4v', 'mp3', 'aac', 'opus', 'ogg', 'oga', 'flac', 'wav', 'mov', 'avi',
             'flv', 'ts', 'm2ts', 'mts', 'wmv', '3gp', 'm3u8', 'mpd', 'f4m', 'ism', 'srt', 'vtt', 'ass', 'ssa',
             'ttml', 'srv3', 'json3', 'lrc', 'jpg', 'jpeg', 'png', 'webp', 'gif', 'bmp', 'avif', 'part', 'ytdl',
             'temp', 'tmp', 'info', 'description', 'annotations', 'url', 'nfo', 'm4s', 'mhtml', 'sbv'}
GENERIC_STEMS = {'video', 'audio', 'thumb', 'thumbnail', 'master', 'index', 'playlist', 'manifest', 'init',
                 'output', 'out', 'input', 'in', 'temp', 'tmp', 'chunk', 'segment', 'frames', 'frame', 'sub',
                 'subs', 'subtitle', 'subtitles', 'library', 'settings', 'crash', 'log', 'test', 'cover',
                 'poster', 'source', 'stream', 'media', 'file', 'download', 'recording', 'capture', 'clip',
                 'probe', 'x', 'a', 'v'}

# yt-dlp's own "[name]" tags that are not website names
YTDLP_TAGS = {'info', 'debug', 'download', 'generic', 'html5', 'youtube-dl', 'yt-dlp', 'ffmpeg', 'ffprobe',
              'concat', 'copystream', 'embedsubtitle', 'embedthumbnail', 'exec', 'execafterdownload',
              'extractaudio', 'fixupduplicatemoov', 'fixupduration', 'fixupm3u8', 'fixupm4a', 'fixupstretched',
              'fixuptimestamp', 'merger', 'metadata', 'metadatafromfield', 'metadatafromtitle',
              'metadataparser', 'modifychapters', 'movefiles', 'postprocess', 'splitchapters', 'sponsorblock',
              'subtitlesconvertor', 'thumbnailsconvertor', 'videoconvertor', 'videoremuxer', 'xattrmetadata',
              'dashsegments', 'f4m', 'hlsnative', 'ism', 'mhtml', 'rtmp', 'http', 'https', 'hls', 'dash',
              'websocket', 'web_socket_fragment', 'aria2c', 'curl', 'wget', 'axel', 'httpie', 'cookies',
              'hidden', 'error', 'warning', 'download-archive', 'retry', 'retries', 'exp', 'test'}
_YTDLP_VERBS = re.compile(r'^(?:Extracting|Downloading|Writing|Falling|Looking|Identified|Sort|Formats|Invoking'
                          r'|Testing|Total|Destination|Deleting|Merging|Fixing|Moving|Resuming|Unable|Skipping'
                          r'|Requesting|Fetching|Checking|Retrying|Got|Encodings|Python|Plugin|Request|Proxy'
                          r'|Loaded|Lazy|exe|params|Optional|JS|Command|Using|Fragment|Converting|Embedding'
                          r'|Adding|Ignoring|Video|Audio|Available|There|This|Note|Restricting|Collected)\b')

# Keys whose values are about the person, the video, or the session, wherever they appear (JSON, Python
# dicts, "key=value"). Matched against the words of the key: "uploader_id" -> uploader, id.
SECRET_KEY_WORDS = {
    'user', 'username', 'login', 'account', 'owner', 'email', 'mail', 'contact', 'phone', 'device', 'uid',
    'userid', 'cookie', 'cookies', 'token', 'session', 'sid', 'password', 'passwd', 'pass', 'secret', 'auth',
    'authorization', 'signature', 'sig', 'key', 'apikey', 'artist', 'uploader', 'channel', 'creator', 'author',
    'description', 'comment', 'comments', 'album', 'series', 'episode', 'season', 'track', 'show', 'title',
    'fulltitle', 'alt', 'location', 'address', 'ip', 'host', 'hostname', 'computer', 'machine', 'referer',
    'referrer', 'origin', 'cookiefile', 'cookiesfrombrowser', 'clipboard', 'name', 'display',
    'upload', 'release', 'timestamp', 'date', 'tags', 'categories', 'cast', 'genre', 'webpage', 'extractor',
    'playlist', 'chapter', 'chapters', 'uploader', 'network', 'studio', 'publisher', 'thumbnail', 'thumb',
    'url', 'urls', 'link', 'href', 'src', 'path', 'filename', 'filepath', 'folder', 'dir', 'home', 'temp',
}
# Of those, the ones that hold technical values worth keeping (sizes, codecs, kinds, app paths)
SAFE_KEY_WORDS = {'format', 'codec', 'vcodec', 'acodec', 'ext', 'size', 'count', 'height', 'width', 'fps',
                  'duration', 'kind', 'status', 'state', 'level', 'type', 'mode', 'engine', 'version', 'lang',
                  'language', 'protocol', 'tbr', 'abr', 'vbr', 'asr', 'bitrate', 'channels', 'method'}
TITLE_KEY_WORDS = {'title', 'fulltitle', 'album', 'series', 'episode', 'season', 'track', 'show', 'chapter',
                   'playlist', 'alt', 'description', 'comment', 'tags', 'categories', 'cast', 'genre'}
# Technical fields of ffmpeg's "Metadata:" blocks and of tags in ffprobe output
TECH_TAGS = {'major_brand', 'minor_version', 'compatible_brands', 'encoder', 'encoded_by_app', 'language',
             'duration', 'handler_name', 'vendor_id', 'creation_time', 'variant_bitrate', 'bps', 'number_of_frames',
             'number_of_bytes', '_statistics_tags', '_statistics_writing_app', 'mimetype', 'rotate', 'timecode',
             'com.android.version', 'variant_bitrate', 'bps-eng', 'duration-eng', 'number_of_frames-eng',
             'number_of_bytes-eng', 'filename_is_hidden'}

TLDS = ('com net org edu gov mil int info biz name pro tv io co me cc ws xyz site online live stream video top app '
        'dev to ru jp uk de fr br in us ca au nl it es pl cn kr eu ch se no fi dk be at nz mx ar cz tw hk sg moe '
        'cloud media watch club fun space store tech link click shop asia mobi ly gg fm am ai vn id th tr ua kz '
        'ro hu gr pt il ir sa ae za ng ke cl pe ve lt lv ee by rs hr si sk bg is ie lu li mn ph my pk bd lk np '
        'nu su tk ml ga cf gq la cx sx bz ag lc vc tm ms gs ac sh').split()
_TLD_RE = '|'.join(sorted(TLDS, key=len, reverse=True))

# ---------------------------------------------------------------- patterns

_URL = re.compile(r'(?i)\b(?:https?|wss?|ftps?|rtmpe?|rtsps?|file)://[^\s\'"<>()\[\]{}\\,`|^]+')
_URL_ESCAPED = re.compile(r'(?i)\b(?:https?|wss?):\\/\\/(?:[^\s\'"<>()\[\]{},`|^\\]|\\/)+')
_URL_ENCODED = re.compile(r'(?i)\b(?:https?|wss?)%(?:25)*3A%(?:25)*2F%(?:25)*2F[^\s\'"<>()\[\]{},&`|^]*')
_DATA_URI = re.compile(r'(?i)\bdata:([\w.+-]+/[\w.+-]+)?((?:;[\w.+-]+(?:=[\w.+-]+)?)*),[^\s\'"<>)\]]*')
_BARE_DOMAIN = re.compile(r'(?i)(?<![\w.@/\\%-])((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:' + _TLD_RE + r'))'
                          r'(?![\w-]|\.[a-z0-9])')
_EMAIL = re.compile(r'(?i)(?<![\w.+-])[\w.+-]{1,64}(?:@|%40|\\u0040|&#64;)[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,24}\b')
_MAC = re.compile(r'(?i)(?<![\w:-])[0-9a-f]{2}(?:([:-])[0-9a-f]{2})(?:\1[0-9a-f]{2}){4}(?![\w:-])')
_GUID = re.compile(r'(?i)(?<![\w-])\{?[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\}?(?![\w-])')
_IPV4 = re.compile(r'(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\.?\d|[\w-])')
_IPV6 = re.compile(r'(?i)(?<![\w:.])\[?((?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?:%[\w.]+)?)\]?(?![\w:])')
_JWT = re.compile(r'\beyJ[\w-]{5,}\.[\w-]{5,}\.[\w-]*')
_BEARER = re.compile(r'(?i)\b(bearer|basic|token)\s+[\w.~+/=-]{8,}')
_LONG_ALNUM = re.compile(r'(?<![\w-])(?<!0x)[A-Za-z0-9_-]{20,}(?![\w-])')
_LONG_B64 = re.compile(r'(?<![\w+/=])[A-Za-z0-9+/]{40,}={0,2}(?![\w+/=])')
_HEX = re.compile(r'(?i)(?<![\w-])(?<!0x)[0-9a-f]{16,}(?![\w-])')
_SHORT_NAME = re.compile(r'(?<![\w~])([A-Za-z0-9_$-]{1,6})~(\d{1,2})(?![\w~])')

_TS_FULL = re.compile(r'\b(20\d\d|19\d\d)-(\d\d)-(\d\d)[ T_](\d\d):(\d\d)(?::(\d\d)(?:[.,](\d{1,6}))?)?'
                      r'(?:Z|[+-]\d\d:?\d\d)?(?![\d:])')
_TS_HOUR = re.compile(r'\b(20\d\d)-(\d\d)-(\d\d)_(\d\d)\b')
_TS_HTTP = re.compile(r'\b(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), (\d\d) (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) '
                      r'(\d{4}) (\d\d):(\d\d):(\d\d) GMT\b')
_DATE = re.compile(r'(?<![\w.-])(20\d\d|19\d\d)-(\d\d)-(\d\d)(?![\w-])')
_DATE_COMPACT = re.compile(r'(?<![\w.-])(20[0-4]\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?![\w.-])')
_MONTHS = {m: i for i, m in enumerate('Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec'.split(), 1)}

_WIN_PATH = re.compile(r'(?<![\w])(?:[A-Za-z]:|\\\\(?=[\w.$-]+\\))(?:\\{1,2}|/)(?:(?!\s+[A-Za-z]:[\\/])[^\r\n\'"*?<>|:])*')
_POSIX_PATH = re.compile(r'(?:(?<=^)|(?<=[\s\'"=(\[,:]))/(?=[\w.~$ -]+/|[\w.~-]+\b)(?:(?!\s+/|\s+-)[^\r\n\'"*?<>|:])*', re.M)
_UNC = re.compile(r'(?<![\w\\])(?:\\\\\\\\|\\\\)([A-Za-z0-9][\w.-]{0,62})\\{1,2}')
_USER_DIR = re.compile(r'(?i)(?:^|[\\/])(?:Users|home|Documents and Settings)(?:\\{1,2}|/)([^\\/\r\n\'"*?<>|:]{1,64})')
_LOCAL_HOST = re.compile(r'(?i)\b([a-z0-9][a-z0-9-]{0,62})\.(?:local|lan|home|internal|localdomain)\b')
_FILE_SUFFIX = re.compile(r'^(.*?)((?:\.(?:f[\w-]{1,24}|part(?:-frag\d+)?|temp|tmp|ytdl|\d{1,4}|[a-z]{2,3}(?:-[A-Za-z0-9]{1,8})?'
                          r'|orig|ffmpeg|thumb))*)\.(' + '|'.join(sorted(MEDIA_EXT, key=len, reverse=True)) + r')$', re.I)
_ANY_EXT = re.compile(r'^(.*?)\.([A-Za-z0-9]{1,5})$')

_JOB_TAG = re.compile(r'(?<=: )\[([0-9a-f]{8})\] ')
_YTDLP_LINE = re.compile(r'(?:^|\] |: )(?:ERROR: |WARNING: )?\[([\w:.+-]{2,40})\] ([^\r\n]{1,200}?): ', re.M)
_YTDLP_TAG = re.compile(r'(?:vg\.ytdlp: (?:\[[0-9a-f]{8}\] )?|ERROR: |WARNING: )\[([\w:.+-]{2,40})\] ')
_CHOICES = re.compile(r'\] ([\w:.+-]{2,40}): \d+ choices')
_LOG_PREFIX = re.compile(r'^((?:T\+[\d:.]+|\d{4}-\d\d-\d\d \d\d:\d\d:\d\d[.,]\d+) +\w+ +\[[^\]\r\n]*\] [\w.]+: '
                         r'(?:\[[0-9a-f]{8}\] )?)')
_PAGE = re.compile(r'(?i)<!doctype|<html\b|<head\b|<body\b|<script\b|<div\b|<meta\b|<iframe\b|<video\b|<link\b')
_PROXY = re.compile(r'(Proxy map: )(\{.*\})')
_TRACE_TEXT_ARG = re.compile(r'(→ (?:links|log_js)\()(.*)(\))\s*$')
_TRACE_CLIP = re.compile(r'(← clipboard [\d.]+ ms: )(.*)$')
_TRACE_RENAME = re.compile(r'→ rename\(([^,]*), (.*)\)\s*$')
_TRACE_DOWNLOAD_TITLE = re.compile(r'→ download\((.*)\)\s*$')
_METADATA = re.compile(r'^(\s*)Metadata:\s*$')
_META_LINE = re.compile(r'^(\s+)([^:\r\n]{1,60}?)\s*: ?(.*)$')
# "key": "value", 'key': value, key=value
_KV = re.compile(r'''(?P<q>["']?)(?P<k>[A-Za-z_][\w.-]{0,60})(?P=q)(?P<sep>[ \t]*[:=][ \t]*)'''
                 r'''(?:(?P<vq>["'])(?P<v>(?:\\.|(?!(?P=vq))[^\\\r\n])*)(?P=vq)|(?P<b>[^\s,;}\]\[{'"&)(][^,;}\]\r\n&'"]{0,200}))''')

PLACEHOLDER = re.compile(r'(?:site|video|file|dir|id|extractor|ip|email|token|mac|device|org|user|computer|value|'
                         r'page|title)-[0-9a-f]{6}')


def _is_field(m) -> bool:
    """Whether a _KV match is a field (quoted key, key=value, or "key: value" at the start of a line or of a
    {...} / (...) item) rather than words in a sentence such as "given by user: ..."."""
    if m.group('q') or '=' in m.group('sep'):
        return True
    before = m.string[max(0, m.start() - 200):m.start()].split('\n')[-1]
    return not before.strip() or before.rstrip()[-1:] in '{(,;'


def _words(key: str) -> list:
    key = re.sub(r'([a-z])([A-Z])', r'\1_\2', key)
    return [w for w in re.split(r'[^A-Za-z0-9]+', key.lower()) if w]


class Anonymizer:
    """See the module's description. Make one per export: placeholders are random and new each time."""

    def __init__(self, names=(), app_dir: str | Path | None = None, extra_users=(), extra_hosts=()):
        self._codes: set = {'site-3f9a2c', 'video-81b0d4'}   # the examples in ANONYMIZED.txt are never issued
        self.values: dict = {}            # value (lower case) -> placeholder
        self._cased: dict = {}            # value (lower case) -> as first met, for escapes such as \u00c9
        self.kinds: dict = {}             # placeholder -> kind
        self.short_values: dict = {}      # short one-word values, only replaced where they're a file or folder name
        self.replaced = Counter()         # kind -> places replaced
        self.left_out = Counter()         # reason -> lines left out
        self.files_left_out: list = []    # (entry, reason)
        self.job_tags: set = set()
        self.base: datetime.datetime | None = None
        self._names = [str(n).strip() for n in names if n and str(n).strip()]
        self._users = set()
        self._hosts = set()
        self._dir_allow = set(DIR_ALLOW)
        self._compiled = None
        self._compiled_short = None
        self._app_dir = Path(app_dir) if app_dir else None
        self._extra_users = [u for u in extra_users if u]
        self._extra_hosts = [h for h in extra_hosts if h]

    # ------------------------------------------------------------ placeholders
    def placeholder(self, kind: str, value: str) -> str:
        key = value.lower()
        if key in self.values:
            return self.values[key]
        while True:
            code = f'{kind}-{secrets.token_hex(3)}'
            if code not in self._codes:
                break
        self._codes.add(code)
        self._cased.setdefault(key, value)
        self.values[key] = code
        self.kinds[code] = kind
        self._compiled = None
        return code

    def _add(self, kind: str, value: str, min_len: int = 3):
        value = (value or '').strip().strip('\'"').strip()
        if len(value) < min_len or PLACEHOLDER.fullmatch(value) or value.lower() in ('none', 'null', 'true', 'false', 'nan'):
            return None
        if value.lower() in self.values:
            return self.values[value.lower()]
        return self.placeholder(kind, value)

    # ------------------------------------------------------------ discovery
    def _allow_dirs_from(self, root: Path, depth: int = 4, limit: int = 20000):
        """Folder names inside the app's own folder are part of the app, not of the person."""
        seen = 0
        stack = [(root, 0)]
        while stack and seen < limit:
            d, lvl = stack.pop()
            try:
                for e in os.scandir(d):
                    if e.is_file(follow_symlinks=False) and Path(e.name).suffix.lower().lstrip('.') in CODE_EXT:
                        self._dir_allow.add(Path(e.name).stem.lower())
                    elif e.is_dir(follow_symlinks=False):
                        seen += 1
                        self._dir_allow.add(e.name.lower())
                        if lvl + 1 < depth:
                            stack.append((Path(e.path), lvl + 1))
            except OSError:
                continue

    def _identity(self):
        """The person's and PC's names as the system reports them."""
        users = set(self._extra_users)
        for k in ('USERNAME', 'USER', 'LOGNAME'):
            users.add(os.environ.get(k, ''))
        try:
            users.add(getpass.getuser())
        except Exception:
            pass
        try:
            users.add(Path.home().name)
        except Exception:
            pass
        for k in ('USERPROFILE', 'HOME', 'LOCALAPPDATA', 'APPDATA', 'ONEDRIVE', 'OneDriveCommercial', 'OneDriveConsumer'):
            m = _USER_DIR.search(os.environ.get(k, '') or '')
            if m:
                users.add(m.group(1))
        hosts = set(self._extra_hosts)
        hosts.add(os.environ.get('COMPUTERNAME', ''))
        hosts.add(os.environ.get('USERDOMAIN', ''))
        for f in (socket.gethostname, platform.node):
            try:
                hosts.add(f())
            except Exception:
                pass
        for u in users:
            self._user(u)
        for h in hosts:
            self._computer(h)
        for k in ('ONEDRIVE', 'OneDriveCommercial'):
            v = os.environ.get(k, '')
            m = re.search(r'OneDrive - (.+)$', v)
            if m:
                self._add('org', m.group(1))

    def _user(self, name: str):
        name = (name or '').strip()
        if not name or name.lower() in GENERIC_USERS or len(name) < 2:
            return
        self._users.add(name)
        code = self._add('user', name, 2)
        if code is None:
            return
        # the Windows short (8.3) form of the user folder: "SYNTHP~1"
        letters = re.sub(r'[^A-Za-z0-9_$-]', '', name).upper()
        if len(re.sub(r'\s', '', name)) > 8 and letters:
            for i in range(1, 5):
                self.values.setdefault(f'{letters[:6]}~{i}'.lower(), code)
        # first part of a "First Last" name, as Windows sometimes uses it for the folder
        if ' ' in name:
            first = name.split()[0]
            if len(first) >= 4 and first.lower() not in GENERIC_USERS:
                self.values.setdefault(first.lower(), code)

    def _computer(self, name: str):
        name = (name or '').strip()
        if not name or name.lower() in GENERIC_HOSTS or len(name) < 3:
            return
        self._hosts.add(name)
        code = self._add('computer', name)
        short = name.split('.')[0]
        if code and len(short) >= 3 and short.lower() not in GENERIC_HOSTS:
            self.values.setdefault(short.lower(), code)

    @staticmethod
    def normalize(text: str) -> str:
        """Escaped and encoded forms written plainly, so discovery sees the values inside them."""
        t = text.replace('\\/', '/')
        t = re.sub(r'\\u([0-9a-fA-F]{4})', lambda m: chr(int(m.group(1), 16)), t)
        t = re.sub(r'\\x([0-9a-fA-F]{2})', lambda m: chr(int(m.group(1), 16)), t)
        try:
            t = html.unescape(t)
        except Exception:
            pass
        for _ in range(3):
            if '%' not in t:
                break
            u = unquote(t)
            if u == t:
                break
            t = u
        return t

    def _site(self, host: str):
        host = host.lower().strip('.').removeprefix('www.')
        if not host or self._loopback(host):
            return
        try:
            ipaddress.ip_address(host.strip('[]'))
            self._add('ip', host.strip('[]'))
            return
        except ValueError:
            pass
        code = self._add('site', host)
        labels = host.split('.')
        # the site's own name without "media7." or ".com": "cdn-synthetic.net", "cdn-synthetic"
        if len(labels) >= 2:
            cut = 3 if len(labels) >= 3 and len(labels[-2]) <= 3 and len(labels[-1]) == 2 else 2
            parent = '.'.join(labels[-cut:])
            if parent != host:
                self._add('site', parent)
            label = labels[-cut]
            if len(label) >= 4 and label not in DIR_ALLOW and label not in YTDLP_TAGS:
                self.values.setdefault(label, self.values.get(parent) or code)

    @staticmethod
    def _loopback(host: str) -> bool:
        h = host.lower().strip('[]')
        if h in ('localhost', '') or h.endswith(('.invalid', '.localhost')):
            return True
        try:
            a = ipaddress.ip_address(h)
            return a.is_loopback or a.is_unspecified
        except ValueError:
            return False

    def _path_parts(self, path: str, end_char: str):
        parts = [p for p in re.split(r'[\\/]+', path) if p]
        if not parts:
            return
        last = parts[-1]
        dirs = parts[:-1]
        # the last part: a file when it has an ending; a folder when the path was quoted or ended the line
        m = re.match(r'^(.+?\.[A-Za-z0-9]{1,5})(?=$|[\s,;)])', last)
        if m:
            self._file(m.group(1))
        elif end_char in ('"', "'", '\n', '') and last.strip():
            dirs.append(last.rstrip())
        elif ' (' in last:
            dirs.append(last.split(' (')[0])
        for p in dirs:
            self._dir(p)

    def _dir(self, name: str):
        name = name.strip()
        low = name.lower()
        if not name or low in self._dir_allow or _DIR_PATTERN_ALLOW.match(name) or len(name) > 120:
            return
        m = re.match(r'^(OneDrive|Dropbox|Google Drive|iCloud Drive|Box|Nextcloud|pCloud Drive|MEGA)'
                     r'(?:\s*[-(]\s*)(.+?)\)?$', name, re.I)
        if m:
            self._add('org', m.group(2))
            return
        if low in GENERIC_USERS:
            return
        self._add('dir', name, 1)

    def _file(self, name: str):
        m = _FILE_SUFFIX.match(name)
        if m:
            stem = m.group(1)
            whole = name[:name.rindex('.')]
            # The stem alone is enough when it is kept: the suffix chain (.f1080p, .temp) is
            # not private, and a title already known keeps its own placeholder.
            for v in (stem, whole):
                v = v.strip()
                if v and v.lower() not in GENERIC_STEMS and not _DIR_PATTERN_ALLOW.match(v):
                    if self._add('file', v, 1):
                        break
            return
        m = _ANY_EXT.match(name)
        if m and m.group(2).lower() not in CODE_EXT and m.group(1).lower() not in GENERIC_STEMS:
            if not _DIR_PATTERN_ALLOW.match(m.group(1)):
                self._add('file', m.group(1), 1)

    def _title(self, t: str):
        t = (t or '').strip()
        if len(t) < 3 or t.lower().startswith(('http://', 'https://')) or PLACEHOLDER.fullmatch(t) \
                or t.lower() in GENERIC_STEMS:
            return
        code = self._add('video', t)
        if not code:
            return
        # as it ends up in a file name: characters Windows doesn't allow dropped, swapped, or made full-width
        bad = r'[\\/:*?"<>|]'
        forms = {re.sub(bad, '', t).strip(), re.sub(bad, '_', t).strip(), re.sub(bad, ' ', t).strip(),
                 re.sub(r'\s+', ' ', re.sub(bad, ' ', t)).strip(), re.sub(bad, '-', t).strip(),
                 t.translate(str.maketrans({'/': '⧸', ':': '：', '*': '＊', '?': '？', '"': '＂', '<': '＜',
                                            '>': '＞', '|': '｜', '\\': '⧹'})),
                 re.sub(r'[<>:"/\\|?*\x00-\x1f]', '', t).strip().rstrip('.')[:180]}
        for f in forms:
            if len(f) >= 3:
                self.values.setdefault(f.lower(), code)
                self._cased.setdefault(f.lower(), f)

    def discover(self, texts: dict):
        """Collects every identifying value in the texts that will be exported."""
        self._identity()
        if self._app_dir:
            self._dir_allow.add(self._app_dir.name.lower())
            self._allow_dirs_from(self._app_dir)
        for n in self._names:
            self._title(n)
        variants = [t for raw in texts.values() for t in {raw, self.normalize(raw)}]
        for text in variants:
            self._discover_named(text)
        for text in variants:
            self._discover_text(text)
        # a value found in one place may be a folder elsewhere, so allowlisted words never become values
        for v in list(self.values):
            if self.values[v].startswith(('dir-', 'file-')) and (v in self._dir_allow or v in GENERIC_STEMS):
                del self.values[v]

    def _discover_text(self, text: str):
        self.job_tags |= set(_JOB_TAG.findall(text))
        for m in _TS_FULL.finditer(text):
            self._seen_time(m)
        for m in _TS_HTTP.finditer(text):
            try:
                t = datetime.datetime(int(m.group(3)), _MONTHS[m.group(2)], int(m.group(1)),
                                      int(m.group(4)), int(m.group(5)), int(m.group(6)))
                self.base = t if self.base is None or t < self.base else self.base
            except ValueError:
                pass
        for m in _URL.finditer(text):
            try:
                u = urlsplit(m.group(0).rstrip('.;:!?\''))
                self._site(u.hostname or '')
                if u.username:
                    self._user(u.username)
                for part in [p for p in u.path.split('/') if p][-1:]:
                    if '.' in part:
                        self._file(unquote(part))
            except ValueError:
                pass
        masked = _URL.sub(lambda m: ' ' * len(m.group(0)), text)
        for m in _EMAIL.finditer(masked):
            v = self.normalize(m.group(0))
            self._add('email', v)
            local, _, domain = v.partition('@')
            if len(local) >= 4:
                self.values.setdefault(local.lower(), self.values[v.lower()])
        for m in _BARE_DOMAIN.finditer(masked):
            d = m.group(1)
            # "core.py", "yt_dlp.networking" and the like aren't websites
            if d.lower().rsplit('.', 1)[-1] in CODE_EXT or re.match(r'^[\d.]+$', d) or d.lower().startswith('vg.'):
                continue
            self._site(d)
        for m in _LOCAL_HOST.finditer(masked):
            self._computer(m.group(1))
        for m in _UNC.finditer(masked):
            self._computer(m.group(1))
        for m in _USER_DIR.finditer(masked):
            self._user(m.group(1).strip())
        for rx in (_WIN_PATH, _POSIX_PATH):
            for m in rx.finditer(masked):
                end = masked[m.end()] if m.end() < len(masked) else ''
                self._path_parts(m.group(0), end)

    def _discover_named(self, text: str):
        """Titles, video IDs and extractor names, found where the logs name them. Run before the rest of
        discovery, so that a title met later as a file name keeps the same placeholder."""
        masked = _URL.sub(lambda m: ' ' * len(m.group(0)), text)
        for m in _YTDLP_LINE.finditer(masked):
            tag, vid = m.group(1), m.group(2).strip()
            low = tag.lower()
            if low in YTDLP_TAGS or re.fullmatch(r'[0-9a-f]{8}', tag):
                if low in ('info', 'generic', 'html5', 'youtube-dl') and not _YTDLP_VERBS.match(vid):
                    self._add('id', vid, 2)
                continue
            self._add('extractor', tag.split(':')[0], 2)
            if not _YTDLP_VERBS.match(vid):
                self._add('id', vid, 2)
        for m in _YTDLP_TAG.finditer(masked):
            tag = m.group(1)
            if tag.lower() not in YTDLP_TAGS and not re.fullmatch(r'[0-9a-f]{8}', tag):
                self._add('extractor', tag.split(':')[0], 2)
        for m in _CHOICES.finditer(masked):
            if m.group(1).lower() not in YTDLP_TAGS:
                self._add('extractor', m.group(1), 2)
        for line in masked.splitlines():
            r = _TRACE_RENAME.search(line)
            if r:
                self._title(r.group(2))
        # titles and the like named by their key in page data and job details
        for m in _KV.finditer(masked):
            if not _is_field(m):
                continue
            words = _words(m.group('k'))
            v = m.group('v') if m.group('v') is not None else (m.group('b') or '')
            if words and set(words) & TITLE_KEY_WORDS and not set(words) & SAFE_KEY_WORDS and len(v) >= 3:
                if not v.startswith(('{', '[')) and not v.isdigit():
                    self._title(v.encode().decode('unicode_escape', 'ignore') if '\\u' in v else v)
            if words and set(words) & {'user', 'username', 'owner', 'account', 'login', 'uploader', 'creator',
                                       'author', 'artist', 'channel'} and len(v) >= 3 and not v.isdigit():
                if v.lower() not in GENERIC_USERS and not v.startswith(('{', '[', 'http')):
                    self._add('value', v)

    def _seen_time(self, m):
        try:
            t = datetime.datetime(*(int(m.group(i)) for i in range(1, 6)), int(m.group(6) or 0))
        except ValueError:
            return
        if self.base is None or t < self.base:
            self.base = t

    # ------------------------------------------------------------ cleaning
    def _relative(self, m, http=False) -> str:
        try:
            if http:
                t = datetime.datetime(int(m.group(3)), _MONTHS[m.group(2)], int(m.group(1)),
                                      int(m.group(4)), int(m.group(5)), int(m.group(6)))
                frac = ''
            else:
                t = datetime.datetime(*(int(m.group(i)) for i in range(1, 6)), int(m.group(6) or 0))
                frac = m.group(7) if m.lastindex and m.lastindex >= 7 and m.group(7) else ''
        except (ValueError, IndexError):
            return '[time]'
        base = self.base or t
        secs = int((t - base).total_seconds())
        sign = '-' if secs < 0 else '+'
        secs = abs(secs)
        out = f'T{sign}{secs // 3600:02d}:{secs % 3600 // 60:02d}:{secs % 60:02d}'
        return out + (f'.{frac[:3]}' if frac else '')

    def _dates(self, text: str) -> str:
        text = _TS_FULL.sub(self._relative, text)
        text = _TS_HTTP.sub(lambda m: self._relative(m, True), text)
        text = _TS_HOUR.sub(lambda m: self._day(m) + f' hour {m.group(4)}', text)
        text = _DATE.sub(self._day, text)
        return _DATE_COMPACT.sub(self._day, text)

    def _day(self, m) -> str:
        try:
            d = datetime.date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        except ValueError:
            return m.group(0)
        if self.base is None:
            return '[date]'
        n = (d - self.base.date()).days
        return f'D{"+" if n >= 0 else "-"}{abs(n)}'

    def _url(self, url: str) -> str:
        tail = ''
        while url and url[-1] in '.;:!?\'':
            url, tail = url[:-1], url[-1] + tail
        try:
            u = urlsplit(url)
            host = u.hostname or ''
            port = u.port
        except ValueError:
            return 'https://site-unknown/…' + tail
        if u.scheme.lower() == 'file':
            return 'file://…' + tail
        if self._loopback(host):
            rest = u.path + ('?…' if u.query else '')
            return f'{u.scheme}://{u.netloc.rsplit("@", 1)[-1]}{rest}' + tail
        try:
            ipaddress.ip_address(host.strip('[]'))
            name = self._add('ip', host.strip('[]')) or 'ip-unknown'
        except ValueError:
            h = host.lower().removeprefix('www.')
            name = self.values.get(h) or self._add('site', h) or 'site-unknown'
        parts = [x for x in u.path.split('/') if x]
        ext = re.search(r'\.([A-Za-z0-9]{1,5})$', parts[-1]) if parts else None
        keep_ext = ext and (ext.group(1).lower() in MEDIA_EXT or ext.group(1).lower() in CODE_EXT
                            or ext.group(1).lower() in ('php', 'aspx', 'asp', 'jsp', 'xml', 'htm'))
        path = '/'.join('…' for _ in parts) + (ext.group(0) if keep_ext else '')
        self.replaced['site'] += 1
        return f'{u.scheme}://{name}/{path}' + ('?…' if u.query else '') + tail

    def _urls(self, text: str) -> str:
        text = _DATA_URI.sub(lambda m: f'data:{m.group(1) or ""}{";base64" if "base64" in (m.group(2) or "") else ""},'
                             f'[{len(m.group(0))} characters left out]', text)
        text = _URL_ENCODED.sub(self._url_encoded, text)
        text = _URL_ESCAPED.sub(lambda m: self._url(m.group(0).replace('\\/', '/')).replace('/', '\\/'), text)
        return _URL.sub(lambda m: self._url(m.group(0)), text)

    def _url_encoded(self, m) -> str:
        s, n = m.group(0), 0
        while '%' in s and n < 4:
            u = unquote(s)
            if u == s:
                break
            s, n = u, n + 1
        out = self._url(s)
        for _ in range(n):
            out = quote(out, safe='…')
        return out

    def _compile(self):
        long_forms, short_forms = {}, {}
        for value, code in self.values.items():
            if len(value) < 2 or code.startswith(value):
                continue
            cased = self._cased.get(value, value)
            forms = {value, json.dumps(value)[1:-1].lower(), json.dumps(value, ensure_ascii=False)[1:-1].lower(),
                     json.dumps(cased)[1:-1].lower(), json.dumps(cased.upper())[1:-1].lower(),
                     quote(cased, safe='').lower(), quote(cased.upper(), safe='').lower(),
                     value.replace('\\', '\\\\'), value.replace('/', '\\/'), quote(value, safe='').lower(),
                     quote(value).lower(), quote_plus(value).lower(), quote(quote(value, safe=''), safe='').lower(),
                     html.escape(value).lower(), value.replace(' ', '_'), value.replace(' ', '.'),
                     value.replace(' ', '-'), value.replace(' ', '%20'), value.replace(' ', '+')}
            single = re.fullmatch(r'[\w.-]+', value) is not None
            for f in forms:
                if len(f) < 2:
                    continue
                (short_forms if single and len(f) < 6 else long_forms).setdefault(f, code)
        self._map = {**short_forms, **long_forms}
        b0, b1 = r'(?<![A-Za-z0-9])', r'(?![A-Za-z0-9])'
        if long_forms:
            alt = '|'.join(re.escape(f) for f in sorted(long_forms, key=len, reverse=True))
            self._compiled = re.compile(f'{b0}(?:{alt}){b1}', re.I)
        else:
            self._compiled = re.compile(r'(?!x)x')
        if short_forms:
            alt = '|'.join(re.escape(f) for f in sorted(short_forms, key=len, reverse=True))
            # a short word is only taken out where it is a file or folder name, so "clip" stays in "clipboard"
            self._compiled_short = re.compile(r'(?:(?<=[\\/])|(?<=^)|(?<=[\'"]))(?:' + alt + r')'
                                              r'(?=[\\/\'"]|$|\.[A-Za-z0-9]{1,5}\b)', re.I | re.M)
        else:
            self._compiled_short = re.compile(r'(?!x)x')

    def _known(self, text: str) -> str:
        if self._compiled is None:
            self._compile()

        def swap(m):
            code = self._map.get(m.group(0).lower())
            if not code:
                return m.group(0)
            self.replaced[self.kinds.get(code, 'value')] += 1
            return code
        text = self._compiled.sub(swap, text)
        text = self._compiled_short.sub(swap, text)
        return self._truncated(text)

    def _truncated(self, text: str) -> str:
        """A known value cut short by the log ("Quiet…(+50)", "Quiet…") is still that value."""
        if '…' not in text:
            return text
        prefixes = [(v, c) for v, c in self.values.items() if len(v) >= 6]

        def swap(m):
            before = m.group(1)
            low = before.lower()
            for v, c in prefixes:
                for k in range(min(len(v), len(low)), 3, -1):
                    if low.endswith(v[:k]) and (k == len(low) or not low[-k - 1].isalnum()):
                        self.replaced[self.kinds.get(c, 'value')] += 1
                        return before[:-k] + c + '…'
            return m.group(0)
        return re.sub(r'([^\s…]{1,60}(?: [^\s…]{1,30}){0,8})…', swap, text)

    def _patterns(self, text: str) -> str:
        def ph(kind):
            def f(m):
                self.replaced[kind] += 1
                return self.placeholder(kind, self.normalize(m.group(0)))
            return f
        text = _JWT.sub(ph('token'), text)
        text = _BEARER.sub(lambda m: f'{m.group(1)} [hidden]', text)
        text = _EMAIL.sub(ph('email'), text)
        text = _GUID.sub(ph('device'), text)
        text = _MAC.sub(ph('mac'), text)

        def v6(m):
            s = m.group(1)
            try:
                a = ipaddress.IPv6Address(s.split('%')[0])
            except ValueError:
                return m.group(0)
            if a.is_loopback or a.is_unspecified:
                return m.group(0)
            self.replaced['ip'] += 1
            return m.group(0).replace(s, self.placeholder('ip', str(a)))
        text = _IPV6.sub(v6, text)

        def v4(m):
            octets = [int(x) for x in m.groups()]
            if any(o > 255 for o in octets) or octets[0] in (127, 0):
                return m.group(0)
            self.replaced['ip'] += 1
            return self.placeholder('ip', m.group(0))
        text = _IPV4.sub(v4, text)

        def tok(m):
            s = m.group(0)
            if PLACEHOLDER.search(s) or s[:8] in self.job_tags or s.lower() in self._dir_allow:
                return s
            if not (re.search(r'[A-Za-z]', s) and re.search(r'\d', s)):
                return s
            if '_' in s and re.fullmatch(r'[a-z0-9_]+', s) and not re.search(r'\d{4,}', s):
                return s   # a Python or option name such as "playlist_items" or "fragment_retries2"
            if '-' in s and all(len(p) <= 8 for p in s.split('-')):
                return s   # words joined by hyphens, as in a platform name ("6.18.44-generic-x86_64-with-glibc2")
            self.replaced['token'] += 1
            return self.placeholder('token', s)
        text = _LONG_ALNUM.sub(tok, text)
        text = _HEX.sub(tok, text)

        def b64(m):
            s = m.group(0)
            if s.startswith('/') or not (re.search(r'[A-Z]', s) and re.search(r'[a-z]', s) and re.search(r'\d', s)):
                return s
            self.replaced['token'] += 1
            return self.placeholder('token', s)
        return _LONG_B64.sub(b64, text)

    def _keys(self, text: str) -> str:
        def swap(m):
            if not _is_field(m):
                return m.group(0)
            words = _words(m.group('k'))
            if not words or not set(words) & SECRET_KEY_WORDS or set(words) & SAFE_KEY_WORDS:
                return m.group(0)
            v = m.group('v') if m.group('v') is not None else m.group('b')
            if v is None:
                return m.group(0)
            vs = v.strip()
            if (not vs or vs.lower() in ('none', 'null', 'true', 'false', '[]', '{}', '""', "''", '[hidden]')
                    or vs.startswith(('{', '[', '<')) or PLACEHOLDER.fullmatch(vs) or vs.startswith('[hidden')
                    or re.fullmatch(r'(?:https?|wss?)://(?:site|ip)-[0-9a-f]{6}/.*', vs) or '…' in vs
                    or re.fullmatch(r'-?\d{1,3}(?:\.\d+)?', vs) or vs in ('video', 'audio', 'clip')):
                return m.group(0)
            if m.group('b') is not None and re.fullmatch(r'[A-Za-z_][\w.]*\(', vs):
                return m.group(0)   # source code quoted in a traceback, such as 'Referer': data.get('referer')
            if set(words) & {'path', 'filename', 'filepath', 'folder', 'dir', 'home', 'temp', 'location'}:
                return m.group(0)   # paths are made anonymous part by part, so the app's own folders stay readable
            if set(words) & {'url', 'urls', 'link', 'href', 'src', 'webpage', 'referer', 'referrer', 'origin'} \
                    and not re.search(r'[\w-]+\.[a-z]{2,}', vs):
                return m.group(0)
            kind = 'video' if set(words) & TITLE_KEY_WORDS else 'value'
            code = self.values.get(vs.lower()) or self.placeholder(kind, vs)
            self.replaced[self.kinds.get(code, kind)] += 1
            q = m.group('vq') or ''
            return f"{m.group('q')}{m.group('k')}{m.group('q')}{m.group('sep')}{q}{code}{q}"
        return _KV.sub(swap, text)

    def _lines(self, text: str) -> str:
        out = []
        meta_indent = None
        for line in text.split('\n'):
            m = _METADATA.match(line)
            if m:
                meta_indent = len(m.group(1))
                out.append(line)
                continue
            if meta_indent is not None:
                mm = _META_LINE.match(line)
                if mm and len(mm.group(1)) > meta_indent:
                    key = mm.group(2).strip()
                    if key.lower() not in TECH_TAGS and mm.group(3).strip():
                        line = f'{mm.group(1)}{mm.group(2)}: [left out]'
                        self.replaced['metadata'] += 1
                    out.append(line)
                    continue
                meta_indent = None
            if _PAGE.search(line) or len(line) > 50000:
                p = _LOG_PREFIX.match(line)
                prefix = p.group(1) if p else ''
                out.append(f'{prefix}[page content left out: {len(line) - len(prefix):,} characters]')
                self.left_out['page content (HTML or very long data)'] += 1
                continue
            pm = _PROXY.search(line)
            if pm:
                keys = re.findall(r"'([\w-]+)'\s*:", pm.group(2))
                line = line[:pm.start(2)] + '{' + ', '.join(f"'{k}': '…'" for k in keys) + '}'
            cm = _TRACE_CLIP.search(line)
            if cm:
                line = line[:cm.start(2)] + self._summary(cm.group(2))
            am = _TRACE_TEXT_ARG.search(line)
            if am:
                line = line[:am.start(2)] + self._summary(am.group(2)) + am.group(3)
            out.append(line)
        return '\n'.join(out)

    @staticmethod
    def _summary(s: str) -> str:
        links = len(_URL.findall(s))
        return f'[text, {len(s)} characters, {links} link{"" if links == 1 else "s"}]'

    def clean(self, text: str) -> str:
        """The text made anonymous. Raises if something goes wrong: the caller leaves the text out then."""
        text = self._lines(text)
        text = self._dates(text)
        text = self._urls(text)
        text = self._known(text)
        text = self._keys(text)
        text = self._patterns(text)
        text = self._known(text)    # values revealed by the steps above (escaped forms are now plain)
        return self._check(text)

    def clean_obj(self, obj):
        """A JSON-like structure made anonymous: every string is cleaned and private keys are hidden."""
        if isinstance(obj, dict):
            out = {}
            for k, v in obj.items():
                words = _words(str(k))
                if isinstance(v, (str, int, float)) and not isinstance(v, bool) and set(words) & SECRET_KEY_WORDS \
                        and not set(words) & SAFE_KEY_WORDS and not set(words) & {'path', 'folder', 'dir', 'home', 'temp', 'location'}:
                    out[self.clean(str(k))] = self.placeholder('value', str(v)) if str(v) else v
                else:
                    out[self.clean(str(k))] = self.clean_obj(v)
            return out
        if isinstance(obj, (list, tuple)):
            return [self.clean_obj(x) for x in obj]
        if isinstance(obj, str):
            return self.clean(obj)
        return obj

    # ------------------------------------------------------------ the last check
    def leaks(self, line: str) -> list:
        """What in an already cleaned line still looks identifying (kinds only, never the values)."""
        found = []
        if self._compiled is None:
            self._compile()
        if self._compiled.search(line) or self._compiled_short.search(line):
            found.append('known value')
        masked = PLACEHOLDER.sub('', line)
        if _EMAIL.search(masked):
            found.append('email address')
        for m in _IPV4.finditer(masked):
            o = [int(x) for x in m.groups()]
            if all(x <= 255 for x in o) and o[0] not in (127, 0):
                found.append('IP address')
                break
        for m in _URL.finditer(line):
            try:
                h = urlsplit(m.group(0)).hostname or ''
            except ValueError:
                h = '?'
            if not self._loopback(h) and not PLACEHOLDER.fullmatch(h) and h not in ('site-unknown', 'ip-unknown'):
                found.append('web address')
                break
        if _JWT.search(masked):
            found.append('token')
        for m in re.finditer(r'(?i)[\\/](?:Users|home)(?:\\{1,2}|/)([^\\/\r\n\'"]+)', line):
            if m.group(1).strip().lower() not in GENERIC_USERS and not PLACEHOLDER.match(m.group(1)):
                found.append('user folder')
                break
        if _TS_FULL.search(line):
            found.append('date and time')
        return found

    def _check(self, text: str) -> str:
        out = []
        for line in text.split('\n'):
            bad = self.leaks(line)
            if bad:
                for b in bad:
                    self.left_out[f'line that still held: {b}'] += 1
                p = _LOG_PREFIX.match(line)
                out.append(f'{p.group(1) if p else ""}[line left out: it could not be made anonymous ({", ".join(bad)})]')
            else:
                out.append(line)
        return '\n'.join(out)

    # ------------------------------------------------------------ report
    def report(self, entries: list) -> str:
        kinds = Counter(self.kinds.values())
        lines = [
            'This archive was made anonymous when it was exported. The logs on the PC it came from are unchanged.',
            '',
            'Names of people, computers, websites, videos, files and folders, and addresses, accounts, IDs and',
            'tokens were replaced by placeholders such as "site-3f9a2c" or "video-81b0d4". The same thing has the',
            'same placeholder throughout this archive. The placeholders were made up at random for this export',
            'only, so they can\'t be matched with another export.',
            '',
            'Times are shown from the start of the oldest log in the archive, as T+hours:minutes:seconds, and',
            'dates as D+days. Entry names and dates inside the zip are fixed.',
            '',
            'Files:',
            *[f'  {e}' for e in entries],
            '',
            'Different values replaced, by kind:',
            *[f'  {k}: {n}' for k, n in sorted(kinds.items())],
            '',
            'Places replaced, by kind:',
            *[f'  {k}: {n}' for k, n in sorted(self.replaced.items())],
            '',
            'Left out:',
        ]
        if not self.left_out and not self.files_left_out:
            lines.append('  nothing')
        for k, n in sorted(self.left_out.items()):
            lines.append(f'  {k}: {n} line{"" if n == 1 else "s"}')
        for e, why in self.files_left_out:
            lines.append(f'  the file {e}: {why}')
        lines.append('  the private list of video names kept beside the logs (never exported)')
        return '\n'.join(lines) + '\n'


def entry_names(files: list) -> dict:
    """Archive names that say nothing about when the logs were written: log-01.log, log-02.log... oldest first."""
    out = {}
    hourly = sorted(f for f in files if re.fullmatch(r'\d{4}-\d\d-\d\d_\d\d\.log', f))
    for i, f in enumerate(hourly, 1):
        out[f] = f'log-{i:02d}.log'
    other = 0
    for f in sorted(files):
        if f in out:
            continue
        if re.fullmatch(r'crash(?:-[a-z]+)?\.log', f):
            out[f] = f
        else:
            other += 1
            ext = Path(f).suffix.lower() if re.fullmatch(r'\.[a-z0-9]{1,5}', Path(f).suffix.lower()) else '.txt'
            out[f] = f'other-{other:02d}{ext}'
    return out
