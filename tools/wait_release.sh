#!/usr/bin/env bash
# Waits for the CI release built from commit <sha>, downloads LabelRescue.apk, verifies its signature,
# prints the direct link. Usage: tools/wait_release.sh <sha> [timeout_s]   (one background run per build)
set -euo pipefail
sha=$1; timeout=${2:-3600}; repo=ExTr3Me-Cobra/Custom-Phone-Apps
want=2409d4fe89f4c3a97add890d618d40cfc4e5e1cbbd9ad81df7a5351826940f8a
apksigner=/opt/android-sdk/build-tools/36.0.0/apksigner
end=$((SECONDS + timeout)); out=$(mktemp -d)
while :; do
  rel=$(gh api "repos/$repo/releases?per_page=30" --jq "[.[] | select((.target_commitish | startswith(\"$sha\")) and (.tag_name | startswith(\"label-rescue-\")))][0] | select(. != null) | [.tag_name, (.assets[] | select(.name==\"LabelRescue.apk\") | .url)] | @tsv" 2>/dev/null || true)
  [ -n "$rel" ] && break
  [ $SECONDS -ge $end ] && { echo "TIMEOUT: no release for $sha"; exit 2; }
  sleep 60
done
tag=$(cut -f1 <<<"$rel"); url=$(cut -f2 <<<"$rel")
for i in 1 2 3 4; do   # a download can fail once (403 seen Dec 14); retry with backoff
  gh api -H "Accept: application/octet-stream" "${url#https://api.github.com/}" > "$out/LabelRescue.apk" && break
  [ $i = 4 ] && { echo "DOWNLOAD FAILED for $tag"; exit 4; }; sleep $((15 * i))
done
got=$("$apksigner" verify --print-certs "$out/LabelRescue.apk" | grep -m1 'SHA-256 digest' | awk '{print $NF}')
[ "$got" = "$want" ] || { echo "SIGNATURE MISMATCH: $got"; exit 3; }
echo "OK $tag signature verified"
echo "https://github.com/$repo/releases/download/$tag/LabelRescue.apk"
