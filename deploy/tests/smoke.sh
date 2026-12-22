#!/usr/bin/env bash
# Run on a dedicated local stack, with database migrations enabled.
set -euo pipefail
cd "$(dirname "$0")/../.."
set -a
source deploy/runtime/local.env
set +a
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 installation}"
mkdir -p deploy/runtime/checks
mvn -B -ntp clean verify
python3 -B deploy/tests/test_foundation.py
python3 -B deploy/tests/probe_tls.py
for step in platform1 platform2 gateway; do
  app=${step%[12]}
  port=19081
  if [ "$app" = platform ]; then port=19080; fi
  log="deploy/runtime/checks/$step.log"
  "$JAVA_HOME/bin/java" -jar robot-"$app"/target/robot-"$app"-0.1.0-SNAPSHOT.jar \
    --server.address=127.0.0.1 --server.port="$port" > "$log" 2>&1 &
  pid=$!
  trap 'kill "$pid" 2>/dev/null || true' EXIT
  for i in {1..50}; do
    kill -0 "$pid" || { echo "$step failed; check $log" >&2; exit 1; }
    if grep -q 'Started .*Application in' "$log" && curl -fsS "http://127.0.0.1:$port/actuator/health" 2>/dev/null | grep -q '"UP"'; then break; fi
    sleep 1
  done
  kill -0 "$pid"
  grep -q 'Started .*Application in' "$log"
  curl -fsS "http://127.0.0.1:$port/actuator/health" | grep -q '"UP"'
  for path in actuator/prometheus api/v1/devices; do
    code=$(curl -sS -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port/$path")
    echo "$step $path $code"
    test "$code" = 401
  done
  if [ "$app" = platform ]; then python3 -B deploy/tests/probe_http.py "$port"; fi
  kill "$pid"; wait "$pid" || true
  trap - EXIT
done
grep -q 'No migration necessary' deploy/runtime/checks/platform2.log
