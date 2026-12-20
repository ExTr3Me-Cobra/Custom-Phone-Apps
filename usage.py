"""How much of the PC this app is using right now: processor, memory and graphics card, each as a share
of the PC's total. Counts the app and everything it started (ffmpeg, the booster helper, the GPU pack's
Python, Whisper, the window's own WebView2 processes)."""
import ctypes
import os
import re
import threading
import time

import applog

lg = applog.get('usage')

try:
    import psutil
except ImportError:  # running from source without it
    psutil = None


class _GpuCounters:
    """Windows' own per-process graphics-card counters (the numbers Task Manager shows), read through PDH."""

    PDH_FMT_DOUBLE = 0x00000200
    PDH_MORE_DATA = 0x800007D2

    class _Value(ctypes.Structure):
        _fields_ = [('CStatus', ctypes.c_ulong), ('doubleValue', ctypes.c_double)]

    class _Item(ctypes.Structure):
        pass

    _Item._fields_ = [('szName', ctypes.c_wchar_p), ('FmtValue', _Value)]

    def __init__(self):
        self.pdh = ctypes.WinDLL('pdh.dll')
        self.query = ctypes.c_void_p()
        self.counter = ctypes.c_void_p()
        P = ctypes.c_void_p
        self.pdh.PdhOpenQueryW.argtypes = [ctypes.c_wchar_p, ctypes.c_size_t, ctypes.POINTER(P)]
        self.pdh.PdhAddEnglishCounterW.argtypes = [P, ctypes.c_wchar_p, ctypes.c_size_t, ctypes.POINTER(P)]
        self.pdh.PdhCollectQueryData.argtypes = [P]
        self.pdh.PdhGetFormattedCounterArrayW.argtypes = [P, ctypes.c_ulong, ctypes.POINTER(ctypes.c_ulong),
                                                           ctypes.POINTER(ctypes.c_ulong), ctypes.c_void_p]
        for f in ('PdhOpenQueryW', 'PdhAddEnglishCounterW', 'PdhCollectQueryData', 'PdhGetFormattedCounterArrayW'):
            getattr(self.pdh, f).restype = ctypes.c_ulong
        if self.pdh.PdhOpenQueryW(None, 0, ctypes.byref(self.query)):
            raise OSError('PdhOpenQuery failed')
        rc = self.pdh.PdhAddEnglishCounterW(self.query, r'\GPU Engine(*)\Utilization Percentage', 0, ctypes.byref(self.counter))
        if rc:
            raise OSError(f'no graphics-card counters on this PC ({rc:#x})')
        self.pdh.PdhCollectQueryData(self.query)

    def read(self, pids: set) -> float:
        """Share of the busiest graphics-card engine (3D, video, compute...) used by these processes, 0-100."""
        if self.pdh.PdhCollectQueryData(self.query):
            return 0.0
        size, count = ctypes.c_ulong(0), ctypes.c_ulong(0)
        rc = self.pdh.PdhGetFormattedCounterArrayW(self.counter, self.PDH_FMT_DOUBLE, ctypes.byref(size), ctypes.byref(count), None)
        if rc != self.PDH_MORE_DATA or not size.value:
            return 0.0
        buf = ctypes.create_string_buffer(size.value)
        if self.pdh.PdhGetFormattedCounterArrayW(self.counter, self.PDH_FMT_DOUBLE, ctypes.byref(size), ctypes.byref(count), buf):
            return 0.0
        items = ctypes.cast(buf, ctypes.POINTER(self._Item))
        engines: dict[str, float] = {}
        for i in range(count.value):
            name = items[i].szName or ''
            m = re.match(r'pid_(\d+)_(.*)', name)
            if not m or int(m.group(1)) not in pids or items[i].FmtValue.CStatus not in (0, 1):
                continue
            engines[m.group(2)] = engines.get(m.group(2), 0.0) + items[i].FmtValue.doubleValue
        return max(0.0, min(100.0, max(engines.values(), default=0.0)))


class Meter:
    def __init__(self):
        self.lock = threading.Lock()
        self.procs: dict = {}
        self.gpu = None
        self.gpu_tried = False
        self.last = {'cpu': None, 'ram': None, 'gpu': None}
        self.at = 0.0

    def _tree(self):
        me = psutil.Process()
        try:
            return [me] + me.children(recursive=True)
        except psutil.Error:
            return [me]

    def read(self) -> dict:
        """{'cpu': %, 'ram': %, 'gpu': %} of the whole PC; None for anything that can't be measured here."""
        if psutil is None:
            return self.last
        with self.lock:
            now = time.monotonic()
            if now - self.at < 0.5:
                return self.last
            self.at = now
            cpu = ram = 0.0
            seen = {}
            for p in self._tree():
                try:
                    known = self.procs.get(p.pid)
                    if known is None or known.create_time() != p.create_time():
                        known = p
                        known.cpu_percent(None)        # the first reading only starts the clock
                    else:
                        cpu += known.cpu_percent(None)
                    ram += known.memory_info().rss
                    seen[p.pid] = known
                except (psutil.Error, OSError):
                    continue
            self.procs = seen
            out = {'cpu': round(min(100.0, cpu / (psutil.cpu_count() or 1)), 1),
                   'ram': round(min(100.0, 100.0 * ram / psutil.virtual_memory().total), 1), 'gpu': None}
            if os.name == 'nt':
                if not self.gpu_tried:
                    self.gpu_tried = True
                    try:
                        self.gpu = _GpuCounters()
                    except Exception as e:  # noqa: BLE001 - no counters: the ring shows a dash
                        lg.info('graphics-card usage can\'t be measured here: %s', e)
                if self.gpu:
                    try:
                        out['gpu'] = round(self.gpu.read(set(seen)), 1)
                    except Exception:  # noqa: BLE001
                        lg.debug('graphics-card reading failed', exc_info=True)
            self.last = out
            return out
