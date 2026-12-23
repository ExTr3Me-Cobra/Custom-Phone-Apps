# Digit Readers for the Made-Up Hard Label Exam's validity check

Not shipped, never packed into the app. Two earlier Digit Readers (the twin that never trained on the photo-exam
packages) whose standing on the REAL held-out Digit Crops is known (DigitTeamTest, Dec 23: damaged exam 582 /
photo-exam packages' Digit Crops 1,741):

| File | From | Damaged exam right / wrong at >= 90% / mean log p | Exam packages right / wrong at >= 90% / mean log p |
|---|---|---|---|
| (shipped, models/) | dc3420f7, Dec 20 | 571 / 3 / -0.058 | 1,740 / 0 / -0.003 |
| dec06.lrw | 5684808c, Dec 6 | 568 / 4 / -0.078 | 1,727 / 4 / -0.018 |
| dec22.lrw | d46622c4, Dec 22 (retrain not kept) | 576 / 2 / -0.041 | 1,740 / 0 / -0.002 |

The Made-Up Hard Label Exam is trusted for a retrain verdict only while it orders these the same way
(HardLabelExamDec06Test must not beat the shipped model; HardLabelExamDec22Test must not lose to it by more than noise).
