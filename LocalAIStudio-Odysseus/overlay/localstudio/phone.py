"""Phone access for Medusa AI Studio.

The Medusa Android app on your own phone reaches this PC through Tailscale (a private
network between your own devices). Medusa itself keeps listening on 127.0.0.1 only;
Tailscale's "serve" feature forwards your private https address to it.

Rules enforced here, for every request that did not come straight from this PC:
  * phone access must be switched on (it is off by default);
  * the phone must be paired: it sends a secret key it got once, in exchange for a
    one-time code shown on this PC. Only a hash of each key is stored;
  * phones can never pair other phones or change phone-access settings.
"""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import subprocess
import threading
import time

from localstudio import state

COOKIE = "ls_device"
HEADER = "x-medusa-device"
CODE_TTL = 300            # a pairing code works for 5 minutes
CODE_TRIES = 5            # wrong guesses before the code is thrown away
LOCK_AFTER = 10           # wrong guesses (within an hour) before pairing locks
LOCK_SECONDS = 900
MAX_DEVICES = 8

_FORWARD_HEADERS = ("x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-real-ip",
                    "forwarded", "tailscale-user-login", "tailscale-user-name", "cf-connecting-ip")
_LOCAL_HOSTS = ("127.0.0.1", "localhost", "[::1]", "::1")
# Open to a phone that is not paired yet: nothing else is.
PAIR_PATH = "/lo/phone/pair"
HELLO_PATH = "/lo/phone/hello"
ADMIN_PREFIX = "/lo/api/phone"

_lock = threading.Lock()
_pending: dict | None = None       # {"code", "expires", "tries"}
_fails: list[float] = []
_locked_until = 0.0
_seen_saved: dict[str, float] = {}


# ------------------------------------------------------------------ stored settings

def _cfg() -> dict:
    """Caller holds state._lock."""
    c = state._load().setdefault("phone", {})
    c.setdefault("enabled", False)
    c.setdefault("devices", {})
    return c


def enabled() -> bool:
    with state._lock:
        return bool(_cfg()["enabled"])


def set_enabled(on: bool) -> None:
    global _pending
    with state._lock:
        _cfg()["enabled"] = bool(on)
        state._save()
    if not on:
        with _lock:
            _pending = None


def devices() -> list[dict]:
    with state._lock:
        return [{"id": k, "name": v.get("name", "Phone"), "created": v.get("created"),
                 "last_seen": v.get("last_seen")} for k, v in _cfg()["devices"].items()]


def forget(device_id: str) -> bool:
    with state._lock:
        gone = _cfg()["devices"].pop(str(device_id), None) is not None
        if gone:
            state._save()
    return gone


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8", "replace")).hexdigest()


# ------------------------------------------------------------------ who is asking

def _host_name(value: str) -> str:
    value = (value or "").strip().lower()
    if value.startswith("["):
        return value.split("]", 1)[0] + "]"
    return value.rsplit(":", 1)[0] if ":" in value else value


def is_remote(request) -> bool:
    """True unless the request came straight from a browser on this PC."""
    client = request.client.host if request.client else ""
    if client not in ("127.0.0.1", "::1"):
        return True
    h = request.headers
    if any(name in h for name in _FORWARD_HEADERS):
        return True
    return _host_name(h.get("host", "")) not in _LOCAL_HOSTS


def _token_of(request) -> str:
    return (request.headers.get(HEADER) or request.cookies.get(COOKIE) or "").strip()


def _device_for(token: str) -> str | None:
    if not token or len(token) > 200:
        return None
    digest = _hash(token)
    found = None
    with state._lock:
        for dev_id, dev in _cfg()["devices"].items():
            if hmac.compare_digest(str(dev.get("hash", "")), digest):
                found = dev_id
        if found:
            now = time.time()
            if now - _seen_saved.get(found, 0) > 600:   # remember "last used", at most every 10 min
                _seen_saved[found] = now
                _cfg()["devices"][found]["last_seen"] = int(now)
                state._save()
    return found


def gate(request) -> tuple[int, str] | None:
    """None lets the request through; otherwise (status, message) to refuse it."""
    if not is_remote(request):
        return None
    if not enabled():
        return 403, "Phone access is turned off on this PC."
    path = request.url.path
    if path == HELLO_PATH and request.method == "GET":
        return None
    if path == PAIR_PATH and request.method == "POST":
        return None
    if path.startswith(ADMIN_PREFIX):
        return 403, "Phone access can only be managed on the PC itself."
    if not _device_for(_token_of(request)):
        return 401, "This device is not paired with Medusa AI Studio."
    if request.method not in ("GET", "HEAD", "OPTIONS"):
        origin = request.headers.get("origin")
        if origin and origin != "null":
            if _host_name(re.sub(r"^[a-z]+://", "", origin.lower())) != _host_name(request.headers.get("host", "")):
                return 403, "Request from another site refused."
    return None


# ------------------------------------------------------------------ pairing

def new_code() -> dict:
    """A fresh one-time code (shown on the PC, typed or scanned on the phone)."""
    global _pending
    code = "".join(secrets.choice("0123456789") for _ in range(8))
    with _lock:
        _pending = {"code": code, "expires": time.time() + CODE_TTL, "tries": 0}
    return {"code": code, "expires_in": CODE_TTL}


def pending() -> dict | None:
    with _lock:
        if _pending and _pending["expires"] > time.time():
            return {"code": _pending["code"], "expires_in": int(_pending["expires"] - time.time())}
    return None


def pair(code: str, name: str) -> tuple[int, dict]:
    """Exchange a one-time code for a device key. Returns (http status, body)."""
    global _pending, _locked_until
    now = time.time()
    code = re.sub(r"\D", "", str(code or ""))[:16]
    name = re.sub(r"[^\w .,'()+-]", "", str(name or "")).strip()[:40] or "Phone"
    with _lock:
        if now < _locked_until:
            return 429, {"detail": "Too many wrong codes. Wait 15 minutes, then make a new code on the PC."}
        p = _pending
        if not p or p["expires"] <= now:
            _pending = None
            return 410, {"detail": "No pairing code is active. Make a new one in Medusa on the PC."}
        if not hmac.compare_digest(p["code"], code):
            p["tries"] += 1
            _fails[:] = [t for t in _fails if now - t < 3600] + [now]
            if p["tries"] >= CODE_TRIES:
                _pending = None
            if len(_fails) >= LOCK_AFTER:
                _locked_until = now + LOCK_SECONDS
                _pending = None
            return 403, {"detail": "That code is not right."}
        _pending = None        # one use only
    token = secrets.token_urlsafe(32)
    dev_id = secrets.token_hex(4)
    with state._lock:
        devs = _cfg()["devices"]
        if len(devs) >= MAX_DEVICES:
            return 409, {"detail": "Too many paired phones. Remove one in Medusa on the PC first."}
        devs[dev_id] = {"name": name, "hash": _hash(token), "created": int(now), "last_seen": int(now)}
        state._save()
    return 200, {"token": token, "device_id": dev_id, "pc": pc_name()}


def pc_name() -> str:
    return (os.environ.get("COMPUTERNAME") or os.environ.get("HOSTNAME") or "PC")[:40]


# ------------------------------------------------------------------ Tailscale

def _ts_bin() -> str | None:
    override = os.environ.get("LS_TAILSCALE_BIN")
    if override:
        return override if os.path.isfile(override) else None
    found = shutil.which("tailscale")
    if found:
        return found
    for base in (os.environ.get("ProgramFiles"), os.environ.get("ProgramFiles(x86)")):
        if base:
            p = os.path.join(base, "Tailscale", "tailscale.exe")
            if os.path.isfile(p):
                return p
    return None


def _ts(*args: str, timeout: float = 12) -> tuple[int, str]:
    exe = _ts_bin()
    if not exe:
        return 127, "Tailscale is not installed"
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        r = subprocess.run([exe, *args], capture_output=True, text=True, timeout=timeout,
                           creationflags=flags, stdin=subprocess.DEVNULL)
        return r.returncode, ((r.stdout or "") + (r.stderr or "")).strip()
    except subprocess.TimeoutExpired as e:
        out = e.stdout or b""
        err = e.stderr or b""
        text = (out.decode("utf-8", "replace") if isinstance(out, bytes) else out) + \
               (err.decode("utf-8", "replace") if isinstance(err, bytes) else err)
        return 124, text.strip()
    except OSError as e:
        return 126, str(e)


def _port() -> str:
    return re.sub(r"\D", "", os.environ.get("APP_PORT", "7000")) or "7000"


def tailscale_status() -> dict:
    """What the Phone access window needs to know about Tailscale on this PC."""
    info = {"installed": bool(_ts_bin()), "running": False, "address": "", "serving": False, "note": ""}
    if not info["installed"]:
        info["note"] = "Tailscale is not installed on this PC yet."
        return info
    rc, out = _ts("status", "--json")
    try:
        st = json.loads(out)
    except ValueError:
        info["note"] = "Tailscale is installed but did not answer. Open Tailscale and sign in."
        return info
    info["running"] = st.get("BackendState") == "Running"
    if not info["running"]:
        info["note"] = "Tailscale is installed but not signed in. Open Tailscale and sign in."
        return info
    info["address"] = str((st.get("Self") or {}).get("DNSName") or "").rstrip(".")
    rc, out = _ts("serve", "status", "--json")
    target = f"http://127.0.0.1:{_port()}"
    try:
        web = (json.loads(out) or {}).get("Web") or {}
        info["serving"] = any((h or {}).get("Proxy") == target
                              for site in web.values() for h in ((site or {}).get("Handlers") or {}).values())
    except (ValueError, AttributeError):
        info["serving"] = False
    return info


_approval_link = ""


def open_approval() -> bool:
    """Open Tailscale's approval page in the PC's ordinary web browser.

    Medusa's own window has no internet on purpose, so the link cannot open there. Only the
    link Tailscale itself printed is ever opened, and only when it is on Tailscale's sign-in site.
    """
    link = _approval_link
    if not re.fullmatch(r"https://login\.tailscale\.com/[A-Za-z0-9/_\-?=&.%:~+]*", link or ""):
        return False
    try:
        if os.name == "nt":
            os.startfile(link)  # type: ignore[attr-defined]
        else:
            import webbrowser
            webbrowser.open(link)
        return True
    except Exception:
        return False


def tailscale_serve(on: bool) -> dict:
    """Start or stop forwarding the private https address to Medusa. Returns {"ok", "note", "link"}."""
    if on:
        rc, out = _ts("serve", "--bg", "--https=443", f"http://127.0.0.1:{_port()}", timeout=20)
    else:
        rc, out = _ts("serve", "--https=443", "off", timeout=20)
    link = re.search(r"https://login\.tailscale\.com/\S+", out or "")
    if link:
        global _approval_link
        _approval_link = link.group(0).rstrip(".,)")
        return {"ok": False, "link": link.group(0).rstrip(".,)"),
                "note": "Tailscale needs one approval first: open the link, approve, then try again."}
    if rc != 0 and on:
        return {"ok": False, "link": "", "note": (out or "Tailscale could not start forwarding.")[:300]}
    return {"ok": True, "link": "", "note": ""}


def overview() -> dict:
    ts = tailscale_status()
    link = ""
    p = pending()
    if p and ts.get("address"):
        link = f"medusa://pair?h={ts['address']}&c={p['code']}"
    return {"enabled": enabled(), "devices": devices(), "tailscale": ts, "pending": p, "pair_link": link,
            "pc": pc_name()}


# ------------------------------------------------------------------ who used Medusa last
# The phone keeper (keeper.py) stops a Medusa that it started once nobody is using it.

_last_phone = time.time()
_last_pc = time.time()
_phone_used = False
IDLE_PATH = ADMIN_PREFIX + "/idle"


def note_request(request) -> None:
    """Called for every request that was let through."""
    global _last_phone, _last_pc, _phone_used
    if request.url.path == IDLE_PATH:
        return                      # the keeper asking does not count as use
    if is_remote(request):
        _phone_used = True
        _last_phone = time.time()
    else:
        _last_pc = time.time()


def idle() -> dict:
    now = time.time()
    return {"phone": round(now - _last_phone), "pc": round(now - _last_pc), "phone_used": _phone_used}


# ------------------------------------------------------------------ the phone keeper
# A tiny helper that lets a paired phone start Medusa on this PC (see keeper.py). It runs only
# while Phone access is on: started here and at Windows sign-in, and it closes itself when
# Phone access is switched off.

WAKE_PATH = "/lo/wake"
_RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
_RUN_NAME = "MedusaPhoneKeeper"


def _keeper_command() -> list[str]:
    import sys
    from pathlib import Path
    here = Path(__file__).resolve()
    python = Path(sys.executable)
    quiet = python.with_name("pythonw.exe")          # no console window on Windows
    return [str(quiet if quiet.is_file() else python), str(here.with_name("keeper.py")),
            "--root", str(here.parents[2]), "--data", str(state._path()), "--port", _port()]


def _keeper_at_sign_in(on: bool) -> None:
    if os.name != "nt":
        return
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, _RUN_KEY, 0, winreg.KEY_SET_VALUE) as key:
            if on:
                winreg.SetValueEx(key, _RUN_NAME, 0, winreg.REG_SZ, subprocess.list2cmdline(_keeper_command()))
            else:
                try:
                    winreg.DeleteValue(key, _RUN_NAME)
                except FileNotFoundError:
                    pass
    except Exception:
        pass


def keeper(on: bool, tailscale: bool = True) -> None:
    """Keep the small helper running, and open or close its phone side to match Phone access.

    The helper always runs: on this PC it lets a browser bookmark start Medusa. Only with Phone
    access on is it also given an address a paired phone can reach. Safe to call again and again.
    """
    _keeper_at_sign_in(True)
    target = f"http://127.0.0.1:{int(_port()) + 1}"
    if tailscale:
        if on:
            _ts("serve", "--bg", "--https=443", "--set-path=" + WAKE_PATH, target, timeout=20)
        else:
            _ts("serve", "--https=443", "--set-path=" + WAKE_PATH, "off", timeout=20)
    if os.environ.get("LS_NO_KEEPER"):
        return
    try:
        flags = 0
        for name in ("DETACHED_PROCESS", "CREATE_NEW_PROCESS_GROUP", "CREATE_NO_WINDOW"):
            flags |= getattr(subprocess, name, 0)
        # A second copy finds the port taken and closes straight away.
        subprocess.Popen(_keeper_command(), creationflags=flags, close_fds=True,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         start_new_session=(os.name != "nt"))
    except Exception:
        pass
