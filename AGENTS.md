# Agent Operating Guidelines (Codex & Antigravity)

## 1. Multi-Agent Role Topology
- **Protocol & Codec Agent (`protocol-core/`):** Pure Kotlin/Rust only — zero `android.*` imports. Owns `AacpCodec`, `AacpStreamFramer`, `BleCrypto`, `BleContinuityParser`, `HearingAidCodec`, `StateReducer`, and `PopupTriggerEngine`.
- **Android Transport & UI Agent (`app/`):** Zero Xposed dependencies or `META-INF/xposed/` assets. Owns `L2capSocketFactory`, `AacpSessionManager`, `AttOnDemandClient`, `BleContinuityScanner`, `EarDetectionRouter`, `ConversationalAwarenessDucker`, `PopupOverlayManager`, `AirPodsForegroundService`, `AirPodsQuickSettingsTile`, and Compose M3 UI.
- **Root & System Integration Agent (`ksu-systemapp/`, `xposed-vendorid/`):** Never add legacy Fluoride L2CAP flow-control hooks. Gate all hooks behind a persisted runtime switch and fail open on symbol mismatch.
- **Verification & Trace Agent (`test-harness/`, `scripts/`, `.github/`):** Maintain golden packet/crypto/popup tests, CI hygiene checks, KernelSU module packager, and OnePlus 15 ADB smoke scripts.

## 2. Non-Negotiable Invariants
1. No legacy Fluoride L2CAP binary patching on OnePlus 15.
2. Check `OplusConflictDetector` (`com.android.bluetooth.oplus.overlay`) first on PSM `0x1001` failures.
3. Zero `META-INF/xposed/` entries in `:app` (CI enforced).
4. Never hold L2CAP PSM `0x001f` open permanently (bounded <= 5000 ms on-demand transactions).
5. Confirmation-driven state only — never mutate feature state optimistically on write.
6. Auto-send `0x34 = 0x01` (Allow Off Option) before `ListeningMode.OFF` (`0x0D = 0x01`).
7. Always gate AACP release on A2DP/HFP disconnection (with ear-routing internal-suspension bypass) so AirPods never steal audio from other devices.
8. Run `./gradlew :protocol-core:test :test-harness:test` before completing any PR.
