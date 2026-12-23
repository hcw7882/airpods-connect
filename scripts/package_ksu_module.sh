#!/usr/bin/env bash
set -euo pipefail

VARIANT="${1:-debug}"
if [ "$VARIANT" = "release" ]; then
  ./gradlew :app:assembleRelease
  if [ -f "app/build/outputs/apk/release/app-release.apk" ]; then
    APK_PATH="app/build/outputs/apk/release/app-release.apk"
  elif [ -f "app/build/outputs/apk/release/app-release-unsigned.apk" ]; then
    echo "ERROR: Found only unsigned release APK (app-release-unsigned.apk)."
    echo "Configure keystore.properties (see keystore.properties.example) and re-run ./scripts/package_ksu_module.sh release."
    exit 1
  else
    echo "ERROR: Signed release APK not found under app/build/outputs/apk/release/"
    exit 1
  fi
else
  ./gradlew :app:assembleDebug
  APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
fi

if [ ! -f "$APK_PATH" ]; then
  echo "ERROR: APK not found at $APK_PATH"
  exit 1
fi

STAGE_DIR="build/ksu-stage"
OUT_ZIP="build/airpods-connect-ksu-v0.6.1-${VARIANT}.zip"

rm -rf "$STAGE_DIR" "$OUT_ZIP"
mkdir -p "$STAGE_DIR/system/priv-app/AirPodsConnect"
cp -R ksu-systemapp/* "$STAGE_DIR/"
cp "$APK_PATH" "$STAGE_DIR/system/priv-app/AirPodsConnect/AirPodsConnect.apk"
chmod 755 "$STAGE_DIR/post-fs-data.sh"

(cd "$STAGE_DIR" && zip -r "../../$OUT_ZIP" .)
echo "Packaged KernelSU/Magisk module: $OUT_ZIP"
