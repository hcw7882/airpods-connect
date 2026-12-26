package com.hcw7882.airpodsconnect.audio

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.EarState

/**
 * Optional Privileged Speaker Rerouter:
 * - Media pause/resume is handled exclusively by the pure-JVM InEarPlaybackController
 *   (remote-peer safe, 30 s grace window) inside AirPodsForegroundService.
 * - When privilegedSpeakerReroute is enabled (requires :ksu-systemapp BLUETOOTH_PRIVILEGED),
 *   suspends A2DP/HFP when 0 buds are in-ear so audio routes instantly to OnePlus 15 speakers
 *   while keeping AACP alive, and reconnects A2DP/HFP on re-insertion.
 */
class EarDetectionRouter(
    private val context: Context,
    private val onInternalAudioSuspensionChanged: (Boolean) -> Unit,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
    }

    private val btAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    private var a2dpProxy: BluetoothA2dp? = null
    private var hfpProxy: BluetoothHeadset? = null
    private var previousState: EarState? = null
    private var audioSuspendedToSpeaker = false
    val isAudioSuspendedToSpeaker: Boolean get() = audioSuspendedToSpeaker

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

    init {
        runCatching { btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.A2DP) }
        runCatching { btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET) }
    }

    fun release() {
        a2dpProxy?.let { runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) } }
        hfpProxy?.let { runCatching { btAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) } }
        a2dpProxy = null
        hfpProxy = null
        reset()
    }

    fun reset() {
        previousState = null
        audioSuspendedToSpeaker = false
    }

    fun onEarStateChanged(
        device: BluetoothDevice?,
        newState: EarState,
        earDetectionEnabled: Boolean,
        privilegedSpeakerReroute: Boolean,
    ) {
        val prev = previousState
        previousState = newState
        if (!earDetectionEnabled || prev == null) return

        // Optional privileged speaker reroute (suspends A2DP/HFP when 0 buds in-ear)
        if (privilegedSpeakerReroute && device != null) {
            if (prev.anyInEar && !newState.anyInEar && !audioSuspendedToSpeaker) {
                suspendAudioToSpeaker(device)
            } else if (!prev.anyInEar && newState.anyInEar && audioSuspendedToSpeaker) {
                restoreAudioToAirPods(device)
            }
        }
    }

    private fun suspendAudioToSpeaker(device: BluetoothDevice) {
        onInternalAudioSuspensionChanged(true)
        val okA2dp = invokeProfileMethod(a2dpProxy, "disconnect", device)
        val okHfp = invokeProfileMethod(hfpProxy, "disconnect", device)
        if (okA2dp || okHfp) {
            audioSuspendedToSpeaker = true
            Log.i(TAG, "EarDetectionRouter: suspended A2DP/HFP -> OnePlus 15 speakers")
        } else {
            onInternalAudioSuspensionChanged(false)
        }
    }

    private fun restoreAudioToAirPods(device: BluetoothDevice) {
        invokeProfileMethod(a2dpProxy, "connect", device)
        invokeProfileMethod(hfpProxy, "connect", device)
        audioSuspendedToSpeaker = false
        onInternalAudioSuspensionChanged(false)
        Log.i(TAG, "EarDetectionRouter: restored A2DP/HFP -> AirPods Pro 2")
    }

    private fun invokeProfileMethod(proxy: Any?, methodName: String, device: BluetoothDevice): Boolean {
        if (proxy == null) return false
        return runCatching {
            val m = proxy.javaClass.getMethod(methodName, BluetoothDevice::class.java)
            (m.invoke(proxy, device) as? Boolean) ?: true
        }.onFailure {
            Log.d(TAG, "Profile $methodName skipped (requires BLUETOOTH_PRIVILEGED): ${it.message}")
        }.getOrDefault(false)
    }
}
