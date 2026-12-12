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
    fun `secure config repository persists user values with no hardcoded defaults`() {
        val repo = SecureConfigRepository.getInstance(context)

        val initial = repo.currentConfig
        assertEquals("", initial.geminiApiKey)
        assertEquals("", initial.renderServerUrl)
        assertFalse(initial.isReadyForAutoReply)

        val saved = repo.saveUserConfiguration(
            apiKey = "test-user-key-12345",
            renderUrl = "https://assistant89-demo.onrender.com/",
            model = "gemini-3.5",
            systemPrompt = "Be friendly"
        )
        assertEquals("test-user-key-12345", saved.geminiApiKey)
        assertEquals("https://assistant89-demo.onrender.com", saved.renderServerUrl)
        assertEquals("gemini-3.5", saved.selectedModel)
        assertTrue(saved.isReadyForAutoReply)
        assertTrue(Constants.AVAILABLE_MODELS.all { it.startsWith("gemini-3.") })
    }
}
