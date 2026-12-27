"""Medusa AI Studio: the phone keeper.

A very small helper that lets the Medusa phone app start Medusa on this PC.

It only exists while Phone access is switched on. It starts when you sign in to Windows,
listens on this PC only (127.0.0.1), and is reached from the phone through the same private
Tailscale address as Medusa, on the one path /lo/wake. It does three things:

  * when a PAIRED phone knocks and Medusa is not running, it starts Medusa in the background
    (no window on the PC);
  * if it was the one that started Medusa, it stops Medusa again once neither the phone nor a
    window on the PC has used it for a while, so the memory is freed;
  * with Phone access switched off it keeps running for the bookmark on this PC only (below):
    every phone is refused, and Medusa takes its address away from Tailscale.

It also answers a web browser ON THIS PC: opening http://127.0.0.1:<its port>/ (a bookmark) starts
Medusa in the background if needed and then shows Medusa in that browser tab. That only works
from this PC itself, and only for a page you opened yourself (a bookmark or the address bar):
another website cannot use it to start anything.

A phone that is not paired gets "no" and nothing else: it cannot start anything and is told
nothing about the PC. The pairing check is the same one Medusa uses (a hash of the phone's key,
kept in Medusa's settings file). This file uses nothing but Python's own library.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import subprocess
import sys
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PHONE_IDLE = 15 * 60        # stop Medusa after this long without the phone using it...
PC_IDLE = 3 * 60            # ...and without a Medusa window on the PC using it
START_WAIT = 240            # never start Medusa twice within this many seconds

_args = None
_lock = threading.Lock()
_started_by_me = False
_last_start = 0.0
_refusals: list[float] = []


def _settings() -> dict:
    try:
        data = json.loads(Path(_args.data).read_text(encoding="utf-8"))
        phone = data.get("phone") if isinstance(data, dict) else None
        return phone if isinstance(phone, dict) else {}
    except (OSError, ValueError):
        return {}


def _paired(token: str) -> bool:
    cfg = _settings()
    if not cfg.get("enabled") or not token or len(token) > 200:
        return False
    digest = hashlib.sha256(token.encode("utf-8", "replace")).hexdigest()
    ok = False
    for dev in (cfg.get("devices") or {}).values():
        if isinstance(dev, dict) and hmac.compare_digest(str(dev.get("hash", "")), digest):
            ok = True
    return ok


def _ask(path: str, timeout: float = 3.0):
    """Ask Medusa on this PC. Returns the parsed answer, or None when it is not running."""
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(f"http://127.0.0.1:{_args.port}{path}", timeout=timeout) as r:
            return json.loads(r.read(100_000) or b"{}")
    except Exception:
        return None


def _medusa_up() -> bool:
    state = _ask("/lo/api/state")
    return isinstance(state, dict) and "internet" in state


def _run(script: str, *extra: str) -> None:
    override = os.environ.get("LS_KEEPER_" + script.split(".")[0])     # tests only
    if override:
        subprocess.Popen(override, shell=True)
        return
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    subprocess.Popen(["powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass",
                      "-File", str(Path(_args.root) / script), *extra],
                     creationflags=flags, close_fds=True, cwd=_args.root)


def wake() -> str:
    """Called for a paired phone. Returns "running" or "starting"."""
    global _started_by_me, _last_start
    if _medusa_up():
        return "running"
    with _lock:
        now = time.time()
        if now - _last_start > START_WAIT:
            _last_start = now
            _started_by_me = True
            _run("START.ps1", "-Headless")
    return "starting"


class Handler(BaseHTTPRequestHandler):
    server_version = "MedusaKeeper"
    sys_version = ""

    def log_message(self, *a):      # nothing is written anywhere
        pass

    def _answer(self, status: int, body: dict) -> None:
        raw = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def _local(self) -> bool:
        """True for a browser on this PC talking to this helper directly (not through Tailscale)."""
        if self.client_address[0] not in ("127.0.0.1", "::1"):
            return False
        host = (self.headers.get("Host") or "").strip().lower()
        if host not in (f"127.0.0.1:{_args.port + 1}", f"localhost:{_args.port + 1}"):
            return False
        return not any(name.lower().startswith(("x-forwarded", "tailscale-", "forwarded", "x-real-ip"))
                       for name in self.headers.keys())

    def _page(self) -> None:
        raw = _PAGE.replace("__TARGET__", f"http://127.0.0.1:{_args.port}/").encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; "
                         "style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'self'")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.end_headers()
        self.wfile.write(raw)

    def _browser(self) -> None:
        """A browser on this PC. Starting Medusa needs a page the person opened themselves."""
        path = self.path.split("?", 1)[0]
        site = (self.headers.get("Sec-Fetch-Site") or "").lower()
        if path == "/status":
            if site not in ("same-origin", ""):
                self._answer(403, {"ok": False})
            else:
                self._answer(200, {"up": _medusa_up()})
        elif path == "/start" and self.command == "POST":
            if site == "same-origin":
                self._answer(200, {"ok": True, "state": wake()})
            else:
                self._answer(403, {"ok": False})
        elif self.command == "GET" and path in ("/", "/open"):
            # A bookmark or the address bar ("none"): start straight away. A link from some
            # other website: only show the page, which has a Start button of its own.
            if site == "none" and (self.headers.get("Sec-Fetch-Dest") or "").lower() == "document":
                wake()
            self._page()
        else:
            self._answer(404, {"ok": False})

    def _handle(self) -> None:
        if self._local():
            self._browser()
            return
        token = (self.headers.get("x-medusa-device") or "").strip()
        if not token:
            for part in (self.headers.get("Cookie") or "").split(";"):
                name, _, value = part.strip().partition("=")
                if name == "ls_device":
                    token = value.strip()
        now = time.time()
        with _lock:
            _refusals[:] = [t for t in _refusals if now - t < 60]
            too_many = len(_refusals) >= 10
        ok = _paired(token)                # a paired phone is never locked out by someone else's refusals
        if not ok and too_many:
            time.sleep(1)
            self._answer(403, {"ok": False})
            return
        if not ok:
            with _lock:
                _refusals.append(now)
            time.sleep(1)
            self._answer(403, {"ok": False})
            return
        self._answer(200, {"ok": True, "state": wake()})

    do_GET = do_POST = _handle


_PAGE = """<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Medusa AI Studio</title>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>html,body{height:100%;margin:0}body{background:#1b2a1f;color:#b9e0b0;font:16px system-ui,Segoe UI,sans-serif;
display:flex;align-items:center;justify-content:center;text-align:center}h1{font-size:22px;font-weight:600;margin:0 0 10px}
p{margin:6px 0;opacity:.8}button{margin-top:18px;font:inherit;color:#10200f;background:#7cb871;border:0;border-radius:10px;
padding:10px 18px;cursor:pointer}[hidden]{display:none}</style></head><body><div>
<h1 id="t">Starting Medusa AI Studio...</h1><p id="s">This can take up to a minute.</p>
<button id="b" hidden>Start Medusa</button></div>
<script>
var target = "__TARGET__", began = Date.now(), asked = false;
function start(){ asked = true; document.getElementById('b').hidden = true;
  fetch('/start', {method:'POST'}).catch(function(){}); }
document.getElementById('b').addEventListener('click', start);
function check(){
  fetch('/status', {cache:'no-store'}).then(function(r){ return r.json(); }).then(function(j){
    if (j && j.up) { location.replace(target); return; }
    var secs = (Date.now() - began) / 1000;
    if (secs > 6 && !asked) document.getElementById('b').hidden = false;
    if (secs > 150) { document.getElementById('t').textContent = 'Medusa did not start';
      document.getElementById('s').textContent = 'Open Medusa AI Studio from its own icon, then try this page again.'; return; }
    setTimeout(check, 1500);
  }).catch(function(){ setTimeout(check, 2500); });
}
check();
</script></body></html>"""


def _watch() -> None:
    """Stop Medusa when this helper started it and nobody has used it for a while."""
    global _started_by_me
    n = 0
    while True:
        time.sleep(10)
        n += 1
        if n % 6 or not _started_by_me:
            continue
        idle = _ask("/lo/api/phone/idle")
        if idle is None:
            if time.time() - _last_start > START_WAIT:
                _started_by_me = False          # Medusa was stopped some other way
            continue
        try:
            # A phone that has not used this Medusa at all does not hold it open.
            phone_wait = PHONE_IDLE if idle.get("phone_used", True) else PC_IDLE
            quiet = float(idle.get("phone", 0)) > phone_wait and float(idle.get("pc", 0)) > PC_IDLE
        except (TypeError, ValueError):
            quiet = False
        if quiet:
            _started_by_me = False
            _run("STOP.ps1", "-Quiet")


def main() -> int:
    global _args
    p = argparse.ArgumentParser()
    p.add_argument("--root", required=True, help="the Medusa folder (where START.ps1 is)")
    p.add_argument("--data", required=True, help="Medusa's settings file")
    p.add_argument("--port", type=int, required=True, help="Medusa's own port; this helper uses the next one")
    _args = p.parse_args()
    try:
        server = ThreadingHTTPServer(("127.0.0.1", _args.port + 1), Handler)
    except OSError:
        return 0                    # one is already running
    threading.Thread(target=_watch, daemon=True).start()
    server.serve_forever()
    return 0


if __name__ == "__main__":
    sys.exit(main())
