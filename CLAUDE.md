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

## Known state / pending (update as things change; full details: `docs/project-notes.md`)
- **Digit model (Dec 6, PC run):** OLD recipe (CV: OLD 99.31%, SCAN 99.51% = within seed noise 99.61%),
  all 2,068 real crops, 7 epochs; val 98.57%, damaged exam 97.17%. Exam photos (exam model): 30/39, no new
  confident-wrong. Rerun the SCAN trial when crops/exam grow (owner believes scan lines help).
- **Region detector off; restore frozen.** Real region samples rebuilt Dec 6 (44 train photos; barcode masks
  fixed: ZXing's box was a 1 px line). Real-photo-trained candidate (job 39a3c8): held-out IoU much better
  (barcode .69 vs .47, number line .80 vs .48) but keep-or-drop on 39 exam photos x 2 seeds: fixed 0, broke 0,
  ~12% slower, and one label already wrong at 89% read wrong at 98% (seed 2) -> rule 1 + tie-on-speed: DROPPED
  (stays off). It may earn its way back once the layout work uses its areas (it isn't wired to help much yet).
- **Names that say what a job does (owner, Dec 6)**, used in reports and the runner window: Code Check (for bugs)
  (core-test); Quick Phone Simulation (checking if updates broke anything) (QuickScanTest; replaces the 20-label phone-like smoke test); Report Card (checks if tools and models pass the class)
  (bench); Mark Where The Barcode And Number Are On Your Photos (real-regions); Scan Your Photos: How Many
  Right, And How Long Each Step Takes (StageTimingTest); Burst Test (determining how many frames is necessary)
  (FrameValueTest); Check The Digit Crops (RealCropsTest); Digit Reader Model Training Method Test
  (digits-cv; folds = Quiz Rounds, epochs = Study Passes); Model Training (train);
  Teach The App To Find The Barcode And Number (train-regions-real; region finder = Layout Guess Model).
- **Plain tool names (owner, Dec 6; reports to the owner use these, code keeps its names):** digit
  classifier = Digit Reader Model; PaddleOCR = PaddleOCR Text Reader; region detector = Layout Guess Model; restore =
  Smudge Cleaner Model; self templates = Same-Label Digit Matcher; crops = Digit Crops (made by the Digit cropper); ZXing =
  ZXing Barcode Reader; Code128Partial + barcode measuring = Damaged Barcode Solver (one tool; measuring is its first step); DataMatrix rescue =
  Data Matrix Repair; learned barcode positions = Learned Barcode Positions (only where the barcode sits, per design); damaged-barcode reader = Barcode
  Repair Model; layout families = Mailer ID Label Sorting (sorts labels into design groups; remembers nothing itself); exact digit slots = Digit Position Map; postage cues = First 2-Digit Finder
  (from context clues); shipper prefixes = Shipper Digit Patterns (a list of each shipper's usual number starts); fusion = Label Rescue Sherlock (in chat with the owner: "Label Rescue Sherlock (Model)"; elsewhere without "(Model)"); confidence checker = Sureness
  Double-Check Model; frame stacking = Burst Merger (planned: built and tested only once real bursts are collected). Rule (owner): anything we train ends in "model"; Label Rescue Sherlock IS a model: its source weights
  are fitted on real labels (training/fit_fusion.py) and used on every scan; refit them after each Model Training.
- **Frame-value test (Dec 6, 39 exam photos):** 2/4/8/14 frames -> 31/31/31/30 right, mean 4.7/4.3/6.6/8.4 s.
  Adaptive shorter burst (~4 frames, more only on disagreement) goes into the speed work.
- **Withdrawn, rerun overnight:** full exam bench (`bench` BENCH=modes, PHOTO_SET=exam, exam model).
- **PC runner:** INSTALLED Dec 7: pin commit c44b3a5 (runner files fbc2f83: window layout fixes, "sliver" recipe; installer SHA-256
  dd940aba...; Windows test passed). Dec 7 run at 206db5b: only All On (e4ca05), Digit Cropper (4f28cd),
  Off Same-Label Digit Matcher (eb6261); the other 9 cancelled. **Owner (Dec 7): no routine 12-hour full Report Card (CPU at 100%);
  run it only when called for (after a retrain or a big recognition change), otherwise only the jobs that answer an open question.
  Photo jobs can't go to GitHub (private photos).** Before: pin 2902ec8 (runner files 0832f5e, rootfs-331). Rollback = the 2902ec8 line. Has: one window (mutex + installer closes old copies), a stop applies only to its
  job, RUNNER/BOX lines in results, portrait live panels, profile-timing fix (installer waits for LRBox's first run).
  Third JVM crash Dec 7 (Digit Crop job 4f28cd: SIGSEGV jumping to a garbage address, no Java frame). Crash report now also prints
  the stack, register-to-memory mapping, last JIT compiles/deopts, memory/CPU, and the JIT log tail (build/crash/jit.log).
  If it repeats in dp: exclude OcrInterpreter.dp from C2 in the test JVM; if crashes stay random: PC memory test.
  Next runner update: cancelled/refused jobs shouldn't count toward the daily limit of 50 (Dec 7: 9 cancels used up the day,
  the runner sat at "Waiting for jobs" until the PC's midnight). Also: when the limit stops it, the window keeps the last job's title and "Running for" clock (looked hung, Dec 7); show "Daily limit reached, resumes at midnight" instead. Keep Java crash reports (hs_err) in results (box image change). Two JVM crashes before (Dec 6
  bench c62ab3, Sureness 321e4a: C2 SIGSEGV in OcrInterpreter.dp): Java bug or PC memory; watch for more.
  v10 leftovers and history: DESIGN.md, REVIEW-TODO.md, project-notes.
- **Efficiency checkpoints (owner, Dec 6): a process review after every milestone below**, not only after
  intakes: time per step, tokens (tools/token_audit.py), re-dos, waits on the owner, jobs that could have
  run on the PC/GitHub in parallel; a fresh agent reviews the notes; adopted changes go into this file.
  Never trade accuracy. Checkpoints: (E1) after runner v10 is installed (job batching/fast start
  measured: real time saved per job); (E2) after the region finder decision (training-to-decision loop);
  (E3) after each plan item (confidence checker, shipper hints, Barcode Repair Model, each Friday piece);
  **Test cost (owner, Dec 6: photo tests take far too long):** review at E2 for need and speed. Ideas:
  scan photos in parallel (StageTimingTest runs one photo at a time; phone-like runs 7), reuse the
  "off" baseline for the same commit/models/seed instead of rerunning it per candidate, second seed only
  when the first is close, stop early once the result can't change the decision.
  (E4) after the next export intake (with the intake script); (E5) weekly token audit; (E6) monthly:
  the whole SOP and this file (drop dead steps, merge duplicates, trim).
- **Dec 6 night state:** on-tests: Smudge Cleaner Model On and Layout Guess Model On both stay off (tie+slower; new
  confident-wrong 0031/s2). Pending PC: Sureness+Sherlock data (34427c; fit_sureness.py + fit_fusion.py on its
  sureness-data/sherlock-data csv; Sherlock was NOT refit after the Dec 6 retrain), All On + Learned Barcode Positions On
  (138543, 6a9216), Digit Cropper plain vs curved (42e363, 1bc869). Curved digit bands (PaddleLineRecognizer.CURVED_BAND,
  off): photo 154838 24/26 bad Digit Crops -> 6; switch on only if the PC pair says so. Then: 91 missing digits in the
  Digit Cropper score; slow-label watchdog (CaseParallel, SLOW CASE lines) explains any hang.
- **Dec 7 results:** Learned Barcode Positions On LOSES (new confident-wrong 0031/s2, -1% time) -> stays off. Sureness
  Double-Check Model fitted and SHIPPED (job 34427c, 186 scans: exam wrong at >= 90% 3 -> 0, all photos 13 -> 10; cost:
  more right answers shown below 90%). Label Rescue Sherlock refit: tie (digit accuracy 92.7% both, log-loss .44 -> .39,
  seeds of one label not held out together) -> weights unchanged. Curved digit bands SWITCHED ON (PC pair 42e363/1bc869,
  26 exam labels: failed Digit Crops 177 -> 60, clean labels 10 -> 14, 7 better, 0 worse; LR_NO_CURVED_BAND turns it off).
  CONFIRMED Dec 7 (same commit fe1df05, b43a31 vs 067d05): curved off = same answers, no confident-wrong, 7% slower -> stays ON.
  Earlier cross-commit All On check (13c803 vs 138543, also has the new Sureness weights): broke 0098/s1 (quick read -> nothing),
  0069/s2 wrong 76% -> 96% (0069 was already 100% wrong on s1; its rank improved 16/19 -> 5/15). Not same-batch, so the
  decider is the same-commit pair ReportCardAllOnTest vs ReportCardOffCurvedDigitBandsTest; if curved LOSES there, switch it off.
  Report Card tie-breakers to add (owner Q, Dec 7): rank of the true number (top-3 share, rank score) next to top-1; Digit Cropper
  score by the model's sureness of the true digit; runner window to split Right / In The List / UPS stop / Wrong. Still failing: 3 read as 8 (0114/0136/0140), 0139 0 Digit Crops.
- **3s read as 8, 5s as 6 (Dec 7, solved cause):** the model inputs are clean open 3s/5s (flagged sheet 448752), so not the
  cutting. SheetInputsTest (SHEET=<flagged png>; REALCROPS=1): the SHIPPED model reads them right (19/21), the EXAM model reads
  them all 8/6 at up to 0.99. The exam model is fine on real exam Digit Crops (3s 63/67, 5s 48/51, 8s 44/44) and on train ones
  (all right). CORRECTION after looking (Dec 7): the 4 labels (0007=20261121-170327, 0114=dmreal_x_9ce30e48, 0136=20261204-154536,
  0140=20261204-155058) use the ordinary USPS number print, NOT a special bold font. Real phone Digit Crops of exam labels read fine,
  so the likely gap is the test's own frames (PhotoKit.burst on full photos) vs phone frames, or these labels' sharpness/size.
  Side-by-side (Dec 7): it is REAL, not a test quirk: the exam model also reads the Yeti label's own phone Digit Crops
  (real_crops 92612909887677571510532837_21_3 / _24_3) as 8 at 0.98-1.00. These labels' digits are tightly spaced: their 3s carry a
  dark sliver of the left neighbour at the crop's left edge (a 3 + left stroke = 8; a 5 + left stroke = 6); the typical real 3 is
  centred and clean. Fix to try: training augmentation that adds neighbour slivers at the left/right edges (and/or tighter
  neighbour blanking in CharCrop.extract), blind eye test of ~100 augmented examples, retrain, judge with the exam model on
  these labels + CV + damaged exam. DONE Dec 7: recipe "sliver" (cv_digits.sliver_copies: one copy of each real crop with a 2-5 px
  neighbour sliver in the paper margin, half weight); blind eye test 100/100 right (3 marked slightly ambiguous, still right);
  digits-cv old1,old2,sliver1 on GitHub (only_if_win). RESULT (run 47734056882): OLD 99.76% vs sliver 99.61% (90% range -0.49..+0.14, seed noise 0.34),
  log-loss .0123 vs .0141, damaged exam 97.4 vs 97.0 -> OLD kept, nothing trained. Sliver fixed the Yeti shipper 909887677 (95.8 -> 100)
  and 902673388 but lost 904245500 (100 -> 86.4) and 207626. Next try: neighbour blanking in CharCrop.extract (cutting side). Runner Helper/pcjob accept "sliver" from install 2 (Dec 7).
- **Edge case: labels over a box corner (owner, Dec 7; taken on purpose):** bend + perspective + hidden part. Reference pair,
  same package/number: 20261204-155039 (exam 0139: 0 Digit Crops; small crowded number line, ~18 px digits, tight between the
  barcode and the ruled line/REF line) vs 20261204-155058 (0140: all 26 cut with curved bands). CAUSE (Dec 7, OnePhotoTest): the
  Text Reader splits the number line into chunks ("2909 8876 7757", "9261 2909 8876 77571610" missing "5328 37", "1 2909 8876 7757");
  no read has the full IMPB_26 format, and locations only come from reads of the decoded format (RecoveryPipeline ~l.485) -> 0.
  Fixes: (1) join collinear number-like chunks (same height, aligned, small gap) before interpreting (recognition: keep-or-drop on
  the PC); (2) when the barcode proved the number, map partial reads into it by matching digit runs, so their Digit Crops count.
- **Flattened Number Line (Dec 7, owner chose it over joining chunks):** core image/BarcodeFlatten.kt: per column the
  longest dark run at the best lean (bars lean under perspective) -> bar tops/bottoms -> straight line unless a curve fits
  clearly better -> strip under the bars (0.32 bar heights), scaled by local bar height, resampled flat; read by both text
  readers as one line (RecoveryPipeline FLATTEN, off; LR_FLATTEN; reads carry no digit boxes). FlattenTest (FLAT_PHOTOS=...):
  0139, 0140 and 170327 all read the full right number from the strip (0139 had no full read before). Keep-or-drop: PC pair
  ReportCardAllOnTest vs ReportCardOnFlattenedNumberLineTest: RESULT Dec 7 (4960d2 vs c1679c, commit b6d1408): TIE, fixed 0, broke 0,
  rank score .965 both, +2% time -> stays OFF. It never got a chance: 0139 ends as a UPS stop in the Report Card on both seeds.
  Retest on photos where it matters (no UPS stop, number line not fully read) before judging it again. Next if kept: map strip boxes back exactly (per column) so
  its reads give Digit Crops; capture hint for labels over an edge.
- **Whole-label perspective correction (owner, Dec 7; in the plan, layout work):** before any cutting or reading, find the
  label's four corners (label outline; fallback: long printed lines + barcode bars give the perspective; else no warp) and
  warp the label to a rectangle (homography). Then the Flattened Number Line on top for bends a flat warp can't fix. Gains:
  upright same-size digits, fixed positions per design (Learned Barcode Positions, Digit Position Map, design groups),
  straight-line cutting. Corner finder checked by eye on the owner's photos (boxes drawn); each step its own Report Card on/off.
- **White blanking boxes (owner Q, Dec 7):** 52/171 photos, all older hand-sent sets (dmreal, batch1), none in app exports;
  list: labelrescue-photos/blanked.list. No box covers a known tracking number. To wire: skip them for layout/region
  samples, Learned Barcode Positions, First 2-Digit Finder counts, Data Matrix scoring; drop logo/contact sheets from photos.list.
- **Scoring ideas (owner Qs, Dec 7):** UPS stops count as "UPS stop: correct", unreadable-by-eye labels as "unrecoverable"
  (still checked for confident-wrong); single-tool scores only where the tool had a chance; after each training, Claude
  eye-checks the ~100 hardest made-up examples (highest loss) instead of a random 100. report_card.py now prints where the
  true number ended up + a rank score, which settles top-answer ties (owner's OK, Dec 7; rule 4).
- **Edited-copy reads for unsure digits (owner Q, Dec 7; DigitTtaTest, TTA=1, exam model):** under 90% sure, average the model over
  1 px shifts, thinner/thicker strokes and a contrast boost. Real exam Digit Crops 613 -> 615/622 (fixed one 3-read-as-8 and a 5),
  damaged exam 100 -> 99/106, confident-wrong unchanged (3 / 0). Net +1 of 728 = noise -> not wired. The text readers already
  read CLAHE/sharpen/threshold/upscaled copies of each frame.
- **Done Dec 7 without a runner update:** Java crash reports (mltools test JVM -XX:ErrorFile=build/crash, finalizer prints
  "JAVA CRASH REPORT" into the job log); shorter panel titles; Report Card live counts split Right / In the list / UPS stop /
  Wrong; median time over scans without a clean barcode read (clean reads take ~0.1 s, so the old median was 0.1 s).
- **Runner window fixes (Dec 7, Dashboard.ps1, needs install):** right column laid out from the real window size (button,
  log, history no longer cut at high display scaling), history columns fit (no sideways scroll; full row as tooltip), dark
  scrollbars (SetWindowTheme DarkMode_Explorer).
- **Step 10 review of the Dec 4 intake (fresh agent, Dec 6):** intake ~40 min, no owner waits. Adopt: compact BEFORE an
  intake when the context is large; core tests before any long photo test, one commit at the end; widen the intake
  script to Digit Crop sheets/thumbnails/re-cut list (Claude still looks at every Digit Crop); write deep cause hunts
  into this file and ship first; install zxing-cpp in the setup script. The Dec 5 "19:05" bug report WAS archived
  (exports/bugreports/20261205-1405.txt; 19:05 was the chat time).
- **Report Card on/off results (Dec 6, commit 742bcab, 38 exam photos x 2 seeds; all-on 61/64 USPS scans right + 12 UPS-stop):**
  off -> Damaged Barcode Solver LOSES (new confident-wrong 0069/s2, broke 0031/s1); Data Matrix Repair LOSES (0032 lost on
  both seeds); Shipper Digit Patterns LOSES (new confident-wrong 0031/s2); Same-Label Digit Matcher and First 2-Digit Finder:
  no difference (matcher: retire candidate per owner's rule; confirm on more photos). Dec 7 (e4ca05 vs eb6261): no difference again
  -> Same-Label Digit Matcher RETIRED (off by default, LR_SELF turns it on; ReportCardOnSameLabelDigitMatcherTest retests it). On-tests (Learned Barcode Positions,
  Smudge Cleaner Model, Layout Guess Model) + Digit Cropper requeue after the runner install. report_card.py now counts a
  label changed on every seed as real (not noise) and treats < 5% time differences as same speed.
- **Report Card on/off built (Dec 6):** photo-test classes ReportCardAllOnTest (baseline), ReportCardOff{SameLabelDigitMatcher,
  DamagedBarcodeSolver,DataMatrixRepair,FirstTwoDigitFinder,ShipperDigitPatterns}Test, ReportCardOn{LearnedBarcodePositions,
  SmudgeCleanerModel,LayoutGuessModel}Test (exam photos, seeds 1+2, parallel), ReportCardSpeedTest (quick-scan set, one at
  a time, median of 3; replaces StageTimingTest), ReportCardDigitCropperTest (was RealCropsTest; missing digits fail;
  flagged sheet). Switches: LR_NO_SOLVER, LR_NO_CUES, LR_NO_PREFIXES (+ old LR_NO_SELF, LR_NO_DM_RESCUE). Verdicts:
  `python3 -I tools/report_card.py <all-on csv> <tool csvs>` (same commit/batch only).
- **Report Card upgrade (owner OK, Dec 6; after the runner install):** ToolBenchTest covers EVERY tool and model:
  each scored alone where meaningful + an on/off full scan each (exam photos, 2 seeds, keep-or-drop rule applied),
  runnable in pieces by tool name, scores saved with change since last run. Today it only scores digits, crops,
  text reader, barcode, square code, sign clues + User/Developer Mode scans (no on/off). SOP change with it: each
  export runs only the parts its new data touches; the whole Report Card overnight after a retrain/big tool change
  and monthly (switched-off tools' second chance); quick phone simulation after every code change.
- **Region samples vs the layout tool (owner OK, Dec 6):** RealRegionsTest only keeps photos where the barcode
  decoded AND the number line was found (intact labels only), so the Layout Guess Model never practises on damage. Don't
  fix that in RealRegionsTest: build the layout tool first, let it produce the region samples (it knows each design,
  damaged ones too), then the Report Card decides if the Layout Guess Model still earns its place (unknown designs, heavy
  damage, skew); if not, retire both the samples and the Layout Guess Model.
  Timing (owner, Dec 6): this relevance test runs only once everything else is updated and run.
- **StageTimingTest folded into the Report Card (owner OK, Dec 6):** no separate test. Its accuracy part is already
  the Report Card's full scans (and the quick phone simulation); its on/off checks move there too; its step timing
  becomes the Report Card's "speed" section (fixed ~12 photos, one at a time, runnable alone). Retire it after.
- **RealCropsTest merged into the Report Card (owner OK, Dec 6):** it only checks the app's Digit Cropper (cuts
  nothing itself), so it becomes the Report Card's real-photo digit-cutter score. Improvements with it: missing
  digits count as failures; damaged proven labels too (true digit boxes from the layout tool); a sheet of flagged
  Digit Crops for a quick eye check. Owner's guide: any test that only grades a tool belongs in the Report Card.
  Then (owner, Dec 6): once that new data is in (damaged labels + missing digits scored), fix the Digit Cropper's
  failures it shows, judged by the same score (and the keep-or-drop rule).
- **digits-cv improvements (owner OK, Dec 6):** run only for a genuinely new recipe (or a big crop increase), else
  train straight with the current recipe; count the damaged-digit exam in the decision; stop early once the
  remaining Quiz Rounds can't change the winner. Stays part of teaching (judges how to teach, not a tool).
- **Model Training = the one teaching job (owner OK, Dec 6):** fold train-regions-real into "train" as an option
  (teach the Layout Guess Model on real photos); jobs pick which models to teach (only those whose data
  or method changed); its made-up-label check stays a "nothing broke" guard, keep-or-drop goes to the Report Card.
- **Same-Label Digit Matcher (self templates) keep-or-retire (owner, Dec 6):** never measured alone; the Report Card
  scores it on/off (keep-or-drop rule). Retire it unless it makes a difference worth keeping. If kept, it takes digit
  positions from the Digit Position Map once that exists, instead of its own spacing guess.
- **Damaged Barcode Solver vs Barcode Repair Model (owner, Dec 6):** Bar measurer merged into the solver (it was the
  solver's own measuring step). Later: test the solver alongside the Barcode Repair Model (how often the solver fails
  where a model could win; on/off in the Report Card) and decide from there: build the model or not, and whether
  the model's reads feed the solver's puzzle step.
- **Real burst collection BUILT (Dec 6, data/BurstSamples.kt; switch in Developer Mode settings; JPEG q93, first 5 kept also PNG;
  exported under burst_samples/<kind>_<scan>/ with meta.txt, then deleted from the phone; counts kept in prefs):** Developer Mode switch "Collect burst samples" saves each
  scan's 14 frames (JPEG q~92-95; 5 scans also lossless to prove compression harmless). Auto-sorts by scan difficulty:
  30 damaged (barcode failed / number recovered) + 10 perfect (clean early decode); kept only once the number is
  confirmed; turns itself off for good when full. Exports -> private repo only. Then the burst test (FrameValueTest)
  reruns on real frames; retire it once the adaptive burst ships (the Report Card judges that as a tool).
- **Plan order:** confidence checker; shipper-hints on/off benchmark; damaged-barcode reader (PC job,
  private photos, real damaged = exam); Friday speed + layout work (project-notes: barcode work only over
  missing digits, read while capturing, exact digit slots per design incl. camera skew, reverse lookup,
  early shipper starts, frame stacking); line reader only if cutting still weak; newer PaddleOCR try.
  Known problems: 11/100 + 7/39 User Mode scans over 60 s (text reading); crop bug photo 20261204-154838; slow
  intact Target labels (project-notes); clean 3s read as 8 / 5s as 6 by the exam Digit Reader Model on photo
  20261121-170327 (Digit Cropper score, Dec 6: check the classify path vs training crops).
  **Photo numbers fixed Dec 6:** 6 photos carried another scan's number (incl. the old "9361289684070570705205
  confidently wrong" case and 20261201-121100: the app was right), 3 blanks filled, export4_sheet blanked (a sheet
  of 11 labels). Check: every photo's number vs its own scan's REAL NUMBER (101 photos have no report: check them
  against confident decodes from the Report Card).
- **Export-work speed to-dos (owner):** one intake script for SOP steps 1-3; PC runner runs the per-export
  tests; batch small exports; compact (not new sessions) with CLAUDE.md current; crops keep full attention.
  Merge `tools/pc-runner/SOP-PC-RUNNER.md` into the SOP.
- **To look into (owner):** GitHub vs PC speed per job kind; GitHub and PC in parallel; several boxes at
  once for small jobs; **anything run on GitHub is copied to the PC's results folder as if run there.**
- App features shipped (details in project-notes): in-app USPS/UPS lookup with auto mode; label printing
  (built-in JD-268BT profile); learned barcode positions; learn-mode limits by LayoutFamily; user roles
  built but DORMANT (ROLES_ENABLED = false). USPS API: no (owner, its terms).
- Later: fresh-agent consult on ToolBench results + a 9-sentence summary for the owner; tell the owner
  when it's a good point for the kiosk work (`docs/kiosk-plan.md`).
- **Very last (owner):** phone scan-progress screen gets live visuals like the dashboard mockups (image
  snippets, crops with guesses, frames ticking off) in developer and User Mode; display only.
