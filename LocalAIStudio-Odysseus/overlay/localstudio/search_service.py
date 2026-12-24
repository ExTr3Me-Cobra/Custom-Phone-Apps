"""Keeps the private web search (SearXNG, in its own small Linux system) running.

START.ps1 starts it when Medusa opens, and nothing started it again after that. If Windows
shut that Linux system down in the meantime (sleep, a WSL restart, an idle time-out), every
search failed until Medusa was closed and opened again, and DuckDuckGo alone often answers a
program with a robot check. So the app now checks when the Internet switch is turned on and
whenever Demi asks the web helper something, and starts the search system again if it is
down. It only ever starts the system the installer set up, with the same command START.ps1
uses, and does nothing at all while the Internet switch is off."""
import json
import logging
import os
import subprocess
import threading
import time
import urllib.request
from pathlib import Path

logger = logging.getLogger("localstudio")
_lock = threading.Lock()
_last_try = 0.0
_opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _url() -> str:
    return (os.environ.get("LS_SEARXNG_URL") or "").rstrip("/")


def answering() -> bool:
    url = _url()
    if not url.startswith("http://127.0.0.1:"):
        return False
    try:
        with _opener.open(url + "/healthz", timeout=2) as r:
            return r.status == 200
    except Exception:
        return False


def _install_config() -> dict:
    here = Path(__file__).resolve()
    for folder in list(here.parents)[:5]:
        f = folder / "install.json"
        if f.is_file():
            try:
                return json.loads(f.read_text(encoding="utf-8-sig"))
            except (OSError, ValueError):
                return {}
    return {}


def set_up():
    """True or False from the installer's own record, None when there is no record."""
    cfg = _install_config()
    return bool(cfg.get("search")) if cfg else None


def _start() -> None:
    global _last_try
    with _lock:
        if time.time() - _last_try < 60:
            return
        _last_try = time.time()
    if answering():
        return
    cfg = _install_config()
    distro = str(cfg.get("searchDistro") or "")
    if os.name != "nt" or not cfg.get("search") or not distro or not all(c.isalnum() or c in "-_" for c in distro):
        return
    wsl = Path(os.environ.get("SystemRoot") or r"C:\Windows") / "System32" / "wsl.exe"
    if not wsl.is_file():
        return
    try:
        subprocess.Popen([str(wsl), "-d", distro, "-u", "searxng", "--exec", "/opt/searxng/run.sh"],
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        logger.warning("Private web search was not running; started it again")
    except Exception:
        logger.exception("Could not start the private web search")


def ensure() -> None:
    """Start the private search again if it is down. Returns at once; the check runs on the side."""
    from localstudio import state
    if not state.internet_enabled():
        return
    threading.Thread(target=_start, name="ls-search-ensure", daemon=True).start()


def report() -> str:
    done = set_up()
    why = str(_install_config().get("searchError") or "").strip().replace("\n", " ")[:300]
    return ("private search (SearXNG): set up by the installer: " + ("yes" if done else "NO" if done is False else "unknown")
            + (" (the installer said: " + why + ")" if why and not done else "")
            + " | answering now: " + ("yes" if answering() else "NO"))
