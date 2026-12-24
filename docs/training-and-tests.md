# Tests, training and model methodology (moved from CLAUDE.md, Dec 14; read before training or a Report Card)

## Tests
- `./gradlew :core:test` (fast, must pass before pushing core changes).
- **Owner's decision (Dec 2, recorded Dec 6): the 20-label test is obsolete now that the PC runner works.**
  Main accuracy check = full User Mode scans of ALL the owner's real full photos (private repo, proven
  numbers; runner `bench`/photo jobs, ~7 at a time). Run only what is needed (owner, Dec 15): All On + the switches whose code path changed; a full
  training only by the Training chain below; `--full` cards after a broad scan change.
  Held-out photo exam (Dec 6): packages with crc32("exam:"+tracking)%100 < 28 (training/exam_split.py,
  mltools ExamSplit; ~30% of packages). Photo tests score only exam photos (PHOTO_SET=exam|train|all) with
  `digit_classifier_exam.lrw`. **One model (owner, Dec 19): the Digit Reader that ships never trains on the photo-exam packages
  and is the model the tests score** (cv_digits.py / train_digits.py leave `exam_split.is_exam` packages out of the final fit and of
  every recipe-decision fold, and write the same model as digit_classifier.tflite / .lrw and digit_classifier_exam.lrw;
  `training/model_split_check.py`, run by train_all.sh and prepush, proves the two files are identical once
  models/TRAINING.json says `exam_packages_excluded`). Until the first training under this rule ships, the Dec 18 pair stays:
  that shipped model trained on the exam packages' Digit Crops and its twin (the exam file) did not; measured Dec 19 on Digit
  Crops neither had seen: damaged exam 316 vs 314 of 323, made-up digits 5,919 vs 5,897 of 6,000. The damaged exam
  (training/real_damaged_test) is never trained on by any model (exam guard).
  The 20-label test stays only as a quick smoke test. Timing: a fixed ~12-photo set chosen by scan path
  (median of 3, old vs new commit in the same job; phone stage times from exports are the real measure).
- 20-label phone-like test (smoke test only): `./gradlew :mltools:test --rerun --tests '*PhoneLikeTest*'`, result last line of
  `mltools/build/phone-like.txt` (Dec 5: 19/20, geometric mean 78%; 2 more hard cases). Real damaged crops in
  `mltools/src/test/resources/real/cases.txt`. Doesn't cover postage signs or full-res timing.
- Tool suite `ToolBenchTest` (per tool; env BENCH=digits|crops|words|datamatrix|barcode|modes,
  BENCH_PHOTOS=list of "path|truth" full photos kept in the scratchpad, BENCH_N scale,
  BENCH_REAL_EVERY). Run tools one at a time (separate gradle invocations, never two gradle runs at
  once). `modes` takes hours at full size; use BENCH_N=0.3 BENCH_REAL_EVERY=6 for a quick check.
- **Scan Order Lab** (Dec 17, for tool-order work; training photos so the exam stays unseen): `ORDER_LAB=1 PHOTO_SET=train
  PHOTOS=<photos.list> LR_OUT=<scratch> LAB_TAG=<name> [LR_NO_PLAN=1] ./gradlew :mltools:test --rerun --tests '*ScanOrderLabTest*'`
  scans every photo one at a time in User Mode and keeps each scan's timed log (local only: logs can show label text).
  `python3 -I tools/scan_order.py <scratch> <tag> [--compare <other tag>]` lists what ended each scan, when, the seconds
  it kept working after its proof was on the table, and (with --compare) the time difference per ending and any answer
  that changed. Container seconds are slower than the PC and split differently from the phone (text reading is the slow
  part here, Data Matrix Repair on the phone): use it to compare orders, the Report Card to judge.
- **Same Answer Check (Dec 18): any change meant to be speed-only** runs `SameAnswerTest` before and after
  (`SAME_PHOTOS=<file of path|true number> SAME_ROOT=<private repo> ./gradlew -q :mltools:test --tests '*SameAnswerTest*'`,
  scans without the time limit; build/same-answer.txt must be byte-identical, build/same-answer-times.txt = wall + CPU
  per scan), then a Report Card pair (old commit vs new, `report_card_run.py --commit <40 hex> --tests AllOn --fresh-allon`).
  Card times: compare "s in all" between jobs of the same harness; per-scan seconds depend on how busy the workers are.
- **Repeat Failures (owner, Dec 18): after EVERY test result comes back** (Report Card, UPS card, damaged exam, any photo
  test), update the Repeat Failures mode of the review page https://claude.ai/artifact/6WqoGuY6xvu7Y7hSzZ5zqh (top-left
  dropdown). Repeat offender = a label whose final answer was wrong in (nearly) every scan of it across all results so far
  (>= 90% of its scans, at least 3 results). Add new ones (first photo of the scan from the private repo as `fail/<id>.jpg`,
  published with the page only, never committed; true number, wrong counts, top answer, known cause), refresh the counts
  and causes of listed ones, and move one that now passes to "fixed" in its description (owner's note stays). Notes are
  db `notes/<id>`: read them with each update and answer them in the chat. **A repeat offender holds nothing up:** no
  test, training, push or SOP step waits on it; the page is only for the owner to comment on at any time.
- Text-reader model files for desktop tests: `python3 training/fetch_test_models.py` (build/ppocr).

## How models are trained and judged (Dec 2026 methodology review with a fresh agent)
- Normal route: the PC, by the Training chain below (recipe old, 12 epochs). GitHub route (PC unreachable, or a recipe question):
  `[train models]` in a commit runs `digits-cv.yml`: 5-fold cross-validation of digit-training recipes on
  all real crops (whole labels, shippers spread over folds), OLD twice (seed noise) + NEW (real crops at
  30% of the training weight, light augmentation, early stopping on real crops). `cv_decide.py` compares
  out-of-fold: McNemar + label-grouped bootstrap 90% range + log-loss. NEW wins only if the range's lower
  edge is above -0.5 points, the gain beats seed noise, and log-loss isn't worse; a tie keeps OLD. No
  hard cut-offs. It then starts `train-models.yml` with the recipe: the shipped digit model is that
  recipe trained on ALL real crops (no permanent hold-out) for the median best epoch.
- The synthetic benchmark only guards against breakage for the digit model (REAL_GATED: on unless it
  breaks > 5 cases net). `[train models only]` runs train-models directly (old single-split gate).
- Restore is frozen (TRAIN_RESTORE=1 to train). Region detector: re-decide on real photos (private).
- Rejected candidates and every fold model are kept as CI artifacts (build/candidates, digits-cv-fold-*).
- The damaged exam (training/real_damaged_test) counts in the recipe decision (Dec 6: NEW may not be worse beyond the
  exam's seed noise; a real-crop tie goes to NEW only if it reads clearly more of it). Dec 12 (owner agreed): after the
  17 retirements it is saturated (all 8 past models 112-114/114), so it is a
  no-worse guard only (owner, Dec 19: stays so now that it is back over 300 digits, 323: the gate is "never fewer damaged digits than the
  current model" plus the Report Card); decisions rest on the photo exam and CV. Grow it from exports: genuinely damaged, well-cut
  labels go to the exam instead of training (owner: new damaged digits/labels go to the test). `cv_decide.py --can-stop` (exit 10) ends the PC run early after 3+ Quiz Rounds when
  NEW can't win (wired into run-job.sh).
- Model Training picks models: TEACH=digits,regions,restore (default digits); TEACH_REGIONS_REAL=<folder> teaches
  the Layout Guess Model on real photos (replaces train-regions-real; PC wiring with the next runner update).

## Training chain (the one order; owner's rules of Dec 17-19 in one place)

1. Every new Digit Crop / Character Crop is on the review page; the owner says "done".
2. Marks: ArtifactData list `marks` (out_dir) -> `tools/review_done.py`. Reds: `tools/hand_crop.py` -> page -> owner again.
3. Green hand recrops: `tools/add_replacements.py`, then `tools/review_done.py` again. It must print TRAINING MAY START (nothing Unconfirmed,
   Review Guard passes). Nothing that is green on the page may be missing from its folder before the page is cleared later.
4. Commit + push the training data (`tools/prepush.sh`).
5. Baby Training on the PC: `pcjob.py submit --kind train --recipe old --scale 0.05 --epochs 1`, wait for EXIT 0. Its models are never committed.
   A failure: fix the script, push, Baby Training again.
6. Full training: `pcjob.py submit --kind train --recipe old --epochs 12` (a new recipe only after a `digits-cv` job says it wins); one waiter.
7. Models back: only from a job that ended EXIT 0; take them through `pcjob.py wait` (signed result, file hashes), compare the damaged exam and the
   benchmark in the job's result with the shipped models, copy the model files into `models/`, commit, push (starts the build).
8. Build: signature, direct link in a code block, push notification.
9. Keep-or-drop Report Card, new models against the last card; report fixed / broke / time. Repeat Failures refresh.
10. `tools/review_clear.py` with fresh marks; republish the page.
A failed or hung training job: read the result's traceback / stall-diag.txt, fix, back to step 5.

## Digit Locator training (Dec 22; `pcjob.py submit --kind train --recipe none --teach locator`, needs the runner update of Dec 22)
One PC job (training/train_all.sh, TEACH locator), no Digit Crops involved (the Review Guard still runs first):
1. Made-up strips (`:mltools:datasets -Pwhich=locator`).
2. Layout Tool on every archived photo with the SHIPPED Digit Locator = the "before" score, and its cache of true boxes. Hand truth
   (training/layout_hand_truth.txt) replaces computed boxes; on the PC the photos are named by card id, so the hand truth finds its
   photo by content (training/layout_hand_truth_sha.txt; **run `python3 -I tools/hand_truth_sha.py` after every change to the hand
   truth or bad-truth file**, `--check` proves it is current).
3. Real strips (`:mltools:locatorReal`, LocatorReal.kt): intact labels + damaged labels whose every box is hand truth, **training
   packages only** (ExamSplit, final-exam packages included in "exam").
4. `training/train_locator.py` (12 epochs), **three times with fixed seeds 1 2 3** (Dec 24: two runs of the same code differed by 14 exam
   digits, more than the hand boxes add). Each seed gets its own Layout Tool pass (true boxes frozen from the "before" run); the
   candidate = the seed best on TRAINING packages (`training/locator_gate.py --pick`, hit minus off). A Baby trains seed 1 only.
5. The candidate's Layout Tool pass = "after"; `training/locator_gate.py`: the "exam packages (unseen)" line must hit at least
   as many digits with no more "off" boxes, else the job fails and returns no model. The comparison is in the result text
   (locator-score).
6. Models back like any training (`pcjob.py wait`, EXIT 0 only) -> models/digit_locator.lrw + .tflite -> build -> keep-or-drop
   Report Card (AllOn against the last card) + `tools/cropper_cases.py` before / after -> report fixed / broke / time. (Its grades: RIGHT / CUT BAD (box right, cut picture wrong against the owner-approved hand recrop) / OFF / MISSING; open every `look` case by eye.)
The three seeds are trained first, then checked side by side in one gradle call (`-PtestForks=3 --tests '*.LayoutToolSeed*Test'`);
each seed's model sha256 is in seeds.txt / locator-score.txt and its score sheet comes back as locator_seed<N>_layout.testvec.json
(three equal sha256 = the seed did nothing: fix before believing any verdict). Real strips never come from photo-exam, final-exam
or damaged-exam labels (LocatorReal.kt, `ExamSplit.isDamagedExam`; Dec 24: five damaged-exam labels with hand truth had been
used while tools/cropper_cases.py graded them as unseen).
A gate pass is not enough: the candidate must also do its own job better (training packages + damaged labels in locator-score);
no gain = NOT KEPT, no card (Dec 24). The job takes about two and a half hours (the Layout Tool passes work one photo at a time).
Baby first: same command with `--scale 0.05 --epochs 1`. **How a hand recrop teaches it:** a label's whole number line must be in
training/layout_hand_truth.txt (tools/hand_truth_sheets.py: helper passes + Claude's eye), single positions of
training/hand_boxes.csv alone teach nothing (the other digits of the strip would count as "no digit").

## Training on real data
- Digit model: real crops + synthetic digits minus near-destroyed ones (train_digits.py). Scan-line
  copies of real crops exist (`scan_lines`, SCAN_COPIES) but are off: two retrains with them read fewer
  real damaged digits (92.4% thick, 87.0% tuned, vs 94.6%). Retry only with camera-like blurred lines.
- Digit-area finder: `RealRegionsTest` auto-labels the private photos (barcode where ZXing decoded the
  true number, number line by the true digits, service banner, ZIP lines) into
  `labelrescue-photos/regions/regions_real.lrd`; `train_regions.py --real <that folder>` trains on it
  and keeps the new model only if it isn't worse on held-out real photos. The public CI can't see the
  private photos, so this runs where they are (this session, or the PC runner). Not rebuilt any more (owner, Dec 19: region samples
  were for the Region Finder, which is off and replaced by Label Corner Finder + Digit Locator; collect again only if it gets a future).

## Test setup per tool / model (test audit, owner, Dec 19; the permanent record: change a setup here first, then in code)
What a fair test needs here: (a) scored only on packages the tool / model / table never saw (held-out exam packages, `ExamSplit`; the
damaged exam), (b) the switch really flips only that tool (check the card's log line / a Baby run), (c) the metric is the tool's own job
where one exists, the end answer otherwise, (d) nothing dropped silently from the count, (e) a difference is real only beyond the
seed-to-seed difference. Known limits are written down instead of hidden.

| Tool / model | Judge (the one test that decides) | Data | Metric | Setup rules and known limits |
|---|---|---|---|---|
| Whole scan, every on / off switch | Report Card (`tools/report_card_run.py`, PC) | held-out exam photos (88 photos, 76 packages), 2 burst seeds, exam Digit Reader file, User Mode, 60 s budget | right answers, new confident-wrong, rank score, time | The switch is set AFTER the Digit Reader / Digit Locator load (Dec 19 fix). Only ~15 photos are damaged enough to show a recovery tool's effect (88 of 176 scans are clean barcode reads): a tie there is weak evidence. The two seeds share the photo (frame 0 identical): the seed difference understates real variation. Time is one run; differences within 5% are a tie. Photos are a development set by now (switches were built on its failures): the numbers are optimistic for new labels. |
| Digit Reader | (1) recipe: `digits-cv` (5 folds by label, out of fold); (2) gate: damaged exam no worse than the shipped model; (3) keep-or-drop: Report Card | training Digit Crops of non-exam packages; damaged exam (323 digits, never trained); exam photos | digits right; then the card | One model: test packages never train (Dec 19). The kept seed of the 3 is the one with the lowest made-up-digit validation loss (training side; Dec 19: before, the damaged exam picked the seed, so reported scores up to the Dec 18 model are best-of-3 and the first trainings under the new rule face that higher bar at the strict gate). The damaged exam is gate + honest score only. Folds share shippers with training on purpose (says nothing about a new shipper). The synthetic benchmark (96 made-up cases) is only a breakage guard for it. |
| Sureness weights | `training/fit_sureness.py` on a Sureness data job, then Report Card | fitted on training packages only; exam scans reported with exactly those weights | wrong at >= 90% (must be 0), right answers under 90% | Applies from the next refit (Refit 2 in the app was fitted on every scan). Training rows carry Digit Reader confidences from a model that trained on those packages: over-sure on new labels is possible; watch real exports for any wrong answer at >= 90%. |
| Digit Locator / Digit Cropper (boxes) | Layout Tool (`LayoutToolTest`, new OUT folder every run) + Report Card (`OffDigitLocator`) | all archived USPS photos; **the "exam packages" line is the score**, the training line only a regression check | box centre on the true digit (H / O / M) | True boxes: by hand (`training/layout_hand_truth.txt`) > learn mode on intact labels > on damaged labels the app's own boxes (circular: those are a regression check only). "no digits located" / "no layout" count as failures (printed as NOT GRADED). Centre only: box width and the cut itself are not graded (Box-Led Cut case); cuts are judged by eye on the review page. No Sideways Label Check in this tool. |
| Ruled Line Blank (Digit Crop render; Dec 22) | before / after cuts of the same photos (`'*.CropsFromPhotoTest'` FORCE=1, with and without `LR_NO_RULE_BLANK=1`) seen by eye + `tools/crop_sheets.py` RULED-LINE flag count + Report Card (`OffRuleBlank`) | training packages for tuning (never a final-exam package); card on the exam photos | changed cuts: fixed / worse by eye; flag count before / after; card: no confident-wrong, answers, time | a digit that touches the ruled line loses at most its last row; the flag needs clear paper between digit and line, so a line touching the digit is not flagged |
| Neighbour Gap Sides (Digit Crop render; Dec 24) | `tools/cropper_cases.py` (CUT BAD count, with and without `LR_NO_GAP_SIDE=1`) + before / after cuts of the same training photos seen by eye (Dec 24: cropper cases RIGHT 101 -> 103, CUT BAD 13 -> 11, training packages 3 -> 0; 70 training labels: 108 of 1,585 cuts change on 36 labels, neighbour slivers gone, none worse; card-20261224-231225: 202 of 202 both ways, no confident-wrong, tie -> ON by its own check) + Report Card (`OffNeighbourGapSides`) | training packages for tuning (never a final-exam package) |
| Thin Ruled Line Blank (Digit Crop render; Dec 23) | same as Ruled Line Blank: before / after cuts of the same training photos with and without `LR_NO_THIN_RULE=1` (ON since Dec 23: card at 2fa422b, jobs 20261223-133151-b152f6 / 133157-eb38e2: 202 of 206 both ways, nothing fixed or broke, no confident-wrong, 5.3 vs 5.4 s = tie, on by its own check), seen by eye (Dec 23: 60 training labels, 19 of 1,380 digit cuts change on 6 labels, the grey bars of label ...077098 gone, none worse) + Report Card (`OnThinRuleBlank` while it is off) | training packages for tuning (never a final-exam package) |
| Digit Looks (picture-based damaged-digit check in Developer Mode's Digit Crop saving; Dec 23) | `python3 -I training/digit_looks.py --check` (training venv): odd-looking Digit Crops and labels with >= 3 of them, per set (Dec 23: training 0 of 2,710 / 0 of 128 labels, photo-exam packages 11 of 1,457 / 1 of 65, damaged exam 29 of 582 / 5 of 25). Rebuild `app/src/main/assets/digit_looks.bin` with it after a training has shipped; in the next export: "odd-looking by picture" in the save messages and whether clean labels are kept whole too often (then lower `ODD_LIMIT`) | looks from training packages only; affects only what Developer Mode saves, never an answer |
| Barcode Dispute (sureness cap; Dec 22) | One scan of exp9/20261130-172055 with a Digit Reader that reads its half 6 as 0 (candidate files 20261222-152351-c80bc0, both .lrw copied to models/, seeds 1 and 2): no answer at >= 90% wrong; offline count on the newest sureness data job (sherlock-data.csv: right scans where it would fire = cost) + Report Card OffBarcodeDispute | must not fire on right scans (0 of 454, Dec 22) |
| UPS Only Label (Dec 23) | (1) own job: mltools `UpsOnlyLabelTest` (PC photo-test) = every training-package photo scanned with the check on; (2) the plain UPS label(s) the owner sent, by OneScanTest; (3) Report Card test OffUpsOnlyLabel | training-package photos (each has a USPS number); export 20261222-1655 photo 161316 (the one plain UPS Ground label so far); exam photos through the card | false alarms (a label with a USPS number called UPS only): must be 0; the plain UPS label must be called; card: no lost answer | Only one plain UPS label exists: the rule is kept narrow (UPS GROUND without SAVER on two photos, a printed 1Z, no USPS word, no 1Z with a Y service letter). Every further plain UPS label the owner sends is added to (2) before the rule is widened. |
| Made-Up Hard Label Exam (Dec 23, revised after a second opinion the same day; a test, not a tool) | mltools `HardLabelExamTest` (PC photo-test; Baby `--scale 0.05`): every photo-exam photo whose number line + barcode are found and whose undamaged scan is right gets three damaged copies (`HardLabels.copiesFor`: one MEDIUM, one MEDIUM or LIGHT, one CROSS or HONESTY; kinds STRIP print-head strip, CORNER sticker / paper over a corner, SKIN skinned label, HEAVY print, WARP, ABRASION, SCRATCH, GLARE; seed from the photo's name), scanned like the card with no UPS stop. Each copy's damage is measured on the pixels (digits hurt / gone, a clean strip of bars left or not) and gives its class: R recoverable, C digits gone but bars left, X information gone | photo-exam packages only (never training packages, never final-exam packages); every photo left out is listed with its reason; sample sheets for the junk test from training packages: `HARD_SHEETS=<out> PHOTO_SET=train` `HardLabelSheetTest` (+ meta.csv), one helper pass after every change to the damage | classes R and C: right / top 3 / rank score, by package (two photos of one package = one unit); class X: only wrong at >= 90% and honesty; all: wrong at >= 90% = 0. Two runs copy by copy: `python3 -I tools/hard_exam_compare.py <shipped csv> <candidate csv>` | Ranks below real hard labels (keep-or-drop rule (c)); a difference of 1-2 packages is noise. The copies never go into any training. A change to HardLabels.kt = new baseline for the shipped model before any comparison. Never debug a tool on single failing copies (it would make the exam a training target). Not done yet: the exam must order the already-judged model pairs like the real damaged exam does before it is trusted; the photos `find` leaves out are not a random share (small, soft or tilted number lines). |
| Made-Up Hard Digit Exam (Dec 23; a test of the Digit Reader alone, ranks below the real damaged exam, never above it) | mltools `HardDigitExamTest` (`HARD_DIGITS=<new folder> PHOTOS=<private repo>/photos.list PHOTO_SET=exam MODELS="name=a.lrw;team=a.lrw+b.lrw+c.lrw" ./gradlew :mltools:test --tests '*.HardDigitExamTest' --rerun -q`; about 1 h 50 min in the container: send it to the PC) | the Made-Up Hard Label Exam's damage (HardLabels.kt) on photo-exam photos, each digit cut at its true box and read by the Digit Reader only (no barcode, no text reader, so no other path to the answer); final-exam packages out; WARP left out | per reader: hurt digits right, wrong at >= 90%, mean log p of the true digit; untouched digits as the cut check | Fair test: a digit is graded only where every reader is right on the undamaged photo (a bad box is not the reader's fault); changed pixels never count as untouched; the cut check (untouched digits >= 99.9% for every reader) must pass or the run means nothing. Trusted because it orders the already-judged models like the real damaged exam (Dec 24, 8,286 hurt digits: dec06 91.1% / Dec 20 model 91.9% / dec22 93.1% / shipped team 94.2%, its first member alone 92.4%). Open: STRIP's "removed" digits are still read 91% right (the gone measure is too eager), 21 photos without a found number line. |
| Counted Characters (UPS Character Cropper; Dec 23) | mltools `StickerCutTest` (container: `STICKER_CUT=<private repo> OUT=<new folder> [ONLY=<sample>] ./gradlew :mltools:test --tests '*.StickerCutTest' --rerun -q`, with and without `LR_NO_COUNTED=1`): every sticker sample with a checked 1Z, final-exam packages out, cut like the app; per sample a picture of the boxes over its 18 Character Crops -> helper eye pass old vs new (strict: whole own character per box), Claude opens every changed one; plus `UpsCropsFromPhotoTest` on the label 1Z lines both ways (boxes.txt diff). Fair test: only box placement is judged, a blurred sticker nobody could cut counts as unchanged, not as a loss. Dec 23: better 10, worse 0 of 34. |
| Sticker And Label Merge (Dec 23) | mltools `StickerMergeTest` (container: `STICKER_MERGE=<private repo> PHOTO_SET=train LR_OUT=<scratch> ./gradlew :mltools:test --tests '*.StickerMergeTest' --rerun -q`) | every checked sticker sample + the label photos of the same packages (UPS symbols hidden, as the UPS card does); final-exam packages left out | false merges with another package's sticker: must be 0; own package: right / wrong | App-side (AppViewModel.readSticker), so no Report Card sees it. Dec 23: 0 false merges on 132 pairs, 4 of 4 own pairs right; every sticker sample read surely on its own, so the gain on an unsure sticker is NOT measured yet: look for the log line "sticker and label merge:" in every export. |
| Box-Led Top And Bottom (Digit Crop cut; Dec 22) | `tools/cropper_cases.py` (cut top / bottom against the hand boxes, with and without `LR_NO_BOX_TB=1`) + before / after cuts of the same archived photos (`'*.CropsFromPhotoTest'` FORCE=1) seen by eye + Report Card (`OffBoxTb`) | training packages only: the hand boxes of training/hand_boxes.csv (final-exam packages are left out by the script) and ~40 archived training photos | bad top / bottom cuts (worse end off by more than 15% of the digit height), cuts changed / worse by eye; card: answers, confident-wrong, time | Dec 22: 27 -> 5 of 101 cases (the 5 are wrong boxes), 60 of 720 cuts on 37 photos change, none worse; card card-20261222-142821: tie, no confident-wrong, +1% time -> ON by its own-job result. Side grading on the export 1911 hand boxes is not meaningful (their sides are the Digit Locator's box, not ink-tight). |
| Upside-Down Label Check (Dec 22) | `UpsideDownTest` (every photo as taken, quarter-turned and half-turned) + Report Card (`OffUpsideDown`) | exam photos on the PC (thresholds were set on 33 training photos in the container) | half-turned photos put back; as-taken photos it turned (must be only the photos that really are sideways); time per check | a photo that is itself sideways counts as "not put back" when half-turned (the sideways path turns it upright instead: read the csv); digits alone can't tell the way up, so letters count double |
| Digit Cropper Score (per export) | `tools/crop_sheets.py --export` | the Digit Crops the phone saved in that export | share not flagged / rejected | A health reading, NOT comparable between exports (size 21-817, damage mix, reviewer, growing templates) and blind to digits the phone never cut. Never a keep-or-drop judge. |
| Five Looks Per Digit, other per-digit reading options | `DigitLooksTest` then Report Card | damaged exam + exam-package Digit Crops | right, confident-wrong, log p | Variants are compared on the held-out digits themselves: pick only clear wins, the card decides. |
| Scan Planner order | Scan Order Lab (`ORDER_LAB=1`, `PHOTO_SET` must be named: `train` for order work) then Report Card | training photos for tuning; exam only on the card | time per stage, how each scan ended | A pointer, not a judge. |
| Label signs (PostageCues, first 2 digits, Not-UPS signs) | by eye on the photos (owner's rule) + `training/postage_cues.py` counts | every package (the rule is a fact about labels, decided by eye) | how often the sign held | The counts include exam packages: the card cannot prove these tools (in-sample). Their proof is the eye rule (held on ~100%) and new exports. |
| Ground Saver tables, Shipper Match | `tools/ground_saver_table.py` + Report Card | training packages only | answers on the card | Clean. |
| Split Side Cut (Digit Cropper on fused print) | `tools/cropper_cases.py` cut-side score + Report Card (`OffSplitSideCut`) | hand boxes of former Red positions (training/hand_boxes.csv) | worse cut side vs hand box, in % of digit width; card answers | Own-job score decides on a card tie. |
| Digit Locator on damaged labels | Layout Tool `ONLY=damaged` | damaged photos with hand truth (training/layout_hand_truth.txt); **exam packages line is the score** | box centre on the true digit | Hand truth by tools/hand_truth_sheets.py (two helper passes + Claude). Dec 20: 846 of 850. Dec 21 grader fix: boxes the app placed on the Label Corner Finder's straightened frame are mapped back onto the photo (were dropped), and barcode bar positions (source Barcode / Damaged Barcode: paired digits, not printed-digit boxes) count as missing, not off. All 55 hand-truth photos: damaged 955 -> 1,007 of 1,128 hit (off 61 -> 0), exam packages 863 of 891 both ways; only the 9 former "no layout" labels changed (20261214-021511 / -072238 now 26 of 26; the other 7 have barcode bars only = no printed-digit boxes). `LT_OFF=1` prints every off box (app vs truth). Which damaged labels get no layout (need hand truth): PC job `pcjob.py submit --kind photo-test --test LayoutToolDamagedTest` (card ids; no hand truth on the PC; map ids to photos by photos.list order). |
| Sticker First | Report Card (`OffStickerFirst`) + UPS card (`UpsReportCardOffStickerFirst`) + one scan of sticker-only photos | exam photos; every proven UPS photo | no USPS label taken for a sticker; time on sticker-only photos | Cards only prove it harms nothing: they hold no sticker-only photo. |
| UPS tools (UPS Shipper Patterns, UPS Burst Fusion, UPS Ranked Reading, Sticker Hand-Over) | UPS card (`UpsReportCard*Test`) | every proven UPS photo (no hold-out: too few) | right 1Z, confident-wrong | In-sample for UPS Shipper Patterns (table from all archived 1Z numbers). Small (about 25 labels x 2 seeds). A real hold-out once there are enough UPS labels. |
| Text Reader choice | Report Card (`PpocrV5` = the old reader) + UPS card | exam photos | answers, time | Re-judge after big pipeline changes (last full judgement was Dec 14 on a smaller exam). |
| Label Corner Finder | `WarpReadTest`, `TornLabelTest` | photos it can outline | end answer / outline | Weak: truth is its own outline, painted damage, 2-frame scans. Decisions rest on the Report Card classes (`OffLabelCornerFrame`). |
| Data Matrix Repair, Barcode tools | Report Card off-classes | exam photos | answers, time | `OffDamagedBarcodeSolver` also removes everything fed by bar measuring (FNC1 Anchor, Bar Gain Anchors, ZIP Hint, Upright Bars, Two Against One): judge those by their own classes. |
| Smoke tests (`PhoneLikeTest`, `RealCasesTest`, `ToolBench crops`, `DigitMapTest`) | none (not judges) | mostly training packages, digit grid instead of the Digit Locator | - | Catch crashes and gross breakage only; never evidence of accuracy. |

Audit reruns (Dec 19, card-20261219-222315): Digit Locator off (first run where the switch really was off) 172 of 176 both ways, -4% time,
tie -> stays on by its own-job score; old Text Reader same answers at 12.9 s vs 4.8 s per scan. Layout Tool with the split: intact labels 2,722
of 2,725 digits (exam packages 825 of 825); damaged labels: 185 gradable digits (142 hit), 24 labels not graded: no fair damaged score until the
exam packages' damaged photos have boxes by hand.

**Final exam (Dec 19):** `training/final_exam.txt` (tools/final_exam.py at intake, ~20% of each export's new packages) is the untouched set:
held out of everything that learns and of the everyday card; scanned only for a milestone report (`PHOTO_SET=final`), never to tune or debug.
The everyday exam photos stay the development set.

No card class exists for: Check Digit Fill, Early Leader Check, Text-Read Cache (speed only, same output by test), Not-UPS signs, USPS-first
order, and the app-only tools (ML Kit Barcode Crash Guard, Early Website Check, Auto-take): they rest on unit tests and exports.
