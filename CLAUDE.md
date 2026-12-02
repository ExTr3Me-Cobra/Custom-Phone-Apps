# Label Rescue: instructions for Claude

Read this first in every session. It is how the owner and Claude have worked so far; keep doing it
this way unless the owner says otherwise. (Last major update: Dec 2026.)

## What this is
An offline Android app that recovers USPS tracking numbers from damaged labels (the owner is a mail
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

## Processing an owner export (zip "LabelRescue-training-…")
Unzip into its own scratchpad folder, then archive it whole in the private repo as
`labelrescue-photos/exports/<YYYYMMDD-HHMM>/` (without `report_photos/`, which go to `photos/`, and
without `diagnostic_log.txt`). The owner keeps sending exports here; what happens to them is up to
Claude. Contents: `training_crops/` (+ `labels.csv`),
`report_photos/`, `scan_crops/`, `barcode_examples/`, `confirmed_numbers.csv`,
`training_report.txt` (per scan: real number, how it was found), `diagnostic_log.txt` (last scan).
1. **Digit crops**: make a sheet per label (rows in digit order, truth digit under each) and look at
   it. Reject crops showing a neighbour digit, two digits, barcode slices, smears, ruled lines from
   old app versions, or duplicates of packages already in `training/real_crops`. Add the rest to
   `training/real_crops/` + rows in `labels.csv` (`file,digit,trusted=1,agreed_by,tracking`).
   Re-cut bad ones from the full photo with `CropsFromPhotoTest` (PHOTOS="path|truth" list, OUT).
2. **Photos**: copy `report_photos/` into the private photos repo (`photos/<export>/` + `photos.list`) and the
   full-resolution DataMatrix crops from `scan_crops/` (kind datamatrix_*, truth from scan_crops.csv) into
   its `datamatrix/` as `<truth>_<n>.png` (test DataMatrix reading on these, scored per label: a label
   has 2-3 codes and only one holds the number). Then look at every new package by eye; append notes to `training/postage_eye_notes.txt`
   (banner text after "USPS TRACKING #", postage box, vendor, design) and update counts in
   `PostageCues.kt` (BASE and each cue). Retail labels -> 95, Amazon -> 93, eVS non-Amazon -> 92, etc.
3. **Shipper number starts**: run `python3 -I training/shipper_prefixes.py <export>/confirmed_numbers.csv`;
   for each repeated start, check by eye on the photos which shipper/sign it belongs to, and update
   the counts in `PostageCues.PREFIXES` (start -> packages). New shippers get a new cue + entry.
4. **Bug report** text: read crash reasons (Tombstone decoder output), scan timeline, fix causes.
5. Retrain (`[train models]`) when roughly 100-150 or more new checked crops have accumulated, unless
   the owner says hold.

## Tests
- `./gradlew :core:test` (fast, must pass before pushing core changes).
- 20-label phone-like test: `./gradlew :mltools:test --rerun --tests '*PhoneLikeTest*'`, result last line of
  `mltools/build/phone-like-rules.txt` (currently 18/20, geometric mean 70%). Real damaged crops in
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
- The damaged exam (training/real_damaged_test, 83 clean digits, 4 labels) is reported, not decisive;
  grow it from exports.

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
- Region detector was turned off by the last benchmark (run 125) after the benchmark got harder
  creases; re-evaluate on real labels.
- Realistic crease augmentation is in `mltools/.../Datasets.kt` (Damage.crease); the first retrain
  with it was rejected (real damaged digits 93.5% vs 94.6%); retry with more data.
- PC test runner (`tools/pc-runner/`): security design final (DESIGN.md, five red-team rounds);
  build in progress. Windows Remote Control can't serve folders to cloud sessions (known bug,
  anthropics/claude-code#108825); the owner doesn't want to copy photos to the PC by hand.
- After all current work: consult a fresh agent on the ToolBenchTest results, then give the owner
  the final link plus a plain-language summary (up to 9 sentences) of everything built.
