package com.example.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PlannedStep
import com.example.data.SecureConfigRepository
import com.example.data.StepActionType
import com.example.data.StepStatus
import com.example.network.GeminiDirectClient
import com.example.service.AssistantAccessibilityService
import com.example.voice.VoiceReplySpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hands-free, screen-aware multi-step executor & conversational handler for Assistant 89.
 * Waits for target apps/UI trees to finish loading before tapping, retries with gesture fallbacks,
 * logs every transition clearly, and supports optional TTS voice feedback & continuous re-listen.
 */
class MultiStepExecutor private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiClient = GeminiDirectClient()
    private val planner = CommandPlanner(geminiClient)
    private val configRepo = SecureConfigRepository.getInstance(appContext)
    private val speaker = VoiceReplySpeaker.getInstance(appContext)

    private var activeJob: Job? = null
    private var continuousCycleListener: (() -> Unit)? = null

    fun setContinuousCycleListener(listener: (() -> Unit)?) {
        continuousCycleListener = listener
    }

    fun executeCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isBlank()) return

        activeJob?.cancel()
        AssistantRuntimeHub.resetAbort()

        activeJob = scope.launch {
            AssistantRuntimeHub.setExecutingSteps(true)
            AssistantRuntimeHub.setOverlayStatus("Inspecting screen & planning…")
            AssistantRuntimeHub.addLog(LogLevel.INFO, "Command Received", command)

            // Capture fresh screen context before planning
            val screenSnapshot = AssistantAccessibilityService.instance?.refreshScreenSnapshot()
                ?: AssistantRuntimeHub.screenSnapshot.value

            val config = configRepo.currentConfig
            val steps = planner.plan(
                command = command,
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                screenContextSummary = screenSnapshot.summaryText
            )

            if (steps.isEmpty()) {
                AssistantRuntimeHub.setExecutingSteps(false)
                AssistantRuntimeHub.setOverlayStatus("Could not understand command")
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "No Executable Steps",
                    "Try a question or multi-step command (YouTube, WhatsApp, Call, Settings, Code, Chrome, or Games)."
                )
                return@launch
            }

            AssistantRuntimeHub.setPlannedSteps(steps)

            for (step in steps) {
                if (AssistantRuntimeHub.isAbortRequested()) break

                AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.RUNNING, "Checking screen readiness…")
                AssistantRuntimeHub.setOverlayStatus("Step ${step.index}/${steps.size}: ${step.label}")

                val result = runSingleStep(step)
                if (result.isSuccess) {
                    val detail = result.getOrNull().orEmpty().ifBlank { "Completed" }
                    AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.DONE, detail)
                    AssistantRuntimeHub.addLog(LogLevel.SUCCESS, "Step ${step.index}: ${step.label}", detail)
                } else {
                    val reason = result.exceptionOrNull()?.message ?: "Step failed"
                    AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.FAILED, reason)
                    AssistantRuntimeHub.addLog(LogLevel.ERROR, "Step ${step.index} Failed", reason)
                }

                delay(380L)
            }

            AssistantRuntimeHub.setExecutingSteps(false)
            if (AssistantRuntimeHub.isAbortRequested()) {
                AssistantRuntimeHub.setOverlayStatus("Execution stopped")
            } else {
                val summaryStatus = if (steps.size == 1 && steps.first().action == StepActionType.ANSWER_CONVERSATION) {
                    "Replied • Ready"
                } else {
                    "All ${steps.size} steps finished"
                }
                AssistantRuntimeHub.setOverlayStatus(summaryStatus)
                if (configRepo.currentConfig.continuousVoiceMode) {
                    continuousCycleListener?.invoke()
                }
            }
        }
    }

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        speaker.stop()
        AssistantRuntimeHub.requestAbort()
        configRepo.setAutoReplyEnabled(false)
        AssistantRuntimeHub.clearPendingReplies()
        AssistantRuntimeHub.addLog(LogLevel.WARNING, "Execution Stopped", "Stopped active tasks, voice TTS, and WhatsApp loop.")
    }

    private suspend fun runSingleStep(step: PlannedStep): Result<String> {
        val accessibility = AssistantAccessibilityService.instance
        val nonAccessibilityActions = setOf(
            StepActionType.OPEN_APP,
            StepActionType.START_WHATSAPP_CHAT_LOOP,
            StepActionType.STOP_WHATSAPP_CHAT_LOOP,
            StepActionType.WEB_SEARCH,
            StepActionType.OPEN_SETTINGS,
            StepActionType.CREATE_CODE_FILE,
            StepActionType.CHECK_UTILITY_INFO,
            StepActionType.ANSWER_CONVERSATION,
            StepActionType.WAIT
        )

        if (step.action !in nonAccessibilityActions && accessibility == null) {
            return Result.failure(
                IllegalStateException("Accessibility Service is inactive. Enable Assistant 89 in Setup.")
            )
        }

        return when (step.action) {
            StepActionType.OPEN_APP -> openAppByNameAndWaitReady(step.target, accessibility)

            StepActionType.WAIT_FOR_APP -> {
                val svc = accessibility ?: return Result.success("Waited")
                val pkgs = resolveCandidatePackages(step.target).toSet()
                val ready = if (pkgs.isNotEmpty()) svc.waitForPackageReady(pkgs) else false
                if (ready) Result.success("Screen ready for ${step.target}")
                else Result.success("Screen wait completed")
            }

            StepActionType.INSPECT_SCREEN -> {
                val snap = accessibility?.refreshScreenSnapshot() ?: AssistantRuntimeHub.screenSnapshot.value
                Result.success("Inspected ${snap.appDisplayName.ifBlank { "screen" }} (${snap.elements.size} UI nodes)")
            }

            StepActionType.SEARCH_IN_APP -> {
                val svc = accessibility!!
                AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.RUNNING, "Waiting for search bar…")
                val uiWorked = retryWithLog(step, attempts = 3, delayMs = 650L) {
                    svc.performSearchInActiveApp(step.target)
                }
                if (uiWorked) {
                    delay(1_100L)
                    Result.success("Searched \"${step.target}\"")
                } else if (svc.isYouTubeActive()) {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(step.target)}")
                    ).apply {
                        setPackage(Constants.PACKAGE_YOUTUBE)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { appContext.startActivity(intent) }.fold(
                        onSuccess = {
                            svc.waitForPackageReady(setOf(Constants.PACKAGE_YOUTUBE), 4_500L)
                            Result.success("Opened YouTube search fallback for \"${step.target}\"")
                        },
                        onFailure = { Result.failure(it) }
                    )
                } else {
                    Result.failure(IllegalStateException("Search field not ready for \"${step.target}\"."))
                }
            }

            StepActionType.OPEN_CHANNEL_OR_RESULT -> {
                val svc = accessibility!!
                val opened = retryWithLog(step, attempts = 4, delayMs = 750L) {
                    svc.tapChannelOrTextResult(step.target)
                }
                if (opened) Result.success("Opened ${step.target}")
                else Result.failure(IllegalStateException("Could not find \"${step.target}\" on screen."))
            }

            StepActionType.TAP_SUBSCRIBE -> {
                val svc = accessibility!!
                val tapped = retryWithLog(step, attempts = 4, delayMs = 750L) {
                    svc.tapSubscribeButton()
                }
                if (tapped) Result.success("Subscribed (or already subscribed)")
                else Result.failure(IllegalStateException("Subscribe button not found on current screen."))
            }

            StepActionType.SELECT_VIDEO -> {
                val svc = accessibility!!
                val mode = step.target.uppercase().ifBlank { "ANY" }
                val selected = retryWithLog(step, attempts = 4, delayMs = 850L) {
                    svc.selectYouTubeVideo(mode)
                }
                if (selected) Result.success("Playing $mode video")
                else Result.failure(IllegalStateException("Could not locate a $mode video to play."))
            }

            StepActionType.TAP_LIKE -> {
                val svc = accessibility!!
                val liked = retryWithLog(step, attempts = 4, delayMs = 750L) {
                    svc.tapLikeButton()
                }
                if (liked) Result.success("Video liked")
                else Result.failure(IllegalStateException("Like button not visible on player."))
            }

            StepActionType.POST_COMMENT -> {
                val svc = accessibility!!
                val config = configRepo.currentConfig
                val commentText = if (step.target == "__GENERATE_COMEDY__") {
                    if (config.isReadyForGemini) {
                        geminiClient.generateShortComedyComment(
                            apiKey = config.geminiApiKey,
                            candidateModels = config.orderedCandidateModels(),
                            contextHint = step.payload
                        ).getOrNull()?.text ?: "Bhai video dekh ke hassi ruk nahi rahi!"
                    } else {
                        "Itna funny video, dil khush ho gaya!"
                    }
                } else {
                    step.target.ifBlank { "Nice video!" }
                }

                val posted = retryWithLog(step, attempts = 4, delayMs = 850L) {
                    svc.postYouTubeComment(commentText)
                }
                if (posted) Result.success("Commented: \"$commentText\"")
                else Result.failure(IllegalStateException("Could not open comments or tap Send."))
            }

            StepActionType.TAP_ELEMENT -> {
                val svc = accessibility!!
                val tapped = retryWithLog(step, attempts = 3, delayMs = 650L) {
                    svc.tapElementByLabel(step.target)
                }
                if (tapped) Result.success("Tapped \"${step.target}\"")
                else Result.failure(IllegalStateException("UI element \"${step.target}\" not found."))
            }

            StepActionType.TYPE_TEXT -> {
                val svc = accessibility!!
                val typed = retryWithLog(step, attempts = 3, delayMs = 600L) {
                    svc.typeIntoFocusedOrMatchingField(step.target, step.payload)
                }
                if (typed) Result.success("Typed \"${step.target.take(40)}\"")
                else Result.failure(IllegalStateException("No editable field ready."))
            }

            StepActionType.SCROLL_SCREEN -> {
                val dir = step.target.uppercase().ifBlank { "DOWN" }
                val ok = accessibility!!.scrollScreen(dir)
                if (ok) Result.success("Scrolled $dir")
                else Result.failure(IllegalStateException("Could not scroll $dir."))
            }

            StepActionType.GLOBAL_ACTION -> {
                val ok = accessibility!!.performGlobalNavigation(step.target)
                if (ok) Result.success("Performed ${step.target}")
                else Result.failure(IllegalStateException("Global action ${step.target} failed."))
            }

            StepActionType.SEND_WHATSAPP_MESSAGE -> {
                val svc = accessibility!!
                val config = configRepo.currentConfig
                val messageText = if (step.payload == "__GENERATE_AI__" && config.isReadyForGemini) {
                    geminiClient.generateWhatsAppReply(
                        apiKey = config.geminiApiKey,
                        candidateModels = config.orderedCandidateModels(),
                        sender = step.target,
                        incomingMessage = "Start a friendly conversation with ${step.target}.",
                        history = emptyList(),
                        systemInstruction = config.customSystemPrompt
                    ).getOrNull()?.text ?: "Hi!"
                } else {
                    step.payload.ifBlank { "Hi!" }
                }

                svc.waitForPackageReady(Constants.WHATSAPP_PACKAGES, 5_000L)
                val sent = retryWithLog(step, attempts = 4, delayMs = 800L) {
                    svc.sendWhatsAppMessageToContact(step.target, messageText)
                }
                if (sent) Result.success("Sent to ${step.target}: \"$messageText\"")
                else Result.failure(IllegalStateException("Could not send WhatsApp message to \"${step.target}\"."))
            }

            StepActionType.SEND_WHATSAPP_MEDIA -> {
                val svc = accessibility!!
                svc.waitForPackageReady(Constants.WHATSAPP_PACKAGES, 5_000L)
                val parts = step.payload.split("|", limit = 2)
                val mediaType = parts.firstOrNull().orEmpty().ifBlank { "PHOTO" }
                val caption = parts.getOrNull(1).orEmpty().trim()
                val sent = retryWithLog(step, attempts = 3, delayMs = 900L) {
                    svc.sendWhatsAppMediaToContact(step.target, mediaType, caption)
                }
                if (sent) Result.success("Sent $mediaType to ${step.target}")
                else Result.failure(IllegalStateException("Could not send $mediaType to \"${step.target}\" on WhatsApp."))
            }

            StepActionType.MAKE_CALL -> handleMakeCall(step, accessibility)

            StepActionType.START_WHATSAPP_CHAT_LOOP -> {
                configRepo.saveWhatsAppSettings(
                    targetContact = step.target,
                    systemPrompt = step.payload.ifBlank { configRepo.currentConfig.customSystemPrompt }
                )
                configRepo.setAutoReplyEnabled(true)
                val targetLabel = step.target.ifBlank { "All contacts" }
                Result.success("WhatsApp chat loop active ($targetLabel)")
            }

            StepActionType.STOP_WHATSAPP_CHAT_LOOP -> {
                configRepo.setAutoReplyEnabled(false)
                AssistantRuntimeHub.clearPendingReplies()
                Result.success("WhatsApp loop stopped")
            }

            StepActionType.WEB_SEARCH -> handleWebSearch(step.target, accessibility)

            StepActionType.OPEN_SETTINGS -> handleOpenSettings(step.target)

            StepActionType.CREATE_CODE_FILE -> handleCreateCodeFile(step.target, step.payload)

            StepActionType.CHECK_UTILITY_INFO -> handleUtilityInfo(step.target, step.payload, accessibility)

            StepActionType.GAME_INTERACT -> handleGameInteraction(step, accessibility!!)

            StepActionType.ANSWER_CONVERSATION -> handleConversation(step.target.ifBlank { step.label })

            StepActionType.WAIT -> {
                val ms = step.target.toLongOrNull()?.coerceIn(200L, 10_000L) ?: 1000L
                delay(ms)
                Result.success("Waited ${ms}ms")
            }
        }
    }

    private suspend fun openAppByNameAndWaitReady(
        appNameOrPkg: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val candidates = resolveCandidatePackages(appNameOrPkg)
        val pm = appContext.packageManager
        val resolvedPackage = candidates.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: findLauncherPackageByLabel(appNameOrPkg.trim().lowercase())

        val launchIntent = resolvedPackage?.let { pm.getLaunchIntentForPackage(it) }
            ?: return Result.failure(IllegalStateException("App \"$appNameOrPkg\" is not installed."))

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        appContext.startActivity(launchIntent)

        if (accessibility != null) {
            AssistantRuntimeHub.setOverlayStatus("Waiting for $appNameOrPkg to load…")
            val ready = accessibility.waitForPackageReady(setOf(resolvedPackage), Constants.APP_LOAD_WAIT_TIMEOUT_MS)
            return if (ready) {
                Result.success("Opened & ready: $appNameOrPkg ($resolvedPackage)")
            } else {
                Result.success("Launched $appNameOrPkg ($resolvedPackage)")
            }
        }

        delay(1_600L)
        return Result.success("Opened $appNameOrPkg ($resolvedPackage)")
    }

    private suspend fun handleMakeCall(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val mode = step.payload.uppercase()
        val contact = step.target.trim()

        if (mode == "DIAL") {
            val cleanNumber = contact.filter { it.isDigit() || it == '+' }
            if (cleanNumber.length >= 3) {
                val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNumber")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(dialIntent)
                return Result.success("Opened Dialer for $cleanNumber")
            }
            val contactsIntent = Intent(Intent.ACTION_DIAL).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(contactsIntent)
            return Result.success("Opened Phone Dialer (search $contact)")
        }

        val svc = accessibility ?: return Result.failure(IllegalStateException("Accessibility Service needed for in-app calls."))
        val isVideo = mode.contains("VIDEO")
        if (mode.startsWith("WHATSAPP")) {
            svc.waitForPackageReady(Constants.WHATSAPP_PACKAGES, 5_000L)
        }
        val started = retryWithLog(step, attempts = 3, delayMs = 800L) {
            svc.triggerCallInActiveApp(contact, isVideo)
        }
        return if (started) {
            Result.success("${if (isVideo) "Video" else "Voice"} call triggered for $contact")
        } else {
            Result.failure(IllegalStateException("Could not trigger call button for \"$contact\"."))
        }
    }

    private suspend fun handleWebSearch(
        query: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val q = query.trim().ifBlank { "latest news" }
        val url = "https://www.google.com/search?q=${Uri.encode(q)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (appContext.packageManager.getLaunchIntentForPackage(Constants.PACKAGE_CHROME) != null) {
                setPackage(Constants.PACKAGE_CHROME)
            }
        }
        return runCatching {
            appContext.startActivity(intent)
            accessibility?.waitForPackageReady(setOf(Constants.PACKAGE_CHROME, Constants.PACKAGE_GOOGLE_APP), 4_500L)
            "Opened Google search for \"$q\""
        }
    }

    private fun handleOpenSettings(target: String): Result<String> {
        val action = when (target.uppercase()) {
            "WIFI" -> Settings.ACTION_WIFI_SETTINGS
            "BLUETOOTH" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "OVERLAY" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
            "ACCESSIBILITY" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "NOTIFICATIONS" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "LOCATION" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "APPS" -> Settings.ACTION_APPLICATION_SETTINGS
            "DISPLAY" -> Settings.ACTION_DISPLAY_SETTINGS
            "BATTERY" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply {
            if (action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION) {
                data = Uri.parse("package:${appContext.packageName}")
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            "Opened $target settings"
        }
    }

    private suspend fun handleCreateCodeFile(fileName: String, instructions: String): Result<String> {
        val safeName = fileName.trim().replace(Regex("""[^a-zA-Z0-9._-]"""), "_").ifBlank { "AssistantCode.kt" }
        val config = configRepo.currentConfig
        val content = if (config.isReadyForGemini) {
            geminiClient.generateCodeFileContent(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                requestDescription = instructions,
                fileName = safeName
            ).getOrNull()?.text
        } else {
            null
        } ?: defaultCodeTemplate(safeName, instructions)

        return runCatching {
            val dir = appContext.getExternalFilesDir("Assistant89Code") ?: File(appContext.filesDir, "Assistant89Code")
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, safeName)
            outFile.writeText(content)
            AssistantRuntimeHub.setLastGeneratedFilePath(outFile.absolutePath)

            val preview = "Saved ${outFile.name} (${content.lines().size} lines) to ${outFile.absolutePath}"
            AssistantRuntimeHub.appendAssistantConversation(
                userText = instructions,
                assistantText = "$preview\n\n${content.take(420)}",
                modelTag = "Code Studio"
            )

            // Offer opening in external Code Studio / editor if available
            runCatching {
                val uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    outFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(shareIntent, "Open or Share $safeName").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
            }

            preview
        }
    }

    private suspend fun handleUtilityInfo(
        kind: String,
        rawPrompt: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        return when (kind.uppercase()) {
            "TIME" -> {
                val now = SimpleDateFormat("EEEE, dd MMM yyyy • hh:mm a", Locale.getDefault()).format(Date())
                val msg = "Current time is $now."
                deliverConversationalOutput(rawPrompt, msg, "Device Clock")
                Result.success(msg)
            }
            "CALENDAR" -> {
                val calIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_APP_CALENDAR)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val fallbackIntent = Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { appContext.startActivity(calIntent) }.onFailure {
                    runCatching { appContext.startActivity(fallbackIntent) }
                }
                accessibility?.waitForPackageReady(setOf(Constants.PACKAGE_CALENDAR, "com.android.calendar"), 4_000L)
                val snap = accessibility?.refreshScreenSnapshot()
                val info = snap?.summaryText?.take(320) ?: "Opened Calendar."
                deliverConversationalOutput(rawPrompt, "Opened Calendar.\n$info", "Calendar")
                Result.success("Opened Calendar")
            }
            "WEATHER" -> {
                handleWebSearch(rawPrompt.ifBlank { "current weather today" }, accessibility)
            }
            "LOCATION" -> {
                val mapsIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=my+location")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { appContext.startActivity(mapsIntent) }
                val tz = java.util.TimeZone.getDefault().id
                deliverConversationalOutput(
                    rawPrompt,
                    "Opened Maps to show your current location (Device timezone: $tz).",
                    "Maps"
                )
                Result.success("Opened Maps for location")
            }
            else -> {
                val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                val msg = if (pct >= 0) "Battery level is $pct%." else "Device status checked."
                deliverConversationalOutput(rawPrompt, msg, "Device")
                Result.success(msg)
            }
        }
    }

    private suspend fun handleGameInteraction(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        val actionHint = step.payload.ifBlank { "Start" }
        val pkgs = resolveCandidatePackages(step.target).toSet()
        if (pkgs.isNotEmpty()) {
            accessibility.waitForPackageReady(pkgs, 6_000L)
        }

        // First try accessibility text tap (works in Ludo King, menus, lobbies)
        if (accessibility.tapElementByLabel(actionHint)) {
            return Result.success("Tapped \"$actionHint\" in ${step.target}")
        }

        // Safe coordinate fallback for Unity/Unreal game menus (Free Fire, BGMI, Car Games)
        val lower = actionHint.lowercase()
        val tapped = when {
            lower.contains("start") || lower.contains("play") -> accessibility.dispatchNormalizedTap(0.84f, 0.84f)
            lower.contains("roll") || lower.contains("dice") -> accessibility.dispatchNormalizedTap(0.50f, 0.82f)
            lower.contains("left") -> accessibility.dispatchSwipeGesture(450f, 900f, 220f, 900f, 250L)
            lower.contains("right") -> accessibility.dispatchSwipeGesture(450f, 900f, 680f, 900f, 250L)
            else -> accessibility.dispatchNormalizedTap(0.50f, 0.72f)
        }
        return if (tapped) {
            Result.success("Performed game action \"$actionHint\"")
        } else {
            Result.failure(IllegalStateException("Game screen did not accept gesture."))
        }
    }

    private suspend fun handleConversation(userPrompt: String): Result<String> {
        val config = configRepo.currentConfig
        if (!config.isReadyForGemini) {
            val msg = "Please save your Gemini API Key in Assistant 89 to enable conversational Q&A."
            deliverConversationalOutput(userPrompt, msg, "Setup Needed")
            return Result.failure(IllegalStateException(msg))
        }

        val snap = AssistantAccessibilityService.instance?.refreshScreenSnapshot()
            ?: AssistantRuntimeHub.screenSnapshot.value
        val history = AssistantRuntimeHub.getAssistantDialogHistorySnapshot()

        val result = geminiClient.generateConversationalReply(
            apiKey = config.geminiApiKey,
            candidateModels = config.orderedCandidateModels(),
            userQuery = userPrompt,
            screenSummary = snap.summaryText,
            history = history
        )

        return result.fold(
            onSuccess = { res ->
                if (res.modelUsed != config.activeModel) {
                    configRepo.saveActiveModel(res.modelUsed)
                }
                deliverConversationalOutput(userPrompt, res.text, res.modelUsed)
                Result.success(res.text.take(160))
            },
            onFailure = { err ->
                val msg = err.message ?: "Could not get Gemini response"
                deliverConversationalOutput(userPrompt, "Error: $msg", "Fallback")
                Result.failure(err)
            }
        )
    }

    private fun deliverConversationalOutput(userPrompt: String, reply: String, tag: String) {
        AssistantRuntimeHub.appendAssistantConversation(userPrompt, reply, tag)
        AssistantRuntimeHub.setOverlayStatus(reply.take(80))
        if (configRepo.currentConfig.voiceTtsEnabled) {
            speaker.speak(reply) {
                if (configRepo.currentConfig.continuousVoiceMode && !AssistantRuntimeHub.isAbortRequested()) {
                    continuousCycleListener?.invoke()
                }
            }
        }
    }

    private fun resolveCandidatePackages(appNameOrPkg: String): List<String> {
        val clean = appNameOrPkg.trim()
        val lower = clean.lowercase()
        Constants.KNOWN_APP_PACKAGES[lower]?.let { return it }
        Constants.KNOWN_APP_PACKAGES.entries.firstOrNull { (key, _) -> lower.contains(key) }?.let {
            return it.value
        }
        if (clean.contains(".")) return listOf(clean)
        return findLauncherPackageByLabel(lower)?.let { listOf(it) } ?: emptyList()
    }

    private fun findLauncherPackageByLabel(queryLower: String): String? {
        if (queryLower.isBlank()) return null
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        return apps.firstOrNull { resolve ->
            val label = resolve.loadLabel(pm).toString().lowercase()
            label == queryLower || label.contains(queryLower)
        }?.activityInfo?.packageName
    }

    private suspend fun retryWithLog(
        step: PlannedStep,
        attempts: Int,
        delayMs: Long,
        block: suspend () -> Boolean
    ): Boolean {
        repeat(attempts) { attempt ->
            if (AssistantRuntimeHub.isAbortRequested()) return false
            if (attempt > 0) {
                AssistantRuntimeHub.updateStepStatus(
                    step.id,
                    StepStatus.RUNNING,
                    "Retry ${attempt + 1}/$attempts • waiting for UI…"
                )
            }
            if (runCatching { block() }.getOrDefault(false)) return true
            if (attempt < attempts - 1) delay(delayMs)
        }
        return false
    }

    private fun defaultCodeTemplate(fileName: String, instructions: String): String {
        return when {
            fileName.endsWith(".yml") || fileName.endsWith(".yaml") -> """
                name: Assistant89 Generated Workflow
                on: [push]
                jobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/checkout@v4
                      - name: Build Debug APK
                        run: ./gradlew assembleDebug
            """.trimIndent()
            fileName.endsWith(".py") -> """
                # Generated by Assistant 89: $instructions
                def main():
                    print("Hello from Assistant 89")

                if __name__ == "__main__":
                    main()
            """.trimIndent()
            else -> """
                // Generated by Assistant 89: $instructions
                package com.example.generated

                object GeneratedHelper {
                    fun info(): String = "Ready"
                }
            """.trimIndent()
        }
    }

    companion object {
        @Volatile
        private var instance: MultiStepExecutor? = null

        fun getInstance(context: Context): MultiStepExecutor {
            return instance ?: synchronized(this) {
                instance ?: MultiStepExecutor(context.applicationContext).also { instance = it }
            }
        }
    }
}
