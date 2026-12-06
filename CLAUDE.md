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
- When asked for agent opinions or red-team reviews, actually spawn fresh agents.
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

**4. Digit crops (training_crops/)**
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
- [ ] Rebuild the region samples from the private photos (`RealRegionsTest`) and commit them privately.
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
- The damaged exam (training/real_damaged_test, 106 clean digits, 5 labels) is reported, not decisive;
  grow it from exports.

## Keep-or-drop rule for every model/tool (owner, Dec 6)
Judged on the held-out exam photos (plus the damaged-digit exam), User Mode, two runs with different burst seeds:
1. No new confident-wrong answers (>= 90%) - zero tolerance.
2. A difference no larger than the seed-to-seed difference is a tie.
3. A clear accuracy gain wins, even if up to ~20% slower.
4. Tie -> speed decides (faster goes in; otherwise keep the current one).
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

## Known state / pending (update as things change)
- Digit model (Dec 2 2026, run 145): OLD recipe trained on all 1,861 real crops, 11 epochs; clean damaged
  exam 97.6%. CV: OLD 99.62% vs NEW 99.36% out of fold (NEW lost); SCAN (scan-line copies, soft edges)
  99.62% vs OLD 99.41%, equal to seed noise (+0.21): a tie, kept OLD. The owner believes scan lines help:
  rerun the SCAN trial (`digits-cv.yml` dispatch: runs=old1,old2,scan1 challenger=scan1 only_if_win=true)
  whenever the crops/exam have grown noticeably.
- Region detector off (synthetic benchmark); re-decide on real photos. Restore frozen.
- PC test runner (`tools/pc-runner/`): reviewed (Claude high-effort + fresh-agent red-team reviews, Dec 5),
  then an automatic **Windows test** (`.github/workflows/pc-runner-windows.yml`, `ci/`: probe x2, install
  fresh + reinstall in -CiTest mode, both runner accounts working through their real tasks, LRBox attacks
  (NTUSER.MAN, a hidden task) caught by the audit, uninstall x2) on Server 2025 + 2022: ALL PASSED at
  b426981 after two more fresh-agent checks. **Owner's rule: no new line to paste until this test passes.**
  Box image `pc-runner-rootfs-193` pinned in Install-Runner.ps1; get-installer.ps1 pinned to runner files at
  b426981 (pin commit 97f3130; get-installer.ps1 there SHA-256 a321dcf35afb...; Probe-Wsl.ps1 there
  71f3642b0b59..., Uninstall-Runner.ps1 c66962ac70f2...). Findings (DESIGN.md "Windows test"): S4U
  refused on Home -> stored random password tasks; LSA API for rights; exact key ACLs; registry/profile-root
  starting point recorded per PC; LRBox gets Modify (not read-only: TEMP profile) on its profile root;
  Windows keeps these profiles loaded until restart -> accounts removed at once, LR* profile folders by a
  one-time SYSTEM startup task \LabelRescueCleanup\Profile-<SID>. Uninstall-Runner.ps1 exists (owner asked).
  Next: owner runs the probe line at 97f3130 (should print RESULT: PASS and "Cleanup done"; it also clears
  the old LRProbe leftover), restarts; then OWNER-STEPS with the get-installer line (hash of get-installer.ps1
  at the pin commit); then add the installer's signing key line to `tools/pc-runner/cloud/allowed_signers`.
  **Dec 6:** probe PASSED on the owner's PC; installer fixed twice (WSL Hyper-V firewall setting missing on
  Home 26300 -> created; key paste -> clipboard fallback). Seal self-test then failed on the OUTER box layer
  only ("vsock to host", "binfmt interop"); the sandbox was clean. **Owner accepted these two (Dec 6)**:
  BoxRun.ps1 accepts exactly those lines (DESIGN.md "Seal findings accepted by the owner"). Installer pinned
  at 1f18934 (pin commit 8b60c93). Installed, key in cloud/allowed_signers; first signed results Dec 6
  (core 128/128 in 81 s; phone-like 19/20, 78% in 146 s, 7 labels at a time). Dashboard window (Dashboard.ps1,
  view only) added; Helper git mirrors moved to $State\git (they collided with jobs/results: no job ran);
  History->Add-JobHistory (alias clash). Latest pin: runner files 24e230a (daily limit 50, hidden dashboard console). GPU: off (fresh-agent review Dec 6:
  small gain, NVIDIA RTX 2070 only, big attack surface); B must also set gpuSupport=false + seal-check /dev/dxg.
  B bundle also gets the live preview (owner, Dec 6): a one-way progress feed from the box (text + raw grayscale
  images decoded by the dashboard itself) showing training curves, crops with guesses, labels ticking off, plus three rings (owner, Dec 6): CPU, memory and GPU use of VmmemWSL (perf counters; GPU shows "off"). Mockup sent Dec 6; always dark mode (owner): dark window, live panels left, rings/checks/history/log right. **Follow-up B (background):**
  close both at the outer layer (seccomp no-vsock for all outer processes, hide /init + /run/WSL, capability
  tests, new box image, fresh-agent review of the change only, Windows test, re-pin), then remove the list.
  Any runner-file change needs the Windows test to pass and a re-pin. Open items: REVIEW-TODO.md. Windows
  Remote Control can't serve folders to cloud sessions (anthropics/claude-code#108825).
- **In-app USPS/UPS lookup (owner, Dec 5):** the results screen's USPS button and the UPS button open
  `TrackActivity` (a WebView limited to usps.com/ups.com; internet permission is back for this only;
  ML Kit's logging transport removed). Tested on the owner's phone: both sites load normally (no bot
  block). `assets/web_guide.js` reads the page by text, never clicks. Dev setting "Auto mode
  (experimental)", default ON, applies in user mode too: USPS = the one real result (status not "not
  available"); the ZIP (barcode ZIP + label text ZIPs) only breaks ties;
  exactly one real result is used at once (ZIP only breaks ties); 2+ real -> popup with the app's probability (renormalised among them) and ZIP
  match for the owner to check on a postal computer (owner: no popup for a single real one). Auto shows
  no website: a black screen, progress bar and live steps; 0 real -> says so and closes; unreadable or
  45 s -> reveals the page with the guide. UPS = the USPS number UPS links ("USPS Tracking
  ID", origTrackNum). Auto off = guided: pulse + bouncing arrow on UPS's USPS link, then USPS Copy;
  a copied USPS number returns to the app (clipboard popup as before). User mode clears cookies/site
  data on close. Dev: browser test section (random USPS/UPS numbers, 10-guess test with optional ZIP,
  log in Copy browser log + bug report). User mode + auto: the lookup (top 35 guesses) starts by itself once
  the guesses are ranked, once per scan; if no USPS number was read, or USPS knew none of the guesses,
  the most likely UPS 1Z number is looked up on UPS and its USPS number used. A clean barcode read
  (fullDecode) skips the lookup and goes straight to the print screen. Results to collect: auto picks vs truth over real scans.
- **User roles (owner, Dec 5; DORMANT):** Carrier / Clerk chosen once at first run, locked, changeable only
  in dev settings. Framework built but off: `data/UserRole.kt` (ROLES_ENABLED = false, DEFAULT = CLERK),
  `ui/RoleScreens.kt` (RoleChooserScreen, RoleSetting = a Clerk [switch] Carrier toggle; not wired). Barcode screen takes `role`: Carrier =
  Back + Done (no Print); Clerk (shipped now) = Back, big blue pulsing PRINT, Done styled like Back. Done
  returns home in both. To enable: set ROLES_ENABLED, show RoleChooserScreen when needsChoice, add
  RoleSetting to dev settings.
- **SOP for the PC runner (owner, Dec 5):** a draft is set aside in
  `tools/pc-runner/SOP-PC-RUNNER.md`. Once the runner is installed, audited and has returned its first
  signed real result, merge it into the SOP above and use it from then on (it lists what to change).
- Friday's held training data = export 20261204-1909 (intake done Dec 5). Retrain started on the PC runner Dec 6.
- **Friday Dec 4 (owner's order, don't forget):** the first PC-runner jobs include the held retrain
  (digits; region detector on real photos) plus timing every scan stage on the owner's full-res photos,
  then speed work: (1) barcode work only over the bars covering missing digits, (2) read frames while
  still capturing; then layout use (owner wants all in effect, needs real-photo measuring): (a) exact
  digit slots per design (font/pitch from intact labels) to cut digits through smears, (b) reverse
  lookup (number line placed from a surviving barcode/banner), (c) early fill of known shipper starts
  (check digit confirms, never trusted alone); frame-value test (replay damaged scans with the first
  2/4/8/14 frames: accuracy vs time) to decide a shorter or adaptive burst (intact labels: the first
  full-res still decoded 67 of 74). No training before then.
- **Friday to-do, export-work speed (owner's call: no accuracy loss):** (1) one intake script for SOP
  steps 1-3 (unzip, private archive, photos.list from each scan's REAL NUMBER, DataMatrix crops, flag
  list), printing counts checked against README.txt; (2) PC runner runs PhoneLikeTest/ToolBench/region
  rebuild per export, Claude reads the summary; (3) batch small exports (urgent bugs at once); (4) fresh
  session per export, CLAUDE.md updated after every decision; (5) medium effort for scripted steps.
  **Crops keep Claude's full attention** (every crop studied, no marked-first shortcut) until the app
  crops reliably on its own; the Friday layout work (exact digit slots per design) is meant to get
  there. Whether to speed up the crop review is decided by the high-effort Claude on Friday after all
  the new work is done (side-by-side test on one export first).
- **Export Dec 4 (20261204-1909) intake, Dec 5:** 181 crops added (2,068 real crops), 23 to the exam,
  37 rejected. Fixed: torn routed barcode layout (22/26 start 91-95), UPS sort barcode ("VT 056 0-01",
  a Code 128 "420+ZIP") no longer read as the USPS barcode (LabelZones.upsSort), stage-time log line.
  For Friday's work: (1) crop bug reproducible on the desktop: photo 20261204-154838 (private repo;
  number line right under the barcode, OCR box 79 px tall for 18 px digits, every crop is barcode);
  (2) two intact Target labels (084708, 084940) took ~100 s: slightly faint bars no reader decodes,
  the quick read missed on the phone's two sharpest frames, so all 14 frames got the text pass
  (desktop quick read: 9 s). Candidate: a second quick-read try on more frames (frame-value test).
- **Owner's decision (Dec 5): real work waits for the PC runner**, and as much as possible (training,
  benchmarks, region detector, timing/frame-value tests) runs on the owner's PC for speed. Review
  findings (Dec 5): many draft bugs + the drafted runner only ran ToolBench/core tests with text
  results; being extended with job kinds, model files back, Python/TensorFlow in the box, and a
  2-minute WSL-under-S4U probe for the owner before the full install.
- **PC-runner job after the retrain (owner agreed Dec 5):** a trained damaged-barcode symbol reader.
  Training data from the existing private photos with proven numbers (~170 labels, every symbol labeled
  by the known number; mostly intact, plus generated damage checked by the blind eye test); the real
  damaged barcodes (barcode_examples, damaged photos) are the exam, never trained on. It feeds the
  same checksum search (Code128Partial); kept only if it beats the current decoder on that exam.
- **Label printing (Dec 5, owner's final call):** the barcode screen has only a Print button. It prints
  the built-in setup (`PrintProfile.BUILT_IN`, the owner's exported settings: JD-268BT, USPS 2DPRNT
  1-1/4 x 4-3/8 in, 203 dpi, TSPL, darkness 5, speed 1, "USPS TRACKING #" + a row of 4 DataMatrix squares
  ~18 mm + the number); no settings screen. Only the printer choice is saved; if the printer isn't found a
  picker opens (PrinterPicker). TSPL status (ESC ! ?) before/after printing -> "Printer Error: Out of
  labels, or lid is open." (JD-268BT can't tell them apart; jammed/paused kept) Calibration needed once per label type (GAPDETECT
  via the old dialog; now: the printer's feed-button learn). Code: core `print/`, app `print/LabelPrinting.kt`.
- Learned barcode positions (done Dec 2): every intact label kept (exact repeats dropped, 40 per
  design), the design's own spot used once it has 3 labels (design guessed from the number line's
  start), else all designs weighted equally. Only the first place searched; the full search follows.
- Learn-mode limits (5 labels per layout) count by `LayoutFamily` (UPS Ground Saver = one family,
  EasyPost/Vinted, Endicia, Pitney Bowes ID runs = one each), not raw Mailer ID (UPS leaked: 21 labels, 16 IDs).
- **Owner's request (Dec 2):** after the Friday job, once things are at a good point (runner working,
  retrain and new work shipped, CLAUDE.md fully up to date, nothing half-done that only this
  session knows), tell the owner it's a good time to consider starting a new session.
  The owner plans to work on the kiosk setup (`docs/kiosk-plan.md`) in that new session.
- **Accuracy/speed ideas (brainstorm Dec 6, owner's answers):** (1) confidence checker (small model on scan
  evidence: honest percentages + safe early stop) - planned; (2) same-day neighbour numbers - tested on 102
  confirmed numbers: 18 share 15+ leading digits with another number confirmed that day, 8 share 18+; owner
  sees packages arrive randomly -> low priority, maybe a weak hint later; (3) USPS API - NO (owner: its terms
  forbid what the app does); (4) damaged-barcode reader - planned; (5) digits-only number-line reader -
  only if cutting is still the weak point after the layout work (owner agreed Dec 6: exact digit slots first); (6) number-line locator = the region detector already planned (no separate model);
  (7) frame stacking of the number strip - owner: worth experimenting; (8) newer PaddleOCR - cheap try.
  Then a shipper-hints on/off benchmark (do they fix anything?). Full timing over all 139 photos ran 8 h on the
  PC (timed out, no partial result) but finishes in ~45 min here with no hanging photo: cause unknown; rerun
  once B saves partial results. 11/100 + 7/39 User Mode scans ran past the 60 s budget (up to 146 s, text
  reading): fix with the speed work. Confident-wrong: 9361289684070570705205 read 94%/97% wrong (two photos).
- After all current work: consult a fresh agent on the ToolBenchTest results, then give the owner
  the final link plus a plain-language summary (up to 9 sentences) of everything built.
- **To look into (owner, Dec 6):** is GitHub's training/testing faster than the PC for any job kind;
  would running different jobs on GitHub and the PC at the same time be faster; several boxes at once on
  the PC for small jobs (needs a box account/folder per slot and the same audit per box).
  **Owner (Dec 6): anything run on GitHub is eventually copied to the PC's results folder, stored as if
  it had run there** (same layout/history; e.g. the helper pulls GitHub run artifacts into results).
- **Very last item (owner, Dec 6):** the phone app's live scan-progress screen gets visuals in the style of
  the runner dashboard mockups: snippets of the image flashing by as they're processed (barcode, number line,
  digit crops with guesses, frames ticking off), in developer mode and User Mode. Display only: User Mode still stores nothing.
