#!/usr/bin/env bash
# Generates synthetic data, trains the three models on CPU, exports .tflite (+ .lrw for the JVM
# benchmark), then runs the with/without benchmark, which writes models/manifest.json and keeps
# only the models that measurably improve recovery.
#   training/train_all.sh [scale]   (scale 1.0 = full size; 0.1 for a quick smoke run)
# Model Training is the one teaching job (owner, Dec 6): TEACH picks the models to teach, only those
# whose data or method changed (comma list of digits, regions, restore; default digits). The others
# keep their committed files. TEACH_REGIONS_REAL=<folder of real region samples> also teaches the
# Layout Guess Model on the owner's real photos (was the separate train-regions-real job).
set -euo pipefail
# The PC runner window's stage strip (Dec 18): the job's steps and the one running now go to live/stages.txt.
# Only in the runner's box (LR_OUT set); display only: a failed write never stops the training.
_T=",${TEACH:-digits},"
STAGES="Review Guard|Practice Data"
case "$_T" in *,digits,*) [ "${DIGIT_RECIPE:-}" = fonts ] && STAGES="$STAGES|Font Practice Data"; STAGES="$STAGES|Digit Reader Training" ;; esac
case "$_T" in *,restore,*) STAGES="$STAGES|Smudge Cleaner Training" ;; *) [ "${TRAIN_RESTORE:-0}" = "1" ] && STAGES="$STAGES|Smudge Cleaner Training" ;; esac
case "$_T" in *,regions,*) STAGES="$STAGES|Layout Guess Model Training" ;; esac
STAGES="$STAGES|Benchmark"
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
else $GRADLE :mltools:datasets -Pout="$PWD/$DATA" -Pscale="$SCALE" -Pwhich=digits; fi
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
  # Decided by cross-validation on the real crops (digits-cv.yml): the winning recipe on ALL real
  # crops; the synthetic benchmark below only guards against breakage for it.
  # The photo-exam model (same recipe without the held-out packages: scores the photo exam honestly) trains beside
  # the shipped one (efficiency audit Dec 18: the two ran one after the other, each on a few of the PC's 30 threads;
  # they share nothing but the read-only data, and write different files). Its output is printed when it ends, it
  # draws no live view (one writer), and its failure fails the training. LR_TRAIN_SERIAL=1 = one after the other.
  EXAM_LOG="$(mktemp)"; EXAM_PID=""
  if [ "${LR_TRAIN_SERIAL:-0}" != "1" ]; then
    LR_OUT="" "$PY" training/cv_digits.py --data "$DATA" --final "$DIGIT_RECIPE" --epochs "${DIGIT_EPOCHS:-12}" --models-out "$OUT" --exclude-exam "${FONT_ARGS[@]}" > "$EXAM_LOG" 2>&1 &
    EXAM_PID=$!
  fi
  SHIP_RC=0
  "$PY" training/cv_digits.py --data "$DATA" --final "$DIGIT_RECIPE" --epochs "${DIGIT_EPOCHS:-12}" --models-out "$OUT" "${FONT_ARGS[@]}" || SHIP_RC=$?
  if [ -n "$EXAM_PID" ]; then
    EXAM_RC=0; wait "$EXAM_PID" || EXAM_RC=$?
    echo "--- Photo-Exam Digit Reader Model (trained beside the shipped one) ---"; cat "$EXAM_LOG"; rm -f "$EXAM_LOG"
    if [ "$EXAM_RC" != 0 ]; then echo "Photo-Exam Digit Reader Model training failed ($EXAM_RC)"; exit "$EXAM_RC"; fi
  fi
  if [ "$SHIP_RC" != 0 ]; then exit "$SHIP_RC"; fi
  if [ -z "$EXAM_PID" ]; then
    "$PY" training/cv_digits.py --data "$DATA" --final "$DIGIT_RECIPE" --epochs "${DIGIT_EPOCHS:-12}" --models-out "$OUT" --exclude-exam "${FONT_ARGS[@]}"
  fi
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
# Benchmark only the models taught this time; the others keep their committed result (~40 min saved).
ONLY=""; teach digits && ONLY="$ONLY,digit_classifier"; { teach restore || [ "${TRAIN_RESTORE:-0}" = "1" ]; } && ONLY="$ONLY,restore"; teach regions && ONLY="$ONLY,region_detector"
live_stage "Benchmark"
BENCH_ONLY="${ONLY#,}" $GRADLE :mltools:benchmark -Pcases="${CASES:-96}"
cat "$OUT/manifest.json"
