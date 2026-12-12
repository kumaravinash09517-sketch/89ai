package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.ServiceStatusHelper
import com.example.ui.AssistantViewModel
import com.example.ui.DashboardUiState
import com.example.ui.components.ActivityLogCard
import com.example.ui.components.AutoReplyMasterControls
import com.example.ui.components.ConfigurationCard
import com.example.ui.components.ServicePermissionsCard
import com.example.ui.components.SponticBrandHeader
import com.example.ui.theme.Assistant89Theme
import com.example.voice.VoiceCommandController

class MainActivity : ComponentActivity() {

    private val viewModel: AssistantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Assistant89Theme(darkTheme = true) {
                Assistant89DashboardRoute(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun Assistant89DashboardRoute(viewModel: AssistantViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val voiceController = remember(context) {
        VoiceCommandController(
            context = context,
            onListeningChanged = { viewModel.setVoiceListening(it) },
            onResult = { viewModel.handleVoiceTranscript(it) },
            onError = { viewModel.handleVoiceError(it) }
        )
    }

    DisposableEffect(lifecycleOwner, voiceController) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemServiceStates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            voiceController.release()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceController.startListening()
        } else {
            viewModel.handleVoiceError("Microphone permission denied. Allow mic access in settings.")
        }
    }

    LaunchedEffect(uiState.feedbackMessage) {
        val message = uiState.feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeFeedback()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Assistant89DashboardContent(
            uiState = uiState,
            innerPadding = innerPadding,
            onToggleAutoReply = { viewModel.toggleAutoReply() },
            onMicClick = {
                if (uiState.isListeningVoice) {
                    voiceController.stopListening()
                } else {
                    val hasMic = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasMic) {
                        voiceController.startListening()
                    } else {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            },
            onOpenAccessibility = { ServiceStatusHelper.openAccessibilitySettings(context) },
            onOpenNotificationAccess = { ServiceStatusHelper.openNotificationListenerSettings(context) },
            onApiKeyChanged = viewModel::onApiKeyChanged,
            onToggleApiKeyVisibility = viewModel::toggleApiKeyVisibility,
            onRenderUrlChanged = viewModel::onRenderUrlChanged,
            onModelSelected = viewModel::onModelSelected,
            onSystemPromptChanged = viewModel::onSystemPromptChanged,
            onSaveConfig = viewModel::saveConfiguration,
            onTestServer = viewModel::testRenderServer,
            onClearLogs = viewModel::clearLogs,
            onResetChats = viewModel::clearConversationMemory
        )
    }
}

@Composable
private fun Assistant89DashboardContent(
    uiState: DashboardUiState,
    innerPadding: PaddingValues,
    onToggleAutoReply: () -> Unit,
    onMicClick: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onApiKeyChanged: (String) -> Unit,
    onToggleApiKeyVisibility: () -> Unit,
    onRenderUrlChanged: (String) -> Unit,
    onModelSelected: (String) -> Unit,
    onSystemPromptChanged: (String) -> Unit,
    onSaveConfig: () -> Unit,
    onTestServer: () -> Unit,
    onClearLogs: () -> Unit,
    onResetChats: () -> Unit
) {
    val scrollState = rememberScrollState()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        contentAlignment = Alignment.TopCenter
    ) {
        val isExpandedLayout = maxWidth >= 760.dp

        if (isExpandedLayout) {
            Row(
                modifier = Modifier
                    .widthIn(max = 1120.dp)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(0.46f),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    SponticBrandHeader(
                        isRunning = uiState.savedConfig.autoReplyEnabled,
                        selectedModel = uiState.savedConfig.selectedModel,
                        activeChatsCount = uiState.serviceStatus.activeConversationsCount,
                        repliesSent = uiState.serviceStatus.totalRepliesSent
                    )
                    AutoReplyMasterControls(
                        isRunning = uiState.savedConfig.autoReplyEnabled,
                        isListeningVoice = uiState.isListeningVoice,
                        lastVoiceTranscript = uiState.serviceStatus.lastVoiceCommand,
                        onToggleAutoReply = onToggleAutoReply,
                        onMicClick = onMicClick
                    )
                    ServicePermissionsCard(
                        accessibilityConnected = uiState.serviceStatus.accessibilityConnected,
                        notificationListenerConnected = uiState.serviceStatus.notificationListenerConnected,
                        onOpenAccessibility = onOpenAccessibility,
                        onOpenNotificationAccess = onOpenNotificationAccess
                    )
                }

                Column(
                    modifier = Modifier.weight(0.54f),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    ConfigurationCard(
                        draft = uiState.draft,
                        isConfigured = uiState.savedConfig.isReadyForAutoReply,
                        healthState = uiState.serverHealthState,
                        onApiKeyChanged = onApiKeyChanged,
                        onToggleApiKeyVisibility = onToggleApiKeyVisibility,
                        onRenderUrlChanged = onRenderUrlChanged,
                        onModelSelected = onModelSelected,
                        onSystemPromptChanged = onSystemPromptChanged,
                        onSaveClick = onSaveConfig,
                        onTestServerClick = onTestServer
                    )
                    ActivityLogCard(
                        logs = uiState.logs,
                        onClearLogs = onClearLogs,
                        onResetChats = onResetChats
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SponticBrandHeader(
                    isRunning = uiState.savedConfig.autoReplyEnabled,
                    selectedModel = uiState.savedConfig.selectedModel,
                    activeChatsCount = uiState.serviceStatus.activeConversationsCount,
                    repliesSent = uiState.serviceStatus.totalRepliesSent
                )
                AutoReplyMasterControls(
                    isRunning = uiState.savedConfig.autoReplyEnabled,
                    isListeningVoice = uiState.isListeningVoice,
                    lastVoiceTranscript = uiState.serviceStatus.lastVoiceCommand,
                    onToggleAutoReply = onToggleAutoReply,
                    onMicClick = onMicClick
                )
                ServicePermissionsCard(
                    accessibilityConnected = uiState.serviceStatus.accessibilityConnected,
                    notificationListenerConnected = uiState.serviceStatus.notificationListenerConnected,
                    onOpenAccessibility = onOpenAccessibility,
                    onOpenNotificationAccess = onOpenNotificationAccess
                )
                ConfigurationCard(
                    draft = uiState.draft,
                    isConfigured = uiState.savedConfig.isReadyForAutoReply,
                    healthState = uiState.serverHealthState,
                    onApiKeyChanged = onApiKeyChanged,
                    onToggleApiKeyVisibility = onToggleApiKeyVisibility,
                    onRenderUrlChanged = onRenderUrlChanged,
                    onModelSelected = onModelSelected,
                    onSystemPromptChanged = onSystemPromptChanged,
                    onSaveClick = onSaveConfig,
                    onTestServerClick = onTestServer
                )
                ActivityLogCard(
                    logs = uiState.logs,
                    onClearLogs = onClearLogs,
                    onResetChats = onResetChats
                )
            }
        }
    }
}
