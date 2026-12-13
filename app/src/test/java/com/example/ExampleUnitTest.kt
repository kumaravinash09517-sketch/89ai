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
    fun `runtime hub tracks step status transitions and prevents whatsapp self echo`() {
        val steps = planner.fallbackParse("Open YouTube, subscribe")
        AssistantRuntimeHub.setPlannedSteps(steps)
        AssistantRuntimeHub.updateStepStatus(steps.first().id, StepStatus.DONE, "Opened")
        assertEquals(StepStatus.DONE, AssistantRuntimeHub.stepQueue.value.first().status)

        val chatKey = "com.whatsapp::Rahul"
        assertTrue(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Kahan ho?"))
        AssistantRuntimeHub.appendConversationTurn(chatKey, "Kahan ho?", "Ghar par hoon!")
        assertFalse(AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, "Ghar par hoon!"))
    }
}
