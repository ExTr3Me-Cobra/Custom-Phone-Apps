#!/bin/sh
# Writes the job's returned files (a tar of the flat files folder, at most 256 MB) to stdout.
# The helper keeps only regular files whose names are on its list for the job's kind.
cd /dev/shm/lr/out/files 2>/dev/null || exit 0
find . -maxdepth 1 -type f -size -65537k -printf '%f\n' | head -n 64 | tar -c --format=ustar --no-recursion -T - | head -c 268435456
