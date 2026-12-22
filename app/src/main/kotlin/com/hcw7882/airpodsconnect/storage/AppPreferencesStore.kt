package com.hcw7882.airpodsconnect.storage

import android.content.Context
import com.hcw7882.airpodsconnect.protocol.AppPreferences
import com.hcw7882.airpodsconnect.protocol.HandshakeProfile
import com.hcw7882.airpodsconnect.protocol.IdleHandBackTimeout
import com.hcw7882.airpodsconnect.protocol.PopupStyle
import com.hcw7882.airpodsconnect.transport.OplusConflictDetector

class AppPreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("airpods_connect_settings", Context.MODE_PRIVATE)

    fun load(): AppPreferences {
        val styleName = prefs.getString("popup_style", PopupStyle.FAST_PAIR_BANNER.name)
        val defaultHandshake = if (OplusConflictDetector.isAppleVendorIdActive()) {
            HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK
        } else {
            HandshakeProfile.LEGACY_V2
        }
        val handshakeName = if (prefs.contains("handshake_profile")) {
            prefs.getString("handshake_profile", defaultHandshake.name)
        } else {
            defaultHandshake.name
        }
        val idleName = prefs.getString("idle_hand_back_timeout", IdleHandBackTimeout.OFF.name)
        return AppPreferences(
            popupStyle = runCatching { PopupStyle.valueOf(styleName ?: "") }.getOrDefault(PopupStyle.FAST_PAIR_BANNER),
            suppressPopupWhenScreenOff = prefs.getBoolean("suppress_screen_off", true),
            conversationalDuckingEnabled = prefs.getBoolean("ca_ducking", true),
            conversationalDuckOnlyBothInEar = prefs.getBoolean("ca_duck_both_only", false),
            privilegedSpeakerRerouteEnabled = prefs.getBoolean("priv_speaker_reroute", false),
            batteryAlertsEnabled = prefs.getBoolean("battery_alerts", true),
            autoHandoffPullOnPlay = prefs.getBoolean("auto_handoff_pull", false),
            autoHandoffRecencySec = prefs.getInt("auto_handoff_recency_sec", 60),
            idleHandBackTimeout = runCatching { IdleHandBackTimeout.valueOf(idleName ?: "") }
                .getOrDefault(IdleHandBackTimeout.OFF),
            handshakeProfile = runCatching { HandshakeProfile.valueOf(handshakeName ?: "") }
                .getOrDefault(defaultHandshake),
        )
    }

    fun save(updated: AppPreferences) {
        prefs.edit()
            .putString("popup_style", updated.popupStyle.name)
            .putBoolean("suppress_screen_off", updated.suppressPopupWhenScreenOff)
            .putBoolean("ca_ducking", updated.conversationalDuckingEnabled)
            .putBoolean("ca_duck_both_only", updated.conversationalDuckOnlyBothInEar)
            .putBoolean("priv_speaker_reroute", updated.privilegedSpeakerRerouteEnabled)
            .putBoolean("battery_alerts", updated.batteryAlertsEnabled)
            .putBoolean("auto_handoff_pull", updated.autoHandoffPullOnPlay)
            .putInt("auto_handoff_recency_sec", updated.autoHandoffRecencySec)
            .putString("idle_hand_back_timeout", updated.idleHandBackTimeout.name)
            .putString("handshake_profile", updated.handshakeProfile.name)
            .apply()
    }
}
