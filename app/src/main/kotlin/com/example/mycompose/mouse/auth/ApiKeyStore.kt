package com.example.mycompose.mouse.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the user's Gemini API key encrypted with an AndroidKeyStore AES-256-GCM key,
 * alongside non-secret Live session configuration (model ID, prompt, language, timeout).
 * Never logs or hardcodes raw API keys.
 */
class ApiKeyStore(context: Context) {

    enum class CursorAvatar(
        val label: String,
        val defaultVoiceName: String,
        val personaHint: String,
    ) {
        ROCKET_POINTER(
            label = "Rocket Pointer",
            defaultVoiceName = "Aoede",
            personaHint = "",
        ),
        ALADDIN_GENIE(
            label = "Genie Character",
            defaultVoiceName = "Puck",
            personaHint = "Voice persona: upbeat, warm, playful Genie — energetic, charming, and concise.",
        ),
        IRON_MAN(
            label = "Iron Man",
            defaultVoiceName = "Charon",
            personaHint = "Voice persona: sharp, confident, witty Iron Man (Tony Stark) — calm, authoritative, and concise.",
        ),
    }

    enum class CursorAnimation(val label: String) {
        GENIE_SPARKLES("Genie Rocket"),
        TRAIL("Comet Trail"),
        SPRING("Spring Bounce"),
        GLIDE("Smooth Glide"),
        SNAPPY("Instant Snap"),
    }

    enum class CursorColor(val label: String, val argb: Int) {
        BLUE("Nexus Blue", 0xFF459DFF.toInt()),
        EMERALD("Emerald", 0xFF14BD79.toInt()),
        VIOLET("Violet", 0xFF8E6BFF.toInt()),
        CORAL("Coral", 0xFFFF4D6A.toInt()),
        AMBER("Amber", 0xFFFFB020.toInt()),
        WHITE("Pure White", 0xFFFFFFFF.toInt()),
    }

    enum class CursorSize(val label: String, val dp: Int) {
        SMALL("Compact", 36),
        MEDIUM("Standard", 44),
        LARGE("Large", 56),
    }

    data class CursorConfig(
        val avatar: CursorAvatar = CursorAvatar.ALADDIN_GENIE,
        val voiceName: String = VOICE_AUTO,
        val animation: CursorAnimation = CursorAnimation.GENIE_SPARKLES,
        val color: CursorColor = CursorColor.BLUE,
        val size: CursorSize = CursorSize.MEDIUM,
        val sparkles: Boolean = true,
        val idleSway: Boolean = true,
        val tapPulse: Boolean = true,
        val dynamicSize: Boolean = true,
        val floatingButtonEnabled: Boolean = true,
    ) {
        fun resolvedVoiceName(): String =
            if (voiceName.isBlank() || voiceName == VOICE_AUTO) avatar.defaultVoiceName else voiceName
    }

    enum class Provider(
        val id: String,
        val label: String,
        val defaultModel: String,
        val defaultBaseUrl: String,
        val suggestedModels: List<String>,
        val keyHint: String,
    ) {
        GEMINI_LIVE(
            id = "gemini_live",
            label = "Gemini Live",
            defaultModel = DEFAULT_MODEL_ID,
            defaultBaseUrl = "",
            suggestedModels = SUGGESTED_MODELS,
            keyHint = "AIza...",
        ),
        OPENAI_COMPATIBLE(
            id = "openai",
            label = "OpenAI / Compatible",
            defaultModel = "gpt-4o-mini",
            defaultBaseUrl = "https://api.openai.com/v1",
            suggestedModels = listOf("gpt-4o-mini", "gpt-4o", "google/gemini-2.5-flash"),
            keyHint = "sk-...",
        ),
        ANTHROPIC(
            id = "anthropic",
            label = "Anthropic Claude",
            defaultModel = "claude-3-7-sonnet-latest",
            defaultBaseUrl = "https://api.anthropic.com/v1",
            suggestedModels = listOf("claude-3-7-sonnet-latest", "claude-3-5-haiku-latest"),
            keyHint = "sk-ant-...",
        ),
        ;

        companion object {
            fun fromId(raw: String?): Provider =
                entries.firstOrNull { it.id == raw } ?: GEMINI_LIVE
        }
    }

    data class LiveConfig(
        val modelId: String = DEFAULT_MODEL_ID,
        val systemPrompt: String = "",
        val language: String = DEFAULT_LANGUAGE,
        val maxSessionMinutes: Int = DEFAULT_MAX_SESSION_MINUTES,
        val vadIgnoreRoomNoise: Boolean = false,
        val provider: Provider = Provider.GEMINI_LIVE,
        val baseUrl: String = "",
    )

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasApiKey(provider: Provider = getLiveConfig().provider): Boolean =
        !getApiKey(provider).isNullOrBlank()

    fun saveApiKey(rawKey: String, provider: Provider = getLiveConfig().provider) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey(provider)
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(trimmed.toByteArray(StandardCharsets.UTF_8))

        val (ivKey, cipherKey) = keyPrefsFor(provider)
        prefs.edit()
            .putString(ivKey, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(cipherKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    fun getApiKey(provider: Provider = getLiveConfig().provider): String? {
        val (ivKey, cipherKey) = keyPrefsFor(provider)
        val ivEncoded = prefs.getString(ivKey, null)
            ?: if (provider == Provider.GEMINI_LIVE) prefs.getString(KEY_IV, null) else null
            ?: return null
        val cipherEncoded = prefs.getString(cipherKey, null)
            ?: if (provider == Provider.GEMINI_LIVE) prefs.getString(KEY_CIPHER, null) else null
            ?: return null
        return runCatching {
            val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
            val encrypted = Base64.decode(cipherEncoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun clearApiKey(provider: Provider = getLiveConfig().provider) {
        val (ivKey, cipherKey) = keyPrefsFor(provider)
        val editor = prefs.edit().remove(ivKey).remove(cipherKey)
        if (provider == Provider.GEMINI_LIVE) {
            editor.remove(KEY_IV).remove(KEY_CIPHER)
        }
        editor.apply()
    }

    fun maskedKeyPreview(provider: Provider = getLiveConfig().provider): String {
        val key = getApiKey(provider) ?: return ""
        return if (key.length <= 8) "••••••••" else "${key.take(4)}••••${key.takeLast(4)}"
    }

    private fun keyPrefsFor(provider: Provider): Pair<String, String> =
        if (provider == Provider.GEMINI_LIVE) {
            KEY_IV to KEY_CIPHER
        } else {
            "api_key_iv_${provider.id}" to "api_key_cipher_${provider.id}"
        }

    fun getLiveConfig(): LiveConfig {
        val provider = Provider.fromId(prefs.getString(KEY_PROVIDER, Provider.GEMINI_LIVE.id))
        val model = prefs.getString(KEY_MODEL_ID, provider.defaultModel)?.takeIf { it.isNotBlank() }
            ?: provider.defaultModel
        val baseUrl = prefs.getString(KEY_BASE_URL, provider.defaultBaseUrl).orEmpty()
        val prompt = prefs.getString(KEY_SYSTEM_PROMPT, "").orEmpty()
        val language = prefs.getString(KEY_LANGUAGE, DEFAULT_LANGUAGE)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_LANGUAGE
        val timeout = prefs.getInt(KEY_MAX_MINUTES, DEFAULT_MAX_SESSION_MINUTES)
            .coerceIn(MIN_SESSION_MINUTES, MAX_SESSION_MINUTES)
        val vadIgnoreNoise = prefs.getBoolean(KEY_VAD_IGNORE_NOISE, false)
        return LiveConfig(
            modelId = model,
            systemPrompt = prompt,
            language = language,
            maxSessionMinutes = timeout,
            vadIgnoreRoomNoise = vadIgnoreNoise,
            provider = provider,
            baseUrl = baseUrl,
        )
    }

    fun saveLiveConfig(config: LiveConfig) {
        prefs.edit()
            .putString(KEY_PROVIDER, config.provider.id)
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_MODEL_ID, config.modelId.trim().ifEmpty { config.provider.defaultModel })
            .putString(KEY_SYSTEM_PROMPT, config.systemPrompt.trim())
            .putString(KEY_LANGUAGE, config.language.trim().ifEmpty { DEFAULT_LANGUAGE })
            .putInt(
                KEY_MAX_MINUTES,
                config.maxSessionMinutes.coerceIn(MIN_SESSION_MINUTES, MAX_SESSION_MINUTES),
            )
            .putBoolean(KEY_VAD_IGNORE_NOISE, config.vadIgnoreRoomNoise)
            .apply()
    }

    fun getCursorConfig(): CursorConfig {
        val avatar = prefs.getString(KEY_CURSOR_AVATAR, null)?.let {
            runCatching { CursorAvatar.valueOf(it) }.getOrNull()
        } ?: CursorAvatar.ALADDIN_GENIE
        val voiceName = prefs.getString(KEY_CURSOR_VOICE, VOICE_AUTO)?.takeIf { it.isNotBlank() }
            ?: VOICE_AUTO
        val anim = prefs.getString(KEY_CURSOR_ANIM, null)?.let {
            runCatching { CursorAnimation.valueOf(it) }.getOrNull()
        } ?: CursorAnimation.GENIE_SPARKLES
        val color = prefs.getString(KEY_CURSOR_COLOR, null)?.let {
            runCatching { CursorColor.valueOf(it) }.getOrNull()
        } ?: CursorColor.BLUE
        val size = prefs.getString(KEY_CURSOR_SIZE, null)?.let {
            runCatching { CursorSize.valueOf(it) }.getOrNull()
        } ?: CursorSize.MEDIUM
        val sparkles = prefs.getBoolean(KEY_CURSOR_SPARKLES, true)
        val sway = prefs.getBoolean(KEY_CURSOR_SWAY, true)
        val pulse = prefs.getBoolean(KEY_CURSOR_PULSE, true)
        val dynamicSize = prefs.getBoolean(KEY_CURSOR_AUTO_SIZE, true)
        val floatingEnabled = prefs.getBoolean(KEY_FLOATING_BUTTON_ENABLED, true)
        return CursorConfig(
            avatar = avatar,
            voiceName = voiceName,
            animation = anim,
            color = color,
            size = size,
            sparkles = sparkles,
            idleSway = sway,
            tapPulse = pulse,
            dynamicSize = dynamicSize,
            floatingButtonEnabled = floatingEnabled,
        )
    }

    fun saveCursorConfig(config: CursorConfig) {
        prefs.edit()
            .putString(KEY_CURSOR_AVATAR, config.avatar.name)
            .putString(KEY_CURSOR_VOICE, config.voiceName.trim().ifEmpty { VOICE_AUTO })
            .putString(KEY_CURSOR_ANIM, config.animation.name)
            .putString(KEY_CURSOR_COLOR, config.color.name)
            .putString(KEY_CURSOR_SIZE, config.size.name)
            .putBoolean(KEY_CURSOR_SPARKLES, config.sparkles)
            .putBoolean(KEY_CURSOR_SWAY, config.idleSway)
            .putBoolean(KEY_CURSOR_PULSE, config.tapPulse)
            .putBoolean(KEY_CURSOR_AUTO_SIZE, config.dynamicSize)
            .putBoolean(KEY_FLOATING_BUTTON_ENABLED, config.floatingButtonEnabled)
            .apply()
    }

    fun getFloatingButtonPosition(): Pair<Boolean, Float> {
        val onRight = prefs.getBoolean(KEY_FLOATING_ON_RIGHT, true)
        val yRatio = prefs.getFloat(KEY_FLOATING_Y_RATIO, 0.42f).coerceIn(0.08f, 0.85f)
        return onRight to yRatio
    }

    fun saveFloatingButtonPosition(onRight: Boolean, yRatio: Float) {
        prefs.edit()
            .putBoolean(KEY_FLOATING_ON_RIGHT, onRight)
            .putFloat(KEY_FLOATING_Y_RATIO, yRatio.coerceIn(0.08f, 0.85f))
            .apply()
    }

    fun isWelcomed(): Boolean = prefs.getBoolean(KEY_WELCOMED, false)

    fun setWelcomed(value: Boolean) {
        prefs.edit().putBoolean(KEY_WELCOMED, value).apply()
    }

    fun isSetupFinished(): Boolean = prefs.getBoolean(KEY_SETUP_FINISHED, false)

    fun setSetupFinished(value: Boolean) {
        prefs.edit().putBoolean(KEY_SETUP_FINISHED, value).apply()
    }

    fun wasWidgetOffered(): Boolean = prefs.getBoolean(KEY_WIDGET_OFFERED, false)

    fun markWidgetOffered() {
        prefs.edit().putBoolean(KEY_WIDGET_OFFERED, true).apply()
    }

    fun shouldOfferWidgetAfterSession(): Boolean = prefs.getBoolean(KEY_WIDGET_PENDING_OFFER, false)

    fun setSessionCompletedForWidgetOffer() {
        if (!prefs.contains(KEY_WIDGET_PENDING_OFFER)) {
            prefs.edit().putBoolean(KEY_WIDGET_PENDING_OFFER, true).apply()
        }
    }

    fun consumeWidgetOffer(): Boolean {
        if (!prefs.getBoolean(KEY_WIDGET_PENDING_OFFER, false)) return false
        prefs.edit().putBoolean(KEY_WIDGET_PENDING_OFFER, false).apply()
        return true
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mouse_gemini_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        private const val PREFS_NAME = "mouse_secure_prefs"
        private const val KEY_IV = "api_key_iv"
        private const val KEY_CIPHER = "api_key_cipher"
        private const val KEY_PROVIDER = "live_provider"
        private const val KEY_BASE_URL = "live_base_url"
        private const val KEY_MODEL_ID = "live_model_id"
        private const val KEY_SYSTEM_PROMPT = "live_system_prompt"
        private const val KEY_LANGUAGE = "live_language"
        private const val KEY_MAX_MINUTES = "live_max_minutes"
        private const val KEY_VAD_IGNORE_NOISE = "live_vad_ignore_noise_v2"
        private const val KEY_CURSOR_AVATAR = "cursor_avatar"
        private const val KEY_CURSOR_VOICE = "cursor_voice"
        private const val KEY_CURSOR_ANIM = "cursor_anim"
        private const val KEY_CURSOR_COLOR = "cursor_color"
        private const val KEY_CURSOR_SIZE = "cursor_size"
        private const val KEY_CURSOR_SPARKLES = "cursor_sparkles"
        private const val KEY_CURSOR_SWAY = "cursor_sway"
        private const val KEY_CURSOR_PULSE = "cursor_pulse"
        private const val KEY_CURSOR_AUTO_SIZE = "cursor_auto_size"
        private const val KEY_FLOATING_BUTTON_ENABLED = "floating_button_enabled"
        private const val KEY_FLOATING_ON_RIGHT = "floating_button_on_right"
        private const val KEY_FLOATING_Y_RATIO = "floating_button_y_ratio"
        private const val KEY_WELCOMED = "setup_welcomed"
        private const val KEY_SETUP_FINISHED = "setup_finished"
        private const val KEY_WIDGET_OFFERED = "widget_offered"
        private const val KEY_WIDGET_PENDING_OFFER = "widget_pending_offer"

        const val DEFAULT_MODEL_ID = "gemini-2.5-flash-native-audio-preview-12-2025"
        const val DEFAULT_LANGUAGE = "Auto (User's spoken language)"
        const val VOICE_AUTO = "Auto"
        const val DEFAULT_MAX_SESSION_MINUTES = 10
        const val MIN_SESSION_MINUTES = 1
        const val MAX_SESSION_MINUTES = 30

        val SUGGESTED_VOICES = listOf(
            VOICE_AUTO to "Auto (Character Match)",
            "Puck" to "Puck (Genie / Playful Male)",
            "Charon" to "Charon (Iron Man / Deep Male)",
            "Orus" to "Orus (Firm Male)",
            "Fenrir" to "Fenrir (Energetic Male)",
            "Aoede" to "Aoede (Breezy Female)",
            "Kore" to "Kore (Firm Female)",
        )

        val SUGGESTED_MODELS = listOf(
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-2.5-flash-native-audio-preview-09-2025",
            "gemini-2.0-flash-live-001",
        )
    }
}
