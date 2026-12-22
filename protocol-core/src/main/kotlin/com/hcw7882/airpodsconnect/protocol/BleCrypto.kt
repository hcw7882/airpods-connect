package com.hcw7882.airpodsconnect.protocol

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM cryptographic helpers for Apple BLE Continuity:
 * 1. Bluetooth Core Spec RPA verification (`ah(k, r)`) using reversed-key `MagicAccIRK`.
 * 2. AES-128-ECB decryption of the 16-byte Continuity Proximity Pairing tail using `MagicAccEncKey`
 *    (equivalent to AES-128-CBC with zero IV for a single 16-byte block).
 */
object BleCrypto {

    /**
     * Verifies whether a BLE Resolvable Private Address (XX:XX:XX:XX:XX:XX)
     * belongs to the AirPods owning [magicAccIrk].
     */
    fun verifyRpa(macAddress: String, magicAccIrk: ByteArray): Boolean {
        if (magicAccIrk.size != 16) return false
        val addrBytes = parseMacBytes(macAddress) ?: return false

        // RPA must have the two MSBs of the first octet set to 01 (0x40..0x7F)
        if ((addrBytes[0].toInt() and 0xC0) != 0x40) return false

        // prand is addr[0..2]; expected hash is addr[3..5]
        val inputBlock = ByteArray(16)
        inputBlock[13] = addrBytes[0]
        inputBlock[14] = addrBytes[1]
        inputBlock[15] = addrBytes[2]

        val reversedKey = magicAccIrk.reversedArray()
        val encrypted = aesEcbEncrypt(reversedKey, inputBlock)

        return encrypted[13] == addrBytes[3] &&
            encrypted[14] == addrBytes[4] &&
            encrypted[15] == addrBytes[5]
    }

    /**
     * Computes a valid RPA for a given [prand3Bytes] and [magicAccIrk] (useful for deterministic unit tests).
     */
    fun generateRpa(prand3Bytes: ByteArray, magicAccIrk: ByteArray): String {
        require(prand3Bytes.size == 3 && magicAccIrk.size == 16)
        val prand0 = ((prand3Bytes[0].toInt() and 0x3F) or 0x40).toByte()
        val inputBlock = ByteArray(16)
        inputBlock[13] = prand0
        inputBlock[14] = prand3Bytes[1]
        inputBlock[15] = prand3Bytes[2]

        val encrypted = aesEcbEncrypt(magicAccIrk.reversedArray(), inputBlock)
        val mac = byteArrayOf(prand0, prand3Bytes[1], prand3Bytes[2], encrypted[13], encrypted[14], encrypted[15])
        return mac.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
    }

    /**
     * Decrypts the 16-byte encrypted tail (bytes 11..26) of an Apple Continuity Proximity Pairing (0x07)
     * advertisement using the 16-byte [magicAccEncKey] obtained from AACP opcode 0x0031.
     */
    fun decryptProximityPayload(encrypted16: ByteArray, magicAccEncKey: ByteArray): ByteArray? {
        if (encrypted16.size != 16 || magicAccEncKey.size != 16) return null
        return runCatching { aesEcbDecrypt(magicAccEncKey, encrypted16) }.getOrNull()
    }

    /**
     * Encrypts a 16-byte Proximity Pairing payload block with [magicAccEncKey] for deterministic unit tests.
     */
    fun encryptProximityPayload(plain16: ByteArray, magicAccEncKey: ByteArray): ByteArray {
        require(plain16.size == 16 && magicAccEncKey.size == 16)
        return aesEcbEncrypt(magicAccEncKey, plain16)
    }

    private fun aesEcbEncrypt(key16: ByteArray, block16: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key16, "AES"))
        return cipher.doFinal(block16)
    }

    private fun aesEcbDecrypt(key16: ByteArray, block16: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key16, "AES"))
        return cipher.doFinal(block16)
    }

    private fun parseMacBytes(mac: String): ByteArray? {
        val parts = mac.split(":")
        if (parts.size != 6) return null
        return runCatching {
            ByteArray(6) { idx -> parts[idx].toInt(16).toByte() }
        }.getOrNull()
    }
}
