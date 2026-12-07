package com.example.ai

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AiEditStatus {
    data object Idle : AiEditStatus
    data class Loading(val prompt: String) : AiEditStatus
    data class Success(val editedBitmap: Bitmap, val promptUsed: String) : AiEditStatus
    data class Error(val message: String) : AiEditStatus
}

data class AiPhotoEditorState(
    val sourceUri: Uri? = null,
    val sourceBitmap: Bitmap? = null,
    val isLoadingSource: Boolean = false,
    val promptText: String = "",
    val status: AiEditStatus = AiEditStatus.Idle,
    val advisorState: GeminiAdvisorUiState = GeminiAdvisorUiState.Idle,
    val showOriginalPreview: Boolean = false,
    val hasSavedCurrentEdit: Boolean = false
)

class AiPhotoEditorViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(AiPhotoEditorState())
    val state: StateFlow<AiPhotoEditorState> = _state.asStateFlow()

    private var activeEditJob: Job? = null
    private var activeLoadJob: Job? = null
    private var activeAdvisorJob: Job? = null

    fun loadImageUri(uri: Uri?, forceReload: Boolean = false) {
        if (uri == null) {
            activeEditJob?.cancel()
            activeLoadJob?.cancel()
            activeAdvisorJob?.cancel()
            _state.update {
                it.copy(
                    sourceUri = null,
                    sourceBitmap = null,
                    isLoadingSource = false,
                    status = AiEditStatus.Idle,
                    advisorState = GeminiAdvisorUiState.Idle,
                    showOriginalPreview = false,
                    hasSavedCurrentEdit = false
                )
            }
            return
        }
        if (!forceReload && uri == _state.value.sourceUri && _state.value.sourceBitmap != null) {
            return
        }

        activeEditJob?.cancel()
        activeLoadJob?.cancel()
        activeAdvisorJob?.cancel()
        _state.update {
            it.copy(
                sourceUri = uri,
                sourceBitmap = if (uri == it.sourceUri) it.sourceBitmap else null,
                isLoadingSource = true,
                status = AiEditStatus.Idle,
                advisorState = GeminiAdvisorUiState.Idle,
                showOriginalPreview = false,
                hasSavedCurrentEdit = false
            )
        }

        activeLoadJob = viewModelScope.launch {
            val decoded = GeminiPhotoEnhancer.decodeScaledOrientedBitmap(getApplication(), uri)
            if (_state.value.sourceUri != uri) return@launch
            if (decoded != null) {
                _state.update {
                    it.copy(
                        sourceBitmap = decoded,
                        isLoadingSource = false,
                        status = AiEditStatus.Idle
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        sourceBitmap = null,
                        isLoadingSource = false,
                        status = AiEditStatus.Error(
                            "Unable to open this photo. Select a JPEG, PNG, WebP, or HEIC image."
                        )
                    )
                }
            }
        }
    }

    fun updatePrompt(text: String) {
        _state.update { it.copy(promptText = text) }
    }

    fun applyQuickPreset(presetPrompt: String) {
        _state.update { it.copy(promptText = presetPrompt) }
    }

    fun setShowOriginalPreview(showOriginal: Boolean) {
        _state.update { it.copy(showOriginalPreview = showOriginal) }
    }

    fun applyEdit() {
        val current = _state.value
        val inputBitmap = current.sourceBitmap
        val prompt = current.promptText.trim()

        if (inputBitmap == null) {
            _state.update {
                it.copy(status = AiEditStatus.Error("Select or capture a photo first before applying an edit."))
            }
            return
        }
        if (prompt.isEmpty()) {
            _state.update {
                it.copy(status = AiEditStatus.Error("Enter a prompt describing how you want to edit this photo."))
            }
            return
        }

        activeEditJob?.cancel()
        activeEditJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    status = AiEditStatus.Loading(prompt),
                    showOriginalPreview = false,
                    hasSavedCurrentEdit = false
                )
            }

            val result = GeminiPhotoEnhancer.editBitmapWithGemini(
                context = getApplication(),
                inputBitmap = inputBitmap,
                prompt = prompt
            )
            result.onSuccess { editedBitmap ->
                _state.update {
                    it.copy(
                        status = AiEditStatus.Success(
                            editedBitmap = editedBitmap,
                            promptUsed = prompt
                        ),
                        showOriginalPreview = false,
                        hasSavedCurrentEdit = false
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        status = AiEditStatus.Error(
                            err.localizedMessage ?: "AI photo editing failed."
                        )
                    )
                }
            }
        }
    }

    fun applyHonorOfflineEnhancement() {
        val inputBitmap = _state.value.sourceBitmap ?: run {
            _state.update {
                it.copy(status = AiEditStatus.Error("Select or capture a photo first before enhancing."))
            }
            return
        }
        activeEditJob?.cancel()
        activeEditJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    status = AiEditStatus.Loading("HONOR 600 AI Engine (Offline ONNX)"),
                    showOriginalPreview = false,
                    hasSavedCurrentEdit = false
                )
            }
            val res = com.example.camera.ai.HonorAiEnhancementEngine.enhancePhoto(
                context = getApplication(),
                sourceBitmap = inputBitmap
            )
            res.onSuccess { enhanced ->
                _state.update {
                    it.copy(
                        status = AiEditStatus.Success(
                            editedBitmap = enhanced.bitmap,
                            promptUsed = enhanced.summary
                        ),
                        showOriginalPreview = false,
                        hasSavedCurrentEdit = false
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        status = AiEditStatus.Error(
                            err.localizedMessage ?: "Offline HONOR AI enhancement failed."
                        )
                    )
                }
            }
        }
    }

    fun analyzeSceneWithGemini() {
        val inputBitmap = _state.value.sourceBitmap ?: run {
            _state.update {
                it.copy(advisorState = GeminiAdvisorUiState.Error("Select or capture a photo first before analyzing."))
            }
            return
        }
        activeAdvisorJob?.cancel()
        activeAdvisorJob = viewModelScope.launch {
            _state.update { it.copy(advisorState = GeminiAdvisorUiState.Loading) }
            val result = GeminiSceneAdvisor.analyzePhoto(inputBitmap) { chars ->
                _state.update { it.copy(advisorState = GeminiAdvisorUiState.Streaming(chars)) }
            }
            result.onSuccess { critique ->
                _state.update { it.copy(advisorState = GeminiAdvisorUiState.Success(critique)) }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        advisorState = GeminiAdvisorUiState.Error(
                            err.localizedMessage ?: "Gemini scene analysis failed."
                        )
                    )
                }
            }
        }
    }

    fun cancelActiveEdit() {
        activeEditJob?.cancel()
        activeEditJob = null
        _state.update {
            if (it.status is AiEditStatus.Loading) {
                it.copy(status = AiEditStatus.Idle)
            } else {
                it
            }
        }
    }

    fun promoteEditedAsSource() {
        val success = _state.value.status as? AiEditStatus.Success ?: return
        val scaled = GeminiPhotoEnhancer.scaleDownIfNeeded(
            bitmap = success.editedBitmap,
            maxEdge = GeminiPhotoEnhancer.MAX_INPUT_EDGE_PX,
            recycleSource = false
        )
        _state.update {
            it.copy(
                sourceBitmap = scaled,
                status = AiEditStatus.Idle,
                promptText = "",
                showOriginalPreview = false,
                hasSavedCurrentEdit = false
            )
        }
    }

    fun markCurrentEditSaved() {
        _state.update { it.copy(hasSavedCurrentEdit = true) }
    }

    suspend fun encodeBitmapToJpeg(bitmap: Bitmap): ByteArray {
        return GeminiPhotoEnhancer.encodeBitmap(bitmap).first
    }
}
