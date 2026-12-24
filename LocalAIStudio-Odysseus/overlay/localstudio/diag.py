"""Diagnostic log: a detailed record of what the app did, kept on this PC for troubleshooting.

Nothing here is sent anywhere. The log sits in the app's data folder until the user presses
"Copy diagnostic log" in Settings, which puts it on the clipboard and empties it.

Size: the log is written in two halves. When the newer half reaches HALF_BYTES it becomes the
older half and the previous older half is dropped. So the log never grows past 2 x HALF_BYTES,
and the most recent HALF_BYTES of history (hours of normal use) is always complete: something
that just happened is never cut off.
"""
from __future__ import annotations

import json
import logging
import os
import platform
import subprocess
import sys
import threading
import time
from pathlib import Path

HALF_BYTES = 3 * 1024 * 1024        # each half; the whole log tops out at about 6 MB
ENTRY_CHARS = 24000                 # one entry is never longer than this
COPY_CHARS = 400000                 # what one Copy hands over (the newest part), so it can be pasted

_lock = threading.RLock()
_busy = threading.local()
_dir: Path | None = None
_seen: dict[str, float] = {}        # text already in the log: fingerprint -> when it was written
_new_began = time.time()            # when the newer half was started
_old_began = time.time()            # when the older half was started; anything before this is gone


def _once(text: str, limit: int, what: str = "text") -> str:
    """Long text goes into the log in full once. After that, while the full copy is still in the
    log, later mentions are a one-line pointer to it instead of a second copy."""
    text = str(text or "")
    if len(text) < 200:
        return text
    import hashlib
    key = hashlib.sha1(text.strip().encode("utf-8", "replace")).hexdigest()[:10]
    with _lock:
        when = _seen.get(key)
        if when is not None and when >= _old_began:
            start = " ".join(text[:70].split())
            return f"(same {what} as id {key} above, {len(text)} characters, starts: {start}...)"
        if len(text) <= limit:              # only a complete copy counts as "already in the log"
            _seen[key] = time.time()
            if len(_seen) > 4000:
                for k in sorted(_seen, key=_seen.get)[:1000]:
                    _seen.pop(k, None)
    return f"(id {key}) " + _clip(text, limit)
_started = time.time()


def _folder() -> Path:
    global _dir
    if _dir is None:
        from . import state
        _dir = state.data_dir() / "diagnostics"
        _dir.mkdir(parents=True, exist_ok=True)
    return _dir


def _new() -> Path:
    return _folder() / "diag-new.log"


def _old() -> Path:
    return _folder() / "diag-old.log"


def web_log() -> Path:
    """The web helper's own notes: which searches and pages worked or failed, and why.
    The helper is a separate program, so it writes its own small file here."""
    return _folder() / "web-helper.log"


def _clip(value, limit: int = 4000) -> str:
    text = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False, default=str)
    if len(text) > limit:
        text = text[: limit * 2 // 3] + f" ...[{len(text) - limit} characters left out]... " + text[-limit // 3:]
    return text


def write(kind: str, text, **fields) -> None:
    """Add one entry. Never raises and never logs about itself."""
    if getattr(_busy, "on", False):
        return
    _busy.on = True
    try:
        stamp = time.strftime("%Y-%m-%d %H:%M:%S") + f".{int(time.time() * 1000) % 1000:03d}"
        extra = " ".join(f"{k}={_clip(v, 600)}" for k, v in fields.items() if v is not None)
        line = f"{stamp} [{kind}] {extra + ' | ' if extra else ''}{_clip(text, ENTRY_CHARS)}\n"
        data = line.encode("utf-8", "replace")
        with _lock:
            new = _new()
            try:
                if new.exists() and new.stat().st_size + len(data) > HALF_BYTES:
                    os.replace(new, _old())
                    global _new_began, _old_began
                    _old_began, _new_began = _new_began, time.time()
            except OSError:
                pass
            with open(new, "ab") as f:
                f.write(data)
    except Exception:
        pass
    finally:
        _busy.on = False


class _Handler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        # Medusa has no email, and the app says so twice a minute. Hundreds of those lines
        # buried everything else in the log.
        if record.name == "routes.email.email_helpers" and "not configured" in str(record.msg):
            return
        try:
            msg = record.getMessage()
            if record.exc_info:
                msg += "\n" + logging.Formatter().formatException(record.exc_info)
            write("log", msg, level=record.levelname, source=record.name)
        except Exception:
            pass


def install_logging() -> None:
    root = logging.getLogger()
    if any(isinstance(h, _Handler) for h in root.handlers):
        return
    handler = _Handler(level=logging.DEBUG)
    root.addHandler(handler)
    if root.level == logging.NOTSET or root.level > logging.INFO:
        root.setLevel(logging.INFO)
    for name in ("localstudio", "src.llm_core", "src.agent_loop", "src.tool_execution"):
        logging.getLogger(name).setLevel(logging.DEBUG)
    write("start", f"Medusa started. Python {sys.version.split()[0]} on {platform.platform()}. pid {os.getpid()}")
    threading.Thread(target=lambda: write("system", snapshot()), daemon=True).start()


# ---- what the engine was asked ---------------------------------------------------------------

def engine_request(payload: dict) -> None:
    try:
        import hashlib
        messages = payload.get("messages") or []
        rows = []
        for i, m in enumerate(messages):
            c = m.get("content")
            if isinstance(c, list):
                parts = [p.get("text", "") if p.get("type") == "text" else f"<{p.get('type')}>" for p in c if isinstance(p, dict)]
                c = " ".join(parts)
            c = str(c or "")
            role = m.get("role")
            calls = [((t.get("function") or {}).get("name"), (t.get("function") or {}).get("arguments")) for t in (m.get("tool_calls") or [])]
            if role == "system":
                body = _once(c, 16000, "instructions")
            else:
                body = _once(c, 12000, "message")
            rows.append(f"  {i:>2} {role} [{len(c)}]{' calls ' + _clip(calls, 1500) if calls else ''}: {body}")
        tools = [((t.get("function") or {}).get("name")) for t in (payload.get("tools") or [])]
        settings = {k: payload.get(k) for k in ("model", "temperature", "top_p", "top_k", "presence_penalty", "max_tokens",
                                                "reasoning_effort", "think", "stream", "tool_choice", "keep_alive") if k in payload}
        total = sum(len(str(m.get("content") or "")) for m in messages)
        write("engine-request", f"{json.dumps(settings, default=str)} messages={len(messages)} characters={total} "
                                f"tools({len(tools)})={','.join(str(t) for t in tools)}\n" + "\n".join(rows))
    except Exception as e:
        write("engine-request", f"(could not be recorded: {e})")


def engine_error(what) -> None:
    """The engine failed mid-reply: record it with the state of the engine at that moment."""
    write("ENGINE-ERROR", what)

    def later():
        write("engine-state-at-error", engine_state())
        write("engine-log-at-error", ollama_log_tail(120))
    threading.Thread(target=later, daemon=True).start()


# ---- what the chat window was sent (the reply itself, as it streams) ---------------------------

_STREAMED = ("delta", "thinking", "reasoning", "token", "chunk")
_SKIP_KEYS = ("screenshot", "screenshots", "images", "image", "frames", "previews")


async def watch_stream(source, label: str = "chat"):
    """Pass a reply stream through untouched while recording it: every event, and the full reply
    text the moment the stream ends, however it ends (finished, failed, or stopped by the user)."""
    began = time.time()
    first_text = None
    reply: list[str] = []
    side: dict[str, list[str]] = {}
    counts: dict[str, int] = {}
    pending = ""
    final: dict[str, str] = {}
    ended = "cut off before the end (stopped, window closed, or a crash)"
    write("reply-start", f"{label}: reply stream opened")

    def take(line: str) -> None:
        nonlocal first_text
        if line.startswith("event:"):
            write("reply-event", line.strip())
            return
        if not line.startswith("data:"):
            return
        raw = line[5:].strip()
        if raw == "[DONE]":
            counts["[DONE]"] = counts.get("[DONE]", 0) + 1
            return
        try:
            d = json.loads(raw)
        except Exception:
            write("reply-event", "unreadable line: " + raw[:1500])
            return
        if not isinstance(d, dict):
            return
        kind = str(d.get("type") or "")
        piece = next((d[k] for k in ("content", "delta", "text") if isinstance(d.get(k), str)), None)
        counts[kind or "text"] = counts.get(kind or "text", 0) + 1
        if not kind:
            if piece:
                if first_text is None:
                    first_text = time.time() - began
                reply.append(piece)
            elif d:
                write("reply-event", {k: v for k, v in d.items() if k not in _SKIP_KEYS})
            return
        if piece is not None and any(w in kind for w in _STREAMED):
            side.setdefault(kind, []).append(piece)
            return
        shown = {k: v for k, v in d.items() if k not in _SKIP_KEYS}
        if kind == "final_response" and isinstance(d.get("content"), str):
            final["text"] = d["content"]           # written once at the end, not twice
            shown["content"] = f"({len(d['content'])} characters, see the reply entry below)"
        for k in ("output", "content"):
            if isinstance(shown.get(k), str):
                shown[k] = _once(shown[k], 12000, "text")
        if kind in ("tool_routing_audit", "turn_contract") and counts[kind] > 1:
            shown = _clip(shown, 500)          # the same long tool list every round: once in full is enough
        write("reply-event", shown, type=kind)

    try:
        async for chunk in source:
            try:
                pending += chunk.decode("utf-8", "replace") if isinstance(chunk, (bytes, bytearray)) else str(chunk)
                *lines, pending = pending.split("\n")
                for line in lines:
                    take(line.rstrip("\r"))
            except Exception as e:
                write("reply-event", f"(a piece could not be recorded: {e})")
            yield chunk
        ended = "finished"
    except BaseException as e:
        ended = f"broke off: {e!r}"
        raise
    finally:
        try:
            if pending.strip():
                take(pending)
            for kind, parts in side.items():
                write("reply-" + kind[:20], "".join(parts))
            text = "".join(reply)
            if d_final := final.get("text"):
                if d_final.strip() != text.strip():
                    write("reply-final", _once(d_final, 20000, "reply"))
            size_ = len(text)
            text = _once(text, 20000, "reply") if text else text
            write("REPLY", text if text else "(no reply text was sent to the window)", ended=ended,
                  seconds=round(time.time() - began, 1),
                  first_text_after=None if first_text is None else round(first_text, 1),
                  characters=size_, events=json.dumps(counts))
        except Exception:
            pass


# ---- snapshots ------------------------------------------------------------------------------

def _run(cmd: list[str], timeout: float = 8.0) -> str:
    try:
        flags = 0x08000000 if sys.platform == "win32" else 0   # no console window
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, creationflags=flags)
        return (out.stdout or out.stderr or "").strip()
    except Exception as e:
        return f"(not available: {e})"


def engine_state() -> str:
    from . import router
    parts = []
    for path in ("/api/version", "/api/ps"):
        try:
            parts.append(f"{path}: {_clip(router._ollama(path, timeout=5), 3000)}")
        except Exception as e:
            parts.append(f"{path}: NOT ANSWERING ({e})")
    try:
        free = router.free_ram_bytes()
        parts.append(f"free memory: {free / 1024 ** 3:.1f} GB" if free else "free memory: unknown")
    except Exception:
        pass
    try:
        # Appearance only: colours, font and snake settings, as the window last reported them.
        from . import state as _state
        look = json.loads((_state.data_dir() / "look.json").read_text(encoding="utf-8"))
        parts.append("look, snakes: " + json.dumps(look.get("snakes") or {}, sort_keys=True))
        parts.append("look, colours: " + json.dumps(look.get("vars") or {}, sort_keys=True) + " | font: " + str(look.get("font") or "")[:120])
    except Exception:
        parts.append("look: not reported yet")
    try:
        from localstudio import search_service
        parts.append(search_service.report())
    except Exception:
        pass
    try:
        import shutil
        parts.append("ffmpeg (for videos): " + (shutil.which("ffmpeg") or "NOT FOUND") + " | ffprobe: " + (shutil.which("ffprobe") or "NOT FOUND"))
    except Exception:
        pass
    parts.append("graphics card: " + _run(["nvidia-smi", "--query-gpu=name,memory.used,memory.total,utilization.gpu,temperature.gpu",
                                          "--format=csv,noheader"]))
    return "\n".join(parts)


def ollama_log_tail(lines: int = 200) -> str:
    base = os.environ.get("LOCALAPPDATA") or ""
    for path in ([Path(base) / "Ollama" / "server.log"] if base else []) + [Path.home() / ".ollama" / "logs" / "server.log"]:
        try:
            if path.is_file():
                with open(path, "rb") as f:
                    f.seek(0, 2)
                    size = f.tell()
                    f.seek(max(0, size - 200_000))
                    text = f.read().decode("utf-8", "replace")
                return f"{path} (last {lines} lines)\n" + "\n".join(text.splitlines()[-lines:])
        except Exception as e:
            return f"(engine log could not be read: {e})"
    return "(engine log not found)"


def snapshot() -> str:
    from . import state
    parts = [f"app uptime: {int(time.time() - _started)} s", f"system: {platform.platform()} | {platform.processor()}",
             f"python: {sys.version.split()[0]}"]
    try:
        import re
        page = (Path(__file__).resolve().parents[1] / "static" / "index.html").read_text(encoding="utf-8", errors="replace")
        v = re.search(r"\?v=(\d)(\d\d)\b", page)
        parts.append(f"Medusa version: {v.group(1)}.{v.group(2)}" if v else "Medusa version: unknown")
    except Exception:
        pass
    try:
        parts.append(f"switches: internet={state.internet_enabled()} unfiltered={state.unfiltered_enabled()} effort={state.effort()} "
                     f"models={state.MODEL_MAIN},{state.MODEL_VISION} unfiltered_model={state.unfiltered_model()}")
    except Exception as e:
        parts.append(f"switches: ({e})")
    parts.append("engine settings: " + " ".join(f"{k}={v}" for k, v in sorted(os.environ.items()) if k.startswith(("OLLAMA_", "LS_"))))
    parts.append(engine_state())
    try:
        import shutil
        usage = shutil.disk_usage(str(state.data_dir()))
        parts.append(f"disk free: {usage.free / 1024 ** 3:.1f} GB of {usage.total / 1024 ** 3:.0f} GB")
    except Exception:
        pass
    return "\n".join(parts)


# ---- copy and clear -------------------------------------------------------------------------

def size() -> int:
    total = 0
    for p in (_old(), _new()):
        try:
            total += p.stat().st_size
        except OSError:
            pass
    return total


def _hide_name(text: str) -> str:
    """Swap the Windows user name for <user>, so the copied log does not carry it."""
    try:
        home = str(Path.home())
        name = Path.home().name
        text = text.replace(home, str(Path(home).parent / "<user>")).replace(home.replace("\\", "\\\\"), "<user-folder>")
        if len(name) >= 3:
            import re
            text = re.sub(r"(?i)(?<![A-Za-z0-9])" + re.escape(name) + r"(?![A-Za-z0-9])", "<user>", text)
    except Exception:
        pass
    return text


def collect(clear: bool, everything: bool = False) -> dict:
    """The newest part of the log plus a fresh snapshot, ready for the clipboard."""
    head = "MEDUSA DIAGNOSTIC LOG, copied " + time.strftime("%Y-%m-%d %H:%M:%S") + "\n\n== RIGHT NOW ==\n" + snapshot()
    engine = "\n\n== ENGINE LOG (Ollama) ==\n" + ollama_log_tail(150)
    with _lock:
        body = ""
        for p in (_old(), _new()):
            try:
                body += p.read_text(encoding="utf-8", errors="replace")
            except OSError:
                pass
        try:
            helper = web_log().read_text(encoding="utf-8", errors="replace")[-60000:]
        except OSError:
            helper = ""
        total = len(body)
        left_out = 0 if everything else max(0, total - COPY_CHARS)
        if left_out:
            body = body[left_out:]
            body = body[body.find("\n") + 1:]
        if clear:
            for p in (_old(), _new(), web_log()):
                try:
                    p.unlink()
                except OSError:
                    pass
            _seen.clear()
    note = f" (the {left_out} oldest characters were left out to keep this pasteable)" if left_out else ""
    text = _hide_name(head + engine + "\n\n== WEB HELPER, what each search and page did ==\n" + (helper or "(nothing)\n")
                      + f"\n\n== APP LOG, oldest first{note} ==\n" + body)
    if clear:
        write("start", "Diagnostic log copied and cleared.")
    return {"text": text, "characters": len(text), "cleared": bool(clear)}
