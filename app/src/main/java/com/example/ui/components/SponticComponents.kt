package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.config.Constants
import com.example.data.AvatarExpression
import com.example.data.ConversationMessage
import com.example.data.UserProfileMemory
import com.example.data.VoiceOutputMode
import com.example.ui.DashboardUiState
import com.example.ui.ModelDiscoveryState
import com.example.ui.avatar.Companion89Badge
import com.example.ui.theme.SponticCyan
import com.example.ui.theme.SponticIndigo
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusAmberBg
import com.example.ui.theme.StatusCoral
import com.example.ui.theme.StatusCoralBg
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusEmeraldBg

@Composable
fun SponticBrandHeader(
    uiState: DashboardUiState,
    modifier: Modifier = Modifier
) {
    val activeExpression = when {
        uiState.serviceStatus.isSpeakingTts -> AvatarExpression.SPEAKING
        uiState.form.isListeningVoice || uiState.serviceStatus.isListeningVoice -> AvatarExpression.LISTENING
        uiState.serviceStatus.avatarExpression != AvatarExpression.IDLE -> uiState.serviceStatus.avatarExpression
        uiState.serviceStatus.isExecutingSteps -> AvatarExpression.THINKING_WORKING
        else -> AvatarExpression.IDLE
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(SponticCyan.copy(alpha = 0.5f), SponticIndigo.copy(alpha = 0.5f))
            )
        )
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF0E1B34), Color(0xFF121833), Color(0xFF0A1224))
                    )
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val logoCd = stringResource(R.string.cd_spontic_logo)
                    Companion89Badge(
                        expression = activeExpression,
                        size = 60.dp,
                        modifier = Modifier.semantics { contentDescription = logoCd }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.brand_spontic),
                                style = MaterialTheme.typography.labelSmall,
                                color = SponticCyan,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = SponticIndigo.copy(alpha = 0.28f)
                            ) {
                                Text(
                                    text = uiState.savedConfig.activeModel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFD6D4FF),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = uiState.serviceStatus.overlayStatusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HeaderMetricPill(
                        label = "24/7 SCREEN",
                        value = when {
                            uiState.serviceStatus.liveScreenMonitorActive ->
                                uiState.screenSnapshot.appDisplayName.ifBlank { "Live" }
                            uiState.serviceStatus.accessibilityConnected -> "Connected"
                            else -> "Setup"
                        },
                        accent = if (uiState.serviceStatus.liveScreenMonitorActive) StatusEmerald else StatusAmber,
                        modifier = Modifier.weight(1f)
                    )
                    HeaderMetricPill(
                        label = "VOICE",
                        value = if (uiState.savedConfig.manualTtsEnabled &&
                            uiState.savedConfig.voiceOutputMode == VoiceOutputMode.DEVICE_TTS
                        ) {
                            "Manual TTS"
                        } else {
                            "Gemini Warm"
                        },
                        accent = SponticCyan,
                        modifier = Modifier.weight(1f)
                    )
                    HeaderMetricPill(
                        label = "OVERLAY",
                        value = if (uiState.serviceStatus.overlayRunning) "Live" else "Off",
                        accent = if (uiState.serviceStatus.overlayRunning) StatusEmerald else StatusAmber,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HeaderMetricPill(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun FloatingOverlayControlCard(
    overlayPermissionGranted: Boolean,
    overlayRunning: Boolean,
    onToggleOverlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (overlayRunning) StatusEmeraldBg else MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Layers,
                    contentDescription = null,
                    tint = if (overlayRunning) StatusEmerald else SponticCyan
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "89 Live Companion Overlay",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when {
                        !overlayPermissionGranted -> "Grant Overlay permission to float the animated 89 orb over apps"
                        overlayRunning -> "89 emblem live over apps • 24/7 screen-aware, Gemini voice active"
                        else -> "Float animated 89 companion & panel over any app"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onToggleOverlay,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("btn_toggle_overlay"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (overlayRunning) StatusCoral else SponticCyan,
                    contentColor = if (overlayRunning) Color.White else Color(0xFF07131E)
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.BubbleChart,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (overlayRunning) "Hide" else "Launch",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiStepCommandCard(
    commandText: String,
    partialSpeechText: String,
    isListeningVoice: Boolean,
    isExecutingSteps: Boolean,
    continuousVoiceMode: Boolean,
    voiceTtsEnabled: Boolean,
    manualTtsEnabled: Boolean,
    voiceOutputMode: VoiceOutputMode,
    voiceEngineDetail: String,
    wakePhraseGuardEnabled: Boolean,
    actionPacingDelayMs: Long,
    conversation: List<ConversationMessage>,
    onCommandChanged: (String) -> Unit,
    onExecuteClick: () -> Unit,
    onStopClick: () -> Unit,
    onMicClick: () -> Unit,
    onToggleContinuousVoice: () -> Unit,
    onToggleVoiceTts: () -> Unit,
    onSelectVoiceOutputMode: (VoiceOutputMode) -> Unit,
    onRetryGeminiVoice: () -> Unit,
    onOpenVoiceSetup: () -> Unit,
    onToggleWakeGuard: () -> Unit,
    onSelectPacingDelay: (Long) -> Unit,
    onSampleSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Conversational & Multi-Step Agent",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            OutlinedTextField(
                value = commandText,
                onValueChange = onCommandChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_command_text"),
                label = { Text(stringResource(R.string.label_command_input)) },
                placeholder = { Text(stringResource(R.string.hint_command_input)) },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SponticCyan,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedLabelColor = SponticCyan,
                    cursorColor = SponticCyan
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = continuousVoiceMode,
                    onClick = onToggleContinuousVoice,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("chip_continuous_voice"),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Hearing,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(if (continuousVoiceMode) "Auto-Listen: ON" else "Auto-Listen: OFF") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = StatusEmeraldBg,
                        selectedLabelColor = StatusEmerald,
                        selectedLeadingIconColor = StatusEmerald
                    )
                )
                FilterChip(
                    selected = voiceTtsEnabled,
                    onClick = onToggleVoiceTts,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("chip_voice_tts"),
                    leadingIcon = {
                        Icon(
                            imageVector = if (voiceTtsEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(if (voiceTtsEnabled) "Voice Reply: ON" else "Voice Reply: Muted") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = SponticCyan,
                        selectedLeadingIconColor = SponticCyan
                    )
                )
            }

            // Voice Output Engine Selector (Strict Gemini Natural Voice active on startup)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val deviceTtsSelected = manualTtsEnabled && voiceOutputMode == VoiceOutputMode.DEVICE_TTS
                FilterChip(
                    selected = deviceTtsSelected,
                    onClick = { onSelectVoiceOutputMode(VoiceOutputMode.DEVICE_TTS) },
                    modifier = Modifier
                        .weight(0.88f)
                        .heightIn(min = 48.dp)
                        .testTag("chip_voice_opt1"),
                    leadingIcon = {
                        Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    label = { Text(if (manualTtsEnabled) "1. Device TTS" else "1. TTS (Off)") }
                )
                FilterChip(
                    selected = !deviceTtsSelected,
                    onClick = { onSelectVoiceOutputMode(VoiceOutputMode.GEMINI_AUDIO_PRIORITY) },
                    modifier = Modifier
                        .weight(1.12f)
                        .heightIn(min = 48.dp)
                        .testTag("chip_voice_opt2"),
                    leadingIcon = {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    label = { Text("2. Gemini Natural Voice") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = StatusEmeraldBg,
                        selectedLabelColor = StatusEmerald,
                        selectedLeadingIconColor = StatusEmerald
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = voiceEngineDetail,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (voiceEngineDetail.contains("unavailable", ignoreCase = true)) StatusCoral else SponticCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onRetryGeminiVoice,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_console_retry_voice")
                ) {
                    Text("Retry")
                }
                TextButton(
                    onClick = onOpenVoiceSetup,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_console_tts_setup")
                ) {
                    Text("Voice Setup")
                }
            }

            // Action Pacing Delay + Wake Phrase Guard row
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = wakePhraseGuardEnabled,
                    onClick = onToggleWakeGuard,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_wake_guard"),
                    leadingIcon = {
                        Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    label = { Text(if (wakePhraseGuardEnabled) "Wake Guard: ON" else "Wake Guard: OFF") }
                )
                listOf(450L to "Fast 450ms", 850L to "Accurate 850ms", 1400L to "Careful 1.4s").forEach { (ms, label) ->
                    FilterChip(
                        selected = actionPacingDelayMs == ms,
                        onClick = { onSelectPacingDelay(ms) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("chip_pacing_$ms"),
                        leadingIcon = {
                            Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(15.dp))
                        },
                        label = { Text(label) }
                    )
                }
            }

            if (isListeningVoice || partialSpeechText.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StatusCoralBg.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = StatusCoral,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (partialSpeechText.isNotBlank()) {
                                "Hearing: \"$partialSpeechText\""
                            } else {
                                stringResource(R.string.btn_voice_listening)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onExecuteClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .testTag("btn_execute_steps"),
                    shape = RoundedCornerShape(15.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SponticCyan,
                        contentColor = Color(0xFF07131E)
                    )
                ) {
                    if (isExecutingSteps) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF07131E)
                        )
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.btn_run_command),
                        fontWeight = FontWeight.Bold
                    )
                }

                val micCd = stringResource(R.string.cd_mic_button)
                Surface(
                    onClick = onMicClick,
                    modifier = Modifier
                        .size(54.dp)
                        .testTag("btn_voice_mic")
                        .semantics { contentDescription = micCd },
                    shape = RoundedCornerShape(15.dp),
                    color = if (isListeningVoice) StatusCoralBg else MaterialTheme.colorScheme.secondaryContainer,
                    border = BorderStroke(
                        1.5.dp,
                        if (isListeningVoice) StatusCoral else SponticIndigo
                    )
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isListeningVoice) Icons.Outlined.GraphicEq else Icons.Filled.Mic,
                            contentDescription = null,
                            tint = if (isListeningVoice) StatusCoral else Color(0xFFD6D4FF)
                        )
                    }
                }

                Button(
                    onClick = onStopClick,
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("btn_stop_all"),
                    shape = RoundedCornerShape(15.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StatusCoral,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop", fontWeight = FontWeight.Bold)
                }
            }

            if (conversation.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, SponticCyan.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Assistant 89 Reply",
                            style = MaterialTheme.typography.labelSmall,
                            color = SponticCyan,
                            fontWeight = FontWeight.Bold
                        )
                        conversation.takeLast(3).forEach { msg ->
                            Text(
                                text = if (msg.isUser) "You: ${msg.text}" else "89 (${msg.modelTag}): ${msg.text}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (msg.isUser) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFFD1FAE5)
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AssistChip(
                    onClick = {
                        onSampleSelected("Read my notification kundli")
                    },
                    label = { Text("Notification Kundli") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Chat with Meta AI on WhatsApp")
                    },
                    label = { Text("Chat Meta AI") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Turn on Wi-Fi")
                    },
                    label = { Text("Toggle Wi-Fi") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Search files and check downloads")
                    },
                    label = { Text("Search Files") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Open Ludo King and roll dice")
                    },
                    label = { Text("Play Ludo Turn") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Open YouTube, search AB Blogger, open channel, subscribe, play a short video, like and comment ok")
                    },
                    label = { Text("YouTube Flow") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Open WhatsApp and send hi to avinash Vishwakarma")
                    },
                    label = { Text("WhatsApp Avinash") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("In Android Code Studio create Helper.kt")
                    },
                    label = { Text("Code Studio") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Post a heartfelt Hindi Shayari on Facebook")
                    },
                    label = { Text("Post FB Shayari") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Check my Instagram followers and growth insights")
                    },
                    label = { Text("IG Followers") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Open WhatsApp and send hi to all contacts")
                    },
                    label = { Text("WA Broadcast") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Answer the incoming call")
                    },
                    label = { Text("Answer Call") }
                )
                AssistChip(
                    onClick = {
                        onSampleSelected("Who is on camera? Recognize me")
                    },
                    label = { Text("Camera Who") }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiDirectConfigCard(
    apiKeyInput: String,
    showApiKey: Boolean,
    isKeySaved: Boolean,
    activeModel: String,
    discoveredModels: List<String>,
    discoveryState: ModelDiscoveryState,
    onApiKeyChanged: (String) -> Unit,
    onToggleVisibility: () -> Unit,
    onSaveKeyClick: () -> Unit,
    onDetectModelsClick: () -> Unit,
    onSelectModel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = SponticCyan)
                    Text(
                        text = "Direct Gemini API & Models",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isKeySaved) StatusEmeraldBg else StatusAmberBg
                ) {
                    Text(
                        text = if (isKeySaved) stringResource(R.string.status_configured) else stringResource(R.string.status_missing),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isKeySaved) StatusEmerald else StatusAmber,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = onApiKeyChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_gemini_api_key"),
                label = { Text(stringResource(R.string.label_gemini_api_key)) },
                placeholder = { Text(stringResource(R.string.hint_gemini_api_key)) },
                leadingIcon = { Icon(Icons.Filled.Key, contentDescription = null) },
                trailingIcon = {
                    IconButton(
                        onClick = onToggleVisibility,
                        modifier = Modifier.testTag("btn_toggle_api_key_visibility")
                    ) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(R.string.cd_toggle_key_visibility)
                        )
                    }
                },
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SponticCyan,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedLabelColor = SponticCyan,
                    cursorColor = SponticCyan
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onSaveKeyClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("btn_save_api_key"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SponticCyan,
                        contentColor = Color(0xFF07131E)
                    )
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_save_key), fontWeight = FontWeight.Bold)
                }

                FilledTonalButton(
                    onClick = onDetectModelsClick,
                    enabled = discoveryState !is ModelDiscoveryState.Discovering,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("btn_detect_models"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (discoveryState is ModelDiscoveryState.Discovering) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_discover_models))
                }
            }

            val modelsToShow = discoveredModels.ifEmpty { Constants.FALLBACK_MODEL_PRIORITY }.take(6)
            Text(
                text = "Auto-Fallback 3.x / 4.x Chain (tap to prioritize):",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                modelsToShow.forEach { model ->
                    val selected = model == activeModel
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) SponticCyan else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectModel(model) }
                            .testTag("model_chip_$model")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = model,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) SponticCyan else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            when (discoveryState) {
                is ModelDiscoveryState.Ready -> {
                    InlineStatusBanner(
                        icon = Icons.Filled.CheckCircle,
                        text = "Detected ${discoveryState.models.size} Gemini models • Active: ${discoveryState.activeModel}",
                        bg = StatusEmeraldBg,
                        fg = StatusEmerald
                    )
                }
                is ModelDiscoveryState.Error -> {
                    InlineStatusBanner(
                        icon = Icons.Filled.ErrorOutline,
                        text = discoveryState.message,
                        bg = StatusCoralBg,
                        fg = StatusCoral
                    )
                }
                else -> Unit
            }
        }
    }
}

@Composable
fun WhatsAppLoopCard(
    isLoopRunning: Boolean,
    targetContact: String,
    personaPrompt: String,
    onTargetContactChanged: (String) -> Unit,
    onPersonaChanged: (String) -> Unit,
    onToggleLoop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = SponticCyan)
                Text(
                    text = "Ongoing WhatsApp Chat Loop",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            OutlinedTextField(
                value = targetContact,
                onValueChange = onTargetContactChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_whatsapp_contact"),
                label = { Text(stringResource(R.string.label_target_contact)) },
                placeholder = { Text(stringResource(R.string.hint_target_contact)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SponticCyan,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedLabelColor = SponticCyan
                )
            )

            OutlinedTextField(
                value = personaPrompt,
                onValueChange = onPersonaChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_whatsapp_persona"),
                label = { Text(stringResource(R.string.label_system_persona)) },
                placeholder = { Text(stringResource(R.string.hint_system_persona)) },
                minLines = 2,
                maxLines = 3,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SponticCyan,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedLabelColor = SponticCyan
                )
            )

            Button(
                onClick = onToggleLoop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("btn_toggle_whatsapp_loop"),
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isLoopRunning) StatusCoral else SponticIndigo,
                    contentColor = Color.White
                )
            ) {
                Icon(
                    imageVector = if (isLoopRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isLoopRunning) stringResource(R.string.btn_stop_autoreply) else stringResource(R.string.btn_start_autoreply),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun InlineStatusBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    bg: Color,
    fg: Color
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium, color = fg)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UserMemoryProfileCard(
    userMemory: UserProfileMemory,
    nameInput: String,
    addressInput: String,
    locationInput: String,
    bioInput: String,
    newFactInput: String,
    onNameChanged: (String) -> Unit,
    onAddressChanged: (String) -> Unit,
    onLocationChanged: (String) -> Unit,
    onBioChanged: (String) -> Unit,
    onNewFactChanged: (String) -> Unit,
    onSaveProfile: () -> Unit,
    onAddFact: () -> Unit,
    onRemoveFact: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Person, contentDescription = null, tint = SponticCyan)
                    Column {
                        Text(
                            text = "User Memory & Profile",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${userMemory.preferredAddress} • ${userMemory.customFacts.size} facts saved",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SponticCyan
                        )
                    }
                }
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_toggle_memory_editor")
                ) {
                    Text(if (expanded) "Collapse" else "Edit")
                }
            }

            if (expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = onNameChanged,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("input_memory_name"),
                        label = { Text("Name") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = onAddressChanged,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("input_memory_address"),
                        label = { Text("Call Me") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                OutlinedTextField(
                    value = locationInput,
                    onValueChange = onLocationChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_memory_location"),
                    label = { Text("Location / City (Optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = bioInput,
                    onValueChange = onBioChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("input_memory_bio"),
                    label = { Text("Bio & Preferences") },
                    minLines = 2,
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp)
                )

                Button(
                    onClick = onSaveProfile,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("btn_save_memory_profile"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SponticCyan,
                        contentColor = Color(0xFF07131E)
                    )
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Identity & Memory", fontWeight = FontWeight.Bold)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newFactInput,
                        onValueChange = onNewFactChanged,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("input_memory_fact"),
                        label = { Text("Add persistent fact") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedButton(
                        onClick = onAddFact,
                        modifier = Modifier
                            .height(52.dp)
                            .testTag("btn_add_memory_fact"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Add memory fact")
                    }
                }
            }

            if (userMemory.customFacts.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    userMemory.customFacts.take(8).forEachIndexed { idx, fact ->
                        AssistChip(
                            onClick = { onRemoveFact(idx) },
                            label = {
                                Text(
                                    text = fact,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Remove fact",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

