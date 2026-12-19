#!/usr/bin/env bash
set -o pipefail
adb push /tmp/phormi-public-profiles.txt /data/local/tmp/phormi-public-profiles.txt
for attempt in 1 2 3; do
  set +e
  gradle :app:connectedDebugAndroidTest --no-daemon --stacktrace -Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.PublicVpnGateTest 2>&1 | tee /tmp/phormi-device-tests.log
  result=${PIPESTATUS[0]}
  set -e
  if [ "$result" -eq 0 ]; then exit 0; fi
  if [ "$attempt" -eq 3 ] || ! grep -q 'Received status code 429' /tmp/phormi-device-tests.log; then exit "$result"; fi
  echo "Maven rate-limited dependency downloads; retrying (attempt $attempt)."
  sleep 30
done
