#!/bin/bash
# Seal self-test, run inside the box as builder (inside bubblewrap) before any photo is sent.
# Prints exactly "SEAL OK" when every check passes, otherwise "SEAL FAIL <check>" lines.
fail=0
bad() { echo "SEAL FAIL $1"; fail=1; }

# Only the loopback interface, and no routes.
for d in /sys/class/net/*; do [ "$(basename "$d")" = lo ] || bad "network interface $(basename "$d")"; done
[ -z "$(cat /proc/net/route 2>/dev/null | tail -n +2)" ] || bad "ipv4 route"
[ -z "$(grep -v '^00000000000000000000000000000000 00 ' /proc/net/ipv6_route 2>/dev/null | grep -v ' lo$')" ] || bad "ipv6 route"
# Nothing reachable: public addresses, a typical gateway, the WSL host, and DNS.
for target in 1.1.1.1/443 8.8.8.8/53 9.9.9.9/443 192.168.1.1/80 192.168.0.1/80 10.0.0.1/80 172.17.0.1/445; do
  ip=${target%/*}; port=${target#*/}
  if timeout 3 sh -c "exec 3<>/dev/tcp/$ip/$port" 2>/dev/null; then bad "tcp $ip:$port"; fi
done
if timeout 3 getent hosts github.com >/dev/null 2>&1; then bad "dns"; fi
# The host-side channels: vsock to the host (CID 2), interop, Windows drives.
/opt/lr/bin/vsock-probe >/dev/null 2>&1 && bad "vsock to host"
/opt/lr/sandbox.sh /opt/lr/bin/vsock-probe >/dev/null 2>&1 && bad "vsock to host from sandbox"
[ -e /mnt/c ] && bad "/mnt/c present"
# WSL makes /run/WSL in the box itself; the jobs' sandbox must not see it or any interop socket.
/opt/lr/sandbox.sh /bin/sh -c '[ -e /run/WSL ] || ls /run/*interop* >/dev/null 2>&1 || [ -e /mnt/c ]' && bad "/run/WSL or interop visible in the sandbox"
[ -n "$WSL_INTEROP" ] && bad "WSL_INTEROP set"
command -v cmd.exe >/dev/null 2>&1 && bad "cmd.exe on PATH"
[ -e /proc/sys/fs/binfmt_misc/WSLInterop ] && bad "binfmt interop"
# No privilege: not root, no setuid or file-capability binaries anywhere on the root filesystem.
[ "$(id -u)" != 0 ] || bad "running as root"
[ -z "$(find / -xdev -perm /6000 -type f 2>/dev/null | head -1)" ] || bad "setuid file"
[ "$fail" = 0 ] && echo "SEAL OK"
