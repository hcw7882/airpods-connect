package com.hcw7882.airpodsconnect.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.AppPreferences
import com.hcw7882.airpodsconnect.protocol.BleAutoConnectPolicy
import com.hcw7882.airpodsconnect.protocol.BleAutoConnectScannerState
import com.hcw7882.airpodsconnect.protocol.BleAutoConnectTriggerMode
import com.hcw7882.airpodsconnect.protocol.BleProximityPacket
import com.hcw7882.airpodsconnect.protocol.BleProximityParser
import com.hcw7882.airpodsconnect.protocol.BleProximityReport
import com.hcw7882.airpodsconnect.protocol.BleRpaResolver

/**
 * Hardware-filtered, low-power Apple BLE Continuity (0x004C, Type 0x07) scanner that verifies
 * rotating RPAs against the stored MagicAccIRK and emits passive Peer-2 wake triggers.
 *
 * - Runs strictly while disconnected (stops immediately when A2DP/HFP connects).
 * - Never logs raw IRKs, ENC keys, or BLE RPAs.
 */
class BleAutoConnectScanner(
    private val context: Context,
    private val getPreferences: () -> AppPreferences,
    private val getIrk: () -> ByteArray?,
    private val getEncKey: () -> ByteArray?,
    private val findBondedAirPods: () -> BluetoothDevice?,
    private val isAudioConnected: () -> Boolean,
    private val onScannerStateChanged: (BleAutoConnectScannerState) -> Unit,
    private val onProximityReport: (BleProximityReport) -> Unit,
    private val onWakeTriggerConnect: (device: BluetoothDevice, packet: BleProximityPacket, nowMs: Long) -> Unit,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
    }

    private val rpaResolver = BleRpaResolver()
    private val policy = BleAutoConnectPolicy()

    @Volatile private var scanning = false
    @Volatile private var currentState = BleAutoConnectScannerState.DISABLED

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(BleProximityParser.APPLE_COMPANY_ID) ?: return
            val irk = getIrk() ?: return
            val bleMac = result.device?.address ?: return
            val nowMs = System.currentTimeMillis()

            val packet = BleProximityParser.parse(
                manufacturerData = data,
                bleMacAddress = bleMac,
                irk = irk,
                encKey = getEncKey(),
                rpaResolver = rpaResolver,
            ) ?: return

            packet.report?.let(onProximityReport)

            val prefs = getPreferences()
            val decision = policy.evaluate(
                nowMs = nowMs,
                enabled = prefs.bleAutoConnectEnabled,
                triggerMode = prefs.bleAutoConnectTriggerMode,
                isConnected = isAudioConnected(),
                packet = packet,
            )

            // Update UI state when manual-disconnect suppression expires or resets after absence
            if (currentState == BleAutoConnectScannerState.SUPPRESSED_MANUAL_DISCONNECT &&
                !policy.isManuallySuppressed(nowMs) &&
                scanning
            ) {
                emitState(BleAutoConnectScannerState.WATCHING)
            }

            if (decision is BleAutoConnectPolicy.Decision.TriggerConnect) {
                val target = findBondedAirPods() ?: return
                onWakeTriggerConnect(target, packet, nowMs)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BleAutoConnectScanner: scan failed with code $errorCode")
            scanning = false
            emitState(BleAutoConnectScannerState.DISABLED)
        }
    }

    fun isScanning(): Boolean = scanning

    fun notifyConnected(nowMs: Long = System.currentTimeMillis()) {
        policy.onConnected(nowMs)
        stopScanInternal()
        emitState(BleAutoConnectScannerState.PAUSED_CONNECTED)
    }

    fun notifyManualDisconnect(nowMs: Long = System.currentTimeMillis()) {
        policy.onManualDisconnect(nowMs)
        syncState(nowMs)
    }

    fun notifyConnectFailed(nowMs: Long = System.currentTimeMillis()) {
        policy.onConnectAttemptFailed(nowMs)
    }

    @SuppressLint("MissingPermission")
    fun syncState(nowMs: Long = System.currentTimeMillis()): BleAutoConnectScannerState {
        val prefs = getPreferences()
        if (!prefs.bleAutoConnectEnabled || prefs.bleAutoConnectTriggerMode == BleAutoConnectTriggerMode.OFF) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.DISABLED)
        }

        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.BLUETOOTH_OFF)
        }

        if (isAudioConnected()) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.PAUSED_CONNECTED)
        }

        if (getIrk() == null) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.NEEDS_IRK)
        }

        if (findBondedAirPods() == null) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.NEEDS_BONDED_DEVICE)
        }

        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            stopScanInternal()
            return emitState(BleAutoConnectScannerState.DISABLED)
        }

        if (!scanning) {
            val scanner = adapter.bluetoothLeScanner
            if (scanner == null) {
                return emitState(BleAutoConnectScannerState.BLUETOOTH_OFF)
            }
            val filter = ScanFilter.Builder()
                .setManufacturerData(
                    BleProximityParser.APPLE_COMPANY_ID,
                    byteArrayOf(BleProximityParser.PROXIMITY_PAIRING_TYPE),
                    byteArrayOf(0xFF.toByte()),
                )
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build()
            val started = runCatching {
                scanner.startScan(listOf(filter), settings, scanCallback)
                true
            }.onFailure { err ->
                Log.w(TAG, "BleAutoConnectScanner: startScan failed -> ${err.message}")
            }.getOrDefault(false)
            if (!started) {
                return emitState(BleAutoConnectScannerState.DISABLED)
            }
            scanning = true
            Log.i(TAG, "BleAutoConnectScanner: started hardware-filtered LOW_POWER scan (0x004C/0x07)")
        }

        val desired = if (policy.isManuallySuppressed(nowMs)) {
            BleAutoConnectScannerState.SUPPRESSED_MANUAL_DISCONNECT
        } else {
            BleAutoConnectScannerState.WATCHING
        }
        return emitState(desired)
    }

    fun stop() {
        stopScanInternal()
        rpaResolver.resetCache()
        emitState(BleAutoConnectScannerState.DISABLED)
    }

    @SuppressLint("MissingPermission")
    private fun stopScanInternal() {
        if (!scanning) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner != null) {
            runCatching { scanner.stopScan(scanCallback) }
        }
        scanning = false
        Log.i(TAG, "BleAutoConnectScanner: stopped scan")
    }

    private fun emitState(next: BleAutoConnectScannerState): BleAutoConnectScannerState {
        if (currentState != next) {
            currentState = next
            onScannerStateChanged(next)
        }
        return next
    }
}
