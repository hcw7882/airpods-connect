# AirPods Connect (v0.6.0 — OnePlus 15 Daily-Driver Build)

Root-aware **AirPods Pro 2** driver, Fast Pair / overlay popup, and companion suite built specifically for **OnePlus 15** (Snapdragon 8 Elite Gen 5 / FastConnect 7900, OxygenOS 16 / ColorOS 17 on Android 16–17, KernelSU Next).

## What's New in v0.6.0

1. **Live OnePlus 15 Protocol Fixes:**
   - Full `FF FF FF FF` notification subscription mask (`0x000F`).
   - Fixed `decodeBattery()` + `StateReducer` so disconnected slots (`status == 0x04`), `0x7F`, and `> 100` render as `--` (`null`) and explicitly clear stale percentages instead of showing `0%`.
   - Smart `bluetooth.device_id.vendor_id` detection: defaults to `LEGACY_V2` (`v2` + `0x004D` + `FF FF FF FF`) when `0x004C` is inactive; in `AUTO` with `0x004C` active, tries `v8` (`9A348+`) first and falls back to `v2` + `0x004D` + `FF FF FF FF` automatically after a 3-second silent-RX timeout.
   - Logs `[RX-RAW]` trace lines when `input.read()` returns bytes not yet emitted by `AacpStreamFramer`.
   - Startup `BluetoothProfile.A2DP` & `HEADSET` proxy sync so Software Auto-Handoff Idle Hand-Back arms immediately when AirPods are already connected at launch.
2. **KernelSU Next `resetprop` Apple VendorID `0x004C` (No LSPosed Needed on OnePlus 15):**
   - ColorOS 17 reads `bluetooth.device_id.*` sysprops natively inside `oplus_btif_device_identification.cc`.
   - `:ksu-systemapp` installs `AirPodsConnect.apk` to `/system/priv-app/AirPodsConnect/` (`BLUETOOTH_PRIVILEGED`, `MODIFY_PHONE_STATE`) **and** ships a runtime-gated `post-fs-data.sh` that applies `resetprop bluetooth.device_id.vendor_id 0x004C` only when `/data/local/tmp/airpods_connect_spoof_004c` exists.
   - `:xposed-vendorid` stays in the workspace strictly as an optional legacy fallback for non-OPlus ROMs.
3. **R8 Minification & Persistent Local Release Signing:**
   - `release` builds enable `isMinifyEnabled = true` and `isShrinkResources = true` with reflection/Glance keep rules in `app/proguard-rules.pro`.
   - Reads gitignored `keystore.properties` (see `keystore.properties.example`) so local updates can install cleanly over `/system/priv-app/`.
4. **Phase 3 Hearing Aid & Customized Transparency (`0x0053` + On-Demand ATT `0x001f`):**
   - Pure-JVM `HearingAidCodec` supporting 107B Hearing Aid audiogram packets (`ATT 0x002A`, ignoring 125/750 Hz and interpolating missing interior bands), 140B `0x0053` Headphone Accommodation packets, `ATT 0x0018` Customized Transparency (+ Conversation Boost `00 00 80 3F`), `ATT 0x001B` Loud Sound Reduction, and `0x2C`/`0x2F`/`0x33` control commands.

## Build, Test & OnePlus 15 Setup

```bash
# 1. Disable conflicting OnePlus native AirPods overlay (reboot after)
./scripts/oneplus15_prep.sh

# 2. Run pure-JVM protocol, crypto, framer, reducer, auto-handoff, and 0x0053 tests
./gradlew :protocol-core:test :test-harness:test

# 3. Build and install debug APK onto OnePlus 15
./gradlew :app:installDebug
```

## Persistent Local Release Signing & KernelSU Next Module (3 Commands)

Keep your keystore local and gitignored so future upgrades keep the same signing identity over `/system/priv-app/`:

```bash
# 1. Generate a persistent release keystore (once)
mkdir -p keystore && keytool -genkeypair -v -keystore keystore/airpods-connect-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias airpods-connect

# 2. Create gitignored keystore.properties from template and fill in your passwords
cp keystore.properties.example keystore.properties

# 3. Build signed R8 release APK & flashable KernelSU Next / Magisk module zip
./scripts/package_ksu_module.sh release
```

Toggle Apple VendorID `0x004C` at runtime in Termux (requires KernelSU Next module flashed):

```bash
# Enable 0x004C Multipoint / ATT access
su -c 'touch /data/local/tmp/airpods_connect_spoof_004c && reboot'

# Revert to stock 0x001D
su -c 'rm -f /data/local/tmp/airpods_connect_spoof_004c && reboot'
```
