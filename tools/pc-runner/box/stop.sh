#!/bin/sh
# Stop a running job (owner, Dec 6: "a way for Claude to force stop a run"): leaves a flag in the
# job's output folder; run-job.sh's watcher ends the running step and reports what it has so far.
D=/dev/shm/lr/out
[ -d "$D" ] && [ ! -L "$D" ] || { echo "NO JOB"; exit 0; }
[ -L "$D/.stop" ] && rm -f "$D/.stop"
: > "$D/.stop" && echo STOPPING
