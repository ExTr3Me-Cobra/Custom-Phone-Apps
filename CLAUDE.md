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
| Owner sends an Export Last Label (single label) | short intake: "Where the procedures live" below + `docs/intake-sop.md` step 4 parts (eye pass, review page, damaged labels split) |
| Adding any Digit Crop / Character Crop to the repo | `docs/intake-sop.md` step 4: `tools/crop_sheets.py`, helper-agent first pass, `tools/add_crops.py`, review page in the same step |
| Owner marks Digit Crops (says "done" / reviewed) | `docs/intake-sop.md` step 4: `tools/review_marks.py`; Red = hand recrop -> page; green replacement -> cropper test case -> upgraded tool re-cuts the originals -> page; Super Red = never again |
| Before any training (`[train models]`, PC training) | every Unconfirmed crop marked by the owner + every open data question answered; `docs/training-and-tests.md` **"Training chain" (the one order, steps 1-10)**; after it ships: empty the review page |
| A model, tool or switch is to be turned on, off or replaced | keep-or-drop rule below + Report Card (`docs/training-and-tests.md`); report fixed / broke / time |
| Changing a generator or filter of training data | junk test (`docs/intake-sop.md`, end): automatic ink filter + one helper sheet per damage kind, no readability gate, no owner review |
| Changing a test, running a Report Card | `docs/training-and-tests.md` |
| Any test result comes back | Repeat Failures on the review page (`docs/training-and-tests.md`, Tests); holds nothing up. **Always refresh it (owner, Dec 18 evening; "skip the notes" never means skip the refresh):** usually counts / new entries are added; an entry is removed only when a tool or model change cures it. Page version 94 = 96 tool re-cuts (up1) added Dec 24 (all marked); Repeat Failures as in version 93 = counts up to the UPS card of Dec 24 with Label Dropped Character Fill (job 20261224-061346-a488d9; 2 UPS entries left: 0130, 0186) (scratch review/index.html = the page's ONE source; Dec 19: review_page.py had copied an older file over it and versions 48-50 lost the Repeat Failures work: fixed, the script now refuses a page file without that section) |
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
| Right after every `tools/add_ups_crops.py` | `tools/ups_packages.py <private repo>` (`--check` runs in prepush) | rebuilds training/ups_crops/packages.csv (1Z -> the USPS number it was photographed with) so a UPS Character Crop of a test package is never trained on (`exam_split.ups_held`) |
| Owner says done / reviewed; before every training | ArtifactData list `marks` with out_dir, then `tools/review_marks.py --marks <dir> --review <scratch review/>` | removes Red / Super Red, writes the owner approvals (owner_reviewed.csv + owner_review/marks) |
| Step 4, before anything goes on the review page (every export) | gradle `--tests '*.CropsFromPhotoTest'` (FORCE=1) then `tools/review_numbers.py --boxes <digit_boxes.txt> --review <scratch review/>`, then `--check` | number line picture (numbers.json) + yellow digit box (boxes.json) for every crop; `--check` also proves digit count and position of every crop (whole true number, not a piece; digit = character at that position); any problem = not on the page; **yellow boxes: `--fix-positions --sheets <dir>` -> helper agents open every sheet, Claude every flagged one + ~10%, fix by hand (`--set-box`) or `--drop-box`, then `--eye-ok <file>`; `--check` refuses boxes without an eye OK (boxes_eye.json)** |
| Putting an export's crops on the review page (replaces the manual chain) | `tools/review_page.py --review <scratch review/> --export <name>` (`--no-cut` = only re-check) | cutter, number line pictures, yellow boxes, kind / picture / digit count checks, browser test of the filters + marking safety (tools/review_page_test.js); publish only on READY |
| Owner says done / reviewed | ArtifactData list `marks` (out_dir), then `tools/review_done.py --marks <dir>/marks --review <scratch review/>` | applies the marks, lists Unconfirmed, Reds needing a hand recrop (starts hand_cases.txt), green replacements (cropper test cases), typed corrections; prints TRAINING MAY START or NO TRAINING YET |
| review_done.py lists an OPEN typed correction | `tools/typed_corrections.py --marks <dir>/marks` (look at the picture; relabel / re-cut, or `--settle <tracking> <key> --note "..."`) | typed character vs the approved file's label; an OPEN one = NO TRAINING YET; settled ones in training/owner_review/typed_settled.csv (tied to the picture) |
| A cropper change has shipped and tools/cropper_cases.py shows former Red positions RIGHT | `tools/upgrade_recuts.py --cases <cropper_cases OUT> --review <scratch review/> --marks <downloaded marks> [--dry-run]` | the tool's own cut of every former Red position that is now RIGHT goes on the review page as Unconfirmed (source `upN`, caption "cut by the upgraded tool"); never the same picture twice |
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
- **New damaged labels are split, about half train (owner, Dec 27; replaces "test material first" of Dec 17; SOP step 4):** a new label with real
  damage on its number line (after the eye check) goes to training or to the damaged exam (`training/real_damaged_test/`) by a fixed rule on its
  package number (`exam_split.damaged_trains`, applied by `tools/add_crops.py --damaged`; final-exam and photo-exam packages never train). Labels
  already in the damaged exam stay there for good. Undamaged labels follow the fixed 28% exam split by tracking number.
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
  `tools/wait_release.sh <sha>` (by tag: `git/matching-refs/tags/label-rescue-`; the release list is crowded by the repo's other apps, Dec 28); download assets with `gh api -H "Accept: application/octet-stream" <asset url>`;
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

**Retrains of the Digit Reader are judged this way first (owner, Dec 23: the cards score so close to 100% that one coin-flip scan decided
five retrains):** (a) **sureness, not only right / wrong:** on Digit Crops no model trained on (damaged exam + the photo-exam packages' Digit
Crops; `TEAM=1 [TEAM_DIR=<candidate>] ./gradlew :mltools:test --tests '*.DigitTeamTest' --rerun -q`) compare right count, wrong at >= 90% and
the mean log-probability of the true digit; (b) **three training seeds, not one:** the candidate is three trainings (the team's members alone
give its seed spread); a difference inside that spread is a tie. A candidate that wins (a) by more than its spread, with no more wrong at
>= 90%, goes to the Report Card; there rule 1 (no new confident-wrong) stays absolute, and a lost scan on which the candidate's own three
seeds disagree counts as seed luck, not a loss (a card per member: tests OffDigitReaderTeam = first seed, OnDigitMember2, OnDigitMember3). A tie in (a) = keep the shipped model, no card.
(c) **Made-Up Hard Label Exam (owner, Dec 23; built: mltools HardLabelExamTest):** realistic damage modelled on the known damage kinds, put on
clean exam-package photos; ranks below real hard labels, never the same damage copies in training.


## Known state / pending (short; every older entry word for word: `docs/project-notes.md`, "Known state snapshot (CLAUDE.md, Dec 19 afternoon ...)" and "... Dec 22 afternoon ...": grep there by tool name, card id, export id or photo id before working on any of it)
- **Dec 30 (owner: the Data Matrix printed for international numbers does not scan):** an international number (2 letters, 9 digits, 2 letters) now
  shows and prints as plain Code 128 of the 13 characters (BarcodeImages.international; `linear` / `square` pick the code by kind of number), as on the
  owner's real labels (LX / LK / LZ / LO read as code 128); no ZIP, no Data Matrix (the IMmb is GS1, which has no place for letters). Bars 3 dots
  (0.38 mm) on the owner's label. USPS domestic and UPS prints unchanged. Not yet scanned from paper: ask the owner.
- **Dec 27:** **Damaged-label rule changed by the owner ("yes change the rule"):** about half of NEW damaged labels train (see "New damaged labels are
  split"; checked on 40,000 made-up numbers: 50% training, 30% damaged exam, 20% final exam). Why: all 58 cropper cases on training labels are right,
  all 43 bad ones sit on test labels, so no export could teach the cutter anything. **Halt Watcher rebuilt on signs of life** (build 636; core HaltJudge +
  HaltJudgeTest; no switch: it only acts on a dead app): on the owner's phone /proc hides the app from the watcher process (its diary said "gone" in
  the second it started), so it never watched. Now the app writes crash_logs/alive.txt every 2 s while its screen shows (CrashLog.signOfLife, own
  thread) beside heartbeat.txt; both silent for 25 s with the screen showing and the watcher itself awake = record halted-*.txt and close the app; in
  the background it never acts; a debuggable build is never closed. Fresh-agent review the same day (first build superseded): a full storage could have left an old "showing" sign and closed a healthy app -> alive.txt is deleted when it cannot be written (= the watcher does nothing); all of the app's screens count, not only the main one; a failed bind is tried again. **Cannot be tested without the phone. Next export: watcher.txt must say "watching
  process N by its signs of life" and "first sign of life", no "gone" while the app runs, and no halted-*.txt from a scan that was only slow.**
  **Export 20261226-1058 finished:** its four pictures are two pictures twice; rerun on shipped code: edited test label right at 99%, ...818619 (damaged
  exam, described only) true number second at 36%, no confident-wrong. Step 10: 660M tokens, 98% context re-reads (225k per turn, 2,874 turns).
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
- **Dec 22, autopilot (owner: 2 hours, best judgement; build 590):** **Box-Led Top And Bottom ON** (`LR_NO_BOX_TB=1` off; card test OffBoxTb;
  CharCrop.glyphs / mainBand): (a) a band of ink parted from the digit by clear paper that lies outside the Digit Locator's box (or runs out
  of the strip from the box's last 8%) is dropped (the top of a heavy ruled bar on a tilted label: the Digit Crop reached down to the bar and
  the digit came out small); (b) a run of "ruled line" rows inside the box with more ink right beyond it is the feet of heavy bold digits, not
  a line (171815: Digit Crops lost their bottom third). tools/cropper_cases.py now grades the cut's top / bottom and leaves out final-exam
  packages: bad top / bottom cuts 27 -> 5 of 101 cases (the 5 are wrong boxes: 181410, 174643 = Digit Locator cases); 37 archived training
  photos: 60 of 720 cuts change (4 labels), none worse by eye. Card card-20261222-142821 (2e6dbcd): 186 of 190 both ways, no confident-wrong,
  +1% time = tie -> ON by its own-job result. Side grading on the export 1911 hand boxes means nothing (their sides are the Digit Locator's
  box). **Digit Locator retrain with hand boxes (plan step 2): its training is in no pipeline** (training/train_locator.py + mltools
  LocatorReal.kt were run by hand; real strips are not in the repo); LocatorReal.kt now also takes damaged labels whose every box is hand
  truth (never exam packages; not run yet). Needed: a PC job kind (Layout Tool cache -> LocatorReal -> train_locator -> Layout Tool score
  before / after) = runner update, and no PC training before the owner's marks. **tools/intake.py** prints the battery recorder's readings:
  crash records against scans (level, under 30%, power saver, warmest). CLAUDE.md trimmed (old entries moved word for word to
  docs/project-notes.md, 67k -> 49k characters).
- **Dec 22 evening (owner: "all the reviews are in" + "work on the new runner update"; builds 593 = retrained model, 594 = old model back):**
  marks marks1222c: nothing Unconfirmed, 0 Reds; add_replacements.py: +35 training, +23 damaged exam (**512 digits**), +11 UPS Character
  Crops; folders 4,126 / 512 / 990 approved. Baby 20261222-151329-9055cb, **full training 20261222-152351-c80bc0 (2,639 Digit Crops,
  recipe old, seed 3, damaged exam 508 of 512, benchmark 78 -> 81 of 96): NOT KEPT.** Card card-20261222-153445 (d46622c) against
  card-20261222-142821: 184 right of 190 against 186, broke 0068/s1 (behind its UPS stop) and 0069/s1, **new confident-wrong 0069/s1
  (digits 21-22 "65" read "03" at 95%, true number second)**, 6% faster -> CHANGE LOSES (rule 1) -> models/ back to the Dec 20 model.
  Third retrain in a row lost on that one label (same two digits as Dec 19). Candidate files: labelrescue-results/files/
  20261222-152351-c80bc0. **Review page not cleared (no training shipped); every entry is marked.** Open for the owner: nothing; open
  for Claude: why every retrain reads 0069's digits 21-22 as 03 (look at those two Digit Crops of 0069 by probe; training package
  look-alikes?) before the next training.
  **Runner update pinned (owner runs Reinstall-Runner.bat once):** runner files 1ffc3a1 (get-installer 293effe): Helper.ps1 accepts
  `--teach locator` and sends the photos with it (also the recipe names half / halfh / halfv that were waiting). **Digit Locator training
  = one PC job** (`pcjob.py submit --kind train --recipe none --teach locator`; Baby: `--scale 0.05 --epochs 1`, must be of the same
  --teach): docs/training-and-tests.md "Digit Locator training" (made-up strips, Layout Tool before score + true boxes incl. hand truth,
  real strips of training packages, train_locator.py, Layout Tool after, training/locator_gate.py: exam packages no worse or no model).
  Hand truth finds its photo by content on the PC (training/layout_hand_truth_sha.txt; `tools/hand_truth_sha.py` after every change to
  the hand truth, `--check`). Checked in the container: 7 card-id-named photos, hand truth used on 4, 200 real strips from 5 training
  labels (exam label left out); the training step itself runs only on the PC (no TensorFlow here): **after the reinstall: ping, Baby
  locator job, then the full one + card + cropper_cases.py.** To teach it a hand recrop, the label's whole number line must go into
  training/layout_hand_truth.txt (hand_truth_sheets.py); the labels of export 1911 (174643 wrinkled, 181410) are not in yet.
- **Why every retrain loses on 0069 (Dec 22 night, investigated; owner put everything needing the new runner ON HOLD: he cannot reinstall
  for a long time):** photo exp9/20261130-172055, digits 21-22: the 6 has no top (a "U"), the 5 no top bar (a "3"); by eye the ink reads
  "03". Text Reader: 03 on every frame (stage 1: 033140 at 99%). Damaged barcode: 65 (layout 420+ZIP5+26, #21=6 at 60%). Digit Reader on
  the "U": shipped model 6:0.45 / 0:0.43 (a coin flip that happens to side with the barcode -> "barcode audit gives 653140, not
  settled" -> reads on -> right at 77%); retrained model 0:0.89 -> nothing objects -> stops at 033140 95%. So the retrains are not
  worse; the card hangs on one lucky digit. Reproduced in the container (OneScanTest reads models/digit_classifier_exam.lrw for exam
  photos: copy BOTH .lrw files to try a candidate). **Not to do (told the owner): ignore the confident-wrong, or train on this package's
  Digit Crops** (test package; would teach "U = 6"). **Barcode Dispute ON** (`LR_NO_BC_DISPUTE=1` off; card test OffBarcodeDispute; Sureness.barcodeDispute: the damaged-barcode reading
  >= 0.6 sure of other digits and the number with them passes the check digit -> answer capped at 75%, scan not settled, log
  "barcode dispute:"). With the candidate model: 0069 seed 1 wrong at 95% -> wrong at 75% (true number second), seed 2 right 55%.
  Fires on 0 of 454 right scans (data job 20261222-010357-aac73a). Card card-20261222-172059 (644dc89, shipped model): identical
  answers, 186 of 190, 5.4 s -> tie, ON by its own-job result. **Candidate re-carded with it on (owner: "do what you think is best"): card-20261222-195806 (5c50803, build 597): 184 of 190
  against 186, broke 0068/s1 + 0069/s1 (true number second, 63 / 75%), no confident-wrong, fixed 0, -2% time -> CHANGE LOSES (fewer
  right), nothing gained -> NOT shipped, models/ back to the Dec 20 model (build 598). 3-read-as-8 misses on the damaged exam: 7
  Digit Crops, 5 of one heavy-print label (...890633): bold 3s whose left side has filled in. **Average of 3 seeds (recipe old, container, Dec 22 night): damaged exam 505 of 512 (singles 503 / 504 / 500), wrong at >= 90%: 1
  (singles 3 / 1 / 6); exam-package Digit Crops 1,486 of 1,487 (singles 1,483 / 1,486 / 1,480), wrong at >= 90%: 0 (1 / 1 / 1); right
  answers under 90%: 22 and 14 (singles 12-14 and 1-7) = more honest doubt. 0069's half 6: average 6:0.59 / 0:0.37 (singles 6 / 0 / 6).
  Open: build it (3 models = 3x Digit Reader time, or distilled into one), then PC training + card.** DigitWhyTest takes WHY_DIR (any folder of Digit Crops).
- **Half-digit comparison in the container (Dec 22 night; owner's ask; scratch script, nothing in the repo changed; TensorFlow in a
  scratch venv: `pip install tensorflow-cpu==2.21.0`, ~4.5 min per training):** recipes old / half / half1 (owner's idea: half, but a 1
  without a flat base line gets no top-wiped copy: 293 of 303 real 1s), seeds 1-3, trained like the shipped model (12 epochs, 2,639
  Digit Crops). Damaged exam (512): old 503 / 504 / 500, half 501 / 504 / 503, half1 498 / 498 / 503; exam-package Digit Crops (1,487):
  old 1,483 / 1,486 / 1,480, half 1,479 / 1,486 / 1,484, half1 1,484 / 1,476 / 1,484. Same-seed pairs: old vs half 12 : 13 (damaged)
  and 10 : 10 (exam) = no difference; half1 behind both (damaged 11 : 19 against old; it reads 6 as 8 more: 8 against 1). Wrong at
  >= 90% on exam-package Digit Crops (3 runs): old 3, half 6, half1 8. **0069's half 6 flips with the seed inside one recipe** (old: 6 /
  0 / 6, half: 6 / 6 / 0, half1: 0 / 0 / 0; its 5 is read 0 by all nine) = seed luck, not data. Verdict: recipe stays old.
- **Dec 22 late (builds 599-603):** **Digit Reader Team (three seeds averaged in the app): built, NOT KEPT.** Code stays (works with one
  model): models/digit_classifier_b / _c are used when present (Models.DIGIT_TEAM; five looks dealt round the members = same cost;
  `LR_NO_DIGIT_TEAM=1` first member only, `LR_DIGIT_TEAM_FULL=1` every member every look; card tests OffDigitReaderTeam, OnDigitTeamFull;
  `TEAM=1 [TEAM_DIR=] [WHY_DIR=] ./gradlew :mltools:test --tests '*.DigitTeamTest' --rerun -q`). cv_digits.py keeps every seed and gates
  the team (may trail the current model on the damaged exam by the run's own seed spread, capped at 1%; no more wrong at >= 90%).
  PC job 20261222-214945-ad142b: damaged exam 508 of 512, wrong at >= 90%: 2. Card card-20261222-220954 (7021077) against the shipped
  model on the same photos (job 20261222-223439-33637b, 065eabb; the card is now 103 scans per seed = 206, export 1655's exam photos
  joined): 201 right against 202, broke 0069/s1 (true number second, 75%), no confident-wrong, same time -> CHANGE LOSES -> models/ back
  to the Dec 20 model (build 603). Team against its first member: one more right; every member every look: tie, +4% time. Distilling the
  team into one model was tried in the container first: students flip on 0069's half 6 like single seeds. **Fourth retrain lost on 0069
  alone; no further retrain attempt without new data or a fix for that label's evidence.** New baseline: 202 of 206, rank 0.981, 5.1 s.
  **Export 20261222-1655 (full intake, steps 1-4 done; app was on build 598):** 18 scans + 12 sticker samples, no wrong top answer;
  archived (photos.list 365 lines, ups.list +7); final exam +4 packages. **643 Unconfirmed on the review page (384 usps + 22 hand
  recrops, 106 stk, 109 ups): NO TRAINING until marked; the Digit Crop commit stays LOCAL as the LAST commit (tag local-crops-1222b).**
  Digit Cropper Score 94.4% (24 bad of 430: 15 on ...077098, a thin grey ruled line under the digits; RULED-LINE flag and Ruled Line
  Blank both missed it). Sticker cutter slipped along the row on 5 stickers (87 of 216 Character Crops left out). Open from this intake:
  step 5 (label signs, shipper table, Ground Saver table), 161316 = plain UPS Ground label (20 s, junk 1% answer: should say UPS only
  fast), 1ZXX0097YW31803191 got 0 Character Crops, sticker sample 155205 had no reader boxes, intake.py writes sticker photo.jpg paths
  (file is reader_input.jpg), rerun on shipped code, Sureness refit, steps 9-10.
  **Freeze (owner, export 1655 + bug report 20261222-1722):** ANR at 16:02; the saved record shows all 304 threads in do_signal_stop
  (the process was halted from outside; no stack could be taken), camera open, a Training Pass running behind it. Cause not proven
  (guess: a native crash whose dump got stuck). Build 600: CrashLog.saveExitTraces keeps Android's whole ANR / native-crash record
  (crash_logs/freeze-*.txt, native-crash-*.txt). Build 602: **Training Pass waits while the camera is open** (CameraHold, at most
  120 s in one go) and **Halt Watcher** (data/WatchService, process :watch: app in state T for 6 s -> crash_logs/halted-<time>.txt with
  the app's last heartbeat (crash_logs/heartbeat.txt: native calls in flight, events, memory), then closes the app). Next export:
  look for halted-*.txt. **Owner's plan (Dec 22): export trim** = final test of each tool whose data would stop being collected
  (Barcode Repair Model on 287 damaged barcode examples, Smudge Cleaner Model + Layout Guess Model on the scan crops, Burst Merger on
  655 burst files), then per verdict turn that collection off (Developer Mode setting) and purge that data from the private repo
  ONLY after asking the owner again; also a picture-based damaged-digit check for TrainingCrops.save. **UPS sticker + label merge
  (owner approved, not started):** when the sticker read is unsure, merge per character with the label scan's 1Z (only if clearly read
  characters differ in <= 2 places; UPS check digit must pass; on-screen note; behind a switch; UPS card; animations).
- **Dec 23 (owner's review of export 1655 done; builds 605 = retrained team, 606 = Dec 20 model back):** marks marks1222f: nothing
  Unconfirmed, 0 Reds; add_replacements.py +20 training, +2 damaged exam; folders 4,484 / 582 / 1,205 approved; crops commit pushed
  (e789646). Baby 20261223-000735-ff2073, **full training 20261223-001246-c543a4 (team of 3, 2,743 Digit Crops, damaged exam 570 of
  582, wrong at >= 90%: 2): NOT KEPT.** Card card-20261223-002925 (995448b) against job 20261222-223439-33637b: 201 against 202, broke
  0068/s1 (USPS half behind its UPS stop: true number second at 63%; the shipped model has it right at only 55%), 0069 right on both
  seeds (85 / 98%), no confident-wrong, time 6.8 vs 5.1 s (+34%, not explained: the PC had just come back from a network outage; the
  same team code measured 5.1 s the evening before). **0068 and 0069 are two photos of ONE package (92612909815790581324653140):
  five retrains in a row lost by one scan of that package, each time a knife-edge answer (55-77% with the shipped model).** Asked the
  owner whether a retrain may count such a scan as a tie (rule change = owner only). Review page NOT cleared (no training shipped).
  The PC runner lost its connection to github.com for about an hour (job failed "git failed ... Could not connect"; the owner
  restarted it).
- **Dec 23, first verdict by the new retrain rule:** candidate 20261223-001246-c543a4 against the shipped model (DigitTeamTest): damaged
  exam (582) team 573 right, wrong at >= 90%: 1, mean log p -0.041 (members 571 / 573 / 570, -0.054 / -0.043 / -0.066) against shipped
  571, 3, -0.058; photo-exam packages' Digit Crops (1,741) team 1,738, 0, -0.0057 (members 1,734 / 1,740 / 1,733) against shipped 1,740,
  0, -0.0033. Both sets together 2,311 right each = tie inside the seed spread -> shipped model stays (build 606).
- **Dec 23, autopilot (owner: retrains judged by sureness + three seeds, consider made-up damage; builds 607, 608):** **Export 1655
  intake step 5 done** (postage_eye_notes, PostageCues 92 133, GroundSaver tables 46 starts / 37 shippers, training packages only);
  rerun of its 13 non-final photos on shipped code: 7 USPS answers right at 100%, 6 stop on the UPS number, nothing wrong.
  **UPS Only Label ON** (`LR_NO_UPS_ONLY=1` off; card test OffUpsOnlyLabel; UpsSigns.upsOnly: "UPS GROUND" without SAVER on two photos,
  a printed 1Z, no USPS word, no 1Z with a Y service letter -> the scan ends after the printed text: "UPS label: no USPS number on
  it"): own job 20261223-022039-c68e76 = 0 false alarms on 202 training photos; photo 161316 called at stage 1 (13.5 s in the
  container; phone gave a junk 1% answer after 21 s); card at c31b1fa (jobs 20261223-022045-0575e6 / 022050-e14c85): 201 vs 202 of
  206 (the one scan is 0068/s1, the knife-edge package, which the check never touches), no confident-wrong -> tie, ON by its own job.
  Only ONE plain UPS label exists: keep the rule narrow, add every further one to the check first.
  **UPS print screen (owner, Dec 23; build 609):** a UPS Only Label result (and a sticker-only result) has "Show / print the UPS
  barcode": the print screen with the 1Z as UPS's plain Code 128, "UPS TRACKING #", and a plain Data Matrix of the 18 characters
  (BarcodeImages.ups / upsMatrix; the printed label follows, LabelRenderer); only a 1Z read as-is with a valid check digit; none
  read = "Take a photo of the UPS sticker". A button, not automatic (owner not asked yet whether it should jump there by itself).
  **Sticker And Label Merge ON** (`LR_NO_STICKER_MERGE=1` off; UpsStickerMerge; owner's ask of Dec 22): sticker read under 90% + a
  label scan in hand -> merged per character only if >= 8 clearly read positions are shared and <= 2 differ; a whole valid label 1Z
  the sticker agrees with = that number at 93%, else the ranked merge capped at 85% (ups.com confirms); on-screen note. Container
  check (StickerMergeTest, training packages): 4 own-package pairs right, 132 other-package pairs: 0 merged; no unsure sticker sample
  exists, so the gain is not measured yet (next export: "sticker and label merge:" log lines).
  **Per-member card tests** OnDigitMember2 / OnDigitMember3 (`LR_DIGIT_MEMBER=2|3`) for the retrain rule. **tools/intake.py** no longer
  lists a sticker sample without photo.jpg in photos.list (12 dead lines 354-365 of export 1655 stay: never delete a line).
  **Made-Up Hard Label Exam built (keep-or-drop rule (c)):** mltools HardLabels.kt (seven damage kinds on the number line + barcode,
  paper shade taken from the photo), HardLabelSheetTest (junk test sheets, training packages), HardLabelExamTest (PC photo-test on
  the photo-exam packages; per kind right / top 3 / wrong at >= 90% / rank score); two helper junk passes: all kinds usable, none
  junk. Detail: docs/training-and-tests.md. **Revised the same day after a fresh agent's second opinion on the real damaged
  labels** (kinds STRIP / CORNER / SKIN / HEAVY / WARP / ABRASION / SCRATCH / GLARE; tiers LIGHT / MEDIUM / CROSS / HONESTY; damage
  from a side or bottom corner over bars and digits together; each copy's damage measured on the pixels -> class R recoverable /
  C digits gone, bars left / X information gone; three copies per photo, seed per photo, undamaged scan must be right;
  tools/hard_exam_compare.py compares two runs copy by copy). **Baseline of the shipped model: PC job 20261223-052749-535eb7
  (6b8a56f): 201 copies of 67 photos, 178 right, 0 wrong at >= 90%; R 119 of 122, C 36 of 43, X 23 of 36; 54 of 63 packages with
  every R / C copy right.** 93 copies end on a whole barcode / Data Matrix read although a crease crosses the bars and the 2D
  codes are rubbed (likely Check Digit Fill / Data Matrix Repair doing their job: not verified, the PC sends no scan logs); the
  108 others: 85 right. LIGHT, HEAVY, SCRATCH, GLARE are all right (tell nothing). 36 of 103 photos left out (35: number line not
  read as one whole line by `find`, incl. 0068 / 0069). Open: validity check (must order the already-judged model pairs like the
  real damaged exam), the left-out photos (boxes from the cutter), a never-inspected second seed set.
  Still open from export 1655: 1ZXX0097YW31803191 got 0 Character Crops, sticker cutter slip, sample 155205 without reader boxes,
  thin grey ruled line (...077098), Sureness refit, steps 9-10 report.
- **Dec 26 (export 20261226-1058, full intake; app was on build 630):** **Build 630 did not crash** (owner + export: no new crash record, "ML Kit barcode helper answered its first read", the Bar Straightener ran on the edited test label, 59 slants, no death). 4 scans, all gallery pictures of known labels (edited test label 9334620622400000193574 = training package; damaged-exam label ...818619): archived (private repo 34a7dee), NOT in photos.list, no Digit Crops taken, no new packages (no final-exam draw). Scan order flags only on the ...818619 picture (Data Matrix Repair 22-26 s): not tuned on. PC runner: no result for 36 h (told the owner). **Bug fixed: a website answer landed on the next scan** (the results screen's website check of scan 105423 came back when scan 105522's results screen was up and was recorded there as "confirmed in app": wrong true number in that report, 5 wrongly named Digit Crops in training_crops = left out; same on Dec 24, scan 223757; tools/intake.py then shows a false "CONFIDENT-WRONG"): `AutoLookup.scanNo` (counted up at scan start) + `openedInScan[site]` in rememberTrackLauncher (sites results / early / once / ups): a result opened in another scan is left out ("website check result (...) left out"). **The scan animation shows the real Digit Crop** (owner: "that needs to be fixed"): Images.digitCrop = CharCrop.extract's 32 x 32 enlarged with sharp pixels; before, the animation drew its own wider picture with faded neighbours (Images.zoomCrop, still used for the review grid). **Damaged Digit Keeps Its Box: built, OFF** (`LR_KEEP_BOX=1` on; card test OnDamagedDigitKeepsBox; CharCrop.glyphAt / cut / render + wholeNeighbour): on the edited test label the wiped 5 (position 19) was cut as the whole 3 beside it (Digit Reader "3" at 79%) and the half 3 (position 2) was blown up to fill the Digit Crop; with the switch both show what is left at true size and place. Its check so far: cropper cases RIGHT 153 -> 154, CUT BAD 11 -> 10 of 175 (training packages 58 / 0 both; exam label 093624 position 1 changes from a clean wrong digit to the box with its neighbours: both bad); **70 training labels: 23 of 1,585 cuts change and some whole digits come out smaller = not good enough yet** (scratch kb_on / kb_off): tighten (only a glyph clearly shorter than BOTH neighbours, never a whole digit), then the same two checks + card before it goes on. Halt Watcher: could not see the app's state on this phone (rebuilt Dec 27). The owner allowed leaving the 5 wrongly named Digit Crops out without sheet / helper pass / score line. Build 631 = the website fix + the animation. **Owner's review of export 2145 done (Dec 26, marks1226): nothing Unconfirmed then, 8 Reds = 7 of Claude's own hand recrops (boxes flush on the ink: the digit's sides came out clipped; lesson: a hand box gets 1-2 px of paper on each side, on a small photo too) + 1 phone cut (...565732 position 18); add_replacements.py +9 training, +36 damaged exam (folders 4,528 / 725 / 1,240 approved); crops commit pushed. 8 new hand recrops (rc2 / rc1, damaged exam) on the review page (page version 96) = 8 Unconfirmed: NO TRAINING until marked**, then review_done.py -> add_replacements.py -> review_done.py. **The 8 marked green the same day (marks1226b): damaged exam +8 = 733 approved; nothing Unconfirmed, 0 Reds, TRAINING MAY START (new since the shipped model: export 2145's Digit Crops; the review page is not cleared until a training ships).** **Damaged Digit Keeps Its Box tightened (still OFF):** the neighbour is only refused / the box only kept when the box holds an ink scrap of its own (ownInk), a piece is only a glyph under 0.7 of the whole neighbour's height: the two test-label digits still cured; 70 training labels: 13 of 1,585 cuts change (3 better: a neighbour's 3 shown for a faint 1, two blown-up pieces; the rest on labels whose boxes are off anyway), no whole digit made smaller. **ON (Dec 26 evening; `LR_NO_KEEP_BOX=1` off; card test OffDamagedDigitKeepsBox):** cropper cases the same both ways (RIGHT 140, CUT BAD 32, OFF 11 of 183 = the cutter baseline now, training packages 58 / 0 / 0; two exam cases bad either way); card card-20261226-195356 (8fd0851; jobs 20261226-195401-6b4bda / 195407-cbd77f): 208 of 208 counted scans both ways, nothing fixed or broke, no confident-wrong, 5.0 s both = tie -> ON by its own check (build 634). The PC runner answered a ping Dec 26 14:38 (audit pass, AUDIT STEPS MS TOTAL 50,146; it had been idle, not broken). Repeat Failures unchanged (no USPS entry; the two UPS entries are not on this card).
- **Dec 25 afternoon: what ML Kit's barcode reader takes, MEASURED (owner: "thorough test ... a crash-safe process or bypassing is not acceptable"; build 630):** **ML Kit Shape Lab** = module `mlkitlab` (built only with `LR_MLKIT_LAB=1`) + workflow `mlkit-shape-lab.yml` (GitHub emulator; plan in mlkitlab/plan.txt: map / fix / verify; runs on every push under mlkitlab/, results = artifacts shape-lab-<abi>/rows.txt): each picture is read in a process of its own, once with the phone's arm64 library (through the emulator's translator) and once with x86_64; both agreed on all 2,075 pictures. **Findings:** (1) the reader ends on ANY lying picture wider than 42 times its height, whatever is on it, blank too (42 : 1 fine, 43 : 1 fatal at every height 32-300); upright never (to 100 : 1); size is no problem (16,000 x 400, 6,000 x 4,000); (2) a side under 32 px = refused with an error; (3) **on a low strip it reads nothing even when it survives:** 48 readable 60-high strips (clean / worn / pale, 1,200-8,000 wide): 0 read as they were, 0 as build 626's guard handed them over, 48 of 48 once stretched to an eighth of their length in height. So ML Kit never could read a Bar Straightener strip. **Reader Shape Guard rewritten (core ReaderShape):** longer than 8 : 1 -> stretched across to 8 : 1 (full length kept, beyond 8,000 px squeezed), a side under 36 px gets paper, core test proves nothing near the line can go out. The helper process stays as a second line only. `LR_STRIP_DUMP=<dir>` writes the Bar Straightener's strips (PGM). **Verify run of the shipped guard (1,275 pictures per library, both agree): 0 deaths, 0 refusals** (488 shapes that were fatal / refused, lying and upright; 300 random shapes; the phone's own killer strip 10 times); readable strips 40-185 px high: 240 of 240 read with the guard against 3 of 117 without (only survivable shapes could be tried without); half-faded strips 7 of 80 against 0 of 39. Phone-only effect (no ML Kit on the PC): next export, "frame N straightened bars" reads by ML Kit and phase 1 "MlKitBarcode" ms.
- **Dec 25: the crashes / freezes are ONE cause, found (export 20261224-2145; build 626):** ML Kit's barcode library (libbarhopper,
  always the same abort at pc 004477fc) dies on the Bar Straightener's copy of a damaged barcode when that copy is very long and thin:
  60 px high and 3,750 / 3,970 / 4,786 / 4,954 px wide = 8 reads on record, 8 deaths (Dec 22 16:02 freeze, Dec 23 14:35 crash, five
  helper deaths Dec 24), the same label every time it is scanned; copies up to 2,436 px wide never did; no wide copy that did not
  crash was ever read by ML Kit (reader resting / left out). Not battery, not memory, not several reads at once. The Dec 24 freeze:
  the helper died twice on the strip, six minutes later it was "not reachable", build 624 then read inside the app as its fallback,
  the same 3,970 x 60 strip aborted the app (crash_logs/native-read-died-*.txt names it), Android's crash dump got stuck and the app
  sat halted 47 s until the owner closed it. **Fixes (build 626):** (1) **Reader Shape Guard** (core ReaderShape, used in
  MlKitBarcode.readHere, no switch: a crash fix): a strip more than 24 times longer than high is squeezed to at most 2,400 px long
  and given paper above / below to 8 : 1; any other image longer than 3,072 px is made smaller; shapes that always worked go through
  untouched; boxes mapped back (core ReaderShapeTest: every width on record still reads with ZXing after the fit). Length or
  thinness as the true cause is NOT known (same height always); the guard removes both. (2) **No scan image is ever read by ML Kit
  inside the app** (MlKitBarcode.decode: helper or nothing; `inApp` only for the on-phone benchmark test); helper not reachable /
  hung / died = that reader gives nothing for 5-60 s, the bind is made afresh (BarcodeProcess.rebind; warmUp also in onResume; a
  bind not connected for 3 s is redone). (3) **Halt Watcher did NOT act in that freeze, cause unknown** (candidates: the watcher
  process was held too, /proc state unreadable, watcher not running): it now keeps a diary crash_logs/watcher.txt (bound, first
  state, every state change + 30 s of states, "the watcher itself did not run for N s", closing), gets the process id also in the
  bind address, closes on state T for 6 s or T / t for 20 s. (4) exit-reason lists read 30 entries (five helper deaths had pushed
  the app's own exit out of a list of 5). Fresh-agent review done (13 findings, all applied). **Cannot be tested without the
  phone. Next export: first scan the owner's edited test label (it killed the helper every time on 624): no "helper
  died" note = cured; read crash_logs/watcher.txt; "ML Kit barcode helper ..." notes.** PC cards cannot see this change (no ML Kit
  on the PC). Open idea: a Settings self-test that feeds the helper 3,970 x 60, 3,970 x 500, 2,000 x 30 to learn which it is.
  **Export 20261224-2145 (full intake, Dec 25; builds 626 = crash fix, 627 = tables):** 18 scans (builds 601 / 622 / 624), no wrong
  top answer; the three evening scans are gallery pictures (the edited test label twice, damaged-exam label ...818619 once):
  archived, not in photos.list, no Digit Crops taken from them. photos.list 378 lines, ups.list +3, final exam +4 packages.
  Eye pass: 52 of 195 phone-cut Digit Crops rejected (Digit Cropper Score 73.3%: cutter slips on the narrow, void-ridden print of
  four Amazon 9361 2896 labels from one failing printer, slivers on bold ...776044). Damaged labels (damaged exam, 7): ...553912,
  ...565732, ...384091 and the four 9361 2896 labels (...603735, ...814835, ...117091, ...048225). **230 Unconfirmed on the review
  page (page version 95): 143 phone-cut Digit Crops (35 usps, 108 exam), 52 hand recrops (rc1: 9 usps on ...776044, 43 exam), 35 UPS
  label Character Crops (1ZR23950YW00622827 position 17 left out: half gone). NO TRAINING until the owner marks them; the crops
  commit stays LOCAL as the LAST commit (tag local-crops-1224).** Then: review_done.py -> add_replacements.py -> review_done.py.
  Step 5: postage_eye_notes + PostageCues (BASE 92 134, 94 41; only the 2 training packages counted), GroundSaver tables 47 starts /
  39 shippers, EasyPost start +1. Rerun of the 9 non-final photos on shipped code: 7 USPS answers right at 100%, 2 stop on the UPS
  number, nothing wrong. tools/intake.py: a right answer confirmed before the result screen is no longer flagged "no candidates".
  Scan order flags only on a final-exam package and a gallery picture of an exam label (Data Matrix Repair 12 / 27 s): not tuned on.
  Yellow boxes: `--set-box` takes fractions of the number line picture (sheet x / width, (sheet y - 46) / picture height), not sheet
  pixels. Sureness refit (data job 20261225-033222-03c55b, 490 scans, 116 packages): exam scans 0 wrong at >= 90% with shipped and new weights alike, no gain -> NOT adopted. Open: the 52-reject cutter cases (after the marks: cropper_cases.py).
- **Sticker camera waits for the photo (owner, Dec 22):** a 1Z confirmed on the live preview no longer closes the camera (no photo was ever
  taken or exported): it is held in the background (CameraScreen upsHeld; usable only if a frame read it within 2 s of the press: exactly, or
  for a fused answer a raw read at most 2 characters away) and handed over with the photo once Take sticker photo is pressed
  (vm.useLiveUpsSticker(live, photo)); a photo the camera never returns = the number alone. Reviewed by a fresh agent (2 real findings fixed:
  another sticker's raw reads kept a fused hold alive; hold time stamped late). Not done (owner to decide): reading the photo as well and
  comparing it with the live number. Review page version 80: yellow boxes by hand on the 3 sticker pictures of export 1911 (the tool's sticker
  boxes sat on the wrong characters and had been dropped); 34 entries still without a box (USPS: 14 no-photo fixes, 18 on 2 labels; 2 UPS).
- **Dec 23 afternoon / evening (autopilot; builds 610-612 + this one):** owner: UPS work and the Digit Locator training are NO LONGER on
  hold (export 1655 was the awaited export). **Runner still old:** Digit Locator Baby 20261223-144606-49c8a8 = FAILED "bad teach" (the PC's
  Helper.ps1 does not know `--teach locator`): the owner must run Reinstall-Runner.bat once (told); then Baby, full job, card, cropper_cases.
  **PC scan logs:** every PC photo job returns files/scan-logs.txt (full redacted log of each not-right / cut-off scan, key lines of right
  ones; ScanWatch.keepLog). **Thin Ruled Line Blank ON** (`LR_NO_THIN_RULE=1` off; card test OffThinRuleBlank; CharCrop.render: a row
  >= 70% across darker than 0.25 in the margin counts as a ruled line): 60 training labels, 19 of 1,380 cuts change on 6 labels, the bars
  of ...077098 gone, none worse; cropper_cases identical; card at 2fa422b (jobs 20261223-133151-b152f6 / 133157-eb38e2): 202 of 206 both
  ways, no confident-wrong, 5.3 vs 5.4 s = tie -> ON by its own check. **Counted Characters ON** (`LR_NO_COUNTED=1` off;
  UpsCharacterCropper.countedCentres: the sticker cutter slip of export 1655 = the text reader's boxes a whole character off on bold
  sticker print and the grid followed them; now the line's own ink (ruled-line ink left out) is counted between its end gaps, at most
  two touching pairs parted, and when it counts out evenly as the number's characters the centres, line height and centre line come from
  the ink): own check mltools `StickerCutTest` (`STICKER_CUT=<private repo> OUT=<dir> [ONLY=<sample>]`, final-exam packages out; pictures
  of boxes + Character Crops, boxes.txt): 34 stickers, helper eye pass twice + Claude on the changed ones: better on 10, worse on 0, bad
  positions 231 -> 108, fully right 21 of 34; label 1Z lines (UpsCropsFromPhotoTest, 43 labels): 10 of 774 boxes move by a pixel or two.
  Still bad: 10 stickers the count does not come out on (blurred, row slipped: 160457, 180625, 180633, 181044, 181245, 181453, 155148)
  and one sticker cut one character late (160457). **Shadowed paper (same switch, build 614):** positions 0-1 ("1Z") came out blank /
  streaked at a sticker's shadowed end (180709, 181055, 155533, 155606): cleanWindow read the darker paper as one long ruled line; it
  now takes ink / paper levels next to the glyph when the paper there is clearly darker: those four cured, 15 of 774 label Character
  Crops change (same or better by eye), 180729 keeps faint traces of the underline under 3 characters (minor, open). 1ZXX0097YW31803191 (0 Character Crops on the phone): the container cutter cuts all 18 from the photo
  (reader differs at 0), so the phone-side miss was the save path of build 598 (fixed since: saveUpsCrops reads the printed lines
  afterwards); check "UPS Character Crops for <1Z>" in the next export. UpsSticker.characterCuts also returns the boxes (sticker yellow
  boxes for the review page can come from it). **Developer Mode audit fixes (builds 610-611; report was scratch devmode_audit.md):**
  no-answer scans get report + photo, Export Last Label labels.csv header, sticker sample always saves reads / boxes + photo.jpg,
  crash-*.txt carry battery, leftover training_pass_native.txt kept as native-read-died-*.txt, ups_crops/<number>_boxes.csv saved and
  exported. Not fixed: User Mode has no export button for crash logs (this file says otherwise), Discard leaves the sticker sample,
  ups_crops overwrite on rescan. **Digit Looks (build 612):** training/digit_looks.py -> app assets digit_looks.bin (picture-based
  odd-looking check in TrainingCrops.save: a position counts toward DAMAGED_MIN if troubled OR odd-looking; `--check`: training 0 of
  2,710, photo-exam 11 of 1,457, damaged exam 29 of 582). **Sureness refit** (data job 20261223-132022-10a063, 482 scans): no gain, NOT
  adopted. **Hard exam:** `find` aligns truth by edit distance (training photos missed 5 of 66, before 11); validity check models in
  training/validity_models (dec06 / dec22, README = their real-exam standing); HardLabelExamDec06Test / Dec22Test; shipped run
  20261223-133051-d9f169 done, dec06 20261223-145246-32dfbd + dec22 queued: compare with tools/hard_exam_compare.py on copies that ended
  on the printed digits; the exam is trusted only if it orders the three like the real damaged exam. **UPS digits read by the shipped
  USPS Digit Reader** (non-final packages): label digits 599 of 605, 0 wrong at >= 90%; sticker digits 256 of 285, 10 wrong at >= 90%
  (3 as 8 x16, 5 as 6 x13). Owner asked (Dec 23): separate UPS digit models? Container check running (scratch upsr/run.py: recipe old
  with / without UPS digit Character Crops, 4 folds by 1Z; own UPS-only reader still to run); verdict owed. To-do list (Dec 19): items
  1, 3, 4, 5, 6 done; 2 (hand work per tool) and 7 open. Export 1655 steps 9-10 report still owed.
- **Runner aliases (owner, Dec 23: "run the new tests under an alias that current runner will accept ... make sure it's handled
  accordingly afterwards"; the installed runner is older than the pinned one: no `--teach locator`, no recipe ups / clutter):** the
  commit's own tools/pc-runner/box/run-job.sh maps accepted names to the real work. (1) **Digit Locator training =
  `pcjob.py submit --kind photo-test --test DigitLocatorTrainingTest [--scale 0.05 = Baby]`** (runs train_all.sh TEACH locator with the
  job's photos; the model comes back as files digit_locator_lrw_b64.txt / digit_locator_tflite_b64.txt + digit_locator_sha256.txt:
  `base64 -d`, check the sha256, then models/ ; plus locator-score.txt and both layout.txt). pcjob's training pre-flight does NOT cover
  this name: by hand before the full job: review_guard.py + exam_guard.py pass, nothing Unconfirmed, a Baby of the same training code
  passed. (2) **Recipe ups = `--kind train --recipe sliver`** while tools/pc-runner/aliases.txt holds "recipe sliver = ups" (log and
  TRAINING.json say ups; real recipe sliver cannot be trained meanwhile). **Afterwards (when the owner has run Reinstall-Runner.bat):
  delete the aliases.txt line, the DigitLocatorTrainingTest class and the two alias blocks in run-job.sh, and use the real names
  (`--teach locator`, `--recipe ups`; Helper.ps1 must list ups / clutter first: it does not yet, add + re-pin).** Babies submitted at
  198ec5c: locator 20261223-160147-0557da, ups 20261223-160152-3c2832; training code changed after them (cb056c0: frozen true boxes),
  so new Babies at the head are needed before any full job.
  **UPS digits (owner asked: separate models?):** container, one look per digit, each UPS digit read by a model that never saw its 1Z:
  USPS-only seeds 586 / 581 of 605 label digits and 278 / 245 of 285 sticker digits (39 wrong at >= 90% on the bad seed); shared reader
  (recipe ups) 585 and 280 (2 wrong at >= 90%); USPS damaged exam 571-575 of 582 against 568-570 -> one shared reader, not separate
  models; candidate = recipe ups team of 3 (container run scratch upsr/models, then PC), judged by the retrain rule.
- **Runner pinned again (Dec 23 evening; owner asked for the update at once and waived waiting for the Windows test):** runner files
  fcdebe5 (Helper.ps1 also accepts recipes ups / clutter), get-installer 7064a5c, Reinstall-Runner.bat ed8cc19. After the owner
  says installed: ping, Baby `--teach locator` + Baby `--recipe ups`, remove the aliases (list above), then the full jobs.
  **Hard Label Exam re-evaluated (owner: "should have been part of the fairness audit"):** NOT a Digit Reader test: three Digit
  Readers scored 181 / 182 / 181 of 198, 214 of 246 copies identical (107 ended on a whole code read, 48 on the quick read); class X
  mislabelled (17 of 48 still answered by a code / quick read). Kept as a whole-app check (report now splits by what answered).
  **Made-Up Hard Digit Exam** (mltools HardDigitExamTest, `HARD_DIGITS=<out> PHOTOS=... [MODELS="name=a.lrw+b.lrw"]`): same damage,
  each digit cut at its true box, Digit Reader alone. First run (7,789 hurt digits): dec06 86.8% / shipped 88.0% / dec22 89.3% /
  recipe ups team 90.2% (wrong at >= 90%: 282 / 242 / 267 / 183) = the real damaged exam's order; but untouched digits only 94%
  right (bad boxes on 14 photos, HEAVY measured as untouched) -> fixed (graded only where every reader is right undamaged; changed
  pixels never "untouched"), rerun owed (scratch hd2). **Recipe ups team (container, scratch upsr/models), retrain rule (a):**
  damaged exam 574 of 582, 1 wrong at >= 90%, log p -0.033 (members 575 / 572 / 577) against shipped 571, 3, -0.058; photo-exam
  1,498 of 1,499 both -> to PC training + card (owner: "do what you think is best").
- **Dec 23 night:** **Runner reinstalled by the owner** (three installs stopped at the final audit: its answer came late / under
  another question; the fourth passed; installer now waits while the Audit task runs, pins: runner files bc98847, get-installer
  676b625, Reinstall-Runner.bat 8e2ea5d; the PC runs 9671f9a = same Helper). Babies under the real names passed (locator
  20261223-205749-b96dfd, recipe ups 20261223-205753-819738); **full jobs: Digit Locator 20261223-211934-60cbe8, recipe ups team
  20261223-211939-46036a** (then: gate, DigitTeamTest, cards per member with --judging DigitReader, cropper_cases). Owed: audit per-step timer (why it was slow), installer quick
  update mode (owner: "do what you think is best": skip unchanged box image / accounts / keys / seal self-test, always the audit),
  runner window status during the Layout Tool steps of the locator job.
  **Made-Up Hard Digit Exam, fair rerun (scratch hd2):** cut check passes (untouched digits 99.9% for every reader); 8,271 hurt
  digits: dec06 91.2% (196 wrong at >= 90%) / shipped 92.0% (157) / dec22 93.2% (165) / recipe ups one model 92.9% (129) / ups team
  94.2% (120); log p -0.326 / -0.287 / -0.273 / -0.267 / -0.234 = the real damaged exam's order -> usable for retrain verdicts
  beside the real exams (never above them). Open: STRIP's "removed" digits are still read 91% right (the gone measure is too eager
  there); WARP left out; 21 photos without a found number line.
- **Shared Digit Reader SHIPPED, clean split (Dec 24, build 618; one reader for USPS and UPS digits, recipe ups, team of 3):** PC job
  20261224-002832-114af7 (Baby 20261224-000704-7630e7; 2,743 USPS Digit Crops + 438 UPS digit Character Crops, held out by package).
  Retrain rule (a): damaged exam 574 of 582, 0 wrong at >= 90%, log p -0.0315 (members 571 / 578 / 576; -0.045 / -0.026 / -0.026)
  against the Dec 20 model 571, 3, -0.058; photo-exam 1,499 of 1,499 against 1,498. Card at 4b1ad07 (jobs 20261224-010450-43b20a,
  010457-c24ea9, 010504-95e504, 010510-bb2676; `--judging DigitReader --members`) against job 20261223-230957-291544: 198 of 198
  counted scans both ways, nothing fixed or broke, no confident-wrong, time -2% with the PC's speed difference taken out -> tie on
  the card, kept by rule (a). 0069 right on both seeds with the team (77 / 99%); members 1 and 2 alone have it second at 75% on
  seed 1. Review page version 91: Current Model 2,743 USPS + 269 UPS label + 169 sticker digits, Current Test also holds the held-out
  UPS digits (336 + 116); UPS letters stay under Confirmed (review_archive.py knows recipe ups). **This is the new baseline model.**
  **Runner pins (quick update + audit step timer; owner has NOT installed yet, not urgent):** runner files eadb2d4, get-installer
  77d9ca3, Reinstall-Runner.bat cf4225f. Windows test: audit 8 s on the CI machine, 5.8 s of it the per-process owner check
  (suspect for the owner's slow audits; the timer will say).
  **Digit Locator full rerun** 20261224-010550-b41f52 (same code, same data as the failed one): **NOT KEPT, no card.** Gate passed this
  time (exam packages 1,858 -> 1,858 of 1,889, off 0, missing 31), but it does its own job no better: training packages 2,239 -> 2,232
  (off 4 -> 11), damaged labels 1,057 -> 1,060. Per label (score sheets in the returned files): 0018 (intact, hand truth) 22 -> 12 hit
  with 9 off, 0171 +1, 0219 +2; every other of the 291 labels identical. **The two runs differ by 14 exam digits from each other = the
  training's own run-to-run spread is bigger than anything the hand boxes add** (55 hand-truth labels among ~200 real strips and the
  made-up ones). Before the next try: a fixed seed + three seeds per run (keep the best by the training-package score, gate on exam
  packages), and more whole-line hand truth (export 1911's 174643 / 181410 are still not in). The candidate is in the job's files.
- **Dec 24, autopilot (owner: 5 hours; "review the repeat failures yourself ... fix SOMETHING ... or purge"; build 619):**
  **Runner audit:** the owner's ping showed AUDIT STEPS MS TOTAL 262,038, "processes" 256,183 (one GetOwnerSid question per process).
  Audit.ps1 now lists every process with its owner once (BoxProcs; a process whose owner the listing cannot name is still asked
  singly); CI checks the listing against the old question (26 = 26); CI audit 4.7 s. **Pins (owner has NOT installed; only when no
  job runs): runner files ca6e1c9, get-installer d5a7e8c, Reinstall-Runner.bat c321b52.** After the install: ping, read AUDIT STEPS MS.
  **Digit Locator training:** fixed seed, three seeds per run (train_locator.py [seed]; train_all.sh loops 1 2 3, the candidate =
  best on TRAINING packages by `locator_gate.py --pick`, only it meets the gate on exam packages; one runner-window stage per
  seed). Baby 20261224-054530-9ad54f passed; **full job 20261224-060141-7fafe4 (2 h 45 min): KEPT, shipped in build 621.** Gate passed
  (exam packages 1,858 -> 1,858 of 1,889, off 0); training packages 2,239 -> 2,242 (off 4 -> 2), damaged labels 1,057 -> 1,060
  (off 2 -> 0); cropper_cases.py 113 -> 114 of 123, none worse. Card job 20261224-085722-f7d031 (6fa8000) against the All On of
  4b1ad07: 202 of 202 counted scans both ways, nothing fixed or broke, no confident-wrong, time +4% with the PC's speed difference
  taken out (same-size model: noise) -> tie, ON by its own job (a slim gain). **All three seeds scored the same 2,240 on training
  packages: not checked whether the three models really differ (only the candidate comes back): check with the next locator job.**
  The Layout Tool passes work one photo at a time (owner saw an idle CPU): making them use every core is open (the loop shares
  global state). **Builds 620** (Discard removes the scan's sticker sample; a rescan keeps the first scan's UPS Character Crops:
  TrainingCrops.hasUps), **621** (Digit Locator), **622** (Label Dropped Character Fill on). Shared Digit Reader on held-out UPS
  digits (scratch upsheld): sticker 115 of 116, 0 wrong at >= 90% (Dec 20 model 106, 5); label 329 of 336 (Dec 20 model 332), 0.
  **UPS card on the corrected photo set (finding 1; job 20261224-043648-0c729d, 500164e): 92 right of 102 scans (51 photos), no
  confident-wrong = the new UPS baseline.** Wrong on both seeds: 0039, 0130, 0186, 0294 (export 1911; 1Z print read in pieces only); on one seed: 0267, 0298 (all hard 1Z print: wait for a UPS character reader).
  **Repeat Failures reviewed by eye (helper on 10x zooms, scratch rf_eye/):** usps-0069 cured (shared reader right on both seeds) ->
  off the page; usps-0126 and usps-0212: the USPS number is NOT on the photo (digits covered by stuck-on paper / a second UPS band,
  barcode half gone, no Data Matrix), the app's UPS stop is right -> tools/unrecoverable.list, off the page (their entries are kept
  in scratch review_removed_fails_1224.txt). ups-0039: all 18 characters printed clearly, the J touches the box line after it and
  is read as nothing on every frame -> **Label Dropped Character Fill ON** (`LR_NO_LABEL_DROP_FILL=1` off; card test
  UpsReportCardOffLabelDropFillTest; UPS card job 20261224-061346-a488d9: 94 right of 102 against 92, only 0039 changed (both seeds right at 55%), no confident-wrong, not slower = new UPS baseline; UpsNumber.findDropped: a label line "1Z" + 15 characters and nothing more, filled by dropFill
  when exactly one way gives a known shipper + check digit, two lines must agree, 55%): container, the three photos: 0039 right on
  both seeds.. ups-0130 / ups-0186:
  readable by eye (thin faint print, 13-14 px high on photos only 1,080 px wide), the Text Reader cannot; an enlarged re-read of
  the 1Z line (tried x1.5-3, "UPS Line Zoom") reads no better -> removed, not shipped; they wait for a UPS character reader
  (pending UPS work). Scan logs mask the word UPS as XXX (grep accordingly); `LR_ALL_LOGS=1` keeps every scan's whole log.
  **Made-Up Hard Digit Exam, clean rerun (scratch hd3; 8,286 hurt digits):** shipped team 94.2% (118 wrong at >= 90%, log p -0.242),
  its first member 92.4% (136), Dec 20 model 91.9% (158), dec22 93.1% (166), dec06 91.1% (195); untouched digits 99.9% for all.
  The container run takes ~1 h 50 min (single thread): PC next time. Fair-test audit: finding 10 half closed (the hidden UPS
  barcode's shipper number reaches only the USPS Shipper Match, not the UPS reading), 6 and 7 reported, rule = owner.
  Review page version 93: usps-0069, usps-0126, usps-0212 and ups-0039 off the page, ups-0130 / ups-0186 carry the eye verdict.
- **Dec 24 afternoon (owner: "get 1-7 done" + UPS-only print jump; builds 623, 624; runner installed by the owner: ping AUDIT STEPS MS
  TOTAL 27,863, was 262,038):** **UPS Only Label jumps to the print screen (build 623):** a 1Z read at >= STICKER_BELOW goes straight
  to the UPS print screen (once per scan: Back does not bounce forward); unsure = the sticker question, and a sure sticker read jumps
  the same way (PhotoScreens onUpsAuto, App upsAutoPrinted). **ML Kit Barcode Reader In Its Own Process ON (build 624;
  `MlKitBarcode.OWN_PROCESS`, BarcodeProcess.kt: BarcodeService in process :barcode, image as a gray-byte file, answer as JSON):** a
  libbarhopper crash ends only the helper (that read is empty, the scan goes on); helper not reachable or it reports an error = reads
  inside the app as before (rest 60 s / 10 min); three deaths in five minutes = that reader rests 30 minutes; right after a death the
  image is never read inside the app. Reviewed by a fresh agent (blocker fixed: ML Kit is not set up in a second process by itself ->
  MlKit.initialize in the service; a failed read is reported, not returned as "nothing found"; two races fixed). **Cannot be tested
  without a phone: next export, look for CrashLog notes "ML Kit barcode helper answered its first read" (works), "could not read" /
  "not reachable" (fell back), "died while reading"; and phase 1 "MlKitBarcode" ms (each frame now goes through a file).**
  **Digit Locator checks side by side:** train_all.sh trains the three seeds, then one gradle call `-PtestForks=3 --tests
  '*.LayoutToolSeed*Test'` (LayoutToolTest.kt LayoutToolSeed1/2/3Test; env LT_SEEDS, LT_SEED_OUT, LT_SEED_MODEL); seeds.txt /
  locator-score.txt carry each seed's model sha256 and the job returns locator_seed<N>_layout.testvec.json (answers "do the seeds
  differ"). **Fairness fix: the Digit Locator had trained on 5 damaged-exam labels with whole-line hand truth while
  tools/cropper_cases.py counts damaged-exam labels as unseen:** LocatorReal.kt now leaves out `ExamSplit.isDamagedExam` labels, so
  only 4 hand-truth labels (training packages) teach it; **Hand recrops on damaged-exam labels do NOT teach the Digit Locator (owner, Dec 24: "do what
  you think is best"; Claude's decision: they stay test material, never mix; only training-package hand truth teaches it).** Hand truth +2 (export 1911: 181410, 174643; both damaged-exam = grading truth only;
  tools/hand_truth_sheets.py fix token `<pos>:<x0>-<x1>,<y0>-<y1>` for a sloping line). Jobs at the build-624 commit: Baby
  20261224-135052-611b19 (the earlier Baby 20261224-134141-359023 predates the fix), then the full `--teach locator` job; card tests
  **ReportCardHalfTurnedTest / ReportCardHalfTurnedOffUpsideDownTest** (every exam photo half-turned before the burst; jobs
  20261224-135057-fe4a40, 20261224-135101-3a71c4) = the Upside-Down Label Check's own card. **Result (against the upright All On of
  6fa8000): half-turned photos with the check 201 right of 202 counted (only 0069/s1, the knife-edge scan; no confident-wrong, time
  +1% with the PC's speed taken out); with the check off 155 of 202 and +109% time -> the check gives back 46 scans.** Full Digit
  Locator job 20261224-142330-8e95c6 (Baby 611b19 passed): **NOT KEPT, no card: gate passed but every score is identical to the
  shipped model** (exam 1,858 of 1,889, training 2,260 of 2,370 off 1, damaged 1,076 of 1,209). **The three seeds do differ** (three
  model sha256; training-package scores 2,259 / 2,259 / 2,243): item 1 answered. With damaged-exam labels out, only 4 hand-truth
  labels teach it: no further Digit Locator training until there is more whole-line hand truth on TRAINING packages.
  **96 tool re-cuts on the review page (source up1; page version 94): MARKED by the owner Dec 24 evening (marks1224b): 94 green = the upgrade is confirmed there, 2 Red = the tool still cuts them badly (damaged exam: ...890633 position 10, ...5506950 position 21; open cropper cases, their hand recrops stay in the folder). review_done.py: nothing Unconfirmed, TRAINING MAY START; add_replacements.py added nothing (every position already holds its hand recrop), so there is nothing new to train on.** Of the
  114 that tools/cropper_cases.py grades RIGHT, Claude's eye pass of all of them left out 18 (scratch up_dropped_1224.txt: 16 with a
  neighbour's sliver / two digits / half a digit, on ...818619, ...6950, ...6233, ...4602, ...8906, ...6425, ...1675, ...7428; 2 on
  the sideways photo, whose yellow boxes the tool cannot draw). **So cropper_cases.py's RIGHT (box position only) is too lenient: it
  must also grade the cut picture (neighbour ink inside the Digit Crop) before the next cutter change is judged by it.** **DONE (Dec 24 evening): grade CUT BAD** = box right, picture wrong: the tool's Digit Crop is laid over the owner-approved hand recrop of that position (best shift and size; under 90% of the hand recrop's ink, under 85% of its own ink on it, or >= 10% of its ink left / right of the digit); RIGHT cases near the limits carry `look` in cases.txt (Claude opens each). On the shipped cutter: **RIGHT 101, CUT BAD 13, OFF 9 of 123 = the new cutter baseline** (training packages 55 / 3 / 0); it catches 12 of the 18 known bad cuts, both owner Reds fall in `look` (9 cases), 4 slight ones pass (...1675 position 2, ...818619 positions 18-20), one owner-green cut is called bad (...267521 position 0). tools/upgrade_recuts.py takes RIGHT only, so CUT BAD never reaches the page. **Neighbour Gap Sides ON (Dec 24 night, build 625; `LR_NO_GAP_SIDE=1` off; card test OffNeighbourGapSides; CharCrop.render: walking outward from the glyph's side through the Digit Crop's side margin, a column with clearly more dark pixels than the lightest column passed is the next digit's ink and is blanked with everything beyond; never inside the Digit Locator's box):** cropper cases RIGHT 101 -> 103, CUT BAD 13 -> 11 (training packages 3 -> 0 = all three cured; owner Red ...890633 position 10 clean now; ...5506950 position 21, the other owner Red, got worse: its Digit Locator box is off, positions 22-25 are OFF there); 70 training labels: 108 of 1,585 cuts change on 36 labels, slivers gone, none worse by eye; card card-20261224-231225 (4b578d3; jobs 20261224-231235-1a8b3f / 231242-3c8905): 202 of 202 counted scans both ways, nothing fixed or broke, no confident-wrong, time +2% for OFF with the PC's speed taken out = tie -> ON by its own check. **Cutter baseline now: RIGHT 103, CUT BAD 11, OFF 9 of 123.** The 11 left are all on exam / damaged-exam labels (half digits, wrong boxes on 174643 / 181410 / 093624): never tuned on one by one; they need more whole-line hand truth on TRAINING packages for the Digit Locator. After the
  owner's marks: review_done.py -> add_replacements.py -> review_done.py. **Digit Cropper leftovers:** 171815 all 14
  cases RIGHT now; 175717 is no miss (the label is folded: its last three digits are not on the photo); **tools/upgrade_recuts.py**
  (new): 114 former Red positions are RIGHT and wait to go on the review page as `upN` AFTER the Digit Locator verdict (they add
  Unconfirmed = no training until marked; the page source already has the caption). **Sticker misreads by the Text Reader** (34
  non-final samples, positions 2-17, best read): digits 6 of 413 wrong (0 as O x3, 5 as 6 x2, 8 as E), letters 0 of 131 -> no letter
  reader needed for stickers on today's data. Open from the seven: the 10 badly cut stickers, sticker yellow boxes on the review
  page, UPS-only / sticker card photos (only one plain UPS label exists, a training package: next export).
- **Build 616's shared Digit Reader TAKEN BACK (Dec 24, build 617 = Dec 20 model again): training / test mix found by Claude after
  shipping.** cv_digits.py held UPS Character Crops out by their 1Z only; the tests are split by the package's USPS number. Of the 683
  UPS digit Character Crops that model trained on, 196 were cut from photos / stickers of photo-exam packages and 49 from damaged-exam
  labels (155 sticker digits have no known package). Its damaged-exam and card numbers below are therefore NOT valid. Fix:
  `training/ups_crops/packages.csv` (1Z -> USPS number it was photographed with; **`python3 -I tools/ups_packages.py <private repo>`
  after every tools/add_ups_crops.py**, `--check` in prepush) + `exam_split.ups_held` (held when the 1Z, or any of its packages, is
  a photo-exam / final-exam package or a damaged-exam label): 438 UPS digits train now (269 label + 169 sticker), 245 fewer. The
  earlier container comparisons of recipe ups (scratch upsr, hard digit exam "ups team") carry the same flaw. Clean retrain: Baby,
  full recipe ups, DigitTeamTest, card. The review page was cleared for 616: rebuild archive.json after the clean verdict.
- **Shared Digit Reader (NOT VALID, see above; was shipped (Dec 23 night, build 616; one reader for USPS and UPS digits: recipe ups, team of 3):** PC job
  20261223-211939-46036a (2,743 USPS Digit Crops + the UPS digit Character Crops of training packages). Retrain rule (a): damaged exam
  576 of 582, 1 wrong at >= 90%, log p -0.031 (members 575 / 575 / 578) against shipped 571, 3, -0.058; photo-exam 1,498 of 1,499 both;
  Made-Up Hard Digit Exam 94.2% against 92.0% (container twin). Card at 9161141 (jobs 20261223-231637-1c7945, 231644-791406,
  231650-553a38, 231656-f2fb49, `--judging DigitReader`) against a fresh All On of the Dec 20 model (job 20261223-230957-291544,
  bee876b): 198 of 198 counted scans both ways, no confident-wrong, time -3% once the PC's own speed difference (+17% on whole-barcode
  scans) is taken out -> tie on the card, kept by rule (a). **0069/s1 (unrecoverable.list: unreadable for the Digit Reader) now has
  the true number second at 75% (was first at 77%)**, the team and each member alone; 0069/s2 right at 82%, 0068 behind its UPS stop
  right at 62 / 96%. Review page cleared (marks1224, page version 90): Current Model 2,743, Current Test 1,741 + 582; 0 Unconfirmed.
  Open: archive.json still lists the UPS Character Crops as "in no shipped model yet" (review_archive.py counts real_crops only).
  **Digit Locator retrain NOT KEPT** (job 20261223-211934-60cbe8, first run with the fair gate): exam packages 1,857 -> 1,843 of
  1,888, off 0 -> 7, missing 31 -> 38 (all of it on damaged labels: 1,050 -> 1,037); training packages 2,234 -> 2,236. Why: not
  known yet; train_all.sh now returns both score sheets + the candidate (digit_locator_candidate_not_gated.lrw, locator_before_layout / locator_after_layout.testvec.json = plain text) when the gate fails;
  Baby 20261223-234559-3d5183 submitted at 2b92e60, then a full rerun to read the sheets.
  **Runner aliases removed** (9161141). **tools/report_card.py:** `--members a.csv,b.csv,c.csv` (a lost scan the candidate's own
  seeds disagree on = seed luck, not counted), fixed / broke say packages and "behind a UPS stop", "PC speed check" (time ratio of
  scans that ended on the same whole barcode read = the PC; the rules use the time with that taken out).
  **Installer quick update + audit step timer (b116696, NOT pinned: Windows test first):** box disk kept when the box image is the
  same and its fingerprint matches (then the install-time seal self-test is left to the first job's box, which always runs it);
  Audit.ps1 writes audit-times.txt (installer prints the slowest steps, ping line "AUDIT STEPS MS").
  Export 1655 step 10: token audit 457M tokens, 98% context re-reads (217k per turn, 2,069 turns).
- **Fair-test audit, first pass (Dec 23): `docs/fair-test-audit.md` (11 findings, status per finding; read it before any card / verdict).**
  FIXED: final-exam packages were inside everyday scores (DigitTeamTest: 242 of 1,741 Digit Crops; Layout Tool exam line; Sureness "exam"
  rows; the whole UPS card): `ExamSplit.isEveryday` now. **New everyday baseline, shipped Digit Reader: damaged exam 571 of 582 (3 wrong
  at >= 90%, -0.058), photo-exam Digit Crops 1,498 of 1,499 (0, -0.0037); every older "1,741" number included final-exam packages.** The
  UPS card's next run has fewer photos (old cards not comparable). OPEN (in the doc): switch fire counts on the card, Digit Locator gate
  truth, log-p clip, unrecoverable.list matching, verdict per package, hard exam decode endings, cropper_cases on exam packages.
- **Fair-test audit after the runner queue (owner, Dec 23):** once every queued runner job has run, audit each job's test: did the tool /
  model get a fair test? Examples from the owner: a Digit Cropper must not be graded on impossible digits; a UPS barcode reader must NOT
  be given labels where another path to the answer bypasses the UPS barcode. Per job: what was fed in, what could not be solved by the
  tool under test, what was solved by another path; fix the test, rerun, report old vs new.
- **Owner's to-do list (Dec 19; not started unless noted):** (1) review every SOP and say what should be added; (2) answer the owner: how much
  tool work does Claude still do by hand, and what is not good enough yet for the tools / models to do it all (list per tool); (3) **review the whole
  Developer Mode: it must collect every kind of data our tools and models need from every label and sticker (USPS Digit Crops, UPS label Character
  Crops, sticker samples, Barcode / Data Matrix / Number Line Crops, bursts, reports, logs), and both export buttons must export all of it** (known
  hole: export 20261218-2201 had no `ups_crops/` at all); (4) **test audit (owner, Dec 19):** for every tool / model, look at its last-run test and decide whether the
  test setup is fair and properly designed for that specific tool / model; fix where needed, rerun, compare old flawed result vs new; then write the
  test setup down permanently per tool / model (docs/training-and-tests.md) so it is not forgotten; (5) **review page audit (owner, Dec 19):** audit the review web page for bugs and make it ironclad (page code, the scripts that build / publish it, a browser test of every function before each publish) so it has no more issues. (6) **runner job standard (owner, Dec 19):** standardize how jobs are sent to the PC runner so they do not fail, crash or hang (one way to submit every job kind, pre-flight checks, Baby run where it applies); write an SOP for it if needed (docs/pc-runner-sop.md). (7) **half-cut weight (owner, Dec 19 night; decide first if worth it):** try different weights for the half-cut copies (today 0.5) to find the best balance. Claude's verdict: not worth a full sweep now: the whole gain is ~3 digits of 323 and seeds differ by ~4, so weights cannot be told apart on today's damaged exam; do it only if the recipe is kept, and then as a small container check (0.25 / 0.5 / 1.0, 3 seeds, judged on damaged exam + half-wiped clean test digits), or when the damaged exam is much bigger.
- **Moved to docs/project-notes.md (Dec 22, word for word, "Known state snapshot (CLAUDE.md, Dec 22 afternoon ...)"):** Dec 19 afternoon (Upright Bars, Box-Led Cut, Sureness Refit 2), the owner's review of the 110, the 49 re-cut replacements, Developer Mode data fixes, to-do list progress, the two retrains not kept, half-cut recipe, Dec 20 "work on those 5" (Split Side Cut, hand truth for damaged labels, Sticker First), runner window + layout editor (`pcjob.py shot`, `--kind layout`), test audit, cropper test cases. Grep there by tool name, card id, job id or photo id before working on any of it.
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
- **On:** Damaged Digit Keeps Its Box, Reader Shape Guard, Neighbour Gap Sides, ML Kit Barcode Reader In Its Own Process, Label Dropped Character Fill, Thin Ruled Line Blank, Counted Characters, UPS Only Label, Sticker And Label Merge, Barcode Dispute, Box-Led Top And Bottom, Ruled Line Blank, Upside-Down Label Check, 1Z Means 26, Torn Line Read (LR_NO_TORN_LINE=1 off; card test OffTornLine; card card-20261220-132819: 172 of 176 both ways, no confident-wrong, +2% time = tie, kept on by its own-job score: damaged labels' Layout Tool hits 957 / 990 -> 992 / 1,005), Split Side Cut, Sticker First, Box-Led Cut, Sureness Refit 2, Upright Bars, Sticker Hand-Over, ML Kit Barcode Crash Guard, Ground Saver Fixed Digits, Ground Saver Known Starts, Shipper Match, ZIP Hint, Check Digit Fill, Two Against One, FNC1 Anchor, USPS Barcode Area Only, Bar Gain Anchors, Ground Saver Keeps 26, Combine Once, Five Looks Per Digit (LR_NO_DIGIT_LOOKS=1 off; card test OffFiveLooksPerDigit), Digit Reader On Every Core, Phase 1 On Every Core, Sideways Label Check, Settle Before Repair, Number Line Picker, Re-Alignment On Every Core, Early Leader Check, Scan Planner (Barcode Peek, 2D Code Order, instant confirm), All-Core Barcode Step, Data Matrix Repair On Every Core, Sureness Refit, Tile Readers On Every Core, Not-UPS signs, Digit Locator, Combined Evidence Search, Curved Digit Bands, Sureness Double-Check Model, Closer Digit Crop, Adaptive Burst, Number Line Early Stop, Data Matrix
  Repair, UPS Shipper Patterns, UPS Burst Fusion, UPS Ranked Reading (LR_NO_UPS_RANK=1 off), USPS-first order, Early Website
  Check, Auto-take rule, Shared Text Boxes, Bar Straightener (fallback), Label Corner Finder extra frame, Ordered Line Read, Text-Read Cache (LR_NO_READ_CACHE=1 off), Digit Cropper slip fix (SHIFT_GRID; LR_NO_SHIFT=1 off; Dec 15
  card TIE), Blank cells red X (LR_NO_BLANK=1 off). **Off/retired:** Layout Guess Model (not packed), Smudge Cleaner
  Model, Learned Barcode Positions, Flattened Number Line, Same-Label Digit Matcher, DigitTta, UPS Barcode Repair (rebuild pending), Curved Edge Fit, Printed Line Mesh.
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
- **`[no build]` (owner, Dec 25):** a push that changes nothing the app does (tests, notes, lab work, debug-only lines) carries `[no build]` in its commit message: build.yml runs the tests but makes no APK, so no release, link or notification. Never on a push that changes the app's behaviour or models/.
- **Pushing:** no push while a build runs (publish 403 = tag on a commit no longer the head; fix: re-dispatch build.yml).
- **Plan order:** speed work (after a fresh export; audit A-items); perspective correction + layout tool; Combined Evidence Search (exam headroom small, Dec 15: of the 3 failing non-UPS exam labels, 0069 has no evidence for its true digits, LT...GB is outside the number list, and 0031 loses only because the clear-print rule (Fusion.unanimous -> EPS_OUTVOTED) outvotes digit model + barcode partial that both have the true 8/9 - that rule came from a real label, so not touched; Dec 14: score every candidate number on all evidence at once -
  partial bars, single digits, Data Matrix pieces, check digit, postage signs - instead of per-reader votes; behind a switch,
  Report Card decides); Burst Merger (frame stacking) once real phone bursts are collected; Barcode Repair Model
  vs Damaged Barcode Solver (not built); UPS Digit Reader only with many more stickers. Later: kiosk. DROPPED (don't propose):
  whole-line digit model, "digit with neighbours" model, better-capture prompts (second angle, slanted flash, move closer; owner takes the best possible pictures, Dec 14).
