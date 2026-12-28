#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
swiftc --version
find IsshoniBand Tests -name '*.swift' -print0 | xargs -0 swiftc -frontend -parse -swift-version 5
clang -std=c11 -Wall -Wextra -Werror Tools/MixerTests.c IsshoniBand/Audio/{Mixer,Capture}.c -o "$tmp/mixer" -lm
"$tmp/mixer"
clang -std=c11 -Wall -Wextra -Werror -c IsshoniBand/Library/Inflate.c -o "$tmp/zip.o"
swiftc -swift-version 5 -DDEBUG -import-objc-header Support/BandKit.h -parse-as-library \
  IsshoniBand/Core/{Timeline,TrackTiming,SongPackage,ScoreMotion}.swift \
  IsshoniBand/Audio/{AudioFocus,Calibration,Pitch,Tempo}.swift IsshoniBand/Network/{Wire,TransferFraming,Room}.swift \
  IsshoniBand/Library/{ZipStream,ZipOutput,Catalog}.swift IsshoniBand/GP/{GpModels,GpStore,GpFrame}.swift \
  IsshoniBand/Help/GuideTopic.swift Tests/GpFixture.swift Tools/{Interop,RoomSimulation,Portable}.swift "$tmp/zip.o" -lz -o "$tmp/check"
# An offline Mac can use the synthetic fixture produced on the Android
# development machine. Return the Swift archive there for the reverse check.
if [[ -n "${IB_JAVA_FIXTURE:-}" ]]; then
  "$tmp/check" "$IB_JAVA_FIXTURE" "$tmp/from-swift.zip"
  cp "$tmp/from-swift.zip" "${IB_REPORT_DIR:-Report}/Interop/swift-archive.zip"
  echo 'Reverse ZIP check pending on the Java machine'
else
  javac -encoding UTF-8 -d "$tmp" Tools/ZipContract.java
  java -cp "$tmp" ZipContract write "$tmp/from-java.zip"
  "$tmp/check" "$tmp/from-java.zip" "$tmp/from-swift.zip"
  java -cp "$tmp" ZipContract read "$tmp/from-swift.zip"
fi
