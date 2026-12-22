package com.hcw7882.airpodsconnect.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Multi-device safe receiver:
 * - Gates AACP attachment and release on A2DP & HFP profile state changes instead of raw ACL_CONNECTED.
 * - Android 15–17 (targetSdk = 37) FGS safety: NEVER calls startForegroundService() on STATE_DISCONNECTED
 *   or ACL_DISCONNECTED when the service is not already running (avoids ForegroundServiceStartNotAllowedException).
 */
class BluetoothConnectionReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "AirPodsConnect"
    }

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val name = runCatching { device.name }.getOrNull().orEmpty()
        if (!name.contains("AirPods", ignoreCase = true)) return

        when (intent.action) {
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                if (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_DISCONNECTED) {
                    val connected = state == BluetoothProfile.STATE_CONNECTED
                    Log.i(TAG, "A2DP state for $name -> connected=$connected")
                    dispatchProfileState(context, device.address, BluetoothProfile.A2DP, connected)
                }
            }
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                if (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_DISCONNECTED) {
                    val connected = state == BluetoothProfile.STATE_CONNECTED
                    Log.i(TAG, "HFP state for $name -> connected=$connected")
                    dispatchProfileState(context, device.address, BluetoothProfile.HEADSET, connected)
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                Log.i(TAG, "ACL disconnected for $name")
                dispatchProfileState(context, device.address, -1, false)
            }
        }
    }

    private fun dispatchProfileState(context: Context, macAddress: String, profileType: Int, connected: Boolean) {
        if (connected) {
            runCatching {
                AirPodsForegroundService.notifyProfileState(context, macAddress, profileType, true)
            }.onFailure { err ->
                Log.w(TAG, "Could not start FGS on profile connect: ${err.message}")
            }
            return
        }

        // Disconnect path: only forward to an already-running service instance; never cold-start an FGS on disconnect
        val activeHandler = AirPodsServiceBus.commandHandler
        if (activeHandler != null && AirPodsServiceBus.state.value.serviceRunning) {
            activeHandler.onProfileDisconnected(macAddress, profileType)
        } else {
            Log.d(TAG, "Ignoring disconnect broadcast while AirPodsForegroundService is not running")
        }
    }
}
