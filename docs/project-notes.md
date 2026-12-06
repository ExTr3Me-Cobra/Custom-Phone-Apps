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
