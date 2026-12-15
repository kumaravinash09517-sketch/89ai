package com.example

import com.example.automation.CommandPlanner
import com.example.data.AssistantRuntimeHub
import com.example.data.StepActionType
import com.example.data.StepStatus
import com.example.network.GeminiDirectClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExampleUnitTest {

    private val planner = CommandPlanner()

    @Before
    fun resetHub() {
        AssistantRuntimeHub.clearConversationHistory()
        AssistantRuntimeHub.clearAssistantConversation()
        AssistantRuntimeHub.setPlannedSteps(emptyList())
    }

    @Test
    fun `model ranking prioritizes current 3x and 4x models and excludes legacy 1x and 2x`() {
        val ranked = GeminiDirectClient.rankDiscoveredModels(
            listOf(
                "gemini-1.5-flash",
                "gemini-2.5-flash",
                "gemini-3.1-pro-preview",
                "gemini-3.5-flash-lite",
                "gemini-3.6-flash",
                "gemini-4-hydrogen"
            )
        )
        assertEquals("gemini-3.6-flash", ranked.first())
        assertTrue(ranked.contains("gemini-4-hydrogen"))
        assertFalse(ranked.contains("gemini-1.5-flash"))
        assertFalse(ranked.contains("gemini-2.5-flash"))
    }

    @Test
    fun `fallback planner parses chained youtube channel subscribe short video like and comment`() {
        val steps = planner.fallbackParse(
            "Open YouTube, search AB Blogger, open channel, subscribe, play a short video, like and comment ok"
        )
        val actions = steps.map { it.action }
        assertEquals(
            listOf(
                StepActionType.OPEN_APP,
                StepActionType.SEARCH_IN_APP,
                StepActionType.OPEN_CHANNEL_OR_RESULT,
                StepActionType.TAP_SUBSCRIBE,
                StepActionType.SELECT_VIDEO,
                StepActionType.TAP_LIKE,
                StepActionType.POST_COMMENT
            ),
            actions
        )
        assertEquals("AB Blogger", steps[1].target)
        assertEquals("SHORT", steps[4].target)
        assertEquals("ok", steps[6].target)
    }

    @Test
    fun `fallback planner detects comedy comment and long video requests`() {
        val steps = planner.fallbackParse(
            "Open YouTube, search AB Blogger, play a long video, like and comment a short comedy joke"
        )
        assertEquals("LONG", steps.first { it.action == StepActionType.SELECT_VIDEO }.target)
        assertEquals("__GENERATE_COMEDY__", steps.first { it.action == StepActionType.POST_COMMENT }.target)
    }

    @Test
    fun `fallback planner parses whatsapp message media and calls accurately`() {
        val msgSteps = planner.fallbackParse("Open WhatsApp and send hi to avinash Vishwakarma")
        assertEquals(StepActionType.OPEN_APP, msgSteps[0].action)
        assertEquals(StepActionType.SEND_WHATSAPP_MESSAGE, msgSteps[1].action)
        assertTrue(msgSteps[1].target.contains("avinash Vishwakarma", ignoreCase = true))

        val mediaSteps = planner.fallbackParse("Send photo to Avinash Vishwakarma on WhatsApp")
        assertEquals(StepActionType.SEND_WHATSAPP_MEDIA, mediaSteps[1].action)
        assertEquals("PHOTO", mediaSteps[1].payload)

        val callSteps = planner.fallbackParse("Video call Avinash Vishwakarma on WhatsApp")
        assertEquals(StepActionType.MAKE_CALL, callSteps[1].action)
        assertEquals("WHATSAPP_VIDEO", callSteps[1].payload)
    }

    @Test
    fun `fallback planner handles code creation chrome settings games and conversation`() {
        val codeSteps = planner.fallbackParse("Create a Kotlin helper file MyHelper.kt")
        assertEquals(StepActionType.CREATE_CODE_FILE, codeSteps.first().action)
        assertEquals("MyHelper.kt", codeSteps.first().target)

        val webSteps = planner.fallbackParse("Open Chrome and search weather today")
        assertEquals(StepActionType.WEB_SEARCH, webSteps.first().action)

        val settingsSteps = planner.fallbackParse("Open Wi-Fi settings")
        assertEquals(StepActionType.OPEN_SETTINGS, settingsSteps.first().action)
        assertEquals("WIFI", settingsSteps.first().target)

        val gameSteps = planner.fallbackParse("Open Free Fire and tap Start")
        assertEquals(StepActionType.OPEN_APP, gameSteps[0].action)
        assertEquals(StepActionType.GAME_INTERACT, gameSteps[1].action)

        val chatSteps = planner.fallbackParse("Explain how Kotlin StateFlow works")
        assertEquals(StepActionType.ANSWER_CONVERSATION, chatSteps.first().action)
    }

    @Test
    fun `runtime hub tracks step status transitions mic ownership and prevents whatsapp self echo`() {
        val steps = planner.fallbackParse("Open YouTube, subscribe")
        AssistantRuntimeHub.setPlannedSteps(steps)
        AssistantRuntimeHub.updateStepStatus(steps.first().id, StepStatus.DONE, "Opened")
        assertEquals(StepStatus.DONE, AssistantRuntimeHub.stepQueue.value.first().status)

        var releasedMain = false
        AssistantRuntimeHub.claimMicrophoneOwner("main_console") { releasedMain = true }
        AssistantRuntimeHub.claimMicrophoneOwner("floating_overlay") { }
        assertTrue(releasedMain)
        assertEquals("floating_overlay", AssistantRuntimeHub.serviceStatus.value.activeMicOwner)
        AssistantRuntimeHub.releaseMicrophoneOwner("floating_overlay", listening = false)

        val chatKey = "com.whatsapp::Rahul"
        assertTrue(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Kahan ho?"))
        AssistantRuntimeHub.appendConversationTurn(chatKey, "Kahan ho?", "Ghar par hoon!")
        assertFalse(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Ghar par hoon!"))

        AssistantRuntimeHub.clearCapturedNotifications()
        AssistantRuntimeHub.recordCapturedNotification(
            com.example.data.CapturedNotification(
                id = AssistantRuntimeHub.nextId(),
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                title = "Avinash",
                sender = "Avinash",
                message = "Testing Kundli notification",
                category = "WHATSAPP",
                timestamp = "12:00:00",
                timestampMs = 1_000_000L
            )
        )
        assertEquals(1, AssistantRuntimeHub.capturedNotifications.value.size)
        assertEquals(1, AssistantRuntimeHub.serviceStatus.value.capturedNotificationsCount)
    }

    @Test
    fun `fallback planner covers vision memory search kundli toggles ai chat code studio and ludo`() {
        val visionSteps = planner.fallbackParse("See screen and tell me what is on my screen")
        assertEquals(StepActionType.CAPTURE_SCREEN_VISION, visionSteps[0].action)
        assertEquals(StepActionType.ANSWER_CONVERSATION, visionSteps[1].action)

        val saveMem = planner.fallbackParse("Remember that I prefer Kotlin and Jetpack Compose")
        assertEquals(StepActionType.SAVE_MEMORY, saveMem.first().action)

        val recallMem = planner.fallbackParse("Who am I and what do you remember?")
        assertEquals(StepActionType.RECALL_MEMORY, recallMem.first().action)

        val kundli = planner.fallbackParse("Read my notification kundli")
        assertEquals(StepActionType.INSPECT_NOTIFICATIONS, kundli.first().action)

        val contacts = planner.fallbackParse("Find contact Avinash Vishwakarma")
        assertEquals(StepActionType.SEARCH_CONTACTS, contacts.first().action)

        val files = planner.fallbackParse("Search file AssistantHelper and check downloads")
        assertEquals(StepActionType.SEARCH_FILES, files.first().action)

        val toggleWifi = planner.fallbackParse("Turn on Wi-Fi")
        assertEquals(StepActionType.TOGGLE_DEVICE_SETTING, toggleWifi.first().action)
        assertEquals("WIFI", toggleWifi.first().target)
        assertEquals("ON", toggleWifi.first().payload)

        val aiChat = planner.fallbackParse("Chat with Meta AI on WhatsApp")
        assertEquals(StepActionType.OPEN_APP, aiChat[0].action)
        assertEquals(StepActionType.AI_TO_AI_CHAT, aiChat[1].action)
        assertEquals("META_AI", aiChat[1].target)

        val codeStudio = planner.fallbackParse("In Android Code Studio create Helper.kt")
        assertEquals(StepActionType.OPEN_APP, codeStudio[0].action)
        assertEquals(StepActionType.CODE_APP_AUTOMATE, codeStudio[1].action)

        val ludo = planner.fallbackParse("Open Ludo King and roll dice")
        assertEquals(StepActionType.OPEN_APP, ludo[0].action)
        assertEquals(StepActionType.PLAY_LUDO_TURN, ludo[1].action)
    }

    @Test
    fun `fallback planner handles camera recognition, whatsapp broadcast, active calls, social shayari & insights, and wake guard`() {
        val camSteps = planner.fallbackParse("Who is on camera? Recognize me")
        assertEquals(StepActionType.CAMERA_RECOGNIZE_USER, camSteps.first().action)
        assertEquals("FRONT", camSteps.first().target)

        val callSteps = planner.fallbackParse("Answer the incoming call")
        assertEquals(StepActionType.HANDLE_CALL, callSteps.first().action)
        assertEquals("ANSWER", callSteps.first().target)

        val declineSteps = planner.fallbackParse("Decline call")
        assertEquals(StepActionType.HANDLE_CALL, declineSteps.first().action)
        assertEquals("DECLINE", declineSteps.first().target)

        val broadcastSteps = planner.fallbackParse("Open WhatsApp and send hi to all contacts")
        assertEquals(StepActionType.OPEN_APP, broadcastSteps[0].action)
        assertEquals(StepActionType.WHATSAPP_BROADCAST, broadcastSteps[1].action)
        assertEquals("hi", broadcastSteps[1].payload)

        val fbShayari = planner.fallbackParse("Post a heartfelt Hindi Shayari on Facebook")
        assertEquals(StepActionType.OPEN_APP, fbShayari[0].action)
        assertEquals(StepActionType.SOCIAL_MEDIA_ACTION, fbShayari[1].action)
        assertEquals("FACEBOOK", fbShayari[1].target)
        assertTrue(fbShayari[1].payload.startsWith("POST_SHAYARI"))

        val igGrowth = planner.fallbackParse("Check my Instagram followers and growth insights")
        assertEquals(StepActionType.OPEN_APP, igGrowth[0].action)
        assertEquals(StepActionType.SOCIAL_MEDIA_ACTION, igGrowth[1].action)
        assertEquals("INSTAGRAM", igGrowth[1].target)
        assertEquals("CHECK_FOLLOWERS", igGrowth[1].payload)

        val (blocked, _) = com.example.voice.VoiceCommandController.applyWakePhraseGuard(
            rawCommand = "open youtube",
            guardEnabled = true,
            manualTrigger = false
        )
        assertFalse(blocked)

        val (allowedWake, strippedCmd) = com.example.voice.VoiceCommandController.applyWakePhraseGuard(
            rawCommand = "Hey Assistant open youtube",
            guardEnabled = true,
            manualTrigger = false
        )
        assertTrue(allowedWake)
        assertEquals("open youtube", strippedCmd)

        val (allowedManual, _) = com.example.voice.VoiceCommandController.applyWakePhraseGuard(
            rawCommand = "open youtube",
            guardEnabled = true,
            manualTrigger = true
        )
        assertTrue(allowedManual)
    }

    @Test
    fun `runtime hub tracks 24x7 live screen monitor, verified clicks, voice option 2 default, and task skipping`() {
        assertEquals(
            com.example.data.VoiceOutputMode.GEMINI_AUDIO_PRIORITY,
            AssistantRuntimeHub.serviceStatus.value.voiceOutputMode
        )
        assertFalse(AssistantRuntimeHub.serviceStatus.value.manualTtsEnabled)

        val beforeClicks = AssistantRuntimeHub.serviceStatus.value.verifiedClicksCount
        AssistantRuntimeHub.updateLiveScreenMonitor(true)
        AssistantRuntimeHub.recordVerifiedClick()
        AssistantRuntimeHub.updateVoiceStatus(
            mode = com.example.data.VoiceOutputMode.GEMINI_AUDIO_PRIORITY,
            manualTtsEnabled = false,
            detail = "Gemini Natural Voice Active • Warm Companion (Android TTS OFF)",
            devicePackReady = false
        )

        assertTrue(AssistantRuntimeHub.serviceStatus.value.liveScreenMonitorActive)
        assertEquals(beforeClicks + 1, AssistantRuntimeHub.serviceStatus.value.verifiedClicksCount)
        assertFalse(AssistantRuntimeHub.serviceStatus.value.manualTtsEnabled)

        assertTrue(
            com.example.automation.MultiStepExecutor.shouldSkipDependentStepOnFailure(
                StepActionType.OPEN_APP,
                StepActionType.TAP_SUBSCRIBE
            )
        )
        assertTrue(
            com.example.automation.MultiStepExecutor.shouldSkipDependentStepOnFailure(
                StepActionType.SELECT_VIDEO,
                StepActionType.POST_COMMENT
            )
        )
        assertFalse(
            com.example.automation.MultiStepExecutor.shouldSkipDependentStepOnFailure(
                StepActionType.TAP_SUBSCRIBE,
                StepActionType.SELECT_VIDEO
            )
        )
    }

    @Test
    fun `image-preview models are excluded from text and audio selection and 429 cooldown skips cooling models`() {
        GeminiDirectClient.clearCooldownsForTesting()

        assertFalse(com.example.config.Constants.isTextCapableGeminiModel("gemini-3-pro-image-preview"))
        assertFalse(com.example.config.Constants.isAudioCapableGeminiModel("gemini-3-pro-image-preview"))
        assertFalse(com.example.config.Constants.isAudioCapableGeminiModel("gemini-3.1-flash-image-preview"))
        assertTrue(com.example.config.Constants.isTextCapableGeminiModel("gemini-3.6-flash"))
        assertTrue(com.example.config.Constants.isAudioCapableGeminiModel("gemini-3.1-flash-tts-preview"))
        assertTrue(com.example.config.Constants.isAudioCapableGeminiModel("gemini-4-hydrogen"))

        val ranked = GeminiDirectClient.rankDiscoveredModels(
            listOf(
                "gemini-3-pro-image-preview",
                "gemini-3.1-flash-image-preview",
                "gemini-3.6-flash",
                "gemini-3.1-flash-tts-preview"
            )
        )
        assertFalse(ranked.contains("gemini-3-pro-image-preview"))
        assertFalse(ranked.contains("gemini-3.1-flash-image-preview"))
        assertEquals("gemini-3.6-flash", ranked.first())

        val now = 1_000_000L
        assertFalse(GeminiDirectClient.isModelInCooldown("gemini-3.6-flash", now))
        GeminiDirectClient.markModelRateLimited("gemini-3.6-flash", retryAfterSeconds = 45L, nowMs = now)
        assertTrue(GeminiDirectClient.isModelInCooldown("gemini-3.6-flash", now + 10_000L))
        assertEquals(
            35L,
            GeminiDirectClient.remainingCooldownSeconds(listOf("gemini-3.6-flash"), now + 10_000L)
        )
        assertFalse(GeminiDirectClient.isModelInCooldown("gemini-3.6-flash", now + 46_000L))
        GeminiDirectClient.clearCooldownsForTesting()
    }
}
