# Label Rescue: instructions for Claude

Read this first in every session. It is how the owner and Claude have worked so far; keep doing it
this way unless the owner says otherwise. (Last major update: Dec 2026.)

**Replies (owner, Dec 12): as few words as still clear. No progress reports while working; only the final result.**

## What this is
An offline Android app (only the in-app USPS/UPS lookup goes online) that recovers USPS tracking numbers from damaged labels (the owner is a mail
carrier). Modules: `app` (Android, Compose), `core` (pure Kotlin: OCR fusion, barcode rescue,
candidates, rules), `mltools` (desktop tests, benchmarks, dataset generators), `training` (Python:
models, curation scripts, real crops), `tools/` (PC setup, PC runner). Branch: **`claude/label-rescue-app`**.

## Owner's standing rules
- Push only to `claude/label-rescue-app`. No pull requests unless asked. Tags can't be pushed.
- **Never commit full label photos to this public repo** (names/addresses of real people). Commit only
  digit crops (32x32 single digits), barcode/number-only crops, numbers. Full photos go to the
  **private** repo `ExTr3Me-Cobra/labelrescue-photos` (`photos/<export>/`, `photos.list` =
  `path|true number`): add every new export's report photos there (attach it with add_repo, push access).
- No model names/IDs in the repo. Don't share the owner's email externally. Don't commit secrets.
- When the owner is just chatting or says hold, don't push.
- Every finished build: verify the APK signature (SHA-256
  `2409d4fe89f4c3a97add890d618d40cfc4e5e1cbbd9ad81df7a5351826940f8a`, with
  `/opt/android-sdk/build-tools/36.0.0/apksigner verify --print-certs`), give the **direct** link
  `https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/label-rescue-N/LabelRescue.apk`,
  and send a push notification. Give download links as plain text in a code block (copy button), not as a
  clickable link (owner, Dec 11).
- Concise answers. Give progress reports on the trained models (what changed, real-label numbers).
- User Mode stores nothing. Don't decompile ML Kit. The owner declined an OCR-comparison toggle.
- Rules about label signs (first two digits etc.) are decided by Claude looking at the photos by
  eye, never by trusting the text reader; a sign is treated as fact only if it held on very close to
  100% of the owner's photos. Counts and per-label notes: `training/postage_eye_notes.txt`,
  `core/src/main/kotlin/com/labelrescue/core/usps/PostageCues.kt`.
- **"Crop" is always spelled out (owner, Dec 6):** never a bare "crop"/"cut-out" in replies, reports, notes or
  the runner window: say Digit Crop, Data Matrix Crop, Barcode Crop, Damaged Barcode Crop, etc. (code names stay).
- **Names are Title Case (owner, Dec 6):** every word capitalised (Data Matrix Repair, Digit Crop, Barcode Repair
  Model), except words in brackets, which stay as written; product names keep their spelling (ZXing, PaddleOCR).
- **Tool review format (owner, Dec 6):** a message with only a tool/test name means: its functions (simple
  bullets), mission statement, does it do it well, improvements to push or questions, retire/merge verdict.
  Live old-vs-new name page: https://claude.ai/artifact/HuKszRJxQbh8opZp2Hfrw2 (republish on every name change).
- When asked for agent opinions or red-team reviews, actually spawn fresh agents.
- Helper agents for reading (owner, Dec 6): Claude may start one on its own for big one-off reading (CI logs,
  exports, long files where one fact is needed) when worth it; read and summarise only, no changes or decisions;
  safety/accuracy-critical findings are checked by Claude directly.
- **Image first pass by helper agents (owner, Dec 11):** the image-heavy first look in steps 4 and 5 (Digit Crop
  sheets, new label photos) goes to a helper agent that opens the images and returns a reject list with reasons and
  label notes. Claude then opens every flagged/rejected item, every tool flag, and a random ~10% of the accepted
  ones (at least one sheet per 5 labels) and decides; if the sample turns up a miss, Claude reviews all of that
  export by eye. Images stay out of Claude's context otherwise.
- **Blind eye test for training data** (owner's rule, revised): a fresh agent (no answers, opens only the
  sheets) reads unlabelled numbered sheets; results are reported to the owner (right / wrong / "?" per kind).
  - Keep it cheap (owner's call): a blind sample of ~100 per kind, only when a generator or filter
    changes; no reading every example.
  - Generated or augmented examples (synthetic digits, scan-line copies, any damage type): a blind random
    sample of every kind is read. Examples the agent judges **too destroyed to be detrimental** (marked
    "?" or read as another digit) define what the automatic filter must remove; a damage type that fails
    often is toned down or dropped. Re-test after changing a generator or filter.
  - Real crops (digit proven by barcode/owner): **not** removed just because they're hard (the model reads
    real damage better than Claude: 94.6% vs 88%). The test is a mistake-catcher: a confident read of a
    different digit means check the crop for mis-cutting/mis-filing; also remove crops the agent judges
    destroyed beyond any reading.
  - Other models: region labels/predictions checked by eye on sample photos (boxes drawn, blind to which
    is which); restore outputs checked as clearer, not just different. Final say: real-label accuracy.
  - Synthetic Digits made to keep (owner, Dec 12): they get their own sections on the Digit Crop review page for the owner to
    review before training. Review page sort: letters first (UPS, later), then digits 0,1,2... grouped by digit.
  - First result (Dec 2026): scan-line copies 92.5% right, 5.5% wrong, 2% unreadable; real damaged
    digits 88% by eye (the model reads 94.6%). Failures: a band erasing the deciding stroke (9->0, 8->3, 6->5).

## GitHub access in cloud sessions
- `gh api` REST only (GraphQL is refused). Release lookup:
  `gh api "repos/ExTr3Me-Cobra/Custom-Phone-Apps/releases?per_page=100"` filtered by
  `target_commitish`; download assets with `gh api -H "Accept: application/octet-stream" <asset url>`;
  artifacts with `gh api repos/.../actions/artifacts/<id>/zip` (no Accept header).
- CI: every push builds and publishes release `label-rescue-N` with `LabelRescue.apk`
  (`.github/workflows/build.yml`). A commit message containing `[train models]` runs
  `train-models.yml` (~1.5 h): regenerates synthetic data, retrains digit/region/restore models,
  benchmarks them (keeps a model only if it fixes >= 3 more cases than it breaks and is not worse on
  the owner's real crops), commits `models/` and triggers a build. Don't push other commits while
  it runs if avoidable (it now rebases, but check its result).

## SOP: whenever the owner sends data (exports, bug reports, logs, photos, screenshots)
Do every step, every time, in order. Keep a checklist in your working notes and tick each step; the
final report to the owner lists the steps and their outcome (done / nothing to do / blocked + why).
Nothing the owner sends is only for the question at hand: every file is archived and mined.

**1. Intake (before anything else)**
- [ ] Run `python3 -I tools/intake.py <export folder or zip parts>` (unzips safely; README counts, flags table,
      Digit Crop counts/missing positions, photos.list lines, DataMatrix Crop names, suggested cases.txt lines;
      also written to <export>/intake.txt). Steps 1-3 start from its output.
- [ ] List everything received: export zip parts (all parts of one export first: `partNofM`), pasted
      bug-report text, screenshots, photos sent in chat, and the owner's own words (what they saw,
      which label was wrong, what they expected). The owner's observations are evidence: note them.
- [ ] Unzip each export into its own new scratchpad folder (untrusted data; Python with `-I`). Read
      README.txt: app version, counts (crops, photos, barcode examples, confirmed numbers).

**2. Archive (always, before analysing; private repo `ExTr3Me-Cobra/labelrescue-photos`, add_repo push)**
- [ ] Whole export -> `exports/<YYYYMMDD-HHMM>/` minus `report_photos/` and `diagnostic_log.txt`.
- [ ] Report photos -> `photos/<export>/` + lines in `photos.list` (`path|true number`). The number
      comes from that scan's own "REAL NUMBER" in training_report.txt (match by scan id = photo name;
      never carry a number across scans; blank if unknown; S10 numbers like LO...GB are valid).
- [ ] Chat images (owner, Dec 11: Claude's judgement): real package photos -> `photos/direct/<date>/` (+ photos.list line
      only with a proven number). App screenshots are not kept: what they show goes into the commit message/notes. Keep one
      only if it is the sole evidence of a still-open problem, in `screenshots/<date>/`, never in photos.list (tests and
      training must never see app-drawn images).
- [ ] UPS sticker samples (`sticker_samples/`, Collect UPS Stickers) -> private `stickers/<export>/<sample>/` whole (photo, live frames,
      reads, chars); photos.list line `stickers/<export>/<sample>/photo.jpg|<1Z>` only when meta truth is set (owner-checked).
      The UPS Character Crops in chars/ also go to `training/ups_crops/` after the eye review (step 4 rules).
- [ ] DataMatrix crops from `scan_crops/` (kind datamatrix_*) -> `datamatrix/<truth>_<n>.png`.
- [ ] Never put full photos in the public repo.

**3. Read every record and list what went wrong**
- [ ] training_report.txt, every scan: real number, how it was found, time, confirmed/pasted,
      top candidates. Flag: wrong top answer, true number not ranked, confident-and-wrong (>=90%),
      slow (User Mode > 60 s, any scan > 120 s), "not possible"/edit problems, UPS-only answers.
- [ ] Bug report / log text: crash records (Android's exit reasons, Tombstone decoder output),
      memory, warnings, scan timeline, stage times, the last scan's per-digit evidence.
- [ ] diagnostic_log.txt (last scan), barcode_examples/, barcode_layout.txt, confirmed_numbers.csv.
- [ ] Screenshots: read what the screen shows (progress text, results, errors) and compare with the
      owner's description.

**4. Digit Crops (training_crops/)**
- [ ] `python3 -I tools/crop_sheets.py <export>/training_crops <scratchpad>/sheets` makes the sheets and flags
      (OFF-BY-ONE runs, MISMATCH, BLANK, DUP); a helper agent reviews the sheets first (rule above).
- [ ] After the eye review: `python3 -I tools/crop_sheets.py <export>/training_crops <sheets> --export <name> --rejects <file>`
      logs the Digit Cropper Score (% of Digit Crops neither tool-flagged nor eye-rejected) in training/cropper_score.csv; report the trend.
- [ ] One sheet per label (digits in position order, true digit and position under each), sharp
      pixels (nearest-neighbour), and look at every crop. Reject: neighbour digit, two/three digits,
      barcode slices, cut-off/offset, wrong digit, destroyed beyond reading, ruled lines from old app
      versions, packages already in `training/real_crops` or in the exam. Unsure -> sheet to the owner.
- [ ] Re-cut rejected ones from the full photo when possible (`CropsFromPhotoTest`), and look again.
- [ ] Add accepted crops to `training/real_crops/` + `labels.csv` (`file,digit,trusted,agreed_by,tracking`;
      trusted=1 when the number is barcode/owner-proven; owner "fairly sure" -> trusted=0).
- [ ] Grow the exam: if the export has a well-cut, genuinely damaged label, move its crops (after the
      eye check) to `training/real_damaged_test/` instead (never trained on). Target 300+ digits, 30+ labels.

**5. Label knowledge (by eye, owner's rule: only near-100%-consistent signs become rules)**
- [ ] Look at every new package photo: banner text after "USPS TRACKING #", postage box, vendor /
      shipper, header, design elements, international markings. Append to
      `training/postage_eye_notes.txt`; update counts in `PostageCues.kt` (BASE + each cue).
- [ ] `python3 -I training/shipper_prefixes.py <export>/confirmed_numbers.csv`; assign repeated starts
      to shippers by eye; update `PostageCues.PREFIXES`.
- [ ] Anything new (new vendor, new label type, new number format, new damage type): note it and
      decide whether the app needs to handle it.

**6. Other training data**
- [ ] PAUSED (owner, Dec 6) until the layout tool exists: rebuilding the region samples (`RealRegionsTest`).
      The Layout Guess Model is off and these samples are intact labels only; the layout tool will produce them.
- [ ] Generated/augmented data changes: blind eye test of ~100 per changed kind (rule above).

**7. Fix what went wrong**
- [ ] For every flagged scan/crash in step 3: find the cause in the logs/code, fix it, add a test
      (a core unit test, and for a damaged label with a known number a barcode+number crop in
      `mltools/src/test/resources/real/cases.txt`). Never fix by weakening a safety check.
- [ ] `./gradlew :core:test` must pass; when app code changed also `./gradlew :app:compileDebugKotlin` before pushing (Dec 11: a CI-only catch cost ~1 h); batch mid-intake bug fixes into one push where possible; run PhoneLikeTest (and a quick ToolBenchTest) when recognition
      changed; compare with the last results.

**8. Retrain when warranted**
- [ ] Only after the owner has answered every open question (unsure crops, label signs, anything
      in step 9's "needs the owner" list): answers change the data, and training before them just
      means a second training. Ship code fixes meanwhile; hold the retrain.
- [ ] `[train models]` if >= 100-150 new checked crops since the last retrain, or a training/test change,
      unless the owner said hold. Report the cross-validation REPORT.md numbers when it finishes.

**9. Ship and report**
- [ ] Commit + push (branch rules above), update "Known state / pending" in this file.
- [ ] Wait for the build; verify the APK signature; send the direct link + push notification.
- [ ] Reply concisely: what was received; what was archived; what was learned (crops added/rejected,
      new label signs, shipper starts); problems found and fixed; model progress with real-label
      numbers; anything needing the owner (unsure-crop sheet, decisions); the step checklist.

**10. Evaluate the intake (last step, every time; owner's request Dec 5)**
- [ ] Look back over the whole intake: time per step, repeated manual work, dead ends, re-dos,
      steps that found nothing, anything the owner had to wait for or answer twice.
- [ ] A fresh agent (no stake in the work) reviews the step checklist and working notes
      independently and suggests efficiencies. Never trade away accuracy or the crop review
      (owner's rule: no accuracy loss).
- [ ] Token audit (owner, Dec 6): `python3 -I tools/token_audit.py <session transcript .jsonl>` (under
      ~/.claude/projects/); report total, the share that is context re-reads, the biggest tool results,
      and what to change. Also run it at least weekly in long sessions. First audit (Dec 6, 2-day session):
      ~607M tokens, 98% re-reading a ~300k context on each of ~2,000 steps -> keep the context short (owner
      prefers one session: Claude says when to type /compact, e.g. after each intake or finished job; CLAUDE.md
      kept current so nothing lives only in the conversation; a new session only for unrelated projects), fewer bigger steps, read only the needed
      part of big files (whole-file reads of the runner scripts were the largest results).
      Dec 11 review (adopted): Claude says /compact after step 2 and after step 7; runner/large files read by grep -n +
      sed ranges only; Bash output filtered (tail/grep, gradle result line only); tools/intake.py (steps 1-3 in one command,
      flags table + suggested cases.txt lines) and tools/crop_sheets.py (sheets + off-by-one-slot flag) built Dec 11;
      step 0: runner idle > 24 h -> tell the owner at intake.
      Dec 12 review (adopted): no full photos or Digit Crop sheets in Claude's own context, ever (a burst of 11 photos caused ~20
      compactions in 30 min); "PC unreachable" only when the results repo shows no runner result for > 24 h (no shared folder != runner off);
      pcjob cheat sheet: `python3 -I tools/pc-runner/cloud/pcjob.py submit --kind photo-test --test <XTest> [--commit SHA]` (jobs clone
      /home/user/labelrescue-jobs; queue empty = every jobs/<id>.json has results/<id>.txt in /home/user/labelrescue-results), `wait <id>
      --timeout S --out DIR`, `stop <id>`, `ping` (runner awake? answered within ~1 min when idle, after the batch when busy); Report Card = AllOn + 8 Off* + Speed tests (11 jobs; the 1 h each is only the time LIMIT, real run ~8 min each), one waiter loop over the ids;
      review pages: key marks by full file path, test filters on a sample before publishing.
      Habits (adopted Dec 6, reaffirmed Dec 11): batch checks into one command; filter outputs to the lines needed
      (tail/grep, never whole logs); exactly one background waiter per build/training run, never sleep-polling or
      repeated status checks; short replies; images only through the helper-agent first pass. Cached re-reads cost ~1/10 of new input.
- [ ] Put what is adopted into this SOP, a script, or "Known state / pending", and give the owner
      a short list: what will be faster next time, and anything that needs their OK.

## Tests
- `./gradlew :core:test` (fast, must pass before pushing core changes).
- **Owner's decision (Dec 2, recorded Dec 6): the 20-label test is obsolete now that the PC runner works.**
  Main accuracy check = full User Mode scans of ALL the owner's real full photos (private repo, proven
  numbers; runner `bench`/photo jobs, ~7 at a time). Every export: full training + tests of everything,
  including the switched-off models/tools (region finder, restore), so they can earn their way back.
  Held-out photo exam (Dec 6): packages with crc32("exam:"+tracking)%100 < 28 (training/exam_split.py,
  mltools ExamSplit; ~30% of packages). Photo tests score only exam photos (PHOTO_SET=exam|train|all) with
  `digit_classifier_exam.lrw` (trained without exam packages by train_all.sh; never shipped); the shipped
  model still trains on every crop; region samples use train photos only.
  The 20-label test stays only as a quick smoke test. Timing: a fixed ~12-photo set chosen by scan path
  (median of 3, old vs new commit in the same job; phone stage times from exports are the real measure).
- 20-label phone-like test (smoke test only): `./gradlew :mltools:test --rerun --tests '*PhoneLikeTest*'`, result last line of
  `mltools/build/phone-like.txt` (Dec 5: 19/20, geometric mean 78%; 2 more hard cases). Real damaged crops in
  `mltools/src/test/resources/real/cases.txt`. Doesn't cover postage signs or full-res timing.
- Tool suite `ToolBenchTest` (per tool; env BENCH=digits|crops|words|datamatrix|barcode|modes,
  BENCH_PHOTOS=list of "path|truth" full photos kept in the scratchpad, BENCH_N scale,
  BENCH_REAL_EVERY). Run tools one at a time (separate gradle invocations, never two gradle runs at
  once). `modes` takes hours at full size; use BENCH_N=0.3 BENCH_REAL_EVERY=6 for a quick check.
- Text-reader model files for desktop tests: `python3 training/fetch_test_models.py` (build/ppocr).

## How models are trained and judged (Dec 2026 methodology review with a fresh agent)
- `[train models]` in a commit runs `digits-cv.yml`: 5-fold cross-validation of digit-training recipes on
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
  17 retirements it is saturated (all 8 past models 112-114/114), so until it is back to 300+ digits it is a
  no-worse guard only; decisions rest on the photo exam and CV. Grow it from exports: genuinely damaged, well-cut
  labels go to the exam instead of training (owner: new damaged digits/labels go to the test). `cv_decide.py --can-stop` (exit 10) ends the PC run early after 3+ Quiz Rounds when
  NEW can't win (wired into run-job.sh with the next runner update).
- Model Training picks models: TEACH=digits,regions,restore (default digits); TEACH_REGIONS_REAL=<folder> teaches
  the Layout Guess Model on real photos (replaces train-regions-real; PC wiring with the next runner update).

## Job routing: PC, GitHub or Claude's container (agreed with a fresh reviewer, Dec 6; full table: docs/job-routing.md)
- Owner (Dec 12): ALWAYS route by this rule; before any push that starts a job (incl. `[train models]`), check the PC queue
  first and pick the cheapest of container / GitHub / PC. Never default to GitHub by habit.
- Photos never on GitHub (incl. TEACH=regions-real). Per job: lowest wait + start-up + run (PC 12 min cold / 1 warm,
  GitHub 3, container 0); Model Training -> GitHub once the PC has > ~15-20 min queued, digits-cv > ~10 min.
- Code Check + builds: GitHub always. Keep-or-drop sets (All On + on/offs + speed): one PC box, never split, never
  the container (its seconds don't count). Whole Report Card = 11 jobs (12 job-hours of time LIMIT, ~1.5 h real): extra same-commit
  jobs start a second box (queue them first/separately).
- Container: single-scan explanations, analysis (fits, verdicts, sheets), and only when the PC is off/busy short
  accuracy-only photo jobs marked provisional; push each result at once. Independent public jobs fan out on GitHub.
- Follow dependencies (recipe test -> training -> Report Card on new models -> refits); a GitHub training makes a
  new commit (PC jobs after it = cold box). Retrain night ~2.7 h on the PC; recipe night: PC trains the current
  recipe at once while GitHub runs digits-cv (keep it only if CV keeps OLD and epochs 6/7/8 tie within noise).
- To build: R1 PC mirrors GitHub/container results; R2 pcjob --where auto; R3 digits-cv per fold x run.

## Keep-or-drop rule for every model/tool (owner, Dec 6)
Judged on the held-out exam photos (plus the damaged-digit exam), User Mode, two runs with different burst seeds:
1. No new confident-wrong answers (>= 90%) - zero tolerance.
2. A difference no larger than the seed-to-seed difference is a tie.
3. A clear accuracy gain wins, even if up to ~20% slower.
4. Tie -> the rank score (mean 1/rank of the true number) decides if its change beats its seed-to-seed difference
   (owner, Dec 7); otherwise speed decides (faster goes in; otherwise keep the current one).
5. Tolerance: may lose at most 1 label net (or 2% on a bigger exam) only if >= 25% faster, and every lost label
   must keep the true number in its top 3.
6. Report each decision to the owner: fixed / broke / time change.

## Training on real data
- Digit model: real crops + synthetic digits minus near-destroyed ones (train_digits.py). Scan-line
  copies of real crops exist (`scan_lines`, SCAN_COPIES) but are off: two retrains with them read fewer
  real damaged digits (92.4% thick, 87.0% tuned, vs 94.6%). Retry only with camera-like blurred lines.
- Digit-area finder: `RealRegionsTest` auto-labels the private photos (barcode where ZXing decoded the
  true number, number line by the true digits, service banner, ZIP lines) into
  `labelrescue-photos/regions/regions_real.lrd`; `train_regions.py --real <that folder>` trains on it
  and keeps the new model only if it isn't worse on held-out real photos. The public CI can't see the
  private photos, so this runs where they are (this session, or the PC runner once it works). Rebuild
  the real samples after each export.

## Known state / pending (one page; full detail: `docs/project-notes.md`, "Known state archive")
- **Last export 20261211-0834 (app 0.1.380):** 44 scans, 38 right. +773 Digit Crops (~2,841 real): retrain started Dec 11 (owner answers in), was HELD for owner
  answers. Damaged exam 114 digits / 6 labels (Dec 12: owner retired 17 repeat-failure Digit Crops, too hard, to training/exam_retired; never trained on; exam_guard.py checks both folders on every build and before training). PostageCues 143 packages. Hang fixed (7289b95). Digit Cropper one-slot-off cut on L1 fixed
  (DigitGrid.refineByInk, learn mode only): recut of the 34 burst samples gave 360 Digit Crops, 1 mis-cut sliver rejected; owner-reviewed Dec 12
  (90 added, see Digit model).
- **Digit model:** OLD recipe (Dec 6), damaged exam 97.17% on 106 digits; 123/131 (93.9%) on today's exam. Dec 11 retrain (run 381,
  2,815 crops, 11 epochs) REJECTED: 116/131 (88.5%), broke 8 fixed 1 (7 on label ...99411); CV folds 93.1% avg. Models reverted.
  Cause found Dec 11: cv_digits.py final() trained one seed, fixed epochs, no gate (new crops had 0 out-of-fold errors). Fixed: 3 seeds,
  best on damaged exam, ships only if not worse than the current model (candidate kept in build/candidates). Photo pair old vs
  run-381 models: TIE (45/45, 44/45; fixed 0031 s2, broke none; ~5% faster). Owner review done Dec 12 (https://claude.ai/artifact/6WqoGuY6xvu7Y7hSzZ5zqh): 3 reds (2 removed from real_crops, 1 in exam label); 90 green recut
  Digit Crops added (75 as *_r.png second cuts, 15 new slots incl. label ...0142; 211 near-identical skipped, exam ...99411 excluded) -> 2,929 real. Dec 12 retrain (CV kept OLD; NEW/REAL/FONTS lost; train-models run 387, 2,883 crops, 10 epochs, 3 seeds): damaged exam 95.4% vs 93.9% -> SHIPPED in label-rescue-394 (46b1947). Report Card on new models (Dec 12, PC): all-on 89/108 right (45/44), rank 0.934, 18.0 s/scan, no confident-wrong; no tool earns a change (Data Matrix Repair off breaks 0032 x2, -5% time; Damaged Barcode Solver and Shipper Digit Patterns off each break 0031/s1; Adaptive Burst off +26% time; rest ties). Closer Digit Crop on. Neighbour blanking dropped.
- **Digit Cropper Score (Dec 12):** first 97.3% (export 20261211-0834, 22 bad of 817). Dec 13 fix (learn step, DigitGrid.settle: ink refine, else align on
  the clear glyphs (alignByInk), then fit box tops/bottoms to the ink rows (snapRows); LR_NO_SETTLE=old): CropScoreTest on 41 labels
  (31 burst samples + 10 photos) 379 -> 387 of 391 read right (96.9% -> 99.0%). Check the score on the next export. **UPS Character Crops:** owner review done Dec 12
  (436 green, 2 red dropped, 3 relabelled): 441 in `training/ups_crops/` (labels.csv `file,char,digit,...`; 327 digits). Cropper fix 84794a2;
  review page phone fixes (back closes full screen, tap selects only). Letters wait for the UPS Digit Reader.
- **UPS digits (Dec 14):** current Digit Reader on UPS print (UpsDigitVoteTest, 30 UPS photos): 955/987 digits vs Text Reader 981; vote with it
  20/30 vs 23/30 -> no gain. digits-cv now scores UPS crops held out by sticker (cv_decide UPS line; ups wins only if USPS holds and UPS
  gains >= 3 net beyond noise). Run 49200905292: UPS1 does NOT win (UPS digits by sticker 96.3 -> 96.6%, 5 vs 6 only-right; USPS -0.14,
  damaged exam +0.5 = noise) -> OLD kept, no training. Text Reader already reads UPS digits 99.4%: retry only with many more stickers.
  Separate UPS model only if USPS reading drops (owner).
- **Recipe test (Dec 11):** next `[train models]` CV compares OLD vs NEW, REAL (real Digit Crops only) and FONTS (Synthetic Digits in
  label-matched fonts only: SYNTH_FONTS = Liberation Sans, FreeSans, DejaVu Sans; mono/Courier/Carlito/Charter dropped) and UPS (OLD + the
  327 UPS digit Character Crops, training only). cv_decide.py takes a challenger list; best winner ships, else OLD. Started Dec 12 (GitHub).
- **On:** curved digit bands, Sureness Double-Check Model, Closer Digit Crop, Adaptive Burst (17% faster, tie). **Off/retired:** Layout
  Guess Model, Smudge Cleaner Model, Learned Barcode Positions, Flattened Number Line, Same-Label Digit Matcher, DigitTta.
- **Number Line Early Stop (3fe128f): A/B tally (owner, Dec 11).** Keep running it as an on/off pair in the next 1-2 Report Card /
  photo tests; add each result to the tally here; decide later. Tally: #1 (PC pair) TIE, no effect; #2 (Report Card Dec 12) TIE, off +3% time. #3 (PC, 1a5f119 after the UPS tools) TIE, off +3% time;
  all-on unchanged 89/108, rank 0.934, 18.0 s (UPS tools cost USPS nothing). Three ties, off always slower -> KEPT ON (owner OK, Dec 12). Tally closed.
- **Report Card:** `python3 -I tools/report_card.py [--unrecoverable tools/unrecoverable.list] <all-on csv> <tool csvs>`; full run only
  after a retrain or big recognition change. 0031/0069 on unrecoverable.list for digit tools only.
- **PC runner job times (measured from results/, Dec 14; quote these, never "an hour per job": 1 h is only the timeout):** Report Card
  photo job (54 exam photos x 2 seeds) median 8 min (range 7-10; PP-OCRv6 Tiny ~4.5-5 min), Speed 8.5 min, UPS Report Card job 14 min,
  Digit Cropper job 6.5 min, core-test 1.5 min, phone-like 2.5 min, PC digits-cv 16 min, PC train 55 min. Whole Report Card (11 jobs,
  one box, 7 scans at a time) ~1.5 h. Timeouts (exit 124, 13 so far) = PC asleep/stalled, not slow jobs. Container all-on, 1 at a time: 24 min.
- **PC runner:** INSTALLED Dec 14 (SEAL OK, audit PASS): pin 1bc4bf0 (installer 8cc3348; rollback e8fb8ab / c82378c; Dec 13: keep-awake always on while enabled, Startup shortcut opens the dashboard minimized; lid/power button still sleep; Modern Standby: check powercfg /a) + ping, UPS photos (rollback c44b3a5), limit 50/day. Owner installs it after the Dec 13 queue. Pending runner-update bundle + Java-crash notes: project-notes archive.
  The set-aside runner SOP draft: `docs/pc-runner-sop.md` (apply when the runner passes its audit).
- **Report Card Dec 13 (PC, fa9fd08, USPS first + Data Matrix Repair speed):** all-on 90/108 (45/45; was 89), rank 0.951 (was 0.934), 15.4 s/scan (was 18.0), no confident-wrong. Every tool stays: Data Matrix Repair off breaks 0032 x2 (-8% time); Damaged Barcode Solver, Closer Digit Crop off lower rank only; Adaptive Burst off +28% time; Curved Digit Bands, Number Line Early Stop, First Two Digit Finder, Shipper Digit Patterns ties. UPS stops still 12 (6 labels x 2: no USPS barcode read in 3 frames; by design). Barcode Repair Model: not built (122 archived Damaged Barcode Crops: right 64 = ZXing 44 + solver 20; on all 57 misses the truth is not in the top 10 and wrong reads miss most digits). Follow-ups (74fcf98): Label Corner Finder extra frame On = TIE (no fixes/breaks, -1% time) -> stays OFF (re-test Dec 14 with Tiny: TIE again, 90/108 both, +4% time); PP-OCRv6 Small = TIE, rank 0.954, -16% time; PP-OCRv6 Tiny = TIE, rank 0.956, -60% time (6.2 s/scan), no confident-wrong -> wins by rule 4. SHIPPED Dec 14 (owner OK): `training/convert_ppocr.py v6-tiny` -> models/ppocr/{rec,det}.tflite + dict.txt (rec max diff 4e-5, det 5e-3 vs ONNX); desktop tests default to Tiny (LR_PPOCR5=1 or PpocrModels.useV5() = old reader, ReportCardPpocrV5Test); smoke test 17/20 both (geo mean 40% vs 46%). Check phone stage times in the next export.
- **USPS first (Dec 12, owner):** scan order = live preview USPS barcode (User Mode: LiveConfirm, ML Kit on preview frames;
  2 frames agree or Data Matrix once -> those frames go to the scan, no burst) -> fast decoders, USPS before UPS -> UPS stop only
  after 3 frames and only if no USPS barcode was read at all (was: 2 UPS reads, beat readable USPS on 4 of 6 UPS stops) -> printed
  USPS -> printed UPS -> slow repairs. Judge on the next Report Card (UPS stops should drop to ~2; time per clean label).
- **Phone heat log + Digit Crop trim (Dec 12, owner):** each Developer Mode report entry has a "phone start: ...; end: ..." line (heat
  status, headroom, free/app memory, speed level; DeviceState.kt). Check after the next export whether late scans in a run slow with heat;
  only then make ScanSpeed react to heat. Digit Crops: on a shipper already in the data, digits every reader read at 99%+ are left out
  (5 and 7 always kept; new shippers keep all). Expect well under half the Digit Crops per export.
- **Early Website Check (Dec 12, owner):** User Mode with automatic look-ups: as soon as a number is sure mid-scan (ranked top >= 90% on 2 checkpoints in a row
  or a barcode read once with a valid check digit; `Options.onLeader`, once per number) it is looked up on USPS.com while the scan runs.
  USPS knows it -> scan cancelled, number printed; not known / no answer -> scan continues (next sure number tried; the end-of-scan
  look-up waits while one is open). Check in the next export: time to answer on clean-ish labels, no wrong takes.
- **Auto-take rule (Dec 12, owner: picker only as a last resort, popup unchanged):** `usps/AutoTake.kt`, every website check.
  05641 check on every look-up: a real package whose page shows ZIPs but not 05641 is never taken without asking (unless sure
  without the website); a page with no ZIP changes nothing. End of scan: one real (not elsewhere) -> taken; ties: sure, label ZIP,
  05641; else picker. Mid-scan (tightened Dec 12): only the top guess after leading at 90%+ on 2 checkpoints in a row, or a
  barcode read once with a valid check digit; taken only if the only real one and not elsewhere; never the picker mid-scan.
  once-read barcodes not backed by the printed number get a website check (fullDecodeOnce, red note, not training truth). 0164 fixed (clearWhole22).
  UPS on/off Report Card: PC skipped all 4 jobs (no ups.list on the PC: runner must send it); container run partial (all-on 26/38, 117.6 s).
- **UPS Report Card (Dec 13, PC, 38 UPS photos x 2 seeds):** all-on 27/38 right (11 never listed), 105 s/scan. Every off is a TIE
  (no fixes/breaks); UPS Barcode Repair off -25% time -> OFF (LR_UPS_REPAIR=1 to re-test on damaged UPS barcodes); Burst Fusion,
  Shipper Patterns stay on. The 11 "not listed" were right USPS answers (Ground Saver / dual-number labels, e.g. 0039); report_card.py now counts them as "USPS answer" (233bfb7).
- **Label Corner Finder (Dec 13, `image/LabelCorners.kt`, not wired in):** paper mask -> hull -> corner-by-corner area fit (rough outline),
  then Edge Fit (800 px, 48 normals per side, strongest bright-to-dark step that doesn't turn bright again = paper edge, not a printed rule;
  RANSAC line). Outline the old rules accept: refined by the found lines (faint side keeps its rough line; refined shape broken -> rough kept).
  Outline they reject (runs off photo, 92% match, bent): taken only if all 4 lines are found (>= 55%). Self-check on the warp: print >= 2%,
  rows within 2.5 deg. Label Shape Fit (Dec 13, owner: no hard ratio): an outline whose long/short matches no KNOWN_SHAPES (1.31-2.0,
  from eye-checked whole-label warps, either way round; add new ones from new whole-label photos) tries each side x each known shape,
  keeps the fit whose moved side finds the paper edge (>= 55%), else refused. Eye check (200 photos, 11 app screenshots removed from the
  private repo Dec 13): 39 warped, 39 right, 0 wrong (was 38/6: 3 wrong now refused, 1 rule stop fixed 1.01 -> 1.53). ~120 ms/photo.
  Border Rescue (Dec 13, RESCUE): rejected outline with 1 weak side -> that side slid parallel to its opposite, farthest place with
  border >= max(55%, 0.8 x best) (nearest-best stopped at printed rules); 0 weak after a 2nd Edge Fit -> taken. 200 photos: 39 -> 68
  warps (whole level 29 -> 52, whole tilted 3 -> 5 of 19; rest low-contrast/curved/other paper touching); of the 29 new: 23 good,
  4 minor, 2 stop at a printed rule (exp9 083732, batch1_l05; brightness beyond the side can't tell them from white mailers, tried).
  WarpReadTest (37 warped, true number): ZXing 19 -> 20 photos (11 only on the warp), rank 1 35 -> 36 (one 36% -> 97%), none worse.
  TornLabelTest (12 labels x 7 erasures): 74/84 warped; corners/chunks: 57 whole label framed across the gap, 16 small trims (no
  number/barcode lost), 1 bad (chunk_top cut at a rule), crumpled-on-plastic label refused. Missing strip: frames what's left.
  Curved Edge Fit (Dec 13, CURVES, OFF): parabola per side + Coons warp; eye check 16/18 same, 1 better, 1 worse, outlines it changes
  1 good lost / 3 bad added (box folds) -> off; kept for bottles/tubes. Truth audit (TruthAuditTest, 208 truths): 0 bad check digits,
  1 truncated truth fixed, 0 barcode conflicts; 5 non-photo images removed from photos.list. Honest value: small (rank 1 +1 of 37);
  worth it only as a gated extra frame on unsure scans, proven by a Report Card on/off.
  Next: text/barcode-line mesh, box-fold split; wire in as an extra frame (never replacing the photo)
  behind a switch; Report Card on/off.
- **UPS sticker camera (Dec 12):** reader itself is fine on photos (UpsStickerReadTest: 26/31 archived photos with proven 1Z, 1 wrong
  at 80% (B/8), 4 none); the "refuses" was the camera: Take sticker photo waited for the paper check. Now always enabled; UPS Live
  Confirm (`ups/UpsLiveConfirm.kt`: same valid 1Z exact on 2 preview frames, or 3+ fused) answers with no photo; still photo tried at
  all 4 quarter turns; overlay: 1Z line green "1Z OK", "Reading 1Z ..." text. Labels: number seen but no barcode -> Capture anyway
  after 3 s (was 8). Check in the next export: sticker answers, any wrong live 1Z.
- **Collect UPS Stickers (Dec 13, owner):** Developer Mode Settings -> Open: sticker camera, then review (reader + live answers, 1Z field
  with check digit, tags: on top of another label / damaged / wrinkled / different layout / faded / glare / partly covered, note).
  Keeps per sticker: original JPEG, reader input, every reader pass per quarter turn (all lines, boxes, per-character confidences and
  alternatives), the last 8 live frames + every live read with guide state, UPS Character Crops (checked 1Z only), meta. Exported then
  deleted. Owner: 100 stickers before training is too many: judge a UPS sticker reader / layout learning at ~30-50 checked stickers.
- **UPS sticker prompt (Dec 11):** shows below 90% USPS sureness (was 96%; owner).
- **Developer Mode = User Mode flow (Dec 11):** automatic USPS and UPS look-ups, clean reads go straight to the barcode screen
  (confirmClean records the number once, no double saving), still saves every training record; UPS number edit/save and UPS type-in
  card (UPS signs but no number). Dev keeps deeper scan budgets than User Mode.
- **0139 partial reads (Dec 11):** learn step places split number-line chunks (6-digit runs unique in the proven number) so
  chunked labels give Digit Crops; recognition unchanged. Check 0139-like labels yield Digit Crops in the next export.
- **Bad Barcode (Dec 11):** UPS-named USPS number unknown to USPS -> returned with RESULT_BAD_BARCODE, red screen note only.
- **Dec 11 bug batch (shipped together):** 26-digit wrap, UPS sticker screen, Digit 10 picker boxes, dead progress screen +
  Scanning Notification (foreground service, 8fa6f3c). Plain sticker photo received (private photos/direct/2026-12-11, test ownersPlainSticker); owner dropped the Digit 10 and Bad Barcode follow-ups.
- **UPS tools (Dec 12, 72ccaf7):** UPS Shipper Patterns (`ups/UpsPatterns.kt`: 26 known shipper codes, lookalike letters B/8 S/5 Z/2
  D/0 J/Y fixed toward known shippers) and UPS Barcode Repair (`ups/UpsBarcodeRepair.kt`: Code 128 measuring in the UPS zone,
  beam search under 1Z check digit + Code 128 checksum, used only when no reader decodes the 1Z barcode, >= 90%). Dec 12 (1a5f119, e9e0f45): UPS zones in
  LearnedLayout (MaxiCode + 1Z text/barcode), in-app UPS Character Cropper (Developer Mode, proven 1Z only -> ups_crops/ in the export),
  UPS Burst Fusion (`ups/UpsBurstFusion.kt`: per-position vote over 3+ frames, check digit, <= 1 contested swap). Next: a UPS-truth
  photo set (archived photos with proven 1Z numbers) to judge all UPS tools on/off; check ups_crops/ in the next export.
- **Bar Straightener (Dec 14, owner's idea, `barcode/BarStraightener.kt`, OFF, LR_BAR_STRAIGHT=1):** reads each bar along its own slant
  (median over the bar band, 61 slants, per-part pick), redraws an upright barcode for the full decoders. 122 archived Damaged Barcode Crops:
  ZXing 47 vs 41 on the bars crop (6 new), 0 wrong reads; 2-frame scan off/on identical (75/122, every crop same), +7% time -> stays off.
  Re-test only on new barcode damage kinds (bent/curled labels) or a Report Card if barcode reading changes.
- **Open owner questions:** none. Damaged Barcode Solver archive check (Dec 12): 122 unique Barcode Crops, 64 right, 53 wrong (all
  sureness <= 0.45, never taken), 4 none; 1 confident-wrong is a mislabelled archive example (20261123-1608_00007869300239206384: truth is a
  20-digit non-USPS barcode; the Data Matrix's 92419902712015573045376156 is likely right).
- **Edge Case Pass (Dec 12, done):** website (hard-block pages, offline/SSL errors, unsure page reads, timeouts mid-scan -> scan goes on;
  UPS link must be a USPS number), Back mid-scan = stop the early check, rotation keeps the page, stale early offers dropped (scanGen),
  out-of-memory message, barcode taken without a USPS look-up only when the printed number agrees (textConfirms) and it isn't a 20-digit
  non-9 number (looksForeign) or contested, UPS stop counts frames not readers, mid-scan auto-take needs 05641 or sure (no-ZIP pages wait
  for the end), camera unavailable/denied-for-good handled, UPS repair guarded. Not done (low value): ImpbParser sliding windows, A2 watchdog.
- **Data Matrix Repair speed (6701803):** runs after all fast readers on tile crops, stops once another frame confirms. Check phone
  stage times in the next export and on/off in the next Report Card.
- **To do (owner, Dec 12): Edge Case Pass.** Hunt edge cases that could badly stump, break, hang or make the app act weird
  (code read + red-team agents + odd inputs: blank/huge/rotated photos, no camera/network, process death mid-scan, two labels in
  one photo, damaged everything, website timeouts, rapid taps). Report to the owner: findings + proposed fixes, bullets, fewest words.
- **Plan order:** speed work, Data Matrix Repair first (owner, Dec 11: 37% of phone stage time, median 12 s, worst 301 s; run it only after faster readers fail, stop early once confirmed; it keeps 0032, so speed only, no accuracy loss; recheck on/off in the next Report Card); Digit Cropper fixes; perspective correction + layout tool; Barcode Repair Model vs
  Damaged Barcode Solver; newer PaddleOCR; UPS Digit Reader (teach current Digit Reader UPS print, judged on damaged exam; first check
  archived photos for UPS numbers). Later: kiosk; last: live scan visuals. DROPPED (don't
  propose): whole-line digit model, "digit with neighbours" model.
