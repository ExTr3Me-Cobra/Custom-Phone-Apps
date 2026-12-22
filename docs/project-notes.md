# Project notes (details moved out of CLAUDE.md, Dec 6 2026)

CLAUDE.md is read at the start of every session step, so it keeps only rules, the SOP and the current
state. The full details below were moved here word for word; read the part you need when working on it.

## Known state / pending as of Dec 6 2026 (full text) - HISTORY ONLY (audit S6): pending items here are superseded; current state is CLAUDE.md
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

## Known state archive (moved from CLAUDE.md, Dec 7)

### Snapshot moved from CLAUDE.md, Dec 14 (full detail)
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

### Snapshot moved from CLAUDE.md, Dec 11 (full detail)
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
- Dec 11: 0139 partial reads done: OcrInterpreter.partialReads maps chunked number-line reads into the proven
  number (6-digit runs occurring once, single agreed offset, only digits that match); learnIntact fills missing
  Digit Crop positions from them and uses them for the digit grid when no full read exists. Learn mode only.
  Retest on photos where it matters (no UPS stop, number line not fully read) before judging it again.
  Dec 11 corner set (labelrescue-photos photos/direct/20261211, 5 angles, Rodan+Fields 9200190204831037791929): FlattenTest
  finds no strip on 3 of 5 (close-ups: barcode box = whole photo height) and reads nothing on the other 2. User Mode: all 5
  right (1-4 by the Data Matrix at 16-24 s; 5 by Code 128 at 33 s, 98% before that), so they don't exercise the number line. Next if kept: map strip boxes back exactly (per column) so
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
  (Done Dec 7: merged into CLAUDE.md "SOP: PC runner".)
- **To look into (owner):** GitHub vs PC speed per job kind; GitHub and PC in parallel; several boxes at
  once for small jobs; **anything run on GitHub is copied to the PC's results folder as if run there.**
- App features shipped (details in project-notes): in-app USPS/UPS lookup with auto mode; label printing
  (built-in JD-268BT profile); learned barcode positions; learn-mode limits by LayoutFamily; user roles
  built but DORMANT (ROLES_ENABLED = false). USPS API: no (owner, its terms).
- Later: fresh-agent consult on ToolBench results + a 9-sentence summary for the owner; tell the owner
  when it's a good point for the kiosk work (`docs/kiosk-plan.md`).
- **Very last (owner):** phone scan-progress screen gets live visuals like the dashboard mockups (image
  snippets, crops with guesses, frames ticking off) in developer and User Mode; display only.

## Known state snapshot (CLAUDE.md, Dec 14 13:30 ET, before the lean rewrite)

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
- **Label Corner Finder** (`image/LabelCorners.kt`): extra frame behind LR_WARP_FRAME=1, Report Card TIE Dec 13 and Dec 14 -> off.
- **Open owner questions:** none.
- **Plan order:** speed work (after a fresh export); perspective correction + layout tool; Barcode Repair Model vs Damaged Barcode
  Solver (not built: misses lack the truth in top 10); UPS Digit Reader only with many more stickers or if USPS reading drops. Later:
  kiosk. DROPPED (don't propose): whole-line digit model, "digit with neighbours" model.
- **Dec 15 autopilot:** speed work, same output (TextReadProfileTest.digest a78b8110fec92f97, 623 lines): contrast boost 3x,
  downscale 1.6x, line pre/post 26-33 -> 19 ms/page, flat line-reader output; scan log "text model times" (APK 486). PC Report
  Card (3c113a1, --fresh-allon): all-on 102/128, rank 0.956, 7.7 s/scan; all switches kept (verdicts in CLAUDE.md). Digit Reader
  Dec 14 vs Dec 12 (exam models, container rerun of old): tie on right; only change 653140 rank (4,2) -> (5,12); damaged exam 138/138
  both shipped models. Timing drift: late card jobs ~5% faster regardless of switch, so <= 6% speed verdicts are not trusted.

## Known state snapshot (CLAUDE.md, Dec 19 afternoon, word for word, before the trim; HISTORY: current state is CLAUDE.md)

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

## Known state snapshot (CLAUDE.md, Dec 22 afternoon, word for word, before the trim; HISTORY: current state is CLAUDE.md)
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
