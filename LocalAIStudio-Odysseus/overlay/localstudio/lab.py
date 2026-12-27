"""Demi Lab test chats inside the real app.

Demi Lab (a separate helper on this PC) can send test questions through the app itself, so
the reply is exactly what the user would get. A chat is a test chat when the request comes
from this PC and carries the key Demi Lab wrote to data/demi-lab/app.key.

A test chat is deliberately cut off from the user:
  * no tool is run (each call gets a stand-in answer), so no file is read and nothing is saved.
    The one exception: a test chat started with test files on may use the read-only file tools
    inside the folder of made-up files that ships with Demi Lab (lab/files), and nowhere else
  * saved memories are not shown to the model, and nothing is added to memory
    The second exception, which the user agreed to: a test chat started with "real" on may use
    the real memory and Library tools, but only on entries that carry LABEL. Whatever it saves
    gets the label, it can only see, change or delete labelled entries (the user's own entries
    are filtered out of every list before Demi sees it), and cleanup() deletes every labelled
    entry before and after the run. Past chats stay a stand-in.
    The third exception: a test chat started as a picture test may really run Demi's picture tool,
    but only on the one stock picture Demi Lab opened for it (lab/stock, pictures that ship with
    Demi Lab). Whatever picture or file the model names, the call is pointed at that picture; the
    user's pictures, files and Viper Vision window are never touched.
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
_warm: set = set()               # the startup warm-up chat: Internet wording as the switch says, but no tool ever runs
_real: set = set()               # test chats that may use real memory and the Library, labelled entries only

LABEL = "[DEMI LAB TEST]"
REAL_TOOLS = frozenset({"manage_memory", "create_document", "manage_documents",
                        "edit_document", "update_document", "suggest_document"})
ONLY_LABELLED = ("In this test chat you can only change entries marked " + LABEL + ". That one is not marked, "
                 "so nothing was changed.")
_models: dict[str, str] = {}     # test chats that asked for a set model: "main" or "unfiltered"
_viper: set = set()              # test chats that may really edit the lab's own test picture
_pic = {"token": "", "s": None, "name": ""}      # the one stock picture a picture test has open

# Read-only tools a test chat may use on the made-up files. Every other tool gets the stand-in answer.
FILE_TOOLS = frozenset({"read_file", "grep", "glob", "ls", "extract_text", "inspect_media", "mcp__lskit__table"})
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
    if tool == "mcp__lsviper__edit_picture":
        return "Done (test chat: no picture was touched). The change shows in Viper Vision now."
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


def mark(chat_id: str, system: str = "", files: bool = False, model: str = "", web: bool = False,
         real: bool = False, warm: bool = False, viper: bool = False) -> bool:
    chat_id = str(chat_id or "")
    if not chat_id:
        return False
    with _lock:
        if len(_chats) > 5000 and chat_id not in _chats:
            return False            # never forget an old test chat (it would turn into an ordinary one): refuse new ones
        _chats[chat_id] = str(system or "")[:MAX_SYSTEM]
        if files and files_dir():
            _files.add(chat_id)
        if model in ("main", "unfiltered"):
            _models[chat_id] = model
        if web:
            _web.add(chat_id)
        if real:
            _real.add(chat_id)
        if warm:
            _warm.add(chat_id)
        if viper:
            _viper.add(chat_id)
    return True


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


def warm_only(chat_id: str) -> bool:
    """The startup warm-up chat. It gets the same instructions and tool list as a real chat
    (so the engine can reuse what it read), but none of its tool calls run, the web helper included."""
    with _lock:
        return str(chat_id or "") in _warm


# ---- picture tests ----------------------------------------------------------------------------------------
# A picture test lets Demi's picture tool really run, but only on one of the stock pictures that come with
# Demi Lab (lab/stock). The picture is opened by the lab itself, belongs to no Viper Vision window, and is
# the only picture the tool can reach from a test chat: whatever picture the model names, the call is
# pointed at the lab's own one. The user's pictures and files are never opened.

def stock_dir() -> Path | None:
    try:
        d = (state.data_dir().parent / "lab" / "stock").resolve()
    except OSError:
        return None
    return d if d.is_dir() else None


def viper_on(chat_id: str) -> bool:
    with _lock:
        return str(chat_id or "") in _viper


def open_picture(name: str):
    """Open one stock picture for a test. Only a plain file name inside lab/stock is accepted."""
    import re
    import secrets
    from . import viper
    d = stock_dir()
    name = str(name or "")
    if not d or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,40}\.(?:jpg|png)", name):
        raise ValueError("That is not one of Demi Lab's stock pictures.")
    f = (d / name).resolve()
    if f.parent != d or not f.is_file() or f.stat().st_size > 8_000_000:
        raise ValueError("That is not one of Demi Lab's stock pictures.")
    img, fmt, exif, icc = viper.decode(f.read_bytes())
    s = viper.Session(img, name, fmt, None, icc)
    with _lock:
        _pic.update(token=secrets.token_hex(16), s=s, name=name)
    return s


def picture(token: str | None = None):
    """The test picture that is open (when a token is given, only if it is the right one)."""
    with _lock:
        if _pic["s"] is None or (token is not None and token != _pic["token"]):
            return None
        return _pic["s"]


def close_picture() -> None:
    with _lock:
        _pic.update(token="", s=None, name="")


def viper_call(content: str):
    """The picture tool's arguments for a picture test: the steps as the model gave them, always on the
    lab's own picture. A file path or another picture the model names is dropped."""
    with _lock:
        token = _pic["token"] if _pic["s"] is not None else ""
    if not token:
        return False, "Demi Lab test chat: no test picture is open, so nothing was edited."
    try:
        args = json.loads(str(content or "{}"))
    except ValueError:
        args = {}
    if not isinstance(args, dict):
        args = {}
    keep = {k: v for k, v in args.items() if k not in ("picture", "format")}     # the steps, however they were sent
    return True, json.dumps({**keep, "picture": "lab:" + token})


def real_on(chat_id: str) -> bool:
    with _lock:
        return str(chat_id or "") in _real


def _labelled(text) -> bool:
    return str(text or "").lstrip().startswith(LABEL)


def _label(text) -> str:
    text = str(text or "").strip()
    return text if _labelled(text) else (LABEL + " " + text).strip()


def _memory_store():
    from src import ai_interaction
    return ai_interaction._memory_manager, ai_interaction._memory_vector


def _test_memory_ids() -> list:
    mgr, _ = _memory_store()
    return [str(m.get("id") or "") for m in (mgr.load_all_for_update() if mgr else []) if _labelled(m.get("text"))]


def _test_doc_ids() -> list:
    from core.database import SessionLocal, Document
    db = SessionLocal()
    try:
        return [str(d.id) for d in db.query(Document).filter(Document.title.like(LABEL.replace("[", "\\[") + "%", escape="\\")).all()
                if _labelled(d.title)]
    finally:
        db.close()


def _is_test_id(value, ids) -> bool:
    value = str(value or "").strip().lstrip("#").replace("memory-", "")
    return len(value) >= 6 and any(i == value or i.startswith(value) for i in ids)


def real_call(tool: str, content: str):
    """Check one memory or Library call in a "real" test chat.

    Returns ("run", arguments, filter) to run the real tool with these arguments, or
    ("say", text, None) to answer without running anything. filter=True means the tool's answer
    lists entries: only_labelled() must be applied to it before Demi sees it.

    Arguments reach this point as text: memory calls as lines (action, then its values), a new
    document as title, optional format, content. Library calls as JSON.
    """
    raw = str(content or "")
    text = raw.strip()
    try:
        if tool == "manage_memory":
            if text.startswith("{"):
                a = json.loads(text)
                lines = [str(a.get("action") or "")]
                if lines[0] in ("edit", "delete"):
                    lines.append(str(a.get("memory_id") or a.get("id") or ""))
                if lines[0] in ("add", "edit", "search"):
                    lines.append(str(a.get("text") or a.get("value") or a.get("content") or "").replace("\n", " "))
                if lines[0] in ("add", "list") and a.get("category"):
                    lines.append(str(a.get("category")))
            else:
                lines = text.split("\n")
            action = lines[0].strip().lower() if lines else ""
            if action == "add":
                if len(lines) < 2 or not lines[1].strip():
                    return "say", "Nothing to remember was given.", None
                lines[1] = _label(lines[1])
                return "run", "\n".join(lines), False
            if action in ("list", "search"):
                return "run", "\n".join(lines), True
            if action in ("edit", "delete"):
                if len(lines) < 2 or not _is_test_id(lines[1], _test_memory_ids()):
                    return "say", ONLY_LABELLED, None
                if action == "edit":
                    if len(lines) < 3 or not lines[2].strip():
                        return "say", "No new text was given.", None
                    lines[2] = _label(lines[2])
                return "run", "\n".join(lines), False
            return "say", STUB, None
        if tool == "create_document":
            head, sep, rest = raw.lstrip("\n").partition("\n")
            # The Library takes a page's title from its <title> tag when there is one: label that too.
            rest = re.sub(r"(?i)(<title[^>]*>)\s*(?!" + re.escape(LABEL) + ")", lambda m: m.group(1) + LABEL + " ", rest, count=1)
            head = re.sub(r"(?i)(<title[^>]*>)\s*(?!" + re.escape(LABEL) + ")", lambda m: m.group(1) + LABEL + " ", head, count=1)
            return "run", _label(head or "Untitled") + sep + rest, False
        if tool == "manage_documents":
            a = json.loads(text) if text.startswith("{") else {"action": text.split("\n", 1)[0]}
            action = str(a.get("action") or "").strip().lower()
            if action in ("list", "search", "find"):
                return "run", raw, True
            if action in ("read", "view", "open", "get", "delete", "remove"):
                if not _is_test_id(a.get("document_id") or a.get("id"), _test_doc_ids()):
                    return "say", ONLY_LABELLED, None
                return "run", raw, False
            return "say", STUB, None
        # edit_document, update_document, suggest_document carry no document id: they work on
        # the open document, which must be one this test made.
        from src.agent_tools import document_tools
        if not _is_test_id(document_tools.get_active_document(), _test_doc_ids()):
            return "say", "No test document is open in this chat. Create one first with create_document.", None
        return "run", raw, False
    except Exception:
        return "say", STUB, None


def only_labelled(tool: str, output) -> str:
    """Keep only the labelled entries of a list answer, so the user's own memories and
    documents never reach a test chat (and from there the test results)."""
    kept = [line for line in str(output or "").splitlines() if LABEL in line]
    if not kept:
        return "No memories are saved yet." if tool == "manage_memory" else "No documents found."
    what = "Memory" if tool == "manage_memory" else "Documents"
    return f"{what}: {len(kept)} saved " + ("entries" if len(kept) != 1 else "entry") + ".\n" + "\n".join(kept)


def filter_listing(tool: str, result):
    """A list answer with everything unlabelled removed, whatever shape the tool answered in.
    Text keeps only its labelled lines, lists keep only their labelled items, and anything
    else that could carry the user's own entries is dropped."""
    if not isinstance(result, dict):
        return {"output": only_labelled(tool, result), "exit_code": 0}
    if result.get("error"):
        return {"error": "The list could not be read.", "exit_code": 1}
    text = ""
    clean = {"exit_code": 0}
    for key, value in result.items():
        if isinstance(value, str):
            if LABEL in value and not text:
                text = value
        elif isinstance(value, list):
            clean[key] = [item for item in value if LABEL in json.dumps(item, ensure_ascii=False, default=str)]
        if key == "action" and isinstance(value, str) and len(value) < 20:
            clean[key] = value      # the app looks for this to know the lookup ran
    shown = only_labelled(tool, text)
    for key in ("output", "response"):
        if key in result or key == "output":
            clean[key] = shown
    return clean


def cleanup() -> dict:
    """Delete every labelled memory and Library document. Run before and after a "real" test."""
    done = {"memories": 0, "documents": 0, "errors": []}
    try:
        mgr, vector = _memory_store()
        if mgr:
            every = mgr.load_all_for_update()
            gone = [m for m in every if _labelled(m.get("text"))]
            if gone:
                mgr.save([m for m in every if not _labelled(m.get("text"))])
                done["memories"] = len(gone)
                for m in gone:
                    try:
                        if vector and getattr(vector, "healthy", False):
                            vector.remove(m.get("id"))
                    except Exception:
                        pass
    except Exception as exc:
        done["errors"].append("memory: " + type(exc).__name__)
    try:
        from core.database import SessionLocal, Document, DocumentVersion
        from src.agent_tools import document_tools
        db = SessionLocal()
        try:
            for doc_id in _test_doc_ids():
                try:
                    document_tools.clear_active_document(doc_id)
                except Exception:
                    pass
                db.query(DocumentVersion).filter(DocumentVersion.document_id == doc_id).delete()
                db.query(Document).filter(Document.id == doc_id).delete()
                done["documents"] += 1
            db.commit()
        except Exception:
            db.rollback()
            raise
        finally:
            db.close()
    except Exception as exc:
        done["errors"].append("documents: " + type(exc).__name__)
    return done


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
