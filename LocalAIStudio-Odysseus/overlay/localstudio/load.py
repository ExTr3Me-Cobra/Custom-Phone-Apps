"""What Medusa itself is using on this PC right now: the three rings (CPU, RAM, GPU).

Counted: this app, the helper programs it starts, and the AI engine (Ollama) that runs the
model. CPU and RAM are their share of the whole PC. GPU is the share of the graphics card's
memory holding the loaded AI model. Other programs are not counted, and nothing is stored.

The measuring only runs while a window is asking for it, and stops a few seconds after the
last one stops asking.
"""
from __future__ import annotations

import ctypes
import json
import os
import subprocess
import threading
import time
import urllib.request
from pathlib import Path

ENGINE_NAMES = ("ollama", "llama")
_IDLE_AFTER = 12.0          # seconds without anyone asking before the measuring stops

_lock = threading.Lock()
_state = {"cpu": None, "ram": None, "gpu": None, "gpu_name": ""}
_asked = 0.0
_running = False
_vram_total: float | None = None


def _ours(procs: dict[int, tuple[int, str]]) -> list[int]:
    """procs: pid -> (parent pid, lower-case name). This app, everything it started, and the engine."""
    me = os.getpid()
    mine = {me}
    grew = True
    while grew:
        grew = False
        for pid, (parent, _name) in procs.items():
            if parent in mine and pid not in mine:
                mine.add(pid)
                grew = True
    for pid, (_parent, name) in procs.items():
        if any(n in name for n in ENGINE_NAMES):
            mine.add(pid)
    return sorted(mine)


def _procs_windows() -> tuple[float, float]:
    k32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
    from ctypes import wintypes

    class PE(ctypes.Structure):
        _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("th32ProcessID", wintypes.DWORD),
                    ("th32DefaultHeapID", ctypes.c_void_p), ("th32ModuleID", wintypes.DWORD),
                    ("cntThreads", wintypes.DWORD), ("th32ParentProcessID", wintypes.DWORD),
                    ("pcPriClassBase", ctypes.c_long), ("dwFlags", wintypes.DWORD), ("szExeFile", ctypes.c_wchar * 260)]

    class PMC(ctypes.Structure):
        _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + \
                   [(n, ctypes.c_size_t) for n in ("PeakWorkingSetSize", "WorkingSetSize", "a", "b", "c", "d", "PagefileUsage", "e")]

    k32.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    k32.OpenProcess.restype = wintypes.HANDLE
    snap = k32.CreateToolhelp32Snapshot(0x2, 0)
    procs: dict[int, tuple[int, str]] = {}
    try:
        pe = PE()
        pe.dwSize = ctypes.sizeof(PE)
        ok = k32.Process32FirstW(wintypes.HANDLE(snap), ctypes.byref(pe))
        while ok:
            procs[int(pe.th32ProcessID)] = (int(pe.th32ParentProcessID), pe.szExeFile.lower())
            ok = k32.Process32NextW(wintypes.HANDLE(snap), ctypes.byref(pe))
    finally:
        k32.CloseHandle(wintypes.HANDLE(snap))
    cpu = mem = 0.0
    for pid in _ours(procs):
        h = k32.OpenProcess(0x1000, False, pid)          # PROCESS_QUERY_LIMITED_INFORMATION
        if not h:
            continue
        try:
            c, e, kt, ut = (wintypes.FILETIME() for _ in range(4))
            if k32.GetProcessTimes(wintypes.HANDLE(h), ctypes.byref(c), ctypes.byref(e), ctypes.byref(kt), ctypes.byref(ut)):
                cpu += (((kt.dwHighDateTime << 32) | kt.dwLowDateTime) + ((ut.dwHighDateTime << 32) | ut.dwLowDateTime)) / 1e7
            pmc = PMC()
            pmc.cb = ctypes.sizeof(PMC)
            if k32.K32GetProcessMemoryInfo(wintypes.HANDLE(h), ctypes.byref(pmc), pmc.cb):
                mem += pmc.WorkingSetSize
        finally:
            k32.CloseHandle(wintypes.HANDLE(h))
    return cpu, mem


def _procs_linux() -> tuple[float, float]:
    tick, page = os.sysconf("SC_CLK_TCK"), os.sysconf("SC_PAGE_SIZE")
    procs: dict[int, tuple[int, str]] = {}
    numbers: dict[int, tuple[float, float]] = {}
    for d in Path("/proc").iterdir():
        if not d.name.isdigit():
            continue
        try:
            stat = (d / "stat").read_text()
            name = stat[stat.index("(") + 1:stat.rindex(")")].lower()
            f = stat[stat.rindex(")") + 2:].split()
            procs[int(d.name)] = (int(f[1]), name)
            numbers[int(d.name)] = ((int(f[11]) + int(f[12])) / tick, int(f[21]) * page)
        except (OSError, ValueError, IndexError):
            continue
    cpu = mem = 0.0
    for pid in _ours(procs):
        c, m = numbers.get(pid, (0.0, 0.0))
        cpu += c
        mem += m
    return cpu, mem


def _total_ram() -> float:
    if os.name == "nt":
        class MS(ctypes.Structure):
            _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong)] + \
                       [(n, ctypes.c_ulonglong) for n in ("total", "b", "c", "d", "e", "f", "g")]
        ms = MS()
        ms.dwLength = ctypes.sizeof(MS)
        ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(ms))  # type: ignore[attr-defined]
        return float(ms.total)
    return float(os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE"))


def _gpu(ollama: str):
    """Graphics memory holding the loaded AI model, as a share of the card. None when unknown."""
    global _vram_total
    try:
        if _vram_total is None:
            flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            out = subprocess.run(["nvidia-smi", "--query-gpu=memory.total,name", "--format=csv,noheader,nounits"],
                                 capture_output=True, text=True, timeout=4, creationflags=flags).stdout.strip().splitlines()
            total = 0.0
            for line in out:
                mib, name = [x.strip() for x in line.split(",", 1)]
                total += float(mib) * 1024 * 1024
                _state["gpu_name"] = name
            _vram_total = total
        if not _vram_total or not ollama:
            return None
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(ollama + "/api/ps", timeout=3) as r:
            models = json.loads(r.read(200_000) or b"{}").get("models") or []
        used = sum(float(m.get("size_vram") or 0) for m in models)
        return max(0.0, min(100.0, 100.0 * used / _vram_total))
    except Exception:
        if _vram_total is None:
            _vram_total = 0.0          # no NVIDIA tool on this PC: stop asking
        return None


def _loop(ollama: str) -> None:
    global _running
    n, total_ram, prev = 0, 0.0, None
    ncpu = os.cpu_count() or 1
    try:
        while time.time() - _asked < _IDLE_AFTER:
            try:
                total_ram = total_ram or _total_ram()
                cpu, mem = _procs_windows() if os.name == "nt" else _procs_linux()
                now = time.time()
                if prev and now > prev[1]:
                    _state["cpu"] = max(0.0, min(100.0, 100.0 * (cpu - prev[0]) / ((now - prev[1]) * ncpu)))
                prev = (cpu, now)
                _state["ram"] = max(0.0, min(100.0, 100.0 * mem / total_ram)) if total_ram else None
                if n % 2 == 0:
                    _state["gpu"] = _gpu(ollama)
            except Exception:
                pass
            n += 1
            time.sleep(1)
    finally:
        with _lock:
            _running = False
            _state["cpu"] = None        # a stale number must not be shown as "now"


def snapshot(ollama: str = "http://127.0.0.1:11434") -> dict:
    """The latest numbers, each 0-100 or None when not known yet. Starts the measuring if it is not running."""
    global _asked, _running
    _asked = time.time()
    with _lock:
        if not _running:
            _running = True
            threading.Thread(target=_loop, args=(ollama.rstrip("/"),), daemon=True, name="medusa-load").start()
    r = lambda v: None if v is None else round(v)
    return {"cpu": r(_state["cpu"]), "ram": r(_state["ram"]), "gpu": r(_state["gpu"]), "gpu_name": _state["gpu_name"]}
