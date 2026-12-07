package com.example.ui.components

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camera.cloud.CloudBackendClient
import com.example.camera.model.EnhancementJobRecord
import com.example.camera.model.EnhancementStatus
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.DeepAmberContainer
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.SettingsCardSurface
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald

@Composable
fun CloudAiConsentDialog(
    pendingFileName: String?,
    backendUrl: String,
    onAllowCloudAi: () -> Unit,
    onUseOfflineOnly: () -> Unit,
    onDisableAutoAi: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        titleContentColor = CrispOffWhite,
        textContentColor = MutedSlate,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = StudioAmber,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = "Automatic AI Photo Enhancement",
                style = MaterialTheme.typography.titleLarge,
                color = CrispOffWhite
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!pendingFileName.isNullOrBlank()) {
                    Text(
                        text = "Original photo \"$pendingFileName\" is saved safely on your device.",
                        style = MaterialTheme.typography.labelMedium,
                        color = TelemetryEmerald
                    )
                }

                Text(
                    text = "Before Optic 600 uploads photos automatically in the background, please review how your photos are handled:",
                    style = MaterialTheme.typography.bodySmall,
                    color = CrispOffWhite
                )

                DisclosureBullet(
                    title = "HTTPS Upload & Natural Enhancement",
                    body = "A temporary compressed copy is sent via encrypted HTTPS to your configured AI backend to refine clarity, lighting, noise, hot pixels, and dark night skies while preserving facial identity, skin texture, and real stars."
                )
                DisclosureBullet(
                    title = "Immediate Server Deletion",
                    body = "Temporary server-side copies are used solely to generate the enhanced image and deleted immediately after processing finishes (with a 60s safety sweep ceiling)."
                )
                DisclosureBullet(
                    title = "Originals Always Protected",
                    body = "Enhanced results save as separate gallery copies. If offline or enhancement fails, your original stays untouched and WorkManager retries automatically once connected."
                )

                val endpointHint = if (CloudBackendClient.isValidHttpsBackendUrl(backendUrl)) {
                    "Configured custom HTTPS server: $backendUrl"
                } else {
                    "Active cloud engine: Firebase AI Logic (Gemini API · App Check protected, zero API keys in APK). Optional custom HTTPS URL can also be set in Settings."
                }
                Text(
                    text = endpointHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioAmber
                )
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = onAllowCloudAi,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioAmber,
                        contentColor = ObsidianCanvas
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("consent_allow_cloud_button")
                ) {
                    Text("Allow Cloud Auto-AI")
                }
                OutlinedButton(
                    onClick = onUseOfflineOnly,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("consent_offline_only_button")
                ) {
                    Text("Use On-Device AI Only (No Upload)", color = CrispOffWhite)
                }
                TextButton(
                    onClick = onDisableAutoAi,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("consent_disable_auto_ai_button")
                ) {
                    Text("Disable Automatic AI Enhancement", color = MutedSlate)
                }
            }
        }
    )
}

@Composable
private fun DisclosureBullet(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(GraphiteSurface)
            .border(1.dp, SlateBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = StudioAmber,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MutedSlate,
            lineHeight = 16.sp
        )
    }
}

@Composable
fun BackendUrlConfigDialog(
    initialUrl: String,
    onSave: (String) -> Boolean,
    onDismiss: () -> Unit
) {
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        titleContentColor = CrispOffWhite,
        textContentColor = MutedSlate,
        title = { Text("HTTPS AI Backend URL") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter the base HTTPS URL of your self-hosted AI backend (API keys remain safely on your server, never in this APK).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedSlate
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        validationError = null
                    },
                    label = { Text("HTTPS Server URL") },
                    placeholder = { Text("https://cam-ai.yourdomain.com") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = CrispOffWhite,
                        unfocusedTextColor = CrispOffWhite,
                        focusedBorderColor = StudioAmber,
                        unfocusedBorderColor = SlateBorder,
                        focusedLabelColor = StudioAmber,
                        unfocusedLabelColor = MutedSlate,
                        cursorColor = StudioAmber,
                        focusedContainerColor = GraphiteSurface,
                        unfocusedContainerColor = GraphiteSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backend_url_input")
                )
                if (validationError != null) {
                    Text(
                        text = validationError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = RecordCrimson
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = urlInput.trim()
                    if (trimmed.isNotEmpty() && !CloudBackendClient.isValidHttpsBackendUrl(trimmed)) {
                        validationError = "Must be a valid https:// URL without spaces or embedded credentials."
                        return@Button
                    }
                    if (onSave(trimmed)) {
                        onDismiss()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioAmber,
                    contentColor = ObsidianCanvas
                ),
                modifier = Modifier.testTag("backend_url_save_button")
            ) {
                Text("Save URL")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = MutedSlate)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnhancementQueueSheet(
    jobs: List<EnhancementJobRecord>,
    onRetryJob: (String) -> Unit,
    onPreviewEnhancedUri: (Uri) -> Unit,
    onClearCompleted: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("enhancement_queue_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = StudioAmber
                    )
                    Text(
                        text = "AI Enhancement Queue",
                        style = MaterialTheme.typography.titleLarge,
                        color = CrispOffWhite
                    )
                }
                if (jobs.any { it.status == EnhancementStatus.ENHANCED || it.status == EnhancementStatus.FAILED }) {
                    TextButton(onClick = onClearCompleted) {
                        Text("Clear Done", color = StudioAmber)
                    }
                }
            }

            Text(
                text = "Background WorkManager uploads run only over HTTPS after consent. Originals always stay preserved on device.",
                style = MaterialTheme.typography.bodySmall,
                color = MutedSlate
            )

            if (jobs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GraphiteSurface)
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No queued cloud AI enhancements yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedSlate
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(jobs, key = { it.id }) { job ->
                        EnhancementJobRow(
                            job = job,
                            onRetry = { onRetryJob(job.id) },
                            onPreview = {
                                job.enhancedUri?.let { uriStr ->
                                    runCatching { Uri.parse(uriStr) }.getOrNull()?.let(onPreviewEnhancedUri)
                                }
                            }
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    onDismiss()
                    onOpenSettings()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Configure HTTPS Backend & Consent in Settings", color = CrispOffWhite)
            }
        }
    }
}

@Composable
private fun EnhancementJobRow(
    job: EnhancementJobRecord,
    onRetry: () -> Unit,
    onPreview: () -> Unit
) {
    val statusColor = when (job.status) {
        EnhancementStatus.QUEUED -> MutedSlate
        EnhancementStatus.PROCESSING -> StudioAmber
        EnhancementStatus.ENHANCED -> TelemetryEmerald
        EnhancementStatus.FAILED -> RecordCrimson
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(GraphiteSurface)
            .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .clickable(enabled = job.status == EnhancementStatus.ENHANCED && job.enhancedUri != null) {
                onPreview()
            }
            .padding(12.dp)
            .testTag("queue_job_${job.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (job.status) {
            EnhancementStatus.PROCESSING -> {
                CircularProgressIndicator(
                    color = StudioAmber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp)
                )
            }
            EnhancementStatus.ENHANCED -> {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = "Enhanced",
                    tint = TelemetryEmerald,
                    modifier = Modifier.size(22.dp)
                )
            }
            EnhancementStatus.FAILED -> {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = "Failed",
                    tint = RecordCrimson,
                    modifier = Modifier.size(22.dp)
                )
            }
            EnhancementStatus.QUEUED -> {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = "Queued",
                    tint = MutedSlate,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = job.status.label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "· ${job.modeLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedSlate
                )
            }
            Text(
                text = job.enhancedFileName ?: job.originalFileName,
                style = MaterialTheme.typography.bodySmall,
                color = CrispOffWhite,
                maxLines = 1
            )
            val detail = job.errorMessage ?: job.summary
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (job.status == EnhancementStatus.FAILED) RecordCrimson.copy(alpha = 0.9f) else MutedSlate,
                    maxLines = 2
                )
            }
        }

        if (job.status == EnhancementStatus.FAILED || job.status == EnhancementStatus.QUEUED) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "Retry enhancement",
                    tint = StudioAmber,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Retry", color = StudioAmber)
            }
        }
    }
}

@Composable
fun AiEnhancementStatusPill(
    jobs: List<EnhancementJobRecord>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latest = jobs.firstOrNull {
        it.status == EnhancementStatus.PROCESSING || it.status == EnhancementStatus.QUEUED
    } ?: jobs.firstOrNull() ?: return

    val (bgColor, borderColor, textColor, label) = when (latest.status) {
        EnhancementStatus.PROCESSING -> Quadruple(
            DeepAmberContainer.copy(alpha = 0.92f),
            StudioAmber,
            StudioAmber,
            "AI: Processing..."
        )
        EnhancementStatus.QUEUED -> Quadruple(
            Color(0xC81C1C22),
            MutedSlate,
            CrispOffWhite,
            if (latest.attemptCount > 0) "AI: Waiting Network (Retry)" else "AI: Queued"
        )
        EnhancementStatus.ENHANCED -> Quadruple(
            Color(0xC812261E),
            TelemetryEmerald,
            TelemetryEmerald,
            "AI: Enhanced"
        )
        EnhancementStatus.FAILED -> Quadruple(
            Color(0xC82E1216),
            RecordCrimson,
            CrispOffWhite,
            "AI: Failed · Tap"
        )
    }

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(1.dp, borderColor.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("ai_status_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (latest.status == EnhancementStatus.PROCESSING) {
            CircularProgressIndicator(
                color = StudioAmber,
                strokeWidth = 2.dp,
                modifier = Modifier.size(13.dp)
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.CloudQueue,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
