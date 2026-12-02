#!/bin/sh
# Runs the job unpacked by receive.sh, inside bubblewrap (see sandbox.sh). Writes
# /home/builder/out/result.txt. Build output goes nowhere (it could carry anything).
set -u
J=/home/builder/job; O=/home/builder/out
rm -rf "$O"; mkdir -p "$O/bench"
mkdir -p "$J/src" && tar -x -C "$J/src" -f "$J/src.tar" --no-same-owner --no-same-permissions
mkdir -p "$J/src/build" && ln -sfn /opt/lr/ppocr "$J/src/build/ppocr"
# Photo list: the bundle's "NNNN|truth" lines turned into paths inside the box.
sed "s#^\\([0-9]\\{4\\}\\)|#$J/photos/\\1.jpg|#" "$J/photos.list" > "$J/photos.paths" 2>/dev/null || :
# job.env holds only KEY=value lines the helper wrote from its lookup tables.
set -a; . "$J/job.env"; set +a
export GRADLE_USER_HOME="$J/gradle-home" GRADLE_RO_DEP_CACHE=/opt/lr/gradle-ro-cache
export BENCH_PHOTOS="$J/photos.paths" BENCH_OUT="$O/bench" JAVA_HOME=/opt/lr/jdk
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS GRADLE_OPTS
cd "$J/src"
start=$(date +%s)
/opt/lr/gradle/bin/gradle --offline --no-daemon -q -Dkotlin.compiler.execution.strategy=in-process \
  $LR_GRADLE_TASK $LR_GRADLE_ARGS >/dev/null 2>&1
code=$?
{
  echo "EXIT $code"
  echo "SECONDS $(( $(date +%s) - start ))"
  for f in "$O"/bench/*.txt; do [ -f "$f" ] || continue; echo "=== $(basename "$f" .txt)"; head -c 60000 "$f"; done
} > "$O/result.txt"
