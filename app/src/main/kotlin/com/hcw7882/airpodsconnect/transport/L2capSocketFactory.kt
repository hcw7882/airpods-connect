package com.hcw7882.airpodsconnect.transport

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.ParcelUuid
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Constructor

data class L2capSocketResult(
    val socket: BluetoothSocket,
    val matchedSignatureIndex: Int,
)

/**
 * Dynamic BR/EDR L2CAP socket factory resilient to Android 15 / 16 / 17
 * internal BluetoothSocket constructor signature drift.
 */
class L2capSocketFactory {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val TYPE_L2CAP = 3
    }

    fun createBrEdrSocket(
        device: BluetoothDevice,
        psm: Int,
        secure: Boolean = true,
    ): Result<L2capSocketResult> = runCatching {
        val clazz = BluetoothSocket::class.java
        val constructors: List<Constructor<*>> = runCatching {
            HiddenApiBypass.getDeclaredMethods(clazz)
            clazz.declaredConstructors.toList()
        }.getOrElse { clazz.declaredConstructors.toList() }

        val candidates: List<Pair<Array<Class<*>>, Array<Any?>>> = listOf(
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
            ) to arrayOf(TYPE_L2CAP, -1, secure, secure, device, psm, null),

            arrayOf(
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType!!,
                ParcelUuid::class.java,
            ) to arrayOf(TYPE_L2CAP, secure, secure, device, psm, null),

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
            ) to arrayOf(TYPE_L2CAP, -1, secure, secure, device, psm, null, false, false),
        )

        for ((index, candidate) in candidates.withIndex()) {
            val (paramTypes, args) = candidate
            val match = constructors.firstOrNull { it.parameterTypes.contentEquals(paramTypes) }
            if (match != null) {
                match.isAccessible = true
                val sock = match.newInstance(*args) as BluetoothSocket
                Log.i(TAG, "L2capSocketFactory: matched constructor #$index for PSM 0x${psm.toString(16)}")
                return@runCatching L2capSocketResult(sock, index)
            }
        }

        val sigSummary = constructors.joinToString("; ") { c ->
            c.parameterTypes.joinToString(",") { it.simpleName }
        }
        error("No matching BluetoothSocket constructor on this ROM. Found: [$sigSummary]")
    }
}
