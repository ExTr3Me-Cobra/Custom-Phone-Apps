#!/bin/bash
# Builds the sealed box's root filesystem (run by the "rootfs" job in .github/workflows/build.yml on
# an Ubuntu runner, as root). Base: Canonical's Ubuntu 24.04 WSL image, checked against Canonical's
# GPG-signed SHA256SUMS. Adds JDK 21 (same as the cloud tests), bubblewrap, Python 3.12 with the
# hash-locked training packages (requirements.lock), the label fonts the synthetic data uses, the
# pinned Gradle, the dependency cache for this project, the text-reader models, the box scripts and
# the seccomp filter; strips every setuid/setcap bit. Then it proves the image works OFFLINE: inside
# the image, without network, through the same sandbox the jobs use, it runs the core tests, a tiny
# synthetic dataset, one mltools test and a one-epoch training. Output: lr-rootfs.tar.gz + SHA-256.
set -euo pipefail
REPO=$(cd "$(dirname "$0")/../../.." && pwd)
OUT=${1:-$PWD/out}; mkdir -p "$OUT"
W=$(mktemp -d); R=$W/root
BASE=https://cloud-images.ubuntu.com/wsl/releases/24.04/current
IMG=ubuntu-noble-wsl-amd64-24.04lts.rootfs.tar.gz
GRADLE_VER=9.6.1
GRADLE_SHA=${GRADLE_SHA:?set GRADLE_SHA to the published sha256 of gradle-$GRADLE_VER-bin.zip}
FONTS="fonts-dejavu-core fonts-liberation fonts-freefont-ttf fonts-noto-mono fonts-jetbrains-mono fonts-crosextra-carlito"

curl -fsSL -o "$W/SHA256SUMS" "$BASE/SHA256SUMS"
curl -fsSL -o "$W/SHA256SUMS.gpg" "$BASE/SHA256SUMS.gpg"
# Canonical's cloud-image signing key (fingerprint pinned).
gpg --batch --keyserver hkps://keyserver.ubuntu.com --recv-keys 0xD2EB44626FDDC30B513D5BB71A5D6C4C7DB87C81
gpg --batch --verify "$W/SHA256SUMS.gpg" "$W/SHA256SUMS"
curl -fsSL -o "$W/$IMG" "$BASE/$IMG"
(cd "$W" && grep " \*\?$IMG\$" SHA256SUMS | sha256sum -c -)
mkdir -p "$R" && tar -xzf "$W/$IMG" -C "$R"

# Packages, inside the image (network only here, at build time).
cp /etc/resolv.conf "$R/etc/resolv.conf"
for d in proc sys dev; do mount --bind /$d "$R/$d"; done
trap 'for d in proc sys dev dev/shm; do umount "$R/$d" 2>/dev/null || true; done' EXIT
chroot "$R" /bin/bash -c "apt-get update -q && DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends \
  openjdk-21-jdk-headless bubblewrap ca-certificates python3 python3-venv fontconfig $FONTS && \
  apt-get purge -y -q sudo polkitd pkexec 2>/dev/null; apt-get clean; rm -rf /var/lib/apt/lists/*"
mkdir -p "$R/opt/lr/bin"
# Python packages: exact versions and file hashes, wheels only, nothing resolved at install time.
cp "$REPO/tools/pc-runner/rootfs/requirements.lock" "$R/tmp/requirements.lock"
chroot "$R" /bin/bash -c "python3 -m venv /opt/lr/py && /opt/lr/py/bin/pip install -q --no-cache-dir --require-hashes --only-binary=:all: --no-deps -r /tmp/requirements.lock && rm /tmp/requirements.lock"
chroot "$R" fc-cache -f >/dev/null
rm -f "$R/etc/resolv.conf"

# Builder user, no sudo.
chroot "$R" useradd -m -u 1000 -s /bin/bash builder
ln -s "$(chroot "$R" bash -c 'dirname $(dirname $(readlink -f $(which java)))')" "$R/opt/lr/jdk"

# Gradle, pinned.
curl -fsSL -o "$W/gradle.zip" "https://services.gradle.org/distributions/gradle-$GRADLE_VER-bin.zip"
echo "$GRADLE_SHA  $W/gradle.zip" | sha256sum -c -
unzip -q "$W/gradle.zip" -d "$W" && mv "$W/gradle-$GRADLE_VER" "$R/opt/lr/gradle"

# Dependency cache: resolve everything the job kinds use (compile + runtime, main + test), here
# with network, then copy modules-2 into the image as Gradle's read-only cache.
export GRADLE_USER_HOME=$W/gh LR_NO_APP=1      # as in the box: no app module (no Android SDK there)
resolve() {
  (cd "$REPO" && "$R/opt/lr/gradle/bin/gradle" --no-daemon "$@" :core:test :mltools:testClasses \
     :mltools:datasets -Pout="$W/ds" -Pscale=0.002 -Pwhich=digits && \
   "$R/opt/lr/gradle/bin/gradle" --no-daemon "$@" :mltools:test --tests '*ModelsTest*')
}
# Repositories sometimes fail for a moment: retry, and show why if it keeps failing.
resolve -q || { sleep 30; resolve -q; } || { sleep 60; resolve --info 2>&1 | grep -iE "could not|error|exception|refused|timed out|status code" | head -40; false; }
mkdir -p "$R/opt/lr/gradle-ro-cache" && cp -a "$GRADLE_USER_HOME/caches/modules-2" "$R/opt/lr/gradle-ro-cache/"

# Text-reader models for the desktop tests.
PPOCR_OUT=$R/opt/lr/ppocr python3 "$REPO/training/fetch_test_models.py"

# Box scripts, filter, probe.
B=$REPO/tools/pc-runner/box
install -m 0755 "$B"/{seal-test.sh,receive.sh,run-job.sh,result.sh,files.sh,sandbox.sh,harden.sh,live.sh,stop.sh} "$R/opt/lr/"
install -m 0644 "$B/wsl.conf" "$R/etc/wsl.conf"
cc -O2 -o "$W/seccomp-gen" "$B/seccomp-gen.c" -lseccomp && "$W/seccomp-gen" "$R/opt/lr/seccomp.bpf"
cc -O2 -static -o "$R/opt/lr/bin/vsock-probe" "$B/vsock-probe.c"
cc -O2 -static -o "$R/opt/lr/novsock" "$B/novsock.c" -lseccomp

# No setuid/setcap anywhere; everything under /opt/lr root-owned and read-only.
find "$R" -xdev -type f -perm /6000 -exec chmod ug-s {} +
command -v setcap >/dev/null && find "$R" -xdev -type f -exec setcap -r {} \; 2>/dev/null || true
chown -R 0:0 "$R/opt/lr" && chmod -R a-w "$R/opt/lr"

# --- Offline proof: no network, as builder, through sandbox.sh (bubblewrap + seccomp) ---
# GitHub's Ubuntu runners restrict unprivileged user namespaces with AppArmor; WSL's kernel doesn't.
sysctl -w kernel.apparmor_restrict_unprivileged_userns=0 >/dev/null 2>&1 || true
for d in proc sys dev; do umount "$R/$d"; done
H=$R/home/builder
mkdir -p "$H/job/src"
(cd "$REPO" && git archive --format=tar HEAD) | tar -x -C "$H/job/src"
chown -R 1000:1000 "$H/job"
chmod 755 "$W"
cat > "$H/job/verify.sh" <<'EOF'
#!/bin/sh
set -eu
cd /home/builder/job/src
export GRADLE_USER_HOME=/home/builder/job/gh GRADLE_RO_DEP_CACHE=/opt/lr/gradle-ro-cache JAVA_HOME=/opt/lr/jdk LR_NO_APP=1
export PATH=/opt/lr/py/bin:/opt/lr/gradle/bin:/usr/bin:/bin KERAS_DIR=/home/builder/job/keras
mkdir -p build && ln -sfn /opt/lr/ppocr build/ppocr
G="gradle --offline --no-daemon -q -Dkotlin.compiler.execution.strategy=in-process"
$G :core:test
$G :mltools:datasets -Pout=/home/builder/job/ds -Pscale=0.002 -Pwhich=digits
$G :mltools:test --tests '*ModelsTest*'
python -c "import tensorflow as tf, numpy; print('tf', tf.__version__)"
python training/cv_digits.py --data /home/builder/job/ds --fold 0 --out /home/builder/job/cv --runs old1 --epochs 1
echo OFFLINE OK
EOF
chmod 755 "$H/job/verify.sh"; chown 1000:1000 "$H/job/verify.sh"
# The kernel refuses new user namespaces to a chroot()ed process, so the image becomes the root of
# an outer bubblewrap (pivot_root, not chroot) run as uid 1000 with no network; the job sandbox
# (sandbox.sh, nested bubblewrap + seccomp) then runs inside it exactly as in the box.
unshare -n setpriv --reuid=1000 --regid=1000 --clear-groups \
  bwrap --bind "$R" / --proc /proc --dev /dev --tmpfs /dev/shm --tmpfs /tmp --unshare-user --unshare-pid --die-with-parent \
  /usr/bin/env -i HOME=/home/builder PATH=/usr/bin:/bin \
  /bin/sh -c 'mkdir -p /dev/shm/lr/private /dev/shm/lr/out && /opt/lr/sandbox.sh /home/builder/job/verify.sh' 2>&1 | tail -15 | tee "$W/verify.txt"
grep -q "^OFFLINE OK$" "$W/verify.txt"
# The seal test's sandbox checks, the same way (it must say the sandbox starts).
unshare -n setpriv --reuid=1000 --regid=1000 --clear-groups \
  bwrap --bind "$R" / --proc /proc --dev /dev --tmpfs /dev/shm --tmpfs /tmp --unshare-user --unshare-pid --die-with-parent \
  /usr/bin/env -i HOME=/home/builder PATH=/usr/bin:/bin /opt/lr/sandbox.sh /bin/echo SANDBOX UP | tee -a "$W/verify.txt"
grep -q "^SANDBOX UP$" "$W/verify.txt"
rm -rf "$H/job"
trap - EXIT

tar -C "$R" --numeric-owner -czf "$OUT/lr-rootfs.tar.gz" .
(cd "$OUT" && sha256sum lr-rootfs.tar.gz > lr-rootfs.tar.gz.sha256 && cat lr-rootfs.tar.gz.sha256)
