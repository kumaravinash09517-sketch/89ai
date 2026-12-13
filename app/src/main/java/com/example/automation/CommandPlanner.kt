package com.example.automation

import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PlannedStep
import com.example.data.StepActionType
import com.example.network.GeminiContent
import com.example.network.GeminiDirectClient
import com.example.network.GeminiPart
import org.json.JSONArray
import java.util.Locale

class CommandPlanner(
    private val geminiClient: GeminiDirectClient = GeminiDirectClient()
) {

    suspend fun plan(
        command: String,
        apiKey: String,
        candidateModels: List<String>
    ): List<PlannedStep> {
        val clean = command.trim()
        if (clean.isBlank()) return emptyList()

        // Try Gemini JSON planning first when API key is configured
        if (apiKey.isNotBlank()) {
            val prompt = """
                Convert this Android automation command into an ordered JSON array of executable steps.
                User command: "$clean"
                
                Allowed "action" values ONLY:
                - OPEN_APP (target: app name like "YouTube" or "WhatsApp")
                - SEARCH_IN_APP (target: exact search query, e.g. "AB Blogger")
                - OPEN_CHANNEL_OR_RESULT (target: channel or item name)
                - TAP_SUBSCRIBE (target: optional channel name)
                - SELECT_VIDEO (target: "SHORT", "LONG", or "ANY")
                - TAP_LIKE (target: "")
                - POST_COMMENT (target: exact comment text if specified like "hi" or "ok", OR "__GENERATE_COMEDY__" if user asked for a short comedy/funny comment)
                - SEND_WHATSAPP_MESSAGE (target: contact name, payload: message text or "__GENERATE_AI__")
                - START_WHATSAPP_CHAT_LOOP (target: contact name or "" for all contacts, payload: optional topic/tone)
                - STOP_WHATSAPP_CHAT_LOOP (target: "")
                - WAIT (target: milliseconds e.g. "1200")
                
                Return ONLY a valid JSON array of objects with keys: "action", "label", "target", "payload".
                Example:
                [{"action":"OPEN_APP","label":"Open YouTube","target":"YouTube","payload":""}]
            """.trimIndent()

            val result = geminiClient.generateWithFallback(
                apiKey = apiKey,
                candidateModels = candidateModels,
                systemInstruction = "You are a precise Android multi-step UI task planner. Output valid JSON array only.",
                contents = listOf(GeminiContent(role = "user", parts = listOf(GeminiPart(text = prompt)))),
                temperature = 0.15,
                maxOutputTokens = 700,
                responseMimeType = "application/json"
            )

            result.onSuccess { res ->
                val parsed = parseStepsJson(res.text)
                if (parsed.isNotEmpty()) {
                    AssistantRuntimeHub.addLog(
                        LogLevel.INFO,
                        "AI Plan Ready (${res.modelUsed})",
                        "Planned ${parsed.size} step(s) for command."
                    )
                    return parsed
                }
            }.onFailure { err ->
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "AI Planner Fallback",
                    "Using local command parser (${err.message?.take(80) ?: "offline"})."
                )
            }
        }

        return fallbackParse(clean)
    }

    fun parseStepsJson(rawJson: String): List<PlannedStep> {
        return try {
            val trimmed = rawJson.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val startIdx = trimmed.indexOf('[')
            val endIdx = trimmed.lastIndexOf(']')
            if (startIdx == -1 || endIdx <= startIdx) return emptyList()

            val jsonArray = JSONArray(trimmed.substring(startIdx, endIdx + 1))
            val steps = mutableListOf<PlannedStep>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val actionRaw = obj.optString("action").trim().uppercase(Locale.US)
                val action = runCatching { StepActionType.valueOf(actionRaw) }.getOrNull() ?: continue
                val label = obj.optString("label").trim().ifBlank { action.name }
                val target = obj.optString("target").trim()
                val payload = obj.optString("payload").trim()
                steps.add(
                    PlannedStep(
                        id = AssistantRuntimeHub.nextId(),
                        index = steps.size + 1,
                        action = action,
                        label = label,
                        target = target,
                        payload = payload
                    )
                )
            }
            steps
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Deterministic multi-step parser for offline reliability and quick testing.
     */
    fun fallbackParse(command: String): List<PlannedStep> {
        val lower = command.lowercase(Locale.getDefault())
        val steps = mutableListOf<PlannedStep>()

        fun add(action: StepActionType, label: String, target: String = "", payload: String = "") {
            steps.add(
                PlannedStep(
                    id = AssistantRuntimeHub.nextId(),
                    index = steps.size + 1,
                    action = action,
                    label = label,
                    target = target,
                    payload = payload
                )
            )
        }

        // Stop command
        if (lower == "stop" || lower.contains("stop all") || lower.contains("stop chat") || lower.contains("band karo")) {
            add(StepActionType.STOP_WHATSAPP_CHAT_LOOP, "Stop active tasks & WhatsApp loop")
            return steps
        }

        // WhatsApp continuous chat loop command
        if ((lower.contains("whatsapp") || lower.contains("chat loop") || lower.contains("auto reply") || lower.contains("auto-reply")) &&
            (lower.contains("loop") || lower.contains("keep chatting") || lower.contains("ongoing") || lower.contains("auto") || lower.contains("chat with"))
        ) {
            val contact = extractAfterKeywords(command, listOf("chat with ", "reply to ", "with "))
            add(
                StepActionType.START_WHATSAPP_CHAT_LOOP,
                if (contact.isNotBlank()) "Start WhatsApp loop with $contact" else "Start WhatsApp auto-reply loop",
                target = contact,
                payload = command
            )
            return steps
        }

        // Send single WhatsApp message
        if (lower.contains("whatsapp") && (lower.contains("send ") || lower.contains("message ") || lower.contains("reply "))) {
            val contact = extractContactName(command)
            val msg = extractQuotedOrAfter(command, listOf("saying ", "message ", "text ", "reply "))
            add(StepActionType.OPEN_APP, "Open WhatsApp", target = "WhatsApp")
            if (contact.isNotBlank()) {
                add(
                    StepActionType.SEND_WHATSAPP_MESSAGE,
                    "Send message to $contact",
                    target = contact,
                    payload = msg.ifBlank { "Hi!" }
                )
                return steps
            }
        }

        // YouTube & general chained app workflow
        if (lower.contains("youtube")) {
            add(StepActionType.OPEN_APP, "Open YouTube", target = "YouTube")
        } else if (lower.contains("whatsapp")) {
            add(StepActionType.OPEN_APP, "Open WhatsApp", target = "WhatsApp")
        } else if (lower.startsWith("open ")) {
            val appName = command.substringAfter("open ", "").substringBefore(",").substringBefore(" and ").trim()
            if (appName.isNotBlank()) {
                add(StepActionType.OPEN_APP, "Open $appName", target = appName)
            }
        }

        val searchQuery = extractSearchQuery(command)
        if (searchQuery.isNotBlank()) {
            add(StepActionType.SEARCH_IN_APP, "Search \"$searchQuery\"", target = searchQuery)
        }

        if (lower.contains("channel") || searchQuery.isNotBlank() && (lower.contains("subscribe") || lower.contains("open channel"))) {
            val channelTarget = searchQuery.ifBlank { extractAfterKeywords(command, listOf("channel ")) }
            if (channelTarget.isNotBlank()) {
                add(StepActionType.OPEN_CHANNEL_OR_RESULT, "Open $channelTarget", target = channelTarget)
            }
        }

        if (lower.contains("subscribe")) {
            add(StepActionType.TAP_SUBSCRIBE, "Tap Subscribe", target = searchQuery)
        }

        val isShortVideo = lower.contains("short video") ||
            lower.contains("shorts") ||
            lower.contains("reel") ||
            (lower.contains("short") && !lower.contains("long") && !lower.contains("short comedy") && !lower.contains("short funny"))
        val isLongVideo = lower.contains("long video") || lower.contains("full video") || lower.contains("long ")

        when {
            isShortVideo -> add(StepActionType.SELECT_VIDEO, "Play a Short video", target = "SHORT")
            isLongVideo -> add(StepActionType.SELECT_VIDEO, "Play a Long video", target = "LONG")
            lower.contains("video") || lower.contains("play ") -> add(StepActionType.SELECT_VIDEO, "Open a video", target = "ANY")
        }

        if (lower.contains("like")) {
            add(StepActionType.TAP_LIKE, "Like the video")
        }

        if (lower.contains("comment")) {
            val commentTarget = when {
                lower.contains("comedy") || lower.contains("funny") || lower.contains("joke") -> "__GENERATE_COMEDY__"
                else -> extractCommentText(command).ifBlank { "Nice video!" }
            }
            val label = if (commentTarget == "__GENERATE_COMEDY__") {
                "Post short AI comedy comment"
            } else {
                "Comment \"$commentTarget\""
            }
            add(StepActionType.POST_COMMENT, label, target = commentTarget, payload = searchQuery)
        }

        return steps
    }

    private fun extractSearchQuery(command: String): String {
        val patterns = listOf(
            Regex("""(?i)search(?:\s+for|\s+channel)?\s+["']([^"']+)["']"""),
            Regex("""(?i)search(?:\s+for|\s+channel)?\s+([a-zA-Z0-9 _.-]+?)(?:,|and then|and |open |subscribe|play|like|comment|$)""")
        )
        for (regex in patterns) {
            val match = regex.find(command)
            val candidate = match?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (candidate.isNotBlank()) return candidate
        }
        return ""
    }

    private fun extractCommentText(command: String): String {
        val quoted = Regex("""(?i)comment(?:\s+text)?\s+["']([^"']+)["']""").find(command)
        if (quoted != null) return quoted.groupValues[1].trim()

        val unquoted = Regex("""(?i)comment\s+([^,]+)$""").find(command.trim())
        return unquoted?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractContactName(command: String): String {
        val match = Regex("""(?i)(?:to|with)\s+([a-zA-Z0-9 ]+?)(?:\s+saying|\s+message|\s+about|,|$)""").find(command)
        return match?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractAfterKeywords(command: String, keywords: List<String>): String {
        val lower = command.lowercase(Locale.getDefault())
        for (kw in keywords) {
            val idx = lower.indexOf(kw)
            if (idx != -1) {
                return command.substring(idx + kw.length)
                    .substringBefore(",")
                    .substringBefore(" and ")
                    .trim()
            }
        }
        return ""
    }

    private fun extractQuotedOrAfter(command: String, keywords: List<String>): String {
        val quoted = Regex("""["']([^"']+)["']""").find(command)
        if (quoted != null) return quoted.groupValues[1].trim()
        return extractAfterKeywords(command, keywords)
    }
}
