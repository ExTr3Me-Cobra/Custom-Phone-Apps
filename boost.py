"""RIFE FPS Booster: turns 24/25/30 fps video into smooth 60 fps by drawing the in-between frames.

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

The interpolation model is RIFE v4.25 run by ncnn on the graphics card through Vulkan (MIT licences,
see README). The original file is only replaced after the new one has been checked.
"""
import json
import os
import queue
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


class FakeEngine:
    """A plain cross-fade. Only for testing the pipeline on machines without the real engine."""
    name = 'test (cross-fade)'

    def __init__(self, w, h):
        import numpy as np
        self.np, self.shape = np, (h, w, 3)

    def frame(self, raw: bytearray):
        return raw

    def interp(self, a, b, t: float) -> bytes:
        np = self.np
        x = np.frombuffer(a, np.uint8).astype(np.float32) * (1 - t) + np.frombuffer(b, np.uint8).astype(np.float32) * t
        return x.astype(np.uint8).tobytes()


class RifeEngine:
    """RIFE through ncnn/Vulkan, using the compiled module from rife-ncnn-vulkan-python (TNTwise's build).
    Only its low-level module is loaded: the package's own Python wrapper needs OpenCV, which isn't."""

    def __init__(self, w, h, allow_cpu=False):
        d = rife_dir()
        if str(d) not in sys.path:
            sys.path.insert(0, str(d))
        handles = []
        if os.name == 'nt':
            handles.append(os.add_dll_directory(str(d)))
        try:
            try:
                import rife_ncnn_vulkan_wrapper as wrapped
            except (ImportError, OSError) as first:
                # No Vulkan runtime installed (no graphics driver that brings one): use the bundled loader.
                vk = d / 'vk'
                if os.name != 'nt' or not (vk / 'vulkan-1.dll').is_file():
                    raise Unavailable(f'The FPS Booster couldn\'t start ({first}).') from None
                handles.append(os.add_dll_directory(str(vk)))
                import ctypes
                ctypes.WinDLL(str(vk / 'vulkan-1.dll'))
                try:
                    import rife_ncnn_vulkan_wrapper as wrapped
                except (ImportError, OSError) as second:
                    raise Unavailable(f'The FPS Booster couldn\'t start ({second}).') from None
        finally:
            self._dll_handles = handles
        self.w, self.h = w, h
        self.wrapped = wrapped
        gpus = int(wrapped.get_gpu_count())
        forced = os.environ.get('BASILISK_RIFE_GPU')
        if forced not in (None, ''):
            gpuid = int(forced)
        elif gpus > 0:
            gpuid = 0  # ncnn lists dedicated cards before built-in graphics
        elif allow_cpu:
            gpuid = -1
        else:
            raise Unavailable('The FPS Booster needs a graphics card with Vulkan support, and none was found. '
                              'Updating the graphics driver usually fixes this.')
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


def make_engine(w, h, allow_cpu=False):
    if os.environ.get('BASILISK_RIFE_FAKE'):
        return FakeEngine(w, h)
    return RifeEngine(w, h, allow_cpu)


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


def _work(cfg) -> dict:
    src, dst = cfg['src'], cfg['dst']
    w, h = cfg['width'], cfg['height']
    fin, fout = Fraction(cfg['fps_in']), Fraction(cfg['fps_out'])
    step = fin / fout                       # source frames per output frame
    size = w * h * 3
    est_in = max(1, round(cfg['duration'] * float(fin)))
    est_out = max(1, round(est_in / step))
    progress = Path(cfg['progress'])
    ff = core.tool('ffmpeg')
    matrix, rng = cfg['matrix'], cfg['range']
    sws = 'flags=bicubic+accurate_rnd+full_chroma_int+full_chroma_inp'
    tmp = Path(cfg['tmp'])

    engine = make_engine(w, h, allow_cpu=cfg.get('allow_cpu', False))
    lg.info('boosting %s: %dx%d %s -> %s fps with %s', src, w, h, fps_text(fin), fps_text(fout), engine.name)
    diff = _Diff(w, h)

    dec_cmd = [ff, '-v', 'error', '-nostdin', '-i', src, '-map', '0:v:0', '-an', '-sn',
               '-vf', f'fps=fps={fin.numerator}/{fin.denominator}:start_time=0,crop={w}:{h}:0:0,'
                      f'scale=in_color_matrix={matrix}:in_range={rng}:{sws},format=rgb24',
               '-f', 'rawvideo', 'pipe:1']
    colour = ['-colorspace', matrix, '-color_range', rng]
    if cfg.get('primaries'):
        colour += ['-color_primaries', cfg['primaries']]
    if cfg.get('transfer'):
        colour += ['-color_trc', cfg['transfer']]
    vf = f'scale=out_color_matrix={matrix}:out_range={rng}:{sws},format=yuv420p'
    if cfg.get('sar'):
        vf += f',setsar={cfg["sar"].replace(":", "/")}'
    enc_cmd = [ff, '-v', 'error', '-nostdin', '-y', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{w}x{h}',
               '-framerate', f'{fout.numerator}/{fout.denominator}', '-i', 'pipe:0', '-i', src,
               '-map', '0:v:0', '-map', '1:a?', '-map', '1:s?', '-vf', vf,
               '-c:v', 'libx264', '-preset', cfg.get('preset', 'fast'), '-crf', str(cfg.get('crf', 16)),
               '-bsf:v', 'filter_units=remove_types=6', *colour,
               '-c:a', 'copy', '-c:s', 'copy', '-map_metadata', '1', '-fflags', '+bitexact', dst]
    lg.debug('decode: %s', ' '.join(dec_cmd))
    lg.debug('encode: %s', ' '.join(enc_cmd))
    dec_err, enc_err = open(tmp / 'decode.log', 'wb'), open(tmp / 'encode.log', 'wb')
    dec = subprocess.Popen(dec_cmd, stdout=subprocess.PIPE, stderr=dec_err, stdin=subprocess.DEVNULL,
                           bufsize=0, creationflags=core.NO_WINDOW)
    enc = subprocess.Popen(enc_cmd, stdin=subprocess.PIPE, stderr=enc_err, stdout=subprocess.DEVNULL,
                           bufsize=0, creationflags=core.NO_WINDOW)
    try:  # so the app can stop these two if this helper is ever killed outright
        (tmp / 'children.json').write_text(json.dumps([dec.pid, enc.pid]), 'utf-8')
    except OSError:
        pass
    frames_in: queue.Queue = queue.Queue(maxsize=6)
    frames_out: queue.Queue = queue.Queue(maxsize=8)
    failure: list[BaseException] = []

    def reader():
        try:
            while True:
                buf = bytearray(size)
                view, got = memoryview(buf), 0
                while got < size:
                    n = dec.stdout.readinto(view[got:])
                    if not n:
                        break
                    got += n
                if got < size:
                    break
                frames_in.put(buf)
        except BaseException as e:  # noqa: BLE001 - reported on the main thread
            failure.append(e)
        finally:
            frames_in.put(None)

    def writer():
        try:
            while True:
                item = frames_out.get()
                if item is None:
                    break
                enc.stdin.write(item)
        except BaseException as e:  # noqa: BLE001
            failure.append(e)
            while frames_out.get() is not None:  # keep draining so the main thread never blocks
                pass

    threads = [threading.Thread(target=reader, daemon=True), threading.Thread(target=writer, daemon=True)]
    for t in threads:
        t.start()

    st = {'written': 0, 'read': 0, 'drawn': 0, 'repeats': 0, 'cuts': 0, 'held': 0}
    started = last_report = time.monotonic()

    def report(force=False):
        nonlocal last_report
        now = time.monotonic()
        if not force and now - last_report < 0.25:
            return
        last_report = now
        rate = st['written'] / max(0.001, now - started)
        doc = {**st, 'total': max(est_out, st['written']), 'rate': round(rate, 1), 'engine': engine.name}
        try:
            t = progress.with_suffix('.new')
            t.write_text(json.dumps(doc), 'utf-8')
            os.replace(t, progress)
        except OSError:
            pass  # the app is reading it this instant: the next update will land

    def emit(data):
        if failure:
            raise failure[0]
        frames_out.put(data)
        st['written'] += 1
        report()

    try:
        first = frames_in.get()
        if first is None:
            raise BoostError('The video couldn\'t be read.')
        a, a_small, t_a = engine.frame(first), diff.small(first), 0
        a_raw = first
        st['read'] = 1
        j = 0                                   # next output frame; it shows source time j * step
        i = 0
        while True:
            raw = frames_in.get()
            if raw is None:
                break
            i += 1
            st['read'] += 1
            small = diff.small(raw)
            biggest, mean, share = diff.compare(a_small, small)
            if biggest < DUP_BLOCK:
                st['repeats'] += 1
                continue                         # the same drawing again: wait for the next real one
            cut = mean > CUT_MEAN and share > CUT_BLOCKS
            if cut:
                st['cuts'] += 1
            b = engine.frame(raw)
            # A drawing held for a long time is a pause: hold it, then move only across the last frame.
            start = t_a if i - t_a <= MAX_GAP else i - 1
            span = i - start
            while j * step < i:
                T = j * step
                if cut or T <= start:
                    emit(a_raw)
                    if T > t_a:
                        st['held'] += 1
                else:
                    emit(engine.interp(a, b, float((T - start) / span)))
                    st['drawn'] += 1
                j += 1
            a, a_small, t_a, a_raw = b, small, i, raw
        if failure:
            _why_ffmpeg_died(enc, dec, tmp)
            raise failure[0]
        total_in = i + 1
        while j * step < total_in:              # the last drawing stays up to the end
            emit(a_raw)
            j += 1
    except BaseException:
        for p in (dec, enc):
            try:
                p.kill()
            except OSError:
                pass
        frames_out.put(None)
        raise
    finally:
        report(force=True)

    frames_out.put(None)
    threads[1].join()
    try:
        enc.stdin.close()
    except OSError:
        pass
    rc_enc, rc_dec = enc.wait(), dec.wait()
    dec_err.close()
    enc_err.close()
    if rc_enc != 0 or rc_dec != 0:
        tail = (tmp / ('encode.log' if rc_enc else 'decode.log')).read_text('utf-8', 'replace')[-600:].strip()
        raise BoostError(f'ffmpeg stopped while {"saving" if rc_enc else "reading"} the video: {tail or "no details"}')
    if failure:
        raise failure[0]
    took = time.monotonic() - started
    stats = {**st, 'frames_in': total_in, 'frames_out': st['written'], 'seconds': round(took, 1),
             'engine': engine.name, 'fps_in': str(fin), 'fps_out': str(fout)}
    lg.info('boost done in %.1fs: %s', took, stats)
    return stats


def _why_ffmpeg_died(enc, dec, tmp: Path):
    """When a pipe breaks, ffmpeg's own last words say why far better than "broken pipe"."""
    time.sleep(0.3)
    for proc, name, doing in ((enc, 'encode.log', 'saving'), (dec, 'decode.log', 'reading')):
        if proc.poll() not in (None, 0):
            try:
                tail = (tmp / name).read_text('utf-8', 'replace')[-600:].strip()
            except OSError:
                tail = ''
            raise BoostError(f'ffmpeg stopped while {doing} the video: {tail or "no details"}')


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

def run(src: str, dst: str, tmp: Path, report, cancelled, build='') -> dict | None:
    """Makes a 60 fps copy of src at dst. Returns its stats, or None if src is already smooth.
    report(percent, sentence) is called a few times a second; cancelled() is polled.
    Raises Unavailable, BoostError or core.Cancelled. dst is only left behind when it's good."""
    reason = available()
    if reason:
        raise Unavailable(reason)
    info = video_info(src)
    if not info['fps'] or not info['width'] or not info['height']:
        raise BoostError('The video\'s frame rate couldn\'t be measured.')
    if not needs_boost(info['fps']):
        lg.info('%s is already %s fps: nothing to boost', src, fps_text(info['fps']))
        return None
    fin = snap(info['fps'])
    fout = target_for(fin)
    w, h = info['width'] // 2 * 2, info['height'] // 2 * 2
    tmp.mkdir(parents=True, exist_ok=True)
    cfg = {'src': src, 'dst': dst, 'width': w, 'height': h, 'fps_in': str(fin), 'fps_out': str(fout),
           'duration': info['duration'], 'matrix': _matrix(info), 'range': 'pc' if info['range'] == 'pc' else 'tv',
           'primaries': info['primaries'] if info['primaries'] not in ('', 'unknown') else '',
           'transfer': info['transfer'] if info['transfer'] not in ('', 'unknown') else '',
           'sar': info['sar'] if info['sar'] not in ('', '0:1', '1:1', 'N/A') else '',
           'progress': str(tmp / 'progress.json'), 'result': str(tmp / 'result.json'), 'tmp': str(tmp),
           'build': build, 'allow_cpu': bool(os.environ.get('BASILISK_RIFE_CPU')) or w * h <= 640 * 360}
    for stale in ('progress.json', 'result.json', 'children.json'):  # never trust an earlier run's answers
        remove(tmp / stale, 2)
    cfg_path = tmp / 'boost.json'
    cfg_path.write_text(json.dumps(cfg), 'utf-8')
    cmd = [sys.executable] if getattr(sys, 'frozen', False) else [sys.executable, str(core.resource_dir() / 'app.py')]
    cmd += ['--boost-worker', str(cfg_path)]
    label = f'{fps_text(fin)} to {fps_text(fout)} fps'
    lg.info('starting the booster helper for %s (%dx%d, %s, %.1fs)', src, w, h, label, info['duration'])
    report(0.0, f'Starting the FPS Booster to take this video from {label}.')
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
                total = max(1, doc['total'])
                pct = min(99.9, 100.0 * doc['written'] / total)
                rate = doc.get('rate') or 0
                left = f', {core.human_time((total - doc["written"]) / rate)} left' if rate > 0.5 and doc['written'] > 30 else ''
                report(pct, f'Boosting {label} with RIFE: frame {doc["written"]:,} of {total:,} '
                            f'at {rate:.0f} frames a second{left}.')
            elif time.monotonic() - last_change > 300:
                raise BoostError('The FPS Booster stopped responding (the graphics driver may have hung).')
            time.sleep(0.2)
    except BaseException:
        _kill(proc)
        _kill_children(tmp)
        remove(dst)
        raise
    try:
        res = json.loads(Path(cfg['result']).read_text('utf-8'))
    except (OSError, ValueError):
        res = {'ok': False, 'error': f'The FPS Booster helper stopped unexpectedly (code {proc.returncode}). '
                                     'The graphics driver may have crashed.'}
    if not res.get('ok'):
        _kill_children(tmp)
        remove(dst)
        if res.get('unavailable'):
            raise Unavailable(res.get('error') or 'The FPS Booster can\'t run on this PC.')
        raise BoostError(res.get('error') or 'The FPS Booster failed.')
    # Trust nothing: the new file must be the same length and really be smooth before it's used.
    try:
        out = video_info(dst)
    except BoostError:
        out = None
    if not out or not out['fps'] or float(out['fps']) < ALREADY_SMOOTH \
            or abs(out['duration'] - info['duration']) > max(0.75, info['duration'] * 0.01):
        remove(dst)
        raise BoostError('The boosted video didn\'t pass its check, so the original was kept.')
    report(100.0, f'Finished boosting to {fps_text(fout)} fps.')
    res.update(label=label, fps=fps_text(fout))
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
