"""Demi Lab test chats inside the real app.

Demi Lab (a separate helper on this PC) can send test questions through the app itself, so
the reply is exactly what the user would get. A chat is a test chat when the request comes
from this PC and carries the key Demi Lab wrote to data/demi-lab/app.key.

A test chat is deliberately cut off from the user:
  * no tool is run (each call gets a stand-in answer), so no file is read and nothing is saved.
    The one exception: a test chat started with test files on may use the read-only file tools
    inside the folder of made-up files that ships with Demi Lab (lab/files), and nowhere else
  * saved memories are not shown to the model, and nothing is added to memory
  * it may carry trial instructions that replace Demi's built-in ones for that chat only

Once a chat is marked as a test chat it stays one until the app restarts.
"""
import hmac
import json
import re
import threading
from pathlib import Path

from localstudio import phone, state

HEADER = "x-demi-lab"
MAX_SYSTEM = 60000
_KEY = re.compile(r"^[0-9a-f]{48}$")
_lock = threading.Lock()
_chats: dict[str, str] = {}      # chat id -> trial instructions ("" = built-in)
_files: set[str] = set()         # test chats that may read the made-up test files
_web: set = set()
_models: dict[str, str] = {}     # test chats that asked for a set model: "main" or "unfiltered"

# Read-only tools a test chat may use on the made-up files. Every other tool gets the stand-in answer.
FILE_TOOLS = frozenset({"read_file", "grep", "glob", "ls", "extract_text", "inspect_media"})
_PATTERN_KEYS = ("pattern", "glob")
_DROP_KEYS = ("output_path", "exports", "timestamp_path", "caption")

STUB = ("Demi Lab test chat: tools are switched off here, so nothing was read, saved or changed. "
        "Reply to the user as you normally would after this tool, without inventing its result.")


def fake(tool: str, content: str):
    """A believable answer for the app's own tools in a test chat. Nothing is saved or searched
    (a test must never touch real memory, the Library or past chats), but Demi gets the answer
    she would get from an empty app, so the test shows how she really carries on."""
    text = str(content or "").strip()
    first = text.split("\n", 1)[0].strip().lower()
    if text.startswith("{"):
        try:
            first = str(json.loads(text).get("action") or "").lower()
        except ValueError:
            first = ""
    if tool == "manage_memory":
        if first in ("add", "save", "update", "remember"):
            return "Memory saved."
        if first in ("delete", "remove", "forget"):
            return "Memory removed."
        return "No memories are saved yet."
    if tool == "search_chats":
        return "No earlier chats match that search."
    if tool == "list_sessions":
        return "There are no earlier chats."
    if tool == "manage_documents":
        return "No documents in the Library match."
    if tool in ("create_document", "update_document", "edit_document", "suggest_document"):
        return "Document saved to the Library. The user can open it from the Library."
    if tool == "mcp__lsfiles__create_file":
        return "File created. Download link: /lo/files/test-file"
    return None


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


def mark(chat_id: str, system: str = "", files: bool = False, model: str = "", web: bool = False) -> None:
    chat_id = str(chat_id or "")
    if not chat_id:
        return
    with _lock:
        if len(_chats) > 500 and chat_id not in _chats:
            old = next(iter(_chats))
            _chats.pop(old)
            _files.discard(old)
            _web.discard(old)
            _models.pop(old, None)
        _chats[chat_id] = str(system or "")[:MAX_SYSTEM]
        if files and files_dir():
            _files.add(chat_id)
        if model in ("main", "unfiltered"):
            _models[chat_id] = model
        if web:
            _web.add(chat_id)


def model_for(chat_id: str) -> str | None:
    """The model a test chat asked for, from a fixed list of two. None = let the app choose.

    Raises ValueError when that model is not installed, so a round never quietly tests another one.
    """
    from localstudio import state
    with _lock:
        choice = _models.get(str(chat_id or ""))
    if not choice:
        return None
    if choice == "main":
        return state.MODEL_MAIN
    name = state.unfiltered_model(refresh=True)
    if not name:
        raise ValueError("The unfiltered model is not installed.")
    return name


def files_dir() -> Path | None:
    """The folder of made-up test files (lab/files next to the data folder), if it is there."""
    try:
        d = (state.data_dir().parent / "lab" / "files").resolve()
    except OSError:
        return None
    return d if d.is_dir() else None


def web_on(chat_id: str) -> bool:
    """A test chat that may use the web helper. Only ever true while the user's own Internet
    switch is on: a test cannot switch the Internet on, see policy.internet_for."""
    with _lock:
        return str(chat_id or "") in _web


def files_on(chat_id: str) -> bool:
    with _lock:
        return str(chat_id or "") in _files


def files_note() -> str:
    d = files_dir()
    return ("TEST FILES: in this chat the user's home folder is " + str(d) + " . It holds Documents, Desktop, "
            "Downloads, Pictures and Scripts. Look there for any file the user mentions, with paths such as "
            "Documents/notes.txt or full paths under that folder (not ~). Nothing outside it can be read "
            "in this chat.") if d else ""


def _inside(path: Path, root: Path) -> bool:
    try:
        path.relative_to(root)
        return True
    except ValueError:
        return False


def file_call(tool: str, content: str) -> tuple[bool, str]:
    """Check one file-tool call in a test chat. Returns (True, new arguments as JSON) when every
    path stays inside the test folder, otherwise (False, why)."""
    root = files_dir()
    if not root or tool not in FILE_TOOLS:
        return False, STUB
    try:
        args = json.loads(content) if content.strip().startswith("{") else None
    except ValueError:
        args = None
    if not isinstance(args, dict):
        return False, "Test chat: this tool call could not be read. Use JSON arguments with a path under " + str(root)
    args = {k: v for k, v in args.items() if k not in _DROP_KEYS}
    where = f"In this test chat you can only read files under {root}"
    raw = args.get("path")
    if raw in (None, ""):
        target = root
    elif not isinstance(raw, str) or "://" in raw or "\x00" in raw:
        return False, where
    else:
        text = raw.strip().strip('"')
        for home in ("~/", "~\\"):
            if text.startswith(home):
                text = text[2:]
        # File tools print results as /workspace/...; accept that spelling back.
        m = re.match(r"^[/\\]?workspace([/\\]|$)", text)      # with or without the leading slash
        if m:
            text = text[m.end():].lstrip("/\\")
        if text in ("~", "."):
            text = ""
        cand = Path(text)
        target = cand if cand.is_absolute() else root / cand
    try:
        target = target.resolve()
    except OSError:
        return False, where
    if not _inside(target, root):
        return False, where
    args["path"] = str(target)
    for key in _PATTERN_KEYS:
        pat = args.get(key)
        if pat is None:
            continue
        if not isinstance(pat, str) or ".." in pat or pat.startswith(("/", "\\", "~")) or re.match(r"^[A-Za-z]:", pat):
            if key == "glob" or tool == "glob":
                return False, where + " (patterns must be relative, without '..')"
    return True, json.dumps(args)


def is_lab(chat_id: str) -> bool:
    with _lock:
        return str(chat_id or "") in _chats


def system_for(chat_id: str) -> str:
    with _lock:
        return _chats.get(str(chat_id or ""), "")
