#!/usr/bin/env bash
# Check every dependency a reproduction needs before a single test runs, so a missing
# tool or a dead service fails here with its name and is never read as a finding.
#
# Usage: preflight.sh [--jdk N] [--docker] [--image NAME] [--node] [--python] [--host HOST]...
#   --jdk N       a JDK whose major version is N is on PATH (or at JAVA_HOME)
#   --docker      the Docker daemon answers
#   --image NAME  the image can be pulled or is already present
#   --node        node is on PATH
#   --python      python3 is on PATH
#   --host HOST   HTTPS to HOST answers (artifact registries, GitHub)
# Always checked: the AppMap CLI indexes an empty directory, the Java agent jar is
# present when --jdk is given, and there is disk space left.
# Prints one line per check and exits non-zero on the first failure.
set -uo pipefail

fail() { printf 'preflight FAIL  %s\n' "$*"; exit 1; }
ok()   { printf 'preflight ok    %s\n' "$*"; }

JDK=""; DOCKER=0; NODE=0; PY=0; IMAGES=(); HOSTS=()
while [ $# -gt 0 ]; do
  case $1 in
    --jdk) JDK=$2; shift 2;;
    --docker) DOCKER=1; shift;;
    --image) IMAGES+=("$2"); shift 2;;
    --node) NODE=1; shift;;
    --python) PY=1; shift;;
    --host) HOSTS+=("$2"); shift 2;;
    *) fail "unknown option $1";;
  esac
done

export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$HOME/.appmap/bin:$PATH"

command -v appmap >/dev/null || fail "appmap CLI not on PATH (install: RUNBOOK.md, Tools)"
d=$(mktemp -d); appmap index --appmap-dir "$d" >/dev/null 2>&1 || fail "appmap CLI cannot index (binary broken, not just missing)"
rm -rf "$d"; ok "appmap CLI $(appmap --version 2>/dev/null | head -1) indexes"

if [ -n "$JDK" ]; then
  command -v java >/dev/null || fail "java not on PATH and JAVA_HOME unset"
  v=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1)
  [ "$v" = "$JDK" ] || fail "JDK $JDK required, found $v at $(command -v java)"
  ok "JDK $v at $(command -v java)"
  [ -f "$HOME/.appmap/lib/java/appmap.jar" ] || fail "Java agent missing at ~/.appmap/lib/java/appmap.jar"
  ok "Java agent $(unzip -p "$HOME/.appmap/lib/java/appmap.jar" META-INF/MANIFEST.MF 2>/dev/null | sed -n 's/^Implementation-Version: //p' | tr -d '\r' | head -1)"
fi

[ $NODE = 1 ] && { command -v node >/dev/null || fail "node not on PATH (the gold-traces engine is Node)"; ok "node $(node --version)"; }
[ $PY = 1 ] && { command -v python3 >/dev/null || fail "python3 not on PATH"; ok "$(python3 --version)"; }

if [ $DOCKER = 1 ]; then
  docker info >/dev/null 2>&1 || fail "Docker daemon does not answer"
  ok "docker $(docker version --format '{{.Server.Version}}' 2>/dev/null)"
  for img in "${IMAGES[@]}"; do
    docker image inspect "$img" >/dev/null 2>&1 || docker pull -q "$img" >/dev/null 2>&1 \
      || fail "image $img not present and cannot be pulled (registry rate limit? mirror it and retag)"
    ok "image $img"
  done
fi

for h in "${HOSTS[@]}"; do
  curl -fsSI --max-time 15 "https://$h" >/dev/null 2>&1 || curl -fsS --max-time 15 -o /dev/null "https://$h" >/dev/null 2>&1 \
    || fail "cannot reach https://$h (allowlist it or configure a mirror)"
  ok "https://$h answers"
done

free_kb=$(df -Pk "$HOME" | awk 'NR==2{print $4}')
[ "$free_kb" -gt 5000000 ] || fail "under 5 GB free in $HOME"
ok "$((free_kb/1024/1024)) GB free"

printf 'preflight passed %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
