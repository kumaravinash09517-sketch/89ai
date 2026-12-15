package com.example.config

object Constants {
    const val PREFS_NAME = "assistant89_secure_prefs"
    const val MEMORY_PREFS_NAME = "assistant89_user_memory_prefs"

    // SharedPreferences Keys (zero hardcoded API keys)
    const val KEY_GEMINI_API_KEY = "pref_gemini_api_key"
    const val KEY_ACTIVE_MODEL = "pref_active_model"
    const val KEY_DISCOVERED_MODELS = "pref_discovered_models"
    const val KEY_AUTO_REPLY_ENABLED = "pref_auto_reply_enabled"
    const val KEY_WHATSAPP_TARGET_CONTACT = "pref_whatsapp_target_contact"
    const val KEY_CUSTOM_SYSTEM_PROMPT = "pref_custom_system_prompt"
    const val KEY_CONTINUOUS_VOICE = "pref_continuous_voice"
    const val KEY_VOICE_TTS_ENABLED = "pref_voice_tts_enabled"
    const val KEY_VOICE_OUTPUT_MODE = "pref_voice_output_mode"
    const val KEY_MANUAL_TTS_ENABLED = "pref_manual_tts_enabled"
    const val KEY_GEMINI_VOICE_NAME = "pref_gemini_voice_name"
    const val KEY_SELECTED_TTS_ENGINE = "pref_selected_tts_engine"
    const val KEY_SELECTED_TTS_VOICE = "pref_selected_tts_voice"
    const val KEY_ACTION_PACING_MS = "pref_action_pacing_ms"
    const val KEY_WAKE_PHRASE_GUARD = "pref_wake_phrase_guard"
    const val KEY_CUSTOM_AVATAR_URI = "pref_custom_avatar_uri"
    const val KEY_SAF_FOLDER_URI = "pref_saf_folder_uri"

    // Empty / Safe Defaults (3.x / 4.x current generation only)
    const val DEFAULT_EMPTY_VALUE = ""
    const val DEFAULT_MODEL = "gemini-3.6-flash"
    const val DEFAULT_VOICE_OUTPUT_MODE = "GEMINI_AUDIO_PRIORITY"
    const val DEFAULT_GEMINI_VOICE_NAME = "Aoede"
    const val DEFAULT_ACTION_PACING_MS = 850L
    const val DEFAULT_SYSTEM_PROMPT =
        "You are Assistant 89 by Spontic, a soft, warm, caring AI companion. Reply gently, naturally, and concisely in the user's language (Hindi, Hinglish, or English) with friendly human warmth—never stiff or mechanical."

    const val GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/"

    // Smart ordered fallback list prioritizing current 3.x (3.6 / 3.5 / 3.1) and 4.x models
    val FALLBACK_MODEL_PRIORITY: List<String> = listOf(
        "gemini-3.6-flash",
        "gemini-3.5-flash",
        "gemini-3.5-flash-lite",
        "gemini-3.1-pro-preview",
        "gemini-3.1-flash-lite-preview",
        "gemini-4-hydrogen"
    )

    // Current-generation 3.x / 4.x models suitable for Gemini natural audio/speech output
    val FALLBACK_AUDIO_MODEL_PRIORITY: List<String> = listOf(
        "gemini-3.1-flash-tts-preview",
        "gemini-3.6-flash",
        "gemini-3.5-flash",
        "gemini-4-hydrogen"
    )

    val GEMINI_VOICE_PRESETS: List<Pair<String, String>> = listOf(
        "Aoede" to "Aoede • Soft & Warm",
        "Leda" to "Leda • Sweet & Caring",
        "Kore" to "Kore • Gentle & Clear",
        "Zephyr" to "Zephyr • Bright & Friendly"
    )

    fun isModernGeminiModel(modelName: String): Boolean {
        val normalized = modelName.removePrefix("models/").trim().lowercase()
        if (!normalized.startsWith("gemini-")) return false
        val versionMatch = Regex("""^gemini-(\d+)(?:\.(\d+))?""").find(normalized) ?: return false
        val major = versionMatch.groupValues[1].toIntOrNull() ?: return false
        return major >= 3
    }

    fun isTextCapableGeminiModel(modelName: String): Boolean {
        if (!isModernGeminiModel(modelName)) return false
        val lower = modelName.removePrefix("models/").trim().lowercase()
        return !lower.contains("image") &&
            !lower.contains("imagen") &&
            !lower.contains("veo") &&
            !lower.contains("embedding") &&
            !lower.contains("robotics") &&
            !lower.contains("computer-use") &&
            !lower.contains("banana") &&
            !lower.contains("deep-research")
    }

    fun isAudioCapableGeminiModel(modelName: String): Boolean {
        if (!isTextCapableGeminiModel(modelName)) return false
        val lower = modelName.removePrefix("models/").trim().lowercase()
        return !lower.contains("aqa") && !lower.contains("bisect")
    }

    // Supported App Packages
    const val PACKAGE_YOUTUBE = "com.google.android.youtube"
    const val PACKAGE_WHATSAPP = "com.whatsapp"
    const val PACKAGE_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val PACKAGE_INSTAGRAM = "com.instagram.android"
    const val PACKAGE_FACEBOOK = "com.facebook.katana"
    const val PACKAGE_MESSENGER = "com.facebook.orca"
    const val PACKAGE_CHROME = "com.android.chrome"
    const val PACKAGE_GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val PACKAGE_GEMINI_APP = "com.google.android.apps.bard"
    const val PACKAGE_PLAY_STORE = "com.android.vending"
    const val PACKAGE_MAPS = "com.google.android.apps.maps"
    const val PACKAGE_CALENDAR = "com.google.android.calendar"
    const val PACKAGE_CONTACTS_GOOGLE = "com.google.android.contacts"
    const val PACKAGE_FILES_GOOGLE = "com.google.android.apps.nbu.files"
    const val PACKAGE_DOCUMENTS_UI = "com.android.documentsui"
    const val PACKAGE_GITHUB = "com.github.android"
    const val PACKAGE_TERMUX = "com.termux"

    val WHATSAPP_PACKAGES: Set<String> = setOf(
        PACKAGE_WHATSAPP,
        PACKAGE_WHATSAPP_BUSINESS
    )

    val KNOWN_APP_PACKAGES: Map<String, List<String>> = mapOf(
        "youtube" to listOf(PACKAGE_YOUTUBE),
        "yt" to listOf(PACKAGE_YOUTUBE),
        "whatsapp" to listOf(PACKAGE_WHATSAPP, PACKAGE_WHATSAPP_BUSINESS),
        "whatsapp business" to listOf(PACKAGE_WHATSAPP_BUSINESS),
        "instagram" to listOf(PACKAGE_INSTAGRAM),
        "insta" to listOf(PACKAGE_INSTAGRAM),
        "facebook" to listOf(PACKAGE_FACEBOOK),
        "fb" to listOf(PACKAGE_FACEBOOK),
        "messenger" to listOf(PACKAGE_MESSENGER),
        "chrome" to listOf(PACKAGE_CHROME),
        "browser" to listOf(PACKAGE_CHROME),
        "google" to listOf(PACKAGE_GOOGLE_APP, PACKAGE_CHROME),
        "gemini" to listOf(PACKAGE_GEMINI_APP, PACKAGE_GOOGLE_APP),
        "play store" to listOf(PACKAGE_PLAY_STORE),
        "playstore" to listOf(PACKAGE_PLAY_STORE),
        "maps" to listOf(PACKAGE_MAPS),
        "google maps" to listOf(PACKAGE_MAPS),
        "calendar" to listOf(PACKAGE_CALENDAR, "com.android.calendar"),
        "contacts" to listOf(PACKAGE_CONTACTS_GOOGLE, "com.android.contacts"),
        "files" to listOf(PACKAGE_FILES_GOOGLE, "com.google.android.documentsui", PACKAGE_DOCUMENTS_UI),
        "file manager" to listOf(PACKAGE_FILES_GOOGLE, "com.google.android.documentsui", PACKAGE_DOCUMENTS_UI),
        "github" to listOf(PACKAGE_GITHUB),
        "termux" to listOf(PACKAGE_TERMUX),
        "android code studio" to listOf("com.aide.ui", "io.spck", "com.rhmsoft.code", PACKAGE_TERMUX),
        "code studio" to listOf("com.aide.ui", "io.spck", "com.rhmsoft.code", PACKAGE_TERMUX),
        "aide" to listOf("com.aide.ui"),
        "free fire" to listOf("com.dts.freefiremax", "com.dts.freefireth"),
        "freefire" to listOf("com.dts.freefiremax", "com.dts.freefireth"),
        "pubg" to listOf("com.pubg.imobile", "com.tencent.ig"),
        "bgmi" to listOf("com.pubg.imobile"),
        "ludo" to listOf("com.ludo.king"),
        "ludo king" to listOf("com.ludo.king")
    )

    // Safety, Timing & Memory Guardrails
    const val MAX_HISTORY_TURNS_PER_CHAT = 12
    const val MAX_ACTIVITY_LOGS = 160
    const val MAX_CAPTURED_NOTIFICATIONS = 120
    const val MAX_CONVERSATION_ITEMS = 30
    const val SELF_ECHO_WINDOW_MS = 15_000L
    const val DUPLICATE_MESSAGE_WINDOW_MS = 6_000L
    const val REPLY_COOLDOWN_MS = 2_000L
    const val APP_LOAD_WAIT_TIMEOUT_MS = 8_500L
    const val UI_POLL_INTERVAL_MS = 220L
}
