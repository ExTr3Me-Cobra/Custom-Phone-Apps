"""Medusa AI Studio settings and small persistent state (data/localstudio.json)."""
from __future__ import annotations

import json
import os
import threading
from pathlib import Path

OLLAMA_URL = os.environ.get("LS_OLLAMA_URL", "http://127.0.0.1:11434").rstrip("/")
MODEL_MAIN = os.environ.get("LS_MODEL_MAIN", "qwen3.6:35b-a3b")      # chat, PowerShell, documents
MODEL_VISION = os.environ.get("LS_MODEL_VISION", "gemma4:26b-a4b")   # pictures, image editor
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


def get_persona(session_id: str) -> dict:
    with _lock:
        p = _load()["personas"].get(str(session_id or ""), {})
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
