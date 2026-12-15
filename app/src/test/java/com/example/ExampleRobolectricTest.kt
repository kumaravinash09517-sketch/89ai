package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.config.Constants
import com.example.data.SecureConfigRepository
import com.example.data.UserMemoryRepository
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
        context.getSharedPreferences(Constants.MEMORY_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        SecureConfigRepository.getInstance(context).refreshFromPrefs()
        UserMemoryRepository.getInstance(context).refreshFromPrefs()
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

    @Test
    fun `user memory persists Avinash default identity facts and task history`() {
        val memRepo = UserMemoryRepository.getInstance(context)
        val initial = memRepo.currentMemory
        assertEquals("Avinash", initial.userName)
        assertEquals("Avinash sir", initial.preferredAddress)

        memRepo.updateProfile("Avinash", "Avinash sir", "Lucknow, India", "Android Developer")
        memRepo.rememberFact("Prefers concise Hinglish replies")
        memRepo.recordTaskMemory("Read notification kundli")

        val prompt = memRepo.buildMemoryPromptContext()
        assertTrue(prompt.contains("Avinash sir"))
        assertTrue(prompt.contains("Lucknow, India"))
        assertTrue(prompt.contains("Prefers concise Hinglish replies"))
        assertTrue(prompt.contains("Read notification kundli"))

        memRepo.removeFact(0)
        assertTrue(memRepo.currentMemory.customFacts.isEmpty())
    }

    @Test
    fun `secure config persists action pacing delay, wake guard, custom avatar uri, and saf folder uri`() {
        val repo = SecureConfigRepository.getInstance(context)
        assertEquals(Constants.DEFAULT_ACTION_PACING_MS, repo.currentConfig.actionPacingDelayMs)
        assertFalse(repo.currentConfig.wakePhraseGuardEnabled)

        repo.setActionPacingDelayMs(1400L)
        repo.setWakePhraseGuardEnabled(true)
        repo.setCustomAvatarUri("content://media/picker/0/item/42")
        val updated = repo.setSafFolderUri("content://com.android.externalstorage.documents/tree/primary%3ADownload")

        assertEquals(1400L, updated.actionPacingDelayMs)
        assertTrue(updated.wakePhraseGuardEnabled)
        assertEquals("content://media/picker/0/item/42", updated.customAvatarUri)
        assertTrue(updated.safFolderUri.contains("Download"))
    }

    @Test
    fun `secure config defaults to strict Gemini voice with manual TTS OFF and keeps 3x 4x audio models only`() {
        val repo = SecureConfigRepository.getInstance(context)
        val initial = repo.currentConfig

        assertEquals(com.example.data.VoiceOutputMode.GEMINI_AUDIO_PRIORITY, initial.voiceOutputMode)
        assertFalse(initial.manualTtsEnabled)
        assertTrue(initial.voiceTtsEnabled)

        val audioModels = initial.orderedAudioCandidateModels()
        assertTrue(audioModels.isNotEmpty())
        assertTrue(audioModels.all { Constants.isModernGeminiModel(it) })
        assertFalse(audioModels.any { it.contains("1.5") || it.contains("2.0") || it.contains("2.5") })

        // Even if DEVICE_TTS is saved while manualTtsEnabled is false, refresh forces Gemini Primary
        repo.setVoiceOutputMode(com.example.data.VoiceOutputMode.DEVICE_TTS)
        repo.refreshFromPrefs()
        assertEquals(com.example.data.VoiceOutputMode.GEMINI_AUDIO_PRIORITY, repo.currentConfig.voiceOutputMode)

        // Enabling manual TTS explicitly in Voice Setup allows selecting DEVICE_TTS
        repo.setManualTtsEnabled(true)
        val switched = repo.setVoiceOutputMode(com.example.data.VoiceOutputMode.DEVICE_TTS)
        assertTrue(switched.manualTtsEnabled)
        assertEquals(com.example.data.VoiceOutputMode.DEVICE_TTS, switched.voiceOutputMode)

        repo.refreshFromPrefs()
        assertTrue(repo.currentConfig.manualTtsEnabled)
        assertEquals(com.example.data.VoiceOutputMode.DEVICE_TTS, repo.currentConfig.voiceOutputMode)

        // Disabling manual TTS automatically restores Gemini Natural Voice
        val reverted = repo.setManualTtsEnabled(false)
        assertFalse(reverted.manualTtsEnabled)
        assertEquals(com.example.data.VoiceOutputMode.GEMINI_AUDIO_PRIORITY, reverted.voiceOutputMode)
    }

    @Test
    fun `voice speaker never falls back to robotic TTS when manualTtsEnabled is false`() {
        val repo = SecureConfigRepository.getInstance(context)
        repo.setManualTtsEnabled(false)
        com.example.data.AssistantRuntimeHub.clearLogs()

        var callbackCalled = false
        val speaker = com.example.voice.VoiceReplySpeaker.getInstance(context)
        speaker.refreshStatus()
        speaker.speak("Namaste Avinash sir") {
            callbackCalled = true
        }

        assertTrue(callbackCalled)
        assertFalse(com.example.data.AssistantRuntimeHub.serviceStatus.value.manualTtsEnabled)
        assertTrue(
            com.example.data.AssistantRuntimeHub.logs.value.any {
                it.title.contains("Gemini Voice Unavailable", ignoreCase = true)
            }
        )
    }

    @Test
    fun `secure config filters image-preview models and persists Gemini voice preset and dedicated TTS package selection`() {
        val repo = SecureConfigRepository.getInstance(context)
        val saved = repo.saveDiscoveredModels(
            models = listOf(
                "gemini-3-pro-image-preview",
                "gemini-3.1-flash-tts-preview",
                "gemini-3.6-flash"
            ),
            activeModel = "gemini-3-pro-image-preview"
        )
        assertFalse(saved.discoveredModels.contains("gemini-3-pro-image-preview"))
        assertFalse(saved.orderedCandidateModels().contains("gemini-3-pro-image-preview"))
        assertFalse(saved.orderedAudioCandidateModels().contains("gemini-3-pro-image-preview"))
        assertTrue(saved.orderedAudioCandidateModels().contains("gemini-3.1-flash-tts-preview"))

        repo.setGeminiVoiceName("Leda")
        repo.setSelectedTtsEnginePackage("com.google.android.tts")
        repo.setSelectedTtsVoiceName("en-in-x-end-local")
        repo.refreshFromPrefs()

        assertEquals("Leda", repo.currentConfig.geminiVoiceName)
        assertEquals("com.google.android.tts", repo.currentConfig.selectedTtsEnginePackage)
        assertEquals("en-in-x-end-local", repo.currentConfig.selectedTtsVoiceName)
        assertFalse(repo.currentConfig.manualTtsEnabled)
    }
}
