# Development Roadmap (`airpods-connect`)

| Milestone | Status | Scope & Verification |
| :--- | :--- | :--- |
| **M0: Repo Bootstrap & OnePlus 15 Baseline** | Complete | Multi-module Gradle Kotlin DSL repo, OnePlus 15 prep scripts, CI Xposed-hygiene check. |
| **M1: Transport, Dynamic L2CAP & Multi-Device Release** | Complete (v0.3) | `HiddenApiBypass`, dynamic `L2capSocketFactory`, `AacpStreamFramer`, v2/v8 handshake, A2DP/HFP-gated `AacpSessionManager` with 3.5 s release grace timer. |
| **M2: BLE Continuity, IRK RPA Verification & Keys** | Complete (v0.3) | `BleCrypto` reversed-IRK AES-128 RPA verification, `0x0030` -> `0x0031` key fetch + Keystore persistence, passive `0x2014`/`0x2024` BLE fallback. |
| **M3: Core Controls, Pop-Up Overlays, CA Ducking & Ear Routing** | Complete (v0.3) | Animated Bottom Sheet & Dynamic Island `WindowManager` Compose overlays, `PopupTriggerEngine`, `ConversationalAwarenessDucker`, `EarDetectionRouter` with privileged speaker rerouting, expanded Pro 2 controls (`0x01`, `0x1A`, `0x1F`, `0x31`, `0x34`, `0x35`), QS tile. |
| **M4: Privileged System-App & Isolated LSPosed** | Ready for Device Test (v0.3) | `scripts/package_ksu_module.sh` bundles signed APK into `/system/priv-app/AirPodsConnect/`; `:xposed-vendorid` runtime-gated toggle & fail-open hook scaffold ready for `BTA_DmSetLocalDiRecord` symbol tuning on ColorOS 17. |
| **M5: Apple-Gated Accessibility, Hearing Aid & Multipoint** | In Progress | On-demand ATT (`0x001f`) read/write + `HearingAidCodec` ready; add multi-packet `0x0053` audiogram/iOS 27 EQ writer & Multipoint takeover pill actions. |
| **M6: Frontier R&D (Spatializer IMU & AACP Hi-Res Mic)** | Planned | `SensorDataWX` (`0x100000`, ~100 Hz) IMU decoder, Spatializer HAL latency audit, and in-app AAC-ELD (`0x58`) stereo-preserving mic capture. |
