package com.hcw7882.airpodsconnect.transport

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.ParcelUuid
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException

data class L2capSocketResult(
    val socket: BluetoothSocket,
    val matchedSignatureIndex: Int,
)

internal fun Throwable.toDetailedString(): String {
    val root = "${this::class.java.name}: ${message ?: "(no message)"}"
    val causes = mutableListOf<String>()
    var cur = cause
    var depth = 0
    while (cur != null && depth < 4) {
        causes.add("${cur::class.java.name}: ${cur.message ?: "(no message)"}")
        cur = cur.cause
        depth++
    }
    return if (causes.isEmpty()) root else "$root | cause: ${causes.joinToString(" -> ")}"
}

/**
 * Dynamic BR/EDR L2CAP socket factory resilient to Android 14 / 15 / 16 / 17
 * internal BluetoothSocket constructor signature drift.
 */
class L2capSocketFactory {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val DEFAULT_TYPE_L2CAP = 3
    }

    private fun resolveTypeL2cap(): Int = runCatching {
        BluetoothSocket::class.java
            .getDeclaredField("TYPE_L2CAP")
            .apply { isAccessible = true }
            .getInt(null)
    }.getOrDefault(DEFAULT_TYPE_L2CAP)

    fun createBrEdrSocket(
        adapter: BluetoothAdapter,
        device: BluetoothDevice,
        psm: Int,
        secure: Boolean = true,
    ): Result<L2capSocketResult> = runCatching {
        val clazz = BluetoothSocket::class.java
        val constructors: List<Constructor<*>> = runCatching {
            HiddenApiBypass.getDeclaredMethods(clazz)
            clazz.declaredConstructors.toList()
        }.getOrElse { clazz.declaredConstructors.toList() }

        val typeL2cap = resolveTypeL2cap()

        val candidates: List<Pair<Array<Class<*>>, Array<Any?>>> = listOf(
            // #0: Android 16/17 (BluetoothAdapter, BluetoothDevice, int, boolean, boolean, int, ParcelUuid)
            arrayOf(
                BluetoothAdapter::class.java,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
            ) to arrayOf(adapter, device, typeL2cap, secure, secure, psm, null),

            // #1: Android 16/17 (BluetoothAdapter, BluetoothDevice, int, boolean, boolean, int, ParcelUuid, boolean, boolean)
            arrayOf(
                BluetoothAdapter::class.java,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
            ) to arrayOf(adapter, device, typeL2cap, secure, secure, psm, null, false, false),

            // #2: Android 14/15 fallback (int, int, boolean, boolean, BluetoothDevice, int, ParcelUuid)
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
            ) to arrayOf(typeL2cap, -1, secure, secure, device, psm, null),

            // #3: Android 14/15 fallback (int, boolean, boolean, BluetoothDevice, int, ParcelUuid)
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
            ) to arrayOf(typeL2cap, secure, secure, device, psm, null),

            // #4: Android 14/15 fallback (int, int, boolean, boolean, BluetoothDevice, int, ParcelUuid, boolean, boolean)
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
            ) to arrayOf(typeL2cap, -1, secure, secure, device, psm, null, false, false),
        )

        for ((index, candidate) in candidates.withIndex()) {
            val (paramTypes, args) = candidate
            val match = constructors.firstOrNull { it.parameterTypes.contentEquals(paramTypes) }
            if (match != null) {
                match.isAccessible = true
                val sock = try {
                    match.newInstance(*args) as BluetoothSocket
                } catch (e: InvocationTargetException) {
                    throw (e.targetException ?: e)
                }
                Log.i(TAG, "L2capSocketFactory: matched constructor #$index (TYPE_L2CAP=$typeL2cap) for PSM 0x${psm.toString(16)}")
                return@runCatching L2capSocketResult(sock, index)
            }
        }

        val sigSummary = constructors.joinToString("; ") { c ->
            c.parameterTypes.joinToString(",") { it.simpleName }
        }
        error("No matching BluetoothSocket constructor on this ROM. Found: [$sigSummary]")
    }
}
