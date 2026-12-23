"""Demi Lab test chats inside the real app.

Demi Lab (a separate helper on this PC) can send test questions through the app itself, so
the reply is exactly what the user would get. A chat is a test chat when the request comes
from this PC and carries the key Demi Lab wrote to data/demi-lab/app.key.

A test chat is deliberately cut off from the user:
  * no tool is run (each call gets a stand-in answer), so no file is read and nothing is saved
  * saved memories are not shown to the model, and nothing is added to memory
  * it may carry trial instructions that replace Demi's built-in ones for that chat only

Once a chat is marked as a test chat it stays one until the app restarts.
"""
import hmac
import re
import threading

from localstudio import phone, state

HEADER = "x-demi-lab"
MAX_SYSTEM = 60000
_KEY = re.compile(r"^[0-9a-f]{48}$")
_lock = threading.Lock()
_chats: dict[str, str] = {}      # chat id -> trial instructions ("" = built-in)

STUB = ("Demi Lab test chat: tools are switched off here, so nothing was read, saved or changed. "
        "Reply to the user as you normally would after this tool, without inventing its result.")


def _key() -> str:
    try:
        text = (state.data_dir() / "demi-lab" / "app.key").read_text(encoding="ascii").strip()
    except (OSError, ValueError):
        return ""
    return text if _KEY.match(text) else ""


def claims(request) -> bool:
    return HEADER in request.headers


def valid(request) -> bool:
    key = _key()
    sent = (request.headers.get(HEADER) or "").strip()
    return bool(key) and not phone.is_remote(request) and hmac.compare_digest(sent, key)


def mark(chat_id: str, system: str = "") -> None:
    chat_id = str(chat_id or "")
    if not chat_id:
        return
    with _lock:
        if len(_chats) > 500 and chat_id not in _chats:
            _chats.pop(next(iter(_chats)))
        _chats[chat_id] = str(system or "")[:MAX_SYSTEM]


def is_lab(chat_id: str) -> bool:
    with _lock:
        return str(chat_id or "") in _chats


def system_for(chat_id: str) -> str:
    with _lock:
        return _chats.get(str(chat_id or ""), "")
