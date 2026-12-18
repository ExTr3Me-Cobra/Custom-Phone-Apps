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
| photo-test ReportCard (every On/Off card test) | Label Theatre + scan list | - | same |
| photo-test UPS card (UpsReportCard*) | Label Theatre + scan list (the doc said scan list only; it always went through ScanWatch with frames) | verdict had no truth | same + the USPS true number, so the Theatre verdict says right / in list / wrong (blank USPS truth = "done") |
| photo-test ReportCardSpeedTest | photo.ppm + labels strip | no scan view | + Label Theatre (each of the 3 runs per photo, `<photo>-rN`) |
| photo-test StageTimingTest | photo.ppm + labels strip | no scan view | + Label Theatre |
| photo-test QuickScanTest | photo.ppm + labels strip | no scan view | + Label Theatre (scans side by side: the newest is featured) |
| photo-test FrameValueTest (Burst Test) | photo.ppm, right per burst length | no scan view | + Label Theatre (`<photo>-fN` = first N frames) |
| photo-test SurenessDataTest | photo.ppm + score | no scan view | + Label Theatre |
| photo-test ReportCardDigitCropper* | photo.ppm "now cutting digits" | no Digit Crops | + cut.ppm: last label's number line with every box and the Digit Crops under it, failed ones red |
| photo-test SidewaysTest | nothing (wrote only at the end) | nothing | given.ppm (photo as handed to the check) + upright.ppm (as the check turned it), running counts |
| Scan Order Lab (ScanOrderLabTest) | nothing | nothing | Label Theatre + scan list (needs ORDER_LAB: not a runner job today) |
| CropsFromPhotoTest | nothing | nothing | cut.ppm: number line, boxes (green saved, orange guessed box, grey not saved) and the Digit Crops (needs OUT: not a runner job today) |
| HandCropTest | nothing | nothing | cut.ppm: the hand box on the photo + the Digit Crop as saved (needs CASES + OUT: not a runner job today) |
| LayoutToolTest, WarpReadTest, UpsStickerReadTest, ReportCardOnePhotoTest | - | - | not runner jobs (need OUT / LIST / UPS_LIST / PHOTO, which job.env never carries); no view added |
| train: Review Guard | spinner | nothing | guard.ppm: the Digit Crops checked (red = not approved, green sample) + stage strip |
| train / digits-cv: datasets | sample.ppm every 2 s | - | same + stage strip |
| train: Digit Reader Training (train_digits / cv folds) | curves only ("spinner" look the owner saw) | no real Digit Crops | **practice wall** (practice.ppm, 36 real Digit Crops read by the model every 0.5 s, read / true under each) as the big left panel; curves on the right (`focus=panels`) |
| cv_digits final fit, before / after | nothing | nothing | loaded.ppm (108 real Digit Crops + truth), judged.ppm (every damaged exam Digit Crop per seed, wrong ones marked), kept.ppm (best seed), packing + gate steps |
| digits-cv: cv_decide | nothing | nothing | disagree.ppm (real Digit Crops where old and challenger disagree), folds.ppm, decision step |
| train: Benchmark | bench_label + strip | - | same + stage strip |
| train-regions-real | regions heat | - | same + stage strip (Practice Data, Layout Guess Model Training) |
| ping | no box | - | left: no box runs (the idle view shows the runner state) |

Scan tests wrapped in `ScanWatch.scan` for the Theatre pass no `cancelled`, so no cut-off and the scan runs exactly as before;
Label Theatre rewrites theatre.txt only when the scene changes (its seconds counter alone no longer feeds the stall watch).
Crop cutter views (`LiveViews.cutter`) are drawn once per photo / case after its files are written, never during the work.

Producers: `training/livefeed.py` (wall with reads, `show()`, EpochFeed practice wall with its own random
state), `training/cv_digits.py`, `training/train_digits.py`, `training/review_guard.py`, `training/cv_decide.py`,
`training/train_all.sh` (`live_stage`), `tools/pc-runner/box/run-job.sh` (`live_stages`), `gradle/live-ticks.gradle.kts`
(build.txt). Window: `tools/pc-runner/windows/Dashboard.ps1` (Read-StageInfo, Anim-StageStrip, Anim-StageView,
`focus=panels`). CI pictures: `ci/ci-test.ps1` scenarios train-practice, post-fit, gradle-build, stage-only.

Note: the build.txt hook adds a doFirst action to every task in the box only, so the first box build after it
rebuilds once (task cache keys change); later builds hit the cache again.
