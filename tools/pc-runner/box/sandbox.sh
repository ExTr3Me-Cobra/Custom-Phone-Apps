#!/bin/sh
# Runs "$@" inside bubblewrap: own namespaces (no network, no host view), read-only system,
# only the job and out folders writable, /run/WSL, /init, /mnt and /proc/sys hidden, every
# capability dropped, no new privileges, and the seccomp filter from seccomp-gen.c.
BPF=${LR_SECCOMP:-/opt/lr/seccomp.bpf}
H=${LR_HOME:-/home/builder}
exec 3<"$BPF"
exec bwrap \
  --unshare-all --new-session --die-with-parent --cap-drop ALL \
  --ro-bind /usr /usr --ro-bind /etc /etc --ro-bind /opt/lr /opt/lr \
  --symlink usr/bin /bin --symlink usr/lib /lib --symlink usr/lib64 /lib64 --symlink usr/sbin /sbin \
  --proc /proc --tmpfs /proc/sys --dev /dev --tmpfs /tmp --tmpfs /run --tmpfs /mnt \
  --dir "$H" --bind "$H/job" "$H/job" --bind "$H/out" "$H/out" \
  --setenv HOME "$H" --setenv PATH /usr/bin:/bin --unsetenv WSL_INTEROP --unsetenv WSL_DISTRO_NAME \
  --seccomp 3 \
  "$@"
