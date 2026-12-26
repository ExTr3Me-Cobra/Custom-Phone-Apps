#!/usr/bin/env python3
"""Whole Report Card in one command: pre-flight, submit, one waiter with a stall watchdog, verdicts.
usage: python3 -I tools/report_card_run.py [--commit SHA] [--tests AllOn,OffX,...] [--stall-min 25] [--out DIR]
  --dry-run: pre-flight only.
Pre-flight (stops before submitting anything if one fails):
  - the commit is on origin/claude/label-rescue-app and has every ReportCard<Name>Test class asked for;
  - the PC answered something in the last 24 h (else: say so to the owner, don't queue a card);
  - the queue: jobs waiting ahead (each ~8 min) are printed, so the finish time is known up front.
Watchdog: a job takes ~8 min (Speed ~8.5). If no result at all arrives for --stall-min minutes while
jobs are still due, it prints STALL with the job ids and exits 2 (nothing is stopped automatically:
check `pcjob.py ping`, then decide). Exit 0 = all results in and judged.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.dirname(HERE)
JOBS = "/home/user/labelrescue-jobs"
RESULTS = "/home/user/labelrescue-results"
PCJOB = os.path.join(HERE, "pc-runner", "cloud", "pcjob.py")
TESTFILE = "mltools/src/test/kotlin/com/labelrescue/mltools/debug/ReportCardTests.kt"
# The standing card (CLAUDE.md): All On + 7 switched-on tools off + Speed.
# Test audit Dec 19: OnSharedTextBoxes / OnLabelCornerFrame / OnOrderedLineRead / OnBarStraightener dropped (those tools are on by
# default now, so the classes were copies of All On; their Off classes stay).
# Audit R4: Number Line Early Stop dropped (tally closed); add it back with --tests when it changes.
DEFAULT = ["AllOn", "OffDigitReaderTeam", "OffBarcodeDispute", "OffBoxTb", "OffRuleBlank", "OffThinRuleBlank", "OffNeighbourGapSides", "OffDamagedDigitKeepsBox", "OffUpsideDown", "OffDataMatrixRepair", "OffDamagedBarcodeSolver", "OffCurvedDigitBands", "OffCloserDigitCrop",
           "OffAdaptiveBurst", "OffFirstTwoDigitFinder", "OffShipperDigitPatterns", "OffDigitCropperSlipFix",
           "OffBlankCells", "OffScanPlanner", "OffAllCoreBarcodeStep", "OffDataMatrixEveryCore", "OffTileReadersEveryCore", "OffNumberLinePicker", "OffSettleBeforeRepair", "OffGroundSaverKeeps26", "OffGroundSaverDigits", "OffGroundSaverStarts", "OffShipperMatch", "OffZipHint", "OffStickerHandOver", "OffUprightBars", "OffSurenessRefit2", "OffBoxLedCut", "OffSplitSideCut", "OffTornLine", "OffStickerFirst", "OffTwoAgainstOne", "OffUspsBarcodeAreaOnly", "OffFnc1Anchor", "OffBarGainAnchors", "OffReAlignmentEveryCore", "OffDigitReaderEveryCore", "OffFiveLooksPerDigit", "OffSurenessRefit", "OffDigitLocator", "OnDigitLocatorInk", "OffFocusedReRead", "OnAuditDeadline", "OnDataMatrixOneBudget", "OffCombinedEvidence", "OnPrintedLineMesh", "OnFlattenedNumberLine", "OnCurvedEdgeFit", "OffSharedTextBoxes", "OffBarStraightener", "OffLabelCornerFrame", "OffOrderedLineRead", "Speed"]


def git(*a, cwd):
    return subprocess.run(["git", *a], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


# Audit R4: what an All On result depends on. Same trees at both commits = same scans, so the earlier result is reused.
SAME_TREE = ["core", "mltools", "models", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradle"]


def reuse_allon(commit, out):
    """Copies the newest finished All On result (last 3 days) whose commit has the same SAME_TREE paths; None if none."""
    photos = os.environ.get("LR_PHOTOS", "/home/user/labelrescue-photos")
    subprocess.run(["git", "pull", "-q", "--ff-only"], cwd=photos, capture_output=True)
    try:   # the exam photo set changes with the private repo: never reuse across a photo-repo commit
        photos_t = int(git("log", "-1", "--format=%ct", cwd=photos))
    except (subprocess.CalledProcessError, ValueError, OSError):
        return None
    jobs_dir = os.path.join(JOBS, "jobs")
    since = time.strftime("%Y%m%d", time.localtime(time.time() - 3 * 86400))
    for f in sorted(os.listdir(jobs_dir), reverse=True):
        if not f.endswith(".json") or f[:8] < since:
            continue
        try:
            with open(os.path.join(jobs_dir, f), encoding="ascii") as fh:
                job = json.load(fh)
        except (ValueError, OSError):
            continue
        if time.mktime(time.strptime(f[:15], "%Y%m%d-%H%M%S")) < photos_t:
            continue
        old = job.get("commit", "")
        if job.get("kind") != "photo-test" or job.get("test") != "ReportCardAllOnTest" or not re.fullmatch(r"[0-9a-f]{40}", old):
            continue
        if subprocess.run(["git", "cat-file", "-e", f"{old}^{{commit}}"], cwd=APP, capture_output=True).returncode:
            continue
        if subprocess.run(["git", "diff", "--quiet", old, commit, "--", *SAME_TREE], cwd=APP).returncode:
            continue
        r = subprocess.run([sys.executable, "-I", PCJOB, "wait", job["id"], "--timeout", "30", "--out", out],
                           capture_output=True, text=True)
        if r.returncode == 0 and "NOT FINISHED" not in r.stdout and os.path.exists(os.path.join(out, "report-card-all-on.csv")):
            return job["id"], old
    return None


def preflight(commit, tests):
    git("fetch", "-q", "origin", "claude/label-rescue-app", cwd=APP)
    if subprocess.run(["git", "merge-base", "--is-ancestor", commit, "origin/claude/label-rescue-app"], cwd=APP).returncode:
        sys.exit(f"PRE-FLIGHT: {commit[:7]} is not pushed to claude/label-rescue-app")
    src = git("show", f"{commit}:{TESTFILE}", cwd=APP)
    missing = [t for t in tests if not re.search(rf"\bclass ReportCard{t}Test\b", src)]
    if missing:
        sys.exit(f"PRE-FLIGHT: no test class at {commit[:7]} for: {', '.join(missing)}")
    git("pull", "-q", "--ff-only", cwd=JOBS)
    git("fetch", "-q", "origin", "main", cwd=RESULTS)
    age_h = (time.time() - int(git("log", "-1", "--format=%ct", "origin/main", cwd=RESULTS))) / 3600
    if age_h > 24:
        sys.exit(f"PRE-FLIGHT: no runner result for {age_h:.0f} h (PC off?): tell the owner before queueing")
    done = set(git("ls-tree", "--name-only", "origin/main", "results/", cwd=RESULTS).split("\n"))
    jobs_dir = os.path.join(JOBS, "jobs")
    cdir = os.path.join(JOBS, "cancel")
    cancelled = set(os.listdir(cdir)) if os.path.isdir(cdir) else set()
    floor = time.strftime("%Y%m%d", time.localtime(time.time() - 2 * 86400))   # older = never answered, not queued
    waiting = [f[:-5] for f in sorted(os.listdir(jobs_dir)) if f.endswith(".json")
               and f"results/{f[:-5]}.txt" not in done and f[:-5] not in cancelled
               and f[:8] >= floor] if os.path.isdir(jobs_dir) else []
    print(f"pre-flight OK: commit {commit[:7]}, {len(tests)} jobs, last runner result {age_h:.1f} h ago, "
          f"{len(waiting)} job(s) ahead in the queue (~{8 * (len(waiting) + len(tests))} min to the last result)")
    return waiting


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--commit")
    ap.add_argument("--tests", default=None, help="only the switches whose code changed since the last card, plus AllOn")
    ap.add_argument("--full", action="store_true", help="every DEFAULT test (only after a broad change)")
    ap.add_argument("--stall-min", type=int, default=25)
    ap.add_argument("--out", default=None)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--fresh-allon", action="store_true", help="always run All On (no reuse, audit R4)")
    ap.add_argument("--judging", default=None, help="tool names the change is (e.g. DigitReader for a retrain): unrecoverable.list lines for them apply")
    ap.add_argument("--resume", metavar="LOG", help="wait again for the jobs on a log's 'submitted:' line (no new jobs)")
    a = ap.parse_args()
    if not a.resume and not a.tests and not a.full:
        sys.exit("give --tests AllOn,<switches whose code changed since the last card> (or --full after a broad scan change)")
    tests = DEFAULT if a.full else [t for t in (a.tests or "").split(",") if t]
    assert all(re.fullmatch(r"[A-Za-z0-9]{2,60}", t) for t in tests), tests
    commit = a.commit or git("rev-parse", "origin/claude/label-rescue-app", cwd=APP)
    assert re.fullmatch(r"[0-9a-f]{40}", commit), "give the full 40-hex commit"
    if a.resume:
        line = [l for l in open(a.resume) if l.startswith("submitted:")][-1]
        ids = {j: t for t, j in (x.split("=", 1) for x in line.split()[1:])}
        assert all(re.fullmatch(r"[0-9]{8}-[0-9]{6}-[0-9a-f]{6}", j) for j in ids), ids
        outs = [l.split(" ", 1)[1].strip() for l in open(a.resume) if l.startswith("out: ")]
        out = a.out or (outs[-1] if outs else os.path.join(RESULTS, "files", "card-" + time.strftime("%Y%m%d-%H%M%S")))
        return wait_and_judge(ids, out, a)
    preflight(commit, tests)
    if a.dry_run:
        return
    out = a.out or os.path.join(RESULTS, "files", "card-" + time.strftime("%Y%m%d-%H%M%S"))
    if "AllOn" in tests and not a.fresh_allon:
        got = reuse_allon(commit, out)
        if got:
            tests.remove("AllOn")
            print(f"AllOn reused from job {got[0]} (commit {got[1][:7]}: core/mltools/models/gradle unchanged)", flush=True)
    ids = {}
    for t in tests:
        r = subprocess.run([sys.executable, "-I", PCJOB, "submit", "--kind", "photo-test", "--test", f"ReportCard{t}Test",
                            "--commit", commit], check=True, capture_output=True, text=True)
        ids[r.stdout.strip().split("\n")[-1]] = t
        time.sleep(2)
    print("submitted:", " ".join(f"{t}={j}" for j, t in ids.items()), flush=True)
    print("out:", out, flush=True)
    wait_and_judge(ids, out, a)


def wait_and_judge(ids, out, a):
    pending, last_new = dict(ids), time.time()
    while pending:
        git("fetch", "-q", "origin", "main", cwd=RESULTS)
        for j in list(pending):
            if subprocess.run(["git", "cat-file", "-e", f"origin/main:results/{j}.txt"], cwd=RESULTS, capture_output=True).returncode == 0:
                r = subprocess.run([sys.executable, "-I", PCJOB, "wait", j, "--timeout", "120", "--out", out],
                                   capture_output=True, text=True)
                why = next((l for l in r.stdout.split("\n") if l.startswith(("NOT FINISHED", "RESULT REJECTED"))), "")
                bad = why or r.returncode
                print(f"{pending[j]} ({j}): {'NOT FINISHED: ' + (why or r.stderr.strip()[-200:]) + ' (results/' + j + '.txt)' if bad else 'done'}", flush=True)
                del pending[j]
                last_new = time.time()
        if pending and time.time() - last_new > a.stall_min * 60:
            print(f"STALL: no result for {a.stall_min} min; still due: " + ", ".join(f"{t}={j}" for j, t in pending.items()))
            sys.exit(2)
        if pending:
            time.sleep(60)
    csvs = sorted(os.path.join(out, f) for f in os.listdir(out) if f.startswith("report-card-") and f.endswith(".csv"))
    allon = [c for c in csvs if c.endswith("report-card-all-on.csv")]
    if not allon:
        sys.exit(f"no all-on table in {out}: verdicts not run")
    rest = [c for c in csvs if c not in allon]
    subprocess.run([sys.executable, "-I", os.path.join(HERE, "report_card.py"), "--unrecoverable",
                    os.path.join(HERE, "unrecoverable.list"), *(["--judging", a.judging] if a.judging else []), allon[0], *rest], check=False)
    print("files:", out)


if __name__ == "__main__":
    main()
