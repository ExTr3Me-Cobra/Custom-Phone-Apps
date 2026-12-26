"""Who gets the graphics card while Viper Vision is open.

With the window open and nobody chatting, Demi's chat model is taken out of the graphics card's memory
and every Viper Vision model is loaded, so any tool starts at once. The moment a chat message arrives
(the Ask Demi box, the main chat, the phone), the Viper Vision models are let go so Demi's model can
load; a tool she then uses loads just what it needs. A few minutes after the chat goes quiet, or when
the Ask Demi box is closed, it switches back. Closing Viper Vision frees everything and wakes Demi.

Only done when the tools really run on the graphics card. If loading everything fails (not enough
memory), Viper Vision goes back to keeping only the open tool's models for as long as the window is open.
"""
from __future__ import annotations

import json
import logging
import os
import threading
import time
import urllib.request

from . import viper_ai, viper_models

logger = logging.getLogger("localstudio.viper")
QUIET = 180                      # seconds without chat before every tool is loaded again

_lock = threading.RLock()
_s = {"all": False, "wanted": False, "failed": False, "streams": 0, "chat": 0.0, "took_demi": False, "gen": 0}


def status() -> dict:
    with _lock:
        return {"all": _s["all"], "wanted": _s["wanted"], "failed": _s["failed"], "chatting": _s["streams"] > 0}


def _ollama_unload() -> bool:
    """Ask the chat engine to let go of every model it holds. True when it held one."""
    from . import state
    base = state.OLLAMA_URL.rstrip("/")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(base + "/api/ps", timeout=5) as r:
            names = [str(m.get("name") or m.get("model") or "") for m in (json.loads(r.read(200_000)).get("models") or [])]
    except Exception:
        return False
    held = False
    for name in [n for n in names if n]:
        try:
            req = urllib.request.Request(base + "/api/generate", data=json.dumps({"model": name, "keep_alive": 0}).encode(),
                                         headers={"Content-Type": "application/json"})
            opener.open(req, timeout=30).read(10_000)
            held = True
        except Exception:
            pass
    if held:
        time.sleep(1.0)              # the engine frees the memory a moment after it answers
    return held


def _fill(gen: int) -> None:
    def current() -> bool:
        with _lock:
            return _s["gen"] == gen and _s["all"]

    def give_up(why: str) -> None:
        with _lock:
            if _s["gen"] == gen:
                _s["all"], _s["failed"] = False, True
                viper_ai._worker.keep_all = False
        logger.info("Viper Vision keeps only the open tool's models: %s", why)

    try:
        viper_ai._worker.call("warm", ["yunet"])           # the first model loaded tells where the tools run
        on_card = (viper_ai._worker.status or {}).get("provider") == "DirectML"
        if not on_card and os.environ.get("MEDUSA_VIPER_ALL") != "1":
            return give_up("the tools are not running on the graphics card")
        if not current():
            return
        if _ollama_unload():
            with _lock:
                _s["took_demi"] = True
        # Small and quick ones first, so the common tools are ready soonest.
        for mid in sorted((m for m in viper_models._M if viper_models.have(m)), key=viper_models.size):
            if not current():
                return
            done = viper_ai._worker.call("warm", [mid])
            if mid not in (done or []):
                return give_up(f"{mid} did not load beside the others")
    except Exception as e:
        if current():
            give_up(str(e)[:120])


def enter() -> bool:
    """Load every tool now, unless someone is chatting."""
    with _lock:
        if _s["all"] or _s["failed"] or _s["streams"] > 0 or not _s["wanted"]:
            return _s["all"]
        _s["all"] = True
        _s["gen"] += 1
        gen = _s["gen"]
        viper_ai._worker.keep_all = True
    threading.Thread(target=_fill, args=(gen,), name="viper-room", daemon=True).start()
    return True


def want_all() -> bool:
    """Viper Vision has a picture open (or its Ask Demi box was closed)."""
    with _lock:
        _s["wanted"] = True
    return enter()


def make_room(busy: bool) -> None:
    """A chat message is about to reach Demi: her model needs the memory."""
    with _lock:
        _s["chat"] = time.time()
        if not _s["all"]:
            return
        _s["all"] = False
        _s["gen"] += 1
        viper_ai._worker.keep_all = False
    if not busy:                       # a tool in the middle of its work is left to finish
        viper_ai.unload()


async def stream_guard(body):
    """Wrapped around a chat answer while it streams, so nothing switches back in the middle of it."""
    with _lock:
        _s["streams"] += 1
    try:
        async for chunk in body:
            yield chunk
    finally:
        with _lock:
            _s["streams"] = max(0, _s["streams"] - 1)
            _s["chat"] = time.time()


def tick(window_open: bool) -> None:
    """Every half minute: back to every tool loaded once the chat has been quiet for a while."""
    with _lock:
        ready = (_s["wanted"] and not _s["all"] and not _s["failed"] and _s["streams"] == 0
                 and window_open and time.time() - _s["chat"] > QUIET)
    if ready:
        enter()


def leave() -> bool:
    """Viper Vision closed: free its models. True when Demi's model was taken out and should come back."""
    with _lock:
        _s["wanted"] = _s["all"] = _s["failed"] = False
        _s["gen"] += 1
        took, _s["took_demi"] = _s["took_demi"], False
        viper_ai._worker.keep_all = False
    viper_ai.unload()
    return took


def wake_demi() -> None:
    """Load Demi's model again in the background (the same quiet warm-up as when Medusa starts)."""
    def work():
        try:
            import asyncio
            import localstudio
            from . import state
            asyncio.run(localstudio._warm_up(os.environ.get("APP_PORT", "7000"), state.OLLAMA_URL + "/v1"))
        except Exception:
            logger.info("Demi's model will load with the next message instead")
    threading.Thread(target=work, name="viper-wake-demi", daemon=True).start()
