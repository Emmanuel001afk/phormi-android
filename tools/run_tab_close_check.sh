#!/usr/bin/env bash
set -o pipefail
if [ "$1" = build ]; then
  log=/tmp/tab-close-build.log
  args=(:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest)
else
  log=/tmp/tab-close-android.log
  args=(:app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.uong.phormi.PhormiTabCloseBehaviorTest,com.uong.phormi.TabOverviewSmokeTest,com.uong.phormi.BrowserKeyboardSmokeTest')
fi
for attempt in 1 2 3; do
  gradle "${args[@]}" --no-daemon --stacktrace 2>&1 | tee "$log" && exit 0
  if [ "$attempt" -eq 3 ] || ! grep -q 'Received status code 429' "$log"; then exit 1; fi
  sleep 45
done
