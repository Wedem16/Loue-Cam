package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.R
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraUiState
import com.example.camera.model.CapturedMediaItem
import com.example.camera.model.EnhancementStatus
import com.example.camera.processing.MlKitProcessors
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.DeepAmberContainer
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SettingsCardSurface
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareDiagnosticsSheet(
    uiState: CameraUiState,
    onSelectCamera: (CameraDeviceInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("hardware_diagnostics_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Camera2 Hardware Probe",
                        style = MaterialTheme.typography.titleLarge,
                        color = CrispOffWhite,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            val report = buildHardwareDiagnosticsReport(uiState)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Optic 600 Camera2 Report", report))
                            Toast.makeText(context, "Hardware report copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("diag_copy_report_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Copy hardware report",
                            tint = StudioAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy", color = StudioAmber)
                    }
                }
                Text(
                    text = stringResource(R.string.stabilization_disclaimer),
                    style = MaterialTheme.typography.labelMedium,
                    color = StudioAmber,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (uiState.probedCameras.isEmpty()) {
                item {
                    Text(
                        text = "No Camera2 devices reported by CameraManager on this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedSlate
                    )
                }
            } else {
                items(uiState.probedCameras, key = { it.cameraId }) { cam ->
                    val isActive = cam.cameraId == uiState.activeCamera?.cameraId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isActive) DeepAmberContainer.copy(alpha = 0.45f) else GraphiteSurface)
                            .border(
                                1.dp,
                                if (isActive) StudioAmber else SlateBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                onSelectCamera(cam)
                                onDismiss()
                            }
                            .padding(14.dp)
                            .testTag("diag_camera_${cam.cameraId}"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Camera ID ${cam.cameraId} · ${cam.facing.label}",
                                style = MaterialTheme.typography.titleMedium,
                                color = CrispOffWhite
                            )
                            Text(
                                text = cam.hardwareLevel.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (cam.isLevel3Supported) TelemetryEmerald else StudioAmber
                            )
                        }

                        Text(
                            text = "${cam.referenceSpec.marketingLabel} · ${cam.referenceSpec.sensorFormat} · ${cam.referenceSpec.apertureLabel} · ${cam.referenceSpec.equivalentFocalMm}mm eq.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedSlate
                        )

                        val binnedStr = cam.binnedPhotoSize?.let { "${it.width}×${it.height}" } ?: "N/A"
                        val fullStr = cam.fullResPhotoSize?.let { "${it.width}×${it.height}" } ?: "Not reported"
                        Text(
                            text = "Probed Output: ${String.format(Locale.US, "%.1f", cam.reportedMegapixels)} MP | Default: $binnedStr | Full-Res: $fullStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = CrispOffWhite
                        )

                        val fovStr = if (cam.horizontalViewAngleDeg != null && cam.verticalViewAngleDeg != null) {
                            String.format(Locale.US, "%.1f° × %.1f°", cam.horizontalViewAngleDeg, cam.verticalViewAngleDeg)
                        } else {
                            "N/A"
                        }
                        val isoStr = cam.isoRange?.let { "${it.lower}–${it.upper}" } ?: "Auto"
                        val expStr = cam.exposureTimeRangeNs?.let {
                            "${it.lower / 1_000}µs–${it.upper / 1_000_000}ms"
                        } ?: "Auto"
                        val evStr = "${cam.exposureCompRange.lower}..+${cam.exposureCompRange.upper}"
                        Text(
                            text = "FOV: $fovStr · ISO: $isoStr · Shutter: $expStr · EV: $evStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = CrispOffWhite
                        )

                        Text(
                            text = "Face Detect: ${if (cam.supportsFaceDetection) "Yes (max ${cam.maxFaceCount})" else "No"} · Tonemap: ${cam.tonemapMaxCurvePoints} pts · OIS: ${if (cam.hasOisHardwareReported) "Yes" else "No"} · Video Stab: ${if (cam.availableVideoStabilizationModes.any { it != 0 }) "Yes" else "No"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TelemetryEmerald
                        )

                        Text(
                            text = "Modes — Scene: ${cam.availableSceneModes.size} · WB: ${cam.availableAwbModes.size} · AF: ${cam.availableAfModes.size} · AE/Flash: ${cam.availableAeModes.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MutedSlate
                        )

                        Text(
                            text = "RAW DNG: ${if (cam.supportsRawDng) "Supported" else "No"} · 10-bit HDR/Dolby: ${if (cam.supportsTenBitHdrVideo) "Supported" else "HEVC Fallback"} · Dual-Cam: ${if (cam.supportsConcurrentDualCamera) "Yes" else "Single"} · Flash: ${if (cam.hasFlash) "Rear Yes" else "No"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MutedSlate
                        )

                        val fpsStr = cam.supportedAeFpsRanges.joinToString(", ") { "[${it.lower}-${it.upper}]" }
                        Text(
                            text = "AE FPS Ranges: ${fpsStr.ifEmpty { "None" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MutedSlate
                        )

                        val videoFpsCaps = cam.supportedVideoFpsBySize.entries.joinToString(" | ") { (sz, fpsList) ->
                            "$sz -> max ${fpsList.maxOrNull() ?: 30}fps"
                        }
                        if (videoFpsCaps.isNotEmpty()) {
                            Text(
                                text = "Verified Video Caps: $videoFpsCaps",
                                style = MaterialTheme.typography.labelSmall,
                                color = TelemetryEmerald
                            )
                        }

                        val hsStr = cam.supportedHighSpeedProfiles.joinToString(", ") { it.label }
                        Text(
                            text = "Constrained High-Speed: ${hsStr.ifEmpty { "Unsupported" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (cam.supportsConstrainedHighSpeed) TelemetryEmerald else MutedSlate
                        )
                    }
                }
            }
        }
    }
}

private fun buildHardwareDiagnosticsReport(uiState: CameraUiState): String {
    val sb = StringBuilder()
    sb.appendLine("Optic 600 Camera2 Hardware Report")
    sb.appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (API ${android.os.Build.VERSION.SDK_INT})")
    sb.appendLine("Total Cameras: ${uiState.probedCameras.size}")
    uiState.probedCameras.forEach { cam ->
        sb.appendLine("--- Camera ID ${cam.cameraId} (${cam.facing.label}, ${cam.hardwareLevel.label}) ---")
        sb.appendLine("View Angle: ${cam.horizontalViewAngleDeg?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"} x ${cam.verticalViewAngleDeg?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"} deg")
        sb.appendLine("ISO Range: ${cam.isoRange?.let { "${it.lower}..${it.upper}" } ?: "N/A"} | Exposure ns: ${cam.exposureTimeRangeNs?.let { "${it.lower}..${it.upper}" } ?: "N/A"}")
        sb.appendLine("EV Range: ${cam.exposureCompRange.lower}..${cam.exposureCompRange.upper} | Tonemap Max Points: ${cam.tonemapMaxCurvePoints}")
        sb.appendLine("Face Detection: ${cam.supportsFaceDetection} (max ${cam.maxFaceCount}) | RAW: ${cam.supportsRawDng} | OIS: ${cam.hasOisHardwareReported}")
        sb.appendLine("Scene Modes: ${cam.availableSceneModes.size} | AWB Modes: ${cam.availableAwbModes.size} | AF Modes: ${cam.availableAfModes.size} | AE Modes: ${cam.availableAeModes.size}")
        sb.appendLine("Video Sizes: ${cam.supportedVideoSizes.take(12).joinToString { "${it.width}x${it.height}" }}")
    }
    return sb.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickPreviewSheet(
    uiState: CameraUiState,
    onEnhanceOffline: (Uri, (CapturedMediaItem?) -> Unit) -> Unit = { _, cb -> cb(null) },
    onRetryCloudEnhancement: (String) -> Unit = {},
    onOpenAiEditor: (Uri?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedItem by remember(uiState.latestMedia) { mutableStateOf(uiState.latestMedia) }
    var pickedExternalUri by remember { mutableStateOf<Uri?>(null) }
    var showBeforeOriginal by remember { mutableStateOf(false) }
    var isHoldingCompare by remember { mutableStateOf(false) }
    var isEnhancingOffline by remember { mutableStateOf(false) }
    var isScanningOcr by remember { mutableStateOf(false) }
    var extractedOcrText by remember { mutableStateOf<String?>(null) }
    var ocrError by remember { mutableStateOf<String?>(null) }

    val handlePickedUri: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            pickedExternalUri = uri
            showBeforeOriginal = false
        }
    }

    val fallbackPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        handlePickedUri(uri)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        handlePickedUri(uri)
    }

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
                .testTag("quick_preview_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Quick Capture Preview",
                    style = MaterialTheme.typography.titleLarge,
                    color = CrispOffWhite
                )
                selectedItem?.let {
                    Text(
                        text = it.kind.badge,
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioAmber
                    )
                }
            }

            val activeItem = if (pickedExternalUri == null) selectedItem else null
            val beforeOriginalUri = activeItem?.pairedOriginalUri
            val hasBeforeAfter = beforeOriginalUri != null
            val afterAiLabel = if (activeItem?.aiEnhancementSummary?.contains("Night Sky", ignoreCase = true) == true) {
                "NIGHT SKY AI"
            } else {
                "HONOR AI"
            }
            val showingOriginalNow = hasBeforeAfter && (showBeforeOriginal || isHoldingCompare)
            val previewUri = when {
                pickedExternalUri != null -> pickedExternalUri
                showingOriginalNow -> beforeOriginalUri
                else -> selectedItem?.uri
            }
            val actionSourceUri = pickedExternalUri ?: selectedItem?.uri
            val pickedMimeType = remember(pickedExternalUri) {
                pickedExternalUri?.let { uri ->
                    runCatching { context.contentResolver.getType(uri) }.getOrNull()
                }
            }
            val isVideoPreview = if (pickedExternalUri != null) {
                pickedMimeType?.startsWith("video/") == true
            } else {
                selectedItem?.isVideo == true
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianCanvas)
                    .border(
                        1.dp,
                        if (hasBeforeAfter && !showingOriginalNow) StudioAmber.copy(alpha = 0.65f) else SlateBorder,
                        RoundedCornerShape(16.dp)
                    )
                    .pointerInput(hasBeforeAfter) {
                        if (hasBeforeAfter) {
                            detectTapGestures(
                                onPress = {
                                    isHoldingCompare = true
                                    tryAwaitRelease()
                                    isHoldingCompare = false
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (previewUri != null) {
                    if (pickedExternalUri == null && selectedItem?.isRawVideoSequence == true) {
                        CinemaDngRawVideoPlayer(
                            previewStreamPath = selectedItem!!.rawPreviewStreamPath!!,
                            sequenceFolderName = selectedItem!!.rawSequenceFolderName ?: selectedItem!!.fileName,
                            audioUri = selectedItem!!.rawAudioUri,
                            fps = selectedItem!!.rawFps,
                            totalDngFrames = selectedItem!!.rawFrameCount,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (isVideoPreview) {
                        InlineMedia3VideoPlayer(
                            uri = previewUri,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("quick_preview_video_player")
                        )
                    } else {
                        AsyncImage(
                            model = previewUri,
                            contentDescription = stringResource(R.string.cd_gallery_preview),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (hasBeforeAfter) {
                            Text(
                                text = if (showingOriginalNow) "BEFORE · ORIGINAL" else "AFTER · $afterAiLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (showingOriginalNow) CrispOffWhite else StudioAmber,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(10.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xB810151B))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("preview_before_after_badge")
                            )
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = null,
                            tint = MutedSlate,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "Capture a photo, DNG RAW, or video to preview here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedSlate
                        )
                    }
                }
            }

            if (hasBeforeAfter) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(GraphiteSurface)
                            .border(1.dp, SlateBorder, RoundedCornerShape(10.dp))
                            .padding(2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (showBeforeOriginal) StudioAmber else Color.Transparent)
                                .clickable { showBeforeOriginal = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("preview_toggle_before")
                        ) {
                            Text(
                                text = "Before",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (showBeforeOriginal) ObsidianCanvas else CrispOffWhite,
                                fontWeight = if (showBeforeOriginal) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (!showBeforeOriginal) StudioAmber else Color.Transparent)
                                .clickable { showBeforeOriginal = false }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("preview_toggle_after")
                        ) {
                            Text(
                                text = "After · $afterAiLabel",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (!showBeforeOriginal) ObsidianCanvas else CrispOffWhite,
                                fontWeight = if (!showBeforeOriginal) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                    Text(
                        text = "Hold photo to peek Original",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSlate
                    )
                }
            }

            if (pickedExternalUri == null && selectedItem != null) {
                val aiDetail = selectedItem!!.aiEnhancementSummary?.let { "\n$it" } ?: ""
                Text(
                    text = "${selectedItem!!.fileName}\n${selectedItem!!.metadataSummary}$aiDetail",
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedSlate
                )
                val matchingJob = uiState.enhancementJobs.firstOrNull {
                    it.originalUri == selectedItem!!.uri.toString() ||
                        it.enhancedUri == selectedItem!!.uri.toString()
                }
                if (matchingJob != null) {
                    val jobColor = when (matchingJob.status) {
                        EnhancementStatus.ENHANCED -> TelemetryEmerald
                        EnhancementStatus.PROCESSING -> StudioAmber
                        EnhancementStatus.FAILED -> com.example.ui.theme.RecordCrimson
                        EnhancementStatus.QUEUED -> MutedSlate
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(GraphiteSurface)
                            .border(1.dp, jobColor.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cloud AI Status: ${matchingJob.status.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = jobColor,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("preview_cloud_status_label")
                        )
                        if (matchingJob.status == EnhancementStatus.FAILED ||
                            matchingJob.status == EnhancementStatus.QUEUED
                        ) {
                            Text(
                                text = "Retry",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable { onRetryCloudEnhancement(matchingJob.id) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("preview_retry_cloud_button")
                            )
                        }
                    }
                }
            }

            if (uiState.capturedHistory.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.capturedHistory, key = { "${it.uri}_${it.timestampMs}" }) { item ->
                        val active = item.uri == selectedItem?.uri && pickedExternalUri == null
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(GraphiteSurface)
                                .border(
                                    1.5.dp,
                                    if (active) StudioAmber else SlateBorder,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    pickedExternalUri = null
                                    showBeforeOriginal = false
                                    selectedItem = item
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (item.isVideo) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    tint = StudioAmber
                                )
                            } else {
                                AsyncImage(
                                    model = item.uri,
                                    contentDescription = item.fileName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize()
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
                    onClick = {
                        try {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        } catch (_: android.content.ActivityNotFoundException) {
                            fallbackPickerLauncher.launch("image/*")
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("photo_picker_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Picker", maxLines = 1)
                }

                if (!isVideoPreview && actionSourceUri != null) {
                    OutlinedButton(
                        enabled = !isEnhancingOffline,
                        onClick = {
                            isEnhancingOffline = true
                            onEnhanceOffline(actionSourceUri) { enhancedItem ->
                                isEnhancingOffline = false
                                if (enhancedItem != null) {
                                    pickedExternalUri = null
                                    showBeforeOriginal = false
                                    selectedItem = enhancedItem
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("preview_honor_ai_enhance_button")
                    ) {
                        if (isEnhancingOffline) {
                            CircularProgressIndicator(
                                color = StudioAmber,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                        } else {
                            Text("HONOR AI", color = StudioAmber, maxLines = 1)
                        }
                    }

                    OutlinedButton(
                        enabled = !isScanningOcr,
                        onClick = {
                            isScanningOcr = true
                            ocrError = null
                            extractedOcrText = null
                            scope.launch {
                                val res = MlKitProcessors.extractDocumentText(context, actionSourceUri)
                                isScanningOcr = false
                                res.onSuccess { extractedOcrText = it }
                                    .onFailure { ocrError = it.localizedMessage ?: "No text detected" }
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("preview_ocr_scan_button")
                    ) {
                        if (isScanningOcr) {
                            CircularProgressIndicator(
                                color = StudioAmber,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.DocumentScanner,
                                contentDescription = "Scan OCR Text",
                                tint = StudioAmber,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Button(
                        onClick = { onOpenAiEditor(actionSourceUri) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DeepAmberContainer,
                            contentColor = StudioAmber
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("preview_ai_edit_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = stringResource(R.string.cd_ai_photo_editor),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (previewUri != null) {
                    Button(
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = pickedMimeType ?: if (isVideoPreview) "video/mp4" else "image/*"
                                putExtra(Intent.EXTRA_STREAM, previewUri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share Capture"))
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StudioAmber,
                            contentColor = ObsidianCanvas
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("share_capture_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share capture",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (ocrError != null) {
                Text(
                    text = ocrError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioAmber
                )
            }

            if (!extractedOcrText.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(GraphiteSurface)
                        .border(1.dp, StudioAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recognized Text (ML Kit OCR)",
                            style = MaterialTheme.typography.labelMedium,
                            color = StudioAmber
                        )
                        TextButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Optic 600 OCR", extractedOcrText))
                                Toast.makeText(context, "Copied text to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "Copy OCR text",
                                tint = StudioAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text("Copy", color = StudioAmber)
                        }
                    }
                    Text(
                        text = extractedOcrText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrispOffWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 110.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("ocr_result_text")
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineMedia3VideoPlayer(
    uri: Uri,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = ExoPlayer.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
            }
        },
        update = { view ->
            if (view.player !== player) {
                view.player = player
            }
        },
        modifier = modifier
    )
}
