#!/bin/bash
# A simulator build only. No distribution profile, private keys or upload.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p Report
xcodebuild -version
xcrun clang -std=c11 -Wall -Wextra -Werror Tools/MixerTests.c IsshoniBand/Audio/Mixer.c -o "${RUNNER_TEMP:-/tmp}/mixer-test"
"${RUNNER_TEMP:-/tmp}/mixer-test"
# The image default Xcode matches its installed runtimes.
xcodebuild -project IsshoniBand.xcodeproj -scheme IsshoniBand -configuration Debug \
  -destination "generic/platform=iOS Simulator" -derivedDataPath DerivedData \
  -disableAutomaticPackageResolution build-for-testing 2>&1 | tee Report/compile.txt
device=$(xcrun simctl list -j devices available | python3 -c '
import json,sys
runs=json.load(sys.stdin)["devices"]
choices=[(tuple(map(int,k.split("iOS-")[1].split("-"))), "Pro" in d["name"], d["name"],d["udid"]) for k,ds in runs.items() if "iOS-" in k for d in ds if d["name"].startswith("iPhone")]
print(max(choices)[-1])')
echo "Selected simulator $device"
xcrun simctl bootstatus "$device" -b
xcode=(xcodebuild -project IsshoniBand.xcodeproj -scheme IsshoniBand -configuration Debug
       -destination "platform=iOS Simulator,id=$device" -derivedDataPath DerivedData
       -parallel-testing-enabled NO -disableAutomaticPackageResolution)
result=0
"${xcode[@]}" test 2>&1 | tee Report/build.txt || result=$?
container=$(xcrun simctl get_app_container "$device" com.isshoniband.ios data) || exit 1
if [ -d "$container/Documents/Snapshots" ]; then
  cp -R "$container/Documents/Snapshots" Report/
fi
xcrun simctl launch --terminate-running-process "$device" com.isshoniband.ios
sleep 3
xcrun simctl io "$device" screenshot Report/home.png
exit "$result"
