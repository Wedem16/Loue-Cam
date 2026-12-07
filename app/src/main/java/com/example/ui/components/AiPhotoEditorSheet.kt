package com.example.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ai.AiEditStatus
import com.example.ai.AiPhotoEditorViewModel
import com.example.ai.GeminiAdvisorUiState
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
import kotlinx.coroutines.launch

private val QuickEditPresets = listOf(
    "Natural Enhance" to com.example.ai.GeminiPhotoEnhancer.AUTO_ENHANCE_NATURAL_PROMPT,
    "Golden Hour" to "Transform the lighting into warm golden hour sunset glow while keeping subjects natural and detailed",
    "Studio Bokeh" to "Soften the background into creamy DSLR portrait bokeh while keeping natural edge detail",
    "35mm Film" to "Apply an authentic 35mm analog film color grade with balanced contrast and subtle grain",
    "Clean Scene" to "Remove distracting background clutter and passersby while preserving the main subject cleanly",
    "Dramatic B&W" to "Convert to Leica monochrome black and white photography with smooth tonal depth"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiPhotoEditorSheet(
    targetUri: Uri?,
    editorViewModel: AiPhotoEditorViewModel,
    onSaveEditedJpeg: (ByteArray, String, (Uri?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by editorViewModel.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var isSaving by remember { mutableStateOf(false) }
    var isHoldingCompare by remember { mutableStateOf(false) }

    LaunchedEffect(targetUri) {
        if (targetUri != null) {
            editorViewModel.loadImageUri(targetUri)
        }
    }

    val handlePickedUri: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            editorViewModel.loadImageUri(uri, forceReload = true)
        }
    }

    val fallbackGetContentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        handlePickedUri(uri)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        handlePickedUri(uri)
    }

    val launchPhotoPicker: () -> Unit = {
        try {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (_: ActivityNotFoundException) {
            fallbackGetContentLauncher.launch("image/*")
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("ai_photo_editor_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = StudioAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(R.string.ai_editor_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = CrispOffWhite
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(DeepAmberContainer)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "HONOR AI",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.ai_editor_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedSlate,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                OutlinedButton(
                    onClick = launchPhotoPicker,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("ai_editor_pick_photo_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Pick Photo")
                }
            }

            // Image Preview Viewport
            val successState = state.status as? AiEditStatus.Success
            val displayedBitmap: Bitmap? = when {
                successState != null && !state.showOriginalPreview && !isHoldingCompare ->
                    successState.editedBitmap
                else -> state.sourceBitmap
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianCanvas)
                    .border(
                        width = 1.dp,
                        color = if (successState != null) StudioAmber.copy(alpha = 0.65f) else SlateBorder,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .pointerInput(successState != null) {
                        if (successState != null) {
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
                when {
                    state.isLoadingSource -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(color = StudioAmber, modifier = Modifier.size(32.dp))
                            Text(
                                text = "Loading photo...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedSlate
                            )
                        }
                    }

                    displayedBitmap != null -> {
                        Image(
                            bitmap = displayedBitmap.asImageBitmap(),
                            contentDescription = if (successState != null && !state.showOriginalPreview && !isHoldingCompare) {
                                "AI Edited Photo"
                            } else {
                                "Original Photo"
                            },
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Top-left badge showing Original vs AI Edited
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xB310151B))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            val dimLabel = "${displayedBitmap.width}×${displayedBitmap.height}"
                            val badgeText = when {
                                successState == null -> "ORIGINAL · $dimLabel"
                                state.showOriginalPreview || isHoldingCompare -> "ORIGINAL (HOLD/PEEK)"
                                else -> "AI EDITED · $dimLabel"
                            }
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (successState != null && !state.showOriginalPreview && !isHoldingCompare) {
                                    StudioAmber
                                } else {
                                    CrispOffWhite
                                },
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    else -> {
                        Column(
                            modifier = Modifier
                                .clickable(onClick = launchPhotoPicker)
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = null,
                                tint = StudioAmber,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "No photo selected yet.\nCapture a photo or tap Pick Photo to edit with Gemini.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedSlate,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Loading scrim during Gemini synthesis
                if (state.status is AiEditStatus.Loading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC0D1014)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            CircularProgressIndicator(color = StudioAmber)
                            Text(
                                text = "Synthesizing with Gemini AI...",
                                style = MaterialTheme.typography.titleSmall,
                                color = CrispOffWhite
                            )
                            Text(
                                text = "Running Firebase AI Logic (App Check attested · 15–45s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedSlate,
                                textAlign = TextAlign.Center
                            )
                            TextButton(
                                onClick = { editorViewModel.cancelActiveEdit() },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Cancel", color = StudioAmber)
                            }
                        }
                    }
                }
            }

            // Before / After toggle & Result actions when edit succeeded
            if (successState != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Segmented Original vs Edited pill
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(GraphiteSurface)
                            .border(1.dp, SlateBorder, RoundedCornerShape(10.dp))
                            .padding(2.dp)
                    ) {
                        ComparePillButton(
                            label = "Original",
                            selected = state.showOriginalPreview,
                            onClick = { editorViewModel.setShowOriginalPreview(true) }
                        )
                        ComparePillButton(
                            label = "AI Edited",
                            selected = !state.showOriginalPreview,
                            onClick = { editorViewModel.setShowOriginalPreview(false) }
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    OutlinedButton(
                        onClick = { editorViewModel.promoteEditedAsSource() },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_editor_refine_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Edit Further")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            isSaving = true
                            scope.launch {
                                val bytes = editorViewModel.encodeBitmapToJpeg(successState.editedBitmap)
                                onSaveEditedJpeg(bytes, successState.promptUsed) { savedUri ->
                                    isSaving = false
                                    if (savedUri != null) {
                                        editorViewModel.markCurrentEditSaved()
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.hasSavedCurrentEdit) TelemetryEmerald else StudioAmber,
                            contentColor = ObsidianCanvas
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_editor_save_button")
                    ) {
                        Icon(
                            imageVector = if (state.hasSavedCurrentEdit) Icons.Outlined.Check else Icons.Outlined.SaveAlt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isSaving -> "Saving..."
                                state.hasSavedCurrentEdit -> "Saved to Gallery"
                                else -> "Save Copy"
                            }
                        )
                    }

                    OutlinedButton(
                        enabled = !isSaving,
                        onClick = {
                            scope.launch {
                                val bytes = editorViewModel.encodeBitmapToJpeg(successState.editedBitmap)
                                onSaveEditedJpeg(bytes, successState.promptUsed) { savedUri ->
                                    if (savedUri != null) {
                                        editorViewModel.markCurrentEditSaved()
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "image/jpeg"
                                            putExtra(Intent.EXTRA_STREAM, savedUri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(shareIntent, "Share AI Edited Photo")
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("ai_editor_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share AI Edited Photo",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share")
                    }
                }
            }

            // Error surface (transparent propagation — no fake fallbacks)
            val errorState = state.status as? AiEditStatus.Error
            if (errorState != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(RecordCrimson.copy(alpha = 0.16f))
                        .border(1.dp, RecordCrimson.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                        .testTag("ai_editor_error_banner")
                ) {
                    Text(
                        text = errorState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrispOffWhite
                    )
                }
            }

            // Custom Prompt Input Field
            OutlinedTextField(
                value = state.promptText,
                onValueChange = editorViewModel::updatePrompt,
                label = { Text("What do you want to edit?") },
                placeholder = {
                    Text(
                        text = stringResource(R.string.ai_editor_prompt_hint),
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                trailingIcon = {
                    if (state.promptText.isNotEmpty()) {
                        IconButton(onClick = { editorViewModel.updatePrompt("") }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear prompt",
                                tint = MutedSlate
                            )
                        }
                    }
                },
                minLines = 2,
                maxLines = 4,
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
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_editor_prompt_input")
            )

            // Quick Edit Inspiration Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(DeepAmberContainer)
                        .border(1.dp, StudioAmber, RoundedCornerShape(20.dp))
                        .clickable(
                            enabled = state.sourceBitmap != null &&
                                state.advisorState !is GeminiAdvisorUiState.Loading &&
                                state.advisorState !is GeminiAdvisorUiState.Streaming
                        ) { editorViewModel.analyzeSceneWithGemini() }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                        .testTag("ai_editor_analyze_scene_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (state.advisorState) {
                            is GeminiAdvisorUiState.Loading -> "Analyzing..."
                            is GeminiAdvisorUiState.Streaming -> "Streaming..."
                            else -> "Analyze Scene (Gemini)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioAmber,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                QuickEditPresets.forEach { (title, presetPrompt) ->
                    val selected = state.promptText == presetPrompt
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (selected) DeepAmberContainer else GraphiteSurface)
                            .border(
                                1.dp,
                                if (selected) StudioAmber else SlateBorder,
                                RoundedCornerShape(20.dp)
                            )
                            .clickable { editorViewModel.applyQuickPreset(presetPrompt) }
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                            .testTag("ai_preset_${title.lowercase().replace(' ', '_')}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) StudioAmber else CrispOffWhite
                        )
                    }
                }
            }

            // Gemini Scene Critique & Pro Advisor card (gemini-4-hydrogen -> gemini-3.5-flash-lite)
            when (val adv = state.advisorState) {
                is GeminiAdvisorUiState.Loading,
                is GeminiAdvisorUiState.Streaming -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GraphiteSurface)
                            .border(1.dp, StudioAmber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = StudioAmber,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        val detail = if (adv is GeminiAdvisorUiState.Streaming) {
                            "Streaming Gemini scene & Pro camera critique (${adv.partialChars} chars)..."
                        } else {
                            "Analyzing scene lighting & exposure with Gemini..."
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = CrispOffWhite
                        )
                    }
                }

                is GeminiAdvisorUiState.Success -> {
                    val critique = adv.critique
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GraphiteSurface)
                            .border(1.dp, TelemetryEmerald.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                            .testTag("gemini_scene_critique_card"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Gemini · ${critique.sceneLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = StudioAmber,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = critique.modelUsed,
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedSlate
                            )
                        }
                        if (critique.lightingAssessment.isNotBlank()) {
                            Text(
                                text = critique.lightingAssessment,
                                style = MaterialTheme.typography.bodySmall,
                                color = CrispOffWhite
                            )
                        }
                        if (critique.recommendedProSettings.isNotBlank()) {
                            Text(
                                text = "Pro Recommendation: ${critique.recommendedProSettings}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TelemetryEmerald
                            )
                        }
                        critique.tips.take(3).forEach { tip ->
                            Text(
                                text = "• $tip",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedSlate
                            )
                        }
                        if (critique.suggestedEditPrompt.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = { editorViewModel.applyQuickPreset(critique.suggestedEditPrompt) },
                                    modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                                ) {
                                    Text("Use Suggested Edit Prompt", color = StudioAmber)
                                }
                            }
                        }
                    }
                }

                is GeminiAdvisorUiState.Error -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(RecordCrimson.copy(alpha = 0.16f))
                            .border(1.dp, RecordCrimson.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                            .testTag("gemini_advisor_error_banner")
                    ) {
                        Text(
                            text = adv.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = CrispOffWhite
                        )
                    }
                }

                GeminiAdvisorUiState.Idle -> Unit
            }

            // Primary CTAs: Offline HONOR AI Enhance + Gemini Prompt Edit
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    enabled = state.sourceBitmap != null && state.status !is AiEditStatus.Loading,
                    onClick = { editorViewModel.applyHonorOfflineEnhancement() },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("ai_editor_honor_offline_button")
                ) {
                    Text(
                        text = "HONOR AI (Offline)",
                        style = MaterialTheme.typography.labelLarge,
                        color = StudioAmber,
                        maxLines = 1
                    )
                }

                Button(
                    enabled = state.sourceBitmap != null &&
                        state.promptText.isNotBlank() &&
                        state.status !is AiEditStatus.Loading,
                    onClick = { editorViewModel.applyEdit() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StudioAmber,
                        contentColor = ObsidianCanvas,
                        disabledContainerColor = GraphiteSurface,
                        disabledContentColor = MutedSlate
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("ai_editor_apply_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (state.status is AiEditStatus.Loading) {
                            "Working..."
                        } else {
                            "Gemini Edit"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ComparePillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) StudioAmber else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) ObsidianCanvas else CrispOffWhite,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
