"""Temperature picked by the app for each message, by the kind of task.

Temperature is how freely the model chooses its words: low is exact and repeatable, high is
varied and inventive. There is no slider; the app picks one of three settings from the user's
latest message, before the reply starts:

* exact   0.3  scripts and code, sums, anything answered from files or tool results
* normal  0.7  ordinary conversation (the makers' recommended value for Qwen3.6)
* free    0.9  stories, poems, brainstorming, names, jokes
"""
from __future__ import annotations

import re

EXACT, NORMAL, FREE = 0.3, 0.7, 0.9

_FREE = re.compile(
    r"\b(story|stories|poem|haiku|limerick|lyrics|song|joke|jokes|brainstorm|slogan|tagline|nickname|"
    r"creative|imagine|pretend|role\s*play|roleplay|fiction|fairy\s*tale|toast|riddle)\b",
    re.I)
_FREE_WEAK = re.compile(r"\b(ideas?|names?)\s+for\b|\bcome\s+up\s+with\b|\bmake\s+up\b", re.I)
_EXACT = re.compile(
    r"\b(powershell|script|code|command|regex|formula|function|bug|error|fix|debug|json|csv|html|css|"
    r"javascript|sql|calculate|calculator|convert|how\s+many|how\s+much|total|sum|average|percent|"
    r"spreadsheet|invoice|receipt|lease|statement|budget|file|files|folder|document|pdf|"
    r"chart|diagram|graph|table|app|game|website|web\s*page|dashboard|step\s+by\s+step|instructions)\b"
    r"|\d\s*[-+*/x%]\s*\d|\d+%",
    re.I)


def _text(content) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return " ".join(str(p.get("text") or "") for p in content if isinstance(p, dict))
    return ""


def is_demi_turn(messages) -> bool:
    """True for a normal chat turn (Demi's own instructions), not the app's internal calls."""
    for m in messages or []:
        if isinstance(m, dict) and m.get("role") == "system":
            return _text(m.get("content")).lstrip().startswith("You are Demi")
    return False


def pick(messages) -> tuple[float, str]:
    """Temperature and the reason, from the latest user message and whether tools have run."""
    last_user, used_tools = "", False
    for m in messages or []:
        if not isinstance(m, dict):
            continue
        if m.get("role") == "user":
            last_user, used_tools = _text(m.get("content")), False
        elif m.get("role") == "tool":
            used_tools = True
    # The app puts a date note before the user's words; only the words themselves count.
    words = last_user.rsplit("\n\n\n", 1)[-1] if "[Context" in last_user[:40] else last_user
    if used_tools:
        return EXACT, "answering from tool results"
    if _FREE.search(words):
        return FREE, "creative request"
    if _FREE_WEAK.search(words) and not re.search(r"\b(powershell|script|code)\b", words, re.I):
        return FREE, "creative request"
    if _EXACT.search(words):
        return EXACT, "exact task"
    return NORMAL, "conversation"


# The engine only knows "think" or "don't": Low, Medium and High all reached it as the same
# thing, and Demi Lab measured no difference between them. So the level is also spelled out.
_EFFORT_MARK = "THINKING EFFORT:"
_EFFORT_NOTES = {
    "low": "THINKING EFFORT: low. Think briefly, a few sentences at most, then answer.",
    "medium": "THINKING EFFORT: medium. Think the problem through step by step before you answer, and check your result once.",
    "high": ("THINKING EFFORT: high. Take your time. Work through the problem step by step, look for what could be "
             "wrong or missing, verify every number, count and claim a second way, and only then answer."),
}


ANSWER_NOW = "you have not answered the user yet"


def answer_now(payload) -> None:
    """After a silent round the app asks once more for the answer (agent_loop). The first try
    came back empty even then on the real PC: the model spent the round thinking and wrote
    nothing. So this one request goes out with thinking off and no tools, which leaves the
    model nothing to do but write the answer."""
    messages = payload.get("messages") or []
    if not any(isinstance(m, dict) and m.get("role") == "system" and ANSWER_NOW in _text(m.get("content"))
               for m in messages[-3:]):
        return
    payload["reasoning_effort"] = "none"
    payload.pop("tools", None)
    payload.pop("tool_choice", None)


def effort_note(payload) -> None:
    """Add the chosen effort level to Demi's instructions for this request (a copy, never the chat's own list)."""
    from localstudio import state
    note = _EFFORT_NOTES.get(state.effort())
    messages = payload.get("messages")
    if not note or not messages or payload.get("reasoning_effort") == "none":
        return
    first = messages[0]
    if not isinstance(first, dict) or first.get("role") != "system" or not isinstance(first.get("content"), str):
        return
    if _EFFORT_MARK in first["content"]:
        return
    payload["messages"] = [{**first, "content": first["content"] + "\n\n" + note}] + list(messages[1:])
