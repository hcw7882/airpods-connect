# AirPods Connect (v0.3 — OnePlus 15 Daily-Driver Build)

Root-aware **AirPods Pro 2** driver, overlay popup, and companion app built specifically for **OnePlus 15** (Snapdragon 8 Elite Gen 5 / FastConnect 7900, OxygenOS 16 / ColorOS 17 on Android 16–17, KernelSU Next + LSPosed/ReZygisk).

## What's Fixed & Added in v0.3

1. **Multi-Device Safe AACP Lifecycle:** Gates AACP (`0x1001`) on `BluetoothA2dp` / `BluetoothHeadset` connection states with a 3.5-second release grace timer when audio profiles disconnect—so disconnecting in Bluetooth Settings actually releases the ACL link instead of stealing audio back from Mac/iPad.
2. **Firmware `9A348`+ Dual Handshake & L2CAP Stream Framer:** Supports both legacy v2 and firmware `9A348`+ v8 handshakes, uses the standard `04 00 04 00 0F 00 FF FF FE FF` notification mask, and splits coalesced/fragmented L2CAP frames cleanly via `AacpStreamFramer`.
3. **IRK RPA Ownership Verification (`BleCrypto`):** Verifies Apple `0x07` Proximity Pairing advertisements against your stored `MagicAccIRK` (reversed-byte AES-128 `ah()` check) so strangers' AirPods never hijack your battery readout or trigger pop-ups.
4. **Native Pop-Up Overlay System (`SYSTEM_ALERT_WINDOW`):**
   - **Case-Open Bottom Sheet (OnePlus / iOS Style):** Animated spring-up card with Left/Right/Case battery, charging badges, quick Noise Control chips, tap-outside/swipe dismiss, and auto-timeout.
   - **Dynamic Island Pill:** Compact top punch-hole pill for fast reconnects and listening-mode changes.
   - **Anti-Spam Trigger Engine:** Pure-JVM edge-trigger + 12 s cooldown + screen-off guard.
5. **Conversational Awareness Volume Ducking:** Automatically lowers `STREAM_MUSIC` when speech is detected and smoothly restores original volume when speech ends.
6. **Smart Ear Detection + Privileged Speaker Rerouting:** Handles single-bud and dual-bud wear, resolves Left/Right vs. Primary/Secondary mapping, and optionally suspends A2DP/HFP (while keeping AACP alive) so calls/media shift immediately to OnePlus 15 speakers when buds are removed.
7. **Full AirPods Pro 2 Controls & Complete KernelSU `priv-app` Packager:** Adds Listening Mode Cycle Mask (`0x1A`), Mic Selection (`0x01`), Case Sounds (`0x31`), Chime Volume (`0x1F`), Press Speed (`0x17`), Hold Duration (`0x18`), Sleep Detection (`0x35`), and `scripts/package_ksu_module.sh` to package the signed APK inside `/system/priv-app/AirPodsConnect/`.

## Build & Install

```bash
# 1. Disable conflicting OnePlus native AirPods overlay (reboot after)
./scripts/oneplus15_prep.sh

# 2. Run pure-JVM protocol, crypto, framer, reducer, and popup trigger tests
./gradlew :protocol-core:test :test-harness:test

# 3. Build and install debug APK onto OnePlus 15
./gradlew :app:installDebug

# 4. (Optional Root) Package flashable KernelSU Next / Magisk priv-app module
./scripts/package_ksu_module.sh
```
