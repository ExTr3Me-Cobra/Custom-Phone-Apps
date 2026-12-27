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
    if not any(isinstance(m, dict) and ANSWER_NOW in _text(m.get("content")) for m in messages):
        return
    # The app folds the nudge into an earlier system message, so every message is checked,
    # not just the last few. It lasts for the rest of this one reply only.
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


# ---------------------------------------------------------------- script check
# The model reads "if ($x > 5)" as fine at every effort level, because it is fine in most
# languages. In PowerShell it is not a comparison at all. So scripts the user pastes are checked
# here by plain rules, and what is found is handed to Demi as a fact to pass on.
_SCRIPT_MARK = "SCRIPT CHECK:"
_PS_HINT = re.compile(r"(?i)powershell|\.ps1\b|\$\w+\s*=|\b(Get|Set|Remove|New|Copy|Move|Write|Test|Start|Stop)-[A-Za-z]+|\$_")
# Other languages write "if ($a > 5)" too (PHP, Perl) or get pasted to be converted: then the rule does not apply.
_NOT_PS = re.compile(r"(?i)<\?php|\bphp\b|\bperl\b|c#|\bcsharp\b|\bjavascript\b|\btypescript\b|\bjava\b|\bpython\b|\bbash\b|"
                     r"\bc\+\+|\bfunction\s*\(|=>\s*\{|```(?!\s*(powershell|ps1|pwsh)?\s*\n)\w+")
_PS_COND = re.compile(r"(?is)\b(?:if|elseif|while|until)\s*\(|(?:Where-Object|where|\?)\s*\{")
_PS_WRONG = [
    (re.compile(r"(?<![-=<>2&|])>=(?!=)"), ">=", "-ge"),
    (re.compile(r"(?<![-=<>&|])<=(?!=)"), "<=", "-le"),
    (re.compile(r"(?<![=!<>])==(?!=)"), "==", "-eq"),
    (re.compile(r"!="), "!=", "-ne"),
    (re.compile(r"(?<![-=<>2&|>*\d])>(?![>=&])"), ">", "-gt"),
    (re.compile(r"(?<![-=<>&|<])<(?![<=#])"), "<", "-lt"),
    (re.compile(r"&&"), "&&", "-and"),
    (re.compile(r"\|\|"), "||", "-or"),
]


def _condition_bodies(text: str):
    """The text inside each if (...), while (...), Where-Object {...} of a script."""
    for m in _PS_COND.finditer(text):
        opener = text[m.end() - 1]
        closer = ")" if opener == "(" else "}"
        depth, i = 1, m.end()
        while i < len(text) and depth and i - m.end() < 400:
            ch = text[i]
            if ch in "'\"":                      # skip quoted text
                j = text.find(ch, i + 1)
                i = (j if j > 0 else len(text)) + 1
                continue
            depth += ch == opener
            depth -= ch == closer
            i += 1
        if not depth:
            body = re.sub(r"'[^']*'|\"[^\"]*\"", "''", text[m.end():i - 1])
            yield re.sub(r"\[[\w.,\s<>\[\]]*\]", "[]", body)          # a type such as [List<string>] is not a comparison


def script_problems(text: str) -> list:
    text = str(text or "")
    if len(text) > 40000 or not _PS_HINT.search(text) or _NOT_PS.search(text):
        return []
    found = []
    for body in _condition_bodies(text):
        for pattern, wrong, right in _PS_WRONG:
            if pattern.search(body) and (wrong, right) not in found:
                found.append((wrong, right))
    return found


def script_note(payload) -> None:
    """Tell Demi about operator mistakes in a PowerShell script the user just sent."""
    messages = payload.get("messages") or []
    first = messages[0] if messages else None
    if not isinstance(first, dict) or first.get("role") != "system" or not isinstance(first.get("content"), str):
        return
    if _SCRIPT_MARK in first["content"]:
        return
    last_user = next((m for m in reversed(messages) if isinstance(m, dict) and m.get("role") == "user"), None)
    found = script_problems(_text(last_user.get("content"))) if last_user else []
    if not found:
        return
    listed = "; ".join(f"it uses {w} inside a condition, which must be {r}" for w, r in found)
    note = (_SCRIPT_MARK + " the script in the user's message was checked by a rule-based checker. If it is PowerShell, it "
            "has a real bug: " + listed + ". In PowerShell > and < are file redirection, not comparisons (so 'if ($a > 5)' "
            "writes a file named 5 and never compares), and ==, !=, && and || are not PowerShell 5.1 operators. "
            "Tell the user about this bug first and show the corrected line. Then mention anything else you see.")
    payload["messages"] = [{**first, "content": first["content"] + "\n\n" + note}] + list(messages[1:])
