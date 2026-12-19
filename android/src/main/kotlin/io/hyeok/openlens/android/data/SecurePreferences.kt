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

    /** Separate cache slot used only by external auto TicketProvider plugins (never treated as a manual ticket). */
    var autoTicketCacheJson: String
        get() = getSecret(KEY_AUTO_TICKET_CACHE)
        set(value) = putSecret(KEY_AUTO_TICKET_CACHE, value)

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
        get() = prefs.getString(KEY_TRANSLATE_LANG, defaultTranslateLang()) ?: defaultTranslateLang()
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

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    var starPromptDismissed: Boolean
        get() = prefs.getBoolean(KEY_STAR_PROMPT_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_STAR_PROMPT_DISMISSED, value).apply()

    /** Whether Live sessions include the Google Search tool (user setting; never changed automatically). */
    var liveGoogleSearch: Boolean
        get() = prefs.getBoolean(KEY_LIVE_GOOGLE_SEARCH, true)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_GOOGLE_SEARCH, value).apply()

    /**
     * `thinkingConfig.thinkingLevel` for Live 1 sessions: `"LOW"` (default) or `""` (off / MINIMAL).
     * Automatically dropped to `null` (MINIMAL) on `gemini-4-live` fallbacks where LOW stalled tools.
     */
    var liveThinkingLevel: String
        get() = prefs.getString(KEY_LIVE_THINKING_LEVEL, DEFAULT_THINKING_LEVEL) ?: DEFAULT_THINKING_LEVEL
        set(value) = prefs.edit().putString(KEY_LIVE_THINKING_LEVEL, value).apply()

    /**
     * Epoch millis (next Pacific Time midnight) until which `gemini-live-1` is treated as RPD-exhausted
     * and sessions jump straight to `gemini-4-live` without paying a failed handshake round-trip.
     */
    var live1ExhaustedUntilMs: Long
        get() = prefs.getLong(KEY_LIVE1_EXHAUSTED_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_LIVE1_EXHAUSTED_UNTIL, value).apply()

    /** Check GitHub Releases automatically on app launch for newer APK versions. */
    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()

    /** Release tag the user chose to skip (e.g. "v0.2.0"); manual update check still shows it. */
    var skippedUpdateTag: String
        get() = prefs.getString(KEY_SKIPPED_UPDATE_TAG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SKIPPED_UPDATE_TAG, value).apply()

    /** Sends proactivity {proactiveAudio, proactiveVideo} on gemini-4-live sessions. */
    var liveProactiveVideo: Boolean
        get() = prefs.getBoolean(KEY_LIVE_PROACTIVE_VIDEO, true)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_PROACTIVE_VIDEO, value).apply()

    /** Mutes glasses BLE mic during A2DP speaker playback (+ tail) to prevent open-ear self-echo loops. */
    var echoSuppressionEnabled: Boolean
        get() = prefs.getBoolean(KEY_ECHO_SUPPRESSION, true)
        set(value) = prefs.edit().putBoolean(KEY_ECHO_SUPPRESSION, value).apply()

    /**
     * Continuous vision source. `false` (default): RTSP video with the phone's microphone, since the
     * firmware refuses its own microphone while streaming. `true`: keep the glasses microphone and
     * send BLE snapshots instead; the microphone then pauses for roughly two seconds per frame.
     */
    var liveVisionGlassesMic: Boolean
        get() = prefs.getBoolean(KEY_LIVE_VISION_GLASSES_MIC, false)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_VISION_GLASSES_MIC, value).apply()

    /** How much the assistant says per answer: "brief" | "normal" | "detailed". */
    var answerDetail: String
        get() = prefs.getString(KEY_ANSWER_DETAIL, "normal") ?: "normal"
        set(value) = prefs.edit().putString(KEY_ANSWER_DETAIL, value).apply()

    /**
     * How fast the assistant is asked to speak: "normal" | "fast" | "very_fast". This is an instruction
     * to the model. Speeding playback up on the phone is not an option: the Live API streams speech at
     * its spoken pace, so faster playback runs out of audio and stutters (tried at 1.2x).
     */
    var speechPace: String
        get() = prefs.getString(KEY_SPEECH_PACE, "fast") ?: "fast"
        set(value) = prefs.edit().putString(KEY_SPEECH_PACE, value).apply()

    /** Days a plain snapshot stays on the phone before it is deleted; 0 keeps everything. */
    var snapshotRetentionDays: Int
        get() = prefs.getInt(KEY_SNAPSHOT_RETENTION_DAYS, 7)
        set(value) = prefs.edit().putInt(KEY_SNAPSHOT_RETENTION_DAYS, value).apply()

    /**
     * How a tool snapshot reaches the model: "fn_parts" (inside the function response),
     * "client_content" (ordered content, then the response), "realtime_delay" (realtime frame, a
     * pause, then the response) or "realtime" (frame and response back to back).
     */
    var snapshotDelivery: String
        get() = prefs.getString(KEY_SNAPSHOT_DELIVERY, DEFAULT_SNAPSHOT_DELIVERY) ?: DEFAULT_SNAPSHOT_DELIVERY
        set(value) = prefs.edit().putString(KEY_SNAPSHOT_DELIVERY, value).apply()

    /**
     * Experimental: shorten the BLE connection interval for snapshot transfers. Off by default: on
     * firmware 1.00.06 the glasses twice stopped answering the moment the update took effect.
     */
    var bleBoostForSnapshot: Boolean
        get() = prefs.getBoolean(KEY_BLE_BOOST, false)
        set(value) = prefs.edit().putBoolean(KEY_BLE_BOOST, value).apply()

    /** Local user-binding ID presented via `0x71 [03]` / `[02]` after `0x72` auth. */
    var glassesBindId: String
        get() = prefs.getString(KEY_GLASSES_BIND_ID, DEFAULT_GLASSES_BIND_ID) ?: DEFAULT_GLASSES_BIND_ID
        set(value) = prefs.edit().putString(KEY_GLASSES_BIND_ID, value.ifBlank { DEFAULT_GLASSES_BIND_ID }).apply()

    // Button remap selections stored as string keys matching RemapAction names
    var remapAiSingleIdle: String
        get() = prefs.getString(KEY_REMAP_SINGLE_IDLE, "START_VOICE_LIVE") ?: "START_VOICE_LIVE"
        set(value) = prefs.edit().putString(KEY_REMAP_SINGLE_IDLE, value).apply()

    var remapAiSingleActive: String
        get() = prefs.getString(KEY_REMAP_SINGLE_ACTIVE, "STOP_SESSION") ?: "STOP_SESSION"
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

        const val DEFAULT_LIVE_MODEL = "gemini-live-1"
        const val DEFAULT_TRANSLATE_MODEL = "gemini-4-live-translate"
        const val DEFAULT_THINKING_LEVEL = "LOW"
        const val DEFAULT_GLASSES_BIND_ID = "openlens0000000001"

        fun defaultTranslateLang(): String =
            if (java.util.Locale.getDefault().language == "ko") "ko" else "en"

        private const val KEY_API_KEY = "sec_api_key"
        private const val KEY_MANUAL_TICKET = "sec_manual_ticket"
        private const val KEY_AUTO_TICKET_CACHE = "sec_auto_ticket_cache"
        private const val KEY_DEVICE_MAC = "device_mac"
        private const val KEY_LIVE_GOOGLE_SEARCH = "live_google_search"
        private const val KEY_LIVE_THINKING_LEVEL = "live_thinking_level"
        private const val KEY_LIVE1_EXHAUSTED_UNTIL = "live1_exhausted_until"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_SKIPPED_UPDATE_TAG = "skipped_update_tag"
        private const val KEY_LIVE_PROACTIVE_VIDEO = "live_proactive_video"
        private const val KEY_ECHO_SUPPRESSION = "echo_suppression"
        private const val KEY_LIVE_VISION_GLASSES_MIC = "live_vision_glasses_mic"
        private const val KEY_ANSWER_DETAIL = "answer_detail"
        private const val KEY_SNAPSHOT_DELIVERY = "snapshot_delivery"
        private const val KEY_BLE_BOOST = "ble_boost_for_snapshot"
        const val DEFAULT_SNAPSHOT_DELIVERY = "fn_parts"
        private const val KEY_SPEECH_PACE = "speech_pace"
        private const val KEY_SNAPSHOT_RETENTION_DAYS = "snapshot_retention_days"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_LIVE_MODEL = "live_model"
        private const val KEY_TRANSLATE_MODEL = "translate_model"
        private const val KEY_VOICE_NAME = "voice_name"
        private const val KEY_TRANSLATE_LANG = "translate_lang"
        private const val KEY_WAKE_WORD = "wake_word"
        private const val KEY_QUIET_MODE = "quiet_mode"
        private const val KEY_AUTO_WAKE = "auto_wake"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_STAR_PROMPT_DISMISSED = "star_prompt_dismissed"
        private const val KEY_GLASSES_BIND_ID = "glasses_bind_id"
        private const val KEY_REMAP_SINGLE_IDLE = "remap_single_idle"
        private const val KEY_REMAP_SINGLE_ACTIVE = "remap_single_active"
        private const val KEY_REMAP_DOUBLE = "remap_double"
        private const val KEY_REMAP_WAKE = "remap_wake"
    }
}
