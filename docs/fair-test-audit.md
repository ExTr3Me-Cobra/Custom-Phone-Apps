# Fair-Test Audit (owner, Dec 23)

Question per test: did the tool / model under test get a fair test? Kinds of fault: (a) impossible inputs counted against it, (b) inputs solved
by another path so the test cannot see the tool, (c) test material leaking into training / tuning, (d) a metric that is not the tool's own job,
(e) too few cases for the tool's code path to fire. First pass: a helper agent read every test source; Claude checked finding 1 directly.
Status: FIXED / OPEN (what is needed).

| # | Finding | Kind | Status |
|---|---|---|---|
| 1 | Final-exam packages were inside everyday scores: `ExamSplit.isExam` is true for them and only `keep()` left them out. DigitTeamTest (the retrain verdict: 242 of 1,741 "photo-exam" Digit Crops, 10 packages), DigitLooksTest, the Layout Tool's "exam packages (unseen)" line (= the Digit Locator gate), the Sureness data's "exam" rows, and the whole UPS Report Card (no filter) | c | FIXED Dec 23: `ExamSplit.isEveryday`; Layout Tool leaves them out of both lines; Sureness rows marked `final` and fit_sureness.py drops them; UPS card skips them. Only totals were ever seen, no final-exam scan was debugged. New everyday baseline of the shipped Digit Reader: damaged exam 571 of 582 (3 wrong at >= 90%, -0.058), photo-exam Digit Crops 1,498 of 1,499 (0, -0.0037) |
| 2 | The Report Card does not say on how many scans a switch fired or changed anything: a tie cannot be told from "never ran". The card holds no plain UPS label, no sticker-only photo, no upside-down photo, so OffUpsOnlyLabel, OffStickerFirst, OffStickerHandOver, OffUpsideDown, OffBarcodeDispute can only show harm (their own-job checks carry the verdict) | b, e | HALF FIXED Dec 23: report_card.py prints on how many scans the switch changed anything (0 = NOT TESTED BY THIS CARD). OPEN: a log-marker fire count per switch in ReportCard.run; card photos for UPS-only / upside-down / sticker cases |
| 3 | Digit Locator gate: the Layout Tool's learn-mode / reader truth is made with the locator under test; the gate does not check the digit count; "no layout" labels drop out of the totals | d | FIXED Dec 23 (before the first Digit Locator training): learn-mode true boxes always from the shipped locator; `TRUTH_FROM=<before run>` freezes every photo's true boxes (truth_boxes.txt) for the run with the new model (train_all.sh does it); the gate fails on a different label or digit count. Still so: "reader" truth on damaged labels comes from the shipped locator's own good boxes (hand truth replaces it where it exists) |
| 4 | Retrain verdict: mean log-probability is clipped at 1e-6, so one Digit Crop can move it by more than the whole gap between two models; 582 damaged digits are 25 labels but count as independent | d | FIXED Dec 23: DigitTeamTest also prints the mean clipped at 0.001 and "labels with a wrong digit N of M" (shipped: 4 of 25 damaged labels, 1 of 107 photo-exam labels); a verdict needs the label count to agree with the digit count |
| 5 | `tools/unrecoverable.list` is matched by csv name and almost never applies (0069 counted in full against five retrains) | a | FIXED Dec 23: `--judging DigitReader` (report_card.py / report_card_run.py) applies the list's lines for the named tools whatever the csv is called; use it on every retrain card. The five lost retrains were NOT re-judged (their verdicts stand until the owner answers the knife-edge question) |
| 6 | A card unit is photo x seed; frame 0 is the same for both seeds, so the seed-to-seed difference is about 0 and one knife-edge package decides. The Dec 23 "seeds disagree = seed luck" rule is not in report_card.py | d | OPEN: verdict per package; the three-member rule in the script |
| 7 | "USPS behind UPS stop" scans count in keep-or-drop although the app never shows that state | d | OPEN: report them apart (owner's rule decides whether they count) |
| 8 | Made-Up Hard Label Exam: 93 of 201 copies end on a barcode read; hard_exam_compare.py does not set them apart, so a Digit Reader comparison is diluted | b | FIXED Dec 23: hard_exam_compare.py prints the copies read from the printed digits in both runs apart (right, fixed, broke) |
| 9 | tools/cropper_cases.py leaves out only final-exam packages: 5 cases on 3 exam packages and 61 on 10 damaged-exam labels are tuned on; a missing cut leaves the cut-side score's denominator | c, d | FIXED Dec 23: cropper_cases.py prints training-package cases (tune on these) apart from exam-package + damaged-exam cases (unseen check), and the count of cases without a cut. Past tuning (Ruled Line Blank, Box-Led Top And Bottom) looked at single exam-label cases: those two tools' own-job results are partly on seen labels; their cards (unseen scans) were ties |
| 10 | UPS card: no fire counts except UPS Barcode Repair; the Repair is measured mostly on whole bars; the hidden barcode's shipper number is still handed on (RecoveryPipeline) | b | OPEN: check by run whether the shipper number reaches the UPS reading; a damaged-bars set for the Repair |
| 11 | StickerMergeTest / StickerCutTest are tuned and judged on the same samples (no hold-out); the merge's app path fired 0 times | c, e | OPEN: next export's stickers are the unseen check |

No fault seen: Speed test, training/digit_looks.py, the cv_digits.py gate, Scan Order Lab, OneScanTest, the Sureness test's handling of full decodes.
Old flawed result vs new, per fix, is added here as each OPEN item is closed and rerun.

Dec 23 night: finding 6 (in part) and 7: report_card.py says packages and "behind a UPS stop" beside fixed / broke and takes `--members`
(seed-luck rule). New finding 12 (FIXED): card times of two job batches differ by the PC's own speed (same code 5.0 and 5.4 s; a
candidate batch +17% on scans that never run the changed tool): the card prints a PC speed check and judges time with it taken out.
Old flawed reading: shared Digit Reader "+15% time -> CHANGE LOSES (rule 4)"; new: -3% -> no difference.

Dec 24, finding 13 (FIXED in the trainer, rerun owed): recipe ups held UPS Character Crops out by the 1Z alone, so UPS digits of
photo-exam packages (196) and damaged-exam labels (49) trained the shared Digit Reader that was then judged on those packages.
Now held out by package (training/ups_crops/packages.csv, exam_split.ups_held). Old flawed result: damaged exam 576 of 582, card
198 of 198. New: after the clean retrain.
Finding 13, new result (clean split, PC job 20261224-002832-114af7): damaged exam 574 of 582, 0 wrong at >= 90%; card 198 of 198.
