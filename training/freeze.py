"""Freeze record for training jobs on the PC runner (tools/pc-runner/box/run-job.sh, stall_diag).

When the box's stall watch fires it sends SIGUSR1 to every Python that left a $LR_OUT/.pystack-<pid>.txt;
Python then writes every thread's stack (file, line, function) into that file and the watch copies the
code frames into stall-diag.txt, which comes back with the FAILED result. Does nothing when LR_OUT is not
set (normal runs, GitHub CI). Records only; nothing here feeds back into training.
"""
import os

_file = None


def arm():
    global _file
    out = os.environ.get("LR_OUT")
    if not out or _file is not None:
        return False
    try:
        import faulthandler
        import signal
        _file = open(os.path.join(out, ".pystack-%d.txt" % os.getpid()), "w")
        faulthandler.register(signal.SIGUSR1, file=_file, all_threads=True)
        return True
    except Exception:
        _file = None
        return False


arm()
