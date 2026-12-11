# Label Rescue: instructions for Claude

Read this first in every session. It is how the owner and Claude have worked so far; keep doing it
this way unless the owner says otherwise. (Last major update: Dec 2026.)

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
  and send a push notification.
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
- [ ] Photos/screenshots sent directly in chat -> `photos/direct/<date>/` (+ number if known).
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
- [ ] `./gradlew :core:test` must pass; run PhoneLikeTest (and a quick ToolBenchTest) when recognition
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
      flags table + suggested cases.txt lines) and tools/crop_sheets.py (sheets + off-by-one-slot flag) are next process work;
      step 0: runner idle > 24 h -> tell the owner at intake.
      Habits (adopted Dec 6): batch checks into one command; filter outputs to the lines needed; one
      background waiter per long job, no polling; short replies. Cached re-reads cost ~1/10 of new input.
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
- The damaged exam (training/real_damaged_test, 106 clean digits, 5 labels) counts in the recipe decision (Dec 6:
  NEW may not be worse beyond the exam's seed noise; a real-crop tie goes to NEW only if it reads clearly more of
  it); grow it from exports. `cv_decide.py --can-stop` (exit 10) ends the PC run early after 3+ Quiz Rounds when
  NEW can't win (wired into run-job.sh with the next runner update).
- Model Training picks models: TEACH=digits,regions,restore (default digits); TEACH_REGIONS_REAL=<folder> teaches
  the Layout Guess Model on real photos (replaces train-regions-real; PC wiring with the next runner update).

## Job routing: PC, GitHub or Claude's container (agreed with a fresh reviewer, Dec 6; full table: docs/job-routing.md)
- Photos never on GitHub (incl. TEACH=regions-real). Per job: lowest wait + start-up + run (PC 12 min cold / 1 warm,
  GitHub 3, container 0); Model Training -> GitHub once the PC has > ~15-20 min queued, digits-cv > ~10 min.
- Code Check + builds: GitHub always. Keep-or-drop sets (All On + on/offs + speed): one PC box, never split, never
  the container (its seconds don't count). Whole Report Card = 11 jobs = exactly 12 job-hours: extra same-commit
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

## Known state / pending (short list; the full history and every detail: `docs/project-notes.md`, "Known state archive")
- **Export 20261211-0834 (app 0.1.380, intake Dec 11):** 44 scans, 38 right top answer. +773 Digit Crops (~2,841 real; retrain
  warranted, held for owner answers), damaged exam 131 digits / 6 labels, PostageCues 143 packages (Amazon SurePost 92). Hang fixed
  (7289b95: scan deadline inside barcode batches; Developer Mode Data Matrix repair 45 s/photo). 140958 = UPS Ground Saver + torn USPS:
  0% guess from the torn barcode, 1Z not read (truncated text line) -> UPS Digit Reader plan. 142048 (116 s): digit 16 doubtful after 4
  frames, so all 14 read by design, right at 87%. Digit Cropper: L1 (9202090368442377203324) Digit Crops p13-p18 cut one slot right
  (relabelled; cause -> Digit Cropper fixes). Old stage-timing files list 121100 under a wrong truth (fixed in photos.list 8159a95).
- **Digit model (Dec 6):** OLD recipe, 2,068 real crops; damaged exam 97.17%; exam photos 30/39. Sliver recipe tried Dec 7: OLD kept.
  3s read as 8 / 5s as 6: neighbour blanking TESTED Dec 7 (NeighbourBlankTest, BLANK=1 [EDGE=1]) and dropped: blanking
  separated runs ties on exam Digit Crops (613/622) but hurts the damaged exam (100 -> 99/96, +1 confident-wrong); edge-only thin
  slivers changes nothing (already blanked). The Yeti 3s' dark edge is joined to the digit; the shipped model reads them right
  (2/2), the exam model 8 at 0.98+: a print-style gap, fixed by more labels with this bold print (owner photos), not by cutting.
  Closer Digit Crop (owner, Dec 7): the Digit Reader reads every Digit Crop (straight and straightened curved) cut 1 px closer
  (DigitModel.CLOSER, LR_NO_CLOSER; saved Digit Crops exam 613 -> 619, 0 broke, damaged exam tie). Judged by the PC pair
  ReportCardAllOnTest vs ReportCardOffCloserDigitCropTest; saved training Digit Crops keep the normal cut. PC pair (4d3cacd,
  jobs 1316ce/60eb7f): exam photos TIE (61/76 both, fixed 0, broke 0, rank 0.964 vs 0.965, no confident-wrong, time -1%): kept on
  (Digit Crop gain stands; the photo answers don't change).
- **On:** curved digit bands, Sureness Double-Check Model (shipped Dec 7). **Off/retired:** Layout Guess Model, Smudge Cleaner Model,
  Learned Barcode Positions, Flattened Number Line (tie; retest on photos where the number line isn't fully read, no UPS stop),
  Same-Label Digit Matcher (retired; LR_SELF). Edited-copy reads for unsure digits (DigitTtaTest): noise, not wired.
- **Report Card:** `python3 -I tools/report_card.py [--unrecoverable tools/unrecoverable.list] <all-on csv> <tool csvs>`; prints
  right / in the list / UPS stop / unrecoverable + rank score. Unrecoverable = judged unreadable by eye (look before listing;
  candidates 0069, 0031), still checked for confident-wrong. No routine 12-hour full Report Card (owner): only after a retrain or
  big recognition change; otherwise only jobs answering an open question. Photo jobs never on GitHub.
- **PC runner:** installed pin c44b3a5 (rollback 2902ec8). Daily limit 50 by the PC's date. Next runner update bundle: cancelled/refused
  jobs not counted; window says "Daily limit reached, resumes at midnight" (Dec 7 it kept the last title + clock and looked hung);
  dead-box detection (no CPU/output) before the 1 h limit; keep hs_err in results; cv_decide --can-stop; TEACH_REGIONS_REAL;
  Dashboard name ReportCardOnSameLabelDigitMatcherTest; blanked flag carried to the PC (RealRegionsTest skips blanked.list locally);
  optional CPU-core limit. Java crashes (3 so far): crash report + JIT log in the job log; if dp again exclude OcrInterpreter.dp from C2,
  if random run a PC memory test. Digit Crop test rerun Dec 7 (6c95158, job d4402e, no crash/JIT lines): clean labels 14 -> 18 of 26, digits failed
  60 -> 50 of 575 (flagged 21 -> 11, missing 39 = 0139's 26 + 13); left: 0140's 3s read as 8 (print style), 0139 no Digit Crops.
- **Photo numbers (Dec 7, PhotoNumberCheckTest, PHOTOS=<labelrescue-photos>):** 64 decodable photos all agree with photos.list,
  0 mismatches, every listed number passes its check digit; 106 don't decode (can't be checked this way). 9 logo/sheet entries
  dropped from photos.list (162 lines).
- **Token audit (Dec 7):** 941M tokens, 928M cached re-reads, 3,472 steps, ~267k context per step -> compact sooner, fewer steps.
- **0031 / 0069 (owner, Dec 7):** ambiguous number lines go on tools/unrecoverable.list for digit tools only, never the whole app.
  0031's barcode looks intact apart from creases, yet neither ZXing nor zxing-cpp decodes it (plain, x2, contrast, median) and the
  app still gets it: full scan of 20261201-151249 (ReportCardOnePhotoTest, Dec 7) = rank 1 at 92% (the solver already votes per bar
  over many rows). The Report Card miss was one seed only (s2: ...0600...2133... at 72%, under 90%, so not confident-wrong):
  a borderline label, no barcode fix needed. Next check if it fails again: the second photo 20261201-151916. 0069: done Dec 7 by wiring the Sureness Double-Check Model, which had been fitted
  but never called: 0069 now 56% / 65% (was 93% / 99%), under 76%, so the app offers the UPS number. The app's photo ranking
  and PhotoKit.judge (Report Card top_conf) use the checked percentage from Dec 7 on; earlier results are the raw share.
- **Adaptive Burst (speed, Dec 7):** the Text Reader reads the 4 sharpest frames first; if the ranking is >= 95% and the
  Sureness-checked confidence >= 75%, the other frames wait and are read only if the barcode audit frame disagrees or is < 80%
  (RecoveryPipeline.ADAPTIVE_TEXT, LR_NO_ADAPTIVE; ReportCardOffAdaptiveBurstTest). One sure photo (0049 s1) 122 s -> 61 s, same
  answer; 0069 takes the full path. PC pair (6c95158, jobs f18ec1/f17ce5): exam photos TIE (61/76 both, fixed 0, broke 0,
  rank 0.964 both, no confident-wrong), 17% faster on the PC (13.8 s vs 16.5 s per scan; 0049 101 vs 146 s): KEPT ON.
- **Bad Barcode (owner, Dec 11):** the automatic UPS lookup opens the USPS number UPS names on USPS (TrackActivity.onUpsUsps).
  USPS knows it: returned as before. USPS doesn't (invalid / not in system): returned anyway with RESULT_BAD_BARCODE; the print
  screen shows red "Bad Barcode" / "Arrive at Unit with blue scanner" (screen only; AutoLookup.badBarcode keyed by number).
- **Number Line Early Stop (3fe128f):** PC pair TIE with no effect (excluded from the quick read); verdict to the owner pending.
- **Plan order:** speed work first (adaptive ~4-frame burst; read while capturing; fewer variants; text reading is the slow part,
  scans > 60 s), 0139 partial reads mapped into the proven number, Digit Cropper fixes, whole-label perspective correction + layout
  tool (then region samples), Barcode Repair Model vs Damaged Barcode Solver, newer PaddleOCR. Whole-line digit model and "digit with neighbours" model:
  both DROPPED (owner, Dec 7); don't propose them again.
  UPS Digit Reader (owner, Dec 11): read UPS numbers (1Z + 16 characters, also letters in the shipper part) by Digit Crops.
  Lean: teach the current Digit Reader UPS print (same 0-9; letters as extra classes or a small add-on), judged on the
  damaged exam so USPS reading does not drop; a separate model only if it does. Needs UPS Digit Crops from exports.
  First check whether the already-archived photos (labelrescue-photos) show UPS numbers we can Digit Crop, read and train on.
  Process: efficiency checkpoints E1-E6, intake script, Report Card upgrade, burst samples -> Burst Merger. Later: kiosk
  (`docs/kiosk-plan.md`); very last: live scan-progress visuals on the phone.

## SOP: PC runner (was tools/pc-runner/SOP-PC-RUNNER.md)

**Status:** set aside on Dec 5 at the owner's request. Nothing changes yet. CLAUDE.md's SOP stays in
force until the runner has been installed, has passed its audit, and has finished its first real
job with a correctly signed result. After that, apply the changes below to the SOP in CLAUDE.md and
use the merged version from then on. Until that day, if the runner is offline, use the CLAUDE.md
SOP as written (cloud session and CI).

This draft comes from comparing each step of the CLAUDE.md SOP with what the runner does (DESIGN.md v8).
Job kinds are `core-test`, `phone-like`, `bench`, `real-regions`, `photo-test`, `digits-cv`, `train`
and `train-regions-real`. The limit is 50 jobs a day (a runaway guard). Each job runs at a commit Claude has read.
Results come back signed to the private labelrescue-results repo.

### What stays the same
Claude still does these steps itself, at full attention: reading every record (step 3), the review
of every crop (4), label signs by eye (5), the blind eye tests (6), the fixes (7) and the report
(9). The runner only moves the slow, heavy work off the cloud and CI. The owner's rules are
unchanged: no full photos in the public repo, no loss of accuracy, crops studied one by one.

### Changes, step by step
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

### Also to update when this goes live
- CLAUDE.md "Tests": add each test's job equivalent; desktop runs remain the fallback.
- Friday to-do (2): "PC runner runs PhoneLikeTest/ToolBench/region rebuild per export" is covered
  by this SOP. Mark it done.
- The intake script (Friday to-do (1)) should print the job list it would submit, so step 9's
  budget is visible right away.
- Possible new job kind if re-cuts become frequent: `recut` (CropsFromPhotoTest, returns only 32x32
  digit crops). Any new kind is a runner-file change, so it needs the Windows test and a re-pin.
