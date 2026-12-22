package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM anti-spam trigger gate for Case-Open Bottom Sheet & Dynamic Island pop-ups.
 *
 * Rules:
 * 1. Never fire on unverified BLE advertisements (prevents public stranger spam).
 * 2. Fire on `lidOpen: false -> true` edge, OR when verified AirPods return after >= 15s absence,
 *    OR on verified A2DP/AACP connect.
 * 3. Enforce a 12-second cooldown between triggers and optionally suppress when screen is off.
 */
class PopupTriggerEngine(
    private val cooldownMs: Long = 12_000L,
    private val absenceResetMs: Long = 15_000L,
) {
    private var lastLidOpen: Boolean = false
    private var lastSeenMs: Long = 0L
    private var lastTriggeredMs: Long = 0L

    fun onBleReport(
        report: BleProximityReport,
        nowMs: Long,
        screenInteractive: Boolean,
        prefs: AppPreferences,
    ): Boolean {
        if (prefs.popupStyle == PopupStyle.OFF) return false
        if (prefs.suppressPopupWhenScreenOff && !screenInteractive) return false
        if (!report.verifiedByIrk) return false
        if (!report.lidStateReliable) return false

        val wasAbsent = lastSeenMs == 0L || (nowMs - lastSeenMs) >= absenceResetMs
        val lidJustOpened = !lastLidOpen && report.lidOpen

        lastSeenMs = nowMs
        lastLidOpen = report.lidOpen

        if (!report.lidOpen) return false
        if (!lidJustOpened && !wasAbsent) return false
        if (lastTriggeredMs != 0L && (nowMs - lastTriggeredMs) < cooldownMs) return false

        lastTriggeredMs = nowMs
        return true
    }

    fun onActiveConnect(
        nowMs: Long,
        screenInteractive: Boolean,
        prefs: AppPreferences,
    ): Boolean {
        if (prefs.popupStyle == PopupStyle.OFF) return false
        if (prefs.suppressPopupWhenScreenOff && !screenInteractive) return false
        if (lastTriggeredMs != 0L && (nowMs - lastTriggeredMs) < cooldownMs) return false
        lastTriggeredMs = nowMs
        return true
    }

    fun reset() {
        lastLidOpen = false
        lastSeenMs = 0L
        lastTriggeredMs = 0L
    }
}
