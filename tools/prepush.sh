#!/usr/bin/env bash
# Pre-push check (owner, Dec 17): run before EVERY push to claude/label-rescue-app.   tools/prepush.sh
# Refuses (exit 1) when: a Build / Digits CV / Train models run is still going (a push mid-run breaks its publish step),
# the Review Guard or the exam guard fails, core tests fail (core/ changed), the app does not compile (app/ changed),
# a full label photo is staged in this public repo, or a "[train models]" commit is in the push while crops are unapproved.
# Never two gradle runs at once: it refuses while another gradle is running.
set -u
cd "$(dirname "$0")/.."
R=ExTr3Me-Cobra/Custom-Phone-Apps; B=claude/label-rescue-app
fail() { echo "PRE-PUSH: REFUSED - $1"; exit 1; }
git fetch -q origin "$B" || fail "could not fetch origin/$B"
changed=$(git diff --name-only FETCH_HEAD HEAD)
[ -n "$changed" ] || { echo "PRE-PUSH: nothing to push"; exit 0; }
busy=$(gh api "repos/$R/actions/runs?per_page=15" --jq '[.workflow_runs[]|select((.name=="Build" or .name=="Digits CV" or .name=="Train models") and .status!="completed")|.name]|join(", ")' 2>/dev/null) || fail "could not read the GitHub runs"
[ -z "$busy" ] || fail "still running on GitHub: $busy"
big=$(git diff --name-only --diff-filter=A FETCH_HEAD HEAD | grep -iE '\.(jpe?g|heic|webp)$' || true)
[ -z "$big" ] || fail "photo files in the push (full label photos never go in this repo): $(echo $big | head -c 200)"
python3 -I training/review_guard.py >/dev/null || { python3 -I training/review_guard.py | head -5; fail "Review Guard"; }
python3 -I training/exam_guard.py >/dev/null || fail "exam guard"
python3 -I tools/ups_packages.py --check >/dev/null || fail "UPS Character Crops without a package line (python3 -I tools/ups_packages.py <private repo>)"
python3 -I training/model_split_check.py >/dev/null || fail "model split check (training/model_split_check.py: the shipped Digit Reader and the one the photo tests read)"
# The box runs /bin/sh = dash, whose kill refuses "--": "kill -TERM -- -pid" was a silent no-op, so stall, stop and
# out-of-memory kills never reached a hung job (Dec 18). Box scripts must also pass dash's syntax check.
for s in tools/pc-runner/box/*.sh; do grep -qE 'kill +-[A-Z0-9]+ +--' "$s" && fail "$s: kill with -- (dash refuses it)"; dash -n "$s" 2>/dev/null || fail "$s: dash syntax"; done
# Box job logic changed: a job that only sleeps must still end as STALLED / exit 125, with a hung Python's stacks (about 3 min).
if echo "$changed" | grep -qE '^(tools/pc-runner/box/|tools/pc-runner/ci/box-stall-test\.sh|training/freeze\.py)'; then
  echo "PRE-PUSH: box stall test"; sh tools/pc-runner/ci/box-stall-test.sh >/dev/null 2>&1 || fail "box stall test (sh tools/pc-runner/ci/box-stall-test.sh)"; fi
# The runner keeps a photo-test's returned files only when the name is at most 40 characters before the extension
# (Helper.ps1 kind.files); a longer card file name failed job 20261218-074230-10f954 after 14 minutes (Dec 18).
for t in $(grep -ho 'UpsReportCard\.run("[a-z0-9-]*"' mltools/src/test/kotlin/com/labelrescue/mltools/debug/*.kt | cut -d'"' -f2); do
  [ ${#t} -le 24 ] || fail "UPS card tag '$t': ups-report-card-$t is over 40 characters (runner refuses the file)"; done
for t in $(grep -ho 'ReportCard\.run("[a-z0-9-]*"' mltools/src/test/kotlin/com/labelrescue/mltools/debug/*.kt | grep -v Ups | cut -d'"' -f2); do
  [ ${#t} -le 28 ] || fail "Report Card tag '$t': report-card-$t is over 40 characters (runner refuses the file)"; done
if git log --format=%B FETCH_HEAD..HEAD | grep -q '\[train models\]'; then
  echo "PRE-PUSH: this push STARTS A TRAINING. Allowed only after tools/review_done.py printed TRAINING MAY START on fresh marks."
  [ "${LR_TRAIN_OK:-}" = 1 ] || fail "set LR_TRAIN_OK=1 after review_done.py said TRAINING MAY START"
fi
tasks=""
echo "$changed" | grep -q '^core/' && tasks="$tasks :core:test"
echo "$changed" | grep -q '^app/' && tasks="$tasks :app:compileDebugKotlin"
echo "$changed" | grep -q '^mltools/' && tasks="$tasks :mltools:compileTestKotlin"
if [ -n "$tasks" ]; then
  pgrep -f 'GradleWrapperMain|gradlew' >/dev/null && fail "another gradle run is going (never two at once)"
  echo "PRE-PUSH: gradle$tasks"
  ./gradlew $tasks -q 2>&1 | grep -v 'Picked up' | tail -15
  [ "${PIPESTATUS[0]}" = 0 ] || fail "gradle$tasks"
fi
echo "PRE-PUSH: OK ($(echo "$changed" | wc -l) files). Push: git push -q origin HEAD:$B"
