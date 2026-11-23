#!/usr/bin/env bash
# Reproduce the base/head recordings for Stirling-PDF PR #7806 from a fresh clone.
# Needs: a JDK 17 or newer to launch the Gradle wrapper (Gradle fetches the JDK 25 toolchain
# it builds with), the AppMap CLI and Java agent at ~/.appmap (RUNBOOK.md, Tools), Python 3.
# Takes about 10 minutes on a warm Gradle cache, longer the first time.
set -euo pipefail

CLONE=${CLONE:-$HOME/repos/stirling-7806-$(date +%s)}   # a path that does not exist yet
BASE=a8c597da955045b9082f6af5735e0ee8fdcba427
HEAD=ec1df15b0515be6ca0d96eac7d63b6644c332554
TEST=stirling.software.proprietary.security.service.UserAdmissionDbTest
HERE=$(cd "$(dirname "$0")" && pwd)
export JAVA_HOME=${JAVA_HOME:-$HOME/.jdks/jdk-25.0.4.1+1}
export PATH="$JAVA_HOME/bin:$HOME/.appmap/bin:$PATH"

# every dependency checked by name before anything runs, so a missing tool is never read as a finding
"$HERE/bin/preflight.sh" --jdk 25 --python

[ -e "$CLONE" ] && { echo "$CLONE exists, choose a path that does not"; exit 1; }
git clone -q --filter=blob:none https://github.com/Stirling-Tools/Stirling-PDF "$CLONE"
cd "$CLONE"
mkdir -p traces logs

record_side() { # <name> <commit>
  local side=$1 rev=$2
  git checkout -q -B "appmap-$side" "$rev"
  echo "== $side = $(git log -1 --format='%h committed %ci  %s' | cut -c1-110)"
  cp -R "$HERE/files/$side/." .
  rm -rf app/proprietary/build/appmap app/proprietary/build/test-results
  ( cd app/proprietary && STIRLING_FLAVOR=saas ../../gradlew test -Pappmap -PnoSpotless \
      -PappmapIgnoreTestFailures=true --console=plain --tests "$TEST" ) > "logs/$side-test.log" 2>&1
  grep -E "tests completed|BUILD" "logs/$side-test.log" | tail -2
  mkdir -p "traces/$side"
  cp app/proprietary/build/appmap/junit/*UserAdmissionDbTest*.appmap.json "traces/$side/"
  python3 - "$side" <<'EOF'
import json, glob, sys
import xml.etree.ElementTree as ET
side = sys.argv[1]
for f in glob.glob('app/proprietary/build/test-results/test/*UserAdmissionDbTest.xml'):
    for tc in ET.parse(f).getroot().iter('testcase'):
        fail = tc.find('failure')
        msg = ' '.join(fail.get('message', '').split())[:90] if fail is not None else ''
        print(f"  {'FAIL' if fail is not None else 'pass'}  {tc.get('name')[:-2]:60} {msg}")
for f in sorted(glob.glob(f'traces/{side}/*.json')):
    ev = json.load(open(f))['events']
    name = f.split('UserAdmissionDbTest_')[1][:-12]
    sql = [e['sql_query']['sql'].lower() for e in ev if 'sql_query' in e]
    calls = [e['method_id'] for e in ev if e['event'] == 'call' and 'method_id' in e]
    seen = [m for m in dict.fromkeys(calls) if m in ('wouldExceedLimit', 'lockForUserAdmission', 'afterCommit', 'exportDatabase')]
    print(f"  {name:55} events={len(ev):3} sql={len(sql):2} insert_users={sum(s.startswith('insert into users') for s in sql)} for_update={sum('for update' in s for s in sql)} {' '.join(seen)}")
EOF
}

record_side base "$BASE"
record_side head "$HEAD"

echo "== traces in $CLONE/traces, logs in $CLONE/logs"
echo "   compare with: appmap index --appmap-dir traces && appmap query ui --appmap-dir traces"
