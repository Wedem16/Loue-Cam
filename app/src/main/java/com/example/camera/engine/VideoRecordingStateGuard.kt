package com.example.camera.engine

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight process-wide guard preventing background AI enhancement workers
 * from competing with active Camera2 video recording for CPU/NPU/IO bandwidth.
 */
object VideoRecordingStateGuard {
    private val recordingActive = AtomicBoolean(false)

    fun setRecordingActive(active: Boolean) {
        recordingActive.set(active)
    }

    fun isRecordingActive(): Boolean = recordingActive.get()
}
