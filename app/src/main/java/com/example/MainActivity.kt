package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.ServiceStatusHelper
import com.example.ui.AssistantViewModel
import com.example.ui.DashboardUiState
import com.example.ui.components.FloatingOverlayControlCard
import com.example.ui.components.GeminiDirectConfigCard
import com.example.ui.components.MultiStepCommandCard
import com.example.ui.components.PermissionsSetupSection
import com.example.ui.components.SponticBrandHeader
import com.example.ui.components.StepExecutionAndLogSection
import com.example.ui.components.UserMemoryProfileCard
import com.example.ui.components.WhatsAppLoopCard
import com.example.ui.theme.Assistant89Theme
import com.example.voice.VoiceCommandController

private enum class AssistantTab(val labelRes: Int, val icon: ImageVector, val tag: String) {
    CONSOLE(R.string.nav_console, Icons.Filled.Terminal, "tab_console"),
    SETUP(R.string.nav_setup, Icons.Filled.Build, "tab_setup"),
    LOGS(R.string.nav_logs, Icons.AutoMirrored.Filled.ListAlt, "tab_logs")
}

class MainActivity : ComponentActivity() {

    private val viewModel: AssistantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Assistant89Theme(darkTheme = true) {
                Assistant89App(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun Assistant89App(viewModel: AssistantViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var currentTab by rememberSaveable { mutableStateOf(AssistantTab.CONSOLE) }

    BackHandler(enabled = currentTab != AssistantTab.CONSOLE) {
        currentTab = AssistantTab.CONSOLE
    }

    val voiceController = remember(context) {
        VoiceCommandController(
            context = context,
            ownerId = "main_console",
            onListeningChanged = { viewModel.setVoiceListening(it) },
            onPartialResult = { viewModel.handleVoicePartial(it) },
            onFinalResult = { viewModel.handleVoiceFinal(it) },
            onError = { viewModel.handleVoiceError(it) }
        )
    }

    DisposableEffect(lifecycleOwner, voiceController) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionStates()
            } else if (event == Lifecycle.Event.ON_PAUSE && uiState.form.isListeningVoice) {
                voiceController.stopListening(deliverPartialIfAny = false)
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
        viewModel.refreshPermissionStates()
        if (granted) {
            voiceController.startListening()
        } else {
            viewModel.handleVoiceError("Microphone permission denied. Grant it in Setup.")
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionStates()
    }

    val postNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionStates()
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissionStates()
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.setSafFolderUri(uri.toString())
        }
    }

    LaunchedEffect(uiState.feedbackMessage) {
        val msg = uiState.feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeFeedback()
    }

    val onRequestMic: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (uiState.form.isListeningVoice) {
                voiceController.stopListening(deliverPartialIfAny = true)
            } else {
                voiceController.startListening()
            }
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val onRequestContacts: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        } else {
            viewModel.refreshPermissionStates()
        }
    }

    val onRequestCamera: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        } else {
            viewModel.refreshPermissionStates()
        }
    }

    val onRequestPostNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 760.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        AssistantTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        AssistantTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                TabContentContainer(
                    currentTab = currentTab,
                    uiState = uiState,
                    viewModel = viewModel,
                    onMicClick = onRequestMic,
                    onRequestContactsPermission = onRequestContacts,
                    onRequestCameraPermission = onRequestCamera,
                    onRequestSafFolder = { safFolderLauncher.launch(null) },
                    onOpenOverlaySettings = { ServiceStatusHelper.openOverlaySettings(context) },
                    onOpenAccessibilitySettings = { ServiceStatusHelper.openAccessibilitySettings(context) },
                    onOpenNotificationSettings = { ServiceStatusHelper.openNotificationListenerSettings(context) },
                    onRequestPostNotifications = onRequestPostNotifications,
                    onOpenBatterySettings = { ServiceStatusHelper.openBatteryOptimizationSettings(context) },
                    onOpenTtsSettings = { ServiceStatusHelper.openTtsSettings(context) },
                    onInstallTtsVoiceData = {
                        ServiceStatusHelper.openInstallTtsVoiceData(
                            context,
                            uiState.savedConfig.selectedTtsEnginePackage
                        )
                    },
                    onOpenVoiceSetup = { currentTab = AssistantTab.SETUP },
                    onOpenAppDetailsSettings = { ServiceStatusHelper.openAppDetailsSettings(context) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TabContentContainer(
    currentTab: AssistantTab,
    uiState: DashboardUiState,
    viewModel: AssistantViewModel,
    onMicClick: () -> Unit,
    onRequestContactsPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestSafFolder: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenTtsSettings: () -> Unit,
    onInstallTtsVoiceData: () -> Unit,
    onOpenVoiceSetup: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val isWide = maxWidth >= 760.dp

        Column(
            modifier = Modifier
                .widthIn(max = if (isWide) 1040.dp else 620.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SponticBrandHeader(uiState = uiState)

            when (currentTab) {
                AssistantTab.CONSOLE -> {
                    FloatingOverlayControlCard(
                        overlayPermissionGranted = uiState.serviceStatus.overlayPermissionGranted,
                        overlayRunning = uiState.serviceStatus.overlayRunning,
                        onToggleOverlay = viewModel::toggleFloatingOverlay
                    )
                    MultiStepCommandCard(
                        commandText = uiState.form.commandInput,
                        partialSpeechText = uiState.form.partialSpeechText,
                        isListeningVoice = uiState.form.isListeningVoice,
                        isExecutingSteps = uiState.serviceStatus.isExecutingSteps,
                        continuousVoiceMode = uiState.savedConfig.continuousVoiceMode,
                        voiceTtsEnabled = uiState.savedConfig.voiceTtsEnabled,
                        manualTtsEnabled = uiState.savedConfig.manualTtsEnabled,
                        voiceOutputMode = uiState.savedConfig.voiceOutputMode,
                        voiceEngineDetail = uiState.serviceStatus.voiceEngineDetail,
                        wakePhraseGuardEnabled = uiState.savedConfig.wakePhraseGuardEnabled,
                        actionPacingDelayMs = uiState.savedConfig.actionPacingDelayMs,
                        conversation = uiState.conversation,
                        onCommandChanged = viewModel::onCommandInputChanged,
                        onExecuteClick = { viewModel.executeCommand() },
                        onStopClick = viewModel::stopAll,
                        onMicClick = onMicClick,
                        onToggleContinuousVoice = viewModel::toggleContinuousVoiceMode,
                        onToggleVoiceTts = viewModel::toggleVoiceTts,
                        onSelectVoiceOutputMode = viewModel::selectVoiceOutputMode,
                        onRetryGeminiVoice = viewModel::retryOrTestGeminiVoice,
                        onOpenVoiceSetup = onOpenVoiceSetup,
                        onToggleWakeGuard = viewModel::toggleWakePhraseGuard,
                        onSelectPacingDelay = viewModel::setActionPacingDelay,
                        onSampleSelected = { sample ->
                            viewModel.onCommandInputChanged(sample)
                        }
                    )
                    UserMemoryProfileCard(
                        userMemory = uiState.userMemory,
                        nameInput = uiState.form.memoryNameInput,
                        addressInput = uiState.form.memoryAddressInput,
                        locationInput = uiState.form.memoryLocationInput,
                        bioInput = uiState.form.memoryBioInput,
                        newFactInput = uiState.form.newFactInput,
                        onNameChanged = viewModel::onMemoryNameChanged,
                        onAddressChanged = viewModel::onMemoryAddressChanged,
                        onLocationChanged = viewModel::onMemoryLocationChanged,
                        onBioChanged = viewModel::onMemoryBioChanged,
                        onNewFactChanged = viewModel::onNewFactChanged,
                        onSaveProfile = viewModel::saveUserProfile,
                        onAddFact = viewModel::addCustomMemoryFact,
                        onRemoveFact = viewModel::removeMemoryFact
                    )
                    GeminiDirectConfigCard(
                        apiKeyInput = uiState.form.apiKeyInput,
                        showApiKey = uiState.form.showApiKey,
                        isKeySaved = uiState.savedConfig.isReadyForGemini,
                        activeModel = uiState.savedConfig.activeModel,
                        discoveredModels = uiState.savedConfig.discoveredModels,
                        discoveryState = uiState.modelDiscoveryState,
                        onApiKeyChanged = viewModel::onApiKeyChanged,
                        onToggleVisibility = viewModel::toggleApiKeyVisibility,
                        onSaveKeyClick = viewModel::saveApiKeyAndDetectModels,
                        onDetectModelsClick = { viewModel.detectAvailableModels() },
                        onSelectModel = viewModel::selectActiveModel
                    )
                    WhatsAppLoopCard(
                        isLoopRunning = uiState.savedConfig.autoReplyEnabled,
                        targetContact = uiState.form.whatsappTargetInput,
                        personaPrompt = uiState.form.whatsappPersonaInput,
                        onTargetContactChanged = viewModel::onWhatsAppTargetChanged,
                        onPersonaChanged = viewModel::onWhatsAppPersonaChanged,
                        onToggleLoop = viewModel::toggleWhatsAppLoop
                    )
                }

                AssistantTab.SETUP -> {
                    PermissionsSetupSection(
                        status = uiState.serviceStatus,
                        manualTtsEnabled = uiState.savedConfig.manualTtsEnabled,
                        geminiVoiceName = uiState.savedConfig.geminiVoiceName,
                        selectedTtsEnginePackage = uiState.savedConfig.selectedTtsEnginePackage,
                        selectedTtsVoiceName = uiState.savedConfig.selectedTtsVoiceName,
                        onToggleManualTts = viewModel::setManualTtsEnabled,
                        onSelectGeminiVoice = viewModel::selectGeminiVoice,
                        onSelectTtsEngine = viewModel::selectTtsEngine,
                        onSelectTtsVoicePackage = viewModel::selectTtsVoicePackage,
                        onRetryGeminiVoice = viewModel::retryOrTestGeminiVoice,
                        onOpenOverlaySettings = onOpenOverlaySettings,
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                        onOpenNotificationSettings = onOpenNotificationSettings,
                        onRequestMicPermission = onMicClick,
                        onRequestContactsPermission = onRequestContactsPermission,
                        onRequestCameraPermission = onRequestCameraPermission,
                        onRequestSafFolder = onRequestSafFolder,
                        onRequestScreenVision = viewModel::requestScreenVisionCapture,
                        onRequestNotificationPermission = onRequestPostNotifications,
                        onOpenBatterySettings = onOpenBatterySettings,
                        onOpenTtsSettings = onOpenTtsSettings,
                        onInstallTtsVoiceData = onInstallTtsVoiceData,
                        onOpenAppDetailsSettings = onOpenAppDetailsSettings
                    )
                }

                AssistantTab.LOGS -> {
                    StepExecutionAndLogSection(
                        overlayStatusText = uiState.serviceStatus.overlayStatusText,
                        liveScreenMonitorActive = uiState.serviceStatus.liveScreenMonitorActive,
                        verifiedClicksCount = uiState.serviceStatus.verifiedClicksCount,
                        screenSnapshot = uiState.screenSnapshot,
                        steps = uiState.stepQueue,
                        capturedNotifications = uiState.capturedNotifications,
                        logs = uiState.logs,
                        onClearNotifications = viewModel::clearCapturedNotifications,
                        onClearLogs = viewModel::clearLogs,
                        onResetChats = viewModel::clearConversationHistory
                    )
                }
            }
        }
    }
}
