package com.example

import com.example.config.Constants
import com.example.data.AssistantConfig
import com.example.data.AssistantRuntimeHub
import com.example.voice.VoiceAction
import com.example.voice.VoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExampleUnitTest {

    @Before
    fun resetHub() {
        AssistantRuntimeHub.clearConversationHistory()
    }

    @Test
    fun `available models only contain 3x series`() {
        assertEquals(listOf("gemini-3.1", "gemini-3.5", "gemini-3.6"), Constants.AVAILABLE_MODELS)
    }

    @Test
    fun `render url validation accepts https and rejects blank or http`() {
        assertTrue(AssistantConfig.isValidServerUrl("https://assistant89.onrender.com/"))
        assertFalse(AssistantConfig.isValidServerUrl(""))
        assertFalse(AssistantConfig.isValidServerUrl("http://example.com"))
    }

    @Test
    fun `runtime hub blocks echo of own sent reply`() {
        val chatKey = "com.whatsapp::Rahul"
        assertTrue(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Hello bhai"))
        AssistantRuntimeHub.appendConversationTurn(chatKey, "Hello bhai", "Haan bolo, kaise ho?")
        assertFalse(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Haan bolo, kaise ho?"))
    }

    @Test
    fun `voice command parser handles start stop and custom instructions`() {
        assertEquals(VoiceAction.StartAutoReply, VoiceCommandParser.parse("Start"))
        assertEquals(VoiceAction.StopAutoReply, VoiceCommandParser.parse("Stop auto reply"))
        assertEquals(
            VoiceAction.SetInstruction("Reply formally in English"),
            VoiceCommandParser.parse("Reply formally in English")
        )
    }
}
