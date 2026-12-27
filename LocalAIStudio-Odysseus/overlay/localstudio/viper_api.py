"""Viper Vision's doors into Medusa: the addresses the editor screen talks to.

Every address that changes anything needs Medusa's own header (so no other website can use it
through the browser) and the picture's id, a long random value only the editor screen knows.
"""
from __future__ import annotations

import asyncio
import io
import json
import logging
import re
import secrets
import threading
import time
import urllib.parse

from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse, Response

from . import viper, viper_models, viper_ops, viper_steps

logger = logging.getLogger("localstudio.viper")

_NO_STORE = {"Cache-Control": "no-store"}
DEMI_KEY = secrets.token_hex(24)     # handed only to Demi's picture helper process
MAX_VIEW = 4096

# ---- long jobs (AI tools, model downloads) ------------------------------------------------------------
_jobs: dict[str, dict] = {}
_jobs_lock = threading.Lock()
_ai_lock = threading.Lock()          # one AI tool at a time: they are heavy


class Cancelled(Exception):
    pass


def _new_job(kind: str, sid: str = "") -> dict:
    job = {"id": secrets.token_urlsafe(12), "kind": kind, "sid": sid, "state": "waiting", "progress": 0.0,
           "text": "", "error": "", "result": None, "cancel": False, "started": time.time(), "done": 0.0}
    with _jobs_lock:
        now = time.time()
        for k in [k for k, j in _jobs.items() if j["done"] and now - j["done"] > 600]:
            _jobs.pop(k, None)
        _jobs[job["id"]] = job
    return job


def _progress(job: dict):
    def report(fraction: float | None = None, text: str | None = None) -> None:
        if job["cancel"]:
            raise Cancelled()
        if fraction is not None:
            job["progress"] = max(0.0, min(1.0, float(fraction)))
        if text is not None:
            job["text"] = str(text)[:200]
    return report


def _run_job(job: dict, fn, exclusive: bool = True) -> None:
    def work():
        lock = _ai_lock if exclusive else None
        try:
            if lock:
                job["text"] = job["text"] or "Waiting for the tool before this one"
                while not lock.acquire(timeout=0.25):
                    if job["cancel"]:
                        raise Cancelled()
            try:
                job["state"] = "running"
                job["result"] = fn(_progress(job))
                job["state"] = "done"
                job["progress"] = 1.0
            finally:
                if lock:
                    lock.release()
        except Cancelled:
            job["state"] = "cancelled"
        except (viper.ViperError, viper_ops.OpError) as e:
            job["state"], job["error"] = "error", str(e)
        except MemoryError:
            job["state"], job["error"] = "error", "This PC ran out of memory for that. Try a smaller picture."
        except Exception as e:
            logger.exception("Viper Vision job failed (%s)", job["kind"])
            job["state"], job["error"] = "error", _plain(e)
        finally:
            job["done"] = time.time()
    threading.Thread(target=work, name="viper-" + job["kind"], daemon=True).start()


def busy() -> bool:
    return any(not j["done"] for j in list(_jobs.values()))


def _plain(e: Exception) -> str:
    msg = str(e).strip().splitlines()[0][:200] if str(e).strip() else type(e).__name__
    return f"That did not work ({msg})."


def _job_view(job: dict) -> dict:
    out = {k: job[k] for k in ("id", "kind", "state", "progress", "text", "error")}
    if job["state"] == "done" and isinstance(job["result"], dict):
        out["result"] = job["result"]
    return out


# ---- helpers -------------------------------------------------------------------------------------------

def _fail(e: Exception) -> HTTPException:
    return HTTPException(409 if isinstance(e, viper.ViperError) else 400, str(e))


_seen = [time.time()]            # when Viper Vision last asked for anything


def _idle_watch() -> None:
    """Viper Vision's window checks in while it is open. A few minutes after it stops (the window or
    the app was closed), the AI helper is stopped so the models leave memory."""
    from . import viper_ai
    while True:
        time.sleep(30)
        try:
            from . import viper_room
            busy = any(not j["done"] for j in list(_jobs.values()))
            if not busy and time.time() - _seen[0] > 180 and (viper_ai._worker.alive() or viper_room.status()["open"]):
                viper_room.leave()
        except Exception:
            pass


def _session(sid) -> viper.Session:
    _seen[0] = time.time()
    try:
        return viper.get(sid)
    except viper.ViperError as e:
        raise HTTPException(410, str(e))


def _max(v, default=1600) -> int:
    try:
        n = int(v)
    except (TypeError, ValueError):
        n = default
    return 0 if n <= 0 else max(64, min(MAX_VIEW, n))


def _apply_list(img, ops: list, blobs: dict | None = None):
    label = ""
    for op in ops[:40]:
        if not isinstance(op, dict):
            raise viper_ops.OpError("A step was not understood.")
        img = viper_ops.run(img, op, blobs)
        label = viper_ops.LABELS.get(str(op.get("op")), "Edit")
    return img, label


def register(app, require_header) -> None:
    from . import viper_ai
    threading.Thread(target=_idle_watch, name="viper-idle", daemon=True).start()

    @app.post("/lo/api/viper/open")
    async def vv_open(request: Request):
        require_header(request)
        try:
            length = int(request.headers.get("content-length") or 0)
        except ValueError:
            length = 0
        if length > viper.MAX_BYTES:
            raise HTTPException(413, f"That picture is larger than {viper.MAX_BYTES // (1024 * 1024)} MB.")
        chunks, total = [], 0
        async for chunk in request.stream():
            total += len(chunk)
            if total > viper.MAX_BYTES:
                raise HTTPException(413, f"That picture is larger than {viper.MAX_BYTES // (1024 * 1024)} MB.")
            chunks.append(chunk)
        name = urllib.parse.unquote(request.headers.get("x-viper-name") or "picture")
        try:
            s = await asyncio.to_thread(viper.open_picture, b"".join(chunks), name)
        except viper.ViperError as e:
            raise _fail(e)
        return JSONResponse(s.info(), headers=_NO_STORE)

    @app.get("/lo/api/viper/view")
    async def vv_view(sid: str, max: int = 1600, v: int = 0, original: int = 0, flat: int = 0):
        s = _session(sid)

        def work():
            if original:
                return viper.encode_view(viper.fit(s.original, _max(max)))
            if flat:                                   # with the cut-away parts showing again (to paint them back)
                return viper.encode_view(viper.preview_base(s, _max(max) or 1600).convert("RGB"))
            return viper.encode_view(viper.preview_base(s, _max(max)) if _max(max) else s.img)
        data, mime = await asyncio.to_thread(work)
        return Response(data, media_type=mime, headers=_NO_STORE)

    @app.post("/lo/api/viper/preview")
    async def vv_preview(request: Request):
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        ops = body.get("ops") or []

        def work():
            img, _ = _apply_list(viper.preview_base(s, _max(body.get("max"), 1280) or 1600), ops)
            return viper.encode_view(img)
        try:
            data, mime = await asyncio.to_thread(work)
        except (viper_ops.OpError, viper.ViperError) as e:
            raise _fail(e)
        return Response(data, media_type=mime, headers=_NO_STORE)

    @app.post("/lo/api/viper/apply")
    async def vv_apply(request: Request):
        require_header(request)
        blobs: dict = {}
        if (request.headers.get("content-type") or "").startswith("multipart/"):
            form = await request.form()
            body = json.loads(str(form.get("json") or "{}"))
            for key, val in form.multi_items():
                if key != "json" and hasattr(val, "read"):
                    data = await val.read()
                    if len(data) > viper.MAX_BYTES:
                        raise HTTPException(413, "That drawing is too large.")
                    blobs[key] = data
        else:
            body = await request.json()
        s = _session(body.get("sid"))
        ops = body.get("ops") or []
        if not ops:
            return JSONResponse(s.info(), headers=_NO_STORE)

        def work():
            with s.lock:
                if str(body.get("v", "")).strip().lstrip("-").isdigit() and int(body["v"]) != s.version:
                    raise viper.ViperError("The picture changed in the meantime. Try that again.")
                img, label = _apply_list(s.img, ops, blobs)
                if img is not s.img:
                    s.commit(img, str(body.get("label") or label)[:40])
            return s.info()
        try:
            info = await asyncio.to_thread(work)
        except (viper_ops.OpError, viper.ViperError) as e:
            raise _fail(e)
        return JSONResponse(info, headers=_NO_STORE)

    @app.post("/lo/api/viper/history")
    async def vv_history(request: Request):
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        act = str(body.get("do") or "")
        try:
            if act == "undo":
                s.step_back()
            elif act == "redo":
                s.step_forward()
            elif act == "revert":
                s.revert()
            elif act == "close":
                viper.close(s.id)
                return JSONResponse({"closed": True}, headers=_NO_STORE)
            elif act != "info":
                raise HTTPException(400, "Unknown action")
        except viper.ViperError as e:
            raise _fail(e)
        return JSONResponse(s.info(), headers=_NO_STORE)

    @app.post("/lo/api/viper/export")
    async def vv_export(request: Request):
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))

        def work():
            target = s
            if body.get("width") or body.get("height"):
                img = viper_ops.resize(s.img, body.get("width") or 0, body.get("height") or 0)
                target = _Shadow(s, img)
            return viper.export(target, body.get("format") or "", body.get("quality") or 95,
                                body.get("max_side") or 0, body.get("keep_details", True) is not False,
                                str(body.get("background") or "#ffffff"))
        try:
            data, name, mime = await asyncio.to_thread(work)
        except (viper_ops.OpError, viper.ViperError) as e:
            raise _fail(e)
        return Response(data, media_type=mime, headers={
            **_NO_STORE, "X-Viper-Name": urllib.parse.quote(name),
            "Content-Disposition": "attachment; filename*=UTF-8''" + urllib.parse.quote(name)})

    # ---- AI models ---------------------------------------------------------------------------------
    @app.get("/lo/api/viper/models")
    async def vv_models():
        _seen[0] = time.time()               # the window asks this while it is open without a picture
        return JSONResponse(await asyncio.to_thread(viper_ai.overview), headers=_NO_STORE)

    @app.post("/lo/api/viper/models")
    async def vv_models_do(request: Request):
        require_header(request)
        body = await request.json()
        _seen[0] = time.time()
        act = str(body.get("do") or "")
        ids = [str(i) for i in (body.get("ids") or [])][:64]
        if act == "download":
            job = _new_job("download")
            _run_job(job, lambda report: viper_ai.download(ids, report), exclusive=False)
            return JSONResponse(_job_view(job), headers=_NO_STORE)
        if act == "delete":
            await asyncio.to_thread(viper_ai.delete, ids)
        elif act == "find":
            found = await asyncio.to_thread(viper_ai.find_on_pc)
            return JSONResponse({**(await asyncio.to_thread(viper_ai.overview)), "found": found}, headers=_NO_STORE)
        elif act == "warm":
            await asyncio.to_thread(viper_ai.warm, str(body.get("tool") or ""), ids)
        elif act == "all":
            # The window is open: load ahead of use whatever fits on the card beside Demi's model.
            from . import viper_room
            await asyncio.to_thread(viper_room.open_window)
        elif act == "rest":
            from . import viper_room
            await asyncio.to_thread(viper_room.leave)
        else:
            raise HTTPException(400, "Unknown action")
        return JSONResponse(await asyncio.to_thread(viper_ai.overview), headers=_NO_STORE)

    # ---- AI tools ----------------------------------------------------------------------------------
    @app.post("/lo/api/viper/ai")
    async def vv_ai(request: Request):
        """Run a tool on the whole picture. The result waits as a candidate until Keep or Discard."""
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        tool = str(body.get("tool") or "")
        params = body.get("params") if isinstance(body.get("params"), dict) else {}
        models = [str(m) for m in (body.get("models") or [])][:4]
        version = s.version
        job = _new_job("ai", s.id)

        def work(report):
            out = []
            wanted = models or [""]
            for i, model in enumerate(wanted):
                def sub(fraction=None, text=None, i=i):
                    report(None if fraction is None else (i + fraction) / len(wanted), text)
                img, label = viper_ai.run(s, tool, model, params, sub)
                with s.lock:
                    if s.version != version:
                        raise viper.ViperError("The picture changed while the tool was working. Run it again.")
                    key = secrets.token_urlsafe(8)
                    s.candidates[key] = {"img": img, "label": label, "tool": tool}
                    while len(s.candidates) > 4:
                        s.candidates.pop(next(iter(s.candidates)))
                    out.append({"key": key, "label": label, "w": img.width, "h": img.height})
            return {"candidates": out, "info": s.info()}
        _run_job(job, work)
        return JSONResponse(_job_view(job), headers=_NO_STORE)

    @app.post("/lo/api/viper/ai/prepare")
    async def vv_ai_prepare(request: Request):
        """Get a tool with its own controls ready (find faces, read the depth, read the text...)."""
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        tool = str(body.get("tool") or "")
        job = _new_job("prepare", s.id)
        _run_job(job, lambda report: viper_ai.prepare(s, tool, report))
        return JSONResponse(_job_view(job), headers=_NO_STORE)

    @app.post("/lo/api/viper/ai/live")
    async def vv_ai_live(request: Request):
        """A quick look at a tool's effect with the current controls, on the small copy."""
        require_header(request)
        blobs: dict = {}
        if (request.headers.get("content-type") or "").startswith("multipart/"):
            form = await request.form()
            body = json.loads(str(form.get("json") or "{}"))
            for key, val in form.multi_items():
                if key != "json" and hasattr(val, "read"):
                    blobs[key] = await val.read()
        else:
            body = await request.json()
        s = _session(body.get("sid"))
        params = body.get("params") if isinstance(body.get("params"), dict) else {}

        def work():
            img = viper_ai.live(s, str(body.get("tool") or ""), params, _max(body.get("max"), 1280) or 1600, blobs)
            if isinstance(img, dict):
                return json.dumps(img).encode(), "application/json", None
            count = getattr(img, "count", None)
            if count is not None:
                img = img.img
            if img.mode == "L":                       # a mask
                buf = io.BytesIO()
                img.save(buf, "PNG", compress_level=1)
                return buf.getvalue(), "image/png", count
            return (*viper.encode_view(img), count)
        try:
            data, mime, count = await asyncio.to_thread(work)
        except (viper_ops.OpError, viper.ViperError) as e:
            raise _fail(e)
        headers = dict(_NO_STORE)
        if count is not None:
            headers["X-Viper-Count"] = str(int(count))
        return Response(data, media_type=mime, headers=headers)

    @app.post("/lo/api/viper/ai/apply")
    async def vv_ai_apply(request: Request):
        """Do a tool with its own controls on the full picture, as one step."""
        require_header(request)
        blobs: dict = {}
        if (request.headers.get("content-type") or "").startswith("multipart/"):
            form = await request.form()
            body = json.loads(str(form.get("json") or "{}"))
            for key, val in form.multi_items():
                if key != "json" and hasattr(val, "read"):
                    blobs[key] = await val.read()
        else:
            body = await request.json()
        s = _session(body.get("sid"))
        tool = str(body.get("tool") or "")
        params = body.get("params") if isinstance(body.get("params"), dict) else {}
        version = s.version
        job = _new_job("ai", s.id)

        def work(report):
            img, label = viper_ai.apply(s, tool, params, blobs, report)
            with s.lock:
                if s.version != version:
                    raise viper.ViperError("The picture changed while the tool was working. Run it again.")
                keep = viper_ai.keep_after_apply(s, tool)
                s.commit(img, label)
                s.cache.update(keep)
            return {"info": s.info()}
        _run_job(job, work)
        return JSONResponse(_job_view(job), headers=_NO_STORE)

    @app.post("/lo/api/viper/demi")
    async def vv_demi(request: Request):
        """Only Demi's own picture helper may call this: it carries a key made when the app started."""
        import hmac
        if not hmac.compare_digest(request.headers.get("X-Viper-Key", ""), DEMI_KEY):
            raise HTTPException(403, "Not allowed.")
        body = await request.json()
        body = body if isinstance(body, dict) else {}
        if body.get("job"):                       # the helper asks how its edit is getting on
            job = _jobs.get(str(body["job"]))
            if not job or job["kind"] != "demi":
                raise HTTPException(404, "That edit is not known.")
            return JSONResponse({"done": bool(job["done"]), "result": job["result"]}, headers=_NO_STORE)
        job = _new_job("demi")
        job["state"] = "running"
        threading.Thread(target=_demi_edit, args=(body, job), name="viper-demi", daemon=True).start()
        return JSONResponse({"job": job["id"]}, headers=_NO_STORE)

    @app.post("/lo/api/viper/demi/target")
    async def vv_demi_target(request: Request):
        """The Ask Demi box says which picture it sits on, so "the open picture" is that one."""
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        _demi_target[0] = s.id
        return JSONResponse(s.info(), headers=_NO_STORE)

    @app.post("/lo/api/viper/demi/note")
    async def vv_demi_note(request: Request):
        """The Ask Demi box asks what to tell Demi about the picture before the user's words. A job: the look can take a while."""
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        job = _new_job("note", s.id)
        text, spot, look = str(body.get("text") or ""), body.get("spot"), bool(body.get("look"))
        _run_job(job, lambda report: {"note": demi_note(s, text, spot, look, report)}, exclusive=False)
        return JSONResponse(_job_view(job), headers=_NO_STORE)

    @app.post("/lo/api/lab/viper")
    async def vv_lab(request: Request):
        """Demi Lab's picture tests (this PC, with the lab's key): open one of its stock pictures, ask for the
        note Demi is given, fetch the picture before and after, close it."""
        from . import lab
        if not lab.valid(request):
            raise HTTPException(403, "Demi Lab only")
        body = await request.json()
        do = str(body.get("do") or "")
        if do == "models":
            return JSONResponse({m["id"]: bool(m["have"]) for m in viper_models.overview()["models"]}, headers=_NO_STORE)
        if do == "open":
            try:
                s = await asyncio.to_thread(lab.open_picture, body.get("name"))
            except (ValueError, viper.ViperError) as e:
                raise HTTPException(400, str(e))
            return JSONResponse(s.info(), headers=_NO_STORE)
        if do == "close":
            lab.close_picture()
            return JSONResponse({"ok": True}, headers=_NO_STORE)
        s = lab.picture()
        if s is None:
            raise HTTPException(410, "No test picture is open.")
        if do == "info":
            return JSONResponse(s.info(), headers=_NO_STORE)
        if do == "note":
            job = _new_job("note", s.id)
            text, look = str(body.get("text") or ""), bool(body.get("look"))
            _run_job(job, lambda report: {"note": demi_note(s, text, None, look, report, target=False)}, exclusive=False)
            return JSONResponse(_job_view(job), headers=_NO_STORE)
        if do == "view":
            def work():
                img = s.original if body.get("original") else s.img
                return viper.encode_view(viper.fit(img, 1280))
            data, mime = await asyncio.to_thread(work)
            return Response(data, media_type=mime, headers=_NO_STORE)
        raise HTTPException(400, "Unknown request")

    @app.post("/lo/api/viper/demi/chat")
    async def vv_demi_chat(request: Request):
        """A chat for the Ask Demi box: an ordinary chat with Demi, made by the app itself."""
        require_header(request)
        import os
        import httpx
        from . import state
        body = await request.json()
        s = _session(body.get("sid"))
        _demi_target[0] = s.id
        root = "http://127.0.0.1:" + os.environ.get("APP_PORT", "7000")
        try:
            async with httpx.AsyncClient(timeout=30, trust_env=False) as c:
                r = await c.post(root + "/api/session", data={"name": "Viper Vision: " + s.name[:60], "model": state.MODEL_MAIN,
                                                              "endpoint_url": state.OLLAMA_URL + "/v1", "skip_validation": "true"})
            chat = str((r.json() or {}).get("id") or "")
        except Exception:
            chat = ""
        if not chat:
            raise HTTPException(503, "Demi could not be reached. Try again in a moment.")
        return JSONResponse({"chat": chat}, headers=_NO_STORE)

    @app.get("/lo/api/viper/info")
    async def vv_info(sid: str, request: Request):
        require_header(request)
        return JSONResponse(_session(sid).info(), headers=_NO_STORE)

    @app.get("/lo/api/viper/job")
    async def vv_job(id: str):
        job = _jobs.get(id)
        if not job:
            raise HTTPException(404, "No such job")
        return JSONResponse(_job_view(job), headers=_NO_STORE)

    @app.post("/lo/api/viper/job/cancel")
    async def vv_job_cancel(request: Request):
        require_header(request)
        body = await request.json()
        job = _jobs.get(str(body.get("id") or ""))
        if job:
            job["cancel"] = True
        return JSONResponse({"ok": True}, headers=_NO_STORE)

    @app.get("/lo/api/viper/candidate")
    async def vv_candidate(sid: str, key: str, max: int = 1600):
        s = _session(sid)
        c = s.candidates.get(key)
        if not c:
            raise HTTPException(404, "That result is gone")
        data, mime = await asyncio.to_thread(lambda: viper.encode_view(viper.fit(c["img"], _max(max))))
        return Response(data, media_type=mime, headers=_NO_STORE)

    @app.post("/lo/api/viper/candidate")
    async def vv_candidate_do(request: Request):
        require_header(request)
        body = await request.json()
        s = _session(body.get("sid"))
        with s.lock:
            if body.get("do") == "keep":
                c = s.candidates.get(str(body.get("key") or ""))
                if not c:
                    raise HTTPException(404, "That result is gone")
                s.commit(c["img"], c["label"])
            else:
                s.candidates.clear()
        return JSONResponse(s.info(), headers=_NO_STORE)


_demi_target = [""]              # the picture the Ask Demi box was opened on
_look: dict = {}                 # picture id -> {"ask", "before"}: a before-and-after look was asked for
_last_demi: dict = {}        # picture -> (when, the kinds of steps Demi last applied), against piled-up repeats


def demi_note(s, text: str = "", spot=None, look: bool = False, report=None, target: bool = True) -> str:
    """What Demi is told about the open picture, ahead of the user's own words: its name and size, the
    spot the user pointed at, the editor's measurements, and (when asked for) what the picture model sees."""
    from . import viper_demi
    if target:
        _demi_target[0] = s.id
    _last_demi.pop(s.id, None)              # a new message from the user: the same kind of step may be meant again
    _seen[0] = time.time()
    info = s.info()
    out = [f'Viper Vision is open with the picture "{info["name"]}", {info["w"]} x {info["h"]} pixels. Edit it with picture "open".']
    try:
        x, y = round(float(spot[0]) * 100), round(float(spot[1]) * 100)
        out.append(f"The user pointed at a spot in it: {x} percent from the left, {y} percent from the top, so use [{x}, {y}] for that spot.")
    except (TypeError, ValueError, IndexError):
        pass
    try:
        if report:
            report(0.2, "Measuring the picture")
        with _ai_lock:
            out.append("The editor measured it. " + viper_demi.measure(s))
    except Exception as e:
        logger.info("Viper Vision could not measure the picture: %s", str(e)[:160])
    _look.pop(s.id, None)
    if look:
        try:
            from . import viper_look
            if report:
                report(0.5, "The picture model is looking")
            with s.lock:
                before = s.img
            seen = viper_look.describe(before, text)
            if seen:
                out.append("The picture model looked at it and says: " + seen)
            _look[s.id] = {"ask": str(text or "")[:400], "before": before}
            while len(_look) > 3:                      # pictures no longer worked on
                _look.pop(next(iter(_look)))
            for k in list(_look)[:-3]:
                _look.pop(k, None)
        except Exception as e:
            logger.info("Viper Vision look failed: %s", str(e)[:160])
            out.append("(The picture model could not look at it this time.)")
    if viper_models.usable("finder"):
        out.append('To act on a thing the user names, give "find" with a few plain words for it in the step.')
    return "(" + " ".join(out) + ")\n"


def _demi_edit(body: dict, job: dict) -> None:
    """Demi's steps on the open picture or on a file of the user's (read only). Runs in its own thread;
    the answer is left on the job."""
    try:
        job["result"] = _demi_work(body, job)
    finally:
        job["state"], job["done"] = "done", time.time()


def _demi_work(body: dict, job: dict) -> dict:
    from . import state, viper_demi
    steps = body.get("steps")
    source = str(body.get("picture") or "open").strip()
    is_open = source.lower() in ("open", "current", "viper", "viper vision", "") or bool(
        re.fullmatch(r"(the )?(currently )?(open|opened|current)( picture| image| photo| one)?( in viper vision)?", source.lower()))
    if not is_open and not source.startswith("lab:") and not re.search(r"[\\/]", source):
        # The open picture's own name (Demi is told it) means the open picture, not a file to go hunting for.
        try:
            cur = (viper.get(_demi_target[0]) if _demi_target[0] else None) or viper.latest()
        except viper.ViperError:
            cur = viper.latest()
        stem = lambda n: re.sub(r"\.[A-Za-z0-9]{2,5}$", "", str(n)).strip().lower()
        if cur is not None and stem(cur.info().get("name", "")) == stem(source):
            is_open = True
    lab_pic = None
    if source.startswith("lab:"):                 # a Demi Lab picture test: its own stock picture, and only that
        from . import lab
        lab_pic = lab.picture(source[4:])
        if lab_pic is None:
            return {"ok": False, "text": "The test picture is no longer open."}
        is_open = True
    try:
        if lab_pic is not None:
            s = lab_pic
        elif is_open:
            try:
                s = viper.get(_demi_target[0]) if _demi_target[0] else viper.latest()
            except viper.ViperError:
                s = viper.latest()
            if s is None:
                return {"ok": False, "text": "No picture is open in Viper Vision. Ask the user to open one there, or give "
                                             "the full path of a picture file (find it with glob or ls)."}
        else:
            s = viper_demi.read_file(source)
        if isinstance(steps, dict):
            steps = [steps]
        fmt = str(body.get("format") or "").strip().strip(".").upper().split(" ")[0].replace("JPG", "JPEG")
        if fmt and fmt not in viper.FORMATS and not is_open:        # said before the work, not after a long upscale
            return {"ok": False, "text": "Nothing was done: format must be jpg, png or webp (or leave it out to keep the file's own)."}

        def _sig(st):       # one step as sent, for telling a true repeat from the same tool on another thing
            return json.dumps({k: v for k, v in st.items() if k != "again"}, sort_keys=True, default=str) if isinstance(st, dict) else str(st)
        sent = [_sig(st) for st in steps] if isinstance(steps, list) else []
        changing = [g for g in sent if not re.search(r'"(do|op|tool|action)": "(find|look|undo|revert)"', g)]
        first = steps[0] if isinstance(steps, list) and steps and isinstance(steps[0], dict) else {}
        last = _last_demi.get(s.id)
        if (is_open and changing and last and time.time() - last[0] < 180 and first.get("do") != "undo"
                and all(g in last[1] for g in changing)
                and not any(isinstance(st, dict) and viper_steps.flag(st.get("again")) for st in steps)):
            # The very same steps twice in a row pile the effect up (twice as warm, twice as dark).
            return {"ok": False, "text": "Nothing was done: exactly these steps were applied to this picture a moment ago and are "
                                         "still in it. Doing them again would pile the effect up. If the first result was fine, just "
                                         "tell the user what you did. To redo it differently, start the steps with {\"do\": \"undo\"} "
                                         "once per change to take back. Only if the user asked for MORE of the same, add "
                                         "\"again\": true to a step."}
        before = viper_demi.snapshot(s)
        with _ai_lock:
            done, stopped = viper_demi.run(s, steps, _progress(job))
        if done and changing:
            # Only the steps that really ran count as "in the picture" (a run that stopped early did the first ones).
            ran = [g for g in sent[:len(done) + stopped.count(" changed nothing: ")] if g in changing]
            _last_demi[s.id] = (time.time(), ran)
            while len(_last_demi) > 8:
                _last_demi.pop(next(iter(_last_demi)))
        _seen[0] = time.time()
        info = s.info()
        size = f"{info['w']} x {info['h']}"
        if not done:
            return {"ok": False, "text": stopped or "Nothing was done."}
        text = "Done: " + "; ".join(done) + f". The picture is now {size}."
        if stopped:
            text += " NOTE: " + stopped
        try:
            if s.undo or not is_open:
                text += viper_demi.change_report(before, s, moved_parts=bool(
                    re.search(r"\b(rotate|flip|crop|straighten|resize|upscale)\b", " ".join(done).lower())),
                    meant_flat=bool(re.search(r"background colour|recolour|point at", " ".join(done).lower())))
        except Exception as e:
            logger.info("Viper Vision could not measure the change: %s", str(e)[:160])
        if is_open:
            asked = _look.get(s.id)
            if asked:
                asked["checks"] = asked.get("checks", 0) + 1
                if asked["checks"] >= 2:               # the first result and one repair are looked at, no more
                    _look.pop(s.id, None)
            if asked and s.undo:                       # a before-and-after look was asked for, and something changed
                try:
                    from . import viper_look
                    job["text"] = "The picture model is checking the result"
                    with s.lock:
                        after = s.img
                    verdict = viper_look.compare(asked["before"], after, asked["ask"], "; ".join(done))
                    if verdict:
                        text += (" The picture model compared before and after and says: " + verdict + " If it reports a "
                                 "problem, fix it with more steps (undo first if that is cleaner), or tell the user plainly "
                                 "what is not right.")
                except Exception as e:
                    logger.info("Viper Vision after-look failed: %s", str(e)[:160])
            return {"ok": True, "text": text + " The change shows in Viper Vision now, and the user can take it back "
                                               "with Undo there. Tell them briefly what you did."}
        data, name, _ = viper.export(s, fmt)
        token = secrets.token_hex(16)
        folder = state.exports_dir() / token
        folder.mkdir(parents=True, exist_ok=True)
        (folder / name).write_bytes(data)
        return {"ok": True, "text": text + f" The original file was not changed. Give the user this download link exactly: "
                                           f"[Download {name}](/lo/exports/{token}/{name})"}
    except (viper.ViperError, viper_ops.OpError) as e:
        return {"ok": False, "text": str(e)}
    except MemoryError:
        return {"ok": False, "text": "This PC ran out of memory for that."}
    except Exception as e:
        logger.exception("Demi's picture edit failed")
        return {"ok": False, "text": _plain(e)}


class _Shadow:
    """A picture's details with another picture in place, for saving at a different size."""

    def __init__(self, s: viper.Session, img):
        self.img, self.lock, self.name = img, s.lock, s.name
        self.exif, self.icc, self.source_format = s.exif, s.icc, s.source_format
