#!/bin/sh
# Prints the job's result text (at most 200 KB) for the host to read (not through a planted link).
R=/dev/shm/lr/out/result.txt
if [ -f "$R" ] && [ ! -L "$R" ] && [ ! -L /dev/shm/lr/out ]; then head -c 204800 "$R"; else echo "NO RESULT"; fi
