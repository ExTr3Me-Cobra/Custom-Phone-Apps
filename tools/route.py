"""PC queue + runner last-seen, for the routing rule (CLAUDE.md "Job routing").
Usage: python3 -I tools/route.py [jobs clone] [results clone]   (git pulls both first)"""
import json, os, subprocess, sys, time
jobs = sys.argv[1] if len(sys.argv) > 1 else "/home/user/labelrescue-jobs"
res = sys.argv[2] if len(sys.argv) > 2 else "/home/user/labelrescue-results"
# Read origin/main after a fetch, like pcjob does: a pull does nothing on a clone that is not on its branch
# (Dec 19: the results clone sat on a detached commit, so this printed "PC UNREACHABLE" for a working runner).
for d in (jobs, res):
    subprocess.run(["git", "-C", d, "fetch", "-q", "origin", "main"], capture_output=True)
# The queue as pcjob sees it (no result, not cancelled, last two days): the old count here also took
# failed jobs that never published a result as "queued" (Dec 18).
pc = os.path.join(os.path.dirname(os.path.abspath(__file__)), "pc-runner", "cloud", "pcjob.py")
env = dict(os.environ, LR_JOBS=jobs, LR_RESULTS=res)
out = subprocess.run([sys.executable, "-I", pc, "queue"], capture_output=True, text=True, env=env).stdout
queued = [(l.split()[0], l.split()[1]) for l in out.splitlines() if l[:8].isdigit() and len(l.split()) > 1]
last = subprocess.run(["git", "-C", res, "log", "-1", "--format=%ct", "origin/main", "--", "results"], capture_output=True, text=True).stdout.strip()
age_h = (time.time() - int(last)) / 3600 if last else None
print(f"queued on PC: {len(queued)}")
for j, k in queued: print(f"  {j} {k}")
print("runner last result: " + (f"{age_h:.1f} h ago" if age_h is not None else "never"))
if age_h is not None and age_h > 24: print("PC UNREACHABLE (no result > 24 h): route to GitHub/container")
elif queued: print("PC busy: Model Training -> GitHub if > ~15-20 min queued; digits-cv -> GitHub if > ~10 min")
else: print("PC idle: photo jobs/Report Card -> PC")
