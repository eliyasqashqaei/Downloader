#!/bin/sh
# Gradle-less Android APK build (no real android.jar available):
#   aapt2 links against a self-built framework.apk (package android, id 0x01)
#   javac/d8 compile against hand-written android.* stub sources
set -eu

PROJECT=${1:-.}
cd "$PROJECT"

MIN_SDK=${MIN_SDK:-21}
TARGET_SDK=${TARGET_SDK:-34}
VERSION_CODE=${VERSION_CODE:-1}
VERSION_NAME=${VERSION_NAME:-1.0}
KEYSTORE=${KEYSTORE:-$HOME/.android/debug.keystore}
KS_ALIAS=${KS_ALIAS:-androiddebugkey}
KS_PASS=${KS_PASS:-android}
FRAMEWORK_APK=${FRAMEWORK_APK:-/system/framework/framework-res.apk}
STUB_JAR=${STUB_JAR:-build/stub.jar}
export KS_PASS

fail() { echo "build-apk: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || fail "$1 is not installed."; }

for tool in aapt2 javac jar d8 apksigner keytool javac; do need "$tool"; done
[ -f AndroidManifest.xml ] || fail "AndroidManifest.xml not found in $(pwd)"
[ -f "$FRAMEWORK_APK" ] || fail "framework.apk not found ($FRAMEWORK_APK). Build it first from fw/."
[ -d stubsrc ] || fail "stubsrc/ not found (android.* stub sources)."

rm -rf build
mkdir -p build/classes build/dex build/gen build/stubclasses

# --- 1. android.* stubs (compile-time only; real framework classes run on device) ---
find stubsrc -name '*.java' > build/stubsrc.txt
javac -source 8 -target 8 -d build/stubclasses @build/stubsrc.txt
jar cf "$STUB_JAR" -C build/stubclasses .

# --- 2. app resources + manifest ---
LINK_INPUTS=""
if [ -d res ] && [ -n "$(ls -A res 2>/dev/null)" ]; then
    aapt2 compile --dir res -o build/res.zip
    LINK_INPUTS="build/res.zip"
fi
ASSET_ARGS=""
[ -d assets ] && ASSET_ARGS="-A assets"

aapt2 link --warn-manifest-validation -I "$FRAMEWORK_APK" --manifest AndroidManifest.xml $ASSET_ARGS \
    --java build/gen --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -o build/base.apk $LINK_INPUTS

# --- 3. compile app java against stubs ---
find src build/gen -name '*.java' > build/sources.txt
[ -s build/sources.txt ] || fail "no .java sources under src/"
javac -source 8 -target 8 -cp "$STUB_JAR" -Xlint:-options \
    -d build/classes @build/sources.txt

# --- 4. dex ---
jar cf build/classes.jar -C build/classes .
d8 --min-api "$MIN_SDK" --lib "$STUB_JAR" --output build/dex build/classes.jar

# --- 5. assemble + sign ---
cp build/base.apk build/unsigned.apk
for dex in build/dex/classes*.dex; do
    jar --update --file build/unsigned.apk -C build/dex "$(basename "$dex")"
done

if [ ! -f "$KEYSTORE" ]; then
    [ "$KEYSTORE" = "$HOME/.android/debug.keystore" ] || fail "keystore $KEYSTORE does not exist"
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi

PACKAGE=$(sed -n 's/.*package="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)
OUT="build/$PACKAGE.apk"
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" \
    --ks-pass env:KS_PASS --key-pass env:KS_PASS --out "$OUT" build/unsigned.apk
apksigner verify "$OUT"

echo "APK: $(pwd)/$OUT"
echo "Package: $PACKAGE"
