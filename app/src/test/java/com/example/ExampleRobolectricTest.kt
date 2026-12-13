package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.config.Constants
import com.example.data.SecureConfigRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        SecureConfigRepository.getInstance(context).refreshFromPrefs()
    }

    @Test
    fun `app name matches Assistant 89`() {
        val appName = context.getString(R.string.app_name)
        assertEquals("Assistant 89", appName)
    }

    @Test
    fun `secure config persists direct gemini key 3x models and continuous voice flags`() {
        val repo = SecureConfigRepository.getInstance(context)

        val initial = repo.currentConfig
        assertEquals("", initial.geminiApiKey)
        assertFalse(initial.isReadyForGemini)
        assertFalse(initial.continuousVoiceMode)
        assertTrue(initial.voiceTtsEnabled)

        repo.saveApiKey("AIzaTestDirectKey999")
        repo.setContinuousVoiceMode(true)
        repo.setVoiceTtsEnabled(false)
        val updated = repo.saveDiscoveredModels(
            models = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-2.5-flash"),
            activeModel = "gemini-3.6-flash"
        )

        assertEquals("AIzaTestDirectKey999", updated.geminiApiKey)
        assertEquals("gemini-3.6-flash", updated.activeModel)
        assertTrue(updated.isReadyForGemini)
        assertTrue(updated.continuousVoiceMode)
        assertFalse(updated.voiceTtsEnabled)
        assertTrue(updated.orderedCandidateModels().contains("gemini-3.5-flash-lite"))
        assertFalse(updated.orderedCandidateModels().contains("gemini-2.5-flash"))
        assertTrue(updated.orderedCandidateModels().all { Constants.isModernGeminiModel(it) })
        assertTrue(updated.orderedCandidateModels().containsAll(Constants.FALLBACK_MODEL_PRIORITY))
    }
}
