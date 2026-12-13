package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.automation.MultiStepExecutor
import com.example.data.ActivityLogEntry
import com.example.data.AssistantConfig
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.PlannedStep
import com.example.data.SecureConfigRepository
import com.example.data.ServiceRuntimeStatus
import com.example.network.GeminiDirectClient
import com.example.service.OverlayService
import com.example.service.ServiceStatusHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ModelDiscoveryState {
    data object Idle : ModelDiscoveryState
    data object Discovering : ModelDiscoveryState
    data class Ready(val models: List<String>, val activeModel: String) : ModelDiscoveryState
    data class Error(val message: String) : ModelDiscoveryState
}

data class FormInputState(
    val apiKeyInput: String = "",
    val showApiKey: Boolean = false,
    val commandInput: String = "",
    val whatsappTargetInput: String = "",
    val whatsappPersonaInput: String = "",
    val partialSpeechText: String = "",
    val isListeningVoice: Boolean = false
)

data class DashboardUiState(
    val savedConfig: AssistantConfig = AssistantConfig(),
    val form: FormInputState = FormInputState(),
    val serviceStatus: ServiceRuntimeStatus = ServiceRuntimeStatus(),
    val stepQueue: List<PlannedStep> = emptyList(),
    val logs: List<ActivityLogEntry> = emptyList(),
    val modelDiscoveryState: ModelDiscoveryState = ModelDiscoveryState.Idle,
    val feedbackMessage: String? = null
)

class AssistantViewModel(application: Application) : AndroidViewModel(application) {

    private val configRepository = SecureConfigRepository.getInstance(application)
    private val geminiClient = GeminiDirectClient()
    private val executor = MultiStepExecutor.getInstance(application)

    private val initialConfig = configRepository.currentConfig
    private val _form = MutableStateFlow(
        FormInputState(
            apiKeyInput = initialConfig.geminiApiKey,
            whatsappTargetInput = initialConfig.whatsappTargetContact,
            whatsappPersonaInput = initialConfig.customSystemPrompt
        )
    )
    private val _modelDiscoveryState = MutableStateFlow<ModelDiscoveryState>(
        if (initialConfig.discoveredModels.isNotEmpty()) {
            ModelDiscoveryState.Ready(initialConfig.discoveredModels, initialConfig.activeModel)
        } else {
            ModelDiscoveryState.Idle
        }
    )
    private val _feedbackMessage = MutableStateFlow<String?>(null)

    private val auxFlow = combine(
        _form,
        _modelDiscoveryState,
        _feedbackMessage
    ) { form, discovery, feedback ->
        Triple(form, discovery, feedback)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        configRepository.configFlow,
        AssistantRuntimeHub.serviceStatus,
        AssistantRuntimeHub.stepQueue,
        AssistantRuntimeHub.logs,
        auxFlow
    ) { saved, status, steps, logs, aux ->
        DashboardUiState(
            savedConfig = saved,
            form = aux.first,
            serviceStatus = status,
            stepQueue = steps,
            logs = logs,
            modelDiscoveryState = aux.second,
            feedbackMessage = aux.third
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(
            savedConfig = initialConfig,
            form = _form.value,
            modelDiscoveryState = _modelDiscoveryState.value
        )
    )

    init {
        refreshPermissionStates()
        if (AssistantRuntimeHub.logs.value.isEmpty()) {
            AssistantRuntimeHub.addLog(
                LogLevel.INFO,
                "Assistant 89 Ready",
                "Save your Gemini API Key, grant Setup permissions, and run voice or text multi-step commands."
            )
        }
    }

    fun refreshPermissionStates() {
        val ctx = getApplication<Application>()
        AssistantRuntimeHub.updatePermissionStates(
            accessibilityConnected = ServiceStatusHelper.isAccessibilityServiceEnabled(ctx),
            notificationListenerConnected = ServiceStatusHelper.isNotificationListenerEnabled(ctx),
            overlayPermissionGranted = ServiceStatusHelper.isOverlayPermissionGranted(ctx),
            microphonePermissionGranted = ServiceStatusHelper.isMicrophonePermissionGranted(ctx),
            notificationPostPermissionGranted = ServiceStatusHelper.isPostNotificationsGranted(ctx)
        )
    }

    fun onApiKeyChanged(value: String) {
        _form.value = _form.value.copy(apiKeyInput = value)
    }

    fun toggleApiKeyVisibility() {
        _form.value = _form.value.copy(showApiKey = !_form.value.showApiKey)
    }

    fun onCommandInputChanged(value: String) {
        _form.value = _form.value.copy(commandInput = value)
    }

    fun onWhatsAppTargetChanged(value: String) {
        _form.value = _form.value.copy(whatsappTargetInput = value)
    }

    fun onWhatsAppPersonaChanged(value: String) {
        _form.value = _form.value.copy(whatsappPersonaInput = value)
    }

    fun saveApiKeyAndDetectModels() {
        val cleanKey = _form.value.apiKeyInput.trim()
        if (cleanKey.isBlank()) {
            _feedbackMessage.value = "Please enter your Google Gemini API Key first."
            return
        }
        configRepository.saveApiKey(cleanKey)
        _form.value = _form.value.copy(apiKeyInput = cleanKey)
        AssistantRuntimeHub.addLog(LogLevel.SUCCESS, "Gemini API Key Saved", "Stored encrypted on-device.")
        detectAvailableModels(cleanKey)
    }

    fun detectAvailableModels(explicitKey: String? = null) {
        val key = (explicitKey ?: _form.value.apiKeyInput.ifBlank { configRepository.currentConfig.geminiApiKey }).trim()
        if (key.isBlank()) {
            _modelDiscoveryState.value = ModelDiscoveryState.Error("Enter and save a Gemini API Key first.")
            return
        }
        _modelDiscoveryState.value = ModelDiscoveryState.Discovering
        viewModelScope.launch {
            geminiClient.discoverAvailableModels(key)
                .onSuccess { models ->
                    val active = models.first()
                    configRepository.saveDiscoveredModels(models, active)
                    _modelDiscoveryState.value = ModelDiscoveryState.Ready(models, active)
                    AssistantRuntimeHub.addLog(
                        LogLevel.SUCCESS,
                        "Models Detected (${models.size})",
                        "Primary: $active • Auto-fallback active."
                    )
                    _feedbackMessage.value = "Key verified! Active model: $active"
                }
                .onFailure { err ->
                    val msg = err.message ?: "Model discovery failed"
                    _modelDiscoveryState.value = ModelDiscoveryState.Error(msg)
                    AssistantRuntimeHub.addLog(LogLevel.ERROR, "Model Detection Failed", msg)
                    _feedbackMessage.value = msg
                }
        }
    }

    fun selectActiveModel(model: String) {
        val updated = configRepository.saveActiveModel(model)
        val currentList = updated.discoveredModels.ifEmpty { updated.orderedCandidateModels() }
        _modelDiscoveryState.value = ModelDiscoveryState.Ready(currentList, updated.activeModel)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Active Model Changed",
            "Selected ${updated.activeModel} (auto-fallback still active)."
        )
    }

    fun executeCommand(customCommand: String? = null) {
        val cmd = (customCommand ?: _form.value.commandInput).trim()
        if (cmd.isBlank()) {
            _feedbackMessage.value = "Speak or type a multi-step command first."
            return
        }
        _form.value = _form.value.copy(commandInput = cmd)
        executor.executeCommand(cmd)
    }

    fun stopAll() {
        executor.stopAll()
        _feedbackMessage.value = "Stopped active tasks and WhatsApp auto-reply."
    }

    fun toggleFloatingOverlay() {
        val ctx = getApplication<Application>()
        if (!ServiceStatusHelper.isOverlayPermissionGranted(ctx)) {
            _feedbackMessage.value = "Grant Overlay permission first; opening Android Settings…"
            ServiceStatusHelper.openOverlaySettings(ctx)
            return
        }
        if (AssistantRuntimeHub.serviceStatus.value.overlayRunning) {
            OverlayService.stop(ctx)
            AssistantRuntimeHub.addLog(LogLevel.INFO, "Overlay Closed", "Floating assistant bubble hidden.")
        } else {
            OverlayService.start(ctx)
        }
    }

    fun toggleWhatsAppLoop() {
        val current = configRepository.currentConfig
        if (current.autoReplyEnabled) {
            configRepository.setAutoReplyEnabled(false)
            AssistantRuntimeHub.clearPendingReplies()
            AssistantRuntimeHub.addLog(LogLevel.WARNING, "WhatsApp Loop Stopped", "Auto-reply turned off.")
            _feedbackMessage.value = "WhatsApp loop stopped."
        } else {
            if (!current.isReadyForGemini) {
                _feedbackMessage.value = "Save your Gemini API Key first."
                return
            }
            configRepository.saveWhatsAppSettings(
                targetContact = _form.value.whatsappTargetInput,
                systemPrompt = _form.value.whatsappPersonaInput
            )
            configRepository.setAutoReplyEnabled(true)
            refreshPermissionStates()
            val targetLabel = _form.value.whatsappTargetInput.trim().ifBlank { "All incoming chats" }
            AssistantRuntimeHub.addLog(
                LogLevel.SUCCESS,
                "WhatsApp Loop Started",
                "Target: $targetLabel • Auto-fallback model: ${current.activeModel}"
            )
            _feedbackMessage.value = "WhatsApp loop active ($targetLabel)."
        }
    }

    fun setVoiceListening(listening: Boolean) {
        _form.value = _form.value.copy(
            isListeningVoice = listening,
            partialSpeechText = if (!listening) "" else _form.value.partialSpeechText
        )
    }

    fun handleVoicePartial(partial: String) {
        _form.value = _form.value.copy(partialSpeechText = partial)
    }

    fun handleVoiceFinal(fullCommand: String) {
        AssistantRuntimeHub.recordVoiceCommand(fullCommand)
        _form.value = _form.value.copy(
            commandInput = fullCommand,
            partialSpeechText = ""
        )
        executor.executeCommand(fullCommand)
    }

    fun handleVoiceError(message: String) {
        _form.value = _form.value.copy(partialSpeechText = "")
        AssistantRuntimeHub.addLog(LogLevel.WARNING, "Voice Input", message)
        _feedbackMessage.value = message
    }

    fun clearLogs() {
        AssistantRuntimeHub.clearLogs()
    }

    fun clearConversationHistory() {
        AssistantRuntimeHub.clearConversationHistory()
        AssistantRuntimeHub.addLog(LogLevel.INFO, "Chat Context Reset", "Cleared WhatsApp conversation memory.")
        _feedbackMessage.value = "WhatsApp chat context cleared."
    }

    fun consumeFeedback() {
        _feedbackMessage.value = null
    }
}
