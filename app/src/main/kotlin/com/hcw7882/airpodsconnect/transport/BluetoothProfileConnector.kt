package com.hcw7882.airpodsconnect.transport

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Initiates Classic A2DP / HFP profile connections for passive Peer-2 join when
 * `android.permission.BLUETOOTH_PRIVILEGED` is granted (via `:ksu-systemapp`).
 * Never opens raw L2CAP PSM 0x1001 sockets without Classic audio profiles (ADR-004).
 */
class BluetoothProfileConnector(
    private val context: Context,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val PERMISSION_BLUETOOTH_PRIVILEGED = "android.permission.BLUETOOTH_PRIVILEGED"
    }

    sealed interface ConnectResult {
        data class Initiated(val method: String) : ConnectResult
        data object PrivilegedPermissionMissing : ConnectResult
        data class Failed(val reason: String) : ConnectResult
    }

    private val btAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var a2dpProxy: BluetoothA2dp? = null
    @Volatile private var hfpProxy: BluetoothHeadset? = null
    private var started = false

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy as? BluetoothA2dp
                BluetoothProfile.HEADSET -> hfpProxy = proxy as? BluetoothHeadset
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = null
                BluetoothProfile.HEADSET -> hfpProxy = null
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        runCatching { btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.A2DP) }
        runCatching { btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET) }
    }

    fun release() {
        if (!started) return
        started = false
        a2dpProxy?.let { runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) } }
        hfpProxy?.let { runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) } }
        a2dpProxy = null
        hfpProxy = null
    }

    fun hasBluetoothPrivileged(): Boolean =
        context.checkSelfPermission(PERMISSION_BLUETOOTH_PRIVILEGED) == PackageManager.PERMISSION_GRANTED

    fun connectPassive(device: BluetoothDevice): ConnectResult {
        if (!hasBluetoothPrivileged()) {
            return ConnectResult.PrivilegedPermissionMissing
        }

        val a2dpAttempt = invokeConnect(a2dpProxy, device, "A2DP")
        val hfpAttempt = invokeConnect(hfpProxy, device, "HFP")
        if (a2dpAttempt || hfpAttempt) {
            val methods = buildList {
                if (a2dpAttempt) add("A2DP")
                if (hfpAttempt) add("HFP")
            }.joinToString("+")
            Log.i(TAG, "BluetoothProfileConnector: initiated passive connect via $methods")
            return ConnectResult.Initiated(methods)
        }

        val adapter = btAdapter ?: return ConnectResult.Failed("BluetoothAdapter unavailable")
        return runCatching {
            val method = adapter.javaClass.getMethod("connectAllEnabledProfiles", BluetoothDevice::class.java)
            val status = (method.invoke(adapter, device) as? Int) ?: -1
            if (status == 0) {
                Log.i(TAG, "BluetoothProfileConnector: initiated passive connect via connectAllEnabledProfiles")
                ConnectResult.Initiated("connectAllEnabledProfiles")
            } else {
                ConnectResult.Failed("connectAllEnabledProfiles returned status=$status")
            }
        }.getOrElse { err ->
            ConnectResult.Failed(err.message ?: err::class.java.simpleName)
        }
    }

    private fun invokeConnect(proxy: Any?, device: BluetoothDevice, label: String): Boolean {
        if (proxy == null) return false
        return runCatching {
            val method = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
            (method.invoke(proxy, device) as? Boolean) ?: false
        }.onFailure { err ->
            Log.w(TAG, "BluetoothProfileConnector: $label.connect failed: ${err.message}")
        }.getOrDefault(false)
    }
}
