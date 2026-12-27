"""Automatic model choice (there is no manual model picker) and RAM-aware loading.

Rules, in order:
  1. A picture in this message, or the image editor in use -> vision model.
  2. A short follow-up right after a picture turn ("now make it brighter")
     that is not about code -> stay on the vision model.
  3. Everything else -> the main model (chat, PowerShell, documents), or its
     abliterated "Unfiltered" build when that switch is on and it is installed.

Before a switch, free RAM is checked. If both models do not fit comfortably,
the idle one is unloaded first, so Windows never has to page to disk.
"""
from __future__ import annotations

import json
import logging
import os
import re
import sys
import time
import urllib.request

from localstudio import state

logger = logging.getLogger("localstudio.router")

_CODE_WORDS = re.compile(
    r"\b(powershell|script|code|function|cmdlet|regex|\.ps1|python|batch|cmd|terminal|command|"
    r"word doc|document|\.docx|\.txt|file)\b", re.I)
_last: dict[str, tuple[str, float]] = {}
_STICKY_SECONDS = 30 * 60
_SAFETY_MARGIN = 3 * 1024 ** 3        # keep ~3 GB free for Windows and the app
_CONTEXT_OVERHEAD = 2 * 1024 ** 3     # working memory on top of the file size


def choose(session_id: str, message: str, has_image: bool, editor: bool) -> tuple[str, str]:
    """Return (model, reason)."""
    sid = str(session_id or "")
    msg = (message or "").strip()
    sticky_since = 0.0
    if has_image or editor:
        pick, why = state.MODEL_VISION, "picture" if has_image else "image editor"
    else:
        last = _last.get(sid)
        if (last and last[0] == state.MODEL_VISION and time.time() - last[1] < _STICKY_SECONDS
                and len(msg) <= 300 and not _CODE_WORDS.search(msg)):
            pick, why = state.MODEL_VISION, "follow-up about a picture"
            sticky_since = last[1]            # the window runs from the picture itself, not from each follow-up
        else:
            pick, why = state.MODEL_MAIN, "text"
    if pick == state.MODEL_MAIN and state.unfiltered_enabled():
        alt = state.unfiltered_model()
        if alt:
            pick, why = alt, why + ", unfiltered"
        else:
            why += " (unfiltered model not installed)"
    _last[sid] = (pick, sticky_since or time.time())
    return pick, why


def label(model: str) -> str:
    return state.MODEL_LABELS.get(model, model)


# ---------------------------------------------------------------- Ollama + RAM

def _ollama(path: str, payload: dict | None = None, timeout: float = 15.0) -> dict:
    url = state.OLLAMA_URL + path
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"},
                                 method="POST" if data is not None else "GET")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(req, timeout=timeout) as r:
        return json.loads(r.read() or b"{}")


def free_ram_bytes() -> int | None:
    try:
        if sys.platform == "win32":
            import ctypes

            class MEMORYSTATUSEX(ctypes.Structure):
                _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong),
                            ("ullTotalPhys", ctypes.c_ulonglong), ("ullAvailPhys", ctypes.c_ulonglong),
                            ("ullTotalPageFile", ctypes.c_ulonglong), ("ullAvailPageFile", ctypes.c_ulonglong),
                            ("ullTotalVirtual", ctypes.c_ulonglong), ("ullAvailVirtual", ctypes.c_ulonglong),
                            ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]
            st = MEMORYSTATUSEX()
            st.dwLength = ctypes.sizeof(MEMORYSTATUSEX)
            ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(st))
            return int(st.ullAvailPhys)
        with open("/proc/meminfo") as f:
            for line in f:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) * 1024
    except Exception:
        return None
    return None


_sizes: dict[str, int] = {}


def _model_size(model: str) -> int:
    if not _sizes:
        try:
            for m in _ollama("/api/tags").get("models", []):
                _sizes[m.get("name") or m.get("model")] = int(m.get("size") or 0)
        except Exception:
            pass
    return _sizes.get(model, 20 * 1024 ** 3)


def prepare(model: str) -> str | None:
    """Make room for ``model``. Returns a short note when something was unloaded."""
    try:
        loaded = [m.get("name") or m.get("model") for m in _ollama("/api/ps").get("models", [])]
    except Exception as e:  # Ollama not up yet: let the chat call report it
        logger.info("Ollama /api/ps unavailable: %s", e)
        return None
    if model in loaded:
        return None
    others = [m for m in loaded if m != model]
    if not others:
        return None
    need = _model_size(model) + _CONTEXT_OVERHEAD + _SAFETY_MARGIN
    free = free_ram_bytes()
    if free is not None and free >= need:
        return None
    for other in others:
        try:
            _ollama("/api/generate", {"model": other, "keep_alive": 0}, timeout=60)
            logger.info("Unloaded %s to make room for %s (free RAM %s)", other, model, free)
        except Exception as e:
            logger.warning("Could not unload %s: %s", other, e)
    return f"Unloaded {label(others[0])} to free memory"
