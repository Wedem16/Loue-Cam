package com.example.ui.components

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
import androidx.compose.material.icons.outlined.UploadFile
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
    "Golden Hour" to "Transform the lighting into warm golden hour sunset glow while keeping subjects natural and detailed",
    "Studio Bokeh" to "Enhance subject sharpness and soften the background into creamy DSLR portrait bokeh",
    "35mm Film" to "Apply an authentic 35mm analog film color grade with rich contrast and subtle grain",
    "Cyberpunk Neon" to "Restyle the scene atmosphere with vibrant cyberpunk neon magenta and cyan reflections",
    "Clean Scene" to "Remove distracting background clutter and passersby while preserving the main subject cleanly",
    "Dramatic B&W" to "Convert to high-contrast Leica monochrome black and white photography with crisp tonal depth"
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
            editorViewModel.loadImageUri(targetUri, autoRunFromUpload = false)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            editorViewModel.loadImageUri(uri, autoRunFromUpload = true)
        }
    }

    val promptFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            editorViewModel.loadPromptFile(uri)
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
                                text = "GEMINI",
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
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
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
                            val badgeText = when {
                                successState == null -> "ORIGINAL"
                                state.showOriginalPreview || isHoldingCompare -> "ORIGINAL (HOLD/PEEK)"
                                else -> "AI EDITED"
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
                                .clickable {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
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
                                text = "Editing photo with Gemini...",
                                style = MaterialTheme.typography.titleSmall,
                                color = CrispOffWhite
                            )
                            Text(
                                text = "This may take 30–60 seconds",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedSlate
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

            // Prompt Header Row with Prompt File Uploader + Auto-Edit Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.uploadedPromptFileName != null) {
                        "Prompt: ${state.uploadedPromptFileName}"
                    } else {
                        "Edit Prompt"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.uploadedPromptFileName != null) StudioAmber else MutedSlate,
                    modifier = Modifier.weight(1f)
                )

                OutlinedButton(
                    onClick = {
                        promptFileLauncher.launch(arrayOf("text/*", "application/json"))
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("ai_editor_upload_prompt_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.UploadFile,
                        contentDescription = "Upload Prompt File",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Upload Prompt")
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

            // Auto-Edit on Upload toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GraphiteSurface)
                    .border(1.dp, SlateBorder, RoundedCornerShape(12.dp))
                    .clickable { editorViewModel.setAutoEditOnUpload(!state.autoEditOnUpload) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("ai_editor_auto_edit_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-edit on upload",
                        style = MaterialTheme.typography.labelLarge,
                        color = CrispOffWhite
                    )
                    Text(
                        text = "Automatically runs Gemini when uploading a prompt file or photo",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedSlate
                    )
                }
                Switch(
                    checked = state.autoEditOnUpload,
                    onCheckedChange = editorViewModel::setAutoEditOnUpload,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = CrispOffWhite,
                        checkedTrackColor = StudioAmber
                    )
                )
            }

            // Quick Edit Inspiration Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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

            // Primary Apply Edit CTA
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
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .testTag("ai_editor_apply_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (state.status is AiEditStatus.Loading) {
                        "Generating Edit..."
                    } else {
                        "Apply Gemini Edit"
                    },
                    style = MaterialTheme.typography.labelLarge
                )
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
