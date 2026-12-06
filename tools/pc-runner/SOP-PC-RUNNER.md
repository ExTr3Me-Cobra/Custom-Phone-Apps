# Data-intake SOP for when the PC runner is working (draft, on hold)

**Status:** set aside on Dec 5 at the owner's request. Nothing changes yet. CLAUDE.md's SOP stays in
force until the runner has been installed, has passed its audit, and has finished its first real
job with a correctly signed result. After that, apply the changes below to the SOP in CLAUDE.md and
use the merged version from then on. Until that day, if the runner is offline, use the CLAUDE.md
SOP as written (cloud session and CI).

This draft comes from comparing each step of the CLAUDE.md SOP with what the runner does (DESIGN.md v8).
Job kinds are `core-test`, `phone-like`, `bench`, `real-regions`, `photo-test`, `digits-cv`, `train`
and `train-regions-real`. The limit is 50 jobs a day (a runaway guard). Each job runs at a commit Claude has read.
Results come back signed to the private labelrescue-results repo.

## What stays the same
Claude still does these steps itself, at full attention: reading every record (step 3), the review
of every crop (4), label signs by eye (5), the blind eye tests (6), the fixes (7) and the report
(9). The runner only moves the slow, heavy work off the cloud and CI. The owner's rules are
unchanged: no full photos in the public repo, no loss of accuracy, crops studied one by one.

## Changes, step by step
**0. New: runner check (before step 1).**
- Is the runner's last result recent, and did its audit report no problems? Count how many jobs
  today's limit still allows.
- If it is down, use the cloud/CI SOP and tell the owner. Never wait silently for the runner.

**2. Archive becomes a prerequisite, not just a safety copy.**
- The runner reads photos only from the private photos repo. So archive the export and push it, and
  make `photos.list` right (each scan's own REAL NUMBER), before submitting any job.
- A wrong number in photos.list now quietly mislabels region samples and timing tests. Check the
  lines added against the report before pushing.

**3. Records: add timing evidence from the PC.**
- If a scan is flagged slow: once the photo is archived, run a `photo-test` StageTimingTest job.
- If a damaged scan needs it, run a FrameValueTest job: it replays the scan with fewer frames to
  compare accuracy against time.
- This replaces guessing from the phone log alone.

**4. Crops: no change for now.**
- The runner has no job kind for re-cutting crops from a photo (`CropsFromPhotoTest`), so re-cuts
  stay in the cloud session, which has the private repo.
- RealCropsTest (`photo-test`) can check app-made crops in bulk once the layout work lands.

**6. Region samples: they become a runner job.**
- `RealRegionsTest` runs as a `real-regions` job instead of in the cloud session.
- `regions_real.lrd` now arrives in labelrescue-results, not in
  labelrescue-photos/regions/. Update the "Training on real data" paths in CLAUDE.md to match.
- Blind eye tests of generated data stay in the cloud. They're cheap and they need a fresh agent.

**7. Fixes: a new order, so jobs test the fix.**
- First fix, then `./gradlew :core:test` in the cloud (fast, still required before every push), then
  commit and push.
- Only after that submit `phone-like` and `bench` jobs at that pushed commit. Jobs never run
  unpushed code.
- Compare the results with the last ones, from the results repo, not mltools/build.
- The full `bench modes` (hours long) becomes affordable. Run it once per export instead of the
  quick 0.3 sample.

**8. Retraining moves from CI to the PC.**
- The open-questions rule is unchanged: no training until the owner has answered every open question.
- `digits-cv` replaces the `[train models]` commit. Read REPORT.md and decision.json (the same
  cv_decide rules). Only if the new recipe wins, run `train` with the median best epoch.
- `train-regions-real` replaces the region training that could only run in the cloud.
- Models come back in the private results repo. Claude checks them (signature, the ModelsTest
  benchmark, the damaged exam) before copying them into the public `models/` and pushing. That push
  starts the normal CI build.
- **Owner's decision (Dec 5):** the region model (trained on private photos at 256x256 grayscale,
  outputs only boxes) may be published in the public `models/`. Publish only the model file, never
  its training samples, debug images or per-photo outputs.

**9. Ship: job budget and waiting.**
- **Job budget per export:** typically `real-regions` + `phone-like` + `bench` (+ `photo-test` when a
  scan is slow) = 3-4 jobs; the daily limit (50) is only a runaway guard.
- Several small exports go in one batch of jobs. Urgent bugs go at once.
- **Waiting:** `pcjob.py wait` for short jobs. For long ones, schedule a check-in instead of polling.
- The report to the owner names each job, its result, and how long it took on the PC.

**10. Evaluation: add runner numbers.**
- Add job times, queue waits, jobs that failed or timed out, and whether the daily limit slowed the
  intake. The fresh-agent review gets these too.

## Also to update when this goes live
- CLAUDE.md "Tests": add each test's job equivalent; desktop runs remain the fallback.
- Friday to-do (2): "PC runner runs PhoneLikeTest/ToolBench/region rebuild per export" is covered
  by this SOP. Mark it done.
- The intake script (Friday to-do (1)) should print the job list it would submit, so step 9's
  budget is visible right away.
- Possible new job kind if re-cuts become frequent: `recut` (CropsFromPhotoTest, returns only 32x32
  digit crops). Any new kind is a runner-file change, so it needs the Windows test and a re-pin.
