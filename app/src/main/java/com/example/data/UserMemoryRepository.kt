package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.config.Constants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Persistent User Profile & Memory store for Assistant 89.
 * Stores user identity (defaulting to Avinash / Avinash sir), location context,
 * custom remembered facts, and recent task/conversation memories.
 */
class UserMemoryRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(Constants.MEMORY_PREFS_NAME, Context.MODE_PRIVATE)

    private val _memoryFlow = MutableStateFlow(loadMemoryInternal())
    val memoryFlow: StateFlow<UserProfileMemory> = _memoryFlow.asStateFlow()

    val currentMemory: UserProfileMemory
        get() = _memoryFlow.value

    fun updateProfile(
        userName: String,
        preferredAddress: String,
        locationContext: String,
        bioNotes: String
    ): UserProfileMemory {
        prefs.edit()
            .putString(KEY_USER_NAME, userName.trim().ifBlank { "Avinash" })
            .putString(KEY_PREFERRED_ADDRESS, preferredAddress.trim().ifBlank { "Avinash sir" })
            .putString(KEY_LOCATION_CONTEXT, locationContext.trim())
            .putString(KEY_BIO_NOTES, bioNotes.trim())
            .apply()
        val updated = loadMemoryInternal()
        _memoryFlow.value = updated
        return updated
    }

    fun rememberFact(fact: String): UserProfileMemory {
        val clean = fact.trim()
        if (clean.isBlank()) return currentMemory
        val existing = currentMemory.customFacts.toMutableList()
        if (existing.none { it.equals(clean, ignoreCase = true) }) {
            existing.add(0, clean)
        }
        val capped = existing.take(MAX_FACTS)
        prefs.edit().putString(KEY_CUSTOM_FACTS_JSON, encodeList(capped)).apply()
        val updated = loadMemoryInternal()
        _memoryFlow.value = updated
        return updated
    }

    fun removeFact(index: Int): UserProfileMemory {
        val existing = currentMemory.customFacts.toMutableList()
        if (index in existing.indices) {
            existing.removeAt(index)
            prefs.edit().putString(KEY_CUSTOM_FACTS_JSON, encodeList(existing)).apply()
        }
        val updated = loadMemoryInternal()
        _memoryFlow.value = updated
        return updated
    }

    fun recordTaskMemory(summary: String): UserProfileMemory {
        val clean = summary.trim().take(160)
        if (clean.isBlank()) return currentMemory
        val existing = currentMemory.recentTaskMemories.toMutableList()
        existing.removeAll { it.equals(clean, ignoreCase = true) }
        existing.add(0, clean)
        val capped = existing.take(MAX_TASK_MEMORIES)
        prefs.edit().putString(KEY_TASK_MEMORIES_JSON, encodeList(capped)).apply()
        val updated = loadMemoryInternal()
        _memoryFlow.value = updated
        return updated
    }

    fun clearFactsAndHistory(): UserProfileMemory {
        prefs.edit()
            .putString(KEY_CUSTOM_FACTS_JSON, "[]")
            .putString(KEY_TASK_MEMORIES_JSON, "[]")
            .apply()
        val updated = loadMemoryInternal()
        _memoryFlow.value = updated
        return updated
    }

    fun buildMemoryPromptContext(): String {
        val m = currentMemory
        return buildString {
            append("User Identity: Name is ").append(m.userName)
            if (m.preferredAddress.isNotBlank()) {
                append(", address respectfully as \"").append(m.preferredAddress).append("\"")
            }
            append(".")
            if (m.locationContext.isNotBlank()) {
                append("\nUser Location Context: ").append(m.locationContext)
            }
            if (m.bioNotes.isNotBlank()) {
                append("\nUser Bio/Preferences: ").append(m.bioNotes)
            }
            if (m.customFacts.isNotEmpty()) {
                append("\nSaved Facts: ").append(m.customFacts.take(10).joinToString(" | "))
            }
            if (m.recentTaskMemories.isNotEmpty()) {
                append("\nRecent Tasks: ").append(m.recentTaskMemories.take(5).joinToString(" ; "))
            }
        }
    }

    fun refreshFromPrefs() {
        _memoryFlow.value = loadMemoryInternal()
    }

    private fun loadMemoryInternal(): UserProfileMemory {
        val userName = prefs.getString(KEY_USER_NAME, "Avinash").orEmpty().ifBlank { "Avinash" }
        val preferred = prefs.getString(KEY_PREFERRED_ADDRESS, "Avinash sir").orEmpty().ifBlank { "Avinash sir" }
        val location = prefs.getString(KEY_LOCATION_CONTEXT, "").orEmpty()
        val bio = prefs.getString(KEY_BIO_NOTES, "").orEmpty()
        val facts = decodeList(prefs.getString(KEY_CUSTOM_FACTS_JSON, "[]").orEmpty())
        val tasks = decodeList(prefs.getString(KEY_TASK_MEMORIES_JSON, "[]").orEmpty())
        return UserProfileMemory(
            userName = userName,
            preferredAddress = preferred,
            locationContext = location,
            bioNotes = bio,
            customFacts = facts,
            recentTaskMemories = tasks
        )
    }

    private fun encodeList(items: List<String>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun decodeList(raw: String): List<String> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val KEY_USER_NAME = "mem_user_name"
        private const val KEY_PREFERRED_ADDRESS = "mem_preferred_address"
        private const val KEY_LOCATION_CONTEXT = "mem_location_context"
        private const val KEY_BIO_NOTES = "mem_bio_notes"
        private const val KEY_CUSTOM_FACTS_JSON = "mem_custom_facts_json"
        private const val KEY_TASK_MEMORIES_JSON = "mem_task_memories_json"
        private const val MAX_FACTS = 30
        private const val MAX_TASK_MEMORIES = 15

        @Volatile
        private var instance: UserMemoryRepository? = null

        fun getInstance(context: Context): UserMemoryRepository {
            return instance ?: synchronized(this) {
                instance ?: UserMemoryRepository(context).also { instance = it }
            }
        }
    }
}
