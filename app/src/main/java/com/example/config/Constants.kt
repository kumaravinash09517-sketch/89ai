package com.example.config

object Constants {
    const val PREFS_NAME = "assistant89_secure_prefs"

    // SharedPreferences Keys (no hardcoded API keys or server URLs)
    const val KEY_GEMINI_API_KEY = "pref_gemini_api_key"
    const val KEY_RENDER_SERVER_URL = "pref_render_server_url"
    const val KEY_SELECTED_MODEL = "pref_selected_model"
    const val KEY_AUTO_REPLY_ENABLED = "pref_auto_reply_enabled"
    const val KEY_CUSTOM_SYSTEM_PROMPT = "pref_custom_system_prompt"

    // Empty / Placeholder Defaults
    const val DEFAULT_EMPTY_VALUE = ""
    const val DEFAULT_MODEL = "gemini-3.1"
    const val DEFAULT_SYSTEM_PROMPT =
        "You are Assistant 89 by Spontic. Reply naturally, concisely, and helpfully in the same language (Hindi, Hinglish, or English) as the incoming WhatsApp message."

    // Strictly 3.x Gemini models only
    val AVAILABLE_MODELS: List<String> = listOf(
        "gemini-3.1",
        "gemini-3.5",
        "gemini-3.6"
    )

    // Supported WhatsApp packages
    val WHATSAPP_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    // Safety & Memory Guardrails
    const val MAX_HISTORY_TURNS_PER_CHAT = 12
    const val MAX_ACTIVITY_LOGS = 80
    const val SELF_ECHO_WINDOW_MS = 15_000L
    const val DUPLICATE_MESSAGE_WINDOW_MS = 6_000L
    const val REPLY_COOLDOWN_MS = 2_000L
}
