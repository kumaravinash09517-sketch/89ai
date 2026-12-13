package com.example.config

object Constants {
    const val PREFS_NAME = "assistant89_secure_prefs"

    // SharedPreferences Keys (zero hardcoded API keys)
    const val KEY_GEMINI_API_KEY = "pref_gemini_api_key"
    const val KEY_ACTIVE_MODEL = "pref_active_model"
    const val KEY_DISCOVERED_MODELS = "pref_discovered_models"
    const val KEY_AUTO_REPLY_ENABLED = "pref_auto_reply_enabled"
    const val KEY_WHATSAPP_TARGET_CONTACT = "pref_whatsapp_target_contact"
    const val KEY_CUSTOM_SYSTEM_PROMPT = "pref_custom_system_prompt"

    // Empty / Safe Defaults (3.x / 4.x current generation only)
    const val DEFAULT_EMPTY_VALUE = ""
    const val DEFAULT_MODEL = "gemini-3.6-flash"
    const val DEFAULT_SYSTEM_PROMPT =
        "You are Assistant 89 by Spontic. Reply naturally, concisely, and helpfully in the same language (Hindi, Hinglish, or English) as the incoming message."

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

    fun isModernGeminiModel(modelName: String): Boolean {
        val normalized = modelName.removePrefix("models/").trim().lowercase()
        if (!normalized.startsWith("gemini-")) return false
        val versionMatch = Regex("""^gemini-(\d+)(?:\.(\d+))?""").find(normalized) ?: return false
        val major = versionMatch.groupValues[1].toIntOrNull() ?: return false
        return major >= 3
    }

    // Supported App Packages
    const val PACKAGE_YOUTUBE = "com.google.android.youtube"
    const val PACKAGE_WHATSAPP = "com.whatsapp"
    const val PACKAGE_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    val WHATSAPP_PACKAGES: Set<String> = setOf(
        PACKAGE_WHATSAPP,
        PACKAGE_WHATSAPP_BUSINESS
    )

    // Safety & Memory Guardrails
    const val MAX_HISTORY_TURNS_PER_CHAT = 12
    const val MAX_ACTIVITY_LOGS = 100
    const val SELF_ECHO_WINDOW_MS = 15_000L
    const val DUPLICATE_MESSAGE_WINDOW_MS = 6_000L
    const val REPLY_COOLDOWN_MS = 2_000L
}
