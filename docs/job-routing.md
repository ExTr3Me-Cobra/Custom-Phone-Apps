# Where each job runs: PC, GitHub or Claude's container (owner's request, Dec 6)

Short rules live in CLAUDE.md ("Job routing"). This file has the measurements, every combination
considered, and why each breakdown was chosen.

## The three places

| | Owner's PC (sealed box) | GitHub Actions | Claude's cloud container |
|---|---|---|---|
| CPU | 30 threads, 38 GB box limit | 4 cores, 16 GB | 4 cores, 15 GB |
| Owner's photos (private) | yes (sent into each box, in memory only) | **never** (public repo) | yes (private photos repo cloned) |
| Start-up cost per job | box import + seal ~3-5 min (box disk off: slower), first build 5-10 min, then ~1 min with build reuse; audit ~1 min per box | ~2-3 min queue + setup | none (already running) |
| Runs while... | the owner's PC is on | always | the session is open (the container is reclaimed when idle) |
| Costs | owner's electricity, PC busy | free (public repo) | Claude's tokens for orchestration only (computing is free; read only summary lines) |
| Results stored | PC folder + private results repo (signed) | run artifacts -> copied by Claude into the results repo | Claude pushes to the results repo |

Storage rule (owner, Dec 6): every result, wherever it ran, ends up in the private results repo
(`labelrescue-results`, `results/<id>.txt` + `files/<id>/`, a `RAN ON pc|github|container` line) AND in
the PC's results folder (`C:\LabelRescueRunner\results\<id>`). Today only PC results do both; the PC
helper mirroring GitHub/container results from the repo into its folder is still to be built (item R1).

## Measured times (Dec 6)

| Job | PC | GitHub | Container |
|---|---|---|---|
| Code Check (core-test) | 82 s | inside the 2-min app build | ~3 min (est.) |
| Quick Phone Simulation (phone-like/QuickScan, photos) | 146 s | not allowed (photos) | ~15 min (est.) |
| Report Card on/off job (76 scans) | 6.5 min | not allowed | ~45 min (est., 4 cores) |
| Full Report Card, old `bench` | 17 min | not allowed | ~2 h (est.) |
| Whole Report Card now (12 jobs, one box) | ~80 min | not allowed | ~8 h (est.) |
| One-photo rerun with log (ReportCardOnePhoto) | ~3 min + box start | not allowed | ~2.5 min (measured) |
| Sureness data (all photos x 4 seeds) | ~45 min (est.) | not allowed | ~5 h (est.) |
| Mark Where The Barcode And Number Are (real-regions) | 94 s | not allowed | ~10 min (est.) |
| Digit Reader Model Training Method Test (digits-cv) | 16 min | 37 min | ~40 min (est.) |
| Model Training (train) | 55 min | 85 min (fastest 53) | ~1.5-2 h (est.) |
| Teach The Layout Guess Model on real photos | 6.5 min | not allowed | ~30 min (est.) |
| Windows test, box image build | n/a | 10 min / ~15 min | n/a |
| Small fits (fit_fusion, fit_sureness, report_card.py, cv_decide) | n/a | n/a | seconds |

## Every combination considered

1. **Everything on the PC.** Fastest per job, but a long photo queue makes training wait behind it.
2. **Everything public on GitHub, photos on the PC.** GitHub is 1.5-2.3x slower; worth it only when
   the PC is busy at the same time.
3. **Photo jobs split between PC and container.** The container is 6-8x slower; it only wins for
   single scans or one short job when the PC is busy (no box start, no build).
4. **Several PC boxes at once.** No: every job already uses all 30 threads, all boxes share one WSL
   machine and memory limit; batching already removed the per-job start-up.
5. **GPU box.** No for now (small gain on training only, reopens the graphics-driver path; see
   project-notes).
6. **Training method trials in parallel** (several recipes): one recipe on the PC, others on GitHub at
   the same time (public data) -> the slowest finishes in ~37 min instead of 16 min x N. Wins for N >= 2.
7. **Container as the "analysis desk"**: fits, verdicts, sheets, debug scans: always (seconds, no queue).

## Most efficient breakdowns (by situation)

| Situation | PC | GitHub | Container |
|---|---|---|---|
| A. Code change, no model change | Quick Phone Simulation (+ the Report Card pieces the change touches, same box) | app build + Code Check (already on every push) | verdicts (report_card.py) |
| B. Export intake | Digit Cropper score, Report Card pieces the new data touches, Sureness data refresh, Teach The Layout Guess Model if region samples changed | Model Training if >= 100-150 new checked crops **and** the PC queue has > ~30 min of photo work; else the PC | crop sheets + eye check, photo archive, fit_fusion / fit_sureness, verdicts |
| C. Retrain night | Training Method Test -> Model Training -> whole Report Card (one chain, one box per step) | only if the PC is busy with another photo queue | refit Label Rescue Sherlock + Sureness, verdicts |
| D. One tool changed | All On + that tool's on/off (one box, ~15 min) | - | verdict |
| E. Explain one wrong scan | - (box start costs more than the scan) | - | ReportCardOnePhotoTest (2.5 min) |
| F. Monthly full Report Card + switched-off tools | overnight, one box | - | verdicts, report |
| G. Runner change | - | box image build + Windows test (only place) | pin + install line |
| H. Several training recipes to compare | one recipe | the other recipes, same time | cv_decide on all results |
| I. PC off or busy for hours | - | public jobs | one short photo job at most (it's 6-8x slower) |

**Big queues (owner, Dec 6): run all three at once.** Each job goes to the place where it would finish
soonest, counting that place's queue: GitHub runs up to ~20 jobs at the same time (free for a public repo),
so 5 recipe trials take ~37 min there vs 5 x 16 = 80 min on the PC; the container takes an independent
photo job when that ends the whole queue sooner (a 12-job Report Card: PC 11 jobs ~72 min while the
container does 1, instead of 78 min). Linked jobs stay on one machine: an on/off pair is compared with its
All On baseline, and while right/wrong reproduces across machines (the All On rerun matched exactly),
seconds don't.

Tie-breakers for small queues: PC first for anything with photos; for public jobs PC when idle, GitHub when the PC
already has > ~30 min queued; the container never for whole Report Cards (hours) unless the owner asks.

## To build (in order of payoff)
- **R1** PC helper mirrors results that ran on GitHub or in the container from the results repo into
  its results folder and window history (parsed as data, same checks as its own).
- **R2** `pcjob.py submit --where auto|pc|github|container`: auto = soonest finish over the three queues (linked
  jobs kept together), else the tie-breakers above;
  github dispatches the workflow and a waiter copies its artifact into the results repo; container runs
  the job here in the background and publishes in the same format.
- **R3** Training method trials split across PC and GitHub (situation H).
