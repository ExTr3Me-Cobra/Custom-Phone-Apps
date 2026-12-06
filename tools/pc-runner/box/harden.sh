#!/bin/sh
# Run once as root right after the box is imported, before any builder process (BoxRun). Closes
# what WSL leaves open to the outer layer even with interop off in wsl.conf: the interop binfmt
# handler (unregistered) and /run/WSL (root only). seal-test.sh checks both as builder.
for f in /proc/sys/fs/binfmt_misc/WSLInterop*; do [ -e "$f" ] && echo -1 > "$f"; done
[ -d /run/WSL ] && chown root:root /run/WSL && chmod 0700 /run/WSL
ls /proc/sys/fs/binfmt_misc/WSLInterop* >/dev/null 2>&1 && { echo "HARDEN FAIL binfmt"; exit 1; }
echo HARDENED
