# Label Rescue: Efficiency Audit (Dec 14, 2026)

Audit only: nothing was changed. Every item is a proposal for Claude to work through, in the order
of the top 10 unless the owner re-orders. Hard rules apply to every item: no accuracy loss (proof
named per item), offline except the USPS/UPS look-up, User Mode stores nothing, no ML Kit
decompiling, no full photos in the public repo or on GitHub CI, no safety check weakened.

Entry fields: **Evidence** / **Proposal** / **Gain** / **Risk** (to accuracy) / **Effort** (S < 1/2 day,
M about 1 day, L several days) / **Verify** / **Owner OK** needed?

"Report Card pair" = All On vs the change, 54 exam photos x 2 seeds, judged by the keep-or-drop rule
(zero new confident-wrong, ties against seed noise, rank score, then speed), plus the damaged exam
when a model changes.

## Where the numbers come from

- Phone: `exports/*/training_report.txt` in the private repo (12 exports, 144 scans). Per-stage times
  exist only in the newest export, 20261211-0834 (app 0.1.238-380, 41 scans with stage lines).
  **It predates** the Data Matrix Repair speed change, USPS First / Live Confirm, Early Website Check
  and PP-OCRv6 Tiny. No phone number exists yet for any of them.
- PC runner: 115 results in `labelrescue-results/results/`, Dec 6-14.
- GitHub: the last 400 workflow runs (Dec 6-14), step timings of build #454, train-models #401,
  digits-cv #295.
- Tokens: the two session transcripts (2.53 billion tokens in total) and 69 helper transcripts.

### Phone profile (export 20261211-0834)

| Scan path | Scans | Median | Max | Share of all scan seconds |
|---|---|---|---|---|
| Full barcode decode | 33 | 2.3 s | 8.7 s | 16% |
| Printed number only | 4 | 14.7 s | 33.5 s | 10% |
| Barcode rescue + text | 4 | 81.3 s | 305.4 s | 73% |

| Stage (worker-seconds) | Share | Scans using it | Median | Worst |
|---|---|---|---|---|
| Data Matrix Repair | 37.1% | 5 | 12.0 s | 300.9 s |
| Text reading | 34.6% | 38 | 1.6 s | 107.7 s |
| Damaged Barcode Solver (measuring) | 21.3% | 5 | 7.3 s | 185.3 s |
| Barcode decoders | 6.1% | 41 | 0.1 s | 27.1 s |
| Barcode partial decode | 0.7% | 8 | 0.6 s | 3.6 s |
| Digit Reader | 0.2% | 7 | 0.1 s | 1.3 s |

- Three quarters of scans are clean and take about 2 s; three quarters of the waiting is in the
  few rescue scans. Both ends matter: the clean path is felt on every package, the tail is felt as "stuck".
- The clean median crept up with versions: 0.9-1.0 s (0.1.40-82), 1.6 s (0.1.104-114), 2.3 s (0.1.124-380).
- Desktop Report Card, s/scan: all-on 18.0 (Dec 12), 15.4 (Dec 13), 6.2 with PP-OCRv6 Tiny. With Tiny:
  clean decode mean 4.3 s (max 38.6), recovered mean 37.0 s. Speed test before Tiny: text reading 78% of
  worker time. No Speed test with stage data exists after Tiny.

---

## Top 10 By Value For Effort

| # | Item | Area | Effort | Gain |
|---|---|---|---|---|
| 1 | Stop the compaction thrash (window about 300k, smaller fixed context) | Tokens | S | about 30% of token spend on busy days |
| 2 | Lean CLAUDE.md: 43 kB -> about 12 kB, rest to docs/ loaded on demand | SOP | M | -7.9k tokens on every turn; contradictions gone |
| 3 | Training: benchmark only the models that were retrained | Training | S | about 50 of 116 min per training |
| 4 | Rescue tail: Data Matrix Repair on one located square + scan-wide budget; measure each barcode once | App | M | targets 58% of phone stage time; bounds the 116-305 s scans |
| 5 | Text reading: one detector pass per frame, keep the Quick Read reads, unblock the single detector | App | M | targets 35% of phone stage time (78% on the PC before Tiny) |
| 6 | Developer Mode: show the answer first, run the learn step after | App | S-M | about 1 s off nearly every clean Developer Mode scan |
| 7 | Phone Speed Check (in-app model timing on GPU / CPU / int8) + fresh export | App | M | the missing phone numbers; decides delegates and int8 |
| 8 | Report Card in one command, with pre-flight, stall watchdog, closed tools dropped | Runner | M | about 50 min card, no failed rounds, about 500 fewer status turns |
| 9 | Build only when app/core/models/gradle files change | CI | S | 64% of builds and releases gone |
| 10 | Fix DigitMapTest and finish the Digit Position Map measurement | App/Tests | S | decides whether text detection can be skipped |

---

## 1. App Scan Speed

### A1. Rescue tail: Data Matrix Repair on one located square, one budget (top 10 #4)
- **Evidence:** 37.1% of phone stage time, 300.9 s in one scan. `RecoveryPipeline.kt:1389-1418`: 5 overlapping
  60% tiles x 5 variants x 3 decoders (75 decodes per frame), then Data Matrix Repair per tile under a
  per-frame budget (`:1394`); User Mode budget 30 s per frame x 3 frames (`AppViewModel.kt:591-598`).
  `DataMatrixRescue.kt:52-67` re-crops each ink square at 2 margins and searches again. PC: label 0032
  still takes 35-39 s with Tiny. The Dec 12 speed change (6701803) has no phone measurement.
- **Proposal:** find the Data Matrix square once per frame (ink-square finder on the whole frame), repair
  only the tile that holds it, sharpest frame first, under one scan-wide budget; stop the moment a second
  frame or the printed number confirms. Tiles without a square are skipped, never the square itself.
- **Gain:** up to 4/5 of the repair work per frame; the 300 s case bounded by the scan budget.
- **Risk:** a square missed by the finder loses the repair. Guard: fall back to the 5 tiles when no square is found.
- **Effort:** M. **Verify:** Report Card pair; 0032 must stay right on both seeds; replay the 5 phone scans that
  used the repair from archived bursts. **Owner OK:** no.

### A2. Damaged Barcode Solver: measure each barcode once (top 10 #4)
- **Evidence:** 21.3% of stage time, 185.3 s in one scan. `RecoveryPipeline.kt:1297-1326`: every variant of each
  of up to 5 regions goes through all decoders, `partialDecoder.measure` and `measureUps`; then a bars pass
  (`:1332-1352`) and every region again (`:1353-1365`). `Code128Partial.kt:220` scans both directions over several closings.
- **Proposal:** dedupe the bars pass against the regions pass (same box, same variant = one measurement);
  measure gray and CLAHE first, the other variants only while the evidence is weak; skip `measureUps` when
  no UPS sign is present.
- **Gain:** roughly half of the measuring time (estimate; needs a counter of duplicate calls first).
- **Risk:** weak evidence that only a later variant would have strengthened. Guard: "weak" threshold set from the
  archive so no archived right answer is lost.
- **Effort:** M. **Verify:** the 122 archived Damaged Barcode Crops (64 right must stay 64, 0 new wrong takes), then a
  Report Card pair (0031/s1 is the label this tool holds). **Owner OK:** no.
- **Counter (Dec 15, log line "barcode measuring by pass/variant", LR_MEASURE_DUP=1 adds pixel-identical repeats):** container
  scan of the Target streak label (seed 1): 0 pixel-identical repeats (dedupe gains nothing); measuring 8.8 s of 128 s summed stage
  time (text reading 95.6 s); rot-3/rot+3 regions 2.6 s, gray+CLAHE 3.5 s. Next: read the line in the next export's phone logs
  before building variant ordering.

### A3. Text reading: one detector pass per frame (top 10 #5)
- **Evidence:** text reading 34.6% on the phone (107.7 s worst, 224 reads), 78% in the PC Speed test before Tiny.
  `RecoveryPipeline.kt:1139-1156`: two whole-page reads per frame (gray and CLAHE), each a 960x960 detector pass
  (`PaddlePage.kt:44, 75`); boxes are not shared between the two.
- **Proposal:** detect once on gray, read the lines on gray; read the same boxes on CLAHE only for lines that
  are unsure or digit-like (number line, ZIP lines). Second detector pass only if the first finds no number line.
- **Gain:** about half the detector passes; fewer line reads on clean labels.
- **Risk:** a line only CLAHE detects. Guard above (second pass when no number line).
- **Effort:** M. **Verify:** Report Card pair + PhoneLikeTest; count lines found per photo before/after. **Owner OK:** no.
- **Status (Dec 14):** built behind a switch, off: `RecoveryPipeline.SHARED_BOXES` (LR_SHARED_BOXES=1 on); CLAHE reads the gray
  page's boxes only when gray found a number line, else its own full pass. Judged by `ReportCardOnSharedTextBoxesTest` on the PC card.

### A4. Keep the Quick Read reads (top 10 #5)
- **Status (Dec 14):** done (Text-Read Cache, LR_NO_READ_CACHE=1 off); Report Card pair Dec 13-14.
- **Evidence:** `RecoveryPipeline.kt:382-389`: Quick Read reads the 2 sharpest frames with its own pool; when it does
  not settle, its reads are thrown away and Stage 1 reads the same frames again (`:403-428`).
- **Proposal:** hand the Quick Read line reads to Stage 1 as that frame's first variant.
- **Gain:** two frame reads on every scan that leaves the clean path (1.6 s median, far more on hard labels).
- **Risk:** none (same reads, used once). **Effort:** S. **Verify:** Report Card pair must be identical in answers. **Owner OK:** no.

### A5. Unblock the detector (top 10 #5)
- **Evidence:** `OnDeviceModels.kt:212`: the detector pool has 0 CPU copies, so up to 6 frame workers
  (`ScanSpeed.kt:18`) queue on one GPU detector; the line reader has GPU + 2 CPU copies (`:181`).
- **Proposal:** measure first (A8). Then either add 1-2 CPU detector copies (the Tiny detector is 1.8 MB) or
  cap frame workers at the number of detector copies so cores are not wasted waiting.
- **Gain:** wall time of the 14-34 s printed-number scans; size unknown until measured.
- **Risk:** none for answers (same model, float). Memory: check on the phone. **Effort:** S after A8.
  **Verify:** Phone Speed Check + next export stage times. **Owner OK:** no.

### A6. Developer Mode: answer first, learn after (top 10 #6)
- **Status (Dec 14):** done Dec 14 (Developer Mode answer pass, then Training Pass); check clean median + Digit Crop counts in the next export.
- **Evidence:** text reading ran in 30 of 33 full-decode scans (median 1.0 worker-s) only for the learn step
  (`RecoveryPipeline.kt:352-364`), which User Mode skips. The owner scans in Developer Mode daily.
- **Proposal:** return the decoded number at once (result screen, look-up), run the learn step (Digit Crops,
  layout) as a follow-on job on the same frames; the training record is saved when it finishes.
- **Gain:** about 1 s of the 2.3 s clean median in Developer Mode.
- **Risk:** none for recognition; training records must still be complete (count Digit Crops per export before/after).
- **Effort:** S-M. **Verify:** next export: clean median, Digit Crop counts. **Owner OK:** no.

### A7. Clean path: stop Phase 1 at the first read
- **Status (Dec 14):** (a) done: the scan log has "phase 1 reader times" per reader; (b)-(d) wait for an export with it.
- **Evidence:** clean median drifted 0.9 -> 2.3 s. `RecoveryPipeline.kt:366-373, 1430-1457`: sequential loop,
  every frame at 2400 px through ML Kit, zxing-cpp, ZXing in turn. By reader: ML Kit Data Matrix 1.9 s median,
  zxing-cpp Data Matrix 3.6 s. Labels with a UPS line: 6.7-8.0 s on 3 of 4.
- **Proposal:** (a) time-stamp Phase 1 per decoder in the log to see where 2.3 s goes; (b) ML Kit on all frames
  first, the two slower decoders only on frames it missed; (c) frames handed over by Live Confirm skip Phase 1;
  (d) find why a UPS line triples a clean scan.
- **Gain:** up to about 1 s on 75% of scans.
- **Risk:** none if every decoder still runs before the scan gives up (order only).
- **Effort:** S-M. **Verify:** Report Card pair (answers identical) + next export. **Owner OK:** no.

### A8. Phone Speed Check: measure models on the phone (top 10 #7)
- **Evidence:** GPU delegate first, CPU fallback, no NNAPI, batch 1, float (`OnDeviceModels.kt:57-75, 110-116`). No
  per-model phone timing exists; whether the GPU beats 4-thread CPU for the 1.8 MB / 4.4 MB Tiny models is unknown.
- **Proposal:** a Developer Mode button that times detector, line reader and Digit Reader on a built-in synthetic
  image: GPU vs CPU 1/2/4 threads vs NNAPI, 1 vs N copies, float vs int8 file when present; the table goes into the
  export. Offline, stores only numbers.
- **Gain:** turns A5, A9 and A10 from guesses into decisions; likely the largest single lever for text reading.
- **Risk:** none (measurement). **Effort:** M. **Verify:** numbers in the next export. **Owner OK:** yes (new Developer Mode button; one export wanted soon).
- **Status (Dec 14):** built: Settings > Phone Speed Check (`pipeline/PhoneSpeedCheck.kt`), GPU / NNAPI / CPU 1-2-4 threads /
  1-3 copies for det, rec and Digit Reader; `speed_check.txt` in the export. NNAPI is timed only (a start that closed
  the app is not retried); int8 rows once an int8 file exists (A9).
- **Result (Dec 15):** phone (SM-S948U) det GPU 11.8 ms / CPU 62 ms, rec CPU 2.9 ms, Digit Reader 0.2 ms: models are about
  85 ms per page, the phone's text-read stage about 480 ms per read. The gap is Kotlin pre/post work and waiting, not
  inference. Done (bit-identical, unit tests): area-average downscale 1.6x faster, detector input via lookup table,
  flood fill without boxing, argmax once per timestep, contrast boost 3x (47.7 -> 15.3 ms per photo on desktop).
  New scan-log line "text model times" (wait for a free copy vs run, per scan) shows whether waiting matters.
  A5 (extra CPU detector copies) is unlikely to help: CPU copy is 5x slower than the GPU one; decide from "text
  model times". Line reader output now read as one flat array (no per-timestep copy, ~55 MB less garbage per page
  on the phone); line pre/post on desktop 26-33 -> 19 ms per page. Same-output check: TextReadProfileTest.digest
  (623 lines, digest unchanged).

### A9. int8 text-reader and Digit Reader models
- **Evidence:** models are float (`OnDeviceModels.kt:110-116`); text reading is the top everyday stage.
- **Proposal:** post-training int8 quantisation of det/rec (calibrated on Number Line Crops and Barcode Crops from the
  private set, done on the PC) and of the Digit Reader (calibrated on real Digit Crops). Ship only if A8 shows a
  clear speed gain on the phone.
- **Gain:** typically 2-3x on CPU for conv models; unknown here until A8.
- **Risk:** real: quantisation changes outputs. **Verify:** Report Card pair with the int8 files on the desktop (same
  TFLite files) + damaged exam for the Digit Reader + PhoneLikeTest; zero new confident-wrong. **Effort:** M.
  **Owner OK:** no (ships only on a keep-or-drop win).

### A10. Detector at a lower first-pass resolution
- **Evidence:** fixed 960x960x3 detector input (`PaddlePage.kt:75`), page max side 2000 (`RecoveryPipeline.kt:1139`).
- **Proposal:** first pass at 640 or 736; 960 only when no number line is found or lines are unsure.
- **Gain:** about 2x on the detector pass when the first pass suffices.
- **Risk:** small print missed at low resolution; the fallback covers it. **Effort:** S. **Verify:** Report Card pair,
  lines-found count per photo. **Owner OK:** no.

### A11. Digit Position Map: skip detection when the barcode locates the digits (top 10 #10)
- **Evidence:** the measurement run failed after 31 min on a format-string bug: `DigitMapTest.kt:112-113` (and `:115`)
  put a "%" value inside a string then passed to `.format`, so no report was written.
- **Proposal:** fix the two lines, write results as the test goes, run it on the PC (photos). If "family" prediction
  puts digit boxes within the Digit Cropper's tolerance, add a path: barcode box found -> predicted Digit Crops -> Digit
  Reader, text detection only when sureness is low.
- **Gain:** removes the detector + line reads on labels of known designs (most of the owner's mail).
- **Risk:** wrong boxes on unknown designs; gate on known family + Digit Reader sureness. **Effort:** S to measure, L to build.
  **Verify:** DigitMapTest numbers, then Report Card pair. **Owner OK:** no for the measurement.
- **Status (Dec 14, measured in the container, 97 intact labels / 40 designs):** family prediction hits the true digit
  box on 38.9% of 1364 slots (median offset 0.64 digit pitch); the Digit Reader reads 47.2% right on the predicted box vs
  97.1% on the true box (pooled: 22.7% hit, 33.3% read). Best designs: 896840 64% hit / 66% read, EasyPost 51% / 59%; worst
  0-5%. **Decision: not built** - far below what skipping detection needs; detection stays. A barcode-relative search
  window (prior only) is the most it could give; not planned.

### A12. Variants: lazy and cached per frame/region
- **Evidence:** `Variants.kt:26-66` builds up to 8-9 full-size images per call (deskew with 3 skew estimates and 2 trial
  rotations) even when Number Line Early Stop then skips them; 283-519 variants in the two slowest scans; `LabelZones.find`
  computed twice per frame (`RecoveryPipeline.kt:1173, 1269`).
- **Proposal:** build variants on first use, cache by (frame, region), compute zones once.
- **Gain:** CPU and memory in the slow scans (size needs a counter). **Risk:** none (same images). **Effort:** M.
  **Verify:** Report Card pair identical in answers, faster. **Owner OK:** no.
- **Status (Dec 14):** done: only the asked-for variants are built (LR_NO_LAZY_VARIANTS=1 = old full build); unit test
  `lazyVariantsMatchFullBuild` proves the same pixels; zones were not computed twice (the two calls are on separate paths).

### A13. Lighter checkpoints and a deadline for the audit frame
- **Evidence:** a full `combine()` + rank after every batch (`RecoveryPipeline.kt:828`); the first batch (audit frame)
  has no deadline (`:455-530`).
- **Proposal:** incremental combine; the audit frame gets the same budget as the others.
- **Gain:** bounds tails; small on clean scans. **Risk:** none for the checkpoint; the deadline could cut a slow right
  answer short: give it the full scan budget, not less. **Effort:** M. **Verify:** Report Card pair. **Owner OK:** no.

### A14. Live preview does more before the photo
- **Evidence:** Live Confirm decodes a full-resolution 2560x1920 frame every third tick with ML Kit
  (`CameraScreen.kt:202-240`); live text runs on a third of frames when idle (`:241-262`).
- **Proposal:** (a) decode the guide area first, the whole frame only on a miss; (b) start the text reader on the
  sharpest preview frame while the burst is still being taken, and pass its reads to the scan (same reuse as A4).
- **Gain:** the answer begins before the shutter; size from the next export (Live Confirm share of clean scans).
- **Risk:** none: preview reads are extra evidence, confirmed by the same rules. **Effort:** M. **Verify:** export: share of
  scans answered live, time to answer. **Owner OK:** no.

### A15. Small overheads
- **Evidence:** a new thread pool per scan (`RecoveryPipeline.kt:392`); a new 92,160-float array per line read
  (`PaddleOcr.kt:279-280`); every log line redacted for the live view and an 80 ms ticker (`AppViewModel.kt:538-551`).
- **Proposal:** reuse pools and buffers; build the live log view only while the progress screen shows it.
- **Gain:** tens of ms per clean scan, less garbage collection in long scans. **Risk:** none. **Effort:** S. **Verify:** Speed test. **Owner OK:** no.
- **Status (Dec 14):** looked at, not built: pool reuse changes the scan's stop-and-cancel behaviour (shutdownNow) for a few ms;
  the float buffer is ~0.4 MB per line read, small next to the model run.

### A16. Rule check: scan log written to disk in User Mode
- **Status (Dec 14):** decided by the owner Dec 14: crash/hang logs (incl. the in-progress scan log) kept in every mode, wiped by a successful export.
- **Evidence:** `AppViewModel.kt:548` calls `CrashLog.saveProgress()` about every 2 s in every mode; it writes
  `scan_in_progress.txt` with up to 200,000 characters of the scan log (`CrashLog.kt:67-71`).
- **Proposal:** not a speed item first: confirm it fits "User Mode stores nothing" (is the file deleted at scan end? does it
  hold label text?). If not, write it only in Developer Mode or only the redacted short form.
- **Gain:** rule safety; one disk write per 2 s saved. **Risk:** none. **Effort:** S. **Verify:** code read + file check on the phone.
  **Owner OK:** yes (it is the owner's rule; crash diagnosis in User Mode gets thinner).

### A17. Layout Guess Model still shipped
- **Status (Dec 14):** done: not packed in the APK.
- **Evidence:** `models/manifest.json` has `region_detector` "enabled": true, so `app/build.gradle.kts:80-92` packs the
  377 kB model although the tool is off.
- **Proposal:** check whether the app loads it; if the tool is off, leave it out of the APK and out of model loading.
- **Gain:** 377 kB, one model load. **Risk:** none while the tool is off. **Effort:** S. **Verify:** build + Report Card unchanged. **Owner OK:** no.

### A18. React to heat only with data
- **Evidence:** a run of 8 scans at 5.4-8.7 s mid-export, cause unknown; heat lines exist only since Dec 12; ScanSpeed
  steps down only after a native crash (`ScanSpeed.kt:18`).
- **Proposal:** wait for the next export's "phone start/end" lines; act only if late scans slow with heat (already the plan).
- **Effort:** S (reading). **Owner OK:** no.

---

## 2. PC Runner And CI

### R1. Report Card in one command (top 10 #8)
- **Status (Dec 14):** done as `tools/report_card_run.py` (pre-flight, submit, one waiter, verdicts); first real use tonight on the PC.
- **Evidence:** `pcjob.py:48-59` one commit + push per job; `wait` takes one id and polls every 60 s (`:159`). A card is
  11 submits, per-id waits, CSV collection, `report_card.py`. Session: 136 PC-queue checks, 292 run checks, 115 release checks.
- **Proposal:** `pcjob report-card [--commit SHA]`: one push with all jobs, one wait on all ids, fetch the CSVs, run
  `report_card.py`, print the verdict table.
- **Gain:** about 30-40 assistant turns per card; fewer mistakes. **Risk:** none. **Effort:** S-M. **Verify:** same verdicts as a hand-run card. **Owner OK:** no.

### R2. Pre-flight check at submit (top 10 #8)
- **Status (Dec 14):** done: `pcjob submit` checks the commit is on origin, the photo-test class exists there, any PP-OCRv6
  size it uses is in models/, ups.list/photos.list exist (`--no-preflight` skips). Runner-pin check not added (no version in pings).
- **Evidence:** three avoidable rounds: UPS Report Card x4 skipped (no `ups.list` on the PC), then failed (Helper
  script error), Tiny/Small failed in 6 s (offline model fetch). About 12 failed or skipped jobs.
- **Proposal:** `pcjob submit` checks: test class exists at the commit, model files the test needs are in the repo or box,
  photo list exists for the job kind, runner pin is recent enough for the kind.
- **Gain:** one failed round saved is 15-90 min of waiting. **Risk:** none. **Effort:** S. **Owner OK:** no.

### R3. Stall watchdog (top 10 #8)
- **Status (Dec 14):** done (box/run-job.sh: no new output for 5 min, 10 for UPS, stops the job, marked STALLED; runner update 34fa0b4).
- **Evidence:** exit 124 happened 13-14 times but **12 were stops Claude asked for**; one real stall
  (job 20261214-024839: stuck at 60 of 108 scans, held the box 55 min). `run-job.sh:38-59` has a deadline, no progress check.
- **Proposal:** stop a photo job after 5 min without a new scan line; report partial results as now. Give stops their own
  exit code so they stop looking like timeouts.
- **Gain:** a stall costs 5 min, not 55. **Risk:** none (longest single scan seen on the PC is under 2 min; make it 10 min for UPS jobs).
- **Effort:** S. Ships with the next runner update. **Owner OK:** yes (runner update = owner re-installs).

### R4. Drop closed tools from the standard card; reuse the All On baseline
- **Status (Dec 14):** done: Number Line Early Stop out of DEFAULT; `report_card_run.py` reuses the newest finished All On
  (3 days) when core/mltools/models/gradle are identical and the photo repo has no newer commit (`--fresh-allon` = always run).
- **Evidence:** Number Line Early Stop tally is closed, yet its Off job is in the 11. All On was run on 21 commits (2.4 h);
  a card job with Tiny takes about 270-280 s (was 455-500).
- **Proposal:** standard card = All On + tools still under judgement + Speed; All On reused for a later pair when
  `core/` and `models/` are unchanged since that commit (compare tree hashes, record in the result).
- **Gain:** card about 50 min -> about 40 min; single pairs halve. **Risk:** none when the trees match exactly. **Effort:** S. **Owner OK:** no.

### R5. Off jobs only on scans the tool touched
- **Evidence:** the CSV row has no "tools fired" column (`ReportCardTests.kt:71, 77`); the predicates exist for the live
  window (`LiveViews.kt:26-39`). About 60% of scans are instant barcode reads that no rescue tool can change.
- **Proposal:** log the tools that fired per scan in All On; an Off job re-scans only those scans and copies the rest.
- **Gain:** most Off jobs shrink to a fraction (a rescue tool fires on a handful of the 108 scans).
- **Risk:** to the judging, not the app: a tool that changes a scan without "firing". **Verify:** one full card both ways must
  give the same verdicts before the filter is trusted; time comparisons on the same subset. **Effort:** M. **Owner OK:** no.
- **Status (Dec 15, measured on the Dec 15 card, 65a054):** not built. Clean ZXing Code 128 reads are 59 of 128 scans but only
  77 s of 1615 s (5%); UPS stops + their behind scans 678 s, Data Matrix decodes 305 s, recovered 436 s, quick 120 s - all
  scans a switch can change (Data Matrix Repair off changed 14 Data Matrix decodes). Across 6 Off jobs, 0 clean ZXing rows
  differed from All On, so a safe filter exists but saves ~5%; the owner's "run only what's needed" is done per tool instead
  (`report_card_run.py --tests` required).

### R6. Build only when it can change the APK (top 10 #9)
- **Status (Dec 14):** already in place: build.yml has the path filter (APK, core, models, gradle, exam guard, rootfs/box files).
- **Evidence:** `build.yml:3-6` runs on every push with no path filter; 77 of 121 push builds (64%) touched no app/core/
  models/gradle file (28 docs-only, 15 tools-only, 15 mltools-only, 19 mixed), each publishing a `label-rescue-N` release.
- **Proposal:** path filter on the APK + release jobs (app/, core/, models/, gradle files, the workflow itself); unit tests still
  run when core/ or mltools/ change.
- **Gain:** 77 builds and releases per 8 days gone; release numbers mean "the app changed"; fewer waits.
- **Risk:** none. **Effort:** S. **Owner OK:** yes ("every push builds" is the current expectation).

### R7. Fix the routing numbers
- **Status (Dec 14):** already in place: job-routing.md says 2.5-5 min cold / ~25 s warm.
- **Evidence:** measured PC start: about 2.5-5 min submit-to-test for the first job of a commit, about 25 s for later ones;
  `docs/job-routing.md:13` and CLAUDE.md say 12 min cold. CLAUDE.md says "13 timeouts = PC asleep" (12 were stops).
- **Proposal:** correct both; routing thresholds then favour the PC more often. **Effort:** S. **Owner OK:** no.

### R8. Runner: pack photos and the burst once per batch
- **Evidence:** photos are re-read from the git mirror and re-packed for every job (`Helper.ps1:273-327, 361`); every job
  rebuilds each 14-frame burst in Kotlin (13 full-frame resamples, `PhotoTests.kt:78-104`), deterministic by seed.
- **Proposal:** pack once per batch; cache bursts (or decoded photos) on the box disk for the batch. First measure the
  share of a job spent building bursts (not known).
- **Gain:** 13-19 s per job from packing; burst share unknown. **Risk:** none (identical frames; verify by hash). **Effort:** M.
  **Owner OK:** yes (runner update).
- **Status (Dec 14):** measured in the container: building one 14-frame burst took 4.5 s (1.5 MP photo) to 11.7 s
  (9 MP), half of it a boxed sort for the paper grey. Now a histogram: identical frames (SHA-256 of all 14 frames
  matched on 4 photos), 1.7-4.6 s; then the 13 frames built on all cores (random draws taken first, in the old
  order): 0.5-1.4 s, still identical (8x in all). Per-scan times are unchanged (the clock starts after the burst). Packing once per batch
  waits for a runner update that can be tested on the PC.

### R9. Cancel queued jobs without starting them
- **Status (Dec 14):** already in place: `pcjob stop` on a queued job deletes jobs/<id>.json, so it never starts.
- **Evidence:** 12 stops each cost 66-69 s of box time plus a result commit. **Proposal:** `pcjob stop` on a not-yet-started
  job removes it from the queue. **Effort:** S (runner update). **Owner OK:** bundled with R3.

### R10. Workflows that skip on every push
- **Evidence:** digits-cv and train-models start on every push and skip by commit message: 240 skipped runs in the sample.
- **Proposal:** leave as is (no cost) or switch to `workflow_dispatch` started by the routing script. Low value. **Effort:** S.
- **Status (Dec 14):** left as is (skipped runs cost nothing; dispatch would add a failure point).

---

## 3. Training And Testing

### T1. Benchmark only what was retrained (top 10 #3)
- **Status (Dec 14):** already in place: train_all.sh passes BENCH_ONLY with the taught models.
- **Evidence:** train-models #401, 116 min: synthetic benchmark 77.4 min (68%): baseline 13.8, Digit Reader 12.2, Smudge
  Cleaner Model 22.4, Layout Guess Model 15.0, kept-together 13.6 (`train_all.sh:50`, `Benchmark.kt:172-173, 190`). Neither
  of the last two models is retrained by default, and both tools are off.
- **Proposal:** run the benchmark pass only for models taught in this run; reuse the stored result for untouched weights.
- **Gain:** about 45-50 of 116 min per training. **Risk:** none: untouched weights + fixed cases give the same numbers.
- **Effort:** S. **Verify:** one run both ways, same manifest numbers. **Owner OK:** no.

### T2. Run benchmark cases in parallel
- **Status (Dec 14):** not done: each scan already uses RecoveryPipeline.MAX_WORKERS threads, so CaseParallel gives 1 case at a time on a 4-core GitHub runner (no gain); revisit only if the benchmark moves to the PC.
- **Evidence:** 96 cases in a serial loop (`Benchmark.kt:128-133`); `CaseParallel` already exists.
- **Gain:** the remaining 26 min -> about 8 on 4 cores. **Risk:** none (independent cases). **Effort:** S. **Owner OK:** no.

### T3. Synthetic digits once per run
- **Status (Dec 14):** already in place in digits-cv.yml (synth job + artifact).
- **Evidence:** each of the 5 fold jobs regenerates the Synthetic Digits twice (`digits-cv.yml:57-65`), 4.0-5.3 min each
  (about 23 runner-min); fixed seeds (`Datasets.kt:288-311`); also regenerated in train-models and each PC job.
- **Proposal:** one generation job + artifact (or cache keyed on generator source + real Digit Crop hash); the fonts set
  only when a fonts recipe is in the run. **Gain:** about 5 min wall, 20+ runner-min per CV. **Risk:** none (byte-identical).
  **Effort:** S. **Owner OK:** no.

### T4. Cross-validation: only the challenger under test, fold x run matrix
- **Status (Dec 14):** open: default runs still old1,old2,new1,real1,fonts1,ups1 (inputs.runs narrows it per run); fold matrix in place.
- **Evidence:** default 6 runs x 5 folds = 30 trainings; runs inside a fold are serial on GitHub; fold wall times
  11-36 min (3.6x spread), one run waited 1 h for a runner. NEW, REAL, FONTS and UPS have all lost on today's data.
- **Proposal:** default runs = OLD twice + the one challenger being asked about; matrix by fold x run so wall time is one
  training (about 6 min) not the slowest fold. Re-test old losers only when the data changes materially (say +500 Digit Crops).
- **Gain:** 30 -> 15 trainings; wall 42 min -> about 15. **Risk:** none: each challenger is compared with OLD independently.
- **Effort:** S-M. **Owner OK:** no.

### T5. No training when the recipe decision is "keep OLD" and no Digit Crops changed
- **Status (Dec 14):** already in place in digits-cv.yml decide step.
- **Evidence:** digits-cv starts train-models at the end (`digits-cv.yml:104-105`); the 3 exam-model seeds run after the 3
  shipped seeds (15.8 min serial).
- **Proposal:** skip training when nothing changed; exam-model seeds as a parallel job. **Gain:** up to a whole 116 min run;
  16 min otherwise. **Risk:** none. **Effort:** S. **Owner OK:** no.

### T6. Retire closed one-off tests
- **Status (Dec 14):** DigitTtaTest, FlattenTest, NeighbourBlankTest, UpsDigitVoteTest deleted; On-classes kept (retired tools may earn their way back).
- **Evidence:** DigitTtaTest, FlattenTest, NeighbourBlankTest (tools retired); UpsDigitVoteTest (decided Dec 14); three
  single-photo scan tests (OneScanTest, OnePhotoTest, ReportCardOnePhotoTest); Report Card On-classes for five retired tools
  and PP-OCRv5; about a dozen sheet/survey tests.
- **Proposal:** delete the retired-tool tests (results are in the notes), merge the three single-photo tests, keep the SOP
  tools. **Gain:** less to compile on every PC job (each recompiles mltools), shorter greps. **Risk:** none. **Effort:** S.
  **Owner OK:** yes for deleting retired-tool code (they "can earn their way back" by the Dec 2 rule: keep the On-classes
  of anything the owner still wants re-tested).

### T7. Dead training code and repo weight
- **Status (Dec 14):** done: `models/ppocr6/small` removed (ReportCardPpocrV6SmallTest still works, it downloads the hash-checked
  files into build/); scan-line call fenced. Off-model test vectors kept: ModelsTest checks them (0.9 MB).
- **Evidence:** scan-line code still called with `SCAN_COPIES = 0` (`train_digits.py:196-197`); `models/ppocr6/small` 30 MB
  (lost to Tiny) and `models/ppocr6/tiny` ONNX 6 MB in every clone; testvec files for off models (0.9 MB).
- **Proposal:** remove the Small files and off-model test vectors; fence the scan-line call. **Gain:** faster clones on CI and
  the PC box. **Risk:** none. **Effort:** S. **Owner OK:** no.

### T8. Speed test after every reader change
- **Evidence:** no stage-level Speed test exists after Tiny; the last one says text reading is 78%, which is now wrong.
- **Proposal:** run ReportCardSpeedTest now (8.5 min PC job) and after each A-item; it is the stage profile the A-items are
  judged by until a new export arrives. **Effort:** S. **Owner OK:** no.
- **Status (Dec 15):** done: a Speed job runs with every card that changes a reader or a speed switch (card 1215: 8399ee).

### T9. Notes that are wrong about the tooling
- **Status (Dec 14):** done with the lean CLAUDE.md (S1): no `--can-stop` claim left; the intake SOP no longer asks for the 20-label test.
- **Evidence:** `--can-stop` is already wired on the PC (`run-job.sh:89-90`); CLAUDE.md says it waits for the next runner
  update. The 20-label test is "obsolete" but SOP step 7 still asks for it. **Proposal:** correct in the lean CLAUDE.md (S1).

---

## 4. SOP And CLAUDE.md

### S1. Lean CLAUDE.md (top 10 #2)
- **Status (Dec 14):** done: CLAUDE.md 32.5 -> 12 kB; SOP -> docs/intake-sop.md, tests/training -> docs/training-and-tests.md, routing -> docs/job-routing.md, old Known state -> docs/project-notes.md. A fresh agent's 25-question check found 6 rules only in docs; all put back as one-liners.
- **Evidence:** 43,566 bytes, about 10.9k tokens, loaded on every turn: about 74M token-reads over the last 6,766 turns.
  "Known state / pending" is 18.9 kB (43%), mostly dated result logs. Contradictions: Edge Case Pass both "to do" and "done";
  PC runner both "INSTALLED" and "owner installs it after"; recipe test "next CV" vs shipped; damaged exam 106 vs 114 digits;
  "judge on the next Report Card" items already judged; plan order lists five finished items.
- **Proposal:** CLAUDE.md about 12 kB: preamble, standing rules, GitHub access, keep-or-drop rule, routing in 3 lines, a
  10-line SOP index, current state (what is on/off, shipped model + numbers, runner pin, measured job times, plan order,
  the Next Export Checklist). Move: SOP steps + Blind Eye Test detail -> `docs/intake-sop.md` (read at intake);
  tests + model methodology + training notes -> `docs/training-and-tests.md` (read before training or a Report Card);
  routing detail -> `docs/job-routing.md`; history -> `docs/project-notes.md`. Each moved block leaves one line saying when to read it.
- **Gain:** -31 kB = -7.9k tokens per turn; about 20% more working room before compaction; one source of truth.
- **Risk:** a rule missed because its file was not read. Guard: every standing rule stays; only procedures and history move.
- **Effort:** M. **Verify:** a fresh agent given only the new CLAUDE.md answers 20 rule questions drawn from the old one.
  **Owner OK:** yes (it is the owner's rulebook; show the diff of what moved).

### S2. One Next Export Checklist
- **Status (Dec 14):** done: one block in CLAUDE.md Known state; tools/intake.py prints NEXT EXPORT CHECKLIST (stage shares, phase 1 reader times, scan time median, Digit Crop count, heat lines, ups_crops/).
- **Evidence:** nine "check in the next export" notes are scattered through Known state: Digit Cropper Score; phone stage
  times with Tiny; heat vs late scans; Digit Crop count under half; Early Website Check time and wrong takes; sticker answers
  and wrong live 1Z; 0139-like labels; `ups_crops/` present; Data Matrix Repair stage times.
- **Proposal:** one block; `tools/intake.py` prints it with the numbers it can compute itself (stage shares, clean median,
  Digit Crop counts, heat lines). **Gain:** nothing missed; 1.5 kB. **Effort:** S. **Owner OK:** no.

### S3. Script the archive step
- **Status (Dec 14):** done: `intake.py --archive <private repo>`; checked against the hand-made 20261211-0834 archive: same files and photos.list lines (one blank the owner had proven by hand).
- **Evidence:** SOP step 2 is all manual: copying the export, report photos, `photos.list` lines, Data Matrix Crop names,
  sticker samples, two commits to the private repo. `intake.py` only prints the lines.
- **Proposal:** `intake.py --archive <private repo>` does the copies and list lines, prints what it did, leaves the commit to Claude.
- **Gain:** about 15-25 turns per intake; fewer slips (the wrong-number risk is in hand-copied lines). **Risk:** none: numbers still come only
  from each scan's own REAL NUMBER. **Effort:** M. **Owner OK:** no.

### S4. Script the rest of the intake bookkeeping
- **Status (Dec 14):** partly: `wait_release.sh` already verifies the signature and prints the link; `--accept` waits for the next Digit Crop review.
- **Proposal:** `crop_sheets.py --accept` appends accepted Digit Crops to `labels.csv` (or the exam folder); a PostageCues
  count helper; `wait_release.sh` already verifies the signature: have it print the copy-ready link block and call it from one waiter.
- **Effort:** S each. **Owner OK:** no.

### S5. Low-yield steps
- **Status (Dec 14):** done: step 6 marked SKIP in docs/intake-sop.md; step 10's fresh agent every third intake or when long.
- **Evidence:** step 6 is paused and has reported "nothing to do" each time; the only step tables in the transcripts show
  steps 1-3, 5, 6 with nothing to do when no export came. Step 10's fresh-agent review after every intake repeats the same advice.
- **Proposal:** drop step 6 from the checklist until the layout tool exists; step 10's fresh agent only every third intake or
  when an intake ran long; the token audit stays weekly. No change to the Digit Crop review. **Effort:** S. **Owner OK:** yes.

### S6. Stale docs
- **Status (Dec 14):** done: Friday to-dos closed in pc-runner-sop.md; Dec 6 snapshot marked history only.
- **Evidence:** `docs/pc-runner-sop.md:81-88` still has a "Friday to-do"; `docs/project-notes.md:6-143` is a Dec 6 snapshot
  whose pending items are mostly superseded. **Proposal:** mark the snapshot as history; delete finished to-dos. **Effort:** S.

---

## 5. To-Do List, Re-Ranked

| Rank | Item | Why here |
|---|---|---|
| 1 | Speed work: A1-A7 (rescue tail, text reading, answer-first) | measured 93% of phone stage time sits in three stages |
| 2 | Phone Speed Check + a fresh export (A8) | no phone number exists for anything shipped since Dec 11 |
| 3 | Digit Position Map measurement (A11) | DONE Dec 14: not good enough (47% vs 97%); skip-detection not built |
| 4 | Grow the damaged exam to 300+ digits | it is saturated (112-114 of 114): model decisions lack a hard test |
| 5 | int8 / detector resolution (A9, A10) | after A8 |
| 6 | Collect 30-50 UPS stickers, then judge | waits on the owner's collecting |
| 7 | Layout tool / region samples | A11 said no (Dec 14); only for perspective work |
| 8 | Kiosk; live scan visuals | later (unchanged) |

Drop or close: "To do: Edge Case Pass" (done); recipe test note (decided); "Next: UPS-truth photo set" (done); plan-order
entries for Data Matrix Repair speed, Digit Cropper fixes, newer PaddleOCR, Barcode Repair Model, UPS Digit Reader (all done or
decided); R2 `pcjob --where auto` (replace with R1 + corrected routing numbers); Label Corner Finder wiring (two Report Card
ties: stop work on it, keep the code off); Curved Edge Fit, Bar Straightener, UPS Barcode Repair (re-test only on new damage
kinds: one line each in the notes, not on the to-do list).

---

## 6. Tokens

### K1. Stop the compaction thrash (top 10 #1)
- **Evidence:** 315 compactions in the current transcript (82 on Dec 11, 181 on Dec 12), median 7 turns apart, 82 gaps of
  3 turns or fewer. The window was 150k and the context right after a compaction is about 109k (tool definitions about 70k,
  CLAUDE.md 11k, two re-attached skills 10k, skill list 9k, system prompt 5k): only 30-40k of working room. Each compaction
  re-writes the cache and drops files that are then re-read (one test file was read 12 times in a day).
- **Proposal:** auto-compact window about 300k for everyday work (the owner set 400k for this audit); shrink the fixed part:
  S1 (-8k), do Artifact work in a helper so its skills are not re-attached (-10k), disconnect tool sets this project never uses.
- **Gain:** estimate: compactions every 40-60 turns instead of 7; about 30% lower cost per turn on busy days, and no re-reads.
- **Risk:** none for the app. A larger window raises the cached re-read per turn; the estimate already nets that out.
- **Effort:** S. **Verify:** K4's audit after two days. **Owner OK:** yes (their setting and their tool list).

### K2. One waiter instead of status checks
- **Evidence:** 694 of 5,191 shell calls (13%) were status checks: run lists 292, PC queue 136, releases 115, waits 78, git 73.
- **Proposal:** one background waiter per build/job (`wait_release.sh`, `pcjob wait`, R1); nothing else until it reports.
- **Gain:** about 500 turns, 75-100M token-reads at current context sizes. **Effort:** S (habit + R1). **Owner OK:** no.
- **Status (Dec 14):** in use: `wait_release.sh` (now with download retries) and `pcjob wait`, one background waiter each.

### K3. Stop-hook turns
- **Evidence:** 212 turns were forced by the "uncommitted or untracked files" stop check (122 on Dec 6); it also pulls against
  "on hold, don't push".
- **Proposal:** keep work files in the scratchpad until they are ready; commit finished work before replying. If it still bites
  during holds, ask the owner whether the check can exempt held work. **Effort:** S. **Owner OK:** only for changing the hook.
- **Status (Dec 14):** habit in use (work files in the scratchpad; commit before replying); hook unchanged.

### K4. Token audit that sees the real drivers
- **Status (Dec 14):** done: `token_audit.py` adds compactions (count, before/after tokens, turns between), hook-forced turns,
  status-check calls, main-context images. This session: 340 compactions, ~143k -> 21k, 22 turns apart on average.
- **Evidence:** `tools/token_audit.py` (60 lines) reports totals and big results; it did not show the thrash for three days.
- **Proposal:** add compaction count, turns between compactions, context after compaction, hook-forced turns, status-check
  calls, images in the main context. **Effort:** S. **Owner OK:** no.

### K5. Habits that are working (keep)
- Images through helpers: 828 images opened by helpers; main context 40 (Dec 11) -> 1-4 a day now.
- Filtered shell output: only 4 results over 20k characters in the whole transcript.
- Helpers cost 2.4% of all tokens.

### K6. Read big files by range, once
- **Evidence:** the largest results are whole-file reads (runner installer 29k characters, a 25k `sed` dump, CLAUDE.md 20k).
- **Proposal:** `grep -n` then a range under 150 lines; never re-read CLAUDE.md (it is already in context); long code reviews go
  to a helper that returns line numbers. **Effort:** S.
- **Status (Dec 14):** habit in use (CLAUDE.md "Context habits").

---

## Quick Wins (< 1 h each)

1. ~~Fix `DigitMapTest.kt:112-115` and re-run (A11).~~ Done Dec 14 (container): not built.
2. Run ReportCardSpeedTest now for the post-Tiny stage profile (T8). (PC: tonight's card includes Speed.)
3. ~~Benchmark only retrained models (T1).~~ Already in place.
4. ~~Keep the Quick Read reads (A4).~~ Done (Text-Read Cache).
5. ~~Correct the wrong facts in CLAUDE.md: timeouts were stops, PC cold start 2.5-5 min, `--can-stop` wired, Edge Case Pass done (R7, T9).~~ Done (lean CLAUDE.md).
6. ~~Drop Number Line Early Stop from the standard Report Card (R4).~~ Done Dec 14 (+ All On reuse).
7. ~~One Next Export Checklist block (S2).~~ Done.
8. ~~Remove `models/ppocr6/small` and off-model test vectors (T7).~~ Done Dec 14 (test vectors kept: ModelsTest uses them).
9. ~~Extend `token_audit.py` (K4).~~ Done Dec 14.
10. ~~Check `scan_in_progress.txt` against "User Mode stores nothing" (A16).~~ Owner decided Dec 14.

## Needs The Owner's Decision

1. Auto-compact window about 300k and which unused tool sets to disconnect (K1).
2. The lean CLAUDE.md layout (S1) and trimming SOP steps 6 and 10 (S5).
3. Build only on app/core/models changes (R6): fewer releases, numbers skip less.
4. Phone Speed Check button in Developer Mode + an export soon, so every speed idea has a phone number (A8).
5. `scan_in_progress.txt` in User Mode: keep, redact, or Developer Mode only (A16).
6. Next runner update bundle: stall watchdog, own exit code for stops, queue cancel, pack once (R3, R8, R9): one re-install.
7. Delete tests and Report Card classes of retired tools, or keep them for re-tests (T6).
8. Stop work on the Label Corner Finder after two ties (to-do list).

## Considered And Rejected

- **Batching Digit Reader inferences:** the Digit Reader is 0.2% of phone stage time; nothing to win.
- **A smaller Digit Reader, or distilling it:** same reason; and it is the model the accuracy rests on.
- **Lower burst count or resolution across the board:** Adaptive Burst already reads the sharpest 4 first; fewer frames is an
  accuracy risk with no measured need.
- **Dropping the slow decoders (zxing-cpp, ZXing) from the clean path:** they give 10 of 36 clean reads; re-order only (A7).
- **Switching Data Matrix Repair or the Damaged Barcode Solver off for speed:** each holds a label on the exam (0032, 0031).
- **Smaller cross-validation (3 folds) or a smaller photo exam:** weakens the proof the keep-or-drop rule needs.
- **Report Card with one seed:** seed-to-seed difference is the tie rule's yardstick.
- **Running Report Cards on GitHub for speed:** photos never go on GitHub.
- **Whole-line digit model, "digit with neighbours" model, OCR-comparison toggle, scan-line copies, DigitTta, neighbour
  blanking:** no new reason found; not re-proposed.
- **A cloud text reader or server-side rescue:** the app stays offline.
- **NNAPI by default:** deprecated on new Android versions and uneven across phones; only as a row in the Phone Speed Check.
- **A GPU for training:** trainings are about 6 min each on CPU; the waiting is in the benchmark and the serial layout (T1-T4).
- **Splitting a Report Card across two PC boxes:** fixed overhead is only 3-5% and the rule says one box for comparable times; R4/R5 cut more.
- **Skipping the Digit Crop eye review or sampling it harder:** the owner's rule (no accuracy loss in training data).

## Dec 18 CPU Audit (owner: "more cores, more in parallel, faster; then test that accuracy and speed hold")

Method: a Java profile (JFR) of a full damaged scan, three read-only helper audits (scan code, test harness + runner,
training), then each change proven with the **Same Answer Check** (`SameAnswerTest`: 13 scans without the time limit,
every fused digit distribution compared to the last bit) and a Report Card pair on the PC.

### Done (all answers identical; builds 549 / 550)
| Change | Where it helps | Measured |
|---|---|---|
| Text models: one thread per call, no spinning pool per model (`OrtOptions`, LR_ORT_THREADS) | PC jobs, container | container CPU -27%, wall -13% |
| Hot loops: `Code128Partial.localDark` (sliding queues), `scoreSlot` (no boxed lists, no hidden check without a dead line, best 12 without a sort, edge widths once), `DataMatrixRescue.sample`, `OcrInterpreter` (a character's digit answers once), `Filters.gaussianBlur` | phone + PC | container CPU a further -16% |
| Digit Locator answer cache 40 -> 320 (7 scans side by side overflowed it) | PC jobs | in the totals |
| Digit Reader On Every Core (LR_NO_DIGIT_CORES=1 off; card test OffDigitReaderEveryCore) | phone (the step ran on one core) | PC: no difference (187 vs 190 s); container wall -4%; phone decides |
| `CaseParallel`: the next scan no longer waits behind the oldest unfinished one | PC jobs | in the job totals |
| Benchmark: cases side by side (LR_BENCH_THREADS) | training | 32 cases: 616 -> 296 s on 4 cores, same results |
| Photo-Exam Digit Reader Model trains beside the shipped one (LR_TRAIN_SERIAL=1 = old) | training | Baby Training 20261218-140057-64e174 passed every stage (211 s) |

Totals: Same Answer Check (container, 4 cores) wall 270 -> 181 s (-33%), CPU 870 -> 531 s (-39%). PC Report Card job
(All On, 158 scans, 7 at a time): scans 338 s (107c11e) -> 258 s (3113ba8) -> 187 s (845c56b) = -45%; 149 right each
time, no confident-wrong, rank 0.947. Per-scan seconds on a card are measured under load: with the workers kept busy
they read 4.3 s (was 4.6), so compare cards from 845c56b on only with each other.

### Where a damaged scan's CPU goes now (profile after the changes)
Bar measuring (`Code128Partial.measure`) ~22%, Data Matrix Repair ~15%, combining step ~15% (Digit Locator + Digit Reader
half of it), image variants ~13% (scaling, sharpen, small rotations), the test harness's burst maker ~12% (PC only),
text reading outside the models ~6%.

### Not done (next, in this order)
1. **Phone: threads.** Pools are made per call and nest (4 photo workers x 4-thread side / tile / Data Matrix pools =
   up to ~16 runnable threads on 4 big cores); TFLite CPU runners use 4 threads each beside 4 photo workers. One shared
   bounded pool + one interpreter thread per worker. Needs phone timings (next export) to judge; behind a switch.
2. **Phone: the combining step repeats itself** (the live view's combine right before a checkpoint's, the final combine
   after the last checkpoint, ranking run again on the same result). Cache by evidence count. Desktop can't show the gain
   (0.1 s there, seconds on the phone): read the "re-alignment" timers of the next export first.
3. **PC: burst maker** = 12% of a job's CPU, the same bursts in every job of a card -> keep them between a card's jobs
   (box cache), or run a whole card in one warm JVM ("card as one job": also saves ~30 s start-up per job).
4. **Training:** the 3 seeds of each model one after another (parallel seeds would cut ~15 min more; changes which seed
   wins only at float level, keep-or-drop decides), practice data rebuilt for every job (box cache), Keras per-batch
   live-view hook.
5. Small: Training Pass waits by 50 ms sleeps (AppViewModel), `System.getenv` inside the combining loops, JIT debug log
   on every test run.

### Second round (owner, Dec 18: "take advantage of the new CPU headroom"; build 551)
- **More labels at once on the PC: no gain.** `mltools/threads-per-case.txt` (optional, 16+ cores: cores counted per
  label; heap may then take half the memory) tried at 3 and 2: 7 at once 187 s, 10 at once 189 s, 15 at once 197 s of
  scanning, same answers (jobs 20261218-151614-e7e920, -152325-085472). Summed scan seconds grew in step (1,160 ->
  1,668 s): the PC's 30 threads are full at 7 labels x 4 threads. Memory is not the limit (VM 37.2 GB = 60% of the PC's
  64 GB; lowest free 21.8 / 16.4 / 11.6 GB). File removed = 7 at once stays; the knob stays for a bigger machine.
  **Fewer at once (owner asked, Dec 19; jobs 20261219-0039xx, same code and scans, same answers):** 7 / 6 / 5 / 4 / 3 / 2 / 1 at
  once = 192 / 193 / 203 / 214 / 240 / 318 / 555 s of scanning. A single scan gets faster with fewer beside it (mean 12.8 s at 7 down to
  5.4 s alone), but the whole job gets slower: 7 at once stays the fastest (7 and 6 tie). The knob now accepts 1..32.
- **Burst cache / card as one job: not built.** Each job runs in its own fresh sandbox (nothing may be kept between
  jobs), so bursts can only be shared inside one job; a one-job card needs a list of tests (the runner's signed job
  takes one test name: Windows-side change + reinstall) and the second test would run on a warmed-up JVM (unfair
  times). Design that would be fair: All On and the changed test in two JVMs at the same time inside one job (half
  the workers each; live views need one writer). Saves ~50 s of start-up per card job; not worth it yet.
- **Final-model seeds side by side (training/cv_digits.py `final`):** on 8+ cores each of the 3 seeds trains in its own
  process at once and hands back its weights + damaged-exam reads; the judging (best on the damaged exam, ties by
  made-up quiz loss, gate) is unchanged and in seed order. LR_TRAIN_SERIAL=1 = old; LR_TRAIN_SIDE=1 forces it on a
  small machine (container test: 3 seeds, model written). First Baby Training (on 4338025) failed: TensorFlow
  thread setting came after TensorFlow had started (fixed: set first).
- **Five Looks Per Digit (ON, owner Dec 18; LR_NO_DIGIT_LOOKS=1 off; card test OffFiveLooksPerDigit):** the Digit Reader
  averages the digit as cut and 1 px up / down / left / right. Held-out Digit Crops (`DigitLooksTest`, LOOKS=1):
  damaged exam 230 = 230 of 233 right, sure-wrong 2 -> 1, mean log p(true) -0.064 -> -0.047; photo-exam packages
  1,120 -> 1,121 of 1,130, sure-wrong 4 -> 0, -0.027 -> -0.018 (9 looks: no better). Report Card (4338025,
  jobs 20261218-153055-14a05b / -153100-d05107): 149 = 149 right, fixed 0, broke 0, no confident-wrong, rank 0.947 both,
  +3% time on the PC (pure-Kotlin model 2 ms a look; phone 0.2 ms). Sureness moved a little the right way: wrong
  0069 39 -> 32%, wrong 0068 behind a UPS stop 59 -> 57%, right 0205 93/96 -> 97/98%, 0189 86 -> 88% (right 0031 68 -> 66%).
- **Three Close Lines (LR_CLOSE_LINES=3; card test OnThreeCloseLines): LOSES.** Same answers, +32% time. Stays 2.

