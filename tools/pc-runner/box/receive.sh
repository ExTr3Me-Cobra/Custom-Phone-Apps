#!/bin/sh
# Receives one job bundle on stdin (a tar the helper built: job.env, src.tar, photos/NNNN.jpg,
# photos.list) and unpacks it into tmpfs. Run as builder. Caps: 3 GB total.
set -eu
J=/home/builder/job
rm -rf "$J"; mkdir -p "$J"
head -c 3221225472 | tar -x -C "$J" --no-same-owner --no-same-permissions --no-overwrite-dir
echo "RECEIVED $(du -sk "$J" | cut -f1) KB"
