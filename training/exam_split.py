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


# --- New damaged labels: about half train (owner, Dec 27; before: every one went to the damaged exam) ---
# Decided once, when the label is first added (tools/add_crops.py --damaged), by a fixed rule on the package's tracking number.
# A held-out package never trains: final-exam packages (~20%) stay held out in real_crops, everyday exam packages go to the
# damaged exam. Of the rest (~58% of new packages) DAMAGED_TRAIN_SHARE% train, which makes about half of ALL new damaged labels.
# It says nothing about a label already filed: a label in real_damaged_test stays test material for good.
DAMAGED_TRAIN_SHARE = 87


def damaged_trains(tracking):
    """True when a NEW damaged label goes to training, False when it stays test material."""
    t = _norm(tracking)
    return bool(t) and not is_exam(t) and zlib.crc32(("damaged:" + t).encode()) % 100 < DAMAGED_TRAIN_SHARE


# --- UPS Character Crops follow their package (Dec 24) ---
# A UPS Character Crop is named by its 1Z, but the tests are split by the package's USPS number. The shared Digit Reader of
# Dec 23 held UPS crops out by the 1Z alone and so trained on UPS digits cut from photos of photo-exam packages and of
# damaged-exam labels. training/ups_crops/packages.csv (tools/ups_packages.py, from the private repo's lists) says which USPS
# number(s) a 1Z was photographed with ("none" = a label with no USPS number); a crop is held out when its 1Z is, or any of
# its packages is a photo-exam / final-exam package or a damaged-exam label.
UPS_PACKAGES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ups_crops", "packages.csv")
DAMAGED_LABELS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "real_damaged_test", "labels.csv")


def ups_packages():
    out = {}
    if os.path.exists(UPS_PACKAGES):
        for line in open(UPS_PACKAGES):
            a = [v.strip() for v in line.split(",")]
            if len(a) >= 2 and a[0] != "tracking":
                out.setdefault(_norm(a[0]), set()).add(_norm(a[1]))
    return out


def damaged_labels():
    out = set()
    if os.path.exists(DAMAGED_LABELS):
        import csv
        for r in csv.DictReader(open(DAMAGED_LABELS)):
            out.add(_norm(r.get("tracking")))
    return out


def ups_held(one_z, packages=None, damaged=None):
    """True when a UPS Character Crop of this 1Z must never train."""
    packages = ups_packages() if packages is None else packages
    damaged = damaged_labels() if damaged is None else damaged
    z = _norm(one_z)
    return is_exam(z) or any(u != "NONE" and (is_exam(u) or u in damaged) for u in packages.get(z, ()))
