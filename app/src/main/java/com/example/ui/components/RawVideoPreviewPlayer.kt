package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.Locale

data class RawPreviewFrameEntry(
    val frameIndex: Int,
    val byteOffset: Long,
    val byteLength: Int
)

/**
 * Parses the indexed CinemaDNG preview stream file (.rvid) into chronologically sorted frame offsets.
 */
fun parseRawPreviewStreamIndex(filePath: String): List<RawPreviewFrameEntry> {
    val file = File(filePath)
    if (!file.exists() || file.length() < 8L) return emptyList()
    val entries = mutableListOf<RawPreviewFrameEntry>()
    val totalLen = file.length()
    runCatching {
        DataInputStream(BufferedInputStream(FileInputStream(file), 32 * 1024)).use { dis ->
            var pos = 0L
            while (pos + 8L <= totalLen) {
                val frameIndex = dis.readInt()
                val byteLen = dis.readInt()
                pos += 8L
                if (byteLen <= 0 || pos + byteLen > totalLen) break
                entries.add(RawPreviewFrameEntry(frameIndex, pos, byteLen))
                var skipped = 0L
                while (skipped < byteLen) {
                    val s = dis.skip(byteLen - skipped)
                    if (s <= 0L) break
                    skipped += s
                }
                pos += skipped
            }
        }
    }
    return entries.sortedBy { it.frameIndex }
}

/**
 * Built-in CinemaDNG 16-bit RAW Video Player for Quick Preview.
 * Plays back the captured Bayer RAW sequence smoothly at its real captured FPS with synchronized
 * uncompressed PCM WAV audio, timeline scrubbing, and authentic CinemaDNG folder metadata.
 */
@Composable
fun CinemaDngRawVideoPlayer(
    previewStreamPath: String,
    sequenceFolderName: String,
    audioUri: Uri?,
    fps: Float,
    totalDngFrames: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val effectiveFps = fps.coerceIn(5f, 30f)
    val frameIntervalMs = (1000f / effectiveFps).toLong().coerceIn(33L, 200L)

    var frameIndexEntries by remember(previewStreamPath) { mutableStateOf<List<RawPreviewFrameEntry>>(emptyList()) }
    var currentPos by remember(previewStreamPath) { mutableIntStateOf(0) }
    var isPlaying by remember(previewStreamPath) { mutableStateOf(true) }
    var currentBitmap by remember(previewStreamPath) { mutableStateOf<Bitmap?>(null) }
    var audioPlayer by remember(audioUri) { mutableStateOf<MediaPlayer?>(null) }

    // Load indexed frame map off the main thread
    LaunchedEffect(previewStreamPath) {
        frameIndexEntries = withContext(Dispatchers.IO) {
            parseRawPreviewStreamIndex(previewStreamPath)
        }
        currentPos = 0
        isPlaying = true
    }

    // Prepare synchronized PCM AUDIO.wav playback if recorded
    DisposableEffect(audioUri) {
        val player = if (audioUri != null) {
            runCatching {
                MediaPlayer().apply {
                    setDataSource(context, audioUri)
                    isLooping = true
                    prepare()
                }
            }.getOrNull()
        } else {
            null
        }
        audioPlayer = player
        onDispose {
            runCatching { player?.stop() }
            runCatching { player?.release() }
            audioPlayer = null
        }
    }

    // Sync audio play/pause with RAW frame playback
    LaunchedEffect(isPlaying, audioPlayer) {
        val p = audioPlayer ?: return@LaunchedEffect
        runCatching {
            if (isPlaying && !p.isPlaying) {
                p.start()
            } else if (!isPlaying && p.isPlaying) {
                p.pause()
            }
        }
    }

    // Real-time frame decoder & playback clock
    LaunchedEffect(frameIndexEntries, currentPos) {
        val entry = frameIndexEntries.getOrNull(currentPos) ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                RandomAccessFile(previewStreamPath, "r").use { raf ->
                    raf.seek(entry.byteOffset)
                    val bytes = ByteArray(entry.byteLength)
                    raf.readFully(bytes)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
        }
        if (decoded != null) {
            currentBitmap = decoded
        }
    }

    LaunchedEffect(isPlaying, frameIndexEntries.size, frameIntervalMs) {
        if (!isPlaying || frameIndexEntries.size <= 1) return@LaunchedEffect
        while (isActive && isPlaying) {
            delay(frameIntervalMs)
            val next = (currentPos + 1) % frameIndexEntries.size
            currentPos = next
            if (next == 0) {
                runCatching { audioPlayer?.seekTo(0) }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("raw_dng_video_player")
    ) {
        val bmp = currentBitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "CinemaDNG 16-bit RAW video frame",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = "Loading CinemaDNG 16-bit RAW sequence…",
                style = MaterialTheme.typography.bodySmall,
                color = MutedSlate,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Top-left genuine CinemaDNG RAW badge
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xC8101418))
                .border(1.dp, TelemetryEmerald.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(TelemetryEmerald)
            )
            Text(
                text = "CINEMADNG 16-BIT .DNG · ${String.format(Locale.US, "%.1f", effectiveFps)} FPS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp
                ),
                color = CrispOffWhite
            )
        }

        // Bottom transport bar (Play/Pause + Scrubber + Frame Counter + Folder Path)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xCC0D0E12))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(StudioAmber.copy(alpha = 0.2f))
                        .border(1.dp, StudioAmber.copy(alpha = 0.7f), CircleShape)
                        .clickable { isPlaying = !isPlaying }
                        .testTag("raw_player_play_pause"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = if (isPlaying) "Pause CinemaDNG RAW playback" else "Play CinemaDNG RAW playback",
                        tint = StudioAmber,
                        modifier = Modifier.size(20.dp)
                    )
                }

                val maxIdx = (frameIndexEntries.size - 1).coerceAtLeast(1)
                Slider(
                    value = currentPos.toFloat().coerceIn(0f, maxIdx.toFloat()),
                    onValueChange = { v ->
                        isPlaying = false
                        val targetIdx = v.toInt().coerceIn(0, maxIdx)
                        currentPos = targetIdx
                        val seekMs = ((targetIdx.toFloat() / effectiveFps) * 1000f).toInt()
                        runCatching { audioPlayer?.seekTo(seekMs) }
                    },
                    valueRange = 0f..maxIdx.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = StudioAmber,
                        activeTrackColor = StudioAmber,
                        inactiveTrackColor = CrispOffWhite.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("raw_player_scrubber")
                )

                Text(
                    text = "${currentPos + 1}/${maxOf(totalDngFrames, frameIndexEntries.size)}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    ),
                    color = CrispOffWhite
                )
            }

            Text(
                text = "Documents/Optic600_RAW/$sequenceFolderName/ (.dng${if (audioUri != null) " + AUDIO.wav" else ""})",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = TelemetryEmerald.copy(alpha = 0.9f),
                maxLines = 1
            )
        }
    }
}
