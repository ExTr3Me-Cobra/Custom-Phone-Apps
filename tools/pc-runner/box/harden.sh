#!/bin/sh
# Run once as root right after the box is imported, before any builder process (BoxRun). Closes
# what WSL leaves open to the outer layer even with interop off in wsl.conf: the interop binfmt
# handler (unregistered) and /run/WSL (root only). seal-test.sh checks both as builder.
for f in /proc/sys/fs/binfmt_misc/WSLInterop*; do [ -e "$f" ] && echo -1 > "$f"; done
[ -d /run/WSL ] && chown root:root /run/WSL && chmod 0700 /run/WSL
ls /proc/sys/fs/binfmt_misc/WSLInterop* >/dev/null 2>&1 && { echo "HARDEN FAIL binfmt"; exit 1; }
# GPU: WSL makes the paravirtual GPU device even with gpuSupport=false in .wslconfig (owner's PC, Dec 6).
# The node is removed (builder can't recreate it: no mknod capability) and any Windows driver mounts
# under /usr/lib/wsl are detached. seal-test.sh checks both as builder.
rm -f /dev/dxg
for m in $(awk '$2 ~ "^/usr/lib/wsl" {print $2}' /proc/mounts | sort -r); do umount -l "$m" 2>/dev/null; done
[ -e /dev/dxg ] && { echo "HARDEN FAIL gpu device"; exit 1; }
echo HARDENED
