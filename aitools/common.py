"""Shared by the GPU-pack helpers (fortuna_server.py, vocals.py). These run under the pack's own Python,
not inside the app, so they use nothing but the standard library, NumPy and PyTorch."""
import json
import os
import sys
import time
import traceback


class Progress:
    """Writes {'done', 'total', ...} to a small JSON file the app reads a few times a second."""

    def __init__(self, path):
        self.path, self.last = path, 0.0

    def __call__(self, done, total, force=False, **more):
        now = time.monotonic()
        if not force and now - self.last < 0.25:
            return
        self.last = now
        try:
            tmp = self.path + '.new'
            with open(tmp, 'w', encoding='utf-8') as f:
                json.dump({'done': done, 'total': total, **more}, f)
            os.replace(tmp, self.path)
        except OSError:
            pass


def run_job(work):
    """Runs work(cfg) for `python tool.py cfg.json` and always leaves a result file behind."""
    with open(sys.argv[1], encoding='utf-8') as f:
        cfg = json.load(f)
    try:
        out = work(cfg) or {}
        doc = {'ok': True, **out}
    except BaseException as e:  # noqa: BLE001 - the app shows whatever went wrong
        traceback.print_exc()
        text = str(e) or type(e).__name__
        doc = {'ok': False, 'error': text[:600]}
    with open(cfg['result'], 'w', encoding='utf-8') as f:
        json.dump(doc, f)
    return 0 if doc['ok'] else 1


def device_name(torch, force_cpu=False):
    if not force_cpu and torch.cuda.is_available():
        return 'cuda', torch.cuda.get_device_name(0)
    return 'cpu', 'the processor'
