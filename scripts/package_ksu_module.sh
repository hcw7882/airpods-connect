#!/usr/bin/env bash
set -euo pipefail

VARIANT="${1:-debug}"
if [ "$VARIANT" = "release" ]; then
  ./gradlew :app:assembleRelease
  APK_PATH="app/build/outputs/apk/release/app-release.apk"
else
  ./gradlew :app:assembleDebug
  APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
fi

if [ ! -f "$APK_PATH" ]; then
  echo "ERROR: APK not found at $APK_PATH"
  exit 1
fi

STAGE_DIR="build/ksu-stage"
OUT_ZIP="build/airpods-connect-ksu-v0.5.1-${VARIANT}.zip"

rm -rf "$STAGE_DIR" "$OUT_ZIP"
mkdir -p "$STAGE_DIR/system/priv-app/AirPodsConnect"
cp -R ksu-systemapp/* "$STAGE_DIR/"
cp "$APK_PATH" "$STAGE_DIR/system/priv-app/AirPodsConnect/AirPodsConnect.apk"

(cd "$STAGE_DIR" && zip -r "../../$OUT_ZIP" .)
echo "Packaged flashable KernelSU/Magisk module: $OUT_ZIP"
