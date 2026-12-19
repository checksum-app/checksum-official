#!/usr/bin/env bash
# Packs Checksum's ONNX Runtime build into an AAR in ./maven, from the native libraries that
# build.py made for each ABI and the Java API compiled here. (ONNX Runtime's own packaging step
# uses Android Gradle Plugin 7.4, which fails with current JDKs.)
#
# usage: make_aar.sh <onnxruntime source dir> <build dir holding <abi>/Release> <android.jar> [jdk]
#   e.g. make_aar.sh D:/ort D:/ortb/intermediates ~/Android/Sdk/platforms/android-34/android.jar
set -euo pipefail
SRC=$1; BUILD=$2; ANDROID_JAR=$3; JDK=${4:-${JAVA_HOME:-}}; CONFIG=${CONFIG:-Release}
JAVAC=${JDK:+$JDK/bin/}javac; JAR=${JDK:+$JDK/bin/}jar
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$HERE/maven/app/dac/thirdparty/onnxruntime-android/1.32.0-checksum
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# the Java API: the common sources plus the Android ones (no telemetry bridge)
find "$SRC/java/src/main/java" "$SRC/java/src/main/android" -name '*.java' > "$WORK/sources.txt"
mkdir -p "$WORK/classes" "$WORK/aar"
"$JAVAC" --release 8 -nowarn -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$WORK/classes" @"$WORK/sources.txt" 2>&1 | grep -v "^warning: \[options\]" || true
(cd "$WORK/classes" && "$JAR" cf "$WORK/aar/classes.jar" .)

cp "$SRC/java/src/main/AndroidManifest.xml" "$WORK/aar/AndroidManifest.xml"
sed -i 's#<manifest #<manifest package="ai.onnxruntime" #' "$WORK/aar/AndroidManifest.xml"
: > "$WORK/aar/R.txt"
for abi in arm64-v8a x86_64; do
  d=$BUILD/$abi/$CONFIG
  [ -f "$d/libonnxruntime.so" ] || { echo "skipping $abi: not built"; continue; }
  mkdir -p "$WORK/aar/jni/$abi"
  cp "$d/libonnxruntime.so" "$d/libonnxruntime4j_jni.so" "$WORK/aar/jni/$abi/"
done

mkdir -p "$OUT"
(cd "$WORK/aar" && "$JAR" cfM "$OUT/onnxruntime-android-1.32.0-checksum.aar" .)
ls -la "$OUT"
