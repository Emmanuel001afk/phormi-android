#!/usr/bin/env bash
set -o pipefail
for attempt in 1 2 3; do
  gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.PhormiGhostStartupTest --no-daemon --stacktrace 2>&1 | tee /tmp/ghost-android.log && exit 0
  if [ "$attempt" -eq 3 ] || ! grep -q 'Received status code 429' /tmp/ghost-android.log; then exit 1; fi
  sleep 45
done
