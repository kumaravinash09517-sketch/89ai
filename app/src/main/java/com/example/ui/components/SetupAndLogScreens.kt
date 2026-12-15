package com.example.ui.components

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.SettingsApplications
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.config.Constants
import com.example.data.ActivityLogEntry
import com.example.data.CapturedNotification
import com.example.data.LogLevel
import com.example.data.PlannedStep
import com.example.data.ScreenSnapshot
import com.example.data.ServiceRuntimeStatus
import com.example.data.StepStatus
import com.example.ui.theme.SponticCyan
import com.example.ui.theme.SponticIndigo
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusAmberBg
import com.example.ui.theme.StatusCoral
import com.example.ui.theme.StatusCoralBg
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusEmeraldBg

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PermissionsSetupSection(
    status: ServiceRuntimeStatus,
    manualTtsEnabled: Boolean,
    geminiVoiceName: String,
    selectedTtsEnginePackage: String,
    selectedTtsVoiceName: String,
    onToggleManualTts: (Boolean) -> Unit,
    onSelectGeminiVoice: (String) -> Unit,
    onSelectTtsEngine: (String) -> Unit,
    onSelectTtsVoicePackage: (String) -> Unit,
    onRetryGeminiVoice: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestContactsPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestSafFolder: () -> Unit,
    onRequestScreenVision: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenTtsSettings: () -> Unit,
    onInstallTtsVoiceData: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Dedicated Voice Setup Card (Gemini Natural Voice Only by default; Manual TTS Switch OFF)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("card_voice_setup"),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, SponticCyan.copy(alpha = 0.45f))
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
                            text = "Voice Setup (Gemini Primary)",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (!manualTtsEnabled) StatusEmeraldBg else StatusAmberBg
                    ) {
                        Text(
                            text = if (!manualTtsEnabled) "Gemini Only" else "Manual TTS On",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (!manualTtsEnabled) StatusEmerald else StatusAmber,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = "Assistant 89 uses Gemini natural warm voice by default (excluding image-preview models and handling HTTP 429 cooldowns cleanly). Automatic Android TTS fallback is OFF unless you enable it manually below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val cooldownRemSec = ((status.geminiAudioRateLimitUntilMs - System.currentTimeMillis()) / 1000L)
                        .coerceAtLeast(0L)
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = status.voiceEngineDetail,
                            style = MaterialTheme.typography.labelLarge,
                            color = SponticCyan
                        )
                        if (cooldownRemSec > 0L) {
                            Text(
                                text = "Quota cooldown active (~${cooldownRemSec}s remaining) — avoiding repeat 429 requests.",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber
                            )
                        }
                    }
                }

                // Gemini Natural Voice Presets
                Text(
                    text = "Gemini Warm Voice Character",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Constants.GEMINI_VOICE_PRESETS.forEach { (voiceId, label) ->
                        val selected = geminiVoiceName.equals(voiceId, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectGeminiVoice(voiceId) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("chip_gemini_voice_${voiceId.lowercase()}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SponticCyan.copy(alpha = 0.22f),
                                selectedLabelColor = SponticCyan
                            )
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    border = BorderStroke(
                        1.dp,
                        if (manualTtsEnabled) StatusAmber.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleManualTts(!manualTtsEnabled) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Android Device TTS (Manual Fallback)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (manualTtsEnabled) {
                                    "ON — Uses selected Android TTS engine & voice package below when needed."
                                } else {
                                    "OFF (Default) — Never falls back to robotic Android TTS automatically."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = manualTtsEnabled,
                            onCheckedChange = onToggleManualTts,
                            modifier = Modifier.testTag("switch_manual_tts_fallback"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF07131E),
                                checkedTrackColor = StatusAmber
                            )
                        )
                    }
                }

                // Dedicated Voice Engines & Downloaded Voice Packages Section
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Voice Engines & Voice Packages",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!manualTtsEnabled) {
                            Text(
                                text = "Turn ON Android Device TTS above to select a specific TTS engine or downloaded voice package, or tap Install Voice Data below to download local voice packs.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            if (status.availableTtsEngines.isNotEmpty()) {
                                Text(
                                    text = "Installed TTS Engine",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SponticCyan
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = selectedTtsEnginePackage.isBlank(),
                                        onClick = { onSelectTtsEngine("") },
                                        label = { Text("System Default") },
                                        modifier = Modifier.testTag("chip_tts_engine_default")
                                    )
                                    status.availableTtsEngines.forEach { eng ->
                                        FilterChip(
                                            selected = selectedTtsEnginePackage == eng.packageName,
                                            onClick = { onSelectTtsEngine(eng.packageName) },
                                            label = { Text(eng.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            modifier = Modifier.testTag("chip_tts_engine_${eng.packageName}")
                                        )
                                    }
                                }
                            }

                            Text(
                                text = "Downloaded / Available Voice Packages (${status.availableVoicePackages.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = SponticCyan
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = selectedTtsVoiceName.isBlank(),
                                    onClick = { onSelectTtsVoicePackage("") },
                                    label = { Text("Auto Best Female/Natural") },
                                    modifier = Modifier.testTag("chip_voice_pack_auto")
                                )
                                status.availableVoicePackages.forEach { pack ->
                                    FilterChip(
                                        selected = selectedTtsVoiceName == pack.name,
                                        onClick = { onSelectTtsVoicePackage(pack.name) },
                                        label = {
                                            Text(
                                                text = if (pack.isNaturalOrFemale) "★ ${pack.displayLabel}" else pack.displayLabel,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag("chip_voice_pack_${pack.name}")
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRetryGeminiVoice,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_test_gemini_voice"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Test Voice", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onInstallTtsVoiceData,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_install_tts_data"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Install Packs", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenTtsSettings,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_setup_tts_voices"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("TTS Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Permissions & System Setup",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Enable these Android permissions so Assistant 89 can display its floating overlay, capture full-screen UI & visual frames, read your Notification Kundli, search contacts, and execute hands-free tasks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionSetupTile(
                    icon = Icons.Filled.Layers,
                    title = stringResource(R.string.btn_open_overlay_settings),
                    description = "Required to float the live 89 orb & conversational panel over YouTube, WhatsApp, games, and Code Studio.",
                    isGranted = status.overlayPermissionGranted,
                    actionLabel = if (status.overlayPermissionGranted) "Granted" else "Open Settings",
                    testTag = "btn_setup_overlay",
                    onClick = onOpenOverlaySettings
                )

                PermissionSetupTile(
                    icon = Icons.Filled.AccessibilityNew,
                    title = stringResource(R.string.btn_open_accessibility),
                    description = "Required for multi-window UI tree vision, human-like keyboard typing, Quick Settings toggles, and multi-app automation.",
                    isGranted = status.accessibilityConnected,
                    actionLabel = if (status.accessibilityConnected) "Active" else "Open Settings",
                    testTag = "btn_setup_accessibility",
                    onClick = onOpenAccessibilitySettings
                )

                PermissionSetupTile(
                    icon = Icons.Filled.NotificationsActive,
                    title = stringResource(R.string.btn_open_notification),
                    description = "Required for Universal Notification Kundli (Calls, SMS, WhatsApp, Instagram, YouTube) & auto-reply loops.",
                    isGranted = status.notificationListenerConnected,
                    actionLabel = if (status.notificationListenerConnected) "Active" else "Open Settings",
                    testTag = "btn_setup_notification_listener",
                    onClick = onOpenNotificationSettings
                )

                PermissionSetupTile(
                    icon = Icons.Filled.Mic,
                    title = stringResource(R.string.btn_grant_microphone),
                    description = "Required for continuous hands-free voice commands and two-way voice Q&A.",
                    isGranted = status.microphonePermissionGranted,
                    actionLabel = if (status.microphonePermissionGranted) "Granted" else "Grant Mic",
                    testTag = "btn_setup_mic",
                    onClick = onRequestMicPermission
                )

                PermissionSetupTile(
                    icon = Icons.Filled.Contacts,
                    title = stringResource(R.string.btn_grant_contacts),
                    description = "Allows smart contact name & phone number lookup when searching or dialing contacts.",
                    isGranted = status.contactsPermissionGranted,
                    actionLabel = if (status.contactsPermissionGranted) "Granted" else "Grant Contacts",
                    testTag = "btn_setup_contacts",
                    onClick = onRequestContactsPermission
                )

                PermissionSetupTile(
                    icon = Icons.Filled.CameraAlt,
                    title = stringResource(R.string.btn_grant_camera),
                    description = "Enables on-demand user face detection & greeting and device flashlight torch control.",
                    isGranted = status.cameraPermissionGranted,
                    actionLabel = if (status.cameraPermissionGranted) "Granted" else "Grant Camera",
                    testTag = "btn_setup_camera",
                    onClick = onRequestCameraPermission
                )

                PermissionSetupTile(
                    icon = Icons.Filled.FolderOpen,
                    title = stringResource(R.string.btn_grant_files_saf),
                    description = "Play-compliant Storage Access Framework folder picker so Assistant 89 can search & inspect files in your chosen folder.",
                    isGranted = status.safFolderGranted,
                    actionLabel = if (status.safFolderGranted) "Granted" else "Select Folder",
                    testTag = "btn_setup_files_saf",
                    onClick = onRequestSafFolder
                )

                PermissionSetupTile(
                    icon = Icons.Filled.ScreenshotMonitor,
                    title = stringResource(R.string.btn_enable_screen_vision),
                    description = "Optional on-demand MediaProjection capture for Ludo boards, games, or unlabeled custom views (Android 11+ also uses Accessibility screenshots).",
                    isGranted = status.screenVisionProjectionActive,
                    actionLabel = if (status.screenVisionProjectionActive) "Active" else "Enable Vision",
                    testTag = "btn_setup_screen_vision",
                    onClick = onRequestScreenVision
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PermissionSetupTile(
                        icon = Icons.Filled.Notifications,
                        title = stringResource(R.string.btn_grant_notifications),
                        description = "Keeps the foreground Floating Overlay and Screen Vision services reliable.",
                        isGranted = status.notificationPostPermissionGranted,
                        actionLabel = if (status.notificationPostPermissionGranted) "Granted" else "Allow",
                        testTag = "btn_setup_post_notifications",
                        onClick = onRequestNotificationPermission
                    )
                }

                PermissionSetupTile(
                    icon = Icons.Filled.BatteryChargingFull,
                    title = stringResource(R.string.btn_open_battery_settings),
                    description = "Allow Unrestricted / Don't Optimize battery usage so Overlay, Voice & Notification Listener stay responsive.",
                    isGranted = status.overlayRunning || status.accessibilityConnected,
                    actionLabel = "Configure",
                    testTag = "btn_setup_battery",
                    onClick = onOpenBatterySettings
                )

                PermissionSetupTile(
                    icon = Icons.Filled.SettingsApplications,
                    title = stringResource(R.string.btn_open_app_details),
                    description = "Opens Android App Info page for manual Phone, Nearby Devices, or Restricted Settings permissions.",
                    isGranted = true,
                    actionLabel = "App Info",
                    testTag = "btn_setup_app_details",
                    onClick = onOpenAppDetailsSettings
                )
            }
        }
    }
}

@Composable
private fun PermissionSetupTile(
    icon: ImageVector,
    title: String,
    description: String,
    isGranted: Boolean,
    actionLabel: String,
    testTag: String,
    onClick: () -> Unit
) {
    val badgeBg = if (isGranted) StatusEmeraldBg else StatusAmberBg
    val badgeFg = if (isGranted) StatusEmerald else StatusAmber
    val statusText = if (isGranted) stringResource(R.string.status_active) else stringResource(R.string.status_inactive)

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, badgeFg.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(badgeBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(icon, contentDescription = null, tint = badgeFg, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Surface(shape = RoundedCornerShape(8.dp), color = badgeBg) {
                    Text(
                        text = "$statusText • $actionLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun StepExecutionAndLogSection(
    overlayStatusText: String,
    liveScreenMonitorActive: Boolean,
    verifiedClicksCount: Int,
    screenSnapshot: ScreenSnapshot,
    steps: List<PlannedStep>,
    capturedNotifications: List<CapturedNotification>,
    logs: List<ActivityLogEntry>,
    onClearNotifications: () -> Unit,
    onClearLogs: () -> Unit,
    onResetChats: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Live Screen Context & Multi-Step Queue
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Screen-Aware Execution Queue",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Overlay: $overlayStatusText • Verified Clicks: $verifiedClicksCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFD6D4FF)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = if (liveScreenMonitorActive) StatusEmerald else SponticCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${if (liveScreenMonitorActive) "[24/7 LIVE] " else ""}${screenSnapshot.summaryText.lines().firstOrNull().orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (liveScreenMonitorActive) StatusEmerald else SponticCyan
                            )
                        }
                    }
                }

                if (steps.isEmpty()) {
                    Text(
                        text = "No command steps queued yet. Run a voice or text command from Console or the Floating Overlay.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val completedCount = steps.count { it.status == StepStatus.DONE }
                    LinearProgressIndicator(
                        progress = { completedCount.toFloat() / steps.size.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(),
                        color = SponticCyan,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        steps.forEach { step ->
                            StepQueueRow(step = step)
                        }
                    }
                }
            }
        }

        // 2. Universal Notification Kundli Card
        Card(
            modifier = Modifier.fillMaxWidth(),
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
                    Text(
                        text = "Notification Kundli (${capturedNotifications.size})",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(
                        onClick = onClearNotifications,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_clear_kundli")
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear")
                    }
                }

                if (capturedNotifications.isEmpty()) {
                    Text(
                        text = "Incoming Phone Calls, SMS, WhatsApp, Instagram, Facebook & YouTube notifications captured by Notification Access appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        capturedNotifications.take(20).forEach { notif ->
                            NotificationKundliRow(notif = notif)
                        }
                    }
                }
            }
        }

        // 3. Live Activity Log Stream
        Card(
            modifier = Modifier.fillMaxWidth(),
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
                    Text(
                        text = "Live Activity Stream",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = onResetChats,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("btn_reset_chats"),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.btn_clear_history))
                        }
                        TextButton(
                            onClick = onClearLogs,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("btn_clear_logs")
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.btn_clear_logs))
                        }
                    }
                }

                if (logs.isEmpty()) {
                    Text(
                        text = "Wait states, retries, model fallbacks, and WhatsApp replies appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        logs.take(45).forEach { entry ->
                            ActivityLogRow(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationKundliRow(notif: CapturedNotification) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .border(1.dp, SponticIndigo.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(shape = RoundedCornerShape(6.dp), color = SponticIndigo.copy(alpha = 0.25f)) {
            Text(
                text = notif.category,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFD6D4FF),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${notif.appName} • ${notif.sender.ifBlank { notif.title }}",
                    style = MaterialTheme.typography.labelLarge,
                    color = SponticCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = notif.timestamp,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (notif.message.isNotBlank()) {
                Text(
                    text = notif.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StepQueueRow(step: PlannedStep) {
    val (accent, bg, icon, statusLabel) = when (step.status) {
        StepStatus.PENDING -> Quad(StatusAmber, StatusAmberBg, Icons.Filled.HourglassEmpty, "Pending")
        StepStatus.RUNNING -> Quad(SponticCyan, Color(0xFF0A3333), Icons.Filled.PlayCircle, "Running")
        StepStatus.DONE -> Quad(StatusEmerald, StatusEmeraldBg, Icons.Filled.CheckCircle, "Done")
        StepStatus.FAILED -> Quad(StatusCoral, StatusCoralBg, Icons.Filled.Error, "Failed")
        StepStatus.SKIPPED -> Quad(SponticIndigo, Color(0xFF242352), Icons.Filled.SkipNext, "Skipped")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "${step.index}. ${step.label}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (step.detail.isNotBlank()) {
                Text(
                    text = step.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Surface(shape = RoundedCornerShape(8.dp), color = bg) {
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun ActivityLogRow(entry: ActivityLogEntry) {
    val accent = when (entry.level) {
        LogLevel.INFO -> SponticCyan
        LogLevel.SUCCESS -> StatusEmerald
        LogLevel.WARNING -> StatusAmber
        LogLevel.ERROR -> StatusCoral
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f))
            .border(1.dp, accent.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(8.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = accent
                )
                Text(
                    text = entry.timestamp,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = entry.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
