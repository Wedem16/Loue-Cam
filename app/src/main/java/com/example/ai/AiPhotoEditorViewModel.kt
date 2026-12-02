package com.example.ai

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.json.JSONObject
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.math.max

private const val TAG = "AiPhotoEditorVM"
private const val MAX_INPUT_EDGE_PX = 1536
private const val AI_TIMEOUT_MS = 60_000L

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
    val uploadedPromptFileName: String? = null,
    val autoEditOnUpload: Boolean = true,
    val status: AiEditStatus = AiEditStatus.Idle,
    val showOriginalPreview: Boolean = false,
    val hasSavedCurrentEdit: Boolean = false
)

class AiPhotoEditorViewModel(application: Application) : AndroidViewModel(application) {

    // Lazy initialization per Firebase AI Logic contract so Firebase.ai is only evaluated on demand.
    private val imageEditModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    private val _state = MutableStateFlow(AiPhotoEditorState())
    val state: StateFlow<AiPhotoEditorState> = _state.asStateFlow()

    private var activeEditJob: Job? = null

    fun loadImageUri(uri: Uri?, autoRunFromUpload: Boolean = false) {
        if (uri == null) {
            _state.update {
                it.copy(
                    sourceUri = null,
                    sourceBitmap = null,
                    isLoadingSource = false,
                    status = AiEditStatus.Idle,
                    showOriginalPreview = false,
                    hasSavedCurrentEdit = false
                )
            }
            return
        }
        if (uri == _state.value.sourceUri && _state.value.sourceBitmap != null) {
            return
        }

        _state.update {
            it.copy(
                sourceUri = uri,
                isLoadingSource = true,
                status = AiEditStatus.Idle,
                showOriginalPreview = false,
                hasSavedCurrentEdit = false
            )
        }

        viewModelScope.launch {
            val decoded = decodeScaledOrientedBitmap(uri)
            if (decoded != null) {
                _state.update {
                    it.copy(
                        sourceBitmap = decoded,
                        isLoadingSource = false,
                        status = AiEditStatus.Idle
                    )
                }
                val current = _state.value
                if (autoRunFromUpload && current.autoEditOnUpload && current.promptText.isNotBlank()) {
                    applyEdit()
                }
            } else {
                _state.update {
                    it.copy(
                        sourceBitmap = null,
                        isLoadingSource = false,
                        status = AiEditStatus.Error("Unable to open this image format. Select a JPEG or PNG photo.")
                    )
                }
            }
        }
    }

    fun setAutoEditOnUpload(enabled: Boolean) {
        _state.update { it.copy(autoEditOnUpload = enabled) }
    }

    fun loadPromptFile(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val fileName = resolveDisplayName(uri) ?: "uploaded_prompt.txt"
                val rawText = try {
                    resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed reading prompt file", e)
                    null
                }
                fileName to rawText
            }
            val (fileName, rawText) = result
            if (rawText.isNullOrBlank()) {
                _state.update {
                    it.copy(status = AiEditStatus.Error("Uploaded prompt file '$fileName' is empty or unreadable."))
                }
                return@launch
            }
            val parsedPrompt = extractPromptText(rawText)
            if (parsedPrompt.isBlank()) {
                _state.update {
                    it.copy(status = AiEditStatus.Error("No edit prompt text found in '$fileName'."))
                }
                return@launch
            }
            _state.update {
                it.copy(
                    promptText = parsedPrompt,
                    uploadedPromptFileName = fileName,
                    status = AiEditStatus.Idle
                )
            }
            val current = _state.value
            if (current.autoEditOnUpload && current.sourceBitmap != null) {
                applyEdit()
            }
        }
    }

    private fun extractPromptText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            try {
                val json = JSONObject(trimmed)
                val candidate = json.optString("prompt")
                    .ifBlank { json.optString("edit") }
                    .ifBlank { json.optString("instruction") }
                if (candidate.isNotBlank()) return candidate.trim()
            } catch (_: Exception) {
            }
        }
        return trimmed
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            getApplication<Application>().contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun updatePrompt(text: String) {
        _state.update { it.copy(promptText = text, uploadedPromptFileName = null) }
    }

    fun applyQuickPreset(presetPrompt: String) {
        _state.update { it.copy(promptText = presetPrompt, uploadedPromptFileName = null) }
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

            try {
                val response = withTimeout(AI_TIMEOUT_MS) {
                    imageEditModel.generateContent(
                        content {
                            image(inputBitmap)
                            text(prompt)
                        }
                    )
                }

                val editedBitmap = response.candidates.firstOrNull()
                    ?.content?.parts?.filterIsInstance<ImagePart>()
                    ?.firstOrNull()?.image

                if (editedBitmap != null) {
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
                } else {
                    val modelMessage = response.text?.takeIf { it.isNotBlank() }
                        ?: "Gemini did not return an edited image. Try rephrasing your prompt."
                    _state.update {
                        it.copy(status = AiEditStatus.Error(modelMessage))
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Gemini photo edit timed out", e)
                _state.update {
                    it.copy(
                        status = AiEditStatus.Error(
                            "Photo editing timed out after 60 seconds. Please try again."
                        )
                    )
                }
            } catch (e: QuotaExceededException) {
                Log.e(TAG, "Gemini quota exceeded", e)
                _state.update {
                    it.copy(
                        status = AiEditStatus.Error(
                            "Quota exceeded. Gemini image editing requires an active Firebase Blaze plan or available quota."
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini photo edit failed", e)
                _state.update {
                    it.copy(
                        status = AiEditStatus.Error(
                            e.localizedMessage ?: "AI photo editing failed."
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
        val scaled = scaleDownIfNeeded(success.editedBitmap, MAX_INPUT_EDGE_PX)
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

    suspend fun encodeBitmapToJpeg(bitmap: Bitmap): ByteArray = withContext(Dispatchers.IO) {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            out.toByteArray()
        }
    }

    private suspend fun decodeScaledOrientedBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }

            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val sampleSize = calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    MAX_INPUT_EDGE_PX
                )
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (rawBitmap != null) {
                    val oriented = applyExifOrientation(uri, rawBitmap)
                    return@withContext scaleDownIfNeeded(oriented, MAX_INPUT_EDGE_PX)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(resolver, uri)
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDim = max(info.size.width, info.size.height)
                    if (maxDim > MAX_INPUT_EDGE_PX) {
                        val ratio = MAX_INPUT_EDGE_PX.toFloat() / maxDim.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                return@withContext decoded
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode photo URI: $uri", e)
            null
        }
    }

    private fun applyExifOrientation(uri: Uri, bitmap: Bitmap): Bitmap {
        val resolver = getApplication<Application>().contentResolver
        val orientation = try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }

        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
            }
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxEdge || longest <= 0) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val targetW = (w * scale).toInt().coerceAtLeast(1)
        val targetH = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var inSampleSize = 1
        while (max(width / inSampleSize, height / inSampleSize) > maxEdge * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
