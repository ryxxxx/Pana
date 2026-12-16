package app.pana.core.playback

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pana.core.model.JellyfinSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM credential vault for [JellyfinSession].
 * Transparently migrates and wipes any legacy plaintext `jellyfin_session` entry.
 */
object SecureSessionStore {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "pana_session_aes256_v1"
    private const val SECURE_PREFS = "pana_secure_prefs"
    private const val LEGACY_PREFS = "pana_prefs"
    private const val KEY_ENCRYPTED_SESSION = "enc_jellyfin_session"
    private const val KEY_LEGACY_SESSION = "jellyfin_session"
    private const val KEY_REQUIRE_HTTPS_EVERYWHERE = "require_https_everywhere"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128

    private val json = Json { ignoreUnknownKeys = true }

    fun isHttpsRequiredEverywhere(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_REQUIRE_HTTPS_EVERYWHERE, false)
    }

    fun setHttpsRequiredEverywhere(context: Context, required: Boolean) {
        context.applicationContext
            .getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REQUIRE_HTTPS_EVERYWHERE, required)
            .apply()
    }

    fun readSession(context: Context): JellyfinSession? {
        val appCtx = context.applicationContext
        val securePrefs = appCtx.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
        val encoded = securePrefs.getString(KEY_ENCRYPTED_SESSION, null)
        if (!encoded.isNullOrBlank()) {
            val decrypted = decryptString(encoded)
            if (!decrypted.isNullOrBlank()) {
                return runCatching { json.decodeFromString<JellyfinSession>(decrypted) }.getOrNull()
            }
        }

        // One-time transparent migration from legacy plaintext preference
        val legacyPrefs = appCtx.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val legacyRaw = legacyPrefs.getString(KEY_LEGACY_SESSION, null) ?: return null
        val migrated = runCatching { json.decodeFromString<JellyfinSession>(legacyRaw) }.getOrNull()
        legacyPrefs.edit().remove(KEY_LEGACY_SESSION).apply()
        if (migrated != null) {
            writeSession(appCtx, migrated)
        }
        return migrated
    }

    fun writeSession(context: Context, session: JellyfinSession?) {
        val appCtx = context.applicationContext
        val securePrefs = appCtx.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
        // Always ensure no plaintext copy lingers in legacy prefs
        appCtx.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LEGACY_SESSION)
            .apply()

        if (session == null) {
            securePrefs.edit().remove(KEY_ENCRYPTED_SESSION).apply()
            return
        }

        val rawJson = json.encodeToString(session)
        val encrypted = encryptString(rawJson)
        if (encrypted != null) {
            securePrefs.edit().putString(KEY_ENCRYPTED_SESSION, encrypted).apply()
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encryptString(plaintext: String): String? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    }.getOrNull()

    private fun decryptString(encoded: String): String? = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size <= GCM_IV_LENGTH) return null
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val ciphertext = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.getOrNull()
}
