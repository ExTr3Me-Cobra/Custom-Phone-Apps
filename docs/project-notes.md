# Project notes (details moved out of CLAUDE.md, Dec 6 2026)

CLAUDE.md is read at the start of every session step, so it keeps only rules, the SOP and the current
state. The full details below were moved here word for word; read the part you need when working on it.

## Known state / pending as of Dec 6 2026 (full text)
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
