#!/usr/bin/env bash
# Rebuilds the appmap-base and appmap-head branches for this case in ./repo and runs the gold
# trace comparison for both recorded subprojects. With RECORD=1 it also re-records and blesses.
set -euo pipefail
cd "$(dirname "$0")"

UPSTREAM="https://github.com/Stirling-Tools/Stirling-PDF"
BASE="ffca42e5dd41fb131f1bfcb66eb2ad63e99e89f6"
HEAD="ba6d6d420aa6729c0c2262e6f5652c844ae0ebd9"
# One gold_traces directory per recorded subproject, each relative to the repository root.
GOLD_DIRS="app/proprietary/gold_traces app/saas/gold_traces"

SKILLS="${SKILLS:-$PWD/../../skills}"
if [ ! -d "$SKILLS/appmap-review" ]; then
  git clone --depth 1 https://github.com/getappmap/skills "$SKILLS"
fi
APPMAP="${APPMAP:-$HOME/.appmap/bin/appmap}"
if ! command -v "$APPMAP" >/dev/null 2>&1 && ! command -v appmap >/dev/null 2>&1; then
  echo "AppMap CLI not found. Install the AppMap IDE extension (it installs ~/.appmap/bin/appmap)" >&2
  echo "or put 'appmap' on PATH, then run again." >&2
  exit 1
fi

if [ ! -d repo/.git ]; then
  # Blobless clone: the repository is large and only two commits are needed.
  git clone --filter=blob:none "$UPSTREAM" repo
fi
cd repo

apply() {  # branch  upstream-sha  files-subdir
  git checkout -q -B "$1" "$2"
  cp -R "../files/$3/." .
  git add -A
  git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: recording config, tests and gold traces on $3"
}
apply appmap-base "$BASE" base
apply appmap-head "$HEAD" head

if [ "${RECORD:-0}" = "1" ]; then
  # The record command in each manifest is ../../gradlew test -Pappmap -PnoSpotless
  # -PappmapIgnoreTestFailures=true with STIRLING_FLAVOR=saas, run from the subproject directory.
  # Gradle downloads the JDK 25 toolchain it needs (foojay resolver); any JDK 17 or newer can launch
  # the wrapper. Three stage 5 tests fail on the base branch by design and one live-server entry
  # fails under the agent on both branches; see the README's tooling notes. The manifest makes the
  # test task ignore failures so the recordings are still produced.
  for b in appmap-base appmap-head; do
    git checkout -q "$b"
    for d in $GOLD_DIRS; do
      node "$SKILLS/appmap-gold-traces/assets/manage.mjs" check  --dir "$d" --record
      node "$SKILLS/appmap-gold-traces/assets/manage.mjs" update --dir "$d" --record
    done
    git add -A
    git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: re-recorded gold traces on $b" || true
  done
fi

git checkout -q appmap-head
for d in $GOLD_DIRS; do
  echo "== $d"
  node "$SKILLS/appmap-review/assets/review.mjs" compare --base appmap-base --head appmap-head --dir "$d" --workspace "/tmp/appmap-review-$(basename "$(dirname "$d")")"
  echo
done
echo "Interpret the compare output with skills/appmap-review/SKILL.md. The review that was written from it is ../REVIEW.md."
