package io.hyeok.openlens.android.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores sensitive user secrets (BYOK API key, manual Mode 2 ticket JSON, HA token)
 * encrypted with an Android Keystore AES-256-GCM key, plus non-sensitive app preferences.
 */
class SecurePreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // --- Encrypted secrets ---
    var apiKey: String
        get() = getSecret(KEY_API_KEY)
        set(value) = putSecret(KEY_API_KEY, value)

    var manualTicketJson: String
        get() = getSecret(KEY_MANUAL_TICKET)
        set(value) = putSecret(KEY_MANUAL_TICKET, value)

    var haWebhookToken: String
        get() = getSecret(KEY_HA_TOKEN)
        set(value) = putSecret(KEY_HA_TOKEN, value)

    // --- General settings ---
    var savedDeviceMac: String
        get() = prefs.getString(KEY_DEVICE_MAC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_MAC, value).apply()

    var savedDeviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value).apply()

    var liveModelId: String
        get() = prefs.getString(KEY_LIVE_MODEL, DEFAULT_LIVE_MODEL) ?: DEFAULT_LIVE_MODEL
        set(value) = prefs.edit().putString(KEY_LIVE_MODEL, value).apply()

    var translateModelId: String
        get() = prefs.getString(KEY_TRANSLATE_MODEL, DEFAULT_TRANSLATE_MODEL) ?: DEFAULT_TRANSLATE_MODEL
        set(value) = prefs.edit().putString(KEY_TRANSLATE_MODEL, value).apply()

    var voiceName: String
        get() = prefs.getString(KEY_VOICE_NAME, "Puck") ?: "Puck"
        set(value) = prefs.edit().putString(KEY_VOICE_NAME, value).apply()

    var translateTargetLang: String
        get() = prefs.getString(KEY_TRANSLATE_LANG, "ko") ?: "ko"
        set(value) = prefs.edit().putString(KEY_TRANSLATE_LANG, value).apply()

    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAKE_WORD, true)
        set(value) = prefs.edit().putBoolean(KEY_WAKE_WORD, value).apply()

    /** Mutes app-side sound cues & TTS voice playback (advanced silent / quiet mode). */
    var quietMode: Boolean
        get() = prefs.getBoolean(KEY_QUIET_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_QUIET_MODE, value).apply()

    var autoWakeOnConnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_WAKE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_WAKE, value).apply()

    var haWebhookUrl: String
        get() = prefs.getString(KEY_HA_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HA_URL, value).apply()

    // Button remap selections stored as string keys matching RemapAction names
    var remapAiSingleIdle: String
        get() = prefs.getString(KEY_REMAP_SINGLE_IDLE, "START_VOICE_LIVE") ?: "START_VOICE_LIVE"
        set(value) = prefs.edit().putString(KEY_REMAP_SINGLE_IDLE, value).apply()

    var remapAiSingleActive: String
        get() = prefs.getString(KEY_REMAP_SINGLE_ACTIVE, "STOP_OR_INTERRUPT") ?: "STOP_OR_INTERRUPT"
        set(value) = prefs.edit().putString(KEY_REMAP_SINGLE_ACTIVE, value).apply()

    var remapAiDouble: String
        get() = prefs.getString(KEY_REMAP_DOUBLE, "CAPTURE_SNAPSHOT_AND_ASK") ?: "CAPTURE_SNAPSHOT_AND_ASK"
        set(value) = prefs.edit().putString(KEY_REMAP_DOUBLE, value).apply()

    var remapWakeWord: String
        get() = prefs.getString(KEY_REMAP_WAKE, "START_VOICE_LIVE") ?: "START_VOICE_LIVE"
        set(value) = prefs.edit().putString(KEY_REMAP_WAKE, value).apply()

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun putSecret(key: String, plainText: String) {
        if (plainText.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val enc = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + enc.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
            val b64 = Base64.encodeToString(combined, Base64.NO_WRAP)
            prefs.edit().putString(key, b64).apply()
        }
    }

    private fun getSecret(key: String): String {
        val b64 = prefs.getString(key, null) ?: return ""
        return runCatching {
            val combined = Base64.decode(b64, Base64.NO_WRAP)
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val enc = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        }.getOrDefault("")
    }

    companion object {
        private const val PREFS_NAME = "openlens_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "openlens_master_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        const val DEFAULT_LIVE_MODEL = "gemini-4-live"
        const val DEFAULT_TRANSLATE_MODEL = "gemini-4-live-translate"

        private const val KEY_API_KEY = "sec_api_key"
        private const val KEY_MANUAL_TICKET = "sec_manual_ticket"
        private const val KEY_HA_TOKEN = "sec_ha_token"
        private const val KEY_DEVICE_MAC = "device_mac"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_LIVE_MODEL = "live_model"
        private const val KEY_TRANSLATE_MODEL = "translate_model"
        private const val KEY_VOICE_NAME = "voice_name"
        private const val KEY_TRANSLATE_LANG = "translate_lang"
        private const val KEY_WAKE_WORD = "wake_word"
        private const val KEY_QUIET_MODE = "quiet_mode"
        private const val KEY_AUTO_WAKE = "auto_wake"
        private const val KEY_HA_URL = "ha_url"
        private const val KEY_REMAP_SINGLE_IDLE = "remap_single_idle"
        private const val KEY_REMAP_SINGLE_ACTIVE = "remap_single_active"
        private const val KEY_REMAP_DOUBLE = "remap_double"
        private const val KEY_REMAP_WAKE = "remap_wake"
    }
}
