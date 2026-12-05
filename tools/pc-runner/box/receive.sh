#!/bin/sh
# Receives one job bundle on stdin (a tar the helper built: job.env, src.tar, and for some kinds
# private/photos/NNNN.jpg + private/photos.list or private/regions/regions_real.lrd) and unpacks it:
# the code into the job folder on disk, everything under private/ into tmpfs (/dev/shm), so photos
# never reach the box's disk. Run as builder. Caps: 3 GB total.
set -eu
J=/home/builder/job; S=/dev/shm/lr
rm -rf "$J" "$S"; mkdir -p "$J" "$S/in" "$S/out"
chmod 700 "$S"
head -c 3221225472 | tar -x -C "$S/in" --no-same-owner --no-same-permissions --no-overwrite-dir
mv "$S/in/job.env" "$S/in/src.tar" "$J/"
if [ -d "$S/in/private" ] && [ ! -L "$S/in/private" ]; then mv "$S/in/private" "$S/private"; else mkdir -p "$S/private"; fi
rm -rf "$S/in"
echo "RECEIVED $(du -sk "$J" | cut -f1) KB code, $(du -sk "$S/private" | cut -f1) KB private"
