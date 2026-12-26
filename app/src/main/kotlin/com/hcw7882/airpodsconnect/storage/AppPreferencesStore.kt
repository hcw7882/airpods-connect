package com.hcw7882.airpodsconnect.storage

import android.content.Context
import com.hcw7882.airpodsconnect.protocol.AppPreferences
import com.hcw7882.airpodsconnect.protocol.BleAutoConnectTriggerMode
import com.hcw7882.airpodsconnect.protocol.HandshakeProfile
import com.hcw7882.airpodsconnect.protocol.IdleHandBackTimeout
import com.hcw7882.airpodsconnect.protocol.MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC
import com.hcw7882.airpodsconnect.protocol.PopupStyle
import com.hcw7882.airpodsconnect.protocol.normalizePeerMac
import org.json.JSONObject

class AppPreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("airpods_connect_settings", Context.MODE_PRIVATE)

    fun load(): AppPreferences {
        val styleName = prefs.getString("popup_style", PopupStyle.FAST_PAIR_BANNER.name)
        val defaultHandshake = HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK
        val handshakeName = if (prefs.contains("handshake_profile")) {
            prefs.getString("handshake_profile", defaultHandshake.name)
        } else {
            defaultHandshake.name
        }
        val idleName = prefs.getString("idle_hand_back_timeout", IdleHandBackTimeout.OFF.name)
        val savedReleaseDelay = prefs.getInt("multipoint_release_delay_sec", 3)
        val releaseDelaySec = if (savedReleaseDelay in MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC) {
            savedReleaseDelay
        } else {
            3
        }
        val bleTriggerName = prefs.getString(
            "ble_auto_connect_trigger_mode",
            BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE.name,
        )
        val aliases = loadPeerAliases(prefs.getString("peer_aliases_json", null))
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
            multipointReleaseDelaySec = releaseDelaySec,
            bleAutoConnectEnabled = prefs.getBoolean("ble_auto_connect_enabled", true),
            bleAutoConnectTriggerMode = runCatching { BleAutoConnectTriggerMode.valueOf(bleTriggerName ?: "") }
                .getOrDefault(BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE),
            inEarAutoPauseEnabled = prefs.getBoolean("in_ear_auto_pause", true),
            peerAliases = aliases,
            handshakeProfile = runCatching { HandshakeProfile.valueOf(handshakeName ?: "") }
                .getOrDefault(defaultHandshake),
        )
    }

    fun save(updated: AppPreferences) {
        val validReleaseDelay = if (updated.multipointReleaseDelaySec in MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC) {
            updated.multipointReleaseDelaySec
        } else {
            3
        }
        val aliasJson = JSONObject()
        for ((rawMac, rawName) in updated.peerAliases) {
            val mac = normalizePeerMac(rawMac)
            val alias = rawName.trim().take(32)
            if (mac.isNotEmpty() && alias.isNotEmpty()) {
                aliasJson.put(mac, alias)
            }
        }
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
            .putInt("multipoint_release_delay_sec", validReleaseDelay)
            .putBoolean("ble_auto_connect_enabled", updated.bleAutoConnectEnabled)
            .putString("ble_auto_connect_trigger_mode", updated.bleAutoConnectTriggerMode.name)
            .putBoolean("in_ear_auto_pause", updated.inEarAutoPauseEnabled)
            .putString("peer_aliases_json", aliasJson.toString())
            .putString("handshake_profile", updated.handshakeProfile.name)
            .apply()
    }

    private fun loadPeerAliases(rawJson: String?): Map<String, String> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(rawJson)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "").trim().take(32)
                    val mac = normalizePeerMac(k)
                    if (mac.isNotEmpty() && v.isNotEmpty()) {
                        put(mac, v)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }
}
