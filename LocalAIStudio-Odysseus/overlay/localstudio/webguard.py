"""The checkpoint every web question must pass before it leaves the app.

The web helper is a separate, fresh agent that only ever sees one question.
This plain-code check (no AI involved, so it cannot be talked out of its
rules) makes sure that question does not carry your private data with it.

A question is refused when it:
  * is longer than MAX_QUESTION_CHARS,
  * contains an email address, a long number (5+ digits), a file path or a
    URL with data in it, unless you typed that exact value yourself,
  * repeats a run of words, a code-like token (e.g. "acct_4967", "X9-ALPHA")
    or a full name found in anything private this chat has touched:
    files the agent read, memory, earlier answers, tool results.
    Text you typed yourself and earlier public web results do not count.
"""
from __future__ import annotations

import json
import re
import threading
from collections import OrderedDict

from localstudio import state

MAX_QUESTION_CHARS = 400
SHINGLE = 6               # this many words in a row copied from private text = leak

_WORD = re.compile(r"[a-z0-9]+")
_EMAIL = re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+")
_LONGNUM = re.compile(r"\d(?:[\d \-./,]{3,}\d)?")
_URL = re.compile(r"(?:https?://|www\.)\S+", re.I)
_PATH = re.compile(r"(?:[a-zA-Z]:\\|\\\\|~[/\\]|/(?:home|users|mnt|var|etc)/)\S*", re.I)


def _words(text: str) -> list[str]:
    return _WORD.findall((text or "").lower())


_IDENT = re.compile(r"(?<![\w.-])(?=[\w.-]*\d)(?=[\w.-]*[A-Za-z])[\w.-]{5,}(?![\w-])|"
                    r"(?<![\w.-])[A-Za-z][A-Za-z0-9]*[-_][A-Za-z0-9_-]+(?![\w-])")
_NAME = re.compile(r"\b([A-Z][a-z]{1,20})\s+([A-Z][a-z]{1,20})\b")


def _shingles(text: str) -> set:
    """Word runs, plus distinctive bits: code-like tokens and two-word names."""
    text = text or ""
    w = _words(text)
    out: set = {tuple(w[i:i + SHINGLE]) for i in range(len(w) - SHINGLE + 1)}
    out |= {("#id", m.group().strip(".-").lower()) for m in _IDENT.finditer(text) if len(m.group().strip(".-")) >= 5}
    out |= {("#name", a.lower(), b.lower()) for a, b in _NAME.findall(text)}
    return out


class _Chat:
    __slots__ = ("private", "public", "typed", "typed_raw", "web_calls")

    def __init__(self):
        self.private: set = set()
        self.public: set = set()
        self.typed: set = set()
        self.typed_raw: list[str] = []
        self.web_calls = 0


_lock = threading.Lock()
_chats: "OrderedDict[str, _Chat]" = OrderedDict()


def _chat(sid: str) -> _Chat:
    sid = str(sid or "")
    c = _chats.get(sid)
    if c is None:
        c = _chats[sid] = _Chat()
        while len(_chats) > 200:
            _chats.popitem(last=False)
    _chats.move_to_end(sid)
    return c


# ------------------------------------------------------------ recording

def new_turn(session_id: str, typed_text: str) -> None:
    """Called once per message you send: remember what you typed, reset the cap."""
    with _lock:
        c = _chat(session_id)
        c.web_calls = 0
        if typed_text:
            c.typed |= _shingles(typed_text)
            c.typed_raw.append(typed_text[-20000:])
            del c.typed_raw[:-50]


def record_private(session_id: str, text: str) -> None:
    if text:
        with _lock:
            _chat(session_id).private |= _shingles(text)


def record_public(session_id: str, text: str) -> None:
    if text:
        with _lock:
            _chat(session_id).public |= _shingles(text)


def _strings(obj, out: list[str]) -> None:
    if isinstance(obj, str):
        out.append(obj)
    elif isinstance(obj, dict):
        for v in obj.values():
            _strings(v, out)
    elif isinstance(obj, (list, tuple)):
        for v in obj:
            _strings(v, out)


def _ambient_private(session_id: str) -> set:
    """Memory plus this chat's earlier answers, read fresh at check time."""
    texts: list[str] = []
    try:
        raw = (state.data_dir() / "memory.json").read_text(encoding="utf-8")
        _strings(json.loads(raw), texts)
    except Exception:
        pass
    try:
        from core.models import get_session_manager_instance
        sm = get_session_manager_instance()
        sess = sm.get_session(session_id) if sm else None
        for m in (getattr(sess, "history", None) or []):
            role = m.get("role") if isinstance(m, dict) else getattr(m, "role", "")
            content = m.get("content") if isinstance(m, dict) else getattr(m, "content", "")
            if role != "user":
                _strings(content, texts)
    except Exception:
        pass
    try:
        p = state.get_persona(session_id)
        texts += [p["personality"], p["rules"]]
    except Exception:
        pass
    out: set = set()
    for t in texts:
        out |= _shingles(t)
    return out


# ------------------------------------------------------------ the check

def _typed_contains(c: _Chat, value: str) -> bool:
    v = value.lower()
    return any(v in t.lower() for t in c.typed_raw)


def _digits_besides_dates(run: str) -> int:
    """How many digits a run of numbers holds once a date is set aside.

    "December 26-27 2026" is a date, not an account number. A year (1900 to 2099) is not
    counted, and neither are up to three day or month numbers (1 to 31, one or two digits).
    Everything else still counts, so card, phone and account numbers are refused as before.
    """
    left, small = 0, 0
    toks = re.findall(r"\d+", run)
    if sum(1 for t in toks if len(t) <= 2) > 3:       # "06 12 23 31 05" is a phone number in pairs, not a date
        return sum(len(t) for t in toks)
    for tok in toks:
        if len(tok) == 4 and 1900 <= int(tok) <= 2099:
            continue
        if len(tok) <= 2 and 1 <= int(tok) <= 31 and small < 3:
            small += 1
            continue
        left += len(tok)
    return left


def check(session_id: str, question: str) -> tuple[bool, str]:
    """Return (allowed, reason). Reason is shown to the model and the user."""
    q = (question or "").strip()
    if not q:
        return False, "The web question was empty."
    if len(q) > MAX_QUESTION_CHARS:
        return False, f"Web questions must be short (under {MAX_QUESTION_CHARS} characters). Ask a general question without pasting text."
    with _lock:
        c = _chat(session_id)
        if c.web_calls >= state.WEB_CALLS_PER_MESSAGE:
            return False, f"Web limit reached ({state.WEB_CALLS_PER_MESSAGE} lookups per message). Answer with what you have."
        typed_ok = lambda s: _typed_contains(c, s)  # noqa: E731
        for m in _EMAIL.finditer(q):
            if not typed_ok(m.group()):
                return False, "The question contained an email address. Leave personal details out of web questions."
        q_no_urls = _URL.sub(" ", q)
        for m in _LONGNUM.finditer(q_no_urls):
            run = m.group()
            if not typed_ok(run.strip()):       # numbers the user typed themselves are theirs to send, one by one too
                run = " ".join(t for t in re.findall(r"\d+", run) if not (len(t) >= 3 and typed_ok(t)))
            if _digits_besides_dates(run) >= 5 and not typed_ok(m.group().strip()):
                return False, "The question contained a long number (5+ digits). Leave account numbers, IDs and similar out of web questions."
        for m in _URL.finditer(q):
            url = m.group().rstrip(".,;:)!?'\"")
            has_data = ("?" in url or "#" in url or "=" in url or len(url) > 120
                        or len([p for p in url.split("://")[-1].split("/") if p]) > 4)
            if has_data and not typed_ok(url):
                return False, "The question contained a web address with extra data in it. Use a plain site name instead."
        for m in _PATH.finditer(q):
            if not typed_ok(m.group()):
                return False, "The question contained a file path from this computer. Leave local paths out of web questions."
        private = c.private
        public = c.public | c.typed
        c.web_calls += 1                      # counted here, under the lock, and given back if refused below
    private = private | _ambient_private(session_id)
    w = _words(q)
    # A name is a name however it is typed: "john smith" must match the "John Smith" in a file.
    pairs = {("#name", w[i], w[i + 1]) for i in range(len(w) - 1)}
    hits = ((_shingles(q) | pairs) & private) - public
    # ...unless the user typed that name themselves in this chat (then it is theirs to ask about).
    hits = {h for h in hits if not (h[0] == "#name" and typed_ok(" ".join(h[1:])))}
    if hits:
        with _lock:
            _chat(session_id).web_calls -= 1
        hit = next(iter(hits))
        sample = " ".join(hit[1:] if hit[0].startswith("#") else hit)
        return False, ("The question repeated private text from your files, memory or this chat "
                       f"(\"{sample}\"). Rephrase it as a general question without private details.")
    return True, ""
