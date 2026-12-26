"""Sharing the graphics card between Demi and Viper Vision, so each thing asked for finishes soonest.

What costs time, from most to least:
  * loading Demi's chat model again after it was taken out, and having it read its instructions again
    (most of a minute);
  * running a heavy picture model on the processor instead of the graphics card (several times slower);
  * loading one picture model onto the card when a tool is first used (a second or two).
So Demi's model is never taken out, and her share of the card is kept free for her even while she is
not loaded. Viper Vision fills what is left: when its window opens, the models are loaded in order of
how likely they are to be needed, for as long as they fit. A tool whose model is not on the card yet
loads it then, and the models used longest ago make room for it. Everything stays on the graphics
card; the processor is only the fallback for a model the card refuses.

The free memory is read from the card itself (NVIDIA's own tool). Where that cannot be read, or the
tools run on the processor, only the open tool's models are kept, as before.
"""
from __future__ import annotations

import json
import logging
import os
import subprocess
import threading
import time
import urllib.request

from . import viper_models

logger = logging.getLogger("localstudio.viper")
MB = 1024 * 1024
RESERVE = 800                    # MiB left free for the model that is running (its working memory)
DEMI_DEFAULT = 5600              # MiB held back for Demi's model until its real size has been seen
# Most likely to be needed first; the big one-click repair models last.
ORDER = ("sam_enc", "sam_dec", "finder", "depth", "bisenet", "lama", "ocr", "birefnet", "zerodce", "overexposure",
         "retinex", "esrgan4plus", "esrgan4", "ultrasharp", "esrgan2", "ultrasharp_full", "fatality", "nafnet", "sbdv", "scunet_gan", "fbcnn", "gfpgan",
         "scunet_psnr", "codeformer")
PINNED = ("u2netp", "yunet")     # tiny, and the helper never lets go of them

_lock = threading.RLock()
_s = {"open": False, "gen": 0, "demi_mb": DEMI_DEFAULT, "smi": None, "last": {}, "cost": {}, "filled": [], "cpu": set()}


def _test_total():
    try:
        return float(os.environ.get("MEDUSA_VIPER_TEST_VRAM") or 0)      # tests only: a made-up card of this many MiB
    except ValueError:
        return 0.0


def cost(mid: str) -> float:
    """MiB a model takes on the card: measured when it was loaded, else judged from its file."""
    return _s["cost"].get(mid) or (viper_models.size(viper_models.real(mid)) / MB * 1.6 + 40)


def _demi_loaded_mb() -> float:
    """MiB of the card Demi's model holds right now (0 when it is not loaded)."""
    if _test_total():
        return float(os.environ.get("MEDUSA_VIPER_TEST_DEMI") or 0)
    try:
        from . import state
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(state.OLLAMA_URL.rstrip("/") + "/api/ps", timeout=3) as r:
            models = json.loads(r.read(200_000) or b"{}").get("models") or []
        return sum(float(m.get("size_vram") or 0) for m in models) / MB
    except Exception:
        return 0.0


def _free_mb(loaded) -> float | None:
    """Free memory on the graphics card in MiB, or None when it cannot be read."""
    total = _test_total()
    if total:
        return total - sum(cost(m) for m in loaded) - _demi_loaded_mb()
    if _s["smi"] is False:
        return None
    try:
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        out = subprocess.run(["nvidia-smi", "--query-gpu=memory.free", "--format=csv,noheader,nounits"],
                             capture_output=True, text=True, timeout=4, creationflags=flags).stdout.strip().splitlines()
        free = max(float(x.strip()) for x in out if x.strip())           # the roomiest card, if there are several
        _s["smi"] = True
        return free
    except Exception:
        _s["smi"] = False          # no NVIDIA tool on this PC: stop asking
        return None


def _room(loaded) -> float | None:
    """MiB Viper Vision may still take: what is free, less Demi's share (if she is not on the card now)
    and less the working reserve."""
    free = _free_mb(loaded)
    if free is None:
        return None
    demi = _demi_loaded_mb()
    with _lock:
        if demi > 500:
            _s["demi_mb"] = demi                       # her real size, remembered for when she is not loaded
        hold = 0.0 if demi > 500 else _s["demi_mb"]
    return free - hold - RESERVE


def keep_set(need, status: dict):
    """Called before every request to the helper. need: the models of the tool in use (None = no tool yet).
    Returns the models the helper should hold on to; it lets go of the rest."""
    loaded = [m for m in (status or {}).get("loaded") or []]
    on_card = (status or {}).get("provider") == "DirectML" or bool(_test_total())
    with _lock:
        active = _s["open"] and on_card and _s["smi"] is not False
        now = time.time()
        for m in need or ():
            _s["last"][m] = now
    if not active:
        return need                                     # the old way: only the open tool's models
    need = list(need or ())
    missing = [m for m in need if m not in loaded and m not in PINNED]
    if not missing:
        return list(dict.fromkeys(loaded + need))       # nothing new to load: nothing to decide (and no waiting)
    room = _room(loaded)
    if room is None:
        return need
    want = sum(cost(m) for m in missing)
    keep = list(loaded)
    # Used longest ago goes first; among those never used, the least likely to be needed goes first.
    rank = {m: i for i, m in enumerate(ORDER)}
    victims = sorted((m for m in loaded if m not in need and m not in PINNED),
                     key=lambda m: (_s["last"].get(m, 0.0), -rank.get(m, len(ORDER))))
    while room < want and victims:
        gone = victims.pop(0)
        keep.remove(gone)
        room += cost(gone)
    # Still no room with everything else gone: the biggest of the new models run on the processor this
    # time. That is slower, but Demi's model stays where it is and the card is not overfilled.
    for m in sorted(missing, key=cost, reverse=True):
        if room >= want:
            break
        with _lock:
            new = m not in _s["cpu"]
            _s["cpu"].add(m)
        if new:
            logger.info("Viper Vision runs %s on the processor: no room for it on the graphics card beside the chat model", m)
        want -= cost(m)
    return list(dict.fromkeys(keep + need))


def on_processor() -> list:
    """Models that did not fit on the card beside Demi's model and run on the processor instead."""
    with _lock:
        return sorted(_s["cpu"])


def _fill(gen: int) -> None:
    from . import viper_ai
    w = viper_ai._worker

    def current() -> bool:
        with _lock:
            return _s["gen"] == gen and _s["open"]

    try:
        w.call("warm", ["yunet"])                      # the first model loaded tells where the tools run
        if not ((w.status or {}).get("provider") == "DirectML" or _test_total()):
            return
        done = []
        for mid in ORDER:
            if not current():
                return
            loaded = list((w.status or {}).get("loaded") or [])
            if mid in loaded or not viper_models.usable(mid):
                continue
            room = _room(loaded)
            if room is None:
                return
            if room < cost(mid):
                continue                                # this one does not fit; a smaller one further on may
            before = _free_mb(loaded)
            ok = mid in (w.call("warm", [mid]) or [])
            if not ok:
                continue
            done.append(mid)
            if not _test_total():
                after = _free_mb(list((w.status or {}).get("loaded") or []))
                if before is not None and after is not None and before - after > 1:
                    with _lock:
                        _s["cost"][mid] = max(before - after, viper_models.size(viper_models.real(mid)) / MB * 0.8)
        with _lock:
            _s["filled"] = done
        logger.info("Viper Vision loaded ahead of use: %s", ", ".join(done) or "nothing (no room beside the chat model)")
    except Exception as e:
        logger.info("Viper Vision stopped loading ahead of use: %s", str(e)[:160])


def open_window() -> None:
    """The Viper Vision window is open: load what fits, most useful first."""
    with _lock:
        _s["open"] = True
        _s["gen"] += 1
        gen = _s["gen"]
    threading.Thread(target=_fill, args=(gen,), name="viper-room", daemon=True).start()


def leave() -> None:
    """Viper Vision closed: stop the helper, which gives the card's memory back."""
    from . import viper_ai
    with _lock:
        _s["open"] = False
        _s["gen"] += 1
        _s["cpu"].clear()              # the helper stops, so the next one decides afresh
    viper_ai.unload()


def status() -> dict:
    with _lock:
        return {"open": _s["open"], "can_read_card": _s["smi"], "filled": list(_s["filled"])}
