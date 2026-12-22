package com.hcw7882.airpodsconnect.storage

import android.content.Context
import com.hcw7882.airpodsconnect.protocol.AppPreferences
import com.hcw7882.airpodsconnect.protocol.HandshakeProfile
import com.hcw7882.airpodsconnect.protocol.PopupStyle

class AppPreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("airpods_connect_settings", Context.MODE_PRIVATE)

    fun load(): AppPreferences {
        val styleName = prefs.getString("popup_style", PopupStyle.BOTTOM_SHEET.name)
        val handshakeName = prefs.getString("handshake_profile", HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK.name)
        return AppPreferences(
            popupStyle = runCatching { PopupStyle.valueOf(styleName ?: "") }.getOrDefault(PopupStyle.BOTTOM_SHEET),
            suppressPopupWhenScreenOff = prefs.getBoolean("suppress_screen_off", true),
            conversationalDuckingEnabled = prefs.getBoolean("ca_ducking", true),
            conversationalDuckOnlyBothInEar = prefs.getBoolean("ca_duck_both_only", false),
            privilegedSpeakerRerouteEnabled = prefs.getBoolean("priv_speaker_reroute", false),
            batteryAlertsEnabled = prefs.getBoolean("battery_alerts", true),
            handshakeProfile = runCatching { HandshakeProfile.valueOf(handshakeName ?: "") }
                .getOrDefault(HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK),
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
            .putString("handshake_profile", updated.handshakeProfile.name)
            .apply()
    }
}
