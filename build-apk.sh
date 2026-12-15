#!/bin/bash
# Build the signed release APK of Universal Downloader.
# Needs: JDK 17, Android SDK (platform 34 + build-tools 34.0.0), internet, curl, unzip.
# Usage: ./build-apk.sh [path-to-android-sdk]
set -euo pipefail

cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-}"
if ! command -v java >/dev/null 2>&1; then
  if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
  else
    echo "Java 17 is required. Set JAVA_HOME." >&2
    exit 1
  fi
fi

if [ $# -ge 1 ]; then
  echo "sdk.dir=$1" > local.properties
fi
if [ ! -f local.properties ] && [ -n "${ANDROID_HOME:-}" ]; then
  echo "sdk.dir=$ANDROID_HOME" > local.properties
fi

GRADLE_VERSION="8.7"
GRADLE_BIN="$(command -v gradle || true)"
WORK_DIR="${TMPDIR:-/tmp}/universal-downloader-build"
if [ -z "$GRADLE_BIN" ]; then
  GRADLE_DIR="$WORK_DIR/gradle-$GRADLE_VERSION"
  if [ ! -x "$GRADLE_DIR/bin/gradle" ]; then
    echo "Downloading Gradle $GRADLE_VERSION..."
    mkdir -p "$WORK_DIR"
    curl -fsSL -o "$WORK_DIR/gradle.zip" \
      "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
    unzip -q -o "$WORK_DIR/gradle.zip" -d "$WORK_DIR"
  fi
  GRADLE_BIN="$GRADLE_DIR/bin/gradle"
fi

"$GRADLE_BIN" --no-daemon assembleRelease "$@"
APK="app/build/outputs/apk/release/app-release.apk"
mkdir -p dist
cp "$APK" "dist/UniversalDownloader-v1.0.0.apk"
echo "APK: $(pwd)/dist/UniversalDownloader-v1.0.0.apk"
