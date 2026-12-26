"""Letting the picture model look at a picture in Viper Vision, for Demi.

Demi's chat model cannot see. When the user turns "Let Demi look" on, the picture model (the same one
that reads pictures in chat) is shown the picture before the edit, to say what is in it, and the
pictures before and after, to say whether the edit did what was asked. The picture is handed to the
model on this PC only, as a reduced copy held in memory; nothing is written to disk.
"""
from __future__ import annotations

import base64
import io
import logging

from . import state

logger = logging.getLogger("localstudio.viper")
SIDE = 1024


def _b64(img) -> str:
    im = img.convert("RGBA") if img.mode in ("RGBA", "LA", "P") else img.convert("RGB")
    if im.mode == "RGBA":                               # see-through parts shown on grey, so a cut-out reads as one
        from PIL import Image
        flat = Image.new("RGB", im.size, (128, 128, 128))
        flat.paste(im, mask=im.getchannel("A"))
        im = flat
    im.thumbnail((SIDE, SIDE))
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=88)
    return base64.b64encode(buf.getvalue()).decode()


def _ask(prompt: str, pictures: list) -> str:
    from . import router
    router.prepare(state.MODEL_VISION)
    reply = router._ollama("/api/chat", {
        "model": state.MODEL_VISION, "stream": False, "keep_alive": "2m",
        "messages": [{"role": "user", "content": prompt, "images": [_b64(p) for p in pictures]}],
        "options": {"temperature": 0.2},
    }, timeout=420)
    try:
        sec = lambda key: round(float(reply.get(key) or 0) / 1e9, 1)
        logger.info("Viper Vision look: load %ss, reading %ss, writing %ss, total %ss", sec("load_duration"),
                    sec("prompt_eval_duration"), sec("eval_duration"), sec("total_duration"))
    except Exception:
        pass
    return " ".join(str((reply.get("message") or {}).get("content") or "").split())[:1600]


def describe(img, ask: str = "") -> str:
    """What the picture shows, for an editor that cannot see it."""
    prompt = ("You are the eyes of a photo editor that cannot see. Describe this picture for it in under 150 words, in plain "
              "sentences: what is in it and where (left, centre or right; top, middle or bottom), the lighting and colours, "
              "and any flaws worth fixing (too dark or bright, blurry, noisy, red eyes, tilted, distracting things).")
    if ask.strip():
        prompt += f' The user asked for this: "{ask.strip()[:400]}". Say where the things they mention are, or that they are not in the picture.'
    return _ask(prompt, [img])


def compare(before, after, ask: str, done: str) -> str:
    """Whether the edit did what was asked. Starts with GOOD or PROBLEM."""
    prompt = ("The first picture is before an edit, the second is after it. "
              + (f'The user asked: "{ask.strip()[:400]}". ' if ask.strip() else "")
              + f"The editor reports it did: {done[:400]}. Did the edit do what was asked, and does the result look right? "
              "Answer in under 80 words. Start with the one word GOOD or PROBLEM. If there is a problem, say what and where "
              "(left-over traces, the wrong thing changed, halos, too strong, too weak).")
    return _ask(prompt, [before, after])
