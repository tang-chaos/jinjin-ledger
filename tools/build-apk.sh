#!/usr/bin/env bash
# 手工构建链：Gradle 只做 Kotlin 编译，aapt2 / d8 / apksigner 负责打包。
# Kotlin JVM 模块使用 Android SDK 工具完成打包。
set -euo pipefail

win() { cygpath -m "$1"; }

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/AppData/Local/Android/Sdk}}"
BT="$SDK/build-tools/36.0.0"
AJAR="$SDK/platforms/android-36/android.jar"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID_DIR="$ROOT/android"
BUILD="$ROOT/build/android"

for f in "$BT/aapt2.exe" "$BT/d8.bat" "$BT/apksigner.bat" "$AJAR"; do
  [ -e "$f" ] || { echo "MISSING: $f"; exit 1; }
done

echo "==> clean"
rm -rf "$BUILD"
mkdir -p "$BUILD/res" "$BUILD/dex" "$ROOT/deliver"

echo "==> aapt2 compile"
"$BT/aapt2.exe" compile --dir "$ANDROID_DIR/res" -o "$BUILD/res/res.zip"

echo "==> aapt2 link"
"$BT/aapt2.exe" link \
  -o "$BUILD/base.apk" \
  -I "$AJAR" \
  --manifest "$ANDROID_DIR/AndroidManifest.xml" \
  -R "$BUILD/res/res.zip" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --version-code 42 \
  --version-name 0.15.2 \
  --auto-add-overlay

echo "==> kotlin compile (via gradle)"
"$ROOT/gradlew" :android-app:fatJar --console=plain -q
APP_JAR="$ROOT/android-app/build/fat/app-classes.jar"
[ -f "$APP_JAR" ] || { echo "MISSING: $APP_JAR"; exit 1; }

echo "==> d8"
"$BT/d8.bat" --lib "$AJAR" --min-api 26 --output "$(win "$BUILD/dex")" "$(win "$APP_JAR")"

echo "==> package dex"
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
(cd "$BUILD/dex" && jar uf "$(win "$BUILD/unsigned.apk")" classes.dex)

echo "==> zipalign"
"$BT/zipalign.exe" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "==> sign"
KS="$ROOT/build/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
    -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$ROOT/deliver/flowledger-debug.apk" "$BUILD/aligned.apk"

echo "==> done"
ls -lh "$ROOT/deliver/flowledger-debug.apk"
"$BT/aapt2.exe" dump badging "$ROOT/deliver/flowledger-debug.apk" 2>/dev/null | head -4
