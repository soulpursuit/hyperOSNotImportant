#!/usr/bin/env bash
# 不依赖 AGP 的最小构建脚本：aapt + javac + d8 + zipalign + apksigner。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${BUILD_TOOLS:-$SDK/build-tools/37.0.0}"
PLATFORM="${PLATFORM:-$SDK/platforms/android-37.0/android.jar}"
XPOSED_JAR="${XPOSED_JAR:-$ROOT/libs/api-82.jar}"

AAPT="$BUILD_TOOLS/aapt"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

if [[ ! -f "$PLATFORM" ]]; then
  echo "android.jar not found: $PLATFORM" >&2
  exit 1
fi
if [[ ! -f "$XPOSED_JAR" ]]; then
  echo "Xposed API jar not found: $XPOSED_JAR" >&2
  echo "Download: https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar" >&2
  exit 1
fi

MANIFEST="$ROOT/app/src/main/AndroidManifest.xml"
RES="$ROOT/app/src/main/res"
ASSETS="$ROOT/app/src/main/assets"
JAVA="$ROOT/app/src/main/java"

rm -rf "$ROOT/build"
mkdir -p "$ROOT/build/gen" "$ROOT/build/classes" "$ROOT/build/dex"

echo "[1/6] generating R.java"
"$AAPT" package -f -m -J "$ROOT/build/gen" -M "$MANIFEST" -S "$RES" -I "$PLATFORM"

echo "[2/6] compiling java"
find "$JAVA" "$ROOT/build/gen" -name '*.java' > "$ROOT/build/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 \
  -classpath "$PLATFORM:$XPOSED_JAR" \
  -d "$ROOT/build/classes" @"$ROOT/build/sources.txt"

echo "[3/6] dexing"
jar cf "$ROOT/build/classes.jar" -C "$ROOT/build/classes" .
"$D8" --lib "$PLATFORM" --min-api 34 --output "$ROOT/build/dex" \
  "$ROOT/build/classes.jar"

echo "[4/6] packaging resources and assets"
"$AAPT" package -f -M "$MANIFEST" -S "$RES" -A "$ASSETS" \
  -I "$PLATFORM" -F "$ROOT/build/unsigned.apk"
( cd "$ROOT/build/dex" && zip -q -u "$ROOT/build/unsigned.apk" classes.dex )

echo "[5/6] zipalign"
"$ZIPALIGN" -f 4 "$ROOT/build/unsigned.apk" "$ROOT/build/aligned.apk"

VERSION="$("$AAPT" dump badging "$ROOT/build/aligned.apk" 2>/dev/null \
  | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
if [[ -z "$VERSION" ]]; then
  VERSION="dev"
fi
rm -f "$ROOT/hyperOSNotImportant-${VERSION}.apk" "$ROOT/hyperOSNotImportant-${VERSION}-apk.zip"

echo "[6/6] signing"
RELEASE_PROPS="$ROOT/keystore/release.properties"
SIGN_KS=""
SIGN_ALIAS=""
SIGN_STORE_PASS=""
SIGN_KEY_PASS=""
if [[ -f "$RELEASE_PROPS" ]]; then
  SIGN_KS="$(sed -n 's/^storeFile=//p' "$RELEASE_PROPS" | head -n 1)"
  SIGN_ALIAS="$(sed -n 's/^keyAlias=//p' "$RELEASE_PROPS" | head -n 1)"
  SIGN_STORE_PASS="$(sed -n 's/^storePassword=//p' "$RELEASE_PROPS" | head -n 1)"
  SIGN_KEY_PASS="$(sed -n 's/^keyPassword=//p' "$RELEASE_PROPS" | head -n 1)"
  if [[ -n "$SIGN_KS" && "$SIGN_KS" != /* ]]; then
    SIGN_KS="$ROOT/keystore/$SIGN_KS"
  fi
fi

if [[ -n "$SIGN_KS" && -f "$SIGN_KS" && -n "$SIGN_STORE_PASS" ]]; then
  if [[ -z "$SIGN_KEY_PASS" ]]; then
    SIGN_KEY_PASS="$SIGN_STORE_PASS"
  fi
  "$APKSIGNER" sign --ks "$SIGN_KS" --ks-key-alias "$SIGN_ALIAS" \
    --ks-pass "pass:$SIGN_STORE_PASS" --key-pass "pass:$SIGN_KEY_PASS" \
    --out "$ROOT/hyperOSNotImportant-${VERSION}.apk" "$ROOT/build/aligned.apk"
  echo "signed with release key: $SIGN_KS"
else
  echo "WARNING: keystore/release.properties not found, using debug key (not for release)"
  KS="$ROOT/keystore/debug.keystore"
  mkdir -p "$ROOT/keystore"
  if [[ ! -f "$KS" ]]; then
    keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
      -storepass android -keypass android -keyalg RSA -keysize 2048 \
      -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
  fi
  "$APKSIGNER" sign --ks "$KS" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out "$ROOT/hyperOSNotImportant-${VERSION}.apk" "$ROOT/build/aligned.apk"
fi

cd "$ROOT"
rm -f "hyperOSNotImportant-${VERSION}-apk.zip"
zip -9 -q "hyperOSNotImportant-${VERSION}-apk.zip" "hyperOSNotImportant-${VERSION}.apk"

echo "done: $ROOT/hyperOSNotImportant-${VERSION}.apk"
echo "zip : $ROOT/hyperOSNotImportant-${VERSION}-apk.zip"
