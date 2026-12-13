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
        candidateModels: List<String>,
        screenContextSummary: String = ""
    ): List<PlannedStep> {
        val clean = command.trim()
        if (clean.isBlank()) return emptyList()

        // Fast zero-latency local path for immediate control commands
        quickImmediateRoute(clean)?.let { return it }

        if (apiKey.isNotBlank()) {
            val screenBlock = if (screenContextSummary.isNotBlank()) {
                "Current Foreground Screen:\n${screenContextSummary.take(1100)}\n"
            } else {
                ""
            }

            val prompt = """
                Plan this Android Assistant 89 request into an ordered JSON array of steps.
                User request: "$clean"
                $screenBlock
                Allowed "action" values ONLY:
                - OPEN_APP (target: app name like "YouTube", "WhatsApp", "Instagram", "Facebook", "Chrome", "Play Store", "Calendar", "Maps", "GitHub", "Free Fire", "BGMI", "Ludo King")
                - WAIT_FOR_APP (target: app name or package, payload: timeout ms)
                - INSPECT_SCREEN (target: question about screen or "")
                - SEARCH_IN_APP (target: exact query)
                - OPEN_CHANNEL_OR_RESULT (target: channel, contact, or result name)
                - TAP_SUBSCRIBE (target: optional channel name)
                - SELECT_VIDEO (target: "SHORT", "LONG", or "ANY")
                - TAP_LIKE (target: "")
                - POST_COMMENT (target: exact comment text like "ok" or "hi", OR "__GENERATE_COMEDY__")
                - TAP_ELEMENT (target: visible button/menu/label text to tap)
                - TYPE_TEXT (target: text to type, payload: optional field hint)
                - SCROLL_SCREEN (target: "DOWN", "UP", "LEFT", or "RIGHT")
                - GLOBAL_ACTION (target: "BACK", "HOME", "RECENTS", "NOTIFICATIONS", or "QUICK_SETTINGS")
                - SEND_WHATSAPP_MESSAGE (target: contact name, payload: message text or "__GENERATE_AI__")
                - SEND_WHATSAPP_MEDIA (target: contact name, payload: "PHOTO" or "VIDEO" plus optional caption after "|")
                - MAKE_CALL (target: contact name or phone number, payload: "WHATSAPP_AUDIO", "WHATSAPP_VIDEO", "DIAL", "INSTAGRAM", or "FACEBOOK")
                - START_WHATSAPP_CHAT_LOOP (target: contact name or "", payload: topic/tone)
                - STOP_WHATSAPP_CHAT_LOOP (target: "")
                - WEB_SEARCH (target: search query for Google/Chrome)
                - OPEN_SETTINGS (target: "WIFI", "BLUETOOTH", "OVERLAY", "ACCESSIBILITY", "NOTIFICATIONS", "LOCATION", "APPS", "DISPLAY", "BATTERY", or "MAIN")
                - CREATE_CODE_FILE (target: filename e.g. "Helper.kt" or "build-apk.yml", payload: code instructions)
                - CHECK_UTILITY_INFO (target: "WEATHER", "CALENDAR", "LOCATION", "TIME", or "DEVICE", payload: extra query)
                - GAME_INTERACT (target: game name or button e.g. "Start", payload: tap/swipe instruction)
                - ANSWER_CONVERSATION (target: user question/prompt to answer conversationally)
                - WAIT (target: milliseconds e.g. "1200")

                Rules:
                1. If user is asking a general question, advice, coding question, or asking about the current screen, use ANSWER_CONVERSATION (or INSPECT_SCREEN then ANSWER_CONVERSATION).
                2. For multi-step app tasks, include OPEN_APP followed by exact in-app steps.
                3. Output ONLY a valid JSON array with keys: "action", "label", "target", "payload".
            """.trimIndent()

            val result = geminiClient.generateWithFallback(
                apiKey = apiKey,
                candidateModels = candidateModels,
                systemInstruction = "You are Assistant 89's ultra-fast Android screen-aware planner. Output valid JSON array ONLY.",
                contents = listOf(GeminiContent(role = "user", parts = listOf(GeminiPart(text = prompt)))),
                temperature = 0.1,
                maxOutputTokens = 750,
                responseMimeType = "application/json"
            )

            result.onSuccess { res ->
                val parsed = parseStepsJson(res.text)
                if (parsed.isNotEmpty()) {
                    AssistantRuntimeHub.addLog(
                        LogLevel.INFO,
                        "AI Plan Ready (${res.modelUsed})",
                        "Planned ${parsed.size} step(s)."
                    )
                    return parsed
                }
            }.onFailure { err ->
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "AI Planner Fallback",
                    "Using instant local parser (${err.message?.take(70) ?: "offline"})."
                )
            }
        }

        return fallbackParse(clean)
    }

    private fun quickImmediateRoute(command: String): List<PlannedStep>? {
        val lower = command.trim().lowercase(Locale.getDefault())
        return when {
            lower == "stop" || lower == "stop all" || lower == "band karo" || lower == "stop chat" ->
                listOf(makeStep(1, StepActionType.STOP_WHATSAPP_CHAT_LOOP, "Stop active tasks & WhatsApp loop"))
            lower == "go back" || lower == "back" ->
                listOf(makeStep(1, StepActionType.GLOBAL_ACTION, "Press Back", target = "BACK"))
            lower == "go home" || lower == "home screen" ->
                listOf(makeStep(1, StepActionType.GLOBAL_ACTION, "Go to Home screen", target = "HOME"))
            lower == "scroll down" ->
                listOf(makeStep(1, StepActionType.SCROLL_SCREEN, "Scroll down", target = "DOWN"))
            lower == "scroll up" ->
                listOf(makeStep(1, StepActionType.SCROLL_SCREEN, "Scroll up", target = "UP"))
            lower.contains("what is on screen") || lower.contains("what's on my screen") ||
                lower.contains("inspect screen") || lower.contains("read screen") ->
                listOf(
                    makeStep(1, StepActionType.INSPECT_SCREEN, "Inspect current screen", target = command),
                    makeStep(2, StepActionType.ANSWER_CONVERSATION, "Explain current screen", target = command)
                )
            else -> null
        }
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
                steps.add(makeStep(steps.size + 1, action, label, target, payload))
            }
            steps
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Deterministic multi-step & conversational parser for instant offline reliability and unit testing.
     */
    fun fallbackParse(command: String): List<PlannedStep> {
        val lower = command.lowercase(Locale.getDefault()).trim()
        val steps = mutableListOf<PlannedStep>()

        fun add(action: StepActionType, label: String, target: String = "", payload: String = "") {
            steps.add(makeStep(steps.size + 1, action, label, target, payload))
        }

        quickImmediateRoute(command)?.let { return it }

        // 1. WhatsApp continuous loop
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

        // 2. Audio / Video Calls (WhatsApp, Phone, Instagram, Facebook)
        if (lower.contains("video call") || lower.contains("voice call") || lower.contains("audio call") ||
            lower.startsWith("call ") || lower.contains(" call ")
        ) {
            val isVideo = lower.contains("video call")
            val channel = when {
                lower.contains("instagram") || lower.contains("insta") -> "INSTAGRAM"
                lower.contains("facebook") || lower.contains("messenger") -> "FACEBOOK"
                lower.contains("whatsapp") -> if (isVideo) "WHATSAPP_VIDEO" else "WHATSAPP_AUDIO"
                else -> if (isVideo) "WHATSAPP_VIDEO" else "DIAL"
            }
            val contact = extractCallTarget(command)
            when (channel) {
                "WHATSAPP_VIDEO", "WHATSAPP_AUDIO" -> {
                    add(StepActionType.OPEN_APP, "Open WhatsApp", target = "WhatsApp")
                    add(
                        StepActionType.MAKE_CALL,
                        "${if (isVideo) "Video" else "Voice"} call $contact on WhatsApp",
                        target = contact,
                        payload = channel
                    )
                }
                "INSTAGRAM" -> {
                    add(StepActionType.OPEN_APP, "Open Instagram", target = "Instagram")
                    add(StepActionType.MAKE_CALL, "Start Instagram call with $contact", target = contact, payload = channel)
                }
                "FACEBOOK" -> {
                    add(StepActionType.OPEN_APP, "Open Messenger / Facebook", target = "Messenger")
                    add(StepActionType.MAKE_CALL, "Start Facebook call with $contact", target = contact, payload = channel)
                }
                else -> {
                    add(StepActionType.MAKE_CALL, "Dial $contact", target = contact, payload = "DIAL")
                }
            }
            return steps
        }

        // 3. WhatsApp Photo / Video / Text Sending
        if (lower.contains("whatsapp") && (lower.contains("photo") || lower.contains("image") || lower.contains("picture") || lower.contains("video"))) {
            val contact = extractContactName(command)
            val mediaType = if (lower.contains("video")) "VIDEO" else "PHOTO"
            add(StepActionType.OPEN_APP, "Open WhatsApp", target = "WhatsApp")
            add(
                StepActionType.SEND_WHATSAPP_MEDIA,
                "Send $mediaType to ${contact.ifBlank { "contact" }} on WhatsApp",
                target = contact,
                payload = mediaType
            )
            return steps
        }

        if (lower.contains("whatsapp") && (lower.contains("send ") || lower.contains("message ") || lower.contains("reply ") || lower.contains("text "))) {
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

        // 4. Create Code / GitHub Workflow files
        if ((lower.contains("create ") || lower.contains("write ") || lower.contains("generate ")) &&
            (lower.contains("code") || lower.contains(".kt") || lower.contains(".py") ||
                lower.contains(".yml") || lower.contains("workflow") || lower.contains("script") || lower.contains("file"))
        ) {
            val fileName = extractCodeFilename(command)
            add(
                StepActionType.CREATE_CODE_FILE,
                "Create code file $fileName",
                target = fileName,
                payload = command
            )
            return steps
        }

        // 5. Android Settings
        if (lower.contains("settings") || lower.startsWith("allow ") || lower.contains("enable wifi") || lower.contains("bluetooth")) {
            val settingsTarget = when {
                lower.contains("wifi") || lower.contains("wi-fi") -> "WIFI"
                lower.contains("bluetooth") -> "BLUETOOTH"
                lower.contains("overlay") -> "OVERLAY"
                lower.contains("accessibility") -> "ACCESSIBILITY"
                lower.contains("notification") -> "NOTIFICATIONS"
                lower.contains("location") -> "LOCATION"
                lower.contains("battery") -> "BATTERY"
                lower.contains("display") -> "DISPLAY"
                lower.contains("app") -> "APPS"
                else -> "MAIN"
            }
            add(StepActionType.OPEN_SETTINGS, "Open $settingsTarget settings", target = settingsTarget)
            return steps
        }

        // 6. Chrome / Google Web Search / APK Search (prioritized when user explicitly names Chrome/Google)
        if (lower.contains("chrome") || lower.contains("google search") || lower.startsWith("search google") ||
            lower.contains("search on google") || lower.contains("apk")
        ) {
            val query = extractSearchQuery(command).ifBlank {
                command.replace(Regex("""(?i)open\s+chrome\s*(?:and|,)?\s*search(?:\s+for)?"""), "").trim()
            }
            add(StepActionType.WEB_SEARCH, "Search web for \"$query\"", target = query)
            return steps
        }

        // 7. Utilities (Weather, Calendar, Location, Time)
        if (lower.contains("weather") || lower.contains("calendar") || lower.contains("schedule") ||
            lower.contains("what time") || lower.contains("current time") || lower.contains("my location")
        ) {
            val kind = when {
                lower.contains("weather") -> "WEATHER"
                lower.contains("calendar") || lower.contains("schedule") -> "CALENDAR"
                lower.contains("location") -> "LOCATION"
                else -> "TIME"
            }
            add(StepActionType.CHECK_UTILITY_INFO, "Check $kind info", target = kind, payload = command)
            return steps
        }

        // 8. Games (Free Fire, PUBG/BGMI, Ludo King, Car Games)
        if (lower.contains("free fire") || lower.contains("freefire") ||
            lower.contains("pubg") || lower.contains("bgmi") ||
            lower.contains("ludo") || lower.contains("car game")
        ) {
            val gameName = when {
                lower.contains("free fire") || lower.contains("freefire") -> "Free Fire"
                lower.contains("bgmi") -> "BGMI"
                lower.contains("pubg") -> "PUBG"
                lower.contains("ludo") -> "Ludo King"
                else -> "Car Game"
            }
            add(StepActionType.OPEN_APP, "Open $gameName", target = gameName)
            val gameTap = extractAfterKeywords(command, listOf("tap ", "click ", "press ", "play "))
            if (gameTap.isNotBlank() || lower.contains("start") || lower.contains("roll")) {
                add(
                    StepActionType.GAME_INTERACT,
                    "Interact in $gameName",
                    target = gameName,
                    payload = gameTap.ifBlank { "Start" }
                )
            }
            return steps
        }

        // 9. YouTube, Instagram, Facebook & general chained app workflow
        var detectedApp = ""
        when {
            lower.contains("youtube") -> {
                detectedApp = "YouTube"
                add(StepActionType.OPEN_APP, "Open YouTube", target = "YouTube")
            }
            lower.contains("whatsapp") -> {
                detectedApp = "WhatsApp"
                add(StepActionType.OPEN_APP, "Open WhatsApp", target = "WhatsApp")
            }
            lower.contains("instagram") || lower.contains("insta") -> {
                detectedApp = "Instagram"
                add(StepActionType.OPEN_APP, "Open Instagram", target = "Instagram")
            }
            lower.contains("facebook") || lower.contains("fb") -> {
                detectedApp = "Facebook"
                add(StepActionType.OPEN_APP, "Open Facebook", target = "Facebook")
            }
            lower.contains("play store") || lower.contains("playstore") -> {
                detectedApp = "Play Store"
                add(StepActionType.OPEN_APP, "Open Play Store", target = "Play Store")
            }
            lower.startsWith("open ") -> {
                val appName = command.substringAfter("open ", "")
                    .substringBefore(",")
                    .substringBefore(" and ")
                    .trim()
                if (appName.isNotBlank()) {
                    detectedApp = appName
                    add(StepActionType.OPEN_APP, "Open $appName", target = appName)
                }
            }
        }

        val searchQuery = extractSearchQuery(command)
        if (searchQuery.isNotBlank()) {
            add(StepActionType.SEARCH_IN_APP, "Search \"$searchQuery\"", target = searchQuery)
        }

        if (lower.contains("channel") || (searchQuery.isNotBlank() && (lower.contains("subscribe") || lower.contains("open channel")))) {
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
            isShortVideo -> add(StepActionType.SELECT_VIDEO, "Play a Short video / Reel", target = "SHORT")
            isLongVideo -> add(StepActionType.SELECT_VIDEO, "Play a Long video", target = "LONG")
            lower.contains("video") || lower.contains("play ") -> add(StepActionType.SELECT_VIDEO, "Open a video", target = "ANY")
        }

        if (lower.contains("like")) {
            add(StepActionType.TAP_LIKE, "Like content")
        }

        if (lower.contains("comment")) {
            val commentTarget = when {
                lower.contains("comedy") || lower.contains("funny") || lower.contains("joke") -> "__GENERATE_COMEDY__"
                else -> extractCommentText(command).ifBlank { "Nice!" }
            }
            val label = if (commentTarget == "__GENERATE_COMEDY__") {
                "Post short AI comedy comment"
            } else {
                "Comment \"$commentTarget\""
            }
            add(StepActionType.POST_COMMENT, label, target = commentTarget, payload = searchQuery)
        }

        // Generic tap / scroll inside current screen
        if (steps.isEmpty() && (lower.startsWith("tap ") || lower.startsWith("click ") || lower.startsWith("press "))) {
            val tapLabel = extractAfterKeywords(command, listOf("tap ", "click ", "press "))
            if (tapLabel.isNotBlank()) {
                add(StepActionType.TAP_ELEMENT, "Tap \"$tapLabel\"", target = tapLabel)
                return steps
            }
        }

        if (steps.isEmpty() && lower.contains("scroll")) {
            val dir = when {
                lower.contains("up") -> "UP"
                lower.contains("left") -> "LEFT"
                lower.contains("right") -> "RIGHT"
                else -> "DOWN"
            }
            add(StepActionType.SCROLL_SCREEN, "Scroll $dir", target = dir)
            return steps
        }

        // Conversational fallback for questions or natural chat
        if (steps.isEmpty() && detectedApp.isBlank()) {
            add(StepActionType.ANSWER_CONVERSATION, "Answer conversationally", target = command)
        }

        return steps
    }

    private fun makeStep(
        index: Int,
        action: StepActionType,
        label: String,
        target: String = "",
        payload: String = ""
    ): PlannedStep {
        return PlannedStep(
            id = AssistantRuntimeHub.nextId(),
            index = index,
            action = action,
            label = label,
            target = target,
            payload = payload
        )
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
        val toMatch = Regex("""(?i)(?:to|with)\s+([a-zA-Z0-9 _.-]+?)(?:\s+on\s+whatsapp|\s+saying|\s+message|\s+text|\s+photo|\s+video|,|$)""").find(command)
        val first = toMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (first.isNotBlank()) return first
        val beforeSaying = Regex("""(?i)whatsapp\s+([a-zA-Z0-9 ]+?)\s+(?:saying|message|hi|hello)""").find(command)
        return beforeSaying?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractCallTarget(command: String): String {
        val match = Regex("""(?i)(?:video\s+call|voice\s+call|audio\s+call|call)\s+(?:to\s+)?([a-zA-Z0-9+ _.-]+?)(?:\s+on\s+whatsapp|\s+on\s+instagram|\s+on\s+facebook|\s+on\s+phone|,|$)""").find(command)
        return match?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractCodeFilename(command: String): String {
        val match = Regex("""([a-zA-Z0-9_-]+\.(?:kt|java|py|yml|yaml|json|js|ts|html|xml|md))""").find(command)
        if (match != null) return match.groupValues[1]
        val lower = command.lowercase(Locale.getDefault())
        return when {
            lower.contains("workflow") || lower.contains("github") -> "build-apk.yml"
            lower.contains("python") -> "assistant_script.py"
            lower.contains("html") -> "index.html"
            else -> "AssistantHelper.kt"
        }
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
