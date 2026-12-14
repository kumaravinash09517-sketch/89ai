package com.example.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.AvatarExpression
import com.example.data.LogLevel
import com.example.data.PhoneSearchHelper
import com.example.data.PlannedStep
import com.example.data.SecureConfigRepository
import com.example.data.StepActionType
import com.example.data.StepStatus
import com.example.data.UserMemoryRepository
import com.example.network.GeminiDirectClient
import com.example.service.AssistantAccessibilityService
import com.example.service.ServiceStatusHelper
import com.example.vision.CameraFaceRecognizer
import com.example.vision.ScreenVisionManager
import com.example.voice.VoiceCommandController
import com.example.voice.VoiceReplySpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hands-free, full-screen-aware multi-step executor & conversational handler for Assistant 89:
 * - Full multi-window UI tree + optional MediaProjection / API 30 visual screenshot understanding
 * - Persistent user memory (Avinash / Avinash sir, profile, facts, recent tasks)
 * - Smart Contacts & Scoped File/Downloads + File Manager automation
 * - Universal Notification Inspector ("Kundli")
 * - Interactive AI-to-AI chat (Meta AI on WhatsApp / Gemini app)
 * - Quick Device Toggles (Wi-Fi, Bluetooth, Hotspot, Airplane/Flight, Flashlight/Torch)
 * - Android Code Studio / Dev app automation + Ludo visual turn play
 */
class MultiStepExecutor private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiClient = GeminiDirectClient()
    private val planner = CommandPlanner(geminiClient)
    private val configRepo = SecureConfigRepository.getInstance(appContext)
    private val memoryRepo = UserMemoryRepository.getInstance(appContext)
    private val speaker = VoiceReplySpeaker.getInstance(appContext)

    private var activeJob: Job? = null
    private var continuousCycleListener: (() -> Unit)? = null

    @Volatile
    private var cachedRunScreenshotBase64: String? = null

    fun setContinuousCycleListener(listener: (() -> Unit)?) {
        continuousCycleListener = listener
    }

    fun executeCommand(rawCommand: String, manualTrigger: Boolean = true) {
        val guardEnabled = configRepo.currentConfig.wakePhraseGuardEnabled
        val (accepted, cleanedCommand) = VoiceCommandController.applyWakePhraseGuard(
            rawCommand = rawCommand,
            guardEnabled = guardEnabled,
            manualTrigger = manualTrigger
        )
        if (!accepted) {
            AssistantRuntimeHub.setOverlayStatus("Wake guard active • say \"Hey Assistant\" + command")
            if (configRepo.currentConfig.continuousVoiceMode) {
                continuousCycleListener?.invoke()
            }
            return
        }
        val command = cleanedCommand.trim()
        if (command.isBlank()) return

        activeJob?.cancel()
        AssistantRuntimeHub.resetAbort()
        cachedRunScreenshotBase64 = null

        val lowerCmd = command.lowercase(Locale.getDefault())
        val isGreeting = lowerCmd == "hi" || lowerCmd == "hello" || lowerCmd == "namaste" ||
            lowerCmd.startsWith("hi ") || lowerCmd.startsWith("hello ") || lowerCmd.startsWith("hey ")

        activeJob = scope.launch {
            AssistantRuntimeHub.setExecutingSteps(true)
            AssistantRuntimeHub.setAvatarExpression(
                if (isGreeting) AvatarExpression.GREETING_WAVE else AvatarExpression.THINKING_WORKING
            )
            AssistantRuntimeHub.setOverlayStatus("Inspecting full screen & planning…")
            AssistantRuntimeHub.addLog(LogLevel.INFO, "Command Received", command)

            // Capture fresh full-window screen context before planning
            val screenSnapshot = AssistantAccessibilityService.instance?.refreshScreenSnapshot()
                ?: AssistantRuntimeHub.screenSnapshot.value

            val config = configRepo.currentConfig
            val memoryContext = memoryRepo.buildMemoryPromptContext()
            val steps = planner.plan(
                command = command,
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                screenContextSummary = screenSnapshot.summaryText,
                memoryContext = memoryContext
            )

            if (steps.isEmpty()) {
                AssistantRuntimeHub.setExecutingSteps(false)
                AssistantRuntimeHub.setAvatarExpression(AvatarExpression.EMPHATIC_ALERT)
                AssistantRuntimeHub.setOverlayStatus("Could not understand command")
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "No Executable Steps",
                    "Try a question or multi-step command (Vision, Camera, Notifications Kundli, Social, Calls, WhatsApp, YouTube, Code, or Ludo)."
                )
                return@launch
            }

            AssistantRuntimeHub.setPlannedSteps(steps)
            var doneCount = 0
            var failedCount = 0
            var skippedCount = 0
            val clicksBeforeRun = AssistantRuntimeHub.serviceStatus.value.verifiedClicksCount
            var criticalFailureStep: PlannedStep? = null

            for (step in steps) {
                if (AssistantRuntimeHub.isAbortRequested()) break

                val prereq = criticalFailureStep
                if (prereq != null && shouldSkipDependentStepOnFailure(prereq.action, step.action)) {
                    skippedCount++
                    val skipReason = "Skipped: prerequisite \"${prereq.label}\" did not complete"
                    AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.SKIPPED, skipReason)
                    AssistantRuntimeHub.addLog(LogLevel.WARNING, "Step ${step.index} Skipped", skipReason)
                    continue
                }

                if (!isGreeting || step.index > 1) {
                    AssistantRuntimeHub.setAvatarExpression(AvatarExpression.THINKING_WORKING)
                }
                AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.RUNNING, "Inspecting live screen…")
                AssistantRuntimeHub.setOverlayStatus("Step ${step.index}/${steps.size}: ${step.label}")

                // Always inspect live screen right before executing the step
                AssistantAccessibilityService.instance?.refreshScreenSnapshot()

                val result = runSingleStep(step)
                if (result.isSuccess) {
                    doneCount++
                    val detail = result.getOrNull().orEmpty().ifBlank { "Completed" }
                    AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.DONE, detail)
                    AssistantRuntimeHub.addLog(LogLevel.SUCCESS, "Step ${step.index}: ${step.label}", detail)
                } else {
                    failedCount++
                    val reason = result.exceptionOrNull()?.message ?: "Step failed"
                    AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.FAILED, reason)
                    AssistantRuntimeHub.addLog(LogLevel.ERROR, "Step ${step.index} Failed", reason)
                    AssistantRuntimeHub.setAvatarExpression(AvatarExpression.EMPHATIC_ALERT)
                    if (criticalFailureStep == null && isCriticalPrerequisiteAction(step.action)) {
                        criticalFailureStep = step
                    }
                }

                delay(320L)
            }

            cachedRunScreenshotBase64 = null
            AssistantRuntimeHub.setExecutingSteps(false)

            if (AssistantRuntimeHub.isAbortRequested()) {
                AssistantRuntimeHub.setAvatarExpression(AvatarExpression.IDLE)
                AssistantRuntimeHub.setOverlayStatus("Execution stopped")
            } else {
                memoryRepo.recordTaskMemory(command)
                val clicksUsed = (AssistantRuntimeHub.serviceStatus.value.verifiedClicksCount - clicksBeforeRun)
                    .coerceAtLeast(0)
                if (failedCount == 0 && !AssistantRuntimeHub.serviceStatus.value.isSpeakingTts) {
                    AssistantRuntimeHub.setAvatarExpression(
                        if (isGreeting) AvatarExpression.GREETING_WAVE else AvatarExpression.HAPPY_SUCCESS
                    )
                }
                val summaryStatus = when {
                    failedCount > 0 ->
                        "Done $doneCount/${steps.size} • $failedCount failed, $skippedCount skipped"
                    steps.size == 1 && steps.first().action == StepActionType.ANSWER_CONVERSATION ->
                        "Replied • Ready"
                    else ->
                        "Completed $doneCount/${steps.size} steps • $clicksUsed verified clicks"
                }
                AssistantRuntimeHub.setOverlayStatus(summaryStatus)
                AssistantRuntimeHub.addLog(
                    if (failedCount == 0) LogLevel.SUCCESS else LogLevel.WARNING,
                    "Task Summary",
                    summaryStatus
                )
                if (configRepo.currentConfig.continuousVoiceMode) {
                    continuousCycleListener?.invoke()
                }
            }
        }
    }

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        cachedRunScreenshotBase64 = null
        speaker.stop()
        AssistantRuntimeHub.setAvatarExpression(AvatarExpression.IDLE)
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
            StepActionType.SEARCH_CONTACTS,
            StepActionType.SEARCH_FILES,
            StepActionType.INSPECT_NOTIFICATIONS,
            StepActionType.SAVE_MEMORY,
            StepActionType.RECALL_MEMORY,
            StepActionType.CREATE_CODE_FILE,
            StepActionType.CHECK_UTILITY_INFO,
            StepActionType.CAPTURE_SCREEN_VISION,
            StepActionType.TOGGLE_DEVICE_SETTING,
            StepActionType.CAMERA_RECOGNIZE_USER,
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
                Result.success("Inspected ${snap.appDisplayName.ifBlank { "screen" }} (${snap.windowCount} window(s), ${snap.elements.size} UI nodes)")
            }

            StepActionType.CAPTURE_SCREEN_VISION -> {
                val snap = accessibility?.refreshScreenSnapshot() ?: AssistantRuntimeHub.screenSnapshot.value
                val base64 = ScreenVisionManager.captureScreenJpegBase64(appContext)
                cachedRunScreenshotBase64 = base64
                if (base64 != null) {
                    Result.success("Captured visual screenshot (${snap.windowCount} window(s), ${snap.elements.size} UI nodes)")
                } else {
                    Result.success("Captured UI hierarchy (${snap.elements.size} UI nodes); visual frame unavailable without Screen Vision/API 30+")
                }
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
                val appendMode = step.payload.startsWith("APPEND", ignoreCase = true)
                val hintFilter = step.payload.removePrefix("APPEND").removePrefix("|").trim()
                val typed = retryWithLog(step, attempts = 3, delayMs = 600L) {
                    svc.typeIntoFocusedOrMatchingField(
                        textToType = step.target,
                        hintFilter = hintFilter,
                        append = appendMode,
                        submitAfter = false
                    )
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
                        systemInstruction = config.customSystemPrompt,
                        memoryContext = memoryRepo.buildMemoryPromptContext()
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

            StepActionType.AI_TO_AI_CHAT -> handleAiToAiChat(step, accessibility!!)

            StepActionType.WEB_SEARCH -> handleWebSearch(step.target, accessibility)

            StepActionType.OPEN_SETTINGS -> handleOpenSettings(step.target)

            StepActionType.TOGGLE_DEVICE_SETTING -> handleToggleDeviceSetting(step.target, step.payload, accessibility)

            StepActionType.SEARCH_CONTACTS -> handleSearchContacts(step.target, accessibility)

            StepActionType.SEARCH_FILES -> handleSearchFiles(step.target, step.payload, accessibility)

            StepActionType.INSPECT_NOTIFICATIONS -> handleInspectNotifications(step.target, step.payload)

            StepActionType.SAVE_MEMORY -> handleSaveMemory(step.target, step.payload)

            StepActionType.RECALL_MEMORY -> handleRecallMemory(step.target)

            StepActionType.CREATE_CODE_FILE -> handleCreateCodeFile(step.target, step.payload)

            StepActionType.CODE_APP_AUTOMATE -> handleCodeAppAutomate(step, accessibility!!)

            StepActionType.CHECK_UTILITY_INFO -> handleUtilityInfo(step.target, step.payload, accessibility)

            StepActionType.GAME_INTERACT -> handleGameInteraction(step, accessibility!!)

            StepActionType.PLAY_LUDO_TURN -> handlePlayLudoTurn(step, accessibility!!)

            StepActionType.CAMERA_RECOGNIZE_USER -> handleCameraRecognizeUser(step)

            StepActionType.WHATSAPP_BROADCAST -> handleWhatsAppBroadcast(step, accessibility!!)

            StepActionType.HANDLE_CALL -> handleCallAction(step, accessibility!!)

            StepActionType.SOCIAL_MEDIA_ACTION -> handleSocialMediaAction(step, accessibility!!)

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

    private suspend fun handleSaveMemory(factText: String, rawCommand: String): Result<String> {
        val cleanFact = factText.trim()
        val lower = rawCommand.lowercase(Locale.getDefault())
        val current = memoryRepo.currentMemory

        val nameMatch = Regex("""(?i)(?:my name is|mera naam)\s+([a-zA-Z0-9 ._-]{2,40})""").find(rawCommand)
        if (nameMatch != null) {
            val extractedName = nameMatch.groupValues[1].trim()
            val preferred = if (extractedName.endsWith("sir", ignoreCase = true)) extractedName else "$extractedName sir"
            memoryRepo.updateProfile(
                userName = extractedName,
                preferredAddress = preferred,
                locationContext = current.locationContext,
                bioNotes = current.bioNotes
            )
            val reply = "Got it, $preferred! I updated your profile name and will remember it."
            deliverConversationalOutput(rawCommand, reply, "Memory Saved")
            return Result.success("Updated user name to $extractedName")
        }

        val updated = memoryRepo.rememberFact(cleanFact)
        val reply = "Remembered for you, ${updated.preferredAddress}: \"$cleanFact\"."
        deliverConversationalOutput(rawCommand, reply, "Memory Saved")
        return Result.success("Saved memory (${updated.customFacts.size} facts)")
    }

    private suspend fun handleRecallMemory(query: String): Result<String> {
        val m = memoryRepo.currentMemory
        val summary = buildString {
            append("You are ${m.userName} (addressed as ${m.preferredAddress}).")
            if (m.locationContext.isNotBlank()) append(" Location: ${m.locationContext}.")
            if (m.bioNotes.isNotBlank()) append(" Bio: ${m.bioNotes}.")
            if (m.customFacts.isNotEmpty()) {
                append("\nSaved facts: ${m.customFacts.take(8).joinToString("; ")}.")
            }
            if (m.recentTaskMemories.isNotEmpty()) {
                append("\nRecent tasks: ${m.recentTaskMemories.take(4).joinToString("; ")}.")
            }
        }
        deliverConversationalOutput(query, summary, "User Memory")
        return Result.success("Recalled profile for ${m.preferredAddress}")
    }

    private suspend fun handleSearchContacts(
        query: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val hasPerm = ServiceStatusHelper.isContactsPermissionGranted(appContext)
        if (hasPerm) {
            val matches = PhoneSearchHelper.searchContacts(appContext, query, maxResults = 6)
            if (matches.isNotEmpty()) {
                val text = matches.joinToString("\n") { "• ${it.displayName}: ${it.phoneNumber}" }
                deliverConversationalOutput(
                    "Search contacts: $query",
                    "Found ${matches.size} contact(s):\n$text",
                    "Contacts"
                )
                return Result.success("Found ${matches.size} contact(s) for \"$query\"")
            }
        }

        // Fall back to opening the Contacts app and searching via UI tree
        val openResult = openAppByNameAndWaitReady("Contacts", accessibility)
        if (openResult.isSuccess && accessibility != null && query.isNotBlank()) {
            delay(500L)
            accessibility.performSearchInActiveApp(query)
            delay(700L)
            val snap = accessibility.refreshScreenSnapshot()
            val snippet = snap.fullVisibleText.lines().take(6).joinToString(" • ")
            deliverConversationalOutput(
                "Contacts search: $query",
                if (hasPerm) "No local contact match for \"$query\"; searched inside Contacts app.\n$snippet"
                else "Contacts permission not granted; opened Contacts app search for \"$query\".\n$snippet",
                "Contacts UI"
            )
            return Result.success("Searched Contacts app for \"$query\"")
        }

        val msg = if (hasPerm) {
            "No contacts matched \"$query\"."
        } else {
            "Grant Contacts permission in Assistant 89 Setup to query phone numbers directly."
        }
        deliverConversationalOutput("Search contacts: $query", msg, "Contacts")
        return if (hasPerm) Result.success(msg) else Result.failure(IllegalStateException(msg))
    }

    private suspend fun handleSearchFiles(
        query: String,
        mode: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val localMatches = PhoneSearchHelper.searchScopedFilesAndDownloads(appContext, query, maxResults = 12)
        val localSummary = if (localMatches.isNotEmpty()) {
            localMatches.joinToString("\n") { m ->
                val tag = if (m.isDirectory) "[Folder]" else "${m.sizeBytes}B"
                "• ${m.name} ($tag) — ${m.pathOrUri}"
            }
        } else {
            ""
        }

        // Also open Files / File Manager if requested or if local search had no hits
        val openFilesRes = openAppByNameAndWaitReady("Files", accessibility)
        if (openFilesRes.isSuccess && accessibility != null) {
            delay(550L)
            if (query.isNotBlank()) {
                accessibility.performSearchInActiveApp(query)
                delay(900L)
                if (mode.equals("OPEN", ignoreCase = true)) {
                    accessibility.tapChannelOrTextResult(query)
                    delay(650L)
                }
            }
            val snap = accessibility.refreshScreenSnapshot()
            val screenText = snap.fullVisibleText.take(1600)
            val config = configRepo.currentConfig
            val reply = if (mode.equals("SUMMARIZE", ignoreCase = true) && config.isReadyForGemini && screenText.isNotBlank()) {
                geminiClient.generateConversationalReply(
                    apiKey = config.geminiApiKey,
                    candidateModels = config.orderedCandidateModels(),
                    userQuery = "Summarize the files/folders visible here for query \"$query\" alongside local matches:\n$localSummary",
                    screenSummary = snap.summaryText,
                    memoryContext = memoryRepo.buildMemoryPromptContext(),
                    history = emptyList()
                ).getOrNull()?.text
            } else {
                null
            } ?: buildString {
                if (localSummary.isNotBlank()) {
                    append("Workspace & Downloads matches:\n").append(localSummary).append("\n\n")
                }
                if (screenText.isNotBlank()) {
                    append("Files screen items:\n").append(screenText.lines().take(8).joinToString("\n"))
                } else if (localSummary.isBlank()) {
                    append("Opened Files app; no exact matches found for \"$query\".")
                }
            }
            deliverConversationalOutput("File search: $query", reply, "Files")
            return Result.success("Searched files (${localMatches.size} local match(es) + Files app)")
        }

        val reply = if (localSummary.isNotBlank()) {
            "Found in Assistant 89 / Downloads:\n$localSummary"
        } else {
            "No files matched \"$query\" in scoped workspace or Downloads."
        }
        deliverConversationalOutput("File search: $query", reply, "Files")
        return Result.success("File search completed (${localMatches.size} match(es))")
    }

    private suspend fun handleInspectNotifications(filter: String, rawQuery: String): Result<String> {
        val listenerActive = ServiceStatusHelper.isNotificationListenerEnabled(appContext)
        val all = AssistantRuntimeHub.capturedNotifications.value
        val normalizedFilter = filter.uppercase(Locale.US)
        val filtered = if (normalizedFilter == "ALL" || normalizedFilter.isBlank()) {
            all
        } else {
            all.filter {
                it.category.contains(normalizedFilter, ignoreCase = true) ||
                    it.appName.contains(normalizedFilter, ignoreCase = true) ||
                    it.packageName.contains(normalizedFilter, ignoreCase = true)
            }
        }

        if (filtered.isEmpty()) {
            val msg = if (!listenerActive) {
                "Notification Access is inactive. Enable it in Setup so Assistant 89 can capture Calls, SMS, WhatsApp, Instagram, and YouTube notifications."
            } else {
                "No captured notifications match \"$normalizedFilter\" yet. New incoming notifications will appear in your Notification Kundli automatically."
            }
            deliverConversationalOutput(rawQuery, msg, "Kundli")
            return if (listenerActive) Result.success(msg) else Result.failure(IllegalStateException(msg))
        }

        val lines = filtered.take(15).joinToString("\n") { n ->
            "[${n.timestamp}] ${n.appName} (${n.category}) • ${n.sender.ifBlank { n.title }}: ${n.message.take(110)}"
        }

        val config = configRepo.currentConfig
        val output = if (config.isReadyForGemini) {
            geminiClient.generateConversationalReply(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                userQuery = "Give a clean, crisp Notification Kundli summary for: \"$rawQuery\".\nCaptured Notifications:\n$lines",
                screenSummary = "",
                memoryContext = memoryRepo.buildMemoryPromptContext(),
                history = emptyList()
            ).getOrNull()?.text ?: "Notification Kundli (${filtered.size} items):\n$lines"
        } else {
            "Notification Kundli (${filtered.size} items):\n$lines"
        }

        deliverConversationalOutput(rawQuery, output, "Notification Kundli")
        return Result.success("Inspected ${filtered.size} notification(s)")
    }

    private suspend fun handleToggleDeviceSetting(
        setting: String,
        desired: String,
        accessibility: AssistantAccessibilityService?
    ): Result<String> {
        val norm = setting.uppercase(Locale.US)
        if (norm == "TORCH") {
            val desiredBool = when (desired.uppercase(Locale.US)) {
                "ON" -> true
                "OFF" -> false
                else -> null
            }
            return PhoneSearchHelper.toggleTorch(appContext, desiredBool).fold(
                onSuccess = { on ->
                    val msg = "Flashlight turned ${if (on) "ON" else "OFF"}."
                    deliverConversationalOutput("Flashlight $desired", msg, "Device Toggle")
                    Result.success(msg)
                },
                onFailure = { err -> Result.failure(err) }
            )
        }

        val quickKeywords = when (norm) {
            "WIFI" -> listOf("internet", "wi-fi", "wifi")
            "BLUETOOTH" -> listOf("bluetooth")
            "HOTSPOT" -> listOf("hotspot", "mobile hotspot")
            "AIRPLANE" -> listOf("airplane", "flight")
            else -> listOf(norm.lowercase())
        }

        if (accessibility != null && accessibility.toggleQuickSettingTile(quickKeywords)) {
            val msg = "Toggled $norm via Quick Settings."
            deliverConversationalOutput("$norm toggle", msg, "Quick Settings")
            return Result.success(msg)
        }

        // Settings Panel / Settings switch fallback
        val settingsIntent = when (norm) {
            "WIFI" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_WIFI)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }
            "BLUETOOTH" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "AIRPLANE" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            "HOTSPOT" -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        runCatching { appContext.startActivity(settingsIntent) }.onFailure { return Result.failure(it) }
        delay(900L)

        if (accessibility != null && accessibility.tapSettingsToggleSwitch(quickKeywords)) {
            val msg = "Updated $norm toggle in Android Settings."
            deliverConversationalOutput("$norm toggle", msg, "Settings")
            return Result.success(msg)
        }
        return Result.success("Opened $norm panel/settings so you can confirm.")
    }

    private suspend fun handleAiToAiChat(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        val target = step.target.uppercase(Locale.US)
        val rawPrompt = step.payload.trim()
        val config = configRepo.currentConfig

        if (target == "META_AI") {
            accessibility.waitForPackageReady(Constants.WHATSAPP_PACKAGES, 5_500L)
            if (!accessibility.openWhatsAppContactChat("Meta AI")) {
                return Result.failure(IllegalStateException("Could not open Meta AI chat inside WhatsApp."))
            }
        } else {
            accessibility.waitForPackageReady(
                setOf(Constants.PACKAGE_GEMINI_APP, Constants.PACKAGE_GOOGLE_APP),
                5_500L
            )
        }

        var messageToSend = if (config.isReadyForGemini) {
            geminiClient.generateConversationalReply(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                userQuery = "Write a short 1-sentence opening message to chat with $target based on user request: \"$rawPrompt\"",
                screenSummary = "",
                memoryContext = memoryRepo.buildMemoryPromptContext(),
                history = emptyList()
            ).getOrNull()?.text ?: "Hi! Let's brainstorm something interesting today."
        } else {
            "Hi! Tell me one interesting tech fact."
        }

        val sentHistory = linkedSetOf<String>()
        val transcript = mutableListOf<String>()
        var lastPartnerReply = ""
        val turns = 2
        for (turn in 1..turns) {
            if (AssistantRuntimeHub.isAbortRequested()) break
            AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.RUNNING, "AI-to-AI turn $turn/$turns…")

            val sent = accessibility.sendMessageInActiveAiOrWhatsAppChat(messageToSend)
            if (!sent) {
                return if (transcript.isNotEmpty()) {
                    Result.success("Completed ${transcript.size} AI turn(s)")
                } else {
                    Result.failure(IllegalStateException("Could not send message in $target chat."))
                }
            }
            sentHistory.add(messageToSend)
            transcript.add("89: $messageToSend")

            // Poll screen using bounds-aware reader until partner finishes streaming a NEW incoming reply
            val latestReply = accessibility.readIncomingPartnerReplyOnScreen(
                ignoreSentTexts = sentHistory,
                previousPartnerReply = lastPartnerReply
            )

            if (latestReply.isNotBlank()) {
                lastPartnerReply = latestReply
                transcript.add("$target: $latestReply")
            }

            if (turn < turns && config.isReadyForGemini && latestReply.isNotBlank()) {
                messageToSend = geminiClient.generateConversationalReply(
                    apiKey = config.geminiApiKey,
                    candidateModels = config.orderedCandidateModels(),
                    userQuery = "Partner $target replied: \"$latestReply\". Reply naturally in 1 short sentence to keep the conversation flowing.",
                    screenSummary = "",
                    memoryContext = memoryRepo.buildMemoryPromptContext(),
                    history = emptyList()
                ).getOrNull()?.text ?: "That's cool! Tell me a little more."
            }
        }

        val summary = transcript.joinToString("\n")
        deliverConversationalOutput("AI-to-AI Chat ($target)", summary, target)
        return Result.success("AI-to-AI chat finished (${transcript.size} messages)")
    }

    private suspend fun handleCameraRecognizeUser(step: PlannedStep): Result<String> {
        val preferFront = !step.target.equals("BACK", ignoreCase = true)
        val captureResult = CameraFaceRecognizer.captureSingleFrame(appContext, preferFront = preferFront)
        val analysis = captureResult.getOrElse { err ->
            val msg = err.message ?: "Camera capture failed."
            deliverConversationalOutput(step.payload.ifBlank { "Camera recognition" }, msg, "Camera")
            return Result.failure(err)
        }

        val config = configRepo.currentConfig
        val memory = memoryRepo.buildMemoryPromptContext()
        val reply = if (config.isReadyForGemini) {
            geminiClient.recognizeUserFromCameraFrame(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                frameBase64 = analysis.bitmapBase64,
                detectedFaceCount = analysis.faceCount,
                memoryContext = memory
            ).getOrNull()?.text
        } else {
            null
        } ?: if (analysis.faceCount > 0) {
            AssistantRuntimeHub.setAvatarExpression(AvatarExpression.GREETING_WAVE)
            "Hi ${memoryRepo.currentMemory.preferredAddress}! I see ${analysis.faceCount} face(s) in front of the camera."
        } else {
            "Camera snapshot captured, but no clear face was detected."
        }

        deliverConversationalOutput(
            step.payload.ifBlank { "Who is on camera?" },
            reply,
            "Camera (${analysis.faceCount} face)"
        )
        return Result.success("Camera check complete (${analysis.faceCount} face(s) detected)")
    }

    private suspend fun handleWhatsAppBroadcast(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        accessibility.waitForPackageReady(Constants.WHATSAPP_PACKAGES, 5_500L)
        val contacts = step.target
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val messageText = step.payload.ifBlank { "Hi!" }
        val sentContacts = accessibility.sendWhatsAppBroadcastToVisibleOrListedChats(contacts, messageText)

        return if (sentContacts.isNotEmpty()) {
            val summary = "Sent \"$messageText\" to ${sentContacts.size} chat(s): ${sentContacts.joinToString(", ")}"
            deliverConversationalOutput(step.label, summary, "WhatsApp Broadcast")
            Result.success(summary)
        } else {
            Result.failure(
                IllegalStateException("Could not verify sending WhatsApp message to any requested chat.")
            )
        }
    }

    private suspend fun handleCallAction(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        val act = step.target.uppercase().ifBlank { "END" }
        val ok = retryWithLog(step, attempts = 2, delayMs = 450L) {
            accessibility.handleActiveCallUiAction(act)
        }
        return if (ok) {
            Result.success("Call action $act executed")
        } else {
            Result.failure(IllegalStateException("No active call UI or call notification action matched \"$act\"."))
        }
    }

    private suspend fun handleSocialMediaAction(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        val platform = step.target.uppercase().ifBlank { "FACEBOOK" }
        val pkgs = if (platform == "FACEBOOK") {
            setOf(Constants.PACKAGE_FACEBOOK, Constants.PACKAGE_MESSENGER)
        } else {
            setOf(Constants.PACKAGE_INSTAGRAM)
        }
        accessibility.waitForPackageReady(pkgs, 6_000L)

        val parts = step.payload.split("|", limit = 2)
        val mode = parts.firstOrNull().orEmpty().uppercase().ifBlank { "POST" }
        val arg = parts.getOrNull(1).orEmpty().trim()
        val config = configRepo.currentConfig

        if (mode == "CHECK_FOLLOWERS") {
            val visibleText = accessibility.openSocialProfileAndReadInsights(platform)
            val screenshot = ScreenVisionManager.captureScreenJpegBase64(appContext)
            val report = if (config.isReadyForGemini) {
                geminiClient.analyzeFollowerInsights(
                    apiKey = config.geminiApiKey,
                    candidateModels = config.orderedCandidateModels(),
                    platform = platform,
                    screenSummary = visibleText,
                    screenshotBase64 = screenshot
                ).getOrNull()?.text
            } else {
                null
            } ?: visibleText.lines().take(8).joinToString(" • ").ifBlank {
                "Opened $platform profile; metrics unavailable offline."
            }

            deliverConversationalOutput("Check $platform followers & insights", report, platform)
            return if (visibleText.isNotBlank() || screenshot != null) {
                Result.success("Inspected $platform follower metrics")
            } else {
                Result.failure(IllegalStateException("Could not read visible $platform profile screen."))
            }
        }

        val finalContent = if (mode == "POST_SHAYARI") {
            if (config.isReadyForGemini) {
                geminiClient.generateSocialPostContent(
                    apiKey = config.geminiApiKey,
                    candidateModels = config.orderedCandidateModels(),
                    platform = platform,
                    topicOrStyle = arg.ifBlank { "Heartfelt Hindi Shayari" },
                    memoryContext = memoryRepo.buildMemoryPromptContext()
                ).getOrNull()?.text ?: "Waqt aur dosti dono khaas hote hain, jab saath sachcha ho toh har lamha aabad hota hai."
            } else {
                "Waqt aur dosti dono khaas hote hain, jab saath sachcha ho toh har lamha aabad hota hai."
            }
        } else {
            arg
        }

        val effectiveMode = if (mode == "POST_SHAYARI") "POST" else mode
        val ok = retryWithLog(step, attempts = 3, delayMs = 800L) {
            accessibility.performSocialMediaAction(platform, effectiveMode, finalContent)
        }
        return if (ok) {
            if (effectiveMode == "POST") {
                deliverConversationalOutput("Post on $platform", "Posted: \"$finalContent\"", platform)
            }
            Result.success("$platform $effectiveMode completed")
        } else {
            Result.failure(
                IllegalStateException("Could not verify $platform $effectiveMode UI controls on screen.")
            )
        }
    }

    private suspend fun handleCodeAppAutomate(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        val devApp = step.target.ifBlank { "Android Code Studio" }
        val instruction = step.payload.ifBlank { "Helper.kt" }
        val pkgs = resolveCandidatePackages(devApp).toSet()
        if (pkgs.isNotEmpty()) {
            accessibility.waitForPackageReady(pkgs, 5_500L)
        }
        val snap = accessibility.refreshScreenSnapshot()
        val fileName = Regex("""([a-zA-Z0-9_-]+\.(?:kt|java|py|yml|yaml|json|js|ts|html|xml))""")
            .find(instruction)?.groupValues?.getOrNull(1) ?: "AssistantCode.kt"

        val lower = instruction.lowercase(Locale.getDefault())
        // Tap folder or create button if visible
        if (lower.contains("folder")) {
            accessibility.tapElementByLabel("New Folder") ||
                accessibility.tapElementByLabel("Create Folder") ||
                accessibility.tapElementByLabel("Add")
            delay(500L)
        } else if (lower.contains("file") || lower.contains("create")) {
            accessibility.tapElementByLabel("New File") ||
                accessibility.tapElementByLabel("Create File") ||
                accessibility.tapElementByLabel("+") ||
                accessibility.tapElementByLabel("New")
            delay(500L)
            accessibility.typeIntoFocusedOrMatchingField(fileName, hintFilter = "name", append = false, submitAfter = true)
            delay(650L)
        }

        val config = configRepo.currentConfig
        val generatedCode = if (config.isReadyForGemini) {
            geminiClient.generateCodeFileContent(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                requestDescription = instruction,
                fileName = fileName
            ).getOrNull()?.text ?: defaultCodeTemplate(fileName, instruction)
        } else {
            defaultCodeTemplate(fileName, instruction)
        }

        val typedInEditor = accessibility.typeIntoFocusedOrMatchingField(
            textToType = generatedCode,
            hintFilter = "",
            append = false,
            submitAfter = false
        )

        // Also save local backup in Assistant89Code
        runCatching {
            val dir = appContext.getExternalFilesDir("Assistant89Code") ?: File(appContext.filesDir, "Assistant89Code")
            if (!dir.exists()) dir.mkdirs()
            val out = File(dir, fileName)
            out.writeText(generatedCode)
            AssistantRuntimeHub.setLastGeneratedFilePath(out.absolutePath)
        }

        return if (typedInEditor) {
            deliverConversationalOutput(instruction, "Typed $fileName into $devApp editor.", "Code Studio")
            Result.success("Automated $fileName inside $devApp")
        } else {
            deliverConversationalOutput(
                instruction,
                "Opened $devApp (${snap.elements.size} UI nodes) and saved backup $fileName in Assistant89Code.",
                "Code Studio"
            )
            Result.success("Opened $devApp workspace & saved backup $fileName")
        }
    }

    private suspend fun handlePlayLudoTurn(
        step: PlannedStep,
        accessibility: AssistantAccessibilityService
    ): Result<String> {
        accessibility.waitForPackageReady(setOf("com.ludo.king"), 5_000L)
        val snap1 = accessibility.refreshScreenSnapshot()
        val shot1 = ScreenVisionManager.captureScreenJpegBase64(appContext)
        val config = configRepo.currentConfig

        // Step A: Roll Dice (UI node -> Gemini Vision -> bottom center fallback)
        var rolled = accessibility.tapElementByLabel("Roll") || accessibility.tapElementByLabel("Dice")
        if (!rolled && shot1 != null && config.isReadyForGemini) {
            val json = geminiClient.locateScreenPointWithVision(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                goal = "Ludo dice button for the active player turn",
                screenshotBase64 = shot1,
                screenSummary = snap1.summaryText
            ).getOrNull()?.text.orEmpty()
            val pt = parseNormalizedPoint(json)
            if (pt != null) {
                rolled = accessibility.dispatchNormalizedTap(pt.first, pt.second)
            }
        }
        if (!rolled) {
            rolled = accessibility.dispatchNormalizedTap(0.50f, 0.82f)
        }

        if (!rolled) {
            return Result.failure(IllegalStateException("Could not tap Ludo dice."))
        }

        delay(1_450L)

        // Step B: Move highlighted token via Gemini Vision if available
        val shot2 = ScreenVisionManager.captureScreenJpegBase64(appContext)
        val snap2 = accessibility.refreshScreenSnapshot()
        var movedToken = false
        if (shot2 != null && config.isReadyForGemini) {
            val json = geminiClient.locateScreenPointWithVision(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                goal = "highlighted or movable Ludo player token piece on the board",
                screenshotBase64 = shot2,
                screenSummary = snap2.summaryText
            ).getOrNull()?.text.orEmpty()
            val pt = parseNormalizedPoint(json)
            if (pt != null) {
                movedToken = accessibility.dispatchNormalizedTap(pt.first, pt.second)
            }
        }

        return Result.success(
            if (movedToken) "Rolled Ludo dice and tapped movable token"
            else "Rolled Ludo dice (tap token manually if turn auto-moved)"
        )
    }

    private fun parseNormalizedPoint(rawJson: String): Pair<Float, Float>? {
        return runCatching {
            val clean = rawJson.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val s = clean.indexOf('{')
            val e = clean.lastIndexOf('}')
            if (s == -1 || e <= s) return null
            val obj = JSONObject(clean.substring(s, e + 1))
            val x = obj.optDouble("xRatio", -1.0).toFloat()
            val y = obj.optDouble("yRatio", -1.0).toFloat()
            if (x in 0.02f..0.98f && y in 0.02f..0.98f) x to y else null
        }.getOrNull()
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
            if (ServiceStatusHelper.isContactsPermissionGranted(appContext) && contact.isNotBlank()) {
                val matched = PhoneSearchHelper.searchContacts(appContext, contact, maxResults = 1).firstOrNull()
                if (matched != null) {
                    val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${matched.phoneNumber}")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(dialIntent)
                    return Result.success("Opened Dialer for ${matched.displayName} (${matched.phoneNumber})")
                }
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

        if (accessibility.tapElementByLabel(actionHint)) {
            return Result.success("Tapped \"$actionHint\" in ${step.target}")
        }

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
        val screenshot = cachedRunScreenshotBase64 ?: run {
            val lower = userPrompt.lowercase(Locale.getDefault())
            if (lower.contains("screen") || lower.contains("see") || lower.contains("look") || snap.elements.size < 4) {
                ScreenVisionManager.captureScreenJpegBase64(appContext)
            } else {
                null
            }
        }
        val history = AssistantRuntimeHub.getAssistantDialogHistorySnapshot()

        val result = geminiClient.generateConversationalReply(
            apiKey = config.geminiApiKey,
            candidateModels = config.orderedCandidateModels(),
            userQuery = userPrompt,
            screenSummary = snap.summaryText,
            memoryContext = memoryRepo.buildMemoryPromptContext(),
            history = history,
            screenshotBase64 = screenshot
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
            AssistantRuntimeHub.setAvatarExpression(AvatarExpression.SPEAKING)
            speaker.speak(reply) {
                AssistantRuntimeHub.setAvatarExpression(AvatarExpression.IDLE)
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
                AssistantAccessibilityService.instance?.dismissBlockingPopupIfVisible()
                AssistantAccessibilityService.instance?.refreshScreenSnapshot()
                AssistantRuntimeHub.updateStepStatus(
                    step.id,
                    StepStatus.RUNNING,
                    "Retry ${attempt + 1}/$attempts • verifying live UI…"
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

        private val CRITICAL_PREREQUISITES = setOf(
            StepActionType.OPEN_APP,
            StepActionType.SEARCH_IN_APP,
            StepActionType.OPEN_CHANNEL_OR_RESULT,
            StepActionType.SELECT_VIDEO
        )

        private val IN_APP_DEPENDENT_ACTIONS = setOf(
            StepActionType.WAIT_FOR_APP,
            StepActionType.SEARCH_IN_APP,
            StepActionType.OPEN_CHANNEL_OR_RESULT,
            StepActionType.TAP_SUBSCRIBE,
            StepActionType.SELECT_VIDEO,
            StepActionType.TAP_LIKE,
            StepActionType.POST_COMMENT,
            StepActionType.TAP_ELEMENT,
            StepActionType.TYPE_TEXT,
            StepActionType.SCROLL_SCREEN,
            StepActionType.SEND_WHATSAPP_MESSAGE,
            StepActionType.WHATSAPP_BROADCAST,
            StepActionType.SEND_WHATSAPP_MEDIA,
            StepActionType.AI_TO_AI_CHAT,
            StepActionType.SOCIAL_MEDIA_ACTION,
            StepActionType.CODE_APP_AUTOMATE,
            StepActionType.GAME_INTERACT,
            StepActionType.PLAY_LUDO_TURN
        )

        fun isCriticalPrerequisiteAction(action: StepActionType): Boolean {
            return action in CRITICAL_PREREQUISITES
        }

        fun shouldSkipDependentStepOnFailure(
            failedAction: StepActionType,
            nextAction: StepActionType
        ): Boolean {
            if (failedAction !in CRITICAL_PREREQUISITES) return false
            if (failedAction == StepActionType.SELECT_VIDEO) {
                return nextAction == StepActionType.TAP_LIKE || nextAction == StepActionType.POST_COMMENT
            }
            return nextAction in IN_APP_DEPENDENT_ACTIONS
        }

        fun getInstance(context: Context): MultiStepExecutor {
            return instance ?: synchronized(this) {
                instance ?: MultiStepExecutor(context.applicationContext).also { instance = it }
            }
        }
    }
}
