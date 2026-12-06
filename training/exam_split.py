"""The held-out photo exam (owner, Dec 6): about 28% of packages, chosen by a fixed rule on the
tracking number, so every export splits itself the same way. Full-scan tests on the owner's photos
score only exam packages, with a digit model trained without them (digit_classifier_exam); the
shipped model still learns from every crop. Kotlin twin: mltools ExamSplit (same CRC-32 rule)."""
import zlib

SHARE = 28


def is_exam(tracking):
    t = "".join(c for c in (tracking or "").upper() if c.isalnum())
    return bool(t) and zlib.crc32(("exam:" + t).encode()) % 100 < SHARE
