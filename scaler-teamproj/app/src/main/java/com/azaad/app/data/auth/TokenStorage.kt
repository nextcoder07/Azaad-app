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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "azaad_secure_auth")

interface TokenStorage {
    suspend fun saveSession(
        accessToken: String,
        refreshToken: String,
        userId: String,
        userEmail: String?,
        expiresAtEpochSec: Long,
    )

    fun getAccessToken(): String?
    suspend fun getRefreshToken(): String?
    suspend fun getUserId(): String?
    suspend fun getUserEmail(): String?
    suspend fun getExpiresAtEpochSec(): Long
    suspend fun clear()
}

/**
 * Persists refresh token encrypted via Android Keystore AES/GCM in DataStore.
 * Keeps the short-lived access token in memory only.
 */
class KeystoreTokenStorage(
    private val context: Context,
) : TokenStorage {
    private val mutex = Mutex()

    @Volatile
    private var inMemoryAccessToken: String? = null

    @Volatile
    private var inMemoryExpiresAtEpochSec: Long = 0L

    private val encryptedRefreshKey = stringPreferencesKey("enc_refresh_token")
    private val userIdKey = stringPreferencesKey("user_id")
    private val userEmailKey = stringPreferencesKey("user_email")

    override suspend fun saveSession(
        accessToken: String,
        refreshToken: String,
        userId: String,
        userEmail: String?,
        expiresAtEpochSec: Long,
    ) {
        mutex.withLock {
            inMemoryAccessToken = accessToken
            inMemoryExpiresAtEpochSec = expiresAtEpochSec
            val encrypted = encrypt(refreshToken)
            context.authDataStore.edit { prefs ->
                prefs[encryptedRefreshKey] = encrypted
                prefs[userIdKey] = userId
                if (userEmail != null) {
                    prefs[userEmailKey] = userEmail
                } else {
                    prefs.remove(userEmailKey)
                }
            }
        }
    }

    override fun getAccessToken(): String? = inMemoryAccessToken

    override suspend fun getRefreshToken(): String? = mutex.withLock {
        val prefs = context.authDataStore.data.first()
        val encoded = prefs[encryptedRefreshKey] ?: return@withLock null
        runCatching { decrypt(encoded) }.getOrNull()
    }

    override suspend fun getUserId(): String? =
        context.authDataStore.data.first()[userIdKey]

    override suspend fun getUserEmail(): String? =
        context.authDataStore.data.first()[userEmailKey]

    override suspend fun getExpiresAtEpochSec(): Long = inMemoryExpiresAtEpochSec

    override suspend fun clear() {
        mutex.withLock {
            inMemoryAccessToken = null
            inMemoryExpiresAtEpochSec = 0L
            context.authDataStore.edit { it.clear() }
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
        private const val KEY_ALIAS = "azaad_refresh_token_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
