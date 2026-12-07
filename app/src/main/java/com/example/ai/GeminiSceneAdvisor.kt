package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class GeminiSceneCritique(
    val sceneLabel: String,
    val lightingAssessment: String,
    val recommendedProSettings: String,
    val suggestedEditPrompt: String,
    val tips: List<String>,
    val modelUsed: String
)

sealed interface GeminiAdvisorUiState {
    data object Idle : GeminiAdvisorUiState
    data object Loading : GeminiAdvisorUiState
    data class Streaming(val partialChars: Int) : GeminiAdvisorUiState
    data class Success(val critique: GeminiSceneCritique) : GeminiAdvisorUiState
    data class Error(val message: String) : GeminiAdvisorUiState
}

/**
 * Multimodal scene analyzer & Pro camera advisor backed by Firebase AI Logic.
 * Uses gemini-4-hydrogen (ThinkingLevel.LOW) with split-timeout failover to
 * gemini-3.5-flash-lite (ThinkingLevel.MINIMAL) and strict structured JSON output.
 */
object GeminiSceneAdvisor {

    private const val TAG = "GeminiSceneAdvisor"
    private const val PRIMARY_MODEL = "gemini-4-hydrogen"
    private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
    private const val PRIMARY_TIMEOUT_MS = 25_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded"
    )

    private val advisorSchema = Schema.obj(
        properties = mapOf(
            "sceneLabel" to Schema.string(description = "Short 2-4 word scene classification, e.g. Golden Hour Portrait"),
            "lightingAssessment" to Schema.string(description = "Brief 1-sentence technical exposure and highlight/shadow note"),
            "recommendedProSettings" to Schema.string(description = "Suggested ISO, shutter speed, EV, or focus tip for similar shots"),
            "suggestedEditPrompt" to Schema.string(description = "Concise natural edit instruction tailored to this photo"),
            "tips" to Schema.array(
                items = Schema.string(),
                description = "2-3 short actionable photography tips"
            )
        ),
        optionalProperties = listOf("tips")
    )

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = advisorSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryAdvisorModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = buildConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackAdvisorModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = buildConfig(ThinkingLevel.MINIMAL)
        )
    }

    fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    suspend fun analyzePhoto(
        bitmap: Bitmap,
        onStreamProgress: (Int) -> Unit = {}
    ): Result<GeminiSceneCritique> {
        if (bitmap.isRecycled) {
            return Result.failure(IllegalStateException("Selected photo is no longer available."))
        }

        val inputBitmap = GeminiPhotoEnhancer.scaleDownIfNeeded(bitmap, 1024, recycleSource = false)
        val prompt = content {
            image(inputBitmap)
            text(
                "Analyze this photograph as a smartphone computational photography advisor. " +
                    "Assess lighting, shadows/highlights, skin/star preservation if applicable, " +
                    "recommend Pro camera settings for the scene, and provide one natural enhancement prompt."
            )
        }

        return try {
            val (rawJson, usedModel) = try {
                val collected = withTimeout(PRIMARY_TIMEOUT_MS) {
                    collectStream(primaryAdvisorModel, prompt, onStreamProgress)
                }
                collected to PRIMARY_MODEL
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to $FALLBACK_MODEL", e)
                val collected = withTimeout(FALLBACK_TIMEOUT_MS) {
                    collectStream(fallbackAdvisorModel, prompt, onStreamProgress)
                }
                collected to FALLBACK_MODEL
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                Log.w(TAG, "Primary model hit transient error; falling back to $FALLBACK_MODEL", e)
                val collected = withTimeout(FALLBACK_TIMEOUT_MS) {
                    collectStream(fallbackAdvisorModel, prompt, onStreamProgress)
                }
                collected to FALLBACK_MODEL
            }

            if (rawJson.isBlank()) {
                return Result.failure(IllegalStateException("Gemini returned an empty scene analysis response."))
            }

            val json = JSONObject(rawJson)
            val sceneLabel = json.optString("sceneLabel").ifBlank { "Captured Scene" }
            val lighting = json.optString("lightingAssessment")
            val proSettings = json.optString("recommendedProSettings")
            val editPrompt = json.optString("suggestedEditPrompt")
            val tipsArray = json.optJSONArray("tips")
            val tips = buildList {
                if (tipsArray != null) {
                    for (i in 0 until tipsArray.length()) {
                        val item = tipsArray.optString(i)
                        if (item.isNotBlank()) add(item)
                    }
                }
            }

            Result.success(
                GeminiSceneCritique(
                    sceneLabel = sceneLabel,
                    lightingAssessment = lighting,
                    recommendedProSettings = proSettings,
                    suggestedEditPrompt = editPrompt,
                    tips = tips,
                    modelUsed = usedModel
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Scene analysis timed out after fallback attempt", e)
            Result.failure(IllegalStateException("Gemini scene analysis timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini scene analysis failed", e)
            Result.failure(IllegalStateException(e.localizedMessage ?: "Gemini scene analysis failed."))
        }
    }

    private suspend fun collectStream(
        model: GenerativeModel,
        prompt: com.google.firebase.ai.type.Content,
        onStreamProgress: (Int) -> Unit
    ): String {
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
                onStreamProgress(buffer.length)
            }
        }
        return buffer.toString()
    }
}
