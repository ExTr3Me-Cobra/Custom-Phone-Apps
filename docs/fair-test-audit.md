# Fair-Test Audit (owner, Dec 23)

Question per test: did the tool / model under test get a fair test? Kinds of fault: (a) impossible inputs counted against it, (b) inputs solved
by another path so the test cannot see the tool, (c) test material leaking into training / tuning, (d) a metric that is not the tool's own job,
(e) too few cases for the tool's code path to fire. First pass: a helper agent read every test source; Claude checked finding 1 directly.
Status: FIXED / OPEN (what is needed).

| # | Finding | Kind | Status |
|---|---|---|---|
| 1 | Final-exam packages were inside everyday scores: `ExamSplit.isExam` is true for them and only `keep()` left them out. DigitTeamTest (the retrain verdict: 242 of 1,741 "photo-exam" Digit Crops, 10 packages), DigitLooksTest, the Layout Tool's "exam packages (unseen)" line (= the Digit Locator gate), the Sureness data's "exam" rows, and the whole UPS Report Card (no filter) | c | FIXED Dec 23: `ExamSplit.isEveryday`; Layout Tool leaves them out of both lines; Sureness rows marked `final` and fit_sureness.py drops them; UPS card skips them. Only totals were ever seen, no final-exam scan was debugged. New everyday baseline of the shipped Digit Reader: damaged exam 571 of 582 (3 wrong at >= 90%, -0.058), photo-exam Digit Crops 1,498 of 1,499 (0, -0.0037) |
| 2 | The Report Card does not say on how many scans a switch fired or changed anything: a tie cannot be told from "never ran". The card holds no plain UPS label, no sticker-only photo, no upside-down photo, so OffUpsOnlyLabel, OffStickerFirst, OffStickerHandOver, OffUpsideDown, OffBarcodeDispute can only show harm (their own-job checks carry the verdict) | b, e | HALF FIXED Dec 23: report_card.py prints on how many scans the switch changed anything (0 = NOT TESTED BY THIS CARD). OPEN: a log-marker fire count per switch in ReportCard.run; card photos for UPS-only / upside-down / sticker cases |
| 3 | Digit Locator gate: the Layout Tool's learn-mode / reader truth is made with the locator under test; the gate does not check the digit count; "no layout" labels drop out of the totals | d | OPEN: before the first Digit Locator training (truth frozen from the shipped locator + hand truth; equal label and digit counts required) |
| 4 | Retrain verdict: mean log-probability is clipped at 1e-6, so one Digit Crop can move it by more than the whole gap between two models; 582 damaged digits are 25 labels but count as independent | d | OPEN: clip at 1e-3 and report per-label; spread over labels, not digits |
| 5 | `tools/unrecoverable.list` is matched by csv name and almost never applies (0069 counted in full against five retrains) | a | OPEN: match by card id + seed whatever the test |
| 6 | A card unit is photo x seed; frame 0 is the same for both seeds, so the seed-to-seed difference is about 0 and one knife-edge package decides. The Dec 23 "seeds disagree = seed luck" rule is not in report_card.py | d | OPEN: verdict per package; the three-member rule in the script |
| 7 | "USPS behind UPS stop" scans count in keep-or-drop although the app never shows that state | d | OPEN: report them apart (owner's rule decides whether they count) |
| 8 | Made-Up Hard Label Exam: 93 of 201 copies end on a barcode read; hard_exam_compare.py does not set them apart, so a Digit Reader comparison is diluted | b | FIXED Dec 23: hard_exam_compare.py prints the copies read from the printed digits in both runs apart (right, fixed, broke) |
| 9 | tools/cropper_cases.py leaves out only final-exam packages: 5 cases on 3 exam packages and 61 on 10 damaged-exam labels are tuned on; a missing cut leaves the cut-side score's denominator | c, d | OPEN: exam-package cases reported apart and not used for tuning; fixed denominator |
| 10 | UPS card: no fire counts except UPS Barcode Repair; the Repair is measured mostly on whole bars; the hidden barcode's shipper number is still handed on (RecoveryPipeline) | b | OPEN: check by run whether the shipper number reaches the UPS reading; a damaged-bars set for the Repair |
| 11 | StickerMergeTest / StickerCutTest are tuned and judged on the same samples (no hold-out); the merge's app path fired 0 times | c, e | OPEN: next export's stickers are the unseen check |

No fault seen: Speed test, training/digit_looks.py, the cv_digits.py gate, Scan Order Lab, OneScanTest, the Sureness test's handling of full decodes.
Old flawed result vs new, per fix, is added here as each OPEN item is closed and rerun.
