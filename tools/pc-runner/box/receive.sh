#!/bin/sh
# Receives one job bundle on stdin (a tar the helper built: job.env, src.tar, and for some kinds
# private/photos/NNNN.jpg + private/photos.list or private/regions/regions_real.lrd) and unpacks it:
# the code into the job folder on disk, everything under private/ into tmpfs (/dev/shm), so photos
# never reach the box's disk. Run as builder. Caps: 3 GB total.
set -eu
J=/home/builder/job; S=/dev/shm/lr
K=/home/builder/keep; kept=""
rm -rf "$S" "$K"; mkdir -p "$S/in" "$S/out"
chmod 700 "$S"
head -c 3221225472 | tar -x -C "$S/in" --no-same-owner --no-same-permissions --no-overwrite-dir
# Same code as the job before it in this box (a batch shares one commit; owner, Dec 6): keep that
# job's compiled code and Gradle's caches so the build takes about a minute instead of 5-10. Only
# Gradle's own build folders are kept (classes, kotlin, resources, tmp, libs, generated; real
# folders, never links); the code is unpacked fresh and no test's results or reports carry over.
if [ -f "$J/src.tar" ] && [ -d "$J/src" ] && [ ! -L "$J/src" ] && cmp -s "$J/src.tar" "$S/in/src.tar"; then
  mkdir -p "$K/src"
  if [ -d "$J/gradle-home" ] && [ ! -L "$J/gradle-home" ]; then mv "$J/gradle-home" "$K/"; fi
  if [ -d "$J/src/.gradle" ] && [ ! -L "$J/src/.gradle" ]; then mv "$J/src/.gradle" "$K/src/"; fi
  for m in "$J"/src/*/; do
    m=$(basename "$m"); b="$J/src/$m/build"
    [ -d "$b" ] && [ ! -L "$b" ] && [ ! -L "$J/src/$m" ] || continue
    for d in classes kotlin resources tmp libs generated; do
      if [ -d "$b/$d" ] && [ ! -L "$b/$d" ]; then mkdir -p "$K/src/$m/build" && mv "$b/$d" "$K/src/$m/build/"; fi
    done
  done
  kept=" (build kept: same code as the last job)"
fi
rm -rf "$J"; mkdir -p "$J"
mv "$S/in/job.env" "$S/in/src.tar" "$J/"
if [ -d "$K" ]; then
  if [ -d "$K/gradle-home" ]; then mv "$K/gradle-home" "$J/"; fi
  mkdir -p "$J/src" && cp -a "$K/src/." "$J/src/" && rm -rf "$K"
fi
if [ -d "$S/in/private" ] && [ ! -L "$S/in/private" ]; then mv "$S/in/private" "$S/private"; else mkdir -p "$S/private"; fi
rm -rf "$S/in"
echo "RECEIVED $(du -sk "$J" | cut -f1) KB code, $(du -sk "$S/private" | cut -f1) KB private$kept"
