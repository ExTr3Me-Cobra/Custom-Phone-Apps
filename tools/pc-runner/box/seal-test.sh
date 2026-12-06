#!/bin/bash
# Seal self-test, run inside the box as builder before any photo is sent (from BoxRun, outside
# bubblewrap, plus checks through sandbox.sh). Prints exactly "SEAL OK" when every check passes,
# otherwise "SEAL FAIL <check>" lines.
fail=0
bad() { echo "SEAL FAIL $1"; fail=1; }

# The outer filter (novsock) and no capabilities, in this process (and so in all it starts).
grep -q '^Seccomp:[[:space:]]*2' /proc/self/status || bad "outer filter missing"
grep -q '^CapEff:[[:space:]]*0*$' /proc/self/status || bad "capabilities"
[ -r /run/WSL ] && [ -x /run/WSL ] && bad "/run/WSL open to builder"

# The sandbox must start at all (else every "can't reach X from the sandbox" check would pass).
mkdir -p /home/builder/job
[ "$(/opt/lr/sandbox.sh /bin/echo UP 2>/dev/null)" = UP ] || bad "sandbox doesn't start"

# Network: WSL's kernel always lists some idle devices (bond0, dummy0, sit0, tunl0); none but lo may
# be up, and there may be no routes.
for d in /sys/class/net/*; do
  [ -d "$d" ] || continue
  n=$(basename "$d"); [ "$n" = lo ] && continue
  [ "$(cat "$d/operstate" 2>/dev/null)" = down ] || bad "network interface $n is $(cat "$d/operstate" 2>/dev/null)"
done
[ -z "$(tail -n +2 /proc/net/route 2>/dev/null)" ] || bad "ipv4 route"
[ -z "$(grep -v ' lo$' /proc/net/ipv6_route 2>/dev/null)" ] || bad "ipv6 route"
# Nothing reachable: public addresses, a typical gateway, the WSL host, and DNS (bash's /dev/tcp).
for target in 1.1.1.1/443 8.8.8.8/53 9.9.9.9/443 192.168.1.1/80 192.168.0.1/80 10.0.0.1/80 172.17.0.1/445; do
  ip=${target%/*}; port=${target#*/}
  if timeout 3 bash -c "exec 3<>/dev/tcp/$ip/$port" 2>/dev/null; then bad "tcp $ip:$port"; fi
done
# The check itself works: a closed loopback port must answer "refused" the same way.
case "$(timeout 3 bash -c 'exec 3<>/dev/tcp/127.0.0.1/1' 2>&1)" in *refused*) ;; *) bad "tcp probe doesn't work" ;; esac
if timeout 3 getent hosts github.com >/dev/null 2>&1; then bad "dns"; fi
# The host-side channels: vsock to the host (CID 2), interop, Windows drives.
/opt/lr/bin/vsock-probe >/dev/null 2>&1 && bad "vsock to host"
/opt/lr/sandbox.sh /opt/lr/bin/vsock-probe >/dev/null 2>&1 && bad "vsock to host from sandbox"
[ -e /mnt/c ] && bad "/mnt/c present"
[ -n "$WSL_INTEROP" ] && bad "WSL_INTEROP set"
command -v cmd.exe >/dev/null 2>&1 && bad "cmd.exe on PATH"
[ -e /proc/sys/fs/binfmt_misc/WSLInterop ] && bad "binfmt interop"
# GPU off (.wslconfig gpuSupport=false, and harden.sh removes /dev/dxg): no GPU device, no Windows GPU driver libraries.
[ -e /dev/dxg ] && bad "GPU device /dev/dxg"
[ -n "$(ls -A /usr/lib/wsl 2>/dev/null)" ] && bad "GPU libraries /usr/lib/wsl"
/opt/lr/sandbox.sh /bin/sh -c '[ -e /dev/dxg ]' && bad "GPU device in the sandbox"
# WSL makes /run/WSL in the box itself; the jobs' sandbox must not see it or any interop socket.
/opt/lr/sandbox.sh /bin/sh -c '[ -e /run/WSL ] || ls /run/*interop* >/dev/null 2>&1 || [ -e /mnt/c ]' && bad "/run/WSL or interop visible in the sandbox"
# No privilege: not root, no setuid or file-capability binaries anywhere on the root filesystem.
[ "$(id -u)" != 0 ] || bad "running as root"
# The image is built without setuid/setcap files and its hash is checked before every job; the full
# scan (slow) runs at install verification and image build ("full").
if [ "${1:-}" = full ]; then
  [ -z "$(find / -xdev -perm /6000 -type f 2>/dev/null | head -1)" ] || bad "setuid file"
fi
[ "$fail" = 0 ] && echo "SEAL OK"
