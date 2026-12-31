#!/bin/bash
# UI tests of the finished app on the iOS simulator against the mock PS4, both on this Mac. This is NOT a PS4 test.
#   ios/test.sh [simulator name]
# Screenshots and logs go to ios/build.
set -euo pipefail
cd "$(dirname "$0")"
DESTINATION="platform=iOS Simulator,name=${1:-iPhone 16},OS=latest"
PORT=7440
OUT="$PWD/build"
mkdir -p "$OUT/screenshots"

# Built first: the app build runs Gradle too, and two Gradle builds would wait for each other.
xcodebuild build-for-testing -quiet -project SmartCheat.xcodeproj -scheme SmartCheat -destination "$DESTINATION" -derivedDataPath "$OUT/derived"
(cd ../android && ./gradlew -q :mockserver:jvmMainClasses)

rm -f "$OUT/mock.in"; mkfifo "$OUT/mock.in"
(cd ../android && ./gradlew -q :mockserver:run --args="$PORT 127.0.0.1" < "$OUT/mock.in" > "$OUT/mock.log" 2>&1) &
exec 3> "$OUT/mock.in"
trap 'echo quit >&3 || true; exec 3>&-; wait || true' EXIT
for _ in $(seq 60); do grep -q listening "$OUT/mock.log" && break; sleep 1; done
grep listening "$OUT/mock.log"

# A clean start: the app keeps its tabs and address lists.
xcrun simctl uninstall booted com.ps4smartcheat.app 2>/dev/null || true

TEST_RUNNER_MOCK_PORT=$PORT TEST_RUNNER_SCREENSHOTS="$OUT/screenshots" \
  xcodebuild test-without-building -project SmartCheat.xcodeproj -scheme SmartCheat -destination "$DESTINATION" \
  -derivedDataPath "$OUT/derived" -resultBundlePath "$OUT/result-$(date +%s).xcresult"

# The write made by the app must be in the memory of the mock, not only on the screen.
echo show >&3
for _ in $(seq 10); do grep -q "^coins=" "$OUT/mock.log" && break; sleep 1; done
grep "^coins=99999" "$OUT/mock.log"
