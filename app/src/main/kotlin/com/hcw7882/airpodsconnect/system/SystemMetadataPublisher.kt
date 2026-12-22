package com.hcw7882.airpodsconnect.system

import android.bluetooth.BluetoothDevice
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.BatteryState

/**
 * Publishes native METADATA_UNTETHERED_* keys to Android Bluetooth Settings when granted
 * BLUETOOTH_PRIVILEGED via :ksu-systemapp. Gracefully no-ops without crashing otherwise.
 */
object SystemMetadataPublisher {
    private const val TAG = "AirPodsConnect"

    private const val METADATA_UNTETHERED_LEFT_BATTERY = 10
    private const val METADATA_UNTETHERED_RIGHT_BATTERY = 11
    private const val METADATA_UNTETHERED_CASE_BATTERY = 12
    private const val METADATA_UNTETHERED_LEFT_CHARGING = 13
    private const val METADATA_UNTETHERED_RIGHT_CHARGING = 14
    private const val METADATA_UNTETHERED_CASE_CHARGING = 15

    fun publishBattery(device: BluetoothDevice, battery: BatteryState) {
        runCatching {
            val method = BluetoothDevice::class.java.getMethod(
                "setMetadata",
                Int::class.javaPrimitiveType,
                ByteArray::class.java,
            )
            battery.leftPercent?.let {
                method.invoke(device, METADATA_UNTETHERED_LEFT_BATTERY, it.toString().toByteArray())
            }
            battery.rightPercent?.let {
                method.invoke(device, METADATA_UNTETHERED_RIGHT_BATTERY, it.toString().toByteArray())
            }
            battery.casePercent?.let {
                method.invoke(device, METADATA_UNTETHERED_CASE_BATTERY, it.toString().toByteArray())
            }
            method.invoke(device, METADATA_UNTETHERED_LEFT_CHARGING, battery.leftCharging.toString().toByteArray())
            method.invoke(device, METADATA_UNTETHERED_RIGHT_CHARGING, battery.rightCharging.toString().toByteArray())
            method.invoke(device, METADATA_UNTETHERED_CASE_CHARGING, battery.caseCharging.toString().toByteArray())
        }.onFailure {
            Log.d(TAG, "SystemMetadataPublisher skipped (needs :ksu-systemapp): ${it.message}")
        }
    }
}
