#!/bin/sh
# Prints the job's result text (at most 200 KB) for the host to read.
head -c 204800 /dev/shm/lr/out/result.txt 2>/dev/null || echo "NO RESULT"
