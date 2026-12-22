package com.hcw7882.airpodsconnect.storage

import android.content.Context
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.BatteryState
import com.hcw7882.airpodsconnect.protocol.ConnectionSource
import com.hcw7882.airpodsconnect.protocol.ListeningMode

/**
 * Persists last-known battery, listening mode, and connection snapshot in SharedPreferences
 * so the Jetpack Glance home-screen widget renders meaningful state even across cold process restarts.
 */
object WidgetSnapshotStore {
    private const val PREFS_NAME = "airpods_widget_snapshot"

    fun save(context: Context, state: AirPodsState) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("device_name", state.deviceName)
            .putString("connection_source", state.connectionSource.name)
            .putString("listening_mode", state.listeningMode.name)
            .putInt("left_pct", state.battery.leftPercent ?: -1)
            .putInt("right_pct", state.battery.rightPercent ?: -1)
            .putInt("case_pct", state.battery.casePercent ?: -1)
            .putBoolean("left_chg", state.battery.leftCharging)
            .putBoolean("right_chg", state.battery.rightCharging)
            .putBoolean("case_chg", state.battery.caseCharging)
            .putBoolean("ble_precise", state.bleBatteryPrecise)
            .apply()
    }

    fun load(context: Context): AirPodsState {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val deviceName = prefs.getString("device_name", "AirPods Pro 2") ?: "AirPods Pro 2"
        val source = runCatching {
            ConnectionSource.valueOf(prefs.getString("connection_source", ConnectionSource.NONE.name) ?: "")
        }.getOrDefault(ConnectionSource.NONE)
        val mode = runCatching {
            ListeningMode.valueOf(prefs.getString("listening_mode", ListeningMode.OFF.name) ?: "")
        }.getOrDefault(ListeningMode.OFF)

        val left = prefs.getInt("left_pct", -1).takeIf { it in 0..100 }
        val right = prefs.getInt("right_pct", -1).takeIf { it in 0..100 }
        val casePct = prefs.getInt("case_pct", -1).takeIf { it in 0..100 }

        return AirPodsState(
            deviceName = deviceName,
            connectionSource = source,
            listeningMode = mode,
            battery = BatteryState(
                leftPercent = left,
                rightPercent = right,
                casePercent = casePct,
                leftCharging = prefs.getBoolean("left_chg", false),
                rightCharging = prefs.getBoolean("right_chg", false),
                caseCharging = prefs.getBoolean("case_chg", false),
            ),
            bleBatteryPrecise = prefs.getBoolean("ble_precise", false),
        )
    }
}
