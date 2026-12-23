#!/bin/sh
# Runs the job unpacked by receive.sh, inside bubblewrap (see sandbox.sh). Writes
# /home/builder/out/result.txt (text) and /home/builder/out/files/ (the files this kind may return;
# the helper keeps only names on its own list for the kind). Build output goes nowhere else.
#
# job.env holds only KEY=value lines the helper wrote from validated values (lookup tables, ranges):
#   LR_KIND, BENCH, BENCH_N, BENCH_REAL_EVERY, LR_RECIPE, LR_EPOCHS, LR_RUNS, LR_CHALLENGER,
#   LR_SCALE, LR_TEST
set -u
set -f                                   # no globbing while job values are read
# $P (photos, region samples) and $O are tmpfs binds (see sandbox.sh): nothing private touches the disk.
J=/home/builder/job; P=/home/builder/private; O=/home/builder/out
F=$O/files
mkdir -p "$O/bench" "$F"
if [ -z "${LR_RUNJOB_REPO:-}" ]; then
  mkdir -p "$J/src" && tar -x -C "$J/src" -f "$J/src.tar" --no-same-owner --no-same-permissions
  # The job's own commit brings its job logic (owner, Dec 17: "as much control over the box as possible", fixes for hangs
  # without a reinstall): this script from the unpacked code takes over, when the commit has one. It runs exactly where
  # this one does: as builder inside bubblewrap (sandbox.sh), like every test of that commit, so the seal is the same
  # (harden.sh, sandbox.sh, the seccomp filter, seal-test.sh, receive.sh, stop.sh, live.sh, result.sh and files.sh stay
  # the image's own, hash-pinned by the installer). A regular file only, never a link.
  R="$J/src/tools/pc-runner/box/run-job.sh"
  if [ -f "$R" ] && [ ! -L "$R" ] && [ ! -L "$J/src/tools" ] && [ ! -L "$J/src/tools/pc-runner" ] && [ ! -L "$J/src/tools/pc-runner/box" ] && /bin/sh -n "$R" 2>/dev/null; then
    LR_RUNJOB_REPO=1; export LR_RUNJOB_REPO
    exec /bin/sh "$R"
  fi
fi
mkdir -p "$J/src/build" && ln -sfn /opt/lr/ppocr "$J/src/build/ppocr"
set -a; . "$J/job.env"; set +a          # the tests read BENCH etc. from the environment
set +f                                   # job values are in; globs below are ours
# Photo lists (the photos stay in $P, read-only tmpfs): absolute paths for ToolBenchTest, paths
# relative to the list's folder for the others (a link to $P/photos next to the list).
if [ -f "$P/photos.list" ]; then
  ln -sfn "$P/photos" "$J/photos"
  sed "s#^\\([0-9]\\{4\\}\\)|#$P/photos/\\1.jpg|#" "$P/photos.list" > "$J/photos.abs"
  sed "s#^\\([0-9]\\{4\\}\\)|#photos/\\1.jpg|#" "$P/photos.list" > "$J/photos.rel"
fi
export GRADLE_USER_HOME="$J/gradle-home" GRADLE_RO_DEP_CACHE=/opt/lr/gradle-ro-cache
export JAVA_HOME=/opt/lr/jdk PATH=/opt/lr/py/bin:/opt/lr/gradle/bin:/usr/bin:/bin
export KERAS_DIR="$J/keras" MPLCONFIGDIR="$J/mpl" TF_CPP_MIN_LOG_LEVEL=2 PYTHONDONTWRITEBYTECODE=1
export LR_OUT="$O"                       # tests that write a report put it here
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS GRADLE_OPTS
export LR_NO_APP=1                      # no Android SDK in the box: the app module is left out
cd "$J/src"
G="gradle --offline --no-daemon -q -Dkotlin.compiler.execution.strategy=in-process"
start=$(date +%s)

# The job's hour limit is kept here, inside the box, so a long job stops cleanly and still reports
# what it did (tests rewrite their report after each label); BoxRun's own limit is only a backstop.
deadline=$(( start + ${LR_HOURS:-1} * 3600 - 300 ))
timedout=0
# Stop asked by Claude (stop.sh leaves $O/.stop): the running step ends, the rest is skipped and the
# report says so, with the partial results (same path as the hour limit).
stopped=0
# Stall watchdog (audit R3, owner OK): photo jobs stop after 5 min (UPS: 10, Report Card: 15) without anything new in
# $O (the tests rewrite their report after each label and draw the live view during scans). Armed
# only after the first change there, so a slow first build never counts. Partial results as for a stop.
stalled=0
# Aliases (owner, Dec 23: "run the new tests under an alias that current runner will accept"). The installed helper checks a
# job's names against its own list; this script comes from the job's commit and maps an accepted name to the real work:
#  - kind train, recipe <name> listed in tools/pc-runner/aliases.txt ("recipe <accepted name> = <real recipe>"): the real recipe trains;
#  - kind photo-test, test DigitLocatorTrainingTest: Model Training with TEACH locator (the photos come with every photo job);
#    a Baby is --scale 0.05. Its model files come back as base64 text (a photo job returns only txt / csv / json / png).
# The log, TRAINING.json and the result say the real name. Remove an alias once the runner knows the real name.
ALIAS_NOTE=""
if [ "$LR_KIND" = train ] && [ -f tools/pc-runner/aliases.txt ]; then
  real=$(awk -v n="$LR_RECIPE" '$1=="recipe" && $2==n && $3=="=" {print $4; exit}' tools/pc-runner/aliases.txt)
  case "$real" in ups|clutter) ALIAS_NOTE="ALIAS: recipe $LR_RECIPE means recipe $real (aliases.txt)"; LR_RECIPE="$real" ;; esac
fi
LOC_ALIAS=0
if [ "$LR_KIND" = photo-test ] && [ "${LR_TEST:-}" = DigitLocatorTrainingTest ]; then LOC_ALIAS=1; ALIAS_NOTE="ALIAS: photo-test DigitLocatorTrainingTest means Model Training, teach locator"; fi
[ -n "$ALIAS_NOTE" ] && echo "$ALIAS_NOTE" >>"$J/log.txt"
case "$LR_KIND" in
  bench|phone-like|real-regions|photo-test)
    case "${LR_TEST:-}" in *Ups*|*UPS*) stall_max=600 ;; *) stall_max=300 ;; esac
    # Report Card (bench): several test methods build synthetic sets or load models between writes (review Dec 14).
    if [ "$LR_KIND" = bench ]; then stall_max=900; fi ;;
  core-test) stall_max=900 ;;
  *) stall_max=1800 ;;   # digits-cv / train: a quiet epoch is long; a frozen JVM writes nothing for 30 min (audit B3)
esac
case "$LR_KIND" in bench|phone-like|real-regions|photo-test) stall_log=0 ;; *) stall_log=1 ;; esac
if [ "$LOC_ALIAS" = 1 ]; then stall_max=1800; stall_log=1; fi   # a training: quiet epochs, judged by its log like kind train
# Memory watch (Dec 15, owner: "make runner so good that we never have to restart it"). The WSL VM has no
# swap (part of the seal: photos never touch the disk), so a job that outgrows memory does not fail
# cleanly: Linux first starves everything of page cache, the whole VM freezes and WSL stops answering
# (WSAETIMEDOUT), which then needed a WSL or PC restart. From outside the job's JVM, every 3 s: memory
# left and memory/CPU/IO pressure. Every 15 s one line goes to live/sys.txt (status for Claude); the
# lowest/highest values go to memory.txt (in the result). Below the floor (or thrashing) twice in a row,
# the biggest process (the test JVM) is killed at once and the job ends as OUT OF MEMORY, before the VM
# freezes. Nothing here touches the sandbox or the seal.
oom=0; mem_low=0; mem_min_kb=0; psi_max=0; sys_tick=0
sys_check() {
  set -- $(awk '/^MemTotal:/{t=$2} /^MemAvailable:/{a=$2} END{print t+0, a+0}' /proc/meminfo 2>/dev/null)
  mem_total_kb=${1:-0}; mem_avail_kb=${2:-0}
  psi_full=$(awk '/^full/{for(i=2;i<=NF;i++) if($i ~ /^avg10=/){sub("avg10=","",$i); print int($i)}}' /proc/pressure/memory 2>/dev/null)
  psi_full=${psi_full:-0}
  [ "$mem_total_kb" -gt 0 ] || return 0
  if [ "$mem_min_kb" = 0 ] || [ "$mem_avail_kb" -lt "$mem_min_kb" ]; then mem_min_kb=$mem_avail_kb; fi
  [ "$psi_full" -gt "$psi_max" ] && psi_max=$psi_full
  floor=$(( mem_total_kb / 25 )); [ "$floor" -ge 524288 ] || floor=524288     # 4% of the VM, at least 512 MB
  if [ "$mem_avail_kb" -lt "$floor" ] || [ "$psi_full" -ge 40 ]; then mem_low=$(( mem_low + 1 )); else mem_low=0; fi
  sys_tick=$(( sys_tick + 1 ))
  if [ $(( sys_tick % 5 )) = 1 ] || [ "$mem_low" -gt 0 ]; then
    top=$(for s in /proc/[0-9]*/status; do awk '/^Name:/{n=$2} /^VmRSS:/{r=$2} END{if(r>0) print r, n}' "$s" 2>/dev/null; done |
      sort -rn | head -n 3 | awk '{printf "%s%s %.1fG", (NR>1?", ":""), $2, $1/1048576}')
    shm=$(df -k /home/builder/out 2>/dev/null | awk 'NR==2{printf "%.1fG", $3/1048576}')
    tmpu=$(df -k /tmp 2>/dev/null | awk 'NR==2{printf "%.1fG", $3/1048576}'); shm="$shm; tmp ${tmpu:-?}"
    tmpk=$(df -k /tmp 2>/dev/null | awk 'NR==2{print $3+0}'); [ "${tmpk:-0}" -gt "${tmp_max_k:-0}" ] && { tmp_max_k=$tmpk; tmp_max=$tmpu; }
    cpu=$(awk '/^some/{for(i=2;i<=NF;i++) if($i ~ /^avg10=/){sub("avg10=","",$i); print int($i)}}' /proc/pressure/cpu 2>/dev/null)
    io=$(awk '/^some/{for(i=2;i<=NF;i++) if($i ~ /^avg10=/){sub("avg10=","",$i); print int($i)}}' /proc/pressure/io 2>/dev/null)
    mkdir -p "$O/live" && printf 'memory=%s of %s GB free (lowest %s), stalled on memory %s%%, cpu %s%%, io %s%%; out %s; top %s; quiet %s s\n' \
      "$(awk "BEGIN{printf \"%.1f\", $mem_avail_kb/1048576}")" "$(awk "BEGIN{printf \"%.1f\", $mem_total_kb/1048576}")" \
      "$(awk "BEGIN{printf \"%.1f\", $mem_min_kb/1048576}")" "$psi_full" "${cpu:-?}" "${io:-?}" "${shm:-?}" "${top:-?}" "${quiet:-0}" \
      > "$O/live/.sys.txt" && mv -f "$O/live/.sys.txt" "$O/live/sys.txt"
  fi
  return 0
}
oom_kill() {
  # The biggest process by memory: SIGKILL frees it at once. A test worker or python (the job's own work) goes
  # before the gradle client, whatever their sizes (audit B5); who was killed is written to memory.txt.
  list=$(for s in /proc/[0-9]*/status; do awk -v p="${s#/proc/}" '/^Name:/{n=$2} /^VmRSS:/{r=$2} END{if(r>0){sub("/status","",p); print r, p, n}}' "$s" 2>/dev/null; done | sort -rn)
  big=""
  for p in $(echo "$list" | awk '{print $2}'); do
    [ "$p" != "$$" ] || continue
    if tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | grep -qE 'Gradle Test Executor|GradleWorkerMain|python'; then big=$p; break; fi
  done
  [ -n "$big" ] || big=$(echo "$list" | awk -v me="$$" '$2 != me {print $2; exit}')
  [ -n "$big" ] || return 0
  echo "$list" | awk -v p="$big" '$2 == p {printf "killed pid %s %s (%.1f GB)\n", $2, $3, $1/1048576}' >> "$O/oom-kills.txt"
  kill -KILL "$big" 2>/dev/null
}
mem_report() {
  [ "${mem_total_kb:-0}" -gt 0 ] || return 0
  awk "BEGIN{printf \"VM memory %.1f GB, lowest free %.1f GB, most time stalled on memory %d%%\n\", $mem_total_kb/1048576, $mem_min_kb/1048576, $psi_max}" > "$O/memory.txt"
  [ "$oom" = 1 ] && { echo "OUT OF MEMORY: the biggest process was killed before the VM could freeze" >> "$O/memory.txt"; cat "$O/oom-kills.txt" >> "$O/memory.txt" 2>/dev/null; }
  [ -n "${tmp_max:-}" ] && echo "sandbox /tmp peak $tmp_max" >> "$O/memory.txt"
  return 0
}
# Stall limit per stage (Dec 17: a hung practice-data step sat under the 30 min training limit): a stage may write its own
# limit in seconds to live/stall.txt (digits only, 120..1800; anything else = the job kind's limit). It can only shorten.
stage_stall() {
  s=""
  # A plain file only, read with a time limit: a pipe or link there must not block the watch loop (review Dec 17).
  if [ -f "$O/live/stall.txt" ] && [ ! -L "$O/live/stall.txt" ]; then s=$(timeout 2 head -c 8 "$O/live/stall.txt" 2>/dev/null | tr -cd '0-9'); fi
  if [ -n "$s" ] && [ "$s" -ge 120 ] && [ "$s" -lt "$stall_max" ]; then echo "$s"; else echo "$stall_max"; fi
}
# What the job's processes were doing when the watch fired (state, kernel wait, threads), plus a Java thread dump of each
# JVM in the group (QUIT prints it into the build log; only thread names and code frames are copied, never other text).
# Every read has a time limit: a process stuck in the kernel must not stop the watch.
stall_diag() {
  {
    echo "watch fired after $(( $(date +%s) - seen )) s without progress (limit ${fired:-?} s)"
    for d in /proc/[0-9]*; do
      [ "$(timeout 2 awk '{print $5}' "$d/stat" 2>/dev/null)" = "$1" ] || continue
      printf '%s %s state=%s wchan=%s threads=%s\n' "${d#/proc/}" "$(timeout 2 awk '/^Name:/{print $2}' "$d/status" 2>/dev/null)" \
        "$(timeout 2 awk '/^State:/{print $2}' "$d/status" 2>/dev/null)" "$(timeout 2 cat "$d/wchan" 2>/dev/null)" \
        "$(timeout 2 awk '/^Threads:/{print $2}' "$d/status" 2>/dev/null)"
      for t in "$d"/task/[0-9]*; do
        st=$(timeout 2 awk '/^State:/{print $2}' "$t/status" 2>/dev/null)
        [ "$st" = D ] && echo "  thread ${t##*/} $(timeout 2 awk '/^Name:/{print $2}' "$t/status" 2>/dev/null) D wchan=$(timeout 2 cat "$t/wchan" 2>/dev/null)"
      done
    done
    before=$(timeout 5 stat -c %s "$J/log.txt" 2>/dev/null || echo 0)
    for d in /proc/[0-9]*; do
      [ "$(timeout 2 awk '{print $5}' "$d/stat" 2>/dev/null)" = "$1" ] || continue
      [ "$(timeout 2 awk '/^Name:/{print $2}' "$d/status" 2>/dev/null)" = java ] && kill -QUIT "${d#/proc/}" 2>/dev/null
    done
    # Freeze record for training jobs (Dec 18): a Python that armed training/freeze.py left $O/.pystack-<pid>.txt and
    # writes its threads' stacks there on USR1. Only those (a Python without the handler would die of the signal).
    for f in "$O"/.pystack-*.txt; do
      [ -f "$f" ] && [ ! -L "$f" ] || continue
      p=${f##*/.pystack-}; p=${p%.txt}
      case "$p" in ''|*[!0-9]*) continue ;; esac
      case "$(timeout 2 awk '/^Name:/{print $2}' "/proc/$p/status" 2>/dev/null)" in python*) kill -USR1 "$p" 2>/dev/null ;; esac
    done
    sleep 5
    echo "=== python stacks (code frames only)"
    for f in "$O"/.pystack-*.txt; do
      [ -f "$f" ] && [ ! -L "$f" ] || continue
      p=${f##*/.pystack-}; echo "--- python ${p%.txt}"
      timeout 5 head -c 200000 "$f" 2>/dev/null | grep -aE '^(Thread|Current thread) 0x|^  File "' | cut -c1-200 | head -n 300
    done
    echo "=== thread dumps (code frames only)"
    timeout 10 tail -c +$(( before + 1 )) "$J/log.txt" 2>/dev/null | grep -aE '^"[^"]*" .*(prio|tid)=|^[[:space:]]+(at |- (waiting|locked|parking))|java.lang.Thread.State' |
      cut -c1-160 | head -n 400
    # Dec 18: the Gradle client was the only JVM in the group; the build itself runs in a daemon / test worker that
    # leaves the group (own session), so its threads never showed. Every other JVM in the box (the box runs one job).
    for d in /proc/[0-9]*; do
      [ "$(timeout 2 awk '/^Name:/{print $2}' "$d/status" 2>/dev/null)" = java ] || continue
      [ "$(timeout 2 awk '{print $5}' "$d/stat" 2>/dev/null)" = "$1" ] && continue
      p=${d#/proc/}
      printf '=== other JVM %s state=%s threads=%s cpu ticks=%s\n' "$p" "$(timeout 2 awk '/^State:/{print $2}' "$d/status" 2>/dev/null)" \
        "$(timeout 2 awk '/^Threads:/{print $2}' "$d/status" 2>/dev/null)" "$(timeout 2 awk '{print $14+$15}' "$d/stat" 2>/dev/null)"
      if command -v jcmd >/dev/null 2>&1; then
        timeout 30 jcmd "$p" Thread.print 2>/dev/null | grep -aE '^"[^"]*" .*(prio|tid)=|^[[:space:]]+(at |- (waiting|locked|parking))|java.lang.Thread.State' |
          cut -c1-160 | head -n 400
      else echo "(no jcmd in the box)"; fi
    done
  } > "$O/stall-diag.txt" 2>/dev/null
}
run() {
  [ "$timedout" = 0 ] || return 124
  left=$(( deadline - $(date +%s) )); [ "$left" -gt 0 ] || { timedout=1; return 124; }
  setsid timeout --kill-after=30 "$left" "$@" >>"$J/log.txt" 2>&1 &
  pid=$!   # (dash refuses a double dash after the signal, so none here; every group kill was a no-op until Dec 18) = its process group (setsid): a kill of -$pid reaches the test worker too, not only the gradle client (audit B2)
  # The marker lives on tmpfs ($O), and every look at the disk ($J/log.txt) has a time limit: if the WSL disk freezes,
  # the watch must still count and fire instead of blocking with the job (Dec 18: practice data hung 35 min, watch silent).
  mark="$O/.progress"; touch "$mark"; armed=0; seen=$(date +%s); tick=0; logsz=0
  while kill -0 "$pid" 2>/dev/null; do
    tick=$(( tick + 1 ))
    if [ "$stall_max" -gt 0 ] && [ "$stopped" = 0 ] && [ $(( tick % 10 )) = 0 ]; then
      # live/status.txt is rewritten every 15 s by a timer (ScanWatch), so it never counts as progress. Files only (-type f):
      # the folder live/ changes with every sys.txt rename, which made this watch blind from v12 to v14 (review Dec 17).
      # A stage that set its own shorter limit (live/stall.txt) promises live progress files, so log lines don't count then.
      lim=$(stage_stall); grew=0
      if [ "$stall_log" = 1 ] && [ "$lim" -ge "$stall_max" ]; then
        sz=$(timeout 5 stat -c %s "$J/log.txt" 2>/dev/null); sz=${sz:-$logsz}
        [ "$sz" -gt "$logsz" ] && grew=1; logsz=$sz
      fi
      if [ -n "$(find "$O" -type f -newer "$mark" ! -name .progress ! -name status.txt ! -name .status.txt ! -name sys.txt ! -name .sys.txt ! -name stall.txt ! -name .stall.txt ! -name stall-diag.txt 2>/dev/null | head -n 1)" ] ||
         [ "$grew" = 1 ]; then
        touch "$mark"; armed=1; seen=$(date +%s)
      elif [ "$armed" = 1 ] && [ $(( $(date +%s) - seen )) -ge "$lim" ]; then
        fired=$lim; stopped=1; stalled=1; timedout=1; stall_diag "$pid"; kill -TERM "-$pid" 2>/dev/null
        ( sleep 30; kill -KILL "-$pid" 2>/dev/null ) &
      fi
    fi
    quiet=$(( $(date +%s) - seen ))
    sys_check
    if [ "$mem_low" -ge 2 ] && [ "$oom" = 0 ]; then
      oom=1; stopped=1; timedout=1; oom_kill; kill -TERM "-$pid" 2>/dev/null
      ( sleep 30; kill -KILL "-$pid" 2>/dev/null ) &
    elif [ "$oom" = 1 ] && [ "$mem_low" -ge 2 ]; then
      oom_kill                                 # still short (the next biggest, e.g. the build JVM)
    fi
    if [ -e "$O/.stop" ] && [ "$stopped" = 0 ]; then
      stopped=1; timedout=1; kill -TERM "-$pid" 2>/dev/null
      ( sleep 30; kill -KILL "-$pid" 2>/dev/null ) &
    fi
    sleep 3
  done
  wait "$pid"; rc=$?
  mem_report
  [ "$oom" = 1 ] && return 137
  [ "$stalled" = 1 ] && return 125           # own exit codes (R3): stall 125, stop 130, hour limit 124, out of memory 137
  [ "$stopped" = 1 ] && return 130
  if { [ "$rc" = 124 ] || [ "$rc" = 137 ]; } && [ "$(date +%s)" -ge "$deadline" ]; then timedout=1; fi
  return $rc
}
# Live view (DESIGN.md v10): a title and step for every kind; the tests and training scripts then
# write their own pictures into the same folder (training/livefeed.py, mltools LiveFeed).
live_step() {
  mkdir -p "$O/live" && printf 'title=%s\nstep=%s\n' "$LIVE_TITLE" "$1" > "$O/live/.live.txt" && mv -f "$O/live/.live.txt" "$O/live/live.txt"
}
# Stage strip (Dec 18): the job's steps and the one running now (live/stages.txt; display only, train_all.sh writes its own).
live_stages() {
  { mkdir -p "$O/live" && printf 'stages=%s\nnow=%s\n' "$1" "$2" > "$O/live/.stages.txt" && mv -f "$O/live/.stages.txt" "$O/live/stages.txt"; } 2>/dev/null || true
}
case "$LR_KIND" in
  core-test) LIVE_TITLE="Code Check (for bugs)" ;; phone-like) LIVE_TITLE="Label Scans (20-label smoke test)" ;;
  bench) LIVE_TITLE="Report Card (checks if tools and models pass the class)" ;; real-regions) LIVE_TITLE="Mark Where The Barcode And Number Are On Your Photos" ;;
  photo-test) LIVE_TITLE="$LR_TEST" ;; digits-cv) LIVE_TITLE="Digit Reader Model Training Method Test" ;;
  train) LIVE_TITLE="Model Training" ;; train-regions-real) LIVE_TITLE="Teach The Layout Guess Model" ;; *) LIVE_TITLE="Job" ;;
esac
live_step "Building and starting (first steps take a minute)"
case "$LR_KIND" in
  core-test)
    run $G :core:test --rerun ;;
  phone-like)
    run $G :mltools:test --rerun --tests '*PhoneLikeTest*'
    cp mltools/build/phone-like.txt "$O/bench/phone-like.txt" 2>/dev/null ;;
  bench)
    BENCH_PHOTOS="$J/photos.abs" BENCH_OUT="$O/bench" run $G :mltools:test --rerun --tests '*ToolBenchTest*' ;;
  real-regions)
    PHOTOS="$J/photos.rel" OUT="$F" run $G :mltools:test --rerun --tests '*RealRegionsTest*' ;;
  photo-test)
    if [ "$LOC_ALIAS" = 1 ]; then
      # Digit Locator training under the photo-test name (see "Aliases" above). Model files only from a finished run whose
      # gate passed (train_all.sh copies them to models/ only then); a Baby returns its gate report only.
      rm -f "$J/locator-new.lrw"; cp models/digit_locator.lrw "$J/locator-old.lrw" 2>/dev/null
      TEACH=locator LOCATOR_PHOTOS="$J/photos.rel" PYTHON=python GRADLE="$G" run training/train_all.sh "$LR_SCALE"; rc=$?
      if [ "$rc" = 0 ] && [ "$timedout" = 0 ] && ! cmp -s models/digit_locator.lrw "$J/locator-old.lrw"; then
        base64 -w 76 models/digit_locator.lrw > "$F/digit_locator_lrw_b64.txt"
        base64 -w 76 models/digit_locator.tflite > "$F/digit_locator_tflite_b64.txt"
        sha256sum models/digit_locator.lrw models/digit_locator.tflite | sed 's|models/||' > "$F/digit_locator_sha256.txt"
      fi
      for f in build/locator/before/layout.txt build/locator/after/layout.txt; do
        [ -f "$f" ] && cp "$f" "$F/locator-$(basename "$(dirname "$f")")-layout.txt"; done
      [ "$rc" = 0 ]
    else
    LR_FILES_PNG=1 PHOTOS="$J/photos.rel" run $G :mltools:test --rerun --tests "*.${LR_TEST}"
    fi ;;   # exact class name: "*Name*" also started every class whose name contains it (Dec 19)
  digits-cv)
    live_stages "Practice Data|Quiz Round 1|Quiz Round 2|Quiz Round 3|Quiz Round 4|Quiz Round 5|Decision" 1
    run $G :mltools:datasets -Pout="$J/datasets" -Pscale=1.0 -Pwhich=digits
    for fold in 0 1 2 3 4; do
      live_stages "Practice Data|Quiz Round 1|Quiz Round 2|Quiz Round 3|Quiz Round 4|Quiz Round 5|Decision" $(( fold + 2 ))
      run python training/cv_digits.py --data "$J/datasets" --fold "$fold" --out "$J/cv" --runs "$LR_RUNS"
      # Early stop (owner, Dec 6): after 3+ Quiz Rounds, end once the rest can't change the winner.
      if [ "$fold" -ge 2 ] && [ "$fold" -lt 4 ] && grep -q -- "--can-stop" training/cv_decide.py; then
        python training/cv_decide.py "$J/cv" "$LR_CHALLENGER" --can-stop >>"$J/log.txt" 2>&1
        if [ $? = 10 ]; then echo "Stopped after Quiz Round $((fold + 1)): the rest can't change the winner" >"$O/early-stop.txt"; break; fi
      fi
    done
    live_stages "Practice Data|Quiz Round 1|Quiz Round 2|Quiz Round 3|Quiz Round 4|Quiz Round 5|Decision" 7
    run python training/cv_decide.py "$J/cv" "$LR_CHALLENGER"; rc=$?
    if [ "$rc" = 0 ] && [ "$timedout" = 0 ]; then cp "$J/cv/REPORT.md" "$J/cv/decision.json" "$F/" 2>/dev/null; fi
    [ "$rc" = 0 ] ;;
  train)
    if [ "$LR_RECIPE" != none ]; then export DIGIT_RECIPE="$LR_RECIPE" DIGIT_EPOCHS="$LR_EPOCHS"; fi
    # Models to teach (LR_TEACH, default digits); regions-real = the Layout Guess Model on real photos.
    TEACH=$(printf '%s' "${LR_TEACH:-digits}" | sed 's/regions-real/regions/g'); export TEACH
    case ",${LR_TEACH:-}," in *,regions-real,*) export TEACH_REGIONS_REAL="$P/regions" ;; esac
    # Model files only from a finished, successful run (review Dec 6: a timed-out or failed run
    # would otherwise return the commit's own models or half-written ones as if new).
    PYTHON=python GRADLE="$G" run training/train_all.sh "$LR_SCALE"; rc=$?
    if [ "$rc" = 0 ] && [ "$timedout" = 0 ]; then
      for f in models/*.tflite models/*.lrw models/*.testvec.json models/manifest.json models/BENCHMARK.md models/TRAINING.json; do
        [ -f "$f" ] && cp "$f" "$F/"
      done
    fi
    [ "$rc" = 0 ] ;;
  train-regions-real)
    live_stages "Practice Data|Layout Guess Model Training" 1
    run $G :mltools:datasets -Pout="$J/datasets" -Pscale="$LR_SCALE" -Pwhich=regions && live_stages "Practice Data|Layout Guess Model Training" 2 &&
      run python training/train_regions.py --data "$J/datasets" --out "$J/models-out" --real "$P/regions"; rc=$?
    if [ "$rc" = 0 ] && [ "$timedout" = 0 ]; then for f in "$J"/models-out/*; do [ -f "$f" ] && cp "$f" "$F/"; done; fi
    [ "$rc" = 0 ] ;;
  *)
    echo "unknown kind" >>"$J/log.txt"; false ;;
esac
code=$?
# Nothing of the job outlives it (audit B2): a test worker left behind by a killed gradle client is ended here.
for s in /proc/[0-9]*/status; do
  p=${s#/proc/}; p=${p%/status}; [ "$p" != "$$" ] || continue
  case "$(awk '/^Name:/{print $2; exit}' "$s" 2>/dev/null)" in java|python|python3) kill -KILL "$p" 2>/dev/null ;; esac
done
{
  echo "KIND $LR_KIND"
  echo "EXIT $code"
  if [ "$oom" = 1 ]; then echo "OUT OF MEMORY: the job was stopped before the VM ran out (see === memory); partial results below"
  elif [ "$stalled" = 1 ]; then echo "STALLED: nothing new for $(( ${fired:-$stall_max} / 60 )) min, stopped; partial results below"
  elif [ "$stopped" = 1 ]; then echo "STOPPED (asked by Claude): partial results below"
  elif [ "$timedout" = 1 ]; then echo "TIMED OUT after ${LR_HOURS:-1} h: partial results below"; fi
  echo "SECONDS $(( $(date +%s) - start ))"
  # Stalled, stopped or timed out: the last live status (what was running, for how long), printable ASCII only.
  if [ "$timedout" = 1 ] && [ -f "$O/live/status.txt" ] && [ ! -L "$O/live/status.txt" ]; then
    echo "=== last live status"; head -c 4000 "$O/live/status.txt" | tr -cd '\n\040-\176'; echo
  fi
  for f in "$O"/bench/*.txt "$O"/*.txt; do
    [ -f "$f" ] && [ "$f" != "$O/result.txt" ] || continue
    echo "=== $(basename "$f" .txt)"; head -c 60000 "$f"
  done
  # Test outcome without the build's own text (it could carry anything): counts from JUnit XML.
  for x in core mltools; do
    d=$x/build/test-results/test; [ -d "$d" ] || continue
    echo "=== junit $x: $(cat "$d"/*.xml 2>/dev/null | grep -o '<testsuite [^>]*' | sed -n 's/.*tests="\([0-9]*\)".*failures="\([0-9]*\)".*errors="\([0-9]*\)".*/\1 \2 \3/p' | awk '{t+=$1;f+=$2;e+=$3} END {print t+0 " tests, " f+0 " failures, " e+0 " errors"}')"
  done
  echo "=== files"; ls -l "$F" | tail -n +2 | awk '{print $5, $9}'
  # On failure, the end of the build log (private results repo; may show label text).
  [ "$code" = 0 ] || { echo "=== log tail"; tail -n 80 "$J/log.txt" | cut -c1-200; }
} > "$O/result.txt" 2>/dev/null
