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
- User Mode stores nothing, except crash/hang logs (owner, Dec 14: kept in every mode, exportable with the bug-report button; a successful export wipes them all from the phone). Don't decompile ML Kit. The owner declined an OCR-comparison toggle.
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
      --timeout S --out DIR`, `stop <id>`, `ping` (runner awake? answered within ~1 min when idle, after the batch when busy); Report Card = AllOn + 7 Off* + Speed (9 jobs; Number Line Early Stop dropped, audit R4; the 1 h each is only the time LIMIT, real run ~8 min each), one waiter loop over the ids;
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
  NEW can't win (wired into run-job.sh).
- Model Training picks models: TEACH=digits,regions,restore (default digits); TEACH_REGIONS_REAL=<folder> teaches
  the Layout Guess Model on real photos (replaces train-regions-real; PC wiring with the next runner update).

## Job routing: PC, GitHub or Claude's container (agreed with a fresh reviewer, Dec 6; full table: docs/job-routing.md)
- Owner (Dec 12): ALWAYS route by this rule; before any push that starts a job (incl. `[train models]`), check the PC queue
  first and pick the cheapest of container / GitHub / PC. Never default to GitHub by habit.
- Photos never on GitHub (incl. TEACH=regions-real). Per job: lowest wait + start-up + run (PC 2.5-5 min cold / ~25 s warm,
  GitHub 3, container 0); Model Training -> GitHub once the PC has > ~15-20 min queued, digits-cv > ~10 min.
- Code Check + builds: GitHub always. Keep-or-drop sets (All On + on/offs + speed): one PC box, never split, never
  the container (its seconds don't count). Whole Report Card = 9 jobs (~1.2 h real): extra same-commit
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

## Known state / pending (short; full history: `docs/project-notes.md`, "Known state archive", Dec 14 snapshot)
- **Last export 20261211-0834 (app 0.1.380):** 44 scans, 38 right; ~2,929 real Digit Crops; damaged exam 114 digits / 6 labels
  (17 retired to training/exam_retired; exam_guard.py checks both). PostageCues 143 packages. Grow the exam back to 300+ digits.
- **Digit model:** Dec 12 retrain shipped (label-rescue-394; damaged exam 95.4%). Dec 14 UPS recipe (UPS1) did not win -> OLD kept.
- **Reader:** PP-OCRv6 Tiny shipped Dec 14 (TIE, -60% time; LR_PPOCR5=1 = old). Check phone stage times in the next export.
- **Last Report Card (Dec 13, PC):** all-on 90/108, rank 0.951, 15.4 s/scan, no confident-wrong; every on tool stays.
  UPS Report Card: 27/38; UPS Barcode Repair OFF.
- **On:** Curved Digit Bands, Sureness Double-Check Model, Closer Digit Crop, Adaptive Burst, Number Line Early Stop (tally closed),
  Data Matrix Repair (runs after fast readers), UPS Shipper Patterns, UPS Burst Fusion, USPS-first scan order, Early Website Check,
  Auto-take rule (usps/AutoTake.kt). **Off/retired:** Layout Guess Model, Smudge Cleaner Model, Learned Barcode Positions, Flattened
  Number Line, Same-Label Digit Matcher, DigitTta, UPS Barcode Repair, Bar Straightener, Curved Edge Fit, Label Corner Finder extra frame.
- **Check in the next export:** Digit Cropper Score (fix Dec 13), phone heat lines vs late-scan slowdown, Digit Crop trim (< half per
  export), Early Website Check time/no wrong takes, UPS sticker answers, 0139-like labels give Digit Crops, ups_crops/, stage times.
- **Dec 14 tooling:** builds run only on APK-relevant paths (build.yml `paths:`); train_all.sh benchmarks only retrained models
  (BENCH_ONLY; others keep their manifest row); crash/hang logs kept in User Mode too (owner); last 10 problem scans' full logs (redacted; ended badly, slow for this phone, corrected, website disagreed/no answer, unsure top < 50% unconfirmed, same label rescanned < 10 min, app died mid-scan + Android's reason; quick stops and replaced scans not flagged; crashes outlast mild problems; clean scans deleted) kept in every mode; Developer Mode also keeps EVERY scan's full unredacted log (12M chars) in crash_logs/scans/dev until a successful export (400 MB cap), exported once as scan_logs/ (a problem scan's second copy in crash_logs/scans is skipped in that export; ScanHistory.kt, CrashLog.files); a successful export wipes ALL logs from the phone (crash, problem, dev, web test; owner Dec 14), the ZIP itself self-deletes after 10 min; all in the ZIP (crash_logs/, bug_report.txt) and summarised in the bug report; **Report Card: `python3 -I tools/report_card_run.py [--dry-run]`** (pre-flight,
  submit, one waiter, stall watchdog, then report_card.py); DigitMapTest format bug fixed. Efficiency audit: docs/efficiency-audit.md.
- **Live scan view (Dec 14):** ui/LiveScanView.kt (night palette; photo, Number Line, Digit Crops + sureness from
  RecoveryPipeline.live ~600 ms, Step 2 barcodes, website rings, idle motion in every step) + ScanOutro zoom into the next
  screen. Each step its own scene (held >= 1 s, crossfade); Digit popup only 1.6 s per new Digit Crop in the number step; website check = big USPS-blue banner; TrackActivity cover = site-coloured rings (UPS brown/gold). No Copy/Share on the confirm screen; big confirm buttons. Dev UPS panel = USPS panel on brown
  (tap-to-edit, candidates, Mark as confirmed); dev auto-checks UPS first then USPS; ups.com tries the top 3 1Z guesses one by one
  (page detection untested: check the web test log). Dev dual label: USPS confirm locked until UPS confirmed or skipped (upsPending, App.kt).
- **Dec 14 late:** Digit Cropper slip fix (DigitGrid.shiftByGaps: each third of the Number Line slides onto the gaps between digits,
  dead print-head columns ignored; SHIFT_GRID on, LR_NO_SHIFT=1 = off; no Report Card yet, owner testing; no-op on the Target 0658 label
  in the container; parts may now differ by 0.65 pitch, was 0.5: the 0651 label's first part needed -11 px). Blank cells (DigitGrid.blankCells:
  ink contrast < 25% of the line's median and < 30 grey levels; LR_NO_BLANK=1 = off): crossed out with a red X, no digit-model vote,
  never saved for training (Location.blank). 0651 label: last digit blank, answer now right; Target 0658 unchanged. Step 2 live view shows the real cleaned-up barcode area: "Barcode area X of Y · Cleanup N of M: name" (RecoveryPipeline.step2).
  OneScanTest CROPS_OUT=<png> saves the scan's Digit Crops as a strip.
  Digit Crops fly label -> tile in a ~50 ms wave (LiveScanView flights); UPS Digit Gathering card (RecoveryPipeline.upsLive:
  raw 1Z reads + per-position vote, gold wave per new read; green when a barcode proves it). Printed label: each Data Matrix
  copy rotated 90 degrees from the last (LabelPrinting.kt).
- **Dec 14 night:** UPS Ranked Reading (core/ups/UpsRanker.kt; LR_NO_UPS_RANK=1 = off): every raw 1Z read + digit-model votes at
  positions 10-17 -> beam search, check digit computed, top 3 as corrected candidates (< 0.9 sure); also the sticker fallback.
  Developer Mode two passes (owner): answer pass = User Mode limits + Early Website Check; then a Training Pass (no limits, every
  frame) keeps the training data (learn-mode saves, confirm's Digit Crops wait for it; the answer never changes). Printing waits:
  a website answer or a print goes back to the processing screen until the pass ends (App.kt pendingPrint/pendingWeb).
- **Dec 14 autopilot:** UPS Ranked Reading container UPS card: tie on the 22 scans both runs finished (15/15, no flips) -> kept.
  Text-read cache per scan (audit A4; RecoveryPipeline.READ_CACHE, LR_NO_READ_CACHE=1 = off): the quick read's page/line reads reused
  in Stage 1. Layout Guess Model was still running on the phone (manifest enabled) -> OnDeviceModels.SWITCHED_OFF + not packed in the APK.
  User Mode in-progress crash copy now redacted (audit A16). Audit R4 (card = 9 jobs), R7 (PC cold 2.5-5 min), T3 (digits-cv Synthetic
  Digits once), T5 (no final training when OLD kept and no Digit Crops changed). A12 "zones twice" was wrong (the two calls exclude each other).
  UpsStickerReadTest (30 proven 1Z): PP-OCRv6 Tiny 23/30 (2 wrong), PP-OCRv5 26/30 (2 wrong); UPS Ranked Reading doesn't touch it (23 both).
  Container All On (exam, 2 seeds, 2d3d65e): 90/108, rank 0.956, no confident-wrong; Text-Read Cache TIE, 7% faster -> kept.
  PC runner silent since 15:05Z Dec 14 (box audit 'LRBox classes hive not loaded', then no pings): full card pending.
  Owner is on US Eastern time (not Pacific).
  Owner question: old reader for UPS stickers only? Build 473 publish 403 = tagging a commit no longer the branch head (4 commits pushed during its build); fresh dispatch -> 474 fine.
  Rule: no pushes while a build runs (or re-dispatch build.yml on the head).
  PC runner Dec 14: alive but jobs fail its audit (leftover LRBox WSL distro/processes/disk): owner reboot needed.
- **PC runner:** installed Dec 14 (pin 1bc4bf0). Job times: Report Card job ~8 min, Speed 8.5, UPS 14, core-test 1.5, PC train 55;
  whole Report Card ~1.5 h. Pending runner-update bundle: project-notes archive. Runner SOP draft: docs/pc-runner-sop.md.
- **Label Corner Finder** (`image/LabelCorners.kt`, not wired in): next = wire as a gated extra frame behind a switch + Report Card.
- **Open owner questions:** none.
- **Plan order:** speed work (after a fresh export); perspective correction + layout tool; Barcode Repair Model vs Damaged Barcode
  Solver (not built: misses lack the truth in top 10); UPS Digit Reader only with many more stickers or if USPS reading drops. Later:
  kiosk. DROPPED (don't propose): whole-line digit model, "digit with neighbours" model.
