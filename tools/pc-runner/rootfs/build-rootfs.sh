#!/bin/bash
# DRAFT. Builds the sealed box's root filesystem (run by .github/workflows/pc-runner-rootfs.yml on
# an Ubuntu runner, as root). Base: Canonical's Ubuntu 24.04 WSL image, checked against Canonical's
# GPG-signed SHA256SUMS. Adds JDK 21 (same as the cloud tests), bubblewrap, the pinned Gradle, the
# dependency cache for this project, the text-reader models, the box scripts and the seccomp
# filter; strips every setuid/setcap bit. Output: lr-rootfs.tar.gz + its SHA-256.
set -euo pipefail
REPO=$(cd "$(dirname "$0")/../../.." && pwd)
OUT=${1:-$PWD/out}; mkdir -p "$OUT"
W=$(mktemp -d); R=$W/root
BASE=https://cloud-images.ubuntu.com/wsl/releases/24.04/current
IMG=ubuntu-noble-wsl-amd64-24.04lts.rootfs.tar.gz
GRADLE_VER=9.6.1
GRADLE_SHA=${GRADLE_SHA:?set GRADLE_SHA to the published sha256 of gradle-$GRADLE_VER-bin.zip}

curl -fsSL -o "$W/SHA256SUMS" "$BASE/SHA256SUMS"
curl -fsSL -o "$W/SHA256SUMS.gpg" "$BASE/SHA256SUMS.gpg"
gpg --batch --keyserver hkps://keyserver.ubuntu.com --recv-keys 0xD2EB44626FDDC30B513D5BB71A5D6C4C7DB87C81
gpg --batch --verify "$W/SHA256SUMS.gpg" "$W/SHA256SUMS"
curl -fsSL -o "$W/$IMG" "$BASE/$IMG"
(cd "$W" && grep " \*\?$IMG\$" SHA256SUMS | sha256sum -c -)
mkdir -p "$R" && tar -xzf "$W/$IMG" -C "$R"

# Packages, inside the image (network only here, at build time).
cp /etc/resolv.conf "$R/etc/resolv.conf"
for d in proc sys dev; do mount --bind /$d "$R/$d"; done
chroot "$R" /bin/bash -c "apt-get update -q && DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends openjdk-21-jdk-headless bubblewrap ca-certificates && apt-get purge -y -q sudo polkitd pkexec 2>/dev/null; apt-get clean; rm -rf /var/lib/apt/lists/*"
for d in proc sys dev; do umount "$R/$d"; done
rm -f "$R/etc/resolv.conf"

# Builder user, no sudo.
chroot "$R" useradd -m -u 1000 -s /bin/bash builder
mkdir -p "$R/opt/lr/bin"
ln -s "$(chroot "$R" bash -c 'dirname $(dirname $(readlink -f $(which java)))')" "$R/opt/lr/jdk"

# Gradle, pinned.
curl -fsSL -o "$W/gradle.zip" "https://services.gradle.org/distributions/gradle-$GRADLE_VER-bin.zip"
echo "$GRADLE_SHA  $W/gradle.zip" | sha256sum -c -
unzip -q "$W/gradle.zip" -d "$W" && mv "$W/gradle-$GRADLE_VER" "$R/opt/lr/gradle"

# Dependency cache: resolve this project's test dependencies here, copy modules-2 into the image.
export GRADLE_USER_HOME=$W/gh
(cd "$REPO" && "$R/opt/lr/gradle/bin/gradle" --no-daemon -q :core:testClasses :mltools:testClasses)
mkdir -p "$R/opt/lr/gradle-ro-cache" && cp -a "$GRADLE_USER_HOME/caches/modules-2" "$R/opt/lr/gradle-ro-cache/"

# Text-reader models for the desktop tests.
PPOCR_OUT=$R/opt/lr/ppocr python3 "$REPO/training/fetch_test_models.py"

# Box scripts, filter, probe.
B=$REPO/tools/pc-runner/box
install -m 0755 "$B"/{seal-test.sh,receive.sh,run-job.sh,result.sh,sandbox.sh} "$R/opt/lr/"
install -m 0644 "$B/wsl.conf" "$R/etc/wsl.conf"
cc -O2 -o "$W/seccomp-gen" "$B/seccomp-gen.c" -lseccomp && "$W/seccomp-gen" "$R/opt/lr/seccomp.bpf"
cc -O2 -static -o "$R/opt/lr/bin/vsock-probe" "$B/vsock-probe.c"

# No setuid/setcap anywhere; everything under /opt/lr root-owned and read-only.
find "$R" -xdev -type f -perm /6000 -exec chmod ug-s {} +
command -v setcap >/dev/null && find "$R" -xdev -type f -exec setcap -r {} \; 2>/dev/null || true
chown -R 0:0 "$R/opt/lr" && chmod -R a-w "$R/opt/lr"

tar -C "$R" --numeric-owner -czf "$OUT/lr-rootfs.tar.gz" .
(cd "$OUT" && sha256sum lr-rootfs.tar.gz > lr-rootfs.tar.gz.sha256 && cat lr-rootfs.tar.gz.sha256)
