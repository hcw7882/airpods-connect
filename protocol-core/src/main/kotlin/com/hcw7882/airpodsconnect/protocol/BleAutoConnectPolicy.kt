package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM rate-limiting and suppression policy for IRK-verified BLE background auto-connect:
 * - 25-second cooldown between auto-connect triggers
 * - 60-second base exponential backoff after 2 consecutive failed connect attempts (reset on state transition or absence)
 * - 5-minute manual-disconnect suppression window (reset immediately after >15 s BLE absence + wake)
 * Zero android.* imports.
 */
class BleAutoConnectPolicy(
    private val cooldownMs: Long = 25_000L,
    private val backoffBaseMs: Long = 60_000L,
    private val failureThreshold: Int = 2,
    private val manualDisconnectSuppressionMs: Long = 300_000L,
    private val absenceResetMs: Long = 15_000L,
) {
    enum class SkipReason {
        DISABLED,
        ALREADY_CONNECTED,
        NOT_AWAKE,
        MANUAL_DISCONNECT_SUPPRESSED,
        COOLDOWN_ACTIVE,
        FAILURE_BACKOFF_ACTIVE,
    }

    sealed interface Decision {
        data object TriggerConnect : Decision
        data class Skip(val reason: SkipReason) : Decision
    }

    private var lastTriggerMs: Long = 0L
    private var lastSeenBleMs: Long? = null
    private var manualDisconnectAtMs: Long? = null
    private var consecutiveFailures: Int = 0
    private var backoffUntilMs: Long = 0L
    private var lastAwakeState: Boolean = false

    fun onManualDisconnect(nowMs: Long) {
        manualDisconnectAtMs = nowMs
        lastSeenBleMs = nowMs
        consecutiveFailures = 0
        backoffUntilMs = 0L
    }

    fun onConnected(nowMs: Long) {
        manualDisconnectAtMs = null
        consecutiveFailures = 0
        backoffUntilMs = 0L
        lastAwakeState = false
        lastSeenBleMs = nowMs
    }

    fun onConnectAttemptFailed(nowMs: Long) {
        consecutiveFailures += 1
        if (consecutiveFailures >= failureThreshold) {
            val shift = (consecutiveFailures - failureThreshold).coerceAtMost(2)
            val duration = (backoffBaseMs shl shift).coerceAtMost(240_000L)
            backoffUntilMs = nowMs + duration
        }
    }

    fun isManuallySuppressed(nowMs: Long): Boolean {
        val disconnectedAt = manualDisconnectAtMs ?: return false
        return (nowMs - disconnectedAt) in 0L until manualDisconnectSuppressionMs
    }

    fun evaluate(
        nowMs: Long,
        enabled: Boolean,
        triggerMode: BleAutoConnectTriggerMode,
        isConnected: Boolean,
        packet: BleProximityPacket,
    ): Decision {
        val wasAbsent = lastSeenBleMs != null && (nowMs - lastSeenBleMs!!) > absenceResetMs
        lastSeenBleMs = nowMs

        val isAwake = packet.matchesTrigger(triggerMode)
        if (wasAbsent && isAwake) {
            manualDisconnectAtMs = null
            consecutiveFailures = 0
            backoffUntilMs = 0L
        } else if (!lastAwakeState && isAwake) {
            // Reset failure backoff on a fresh closed/idle -> awake state transition
            consecutiveFailures = 0
            backoffUntilMs = 0L
        }
        lastAwakeState = isAwake

        if (!enabled || triggerMode == BleAutoConnectTriggerMode.OFF) {
            return Decision.Skip(SkipReason.DISABLED)
        }
        if (isConnected) {
            return Decision.Skip(SkipReason.ALREADY_CONNECTED)
        }
        if (!isAwake) {
            return Decision.Skip(SkipReason.NOT_AWAKE)
        }

        val manualAt = manualDisconnectAtMs
        if (manualAt != null) {
            if ((nowMs - manualAt) in 0L until manualDisconnectSuppressionMs) {
                return Decision.Skip(SkipReason.MANUAL_DISCONNECT_SUPPRESSED)
            } else {
                manualDisconnectAtMs = null
            }
        }

        if (backoffUntilMs > nowMs) {
            return Decision.Skip(SkipReason.FAILURE_BACKOFF_ACTIVE)
        }

        if (lastTriggerMs != 0L && (nowMs - lastTriggerMs) < cooldownMs) {
            return Decision.Skip(SkipReason.COOLDOWN_ACTIVE)
        }

        lastTriggerMs = nowMs
        return Decision.TriggerConnect
    }

    fun reset() {
        lastTriggerMs = 0L
        lastSeenBleMs = null
        manualDisconnectAtMs = null
        consecutiveFailures = 0
        backoffUntilMs = 0L
        lastAwakeState = false
    }
}
