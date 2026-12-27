"""FPS Boosters and the AI Upscaler.

RIFE FPS Booster / Fortuna FPS Booster (Anime): turn 24/25/30 fps video into smooth 60 fps by drawing
the in-between frames. AI upscaling: redraws every frame bigger (2xLiveActionV1 or AnimeJaNai HD V3).
Any one booster and the upscaler can run together, in a single pass over the video.

How it works:
  * ffmpeg decodes the video and pipes raw frames straight into memory; the new frames go straight
    back out to a second ffmpeg that encodes them. No picture files are ever written to disk.
  * Repeated frames are spotted and skipped (anime is often drawn "on twos" or "on threes": each
    drawing is held for 2-3 frames), so motion is interpolated between real drawings.
  * Hard scene cuts are spotted too: nothing is ever blended across a cut.
  * Variable-rate video (screen recordings) is snapped to a steady rate first.
  * The heavy lifting runs in a separate helper process (this same program started with
    --boost-worker). If a graphics driver crashes or hangs, only the helper dies: the app carries on
    and the original file is untouched.

RIFE v4.25 runs through ncnn on the graphics card (Vulkan). Fortuna and the upscaler models run in
PyTorch from the GPU pack (see packs.py), each in its own process that this helper feeds frames to. When
boosting and upscaling together, in-between frames are drawn at the original size and then enlarged,
and a drawing that is held for several frames is only enlarged once.
The original file is only replaced after the new one has been checked.
"""
import json
import logging
import os
import re
import shutil
import queue
import struct
import subprocess
import sys
import threading
import time
from fractions import Fraction
from pathlib import Path

import applog
import core

lg = applog.get('boost')

MODEL = 'rife-v4.25'
STANDARD = [Fraction(12), Fraction(15), Fraction(20), Fraction(24000, 1001), Fraction(24), Fraction(25),
            Fraction(30000, 1001), Fraction(30), Fraction(48), Fraction(50), Fraction(60000, 1001), Fraction(60)]
ALREADY_SMOOTH = 50          # at or above this many frames a second there's nothing to add
DECODER_RESTARTS = 20        # how often a crashed decoder is started again before the job gives up
MAX_GAP = 4                  # a drawing held longer than this many frames is a real pause, not animation
DUP_BLOCK = 1.5              # a frame is a repeat if no block of the picture changed by more than this (0-255)
CUT_MEAN, CUT_BLOCKS = 30.0, 0.8


class BoostError(Exception):
    pass


class Unavailable(BoostError):
    """The booster can't run on this PC (no usable graphics card, or its files are missing)."""


# ---------------------------------------------------------------- measuring a file

def video_info(path: str) -> dict:
    r = core.run([core.tool('ffprobe'), '-v', 'error', '-select_streams', 'v', '-show_entries',
                  'stream=index,codec_name,width,height,r_frame_rate,avg_frame_rate,nb_frames,duration,pix_fmt,'
                  'color_space,color_range,color_transfer,color_primaries,sample_aspect_ratio:'
                  'stream_disposition=attached_pic:stream_side_data=rotation:format=duration', '-of', 'json', path], 120)
    try:
        data = json.loads(r.stdout or '{}')
    except ValueError:
        data = {}
    streams = [s for s in data.get('streams') or [] if not (s.get('disposition') or {}).get('attached_pic')]
    if not streams:
        raise BoostError('This file has no video in it.')
    s = streams[0]
    w, h = int(s.get('width') or 0), int(s.get('height') or 0)
    rot = 0
    for sd in s.get('side_data_list') or []:
        try:
            rot = int(float(sd.get('rotation') or 0))
        except (TypeError, ValueError):
            pass
    if abs(rot) % 180 == 90:  # ffmpeg turns sideways phone video upright as it decodes
        w, h = h, w
    try:
        dur = float(s.get('duration') or data.get('format', {}).get('duration') or 0)
    except (TypeError, ValueError):
        dur = 0.0
    return {'width': w, 'height': h, 'fps': _fps(s), 'duration': dur, 'codec': s.get('codec_name') or '',
            'pix_fmt': s.get('pix_fmt') or '', 'matrix': s.get('color_space') or '', 'range': s.get('color_range') or '',
            'transfer': s.get('color_transfer') or '', 'primaries': s.get('color_primaries') or '',
            'sar': s.get('sample_aspect_ratio') or ''}


def _frac(text) -> Fraction | None:
    try:
        f = Fraction(str(text))
        return f if f > 0 else None
    except (ValueError, ZeroDivisionError):
        return None


def _fps(stream) -> Fraction | None:
    """The real frame rate: frames actually shown per second (the average), which is what matters for
    recordings whose nominal rate is meaningless."""
    avg, nominal = _frac(stream.get('avg_frame_rate')), _frac(stream.get('r_frame_rate'))
    if avg and nominal and abs(avg - nominal) / nominal < 0.02:
        return nominal
    return avg or nominal


def snap(fps: Fraction) -> Fraction:
    """The nearest standard rate if it's within 3%, so a recording measured at 23.7 becomes 24."""
    best = min(STANDARD, key=lambda s: abs(s - fps))
    if abs(best - fps) / best <= 0.03:
        return best
    return Fraction(fps).limit_denominator(1001)


def target_for(fps: Fraction) -> Fraction:
    """60, or 59.94 for the 23.976/29.97 family so the result keeps exactly the same length."""
    return Fraction(60000, 1001) if fps.denominator == 1001 else Fraction(60)


def needs_boost(fps) -> bool:
    return bool(fps) and float(fps) < ALREADY_SMOOTH


def fps_text(fps) -> str:
    f = float(fps)
    return f'{f:.0f}' if abs(f - round(f)) < 0.005 else f'{f:.2f}'.rstrip('0').rstrip('.')


# ---------------------------------------------------------------- the engine

def rife_dir() -> Path:
    return core.resource_dir() / 'rife'


def available() -> str | None:
    """None if the booster's files are here, or the reason it can't be used."""
    d = rife_dir()
    if os.environ.get('BASILISK_RIFE_FAKE'):
        return None
    if not (d / 'models' / MODEL / 'flownet.bin').is_file():
        return 'The FPS Booster\'s files are missing from this copy of the app.'
    return None


# the two upscaler models, both 2x: one trained on compressed live-action video, one on HD anime
UPSCALERS = {'live': '2xLiveActionV1', 'anime': 'AnimeJaNai HD V3'}


def size_name(height: int) -> str:
    return '4K' if height == 2160 else f'{height}p'


def upscale_size(w: int, h: int, target: int) -> tuple:
    """How a w x h video gets to `target` lines: (factor 2 or 4, final width, final height). The model
    doubles the picture; when that doesn't reach the target it doubles it again, and anything over is
    scaled back down (which sharpens it further). A very small video stops at 4 times its size."""
    factor = 2 if h * 2 >= target else 4
    oh = min(target, h * factor) // 2 * 2
    ow = round(w * oh / h / 2) * 2
    return factor, ow, oh


def _native(module: str, folder: Path, what: str):
    """Imports one of the compiled ncnn modules, falling back to the bundled Vulkan loader on a PC whose
    graphics driver didn't install one. Returns (module, handles to keep alive)."""
    import importlib
    for d in (folder, rife_dir()):
        if str(d) not in sys.path:
            sys.path.insert(0, str(d))
    handles = []
    if os.name == 'nt':
        handles += [os.add_dll_directory(str(folder)), os.add_dll_directory(str(rife_dir()))]
    try:
        return importlib.import_module(module), handles
    except (ImportError, OSError) as first:
        vk = rife_dir() / 'vk'
        if os.name != 'nt' or not (vk / 'vulkan-1.dll').is_file():
            raise Unavailable(f'{what} couldn\'t start ({first}).') from None
        handles.append(os.add_dll_directory(str(vk)))
        import ctypes
        ctypes.WinDLL(str(vk / 'vulkan-1.dll'))
        try:
            return importlib.import_module(module), handles
        except (ImportError, OSError) as second:
            raise Unavailable(f'{what} couldn\'t start ({second}).') from None


def _pick_gpu(gpus: int, allow_cpu: bool, what: str) -> int:
    forced = os.environ.get('BASILISK_RIFE_GPU')
    if forced not in (None, ''):
        return int(forced)
    if gpus > 0:
        return 0  # ncnn lists dedicated cards before built-in graphics
    if allow_cpu:
        return -1
    raise Unavailable(f'{what} needs a graphics card with Vulkan support, and none was found. '
                      'Updating the graphics driver usually fixes this.')


class FakeEngine:
    """A plain cross-fade. Only for testing the pipeline on machines without the real engine."""
    name = 'test (cross-fade)'

    def __init__(self, w, h):
        import numpy as np
        self.np, self.shape = np, (h, w, 3)
        self.slow = float(os.environ.get('BASILISK_TEST_SLOW_FRAME') or 0)   # (tests: a slow graphics card)

    def frame(self, raw: bytearray):
        return raw

    def interp(self, a, b, t: float) -> bytes:
        np = self.np
        if self.slow:
            time.sleep(self.slow)
        x = np.frombuffer(a, np.uint8).astype(np.float32) * (1 - t) + np.frombuffer(b, np.uint8).astype(np.float32) * t
        return x.astype(np.uint8).tobytes()


class RifeEngine:
    """RIFE through ncnn/Vulkan, using the compiled module from rife-ncnn-vulkan-python (TNTwise's build).
    Only its low-level module is loaded: the package's own Python wrapper needs OpenCV, which isn't."""

    def __init__(self, w, h, allow_cpu=False):
        d = rife_dir()
        wrapped, self._dll_handles = _native('rife_ncnn_vulkan_wrapper', d, 'The FPS Booster')
        self.w, self.h = w, h
        self.wrapped = wrapped
        gpus = int(wrapped.get_gpu_count())
        gpuid = _pick_gpu(gpus, allow_cpu, 'The FPS Booster')
        self.gpuid, self.gpus = gpuid, gpus
        self.name = f'RIFE {MODEL[6:]} on ' + ('the processor' if gpuid < 0 else f'graphics card {gpuid}')
        uhd = w * h > 2560 * 1440
        threads = max(1, (os.cpu_count() or 2) - 1) if gpuid < 0 else 1
        self.rife = wrapped.RifeWrapped(gpuid, False, False, uhd, threads, False, True, 64)
        model_dir = d / 'models' / MODEL
        s = wrapped.StringType()
        if os.name == 'nt':
            s.wstr = wrapped.new_wstr_p()
            wrapped.wstr_p_assign(s.wstr, str(model_dir))
        else:
            s.str = wrapped.new_str_p()
            wrapped.str_p_assign(s.str, str(model_dir))
        self._model_str = s
        rc = self.rife.load(s)
        if rc not in (0, None):
            raise Unavailable(f'The FPS Booster\'s model didn\'t load (code {rc}).')
        self.out = bytearray(w * h * 3)
        self.out_img = wrapped.Image(self.out, w, h, 3)

    def frame(self, raw: bytearray):
        """Wraps a frame for the engine. The bytearray must stay alive as long as the wrapper does."""
        return raw, self.wrapped.Image(raw, self.w, self.h, 3)

    def interp(self, a, b, t: float) -> bytes:
        rc = self.rife.process(a[1], b[1], float(t), self.out_img)
        if rc not in (0, None):
            raise BoostError(f'The graphics card couldn\'t draw a frame (code {rc}). It may be out of memory.')
        return bytes(self.out)


class _PackEngine:
    """A helper script running in the GPU pack's Python (see packs.py). Frames go to it and come back
    over pipes, as raw bytes."""
    title = 'The helper'

    def __init__(self, args: list, tmp: Path, log_name: str):
        self.tmp, self.log_name = tmp, log_name
        self.log = open(tmp / log_name, 'wb')
        env = {**os.environ, 'PYTHONDONTWRITEBYTECODE': '1', 'PYTHONIOENCODING': 'utf-8'}
        self.proc = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log,
                                     creationflags=core.NO_WINDOW, env=env)
        line = self.proc.stdout.readline()
        try:
            hello = json.loads(line.decode('utf-8'))
        except ValueError:
            hello = {'ok': False, 'error': self._last_words() or 'it stopped before it was ready'}
        if not hello.get('ok'):
            self.close()
            raise Unavailable(f'{self.title} couldn\'t start ({hello.get("error")}).')
        self.hello = hello

    def _last_words(self) -> str:
        try:
            self.log.flush()
            lines = (self.tmp / self.log_name).read_text('utf-8', 'replace').strip().splitlines()
            return lines[-1][:300] if lines else ''
        except (OSError, ValueError):
            return ''

    def _died(self) -> BoostError:
        said = self._last_words()
        return BoostError(f'{self.title} stopped unexpectedly' + (f' ({said})' if said else '')
                          + '. The graphics card may be out of memory.')

    def _send(self, *parts):
        try:
            for part in parts:
                self.proc.stdin.write(part)
            self.proc.stdin.flush()
        except OSError:
            raise self._died() from None

    def _answer(self, n: int) -> bytes:
        out = self.proc.stdout
        head = out.read(1)
        if head == b'K':
            data = out.read(n) if n else b''
            if len(data) == n:
                return data
        elif head == b'E':
            size = struct.unpack('<I', out.read(4))[0]
            raise BoostError(f'{self.title} couldn\'t draw a frame: ' + out.read(size).decode('utf-8', 'replace'))
        raise self._died()

    def close(self):
        try:
            self.proc.stdin.write(b'Q')
            self.proc.stdin.flush()
            self.proc.wait(timeout=10)
        except Exception:  # noqa: BLE001
            try:
                self.proc.kill()
            except OSError:
                pass
        self.log.close()


class FortunaEngine(_PackEngine):
    """GMFSS Fortuna (aitools/fortuna_server.py). Everything that depends only on a pair of drawings is
    worked out once, however many in-between frames are then asked for."""
    title = 'The Fortuna FPS Booster'

    def __init__(self, w, h, cfg, tmp: Path):
        f = cfg['fortuna']
        self.size = w * h * 3
        super().__init__([f['python'], '-I', f['script'], f['weights'], str(w), str(h)] + (['cpu'] if f.get('cpu') else []),
                         tmp, 'fortuna.log')
        self.name = f'GMFSS Fortuna on {self.hello.get("device") or "the graphics card"}'
        self.pair = (None, None)

    def frame(self, raw: bytearray):
        return raw

    def interp(self, a, b, t: float) -> bytes:
        if self.pair[0] is not a or self.pair[1] is not b:
            self._send(b'P', a, b)
            self._answer(0)
            self.pair = (a, b)
        self._send(b'T' + struct.pack('<d', float(t)))
        return self._answer(self.size)


def make_engine(kind, w, h, cfg, tmp: Path):
    if kind == 'fortuna' and cfg.get('fortuna'):
        return FortunaEngine(w, h, cfg, tmp)
    if os.environ.get('BASILISK_RIFE_FAKE'):
        return FakeEngine(w, h)
    return RifeEngine(w, h, cfg.get('allow_cpu', False))


class FakeUpscaler:
    """Plain pixel doubling. Only for testing the pipeline on machines without the real engine."""
    name = 'test (pixel doubling)'

    def __init__(self, w, h, factor=2):
        import numpy as np
        self.np, self.shape, self.factor = np, (h, w, 3), factor

    def process(self, raw) -> bytes:
        a = self.np.frombuffer(raw, self.np.uint8).reshape(self.shape)
        return a.repeat(self.factor, axis=0).repeat(self.factor, axis=1).tobytes()


class Upscaler(_PackEngine):
    """The AI upscaler (aitools/upscale_server.py): a 2x model run once (2x) or twice (4x) per frame."""
    title = 'The AI upscaler'

    def __init__(self, kind, w, h, factor, cfg, tmp: Path):
        u = cfg['upscaler']
        self.size = w * h * 3 * factor * factor
        super().__init__([u['python'], '-I', u['script'], u['model'], str(w), str(h), '2' if factor == 4 else '1']
                         + (['cpu'] if u.get('cpu') else []), tmp, 'upscaler.log')
        self.name = f'{UPSCALERS[kind]} on {self.hello.get("device") or "the graphics card"}'

    def process(self, raw) -> bytes:
        self._send(b'U', raw)
        return self._answer(self.size)


def make_upscaler(kind, w, h, factor, cfg, tmp: Path):
    if os.environ.get('BASILISK_RIFE_FAKE'):
        return FakeUpscaler(w, h, factor)
    return Upscaler(kind, w, h, factor, cfg, tmp)


# ---------------------------------------------------------------- the helper process

class _Diff:
    """Cheap frame comparison on a thinned-out copy of the picture."""

    def __init__(self, w, h):
        import numpy as np
        self.np = np
        self.shape = (h, w, 3)
        step = max(1, w // 480)
        self.step = step
        sh, sw = len(range(0, h, step)), len(range(0, w, step))
        self.block = 16 if min(sh, sw) >= 32 else max(1, min(sh, sw) // 2)
        self.bh, self.bw = sh // self.block, sw // self.block

    def small(self, raw):
        np = self.np
        a = np.frombuffer(raw, np.uint8).reshape(self.shape)[::self.step, ::self.step]
        b = self.block
        return a[:self.bh * b, :self.bw * b].astype(np.int16)

    def compare(self, s0, s1):
        """(largest change in any block, average change, share of blocks that changed a lot)."""
        np = self.np
        d = np.abs(s1 - s0)
        b = self.block
        blocks = d.reshape(self.bh, b, self.bw, b, 3).mean(axis=(1, 3, 4))
        return float(blocks.max()), float(d.mean()), float((blocks > 12).mean())


KNOWN_MATRIX = ('bt709', 'fcc', 'bt470bg', 'smpte170m', 'smpte240m', 'ycgco', 'bt2020nc', 'bt2020c')
KNOWN_PRIMARIES = ('bt709', 'bt470m', 'bt470bg', 'smpte170m', 'smpte240m', 'film', 'bt2020', 'smpte428',
                   'smpte431', 'smpte432', 'jedec-p22')
KNOWN_TRANSFERS = ('bt709', 'bt470m', 'bt470bg', 'smpte170m', 'smpte240m', 'linear', 'iec61966-2-4', 'bt1361e',
                   'iec61966-2-1', 'bt2020-10', 'bt2020-12', 'smpte2084', 'smpte428', 'arib-std-b67')
HDR_TRANSFERS = ('smpte2084', 'arib-std-b67')     # HDR10 / HLG


def deep_source(pix_fmt: str) -> bool:
    """True for a video stored with more than 8 bits a colour (10-bit, 12-bit...)."""
    return bool(re.search(r'p0?1[0-6](le|be)?$', pix_fmt or ''))


def _hdr_meta(src: str) -> str:
    """The HDR10 mastering display and light level of a video, as the HEVC encoder takes them ('' if none).
    They travel with the frames, not the stream, so the first frame is read."""
    r = core.run([core.tool('ffprobe'), '-v', 'error', '-select_streams', 'v:0', '-read_intervals', '%+#1',
                  '-show_frames', '-of', 'json', src], 60)
    try:
        frames = json.loads(r.stdout or '{}').get('frames') or []
    except ValueError:
        return ''
    out = []
    for sd in (frames[0].get('side_data_list') or []) if frames else []:
        kind = sd.get('side_data_type') or ''
        try:
            if kind == 'Mastering display metadata' and sd.get('red_x'):
                c = lambda k: round(Fraction(sd[k]) * 50000)            # noqa: E731 (units of 0.00002)
                lum = lambda k: round(Fraction(sd[k]) * 10000)          # noqa: E731 (units of 0.0001 cd/m2)
                out.append(f'master-display=G({c("green_x")},{c("green_y")})B({c("blue_x")},{c("blue_y")})'
                           f'R({c("red_x")},{c("red_y")})WP({c("white_point_x")},{c("white_point_y")})'
                           f'L({lum("max_luminance")},{lum("min_luminance")})')
            elif kind == 'Content light level metadata':
                out.append(f'max-cll={int(sd.get("max_content") or 0)},{int(sd.get("max_average") or 0)}')
        except (KeyError, ValueError, ZeroDivisionError, TypeError):
            continue
    return ':'.join(out)


def _matrix(info) -> str:
    m = info.get('matrix') or ''
    if m in ('bt709', 'smpte170m', 'bt470bg', 'bt2020nc', 'smpte240m', 'fcc'):
        return m
    return 'bt709' if (info.get('height') or 0) >= 720 or (info.get('width') or 0) >= 1280 else 'smpte170m'


def worker_main(cfg_path: str) -> int:
    """Entry point of the helper process: `Basilisk 7.exe --boost-worker cfg.json`."""
    cfg = json.loads(Path(cfg_path).read_text('utf-8'))
    result = Path(cfg['result'])
    applog.setup(cfg.get('build') or 'worker', worker=True)
    if cfg.get('app_pid'):
        _watch_app(int(cfg['app_pid']), Path(cfg['tmp']))
    try:
        stats = _work(cfg)
        result.write_text(json.dumps({'ok': True, **stats}), 'utf-8')
        return 0
    except Unavailable as e:
        lg.warning('booster unavailable: %s', e)
        result.write_text(json.dumps({'ok': False, 'unavailable': True, 'error': str(e)}), 'utf-8')
        return 3
    except Exception as e:
        lg.exception('booster failed')
        result.write_text(json.dumps({'ok': False, 'error': str(e) or type(e).__name__}), 'utf-8')
        return 1
    finally:
        # Its programs were stopped above: the list of them goes, so the app never stops a later program
        # that happens to be given the same number. It stays only if this helper itself is killed.
        try:
            (Path(cfg['tmp']) / 'children.json').unlink(missing_ok=True)
        except OSError:
            pass


_ORPHANED = threading.Event()     # the app closed: what's saved stays, so the next start can carry on


def _app_gone(pid: int) -> bool:
    """Waits until the app's process ends (Windows), or says whether it has (elsewhere)."""
    if os.name == 'nt':
        import ctypes
        k = ctypes.WinDLL('kernel32', use_last_error=True)
        k.OpenProcess.restype = ctypes.c_void_p
        h = k.OpenProcess(0x00100000, False, pid)     # SYNCHRONIZE: enough to wait on it
        if not h:
            return True
        k.WaitForSingleObject(ctypes.c_void_p(h), 0xFFFFFFFF)
        k.CloseHandle(ctypes.c_void_p(h))
        return True
    try:
        os.kill(pid, 0)
        return os.getppid() != pid       # (a child whose parent died is handed to another process)
    except OSError:
        return True


def _watch_app(pid: int, tmp: Path):
    """The helper is a separate program, so closing the app (or the app crashing) wouldn't stop it: it
    would keep the graphics card busy with nobody to hand the result to. When the app is gone, this stops
    the helper's own programs and the helper itself. The pieces already saved stay for the next start."""
    def watch():
        while not _app_gone(pid):
            time.sleep(1)
        _ORPHANED.set()
        lg.warning('the app closed while this was running: stopping, keeping the pieces saved so far')
        _kill_children(tmp)
        logging.shutdown()
        os._exit(5)
    threading.Thread(target=watch, daemon=True, name='app-watch').start()


def _work(cfg) -> dict:
    src, dst = cfg['src'], cfg['dst']
    w, h = cfg['width'], cfg['height']
    fin, fout = Fraction(cfg['fps_in']), Fraction(cfg['fps_out'])
    interp, up = cfg.get('interp', 'rife'), cfg.get('upscale')
    if not interp:
        fout = fin
    step = fin / fout                       # source frames per output frame
    # A 10-bit (or HDR) video keeps its depth: frames are read at 16 bits a colour, the engines get an
    # 8-bit copy (that's what they draw with), and what they draw gets the fine steps of the nearest real
    # frame back, so smooth skies and shadows don't turn into bands. The upscalers work in 8 bits only.
    deep = bool(cfg.get('deep')) and not up
    ten = bool(cfg.get('deep')) or cfg.get('transfer') in HDR_TRANSFERS
    hevc = ten and (cfg.get('transfer') in HDR_TRANSFERS or cfg.get('codec') == 'hevc')
    size8 = w * h * 3
    size = size8 * 2 if deep else size8
    factor = int(cfg.get('factor') or 2)
    bw, bh = (w * factor, h * factor) if up else (w, h)      # what the upscaler hands over
    ow, oh = (cfg['out_width'], cfg['out_height']) if up else (w, h)
    est_in = max(1, round(cfg['duration'] * float(fin)))
    est_out = max(1, round(est_in / step))
    progress = Path(cfg['progress'])
    ff = core.tool('ffmpeg')
    matrix, rng = cfg['matrix'], cfg['range']
    # the scale filter's own names for these (some ffmpeg builds take only these: 'bt2020nc' stops them)
    sws_matrix = {'bt2020nc': 'bt2020', 'bt2020c': 'bt2020', 'bt470bg': 'bt470'}.get(matrix, matrix)
    sws = 'flags=bicubic+accurate_rnd+full_chroma_int+full_chroma_inp'
    tmp = Path(cfg['tmp'])
    # The picture is saved in short pieces (beside the result, so they're on the same drive), each by its
    # own run of the encoder. If the encoder dies part-way, only the piece it was on is saved again.
    parts_dir = parts_folder(dst)

    engine = make_engine(interp, w, h, cfg, tmp) if interp else None
    upscaler = make_upscaler(up, w, h, factor, cfg, tmp) if up else None
    names = ' + '.join(x.name for x in (engine, upscaler) if x)
    lg.info('working on %s: %dx%d -> %dx%d, %s -> %s fps with %s', src, w, h, ow, oh, fps_text(fin), fps_text(fout), names)
    diff = _Diff(w, h)

    vf_dec = (f'fps=fps={fin.numerator}/{fin.denominator}:start_time=0,crop={w}:{h}:0:0,'
              f'scale=in_color_matrix={sws_matrix}:in_range={rng}:{sws},format={"rgb48le" if deep else "rgb24"}')

    def dec_cmd_at(first: int, careful: bool) -> list:
        """The decoder, starting at source frame `first`. After a crash it seeks there and decodes on one
        thread, which is slower but far more forgiving of damaged pictures."""
        seek = ['-ss', f'{float(Fraction(first) / fin):.6f}'] if first else []
        more = ['-threads', '1', '-err_detect', 'ignore_err'] if careful else []
        return [ff, '-v', 'error', '-nostdin', *more, *seek, '-i', src, '-map', '0:v:0', '-an', '-sn',
                '-vf', vf_dec, '-f', 'rawvideo', 'pipe:1']
    dec_cmd = dec_cmd_at(0, False)
    colour = ['-colorspace', matrix, '-color_range', rng]
    if cfg.get('primaries'):
        colour += ['-color_primaries', cfg['primaries']]
    if cfg.get('transfer'):
        colour += ['-color_trc', cfg['transfer']]
    fit = f'scale={ow}:{oh}:flags=lanczos+accurate_rnd,' if (bw, bh) != (ow, oh) else ''
    vf = f'{fit}scale=out_color_matrix={sws_matrix}:out_range={rng}:{sws},format={"yuv420p10le" if ten else "yuv420p"}'
    # ffmpeg 7.1 and later take a video's colour tags from its frames rather than from -color_trc and the like,
    # so they're set on the frames too (only names ffmpeg knows: an odd one would stop the whole boost)
    tags = [f'colorspace={matrix}' if matrix in KNOWN_MATRIX else '', f'range={rng}']
    if cfg.get('primaries') in KNOWN_PRIMARIES:
        tags.append(f'color_primaries={cfg["primaries"]}')
    if cfg.get('transfer') in KNOWN_TRANSFERS:
        tags.append(f'color_trc={cfg["transfer"]}')
    vf += ',setparams=' + ':'.join(t for t in tags if t)
    if cfg.get('sar'):
        vf += f',setsar={cfg["sar"].replace(":", "/")}'
    if hevc:   # HDR (and HEVC 10-bit) is saved as HEVC, which is what plays HDR on TVs, PCs and phones
        x265 = 'log-level=error:info=0'
        if cfg.get('transfer') == 'smpte2084':
            x265 += ':hdr10=1:repeat-headers=1' + (':' + cfg['hdr_meta'] if cfg.get('hdr_meta') else '')
        codec = ['-c:v', 'libx265', '-preset', cfg.get('preset', 'fast'), '-crf', str(cfg.get('crf', 16) + 2),
                 '-x265-params', x265]
    else:      # (x264 writes its own name and settings into the video; the filter takes that out)
        codec = ['-c:v', 'libx264', '-preset', cfg.get('preset', 'fast'), '-crf', str(cfg.get('crf', 16)),
                 '-bsf:v', 'filter_units=remove_types=6']
    enc_cmd = [ff, '-v', 'error', '-nostdin', '-y', '-f', 'rawvideo', '-pix_fmt', 'rgb48le' if deep else 'rgb24',
               '-s', f'{bw}x{bh}', '-framerate', f'{fout.numerator}/{fout.denominator}', '-i', 'pipe:0', '-an',
               '-vf', vf, *codec, *colour, '-fflags', '+bitexact']
    # the pieces are joined with the original's sound, subtitles and tags in a last, quick step
    parts_list = tmp / 'parts.txt'
    mux_cmd = [ff, '-v', 'error', '-nostdin', '-y', '-f', 'concat', '-safe', '0', '-i', str(parts_list), '-i', src,
               '-map', '0:v:0', '-map', '1:a?', '-map', '1:s?',
               *(['-map', '1:t?'] if Path(dst).suffix.lower() == '.mkv' else []),   # fonts the subtitles use
               *(['-tag:v', 'hvc1'] if hevc and Path(dst).suffix.lower() in ('.mp4', '.m4v', '.mov') else []),
               '-c', 'copy', '-map_metadata', '1', '-fflags', '+bitexact', dst]
    lg.debug('decode: %s', ' '.join(dec_cmd))
    lg.debug('encode: %s', ' '.join(enc_cmd))
    dec_err = open(tmp / 'decode.log', 'wb')

    def start_decoder(cmd):
        pipe = _big_pipe(size + (1 << 20))
        if not pipe:
            return subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=dec_err, stdin=subprocess.DEVNULL,
                                    bufsize=0, creationflags=core.NO_WINDOW)
        out, w = pipe
        try:
            proc = subprocess.Popen(cmd, stdout=w, stderr=dec_err, stdin=subprocess.DEVNULL,
                                    creationflags=core.NO_WINDOW)
        except BaseException:
            out.close()
            raise
        finally:
            os.close(w)                 # only ffmpeg writes; the end of the video then reads as the end
        proc.stdout = out
        return proc
    dec = start_decoder(dec_cmd)
    dec_box = [dec]                     # the decoder running now: it's started again if it crashes
    others = [dec.pid] + [x.proc.pid for x in (engine, upscaler) if isinstance(x, _PackEngine)]

    enc_now = [0]

    def children(enc_pid=None):  # so the app can stop these if this helper is ever killed outright
        if enc_pid is not None:
            enc_now[0] = enc_pid
        try:
            (tmp / 'children.json').write_text(json.dumps(others + [enc_now[0]]), 'utf-8')
        except OSError:
            pass
    saver = _Saver(enc_cmd, parts_dir, bw * bh * 3 * (2 if deep else 1), tmp, children)
    # What the pieces depend on. When another engine takes over (Fortuna ran out of graphics memory, say),
    # pieces saved with the same answers are kept and the new engine carries on after them.
    try:
        sst = Path(src).stat()
        made_from = {'src': str(src), 'size': sst.st_size, 'mtime': sst.st_mtime_ns}
    except OSError:
        made_from = {'src': str(src)}
    made_from.update(dst=str(dst), enc=enc_cmd, per_piece=saver.per_piece, fps_out=str(fout))
    skip = saver.carry_on(made_from) if cfg.get('resume') else 0
    if not skip:
        shutil.rmtree(parts_dir, ignore_errors=True)
        parts_dir.mkdir(parents=True, exist_ok=True)
    saver.made_from = made_from
    if skip:
        lg.info('carrying on after %d frames (%d pieces) already saved', skip, len(saver.parts))
    frames_in: queue.Queue = queue.Queue(maxsize=6)
    frames_out: queue.Queue = queue.Queue(maxsize=8)
    failure: list[BaseException] = []

    # Test hook: stop the decoder outright after these many frames, as a crash would.
    kill_at = sorted(int(x) for x in os.environ.get('BASILISK_TEST_KILL_DECODER', '').split(',') if x.strip())
    dec_st = {'restarts': 0, 'patched': 0, 'crashes': []}
    clock = {'decode_wait': 0.0, 'compare': 0.0, 'interp': 0.0, 'enlarge': 0.0, 'encode_wait': 0.0,
             'decoder_read': 0.0}

    def reader():
        """Reads frames, one after another. If ffmpeg crashes part-way (damaged video can do that), it's
        started again just past the last good frame instead of throwing away the work so far. If it
        crashes again at the same place, the damaged second is bridged by holding the last good frame."""
        k, last, stuck_at = 0, None, -1
        try:
            while True:
                proc = dec_box[0]
                got_any = faked = False
                while True:
                    if kill_at and k >= kill_at[0]:
                        # test hook, at most once per decoder: a crash at exactly this frame, whatever the timing
                        # (frames still in the pipe are dropped; a decoder that already ended counts as crashed)
                        kill_at.pop(0)
                        if proc.poll() is None:
                            proc.kill()
                        proc.wait()
                        faked = True
                        break
                    buf = bytearray(size)
                    view, got = memoryview(buf), 0
                    t0 = time.monotonic()
                    while got < size:
                        n = proc.stdout.readinto(view[got:])
                        if not n:
                            break
                        got += n
                    clock['decoder_read'] += time.monotonic() - t0
                    if got < size:
                        break
                    frames_in.put(buf)
                    last, k, got_any = buf, k + 1, True
                rc = proc.wait() or (-9 if faked else 0)
                proc.stdout.close()
                if rc == 0:
                    break                                   # the end of the video
                if k == 0 or dec_st['restarts'] >= DECODER_RESTARTS:
                    _why_ffmpeg_died(proc, tmp)
                    raise BoostError(f'ffmpeg stopped while reading the video ({exit_text(rc)})')
                dec_st['crashes'].append({'frame': k, 'code': exit_text(rc)})
                if not got_any and stuck_at == k:
                    # it crashed at the same frame again: hold the last good one for a second and go on past
                    gap = max(1, round(float(fin)))
                    if k + gap >= est_in:
                        # the damage runs to the end: bridging would carry on past it and make the new video
                        # longer than the original, so give up here instead
                        _why_ffmpeg_died(proc, tmp)
                        raise BoostError(f'ffmpeg stopped while reading the video ({exit_text(rc)})')
                    for _ in range(gap):
                        frames_in.put(last)
                    k += gap
                    dec_st['patched'] += gap
                stuck_at = k
                dec_st['restarts'] += 1
                lg.warning('the decoder stopped at frame %d (%s); starting it again from there', k, exit_text(rc))
                dec_box[0] = start_decoder(dec_cmd_at(k, True))
                others[0] = dec_box[0].pid
                children()
        except BaseException as e:  # noqa: BLE001 - reported on the main thread
            failure.append(e)
        finally:
            dec_st['frames'] = k
            frames_in.put(None)

    def writer():
        try:
            while True:
                item = frames_out.get()
                if item is None:
                    saver.finish()
                    break
                saver.write(item)
        except BaseException as e:  # noqa: BLE001
            failure.append(e)
            while frames_out.get() is not None:  # keep draining so the main thread never blocks
                pass

    threads = [threading.Thread(target=reader, daemon=True), threading.Thread(target=writer, daemon=True)]
    for t in threads:
        t.start()

    st = {'written': 0, 'read': 0, 'drawn': 0, 'repeats': 0, 'cuts': 0, 'held': 0, 'enlarged': 0, 'reused': skip}
    kept = [None, None]                     # the last original frame that was enlarged, and its big version
    started = last_report = time.monotonic()

    def report(force=False):
        nonlocal last_report
        now = time.monotonic()
        if not force and now - last_report < 0.25:
            return
        last_report = now
        rate = (st['written'] - skip) / max(0.001, now - started)
        doc = {**st, 'total': max(est_out, st['written']), 'rate': round(rate, 1), 'engine': names}
        try:
            t = progress.with_suffix('.new')
            t.write_text(json.dumps(doc), 'utf-8')
            os.replace(t, progress)
        except OSError:
            pass  # the app is reading it this instant: the next update will land

    def emit(data, original=False):
        if failure:
            raise failure[0]                    # the reader already put ffmpeg's own words in it
        if st['written'] < skip:                # already saved by the engine that went first
            st['written'] += 1
            report()
            return
        if upscaler:
            if original and kept[0] is data:
                data = kept[1]                  # the same drawing again: it's already been enlarged
            else:
                t0 = time.monotonic()
                big = upscaler.process(data)
                clock['enlarge'] += time.monotonic() - t0
                st['enlarged'] += 1
                if original:
                    kept[0], kept[1] = data, big
                data = big
        t0 = time.monotonic()
        frames_out.put(data)                    # waits here only when the encoder can't keep up
        clock['encode_wait'] += time.monotonic() - t0
        st['written'] += 1
        report()

    try:
        first = frames_in.get()
        if first is None:
            raise BoostError('The video couldn\'t be read.')
        wrap = engine.frame if engine else (lambda r: r)
        if deep:
            import numpy as np

            def split(raw16):
                """A 16-bit frame as (its 8-bit copy, the fine steps the copy lost)."""
                x = np.frombuffer(raw16, '<u2')
                x8 = (x >> 8).astype(np.uint8)
                return bytearray(x8.tobytes()), (x.astype(np.int32) - x8.astype(np.int32) * 257).astype(np.int16)

            def deepen(made8, fine):
                x = np.frombuffer(made8, np.uint8).astype(np.int32) * 257 + fine
                return np.clip(x, 0, 65535).astype('<u2').tobytes()
            first8, a_fine = split(first)
        else:
            first8, a_fine = first, None
        a, a_small, t_a = wrap(first8), diff.small(first8), 0
        a_raw = first
        st['read'] = 1
        j = 0                                   # next output frame; it shows source time j * step
        i = 0
        while True:
            t0 = time.monotonic()
            raw = frames_in.get()               # waits here only when the decoder can't keep up
            clock['decode_wait'] += time.monotonic() - t0
            if raw is None:
                break
            i += 1
            st['read'] += 1
            t0 = time.monotonic()
            raw8, fine = split(raw) if deep else (raw, None)
            small = diff.small(raw8)
            biggest, mean, share = diff.compare(a_small, small)
            clock['compare'] += time.monotonic() - t0
            if biggest < DUP_BLOCK:
                st['repeats'] += 1
                st['due'] = int(i / step)        # a long still picture is progress too: the bar and the watchdog see it
                report()
                continue                         # the same drawing again: wait for the next real one
            cut = mean > CUT_MEAN and share > CUT_BLOCKS
            if cut:
                st['cuts'] += 1
            b = wrap(raw8)
            # A drawing held for a long time is a pause: hold it, then move only across the last frame.
            start = t_a if i - t_a <= MAX_GAP else i - 1
            span = i - start
            while j * step < i:
                T = j * step
                if j < skip:
                    emit(None)
                elif cut or T <= start or engine is None:
                    emit(a_raw, True)
                    if T > t_a:
                        st['held'] += 1
                else:
                    t0 = time.monotonic()
                    tt = float((T - start) / span)
                    made = engine.interp(a, b, tt)
                    if deep:      # the fine steps of the nearer real frame
                        made = deepen(made, a_fine if tt < 0.5 else fine)
                    clock['interp'] += time.monotonic() - t0
                    emit(made)
                    st['drawn'] += 1
                j += 1
            a, a_small, t_a, a_raw, a_fine = b, small, i, raw, fine
        if failure:
            raise failure[0]
        total_in = i + 1
        while j * step < total_in:              # the last drawing stays up to the end
            emit(a_raw, True)
            j += 1
    except BaseException:
        saver.abandon()
        try:
            dec_box[0].kill()
        except OSError:
            pass
        frames_out.put(None)
        try:                                         # whatever ffmpeg said goes into the app's log
            said = (tmp / 'decode.log').read_text('utf-8', 'replace').strip()
            if said:
                lg.error('decode.log: %s', said[-1500:])
        except OSError:
            pass
        threads[1].join(timeout=30)
        if not cfg.get('keep_parts') and not _ORPHANED.is_set():
            shutil.rmtree(parts_dir, ignore_errors=True)
        raise
    finally:
        report(force=True)
        for x in (engine, upscaler):
            if isinstance(x, _PackEngine):
                x.close()

    frames_out.put(None)
    threads[1].join()
    threads[0].join()
    dec_err.close()
    try:
        if failure:
            raise failure[0]
        parts_list.write_text(''.join("file '" + str(part).replace('\\', '/').replace("'", "'\\''") + "'\n" for part in saver.parts), 'utf-8')
        # The join can take minutes on a long video or a slow drive and writes no frames: say so, and keep
        # saying it, so the app's watchdog doesn't take the quiet for a hung graphics card.
        joined = threading.Event()

        def beat():
            n = 0
            while True:
                st['stage'], st['beat'] = 'joining', n
                report(force=True)
                n += 1
                if joined.wait(5):
                    return
        beater = threading.Thread(target=beat, daemon=True)
        beater.start()
        try:
            r = core.run(mux_cmd, 3600)
        finally:
            joined.set()
            beater.join()
        if r.returncode != 0:
            raise BoostError(f'ffmpeg couldn\'t join the new picture with the sound: {(r.stderr or "").strip()[-400:] or "no details"}')
    finally:
        shutil.rmtree(parts_dir, ignore_errors=True)
    took = time.monotonic() - started
    for k in ('stage', 'beat', 'due'):
        st.pop(k, None)
    stats = {**st, 'frames_in': total_in, 'frames_out': st['written'], 'seconds': round(took, 1),
             'engine': names, 'fps_in': str(fin), 'fps_out': str(fout), 'width': ow, 'height': oh,
             'pieces': len(saver.parts), 'encoder_restarts': saver.restarts,
             'bits': 10 if ten else 8, 'hdr': cfg.get('transfer') in HDR_TRANSFERS, 'codec': 'hevc' if hevc else 'h264',
             'encoder_on_efficiency_cores': saver.pinned,
             'decoder_restarts': dec_st['restarts'], 'frames_bridged': dec_st['patched'],
             'decoder_crashes': dec_st['crashes'][:DECODER_RESTARTS],
             'time': {k: round(v, 1) for k, v in clock.items()}}
    lg.info('done in %.1fs: %s', took, stats)
    lg.info('where the time went: %s', time_text(clock, took))
    if dec_st['restarts']:
        lg.warning('the decoder crashed %d time(s) on damaged video and was started again; %d frame(s) were held '
                   'over damaged parts', dec_st['restarts'], dec_st['patched'])
    return stats


def time_text(clock: dict, took: float) -> str:
    """Where a boost spent its time, for the log. The main loop either waits for the decoder, compares
    frames, draws new ones, enlarges them or waits for the encoder; whatever is left is Python overhead."""
    took = max(took, 0.001)
    parts = [f"{name.replace('_', ' ')} {clock[name]:.1f}s ({100 * clock[name] / took:.0f}%)"
             for name in ('interp', 'enlarge', 'decode_wait', 'encode_wait', 'compare') if clock.get(name)]
    busy = sum(clock.get(n, 0) for n in ('interp', 'enlarge', 'decode_wait', 'encode_wait', 'compare'))
    parts.append(f'other {max(0.0, took - busy):.1f}s')
    parts.append(f"(decoder thread reading {clock.get('decoder_read', 0):.1f}s)")
    return ', '.join(parts)


def _big_pipe(nbytes: int):
    """A pipe for the decoder's frames that holds at least a whole frame, as (reading file, writing fd),
    or None to use an ordinary one. An ordinary Windows pipe holds about 4 KB, so a 1080p frame takes
    some 1,500 reads, and each read needs Python's lock back. The RIFE module keeps that lock for the
    whole of each GPU call, so the frame reader got a turn only between calls and the GPU sat waiting
    for pictures. With a big pipe, a frame arrives in a few reads."""
    try:
        if os.name == 'nt':
            import _winapi
            import msvcrt
            r, w = _winapi.CreatePipe(None, nbytes)
            return (os.fdopen(msvcrt.open_osfhandle(r, os.O_RDONLY), 'rb', buffering=0),
                    msvcrt.open_osfhandle(w, 0))
        r, w = os.pipe()
        try:
            import fcntl
            limit = int(Path('/proc/sys/fs/pipe-max-size').read_text())
            fcntl.fcntl(w, getattr(fcntl, 'F_SETPIPE_SZ', 1031), min(nbytes, limit))
        except (OSError, ValueError, ImportError):
            pass                        # an ordinary pipe still works, just with more reads
        return os.fdopen(r, 'rb', buffering=0), w
    except Exception as e:  # noqa: BLE001 - never worth failing a boost over
        lg.warning('could not make a large pipe for the decoder (%s); using an ordinary one', e)
        return None


def _why_ffmpeg_died(dec, tmp: Path):
    """When a pipe breaks, ffmpeg's own last words say why far better than "broken pipe"."""
    time.sleep(0.3)
    if dec.poll() not in (None, 0):
        try:
            tail = (tmp / 'decode.log').read_text('utf-8', 'replace')[-600:].strip()
        except OSError:
            tail = ''
        raise BoostError(f'ffmpeg stopped while reading the video ({exit_text(dec.poll())}): {tail or "it said nothing"}')


def exit_text(code) -> str:
    """A program's exit code the way Windows names crashes (0xC0000005 is an access violation)."""
    if code is None:
        return 'still running'
    return f'exit code 0x{code & 0xFFFFFFFF:08X}' if code < 0 or code > 255 else f'exit code {code}'


def crashed(code) -> bool:
    """True for an exit that's a crash (Windows: an exception code such as 0xC0000005; elsewhere a signal
    other than a plain kill), not an error the program reported itself or a stop from outside."""
    if code is None:
        return False
    if os.name == 'nt':
        return (code & 0xFFFFFFFF) >= 0xC0000000
    return code < 0 and -code not in (9, 15)


CALM_MARK = 'encoder-efficiency-cores'
CALM_DAYS = 30


def parts_folder(dst) -> Path:
    return Path(dst).with_name(Path(dst).stem + '.b7-parts')


def drop_parts(dst):
    shutil.rmtree(parts_folder(dst), ignore_errors=True)


class _Saver:
    """Saves the finished frames as a run of short video pieces, each written by its own encoder process.

    The frames of the piece being written are kept in memory until that piece is safely on disk. If the
    encoder dies (it crashed, or something on the PC stopped it), a new one is started and the piece is
    written again, so a long job loses seconds instead of everything. What the encoder said and how it
    ended go into the log every time."""
    TRIES = 4
    MEMORY = 1_200_000_000           # at most this much video is held for a piece

    def __init__(self, cmd: list, folder: Path, frame_bytes: int, tmp: Path, on_start=None):
        self.cmd, self.folder, self.tmp, self.on_start = cmd, folder, tmp, on_start
        self.per_piece = max(24, min(600, self.MEMORY // max(1, frame_bytes)))
        self.per_piece = int(os.environ.get('BASILISK_TEST_PIECE') or self.per_piece)        # (tests: short pieces)
        self.frames, self.parts, self.restarts = [], [], 0
        self.proc, self.broken, self.stopped = None, False, False
        self.kill_at = int(os.environ.get('BASILISK_TEST_KILL_ENCODER') or -1)   # (tests: kill the encoder once, in this piece)
        # Some processors with two kinds of cores crash programs on their fast cores. After the encoder has
        # crashed once, it is kept on the efficiency cores for the rest of the video.
        self.calm, self.pinned = 0, False
        try:  # it crashed on this PC recently: start on the efficiency cores straight away
            mark = core.data_dir() / CALM_MARK
            if mark.is_file():
                said = mark.read_text('utf-8', 'replace')
                bios = core.firmware_id()
                if time.time() - mark.stat().st_mtime > CALM_DAYS * 86400:
                    mark.unlink()     # a driver or firmware update may have fixed it: the fast cores get another try
                elif bios and f'bios: {bios}\n' not in said:
                    mark.unlink()     # the crash was under another BIOS (or an older note): the fast cores get another try
                    lg.info('the BIOS changed since the encoder crashed: trying the fast cores again')
                else:
                    self.calm = core.efficiency_cores()
        except OSError:
            pass

    NOTE = 'saved.json'

    def carry_on(self, made_from: dict) -> int:
        """Takes over the pieces an earlier run saved, if they were made from the same video with the same
        settings. Returns how many frames they hold (0: start from the beginning)."""
        try:
            note = json.loads((self.folder / self.NOTE).read_text('utf-8'))
            n = int(note['pieces'])
            parts = [self.folder / f'{k:06d}.mp4' for k in range(n)]
            if note.get('made_from') != made_from or n <= 0 or not all(x.is_file() and x.stat().st_size for x in parts):
                return 0
        except (OSError, ValueError, KeyError, TypeError):
            return 0
        for extra in self.folder.glob('*.mp4'):       # a piece that was being written when the first engine stopped
            if extra not in parts:
                extra.unlink(missing_ok=True)
        self.parts = parts
        return n * self.per_piece

    def _noted(self):
        """Notes how many pieces are safely on disk, so another engine can carry on after them."""
        try:
            t = self.folder / (self.NOTE + '.new')
            t.write_text(json.dumps({'pieces': len(self.parts), 'made_from': getattr(self, 'made_from', None)}), 'utf-8')
            os.replace(t, self.folder / self.NOTE)
        except OSError:
            pass

    def _start(self):
        self.log = open(self.tmp / 'encode.log', 'wb')
        self.path = self.folder / f'{len(self.parts):06d}.mp4'    # (MP4 keeps exact frame times; MKV rounds them, which adds up)
        self.proc = subprocess.Popen(self.cmd + [str(self.path)], stdin=subprocess.PIPE, stderr=self.log,
                                     stdout=subprocess.DEVNULL, bufsize=0, creationflags=core.NO_WINDOW)
        self.broken = False
        if self.calm and core.pin(self.proc, self.calm):
            self.pinned = True
        if self.on_start:
            self.on_start(self.proc.pid)

    def _send(self, frame):
        if self.broken:
            return
        try:
            self.proc.stdin.write(frame)
        except OSError:
            self.broken = True            # the encoder is gone: this piece is written again when it's complete

    def _end(self) -> bool:
        """Closes the encoder off. True if the piece is safely on disk."""
        try:
            self.proc.stdin.close()
        except OSError:
            pass
        code = self.proc.wait()
        self.log.close()
        if code == 0 and not self.broken:
            return True
        try:
            said = (self.tmp / 'encode.log').read_text('utf-8', 'replace').strip()[-800:]
        except OSError:
            said = ''
        self.last = f'{exit_text(code)}: {said or "it said nothing"}'
        lg.warning('the encoder stopped while saving piece %d (%s)', len(self.parts), self.last)
        if self.stopped or not crashed(code):
            return False      # stopped on purpose, or an ordinary error (a full disk, say): not the cores' fault
        if not self.calm:
            self.calm = core.efficiency_cores()
            if self.calm:
                lg.warning('from here the encoder runs on the efficiency cores only (mask %#x)', self.calm)
                try:
                    (core.data_dir() / CALM_MARK).write_text(f'the encoder crashed on the fast cores\nbios: {core.firmware_id()}\n')
                except OSError:
                    pass
        return False

    def write(self, frame):
        if self.stopped:
            return
        if self.proc is None:
            self._start()
        self.frames.append(frame)
        self._send(frame)
        if len(self.parts) == self.kill_at and len(self.frames) == self.per_piece // 2:
            self.kill_at = -1
            self.proc.kill()
        if len(self.frames) >= self.per_piece:
            self.finish()

    def finish(self):
        """Completes the piece in hand, writing it again from memory if the encoder died on it."""
        if self.proc is None or self.stopped:
            return
        tries = 1
        while not self._end():
            if self.stopped:
                return
            if tries >= self.TRIES:
                raise BoostError(f'ffmpeg kept stopping while saving the video, {self.TRIES} times on the same few seconds '
                                 f'({self.last}). It is crashing or being stopped by something on this PC.')
            tries += 1
            self.restarts += 1
            time.sleep(min(5.0, tries))
            self._start()
            for frame in self.frames:
                self._send(frame)
                if self.broken:
                    break
        self.parts.append(self.path)
        self.frames = []
        self.proc = None
        self._noted()

    def abandon(self):
        self.stopped = True
        try:
            if self.proc:
                self.proc.kill()
        except OSError:
            pass


def remove(path, wait: float = 6.0):
    """Deletes a file that another program may still be letting go of (Windows refuses until it has).
    Never raises: a leftover is better than turning a good download into a failed one."""
    end = time.monotonic() + wait
    while True:
        try:
            Path(path).unlink(missing_ok=True)
            return True
        except OSError:
            if time.monotonic() > end:
                lg.warning('could not delete %s', path)
                return False
            time.sleep(0.25)


def _kill_children(tmp: Path):
    """Stops the two ffmpegs of a helper that died without cleaning up (a graphics driver crash)."""
    try:
        pids = json.loads((Path(tmp) / 'children.json').read_text('utf-8'))
    except (OSError, ValueError):
        return
    for pid in pids:
        try:
            if os.name == 'nt':
                subprocess.run(['taskkill', '/F', '/PID', str(int(pid))], capture_output=True,
                               creationflags=core.NO_WINDOW, timeout=20)
            else:
                os.kill(int(pid), 9)
        except Exception:  # noqa: BLE001 - already gone
            pass


# ---------------------------------------------------------------- called by the app

def plan(info: dict, interp, upscale, target: int = 2160) -> tuple:
    """What will actually be done to a video with these measurements: (booster or None, upscaler or None).
    A video that's already smooth isn't boosted; one that's already as big as asked for isn't enlarged."""
    if interp and not needs_boost(info.get('fps')):
        interp = None
    if upscale and (info.get('height') or 0) >= target * 0.95:
        upscale = None
    return interp or None, upscale or None


def run(src: str, dst: str, tmp: Path, report, cancelled, build='', interp='rife', upscale=None,
        fortuna: dict | None = None, target: int = 2160, upscaler: dict | None = None,
        keep_parts: bool = False, resume: bool = False) -> dict | None:
    """Makes a boosted and/or enlarged copy of src at dst. Returns its stats, or None if there was nothing
    to do (already smooth, already big). interp is 'rife', 'fortuna' or None; upscale is 'live', 'anime'
    or None, enlarging to `target` lines (1080, 1440, 2160); fortuna and upscaler say where the GPU
    pack's Python, script and model files are.
    keep_parts: if it fails, the pieces saved so far stay (drop_parts(dst) removes them); resume: carry on
    after the pieces an earlier run kept, if they match this video and these settings.
    report(percent, sentence) is called a few times a second; cancelled() is polled.
    Raises Unavailable, BoostError or core.Cancelled. dst is only left behind when it's good."""
    info = video_info(src)
    if not info['fps'] or not info['width'] or not info['height']:
        raise BoostError('The video\'s frame rate couldn\'t be measured.')
    interp, upscale = plan(info, interp, upscale, target)
    if not interp and not upscale:
        lg.info('%s is already %s fps at %dx%d: nothing to do', src, fps_text(info['fps']), info['width'], info['height'])
        return None
    reason = available() if interp == 'rife' else None
    if (interp == 'fortuna' and not fortuna) or (upscale and not upscaler and not os.environ.get('BASILISK_RIFE_FAKE')):
        reason = 'The GPU pack isn\'t installed.'
    if reason:
        raise Unavailable(reason)
    fin = snap(info['fps'])
    fout = target_for(fin) if interp else fin
    w, h = info['width'] // 2 * 2, info['height'] // 2 * 2
    tmp.mkdir(parents=True, exist_ok=True)
    factor, ow, oh = upscale_size(w, h, target) if upscale else (1, w, h)
    cfg = {'src': src, 'dst': dst, 'width': w, 'height': h, 'fps_in': str(fin), 'fps_out': str(fout),
           'interp': interp, 'upscale': upscale, 'factor': factor, 'out_width': ow, 'out_height': oh, 'upscaler': upscaler if upscale else None, 'fortuna': fortuna if interp == 'fortuna' else None,
           'duration': info['duration'], 'matrix': _matrix(info), 'range': 'pc' if info['range'] == 'pc' else 'tv',
           'primaries': info['primaries'] if info['primaries'] not in ('', 'unknown') else '',
           'transfer': info['transfer'] if info['transfer'] not in ('', 'unknown') else '',
           'sar': info['sar'] if info['sar'] not in ('', '0:1', '1:1', 'N/A') else '',
           'progress': str(tmp / 'progress.json'), 'result': str(tmp / 'result.json'), 'tmp': str(tmp),
           'keep_parts': keep_parts, 'resume': resume, 'codec': info['codec'],
           'deep': deep_source(info['pix_fmt']),
           'hdr_meta': _hdr_meta(src) if info['transfer'] == 'smpte2084' else '',
           'build': build, 'app_pid': os.getpid(), 'allow_cpu': bool(os.environ.get('BASILISK_RIFE_CPU')) or w * h <= 640 * 360}
    for stale in ('progress.json', 'result.json', 'children.json'):  # never trust an earlier run's answers
        remove(tmp / stale, 2)
    cfg_path = tmp / 'boost.json'
    cfg_path.write_text(json.dumps(cfg), 'utf-8')
    cmd = [sys.executable] if getattr(sys, 'frozen', False) else [sys.executable, str(core.resource_dir() / 'app.py')]
    cmd += ['--boost-worker', str(cfg_path)]
    parts = []
    if interp:
        parts.append(f'boosting {fps_text(fin)} to {fps_text(fout)} fps with {"Fortuna" if interp == "fortuna" else "RIFE"}')
    if upscale:
        parts.append(f'upscaling to {size_name(oh)} with {UPSCALERS[upscale]}')
    doing = ' and '.join(parts)
    doing = doing[0].upper() + doing[1:]
    label = ' and '.join(([f'{fps_text(fin)} to {fps_text(fout)} fps'] if interp else []) + ([f'{h}p to {size_name(oh)}'] if upscale else []))
    lg.info('starting the helper for %s (%dx%d, %s, %.1fs)', src, w, h, doing, info['duration'])
    report(0.0, 'Starting the graphics card: ' + doing[0].lower() + doing[1:] + '.')
    proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                            creationflags=core.NO_WINDOW)
    last, last_change = None, time.monotonic()
    try:
        while proc.poll() is None:
            if cancelled():
                raise core.Cancelled()
            try:
                doc = json.loads(Path(cfg['progress']).read_text('utf-8'))
            except (OSError, ValueError):
                doc = None
            if doc and doc != last:
                last, last_change = doc, time.monotonic()
                if doc.get('stage') == 'joining':
                    report(99.9, f'{doing}: joining the new picture with the sound.')
                    time.sleep(0.2)
                    continue
                total = max(1, doc['total'])
                if doc.get('reused') and doc['written'] <= doc['reused']:
                    report(min(99.9, 100.0 * doc['written'] / total), f'{doing}: going past the part already done.')
                    time.sleep(0.2)
                    continue
                done = min(total, max(doc['written'], doc.get('due') or 0))   # (a held still picture counts as done)
                pct = min(99.9, 100.0 * done / total)
                rate = doc.get('rate') or 0
                left = f', {core.human_time((total - done) / rate)} left' if rate > 0.05 and doc['written'] > 30 else ''
                speed = f'{rate:.0f}' if rate >= 10 else f'{rate:.1f}'
                report(pct, f'{doing}: frame {done:,} of {total:,} at {speed} frames a second{left}.')
            elif time.monotonic() - last_change > 300:
                raise BoostError('The graphics card stopped responding (its driver may have hung).')
            time.sleep(0.2)
    except BaseException:
        _kill(proc)
        _kill_children(tmp)
        remove(dst)
        if not keep_parts:
            drop_parts(dst)
        raise
    try:
        res = json.loads(Path(cfg['result']).read_text('utf-8'))
    except (OSError, ValueError):
        res = {'ok': False, 'error': f'The helper stopped unexpectedly (code {proc.returncode}). '
                                     'The graphics driver may have crashed.'}
    if not res.get('ok'):
        _kill_children(tmp)
        remove(dst)
        if not keep_parts:
            drop_parts(dst)   # (the helper may have died before it could)
        if res.get('unavailable'):
            raise Unavailable(res.get('error') or 'This can\'t run on this PC.')
        raise BoostError(res.get('error') or 'The video couldn\'t be processed.')
    # Trust nothing: the new file must be the same length, and really be smooth / bigger, before it's used.
    try:
        out = video_info(dst)
    except BoostError:
        out = None
    if not out or not out['fps'] or (interp and float(out['fps']) < ALREADY_SMOOTH) \
            or (upscale and (out['width'], out['height']) != (ow, oh)) \
            or abs(out['duration'] - info['duration']) > max(0.75, info['duration'] * 0.01):
        remove(dst)
        raise BoostError('The new video didn\'t pass its check, so the original was kept.')
    report(100.0, 'Finished ' + doing[0].lower() + doing[1:] + '.')
    res.update(label=label, fps=fps_text(fout), interp=interp, upscale=upscale)
    return res


def _kill(proc):
    try:
        if os.name == 'nt':  # the helper and the two ffmpegs it started
            subprocess.run(['taskkill', '/F', '/T', '/PID', str(proc.pid)], capture_output=True,
                           creationflags=core.NO_WINDOW, timeout=20)
        else:
            proc.kill()
        proc.wait(timeout=20)
    except subprocess.TimeoutExpired:
        proc.kill()
    except Exception:
        lg.debug('could not stop the booster helper cleanly', exc_info=True)
