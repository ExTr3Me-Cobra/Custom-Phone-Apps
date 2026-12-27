"""Demi Lab: lets Claude test and tune Demi while you watch.

How it works (nothing connects *to* this PC):
  1. Claude puts a test job (text only) in your private GitHub repository.
  2. This helper picks it up, sends each test message to the local AI model with the
     candidate instructions, and shows the conversation live in a window.
  3. It posts Demi's replies back to the same private repository for Claude to read.

Safety rules built in:
  * It talks to exactly two places: api.github.com (your private repository) and the
    AI model on this PC (127.0.0.1). Nothing else.
  * A job is data, never code. Tools Demi asks for are recorded, never run: during a
    test she cannot read your files, her memory of you, your chats, or the web.
    (Jobs that ask for it may use: the made-up test files, the Internet while your switch is
    on, memory and Library entries marked as test entries, and, in a picture test, Demi's
    picture tool on one of the stock pictures that come with Demi Lab. A picture test sends
    those stock pictures, before and after the edit, to your private repository. Your own
    pictures and files are never opened.)
  * It runs only while the Demi Lab window's helper is running. Stop halts it at once.
"""
from __future__ import annotations

import base64
import ctypes
import datetime as dt
import difflib
import hmac
import json
import os
import re
import secrets
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

VERSION = "3.2"
HERE = Path(__file__).resolve().parent

# ------------------------------------------------------------------ limits
MAX_JOB_BYTES = 600_000
MAX_TESTS = 40
MAX_TURNS = 6
MAX_TURN_CHARS = 8_000
MAX_SYSTEM_CHARS = 60_000
MAX_TOOLS = 64
MAX_REPLY_CHARS = 60_000
TURN_TIMEOUT = 600          # seconds for one reply
JOBS_PER_DAY = 40
POLL_SECONDS = 30
ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]{4,48}$")
ALLOWED_PARAMS = {"temperature": (0.0, 2.0), "top_p": (0.0, 1.0), "top_k": (1, 200),
                  "presence_penalty": (-2.0, 2.0), "frequency_penalty": (-2.0, 2.0),
                  "max_tokens": (16, 8192), "num_ctx": (2048, 65536)}

MODEL_MAIN = os.environ.get("LS_MODEL_MAIN", "qwen3.6:35b-a3b")
UNFILTERED_MATCH = "qwen3.6-abliterated"


class Refused(Exception):
    """A job this helper will not run."""


# ------------------------------------------------------------------ config

def _loopback(url: str) -> bool:
    return urllib.parse.urlsplit(url).hostname in ("127.0.0.1", "localhost")


class Config:
    def __init__(self) -> None:
        self.token = os.environ.pop("DEMI_LAB_TOKEN", "").strip()
        self.repo = os.environ.get("DEMI_LAB_REPO", "").strip()
        self.ollama = os.environ.get("DEMI_LAB_OLLAMA", "http://127.0.0.1:11434").rstrip("/")
        self.api = os.environ.get("DEMI_LAB_API", "https://api.github.com").rstrip("/")
        self.data = Path(os.environ.get("DEMI_LAB_DATA") or (HERE.parent / "data" / "demi-lab"))
        self.port = int(os.environ.get("DEMI_LAB_PORT", "7431"))
        self.app = os.environ.get("DEMI_LAB_APP", "").rstrip("/")      # the Medusa app on this PC
        self.poll = max(2, int(os.environ.get("DEMI_LAB_POLL", str(POLL_SECONDS))))
        if not re.fullmatch(r"[A-Za-z0-9_.-]{1,60}/[A-Za-z0-9_.-]{1,100}", self.repo):
            raise SystemExit("DEMI_LAB_REPO must look like owner/name")
        if not self.token:
            raise SystemExit("No GitHub key given (DEMI_LAB_TOKEN)")
        # The model is always on this PC. GitHub is the only outside host (a loopback
        # address is accepted for the self-test only).
        if not _loopback(self.ollama):
            raise SystemExit("The AI model address must be on this PC (127.0.0.1)")
        if self.app and not _loopback(self.app):
            raise SystemExit("The Medusa app address must be on this PC (127.0.0.1)")
        if self.api != "https://api.github.com" and not _loopback(self.api):
            raise SystemExit("Only api.github.com is allowed")
        self.data.mkdir(parents=True, exist_ok=True)
        (self.data / "history").mkdir(exist_ok=True)


# ------------------------------------------------------------------ GitHub (private repository)

class GitHub:
    def __init__(self, cfg: Config) -> None:
        self.cfg = cfg
        self.opener = urllib.request.build_opener()

    def _call(self, method: str, path: str, body: dict | None = None, raw: bool = False):
        url = f"{self.cfg.api}/repos/{self.cfg.repo}/contents/{path}"
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": f"Bearer {self.cfg.token}",
            "Accept": "application/vnd.github.raw+json" if raw else "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "demi-lab",
            "Content-Type": "application/json",
        })
        with self.opener.open(req, timeout=30) as r:
            payload = r.read(MAX_JOB_BYTES * 4)
        return payload if raw else (json.loads(payload) if payload else {})

    def is_private(self) -> bool:
        req = urllib.request.Request(f"{self.cfg.api}/repos/{self.cfg.repo}", headers={
            "Authorization": f"Bearer {self.cfg.token}", "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "demi-lab"})
        with self.opener.open(req, timeout=30) as r:
            return json.loads(r.read(200_000)).get("private") is True

    def list(self, folder: str) -> list[dict]:
        try:
            out = self._call("GET", folder)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return []
            raise
        return [x for x in out if isinstance(x, dict) and x.get("type") == "file"] if isinstance(out, list) else []

    def read(self, path: str) -> bytes:
        return self._call("GET", path, raw=True)

    def write(self, path: str, content: bytes, message: str) -> None:
        sha = None
        try:
            sha = self._call("GET", path).get("sha")
        except urllib.error.HTTPError as e:
            if e.code != 404:
                raise
        body = {"message": message, "content": base64.b64encode(content).decode()}
        if sha:
            body["sha"] = sha
        self._call("PUT", path, body)


# ------------------------------------------------------------------ job checks

def check_job(raw: bytes, expect_id: str) -> dict:
    if len(raw) > MAX_JOB_BYTES:
        raise Refused("the job file is too large")
    try:
        job = json.loads(raw.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        raise Refused("the job file is not valid JSON")
    if not isinstance(job, dict) or job.get("v") != 1:
        raise Refused("unknown job format")
    if job.get("id") != expect_id or not ID_RE.match(expect_id):
        raise Refused("the job id does not match its file name")
    if job.get("model", "main") not in ("main", "unfiltered"):
        raise Refused("unknown model choice")
    via = job.get("via", "engine")
    if via not in ("engine", "app"):
        raise Refused("unknown test route")
    files = job.get("files", False)
    if files not in (True, False) or (files and via != "app"):
        raise Refused("test files can only be used on the Medusa app route")
    effort = job.get("effort", "")
    if effort not in ("", "off", "low", "medium", "high") or (effort and via != "app"):
        raise Refused("unknown effort level")
    internet = job.get("internet", False)
    if internet not in (True, False) or (internet and via != "app"):
        raise Refused("the Internet can only be used on the Medusa app route")
    real = job.get("real", False)
    if real not in (True, False) or (real and via != "app"):
        raise Refused("real memory and Library tests can only run on the Medusa app route")
    viper = job.get("viper", False)
    if viper not in (True, False) or (viper and via != "app"):
        raise Refused("picture tests can only run on the Medusa app route")
    look = job.get("look", False)
    if look not in (True, False) or (look and not viper):
        raise Refused("the before-and-after look belongs to a picture test")
    system = job.get("system", "" if via == "app" else None)
    if not isinstance(system, str) or len(system) > MAX_SYSTEM_CHARS or (via == "engine" and not system.strip()):
        raise Refused("missing or oversized instructions")
    tools = job.get("tools", [])
    if not isinstance(tools, list) or len(tools) > MAX_TOOLS:
        raise Refused("bad tool list")
    for t in tools:
        fn = t.get("function") if isinstance(t, dict) else None
        if not isinstance(fn, dict) or not isinstance(fn.get("name"), str):
            raise Refused("bad tool entry")
    params = job.get("params", {})
    if not isinstance(params, dict):
        raise Refused("bad settings")
    clean = {}
    for k, v in params.items():
        if k == "think":
            clean[k] = bool(v)
        elif k == "reasoning_effort" and v in ("none", "low", "medium", "high"):
            clean[k] = v        # how hard the model thinks before answering (engine's app-style address)
        elif k == "thinking_mode" and v in ("on", "off"):
            clean[k] = v        # Medusa's own thinking switch, for rounds sent through the app
        elif k in ALLOWED_PARAMS and isinstance(v, (int, float)) and not isinstance(v, bool):
            lo, hi = ALLOWED_PARAMS[k]
            if not lo <= v <= hi:
                raise Refused(f"setting {k} is out of range")
            clean[k] = v
        else:
            raise Refused(f"setting {k!r} is not allowed")
    tests = job.get("tests")
    if not isinstance(tests, list) or not 1 <= len(tests) <= MAX_TESTS:
        raise Refused("a job needs 1 to 40 tests")
    seen = set()
    for t in tests:
        if not isinstance(t, dict) or not isinstance(t.get("id"), str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,24}", t["id"]):
            raise Refused("bad test id")
        if t["id"] in seen:
            raise Refused("duplicate test id")
        seen.add(t["id"])
        turns = t.get("turns")
        if not isinstance(turns, list) or not 1 <= len(turns) <= MAX_TURNS:
            raise Refused("a test needs 1 to 6 messages")
        for turn in turns:
            if not isinstance(turn, str) or not turn.strip() or len(turn) > MAX_TURN_CHARS:
                raise Refused("empty or oversized test message")
        t["title"] = str(t.get("title") or t["id"])[:80]
        pic = t.get("picture", "")
        if viper:
            # Only the name of a stock picture that comes with Demi Lab; Medusa checks it again.
            if not isinstance(pic, str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,40}\.(?:jpg|png)", pic):
                raise Refused("a picture test needs the name of a stock picture")
        elif pic:
            raise Refused("only a picture test may name a picture")
        t["picture"] = pic if viper else ""
    return {"v": 1, "id": expect_id, "note": str(job.get("note") or "")[:600],
            "model": job.get("model", "main"), "via": via, "files": bool(files), "effort": effort,
            "internet": bool(internet), "real": bool(real), "viper": bool(viper), "look": bool(look),
            "system": system, "tools": tools, "params": clean,
            "tests": [{"id": t["id"], "title": t["title"], "turns": t["turns"], "picture": t["picture"]} for t in tests]}


def context_block(now: dt.datetime | None = None) -> str:
    """The date/time note Medusa puts in front of each user message."""
    now = now or dt.datetime.now().astimezone()
    tomorrow = now + dt.timedelta(days=1)
    off = now.utcoffset() or dt.timedelta(0)
    sign = "+" if off >= dt.timedelta(0) else "-"
    mins = abs(int(off.total_seconds())) // 60
    utc = now.astimezone(dt.timezone.utc)
    clock = now.strftime("%I:%M %p").lstrip("0")
    return ("[Context — current date/time, refreshed each turn; not part of your instructions]\n"
            "## Current date and time\n"
            f"Today is {now.strftime('%A, %B')} {now.day}, {now.year} ({now.strftime('%Y-%m-%d')}). "
            f"User local time is {clock} (UTC{sign}{mins // 60:02d}:{mins % 60:02d}); "
            f"current UTC time is {utc.strftime('%H:%M')}.\n"
            f"Tomorrow is {tomorrow.strftime('%A, %B')} {tomorrow.day}, {tomorrow.year} "
            f"({tomorrow.strftime('%Y-%m-%d')}) in the user's local timezone.\n"
            "Use this for any 'today', 'tomorrow', 'tonight', 'this week', or other relative-date reasoning. "
            "Do not ask for an exact date just because the user used a relative date.\n"
            "When scheduling calendar events with manage_calendar, pass local ISO datetimes resolved against "
            "this user-local date/time.\n"
            "When scheduling a task with manage_tasks, scheduled_time is in UTC: convert the user's stated "
            "local time using the UTC offset above.\n\n\n\n")


def what_changed(old: str, new: str) -> list[dict]:
    """Sentence-level differences between two versions of Demi's instructions."""
    def split(text: str) -> list[str]:
        return [s.strip() for s in re.split(r"(?<=[.!?:])\s+|\n+", text or "") if s.strip()]
    a, b = split(old), split(new)
    out: list[dict] = []
    for tag, i1, i2, j1, j2 in difflib.SequenceMatcher(a=a, b=b, autojunk=False).get_opcodes():
        if tag in ("delete", "replace"):
            out += [{"kind": "removed", "text": s[:500]} for s in a[i1:i2]]
        if tag in ("insert", "replace"):
            out += [{"kind": "added", "text": s[:500]} for s in b[j1:j2]]
    return out[:80]


# ------------------------------------------------------------------ PC load (the rings)

class Load:
    """What Demi Lab itself is using: this helper plus the AI engine (Ollama) that runs the model.

    CPU and RAM are those processes' share of the whole PC. GPU is the share of the graphics
    card's memory holding the loaded AI model. Other programs are not counted.
    """
    NAMES = ("ollama", "llama")

    def __init__(self, ollama_url: str = "") -> None:
        self.cpu = self.ram = self.gpu = None
        self.gpu_name = ""
        self.ollama = ollama_url
        self._prev = None
        self._vram_total = None
        self.ncpu = os.cpu_count() or 1
        threading.Thread(target=self._loop, daemon=True).start()

    # ---- which processes count, with their CPU seconds and memory
    def _procs_windows(self):
        k32 = ctypes.windll.kernel32
        from ctypes import wintypes

        class PE(ctypes.Structure):
            _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("th32ProcessID", wintypes.DWORD),
                        ("th32DefaultHeapID", ctypes.c_void_p), ("th32ModuleID", wintypes.DWORD),
                        ("cntThreads", wintypes.DWORD), ("th32ParentProcessID", wintypes.DWORD),
                        ("pcPriClassBase", ctypes.c_long), ("dwFlags", wintypes.DWORD), ("szExeFile", ctypes.c_wchar * 260)]

        class PMC(ctypes.Structure):
            _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + \
                       [(n, ctypes.c_size_t) for n in ("PeakWorkingSetSize", "WorkingSetSize", "a", "b", "c", "d", "PagefileUsage", "e")]

        k32.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
        k32.OpenProcess.restype = wintypes.HANDLE
        snap = k32.CreateToolhelp32Snapshot(0x2, 0)
        pids, me = [], os.getpid()
        try:
            pe = PE()
            pe.dwSize = ctypes.sizeof(PE)
            ok = k32.Process32FirstW(wintypes.HANDLE(snap), ctypes.byref(pe))
            while ok:
                name = pe.szExeFile.lower()
                if pe.th32ProcessID == me or any(n in name for n in self.NAMES):
                    pids.append(pe.th32ProcessID)
                ok = k32.Process32NextW(wintypes.HANDLE(snap), ctypes.byref(pe))
        finally:
            k32.CloseHandle(wintypes.HANDLE(snap))
        cpu = mem = 0.0
        for pid in pids:
            h = k32.OpenProcess(0x1000, False, pid)          # PROCESS_QUERY_LIMITED_INFORMATION
            if not h:
                continue
            try:
                c, e, kt, ut = (wintypes.FILETIME() for _ in range(4))
                if k32.GetProcessTimes(wintypes.HANDLE(h), ctypes.byref(c), ctypes.byref(e), ctypes.byref(kt), ctypes.byref(ut)):
                    cpu += (((kt.dwHighDateTime << 32) | kt.dwLowDateTime) + ((ut.dwHighDateTime << 32) | ut.dwLowDateTime)) / 1e7
                pmc = PMC()
                pmc.cb = ctypes.sizeof(PMC)
                if k32.K32GetProcessMemoryInfo(wintypes.HANDLE(h), ctypes.byref(pmc), pmc.cb):
                    mem += pmc.WorkingSetSize
            finally:
                k32.CloseHandle(wintypes.HANDLE(h))
        return cpu, mem

    def _procs_linux(self):
        cpu = mem = 0.0
        tick, page, me = os.sysconf("SC_CLK_TCK"), os.sysconf("SC_PAGE_SIZE"), str(os.getpid())
        for d in Path("/proc").iterdir():
            if not d.name.isdigit():
                continue
            try:
                stat = (d / "stat").read_text()
                name = stat[stat.index("(") + 1:stat.rindex(")")].lower()
                if d.name != me and not any(n in name for n in self.NAMES):
                    continue
                f = stat[stat.rindex(")") + 2:].split()
                cpu += (int(f[11]) + int(f[12])) / tick
                mem += int(f[21]) * page
            except (OSError, ValueError, IndexError):
                continue
        return cpu, mem

    def _total_ram(self) -> float:
        if os.name == "nt":
            class MS(ctypes.Structure):
                _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong)] + \
                           [(n, ctypes.c_ulonglong) for n in ("total", "b", "c", "d", "e", "f", "g")]
            ms = MS()
            ms.dwLength = ctypes.sizeof(MS)
            ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(ms))
            return float(ms.total)
        return float(os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE"))

    # ---- graphics memory holding the loaded AI model, as a share of the card
    def _gpu(self):
        try:
            if self._vram_total is None:
                flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
                out = subprocess.run(["nvidia-smi", "--query-gpu=memory.total,name", "--format=csv,noheader,nounits"],
                                     capture_output=True, text=True, timeout=4, creationflags=flags).stdout.strip().splitlines()
                total = 0.0
                for line in out:
                    mib, name = [x.strip() for x in line.split(",", 1)]
                    total += float(mib) * 1024 * 1024
                    self.gpu_name = name
                self._vram_total = total
            if not self._vram_total or not self.ollama:
                return None
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(self.ollama + "/api/ps", timeout=3) as r:
                models = json.loads(r.read(200_000) or b"{}").get("models") or []
            used = sum(float(m.get("size_vram") or 0) for m in models)
            return max(0.0, min(100.0, 100.0 * used / self._vram_total))
        except Exception:
            if self._vram_total is None:
                self._vram_total = 0.0          # no NVIDIA tool on this PC: stop asking
            return None

    def _loop(self) -> None:
        n, total_ram = 0, 0.0
        while True:
            try:
                total_ram = total_ram or self._total_ram()
                cpu, mem = self._procs_windows() if os.name == "nt" else self._procs_linux()
                now = time.time()
                if self._prev and now > self._prev[1]:
                    self.cpu = max(0.0, min(100.0, 100.0 * (cpu - self._prev[0]) / ((now - self._prev[1]) * self.ncpu)))
                self._prev = (cpu, now)
                self.ram = max(0.0, min(100.0, 100.0 * mem / total_ram)) if total_ram else None
                if n % 2 == 0:
                    self.gpu = self._gpu()
            except Exception:
                pass
            n += 1
            time.sleep(1)

    def snapshot(self) -> dict:
        r = lambda v: None if v is None else round(v)
        return {"cpu": r(self.cpu), "ram": r(self.ram), "gpu": r(self.gpu), "gpu_name": self.gpu_name}


# ------------------------------------------------------------------ the runner

def _no_name(value):
    """Results leave this PC, so the Windows user name is taken out of them, as Medusa's own log
    does: Demi sometimes writes a full path such as C:\\Users\\name\\... in a reply."""
    try:
        home = str(Path.home())
        name = Path.home().name
    except Exception:
        return value
    if not name or len(name) < 2:
        return value
    pattern = re.compile(r"(?i)(?<![A-Za-z0-9])" + re.escape(name) + r"(?![A-Za-z0-9])")

    def fix(v):
        if isinstance(v, str):
            v = v.replace(home, "<home>").replace(home.replace("\\", "/"), "<home>")
            return pattern.sub("<user>", v)
        if isinstance(v, list):
            return [fix(x) for x in v]
        if isinstance(v, dict):
            return {k: fix(x) for k, x in v.items()}
        return v
    return fix(value)


class Runner:
    def __init__(self, cfg: Config) -> None:
        self.cfg = cfg
        self.gh = GitHub(cfg)
        self.lock = threading.Lock()
        self.stop_flag = threading.Event()     # Stop pressed: halt now, stay paused
        self.quit_flag = threading.Event()
        self.load = Load(cfg.ollama)
        self.state: dict = {"status": "starting", "detail": "", "job": None, "paused": False,
                            "last_check": None, "jobs_today": 0, "error": ""}
        self.done: set[str] = set()
        self._load_done()
        # A fresh key each start. Medusa reads this file and treats a chat carrying the key as
        # a test chat: no tools run, no memory, see overlay/localstudio/lab.py.
        self.app_key = secrets.token_hex(24)
        (cfg.data / "app.key").write_text(self.app_key, encoding="ascii")

    # ---- small local records
    def _done_path(self) -> Path:
        return self.cfg.data / "done.json"

    def _load_done(self) -> None:
        try:
            rec = json.loads(self._done_path().read_text(encoding="utf-8"))
            self.done = set(rec.get("ids", []))
            self.day_counts = dict(rec.get("days", {}))
        except (OSError, ValueError):
            self.done, self.day_counts = set(), {}

    def _mark_done(self, job_id: str) -> None:
        today = dt.date.today().isoformat()
        self.done.add(job_id)
        self.day_counts = {today: self.day_counts.get(today, 0) + 1}
        tmp = self._done_path().with_suffix(".tmp")
        tmp.write_text(json.dumps({"ids": sorted(self.done)[-2000:], "days": self.day_counts}), encoding="utf-8")
        os.replace(tmp, self._done_path())

    def jobs_today(self) -> int:
        return self.day_counts.get(dt.date.today().isoformat(), 0)

    def set(self, **kw) -> None:
        with self.lock:
            self.state.update(kw)

    # ---- model
    def _model_name(self, choice: str) -> str:
        if choice == "main":
            return MODEL_MAIN
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(self.cfg.ollama + "/api/tags", timeout=10) as r:
            names = [m.get("name") or "" for m in json.loads(r.read() or b"{}").get("models", [])]
        found = next((n for n in names if UNFILTERED_MATCH in n.lower()), None)
        if not found:
            raise Refused("the unfiltered model is not installed on this PC")
        return found

    def _ask(self, model: str, job: dict, messages: list[dict], live: dict) -> dict:
        """One reply from the local model, streamed into the live view."""
        if "num_ctx" in job["params"]:
            return self._ask_sized(model, job, messages, live)
        # If the AI engine rejects the request (HTTP 400), try again with less in it, and write down
        # what it said and which form it accepted, so the cause is known instead of guessed.
        params = {k: v for k, v in job["params"].items() if k != "thinking_mode"}
        basic = {k: v for k, v in params.items() if k in ("temperature", "top_p", "max_tokens")}
        variants = [("as sent by the app", params, True),
                    ("without the thinking setting", {k: v for k, v in params.items() if k not in ("think", "reasoning_effort")}, True),
                    ("basic settings only", basic, True),
                    ("basic settings, no tools", basic, False)]
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        r, problems, used = None, [], ""
        for label, p, with_tools in variants:
            if not with_tools and not job["tools"] and problems:
                continue
            body = {"model": model, "messages": messages, "stream": True,
                    "stream_options": {"include_usage": True}, **p}
            if job["tools"] and with_tools:
                body["tools"] = job["tools"]      # offered so she behaves as in the app; never run
            req = urllib.request.Request(self.cfg.ollama + "/v1/chat/completions", data=json.dumps(body).encode(),
                                         headers={"Content-Type": "application/json"}, method="POST")
            try:
                r = opener.open(req, timeout=TURN_TIMEOUT)
                used = label
                break
            except urllib.error.HTTPError as e:
                detail = ""
                try:
                    detail = e.read(600).decode("utf-8", "replace").strip()
                except Exception:
                    pass
                problems.append(f"{label}: HTTP {e.code} {detail}"[:400])
                if e.code != 400:
                    break
        if r is None:
            raise RuntimeError("The AI engine refused the request. " + " | ".join(problems))
        with self.lock:
            live["request_note"] = used if problems else ""
        started = time.time()
        first = first_any = None
        reply, thinking, calls, finish, usage = "", "", {}, "", {}
        with r:
            for line in r:
                if self.stop_flag.is_set():
                    raise InterruptedError
                if time.time() - started > TURN_TIMEOUT:
                    finish = "timeout"
                    break
                line = line.strip()
                if not line.startswith(b"data:"):
                    continue
                data = line[5:].strip()
                if data == b"[DONE]":
                    break
                try:
                    ev = json.loads(data)
                except ValueError:
                    continue
                usage = ev.get("usage") or usage
                for ch in ev.get("choices") or []:
                    d = ch.get("delta") or {}
                    think = d.get("reasoning_content") or d.get("reasoning") or ""
                    text = d.get("content") or ""
                    if (think or text) and first_any is None:
                        first_any = time.time()
                    if text and first is None:
                        first = time.time()
                    thinking += think
                    reply += text
                    for tc in d.get("tool_calls") or []:
                        slot = calls.setdefault(tc.get("index", 0), {"name": "", "arguments": ""})
                        fn = tc.get("function") or {}
                        slot["name"] += fn.get("name") or ""
                        args = fn.get("arguments")
                        slot["arguments"] += args if isinstance(args, str) else (json.dumps(args) if args else "")
                    finish = ch.get("finish_reason") or finish
                    if len(reply) + len(thinking) > MAX_REPLY_CHARS:
                        finish = "too_long"
                with self.lock:
                    live["reply"], live["thinking"] = reply, thinking
                    live["tool_calls"] = [c["name"] for c in calls.values()]
                if finish == "too_long":
                    break
        secs = time.time() - started
        out_tokens = (usage or {}).get("completion_tokens")
        gen_secs = max(0.001, time.time() - (first_any or started))
        return {"request_form": used, "request_problems": problems, "reply": reply, "thinking": thinking,
                "tool_calls": [{"name": c["name"], "arguments": c["arguments"][:2000]} for c in calls.values()],
                "finish": finish or "stop", "seconds": round(secs, 1),
                "first_word_seconds": round((first or time.time()) - started, 1),
                "tokens": out_tokens, "tokens_per_second": round(out_tokens / gen_secs, 1) if out_tokens else None,
                "engine": self._engine(model)}

    def _engine(self, model: str) -> dict:
        """How the AI engine has the model loaded right now: memory window, and RAM / graphics memory used."""
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(self.cfg.ollama + "/api/ps", timeout=5) as r:
                models = json.loads(r.read(200_000) or b"{}").get("models") or []
            m = next((x for x in models if x.get("name") == model or x.get("model") == model), models[0] if models else None)
            if not m:
                return {}
            size, vram = float(m.get("size") or 0), float(m.get("size_vram") or 0)
            return {"context_length": m.get("context_length"), "total_gb": round(size / 2**30, 2),
                    "gpu_gb": round(vram / 2**30, 2), "ram_gb": round((size - vram) / 2**30, 2),
                    "gpu_share": round(100 * vram / size) if size else None}
        except Exception:
            return {}

    def _ask_sized(self, model: str, job: dict, messages: list[dict], live: dict) -> dict:
        """Like _ask, but loads the model with a chosen memory window (num_ctx). This needs the engine's
        own chat address, since the app-style address cannot set the window."""
        p = dict(job["params"])
        options = {k: p[k] for k in ("num_ctx", "temperature", "top_p", "top_k", "presence_penalty", "frequency_penalty") if k in p}
        if "max_tokens" in p:
            options["num_predict"] = p["max_tokens"]
        body = {"model": model, "messages": messages, "stream": True, "options": options}
        if "think" in p:
            body["think"] = p["think"]
        if job["tools"]:
            body["tools"] = job["tools"]
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        req = urllib.request.Request(self.cfg.ollama + "/api/chat", data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"}, method="POST")
        started = time.time()
        try:
            r = opener.open(req, timeout=TURN_TIMEOUT)
        except urllib.error.HTTPError as e:
            detail = ""
            try:
                detail = e.read(600).decode("utf-8", "replace").strip()
            except Exception:
                pass
            raise RuntimeError(f"The AI engine refused the request. HTTP {e.code} {detail}"[:600])
        first = None
        reply, thinking, calls, finish, last = "", "", [], "", {}
        with r:
            for line in r:
                if self.stop_flag.is_set():
                    raise InterruptedError
                if time.time() - started > TURN_TIMEOUT:
                    finish = "timeout"
                    break
                try:
                    ev = json.loads(line)
                except ValueError:
                    continue
                if ev.get("error"):
                    raise RuntimeError(f"The AI engine reported: {ev['error']}"[:600])
                m = ev.get("message") or {}
                if m.get("content") and first is None:
                    first = time.time()
                thinking += m.get("thinking") or ""
                reply += m.get("content") or ""
                for tc in m.get("tool_calls") or []:
                    fn = tc.get("function") or {}
                    args = fn.get("arguments")
                    calls.append({"name": fn.get("name") or "", "arguments": (args if isinstance(args, str) else json.dumps(args or {}))[:2000]})
                with self.lock:
                    live["reply"], live["thinking"] = reply, thinking
                    live["tool_calls"] = [c["name"] for c in calls]
                if len(reply) + len(thinking) > MAX_REPLY_CHARS:
                    finish = "too_long"
                    break
                if ev.get("done"):
                    last = ev
                    finish = finish or ev.get("done_reason") or "stop"
                    break
        ns = lambda k: round((last.get(k) or 0) / 1e9, 1)
        out_tokens, gen = last.get("eval_count"), (last.get("eval_duration") or 0) / 1e9
        return {"request_form": f"memory window {p['num_ctx']}", "request_problems": [], "reply": reply, "thinking": thinking,
                "tool_calls": calls, "finish": "tool_calls" if calls else (finish or "stop"),
                "seconds": round(time.time() - started, 1),
                "first_word_seconds": round((first or time.time()) - started, 1),
                "load_seconds": ns("load_duration"), "prompt_tokens": last.get("prompt_eval_count"),
                "prompt_seconds": ns("prompt_eval_duration"),
                "tokens": out_tokens, "tokens_per_second": round(out_tokens / gen, 1) if out_tokens and gen else None,
                "engine": self._engine(model)}

    # ---- one job
    # ---- tests sent through the real Medusa app (job "via": "app")
    def _app_call(self, method: str, path: str, form: dict | None = None, timeout: float = 30, stream: bool = False):
        data = urllib.parse.urlencode(form).encode() if form is not None else None
        req = urllib.request.Request(self.cfg.app + path, data=data, method=method,
                                     headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1"})
        r = urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=timeout)
        if stream:
            return r
        with r:
            return r.read(2_000_000)

    def _viper(self, body: dict, timeout: float = 60) -> bytes:
        """Medusa's picture-test route: a stock picture of Demi Lab's own, never one of the user's."""
        req = urllib.request.Request(self.cfg.app + "/lo/api/lab/viper", method="POST", data=json.dumps(body).encode(),
                                     headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1",
                                              "Content-Type": "application/json"})
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=timeout) as r:
            return r.read(12_000_000)

    def _viper_note(self, text: str, look: bool) -> str:
        """What Demi is told about the picture ahead of the message (the same note the Ask Demi box sends)."""
        job = json.loads(self._viper({"do": "note", "text": text, "look": look}))
        end = time.time() + TURN_TIMEOUT
        while job.get("state") in ("waiting", "running"):
            if self.stop_flag.is_set():
                raise InterruptedError()
            if time.time() > end:
                raise RuntimeError("Medusa took too long to describe the picture")
            time.sleep(0.5)
            job = json.loads(self._app_call("GET", "/lo/api/viper/job?id=" + urllib.parse.quote(str(job.get("id") or "")), timeout=20))
        if job.get("state") != "done":
            raise RuntimeError("Medusa could not describe the picture: " + str(job.get("error") or job.get("state")))
        return str((job.get("result") or {}).get("note") or "")

    def _viper_save(self, job_id: str, name: str, original: bool = False) -> str:
        """Send the test picture as it is now (or as it was opened) to the private repository."""
        data = self._viper({"do": "view", "original": original})
        ext = "png" if data[:4] == b"\x89PNG" else "jpg"
        path = f"pictures/{job_id}/{name}.{ext}"
        try:
            self.gh.write(path, data, f"Demi Lab picture {job_id} {name}")
            return path
        except Exception as e:
            return f"not sent: {type(e).__name__}"

    def _app_json(self, path: str, body: dict) -> None:
        req = urllib.request.Request(self.cfg.app + path, method="POST", data=json.dumps(body).encode(),
                                     headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1",
                                              "Content-Type": "application/json"})
        try:
            urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=20).close()
        except Exception:
            pass

    def _app_cleanup(self) -> str:
        """Have Medusa delete everything saved under the test label (memory and Library)."""
        req = urllib.request.Request(self.cfg.app + "/lo/api/lab/cleanup", method="POST", data=b"{}",
                                     headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1",
                                              "Content-Type": "application/json"})
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=60) as r:
                d = json.loads(r.read(100_000))
            text = f"deleted {int(d.get('memories') or 0)} test memories and {int(d.get('documents') or 0)} test documents"
            return text + ("; problems: " + ", ".join(str(x) for x in d.get("errors") or []) if d.get("errors") else "")
        except Exception as e:
            return f"FAILED: {type(e).__name__}"

    def _app_log(self) -> str:
        """Take Medusa's whole diagnostic log and wipe it. Used right before a test run (the
        text is thrown away) and right after (the text goes back with the results)."""
        req = urllib.request.Request(self.cfg.app + "/lo/api/diag/copy", method="POST",
                                     data=json.dumps({"clear": True, "everything": True}).encode(),
                                     headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1",
                                              "Content-Type": "application/json"})
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=60) as r:
                return str(json.loads(r.read(12_000_000)).get("text") or "")
        except Exception as e:
            return f"(the diagnostic log could not be read: {type(e).__name__})"

    def _app_ready(self) -> str:
        """'' when Medusa is open and understands test chats, otherwise why not."""
        if not self.cfg.app:
            return "This Demi Lab was started without the Medusa app's address. Update Medusa, then open Demi Lab again."
        try:
            self._app_call("GET", "/lo/api/state", timeout=8)
        except Exception:
            return "Medusa is not open. Open Medusa AI Studio and the waiting test round will start by itself."
        return ""

    def _app_chat_new(self, model: str) -> str:
        raw = self._app_call("POST", "/api/session", {"name": "Demi Lab test", "model": model,
                             "endpoint_url": self.cfg.ollama + "/v1", "skip_validation": "true"})
        sid = str(json.loads(raw).get("id") or "")
        if not re.fullmatch(r"[A-Za-z0-9_-]{6,80}", sid):
            raise RuntimeError("Medusa did not start a test chat")
        # A test chat must never teach Demi anything about you. Medusa quietly saves facts it
        # hears in a chat ("the user has a budget of 800"), and such a line from a test once
        # ended up in the real Memory. So that is switched off for this chat, and the test
        # does not run unless Medusa confirms it.
        try:
            req = urllib.request.Request(self.cfg.app + "/api/session/" + sid + "/memory-extraction", method="POST",
                                         data=json.dumps({"enabled": False}).encode(),
                                         headers={"X-Demi-Lab": self.app_key, "X-LocalStudio": "1",
                                                  "Content-Type": "application/json"})
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=20) as r:
                off = json.loads(r.read(100_000)).get("memory_extraction_enabled") is False
        except Exception:
            off = False
        if not off:
            self._app_chat_delete(sid)
            raise RuntimeError("Medusa could not switch off automatic memory for the test chat")
        return sid

    def _app_chat_delete(self, sid: str) -> None:
        try:
            self._app_call("DELETE", "/api/session/" + sid, timeout=20)
        except Exception:
            pass

    def _ask_app(self, sid: str, model: str, job: dict, turn: str, live: dict) -> dict:
        form = {"message": turn, "session": sid, "mode": "agent", "attachments": "[]",
                "lab_model": job["model"]}
        if job["system"].strip():
            form["lab_system"] = job["system"]
        if job.get("files"):     # read-only file tools, inside the made-up test folder only
            form["lab_files"] = "true"
        if job.get("internet"):  # the web helper, and only while the user's own Internet switch is on
            form["lab_web"] = "true"
        if job.get("real"):      # real memory and Library, entries marked [DEMI LAB TEST] only
            form["lab_real"] = "true"
        if job.get("viper"):     # Demi's picture tool, on the stock picture the lab opened and nothing else
            form["lab_viper"] = "true"
        for k in ("thinking_mode", "reasoning_effort"):
            if k in job["params"]:
                form[k] = job["params"][k]
        started = time.time()
        try:
            r = self._app_call("POST", "/api/chat_stream", form, timeout=TURN_TIMEOUT, stream=True)
        except urllib.error.HTTPError as e:
            detail = ""
            try:
                detail = e.read(400).decode("utf-8", "replace").strip()
            except Exception:
                pass
            if e.code == 403:
                raise RuntimeError("Medusa refused the test chat. Update Medusa to the version that matches this Demi Lab. " + detail)
            raise RuntimeError(f"Medusa answered HTTP {e.code} {detail}"[:600])
        first = None
        reply, thinking, calls, finish, metrics, final = "", "", [], "", {}, ""
        with r:
            for line in r:
                if self.stop_flag.is_set():
                    try:
                        self._app_call("POST", "/api/chat/stop/" + sid, {}, timeout=10)
                    except Exception:
                        pass
                    raise InterruptedError
                if time.time() - started > TURN_TIMEOUT:
                    finish = "timeout"
                    break
                line = line.strip()
                if not line.startswith(b"data:"):
                    continue
                data = line[5:].strip()
                if data == b"[DONE]":
                    break
                try:
                    ev = json.loads(data)
                except ValueError:
                    continue
                if not isinstance(ev, dict):
                    continue
                kind = ev.get("type")
                if kind is None and isinstance(ev.get("delta"), str):
                    if ev.get("thinking"):
                        thinking += ev["delta"]
                    else:
                        if first is None:
                            first = time.time()
                        reply += ev["delta"]
                elif kind == "tool_start":
                    calls.append({"name": str(ev.get("tool") or ""), "arguments": str(ev.get("command") or "")[:2000]})
                elif kind == "tool_output" and (ev.get("approval_required") or isinstance(ev.get("ask_user"), dict)):
                    # The app stopped to ask the user before this tool ran. Record which tool and why.
                    ask = ev.get("ask_user") if isinstance(ev.get("ask_user"), dict) else {}
                    calls.append({"name": str(ev.get("tool") or ""), "arguments": str(ev.get("command") or "")[:2000],
                                  "result": ("NEEDS APPROVAL: " + str(ask.get("reason") or ""))[:600]})
                elif kind == "tool_output" and calls and (job.get("files") or (job.get("viper") and "lsviper" in calls[-1]["name"])
                                                           or calls[-1]["name"].startswith("mcp__lskit__")):
                    # Only ever made-up test files, a stand-in answer, or arithmetic on what the test itself
                    # wrote (the exact-answer tools), so it is safe to report.
                    calls[-1]["result"] = str(ev.get("output") or ev.get("error") or "")[:1500]
                elif kind == "metrics" and isinstance(ev.get("data"), dict):
                    metrics = ev["data"]
                elif kind == "final_response":
                    final = str(ev.get("content") or ev.get("text") or "")
                    if final.strip():
                        # Medusa replaces what it showed with this text (working notes written before
                        # a tool are dropped), so this is what the user actually ends up reading.
                        reply = final
                elif kind == "error":
                    raise RuntimeError(("Medusa reported: " + str(ev.get("message") or ev.get("error") or ev.get("text") or ev))[:600])
                with self.lock:
                    live["reply"], live["thinking"] = reply, thinking
                    live["tool_calls"] = [c["name"] for c in calls]
                if len(reply) + len(thinking) > MAX_REPLY_CHARS:
                    finish = "too_long"
                    break
        num = lambda k: metrics.get(k) if isinstance(metrics.get(k), (int, float)) else None
        return {"request_form": "through Medusa", "request_problems": [], "reply": reply or final, "thinking": thinking,
                "tool_calls": calls, "finish": finish or "stop", "seconds": round(time.time() - started, 1),
                "first_word_seconds": round((first or time.time()) - started, 1),
                "tokens": num("output_tokens"), "tokens_per_second": num("tokens_per_second"),
                "prompt_tokens": num("input_tokens"), "engine": self._engine(model)}

    def run_job(self, job: dict) -> None:
        prev_system = ""
        try:
            prev_system = (self.cfg.data / "last_system.txt").read_text(encoding="utf-8")
        except OSError:
            pass
        via_app = job.get("via") == "app"
        effort_before = ""
        trial = bool(job["system"].strip())
        changes = what_changed(prev_system, job["system"]) if prev_system and trial else []
        tests_view = [{"id": t["id"], "title": t["title"], "state": "waiting", "turns": []} for t in job["tests"]]
        view = {"id": job["id"], "note": job["note"], "model": job["model"], "model_name": "",
                "changes": changes, "first_job": not prev_system and trial, "tests": tests_view, "current": -1,
                "via": "app" if via_app else "engine", "builtin": via_app and not trial,
                "files": bool(job.get("files")), "viper": bool(job.get("viper")), "look": bool(job.get("look")),
                "started": time.time()}
        result = {"v": 1, "id": job["id"], "helper": VERSION, "model": job["model"], "model_name": "",
                  "via": "app" if via_app else "engine", "files": bool(job.get("files")),
                  "effort": job.get("effort", ""), "internet": bool(job.get("internet")), "real": bool(job.get("real")),
                  "viper": bool(job.get("viper")), "look": bool(job.get("look")),
                  "started": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
                  "done": False, "stopped": False, "tests": []}
        self.set(status="running", detail="Loading the AI model", job=view, error="")
        try:
            model = self._model_name(job["model"])
        except Refused as e:
            self._finish(job, result, view, refused=str(e))
            return
        result["model_name"] = view["model_name"] = model
        if via_app:
            why = self._app_ready()
            if why:
                self._finish(job, result, view, refused=why)
                return
            try:
                app_state = json.loads(self._app_call("GET", "/lo/api/state", timeout=15))
            except Exception:
                app_state = {}
            if job.get("internet") and not app_state.get("internet"):
                # A test never switches the Internet on. The person at the PC does, or it does not run.
                self._finish(job, result, view, refused="This test needs the Internet switch on in Medusa. It is off, so the test did not run.")
                return
            if job.get("effort"):
                # The Effort button is set for the run and put back afterwards.
                effort_before = str(app_state.get("effort") or "low")
                self._app_json("/lo/api/effort", {"effort": job["effort"]})
            if job.get("real"):
                before = self._app_cleanup()     # nothing left over from an earlier run
                if before.startswith("FAILED"):
                    # No clean-up, no test: entries could not be removed afterwards either.
                    self._finish(job, result, view, refused="Medusa could not clear test entries, so the test did not run. Update Medusa.")
                    return
            if job.get("viper"):
                try:
                    have = json.loads(self._viper({"do": "models"}))
                    result["viper_models_missing"] = sorted(k for k, v in have.items() if not v)
                except Exception:
                    self._finish(job, result, view, refused="This Medusa cannot run picture tests yet. Update Medusa.")
                    return
            self._app_log()      # wipe, so the log that goes back holds this test run only
        for i, test in enumerate(job["tests"]):
            if self.stop_flag.is_set():
                break
            with self.lock:
                view["current"] = i
                tests_view[i]["state"] = "running"
                self.state["detail"] = f"Test {i + 1} of {len(job['tests'])}: {test['title']}"
            messages = [{"role": "system", "content": job["system"]}]
            rec = {"id": test["id"], "title": test["title"], "turns": [], "error": ""}
            sid = ""
            if via_app:
                try:
                    sid = self._app_chat_new(model)
                except Exception as e:
                    rec["error"] = f"{type(e).__name__}: {e}"[:1500]
            pic = bool(job.get("viper")) and not rec["error"]
            if pic:
                try:
                    info = json.loads(self._viper({"do": "open", "name": test["picture"]}))
                    rec["picture"] = {"name": test["picture"], "size": [info.get("w"), info.get("h")],
                                      "before": self._viper_save(job["id"], test["id"] + "-before", original=True)}
                except Exception as e:
                    rec["error"] = f"picture: {type(e).__name__}: {e}"[:1500]
            for n, turn in enumerate([] if rec["error"] else test["turns"]):
                live = {"user": turn, "reply": "", "thinking": "", "tool_calls": [], "live": True}
                with self.lock:
                    tests_view[i]["turns"].append(live)
                messages.append({"role": "user", "content": context_block() + turn})
                note, version = "", None
                try:
                    if pic:
                        version = json.loads(self._viper({"do": "info"})).get("v")
                        note = self._viper_note(turn, bool(job.get("look")))
                    got = self._ask_app(sid, model, job, note + turn, live) if via_app else self._ask(model, job, messages, live)
                    if pic:
                        got["note"] = note
                        after = json.loads(self._viper({"do": "info"}))
                        got["picture_changed"] = after.get("v") != version
                        got["picture_size"] = [after.get("w"), after.get("h")]
                        got["after"] = self._viper_save(job["id"], f"{test['id']}-after{n + 1}") if got["picture_changed"] else ""
                except InterruptedError:
                    rec["error"] = "stopped"
                    break
                except Exception as e:
                    rec["error"] = f"{type(e).__name__}: {e}"[:1500]
                    break
                finally:
                    with self.lock:
                        live["live"] = False
                rec["turns"].append({"user": turn, **got})
                with self.lock:
                    live.update(reply=got["reply"], thinking=got["thinking"], seconds=got["seconds"],
                                tokens_per_second=got["tokens_per_second"],
                                tool_calls=[c["name"] for c in got["tool_calls"]])
                if got["finish"] in ("timeout", "too_long") or (got["tool_calls"] and not via_app):
                    break        # the engine route never runs tools, so that conversation cannot go on
                messages.append({"role": "assistant", "content": got["reply"]})
            if sid:
                self._app_chat_delete(sid)
            if job.get("viper"):
                try:
                    self._viper({"do": "close"})
                except Exception:
                    pass
            result["tests"].append(rec)
            with self.lock:
                tests_view[i]["state"] = "stopped" if rec["error"] == "stopped" else ("failed" if rec["error"] else "done")
                tests_view[i]["error"] = rec["error"]
            if rec["error"] == "stopped":
                break
            self._post(job["id"], result)      # partial results after every test
        if via_app and effort_before:
            self._app_json("/lo/api/effort", {"effort": effort_before})
        if via_app and job.get("real"):
            result["cleanup"] = self._app_cleanup()
        if via_app:
            # Medusa's diagnostic log for this run goes back beside the results, and is wiped.
            log = self._app_log()
            try:
                self.gh.write(f"logs/{job['id']}.txt", log.encode("utf-8"), f"Demi Lab log {job['id']}")
                result["log"] = f"logs/{job['id']}.txt"
            except Exception as e:
                result["log"] = f"not sent: {type(e).__name__}"
        self._finish(job, result, view)

    def _post(self, job_id: str, result: dict) -> bool:
        try:
            self.gh.write(f"results/{job_id}.json", json.dumps(_no_name(result), indent=1, ensure_ascii=False).encode("utf-8"),
                          f"Demi Lab results {job_id}")
            return True
        except Exception as e:
            self.set(error=f"Could not post results: {type(e).__name__}"[:200])
            return False

    def _finish(self, job: dict, result: dict, view: dict, refused: str = "") -> None:
        result["stopped"] = self.stop_flag.is_set()
        result["done"] = True
        result["refused"] = refused
        result["finished"] = dt.datetime.now().astimezone().isoformat(timespec="seconds")
        posted = self._post(job["id"], result)
        with self.lock:
            view["finished"] = time.time()
            view["refused"] = refused
        hist = {"view": view, "note": job["note"], "posted": posted}
        (self.cfg.data / "history" / f"{job['id']}.json").write_text(
            json.dumps(hist, ensure_ascii=False), encoding="utf-8")
        if not refused:
            if job["system"].strip():
                (self.cfg.data / "last_system.txt").write_text(job["system"], encoding="utf-8")
        self._mark_done(job["id"])

    # ---- the loop
    def _next_job(self) -> tuple[str, bytes] | None:
        jobs = sorted(f["name"] for f in self.gh.list("jobs") if f.get("name", "").endswith(".json"))
        finished = {f["name"][:-5] for f in self.gh.list("results") if f.get("name", "").endswith(".json")}
        for name in jobs:
            job_id = name[:-5]
            if job_id in self.done or not ID_RE.match(job_id):
                continue
            if job_id in finished:
                # Results already exist (for example from before a reinstall): never run a job twice.
                try:
                    if json.loads(self.gh.read(f"results/{name}")).get("done"):
                        self.done.add(job_id)
                        continue
                except Exception:
                    pass
            return job_id, self.gh.read(f"jobs/{name}")
        return None

    def loop(self) -> None:
        while not self.quit_flag.is_set():
            if self.stop_flag.is_set():
                self.set(status="paused", paused=True, detail="Stopped. Press Resume to let testing continue.")
                self.quit_flag.wait(1)
                continue
            try:
                self.set(paused=False, jobs_today=self.jobs_today())
                # Demi's replies only ever go to a private repository. Checked before every round.
                if not self.gh.is_private():
                    self.set(status="error", error="The repository is public. Demi Lab only works with a private one, "
                                                   "so nothing was run or posted.")
                    self.quit_flag.wait(60)
                    continue
                if self.jobs_today() >= JOBS_PER_DAY:
                    self.set(status="idle", detail=f"Daily limit reached ({JOBS_PER_DAY} test rounds). Continues tomorrow.")
                    self.quit_flag.wait(60)
                    continue
                nxt = self._next_job()
                self.set(last_check=time.time(), error="")
                if not nxt:
                    self.set(status="idle", detail="Waiting for Claude's next test round")
                    self.quit_flag.wait(self.cfg.poll)
                    continue
                job_id, raw = nxt
                try:
                    job = check_job(raw, job_id)
                except Refused as e:
                    self._finish({"id": job_id, "note": "", "system": ""},
                                 {"v": 1, "id": job_id, "helper": VERSION, "tests": []},
                                 {"id": job_id, "note": "", "tests": [], "changes": [], "current": -1,
                                  "started": time.time()}, refused=str(e))
                    continue
                if job["via"] == "app":
                    why = self._app_ready()
                    if why:        # leave the round waiting; it is not used up
                        self.set(status="error", error=why)
                        self.quit_flag.wait(max(self.cfg.poll, 10))
                        continue
                self.run_job(job)
                self.set(status="idle", detail="Round finished. Waiting for Claude's next test round",
                         jobs_today=self.jobs_today())
            except urllib.error.HTTPError as e:
                hint = {401: "GitHub refused the key. Run DEMI-LAB-SETUP.bat again with a new key.",
                        403: "GitHub refused the request (key permissions or rate limit).",
                        404: "GitHub cannot find the repository. Check its name and the key's access."}.get(e.code, f"GitHub error {e.code}")
                self.set(status="error", error=hint)
                self.quit_flag.wait(60)
            except Exception as e:
                self.set(status="error", error=f"{type(e).__name__}: {e}"[:200])
                self.quit_flag.wait(30)

    def snapshot(self) -> dict:
        with self.lock:
            snap = json.loads(json.dumps(self.state))
        snap["load"] = self.load.snapshot()
        snap["repo"] = self.cfg.repo
        snap["version"] = VERSION
        snap["limit"] = JOBS_PER_DAY
        return snap

    def history(self) -> list[dict]:
        out = []
        for p in sorted((self.cfg.data / "history").glob("*.json"), key=lambda x: x.stat().st_mtime, reverse=True)[:60]:
            try:
                v = json.loads(p.read_text(encoding="utf-8"))["view"]
                out.append({"id": v["id"], "note": v.get("note", ""), "tests": len(v.get("tests", [])),
                            "finished": v.get("finished"), "refused": v.get("refused", "")})
            except Exception:
                continue
        return out

    def history_item(self, job_id: str) -> dict | None:
        if not ID_RE.match(job_id):
            return None
        p = self.cfg.data / "history" / f"{job_id}.json"
        try:
            return json.loads(p.read_text(encoding="utf-8"))["view"]
        except Exception:
            return None


# ------------------------------------------------------------------ the live view window

def make_server(runner: Runner, port: int) -> ThreadingHTTPServer:
    key = secrets.token_urlsafe(24)       # only the page this helper serves can use the buttons
    page = (HERE / "live.html").read_text(encoding="utf-8").replace("__KEY__", key)
    static = {"/logo.svg": ("image/svg+xml", HERE / "logo.svg")}
    fonts = next((d for d in (HERE.parent / "app" / "localstudio" / "static" / "fonts",
                              HERE.parent / "overlay" / "localstudio" / "static" / "fonts") if d.is_dir()), HERE)
    for name in ("SourceSerif4-normal-latin.woff2", "SourceSerif4-italic-latin.woff2"):
        static["/" + name] = ("font/woff2", fonts / name)
    static["/snakes.js"] = ("text/javascript; charset=utf-8", fonts.parent / "snakes.js")   # Medusa's own snakes
    look_file = runner.cfg.data.parent / "look.json"     # written by Medusa: its colours, font and snake settings

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def _ok_host(self) -> bool:
            host = (self.headers.get("Host") or "").split(":")[0].lower()
            return host in ("127.0.0.1", "localhost")

        def _send(self, code: int, body: bytes, ctype: str) -> None:
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Content-Security-Policy",
                             "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; "
                             "img-src 'self'; font-src 'self'; connect-src 'self'; frame-ancestors 'none'")
            self.end_headers()
            self.wfile.write(body)

        def _json(self, obj, code: int = 200) -> None:
            self._send(code, json.dumps(obj).encode(), "application/json")

        def _authed(self) -> bool:
            return hmac.compare_digest(self.headers.get("X-Lab-Key", ""), key)

        def do_GET(self):
            if not self._ok_host():
                return self._send(403, b"", "text/plain")
            path = urllib.parse.urlsplit(self.path).path
            if path == "/":
                return self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
            if path in static:
                ctype, f = static[path]
                try:
                    return self._send(200, f.read_bytes(), ctype)
                except OSError:
                    return self._send(404, b"", "text/plain")
            if not self._authed():
                return self._send(403, b"", "text/plain")
            if path == "/look":
                try:
                    return self._json(json.loads(look_file.read_text(encoding="utf-8")))
                except Exception:
                    return self._json({})
            if path == "/state":
                return self._json(runner.snapshot())
            if path == "/history":
                return self._json(runner.history())
            if path.startswith("/history/"):
                item = runner.history_item(path[len("/history/"):])
                return self._json(item, 200 if item else 404)
            self._send(404, b"", "text/plain")

        def do_POST(self):
            if not self._ok_host() or not self._authed():
                return self._send(403, b"", "text/plain")
            if self.path == "/stop":
                runner.stop_flag.set()
                return self._json({"ok": True})
            if self.path == "/resume":
                runner.stop_flag.clear()
                return self._json({"ok": True})
            self._send(404, b"", "text/plain")

    last = None
    for p in range(port, port + 20):
        try:
            return ThreadingHTTPServer(("127.0.0.1", p), Handler)
        except OSError as e:
            last = e
    raise SystemExit(f"No free port for the Demi Lab window: {last}")


def main() -> None:
    cfg = Config()
    runner = Runner(cfg)
    server = make_server(runner, cfg.port)
    url = f"http://127.0.0.1:{server.server_address[1]}/"
    (cfg.data / "window.url").write_text(url, encoding="utf-8")
    print(f"Demi Lab {VERSION} running. Window: {url}", flush=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        runner.loop()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
