# Architecture Decision Records (ADRs)

## ADR-001: Clean-Room Permissive Architecture (Track B)
- **Status:** Active
- **Decision:** Keep `:protocol-core` and `:app` clean-room Kotlin under MIT/Apache-2.0 compatible architecture. Study public protocol docs and open-source findings without copying GPL-3.0 source code.

## ADR-002: Zero Legacy Fluoride L2CAP Patching on OnePlus 15
- **Status:** Accepted
- **Decision:** OxygenOS 16 / ColorOS 17 include the Fluoride L2CAP flow-control fix (Google Issue #371713238). Never patch `libbluetooth_jni.so` or hook `l2c_fcr_chk_chan_modes`. Resolve contention solely by disabling `com.android.bluetooth.oplus.overlay`.

## ADR-003: Strict Xposed Metadata Isolation
- **Status:** Accepted
- **Decision:** Never include Xposed dependencies or `META-INF/xposed/` entries inside `:app`. Keep optional `0x004C` VendorID spoofing isolated in `:xposed-vendorid` (verified in CI).

## ADR-004: A2DP/HFP-Gated AACP Release
- **Status:** Accepted
- **Decision:** Closing A2DP and HFP without closing AACP keeps the BR/EDR ACL link pinned and causes AirPods to steal audio back from Apple devices ~40 seconds later. Always release AACP after a 3.5-second grace period when both A2DP and HFP disconnect (unless ear-detection speaker rerouting initiated the suspension).
