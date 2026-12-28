#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
swiftc --version
find IsshoniBand Tests -name '*.swift' -print0 | xargs -0 swiftc -frontend -parse -swift-version 5
clang -std=c11 -Wall -Wextra -Werror Tools/MixerTests.c IsshoniBand/Audio/Mixer.c -o "$tmp/mixer" -lm
"$tmp/mixer"
clang -std=c11 -Wall -Wextra -Werror -c IsshoniBand/Library/Inflate.c -o "$tmp/zip.o"
swiftc -swift-version 5 -import-objc-header Support/BandKit.h -parse-as-library \
  IsshoniBand/Core/{Timeline,TrackTiming,SongPackage,ScoreMotion}.swift \
  IsshoniBand/Audio/{Calibration,Pitch,Tempo}.swift IsshoniBand/Network/{Wire,TransferFraming}.swift \
  IsshoniBand/Library/{ZipStream,ZipOutput,Catalog}.swift IsshoniBand/GP/{GpModels,GpStore,GpFrame}.swift \
  IsshoniBand/Help/GuideTopic.swift Tests/GpFixture.swift Tools/Portable.swift "$tmp/zip.o" -lz -o "$tmp/check"
javac -encoding UTF-8 -d "$tmp" Tools/ZipContract.java
java -cp "$tmp" ZipContract write "$tmp/from-java.zip"
"$tmp/check" "$tmp/from-java.zip" "$tmp/from-swift.zip"
java -cp "$tmp" ZipContract read "$tmp/from-swift.zip"
