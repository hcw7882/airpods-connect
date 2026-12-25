package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM diagnostic summary and trace sanitizer for one-tap clipboard export.
 * Zero android.* imports.
 */
object DebugTraceFormatter {
    private val MAC_REGEX = Regex("""\b([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}\b""")

    fun redactBluetoothMacs(input: String): String =
        MAC_REGEX.replace(input) { match -> "${match.groupValues[1]}:**:**:**" }

    fun sanitizeTraceHex(summary: String, hex: String): String {
        val trimmedUpper = hex.trim().uppercase()
        return if (
            summary.contains("KeysReceived", ignoreCase = true) ||
            summary.contains("IRK", ignoreCase = true) && trimmedUpper.length >= 32 ||
            summary.contains("ENC", ignoreCase = true) && trimmedUpper.length >= 32 ||
            trimmedUpper.startsWith("04 00 04 00 31 00")
        ) {
            "<REDACTED_MAGIC_KEYS>"
        } else {
            redactBluetoothMacs(hex)
        }
    }

    fun formatDiagnosticSummary(
        appVersion: String,
        deviceSummary: String,
        overlayStatus: String,
        ignoringBatteryOptimizations: Boolean,
        canDrawOverlays: Boolean,
        hasBluetoothPrivileged: Boolean,
        vendorIdHelperSummary: String,
        state: AirPodsState,
        traces: List<TraceEntry>,
        maxTraces: Int = 30,
    ): String {
        val lines = mutableListOf<String>()
        val bleMode = if (state.preferences.bleAutoConnectEnabled) {
            state.preferences.bleAutoConnectTriggerMode.name
        } else {
            "OFF"
        }
        val safeBleResult = state.bleLastAutoConnectResult?.let(::redactBluetoothMacs) ?: "none"

        lines += "=== AirPods Connect Debug Trace ==="
        lines += "App Version: $appVersion"
        lines += "Device: $deviceSummary"
        lines += "OPlus Overlay: $overlayStatus"
        lines += "Permissions: batteryOptIgnored=$ignoringBatteryOptimizations, canDrawOverlays=$canDrawOverlays, bluetoothPrivileged=$hasBluetoothPrivileged"
        lines += "VendorID Helper: $vendorIdHelperSummary"
        lines += "BLE Auto-Connect: bleAutoConnect=$bleMode, bleScannerState=${state.bleScannerState.name}, bleWakeMatches=${state.bleWakeMatches}, bleLastResult=$safeBleResult"
        lines += "State: service=${state.serviceRunning}, a2dp=${state.a2dpConnected}, hfp=${state.hfpConnected}, aacp=${state.isAacpConnected} (${state.connectionSource})"
        lines += "Handshake Profile: ${state.preferences.handshakeProfile.label}"
        lines += "Firmware: ${state.firmwareVersion ?: "unknown"}"
        lines += "Keys Stored: ${state.hasStoredKeys} | Multipoint: ${state.multipointState.label} (${state.connectedPeerCount} peer(s))"
        lines += "Active MAC: ${state.macAddress?.let(::redactBluetoothMacs) ?: "none"}"
        lines += "Last Error: ${state.lastError?.let(::redactBluetoothMacs) ?: "none"}"
        lines += "--- Recent Traces (${traces.take(maxTraces).size}/${traces.size}) ---"
        val recent = traces.take(maxTraces)
        if (recent.isEmpty()) {
            lines += "(none)"
        } else {
            for (t in recent) {
                val safeSummary = redactBluetoothMacs(t.summary)
                val safeHex = sanitizeTraceHex(t.summary, t.hex)
                lines += "[${t.timestampMs}] [${t.direction}] $safeSummary: $safeHex"
            }
        }
        return lines.joinToString("\n")
    }
}
