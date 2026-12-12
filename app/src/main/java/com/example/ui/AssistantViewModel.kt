package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.config.Constants
import com.example.data.ActivityLogEntry
import com.example.data.AssistantConfig
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.SecureConfigRepository
import com.example.data.ServiceRuntimeStatus
import com.example.network.RenderApiClient
import com.example.service.ServiceStatusHelper
import com.example.voice.VoiceAction
import com.example.voice.VoiceCommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ServerHealthState {
    data object Idle : ServerHealthState
    data object Checking : ServerHealthState
    data class Online(val detail: String) : ServerHealthState
    data class Error(val message: String) : ServerHealthState
}

data class ConfigDraftState(
    val apiKeyInput: String = "",
    val renderUrlInput: String = "",
    val selectedModel: String = Constants.DEFAULT_MODEL,
    val systemPromptInput: String = Constants.DEFAULT_SYSTEM_PROMPT,
    val showApiKey: Boolean = false
)

data class DashboardUiState(
    val savedConfig: AssistantConfig = AssistantConfig(),
    val draft: ConfigDraftState = ConfigDraftState(),
    val serviceStatus: ServiceRuntimeStatus = ServiceRuntimeStatus(),
    val logs: List<ActivityLogEntry> = emptyList(),
    val isListeningVoice: Boolean = false,
    val serverHealthState: ServerHealthState = ServerHealthState.Idle,
    val feedbackMessage: String? = null
)

class AssistantViewModel(application: Application) : AndroidViewModel(application) {

    private val configRepository = SecureConfigRepository.getInstance(application)
    private val renderApiClient = RenderApiClient()

    private val initialConfig = configRepository.currentConfig
    private val _draft = MutableStateFlow(
        ConfigDraftState(
            apiKeyInput = initialConfig.geminiApiKey,
            renderUrlInput = initialConfig.renderServerUrl,
            selectedModel = initialConfig.selectedModel,
            systemPromptInput = initialConfig.customSystemPrompt
        )
    )
    private val _isListeningVoice = MutableStateFlow(false)
    private val _serverHealthState = MutableStateFlow<ServerHealthState>(ServerHealthState.Idle)
    private val _feedbackMessage = MutableStateFlow<String?>(null)

    private val auxFlow = combine(
        _isListeningVoice,
        _serverHealthState,
        _feedbackMessage
    ) { listening, health, feedback ->
        Triple(listening, health, feedback)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        configRepository.configFlow,
        _draft,
        AssistantRuntimeHub.serviceStatus,
        AssistantRuntimeHub.logs,
        auxFlow
    ) { saved, draft, status, logs, aux ->
        DashboardUiState(
            savedConfig = saved,
            draft = draft,
            serviceStatus = status,
            logs = logs,
            isListeningVoice = aux.first,
            serverHealthState = aux.second,
            feedbackMessage = aux.third
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(
            savedConfig = initialConfig,
            draft = _draft.value
        )
    )

    init {
        refreshSystemServiceStates()
        if (AssistantRuntimeHub.logs.value.isEmpty()) {
            AssistantRuntimeHub.addLog(
                LogLevel.INFO,
                "Assistant 89 Initialized",
                "Enter your Gemini API Key & Render URL, enable Accessibility & Notification access, then tap Start."
            )
        }
    }

    fun refreshSystemServiceStates() {
        val ctx = getApplication<Application>()
        val notifActive = ServiceStatusHelper.isNotificationListenerEnabled(ctx)
        val accessActive = ServiceStatusHelper.isAccessibilityServiceEnabled(ctx)
        AssistantRuntimeHub.updateNotificationListenerStatus(notifActive)
        AssistantRuntimeHub.updateAccessibilityStatus(accessActive)
    }

    fun onApiKeyChanged(value: String) {
        _draft.value = _draft.value.copy(apiKeyInput = value)
    }

    fun onRenderUrlChanged(value: String) {
        _draft.value = _draft.value.copy(renderUrlInput = value)
        _serverHealthState.value = ServerHealthState.Idle
    }

    fun onModelSelected(model: String) {
        if (model in Constants.AVAILABLE_MODELS) {
            _draft.value = _draft.value.copy(selectedModel = model)
        }
    }

    fun onSystemPromptChanged(value: String) {
        _draft.value = _draft.value.copy(systemPromptInput = value)
    }

    fun toggleApiKeyVisibility() {
        _draft.value = _draft.value.copy(showApiKey = !_draft.value.showApiKey)
    }

    fun saveConfiguration() {
        val draft = _draft.value
        val cleanedUrl = AssistantConfig.normalizeUrl(draft.renderUrlInput)
        if (draft.apiKeyInput.isBlank()) {
            _feedbackMessage.value = "Please enter your Google Gemini API Key before saving."
            return
        }
        if (!AssistantConfig.isValidServerUrl(cleanedUrl)) {
            _feedbackMessage.value = "Please enter a valid Render HTTPS URL (e.g. https://your-app.onrender.com)."
            return
        }

        val updated = configRepository.saveUserConfiguration(
            apiKey = draft.apiKeyInput,
            renderUrl = cleanedUrl,
            model = draft.selectedModel,
            systemPrompt = draft.systemPromptInput
        )
        _draft.value = _draft.value.copy(
            apiKeyInput = updated.geminiApiKey,
            renderUrlInput = updated.renderServerUrl,
            selectedModel = updated.selectedModel,
            systemPromptInput = updated.customSystemPrompt
        )
        AssistantRuntimeHub.addLog(
            LogLevel.SUCCESS,
            "Configuration Saved",
            "Model ${updated.selectedModel} • Render URL linked securely."
        )
        _feedbackMessage.value = "Configuration saved securely."
    }

    fun testRenderServer() {
        val urlToCheck = AssistantConfig.normalizeUrl(
            _draft.value.renderUrlInput.ifBlank { configRepository.currentConfig.renderServerUrl }
        )
        if (!AssistantConfig.isValidServerUrl(urlToCheck)) {
            _serverHealthState.value = ServerHealthState.Error("Enter a valid HTTPS Render URL first.")
            return
        }
        _serverHealthState.value = ServerHealthState.Checking
        viewModelScope.launch {
            renderApiClient.checkHealth(urlToCheck)
                .onSuccess { health ->
                    val label = "${health.service ?: "Render Server"} (${health.status ?: "ok"})"
                    _serverHealthState.value = ServerHealthState.Online(label)
                    AssistantRuntimeHub.addLog(
                        LogLevel.SUCCESS,
                        "Server Health OK",
                        "$urlToCheck is online."
                    )
                }
                .onFailure { err ->
                    val msg = err.message ?: "Unable to reach Render server"
                    _serverHealthState.value = ServerHealthState.Error(msg)
                    AssistantRuntimeHub.addLog(
                        LogLevel.ERROR,
                        "Server Check Failed",
                        msg
                    )
                }
        }
    }

    fun toggleAutoReply() {
        val current = configRepository.currentConfig
        if (current.autoReplyEnabled) {
            stopAutoReply(source = "User tapped Stop")
        } else {
            startAutoReply(source = "User tapped Start")
        }
    }

    fun startAutoReply(source: String = "Manual") {
        // Auto-save valid unsaved draft fields when user presses Start
        val draft = _draft.value
        if (draft.apiKeyInput.isNotBlank() && AssistantConfig.isValidServerUrl(draft.renderUrlInput)) {
            configRepository.saveUserConfiguration(
                apiKey = draft.apiKeyInput,
                renderUrl = draft.renderUrlInput,
                model = draft.selectedModel,
                systemPrompt = draft.systemPromptInput
            )
        }

        val config = configRepository.currentConfig
        if (!config.isReadyForAutoReply) {
            _feedbackMessage.value = "Save your Gemini API Key and Render Server URL first."
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Cannot Start Auto-Reply",
                "Missing Gemini API Key or Render Server URL."
            )
            return
        }

        refreshSystemServiceStates()
        val status = AssistantRuntimeHub.serviceStatus.value
        if (!status.notificationListenerConnected || !status.accessibilityConnected) {
            val missing = buildList {
                if (!status.notificationListenerConnected) add("Notification Access")
                if (!status.accessibilityConnected) add("Accessibility Service")
            }.joinToString(" & ")
            _feedbackMessage.value = "Enable $missing in Android Settings to automate WhatsApp."
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Permissions Needed",
                "Started engine, waiting for $missing."
            )
        } else {
            _feedbackMessage.value = "Auto-Reply active with ${config.selectedModel}."
        }

        configRepository.setAutoReplyEnabled(true)
        AssistantRuntimeHub.addLog(
            LogLevel.SUCCESS,
            "Auto-Reply Started",
            "$source • Active model: ${config.selectedModel}"
        )
    }

    fun stopAutoReply(source: String = "Manual") {
        configRepository.setAutoReplyEnabled(false)
        AssistantRuntimeHub.clearPendingReplies()
        AssistantRuntimeHub.addLog(
            LogLevel.WARNING,
            "Auto-Reply Stopped",
            "$source • Queued replies cleared."
        )
        _feedbackMessage.value = "Auto-Reply stopped immediately."
    }

    fun setVoiceListening(listening: Boolean) {
        _isListeningVoice.value = listening
    }

    fun handleVoiceTranscript(transcript: String) {
        AssistantRuntimeHub.recordVoiceCommand(transcript)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Voice Input",
            "\"$transcript\""
        )
        when (val action = VoiceCommandParser.parse(transcript)) {
            VoiceAction.StartAutoReply -> startAutoReply(source = "Voice command")
            VoiceAction.StopAutoReply -> stopAutoReply(source = "Voice command")
            VoiceAction.ResetChatMemory -> clearConversationMemory()
            is VoiceAction.SetInstruction -> {
                _draft.value = _draft.value.copy(systemPromptInput = action.instruction)
                val current = configRepository.currentConfig
                if (current.isReadyForAutoReply) {
                    configRepository.saveUserConfiguration(
                        apiKey = current.geminiApiKey,
                        renderUrl = current.renderServerUrl,
                        model = current.selectedModel,
                        systemPrompt = action.instruction
                    )
                }
                _feedbackMessage.value = "Updated reply instruction from voice."
            }
        }
    }

    fun handleVoiceError(errorMessage: String) {
        AssistantRuntimeHub.addLog(LogLevel.WARNING, "Voice Input", errorMessage)
        _feedbackMessage.value = errorMessage
    }

    fun clearLogs() {
        AssistantRuntimeHub.clearLogs()
    }

    fun clearConversationMemory() {
        AssistantRuntimeHub.clearConversationHistory()
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Chat Context Cleared",
            "Per-chat conversation history reset."
        )
        _feedbackMessage.value = "Conversation history cleared."
    }

    fun consumeFeedback() {
        _feedbackMessage.value = null
    }
}
