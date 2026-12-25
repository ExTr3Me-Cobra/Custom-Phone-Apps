"""Basilisk 7: a simple Windows video downloader built on yt-dlp.

The window is HTML (ui/) shown by pywebview in Edge WebView2; this file is the bridge between it and core.py.
"""
import ctypes
import json
import os
import re
import shutil
import subprocess
import sys
import threading
from pathlib import Path

import applog
import core

URL_RE = re.compile(r'https?://\S+', re.I)


class Api:
    """Everything the window can ask for. Names starting with _ are not visible to the window."""

    def __init__(self):
        self._lib = core.Library()
        self._dl = core.Downloader(self._lib, self._emit, build_number())
        self._dl.can_ask = lambda: self._window is not None  # a name question needs the window to answer it
        self._window = None
        self._lock = threading.Lock()
        self._models = None
        self._js_lg = applog.get('ui')
        import usage
        self._meter = usage.Meter()

    # ------------------------------------------------------------ plumbing
    def _emit(self, event):
        w = self._window
        if w:
            try:
                w.evaluate_js(f'window.onBackend && window.onBackend({json.dumps(event)})')
            except Exception:
                pass

    def _dialog(self, kind, **kw):
        import webview
        r = self._window.create_file_dialog(kind, **kw)
        if not r:
            return None
        return r[0] if isinstance(r, (list, tuple)) else r

    def _entry(self, entry_id):
        e = self._lib.get(entry_id)
        if not e:
            raise ValueError('That video is no longer in the library.')
        return e

    def _ok(self, entry):
        return {'ok': True, 'entry': self._lib.view(entry)}

    # ------------------------------------------------------------ start-up
    def state(self):
        if not getattr(self, '_measured', False):
            # older entries get their picture size and frame rate, measured in the background
            self._measured = True
            threading.Thread(target=lambda: self._lib.measure_all(lambda v: self._emit({'type': 'updated', 'entry': v})),
                             name='measure', daemon=True).start()
        return {'library': [self._lib.view(e) for e in self._lib.entries],
                'jobs': self._dl.list(), 'folder': self._lib.settings['folder'],
                'theme': self._lib.settings['theme'], 'build': build_number()}

    # ------------------------------------------------------------ the AI models (one-time downloads)
    def models(self):
        """What the start-up popup shows: which one-time downloads aren't on this PC yet, and how big they are."""
        import packs
        names = {'torch': 'GPU pack (runs the AI tools on the graphics card)', 'up-live': 'Upscaler: 2xLiveActionV1',
                 'up-anime': 'Upscaler: AnimeJaNai HD V3', 'fortuna': 'Fortuna FPS Booster (Anime)',
                 'vocals': 'Split vocals (RoFormer)', 'whisper-large': 'Whisper subtitles: translation model',
                 'whisper-turbo': 'Whisper subtitles: same-language model', 'whisper-tiny': 'Whisper subtitles: test model',
                 'whisper-cuda': 'Whisper subtitles: NVIDIA engine'}
        try:
            missing = [{'key': n, 'name': names.get(n, n), 'bytes': packs.missing_bytes([n])} for n in packs.everything() if not packs.have(n)]
            free = shutil.disk_usage(str(packs.root())).free
        except Exception as e:  # noqa: BLE001 - the popup is a convenience: never let it break start-up
            applog.get('app').warning('could not check the AI models: %s', e)
            missing, free = [], 0
        return {'missing': missing, 'total': sum(m['bytes'] for m in missing), 'free': free, 'folder': str(packs.root()),
                'running': bool(self._models and self._models.get('running')),
                'never': bool(self._lib.settings.get('models_never'))}

    def models_never(self, never):
        self._lib.settings['models_never'] = bool(never)
        self._lib.save()
        return True

    def models_cancel(self):
        if self._models:
            self._models['cancel'] = True
        return True

    def models_download(self):
        """Fetches every missing one-time download, one after another. Progress goes to the window as
        'models' events. One that fails is skipped (and named at the end); the rest still download."""
        import packs
        with self._lock:
            if self._models and self._models.get('running'):
                return True
            run = self._models = {'running': True, 'cancel': False}
        lg = applog.get('app')

        def work():
            failed, stopped = [], False
            try:
                todo = [m for m in self.models()['missing']]
                total, done = max(1, sum(m['bytes'] for m in todo)), 0
                for i, m in enumerate(todo):
                    def report(pct, sentence, m=m, done=done, i=i):
                        self._emit({'type': 'models', 'percent': 100.0 * (done + m['bytes'] * pct / 100.0) / total,
                                    'text': sentence, 'item': i + 1, 'items': len(todo), 'name': m['name']})
                    report(0.0, f'Starting on {m["name"]}.')
                    try:
                        packs.ensure(m['key'], report, lambda: run['cancel'])
                    except core.Cancelled:
                        stopped = True
                        break
                    except Exception as e:  # noqa: BLE001
                        lg.warning('one-time download of %s failed: %s', m['key'], e, exc_info=not isinstance(e, packs.PackError))
                        failed.append({'name': m['name'], 'why': str(e).rstrip('.') or type(e).__name__})
                    done += m['bytes']
            except Exception as e:  # noqa: BLE001
                lg.exception('the AI model download stopped')
                failed.append({'name': 'The download', 'why': str(e) or type(e).__name__})
            finally:
                run['running'] = False
                self._emit({'type': 'models_done', 'failed': failed, 'stopped': stopped})
        threading.Thread(target=work, name='models', daemon=True).start()
        return True

    def set_theme(self, theme):
        if theme in core.THEMES:
            self._lib.settings['theme'] = theme
            self._lib.save()
            if self._window is not None:
                dark_title_bar(self._window, theme != 'light')
        return self._lib.settings['theme']

    # ------------------------------------------------------------ downloading
    def links(self, text, limit=25):
        """The links in some pasted text, in order, without repeats (the batch window takes more at once)."""
        urls = URL_RE.findall(text or '')
        if not urls and (text or '').strip():
            urls = [text.strip()]
        out = []
        for u in urls:
            u = u.rstrip('.,);]>"\'')
            if u and u not in out:
                out.append(u)
        try:
            limit = max(1, min(500, int(limit)))
        except (TypeError, ValueError):
            limit = 25
        return out[:limit]

    def inspect(self, url):
        """What the picker shows for a link: every size and frame rate the site has, subtitle languages,
        or the news that only the screen-capture fallback can get it. Nothing is downloaded yet."""
        url = str(url or '').strip()
        res = self._dl.inspector.look(url)
        if res.get('kind') == 'record':
            # The downloader can't read the page: the hidden browser looks for the video on it now, in the
            # background, the way a recording would start. The picker's waiting text follows along.
            res = self._dl.browser_look(url, res, lambda text: self._emit({'type': 'inspect', 'url': url, 'text': text}))
        return self._picker_extras(res)

    def _picker_extras(self, res):
        """What every picker needs besides the sizes: which tools can run, and the boxes ticked last time."""
        import boost
        import packs
        import whisper
        res['booster'] = boost.available()  # None when the FPS Booster can be used
        # the other tools: why each can't be used (None when it can), and what its first use has to download
        res['tools'] = {'whisper': whisper.available(), 'upscalers': boost.UPSCALERS,
                        'first': {'fortuna': packs.missing_bytes(['torch', 'fortuna']),
                                  'up_live': packs.missing_bytes(['torch', 'up-live']),
                                  'up_anime': packs.missing_bytes(['torch', 'up-anime']),
                                  'vocals': packs.missing_bytes(['torch', 'vocals']),
                                  'whisper_same': packs.missing_bytes(whisper.needed('same')),
                                  'whisper_english': packs.missing_bytes(whisper.needed('english'))}}
        t = self._lib.settings.get('tools') or {}
        res['prefs'] = {'boost': bool(self._lib.settings.get('boost')), 'subs': self._lib.settings.get('subs') or [],
                        'anime': bool(t.get('anime')),
                        'upscale_to': t.get('upscale_to') if t.get('upscale_to') in (1080, 1440, 2160) else 0,
                        'whisper': bool(t.get('whisper')), 'whisper_mode': 'english' if t.get('whisper_mode') == 'english' else 'same',
                        'vocals': bool(t.get('vocals'))}
        return res

    def answer_name(self, job_id, action, name=''):
        """The answer to "a file with this name is already there": rename, replace or keep (both files)."""
        return self._dl.answer_name(str(job_id or ''), str(action or ''), str(name or ''))

    def prefetch(self, url):
        """A link waiting its turn in the picker: start the downloader's check on it now, in the background."""
        return self._dl.inspector.prefetch(str(url or '').strip())

    def inspect_stop(self, url):
        """The picker was closed while the hidden browser was still looking at this link."""
        self._dl.stop_look(str(url or '').strip())
        return True

    def usage(self):
        """What the three rings show: this app's share of the PC's processor, memory and graphics card."""
        return self._meter.read()

    def download(self, url, choice=None, title=None, thumb=None):
        """Starts a download with the picker's choice (see core.clean_choice)."""
        url = str(url or '').strip()
        if not url:
            return None
        c = core.clean_choice(choice)
        raw = choice if isinstance(choice, dict) else {}
        # Remembered for next time's pre-ticked boxes: what you wanted, even when this video couldn't use it
        # (a 60 fps video greys out the booster; a video without subtitles has none to tick).
        self._remember(raw, c)
        return self._dl.add(url, c, title or None, thumb or None)['id']

    def edit_info(self, entry_id):
        """The picker for a video already in the library (Edit): the size it is now, the bigger sizes the
        upscaler can make, the frame-rate booster, just the sound... The result is always a new copy."""
        import boost
        e = self._lib.get(str(entry_id or ''))
        if not e:
            return {'kind': 'error', 'url': '', 'error': 'That video is no longer in the library.'}
        p = Path(e['path'])
        if not p.is_file():
            return {'kind': 'error', 'url': '', 'error': 'The file isn\'t there any more: it was moved, renamed or deleted.'}
        if p.suffix.lower() not in core.VIDEO_EXTS:
            return {'kind': 'error', 'url': '', 'error': 'Only videos can be edited.'}
        try:
            info = boost.video_info(str(p))
        except Exception as ex:  # noqa: BLE001
            return {'kind': 'error', 'url': '', 'error': f'The video couldn\'t be read ({str(ex).rstrip(".")}).'}
        w, h, fps = info['width'], info['height'], info['fps']
        fps_r = round(float(fps), 3) if fps else None
        if e.get('width') != (w or None) or e.get('height') != (h or None) or e.get('fps') != fps_r:
            with self._lib.lock:
                e.update(width=w or None, height=h or None, fps=fps_r)
                self._lib.save()
            self._emit({'type': 'updated', 'entry': self._lib.view(e)})
        ftxt = f'{boost.fps_text(fps)} fps' if fps else ''
        short = min(w, h) if w and h else h
        opts = [{'id': 'same', 'kind': 'video', 'height': h or None, 'fps': round(float(fps)) if fps else None,
                 'label': f'{"4K" if short == 2160 else str(short) + "p"} as it is' if short else 'Size as it is',
                 'fps_text': ftxt, 'size': 0, 'hdr': False, 'boost': not fps or boost.needs_boost(fps), 'two': False},
                {'id': 'audio', 'kind': 'audio', 'height': None, 'fps': None, 'label': 'Audio only (MP3)',
                 'fps_text': '', 'size': 0, 'hdr': False, 'boost': False, 'two': False}]
        res = {'kind': 'video', 'edit': e['id'], 'url': e.get('url') or '', 'title': e.get('title') or p.stem,
               'thumb': self._lib.thumb_uri(e['id']), 'site': 'On this PC', 'uploader': '', 'language': e.get('language') or '',
               'duration': info.get('duration') or e.get('duration'), 'live': False, 'subs': [],
               'width': w, 'height': h, 'fps': fps_r, 'options': opts, 'default': 'same'}
        return self._picker_extras(res)

    def edit(self, entry_id, choice=None):
        """Starts an Edit: a new copy of a library video, made with the picker's choice."""
        e = self._lib.get(str(entry_id or ''))
        if not e:
            return None
        c = core.clean_choice(choice)
        self._remember(choice if isinstance(choice, dict) else {}, c)
        return self._dl.edit(dict(e), c)['id']

    def _remember(self, raw, c):
        if 'want_boost' in raw:
            self._lib.settings['boost'] = bool(raw['want_boost'])
        if isinstance(raw.get('want'), dict):
            w = raw['want']
            self._lib.settings['tools'] = {'anime': bool(w.get('anime')),
                                           'upscale_to': w.get('upscale_to') if w.get('upscale_to') in (1080, 1440, 2160) else 0,
                                           'whisper': bool(w.get('whisper')),
                                           'whisper_mode': 'english' if w.get('whisper_mode') == 'english' else 'same',
                                           'vocals': bool(w.get('vocals'))}
        if c['kind'] == 'video' and raw.get('offered_subs'):
            self._lib.settings['subs'] = [x['code'] for x in c['subs']]
        self._lib.save()

    def cancel(self, job_id):
        self._dl.cancel(job_id)

    def retry(self, job_id):
        self._dl.retry(job_id)

    def clipboard(self):
        """Text on the Windows clipboard (the Paste button)."""
        if os.name != 'nt':
            return ''
        u32, k32 = ctypes.windll.user32, ctypes.windll.kernel32
        u32.GetClipboardData.restype = ctypes.c_void_p
        k32.GlobalLock.restype = ctypes.c_void_p
        k32.GlobalLock.argtypes = [ctypes.c_void_p]
        k32.GlobalUnlock.argtypes = [ctypes.c_void_p]
        if not u32.OpenClipboard(None):
            return ''
        try:
            h = u32.GetClipboardData(13)  # CF_UNICODETEXT
            if not h:
                return ''
            p = k32.GlobalLock(h)
            try:
                return ctypes.wstring_at(p) if p else ''
            finally:
                k32.GlobalUnlock(h)
        finally:
            u32.CloseClipboard()

    def choose_folder(self):
        import webview
        d = self._dialog(webview.FileDialog.FOLDER, directory=self._lib.settings['folder'])
        if d:
            self._lib.settings['folder'] = d
            self._lib.save()
        return self._lib.settings['folder']

    def open_download_folder(self):
        self._explorer([self._lib.settings['folder']])

    # ------------------------------------------------------------ library actions
    def play(self, entry_id):
        e = self._entry(entry_id)
        if not os.path.isfile(e['path']):
            return {'ok': False, 'error': 'The file isn\'t there any more. Use Locate file to find it.'}
        os.startfile(e['path'])  # noqa: only on Windows
        return {'ok': True}

    def thumbs(self, ids):
        """The pictures of the library cards that came into sight: {id: picture}."""
        return self._lib.thumbs(ids)

    def show(self, entry_id):
        e = self._entry(entry_id)
        if os.path.isfile(e['path']):
            self._explorer(['/select,', e['path']])
        elif os.path.isdir(os.path.dirname(e['path'])):
            self._explorer([os.path.dirname(e['path'])])
        else:
            return {'ok': False, 'error': 'Neither the file nor its folder is there any more. Use Locate file to find it.'}
        return {'ok': True}

    @staticmethod
    def _explorer(args):
        if os.name == 'nt':
            subprocess.Popen(['explorer', *args])

    def move(self, entry_id):
        """Moves the file to a folder picked in a Windows folder window."""
        import webview
        e = self._entry(entry_id)
        if not os.path.isfile(e['path']):
            return {'ok': False, 'error': 'The file isn\'t there any more. Use Locate file to find it.'}
        d = self._dialog(webview.FileDialog.FOLDER, directory=os.path.dirname(e['path']))
        if not d:
            return {'ok': False}
        target = Path(d) / Path(e['path']).name
        if os.path.normcase(str(target)) == os.path.normcase(e['path']):
            return {'ok': False}
        if target.exists():
            return {'ok': False, 'error': f'There\'s already a file called "{target.name}" in that folder.'}
        try:
            shutil.move(e['path'], target)
        except PermissionError:
            return {'ok': False, 'error': 'The file is open in another program. Close it and try again.'}
        except OSError as ex:
            return {'ok': False, 'error': f'Couldn\'t move it: {ex.strerror or ex}'}
        e['path'] = str(target)
        self._lib.save()
        return self._ok(e)

    def rename(self, entry_id, title):
        """Renames the video: its title here and its file name in Windows."""
        e = self._entry(entry_id)
        title = (title or '').strip()
        name = core.clean_name(title)
        if not name:
            return {'ok': False, 'error': 'Type a name.'}
        p = Path(e['path'])
        if p.is_file():
            target = p.with_name(name + p.suffix)
            if os.path.normcase(str(target)) != os.path.normcase(str(p)):
                if target.exists():
                    return {'ok': False, 'error': f'There\'s already a file called "{target.name}" in that folder.'}
                try:
                    p.rename(target)
                except PermissionError:
                    return {'ok': False, 'error': 'The file is open in another program. Close it and try again.'}
                except OSError as ex:
                    return {'ok': False, 'error': f'Couldn\'t rename it: {ex.strerror or ex}'}
                self._rename_sidecars(p, target)
            elif str(target) != str(p):  # only the letter case changed
                try:
                    p.rename(target)
                except PermissionError:
                    return {'ok': False, 'error': 'The file is open in another program. Close it and try again.'}
                except OSError as ex:
                    return {'ok': False, 'error': f'Couldn\'t rename it: {ex.strerror or ex}'}
                self._rename_sidecars(p, target)
            e['path'] = str(target)
        e['title'] = title
        self._lib.save()
        return self._ok(e)

    def set_thumbnail(self, entry_id):
        """Picks a picture and makes it the video's thumbnail, here and in Windows Explorer."""
        import webview
        e = self._entry(entry_id)
        f = self._dialog(webview.FileDialog.OPEN, allow_multiple=False,
                         file_types=('Pictures (' + ';'.join(core.IMAGE_EXTS) + ')', 'All files (*.*)'))
        if not f:
            return {'ok': False}
        try:
            data = Path(f).read_bytes()
        except OSError as ex:
            return {'ok': False, 'error': f'Couldn\'t open that picture: {ex.strerror or ex}'}
        saved = core.save_thumb(data, e['id'])
        if not saved:
            return {'ok': False, 'error': 'That file isn\'t a picture this app can read.'}
        note = None
        if os.path.isfile(e['path']):
            note = core.embed_cover(e['path'], str(saved[1]))
        res = self._ok(e)
        if note:
            res['note'] = note
        return res

    def locate(self, entry_id):
        """For a file that was moved or renamed outside the app: point the library at it."""
        import webview
        e = self._entry(entry_id)
        start = os.path.dirname(e['path'])
        f = self._dialog(webview.FileDialog.OPEN, allow_multiple=False,
                         directory=start if os.path.isdir(start) else self._lib.settings['folder'],
                         file_types=('Videos and audio (*.mp4;*.mkv;*.webm;*.mov;*.m4v;*.avi;*.flv;*.ogv;*.ts;*.wmv;'
                                     '*.mp3;*.m4a;*.mka;*.opus;*.ogg;*.flac;*.wav;*.aac)', 'All files (*.*)'))
        if not f:
            return {'ok': False}
        e['path'] = str(Path(f))
        self._lib.save()
        return self._ok(e)

    @staticmethod
    def _rename_sidecars(old: Path, new: Path):
        """The subtitle files saved next to a video follow it when it's renamed."""
        for f in core.sidecars(old):
            to = new.with_name(new.stem + f.name[len(old.stem):])
            if os.path.normcase(str(to)) == os.path.normcase(str(f)) and str(to) == str(f):
                continue
            try:
                if not to.exists() or os.path.normcase(str(to)) == os.path.normcase(str(f)):
                    f.rename(to)
            except OSError as ex:
                applog.get('app').warning('subtitle file %s not renamed: %s', f.name, ex)

    def remove(self, entry_id, delete_file):
        """Takes it out of the library; with delete_file, also sends the file to the Recycle Bin."""
        e = self._entry(entry_id)
        if delete_file and os.path.isfile(e['path']):
            try:
                from send2trash import send2trash
                side = core.sidecars(e['path'])
                send2trash(e['path'])
                for f in side:
                    try:
                        send2trash(str(f))
                    except Exception as ex:  # noqa: BLE001 - the video itself is already gone
                        applog.get('app').warning('subtitle file %s not deleted: %s', f.name, ex)
            except Exception as ex:
                return {'ok': False, 'error': f'Couldn\'t delete the file: {ex}'}
        with self._lib.lock:
            self._lib.entries = [x for x in self._lib.entries if x['id'] != entry_id]
            self._lib.drop_thumbs(entry_id)
            self._lib.save()
        return {'ok': True}

    def open_link(self, entry_id):
        import webbrowser
        webbrowser.open(self._entry(entry_id)['url'])

    # ------------------------------------------------------------ activity log
    def log_js(self, level, msg):
        """Errors and warnings from the window's own code."""
        lvl = {'error': 40, 'warning': 30, 'warn': 30, 'info': 20}.get(level, 10)
        self._js_lg.log(lvl, '%s', applog.short(msg, 4000))

    def recent_log(self):
        return {'text': applog.recent(), 'folder': str(applog.log_dir())}

    def export_log(self):
        import webview
        name = 'Basilisk7-diagnostics.zip'
        dest = self._dialog(webview.FileDialog.SAVE, directory=os.path.join(os.path.expanduser('~'), 'Desktop'),
                            save_filename=name, file_types=('Zip file (*.zip)',))
        if not dest:
            return {'ok': False}
        if not dest.lower().endswith('.zip'):
            dest += '.zip'
        names = [x for e in self._lib.entries for x in (e.get('title'), Path(str(e.get('path') or '')).stem)]
        applog.export(dest, self._lib.settings, names)
        self._explorer(['/select,', dest])
        return {'ok': True, 'path': dest}

    def open_log_folder(self):
        os.startfile(str(applog.log_dir()))

    def clear_log(self):
        applog.clear()
        return True


def dark_title_bar(window, dark=True):
    """Windows 10/11: make the title bar dark (or light, for the Light theme) to match."""
    try:
        hwnd = window.native.Handle.ToInt64()
        val = ctypes.c_int(1 if dark else 0)
        for attr in (20, 19):  # DWMWA_USE_IMMERSIVE_DARK_MODE (new, old)
            if ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(val), ctypes.sizeof(val)) == 0:
                break
    except Exception:
        pass


def set_window_icon(window, ico):
    """Give the title bar, taskbar and Alt+Tab the icon size drawn for this screen's scaling.

    Without this Windows shrinks a single 32 px picture for everything, which looks soft on
    scaled displays. icon.ico holds a hand-made picture for every size, so each slot gets its own.
    """
    if os.name != 'nt' or not ico.is_file():
        return
    try:
        u = ctypes.windll.user32
        hwnd = window.native.Handle.ToInt64()
        try:
            dpi = u.GetDpiForWindow(ctypes.c_void_p(hwnd)) or 96
            metric = lambda m: u.GetSystemMetricsForDpi(m, dpi)  # noqa: E731
        except AttributeError:
            metric = u.GetSystemMetrics
        u.LoadImageW.restype = ctypes.c_void_p
        u.SendMessageW.argtypes = (ctypes.c_void_p, ctypes.c_uint, ctypes.c_void_p, ctypes.c_void_p)
        WM_SETICON, IMAGE_ICON, LR_LOADFROMFILE = 0x80, 1, 0x10
        for which, w_metric in ((0, 49), (1, 11)):  # ICON_SMALL: SM_CXSMICON, ICON_BIG: SM_CXICON
            size = metric(w_metric)
            h = u.LoadImageW(None, str(ico), IMAGE_ICON, size, size, LR_LOADFROMFILE)
            if h:
                u.SendMessageW(ctypes.c_void_p(hwnd), WM_SETICON, ctypes.c_void_p(which), ctypes.c_void_p(h))
    except Exception:
        applog.get('app').debug('could not set the window icon', exc_info=True)


def selftest(out_file, download):
    """Run by the build against the finished exe (no window): checks the bundle has everything."""
    import tempfile
    import time
    import traceback
    import zipfile
    report = {'ok': False}
    try:
        applog.setup(build_number())
        applog.get('selftest').info('self-test log line')
        z = os.path.join(tempfile.gettempdir(), 'vg-selftest-log.zip')
        applog.export(z, {'folder': 'x'})
        with zipfile.ZipFile(z) as zf:
            names = zf.namelist()
        assert 'system-info.txt' in names and any(n.startswith('logs/') for n in names), names
        report['log_export'] = names
        assert (core.resource_dir() / 'ui' / 'recorder.js').is_file(), 'recorder.js missing'
        assert (core.resource_dir() / 'ui' / 'logo.png').is_file(), 'logo missing'
        from PIL import Image
        with Image.open(core.resource_dir() / 'icon.ico') as ico:
            report['icon_sizes'] = sorted(w for w, _ in ico.info['sizes'])
        assert {16, 20, 24, 32, 48, 256} <= set(report['icon_sizes']), 'icon sizes missing'
        import recorder  # noqa: F401
        import yt_dlp
        from yt_dlp.extractor import gen_extractor_classes
        from yt_dlp.extractor.youtube.jsc._builtin import vendor
        import yt_dlp_ejs.yt.solver  # noqa: F401
        report['yt_dlp'] = yt_dlp.version.__version__
        with yt_dlp.YoutubeDL({'quiet': True}) as ydl:
            report['impersonate'] = [str(t) for t, _ in ydl._get_available_impersonate_targets()][:3]
        assert report['impersonate'], 'curl_cffi (browser impersonation) missing'
        report['extractors'] = sum(1 for _ in gen_extractor_classes())
        assert report['extractors'] > 1000, 'extractors missing'
        for f in ('yt.solver.core.js', 'yt.solver.deno.lib.js'):
            assert vendor.load_script(f), f'{f} missing'
        for name in ('ffmpeg', 'ffprobe', 'deno'):
            exe = core.tool(name)
            assert exe and str(core.resource_dir()) in exe, f'{name} not bundled: {exe}'
            r = core.run([exe, '--version' if name == 'deno' else '-version'], 60)
            report[name] = (r.stdout or '').splitlines()[0]
        assert (core.resource_dir() / 'ui' / 'index.html').is_file(), 'ui missing'
        import send2trash  # noqa: F401
        import numpy  # noqa: F401
        import boost  # noqa: F401
        report['booster_files'] = boost.available() or 'present'
        import webview  # noqa: F401
        import packs
        import psutil  # noqa: F401
        import usage
        import whisper
        report['whisper_files'] = whisper.available() or 'present'
        assert os.path.isfile(core.tool('uv')) and str(core.resource_dir()) in core.tool('uv'), 'uv not bundled'
        for f in ('vocals.py', 'fortuna_server.py', 'common.py', 'fortuna/gmfss.py', 'fortuna/model/gmflow/gmflow.py',
                  'roformer/models/bs_roformer/mel_band_roformer.py'):
            assert (core.resource_dir() / 'aitools' / f).is_file(), f'aitools/{f} missing'
        meter = usage.Meter()
        meter.read()
        time.sleep(1.0)
        report['usage'] = meter.read()
        assert report['usage']['cpu'] is not None and report['usage']['ram'] > 0, report['usage']
        if download:
            lib = core.Library()
            lib.settings['folder'] = download
            events = []
            d = core.Downloader(lib, events.append, build_number())
            url = 'https://archive.org/details/Popeye_forPresident'
            look = d.inspector.look(url)
            assert look['kind'] == 'video' and look['options'], look
            report['picker'] = [f"{o['label']} {o['fps_text']}".strip() for o in look['options']]
            pick = [o for o in look['options'] if o['kind'] == 'video'][-1]  # the smallest: quick to fetch
            d.add(url, {**pick, 'boost': False}, look['title'], look.get('thumb'))
            t = time.time()
            while d.list() and time.time() - t < 300:
                time.sleep(1)
            errs = [e['job']['error'] for e in events if e['type'] == 'job' and e['job'].get('error')]
            assert not errs, errs
            assert lib.entries and os.path.isfile(lib.entries[0]['path']), 'nothing downloaded'
            got = lib.entries[0]['path']
            report['downloaded'] = [lib.entries[0]['title'], os.path.getsize(got)]
            report['thumbnail'] = bool(lib.thumb_uri(lib.entries[0]['id']))
            steps = sorted({(e['job']['step'], e['job']['steps']) for e in events if e['type'] == 'job' and e['job']['step']})
            report['steps'] = steps
            r = core.run([core.tool('ffprobe'), '-v', 'error', '-show_entries', 'format_tags', '-of', 'json', got], 60)
            tags = {k.lower(): v for k, v in (json.loads(r.stdout or '{}').get('format', {}).get('tags') or {}).items()}
            report['tags'] = sorted(tags)
            assert tags.get('title') and 'encoder' not in tags, f'tags not clean: {tags}'
            r = core.run([core.tool('ffmpeg'), '-v', 'error', '-i', got, '-t', '5', '-f', 'null', '-'], 300)
            assert r.returncode == 0 and not (r.stderr or '').strip(), f'tagged file does not play: {r.stderr}'

            # The FPS Booster with the real RIFE engine, on a short clip (on the processor here: build
            # machines have no graphics card). Drawings held for two frames, with a hard cut in the middle.
            import boost
            assert boost.available() is None, boost.available()
            clip = os.path.join(download, 'boost-in.mp4')
            r = core.run([core.tool('ffmpeg'), '-y', '-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=12:duration=1',
                          '-f', 'lavfi', '-i', 'smptebars=size=320x180:rate=12:duration=1', '-f', 'lavfi', '-i', 'sine=duration=2',
                          '-filter_complex', '[0:v][1:v]concat=n=2:v=1,fps=24[v]', '-map', '[v]', '-map', '2:a',
                          '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', clip], 120)
            assert r.returncode == 0, r.stderr
            said = []
            stats = boost.run(clip, os.path.join(download, 'boost-out.mp4'), Path(download) / 'boost-tmp',
                              lambda pct, text: said.append(text), lambda: False, build_number())
            assert stats and stats['frames_out'] == 120 and stats['drawn'] > 20 and stats['cuts'] == 1, stats
            out = boost.video_info(os.path.join(download, 'boost-out.mp4'))
            assert float(out['fps']) == 60 and abs(out['duration'] - 2) < 0.1, out
            report['booster'] = {k: stats[k] for k in ('engine', 'frames_in', 'frames_out', 'drawn', 'repeats', 'cuts', 'seconds')}
            report['booster_said'] = said[-2:] if said else []
            if os.environ.get('BASILISK_TEST_AI'):
                selftest_ai(report, download)
        report['ok'] = True
    except Exception:
        report['error'] = traceback.format_exc()
    Path(out_file).write_text(json.dumps(report, indent=1), encoding='utf-8')
    return 0 if report['ok'] else 1


def selftest_ai(report, folder):
    """The real AI engines, each on a few seconds of material (on the processor: build machines have no
    graphics card): Whisper, the GPU pack install, both upscalers, Fortuna and the vocal splitter."""
    import time
    import boost
    import packs
    import whisper
    ff = core.tool('ffmpeg')
    quiet = lambda *a: None  # noqa: E731
    never = lambda: False  # noqa: E731

    # Whisper on a famous eleven seconds of speech, with the smallest model
    speech = os.environ.get('BASILISK_TEST_SPEECH')
    if speech:
        said = []
        packs.ensure(whisper.model_pack('same'), lambda pct, text: said.append(text), never)
        res = whisper.make(speech, 'same', Path(folder) / 'whisper-tmp', lambda pct, text: said.append(text), never)
        text = Path(res['file']).read_text('utf-8').lower() if res else ''
        assert res and 'country' in text, (res, text)
        report['whisper'] = {'device': res['device'], 'lines': res['cues'], 'spoken': res['spoken'], 'said': said[-1],
                             'download_said': said[0]}

    # the GPU pack: its own Python with PyTorch (the processor build here), then the model files
    t = time.time()
    said = []
    for name in ('torch', 'fortuna', 'vocals', 'up-live', 'up-anime'):
        packs.ensure(name, lambda pct, text: said.append((round(pct, 1), text)), never)
        assert packs.have(name), name
    pcts = [p for p, _ in said]
    report['gpu_pack_source'] = json.loads((packs.torch_dir() / 'ok.json').read_text('utf-8')).get('source')
    report['gpu_pack'] = {'seconds': round(time.time() - t), 'python': packs.python(), 'updates': len(said),
                          'said': [said[len(said) // 3][1], said[-1][1]]}
    assert os.path.isfile(packs.python()), packs.python()
    assert all(0 <= p <= 100 for p in pcts), pcts

    # Fortuna: drawings held for two frames with a hard cut, as for RIFE above
    # the upscalers: six drawings, each held for two frames. One pass (2x), then two passes fitted down.
    small = os.path.join(folder, 'up-in.mp4')
    r = core.run([ff, '-y', '-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=128x72:rate=6:duration=1', '-f', 'lavfi',
                  '-i', 'sine=duration=1', '-vf', 'fps=12', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', small], 120)
    assert r.returncode == 0, r.stderr
    for kind, height, target, dims in (('live', 72, 144, (256, 144)), ('anime', 1080, 200, (356, 200)), ('anime', 72, 144, (256, 144))):
        name = f'{kind}_{"hd" if height >= 720 else "sd"}' if kind == 'anime' else kind
        out = os.path.join(folder, f'up-{name}.mp4')
        model = packs.upscale_model(kind, height)
        assert os.path.isfile(model), model
        upscaler = {'python': packs.python(), 'script': packs.tool_script('upscale_server.py'), 'model': model, 'cpu': True}
        stats = boost.run(small, out, Path(folder) / 'up-tmp', quiet, never, build_number(), interp=None, upscale=kind,
                          target=target, upscaler=upscaler)
        vi = boost.video_info(out)
        assert stats and (vi['width'], vi['height']) == dims and stats['frames_out'] == 12 and stats['enlarged'] <= 7, (stats, vi)
        # the enlarged picture must still be the same picture (a blank or scrambled frame would be far off)
        r = core.run([ff, '-v', 'error', '-i', out, '-i', small, '-filter_complex',
                      f'[1:v]scale={dims[0]}:{dims[1]}:flags=bicubic[b];[0:v][b]psnr=stats_file=-', '-f', 'null', '-'], 120)
        psnr = [float(x.split('psnr_avg:')[1].split()[0]) for x in (r.stdout or '').splitlines() if 'psnr_avg:' in x]
        assert psnr and min(psnr) > 18, (name, psnr, r.stderr)
        # the sound must have come along in the second step
        r = core.run([core.tool('ffprobe'), '-v', 'error', '-select_streams', 'a', '-show_entries', 'stream=codec_name', '-of', 'csv=p=0', out], 60)
        assert (r.stdout or '').strip(), ('no sound', name)
        report[f'upscaler_{name}'] = {'engine': stats['engine'], 'model': os.path.basename(model), 'enlarged': stats['enlarged'],
                                      'seconds': stats['seconds'], 'psnr_vs_bicubic': round(min(psnr), 1)}

    clip = os.path.join(folder, 'fortuna-in.mp4')
    r = core.run([ff, '-y', '-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=256x144:rate=12:duration=0.5',
                  '-f', 'lavfi', '-i', 'smptebars=size=256x144:rate=12:duration=0.5', '-f', 'lavfi', '-i', 'sine=duration=1',
                  '-filter_complex', '[0:v][1:v]concat=n=2:v=1,fps=24[v]', '-map', '[v]', '-map', '2:a',
                  '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', clip], 120)
    assert r.returncode == 0, r.stderr
    fortuna = {'python': packs.python(), 'script': packs.tool_script('fortuna_server.py'),
               'weights': str(packs.folder('fortuna')), 'cpu': True}
    out = os.path.join(folder, 'fortuna-out.mp4')
    stats = boost.run(clip, out, Path(folder) / 'fortuna-tmp', quiet, never, build_number(), interp='fortuna', fortuna=fortuna)
    vi = boost.video_info(out)
    assert stats and stats['frames_out'] == 60 and stats['drawn'] > 10 and stats['cuts'] == 1 and float(vi['fps']) == 60, (stats, vi)
    # every drawn frame must sit between its neighbours: compare the result with the original, frame for frame
    r = core.run([ff, '-v', 'error', '-i', out, '-i', clip, '-filter_complex',
                  '[1:v]fps=60[b];[0:v][b]psnr=stats_file=-', '-f', 'null', '-'], 120)
    psnr = [float(x.split('psnr_avg:')[1].split()[0]) for x in (r.stdout or '').splitlines() if 'psnr_avg:' in x]
    assert psnr and sorted(psnr)[len(psnr) // 10] > 14, (sorted(psnr)[:8], r.stderr)
    report['fortuna'] = {k: stats[k] for k in ('engine', 'frames_in', 'frames_out', 'drawn', 'repeats', 'cuts', 'seconds')}
    report['fortuna']['psnr_low'] = round(sorted(psnr)[len(psnr) // 10], 1)

    # Split vocals: a 10-second tone. The two parts must add back up to the original.
    song = os.path.join(folder, 'song.mp3')
    r = core.run([ff, '-y', '-v', 'error', '-f', 'lavfi', '-i', 'sine=frequency=330:duration=10', '-ac', '2', '-c:a', 'libmp3lame', '-q:a', '2', song], 120)
    assert r.returncode == 0, r.stderr
    tmp = Path(folder) / 'split-tmp'
    seen = []
    res = packs.run_tool('vocals.py', {'src': song, 'weights': str(packs.path('vocals')), 'vocals': str(tmp / 'v.wav'),
                                       'instrumental': str(tmp / 'i.wav'), 'cpu': True}, tmp, seen.append, never, idle=1800)
    r = core.run([ff, '-v', 'error', '-i', str(tmp / 'v.wav'), '-i', str(tmp / 'i.wav'), '-i', song, '-filter_complex',
                  '[0:a][1:a]amix=inputs=2:normalize=0[sum];[2:a]aresample=44100,aeval=exprs=-val(0)|-val(1)[neg];'
                  '[sum][neg]amix=inputs=2:normalize=0,astats=metadata=0:measure_overall=RMS_level:measure_perchannel=none',
                  '-f', 'null', '-'], 120)
    levels = [float(x.rsplit(':', 1)[1]) for x in (r.stderr or '').splitlines() if 'RMS level dB' in x and 'inf' not in x]
    assert os.path.getsize(tmp / 'v.wav') > 1_000_000 and (not levels or levels[-1] < -40), (levels, r.stderr[-400:])
    report['vocals'] = {'device': res.get('device'), 'seconds': res.get('seconds'), 'parts': seen[-2].get('total') if len(seen) > 1 else None,
                        'residual_db': levels[-1] if levels else 'silent'}


def selftest_browser(out_file, folder):
    """The hidden-window path, for real, against made-up player pages served from this PC (selftest_pages.py):
    players several frames deep, playlists with no file ending and the wrong declared type, a blob/MSE player,
    a redirected file behind a cookie, an address that expires, and protected video that must be refused.
    Each page is given to the app as a real job; what it saved and what it reported finding are checked."""
    import time
    import webview
    import recorder
    import selftest_pages
    folder = Path(folder)
    (folder / 'lib').mkdir(parents=True, exist_ok=True)
    report = {'ok': False, 'pages': {}}

    def finish(code):
        try:
            Path(out_file).write_text(json.dumps(report, indent=1, default=str), 'utf-8')
        finally:
            os._exit(code)
    threading.Timer(1500, lambda: (report.update(error='timed out'), finish(3))).start()
    try:
        selftest_pages.make_media(folder / 'media', core)
        pages = selftest_pages.Pages(folder / 'media')
        applog.setup(build_number())
        recorder.install()
        api = Api()
        api._lib.settings['folder'] = str(folder / 'lib')
        core.Downloader.browser = recorder.BrowserGrabber()
        webview.create_window('Basilisk 7 self-test', html='<p>self-test</p>', hidden=True)

        def one(want):
            out = report['pages'][want['name']] = {}
            t = time.time()
            before = len(api._lib.entries)
            seen = len(pages.hits)
            job = api._dl.add(pages.url(want['name']), {'kind': 'record'})
            while time.time() - t < 150 and job.get('status') not in ('error', 'done', 'finished') and job['id'] in api._dl.jobs:
                time.sleep(0.5)
            if job.get('status') not in ('error', 'done', 'finished') and job['id'] in api._dl.jobs:
                out['gave_up_waiting'] = True
                api.cancel(job['id'])
                for _ in range(60):
                    if job.get('status') in ('error', 'done', 'finished', 'cancelled') or job['id'] not in api._dl.jobs:
                        break
                    time.sleep(0.5)
            time.sleep(0.5)
            out['seconds'] = round(time.time() - t, 1)
            out['status'], out['error'] = job.get('status'), job.get('error')
            out['found'] = found = job.get('_detect') or {}
            out['requests'] = [h for h in pages.hits[seen:]][:60]
            saved = len(api._lib.entries) > before
            if saved:
                path = api._lib.entries[0]['path']  # the newest is first
                info = json.loads(core.run([core.tool('ffprobe'), '-v', 'error', '-show_entries',
                                            'format=duration:stream=codec_type,codec_name,height:stream_disposition=attached_pic',
                                            '-of', 'json', path], 60).stdout)
                video = next(x for x in info['streams'] if x['codec_type'] == 'video' and not (x.get('disposition') or {}).get('attached_pic'))
                out['saved'] = {'file': os.path.basename(path), 'seconds': round(float(info['format']['duration']), 2),
                                'height': video.get('height'), 'sound': any(x['codec_type'] == 'audio' for x in info['streams']),
                                'subtitles': sum(1 for x in info['streams'] if x['codec_type'] == 'subtitle')}
            if want.get('refused'):
                assert not saved and want['refused'] in (job.get('error') or ''), (want['name'], 'should have been refused', out)
            elif want.get('saved'):
                assert saved, (want['name'], 'nothing was saved', out)
                sv = out['saved']
                assert sv['height'] == want['saved'] and 7 < sv['seconds'] < 9 and sv['sound'], (want['name'], 'the wrong file', out)
            if want.get('found'):
                assert want['found'](found), (want['name'], 'not what should have been detected', out)
            out['ok'] = True

        def run():
            failed = []
            try:
                only = [n for n in (os.environ.get('BASILISK_TEST_PAGES') or '').split(',') if n]
                for want in selftest_pages.expectations():
                    if not only or want['name'] in only:
                        try:
                            one(want)
                        except AssertionError as e:   # carry on: one run should show every page's result
                            failed.append(str(e.args[0][:2]) if e.args else want['name'])
                            report['pages'][want['name']]['ok'] = False
                # the cookie one page needed was passed to the downloader, and is in no log
                got = report['pages'].get('mp4')
                if got:
                    assert any(p == '/f/video' and ok and had for p, ok, had in pages.hits), 'the downloader never sent the cookie'
                    secret = selftest_pages.COOKIE.split('=')[1]
                    for f in applog.log_dir().glob('*.log'):
                        assert secret not in f.read_text('utf-8', 'replace'), f'the cookie is in the log {f.name}'
                    report['cookie_kept_out_of_logs'] = True
                assert not failed, failed
                report['ok'] = True
                finish(0)
            except BaseException as e:  # noqa: BLE001
                import traceback
                report['error'] = traceback.format_exc()[-1500:] or repr(e)
                finish(1)
        webview.start(run, private_mode=False, storage_path=str(folder / 'webview'))
        report.setdefault('error', 'the window closed before the test finished')
        finish(2)
    except BaseException as e:  # noqa: BLE001
        import traceback
        report['error'] = traceback.format_exc()[-4000:] or repr(e)
        finish(1)


def build_number() -> str:
    try:
        return (core.resource_dir() / 'build.txt').read_text(encoding='utf-8').strip()
    except OSError:
        return 'dev'


def remove_installer():
    """Deletes the installer file this copy of the app was installed from (the installer leaves a note of
    where it is). Only a file with the installer's own name is ever touched. The installer is often still
    closing when the app opens, so this keeps trying for two minutes in the background."""
    if os.name != 'nt':
        return
    import winreg
    key = r'Software\Cobra\Basilisk 7'
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key) as k:
            path = winreg.QueryValueEx(k, 'Installer')[0]
    except OSError:
        return

    def work():
        import time
        lg, why = applog.get('app'), ''
        name = os.path.basename(path).lower()
        if name.startswith('basilisk7-setup') and name.endswith('.exe'):
            for _ in range(40):
                try:
                    if os.path.isfile(path):
                        os.remove(path)
                        lg.info('removed the installer this was installed from: %s', path)
                    why = ''
                    break
                except OSError as e:
                    why = str(e)
                    time.sleep(3)
            if why:
                lg.info('could not remove the installer (%s): %s', why, path)
        try:  # the note is used once, whatever happened
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key, 0, winreg.KEY_SET_VALUE) as k:
                winreg.DeleteValue(k, 'Installer')
        except OSError:
            pass
    threading.Thread(target=work, name='remove-installer', daemon=True).start()


_ONE_COPY = None


def already_running() -> bool:
    """True when the app is already open (its window is brought to the front instead). Two copies would
    fight over the same browser data and library."""
    global _ONE_COPY
    if os.name != 'nt':
        return False
    try:
        k = ctypes.WinDLL('kernel32', use_last_error=True)
        k.CreateMutexW.restype = ctypes.c_void_p
        _ONE_COPY = k.CreateMutexW(None, False, 'Local\\Cobra.Basilisk7.one-copy')
        if ctypes.get_last_error() != 183:  # ERROR_ALREADY_EXISTS
            return False
        u = ctypes.windll.user32
        u.FindWindowW.restype = ctypes.c_void_p
        hwnd = u.FindWindowW(None, core.APP)
        if hwnd:
            u.ShowWindow(ctypes.c_void_p(hwnd), 9)  # restore if minimised
            u.SetForegroundWindow(ctypes.c_void_p(hwnd))
        return True
    except Exception:
        return False


def main():
    if '--boost-worker' in sys.argv:  # the FPS Booster's helper process (see boost.py): no window
        import boost
        sys.exit(boost.worker_main(sys.argv[sys.argv.index('--boost-worker') + 1]))
    if '--selftest' in sys.argv:
        i = sys.argv.index('--selftest')
        dl = sys.argv[i + 2] if len(sys.argv) > i + 2 else None
        sys.exit(selftest(sys.argv[i + 1], dl))
    if '--selftest-browser' in sys.argv:
        i = sys.argv.index('--selftest-browser')
        selftest_browser(sys.argv[i + 1], sys.argv[i + 2])
    if already_running():
        sys.exit(0)
    core.migrate_old_name()
    applog.setup(build_number(), background=True)
    lg = applog.get('app')
    remove_installer()
    import webview
    import recorder
    recorder.install()  # browser flags for recording, and no pop-ups from recorded pages
    applog.traced(Api, quiet=('log_js', 'recent_log', 'state', 'usage', 'thumbs'))   # usage is asked every few seconds
    if os.name == 'nt':
        try:  # its own taskbar icon instead of Python's
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID('Cobra.Basilisk7')
        except Exception:
            pass
    api = Api()
    core.Downloader.browser = recorder.BrowserGrabber()
    ui = core.resource_dir() / 'ui' / 'index.html'
    theme = api._lib.settings.get('theme')
    window = webview.create_window(core.APP, str(ui), js_api=api, width=1060, height=740, min_size=(680, 480),
                                   background_color=core.THEME_BACKGROUNDS.get(theme, '#111318'), text_select=False)
    api._window = window
    icon = core.resource_dir() / 'icon.ico'

    def on_shown():
        dark_title_bar(window, api._lib.settings.get('theme') != 'light')
        set_window_icon(window, icon)
    window.events.shown += on_shown

    def on_main_closed():  # a hidden recorder window must not keep the app running
        lg.info('main window closed: exiting')
        import logging
        logging.shutdown()
        os._exit(0)
    window.events.closed += on_main_closed
    lg.info('starting the window')
    webview.start(debug='--debug' in sys.argv, private_mode=False, icon=str(icon) if icon.is_file() else None,
                  storage_path=str(core.data_dir() / 'webview'))


if __name__ == '__main__':
    main()
