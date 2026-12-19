"""The held-out photo exam (owner, Dec 6): about 28% of packages, chosen by a fixed rule on the
tracking number, so every export splits itself the same way. Full-scan tests on the owner's photos
score only exam packages; no model, table or weight ever learns from them (one Digit Reader, Dec 19).
Kotlin twin: mltools ExamSplit (same CRC-32 rule, same final-exam file).

Final exam (test audit, Dec 19): packages listed in training/final_exam.txt (picked from each new export by
tools/final_exam.py, before anything of the export is looked at) are held out like exam packages AND kept out of
the everyday Report Card: no tool is built or tuned on them, they are scanned only for a milestone report.
is_exam() is True for them, so every trainer / table / fit that leaves exam packages out leaves them out too."""
import os
import zlib

SHARE = 28
FINAL_SHARE = 20
FINAL_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "final_exam.txt")


def _norm(tracking):
    return "".join(c for c in (tracking or "").upper() if c.isalnum())


def _final():
    if not os.path.exists(FINAL_FILE):
        return frozenset()
    return frozenset(_norm(l.split("#")[0]) for l in open(FINAL_FILE) if _norm(l.split("#")[0]))


FINAL = _final()


def is_final(tracking):
    return _norm(tracking) in FINAL


def final_pick(tracking):
    """The fixed rule tools/final_exam.py uses on a NEW package: about FINAL_SHARE% go to the final exam."""
    t = _norm(tracking)
    return bool(t) and zlib.crc32(("final:" + t).encode()) % 100 < FINAL_SHARE


def is_dev_exam(tracking):
    """The everyday exam (Report Card): the 28% rule, minus final-exam packages."""
    t = _norm(tracking)
    return bool(t) and t not in FINAL and zlib.crc32(("exam:" + t).encode()) % 100 < SHARE


def is_exam(tracking):
    """Held out from everything that learns: everyday exam packages and final-exam packages."""
    t = _norm(tracking)
    return bool(t) and (t in FINAL or zlib.crc32(("exam:" + t).encode()) % 100 < SHARE)
