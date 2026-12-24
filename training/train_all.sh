#!/usr/bin/env bash
# Generates synthetic data, trains the three models on CPU, exports .tflite (+ .lrw for the JVM
# benchmark), then runs the with/without benchmark, which writes models/manifest.json and keeps
# only the models that measurably improve recovery.
#   training/train_all.sh [scale]   (scale 1.0 = full size; 0.1 for a quick smoke run)
# Model Training is the one teaching job (owner, Dec 6): TEACH picks the models to teach, only those
# whose data or method changed (comma list of digits, regions, restore; default digits). The others
# keep their committed files. TEACH_REGIONS_REAL=<folder of real region samples> also teaches the
# Layout Guess Model on the owner's real photos (was the separate train-regions-real job).
# TEACH locator (Dec 22) = the Digit Locator: made-up strips + real strips from the owner's photos (LOCATOR_PHOTOS = a photos list;
# Layout Tool true boxes, hand truth included, training packages only), then the Layout Tool's score with the shipped model
# against the new one (training/locator_gate.py: exam packages no worse, or no model is returned).
set -euo pipefail
# The PC runner window's stage strip (Dec 18): the job's steps and the one running now go to live/stages.txt.
# Only in the runner's box (LR_OUT set); display only: a failed write never stops the training.
_T=",${TEACH:-digits},"
STAGES="Review Guard|Practice Data"
case "$_T" in *,digits,*) [ "${DIGIT_RECIPE:-}" = fonts ] && STAGES="$STAGES|Font Practice Data"; STAGES="$STAGES|Digit Reader Training" ;; esac
case "$_T" in *,restore,*) STAGES="$STAGES|Smudge Cleaner Training" ;; *) [ "${TRAIN_RESTORE:-0}" = "1" ] && STAGES="$STAGES|Smudge Cleaner Training" ;; esac
case "$_T" in *,regions,*) STAGES="$STAGES|Layout Guess Model Training" ;; esac
# One stage per seed (the runner window shows which of the three trainings / checks is running; a Baby run has one seed).
case "$_T" in *,locator,*) STAGES="$STAGES|Digit Locator Practice Data|Digit Locator True Boxes|Digit Locator Training 1"; _LC="|Digit Locator Check"
  awk -v s="${1:-1.0}" 'BEGIN { exit !(s + 0 >= 0.5) }' && STAGES="$STAGES|Digit Locator Training 2|Digit Locator Training 3"; STAGES="$STAGES$_LC" ;; esac
case "$_T" in *,digits,*|*,regions,*|*,restore,*) STAGES="$STAGES|Benchmark" ;; esac
live_stage() {
  [ -n "${LR_OUT:-}" ] || return 0
  local i=1 n; local -a s; IFS='|' read -ra s <<<"$STAGES"
  for n in "${s[@]}"; do [ "$n" = "$1" ] && break; i=$((i + 1)); done
  { mkdir -p "$LR_OUT/live" && printf 'stages=%s\nnow=%s\n' "$STAGES" "$i" >"$LR_OUT/live/.stages.txt" &&
    mv -f "$LR_OUT/live/.stages.txt" "$LR_OUT/live/stages.txt"; } 2>/dev/null || true
}
live_stage "Review Guard"
# Hard check (owner, Dec 17): only owner-approved crops may train. Never remove; ask the owner.
"${PYTHON:-python3}" "$(dirname "$0")/review_guard.py"
cd "$(dirname "$0")/.."
SCALE="${1:-1.0}"
DATA="${DATA_DIR:-build/datasets}"
OUT="models"
PY="${PYTHON:-python3}"
GRADLE="${GRADLE:-./gradlew --no-daemon}"   # the PC runner passes its offline gradle
TEACH=",${TEACH:-digits},"
teach() { case "$TEACH" in *",$1,"*) return 0 ;; *) return 1 ;; esac; }
live_stage "Practice Data"
if teach regions || teach restore; then $GRADLE :mltools:datasets -Pout="$PWD/$DATA" -Pscale="$SCALE"
elif teach digits; then $GRADLE :mltools:datasets -Pout="$PWD/$DATA" -Pscale="$SCALE" -Pwhich=digits; fi
EP_SCALE=$("$PY" -c "print(1 if float('$SCALE') >= 0.5 else 0)")
EPOCHS_ARGS=()
if [ "$EP_SCALE" = "0" ]; then EPOCHS_ARGS=(--epochs 3); fi
# Real crops from the app, re-cut and verified (./gradlew :mltools:curateCrops; training/real_crops).
EXTRA_ARGS=()
if [ -f training/real_crops/labels.csv ]; then EXTRA_ARGS=(--extra training/real_crops); fi
# Real damaged digits (test only): a new digit model must read at least as many as the current one.
if [ -f training/real_damaged_test/labels.csv ]; then EXTRA_ARGS+=(--damaged-test training/real_damaged_test); fi
if ! teach digits; then
  echo "Digit Reader Model: not taught this time (TEACH=${TEACH//,/ })"
elif [ -n "${DIGIT_RECIPE:-}" ]; then
  FONT_ARGS=()
  if [ "$DIGIT_RECIPE" = fonts ]; then
    live_stage "Font Practice Data"
    SYNTH_FONTS="Liberation Sans,FreeSans,DejaVu Sans,Nimbus Sans,Arial,Helvetica" $GRADLE :mltools:datasets -Pout="$PWD/${DATA}_fonts" -Pscale="$SCALE" -Pwhich=digits
    FONT_ARGS=(--data-fonts "${DATA}_fonts")
  fi
  live_stage "Digit Reader Training"
  # Decided by cross-validation on the real crops (digits-cv.yml): the winning recipe on the real crops of the
  # training packages; the synthetic benchmark below only guards against breakage for it.
  # One model (owner, Dec 19): it never trains on the held-out photo-exam packages, and it is the one the photo tests
  # score (cv_digits.py writes it as digit_classifier.tflite / .lrw and, the same bytes, digit_classifier_exam.lrw).
  # Before: the shipped model trained on those packages and a twin without them was tested.
  "$PY" training/cv_digits.py --data "$DATA" --final "$DIGIT_RECIPE" --epochs "${DIGIT_EPOCHS:-12}" --models-out "$OUT" "${FONT_ARGS[@]}"
  export REAL_GATED=digit_classifier
else
  live_stage "Digit Reader Training"
  "$PY" training/train_digits.py --data "$DATA" --out "$OUT" "${EPOCHS_ARGS[@]}" "${EXTRA_ARGS[@]}"
fi
# Restore is frozen (never passed; its training damage isn't what defeats the reader). TRAIN_RESTORE=1 to train it.
if [ "${TRAIN_RESTORE:-0}" = "1" ] || teach restore; then live_stage "Smudge Cleaner Training"; "$PY" training/train_restore.py --data "$DATA" --out "$OUT" "${EPOCHS_ARGS[@]}"; fi
REAL_ARGS=()
if [ -n "${TEACH_REGIONS_REAL:-}" ]; then REAL_ARGS=(--real "$TEACH_REGIONS_REAL"); fi
if teach regions; then live_stage "Layout Guess Model Training"; "$PY" training/train_regions.py --data "$DATA" --out "$OUT" "${EPOCHS_ARGS[@]}" "${REAL_ARGS[@]}"; fi
# Digit Locator (TEACH locator, Dec 22). A Baby run (scale under 0.5) takes 24 photos and 1 epoch and only reports its gate.
if teach locator; then
  # In the runner's box the photos list lies beside the source folder (run-job.sh writes it when the runner sent photos).
  LOCATOR_PHOTOS="${LOCATOR_PHOTOS:-$PWD/../photos.rel}"
  if [ ! -f "$LOCATOR_PHOTOS" ]; then echo "Digit Locator: no photos list (LOCATOR_PHOTOS); the runner sends it from the update of Dec 22"; exit 1; fi
  LOC="$PWD/build/locator"; rm -rf "$LOC"; mkdir -p "$LOC"
  LMAX=999999; LEP=12; if [ "$EP_SCALE" = "0" ]; then LMAX=24; LEP=1; fi
  live_stage "Digit Locator Practice Data"
  $GRADLE :mltools:datasets -Pout="$PWD/$DATA" -Pscale="$SCALE" -Pwhich=locator
  live_stage "Digit Locator True Boxes"
  MAXN="$LMAX" PHOTOS="$LOCATOR_PHOTOS" OUT="$LOC/before" $GRADLE :mltools:test --rerun --tests '*.LayoutToolTest'
  rm -f "$DATA"/locator_real*.lrd
  $GRADLE :mltools:locatorReal -Pcache="$LOC/before/cache" -Pout="$PWD/$DATA/locator_real_1.lrd"
  # Three seeds (Dec 24: two runs of the same code and data differed by 14 exam digits, more than the hand boxes add).
  # Each seed's model is scored by the Layout Tool on the true boxes frozen in the "before" run (fair-test audit, Dec 23);
  # the best by the TRAINING packages is the candidate, and only that one meets the gate on the exam packages.
  LSEEDS="1 2 3"; if [ "$EP_SCALE" = "0" ]; then LSEEDS="1"; fi
  LSHEETS=""
  for LS in $LSEEDS; do
    live_stage "Digit Locator Training $LS"
    "$PY" training/train_locator.py "$DATA" "$LOC/model$LS" "$LEP" "$LS"
    LSHEETS="$LSHEETS $LOC/after$LS/layout.txt"
  done
  # The seeds' Layout Tool passes side by side, one JVM each (Dec 24: one after the other they took most of the job's 2 h 45 min).
  live_stage "Digit Locator Check"
  LT_SEEDS="$LSEEDS" LT_SEED_OUT="$LOC/after" LT_SEED_MODEL="$LOC/model" TRUTH_FROM="$LOC/before" MAXN="$LMAX" PHOTOS="$LOCATOR_PHOTOS" \
    $GRADLE :mltools:test -PtestForks=3 --rerun --tests '*.LayoutToolSeed*Test'
  for LS in $LSEEDS; do [ -f "$LOC/after$LS/layout.txt" ] || { echo "Digit Locator: seed $LS has no score sheet"; exit 1; }; done
  LBEST=$("$PY" training/locator_gate.py --pick $LSHEETS 2> "$LOC/seeds.txt"); cat "$LOC/seeds.txt"; echo "Digit Locator: seed $LBEST is the candidate"
  # Proof that the seeds are different models (Dec 24: three seeds scored the same and only the candidate came back).
  for LS in $LSEEDS; do echo "Digit Locator seed $LS model sha256 $(sha256sum "$LOC/model$LS/digit_locator.lrw" | cut -c1-16)" >> "$LOC/seeds.txt"
    if [ -n "${LR_OUT:-}" ] && [ -d "$LR_OUT/files" ]; then cp "$LOC/after$LS/layout.txt" "$LR_OUT/files/locator_seed${LS}_layout.testvec.json" 2>/dev/null || true; fi; done
  rm -rf "$LOC/model" "$LOC/after"; cp -r "$LOC/model$LBEST" "$LOC/model"; cp -r "$LOC/after$LBEST" "$LOC/after"
  # Both score sheets always come back, and a model that failed the gate under a name nothing loads (Dec 23: the first full
  # run failed its gate and left nothing to find out why).
  # Names the installed runner lets through (lower case, .lrw / .testvec.json); the two sheets are plain text.
  if [ -n "${LR_OUT:-}" ] && [ -d "$LR_OUT/files" ]; then
    cp "$LOC/before/layout.txt" "$LR_OUT/files/locator_before_layout.testvec.json" 2>/dev/null || true
    cp "$LOC/after/layout.txt" "$LR_OUT/files/locator_after_layout.testvec.json" 2>/dev/null || true
    cp "$LOC/model/digit_locator.lrw" "$LR_OUT/files/digit_locator_candidate_not_gated.lrw" 2>/dev/null || true
  fi
  LGATE=0; "$PY" training/locator_gate.py "$LOC/before/layout.txt" "$LOC/after/layout.txt" "${LR_OUT:-$LOC}/locator-score.txt" || LGATE=1
  { cat "$LOC/seeds.txt"; echo "candidate: seed $LBEST of $LSEEDS"; } >> "${LR_OUT:-$LOC}/locator-score.txt"
  if [ "$LGATE" = 0 ]; then
    cp "$LOC/model/digit_locator.lrw" "$LOC/model/digit_locator.tflite" "$OUT/"
  elif [ "$EP_SCALE" = "0" ]; then echo "Digit Locator: Baby run, gate only reported"
  else echo "Digit Locator: gate failed, no model returned"; exit 1; fi
fi
# Benchmark only the models taught this time; the others keep their committed result (~40 min saved).
ONLY=""; teach digits && ONLY="$ONLY,digit_classifier"; { teach restore || [ "${TRAIN_RESTORE:-0}" = "1" ]; } && ONLY="$ONLY,restore"; teach regions && ONLY="$ONLY,region_detector"
if [ -n "$ONLY" ]; then live_stage "Benchmark"; BENCH_ONLY="${ONLY#,}" $GRADLE :mltools:benchmark -Pcases="${CASES:-96}"; fi
"$PY" training/model_split_check.py "$OUT"
cat "$OUT/manifest.json"
