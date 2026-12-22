package com.hcw7882.airpodsconnect.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hcw7882.airpodsconnect.protocol.AirPodsKeys
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and persists AirPods IRK & ENC keys (fetched via AACP 0x0030 -> 0x0031)
 * using Android Keystore AES/GCM/NoPadding.
 */
class KeyStoreKeyManager(context: Context) {
    companion object {
        private const val KEY_ALIAS = "airpods_connect_keys_aes"
        private const val PREFS_NAME = "airpods_keystore_prefs"
        private const val KEY_IRK = "enc_irk"
        private const val KEY_ENC = "enc_enc"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveKeys(keys: AirPodsKeys) {
        prefs.edit()
            .putString(KEY_IRK, encrypt(keys.irk))
            .putString(KEY_ENC, encrypt(keys.encKey))
            .apply()
    }

    fun loadKeys(): AirPodsKeys? {
        val irkBlob = prefs.getString(KEY_IRK, null) ?: return null
        val encBlob = prefs.getString(KEY_ENC, null) ?: return null
        return runCatching { AirPodsKeys(decrypt(irkBlob), decrypt(encBlob)) }.getOrNull()
    }

    fun hasKeys(): Boolean = prefs.contains(KEY_IRK) && prefs.contains(KEY_ENC)

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val combined = cipher.iv + cipher.doFinal(plain)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, 12)
        val ciphertext = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }
}
