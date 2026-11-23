#!/usr/bin/env bash
# Rebuilds the appmap-base and appmap-head branches for this case in ./repo and runs the gold
# trace comparison for the recorded subproject. With RECORD=1 it also re-records and blesses.
set -euo pipefail
cd "$(dirname "$0")"

UPSTREAM="https://github.com/Stirling-Tools/Stirling-PDF"
BASE="02337baa9d8b112f2b9ac938a772578f217ca57c"
HEAD="a8c6a902a72a32b71f82582ae7160309ae15bd15"
GOLD_DIRS="app/proprietary/gold_traces"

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
  # Blobless clone: the repository is large and only two commits are needed. An ordinary clone,
  # not a worktree: the agent collects no git metadata inside a linked worktree.
  git clone --filter=blob:none "$UPSTREAM" repo
fi
cd repo
# The pull request is merged, so both commits are reachable from main; the explicit fetch keeps
# this working if the branch is ever re-pointed.
git fetch -q origin pull/8031/head || true

apply() {  # branch  upstream-sha  files-subdir
  git checkout -q -B "$1" "$2"
  cp -R "../files/$3/." .
  git add -A
  git -c user.name=goldtrace -c user.email=goldtrace@example.invalid commit -q -m "appmap: recording config, test and gold traces on $3"
}
apply appmap-base "$BASE" base
apply appmap-head "$HEAD" head

if [ "${RECORD:-0}" = "1" ]; then
  # The record command in the manifest is ../../gradlew test -Pappmap -PnoSpotless
  # -PappmapIgnoreTestFailures=true, run from the subproject directory. Gradle downloads the JDK 25
  # toolchain it needs (foojay resolver); any JDK 17 or newer can launch the wrapper. The stage 5
  # tests need a container runtime for Postgres. Three of the four fail on appmap-base by design,
  # which is why the test task ignores failures.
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
