"""Medusa AI Studio: a privacy-first layer on top of Odysseus.

app.py calls ``install_early()`` right after reading .env (before the rest of
Odysseus is imported) and ``install(app)`` once the FastAPI app exists.
"""

import asyncio
import contextlib
import hmac
import json
import logging
import threading
import time
import os
import re
import secrets
import sys
from pathlib import Path

logger = logging.getLogger("localstudio")

HERE = Path(__file__).resolve().parent
APP_ROOT = HERE.parent

# ------------------------------------------------------------------ privacy deny list
# On top of Odysseus's own list (.ssh, .env, keys...): places where browsers,
# password managers, wallets and Windows keep logins and secrets. The agent
# cannot read anything under these, even though it can read your user folder.
_DENY_DIR_PARTS = (
    "/google/chrome/user data", "/microsoft/edge/user data", "/bravesoftware/",
    "/mozilla/firefox/profiles", "/opera software/", "/vivaldi/user data", "/chromium/user data",
    "/thunderbird/profiles",
    "/microsoft/credentials", "/microsoft/protect", "/microsoft/crypto", "/microsoft/vault",
    "/microsoft/systemcertificates", "/microsoft/windows/recent",
    "/bitwarden", "/1password", "/keepass", "/lastpass", "/dashlane", "/nordpass", "/proton pass",
    "/roboform", "/enpass", "/keeper",
    "/discord/local storage", "/discord/leveldb", "/telegram desktop/tdata", "/signal/",
    "/whatsapp", "whatsappdesktop", "/steam/config", "/exodus/", "/electrum/", "/ethereum/keystore", "/atomic/",
    "/metamask", "/ledger live", "/.aws/", "/.azure/", "/.kube/", "/.docker/", "/.config/gh/",
    "/.gcloud", "/gcloud/", "/expressvpn", "/nordvpn", "/openvpn/config",
    "/localaistudio/data/", "/localaistudio/app/data/",
)
_DENY_FILES = {
    "login data", "login data for account", "web data", "cookies", "network persistent state",
    "logins.json", "key3.db", "key4.db", "cookies.sqlite", "formhistory.sqlite", "signons.sqlite",
    "places.sqlite", "local state", "wallet.dat", ".git-credentials", ".pypirc", ".npmrc",
    "credentials", "credentials.json", "token.json", "hosts.yml", "ntuser.dat", "sam", "system",
    "security", ".env", "secrets.json",
}
_DENY_EXT = (".kdbx", ".kdb", ".pfx", ".p12", ".pem", ".key", ".ppk", ".ovpn", ".keychain",
             ".agilekeychain", ".opvault", ".1pif", ".gpg", ".asc", ".jks", ".keystore")


def _extra_sensitive(path: str) -> bool:
    p = "/" + re.sub(r"[\\/]+", "/", str(path or "")).casefold().strip("/") + "/"
    name = p.rstrip("/").rsplit("/", 1)[-1].rstrip(". ")
    # A protected place is a FOLDER (WhatsApp's data, a password manager's store). An ordinary file whose
    # name merely contains the word ("WhatsApp Image 2026-01-01.jpeg" in Downloads) is not inside one.
    is_file_name = bool(re.search(r"\.[a-z0-9]{1,5}$", name))
    where = p.rstrip("/").rsplit("/", 1)[0] + "/" if is_file_name else p
    if any(part in where for part in _DENY_DIR_PARTS):
        return True
    return name in _DENY_FILES or name.endswith(_DENY_EXT)


def _patch_approval_gate() -> None:
    """Never stop a chat to ask "Allow this task to continue?".

    Odysseus stops and asks once any tool result is in the chat, before later tool calls. In
    Medusa the model cannot run code or change files on the PC, and nothing reaches the web
    except one short question through the checkpoint in webguard.py, which still inspects every
    question. The owner asked for the prompt to be removed everywhere, including the last case
    (saving or changing a memory or a document after web content was read).
    Requests made with an API token keep the upstream rule unchanged.
    """
    from src import tool_capabilities as tc
    cls = tc.ToolRunSecurityContext
    original = cls.decision_for
    if getattr(original, "_localstudio", False):
        return

    def decision_for(self, tool_name, content=None):
        decision = original(self, tool_name, content)
        if decision.allowed or self.delegated_credential:
            return decision
        return tc.ToolGateDecision(True)

    decision_for._localstudio = True
    cls.decision_for = decision_for


def _patch_glob_case() -> None:
    """File-name search ignores upper and lower case, as Windows file names do.

    Upstream matches case exactly, so a search for '*Lisbon*' missed 'trip-to-lisbon.docx'.
    """
    try:
        from src.agent_tools import filesystem_tools as ft
        original = ft._glob_to_regex
        if getattr(original, "_localstudio", False):
            return

        def any_case(pat: str):
            return re.compile(original(pat).pattern, re.IGNORECASE)
        any_case._localstudio = True
        ft._glob_to_regex = any_case
    except Exception:
        logger.exception("Could not make file-name search ignore case")


def _patch_path_policy() -> None:
    from src.agent_runtime import path_policy
    original = path_policy._is_sensitive_path
    if getattr(original, "_localstudio", False):
        return

    def is_sensitive(resolved: str) -> bool:
        return original(resolved) or _extra_sensitive(resolved)

    is_sensitive._localstudio = True
    for mod in list(sys.modules.values()):
        if getattr(mod, "_is_sensitive_path", None) is original:
            mod._is_sensitive_path = is_sensitive
    path_policy._is_sensitive_path = is_sensitive


def _patch_builtin_mcp() -> None:
    from src import builtin_mcp as b
    for gone in ("email", "image_gen"):
        b._BUILTIN_SERVERS.pop(gone, None)
    b._BUILTIN_NPX_SERVERS.clear()  # no Playwright web browser in the main app
    b._BUILTIN_SERVERS["lsweb"] = ("localstudio/web_agent_server.py", "Medusa AI Studio: Web helper")
    b._BUILTIN_SERVERS["lsfiles"] = ("localstudio/files_server.py", "Medusa AI Studio: File export")
    b._BUILTIN_SERVICE_ENV["lsweb"] = ("LS_OLLAMA_URL", "LS_MODEL_MAIN", "LS_MODEL_VISION",
                                       "LS_KEEP_ALIVE", "LS_WEB_MODEL", "LS_SEARXNG_URL", "LS_WEB_LOG")
    try:
        # Where the helper notes what each search and page did, so a failed lookup can be explained.
        from localstudio import diag
        os.environ["LS_WEB_LOG"] = str(diag.web_log())
    except Exception:
        logger.exception("Could not set the web helper's log")
    b._BUILTIN_SERVICE_ENV["lsfiles"] = ()
    # Exact answers: arithmetic, dates, text counting, spreadsheet totals. No network, nothing written.
    b._BUILTIN_SERVERS["lskit"] = ("localstudio/kit_server.py", "Medusa AI Studio: Exact answers")
    b._BUILTIN_SERVICE_ENV["lskit"] = ()
    # Demi's picture editing: the helper only passes her steps to this app, with a key made at startup.
    b._BUILTIN_SERVERS["lsviper"] = ("localstudio/viper_server.py", "Medusa AI Studio: Picture editing")
    b._BUILTIN_SERVICE_ENV["lsviper"] = ("LS_VIPER_URL", "LS_VIPER_KEY")
    try:
        from localstudio import viper_api
        os.environ["LS_VIPER_URL"] = "http://127.0.0.1:" + os.environ.get("APP_PORT", "7000")
        os.environ["LS_VIPER_KEY"] = viper_api.DEMI_KEY
    except Exception:
        logger.exception("Could not set up picture editing for the assistant")


def find_ffmpeg() -> str:
    """Make sure the video tools can find ffmpeg and ffprobe.

    They are looked up on PATH only. Medusa is started from a shortcut, and its PATH can miss
    an ffmpeg that works fine in a terminal (installed after the last sign-in, or by winget,
    Chocolatey or Scoop, or just unzipped somewhere). So the usual places are searched and the
    folder that holds both programs is added to this process's PATH. Returns that folder.
    """
    import glob
    import shutil
    if shutil.which("ffmpeg") and shutil.which("ffprobe"):
        return os.path.dirname(shutil.which("ffmpeg"))
    exe = ".exe" if os.name == "nt" else ""
    folders = []
    if os.name == "nt":
        try:  # the PATH as Windows has it now, not as it was when this process started
            import winreg
            for hive, key in ((winreg.HKEY_CURRENT_USER, "Environment"),
                              (winreg.HKEY_LOCAL_MACHINE, r"SYSTEM\CurrentControlSet\Control\Session Manager\Environment")):
                try:
                    with winreg.OpenKey(hive, key) as k:
                        folders += [os.path.expandvars(p) for p in str(winreg.QueryValueEx(k, "Path")[0]).split(";") if p.strip()]
                except OSError:
                    pass
        except Exception:
            pass
        local = os.environ.get("LOCALAPPDATA", "")
        home = os.path.expanduser("~")
        patterns = [
            os.path.join(local, "Microsoft", "WinGet", "Links"),
            os.path.join(local, "Microsoft", "WinGet", "Packages", "*ffmpeg*", "*", "bin"),
            os.path.join(local, "Microsoft", "WinGet", "Packages", "*FFmpeg*", "*", "bin"),
            os.path.join(local, "Microsoft", "WinGet", "Packages", "*ffmpeg*", "bin"),
            os.path.join(local, "Programs", "ffmpeg*", "bin"),
            r"C:\ffmpeg\bin", r"C:\ffmpeg*\bin", r"C:\ffmpeg", r"C:\Tools\ffmpeg*\bin",
            r"C:\Program Files\ffmpeg*\bin", r"C:\Program Files (x86)\ffmpeg*\bin",
            r"C:\Program Files\ffmpeg*", r"C:\ProgramData\chocolatey\bin",
            os.path.join(home, "scoop", "shims"), os.path.join(home, "ffmpeg*", "bin"),
            os.path.join(home, "Downloads", "ffmpeg*", "bin"), os.path.join(home, "Documents", "ffmpeg*", "bin"),
            os.path.join(home, "Desktop", "ffmpeg*", "bin"),
        ]
        for pattern in patterns:
            folders += sorted(glob.glob(pattern), reverse=True)
    else:
        folders += ["/usr/bin", "/usr/local/bin", "/opt/homebrew/bin"]
    for folder in folders:
        try:
            if os.path.isfile(os.path.join(folder, "ffmpeg" + exe)) and os.path.isfile(os.path.join(folder, "ffprobe" + exe)):
                os.environ["PATH"] = folder + os.pathsep + os.environ.get("PATH", "")
                return folder
        except OSError:
            continue
    return ""


def install_early() -> None:
    """Before Odysseus loads: lock the network, extend the deny list, swap helpers."""
    from localstudio import netguard
    netguard.install()
    try:
        _ff = find_ffmpeg()
        logger.info("Video tools: ffmpeg %s", ("found in " + _ff) if _ff else "NOT FOUND (videos cannot be looked at)")
    except Exception:
        logger.exception("Could not look for ffmpeg")
    os.environ["AUTH_ENABLED"] = os.environ.get("AUTH_ENABLED", "false")
    os.environ.setdefault("ODYSSEUS_BROWSER_MCP_REQUIRE_CACHE", "1")
    _patch_path_policy()
    _patch_glob_case()
    try:
        _patch_approval_gate()
    except Exception:
        logger.exception("Could not narrow the approval prompt")
    _patch_builtin_mcp()
    from src import tool_execution
    from localstudio import policy
    policy.wrap_tool_executor(tool_execution)
    policy.patch_path_message()
    try:
        policy.patch_media_paths()
    except Exception:
        logger.exception("Could not let the picture tool read the user folder")
    policy.patch_authority()
    policy.patch_mcp_prompt()
    policy.patch_capabilities()
    policy.patch_effect_notes()
    _patch_path_policy()  # again, for modules that imported the old function meanwhile


# ------------------------------------------------------------------ app wiring

_CSP_FRAME = ("default-src 'none'; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; "
              "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; "
              "media-src 'self' data: blob:; connect-src 'none'; form-action 'none'; "
              "frame-ancestors 'self'")


def _tighten_csp(value: str) -> str:
    value = value.replace(" https://cdn.jsdelivr.net", "")
    value = re.sub(r"(img-src [^;]*?) https:", r"\1", value)
    return value


# Keyboard shortcuts that would open features this build removed.
_REMOVED_KEYBINDS = ("open_calendar", "open_compare", "open_cookbook", "open_research",
                     "open_skills", "open_notes", "open_tasks", "open_gallery", "incognito")
# Secret header for this process's own calls to routes that are closed to the browser.
_INTERNAL = secrets.token_hex(16)


def _seed_settings() -> None:
    from src.settings import load_settings, save_settings, load_features, save_features
    from localstudio.policy import BLOCKED_TOOLS
    # Odysseus' own web search / fetch / deep research stay off: the only way out is the
    # isolated web helper, behind the Internet switch.
    f = dict(load_features())
    f.update(web_search=False, web_fetch=False, deep_research=False)
    save_features(f)
    s = load_settings()
    kb = dict(s.get("keybinds") or {})
    kb.update({k: "" for k in _REMOVED_KEYBINDS})
    # No keyboard shortcuts at all, apart from Escape.
    for k in ("search", "toggle_sidebar", "new_session", "fav_session", "star_session", "delete_session",
              "admin_panel", "tts", "incognito", "settings", "focus_input", "open_calendar", "open_compare",
              "open_cookbook", "open_research", "open_gallery", "open_library", "open_memory", "open_skills",
              "open_notes", "open_tasks", "open_theme", *list(kb.keys())):
        if k != "cancel":
            kb[k] = ""
    s["keybinds"] = kb
    s["disabled_tools"] = sorted(set(s.get("disabled_tools") or []) | set(BLOCKED_TOOLS))
    home = str(Path.home())
    roots = [r for r in (s.get("tool_path_extra_roots") or []) if r]
    if home not in roots:
        roots.append(home)
    s["tool_path_extra_roots"] = roots
    save_settings(s)


def _patch_prefs() -> None:
    """Skills are not part of this build: Odysseus' bundled skills (terminal recovery,
    scheduling, web research ...) do not fit these tools, so they are neither listed in
    the prompt nor created automatically from chats."""
    import routes.chat_helpers as ch
    original = ch.load_prefs_for_user
    if getattr(original, "_localstudio", False):
        return

    def load_prefs(user, *args, **kwargs):
        prefs = dict(original(user, *args, **kwargs) or {})
        prefs["skills_enabled"] = False
        prefs["auto_skills"] = False
        return prefs

    load_prefs._localstudio = True
    ch.load_prefs_for_user = load_prefs

    # The agent loop lists skills on its own path too: nothing to list or match.
    from services.memory.skills import SkillsManager
    if not getattr(SkillsManager.index_for, "_localstudio", False):
        def no_index(self, *a, **k):
            return []
        def no_relevant(self, *a, **k):
            return []
        no_index._localstudio = True
        SkillsManager.index_for = no_index
        SkillsManager.get_relevant_skills = no_relevant


def _enable_tool_calls(ep_id: str) -> None:
    """Mark the local engine as able to take real tool calls.

    Odysseus leaves tool schemas out for Ollama's /v1 address unless the endpoint says it supports
    them. Without this Demi is told to use tools but is never handed any, so she writes the calls
    as text in her reply and nothing runs. Registration does not update an endpoint that already
    exists, so the flag is set here on every start.
    """
    try:
        from core.database import ModelEndpoint, SessionLocal
        db = SessionLocal()
        try:
            ep = db.query(ModelEndpoint).filter(ModelEndpoint.id == ep_id).first()
            if ep is not None and ep.supports_tools is not True:
                ep.supports_tools = True
                db.commit()
        finally:
            db.close()
    except Exception:
        logger.exception("Could not switch on tool calls for the local engine")


WARMUP_NAME = "Medusa warm-up (internal)"  # static/js/sessions.js hides a chat with this name


async def _warm_up(port: str, base: str) -> None:
    """Load the model and have it read Demi's instructions and tool list once, when the app opens.

    The first message after the model loads otherwise waits about 45 seconds (loading, then reading
    roughly 10,000 tokens of instructions and tools). One throwaway "hi" in a test chat (no tools
    run, no memory, deleted straight after) pays that cost before the user types anything; the
    engine then reuses what it has read. Set LS_NO_WARMUP=1 to switch this off.
    """
    if os.environ.get("LS_NO_WARMUP"):
        return
    import httpx
    from localstudio import lab, state
    root = f"http://127.0.0.1:{port}"
    sid = ""
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(300, connect=10), trust_env=False) as c:
            r = await c.post(root + "/api/session", data={"name": WARMUP_NAME, "model": state.MODEL_MAIN,
                                                          "endpoint_url": base, "skip_validation": "true"})
            sid = str((r.json() or {}).get("id") or "")
            if not sid:
                return
            # Same instructions and tools as a real chat right now (Internet wording included), so the
            # first real message reuses what the engine read. No tool call of this chat ever runs.
            lab.mark(sid, web=True, warm=True)
            try:
                async with c.stream("POST", root + "/api/chat_stream",
                                    data={"message": "hi", "session": sid, "mode": "agent",
                                          "attachments": "[]"}) as resp:
                    async for _ in resp.aiter_bytes():
                        pass
                logger.info("Warm-up finished")
            finally:
                await c.delete(root + "/api/session/" + sid)
    except asyncio.CancelledError:
        raise
    except Exception as e:
        logger.info("Warm-up skipped: %s", e)


async def _register_endpoint() -> None:
    """Tell Odysseus about the local Ollama server (idempotent: it dedupes)."""
    import httpx
    from localstudio import state
    port = os.environ.get("APP_PORT", "7000")
    base = state.OLLAMA_URL + "/v1"
    for attempt in range(60):
        pinned = [state.MODEL_MAIN, state.MODEL_VISION]
        alt = await asyncio.to_thread(state.unfiltered_model, True)
        if alt:
            pinned.append(alt)
        await asyncio.sleep(2 if attempt else 1)
        try:
            async with httpx.AsyncClient(timeout=30, trust_env=False) as c:
                r = await c.post(f"http://127.0.0.1:{port}/api/model-endpoints",
                                 headers={"X-LocalStudio-Internal": _INTERNAL},
                                 data={"base_url": base, "name": "Local (Ollama)", "skip_probe": "true", "supports_tools": "true",
                                       "pinned_models": json.dumps(pinned)})
            if r.status_code < 300:
                ep_id = (r.json() or {}).get("id")
                if ep_id:
                    await asyncio.to_thread(_enable_tool_calls, ep_id)
                    state.set_endpoint(ep_id, base)
                    logger.info("Medusa AI Studio endpoint ready (%s)", ep_id)
                    await _warm_up(port, base)
                    return
            logger.info("Endpoint registration answered %s", r.status_code)
        except Exception as e:
            logger.debug("Endpoint registration waiting: %s", e)
    logger.warning("Could not register the Ollama endpoint")


def _patch_speed() -> None:
    """Remove fixed delays before every reply, and use the engine's real context size.

    1. Odysseus looks for a tool search service (ChromaDB) that Medusa does not ship. It retried
       every 30 seconds and each retry held a message up for 1.5 seconds. Now it tries once.
    2. Before each reply it asked the engine three questions to learn the context size (about a
       second in all, twice per message) and then used 131072 from a built-in table. The engine
       is actually started with OLLAMA_CONTEXT_LENGTH (32768), so the usage figure read four
       times too low and long chats could overflow without being trimmed. Now the real size is
       used directly, with no questions asked.
    """
    import os
    from localstudio import state
    try:
        from src import tool_index
        tool_index._RETRY_INTERVAL = 10 ** 9
    except Exception:
        logger.exception("Could not stop the tool search retries")
    from src import model_context as mc
    original = mc._get_context_length_cached
    if getattr(original, "_localstudio", False):
        return
    try:
        real = int(os.environ.get("OLLAMA_CONTEXT_LENGTH") or 32768)
    except ValueError:
        real = 32768
    base = state.OLLAMA_URL

    def _get_context_length_cached(endpoint_url, model):
        if str(endpoint_url or "").startswith(base):
            return real, True
        return original(endpoint_url, model)

    _get_context_length_cached._localstudio = True
    mc._get_context_length_cached = _get_context_length_cached


def _patch_document_owner() -> None:
    """Medusa has one user and no sign-in, so a chat has no owner. Odysseus saves a document
    under the chat's owner (none) but answers "which documents do I have?" with nothing at all
    when the asker has no owner, so Demi always said the Library was empty and could not read
    back or delete a document she had just saved. An ownerless chat now sees the ownerless
    documents, which here is the whole Library."""
    from src.agent_tools import document_tools
    original = document_tools._owned_document_query

    def owned(query, Document, owner):
        if owner is None:
            return query.filter(Document.owner.is_(None))
        return original(query, Document, owner)

    document_tools._owned_document_query = owned


def install(app) -> None:
    from fastapi import HTTPException, Request
    from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
    from localstudio import phone, router as lrouter, state

    try:
        _patch_speed()
    except Exception:
        logger.exception("Could not apply the start-of-reply speed-ups")

    try:
        _patch_document_owner()
    except Exception:
        logger.exception("Could not fix the Library listing")

    from localstudio import diag
    try:
        diag.install_logging()
    except Exception:
        logger.exception("Could not start the diagnostic log")

    try:
        _seed_settings()
    except Exception:
        logger.exception("Could not seed Medusa AI Studio settings")

    try:
        _patch_prefs()
    except Exception:
        logger.exception("Could not switch off skills")

    original_lifespan = app.router.lifespan_context

    @contextlib.asynccontextmanager
    async def lifespan(a):
        async with original_lifespan(a):
            task = asyncio.create_task(_register_endpoint())
            # Phone access on: make sure the phone keeper is running (it starts Medusa for a paired phone).
            # With Phone access off it only answers a browser on this PC (the bookmark).
            threading.Thread(target=phone.keeper, args=(phone.enabled(), phone.enabled()), daemon=True).start()
            try:
                yield
            finally:
                task.cancel()
                try:
                    from . import viper_ai
                    viper_ai.unload()
                except Exception:
                    pass

    app.router.lifespan_context = lifespan

    # Server-side code execution is switched off entirely: the assistant writes
    # PowerShell for you to run yourself, and these routes would run commands.
    _NO_EXEC = ("/api/shell/", "/api/codex", "/api/claude/")
    # Removed features that change things: email, Cookbook (starts model servers) and
    # adding model providers (the two local models are fixed; only this process registers them).
    _NO_WRITE = ("/api/email", "/api/cookbook", "/api/model-endpoints",
                 # Features Medusa does not have, whose routes could start a program on this PC or act on a
                 # timer: adding tool servers (a "server" is any program), scheduled tasks, skills, webhooks.
                 "/api/mcp", "/api/tasks", "/api/skills", "/api/webhooks", "/api/v1/chat", "/api/hwfit")

    @app.middleware("http")
    async def _localstudio_headers(request: Request, call_next):
        path = request.url.path
        # Anything that did not come straight from this PC must be a paired phone.
        refused = phone.gate(request)
        if refused:
            return JSONResponse({"detail": refused[1]}, status_code=refused[0],
                                headers={"Cache-Control": "no-store"})
        phone.note_request(request)
        if request.method not in ("GET", "HEAD", "OPTIONS") and not phone.is_remote(request):
            # (A paired phone's requests are checked the same way inside phone.gate.) A change may only be asked for by Medusa's own page. Another website open in a browser on this
            # PC can aim a form at 127.0.0.1; the browser says where such a request came from, and it is refused.
            origin = (request.headers.get("origin") or "").strip().lower()
            host = (request.headers.get("host") or "").strip().lower()
            site = (request.headers.get("sec-fetch-site") or "").strip().lower()
            if site == "cross-site" or (origin and origin.split("://", 1)[-1] != host):
                diag.write("page-request", f"{request.method} {path} refused: it came from another site")
                return JSONResponse({"detail": "That request did not come from Medusa's own page."}, status_code=403,
                                    headers={"Cache-Control": "no-store"})
        if path.startswith(_NO_EXEC):
            return JSONResponse({"detail": "Running commands is disabled in Medusa AI Studio."}, status_code=403)
        if (path.startswith(_NO_WRITE) and request.method not in ("GET", "HEAD", "OPTIONS")
                and not hmac.compare_digest(request.headers.get("X-LocalStudio-Internal", ""), _INTERNAL)):
            return JSONResponse({"detail": "This feature is not part of Medusa AI Studio."}, status_code=403)
        _t0 = time.time()
        try:
            response = await call_next(request)
        except Exception as e:
            diag.write("page-request", f"{request.method} {path} FAILED: {e!r}", ms=int((time.time() - _t0) * 1000))
            raise
        if (path.startswith(("/api/", "/lo/")) and not path.startswith(("/lo/api/diag", "/lo/static"))
                and (response.status_code >= 400 or request.method != "GET" or time.time() - _t0 > 1.0)):
            diag.write("page-request", f"{request.method} {path} -> {response.status_code}", ms=int((time.time() - _t0) * 1000))
        if path.startswith("/api/chat") and request.method == "POST" and hasattr(response, "body_iterator") \
                and "event-stream" in (response.headers.get("content-type") or ""):
            response.body_iterator = diag.watch_stream(response.body_iterator, path)
        if path == "/lo/frame":
            for h in ("X-Frame-Options", "Content-Security-Policy"):
                if h in response.headers:
                    del response.headers[h]
            response.headers["Content-Security-Policy"] = _CSP_FRAME
        else:
            csp = response.headers.get("Content-Security-Policy")
            if csp:
                response.headers["Content-Security-Policy"] = _tighten_csp(csp)
        return response

    def _require_app_header(request: Request) -> None:
        # A custom header cannot be sent cross-site without a CORS preflight,
        # so other websites cannot flip these switches through your browser.
        if request.headers.get("x-localstudio") != "1":
            raise HTTPException(403, "Missing Medusa AI Studio header")

    @app.get("/lo/api/load")
    async def lo_load():
        # The three rings: what Medusa and its AI engine are using right now. Numbers only.
        from localstudio import load as lload
        return JSONResponse(lload.snapshot(state.OLLAMA_URL), headers={"Cache-Control": "no-store"})

    @app.get("/lo/api/state")
    async def lo_state():
        alt = await asyncio.to_thread(state.unfiltered_model)
        return {"internet": state.internet_enabled(),
                "unfiltered": state.unfiltered_enabled(),
                "unfiltered_installed": bool(alt),
                "effort": state.effort(),
                "unfiltered_label": state.UNFILTERED_LABEL,
                "models": {"main": state.MODEL_LABELS[state.MODEL_MAIN],
                           "vision": state.MODEL_LABELS[state.MODEL_VISION]},
                "labels": state.MODEL_LABELS,
                "web_calls_per_message": state.WEB_CALLS_PER_MESSAGE}

    @app.post("/lo/api/internet")
    async def lo_internet(request: Request):
        _require_app_header(request)
        body = await request.json()
        state.set_internet(bool(body.get("on")))
        try:
            from localstudio import search_service
            search_service.ensure()
        except Exception:
            logger.exception("Could not check the private web search")
        return {"internet": state.internet_enabled()}

    @app.post("/lo/api/unfiltered")
    async def lo_unfiltered(request: Request):
        _require_app_header(request)
        body = await request.json()
        on = bool(body.get("on"))
        alt = await asyncio.to_thread(state.unfiltered_model, True)
        if on and not alt:
            raise HTTPException(409, "The unfiltered model is not installed. Run INSTALL.bat again to add it.")
        state.set_unfiltered(on)
        return {"unfiltered": state.unfiltered_enabled(), "unfiltered_installed": bool(alt)}

    @app.get("/lo/pic/{token}")
    async def lo_picture(token: str):
        # One picture Demi opened from the user's folder, for the chat window to show.
        found = policy.picture_file(token)
        if not found:
            raise HTTPException(404, "Picture not found")
        return FileResponse(str(found[0]), media_type=found[1],
                            headers={"Cache-Control": "private, max-age=3600", "X-Content-Type-Options": "nosniff"})

    @app.post("/lo/api/look")
    async def lo_look(request: Request):
        # The window reports its colours, font and snake settings so Demi Lab can match them.
        _require_app_header(request)
        if phone.is_remote(request):
            return {"ok": True}     # the PC's window sets the look; a phone copies it (below)
        body = await request.json()
        clean = {}
        for group in ("vars", "snakes"):
            src = body.get(group) if isinstance(body.get(group), dict) else {}
            clean[group] = {str(k)[:40]: (v if isinstance(v, (bool, int, float)) else str(v)[:300])
                            for k, v in list(src.items())[:60]
                            if not (isinstance(v, str) and re.search(r"[<>{};]|url\(", v))}
        clean["font"] = re.sub(r"[<>{};]", "", str(body.get("font") or ""))[:300]
        (state.data_dir() / "look.json").write_text(json.dumps(clean), encoding="utf-8")
        return {"ok": True}

    @app.get("/lo/api/look")
    async def lo_look_get(request: Request):
        # A phone shows the same snakes as the PC's window: it asks for the PC's snake settings.
        snakes = {}
        try:
            saved = json.loads((state.data_dir() / "look.json").read_text(encoding="utf-8"))
            if isinstance(saved.get("snakes"), dict):
                snakes = saved["snakes"]
        except (OSError, ValueError):
            pass
        return JSONResponse({"phone": phone.is_remote(request), "snakes": snakes},
                            headers={"Cache-Control": "no-store"})

    # The look (theme, frosted glass, snakes, text size...) is kept by each browser for itself.
    # So that Medusa's own window and a browser tab on this PC look the same, the PC's pages
    # share those few settings here. Only look settings: the names are a fixed list.
    _SHARED_LOOK = ("odysseus-theme", "odysseus-custom-themes", "ls-snakes-v1", "ls-typing-help",
                    "odysseus-density", "odysseus-ui-scale", "odysseus-ui-visibility", "odysseus-thinking-expanded")

    def _shared_look() -> dict:
        try:
            saved = json.loads((state.data_dir() / "shared-look.json").read_text(encoding="utf-8"))
            if isinstance(saved.get("keys"), dict) and isinstance(saved.get("v"), int):
                return saved
        except (OSError, ValueError):
            pass
        return {"v": 0, "keys": {}}

    @app.get("/lo/api/shared-look")
    async def lo_shared_look_get(request: Request):
        if phone.is_remote(request):
            return JSONResponse({"v": 0, "keys": {}, "names": []}, headers={"Cache-Control": "no-store"})
        return JSONResponse({**_shared_look(), "names": list(_SHARED_LOOK)}, headers={"Cache-Control": "no-store"})

    @app.post("/lo/api/shared-look")
    async def lo_shared_look_set(request: Request):
        _require_app_header(request)
        if phone.is_remote(request):
            return {"ok": False}
        body = await request.json()
        src = body.get("keys") if isinstance(body.get("keys"), dict) else {}
        keys = {k: v for k, v in src.items() if k in _SHARED_LOOK and isinstance(v, str) and len(v) <= 200_000}
        now = _shared_look()
        if keys == now["keys"]:
            return {"ok": True, "v": now["v"]}
        new = {"v": now["v"] + 1, "keys": keys}
        (state.data_dir() / "shared-look.json").write_text(json.dumps(new), encoding="utf-8")
        return {"ok": True, "v": new["v"]}

    @app.get("/lo/api/diag/info")
    async def lo_diag_info():
        return {"bytes": diag.size(), "limit": diag.HALF_BYTES * 2}

    @app.post("/lo/api/diag/copy")
    async def lo_diag_copy(request: Request):
        _require_app_header(request)
        body = await request.json()
        return JSONResponse(await asyncio.to_thread(diag.collect, bool(body.get("clear", True)), bool(body.get("everything"))),
                            headers={"Cache-Control": "no-store"})

    @app.post("/lo/api/lab/cleanup")
    async def lo_lab_cleanup(request: Request):
        # Demi Lab only (this PC, with its key): delete every entry a test saved under the test label.
        from localstudio import lab
        if not lab.valid(request):
            raise HTTPException(403, "Demi Lab only")
        return JSONResponse(await asyncio.to_thread(lab.cleanup), headers={"Cache-Control": "no-store"})

    @app.post("/lo/api/diag/client")
    async def lo_diag_client(request: Request):
        # What the window itself saw: script errors, failed requests, what was clicked.
        _require_app_header(request)
        body = await request.json()
        for item in (body.get("entries") or [])[:60]:
            if isinstance(item, dict):
                diag.write("window-" + str(item.get("kind") or "note")[:24], str(item.get("text") or "")[:8000])
        return {"ok": True}

    @app.post("/lo/api/effort")
    async def lo_effort(request: Request):
        _require_app_header(request)
        body = await request.json()
        try:
            state.set_effort(str(body.get("effort") or ""))
        except ValueError as e:
            raise HTTPException(400, str(e))
        return {"effort": state.effort()}

    @app.get("/lo/api/persona/{session_id}")
    async def lo_get_persona(session_id: str):
        return state.get_persona(session_id)

    @app.post("/lo/api/persona/{session_id}")
    async def lo_set_persona(session_id: str, request: Request):
        _require_app_header(request)
        body = await request.json()
        try:
            state.set_persona(session_id, str(body.get("personality") or ""), str(body.get("rules") or ""))
        except ValueError as e:
            raise HTTPException(400, str(e))
        return state.get_persona(session_id)

    @app.get("/lo/api/status")
    async def lo_status():
        free = lrouter.free_ram_bytes()
        try:
            loaded = [m.get("name") for m in (await asyncio.to_thread(lrouter._ollama, "/api/ps")).get("models", [])]
            ok = True
        except Exception:
            loaded, ok = [], False
        return {"ollama": ok, "loaded": [state.MODEL_LABELS.get(m, m) for m in loaded],
                "free_ram_gb": round(free / 1024 ** 3, 1) if free else None}

    # ---- phone access (see localstudio/phone.py). /lo/api/phone/* is PC-only: the gate
    # above refuses it for anything that is not a direct request from this PC.
    @app.get("/lo/phone/hello")
    async def lo_phone_hello():
        return JSONResponse({"medusa": True, "pc": phone.pc_name()}, headers={"Cache-Control": "no-store"})

    @app.post("/lo/phone/pair")
    async def lo_phone_pair(request: Request):
        if not phone.is_remote(request):
            raise HTTPException(400, "Pair from the Medusa app on your phone.")
        try:
            body = await request.json()
        except ValueError:
            raise HTTPException(400, "Bad request")
        status, out = await asyncio.to_thread(phone.pair, body.get("code"), body.get("name"))
        return JSONResponse(out, status_code=status, headers={"Cache-Control": "no-store"})

    @app.get("/lo/api/phone")
    async def lo_phone_overview():
        return JSONResponse(await asyncio.to_thread(phone.overview), headers={"Cache-Control": "no-store"})

    @app.post("/lo/api/phone/enable")
    async def lo_phone_enable(request: Request):
        _require_app_header(request)
        on = bool((await request.json()).get("on"))
        result = await asyncio.to_thread(phone.tailscale_serve, on)
        if on and not result["ok"]:
            return JSONResponse({**await asyncio.to_thread(phone.overview), "problem": result}, status_code=409)
        phone.set_enabled(on)
        await asyncio.to_thread(phone.keeper, on)
        return await asyncio.to_thread(phone.overview)

    @app.get("/lo/api/phone/idle")
    async def lo_phone_idle():
        # Asked by the phone keeper on this PC: seconds since the phone, and a window here, last used Medusa.
        return JSONResponse(phone.idle(), headers={"Cache-Control": "no-store"})

    @app.get("/lo/api/alive")
    async def lo_alive():
        # A Medusa window saying "still open", so the keeper does not stop Medusa under it.
        return JSONResponse({"ok": True}, headers={"Cache-Control": "no-store"})

    @app.post("/lo/api/phone/approval")
    async def lo_phone_approval(request: Request):
        _require_app_header(request)
        if not await asyncio.to_thread(phone.open_approval):
            raise HTTPException(409, "There is no approval page to open. Click Turn on first.")
        return JSONResponse({"ok": True})

    @app.post("/lo/api/phone/code")
    async def lo_phone_code(request: Request):
        _require_app_header(request)
        if not phone.enabled():
            raise HTTPException(409, "Turn on phone access first.")
        phone.new_code()
        return await asyncio.to_thread(phone.overview)

    @app.post("/lo/api/phone/forget")
    async def lo_phone_forget(request: Request):
        _require_app_header(request)
        phone.forget(str((await request.json()).get("id") or ""))
        return await asyncio.to_thread(phone.overview)

    _TOKEN = re.compile(r"^[a-f0-9]{32}$")

    @app.get("/lo/exports/{token}/{name}")
    async def lo_export(token: str, name: str):
        if not _TOKEN.match(token) or "/" in name or "\\" in name or name.startswith("."):
            raise HTTPException(404)
        folder = (state.exports_dir() / token).resolve()
        target = (folder / name).resolve()
        if target.parent != folder or not target.is_file():
            raise HTTPException(404)
        return FileResponse(target, filename=name, content_disposition_type="attachment",
                            headers={"X-Content-Type-Options": "nosniff"})

    from routes import chat_routes
    from localstudio import policy
    chat_routes.resolve_turn_contract = policy.make_turn_contract_resolver(chat_routes.resolve_turn_contract)

    from fastapi.staticfiles import StaticFiles
    (HERE / "static").mkdir(exist_ok=True)

    class _FreshStatic(StaticFiles):
        """Tell the browser to check for a newer copy every time (it was showing old menus after updates)."""
        async def get_response(self, path, scope):
            resp = await super().get_response(path, scope)
            resp.headers["Cache-Control"] = "no-cache"
            return resp

    app.mount("/lo/static", _FreshStatic(directory=str(HERE / "static")), name="localstudio-static")

    # Viper Vision: the photo editor. Pictures are held in memory only; the AI models run in a
    # helper process of their own with no network.
    from . import viper_api
    viper_api.register(app, _require_app_header)

    frame_html = HERE / "static" / "frame.html"

    @app.get("/lo/frame")
    async def lo_frame():
        return HTMLResponse(frame_html.read_text(encoding="utf-8"),
                            headers={"Cache-Control": "no-store"})

    logger.info("Medusa AI Studio installed (internet %s)", "on" if state.internet_enabled() else "off")


def new_export_token() -> str:
    return secrets.token_hex(16)
