# Live views per job (Dec 18)

What every runner job writes to `live/` and what the window's Animated view draws for it. The owner asked
(Dec 18): every job its own view, the real thing being worked on as big as reasonable, CPU / RAM / GPU rings
top right everywhere. Every producer is display only (never changes answers), throttled, written by atomic
rename, and only runs in the box (`LR_OUT` set). The stall watch still counts only files the work itself writes.

Common to every view now: CPU / RAM / GPU rings (Anim-Rings), the stage strip (`live/stages.txt`: the job's
steps, done = tick, running = pulsing chip) and, where a step has no pictures, the **stage view** instead of the
old "Working" spinner: the step in big type, the gradle task running now with the last 8 tasks (`live/build.txt`,
one write per task start), and what the box is busy with (`live/sys.txt`: CPU, free memory, biggest processes,
"no new output for N s").

| Kind / stage | Shown before | Gap | Now |
|---|---|---|---|
| Gradle start / compile (every gradle job) | spinner | nothing specific | stage view: gradle task now + recent tasks + box processes |
| core-test | test ticks | - | same (+ stage view while compiling) |
| phone-like | number line strips (labels.ppm) | - | same |
| bench | LiveViews panels | - | same |
| real-regions | photo.ppm | - | same |
| photo-test ReportCard | Label Theatre + scan list | - | same |
| photo-test UPS card / Scan Order Lab | scan list (status.txt) | - | same |
| train: Review Guard | spinner | nothing | guard.ppm: the Digit Crops checked (red = not approved, green sample) + stage strip |
| train / digits-cv: datasets | sample.ppm every 2 s | - | same + stage strip |
| train: Digit Reader Training (train_digits / cv folds) | curves only ("spinner" look the owner saw) | no real Digit Crops | **practice wall** (practice.ppm, 36 real Digit Crops read by the model every 0.5 s, read / true under each) as the big left panel; curves on the right (`focus=panels`) |
| cv_digits final fit, before / after | nothing | nothing | loaded.ppm (108 real Digit Crops + truth), judged.ppm (every damaged exam Digit Crop per seed, wrong ones marked), kept.ppm (best seed), packing + gate steps |
| digits-cv: cv_decide | nothing | nothing | disagree.ppm (real Digit Crops where old and challenger disagree), folds.ppm, decision step |
| train: Benchmark | bench_label + strip | - | same + stage strip |
| train-regions-real | regions heat | - | same + stage strip (Practice Data, Layout Guess Model Training) |
| ping | no box | - | left: no box runs (the idle view shows the runner state) |

Producers: `training/livefeed.py` (wall with reads, `show()`, EpochFeed practice wall with its own random
state), `training/cv_digits.py`, `training/train_digits.py`, `training/review_guard.py`, `training/cv_decide.py`,
`training/train_all.sh` (`live_stage`), `tools/pc-runner/box/run-job.sh` (`live_stages`), `gradle/live-ticks.gradle.kts`
(build.txt). Window: `tools/pc-runner/windows/Dashboard.ps1` (Read-StageInfo, Anim-StageStrip, Anim-StageView,
`focus=panels`). CI pictures: `ci/ci-test.ps1` scenarios train-practice, post-fit, gradle-build, stage-only.

Note: the build.txt hook adds a doFirst action to every task in the box only, so the first box build after it
rebuilds once (task cache keys change); later builds hit the cache again.
