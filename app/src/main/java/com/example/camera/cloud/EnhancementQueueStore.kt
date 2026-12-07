package com.example.camera.cloud

import android.content.Context
import com.example.camera.model.EnhancementJobRecord
import com.example.camera.model.EnhancementStatus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONArray
import org.json.JSONObject

class EnhancementQueueStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getAll(): List<EnhancementJobRecord> {
        val raw = prefs.getString(KEY_RECORDS, null) ?: return emptyList()
        return parseRecords(raw)
    }

    @Synchronized
    fun getById(id: String): EnhancementJobRecord? {
        return getAll().firstOrNull { it.id == id }
    }

    @Synchronized
    fun upsert(record: EnhancementJobRecord) {
        val current = getAll().filterNot { it.id == record.id }.toMutableList()
        current.add(0, record)
        val trimmed = current.take(MAX_RECORDS)
        saveRecords(trimmed)
        _updatesFlow.tryEmit(trimmed)
    }

    @Synchronized
    fun updateStatus(
        id: String,
        status: EnhancementStatus,
        enhancedUri: String? = null,
        enhancedFileName: String? = null,
        summary: String? = null,
        errorMessage: String? = null,
        attemptCount: Int? = null
    ): EnhancementJobRecord? {
        val current = getAll().toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val existing = current[idx]
        val updated = existing.copy(
            status = status,
            enhancedUri = enhancedUri ?: existing.enhancedUri,
            enhancedFileName = enhancedFileName ?: existing.enhancedFileName,
            summary = summary ?: existing.summary,
            errorMessage = errorMessage,
            attemptCount = attemptCount ?: existing.attemptCount,
            updatedAtMs = System.currentTimeMillis()
        )
        current[idx] = updated
        saveRecords(current)
        _updatesFlow.tryEmit(current)
        return updated
    }

    @Synchronized
    fun clearCompleted() {
        val remaining = getAll().filter {
            it.status == EnhancementStatus.QUEUED || it.status == EnhancementStatus.PROCESSING
        }
        saveRecords(remaining)
        _updatesFlow.tryEmit(remaining)
    }

    private fun saveRecords(list: List<EnhancementJobRecord>) {
        val array = JSONArray()
        list.forEach { rec ->
            array.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("originalUri", rec.originalUri)
                    put("originalFileName", rec.originalFileName)
                    put("enhancedUri", rec.enhancedUri ?: JSONObject.NULL)
                    put("enhancedFileName", rec.enhancedFileName ?: JSONObject.NULL)
                    put("status", rec.status.name)
                    put("modeLabel", rec.modeLabel)
                    put("summary", rec.summary ?: JSONObject.NULL)
                    put("errorMessage", rec.errorMessage ?: JSONObject.NULL)
                    put("attemptCount", rec.attemptCount)
                    put("createdAtMs", rec.createdAtMs)
                    put("updatedAtMs", rec.updatedAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_RECORDS, array.toString()).apply()
    }

    private fun parseRecords(raw: String): List<EnhancementJobRecord> {
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<EnhancementJobRecord>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val status = runCatching {
                    EnhancementStatus.valueOf(obj.optString("status", EnhancementStatus.QUEUED.name))
                }.getOrDefault(EnhancementStatus.QUEUED)
                result.add(
                    EnhancementJobRecord(
                        id = obj.optString("id"),
                        originalUri = obj.optString("originalUri"),
                        originalFileName = obj.optString("originalFileName"),
                        enhancedUri = obj.optStringOrNull("enhancedUri"),
                        enhancedFileName = obj.optStringOrNull("enhancedFileName"),
                        status = status,
                        modeLabel = obj.optString("modeLabel", "Auto"),
                        summary = obj.optStringOrNull("summary"),
                        errorMessage = obj.optStringOrNull("errorMessage"),
                        attemptCount = obj.optInt("attemptCount", 0),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        updatedAtMs = obj.optLong("updatedAtMs", 0L)
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

    companion object {
        private const val PREFS_NAME = "optic600_ai_queue"
        private const val KEY_RECORDS = "enhancement_records"
        private const val MAX_RECORDS = 40

        private val _updatesFlow = MutableSharedFlow<List<EnhancementJobRecord>>(extraBufferCapacity = 16)
        val updatesFlow: SharedFlow<List<EnhancementJobRecord>> = _updatesFlow.asSharedFlow()
    }
}
