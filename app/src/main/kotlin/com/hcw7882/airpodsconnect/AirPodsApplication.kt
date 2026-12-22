package com.hcw7882.airpodsconnect

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass

class AirPodsApplication : Application() {
    companion object {
        private const val TAG = "AirPodsConnect"
        const val CHANNEL_SERVICE = "airpods_connect_service"
        const val CHANNEL_ALERTS = "airpods_connect_alerts"
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/bluetooth/BluetoothSocket;",
                "Landroid/bluetooth/BluetoothDevice;",
                "Landroid/bluetooth/BluetoothA2dp;",
                "Landroid/bluetooth/BluetoothHeadset;",
            )
            Log.i(TAG, "HiddenApiBypass exemptions registered for BluetoothSocket/Device/A2dp/Headset")
        }.onFailure {
            Log.w(TAG, "HiddenApiBypass registration failed: ${it.message}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            "AirPods Connect Service",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent AirPods Pro 2 battery, popup & noise control service"
            setShowBadge(false)
        }
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS,
            "AirPods Battery Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Smart low-case-battery and full-charge notifications"
            setShowBadge(true)
        }
        nm.createNotificationChannels(listOf(serviceChannel, alertsChannel))
    }
}
