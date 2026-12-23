package com.metagemini.live.adapter

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-backend secret storage. Ciphertext lives in a private SharedPreferences file;
 * the AES-GCM key never leaves Android Keystore. Callers never log secret values.
 */
class BackendCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSecret(backendId: BackendId, secretName: String = SECRET_API_KEY): String {
        val packed = prefs.getString(storageKey(backendId, secretName), null) ?: return ""
        return runCatching { decrypt(packed) }
            .onFailure { Log.w(TAG, "Failed to decrypt credential for ${backendId.wireValue}") }
            .getOrDefault("")
    }

    fun putSecret(backendId: BackendId, value: String, secretName: String = SECRET_API_KEY) {
        val trimmed = value.trim()
        val editor = prefs.edit()
        if (trimmed.isEmpty()) {
            editor.remove(storageKey(backendId, secretName))
        } else {
            editor.putString(storageKey(backendId, secretName), encrypt(trimmed))
        }
        editor.apply()
    }

    fun hasSecret(backendId: BackendId, secretName: String = SECRET_API_KEY): Boolean {
        return getSecret(backendId, secretName).isNotBlank()
    }

    fun clear(backendId: BackendId) {
        val prefix = "${backendId.wireValue}."
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, packed, 0, iv.size)
        System.arraycopy(ciphertext, 0, packed, iv.size, ciphertext.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(packedBase64: String): String {
        val packed = Base64.decode(packedBase64, Base64.NO_WRAP)
        require(packed.size > GCM_IV_BYTES) { "Truncated credential blob" }
        val iv = packed.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = packed.copyOfRange(GCM_IV_BYTES, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val SECRET_API_KEY = "api_key"

        private const val TAG = "BackendCredentialStore"
        private const val PREFS_NAME = "meta_gemini_backend_credentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "meta_gemini_backend_credential_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128

        fun storageKey(backendId: BackendId, secretName: String): String {
            return "${backendId.wireValue}.$secretName"
        }
    }
}
