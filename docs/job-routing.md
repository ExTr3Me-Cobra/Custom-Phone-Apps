# Where each job runs: PC, GitHub or Claude's container

Agreed Dec 6 between Claude and a fresh reviewer agent (owner's request: every scenario, most efficient,
agreed and confident). Short rules at the end of this file. Revisit when a measurement in
"Measure next" moves a break-even.

## The three places

| | Owner's PC (sealed box) | GitHub Actions | Claude's cloud container |
|---|---|---|---|
| CPU | 30 threads, 38 GB box limit, one box at a time (every job already uses all threads) | 4 cores / 16 GB per runner, up to ~20 runners at once, free (public repo) | 4 cores, 15 GB, shared with Claude's other work |
| Owner's photos | yes (in memory only) | **never** (public repo) - includes Model Training with TEACH=regions-real | yes (private repo clone) |
| Start-up per job | cold box ~2.5-5 min submit-to-test (measured Dec 14); warm (a box already running that commit, build reused) ~25 s | ~3 min | 0 |
| Available | while the PC is on | always | only while the session is open (can be reclaimed) |
| Seconds usable for keep-or-drop | yes, within one box | n/a | **no** (different machine, noisy) |

Every result, wherever it ran, goes to the private results repo AND the PC's results folder with a
`RAN ON pc|github|container` line (container: push each finished job at once, never one final push).

## Working numbers (Dec 6; "est." = not measured yet)

| Job | PC | GitHub | Container |
|---|---|---|---|
| Code Check | 82 s (+2.5-5 min cold box) | ~2 min (inside the app build) | ~3 min est. |
| Quick Phone Simulation (photos) | ~2.5 min (+start-up) | not allowed | ~15 min est. |
| One Report Card on/off job (88 exam scans per seed) | 6.5 min (6 runs) | not allowed | ~45 min est. |
| Whole Report Card (`--full`, Dec 16: 15 tests, 1 job-hour each; since Dec 15 only All On + changed switches are run) = up to 15 jobs, **exactly 12 job-hours = one box** | ~80 min + start-up | not allowed | never |
| One-photo rerun with full log | box start-up dominates | not allowed | 2.5 min (measured) |
| Sureness data (all photos x 4 seeds) | ~45 min est. | not allowed | ~5 h est. (never) |
| real-regions / Layout Guess Model on real photos | 94 s / 6.5 min | not allowed | ~10 / ~30 min est. |
| digits-cv (already 5 runners, one per fold) | 16 min | 37 min (2 runs) | no |
| Model Training (digits) | 55 min (~67 cold) | 85 min median, 53-85 (9 runs): plan 85 | no |
| Windows test / box image | n/a | 10 / ~15 min (only place) | n/a |
| Fits, verdicts, crop sheets | n/a | n/a | seconds |

## Rules (agreed)

1. **Photos never go to GitHub**, including regions-real training.
2. **Per job, pick the place with the lowest wait + start-up + run time** (PC 2.5-5 min cold / ~25 s warm,
   GitHub 3 min, container 0). Break-evens: Model Training goes to GitHub once the PC has more than
   ~15-20 min queued ahead of it; digits-cv once the PC has more than ~10 min queued.
3. **Code Check and app builds: GitHub always** (a cold PC box costs ~4-6 min for an 82-s test; the GitHub build runs it anyway).
4. **Keep-or-drop sets** (All On + the tools' on/off + speed) run in **one PC box**, never split, never
   in the container.
5. **The container** takes only: explaining single scans; Claude's analysis (fits, verdicts, sheets);
   and, when the PC is off or busy for hours, short photo jobs that need no speed verdict (under ~30 min
   est.), marked "provisional, confirm on PC". Never whole Report Cards or Sureness data.
6. **Independent public jobs fan out on GitHub** (recipe trials, folds, a second training).
7. **Follow dependencies**: recipe test -> training -> Report Card on the new models -> refits. A job
   meant for models about to change waits for them. A training on GitHub commits `models/` and triggers
   a build: PC jobs after it target the new commit (new commit = cold box).
8. **Job-hours**: the whole Report Card fills one box's 12 job-hours exactly; any extra same-commit job
   (Quick Phone Simulation, real-regions) would silently start a second box: queue those first or in
   their own batch on purpose. digits-cv (12) and train (12) always get a box each.
9. Daily cap: 50 PC jobs.
10. **Big photo jobs go to the PC, not the container (owner, Dec 20).** Layout Tool runs over the photo list, cutter runs
   (CropsFromPhotoTest) over many photos, Scan Order Lab and the like: `pcjob.py submit --kind photo-test` (if a test can't be
   sent that way yet, add it to pcjob / the runner through the Runner update chain, docs/pc-runner-sop.md; until then ask the owner
   before running it in the container). Reason: a long gradle run in the container blocks `tools/prepush.sh` (never two gradle runs
   at once), so every push waits for it (Dec 20: an icon push waited an hour behind a Layout check). The runner only runs pushed
   commits, so **a new tool or behaviour change is pushed switched OFF** (its LR_ switch defaults to the old behaviour) until its
   check passes; then it is turned on by its own commit and goes through the Report Card as usual. The container keeps only what
   rule 5 allows (single scans, analysis, short provisional jobs while the PC is off / busy).

## Best breakdown per scenario (PC idle, cold box)

| | Scenario | PC | GitHub | Container | Finish |
|---|---|---|---|---|---|
| A | Code change only | Quick Phone Simulation | build + Code Check | verdicts | ~15 min |
| B | Export intake | one box on the intake commit: Digit Cropper score + the Report Card pieces the new data touches + Sureness data (~60-70 min) | after the owner's answers (SOP step 8): Model Training **in parallel** with the PC photo box (85 min vs ~70 wait + 67) | crop sheets, archive, fits | ~1.5 h, then the retrain chain |
| C | Retrain night (current recipe; digits-cv runs only for a new recipe or a big crop increase, owner's rule) | train (~67) -> new commit -> whole Report Card (~92) | train instead if the PC is busy/off at the start (plan 85) | refit Label Rescue Sherlock + Sureness (seconds) | ~2.7 h |
| C' | Recipe night | train with the CURRENT recipe and last run's epochs (7), started at once on the same commit and crop set the CV sees | digits-cv; optionally a NEW-recipe train at the same time | cv_decide | keep the PC model if CV keeps OLD **and** inside the CV the fold scores at epochs 6/7/8 are within seed noise; else use the CV's numbers (the GitHub NEW train if NEW won) |
| D | One tool changed | All On + that tool's on/off, one box | - | verdict | ~25 min |
| E | Explain one wrong scan | - | - | ReportCardOnePhotoTest | 2.5 min |
| F | Monthly whole Report Card incl. switched-off tools | overnight; if it exceeds 12 job-hours, split into two boxes on purpose (+~5 min) | - | verdicts | ~1.5-3 h |
| G | Runner change | owner installs after | box image + Windows test | pin + install line | 10-15 min + install |
| H | N training recipes | one recipe only if idle and N <= 2 | all recipes at once (5+ runners each) | cv_decide | ~37 min for any N |
| I | PC off or busy for hours | - (keep-or-drop sets and Sureness data wait for it) | all public jobs | short accuracy-only photo jobs (Digit Cropper, real-regions, Quick Phone Simulation, one-photo reruns), provisional | - |
| J | Big mixed queue (Report Card + Sureness data + training + 3 recipes) | train if idle (67), then Report Card on the new models (92), then Sureness data on them (~50, own box) | the 3 recipe trials at once (~37), train if the PC is busy | refits | ~4.1 h; if the Report Card is for the CURRENT models: PC Report Card + Sureness (~145) in parallel with GitHub trials -> train (~122): ~2.5 h |
| K | Layout Guess Model on real photos (TEACH=regions-real) | always (private samples) | never | - | ~7 min + start-up |
| L | Burst test on real frames | PC (private frames) | never | - | - |
| M | Urgent small photo job while the PC is busy for hours (boxes can't be interrupted) | - | - | container, provisional | minutes |

Not worth it (checked): several PC boxes at once (no light jobs; one WSL VM and memory limit), a GPU box
(small training gain, reopens the graphics-driver path), the container for whole Report Cards (hours;
no usable seconds). Bigger win than any routing change: cutting the PC's photo hours themselves (second
seed only when the first is close; reuse the All On baseline for the same commit/models/seed).

## Measure next (each can move a break-even)
1. Real cold box start-up on the PC, and whether the build ever carries over between boxes.
2. Container time for one on/off job and for Quick Phone Simulation (if much better, revisit I).
3. GitHub digits-cv split per fold x run (15 runners): if near 16 min, digits-cv always goes to GitHub.
4. GitHub Model Training split per model taught.

## To build
- **R1** PC helper mirrors GitHub/container results from the results repo into its folder and history.
- **R2** `pcjob.py submit --where auto|pc|github|container`: rule 2's comparison over the three queues,
  keep-or-drop sets kept together, dependencies respected.
- **R3** digits-cv per fold x run on GitHub (then measure 3).

## Summary formerly in CLAUDE.md (moved Dec 14)

## Job routing: PC, GitHub or Claude's container (agreed with a fresh reviewer, Dec 6; full table: docs/job-routing.md)
- Owner (Dec 12): ALWAYS route by this rule; before any push that starts a job (incl. `[train models]`), check the PC queue
  first and pick the cheapest of container / GitHub / PC. Never default to GitHub by habit.
- Photos never on GitHub (incl. TEACH=regions-real). Per job: lowest wait + start-up + run (PC 2.5-5 min cold / ~25 s warm,
  GitHub 3, container 0); Model Training -> GitHub once the PC has > ~15-20 min queued, digits-cv > ~10 min.
- Code Check + builds: GitHub always. Keep-or-drop sets (All On + on/offs + speed): one PC box, never split, never
  the container (its seconds don't count). Whole Report Card (--full) = 15 jobs (~2 h real; normal card 2-5 jobs): extra same-commit
  jobs start a second box (queue them first/separately).
- Container: single-scan explanations, analysis (fits, verdicts, sheets), and only when the PC is off/busy short
  accuracy-only photo jobs marked provisional; push each result at once. Independent public jobs fan out on GitHub.
- Follow dependencies (recipe test -> training -> Report Card on new models -> refits); a GitHub training makes a
  new commit (PC jobs after it = cold box). Retrain night ~2.7 h on the PC; recipe night: PC trains the current
  recipe at once while GitHub runs digits-cv (keep it only if CV keeps OLD and epochs 6/7/8 tie within noise).
- To build: R1 PC mirrors GitHub/container results; R2 pcjob --where auto; R3 digits-cv per fold x run.

