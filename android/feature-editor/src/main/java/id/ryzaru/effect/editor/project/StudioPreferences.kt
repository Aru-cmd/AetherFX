package id.ryzaru.effect.editor.project

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StudioSettingsState(
    val defaultFps: Int = 30,
    val defaultMagnetic: Boolean = true,
    val forceTier3Override: Boolean = false,
    val apiEnabled: Boolean = false,
    val apiProtocol: String = PROTOCOL_OPENAI_COMPAT,
    val apiBaseUrl: String = "https://api.openai.com/v1",
    val apiModel: String = "gpt-4o-mini",
    val hasStoredApiKey: Boolean = false,
) {
    companion object {
        const val PROTOCOL_OPENAI_COMPAT = "openai_compat"
        const val PROTOCOL_GEMINI = "gemini"
    }
}

/**
 * Local studio preferences & Android Keystore AES-GCM encrypted BYOK API key store (ADR-011).
 * Security invariant: API keys stay strictly on-device and are NEVER serialized into `.aefx` files.
 */
class StudioPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): StudioSettingsState {
        return StudioSettingsState(
            defaultFps = prefs.getInt(KEY_DEFAULT_FPS, 30),
            defaultMagnetic = prefs.getBoolean(KEY_DEFAULT_MAGNETIC, true),
            forceTier3Override = prefs.getBoolean(KEY_FORCE_TIER3, false),
            apiEnabled = prefs.getBoolean(KEY_API_ENABLED, false),
            apiProtocol = prefs.getString(KEY_API_PROTOCOL, StudioSettingsState.PROTOCOL_OPENAI_COMPAT)
                ?: StudioSettingsState.PROTOCOL_OPENAI_COMPAT,
            apiBaseUrl = prefs.getString(KEY_API_BASE_URL, "https://api.openai.com/v1")
                ?: "https://api.openai.com/v1",
            apiModel = prefs.getString(KEY_API_MODEL, "gpt-4o-mini") ?: "gpt-4o-mini",
            hasStoredApiKey = !prefs.getString(KEY_API_KEY_ENC, null).isNullOrBlank(),
        )
    }

    fun updateGeneral(
        defaultFps: Int,
        defaultMagnetic: Boolean,
        forceTier3Override: Boolean,
    ): StudioSettingsState {
        prefs.edit()
            .putInt(KEY_DEFAULT_FPS, defaultFps)
            .putBoolean(KEY_DEFAULT_MAGNETIC, defaultMagnetic)
            .putBoolean(KEY_FORCE_TIER3, forceTier3Override)
            .apply()
        return load()
    }

    fun updateApiConfig(
        enabled: Boolean,
        protocol: String,
        baseUrl: String,
        model: String,
    ): StudioSettingsState {
        prefs.edit()
            .putBoolean(KEY_API_ENABLED, enabled)
            .putString(KEY_API_PROTOCOL, protocol)
            .putString(KEY_API_BASE_URL, baseUrl.trim())
            .putString(KEY_API_MODEL, model.trim())
            .apply()
        return load()
    }

    fun saveApiKey(plainKey: String): Boolean {
        val trimmed = plainKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey()
            return true
        }
        return runCatching {
            val secretKey = getOrCreateKeystoreSecretKey()
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + ciphertext.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            prefs.edit().putString(KEY_API_KEY_ENC, encoded).apply()
            true
        }.getOrDefault(false)
    }

    fun readApiKey(): String {
        val encoded = prefs.getString(KEY_API_KEY_ENC, null) ?: return ""
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return ""
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || 1 + ivLen >= combined.size) return ""
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val secretKey = getOrCreateKeystoreSecretKey()
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY_ENC).apply()
    }

    private fun getOrCreateKeystoreSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "aether_studio_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "aether_byok_aes_key"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_DEFAULT_FPS = "default_fps"
        private const val KEY_DEFAULT_MAGNETIC = "default_magnetic"
        private const val KEY_FORCE_TIER3 = "force_tier3"
        private const val KEY_API_ENABLED = "api_enabled"
        private const val KEY_API_PROTOCOL = "api_protocol"
        private const val KEY_API_BASE_URL = "api_base_url"
        private const val KEY_API_MODEL = "api_model"
        private const val KEY_API_KEY_ENC = "api_key_enc"
    }
}
