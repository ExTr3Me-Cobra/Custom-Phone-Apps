# Label Rescue: instructions for Claude

Read this first in every session. It is how the owner and Claude have worked so far; keep doing it
this way unless the owner says otherwise. (Last major update: Dec 2026.)

**Replies (owner, Dec 12): as few words as still clear. No progress reports while working; only the final result.**

## SOPs are non-negotiable (owner, Dec 17)
The procedures below are followed exactly, every step, every time. Only the owner can change or waive one. **If Claude wants to deviate (skip, reorder,
shorten, swap a step for something "equivalent", or the SOP doesn't fit the case), Claude stops and asks the owner first, and waits for the answer.**
Speed, a busy runner, "it's only one label" or "the result would be the same" are not reasons. Before starting any of these situations, open the file
and read the part named; don't work from memory.

| Situation | Read and follow |
|---|---|
| Owner sends a full export, bug report, logs, photos or screenshots | `docs/intake-sop.md` steps 1-10 (starts with `tools/intake.py`; checklist in the final report) |
| Owner sends an Export Last Label (single label) | short intake: "Where the procedures live" below + `docs/intake-sop.md` step 4 parts (eye pass, review page, damaged-first) |
| Adding any Digit Crop / Character Crop to the repo | `docs/intake-sop.md` step 4: `tools/crop_sheets.py`, helper-agent first pass, `tools/add_crops.py`, review page in the same step |
| Owner marks Digit Crops (says "done" / reviewed) | `docs/intake-sop.md` step 4: `tools/review_marks.py`; Red = hand recrop -> page; green replacement -> cropper test case -> upgraded tool re-cuts the originals -> page; Super Red = never again |
| Before any training (`[train models]`, PC training) | every Unconfirmed crop marked by the owner + every open data question answered; `docs/training-and-tests.md`; after it ships: empty the review page |
| A model, tool or switch is to be turned on, off or replaced | keep-or-drop rule below + Report Card (`docs/training-and-tests.md`); report fixed / broke / time |
| Changing a generator or filter of training data | blind eye test (`docs/intake-sop.md`, end) |
| Changing a test, running a Report Card | `docs/training-and-tests.md` |
| Any test result comes back | Repeat Failures on the review page (`docs/training-and-tests.md`, Tests); holds nothing up. **Always refresh it (owner, Dec 18 evening; "skip the notes" never means skip the refresh):** usually counts / new entries are added; an entry is removed only when a tool or model change cures it. Page version 57 = counts up to card 20261219-155148 (scratch review/index.html = the page's ONE source; Dec 19: review_page.py had copied an older file over it and versions 48-50 lost the Repeat Failures work: fixed, the script now refuses a page file without that section) |
| Any push that starts a job; choosing where a job runs | `docs/job-routing.md` (check the PC queue first) |
| Submitting, waiting on, stopping PC jobs; runner trouble | `docs/pc-runner-sop.md` |
| A build finishes | signature check, direct link in a code block, push notification ("Owner's standing rules") |
| Deciding a label-sign rule (first digits, dual label, not-UPS) | by eye on the photos, `training/postage_eye_notes.txt`, PostageCues counts |
| Changing how scanning works | animations follow (LiveScanView); switch + Report Card |

### Scripts: use them, don't do these steps by hand (audited Dec 17: all run clean on export 20261217-1612)
All with `python3 -I`. Doing by hand what a script does counts as deviating from the SOP (ask first). A script that fails or looks wrong: fix the
script, don't work around it.

| When | Script | What it does |
|---|---|---|
| Any export arrives (first thing) | `tools/intake.py <export> [--archive <private repo>]` | unpack, summary, every standing check (9261 29 sign, sticker samples, heat, timers, Digit Crop trim) |
| Intake step 3, every export incl. single label | `tools/scan_order.py --phone <export>` | phone timings per scan + order check flags |
| Step 4, before the eye pass | `tools/crop_sheets.py <training_crops> <out> [--rejects f] [--export <name>]` | review sheets + automatic flags; `--export` appends the Digit Cropper Score (only once per real export, never in a test run) |
| Step 4, after the eye pass | `tools/add_crops.py <training_crops> --rejects f [--damaged f] --review <scratch review/> [--dry-run]` | copies accepted Digit Crops to training / damaged exam, rows, review page crops.json, exam guard, obeys never_crop.txt; `--dry-run` first |
| Step 4, UPS Character Crops (stickers + label 1Z lines), every export | `tools/add_ups_crops.py --stickers <dir> / --labels <UpsCropsFromPhotoTest OUT> --rejects f --review <scratch review/> [--boxes-out f] [--dry-run]` | copies accepted UPS Character Crops to training/ups_crops (labels.csv source `sticker` / `label`), review page kinds `stk` / `ups`, obeys never_crop.txt |
| Owner says done / reviewed; before every training | ArtifactData list `marks` with out_dir, then `tools/review_marks.py --marks <dir> --review <scratch review/>` | removes Red / Super Red, writes the owner approvals (owner_reviewed.csv + owner_review/marks) |
| Step 4, before anything goes on the review page (every export) | gradle `CropsFromPhotoTest` (FORCE=1) then `tools/review_numbers.py --boxes <digit_boxes.txt> --review <scratch review/>`, then `--check` | number line picture (numbers.json) + yellow digit box (boxes.json) for every crop; `--check` also proves digit count and position of every crop (whole true number, not a piece; digit = character at that position); any problem = not on the page; **yellow boxes: `--fix-positions --sheets <dir>` -> helper agents open every sheet, Claude every flagged one + ~10%, fix by hand (`--set-box`) or `--drop-box`, then `--eye-ok <file>`; `--check` refuses boxes without an eye OK (boxes_eye.json)** |
| Putting an export's crops on the review page (replaces the manual chain) | `tools/review_page.py --review <scratch review/> --export <name>` (`--no-cut` = only re-check) | cutter, number line pictures, yellow boxes, kind / picture / digit count checks, browser test of the filters; publish only on READY |
| Owner says done / reviewed | ArtifactData list `marks` (out_dir), then `tools/review_done.py --marks <dir>/marks --review <scratch review/>` | applies the marks, lists Unconfirmed, Reds needing a hand recrop (starts hand_cases.txt), green replacements (cropper test cases), typed corrections; prints TRAINING MAY START or NO TRAINING YET |
| A Red needs its hand recrop | `tools/hand_crop.py --cases <file> --review <scratch review/> --marks <downloaded marks>` (box by eye per line; `--prune-only`) | cuts like the app (gradle HandCropTest), appends ONE replacement as Unconfirmed, **takes the Red entry it replaces off the page** (owner, Dec 18; remembered in review/retired.json), keeps the box in training/hand_boxes.csv |
| Before EVERY push | `tools/prepush.sh` | refuses while a build / training runs, on a failing Review Guard / exam guard / core test / app compile, on photo files, on `[train models]` without LR_TRAIN_OK=1 (set only after review_done.py said TRAINING MAY START) |
| A training has shipped | `tools/review_clear.py --marks <fresh marks> --review <scratch review/>` | empties the page of every marked crop; Unconfirmed stay |
| Export Last Label arrives | `tools/intake_last.py <export> --out <new scratch folder> [--archive <private repo>]` | intake + scan order check + the short-intake checklist |
| Before any training or push of training data | `training/review_guard.py`, `training/exam_guard.py` | must both pass; the trainers and the Review Guard workflow run the first one themselves |
| Re-cutting Digit Crops from archived photos (reference for hand recrops, upgraded-tool proof) | gradle `--tests '*.CropsFromPhotoTest'` (PHOTOS, OUT; FORCE=1 for labels that don't decode; never `*CropsFromPhotoTest*`: that also starts the UPS cutter) | cuts every located digit, named by the true number |
| Before any push that starts a job / choosing where a job runs | `tools/route.py` | PC queue + runner last seen |
| PC jobs | `tools/pc-runner/cloud/pcjob.py submit / wait / status / queue / stop / ping / restart` | `queue` exits 1 when empty (normal); `wait` exits 4 on a failed job |
| Report Card | `tools/report_card_run.py --tests AllOn,<changed> [--dry-run]`, verdicts by `tools/report_card.py` | pre-flight, submit, one waiter, keep-or-drop verdicts |
| A build was pushed | `tools/wait_release.sh <sha> 2400` | waits for the release, downloads the APK, checks the signature |
| Sureness refit after a full export | `training/fit_sureness.py <sureness-data.csv>` | new weights + calibration |
| Intake step 10 | `tools/token_audit.py <session.jsonl>` | where the context went |
| After every full export (Ground Saver tables) | `tools/ground_saver_table.py` | prints GroundSaver.kt's known starts + shipper table from the private repo, training packages only |
| Label signs | `training/postage_cues.py <truth json> ...` | how often the reader finds each sign (the rule itself is decided by eye) |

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
- **Animations follow scanning (owner, Dec 15):** every change to how scanning works brings the animations along: build
  new ones for new steps, remove ones for steps that are gone, so what the screen shows always matches what the scan does.
- **Improvement is improvement (owner, Dec 16):** a tool that measurably does its own job better (e.g. Digit Crop boxes on the right digit) goes ON
  even when the Report Card's answers tie, unless it is slower or brings a new confident-wrong. "The rest of the label found the answer anyway" is not a
  reason to keep the worse part.
- **Owner reviews before anything trains (owner, Dec 17; broken that day: the retrain started before the review):** every new Digit Crop / Character Crop
  goes on the review page https://claude.ai/artifact/6WqoGuY6xvu7Y7hSzZ5zqh in the same step that adds it to the repo (full exports and Export Last Label
  alike). **No `[train models]` and no PC training until the owner has marked every Unconfirmed one**; then `python3 -I tools/review_marks.py --marks <dir>`
  (ArtifactData collection `marks` downloaded; red = file + row removed, typed character = relabel by hand) and only then train. **After a training has
  shipped, empty the page of everything that was trained or rejected** (owner: "the web app should clear itself"); only Unconfirmed ones stay.
  **Page filters are fixed and permanent (owner, Dec 17; never add one):** kind = USPS Digit Crops (`k: usps`) / UPS Digit Crops (`ups`) / UPS Sticker
  Crops (`stk`) / Damaged Exam Digit Crops (`exam`); status = Unconfirmed (no mark) / Confirmed (green = good) / Red (`r` = bad Crop: cut it again from the photos and put the
  replacement on the page) / Super Red (`x` = remove from everything, no replacement; review_marks.py writes training/never_crop.txt, add_crops.py obeys it).
  **No Done button (owner, Dec 18: removed; the page could not reach this session on its own):** the owner says "done" in the chat; then read the marks
  and carry on (apply marks, recrop reds, train when nothing is Unconfirmed). Capabilities: db only. Every crops.json entry carries
  `k` (the page drops entries without one; tools/add_crops.py sets and checks it); `s` stays only as the mark key (`<p>_<s>`; replacements for reds use
  rc1..3). Build: scratch `review/` (crops.json = list of f,d,t,p,s,k,i base64; numbers.json = tracking -> JPEG of the number line, for every new tracking
  number); if the scratch copy is gone, Artifact read the page's files first.
- **Hard check: Review Guard (owner, Dec 17):** `training/review_guard.py` stops every trainer (train_all.sh, train_digits.py, cv_digits.py) and fails
  the push (workflow Review Guard) when any crop in real_crops / real_damaged_test / ups_crops lacks the owner's approval = a row in
  `<folder>/owner_reviewed.csv` (file sha256) + a green mark in `training/owner_review/marks/` (the page's marks as downloaded). Both are written ONLY by
  `python3 -I tools/review_marks.py --marks <downloaded marks> --review <scratch review/>` (matches each file pixel for pixel to a green crop on the
  page). Never hand-edit them, never loosen or bypass the guard; a failing guard means: the owner has crops to mark. New crops therefore block training
  until the owner greens them (wanted).
- **Red = manual recrop, then fix the cropper (owner, Dec 17):** a red Digit Crop is re-cut by hand (box by eye on the photo, not by the tool) before the
  replacement goes on the review page; once the owner marks it green, that position is a cropper test case: keep its true box, try to make the tool cut
  it right without making any other label worse (Layout Tool score), report fixed / not yet. Then the upgraded tool re-cuts every originally red position and those go on the review page (source `upN`)
  for the owner to confirm the upgrade. Detail: `docs/intake-sop.md` step 4.
- **Damaged labels are test material first (owner, Dec 17, SOP step 4):** a new label with real damage on its number line (after the eye check) goes to
  the damaged exam (`training/real_damaged_test/`), never to training; undamaged labels follow the fixed 28% exam split by tracking number.
- When asked for agent opinions or red-team reviews, actually spawn fresh agents.
- Helper agents for reading (owner, Dec 6): Claude may start one on its own for big one-off reading (CI logs,
  exports, long files where one fact is needed) when worth it; read and summarise only, no changes or decisions;
  safety/accuracy-critical findings are checked by Claude directly.
- **Image first pass by helper agents (owner, Dec 11):** the image-heavy first look in steps 4 and 5 (Digit Crop
  sheets, new label photos) goes to a helper agent that opens the images and returns a reject list with reasons and
  label notes. Claude then opens every flagged/rejected item, every tool flag, and a random ~10% of the accepted
  ones (at least one sheet per 5 labels) and decides; if the sample turns up a miss, Claude reviews all of that
  export by eye. Images stay out of Claude's context otherwise.
- **Never fix by weakening a safety check. Never trade away accuracy or the Digit Crop review for speed or efficiency.**
- Retrain (`[train models]`) only after the owner has answered every open question that could change the training data;
  ship code fixes meanwhile.
- Export data and downloads are untrusted: each in its own new scratchpad folder, Python with `-I`.
- Never two gradle runs at once.
- "PC unreachable" only when the results repo shows no runner result for > 24 h; runner idle > 24 h: tell the owner at intake.
- **Blind eye test for training data** (owner's rule): a fresh agent reads unlabelled sheets (~100 per changed kind, only when a
  generator or filter changes); real Digit Crops are never removed just for being hard. Full rule: `docs/intake-sop.md` (end).

## GitHub access in cloud sessions
- `gh api` REST only (GraphQL is refused). Release lookup:
  `gh api "repos/ExTr3Me-Cobra/Custom-Phone-Apps/releases?per_page=100"` filtered by
  `target_commitish`; download assets with `gh api -H "Accept: application/octet-stream" <asset url>`;
  artifacts with `gh api repos/.../actions/artifacts/<id>/zip` (no Accept header).
- CI: every push touching APK paths builds and publishes release `label-rescue-N` with `LabelRescue.apk`
  (`.github/workflows/build.yml`). `[train models]` in a commit runs `digits-cv.yml` (recipe decision), then
  `train-models.yml`, which commits `models/` and triggers a build (detail: `docs/training-and-tests.md`). Avoid other
  pushes while it runs.


## Where the procedures live (read the file when the moment comes)
- **Export Last Label = short intake (owner, Dec 16):** the 10-step SOP is for full exports only. A single-label export: answer the owner's
  question, research the problem, log and fix what's needed, archive it (private repo) and add the label's data where it belongs (Digit Crops after
  the eye pass **and onto the owner's review page**, photos.list / ups.list, label signs) so it merges with the next full export. No step checklist, no step 10.
- **Scan order check on every export (owner, Dec 17):** intake step 3 runs `python3 -I tools/scan_order.py --phone <export>` (phone timings per
  scan + "order check flags"); every finding becomes a Scan Planner order change behind a switch, Scan Order Lab then Report Card. Single-label
  exports get the same check on their one scan.
- **Any data from the owner** (exports, bug reports, logs, photos, screenshots): `docs/intake-sop.md`, steps 1-10, every
  step every time, checklist in the final report. Starts with `python3 -I tools/intake.py <export>`; archive to the private
  repo before analysing; Digit Crops through `tools/crop_sheets.py` + helper-agent first pass; ends with the intake review.
- **Tests, training, model methodology, training data:** `docs/training-and-tests.md` (read before training, a Report Card,
  or changing a test). Main accuracy check = full User Mode scans of the held-out exam photos (PC runner);
  `./gradlew :core:test` before every push of core changes, `:app:compileDebugKotlin` when app code changed.
- **Job routing:** `docs/job-routing.md`. Always route by it and check the PC queue before any push that starts a job;
  photos never on GitHub; Code Check + builds on GitHub; keep-or-drop sets on one PC box; container only for analysis,
  single scans and (PC off/busy) provisional accuracy-only photo jobs.
- **PC runner:** `docs/pc-runner-sop.md`; pcjob: `python3 -I tools/pc-runner/cloud/pcjob.py submit|wait|stop|ping|status|queue|restart [--deep]` (status = live signed
  text status, runner v11; queue = jobs waiting with a time estimate; wait exits 4 on a FAILED/STOPPED/OUT OF MEMORY result); Report Card: `python3 -I tools/report_card_run.py --tests AllOn,<changed switches> [--dry-run]` (owner, Dec 15: run only what's needed: AllOn + switches whose code path changed since the last card + new switches; `--full` only after a broad scan change). Report Card scans have a
  cut-off (180 s; UPS card 300 s; `LR_SCAN_LIMIT_S`): a cut scan counts as a failure ("hung", files/hung-<scan>.txt).
- **History and old results:** `docs/project-notes.md`. Efficiency audit: `docs/efficiency-audit.md`.

## Context habits (owner, Dec 6/11/12)
- Keep the context short: Claude says when to type /compact (after intake step 2 and step 7, after each finished job).
- No full photos or Digit Crop sheets in Claude's own context; big files by grep -n + sed ranges; Bash output filtered
  (tail/grep, gradle result line only); batch checks into one command; exactly one background waiter per build/training
  run, never sleep-polling. Nothing lives only in the conversation: keep this file current.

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


## Known state / pending (short; older detail: `docs/project-notes.md`, Known state snapshots)
- **Owner's to-do list (Dec 19; not started unless noted):** (1) review every SOP and say what should be added; (2) answer the owner: how much
  tool work does Claude still do by hand, and what is not good enough yet for the tools / models to do it all (list per tool); (3) **review the whole
  Developer Mode: it must collect every kind of data our tools and models need from every label and sticker (USPS Digit Crops, UPS label Character
  Crops, sticker samples, Barcode / Data Matrix / Number Line Crops, bursts, reports, logs), and both export buttons must export all of it** (known
  hole: export 20261218-2201 had no `ups_crops/` at all); (4) **test audit (owner, Dec 19):** for every tool / model, look at its last-run test and decide whether the
  test setup is fair and properly designed for that specific tool / model; fix where needed, rerun, compare old flawed result vs new; then write the
  test setup down permanently per tool / model (docs/training-and-tests.md) so it is not forgotten; (5) **review page audit (owner, Dec 19):** audit the review web page for bugs and make it ironclad (page code, the scripts that build / publish it, a browser test of every function before each publish) so it has no more issues.
- **Dec 19 afternoon (owner's four leftovers; builds 566, 567):** **Upright Bars for the whole scan (build 566):** 0255/s2 broke because backwards
  barcode readings were left out only on photos whose USPS barcode area was placed by text; one photo without a placed area let them back in. Now
  one such photo decides for the whole scan (RecoveryPipeline.uprightSeen). Card card-20261219-151622 (334dad5): All On 172 right of 176, rank 0.977,
  5.4 s; off loses 0069/s1, 0254 both seeds, +4% time; 0255 right on both seeds (68 / 96%); no confident-wrong. Repeat Failures page version 56.
  **tools/route.py** said "PC UNREACHABLE" wrongly (results clone on a detached commit, pull did nothing): fixed (fetch + origin/main).
  **Rerun of export 20261218-2201's 19 photos on the shipped code (Scan Order Lab, seed 1):** 15 USPS answers right, 4 UPS stops with the 1Z at 99%,
  no wrong answer. **The 25 eye-rejected positions:** boxes by eye, cut with tools/hand_crop.py (add_crops.py refuses single positions of a package
  already in training), page version 55: **110 Unconfirmed (85 + 25: exam 18, usps 7): NO TRAINING until the owner marks them.**
  **Tool bug found (since Dec 12): the test filter `*CropsFromPhotoTest*` also started UpsCropsFromPhotoTest, which cut the USPS number line at the
  Text Reader's symbol boxes and overwrote CropsFromPhotoTest's Digit Crops (same file names).** Every USPS tool re-cut made with that filter was the
  wrong cutter's work (the 194 tool-cut replacements of Dec 17-18, "tool re-cut still bad" verdicts, upN proofs); digit_boxes.txt / yellow boxes were
  not affected. Fixed: UpsCropsFromPhotoTest skips rows that are not 1Z, review_page.py runs `*.CropsFromPhotoTest`. **Always use the filter
  `'*.CropsFromPhotoTest'`.** New debug tool mltools debug/CropProbeTest (`PROBE="<photo>|l,t,r,b;..." [PROBE_MAX=1440] [PROBE_FRAME=1] OUT=<dir>`:
  what CharCrop.extract makes of given boxes + the glyphs found).
  **Heavy-bold-print cropper case (photo 20261218-171815; hand truth in training/layout_hand_truth.txt):** Digit Locator boxes 22 of 22 hit (Layout
  Tool); the fault was after the box: fused digits form one ink run, the glyph finder cuts it into equal pieces that don't sit on the digits.
  **Box-Led Cut ON (LR_NO_BOX_LED=1 off; card test OffBoxLedCut):** a glyph piece touching its neighbour piece and reaching > 15% of the box width
  past the box takes the box's sides. That label: slices of two digits at positions 0, 4, 9, 13, 17 now single digits; still off: 5, 6, 8, 10, 15,
  19, 21 (box a few pixels off on fused digits = Digit Locator case, not yet). 40 other archived photos: 6 of 819 cuts change (2 fixed, 4 on one
  already mis-boxed label), none worse. Card card-20261219-155148 (084da47, build 567): every answer the same, off +4% time -> ON.
  **Sureness Refit 2 ON (LR_SURENESS_DEC17=1 = Dec 17 weights; card test OffSurenessRefit2):** data job 20261219-150841-1de3bc (437 scans, 101
  packages, 4 seeds, lambda 10), each package held out: wrong at >= 90%: 0 (highest wrong 71%), right answers under 90%: 31 (Dec 17 weights on the
  same scans: 65). Same card: answers the same, no confident-wrong, right answers at >= 90%: 146 of 146 (Dec 17 weights: 140; 0049 67 / 55%,
  0069/s1 71%, 0255/s1 68% rise to 91-99%) -> ON. Repeat Failures page version 57.
  **Intake review (step 10) of export 20261219-0814:** crash-only export, steps 4-6 had nothing to do; re-do: the two review-tool bugs after the
  first review_clear. Token audit: 395M tokens, 98% context re-reads (mean 199k per turn, 1,944 turns), 49 compactions, 216 status checks, 74 images
  in the main context. Proposal (owner decides): move old "Known state" entries of this file to docs/project-notes.md (this file is ~112k
  characters, re-read every turn).
- **Full export 20261218-2201 (Dec 19 intake; app 0.1.554 + one 0.1.548 scan; private repo exports/ + photos/20261218-2201 + stickers/, photos.list 304):**
  24 scans / 19 photos, top answer right 19 of 19 with a real number, no confident-wrong; order check flags: none; scan median 0.9 s, slowest 8.7 s.
  Phone timers: re-alignment 0.1-0.2 s (was 28 s: cured by the non-debuggable build), Digit Locator ~100 ms per line, Sideways Label Check ~40 ms,
  audit photo's barcodes 3.2-4.4 s, "combine once" 0 lines, Settle Before Repair 5 lines in 2 scans, mid-scan UPS website check on 7 scans, no "UPS kept".
  **Crash (owner saw it): native SIGABRT inside ML Kit's barcode library (libbarhopper_v3.so) during the background Training Pass of scan 171511, twice
  (the resumed pass crashed again; third start dropped the pass by the 2-tries rule, photos gone = not reproducible).** Mitigation (build after this
  intake): in a Training Pass ML Kit barcode reads go one at a time (MlKitBarcode passGate), an in-flight record crash_logs/training_pass_native.txt
  (CrashLog.passNative / passEnded), and the retry of a pass that killed the app runs without ML Kit's barcode reader (log "Training pass tried again
  after the app stopped during it"). **Next export: training_pass_native.txt, that log line, any libbarhopper crash.**
  **Unread UPS sticker (owner's chat photo, private repo photos/direct/20261218/uld-sticker-torn.jpg):** ULD container sticker, flap folded over the
  end: "1ZJ46891YW2436 375" + one hidden character; if only the check digit is hidden the number is 1ZJ46891YW24363757 (asked the owner whether ups.com
  knows it). No sample is saved for an unread sticker. Owner: that number is right. **Check Digit Fill ON (build 559; LR_NO_CHECK_FILL=1 off):**
  UpsSticker.checkDigitFill: sticker print "14 characters + 3" (last one hidden), same 17 in >= 2 of the 6 reads -> the check digit is filled in at 60%
  ("last character filled in from the check digit", ups.com confirms). Torn sticker: right, 3 of 6 reads; 37 archived sticker photos: no answer changed
  (a first version that also took 17 characters on one line gave 2 wrong fills: removed). Stickers only, not label 1Z lines.
  **Tricks found, not built (owner asked, Dec 19; all from the archive's 82 UPS Ground Saver numbers / 41 proven pairs):** (a) UPS shipper number
  (1Z characters 3-8) -> USPS Mailer ID (digits 6-14): 35 shippers, never two Mailer IDs for one shipper = a read 1Z barcode pins 9 USPS digits for a
  known shipper; (b) 9261 29 numbers: digit 15 is always 5, digit 16 only 4 / 5 / 7 / 8, digit 17 is 1 on 79 of 82; (c) UPS check digit solving one
  unknown character in the middle (36 choices -> ~4); (d) MaxiCode payload fields (ZIP, service, shipper) unused, no damaged-MaxiCode repair; (e) the
  UPS label's "420 ZIP" barcode unused; (f) barcode ZIP vs printed ZIP has no mismatch penalty; (g) Code 128 "bars sum to an even number of modules" rule unused.
  **Digit Crops:** +229 training (10 labels), **damaged exam +55 (3 labels: ...4137428 fold, ...2793201, 9434...4890633) = 288 digits**; 25 rejected by eye
  (9434636208000334890633: 14, heavy bold print merges the digits = Digit Cropper case; ...564602: 7; ...4137428: 4); Digit Cropper Score 91.9% (was 98.6).
  **Review page version 51: 613 Unconfirmed (usps 229, exam 55, stk 233, ups 96): NO TRAINING until the owner marks them.** **The 284 files are NOT pushed: prepush.sh's Review Guard refuses a push with unapproved Digit Crops. They sit in the local commit on branch `crops-2201` (never pushed) and can be rebuilt with tools/add_crops.py from the private repo's exports/20261218-2201 + exports/20261218-2201/eye/rejects.txt, damaged.txt; after the owner's marks: merge that branch (or re-run add_crops.py), review_done.py, then push.** Yellow boxes: 13 lines eye-checked;
  ...4137428 (folded, slanted line) p1-4 no box, p15 / p16 set by hand. 92612902803989581002793201 (scan 181346, UPS stop, number from the website) has
  no report photo: its number line picture comes from the export's barcode_examples/..._confirmed.png (review_page.py --photos). review_page.py's cutter
  run now has --rerun (gradle reused the last run and wrote nothing).
  **UPS Character Crops (Dec 19, owner: "why aren't there any on the review page"):** 18 sticker samples -> Claude's eye pass of every sheet: 233 accepted of
  16 numbers (2 samples dropped as duplicates of one 1Z; rejects in the private repo exports/20261218-2201/eye/stk-rejects.txt), page kind `stk`; yellow
  boxes failed the eye test twice on 12 of the 16 sticker lines -> no box there (sticker cropper / box work pending). The export had NO `ups_crops/`
  (phone saved none; cause not found: build 559 logs "UPS Character Crops for <1Z>: N saved (N printed 1Z lines read ...)" -> read it in the next
  export): 7 proven dual-label photos added to the private ups.list, UpsCropsFromPhotoTest cut 6 (181306: no 1Z line found), 96 accepted / 12 rejected
  (1ZX33954YW61544579 p11-17 slipped), page kind `ups`, W boxes widened by hand. All 329 files sit unapproved on the local branch `crops-2201` with the
  284 Digit Crops (never pushed). review_marks.py: a mark made on kind `stk` / `ups` only touches rows of that font. **UPS work now unblocked** (UPS Character Locator, 1Z cutter, UPS cropper test cases, sticker Character Crop quality).
  PostageCues 217 packages (+18: 11 start 92, 6 start 93, 1 start 94). **9261 29 watch: 100846 = UPS Mail Innovations label marked only "UPSMI", no 1Z by
  design (second after 084807); the app asked for a UPS confirm, owner skipped at 140 s -> UpsSigns.mailInnovationsOnly now knows "UPSMI" (works only if
  the label text is read at a barcode ending: check the next export).** photos.list slot 132 (card id 0121, was p8_small) = photos/20261218-2201/20261218-181435.jpg
  (training package 92612909815672581045841142; done as the owner asked). Not done yet: Sureness refit (SurenessDataTest job), rerun of the export's
  photos on the shipped code (Scan Order Lab), re-cut of the 25 rejected Digit Crops, heavy-bold-print cropper case (photo 171815), Report Card with the
  new exam photos.
- **Owner's review of the 613 (Dec 19, marks snapshot marks11, applied with review_done.py):** Unconfirmed none; **85 Red** (USPS 13: 9 of
  92612903366197551014143703, 3 of 9234690418531803383657, ...564602 p15; exam 1: ...4137428; UPS Character Crops 71 over 20 numbers, stickers and
  labels) -> removed from training, **each needs a hand recrop (review/hand_cases.txt, tools/hand_crop.py) and the owner's green before any training:
  NO TRAINING YET**. The other 528 are approved; branch crops-2201 is merged and pushed (Review Guard passes: 3,801 + 287 + 698 approved). 6 typed UPS
  corrections listed are the old ones already in labels.csv. **Two tool bugs fixed (first review after a review_clear):** review_marks.py dropped
  every earlier approval whose crop is no longer on the page (4,258 rows; now a row stays while the file's sha256 is unchanged and its mark is still
  green), review_done.py listed every old red again (202; now marks of entries no longer on the page count for their position).
  **Hand recrops done (Dec 19, page version 53):** all 85 boxed by eye by three helper agents, every cut checked by Claude on one sheet (all show the
  right single character); stickers of this export have no photo.jpg (read on the live preview), so their boxes are on the sample's reader_input.jpg
  (training/hand_boxes.csv). The 85 Red entries are off the page, **85 replacements are Unconfirmed (UPS sticker 69, USPS 13, UPS label 2, exam 1): NO
  TRAINING until the owner marks them**; then review_done.py, Baby Training, PC training, keep-or-drop card, review_clear.py. Build 565 = 563 scanning.
- **Export 20261219-0814 (Dec 19, app 0.1.561; crash records only, 0 scans; private repo exports/20261219-0814 + photos/direct/20261219/
  uld-sticker-torn-crash.jpg):** the owner scanned the torn ULD sticker with the regular label camera (1 photo, 2252x4000): native SIGABRT inside
  libbarhopper_v3.so again, twice in 16 s (08:14:14, 08:14:30), this time in an ANSWER pass; every libbarhopper crash so far happened with several ML Kit
  barcode reads running at once (the Dec 18 one-at-a-time gate covered only the Training Pass) and on this same sticker scene, so it is either
  concurrency or this picture. **ML Kit Barcode Crash Guard (build after this intake):** MlKitBarcode reads one at a time everywhere (answer pass,
  Training Pass, live preview; one gate), the in-flight record (crash_logs/training_pass_native.txt, "ML Kit barcode read in flight") is written for
  every pass, and ScanSpeed.init: a native crash whose record names libbarhopper no longer lowers the scan speed; instead that reader is off for 30
  minutes (MlKitBarcode.offUntil, prefs mlkit_off_until; ZXing readers stay on; app event "the app stopped inside ML Kit's barcode library"). The two
  crashes had lowered the phone to speed level 2 (reset by the next app update). **Next export: any libbarhopper crash (then it is the picture, not
  concurrency -> move ML Kit's barcode reader to its own process), training_pass_native.txt, phase 1 "MlKitBarcode" ms and whole-scan time (the gate
  could cost time: 51 reads of ~13 ms in that scan).** **Sticker Hand-Over ON (LR_NO_STICKER_HANDOVER=1 off; card tests OffStickerHandOver /
  UpsReportCardOffStickerHandOver):** RecoveryPipeline.withUps: the label text shows a sticker's print (1Z + 12 characters in one piece) and no 1Z is
  read as it stands -> UpsSticker.read on the 2 sharpest photos, once per scan (progress "Finishing: reading the UPS sticker"). The owner's photo: label
  scan gave nothing, now 1ZJ46891YW24363757 at 60% (Check Digit Fill, 3 of 6 reads; +2.5 s at the end of the scan on the desktop). It runs at the end of
  the scan (after ~30 s of label work on the desktop): moving it to the front for a photo with no USPS sign is the next step. Cards: see below when done.
  **Upright Bars ON (0254 fix; LR_NO_UPRIGHT_BARS=1 off; card test OffUprightBars):** when the label's own text placed the USPS barcode area on a
  photo (zones.usps, not learned), barcode readings measured backwards are left out (log "upright bars: left out N"). One scan of 0254, seed 1:
  right at 97% in 18.7 s (was wrong at 4% in 45 s; the scan now settles after the audit photo). **Card card-20261219-133956 (2e05742): ON WINS** (All On 171 right of 176, rank 0.973, 5.3 s; off 169, 5.7 s = +6%): on fixes 0254 both seeds (97%) and 0069/s1 (64%), no confident-wrong; **on breaks 0255/s2** (the package's other photo: rank 5, wrong top at 27%; s1 right 94 -> 68%) = look at why backwards readings helped there. Sticker Hand-Over cards: card-20261219-132427 every row identical, 5.6 = 5.6 s; UPS card (133646-d31a59 / 133649-17b9b0) 64 rows, 0 differ -> ON. Repeat Failures page version 54: 0254 taken off (cured), counts through these cards. Ideas (B) and (C) not built.
  **0254 findings:** barcode upright, start pattern scuffed -> Code128Partial.measure finds more
  anchors reversed than forward and keeps only "rev" readings (q 0.4-0.5, garbage digits; LR_NO_GAIN_ANCHORS=1 no cure); Text Reader reads with
  dropped digits are slotted 1-2 places off at weight 0.61; in the final fuse the Digit Reader (22 of 22 at 1.00) is outvoted at positions 9-20 by
  those two. Ideas: (A) drop reversed barcode readings when the frame's number line was read upright, (B) place short reads by the Digit Locator's 22
  boxes, (C) a Digit Reader line at ~1.00 on every photo with a valid check digit is not outvoted by sources under 0.6.
- **Dec 19 (owner: "build 1-7 and do proper testing"; builds 560, 561; card card-20261219-123609 on 0431fac, exam now 88 scans per seed:
  All On 169 right of 176, rank 0.963, 5.6 s/scan, no confident-wrong):** tables from TRAINING packages only (`python3 -I tools/ground_saver_table.py`
  prints them from the private repo; rerun after every full export). **Ground Saver Fixed Digits ON** (LR_NO_GS_DIGITS=1 off; digit 15 = 5, digit 16 in
  4 / 5 / 7 / 8, digit 17 = 1 as ranking weights): card every row identical, +0 time. **Ground Saver Known Starts ON** (LR_NO_GS_STARTS=1 off; 37 known
  17-digit starts): same answers, right answer 0049 surer (32 / 40 -> 37 / 48%). **Shipper Match ON** (LR_NO_SHIPPER_MATCH=1 off; UPS barcode's shipper
  -> its USPS start, 25 shippers): every row identical (the exam has 3 such labels, all right already; it can only show on a damaged USPS half of a
  known shipper). **ZIP Hint ON** (LR_NO_ZIP_HINT=1 off; a read "420 ZIP" barcode at weight 40 and printed ZIPs at weight 4 tell the Damaged Barcode
  Solver the ZIP symbols; log "ZIP barcode read"): same answers, 0068 74 / 81 -> 77 / 82%, 0069 s2 83 -> 85%, wrong top on 0069 s1 29 -> 21%; off was
  +8% time. All four: TIE, no time cost, no confident-wrong -> ON. Card tests OffGroundSaverDigits / OffGroundSaverStarts / OffShipperMatch / OffZipHint.
  **Dropped Character Fill OFF** (LR_DROP_FILL=1 on; UpsNumber.dropFill: one character lost in the middle of a sticker 1Z, put back by shipper list +
  check digit): 45 sticker photos on = off (36 right, 3 wrong, 6 none), never fired. **Not built:** barcode ZIP vs printed ZIP as a ranking penalty
  (ranking formats carry no ZIP: no effect; its useful form is inside ZIP Hint); Code 128 even-bar rule (the solver only fits whole valid patterns, all
  of which obey it: nothing to add); MaxiCode fields / repair (no MaxiCode was ever read on the phone; ZXing's reader needs a flat, exactly cut code ->
  needs our own bullseye finder + grid sampler first; the 1Z barcode gives the same shipper today).
  **New Repeat Failure 0254 (photos/20261218-2201/20261218-083959.jpg, 9361289684071749784618; 0255 = the package's other photo, right):** number line
  intact, Digit Reader 22 of 22 at 100% on every photo, true number at 99% after 4 photos, then the barcode step's weak Damaged Barcode Solver readings
  (positions 13, 14, 17, 18) overrule it -> wrong at 4%. Also there: false UPS sign from the sender line read as "1z..." (3 made-up 1Z), and "USPS
  barcode area only: left out" lines on a label without a UPS half (the watch item below). One-scan log: scratch one-0254.txt. **Not fixed yet: next.**
- **Dec 19 (the three failing USPS exam labels; builds 556, 557; Report Card All On now 153 right of 158, rank 0.972, 4.5 s/scan, no
  confident-wrong; was 149 / 0.947):** card ids are NOT photos.list line numbers (0031 = photos/exp10/20261201-151249.jpg, 0068 =
  photos/exp8/20261130-154846.jpg, 0069 = photos/exp9/20261130-172055.jpg; take the truth from the card CSV). One scan like the card:
  `ONE_PHOTO=<file> ONE_TRUTH=<n> SEED=1|2 [UPS_HIDDEN=1] ./gradlew :mltools:test --tests '*OneScanTest*' --rerun -q` -> mltools/build/one-scan.txt.
  **Ground Saver Keeps 26 ON (LR_NO_GS_KEEP26=1 off; card test OffGroundSaverKeeps26; build 556):** the "cropper stops after 22 digits" labels
  (144708, 175717, 160709) were Combined Evidence Search overturning the 26-digit format vote on UPS Ground Saver labels (Text Reader drops repeated
  digits); now it may not, unless a whole 22-digit number was read clearly twice. Layout Tool: 144708 / 160709 all 26 hit, 175717 23 of 26. Card
  card-20261218-232229 (220b0f7): TIE (149 = 149, 4.4 = 4.4 s) -> ON by "improvement is improvement". 155635 (first 8 digits torn off, no printed read)
  = known cropper miss, left. The 5 labels that got a layout only with the Digit Locator: true boxes eye-checked, all right.
  **Card card-20261218-235105 (be34554, build 557):** **Two Against One ON** (LR_NO_TWO_VS_ONE=1 off; Fusion.fuse: Digit Reader >= 0.5 and barcode
  bars >= 0.25 agreeing on a digit that the Text Reader reads differently -> the Text Reader loses its clear-print right there): off breaks 0031/s1,
  0068/s1, 0069/s2. **FNC1 Anchor ON** (LR_NO_FNC1_ANCHOR=1 off; Code128Partial.findFnc1: a barcode cut at both ends has no start / stop pattern and no
  true outer bars; the FNC1 between "420 ZIP" and the tracking number, with a digit symbol before and two after, places the grid; evidence tagged
  fncSlot counts only for layouts with their FNC1 in that slot): off breaks 0068 both seeds + 0069/s2. **USPS Barcode Area Only ON**
  (LR_NO_USPS_AREA_ONLY=1 off; bars measured outside the USPS half no longer count for the USPS number: on 0068 the UPS 1Z barcode's digits had
  been taken as USPS digits 21-26 because the UPS block was not recognised by its text): same answers, right answers surer (0068 42 / 69 -> 74 / 81%,
  0069 s2 65 -> 83%), no time. **Bar Gain Anchors ON** (LR_NO_GAIN_ANCHORS=1 off; start / stop patterns matched allowing fattened bars): same
  answers, right answers surer (0031 86 / 91 -> 91 / 94%, 0068 64 / 74 -> 74 / 81%), no time. No new confident-wrong on any. Now: 0031 right 91 / 94%,
  0068 right 74 / 81% (behind the UPS stop), 0069 right on seed 2 (83%), 2nd at 29% on seed 1 (nothing reads digit 22 under the streak). Repeat
  Failures page version 47: 0031 and 0068 taken off (cured; both owner notes answered), counts refreshed. **Next export: watch for "USPS barcode
  area only: left out" lines on labels WITHOUT a UPS half (would mean a wrong USPS area) and any wrong answer at >= 90% (Two Against One).**
- **Dec 17-18 (review page, guard, runner v14):** Review Guard + owner-review rules live (see rules above); two trainings started before the review were
  cancelled, (retrain done Dec 18, see Digit model) (then keep-or-drop card vs
  card-20261217-213104, then `tools/review_clear.py`). Page (version 33): 4,846 crops, 194 tool-cut replacements for the owner's reds are Unconfirmed
  (**must be redone by hand: `tools/hand_crop.py`, review/hand_cases.txt has 19 more red positions**), UPS reds 1ZH5A091 p6 / 1Z1969JF p6 + 4 typed UPS
  corrections not applied. Yellow boxes (boxes.json, eye OK in boxes_eye.json, published with the page): cutter boxes + snap onto ink, 3 eye rounds by
  helper agents, 144 number lines pass; hand-set lines (cutter could not): 9200190392589600278950, 9434650899562237364267, 92612909815791581344034416,
  92612909886922581003660091; no boxes (failed twice or wrong picture): 92612903368622541526258403, 92612904851068571183210173, 9361289684070711835211,
  92612903102478541514848167, 9434650106151175671291, single boxes 9336...5903 p15, 9361...0767 p16; 35 tracking numbers still have no number line
  picture (23 without an archived photo; UPS lines need their own cutter). Page positions fixed (skipped digit upstream): 9202090368442377203324 `real`
  p14-19 -> p15-20, 9405551903982862235938 `real` p2 -> p1 (files / training labels untouched; marks moved or cleared). Synthetic check (owner, Dec 18;
  two helper agents, all 4,846 vs a sheet of made-up digits): none from the generator; every crop traces to an owner photo. Odd one: **92612903439198541476399411
  (photo 20261207-175533, export 20261211-0834; on the page as `new` 26, `exam` 12, rc 21): digits torn into a row-by-row zigzag = looks like a frame-saving
  artefact, not print damage; owner asked whether to remove it from the damaged exam.** Bad cuts seen there: rc1 of 92612968995521571327021675 (bars only),
  rc3 of 92612999944006581344818619 (barcode pieces), 9361289684070651666425 rc3 (noise only).
  **Runner:** PC training job 20261217-222755-8a35d5 hung at "Made 65931 of about 66000 practice examples" (cause unknown; no log came back). Found: the
  box stall watch was blind since v12 (find matched the folder live/). **v14 (91a08e1, needs box image + reinstall):** job logic (run-job.sh) comes from
  the job's commit inside the sandbox (fixes by push, no reinstall), FAILED results carry the runner log + last box status, stall watch fixed (-type f,
  live/stall.txt per stage), silence limit 35 min. **Chain: `[build rootfs]` must be in the HEAD commit's message** -> re-pin RootfsUrl/RootfsSha in
  Install-Runner.ps1 -> Windows CI -> get-installer pin -> owner runs Reinstall-Runner.bat -> test job (the now-working stall watch may stop quiet-but-healthy
  stages: watch the first jobs). Open: heartbeat status frame from BoxRun, CI case "job that only sleeps -> 125", freeze recorder for training jobs.
- **Dec 18 (owner pressed Done; marks snapshot marks5 applied):** Red / Super Red out of training and the damaged exam (zigzag label
  92612903439198541476399411 = Super Red by the owner: 12 exam files out, never_crop.txt 26 positions; **damaged exam now 233 digits**). Owner: the old
  reds were still on the page beside their replacements -> rule "a replacement takes the red one's place" (hand_crop.py --marks prunes; review/retired.json).
  167 Red entries off the page, 43 unmarked tool-cut alternates (3 exam labels) removed, **48 hand recrops (boxes by eye by helper agents, checked on one
  sheet; training/hand_boxes.csv, 5th value = quarter turns for sideways photos; HandCropTest blanks everything outside the box) on page version 34 as
  Unconfirmed: exam 17, UPS sticker 16, USPS 13, UPS 2. NO TRAINING until the owner marks these 48** (then review_done.py, keep-or-drop card vs
  card-20261217-213104, review_clear.py). 68 green replacements = cropper test cases (not started). The 6 typed UPS corrections are already in
  ups_crops/labels.csv (review_done.py keeps listing them). Runner: 3242858 made build.yml's rootfs job startable by hand (input `rootfs`) and built the v14 box image. v14 chain: rootfs-539 pinned (ddf7bac), Windows CI passed, get-installer pinned to ddf7bac (0a34df4), Reinstall-Runner.bat pinned to 0a34df4 -> owner reinstalled Dec 18 (Recover.ps1 had been missing since Dec 16 = v12 self-repair never installed: Avast / Total AV blocked it; owner whitelisted Audit.ps1 + Recover.ps1; two real-time antivirus programs may slow the box), signing key unchanged; test core-test 20261218-010133-63634b EXIT 0 (245 tests), AUDIT PASS. **Dec 18 marks9: review_done.py = TRAINING MAY START; PC train 20261218-010729-bcd941 (old recipe, 12 epochs, e1539a5) -> keep-or-drop card vs card-20261217-213104 -> review_clear.py.** **That train FAILED (box silent 35 min at "Made 65132 of about 66000" practice examples, like Dec 17). Found: the box's /bin/sh is dash, whose kill refuses "--": every group kill in run-job.sh (stall, .stop, out of memory) was a silent no-op until Dec 18 (9276c61 fixes it; prepush.sh now refuses `kill -X --` and dash syntax errors in box scripts). Stall watch now writes stall-diag.txt (processes, wchan, java thread dump) and sys.txt "quiet N s". Same generator in the container: clean in 2.3 min -> PC hang cause unknown, read stall-diag.txt if it recurs. Retrain 20261218-032940-7b7bd6 (9276c61).** **Retrain 7b7bd6 FAILED too: stopped at the Benchmark step ("With digit_classifier"), which wrote live progress only per model -> 30 min of no change = stall watch stop (a healthy step, not a hang). Fixed: Benchmark writes progress per label; stall_diag also dumps every other JVM in the box (the gradle daemon / test worker leave the job's group). Rule (owner, Dec 18): before any full PC training, a Baby Training (`pcjob submit --kind train --recipe old --scale 0.05 --epochs 1`) must pass every stage; its models are never committed.** **Dec 18 night (autopilot):** Baby Training 044222-154f7b stalled after the Benchmark's last label: a thread pool left running (RecoveryPipeline side pool) kept the JVM alive -> a500511 shuts the pool down always, Benchmark names leftover threads and exits. Baby rerun 20261218-053216-a94ffc on baf8775. Runner window CPU/RAM/GPU rings + get-installer stops the runner tasks before writing files (907db74, pinned 3e5cadf / bat b5df74e); live views baf8775 (stage strip live/stages.txt, gradle task live/build.txt, practice wall of real Digit Crops in training, final fit / CV panels): Dashboard changed -> Windows CI -> get-installer + bat pin -> **owner runs Reinstall-Runner.bat**. **Phase 1 On Every Core ON** (card-20261218-053238: 74/74 per seed both ways, rank 0.943 both, no confident-wrong, 4.4 vs 4.7 s/scan = -7%; LR_NO_PHASE1_CORES=1 off, card test OffPhase1Cores). Sideways card card-20261218-051410: off loses 0184 both seeds (148 -> 146 right), off +19% time -> Sideways Label Check stays ON. ReportCardSpeedTest turns photos upright. APKs 542-545. **Cropper test cases (Dec 18, marks9: 114 green replacements; 64 were cut by the current tool = fixed):** **CropsFromPhotoTest never loaded the Digit Locator (fixed Dec 18; LR_NO_LOCATOR=1 = grid): every cutter-test cut before (review_page.py cuts, recut/, the 194 tool-cut replacements) was the old digit grid, not the app's cropper.** With the locator: upright USPS 22 of 22 hand boxes hit (IoU 0.76-0.95; 093624 p1/p2/p4 0.26-0.33 -> 0.80-0.92, 278950 p21 none -> 0.76); sideways photos: CropsFromPhotoTest runs the Sideways Label Check when PHOTOS has no turns field (247b6b1): target-upsgs 8 hand boxes IoU 0.34-0.76 (were across the line); UPS sticker photo.jpg needs the 1Z cutter; UPS 1Z lines have no cutter (3).
- **CPU audit (owner, Dec 18; detail + next steps: `docs/efficiency-audit.md`, last section):** speed-only changes, every answer bit-identical
  (Same Answer Check = `SameAnswerTest`, docs/training-and-tests.md): text models one thread per call on the desktop (LR_ORT_THREADS), hot loops in bar
  measuring / Data Matrix Repair / alignment / blur, CaseParallel no longer waits behind a slow scan, Benchmark cases side by side (LR_BENCH_THREADS),
  Photo-Exam Digit Reader Model trains beside the shipped one (LR_TRAIN_SERIAL=1 = old; Baby Training 20261218-140057-64e174 passed), **Digit Reader On
  Every Core ON** (LR_NO_DIGIT_CORES=1 off; card test OffDigitReaderEveryCore: no difference on the PC, phone decides). Container: wall -33%, CPU -39%.
  PC Report Card job (All On): 338 -> 187 s of scanning, 149 right, no confident-wrong, rank 0.947 (cards 20261218-132403-84f104 old, -133314-9cde1e,
  -135141-4cd874). **Per-scan card seconds are comparable only from 845c56b on** (workers stay busy now: 4.3 s). APKs 549, 550. Next: phone thread
  pools / repeated combining (needs the next export's timers), burst cache or card-as-one-job on the PC, parallel training seeds. **Next export: "digit
  model" / "digit locator" stage times and whole-scan time vs build 548.**
  **Second round (Dec 18, build 551; docs/efficiency-audit.md end):** more labels at once on the PC = no gain (7 / 10 / 15 at once: 187 / 189 / 197 s; the
  30 threads are full at 7, memory is not the limit; PC has 64 GB, the box gets 60%); burst cache / card as one job not built (fresh sandbox per job, one
  test name per job); **final-model seeds train side by side** (cv_digits.py; LR_TRAIN_SERIAL=1 old; Baby Training 20261218-155258-5e5bab passed, 211 s;
  the time gain shows only on a full training); **Five Looks Per Digit ON (owner, Dec 18; build 552)** (card TIE 149 = 149, +3% on the PC, held-out Digit Crops sure-wrong 2 -> 1 and 4 -> 0;
  next export: "digit model" stage time); Three Close Lines (LR_CLOSE_LINES=3) loses: same answers, +32% time.
  **Dec 18 evening (the 3 misread damaged-exam digits; Text Reader leaving digits out):** ...516962 p14 (5 read 6) / p19 (3 read 8) = heavy print
  fills the digits' openings; ...559365 p3 (1 read 4, never sure) = off-centre Digit Crop. Rejected: thinning the ink at read time (helps bold, breaks
  faint: damaged exam 230 -> 225; no safe trigger) and Heavy Print Copies as a training recipe (one-fold trial: 227 / 228 old vs 229 / 226, noise; the old
  recipe read both digits right there = run-to-run variation; recipe not kept). Tools: mltools debug/DigitWhyTest (WHY=<files>), DigitLooksTest.
  Text Reader: number lines are NOT squeezed (1 of 216 wider than the input); one read per archived photo (LineSqueezeTest, SQUEEZE=<photos.list>): 176
  of 216 right, 5 wrong by one digit of a repeated run; old reader (LR_PPOCR5) 177 of 215 = no cure; two halves = no gain. **Stretched Line Read
  (LR_STRETCH_LINES=1, card test OnStretchedLineRead; long lines pulled sideways to fill the reader's input): single reads 182 vs 176, but Report Card
  card 20261218-180612-6531d5 / -180618-67ff05 (7057931): broke 0031/s2, fixed 0, +6% time -> LOSES, stays OFF.** Build 553 (= 552 behaviour).
  **Combine Once ON (Dec 18 evening; LR_NO_COMBINE_ONCE=1 off; card test OffCombineOnce; build 554):** RecoveryPipeline.checkpoint keeps a fingerprint
  of the evidence (evidenceMark); with nothing new since the last combining step its result stands (log "combine once: nothing new ..."). Same Answer
  Check byte-identical (10 photos; **SameAnswerTest needs `--rerun`: gradle reuses the last run when only an LR_ switch changed**, scratch same/run.sh has
  it now). Report Card card 20261218-185242-6836aa / -185247-98f1b4 (889763b): 149 = 149, every row identical (only which photo's Barcode Peek read first
  on 0186 s1), 4.4 = 4.4 s -> the PC shows nothing, the phone decides. **Next export: count "combine once" lines and the time between checkpoints.** Not
  done: the final combining step still repeats the last checkpoint (it writes the scan log); reuse it only if the phone still shows seconds there.
  **Without the websites (owner asked, Dec 18; card 20261218-135141-4cd874, 158 scans):** USPS answer right 149 (94%): 89 proven by a barcode read,
  51 right at >= 90%, 9 right under 90%; wrong 9 (5 packages), none shown at >= 90%.
  **Owner notes on Repeat Failures (Dec 18, not done yet):** 0031: find why the combining step lets the Text Reader outvote Digit Reader + barcode bars,
  tweak or re-weight without hurting any other label; 0068: no Data Matrix on that label (Data Matrix Repair is not a failure there unless it thinks it
  sees one), USPS barcode is almost complete across -> look at why the Damaged Barcode Solver doesn't finish it; plus the 0068 final-answer slip.
- **Runner loose ends (Dec 18 evening):** box stall test `tools/pc-runner/ci/box-stall-test.sh` (a job that only sleeps ends STALLED / exit 125
  in ~3 min; workflow "PC runner box test"; prepush.sh runs it when box files change); freeze record for training jobs (`training/freeze.py`:
  Python stacks land in stall-diag.txt when the stall watch fires); BoxRun heartbeat status frame every 2 min (**Windows side: live only after the
  next Reinstall-Runner.bat**; silence limit stays 35 min). No live views for LayoutToolTest / WarpReadTest / ReportCardOnePhotoTest: they are
  not runner jobs. **Owner (Dec 18): all UPS work waits for the next export** (UPS Character Locator, 1Z cutter, UPS cropper test cases).
  **Layout Tool cache finished (Dec 18 evening; scratch layout-all/cache, log layout4.log):** 217 photos with true boxes (117 intact, 100 damaged;
  was 119); 29 of the archive's photos give no layout (no true boxes possible: 15 damaged, 14 intact). The 127 photos of this run, current cropper:
  intact 944 of 977 digits hit (96.6%), 36 of 42 labels all hit; damaged 27 of 45 graded digits, 50 of 56 labels all hit. Runner v-next pinned:
  get-installer ba1020b, Reinstall-Runner.bat 8959ea1 (Windows test + box test passed on eab0a6d; build 555 = 554 scanning).
  **Layout Tool true boxes eye-checked (owner asked, Dec 18 night):** helper agents on all 217 number lines (scratch truebox/sheets), Claude on all
  20 flagged + 18 others: no line had boxes on a neighbouring digit unnoticed; **10 with wrong true boxes are in `training/layout_bad_truth.txt`**
  (LayoutToolTest skips them; cache index 207, the rest in index.bad.txt; fix = true boxes by hand). Borderline, kept: 20261201-181243, 20261204-154838
  (vertical clipping only). **photos.list line 132 (photos/other/p8_small.png) names 92612909888642571048257340 but the print reads 9261 2909 8157 9058
  1324 ...40 = the exam package ...653140: owner asked whether to correct it (adds one exam photo of that failing package to the Report Card).**
  The 11 training Digit Crops of ...7340 come from its other photos (positions match 8886 4257). No owner review section was built (not needed).
  **Owner (Dec 18 night): don't correct it; at the NEXT EXPORT put one of the new labels into that slot** (replace photos.list line 132 in place:
  new photo path|its true number; never delete the line: the runner numbers photos by list order, p8_small = card id 0121, removing it would shift
  0122-0253). Until then the line stays as it is: ignore p8_small in training-photo tests (it is filed as a training package, so no card scans it).
  **LayoutToolTest never loaded the Digit Locator either (fixed Dec 18 night; it now loads the shipped one by default and prints "boxes by the
  Digit Locator"; LR_NO_LOCATOR=1 = digit grid): every Layout Tool score before this (Dec 16 95.3%, tonight's 96.6%) graded the old digit grid.**
  Same photos, eye-checked true boxes (scratch layout-grid vs layout-now, logs layout5 / layout6): intact digit grid 2,477 of 2,508 hit (98.8%), 19
  off, 12 missing, 105 of 110 labels all hit -> **Digit Locator 2,500 of 2,508 (99.7%), 0 off, 8 missing, 108 of 110** (left: 20261205-144708 and
  20261215-175717, positions 23-26 not boxed). Damaged labels: grid 58 of 103 graded (22 off) vs locator 67 of 95 (0 off), but not like for like:
  a damaged label's true boxes are built from the cropper's own boxes, so the graded digits differ per run (5 more labels got a layout with the
  locator; their true boxes are not eye-checked yet).
  **True boxes by hand (Dec 18 night; `training/layout_hand_truth.txt`, whole-photo pixels, "-" = digit not on the paper, not graded; LayoutToolTest
  method `hand`):** 8 of the 10 left-out lines (two helper agents, boxes agree; Claude checked every box); layout_bad_truth.txt keeps only p8_small and
  the zigzag Super Red label. Digit Locator on them: 160540 / ep / l2_reprint / 145247 / 175553 (creased) / 160841 (wavy) every digit hit; **misses =
  the cropper cases: 20261202-155635 (first 8 digits torn off: 14 boxes off, laid out as if the line were whole, last 4 not boxed) and
  20261217-160709 (curl: positions 23-26 not boxed) = the third 26-digit label that stops after 22 (with 144708, 175717).** Owner asked (Dec 18):
  cropper after whole-label straightening? Curved / wavy lines already all hit; to measure: Layout Tool on a straightened frame vs as is.
- **Yellow box page bug (owner, Dec 18, page version 35):** the page kept the box of the first Digit Crop opened on a number line when stepping to the
  next one (boxes.json was right; every earlier check looked at the data, never at the page). Fixed (placeBox on every step); `tools/review_page.py`'s
  browser test now opens every Digit Crop in turn and compares the box drawn with boxes.json (old page: 2,137 of 4,031 wrong). The page exposes
  `window.__lrTest` for that test: keep it. **Lesson: a check of the page means the page as shown in a browser, not its data files.**
- **Owner:** US Eastern time. **Open owner questions:** old reader for UPS stickers only? (reader choice; doesn't change training data)
- **Last full export 20261217-1612 (app 0.1.533 + older; private repo exports/ + photos/20261217-1612, photos.list 268):** 43 scans / 44 photos, 36 right
  on the phone; rerun on the shipped code + this push (Scan Order Lab): 41 of 43 right, no confident-wrong; left: 151551 (Target Ground Saver, print streaks
  over the last 4 digits + barcode end: wrong at 53%, a 22-digit number on top) and 121326 (old app, UPS pieces glued over the USPS half). +489 Digit Crops
  to training (9 rejected by eye: 9336...5903 p14, p17-21 one slot off; ...531412 p11; ...341824 p5, p6; Digit Cropper Score 98.6%), **damaged exam now 262
  digits / 13 labels** (+124: ...834922, ...704645, ...531412, ...341824, ...516962), all 613 on the review page (`add` / `exam`, nw:1); no owner marks
  pending (marks = snapshot marks3). PostageCues 199 packages (+38: 30 start 92, 8 start 93). New label kinds: **UPS Mail Innovations returns label
  (084807: 9261 29 number, "UPS MAIL INNOVATIONS" in the postage box, NO 1Z by design -> the 9261 29 dual-label rule has this one exception;
  `UpsSigns.mailInnovationsOnly` = no UPS confirm when those words are read without another UPS sign)**, Japan Post / Australia Post S10 packets (read by
  barcode), HAZMAT eVS banner + "H" mark (9339 5896, 9336 2896), First-Class Pkg Return Service (9202 0902), TikTok on USPS APIs (9234).
  Phone findings: 2D Code Order found nothing 8 of 8 times (4-39 s), Data Matrix Repair "nothing valid" 18 of 18; 3 of 5 scans that reached it had the
  printed number at 99% after 4 photos (20 / 9 / 32 s lost) -> **Settle Before Repair ON (owner, Dec 17; LR_NO_PLAN_SETTLE=1 off, card test OffSettleBeforeRepair; next export: "settle before repair" lines and the scans it ends)**; Report Card on the grown exam (card-20261217-213104, b18db9f, old digit model = baseline for the retrain): All On 73/73 right per seed (146 right, 2-3: 2, 4+: 2, not listed 8, USPS behind UPS stop 28), rank 0.931, 5.2 s/scan, no confident-wrong; Settle Before Repair on = same answers, +1% time on the PC; 155318 was 99% at 14 s but the website
  check came at 47 s -> **Early Leader Check ON (LR_NO_EARLY_OFFER=1 off; phone answer pass only): a printed number >= 98% share and >= 95% Sureness
  Double-Check after the first 4 photos is offered to the website at once**; text reader drops one of repeated digits ("9999" -> "999") on 155430 / 155810
  (Quick Read 16 of 19 refused; try LR_PPOCR5 on those photos); re-alignment still 28.6 s summed on build 533 (cores did not cure it) -> **APK is now built
  non-debuggable (debug type isDebuggable = false): read the "re-alignment" timers in the next export**, then profile on the phone; false problem flags
  ("answer corrected", "no number found") on mid-scan website takes and UPS stops fixed (AppViewModel). No crashes. Not-UPS lines: IMI x2, Shippo x2, no
  "UPS kept". Heat "severe" at the start of 155430 / 155810. Barcode Peek 268-626 ms, never a read on the phone.
- **Number Line Crops + sticker samples (owner, Dec 17):** ScanCropFinder keeps up to 4 barcodes, each with number_N (under the bars) and above_N (over
  them, = the printed 1Z on UPS labels), as wide as the bars + 1/8 each side (checked on 254 archived photos: full USPS and 1Z lines). Developer Mode now
  keeps a UPS sticker sample from every UPS Sticker read (home button / results), not only Settings > Collect UPS Stickers (it was the only one that saved).
  **Next export: sticker_samples/ count, above_N crops.**
- **Downloaded APK clean-up (owner, Dec 17):** ExportCleanup.sweepApks deletes LabelRescue*.apk in Downloads (this app's package, this version or older)
  with the 10-minute export sweep and at app start; needs "All files access" once (Settings > "Also Delete Downloaded APKs"). Not tried on a phone.
- **Export 20261214-1633 (app 0.1.480 + older):** 21 scans, 16 right (all 3 wrong = one Target Ground Saver package with
  print streaks, 92612999944006581344818619, now in the damaged exam); +246 real Digit Crops (6 rejected); damaged exam 138
  digits / 8 labels (17 retired to training/exam_retired; exam_guard.py checks both). PostageCues 156 packages. Fixed: false UPS
  sign from "UPS GROUND ADVANTAGE" misread (UpsSigns), UPS-stop dual labels no longer logged as problem scans.
  Phone Speed Check (SM-S948U): det GPU 11.8 ms / CPU 62 ms, rec CPU 2.9 ms, digits 0.2 ms -> A5/A9/A10 gain little; text-read
  stage time is outside model inference (profile pre/post-processing instead). Owner decides A5/A9/A10.
- **Digit model:** **Dec 18 retrain shipped (PC train 20261218-062659-923beb, old recipe, 12 epochs, 3,585 real Digit Crops; commit 1363b03, APK 547):** damaged exam 230/233 (= old model on the same exam), val 98.53%. The 3 misses (owner, Dec 18: "fairly easy to my eye", all three stay in the exam): 92612903617224581010559365 p3 1 read 4 (40%), 92612999940562541413516962 p14 5 read 6 (100%) and p19 3 read 8 (99%) = sure-wrong on easy digits: look at why before the next retrain. Keep-or-drop card-20261218-070707 (old, 98f4ffb) vs card-20261218-070727 (new): CHANGE WINS (rule 3): 148 -> 149 right (fixed 0031/s2), broke 0, no confident-wrong, rank 0.943 -> 0.947, 4.3 = 4.3 s/scan. Review page cleared after it (review_clear.py, marks snapshot marks10: 4,684 removed, 0 Unconfirmed; page version 38 empty). Next retrain = after the next export's crops are marked.
  Earlier: Dec 14 retrain shipped (label-rescue-485, models-494; damaged exam 135/138 = 97.8% on the new 138-digit exam;
  Dec 12 was 95.4% on the old 114-digit exam). Keep-or-drop (Dec 15, PC card + container old-model rerun): TIE on right (102/128
  both, 10 new labels identical; shipped models both 138/138 damaged); rank -0.004 all from one already-wrong label (653140 seed 2
  rank 2 -> 12). Strict rule 4 favoured OLD by that one label; owner chose NEW (Dec 15). Dec 14 UPS recipe (UPS1) lost.
- **Reader:** PP-OCRv6 Tiny shipped Dec 14 (TIE, -60% time; LR_PPOCR5=1 = old). UpsStickerReadTest (30 proven 1Z):
  Tiny 23/30, PP-OCRv5 26/30 (2 wrong each).
- **Report Card Dec 16 (0d252a2, card-20261216-0515):** All On 102/128 right (58+58), no confident-wrong, 8.2 s/scan; Focused Re-Read off = TIE,
  +5% slower -> stays ON; A13 LR_AUDIT_DEADLINE and A1 LR_DM_ONE_BUDGET = identical answers, +0% / -1% -> stay OFF (no difference).
  First `=== memory` lines: VM 37.2 GB, lowest free 22.8 GB, 0% stalled, test JVM 5.4 GB + gradle 0.5 GB (32 GB PC has room).
- **Last Report Cards:** PC Dec 15 (3c113a1, 64 exam scans/seed): all-on 102/128 right (+20 UPS stops), rank 0.956, 7.7 s/scan,
  no confident-wrong; every switch kept as is (Data Matrix Repair off breaks 0032; Damaged Barcode Solver off rank -0.008; Adaptive
  Burst off +25% time; others TIE). Slip fix off / Shared Text Boxes on: TIE, 5-6% faster, but jobs run late in the card were
  ~5% faster across the board (Blank Cells off -4% too) -> within timing drift, kept current. UPS card Dec 15 (7c427c2, 24 proven
  photos x 2): 12 UPS right + 36 right USPS answers, rank 1.000, 35.6 s/scan (Dec 13: 105); Burst Fusion/Shipper Patterns/Ranked
  Reading off = TIE, kept on.
- **Combined Evidence Search ON (Dec 16, card-20261216-132852, abee7f0):** 59 vs 58 right per seed (fixed 0168 LT...GB both seeds),
  0 broke, no confident-wrong, rank 0.917 -> 0.932, 7% faster -> rule 3 win; LR_NO_COMBINED=1 off. (Card "time: X vs Y" = changed vs All On.) S10 regex now allows spaces.
- **Ordered Line Read (Dec 16, LR_ORDERED_LINE=1, off; fd2b75a, APK 504):** OcrInterpreter takes a clean 22/26-digit line (all >=0.9,
  9 + 2-5 start, mod10 OK) in character order when the x-position fit misses slots. From Export Last Label 120303 (photo f2's
  99% reads mangled by the fit -> quick finish refused, 25 s barcode audit incl. 7 s Data Matrix rescue on a clean shipper code;
  frames in private repo photos/20261216-last-120303/). Mangle not reproducible on desktop. Card card-20261216-171759: identical
  answers (60/60 both seeds), -2% time -> TIE, stays OFF. Retry after the label is in the exam or the mangle is reproduced.
- **Printed Line Mesh (Dec 16, LR_LINE_MESH=1 + LR_WARP_FRAME=1, off):** image/LineMesh.kt straightens from printed lines/bars when
  Label Corner Finder finds no outline; eye check 129 warps, ~6 bad (box folds); PAD 1.18 keeps the number line; ZXing 17 -> 21/40.
  Cards (e3c3750): identical answers both runs, time -9% then -3% with a fresh All On -> TIE, stays OFF. Layout Tool: mltools debug/LayoutToolTest.kt (Digit Cropper boxes vs true boxes, H/O/M). Dec 16 score (60 photos): intact 728/764 digits hit (95.3%), 32/34 labels; damaged 24/26 labels. Misses: 153558 (intact, 4-4-4-8-2 print: reader digits matched 2 positions off upstream, not the grid fit; a regroup fit was tried and fixed nothing), 151916 wavy drift, 093624/153812 faint print pitch; 160540 fold = wrong true boxes.
- **Scan Planner ON (owner, Dec 17: "the most optimized tool order for every damaged-label scenario, and a way for the app to pick it"; per-label
  orders, not one average order):** RecoveryPipeline `PLAN` (LR_NO_PLAN=1 off; LR_PLAN_OFF=peek,2d,now leaves parts out). No tool is dropped; only the
  order changes and every proof is taken the moment it exists. (1) Quick Read as before; if it says no, **Barcode Peek** (barcode area of the 4 sharpest
  photos, gray + clahe, full readers; one read -> the other photos peeked too) -> **Barcode Order** ends the scan on two reads. (2) After the first 4
  printed-number photos: a barcode read once that the printed number confirms ends the scan (existing confirmedByText rule, less text behind it); then
  ink squares on the audit photo -> **2D Code Order** (tile readers + Data Matrix Repair on that photo now, with the dead print-head columns the barcode
  step would use; not repeated later unless the mask changed), else **Printed Number Order** (as before). (3) Instant confirm: any later barcode read the
  printed number already confirms ends the scan at once. Report Cards Dec 17 (card-20261217-065200, 67716d4): identical rank / top / sureness on all 128
  exam scans, 61/61 right per seed, no confident-wrong, 8.5 -> 6.2 s/scan (-26%; Data Matrix Repair labels -61%, UPS stops -23%, ranked answers -11%).
  **Off, owner decides: Settle Before Repair** (LR_PLAN_SETTLE=1; card test OnSettleBeforeRepair): skips Data Matrix Repair once the audit photo's barcode
  readings settle the answer; would save ~7-25 s on the phone for very sure printed numbers, but 3 of 128 exam scans (0149 x2, 0080 s2) then end right
  at 82-92% instead of proven 100%, and the PC shows no time gain. Tools: Scan Order Lab (mltools debug/ScanOrderLabTest.kt, training photos) +
  `tools/scan_order.py` (docs/training-and-tests.md). Lab baseline (142 training scans, container): ranked answers = 69% of all scan time; a proof sat
  unused up to 11 s; Data Matrix labels waited 18-45 s. Phone logs: Data Matrix Repair 7-42 s per failing photo, audit photo bar measuring ~18 s (next
  phone cost). Not run on a phone yet -> next export: "scan planner:" lines, "barcode peek" ms, 2D Code Order ms, "not repeated" lines. Rejected: reading
  the rest of the printed-number photos after the audit (settles on less text). Animations: close-up scene shows for the two new steps (LiveScanView).
  **UPS card with the planner on (20261217-070746-ea459b vs 033105-9ee72d):** UPS answers identical on all 50 (right 44, in the list 1, no
  confident-wrong), app scans 1,721 -> 1,324 s (-23%). Side effect found there: 4 dual labels x 2 seeds ended on the USPS barcode before their printed 1Z
  was read (User Mode doesn't need it; Developer Mode dual labels do). Fixed (ee07ea0+): every planner ending carries the label text read so far (UPS
  signs, printed 1Z; the early 2D pass too), `Options.upsToo` (app: Developer Mode) reads the 4 sharpest photos' text before a Barcode Peek ending when no
  1Z is in hand (not needed with learn-from-intact: that reads the photo's text at a barcode ending), and the planner no longer switches off under
  learn-from-intact (the owner's phone has it on: every exported barcode ending shows "learn from intact label"). Four-label check (Scan Order Lab,
  LAB_HIDE_UPS=1, LAB_UPS_TOO=1 / LAB_LEARN=1): Developer Mode 4 of 4 with the true 1Z at 93%; User Mode 2 of 4 end without it, by design.
  **Final cards on the shipped code (a60deb1, build 523):** Report Card card-20261217-073424 (All On vs OffScanPlanner): rank / top / sureness identical
  on every row, 61/61 per seed, 6.3 vs 8.4 s per scan (planner off = +33%). UPS card 20261217-074945-4e41b7: UPS answers identical (right 44, in the
  list 1, no confident-wrong), app scans 1,721 -> 1,342 s; only 0132 and 0207 (User Mode Barcode Peek endings, 2-6 s instead of 19-48 s) end without the 1Z.
- **All-Core Barcode Step ON (Dec 17, build after 67e0262; LR_NO_ALL_CORES=1 off):** the first (audit) photo's barcode step ran on one core while the
  others idled (phone scan 120303: 25 s = 9 s measuring area after area, 4 s readers, 2 s 2D crops, 7 s Data Matrix Repair). Its areas are now jobs on
  every core with the 2D pass beside them; readings are joined in the old order (evidence identical: Scan Order Lab, 21 scans, same checkpoints after
  the audit; audit time 304 -> 234 s on 4 container cores). Report Card card-20261217-122954: same answers (only 0068 s1's already-wrong number behind a
  UPS stop moved: a time-limit scan), 5.9 vs 6.2 s/scan (-5%; the PC's cores are shared between scans, the phone should gain more). **Next export: "all-core
  barcode step" lines and "adaptive: audit frame's barcodes took N ms" (was 25-41 s).** Still on one core: Phase 1 (14 photos one after another, 2.3 s on
  the phone; not split yet: found-first and UPS-stop order would change) and Data Matrix Repair's ink squares (7-42 s; next).
  **Settle Before Repair, second version (off, LR_PLAN_SETTLE=1; owner decides):** the repair is left out (stopped when it runs beside the areas) only when
  share and Sureness Double-Check Model are both >= 95% before and after the audit photo's barcode readings; a printed number that sure also holds the 2D
  Code Order back. Same card: answers identical to All-Core alone (0149 and 0080 proven at 100% again = the three errors are gone), no PC time gain.
  **Sureness Double-Check Model:** fitted Dec 7, never refitted (reader, Digit Reader, Digit Locator, Combined Evidence Search changed since); refit data
  job 20261217-123010-b57f69 (SurenessDataTest on the PC) -> training/fit_sureness.py, compare calibration old vs new weights before changing Sureness.W.
- **Export Last Label 082620 (Dec 17, app 0.1.523, first phone scan with the Scan Planner; build 526 = fix):** 9434636208000362069322, plain EasyPost / Vinted
  label, no UPS mark (eye check), round thank-you sticker over the service band; right at 91% in 52.8 s. **Owner: "it started treating it like a ups label".**
  Cause: the label's "ID # 12..." line was read as a "12" start, which the raw-read rule took for "1Z"; UPS Ranked Reading made three 25% 1Z guesses and any UPS
  number makes Developer Mode ask for a UPS confirm. Fix (3d8c8f4): with no UPS sign on the label (UPS barcode, uncorrected 1Z read, UPS zone, UpsSigns words,
  9261 29 start) a "12..." read is not a 1Z (`UpsBurstFusion.rawReads(literalZ)`), log line "UPS reading: no UPS sign on this label". UPS card with the fix
  (20261217-134527-a83df3): right 44, in the list 1, no confident-wrong, every shared row identical to 074945-4e41b7. Merged: training package,
  +20 Digit Crops (p13 rejected by eye: two digits in the box; Digit Cropper Score 95.2%), PostageCues 161 packages, photos.list 223, private repo exports/ +
  photos/20261217-last-082620. Phone timings (one core, before All-Core): Barcode Peek 241 ms (no read), 2D Code Order 5.7 s (Data Matrix Repair 2.6 s + tile
  readers 3.1 s; the label's two Data Matrix codes hold no tracking number), audit photo's barcode step 16.3 s, text reading 28.3 s summed, Digit Locator 4.7 s
  for 14 number lines (336 ms each; Training Pass 128 ms), line reader 7.1 ms/call (waited 0.7 s), order check flags: none. The barcode itself never read
  (heavy print) although it looks clean: a label to try on barcode work.
- **Data Matrix Repair On Every Core ON (Dec 17; LR_NO_DM_CORES=1 off):** DataMatrixRescue.firstOf runs the repair's tries on a photo area (whole area, each
  ink square alone and with thin gaps filled, each square's re-reads) side by side and takes the first result in the old order (unit test: 60 damaged codes,
  one core = four cores). Report Card card-20261217-142751 (dc88e40, AllOn 142753-f39dc1): answers and sureness identical on every row, 5.6 vs 5.9 s/scan
  (-5%). Scan Order Lab (143 training scans, container): one answer moved (20261211-155104, already wrong, a 60 s time-limit scan: repair 3.7 s instead of
  8.9 s on its first photo, so it got further). Tiles of a photo still go one after another (shared `Tried`), tile readers too (3.1 s of the 5.7 s 2D Code Order on phone scan 082620: next).
  **Next export: Data Matrix Repair ms per photo (was 7-42 s).**
- **Sureness Refit ON (Dec 17; LR_SURENESS_FIRST=1 = Dec 7 weights):** data job 20261217-130742-780d6b (314 scans, 73 packages, 4 seeds; first try b57f69
  aborted with SIGABRT after 48 scans, not reproduced, rerun clean). Each package held out: first weights 0 confident-wrong but 71 right answers under 90%;
  refit 1 confident-wrong (0031 s1 at 92%) and 31 under 90%; refit with bias -0.5 (shipped as Sureness.W_REFIT): 0 confident-wrong, 40 under 90%.
  Report Card (same card): answers identical, no confident-wrong, clear right answers 92% -> 98%, 0168 89 -> 91/92%, wrong 0069 61/57 -> 52/37%, right 0049
  54/61 -> 35/42% (the one that got worse). Refit again after the next full export (`python3 -I training/fit_sureness.py <sureness-data.csv>`).
- **Export Last Label 101302 (Dec 17, app 0.1.526, same package as 082620; private repo exports/ + photos/20261217-last-101302, photos.list 224, no new
  Digit Crops):** owner still saw UPS in the live preview. The answer was clean (report "UPS: -", log "no UPS sign on this label"); the live view and the
  mid-scan ups.com check (noteUps) still took "12..." reads as 1Z. Fix: noteUps holds such reads (upsLoose) until a UPS sign shows (UPS barcode, a read
  spelled "1Z", UpsSigns word). **First phone scan with All-Core Barcode Step:** 37.2 s (was 52.8), "all-core barcode step: 6 areas and the 2D pass on 6
  threads" took ~3.7 s (areas were ~16 s on one core); 2D Code Order 8.5 s on one core (Data Matrix Repair 5.5 s + tile readers 3 s), rest = text reading.
- **Not-UPS signs (owner, Dec 17: "rule out the UPS possibility based off of features no UPS label has ever had"):** `PostageCues.notUps` = any cue
  seen on >= 5 labels and never on a 92 label (as of 161 packages: Vinted, EasyPost, IMI, Commercial, Zone, Pitney Bowes, Endicia, Retail, Shippo; follows
  the counts). RecoveryPipeline.ruleOutUps (every ending, via withUps): such a sign drops every guessed UPS number and skips UPS Burst Fusion / Ranked
  Reading / Barcode Repair, unless the label has a real UPS sign (UPS barcode or MaxiCode read, a printed 1Z as it stands, a UPS service word, 9261 29
  start): then UPS is kept and the log says "not-UPS sign ... on a label with a UPS sign: UPS kept (look at this label)" -> **check every export for that
  line** (it means a count is wrong). Log: "not a UPS label: <cue>". Lab on the Vinted label (both photos): no UPS number. UPS card 20261217-153345-9a7807 (3596b00, build 530): right 44, in
  the list 1, no confident-wrong, every row identical to 134527-a83df3.
- **Misprinted barcode (082620 / 101302, helper-agent measurement of the Barcode Crops):** photo sharp, no streaks; the print itself is off: bar/space
  widths step in 0.35-module units, narrowest spaces 0.35-0.45 module, four bars wider than Code 128 allows (one holds a closed 1-module space), symbols
  86-139 px instead of ~98. No filter helps (thinning / fattening / upscales tried with ZXing: nothing). Idea for the Damaged Barcode Solver: Viterbi over
  Code 128 symbols on the 1-D profile with free per-symbol width, 2-4 px bar gain and a "narrow space closed" option, checksum + printed digits as limits.
- **Viterbi Code 128 prototype (Dec 18, mltools debug/ViterbiCode128.kt + ViterbiBarcodeTest, VB_PHOTOS=<private repo>; test only):** misprinted label
  9434636208000362069322: top answer right on 48 of 48 Barcode Crops (ZXing 0, Damaged Barcode Solver sure 32), but only 1 "clean"; archived Damaged
  Barcode Crops (157): 24 clean answers WRONG (pass mod-103 + check digit; wrong layout or reversed) -> UNSAFE as a reader; 5-15 s per crop. Only use would
  be a vote between printed candidates, printed length only, two agreeing row bands, margin vs second path, far fewer layouts. Not in the app.
- **Tile Readers On Every Core ON (Dec 17; LR_NO_TILE_CORES=1 off; Report Card card-20261217-152743: every row identical incl. sureness, 5.6 = 5.6 s on the PC):** twoDPass makes and reads each tile's variants side by
  side (readAhead), then settles the reads tile by tile in the old order. Lab (35 training scans that reach the 2D pass): endings and answers identical
  except the time-limit scan 20261211-155104 (already wrong), 1,282 -> 1,235 s. **Next export: 2D Code Order ms (was 8.5 s) and "tile readers on every core" lines.**
- **Re-test of every off/tie tool (owner, Dec 16-17: "any worse = fail; tie + faster = pass"; fallbacks must be judged where they fire, time on other labels
  is irrelevant):** cards card-20261216-224025 (4ed98c5), -224322, confirm at bf3f73f (All On 61/61 right per seed, rank 0.932, 8.4 s/scan, was 8.7).
  All nine tie tools gave identical answers. **Now ON (build 518):** Shared Text Boxes (-7%; off = +5%; LR_NO_SHARED_BOXES=1), Bar Straightener as a fallback
  (only while no USPS barcode is read; 208 archived Damaged Barcode Crops: +6 read, 0 wrong; LR_NO_BAR_STRAIGHT=1), Label Corner Finder frame (unsure scans;
  WarpReadTest 45 photos: ZXing +2, printed same; LR_NO_WARP_FRAME=1), Ordered Line Read (-3%; LR_NO_ORDERED_LINE=1). **Stay off:** Printed Line Mesh (ZXing +2/45
  but its warp alone loses 3 printed reads), Curved Edge Fit (FAIL: loses 2/45 vs plain fit), Audit Deadline / Data Matrix One Budget (no speed gain),
  Flattened Number Line (fallback-gated since 51ce200: still +7%, no gain), Learned Barcode Positions (+3%, same), Same-Label Digit Matcher (-2%, same),
  Smudge Cleaner Model (+39%, same), Layout Guess Model (FAIL: broke 0132/s2, 0186/s1, +34%). Digit Locator confirm (e099da6): on = off answers, +0% time -> ON.
  **UPS Barcode Repair was built wrong (owner was right):** UPS card (25 proven photos, 1Z symbols hidden, 51ce200; jobs 224635-075907 off / 224638-a8c8f7 on):
  on = off (right 36, in the list 7, missed 7 of 50); its sureness never passes 0.20 (bar is 0.90) even when right; bars alone right 7 of 24 scans (0124, 0126,
  0053 both seeds, 0190 s1 - there the printed read was wrong at 93%). **Next: rebuild** as a fallback that backs/overrules the printed 1Z when it matches a
  printed candidate (two independent sources), fix its sureness scale, re-test with UpsReportCardOnBarcodeRepairTest (prints "UPS Barcode Repair alone").
  **Printed 1Z confident-wrong with symbols hidden (first card that judges pass 2):** 93% wrong on 0159 (J read as 1; J and 1 share a check-digit value),
  0023, 0190, 0050; truth at rank 2 each time; 22X54J/2K1W60/K6B764 are known shippers, so UPS Shipper Patterns should have won: look at it with the rebuild.
- **Sideways Label Check ON (Dec 18; LR_NO_SIDEWAYS=1 off; card test OffSideways):** core/ocr/SidewaysCheck.kt: on the first photo, text boxes standing tall (h >= 2.5 w, >= 4 of them and > 2x the wide ones) -> the 4 tallest read turned each way, the clearer reading (score >= 4 and >= 1.5x) turns every photo (and the Barcode / Number Line Crops) before the scan; LiveScanView step "Turning the label upright". Photo test mltools debug/SidewaysTest.kt (sideways.txt; SIDE_DEBUG=1 prints boxes + reads): 31 photos x 3 ways: 55 of 62 turned ones put back, 7 left sideways, 0 turned the wrong way; 1 as-taken photo turned = corner-bend-rodan-3, whose pixels ARE sideways (JPEG EXIF orientation 6; desktop PhotoKit ignores EXIF) = right; ~165 ms per check (container). Harnesses (Report Card, UPS card, Scan Order Lab, one photo) run it like the app.
- **On:** Box-Led Cut, Sureness Refit 2, Upright Bars, Sticker Hand-Over, ML Kit Barcode Crash Guard, Ground Saver Fixed Digits, Ground Saver Known Starts, Shipper Match, ZIP Hint, Check Digit Fill, Two Against One, FNC1 Anchor, USPS Barcode Area Only, Bar Gain Anchors, Ground Saver Keeps 26, Combine Once, Five Looks Per Digit (LR_NO_DIGIT_LOOKS=1 off; card test OffFiveLooksPerDigit), Digit Reader On Every Core, Phase 1 On Every Core, Sideways Label Check, Settle Before Repair, Number Line Picker, Re-Alignment On Every Core, Early Leader Check, Scan Planner (Barcode Peek, 2D Code Order, instant confirm), All-Core Barcode Step, Data Matrix Repair On Every Core, Sureness Refit, Tile Readers On Every Core, Not-UPS signs, Digit Locator, Combined Evidence Search, Curved Digit Bands, Sureness Double-Check Model, Closer Digit Crop, Adaptive Burst, Number Line Early Stop, Data Matrix
  Repair, UPS Shipper Patterns, UPS Burst Fusion, UPS Ranked Reading (LR_NO_UPS_RANK=1 off), USPS-first order, Early Website
  Check, Auto-take rule, Shared Text Boxes, Bar Straightener (fallback), Label Corner Finder extra frame, Ordered Line Read, Text-Read Cache (LR_NO_READ_CACHE=1 off), Digit Cropper slip fix (SHIFT_GRID; LR_NO_SHIFT=1 off; Dec 15
  card TIE), Blank cells red X (LR_NO_BLANK=1 off). **Off/retired:** Layout Guess Model (not packed), Smudge Cleaner
  Model, Learned Barcode Positions, Flattened Number Line, Same-Label Digit Matcher, DigitTta, UPS Barcode Repair (rebuild pending), Curved Edge Fit, Printed Line Mesh.
- **Review page button (owner, Dec 17):** Developer Mode home screen has "Review Digit Crops" (HomeScreen.REVIEW_PAGE) -> ReviewActivity = the app's
  own browser (WebView, owner: "similar to the ups and USPS website lookup", not a Chrome tab); cookies kept for the claude.ai sign-in, but User Mode's
  website lookup wipes all WebView cookies when it closes (signs the page out). Google sign-in may refuse a WebView: sign in with the email code instead.
  Dec 19: owner got a white screen after Google sign-in there (Google blocks its sign-in in an app's own browser; never work around that by changing
  the browser's identity); the email-code sign-in worked. Owner: keep the app's own browser as it was (an "open in the phone's browser" button was
  built in 564 and taken out again).
- **Export Last Label 104938 (Dec 17, app 0.1.529, third scan of the Vinted package; private repo exports/ + photos/20261217-last-104938, photos.list 225;
  no new Digit Crops):** owner asked for the order of operations and whether it was efficient. Right at 97% in 46 s; should have ended at Quick Read (~3 s).
  Cause 1: the close re-read of the number line went to the first two lines with 12+ digits ("0901000029882" and the hex "ID 1222e835..." line), never
  to the tracking number line -> Quick Read had 4 agreeing reads (needs 5), the ID-line reads became rival numbers (printed number 10-17% until the
  barcode's bars confirmed it). **Number Line Picker ON (LR_NO_LINE_PICK=1 off; OcrInterpreter.numberLineScore: 2 = digits-only USPS number with a
  holding check digit, 1 = 18+ characters >= 90% digits, 0 = rest; stable sort, top two re-read).** Lab on the three scans of this label: 101302 and
  104938 end at Quick Read in 4.5 s (were 51 s), 082620 38 s (71). Cause 2: the combining step (checkpoint = combine + ranking) ran 4 times at 2.4 / 7 / 7 /
  6.5 s on the phone = ~23 of 46 s, outside every stage timer; its two re-alignment passes were 2.5 s each (desktop: ~0.1 s, so the lab can't show it).
  **Re-Alignment On Every Core ON (LR_NO_REALIGN_CORES=1 off)** + new stage timers "re-alignment" and "re-alignment fusing" -> **next export: read those
  two timers; if the combining step is still seconds, profile it on the phone (consensus / fuse / ranking) and stop re-combining when nothing changed.**
  Report Card card-20261217-182921 (6361a8b, build 533): Number Line Picker 61/61 right both ways, no confident-wrong, picker off = +9% time (5.4 vs
  5.0 s); moved rows: 0080 now ends at Quick Read at 98% (was proven 100% by barcode / Data Matrix), wrong package 653140 (0069 rank 30/31 -> 27/30; 0068 s2
  behind a UPS stop rank 149 -> not listed), 0031 top 77/50 -> 81/54%. Re-Alignment On Every Core: no difference on the PC (5.0 = 5.0 s) -> phone decides.
- **App (Dec 14):** live scan view (ui/LiveScanView.kt) + ScanOutro; Developer Mode two passes (answer pass, then Training
  Pass that keeps training data, in the background since Dec 15); dev dual label (USPS confirm locked until UPS confirmed or
  skipped); logs: crash/hang + last 10 problem scans in every mode, every scan's full log in Developer Mode; a successful
  export wipes them all. Printed label: Data Matrix copies rotated 90 degrees each.
- **Check in the next export:** 9261 29 dual-label sign line (every export), "scan planner:" lines + Barcode Peek / 2D Code Order ms on the phone, "mid-scan website check (UPS)" lines, background Training Pass log lines (waited / paused N x / done after s; Digit Crops vs answer pass), Digit Cropper Score, phone stage times with Tiny + Text-Read Cache, "phase 1 reader times"
  (audit A7), heat lines vs late-scan slowdown, Digit Crop trim (< half), Early Website Check time/no wrong takes, UPS sticker
  answers + ups.com page detection (web test log), 0139-like labels give Digit Crops, ups_crops/, speed_check.txt (owner runs Settings > Phone Speed Check first; decides A5/A9/A10), "text model times" line (wait vs run per scan; decides A5).
- **PC runner fixed** (Dec 15 eve): owner reinstalled ea7c06e; smoke core-test OK (20261215-203334-d3a5b5, 236 tests). Two jobs froze the whole test JVM mid-card (a67e99 OffAdaptiveBurst, 07e7ca AllOn: status clock stopped, 7 scans "running", none at the 180 s cut-off -> watchdog EXIT 125). 8436697: ScanWatch freeze recorder writes files/freeze-N.txt (memory, CPU per thread, thread states, GC.heap_info, Thread.print, JIT log tail) when live status is 75/150 s stale; read it after the next stall. Full card on 8436697 submitted 20:59Z (15 jobs, ids in scratch log card-1215c). New switches (off unless set): LR_AUDIT_DEADLINE=1 (A13), LR_DM_ONE_BUDGET=1 (A1: one Data Matrix rescue budget per scan + ink-square tiles first), LR_MEASURE_DUP=1 (A2 counters only; 0 pixel-identical repeats -> dedupe pointless).
- **Runner reinstalled Dec 16 (new keys, 8053c1b).** Daily-cap bug (refusals burned slots, no FAILED result) fixed in 849a09c.
  **Dec 16 audit** (`tools/pc-runner/AUDIT-2026-12-16.md`, ranked, tagged a/b/c by where the fix lands): cloud side done
  (34fae8d: pcjob wait exit 4 on FAILED/STOPPED/OOM, RESULT REJECTED instead of tracebacks, STOPPED BEFORE START, `queue`
  verb, STALE status, 24 h warning). Windows side = runner v13 (DESIGN.md v13: lost jobs reported, Republish-Pending, bounded
  waits, idle health status, hive-baseline install recovery) + box image pc-runner-rootfs-500 (sized tmpfs, process-group kills,
  honest stall watch). Pin chain (Dec 16 eve: get-installer 830db09 = Label Theatre, bat 313f5df; owner reinstalled, ping OK, floor 36c204f) was: A2 ee65053 (rootfs pin) -> fix dbf220e (install self-test stopped on the normal no-job pipe timeout, a v13 bug) -> fix 4b (Helper name clashes: PowerShell names ignore case, $script:Waiting was the loop's $waiting -> "Count cannot be found" every loop, pings unanswered; $script:Job = loop $job; BoxStatusAt unset -> no status published; sim in container with pwsh 7 caught it) -> get-installer 959656a -> Reinstall-Runner.bat. Rule: never name a $script:X the same (any case) as a loop variable.
  Owner reinstalled 959656a Dec 16 ~08:05Z: idle health status OK, ping answered. Box side B1-B5/B7 done (rootfs-500).
  CI (ci-test.ps1) now fails on a top-level variable sharing a name with a $script: one (6b22c60).
  Lost job Dec 16: 20261216-051509-018034 (All On) taken, never published (cause only in the PC's runner.log; v13 would have
  reported it); All On rerun as 20261216-061041-fb86b5.
- **Runner v12 self-repair (Dec 16, box image pc-runner-rootfs-499):** held runner
  resets WSL itself (SYSTEM Recover task: "wsl", then "deep" = kill WSL processes + hcsdiag); never restarts the PC (owner, Dec 15; CI
  checks no shutdown call); after 3 failed deep resets it asks the owner. `pcjob.py restart [--deep]` + `wait <id>`; a stopped job ends
  its batch. Memory watch (box run-job.sh): `memory=` status line, result `=== memory`, stops a job (137, OUT OF MEMORY) before the VM
  runs out = backstop only (owner: the cure is jobs that fit). CaseParallel workers capped by test heap (~1 GB/case). Next: read the
  memory lines of the next card, then size gradle -Xmx / test heap / workers to the real VM. Never add swap. DESIGN.md v12.
  **DONE Dec 16 (v13):** reinstall stopped "no recorded registry starting point" ($Flags\hive-baseline.txt gone
  between the Dec 15 install and Dec 16; check added Dec 5, not v12) -> owner had to uninstall + make new keys. Find what removed
  it (Audit/Recover/BoxReset/WSL trouble) and make the installer recover without an uninstall, without weakening the audit.
- **PC runner tools:** UPS card: pcjob submit --kind photo-test --test UpsReportCard<X>Test. `report_card_run.py` reuses a
  same-tree All On unless --fresh-allon; --resume LOG re-waits on a log's jobs. `pcjob stop` on a queued job deletes it (never
  starts); a running one ends in 1-2 min, but Dec 15 a stop mid-batch was followed by a WSL timeout (Wsl/Service/WSAETIMEDOUT), box hardening failed, jobs held until a PC restart: stop running jobs only when really needed. Job times: Report Card job ~8 min, Speed 8.5, UPS 14, core-test 1.5, PC train 55.
- **Builds Dec 17:** 526 UPS "12..." fix, 527 review button, 528 Data Matrix Repair On Every Core + Sureness Refit, 529 live-view UPS hold, 530 Not-UPS signs,
  533 Number Line Picker + Re-Alignment On Every Core + review page in an in-app tab, 534 review page in the app's own browser (ReviewActivity),
  532 Tile Readers On Every Core (531's publish step failed "Too many retries": re-dispatched build.yml; wait_release's download can 403 once: rerun it).
- **Pushing:** no push while a build runs (publish 403 = tag on a commit no longer the head; fix: re-dispatch build.yml).
- **Label Corner Finder** (`image/LabelCorners.kt`): extra frame wired in behind LR_WARP_FRAME=1, Report Card TIE twice (Dec 13/14) ->
  off; next only with a text/barcode-line mesh or box-fold split.
- **Audit done Dec 14:** T7, T9, R1, R2 (pcjob preflight), R3, R4, K4, A8 (Phone Speed Check, APK 479+), R8 burst part;
  A11 measured, not built. Open A-items need no owner OK (the audit's "Owner OK: no"); ones that could change answers go in behind a switch and the
  Report Card decides. Dec 14 evening: A12 lazy variants on (LR_NO_LAZY_VARIANTS=1 off), A3 shared text boxes built, off
  (LR_SHARED_BOXES=1 on), A15 not worth it. New card tests: OffDigitCropperSlipFix, OffBlankCells, OnSharedTextBoxes.
  Dec 15 (A8 follow-up, all bit-identical, 7c427c2): phone models ~85 ms/page vs ~480 ms text-read stage, so the gap is Kotlin
  + waiting; contrast boost 3x, downscale 1.6x, line pre/post 26-33 -> 19 ms/page, flat line-reader output (no ~55 MB
  garbage/page). Same-output check: `TextReadProfileTest.digest` (IMGS = file of photo paths).
- **Developer Mode Background Training Pass (owner, Dec 15, built):** dev prints at once like User Mode (also a mid-scan
  website take); Done on the print screen goes home; the Training Pass runs in the background from a per-scan ScanState
  (frames, outputs, log, report), FIFO queue (max 3 waiting; past that the answer pass's data is kept), and pauses while any
  newer answer pass runs (owner: pause old, queue, new scan first); paused time doesn't count against its DataMatrix time
  limit (RecoveryPipeline.pausedMs; answer pass unchanged). Discard stops its pass. Home shows an animated "Collecting
  training data from N labels" card. Saves after a confirm wait for that scan's pass. Review fixes (Dec 15): wake lock renewed
  per scan, paused time also kept out of Adaptive Burst's slow-phone check, export refused while passes/saves are pending,
  history keeps each scan's own mode and website troubles. User Mode live preview (Dec 15): a barcode confirmed on the preview no longer jumps to the print screen; it shows
  the number and waits for Take photo, which needs a frame after the press to read the same number (1.5 s), else drops the live read and bursts. App-wide queue (Dec 15): passes survive the screen closing (hubScope); each queued scan is also kept in private
  filesDir/train_queue/<id>/ (frames + meta, deleted when its pass ends, on discard and on export) and resumes at the next
  start (max 2 tries; Developer Mode off = dropped); resumed/lost lines go to crash_logs/training_passes.txt (exported).
- **Website = confirmed, Done = confirmed (owner, Dec 16):** Developer Mode: a website-proven number (mid-scan take or pasted) and Done on
  the print screen both run confirm(tracking, "photo") (Digit Crops, barcode example, burst, report); ScanState.confirmAsked stops double saves.
- **Website number always prints (Dec 16, from Export Last Label 151723, app 0.1.497):** a UPS-first label (scan stops at the 1Z, no USPS result) whose
  USPS number came from the website opened the typing screen instead of the print screen, and "Mark as confirmed" there never printed. Now useCopied
  always goes to print (UPS-pending dual labels first, as before) and the typing screen's confirm prints too. Audit of every
  print path (Dec 16): also fixed a website-proven number on the typing screen (only filled in the digits) and the same clean label scanned twice in a
  row (cleanShown never reset -> the repeat stayed on results). Left by design: Developer Mode dual label waits for UPS confirm/skip (owner confirmed Dec 16), a different website answer after a clean barcode already printed is ignored. That export: 9261290983853158100383**6497**,
  exam package, private repo exports/ + photos/20261216-last-151723 (photos.list line added: +1 exam photo at the next card), torn sticker residue
  over the number line from digit 24 on (by eye; the log's "dead print-head columns" are that residue), Training Pass read it right at 99%; 0 Digit Crops (0.1.497 had no website-confirm save; exam package anyway).
- **First sure number searches first (owner, Dec 16):** whichever of USPS / UPS the scan is sure of first gets its website check first. USPS side as
  before (barcode read once, steady leader -> USPS.com mid-scan; clean barcode prints). UPS side: a barcode-read 1Z ends the answer pass in ~3 frames and
  ups.com opens (as before); new: a printed 1Z spelled the same in 2 reads with a valid check digit (or a barcode 1Z when a USPS barcode was seen too)
  is offered mid-scan to ups.com (RecoveryPipeline.upsLeaderCheck, Leaders.ups; only with onLeader = phone answer pass, so Report Cards are unchanged);
  the end-of-scan UPS look-up waits for an open mid-scan check and doesn't re-ask the same 1Z (AutoLookup.upsAsked); live banner says "Checking ups.com".
  Not run on a phone yet: check the next export's log for "mid-scan website check (UPS)". **Owner (Dec 16): Developer Mode dual labels print only after both UPS and USPS are confirmed** (Skip UPS stays for
  no-sticker cases). Hole closed: a mid-scan USPS website answer on a dual label (UPS reads seen, UPS not done) is kept (App earlyHeld), the scan goes
  on, and the results screen prints it once UPS is confirmed or skipped. Fastest route to both (owner, Dec 16): a 1Z that ups.com knows counts as
  confirmed at once (also when UPS names no USPS number; results UPS card + mid-scan); with a USPS answer held, ups.com is asked next with the best 1Z so
  far (vm.askUpsNext) and the held number prints the moment UPS is proven; the same 1Z is asked only once per scan. Not run on a phone yet. Owner (Dec 16): UPS always names a USPS number on a dual label, as far as
  he knows -> the "ups.com knows the 1Z but names no USPS number" path should be rare; log it when it happens.
- **9261 29 = dual-label sign (owner, Dec 16):** a 26-digit USPS number starting 9261 29 (website-proven, barcode-read or top guess) makes Developer Mode
  treat the label as dual even with every UPS mark gone (UpsSigns.uspsStart; type-in / sticker / Skip UPS). **Owner: monitor every export that the rule
  holds** - intake.py prints "9261 29 dual-label sign" (that start without a UPS mark; UPS mark with another start); look at each flagged photo by eye
  (helper agent) and report it. Held on all labels so far (postage_eye_notes.txt).
- **Queued for the next retrain / full card:** Export Last Label 20261216-120303 (private repo exports/20261216-last-120303 + photos/, e165e40):
  9361289684071754236812 = exam package (split 1), 0 Digit Crops (no confirm then; fixed above), PostageCues 159 packages (= sum of BASE). **Owner (Dec 16): Digit
  Cropper is the top problem; maximum effort on a cropper that holds in every scenario (a vision model drawing the boxes is allowed).**
- **Digit Locator ON (owner, Dec 16: better Digit Crops count even on an answer tie):** models/digit_locator.lrw + .tflite (1280 wide) = v2 (made-up + 3000
  real strips from 50 non-exam labels; = v1 on the 34 exam labels); phone loads the tflite (falls back to the digit grid on any failure, logged), desktop
  PhotoKit loads the lrw the same fixed-width way; LR_NO_LOCATOR=1 / Report Card test OffDigitLocator = off. Scan log line "digit locator: N number lines
  placed in X s" = its real cost (PC pure Kotlin ~240 ms per line, 15 per damaged scan after the answer cache was widened; phone unknown -> read it in the
  next export; if it is slow there, shrink the model before switching off). Confirming card: AllOn + OffDigitLocator (see below when done).
  History:
  **Digit Locator (Dec 16, off; LR switch = Report Card tests OnDigitLocator / OnDigitLocatorInk):** fusion/DigitLocator.kt: number line cut as a
  48 px strip (digits ~22 px), Digit Locator Model (models/digit_locator.lrw, 275 KB, made-up strips only: mltools LocatorData.kt, training/train_locator.py;
  marks per column: digit centre, group gap, top, bottom) + Stretch-Aware Fit (align: n digits in groups laid over the marks, spacing may drift, reader boxes
  only a hint, unmarked digits settled from the marked ones, strip re-cut at the height the marks show). DigitMarks.kt = ink / sliding Digit Reader marks.
  Shoot-out (mltools CropperShootout.kt on the Layout Tool cache, 49 labels; standalone compile scripts in scratch, redo with gradle): loose hit as
  photographed intact 99.8% (Current 94.5, only miss 160540 = wrong truth) / damaged 100% (98.1); 6 reader boxes only 99.1 / 100 (Digit Grid 89 / 82);
  damage added 99.7 (97.1); left third torn 98.3 (93.9). Ink + Fit: fine clean, breaks under smudges. Downloaded character detector (CRAFT, 83 MB) + Fit:
  no better than our model. Barcode-Anchored Spacing: number line sits at a fixed place per design relative to the barcode's bar ends (Amazon 0.393-0.398
  of barcode width) = backup idea only, needs exact bar ends. **Report Card Dec 16 (card-20261216-191505, 35971ba): TIE, stays OFF** - 60/60 right per seed both ways, no
  confident-wrong, +2% time (Ink + Fit +5%); the only answers that moved are the print-streak package 653140 (already wrong: rank 5/12 -> 43/38), so
  rank -0.002. The exam's failing labels don't fail on box placement, so the card can't show the gain. Shoot-out on 119 labels (75 intact, 44 damaged;
  loose hit / Digit Reader reads true digit): intact 99.2 / 99.8 (Current 96.9 / 97.7), damaged 98.4 / 93.1 (97.6 / 92.3; true boxes 92.9), 6 reader boxes
  only 98.9 intact / 98.4 damaged (Digit Grid 93.2 / 81.3), at an angle 99.2 (96.0), wavy 99.3 (96.6), damage added 97.8 (97.6), left third torn 97.6 (96.4).
  Locator misses: 155635 (damaged, real), ep.jpg + l2_reprint.png (every method misses: check their true boxes), 160540 (wrong truth).
  Phone loader (OnDeviceModels: models/digit_locator.tflite, 1280 wide, not packed yet) + sweep animation (LiveScanView.numberLine, shown when the
  locator is on) are in. Single scan with it: ReportCardOnePhotoTest LOCATOR=1. v2 with real strips (LocatorReal.kt: 3000 strips / 50 non-exam intact labels) = v1 on the 34 exam labels
  (both 100% loose in 7 of 8 conditions) -> v1 kept, v2 not committed. Next: a case for turning it on needs labels where the current cropper costs the answer (phone exports with
  Digit Cropper Score misses), or the cleaner Digit Crops it gives for training. Layout cache at 119 of 220 (LayoutToolTest carries on).
- **False Bad Barcode fixed (Dec 16, Export Last Label 181459, app 0.1.513):** clean UPS Ground Saver label (Shutterfly, 9261 2968..., 1Z1A1T81YW80104434,
  training package, +26 Digit Crops, PostageCues 160); ups.com named the USPS number, the USPS page's card was not "real" and the app said Bad Barcode twice
  (33-35 s each = the guide's 25 s wait on an unclear card). TrackActivity: an unclear card (status next to a "not found" word, or no known status) is no
  longer "USPS doesn't know it": number taken on UPS's word, no Bad Barcode; Bad Barcode only on a clear not-known card. App events now log "USPS card for
  UPS's number ... (unclear / not known): <card text>" -> **read it in the next export** and fix web_guide.js NOT_REAL / KNOWN from the real wording.
  First phone evidence of "mid-scan website check (UPS)" (0.36 s). intake.py's 9261 29 watch now reads single-label exports (report/<id>.txt). That label's
  Digit Crops include the thick black rule printed under the number line (boxes run low; app 513 = before the Digit Locator).
- **UPS rebuild results (Dec 17, UPS card 25 proven photos x 2, symbols hidden; jobs 20261217-024607-874a10 off / -024610-d0194f on, 8d4f303):** printed-1Z
  fixes (ON: contradicting printed reads settled by UPS Shipper Patterns + read counts and capped under 0.9, RecoveryPipeline.settleUpsContest; same-value
  look-alike twins J/1, T/1, Z/7 in UpsPatterns) -> right 36 -> 41 of 50, in the list 7 -> 4; left: 0190 x2, 0050 s2 wrong at 93% (rival was a corrected
  read) -> b37f079 counts corrected reads as rivals: card 20261217-033105-9ee72d = right 44 of 50, in the list 1, NO confident-wrong (build 520); left: 0039 (nothing read), 0130, 0186. **UPS Barcode Repair rebuilt (judge: bar readings vote
  between printed candidates + twins, UpsBarcodeRepair.pick; bars alone by agreeing measurings) = still no gain, stays OFF:** on = off answers, mean 49 vs
  34.5 s; judge margins are noise (10 v 8, 14 v 12 of ~80); bars alone right 6 of 23. Root cause: Code128Partial.measureUps reads these barcodes badly
  although ZXing decodes most of them (they are only hidden for the test) -> next step for the repair = fix the UPS bar measuring (Code Set B/C, counts
  12..20, zone crop) and test it on clean UPS barcodes with known 1Z first (should spell ~all); only then re-judge the repair.
  **UPS bar measuring fixed (Dec 18, 8de987c, APK 548):** Code128Partial.measureUps measures each located barcode area first (LR_NO_UPS_AREAS=1 = whole
  photo only): 21 clean UPS photos (mltools UpsMeasureTest) whole 1Z spelled 5 -> 16 (tight area 18 -> 19), symbols 150 -> 346 of 354; still wrong: 155635,
  144708 (wrong 1Z), 181712 / 154534 / 154924 (start/stop not found). The measuring now runs only with UPS Barcode Repair on (it was the repair's only
  reader = wasted time in the app). UPS cards (8de987c): All On 20261218-074225-22de0d right 44, no confident-wrong, 1,119 s (153345: 1,255 s;
  0186 s1 rank 3 -> not listed, already wrong, new digit model / sideways / phase 1 changed in between); repair on (area-first) 074228-aca414: right 44, no
  confident-wrong (was 41 + 3 confident-wrong on 024610) but = All On answers and +72% time -> **UPS Barcode Repair stays OFF**. Whole-photo card
  20261218-084858-45ea80 (repair on, LR_NO_UPS_AREAS): same 44 right, no confident-wrong, 1,779 s -> area-first ON (measures 346 vs 150 symbols; the
  repair still adds nothing). Runner returned-file names: max 40 characters before the extension (Helper.ps1 kind.files).
  **UPS Character Locator (owner, Dec 17: "do what you think is best"):** build the Digit Locator approach for the 1Z line (label and sticker), behind a
  switch, judged on Character Crop placement, label and sticker separately; owner sends more stickers Dec 17.
- **UPS label font vs sticker font (owner, Dec 17):** training/ups_crops/labels.csv now has a `source` column (label / sticker). All 441 UPS Character
  Crops trace to label photos (415 from report photos, 26 from the in-app cropper) -> all `label`; none looks like the sticker face (helper-agent eye check,
  sheets in scratch upsfont/). Label 1Z lines: ~4 sans styles (condensed medium-bold is typical; heavier; Arial-like; wide bold). Sticker face = much heavier and
  wider, but the archive has ONE sticker sample (stickers/20261214-1633/...1Z095Y8VYW07217717) and only ~5 of its 18 Character Crops are usable (slivers) ->
  the sticker cropper needs work before stickers can train anything. Many label groups hold doubled / underlined / blurred crops (G03, G21, G23, G12, G08,
  G17, G27, G28, G34...): UPS Character Crop quality is a likely reason the Dec 14 UPS recipe lost. Plan (owner OK): judge label and sticker reading
  separately; clean the label crops (eye review) before any UPS Digit Reader; more sticker samples needed (Collect UPS Stickers).
- **Export Last Label (Dev settings, Dec 15, ead86d9):** ZIPs only the last scan (frames, logs, report, all crops) to Downloads as LabelRescue-training-last-<id>-<stamp>.zip (ExportCleanup deletes after 10 min) and removes that scan from the phone/main export. Owner sends these for single problem labels.
- **Runner live views for every job (owner, Dec 18: "the screen = what the job is doing"; tools/pc-runner/LIVE-VIEWS.md):** Label Theatre now also in
  ReportCardSpeedTest, StageTimingTest, QuickScanTest, FrameValueTest, SurenessDataTest, ScanOrderLabTest; UPS card passes the USPS truth; cut.ppm panel
  (number line + boxes + Digit Crops, red = failed) in CropsFromPhotoTest / HandCropTest; SidewaysTest shows before / after. theatre.txt rewritten only on
  a scene change (a hung scan no longer feeds the stall watch). Gaps: LayoutToolTest, WarpReadTest, UpsStickerReadTest, ReportCardOnePhotoTest (need env
  vars, not runner jobs); Dashboard.ps1 unchanged; needs the pinned reinstall (Reinstall-Runner.bat) for the window side.
- **Runner window Classic / Animated toggle (owner, Dec 16; built 06919b0, needs the next reinstall):** button top right; choice in
  %LOCALAPPDATA%\LabelRescueRunner\view.txt. Animated = big glide bar + timer, tiles, scan stages (live/status.txt `stages:`),
  test ticks (live/tests.txt from gradle/live-ticks.gradle.kts), training curves (live.txt curve.N, epoch/epochs). Classic gained
  SCANS/TESTS cards for jobs without panels. **Label Theatre** (Dec 16, Animated, scan jobs): mltools debug/Theatre.kt features the newest running scan
  (theatre.txt + theatre.ppm, step2.ppm; hooks step2/upsLive on that scan only, never `live` - its snapshot calls combine(), which
  changes state; the app always sets live, card scans don't: a known app-vs-card gap) -> label with sweep overlays, at the end
  Digit Crops fly into the number strip coloured by sureness, then the verdict. Display only; answers unchanged. CI: `Dashboard.ps1 -Check -Shot <path>` draws both views on 5 made-up jobs (2 Label Theatre);
  pictures = artifact runner-window-<os> of "PC runner Windows test".
- **Plan order:** speed work (after a fresh export; audit A-items); perspective correction + layout tool; Combined Evidence Search (exam headroom small, Dec 15: of the 3 failing non-UPS exam labels, 0069 has no evidence for its true digits, LT...GB is outside the number list, and 0031 loses only because the clear-print rule (Fusion.unanimous -> EPS_OUTVOTED) outvotes digit model + barcode partial that both have the true 8/9 - that rule came from a real label, so not touched; Dec 14: score every candidate number on all evidence at once -
  partial bars, single digits, Data Matrix pieces, check digit, postage signs - instead of per-reader votes; behind a switch,
  Report Card decides); Burst Merger (frame stacking) once real phone bursts are collected; Barcode Repair Model
  vs Damaged Barcode Solver (not built); UPS Digit Reader only with many more stickers. Later: kiosk. DROPPED (don't propose):
  whole-line digit model, "digit with neighbours" model, better-capture prompts (second angle, slanted flash, move closer; owner takes the best possible pictures, Dec 14).
