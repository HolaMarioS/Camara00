#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/camarafull-android"
export JAVA_HOME="${JAVA_HOME:-/home/user/jdk17}"
export ANDROID_HOME="${ANDROID_HOME:-/home/user/android-sdk}"
GRADLE="${GRADLE:-/home/user/gradle-8.7/bin/gradle}"
BT="$ANDROID_HOME/build-tools/34.0.0"
KS="${KEYSTORE_PATH:-yilocal-release.jks}"
KS_PASS="${KEYSTORE_PASSWORD:-yilocal2026}"
KEY_ALIAS="${KEY_ALIAS:-yilocal}"
KEY_PASS="${KEY_PASSWORD:-yilocal2026}"

if [ ! -f "$KS" ]; then
  echo "Falta la keystore $KS (usa KEYSTORE_PATH=/ruta/a/keystore.jks)" >&2
  exit 1
fi

"$GRADLE" --no-daemon testDebugUnitTest assembleRelease
mkdir -p build-dist
"$BT/zipalign" -f 4 app/build/outputs/apk/release/app-release.apk build-dist/app-release-aligned.apk
"$BT/apksigner" sign \
  --min-sdk-version 23 \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled false \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" --ks-key-alias "$KEY_ALIAS" \
  --out build-dist/CamaraFull-1.0.0.apk build-dist/app-release-aligned.apk
"$BT/apksigner" verify --verbose --min-sdk-version 23 build-dist/CamaraFull-1.0.0.apk
cp build-dist/CamaraFull-1.0.0.apk ../
echo "APK listo: ../CamaraFull-1.0.0.apk"
