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
| Before any training (`[train models]`, PC training) | every Unconfirmed crop marked by the owner + every open data question answered; `docs/training-and-tests.md` **"Training chain" (the one order, steps 1-10)**; after it ships: empty the review page |
| A model, tool or switch is to be turned on, off or replaced | keep-or-drop rule below + Report Card (`docs/training-and-tests.md`); report fixed / broke / time |
| Changing a generator or filter of training data | junk test (`docs/intake-sop.md`, end): automatic ink filter + one helper sheet per damage kind, no readability gate, no owner review |
| Changing a test, running a Report Card | `docs/training-and-tests.md` |
| Any test result comes back | Repeat Failures on the review page (`docs/training-and-tests.md`, Tests); holds nothing up. **Always refresh it (owner, Dec 18 evening; "skip the notes" never means skip the refresh):** usually counts / new entries are added; an entry is removed only when a tool or model change cures it. Page version 81 = counts up to card 20261222-130831 (scratch review/index.html = the page's ONE source; Dec 19: review_page.py had copied an older file over it and versions 48-50 lost the Repeat Failures work: fixed, the script now refuses a page file without that section) |
| Any push that starts a job; choosing where a job runs | `docs/job-routing.md` (check the PC queue first) |
| Submitting, waiting on, stopping PC jobs; runner trouble | `docs/pc-runner-sop.md`: **Runner Job Standard** (route, ping, pushed commit, Baby run first, one waiter; `pcjob.py submit` refuses what breaks it) |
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
| Full export archived (step 2), before anything of it is looked at | `tools/final_exam.py --export <name>` | sets ~20% of the export's NEW packages aside as the final exam (`training/final_exam.txt`): out of every training / table / fit and of the everyday Report Card; `PHOTO_SET=final` scans them for a milestone report only; never tune or debug on them |
| Step 4, before the eye pass | `tools/crop_sheets.py <training_crops> <out> [--rejects f] [--export <name>]` | review sheets + automatic flags; `--export` appends the Digit Cropper Score (only once per real export, never in a test run) |
| Step 4, after the eye pass | `tools/add_crops.py <training_crops> --rejects f [--damaged f] --review <scratch review/> --marks <downloaded marks> [--dry-run]` | copies accepted Digit Crops to training / damaged exam, rows, review page crops.json, exam guard, obeys never_crop.txt; `--dry-run` first |
| Step 4, UPS Character Crops (stickers + label 1Z lines), every export | `tools/add_ups_crops.py --stickers <dir> / --labels <UpsCropsFromPhotoTest OUT> --rejects f --review <scratch review/> --marks <downloaded marks> [--boxes-out f] [--dry-run]` | copies accepted UPS Character Crops to training/ups_crops (labels.csv source `sticker` / `label`), review page kinds `stk` / `ups`, obeys never_crop.txt |
| Owner says done / reviewed; before every training | ArtifactData list `marks` with out_dir, then `tools/review_marks.py --marks <dir> --review <scratch review/>` | removes Red / Super Red, writes the owner approvals (owner_reviewed.csv + owner_review/marks) |
| Step 4, before anything goes on the review page (every export) | gradle `--tests '*.CropsFromPhotoTest'` (FORCE=1) then `tools/review_numbers.py --boxes <digit_boxes.txt> --review <scratch review/>`, then `--check` | number line picture (numbers.json) + yellow digit box (boxes.json) for every crop; `--check` also proves digit count and position of every crop (whole true number, not a piece; digit = character at that position); any problem = not on the page; **yellow boxes: `--fix-positions --sheets <dir>` -> helper agents open every sheet, Claude every flagged one + ~10%, fix by hand (`--set-box`) or `--drop-box`, then `--eye-ok <file>`; `--check` refuses boxes without an eye OK (boxes_eye.json)** |
| Putting an export's crops on the review page (replaces the manual chain) | `tools/review_page.py --review <scratch review/> --export <name>` (`--no-cut` = only re-check) | cutter, number line pictures, yellow boxes, kind / picture / digit count checks, browser test of the filters + marking safety (tools/review_page_test.js); publish only on READY |
| Owner says done / reviewed | ArtifactData list `marks` (out_dir), then `tools/review_done.py --marks <dir>/marks --review <scratch review/>` | applies the marks, lists Unconfirmed, Reds needing a hand recrop (starts hand_cases.txt), green replacements (cropper test cases), typed corrections; prints TRAINING MAY START or NO TRAINING YET |
| review_done.py lists an OPEN typed correction | `tools/typed_corrections.py --marks <dir>/marks` (look at the picture; relabel / re-cut, or `--settle <tracking> <key> --note "..."`) | typed character vs the approved file's label; an OPEN one = NO TRAINING YET; settled ones in training/owner_review/typed_settled.csv (tied to the picture) |
| A Red needs its hand recrop | `tools/hand_crop.py --cases <file> --review <scratch review/> --marks <downloaded marks>` (box by eye per line; `--prune-only`) | cuts like the app (gradle HandCropTest), appends ONE replacement as Unconfirmed, **takes the Red entry it replaces off the page** (owner, Dec 18; remembered in review/retired.json), keeps the box in training/hand_boxes.csv |
| Owner marked hand recrops green (after review_done.py, before training) | `tools/add_replacements.py --marks <dir>/marks --review <scratch review/> [--dry-run]`, then review_done.py again | copies every green replacement (rc* / up*) into the folder of its kind (usps -> training, exam -> damaged exam, ups / stk -> ups_crops); stops with nothing written if a package would change sides (training vs test) |
| Before EVERY push | `tools/prepush.sh` | refuses while a build / training runs, on a failing Review Guard / exam guard / core test / app compile, on photo files, on `[train models]` without LR_TRAIN_OK=1 (set only after review_done.py said TRAINING MAY START) |
| A training has shipped | `tools/review_clear.py --marks <fresh marks> --review <scratch review/>` | empties the page of every marked crop; Unconfirmed stay; refuses while a green entry is in no folder; a Red without a replacement stays; then rebuilds archive.json (Current Model / Current Test) |
| Rebuilding the page's Current Model / Current Test lists | `tools/review_archive.py --review <scratch review/> [--marks <dir>]` | archive.json = every approved file that is no longer a page entry; Current Model = real_crops at the commit of the shipped model (count checked against models/TRAINING.json) |
| Export Last Label arrives | `tools/intake_last.py <export> --out <new scratch folder> [--archive <private repo>]` | intake + scan order check + the short-intake checklist |
| Before any training or push of training data | `training/review_guard.py`, `training/exam_guard.py` | must both pass; the trainers and the Review Guard workflow run the first one themselves |
| Re-cutting Digit Crops from archived photos (reference for hand recrops, upgraded-tool proof) | gradle `--tests '*.CropsFromPhotoTest'` (PHOTOS, OUT; FORCE=1 for labels that don't decode; never `*CropsFromPhotoTest*`: that also starts the UPS cutter) | cuts every located digit, named by the true number |
| Before any push that starts a job / choosing where a job runs | `tools/route.py` | PC queue + runner last seen |
| PC jobs | `tools/pc-runner/cloud/pcjob.py submit / wait / status / queue / stop / ping / restart` | `queue` exits 1 when empty (normal); `wait` exits 4 on a failed job |
| Hand truth boxes for the Layout Tool (damaged labels) | `tools/hand_truth_sheets.py --boxes <digit_boxes.txt> --out <new scratch folder>` then `--fixes f --sheets-again`, `--passed f --write` | sheets with a ruler for the helper agents, applies their fix lines, second-pass sheets, appends passed photos to training/layout_hand_truth.txt |
| Report Card | `tools/report_card_run.py --tests AllOn,<changed> [--dry-run]`, verdicts by `tools/report_card.py` | pre-flight, submit, one waiter, keep-or-drop verdicts |
| A build was pushed | `tools/wait_release.sh <sha> 2400` | waits for the release, downloads the APK, checks the signature |
| Sureness refit after a full export | `training/fit_sureness.py <sureness-data.csv>` | new weights + calibration |
| Intake step 10 | `tools/token_audit.py <session.jsonl>` | where the context went |
| After every full export (Ground Saver tables) | `tools/ground_saver_table.py <private repo>` | prints GroundSaver.kt's known starts + shipper table from the private repo, training packages only |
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
  **Nothing is wiped any more (owner, Dec 19 night):** the status menu also has **Current Model** (what the shipped Digit Reader was trained on)
  and **Current Test** (the damaged exam); green ones stay under Confirmed until a training ships, then move there (`tools/review_archive.py` builds
  `archive.json` from the folders: entries `a` = m / t / w (w = approved, in no shipped model yet, e.g. every UPS Character Crop: shown under
  Confirmed); review_clear.py and review_page.py run it; publish archive.json with the page). **No lock on those two lists (owner, Dec 20: "get rid of the safety entirely"; they mark like Unconfirmed);** a Red /
  Super Red there goes through review_done.py like any other. Held-out photo-exam packages (`e`: 1) show under Current Model AND Current Test (USPS kind). Lists show everything at once (owner trial; `LIM` in the page, 600 = pages). On phones the menu scrolls away. A tile marked in any list stays in place (no jump) until a filter changes (page version 73).
  **Page filters are fixed and permanent (owner, Dec 17; never add one; the two above were added by the owner):** kind = USPS Digit Crops (`k: usps`) / UPS Digit Crops (`ups`) / UPS Sticker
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
- **Junk test for generated training data** (owner, Dec 19; replaces the blind eye test as a gate): automatic ink filter in the generator +
  one quick helper sheet per damage kind (original beside copy: right digit, the damage it claims, not blank / garbled); no readability
  score as a gate; the owner does not review generated copies; real Digit Crops are never removed just for being hard. Full rule:
  `docs/intake-sop.md` (end).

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


## Known state / pending (short; every older entry word for word: `docs/project-notes.md`, "Known state snapshot (CLAUDE.md, Dec 19 afternoon ...)": grep there by tool name, card id, export id or photo id before working on any of it)
- **Export 20261221-1911 (full intake, Dec 21-22; phone was on build 576: tell the owner to update):** 28 scans, no wrong top answer on the
  phone. Archived (photos.list 335 lines, ups.list +12). Final exam: 7 of 28 new packages (training/final_exam.txt). **788 Unconfirmed on the
  review page (391 usps, 189 exam incl. 9 hand recrops, 168 ups, 40 stk): NO TRAINING until the owner marks them; the Digit Crop commit stays
  LOCAL (not pushed) until then (Review Guard), like export 2201.** Digit Cropper Score 97.4%. Left out: 26 Digit Crops of
  92612909815791581383744970 (no photo was saved), the export's own ups_crops/ (no boxes), every Character Crop of a final-exam package, eye
  rejects on final-exam packages. Scan 143137 (final-exam package; Training Pass 230 s after a native crash) only described, never debugged.
  **App fixes:** a no-result scan whose number the owner pasted / confirmed now gets its report + photo (writeReport; scan 182534); a proven 1Z
  with 0 UPS Character Crops gets its printed lines read afterwards on 2 frames (saveUpsCrops; 1 of 17 proven 1Z had any). **Three libbarhopper
  crashes on build 576** (ML Kit barcode reader; crash guard worked): own-process reader still open work. **Rerun on current code: photo 182842
  (training package, printer void) gave 22 of its 26 digits at 93% = confident-wrong** (service words never read, only the 1Z line): switch
  **1Z Means 26 ON** (`LR_NO_1Z_26=1` off; card test Off1ZMeans26; card card-20261222-004526 (46dbdcc, build 584): 186 right of 190 both ways
  (95 exam scans per seed now), rank 0.979, no confident-wrong, 5.3 vs 5.4 s = tie; on because it cures that confident-wrong; UpsSigns.printedOneZ: a printed 1Z of >= 12 characters counts
  like the words SurePost / Ground Saver for the format vote): that photo right at 100% with it. PostageCues counts + GroundSaver tables
  refreshed (training packages only; tools/ground_saver_table.py now also leaves out final-exam packages: it did not before). Review tools:
  review_numbers.py keeps a W / M as one wide character (every 1Z label's W box held half the W); the page keeps a tile in place when a mark
  arrives from another device. Container had no Android SDK: installed to /opt/android-sdk (sdkmanager platforms;android-36, build-tools;36.0.0),
  local.properties sdk.dir. **After-export jobs:** rerun done (above); Sureness refit on data job 20261222-010357-aac73a (471 scans, 110
  packages, training-only fit, lambda 3): shipped weights already give 0 wrong at >= 90% and 34 right answers under 90%, new weights 37 ->
  NOT adopted. Builds 584 (intake fixes), 585 (1Z Means 26 on). **Intake review (step 10):** re-do: the 20-23 hand boxes were first read off a
  downscaled sheet (shifted cuts; always measure on a 10x zoom of the photo); the Digit Crop commit must stay the LAST local commit (code commits
  go under it: detach at the pushed head, commit, push, cherry-pick the crops commit back; tag local-crops-1221). Token audit: 144M tokens, 97%
  context re-reads (164k per turn, 849 turns).
- **Dec 22 afternoon (owner's review of export 1911 + four asks; builds 587, 588):** marks applied (review_done.py, marks1222b): Review Guard
  passes, the Digit Crop commit is pushed (real_crops 4,091, damaged exam 489, ups_crops 979 approved). The owner marked 63 positions Red
  (35 usps + 14 exam on 4 labels, 14 sticker on 3 stickers): **all one cause: the heavy ruled line right under the number line fell into the
  Digit Crop's margin (black bar under the digit); every box was right.** **Ruled Line Blank ON** (`LR_NO_RULE_BLANK=1` off; card test
  OffRuleBlank; CharCrop.render: in the margin beyond the glyph a row inked nearly all the way across, everything beyond it and the ink
  hanging on to it are blanked): 40 training photos: 62 of 720 cuts change, 57 bars gone, none worse (tuned only on 174725 / 182601, not on
  the two final-exam packages among the four). **Upside-Down Label Check ON** (`LR_NO_UPSIDE=1` off; card test OffUpsideDown; SidewaysCheck:
  the 5 widest lying lines read as taken and half-turned, letters count double, turned when half-turned reads >= 1.2x better; the scan's
  turn-upright scene covers it): PC job 20261222-124651-62f3d1 on the 95 exam photos: 89 of 89 upright photos put back when half-turned, no
  as-taken upright photo turned (the 6 "turned" are the photos that really are sideways), 176 ms per check on the PC. Card
  card-20261222-130831 (1b74eff): both 186 right of 190 as All On, rank 0.979, no confident-wrong, 5.3 s both -> ties, ON by their own-job
  result. The owner's upside-down crash itself was never seen (no log yet): next export. **63 hand recrops on the review page (rc1,
  Unconfirmed; cut with Ruled Line Blank on) + 9 older exam ones the owner has not marked = 72 Unconfirmed: NO TRAINING until marked**; then
  review_done.py -> add_replacements.py -> review_done.py -> training chain. **Sticker photo is read too:** a live-confirmed 1Z and the photo's
  own read are compared (vm.useLiveUpsSticker -> readSticker(live)): more than 2 characters apart = another sticker, the photo's number is
  used; photo not read = the live number. **Battery recorder:** DeviceState.battery (level, charging, temperature, mV, power saver) in every
  scan's "phone start / end" line and in every crash record (CrashLog.memory); next export: compare battery / power saver on crashed vs
  clean scans. **tools/crop_sheets.py flag RULED-LINE** (dark row across with clear paper between it and the digit; 50 of the 57 bar cuts,
  0 false on 720): Claude opens every one at intake (the eye pass of export 1911 let 49 through; its Digit Cropper Score 97.4% was wrong).
  The three stickers of export 1911 have no photo.jpg (camera closed on the live read): their hand boxes are on reader_input.jpg.
  **Digit Cropper plan (owner: overhaul / big update / model; Claude's verdict, not started):** the box finder (Digit Locator, a trained
  model) is right on these labels and 99.5% on exam packages; the faults are in the hand-written cut after the box (ruled line, fused bold
  print). So: no second model now; (1) make the cut box-led everywhere (the Digit Locator's box decides, ink only trims it), (2) retrain the
  Digit Locator with every hand box (training/hand_boxes.csv + layout_hand_truth.txt) at each training so each hand recrop teaches it,
  (3) cropper_cases.py must not get worse before any cutter change ships (today 117 of 127 boxes right; it does not grade top / bottom yet).
- **Sticker camera waits for the photo (owner, Dec 22):** a 1Z confirmed on the live preview no longer closes the camera (no photo was ever
  taken or exported): it is held in the background (CameraScreen upsHeld; usable only if a frame read it within 2 s of the press: exactly, or
  for a fused answer a raw read at most 2 characters away) and handed over with the photo once Take sticker photo is pressed
  (vm.useLiveUpsSticker(live, photo)); a photo the camera never returns = the number alone. Reviewed by a fresh agent (2 real findings fixed:
  another sticker's raw reads kept a fused hold alive; hold time stamped late). Not done (owner to decide): reading the photo as well and
  comparing it with the live number. Review page version 80: yellow boxes by hand on the 3 sticker pictures of export 1911 (the tool's sticker
  boxes sat on the wrong characters and had been dropped); 34 entries still without a box (USPS: 14 no-photo fixes, 18 on 2 labels; 2 UPS).
- **Owner's to-do list (Dec 19; not started unless noted):** (1) review every SOP and say what should be added; (2) answer the owner: how much
  tool work does Claude still do by hand, and what is not good enough yet for the tools / models to do it all (list per tool); (3) **review the whole
  Developer Mode: it must collect every kind of data our tools and models need from every label and sticker (USPS Digit Crops, UPS label Character
  Crops, sticker samples, Barcode / Data Matrix / Number Line Crops, bursts, reports, logs), and both export buttons must export all of it** (known
  hole: export 20261218-2201 had no `ups_crops/` at all); (4) **test audit (owner, Dec 19):** for every tool / model, look at its last-run test and decide whether the
  test setup is fair and properly designed for that specific tool / model; fix where needed, rerun, compare old flawed result vs new; then write the
  test setup down permanently per tool / model (docs/training-and-tests.md) so it is not forgotten; (5) **review page audit (owner, Dec 19):** audit the review web page for bugs and make it ironclad (page code, the scripts that build / publish it, a browser test of every function before each publish) so it has no more issues. (6) **runner job standard (owner, Dec 19):** standardize how jobs are sent to the PC runner so they do not fail, crash or hang (one way to submit every job kind, pre-flight checks, Baby run where it applies); write an SOP for it if needed (docs/pc-runner-sop.md). (7) **half-cut weight (owner, Dec 19 night; decide first if worth it):** try different weights for the half-cut copies (today 0.5) to find the best balance. Claude's verdict: not worth a full sweep now: the whole gain is ~3 digits of 323 and seeds differ by ~4, so weights cannot be told apart on today's damaged exam; do it only if the recipe is kept, and then as a small container check (0.25 / 0.5 / 1.0, 3 seeds, judged on damaged exam + half-wiped clean test digits), or when the damaged exam is much bigger.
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
- **Owner's review of the 110 (Dec 19 evening, marks snapshot marks12, review_done.py = TRAINING MAY START):** 107 green; the owner left 3 UPS
  sticker Character Crops of 1ZW0810WYW01084262 (positions 0, 5, 13: blurred, doubled image) to Claude's judgement -> left out (Super Red, written
  to the page's marks by Claude on the owner's word; never_crop.txt). **Gap closed (owner: "do what you think is best, just never mix training
  material and test material"): green hand recrops now go where the Red one was** (`tools/add_replacements.py`; review_marks.py approves rc* / up*
  entries by kind and an old Red mark no longer removes a position whose replacement is green): +20 training, +19 damaged exam (**306 digits**),
  +68 UPS Character Crops; Review Guard 3,821 + 306 + 766 approved. The green replacements of Dec 18 (87 positions) left the page with the Dec 18
  clear and are in no folder: to get them in, re-cut from training/hand_boxes.csv and put them on the page for the owner again (not done).
  Then: Baby Training -> PC training -> keep-or-drop card -> review_clear.py. Owner runs Reinstall-Runner.bat some time. Open question: old reader
  for UPS stickers only? Owner: US Eastern time.
- **Dec 19 night: 49 Unconfirmed on the review page (page version 58): NO TRAINING until the owner marks them.** They are the Dec 18 green hand
  recrops that never reached a folder (49 positions, not 87: usps 13, exam 17, ups 3, stk 16), re-cut from training/hand_boxes.csv with
  tools/hand_crop.py (now: kind from retired.json, never reuses a mark key that already has a mark -> keys rc2 / rc3, no second box row). After the
  owner's "done": marks -> review_done.py -> add_replacements.py -> review_done.py -> full PC training (`pcjob submit --kind train --recipe old
  --epochs 12`) -> card -> review_clear.py. Baby Training passed (job 20261219-183925-e3f8b7) after a fix in training/cv_digits.py (final fit called
  evaluate on a side-by-side seed that is not compiled). review_numbers.py geometry messages count positions from 1 (drop / set-box from 0).
- **To-do item 3, Developer Mode data (Dec 19 night):** cause of "no `ups_crops/` in export 2201" found: the full export (TrainingExport.write) never
  put `ups_crops/` in the ZIP and the clear after it deleted them. Fixed: full export sends them (README + export list count them); UPS Character
  Crops are cut on EVERY Developer Mode scan for each barcode / MaxiCode-proven 1Z (AppViewModel.saveUpsCrops, from saveLearned; no longer only on the
  USPS confirm path, no longer tied to the Save Training Crops switch) and for a 1Z the owner confirms; Export Last Label sends the scan's UPS
  Character Crops by its 1Z numbers (not only after a UPS confirm), plus that scan's sticker samples, crash records and speed_check.txt; a discard
  removes the scan's UPS Character Crops; a sticker photo that could NOT be read is kept at once as an unconfirmed sticker sample; a held sticker
  read is kept when the app's screen model closes. Left out on purpose: all frames in the full export (size; burst samples cover it). Still open
  from the audit: USPS Digit Crops are not saved for an unconfirmed scan without a backed decode or past the per-shipper cap (by design).
- **To-do list progress (Dec 19 night; build 570 = Developer Mode fixes):** (3) done except leftovers noted above. (6) done: Runner Job Standard in
  docs/pc-runner-sop.md; `pcjob.py submit` now refuses: no `--kind`, a commit not on the branch, photo repo not committed / pushed, a training
  without Review Guard + exam guard, a full `train` without a passed Baby Training on the same training/*.py + *.sh; git calls have a time limit;
  box filter is the exact class name from the next rootfs build (today `*Name*` also starts UpsReportCard twins, which skip themselves without UPS
  photos). (1) SOP review: Training chain written (docs/training-and-tests.md); the review's leftovers are all done (stale lines in
  intake-sop.md: retrain route, cutter filter, region samples, card size: fixed Dec 19 night), typed corrections: tools/typed_corrections.py (done Dec 19 night),
  retired.json now has its durable copy in training/owner_review/retired.json (tools/retired_store.py; hand_cases.txt is rebuilt by review_done.py, placed boxes live in training/hand_boxes.csv), after-export jobs (Sureness refit, Ground Saver table, rerun) are checklist items now, runner update chain written (docs/pc-runner-sop.md). (5) review page audit: fixed in page version 59: marks before the saved marks loaded
  are refused, a mark changes only its own keys (document read fresh first), failed saves retry with a red NOT SAVED line, Ctrl / Alt keys never
  mark, unknown mark values = Unconfirmed, unsaved Repeat Failures notes are never overwritten and save on leaving; scripts: review_clear.py guard,
  review_done.py keeps placed hand boxes, adders refuse a mark key that already has a mark. Still open from the audit: number line pictures keyed by
  tracking only (1ZX33954YW61544579 is on the page as sticker and label), Super Red / hand-recrop bookkeeping is per position without kind, no
  freshness stamp on a marks download, overlay caption wording, more page functions in the browser test. (2) and (4) not started.
- **Retrain of Dec 19 night NOT kept (keep-or-drop rule):** PC job 20261219-185817-069b5a (3,834 owner-approved Digit Crops, recipe old, 12
  epochs, 11.5 min): damaged exam 316 of 323 (gate passed), synthetic benchmark 78 of 96 (was 76). Card card-20261219-191527 (ecc3c95, build 572):
  All On 171 right of 176 against 172 (card-20261219-155148): broke 0069/s1 (digits 21-22 "65" read "03", true number second, 87%), nothing fixed,
  no confident-wrong, 5% faster, seed-to-seed difference 0 -> CHANGE LOSES -> models/ put back to the Dec 18 models (build 573). The candidate's
  files stay in labelrescue-results/files/20261219-185817-069b5a. The 3,834 + 323 + 785 approved crops stay in their folders for the next training.
  **Review page not cleared (no training shipped); every entry is marked.** Repeat Failures page version 60. Owner's SOP decisions (Dec 19): the
  damaged exam stays a no-worse gate + Report Card now that it is over 300 digits; region samples are no longer collected (Region Finder has no
  future for now). Stale lines in intake-sop.md / training-and-tests.md / job-routing.md fixed (retrain route = PC Training chain, exact cutter
  filter, hand recrop for eye-rejects, after-export jobs as checklist items, card size).
- **First one-model training NOT kept (Dec 19 night):** PC job 20261219-212848-6d4500 (recipe old, 12 epochs, 2,567 Digit Crops, test packages left out, 8.5 min): damaged exam 317 of 323 (gate passed), benchmark 78 of 96. Card card-20261219-214031 (43d6638, build 574): 171 right of 176 against 172: broke 0069/s1 again (digits 21-22 "65" read "03", true number second, 87%), nothing fixed, no confident-wrong, 5% faster -> CHANGE LOSES -> models/ back to the Dec 18 pair (build 575). Candidate files: labelrescue-results/files/20261219-212848-6d4500. Same loss as job 069b5a: 0069/s1 hangs on two weak digits; 0031/s1 and 0069/s2 stay right but drop to 52% / 70%. Open for the owner: accept one lost label for the clean split, or keep the Dec 18 pair until a retrain passes. Review page not cleared.
- **One-model Digit Reader SHIPPED (Dec 20, build 580):** PC job 20261219-234355-5cca40 (recipe old, 12 epochs, 2,567 Digit Crops, test packages
  left out, seed kept by made-up-digit validation loss): damaged exam 316 of 323 (gate passed). Card card-20261219-235635 (dc3420f): 172 of 176 as
  before, nothing fixed or broke, no confident-wrong, same time (4.8 s) -> tie, kept for the clean split (the owner's switch: model tested = model
  shipped). Review page emptied (tools/review_clear.py, marks15): Current Model 2,567, Current Test 1,267 USPS + 323 damaged exam, Confirmed 785 UPS
  Character Crops; 0 Unconfirmed. An emptied page: review_page.py / review_page_test.js now test on the Current Model list.
  **UPS readers (owner asked Dec 20): not now** (about 20 Character Crops per character, no UPS hold-out); with the next export: UPS hold-out
  first, then a recipe check shared reader vs own UPS reader vs sticker-only.
- **One Digit Reader, test packages never train (owner, Dec 19 night):** the shipped model no longer trains on the held-out photo-exam
  packages; the model tested = the model shipped (`EXCLUDE_EXAM = True` in training/cv_digits.py, same in train_digits.py; one training
  instead of two in train_all.sh; `training/model_split_check.py` in train_all.sh + prepush). Takes effect with the next training that
  passes the gate and the card; until then models/ is the Dec 18 pair (app model trained on the 1,130 exam-package Digit Crops, twin did
  not) and the review page lists those 1,130 under Current Model AND Current Test; afterwards tools/review_archive.py puts them under
  Current Test only. A changed training/*.py means a new Baby Training before the next full one.
- **Sureness weights too (Dec 19 night):** `training/fit_sureness.py` now fits the shipped weights and picks lambda on training packages only and reports the exam scans with exactly those weights (before: fitted on every scan, exam packages included; Sureness Refit 2 in the app is still such a fit: on its data a training-only fit gives the same exam result, 0 wrong at >= 90%). Applies from the next refit.
- **Half-cut recipe (owner's idea, Dec 19 night; NOT trained on the PC yet):** recipes half / halfh / halfv in training/cv_digits.py (real
  Digit Crops with the top / bottom / left / right half wiped, half weight). Container test, exam-model style, 3 seeds, 12 epochs: damaged exam
  normal 315 / 313 / 317, half 318 / 318 / 317, across-only and down-only no gain; clean and made-up digits unchanged. **Blind eye test (fresh
  agent, 100 samples): 77 right; top wiped 14 of 25, left wiped 17 of 25, bottom wiped 22, right wiped 24; the owner then replaced that test by
  the junk test (above), so the recipe goes on unchanged.** Junk test done (Dec 19 night): filter leaves out ~1% (kept ink < 12 px or < 20%), helper sheet of 100 original / copy pairs: no blank, garbled or mislabelled copy; the wiped half now takes the Digit Crop's own paper tone (was pure white). Training code changed after Baby job 20261219-202015-4042d5: new Baby Training before the full one. **Recipe decision (PC job 20261219-211312-18830e, 5-fold, 1,545 real Digit Crops): half-cut DOES NOT WIN:** clean digits 99.55% vs 99.74% (only old right 4, only half-cut right 1; seed noise 0.13 points), damaged exam +0.2 points (seed noise 0.4), UPS 95.4 vs 95.0% -> recipe stays `old`; no full training with half-cut. Baby 20261219-205938-766d79 passed (exception alias worked, one-model files identical). Runner update for the new recipe names is in Helper.ps1 (needs
  Reinstall-Runner.bat); until then `training/recipe_exception.txt` (`sliver=half`: a PC job sent with recipe sliver trains half; owner's
  exception, delete the file after the reinstall). Chain when decided: digits-cv (`--runs old1,old2,sliver1 --challenger sliver1`) -> Baby ->
  full training -> card. Scratch: half/res/*.json, eye/.
- **Dec 20, "work on those 5" (builds 581, 582):** (1) **Split Side Cut ON** (`LR_NO_SPLIT_SIDE=1` off; card test OffSplitSideCut): on fused heavy
  print a side of the found glyph that is only an equal-split boundary becomes the least-ink column within 15% of the box width around the box's
  side, no margin there. Photo 20261218-171815: every cut side within 3 px of the hand truth (before up to 15 px off). Cropper cases
  (tools/cropper_cases.py now grades cut sides from CropsFromPhotoTest's digit_cuts.txt): worse side off > 25% of the digit width 13 -> 9 of 61,
  none worse by eye (42 changed cuts); the rest are box faults (093624, 181410, 154924 position 0). Card card-20261220-003552 (602c6af): 172 of
  176 both ways, no confident-wrong, same time -> ON by its own-job score. (2) **Hand truth for damaged labels:** `tools/hand_truth_sheets.py`
  (sheets with ruler -> two helper agents -> fixes -> second helper pass -> Claude opens every changed sheet + ~10%): 36 damaged photos of exam
  packages added to training/layout_hand_truth.txt (46 photos now; 20261201-181508 left out: tops / bottoms on a slanted line not settled).
  Layout Tool `ONLY=damaged`: **exam packages 846 of 850 digits hit (99.5%), 0 off, 4 missing** (2 = position 23, a very faint 1, on 0069's label
  154846 / 172055); training packages 111 of 140 (155635: 18 off by a shift, known miss); 9 damaged labels had "no layout": hand truth added Dec 21 (2 pairs of re-encoded duplicate photos, 1 byte-identical pair, 172521 partly faded under tape, 2 sideways UPS-GS labels). Grader fixed Dec 21 (warp-frame boxes mapped back, barcode bar positions = missing): damaged 1,007 of 1,128 hit, 0 off; 021511 / 072238 26 of 26; the other 7 get only barcode bars from the app (no printed-digit boxes). The Layout Tool can
  now judge damaged labels of exam packages. (3) Review page audit leftovers done (page 71: one number line picture per kind, never_crop.txt kind
  column, tools/marks_age.py refuses a marks download older than 60 min, wider browser test). (4) To-do (2) answered to the owner (Dec 20).
  (5) **Sticker First ON** (`LR_NO_STICKER_FIRST=1` off; card tests OffStickerFirst, UpsReportCardOffStickerFirst; animation "Reading the UPS
  sticker"): first look shows a sticker print, no USPS sign, no barcode, no 1Z -> the UPS Sticker reader runs at once on the first two frames.
  Torn-sticker photo of Dec 18: 1Z read in 4.5 s (before ~31 s, at the end of the scan). Cards card-20261220-005657 (67f637b) and UPS pair
  (jobs 20261220-010715-d78e61 / -010718-18dc15: 57 of 64 both): no difference -> ON on that one photo's evidence; **check in the next export:
  "sticker first" lines and that no USPS label is taken for a sticker.** 0254 ideas B / C not built (0254 is cured, no failing label to prove
  them). MaxiCode reader waits with the UPS work. Repeat Failures page version 72.
- **Runner window (Dec 20; runner files 226ea00 installed Dec 21 (small text a size up, ~60 fps + frame meter bottom right, priority above normal, stale live files ignored, bar never goes back, "UPS" spelling, Quick Check counts hard labels; checked by shots: idle 62 fps / 3.5 ms, job views 67 fps / 4-6 ms, theatre view with a photo 33 fps / 17.8 ms); runner files 0342828 installed Dec 21 (get-installer 5d5dc27; photos as 32bpp premultiplied bitmaps, bar % = the text line's number, long tile labels shrink to fit; shots of job 20261221-044603-627ed7: theatre view 7.7 ms / 64 fps on a plain shot, 14-16 ms / 37-50 fps during the 8-picture bursts (the capture itself costs time), bar 95% = text 95%; other views 3-4 ms / 60-85 fps); frame log (Dec 21, runner files 0517bfe, get-installer c5c53ff; installed Dec 21): `pcjob.py shot` also brings frames-<hour>.txt = per second frames, longest gap, gaps over 25 / 50 / 100 ms, draw ms, CPU %; a test without its own live view (UPS Report Card, UPS twin) now gets one from ScanWatch: title, scans written, progress):** drawing moved from PowerShell to C# (class LRPaint in Dashboard.ps1; laggy animations). Layout editor: https://claude.ai/artifact/LdnZkzxJTw2FPzpYkautFa (version 3, Dec 21: 7 views from real window pictures, photo areas covered, example text + text sizes). Two new job kinds: `pcjob.py shot --arm N --out <dir>` (window saves pictures of itself for N min, 0-240: one every 20 s + a burst of 8 on each scene's first show / every 2 min; only while the window is open and not minimized; the Helper publishes them to the PRIVATE results repo only: they can show real labels) and `pcjob.py submit --kind layout --layout "scene|id:x,y,w,h[,f];-id;"` (per-scene override in the view's own drawing pixels, ~1471x796 on the owner's screen; optional f = text block font size 6-99, same scale as AF(), from the runner update after 0342828; a moved clock moves est, so the editor always sends est with it; `scene|` alone resets a scene). Block ids: idle = light, title, stage, time; job views = kind, title, stage, bar, clock, est, tiles, strip, scans, curves, ticks, panels, theatre, stageview. Scene names = the view names with '+' -> '_' (e.g. theatre_scans), classic = Animated view off.
- **Numbers now (Dec 19):** Report Card All On 172 right of 176 (88 exam scans per seed), rank 0.977, ~5 s/scan, no confident-wrong
  (card-20261219-155148, 084da47, build 567). UPS card: right 44 of 50, no confident-wrong. Damaged exam 323 digits; Digit Reader
  retrain of Dec 18 shipped (damaged exam 230 / 233 then). photos.list 304 lines (line 132 / card id 0121 = photos/20261218-2201/20261218-181435.jpg;
  never delete a line: card ids follow list order, and card ids are NOT line numbers: take photo + truth from the card CSV). PostageCues 217 packages.
  Text Reader = PP-OCRv6 Tiny (LR_PPOCR5=1 = old). Repeat Failures left: 0069 (right in the last three cards), 0126, 0212 (USPS half behind a UPS
  stop), UPS 0039 / 0130 / 0186.
- **Work open (no owner input needed):** Digit Locator on fused heavy print (171815: 7 positions a few pixels off); cropper miss 175717 (positions
  24-26); `upN` re-cuts of the former Red positions once the cropper cuts them right (cropper_cases.py); UPS work (waits for the next export: UPS
  Character Locator, 1Z cutter, sticker cropper / boxes, UPS Barcode Repair rebuild stays OFF, MaxiCode reader with our own finder); ML Kit barcode
  reader in its own process if a libbarhopper crash shows on build 562+.
- **Rules learned the hard way (keep):** Big photo jobs (Layout Tool, many-photo cutter runs) go to the PC, new tools are pushed switched OFF until their check passes (docs/job-routing.md rule 10, owner Dec 20). Baby Training (`pcjob submit --kind train --recipe old --scale 0.05 --epochs 1`) must pass before any full PC
  training; its models are never committed. `--rerun` on every gradle test whose only change is an LR_ switch or env input. Cutter filter
  `'*.CropsFromPhotoTest'`. A check of the review page means the page in a browser, not its data files. Tables of prior knowledge from TRAINING
  packages only. PowerShell: never name a `$script:X` like a loop variable. Box scripts are dash (`kill -X --` refused). Stop a running PC job only
  when really needed. One scan like the card: `ONE_PHOTO=<file> ONE_TRUTH=<n> SEED=1|2 [UPS_HIDDEN=1] ./gradlew :mltools:test --tests '*OneScanTest*'
  --rerun -q` -> mltools/build/one-scan.txt. Google sign-in fails in the app's own browser (email code works; never change the browser's identity).
- **On:** Ruled Line Blank, Upside-Down Label Check, 1Z Means 26, Torn Line Read (LR_NO_TORN_LINE=1 off; card test OffTornLine; card card-20261220-132819: 172 of 176 both ways, no confident-wrong, +2% time = tie, kept on by its own-job score: damaged labels' Layout Tool hits 957 / 990 -> 992 / 1,005), Split Side Cut, Sticker First, Box-Led Cut, Sureness Refit 2, Upright Bars, Sticker Hand-Over, ML Kit Barcode Crash Guard, Ground Saver Fixed Digits, Ground Saver Known Starts, Shipper Match, ZIP Hint, Check Digit Fill, Two Against One, FNC1 Anchor, USPS Barcode Area Only, Bar Gain Anchors, Ground Saver Keeps 26, Combine Once, Five Looks Per Digit (LR_NO_DIGIT_LOOKS=1 off; card test OffFiveLooksPerDigit), Digit Reader On Every Core, Phase 1 On Every Core, Sideways Label Check, Settle Before Repair, Number Line Picker, Re-Alignment On Every Core, Early Leader Check, Scan Planner (Barcode Peek, 2D Code Order, instant confirm), All-Core Barcode Step, Data Matrix Repair On Every Core, Sureness Refit, Tile Readers On Every Core, Not-UPS signs, Digit Locator, Combined Evidence Search, Curved Digit Bands, Sureness Double-Check Model, Closer Digit Crop, Adaptive Burst, Number Line Early Stop, Data Matrix
  Repair, UPS Shipper Patterns, UPS Burst Fusion, UPS Ranked Reading (LR_NO_UPS_RANK=1 off), USPS-first order, Early Website
  Check, Auto-take rule, Shared Text Boxes, Bar Straightener (fallback), Label Corner Finder extra frame, Ordered Line Read, Text-Read Cache (LR_NO_READ_CACHE=1 off), Digit Cropper slip fix (SHIFT_GRID; LR_NO_SHIFT=1 off; Dec 15
  card TIE), Blank cells red X (LR_NO_BLANK=1 off). **Off/retired:** Layout Guess Model (not packed), Smudge Cleaner
  Model, Learned Barcode Positions, Flattened Number Line, Same-Label Digit Matcher, DigitTta, UPS Barcode Repair (rebuild pending), Curved Edge Fit, Printed Line Mesh.
- **Test audit (to-do 4; Dec 19 night):** the permanent per-tool record is docs/training-and-tests.md, "Test setup per tool / model". Found and fixed:
  the card classes OffDigitLocator / OnDigitLocatorInk never flipped the switch (the Digit Locator was loaded after the switch and turned itself on
  again: both ran as All On since Dec 16); report_card.py's unrecoverable-list tool names never matched; four On classes in the standing card were
  copies of All On; crop_sheets.py scored an empty folder as 100% and could not read the desktop cutter's names; Scan Order Lab defaulted to the exam
  photos (PHOTO_SET must now be named); Layout Tool had no exam / training split and hid its skipped labels. Reruns, card-20261219-222315 (decbf7d):
  Digit Locator off: 172 of 176 both ways, no confident-wrong, -4% time (tie; 0031/s1 sureness 99 -> 78 without it) -> stays ON; ink marks: no
  difference; old Text Reader (PP-OCRv5): same answers, 12.9 s vs 4.8 s per scan -> PP-OCRv6 Tiny stays. Layout Tool (239 labels graded, new OUT):
  intact labels 2,722 of 2,725 digits (exam packages 825 of 825: the Digit Locator is not over-fitted); damaged labels only 185 digits gradable
  (142 hit) and 24 labels not graded at all: **the Layout Tool cannot judge damaged labels** (its truth there is the app's own boxes); a fair damaged
  test needs boxes by hand on the exam packages' damaged photos (open work, Claude by eye; training/hand_boxes.csv has the hand recrops' boxes).
  Owner (Dec 19 night): "do what you think is best" -> (a) the kept training seed is now the one with the lowest made-up-digit validation
  loss; the damaged exam is the strict gate + honest score only (new Baby Training needed); (b) PostageCues.PREFIXES recounted on training packages
  only (training/shipper_prefixes.py now does that); UpsPatterns.KNOWN_SHIPPERS waits for the next export (no UPS hold-out yet); (c) **final exam:**
  PREFIXES card card-20261219-232217 (a6a3330, build 578): 172 of 176 as before, no confident-wrong, same time -> stays. training/recipe_exception.txt
  deleted (half-cut lost; Helper.ps1's new recipe names ride with the next runner update: docs/pc-runner-sop.md "Runner update chain").
  tools/final_exam.py sets ~20% of every new export's new packages aside (training/final_exam.txt; exam_split.is_exam is True for them, the everyday
  card skips them, PHOTO_SET=final scans them; empty until the next export). Sureness Refit 2
  weights were fitted on exam scans too (next refit is training-only). Repeat Failures page version 66.
- **Cropper test cases (Dec 19 night; `python3 -I tools/cropper_cases.py --out <new scratch folder>`):** the app's cutter against the boxes placed
  by hand on former Red positions (training/hand_boxes.csv; 61 USPS cases on 10 photos; 8 turned-frame and 91 UPS cases not graded yet). Boxes: 58
  RIGHT, 3 OFF (20261218-181410 positions 0, 1, 15). The cuts by eye (helper + Claude on the bold-print sheet): 34 good, 21 bad, 6 unsure: **not
  fixed yet on heavy bold print** (20261218-171815 / -171536 / -181333: the box is right but the cut takes a slice of a neighbour or sits off
  centre; Box-Led Cut helps 9 cases, hurts none). So no `upN` re-cuts for the owner yet. A try (blank beyond the box when no glyph is found) changed
  2 cases only: dropped. Next idea: probe those cases with CropProbeTest (which glyph piece is taken, how wide vs the box).
- **Digit Crop saving widened (owner, Dec 19 night; TrainingCrops.save):** a number line with >= 3 troubled positions (a reader misread or was under 90% on the true digit) is kept whole, known shipper or not ("damaged number line, kept whole" in the message); a barcode-proven label past the shipper limit (5) still saves every digit a reader was not sure of ("N hard digit crops saved"). Clean labels of known shippers stay trimmed. On a barcode-proven number, digits no reader agreed with are saved too (agreed_by NONE; crop_sheets.py flags each as NO-READER: Claude opens every one); on an owner-confirmed number without a proving barcode they stay left out.
- **Check in the next export:** NO-READER flags (how many, how many mis-cut), "damaged number line, kept whole" / "hard digit crops saved" messages and whether the Digit Crop trim still holds on clean labels (if most labels are kept whole, raise DAMAGED_MIN); any libbarhopper crash, crash_logs/training_pass_native.txt, "Training pass tried again" line, phase 1 "MlKitBarcode"
  ms and whole-scan time (one-at-a-time gate); "sticker hand-over", "upright bars: left out N", "ZIP barcode read", "combine once" lines; "UPS Character
  Crops for <1Z>: N saved" on every scan with a barcode-proven 1Z + `ups_crops/` present in the FULL export (fixed Dec 19) + sticker sample of a failed sticker photo; "UPSMI" label asks no UPS confirm; 9261 29 dual-label sign line (every export, flagged photos by eye);
  "USPS barcode area only: left out" on labels WITHOUT a UPS half; any wrong answer at >= 90%; "not-UPS sign ... UPS kept" (a count is wrong);
  "USPS card for UPS's number ... (unclear / not known)" wording; "mid-scan website check (UPS)"; "scan planner:" lines, Barcode Peek / 2D Code Order /
  Data Matrix Repair ms, "settle before repair", "all-core barcode step", "tile readers on every core"; "digit model" / "digit locator" stage times,
  "re-alignment" timers, "text model times", "phase 1 reader times", heat lines; Training Pass lines (waited / paused / done); sticker_samples/ count,
  above_N crops; Digit Cropper Score, Digit Crop trim; speed_check.txt (owner runs Settings > Phone Speed Check first). After every full export:
  Sureness refit, tools/ground_saver_table.py, rerun of the export's photos on the shipped code (Scan Order Lab).
- **PC runner tools:** UPS card: pcjob submit --kind photo-test --test UpsReportCard<X>Test. `report_card_run.py` reuses a
  same-tree All On unless --fresh-allon; --resume LOG re-waits on a log's jobs. `pcjob stop` on a queued job deletes it (never
  starts); a running one ends in 1-2 min, but Dec 15 a stop mid-batch was followed by a WSL timeout (Wsl/Service/WSAETIMEDOUT), box hardening failed, jobs held until a PC restart: stop running jobs only when really needed. Job times: Report Card job ~8 min, Speed 8.5, UPS 14, core-test 1.5, PC train 55.
- **Pushing:** no push while a build runs (publish 403 = tag on a commit no longer the head; fix: re-dispatch build.yml).
- **Plan order:** speed work (after a fresh export; audit A-items); perspective correction + layout tool; Combined Evidence Search (exam headroom small, Dec 15: of the 3 failing non-UPS exam labels, 0069 has no evidence for its true digits, LT...GB is outside the number list, and 0031 loses only because the clear-print rule (Fusion.unanimous -> EPS_OUTVOTED) outvotes digit model + barcode partial that both have the true 8/9 - that rule came from a real label, so not touched; Dec 14: score every candidate number on all evidence at once -
  partial bars, single digits, Data Matrix pieces, check digit, postage signs - instead of per-reader votes; behind a switch,
  Report Card decides); Burst Merger (frame stacking) once real phone bursts are collected; Barcode Repair Model
  vs Damaged Barcode Solver (not built); UPS Digit Reader only with many more stickers. Later: kiosk. DROPPED (don't propose):
  whole-line digit model, "digit with neighbours" model, better-capture prompts (second angle, slanted flash, move closer; owner takes the best possible pictures, Dec 14).
