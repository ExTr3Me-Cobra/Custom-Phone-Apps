"""A marks download must be fresh (review page audit, Dec 20): the owner keeps marking on the page, an old download misses marks.
check(dir, ok) stops the run when the newest file of the download is older than LIMIT_MIN minutes; ok = --marks-age-ok (only for a
re-run on a download the owner has not marked after: say so in the report)."""
import os, sys, time

LIMIT_MIN = 60


def check(marks_dir, ok=False):
    files = [os.path.join(marks_dir, f) for f in os.listdir(marks_dir) if f.endswith('.json')]
    if not files:
        sys.exit('%s: no marks files (ArtifactData list `marks` with out_dir first)' % marks_dir)
    age = (time.time() - max(os.path.getmtime(f) for f in files)) / 60
    if age > LIMIT_MIN and not ok:
        sys.exit('marks download is %d minutes old (limit %d): download the marks again (ArtifactData list `marks`, new out_dir)' % (age, LIMIT_MIN))
    return age
