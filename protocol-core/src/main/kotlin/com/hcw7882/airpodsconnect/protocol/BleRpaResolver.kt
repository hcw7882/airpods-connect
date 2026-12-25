package com.hcw7882.airpodsconnect.protocol

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

enum class IrkByteOrder {
    REVERSED,
    CANONICAL,
}

data class RpaResolution(
    val matched: Boolean,
    val matchedByteOrder: IrkByteOrder? = null,
)

/**
 * Pure-JVM Bluetooth Core Spec `ah(IRK, prand)` Resolvable Private Address (RPA) verifier.
 *
 * Apple `0x0031` MagicAccIRK byte order can differ from canonical Bluetooth stack ordering,
 * so this resolver tries the cached orientation first (falling back to REVERSED then CANONICAL)
 * and caches only the matched orientation alongside a non-secret hash fingerprint.
 * Zero android.* imports.
 */
class BleRpaResolver {
    private val lock = Any()
    private var cachedIrkFingerprint: Int? = null
    private var cachedByteOrder: IrkByteOrder? = null

    fun resolve(macAddress: String, irk: ByteArray): RpaResolution {
        if (irk.size != 16) return RpaResolution(false)
        val addrBytes = parseMacBytes(macAddress) ?: return RpaResolution(false)
        // Bluetooth Core Spec: RPA has two MSB bits of first octet set to 01 (0x40..0x7F)
        if ((addrBytes[0].toInt() and 0xC0) != 0x40) return RpaResolution(false)

        val prand = byteArrayOf(addrBytes[0], addrBytes[1], addrBytes[2])
        val fingerprint = irk.contentHashCode()
        val preferredOrder = synchronized(lock) {
            if (cachedIrkFingerprint == fingerprint) cachedByteOrder else null
        }

        val candidates = when (preferredOrder) {
            IrkByteOrder.CANONICAL -> listOf(IrkByteOrder.CANONICAL, IrkByteOrder.REVERSED)
            else -> listOf(IrkByteOrder.REVERSED, IrkByteOrder.CANONICAL)
        }

        for (order in candidates) {
            val key16 = if (order == IrkByteOrder.REVERSED) irk.reversedArray() else irk
            val hash = runCatching { computeAhHash(prand, key16) }.getOrNull() ?: continue
            if (hash[0] == addrBytes[3] && hash[1] == addrBytes[4] && hash[2] == addrBytes[5]) {
                synchronized(lock) {
                    cachedIrkFingerprint = fingerprint
                    cachedByteOrder = order
                }
                return RpaResolution(matched = true, matchedByteOrder = order)
            }
        }
        return RpaResolution(false)
    }

    fun matches(macAddress: String, irk: ByteArray): Boolean = resolve(macAddress, irk).matched

    fun cachedByteOrder(): IrkByteOrder? = synchronized(lock) { cachedByteOrder }

    fun resetCache() {
        synchronized(lock) {
            cachedIrkFingerprint = null
            cachedByteOrder = null
        }
    }

    companion object {
        fun isResolvablePrivateAddress(macAddress: String): Boolean {
            val addrBytes = parseMacBytes(macAddress) ?: return false
            return (addrBytes[0].toInt() and 0xC0) == 0x40
        }

        /**
         * Computes Bluetooth Core Spec `ah(k, r)` = rightmost 24 bits of AES-128-ECB(k, 0^104 || r).
         */
        fun computeAhHash(prand3Bytes: ByteArray, key16: ByteArray): ByteArray {
            require(prand3Bytes.size == 3 && key16.size == 16)
            val inputBlock = ByteArray(16)
            inputBlock[13] = prand3Bytes[0]
            inputBlock[14] = prand3Bytes[1]
            inputBlock[15] = prand3Bytes[2]

            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key16, "AES"))
            val encrypted = cipher.doFinal(inputBlock)
            return byteArrayOf(encrypted[13], encrypted[14], encrypted[15])
        }

        /**
         * Generates a deterministic RPA for unit tests under the selected IRK byte order.
         */
        fun generateRpa(
            prand3Bytes: ByteArray,
            irk: ByteArray,
            byteOrder: IrkByteOrder = IrkByteOrder.REVERSED,
        ): String {
            require(prand3Bytes.size == 3 && irk.size == 16)
            val prand0 = ((prand3Bytes[0].toInt() and 0x3F) or 0x40).toByte()
            val normalizedPrand = byteArrayOf(prand0, prand3Bytes[1], prand3Bytes[2])
            val key16 = if (byteOrder == IrkByteOrder.REVERSED) irk.reversedArray() else irk
            val hash = computeAhHash(normalizedPrand, key16)
            val mac = byteArrayOf(prand0, prand3Bytes[1], prand3Bytes[2], hash[0], hash[1], hash[2])
            return mac.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        }

        private fun parseMacBytes(mac: String): ByteArray? {
            val parts = mac.split(":")
            if (parts.size != 6) return null
            if (parts.any { it.length != 2 }) return null
            return runCatching {
                ByteArray(6) { idx -> parts[idx].toInt(16).toByte() }
            }.getOrNull()
        }
    }
}
