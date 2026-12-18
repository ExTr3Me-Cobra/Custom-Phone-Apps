#!/bin/sh
# Box stall watch test (Dec 18): a job that only sleeps must end as STALLED with exit 125, and a hung Python
# must leave its stacks in the result.   tools/pc-runner/ci/box-stall-test.sh   (about 3 minutes)
# Runs the commit's own tools/pc-runner/box/run-job.sh, unchanged except for its two fixed folders
# (/home/builder, /opt/lr -> a scratch folder), with a made-up "gradle" that writes one progress file, sets the
# stage's stall limit to its shortest (120 s), starts a sleeping Python and then sleeps. In its own process
# namespace: run-job.sh ends every java / python it can see when a job is over.
set -u
cd "$(dirname "$0")/../../.." || exit 1
if [ -z "${LR_STALL_INNER:-}" ]; then
  T=$(mktemp -d) || exit 1
  B="$T/home/builder"; L="$T/opt/lr"
  mkdir -p "$B/job/src/training" "$B/private" "$B/out" "$L/gradle/bin" "$L/py/bin" "$L/jdk" "$L/ppocr"
  cp training/freeze.py "$B/job/src/training/"
  sed "s#/home/builder#$B#g; s#/opt/lr#$L#g" tools/pc-runner/box/run-job.sh > "$T/run-job.sh"
  printf 'LR_KIND=core-test\nLR_HOURS=1\n' > "$B/job/job.env"
  cat > "$L/gradle/bin/gradle" <<'G'
#!/bin/sh
mkdir -p "$LR_OUT/live"; echo 120 > "$LR_OUT/live/stall.txt"; echo started > "$LR_OUT/live/tests.txt"
python3 -c "import sys, time; sys.path.insert(0, 'training'); import freeze; time.sleep(100000)" &
sleep 100000
G
  chmod +x "$L/gradle/bin/gradle"
  chmod -R a+rwX "$T"
  SUDO=""; [ "$(id -u)" = 0 ] || SUDO="sudo"
  start=$(date +%s)
  $SUDO env LR_STALL_INNER=1 LR_RUNJOB_REPO=1 unshare -pf --mount-proc timeout 600 /bin/sh "$T/run-job.sh"
  took=$(( $(date +%s) - start ))
  R="$B/out/result.txt"; bad=0
  check() { if grep -q "$2" "$R" 2>/dev/null; then echo "ok   $1"; else echo "FAIL $1"; bad=1; fi; }
  check "exit code 125" '^EXIT 125$'
  check "result says STALLED" '^STALLED: nothing new for 2 min'
  check "stall record in the result" '^=== stall-diag'
  check "python stacks in the result" '^  File "<string>", line 1 in <module>'
  [ "$took" -le 330 ] && echo "ok   ended in $took s" || { echo "FAIL took $took s"; bad=1; }
  [ "$bad" = 0 ] || { echo "--- result.txt"; head -n 60 "$R" 2>/dev/null; }
  $SUDO rm -rf "$T"
  exit $bad
fi
