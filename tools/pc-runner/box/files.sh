#!/bin/sh
# Writes the job's returned files (a tar of the flat files folder, at most 256 MB) to stdout.
# The helper keeps only regular files whose names are on its list for the job's kind. The job could
# have planted links: the folder must be a real folder, and only regular files go in (NUL-separated
# names, read verbatim, so no name can act as a tar option).
D=/dev/shm/lr/out/files
[ -d "$D" ] && [ ! -L "$D" ] && [ ! -L /dev/shm/lr/out ] || exit 0
cd -P "$D" || exit 0
find . -maxdepth 1 -type f -size -65537k -print0 | head -z -n 64 | tar -c --format=ustar --no-recursion --null --verbatim-files-from -T - | head -c 268435456
