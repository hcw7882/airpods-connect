package com.hcw7882.airpodsconnect.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.BleContinuityParser
import com.hcw7882.airpodsconnect.protocol.BleProximityReport

/**
 * Passive Apple BLE Continuity scanner (Company ID 0x004C) with IRK RPA verification.
 * When IRK is present, only advertisements cryptographically matching your AirPods are emitted.
 */
class BleContinuityScanner(
    private val context: Context,
    private val getIrk: () -> ByteArray?,
    private val getEncKey: () -> ByteArray? = { null },
    private val onReport: (BleProximityReport) -> Unit,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val UNVERIFIED_PROXIMITY_RSSI_MIN = -55
    }

    private var scanning = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(BleContinuityParser.APPLE_COMPANY_ID) ?: return
            val irk = getIrk()
            if (irk == null && result.rssi < UNVERIFIED_PROXIMITY_RSSI_MIN) return

            val parsed = BleContinuityParser.parseAdvertisement(
                manufacturerData = data,
                bleMacAddress = result.device?.address,
                irk = irk,
                encKey = getEncKey(),
            ) ?: return
            onReport(parsed)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE Continuity scan failed with code $errorCode")
            scanning = false
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (scanning) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setManufacturerData(BleContinuityParser.APPLE_COMPANY_ID, byteArrayOf(BleContinuityParser.PROXIMITY_PAIRING_TYPE))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
        runCatching {
            scanner.startScan(listOf(filter), settings, callback)
            scanning = true
            Log.i(TAG, "Started passive BLE Continuity scanner (IRK-aware)")
        }.onFailure {
            Log.w(TAG, "Unable to start BLE scanner: ${it.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!scanning) return
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        runCatching { scanner.stopScan(callback) }
        scanning = false
    }
}
