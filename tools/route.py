"""PC queue + runner last-seen, for the routing rule (CLAUDE.md "Job routing").
Usage: python3 -I tools/route.py [jobs clone] [results clone]   (git pulls both first)"""
import json, os, subprocess, sys, time
jobs = sys.argv[1] if len(sys.argv) > 1 else "/home/user/labelrescue-jobs"
res = sys.argv[2] if len(sys.argv) > 2 else "/home/user/labelrescue-results"
for d in (jobs, res):
    subprocess.run(["git", "-C", d, "pull", "-q", "--ff-only"], capture_output=True)
done = {f[:-4] for f in os.listdir(os.path.join(res, "results")) if f.endswith(".txt")}
queued = []
for f in sorted(os.listdir(os.path.join(jobs, "jobs"))):
    if f.endswith(".json") and f[:-5] not in done:
        try: kind = json.load(open(os.path.join(jobs, "jobs", f))).get("kind", "?")
        except Exception: kind = "?"
        queued.append((f[:-5], kind))
last = subprocess.run(["git", "-C", res, "log", "-1", "--format=%ct", "--", "results"], capture_output=True, text=True).stdout.strip()
age_h = (time.time() - int(last)) / 3600 if last else None
print(f"queued on PC: {len(queued)}")
for j, k in queued: print(f"  {j} {k}")
print("runner last result: " + (f"{age_h:.1f} h ago" if age_h is not None else "never"))
if age_h is not None and age_h > 24: print("PC UNREACHABLE (no result > 24 h): route to GitHub/container")
elif queued: print("PC busy: Model Training -> GitHub if > ~15-20 min queued; digits-cv -> GitHub if > ~10 min")
else: print("PC idle: photo jobs/Report Card -> PC")
