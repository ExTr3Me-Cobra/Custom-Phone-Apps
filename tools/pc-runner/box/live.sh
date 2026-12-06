#!/bin/sh
# One-way live view (DESIGN.md v10): prints the job's live files (/dev/shm/lr/out/live) framed as
# "FILE <name> <bytes>\n<bytes>" ... "END\n". Only regular files with plain names (.txt, .ppm), at
# most 40 files, 1 MB each, 4 MB in all; links and odd names are skipped. The host checks every
# frame again and drops the whole read if anything is off.
D=/dev/shm/lr/out/live
[ -d "$D" ] && [ ! -L "$D" ] && [ ! -L /dev/shm/lr/out ] || { echo END; exit 0; }
cd -P "$D" || { echo END; exit 0; }
n=0; total=0
for f in *; do
  case "$f" in *[!a-z0-9_.-]*|.*) continue ;; *.txt|*.ppm) ;; *) continue ;; esac
  [ -f "$f" ] && [ ! -L "$f" ] || continue
  s=$(stat -c %s -- "$f" 2>/dev/null) || continue
  [ "$s" -le 1048576 ] || continue
  total=$((total + s)); [ "$total" -le 4194304 ] || break
  n=$((n + 1)); [ "$n" -le 40 ] || break
  printf 'FILE %s %s\n' "$f" "$s"; head -c "$s" -- "$f"
done
echo END
