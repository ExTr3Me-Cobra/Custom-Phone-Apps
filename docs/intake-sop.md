# Intake SOP (moved from CLAUDE.md, Dec 14; read at the start of every intake)

## SOP: whenever the owner sends data (exports, bug reports, logs, photos, screenshots)
**Full exports only (owner, Dec 16).** An Export Last Label (single label) gets the short intake in CLAUDE.md: answer, research, fix, archive, merge its data. Merging includes the owner's review page (step 4): every new Digit Crop / Character Crop goes on it.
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

**1b. Archive, by script** — `python3 -I tools/intake.py <export> --archive /home/user/labelrescue-photos` does the copies and
photos.list lines below (numbers only from each scan's own REAL NUMBER; blanks for Claude to fill only from proof); review, then commit.

**2. Archive (always, before analysing; private repo `ExTr3Me-Cobra/labelrescue-photos`, add_repo push)**
- [ ] Whole export -> `exports/<YYYYMMDD-HHMM>/` minus `report_photos/` and `diagnostic_log.txt`.
- [ ] Report photos -> `photos/<export>/` + lines in `photos.list` (`path|true number`). The number
      comes from that scan's own "REAL NUMBER" in training_report.txt (match by scan id = photo name;
      never carry a number across scans; blank if unknown; S10 numbers like LO...GB are valid).
- [ ] **Final exam pick (Dec 19, full exports):** `python3 -I tools/final_exam.py --export <name>` right after the list lines are in,
      BEFORE the eye pass, any scan of the photos or `tools/add_crops.py`: about 20% of the export's new packages go to
      `training/final_exam.txt` (held out of every training / table / fit and of the everyday Report Card). Never build, tune or
      debug a tool on a final-exam package; their scans are looked at only in a milestone report (`PHOTO_SET=final`). Commit the file.
- [ ] Chat images (owner, Dec 11: Claude's judgement): real package photos -> `photos/direct/<date>/` (+ photos.list line
      only with a proven number). App screenshots are not kept: what they show goes into the commit message/notes. Keep one
      only if it is the sole evidence of a still-open problem, in `screenshots/<date>/`, never in photos.list (tests and
      training must never see app-drawn images).
- [ ] UPS sticker samples (`sticker_samples/`, Collect UPS Stickers) -> private `stickers/<export>/<sample>/` whole (photo, live frames,
      reads, chars); photos.list line `stickers/<export>/<sample>/photo.jpg|<1Z>` only when meta truth is set (owner-checked).
      The UPS Character Crops in chars/ also go to `training/ups_crops/` after the eye review (step 4 rules).
      `training/ups_crops/labels.csv` has a `source` column (owner, Dec 17): `sticker` for crops from sticker samples, `label` for crops from the
      1Z line printed on a label (export `ups_crops/`, report photos). Different fonts: never mix them unlabelled.
      **Both kinds go on the owner's review page in this step, every export (owner, Dec 19: missed on export 20261218-2201):**
      stickers: eye pass of each sample's chars/ sheet, then `python3 -I tools/add_ups_crops.py --stickers <private stickers/<export>> --rejects <file>
      --review <scratch review/> --boxes-out <file>` (page kind `stk`); labels: when the export has no `ups_crops/`, add every proven dual-label
      photo to the private `ups.list`, cut with gradle `UpsCropsFromPhotoTest` (PHOTOS, OUT; writes boxes.txt + frame pictures), eye pass, then
      `tools/add_ups_crops.py --labels <OUT> --rejects <file> --review <scratch review/>` (page kind `ups`); then `tools/review_numbers.py --boxes`,
      yellow-box eye pass, `tools/review_page.py --no-cut` = READY, republish. `--dry-run` first.
- [ ] DataMatrix crops from `scan_crops/` (kind datamatrix_*) -> `datamatrix/<truth>_<n>.png`.
- [ ] Never put full photos in the public repo.

**3. Read every record and list what went wrong**
- [ ] training_report.txt, every scan: real number, how it was found, time, confirmed/pasted,
      top candidates. Flag: wrong top answer, true number not ranked, confident-and-wrong (>=90%),
      slow (User Mode > 60 s, any scan > 120 s), "not possible"/edit problems, UPS-only answers.
- [ ] Bug report / log text: crash records (Android's exit reasons, Tombstone decoder output),
      memory, warnings, scan timeline, stage times, the last scan's per-digit evidence.
- [ ] diagnostic_log.txt (last scan), barcode_examples/, barcode_layout.txt, confirmed_numbers.csv.
- [ ] **Scan order check (owner, Dec 17): look at the timings and improve the tool order.**
      `python3 -I tools/scan_order.py --phone <export>` reads every scan's answer pass (how it ended, which Scan Planner
      route, seconds to each step, Data Matrix Repair / Barcode Peek / 2D Code Order seconds) and prints "order check flags".
      For every flag and for the slowest ending kind, open that scan's log and answer: which tool ended the scan, when was
      that tool first able to run, and what ran before it that added nothing? Typical findings: a proof that waited (> 2 s),
      a slow step that didn't end the scan (Data Matrix Repair, the first photo's barcode step), a route the planner picked
      wrong (2D Code Order on a label with no square code, Printed Number Order on one that had it), Barcode Peek slow on
      the phone. Compare the per-ending means with the last export's (docs/project-notes.md).
      Each finding becomes an order change in RecoveryPipeline (Scan Planner) behind a switch: no tool dropped, no proof
      rule loosened; checked on the Scan Order Lab (training photos, `--compare`: answers changed must be 0), then judged
      by the Report Card (any worse answer = fail; same answers + faster = on). The phone's seconds decide what is worth
      changing, the PC only proves the answers. Report in step 10: flags, what was changed, what was left and why.
- [ ] Screenshots: read what the screen shows (progress text, results, errors) and compare with the
      owner's description.

**4. Digit Crops (training_crops/)**
- [ ] `python3 -I tools/crop_sheets.py <export>/training_crops <scratchpad>/sheets` makes the sheets and flags
      (OFF-BY-ONE runs, MISMATCH, BLANK, DUP); a helper agent reviews the sheets first (CLAUDE.md, "Image first pass by helper agents").
- [ ] After the eye review: `python3 -I tools/crop_sheets.py <export>/training_crops <sheets> --export <name> --rejects <file>`
      logs the Digit Cropper Score (% of Digit Crops neither tool-flagged nor eye-rejected) in training/cropper_score.csv; report the trend.
- [ ] **Every RULED-LINE flag of `tools/crop_sheets.py` is opened by Claude (Dec 22):** a dark bar along the top or bottom of a Digit Crop is a
      ruled line in the cut = reject (export 20261221-1911: 49 such Digit Crops passed the eye pass and the owner marked them Red).
- [ ] One sheet per label (digits in position order, true digit and position under each), sharp
      pixels (nearest-neighbour), and look at every crop. Reject: neighbour digit, two/three digits,
      barcode slices, cut-off/offset, wrong digit, destroyed beyond reading, ruled lines from old app
      versions, packages already in `training/real_crops` or in the exam. Unsure -> sheet to the owner.
- [ ] Eye-rejected positions: hand recrop (box by eye on the photo, `tools/hand_crop.py`; add_crops.py refuses single positions of a package
      already in training), onto the review page as Unconfirmed. A tool re-cut for reference only: gradle `--tests '*.CropsFromPhotoTest'`
      (exact name: `*CropsFromPhotoTest*` also starts the UPS cutter, which overwrote the USPS Digit Crops until Dec 19).
- [ ] `python3 -I tools/add_crops.py <export>/training_crops --rejects <file> --damaged <file of damaged tracking numbers> --review <scratch review/>`
      does the next three items in one go (copies, rows with the export's own agreed_by, damaged exam, review page crops.json, exam guard; Dec 17:
      a hand-made copy script let a rejected Digit Crop in and left 20 files without rows). Then republish the review page.
- [ ] Add accepted crops to `training/real_crops/` + `labels.csv` (`file,digit,trusted,agreed_by,tracking`;
      trusted=1 when the number is barcode/owner-proven; owner "fairly sure" -> trusted=0).
- [ ] **No training before the owner's review (owner, Dec 17):** no `[train models]` / PC training until the owner has marked every Unconfirmed
      crop on the page; apply the marks with `tools/review_marks.py`; after the training ships, empty the page of what was trained or rejected.
- [ ] **Red marks = manual recrop, then a cropper lesson (owner, Dec 17):** a Digit Crop the owner marks Red is cut again BY HAND (box placed by eye on
      the full photo's number line, never by re-running the Digit Cropper / Digit Locator) before it goes back on the review page as a replacement.
      When the owner marks that replacement green, the position becomes a cropper test case: keep the hand-placed box as a true box (Layout Tool),
      find out why the tool missed it, and try to make the tool cut that case right; a change goes in only if the Layout Tool / shoot-out score on all
      other labels does not get worse. Report each case: fixed / not fixable yet (why).
      **Proof for the owner:** after a cropper change has passed, the changed tool cuts every position that was originally marked Red (same photos
      as the original Digit Crops) and those go on the review page as Unconfirmed (mark key source `up1`, `up2`... per upgrade; caption "cut by the
      upgraded tool"); the upgrade counts as working only when the owner marks them green. His reds there start the loop again.
- [ ] **A green replacement goes into the Red one's folder (owner, Dec 19: never mix training and test material):** after review_done.py,
      `python3 -I tools/add_replacements.py --marks <dir>/marks --review <scratch review/>` (dry run first), then review_done.py again; a package
      never changes sides (the script stops if it would).
- [ ] **A replacement takes the red one's place (owner, Dec 18: "you never deleted the previous reds that you recropped ... a bunch of alternate
      crops of the same digits instead of just the good new one"):** one replacement per red position, and the moment it goes on the page the Red
      entry (and any earlier red replacement) of that position leaves the page: `tools/hand_crop.py --marks <downloaded marks>` does it
      (`--prune-only` = only that); the red position is remembered in scratch `review/retired.json` for `tools/review_done.py`. Never put
      several alternates of one digit on the page.
- [ ] **Number line picture + yellow digit box for every crop on the review page (owner, Dec 17):** before any crop of an export (full or single
      label) goes on the page: gradle `--tests '*.CropsFromPhotoTest'` on the export's photos (FORCE=1; writes digit_boxes.txt), then
      `python3 -I tools/review_numbers.py --boxes <OUT>/digit_boxes.txt --review <scratch review/>` (number line pictures -> numbers.json, each digit's
      box -> boxes.json), then `--check` (must report 0 crops without a picture and **0 digit count / position problems**: every crop's tracking number is a whole
      true number from photos.list / ups.list, never a 22-digit piece of a 26-digit one, right length and check digit, position inside it, digit =
      the character at that position, file name agrees; owner, Dec 17: "this error happens a lot"; it also lists the crops without a box); publish index.html, crops.json,
      numbers.json and boxes.json together. A crop without a number line picture does not go on the page.
- [ ] **Every yellow box verified by eye before it reaches the page (owner, Dec 17: "hand verify and diagnose and solve all yellow highlights
      before they get pushed"):** `python3 -I tools/review_numbers.py --review <scratch review/> --fix-positions --sheets <new scratch folder>`
      (one sheet per tracking number whose boxes have no eye OK: every box drawn around its digit, the true digit above it; `--fix-positions`
      moves a source's Digit Crops that sit one or two positions off to where their digits fit and prints the mark keys to clear on the page).
      Helper agents open **every** sheet (each box = exactly one whole digit, and the digit printed above it); Claude opens every sheet they
      flag plus ~10% of the OK ones, finds the cause (cutter slip, skipped digit, wrong photo) and fixes each bad box by hand
      (`--set-box t:p:x0,y0,x1,y1`, then a new sheet) or removes it (`--drop-box t:p`: that digit shows no box); only then
      `--eye-ok <file of tracking numbers that passed>`. `--check` (and `tools/review_page.py`) refuses the page while any box set has no eye OK,
      boxes overlap, are out of order or odd-sized; changing a box or its picture voids its eye OK. The page draws the box as a thin outline
      around the digit (never over it) at every zoom.
      **The box tool is fixed in a loop (owner, Dec 17):** whenever the eye checkers refuse a box or Claude has to set one by hand, the
      cause goes into the tool that draws the boxes (cutter boxes in `CropsFromPhotoTest`, `snap` / `snap_x` in review_numbers.py: tops,
      bottoms and sides moved onto each digit's ink), the boxes are redrawn from the cutter's output and the sheets go back to the eye
      checkers, until they pass. Hand-set lines (`--hand-line`) are the last resort and are listed in the report with the reason the tool
      could not do them. (Owner's fallback if boxes ever prove too hard: a bold dot above the digit.)
      **Two renditions, then no box (owner, Dec 18):** a box that still fails the eye test after two tool attempts goes on the page
      without a box (`--drop-box`), and the tool change made only for it is reverted (no endless loop). Count of dropped boxes in the report.
- [ ] **Owner's review page (owner, Dec 17; full exports and Export Last Label alike):** every Digit Crop / Character Crop added in this step
      goes on https://claude.ai/artifact/6WqoGuY6xvu7Y7hSzZ5zqh before the step is ticked: USPS Digit Crops (kind `usps`, mark source `add`), damaged-exam Digit
      Crops (`exam`), UPS label Character Crops (`ups`), UPS Sticker Character Crops (`stk`), each with `nw:1`. Report the count in the final report.
- [ ] **Damaged labels are split (owner, Dec 27; before: all went to the damaged exam):** list EVERY genuinely damaged label (after the eye check)
      in the `--damaged` file; `tools/add_crops.py` sends about half of the new ones to training and the rest to the damaged exam
      (`training/real_damaged_test/`, never trained on; 733 digits Dec 26). The package number decides by a fixed rule
      (`exam_split.damaged_trains`), never a person. Final-exam and photo-exam packages never train. A label already in the damaged exam stays
      there, with every later photo, Digit Crop and hand recrop of it. Damaged labels that went to training: their Reds are cropper cases that may be
      tuned on, and their whole number line goes into the Digit Locator's hand truth (`tools/hand_truth_sheets.py`).

**5. Label knowledge (by eye, owner's rule: only near-100%-consistent signs become rules)**
- [ ] Look at every new package photo: banner text after "USPS TRACKING #", postage box, vendor /
      shipper, header, design elements, international markings. Append to
      `training/postage_eye_notes.txt`; update counts in `PostageCues.kt` (BASE + each cue).
- [ ] `python3 -I training/shipper_prefixes.py <export>/confirmed_numbers.csv`; assign repeated starts
      to shippers by eye; update `PostageCues.PREFIXES`.
- [ ] Anything new (new vendor, new label type, new number format, new damage type): note it and
      decide whether the app needs to handle it.

**6. Other training data**
- SKIP this step in the checklist until the layout tool exists (audit S5, owner OK). Region samples (`RealRegionsTest`) are no longer collected
  (owner, Dec 19: only for a tool with a future; the Region Finder is off and replaced by Label Corner Finder + Digit Locator).
      The Layout Guess Model is off and these samples are intact labels only; the layout tool will produce them.
- [ ] Generated/augmented data changes: junk test (automatic ink filter + one helper sheet per damage kind; rule at the end of this file).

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
- [ ] Retrain if >= 100-150 new owner-approved crops since the last retrain, or a training/test change, unless the owner said hold:
      on the PC, by the Training chain (docs/training-and-tests.md: review done -> Baby Training -> `pcjob.py submit --kind train` -> models
      back -> build -> keep-or-drop card -> page clear). `[train models]` on GitHub only when the PC is unreachable. Report the model numbers.
- [ ] After every full export: Sureness refit (`training/fit_sureness.py`), `tools/ground_saver_table.py`, rerun of the export's photos on
      the shipped code (Scan Order Lab).

**9. Ship and report**
- [ ] Commit + push (branch rules above), update "Known state / pending" in CLAUDE.md.
- [ ] Wait for the build; verify the APK signature; send the direct link + push notification.
- [ ] Reply concisely: what was received; what was archived; what was learned (crops added/rejected,
      new label signs, shipper starts); problems found and fixed; model progress with real-label
      numbers; anything needing the owner (unsure-crop sheet, decisions); the step checklist.

**10. Evaluate the intake (last step, every time; owner's request Dec 5)**
- [ ] Look back over the whole intake: time per step, repeated manual work, dead ends, re-dos,
      steps that found nothing, anything the owner had to wait for or answer twice.
- [ ] Every third intake, or when an intake ran long (audit S5, owner OK): a fresh agent (no stake in the work) reviews the step checklist and working notes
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
      --timeout S --out DIR`, `stop <id>`, `ping` (runner awake? answered within ~1 min when idle, after the batch when busy); Report Card = AllOn + the switches whose code path changed (`tools/report_card_run.py`; `--full` = every test; ~8 min a job), one waiter loop over the ids;
      review pages: key marks by full file path, test filters on a sample before publishing.
      Habits (adopted Dec 6, reaffirmed Dec 11): batch checks into one command; filter outputs to the lines needed
      (tail/grep, never whole logs); exactly one background waiter per build/training run, never sleep-polling or
      repeated status checks; short replies; images only through the helper-agent first pass. Cached re-reads cost ~1/10 of new input.
      Dec 17 review (adopted): helper agents write their notes to a scratch file and hand back only the path + a 10-line summary (a 44-label
      report came back whole into the context); tools/add_crops.py for step 4; the export rerun (Scan Order Lab on the new photos) starts right after step 2.
- [ ] Put what is adopted into this SOP, a script, or "Known state / pending", and give the owner
      a short list: what will be faster next time, and anything that needs their OK.


## Junk test for generated training data (owner, Dec 19; replaces the blind eye test as a gate)

- **Junk test** (owner, Dec 19: "change the by eye test to a quick junk test, and leave my manual review out of it"). When a generator or
  filter of training data is new or changes:
  1. **Automatic filter in the generator:** a generated copy that keeps too little of the original's ink (blank or nearly blank) is never
     made (e.g. `half_copies`: under 20% of the ink or under 12 inked pixels = left out; the count is printed).
  2. **Quick junk pass by a helper agent, not blind:** one sheet per damage kind (~25 pairs, the original beside its copy). The only
     question: is each copy the damage it claims, on the right digit, not blank, not garbled, the label still the original's? Claude opens
     every pair the helper flags. Junk = a bug: fix the generator, run the pass again.
  3. **No readability score as a gate** (why: the Digit Reader reads damaged digits better than a person; half-cut copies read 77 of 100
     by eye, 94-99% by the trained model). The judges are the damaged exam, the Report Card and zero tolerance for a new wrong answer at
     >= 90% (a model trained on half-digits must not become sure of digits that cannot be told apart).
  4. The owner does not review generated copies.
  - Real crops (digit proven by barcode/owner): **not** removed just because they're hard (the model reads
    real damage better than Claude: 94.6% vs 88%). The test is a mistake-catcher: a confident read of a
    different digit means check the crop for mis-cutting/mis-filing; also remove crops the agent judges
    destroyed beyond any reading.
  - Other models: region labels/predictions checked by eye on sample photos (boxes drawn, blind to which
    is which); restore outputs checked as clearer, not just different. Final say: real-label accuracy.
  - Synthetic Digits made to keep (owner, Dec 12): they get their own sections on the Digit Crop review page for the owner to
    review before training. Review page sort: letters first (UPS, later), then digits 0,1,2... grouped by digit.
  - Earlier blind reading results (kept for reference): scan-line copies 92.5% right, 5.5% wrong, 2% unreadable; real damaged
    digits 88% by eye (the model reads 94.6%). Failures: a band erasing the deciding stroke (9->0, 8->3, 6->5).
