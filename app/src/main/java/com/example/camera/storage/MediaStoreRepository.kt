package com.example.camera.storage

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.location.Location
import android.location.LocationManager
import android.media.ExifInterface
import android.media.Image
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VideoOutputTarget(
    val uri: Uri,
    val fileName: String,
    val fileDescriptor: ParcelFileDescriptor
)

class MediaStoreRepository(private val context: Context) {

    private val timestampFormatter = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)

    @SuppressLint("MissingPermission")
    fun getLastKnownCoarseLocation(): Location? {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun saveJpegBytes(
        bytes: ByteArray,
        prefix: String = "OPTIC600",
        location: Location? = null
    ): Pair<Uri, String>? = savePhotoBytes(
        bytes = bytes,
        mimeType = "image/jpeg",
        extension = "jpg",
        prefix = prefix,
        location = location
    )

    suspend fun savePhotoBytes(
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
        extension: String = "jpg",
        prefix: String = "OPTIC600",
        location: Location? = null
    ): Pair<Uri, String>? = withContext(Dispatchers.IO) {
        val fileName = "${prefix}_${timestampFormatter.format(Date())}.$extension"
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Optic600")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                }
                if (location != null) {
                    try {
                        resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                            ExifInterface(pfd.fileDescriptor).apply {
                                setLatLongCompat(this, location)
                                saveAttributes()
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri to fileName
            } catch (_: Exception) {
                resolver.delete(uri, null, null)
                null
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "Optic600"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            try {
                FileOutputStream(file).use { it.write(bytes) }
                if (location != null && mimeType == "image/jpeg") {
                    try {
                        ExifInterface(file.absolutePath).apply {
                            setLatLongCompat(this, location)
                            saveAttributes()
                        }
                    } catch (_: Exception) {
                    }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    @Suppress("DEPRECATION")
                    put(MediaStore.Images.Media.DATA, file.absolutePath)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: Uri.fromFile(file)
                uri to fileName
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun deleteMediaUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    suspend fun saveRawDng(
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        rawImage: Image,
        orientationDeg: Int
    ): Pair<Uri, String>? = withContext(Dispatchers.IO) {
        val fileName = "OPTIC600_RAW_${timestampFormatter.format(Date())}.dng"
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Optic600")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    val dngCreator = DngCreator(characteristics, captureResult)
                    try {
                        dngCreator.setOrientation(exifOrientationFromDegrees(orientationDeg))
                        dngCreator.writeImage(out, rawImage)
                    } finally {
                        dngCreator.close()
                    }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri to fileName
            } catch (_: Exception) {
                resolver.delete(uri, null, null)
                null
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "Optic600"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            try {
                FileOutputStream(file).use { out ->
                    val dngCreator = DngCreator(characteristics, captureResult)
                    try {
                        dngCreator.setOrientation(exifOrientationFromDegrees(orientationDeg))
                        dngCreator.writeImage(out, rawImage)
                    } finally {
                        dngCreator.close()
                    }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                    @Suppress("DEPRECATION")
                    put(MediaStore.Images.Media.DATA, file.absolutePath)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: Uri.fromFile(file)
                uri to fileName
            } catch (_: Exception) {
                null
            }
        }
    }

    fun saveRawVideoDngFrame(
        sequenceFolderName: String,
        frameIndex: Int,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        rawImage: Image,
        orientationDeg: Int,
        thumbnail: android.graphics.Bitmap? = null
    ): Pair<Uri, String>? {
        val fileName = String.format(Locale.US, "FRAME_%06d.dng", frameIndex)
        val resolver = context.contentResolver

        // Store CinemaDNG sequences under Documents/Optic600_RAW/<clip>/ via MediaStore.Files
        // so every frame is a true 16-bit .dng RAW file accessible to File Manager & DaVinci Resolve,
        // WITHOUT cluttering DCIM/Gallery as hundreds of separate still pictures.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/x-adobe-dng")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOCUMENTS}/Optic600_RAW/$sequenceFolderName"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Files.getContentUri("external")
            val uri = resolver.insert(collection, values)
                ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    val dngCreator = DngCreator(characteristics, captureResult)
                    try {
                        dngCreator.setOrientation(exifOrientationFromDegrees(orientationDeg))
                        if (thumbnail != null && !thumbnail.isRecycled) {
                            runCatching { dngCreator.setThumbnail(thumbnail) }
                        }
                        dngCreator.writeImage(out, rawImage)
                    } finally {
                        dngCreator.close()
                    }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri to fileName
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "Optic600_RAW/$sequenceFolderName"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            try {
                FileOutputStream(file).use { out ->
                    val dngCreator = DngCreator(characteristics, captureResult)
                    try {
                        dngCreator.setOrientation(exifOrientationFromDegrees(orientationDeg))
                        if (thumbnail != null && !thumbnail.isRecycled) {
                            runCatching { dngCreator.setThumbnail(thumbnail) }
                        }
                        dngCreator.writeImage(out, rawImage)
                    } finally {
                        dngCreator.close()
                    }
                }
                Uri.fromFile(file) to fileName
            } catch (_: Exception) {
                null
            }
        }
    }

    fun saveRawVideoMetadataFile(
        sequenceFolderName: String,
        jsonContent: String
    ): Uri? {
        val fileName = "clip_meta.json"
        val resolver = context.contentResolver
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOCUMENTS}/Optic600_RAW/$sequenceFolderName"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Files.getContentUri("external")
            val uri = resolver.insert(collection, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(jsonContent.toByteArray(Charsets.UTF_8))
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "Optic600_RAW/$sequenceFolderName"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            try {
                file.writeText(jsonContent, Charsets.UTF_8)
                Uri.fromFile(file)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun createRawAudioWavTarget(sequenceFolderName: String): VideoOutputTarget? {
        val fileName = "AUDIO.wav"
        val resolver = context.contentResolver
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOCUMENTS}/Optic600_RAW/$sequenceFolderName"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Files.getContentUri("external")
            val uri = resolver.insert(collection, values) ?: return null
            val pfd = resolver.openFileDescriptor(uri, "rw") ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            VideoOutputTarget(uri = uri, fileName = fileName, fileDescriptor = pfd)
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "Optic600_RAW/$sequenceFolderName"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            val pfd = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE
            )
            VideoOutputTarget(uri = Uri.fromFile(file), fileName = fileName, fileDescriptor = pfd)
        }
    }

    fun createVideoOutputTarget(
        prefix: String = "OPTIC600_VID",
        mimeType: String = "video/mp4",
        extension: String = "mp4"
    ): VideoOutputTarget? {
        val fileName = "${prefix}_${timestampFormatter.format(Date())}.$extension"
        val resolver = context.contentResolver

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Optic600")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            val pfd = resolver.openFileDescriptor(uri, "rw") ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            VideoOutputTarget(uri = uri, fileName = fileName, fileDescriptor = pfd)
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "Optic600"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            val pfd = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE
            )
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                @Suppress("DEPRECATION")
                put(MediaStore.Video.Media.DATA, file.absolutePath)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: Uri.fromFile(file)
            VideoOutputTarget(uri = uri, fileName = fileName, fileDescriptor = pfd)
        }
    }

    fun finalizeVideoOutput(target: VideoOutputTarget) {
        try {
            target.fileDescriptor.close()
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            try {
                context.contentResolver.update(target.uri, values, null, null)
            } catch (_: Exception) {
            }
        }
    }

    fun discardVideoOutput(target: VideoOutputTarget) {
        try {
            target.fileDescriptor.close()
        } catch (_: Exception) {
        }
        try {
            context.contentResolver.delete(target.uri, null, null)
        } catch (_: Exception) {
        }
    }

    private fun setLatLongCompat(exif: ExifInterface, location: Location) {
        val lat = location.latitude
        val lon = location.longitude
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (lat >= 0) "N" else "S")
        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (lon >= 0) "E" else "W")
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, toExifDms(lat))
        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, toExifDms(lon))
    }

    private fun toExifDms(coord: Double): String {
        val absVal = kotlin.math.abs(coord)
        val deg = absVal.toInt()
        val minFloat = (absVal - deg) * 60.0
        val min = minFloat.toInt()
        val sec = ((minFloat - min) * 60000.0).toInt()
        return "$deg/1,$min/1,$sec/1000"
    }

    private fun exifOrientationFromDegrees(deg: Int): Int = when (((deg % 360) + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
