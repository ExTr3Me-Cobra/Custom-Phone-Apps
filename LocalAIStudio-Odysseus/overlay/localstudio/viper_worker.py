"""Viper Vision's helper process: the only place the AI models are loaded.

Medusa starts it when Viper Vision needs a model and stops it when Viper Vision closes, which is
what frees the graphics card's memory. It talks to Medusa over its own input and output only:
it opens no network connection (all of them are blocked here, even the model-download hosts)
and reads nothing but the model files it is given.

A request is one pickled dict {"fn": name, "args": [...], "kw": {...}}; an answer is
("progress", fraction, text), then ("ok", result) or ("err", message, is_plain).
Pickle is used only between Medusa and this process it started itself.
"""
from __future__ import annotations

import os
import pickle
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def _block_network() -> None:
    import socket

    def refuse(*a, **k):
        raise PermissionError("Viper Vision's helper has no network access")
    socket.getaddrinfo = refuse
    socket.socket.connect = refuse
    socket.socket.connect_ex = refuse
    socket.create_connection = refuse


def _read(stream):
    head = stream.read(8)
    if len(head) < 8:
        return None
    (n,) = struct.unpack("<Q", head)
    data = stream.read(n)
    if len(data) < n:
        return None
    return pickle.loads(data)


def _write(stream, obj) -> None:
    data = pickle.dumps(obj, protocol=pickle.HIGHEST_PROTOCOL)
    stream.write(struct.pack("<Q", len(data)))
    stream.write(data)
    stream.flush()


def main() -> None:
    inp, out = sys.stdin.buffer, sys.stdout.buffer
    sys.stdout = sys.stderr                      # nothing a library prints may land in the answers
    _block_network()
    gpu = os.environ.get("MEDUSA_VIPER_GPU_DIR")
    if gpu and os.path.isdir(gpu):
        sys.path.insert(0, gpu)                  # the graphics-card build of the model runner, if installed
        try:
            os.add_dll_directory(os.path.join(gpu, "onnxruntime", "capi"))
        except Exception:
            pass
    sys.path.insert(0, HERE)
    import numpy as np
    import viper_engine as E
    import viper_fx as F

    def refine(rgb, alpha, mid):
        return F.refine_edges(alpha, lambda x0, y0, x1, y1: E.matte(np.ascontiguousarray(rgb[y0:y1, x0:x1]), mid))

    def faces(rgb, parse):
        found = E.detect_faces(rgb)
        if parse:
            for f in found:
                f["parts"] = E.parse_face(rgb, f)
        return found

    def sam_masks(emb, prompts, w, h):
        """prompts: [(points, box)]. Returns one uint8 mask per prompt."""
        return [np.rint(E.sam_mask(E.sam_logits(emb, pts, box), w, h) * 255.0).astype(np.uint8) for pts, box in prompts]

    def auto_borders(rgb, emb, groups, shown_w):
        """Each group of touching strokes becomes a mask that follows the real edges under it."""
        import cv2
        H, W = rgb.shape[:2]
        long_side = max(W, H)
        out = []
        for strokes in groups:
            painted = np.rint(E.strokes_mask(strokes, W, H) * 255.0).astype(np.uint8)
            hint = None
            try:
                px = [{"points": s["points"], "radius": s["radius"] * long_side * shown_w / W, "exclude": s.get("exclude")} for s in strokes]
                pts, box = E.stroke_prompt(px, shown_w, W / H)
                coarse = (E.sam_mask(E.sam_logits(emb, pts, box), W, H) >= 0.25).astype(np.uint8)
                hint = coarse
                ys, xs = np.nonzero(coarse | (painted > 127))
                if len(ys):
                    fw, fh = xs.max() + 1 - xs.min(), ys.max() + 1 - ys.min()
                    if max(fw, fh) <= 0.7 * long_side:
                        pad = max(24, int(0.15 * max(fw, fh)))
                        x0, y0 = max(0, xs.min() - pad), max(0, ys.min() - pad)
                        x1, y1 = min(W, xs.max() + 1 + pad), min(H, ys.max() + 1 + pad)
                        cw, ch = x1 - x0, y1 - y0
                        emb2 = E.sam_encode(np.ascontiguousarray(rgb[y0:y1, x0:x1]))
                        inside = lambda x, y: (min(1, max(0, (x * W - x0) / cw)), min(1, max(0, (y * H - y0) / ch)))
                        pts2 = [(*inside(x, y), pos) for x, y, pos in pts]
                        if box is None:
                            cy, cx = np.nonzero(coarse)
                            box = (cx.min() / W, cy.min() / H, (cx.max() + 1) / W, (cy.max() + 1) / H) if len(cy) else None
                        box2 = (*inside(box[0], box[1]), *inside(box[2], box[3])) if box is not None else None
                        fine = (E.sam_mask(E.sam_logits(emb2, pts2, box2), cw, ch) >= 0.25).astype(np.uint8)
                        if fine.any():
                            hint = np.zeros((H, W), np.uint8)
                            hint[y0:y1, x0:x1] = fine
                d = int(max(3, 0.005 * long_side))
                hint = cv2.dilate(hint, E.ellipse(2 * d + 1)) * 255
            except Exception:
                hint = None
            radius = max(float(s["radius"]) for s in strokes) * long_side
            out.append(F.edge_snap(rgb, painted, hint, radius))
        return out

    def erase_marked(rgb, strokes, selection):
        H, W = rgb.shape[:2]
        return E.erase(rgb, E.strokes_mask(strokes, W, H, base=selection))

    def erase_quads(rgb, quads):
        import cv2
        H, W = rgb.shape[:2]
        out = rgb
        for q in quads:                      # one at a time: each gets a margin that suits its own size
            m = np.zeros((H, W), np.uint8)
            px = np.array([[x * W, y * H] for x, y in q], np.float64)
            cv2.fillPoly(m, [np.rint(px * 16).astype(np.int32)], 255, cv2.LINE_AA, 4)
            height = min(np.linalg.norm(px[1] - px[0]), np.linalg.norm(px[2] - px[1]))
            grow = float(min(0.01 * max(W, H), max(1.0, 0.06 * height)))
            out = E.erase(out, m.astype(np.float32) / 255.0, grow=grow, plain=True)
        return out

    def mask_of(strokes, w, h, base):
        return np.rint(E.strokes_mask(strokes, w, h, base=base) * 255.0).astype(np.uint8)

    table = {
        "ping": lambda: E.loaded(), "warm": E.warm, "unload": E.unload, "loaded": E.loaded,
        "enhance": E.enhance, "matte": E.matte, "restore_faces": E.restore_faces, "faces": faces,
        "sam_encode": E.sam_encode, "sam_masks": sam_masks, "depth": E.depth, "detect_text": E.detect_text,
        "erase": E.erase, "erase_thing": E.erase_thing, "erase_marked": erase_marked, "erase_quads": erase_quads, "refine": refine, "mask_of": mask_of, "auto_borders": auto_borders,
        "portrait": F.portrait, "relight_prepare": F.relight_prepare, "relight": F.relight, "retouch": F.retouch,
        "red_eye": F.red_eye, "find": E.find, "inventory": E.inventory, "stats": E.stats,
    }
    with_progress = {"enhance", "restore_faces"}

    while True:
        try:
            msg = _read(inp)
        except Exception:
            break
        if msg is None:
            break
        if msg.get("paths"):
            E.PATHS.clear()
            E.PATHS.update(msg["paths"])
        fn = table.get(msg.get("fn"))
        if os.environ.get("MEDUSA_VIPER_TEST_CRASH") == msg.get("fn") and "scunet_gan" not in (msg.get("cpu") or []):
            sys.stderr.write("test: simulated graphics-card crash\n")       # the test rig's stand-in for a driver crash
            sys.stderr.flush()
            os._exit(77)
        try:
            E._cpu_only.update(m for m in (msg.get("cpu") or []) if m not in E._sessions)
            if msg.get("use") is not None:
                # Only the open tool's models stay loaded, so memory (the graphics card's above all) is not
                # filled with models from tools that were used earlier.
                E.unload(keep=set(msg["use"]) | {"u2netp", "yunet"})
            if fn is None:
                raise E.EngineError("Unknown request.")
            kw = dict(msg.get("kw") or {})
            if msg["fn"] in with_progress:
                kw["report"] = lambda fraction=None, text=None: _write(out, ("progress", fraction, text))
            _write(out, ("ok", fn(*(msg.get("args") or []), **kw), E.loaded()))
        except E.EngineError as e:
            _write(out, ("err", str(e), True))
        except MemoryError:
            _write(out, ("err", "This PC ran out of memory for that. Try a smaller picture.", True))
        except Exception as e:
            _write(out, ("err", f"{type(e).__name__}: {str(e)[:300]}", False))


if __name__ == "__main__":
    main()
