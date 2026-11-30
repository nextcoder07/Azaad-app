package com.azaad.app.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.localConfigDataStore: DataStore<Preferences> by preferencesDataStore(name = "azaad_local_config")

interface LocalApiKeyStorage {
    val hasOpenAiKeyFlow: Flow<Boolean>
    suspend fun saveOpenAiApiKey(apiKey: String)
    suspend fun getOpenAiApiKey(): String?
    suspend fun clearOpenAiApiKey()
    suspend fun hasOpenAiApiKey(): Boolean
    suspend fun isCustomKeySet(): Boolean
}

/**
 * Stores the user-entered OpenAI API key locally on-device encrypted with Android Keystore AES/GCM.
 * Never logs or exposes the key in plain preferences or APK resources.
 */
class KeystoreLocalApiKeyStorage(
    private val context: Context,
) : LocalApiKeyStorage {
    private val mutex = Mutex()
    private val encryptedOpenAiKey = stringPreferencesKey("enc_openai_api_key")

    @Volatile
    private var cachedKey: String? = null

    override val hasOpenAiKeyFlow: Flow<Boolean> = context.localConfigDataStore.data.map { prefs ->
        !prefs[encryptedOpenAiKey].isNullOrBlank() || com.azaad.app.BuildConfig.DEFAULT_OPENAI_API_KEY.isNotBlank()
    }

    override suspend fun saveOpenAiApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        require(trimmed.isNotEmpty()) { "OpenAI API key cannot be empty." }
        mutex.withLock {
            val encrypted = encrypt(trimmed)
            cachedKey = trimmed
            context.localConfigDataStore.edit { prefs ->
                prefs[encryptedOpenAiKey] = encrypted
            }
        }
    }

    override suspend fun getOpenAiApiKey(): String? {
        cachedKey?.let { return it }
        return mutex.withLock {
            cachedKey?.let { return@withLock it }
            val prefs = context.localConfigDataStore.data.first()
            val encoded = prefs[encryptedOpenAiKey]
            val decrypted = encoded?.let { runCatching { decrypt(it) }.getOrNull() }
            val resolved = if (!decrypted.isNullOrBlank()) {
                decrypted
            } else if (com.azaad.app.BuildConfig.DEFAULT_OPENAI_API_KEY.isNotBlank()) {
                com.azaad.app.BuildConfig.DEFAULT_OPENAI_API_KEY
            } else {
                null
            }
            cachedKey = resolved
            resolved
        }
    }

    override suspend fun hasOpenAiApiKey(): Boolean = !getOpenAiApiKey().isNullOrBlank()

    override suspend fun isCustomKeySet(): Boolean {
        val prefs = context.localConfigDataStore.data.first()
        return !prefs[encryptedOpenAiKey].isNullOrBlank()
    }

    override suspend fun clearOpenAiApiKey() {
        mutex.withLock {
            cachedKey = null
            context.localConfigDataStore.edit { prefs ->
                prefs.remove(encryptedOpenAiKey)
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
        buffer.putInt(iv.size)
        buffer.put(iv)
        buffer.put(ciphertext)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(raw)
        val ivSize = buffer.int
        require(ivSize in 12..16) { "Invalid IV size" }
        val iv = ByteArray(ivSize)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "azaad_openai_key_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
