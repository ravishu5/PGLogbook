package org.mdpeds.logbook.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import org.mdpeds.logbook.BuildConfig
import org.mdpeds.logbook.domain.logic.AppJson
import org.mdpeds.logbook.domain.model.SmtpConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared AES-256-GCM encrypted key/value storage backed by an Android Keystore key.
 */
internal class EncryptedKv(
    context: Context,
    prefsName: String,
    private val keyAlias: String,
) {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    @Synchronized
    fun write(name: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(name).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = cipher.iv + encrypted
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    @Synchronized
    fun read(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            val blob = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_LENGTH))
            String(cipher.doFinal(blob, IV_LENGTH, blob.size - IV_LENGTH), Charsets.UTF_8)
        } catch (_: Exception) {
            prefs.edit().remove(name).apply()
            null
        }
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
    }
}

/**
 * Small encrypted key/value store for session tokens. Values are AES-256-GCM encrypted with a
 * non-exportable Android Keystore key, so tokens are never stored in plain text.
 */
@Singleton
class SecureSessionStore @Inject constructor(@ApplicationContext context: Context) {
    private val kv = EncryptedKv(context, "secure_session", "pglogbook_session_key")

    fun write(name: String, value: String?) = kv.write(name, value)
    fun read(name: String): String? = kv.read(name)
    fun clear() = kv.clear()
}

/**
 * Encrypted persistent store for HOD-configured SMTP credentials (kept across sign-outs).
 * Falls back to build-time `SMTP_*` values from `local.properties` when none are saved in-app.
 */
@Singleton
class SmtpConfigStore @Inject constructor(@ApplicationContext context: Context) {
    private val kv = EncryptedKv(context, "smtp_config", "pglogbook_smtp_key")

    fun get(): SmtpConfig {
        val saved = kv.read(KEY)?.let { runCatching { AppJson.decodeFromString(SmtpConfig.serializer(), it) }.getOrNull() }
        if (saved != null && saved.isConfigured) return saved
        val buildDefault = SmtpConfig(
            host = BuildConfig.SMTP_HOST,
            port = BuildConfig.SMTP_PORT,
            username = BuildConfig.SMTP_USER,
            password = BuildConfig.SMTP_PASS,
            fromEmail = BuildConfig.SMTP_FROM,
            security = BuildConfig.SMTP_SECURITY.ifBlank { "SSL" },
        )
        return saved ?: buildDefault
    }

    fun save(config: SmtpConfig) {
        kv.write(KEY, AppJson.encodeToString(SmtpConfig.serializer(), config))
    }

    fun writePendingPkce(state: String, verifier: String) {
        kv.write(KEY_PKCE_STATE, state)
        kv.write(KEY_PKCE_VERIFIER, verifier)
    }

    fun consumePendingPkce(): Pair<String, String>? {
        val state = kv.read(KEY_PKCE_STATE)
        val verifier = kv.read(KEY_PKCE_VERIFIER)
        kv.write(KEY_PKCE_STATE, null)
        kv.write(KEY_PKCE_VERIFIER, null)
        return if (!state.isNullOrBlank() && !verifier.isNullOrBlank()) state to verifier else null
    }

    fun clear() {
        kv.clear()
    }

    private companion object {
        const val KEY = "config"
        const val KEY_PKCE_STATE = "pkce_state"
        const val KEY_PKCE_VERIFIER = "pkce_verifier"
    }
}
