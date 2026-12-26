"""Small, fixed clean-ups of Demi's finished reply.

Demi's instructions already ask for these, but a local model slips now and then. Each rule
here is mechanical and only touches ordinary prose: nothing inside a code block, an artifact,
inline code or a table row is changed, and the meaning of a sentence never is.

  * the long dash becomes a comma
  * a bold label at the start of a list item becomes plain text
  * an opening line that only announces the answer ("Sure, here are a few things:") is dropped
  * a closing offer ("Let me know if...") is dropped

A rule is skipped when the user's own message is about that very thing (asks for bold text,
mentions a dash), so Demi can still show one when asked.
"""
import re

_FENCE = re.compile(r"(^|\n)([ \t]*)(```|~~~)")
_INLINE = re.compile(r"(`[^`\n]*`)")
_OPENER = re.compile(
    r"^(?:(?:sure|certainly|absolutely|of course|okay|ok|great question|good question)[.,!:]*\s+)+", re.IGNORECASE)
_ANNOUNCE = re.compile(
    r"^(?:here(?:'s| is| are)|below (?:is|are)|these are|the following)\b[^\n]{0,140}:[ \t]*\n+(?=[ \t]*(?:[-*+]|\d+[.)])\s|[ \t]*```)",
    re.IGNORECASE)
_BOLD_LABEL = re.compile(
    r"^([ \t]*(?:[-*+]|\d+[.)])[ \t]+)\*\*([^*\n]{1,80}?)\*\*[ \t]*(?:[-–—:][ \t]*)?", re.MULTILINE)
_CLOSER = re.compile(
    r"(?:\n+|(?<=[.!?])[ \t]+)(?:let me know (?:if|when|how|what)|feel free to|i'm here if|i am here if|hope (?:this|that) helps|"
    r"happy to help (?:if|with)|just (?:ask|say the word)|if you(?:'d| would) like me to|want me to|would you like me to)"
    r"[^\n]{0,200}[.!?]?\s*$", re.IGNORECASE)


def _prose(text: str, fn):
    """Apply fn to the parts of text that are not inside a fenced block."""
    out, pos, inside, marker = [], 0, False, ""
    for m in _FENCE.finditer(text):
        start = m.start(3)
        if not inside:
            out.append(fn(text[pos:start]))
            inside, marker, pos = True, m.group(3), start
        elif m.group(3) == marker:
            end = text.find("\n", m.end())
            end = len(text) if end < 0 else end
            out.append(text[pos:end])
            inside, pos = False, end
    out.append(text[pos:] if inside else fn(text[pos:]))
    return "".join(out)


def _outside_code(chunk: str, fn):
    parts = _INLINE.split(chunk)
    return "".join(p if i % 2 else fn(p) for i, p in enumerate(parts))


def _dashes(chunk: str) -> str:
    def fix(p):
        p = re.sub(r"[ \t]*—[ \t]*", ", ", p)
        p = re.sub(r"(?<=[A-Za-z)\"'])[ \t]+–[ \t]+(?=[A-Za-z(\"'])", ", ", p)
        p = re.sub(r"(?<=\S) ,", ",", p)
        return re.sub(r",[ \t]*,", ",", p)
    lines = []
    for line in chunk.split("\n"):
        lines.append(line if line.lstrip().startswith("|") else _outside_code(line, fix))
    return "\n".join(lines)


def _labels(chunk: str) -> str:
    def sub(m):
        label = m.group(2).strip()
        rest_follows = m.end() < len(m.string) and m.string[m.end()] not in "\n"
        if not rest_follows:
            return m.group(1) + label
        if label[-1:] in ":.?!":
            return m.group(1) + label + " "
        return m.group(1) + label + ": "
    return _BOLD_LABEL.sub(sub, chunk)


def tidy(text, user_message: str = "") -> str:
    """The reply with the fixed clean-ups applied. Never raises; returns the text as it was on any doubt."""
    try:
        original = str(text or "")
        if not original.strip():
            return original
        asked = str(user_message or "").lower()
        out = original
        if "—" not in asked and "dash" not in asked:
            out = _prose(out, _dashes)
        if "bold" not in asked and "**" not in asked and "markdown" not in asked:
            out = _prose(out, _labels)
        lead = len(out) - len(out.lstrip())
        body = out[lead:]
        if not body.startswith("```"):
            trimmed = _OPENER.sub("", body, count=1)
            if trimmed != body and trimmed[:1].islower() and not _ANNOUNCE.match(trimmed):
                trimmed = trimmed[:1].upper() + trimmed[1:]
            if trimmed.strip():
                body = trimmed
            dropped = _ANNOUNCE.sub("", body, count=1)
            if dropped.strip():
                body = dropped
        last = max(body.rfind("```"), body.rfind("~~~"))
        head, tail = (body[:last + 3], body[last + 3:]) if last >= 0 else ("", body)
        cut = _CLOSER.sub("", tail)
        if cut != tail and len((head + cut).strip()) > 40:
            body = (head + cut).rstrip()
        out = out[:lead] + body
        return out if out.strip() else original
    except Exception:
        return str(text or "")
