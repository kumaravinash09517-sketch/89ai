package com.example.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PlannedStep
import com.example.data.SecureConfigRepository
import com.example.data.StepActionType
import com.example.data.StepStatus
import com.example.network.GeminiDirectClient
import com.example.service.AssistantAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Hands-free step-by-step executor for Assistant 89.
 * Runs ordered PlannedStep queues using AccessibilityService & App Intents with retries.
 */
class MultiStepExecutor private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiClient = GeminiDirectClient()
    private val planner = CommandPlanner(geminiClient)
    private val configRepo = SecureConfigRepository.getInstance(appContext)

    private var activeJob: Job? = null

    fun executeCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isBlank()) return

        activeJob?.cancel()
        AssistantRuntimeHub.resetAbort()

        activeJob = scope.launch {
            AssistantRuntimeHub.setExecutingSteps(true)
            AssistantRuntimeHub.setOverlayStatus("Planning: ${command.take(48)}…")
            AssistantRuntimeHub.addLog(LogLevel.INFO, "Command Received", command)

            val config = configRepo.currentConfig
            val steps = planner.plan(
                command = command,
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels()
            )

            if (steps.isEmpty()) {
                AssistantRuntimeHub.setExecutingSteps(false)
                AssistantRuntimeHub.setOverlayStatus("Could not understand command")
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "No Executable Steps",
                    "Try commands like: Open YouTube, search AB Blogger, subscribe, play a short video, like and comment ok"
                )
                return@launch
            }

            AssistantRuntimeHub.setPlannedSteps(steps)

            for (step in steps) {
                if (AssistantRuntimeHub.isAbortRequested()) break

                AssistantRuntimeHub.updateStepStatus(step.id, StepStatus.RUNNING, "In progress…")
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

                // Short stabilization pause between UI steps
                delay(550L)
            }

            AssistantRuntimeHub.setExecutingSteps(false)
            if (AssistantRuntimeHub.isAbortRequested()) {
                AssistantRuntimeHub.setOverlayStatus("Execution stopped")
            } else {
                AssistantRuntimeHub.setOverlayStatus("All ${steps.size} steps finished")
            }
        }
    }

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        AssistantRuntimeHub.requestAbort()
        configRepo.setAutoReplyEnabled(false)
        AssistantRuntimeHub.clearPendingReplies()
        AssistantRuntimeHub.addLog(LogLevel.WARNING, "Execution Stopped", "Stopped active tasks and WhatsApp loop.")
    }

    private suspend fun runSingleStep(step: PlannedStep): Result<String> {
        val accessibility = AssistantAccessibilityService.instance
        val needsAccessibility = step.action !in setOf(
            StepActionType.OPEN_APP,
            StepActionType.START_WHATSAPP_CHAT_LOOP,
            StepActionType.STOP_WHATSAPP_CHAT_LOOP,
            StepActionType.WAIT
        )
        if (needsAccessibility && accessibility == null) {
            return Result.failure(
                IllegalStateException("Accessibility Service is inactive. Enable it in Setup.")
            )
        }

        return when (step.action) {
            StepActionType.OPEN_APP -> openAppByNameOrPackage(step.target)

            StepActionType.SEARCH_IN_APP -> {
                val svc = accessibility!!
                // Try UI search bar first; if YouTube is active and UI bar isn't reachable, fallback to YouTube search deep-link
                val uiWorked = retryUntilTrue(attempts = 4, delayMs = 800L) {
                    svc.performSearchInActiveApp(step.target)
                }
                if (uiWorked) {
                    delay(1400L)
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
                            delay(1800L)
                            Result.success("Opened YouTube search for \"${step.target}\"")
                        },
                        onFailure = { Result.failure(it) }
                    )
                } else {
                    Result.failure(IllegalStateException("Could not find search input for \"${step.target}\"."))
                }
            }

            StepActionType.OPEN_CHANNEL_OR_RESULT -> {
                val svc = accessibility!!
                val opened = retryUntilTrue(attempts = 6, delayMs = 900L) {
                    svc.tapChannelOrTextResult(step.target)
                }
                if (opened) {
                    delay(1400L)
                    Result.success("Opened ${step.target}")
                } else {
                    Result.failure(IllegalStateException("Could not locate \"${step.target}\" on screen."))
                }
            }

            StepActionType.TAP_SUBSCRIBE -> {
                val svc = accessibility!!
                val tapped = retryUntilTrue(attempts = 5, delayMs = 850L) {
                    svc.tapSubscribeButton()
                }
                if (tapped) {
                    delay(700L)
                    Result.success("Subscribed (or already subscribed)")
                } else {
                    Result.failure(IllegalStateException("Subscribe button not visible on current screen."))
                }
            }

            StepActionType.SELECT_VIDEO -> {
                val svc = accessibility!!
                val mode = step.target.uppercase().ifBlank { "ANY" }
                val selected = retryUntilTrue(attempts = 6, delayMs = 1000L) {
                    svc.selectYouTubeVideo(mode)
                }
                if (selected) {
                    delay(1800L)
                    Result.success("Playing $mode video")
                } else {
                    Result.failure(IllegalStateException("Could not find a $mode video to play."))
                }
            }

            StepActionType.TAP_LIKE -> {
                val svc = accessibility!!
                val liked = retryUntilTrue(attempts = 5, delayMs = 900L) {
                    svc.tapLikeButton()
                }
                if (liked) {
                    delay(600L)
                    Result.success("Video liked")
                } else {
                    Result.failure(IllegalStateException("Like button not found on player."))
                }
            }

            StepActionType.POST_COMMENT -> {
                val svc = accessibility!!
                val config = configRepo.currentConfig
                val commentText = if (step.target == "__GENERATE_COMEDY__") {
                    if (config.isReadyForGemini) {
                        val gen = geminiClient.generateShortComedyComment(
                            apiKey = config.geminiApiKey,
                            candidateModels = config.orderedCandidateModels(),
                            contextHint = step.payload
                        )
                        gen.getOrNull()?.text ?: "Bhai video dekh ke hassi ruk nahi rahi!"
                    } else {
                        "Itna funny video, dil khush ho gaya!"
                    }
                } else {
                    step.target.ifBlank { "Nice video!" }
                }

                val posted = retryUntilTrue(attempts = 6, delayMs = 1000L) {
                    svc.postYouTubeComment(commentText)
                }
                if (posted) {
                    delay(900L)
                    Result.success("Commented: \"$commentText\"")
                } else {
                    Result.failure(IllegalStateException("Could not open comment box or tap Send."))
                }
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

                val sent = retryUntilTrue(attempts = 6, delayMs = 1000L) {
                    svc.sendWhatsAppMessageToContact(step.target, messageText)
                }
                if (sent) {
                    Result.success("Sent to ${step.target}: \"$messageText\"")
                } else {
                    Result.failure(IllegalStateException("Could not message \"${step.target}\" in WhatsApp."))
                }
            }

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

            StepActionType.WAIT -> {
                val ms = step.target.toLongOrNull()?.coerceIn(200L, 10_000L) ?: 1000L
                delay(ms)
                Result.success("Waited ${ms}ms")
            }
        }
    }

    private suspend fun openAppByNameOrPackage(appNameOrPkg: String): Result<String> {
        val targetLower = appNameOrPkg.trim().lowercase()
        val pm = appContext.packageManager

        val resolvedPackage = when {
            targetLower.contains("youtube") -> Constants.PACKAGE_YOUTUBE
            targetLower.contains("whatsapp business") -> Constants.PACKAGE_WHATSAPP_BUSINESS
            targetLower.contains("whatsapp") -> {
                if (pm.getLaunchIntentForPackage(Constants.PACKAGE_WHATSAPP) != null) {
                    Constants.PACKAGE_WHATSAPP
                } else {
                    Constants.PACKAGE_WHATSAPP_BUSINESS
                }
            }
            appNameOrPkg.contains(".") -> appNameOrPkg.trim()
            else -> findLauncherPackageByLabel(targetLower)
        }

        val launchIntent = resolvedPackage?.let { pm.getLaunchIntentForPackage(it) }
            ?: return Result.failure(IllegalStateException("App \"$appNameOrPkg\" is not installed."))

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        appContext.startActivity(launchIntent)
        delay(1800L)
        return Result.success("Opened $appNameOrPkg ($resolvedPackage)")
    }

    private fun findLauncherPackageByLabel(queryLower: String): String? {
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        return apps.firstOrNull { resolve ->
            val label = resolve.loadLabel(pm).toString().lowercase()
            label == queryLower || label.contains(queryLower)
        }?.activityInfo?.packageName
    }

    private suspend fun retryUntilTrue(
        attempts: Int,
        delayMs: Long,
        block: suspend () -> Boolean
    ): Boolean {
        repeat(attempts) { attempt ->
            if (AssistantRuntimeHub.isAbortRequested()) return false
            if (runCatching { block() }.getOrDefault(false)) return true
            if (attempt < attempts - 1) delay(delayMs)
        }
        return false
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
