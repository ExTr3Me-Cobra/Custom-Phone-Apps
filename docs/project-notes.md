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
- **Label Corner Finder** (`image/LabelCorners.kt`, not wired in): next = wire as a gated extra frame behind a switch + Report Card.
- **Open owner questions:** none.
- **Plan order:** speed work (after a fresh export); perspective correction + layout tool; Barcode Repair Model vs Damaged Barcode
  Solver (not built: misses lack the truth in top 10); UPS Digit Reader only with many more stickers or if USPS reading drops. Later:
  kiosk. DROPPED (don't propose): whole-line digit model, "digit with neighbours" model.
- **Dec 15 autopilot:** speed work, same output (TextReadProfileTest.digest a78b8110fec92f97, 623 lines): contrast boost 3x,
  downscale 1.6x, line pre/post 26-33 -> 19 ms/page, flat line-reader output; scan log "text model times" (APK 486). PC Report
  Card (3c113a1, --fresh-allon): all-on 102/128, rank 0.956, 7.7 s/scan; all switches kept (verdicts in CLAUDE.md). Digit Reader
  Dec 14 vs Dec 12 (exam models, container rerun of old): tie on right; only change 653140 rank (4,2) -> (5,12); damaged exam 138/138
  both shipped models. Timing drift: late card jobs ~5% faster regardless of switch, so <= 6% speed verdicts are not trusted.
