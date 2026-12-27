"""Medusa AI Studio settings and small persistent state (data/localstudio.json)."""
from __future__ import annotations

import json
import os
import threading
from pathlib import Path

OLLAMA_URL = os.environ.get("LS_OLLAMA_URL", "http://127.0.0.1:11434").rstrip("/")
MODEL_MAIN = os.environ.get("LS_MODEL_MAIN", "qwen3.6:35b-a3b")      # chat, PowerShell, documents
MODEL_VISION = os.environ.get("LS_MODEL_VISION", "gemma4:26b-a4b")   # pictures, image editor
# Optional "Unfiltered" chat model: an abliterated build of the main model.
# The installer may pull it under one of several tag names; we find it at runtime.
MODEL_UNFILTERED_ENV = os.environ.get("LS_MODEL_UNFILTERED", "").strip()
UNFILTERED_MATCH = "qwen3.6-abliterated"
UNFILTERED_LABEL = "Qwen3.6 35B-A3B Unfiltered"
MODEL_LABELS = {MODEL_MAIN: "Qwen3.6 35B-A3B", MODEL_VISION: "Gemma 4 26B-A4B"}
IDLE_UNLOAD = os.environ.get("LS_KEEP_ALIVE", "30m")
WEB_CALLS_PER_MESSAGE = int(os.environ.get("LS_WEB_CALLS_PER_MESSAGE", "5"))

_lock = threading.Lock()
_cache: dict | None = None


def data_dir() -> Path:
    from src.constants import DATA_DIR
    return Path(DATA_DIR)


def exports_dir() -> Path:
    d = data_dir() / "localstudio_exports"
    d.mkdir(parents=True, exist_ok=True)
    return d


def _path() -> Path:
    return data_dir() / "localstudio.json"


def _load() -> dict:
    global _cache
    if _cache is None:
        try:
            _cache = json.loads(_path().read_text(encoding="utf-8"))
            if not isinstance(_cache, dict):
                _cache = {}
        except (OSError, ValueError):
            _cache = {}
        _cache.setdefault("internet", False)
        _cache.setdefault("unfiltered", False)
        _cache.setdefault("personas", {})
    return _cache


def _save() -> None:
    p = _path()
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(_cache, indent=2, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, p)


def internet_enabled() -> bool:
    with _lock:
        return bool(_load().get("internet"))


def set_internet(on: bool) -> None:
    with _lock:
        _load()["internet"] = bool(on)
        _save()


def unfiltered_enabled() -> bool:
    with _lock:
        return bool(_load().get("unfiltered"))


def set_unfiltered(on: bool) -> None:
    with _lock:
        _load()["unfiltered"] = bool(on)
        _save()


EFFORTS = ("off", "low", "medium", "high")   # how long the chat model thinks before it answers


def effort() -> str:
    with _lock:
        v = str(_load().get("effort") or "low")
    return v if v in EFFORTS else "low"


def set_effort(level: str) -> None:
    if level not in EFFORTS:
        raise ValueError("Unknown effort level")
    with _lock:
        _load()["effort"] = level
        _save()


_unfiltered_found: tuple[str | None, float] = (None, 0.0)


def unfiltered_model(refresh: bool = False) -> str | None:
    """The installed tag of the unfiltered model, or None if it is not installed."""
    global _unfiltered_found
    import time
    import urllib.request
    found, when = _unfiltered_found
    if not refresh and when and time.time() - when < 60:
        return found
    name = None
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(OLLAMA_URL + "/api/tags", timeout=5) as r:
            models = [m.get("name") or m.get("model") or "" for m in json.loads(r.read() or b"{}").get("models", [])]
        if MODEL_UNFILTERED_ENV and MODEL_UNFILTERED_ENV in models:
            name = MODEL_UNFILTERED_ENV
        else:
            name = next((m for m in models if UNFILTERED_MATCH in m.lower()), None)
    except Exception:
        return found
    _unfiltered_found = (name, time.time())
    if name:
        MODEL_LABELS[name] = UNFILTERED_LABEL
    return name


def get_persona(session_id: str) -> dict:
    with _lock:
        all_p = _load().get("personas")
        p = all_p.get(str(session_id or ""), {}) if isinstance(all_p, dict) else {}
        p = p if isinstance(p, dict) else {}
        return {"personality": str(p.get("personality") or ""), "rules": str(p.get("rules") or "")}


def set_persona(session_id: str, personality: str, rules: str) -> None:
    sid = str(session_id or "").strip()
    if not sid:
        raise ValueError("No chat selected")
    with _lock:
        personas = _load()["personas"]
        personality, rules = personality.strip()[:6000], rules.strip()[:6000]
        if personality or rules:
            personas[sid] = {"personality": personality, "rules": rules}
        else:
            personas.pop(sid, None)
        _save()


def endpoint() -> dict | None:
    """The Ollama endpoint record Odysseus knows us by: {"id", "base_url"}."""
    with _lock:
        ep = _load().get("endpoint")
        return dict(ep) if isinstance(ep, dict) and ep.get("id") else None


def set_endpoint(ep_id: str, base_url: str) -> None:
    with _lock:
        _load()["endpoint"] = {"id": str(ep_id), "base_url": str(base_url)}
        _save()
